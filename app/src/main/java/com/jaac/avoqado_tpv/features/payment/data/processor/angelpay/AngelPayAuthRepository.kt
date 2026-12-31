package com.jaac.avoqado_tpv.features.payment.data.processor.angelpay

import androidx.annotation.VisibleForTesting
import com.angelpay.angelpaysdk.models.AuthenticateSimpleResult
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.jaac.avoqado_tpv.core.data.repository.TerminalConfigUnreachableException
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.observability.CrashlyticsContext
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

private const val LOG_TAG = "AngelPayAuth"

/**
 * hz:f423222d:D3: lo más que se espera al SERVIDOR de Avoqado por la configuración cuando nadie va a cobrar todavía. Callado, cada petición
 * tarda 25 s, y mientras la cuenta cambia «Forma de pago» tiene apagado hasta el efectivo. Al vencer se revisa con la guardada, igual que si fallara.
 */
private const val TOPE_DE_LA_CONFIG_MS = 3_000L

/**
 * Orchestrates the full AngelPay auth lifecycle (Task 30 — spec §6.5, §18.4, §18.6).
 *
 * Sits between [AngelPaySdkGateway] (raw SDK primitives), [AngelPayCredentialResolver]
 * (D4 dual-source — backend or BuildConfig fallback), [AngelPayConfigValidator] (D5
 * intersection check), and [AngelPayMerchantRepository] (active merchant state).
 *
 * **Responsibilities:**
 *   - Drive the [AngelPayAuthState] state machine (§18.6)
 *   - Idempotent re-entry — if the SDK is already authenticated, transition to
 *     [AngelPayAuthState.Authenticated] without re-credentialing
 *   - 3x exponential backoff (500 / 1000 / 2000 ms) around `authenticateSimple`
 *   - Surface [AuthenticateSimpleResult.MerchantSelectionRequired] as
 *     [AngelPayAuthState.SelectingMerchant] for the ViewModel to render
 *   - Run [runConfigValidation] post-auth (and post-selection) — emit
 *     [AngelPayAuthState.ConfigMismatchBanner] on PartialOperable,
 *     [AngelPayAuthState.AuthError] on HardBlock
 *   - Recover from mid-payment [AngelPayAuthExpiredError] via [handleAuthExpiry]
 *   - Fire-and-forget POST to backend `/tpv/angelpay/report-validation`
 *     (Task 14) for observability — nobody waits for it ([avisarAlPanel]) and it is
 *     wrapped in `runCatching` so transport failure can't crash the auth flow
 *
 * **Threading:** all suspending entry points may be called from any dispatcher;
 * the underlying SDK calls + repository writes are short-lived. The state flow
 * is updated synchronously — collectors see consistent transitions.
 *
 * **Guardrails:** only constructed on AngelPay flavors. PAX flavors don't touch
 * any of these classes (see [AngelPayCredentialResolver] guard note).
 */
