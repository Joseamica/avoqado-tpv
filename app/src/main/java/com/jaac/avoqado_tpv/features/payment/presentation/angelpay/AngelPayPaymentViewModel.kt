package com.jaac.avoqado_tpv.features.payment.presentation.angelpay

import android.content.Intent
import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.features.checkout.data.VentaLocalYaGuardadaException
import com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesParaImprimir
import com.jaac.avoqado_tpv.features.payment.data.repository.toQueuedPayment
import com.jaac.avoqado_tpv.features.verification.data.ProofSlot
import com.jaac.avoqado_tpv.features.payment.domain.referenciaDeEfectivo
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.annotation.VisibleForTesting
import com.angelpay.angelpaysdk.models.PaymentRequest
import com.angelpay.angelpaysdk.models.PaymentResult
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.CancelCryptoPaymentRequest
import com.jaac.avoqado_tpv.core.data.network.CryptoPaymentRequest
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.observability.ObservabilityManager
import com.jaac.avoqado_tpv.core.remotepayment.AvisoDeCobrosPendientes
import com.jaac.avoqado_tpv.core.remotepayment.DecisionDelVinculo
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toCustomer
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.SendWhatsAppReceiptRequest
import com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LiberacionDelServidor
import com.jaac.avoqado_tpv.features.payment.data.ledger.NoInstrumentResolutionRequest
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos
// 📊 Task 6 — local telemetry of authorization attempts (fire-and-forget, rides the heartbeat)
import com.jaac.avoqado_tpv.features.payment.data.local.AuthAttemptTelemetryStore
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.serialParaAngelPay
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.avisoDeImpresion
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRepository
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthState
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AuthErrorKind
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayCredentials
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayErrorMapper
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayOutcomeClassifier
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.DecisionDelSdk
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.DesenlaceDelCobro
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.TarjetaDeAngelPay
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.paraLaReglaDelSdk
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.VerificacionDelCobro
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayIntentBuilder
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayMerchantRepository
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.ANGELPAY_SWITCH_TIMEOUT_MS
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayResult
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayResultParser
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.AuthWatchdogLevel
import com.jaac.avoqado_tpv.features.payment.domain.authWatchdogLevel
import com.jaac.avoqado_tpv.features.payment.domain.decidirMotivoSinTarjeta
import com.jaac.avoqado_tpv.features.payment.domain.MOTIVO_MONTO_CERO
import com.jaac.avoqado_tpv.features.payment.domain.PaymentFlowGate
import com.jaac.avoqado_tpv.features.payment.domain.PrePaymentNextStep
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto
import com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento
import com.jaac.avoqado_tpv.features.payment.domain.model.VeredictoDelServidor
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.EstadoEnCola
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.retry
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import com.jaac.avoqado_tpv.features.modules.domain.repository.linkingNumberEnabled
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.angelpay.angelpaysdk.models.MerchantSummary
import timber.log.Timber
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject

/**
 * ViewModel for AngelPay payment flow on Nexgo N86 terminals.
 *
 * **COMPLETELY ISOLATED from Blumon PaymentViewModel.**
 * Shares only stateless domain use cases (RecordPaymentUseCase) via DI.
 *
 * **Pre-payment flow (mirrors Blumon UX):**
 * initPayment → [Rating] → [Tip] → Merchant Selection → Card/Cash → Success
 *
 * Uses PaymentFlowGate for screen gating (same logic as Blumon).
 * Reuses TipScreen, MerchantSelectionContent composables.
 */
// Tick of the authorization watchdog (Task 3). Also the unit the elapsed time is
// accumulated in — see startAuthorizationWatchdog().
private const val WATCHDOG_TICK_MS = 1_000L

@HiltViewModel
class AngelPayPaymentViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val recordPaymentUseCase: RecordPaymentUseCase,
    private val shiftRepository: ShiftRepository,
    private val authRepository: AuthRepository,
    private val merchantRepository: MerchantRepository,
    // 🧭 MERCHANT_ROUTING_RULES conditional visibility (PREMIUM) — same repo as the Blumon flow
    private val merchantEligibilityRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantEligibilityRepository,
    private val secureStorage: SecureStorage,
    private val terminalConfigRepository: com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository,
    private val intentBuilder: AngelPayIntentBuilder,
    private val sdkGateway: AngelPaySdkGateway,
    private val angelPayAuthRepository: AngelPayAuthRepository,
    private val angelPayMerchantRepository: AngelPayMerchantRepository,
    private val paymentStateHolder: PaymentStateHolder,
    private val tpvSettingsRepository: TpvSettingsRepository,
    private val printerManager: PrinterManager,
    private val angelPayTicketBuilder: com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder,
    private val paymentApiService: PaymentApiService,
    private val apiService: ApiService,
    private val socketManager: SocketManager,
    private val observability: ObservabilityManager,
    private val paymentQueueRepository: PaymentQueueRepository,
    // 📒 PaymentAttemptLedger — La Libreta write-ahead: observational marks only, never
    // blocks a charge (every ledger entry point is runCatching + venue-flag gated).
    private val paymentAttemptLedger: PaymentAttemptLedger,
    // 🔍 Resuelve un desenlace INCIERTO preguntándole al historial de AngelPay si el cobro
    // llegó a moverse — ver [AngelPayChargeVerifier]. Sin esto, "no sé" sería un callejón.
    private val chargeVerifier: com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayChargeVerifier,
    // 📊 AuthAttemptTelemetryStore — Task 6: local (Room-backed) batch of authorization-attempt
    // telemetry (result code + duration + rail), fire-and-forget, rides the next heartbeat.
    // NEVER a network call of its own, NEVER card data/amounts — see the store's own KDoc.
    private val authAttemptTelemetryStore: AuthAttemptTelemetryStore,
    // 🔁 T26: botón «Reintentar» del banner de AngelPay → recuperación MANUAL de la auth.
    private val angelPayAuthRecovery: com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRecovery,
    // 🕰️ Ventana de confirmación (Task 7): mientras la pantalla espera el veredicto del servidor
    // sobre un desenlace INCIERTO, consulta S6 por aquí (dinero registrado o liberación) y por
    // `attemptApi` el cajero DECLARA «no se presentó tarjeta». Hilt provee los dos.
    private val ledgerServerRecovery: com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery,
    private val attemptApi: com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService,
    // 📡 Survives process/Activity death while the AngelPay SDK Activity holds the foreground —
    // see [_paymentSource] / [_socketRequestId]. Hilt provides this automatically to @HiltViewModel.
    private val savedStateHandle: SavedStateHandle,
    // 💵 D2 «Cobrar sin red»: sin red, «Método de pago» sale en sólo efectivo ([motivoSinTarjeta]).
    private val connectionStateManager: com.jaac.avoqado_tpv.core.util.ConnectionStateManager,
    private val ventaLocalRepository: com.jaac.avoqado_tpv.features.checkout.data.VentaLocalRepository,
    private val pendingPaymentDao: com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao,
    private val subirVentaGuardadaUseCase: com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase,
    private val impresoraDeVentaGuardada: com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada,
    // 📸 Bloque 0: la cola durable de la foto de comprobante. Hilt siempre la da; null sólo en pruebas que no la usan.
    private val proofOfSaleQueue: com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository? = null,
    // 📋 C6: la venta con SIM que confirma el SERVIDOR (S5/S6) no pasa por RecordPaymentUseCase; se guarda en «Pendientes» aquí.
    private val actionableSales: com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository? = null,
    // 📸 C7: la pregunta de repetido del número de vinculación y su interruptor (features.linkingNumber). Hilt siempre los
    // da; null en pruebas viejas = sin campo, como hoy.
    proofOfSaleRemote: com.jaac.avoqado_tpv.features.verification.data.remote.ProofOfSaleRemote? = null,
    private val modulesRepository: com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository? = null,
    // 🧾 Tienda híbrida (P4): con el cobro de un folio registrado, lo acepta y prueba la comanda de apoyo. Hilt siempre la da.
    private val despuesDeCobrarFolio: com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio? = null,
    // 🧾 D15: la cuenta cobrada para el ticket de la Nexgo (los mismos renglones que imprime la PAX). Hilt siempre la da;
    // null en pruebas viejas = el ticket sale sin renglones, como antes.
    private val orderRepository: com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository? = null,
) : ViewModel() {

    private val _state = MutableStateFlow<AngelPayPaymentState>(AngelPayPaymentState.Idle)
    val state: StateFlow<AngelPayPaymentState> = _state.asStateFlow()

    // ── Task 32 — exposed flows for Task 33 banner + switcher UI ─────
    /** Live auth state machine (Authenticated / SelectingMerchant / ConfigMismatchBanner / AuthError / …). */
    val authState: StateFlow<AngelPayAuthState> = angelPayAuthRepository.state

    /** Ver [AngelPayAuthRepository.cuentaEnTrabajo]. */
    val cuentaEnTrabajo: StateFlow<Boolean> = angelPayAuthRepository.cuentaEnTrabajo

    /** Active merchant ID per AngelPay SDK session — null when no merchant selected yet. */
    val activeAngelPayMerchantId: StateFlow<Int?> = angelPayMerchantRepository.activeAngelPayMerchantId

    /** Target ID of a merchant switch currently in flight, or null when idle. */
    val inFlightSwitch: StateFlow<Int?> = angelPayMerchantRepository.inFlightSwitch

    /** Reactive list of cached AngelPay merchants for the switcher sheet. */
    val cachedMerchants: Flow<List<MerchantSummary>> = angelPayMerchantRepository.observeCachedMerchants()

    private val resultParser = AngelPayResultParser()

    // Merchant list for MerchantSelectionContent
    private val _merchants = MutableStateFlow<List<MerchantAccount>>(emptyList())
    val merchants: StateFlow<List<MerchantAccount>> = _merchants.asStateFlow()

    private val _currentMerchant = MutableStateFlow<MerchantAccount?>(null)
    val currentMerchant: StateFlow<MerchantAccount?> = _currentMerchant.asStateFlow()

    /**
     * 🧭 D3 (13-nov): aviso en llano de «Método de pago» cuando la cuenta elegida no puede cobrar esta venta (la regla la
     * excluye) y el cambio automático a la permitida no se pudo o todavía no se hace. La pantalla lo pinta en lugar del
     * aviso de «mostrando todas las cuentas».
     */
    private val _avisoDeCuenta = MutableStateFlow<String?>(null)
    val avisoDeCuenta: StateFlow<String?> = _avisoDeCuenta.asStateFlow()

    /** 🧭 D3: la consulta de reglas ([generacionDelRuteo]) para la que ya se intentó el cambio automático (uno por consulta). */
    private var cambioAutomaticoDeLaGeneracion: Long? = null

    // 🧭 MERCHANT_ROUTING_RULES: eligibility for the charge in progress (drives the selector filter +
    // "showing all accounts" banner). D3 (founder, 13-nov): si la cuenta activa queda excluida, la Nexgo pasa sola a la
    // permitida por selectMerchant ([revisarCuentaPermitida]) y nunca cobra en la excluida ([startCardPayment]).
    private val _merchantRouting = MutableStateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility?>(null)
    val merchantRouting: StateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility?> = _merchantRouting.asStateFlow()

    /**
     * 🧭 D3 (12-nov): la consulta de reglas es asíncrona (hasta ~3 s sin red). Cada consulta toma un número y sólo publica
     * si su número sigue siendo el último: la respuesta tardía de un cobro anterior (o de un total que ya cambió) nunca
     * pisa la del cobro en curso. [olvidarRuteo] (desde [resetPayment]) sube el número.
     */
    private var generacionDelRuteo = 0L
    private var ruteoJob: Job? = null

    /** Evaluate routing rules for a charge of [totalAmount] pesos and publish to [merchantRouting]. */
    private fun evaluateRoutingForCharge(totalAmount: String) {
        ruteoJob?.cancel()
        val generacion = ++generacionDelRuteo
        _avisoDeCuenta.value = null   // el aviso era de la consulta anterior
        ruteoJob = viewModelScope.launch {
            val elegibilidad = try {
                merchantEligibilityRepository.evaluate(
                    totalAmount = totalAmount.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                    staffId = authRepository.getStaffId(),
                )
            } catch (e: Throwable) {
                // Una consulta CANCELADA (otra más nueva o «Nuevo pago») no publica nada; cualquier otra falla abre (todas).
                currentCoroutineContext().ensureActive()
                Timber.w(e, "🧭 [AngelPay Eligibility] evaluate() threw — fail-open (show all)")
                com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility.disabled()
            }
            if (generacion != generacionDelRuteo) {
                Timber.d("🧭 [AngelPay Eligibility] Respuesta de una consulta vieja ($generacion ≠ $generacionDelRuteo): se descarta")
                return@launch
            }
            // D3 (13-nov): si la cuenta elegida queda excluida, [revisarCuentaPermitida] (que observa este flujo) la cambia.
            _merchantRouting.value = elegibilidad
        }
    }

    /** 🧭 D3: el cobro terminó o se abandonó: la consulta en vuelo ya no es de nadie y la pantalla vuelve a «sin reglas». */
    private fun olvidarRuteo() {
        ruteoJob?.cancel()
        ruteoJob = null
        generacionDelRuteo++
        _merchantRouting.value = null
        _avisoDeCuenta.value = null
        cambioAutomaticoDeLaGeneracion = null
    }

    /**
     * Multi-AngelPay accounts per venue (2026-05-19) — synchronous flag flipped
     * to `true` at the VERY TOP of [selectMerchant] and reset in its `finally`.
     * The screen `OR`s this with `inFlightSwitch` and `authState.Authenticating`
     * to disable Tarjeta/Efectivo/Cripto immediately on the merchant tap.
     *
     * Why a third flag: `inFlightSwitch` only goes non-null INSIDE
     * `AngelPayMerchantRepository.switchActiveMerchant`'s `withLock` body,
     * which happens AFTER any `switchAccount` chain (which can itself take
     * ~256ms even on the no-op path). During that gap the operator can tap
     * Tarjeta → `startCardPayment` calls `setCharging(true)` → `selectMerchant`
     * finally gets to `switchActiveMerchant` → trips `SwitchBlockedDuringCharge`
     * → `_currentMerchant` reverted to null → `recordPayment` POST goes out
     * without `merchantAccountId` → backend 400. Reproduced 2026-05-19 with
     * a 256ms window between `Charging gate set` and `switchActiveMerchant`.
     */
    private val _selectionInProgress = MutableStateFlow(false)
    val selectionInProgress: StateFlow<Boolean> = _selectionInProgress.asStateFlow()

    private val _reintentandoAngelPay = MutableStateFlow(false)

    /** El «Reintentar» del aviso de AngelPay está corriendo, de principio a fin (hz:f90179f7:D2). */
    val reintentandoAngelPay: StateFlow<Boolean> = _reintentandoAngelPay.asStateFlow()

    // TpvSettings for tip suggestions / default tip percentage
    val tipSuggestions: List<Int> get() = tpvSettingsRepository.getCurrentSettings().tipSuggestions
    val defaultTipPercentage: Int? get() = tpvSettingsRepository.getCurrentSettings().defaultTipPercentage
    val showCryptoOption: Boolean get() = tpvSettingsRepository.getCurrentSettings().showCryptoOption
    val showReceiptScreen: Boolean get() = tpvSettingsRepository.getCurrentSettings().showReceiptScreen

    /**
     * 📸 Serialized inventory (SIM) sale: attach metadata to the payment before
     * charging. Called from the navigation layer for a SIM sale only; a normal
     * AngelPay payment never calls this, so the recorded context stays byte-identical.
     */
    fun setSerializedSaleInfo(
        serialNumber: String?,
        isPortabilidad: Boolean,
    ) {
        // 🔴 D2: lo llama el auto-arranque, igual que [initPayment]: con el resultado de un ViewModel recreado en curso, los
        // seriales salen de la fila del intento.
        if (registrandoResultadoTrasRecrear) return
        pendingSerialNumbers = listOfNotNull(serialNumber)
        pendingIsPortabilidad = isPortabilidad
    }

    /**
     * 📡 Tag this charge as POS-initiated over Socket.IO so its terminal outcome is reported
     * back to the caller (POS long-poll) via [emitSocketResultIfSocketSourced]. Called from the
     * navigation layer for a socket-sourced charge; a device-initiated charge never calls this,
     * so [_paymentSource] stays null and nothing is ever emitted. Mirrors the Blumon flow.
     */
    fun setSocketPaymentSource(source: String?, requestId: String?) {
        // Called from a LaunchedEffect keyed on (source, requestId), so it re-runs on every
        // recomposition AND after an Activity/VM recreation. Ignore a null/repeat tag for the
        // request already in flight: after a VM death the savedStateHandle may already hold the
        // right values, and re-tagging with the SAME id must not reset the emitted-flag (that
        // would allow a second emit for one request).
        //
        // 🔴 UN TAG NULO NUNCA BORRA UNO EXISTENTE. La pantalla lee paymentSource/socketRequestId
        // del `previousBackStackEntry`, que CAMBIA durante el pop: al desmontarse, el
        // LaunchedEffect vuelve a correr con (null, null) y este método borraba el enlace justo
        // antes de que [onCleared] lo necesitara → la red de seguridad no avisaba, la fila del
        // server quedaba UNKNOWN y la terminal empezaba a rechazar cobros con "ocupada" hasta que
        // alguien la reconciliara a mano. Verificado en hardware el 2026-08-10 (N86, a9e7503e).
        // Sólo [resetPayment] limpia el enlace, y lo hace DESPUÉS de avisar.
        // Esto no afecta un cobro iniciado en la terminal: ese llega con (null, null) sobre un VM
        // nuevo cuyos campos ya son null, así que salir temprano deja el mismo estado.
        //
        // 🔴 UN VM = UNA SOLICITUD (D.7, 2026-09-11). El VM vive atado a SU entrada de navegación, y
        // un cobro remoto nuevo siempre llega en una entrada NUEVA (el colector saca la pantalla
        // vieja y empuja otra). Pero al salir, la pantalla vieja se recomponía y releía el
        // `previousBackStackEntry`, que ya traía los argumentos del cobro SIGUIENTE: adoptarlos
        // dejaba este VM con importe, propina, orden e intento de A y el id de B, y al morir
        // (onCleared) —o al vencer el reloj de abandono— mandaba un «cancelled» de B con
        // PRE_AUTHORIZATION prestada de A, que el servidor acepta para liberar la terminal mientras
        // la pantalla de B sigue cobrando. Por eso la PRIMERA llamada fija el vínculo (la de un
        // cobro local también: llega con null, null) y desde ahí ningún otro id se adopta — ni
        // siquiera tras [resetPayment]: un VM limpio que sale es justo el caso del cancel falso.
        // Vive en el SavedStateHandle para que un VM recreado con el proceso vivo lo respete igual
        // (un proceso nuevo no restaura la pantalla: `EstadoDelProceso`). La navegación ya lee los argumentos una sola vez; esto es la segunda
        // puerta, y si alguna vez se toca se registra (Crashlytics, sin datos del cobro).
        if (vinculoFijado) {
            if (source != null && requestId != null && requestId != solicitudVinculada) {
                Timber.w(
                    "📡 [AngelPay Socket] Solicitud ajena ignorada: este cobro es de %s y llegó %s",
                    solicitudVinculada ?: "un cobro local", requestId,
                )
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.recordSolicitudRemotaAjena(
                    riel = "angelpay",
                    solicitudDelCobro = solicitudVinculada,
                    solicitudRecibida = requestId,
                )
            }
            return
        }
        vinculoFijado = true
        entradaOriginalRemota = source != null
        if (source == null) return
        val idValido = requestId?.takeIf { it.isNotBlank() }
        if (idValido == null) {
            // 🔒 D6: un cobro del POS sin identidad se rechaza al cobrar, no se degrada a local: tampoco ofrece efectivo.
            _paymentSource = source
            return
        }
        solicitudVinculada = idValido
        if (idValido == _socketRequestId && source == _paymentSource) return
        // Un reloj de abandono armado emitiría con el id que tenga el VM al vencer.
        cancelarCierrePorAbandono()
        _paymentSource = source
        _socketRequestId = idValido
        _socketResultEmitted = false
        solicitudCerradaAntesDeAutorizar = false
        finalPreAutorizacionRetenido = null
        declinacionRetenida = null
        if (source == "SOCKET") {
            Timber.i("📡 [AngelPay Socket] Source set | requestId=$requestId")
        }
    }

    /** Whether the in-flight/just-completed payment is a serialized (SIM) sale. */
    val isSerializedSale: Boolean get() = pendingSerialNumbers.isNotEmpty()

    // ── Post-payment proof-of-sale (serialized SIM sale), bloque 0 — igual que Blumon ──
    // Las fotos se toman DESPUÉS del cobro, en la pantalla de éxito (en lugar del QR), sin bloquear. Sólo con
    // isSerializedSale: un cobro normal de AngelPay nunca llega aquí. «Confirmar» encola en la cola durable; no sube nada.
    private val proofSlots = com.jaac.avoqado_tpv.features.verification.presentation.ProofOfSaleSlots(
        scope = viewModelScope,
        queue = proofOfSaleQueue,
        isOnline = { connectionStateManager.isFullyConnected() },
        isPortabilidad = { pendingIsPortabilidad },
    )
    val proofSlotStates: StateFlow<Map<ProofSlot, com.jaac.avoqado_tpv.features.verification.presentation.ProofSlotState>> =
        proofSlots.states
    val isUploadingProofOfSale: StateFlow<Boolean> = proofSlots.saving
    val proofOfSaleComplete: StateFlow<Boolean> = proofSlots.complete

    // 📸 C7: el campo del número en la vista previa de la foto y su aviso de repetido, igual que la PAX.
    val linkingNumberEnabled: StateFlow<Boolean> = (modulesRepository?.modules ?: MutableStateFlow(emptyList()))
        .map { it.linkingNumberEnabled() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val numberCapture: com.jaac.avoqado_tpv.features.verification.presentation.NumberCaptureController? =
        proofOfSaleRemote?.let { com.jaac.avoqado_tpv.features.verification.presentation.NumberCaptureController(it) }

    /**
     * 📸 «Confirmar» de la foto de comprobante: la encola con el número en su ranura y la tienda de la sesión, y la
     * pantalla ve el estado de esa ranura en [proofSlotStates]. Sin `paymentId` la pantalla no deja tomarla (manda a
     * «Pendientes»), igual que la PAX.
     */
    fun confirmProofOfSalePhoto(photoPath: String, paymentId: String, slot: ProofSlot, number: String?) {
        Timber.i("📸 [AngelPay PROOF-OF-SALE] Confirmada | slot=$slot | paymentId=$paymentId")
        proofSlots.confirm(
            photoPath, paymentId, slot, number,
            venueId = authRepository.getVenueId(),
            venueSlug = authRepository.getVenueSlug(),
            staffId = authRepository.getStaffId(),
        )
    }

    /** 📸 Retomar: la ranura vuelve a pedir foto. No borra nada, ni en Firebase ni en la cola: la nueva captura es otra fila. */
    fun retakeProofOfSalePhoto(slot: ProofSlot) = proofSlots.retake(slot)

    /** 📸 C7: el número ya confirmado de esa ranura en esta venta (rellena el campo al retomar la foto). */
    fun proofNumber(slot: ProofSlot): String? = proofSlots.number(slot)

    /** 📸 C7: la verificación de esta venta si el servidor ya contestó una foto: así number-check no choca consigo misma. */
    fun proofVerificationId(): String? = proofSlots.verificationId

    /**
     * Whether the print button should be visible on the AngelPay success
     * screen. Bifurcates by build flavor because PAX and Nexgo terminals
     * use completely different printer APIs.
     *
     * **PAX (Blumon) flavor** — defer to [PrinterManager.isPrinterAvailable]
     * which checks whether the PAX SDK's IPrinter handle initialized
     * successfully.
     *
     * **Nexgo (AngelPay) flavor** — detect by hardware model returned by
     * the AngelPay SDK device info. Nexgo's lineup has mixed printer
     * support and there is no `hasPrinter()` API in SDK 1.0.8 (manual §2):
     * - N86 → built-in thermal printer ✅
     * - N62 → no printer ❌
     *
     * **Previous bug (fixed 2026-05-27)**: the gate read
     * `BuildConfig.ENABLE_PAX_SDK && printerManager.isPrinterAvailable()`.
     * Because every Nexgo build sets `ENABLE_PAX_SDK = false`, the short-
     * circuit hid the print button on every Nexgo terminal — including
     * N86 which physically has a thermal printer. The new check uses
     * hardware capability instead of build flavor.
     *
     * When you add new Nexgo models with printers, append them to
     * [NEXGO_MODELS_WITH_PRINTER] below.
     */
    val canPrintReceipt: Boolean
        get() = runCatching {
            if (BuildConfig.ENABLE_PAX_SDK) {
                printerManager.isPrinterAvailable()
            } else {
                val model = com.angelpay.angelpaysdk.AngelPaySDK.getDeviceInfo()
                    ?.model
                    ?.uppercase()
                    .orEmpty()
                NEXGO_MODELS_WITH_PRINTER.any { it in model }
            }
        }.getOrElse { error ->
            Timber.w(error, "🔶 [AngelPay] Printer capability check failed; disabling print action")
            false
        }

    // Cached payment context
    private var pendingAmount: BigDecimal = BigDecimal.ZERO
    private var pendingTip: BigDecimal = BigDecimal.ZERO
    private var pendingRating: Int? = null
    private var pendingOrderId: String? = null
    private var pendingOrderNumber: String? = null
    // 🧾 Tienda híbrida (P4): el folio que este cobro paga (null = cobro normal), de [initPayment]. Vive en el SavedStateHandle,
    // como el enlace del POS: si Android destruye la actividad con el SDK enfrente, el ViewModel nuevo lo sigue sabiendo.
    private var pendingFolio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio?
        get() = savedStateHandle[KEY_FOLIO]
        set(value) { savedStateHandle[KEY_FOLIO] = value }
    // 📸 Serialized inventory (SIM) proof-of-sale — set via [setSerializedSaleInfo] before
    // charging. Empty/false for a normal AngelPay payment so the recorded context is
    // byte-identical to before. Cleared in resetPayment().
    private var pendingSerialNumbers: List<String> = emptyList()
    private var pendingIsPortabilidad: Boolean = false
    // ⬅️ ¿Este cobro se saltó calificación/propina en la IDA? Lo pide quien lo lanza:
    // el POS por socket (`skipReview` del terminal:payment_request) o una venta serializada.
    // [goBackOneStep] lo consulta para NO retroceder a pantallas que nunca se mostraron —
    // sin esto lee la config CRUDA del venue y mete al operador a Propina y Calificación,
    // dejando al POS colgado mientras sale de un wizard que no existió (caso real N86
    // 2026-08-10: 34 s hasta que llegó la cancelación). Espejo de `isSkipReviewFlow` del
    // riel Blumon.
    // 🔴 D2 (Codex r3): vive en el SavedStateHandle. Antes era «campo simple: la pantalla vuelve a llamar initPayment y se
    // recompone solo», pero un ViewModel recreado con el SDK al frente registra el resultado de su intento y aparta el
    // auto-arranque ([registrandoResultadoTrasRecrear]); sin esto, tras un rechazo «Reintentar» y «Atrás» volvían a preguntar
    // la propina de un cobro del POS que nunca la preguntó. Lo pone [initPayment]; lo limpia [resetPayment].
    private var isSkipReviewFlow: Boolean
        get() = savedStateHandle[KEY_FLUJO_SIN_ASISTENTE] ?: false
        set(value) { savedStateHandle[KEY_FLUJO_SIN_ASISTENTE] = value }

    /**
     * 🪑 D9 (12-nov): la propina ya la escribió el mesero en «Mesas» y viaja en [pendingTip]. Con esto prendido el
     * flujo se lee con `showTipScreen = false` ([ajustesDelFlujo]): ni de ida, ni tras calificar, ni con «atrás» se llega
     * a la pantalla de propina; la calificación sigue igual. En el SavedStateHandle, como [isSkipReviewFlow] (D2, Codex r3): un
     * ViewModel recreado con el SDK al frente no vuelve a pasar por [initPayment] y la conserva así. Lo limpia [resetPayment].
     */
    private var propinaFija: Boolean
        get() = savedStateHandle[KEY_PROPINA_FIJA] ?: false
        set(value) { savedStateHandle[KEY_PROPINA_FIJA] = value }

    /** Los ajustes del venue con lo que ESTE cobro ya trae resuelto (D9: la propina de la mesa). */
    private fun ajustesDelFlujo(): com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings {
        val settings = tpvSettingsRepository.getCurrentSettings()
        return if (propinaFija) settings.copy(showTipScreen = false) else settings
    }
    private var cachedShiftId: String? = null
    /**
     * El turno de este cobro sólo se conoce por la caché: el servidor no contestó en [initPayment].
     * El efectivo sigue (se encola); tarjeta y cripto NO se lanzan —igual que antes, que el gate
     * leía el fallo de red como «sin turno»— hasta preguntarle al tocarlas ([confirmarCajaYCobrarConTarjeta]).
     */
    private var turnoSinConfirmar: Boolean = false
    /** 💵 D2 «Cobrar sin red»: argumento de la pantalla — este cobro sólo puede ir en efectivo. */
    private var soloEfectivo: Boolean = false
    /** D6: venta de $0 hecha en la terminal (el regalo de una SIM): no va al banco, se cierra en efectivo, como en la PAX. */
    private var ventaEnCero: Boolean = false

    @Volatile
    private var ventaLocal: VentaLocal? = null

    /** La pantalla confirma haber mostrado el éxito, no el insert ni la respuesta HTTP. */
    fun marcarExitoDeVentaLocalMostrado() {
        val venta = ventaLocal ?: return
        val exito = _state.value as? AngelPayPaymentState.Success ?: return
        if (exito.referenceNumber != referenciaDeEfectivo(venta.llave)) return
        viewModelScope.launch {
            try {
                withContext(NonCancellable + Dispatchers.IO) { pendingPaymentDao.marcarExitoMostrado(venta.llave) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "No se pudo marcar el éxito de la venta guardada como mostrado")
            }
        }
    }

    /**
     * 💵 D2 «Cobrar sin red» (21-oct-2026): por qué «Método de pago» sale en sólo efectivo, o null si la
     * tarjeta puede cobrar ([decidirMotivoSinTarjeta]): con [soloEfectivo], sin INTERNET (AngelPay no necesita
     * el servidor de Avoqado: paridad con el toque de «Tarjeta», que no revisa la conexión) o, con el turno sin
     * confirmar, sin SERVIDOR (al tocarlas se le pregunta: [confirmarCajaYCobrarConTarjeta]). Nunca en
     * un cobro que mandó el POS: no ofrece efectivo y conserva sus caminos de antes.
     */
    private fun motivoSinTarjeta(): String? = if (ventaEnCero) MOTIVO_MONTO_CERO else decidirMotivoSinTarjeta(
        soloEfectivo = soloEfectivo,
        ofreceEfectivo = CobroRemotoDelPos.permiteEfectivoYCripto(_paymentSource),
        // Con la caja sin confirmar también hace falta el SERVIDOR: al tocar «Tarjeta» se le pregunta por ella.
        tarjetaSinRed = if (turnoSinConfirmar) !connectionStateManager.isFullyConnected() else !connectionStateManager.hasInternet(),
        cuentasDeRespaldo = false,
    )

    /**
     * hz:4c6cc82a:D20: el cobro empezó sin servidor, con la caja guardada en el aparato ([turnoSinConfirmar]), y la conexión volvió. Al tocar
     * «Tarjeta» se le pregunta al SERVIDOR, como en la PAX (`resolveCurrentShiftForPayment`): con una caja abierta sigue el cobro; si no contesta
     * en 12 s, o no hay, no se pide la tarjeta y se dice. Nadie pregunta antes: el efectivo no espera ni cambia de caja.
     */
    private fun confirmarCajaYCobrarConTarjeta() {
        val alTocar = _state.value as? AngelPayPaymentState.SelectingMerchant ?: return
        val venueId = cachedVenueId
        if (venueId == null || !connectionStateManager.isFullyConnected()) return bloquearPorTurnoSinConfirmar()
        val intento = currentPaymentAttemptId
        _state.value = AngelPayPaymentState.ConectandoAngelPay
        viewModelScope.launch {
            val respuesta = withTimeoutOrNull(12_000L) { withContext(Dispatchers.IO) { shiftRepository.getCurrentShift(venueId) } }
            // Salió de la pantalla o ya es otra venta: lo que llega tarde no toca nada.
            if (_state.value != AngelPayPaymentState.ConectandoAngelPay || currentPaymentAttemptId != intento) return@launch
            val caja = respuesta?.getOrNull()
            when {
                respuesta !is com.jaac.avoqado_tpv.core.domain.models.Result.Success || caja?.sinConfirmar == true -> bloquearPorTurnoSinConfirmar()
                caja?.status != ShiftStatus.OPEN -> _state.value = AngelPayPaymentState.Error(
                    message = "Debes abrir la caja antes de cobrar",
                    canRetry = false,
                    showOpenShiftButton = true,
                )
                else -> {
                    cachedShiftId = caja.id
                    turnoSinConfirmar = false
                    _state.value = alTocar.copy(motivoSinTarjeta = motivoSinTarjeta())
                    startCardPayment()
                }
            }
        }
    }

    private var cachedVenueId: String? = null
    private var cachedStaffId: String? = null

    /** D26: esta pantalla de cobro se anota en las vivas (D666, como la de la PAX), para soltar su bandera al morir sin pisar a otra. */
    private val pantallaDeCobro = paymentStateHolder.entraPantallaDeCobro()

    /**
     * 🔒 D26: el intento que ESTA instancia pasó a `AUTORIZANDO` (la barrera) y todavía no le entregó al SDK. Si la pantalla muere así,
     * el SDK nunca corrió con él: se cierra con el mismo CAS acreditado de siempre ([PaymentAttemptLedger.markSinAutorizacion]). En
     * memoria a propósito: sólo esta instancia sabe que no lanzó.
     */
    @Volatile private var intentoSinLanzar: String? = null


    /**
     * 🔴 Candado simétrico al del riel Blumon ([com.jaac.avoqado_tpv.features.payment.presentation.PaymentViewModel],
     * 2026-09-07). Este riel HOY no tiene el defecto —fija `ProcessingCash` en la primera línea
     * del `launch` y no espera red antes del POST—, pero eso lo garantiza el ORDEN de dos líneas:
     * basta meter un `await` (leer el turno, refrescar credenciales) antes de esa primera línea
     * para heredar la ráfaga de N toques = N cobros. Cuesta una línea; en Blumon el mismo hueco
     * costó 5 cobros COMPLETED sobre la misma orden en 1.7 s (SN00396, 2026-09-04).
     */
    private val cobroEnEfectivoEnVuelo = java.util.concurrent.atomic.AtomicBoolean(false)

    // 📡 POS→TPV terminal arbitration: a charge initiated by the POS over Socket.IO carries a
    // request id the caller long-polls on. Set from the navigation layer via [setSocketPaymentSource];
    // stays null for device-initiated charges (which therefore never emit).
    //
    // ⚠️ BACKED BY SavedStateHandle ON PURPOSE — do NOT "simplify" these back to plain fields.
    // The AngelPay SDK runs in its OWN Activity (com.angelpay.angelpaysdk.ui.PaymentActivity), so
    // MainActivity is stopped and Android may destroy it mid-charge. On recreation the NavController
    // restores the backstack but a PLAIN field would come back null, and the VM that RECORDS the
    // payment would not be the VM that was configured → the recorded payment carries
    // terminalPaymentRequestId = null and no terminal:payment_result is emitted → the server's
    // arbitration row stays CANCELLED/FAILED for a charge whose money actually MOVED, and the 🚨
    // reconcile alert never fires. (That the app loses foreground here is already codified by
    // ForegroundRecoveryGate.arm(reason = "angelpay_sdk_approved") in AngelPayPaymentScreen.)
    // Sólo con el proceso vivo: desde D1 (3-nov) un proceso NUEVO no restaura esta pantalla (`EstadoDelProceso`), y el
    // intento que dejó el muerto lo cubren la libreta y el servidor.
    // Cleared in [resetPayment]; the emit clears only the emitted-flag, never the request id.
    private var _paymentSource: String?              // "SOCKET" | null
        get() = savedStateHandle[KEY_PAYMENT_SOURCE]
        set(value) { savedStateHandle[KEY_PAYMENT_SOURCE] = value }
    private var _socketRequestId: String?
        get() = savedStateHandle[KEY_SOCKET_REQUEST_ID]
        set(value) { savedStateHandle[KEY_SOCKET_REQUEST_ID] = value }

    // One emit per request — tracked separately so the REQUEST ID SURVIVES the emit. Clearing the
    // id on emit (the old behavior) silently broke retry-after-decline: the decline emits "failed"
    // and nulls the id, the cashier retries ON THE TERMINAL, the card is APPROVED, and the recorded
    // payment carries terminalPaymentRequestId = null → the server can never reconcile the FAILED
    // row to COMPLETED and the 🚨 "money moved despite close" alert never fires.
    private var _socketResultEmitted: Boolean
        get() = savedStateHandle[KEY_SOCKET_EMITTED] ?: false
        set(value) { savedStateHandle[KEY_SOCKET_EMITTED] = value }

    // 🔒 Un VM = una solicitud: se fija en la PRIMERA llamada a [setSocketPaymentSource] (con id o
    // con null, null para un cobro local) y NUNCA se suelta — ni en [resetPayment]. Ver ahí el porqué.
    // [solicitudVinculada] es el id que fijó esa llamada (null = cobro local); a diferencia de
    // [_socketRequestId], sobrevive a [resetPayment] para reconocer el MISMO id sin alarma.
    private var vinculoFijado: Boolean
        get() = savedStateHandle[KEY_VINCULO_FIJADO] ?: false
        set(value) { savedStateHandle[KEY_VINCULO_FIJADO] = value }
    private var solicitudVinculada: String?
        get() = savedStateHandle[KEY_SOLICITUD_VINCULADA]
        set(value) { savedStateHandle[KEY_SOLICITUD_VINCULADA] = value }
    // 🔒 D6 (2-nov): ¿la PRIMERA entrada de este VM fue remota? También con un id inválido, y también tras [resetPayment] o una
    // recreación en el mismo proceso: un cobro del POS sin su identidad se rechaza, nunca se degrada a venta local.
    private var entradaOriginalRemota: Boolean
        get() = savedStateHandle[KEY_ENTRADA_REMOTA] ?: false
        set(value) { savedStateHandle[KEY_ENTRADA_REMOTA] = value }

    /**
     * 🔴 D2 (12-nov, tarjeta `hz:72be07e6:D2`): el intento que ESTA pantalla le entregó al SDK embebido ([launchSdkRequest]).
     *
     * La pantalla de cobro del SDK es otra Activity: con ella al frente, Android puede destruir la principal (proceso vivo) y el
     * ViewModel nuevo nace con la RAM vacía —importe, propina, orden, intento—. El resultado del SDK le llega en la PRIMERA
     * composición, antes del auto-arranque de la pantalla. El cobro del POS encontraba su fila por la solicitud; el LOCAL no tenía
     * con qué, y el aprobado se registraba con ceros, sin orden y con una llave NUEVA (la fila se quedaba AUTORIZANDO y la
     * recuperación lo registraba otra vez después). Con esta llave se adopta por identidad ([adoptarIntentoDelSdkSiSeRecreo]).
     * Sólo sirve con el proceso vivo: uno nuevo no restaura esta pantalla (`EstadoDelProceso`). La borran [resetPayment] y
     * [retryAfterError].
     */
    private var intentoLanzadoAlSdk: String?
        get() = savedStateHandle[KEY_INTENTO_LANZADO]
        set(value) { savedStateHandle[KEY_INTENTO_LANZADO] = value }

    /**
     * 🔴 D2: un ViewModel recreado está registrando el resultado del SDK de SU intento. Mientras tanto [initPayment] (el
     * auto-arranque de la pantalla, que corre DESPUÉS de que llega el resultado) no hace nada: pisaría el importe y la propina
     * con los argumentos de la pantalla —un cobro local trae la propina del asistente, no de los argumentos—, abriría OTRO
     * intento y pintaría «Método de pago» encima del registro.
     */
    private var registrandoResultadoTrasRecrear = false

    /**
     * 🔴 D2 (Codex r1-r3): un ViewModel recreado adoptó el resultado del SDK SIN el contexto de su intento (la libreta no devolvió
     * su fila): importe, propina y orden siguen vacíos y NO son cifras. Con esto encendido no se registra desde la RAM ([onAngelPaySdkResult]),
     * S5 no pinta un recibo ([manejarConfirmacionDelServidor]), el ticket de rechazo omite el importe ([imprimirTicketDeRechazo]) y la
     * telemetría no reporta $0. Se limpia en [resetPayment] y [retryAfterError].
     */
    private var contextoDelIntentoDesconocido = false

    /**
     * 🔒 D6 (2-nov, «ninguna duda de cobro sin salida»): ¿este cobro conserva la identidad con la que nació? La libreta acepta
     * contextos locales, así que sólo este VM sabe que nació remoto. Una entrada local siempre pasa; una remota sólo con su id
     * original, tal cual, en el enlace que va al contexto. Nunca se reconstruye el id desde otro lado: se rechaza.
     * `RemotePaymentRequestEntity.from` marca la fila como nacida bajo la barrera porque esta guarda existe.
     */
    private fun laIdentidadRemotaSigueIntacta(): Boolean =
        !entradaOriginalRemota || (solicitudVinculada != null && _socketRequestId == solicitudVinculada)

    // 🛡️ IDEMPOTENCY KEY (2026-04-08) — Stripe/Square/Toast pattern
    // UUID v4 generated ONCE per logical payment attempt and reused on every retry.
    // Generated in initPayment() and cleared in resetPayment(). Cleared explicitly so
    // each new attempt gets a fresh key.
    private var currentPaymentAttemptId: String? = null
    // Consumes external payment callback only once per launched attempt.
    private var consumedResultAttemptId: String? = null
    // 📒 [Libreta] Fingerprint of the last attempt THIS ViewModel instance successfully opened
    // a ledger row for: attemptId + the EXACT cents it was opened with. AngelPay deliberately
    // REUSES the attemptId on retry-after-decline (see [retryAfterError]) and on the SDK→
    // app-to-app in-session fallback — both with IDENTICAL amounts — and without this guard
    // every one of those legit reuses would trip the ledger's PK-collision "REUSE" alarm.
    // The guard is AMOUNT-AWARE on purpose: a stale attemptId reused for DIFFERENT money
    // (state contamination — initPayment overwrites pendingAmount/pendingTip while
    // ensurePaymentAttemptId only generates when null) is exactly the dedup-swallowed
    // double-charge signal spec §6 reserves the alarm for, so ANY cent mismatch falls through
    // to openAttempt and lets the collision alarm fire. Armed ONLY when openAttempt reported
    // success — a collided/failed open must never arm the suppression. Purely ledger
    // bookkeeping; NOT cleared in resetPayment() on purpose — a new attempt generates a fresh
    // UUID, so the comparison self-corrects, and a post-process-death VM starts at null and
    // opens normally.
    private var ledgerOpenedAttemptId: String? = null
    private var authorizationWasLaunched = false

    /**
     * 🔴 D36 (hz:e82938e1:D36): esta pantalla de cobro YA intentó cobrar (tarjeta, efectivo o cripto) al menos una vez. A propósito
     * NO se limpia en [resetPayment] ni en ningún otro lado: «atrás» desde Cobrar sólo pide anular la venta en el SERVIDOR si esta
     * pantalla NUNCA intentó cobrarla, y cada cobro abre su propia pantalla (un ViewModel por entrada de navegación). Aquí la llave del
     * intento NO sirve de señal: [ensurePaymentAttemptId] corre al preparar el cobro, antes de cualquier toque (Codex D36 r1 #4).
     */
    @Volatile private var seIntentoCobrar = false

    /** D36: ¿esta pantalla intentó cobrar alguna vez? Lo lee la navegación ANTES de pedir que se anule la venta de Cobrar. */
    fun yaSeIntentoCobrar(): Boolean = seIntentoCobrar
    // 🔴 T26 / H.3: desenlace final RETENIDO de un cobro remoto que falló ANTES de autorizar
    // (mensaje para el POS). Sale como `failed + PRE_AUTHORIZATION` sólo al cancelar/salir o al
    // vencer el reloj de abandono — nunca mientras la pantalla ofrezca reintentar.
    private var finalPreAutorizacionRetenido: String? = null
    // 🔴 T26 / H.3: ya salió el final de esta solicitud por el reloj de abandono; la terminal ya
    // no la ejecuta. Se limpia con una solicitud nueva o con resetPayment.
    private var solicitudCerradaAntesDeAutorizar = false
    private var confirmedNegativeOutcome = false
    private var confirmedNegativeEvidence: String? = null

    // ── Ventana de confirmación (Task 7): la pantalla espera el veredicto del SERVIDOR ─────────
    private var esperaAlServidorJob: Job? = null
    private var declaracionJob: Job? = null     // single-flight: nunca dos POST de declaración en vuelo (Codex, Task 0 R4, P5)
    private var resolutionId: String? = null   // UNA vez por intento: el replay es idempotente en el servidor
    /**
     * 🔴 Codex r8 (P2-6): la cuenta de cobro con la que viajó al SDK un intento RESTAURADO de su fila (recreación de la
     * pantalla). El registro la leía de [_currentMerchant] —la cuenta elegida AHORA, quizá para OTRO cobro—:
     * el aprobado rezagado de A (cuenta M1) se registraba con la referencia y el importe de A… y la cuenta M2 de B.
     * Va atada al NÚMERO de intento ([intentoRestaurado]), no a una bandera: un intento nuevo trae otro número y vuelve solo a
     * la cuenta elegida, sin depender de que alguien se acuerde de limpiar.
     */
    private var intentoRestaurado: String? = null
    private var cuentaDelIntentoRestaurado: String? = null

    /** La cuenta con la que se REGISTRA el intento en curso: la de su fila si es el restaurado; si no, la elegida. */
    private fun cuentaParaRegistrar(): String? =
        if (currentPaymentAttemptId != null && currentPaymentAttemptId == intentoRestaurado) cuentaDelIntentoRestaurado
        else _currentMerchant.value?.merchantAccountId
    /**
     * Veto de dinero POR INTENTO (Codex, Task 0 R4, P5): se enciende ANTES de suspender para guardar una evidencia de dinero y
     * ya nunca se apaga en este cobro. Con él encendido no se intenta ni se muestra ninguna liberación aunque la fila conserve
     * una liberación vieja o llegue una respuesta atrasada sin dinero. Se limpia sólo en `resetPayment()`.
     */
    private var vetoDeDineroDelIntento: String? = null
    /**
     * La pantalla anunció una liberación («se puede volver a cobrar») en este cobro; S5 lo usa para saber que tiene que
     * desmentirla. También la enciende el «no se cobró» del SDK 1.0.19 en un cobro del POS ([cerrarSinAutorizacion]).
     */
    private var liberacionMostrada = false
    /**
     * Codex r2 (P1-2 residual b): el último aviso S5 de ESTE intento. S5 lo publica aunque su propia escritura haya fallado
     * (`registrado = false` sin nada en la fila); cuando el dinero sólo consta en el veto, con él se deja durable EL MISMO
     * veredicto que S5 habría escrito ([dejarDuraderoElVeto]). Se limpia con el veto, en `resetPayment()`.
     */
    private var avisoS5DelIntento: SocketEvent.TerminalPaymentConfirmed? = null
    /**
     * El «no se cobró» del SDK 1.0.19 ANUNCIADO en un cobro del POS ([cerrarSinAutorizacion]): venue y motivo de ESE cierre.
     * Si un S5 sin registrar lo desmiente, la evidencia se deja durable y, si no se puede, se reabre SÓLO esa fila.
     */
    private var cierreSinAutorizacionAnunciado: CierreAnunciado? = null

    @VisibleForTesting internal var msEsperaAlServidor: Long = MS_ESPERA_AL_SERVIDOR
    /** Ronda 20: un Pago rápido en duda espera el aviso del banco 10 s (no 45: esa es la ventana de un cobro del POS). */
    @VisibleForTesting internal var msEsperaLocal: Long = LedgerServerRecovery.ESPERA_AL_AVISO_DEL_BANCO_MS
    /** Ronda 20: la liberación sola se pide UNA vez por intento: si el servidor dijo que no, repetirla no cambia nada. */
    private var liberacionSolaPedidaPara: String? = null
    @VisibleForTesting internal var msEntreConsultasS6: Long = MS_ENTRE_CONSULTAS_S6
    @VisibleForTesting internal var msMostrarLiberada: Long = MS_MOSTRAR_LIBERADA

    /**
     * 🛑 H.3 — desenlace NEGATIVO de un cobro remoto que ya llegó al SDK (rechazo del banco o aviso EMV)
     * y que se RETIENE mientras la pantalla ofrezca reintentar ESA MISMA solicitud.
     *
     * Antes salía en el instante del rechazo: el servidor lo daba por «no se cobró», la tablet soltaba su
     * llave y el cajero podía cobrar de otra forma… mientras la terminal seguía ofreciendo «Reintentar»
     * sobre la MISMA solicitud. Si ese reintento aprobaba, el cliente pagaba dos veces (P1-2 de la
     * auditoría del 11-sep; en producción hay 6 filas COMPLETED con `failureCode = TPV_ERROR` que son
     * exactamente ese patrón). Sale al salir/cancelar o cuando vence el reloj de abandono, y desde ese
     * momento la solicitud queda CERCADA en la bandeja.
     */
    private var declinacionRetenida: DesenlaceRetenido? = null

    /** El POS canceló esta solicitud y la terminal lo aceptó: este cobro ya no continúa por ningún camino. */
    @Volatile private var cobroCanceladoPorElPos = false

    private data class DesenlaceRetenido(val evidencia: String?, val mensaje: String?)

    /** Lo que la pantalla muestra cuando el POS canceló (o llegó tarde). Null = no hay nada que decir. */
    private val _mensajeDelPos = MutableStateFlow<String?>(null)
    val mensajeDelPos: StateFlow<String?> = _mensajeDelPos.asStateFlow()

    /**
     * 🚪 Salida AUTOMÁTICA de la pantalla de cobro (Task 10, QA en la Nexgo N86, 17-sep). Tras liberar un cobro (ventana de
     * 30 s o declaración del cajero) este ViewModel vuelve solo a [AngelPayPaymentState.Idle]; para `AngelPayPaymentScreen`
     * con monto, `Idle` es «preparando el cobro» (el cargando) y su auto-arranque no se vuelve a disparar —sus llaves no
     * cambian—, así que la terminal se quedaba en el cargando para siempre. Cada elemento le pide a la pantalla la MISMA
     * salida que su botón «Regresar».
     *
     * Evento de UNA vez, a propósito un `Channel` y no estado: cada elemento se entrega a UN colector y una sola vez —no se
     * repite al recrear la pantalla ni al rotar— y, si en ese instante nadie escucha, espera a la pantalla que vuelva.
     * `CONFLATED`: dos salidas pendientes son la misma salida. Sólo lo alimenta [pedirSalidaSiSeReinicio].
     */
    private val _salidaAutomatica = Channel<Unit>(Channel.CONFLATED)
    val salidaAutomatica: Flow<Unit> = _salidaAutomatica.receiveAsFlow()

    private var pendingProcessorAffiliation: String? = null
    private var ledgerOpenedAmountCents: Long? = null
    private var ledgerOpenedTipCents: Long? = null

    /**
     * Checkpoint 2 · N1: el `attemptId` que ya recibió un ACK AUTORIZADOR del servidor (S1). Sólo con ACK positivo se
     * salta la espera en un relanzamiento con la misma llave (fallback SDK→app-to-app); tras un timeout/ERROR se vuelve
     * a esperar (segunda oportunidad de vincular). Se limpia con la llave.
     */
    private var linkAutorizado: String? = null

    /**
     * La ÚLTIMA decisión del vínculo que resolvió la pantalla por sí misma (NOT_OWNER, no ejecutable, llave rechazada):
     * el llamador no traduce el `false` del helper como un fallo de la cerca. Null = no decidió nada.
     */
    private var decisionQueResolvioLaPantalla: DecisionDelVinculo? = null

    // 🔐 D308 mid-payment session recovery (2026-07-03). The SDK can report
    // isAuthenticated()=true locally while the server-side session is dead, so the
    // expiry only surfaces as AppErrorCatalog D308 in the PaymentResult. We keep the
    // last launched request to re-launch it once after handleAuthExpiry(); the
    // attempt id guard caps recovery at ONE re-auth per payment attempt.
    private var lastSdkLaunchRequest: PaymentRequest? = null
    private var lastSdkLaunchUsedTipFallback: Boolean = false
    private var authExpiryRetriedAttemptId: String? = null

    // 🪙 B4Bit request ID currently in-flight. Used to filter Socket.IO events
    // so we only react to OUR pending crypto payment.
    private var currentCryptoOperationKey: String?
        get() = savedStateHandle["b2_crypto_operation_key"]
        set(value) { savedStateHandle["b2_crypto_operation_key"] = value }
    private var currentCryptoRequestId: String? = null

    private fun backendRecordFailureState(paymentLabel: String, error: Throwable): AngelPayPaymentState.Error {
        val detail = error.message ?: "error desconocido"
        return AngelPayPaymentState.Error(
            message = "$paymentLabel fue procesado, pero no se pudo registrar en Avoqado. No vuelvas a cobrar; revisa transacciones o avisa al supervisor. Detalle: $detail",
            canRetry = false,
        )
    }

    /**
     * 💥 Last-resort money-safety guard: a charge ALREADY moved money but we cannot reconstruct
     * venue/staff (session fully gone) so we can neither record NOR enqueue it — both require
     * venue+staff. We MUST NOT silently drop the sale: alert loudly for manual reconciliation and
     * report the caller a single "success" (money moved). Extremely rare — venue/staff are cached at
     * initPayment AND recoverable from authRepository/secureStorage before we ever reach here.
     */
    private fun reportChargedButUnrecordable(
        paymentLabel: String,
        error: Throwable,
    ): AngelPayPaymentState.Error {
        Timber.e(error, "💥 [AngelPay] $paymentLabel: money moved but venue/staff unrecoverable — cannot record OR enqueue")
        observability.logWarning(
            tag = "AngelPayChargeOrphaned",
            message = "$paymentLabel cobrado pero imposible registrar/encolar (sesión perdida)",
            metadata = mapOf(
                "amount" to pendingAmount.add(pendingTip).toPlainString(),
                "attemptId" to (currentPaymentAttemptId ?: "none"),
                "socketRequestId" to (_socketRequestId ?: "none"),
                "error" to (error.message ?: "unknown"),
            ),
        )
        // 📡 money moved ⇒ tell the caller success ONCE (guard de-dupes via _socketResultEmitted).
        emitSocketResultIfSocketSourced(status = "success")
        return backendRecordFailureState(paymentLabel, error)
    }

    /**
     * AngelPay already moved the money — a backend recording failure must NEVER
     * strand the sale (P1 fix 2026-07-09). Persist it to the offline queue so
     * [com.jaac.avoqado_tpv.core.data.workers.PaymentSyncWorker] replays it: the
     * same idempotencyKey + referenceNumber travel with the row, so backend dedup
     * makes the replay safe even if the original request actually landed. Falls
     * back to the manual-review error state only if the LOCAL enqueue also fails.
     */
    /**
     * Checkpoint 2 (diseño v3, E1/E4/E5): el 2xx del REST NO siempre es una venta normal. Se aplica como VEREDICTO del
     * servidor por la MISMA regla que S5 y S6 ([PaymentAttemptLedger.aplicarVeredictoDelServidor]: libreta y bandeja en una
     * transacción; REGISTRADO sólo con un veredicto final aprobado y los mismos montos) y la pantalla dice lo que pasó:
     *  - RECORDED ⇒ `Success` y el resultado al POS como hoy (este VM reporta SU propio desenlace: el servidor decide si
     *    liga la solicitud; un COMPLETED sin ligar sigue siendo el cobro de esta terminal).
     *  - segunda captura con GANADOR acreditado ⇒ `Success(aviso)` («posible cobro doble; Avoqado lo concilia») y al POS
     *    `success` con el ganador — la solicitud sí está cobrada, por el ganador.
     *  - colisión / PENDING sin ganador ⇒ el banco aprobó y el servidor conserva el cobro como EVIDENCIA: ni `Success` ni
     *    `failed`; la bandeja conserva su obligación (nada se emite) y la pantalla lo dice. Avoqado concilia.
     * Un fallo al persistir el veredicto no cambia el dinero (ya es durable en el servidor): se registra y N3 lo retoma.
     */
    private suspend fun aplicarVeredictoDelRest(
        paymentContext: PaymentContext.AngelPayPayment,
        cardDetails: CardDetails,
        receipt: PaymentReceipt,
        successState: AngelPayPaymentState.Success,
        folio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio? = null,
    ) {
        val attemptId = paymentContext.idempotencyKey
        var decision: ResultadoDelVeredicto? = null
        if (attemptId != null) {
            // 📒 [Libreta] HOST_RESPONDIO → AUTORIZADO (card facts); el paso a REGISTRADO lo decide el veredicto.
            paymentAttemptLedger.markAuthorized(attemptId, cardDetails.maskedPan.ifBlank { null }, cardDetails.cardBrand.name, cardDetails.entryMode.name)
            decision = paymentAttemptLedger.aplicarVeredictoDelServidor(
                VeredictoDeIntento.desdeRecibo(
                    venueId = paymentContext.venueId, attemptId = attemptId,
                    requestId = _socketRequestId?.takeIf { _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET }, receipt = receipt,
                ),
            ).getOrNull() // un fallo de Room no cambia lo que el servidor ya registró: la fila queda para N3/S6
        }
        val veredicto = receipt.veredictoDelServidor
        val ganador = receipt.ganadorAcreditado
        // Codex (código, P1-1): la pantalla consume la DECISIÓN de la libreta, no sólo el recibo. Un rechazo (otro Payment, datos
        // distintos, pertenencia) o un RECORDED que la libreta guarda SIN liberar por contradicción (importes distintos a los de
        // esta terminal) no es un «cobrado» limpio ni se reporta `success`: el servidor arbitra y Avoqado lo concilia. Un
        // veredicto ya aplicado antes (S5 llegó primero, sin transición nueva) sigue siendo éxito; una segunda captura
        // aplicada conserva su aviso aunque sea contradicción por definición.
        val libretaLoRechazo = decision != null && decision.decision in setOf(
            ResultadoDelVeredicto.Decision.RECHAZADO_OTRO_PAYMENT, ResultadoDelVeredicto.Decision.RECHAZADO_DATOS_DISTINTOS,
            ResultadoDelVeredicto.Decision.RECHAZADO_PERTENENCIA,
        )
        val recordedSinLiberar = decision?.decision == ResultadoDelVeredicto.Decision.GUARDADO_SIN_LIBERAR &&
            veredicto == VeredictoDelServidor.RECORDED
        when {
            libretaLoRechazo || recordedSinLiberar -> {
                Timber.e(
                    "🚨 [AngelPay] el REST registró %s como %s pero la libreta lo %s (%s) | attemptId=%s",
                    receipt.paymentId, veredicto, if (libretaLoRechazo) "RECHAZÓ" else "guarda SIN liberar (contradicción)",
                    decision?.decision, attemptId,
                )
                observability.logError(
                    tag = "AngelPayVeredictoRest",
                    message = "Veredicto del REST no acreditado por la libreta: ${decision?.decision}",
                    error = null,
                    metadata = mapOf("attemptId" to (attemptId ?: "none"), "paymentId" to (receipt.paymentId), "outcome" to veredicto.name),
                )
                _mensajeDelPos.value = CobroRemotoDelPos.REGISTRADO_CON_DISCREPANCIA
                _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.REGISTRADO_CON_DISCREPANCIA, canRetry = false)
            }
            veredicto == VeredictoDelServidor.RECORDED -> {
                // 🧾 P4: registrado ⇒ aceptar el folio y la comanda de apoyo, ANTES del recibo de siempre. No espera.
                folio?.let { despuesDeCobrarFolio?.alConfirmarse(it) }
                _state.value = successState.copy(receipt = receipt)
                // 📡 POS→TPV: report success to the caller (no-op unless socket-sourced).
                emitSocketResultIfSocketSourced(
                    status = "success",
                    paymentId = receipt.paymentId,
                    transactionId = receipt.paymentId,
                    receiptUrl = receipt.receiptUrl,
                    receiptAccessKey = receipt.accessKey,
                )
            }
            veredicto == VeredictoDelServidor.SECOND_CAPTURE_EVIDENCE && ganador != null -> {
                Timber.e("🚨 [AngelPay] SEGUNDA CAPTURA acreditada por el servidor | attemptId=%s ganador=%s", attemptId, ganador)
                _state.value = successState.copy(receipt = receipt, aviso = CobroRemotoDelPos.SEGUNDA_CAPTURA)
                emitSocketResultIfSocketSourced(status = "success", paymentId = ganador, transactionId = ganador)
            }
            else -> {
                Timber.e("🚨 [AngelPay] EVIDENCIA sin ganador acreditado (%s) | attemptId=%s paymentId=%s", veredicto, attemptId, receipt.paymentId)
                _mensajeDelPos.value = CobroRemotoDelPos.EVIDENCIA_SIN_GANADOR
                _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.EVIDENCIA_SIN_GANADOR, canRetry = false)
            }
        }
    }

    @VisibleForTesting
    internal suspend fun handleRecordFailure(
        paymentLabel: String,
        context: PaymentContext.AngelPayPayment,
        error: Throwable,
    ): AngelPayPaymentState {
        // 📡 POS→TPV: the card WAS charged (money moved) — the backend record merely failed and is
        // being enqueued for offline sync. Report SUCCESS to the POS now (founder rule 2026-07:
        // money moved ⇒ success). No paymentId yet; the synced REST record reconciles the row later.
        // No-op unless socket-sourced.
        // La aprobación bancaria ya ocurrió en tarjeta. El efectivo, que no tiene ese
        // comprobante, sólo se confirma al POS cuando su fila quedó guardada.
        val isCash = context.cardDetails?.isCash == true
        if (isCash && (com.jaac.avoqado_tpv.features.payment.domain.usecase.CashAdmissionRejectedException.identifica(error) ||
                        error is com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException)) {
            return AngelPayPaymentState.Error(if (error is com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException)
                error.message ?: "Consulta la venta guardada." else "No se guardó el cobro: ${error.message}", canRetry = false)
        }
        if (!isCash) emitSocketResultIfSocketSourced(status = "success")

        val queued = QueuedPayment(
            // UNIQUE column in Room — AngelPay can return a blank reference on edge
            // paths, so fall back to the attempt UUID to keep the row insertable.
            referenceNumber = context.referenceNumber.ifBlank {
                context.idempotencyKey ?: "ANGELPAY-${System.currentTimeMillis()}"
            },
            venueId = context.venueId,
            staffId = context.staffId,
            amount = context.amount,
            tip = context.tip,
            rating = context.rating,
            merchantAccountId = context.merchantAccountId.orEmpty(),
            blumonSerialNumber = "", // N/A — AngelPay row
            deviceSerialNumber = context.deviceSerialNumber,
            maskedPan = context.cardDetails?.maskedPan,
            cardBrand = context.cardDetails?.cardBrand?.name,
            entryMode = context.cardDetails?.entryMode?.name ?: CardEntryMode.OTHER.name,
            isInternational = context.cardDetails?.isInternational ?: false,
            cardNature = context.cardDetails?.naturalezaParaLaCola(), // D5: el replay manda el mismo método
            authorizationNumber = context.authorizationCode,
            idempotencyKey = context.idempotencyKey,
            processor = ProcessorType.ANGELPAY,
            // 📡 Carry the arbitration link through the queue — the replayed record is what
            // closes the terminal's TerminalPaymentRequest row (the watchdog can't reconcile
            // a fast payment: its row has no orderId).
            terminalPaymentRequestId = context.terminalPaymentRequestId,
            orderId = context.orderId,
            orderNumber = context.orderNumber,
            shiftId = context.shiftId,
            shiftMembership = context.shiftMembership, localShiftSessionId = context.localShiftSessionId,
            cashDrawerSessionId = context.cashDrawerSessionId,
            isPortabilidad = context.isPortabilidad,
            serialNumbers = context.serialNumbers,
            createdAt = System.currentTimeMillis(),
        )

        val enqueueResult = paymentQueueRepository.enqueue(queued)
        return if (enqueueResult.isSuccess) {
            if (isCash) emitSocketResultIfSocketSourced(status = "success")
            // 📒 [Libreta] ENTREGADA_A_COLA — pending_payments owns the money now (its own
            // idempotency + retry); the ledger row rests. For the cash path (no ledger row
            // is opened for cash) this is a CAS no-match no-op inside the ledger.
            context.idempotencyKey?.let { paymentAttemptLedger.markDeliveredToQueue(it) }
            Timber.i(
                "💾 [AngelPay] Payment queued for offline sync | ref=%s order=%s",
                queued.referenceNumber,
                queued.orderId ?: "-",
            )
            observability.logWarning(
                tag = "AngelPayRecordQueued",
                message = "Registro de pago falló — encolado para sync automático",
                metadata = mapOf(
                    "reference" to queued.referenceNumber,
                    "orderId" to (queued.orderId ?: "none"),
                    "amount" to queued.amount.toPlainString(),
                    "error" to (error.message ?: "unknown"),
                ),
            )
            // Best-effort immediate kick — the 15-min periodic worker is the guarantee.
            runCatching { PaymentSyncScheduler.runNow(appContext) }
            // 🟢 F-1 fix (spec §4.2): money moved AND it's safely queued — this is a
            // SUCCESS with a caveat, not an Error. Was AngelPayPaymentState.Error before;
            // the cashier saw a red screen on a charge that had already succeeded and
            // recharged the customer out of fear. See AngelPayPaymentState.Queued kdoc.
            AngelPayPaymentState.Queued(
                message = "$paymentLabel fue procesado, pero Avoqado no respondió. El registro quedó " +
                    "EN COLA y se completará automáticamente al recuperar conexión. NO vuelvas a cobrar.",
                authCode = context.authorizationCode.orEmpty(),
                amount = queued.amount.toPlainString(),
                tipAmount = queued.tip.toPlainString(),
                referenceNumber = queued.referenceNumber,
                orderId = queued.orderId,
                orderNumber = queued.orderNumber,
                idempotencyKey = queued.idempotencyKey,
            )
        } else {
            val enqueueError = enqueueResult.exceptionOrNull()
            Timber.e(enqueueError, "❌ [AngelPay] Offline enqueue ALSO failed")
            // Fix round 1, finding 2: thread the enqueue failure reason into the detail the
            // supervisor sees, so an index-blocked enqueue (F-7) is distinguishable from a
            // plain backend outage. Additive — backendRecordFailureState's signature is
            // untouched; the original backend error is preserved as `cause` for Crashlytics.
            val combinedError = enqueueError?.message?.let { enqueueDetail ->
                Exception(
                    "${error.message ?: "error desconocido"} | Encolado también falló: $enqueueDetail",
                    error,
                )
            } ?: error
            backendRecordFailureState(paymentLabel, combinedError)
        }
    }

    /**
     * Get the current idempotency key, generating one if there isn't one yet.
     * Idempotent — multiple calls during the same attempt return the SAME UUID.
     * Cleared by resetPayment().
     */
    private fun ensurePaymentAttemptId(): String {
        val existing = currentPaymentAttemptId
        if (existing != null) {
            Timber.d("🛡️ [AngelPay Idempotency] Reusing existing paymentAttemptId=$existing")
            return existing
        }
        val generated = java.util.UUID.randomUUID().toString()
        currentPaymentAttemptId = generated
        Timber.i("🛡️ [AngelPay Idempotency] Generated new paymentAttemptId=$generated")
        return generated
    }

    /**
     * 📒 [Libreta] Write-ahead before launching the AngelPay SDK/intent. The SDK returns
     * exactly once — if the process dies while it runs, this row + integratorReference
     * (== attemptId) are the only correlation evidence that a charge was in flight.
     *
     * Suspend on purpose: both launch sites await it, so the row is COMMITTED before the
     * launch trigger (the `Launching*` state emission the Screen reacts to) can fire —
     * the pre-SDK barrier (spec §4.4). A ledger failure never blocks the charge: the
     * ledger's entry points are runCatching inside, and this outer runCatching also
     * covers argument building (cents conversion, venue lookup).
     *
     * Single helper for both launch paths instead of the brief's duplicated block —
     * identical-by-construction beats identical-by-copy in a single-variant main/ file.
     *
     * Re-open suppression is AMOUNT-AWARE: only an attempt already opened with the SAME
     * attemptId AND the SAME amount/tip cents skips [PaymentAttemptLedger.openAttempt]
     * (the legit reuse shapes — retry-after-decline, SDK→app-to-app fallback — never change
     * the money). A cent mismatch on a reused id falls through so the ledger's PK-collision
     * "REUSE" alarm fires — see [ledgerOpenedAttemptId] for the full rationale.
     */
    @VisibleForTesting
    internal suspend fun openLedgerAttemptAndMarkAuthorizing(paymentAttemptId: String): Boolean {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        return try {
            // 🔒 D6: ANTES del atajo de «ya abierto»: misma llave y mismo dinero no prueban la procedencia.
            if (!laIdentidadRemotaSigueIntacta()) {
                Timber.e("🚨 [AngelPay Socket] Cobro remoto sin su identidad original (era %s): no entra al procesador", solicitudVinculada)
                return false
            }
            val venueId = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId() ?: return false
            val staffId = cachedStaffId ?: authRepository.getStaffId() ?: secureStorage.getStaffId() ?: return false
            val amountCents = pendingAmount.movePointRight(2).longValueExact()
            val tipCents = pendingTip.movePointRight(2).longValueExact()
            val alreadyOpened = ledgerOpenedAttemptId == paymentAttemptId &&
                ledgerOpenedAmountCents == amountCents && ledgerOpenedTipCents == tipCents
            if (!alreadyOpened) {
                val context = PaymentContext.AngelPayPayment(
                    venueId = venueId, staffId = staffId, shiftId = cachedShiftId,
                    amount = pendingAmount, tip = pendingTip, rating = pendingRating,
                    merchantAccountId = _currentMerchant.value?.merchantAccountId,
                    // 🔴 El serial REAL del aparato, sin el prefijo `AVQD-`. Este valor es el que
                    // `LedgerUnknownRecovery` lee del `payment_context_json` para preguntarle a
                    // AngelPay «¿este cobro pasó?» tras un reinicio. Con `TerminalConfig.serialNumber`
                    // —que NO es de este aparato sino de un COMERCIO Blumon, por defecto "2841548417",
                    // una PAX— el historial contesta vacío SIEMPRE y la recuperación automática queda
                    // MUERTA: ningún cobro incierto se acredita nunca. Medido el 2026-09-12.
                    deviceSerialNumber = serialParaAngelPay(secureStorage.getSerialNumber()),
                    idempotencyKey = paymentAttemptId,
                    terminalPaymentRequestId = _socketRequestId,
                    orderId = pendingOrderId, orderNumber = pendingOrderNumber,
                    isPortabilidad = pendingIsPortabilidad, serialNumbers = pendingSerialNumbers,
                )
                pendingProcessorAffiliation = runCatching { sdkGateway.getSessionInfo()?.affiliation }.getOrNull()
                val json = com.google.gson.Gson().toJsonTree(context).asJsonObject.apply {
                    addProperty("processorAffiliation", pendingProcessorAffiliation)
                }
                if (!paymentAttemptLedger.openAttemptForShift(shiftRepository, 
                        paymentAttemptId, venueId, PaymentAttemptEntity.PROCESSOR_ANGELPAY,
                        amountCents, tipCents,
                        if (pendingOrderId != null) PaymentAttemptEntity.ROUTE_ORDER else PaymentAttemptEntity.ROUTE_FAST,
                        json.toString())) return false
                ledgerOpenedAttemptId = paymentAttemptId
                ledgerOpenedAmountCents = amountCents
                ledgerOpenedTipCents = tipCents
            }
            // ── Checkpoint 2 · N1: anunciar el intento (ya DURABLE en PREPARANDO) y decidir con el ACK ANTES del SDK.
            if (!vincularIntentoAntesDelSdk(paymentAttemptId)) return false
            // A second launch is only the known pre-authorization D308/validation fallback.
            // D26 (Codex r0 #5): se anota ANTES del CAS: si Room lo confirma y la pantalla muere antes de volver, igual se sabe.
            intentoSinLanzar = paymentAttemptId
            val marked = paymentAttemptLedger.markAuthorizing(paymentAttemptId)
            marked.also { if (it) { authorizationWasLaunched = true; confirmedNegativeOutcome = false; confirmedNegativeEvidence = null } else if (intentoSinLanzar == paymentAttemptId) intentoSinLanzar = null }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e(error, "Cannot persist payment attempt; processor entry refused")
            false
        }
    }

    /**
     * Checkpoint 2 · N1 (diseño v3, D4): la fila del intento ya está commiteada en PREPARANDO. Si el cobro viene del
     * POS y la solicitud fue entregada por un servidor que contesta el vínculo (capacidad DURABLE ≥ 1, leída de la
     * bandeja por `requestId`), se anuncia `attemptId → requestId` y se decide con el ACK — ESTRICTAMENTE
     * ([DecisionDelVinculo.de]) — antes de tocar el SDK. Devuelve true si se puede seguir (CAS a AUTORIZANDO y SDK);
     * false si la decisión ya resolvió la pantalla (y deja [decisionQueResolvioLaPantalla] para el llamador).
     *
     *  - `Cobrar` ⇒ seguir (la llave queda como vínculo autorizado: un fallback con la misma llave no re-espera).
     *  - `Legacy` (ERROR, malformado, sin ACK en 4 s, sin socket) ⇒ seguir SIN vínculo: el camino certificado del
     *    checkpoint 1; un timeout no bloquea el cobro ni autoriza otro intento.
     *  - `NoEjecutable` ⇒ no SDK; PREPARANDO → DESCARTADA; el negativo (`cancelled` si el POS pidió cancelar, `failed` en
     *    los demás) sólo por la vía transaccional de H.3 — si otro intento de la solicitud bloquea, no se emite nada y
     *    PROCESSING permanece; la pantalla dice «no se inició OTRO cobro».
     *  - `NoEsDuena` (NOT_OWNER) ⇒ 🔴 no SDK, NUNCA: el servidor no acredita que esta conexión sea la dueña; PREPARANDO →
     *    DESCARTADA, `failed + PRE_AUTHORIZATION` por H.3, 🚨 con ids. Sin prometer que el servidor libere nada.
     *  - `LlaveAjena` / `Invalida` ⇒ no SDK; PREPARANDO → DESCARTADA; SIN negativo (la solicitud sigue PROCESSING); la
     *    pantalla ofrece reintentar y el reintento abre una llave NUEVA ([retryAfterError] limpia la llave). 🚨.
     * Un cancel del POS o un abandono DURANTE la espera cierran la PREPARANDO por el camino durable (el estado
     * [AngelPayPaymentState.LinkingAttempt] es pre-dinero) y la continuación no lanza el SDK: el CAS a AUTORIZANDO no
     * puede ganar sobre una fila DESCARTADA.
     */
    private suspend fun vincularIntentoAntesDelSdk(paymentAttemptId: String): Boolean {
        val requestId = _socketRequestId
        if (_paymentSource != CobroRemotoDelPos.FUENTE_SOCKET || requestId == null) return true
        if (linkAutorizado == paymentAttemptId) return true
        if (paymentAttemptLedger.capacidadDeVinculo(requestId) < 1) return true // servidor sin S1: camino legacy, sin espera
        val previo = _state.value
        _state.value = AngelPayPaymentState.LinkingAttempt(previo)
        val decision = socketManager.emitAttemptOpened(requestId, paymentAttemptId)
        if (cobroCanceladoPorElPos) return false // el POS canceló durante la espera: la bandeja ya alineó la pantalla
        // Codex (código, precisión de N1): la espera vive en la corrutina del cobro, no en un Job que `resetPayment()` cancele.
        // Si mientras llegaba el ACK la pantalla dejó de esperar (reset, otra solicitud, otro intento), el ACK es tardío y no
        // autoriza nada: la fila PREPARANDO la cierra quien la reinició y el CAS a AUTORIZANDO sigue exigiendo PREPARANDO.
        if (_state.value !is AngelPayPaymentState.LinkingAttempt || _socketRequestId != requestId) {
            Timber.w("🔗 [AngelPay] ACK tardío para %s: la pantalla ya no espera este vínculo — no se cobra", paymentAttemptId)
            return false
        }
        return when (decision) {
            is DecisionDelVinculo.Cobrar -> {
                linkAutorizado = paymentAttemptId
                _state.value = previo
                true
            }
            is DecisionDelVinculo.Legacy -> {
                Timber.w("🔗 [AngelPay] Sin vínculo (%s): se cobra por el camino legacy", decision.motivo)
                _state.value = previo
                true
            }
            is DecisionDelVinculo.NoEjecutable -> {
                decisionQueResolvioLaPantalla = decision
                paymentAttemptLedger.markDiscardedBeforeCharge(paymentAttemptId, "REQUEST_NOT_EXECUTABLE:${decision.requestStatus}")
                val mensaje = CobroRemotoDelPos.noEjecutable(decision.requestStatus, decision.yaCobrada)
                emitSocketResultIfSocketSourced(status = decision.statusNegativo, errorMessage = mensaje, outcomeEvidence = "PRE_AUTHORIZATION")
                _mensajeDelPos.value = mensaje
                _state.value = AngelPayPaymentState.Error(mensaje, canRetry = false)
                false
            }
            DecisionDelVinculo.NoEsDuena -> {
                decisionQueResolvioLaPantalla = decision
                paymentAttemptLedger.markDiscardedBeforeCharge(paymentAttemptId, "NOT_OWNER")
                Timber.e(
                    "🚨 [AngelPay] NOT_OWNER: el servidor no acredita a esta terminal como dueña | requestId=%s attemptId=%s venue=%s",
                    requestId, paymentAttemptId, cachedVenueId,
                )
                observability.logError(
                    tag = "AngelPayAttemptLink",
                    message = "terminal:payment_attempt_opened → NOT_OWNER: no se inició el cobro",
                    error = IllegalStateException("NOT_OWNER"),
                    metadata = mapOf("requestId" to requestId, "attemptId" to paymentAttemptId, "venueId" to cachedVenueId),
                )
                emitSocketResultIfSocketSourced(
                    status = "failed", errorMessage = "NOT_OWNER: esta terminal no es la dueña de la solicitud", outcomeEvidence = "PRE_AUTHORIZATION",
                )
                _mensajeDelPos.value = CobroRemotoDelPos.NO_ES_LA_DUENA
                _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.NO_ES_LA_DUENA, canRetry = false)
                false
            }
            DecisionDelVinculo.LlaveAjena, DecisionDelVinculo.Invalida -> {
                decisionQueResolvioLaPantalla = decision
                val motivo = if (decision is DecisionDelVinculo.LlaveAjena) "ATTEMPT_REUSE" else "INVALID_LINK"
                paymentAttemptLedger.markDiscardedBeforeCharge(paymentAttemptId, motivo)
                Timber.e("🚨 [AngelPay] S1 rechazó la llave (%s) | requestId=%s attemptId=%s", motivo, requestId, paymentAttemptId)
                observability.logError(
                    tag = "AngelPayAttemptLink",
                    message = "terminal:payment_attempt_opened → $motivo: llave rechazada, se ofrece reintentar con llave nueva",
                    error = IllegalStateException(motivo),
                    metadata = mapOf("requestId" to requestId, "attemptId" to paymentAttemptId),
                )
                _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.LLAVE_RECHAZADA, canRetry = true)
                false
            }
        }
    }

    /**
     * Atajo de pruebas (T26): `testSandboxDebugUnitTest` compila con
     * `ANGELPAY_SDK_ENABLED=false`, así que [startCardPayment] nunca llegaba a la ruta del
     * SDK en pruebas. Extiende el mismo atajo que [launchSdkRequest]. En producción vale
     * `false` y no cambia nada.
     */
    @VisibleForTesting
    internal var flujoSdkForzadoParaPruebas: Boolean = false

    private fun isSdkFlowEnabled(): Boolean {
        val settings = tpvSettingsRepository.getCurrentSettings()
        return (BuildConfig.ANGELPAY_SDK_ENABLED || flujoSdkForzadoParaPruebas) && settings.angelPaySdkEnabled
    }

    private fun isAppToAppFallbackEnabled(): Boolean {
        val settings = tpvSettingsRepository.getCurrentSettings()
        return BuildConfig.ANGELPAY_SDK_FALLBACK_ENABLED && settings.angelPaySdkFallbackEnabled
    }

    /** El mismo éxito que arma [startCashPayment] cuando el registro entra en vivo. */
    private fun AngelPayPaymentState.Queued.conSuRecibo(recibo: PaymentReceipt) = AngelPayPaymentState.Success(
        authCode = authCode, amount = amount, tipAmount = tipAmount?.takeIf { it.toBigDecimal().signum() > 0 }, receipt = recibo,
        referenceNumber = referenceNumber, orderId = orderId, orderNumber = orderNumber, isCash = true,
    )

    /** D4 + Codex r1: el verde sólo si la fila es ESTA venta y subió sin nada pendiente. Si no, se queda en ámbar como antes. */
    private fun subioLimpia(
        enCola: AngelPayPaymentState.Queued,
        fila: com.jaac.avoqado_tpv.features.payment.domain.repository.EstadoEnCola?,
    ): Boolean = fila?.esElEfectivoRegistrado(enCola.idempotencyKey, enCola.amount, enCola.tipAmount ?: "0") == true

    init {
        // 📡 Publish "is a charge genuinely active?" to the shared PaymentStateHolder so the
        // socket/BLE charge dispatcher (AppNavigation) can tell a live charge from a stale
        // RESOLVED result screen. Single funnel over our own state stream — a decline that
        // leaves the Error screen up is NOT active, so it no longer blocks the next POS charge.
        // (Idle/Success/Queued/Error/Cancelled = resolved → not active; every other state =
        // working.) F-1 fix round 1: Queued is a RESOLVED outcome (money moved, safely queued)
        // exactly like Success/Error/Cancelled — omitting it here reopened the exact "screen
        // stays up, terminal rejects every subsequent POS charge" bug from 2026-07-14, because
        // this path used to publish Error (which WAS in the list) before the F-1 fix.
        viewModelScope.launch {
            state.collect { s ->
                paymentStateHolder.setChargeAttemptActive(
                    s !is AngelPayPaymentState.Idle &&
                        s !is AngelPayPaymentState.Success &&
                        s !is AngelPayPaymentState.Queued &&
                        s !is AngelPayPaymentState.Error &&
                        s !is AngelPayPaymentState.Cancelled &&
                        // D26 (Codex r0 #7): la DUDA llega cuando el SDK ya regresó: aparta su venta, no la terminal. La siguiente venta
                        // del POS puede abrir su pantalla encima; la duda sigue en la libreta y en el aviso de Inicio.
                        s !is AngelPayPaymentState.ResultadoIncierto,
                )
            }
        }

        // 🧾 D4 (10-nov): el recibo «EN COLA» se quedaba así aunque la cola ya hubiera subido la venta. Mientras ESE
        // recibo esté a la vista se vigila su fila y, sólo si de verdad es esa venta y quedó limpia, cambia a
        // «registrado» (ver [subioLimpia]). Al salir del recibo, el flatMapLatest deja de vigilar.
        // Unconfined: el vigía sólo lee y hace compareAndSet de un StateFlow (seguro en cualquier hilo), así que no pide
        // Dispatchers.Main. Pedirlo tronaba el CI cuando un cobro seguía en Dispatchers.IO tras terminar su prueba.
        viewModelScope.launch(Dispatchers.Unconfined) {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            state.map { (it as? AngelPayPaymentState.Queued)?.takeUnless { q -> q.registrado }?.referenceNumber }
                .distinctUntilChanged()
                .flatMapLatest { ref ->
                    if (ref == null) emptyFlow()
                    else paymentQueueRepository.observarEstadoDeVenta(ref).map { ref to it }
                }
                .collect { (ref, fila) ->
                    val enCola = _state.value as? AngelPayPaymentState.Queued ?: return@collect
                    if (enCola.referenceNumber != ref || enCola.registrado || !subioLimpia(enCola, fila)) return@collect
                    // hz:cceb81fb:D1: con su recibo a la mano la pantalla pasa al éxito de siempre (QR, papel, correo), como la PAX.
                    val recibo = enCola.idempotencyKey?.let(paymentQueueRepository::reciboDe)?.takeIf { it.veredictoDelServidor.esVentaNormal }
                    val yaRegistrada = if (recibo == null) enCola.copy(registrado = true, message = MENSAJE_REGISTRADO)
                        else enCola.conSuRecibo(recibo)
                    if (_state.compareAndSet(enCola, yaRegistrada)) {
                        Timber.i("🧾 [AngelPay] La venta en cola ya quedó registrada: ref=%s", ref)
                    }
                }
        }

        // 🧾 hz:23711749:D2: lo mismo para la venta de «Cobrar» sin internet, cuyo éxito nace sin ticket. Con cada cambio de su fila, y
        // mientras ESE éxito siga a la vista, [ticketSiYaSeRegistro] lo completa. Si la cola no se deja leer, la pantalla queda como estaba y se vuelve a intentar.
        viewModelScope.launch(Dispatchers.Unconfined) {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            state.map { (it as? AngelPayPaymentState.Success)?.takeIf { e -> e.isCash && e.receipt == null && ventaLocal != null }?.referenceNumber }
                .distinctUntilChanged()
                .flatMapLatest { ref ->
                    if (ref == null) emptyFlow()
                    else paymentQueueRepository.observarEstadoDeVenta(ref)
                        .retry { Timber.w(it, "🧾 [AngelPay] No se pudo leer la venta guardada; se reintenta"); delay(3_000); true }
                }
                .collect { fila ->
                    if (fila == null) return@collect
                    val venta = ventaLocal ?: return@collect
                    val exito = _state.value as? AngelPayPaymentState.Success ?: return@collect
                    ticketSiYaSeRegistro(venta, exito, fila)
                }
        }

        // 💵 D2: «Método de pago» sigue a la conexión mientras está a la vista (sólo efectivo ⇄ tarjeta). Con
        // soloEfectivo el motivo es fijo; sólo reescribe si la pantalla sigue en el MISMO estado (compareAndSet).
        viewModelScope.launch {
            connectionStateManager.connectionState.collect {
                val estado = _state.value as? AngelPayPaymentState.SelectingMerchant ?: return@collect
                val motivo = motivoSinTarjeta()
                if (motivo != estado.motivoSinTarjeta &&
                    _state.compareAndSet(estado, estado.copy(motivoSinTarjeta = motivo))
                ) {
                    Timber.i("💵 [AngelPay] Cambió la conexión en «Método de pago»: sólo efectivo=${motivo != null}")
                }
            }
        }

        // Load AngelPay merchants
        viewModelScope.launch {
            merchantRepository.getActiveMerchants().collect { allMerchants ->
                val angelPayMerchants = allMerchants.filter { it.processorType == ProcessorType.ANGELPAY }
                _merchants.value = angelPayMerchants
                // Auto-select if single merchant
                if (angelPayMerchants.size == 1 && _currentMerchant.value == null) {
                    _currentMerchant.value = angelPayMerchants.first()
                }
                // Hydrate _currentMerchant from the persisted active merchant
                // when there's more than one option. Without this hydration:
                //   - The green banner ("AngelPay: <X>") reads from
                //     `AngelPayMerchantRepository.activeAngelPayMerchantId`
                //     which IS persisted across screen entries.
                //   - But `_currentMerchant` lives only in this VM and stays
                //     null on first composition with multi-merchant accounts
                //     → the Tarjeta button reads `currentMerchant != null` →
                //     stays disabled even though the SDK is already
                //     authenticated to the merchant the banner shows.
                //   - The operator's only workaround was tapping "Cambiar
                //     cuenta" and re-selecting the SAME merchant just to
                //     trigger `selectMerchant()` which populates
                //     `_currentMerchant`.
                if (_currentMerchant.value == null && angelPayMerchants.size > 1) {
                    val activeId = angelPayMerchantRepository.activeAngelPayMerchantId.value
                    if (activeId != null) {
                        val matched = angelPayMerchants.firstOrNull { merchant ->
                            merchant.externalMerchantId?.toIntOrNull() == activeId
                        }
                        if (matched != null) {
                            _currentMerchant.value = matched
                            Timber.d(
                                "🔶 [AngelPay] Hydrated _currentMerchant from cached activeId=%s → %s",
                                activeId,
                                matched.displayName,
                            )
                        }
                    }
                }
                Timber.d("🔶 [AngelPay] Merchants loaded: ${angelPayMerchants.size} AngelPay")
            }
        }

        // Mirror late changes in `activeAngelPayMerchantId` into
        // `_currentMerchant` so the Tarjeta button enables even when the
        // SDK finishes its auth/cache refresh AFTER the merchants list
        // already loaded (race with the collector above).
        //
        // Guard: only hydrate when `_currentMerchant` is null so an
        // in-flight `selectMerchant()` flow (which sets `_currentMerchant`
        // optimistically before the repo commits) is never clobbered.
        viewModelScope.launch {
            angelPayMerchantRepository.activeAngelPayMerchantId.collect { activeId ->
                if (activeId == null) return@collect
                if (_currentMerchant.value != null) return@collect
                val matched = _merchants.value.firstOrNull { merchant ->
                    merchant.externalMerchantId?.toIntOrNull() == activeId
                } ?: return@collect
                _currentMerchant.value = matched
                Timber.d(
                    "🔶 [AngelPay] Late-hydrated _currentMerchant from activeId=%s → %s",
                    activeId,
                    matched.displayName,
                )
            }
        }

        // 🧭 D3 (founder, 13-nov): con «Método de pago» a la vista, cualquier cambio en la regla, las cuentas, la cuenta
        // elegida, la sesión de AngelPay o la pantalla vuelve a revisar si la cuenta elegida puede cobrar esta venta; si no,
        // pasa sola a la permitida ([revisarCuentaPermitida]). Cubre las cuentas que cargan tarde (Codex r2 #1) y el cambio
        // de un cobro anterior que termina tarde.
        viewModelScope.launch {
            kotlinx.coroutines.flow.merge(
                _merchantRouting, _merchants, _currentMerchant, _selectionInProgress, _state,
                angelPayAuthRepository.state, angelPayMerchantRepository.inFlightSwitch,
            ).collect { revisarCuentaPermitida() }
        }

        // 🪙 Subscribe to Socket.IO crypto events for B4Bit webhook callbacks.
        // Same logic as PaymentViewModel — only handle events whose requestId
        // matches our `currentCryptoRequestId`.
        viewModelScope.launch {
            socketManager.events.collect { event ->
                when (event) {
                    is SocketEvent.CryptoPaymentConfirmed -> {
                        Timber.i("🪙 [AngelPay Socket] Crypto confirmed: ${event.requestId}")
                        handleCryptoPaymentConfirmed(event)
                    }
                    is SocketEvent.CryptoPaymentFailed -> {
                        Timber.w("🪙 [AngelPay Socket] Crypto failed: ${event.requestId} - ${event.reason}")
                        handleCryptoPaymentFailed(event)
                    }
                    // 🛑 C.5: el POS canceló. La decisión ya la tomó la bandeja (durable); esto es sólo el
                    // aviso en pantalla, filtrado por la solicitud de ESTE cobro — `events` tiene replay = 1
                    // y un suscriptor nuevo recibe el último evento, que puede ser de otra solicitud.
                    is SocketEvent.TerminalPaymentCancel -> manejarCancelacionRemota(event)
                    // S5 (checkpoint 2 · N2): el webhook registró el dinero de ESTE intento. Lo durable ya lo hizo la
                    // libreta (SocketManager); aquí sólo la pantalla, y sólo para el intento de ESTE cobro.
                    is SocketEvent.TerminalPaymentConfirmed -> manejarConfirmacionDelServidor(event)
                    else -> Unit // Other events handled elsewhere
                }
            }
        }
    }

    // ── Initialization ────────────────────────────────────────────────

    /**
     * Start payment flow: validate shift → determine first pre-payment step.
     *
     * @param amount Payment amount as string (e.g., "150.00")
     * @param orderId Optional order ID (null = fast payment)
     * @param orderNumber Optional order number for display
     * @param skipReview When true, bypass the rating/tip screens (serialized SIM sales or
     *   POS-initiated payments). Any valid external tip/rating is still retained; this flag only
     *   controls which screens are shown. Pre-payment verification is still honored via
     *   `showVerificationScreen`.
     * @param externalTipCents Tip already chosen by the POS, in cents. Null for terminal-led flows.
     * @param externalRating Rating already chosen by the POS (1-5). Null when it was not provided.
     * @param propinaYaElegidaCents 🪑 D9: la propina que el mesero escribió en «Mesas», en centavos. > 0 ⇒ se cobra sin
     *   pantalla de propina (la calificación sigue igual). Sólo la manda la costura de Mesas; null o ≤ 0 = como siempre.
     */
    fun initPayment(
        amount: String,
        orderId: String? = null,
        orderNumber: String? = null,
        skipReview: Boolean = false,
        externalTipCents: Long? = null,
        externalRating: Int? = null,
        propinaYaElegidaCents: Long? = null,
        soloEfectivo: Boolean = false,
        ventaLocalJson: String? = null,
        folio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio? = null,
    ) {
        // 🔴 D2: el resultado del SDK de un ViewModel recreado manda; este arranque no lo pisa ([registrandoResultadoTrasRecrear]).
        if (registrandoResultadoTrasRecrear) {
            Timber.w("📒 [AngelPay SDK] initPayment ignorado: el ViewModel recreado está registrando el resultado del SDK de su intento")
            return
        }
        pendingFolio = folio
        // D6: un $0 que manda el POS sigue rechazado (abajo); uno de la terminal va en sólo efectivo.
        ventaEnCero = ventaLocalJson == null && _paymentSource != CobroRemotoDelPos.FUENTE_SOCKET &&
            amount.toBigDecimalOrNull()?.signum() == 0
        this.soloEfectivo = soloEfectivo || ventaLocalJson != null || ventaEnCero
        val ventaAlEntrar = try {
            ventaLocalJson?.let { json ->
                checkNotNull(Gson().fromJson(json, VentaLocal::class.java)).also { venta ->
                    check(venta.llave.isNotBlank() && venta.venueId.isNotBlank() && venta.staffId.isNotBlank())
                    check(venta.totalCents >= 0 && venta.pedidoJson.isNotBlank() && venta.renglones.isNotEmpty())
                    check(venta.renglones.all { it.cantidad > 0 && it.externalId.isNotBlank() })
                }
            }
        } catch (e: Exception) {
            ventaLocal = null
            _state.value = AngelPayPaymentState.Error("No se pudo leer la venta guardada. Regresa a Cobrar y pide apoyo al gerente.", canRetry = false)
            return
        }
        ventaLocal = ventaAlEntrar
        viewModelScope.launch {
            Timber.i("🔶 [AngelPay] initPayment | amount=$amount, orderId=$orderId")

            // Fix 4 (Codex, D3d): un ViewModel RECREADO arranca el cobro de la MISMA solicitud (sobrevive en el SavedStateHandle; la
            // RAM no) sin callback ni red. Si la libreta tiene el intento de esa solicitud con evidencia positiva del servidor, se
            // restaura la contradicción con el veto ANTES de ofrecer cobrar o declarar. Una solicitud nueva no tiene fila: sigue igual.
            if (currentPaymentAttemptId == null && restaurarEvidenciaDurableDeLaSolicitud()) return@launch

            val amountDecimal = amount.toBigDecimalOrNull()
            if (amountDecimal == null || amountDecimal < BigDecimal.ZERO ||
                (amountDecimal.signum() == 0 && ventaAlEntrar == null && !ventaEnCero) ||
                (ventaAlEntrar != null && amountDecimal.compareTo(BigDecimal.valueOf(ventaAlEntrar.totalCents.toLong(), 2)) != 0)
            ) {
                _state.value = AngelPayPaymentState.Error("Monto inválido")
                // 📡 POS→TPV: pre-charge validation error — no money moved (no-op unless socket-sourced).
                emitSocketResultIfSocketSourced(status = "failed", errorMessage = "Monto inválido", outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
                return@launch
            }
            if (externalTipCents != null && externalTipCents < 0L) {
                _state.value = AngelPayPaymentState.Error("Propina inválida")
                emitSocketResultIfSocketSourced(status = "failed", errorMessage = "Propina inválida", outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
                return@launch
            }

            // 1. Validate shift
            val venueId = authRepository.getVenueId()
            if (venueId == null) {
                _state.value = AngelPayPaymentState.Error("Error: No hay sucursal activa")
                // 📡 POS→TPV: gate pre-cobro — no se movió dinero (no-op salvo socket-sourced).
                emitSocketResultIfSocketSourced(status = "failed", errorMessage = "No hay sucursal activa", outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
                return@launch
            }

            val staffId = authRepository.getStaffId()
            if (staffId == null) {
                _state.value = AngelPayPaymentState.Error("Error: No hay staff activo")
                // 📡 POS→TPV: gate pre-cobro — no se movió dinero (no-op salvo socket-sourced).
                emitSocketResultIfSocketSourced(status = "failed", errorMessage = "No hay staff activo", outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
                return@launch
            }

            // Respect the venue's `enableShifts` setting — when shifts are
            // disabled in dashboard, skip the open-shift requirement entirely.
            // Without this guard the operator hit "Debes abrir un turno" even
            // though turnos was OFF, and the only fix was opening a shift just
            // to bypass the gate. Reproduced 2026-05-20 on `Avoqado Full`
            // venue with enableShifts=false (visible in TerminalConfig logs).
            val shiftsEnabled = tpvSettingsRepository.getCurrentSettings().enableShifts
            turnoSinConfirmar = false
            val shift = if (shiftsEnabled) {
                // Un cobro REMOTO del POS llegó por el socket: el servidor está ahí y el REST falló de
                // paso (celda 15 de `cobro-remoto-pos-a-tpv.md`). Se conserva la guarda de siempre —
                // la caché sólo abriría «Efectivo sobre un remoto», defecto conocido y sin cerrar.
                val esCobroRemoto = _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET
                // hz:734e1db4:D2: con la franja «Sin conexión con Avoqado» puesta, preguntar sólo cuesta ~25 s y termina en la caja
                // guardada. Se va directo a ella, como la PAX (`resolveCurrentShiftForPayment`); la tarjeta pregunta al tocarla
                // ([confirmarCajaYCobrarConTarjeta]). Sin caja guardada se pregunta como siempre. No se le pone un tope a la consulta: a
                // medias deja la caja vieja cerrada y la nueva sin guardar (Codex, 25-nov). La caja abierta en ESTA terminal que el SERVIDOR
                // todavía no acepta (su id es el local) no pasa por aquí: `getCurrentShift` la contesta sin red y deja la tarjeta encendida.
                val cajaSinPreguntar = if (!esCobroRemoto && connectionStateManager.servidorMudo()) {
                    withContext(Dispatchers.IO) { shiftRepository.getCachedOpenShift(venueId) }?.takeIf { it.id != it.localShiftSessionId }
                } else {
                    null
                }
                val shiftResult = if (cajaSinPreguntar != null) null else withContext(Dispatchers.IO) {
                    shiftRepository.getCurrentShift(venueId)
                }
                if (ventaAlEntrar != null && ventaLocal !== ventaAlEntrar) return@launch
                // 💵 Sin servidor (N86, 23-sep-2026): el fallo de red se leía como «no hay turno» y
                // bloqueaba hasta el EFECTIVO con la caja abierta y guardada. Si el servidor no
                // contestó, vale el último turno abierto que ESTE aparato confirmó; el efectivo se
                // encola y el servidor atribuye el turno al llegar. Tarjeta y cripto siguen
                // esperando al servidor ([turnoSinConfirmar]).
                val sinServidor = cajaSinPreguntar != null || (shiftResult as? com.jaac.avoqado_tpv.core.domain.models.Result.Error)
                    ?.exception?.servidorNoContesto == true
                val resolved = cajaSinPreguntar ?: shiftResult?.getOrNull()
                    ?: if (sinServidor && !esCobroRemoto) {
                        withContext(Dispatchers.IO) { shiftRepository.getCachedOpenShift(venueId) }
                    } else {
                        null
                    }
                if (ventaAlEntrar != null && ventaLocal !== ventaAlEntrar) return@launch
                turnoSinConfirmar = sinServidor && resolved != null
                if (resolved == null) {
                    // Sin servidor y sin nada guardado no se inventa un turno, pero tampoco se culpa
                    // a la caja: se dice que es la conexión (y abrir la caja también la necesita).
                    val mensaje = if (sinServidor) {
                        "Sin conexión con el servidor.\n\nNo se pudo confirmar que la caja esté abierta. Intenta de nuevo cuando regrese la conexión."
                    } else {
                        "Debes abrir la caja antes de cobrar"
                    }
                    _state.value = AngelPayPaymentState.Error(
                        message = mensaje,
                        canRetry = false,
                        showOpenShiftButton = !sinServidor,
                    )
                    // 📡 POS→TPV: pre-charge gate (no open shift) — no money moved (no-op unless socket-sourced).
                    emitSocketResultIfSocketSourced(status = "failed", errorMessage = mensaje, outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
                    return@launch
                }
                resolved
            } else {
                null
            }

            if (ventaAlEntrar != null && ventaLocal !== ventaAlEntrar) return@launch

            // 2. Validate AngelPay credentials.
            //
            // Per spec §4.5b, the AngelPay PIN MUST NOT be persisted to SecureStorage —
            // it lives only in `TerminalConfigRepository.cachedAngelPayAuth` (in-memory,
            // populated from the backend's `/tpv/terminals/:serial/config` response). The
            // previous check against `secureStorage.getAngelPayCredentials()` always
            // returned null and dead-ended the flow with "No hay credenciales de
            // AngelPay configuradas" before `ensureAuthenticated()` ever ran.
            //
            // We do a soft check here for UX (instant error feedback) but the real
            // self-heal happens in `AngelPayAuthRepository.ensureAuthenticated()` — if
            // the cache is empty, it forces a fresh config fetch and retries the resolver.
            // So this guard only fires when EVEN the self-heal can't get creds (no
            // ACTIVE AngelPayUserAccount for the venue, or terminal not NEXGO).
            val backendAuth = terminalConfigRepository.getCachedAngelPayAuth()
            if (backendAuth == null) {
                Timber.w("🔶 [AngelPay] cachedAngelPayAuth is null — ensureAuthenticated will attempt a self-heal refresh")
                // Do NOT early-return — let ensureAuthenticated handle the missing-cache
                // path. It logs the resolver path clearly and surfaces a proper AuthError
                // state that the banner/screen renders.
            }

            // 3. Cache context
            pendingAmount = amountDecimal
            // 🪑 D9: la propina de la mesa gana; si no hay, la del POS remoto como siempre.
            propinaFija = propinaYaElegidaCents != null && propinaYaElegidaCents > 0L
            pendingTip = (if (propinaFija) propinaYaElegidaCents else externalTipCents)
                ?.let { BigDecimal.valueOf(it, 2) }
                ?: BigDecimal.ZERO
            pendingRating = externalRating?.takeIf { it in 1..5 }
            if (externalRating != null && pendingRating == null) {
                Timber.w("🔶 [AngelPay] Ignoring invalid external rating=$externalRating")
            }
            pendingOrderId = orderId
            pendingOrderNumber = orderNumber
            cachedShiftId = shift?.id
            cachedVenueId = venueId
            cachedStaffId = staffId

            // 🛡️ IDEMPOTENCY KEY (2026-04-08): Generate the UUID NOW for this payment attempt.
            // Reused by both cash and card flows below, and persisted across all retries.
            ensurePaymentAttemptId()

            // 4. Use PaymentFlowGate to determine first screen.
            // skipReview (serialized SIM sales) suppresses rating/tip but KEEPS
            // pre-payment verification — mirror of Blumon's skipReview semantics.
            // 🪑 D9: con la propina de la mesa, [ajustesDelFlujo] ya trae la pantalla de propina apagada.
            val settings = ajustesDelFlujo()
            // ⬅️ Recordarlo para el back: sin esto, [goBackOneStep] usaría la config cruda y
            // retrocedería a las pantallas que esta misma línea acaba de suprimir.
            isSkipReviewFlow = skipReview
            val effectiveSettings = if (skipReview) {
                settings.copy(showTipScreen = false)
            } else {
                settings
            }
            val nextStep = PaymentFlowGate.nextAfterAmount(effectiveSettings)
            Timber.d("🔶 [AngelPay] FlowGate.nextAfterAmount → $nextStep (skipReview=$skipReview, propinaFija=$propinaFija)")

            navigateToStep(nextStep, amount)
        }
    }

    // ── Tip ──────────────────────────────────────────────────────────

    fun updateTipSelection(percentage: Int) {
        val currentState = _state.value
        if (currentState is AngelPayPaymentState.CollectingTip) {
            val subtotal = currentState.amount.toBigDecimalOrNull() ?: return
            val tipAmount = subtotal.multiply(BigDecimal(percentage))
                .divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
            _state.value = currentState.copy(
                selectedTipPercentage = percentage,
                customTipAmount = null,
                tipAmount = tipAmount.toPlainString(),
            )
        }
    }

    fun updateCustomTip(customTip: String) {
        val currentState = _state.value
        if (currentState is AngelPayPaymentState.CollectingTip) {
            val tipDecimal = customTip.toBigDecimalOrNull() ?: BigDecimal.ZERO
            _state.value = currentState.copy(
                selectedTipPercentage = null,
                customTipAmount = customTip,
                tipAmount = tipDecimal.toPlainString(),
            )
        }
    }

    fun selectTipAndProceed(amount: String, rating: Int?, tipAmount: String) {
        val tipDecimal = tipAmount.toBigDecimalOrNull() ?: BigDecimal.ZERO
        pendingTip = tipDecimal
        pendingRating = rating

        val subtotal = amount.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val total = subtotal.add(tipDecimal)

        _state.value = AngelPayPaymentState.SelectingMerchant(
            subtotal = amount,
            tipAmount = tipDecimal.toPlainString(),
            totalAmount = total.toPlainString(),
            rating = rating,
            motivoSinTarjeta = motivoSinTarjeta(),
        )
        evaluateRoutingForCharge(total.toPlainString()) // 🧭 MERCHANT_ROUTING_RULES
        Timber.d("🔶 [AngelPay] Tip=$tipDecimal → SelectingMerchant (total=$total)")
    }

    fun skipTip(amount: String, rating: Int?) {
        pendingTip = BigDecimal.ZERO
        pendingRating = rating

        _state.value = AngelPayPaymentState.SelectingMerchant(
            subtotal = amount,
            tipAmount = "0",
            totalAmount = amount,
            rating = rating,
            motivoSinTarjeta = motivoSinTarjeta(),
        )
        evaluateRoutingForCharge(amount) // 🧭 MERCHANT_ROUTING_RULES
        Timber.d("🔶 [AngelPay] Tip skipped → SelectingMerchant")
    }

    // ── Merchant Selection ───────────────────────────────────────────

    /**
     * Task 32 (spec §6.7, §18.1): when the cashier picks a merchant from the
     * shared `MerchantSelectionContent` composable we must:
     *
     *   1. Update [_currentMerchant] for instant visual feedback in the picker.
     *   2. Branch on [AngelPayAuthRepository.state]:
     *      - `SelectingMerchant` → first ever pick after auth → call
     *        `completeMerchantSelection(merchantId, temporaryToken)` (finalizes
     *        the SDK-level `MerchantSelectionRequired` flow + runs D5 config
     *        validation).
     *      - `Authenticated` or `ConfigMismatchBanner` (still cashier-operable)
     *        → mid-shift switch → call
     *        `AngelPayMerchantRepository.switchActiveMerchant(merchantId)`
     *        (D2 mutex-guarded + rejects during charge + 8s watchdog).
     *      - Any other state → cannot switch → emit [Error].
     *   3. On failure: revert [_currentMerchant] to the previous selection so
     *      the picker doesn't show stale confidence, and emit [Error].
     *
     * Non-AngelPay merchants (e.g., misconfigured `externalMerchantId`) trip
     * [MerchantAccount.requireAngelpayMerchantId]; we surface that as a typed
     * error rather than crashing the picker.
     */
    /**
     * Task 34 — bridge from [AngelPayMerchantSwitcherSheet] (which yields a raw
     * AngelPay merchant `Int` id) to the existing [selectMerchant] flow (which
     * takes the Avoqado [MerchantAccount] domain). Resolves the corresponding
     * AngelPay merchant from [_merchants]; no-op if none matches.
     */
    fun selectMerchantByAngelPayId(angelpayMerchantId: Int) {
        val merchantAccount = _merchants.value.firstOrNull { account ->
            account.processorType == ProcessorType.ANGELPAY &&
                account.externalMerchantId?.toIntOrNull() == angelpayMerchantId
        }
        if (merchantAccount == null) {
            Timber.w(
                "🔶 [AngelPay] selectMerchantByAngelPayId($angelpayMerchantId): no matching MerchantAccount in _merchants (size=${_merchants.value.size})"
            )
            return
        }
        selectMerchant(merchantAccount)
    }

    /**
     * Task 34 — manual D6 refresh trigger surfaced from the switcher sheet's
     * empty-state retry button. Delegates to
     * [AngelPayMerchantRepository.refreshBeforeSelector] inside a viewModelScope
     * coroutine so the Compose layer never has to manage scopes for this.
     */
    fun refreshMerchants() {
        viewModelScope.launch {
            angelPayMerchantRepository.refreshBeforeSelector()
        }
    }

    /**
     * T26: «Reintentar» del banner de AngelPay. Recuperación MANUAL: no espera el enfriamiento
     * de los reintentos de fondo, pero conserva sus candados (sin cobro en curso, sin tocar
     * una sesión viva, una corrida a la vez).
     */
    fun retryAngelPayAuth() {
        // «Pantalla quieta»: método de pago (o un error/idle) sin selección de comercio en vuelo.
        // El banner con «Reintentar» sólo se muestra en «Método de pago», y ese estado NO es un
        // cobro; el candado de dueño y `isCharging` se siguen exigiendo en la recuperación.
        val estado = _state.value
        val pantallaQuieta = !_selectionInProgress.value && (
            estado is AngelPayPaymentState.SelectingMerchant ||
                estado is AngelPayPaymentState.Idle ||
                estado is AngelPayPaymentState.Error ||
                estado is AngelPayPaymentState.Cancelled
            )
        // Un segundo toque no hace nada: apagaría la espera del primero, que sigue corriendo.
        if (!_reintentandoAngelPay.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val resultado = angelPayAuthRecovery.recoverIfStuck(
                    com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.DisparadorRecuperacion.MANUAL,
                    pantallaDeCobroQuieta = pantallaQuieta,
                    // En multicuenta, la cuenta del comercio elegido en pantalla — nunca la primaria.
                    cuentaDelComercioElegido = _currentMerchant.value?.angelpayUserAccountId,
                )
                Timber.i("🔁 [AngelPay] Reintento manual de la auth → $resultado")
            } finally {
                _reintentandoAngelPay.value = false
            }
        }
    }

    /**
     * Núcleo compartido por [selectMerchant] y la auth previa del cobro (T26): deja la sesión
     * del SDK en el comercio [targetId] según el estado de la auth.
     */
    private suspend fun fijarComercioEnSesion(targetId: Int): Result<Unit> =
        when (val authState = angelPayAuthRepository.state.value) {
            is AngelPayAuthState.SelectingMerchant -> {
                Timber.i("🔶 [AngelPay] completeMerchantSelection(id=$targetId)")
                angelPayAuthRepository.completeMerchantSelection(targetId, authState.temporaryToken)
            }
            is AngelPayAuthState.Authenticated,
            is AngelPayAuthState.ConfigMismatchBanner -> {
                Timber.i("🔶 [AngelPay] switchActiveMerchant(id=$targetId)")
                angelPayMerchantRepository.switchActiveMerchant(targetId)
            }
            else -> {
                Timber.w("🔶 [AngelPay] Cannot switch in auth state $authState")
                Result.failure(
                    IllegalStateException("No se puede cambiar de merchant en estado $authState"),
                )
            }
        }

    /**
     * 🧭 D3 (founder, 13-nov: «para que siempre cuadre y sea la mejor experiencia»): si la cuenta elegida no puede cobrar esta
     * venta (la regla la excluye, o no hay ninguna elegida), la Nexgo pasa sola a la permitida por [selectMerchant] —el mismo
     * camino del toque, que fija la sesión del SDK también en app-a-app (Codex r2 #2)— con el criterio de la PAX
     * ([selectorDeCuentas]). Sólo actúa en «Método de pago» con tarjeta disponible, con la sesión quieta (nada en vuelo:
     * [bloqueoDeMetodosDePago]) y en un estado de la auth que puede fijar el comercio; hace UN intento por consulta de reglas.
     * Si falla, [cambiarDeCuenta] deja el aviso y la lista con la permitida a la vista; la cajera la toca.
     */
    private fun revisarCuentaPermitida() {
        val estado = _state.value as? AngelPayPaymentState.SelectingMerchant ?: return
        val selector = selectorActual()
        if (selector.elegidaPermitida) {
            _avisoDeCuenta.value = null
            return
        }
        val destino = selector.cuentaAPasar ?: return
        if (estado.motivoSinTarjeta != null) return   // sólo efectivo: no hay tarjeta que cobrar en ninguna cuenta
        val auth = angelPayAuthRepository.state.value
        if (auth !is AngelPayAuthState.SelectingMerchant && auth !is AngelPayAuthState.Authenticated &&
            auth !is AngelPayAuthState.ConfigMismatchBanner
        ) return
        val bloqueo = bloqueoDeMetodosDePago(
            selectionInProgress = _selectionInProgress.value,
            inFlightSwitch = angelPayMerchantRepository.inFlightSwitch.value,
            authState = auth,
        )
        if (bloqueo.tarjeta) return   // la sesión se está moviendo: se revisa otra vez cuando se asiente
        val generacion = generacionDelRuteo
        if (cambioAutomaticoDeLaGeneracion == generacion) return   // ya se intentó en esta consulta
        cambioAutomaticoDeLaGeneracion = generacion
        Timber.i(
            "🧭 [AngelPay] La regla excluye la cuenta elegida (%s): paso sola a %s",
            _currentMerchant.value?.displayName ?: "ninguna", destino.displayName,
        )
        cambiarDeCuenta(destino, automatico = generacion)
    }

    /** 🧭 D3: el selector de esta venta con la regla, las cuentas, la elegida y si la sesión pide elegir comercio. */
    private fun selectorActual(): SelectorDeCuentas = selectorDeCuentas(
        todas = _merchants.value,
        reglas = _merchantRouting.value,
        elegida = _currentMerchant.value,
        sesionPideElegir = angelPayAuthRepository.state.value is AngelPayAuthState.SelectingMerchant,
    )

    /** 🧭 D3: lo que lee la cajera cuando la cuenta elegida no puede cobrar esta venta. */
    private fun avisoCuentaExcluida(destino: MerchantAccount?, fallo: Boolean): String {
        val cuenta = destino?.displayName?.let { "«$it»" } ?: "una cuenta permitida"
        return if (fallo) {
            "Esta venta se cobra en $cuenta y no se pudo cambiar sola. Tócala en la lista para cobrar con tarjeta."
        } else {
            "Esta venta se cobra en $cuenta. Espera a que cambie o tócala en la lista para cobrar con tarjeta."
        }
    }

    /**
     * 🧭 D3: un cambio automático que falló. La cuenta vuelve a la anterior sólo si nadie la movió después (la cajera pudo
     * tocar otra mientras tanto), y el aviso sólo se pinta si la consulta que lo pidió sigue siendo la del cobro en curso:
     * la falla de un cobro anterior no es de éste. No se reintenta solo en esta consulta ([cambioAutomaticoDeLaGeneracion]).
     */
    private fun cambioAutomaticoFallido(destino: MerchantAccount, anterior: MerchantAccount?, generacion: Long) {
        _currentMerchant.compareAndSet(destino, anterior)
        if (generacion == generacionDelRuteo) {
            _avisoDeCuenta.value = avisoCuentaExcluida(destino, fallo = true)
            Timber.w("🧭 [AngelPay] No se pudo pasar sola a %s: queda la lista para tocarla", destino.displayName)
        } else {
            Timber.i("🧭 [AngelPay] Falló tarde el cambio automático de un cobro anterior: no se pinta en este")
        }
    }

    fun selectMerchant(merchant: MerchantAccount) = cambiarDeCuenta(merchant, automatico = null)

    /**
     * [automatico] = la consulta de reglas que pidió el cambio ([revisarCuentaPermitida]); null = el toque de la cajera. Un
     * cambio automático que falla NO es un error de la cajera: no pinta Error ni avisa al POS; la pantalla sigue en «Método
     * de pago», la cuenta vuelve a la anterior y, si la consulta sigue vigente, queda el aviso con la permitida en la lista.
     * Uno de un cobro anterior que termina tarde no pinta nada en el cobro nuevo.
     */
    private fun cambiarDeCuenta(merchant: MerchantAccount, automatico: Long?) {
        // Flip selectionInProgress SYNCHRONOUSLY (before the coroutine launches)
        // so the screen disables Tarjeta/Efectivo/Cripto on the same frame as
        // the merchant tap. Must be set OUTSIDE viewModelScope.launch — once
        // the coroutine starts, we're already on a different scheduling tick
        // and the operator can race a Tarjeta tap.
        _selectionInProgress.value = true
        viewModelScope.launch {
            val targetId = runCatching { merchant.requireAngelpayMerchantId() }.getOrElse { err ->
                Timber.e(err, "🔶 [AngelPay] Merchant ${merchant.displayName} has invalid AngelPay id")
                if (automatico != null) {
                    // 🧭 D3: el cambio automático no se puede: la cajera elige en la lista; nada de Error ni aviso al POS.
                    if (automatico == generacionDelRuteo) _avisoDeCuenta.value = avisoCuentaExcluida(merchant, fallo = true)
                    _selectionInProgress.value = false
                    return@launch
                }
                _state.value = AngelPayPaymentState.Error(
                    message = "Merchant inválido para AngelPay: ${err.message}",
                    canRetry = false,
                )
                // 📡 POS→TPV: pre-charge merchant error — no money moved (no-op unless socket-sourced).
                emitSocketResultIfSocketSourced(status = "failed", errorMessage = "Merchant inválido para AngelPay: ${err.message}", outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
                _selectionInProgress.value = false
                return@launch
            }

            val previousMerchant = _currentMerchant.value
            _currentMerchant.value = merchant
            Timber.d("🔶 [AngelPay] Merchant selected: ${merchant.displayName} (angelpayId=$targetId)")

            try {

            // Multi-AngelPay accounts per venue (2026-05-18): if this merchant is
            // owned by a DIFFERENT AngelPayUserAccount than the SDK is currently
            // authenticated as, swap SDK sessions FIRST so the SDK-level
            // merchant selection / payment routes to the right account. No-op
            // when the merchant's account matches the current one OR when the
            // merchant has no `angelpayUserAccountId` (legacy / un-backfilled
            // rows preserve the original single-account behavior).
            val targetAccountId = merchant.angelpayUserAccountId
            // Incidente Amaena (2026-07-29): un accountId no trackeado (null) NO es prueba
            // de estar en el login correcto — tras un restart del proceso o una re-auth no
            // trackeada la sesión del SDK puede pertenecer a la PRIMARIA del venue mientras
            // la UI muestra este merchant. Deriva la cuenta real de la sesión viva; si el
            // target sigue difiriendo (o no hay nada derivable), switchAccount establece el
            // login del target directamente en vez de saltarse el switch en silencio.
            val currentAccountId = angelPayAuthRepository.getCurrentAngelPayAccountId()
                ?: angelPayAuthRepository.deriveSessionAccountId()
            if (targetAccountId != null && targetAccountId != currentAccountId) {
                Timber.tag("AngelPayAuth").i(
                    "selectMerchant: switching AngelPay session $currentAccountId → $targetAccountId for merchant ${merchant.displayName}",
                )
                val switchResult = angelPayAuthRepository.switchAccount(targetAccountId)
                if (switchResult.isFailure) {
                    Timber.e(
                        switchResult.exceptionOrNull(),
                        "🔶 [AngelPay] switchAccount FAILED; reverting merchant pick",
                    )
                    if (automatico != null) {
                        // Codex r3 #2: switchAccount cerró la sesión antes de fallar y la deja en AuthError, que apaga TODA
                        // la lista (también otra permitida que sí serviría). La cajera no tocó nada: se regresa a la cuenta
                        // de AngelPay en la que estaba, para que la lista vuelva a funcionar (la excluida no cobra: guarda
                        // de startCardPayment). Si tampoco se puede, queda como cualquier AuthError (banner y recuperación).
                        if (currentAccountId != null && currentAccountId != targetAccountId) {
                            val regreso = angelPayAuthRepository.switchAccount(currentAccountId)
                            Timber.w(
                                "🧭 [AngelPay] Cambio automático de cuenta AngelPay falló; regreso a la anterior → %s",
                                if (regreso.isSuccess) "ok" else "falló",
                            )
                        }
                        cambioAutomaticoFallido(merchant, previousMerchant, automatico)
                        merchantEligibilityRepository.recordChargeFailure(merchant.merchantAccountId ?: merchant.id)
                        return@launch
                    }
                    _currentMerchant.value = previousMerchant
                    val kindSwitch = (angelPayAuthRepository.state.value as? AngelPayAuthState.AuthError)?.kind
                    val delPanelSwitch = kindSwitch == AuthErrorKind.SIN_CREDENCIALES || kindSwitch == AuthErrorKind.CUENTA_NO_EN_CONFIG
                    _state.value = AngelPayPaymentState.Error(
                        message = "No se pudo cambiar a la cuenta AngelPay del merchant: ${switchResult.exceptionOrNull()?.message ?: "error desconocido"}" +
                            if (delPanelSwitch) ". Avisa a soporte y luego reintenta." else "",
                        canRetry = true,
                    )
                    // 📡 POS→TPV: TRANSIENT/retryable pre-money error (money did NOT move). Do NOT emit and
                    // do NOT clear _socketRequestId — a terminal-side retry can still succeed on THIS request;
                    // leaving the id set lets that success re-emit "success" to the still-open POS long-poll
                    // (~315s), avoiding a stale "failed" → human double-charge. Trade-off: on ABANDONMENT the
                    // long-poll times out → server watchdog marks the row UNKNOWN (false-busy) — accepted.
                    // 🔌 Circuit breaker: a technical account-switch failure counts against this merchant.
                    merchantEligibilityRepository.recordChargeFailure(merchant.merchantAccountId ?: merchant.id)
                    return@launch
                }
            }

            val result: Result<Unit> = fijarComercioEnSesion(targetId)

            result.onFailure { err ->
                Timber.e(err, "🔶 [AngelPay] Merchant selection failed; reverting to $previousMerchant")
                if (automatico != null) {
                    cambioAutomaticoFallido(merchant, previousMerchant, automatico)
                    merchantEligibilityRepository.recordChargeFailure(merchant.merchantAccountId ?: merchant.id)
                    return@onFailure
                }
                _currentMerchant.value = previousMerchant
                _state.value = AngelPayPaymentState.Error(
                    message = "No se pudo cambiar de merchant: ${err.message ?: "error desconocido"}",
                    canRetry = true,
                )
                // 📡 POS→TPV: TRANSIENT/retryable pre-money error (money did NOT move). Do NOT emit and do
                // NOT clear _socketRequestId — a terminal-side retry can still succeed on THIS request;
                // leaving the id set lets that success re-emit "success" to the still-open POS long-poll
                // (~315s), avoiding a stale "failed" → human double-charge. Trade-off: on ABANDONMENT the
                // long-poll times out → server watchdog marks the row UNKNOWN (false-busy) — accepted.
                // 🔌 Circuit breaker: technical merchant-selection failure.
                merchantEligibilityRepository.recordChargeFailure(merchant.merchantAccountId ?: merchant.id)
            }
            result.onSuccess {
                // 🧭 D3: la cuenta ya es la permitida; el aviso de esta consulta sobra (uno viejo ya se limpió al consultar).
                if (automatico == null || automatico == generacionDelRuteo) _avisoDeCuenta.value = null
                // 🔌 Circuit breaker: a healthy selection resets this merchant's failure counter.
                merchantEligibilityRepository.recordChargeSuccess(merchant.merchantAccountId ?: merchant.id)
            }
            } finally {
                // Clear the synchronous gate on EVERY exit path (success,
                // failure, account-switch-failure early return). Keeping it
                // stuck `true` would permanently disable the payment buttons.
                _selectionInProgress.value = false
            }
        }
    }

    // ── Card Payment (AngelPay SDK + App-to-App Fallback) ───────────

    /**
     * El turno sólo se conoce por la caché (el servidor no contestó en [initPayment], ni al tocar): tarjeta y
     * cripto no se lanzan, se dice que es la conexión y «Reintentar» regresa a «Forma de pago», con el efectivo.
     */
    private fun bloquearPorTurnoSinConfirmar() {
        val mensaje = "Sin conexión con el servidor.\n\nPuedes cobrar en efectivo. Tarjeta y cripto vuelven cuando regrese la conexión."
        Timber.w("🔶 [AngelPay] Turno sin confirmar (servidor sin contestar): sólo efectivo")
        _state.value = AngelPayPaymentState.Error(message = mensaje, canRetry = !CobroRemotoDelPos.esCobroDelPos(_paymentSource))
        emitSocketResultIfSocketSourced(status = "failed", errorMessage = mensaje, outcomeEvidence = "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched })
    }

    fun startCardPayment() {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        if (turnoSinConfirmar) return confirmarCajaYCobrarConTarjeta()
        // 🧭 D3 (founder, 13-nov): nunca se cobra en una cuenta que la regla excluye. Red de seguridad por si «Tarjeta» llega
        // antes que el cambio automático (carrera, sesión moviéndose): no se toca el SDK, ni el candado, ni el cobro; la
        // pantalla sigue en «Método de pago» con el aviso y la permitida en la lista. [revisarCuentaPermitida] la cambia en
        // cuanto la sesión se asiente.
        val selector = selectorActual()
        // Codex r3 #1: mientras un cambio de cuenta está en vuelo, la cuenta elegida es la del cambio (optimista); si el cambio
        // falla vuelve a la anterior, que puede ser la excluida. Con reglas que filtran, «Tarjeta» no arranca hasta que se asiente.
        val reglasFiltran = _merchantRouting.value?.let { !it.shouldShowAll } == true
        if (reglasFiltran && _selectionInProgress.value) {
            Timber.w("🧭 [AngelPay] «Tarjeta» con un cambio de cuenta en vuelo y reglas que filtran: no se arranca el SDK")
            return
        }
        if (!selector.elegidaPermitida) {
            Timber.w(
                "🧭 [AngelPay] «Tarjeta» con una cuenta que la regla excluye (%s): no se arranca el SDK",
                _currentMerchant.value?.displayName ?: "ninguna",
            )
            // Si el cambio automático de esta consulta ya falló, su aviso («no se pudo cambiar sola») se queda.
            if (_avisoDeCuenta.value == null) _avisoDeCuenta.value = avisoCuentaExcluida(selector.cuentaAPasar, fallo = false)
            revisarCuentaPermitida()
            return
        }
        val estadoAlTocar = _state.value
        viewModelScope.launch {
            // Per spec §4.5b, AngelPay PIN MUST NOT be persisted to SecureStorage —
            // it lives only in `TerminalConfigRepository.cachedAngelPayAuth` (in-memory,
            // populated from backend's `/tpv/terminals/:serial/config`). The previous
            // check against `secureStorage.getAngelPayCredentials()` always returned
            // null and dead-ended the flow with "No hay credenciales de AngelPay"
            // AFTER the user had already passed rating/verification — the most
            // frustrating possible failure point. By the time startCardPayment runs:
            //   - HomeViewModel startup auth has already triggered ensureAuthenticated()
            //   - SDK is authenticated (verified by the green "AngelPay: Avoqado" banner)
            //   - SDK has session, knows the active merchant, ready to charge.
            // We do a soft check against the correct in-memory source; if even THAT
            // is null, the auth banner above has already surfaced AuthError state and
            // the cashier knows what's up — but we don't block the charge attempt
            // because the SDK itself manages auth.
            val backendAuth = terminalConfigRepository.getCachedAngelPayAuth()
            if (backendAuth == null) {
                Timber.w("🔶 [AngelPay] startCardPayment — cachedAngelPayAuth null, but SDK manages session independently; proceeding")
            }

            // 🛡️ Tag in-flight payment so any error during the AngelPay flow carries
            // processor / amount / merchant / order / attempt context in Crashlytics.
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentContext(
                processor = "ANGELPAY",
                method = "CARD",
                merchantId = _currentMerchant.value?.merchantAccountId,
                amount = pendingAmount.add(pendingTip).toPlainString(),
                orderId = pendingOrderId,
                attemptId = currentPaymentAttemptId,
            )

            // ── T26 — el cobro es el DUEÑO ÚNICO de la sesión del SDK desde aquí hasta lanzar
            // el SDK o fallar (incidente de Amaena, $4,344.50). Entre la auth de abajo (que puede
            // hacer logout) y `setCharging(true)` hay una ventana en la que `isCharging` es false:
            // si la recuperación de fondo, el panel o el arranque tienen la sesión, se ESPERA
            // —mostrando «Conectando con AngelPay…»— en vez de encimarse.
            val candadoDeSesion = angelPayAuthRepository.candadoDeSesion
            if (!candadoDeSesion.tryLock()) {
                _state.value = AngelPayPaymentState.ConectandoAngelPay
                candadoDeSesion.lock()
            }
            try {
                // 🛑 C.5: el POS canceló este cobro mientras se tomaba el candado. Nada que lanzar.
                if (cobroCanceladoPorElPos) {
                    Timber.w("🛑 [AngelPay] El POS canceló este cobro: no se lanza el SDK")
                    paymentStateHolder.setCharging(false)
                    return@launch
                }
                // 🧭 D3 (Codex r3 #1): la cuenta pudo cambiar mientras se esperaba el candado. Se vuelve a revisar la regla
                // antes de tocar la sesión: nunca se cobra en una cuenta que la regla excluye.
                val selectorTrasElCandado = selectorActual()
                if (!selectorTrasElCandado.elegidaPermitida) {
                    Timber.w("🧭 [AngelPay] Tras el candado la cuenta elegida ya no puede cobrar esta venta: no se lanza el SDK")
                    if (estadoAlTocar is AngelPayPaymentState.SelectingMerchant &&
                        _state.value is AngelPayPaymentState.ConectandoAngelPay
                    ) {
                        _state.value = estadoAlTocar
                    }
                    if (_avisoDeCuenta.value == null) {
                        _avisoDeCuenta.value = avisoCuentaExcluida(selectorTrasElCandado.cuentaAPasar, fallo = false)
                    }
                    return@launch
                }
                if (_currentMerchant.value?.let { runCatching { it.requireAngelpayMerchantId() }.isSuccess } != true) {
                    fallarIdentidadAntesDeLanzar()
                    return@launch
                }
                // ── T26 — auth ANTES de la espera del comercio (sólo en la ruta del SDK) ──
                // Tras arrancar sin red la sesión no existe y nada movía el comercio activo: la
                // espera de abajo vencía a los 8 s ANTES de llegar a la única línea que
                // autenticaba. Ahora se autentica primero con la cuenta del comercio ELEGIDO.
                if (isSdkFlowEnabled() && !asegurarSesionAntesDeEsperar()) {
                    paymentStateHolder.setCharging(false)
                    return@launch
                }

                // ── Task 32 — D2 payment-time guard (spec §18.1) ─────────────
                // If the Avoqado-selected merchant differs from the SDK-side
                // active merchant (e.g. switch still in flight), wait for that switch to end
                // for the merchant repository to settle on the target. Without
                // this, an SDK call could route a charge to the previous merchant.
                if (!waitForMerchantToSettle()) {
                    paymentStateHolder.setCharging(false)
                    return@launch
                }

                // ── Task 32 — mark charging BEFORE SDK launch so any concurrent
                // `switchActiveMerchant` call rejects with SwitchBlockedDuringChargeError.
                val activeId = angelPayMerchantRepository.activeAngelPayMerchantId.value
                    ?: _currentMerchant.value?.let {
                        runCatching { it.requireAngelpayMerchantId() }.getOrNull()
                    } ?: -1
                paymentStateHolder.setCharging(true)
                _state.value = AngelPayPaymentState.Charging(
                    merchantId = activeId,
                    startedAt = System.currentTimeMillis(),
                )
                Timber.d("🔶 [AngelPay] Charging gate set | activeMerchant=$activeId")

                try {
                    // The `credentials` parameter on the start*Payment functions is
                    // vestigial — neither function actually reads from it (the SDK
                    // manages session internally + the app-to-app intent uses different
                    // wire fields). Synthesize a stub from the in-memory backend auth
                    // so the signature is satisfied without leaking real PIN to the
                    // signature contract. If/when those functions stop taking the param,
                    // delete this stub.
                    val stubCredentials = AngelPayCredentials(
                        email = backendAuth?.email.orEmpty(),
                        password = "", // never read — SDK has session, app-to-app uses commerceToken
                        affiliation = backendAuth?.accountId.orEmpty(),
                        commerceToken = "",
                    )
                    if (isSdkFlowEnabled()) {
                        startSdkCardPayment(stubCredentials)
                    } else {
                        startAppToAppCardPayment(stubCredentials)
                    }
                } catch (t: Throwable) {
                    paymentStateHolder.setCharging(false)
                    throw t
                }
            } finally {
                // Lanzado o fallido: desde aquí la sesión la protegen `isCharging` y el estado de
                // la pantalla (la recuperación y el panel los revisan dentro del mismo candado).
                candadoDeSesion.unlock()
            }
            // NOTE: paymentStateHolder.setCharging(false) is cleared in the
            // result handlers (onAngelPayResult / onAngelPaySdkResult / error
            // emission inside startSdkCardPayment) via clearChargingOnTerminal().
        }
    }

    /**
     * T26 (Testarudo, 2026-09-11) — deja la sesión del SDK lista ANTES de esperar al comercio.
     *
     *  - Sin sesión, con la auth en error/sin autenticar, o con la sesión en OTRA cuenta:
     *    autentica con la cuenta del comercio elegido ([AngelPayAuthRepository.ensureAuthenticatedAs];
     *    el genérico sólo para comercios legacy sin cuenta — regla de Amaena).
     *  - Si la sesión quedó eligiendo comercio, completa la selección con su token; si el
     *    comercio activo no es el elegido y no hay un cambio en vuelo, lo cambia.
     *
     * Devuelve false (y deja la pantalla en Error) si algo falla. Todo esto ocurre ANTES de
     * la libreta y del SDK: nada capaz de autorizar empezó. La auth de `startSdkCardPayment`
     * y los candados de alineación siguen igual después.
     */
    private suspend fun asegurarSesionAntesDeEsperar(): Boolean {
        val merchant = _currentMerchant.value
        val targetId = merchant?.let { runCatching { it.requireAngelpayMerchantId() }.getOrNull() }
        val cuentaObjetivo = merchant?.angelpayUserAccountId
        val estado = angelPayAuthRepository.state.value
        val sesionViva = runCatching { sdkGateway.isAuthenticated() }.getOrDefault(false)
        val cuentaDeSesion = angelPayAuthRepository.getCurrentAngelPayAccountId()
        val sesionLista = sesionViva &&
            (estado is AngelPayAuthState.Authenticated || estado is AngelPayAuthState.ConfigMismatchBanner) &&
            (cuentaObjetivo == null || cuentaDeSesion == cuentaObjetivo)

        if (!sesionLista) {
            Timber.i(
                "🔶 [AngelPay] Auth previa al cobro | estado=%s sesion=%s cuenta=%s→%s",
                estado::class.simpleName, sesionViva, cuentaDeSesion, cuentaObjetivo,
            )
            _state.value = AngelPayPaymentState.ConectandoAngelPay
            val auth = if (cuentaObjetivo != null) {
                angelPayAuthRepository.ensureAuthenticatedAs(cuentaObjetivo)
            } else {
                angelPayAuthRepository.ensureAuthenticated()
            }
            if (auth.isFailure) {
                Timber.e(auth.exceptionOrNull(), "❌ [AngelPay] La auth previa al cobro falló")
                val kind = (angelPayAuthRepository.state.value as? AngelPayAuthState.AuthError)?.kind
                val base = when (kind) {
                    AuthErrorKind.SIN_RED -> "Sin conexión con AngelPay."
                    AuthErrorKind.SIN_CREDENCIALES -> "Faltan credenciales de AngelPay en el panel."
                    AuthErrorKind.CUENTA_NO_EN_CONFIG -> "La cuenta AngelPay del comercio no está en el panel."
                    else -> "No se pudo conectar con AngelPay."
                }
                // Un panel mal configurado no se arregla reintentando: quien cobra tiene que avisar (IQ, 20-oct-2026).
                val delPanel = kind == AuthErrorKind.SIN_CREDENCIALES || kind == AuthErrorKind.CUENTA_NO_EN_CONFIG
                fallaAntesDeAutorizar(
                    base,
                    mensajeParaPos = "La terminal no pudo conectar con AngelPay",
                    queHacer = if (delPanel) "Avisa a soporte y luego reintenta." else "Reintenta.",
                )
                return false
            }
        }

        if (targetId == null) return true
        val activo = angelPayMerchantRepository.activeAngelPayMerchantId.value
        if (activo == targetId) return true
        // Un cambio ya en vuelo lo resuelve la espera de siempre; lanzar otro lo cancelaría.
        if (angelPayMerchantRepository.inFlightSwitch.value != null) return true

        _state.value = AngelPayPaymentState.Switching(targetMerchantId = targetId, previousMerchantId = activo)
        val fijado = fijarComercioEnSesion(targetId)
        if (fijado.isFailure) {
            Timber.e(fijado.exceptionOrNull(), "❌ [AngelPay] No se pudo fijar el comercio $targetId antes de cobrar")
            fallaAntesDeAutorizar("No se pudo preparar el comercio en AngelPay.", mensajeParaPos = "La terminal no pudo preparar el comercio")
            return false
        }
        return true
    }

    /** «AngelPay SDK no está inicializado» → «…inicializado.»: [fallaAntesDeAutorizar] le añade « Reintenta.». */
    private fun conPunto(texto: String): String = texto.trim().let { if (it.endsWith(".") || it.endsWith("!") || it.endsWith("?")) it else "$it." }

    /**
     * T26: un fallo ANTES de abrir la libreta y el SDK (auth previa o espera del comercio).
     * La pantalla queda en Error con «Reintentar» sobre la MISMA solicitud.
     *
     * 🔴 Regla H.3 (diseño del 11-sep, auditoría de Codex): una solicitud remota tiene a lo más
     * UN desenlace final emitido, y desde que se emite la terminal ya no la ejecuta. Emitir aquí
     * `failed + PRE_AUTHORIZATION` con «Reintentar» todavía en pantalla haría que el servidor la
     * diera por NOT_CHARGED, la tablet soltara su llave… y un reintento en la N86 podría cobrar
     * ESA misma solicitud. Por eso el final se RETIENE, igual que el aviso EMV recuperable:
     *  - sale cuando el cajero cancela o sale del cobro ([emitCancelledIfAbandoned]) o cuando
     *    vence el reloj de abandono ([programarCierreDeCobroAbandonado]);
     *  - si el reintento autentica y cobra, sale `success` y no hubo final negativo.
     *
     * Sólo se retiene (y por tanto sólo se afirmará «no se cobró») cuando consta: esta
     * solicitud no lanzó nada ([authorizationWasLaunched]) y la libreta no tiene ningún cobro
     * sin resolver (un ViewModel recreado no recuerda; la libreta sí). Antes no se emitía
     * NUNCA nada aquí y la tablet terminaba en UNKNOWN con la terminal reservada.
     */
    private suspend fun fallaAntesDeAutorizar(base: String, mensajeParaPos: String, queHacer: String = "Reintenta.") {
        val esRemoto = _paymentSource == "SOCKET" && _socketRequestId != null && !_socketResultEmitted
        if (esRemoto) {
            val constaQueNoSeCobro = !authorizationWasLaunched && paymentAttemptLedger.cobroSinResolver() == null
            if (constaQueNoSeCobro) {
                finalPreAutorizacionRetenido = mensajeParaPos
                Timber.i("📡 [AngelPay Socket] Falla antes de autorizar — final RETENIDO mientras se pueda reintentar")
            } else {
                finalPreAutorizacionRetenido = null
                Timber.w("📡 [AngelPay Socket] Falla antes de autorizar SIN final retenido: no consta que no hubo cobro")
            }
        }
        _state.value = AngelPayPaymentState.Error(message = "$base $queHacer", canRetry = true)
        if (esRemoto && finalPreAutorizacionRetenido != null) programarCierreDeCobroAbandonado()
    }

    /**
     * Task 32 (spec §18.1) — wait until `AngelPayMerchantRepository.activeAngelPayMerchantId`
     * equals the cashier-selected merchant's AngelPay id. Returns false (and
     * emits an [AngelPayPaymentState.Error]) if the in-flight switch ends elsewhere or hits its cap.
     *
     * Short-circuits to `true` when:
     *   - There is no current AngelPay-targeted merchant (defensive — happens
     *     in tests / odd routes where SDK isn't expected to run).
     *   - The active merchant already matches the selected one.
     */
    private suspend fun waitForMerchantToSettle(): Boolean {
        val merchant = _currentMerchant.value ?: return true
        val targetId = runCatching { merchant.requireAngelpayMerchantId() }.getOrNull()
            ?: return true
        val currentActive = angelPayMerchantRepository.activeAngelPayMerchantId.value
        if (currentActive == targetId) return true

        Timber.i(
            "🔶 [AngelPay] Payment-time guard: waiting for merchant switch | target=$targetId, active=$currentActive"
        )
        _state.value = AngelPayPaymentState.Switching(
            targetMerchantId = targetId,
            previousMerchantId = currentActive,
        )

        // Ya no es un reloj fijo de 8 s: desde el SDK 1.0.20 un cambio sano puede tardar más (ver
        // ANGELPAY_SWITCH_TIMEOUT_MS). Termina al asentarse el comercio elegido o, si había un cambio
        // en vuelo, en cuanto ese cambio acaba — el repositorio deja anotado dónde quedó la sesión.
        val settled = withTimeoutOrNull(ANGELPAY_SWITCH_TIMEOUT_MS + 2_000L) {
            var huboCambioEnVuelo = false
            combine(
                angelPayMerchantRepository.activeAngelPayMerchantId,
                angelPayMerchantRepository.inFlightSwitch,
                ::Pair,
            ).first { (activo, enVuelo) ->
                if (enVuelo != null) huboCambioEnVuelo = true
                activo == targetId || (huboCambioEnVuelo && enVuelo == null)
            }
            angelPayMerchantRepository.activeAngelPayMerchantId.value == targetId
        }

        return if (settled == true) {
            Timber.i("🔶 [AngelPay] Merchant switch settled (target=$targetId)")
            true
        } else {
            Timber.e("❌ [AngelPay] Merchant switch did not settle | target=$targetId settled=$settled")
            // 📡 T26 / H.3: se sigue ofreciendo «Reintentar» sobre ESTA solicitud, así que el final
            // NO sale aquí: se retiene y sale (failed + PRE_AUTHORIZATION) sólo al cancelar/salir o
            // al vencer el reloj de abandono — antes no salía nunca y la tablet terminaba en UNKNOWN
            // con la terminal reservada, el caso de Testarudo. Ver fallaAntesDeAutorizar.
            fallaAntesDeAutorizar("Cambio de merchant no se completó.", mensajeParaPos = "La terminal no pudo preparar el comercio")
            false
        }
    }

    /** Task 32 — single source of truth for clearing the charging flag on any terminal state. */
    private fun clearChargingOnTerminal() {
        paymentStateHolder.setCharging(false)
    }

    // ── Task 3 (cobro resiliente en red lenta) — vigilante de autorización, riel AngelPay ──

    // 🔴 OBSERVADOR, NO TIMEOUT. En AngelPay la autorización no es una única llamada
    // suspend como en Blumon: el SDK/app AngelPay corre fuera de nuestro proceso y el
    // resultado vuelve async vía onAngelPayResult/onAngelPaySdkResult. Este job corre en
    // paralelo desde que se lanza el intent (onIntentLaunched) hasta que el resultado
    // llega, y SOLO publica avisos de UI sobre WaitingForResult. Jamás cancela la
    // autorización: si el procesador aprobó y "canceláramos" aquí, sólo estaríamos
    // mintiendo en pantalla sobre un cobro que sí se hizo — el dinero ya se movió fuera
    // de nuestro control.
    private var authWatchdogJob: Job? = null

    // 📊 Task 6 — real wall-clock start of the CURRENT authorization attempt, captured by
    // startAuthorizationWatchdog(). Read back in onAngelPayResult/onAngelPaySdkResult's
    // `finally` to compute durationMs for the local telemetry batch — deliberately NOT a
    // second System.currentTimeMillis() call there, and NOT the watchdog's own `elapsed`
    // accumulator (that's a virtual/test-driven clock via delay(), not real elapsed time).
    private var authWatchdogStartedAtMs: Long = 0L

    @VisibleForTesting
    internal fun startAuthorizationWatchdog(startedAt: Long = System.currentTimeMillis()) {
        authWatchdogStartedAtMs = startedAt
        authWatchdogJob?.cancel()
        authWatchdogJob = viewModelScope.launch {
            // 🔴 El tiempo transcurrido se acumula sumando los delays, NO leyendo
            // System.currentTimeMillis(). En un test, advanceTimeBy() mueve el reloj
            // VIRTUAL de las corrutinas pero no el del sistema: leer el reloj real
            // aqui hacia que el nivel nunca subiera de NONE, el bucle nunca saliera
            // y runTest esperara para siempre — el test no fallaba, se colgaba.
            var elapsed = 0L
            while (isActive) {
                delay(WATCHDOG_TICK_MS)
                elapsed += WATCHDOG_TICK_MS
                val level = authWatchdogLevel(elapsed)
                if (level != AuthWatchdogLevel.NONE) publishAuthWatchdogLevel(level)
            }
        }
    }

    private fun stopAuthorizationWatchdog() {
        authWatchdogJob?.cancel()
        authWatchdogJob = null
        publishAuthWatchdogLevel(AuthWatchdogLevel.NONE)
    }

    /**
     * Aplica el aviso del vigilante al estado `WaitingForResult` actual, si sigue vigente.
     * No-op sobre cualquier otro estado — en particular `RecordingPayment`, que es la
     * espera del REGISTRO (no de la autorización) y tiene su propio diseño pendiente; el
     * vigilante nunca debe escribir sobre ella.
     */
    private fun publishAuthWatchdogLevel(level: AuthWatchdogLevel) {
        val current = _state.value
        if (current is AngelPayPaymentState.WaitingForResult) {
            _state.value = current.copy(watchdogLevel = level)
        }
    }

    private suspend fun startSdkCardPayment(credentials: AngelPayCredentials) {
        val sdkEnv = if (BuildConfig.BLUMON_ENV == "PROD") "PROD" else "QA"
        val initResult = sdkGateway.ensureInitialized(appContext, sdkEnv)
        if (initResult.isFailure || !sdkGateway.isInitialized()) {
            val initError = initResult.exceptionOrNull()
            Timber.e(initError, "❌ [AngelPay SDK] Not initialized (env=$sdkEnv)")
            if (isAppToAppFallbackEnabled()) {
                Timber.w("↩️ [AngelPay] Falling back to app-to-app because SDK is not initialized")
                startAppToAppCardPayment(credentials)
                return
            }
            // 📡 T36 (§3.8, 18-sep): falla ANTES de la libreta y del SDK — nada capaz de autorizar empezó. Mismo camino
            // que la auth previa (T26 / H.3): «Reintentar» sobre ESTA solicitud, su final (`failed + PRE_AUTHORIZATION`)
            // RETENIDO mientras se pueda reintentar, y el reloj de abandono lo cierra si nadie retoma. Antes no salía
            // NUNCA nada y la tablet terminaba en UNKNOWN con la terminal reservada.
            fallaAntesDeAutorizar(
                base = conPunto(initError?.message ?: "AngelPay SDK no está inicializado"),
                mensajeParaPos = "La terminal no pudo iniciar AngelPay",
            )
            clearChargingOnTerminal()
            return
        }

        val staffName = secureStorage.getStaffName()
        val paymentAttemptId = ensurePaymentAttemptId()

        // Task 31 — delegate auth orchestration to AngelPayAuthRepository so the
        // D4 resolver (backend-preferred + BuildConfig fallback), retry/backoff,
        // state machine, and post-auth config validation all live in one place.
        //
        // Incidente Amaena (2026-07-29): con la sesión SDK muerta en este punto, el
        // `ensureAuthenticated()` genérico autenticaba la cuenta PRIMARIA del venue
        // DESPUÉS de que waitForMerchantToSettle ya había pasado — cobrando una
        // afiliación y registrando otra. Autentica explícitamente COMO la cuenta del
        // merchant seleccionado; el genérico queda solo para merchants legacy sin
        // angelpayUserAccountId.
        val selectedAccountId = _currentMerchant.value?.angelpayUserAccountId
        val authResult = if (selectedAccountId != null) {
            angelPayAuthRepository.ensureAuthenticatedAs(selectedAccountId)
        } else {
            angelPayAuthRepository.ensureAuthenticated()
        }
        if (authResult.isFailure) {
            val error = authResult.exceptionOrNull()
            Timber.e(error, "❌ [AngelPay SDK] Authentication failed")
            // 📡 T36: antes de la libreta y del SDK — mismo camino que la auth previa (retenido + reloj de abandono).
            fallaAntesDeAutorizar(
                base = conPunto(error?.message ?: "No se pudo autenticar AngelPay SDK"),
                mensajeParaPos = "La terminal no pudo conectar con AngelPay",
            )
            clearChargingOnTerminal()
            return
        }

        // Gate de alineación post-auth (incidente Amaena 2026-07-29): la auth de arriba
        // pudo re-establecer la sesión — NUNCA entregarle un cobro al SDK con su sesión
        // en un merchant distinto al seleccionado. Fail-closed: una sesión no verificable
        // no mueve dinero.
        // hz:2c70dfc6:D2: si esa auth rehízo el login y la cuenta pide elegir comercio, se vuelve a elegir el MISMO
        // (como al entrar al cobro) y el candado de abajo se revisa igual, sin aflojarse.
        val reeleccionIntentada = reelegirComercioTrasLoginNuevo()
        // Codex r3: si el POS ya canceló, ni siquiera se lee la sesión viva (es red y retendría el candado).
        val sesionCobrable = !(reeleccionIntentada && cobroCanceladoPorElPos) &&
            sessionAlignedWithSelectedMerchant() &&
            (!reeleccionIntentada || comercioReelegidoSigueCobrable())
        if (reeleccionIntentada && cobroCanceladoPorElPos) {
            // Codex r1 #4 / r2 #4: el POS canceló mientras se elegía o se leía la sesión viva: la pantalla ya dice
            // «Cancelado» y la bandeja ya escribió el desenlace; nada que pisar ni lanzar.
            Timber.w("🛑 [AngelPay] El POS canceló mientras se volvía a elegir el comercio: no se lanza el SDK")
            clearChargingOnTerminal()
            return
        }
        if (!sesionCobrable) {
            // 📡 T36: antes de la libreta y del SDK — mismo camino que la auth previa (retenido + reloj de abandono).
            fallaAntesDeAutorizar(
                base = "La sesión de AngelPay quedó en otro comercio. Vuelve a seleccionar el comercio.",
                mensajeParaPos = "La terminal no pudo preparar el comercio",
            )
            clearChargingOnTerminal()
            return
        }

        // 📒 [Libreta] Pre-SDK barrier — committed after session alignment, before validation/launch.
        if (!openLedgerAttemptAndMarkAuthorizing(paymentAttemptId)) {
            // Checkpoint 2 · N1: si el vínculo con el servidor ya resolvió la pantalla, no hay cerca que traducir.
            if (decisionQueResolvioLaPantalla != null) {
                decisionQueResolvioLaPantalla = null
                clearChargingOnTerminal()
                return
            }
            // 🛑 La cerca de la solicitud remota se traduce a lo que pasó, nunca a «no se pudo guardar».
            traducirBarreraRechazada()
            clearChargingOnTerminal()
            return
        }

        // Deja en el log CONTRA QUÉ TIPO de comercio se va a cobrar. Desde que mandamos
        // `tipCents = 0` ningún comercio rechaza la propina, así que ésta es la única forma
        // de saberlo — y era el dato que faltó para diagnosticar el incidente de Rest MX.
        sdkGateway.logTipoDeComercio(contexto = "antes de cobrar")

        val primaryRequest = sdkGateway.buildPaymentRequest(
            subtotal = pendingAmount,
            tip = pendingTip,
            waiter = staffName,
            reference = paymentAttemptId,
        )

        val validation = sdkGateway.validatePaymentIntent(
            context = appContext,
            request = primaryRequest,
        )

        if (validation.isSuccess) {
            lanzarSdkConCuentaAcreditada(
                primaryRequest, usedQaTipFallback = false, intentoNoLanzado = paymentAttemptId,
                revisarRegla = reeleccionIntentada,
            )
            return
        }

        val validationError = validation.exceptionOrNull()
        // Tip-unsupported fallback applies in ALL environments (incl. PROD): some
        // AngelPay merchants (e.g. SALON AMAENA) reject tips with C208 "Propina no
        // soportada". When that happens we re-issue the sale with the tip merged into
        // the subtotal (tip=0 to the processor). Our backend still records the real
        // subtotal/tip split. Self-gated: only fires when there's a tip AND the merchant
        // rejected it, so merchants that DO support tips are unaffected.
        val canUseTipFallback = pendingTip > BigDecimal.ZERO &&
                validationError != null &&
                sdkGateway.isTipUnsupportedError(validationError)

        if (canUseTipFallback) {
            Timber.w(
                "⚠️ [AngelPay SDK] Tip not supported by merchant, applying fallback (subtotal=total, tip=0) | error=${validationError?.message}"
            )
            val fallbackRequest = sdkGateway.buildQaTipFallbackRequest(
                subtotal = pendingAmount,
                tip = pendingTip,
                waiter = staffName,
                reference = paymentAttemptId,
            )

            val fallbackValidation = sdkGateway.validatePaymentIntent(
                context = appContext,
                request = fallbackRequest,
            )

            if (fallbackValidation.isSuccess) {
                lanzarSdkConCuentaAcreditada(
                    fallbackRequest, usedQaTipFallback = true, intentoNoLanzado = paymentAttemptId,
                    revisarRegla = reeleccionIntentada,
                )
                return
            }
        }

        Timber.e(validationError, "❌ [AngelPay SDK] createPaymentIntent validation failed")
        if (isAppToAppFallbackEnabled()) {
            Timber.w("↩️ [AngelPay] Falling back to app-to-app after SDK validation failure")
            startAppToAppCardPayment(credentials, intentoNoLanzado = paymentAttemptId)
            return
        }

        // 🔑 Codex r1 (P2 previo, 18-sep): la validación falló y NINGÚN otro camino va a lanzar con esta llave — el fallback de
        // propina no validó y el de app-a-app está apagado (los dos ya se descartaron arriba). ESTA invocación hizo la
        // transición PREPARANDO → AUTORIZANDO y NUNCA lanzó el SDK, así que puede cerrar la fila ACREDITADA
        // ([cerrarIntentoQueNoSeLanzo]). Antes la fila quedaba AUTORIZANDO: la terminal apartada y un «Reintentar» que las
        // guardas bloqueaban. En un cobro del POS el final se RETIENE mientras se pueda reintentar (H.3), como en las demás
        // fallas previas; si nadie retoma, el reloj de abandono lo cierra con `failed + PRE_AUTHORIZATION`.
        val base = conPunto(validationError?.message ?: "No se pudo iniciar el cobro con AngelPay SDK")
        if (cerrarIntentoQueNoSeLanzo(paymentAttemptId, causa = "validacion")) {
            fallaAntesDeAutorizar(base, mensajeParaPos = "La terminal no pudo preparar el cobro")
        } else {
            // Sin la fila cerrada no se afirma nada: la obligación sigue viva y no se ofrece un «Reintentar» que las guardas bloquearían.
            _state.value = AngelPayPaymentState.Error(message = base, canRetry = false)
        }
        clearChargingOnTerminal()
    }

    /**
     * Codex r1 (P2 previo): cierra ACREDITADA la fila AUTORIZANDO de un intento que ESTA invocación marcó
     * ([openLedgerAttemptAndMarkAuthorizing]) y que NUNCA lanzó el SDK. Sólo lo llama quien lo sabe, y después de descartar
     * cualquier fallback que vaya a continuar con la misma llave. Es el mismo CAS que el «no se cobró» del SDK 1.0.19
     * ([PaymentAttemptLedger.markSinAutorizacion]: sólo desde AUTORIZANDO, sin `host_approved` y sin evidencia del servidor),
     * con `no_lanzado:<causa>` en `last_error`. NO es un cierre genérico de filas AUTORIZANDO: fuera de esta invocación esa fila
     * puede ser un cobro en vuelo.
     *
     * Con la fila cerrada, la marca de la barrera deja de contar como «autorización lanzada» ([authorizationWasLaunched]):
     * «Reintentar» abre un intento NUEVO y, en un cobro del POS, el final se retiene como en cualquier falla previa.
     */
    private suspend fun cerrarIntentoQueNoSeLanzo(attemptId: String, causa: String): Boolean {
        val venueId = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId() ?: return false
        if (!paymentAttemptLedger.markSinAutorizacion(attemptId, venueId, "no_lanzado:$causa")) {
            Timber.w("📒 [AngelPay SDK] No se pudo cerrar el intento no lanzado %s — la obligación sigue viva", attemptId)
            return false
        }
        authorizationWasLaunched = false
        if (intentoSinLanzar == attemptId) intentoSinLanzar = null
        return true
    }

    /**
     * 🔒 D26 (Codex r2 #1): la última palabra antes de que la PANTALLA lance el SDK embebido. Publicar el lanzamiento y lanzarlo son pasos
     * distintos: con la app en segundo plano, el tope puede vencer y la sonda certificar el cese en medio. Sólo con el lector vigente y la
     * solicitud del POS abierta ([PaymentAttemptLedger.relanzaConElLector], que renueva el tope); si no, el intento —que nunca llegó al
     * SDK esta vez— se cierra como «no lanzado» y la pantalla lo dice. Sin intento de libreta (pruebas, QA) no cambia nada.
     */
    suspend fun confirmarLanzamientoDelSdk(): Boolean {
        val intento = currentPaymentAttemptId ?: return true
        sdkGateway.esperarElPapel() // antes de la última palabra: esperar también es tiempo en que la solicitud se pudo cerrar
        if (paymentAttemptLedger.relanzaConElLector(intento)) return true
        Timber.w("🔐 [AngelPay SDK] el lector del intento %s venció o su solicitud se cerró antes de lanzar: NO se lanza", intento)
        if (cerrarIntentoQueNoSeLanzo(intento, causa = "lector_vencido")) {
            fallaAntesDeAutorizar("El cobro se cerró sin cobrar.", mensajeParaPos = "La terminal cerró el cobro sin lanzarlo", queHacer = "Vuelve a cobrar desde el punto de venta.")
        } else {
            _state.value = AngelPayPaymentState.Error(message = "El cobro no se lanzó. Revisa el aviso de Inicio antes de volver a cobrar.", canRetry = false)
        }
        clearChargingOnTerminal()
        return false
    }

    /** La barrera de libreta suspende: comprobar otra vez la sesión justo antes de publicar el lanzamiento. */
    private suspend fun lanzarSdkConCuentaAcreditada(
        request: PaymentRequest,
        usedQaTipFallback: Boolean,
        intentoNoLanzado: String,
        /** hz:2c70dfc6:D2 (Codex r1 #1): tras volver a elegir el comercio, la regla de cuentas se revisa otra vez aquí. */
        revisarRegla: Boolean = false,
    ) {
        val alineada = try {
            sessionAlignedWithSelectedMerchant()
        } catch (cancelled: CancellationException) {
            // Esta invocación abrió la fila y aún no publicó nada capaz de cobrar.
            withContext(NonCancellable) { cerrarIntentoQueNoSeLanzo(intentoNoLanzado, causa = "identidad_cancelada") }
            throw cancelled
        }
        if (!alineada) {
            fallarIdentidadAntesDeLanzar(intentoNoLanzado = intentoNoLanzado)
            return
        }
        if (revisarRegla && !comercioReelegidoSigueCobrable()) {
            fallarIdentidadAntesDeLanzar(intentoNoLanzado = intentoNoLanzado)
            return
        }
        // 🔒 D6: la barrera ya pasó, pero esta entrada suspende: la última palabra antes de publicar el lanzamiento.
        if (!laIdentidadRemotaSigueIntacta()) {
            rechazarCobroSinIdentidadRemota(intentoNoLanzado)
            return
        }
        launchSdkRequest(request, usedQaTipFallback)
    }

    /** 🔒 D6: esta invocación abrió la fila y no va a lanzar nada con ella: se cierra acreditada y se dice que ya se cerró. */
    private suspend fun rechazarCobroSinIdentidadRemota(intentoNoLanzado: String) {
        withContext(NonCancellable) { cerrarIntentoQueNoSeLanzo(intentoNoLanzado, causa = "identidad_remota") }
        aplicarSolicitudCerrada()
        clearChargingOnTerminal()
    }

    private suspend fun fallarIdentidadAntesDeLanzar(
        base: String = "No se pudo confirmar la cuenta y el comercio de AngelPay.",
        intentoNoLanzado: String? = null,
    ) {
        val cerrado = intentoNoLanzado == null || withContext(NonCancellable) {
            cerrarIntentoQueNoSeLanzo(intentoNoLanzado, causa = "identidad")
        }
        if (cerrado) {
            fallaAntesDeAutorizar(base, "La terminal no pudo preparar la cuenta de AngelPay", "Vuelve a seleccionar la cuenta o avisa a soporte.")
        } else {
            _state.value = AngelPayPaymentState.Error(message = base, canRetry = false)
        }
        clearChargingOnTerminal()
    }

    // Internal for tests: the sandbox variant compiles with ANGELPAY_SDK_ENABLED=false,
    // so startCardPayment can never reach the SDK path in testSandboxDebugUnitTest —
    // D308-recovery tests prime the launched-request state through this seam instead.
    @VisibleForTesting
    internal fun launchSdkRequest(
        request: PaymentRequest,
        usedQaTipFallback: Boolean,
    ) {
        lastSdkLaunchRequest = request
        lastSdkLaunchUsedTipFallback = usedQaTipFallback
        val intento = ensurePaymentAttemptId()
        // 🔴 D2: ANTES de publicar el lanzamiento (la pantalla lanza al ver el estado): si Android destruye la pantalla con el
        // SDK al frente, el ViewModel nuevo sabe de qué intento es el resultado que regresa.
        intentoLanzadoAlSdk = intento
        prepareExternalLaunch(intento)
        _state.value = AngelPayPaymentState.LaunchingAngelPaySdk(
            request = request,
            amount = pendingAmount.toPlainString(),
            tip = pendingTip.toPlainString(),
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
            usedQaTipFallback = usedQaTipFallback,
        )
        val totalAmount = pendingAmount.add(pendingTip)
        // 💰 Se loguea el monto REALMENTE enviado al procesador, no sólo lo que creemos cobrar.
        // El bug de propinas (2026-08-09/10, $1,225.65 cobrados de menos en Rest MX) vivió meses
        // invisible porque este log decía "total=379.50" mientras el request llevaba 33000 centavos.
        // Con `enviadoAngelPay` cualquier divergencia se ve en logcat/Better Stack sin abrir el portal.
        val enviadoAngelPay = BigDecimal.valueOf(request.amountCents).movePointLeft(2)
        Timber.i(
            "🔶 [AngelPay SDK] Payment request ready | subtotal=$pendingAmount, tip=$pendingTip, " +
                "total=$totalAmount, enviadoAngelPay=$enviadoAngelPay, qaTipFallback=$usedQaTipFallback"
        )
        // 🔴 Invariante de dinero: el cobro NUNCA puede ser menor al total registrado en Avoqado.
        // Alarma ruidosa y grepeable — si esto aparece, el cliente está pagando de menos.
        if (enviadoAngelPay.compareTo(totalAmount) != 0) {
            Timber.e(
                "🚨 [AngelPay SDK] MONTO DIVERGENTE — se cobra $enviadoAngelPay pero el total registrado " +
                    "es $totalAmount (subtotal=$pendingAmount + propina=$pendingTip)"
            )
        }
    }

    // 📒 [Libreta] `suspend` since 2026-07-18: the write-ahead row must be COMMITTED before
    // the launch trigger (`_state.value = LaunchingAngelPay`, which the Screen reacts to by
    // firing the intent) — same write→launch relocation Task 4 applied to Blumon. Every call
    // site already runs inside a coroutine (startCardPayment's viewModelScope.launch, or the
    // suspend SDK path's fallbacks), so no call-site restructuring was needed.
    private suspend fun startAppToAppCardPayment(credentials: AngelPayCredentials, intentoNoLanzado: String? = null) {
        val merchant = _currentMerchant.value
        // La sesión SDK no acredita el login de OTRA app. El legacy sin FK conserva su política.
        val authFallida = angelPayAuthRepository.state.value is AngelPayAuthState.AuthError
        if (merchant == null || runCatching { merchant.requireAngelpayMerchantId() }.isFailure ||
            merchant.angelpayUserAccountId != null || authFallida
        ) {
            val mensaje = if (authFallida) "No se pudo autenticar AngelPay." else "Usa el SDK de AngelPay para confirmar la cuenta antes de cobrar."
            fallarIdentidadAntesDeLanzar(mensaje, intentoNoLanzado)
            return
        }
        val staffName = secureStorage.getStaffName()
        val paymentAttemptId = ensurePaymentAttemptId()

        // 📒 [Libreta] Pre-intent barrier. On the SDK→app-to-app in-session fallback the row
        // is already open+AUTORIZANDO — the helper's attemptId guard + the CAS make this a no-op.
        if (!openLedgerAttemptAndMarkAuthorizing(paymentAttemptId)) {
            // Checkpoint 2 · N1: si el vínculo con el servidor ya resolvió la pantalla, no hay cerca que traducir.
            if (decisionQueResolvioLaPantalla != null) {
                decisionQueResolvioLaPantalla = null
                clearChargingOnTerminal()
                return
            }
            // 🔒 D6: el respaldo llega con la fila de esta invocación ya abierta y sin lanzar.
            if (intentoNoLanzado != null && !laIdentidadRemotaSigueIntacta()) {
                rechazarCobroSinIdentidadRemota(intentoNoLanzado)
                return
            }
            // 🛑 La cerca de la solicitud remota se traduce a lo que pasó, nunca a «no se pudo guardar».
            traducirBarreraRechazada()
            clearChargingOnTerminal()
            return
        }

        // 🔒 D6: la barrera suspende: la última palabra antes de publicar el lanzamiento.
        if (!laIdentidadRemotaSigueIntacta()) {
            rechazarCobroSinIdentidadRemota(paymentAttemptId)
            return
        }
        if (_currentMerchant.value != merchant || angelPayAuthRepository.state.value is AngelPayAuthState.AuthError) {
            fallarIdentidadAntesDeLanzar(intentoNoLanzado = paymentAttemptId)
            return
        }

        val intent = intentBuilder.buildSaleIntent(
            amount = pendingAmount,
            tip = pendingTip,
            credentials = credentials,
            waiter = staffName,
            integratorReference = paymentAttemptId,
        )
        prepareExternalLaunch(paymentAttemptId)

        _state.value = AngelPayPaymentState.LaunchingAngelPay(
            intent = intent,
            amount = pendingAmount.toPlainString(),
            tip = pendingTip.toPlainString(),
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
        )
        val totalAmount = pendingAmount.add(pendingTip)
        Timber.i("🔶 [AngelPay] App-to-app intent built | subtotal=$pendingAmount, tip=$pendingTip, total=$totalAmount")
    }

    // ── Cash Payment ─────────────────────────────────────────────────

    /** C3: un único escritor Room, antes de cualquier red; después sólo se sincroniza esa misma fila. */
    private suspend fun procesarEfectivoDeVentaLocal(venta: VentaLocal, seleccion: AngelPayPaymentState.SelectingMerchant) {
        check(_paymentSource != "SOCKET" && _socketRequestId == null) { "Una venta local no es un cobro remoto" }
        check(authRepository.getVenueId() == venta.venueId && authRepository.getStaffId() == venta.staffId) {
            "La venta pertenece a otra sesión. Regresa a Cobrar y pide apoyo al gerente."
        }
        check(seleccion.subtotal.toBigDecimal().movePointRight(2).intValueExact() == venta.totalCents) {
            "El importe de la venta cambió. Regresa a Cobrar y pide apoyo al gerente."
        }
        val propina = seleccion.tipAmount.toBigDecimal().movePointRight(2).intValueExact()
        check(propina >= 0) { "La propina no puede ser negativa" }
        val guardada = ventaLocalRepository.guardar(
            venta, PendingPaymentEntity.PROCESSOR_ANGELPAY,
            blumonSerialNumber = "", deviceSerialNumber = TerminalConfig.serialNumber, reclamada = true, propinaCents = propina,
            relojMonotonoAlVender = android.os.SystemClock.elapsedRealtime(),
            arranqueAlVender = runCatching {
                android.provider.Settings.Global.getInt(appContext.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
                    .takeIf { it >= 0 }
            }.getOrNull(),
        )
        val repetida = guardada.exceptionOrNull() is VentaLocalYaGuardadaException
        if (!repetida) guardada.getOrThrow()
        var fila = pendingPaymentDao.findByReference(referenciaDeEfectivo(venta.llave), venta.venueId)
            ?: throw IllegalStateException("No se pudo recuperar la venta guardada")
        check(fila.idempotencyKey == venta.llave && fila.orderRequestJson == venta.pedidoJson &&
            fila.amount.toBigDecimal().movePointRight(2).intValueExact() == venta.totalCents &&
            fila.tip.toBigDecimal().movePointRight(2).intValueExact() == propina && fila.staffId == venta.staffId &&
            fila.paymentProcessor == PendingPaymentEntity.PROCESSOR_ANGELPAY) {
            "Esta llave ya tiene una venta con datos distintos. Pide al gerente que la revise."
        }
        if (!repetida) {
            val token = checkNotNull(guardada.getOrThrow().claimToken)
            // 📴 Con la franja de «sin servidor» no se sube aquí: la venta ya está guardada y la cola la manda (encargo 97042c: antes
            // esperaba ~25 s sin respuesta en cada venta). Sin intento no se suma intento; se despierta a la cola como siempre.
            val subida = if (connectionStateManager.servidorMudo()) null else subirVentaGuardadaUseCase.subir(fila.toQueuedPayment())
            subida?.recibo?.let { paymentQueueRepository.recordarRecibo(venta.llave, it) } // hz:6e9bf65f:D17: con él nace el éxito
            when (val resultado = subida?.desenlace) {
                null -> {
                    paymentQueueRepository.release(fila.id, token, fila.retryCount, "Sin conexión con el servidor: se manda sola al volver")
                    runCatching { PaymentSyncScheduler.runNow(appContext) }
                }
                SyncOutcome.Synced -> paymentQueueRepository.markSynced(fila.id, token)
                is SyncOutcome.Permanent -> paymentQueueRepository.markPermanentlyFailed(fila.id, token, resultado.reason)
                SyncOutcome.Retryable -> {
                    paymentQueueRepository.release(fila.id, token, subida.intentosTrasFallo(fila.retryCount), "Pendiente de sincronizar con el servidor")
                    runCatching { PaymentSyncScheduler.runNow(appContext) }
                }
            }
            fila = pendingPaymentDao.findByReference(fila.referenceNumber, fila.venueId)
                ?: throw IllegalStateException("No se pudo recuperar la venta guardada")
        } else if (fila.syncStatus == PendingPaymentEntity.SYNC_STATUS_PENDING) {
            // Una fila existente conserva su identidad y el claim de su dueño; sólo el worker puede reclamarla de nuevo.
            runCatching { PaymentSyncScheduler.runNow(appContext) }
        }
        if (ventaLocal !== venta) return // Un reset no debe publicar el éxito sobre el siguiente cobro.
        val ticket = checkNotNull(Gson().fromJson<List<RenglonDeTicket>>(fila.ticketJson, object : TypeToken<List<RenglonDeTicket>>() {}.type))
        val ventaDelTicket = venta.copy(
            llave = checkNotNull(fila.idempotencyKey), venueId = fila.venueId, staffId = fila.staffId, shiftId = fila.shiftId,
            createdAtLocal = fila.createdAt, totalCents = fila.amount.toBigDecimal().movePointRight(2).intValueExact(),
            pedidoJson = checkNotNull(fila.orderRequestJson), renglones = ticket,
        )
        val aviso = when {
            fila.syncStatus == PendingPaymentEntity.SYNC_STATUS_FAILED || fila.requiereRevision ->
                "Venta guardada: necesita revisión. Pide apoyo al gerente."
            fila.syncStatus == PendingPaymentEntity.SYNC_STATUS_SUCCESS -> null
            else -> "Venta guardada sin conexión: se manda sola al volver el internet"
        }
        // Ya registrada: el éxito nace con su ticket (con la liga vacía si el SERVIDOR no lo mandó). Si no, lo completa el vigía del init.
        val recibo = if (aviso != null) null
        else (paymentQueueRepository.reciboDe(ventaDelTicket.llave) ?: PaymentReceipt("", "", "", fila.amount.toBigDecimal(), fila.tip.toBigDecimal()))
            .takeIf { it.veredictoDelServidor.esVentaNormal }
        val exito = AngelPayPaymentState.Success(
            authCode = "EFECTIVO", amount = fila.amount,
            tipAmount = fila.tip, receipt = recibo, isCash = true,
            referenceNumber = fila.referenceNumber, orderId = fila.orderId, orderNumber = fila.orderNumber,
            orderItems = renglonesParaImprimir(ventaDelTicket),
            pendingSyncMessage = aviso,
        )
        withContext(Dispatchers.Main.immediate) {
            if (ventaLocal === venta) {
                ventaLocal = ventaDelTicket
                _state.value = exito
            }
        }
    }

    fun startCashPayment() {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        val seleccionAlCobrar = _state.value as? AngelPayPaymentState.SelectingMerchant
        if (soloEfectivo && seleccionAlCobrar == null) return
        val ventaAlCobrar = ventaLocal
        val attemptId = ventaAlCobrar?.llave ?: ensurePaymentAttemptId()
        val referencia = referenciaDeEfectivo(attemptId)
        authorizationWasLaunched = ventaAlCobrar == null // La venta local nunca abre una autorización bancaria.
        confirmedNegativeOutcome = false
        confirmedNegativeEvidence = null
        // 🔴 Se toma SÍNCRONO, antes de lanzar: un candado DENTRO del `launch` no protegería de
        // un segundo toque que entre mientras el primero está suspendido. Ver [cobroEnEfectivoEnVuelo].
        if (!cobroEnEfectivoEnVuelo.compareAndSet(false, true)) {
            Timber.w("🔶 [AngelPay] Toque ignorado: ya hay un cobro en efectivo en vuelo")
            return
        }
        viewModelScope.launch {
            try {
                // 🛑 C.5: el efectivo de un cobro del POS se ancla ANTES de registrar. Si el cancel ya ganó,
                // aquí se para: registrar sería cobrar algo que el servidor dio por cancelado.
                if (!puedeArrancarEfectivoOCripto()) return@launch
                if (ventaAlCobrar != null) {
                    if (ventaLocal === ventaAlCobrar) _state.value = AngelPayPaymentState.ProcessingCash("Guardando venta en la terminal...")
                    withContext(NonCancellable + Dispatchers.IO) {
                        procesarEfectivoDeVentaLocal(ventaAlCobrar, checkNotNull(seleccionAlCobrar))
                    }
                    return@launch
                }
                _state.value = AngelPayPaymentState.ProcessingCash()

                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentContext(
                    processor = "ANGELPAY",
                    method = "CASH",
                    merchantId = _currentMerchant.value?.merchantAccountId,
                    amount = pendingAmount.add(pendingTip).toPlainString(),
                    orderId = pendingOrderId,
                    attemptId = currentPaymentAttemptId,
                )

                // 💰 Money moved (cash collected). Recover venue/staff from the most reliable source so
                // this sale is ALWAYS recorded or enqueued — never dropped (cached → auth → secureStorage).
                val venueId = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId()
                val staffId = cachedStaffId ?: authRepository.getStaffId() ?: secureStorage.getStaffId()
                if (venueId == null || staffId == null) {
                    _state.value = reportChargedButUnrecordable(
                        paymentLabel = "El pago en efectivo",
                        error = IllegalStateException("venue/staff no recuperable tras cobro en efectivo"),
                    )
                    return@launch
                }

                val paymentContext = PaymentContext.AngelPayPayment(
                    venueId = venueId,
                    staffId = staffId,
                    shiftId = cachedShiftId,
                    amount = pendingAmount,
                    tip = pendingTip,
                    rating = pendingRating,
                    merchantAccountId = null, // Cash = no processor
                    deviceSerialNumber = TerminalConfig.serialNumber,
                    idempotencyKey = attemptId, // Misma llave capturada antes de cualquier suspensión.
                    terminalPaymentRequestId = _socketRequestId, // 📡 POS→TPV arbitration link (null unless socket-sourced)
                    cardDetails = CardDetails.CASH,
                    authorizationCode = "EFECTIVO",
                    referenceNumber = referencia,
                    orderId = pendingOrderId,
                    orderNumber = pendingOrderNumber,
                    // 📸 Serialized inventory (SIM) proof-of-sale — empty for a normal payment
                    isPortabilidad = pendingIsPortabilidad,
                    serialNumbers = pendingSerialNumbers,
                )

                Timber.d("🔶 [AngelPay] Recording cash payment | amount=$pendingAmount, tip=$pendingTip")

                // La cola se guarda ANTES del primer POST en RecordPaymentUseCase.
                // NonCancellable protege de abandonar la pantalla; si Android mata el
                // proceso, el worker recupera la fila durable al vencer su claim.
                val folioDelIntento = pendingFolio  // 🧾 P4: congelado antes del POST
                val recordResult = withContext(NonCancellable + Dispatchers.IO) {
                    recordPaymentUseCase(
                        context = paymentContext,
                        cardDetails = CardDetails.CASH,
                        authorizationNumber = "EFECTIVO",
                        referenceNumber = referencia,
                        insistir = folioDelIntento != null,
                    )
                }

                val successState = AngelPayPaymentState.Success(
                    authCode = "EFECTIVO",
                    amount = pendingAmount.toPlainString(),
                    tipAmount = if (pendingTip > BigDecimal.ZERO) pendingTip.toPlainString() else null,
                    referenceNumber = referencia,
                    orderId = pendingOrderId,
                    orderNumber = pendingOrderNumber,
                    isCash = true,
                )

                recordResult.fold(
                    onSuccess = { receipt ->
                        Timber.i("🔶 [AngelPay] Cash payment recorded | receipt=${receipt.receiptUrl}")
                        // 🧾 P4: registrado ⇒ aceptar el folio y la comanda de apoyo, ANTES del recibo de siempre. No espera.
                        folioDelIntento?.let { despuesDeCobrarFolio?.alConfirmarse(it) }
                        _state.value = successState.copy(receipt = receipt)
                        // 📡 POS→TPV: report success to the caller (no-op unless socket-sourced).
                        emitSocketResultIfSocketSourced(
                            status = "success",
                            paymentId = receipt.paymentId,
                            transactionId = receipt.paymentId,
                            receiptUrl = receipt.receiptUrl,
                            receiptAccessKey = receipt.accessKey,
                        )
                    },
                    onFailure = { error ->
                        Timber.e(error, "🔶 [AngelPay] Cash payment failed to record to backend — enqueueing for sync")
                        // Cash rows are first-class queue citizens: QueuedPayment detects the
                        // CASH-*/EFECTIVO markers and replays with merchant=null + CardDetails.CASH.
                        _state.value = handleRecordFailure("El pago en efectivo", paymentContext, error)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ventaAlCobrar == null) throw e
                if (ventaLocal === ventaAlCobrar) {
                    _state.value = AngelPayPaymentState.Error(
                        "No se pudo guardar la venta: ${e.message}. Regresa a Cobrar y pide apoyo al gerente.", canRetry = false,
                    )
                }
            } finally {
                // Un solo punto de salida: cubre también el `return@launch` de
                // «venue/staff no recuperable».
                cobroEnEfectivoEnVuelo.set(false)
            }
        }
    }

    // ── AngelPay Launchers Result ────────────────────────────────────

    /**
     * Called by Screen after launching the AngelPay intent.
     */
    fun onIntentLaunched() {
        intentoSinLanzar = null   // D26: ya se lanzó; si la pantalla muere, el lector cuenta hasta el tope de la libreta
        authorizationWasLaunched = true
        confirmedNegativeOutcome = false
        confirmedNegativeEvidence = null
        _state.value = AngelPayPaymentState.WaitingForResult()
        startAuthorizationWatchdog()
        Timber.d("🔶 [AngelPay] Intent launched, waiting for result...")
    }

    /**
     * Called by Screen when AngelPay returns via onActivityResult.
     */
    fun onAngelPayResult(resultCode: Int, data: Intent?) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        viewModelScope.launch {
          // 🔴 El vigilante que arrancó en onIntentLaunched observa hasta que este
          // resultado (cualquiera que sea) queda resuelto. Cubre éxito, declinación,
          // cancelación y el registro subsecuente — NUNCA cancela la autorización, solo
          // deja de publicar avisos cuando ya no hay nada que observar.
          // 📊 Task 6 — set by whichever branch below resolves; null stays null on a
          // duplicate/stale result (consumeResultForCurrentAttempt returns false), which
          // deliberately records nothing for an attempt already accounted for.
          var authAttemptOutcomeCode: String? = null
          try {
            // 🔴 RECUPERACIÓN antes de consumir nada. Un ViewModel recreado (el sistema mató la
            // Activity, el cajero volvió atrás) nace SIN memoria del cobro en vuelo: sus campos
            // viven en RAM y no viajan en el SavedStateHandle. Sin esto, el resultado se
            // procesaba como si no hubiera intento — y la libreta se quedaba con la fila
            // AUTORIZANDO para siempre mientras la pantalla volvía a estar lista para cobrar.
            // La libreta SÍ sobrevive: se adopta de ahí el intento que este objeto no recuerda.
            // 🔴 Se adopta el intento de ESTA solicitud, no «el último sin resolver». Desde que una
            // obligación pendiente cerca su venta en vez de apagar el aparato pueden convivir
            // varias, y «el más reciente» le colgaría a esta solicitud el desenlace de otra cuenta.
            _socketRequestId?.let { solicitud ->
              if (currentPaymentAttemptId == null) adoptarIntentoDeLaSolicitud(solicitud)
            }
            if (!consumeResultForCurrentAttempt(source = "app_to_app")) return@launch
            Timber.i("🔶 [AngelPay] onAngelPayResult | resultCode=$resultCode")
            _state.value = AngelPayPaymentState.WaitingForResult(message = "Validando resultado del pago...")

            val parsedResult = resultParser.parse(resultCode, data)
            // A cancellation before the durable pre-launch barrier has no SDK authorization.
            // Once a ledger attempt exists, an empty activity callback stays unknown.
            // 🔴 «No me acuerdo» NO es prueba de que no se cobró. Las dos banderas de arriba
            // viven en RAM y NO van al SavedStateHandle: un ViewModel recreado (el sistema
            // mató la Activity, el cajero volvió atrás) nace con authorizationWasLaunched=false
            // y ledgerOpenedAttemptId=null aunque en la libreta haya una fila AUTORIZANDO.
            // Con eso, un callback vacío se degradaba a Cancelled y se publicaba
            // «PRE_AUTHORIZATION» — afirmando que no hubo cobro sobre uno que pudo ocurrir.
            // Sólo se consulta cuando la memoria dice que no hay nada: el camino normal no
            // paga el viaje a Room ni cambia de comportamiento.
            val cobroPendiente = if (!authorizationWasLaunched && ledgerOpenedAttemptId == null)
                paymentAttemptLedger.cobroSinResolver() else null
            val result = if (!authorizationWasLaunched && ledgerOpenedAttemptId == null && cobroPendiente == null &&
                data == null && resultCode != android.app.Activity.RESULT_OK &&
                parsedResult is AngelPayResult.Failure && parsedResult.code == "UNKNOWN") AngelPayResult.Cancelled else parsedResult

            if (result is AngelPayResult.Failure && AngelPayOutcomeClassifier.clasificar(
                    aprobado = false, status = null,
                    codigoSdk = result.code.takeUnless { it.length == 2 },
                    codigoGateway = result.code.takeIf { it.length == 2 },
                ) == DesenlaceDelCobro.INCIERTO) {
                authAttemptOutcomeCode = result.code
                // El id puede venir de la LIBRETA cuando este ViewModel es uno recreado: la
                // fila existe aunque el objeto no la recuerde. Sin esto, el cobro quedaba
                // AUTORIZANDO para siempre y nadie lo marcaba como «no sé qué pasó».
                // 🔴 SÓLO la fila de ESTE intento. `cobroPendiente` sale de una consulta de
                // APARATO (`cobroSinResolver`), así que usarlo aquí marcaba INDETERMINADA una fila
                // de otra venta — el mismo defecto de atribución que Codex encontró en el respaldo
                // de la adopción (2026-09-12). Para el cobro del POS el id ya llega por identidad;
                // una fila heredada sin dueño la recoge la cuarentena por antigüedad, que es lenta
                // pero no le cuelga a nadie el desenlace de otro.
                currentPaymentAttemptId?.let {
                    paymentAttemptLedger.markIndeterminate(it, "AngelPay ${result.code}")
                }
                verificarCobroIncierto(result.message, result.code, null, null, null)
                return@launch
            }

            confirmedNegativeOutcome = result !is AngelPayResult.Success
            // 🛑 P2-13: UNA sola tabla de rechazos confirmados ([AngelPayOutcomeClassifier]). La lista
            // paralela que vivía aquí ({G500,G504,E605,E606}) mandaba como PRE_AUTHORIZATION —«nada capaz
            // de autorizar empezó»— rechazos que el SDK ya había lanzado (D308, C208, E608…).
            confirmedNegativeEvidence = when (result) {
                is AngelPayResult.Cancelled -> "PRE_AUTHORIZATION"
                // Llegar aquí ya significa RECHAZADO_CONFIRMADO (lo incierto salió arriba) y que la app de
                // AngelPay corrió: la evidencia es la de la tabla única, no una lista de códigos local.
                is AngelPayResult.Failure -> AngelPayOutcomeClassifier.EVIDENCIA_RECHAZO_CONFIRMADO
                is AngelPayResult.Success -> null
            }
            // 📒 [Libreta] AngelPay's single return IS the host verdict (no separate
            // host-response moment exists for this processor). Marked here, before any
            // record/publish step — everything since the result arrived (consume guard,
            // state set, parse) is non-suspending, so an approval can never be lost to a
            // cancellation before this write. approved=false (decline AND user cancel:
            // money did not move) lands the row in DESCARTADA inside the ledger.
            // currentPaymentAttemptId is read directly (never ensurePaymentAttemptId():
            // minting an id here would be a state side effect for a stray null-attempt
            // result, and a minted id matches no row anyway).
            currentPaymentAttemptId?.let { attemptIdForLedger ->
                paymentAttemptLedger.markHostResponded(
                    attemptId = attemptIdForLedger,
                    approved = result is AngelPayResult.Success,
                    operationId = null,
                    referenceNumber = (result as? AngelPayResult.Success)?.referenceNumber,
                    authCode = (result as? AngelPayResult.Success)?.authorizationCode,
                )
            }

            when (result) {
                is AngelPayResult.Success -> {
                    // 📊 Task 6 — AngelPay's own catalog code when present (e.g. "S000"), never
                    // result.message (human-readable, can carry amount/reference).
                    authAttemptOutcomeCode = result.transactionCode ?: "SUCCESS"
                    recordCardPayment(result)
                }
                is AngelPayResult.Failure -> {
                    authAttemptOutcomeCode = result.code
                    logPaymentDecline(
                        source = "app_to_app",
                        sdkCode = result.code,
                        category = result.category,
                        sdkMessage = result.message,
                        displayMessage = result.message,
                    )
                    if ((vetoDeDineroDelIntento != null && vetoDeDineroDelIntento == currentPaymentAttemptId) || rechazoDesmentidoPorLaFila()) {
                        // Fix 4 (D3d): el servidor ya acreditó dinero de ESTE intento — un rechazo del SDK no puede ofrecer «Reintentar».
                        Timber.w("🛑 [AngelPay] rechazo del SDK con evidencia de dinero del servidor para %s: contradicción, sin reintento", currentPaymentAttemptId)
                        mostrarContradiccion()
                    } else {
                        _state.value = AngelPayPaymentState.Error(
                            message = result.message,
                            canRetry = true,
                        )
                        // 🛑 H.3: aviso EMV recuperable o rechazo del banco, da igual — mientras la pantalla
                        // ofrezca «Reintentar» esta misma solicitud, su desenlace NO sale.
                        retenerDesenlaceDeRechazo(result.message)
                    }
                }
                is AngelPayResult.Cancelled -> {
                    authAttemptOutcomeCode = "CANCELLED"
                    _state.value = AngelPayPaymentState.Cancelled
                    // 📡 POS→TPV: user cancelled at the terminal (no-op unless socket-sourced).
                    emitSocketResultIfSocketSourced(
                        status = "cancelled",
                        outcomeEvidence = confirmedNegativeEvidence,
                        errorMessage = "Pago cancelado en la terminal",
                    )
                }
            }
            // Task 32 — clear D2 charging gate on any terminal outcome.
            clearChargingOnTerminal()
          } finally {
            // Cubre éxito, declinación, cancelación y el registro subsecuente. Un
            // observador que no se apaga es una fuga que sigue escalando avisos sobre
            // una pantalla que ya cambió.
            stopAuthorizationWatchdog()
            // 📊 Task 6 — fire-and-forget local telemetry; null (duplicate/stale result,
            // or an early return before any branch set it) records nothing. Never blocks
            // or affects the charge — record() itself never throws.
            authAttemptOutcomeCode?.let { code ->
                runCatching {
                    authAttemptTelemetryStore.record(
                        code = code,
                        durationMs = System.currentTimeMillis() - authWatchdogStartedAtMs,
                        rail = "ANGELPAY"
                    )
                }
            }
          }
        }
    }

    /**
     * 🔴 Verifica lo que AngelPay REALMENTE cobró contra lo que Avoqado registró.
     *
     * Todo lo demás en esta app verifica lo que *mandamos*. Esto verifica lo que *pasó*, que
     * es lo único que no depende de suposiciones sobre el procesador: da igual el tipo de
     * comercio, cómo interprete `tipCents`, o si mañana cambian el SDK.
     *
     * Existe por el incidente de Rest MX (2026-08-09/10): 11 ventas cobradas de menos por
     * $1,225.65 que **nadie detectó durante días** porque el cobro se aprobaba y la app
     * mostraba éxito. El daño no fue el bug: fue el silencio. Esta comprobación convierte
     * ese silencio en una alarma inmediata en Crashlytics.
     *
     * `Timber.e` a propósito: ProGuard borra `d/v/i` en release (`-assumenosideeffects`),
     * así que un log informativo NO existiría en las terminales. El nivel error sobrevive
     * y llega a Crashlytics.
     *
     * No bloquea ni revierte nada: cuando esto corre el dinero YA se movió y mentir en
     * pantalla sobre un cobro hecho sería peor. Su trabajo es que te enteres el mismo día.
     */
    internal fun verificarMontoCobrado(result: PaymentResult) {
        if (!result.approved) return

        val alarma = describirDivergenciaDeCobro(
            cobradoCents = result.amount,
            venta = pendingAmount,
            propina = pendingTip,
        ) ?: return

        Timber.e(
            "$alarma | auth=${result.authCode}, ref=${result.reference}, " +
                "merchant=${_currentMerchant.value?.displayName}"
        )
    }


    /**
     * 🔒 B1 (21-oct, «ninguna duda de cobro sin salida»): el SDK EMBEBIDO de AngelPay regresó con un resultado TERMINAL para
     * este intento — no se relanza con la misma llave — así que terminó toda su interacción con el SDK
     * ([PaymentAttemptLedger.marcarSdkRegreso]). Sólo desde [onAngelPaySdkResult]: el resultado de la app EXTERNA
     * ([onAngelPayResult]) no se marca, porque en app-a-app la terminal nunca certifica el cese. Nunca en un `catch`/`finally`.
     */
    private suspend fun marcarFinDelSdk(attemptId: String?) {
        attemptId?.let { paymentAttemptLedger.marcarSdkRegreso(it) }
    }

    /**
     * 🔴 Adopción por la SOLICITUD del POS: la fila sin resolver que lleva ESTA `terminalPaymentRequestId`, nunca «el último
     * pendiente» (pueden convivir varios). Es el camino de [onAngelPayResult] desde el 2026-09-12, movido aquí sin cambiar su
     * orden para que [onAngelPaySdkResult] use el mismo (D2).
     */
    /** Devuelve null si no adoptó nada; si adoptó, si trajo el contexto de la fila. */
    private suspend fun adoptarIntentoDeLaSolicitud(solicitud: String): Boolean? =
        paymentAttemptLedger.adoptarCobroDeLaSolicitud(solicitud)?.attemptId?.let { pendiente ->
            Timber.w("📒 [AngelPay] ViewModel recreado: se adopta el intento pendiente %s", pendiente)
            fijarIntentoAdoptado(pendiente)
            restaurarIntentoAdoptado(pendiente, paymentAttemptLedger.leerIntento(pendiente))
        }

    /** La adopción, paso 1: el ViewModel recreado toma como suyo el intento de la libreta (antes de leer su fila). */
    private fun fijarIntentoAdoptado(pendiente: String) {
        currentPaymentAttemptId = pendiente
        authorizationWasLaunched = true
        ledgerOpenedAttemptId = pendiente
    }

    /**
     * La adopción, paso 2: el CONTEXTO de ese intento y, si la fila trae evidencia de dinero del servidor, su veto. Devuelve si
     * hubo fila (sin ella el importe, la propina y la orden siguen vacíos: quien llama no registra desde ahí, D2).
     */
    private fun restaurarIntentoAdoptado(pendiente: String, filaAdoptada: PaymentAttemptEntity?): Boolean {
        // 🔴 Codex r9 (P2-5): el CONTEXTO de ese intento (cuenta de cobro, venta, importe), no el del cobro que esta
        // pantalla preparaba. Sin la fila, ninguna cuenta: nunca la que el cajero eligió para otro cobro.
        intentoRestaurado = pendiente
        cuentaDelIntentoRestaurado = null
        filaAdoptada?.let(::restaurarContextoDesdeLaFila)
        // Fix 4 (Codex, D3d): la evidencia positiva del servidor vive en la FILA; el veto en RAM murió con el VM anterior.
        // Se carga ANTES de procesar el callback: un rechazo del SDK no ofrece «Reintentar» sobre dinero ya acreditado.
        if (filaAdoptada?.let(::tieneEvidenciaDurableSinPromover) == true) {
            Timber.w("📒 [AngelPay] la fila %s trae evidencia de dinero del servidor: veto restaurado", pendiente)
            vetoDeDineroDelIntento = pendiente
        }
        return filaAdoptada != null
    }

    /** D2: lo que logró la adopción de un ViewModel recreado ([adoptarIntentoDelSdkSiSeRecreo]). */
    private enum class AdopcionTrasRecrear {
        /** No se sabe de ningún intento (ni llave ni fila de la solicitud): el resultado sigue como antes de D2. */
        NADA,
        /** El intento y su contexto salieron de la libreta. */
        CON_CONTEXTO,
        /** Hubo un intento lanzado, pero su contexto no se pudo leer: NADA se registra desde la RAM vacía (Codex r1, P1). */
        SIN_CONTEXTO,
    }

    /** D2 (Codex r1, P1): una lectura de la libreta que falla de paso (SQLite ocupado) se reintenta antes de rendirse. */
    private suspend fun leerIntentoLanzado(attemptId: String): PaymentAttemptEntity? {
        repeat(LECTURAS_DEL_INTENTO_LANZADO) { vez ->
            paymentAttemptLedger.leerIntento(attemptId)?.let { return it }
            if (vez < LECTURAS_DEL_INTENTO_LANZADO - 1) delay(MS_ENTRE_LECTURAS_DEL_INTENTO)
        }
        return null
    }

    /**
     * 🔴 D2 (12-nov, tarjeta `hz:72be07e6:D2`): el resultado del SDK embebido llegó a un ViewModel que NO tiene intento — Android
     * destruyó la pantalla con el SDK al frente y éste nació de nuevo con la RAM vacía. Se adopta el intento DUEÑO del resultado,
     * por identidad y nunca «el último pendiente»:
     *  1. el que ESTA pantalla le entregó al SDK ([intentoLanzadoAlSdk]), si su fila existe y es de esta misma solicitud (la
     *     del POS, o ninguna en un cobro local). Si la libreta no contesta (tras reintentar), se adopta el intento SIN contexto;
     *  2. si su fila es de OTRA solicitud, en un cobro del POS, el de la solicitud ([adoptarIntentoDeLaSolicitud]), como el
     *     camino app-a-app;
     *  3. sin llave, en un cobro del POS, también el de la solicitud.
     * Sin nada que adoptar ni llave, el resultado sigue como antes (no se inventa un intento).
     */
    private suspend fun adoptarIntentoDelSdkSiSeRecreo(): AdopcionTrasRecrear {
        val solicitud = _socketRequestId
        val lanzado = intentoLanzadoAlSdk
        if (lanzado != null) {
            val fila = leerIntentoLanzado(lanzado)
            if (fila == null) {
                // La llave la guardó ESTA pantalla al lanzar: el intento es éste aunque la libreta no conteste. Se adopta para que
                // su veredicto aterrice en SU fila, pero sin contexto no se registra nada desde aquí.
                Timber.e("📒🚨 [AngelPay SDK] ViewModel recreado: la libreta no devolvió el intento lanzado %s — se adopta SIN contexto", lanzado)
                fijarIntentoAdoptado(lanzado)
                restaurarIntentoAdoptado(lanzado, null)
                return AdopcionTrasRecrear.SIN_CONTEXTO
            }
            if (fila.terminalPaymentRequestId == solicitud) {
                Timber.w("📒 [AngelPay SDK] ViewModel recreado: se adopta el intento que esta pantalla lanzó al SDK %s", lanzado)
                fijarIntentoAdoptado(lanzado)
                restaurarIntentoAdoptado(lanzado, fila)
                return AdopcionTrasRecrear.CON_CONTEXTO
            }
            Timber.e(
                "📒🚨 [AngelPay SDK] ViewModel recreado: el intento lanzado %s es de otra solicitud (%s, no %s) — no se adopta por llave",
                lanzado, fila.terminalPaymentRequestId, solicitud,
            )
        }
        return when (solicitud?.let { adoptarIntentoDeLaSolicitud(it) }) {
            true -> AdopcionTrasRecrear.CON_CONTEXTO
            false -> AdopcionTrasRecrear.SIN_CONTEXTO
            // Había un intento lanzado y el resultado no se pudo atar a él: tampoco se registra desde la RAM vacía.
            null -> if (lanzado != null) AdopcionTrasRecrear.SIN_CONTEXTO else AdopcionTrasRecrear.NADA
        }
    }

    /**
     * 🔴 D2 (Codex r1, P1): el ViewModel recreado sabe que hubo un intento lanzado, pero la libreta no le dio su contexto (importe,
     * propina, orden, cuenta). Registrar desde la RAM vacía mandaría $0, sin orden y con otra llave, y luego la recuperación lo
     * registraría otra vez: NO se registra nada aquí. El veredicto ya quedó en la fila del intento si la libreta escribe
     * (`markHostResponded` / `markIndeterminate`, arriba), y la recuperación registra desde ahí con su llave; si ni eso, el aviso
     * del banco (webhook) llega al servidor. La pantalla no ofrece volver a cobrar ni dice «no se cobró».
     */
    private fun mostrarResultadoSinContexto(result: PaymentResult) {
        // El SDK regresó un resultado: sí se lanzó. Sin esto la red de `onCleared` le diría al POS «no se autorizó nada».
        authorizationWasLaunched = true
        confirmedNegativeOutcome = false
        confirmedNegativeEvidence = null
        Timber.e(
            "🚨 [AngelPay SDK] resultado (aprobado=%s) de un ViewModel recreado SIN el contexto de su intento %s — no se registra desde la RAM",
            result.approved, currentPaymentAttemptId,
        )
        observability.logError(
            tag = "AngelPayResultadoSinContexto",
            message = "Resultado del SDK sin el contexto de su intento tras recrear la pantalla: no se registra desde la terminal",
            error = null,
            metadata = mapOf(
                "attemptId" to (currentPaymentAttemptId ?: "none"),
                "approved" to result.approved,
                "sdkCode" to (result.callResult?.code ?: "none"),
            ),
        )
        _state.value = AngelPayPaymentState.Error(
            message = if (result.approved) {
                "El pago con tarjeta se aprobó, pero la terminal no pudo leer los datos del cobro. NO lo vuelvas a cobrar: Avoqado lo registra solo."
            } else {
                "La terminal no pudo confirmar el resultado ni leer los datos del cobro. NO lo vuelvas a cobrar: Avoqado lo concilia."
            },
            canRetry = false,
        )
    }

    fun onAngelPaySdkResult(result: PaymentResult) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        viewModelScope.launch {
          // 🔴 Mismo vigilante, mismo invariante que onAngelPayResult: observa desde
          // onIntentLaunched hasta que este resultado (incluida la relanzada por
          // expiración de sesión) queda resuelto. Nunca cancela la autorización.
          // 📊 Task 6 — set ONLY on a terminal outcome (never on the session-expiry
          // relaunch below, which is deliberately not a resolved attempt).
          var authAttemptOutcomeCode: String? = null
          // 🔴 D2: un ViewModel recreado (sin intento, en Idle) recibe aquí el resultado de su intento ANTES del auto-arranque de
          // la pantalla. Desde ya —sin suspender— dice «Validando…» y aparta [initPayment] hasta que este resultado se resuelva:
          // adoptar el intento lee la libreta, y en esa espera el arranque pisaría el contexto que viene de la fila.
          val recreado = currentPaymentAttemptId == null && _state.value is AngelPayPaymentState.Idle
          if (recreado) {
              registrandoResultadoTrasRecrear = true
              _state.value = AngelPayPaymentState.WaitingForResult(message = "Validando resultado del pago...")
          }
          try {
            // 🔴 D2: RECUPERACIÓN antes de consumir nada, igual que [onAngelPayResult]: el intento, el importe, la propina, la orden
            // y la cuenta de cobro del resultado salen de la libreta, nunca de una RAM que nació vacía.
            if (currentPaymentAttemptId == null && adoptarIntentoDelSdkSiSeRecreo() == AdopcionTrasRecrear.SIN_CONTEXTO) {
                contextoDelIntentoDesconocido = true
            }
            val sinContexto = contextoDelIntentoDesconocido
            if (!consumeResultForCurrentAttempt(source = "sdk_contract")) return@launch
            // 🔒 B1: el intento DUEÑO de este resultado, fijado al recibirlo: el regreso del SDK se marca sobre ÉL.
            val intentoDelResultado = currentPaymentAttemptId
            Timber.i("🔶 [AngelPay SDK] Result received | approved=${result.approved}, status=${result.status}, montoCobrado=${result.amount}")
            if (!contextoDelIntentoDesconocido) verificarMontoCobrado(result)   // D2: sin contexto, compararía contra $0 inventado
            _state.value = AngelPayPaymentState.WaitingForResult(message = "Validando resultado del pago...")

            confirmedNegativeOutcome = false
            confirmedNegativeEvidence = null
            // 📒 [Libreta] AngelPay's single return IS the host verdict (no separate
            // host-response moment exists for this processor). One deliberate exception:
            // a session-expiry-shaped DECLINE (D308 / pre-charge register failure — money
            // did NOT move, per AngelPayErrorMapper) may be RELAUNCHED with the SAME
            // attemptId by tryRecoverFromSessionExpiry below; marking DESCARTADA now would
            // blind the row to that retry's outcome, so its mark is deferred until the
            // recovery decision. The shape checks are pure (no suspension), and an APPROVED
            // result is always marked HERE — before any cancellable work — so an approval
            // can never be lost. (Mirrors the `sessionExpiryShape` when-block below.)
            val ledgerExpiryShapedDecline = !result.approved && (
                AngelPayErrorMapper.isAuthError(result.callResult?.code) ||
                    AngelPayErrorMapper.isPreChargeRegisterFailure(result.message)
                )

            // 🔑 SDK 1.0.19 (18-sep) — ANTES de clasificar: ¿el SDK ACREDITÓ que la petición no salió al host?
            // ([AngelPayOutcomeClassifier.decidirSegunElSdk119]). Si la libreta lo escribe es «no se cobró», cierto e
            // inmediato: sin verificador, sin incertidumbre y, en un cobro del POS, `failed + PRE_AUTHORIZATION` al
            // instante. Si la libreta NO lo escribe (o el servidor ya tiene evidencia de dinero de este intento), sigue el
            // camino incierto de siempre. Cualquier otra cosa que diga la regla (otra referencia, tarjeta ya leída,
            // contradicción) fuerza INCIERTO: nunca un rechazo con «Reintentar».
            val reglaDelSdk = reglaDelSdk119(result)
            if (reglaDelSdk == DecisionDelSdk.SIN_AUTORIZACION) {
                when (cerrarSinAutorizacion(result)) {
                    CierreSinAutorizacion.CERRADO -> {
                        // 📊 Task 6 — resuelto, y distinguible en la telemetría de un U101 incierto de antes.
                        authAttemptOutcomeCode = "${result.callResult?.code ?: "SIN_CODIGO"}_SIN_AUTORIZACION"
                        marcarFinDelSdk(intentoDelResultado) // 🔒 B1: el SDK regresó y este intento no se relanza
                        clearChargingOnTerminal()
                        return@launch
                    }
                    CierreSinAutorizacion.DESMENTIDO -> {
                        // S5 acreditó dinero mientras se escribía la libreta: la pantalla ya quedó en el cobro o en la contradicción.
                        authAttemptOutcomeCode = "${result.callResult?.code ?: "SIN_CODIGO"}_CONTRADICCION"
                        marcarFinDelSdk(intentoDelResultado) // 🔒 B1: el SDK regresó y este intento no se relanza
                        clearChargingOnTerminal()
                        return@launch
                    }
                    CierreSinAutorizacion.NO_CERRADO -> Unit
                }
            }
            if (reglaDelSdk == DecisionDelSdk.CONTRADICCION) {
                reportarContradiccionDelSdk(result, "authorizationAttempted=false con datos que sólo escribe el host")
            }
            if (aprobadoSinIntentoDeAutorizar(result)) {
                // Manda el dinero (la rama APROBADO de abajo registra la venta), pero el binario se contradijo: se grita.
                reportarContradiccionDelSdk(result, "aprobado con authorizationAttempted=false")
            }

            // 🔍 Los TRES desenlaces (2026-09-08). Antes esto era un `if (approved)` con un
            // `else` que metía en el mismo saco un rechazo del emisor y un "no sé qué pasó".
            // Ver [AngelPayOutcomeClassifier]: la pregunta no es "¿falló?" sino "¿contestó
            // el procesador?".
            val desenlace = when {
                // 🔴 La forma de sesión expirada GANA sobre "no se sabe". No es una excepción
                // cómoda: en esas dos formas está DEMOSTRADO que el SDK abortó antes de llamar
                // al gateway (D308 y el fallo de registro previo al cobro, ambos verificados
                // contra el AAR en AngelPayErrorMapper), así que el dinero no se movió y
                // relanzar no puede duplicar nada. Sin esta precedencia, un fallo de registro
                // que además llegara con `status=TIMEOUT` bloquearía una venta buena y le
                // quitaría al cajero la re-autenticación automática que ya funciona.
                ledgerExpiryShapedDecline -> DesenlaceDelCobro.RECHAZADO_CONFIRMADO
                // SDK 1.0.19: la regla habló y no se pudo cerrar como «no se cobró» ⇒ no se sabe. Nunca «Reintentar».
                reglaDelSdk != DecisionDelSdk.REGLAS_DE_HOY -> DesenlaceDelCobro.INCIERTO
                else -> AngelPayOutcomeClassifier.clasificar(
                    aprobado = result.approved,
                    status = nombreDeStatus(result),
                    codigoSdk = result.callResult?.code,
                    codigoGateway = result.code,
                )
            }

            // 📒 Un desenlace INCIERTO no puede marcar DESCARTADA: esa fila afirma "no se
            // cobró" y además se poda a los 7 días, así que la evidencia del único caso en que
            // hace falta desaparecería. Va a INDETERMINADO, que el barrido NUNCA borra y que
            // los CAS de abajo ya aceptan como origen — así, si el veredicto llega tarde
            // (por la verificación o por un resultado rezagado), la fila se resuelve sola.
            if (desenlace == DesenlaceDelCobro.INCIERTO) {
                currentPaymentAttemptId?.let { attemptIdForLedger ->
                    paymentAttemptLedger.markIndeterminate(
                        attemptId = attemptIdForLedger,
                        reason = "AngelPay sin veredicto: status=${nombreDeStatus(result)} " +
                            "code=${result.callResult?.code ?: "sin-codigo"}",
                    )
                }
            } else if (!ledgerExpiryShapedDecline) {
                currentPaymentAttemptId?.let { attemptIdForLedger ->
                    paymentAttemptLedger.markHostResponded(
                        attemptId = attemptIdForLedger,
                        approved = result.approved,
                        operationId = null,
                        referenceNumber = result.reference,
                        authCode = result.authCode,
                    )
                }
            }

            if (desenlace == DesenlaceDelCobro.INCIERTO) {
                // 📊 Task 6 — el intento SÍ quedó resuelto para la telemetría (el cobro no
                // sigue en vuelo), aunque su desenlace sea justamente "no se sabe".
                authAttemptOutcomeCode = result.callResult?.code ?: "INDETERMINADO"
                // 🔒 B1: el SDK regresó SIN veredicto y no se relanza (la verificación pregunta al historial, no cobra).
                marcarFinDelSdk(intentoDelResultado)
                // 🔴 D2: sin el contexto del intento, la verificación registraría un «Cobrado» con la RAM vacía: lo hace la libreta.
                if (sinContexto) mostrarResultadoSinContexto(result) else manejarDesenlaceIncierto(result)
                clearChargingOnTerminal()
                return@launch
            }

            if (result.approved) {
                // 📊 Task 6 — AngelPay's own catalog code when present (e.g. "S000"), never
                // result.message (human-readable, can carry amount/reference).
                authAttemptOutcomeCode = result.callResult?.code ?: "SUCCESS"
                // 🔒 B1: aprobado — termina la interacción con el SDK; lo que sigue es registrar (dinero: lo decide el servidor).
                marcarFinDelSdk(intentoDelResultado)
                // 🔴 D2: sin el contexto del intento se registraría $0 con otra llave: el aprobado ya quedó en SU fila, la registra
                // la recuperación con su llave.
                if (sinContexto) mostrarResultadoSinContexto(result) else recordCardPayment(result)
            } else {
                val sessionExpiryShape = when {
                    AngelPayErrorMapper.isAuthError(result.callResult?.code) -> "D308"
                    // Pre-charge terminal-registration failure: same dead session, but the
                    // SDK hardcodes N400 there, so only the message identifies it. The SDK
                    // aborts before the gateway call → relaunching cannot double-charge.
                    AngelPayErrorMapper.isPreChargeRegisterFailure(result.message) -> "register"
                    else -> null
                }
                if (sessionExpiryShape != null &&
                    tryRecoverFromSessionExpiry(reason = sessionExpiryShape)
                ) {
                    // Re-authenticated and relaunched — NOT a terminal outcome,
                    // so the D2 charging gate stays set for the retried attempt.
                    // (📒 the ledger row stays AUTORIZANDO for the relaunched attempt.
                    // 📊 authAttemptOutcomeCode deliberately stays null here too — Task 6
                    // never records a relaunch as a resolved attempt.)
                    return@launch
                }
                // 📊 Task 6 — reached only on a TERMINAL decline (no relaunch above).
                authAttemptOutcomeCode = result.callResult?.code ?: "DECLINED"
                // 🔒 B1: rechazo TERMINAL — ya no hay relanzamiento con esta llave (ése sale arriba, SIN marcar: la sesión
                // expirada vuelve a lanzar el SDK con el MISMO intento).
                marcarFinDelSdk(intentoDelResultado)
                // 📒 [Libreta] Expiry-shaped decline that did NOT relaunch — now it IS the
                // terminal host verdict for this attempt (deferred from the mark above).
                if (ledgerExpiryShapedDecline) {
                    currentPaymentAttemptId?.let { attemptIdForLedger ->
                        paymentAttemptLedger.markHostResponded(
                            attemptId = attemptIdForLedger,
                            approved = false,
                            operationId = null,
                            referenceNumber = result.reference,
                            authCode = result.authCode,
                        )
                    }
                }
                confirmedNegativeOutcome = true
                // 🛑 P2-13: la evidencia sale de la ÚNICA tabla de rechazos confirmados; lo que la separa
                // de PRE_AUTHORIZATION es si el SDK llegó a lanzarse, no una segunda lista de códigos.
                confirmedNegativeEvidence = AngelPayOutcomeClassifier.EVIDENCIA_RECHAZO_CONFIRMADO
                val displayMessage = buildString {
                    append(result.message ?: "Pago rechazado")
                    // El emisor que exige autenticación adicional (1A) NO rechazó la venta:
                    // pide step-up, y con AngelPay el step-up es el chip. Su texto ya va
                    // arriba; esto añade la ACCIÓN, que es lo que le faltaba al cajero
                    // (incidente Amaena 2026-08-31: reintentó a ciegas y aprobó al segundo).
                    // Aditivo: para cualquier otro rechazo devuelve null y el mensaje queda
                    // exactamente igual que antes.
                    AngelPayErrorMapper.accionSugerida(result.message, result.code)?.let { accion ->
                        append("\n\n")
                        append(accion)
                    }
                    result.callResult?.let { call ->
                        if (!call.code.isNullOrBlank()) {
                            append("\n\nSDK ${call.code}: ${call.message ?: "Sin detalle"}")
                        }
                    }
                }
                logPaymentDecline(
                    source = "sdk_contract",
                    sdkCode = result.callResult?.code,
                    category = result.callResult?.category,
                    sdkMessage = result.callResult?.message ?: result.message,
                    displayMessage = displayMessage,
                )

                // 🖨️ Ticket de RECHAZO — el papel que Blumon sí entrega y nosotros no.
                // Sin esto el rechazo sólo vive en pantalla y se va al cerrar el diálogo: el
                // cliente se queda sin nada y el comerciante sin evidencia de por qué no pasó.
                //
                // 🔴 NO puede tumbar el flujo. Esta rama YA va a terminar en Error; si la
                // impresora falla, el cajero debe ver igual el motivo en pantalla. Por eso
                // va con su propio try/catch y NUNCA propaga: un fallo de papel no puede
                // convertirse en una pantalla distinta de la que el cajero espera.
                imprimirTicketDeRechazo(displayMessage, result.callResult?.code)
                if ((vetoDeDineroDelIntento != null && vetoDeDineroDelIntento == currentPaymentAttemptId) || rechazoDesmentidoPorLaFila()) {
                    // Fix 4 (D3d): el servidor ya acreditó dinero de ESTE intento — un rechazo del SDK no puede ofrecer «Reintentar».
                    Timber.w("🛑 [AngelPay SDK] rechazo del SDK con evidencia de dinero del servidor para %s: contradicción, sin reintento", currentPaymentAttemptId)
                    mostrarContradiccion()
                } else {
                    _state.value = AngelPayPaymentState.Error(
                        message = displayMessage,
                        canRetry = true,
                    )
                    // 🛑 H.3 (11-sep): ni el aviso EMV recuperable (E608: el cajero completa ESTA venta por
                    // chip) ni el rechazo del banco emiten su desenlace mientras la pantalla siga ofreciendo
                    // «Reintentar» esta MISMA solicitud. El caso del aviso ya era así desde el QA del
                    // 2026-07-14 (emitir «failed» ahí produjo un cobro doble mediado por una persona); lo que
                    // cambia es que el rechazo «de verdad» se trata igual, porque el botón sigue ahí.
                    // Sale al salir/cancelar o al vencer el reloj de abandono, y entonces la solicitud queda
                    // cercada: `reserveTerminal` ya no admite otro intento suyo.
                    retenerDesenlaceDeRechazo(displayMessage)
                }
            }
            // Task 32 — clear D2 charging gate on any terminal outcome.
            clearChargingOnTerminal()
          } finally {
            if (recreado) registrandoResultadoTrasRecrear = false
            // Cubre éxito, declinación, la relanzada por expiración de sesión y el
            // registro subsecuente. Un observador que no se apaga es una fuga.
            stopAuthorizationWatchdog()
            // 📊 Task 6 — fire-and-forget local telemetry; null (relaunch, duplicate/stale
            // result, or an early return before any branch set it) records nothing. Never
            // blocks or affects the charge — record() itself never throws.
            authAttemptOutcomeCode?.let { code ->
                runCatching {
                    authAttemptTelemetryStore.record(
                        code = code,
                        durationMs = System.currentTimeMillis() - authWatchdogStartedAtMs,
                        rail = "ANGELPAY"
                    )
                }
            }
          }
        }
    }

    /**
     * Nombre del `PaymentResult.Status`, a prueba de resultados mal formados.
     *
     * Se lee dentro de un `runCatching` a propósito: leer un campo de un resultado del SDK
     * jamás puede tumbar la clasificación de un cobro. Sin status, [AngelPayOutcomeClassifier]
     * decide por los códigos, que es el camino de siempre.
     */
    private fun nombreDeStatus(result: PaymentResult): String? =
        runCatching { result.status.name }.getOrNull()

    /**
     * La regla del SDK 1.0.19 sobre ESTE resultado y ESTE intento. Leer la versión o un campo del resultado jamás puede
     * tumbar la clasificación: ante cualquier fallo, [DecisionDelSdk.REGLAS_DE_HOY] — el camino de siempre.
     */
    private fun reglaDelSdk119(result: PaymentResult): DecisionDelSdk = runCatching {
        AngelPayOutcomeClassifier.decidirSegunElSdk119(
            result.paraLaReglaDelSdk(sdkGateway.sdkVersion()),
            currentPaymentAttemptId,
        )
    }.getOrElse { error ->
        Timber.e(error, "🔶 [AngelPay SDK] No se pudo aplicar la regla del SDK 1.0.19 — se clasifica como siempre")
        DecisionDelSdk.REGLAS_DE_HOY
    }

    /** Aprobado con `authorizationAttempted = false` en el binario auditado: imposible según el SDK — manda el dinero, y se grita. */
    private fun aprobadoSinIntentoDeAutorizar(result: PaymentResult): Boolean = runCatching {
        result.approved && !result.authorizationAttempted &&
            sdkGateway.sdkVersion()?.trim() == AngelPayOutcomeClassifier.VERSION_SDK_AUDITADA
    }.getOrDefault(false)

    /** 🚨 El SDK 1.0.19 dijo algo que su propio binario no explica. Nunca cambia el desenlace (lo deja incierto o aprobado). */
    private fun reportarContradiccionDelSdk(result: PaymentResult, que: String) {
        val codigo = result.callResult?.code
        val status = nombreDeStatus(result)
        Timber.e(
            "🚨 [AngelPay SDK] CONTRADICCIÓN del SDK %s: %s | code=%s status=%s attemptId=%s",
            AngelPayOutcomeClassifier.VERSION_SDK_AUDITADA, que, codigo, status, currentPaymentAttemptId,
        )
        observability.logError(
            tag = "AngelPaySdkContradiccion",
            message = "El SDK de AngelPay ${AngelPayOutcomeClassifier.VERSION_SDK_AUDITADA} se contradijo: $que",
            metadata = mapOf(
                "sdkCode" to (codigo ?: "none"),
                "status" to (status ?: "none"),
                "approved" to result.approved,
                "authorizationAttempted" to runCatching { result.authorizationAttempted }.getOrNull(),
                "attemptId" to (currentPaymentAttemptId ?: "none"),
                "integratorReference" to (result.integratorReference ?: "none"),
            ),
        )
    }

    /**
     * 🔑 SDK 1.0.19 — «no se cobró», CIERTO ([DecisionDelSdk.SIN_AUTORIZACION]). Devuelve true si el cobro quedó cerrado
     * así; false ⇒ quien llama sigue el camino INCIERTO de siempre (nada se afirmó).
     *
     * El orden es el contrato (diseño `diseno-nexgo-sdk-1.0.19.md` §2.3):
     *  1. **Veto de dinero**: si el servidor ya acreditó dinero de ESTE intento (S5 mientras el SDK estaba dentro),
     *     «no se cobró» sería mentira ⇒ 🚨 y false.
     *  2. **La libreta PRIMERO** ([PaymentAttemptLedger.markSinAutorizacion], `AUTORIZANDO → DESCARTADA` sin tocar
     *     `host_approved`). Si no QUEDA escrita, false: la pantalla no puede afirmar lo que la libreta no dice.
     *  2b. **Revalidación tras el CAS** (Codex r1 y r2): se relee la fila. Con dinero en la fila o en el veto de S5 ⇒
     *     contradicción, y si el dinero sólo consta en el veto se deja DURABLE antes de pintar ([dejarDuraderoElVeto]). Si la
     *     relectura falla o no devuelve la DESCARTADA del CAS ⇒ se falla CERRADO: la fila se reabre a INDETERMINADO
     *     ([PaymentAttemptLedger.reabrirSinAutorizacion]) y sigue el camino incierto — nunca «No se cobró», nunca `failed`.
     *  3. Cobro LOCAL: «No se cobró» con «Intentar de nuevo» (un intento y una referencia NUEVOS). Sin verificador, sin
     *     ticket de rechazo, sin «rechazado por el banco».
     *  4. Cobro del POS: `failed + PRE_AUTHORIZATION` AL INSTANTE (la bandeja lo re-verifica en su transacción), la
     *     terminal dice que se reenvíe desde el POS y SALE SOLA a los [msMostrarLiberada]. Sin retención H.3: no hay
     *     «Reintentar» que retener (decisión del founder, 18-sep).
     */
    private suspend fun cerrarSinAutorizacion(result: PaymentResult): CierreSinAutorizacion {
        val attemptId = currentPaymentAttemptId ?: return CierreSinAutorizacion.NO_CERRADO
        val codigo = result.callResult?.code?.trim()?.uppercase()
        if (vetoDeDineroDelIntento != null && vetoDeDineroDelIntento == attemptId) {
            reportarContradiccionDelSdk(result, "sin autorización según el SDK, pero el servidor tiene evidencia de dinero de este intento")
            return CierreSinAutorizacion.NO_CERRADO
        }
        val venueId = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId()
        if (venueId == null) {
            Timber.w("🔶 [AngelPay SDK] Sin venue para escribir «no se cobró» de %s — queda incierto", attemptId)
            return CierreSinAutorizacion.NO_CERRADO
        }
        val motivo = "sin_autorizacion:sdk=${AngelPayOutcomeClassifier.VERSION_SDK_AUDITADA};" +
            "code=${codigo ?: "?"};status=${nombreDeStatus(result) ?: "?"}"
        if (!paymentAttemptLedger.markSinAutorizacion(attemptId, venueId, motivo)) {
            Timber.w("🔶 [AngelPay SDK] La libreta no escribió «no se cobró» para %s — queda incierto como siempre", attemptId)
            return CierreSinAutorizacion.NO_CERRADO
        }
        // 🔴 Codex r1 (P1-2): el CAS SUSPENDE, y en ese hueco pudo llegar S5 —el servidor acreditó dinero de ESTE intento— sin
        // cambiar la pantalla (`WaitingForResult` no es una espera para S5: sólo enciende el veto). ANTES de fijar banderas,
        // emitir o pintar se revalida: la FILA (lo durable, que S5 escribe ANTES de avisar, y lo único que ve un cobro local) y
        // el VETO en memoria (el aviso). Esta lectura también suspende; lo que sigue hasta pintar es síncrono, y lo que llegue
        // DESPUÉS lo desmiente S5 sobre el negativo ya anunciado (`liberacionMostrada`, cobro del POS).
        // 🔴 Codex r2 (P1-2 residual a): una relectura que FALLA no es «sin dinero» — la libreta convierte el error en null, y
        // null tampoco dice nada: en ninguno de los dos casos se sabe si S5/S6 dejaron dinero en ese hueco (abajo, se falla CERRADO).
        val fila = releerIntentoTrasElCierre(attemptId)
        val dineroEnLaFila = fila != null && hayDineroEnLaFila(fila)
        // 🔴 Codex, pasada final (P1-1): el CAS pudo ganar el candado de la libreta y la evidencia llegar DESPUÉS, sin poder
        // escribirse: la fila queda DESCARTADA limpia y sólo la memoria de la libreta sabe del dinero.
        val dineroSinEscribir = paymentAttemptLedger.tieneEvidenciaSinGuardar(attemptId)
        if (vetoDeDineroDelIntento == attemptId || dineroEnLaFila || dineroSinEscribir) {
            vetoDeDineroDelIntento = attemptId
            reportarContradiccionDelSdk(
                result, "sin autorización según el SDK, pero el servidor acreditó dinero de este intento mientras se escribía la libreta",
            )
            // 🔴 Codex r2 (P1-2 residual b): si el dinero sólo consta en el VETO (S5 avisó pero su escritura no quedó), se deja
            // durable ANTES de pintar. Sin esto la fila quedaba DESCARTADA limpia: muerto el proceso, el aviso F0 no la mostraba
            // y la bandeja aceptaba el cancel del POS como «limpio».
            if (!dineroEnLaFila) dejarDuraderoElVeto(attemptId, venueId, motivo)
            when {
                fila?.state == PaymentAttemptEntity.STATE_REGISTRADO -> mostrarCobroConfirmadoPorS6(fila)
                // Defensivo: hoy S5 no pinta Success sobre `WaitingForResult`; si algún día lo hace, ese cobro no se pisa.
                _state.value is AngelPayPaymentState.Success -> Unit
                else -> mostrarContradiccion()
            }
            return CierreSinAutorizacion.DESMENTIDO
        }
        if (fila == null || fila.state != PaymentAttemptEntity.STATE_DESCARTADA) {
            // 🔴 Codex r2 (P1-2 residual a): sin la fila del CAS a la vista no se afirma «no se cobró». Se falla CERRADO: la fila
            // vuelve a incierta (la obligación sigue viva y la recuperación le pregunta al servidor) y quien llama sigue el camino
            // INCIERTO — nunca «No se cobró», nunca `failed`.
            val reabierta = paymentAttemptLedger.reabrirSinAutorizacion(
                attemptId, venueId, motivo, "AngelPay sin veredicto: no se pudo releer la fila tras sin_autorizacion (code=${codigo ?: "?"})",
                veto = null,
            )
            Timber.e("🚨 [AngelPay SDK] «no se cobró» escrito pero la fila no se pudo releer (%s) | attemptId=%s reabierta=%s", fila?.state, attemptId, reabierta)
            observability.logError(
                tag = "AngelPaySinAutorizacion",
                message = "La libreta escribió «no se cobró» pero no se pudo releer la fila: queda incierto",
                error = null,
                metadata = mapOf(
                    "attemptId" to attemptId,
                    "sdkCode" to (codigo ?: "none"),
                    "fila" to (fila?.state ?: "ilegible"),
                    "reabierta" to reabierta,
                ),
            )
            return CierreSinAutorizacion.NO_CERRADO
        }
        // ── Desde aquí CONSTA en la libreta: la petición no salió al host. ──
        confirmedNegativeOutcome = true
        confirmedNegativeEvidence = AngelPayOutcomeClassifier.EVIDENCIA_SIN_AUTORIZACION
        declinacionRetenida = null
        Timber.i("✅ [AngelPay SDK] No se cobró (SDK %s, %s) | attemptId=%s", AngelPayOutcomeClassifier.VERSION_SDK_AUDITADA, codigo, attemptId)
        observability.logWarning(
            tag = "AngelPaySinAutorizacion",
            message = "El SDK acreditó que el cobro no salió al banco: ${codigo ?: "sin-codigo"}",
            metadata = mapOf(
                "sdkCode" to (codigo ?: "none"),
                "status" to (nombreDeStatus(result) ?: "none"),
                "attemptId" to attemptId,
                "remoto" to (_paymentSource == CobroRemotoDelPos.FUENTE_SOCKET),
            ),
        )
        val esCobroDelPos = _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET && _socketRequestId != null
        if (!esCobroDelPos) {
            _state.value = AngelPayPaymentState.Error(
                message = TextosNoSeCobro.pagoRapido(codigo, result.message),
                canRetry = true,
                noSeCobro = true,
            )
            return CierreSinAutorizacion.CERRADO
        }
        val paraElPos = TextosNoSeCobro.paraElPos(codigo, result.message)
        cancelarCierrePorAbandono()
        finalPreAutorizacionRetenido = null
        emitSocketResultIfSocketSourced(
            status = "failed",
            errorMessage = paraElPos,
            outcomeEvidence = AngelPayOutcomeClassifier.EVIDENCIA_SIN_AUTORIZACION,
        )
        solicitudCerradaAntesDeAutorizar = true
        _mensajeDelPos.value = paraElPos
        val mostrado = AngelPayPaymentState.Error(
            message = TextosNoSeCobro.terminalEnCobroDelPos(codigo, result.message),
            canRetry = false,
            noSeCobro = true,
        )
        _state.value = mostrado
        // Es un negativo ANUNCIADO, como una liberación: si el servidor acredita dinero de ESTE intento (S5) mientras se
        // muestra, [manejarConfirmacionDelServidor] lo desmiente (contradicción o el cobro) en vez de dejar «no se cobró».
        liberacionMostrada = true
        cierreSinAutorizacionAnunciado = CierreAnunciado(attemptId, venueId, motivo)
        // Como la liberación de la ventana (Task 10): si la pantalla sigue siendo ESTE «no se cobró», se reinicia y SALE sola.
        viewModelScope.launch {
            delay(msMostrarLiberada)
            if (_state.value !== mostrado) return@launch
            resetPayment()
            pedirSalidaSiSeReinicio(desde = mostrado, motivo = "no se cobró (${codigo ?: "sin-codigo"})")
        }
        return CierreSinAutorizacion.CERRADO
    }

    /** Lo que resolvió [cerrarSinAutorizacion]. */
    private enum class CierreSinAutorizacion {
        /** No se afirmó nada: sigue el camino INCIERTO de siempre. */
        NO_CERRADO,

        /** «No se cobró», cierto: la libreta lo escribió y la pantalla lo dice. */
        CERRADO,

        /** El servidor acreditó dinero de ESTE intento mientras se escribía la libreta: la pantalla quedó en el cobro o en la contradicción. */
        DESMENTIDO,
    }

    /** El «no se cobró» anunciado en un cobro del POS: lo que hace falta para reabrir SÓLO la fila de ESE cierre. */
    private data class CierreAnunciado(val attemptId: String, val venueId: String, val motivo: String)

    /** Codex r2 (P1-2 residual a): la relectura del cierre. Un error es null — nunca «sin dinero» —; una cancelación se propaga. */
    private suspend fun releerIntentoTrasElCierre(attemptId: String): PaymentAttemptEntity? = try {
        paymentAttemptLedger.leerIntento(attemptId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [AngelPay SDK] no se pudo releer %s tras el cierre sin autorización", attemptId)
        null
    }

    /**
     * Codex r2 (P1-2 residual b): deja DURABLE el dinero de este intento que sólo consta en el VETO en memoria — S5 publica su
     * aviso aunque su propia escritura haya fallado (`SocketManager.onTerminalPaymentConfirmed`). Primero, la MISMA evidencia
     * que S5 habría escrito ([dejarDuraderoElAvisoS5]); si tampoco así queda, se reabre la fila de ESE cierre CON el veto
     * durable en el mismo UPDATE (Codex H3: muerto el proceso, su venta sigue cercada; el aviso F0 la muestra como
     * contradicción, la bandeja no acepta un negativo ni un cancel, y la recuperación le pregunta al servidor) y se REPORTA.
     * Si también eso falla, queda el reporte y la contradicción en pantalla: nunca en silencio.
     */
    private suspend fun dejarDuraderoElVeto(attemptId: String, venueId: String, motivoDelCierre: String) {
        val aviso = avisoS5DelIntento?.takeIf { it.attemptId == attemptId }
        if (aviso != null && dejarDuraderoElAvisoS5(aviso, venueId)) return
        val reabierta = paymentAttemptLedger.reabrirSinAutorizacion(
            attemptId, venueId, motivoDelCierre,
            "AngelPay: el servidor acreditó dinero de este intento (S5) que no quedó escrito tras sin_autorizacion",
            veto = PaymentAttemptEntity.VETO_SDK_CONTRADICTION,
        )
        Timber.e("🚨 [AngelPay SDK] dinero del servidor sin evidencia durable | attemptId=%s reabierta=%s", attemptId, reabierta)
        observability.logError(
            tag = "AngelPaySdkContradiccion",
            message = "Evidencia de dinero del servidor para este intento que no quedó durable en la libreta",
            error = null,
            metadata = mapOf("attemptId" to attemptId, "paymentId" to (aviso?.paymentId ?: "none"), "reabierta" to reabierta),
        )
    }

    /**
     * Aplica el veredicto EXACTO que S5 habría escrito ([VeredictoDeIntento.desdeAvisoS5], libreta y bandeja en una transacción)
     * y, si la bandeja quedó resuelta con el ganador, la EMITE como hace S5 tras su commit. Idempotente: si S5 sí lo escribió,
     * se reevalúa con los mismos datos y la bandeja no cambia. true si la evidencia quedó durable.
     */
    private suspend fun dejarDuraderoElAvisoS5(aviso: SocketEvent.TerminalPaymentConfirmed, venueId: String): Boolean {
        val resultado = paymentAttemptLedger.aplicarVeredictoDelServidor(
            VeredictoDeIntento.desdeAvisoS5(
                venueId = venueId, requestId = aviso.requestId, attemptId = aviso.attemptId, paymentId = aviso.paymentId,
                // El servidor emite S5 sólo con `via: 'webhook'` (`terminal-payment.service.ts`, `confirmFromWebhook`).
                via = "webhook", amountCents = aviso.amountCents, tipCents = aviso.tipCents,
            ),
        ).getOrNull()
        resultado?.bandejaResueltaJson?.let(socketManager::emitDurableTerminalPaymentResult)
        return resultado?.decision == ResultadoDelVeredicto.Decision.APLICADO ||
            resultado?.decision == ResultadoDelVeredicto.Decision.GUARDADO_SIN_LIBERAR
    }

    /**
     * 🔴 Codex r9 (P1-1): tras un rechazo del banco, la FILA decide si se ofrece «Reintentar». El worker pudo dejar un veto (o
     * la aprobación que el servidor acreditó) mientras el SDK tenía la pantalla, con el veto en RAM apagado; el CAS del rechazo
     * ya no cierra ese intento (`casHostResponded`) y la fila lo conserva. Si lo trae, es la contradicción de siempre. Una
     * relectura que falla no enciende nada: si el CAS no escribió, el intento sigue apartando y la reserva del siguiente cae.
     */
    private suspend fun rechazoDesmentidoPorLaFila(): Boolean {
        val attemptId = currentPaymentAttemptId ?: return false
        // 🔴 Codex, pasada final (P1-1): el dinero que el servidor acreditó y la libreta NO pudo escribir vive en su memoria, no en
        // la fila — releerla no lo delataba y la pantalla ofrecía «Reintentar» sobre un cobro que el banco aprobó.
        if (paymentAttemptLedger.tieneEvidenciaSinGuardar(attemptId)) {
            vetoDeDineroDelIntento = attemptId
            return true
        }
        val fila = releerIntentoTrasElCierre(attemptId) ?: return false
        if (!hayDineroEnLaFila(fila)) return false
        vetoDeDineroDelIntento = attemptId
        return true
    }

    /**
     * Evidencia DURABLE de dinero de un intento: un estado con aprobación o registro, la aprobación del host, un Payment del
     * servidor, un veredicto con dinero o la aprobación bancaria sin Payment. La que S5 deja en la fila antes de avisar.
     */
    private fun hayDineroEnLaFila(fila: PaymentAttemptEntity): Boolean =
        fila.state in ESTADOS_CON_DINERO || fila.hostApproved == true || fila.serverPaymentId != null ||
            fila.serverOutcome in PaymentAttemptEntity.SERVER_OUTCOMES_CON_DINERO ||
            fila.serverProcessorEvidence == PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED ||
            // 🔴 Codex r8 (P1-1): el VETO durable que dejó el worker (S6 con el SDK dentro) — no es dinero PROPIO, pero es
            // motivo de sobra para no decir «no se cobró». `isNullOrBlank`: un mock relajado devuelve "" para un `String?`.
            !fila.serverVeto.isNullOrBlank()

    /**
     * 🔍 El SDK volvió SIN veredicto del procesador: hay que averiguar si el dinero se movió
     * ANTES de dejar que nadie vuelva a cobrar.
     *
     * La secuencia es la que pide el propio catálogo de AngelPay para `G505` («Resultado no
     * concluyente, **verifique el historial de transacciones**»):
     *
     *  1. La pantalla lo DICE, sin adornos y sin botón de reintentar.
     *  2. Se le pregunta al historial por nuestra `integratorReference`.
     *  3. Si el cobro existía → se registra como cualquier venta aprobada (el dinero se movió,
     *     y perderlo aquí sería el peor final: cliente cobrado, venta inexistente).
     *  4. Un historial vacío/parcial no confirma ausencia: se conserva el pendiente.
     *  5. Si no se pudo preguntar → se queda dicho que no se sabe, y el cobro sigue bloqueado.
     *
     * 📡 En ningún punto se le reporta `failed` al POS: ese status es lo que le pone enfrente
     * al cajero el botón de Reintentar del otro lado del mostrador.
     */
    private suspend fun manejarDesenlaceIncierto(result: PaymentResult) = verificarCobroIncierto(
        result.message?.takeIf { it.isNotBlank() } ?: "La terminal no confirmó el resultado",
        result.callResult?.code, nombreDeStatus(result), result.reference, result.authCode,
    )

    private suspend fun verificarCobroIncierto(
        motivo: String, sdkCode: String?, status: String?, reference: String?, authCode: String?,
    ) {
        Timber.e(
            "🔍 [AngelPay] DESENLACE INCIERTO — status=%s code=%s | attemptId=%s",
            status, sdkCode, currentPaymentAttemptId,
        )
        observability.logWarning(
            tag = "AngelPayResultadoIncierto",
            message = "Cobro sin veredicto del procesador: ${sdkCode ?: "sin-codigo"}",
            metadata = mapOf(
                "sdkCode" to (sdkCode ?: "none"),
                "status" to (status ?: "none"),
                "attemptId" to (currentPaymentAttemptId ?: "none"),
                "amount" to pendingAmount.add(pendingTip).toPlainString(),
            ),
        )

        _state.value = AngelPayPaymentState.ResultadoIncierto(
            message = "$motivo\n\nCobro sin confirmar: NO vuelvas a cobrar hasta verificar. " +
                "Estamos consultando con AngelPay si el pago pasó.",
            verificando = true,
        )

        val attemptId = currentPaymentAttemptId
        if (attemptId == null) {
            // Sin la referencia que viajó con el cobro no hay forma de reconocerlo en el
            // historial, y emparejar por monto/hora sería adivinar. Se queda dicho.
            esperarVeredictoDelServidor("no hay referencia del intento")
            return
        }

        // 🔴 `runCatching` aunque el verificador ya capture por dentro: si algo sube desde
        // aquí (construir el adaptador, el SDK ausente en una variante que no toca AngelPay),
        // la excepción reventaría la corrutina y la pantalla se quedaría clavada en
        // "Consultando…" para siempre — un cobro sin confirmar Y sin salida. Ante cualquier
        // fallo el desenlace es el mismo que no poder preguntar: sigue sin saberse.
        val verificacion = runCatching {
            chargeVerifier.verificar(
                attemptId = attemptId,
                // 🔴 El serial REAL del aparato, sin el prefijo `AVQD-`. Antes iba
                // `TerminalConfig.serialNumber`, que NO es de este aparato sino de un COMERCIO
                // Blumon (su default es "2841548417", una PAX): la consulta al historial volvía
                // vacía SIEMPRE y ningún cobro incierto podía acreditarse. Medido en la N86 el
                // 2026-09-12. Mismo desliz que T26 ya corrigió para Crashlytics y no aquí.
                terminalSerial = serialParaAngelPay(secureStorage.getSerialNumber()),
                affiliation = pendingProcessorAffiliation,
            )
        }.getOrElse { error ->
            Timber.e(error, "🔍 [AngelPay] La verificación del cobro falló de forma inesperada")
            VerificacionDelCobro.NoSePudoVerificar(error.message ?: "error al verificar")
        }

        when (verificacion) {
            is VerificacionDelCobro.Cobrado -> {
                Timber.i("🔍 [AngelPay] El historial CONFIRMA el cobro — se registra la venta")
                // 📒 Ahora sí hay veredicto: la fila sale de INDETERMINADO por su propio CAS.
                paymentAttemptLedger.markHostResponded(
                    attemptId = attemptId,
                    approved = true,
                    operationId = null,
                    referenceNumber = verificacion.referencia,
                    authCode = verificacion.authCode,
                )
                recordCardPayment(
                    authCode = verificacion.authCode,
                    reference = verificacion.referencia,
                    cardBin = verificacion.cardBin,
                    cardLast4 = verificacion.cardLast4,
                    cardEntryMode = verificacion.cardEntryMode,
                )
            }

            VerificacionDelCobro.NoCobrado -> esperarVeredictoDelServidor("El historial no ofrece prueba final de ausencia de cobro")

            is VerificacionDelCobro.NoSePudoVerificar -> esperarVeredictoDelServidor(verificacion.motivo)
        }
    }

    // ── Ventana de confirmación (Task 7): el veredicto lo pone el SERVIDOR ────────────────────

    /**
     * No se pudo verificar por el historial: el desenlace SIGUE sin conocerse. La fila de la libreta se queda
     * en INDETERMINADO (nunca se poda) y la duda se le pasa AL SERVIDOR, que tiene la ventana de confirmación
     * de 30 s: esta pantalla espera su veredicto por S6 (cada [MS_ENTRE_CONSULTAS_S6], hasta [MS_ESPERA_AL_SERVIDOR]).
     *
     * 📡 Al POS se le manda **`timeout`** AL INSTANTE, como siempre — el reloj es del servidor, no de esta
     * pantalla. Es lo más cerca de "no sé" que admite el contrato (`success|failed|cancelled|timeout`), y desde
     * la ventana de confirmación significa: la solicitud entra a la ventana de 30 s (`TIMED_OUT` + sobre del
     * resultado); si en esos 30 s el banco no la aprobó, el servidor la libera como `FAILED/NO_EVIDENCE_AFTER_WINDOW`
     * (venta y ranura destrabadas) y un `Payment` tardío la REABRE como cobro con dinero (contradicción visible).
     * Un status inventado sería peor que no mandar nada: el servidor descarta lo que no reconoce, en silencio.
     * El `timeout` sale UNA vez: sólo al venir del historial (`verificando = true`); «Consultar de nuevo» no re-emite.
     *
     * 🔴 Desde el 22-sep («ninguna terminal muerta») un cobro INICIADO EN LA TERMINAL (sin solicitud del POS) entra a
     * ESTA MISMA ventana: S6 contesta por intento aunque no haya vínculo, `recoverOne` ya no descarta esas filas, y la
     * declaración del cajero viaja sin `requestId`. Su liberación llega en `attempt.resolution` —no en `request.outcome`,
     * que aquí no existe— y se cierra contra la fila con el CAS que exige `terminal_payment_request_id IS NULL`.
     */
    private fun esperarVeredictoDelServidor(motivo: String) {
        Timber.w("🔍 [AngelPay] Sin veredicto del historial (%s) — esperando al servidor", motivo)
        val previo = _state.value as? AngelPayPaymentState.ResultadoIncierto
        // Fix 1 · Minor #4a: si el dinero YA llegó (S5 durante la consulta del historial, o el 2xx de una declaración con
        // dinero), la espera no se repinta encima: el Success o la contradicción que dejó se quedan. Y al servidor no se le
        // manda `timeout` — ya tiene evidencia de dinero de este intento, su ventana no aplica.
        if (vetoDeDineroDelIntento != null && vetoDeDineroDelIntento == currentPaymentAttemptId) {
            // Fix 4: el veto puede venir de la FILA (adopción tras recrear el VM) con la pantalla todavía en «validando…»:
            // toda espera se convierte en contradicción; sólo un Success o un Error ya puestos se conservan.
            when (_state.value) {
                is AngelPayPaymentState.Success, is AngelPayPaymentState.Error ->
                    Timber.i("🔍 [AngelPay] El dinero ya consta (%s): la espera no pisa %s", vetoDeDineroDelIntento, _state.value::class.simpleName)
                else -> mostrarContradiccion()
            }
            return
        }
        val vieneDelHistorial = previo?.verificando != false
        if (vieneDelHistorial) {
            emitSocketResultIfSocketSourced(
                status = "timeout",
                errorMessage = "La terminal no pudo confirmar el resultado del cobro. Confirmando con el banco.",
            )
        }
        val attemptId = currentPaymentAttemptId
        val requestId = _socketRequestId?.takeIf { _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET }
        val venueId = authRepository.getVenueId() ?: secureStorage.getVenueId()
        // 🔴 «Ninguna terminal muerta» (founder, 22-sep): hasta hoy un cobro SIN solicitud del POS —un **Pago rápido**,
        // iniciado EN la terminal— caía aquí en un callejón: «NO vuelvas a cobrar, pregúntale al supervisor», sin reloj,
        // sin botón y sin reintento, con la fila apartando EL APARATO ENTERO. Medido en la N86: 13 de 27 intentos son de
        // esa clase, y la única salida fue escribir SQL en la base del aparato, TRES veces. Ahora entra a la MISMA
        // ventana: el servidor contesta por INTENTO (pieza A) y acepta la declaración sin solicitud (pieza B).
        // Lo que NO cambia: sin `attemptId` no hay nada que consultar, y sin `venueId` no hay a quién preguntarle.
        if (attemptId == null || venueId == null) {
            Timber.w("🔍 [AngelPay] Sin referencia del intento o sin negocio: queda sin confirmar (attemptId=%s, requestId=%s)", attemptId, requestId)
            _state.value = AngelPayPaymentState.ResultadoIncierto(
                message = "No se pudo confirmar si el cobro pasó ($motivo).\n\n" +
                    "NO vuelvas a cobrar: revisa Transacciones o pregúntale al supervisor antes de intentarlo otra vez.",
                verificando = false,
            )
            return
        }
        _state.value = AngelPayPaymentState.ResultadoIncierto(
            message = "Confirmando con el banco si el cobro pasó. Si el cliente NO acercó ninguna tarjeta, celular ni reloj, dilo aquí.",
            verificando = false, esperandoAlServidor = true, segundos = 0, puedeDeclarar = true,
            // El último aviso de la declaración (409, «no se pudo confirmar en este aparato»…) sobrevive a la consulta nueva:
            // es lo que explica POR QUÉ se vuelve a consultar. Una declaración nueva lo limpia.
            error = previo?.takeIf { !it.verificando }?.error,
        )
        esperaAlServidorJob?.cancel()
        esperaAlServidorJob = viewModelScope.launch {
            var transcurrido = 0L
            // ¿Contestó el servidor (2xx) ALGUNA vez en esta ventana? Decide el texto del final: sin ninguna respuesta, la
            // pantalla dice que no hay conexión con Avoqado (founder, 25-sep).
            var servidorContesto = false
            // 🔴 Codex r7 (P2-8): `transcurrido` sólo suma las pausas, no lo que tarda cada consulta — y con el servidor sin
            // contestar cada una agota su tope de 30 s: diez consultas + nueve pausas eran 5 min 45 s mientras la pantalla
            // contaba 45. Justo el caso sin red. El TOTAL se acota con un plazo del propio reloj de las corrutinas
            // (real en el aparato, virtual en las pruebas): una consulta que se pasa del plazo se cancela, que para el cajero es
            // lo mismo que «no contestó».
            // 🔴 Ronda 20: un cobro LOCAL espera el aviso del banco 10 s; uno del POS, la ventana de 30 s de su servidor (45 s).
            val espera = if (requestId == null) msEsperaLocal else msEsperaAlServidor
            // Ronda 21 (Codex r19, P2-1): la espera del aviso se mide en el reloj monotónico de la libreta, desde aquí.
            if (requestId == null) paymentAttemptLedger.anotarEnDuda(attemptId)
            val resuelto = withTimeoutOrNull(espera + msEntreConsultasS6) {
            while (true) {
                // La primera consulta es INMEDIATA: un veredicto que ya está en la libreta (S5 mientras el SDK estaba dentro,
                // una liberación anterior) se enseña al instante, no 5 s después. Luego cada [msEntreConsultasS6].
                // `estampar = false` (fix 1 · Important #1): este sondeo NO gasta el turno de E3 — si lo gastara, siete sondeos
                // sin veredicto sacarían la fila del respaldo N3 ~21 h. Un `success` durable de bandeja que resuelva `recoverOne`
                // se EMITE al servidor, como hacen el trigger y el worker (fix 1 · Minor #5).
                val lectura = runCatching { ledgerServerRecovery.recoverOne(venueId, attemptId, estampar = false) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                lectura?.bandejaResueltaJson?.let(socketManager::emitDurableTerminalPaymentResult)
                if (lectura?.servidorContesto == true) servidorContesto = true
                // P1-2 (fix 2): el servidor acredita dinero del intento SIN registro (el banco aprobó tarde, sin Payment). El veto se
                // enciende ANTES de leer la fila: con él, una liberación vieja en la fila no se anuncia y sólo REGISTRADO enseña Success.
                if (lectura?.evidenciaPositivaSinRegistro == true) vetoDeDineroDelIntento = attemptId
                // 🔴 Codex r8 (P1-2): el VETO de la respuesta (contradicción, evidencia ajena o sin dueño) manda aunque guardarlo
                // haya fallado: con la fila conservando una liberación VIEJA, la pantalla volvía a decir «puedes cobrar».
                // `isNullOrBlank`, no `!= null`: el motivo sólo es uno de los tres constantes, y un mock relajado devuelve "" para
                // un `String?` — con `!= null` todo sondeo simulado encendía el veto (18 pruebas lo cazaron en la primera corrida).
                if (!lectura?.vetoDelServidor.isNullOrBlank()) vetoDeDineroDelIntento = attemptId
                if (aplicarLoQueDigaLaLibreta(attemptId)) return@withTimeoutOrNull true
                if (vetoDeDineroDelIntento == attemptId) { mostrarContradiccion(); return@withTimeoutOrNull true }   // fila sin nada que decir: manda la evidencia
                if (transcurrido >= espera) break
                delay(msEntreConsultasS6); transcurrido += msEntreConsultasS6
                actualizarIncierto { it.copy(segundos = (transcurrido / 1000).toInt()) }
            }
            false
            } ?: false
            if (resuelto) return@launch
            // 🔴 Ronda 20 (founder, 23-sep: «no debería trabarse nunca y todo es por webhook»): un Pago rápido en duda no espera a
            // una persona. Pasada la espera del aviso del banco, la terminal le pide al servidor liberarlo SOLO; el servidor sólo
            // acepta donde ese aviso está comprobado y con el veto de dinero. El dinero, si aparece, manda.
            var sinAviso = false
            if (requestId == null && liberacionSolaPedidaPara != attemptId && vetoDeDineroDelIntento != attemptId) {
                liberacionSolaPedidaPara = attemptId
                val sola = runCatching { ledgerServerRecovery.liberarSinRastroDelBanco(venueId, attemptId) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                when (sola) {
                    // El servidor aceptó (2xx): si la fila no trae qué aplicar, el final NO puede decir «Sin conexión».
                    LedgerServerRecovery.SinRastro.LIBERADA -> { servidorContesto = true; if (aplicarLoQueDigaLaLibreta(attemptId)) return@launch }
                    LedgerServerRecovery.SinRastro.CON_EVIDENCIA -> {
                        vetoDeDineroDelIntento = attemptId
                        if (!aplicarLoQueDigaLaLibreta(attemptId)) mostrarContradiccion()
                        return@launch
                    }
                    LedgerServerRecovery.SinRastro.SIN_AVISO_COMPROBADO -> { servidorContesto = true; sinAviso = true }
                    else -> Unit
                }
            }
            // Servidor caído o sin veredicto en 45 s: se deja de girar, pero sin Reintentar. El watchdog del servidor
            // libera por su cuenta y la recuperación por servidor (N3) lo aplica al reconectar.
            actualizarIncierto {
                it.copy(
                    esperandoAlServidor = false,
                    message = when {
                        // 🔴 Sin red (founder, 25-sep): una duda ya no aparta la terminal, así que no queda nada que cerrar a mano
                        // en el aparato. Se dice que el cobro queda sin confirmar y se revisa solo; el aviso de Inicio lo sigue
                        // mostrando. `sinAviso` pone `servidorContesto = true`: las dos ramas no se pisan.
                        requestId == null && !servidorContesto ->
                            "Sin conexión con Avoqado: este cobro queda sin confirmar y se revisa solo al volver la red. La terminal " +
                                "sigue libre; antes de volver a cobrarle a este cliente, revisa el aviso."
                        // Ronda 20: dice POR QUÉ no se liberó solo, y qué hacer.
                        sinAviso ->
                            "Este comercio no tiene comprobado el aviso del banco, así que el cobro no se libera solo. " +
                                "Si el cliente NO acercó ninguna tarjeta, celular ni reloj, dilo aquí."
                        else ->
                            "El servidor todavía no confirma este cobro. Consulta de nuevo o, si no se presentó tarjeta, dilo aquí."
                    },
                )
            }
        }
    }

    /**
     * Lee la fila y mueve la pantalla, con EL DINERO PRIMERO (Codex, Task 0, P5): REGISTRADO ⇒ cobrado; RECORDED sin promover
     * (contradicción sobre una liberación) o la evidencia positiva DURABLE del servidor (fix 4) ⇒ «Avoqado tiene evidencia de
     * cobro», nunca «se puede volver a cobrar»; liberación ⇒ se puede
     * volver a cobrar. La liberación se reconoce por `serverOutcome`, NO por el prefijo de `lastError`: ese texto sobrevive a la
     * contradicción. true si el desenlace ya quedó.
     */
    private suspend fun aplicarLoQueDigaLaLibreta(attemptId: String): Boolean {
        val fila = paymentAttemptLedger.leerIntento(attemptId)
        // Fix 3 (P2): la lectura SUSPENDE, y en ese hueco pudo llegar S5 registrado=true y pintar Success. Una fila vieja (o nula)
        // que vuelva después no puede desmentir el dinero ya pintado: se conserva la MISMA instancia y el desenlace «ya quedó».
        if (_state.value is AngelPayPaymentState.Success) return true
        if (fila == null) return false
        return when {
            // 🔴 Ronda 23 (Codex r21, P1-1): con un veto del servidor, ni una fila REGISTRADO es «cobrado limpio»: cae a la
            // contradicción de abajo (su outcome trae dinero).
            fila.state == PaymentAttemptEntity.STATE_REGISTRADO && fila.serverVeto.isNullOrBlank() -> { mostrarCobroConfirmadoPorS6(fila); true }
            // Fix 1 · Minor #2: CUALQUIER evidencia de dinero del servidor sin promover (RECORDED, segunda captura, colisión de
            // referencia, PENDING) es contradicción — no sólo RECORDED. Es la misma familia que `SQL_CONTRADICCION`, y enciende
            // el veto: con esa fila el servidor rechazaría la declaración con 409, así que no se ofrece.
            fila.serverOutcome in PaymentAttemptEntity.SERVER_OUTCOMES_CON_DINERO -> { vetoDeDineroDelIntento = attemptId; mostrarContradiccion(); true }
            // Fix 4 (Codex, D3d): la evidencia positiva DURABLE del servidor (banco APPROVED sin Payment) manda igual que un outcome
            // con dinero — y sobrevive a la RAM: un ViewModel recreado la lee de la fila. Después del registro válido, antes de
            // cualquier liberación (una liberación vieja en la misma fila no cuenta).
            fila.serverProcessorEvidence == PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED -> { vetoDeDineroDelIntento = attemptId; mostrarContradiccion(); true }
            // Con el veto de dinero encendido, una liberación en la fila (vieja o nueva) NO se anuncia: gana la evidencia.
            vetoDeDineroDelIntento == attemptId -> { mostrarContradiccion(); true }
            // 🔴 `isNullOrBlank`, no `!= null`: un motivo VACÍO no es un veto — la columna sólo guarda uno de los tres
            // constantes. Con `!= null` las 18 pruebas del ViewModel que usan `mockk(relaxed = true)` encendían esta rama
            // (un relajado devuelve `""` para un `String?`, no null) y toda liberación legítima salía como contradicción.
            // 🔴 Codex r6 (P1-4): el VETO DURABLE del servidor manda sobre la liberación guardada en la MISMA fila. Un veto
            // que llega DESPUÉS de una liberación no la deshace (reabrir apartaría el aparato por una contradicción sin
            // salida acreditada), pero tampoco puede dejar la pantalla invitando a cobrar otra vez: va ANTES de los dos
            // `mostrarLiberada`. Sobrevive a recrear el ViewModel, que es de lo que se trataba r5-4.
            !fila.serverVeto.isNullOrBlank() -> { vetoDeDineroDelIntento = attemptId; mostrarContradiccion(); true }
            fila.serverOutcome == PaymentAttemptEntity.SERVER_OPERATOR_NO_INSTRUMENT -> { mostrarLiberada("OPERATOR_RECONCILED"); true }
            fila.serverOutcome == PaymentAttemptEntity.SERVER_RELEASED_NO_EVIDENCE -> { mostrarLiberada("NO_EVIDENCE_AFTER_WINDOW"); true }
            else -> false
        }
    }

    /**
     * Evidencia de dinero en el servidor que la libreta no pudo (o no debe) promover: se prohíbe recobrar, sin reset automático.
     * Revoca el «desenlace negativo confirmado» que `mostrarLiberada` pudo haber fijado (Codex, Task 0 R6, P5.1): con él puesto,
     * la guarda de `resetPayment()` dejaría pasar un reset manual y se perdería el veto con dinero conocido.
     */
    private fun mostrarContradiccion() {
        esperaAlServidorJob?.cancel()
        clearChargingOnTerminal()
        confirmedNegativeOutcome = false
        confirmedNegativeEvidence = null
        _state.value = AngelPayPaymentState.Error(
            message = "Avoqado tiene evidencia de cobro de este intento. NO lo vuelvas a cobrar: Avoqado lo concilia.",
            canRetry = false,
        )
    }

    /**
     * Fix 4 (D3d): la fila tiene evidencia de dinero del servidor que la libreta no promovió — la marca durable (banco APPROVED sin
     * Payment) o un outcome con dinero sin REGISTRADO. Es lo que carga el veto al adoptar o al recrearse; un registro válido no.
     */
    private fun tieneEvidenciaDurableSinPromover(fila: PaymentAttemptEntity): Boolean =
        fila.state != PaymentAttemptEntity.STATE_REGISTRADO && fila.state != PaymentAttemptEntity.STATE_CERRADA &&
            (fila.serverProcessorEvidence == PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED ||
                // Codex r6 (P1-4): el veto durable cuenta como evidencia sin promover también al RESTAURAR la pantalla.
                !fila.serverVeto.isNullOrBlank() ||
                fila.serverOutcome in PaymentAttemptEntity.SERVER_OUTCOMES_CON_DINERO)

    /**
     * Fix 4 (D3d): restauración por la SOLICITUD propia, sin callback app-to-app y sin S6. Sólo si la fila trae evidencia
     * durable: adopta el intento, enciende el veto y pinta la contradicción. Cualquier otra fila (o ninguna) devuelve false y el
     * cobro sigue su camino normal — las cercas de la libreta ya protegen esa venta.
     */
    private suspend fun restaurarEvidenciaDurableDeLaSolicitud(): Boolean {
        val requestId = _socketRequestId?.takeIf { _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET } ?: return false
        val fila = paymentAttemptLedger.intentoDeLaSolicitud(requestId) ?: return false
        if (!tieneEvidenciaDurableSinPromover(fila)) return false
        Timber.w("📒 [AngelPay] ViewModel recreado: la solicitud %s tiene evidencia de dinero del servidor en %s — se restaura la contradicción", requestId, fila.attemptId)
        // Fix 5 (Codex r5, P1-B): el contexto MONETARIO vuelve de la fila ANTES de aceptar S5 o callbacks — con el `return`
        // temprano de `initPayment` nada más lo cargaría, y un S5 pintaba Success con CERO y un callback aprobado tardío
        // registraba $0 sin venta (recorder de cobro rápido).
        restaurarContextoDesdeLaFila(fila)
        currentPaymentAttemptId = fila.attemptId
        ledgerOpenedAttemptId = fila.attemptId
        ledgerOpenedAmountCents = fila.amountCents
        ledgerOpenedTipCents = fila.tipCents
        authorizationWasLaunched = true
        vetoDeDineroDelIntento = fila.attemptId
        mostrarContradiccion()
        return true
    }

    /**
     * Fix 5 (P1-B): importe y propina salen de las COLUMNAS (la verdad de lo que viajó al SDK); venta, turno, personal,
     * calificación, seriales y afiliación, del contexto que `openLedgerAttemptAndMarkAuthorizing` guardó en la fila (Gson,
     * compacto). Un contexto ilegible deja el importe puesto y lo demás en su valor por defecto — nunca inventa una venta.
     */
    private fun restaurarContextoDesdeLaFila(fila: PaymentAttemptEntity) {
        pendingAmount = BigDecimal.valueOf(fila.amountCents, 2)
        pendingTip = BigDecimal.valueOf(fila.tipCents, 2)
        val ctx = runCatching { com.google.gson.JsonParser.parseString(fila.paymentContextJson).asJsonObject }.getOrNull() ?: return
        fun texto(clave: String): String? = ctx.get(clave)?.takeUnless { it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }?.takeIf { it.isNotBlank() }
        pendingOrderId = texto("orderId")
        pendingOrderNumber = texto("orderNumber")
        pendingRating = ctx.get("rating")?.takeUnless { it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }?.takeIf { it in 1..5 }
        cachedVenueId = texto("venueId") ?: fila.venueId
        cachedStaffId = texto("staffId")
        cachedShiftId = texto("shiftId")
        pendingIsPortabilidad = ctx.get("isPortabilidad")?.takeUnless { it.isJsonNull }?.let { runCatching { it.asBoolean }.getOrNull() } ?: false
        pendingSerialNumbers = runCatching { ctx.getAsJsonArray("serialNumbers")?.mapNotNull { e -> e.takeUnless { it.isJsonNull }?.asString } }.getOrNull() ?: emptyList()
        pendingProcessorAffiliation = texto("processorAffiliation")
        // Codex r8 (P2-6): la cuenta de ESE intento, aunque venga vacía: nunca la que el cajero eligió para otro cobro.
        intentoRestaurado = fila.attemptId
        cuentaDelIntentoRestaurado = texto("merchantAccountId")
    }

    /** Misma forma que `manejarConfirmacionDelServidor` (S5): el dinero consta en el servidor, la pantalla lo dice. */
    private fun mostrarCobroConfirmadoPorS6(fila: PaymentAttemptEntity) {
        esperaAlServidorJob?.cancel()
        // Si la pantalla YA es Success (S5 llegó primero), se conserva ESA instancia: el mismo dinero no se pinta dos veces (fix 2, P2).
        if (_state.value is AngelPayPaymentState.Success) return
        _socketResultEmitted = true
        cancelarCierrePorAbandono()
        clearChargingOnTerminal()
        liberacionMostrada = false   // el dinero desmintió la liberación: un S5 tardío sin transición ya no tiene nada que desmentir
        _state.value = AngelPayPaymentState.Success(
            authCode = "", amount = pendingAmount.toPlainString(),
            tipAmount = if (pendingTip > BigDecimal.ZERO) pendingTip.toPlainString() else null,
            referenceNumber = null, orderId = pendingOrderId, orderNumber = pendingOrderNumber, isCash = false,
            receipt = PaymentReceipt(
                paymentId = fila.serverPaymentId ?: "", receiptUrl = "", accessKey = "",
                amount = pendingAmount, tipAmount = pendingTip, serverRecordedVia = "s6", solicitudLigada = _socketRequestId,
            ),
        )
        guardarVentaConSimEnPendientes(fila.serverPaymentId)
    }

    /**
     * 📋 C6: el webhook no crea la verificación, así que una venta con SIM que confirma el SERVIDOR (S5/S6, también «Pago
     * rápido») nunca saldría en «Pendientes». Se guarda en la terminal con lo que este VM ya sabe del cobro. Nunca toca el cobro.
     */
    private fun guardarVentaConSimEnPendientes(paymentId: String?) {
        val id = paymentId?.takeIf { it.isNotBlank() } ?: return
        val sales = actionableSales ?: return
        if (pendingSerialNumbers.isEmpty()) return
        // Se copia ANTES de lanzar: «Nuevo Pago» limpia estos campos.
        val amount = pendingAmount
        val orderNumber = pendingOrderNumber
        val portabilidad = pendingIsPortabilidad
        val seriales = pendingSerialNumbers
        viewModelScope.launch {
            try {
                sales.addLocalSale(id, amount, orderNumber, portabilidad, seriales)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "📋 [AngelPay] No se pudo guardar la venta con SIM en Pendientes | paymentId=$id")
            }
        }
    }

    private fun mostrarLiberada(evidencia: String) {
        if (vetoDeDineroDelIntento != null) { mostrarContradiccion(); return }   // defensa en profundidad: nunca «liberada» con veto
        esperaAlServidorJob?.cancel()
        clearChargingOnTerminal()
        // El SERVIDOR acreditó «no se cobró» (evidencia de servidor/operador): es un desenlace negativo confirmado, y sin esto
        // `resetPayment()` se negaría a limpiar (guarda «Error tras autorizar sin desenlace negativo»).
        confirmedNegativeOutcome = true
        confirmedNegativeEvidence = evidencia
        liberacionMostrada = true
        val mostrado = AngelPayPaymentState.Error(
            message = when (evidencia) {
                "OPERATOR_RECONCILED" -> "Confirmado: no se presentó tarjeta. Se puede volver a cobrar."
                else -> "No se confirmó el cobro en 30 s. Se puede volver a cobrar. Si el banco lo aprueba tarde, se registra solo y la terminal avisa."
            },
            canRetry = false,
        )
        _state.value = mostrado
        // El reset automático sólo si la pantalla sigue siendo ESTA liberación y nadie encendió el veto entre tanto (S5 puede
        // llegar en esos 4 s y convertirla en contradicción, que también es un `Error`: por eso se compara identidad).
        // Task 10 (QA N86, 17-sep): tras ESE reset la pantalla SALE —`Idle` con monto es su cargando de «preparando el cobro»—.
        // Si este job no reinició (otra pantalla, veto) o `resetPayment()` se negó, no se pide nada.
        viewModelScope.launch {
            delay(msMostrarLiberada)
            if (_state.value === mostrado && vetoDeDineroDelIntento == null) resetPayment()
            else return@launch
            pedirSalidaSiSeReinicio(desde = mostrado, motivo = "liberación $evidencia")
        }
    }

    /**
     * Task 10: pide a la pantalla la salida de «Regresar» SÓLO si el reinicio recién pedido ocurrió —se salió de [desde], que
     * no era `Idle`, y el estado quedó en `Idle`—. Si `resetPayment()` se negó (sus guardas conservan una obligación), la
     * pantalla sigue siendo la que era, con su propio «Regresar», y no se pide nada. Desde `Idle` tampoco: un doble toque no
     * pide dos salidas.
     */
    private fun pedirSalidaSiSeReinicio(desde: AngelPayPaymentState, motivo: String) {
        val seReinicio = desde !is AngelPayPaymentState.Idle && _state.value is AngelPayPaymentState.Idle
        if (!seReinicio) {
            Timber.w("🚪 [AngelPay] %s: no hubo reinicio (%s) — la pantalla se queda", motivo, _state.value::class.simpleName)
            return
        }
        Timber.i("🚪 [AngelPay] %s: reinicio hecho — la pantalla sale sola, como con «Regresar»", motivo)
        _salidaAutomatica.trySend(Unit)
    }

    /** «Consultar de nuevo» tras los 45 s: vuelve a esperar al servidor (sin re-emitir el `timeout` al POS). */
    fun consultarDeNuevo() { if (_state.value is AngelPayPaymentState.ResultadoIncierto) esperarVeredictoDelServidor("consulta manual") }

    /**
     * Declaración del cajero: «el cliente no presentó tarjeta» (ni celular ni reloj). Sólo para un cobro con solicitud del
     * POS. UN POST en vuelo a la vez, UN `resolutionId` por intento (el replay con PIN es idempotente en el servidor), y con
     * el veto de dinero encendido no se declara nada. El 2xx trae la misma proyección que S6: si el cuerpo trae DINERO del
     * intento, la liberación NI SE INTENTA; sin dinero, se aplica la liberación en la libreta y LA FILA decide la pantalla
     * (si el CAS local no transicionó porque ya había RECORDED, gana el dinero; si no se puede leer, NUNCA «liberada»).
     */
    fun declararSinTarjeta(pin: String? = null) {
        val attemptId = currentPaymentAttemptId ?: return
        // 🔴 22-sep: `requestId` ya NO es obligatorio — un cobro LOCAL no tiene solicitud del POS y era justo el que se
        // quedaba sin salida. Viaja nulo y Gson lo OMITE del cuerpo (el converter no serializa nulos), que es lo que el
        // servidor espera. Omitirlo no elige el camino: si el intento tiene vínculo, allá se aplican igual las guardas
        // de su solicitud.
        val requestId = _socketRequestId?.takeIf { _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET }
        val venueId = authRepository.getVenueId() ?: secureStorage.getVenueId() ?: return
        if (vetoDeDineroDelIntento == attemptId) {
            // Ya hay evidencia de dinero: no se declara nada. Y si la pantalla YA es Success (S5 registrado), se conserva ESA
            // instancia (fix 3, P2): una contradicción no puede pisar el dinero ya pintado.
            if (_state.value !is AngelPayPaymentState.Success) mostrarContradiccion()
            return
        }
        if (declaracionJob?.isActive == true) return                                  // single-flight: un doble toque no abre otro POST
        val id = resolutionId ?: java.util.UUID.randomUUID().toString().also { resolutionId = it }
        // `declarando` apaga el botón mientras el POST vuela y lo dice (fix 1 · Minor #7a); se apaga en cada salida que
        // deja la pantalla en incierto. Las salidas a Success/contradicción cambian de estado y no lo necesitan.
        actualizarIncierto { it.copy(error = null, declarando = true) }
        declaracionJob = viewModelScope.launch {
            val respuesta = runCatching {
                attemptApi.resolveNoInstrument(venueId, attemptId, NoInstrumentResolutionRequest(requestId, id, supervisorPin = pin))
            }.getOrElse { if (it is CancellationException) throw it; Timber.w(it, "🗣️ [AngelPay] declaración sin respuesta"); null }
            actualizarIncierto { it.copy(declarando = false) }
            // Se lee UNA vez: `errorBody()` es un stream y sólo se puede consumir una vez (fix 1 · Minor #3).
            val codigo = respuesta?.takeUnless { it.isSuccessful }?.let(::codigoDeError)
            when {
                respuesta == null -> actualizarIncierto { it.copy(error = "Sin conexión. Se sigue esperando al servidor.") }
                respuesta.isSuccessful -> {
                    // 🔴 Codex r7 (P1-1): los tres avisos del servidor (pago no atribuible, evidencia de otra terminal, evidencia
                    // sin dueño) también llegan en ESTA respuesta, y se perdían: el parser devolvía null y la fila —que un S6
                    // LIMPIO pudo liberar mientras volaba el POST— volvía a anunciar «se puede volver a cobrar». Igual que en
                    // `recoverOne`: el veto se enciende ANTES de suspender, retira una liberación ya pintada y se hace DURABLE,
                    // para que tampoco otro consumidor aplique después una respuesta limpia y atrasada. Un fallo al escribir no
                    // se lee como «sin veto»: la pantalla ya prohíbe recobrar.
                    // 🔴 Codex r13 (P1): el veto se ESCRIBE junto con lo demás que trae esta MISMA respuesta (la aprobación o el
                    // veredicto), en UN tramo no cancelable: para un Pago rápido sin orden el veto solo no aparta la terminal, y
                    // cerrar la pantalla entre las dos escrituras dejaba entrar otro cobro. La pantalla, en cambio, se pinta ya.
                    val motivoVeto = LiberacionDelServidor.motivoDelVeto(respuesta.body()?.attempt)
                    if (motivoVeto != null) {
                        vetoDeDineroDelIntento = attemptId
                        if (_state.value !is AngelPayPaymentState.Success) mostrarContradiccion()
                    }
                    // El cuerpo es un TerminalAttemptStatus. `desdeConsultaS6` devuelve algo SÓLO si el intento trae evidencia de
                    // dinero (RECORDED / SECOND_CAPTURE / REFERENCE_COLLISION / PENDING_EVIDENCE); NOT_RECORDED ⇒ null.
                    val veredicto = respuesta.body()?.let { VeredictoDeIntento.desdeConsultaS6(venueId, attemptId, it) }
                    if (veredicto != null) {
                        // 🔴 El veto se enciende ANTES de suspender para guardar (Codex, Task 0 R4, P5): cualquier respuesta atrasada,
                        // lectura de la fila o reset que llegue después lo respeta. Con evidencia de dinero la liberación NI SE
                        // INTENTA; se guarda el veredicto con el mismo normalizador que S6 y sin red; si guardarlo FALLA
                        // (`Result.failure`), la pantalla igual prohíbe recobrar (la libreta lo reaplicará por E2/N3). Una
                        // liberación VIEJA en la fila no cuenta: sólo REGISTRADO enseña Success.
                        vetoDeDineroDelIntento = attemptId
                        // Si la pantalla YA anunció una liberación (el sondeo la leyó mientras el POST volaba), se retira AHORA,
                        // antes de suspender para guardar: ni un segundo de «se puede volver a cobrar» con dinero conocido (R6, P5.2).
                        if (liberacionMostrada) mostrarContradiccion()
                        // 🔴 Codex r11 (P2-4): «no lanzó» no es «quedó en la fila» — un `RECHAZADO_PERTENENCIA` también es éxito. Si el
                        // dinero del cuerpo NO quedó guardado, se deja la marca durable (sin atribuir el Payment): recreada la pantalla,
                        // la fila no puede volver a enseñar sólo su liberación vieja.
                        // 🔴 Codex r12 (P2-1): las dos escrituras en UN tramo no cancelable — cerrar la pantalla mientras Room guarda
                        // lanzaba en el regreso de «aplicar» y la marca nunca se escribía. La cancelación se propaga después.
                        val guardado = withContext(NonCancellable) {
                            // 🔴 Codex r14: la marca que APARTA el aparato PRIMERO (todo veredicto es dinero del servidor), después el
                            // veredicto y al final el veto — nunca existe el instante «veto o veredicto sin aprobación».
                            val marcada = !paymentAttemptLedger.marcarEvidenciaPositivaDelServidor(venueId, attemptId).isFailure
                            // 🔴 Codex r15 (P1): sin la marca, el veredicto NO se guarda — quedaría fuera de toda recuperación y sin nada
                            // que aparte el aparato. Queda para la consulta siguiente; la pantalla ya prohíbe recobrar.
                            val quedo = marcada && paymentAttemptLedger.aplicarVeredictoDelServidor(veredicto).getOrNull()?.quedoEnLaFila == true
                            motivoVeto?.let { paymentAttemptLedger.marcarVetoDelServidor(venueId, attemptId, it) }
                            quedo
                        }
                        currentCoroutineContext().ensureActive()   // Codex r13 (P2-2): mismo dispatcher ⇒ el regreso no comprueba solo
                        val fila = paymentAttemptLedger.leerIntento(attemptId)
                        when {
                            _state.value is AngelPayPaymentState.Success -> Unit   // S5 ya pintó ese dinero: se conserva la instancia (fix 2, P2)
                            guardado && motivoVeto == null && fila?.state == PaymentAttemptEntity.STATE_REGISTRADO && fila.serverVeto.isNullOrBlank() ->
                                mostrarCobroConfirmadoPorS6(fila)
                            else -> mostrarContradiccion()
                        }
                    } else if (LiberacionDelServidor.acreditaDinero(respuesta.body()?.attempt)) {
                        // P1-2 (fix 2): el cuerpo acredita dinero del intento sin Payment (banco APPROVED, o un outcome con dinero sin
                        // `paymentId`): NUNCA una liberación — veto y contradicción; la fila conserva su estado (no se marca RECORDED).
                        // 🔴 Fix 3 (P1): la contradicción se pinta ANTES de suspender para leer Room — igual que la rama con veredicto.
                        // Retira una liberación ya mostrada («se puede volver a cobrar») y revoca el «negativo confirmado», así un
                        // «Salir» en ese intervalo NO pasa la guarda de `resetPayment()`, que cancelaría la declaración y borraría el
                        // veto con una aprobación bancaria conocida. Sólo REGISTRADO (o un Success ya pintado) puede mejorar esto.
                        // 🔴 Fix 4 (Codex, D2): esta rama va ANTES que la del veto RAM — la evidencia se hace DURABLE aunque el veto ya
                        // estuviera encendido por el sondeo. La escritura vive en la libreta bajo `NonCancellable`; se espera su commit
                        // y sólo después se lee la fila. Un fallo al escribir no cambia nada de lo anterior: el veto y la contradicción
                        // ya están puestos, y una liberación vieja no se puede pintar con el veto encendido.
                        vetoDeDineroDelIntento = attemptId
                        if (_state.value !is AngelPayPaymentState.Success) mostrarContradiccion()
                        withContext(NonCancellable) {
                            paymentAttemptLedger.marcarEvidenciaPositivaDelServidor(venueId, attemptId)   // Codex r14: lo que aparta, primero
                            motivoVeto?.let { paymentAttemptLedger.marcarVetoDelServidor(venueId, attemptId, it) }
                        }
                        currentCoroutineContext().ensureActive()
                        aplicarLoQueDigaLaLibreta(attemptId)   // REGISTRADO ⇒ Success; cualquier otra fila (o ninguna) deja la contradicción
                    } else if (vetoDeDineroDelIntento == attemptId) {
                        // Un veto de ESTA respuesta sin dinero: una sola escritura, no hay nada que acompañe.
                        motivoVeto?.let { paymentAttemptLedger.marcarVetoDelServidor(venueId, attemptId, it) }
                        // Una respuesta sin dinero que llega con el veto ya encendido no libera nada. Pero tampoco pisa lo que el
                        // dinero ya dejó (fix 2, P2): si la pantalla YA es Success (S5 llegó durante el POST) se conserva ESA
                        // instancia; si no, se relee la fila con prioridad REGISTRADO y sólo sin registro se dice contradicción.
                        if (_state.value !is AngelPayPaymentState.Success && !aplicarLoQueDigaLaLibreta(attemptId)) mostrarContradiccion()
                    } else {
                        // Un 200 es, por contrato, «liberada por el cajero»: se sintetiza con el MISMO parser/veto que S6.
                        LiberacionDelServidor.desdeDeclaracion(venueId, attemptId, requestId, respuesta.body())
                            ?.let { paymentAttemptLedger.aplicarLiberacionDelServidor(it) }
                        if (!aplicarLoQueDigaLaLibreta(attemptId)) {
                            // La fila no se pudo leer o no cambió: NUNCA «se puede volver a cobrar» sin verla. Se consulta de nuevo.
                            actualizarIncierto { it.copy(error = "No se pudo confirmar en este aparato. Se consulta de nuevo.") }
                            consultarDeNuevo()
                        }
                    }
                }
                // 🔴 Ronda 23 (Codex r21, P1-2): el servidor YA dijo que hay evidencia de dinero de ESTE intento: veta desde aquí y
                // deja la marca durable, sin depender de la consulta siguiente (si falla, el respaldo sin red quedaba a la mano).
                codigo == "POSITIVE_EVIDENCE_EXISTS" -> {
                    vetoDeDineroDelIntento = attemptId
                    if (_state.value !is AngelPayPaymentState.Success) mostrarContradiccion()
                    withContext(NonCancellable) { paymentAttemptLedger.marcarEvidenciaPositivaDelServidor(venueId, attemptId) }
                    currentCoroutineContext().ensureActive()
                    aplicarLoQueDigaLaLibreta(attemptId)
                }
                // PIN SÓLO ante `SUPERVISOR_AUTHORIZATION_REQUIRED` (fix 1 · Minor #3): es el mismo código con el que el servidor
                // rechaza un PIN incorrecto, así que el pad se queda y el cajero reintenta. Cualquier otro 403 —`SESSION_NOT_IN_VENUE`,
                // `TERMINAL_IDENTITY_REQUIRED`, desconocido o sin cuerpo— no tiene PIN que valga: se dice con su código.
                respuesta.code() == 403 && codigo == "SUPERVISOR_AUTHORIZATION_REQUIRED" ->
                    actualizarIncierto { it.copy(pidePin = true, error = if (pin == null) null else "Ese código no tiene permiso para confirmarlo.") }
                respuesta.code() == 403 && codigo == "SESSION_NOT_IN_VENUE" ->
                    actualizarIncierto { it.copy(pidePin = false, error = "La sesión de esta terminal no pertenece a este negocio ($codigo). Vuelve a iniciar sesión.") }
                respuesta.code() == 403 -> actualizarIncierto { it.copy(pidePin = false, error = "Esta terminal no puede confirmarlo ($codigo).") }
                else -> { actualizarIncierto { it.copy(error = "No se pudo confirmar ($codigo). Se consulta el veredicto.") }; consultarDeNuevo() }
            }
        }
    }

    private fun codigoDeError(r: retrofit2.Response<*>): String =
        runCatching { org.json.JSONObject(r.errorBody()?.string().orEmpty()).optString("code") }.getOrNull()?.takeIf { it.isNotBlank() } ?: r.code().toString()

    private inline fun actualizarIncierto(f: (AngelPayPaymentState.ResultadoIncierto) -> AngelPayPaymentState.ResultadoIncierto) {
        (_state.value as? AngelPayPaymentState.ResultadoIncierto)?.let { _state.value = f(it) }
    }

    // ── Aviso EMV recuperable abandonado ─────────────────────────────

    private var cierrePorAbandonoJob: Job? = null

    /**
     * Retraso real del reloj de abandono. Existe como propiedad y no como constante para que
     * las pruebas puedan bajarlo a milisegundos: avanzar DOS MINUTOS de reloj virtual dentro
     * de este ViewModel despierta todos sus colectores periódicos, y basta con que uno tropiece
     * para que la excepción contamine la prueba SIGUIENTE (que es justo lo que pasó). En
     * producción vale siempre [MS_ABANDONO_AVISO_EMV].
     */
    @VisibleForTesting
    internal var msAbandonoAvisoEmv: Long = MS_ABANDONO_AVISO_EMV

    /**
     * Arranca el reloj que le cierra la fila al POS si nadie retoma un aviso EMV recuperable.
     *
     * 🔴 Sólo se llama desde estados en los que ya está establecido que **el dinero no se
     * movió** (los avisos EMV: el kernel rechaza la tarjeta antes de cualquier llamada al
     * gateway). Por eso `cancelled` es seguro aquí y no lo sería en un desenlace incierto.
     * Y si aun así apareciera un cobro, el servidor reconcilia la fila a COMPLETED desde el
     * `Payment` registrado: un pago real le gana a cualquier cierre previo.
     *
     * Se apaga solo en cuanto alguien retoma ([retryAfterError], [resetPayment]) o cuando el
     * resultado ya se reportó por otra vía.
     */
    private fun programarCierreDeCobroAbandonado() {
        cancelarCierrePorAbandono()
        if (_paymentSource != "SOCKET" || _socketRequestId == null || _socketResultEmitted) return
        cierrePorAbandonoJob = viewModelScope.launch {
            delay(msAbandonoAvisoEmv)
            val estado = _state.value
            if (estado !is AngelPayPaymentState.Error) {
                // Alguien avanzó: el cobro se retomó o terminó por otro camino.
                return@launch
            }
            // 🛑 H.3: un rechazo retenido (el SDK ya se lanzó) sale AQUÍ si nadie retomó, como final ÚNICO.
            if (declinacionRetenida != null) {
                Timber.w(
                    "📡 [AngelPay Socket] Rechazo sin retomar en %d s — sale su final y la solicitud queda cerrada",
                    msAbandonoAvisoEmv / 1000,
                )
                emitirDeclinacionRetenida()
                solicitudCerradaAntesDeAutorizar = true
                _state.value = AngelPayPaymentState.Error(
                    message = CobroRemotoDelPos.CERRADO_POR_ABANDONO,
                    canRetry = false,
                )
                return@launch
            }
            val retenido = finalPreAutorizacionRetenido
            if (retenido != null && !authorizationWasLaunched) {
                // T26 / H.3: falla antes de autorizar sin retomar — sale su final y la solicitud
                // queda cerrada para esta terminal (sin «Reintentar»).
                Timber.w(
                    "📡 [AngelPay Socket] Falla antes de autorizar sin retomar en %d s — final failed + PRE_AUTHORIZATION",
                    msAbandonoAvisoEmv / 1000,
                )
                emitSocketResultIfSocketSourced(
                    status = "failed",
                    errorMessage = retenido,
                    outcomeEvidence = "PRE_AUTHORIZATION",
                )
                finalPreAutorizacionRetenido = null
                solicitudCerradaAntesDeAutorizar = true
                _state.value = AngelPayPaymentState.Error(
                    message = "El cobro se cerró sin cobrar. Vuelve a cobrar desde el punto de venta.",
                    canRetry = false,
                )
                return@launch
            }
            Timber.w(
                "📡 [AngelPay Socket] Aviso EMV sin retomar en %d s — se cierra la fila del POS como cancelada",
                msAbandonoAvisoEmv / 1000,
            )
            emitSocketResultIfSocketSourced(
                status = "cancelled",
                outcomeEvidence = confirmedNegativeEvidence,
                errorMessage = "El cobro se dejó sin terminar en la terminal",
            )
        }
    }

    private fun cancelarCierrePorAbandono() {
        cierrePorAbandonoJob?.cancel()
        cierrePorAbandonoJob = null
    }

    /**
     * 🛑 H.3 — retiene el desenlace de un rechazo (del banco o del kernel) de un cobro remoto. NO se emite
     * nada: la pantalla sigue ofreciendo «Reintentar» sobre la MISMA solicitud, y emitir aquí haría que el
     * servidor la diera por «no se cobró» mientras esa terminal todavía puede cobrarla.
     */
    private fun retenerDesenlaceDeRechazo(mensaje: String?) {
        if (_paymentSource != CobroRemotoDelPos.FUENTE_SOCKET || _socketRequestId == null || _socketResultEmitted) return
        declinacionRetenida = DesenlaceRetenido(evidencia = confirmedNegativeEvidence, mensaje = mensaje)
        Timber.i("📡 [AngelPay Socket] Rechazo RETENIDO mientras se pueda reintentar | evidencia=%s", confirmedNegativeEvidence)
        programarCierreDeCobroAbandonado()
    }

    /**
     * Emite el rechazo retenido como `failed` — la ÚNICA combinación con la que el servidor acepta
     * `PROCESSOR_DECLINED` como «no se cobró» (con `cancelled` la degrada a timeout y deja la terminal y la
     * tablet bloqueadas). Devuelve true si había uno retenido.
     */
    private fun emitirDeclinacionRetenida(): Boolean {
        val retenida = declinacionRetenida ?: return false
        declinacionRetenida = null
        emitSocketResultIfSocketSourced(
            status = "failed",
            errorMessage = retenida.mensaje,
            outcomeEvidence = retenida.evidencia,
        )
        return true
    }

    /**
     * 🛑 C.5 — el POS canceló y la bandeja lo ACEPTÓ (ya escribió el desenlace durable). Aquí sólo se
     * alinea la pantalla: nada que emitir, nada que reintentar, y el cobro en curso no puede continuar.
     */
    private fun aplicarCancelacionDelPos() {
        cancelarCierrePorAbandono()
        _socketResultEmitted = true // el desenlace durable lo escribió la bandeja: este VM no emite otro
        declinacionRetenida = null
        finalPreAutorizacionRetenido = null
        solicitudCerradaAntesDeAutorizar = true
        cobroCanceladoPorElPos = true
        confirmedNegativeOutcome = true
        confirmedNegativeEvidence = "PRE_AUTHORIZATION"
        clearChargingOnTerminal()
        _mensajeDelPos.value = CobroRemotoDelPos.CANCELADO_POR_EL_POS
        _state.value = AngelPayPaymentState.Cancelled
    }

    /** Aviso visible aunque la app/SDK de AngelPay ocupe la pantalla, desde cualquier hilo. Nunca puede tumbar el cobro. */
    private fun avisarEnPantalla(texto: String) {
        runCatching {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { android.widget.Toast.makeText(appContext, texto, android.widget.Toast.LENGTH_LONG).show() }
            }
        }
    }

    /**
     * S5 (checkpoint 2 · N2, paso 4): el servidor confirmó el dinero de ESTE intento por webhook. La libreta ya aplicó el
     * veredicto (REGISTRADO si el SDK ya salió; evidencia guardada si sigue dentro). La pantalla sólo cambia cuando el cobro
     * está esperando un desenlace que ya no va a llegar por otra vía — `Queued` (registro encolado), `ResultadoIncierto` o
     * un `Error` de registro— y NUNCA mientras el SDK esté dentro: ese camino termina por su REST (idempotente) y llega al
     * mismo `Success`. Un evento de otro intento se ignora.
     */
    @VisibleForTesting
    internal fun manejarConfirmacionDelServidor(event: SocketEvent.TerminalPaymentConfirmed) {
        if (_paymentSource != CobroRemotoDelPos.FUENTE_SOCKET || event.requestId != _socketRequestId) return
        if (event.attemptId != currentPaymentAttemptId) return
        // Veto de dinero por intento (Task 7): S5 es evidencia de dinero del SERVIDOR, la libreta lo haya promovido o no.
        // Desde aquí ninguna liberación (vieja, nueva o atrasada) se anuncia en este cobro.
        vetoDeDineroDelIntento = event.attemptId
        avisoS5DelIntento = event
        esperaAlServidorJob?.cancel()
        if (!event.registrado) {
            // La libreta no lo dio por REGISTRADO (contradicción sobre una fila liberada, SDK dentro, montos…). Si la pantalla
            // está esperando el veredicto o YA anunció una liberación, tiene que dejar de decir «se puede volver a cobrar»;
            // en cualquier otro estado, como hoy: no afirma nada.
            if (_state.value is AngelPayPaymentState.ResultadoIncierto || liberacionMostrada) mostrarContradiccion()
            else Timber.w("📣 [AngelPay] payment_confirmed para %s sin transición en la libreta: la pantalla no cambia", event.attemptId)
            // 🔴 Codex r2 (P1-2 residual b): sobre el «no se cobró» del SDK 1.0.19 YA anunciado, `registrado = false` puede ser una
            // escritura de S5 que FALLÓ: el dinero sólo constaría en este veto. Se deja durable (idempotente si S5 sí escribió).
            cierreSinAutorizacionAnunciado?.let { anunciado ->
                viewModelScope.launch { dejarDuraderoElVeto(anunciado.attemptId, anunciado.venueId, anunciado.motivo) }
            }
            return
        }
        val estado = _state.value
        // Una liberación YA anunciada («se puede volver a cobrar») también es una espera que el dinero desmiente: sin esto la
        // pantalla se quedaría con ese texto (el veto apaga su reset automático, pero nadie lo retiraría).
        val enEspera = estado is AngelPayPaymentState.Queued || estado is AngelPayPaymentState.ResultadoIncierto || liberacionMostrada ||
            (estado is AngelPayPaymentState.Error && authorizationWasLaunched && !confirmedNegativeOutcome)
        if (!enEspera) {
            Timber.i("📣 [AngelPay] payment_confirmed para %s en %s: la pantalla sigue su camino", event.attemptId, estado::class.simpleName)
            return
        }
        Timber.i("📣 [AngelPay] payment_confirmed cierra la espera de %s (registrado=%s)", event.attemptId, event.registrado)
        _socketResultEmitted = true // el desenlace durable ya está en la bandeja (lo escribió la libreta): este VM no emite otro
        cancelarCierrePorAbandono()
        clearChargingOnTerminal()
        liberacionMostrada = false   // fix 1 · Minor #4b: el dinero desmintió la liberación; un S5 tardío sin transición no toca este Success
        if (contextoDelIntentoDesconocido) {   // `event.attemptId == currentPaymentAttemptId` ya se exigió arriba
            // 🔴 D2 (Codex r2): este intento se adoptó SIN su contexto (la libreta no contestó tras recrear la pantalla). El Success
            // de abajo saldría con $0 y sin orden, y «Imprimir» sacaría ese recibo: el dinero ya está en el servidor y se dice sin cifras.
            Timber.w("📣 [AngelPay] payment_confirmed para %s, adoptado sin contexto: sin recibo, se dice que hay cobro", event.attemptId)
            mostrarContradiccion()
            return
        }
        _state.value = AngelPayPaymentState.Success(
            authCode = "", // el webhook no trae la autorización del SDK; el REST propio la rellena si la app registra después
            amount = pendingAmount.toPlainString(),
            tipAmount = if (pendingTip > BigDecimal.ZERO) pendingTip.toPlainString() else null,
            referenceNumber = null,
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
            isCash = false,
            receipt = PaymentReceipt(
                // La liga viaja en el aviso desde el 21-sep-2026: sin ella, «Imprimir» en estos 2-3 s sacaba el ticket sin QR.
                paymentId = event.paymentId, receiptUrl = event.receiptUrl.orEmpty(), accessKey = event.receiptAccessKey.orEmpty(),
                amount = pendingAmount, tipAmount = pendingTip, serverRecordedVia = "webhook", solicitudLigada = event.requestId,
            ),
        )
        guardarVentaConSimEnPendientes(event.paymentId)
    }

    /** Aviso en pantalla del cancel del POS, filtrado por la solicitud de ESTE cobro. */
    @VisibleForTesting
    internal fun manejarCancelacionRemota(event: SocketEvent.TerminalPaymentCancel) {
        val requestId = event.requestId ?: return
        if (_paymentSource != CobroRemotoDelPos.FUENTE_SOCKET || requestId != _socketRequestId) return
        when (event.disposition) {
            "ACCEPTED" -> {
                // Fix 4 (Codex, D3d): un ACCEPTED ATRASADO no pisa un veto conocido — con evidencia de dinero del servidor para ESTE
                // intento la pantalla se queda en su contradicción (o en su Success) y no dice «cancelado». La bandeja ya no puede
                // aceptar un cancel nuevo con la marca durable (D3a); esto cubre la carrera anterior al commit.
                if (vetoDeDineroDelIntento != null && vetoDeDineroDelIntento == currentPaymentAttemptId) {
                    Timber.w("🛑 [AngelPay Socket] Cancel ACCEPTED atrasado para %s con evidencia de dinero del servidor: no se aplica", requestId)
                    if (_state.value !is AngelPayPaymentState.Success && _state.value !is AngelPayPaymentState.Error) mostrarContradiccion()
                    return
                }
                val sdkEnPrimerPlano = _state.value.let {
                    it is AngelPayPaymentState.LaunchingAngelPay ||
                        it is AngelPayPaymentState.LaunchingAngelPaySdk ||
                        it is AngelPayPaymentState.WaitingForResult
                }
                Timber.w("🛑 [AngelPay Socket] El POS canceló %s y la terminal lo aceptó", requestId)
                aplicarCancelacionDelPos()
                if (sdkEnPrimerPlano) avisarEnPantalla(CobroRemotoDelPos.CANCELADO_POR_EL_POS)
            }
            // La terminal NO lo aceptó: el cobro ya empezó. Se dice, y no se toca el estado.
            "ACTIVE" -> {
                Timber.w("🛑 [AngelPay Socket] El POS pidió cancelar %s, pero el cobro ya empezó", requestId)
                _mensajeDelPos.value = CobroRemotoDelPos.CANCEL_TARDE
                avisarEnPantalla(CobroRemotoDelPos.CANCEL_TARDE)
            }
            else -> Unit // ALREADY_RESOLVED: el desenlace ya se reprodujo; no hay nada que avisar
        }
    }

    /**
     * Traduce el fallo de la barrera de la libreta a lo que DE VERDAD pasó. «No se pudo guardar el intento»
     * sobre una solicitud cancelada por el POS manda a llamar a soporte por algo que ya está resuelto.
     */
    private suspend fun traducirBarreraRechazada() {
        // 🔒 D6: sin su identidad no hay cerca que consultar, ni un final que emitir en nombre de un enlace perdido o ajeno.
        if (!laIdentidadRemotaSigueIntacta()) {
            aplicarSolicitudCerrada()
            return
        }
        when (paymentAttemptLedger.cercaDeSolicitud(_socketRequestId)) {
            CercaDeSolicitud.CANCELADA_POR_EL_POS -> aplicarCancelacionDelPos()
            CercaDeSolicitud.CERRADA -> aplicarSolicitudCerrada()
            CercaDeSolicitud.LIBRE -> {
                if (_paymentSource == CobroRemotoDelPos.FUENTE_SOCKET && _socketRequestId != null && !_socketResultEmitted) {
                    cerrarCobroDelPosNoIniciado()
                } else {
                    // 🔴 Se dice CUÁL de las causas fue, con importe y antigüedad (founder, 21-sep). Desde el 25-sep sólo
                    // puede ser la venta con dinero en juego, un cobro corriendo o la base del aparato.
                    _state.value = AngelPayPaymentState.Error(
                        paymentAttemptLedger.motivoDeLaBarrera(pendingOrderId, currentPaymentAttemptId),
                        canRetry = false,
                    )
                }
            }
        }
    }

    private fun aplicarSolicitudCerrada() {
        cancelarCierrePorAbandono()
        _socketResultEmitted = true
        solicitudCerradaAntesDeAutorizar = true
        declinacionRetenida = null
        finalPreAutorizacionRetenido = null
        _mensajeDelPos.value = CobroRemotoDelPos.SOLICITUD_CERRADA
        _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.SOLICITUD_CERRADA, canRetry = false)
    }

    /**
     * §3.8 (rechazo MUDO, medido el 17-sep 21:45): la barrera de la libreta rechazó un cobro que mandó el POS —la
     * terminal tiene otro cobro en curso, o no pudo guardar el intento—. Nada capaz de autorizar
     * empezó para ESTA solicitud, pero antes no se decía NADA: la tablet se quedaba «esperando a la terminal» hasta que
     * el servidor retenía la ranura como UNKNOWN.
     *
     * Ahora sale `failed + PRE_AUTHORIZATION` AL INSTANTE y la pantalla lo NOMBRA. 🔴 Lo que lo hace seguro no es la
     * pantalla sino la BANDEJA: `RemotePaymentRequestDao.resolverDesenlaceNegativo` sólo escribe (y [SocketManager]
     * sólo emite) si ningún intento de ESTA solicitud quedó fuera de PREPARANDO/DESCARTADA, descarta en la misma
     * transacción la PREPARANDO propia y re-deriva la evidencia de la libreta. La venta que aparta la terminal no se toca.
     */
    private suspend fun cerrarCobroDelPosNoIniciado() {
        // Lo que aparta el APARATO — nunca ESTE mismo intento (su PREPARANDO la descarta la bandeja al escribir).
        val retencion = paymentAttemptLedger.retencionDelAparato()?.takeUnless { it.attemptId == currentPaymentAttemptId }
        val queLaAparta = retencion?.let {
            AvisoDeCobrosPendientes.importeYAntiguedad(it.amountCents + it.tipCents, it.createdAt, System.currentTimeMillis())
        }
        val paraElPos = if (retencion != null) CobroRemotoDelPos.NO_INICIADO_POR_COBRO_EN_CURSO
            else CobroRemotoDelPos.NO_INICIADO_SIN_DETALLE
        Timber.w(
            "📡 [AngelPay Socket] La barrera rechazó el cobro del POS %s — failed + PRE_AUTHORIZATION (la aparta: %s)",
            _socketRequestId, retencion?.attemptId ?: "sin detalle",
        )
        cancelarCierrePorAbandono()
        declinacionRetenida = null
        finalPreAutorizacionRetenido = null
        emitSocketResultIfSocketSourced(
            status = "failed",
            errorMessage = paraElPos,
            outcomeEvidence = AngelPayOutcomeClassifier.EVIDENCIA_SIN_AUTORIZACION,
        )
        solicitudCerradaAntesDeAutorizar = true
        _mensajeDelPos.value = paraElPos
        _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.noIniciadoEnLaTerminal(queLaAparta), canRetry = false)
    }

    /**
     * 🛑 C.5 — ancla el EFECTIVO o el CRIPTO de un cobro remoto ANTES de registrar nada. Si el cancel del
     * POS ya ganó, no se registra: la terminal no puede cobrar algo que el servidor ya dio por cancelado.
     * Para un cobro iniciado en la terminal no hay nada que anclar y devuelve true.
     */
    private suspend fun puedeArrancarEfectivoOCripto(): Boolean {
        val requestId = _socketRequestId?.takeIf { _paymentSource == CobroRemotoDelPos.FUENTE_SOCKET } ?: return true
        return when (paymentAttemptLedger.iniciarEjecucionNoTarjeta(requestId)) {
            CercaDeSolicitud.LIBRE -> true
            CercaDeSolicitud.CANCELADA_POR_EL_POS -> { aplicarCancelacionDelPos(); false }
            CercaDeSolicitud.CERRADA -> {
                _socketResultEmitted = true
                _mensajeDelPos.value = CobroRemotoDelPos.SOLICITUD_CERRADA
                _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.SOLICITUD_CERRADA, canRetry = false)
                false
            }
        }
    }

    /**
     * Reports every terminal (non-recovered) AngelPay decline to the backend/Crashlytics.
     *
     * These declines never reach our server on their own — the SDK's EMV kernel rejects
     * the card (e.g. E608 "Limite contactless excedido") before any gateway call is made,
     * so without this, the only trace of the incident is what the cashier can screenshot.
     */
    private fun logPaymentDecline(
        source: String,
        sdkCode: String?,
        category: String?,
        sdkMessage: String?,
        displayMessage: String,
    ) {
        observability.logWarning(
            tag = "AngelPayDecline",
            message = "Pago rechazado ($source): ${sdkCode ?: "sin-código"} ${sdkMessage ?: ""}".trim(),
            metadata = mapOf(
                "source" to source,
                "sdkCode" to (sdkCode ?: "unknown"),
                "category" to (category ?: "unknown"),
                "sdkMessage" to (sdkMessage ?: "unknown"),
                "displayMessage" to displayMessage,
                "amount" to (if (contextoDelIntentoDesconocido) "desconocido" else pendingAmount.toPlainString()),
            ),
        )
    }

    /**
     * Expired-session mid-payment recovery — AppErrorCatalog SDK 1.0.10/1.0.13.
     *
     * `ensureAuthenticated()` at [startSdkCardPayment] can't prevent this case: the SDK
     * still reports `isAuthenticated() = true` locally while the server-side session is
     * dead (typical after the terminal sits idle for hours between promoter sales), so
     * the expiry only surfaces in the PaymentResult. It takes TWO shapes ([reason]):
     * `"D308"` (explicit "Sesión Expirada" during the charge) and `"register"` (the
     * pre-charge terminal-registration failure, hardcoded N400 — see
     * [AngelPayErrorMapper.isPreChargeRegisterFailure]). Recovery = logout + full re-auth
     * ([AngelPayAuthRepository.handleAuthExpiry], which re-runs merchant selection and
     * key injection) and ONE relaunch of the exact same request — same
     * `paymentAttemptId`/reference by design, so backend idempotency is preserved.
     *
     * Returns true only when the payment was relaunched; on any other path (no cached
     * request, already retried this attempt, re-auth failed) the caller falls through
     * to the normal error state.
     */
    private suspend fun tryRecoverFromSessionExpiry(reason: String): Boolean {
        val attemptId = currentPaymentAttemptId ?: return false
        if (authExpiryRetriedAttemptId == attemptId) {
            Timber.w("🔐 [AngelPay SDK] Session-expiry shape ($reason) again after re-auth — surfacing error | attemptId=$attemptId")
            return false
        }
        val request = lastSdkLaunchRequest ?: return false
        authExpiryRetriedAttemptId = attemptId
        Timber.w("🔐 [AngelPay SDK] Session expired mid-payment (shape=$reason) — re-authenticating and relaunching once | attemptId=$attemptId")
        _state.value = AngelPayPaymentState.WaitingForResult(message = "Sesión expirada, renovando…")
        val candado = angelPayAuthRepository.candadoDeSesion
        candado.lock()
        try {
            val reauth = angelPayAuthRepository.handleAuthExpiry()
            if (reauth.isFailure) {
                Timber.e(reauth.exceptionOrNull(), "❌ [AngelPay SDK] Re-auth after $reason failed")
                return false
            }
            // Incidente Amaena (2026-07-29): handleAuthExpiry ahora vuelve a la cuenta que
            // estaba activa, pero si aun así la sesión quedó en OTRO merchant (fallback a
            // primaria, cuenta multi-merchant esperando pick manual), relanzar cobraría esa
            // otra afiliación mientras el registro llevaría la seleccionada. No relanzar:
            // el caller cae al estado de error normal y el cajero re-selecciona.
            if (!sessionAlignedWithSelectedMerchant()) {
                Timber.e(
                    "🔐 [AngelPay SDK] Post-expiry re-auth landed on a different merchant than selected — NOT relaunching | attemptId=%s",
                    attemptId,
                )
                return false
            }
            // 🔒 D6: este relanzamiento entra por el seam, sin pasar por la barrera, y el re-login suspendió: si el enlace se perdió,
            // no se relanza y este VM ya no habla en nombre de nadie.
            if (!laIdentidadRemotaSigueIntacta()) {
                Timber.e("🚨 [AngelPay Socket] Sesión renovada, pero el cobro perdió su identidad original (era %s): NO se relanza", solicitudVinculada)
                _socketResultEmitted = true
                return false
            }
            // 🔒 D26 (Codex r1 #1): el relanzamiento no vuelve a reservar. Sólo si el intento conserva el lector y su solicitud no se
            // cerró para ejecución (la terminal ya pudo certificar el cese mientras se renovaba la sesión); si no, el rechazo es final.
            if (!paymentAttemptLedger.relanzaConElLector(attemptId)) {
                Timber.w("🔐 [AngelPay SDK] Sesión renovada, pero el intento ya no tiene el lector o su solicitud se cerró: NO se relanza | attemptId=%s", attemptId)
                return false
            }
            launchSdkRequest(request = request, usedQaTipFallback = lastSdkLaunchUsedTipFallback)
            return true
        } finally {
            candado.unlock()
        }
    }

    /**
     * Incidente Amaena (2026-07-29): el SDK cobra el merchant que SU SESIÓN tenga
     * activo, mientras que el registro lleva [_currentMerchant] — si divergen, el
     * dinero y los libros quedan en afiliaciones distintas (7 pagos, $4,344.50).
     *
     * Fail-closed: selección ausente o inválida, login conocido sin acreditar o merchant
     * vivo distinto nunca permiten cobrar. Un comercio compartido no acredita un login.
     */
    private suspend fun sessionAlignedWithSelectedMerchant(): Boolean {
        val merchant = _currentMerchant.value ?: return false
        if (merchant.processorType != ProcessorType.ANGELPAY) return false
        val targetId = runCatching { merchant.requireAngelpayMerchantId() }.getOrNull() ?: return false
        if (!runCatching { sdkGateway.isAuthenticated() }.getOrDefault(false)) return false
        val authState = angelPayAuthRepository.state.value
        if (authState !is AngelPayAuthState.Authenticated && authState !is AngelPayAuthState.ConfigMismatchBanner) return false
        val cuentaObjetivo = merchant.angelpayUserAccountId
        if (cuentaObjetivo != null && angelPayAuthRepository.getCurrentAngelPayAccountId() != cuentaObjetivo) return false
        // 🔴 T26: se revalida contra la sesión VIVA del SDK, no sólo contra la marca en memoria:
        // una auth ajena que corrió después (recuperación, panel) pudo dejar el SDK en otra
        // cuenta sin tocar `activeAngelPayMerchantId`. Si la marca existe, también debe coincidir.
        val enMemoria = angelPayMerchantRepository.activeAngelPayMerchantId.value
        val enSesionViva = comercioActivoEnSesionViva()
        if (enSesionViva == targetId && (enMemoria == null || enMemoria == targetId)) return true
        Timber.e(
            "❌ [AngelPay] Session merchant (vivo=%s, memoria=%s) != selected merchant (%s) — blocking charge",
            enSesionViva ?: "unknown",
            enMemoria ?: "null",
            targetId,
        )
        observability.logWarning(
            tag = "AngelPaySessionMerchantMismatch",
            message = "Sesión SDK en merchant ${enSesionViva ?: "desconocido"} pero el cajero seleccionó $targetId — cobro bloqueado",
            metadata = mapOf(
                "selectedMerchantAccountId" to (merchant.merchantAccountId ?: "unknown"),
                "selectedAngelpayMerchantId" to targetId.toString(),
                "sessionAngelpayMerchantId" to (enSesionViva?.toString() ?: "unknown"),
                "memoryAngelpayMerchantId" to (enMemoria?.toString() ?: "null"),
                "attemptId" to (currentPaymentAttemptId ?: "none"),
            ),
        )
        return false
    }

    /**
     * hz:2c70dfc6:D2 (N86 de la oficina, 25-nov): con «Método de pago» quieta ~8 min, la auth de [startSdkCardPayment]
     * ya no puede usar la sesión, hace logout + login nuevo, y una cuenta con varios comercios contesta «elige comercio»
     * (la auth queda en [AngelPayAuthState.SelectingMerchant]). Antes el candado de alineación cortaba con «quedó en otro
     * comercio». Aquí se elige otra vez el comercio YA elegido, con el mismo camino de la entrada al cobro
     * ([AngelPayAuthRepository.completeMerchantSelection], que rehace el login si su token venció).
     *
     * Sólo actúa si la sesión pide elegir, el comercio elegido es de AngelPay con id válido, el login nuevo es de la
     * cuenta de ese comercio (nunca otra cuenta: incidente del 29-jul) y esa cuenta lo ofrece. No decide nada: quien decide si
     * se cobra sigue siendo [sessionAlignedWithSelectedMerchant] (y la regla de cuentas), justo después.
     *
     * Un comercio legacy sin cuenta ligada ([MerchantAccount.angelpayUserAccountId] nulo) no se re-elige (Codex r1 #2): el
     * login genérico puede caer en otra cuenta que comparta el comercio, y un comercio compartido no acredita un login.
     *
     * @return true si se INTENTÓ elegir (con éxito o no): desde ahí la regla de cuentas y la config de Avoqado se revisan otra
     *   vez antes de lanzar ([comercioReelegidoSigueCobrable]); false si no aplicaba (el candado da el error de hoy).
     */
    private suspend fun reelegirComercioTrasLoginNuevo(): Boolean {
        val pide = angelPayAuthRepository.state.value as? AngelPayAuthState.SelectingMerchant ?: return false
        val merchant = _currentMerchant.value ?: return false
        if (merchant.processorType != ProcessorType.ANGELPAY) return false
        val targetId = runCatching { merchant.requireAngelpayMerchantId() }.getOrNull() ?: return false
        val cuentaObjetivo = merchant.angelpayUserAccountId
        if (cuentaObjetivo == null) {
            Timber.w("🔶 [AngelPay] El login nuevo pide elegir comercio y el comercio no tiene cuenta ligada: no se elige nada")
            return false
        }
        if (angelPayAuthRepository.getCurrentAngelPayAccountId() != cuentaObjetivo) {
            Timber.w("🔶 [AngelPay] El login nuevo pide elegir comercio pero no es de la cuenta elegida: no se elige nada")
            return false
        }
        if (pide.merchants.none { it.id == targetId }) {
            Timber.w("🔶 [AngelPay] El login nuevo pide elegir comercio y no ofrece el elegido ($targetId): no se elige nada")
            return false
        }
        Timber.i("🔶 [AngelPay] La auth antes de cobrar pidió elegir comercio: vuelvo a elegir el $targetId")
        // Codex r2 #5: una falla fuera del Result (p. ej. Room al guardar el comercio activo) no tumba el cobro: es un fallo más
        // y el candado da el error de hoy, con su final retenido (H.3).
        val elegido = try {
            angelPayAuthRepository.completeMerchantSelection(targetId, pide.temporaryToken)
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (error: Exception) {
            Result.failure(error)
        }
        if (elegido.isFailure) {
            Timber.e(elegido.exceptionOrNull(), "❌ [AngelPay] No se pudo volver a elegir el comercio $targetId antes de cobrar")
            return true
        }
        // Codex r3 (r2 #3): la validación de la config dentro de la selección pudo no poder leer el SDK y dejar «Authenticated».
        // Como origin/main, que en este punto vuelve a validar (la auth de arriba con la sesión ya viva corre la validación de
        // config: un comercio que Avoqado ya quitó termina en AuthError y el candado lo frena). Con la sesión viva y de esta
        // cuenta no rehace el login.
        val revalidada = try {
            angelPayAuthRepository.ensureAuthenticatedAs(cuentaObjetivo)
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (error: Exception) {
            Result.failure(error)
        }
        if (revalidada.isFailure) {
            Timber.e(revalidada.exceptionOrNull(), "❌ [AngelPay] Tras volver a elegir el $targetId no se pudo validar la sesión")
        }
        return true
    }

    /**
     * hz:2c70dfc6:D2: tras volver a elegir el comercio, lo que pudo cambiar mientras tanto. Falla CERRADO:
     *  - la regla de cuentas ya no permite la elegida (Codex r1 #1; «nunca se cobra en una cuenta que la regla excluye»);
     *  - la config recién leída dice que ese comercio sólo está en AngelPay, ya no en Avoqado (Codex r1 #3: el banner deja
     *    cobrar y no distingue el comercio).
     */
    private fun comercioReelegidoSigueCobrable(): Boolean {
        if (!selectorActual().elegidaPermitida) {
            Timber.w("🧭 [AngelPay] Tras volver a elegir el comercio, la regla ya no permite la cuenta elegida: no se cobra")
            return false
        }
        val targetId = _currentMerchant.value?.let { runCatching { it.requireAngelpayMerchantId() }.getOrNull() } ?: return false
        val banner = angelPayAuthRepository.state.value as? AngelPayAuthState.ConfigMismatchBanner
        if (banner != null && targetId in banner.onlyInSdk) {
            Timber.w("🔶 [AngelPay] Tras volver a elegir el comercio $targetId, Avoqado ya no lo tiene: no se cobra")
            return false
        }
        return true
    }

    /** T26: el comercio activo según la sesión VIVA del SDK; null si no se puede saber (fail-closed). */
    private suspend fun comercioActivoEnSesionViva(): Int? = try {
        sdkGateway.getUserMerchants().getOrNull()
            ?.let { list -> list.firstOrNull { it.isActive }?.id ?: list.singleOrNull()?.id }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.w(error, "🔶 [AngelPay] No se pudo leer el comercio de la sesión viva")
        null
    }

    private suspend fun recordCardPayment(result: AngelPayResult.Success) {
        _state.value = AngelPayPaymentState.RecordingPayment()

        // 💰 Money moved (card charged). Recover venue/staff from the most reliable source so this
        // charge is ALWAYS recorded or enqueued — never dropped (cached → auth → secureStorage).
        val venueId = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId()
        val staffId = cachedStaffId ?: authRepository.getStaffId() ?: secureStorage.getStaffId()
        if (venueId == null || staffId == null) {
            _state.value = reportChargedButUnrecordable(
                paymentLabel = "El pago con tarjeta",
                error = IllegalStateException("venue/staff no recuperable tras cobro con tarjeta"),
            )
            return
        }

        // AngelPay doesn't return card details — use OTHER entryMode
        val cardDetails = CardDetails(
            maskedPan = "",
            cardBrand = CardBrand.UNKNOWN,
            entryMode = CardEntryMode.OTHER,
        )

        val merchantAccountId = cuentaParaRegistrar()
        Timber.d("🔶 [AngelPay] Recording card payment | merchantAccountId=$merchantAccountId")

        val paymentContext = PaymentContext.AngelPayPayment(
            venueId = venueId,
            staffId = staffId,
            shiftId = cachedShiftId,
            amount = pendingAmount,
            tip = pendingTip,
            rating = pendingRating,
            merchantAccountId = merchantAccountId,
            deviceSerialNumber = TerminalConfig.serialNumber,
            idempotencyKey = ensurePaymentAttemptId(), // 🛡️ Idempotency key (2026-04-08)
            terminalPaymentRequestId = _socketRequestId, // 📡 POS→TPV arbitration link (null unless socket-sourced)
            cardDetails = cardDetails,
            authorizationCode = result.authorizationCode,
            referenceNumber = result.referenceNumber,
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
            // 📸 Serialized inventory (SIM) proof-of-sale — empty for a normal payment
            isPortabilidad = pendingIsPortabilidad,
            serialNumbers = pendingSerialNumbers,
        )

        // 🔴 NonCancellable: si el proceso muere/la pantalla se abandona a media espera
        // (recordPaymentUseCase reintenta hasta 5 veces con backoff, ~67.5s peor caso),
        // la llamada NO debe abortarse a medio camino — sin esto el cobro puede
        // saltarse la cola offline por completo.
        val folioDelIntento = pendingFolio  // 🧾 P4: congelado antes del POST
        val recordResult = withContext(NonCancellable + Dispatchers.IO) {
            recordPaymentUseCase(
                context = paymentContext,
                cardDetails = cardDetails,
                authorizationNumber = result.authorizationCode,
                referenceNumber = result.referenceNumber,
            )
        }

        val successState = AngelPayPaymentState.Success(
            authCode = result.authorizationCode,
            amount = pendingAmount.toPlainString(),
            tipAmount = if (pendingTip > BigDecimal.ZERO) pendingTip.toPlainString() else null,
            referenceNumber = result.referenceNumber,
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
            isCash = false,
        )

        recordResult.fold(
            onSuccess = { receipt ->
                Timber.i("🔶 [AngelPay] Card payment recorded | receipt=${receipt.receiptUrl}")
                aplicarVeredictoDelRest(paymentContext, cardDetails, receipt, successState, folioDelIntento)
            },
            onFailure = { error ->
                Timber.e(error, "🔶 [AngelPay] Card payment failed to record to backend — enqueueing for sync")
                // 📒 [Libreta] REGISTRO_FALLIDO — the row is the evidence until the queue
                // takes over (handleRecordFailure marks ENTREGADA_A_COLA on enqueue success).
                paymentContext.idempotencyKey?.let { paymentAttemptLedger.markRecordFailed(it, error.message) }
                _state.value = handleRecordFailure("El pago con tarjeta", paymentContext, error)
            },
        )
    }

    private suspend fun recordCardPayment(result: PaymentResult) = recordCardPayment(
        authCode = result.authCode ?: "",
        reference = result.reference ?: "",
        cardBin = result.cardBin,
        // SDK 1.0.21: el país emisor del chip (EMV 5F28). El historial de AngelPay no lo trae: la verificación va sin él.
        issuerCountryCode = result.cardCountryCode,
        // D5: el tipo del BIN que contesta AngelPay («CREDITO»/«DEBITO»). Sin él toda venta salía CREDIT_CARD.
        cardType = result.cardType,
        // D27: los últimos 4 y el modo de lectura que el SDK sí trae (antes se registraba "" / OTHER).
        cardLast4 = result.cardLast4,
        cardEntryMode = result.cardEntryMode,
    )

    /**
     * Registra un cobro con tarjeta ya autorizado.
     *
     * Recibe los tres datos que de verdad usa (autorización, referencia y BIN) en vez del
     * `PaymentResult` completo, porque hay DOS orígenes legítimos: el resultado del SDK y
     * —cuando ese resultado nunca llegó— el historial de AngelPay consultado por
     * [AngelPayChargeVerifier]. El camino de registro tiene que ser el MISMO en los dos: un
     * cobro confirmado por verificación se registra exactamente igual que uno normal.
     */
    private suspend fun recordCardPayment(
        authCode: String,
        reference: String,
        cardBin: String?,
        issuerCountryCode: String? = null,
        cardType: String? = null,
        cardLast4: String? = null,
        cardEntryMode: String? = null,
    ) {
        _state.value = AngelPayPaymentState.RecordingPayment()

        // 💰 Money moved (card charged). Recover venue/staff from the most reliable source so this
        // charge is ALWAYS recorded or enqueued — never dropped (cached → auth → secureStorage).
        val venueId = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId()
        val staffId = cachedStaffId ?: authRepository.getStaffId() ?: secureStorage.getStaffId()
        if (venueId == null || staffId == null) {
            _state.value = reportChargedButUnrecordable(
                paymentLabel = "El pago con tarjeta",
                error = IllegalStateException("venue/staff no recuperable tras cobro con tarjeta"),
            )
            return
        }

        val detectedBrand = cardBin?.let { CardBrand.fromBin(it) } ?: CardBrand.UNKNOWN
        val paisDelEmisor = issuerCountryCode?.trim()?.takeIf { it.isNotEmpty() }
        val cardDetails = CardDetails(
            // D27: lo que AngelPay dice de la tarjeta; sin dato válido queda "" / OTHER como antes.
            maskedPan = TarjetaDeAngelPay.numeroEnmascarado(cardLast4),
            cardBrand = detectedBrand,
            entryMode = TarjetaDeAngelPay.modoDeLectura(cardEntryMode),
            // Sólo evidencia para el clasificador sombra del servidor; `isInternational` no cambia (mismo trato que la PAX).
            issuerCountryCode = paisDelEmisor,
            issuerCountrySource = paisDelEmisor?.let { com.jaac.avoqado_tpv.features.payment.domain.model.IssuerCountrySource.EMV_5F28 },
            // D5: crédito o débito; sin tipo (historial de la verificación) o uno desconocido queda UNKNOWN → CREDIT_CARD como antes.
            cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.fromBlumonType(cardType),
        )

        val merchantAccountId = cuentaParaRegistrar()
        // D5: el tipo del BIN no es dato sensible; sin esta línea no se sabe en el aparato por qué salió crédito o débito.
        Timber.d("🔶 [AngelPay SDK] Recording card payment | merchantAccountId=$merchantAccountId | cardType=$cardType → ${cardDetails.cardNature}")

        val paymentContext = PaymentContext.AngelPayPayment(
            venueId = venueId,
            staffId = staffId,
            shiftId = cachedShiftId,
            amount = pendingAmount,
            tip = pendingTip,
            rating = pendingRating,
            merchantAccountId = merchantAccountId,
            deviceSerialNumber = TerminalConfig.serialNumber,
            idempotencyKey = ensurePaymentAttemptId(),
            terminalPaymentRequestId = _socketRequestId, // 📡 POS→TPV arbitration link (null unless socket-sourced)
            cardDetails = cardDetails,
            authorizationCode = authCode,
            referenceNumber = reference,
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
            // 📸 Serialized inventory (SIM) proof-of-sale — empty for a normal payment
            isPortabilidad = pendingIsPortabilidad,
            serialNumbers = pendingSerialNumbers,
        )

        // 🔴 NonCancellable: si el proceso muere/la pantalla se abandona a media espera
        // (recordPaymentUseCase reintenta hasta 5 veces con backoff, ~67.5s peor caso),
        // la llamada NO debe abortarse a medio camino — sin esto el cobro puede
        // saltarse la cola offline por completo.
        val folioDelIntento = pendingFolio  // 🧾 P4: congelado antes del POST
        val recordResult = withContext(NonCancellable + Dispatchers.IO) {
            recordPaymentUseCase(
                context = paymentContext,
                cardDetails = cardDetails,
                authorizationNumber = authCode,
                referenceNumber = reference,
            )
        }

        val successState = AngelPayPaymentState.Success(
            authCode = authCode,
            amount = pendingAmount.toPlainString(),
            tipAmount = if (pendingTip > BigDecimal.ZERO) pendingTip.toPlainString() else null,
            referenceNumber = reference,
            orderId = pendingOrderId,
            orderNumber = pendingOrderNumber,
            isCash = false,
        )

        recordResult.fold(
            onSuccess = { receipt ->
                Timber.i("🔶 [AngelPay SDK] Card payment recorded | receipt=${receipt.receiptUrl}")
                aplicarVeredictoDelRest(paymentContext, cardDetails, receipt, successState, folioDelIntento)
            },
            onFailure = { error ->
                Timber.e(error, "🔶 [AngelPay SDK] Card payment failed to record to backend — enqueueing for sync")
                // 📒 [Libreta] REGISTRO_FALLIDO — the row is the evidence until the queue
                // takes over (handleRecordFailure marks ENTREGADA_A_COLA on enqueue success).
                paymentContext.idempotencyKey?.let { paymentAttemptLedger.markRecordFailed(it, error.message) }
                _state.value = handleRecordFailure("El pago con tarjeta", paymentContext, error)
            },
        )
    }

    // ── Navigation ───────────────────────────────────────────────────

    /**
     * Navigate backwards through pre-payment states.
     * @return true if navigated back one step, false if at first step (caller should navigate away)
     */
    fun goBackOneStep(): Boolean {
        // ⬅️ El cobro se saltó calificación/propina en la ida (POS con skipReview=true, o venta
        // serializada): no hay wizard al cual retroceder, así que atrás = salir, y
        // `resetPayment()` es lo que le avisa al POS. Acotado a los pasos del wizard: en
        // cualquier otro estado se cae al `when` de abajo, cuyo `else` devuelve false SIN
        // resetear — nunca hay que tirar el estado con un cobro en vuelo.
        // Espejo de Blumon (`if (isSkipReviewFlow) return false` en su back handler).
        val enPasoDelWizard = _state.value is AngelPayPaymentState.CollectingTip ||
            _state.value is AngelPayPaymentState.SelectingMerchant
        if (isSkipReviewFlow && enPasoDelWizard) {
            Timber.d("⬅️ [AngelPay] Back con skipReview → salir directo (no se mostró wizard)")
            resetPayment()
            return false
        }

        val settings = ajustesDelFlujo()  // 🪑 D9: con propina de la mesa, «atrás» nunca lleva a la pantalla de propina
        val amount = pendingAmount.toPlainString()

        when (_state.value) {
            is AngelPayPaymentState.CollectingTip -> {
                // At first step — caller should navigate back
                resetPayment()
                return false
            }
            is AngelPayPaymentState.SelectingMerchant -> {
                if (settings.showTipScreen) {
                    _state.value = AngelPayPaymentState.CollectingTip(
                        amount = amount,
                        rating = pendingRating,
                    )
                    return true
                } else {
                    resetPayment()
                    return false
                }
            }
            else -> return false
        }
    }

    // ── Receipt Sending ─────────────────────────────────────────────

    private val _isSendingReceipt = MutableStateFlow(false)
    val isSendingReceipt: StateFlow<Boolean> = _isSendingReceipt.asStateFlow()

    /** hz:7a1c7b0b:D2: hay un ticket esperando la cuenta o saliendo de la impresora (el botón dice «Imprimiendo…»). */
    private val _isPrinting = MutableStateFlow(false)
    val isPrinting: StateFlow<Boolean> = _isPrinting.asStateFlow()

    private val _sendReceiptMessage = MutableStateFlow<String?>(null)
    val sendReceiptMessage: StateFlow<String?> = _sendReceiptMessage.asStateFlow()

    fun sendReceiptByEmail(email: String?, cliente: Customer? = null) {
        val currentState = _state.value
        if (currentState !is AngelPayPaymentState.Success) {
            _sendReceiptMessage.value = "Error: No hay pago completado"
            return
        }
        val receipt = currentState.receipt ?: run {
            _sendReceiptMessage.value = "Error: No hay ticket disponible"
            return
        }
        val venueId = cachedVenueId ?: return

        if (!_isSendingReceipt.compareAndSet(false, true)) return // dos toques seguidos mandan un solo ticket
        viewModelScope.launch {
            try {
                val request = SendReceiptRequest(recipientEmail = email, recipientCustomerId = cliente?.id.takeIf { email == null })
                val response = paymentApiService.sendReceipt(
                    venueId = venueId,
                    paymentId = receipt.paymentId,
                    request = request,
                )
                if (response.isSuccessful && response.body()?.success == true) {
                    _sendReceiptMessage.value = if (email != null) "✓ Ticket enviado a $email" else "✓ Ticket enviado al correo de ${cliente?.displayName}"
                } else {
                    _sendReceiptMessage.value = response.body()?.message ?: "No se pudo enviar el ticket. Revisa el correo o intenta más tarde."
                }
            } catch (e: Exception) {
                _sendReceiptMessage.value = "No pudimos confirmar el envío. Revisa el internet y, si no llegó, mándalo otra vez."
            } finally {
                _isSendingReceipt.value = false
            }
        }
    }

    fun sendReceiptByWhatsApp(phone: String?, cliente: Customer? = null) {
        val currentState = _state.value
        if (currentState !is AngelPayPaymentState.Success) {
            _sendReceiptMessage.value = "Error: No hay pago completado"
            return
        }
        val receipt = currentState.receipt ?: run {
            _sendReceiptMessage.value = "Error: No hay ticket disponible"
            return
        }
        val venueId = cachedVenueId ?: return

        if (!_isSendingReceipt.compareAndSet(false, true)) return // dos toques seguidos mandan un solo ticket
        viewModelScope.launch {
            try {
                val request = SendWhatsAppReceiptRequest(recipientPhone = phone, recipientCustomerId = cliente?.id.takeIf { phone == null })
                val response = paymentApiService.sendReceiptWhatsApp(
                    venueId = venueId,
                    paymentId = receipt.paymentId,
                    request = request,
                )
                if (response.isSuccessful && response.body()?.success == true) {
                    _sendReceiptMessage.value = "✓ Ticket enviado por WhatsApp"
                } else {
                    _sendReceiptMessage.value = response.body()?.message ?: "No se pudo enviar el ticket. Revisa el número o intenta más tarde."
                }
            } catch (e: Exception) {
                _sendReceiptMessage.value = "No pudimos confirmar el envío. Revisa el internet y, si no llegó, mándalo otra vez."
            } finally {
                _isSendingReceipt.value = false
            }
        }
    }

    fun clearSendReceiptMessage() {
        _sendReceiptMessage.value = null
    }

    // ── Printing ─────────────────────────────────────────────────────

    /**
     * Imprime el ticket de PAGO RECHAZADO. Nunca lanza.
     *
     * 🔴 El invariante: esta función se llama desde la rama que YA va a terminar en Error, y
     * NO puede cambiar ese desenlace. Si la impresora está ausente, sin papel o falla, el
     * cajero tiene que seguir viendo el motivo del rechazo en pantalla — que es lo que de
     * verdad necesita para pedir otra forma de pago. Un fallo de papel no puede disfrazarse
     * de otra cosa ni tumbar el flujo. Por eso: `runCatching`, log, y seguir.
     *
     * Sólo aplica al riel Nexgo/AngelPay. En PAX el rechazo vive dentro de la máquina de
     * estados EMV y se atenderá aparte — ahí el archivo tiene la advertencia de que 8
     * funcionalidades comparten el mismo flujo.
     */
    /** Sólo la Nexgo imprime el ticket de rechazo. Variable para que las pruebas (sabor sandbox = PAX) lo puedan ejercitar. */
    @VisibleForTesting internal var ticketsDeRechazoEnEsteAparato: Boolean = !BuildConfig.ENABLE_PAX_SDK

    private fun imprimirTicketDeRechazo(motivo: String?, codigoSdk: String?) {
        if (!ticketsDeRechazoEnEsteAparato) return
        if (!canPrintReceipt) {
            Timber.i("🔶 [AngelPay] Ticket de rechazo omitido: la terminal no tiene impresora")
            return
        }
        // 🔴 D2 (Codex r3): sin el contexto del intento no se sabe cuánto se intentó: la línea se omite, nunca «$0.00».
        val importe = pendingAmount.takeUnless { contextoDelIntentoDesconocido }
        // Como el recibo: sale aunque la cajera deje la pantalla mientras espera la impresora (hz:a5bfc2b4:D1).
        viewModelScope.launch { withContext(NonCancellable + Dispatchers.IO) {
            runCatching {
                val venueZone = com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)
                val ticket = angelPayTicketBuilder.buildDeclineTicket(
                    amount = importe,
                    reason = motivo,
                    sdkCode = codigoSdk,
                    venueName = secureStorage.getVenueName(),
                    staffName = secureStorage.getStaffName(),
                    venueTimeZone = java.util.TimeZone.getTimeZone(venueZone),
                )
                // Igual que la impresión de recibo: el SDK 1.0.16 DEVUELVE `Result` en vez
                // de lanzar, así que hay que abrirlo o un fallo pasa por éxito.
                sdkGateway.printTicket(ticket).getOrThrow()
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                // Se registra y se sigue. El cajero ya está viendo el motivo en pantalla.
                Timber.w(it, "🔶 [AngelPay] No se pudo imprimir el ticket de rechazo")
            }.onSuccess {
                Timber.i("🖨️ [AngelPay] Ticket de rechazo impreso")
            }
        } }
    }

    /**
     * hz:7a1c7b0b:D2: el ticket sobrevive a «Nuevo Pago» (cerrar la pantalla cancela [viewModelScope] y antes se perdía mientras
     * esperaba la cuenta). [NonCancellable] no lo salva de que muera la app: el ticket se reimprime desde «Pagos».
     */
    private fun imprimirAunqueSalga(bloque: suspend () -> Unit) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                try { bloque() } finally { _isPrinting.value = false }
            }
        }
    }

    /** D6 y D2: el fallo se dice en la pantalla que esté puesta; si la cajera ya salió, se aclara que es del cobro anterior. */
    private fun avisarQueNoSalio(error: Throwable, referencia: String?) {
        // Por referencia y no con ===, porque el recibo puede llegar mientras imprime (copia del mismo éxito).
        val actual = _state.value as? AngelPayPaymentState.Success
        val sigueAhi = viewModelScope.isActive && actual != null && actual.referenceNumber == referencia
        avisarEnPantalla(
            if (sigueAhi) avisoDeImpresion(error) else "No salió el ticket del cobro anterior. Imprímelo después desde «Pagos».",
        )
    }

    /** El éxito de ESA venta en efectivo, si es el que está a la vista. Por referencia y no con ===: su ticket puede llegar en cualquier momento. */
    private fun exitoALaVista(referencia: String?) =
        (_state.value as? AngelPayPaymentState.Success)?.takeIf { it.isCash && it.referenceNumber == referencia }

    /**
     * hz:6e9bf65f:D17 y hz:23711749:D2: el ticket de la venta guardada, para la pantalla y para el papel, que así nunca se contradicen. El que
     * ya tiene el éxito manda sobre volver a leer la cola; si apenas consta que subió limpia, se lo pone al éxito que siga a la vista, y sólo
     * si es el de ESA venta. null mientras no conste.
     */
    private suspend fun ticketSiYaSeRegistro(venta: VentaLocal, exito: AngelPayPaymentState.Success, fila: EstadoEnCola? = null): PaymentReceipt? {
        val referencia = referenciaDeEfectivo(venta.llave)
        if (exito.referenceNumber != referencia) return null
        (exitoALaVista(referencia) ?: exito).receipt?.let { return it }
        val propina = propinaEnCentavos(exito)
        val recibo = (if (fila != null) ImpresoraDeVentaGuardada.reciboDeLaFila(paymentQueueRepository, fila, venta, propina)
        else ImpresoraDeVentaGuardada.reciboSiYaSeRegistro(paymentQueueRepository, venta, propina)) ?: return null
        _state.update { actual ->
            if (actual is AngelPayPaymentState.Success && actual.isCash && actual.receipt == null && actual.referenceNumber == referencia) {
                actual.copy(receipt = recibo, pendingSyncMessage = null)
            } else actual
        }
        return recibo
    }

    private fun propinaEnCentavos(exito: AngelPayPaymentState.Success) =
        exito.tipAmount?.toBigDecimal()?.movePointRight(2)?.intValueExact() ?: 0

    fun printReceipt(receipt: PaymentReceipt?) {
        if (!_isPrinting.compareAndSet(false, true)) return
        val venta = ventaLocal
        val exito = _state.value as? AngelPayPaymentState.Success
        // D50: de qué NEGOCIO es este cobro; sin él, el ticket sale sin razón social ni RFC.
        val negocioDelCobro = cachedVenueId
        // D15: de qué CUENTA es este cobro (null en Pago rápido): sus renglones van en el ticket de la Nexgo.
        val cuentaDelCobro = exito?.orderId
        // D2: se toma antes de esperar la cuenta; después, «Nuevo Pago» ya pudo borrarlo. Pago rápido: el número lo pone el SERVIDOR.
        val folioDelCobro = pendingOrderNumber ?: receipt?.orderNumber
        imprimirAunqueSalga {
            if (venta != null && exito?.isCash == true) {
                if (!canPrintReceipt) {
                    if (ventaLocal === venta && exitoALaVista(exito.referenceNumber) != null) _sendReceiptMessage.value = "Esta terminal no tiene impresora"
                    return@imprimirAunqueSalga
                }
                impresoraDeVentaGuardada.imprimir(venta, propinaEnCentavos(exito), ticketSiYaSeRegistro(venta, exito))
                    .onFailure { avisarQueNoSalio(it, exito.referenceNumber) }
                return@imprimirAunqueSalga
            }
            if (receipt == null) {
                Timber.w("🔶 [AngelPay] No receipt to print")
                return@imprimirAunqueSalga
            }
            if (!canPrintReceipt) {
                Timber.i("🔶 [AngelPay] Print skipped: printer not available on this terminal")
                _sendReceiptMessage.value = "Esta terminal no tiene impresora"
                return@imprimirAunqueSalga
            }
            val state = _state.value as? AngelPayPaymentState.Success
            val authCode = state?.authCode.orEmpty()
            val referenceNumber = state?.referenceNumber
            val venueName = secureStorage.getVenueName()
            val staffName = secureStorage.getStaffName()
            withContext(Dispatchers.IO) {
                try {
                    if (BuildConfig.ENABLE_PAX_SDK) {
                        // PAX/Blumon path — keeps existing PrinterManager
                        // behavior so PAX flavors are byte-for-byte unchanged.
                        printerManager.printReceipt(
                            receiptUrl = receipt.receiptUrl,
                            amount = receipt.baseAmount.toPlainString(),
                            authCode = authCode,
                            tipAmount = receipt.tipAmount.toPlainString(),
                            referenceNumber = referenceNumber,
                            venueName = venueName,
                            staffName = staffName,
                            orderNumber = folioDelCobro,
                            autofacturaAvailable = receipt.autofacturaAvailable,
                        )
                    } else {
                        // Nexgo path — print through the AngelPay SDK
                        // (manual §12). Same ticket builder used elsewhere
                        // (e.g. PaymentTransactionsScreen) so the receipt
                        // layout stays consistent across entry points.
                        //
                        // Pulls the same fiscal + venue metadata that the
                        // PAX printer uses (venue legal name, RFC,
                        // address, timezone for date/time stamp, app
                        // version), matching the look of the PAX receipt
                        // within the constraints of the AngelPay SDK 1.0.8
                        // print primitives (no QR/bitmap support yet —
                        // receipt URL surfaces as text instead).
                        val venueZone = com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)
                        val fiscal = secureStorage.datosFiscalesDelTicket(negocioDelCobro) // D50: sólo los del negocio del cobro
                        val cuenta = cuentaParaElTicket(cuentaDelCobro, negocioDelCobro) // D15
                        val ticket = angelPayTicketBuilder.buildPaymentTicket(
                            amount = receipt.baseAmount,
                            tipAmount = receipt.tipAmount,
                            authCode = authCode,
                            referenceNumber = referenceNumber,
                            venueName = venueName,
                            venueLegalName = fiscal.legalName,
                            venueRfc = fiscal.rfc,
                            venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                            venueAddress = secureStorage.getVenueAddress(),
                            venueCity = secureStorage.getVenueCity(),
                            venueState = secureStorage.getVenueState(),
                            venueZipCode = secureStorage.getVenueZipCode(),
                            venueTimeZone = java.util.TimeZone.getTimeZone(venueZone),
                            staffName = staffName,
                            orderNumber = folioDelCobro,
                            receiptUrl = receipt.receiptUrl,
                            appVersionName = BuildConfig.VERSION_NAME,
                            autofacturaAvailable = receipt.autofacturaAvailable,
                            orderItems = cuenta?.items,
                            discountAmount = cuenta?.discountAmount ?: BigDecimal.ZERO,
                            descuentos = receipt.descuentos, // hz:eee2741e:D3: con su nombre
                            serviceChargeAmount = receipt.cargo ?: BigDecimal.ZERO,
                            isCash = state?.isCash == true,
                            textosDelPie = secureStorage.textosDelPie(negocioDelCobro), // hz:41d22374:D2, como los fiscales
                        )
                        // 🖨️ A6 (SDK 1.0.16): `printTicket` RETURNS `kotlin.Result`
                        // instead of throwing (javap: `printTicket-IoAF18A`).
                        // Discarding it meant a FAILED print fell straight through
                        // to the "printed successfully" log below. Rethrow the SDK's
                        // real error so the catch — and the log — tell the truth.
                        sdkGateway.printTicket(ticket)
                            .getOrElse { err ->
                                // `getOrThrow()` would rethrow a raw Throwable, which
                                // the `catch (e: Exception)` below would NOT catch.
                                throw (err as? Exception)
                                    ?: IllegalStateException(
                                        "Fallo de impresión AngelPay: ${err.message}",
                                        err,
                                    )
                            }
                    }
                    Timber.i("🔶 [AngelPay] Receipt printed successfully")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    Timber.e(e, "🔶 [AngelPay] Failed to print receipt")
                    avisarQueNoSalio(e, referenceNumber)
                }
            }
        }
    }

    /**
     * D15 (hz:5fad4f26:D15): la cuenta cobrada, para que el ticket de la Nexgo lleve sus productos, extras, notas y descuento
     * con los precios guardados en el SERVIDOR (lo mismo que la PAX lee en `loadOrderData`). Nunca toca el cobro: si no hay
     * cuenta (Pago rápido), el SERVIDOR no contesta (franja «sin servidor») o tarda más de [TOPE_CUENTA_DEL_TICKET_MS], el
     * ticket sale como antes, con sus importes. Si la cuenta trae un pago parcial, `TotalesDelCobro` no desglosa el descuento.
     */
    private suspend fun cuentaParaElTicket(orderId: String?, venueId: String?): com.jaac.avoqado_tpv.features.ordering.domain.Order? {
        val repo = orderRepository ?: return null
        if (orderId.isNullOrBlank() || venueId.isNullOrBlank()) return null
        if (connectionStateManager.servidorMudo()) {
            Timber.i("🖨️ [AngelPay] D15: sin servidor; el ticket sale sin los renglones de la cuenta")
            return null
        }
        val cuenta = withTimeoutOrNull(TOPE_CUENTA_DEL_TICKET_MS) { repo.getOrder(venueId, orderId).getOrNull() }
            ?.takeIf { it.id == orderId }
        Timber.i("🖨️ [AngelPay] D15: renglones de la cuenta para el ticket=${cuenta?.items?.size ?: "sin cuenta"}")
        return cuenta
    }

    /**
     * hz:20bf198f:D8: de quién es ESTE cobro, para no volver a escribir su correo o su teléfono al mandar el ticket. Lo contesta el SERVIDOR,
     * que sabe si la cuenta se dividió. null = no se sabe, no hay red o tardó: se escribe a mano, como antes. Nadie lo espera: el recibo ya
     * está en la pantalla.
     */
    suspend fun clienteDelCobro(paymentId: String?): Customer? {
        val venueId = cachedVenueId ?: return null
        if (paymentId.isNullOrBlank() || isSerializedSale || connectionStateManager.servidorMudo()) return null
        return withTimeoutOrNull(TOPE_CUENTA_DEL_TICKET_MS) {
            try {
                paymentApiService.getPaymentCustomer(venueId, paymentId).body()?.customer?.toCustomer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("✉️ [AngelPay] D8: sin saber de quién es el cobro (%s); se escribe a mano", e.javaClass.simpleName)
                null
            }
        }
    }

    // ── Crypto (B4Bit) ────────────────────────────────────────────────
    //
    // Hardware-agnostic flow — same backend as PAX/Blumon. The customer scans a
    // QR generated by B4Bit and pays with their crypto wallet. The TPV waits for
    // a Socket.IO event from the backend (which receives a webhook from B4Bit).
    //
    // Flow:
    //   SelectingMerchant → [tap "Cripto"] → processCryptoPayment()
    //     → GeneratingCryptoQR (loading) → backend returns paymentUrl
    //     → AwaitingCryptoPayment (showing QR) → Socket.IO confirms
    //     → Success
    //
    // Server already validates the $20 MXN minimum; the TPV also blocks tap below
    // that in MerchantSelectionContent for instant feedback.

    /**
     * Initiate a B4Bit crypto payment. Caller must be in SelectingMerchant state.
     */
    fun processCryptoPayment(totalAmount: String) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        if (turnoSinConfirmar && !connectionStateManager.isFullyConnected()) return bloquearPorTurnoSinConfirmar() // con red, abajo pregunta por la caja
        authorizationWasLaunched = true // Prevent stale card proof from crossing payment methods.
        confirmedNegativeOutcome = false
        confirmedNegativeEvidence = null
        Timber.d("🪙 [AngelPay Crypto] Processing crypto payment: \$$totalAmount")

        // 🛡️ Reuse the existing idempotency key if one was generated earlier in
        // this attempt (e.g. user picked card, errored, then switched to crypto).
        ensurePaymentAttemptId()

        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentContext(
            processor = "B4BIT",
            method = "CRYPTO",
            merchantId = _currentMerchant.value?.merchantAccountId,
            amount = totalAmount,
            orderId = pendingOrderId,
            attemptId = currentPaymentAttemptId,
        )

        viewModelScope.launch {
            try {
                // 🛑 C.5: mismo ancla que el efectivo — el QR del cliente es dinero en camino.
                if (!puedeArrancarEfectivoOCripto()) return@launch
                val currentState = _state.value as? AngelPayPaymentState.SelectingMerchant
                    ?: throw IllegalStateException("Invalid state for crypto payment: ${_state.value}")

                val venueId = authRepository.getVenueId()
                val staffId = authRepository.getStaffId()
                if (venueId.isNullOrBlank() || staffId.isNullOrBlank()) {
                    _state.value = AngelPayPaymentState.Error(
                        message = "Tu sesión expiró.\n\nPor favor inicia sesión de nuevo.",
                        canRetry = false,
                    )
                    return@launch
                }

                // Validate shift is open (mirrors initPayment validation) —
                // skipped when venue has shifts disabled.
                val shiftsEnabled = tpvSettingsRepository.getCurrentSettings().enableShifts
                if (shiftsEnabled) {
                    val shift = withContext(Dispatchers.IO) { shiftRepository.getCurrentShift(venueId) }.getOrNull()
                    if (shift == null) {
                        _state.value = AngelPayPaymentState.Error(
                            message = "Debes abrir la caja antes de cobrar",
                            canRetry = false,
                            showOpenShiftButton = true,
                        )
                        return@launch
                    }
                    if (!shift.sinConfirmar) turnoSinConfirmar = false // hz:4c6cc82a:D20: ya contestó por la caja; la tarjeta de esta venta no vuelve a preguntar
                }

                // Transition to GeneratingCryptoQR (loading)
                _state.value = AngelPayPaymentState.GeneratingCryptoQR(
                    subtotal = currentState.subtotal,
                    tipAmount = currentState.tipAmount,
                    totalAmount = currentState.totalAmount,
                    rating = currentState.rating,
                )

                // Convert MXN strings to centavos (server expects cents as Int)
                val amountCentavos = (BigDecimal(currentState.subtotal.replace(",", "")) * BigDecimal(100))
                    .toInt()
                val tipCentavos = currentState.tipAmount.replace(",", "").let { tip ->
                    if (tip.isBlank() || tip == "0") 0
                    else (BigDecimal(tip) * BigDecimal(100)).toInt()
                }

                val deviceSerial = secureStorage.getSerialNumber() ?: "UNKNOWN"

                val request = CryptoPaymentRequest(
                    amount = amountCentavos,
                    tip = if (tipCentavos > 0) tipCentavos else null,
                    staffId = staffId,
                    orderId = pendingOrderId,
                    orderNumber = pendingOrderNumber,
                    deviceSerialNumber = deviceSerial,
                )

                Timber.d("🪙 [AngelPay Crypto] Calling backend: amount=$amountCentavos centavos, tip=$tipCentavos")
                val cryptoKey = currentCryptoOperationKey ?: com.jaac.avoqado_tpv.core.util.CuidV1.next().also { currentCryptoOperationKey = it }
                val cryptoData = shiftRepository.iniciarCriptoDurable(venueId, request.copy(idempotencyKey = cryptoKey),
                    terminalRequestId = _socketRequestId)

                Timber.i("✅ [AngelPay Crypto] B4Bit order created: requestId=${cryptoData.requestId}")

                currentCryptoRequestId = cryptoData.requestId

                _state.value = AngelPayPaymentState.AwaitingCryptoPayment(
                    requestId = cryptoData.requestId,
                    paymentId = cryptoData.paymentId,
                    paymentUrl = cryptoData.paymentUrl,
                    subtotal = currentState.subtotal,
                    tipAmount = currentState.tipAmount,
                    totalAmount = currentState.totalAmount,
                    rating = currentState.rating,
                    expiresAt = cryptoData.expiresAt,
                    expiresInSeconds = cryptoData.expiresInSeconds,
                    cryptoAddress = cryptoData.cryptoAddress,
                    cryptoSymbol = cryptoData.cryptoSymbol,
                )
            } catch (e: Exception) {
                Timber.e(e, "❌ [AngelPay Crypto] Failed to start crypto payment")
                _state.value = AngelPayPaymentState.Error(
                    message = "Error procesando pago crypto:\n\n${e.message ?: "Error desconocido"}",
                    canRetry = true,
                )
            }
        }
    }

    /**
     * Cancel a pending crypto payment (user-initiated or timeout).
     * Best-effort backend notification; clears state and returns to SelectingMerchant.
     */
    fun cancelCryptoPayment(reason: String? = null) {
        Timber.i("🪙 [AngelPay Crypto] Cancelling: ${currentCryptoRequestId ?: "no request ID"}")

        val currentState = _state.value
        if (currentState !is AngelPayPaymentState.AwaitingCryptoPayment &&
            currentState !is AngelPayPaymentState.GeneratingCryptoQR
        ) {
            Timber.w("🪙 [AngelPay Crypto] Cannot cancel — not in crypto state: $currentState")
            return
        }

        viewModelScope.launch {
            try {
                currentCryptoRequestId?.let { requestId ->
                    val venueId = authRepository.getVenueId() ?: return@let
                    val cancelRequest = CancelCryptoPaymentRequest(
                        requestId = requestId,
                        reason = reason ?: "User cancelled",
                    )
                    apiService.cancelCryptoPayment(venueId, cancelRequest)
                }
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [AngelPay Crypto] Cancel notification failed (proceeding anyway)")
            }

            currentCryptoRequestId = null

            // Restore SelectingMerchant with previous values
            val (subtotal, tipAmount, totalAmount, rating) = when (currentState) {
                is AngelPayPaymentState.AwaitingCryptoPayment -> Quad(
                    currentState.subtotal, currentState.tipAmount, currentState.totalAmount, currentState.rating,
                )
                is AngelPayPaymentState.GeneratingCryptoQR -> Quad(
                    currentState.subtotal, currentState.tipAmount, currentState.totalAmount, currentState.rating,
                )
                else -> Quad("0", "0", "0", null) // unreachable
            }

            _state.value = AngelPayPaymentState.SelectingMerchant(
                subtotal = subtotal,
                tipAmount = tipAmount,
                totalAmount = totalAmount,
                rating = rating,
                motivoSinTarjeta = motivoSinTarjeta(),
            )
        }
    }

    fun handleCryptoTimeout() {
        Timber.w("🪙 [AngelPay Crypto] Payment timed out")
        cancelCryptoPayment(reason = "Timeout - customer did not pay")
        _state.value = AngelPayPaymentState.Error(
            message = "El tiempo de pago expiró.\n\nEl cliente no completó el pago crypto a tiempo.",
            canRetry = true,
        )
    }

    private fun handleCryptoPaymentConfirmed(event: SocketEvent.CryptoPaymentConfirmed) {
        viewModelScope.launch(kotlinx.coroutines.NonCancellable) {
            runCatching {
                event.paymentId?.let { shiftRepository.anotarAvisoCripto(event.venueId, it, event.requestId) }
                // Conciliación durable de esta solicitud; no cambia la identidad del gesto en pantalla.
                shiftRepository.consultarCriptoPorSolicitud(event.venueId, event.requestId)
            }.onFailure { Timber.w(it, "El resultado cripto sigue pendiente de conciliación") }
        }
        if (currentCryptoRequestId != event.requestId) {
            Timber.d("🪙 [AngelPay Crypto] Ignoring confirmation for different request: ${event.requestId}")
            return
        }
        val currentState = _state.value
        if (currentState !is AngelPayPaymentState.AwaitingCryptoPayment) {
            Timber.w("🪙 [AngelPay Crypto] Confirmation arrived but state=$currentState")
            return
        }

        Timber.i("🪙 [AngelPay Crypto] Confirmed: txHash=${event.txHash}")

        // Build receipt from currentState (source of truth for user intent — see PaymentViewModel
        // for the rationale on the subtotal/tip split).
        val subtotalBd = currentState.subtotal.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val tipBd = currentState.tipAmount.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val receipt = PaymentReceipt(
            paymentId = event.paymentId,
            receiptUrl = event.receiptUrl ?: "",
            accessKey = event.receiptAccessKey ?: "",
            amount = subtotalBd,
            tipAmount = tipBd,
        )

        _state.value = AngelPayPaymentState.Success(
            authCode = event.txHash ?: "CRYPTO-CONFIRMED",
            amount = currentState.totalAmount,
            tipAmount = currentState.tipAmount,
            receipt = receipt,
            referenceNumber = event.requestId,
            orderId = event.orderId,
            orderNumber = event.orderNumber,
            isCash = false,
        )
        // 📡 POS→TPV: report crypto success to the caller (no-op unless socket-sourced).
        emitSocketResultIfSocketSourced(
            status = "success",
            paymentId = receipt.paymentId,
            transactionId = receipt.paymentId,
            receiptUrl = receipt.receiptUrl.ifBlank { null },
            receiptAccessKey = receipt.accessKey.ifBlank { null },
        )

        currentCryptoRequestId = null
    }

    private fun handleCryptoPaymentFailed(event: SocketEvent.CryptoPaymentFailed) {
        viewModelScope.launch(kotlinx.coroutines.NonCancellable) {
            runCatching {
                event.paymentId?.let { shiftRepository.anotarAvisoCripto(event.venueId, it, event.requestId) }
                // Conciliación durable de esta solicitud; no cambia la identidad del gesto en pantalla.
                shiftRepository.consultarCriptoPorSolicitud(event.venueId, event.requestId)
            }.onFailure { Timber.w(it, "El resultado cripto sigue pendiente de conciliación") }
        }
        if (currentCryptoRequestId != event.requestId) {
            Timber.d("🪙 [AngelPay Crypto] Ignoring failure for different request: ${event.requestId}")
            return
        }
        if (_state.value !is AngelPayPaymentState.AwaitingCryptoPayment) {
            Timber.w("🪙 [AngelPay Crypto] Failure arrived but state=${_state.value}")
            return
        }

        val message = when (event.status) {
            "EX" -> "El tiempo de pago expiró.\n\nEl cliente no completó el pago a tiempo."
            "OC" -> "Monto insuficiente.\n\nEl cliente envió menos de lo requerido."
            else -> "Pago crypto no completado.\n\n${event.reason}"
        }
        _state.value = AngelPayPaymentState.Error(message = message, canRetry = true)
        currentCryptoRequestId = null
    }

    // Tiny inline tuple to keep cancelCryptoPayment readable.
    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    // ── Retry ────────────────────────────────────────────────────────

    /**
     * "Reintentar" after an [AngelPayPaymentState.Error]. Returns to the
     * **payment-method step** ("Método de Pago") — NEVER back to rating/tip —
     * keeping the amount/tip/rating already captured AND the merchant already
     * selected. The cashier re-taps Tarjeta/Efectivo/Cripto (1 tap), or
     * switches merchant first if THEY choose to. We never auto-switch the
     * merchant on retry (user decision 2026-05-30): in multi-merchant a decline
     * on one comercio is a common reason to retry on another, but that's the
     * cashier's call, not ours.
     *
     * Idempotency: `currentPaymentAttemptId` is intentionally NOT cleared here,
     * so re-tapping Tarjeta reuses the same key (`ensurePaymentAttemptId()`) —
     * a missed processor approval de-dupes and the webhook's integratorReference
     * still matches the eventual Payment.
     *
     * The "charge approved but backend record failed" case is `canRetry = false`
     * (see [backendRecordFailureState]) → the button is hidden, so this is never
     * reached for it.
     *
     * (User feedback 2026-05-30: AngelPay retry bounced the cashier all the way
     * back to rating/tip. Blumon retry was already correct.)
     */
    fun retryAfterError() {
        // 🛑 C.5: el POS canceló este cobro y la terminal lo aceptó. Reintentar aquí cobraría algo que el
        // servidor ya dio por cancelado (la cerca de la libreta lo impediría igual; esto lo DICE).
        if (cobroCanceladoPorElPos) {
            Timber.w("🔁 [AngelPay] Reintento BLOQUEADO: el POS canceló este cobro")
            _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.CANCELADO_POR_EL_POS, canRetry = false)
            return
        }
        // 🛑 H.3: si el desenlace final de esta solicitud ya salió, la terminal no la vuelve a ejecutar.
        if (_paymentSource == CobroRemotoDelPos.FUENTE_SOCKET && _socketRequestId != null && _socketResultEmitted) {
            Timber.w("🔁 [AngelPay] Reintento BLOQUEADO: el desenlace de esta solicitud ya salió")
            _state.value = AngelPayPaymentState.Error(CobroRemotoDelPos.SOLICITUD_CERRADA, canRetry = false)
            return
        }
        // 🔴 T26 / H.3: el reloj de abandono ya le mandó al POS «failed + PRE_AUTHORIZATION» de esta
        // solicitud; cobrarla aquí movería dinero sobre una fila que el servidor cerró como «no se cobró».
        if (solicitudCerradaAntesDeAutorizar && _paymentSource == "SOCKET") {
            Timber.w("🔁 [AngelPay] Reintento BLOQUEADO: el POS ya fue avisado de que esta solicitud no se cobró")
            return
        }
        // 🔴 Mientras no se sepa si el primer cobro pasó, volver a cobrar es exactamente el
        // daño que [AngelPayPaymentState.ResultadoIncierto] existe para evitar. La pantalla
        // ya no ofrece este botón ahí; esta guarda cubre cualquier otro camino que lo llame.
        if (_state.value is AngelPayPaymentState.ResultadoIncierto ||
            (authorizationWasLaunched && !confirmedNegativeOutcome && _state.value is AngelPayPaymentState.Error)) {
            Timber.w("🔁 [AngelPay] Reintento BLOQUEADO: el desenlace del cobro anterior sigue sin verificarse")
            return
        }
        // A deliberate retry after a definitive refusal is a NEW processor attempt.
        currentPaymentAttemptId = null
        intentoLanzadoAlSdk = null   // 🔴 D2: el intento rechazado ya no es dueño de ningún resultado
        contextoDelIntentoDesconocido = false
        ledgerOpenedAttemptId = null
        consumedResultAttemptId = null
        linkAutorizado = null
        decisionQueResolvioLaPantalla = null
        // El cajero retomó: el reloj de abandono ya no debe cerrarle la fila al POS.
        cancelarCierrePorAbandono()
        // T26 / H.3: un intento nuevo — si vuelve a fallar antes de autorizar, retendrá su propio final.
        finalPreAutorizacionRetenido = null
        // …y el rechazo del intento anterior deja de estar retenido: este intento traerá su propio desenlace.
        declinacionRetenida = null
        _mensajeDelPos.value = null
        if (pendingAmount > BigDecimal.ZERO) {
            Timber.i("🔁 [AngelPay] Retry → payment-method step (merchant unchanged)")
            // 🧭 D3: navigateToStep vuelve a consultar las reglas con el mismo total (también tras recrearse la pantalla, que
            // nace sin reglas: la fila restaura importe y propina).
            navigateToStep(PrePaymentNextStep.SELECT_MERCHANT, pendingAmount.toPlainString())
        } else {
            Timber.w("🔁 [AngelPay] Retry with no cached context → full reset")
            // Task 10 (hermano de la liberación): el reset completo deja `Idle`, que con monto es el cargando de «preparando
            // el cobro» y no se vuelve a arrancar solo — la pantalla SALE como con «Regresar». Llega aquí un cobro LOCAL con un
            // error de validación previo a fijar el monto (el del POS ya emitió su `failed` y la guarda H.3 corta antes).
            val desde = _state.value
            resetPayment()
            pedirSalidaSiSeReinicio(desde = desde, motivo = "reintento sin contexto")
        }
    }

    // ── POS→TPV socket result ─────────────────────────────────────────

    /**
     * 📡 Report the terminal outcome of a SOCKET-initiated charge to the caller (POS long-poll)
     * via [SocketManager.emitTerminalPaymentResult]. No-op for device-initiated charges (guard:
     * [_paymentSource] == "SOCKET"). cardDetails is always null: AngelPay does not return a
     * reliable maskedPan/brand. Mirrors the Blumon PaymentViewModel.
     *
     * ⚠️ De-duped via [_socketResultEmitted] — NOT by nulling [_socketRequestId]. The request id
     * must SURVIVE the emit because it is also the arbitration link threaded into the recorded
     * payment (terminalPaymentRequestId). Nulling it here silently broke retry-after-decline:
     * decline emits "failed" → cashier retries ON THE TERMINAL → card APPROVED → the recorded
     * payment carried a null link → the server could never reconcile the FAILED row to COMPLETED
     * and the 🚨 "money moved despite close" alert never fired. One emit per request, but the link
     * lives until [resetPayment].
     */
    private fun emitSocketResultIfSocketSourced(
        status: String,
        paymentId: String? = null,
        transactionId: String? = null,
        errorMessage: String? = null,
        receiptUrl: String? = null,
        receiptAccessKey: String? = null,
        outcomeEvidence: String? = null,
    ) {
        if (_paymentSource != "SOCKET") return
        val requestId = _socketRequestId ?: return
        if (_socketResultEmitted) {
            Timber.d("📡 [AngelPay Socket] Result already emitted for $requestId — skipping (status=$status)")
            return
        }
        // 🛑 El servidor sólo acredita `PROCESSOR_DECLINED` junto a `failed`: con `cancelled` lo degrada a
        // timeout, la fila queda UNKNOWN y la terminal y la tablet se quedan bloqueadas (P1, 11-sep).
        //
        // ⚠️ REDUNDANTE a propósito, y conviene saberlo antes de "limpiarla": los emisores reales de un
        // desenlace retenido ([emitirDeclinacionRetenida], el final pre-autorización) ya mandan `failed`,
        // así que hoy NINGÚN camino llega aquí con `cancelled` + `PROCESSOR_DECLINED`. Es la segunda capa
        // para el emisor que se escriba mañana. Medido el 11-sep rompiendo cada capa por separado: con una
        // sola rota las 98 pruebas siguen en VERDE (la otra tapa el hueco); rotas LAS DOS caen 6, entre
        // ellas «P1 el reloj de abandono de A nunca emite con el id de B». O sea: el invariante está
        // protegido, pero ninguna prueba distingue las capas — no la borres creyendo que alguna la cubre.
        val statusFinal = if (outcomeEvidence == "PROCESSOR_DECLINED" && status == "cancelled") "failed" else status
        socketManager.emitTerminalPaymentResult(
            requestId = requestId,
            status = statusFinal,
            paymentId = paymentId,
            transactionId = transactionId,
            cardDetails = null,
            errorMessage = errorMessage,
            receiptUrl = receiptUrl,
            receiptAccessKey = receiptAccessKey,
            outcomeEvidence = outcomeEvidence,
        )
        _socketResultEmitted = true
        Timber.i("📡 [AngelPay Socket] Emitted terminal:payment_result | status=$statusFinal | requestId=$requestId")
    }

    /** Test seam: drive the emit directly (the real call sites need a full SDK round-trip). */
    @androidx.annotation.VisibleForTesting
    internal fun emitSocketResultForTest(
        status: String,
        paymentId: String? = null,
        errorMessage: String? = null,
    ) = emitSocketResultIfSocketSourced(status = status, paymentId = paymentId, errorMessage = errorMessage)

    /** Test seam: the arbitration link must survive an emit — see the regression tests. */
    @androidx.annotation.VisibleForTesting
    internal fun socketRequestIdForTest(): String? = _socketRequestId

    /** Test seam: el intento en curso — la `integratorReference` que un resultado REAL del SDK 1.0.19 le devuelve. */
    @androidx.annotation.VisibleForTesting
    internal fun attemptIdForTest(): String? = currentPaymentAttemptId

    /**
     * 📡 Red de seguridad: la pantalla murió sin que nadie reportara el desenlace al POS.
     *
     * La llaman [resetPayment] (flecha atrás, `goBackOneStep` en el primer paso) y [onCleared]
     * (botón atrás del sistema, o cualquier navegación que haga pop del destino — ninguno de esos
     * dos pasa por código de la pantalla). Sin esto, el POS que pidió el cobro se queda en
     * "Esperando respuesta de la terminal" hasta agotar su propio timeout: es el caso reportado en
     * hardware el 2026-08-10 (Sunmi D3 → Nexgo N86).
     *
     * Gateada por [sinDineroEnVuelo]: si hay una autorización en curso NO se avisa nada y se deja
     * que el watchdog del server resuelva la fila. Mentirle al POS ahí provoca doble cobro.
     *
     * 🔴 Sólo habla por la solicitud que ESTE VM ejecutó: `_socketRequestId` lo fija una única vez
     * [setSocketPaymentSource] y ningún id posterior lo sustituye (D.7: la pantalla que sale ya no
     * puede prestarle a este cierre el id del cobro siguiente).
     */
    @androidx.annotation.VisibleForTesting
    internal fun emitCancelledIfAbandoned() {
        // 🔍 Cada salida se LOGUEA. Tres `return` mudos dejaron un incidente sin diagnosticar
        // (N86 2026-08-10: el pop ocurrió, la red no avisó, y no había forma de saber cuál guard
        // la cortó). Un guard que decide si el POS se entera o se cuelga no puede ser invisible.
        val source = _paymentSource
        val requestId = _socketRequestId
        if (source != "SOCKET") {
            Timber.d("📡 [AngelPay Socket] Abandono sin avisar: cobro no viene del POS (source=$source)")
            return
        }
        if (requestId == null) {
            Timber.w("📡 [AngelPay Socket] Abandono sin avisar: source=SOCKET pero SIN requestId — el POS se va a colgar")
            return
        }
        if (_socketResultEmitted) {
            Timber.d("📡 [AngelPay Socket] Abandono sin avisar: ya se reportó el desenlace de $requestId")
            return
        }

        val state = _state.value
        if ((authorizationWasLaunched && !confirmedNegativeOutcome) || !sinDineroEnVuelo(state)) {
            Timber.w(
                "📡 [AngelPay Socket] Pantalla abandonada en %s — NO se avisa cancelación " +
                    "(puede haber dinero en vuelo); la fila la resuelve el watchdog del server",
                state::class.simpleName,
            )
            return
        }

        // 🛑 H.3: un rechazo RETENIDO (el SDK ya se lanzó y la pantalla ofrecía reintentar) sale aquí, al
        // salir, con la evidencia de SU intento — y es el único desenlace de esta solicitud.
        if (emitirDeclinacionRetenida()) return

        // T26 / H.3: una falla antes de autorizar retuvo su final mientras se podía reintentar;
        // al salir, ése es el ÚNICO desenlace que sale (failed + PRE_AUTHORIZATION).
        val retenido = finalPreAutorizacionRetenido
        if (retenido != null && !authorizationWasLaunched) {
            emitSocketResultIfSocketSourced(
                status = "failed",
                errorMessage = retenido,
                outcomeEvidence = "PRE_AUTHORIZATION",
            )
            finalPreAutorizacionRetenido = null
            return
        }

        emitSocketResultIfSocketSourced(
            status = "cancelled",
            outcomeEvidence = confirmedNegativeEvidence ?: "PRE_AUTHORIZATION".takeUnless { authorizationWasLaunched },
            errorMessage = "Pago cancelado en la terminal",
        )
    }

    override fun onCleared() {
        // Antes de super: SocketManager persiste y emite en su scope de aplicación, no en
        // viewModelScope; por eso sobrevive a la cancelación de este ViewModel.
        Timber.d("♻️ [AngelPay] onCleared — la pantalla murió, evaluando si hay que avisarle al POS")
        cancelarCierrePorAbandono()
        emitCancelledIfAbandoned()
        soltarAlMorir()
        super.onCleared()
    }

    /**
     * 🔓 D26 (22-nov, Nexgo de Testarudo: la cajera cerró y reabrió la app con el MISMO proceso y la terminal siguió «viva» hasta el
     * reinicio real). Al morir, esta pantalla:
     *  - baja su bandera de cobro activo si no nació otra pantalla de cobro después (D666, como la PAX); la ventana del dinero
     *    (`charging`) sólo si ningún intento tiene el lector en uso (con el SDK todavía en pantalla, la conserva);
     *  - si pasó la barrera y nunca lanzó el SDK, la cierra con el «no se cobró» acreditado de siempre (`no_lanzado`): así su venta
     *    no queda cercada por una autorización que nunca existió;
     *  - y, si era un cobro del POS, suelta su propiedad y avisa al SERVIDOR lo que diría la sonda (con un final ya emitido, lo repite).
     * El SDK lanzado sin resultado no se toca: su lector cuenta hasta el tope de la libreta y su fila sigue cercando su venta.
     */
    private fun soltarAlMorir() {
        val sinLanzar = intentoSinLanzar
        // Codex r1 #6 y r2 #5: la ventana del dinero se suelta siempre; si el SDK quedó lanzado (su lector cuenta), queda una ventana
        // CON TOPE ([PaymentStateHolder.marcarCobroSinPantalla]) que se apaga sola: no frena el cambio de comercio para siempre. La
        // marca del propio intento sin lanzar no cuenta: ese intento se cierra abajo.
        val conSdkLanzado = paymentAttemptLedger.hayLectorEnUso(excepto = sinLanzar)
        if (paymentStateHolder.salePantallaDeCobro(pantallaDeCobro, soltarVentanaDelDinero = true) && conSdkLanzado) {
            paymentStateHolder.marcarCobroSinPantalla()
        }
        val venue = cachedVenueId ?: authRepository.getVenueId() ?: secureStorage.getVenueId()
        // Codex r1 #9 y r2 #7: la solicitud VINCULADA (sobrevive a `resetPayment` y a emitir, también tras un `timeout` provisional).
        // Con un desenlace final, la sonda sólo lo repite.
        val solicitud = solicitudVinculada
        if (solicitud == null && sinLanzar == null) return
        socketManager.alMorirUnaPantallaDeCobro(solicitud, venue) {
            if (sinLanzar != null && venue != null) {
                paymentAttemptLedger.markSinAutorizacion(sinLanzar, venue, "no_lanzado:pantalla_cerrada")
            }
        }
    }

    // ── Reset ────────────────────────────────────────────────────────

    fun resetPayment() {
        if (_state.value is AngelPayPaymentState.ResultadoIncierto ||
            (authorizationWasLaunched && !confirmedNegativeOutcome && _state.value is AngelPayPaymentState.Error) ||
            // Fix 3 (P1): con evidencia de dinero conocida para ESTE intento (veto), una contradicción nunca se limpia a mano —
            // aunque la autorización no haya pasado por `onIntentLaunched` (p. ej. un intento restaurado).
            (vetoDeDineroDelIntento != null && vetoDeDineroDelIntento == currentPaymentAttemptId && _state.value is AngelPayPaymentState.Error)) return
        pendingProcessorAffiliation = null
        // El reloj de abandono muere con el cobro: `emitCancelledIfAbandoned` de abajo ya
        // resuelve la fila, y dejarlo vivo emitiría un segundo desenlace sobre otro cobro.
        cancelarCierrePorAbandono()
        // 📡 POS→TPV: si salimos sin haber reportado desenlace, el POS se queda colgado esperando.
        // Espejo del riel Blumon (PaymentViewModel.resetPayment). Va ANTES de la limpieza de abajo
        // a propósito: al dejar _paymentSource en null, esa limpieza es lo que deduplica contra la
        // red de onCleared() — sin bandera extra.
        emitCancelledIfAbandoned()
        authorizationWasLaunched = false
        confirmedNegativeOutcome = false
        confirmedNegativeEvidence = null
        ventaLocal = null
        pendingAmount = BigDecimal.ZERO
        pendingTip = BigDecimal.ZERO
        pendingRating = null
        pendingOrderId = null
        pendingOrderNumber = null
        pendingFolio = null
        pendingSerialNumbers = emptyList()
        pendingIsPortabilidad = false
        // ⬅️ Sin esto, un cobro empujado por el POS dejaría el flag encendido y el SIGUIENTE
        // cobro iniciado en la terminal saldría al primer back sin mostrar su wizard.
        isSkipReviewFlow = false
        propinaFija = false  // 🪑 D9: el siguiente cobro vuelve a preguntar la propina
        // 📸 «Nuevo Pago»: la pantalla olvida sus ranuras; lo ya encolado se sube solo (no se borra nada).
        proofSlots.reset()
        cachedShiftId = null
        turnoSinConfirmar = false
        cachedVenueId = null
        cachedStaffId = null
        currentPaymentAttemptId = null // 🛡️ Clear idempotency key so the next attempt generates a fresh one
        intentoLanzadoAlSdk = null     // 🔴 D2: un resultado rezagado nunca adopta el intento de un cobro que ya se cerró
        contextoDelIntentoDesconocido = false
        // Ventana de confirmación (Task 7): la espera al servidor, la declaración en vuelo y el veto de dinero son de ESTE
        // intento. Van aquí, después de las guardas de salida, para que un reset RECHAZADO (contradicción retenida) conserve el veto.
        esperaAlServidorJob?.cancel(); esperaAlServidorJob = null
        declaracionJob?.cancel(); declaracionJob = null
        resolutionId = null
        intentoRestaurado = null
        cuentaDelIntentoRestaurado = null
        vetoDeDineroDelIntento = null
        avisoS5DelIntento = null
        liberacionMostrada = false
        cierreSinAutorizacionAnunciado = null
        consumedResultAttemptId = null
        linkAutorizado = null
        decisionQueResolvioLaPantalla = null
        // Termina sólo el gesto UI. Su operación/fila sigue conciliándose por su solicitud original.
        currentCryptoOperationKey = null
        currentCryptoRequestId = null  // 🪙 Drop in-flight crypto request so old socket events are ignored
        lastSdkLaunchRequest = null    // 🔐 D308 recovery state — never reuse a request across attempts
        lastSdkLaunchUsedTipFallback = false
        authExpiryRetriedAttemptId = null
        // Do NOT clear _currentMerchant: the merchant account selection is independent of
        // the payment attempt. Clearing it here breaks retry — init{} auto-selects only when
        // the merchants Flow emits a NEW value, which doesn't happen on retry, leaving the
        // card button permanently disabled when there's a single merchant (selector hidden).
        _isSendingReceipt.value = false
        _sendReceiptMessage.value = null
        // 🧭 Clear routing eligibility so the next charge re-evaluates (no stale filter/banner).
        // D3: también la consulta en vuelo — si contesta tarde no se pega al siguiente cobro.
        olvidarRuteo()
        // 📡 Clear socket arbitration source so a stale request id never leaks into the next charge.
        _paymentSource = null
        _socketRequestId = null
        _socketResultEmitted = false
        solicitudCerradaAntesDeAutorizar = false
        finalPreAutorizacionRetenido = null
        declinacionRetenida = null
        _mensajeDelPos.value = null
        _state.value = AngelPayPaymentState.Idle
    }

    private fun prepareExternalLaunch(attemptId: String) {
        consumedResultAttemptId = null
        Timber.d("🛡️ [AngelPay] Prepared external launch | paymentAttemptId=$attemptId")
    }

    private fun consumeResultForCurrentAttempt(source: String): Boolean {
        val attemptId = currentPaymentAttemptId
        if (attemptId == null) {
            val terminalState = _state.value is AngelPayPaymentState.RecordingPayment ||
                    _state.value is AngelPayPaymentState.Success
            if (terminalState) {
                Timber.w("🛡️ [AngelPay] Ignoring duplicate $source result without attemptId (terminal state)")
                return false
            }
            Timber.w("⚠️ [AngelPay] Missing paymentAttemptId when consuming $source result; processing anyway")
            return true
        }
        if (consumedResultAttemptId == attemptId) {
            Timber.w("🛡️ [AngelPay] Duplicate $source result ignored | paymentAttemptId=$attemptId")
            return false
        }
        consumedResultAttemptId = attemptId
        return true
    }

    // ── Internal helpers ─────────────────────────────────────────────

    private fun navigateToStep(step: PrePaymentNextStep, amount: String) {
        when (step) {
            PrePaymentNextStep.COLLECT_TIP -> {
                _state.value = AngelPayPaymentState.CollectingTip(
                    amount = amount,
                    rating = pendingRating,
                )
            }
            PrePaymentNextStep.VERIFY_PRE_PAYMENT -> {
                // AngelPay doesn't support pre-payment verification — skip to merchant
                _state.value = AngelPayPaymentState.SelectingMerchant(
                    subtotal = amount,
                    tipAmount = pendingTip.toPlainString(),
                    totalAmount = pendingAmount.add(pendingTip).toPlainString(),
                    rating = pendingRating,
                    motivoSinTarjeta = motivoSinTarjeta(),
                )
                evaluarRuteoDelCobro()
            }
            PrePaymentNextStep.SELECT_MERCHANT -> {
                _state.value = AngelPayPaymentState.SelectingMerchant(
                    subtotal = amount,
                    tipAmount = pendingTip.toPlainString(),
                    totalAmount = pendingAmount.add(pendingTip).toPlainString(),
                    rating = pendingRating,
                    motivoSinTarjeta = motivoSinTarjeta(),
                )
                evaluarRuteoDelCobro()
            }
        }
    }

    /**
     * 🧭 D3 (12-nov, hz:72be07e6:D3): TODA entrada a «Método de pago» por aquí consulta las reglas de ruteo de cuentas
     * (MERCHANT_ROUTING_RULES) con el total que se va a cobrar (cuenta + propina), como la PAX (`proceedToMerchantSelection`).
     * Antes sólo se consultaban al elegir o saltar la propina ([selectTipAndProceed]/[skipTip]); sin esa pantalla (propina
     * apagada, venta serializada, cobro del POS) `merchantRouting` quedaba en null y el selector ofrecía TODAS las cuentas,
     * incluida la que la regla excluía. El cobro del POS no trae cuenta decidida (la terminal la elige), así que la regla
     * le aplica. Reemplaza el `evaluarRuteoDeLaPropinaFija` de D9: la propina de la mesa es uno de estos caminos.
     */
    private fun evaluarRuteoDelCobro() {
        evaluateRoutingForCharge(pendingAmount.add(pendingTip).toPlainString())
    }

    companion object {
        /**
         * D15: cuánto espera «Imprimir» la cuenta cobrada antes de sacar el ticket sin sus renglones. La lectura normal tarda
         * menos de 1 s; con red lenta (3 s por respuesta) cabe; más que esto y el papel sale con sus importes, como antes.
         */
        const val TOPE_CUENTA_DEL_TICKET_MS = 5_000L

        /** D4: lo que dice el recibo cuando la cola ya subió la venta que estaba «EN COLA». */
        const val MENSAJE_REGISTRADO = "Ya quedó registrado en Avoqado."

        /**
         * Cuánto se espera a que el cajero retome un cobro del POS que quedó en pantalla con
         * «Reintentar» antes de cerrarle la fila al POS.
         *
         * 🔴 Existe porque "no emitir nada" sólo era correcto mientras el cajero SIGUIERA ahí.
         * Un rechazo RETENIDO (el del banco o el `E608` —«inserta el chip», rechazo con
         * «Reintentar» en la misma venta—) y una falla ANTES de autorizar (auth previa,
         * comercio, SDK sin inicializar) no reportan su desenlace a propósito (H.3), para que el
         * reintento en la misma solicitud resuelva el long-poll abierto. Pero si nadie vuelve y
         * nadie navega —la terminal se queda con la pantalla puesta— no se emitiría jamás: la
         * fila vence sola y el vigilante del servidor la parquea en `UNKNOWN`, que **retiene
         * el slot de la terminal** hasta que un humano lo desatasque (incidente Testarudo:
         * una PAX bloqueada 3 horas).
         *
         * ⚠️ Desde el SDK 1.0.19 (18-sep) el `E618` («Retire la tarjeta») y el `U101` que el SDK
         * arma sin haber mandado nada YA NO pasan por aquí: con `authorizationAttempted = false`
         * y nuestra referencia son «no se cobró» cierto y salen AL INSTANTE
         * (`AngelPayOutcomeClassifier.decidirSegunElSdk119`); con cualquier otra forma son
         * INCIERTOS y los resuelve la ventana de confirmación del servidor, no este reloj.
         *
         * 2 min: mucho más que un reintento real (segundos) y menos que los 5 min que tarda
         * en vencer la fila del servidor, para llegar antes que el vigilante.
         */
        const val MS_ABANDONO_AVISO_EMV = 120_000L

        /**
         * Ventana de confirmación (Task 7) — relojes de UX de ESTA pantalla, no financieros: el único reloj financiero es la
         * ventana de 30 s del servidor. Se espera su veredicto hasta 45 s (30 s de ventana + margen del webhook/S6),
         * consultando S6 cada 5 s; una liberación se muestra 4 s antes de volver a Idle y de que la pantalla salga (Task 10).
         */
        const val MS_ESPERA_AL_SERVIDOR = 45_000L

        /** Estados de la libreta que ya implican dinero (HOST_RESPONDIO es la aprobación del host; su rechazo es DESCARTADA). */
        private val ESTADOS_CON_DINERO = setOf(
            PaymentAttemptEntity.STATE_HOST_RESPONDIO, PaymentAttemptEntity.STATE_AUTORIZADO, PaymentAttemptEntity.STATE_REGISTRADO,
            PaymentAttemptEntity.STATE_REGISTRO_FALLIDO, PaymentAttemptEntity.STATE_ENTREGADA_A_COLA, PaymentAttemptEntity.STATE_CERRADA,
        )
        const val MS_ENTRE_CONSULTAS_S6 = 5_000L
        const val MS_MOSTRAR_LIBERADA = 4_000L

        // 📡 SavedStateHandle keys for the POS→TPV arbitration link. These MUST survive
        // MainActivity death while the AngelPay SDK Activity is in front — see [_paymentSource].
        private const val KEY_PAYMENT_SOURCE = "angelpay_socket_payment_source"
        private const val KEY_SOCKET_REQUEST_ID = "angelpay_socket_request_id"
        private const val KEY_SOCKET_EMITTED = "angelpay_socket_result_emitted"
        private const val KEY_VINCULO_FIJADO = "angelpay_socket_binding_fixed"
        private const val KEY_SOLICITUD_VINCULADA = "angelpay_socket_bound_request_id"
        private const val KEY_ENTRADA_REMOTA = "angelpay_socket_remote_entry"
        private const val KEY_FOLIO = "angelpay_folio_del_cobro"
        private const val KEY_INTENTO_LANZADO = "angelpay_intento_lanzado_al_sdk"   // D2: ver [intentoLanzadoAlSdk]
        private const val KEY_FLUJO_SIN_ASISTENTE = "angelpay_flujo_sin_asistente"     // D2 r3: ver [isSkipReviewFlow]
        private const val KEY_PROPINA_FIJA = "angelpay_propina_fija"                   // D2 r3: ver [propinaFija]
        /** D2 (Codex r1): lecturas de la fila del intento lanzado antes de rendirse, y la pausa entre ellas. */
        private const val LECTURAS_DEL_INTENTO_LANZADO = 3
        private const val MS_ENTRE_LECTURAS_DEL_INTENTO = 300L

        /**
         * Nexgo terminal models that ship with a built-in thermal
         * printer. Matched against the uppercased `model` returned by
         * `AngelPaySDK.getDeviceInfo()` using substring containment so
         * variant suffixes (e.g. "N86-XYZ") still match.
         *
         * Add new entries here when deploying additional Nexgo SKUs.
         * Leave OUT models that ship without a printer (e.g. N62).
         */
        private val NEXGO_MODELS_WITH_PRINTER = com.jaac.avoqado_tpv.core.printer.ImpresoraAngelPay.MODELOS_CON_IMPRESORA
    }
}

/**
 * Compara lo que AngelPay REALMENTE cobró contra lo que Avoqado registró, y devuelve el
 * mensaje de alarma — o `null` si cuadran.
 *
 * Puro y de nivel superior a propósito: la comparación es lógica de dinero y tiene que poder
 * probarse sin levantar el ViewModel entero. Ver `AngelPayPaymentViewModel.verificarMontoCobrado`.
 *
 * `cobradoCents` viene de `PaymentResult.amount`, que el manual del SDK de AngelPay (v1.13,
 * sección PaymentResult) define como **"Monto en centavos"** — la misma unidad que
 * `PaymentRequest.amountCents`. Si algún día cambiaran esa unidad, la alarma se dispararía en
 * TODOS los cobros, que es exactamente la señal que querríamos recibir.
 */
@VisibleForTesting
internal fun describirDivergenciaDeCobro(
    cobradoCents: Long,
    venta: BigDecimal,
    propina: BigDecimal,
): String? {
    val totalRegistrado = venta.add(propina)
    val esperadoCents = totalRegistrado
        .setScale(2, RoundingMode.HALF_UP)
        .movePointRight(2)
        .toLong()

    // `<= 0` = el SDK no reportó monto en esta respuesta; no hay nada que comparar.
    if (cobradoCents <= 0L || cobradoCents == esperadoCents) return null

    val cobrado = BigDecimal.valueOf(cobradoCents).movePointLeft(2)
    val diferencia = cobrado.subtract(totalRegistrado)
    val sentido = if (diferencia.signum() < 0) "DE MENOS" else "DE MÁS"

    return "🚨 [AngelPay] COBRO NO COINCIDE — el cliente pagó $sentido | " +
        "cobrado=$cobrado, registrado=$totalRegistrado " +
        "(venta=$venta + propina=$propina), diferencia=$diferencia"
}

/**
 * ¿Este estado garantiza que NO hay una autorización en vuelo ni dinero ya movido?
 *
 * Sólo desde estos estados es seguro avisarle al POS "cancelado" cuando el operador abandona la
 * pantalla. Si hay un cobro en curso —o ya terminó y capturó— mentirle al POS hace que el operador
 * recobre: doble cobro. Es el mismo incidente de device-QA 2026-07-14 que ya obligó a dejar de
 * emitir "failed" en los avisos EMV recuperables.
 *
 * 🔴 El `when` es EXHAUSTIVO A PROPÓSITO: **no tiene `else`, y no debe tenerlo**. Un estado nuevo
 * rompe la compilación y obliga a clasificarlo aquí, que es justo lo que queremos. Con `else` el
 * default sería "avisar", y un estado nuevo con dinero en vuelo se colaría en silencio hasta que
 * alguien cobrara dos veces. La dirección de esta lista es la decisión de diseño: un estado sin
 * clasificar debe caer en silencio (el POS agota su timeout — molesto y barato), nunca en mentira.
 *
 * Ver `docs/superpowers/specs/2026-08-10-angelpay-socket-cancel-result-design.md` §4.3.
 */
@VisibleForTesting
internal fun sinDineroEnVuelo(state: AngelPayPaymentState): Boolean = when (state) {
    // Pre-dinero: nada se ha lanzado al procesador todavía.
    // `Switching` espera a que asiente el cambio de merchant (con su propio timeout de 8s a Error);
    // `GeneratingCryptoQR` ni siquiera ha mostrado el QR al cliente.
    is AngelPayPaymentState.Idle,
    is AngelPayPaymentState.Cancelled,
    is AngelPayPaymentState.CollectingTip,
    is AngelPayPaymentState.SelectingMerchant,
    is AngelPayPaymentState.Switching,
    // T26: autenticando ANTES de la libreta y del SDK — nada capaz de autorizar empezó.
    is AngelPayPaymentState.ConectandoAngelPay,
    // Checkpoint 2 · N1: anunciando el intento al servidor; la fila está en PREPARANDO y el SDK no se ha tocado.
    is AngelPayPaymentState.LinkingAttempt,
    is AngelPayPaymentState.GeneratingCryptoQR,
    is AngelPayPaymentState.Error -> true

    // Dinero en vuelo, o ya movido: JAMÁS avisar cancelación.
    // `AwaitingCryptoPayment` está aquí porque el cliente puede estar transfiriendo en este
    // instante; esa ruta ya tiene su propio `cancelCryptoPayment()` que notifica al backend.
    is AngelPayPaymentState.LaunchingAngelPaySdk,
    is AngelPayPaymentState.LaunchingAngelPay,
    is AngelPayPaymentState.WaitingForResult,
    is AngelPayPaymentState.Charging,
    is AngelPayPaymentState.RecordingPayment,
    is AngelPayPaymentState.ProcessingCash,
    is AngelPayPaymentState.AwaitingCryptoPayment,
    is AngelPayPaymentState.Success,
    is AngelPayPaymentState.Queued,
    // 🔴 `ResultadoIncierto` es literalmente "no se sabe si el dinero se movió": avisar
    // "cancelado" desde aquí sería afirmar que no se cobró. Se deja que lo resuelva la
    // verificación (que emite su propio desenlace) o, en último término, el vigilante del
    // servidor — que para eso tiene el estado UNKNOWN, y que RETIENE el slot a propósito.
    is AngelPayPaymentState.ResultadoIncierto -> false
}
