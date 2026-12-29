package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.avisaQueFueRetirada
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorCode
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.observability.CrashlyticsContext
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import dagger.Lazy
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * D19 (hz:e3330e43:D19): con qué sesión salió una petición; la pone [AuthInterceptor] junto al token. La sesión es su refresh
 * token: cada entrada con PIN trae uno nuevo y renovar no lo cambia. Va en una etiqueta de OkHttp (nunca sale a la red) y su
 * texto no lo enseña, por si alguien imprime la petición en un log.
 */
class SesionDeLaPeticion(val refreshToken: String?) {
    override fun toString() = "SesionDeLaPeticion(…)"
}

/**
 * Token Authenticator - Handles 401 Unauthorized with Automatic Token Refresh
 *
 * **Why Authenticator instead of Interceptor?**
 * 1. Authenticator is specifically designed for 401 handling (OkHttp pattern)
 * 2. Runs AFTER response (not in the request chain)
 * 3. Avoids Hilt dependency cycles (uses Lazy<AuthRepository>)
 * 4. Automatically thread-safe (OkHttp guarantees single execution)
 *
 * **Flow:**
 * ```
 * Request → Interceptor (adds token) → Server → 401 Response
 *   ↓
 * Authenticator.authenticate() called
 *   ↓
 * Refresh Token → Retry Request with New Token
 * ```
 *
 * **Lazy Injection:**
 * Using `Lazy<AuthRepository>` breaks the Hilt dependency cycle:
 * ```
 * ApiService → Retrofit → OkHttpClient → Authenticator (LAZY) → AuthRepository → ApiService
 *                                            ↑__________________________|
 *                                           (broken by Lazy)
 * ```
 *
 * **Pattern:** Square Terminal, Stripe Terminal, Toast POS
 * Professional POS systems silently renew tokens without user intervention.
 *
 * @param secureStorage Storage for JWT token
 * @param authRepositoryLazy Lazy-injected AuthRepository (breaks dependency cycle)
 * @param sessionManager Session event manager for notifying UI of session expiration
 */