@Singleton
class AngelPayAuthRepository @Inject constructor(
    private val sdkGateway: AngelPaySdkGateway,
    private val credentialResolver: AngelPayCredentialResolver,
    private val configValidator: AngelPayConfigValidator,
    private val terminalConfigRepository: TerminalConfigRepository,
    private val deviceInfoManager: DeviceInfoManager,
    private val merchantRepository: AngelPayMerchantRepository,
    // 🛡️ D2 charging gate (P1 fix 2026-07-09): account switches log the SDK session
    // OUT — doing that mid-charge kills the in-flight payment with an ambiguous
    // outcome. Merchant switches already consult this same lock (AngelPayMerchantRepository).
    private val paymentStateProvider: PaymentStateProvider,
    private val crashlytics: FirebaseCrashlytics,
    /**
     * Optional backend reporter for the `/tpv/angelpay/report-validation` endpoint
     * (Task 14). Defaults to `null` so Hilt can construct the repository without a
     * real Retrofit binding — Task 38 wires the concrete implementation. Nullable
     * keeps unit tests trivial and avoids forcing a no-op subclass into the graph.
     *
     * Every invocation is wrapped in `runCatching` so any backend hiccup is opaque
     * to the cashier-facing auth flow.
     */
    private val reportApi: AngelPayReportApi? = null,
    /** T26: reloj para "atorada desde". Default para no tocar las pruebas existentes. */
    private val clock: AngelPayClock = AngelPayClock.SISTEMA,
) {
    private val _state = MutableStateFlow<AngelPayAuthState>(AngelPayAuthState.Unauthenticated)
    val state: StateFlow<AngelPayAuthState> = _state.asStateFlow()

    /** Donde salen los avisos al panel ([avisarAlPanel]). */
    @VisibleForTesting
    internal var alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** La fila de los avisos al panel: el último que llega es el que el panel enseña. */
    private val filaDeAvisos = Mutex()

    private val _cuentaEnTrabajo = MutableStateFlow(false)

    /**
     * Alguien está dejando lista la cuenta AHORA, lo haya pedido quien lo haya pedido: el arranque, la recuperación
     * sola, el «Reintentar», el panel o el cobro. Hace falta porque mientras se lee la configuración [state] todavía
     * dice «error», igual que cuando ya nadie trabaja (hz:f90179f7:D2). Termina cuando la sesión CONTESTA, no cuando se
     * manda el reporte: con [state] en «error», verdadera sólo puede ser otro intento que empezó después.
     */
    val cuentaEnTrabajo: StateFlow<Boolean> = _cuentaEnTrabajo.asStateFlow()

    /**
     * Tracks which AngelPay user account (Avoqado `AngelPayUserAccount.id`) the
     * SDK is currently authenticated as. Updated on every successful auth and
     * after every `switchAccount`. `null` when the SDK has no live session.
     *
     * Multi-AngelPay accounts per venue (2026-05-18). The ViewModel reads this
     * via [getCurrentAngelPayAccountId] to decide whether picking a merchant
     * requires swapping AngelPay logins via [switchAccount].
     */
    private var currentAngelPayAccountId: String? = null
        set(value) {
            field = value
            // T26: la recuperación sola vuelve a ESTA cuenta, nunca a la primaria por default.
            if (value != null) ultimaCuentaConocida = value
        }

    /**
     * T26: UNA corrida de auth a la vez. Antes nada impedía que el arranque, el cobro y un
     * comando del dashboard llamaran `authenticateSimple` al mismo tiempo y se pisaran la
     * sesión del SDK. Cubre el NÚCLEO: los métodos públicos toman el candado y llaman a sus
     * cuerpos `…Locked`, que se anidan entre sí sin volver a tomarlo (el Mutex de Kotlin no
     * es reentrante: `ensureAuthenticatedAs → ensureAuthenticated` se auto-bloquearía).
     */
    private val nucleo = Mutex()

    /** Toma [nucleo] y lo publica en [cuentaEnTrabajo] mientras dura, también si [cuerpo] falla o se cancela. */
    private suspend fun <T> trabajandoEnLaCuenta(cuerpo: suspend () -> T): T = nucleo.withLock {
        _cuentaEnTrabajo.value = true
        try {
            cuerpo()
        } finally {
            _cuentaEnTrabajo.value = false
        }
    }

    /**
     * T26 — DUEÑO ÚNICO de la sesión del SDK para el tramo «auth → alineación → lanzamiento».
     *
     * Incidente de Amaena ($4,344.50): con varias cuentas, el cobro hace
     * `ensureAuthenticatedAs(cuenta elegida)` (que hace logout) ANTES de `setCharging(true)`;
     * en esa ventana `isCharging` es false. Cualquier auth ajena que entre ahí —recuperación
     * de fondo, FETCH_ANGELPAY_MERCHANTS, el arranque— puede dejar la sesión en OTRA cuenta
     * y el SDK cobraría por ella. El [nucleo] no basta: serializa cada auth, pero no impide
     * que la ajena corra DESPUÉS de la del cobro.
     *
     * Reglas: el cobro lo toma desde `startCardPayment` hasta lanzar el SDK o fallar (y
     * espera si otro lo tiene); la recuperación, FETCH y el arranque sólo entran con
     * `tryLock` y revalidan adentro. Orden fijo: primero éste, luego [nucleo] — nunca al revés.
     */
    val candadoDeSesion = Mutex()

    /**
     * T26: ¿hay un cobro en curso? `isCharging` sólo cubre desde el lanzamiento; cualquier
     * estado de la pantalla de cobro distinto de Idle/Error/Success/Queued/Cancelled
     * ([PaymentStateProvider.isChargeAttemptActive]) también cuenta.
     */
    fun hayCobroEnCurso(): Boolean =
        paymentStateProvider.isCharging() || paymentStateProvider.isChargeAttemptActive()

    /**
     * T26: corre [bloque] como dueño de la sesión SÓLO si nadie más lo es (tryLock). Devuelve
     * false sin correrlo si un cobro (u otra auth de fondo) la tiene.
     */
    suspend fun siLaSesionEstaLibre(bloque: suspend () -> Unit): Boolean {
        if (!candadoDeSesion.tryLock()) return false
        try {
            bloque()
        } finally {
            candadoDeSesion.unlock()
        }
        return true
    }

    /** T26: la auth en curso la corre la recuperación de fondo → estado [AngelPayAuthState.Recuperando]. */
    @Volatile
    private var enRecuperacion = false

    /** T26: cuándo empezó la racha de error actual (para Crashlytics y el reporte). */
    @Volatile
    private var atoradaDesdeMs: Long? = null

    @Volatile
    private var ultimoTipoAtorada: AuthErrorKind? = null

    /** T26: la última cuenta objetivo que se pidió o se autenticó. */
    @Volatile
    private var ultimaCuentaConocida: String? = null

    /** Snapshot of the AngelPay account ID currently authenticated, or null. */
    fun getCurrentAngelPayAccountId(): String? = currentAngelPayAccountId

    // ── T26: recuperación sola tras arrancar sin red ──────────────────────────

    /**
     * D9 (N86, 3-nov): la red se cayó DENTRO de elegir el comercio. El SDK ya guardó su token y falló en su post-auth, así
     * que dice «autenticado» con una sesión a medias, y el token de selección ya se perdió. No es una sesión viva que
     * proteger: ningún cobro pudo arrancar sobre ella. Sin esto, «Reintentar» contestaba NO_ATORADA y la Nexgo seguía sin
     * tarjeta hasta matar la app. Dura hasta el siguiente login ([authenticateWithCreds]).
     */
    @Volatile
    private var seleccionInconclusa = false

    /**
     * ¿La auth quedó atorada de una forma que la recuperación de fondo puede arreglar?
     * Sólo un error recuperable ([AuthErrorKind.recuperableEnFondo]) o sin autenticar, Y
     * sin sesión del SDK (o con una a medias, [seleccionInconclusa]): una sesión viva nunca se
     * toca desde el fondo. Si ni siquiera se puede preguntar al SDK, se asume que SÍ hay sesión
     * (lado seguro).
     */
    fun estaAtorada(): Boolean {
        val estado = _state.value
        val recuperable = estado is AngelPayAuthState.Unauthenticated ||
            (estado is AngelPayAuthState.AuthError && estado.kind.recuperableEnFondo)
        return recuperable && (seleccionInconclusa || !runCatching { sdkGateway.isAuthenticated() }.getOrDefault(true))
    }

    /**
     * Para [AngelPayAuthRecovery], que YA tomó [candadoDeSesion]: re-autentica SÓLO si, con el
     * [nucleo] tomado, sigue atorada y no hay cobro en curso.
     *
     * Nunca la primaria en un venue con varias cuentas (incidente de Amaena): vuelve a la
     * última cuenta pedida o autenticada; si no
     * hay ninguna y el venue tiene (o podría tener) más de una cuenta, NO autentica —queda
     * «requiere auth» y el cobro autenticará la cuenta que el cajero elija—. Sólo con una
     * cuenta usa el genérico, igual que el arranque. Nunca `switchAccount` ni el logout de
     * una sesión viva (la condición de arriba garantiza que no la hay; la de una selección a
     * medias sí se cierra, ver [seleccionInconclusa]).
     */
    suspend fun recuperarSiSigueAtorada(
        pantallaDeCobroQuieta: Boolean = false,
        cuentaDelComercioElegido: String? = null,
    ): IntentoDeRecuperacion = trabajandoEnLaCuenta {
        if (!estaAtorada()) return@trabajandoEnLaCuenta IntentoDeRecuperacion.NoAtorada
        val cobro = paymentStateProvider.isCharging() ||
            (!pantallaDeCobroQuieta && paymentStateProvider.isChargeAttemptActive())
        if (cobro) return@trabajandoEnLaCuenta IntentoDeRecuperacion.CobroEnCurso
        val estado = _state.value
        val tipo = (estado as? AngelPayAuthState.AuthError)?.kind?.name ?: "NO_AUTENTICADA"
        val desde = atoradaDesdeMs
        val objetivo = cuentaDelComercioElegido?.let { ObjetivoDeRecuperacion.Cuenta(it) } ?: objetivoDeRecuperacion()
        Timber.tag(LOG_TAG).i("Recuperación sola: tipo=$tipo objetivo=$objetivo")
        val cuenta = when (objetivo) {
            is ObjetivoDeRecuperacion.Cuenta -> objetivo.accountId
            ObjetivoDeRecuperacion.UnicaCuenta -> null
            ObjetivoDeRecuperacion.Ninguno -> {
                // Sólo se marca «requiere auth»: el cobro autenticará la cuenta que el cajero elija
                // (y el «Reintentar» del banner manda la del comercio elegido en pantalla).
                _state.value = AngelPayAuthState.Unauthenticated
                return@trabajandoEnLaCuenta IntentoDeRecuperacion.SinCuentaSegura
            }
        }
        enRecuperacion = true
        val resultado = try {
            if (cuenta != null) ensureAuthenticatedAsLocked(cuenta, esperaCorta = true) else ensureAuthenticatedLocked(esperaCorta = true)
        } finally {
            enRecuperacion = false
        }
        IntentoDeRecuperacion.Hecho(resultado = resultado, tipo = tipo, atoradaDesdeMs = desde)
    }

    /** A qué cuenta puede volver la recuperación sin arriesgar la primaria. Exige [nucleo] tomado. */
    private suspend fun objetivoDeRecuperacion(): ObjetivoDeRecuperacion {
        ultimaCuentaConocida?.let { return ObjetivoDeRecuperacion.Cuenta(it) }
        var cuentas = cuentasConocidas()
        if (cuentas == null) {
            // Sin config en caché no se sabe cuántas cuentas hay: se lee una vez.
            refrescarConfigParaAuth()
            cuentas = cuentasConocidas()
        }
        // No se sabe cuántas cuentas hay (sigue sin config): no se adivina.
        if (cuentas == null) return ObjetivoDeRecuperacion.Ninguno
        return if (cuentas <= 1) ObjetivoDeRecuperacion.UnicaCuenta else ObjetivoDeRecuperacion.Ninguno
    }

    /** Cuántas cuentas AngelPay trae la config en caché; null si todavía no hay config. */
    private fun cuentasConocidas(): Int? {
        val lista = terminalConfigRepository.getCachedAngelPayAccounts()
        if (lista.isNotEmpty()) return lista.size
        return if (terminalConfigRepository.getCachedAngelPayAuth() != null) 1 else null
    }

    /**
     * T26 — FETCH_ANGELPAY_MERCHANTS (comando del panel) con el MISMO candado que el cobro:
     * sólo entra si nadie es dueño de la sesión y no hay cobro en curso. Antes el comando
     * podía llegar en la ventana «auth del cobro → lanzamiento» y dejar la sesión en otra
     * cuenta (switchAccount hace logout).
     */
    suspend fun refrescarComerciosParaElPanel(targetAccountId: String?): Result<Unit> {
        if (!candadoDeSesion.tryLock()) {
            return Result.failure(IllegalStateException("Cobro en curso en la terminal — reintenta en unos segundos"))
        }
        try {
            if (hayCobroEnCurso()) {
                return Result.failure(IllegalStateException("Cobro en curso en la terminal — reintenta en unos segundos"))
            }
            if (!targetAccountId.isNullOrBlank()) {
                val cambio = switchAccount(targetAccountId, reportMerchants = true)
                if (cambio.isFailure) {
                    val detalle = cambio.exceptionOrNull()?.message ?: "switchAccount failed"
                    return Result.failure(IllegalStateException("No se pudo cambiar a cuenta AngelPay $targetAccountId: $detalle"))
                }
            }
            val auth = ensureAuthenticated(reportMerchants = true)
            if (auth.isFailure) {
                val detalle = auth.exceptionOrNull()?.message ?: "auth failed"
                return Result.failure(IllegalStateException("AngelPay auth failed: $detalle"))
            }
            return Result.success(Unit)
        } finally {
            candadoDeSesion.unlock()
        }
    }

    /**
     * Aviso dispara-y-olvida al servidor de que la terminal estuvo atorada (cuánto, por qué y
     * qué la despertó). Va por `report-validation` porque es el único canal de la cuenta; el
     * `AUTHENTICATED` de la auth ya salió antes, así que en el panel queda como «último error».
     */
    suspend fun reportarAtoradaRecuperada(texto: String) {
        Timber.tag(LOG_TAG).i("Auth recuperada: $texto")
        runCatching { crashlytics.log("[AngelPay/Auth] recuperada: $texto") }
        reportValidation(currentAngelPayAccountId, success = false, error = texto)
    }

    /**
     * Único punto que deja la auth en [AngelPayAuthState.AuthError] por una falla de auth.
     * Reporta a Crashlytics UNA excepción tipada con su causa y actualiza la llave
     * `angelpay_auth_state` — sólo al empezar la racha o al cambiar de tipo, para que un
     * reintento que falla igual no llene Crashlytics.
     */
    private fun fallar(kind: AuthErrorKind, mensaje: String, causa: Throwable?): AngelPayAuthFailure {
        val falla = AngelPayAuthFailure(kind, mensaje, causa)
        val nuevaRacha = atoradaDesdeMs == null
        val desde = atoradaDesdeMs ?: clock.nowMs().also { atoradaDesdeMs = it }
        val cambioDeTipo = ultimoTipoAtorada != kind
        ultimoTipoAtorada = kind
        contestarError(AngelPayAuthState.AuthError(mensaje, kind))
        if (nuevaRacha || cambioDeTipo) {
            runCatching {
                crashlytics.setCustomKey(
                    CrashlyticsContext.KEY_ANGELPAY_AUTH_STATE,
                    "${kind.name} desde=${java.time.Instant.ofEpochMilli(desde)}",
                )
                crashlytics.recordException(falla)
            }
        }
        return falla
    }

    /** El único punto que publica «error»: apaga [cuentaEnTrabajo] antes, porque ya nadie está intentando entrar. */
    private fun contestarError(error: AngelPayAuthState.AuthError) {
        _cuentaEnTrabajo.value = false
        _state.value = error
    }

    /** T26: la auth salió bien — termina la racha de error, si la había. */
    private fun salirDeAtorada() {
        if (atoradaDesdeMs == null && ultimoTipoAtorada == null) return
        atoradaDesdeMs = null
        ultimoTipoAtorada = null
        runCatching {
            crashlytics.setCustomKey(
                CrashlyticsContext.KEY_ANGELPAY_AUTH_STATE,
                "OK desde=${java.time.Instant.ofEpochMilli(clock.nowMs())}",
            )
        }
    }

    /** Self-heal de config: null = se leyó bien; si no, la causa (red, 5xx, 404…). */
    private suspend fun refrescarConfigParaAuth(): Throwable? = try {
        terminalConfigRepository.fetchConfig(deviceInfoManager.getSerialNumber()).exceptionOrNull()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        error
    }

    /**
     * Lazy + idempotent. Resolves creds, drives `authenticateSimple` with retries,
     * and either transitions to [AngelPayAuthState.Authenticated] (running config
     * validation as a side-effect) or to [AngelPayAuthState.SelectingMerchant]
     * (waiting for the cashier to finish the initial pick via
     * [completeMerchantSelection]).
     */
    /**
     * @param reportMerchants When `true`, fires
     *   `POST /tpv/angelpay/report-discovered-merchants` to the backend
     *   after a successful auth. Default `false` keeps the TPV silent on
     *   spontaneous auth flows (reboot, screen entry, payment-start
     *   pre-flight) so the backend's `MerchantAccount` table is NEVER
     *   mutated as a side-effect of normal TPV operation.
     *
     *   The only path that should pass `true` is the explicit
     *   `FETCH_ANGELPAY_MERCHANTS` command dispatched from the dashboard
     *   ([com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutor.executeFetchAngelPayMerchants]).
     *   That keeps merchant discovery a deliberate, audit-able action
     *   instead of an opaque side-effect — solves the "reboot recreates
     *   merchants we just cleaned up" loop reported 2026-05-28.
     *
     *   [reportValidation] (auth ok/fail telemetry) is NOT gated by this
     *   flag — it doesn't create merchant rows, just records observability.
     * @param esperaCorta `true` si nadie va a cobrar todavía (al arrancar): la configuración se espera [TOPE_DE_LA_CONFIG_MS]
     *   y no más. Antes de cobrar con tarjeta va `false`: ahí se revisa con la fresca (hz:f423222d:D3).
     */
    suspend fun ensureAuthenticated(reportMerchants: Boolean = false, esperaCorta: Boolean = false): Result<Unit> =
        trabajandoEnLaCuenta { ensureAuthenticatedLocked(reportMerchants, esperaCorta) }

    /** Cuerpo de [ensureAuthenticated]. Exige [nucleo] tomado (T26). */
    private suspend fun ensureAuthenticatedLocked(reportMerchants: Boolean = false, esperaCorta: Boolean = false): Result<Unit> {
        Timber.tag(LOG_TAG).i("ensureAuthenticated() called")
        // D9: una selección a medias se rehace con SU cuenta; por aquí abajo caería al genérico (la primaria).
        if (seleccionInconclusa) currentAngelPayAccountId?.let { return ensureAuthenticatedAsLocked(it, esperaCorta) }
        if (sdkGateway.isAuthenticated()) {
            // Probe SDK session health BEFORE trusting the cached auth flag.
            // An "authenticated" session with 0 merchants is a stale/broken
            // session — observed 2026-05-20 after app reinstall + venue
            // recreation, where the SDK kept its token but lost its merchant
            // list. Short-circuiting on a stale session would report 0
            // merchants to the backend, leaving FETCH_ANGELPAY_MERCHANTS
            // "succeed-but-empty" and the dashboard spinner stuck at 90s.
            val cachedMerchants = runCatching { sdkGateway.getUserMerchants().getOrNull() }.getOrNull()
            if (cachedMerchants.isNullOrEmpty() || currentAngelPayAccountId == null) {
                // Un comercio compartido no acredita el login de una sesión que sobrevivió al proceso.
                Timber.tag(LOG_TAG).w("SDK cached session without accredited identity or merchants — forcing explicit auth")
                currentAngelPayAccountId = null
                runCatching { sdkGateway.logout() }
                merchantRepository.clearActive()
                // Fall through to the credential-resolve + authenticate path.
            } else {
                Timber.tag(LOG_TAG).i("SDK already authenticated with ${cachedMerchants.size} merchants — short-circuit to Authenticated state")
                _state.value = AngelPayAuthState.Authenticated
                salirDeAtorada()

                Timber.tag(LOG_TAG).i("SDK session merchants (cached auth): ${cachedMerchants.size} total — " +
                    cachedMerchants.joinToString { "${it.id}=${it.name}(afil=${it.affiliationNumber}, active=${it.isActive})" })
                runCatching {
                    val session = sdkGateway.getSessionInfo()
                    if (session != null) {
                        Timber.tag(LOG_TAG).i("SDK session info: userId=${session.userId}, merchantName=${session.merchantName}, affiliation=${session.affiliation}")
                    }
                }

                // Seed the active merchant so the payment screen can pre-select
                // it without waiting for the optional "report merchants" feature.
                // Must come BEFORE reportDiscoveredMerchantsIfPossible so the
                // StateFlow is populated even when reportApi is null (the common
                // case on terminals that skipped Task 38 wiring).
                merchantRepository.seedActiveMerchantFromSession(cachedMerchants)

                // ⚠️ ORDER MATTERS: report FIRST so backend creates merchants +
                // auto-assigns to slots, THEN refresh terminal config so the new
                // merchants are in the cache, THEN validate against the fresh
                // intersection. Doing validation first always fails on first auth
                // because backend hasn't seen the SDK's merchant list yet.
                if (reportMerchants) {
                    reportDiscoveredMerchantsIfPossible()
                }
                runConfigValidation(laFrescaLlego = refreshTerminalConfigQuietly(esperaCorta))
                return Result.success(Unit)
            }
        }

        Timber.tag(LOG_TAG).i("SDK not authenticated yet → resolving credentials")
        var credsResult = credentialResolver.resolve()
        var fallaRefresco: Throwable? = null

        // Self-heal: if the cache doesn't have backend creds, force a fresh fetch
        // and retry once. The cache may be empty for legitimate reasons:
        //   - The first config fetch (MainActivity startup) ran without a user session
        //     and the backend gated angelpayAuth on auth, so the response was empty.
        //   - AppNavigation post-login fetch was skipped because the user's session
        //     was restored from SecureStorage (no fresh login event).
        //   - The cache was invalidated and not refreshed yet.
        // This makes auth resilient to fetch timing instead of relying on every caller
        // to remember to refresh the config first.
        if (credsResult.isFailure) {
            Timber.tag(LOG_TAG).w("Resolver returned failure on first try — forcing terminal config refresh and retrying")
            fallaRefresco = refrescarConfigParaAuth()
            if (fallaRefresco == null) {
                Timber.tag(LOG_TAG).i("Self-heal fetch succeeded — retrying resolver")
            } else {
                Timber.tag(LOG_TAG).e(fallaRefresco, "Self-heal fetch FAILED — resolver will fail again")
            }
            credsResult = credentialResolver.resolve()
        }

        if (credsResult.isFailure) {
            val err = credsResult.exceptionOrNull()
                ?: IllegalStateException("Missing AngelPay credentials")
            Timber.tag(LOG_TAG).e(err, "Credential resolver FAILED after self-heal retry → AuthError state. " +
                "Backend still didn't return angelpayAuth. Verify: " +
                "(a) dashboard shows AngelPay account ACTIVE for this venue, " +
                "(b) the venue this terminal belongs to matches the venue with the AngelPay account, " +
                "(c) BuildConfig.ANGELPAY_QA_* are empty (expected post-Task-21).")
            // T26: tres causas distintas, antes todas «credentials missing».
            return when {
                fallaRefresco != null && esFallaDeRed(fallaRefresco) -> Result.failure(
                    fallar(AuthErrorKind.SIN_RED, "Sin conexión: no se pudo leer la config de AngelPay", fallaRefresco),
                )
                fallaRefresco != null -> Result.failure(
                    fallar(AuthErrorKind.OTHER, "No se pudo leer la config de AngelPay", fallaRefresco),
                )
                else -> {
                    // La config SÍ se leyó y no trae credenciales: se conserva el error de siempre.
                    fallar(AuthErrorKind.SIN_CREDENCIALES, "Sin credenciales de AngelPay en el panel", err)
                    Result.failure(err)
                }
            }
        }
        val creds = credsResult.getOrThrow()
        return authenticateWithCreds(creds, reportMerchants, esperaCorta)
    }

    /**
     * Core authenticate body extracted so both [ensureAuthenticated] and
     * [switchAccount] can share the exact same `authenticateSimple` + 3-retry
     * backoff + state-machine + post-auth report/refresh/validate sequence.
     *
     * Transitions [_state] and updates [currentAngelPayAccountId] on success.
     * Surfaces [AngelPayAuthState.AuthError] + records to Crashlytics on
     * failure — never throws.
     */
    private suspend fun authenticateWithCreds(
        creds: AngelPayCreds,
        reportMerchants: Boolean = false,
        esperaCorta: Boolean = false,
    ): Result<Unit> {
        seleccionInconclusa = false
        Timber.tag(LOG_TAG).i("authenticateWithCreds(source=${creds.source}, accountId=${creds.accountId}, email=${creds.email}, env=${creds.environment}) → calling authenticateSimple")

        currentAngelPayAccountId = null
        // T26: la recuperación de fondo tiene su propio estado (no apaga el Efectivo).
        _state.value = if (enRecuperacion) AngelPayAuthState.Recuperando else AngelPayAuthState.Authenticating

        // 5 attempts with longer backoff (1s → 3s → 5s → 10s → 20s, ~39s total).
        // AngelPay QA `initKeys` endpoint occasionally takes 15+ sec under load;
        // the previous 3-attempt schedule (500ms+1s+2s = 3.5s) bailed before the
        // server recovered. Reported: 2026-05-19 timeout on contacto@avoqado.io.
        val authResult = try {
            retryWithBackoff(maxAttempts = 5) {
                sdkGateway.authenticateSimple(creds.email, creds.pin)
            }
        } catch (cancelada: CancellationException) {
            // D7 (Codex r1 #1): el cajero salió o la pantalla murió a media espera. Sin esto quedaba
            // Authenticating para siempre (Tarjeta y Efectivo apagados) y T26 no lo recupera;
            // Unauthenticated sí lo recuperan T26 y la auth previa del siguiente cobro.
            _state.value = AngelPayAuthState.Unauthenticated
            throw cancelada
        }

        return authResult.fold(
            onSuccess = { sdkResult ->
                when (sdkResult) {
                    is AuthenticateSimpleResult.Success -> {
                        Timber.tag(LOG_TAG).i("authenticateSimple → Success (single-merchant flow). Transitioning to Authenticated.")
                        _state.value = AngelPayAuthState.Authenticated
                        salirDeAtorada()
                        currentAngelPayAccountId = creds.accountId
                        reportValidation(creds.accountId, success = true)
                        // Seed the active merchant from the live SDK session so the
                        // payment screen can pre-select it. getUserMerchants() is a
                        // cheap in-memory read here (the SDK just authed); wrapped in
                        // runCatching so a transient SDK hiccup can't block auth.
                        runCatching {
                            sdkGateway.getUserMerchants().getOrNull()?.let {
                                merchantRepository.seedActiveMerchantFromSession(it)
                            }
                        }
                        // ⚠️ ORDER MATTERS — see comment in `isAuthenticated`
                        // short-circuit branch. Report first → refresh config →
                        // then validate against fresh intersection.
                        if (reportMerchants) {
                            reportDiscoveredMerchantsIfPossible()
                        }
                        runConfigValidation(laFrescaLlego = refreshTerminalConfigQuietly(esperaCorta))
                        Result.success(Unit)
                    }
                    is AuthenticateSimpleResult.MerchantSelectionRequired -> {
                        Timber.tag(LOG_TAG).i("authenticateSimple → MerchantSelectionRequired with ${sdkResult.merchants.size} merchants: " +
                            sdkResult.merchants.joinToString { "${it.id}=${it.name}(${it.afiliationNumber})" })
                        currentAngelPayAccountId = creds.accountId
                        _state.value = AngelPayAuthState.SelectingMerchant(
                            merchants = sdkResult.merchants,
                            temporaryToken = sdkResult.temporaryToken,
                        )
                        salirDeAtorada()
                        // NOTE: `reportValidation(AUTHENTICATED)` deliberately NOT
                        // called here. The SDK has a session but no merchant is
                        // selected yet → `getSessionInfo()?.userId` returns null →
                        // backend 400s with "externalUserId (number) required for
                        // AUTHENTICATED state". The discovered-merchants report
                        // below is the meaningful signal for the dashboard
                        // pre-selection; the AUTHENTICATED state report fires in
                        // `completeMerchantSelection` once a merchant is actually
                        // selected and the SDK populates `getSessionInfo()`.
                        // Reproduced 2026-05-20 — ventas@avoqado.io returns
                        // MerchantSelectionRequired(2 merchants), backend 400 on
                        // every FETCH_ANGELPAY_MERCHANTS.
                        // Multi-AngelPay accounts per venue (2026-05-19): report
                        // the merchants AngelPay returned even though the SDK is
                        // still in "selecting merchant" state. The cashier-side
                        // selection completes the SDK session, but the dashboard
                        // operator needs visibility on what merchants this
                        // account has access to RIGHT NOW (so they can approve /
                        // assign to slots before the TPV cashier ever picks).
                        // Previously the report only fired in the Success branch
                        // → multi-merchant accounts left the backend blind. The
                        // discovered list is in `sdkResult.merchants` so we
                        // don't need to call `getUserMerchants()` separately.
                        if (reportMerchants) {
                            reportDiscoveredMerchantsFromList(creds.accountId, sdkResult.merchants)
                        }
                        refreshTerminalConfigQuietly(esperaCorta)
                        Result.success(Unit)
                    }
                }
            },
            onFailure = { err ->
                Timber.tag(LOG_TAG).e(err, "authenticateSimple FAILED after 3 retries → AuthError state")
                // T26: el fallo de TRANSPORTE (sin red, DNS, timeout) es recuperable solo.
                val kind = if (esFallaDeRed(err)) AuthErrorKind.SIN_RED else AuthErrorKind.OTHER
                fallar(kind, err.message ?: "Unknown auth error", err)
                reportValidation(creds.accountId, success = false, error = err.message)
                Result.failure(err)
            },
        )
    }

    /**
     * Switch the SDK to a DIFFERENT AngelPay account (different email/PIN
     * login). Multi-AngelPay accounts per venue (2026-05-18).
     *
     *  - Idempotent: no-op + Result.success when [accountId] equals the
     *    [currentAngelPayAccountId].
     *  - Resolves creds for the target [accountId] via
     *    [AngelPayCredentialResolver.resolveByAccountId].
     *  - Logs out the current SDK session, then re-authenticates via the
     *    shared [authenticateWithCreds] helper (same 3-retry backoff +
     *    state-machine + report/refresh/validate as [ensureAuthenticated]).
     *  - Updates [_state] and [currentAngelPayAccountId] on success.
     *  - Surfaces failure via [AngelPayAuthState.AuthError] AND returns
     *    `Result.failure(err)` for the caller to render. Never crashes.
     */
    /**
     * @param reportMerchants See [ensureAuthenticated] — same semantics.
     *   Default `false` so cashier-driven account switches in the merchant
     *   selector (`AngelPayPaymentViewModel.selectMerchant`) stay silent
     *   on the backend. Only the dashboard's `FETCH_ANGELPAY_MERCHANTS`
     *   command should pass `true`.
     */
    suspend fun switchAccount(
        accountId: String,
        reportMerchants: Boolean = false,
    ): Result<Unit> = trabajandoEnLaCuenta { switchAccountLocked(accountId, reportMerchants) }

    /** Cuerpo de [switchAccount]. Exige [nucleo] tomado (T26). */
    private suspend fun switchAccountLocked(
        accountId: String,
        reportMerchants: Boolean,
    ): Result<Unit> {
        // 🛡️ P1 fix (2026-07-09): a dashboard FETCH_ANGELPAY_MERCHANTS command can
        // land mid-charge (commands arrive via heartbeat/socket regardless of what
        // the cashier is doing). switchAccount logs the SDK session out, which would
        // kill the in-flight payment with an ambiguous post-auth outcome. Reject and
        // let the dashboard retry once the charge settles.
        if (paymentStateProvider.isCharging()) {
            val err = IllegalStateException(
                "Cobro en curso — no se puede cambiar la cuenta AngelPay durante un pago",
            )
            Timber.tag(LOG_TAG).w("switchAccount($accountId) rejected: ${err.message}")
            return Result.failure(err)
        }
        if (currentAngelPayAccountId == accountId && sdkGateway.isAuthenticated() && !seleccionInconclusa) {
            // Probe SDK session health before trusting the no-op. Same reasoning
            // as `ensureAuthenticated`'s short-circuit: an "authenticated" session
            // with 0 merchants is stale (observed 2026-05-20 after reinstall +
            // venue recreation). A no-op here means FETCH_ANGELPAY_MERCHANTS
            // reports 0 merchants and the dashboard spinner sits at 90s.
            val cachedMerchants = runCatching { sdkGateway.getUserMerchants().getOrNull() }.getOrNull()
            if (!cachedMerchants.isNullOrEmpty()) {
                Timber.tag(LOG_TAG).i("switchAccount($accountId) — already on this account, SDK session has ${cachedMerchants.size} merchants, no-op")
                return Result.success(Unit)
            }
            Timber.tag(LOG_TAG).w("switchAccount($accountId) — already on this account but SDK session has 0 merchants — forcing full re-auth")
            currentAngelPayAccountId = null
            runCatching { sdkGateway.logout() }
            merchantRepository.clearActive()
            // Fall through to the credential-resolve + authenticate path below.
        }
        Timber.tag(LOG_TAG).i("switchAccount: $currentAngelPayAccountId → $accountId")
        ultimaCuentaConocida = accountId

        // Self-heal: if the requested accountId isn't in the cached config's
        // angelpayAccounts list, force a terminal-config refetch and retry
        // ONCE. Symmetric to the self-heal in `ensureAuthenticated` (line 148+).
        // Triggers in two real scenarios:
        //   1. Operator adds an AngelPay account in dashboard AFTER the TPV's
        //      last config fetch — cache is stale until next heartbeat refresh.
        //      Without this, the FETCH_ANGELPAY_MERCHANTS command for the new
        //      account fails with MissingAngelPayCredsError, the dashboard
        //      spinner times out at 90s, and the operator thinks the system
        //      is broken when really the cache just needs a poke.
        //   2. Venue was re-created/migrated — accountIds in the new venue
        //      don't match the TPV's pre-migration cache. Same self-heal path.
        // Reproduced 2026-05-20 on venue `cmpe64yq2001f9k92m0lbhmf4` (post-
        // venue-recreation) with accountId `cmpe6s63400119k3y9euvmf70`.
        var credsResult = credentialResolver.resolveByAccountId(accountId)
        var fallaRefresco: Throwable? = null
        if (credsResult.isFailure) {
            Timber.tag(LOG_TAG).w("switchAccount: resolveByAccountId($accountId) miss on first try — refreshing terminal config and retrying")
            fallaRefresco = refrescarConfigParaAuth()
            if (fallaRefresco == null) {
                Timber.tag(LOG_TAG).i("Self-heal config refresh succeeded — retrying resolver")
            } else {
                Timber.tag(LOG_TAG).e(fallaRefresco, "Self-heal config refresh FAILED — resolver will fail again")
            }
            credsResult = credentialResolver.resolveByAccountId(accountId)
        }
        if (credsResult.isFailure) {
            val err = credsResult.exceptionOrNull()
                ?: IllegalStateException("AngelPay account $accountId not found in cached config")
            Timber.tag(LOG_TAG).e(err, "switchAccount: resolveByAccountId failed AFTER self-heal retry → AuthError. " +
                "Backend did not return this accountId in the angelpayAccounts list. Verify: " +
                "(a) the AngelPayUserAccount row exists and is ACTIVE, " +
                "(b) it belongs to the SAME venue as this terminal, " +
                "(c) the terminal config response includes the angelpayAccounts array.")
            val falla = when {
                fallaRefresco != null && esFallaDeRed(fallaRefresco) ->
                    fallar(AuthErrorKind.SIN_RED, "Sin conexión: no se pudo confirmar la cuenta de AngelPay", fallaRefresco)
                fallaRefresco != null ->
                    fallar(AuthErrorKind.OTHER, "No se pudo leer la config de AngelPay", fallaRefresco)
                else ->
                    fallar(AuthErrorKind.CUENTA_NO_EN_CONFIG, "La cuenta AngelPay del comercio no está en el panel", err)
            }
            return Result.failure(falla)
        }
        val creds = credsResult.getOrThrow()

        // Logout BEFORE re-authenticating so the SDK doesn't reject the call as
        // already-authenticated. `logout()` is idempotent + clears the in-memory
        // JWT; the next `authenticateSimple` establishes a fresh session.
        runCatching { sdkGateway.logout() }
        merchantRepository.clearActive()

        return authenticateWithCreds(creds, reportMerchants, esperaCorta = !reportMerchants)
    }

    /**
     * Finalize the initial merchant pick after [AngelPayAuthState.SelectingMerchant].
     * Delegates the SDK call + cache write to [AngelPayMerchantRepository], then runs
     * the post-auth config validation just like [ensureAuthenticated]'s success path.
     */
    /**
     * @param reportMerchants See [ensureAuthenticated] — same semantics.
     *   Default `false`: cashier-driven merchant picks never mutate the
     *   backend's `MerchantAccount` table. Today this is *only* invoked
     *   from the cashier UI ([com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentViewModel.selectMerchant]),
     *   so default-false is correct. Param exists for future symmetry if
     *   the dashboard ever dispatches a "complete merchant selection"
     *   command.
     */
    suspend fun completeMerchantSelection(
        merchantId: Int,
        temporaryToken: String,
        reportMerchants: Boolean = false,
    ): Result<Unit> = trabajandoEnLaCuenta {
        var result = merchantRepository.completeInitialSelection(merchantId, temporaryToken)
        // D7 (27-oct-2026, N86 real): el token de selección vence a los pocos minutos y se pidió al
        // arrancar. Un login nuevo de la MISMA cuenta trae otro y se elige UNA vez más. Es antes de
        // abrir el lector: nada se cobró. Sin red no se reintenta (lo recupera T26).
        if (result.isFailure && !esFallaDeRed(result.exceptionOrNull())) {
            val cuenta = currentAngelPayAccountId
            // Regla de Amaena: sin cuenta conocida, o si ya no resuelve, nunca el genérico (la primaria).
            val creds = cuenta?.let { credentialResolver.resolveByAccountId(it).getOrNull() }
            if (creds != null) {
                Timber.tag(LOG_TAG).w(
                    "completeMerchantSelection($merchantId): selección rechazada (${result.exceptionOrNull()?.message}) — login nuevo de $cuenta",
                )
                runCatching { sdkGateway.logout() }
                merchantRepository.clearActive()
                authenticateWithCreds(creds, esperaCorta = true)
                val tokenNuevo = (_state.value as? AngelPayAuthState.SelectingMerchant)?.temporaryToken
                if (tokenNuevo != null) {
                    result = merchantRepository.completeInitialSelection(merchantId, tokenNuevo)
                } else {
                    // El login nuevo ya no pide elegir: su estado manda (Codex r1 #2). Con el mismo comercio
                    // activo y un estado que cobra, ya quedó elegido; si no, se falla sin pisar ese estado.
                    val estado = _state.value
                    val cobra = estado is AngelPayAuthState.Authenticated || estado is AngelPayAuthState.ConfigMismatchBanner
                    return@trabajandoEnLaCuenta if (cobra && merchantRepository.activeAngelPayMerchantId.value == merchantId) {
                        Result.success(Unit)
                    } else {
                        result
                    }
                }
            }
        }
        if (result.isSuccess) {
            _state.value = AngelPayAuthState.Authenticated
            salirDeAtorada()
            // Now the SDK has a fully-authenticated session with externalUserId
            // populated — fire the deferred validation report that we skipped
            // in the MerchantSelectionRequired branch of authenticateWithCreds.
            reportValidation(currentAngelPayAccountId, success = true)
            // ⚠️ ORDER MATTERS — same reasoning as `ensureAuthenticated`'s
            // Success branch: report first so backend creates+assigns merchants,
            // refresh config so cache has them, then validate.
            if (reportMerchants) {
                reportDiscoveredMerchantsIfPossible()
            }
            runConfigValidation(laFrescaLlego = refreshTerminalConfigQuietly(esperaCorta = !reportMerchants))
        } else {
            val err = result.exceptionOrNull()
            val kind = if (esFallaDeRed(err)) AuthErrorKind.SIN_RED else AuthErrorKind.OTHER
            seleccionInconclusa = kind == AuthErrorKind.SIN_RED
            fallar(kind, err?.message ?: "Merchant selection failed", err)
        }
        result
    }

    /**
     * Mid-payment recovery hook — called by the payment flow when it catches
     * [AngelPayAuthExpiredError]. Forces a clean logout + one re-auth attempt;
     * the caller (PaymentViewModel) decides whether to retry the charge.
     */
    suspend fun handleAuthExpiry(): Result<Unit> = trabajandoEnLaCuenta {
        // Incidente Amaena (2026-07-29): recuerda a qué cuenta pertenecía la sesión muerta
        // ANTES de limpiar. `ensureAuthenticated()` a secas re-autentica la cuenta PRIMARIA
        // del venue (angelpayAccounts[0] del config) — en venues multi-cuenta eso cambiaba
        // de afiliación en silencio a media venta: el cobro salía por la primaria y el
        // registro llevaba el merchant seleccionado en la UI.
        val previousAccountId = currentAngelPayAccountId
        sdkGateway.logout()
        merchantRepository.clearActive()
        currentAngelPayAccountId = null
        seleccionInconclusa = false
        _state.value = AngelPayAuthState.Unauthenticated
        if (previousAccountId != null) {
            ensureAuthenticatedAsLocked(previousAccountId)
        } else {
            ensureAuthenticatedLocked()
        }
    }

    /**
     * Como [ensureAuthenticated], pero garantiza que la sesión resultante pertenezca a
     * [accountId] (Avoqado `AngelPayUserAccount.id`) — no a la primaria del venue.
     *
     * Incidente Amaena (2026-07-29): toda re-auth "genérica" aterriza en la primaria
     * (`angelpayAccounts[0]`). Los flujos de pago deben autenticar EXPLÍCITAMENTE la
     * cuenta del merchant seleccionado.
     *
     *  - Sesión viva y ya en [accountId] → delega en el short-circuit idempotente de
     *    [ensureAuthenticated] (validación de config incluida), sin re-credencializar.
     *  - Sesión viva pero de OTRA cuenta (o no mapeable) → logout + auth directa como
     *    [accountId].
     *  - Sesión muerta → auth directa como [accountId] (resolviendo por cuenta, con el
     *    mismo self-heal de config que [switchAccount]).
     *  - Cuenta ya no resoluble (borrada/desactivada en el backend) → falla sin autenticar
     *    otra cuenta: una primaria distinta no satisface el login elegido.
     *
     * Sin gate de `isCharging` a propósito: sus únicos call sites son el propio flujo de
     * pago (pre-lanzamiento y recuperación D308), donde "charging" describe ESTE intento
     * aún no lanzado/fallido — no hay cobro ajeno en vuelo que proteger.
     */
    suspend fun ensureAuthenticatedAs(accountId: String): Result<Unit> =
        trabajandoEnLaCuenta { ensureAuthenticatedAsLocked(accountId) }

    /** Cuerpo de [ensureAuthenticatedAs]. Exige [nucleo] tomado (T26). */
    private suspend fun ensureAuthenticatedAsLocked(accountId: String, esperaCorta: Boolean = false): Result<Unit> {
        ultimaCuentaConocida = accountId
        if (sdkGateway.isAuthenticated() && !seleccionInconclusa) {
            val cachedMerchants = runCatching { sdkGateway.getUserMerchants().getOrNull() }.getOrNull()
            if (!cachedMerchants.isNullOrEmpty()) {
                if (currentAngelPayAccountId == accountId) {
                    return ensureAuthenticatedLocked(esperaCorta = esperaCorta)
                }
                Timber.tag(LOG_TAG).w(
                    "ensureAuthenticatedAs($accountId): live session belongs to ${currentAngelPayAccountId ?: "unknown"} — re-authenticating as the target account",
                )
            }
        }

        var credsResult = credentialResolver.resolveByAccountId(accountId)
        var fallaRefresco: Throwable? = null
        if (credsResult.isFailure) {
            // Mismo self-heal que switchAccount: el cache de config puede estar frío.
            fallaRefresco = refrescarConfigParaAuth()
            credsResult = credentialResolver.resolveByAccountId(accountId)
        }
        if (credsResult.isFailure && fallaRefresco != null && esFallaDeRed(fallaRefresco)) {
            // 🔴 T26 / regla de Amaena: sin red NO se puede afirmar que la cuenta del comercio
            // ya no existe. Caer a la primaria aquí autenticaba OTRA afiliación a media venta
            // (el candado de alineación lo frenaba, pero la terminal quedaba en la cuenta
            // equivocada). Se falla con SIN_RED y la recuperación vuelve a ESTA cuenta.
            Timber.tag(LOG_TAG).e(
                fallaRefresco,
                "ensureAuthenticatedAs($accountId): sin red — NO se cae a la primaria",
            )
            return Result.failure(
                fallar(AuthErrorKind.SIN_RED, "Sin conexión: no se pudo confirmar la cuenta de AngelPay", fallaRefresco),
            )
        }
        if (credsResult.isFailure) {
            val error = credsResult.exceptionOrNull()
            val kind = if (fallaRefresco != null) AuthErrorKind.OTHER else AuthErrorKind.CUENTA_NO_EN_CONFIG
            return Result.failure(
                fallar(kind, "La cuenta AngelPay del comercio no está disponible en el panel", error),
            )
        }

        runCatching { sdkGateway.logout() }
        merchantRepository.clearActive()
        currentAngelPayAccountId = null
        return authenticateWithCreds(credsResult.getOrThrow(), esperaCorta = esperaCorta)
    }

    /** Sólo devuelve una identidad acreditada por auth en este proceso; nunca la deduce por comercio. */
    suspend fun deriveSessionAccountId(): String? = nucleo.withLock {
        if (sdkGateway.isAuthenticated()) currentAngelPayAccountId else null
    }

    /** Manual logout — clears SDK + active merchant + state flow. Idempotent. */
    fun logout() {
        sdkGateway.logout()
        merchantRepository.clearActive()
        currentAngelPayAccountId = null
        _state.value = AngelPayAuthState.Unauthenticated
    }

    /**
     * Post-auth D5 intersection validation (spec §6.9, §18.4).
     *
     *   - `AllClear`  → keep [AngelPayAuthState.Authenticated], no banner
     *   - `PartialOperable` → emit [AngelPayAuthState.ConfigMismatchBanner]
     *     (payments still allowed against the operable subset)
     *   - `HardBlock` → transition to [AngelPayAuthState.AuthError]
     *     (payments blocked, operator banner)
     *
     * If no config is cached yet (cold start race), this is a no-op — the next
     * `fetchConfig()` heartbeat will surface drift later.
     *
     * [laFrescaLlego] `false` = se revisa con la guardada porque venció [TOPE_DE_LA_CONFIG_MS]. Si con ella no se podría cobrar, antes de
     * apagar la tarjeta sí se espera la fresca: un dato viejo la dejaba apagada hasta reiniciar la app (hz:f423222d:D3).
     */
    private suspend fun runConfigValidation(laFrescaLlego: Boolean) {
        val config = terminalConfigRepository.getCachedConfig() ?: return
        // Multi-AngelPay accounts per venue (2026-05-19): pass the current
        // SDK-session account ID so the validator scopes the intersection
        // check to JUST this account's merchants (and not merchants from
        // OTHER accounts in the same venue which would always look as
        // "drift" because the current SDK session can't see them).
        when (val result = configValidator.validate(config, currentAngelPayAccountId)) {
            is ValidationResult.AllClear -> { /* keep Authenticated */ }
            is ValidationResult.PartialOperable -> {
                if (!laFrescaLlego) return // deja cobrar, y con la guardada no se afirma que falten cuentas: lo dirá la siguiente revisión
                _state.value = AngelPayAuthState.ConfigMismatchBanner(
                    onlyInSdk = result.onlyInSdk,
                    onlyInAvoqado = result.onlyInAvoqado,
                )
                config.angelpayAuth?.accountId?.let { cuenta ->
                    val usuario = usuarioDeLaSesion()
                    avisarAlPanel {
                        reportApi?.reportValidation(
                            accountId = cuenta,
                            state = "CONFIG_MISMATCH",
                            externalUserId = usuario,
                            missingInAvoqado = result.onlyInSdk.toList(),
                            missingInSdk = result.onlyInAvoqado.toList(),
                        )
                    }
                }
            }
            is ValidationResult.HardBlock -> {
                if (laFrescaLlego) contestarError(AngelPayAuthState.AuthError(result.message))
                else {
                    refreshTerminalConfigQuietly(esperaCorta = false)
                    runConfigValidation(laFrescaLlego = true)
                }
            }
            is ValidationResult.Unavailable -> {
                // Transport failure querying the SDK — drift UNKNOWN. Keep the
                // current auth state; a transient network error must never
                // masquerade as a "config mismatch" hard block (P1 fix 2026-07-09).
                Timber.tag(LOG_TAG).w(
                    "Config validation unavailable (%s) — keeping current auth state",
                    result.reason,
                )
            }
        }
    }

    /**
     * Option B workaround: after successful auth (or merchant switch), fetch the
     * authoritative merchant list via `AngelPaySDK.getUserMerchants()` and POST
     * it to backend `/tpv/angelpay/report-discovered-merchants` so an admin can
     * approve any newly-visible merchants in the dashboard.
     *
     * Runs AFTER `runConfigValidation()` (config drift is the more critical signal
     * to surface first) and is fully fire-and-forget: any failure is swallowed
     * inside `runCatching` so it cannot disturb the cashier-facing auth state.
     */
    /**
     * Multi-AngelPay accounts per venue (2026-05-19) — report merchants
     * coming directly from `AuthenticateSimpleResult.MerchantSelectionRequired`.
     * Distinct from [reportDiscoveredMerchantsIfPossible] which calls
     * `getUserMerchants()` post-auth (only works AFTER a merchant is selected
     * — chicken-and-egg in the multi-merchant case). This helper accepts the
     * pre-selection merchant list AngelPay already sent us in the auth
     * response, so the backend learns about them BEFORE the cashier picks.
     */
    private suspend fun reportDiscoveredMerchantsFromList(
        accountId: String?,
        merchants: List<com.angelpay.angelpaysdk.models.MerchantOption>,
    ) {
        if (accountId == null) return
        runCatching {
            val api = reportApi ?: return@runCatching
            if (merchants.isEmpty()) return@runCatching
            api.reportDiscoveredMerchants(
                accountId = accountId,
                // MerchantOption (pre-selection list) has no isActive field —
                // pass `true` because AngelPay only returns merchants the user
                // can currently transact through. The richer MerchantSummary
                // (post-selection from getUserMerchants) DOES have isActive,
                // and the post-selection report path uses it. Note the typo
                // in `afiliationNumber` (single `f`) — that's AngelPay's
                // field name, not ours.
                merchants = merchants.map { m ->
                    DiscoveredMerchantDto(
                        angelpayId = m.id,
                        name = m.name,
                        affiliationNumber = m.afiliationNumber,
                        isActive = true,
                    )
                },
            )
        }
    }

    private suspend fun reportDiscoveredMerchantsIfPossible() {
        runCatching {
            val accountId = currentAngelPayAccountId ?: return@runCatching
            val api = reportApi ?: return@runCatching
            val merchantsResult = merchantRepository.fetchAndCacheMerchants()
            val merchants = merchantsResult.getOrNull() ?: return@runCatching
            if (merchants.isEmpty()) return@runCatching
            api.reportDiscoveredMerchants(
                accountId = accountId,
                merchants = merchants.map { m ->
                    DiscoveredMerchantDto(
                        angelpayId = m.id,
                        name = m.name,
                        affiliationNumber = m.affiliationNumber,
                        isActive = m.isActive,
                    )
                },
            )
        }
    }

    private fun reportValidation(
        accountId: String?,
        success: Boolean,
        error: String? = null,
    ) {
        if (accountId == null) return
        val usuario = usuarioDeLaSesion()
        avisarAlPanel {
            reportApi?.reportValidation(
                accountId = accountId,
                state = if (success) "AUTHENTICATED" else "AUTH_ERROR",
                externalUserId = usuario,
                error = error,
            )
        }
    }

    /** Se lee al avisar, no al mandar: para entonces la sesión puede ser de otra cuenta. */
    private fun usuarioDeLaSesion(): Int? = runCatching { sdkGateway.getSessionInfo()?.userId?.toIntOrNull() }.getOrNull()

    /**
     * hz:f423222d:D3: manda un aviso al panel sin que nadie lo espere: con el SERVIDOR callado tardaba 25 s con el efectivo apagado. Salen
     * uno por uno y en orden (UNDISPATCHED toma su lugar en la fila antes de regresar). Si la app muere antes, se pierde: es telemetría.
     */
    private fun avisarAlPanel(aviso: suspend () -> Unit) {
        alcance.launch(start = CoroutineStart.UNDISPATCHED) { filaDeAvisos.withLock { runCatching { aviso() } } }
    }

    /**
     * Retry [block] up to [maxAttempts] times with custom backoff schedule
     * (1s, 3s, 5s, 10s, 20s). Tuned for AngelPay QA `initKeys` endpoint which
     * can timeout >15s under load. Returns the last result on completion;
     * success short-circuits early.
     *
     * Logs each retry with attempt number + delay so admin can see the
     * progression in adb logcat without grep gymnastics.
     */
    private suspend fun <T> retryWithBackoff(
        maxAttempts: Int,
        block: suspend () -> Result<T>,
    ): Result<T> {
        val backoffMs = longArrayOf(1_000L, 3_000L, 5_000L, 10_000L, 20_000L)
        var lastResult: Result<T> = Result.failure(IllegalStateException("retry never invoked"))
        repeat(maxAttempts) { attempt ->
            if (attempt > 0) {
                Timber.tag(LOG_TAG).i("Retry attempt ${attempt + 1}/$maxAttempts (after ${backoffMs[(attempt - 1).coerceAtMost(backoffMs.size - 1)]}ms)")
            }
            lastResult = block()
            if (lastResult.isSuccess) {
                if (attempt > 0) Timber.tag(LOG_TAG).i("Retry succeeded on attempt ${attempt + 1}")
                return lastResult
            }
            if (attempt < maxAttempts - 1) {
                val delayMs = backoffMs[attempt.coerceAtMost(backoffMs.size - 1)]
                Timber.tag(LOG_TAG).w(lastResult.exceptionOrNull(), "Attempt ${attempt + 1} failed — sleeping ${delayMs}ms before retry")
                delay(delayMs)
            }
        }
        return lastResult
    }

    /**
     * Refresh the cached terminal config after we've reported discovered
     * merchants to the backend so `runConfigValidation` sees the fresh
     * intersection (otherwise the validator compares SDK merchants vs the
     * stale cache and emits "no merchants compartidos" HardBlock the very
     * first time auth runs — chicken-and-egg).
     *
     * If the refresh fails (network blip), the validator falls back to its cached
     * config and may emit a transient mismatch banner. The next refresh corrects it.
     * [esperaCorta]: lo mismo si no contesta en [TOPE_DE_LA_CONFIG_MS] (hz:f423222d:D3). Contesta `false` sólo si venció ese tope.
     */
    private suspend fun refreshTerminalConfigQuietly(esperaCorta: Boolean): Boolean {
        Timber.tag(LOG_TAG).i("Refreshing terminal config post-report so validator sees fresh merchant intersection")
        val leer: suspend () -> Unit = {
            runCatching {
                terminalConfigRepository.fetchConfig(deviceInfoManager.getSerialNumber())
                    .onSuccess { Timber.tag(LOG_TAG).i("Post-report config refresh OK") }
                    .onFailure { Timber.tag(LOG_TAG).w(it, "Post-report config refresh failed — validator may emit transient mismatch") }
            }
        }
        if (!esperaCorta) leer()
        else if (withTimeoutOrNull(TOPE_DE_LA_CONFIG_MS) { leer() } == null) {
            Timber.tag(LOG_TAG).w("La configuración no llegó en %d ms: se revisa con la guardada", TOPE_DE_LA_CONFIG_MS)
            return false
        }
        return true
    }
}

