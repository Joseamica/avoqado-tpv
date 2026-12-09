package com.jaac.avoqado_tpv.features.payment.data

import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardParams
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardUseCase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.CriticalNetworkOperationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Refreshes the Blumon SDK's OAuth token before its 24h server-side TTL expires.
 *
 * ## Why it exists
 *
 * Blumon's `oauth/token` endpoint issues an access token with a **24-hour server-side TTL**
 * (confirmed by Edgardo / Blumon on 2026-05-12). When that token expires, `SaleIccUseCase`
 * starts returning `SaleIccFailure$MomentumFailure` with a body containing `invalid_token`,
 * because the SDK has **no automatic refresh logic**:
 *
 * - `com.example.clean_lib_services.shared_tools.api.GlobalResources.tokenAuth` is a static
 *   `String` with no expiry timestamp.
 * - The OkHttp client in the SDK uses `addInterceptor` (NOT `Authenticator`) so it never
 *   retries on auth failure.
 * - `GetTokenApiResponse` only deserializes `accessToken`, discarding `expires_in`.
 *
 * Without this scheduler, a long-lived TPV process eventually uses an expired token until
 * the operator reboots the device. The Doña Simona incident on 2026-05-12 was the first
 * confirmed production occurrence after v1.14.0 shipped.
 *
 * ## Strategy
 *
 * Edgardo's literal recommendation: **"recorrer el init y realizar el stop card"**. This
 * scheduler runs that recipe **only when idle**:
 *
 * 1. Every hour — or exactly at [STALE_THRESHOLD_HOURS], and every 2 min after a skip ([nextCheckDelayMs], D2) — check if
 *    the last successful init is older than [STALE_THRESHOLD_HOURS] (23h)
 *    and the in-memory flag is still `true`.
 * 2. If stale AND no critical operation in progress (no payment, no merchant switch, no init),
 *    run `StopDetectCardUseCase` to clear the EMV kernel state.
 * 3. Call [InitializationManager.invalidateForRefresh] which flips `_isInitialized.value` to
 *    `false`. The next payment then hits the normal init path used at app launch — the same
 *    code that already runs in production.
 *
 * ## Why this is safe (vs. retry-on-MomentumFailure)
 *
 * Edgardo also said: "si usas el retry [on MomentumFailure] lo que va a suceder es que si no
 * limpias memoria sí puedes tener algún doble cargo". That ruled out reactive auto-retry of
 * `SaleIccUseCase` because, even with stop card, there is risk of double charge if the prior
 * attempt landed on Momentum. This scheduler **never retries a payment**: it only refreshes
 * the token while no payment is happening. There is no path here that can produce a duplicate
 * charge.
 *
 * Historical lesson (see CHANGELOG entry from 2026-04-08): previous fixes that modified the
 * global SDK init order or moved `AppManager.init()` to a different thread broke payments
 * fleet-wide. This scheduler **does not modify the init flow** — it only calls
 * [InitializationManager.invalidateForRefresh] (a new method that just flips a boolean) and
 * the existing [StopDetectCardUseCase] preflight that PaymentViewModel already calls before
 * every cobro.
 *
 * ## Lifecycle
 *
 * - [start] launches a coroutine inside the caller-provided `applicationScope`. Idempotent —
 *   safe to call multiple times (a second call no-ops).
 * - The coroutine terminates when the scope is cancelled (Application.onTerminate).
 */
