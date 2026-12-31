package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Auth Interceptor
 *
 * Automatically adds JWT token and app version headers to all requests.
 * For 401 handling and token refresh, see TokenAuthenticator.
 *
 * **Why separate Interceptor and Authenticator?**
 * - Interceptor: Adds Authorization header to all requests (no dependency cycle)
 * - Authenticator: Handles 401 responses and token refresh (uses Lazy<AuthRepository> to break cycle)
 *
 * **Pattern:** OkHttp best practice for authentication
 * - Interceptor runs BEFORE request (adds headers)
 * - Authenticator runs AFTER 401 response (refreshes token)
 *
 * **Version Headers (Square/Toast pattern):**
 * - X-App-Version-Code: Integer version code (e.g., 16)
 * - X-App-Version-Name: Version string (e.g., "1.4.2-sandbox")
 * Backend uses these for version gating (HTTP 426 if outdated)
 *
 * @param secureStorage Storage for JWT token
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val secureStorage: SecureStorage
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()

        // Start building new request with version headers (always added)
        val requestBuilder = originalRequest.newBuilder()
            .header("X-App-Version-Code", BuildConfig.VERSION_CODE.toString())
            .header("X-App-Version-Name", BuildConfig.VERSION_NAME)

        val apiOrigin = (if (BuildConfig.DEBUG) BuildConfig.API_BASE_URL_DEV else BuildConfig.API_BASE_URL).toHttpUrl()
        if (originalRequest.url.host == apiOrigin.host && originalRequest.url.port == apiOrigin.port &&
            originalRequest.url.encodedPath.startsWith(apiOrigin.encodedPath + "tpv/")) {
            secureStorage.getString("tpv_command_token")?.let { requestBuilder.header("X-TPV-Command-Token", it) }
            secureStorage.getSerialNumber()?.let { requestBuilder.header("X-Terminal-Serial", it) }
            requestBuilder.header("X-TPV-Processor", if (BuildConfig.ENABLE_PAX_SDK) "PAX" else "NEXGO")
        }

        // D19 (Codex r1 #1): la marca se lee ANTES que el token. El login guarda el refresh primero, así que si cambian de
        // cajera entre las dos lecturas la marca queda de la sesión vieja y su 401 no se reenvía con la nueva. Un refresh
        // ilegible no frena la petición (Codex r1 #7).
        val sesion = SesionDeLaPeticion(runCatching { secureStorage.getRefreshToken() }.getOrNull())

        // Get JWT token from secure storage
        val token = secureStorage.getToken()

        // If token exists, add Authorization header
        if (originalRequest.header("Authorization") != null) {
            // hz:5930cb52:D1: pregunta por otra persona guardada en la terminal, con la sesión de ella.
        } else if (token != null) {
            requestBuilder.header("Authorization", "Bearer $token")
                .tag(SesionDeLaPeticion::class.java, sesion)
            Timber.d("🔐 [Auth] Added Authorization + Version headers to ${originalRequest.url}")
        } else {
            Timber.d("📦 [Auth] Added Version headers (no auth) to ${originalRequest.url}")
        }

        // Execute request
        return chain.proceed(requestBuilder.build())
    }
}