/**
 * Stub interface for the backend `/tpv/angelpay/report-validation` endpoint
 * (Task 14). The concrete Retrofit binding is wired in Task 38 (Phase 4 closeout)
 * — until then [AngelPayAuthRepository] receives `null` and skips the network
 * call entirely. All call sites are wrapped in `runCatching` so a future
 * malfunctioning implementation can't crash the cashier-facing auth flow.
 *
 * @property state One of `"AUTHENTICATED"`, `"AUTH_ERROR"`, `"CONFIG_MISMATCH"`.
 *                 Defined by spec §6.5 observability.
 */
interface AngelPayReportApi {
    suspend fun reportValidation(
        accountId: String,
        state: String,
        externalUserId: Int? = null,
        error: String? = null,
        missingInAvoqado: List<Int>? = null,
        missingInSdk: List<Int>? = null,
    ): Result<Unit>

    /**
     * Option B workaround: report merchants returned by `AngelPaySDK.getUserMerchants()`
     * after successful auth (and after every successful merchant switch). Backend
     * upserts `MerchantAccount` rows with `active=false` so an admin can approve them
     * in the dashboard. Fire-and-forget — all call sites wrap in `runCatching`.
     */
    suspend fun reportDiscoveredMerchants(
        accountId: String,
        merchants: List<DiscoveredMerchantDto>,
    ): Result<Unit>
}

/**
 * Wire-format merchant payload sent to
 * `POST /tpv/angelpay/report-discovered-merchants`. Matches the backend's
 * `DiscoveredAngelPayMerchant` interface exactly.
 */
data class DiscoveredMerchantDto(
    val angelpayId: Int,
    val name: String,
    val affiliationNumber: String,
    val isActive: Boolean,
)

/**
 * T26: ¿la falla vino de la RED (sin conexión, DNS, timeout, servidor inalcanzable)?
 * Recorre la cadena de causas: `mapSdkError` convierte "Unable to resolve host auth…" en
 * [AngelPayAuthExpiredError] por la palabra "auth", pero la causa sigue siendo un
 * `UnknownHostException`.
 */
internal fun esFallaDeRed(error: Throwable?): Boolean =
    generateSequence(error) { it.cause }.take(10).any {
        it is java.io.IOException || it is AngelPayNetworkError || it is TerminalConfigUnreachableException
    }