@Singleton
class SdkTokenRefreshScheduler @Inject constructor(
    private val initializationManager: InitializationManager,
    private val stopDetectCardUseCase: StopDetectCardUseCase,
    private val secureStorage: SecureStorage,
    private val criticalNetworkOperationManager: CriticalNetworkOperationManager,
) {

    companion object {
        /** Hours after the last successful init at which we refresh. Stays below the 24h server TTL. */
        const val STALE_THRESHOLD_HOURS = 23L
        /** Interval at which the scheduler wakes up and evaluates the threshold. */
        const val CHECK_INTERVAL_MS = 60L * 60L * 1000L // 1 hour
        const val STALE_THRESHOLD_MS = STALE_THRESHOLD_HOURS * 60L * 60L * 1000L
        /** D2: tras saltarse una revisión por una operación en curso, se vuelve a mirar a los 2 min, no en una hora. */
        const val RETRY_AFTER_SKIP_MS = 2L * 60L * 1000L
    }

    private val _lastRefreshOutcome = MutableStateFlow<RefreshOutcome?>(null)
    val lastRefreshOutcome: StateFlow<RefreshOutcome?> = _lastRefreshOutcome.asStateFlow()

    private var schedulerJob: Job? = null

    /**
     * Start the periodic check. Idempotent: a second call returns the existing job.
     *
     * @param scope Application-scoped coroutine context that survives configuration changes
     *              and outlives any individual screen.
     */
    fun start(scope: CoroutineScope) {
        // Dirección B (v4, Task 7): con el lector del motor el SDK no arranca, y el sello es del último proceso del SDK.
        if (initializationManager.lectorDelMotor()) { Timber.i("⏰ [SdkTokenRefreshScheduler] el lector es del motor: no se renueva el SDK"); return }
        if (schedulerJob?.isActive == true) {
            Timber.d("⏰ [SdkTokenRefreshScheduler] Already running")
            return
        }
        Timber.i("⏰ [SdkTokenRefreshScheduler] Starting periodic check (every ${CHECK_INTERVAL_MS / 60_000L} min, threshold ${STALE_THRESHOLD_HOURS}h)")
        schedulerJob = scope.launch {
            while (isActive) {
                delay(nextCheckDelayMs())
                runCheck()
            }
        }
    }

    /**
     * 🔑 hz:1450a1e9:D2: cuándo toca la siguiente revisión. Antes era siempre una hora. Si la revisión que caía a las 23 h se
     * saltaba por un cobro en curso, la siguiente podía caer después de las 24 h, cuando Blumon ya venció la llave, y el siguiente
     * cobro con tarjeta salía rechazado (`invalid_token`). Ahora:
     *  - tras saltarse por una operación en curso: [RETRY_AFTER_SKIP_MS] (2 min);
     *  - con la bandera ya abajo (nada que renovar) o recién invalidada: [CHECK_INTERVAL_MS], como antes;
     *  - en lo demás, justo cuando la llave cumple [STALE_THRESHOLD_HOURS] (23 h), entre 2 min y una hora. Así queda una hora
     *    entera de reintentos de 2 min antes de las 24 h.
     * La renovación sigue siendo sólo con la terminal quieta: el cobro no se toca (la inicialización de Blumon tarda ~10 s y falla
     * seguido; hacerla a media venta arriesgaba cobros que sí pasaban, Codex r2 de D2).
     */
    internal fun nextCheckDelayMs(now: Long = System.currentTimeMillis()): Long {
        when (_lastRefreshOutcome.value) {
            RefreshOutcome.SkippedCriticalInProgress, RefreshOutcome.SkippedRaceLost -> return RETRY_AFTER_SKIP_MS
            RefreshOutcome.SkippedFlagAlreadyFalse, is RefreshOutcome.Invalidated -> return CHECK_INTERVAL_MS
            else -> Unit
        }
        // Codex r3 #2: fuera de `runCheck` nada atrapaba un error de las preferencias cifradas, y mataba el programador.
        val lastInit = runCatching { secureStorage.getLastBlumonInitTimestamp() }
            .onFailure { Timber.w(it, "⏰ [SdkTokenRefreshScheduler] No se pudo leer el sello; se revisa en una hora") }
            .getOrNull()?.takeIf { it > 0 } ?: return CHECK_INTERVAL_MS
        return (STALE_THRESHOLD_MS - (now - lastInit)).coerceIn(RETRY_AFTER_SKIP_MS, CHECK_INTERVAL_MS)
    }

    /**
     * One iteration of the check. Suspends only on [StopDetectCardUseCase]. Catches all
     * exceptions so a single bad iteration cannot kill the scheduler loop.
     *
     * Visibility: package-private for unit tests.
     */
    internal suspend fun runCheck() {
        val outcome = try {
            evaluate()
        } catch (e: Throwable) {
            Timber.w(e, "⏰ [SdkTokenRefreshScheduler] Iteration failed — will retry next cycle")
            RefreshOutcome.Error(e.javaClass.simpleName)
        }
        _lastRefreshOutcome.value = outcome
    }

    private suspend fun evaluate(): RefreshOutcome {
        if (!initializationManager.isInitialized.value) {
            return RefreshOutcome.SkippedFlagAlreadyFalse
        }
        if (criticalNetworkOperationManager.isAnyCriticalOperationInProgress()) {
            return RefreshOutcome.SkippedCriticalInProgress
        }
        val lastInit = secureStorage.getLastBlumonInitTimestamp()
        if (lastInit == null || lastInit <= 0) {
            // The flag is true but we have no recorded timestamp; nothing safe to do here.
            return RefreshOutcome.SkippedNoTimestamp
        }
        val ageMs = System.currentTimeMillis() - lastInit
        if (ageMs < STALE_THRESHOLD_MS) {
            return RefreshOutcome.SkippedFresh(ageHours = ageMs / 3_600_000L)
        }

        Timber.w("⏰ [SdkTokenRefreshScheduler] Token age ${ageMs / 3_600_000L}h ≥ ${STALE_THRESHOLD_HOURS}h — applying Edgardo's recipe (stop card + invalidate)")

        // Re-check the guard one more time right before mutating state. Closes the
        // race where a payment starts between the first guard and this point. The
        // worst case if a payment starts AFTER this check is still benign: the
        // payment proceeds with the still-valid flag and we skip the invalidation
        // (we record the outcome and try again next iteration).
        if (criticalNetworkOperationManager.isAnyCriticalOperationInProgress()) {
            return RefreshOutcome.SkippedRaceLost
        }

        // Step 1: stop card per Edgardo's instructions — clears the EMV kernel state.
        // Wrapped so a SDK error here does not abort the refresh.
        try {
            stopDetectCardUseCase.runInfallible(StopDetectCardParams())
        } catch (e: Exception) {
            Timber.w(e, "⏰ [SdkTokenRefreshScheduler] StopDetectCard threw — continuing with invalidation")
        }

        // Codex r3 #1 (D2): StopDetectCard puede suspender, y un cobro o un cambio de comercio pudo empezar mientras tanto. Se
        // vuelve a mirar antes de bajar la bandera: si ya hay alguien, se deja para la siguiente revisión (2 min).
        if (criticalNetworkOperationManager.isAnyCriticalOperationInProgress()) {
            return RefreshOutcome.SkippedRaceLost
        }
        // Codex r4 #2: y si mientras tanto alguien ya reinicializó (un cambio de comercio que empezó y terminó), su sello es otro:
        // la llave es nueva y bajar la bandera sólo forzaría otra inicialización en el siguiente cobro.
        if (secureStorage.getLastBlumonInitTimestamp() != lastInit) {
            return RefreshOutcome.SkippedFresh(ageHours = 0)
        }

        // Step 2: invalidate the in-memory flag. Next call to awaitInitialization() /
        // ensureInitialized() will run the full init sequence (the same path used at
        // every app launch). No payment code is touched.
        initializationManager.invalidateForRefresh()

        return RefreshOutcome.Invalidated(ageHours = ageMs / 3_600_000L)
    }

    /**
     * Result of one evaluation. Surfaced via [lastRefreshOutcome] for tests and diagnostics.
     */
    sealed class RefreshOutcome {
        object SkippedFlagAlreadyFalse : RefreshOutcome()
        object SkippedCriticalInProgress : RefreshOutcome()
        object SkippedNoTimestamp : RefreshOutcome()
        data class SkippedFresh(val ageHours: Long) : RefreshOutcome()
        object SkippedRaceLost : RefreshOutcome()
        data class Invalidated(val ageHours: Long) : RefreshOutcome()
        data class Error(val exceptionClass: String) : RefreshOutcome()
    }
}