@Singleton
class TokenAuthenticator @Inject constructor(
    private val secureStorage: SecureStorage,
    private val authRepositoryLazy: Lazy<AuthRepository>,  // ✅ Lazy breaks cycle
    private val sessionManager: SessionManager
) : Authenticator {

    // Access repository only when needed (lazy initialization)
    private val authRepository: AuthRepository by lazy { authRepositoryLazy.get() }

    // Synchronized lock to prevent multiple simultaneous token refreshes
    // (If 5 requests fail with 401 simultaneously, only 1 should refresh)
    private val refreshLock = Any()
    @Volatile
    private var isRefreshing = false

    companion object {
        /**
         * hz:41d22374:D2 (Codex r3 #2): marca de una consulta que nadie pidió en pantalla (refrescar los datos del negocio desde
         * el Inicio o el latido). Con 401 NO se renueva la sesión: sin «Verificando sesión...» encima de un cobro ni salto al PIN.
         * La consulta se rinde y se vuelve a intentar después; la sesión la renueva la siguiente acción de la cajera.
         */
        const val SEGUNDO_PLANO = "X-Avq-Segundo-Plano"

        /**
         * Hard cap on the refresh-token request. The "Verificando sesión..." overlay
         * is visible to the user while we wait, so this is the absolute worst-case
         * UX delay. OkHttp's callTimeout (25s) is the upstream cap; we tighten here
         * because the overlay is BLOCKING — user can't print receipt, send email,
         * share via WhatsApp until we resolve. 8s strikes the balance: long enough
         * for a slow-but-recovering network, short enough that the user doesn't
         * abandon the device.
         */
        private const val REFRESH_TIMEOUT_MS = 8_000L

        /**
         * Threshold above which a refresh duration is considered "slow" and gets
         * a Crashlytics non-fatal even on success. Lets us detect degradation
         * before it becomes a hang.
         */
        private const val REFRESH_SLOW_THRESHOLD_MS = 3_000L
    }

    /**
     * Endpoints that should NOT trigger token refresh on 401.
     * These endpoints use credentials (PIN, activation code) - NOT tokens.
     * A 401 here means "bad credentials" or "venue suspended", NOT "token expired".
     */
    private val authEndpoints = listOf(
        "/auth/login",
        "/auth/",
        "/login-pin",
        "/activate",
        "/refresh"  // Don't retry refresh if refresh itself fails
    )

    /**
     * Check if this request is an authentication endpoint.
     * Auth endpoints should not trigger token refresh on 401.
     */
    private fun isAuthEndpoint(request: Request): Boolean {
        val path = request.url.encodedPath
        return authEndpoints.any { path.contains(it, ignoreCase = true) }
    }

    /**
     * Las rutas de órdenes remotas que entran con la «llave de órdenes» (`X-TPV-Command-Token`). Si la trae, el servidor no mira la
     * sesión: su 401 dice que la LLAVE no coincide, no que venció la sesión del cajero. Renovar la sesión no lo arregla y reintentar
     * con la misma llave era un bucle con «Verificando sesión...» encima. Lo repara `HeartbeatRepository.commandsReady`.
     */
    private fun esRechazoDeLaLlaveDeOrdenes(request: Request): Boolean =
        request.header("X-TPV-Command-Token") != null &&
            listOf("/tpv/commands/ready", "/tpv/commands/permit", "/tpv/command-ack").any { request.url.encodedPath.endsWith(it) }

    /**
     * 401 de `/permission-overrides` con `code: OVERRIDE_INVALID_PIN`: el PIN del gerente está mal, la sesión del cajero está bien.
     * Un 401 de esa ruta SIN ese code sí es sesión vencida y renueva normal. `peekBody` deja el cuerpo legible para el repositorio.
     */
    private fun esPinDeGerenteIncorrecto(response: Response): Boolean =
        response.request.url.encodedPath.endsWith("/permission-overrides") &&
            parseBackendErrorCode(runCatching { response.peekBody(8_192).string() }.getOrNull()) == "OVERRIDE_INVALID_PIN"

    /**
     * Called by OkHttp when a request receives 401 Unauthorized.
     *
     * **Return values:**
     * - Non-null Request: Retry with new auth header
     * - Null: Give up. Si la sesión está muerta (401/403 del refresh, o falta el refresh token /
     *   venue en el aparato: `ApiException.sesionMuertaAlRenovar`) se borra y se avisa al UI para ir
     *   al PIN. Si el refresh falló por red, tiempo agotado o 5xx, la sesión se CONSERVA: el login
     *   por PIN necesita red y borrarla dejaría al aparato sin poder vender.
     *
     * **Thread-safe:**
     * OkHttp calls this from multiple threads. We use synchronized block
     * to ensure only one refresh happens at a time.
     *
     * @param route The connection route (unused in our case)
     * @param response The 401 response
     * @return Updated request with new token, or null if refresh failed
     */
    override fun authenticate(route: Route?, response: Response): Request? {
        // ✅ CRITICAL: Skip token refresh for authentication endpoints
        // A 401 on login/activate means "bad credentials" or "venue suspended"
        // NOT "token expired" - let the calling code handle the error
        if (response.request.header(SEGUNDO_PLANO) != null) {
            Timber.d("🔐 [Auth] 401 en una consulta de segundo plano (${response.request.url.encodedPath}): no se renueva la sesión")
            return null
        }
        if (isAuthEndpoint(response.request)) {
            Timber.d("🔐 [Auth] 401 on auth endpoint (${response.request.url.encodedPath}) - skipping token refresh")
            return null  // Let the error propagate to LoginViewModel
        }

        if (esPinDeGerenteIncorrecto(response)) {
            Timber.w("🔑 [Auth] 401 OVERRIDE_INVALID_PIN: PIN de gerente incorrecto, no se renueva la sesión")
            return null
        }

        // hz:44e1b3e6:D1: renovar no lo arregla (el SERVIDOR sí renueva a una retirada) y el latido se repetía hasta salir como falla de
        // red. Sólo se marca: la sesión sigue para subir lo guardado (D12) y `AppNavigation` cierra la app cuando no hay cobro en curso.
        if (avisaQueFueRetirada(runCatching { response.peekBody(8_192).string() }.getOrNull())) {
            Timber.e("🚨 [Auth] Avoqado retiró esta terminal: no se renueva la sesión")
            secureStorage.marcarRetirada()
            return null
        }

        if (esRechazoDeLaLlaveDeOrdenes(response.request)) {
            Timber.w("🔑 [Auth] 401 de la llave de órdenes en ${response.request.url.encodedPath}: no se renueva la sesión")
            return null
        }

        Timber.w("⚠️ [Auth] Received 401 Unauthorized - Token expired, attempting refresh...")
        CrashlyticsContext.logNetworkBreadcrumb(
            "Auth 401 on ${response.request.url.encodedPath} — starting token refresh"
        )

        // 📺 Show loading overlay immediately so user knows something is happening
        sessionManager.notifySessionVerifying()
        val overlayShownAt = System.currentTimeMillis()

        // Prevent multiple simultaneous refreshes (thread-safe)
        synchronized(refreshLock) {
            // Get current token from storage (antes que el refresh token: el login guarda el refresh primero, así que si este
            // token ya es de otra sesión, la comparación de abajo lo ve)
            val currentToken = secureStorage.getToken()
            // Codex r1 #7: un refresh token ilegible, como antes de D19: se conserva la sesión y se apaga el letrero.
            val refreshToken = try {
                secureStorage.getRefreshToken()
            } catch (e: Exception) {
                Timber.w(e, "🔐 [Auth] No se pudo leer el refresh token: se conserva la sesión")
                sessionManager.resetSessionExpiringState()
                return null
            }

            // D19: la petición salió con la sesión de otra cajera (tocaron «Cambiar usuario» mientras viajaba): ni se renueva ni
            // se reenvía con la sesión de quien entró. Sin marca (no pasó por AuthInterceptor) sigue como siempre.
            val sesion = response.request.tag(SesionDeLaPeticion::class.java)
            if (sesion != null && sesion.refreshToken != refreshToken) {
                Timber.w("🔐 [Auth] 401 de una petición de otra sesión (cambiaron de usuario): no se renueva ni se reenvía")
                sessionManager.resetSessionExpiringState()
                return null
            }

            // Check if token was already refreshed by another thread
            // (If request's token != current token, another thread already refreshed)
            val requestToken = response.request.header("Authorization")?.removePrefix("Bearer ")
            if (currentToken != null && currentToken != requestToken) {
                Timber.d("✅ [Auth] Token already refreshed by another thread, retrying request")
                sessionManager.resetSessionExpiringState()  // Hide loading overlay
                CrashlyticsContext.recordAuthRefresh(
                    elapsedMs = System.currentTimeMillis() - overlayShownAt,
                    outcome = "success_other_thread",
                )
                return buildRequestWithNewToken(response.request, currentToken)
            }

            // If already refreshing, wait for completion
            if (isRefreshing) {
                Timber.d("⏳ [Auth] Refresh already in progress, waiting...")
                val startTime = System.currentTimeMillis()
                while (isRefreshing && (System.currentTimeMillis() - startTime) < REFRESH_TIMEOUT_MS) {
                    Thread.sleep(100)
                }

                val waitElapsed = System.currentTimeMillis() - startTime

                // Check if refresh succeeded
                val refreshedToken = secureStorage.getToken()
                if (refreshedToken != null && refreshedToken != requestToken) {
                    Timber.d("✅ [Auth] Refresh completed, retrying request (waited ${waitElapsed}ms)")
                    sessionManager.resetSessionExpiringState()  // Hide loading overlay
                    CrashlyticsContext.recordAuthRefresh(
                        elapsedMs = waitElapsed,
                        outcome = "success_waited",
                    )
                    return buildRequestWithNewToken(response.request, refreshedToken)
                } else {
                    Timber.w("❌ [Auth] Refresh failed or timed out (waited ${waitElapsed}ms)")
                    // 🛡️ Always reset overlay so the UI doesn't get stuck on
                    // "Verificando sesión..." even when the primary thread fails.
                    // If session truly expired, the primary thread already called
                    // notifySessionExpired() → AppNavigation will navigate to Login.
                    sessionManager.resetSessionExpiringState()
                    CrashlyticsContext.recordAuthRefresh(
                        elapsedMs = waitElapsed,
                        outcome = "timeout",
                    )
                    return null // Give up
                }
            }

            // Mark refresh as in progress
            isRefreshing = true
            val refreshStartedAt = System.currentTimeMillis()

            try {
                // 🛡️ Attempt to refresh token with hard timeout. Without withTimeout,
                // a stuck HTTP/2 stream could keep the user on "Verificando sesión..."
                // for 25-30s (OkHttp callTimeout). We bound it to REFRESH_TIMEOUT_MS so
                // the user's UI unblocks fast and the next request can retry on a fresh
                // connection (pingInterval will have evicted the stale one by then).
                val refreshResult = runBlocking {
                    withTimeout(REFRESH_TIMEOUT_MS) {
                        // D19 (Codex r1 #2): se renueva la sesión que se comprobó arriba, no la que haya en la terminal al llegar.
                        authRepository.refreshAccessToken(refreshToken)
                    }
                }
                val refreshElapsed = System.currentTimeMillis() - refreshStartedAt

                if (refreshResult is Result.Success) {
                    Timber.i("✅ [Auth] Token refreshed successfully in ${refreshElapsed}ms, retrying original request")

                    // ✅ Hide loading overlay - refresh succeeded
                    sessionManager.resetSessionExpiringState()

                    // 🔄 Notify observers (Socket.IO) to reconnect with fresh token
                    sessionManager.notifyTokenRefreshed()

                    CrashlyticsContext.recordAuthRefresh(
                        elapsedMs = refreshElapsed,
                        outcome = if (refreshElapsed > REFRESH_SLOW_THRESHOLD_MS) "success_slow" else "success",
                    )

                    // D19: se reenvía con el token que trajo ESTA renovación (el repositorio sólo lo guardó si seguía la misma
                    // sesión), no con lo que haya en la terminal en este instante.
                    return buildRequestWithNewToken(response.request, refreshResult.data.accessToken)
                } else {
                    Timber.e("❌ [Auth] Token refresh failed in ${refreshElapsed}ms: $refreshResult")

                    if ((refreshResult as? Result.Error)?.exception?.sesionMuertaAlRenovar == true) {
                        // 401/403 del refresh, o falta el refresh token / venue → sesión muerta → Force logout.
                        // D19: la borró el repositorio, y sólo si seguía la sesión que pidió renovar; si ya no, no llega aquí.
                        Timber.w("🚪 [Auth] Session cleared: refresh says the session is dead - User must re-login")

                        // Notify UI that session has expired → triggers navigation to Login
                        sessionManager.notifySessionExpired()

                        CrashlyticsContext.recordAuthRefresh(
                            elapsedMs = refreshElapsed,
                            outcome = "fail",
                        )
                    } else {
                        // Red caída o servidor ocupado (NetworkError, 5xx...): la sesión sigue viva.
                        // Se apaga el letrero "Verificando sesión..." y la siguiente petición reintenta.
                        Timber.w("📴 [Auth] Refresh failed without a dead-session answer - keeping session (no network or server busy)")
                        sessionManager.resetSessionExpiringState()
                        CrashlyticsContext.recordAuthRefresh(
                            elapsedMs = refreshElapsed,
                            outcome = "fail_session_kept",
                        )
                    }

                    return null // Give up (return null = OkHttp stops retrying)
                }
            } catch (e: TimeoutCancellationException) {
                val elapsed = System.currentTimeMillis() - refreshStartedAt
                Timber.w("⏱️ [Auth] Token refresh timed out after ${elapsed}ms — clearing overlay and giving up")
                // 🛡️ TIMEOUT path — most common cause is HTTP/2 stale stream after Doze.
                // We do NOT call notifySessionExpired() here (the token may still be valid;
                // the network just hung). Just clear overlay so user can retry the action.
                // The next request will trigger another refresh attempt with a fresh
                // connection (pingInterval evicted the stale one).
                sessionManager.resetSessionExpiringState()
                CrashlyticsContext.recordAuthRefresh(
                    elapsedMs = elapsed,
                    outcome = "timeout",
                    cause = e,
                )
                return null
            } catch (e: Exception) {
                val elapsed = System.currentTimeMillis() - refreshStartedAt
                // Una excepción no es una respuesta de sesión muerta: la sesión se conserva (ver ApiException.sesionMuertaAlRenovar).
                Timber.e(e, "❌ [Auth] Exception during token refresh after ${elapsed}ms - keeping session")
                sessionManager.resetSessionExpiringState()

                CrashlyticsContext.recordAuthRefresh(
                    elapsedMs = elapsed,
                    outcome = "fail_session_kept",
                    cause = e,
                )

                return null
            } finally {
                isRefreshing = false
            }
        }
    }

    /**
     * Build a new request with updated Authorization header.
     *
     * @param originalRequest The failed request
     * @param newToken The new access token
     * @return Updated request with new token
     */
    private fun buildRequestWithNewToken(originalRequest: Request, newToken: String): Request {
        return originalRequest.newBuilder()
            .header("Authorization", "Bearer $newToken")
            .build()
    }
}
