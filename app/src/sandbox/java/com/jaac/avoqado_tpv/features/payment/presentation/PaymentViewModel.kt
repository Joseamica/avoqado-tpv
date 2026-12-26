package com.jaac.avoqado_tpv.features.payment.presentation

import androidx.annotation.VisibleForTesting
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesParaImprimir
import com.jaac.avoqado_tpv.features.checkout.domain.descuentoParaImprimir
import com.jaac.avoqado_tpv.features.checkout.data.VentaLocalYaGuardadaException
import com.jaac.avoqado_tpv.features.payment.data.repository.toQueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.Ocupacion
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.AvisoDelLector
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.features.cobropropio.AprobadoDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.CausaDelNoSeCobro
import com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotor
import com.jaac.avoqado_tpv.features.cobropropio.DevolucionConElMotor
import com.jaac.avoqado_tpv.features.cobropropio.EleccionDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.FinalDeLaDevolucion
import com.jaac.avoqado_tpv.features.cobropropio.FinalDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.MotorDelProceso
import com.jaac.avoqado_tpv.features.cobropropio.PasoDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.RegistradorDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.RegistroDelFolio
import com.jaac.avoqado_tpv.features.cobropropio.RelojDelCobro
import com.jaac.avoqado_tpv.features.cobropropio.TextosDeLaDevolucion
import com.jaac.avoqado_tpv.features.cobropropio.TextosDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.cajaConSuContexto
import com.jaac.avoqado_tpv.features.cobropropio.textoDeLaEspera
import com.jaac.avoqado_tpv.features.cobropropio.VentaDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.eleccionDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.esFolioDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.mensajeDelFinal
import com.jaac.avoqado_tpv.features.cobropropio.salidaDeLaBarrera
import com.jaac.avoqado_tpv.features.cobropropio.salidaPorLaFilaDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.solicitudDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.quedoEnDuda
import com.jaac.avoqado_tpv.core.remotepayment.DecisionDelVinculo
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import com.jaac.avoqado_tpv.features.payment.presentation.angelpay.TextosNoSeCobro
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardParams
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardParams
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardUseCase
import com.blumonpay.pax.shared.trans_process.domain.TransProcessRepository
import com.blumonpay.pax.shared.trans_process.domain.entity.TransType
import com.blumonpay.pax.shared.trans_process.domain.use_case.complete_emv_trans.CompleteEmvTransParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.complete_emv_trans.CompleteEmvTransUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.continue_confirm_card.ContinueConfirmCardParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.continue_confirm_card.ContinueConfirmCardUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tag_list.GetEmvTagListParam
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tag_list.GetEmvTagListUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tag_tlv.Format
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tag_tlv.GetEmvTagTlvUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tags.GetEmvTagsParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tags.GetEmvTagUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_tag_value.CardTech
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_tag_value.GetTagValueParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.get_tag_value.GetTagValueUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.pre_trans.PreTransParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.pre_trans.PreTransUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.set_select_app_code.SetSelectAppCodeParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.set_select_app_code.SetSelectAppCodeUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.strat_emv_trans.StartEmvTransParams
import com.blumonpay.pax.shared.trans_process.domain.use_case.strat_emv_trans.StartEmvTransUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.strat_emv_trans.StartEmvTransFailure
// Contactless (NFC) payment processing
import com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransFailure
import com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransParams
import com.blumonpay.pax.shared_tools.manager.CountryConstants
import com.example.clean_lib_services.shared.core.domain.entity.sale_data.AuthenticationCard
import com.example.clean_lib_services.shared.core.domain.entity.sale_data.CipherType
import com.example.clean_lib_services.shared.core.domain.entity.sale_data.EntryMode
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_icc.SaleIccParams
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_icc.SaleIccResponse
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_icc.SaleIccUseCase
// ⭐ SaleCtlsUseCase - For CONTACTLESS transactions (sets entryMode = CONTACTLESS)
// SaleIccUseCase hardcodes entryMode = CHIP, which causes contactless payments to register as "chip"
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_ctls.SaleCtlsParams
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_ctls.SaleCtlsUseCase
// 💸 CancelIccUseCase - For REFUND transactions (returns money to customer)
// NOTE: We use CancelIcc (NOT ReverseIcc) because:
// - ReverseIcc is for reversing PENDING transactions (from SDK internal pending table)
// - CancelIcc accepts operationID parameter for canceling COMPLETED transactions
// - operationID = the original payment's referenceNumber from Blumon
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.cancel_icc.CancelIccParams
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.cancel_icc.CancelIccResponse
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.cancel_icc.CancelIccUseCase
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.validate_cancel.ValidateCancelParams
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.validate_cancel.ValidateCancelUseCase
import com.example.clean_lib_services.shared.core.domain.entity.cancel_data.AuthenticationCardCancel
import com.example.clean_lib_services.shared.core.domain.entity.cancel_data.CipherTypeCancel
import com.example.clean_lib_services.shared.initializer.domain.use_case.initializer.InitializerParams
import com.example.clean_lib_services.shared.initializer.domain.use_case.initializer.InitializerUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.get_init_data.GetInitDataParams
import com.example.clean_lib_services.shared.initializer.domain.use_case.get_init_data.GetInitDataUseCase
// ⭐ InsertInitUseCase - Manual initialization to fix SDK posId bug (stores serial instead of server posId)
import com.example.clean_lib_services.shared.initializer.domain.use_case.insert_init.InsertInitUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.insert_init.InsertInitParams
import com.example.clean_lib_services.shared.core.domain.entity.init.InitData
import com.example.clean_lib_services.shared.core.domain.entity.init.Contact
import com.example.clean_lib_services.shared.core.domain.entity.init.KushkiData
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.features.payment.domain.AuthWatchdogLevel
import com.jaac.avoqado_tpv.features.payment.domain.authWatchdogLevel
import com.jaac.avoqado_tpv.features.payment.domain.PaymentFlowGate
import com.jaac.avoqado_tpv.features.payment.domain.referenciaDeEfectivo
import com.jaac.avoqado_tpv.features.payment.domain.decidirMotivoSinTarjeta
import com.jaac.avoqado_tpv.features.payment.domain.tarjetaSinRed
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.ProcessingClock
import com.jaac.avoqado_tpv.features.payment.domain.PhaseOutcome
import com.jaac.avoqado_tpv.features.payment.domain.PaymentSdkPhase
import com.jaac.avoqado_tpv.features.payment.domain.PaymentSdkCallback
import com.jaac.avoqado_tpv.features.payment.domain.PHASE_OBSERVER_TICK_MS
import com.jaac.avoqado_tpv.features.payment.domain.PaymentPhaseTracker
import kotlinx.coroutines.CoroutineDispatcher
import com.jaac.avoqado_tpv.features.payment.domain.PrePaymentNextStep
import com.jaac.avoqado_tpv.features.payment.domain.ScannedProduct
import com.jaac.avoqado_tpv.features.payment.domain.RetryContext
import com.jaac.avoqado_tpv.features.payment.domain.VerificationPhoto
import com.jaac.avoqado_tpv.features.payment.domain.PhotoUploadStatus
import com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager
import com.jaac.avoqado_tpv.core.observability.ObservabilityManager
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.toCardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
// 📊 Task 6 — local telemetry of authorization attempts (fire-and-forget, rides the heartbeat)
import com.jaac.avoqado_tpv.features.payment.data.local.AuthAttemptTelemetryStore
import com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
import com.jaac.avoqado_tpv.features.modules.domain.repository.linkingNumberEnabled
// 🔄 Connection event for receipt-on-reconnect + offline-queue sync
import com.jaac.avoqado_tpv.core.util.ConnectionEventManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
// 🔌 Socket.IO Events
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
// 👤 Customer Search (for email receipt dialog)
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerRepository
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerSearchState
// ⭐ NEW: Backend payment recording
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordRefundUseCase
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFlowOrigin
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentSession
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentMode
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFeature
import com.jaac.avoqado_tpv.features.payment.domain.model.OrderContext
import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitContext
import com.jaac.avoqado_tpv.features.payment.domain.model.VerificationContext
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardNature
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.IssuerCountrySource
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.pax.dal.entity.EReaderType
import com.paxsz.module.emv.process.enums.TransResultEnum
import android.content.Context
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import com.jaac.avoqado_tpv.features.verification.data.ProofSlot
import com.jaac.avoqado_tpv.features.verification.data.remote.ProofOfSaleRemote
import com.jaac.avoqado_tpv.features.verification.presentation.NumberCaptureController
import com.jaac.avoqado_tpv.features.verification.presentation.ProofOfSaleSlots
import com.jaac.avoqado_tpv.features.verification.presentation.ProofSlotState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import timber.log.Timber
import javax.inject.Inject

/**
 * 🚨 Fix round 1 (nit): named wrapper so Crashlytics groups every occurrence of "card charged,
 * backend AND local queue both failed" under ONE issue (by this class + message), instead of
 * scattering across whatever underlying exception type the queue happened to throw (Room index
 * collision, disk full, IOException, ...). `logCritical` → `logError` → `recordException(error)`
 * titles the Crashlytics issue by the passed exception's own class, not by the `tag` argument —
 * a raw `queueError` would defeat grouping. The original is preserved as `cause`, so the full
 * original stack trace still shows in the Crashlytics detail view. See reportRecordingLost.
 *
 * `internal` (not `private`): PaymentViewModelTest.kt asserts the wrapping directly (same
 * package, no import needed) so the Crashlytics-grouping fix is verified, not just asserted
 * in a comment.
 */
internal class RecordingLostException(cause: Throwable) : Exception(
    "BlumonRecordAndQueueLost: card charged, but neither the backend nor the local queue recorded it",
    cause
)


/**
 * Tag único de la traza de cobro. Sirve para filtrar en Crashlytics y en nuestra base:
 * `SELECT * FROM "TerminalLog" WHERE tag = 'PaymentTrace' ORDER BY "createdAt" DESC`
 */
private const val TAG_PAYMENT_TRACE = "PaymentTrace"

// Tick of the authorization watchdog. Also the unit the elapsed time is accumulated
// in — see performOnlineAuthorization()'s watchdogJob.
private const val WATCHDOG_TICK_MS = 1_000L
// 🧾 SDK propio (ronda 1, D): lo más que la pantalla espera la respuesta del corte que pidió la cajera (el `CORTE_MS` del motor).
private const val ESPERA_DEL_CORTE_MS = 6_000L
/** C14 (Task 16): «Terminando el cobro anterior…» espera a lo más esto (~25 s más el plazo de V20); el toque lo acota a sus 60 s. */
private const val ESPERA_DEL_ANTERIOR_MS = 55_000L

/** Revisión final C1 (a): lo más que el vigía espera a que la preparación cancelada suelte antes de pintar. */
private const val ESPERA_DE_LA_PREPARACION_MS = 5_000L
/**
 * PaymentViewModel - Handles EMV chip card payments with ONLINE authorization via Blumon Momentum
 *
 * Flow: PreTrans → DetectCard → StartEmvTrans → ⭐ SaleIcc (ONLINE) ⭐ → CompleteEmvTrans
 *
 * Based on successful implementation from BLUMON_INTEGRATION_COMPLETE_SUMMARY.md
 *
 * ⚠️ CRITICAL: PIN Dialog Listeners
 * The Blumon SDK controls the PAX A910S physical keyboard automatically.
 * We MUST collect the repository's StateFlows to receive PIN events.
 * The PAX hardware handles all PIN UI - we just observe the flows.
 */
@HiltViewModel
class PaymentViewModel @Inject constructor(
    private val preTransUseCase: PreTransUseCase,
    private val startDetectCardUseCase: StartDetectCardUseCase,
    private val stopDetectCardUseCase: StopDetectCardUseCase,
    private val startEmvTransUseCase: StartEmvTransUseCase,
    // ⭐ StartCtlssTransUseCase - For contactless (NFC tap-and-go) payments
    private val startCtlssTransUseCase: StartCtlssTransUseCase,
    private val getEmvTagUseCase: GetEmvTagUseCase,
    private val completeEmvTransUseCase: CompleteEmvTransUseCase,
    // ⭐ ContinueConfirmCardUseCase - CRITICAL: Required to respond to SDK card reading confirmation
    private val continueConfirmCardUseCase: ContinueConfirmCardUseCase,
    // ⭐ SetSelectAppCodeUseCase - Required when chip card exposes multiple EMV applications
    private val setSelectAppCodeUseCase: SetSelectAppCodeUseCase,
    // ⭐ SaleIccUseCase provided automatically by lib-services Hilt modules (for CHIP payments)
    private val saleIccUseCase: SaleIccUseCase,
    // ⭐ SaleCtlsUseCase for CONTACTLESS payments (sets entryMode = CONTACTLESS in Blumon API)
    // Without this, contactless payments register as "chip" in Blumon's platform
    private val saleCtlsUseCase: SaleCtlsUseCase,
    // 💸 CancelIccUseCase for REFUND transactions - provided by lib-services Hilt modules
    // NOTE: We use CancelIcc (NOT ReverseIcc) because:
    // - ReverseIcc is for reversing PENDING transactions (from SDK internal pending table)
    // - CancelIcc accepts operationID parameter for canceling COMPLETED transactions
    // - operationID = the original payment's referenceNumber from Blumon
    private val cancelIccUseCase: CancelIccUseCase,
    // 💸 ValidateCancelUseCase — REQUIRED preflight before CancelIcc.
    // Without this call, Blumon backend rejects /retail/present/cancel/{operationID}
    // with TX_024 "TIEMPO EXCEDIDO PARA REALIZAR CANCELACIÓN" even on transactions
    // performed seconds ago. Validate registers the cancel intent server-side and
    // populates SDK state that CancelIcc needs to authorize.
    private val validateCancelUseCase: ValidateCancelUseCase,
    // 🔐 TransProcessRepository for PIN StateFlows (auto-injected by SDK's Hilt module)
    private val transProcessRepository: TransProcessRepository,
    // 🔧 InitializerUseCase from SDK - Complete initialization with DUKPT download
    private val initializerUseCase: InitializerUseCase,
    // 📊 GetInitDataUseCase - Retrieves validated posId from SDK database (prevents NumberFormatException)
    private val getInitDataUseCase: GetInitDataUseCase,
    // 🛠️ InsertInitUseCase - Manual fix for SDK bug where InitializerUseCase stores serial as posId
    private val insertInitUseCase: InsertInitUseCase,
    // 🔧 InitializationManager - Ensures Blumon SDK init runs once every 24h (per Edgardo 2025-11-05)
    private val initializationManager: com.jaac.avoqado_tpv.features.payment.data.InitializationManager,
    // 🏪 Multi-Merchant Support - Allow single terminal to process payments for multiple merchant accounts
    private val getMerchantsUseCase: com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase,
    private val multiMerchantSDKManager: com.jaac.avoqado_tpv.features.payment.data.MultiMerchantSDKManager,
    // 💾 Backend Payment Recording - Record payments to avoqado-server database
    private val recordPaymentUseCase: RecordPaymentUseCase,
    // 💸 Backend Refund Recording - Record refunds to avoqado-server database
    private val recordRefundUseCase: RecordRefundUseCase,
    // 🔐 Auth Repository - Get current venue and staff context
    private val authRepository: com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository,
    // 💾 Payment Queue Repository - Offline payment queue for failed backend recordings
    private val paymentQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository,
    private val refundQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository,
    // 🖨️ Printer Manager - PAX thermal printer for receipt printing
    private val printerManager: com.jaac.avoqado_tpv.core.printer.PrinterManager,
    // 🔌 Socket Manager - Real-time Socket.IO events (payment updates, system alerts)
    private val socketManager: com.jaac.avoqado_tpv.core.data.realtime.SocketManager,
    // 🕐 Shift Repository - Validate shift is open before processing payments (Square/Toast pattern)
    private val shiftRepository: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository,
    // 📦 Order Repository - Load order items for displaying in success screen receipt
    private val orderRepository: com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository,
    // ⭐ OrderSyncCoordinator - Local-first order sync (ensures order synced before payment)
    private val orderSyncCoordinator: com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator,
    // ⚙️ TPV Settings - Configurable payment flow screens (tip, review, receipt)
    private val tpvSettingsRepository: TpvSettingsRepository,
    // 📸 Firebase Storage - Upload verification photos before payment
    private val verificationUploadManager: VerificationUploadManager,
    // 📧 PaymentApiService - For sending receipt by email
    private val paymentApiService: com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService,
    // 🌐 ApiService - For crypto payment endpoints (B4Bit integration)
    private val apiService: com.jaac.avoqado_tpv.core.data.network.ApiService,
    // 👤 CustomerRepository - For searching customers in email receipt dialog
    private val customerRepository: CustomerRepository,
    // 🔐 SecureStorage - For deviceSerialNumber (Terminal attribution for reports)
    private val secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
    // 📦 ModulesRepository - Detect SERIALIZED_INVENTORY for proof-of-sale UI
    private val modulesRepository: ModulesRepository,
    // 🔄 ConnectionStateManager - Check network before merchant retry
    private val connectionStateManager: com.jaac.avoqado_tpv.core.util.ConnectionStateManager,
    // 🏪 MerchantRepository - Check fallback status and refresh merchants
    private val merchantRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository,
    // 🧭 MerchantEligibilityRepository - MERCHANT_ROUTING_RULES conditional visibility/auto-select (PREMIUM)
    private val merchantEligibilityRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantEligibilityRepository,
    // 🚦 CriticalNetworkOperationManager - Blocks network failover during active payments
    private val criticalNetworkOperationManager: com.jaac.avoqado_tpv.core.util.CriticalNetworkOperationManager,
    // 🔒 PaymentStateHolder — publishes the MONEY WINDOW (charge launched, result pending)
    // so the socket-cancel gate in AppNavigation can refuse POS cancels mid-authorization
    private val paymentStateHolder: com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder,
    // 🔄 ConnectionEventManager - Broadcasts reconnection events (receipt-on-reconnect + queue sync)
    private val connectionEventManager: ConnectionEventManager,
    // 📒 PaymentAttemptLedger — La Libreta write-ahead: observational marks only, never blocks a charge
    private val paymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger,
    private val blumonAttemptResolver: com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver,
    // 🚨 ObservabilityManager — structured telemetry for money-safety gaps (mirrors the field
    // AngelPayPaymentViewModel already carries); used by reportRecordingLost when a card charge
    // succeeds but neither the backend NOR the local offline queue can record it.
    private val observability: ObservabilityManager,
    // 📊 AuthAttemptTelemetryStore — Task 6: local (Room-backed) batch of authorization-attempt
    // telemetry (result code + duration + rail), fire-and-forget, rides the next heartbeat.
    // NEVER a network call of its own, NEVER card data/amounts — see the store's own KDoc.
    private val authAttemptTelemetryStore: AuthAttemptTelemetryStore,
    // 📱 Application context - for PaymentSyncScheduler.runNow() on reconnect
    @ApplicationContext private val appContext: Context,
    private val ventaLocalRepository: com.jaac.avoqado_tpv.features.checkout.data.VentaLocalRepository,
    private val pendingPaymentDao: com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao,
    private val subirVentaGuardadaUseCase: com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase,
    private val cryptoSavedState: androidx.lifecycle.SavedStateHandle = androidx.lifecycle.SavedStateHandle(),
    // 📸 Bloque 0: la cola durable de la foto de comprobante. Hilt siempre la da; null sólo en pruebas que no la usan.
    private val proofOfSaleQueue: com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository? = null,
    // 📸 C7: la pregunta de repetido del número de vinculación (number-check). Hilt siempre la da; null en pruebas viejas.
    proofOfSaleRemote: ProofOfSaleRemote? = null,
    // 🧾 Tienda híbrida (P4): con el cobro de un folio registrado, lo acepta y prueba la comanda de apoyo. Hilt siempre la da.
    private val despuesDeCobrarFolio: com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio? = null,
    // 🧾 SDK propio (Task 7): el motor del proceso y la caché del /config para elegir la rama. Hilt siempre los da; null en pruebas viejas.
    private val motorDelProceso: MotorDelProceso? = null,
    private val terminalConfigRepository: TerminalConfigRepository? = null,
    // 🧾 SDK propio (Task 16, DP7): el registro EN VIVO de un «Cobrado» del motor. Hilt siempre la da; null en pruebas viejas.
    private val recuperacionDeAprobados: dagger.Lazy<com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery>? = null,
    // 📡 hz:29b088b2:D1: antes del lector, ¿el cobro del POS sigue vivo en el servidor? Hilt siempre la da; null en pruebas viejas.
    private val attemptApi: com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService? = null,
) : ViewModel() {

    // 🔒 True while handlePaymentSuccess's recording coroutine is running. PaymentState.Success is
    // published BEFORE that coroutine starts (card approved, nothing recorded yet), so the state
    // collector cannot tell "approved and recorded" from "approved, still recording" on its own.
    // This flag is what makes that distinction: the collector leaves the terminal marked BUSY while
    // it is true. @Volatile because it is written on the main thread and read from the collector.
    @Volatile
    private var recordingInFlight = false

    // 🧾 SDK propio (Task 7): la venta del motor de ESTE VM. K1: su reloj es el del folio y ninguna reentrada lo reinicia.
    @Volatile private var ventaDelMotor: VentaDelMotor? = null
    /** H4: el toque de la venta del motor en preparación (su vigía de 60 s). */
    @Volatile private var toqueDelMotor: Toque? = null
    /** El `Job` de `continuePaymentFlow` (K13: la venta del motor sigue viva mientras corre). */
    @Volatile private var flujoDelCobro: Job? = null
    /** La salida por la fila de la guarda de `showUnresolvedAuthorization`, una a la vez. */
    @Volatile private var salidaDelMotor: Job? = null
    /** Ronda 1 (D): el corte que pidió la CAJERA con «Cancelar» o la flecha, y a dónde va la pantalla si sale limpio. */
    @Volatile private var corteDeLaCajera: CorteDeLaCajera? = null
    private class CorteDeLaCajera(val folio: String, val resultado: Deferred<ResultadoDelCorte?>, val salida: () -> Unit)
    /** Hito 3 (D-8): la devolución del motor de este VM, desde el toque hasta su final. La suelta su propio final, nunca `resetPayment`. */
    @Volatile private var devolucionDelMotor: DevolucionConElMotor? = null
    /** Ronda 1 (C): la pantalla ya murió (`onCleared`); desde ahí ni los pasos ni los finales del motor tocan `paymentStateHolder`. */
    @Volatile private var despedido = false
    private val candadoDeLaDespedida = Any()
    /** Arma el cobro de una venta del motor; las pruebas lo cambian por un doble. */
    @VisibleForTesting internal var fabricaDelCobro: (MotorDeCobro, antesDeEnviar: suspend () -> Boolean) -> CobroConElMotor = { motor, antesDeEnviar ->
        val delProceso = checkNotNull(motorDelProceso)
        CobroConElMotor(
            motor, delProceso.libreta(), delProceso.lector, delProceso.alcance, ::agendarPasadaDeAprobados, antesDeEnviar = antesDeEnviar,
        )
    }
    /** Hito 3: el corte que pidió la TABLET al cancelar; si sale limpio, su aviso pone la pantalla y el final del motor no la pisa. */
    @Volatile private var corteDeLaTablet: CorteDeLaCajera? = null
    /** Task 16 (DP7): registra un «Cobrado» del motor con el mismo POST `/fast` que la recuperación; las pruebas lo cambian. */
    @VisibleForTesting internal var registroDelMotor: suspend (AttemptId) -> RegistroDelFolio? = { folio ->
        val delProceso = motorDelProceso
        val recuperacion = recuperacionDeAprobados?.get()
        if (delProceso == null || recuperacion == null) null else RegistradorDelMotor(delProceso.libreta(), recuperacion).registrarYa(folio)
    }
    /** Bloque 2: la venta del motor quedó sólo por antena y la espera lo dice. El camino del SDK nunca lo pone. */
    val soloAntena: StateFlow<Boolean> = motorDelProceso?.soloAntena ?: MutableStateFlow(false)
    /** Bloque 2: lo que pide el lector del motor; mientras lee el chip, la espera cambia. Sin motor vale `Nada`. */
    internal val avisoDelLector: StateFlow<AvisoDelLector> = motorDelProceso?.avisoDelLector ?: MutableStateFlow(AvisoDelLector.Nada)

    // hz:b0c28cec:D20: con su resultado a la vista («Aprobado», error, recibo) una sesión que muere no saca a la cajera al PIN
    // hasta que sale de él. Se avisa en cada escritura (no en un colector, que se salta los intermedios).
    private val _state: MutableStateFlow<PaymentState> = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.EstadoQueAvisa(
        PaymentState.Idle,
    ) { nuevo ->
        if (pantallaDeCobro != 0L) paymentStateHolder.marcarResultadoALaVista(pantallaDeCobro, esResultadoALaVista(nuevo))
    }
    val state: StateFlow<PaymentState> = _state.asStateFlow()

    private fun esResultadoALaVista(estado: PaymentState): Boolean = estado is PaymentState.Success ||
        estado is PaymentState.Printing || estado is PaymentState.PrintError || estado is PaymentState.Error

    // 🔀 Payment flow origin (prevents cross-feature navigation leaks)
    private val _flowOrigin = MutableStateFlow(PaymentFlowOrigin.FAST)
    val flowOrigin: StateFlow<PaymentFlowOrigin> = _flowOrigin.asStateFlow()

    // 🧾 PaymentSession snapshot (read-only for now, used during incremental refactor)
    private var sessionSnapshot: PaymentSession = PaymentSession.empty()

    // ═══════════════════════════════════════════════════════════════════════════
    // MULTI-MERCHANT STATE
    // ═══════════════════════════════════════════════════════════════════════════

    // Available merchant accounts (reactive - updates from repository)
    private val _merchants = MutableStateFlow<List<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount>>(emptyList())
    val merchants: StateFlow<List<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount>> = _merchants.asStateFlow()

    // Currently active merchant account
    private val _currentMerchant = MutableStateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount?>(null)
    val currentMerchant: StateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount?> = _currentMerchant.asStateFlow()

    // 🧭 MERCHANT_ROUTING_RULES: eligibility result for the charge in progress (null until evaluated).
    // The merchant selector filters `merchants` by `eligibleMerchantAccountIds` (unless shouldShowAll),
    // and shows the "showing all accounts" banner when `showFallbackBanner` is true.
    private val _merchantRouting = MutableStateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility?>(null)
    val merchantRouting: StateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility?> = _merchantRouting.asStateFlow()

    // Loading state during merchant switch (3-5 seconds)
    private val _merchantSwitchingLoading = MutableStateFlow(false)
    val merchantSwitchingLoading: StateFlow<Boolean> = _merchantSwitchingLoading.asStateFlow()

    // Blocks duplicate tip/continue taps while merchant routing is being evaluated.
    // This is intentionally separate from merchantSwitchingLoading: no SDK switch or charge
    // has started yet, and the current PaymentState must remain unchanged until preparation ends.
    private val _isPreparingMerchantSelection = MutableStateFlow(false)
    val isPreparingMerchantSelection: StateFlow<Boolean> = _isPreparingMerchantSelection.asStateFlow()

    // Success/error message after merchant switch
    private val _merchantSwitchMessage = MutableStateFlow<String?>(null)
    val merchantSwitchMessage: StateFlow<String?> = _merchantSwitchMessage.asStateFlow()

    // 🥝 KIOSK: Hide merchant selector when admin has pre-configured a default merchant
    // This prevents customers from seeing multiple merchant accounts in kiosk mode
    private val _hideKioskMerchantSelector = MutableStateFlow(false)
    val hideKioskMerchantSelector: StateFlow<Boolean> = _hideKioskMerchantSelector.asStateFlow()

    // 📸 Step 4: TPV Settings for verification screen
    private val _tpvSettings = MutableStateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings?>(null)
    val tpvSettings: StateFlow<com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings?> = _tpvSettings.asStateFlow()

    // 🔢 PIN Entry feedback - asterisks from SDK ("", "*", "**", "***", "****")
    // READ-ONLY: Only observes what SDK emits, does NOT affect payment flow
    private val _pinEntryState = MutableStateFlow("")
    val pinEntryState: StateFlow<String> = _pinEntryState.asStateFlow()

    // 🔢 PIN Dialog visibility - true when SDK needs PIN input
    // Used to keep "Ingrese su PIN" visible even when asterisks are cleared
    private val _isPinDialogVisible = MutableStateFlow(false)
    val isPinDialogVisible: StateFlow<Boolean> = _isPinDialogVisible.asStateFlow()

    // 📧 Send receipt by email loading state
    private val _isSendingReceipt = MutableStateFlow(false)
    val isSendingReceipt: StateFlow<Boolean> = _isSendingReceipt.asStateFlow()

    // 🖨️ Receipt printing loading state (stays on Success screen, button changes to "Imprimiendo...")
    private val _isPrinting = MutableStateFlow(false)
    val isPrinting: StateFlow<Boolean> = _isPrinting.asStateFlow()

    // 🚦 Payment-in-progress guard (prevents multiple concurrent payment flows)
    // CRITICAL: Big companies (Square/Toast) use this pattern to prevent double-charge bugs
    // when users click payment button multiple times during slow network conditions
    private val _isPaymentInProgress = MutableStateFlow(false)
    val isPaymentInProgress: StateFlow<Boolean> = _isPaymentInProgress.asStateFlow()

    // 📧 Send receipt result message (for toast/snackbar display)
    private val _sendReceiptMessage = MutableStateFlow<String?>(null)
    val sendReceiptMessage: StateFlow<String?> = _sendReceiptMessage.asStateFlow()

    // 📸 Proof-of-sale (Serialized Inventory) - module active flag
    private val _isSerializedInventoryActive = MutableStateFlow(false)
    val isSerializedInventoryActive: StateFlow<Boolean> = _isSerializedInventoryActive.asStateFlow()
    private val _showProofOfSale = MutableStateFlow(false)
    val showProofOfSale: StateFlow<Boolean> = _showProofOfSale.asStateFlow()

    // 📱 PORTABILIDAD: Controls 1 vs 2 proof-of-sale photos (false=1 photo, true=2 photos)
    private val _isPortabilidad = MutableStateFlow(false)
    val isPortabilidad: StateFlow<Boolean> = _isPortabilidad.asStateFlow()

    // 📸 Proof-of-sale (bloque 0): la foto se encola en la cola durable y la pantalla ve el estado de cada ranura.
    // isUploadingProofOfSale = alguna ranura guardándose o esperando su fila (hasta 10 s). proofOfSaleComplete = cada
    // ranura requerida subida o guardada en la cola.
    private val proofSlots = ProofOfSaleSlots(
        scope = viewModelScope,
        queue = proofOfSaleQueue,
        isOnline = { connectionStateManager.isFullyConnected() },
        isPortabilidad = { _isPortabilidad.value },
    )
    val proofSlotStates: StateFlow<Map<ProofSlot, ProofSlotState>> = proofSlots.states
    val isUploadingProofOfSale: StateFlow<Boolean> = proofSlots.saving
    val proofOfSaleComplete: StateFlow<Boolean> = proofSlots.complete

    // 📸 C7: el campo del número en la vista previa de la foto (interruptor features.linkingNumber) y su aviso de repetido.
    private val _linkingNumberEnabled = MutableStateFlow(false)
    val linkingNumberEnabled: StateFlow<Boolean> = _linkingNumberEnabled.asStateFlow()
    val numberCapture: NumberCaptureController? = proofOfSaleRemote?.let { NumberCaptureController(it) }

    // 📱 Serialized item info for receipt (ICCID + category)
    private var _serialNumber: String? = null
    private var _categoryName: String? = null

    // 👤 Customer search for email receipt dialog
    private val _customerSearchState = MutableStateFlow<CustomerSearchState>(CustomerSearchState.Idle)
    val customerSearchState: StateFlow<CustomerSearchState> = _customerSearchState.asStateFlow()

    private val _recentCustomers = MutableStateFlow<List<Customer>>(emptyList())
    val recentCustomers: StateFlow<List<Customer>> = _recentCustomers.asStateFlow()

    private val _isLoadingRecentCustomers = MutableStateFlow(false)
    val isLoadingRecentCustomers: StateFlow<Boolean> = _isLoadingRecentCustomers.asStateFlow()

    // ═══════════════════════════════════════════════════════════════════════════

    // Track2 + EMV issuer country are stored in PaymentSession

    // ⭐ NEW: Payment context data for backend recording
    private var currentVenueId: String = ""  // Venue ID from auth context
    private var currentStaffId: String = ""  // Staff ID from auth context
    private var currentShiftId: String? = null  // Shift ID from current open shift (null if no shift)

    /**
     * 🔴 Candado de «cobro en efectivo en vuelo». El guard `as? SelectingMerchant` de
     * [processCashPayment] NO protege mientras `resolveCurrentShiftForPayment` espera por red:
     * cada toque pasa el guard, se estaciona y al resolver registra su PROPIO cobro
     * (SN00396, BAE MEZQUITAL, 2026-09-04: 5 Payment COMPLETED en 1.7 s desde la misma PAX,
     * referencias distintas y sin llave de idempotencia). El candado se toma SÍNCRONO antes
     * de lanzar la corrutina y se suelta en el `finally` del propio intento.
     *
     * ⚠️ A propósito NO lo limpian `resetPayment()` ni `cancelPayment()`: sólo lo suelta el
     * intento que lo tomó. Limpiarlo desde fuera reabriría justo la ventana que cierra —
     * el cajero cancela mientras el POST viaja y el siguiente toque cobra por segunda vez.
     */
    private val cobroEnEfectivoEnVuelo = java.util.concurrent.atomic.AtomicBoolean(false)

    // La referencia de efectivo vive en `features/payment/domain/ReferenciaDeEfectivo.kt` (la comparten la venta local de «Cobrar»).

    // 🪙 CRYPTO PAYMENT: Track pending B4Bit request for Socket.IO matching
    private var currentCryptoOperationKey: String?
        get() = cryptoSavedState["b2_crypto_operation_key"]
        set(value) { cryptoSavedState["b2_crypto_operation_key"] = value }
    private var currentCryptoRequestId: String? = null  // B4Bit request ID (for matching webhook callback)

    // 📡 SOCKET PAYMENT: Track source for sending result back via Socket.IO
    private var _paymentSource: String? = null  // "SOCKET" | null (remote charge pushed by another POS)
    private var _socketRequestId: String? = null  // Request ID for Socket.IO result callback
    // 🔒 Un VM = una solicitud (D.7, 2026-09-11): la PRIMERA llamada a [setSocketPaymentSource]
    // fija a quién pertenece este cobro (a una solicitud remota, o a ninguna si es local) y
    // ninguna llamada posterior lo cambia — ni tras [resetPayment]. Ver ahí el porqué.
    // [solicitudVinculada] recuerda el id fijado para reconocer el MISMO id sin alarma aunque
    // [_socketRequestId] ya se haya limpiado tras emitir.
    private var vinculoDeSolicitudFijado = false
    private var solicitudVinculada: String? = null
    // 🔒 D6 (2-nov): ¿la PRIMERA entrada de este VM fue remota? También con un id inválido, y también tras [resetPayment]: un
    // cobro del POS sin su identidad se rechaza, nunca se degrada a venta local. Lo lee [laIdentidadRemotaSigueIntacta].
    private var entradaOriginalRemota = false

    // 💸 REFUND SUPPORT: Refund context now stored in PaymentSession (no mutable field)

    // 📱 SERIALIZED SALE: Skip local order lookup is tracked in PaymentSession.orderContext
    private var isSkipReviewFlow: Boolean = false  // 🧪 Skip rating/tip (test payment / serialized sale)

    /**
     * 🪑 D9 (12-nov): la propina que el mesero escribió en «Mesas» ("50.00"), o null. Con ella puesta la sesión NO lleva
     * [PaymentFeature.TIP_COLLECTION] —ningún paso ni el «atrás» llevan a la pantalla de propina— y el paso que salta la
     * propina la usa en vez de "0.00". La pone sólo [submitAmountConPropinaYaElegida]; cada otra entrada y [resetPayment]
     * la apagan. La copia `production` de este archivo lleva lo mismo.
     */
    private var propinaYaElegida: String? = null

    // 📸 PRE-payment verification data stored in PaymentSession.verificationContext

    // ⚡ Performance optimization flags (1GB RAM devices)
    private var pinDialogFlowsStarted = false  // Track if PIN dialog collectors are running
    private var merchantsLoaded = false  // Track if merchants have been loaded

    // ═══════════════════════════════════════════════════════════════════════════
    // 🔴 OBSERVADOR DE FASES — independiente de la pantalla (Testarudo, 8-sep-2026)
    // ═══════════════════════════════════════════════════════════════════════════
    // Ver PaymentPhaseTracker.kt para el porqué. Aquí sólo va el cableado.

    /** Reloj MONOTÓNICO. `@VisibleForTesting` para poder moverlo a mano en pruebas. */
    @VisibleForTesting
    internal var monotonicClockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /**
     * El observador corre FUERA del hilo del flujo de pago a propósito: si el kernel
     * EMV bloquea su hilo —la hipótesis del atasco— un observador en ese mismo hilo
     * se quedaría dormido justo cuando hace falta.
     */
    @VisibleForTesting
    internal var phaseObserverDispatcher: CoroutineDispatcher = Dispatchers.Default

    @VisibleForTesting
    internal val paymentPhaseTracker = PaymentPhaseTracker(clock = { monotonicClockMs() })

    private val _processingClock = MutableStateFlow<ProcessingClock?>(null)

    /** Reloj INFORMATIVO de la pantalla: segundos + mensaje que depende SÓLO de la fase. */
    val processingClock: StateFlow<ProcessingClock?> = _processingClock.asStateFlow()

    private var phaseObserverJob: Job? = null

    @VisibleForTesting
    internal fun startPhaseObserver() {
        phaseObserverJob?.cancel()
        phaseObserverJob = viewModelScope.launch(phaseObserverDispatcher) {
            while (isActive) {
                delay(PHASE_OBSERVER_TICK_MS)
                // Reloj INFORMATIVO: se apaga solo cuando no hay ninguna llamada al SDK
                // en vuelo, así que nunca inventa segundos sobre una pantalla quieta.
                _processingClock.value = paymentPhaseTracker.snapshot()?.toProcessingClock()

                // 🔴 UN evento por intento, y la compuerta la comparte con el detector
                // de la pantalla (reportProcessingTimeoutIfNeeded): quien llegue primero
                // reporta, el otro se calla. Sin esto serían dos eventos por atasco.
                val reporte = paymentPhaseTracker.evaluateStall() ?: continue
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext
                    .recordPaymentPhaseStall(reporte)
                // Timber.w deja BREADCRUMB, no non-fatal (sólo Timber.e lo hace en
                // CrashReportingTree): el recordException lo manda la línea de arriba,
                // una sola vez.
                Timber.w(
                    "⚠️ [Payment/Phase] ${reporte.phase.name} lleva ${reporte.elapsedInPhaseSeconds}s " +
                        "(intento ${reporte.elapsedInAttemptSeconds}s, flow=${reporte.flowOrigin}) " +
                        "| fases=${reporte.trace} | callbacks=${reporte.callbackTrace} " +
                        "| últimoCallback=${reporte.lastCallback ?: "ninguno"} " +
                        "respuesta=${reporte.lastCallbackResponse ?: "SIN_RESPONDER"}"
                )
            }
        }
    }

    private fun stopPhaseObserver() {
        phaseObserverJob?.cancel()
        phaseObserverJob = null
        paymentPhaseTracker.endAttempt()
        _processingClock.value = null
    }


    // 🔄 Receipt-on-reconnect: stores inputs needed to re-call recordPaymentUseCase after connectivity restored
    // Set in onFailure branch of handlePaymentSuccess; cleared on success, resetPayment, or new payment start
    private data class PendingReceiptRetry(
        val context: PaymentContext,
        val cardDetails: CardDetails,
        val authorizationNumber: String,
        val referenceNumber: String,
        val orderIdForFlow: String?
    )
    private var pendingReceiptRetry: PendingReceiptRetry? = null

    // 🥝 KIOSK MODE: Deferred cash payment recording (McDonald's/Cinépolis pattern)
    // When true, cash payments go to AwaitingCashConfirmation state instead of recording immediately
    // Staff must confirm they received cash before payment is recorded
    // 🥝 Kiosk mode state is stored in PaymentSession

    // 🔒 CRITICAL: Signal when merchants are fully loaded (prevents race condition)
    // Used by skipTip()/submitTip() to await merchants before reading _merchants.value
    private var merchantsLoadingDeferred = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var merchantSelectionPreparationJob: Job? = null
    private var merchantSelectionPreparationGeneration = 0L

    // ⚙️ TPV Settings: Expose showReceiptScreen for PaymentSuccessContent
    val showReceiptScreen: Boolean
        get() = tpvSettingsRepository.getCurrentSettings().showReceiptScreen
    val canPrintReceipt: Boolean
        get() = runCatching {
            BuildConfig.ENABLE_PAX_SDK && printerManager.isPrinterAvailable()
        }.getOrElse { error ->
            Timber.w(error, "🖨️ [PaymentViewModel] Printer capability check failed; disabling print action")
            false
        }

    // ═══════════════════════════════════════════════════════════════════════════
    // EMV TAG EXTRACTION USE CASES
    // ═══════════════════════════════════════════════════════════════════════════
    // These use cases are required to extract ALL 23 EMV tags that Blumon requires
    // according to pure.json: addTagObjList specification
    //
    // Hierarchy: GetTagValueUseCase → GetEmvTagTlvUseCase → GetEmvTagListUseCase

    private val getTagValueUseCase: GetTagValueUseCase by lazy {
        GetTagValueUseCase(transProcessRepository)
    }

    private val getEmvTagTlvUseCase: GetEmvTagTlvUseCase by lazy {
        GetEmvTagTlvUseCase(getTagValueUseCase)
    }

    private val getEmvTagListUseCase: GetEmvTagListUseCase by lazy {
        GetEmvTagListUseCase(getEmvTagTlvUseCase)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // CARD TYPE DETECTION (CHIP vs CONTACTLESS)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 🔴 Tras un rechazo del KERNEL contactless (denegada · pide contacto · sin aplicación), el
     * siguiente `StartDetectCard` abre el lector SIN PICC (sólo chip y banda): volver a acercar la
     * misma tarjeta sólo la rechazaría otra vez (Testarudo 2026-09-07: cuatro toques por venta).
     * Se CONSUME en el siguiente intento y se limpia en `resetPayment()` y `cancelPayment()`, para
     * que nunca contamine la venta del siguiente cliente. Ver [ContactlessKernelResult].
     */
    private var chipOnlyOnNextDetect = false

    /**
     * Card type detected by StartDetectCardUseCase
     */
    private enum class CardType {
        MAG,        // Magnetic stripe card (swipe)
        ICC,        // Chip card (insert)
        PICC,       // Contactless card (tap) - RFID/NFC
        UNKNOWN     // Detection failed or unsupported type
    }

    /**
     * Map EReaderType (from SDK) to CardType
     *
     * EReaderType values from PAX SDK:
     * - EReaderType.MAG = Magnetic stripe
     * - EReaderType.ICC = Chip card
     * - EReaderType.PICC = Contactless (NFC)
     * - EReaderType.MAG_ICC_PICC = Auto-detect all types
     */
    private fun mapReaderTypeToCardType(readerType: EReaderType?): CardType {
        return when (readerType) {
            EReaderType.MAG -> CardType.MAG
            EReaderType.ICC -> CardType.ICC
            EReaderType.PICC -> CardType.PICC
            else -> CardType.UNKNOWN
        }
    }

    /** D666: el número de esta pantalla de cobro; al morir sólo suelta las banderas si ninguna nació después. */
    private val pantallaDeCobro = paymentStateHolder.entraPantallaDeCobro()

    /**
     * 6a2254 (founder, 24-nov: el freno mínimo): el «Error registrando pago en efectivo» que publicó [processCashPayment], con la
     * cuenta de ese cobro. El colector del estado pone la marca en [PaymentStateHolder] mientras la pantalla muestra ESE error.
     */
    @Volatile private var errorDeEfectivoSinRegistro: Pair<PaymentState.Error, String>? = null

    init {
        Timber.d("🎬 [PaymentViewModel] Initialized")

        // 🔧 Blumon SDK init is now triggered after login (see LoginViewModel.initializeBlumonSDK)
        // This gives ~10-15 seconds head start before user opens payment screen
        // If SDK is not ready when user starts payment, we await it in startPayment()

        collectSocketEvents()  // 🔌 Listen to real-time Socket.IO events
        observeSocketPaymentResult()  // 📡 Send result back via Socket.IO if source=SOCKET

        // 📸 Step 4: Load TPV settings for verification screen
        loadTpvSettings()

        // 📦 Observe modules for Serialized Inventory proof-of-sale
        observeModules()

        // 🚦 Keep global critical-operation guard synced with payment flow state
        observePaymentFlowCriticalGuard()

        // 🔄 Receipt-on-reconnect + offline-queue sync on connection restored
        listenToConnectionRestored()

        // 💵 D2: «Método de pago» sigue a la conexión (sólo efectivo ⇄ tarjeta)
        vigilarMotivoSinTarjeta()

        // 🧾 hz:6e9bf65f:D12: el éxito de un efectivo en cola se entera cuando la cola lo registra
        vigilarEfectivoEnCola()

        // 🔒 CLOSE the MONEY WINDOW on any RESOLVED state. The window is OPENED imperatively
        // at the two authorization call sites (performOnlineAuthorization /
        // performRefundAuthorization) — never from here.
        //
        // ⚠️ Do NOT "simplify" this to `setCharging(s is PaymentState.Processing)`. Processing
        // is ALSO used for four PRE-CARD setup steps ("Iniciando pago...", "Configurando
        // sistema de pago...", "Sincronizando orden...", "Configurando cuenta ...") that run
        // before any card exists. Gating on Processing refuses POS cancels during those
        // seconds — exactly when a cashier cancels — and the cancel event is then LOST
        // (SharedFlow, no replay; RemotePaymentCoordinator already cleared its requestId),
        // leaving the terminal stranded on "insert card" holding the server slot until the
        // 300s timeout. Money-safety must not cost a stranded terminal on the common path.
        //
        // Keeping the window open across every Processing message between the auth call and a
        // resolved state means it also covers RECORDING the result — killing the screen there
        // orphans a charge just as badly as killing it mid-authorization.
        //
        // 🚦 SECOND, WIDER signal — "is a charge attempt WORKING?" — for the remote-payment BUSY guard
        // in AppNavigation. Deliberately NOT the same predicate as the money window above; the two
        // answer opposite questions and must never be merged:
        //   • money window (narrow): only while an authorization can reach the host → refuse a cancel.
        //   • charge active (wide): any non-RESOLVED state → refuse a SECOND charge.
        // Using the narrow one for BUSY would let a second POS charge hijack a terminal that is
        // waiting for a card; using the wide one for CANCEL brings back the stranded-terminal bug.
        // RESOLVED (= free) is only Idle/Success/Error/PrintError — a receipt or error left on
        // screen is NOT a busy terminal. Everything else (entering amount, rating, tip, merchant
        // selection, detecting card, processing, verifying) IS an active attempt.
        // 🔴 `Success` is handled SPECIALLY here — do NOT fold it into `resolved`.
        // `_state.value = PaymentState.Success(...)` is published the instant the host approves
        // the card — BEFORE the payment is recorded (and before the offline-queue fallback, which
        // is ALSO viewModelScope-bound). Treating Success as "free" told both guards the terminal
        // was idle while the recording HTTP call was still in flight; a POS charge or cancel then
        // popped this screen → viewModelScope cancelled → record AND queue both died → money moved
        // with no record and no alert. Refunds are worse: they have NO offline queue at all.
        //
        // ⚠️ CONTRACT — read before adding a Success site: whoever publishes a Success that is
        // followed by a recording call MUST set `recordingInFlight = true` BEFORE the publish, on
        // the same thread, and MUST release it in a `finally`. This collector runs on a DIFFERENT
        // thread than the publisher (`continuePaymentFlow` = launch(Dispatchers.IO)), so claiming
        // the flag *after* the publish is a race: the collector can observe Success while the flag
        // is still false, take the `!recordingInFlight` branch below, declare the terminal free
        // mid-record, and never be woken again to correct it. `@Volatile` gives visibility, NOT
        // ordering — only claim-before-publish closes that window.
        // Error/PrintError/Idle are genuinely terminal — no money work follows them.
        viewModelScope.launch {
            state.collect { s ->
                // 6a2254: la marca de «error de registro del efectivo de la cuenta X» sigue a lo que la pantalla MUESTRA. Se pone
                // ANTES de soltar la bandera de cobro activo (sin hueco entre las dos) y se quita con cualquier otro estado:
                // Reintentar, Cancelar, reiniciar. Al morir la pantalla la quita onCleared.
                val efectivo = errorDeEfectivoSinRegistro
                if (efectivo != null && s == efectivo.first) {
                    paymentStateHolder.marcarEfectivoSinRegistro(pantallaDeCobro, efectivo.second)
                } else {
                    paymentStateHolder.quitarEfectivoSinRegistro(pantallaDeCobro)
                }
                if (authorizationUnresolved && s is PaymentState.Error) {
                    // 🔓 D26 (22-nov, Testarudo): en la DUDA con el SDK ya regresado y sin aprobación conocida, la pantalla no aparta la
                    // terminal: aparta su VENTA (el SERVIDOR cerca la orden sin desenlace y la libreta la cerca con dinero conocido).
                    // Con la bandera arriba la bandeja nunca certificaba el cese y la terminal contestaba «viva» hasta reiniciar.
                    // «Cobrado. Sincronización pendiente» (aprobado) sigue apartando, como siempre.
                    if (authorizationReturned && !authorizationApproved) paymentStateHolder.setChargeAttemptActive(false)
                    showUnresolvedAuthorization()
                    return@collect
                }
                val resolved = s is PaymentState.Idle ||
                    s is PaymentState.Error ||
                    s is PaymentState.PrintError
                if (resolved) {
                    // Al lector colgado sólo lo suelta «Reiniciar»: mientras se vea ese botón, un cobro del POS no puede quitar la pantalla.
                    paymentStateHolder.setChargeAttemptActive((s as? PaymentState.Error)?.showRestartButton == true)
                    paymentStateHolder.setCharging(false)
                } else if (s !is PaymentState.Success) {
                    // Working (entering amount, rating, tip, merchant, detecting card, processing…)
                    paymentStateHolder.setChargeAttemptActive(true)
                    // The money window is opened imperatively at the authorization call sites; it
                    // must NOT be re-opened here, and it closes as soon as we are back at a step
                    // where no authorization can be in flight.
                    if (s is PaymentState.EnteringAmount || s is PaymentState.DetectingCard) {
                        paymentStateHolder.setCharging(false)
                    }
                } else if (!recordingInFlight) {
                    // Success with NO recording coroutine running (cash and the other Success
                    // sites that never call handlePaymentSuccess — there are ~13 Success sites but
                    // only 3 record through it). Nothing owns the flags, so close them here or the
                    // terminal would refuse every future POS charge until an app restart.
                    // hz:6e9bf65f:D8: sólo si no hay una pantalla de cobro más nueva: el recibo del motor puede llegar con ésta tapada.
                    paymentStateHolder.soltarBanderasDe(pantallaDeCobro, soltarVentanaDelDinero = true)
                }
                // Success WITH recordingInFlight: leave both flags alone — handlePaymentSuccess's
                // `finally` owns them until the record (or its offline-queue fallback) is done.
            }
        }
    }

    /**
     * 📸 Load TPV settings (used for Step 4 verification screen configuration).
     */
    private fun loadTpvSettings() {
        viewModelScope.launch {
            try {
                val settings = tpvSettingsRepository.getCurrentSettings()
                _tpvSettings.value = settings
                Timber.d("📸 [TPV Settings] Loaded | showVerificationScreen=${settings.showVerificationScreen} | requirePhoto=${settings.requireVerificationPhoto} | requireBarcode=${settings.requireVerificationBarcode}")
            } catch (e: Exception) {
                Timber.e(e, "📸 [TPV Settings] Failed to load settings")
            }
        }
    }

    /**
     * 📦 Observe enabled modules (Serialized Inventory)
     */
    private fun observeModules() {
        viewModelScope.launch {
            modulesRepository.modules.collect { modules ->
                val isActive = modules.any {
                    it.moduleCode == ModulesRepository.MODULE_SERIALIZED_INVENTORY && it.active
                }
                val previous = _isSerializedInventoryActive.value
                _isSerializedInventoryActive.value = isActive
                _linkingNumberEnabled.value = modules.linkingNumberEnabled()
                if (previous != isActive) {
                    updateSessionSnapshot(reason = "modulesUpdated")
                }
            }
        }
    }

    private fun observePaymentFlowCriticalGuard() {
        viewModelScope.launch {
            _isPaymentInProgress.collect { inProgress ->
                criticalNetworkOperationManager.setPaymentFlowInProgress(inProgress)
            }
        }
    }

    /**
     * 🔄 Listen to Connection Restored Events (Toast/Square POS pattern)
     *
     * **Behavior (1) — Receipt-on-reconnect:**
     * If the success screen is showing with receipt == null (backend recording failed while offline)
     * and connectivity is restored, re-call recordPaymentUseCase with the same idempotency key.
     * The backend deduplicates via (venueId, idempotencyKey) so this is always safe.
     * On success, updates the live PaymentState.Success so the QR loads and WhatsApp/Email work.
     *
     * **Behavior (2) — Sync-on-reconnect:**
     * Triggers an immediate offline-queue sync so queued payments record in seconds
     * instead of waiting up to 15 minutes for the periodic WorkManager job.
     */
    private fun listenToConnectionRestored() {
        viewModelScope.launch {
            connectionEventManager.connectionRestoredEvents.collect { event ->
                Timber.i("🔄 [PaymentViewModel] Connection restored after ${event.attemptsBeforeReconnection} attempts")

                // Behavior (2): Trigger immediate offline-queue sync
                PaymentSyncScheduler.runNow(appContext)
                Timber.i("🔄 [PaymentViewModel] Immediate offline-queue sync requested")

                // Behavior (1): Re-attempt backend recording if success screen shows blank QR
                val retry = pendingReceiptRetry
                // na16c21f: también con «No se pudo imprimir» abierto (su éxito guardado sin recibo).
                val exitoSinRecibo = exitoVisible(_state.value)?.takeIf { it.receipt == null }
                if (retry != null && exitoSinRecibo != null) {
                    Timber.i("🔄 [PaymentViewModel] Re-attempting backend recording for pending receipt | ref=${retry.referenceNumber}")
                    try {
                        // 🔴 NonCancellable: si el proceso muere/la pantalla se abandona a
                        // media espera (recordPaymentUseCase reintenta hasta 5 veces con
                        // backoff, ~67.5s peor caso), la llamada NO debe abortarse a medio
                        // camino — sin esto el cobro puede saltarse la cola offline por
                        // completo: dinero cobrado, sin registro, sin fila en la cola.
                        val result = withContext(NonCancellable) {
                            recordPaymentUseCase(
                                context = retry.context,
                                cardDetails = retry.cardDetails,
                                authorizationNumber = retry.authorizationNumber,
                                referenceNumber = retry.referenceNumber,
                            )
                        }
                        result.onSuccess { receipt ->
                            Timber.i("✅ [PaymentViewModel] Receipt recovered on reconnect | paymentId=${receipt.paymentId}")
                            applyRecordedReceiptToSuccessState(
                                receipt = receipt,
                                cardDetails = retry.cardDetails,
                                referenceNumber = retry.referenceNumber,
                                orderIdForFlow = retry.orderIdForFlow,
                                llave = retry.context.idempotencyKey,
                            )
                            // Codex r2 #1 (encargo 1df453): sólo si sigue siendo ESTE reintento; el cobro siguiente pudo dejar el suyo.
                            if (pendingReceiptRetry === retry) pendingReceiptRetry = null
                        }.onFailure { error ->
                            Timber.w("⚠️ [PaymentViewModel] Receipt retry failed on reconnect (will retry next reconnect): ${error.message}")
                            // Leave pendingReceiptRetry intact — will retry on next reconnect event
                            // The periodic queue worker is the backstop
                        }
                    } catch (e: CancellationException) {
                        // CancellationException es RuntimeException en Kotlin: relanzar ANTES
                        // del catch(Exception) general, o se traga y rompe la cancelacion
                        // estructurada.
                        throw e
                    } catch (e: Exception) {
                        Timber.e(e, "❌ [PaymentViewModel] Unexpected error during receipt retry on reconnect")
                    }
                }
            }
        }
    }

    /**
     * 🎫 Apply a successfully recorded receipt to the current PaymentState.Success.
     *
     * Extracted from handlePaymentSuccess onSuccess branch to enable reuse from
     * listenToConnectionRestored() (receipt-on-reconnect path). The happy-path behavior
     * is byte-identical to the original inline code.
     *
     * @param receipt       PaymentReceipt returned by recordPaymentUseCase
     * @param cardDetails   CardDetails used in the payment
     * @param referenceNumber Blumon reference number
     * @param orderIdForFlow Order ID if this was an order payment, null for fast payment
     */
    private suspend fun applyRecordedReceiptToSuccessState(
        receipt: com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt,
        cardDetails: CardDetails,
        referenceNumber: String,
        orderIdForFlow: String?,
        /** Codex r1 #1: el attemptId del cobro de ESTE recibo; si ya no está en pantalla, no se aplica. */
        llave: String?,
    ) {
        // na16c21f (encargo 1df453): al éxito que se ve, también si «No se pudo imprimir» está abierto (al que guarda). Se
        // vuelve a leer DESPUÉS de cargar la orden (Codex r1 #2): mientras tanto la pantalla pudo cambiar.
        if (exitoVisible(_state.value) == null) return
        val orderData = loadOrderData(orderIdForFlow)
        alExitoVisible(llave) { currentState ->
            currentState.copy(
                receipt = receipt,
                cardDetails = cardDetails,
                referenceNumber = referenceNumber,
                orderId = orderIdForFlow,
                orderNumber = getOrderNumberForFlow(),
                orderItems = orderData?.items,
                remainingBalance = orderData?.remainingBalance,
                discountAmount = orderData?.discountAmount?.toPlainString(),
                // 🚨 A real recorded receipt just arrived (e.g. via listenToConnectionRestored's
                // reconnect retry) — clear any earlier "lost record" alarm, it's resolved now.
                recordingLostMessage = null,
                // 🟡 Same reasoning: a queued-but-recovered payment just synced — the "pending
                // sync" note no longer applies.
                pendingSyncMessage = null,
                aprobacionSinGuardar = false,
                sesionCerradaSinRegistrar = false,
            )
        }
        run {
            Timber.d("🎫 [Receipt] Updated Success state with receipt | URL=${receipt.receiptUrl}")
            Timber.d("🎫 [Receipt] Card: ${cardDetails.cardBrand} | Entry: ${cardDetails.entryMode}")

            // 🐛 DEBUG: Verify the state was actually updated
            val updatedState = exitoVisible(_state.value)
            if (updatedState != null) {
                Timber.d("🐛 [DEBUG] Confirmed state update | receipt is ${if (updatedState.receipt != null) "NOT NULL" else "NULL"}")
            }
        }
    }

    /**
     * 🚨 MONEY-SAFETY: compute the alarmed [PaymentState.Success] for when a Blumon card
     * charge succeeded but NEITHER the backend recording NOR the local offline queue could
     * capture it (see [handlePaymentSuccess]'s queue-enqueue `onFailure` branch — the ONLY
     * caller). Pure function: the caller supplies the CURRENT `_state.value` read fresh at
     * the moment of failure — by the time backend recording AND the queue write both fail,
     * the cashier may already have navigated away (Success is published optimistically the
     * instant the card is approved, seconds before this can possibly resolve), so this must
     * never assume the Success it originally saw is still live. Returns null when it isn't —
     * nothing to alarm; `pendingReceiptRetry` / `listenToConnectionRestored()` remain the only
     * backstop in that case.
     *
     * Never returns [PaymentState.Error] — the charge genuinely succeeded; telling the cashier
     * it failed would invite a double charge, which is exactly what the offline-queue fallback
     * exists to prevent. This is deliberately narrower and worse than the "queued, will
     * self-heal" case AngelPayPaymentViewModel.handleRecordFailure renders in amber: here there
     * is no queue row anywhere, so nothing self-heals without a supervisor acting on
     * [referenceNumber].
     *
     * @param current The live `_state.value` at the moment the queue failure resolved.
     * @param referenceNumber Blumon reference — the ONLY thread back to this sale once neither
     *   the backend nor the local queue has a row for it. Rendered in the amber banner.
     */
    @VisibleForTesting
    internal fun buildRecordingLostState(
        current: PaymentState,
        referenceNumber: String
    ): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            // D13 (ff3278): el aviso ámbar de «no se pudo guardar, se está registrando» ya no aplica: esta alarma lo reemplaza.
            pendingSyncMessage = null,
            aprobacionSinGuardar = false,
            sesionCerradaSinRegistrar = false,
            recordingLostMessage = "El cobro con tarjeta SÍ se realizó, pero Avoqado no pudo registrarlo " +
                "(ni en el servidor ni en la cola local de este equipo). NO vuelvas a cobrar. Avisa al " +
                "supervisor con la referencia $referenceNumber para reconciliar el pago manualmente."
        )
    }

    /**
     * 🟡 MONEY-SAFETY: compute the "queued, will self-heal" [PaymentState.Success] for when a
     * Blumon card charge succeeded, backend recording failed, but the LOCAL OFFLINE QUEUE
     * captured it (see [handleOfflineQueueOutcome]'s `queueResult.onSuccess` branch — the ONLY
     * caller). Pure function, same shape and same "may have navigated away" caveat as
     * [buildRecordingLostState] — see that kdoc for why the caller always re-reads `_state.value`
     * fresh instead of trusting a captured reference, and why this returns null (nothing to
     * update) when the live state has already moved on.
     *
     * Unlike [buildRecordingLostState], this is the COMMON case (queue almost always succeeds —
     * enqueue only fails on disk-full/DB-locked) and it self-heals: `PaymentSyncWorker` or
     * `listenToConnectionRestored()`'s reconnect retry will record it automatically, at which
     * point `applyRecordedReceiptToSuccessState` clears this flag back to null. See
     * [PaymentState.Success.pendingSyncMessage] kdoc for the full state-vs-flag rationale.
     *
     * @param current The live `_state.value` at the moment the queue enqueue resolved.
     * @param referenceNumber Blumon reference — what a supervisor reconciles with while the sync
     *   is still pending. Rendered in the amber note (embedded in the message, matching
     *   [buildRecordingLostState]'s own style — this screen has no separate "Ref:" row).
     */
    @VisibleForTesting
    internal fun buildPendingSyncState(
        current: PaymentState,
        referenceNumber: String
    ): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            aprobacionSinGuardar = false,
            sesionCerradaSinRegistrar = false,
            pendingSyncMessage = "El cobro con tarjeta se realizó correctamente. Avoqado no pudo registrarlo " +
                "de inmediato, pero quedó en cola en este equipo y se completará solo en cuanto haya " +
                "conexión — no necesitas hacer nada. NO vuelvas a cobrar. Referencia: $referenceNumber"
        )
    }

    /**
     * 🔴 D3 (encargo 9308a7): el banco aprobó, pero la sesión se cerró antes de registrar. Se dice tal cual: SÍ se cobró,
     * quedó en este equipo y se registra al volver a entrar. Ámbar como [buildPendingSyncState], nunca rojo: no falló.
     */
    @VisibleForTesting
    internal fun buildPendingLoginState(
        current: PaymentState,
        referenceNumber: String
    ): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            aprobacionSinGuardar = false,
            // na783d44: no hay fila en la cola; la registra la recuperación al volver a entrar. La prueba de venta lo dice así.
            sesionCerradaSinRegistrar = true,
            pendingSyncMessage = "El cobro con tarjeta SÍ se hizo. Se cerró la sesión antes de registrarlo en Avoqado: " +
                "quedó guardado en este equipo y se registrará solo cuando alguien vuelva a entrar con su PIN. " +
                "NO vuelvas a cobrar. Referencia: $referenceNumber"
        )
    }

    /**
     * 🔴 D13 (encargo ff3278): el banco APROBÓ y la libreta de este equipo no pudo guardarlo (la base falló). Se dice tal cual,
     * en ámbar como [buildPendingSyncState] (no falló el cobro): SÍ se cobró, y si la app se cierra antes de registrarlo este
     * equipo no lo recordaría. Lo quitan el recibo registrado o la cola, igual que los demás avisos.
     */
    @VisibleForTesting
    internal fun buildApprovalNotSavedState(
        current: PaymentState,
        referenceNumber: String
    ): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            aprobacionSinGuardar = true,
            sesionCerradaSinRegistrar = false,
            pendingSyncMessage = "El cobro con tarjeta SÍ se hizo, pero este equipo no pudo guardarlo. Se está registrando en " +
                "Avoqado: NO vuelvas a cobrar y no cierres la app hasta que termine. Referencia: $referenceNumber"
        )
    }

    /** D13: la aprobación ya quedó guardada (p. ej. al escribir AUTORIZADO): se quita SÓLO el aviso de D13, nunca otro. */
    @VisibleForTesting
    internal fun clearApprovalNotSavedState(current: PaymentState): PaymentState.Success? {
        if (current !is PaymentState.Success || !current.aprobacionSinGuardar) return null
        return current.copy(pendingSyncMessage = null, aprobacionSinGuardar = false)
    }

    /**
     * D13 (Codex r7 #2): la copia del éxito que guarda «No se pudo imprimir» se tomó ANTES de esperar a la impresora; si mientras
     * tanto la aprobación quedó a salvo, el aviso de D13 de esa copia ya no es cierto y no se repone.
     */
    private fun exitoParaElErrorDeImpresion(copia: PaymentState.Success): PaymentState.Success =
        if (copia.aprobacionSinGuardar && sessionSnapshot.paymentAttemptId?.let(paymentAttemptLedger::aprobacionPendienteDeGuardar) != true)
            clearApprovalNotSavedState(copia) ?: copia
        else copia

    /** na16c21f: el mismo cobro (autorización, importe y si es devolución), aunque ya traiga recibo o cambie su aviso. */
    private fun esElMismoCobro(a: PaymentState.Success, b: PaymentState.Success): Boolean =
        a.authCode == b.authCode && a.amount == b.amount && a.isRefund == b.isRefund

    /** na16c21f: el éxito que se ve, o el que «No se pudo imprimir» guarda para regresar a él; null si no hay ninguno. */
    private fun exitoVisible(estado: PaymentState): PaymentState.Success? = when (estado) {
        is PaymentState.Success -> estado
        is PaymentState.PrintError -> estado.previousState
        else -> null
    }

    /** hz:6e9bf65f:D12: el éxito a la vista, sólo si es un cobro en EFECTIVO que todavía no tiene su recibo. La tarjeta se completa por su cuenta. */
    private fun efectivoSinRecibo(estado: PaymentState): PaymentState.Success? =
        exitoVisible(estado)?.takeIf { it.receipt == null && !it.isRefund && it.cardDetails?.isCash == true }

    /**
     * 🧾 hz:6e9bf65f:D12: un cobro en efectivo que quedó en la cola se registra solo al volver el internet, pero su pantalla seguía en
     * «Ticket pendiente» (o cargando el QR). Mientras ESE éxito siga a la vista se vigila su fila; al salir, el flatMapLatest deja de vigilar.
     * Se vigila en Unconfined, como en la Nexgo (pedir Main al crear la pantalla tronaba las pruebas), y se escribe en Main, como todos los que
     * cambian la pantalla: así «Cerrar» de «No se pudo imprimir», que lee el éxito y luego lo escribe, no pisa el recibo que llega en ese instante.
     */
    private fun vigilarEfectivoEnCola() {
        viewModelScope.launch(Dispatchers.Unconfined) {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            _state.map { efectivoSinRecibo(it)?.referenceNumber }.distinctUntilChanged()
                .flatMapLatest { ref ->
                    if (ref == null) emptyFlow()
                    else paymentQueueRepository.observarEstadoDeVenta(ref)
                        .catch { Timber.w(it, "🧾 [Efectivo en cola] No se pudo vigilar la fila; el éxito se queda como está") }
                }
                .collect { fila -> if (fila != null) withContext(Dispatchers.Main.immediate) { mostrarEfectivoRegistrado(fila) } }
        }
    }

    /**
     * Sólo si la fila es ESTA venta y subió limpia (misma llave, monto y propina). El recibo es el que trajo quien la subió; si esta terminal no
     * lo recibió, va vacío: la pantalla dice que ya quedó registrada, sin inventar un QR. También con «No se pudo imprimir» encima.
     */
    private fun mostrarEfectivoRegistrado(fila: com.jaac.avoqado_tpv.features.payment.domain.repository.EstadoEnCola) = _state.update { estado ->
        val exito = efectivoSinRecibo(estado) ?: return@update estado
        val llave = ventaLocal?.llave ?: sessionSnapshot.paymentAttemptId ?: return@update estado
        val propina = exito.tipAmount?.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val monto = exito.amount.toBigDecimalOrNull()?.subtract(propina) ?: return@update estado // `amount` ya trae la propina
        if (!fila.esElEfectivoRegistrado(llave, monto.toPlainString(), propina.toPlainString())) return@update estado
        val recibo = paymentQueueRepository.reciboDe(llave) ?: PaymentReceipt("", "", "", monto, propina)
        if (!recibo.veredictoDelServidor.esVentaNormal) return@update estado
        val registrado = exito.copy(receipt = recibo, pendingSyncMessage = null)
        if (estado is PaymentState.PrintError) estado.copy(previousState = registrado) else registrado
    }

    /** na16c21f (Codex r1 #1): ¿la llave (attemptId) es la del cobro o la devolución que está en pantalla? */
    private fun esLaLlaveEnPantalla(llave: String): Boolean =
        llave == sessionSnapshot.paymentAttemptId || llave == sessionSnapshot.refundAttemptId

    /**
     * na16c21f (encargo 1df453): aplica un cambio (recibo registrado, aviso de cola, alarma, sesión cerrada…) al éxito que se
     * ve. Si está abierto «No se pudo imprimir», se aplica al éxito que ese aviso guarda, sin cerrarlo: antes se perdía y
     * «Cerrar» regresaba la copia vieja, sin recibo ni QR, o con un aviso que ya no aplicaba.
     *
     * Codex r1 #1: con `llave`, sólo si ese cobro sigue en pantalla. Un resultado tardío de un cobro que ya se cerró (un reset,
     * el kiosco que se reinicia solo) no se pega al éxito del SIGUIENTE cobro. Sin llave (caminos sin attemptId) queda como antes.
     */
    private fun alExitoVisible(llave: String?, cambio: (PaymentState.Success) -> PaymentState.Success?) {
        if (llave != null && !esLaLlaveEnPantalla(llave)) {
            Timber.w("🎫 [Pantalla] Un resultado tardío de otro cobro (llave=$llave) no se aplica al que está en pantalla")
            return
        }
        when (val actual = _state.value) {
            is PaymentState.Success -> cambio(actual)?.let { _state.value = it }
            is PaymentState.PrintError -> cambio(actual.previousState)?.let { _state.value = actual.copy(previousState = it) }
            else -> Unit
        }
    }

    /**
     * na16c21f (encargo 1df453): «No se pudo imprimir» guarda el éxito VIGENTE, no la copia de antes de esperar a la impresora:
     * mientras tanto pudo llegar el registro (recibo y QR) o cambiar su aviso, y «Cerrar» los borraba. Si ya hay otro «No se
     * pudo imprimir» abierto (recibo y comanda a la vez, Codex r1 #2), se toma el éxito que ése guarda. Y si la pantalla ya es
     * de OTRO cobro (Codex r1 #1: un reset, el kiosco), no se reabre el anterior encima.
     *
     * @param llave el attemptId de la VENTA tomado al tocar «Imprimir» (null en una devolución o sin attemptId: ahí decide la
     *   comparación por autorización, importe y tipo).
     */
    private fun mostrarErrorDeImpresion(mensaje: String, copia: PaymentState.Success, llave: String?, deRecibo: Boolean = false) {
        val visible = exitoVisible(_state.value)
        // Codex r2 #1: sin éxito en pantalla (reset, otra pantalla) tampoco se reabre la copia vieja.
        val otroCobro = visible == null || (if (llave != null) !esLaLlaveEnPantalla(llave) else !esElMismoCobro(visible, copia))
        if (otroCobro) {
            Timber.w("🖨️ [Print] «$mensaje», pero en pantalla ya hay otro cobro: no se reabre el anterior")
            return
        }
        val base = visible?.takeIf { esElMismoCobro(it, copia) } ?: copia
        // D19 (Codex r3 #1): si la comanda falla encima del aviso del recibo, el recibo sigue sin salir: se conserva su reintento.
        val reciboPendiente = deRecibo || (_state.value as? PaymentState.PrintError)?.deRecibo == true
        _state.value = PaymentState.PrintError(message = mensaje, previousState = exitoParaElErrorDeImpresion(base), deRecibo = reciboPendiente)
    }

    /**
     * D13 (Codex r6 #3): quita el aviso del éxito vivo o del que guarda «No se pudo imprimir» (que lo muestra), nunca otro aviso.
     */
    private fun quitarAvisoDeAprobacionSinGuardar(current: PaymentState): PaymentState? = when (current) {
        is PaymentState.Success -> clearApprovalNotSavedState(current)
        is PaymentState.PrintError -> clearApprovalNotSavedState(current.previousState)?.let { current.copy(previousState = it) }
        else -> null
    }

    /**
     * D13 (Codex r2 #3): el PRIMER «Aprobado» ya sale con el aviso si la libreta no pudo guardar la aprobación — nunca la
     * celebración limpia mientras se espera a AUTORIZADO.
     */
    /**
     * D13 (Codex r3 #2, r4 H5): mientras se registra, otro escritor (un veredicto del servidor, la cola) puede dejar el cobro a salvo; entonces el aviso
     * de «no se pudo guardar» ya no es cierto y se quita. Sólo el de ESTE cobro, y sólo el de D13 (nunca el de la cola ni otro).
     */
    private fun vigilarAprobacionSinGuardar(attemptId: String) {
        viewModelScope.launch {
            while (isActive && paymentAttemptLedger.revisarAprobacionPendiente(attemptId)) delay(1_000)
            if (sessionSnapshot.paymentAttemptId == attemptId) quitarAvisoDeAprobacionSinGuardar(_state.value)?.let { _state.value = it }
        }
    }

    /** hz:6e9bf65f:D8: la espera del recibo de un cobro del motor que salió con «Ticket pendiente»; una sola viva. */
    private var esperaDelReciboDelMotor: Job? = null

    /**
     * hz:6e9bf65f:D8: el cobro se registra solo minutos después y nadie le avisaba a esta pantalla: se quedaba sin QR, Email ni WhatsApp. Mientras
     * [folio] siga en pantalla vuelve a preguntar como el registro en vivo, que respeta la pausa entre envíos y siempre lee la fila; con el
     * recibo hace lo mismo que él ([alRegistrarse]), una vez. Va APARTE de `handlePaymentSuccess`: ahí dentro, la terminal seguiría «cobrando».
     */
    private fun esperarElReciboDelMotor(folio: String, alRegistrarse: suspend (RegistroDelFolio) -> Unit) {
        esperaDelReciboDelMotor = viewModelScope.launch {
            while (esLaLlaveEnPantalla(folio)) {
                delay(5_000)
                val registro = preguntarRegistroDelMotor(folio) ?: continue
                if (esLaLlaveEnPantalla(folio)) alRegistrarse(registro) // la respuesta de otro cobro no toca la bandera del que está en pantalla
                return@launch
            }
        }
    }

    private suspend fun preguntarRegistroDelMotor(folio: String): RegistroDelFolio? = try {
        registroDelMotor(AttemptId(folio))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w("🧾 [Motor] el registro falló | folio=…%s | %s", folio.takeLast(4), e.javaClass.simpleName)
        null
    }

    private fun exitoConAvisoDeLaLibreta(exito: PaymentState.Success, referencia: String?): PaymentState.Success =
        if (sessionSnapshot.paymentAttemptId?.let(paymentAttemptLedger::aprobacionPendienteDeGuardar) == true)
            buildApprovalNotSavedState(exito, referencia.orEmpty()) ?: exito
        else exito

    /**
     * 🧾 SDK propio (ronda 1, A): el éxito de hoy, el mismo para el SDK (chip y sin contacto) y para el motor. [importe] es el
     * subtotal: el SDK pasa el de la venta (`getAmountForFlow()`) y el motor el de su solicitud.
     */
    private fun pintarCobroAprobado(
        importe: String,
        autorizacion: String?,
        referencia: String?,
        saleData: Any?,
        entryMode: CardEntryMode,
        operacion: Int?,
        aprobadoDelMotor: AprobadoDelMotor? = null,
    ) {
        // 🔒 Claim BEFORE publishing Success. The collector runs on another thread: if it
        // observed Success while this flag was still false it would take the
        // `!recordingInFlight` branch, declare the terminal free mid-record, and never be
        // woken again to correct it. Claiming first on this same thread makes that race
        // impossible — @Volatile alone gives visibility, not ordering.
        recordingInFlight = true

        // ✅ FIX: Display total (subtotal + tip) in Success screen
        _state.value = exitoConAvisoDeLaLibreta(PaymentState.Success(
            authCode = autorizacion ?: "",
            amount = calculateTotal(importe, getTipForFlow()),
            tipAmount = getTipForFlow()
        ), referencia)

        // ⭐ NEW: Record payment to backend (in background)
        handlePaymentSuccess(
            saleData = saleData,
            entryMode = entryMode,
            blumonOperationNumber = operacion, // 💸 Pass for refunds without webhook
            aprobadoDelMotor = aprobadoDelMotor,
        )
    }

    /** 🧾 SDK propio (ronda 1, A): la salida de hoy cuando la autorización no trajo venta, la misma para el SDK y para el motor. */
    private fun pintarAutorizacionFallida(mensaje: String?) {
        _state.value = PaymentState.Error(
            message = mensaje ?: "Error en autorización con banco",
            context = createPaymentContext()  // 🔄 Preserve context for smart retry
        )
    }

    // ═══════════════════════════════════════════════════════════════════════════════════════
    // 💸 REEMBOLSOS — los estados honestos, la telemetría y el desenlace de la cola
    // (Fase 1, Tasks 5-6, 2026-09-03). Espejo de buildPendingSyncState / buildRecordingLostState
    // / reportRecordingLost / handleOfflineQueueOutcome, con una diferencia que cambia el peso de
    // cada decisión: aquí el dinero YA SALIÓ. Un cobro encolado que se pierde es una venta no
    // cobrada; un reembolso encolado que se pierde es dinero entregado que nadie anotó.
    // ═══════════════════════════════════════════════════════════════════════════════════════

    /** Encolado y se completará solo. Ámbar, nunca rojo: la devolución NO falló. */
    @VisibleForTesting
    internal fun buildRefundPendingSyncState(current: PaymentState, referenceNumber: String): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            pendingSyncMessage = "El reembolso SÍ se hizo. Avoqado no pudo registrarlo de inmediato, pero quedó " +
                "guardado en este equipo y se completará solo en cuanto haya conexión — no necesitas hacer nada. " +
                "NO vuelvas a reembolsar. Referencia: $referenceNumber"
        )
    }

    /** El servidor la rechazó de forma definitiva (400/404/422). Queda en cola como rechazada, bloqueando el cierre hasta que alguien la vea. */
    @VisibleForTesting
    internal fun buildRefundRejectedState(current: PaymentState, referenceNumber: String, reason: String): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            // hz:876d904b:D1: el motivo, sin el «HTTP 400:» y sin decir quién lo rechazó (puede ser un proxy).
            recordingLostMessage = "El reembolso SÍ se hizo, pero no se pudo registrar. Motivo: " +
                "${com.jaac.avoqado_tpv.features.shift.presentation.motivoDelRechazo(reason)}. NO vuelvas a " +
                "reembolsar. Avisa al supervisor con la referencia $referenceNumber."
        )
    }

    /** Ni el servidor ni la cola local. Lo peor que puede pasar aquí: no hay nada que se cure solo. */
    @VisibleForTesting
    internal fun buildRefundLostState(current: PaymentState, referenceNumber: String): PaymentState.Success? {
        if (current !is PaymentState.Success) return null
        return current.copy(
            referenceNumber = referenceNumber,
            recordingLostMessage = "El reembolso SÍ se hizo, pero Avoqado no pudo registrarlo (ni en el servidor " +
                "ni en este equipo). NO vuelvas a reembolsar. Avisa al supervisor con la referencia $referenceNumber " +
                "para conciliarlo a mano."
        )
    }

    /** Misma forma que [reportRecordingLost]: mismo canal vigilado, agrupado por [RecordingLostException]. */
    @VisibleForTesting
    internal fun reportRefundRecordingLost(
        queued: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund,
        recordError: Throwable,
        queueError: Throwable
    ) {
        observability.logCritical(
            tag = "RefundRecordAndQueueLost",
            message = "Reembolso con tarjeta procesado pero SIN registro (backend y cola local fallaron) — requiere conciliación manual",
            error = RecordingLostException(queueError),
            metadata = mapOf(
                "reference" to queued.referenceNumber,
                "originalPaymentId" to queued.originalPaymentId,
                "amount" to queued.amount.toPlainString(),
                "venueId" to queued.venueId,
                "recordError" to (recordError.message ?: "unknown"),
                "queueError" to (queueError.message ?: "unknown")
            )
        )
    }

    /**
     * El registro falló: se ENCOLA y la pantalla dice la verdad. Se llama ya dentro de
     * `NonCancellable`, así que el encolado y el aviso no se pueden saltar por un cancel.
     *
     * Un rechazo DEFINITIVO (400/404/422, por `classifySyncFailure` — la MISMA función que los
     * cobros) entra a la cola ya como `FAILED` + `permanent`: no se reintenta solo, pero SIGUE
     * bloqueando el cierre de turno hasta que un humano lo reconozca (Fase 2). Borrarlo en
     * silencio devolvería el defecto original: dinero devuelto sin registro y nadie enterado.
     */
    /**
     * 💸 Desenlace de un registro que FALLÓ (auditoría de Codex F1, 4-sep-2026).
     *
     * La fila write-ahead ya existe (nació SYNCING y reclamada por este intento con [token]); aquí sólo
     * se le pone su estado final con compare-and-swap: PENDING si el fallo fue transitorio (el worker
     * la reproduce), FAILED + permanent si el servidor la rechazó de forma definitiva (bloquea el cierre
     * hasta que alguien la vea). Si el write-ahead NO se pudo escribir, cae al encolado de respaldo; y
     * si tampoco, se grita: es lo peor que puede pasar aquí.
     */
    private suspend fun settleRefundRecordingFailure(
        queued: com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund,
        token: String,
        writeAheadOk: Boolean,
        recordError: Throwable,
        referenceNumber: String,
        /**
         * 🔴 El fallo es definitivo por CONSTRUCCIÓN, no por lo que dijo el servidor (revisión
         * 5-sep-2026). Hoy sólo lo usa el caso «la fila no tiene `merchantAccountId`»: ahí nunca
         * hubo respuesta HTTP que clasificar, y `classifySyncFailure` —que decide por código y ante
         * la duda reintenta, con razón— lo llamaría `Retryable` para siempre. No se fabrica un
         * `BackendHttpException(400)` falso para colarlo: sería mentir sobre una respuesta que el
         * servidor nunca dio.
         */
        forzarPermanente: Boolean = false
    ) {
        val outcome = com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure(recordError)
        val permanent = forzarPermanente || outcome is com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Permanent
        val reason = (outcome as? com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Permanent)?.reason ?: (recordError.message ?: "fallo transitorio")

        val durable = if (writeAheadOk) {
            val affected = if (permanent) {
                refundQueueRepository.markPermanentlyFailed(queued.idempotencyKey, token, reason)
            } else {
                refundQueueRepository.release(queued.idempotencyKey, token, retryCount = 1, error = reason)
            }
            if (affected == 0) {
                Timber.w("💸 [Refund Recording] La fila ya no es de este intento (otro dueño del claim); existe igual | key=${queued.idempotencyKey}")
            }
            true
        } else {
            val row = if (permanent) {
                queued.copy(syncStatus = com.jaac.avoqado_tpv.core.data.local.entity.PendingRefundEntity.SYNC_STATUS_FAILED, permanent = true, lastError = reason)
            } else {
                queued
            }
            refundQueueRepository.enqueue(row)
                .onFailure { queueError -> reportRefundRecordingLost(queued, recordError, queueError) }
                .isSuccess
        }

        if (durable) {
            authorizationUnresolved = false
                            paymentAttemptLedger.markDeliveredToQueue(queued.idempotencyKey)
            // 🔔 Sync inmediato (QA Nexgo N86, 7-sep-2026): el COBRO encolado ya lo pedía; la
            // DEVOLUCIÓN esperaba al periódico de 15 min aunque el servidor volviera antes, y el
            // corte cuadraba de más mientras tanto. Sólo cuando hay algo que reintentar: una fila
            // rechazada (permanente) no se reproduce, la libera una persona.
            if (!permanent) runCatching { PaymentSyncScheduler.runNow(appContext) }
            // Se relee `_state.value` FRESCO: el cajero pudo haber navegado mientras tanto.
            // na16c21f: también si se ve «No se pudo imprimir» (al éxito que guarda), y sólo con ESTA devolución en pantalla.
            if (permanent) {
                alExitoVisible(queued.idempotencyKey) { buildRefundRejectedState(it, referenceNumber, reason) }
            } else {
                alExitoVisible(queued.idempotencyKey) { buildRefundPendingSyncState(it, referenceNumber) }
            }
        } else {
            alExitoVisible(queued.idempotencyKey) { buildRefundLostState(it, referenceNumber) }
        }
    }

    /**
     * 🚨 Structured telemetry for the same money-safety gap as [buildRecordingLostState] —
     * mirrors AngelPayPaymentViewModel.handleRecordFailure's `observability.logWarning(...)`
     * shape (reference, orderId, amount, error) so this failure lands on the SAME monitored
     * channel (Crashlytics + RemoteLogger + FileLogger) instead of an unstructured `Timber.e`
     * that reaches Crashlytics with no venue/amount context and that nobody watches.
     *
     * Escalated to [ObservabilityManager.logCritical] rather than AngelPay's `logWarning`:
     * AngelPay's Queued case still has a queue row a worker will retry — this case has NONE, so
     * nothing recovers without a human finding [QueuedPayment.referenceNumber] and acting on it.
     */
    @VisibleForTesting
    internal fun reportRecordingLost(
        queuedPayment: QueuedPayment,
        recordError: Throwable,
        queueError: Throwable,
        orderIdForFlow: String?
    ) {
        observability.logCritical(
            tag = "BlumonRecordAndQueueLost",
            message = "Cobro con tarjeta procesado pero SIN registro (backend y cola local fallaron) — requiere reconciliación manual",
            // 🔴 Fix round 1 (nit): wrapped so Crashlytics groups by THIS class, not by
            // whatever exception type the queue happened to throw. See RecordingLostException.
            error = RecordingLostException(queueError),
            metadata = mapOf(
                "reference" to queuedPayment.referenceNumber,
                "orderId" to (orderIdForFlow ?: "none"),
                "amount" to queuedPayment.amount.toPlainString(),
                "venueId" to queuedPayment.venueId,
                "recordError" to (recordError.message ?: "unknown"),
                "queueError" to (queueError.message ?: "unknown")
            )
        )
    }

    /**
     * 🔴 Fix round 1 (Critical): enqueue the payment and handle the outcome, with the WHOLE
     * body wrapped in [NonCancellable] — not just the DB write inside `enqueue()`.
     *
     * [PaymentQueueRepositoryImpl.enqueue] already wraps its own `pendingPaymentDao.insert(...)`
     * in `NonCancellable`, but that only protects the INSERT itself. `enqueue()`'s OUTER
     * `withContext(Dispatchers.IO)` resumes CANCELLABLY, so if `viewModelScope` is cancelled
     * (a POS charge/cancel, or the cashier tapping Home) while this coroutine is suspended
     * inside `enqueue()` — exactly the conditions (disk full, DB locked) that make the
     * queue-failure branch reachable in the first place — the CALLER never resumes: the whole
     * `onSuccess`/`onFailure` handling below, including [buildRecordingLostState] and
     * [reportRecordingLost], can be skipped entirely. Money charged, backend failed, the queue
     * write raced a cancel, and there is no banner and no telemetry — the exact silent failure
     * this task exists to kill, now one level deeper. Verified empirically with a throwaway
     * probe replicating this exact inner-NonCancellable/outer-cancellable shape under a
     * mid-flight cancel: the `Result` was built inside `enqueue()`, but the caller's
     * `onFailure` never ran.
     *
     * Wrapping this WHOLE function body in [NonCancellable] closes that window.
     * [buildRecordingLostState] still correctly no-ops if the screen is already gone (its own
     * `current !is PaymentState.Success` guard) — this fix guarantees [reportRecordingLost]
     * (the telemetry half, which outlives the cashier) always runs once the queue write
     * concludes, regardless of what the UI/navigation is doing concurrently.
     *
     * `@VisibleForTesting` so a test can launch this in a child coroutine, cancel that job
     * mid-`enqueue()`, and assert the telemetry still fires — see
     * `PaymentViewModelTest.kt`'s money-safety section.
     */
    @VisibleForTesting
    internal suspend fun handleOfflineQueueOutcome(
        queuedPayment: QueuedPayment,
        context: PaymentContext,
        recordError: Throwable,
        referenceNumber: String,
        orderIdForFlow: String?
    ) {
        withContext(NonCancellable) {
            val queueResult = paymentQueueRepository.enqueue(queuedPayment)
            queueResult.onSuccess {
                // 📒 [Libreta] ENTREGADA_A_COLA — pending_payments owns the money now.
                context.idempotencyKey?.let { attemptIdForLedger -> authorizationUnresolved = false
                            paymentAttemptLedger.markDeliveredToQueue(attemptIdForLedger) }
                Timber.i("✅ [Offline Queue] Payment queued successfully | ref=$referenceNumber")
                // 🔴 Hueco 2 (2026-09-07): pedir el sync YA, no esperar al periódico de 15 min. Con la
                // red viva (el caso diario: el registro se cortó por timeout) WorkManager lo corre en
                // segundos; sin red, la petición única espera al constraint CONNECTED y dispara sola
                // al volver — sin observador propio. AngelPay ya lo hacía; el camino Blumon no, y
                // mientras tanto el servidor mantenía la terminal «ocupada» (UNKNOWN) para la tablet.
                // Best-effort: el periódico sigue siendo la garantía (KEEP: nunca pisa una tanda en curso).
                runCatching { PaymentSyncScheduler.runNow(appContext) }
                Timber.i("   → Sync inmediato pedido; el PaymentSyncWorker periódico (15 min) es el respaldo")
                Timber.i("   → Payment will sync automatically when network is available")

                // 🟡 UX (2026-07): this was the previously-silent branch — the charge succeeded
                // and the queue safely captured it, but until now the cashier's screen never said
                // so. Note the live success screen (fresh re-read; it may have moved on) so the
                // cashier sees a calm "queued, don't recharge" instead of a blank QR with no
                // explanation. See buildPendingSyncState kdoc for why this is a flag on Success.
                // Codex r2 #2: si el recibo ya llegó (la reconexión le ganó a la cola), el aviso de cola ya no es cierto.
                alExitoVisible(context.idempotencyKey) { if (it.receipt != null) null else buildPendingSyncState(it, referenceNumber) }
            }.onFailure { queueError ->
                Timber.e(queueError, "❌ [Offline Queue] Failed to queue payment - CRITICAL")
                Timber.e("   → Payment succeeded with Blumon but NOT recorded to backend")
                Timber.e("   → Manual intervention may be required")

                // 🚨 MONEY-SAFETY: neither the backend NOR the local queue has any
                // record of this charge — alarm the live success screen (fresh
                // re-read; it may have moved on) and fire structured telemetry so a
                // supervisor can find it via referenceNumber. See
                // buildRecordingLostState/reportRecordingLost kdoc for why this is a
                // flag on Success (never Error) and why it's escalated past
                // AngelPay's Queued-case logWarning.
                alExitoVisible(context.idempotencyKey) { if (it.receipt != null) null else buildRecordingLostState(it, referenceNumber) }
                reportRecordingLost(
                    queuedPayment = queuedPayment,
                    recordError = recordError,
                    queueError = queueError,
                    orderIdForFlow = orderIdForFlow
                )
            }
        }
    }

    /**
     * ⚠️ CRITICAL: Collect PIN Dialog StateFlows
     *
     * The Blumon SDK exposes reactive StateFlows that control the PAX A910S physical keyboard.
     * We MUST collect these flows for the SDK to activate the hardware PIN pad.
     *
     * How it works:
     * 1. StartEmvTransUseCase detects card requires PIN
     * 2. SDK updates getEventPinDialogStateFlow()
     * 3. PAX A910S physical keyboard activates AUTOMATICALLY
     * 4. User enters PIN on PAX hardware (not app UI)
     * 5. SDK validates PIN with chip
     * 6. getPinResultFlow() emits result (0 = success)
     *
     * Pattern: Square Terminal, Toast POS - Hardware manages PIN, app observes events
     *
     * ⚡ Performance: Only started when payment begins (not in init block)
     */
    private fun collectPinDialogFlows() {
        // Prevent multiple executions (performance optimization for 1GB RAM)
        if (pinDialogFlowsStarted) {
            Timber.d("📟 [PIN Dialog] Collectors already running, skipping...")
            return
        }
        pinDialogFlowsStarted = true
        Timber.d("📟 [PIN Dialog] Starting collectors...")
        // 1️⃣ PIN Dialog State - When SDK needs to show PIN pad
        viewModelScope.launch {
            transProcessRepository.getEventPinDialogStateFlow().collect { state ->
                Timber.d("📟 [PIN Dialog] State changed: $state")
                // Update visibility for UI (keeps "Ingrese su PIN" visible even when cleared)
                _isPinDialogVisible.value = state.show && !state.dismiss
                // 🔒 Se registra QUE el PED pidió PIN, jamás los dígitos ni su longitud:
                // la API del tracker sólo acepta enums, Boolean e Int.
                if (state.show && !state.dismiss) {
                    paymentPhaseTracker.noteCallbackRequested(PaymentSdkCallback.PIN_ENTRY)
                }
            }
        }

        // 2️⃣ Keyboard PIN State - Physical keyboard status (asterisks feedback)
        viewModelScope.launch {
            transProcessRepository.getKeyboardPinStateFlow().collect { pinState ->
                Timber.d("⌨️  [PIN Keyboard] State: $pinState")
                // Expose asterisks to UI for visual feedback (READ-ONLY, does not affect payment)
                _pinEntryState.value = pinState
            }
        }

        // 3️⃣ PIN Result - Final validation result
        viewModelScope.launch {
            transProcessRepository.getPinResultFlow().collect { result ->
                // `result` es el veredicto del CHIP (0 = correcto), nunca el PIN.
                paymentPhaseTracker.noteCallbackResponded(
                    PaymentSdkCallback.PIN_ENTRY,
                    ok = result == 0,
                    code = result,
                )
                when (result) {
                    0 -> {
                        Timber.i("✅ [PIN Result] PIN correct - Continuing transaction")
                        // PIN validated successfully by chip
                    }
                    else -> {
                        Timber.e("❌ [PIN Result] PIN incorrect or error: $result")
                        // PIN failed - SDK will retry or fail transaction
                    }
                }
            }
        }

        // 4️⃣ PIN Attempts - Remaining attempts
        viewModelScope.launch {
            transProcessRepository.getPinAttemptsFlow().collect { attempts ->
                Timber.d("🔢 [PIN Attempts] Remaining: $attempts")
                // Usually 3 attempts before card is blocked
            }
        }

        // 5️⃣ App Selection - When card has multiple applications
        viewModelScope.launch {
            transProcessRepository.getSelectAppStateFlow().collect { candidateList ->
                val appCount = candidateList?.size ?: 0
                Timber.d("📱 [App Selection] Available apps: $appCount")

                if (!candidateList.isNullOrEmpty()) {
                    val selectedAppIndex = 0
                    paymentPhaseTracker.noteCallbackRequested(
                        PaymentSdkCallback.APP_SELECTION,
                        count = appCount,
                    )
                    com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                        stage = "APP_SELECTION_REQUESTED",
                        flowOrigin = _flowOrigin.value.name,
                        message = "SDK requested EMV app selection",
                        appCount = appCount,
                        selectedAppIndex = selectedAppIndex,
                    )
                    com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                        "EMV app selection requested: count=$appCount selected=$selectedAppIndex flow=${_flowOrigin.value.name}"
                    )
                    Timber.i("📱 [App Selection] Auto-selecting app index $selectedAppIndex of $appCount to continue EMV")
                    viewModelScope.launch(Dispatchers.IO) {
                        try {
                            val params = SetSelectAppCodeParams(selectedAppIndex)
                            setSelectAppCodeUseCase.runInfallible(params)
                            paymentPhaseTracker.noteCallbackResponded(
                                PaymentSdkCallback.APP_SELECTION,
                                ok = true,
                                code = selectedAppIndex,
                            )
                            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                                stage = "APP_SELECTION_RESPONDED",
                                flowOrigin = _flowOrigin.value.name,
                                message = "SetSelectAppCode response sent",
                                appCount = appCount,
                                selectedAppIndex = selectedAppIndex,
                            )
                            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                                "EMV app selection response sent: selected=$selectedAppIndex"
                            )
                            Timber.i("✅ [App Selection] Response sent to SDK - transaction can proceed")
                        } catch (e: Exception) {
                            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                                stage = "APP_SELECTION_RESPONSE_FAILED",
                                flowOrigin = _flowOrigin.value.name,
                                message = e.message,
                                appCount = appCount,
                                selectedAppIndex = selectedAppIndex,
                            )
                            paymentPhaseTracker.noteCallbackResponded(
                                PaymentSdkCallback.APP_SELECTION,
                                ok = false,
                            )
                            Timber.e(e, "❌ Failed to send SetSelectAppCode response")
                        }
                    }
                }
            }
        }

        // 6️⃣ ⚠️ CRITICAL: Card Reading Confirmation
        viewModelScope.launch {
            transProcessRepository.confirmCardReadingFlow().collect { confirmed ->
                Timber.d("✅ [Card Reading] Confirmed: $confirmed")

                // ⭐ CRITICAL: SDK waits for our response via ContinueConfirmCardUseCase
                // Without this response, StartEmvTransUseCase blocks indefinitely
                if (confirmed) {
                    paymentPhaseTracker.noteCallbackRequested(PaymentSdkCallback.CONFIRM_CARD_READ)
                    Timber.i("🔄 [Card Reading] Responding with ContinueConfirmCard...")
                    viewModelScope.launch(Dispatchers.IO) {
                        try {
                            val params = ContinueConfirmCardParams(emvCode = 0) // 0 = success
                            continueConfirmCardUseCase.runInfallible(params)
                            paymentPhaseTracker.noteCallbackResponded(
                                PaymentSdkCallback.CONFIRM_CARD_READ,
                                ok = true,
                            )
                            Timber.i("✅ [Card Reading] Response sent to SDK - transaction can proceed")
                        } catch (e: Exception) {
                            paymentPhaseTracker.noteCallbackResponded(
                                PaymentSdkCallback.CONFIRM_CARD_READ,
                                ok = false,
                            )
                            Timber.e(e, "❌ Failed to send ContinueConfirmCard response")
                        }
                    }
                }
            }
        }
    }

    fun reportProcessingTimeoutIfNeeded(message: String, elapsedSeconds: Int) {
        // Fire for ANY processing stall ≥45s, not just "chip" — covers the "Autorizando con
        // banco…" online-auth hang that was previously invisible to telemetry (Arantza 2026-06-29).
        if (elapsedSeconds < 45) return

        // 🔴 Compuerta COMPARTIDA con el observador de fases (Testarudo 8-sep-2026). Antes
        // este detector deduplicaba por su cuenta con `attemptId|flowOrigin|message`, así
        // que con el observador nuevo el mismo atasco habría mandado DOS eventos — y peor,
        // uno por cada mensaje distinto que publicara la pantalla. Ahora hay un solo evento
        // por intento, lo dispare quien lo dispare.
        if (!paymentPhaseTracker.claimStallReport()) return

        val attemptId = sessionSnapshot.refundAttemptId
            ?: sessionSnapshot.paymentAttemptId
            ?: "no_attempt"
        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.recordPaymentEmvStall(
            flowOrigin = _flowOrigin.value.name,
            message = message,
            elapsedSeconds = elapsedSeconds,
        )
        Timber.w(
            "⚠️ [Payment Stall] Chip processing stuck for ${elapsedSeconds}s " +
                "message='$message' flow=${_flowOrigin.value.name} attemptId=$attemptId"
        )
    }

    /**
     * 🔌 Collect Socket.IO Real-time Events
     *
     * Listen to payment-related events from other terminals/systems:
     * - payment_initiated: Another terminal started processing payment
     * - payment_processing: Payment is being authorized
     * - payment_completed: Payment succeeded (update UI, show notification)
     * - payment_failed: Payment failed (show error notification)
     *
     * Use case: Multi-terminal coordination
     * Example: Terminal 1 processes payment for Table 5
     *          Terminal 2 (managing Table 5) receives payment_completed event
     *          Terminal 2 updates UI to show order is paid
     *
     * Pattern: Similar to Square Terminal multi-device synchronization
     */
    /**
     * 📡 Observe payment state and send result back via Socket.IO when source=SOCKET.
     * This ensures the backend can resolve the pending HTTP long-poll request.
     */
    private fun observeSocketPaymentResult() {
        viewModelScope.launch {
            _state.collect { state ->
                val requestId = _socketRequestId ?: return@collect
                if (_paymentSource != "SOCKET") return@collect

                if (state !is PaymentState.Error) cancelarCierreDelCobroRemoto()
                when (state) {
                    is PaymentState.Success -> {
                        val receipt = state.receipt
                        if (receipt?.paymentId.isNullOrBlank()) {
                            Timber.i("📡 [Socket-Payment] Success reached, waiting for backend receipt/paymentId before emitting result")
                            return@collect
                        }

                        Timber.i("📡 [Socket-Payment] Emitting SUCCESS result for requestId=$requestId")
                        socketManager.emitTerminalPaymentResult(
                            requestId = requestId,
                            status = "success",
                            paymentId = receipt.paymentId,
                            transactionId = receipt.paymentId,
                            cardDetails = state.cardDetails?.let { card ->
                                mapOf(
                                    "lastFour" to card.maskedPan.takeLast(4),
                                    "brand" to card.cardBrand.name
                                )
                            },
                            errorMessage = null,
                            receiptUrl = receipt.receiptUrl,
                            receiptAccessKey = receipt.accessKey
                        )
                        // Clear to prevent duplicate emissions
                        _socketRequestId = null
                    }
                    is PaymentState.Error -> {
                        if (authorizationUnresolved) { cancelarCierreDelCobroRemoto(); return@collect }
                        if (state.canRetry) {
                            // 🛑 H.3: mientras la pantalla ofrezca «Reintentar» esta MISMA solicitud, su
                            // desenlace NO sale (emitirlo la daría por «no se cobró» mientras la terminal
                            // todavía puede cobrarla). Pero tampoco se queda colgada: si nadie retoma, el
                            // reloj de abandono la cierra con UN solo desenlace.
                            Timber.i("📡 [Socket-Payment] Retryable error reached, keeping Android request pending for requestId=$requestId")
                            programarCierreDelCobroRemoto(requestId)
                            return@collect
                        }

                        Timber.i("📡 [Socket-Payment] Emitting FAILED result for non-retryable error | requestId=$requestId")
                        emitirDesenlaceNegativo(requestId, statusPreferido = "failed", mensaje = state.message)
                    }
                    is PaymentState.Cancelled -> {
                        Timber.i("📡 [Socket-Payment] Emitting CANCELLED result for requestId=$requestId")
                        emitirDesenlaceNegativo(requestId, statusPreferido = "cancelled", mensaje = "Pago cancelado en la terminal")
                    }
                    else -> { /* ignore intermediate states */ }
                }
            }
        }
    }

    private fun collectSocketEvents() {
        viewModelScope.launch {
            socketManager.events.collect { event ->
                when (event) {
                    is SocketEvent.PaymentInitiated -> {
                        Timber.d("💳 [Socket] Payment initiated: ${event.paymentId} - Amount: ${event.amount / 100.0} ${event.currency}")
                        // Optional: Show notification that another terminal started payment
                    }

                    is SocketEvent.PaymentProcessing -> {
                        Timber.d("⏳ [Socket] Payment processing: ${event.paymentId}")
                        // Optional: Update UI to show payment in progress
                    }

                    is SocketEvent.PaymentCompleted -> {
                        Timber.i("✅ [Socket] Payment completed: ${event.paymentId} - Amount: ${event.amount / 100.0} ${event.currency}")
                        // Optional: Show success notification
                        // Could trigger order refresh if this payment is for current order
                    }

                    is SocketEvent.PaymentFailed -> {
                        Timber.w("❌ [Socket] Payment failed: ${event.paymentId}")
                        // Optional: Show error notification
                    }

                    // 🪙 CRYPTO PAYMENT EVENTS (B4Bit Integration)
                    is SocketEvent.CryptoPaymentConfirmed -> {
                        Timber.i("🪙 [Socket] Crypto payment confirmed: ${event.requestId} - ${event.cryptoAmount} ${event.cryptoCurrency}")
                        handleCryptoPaymentConfirmed(event)
                    }

                    is SocketEvent.CryptoPaymentFailed -> {
                        Timber.w("🪙 [Socket] Crypto payment failed: ${event.requestId} - ${event.reason}")
                        handleCryptoPaymentFailed(event)
                    }

                    // 🛑 C.5: el POS canceló. La decisión ya la tomó la bandeja (durable); esto es el aviso
                    // en pantalla, filtrado por la solicitud de ESTE cobro — `events` tiene replay = 1.
                    is SocketEvent.TerminalPaymentCancel -> manejarCancelacionRemota(event)

                    // Ignore other events (handled by other ViewModels)
                    else -> {
                        // Other events like OrderCreated, SystemAlert, etc.
                        // will be handled by MainViewModel or OrderViewModel
                    }
                }
            }
        }
    }

    /**
     * 🪙 Handle crypto payment confirmation from B4Bit webhook via Socket.IO
     *
     * Called when backend receives webhook from B4Bit confirming blockchain payment.
     * Transitions UI from AwaitingCryptoPayment → Success
     */
    private fun handleCryptoPaymentConfirmed(event: SocketEvent.CryptoPaymentConfirmed) {
        viewModelScope.launch(kotlinx.coroutines.NonCancellable) {
            runCatching {
                event.paymentId?.let { shiftRepository.anotarAvisoCripto(event.venueId, it, event.requestId) }
                // Conciliación durable de esta solicitud; no cambia la identidad del gesto en pantalla.
                shiftRepository.consultarCriptoPorSolicitud(event.venueId, event.requestId)
            }.onFailure { Timber.w(it, "El resultado cripto sigue pendiente de conciliación") }
        }
        // Only handle if this is OUR pending crypto payment
        if (currentCryptoRequestId != event.requestId) {
            Timber.d("🪙 [CRYPTO] Ignoring confirmation for different request: ${event.requestId} (current: $currentCryptoRequestId)")
            return
        }

        val currentState = _state.value
        if (currentState !is PaymentState.AwaitingCryptoPayment) {
            Timber.w("🪙 [CRYPTO] Received confirmation but not in AwaitingCryptoPayment state: $currentState")
            return
        }

        Timber.i("🪙 [CRYPTO] Payment confirmed! txHash=${event.txHash}, amount=${event.cryptoAmount} ${event.cryptoCurrency}")

        // Build receipt from currentState (source of truth for user intent).
        // Previous version took `amount` from the B4Bit webhook and hardcoded
        // `tipAmount` to ZERO, which produced a success screen showing
        // "Propina $0.00 / Total $subtotal" even when the user entered a tip.
        // The backend payment recorder already stored the correct subtotal+tip,
        // so the receipt only needs to reflect the same split for the UI.
        val subtotalBd = currentState.subtotal.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val tipBd = currentState.tipAmount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val receipt = PaymentReceipt(
            paymentId = event.paymentId,
            receiptUrl = event.receiptUrl ?: "",
            accessKey = event.receiptAccessKey ?: "",
            amount = subtotalBd,   // contract: "Monto BASE pagado (subtotal SIN propina)"
            tipAmount = tipBd,
        )

        // Transition to Success state
        _state.value = PaymentState.Success(
            authCode = event.txHash ?: "CRYPTO-CONFIRMED",
            referenceNumber = event.requestId,
            amount = currentState.totalAmount,
            cardDetails = CardDetails(
                maskedPan = "****${event.cryptoCurrency}",
                cardBrand = CardBrand.UNKNOWN,
                entryMode = CardEntryMode.MANUAL // Crypto doesn't use card entry
            ),
            receipt = receipt,
            tipAmount = currentState.tipAmount,
            remainingBalance = null,
            orderId = event.orderId,
            orderNumber = event.orderNumber,
            orderItems = null,
            isRefund = false
        )

        // Clear crypto state
        currentCryptoRequestId = null
        Timber.i("✅ [CRYPTO] Successfully transitioned to Success state")
    }

    /**
     * 🪙 Handle crypto payment failure from B4Bit webhook via Socket.IO
     *
     * Called when:
     * - Payment expired (customer didn't pay in time)
     * - Insufficient amount sent
     * - Other blockchain/gateway errors
     */
    private fun handleCryptoPaymentFailed(event: SocketEvent.CryptoPaymentFailed) {
        viewModelScope.launch(kotlinx.coroutines.NonCancellable) {
            runCatching {
                event.paymentId?.let { shiftRepository.anotarAvisoCripto(event.venueId, it, event.requestId) }
                // Conciliación durable de esta solicitud; no cambia la identidad del gesto en pantalla.
                shiftRepository.consultarCriptoPorSolicitud(event.venueId, event.requestId)
            }.onFailure { Timber.w(it, "El resultado cripto sigue pendiente de conciliación") }
        }
        // Only handle if this is OUR pending crypto payment
        if (currentCryptoRequestId != event.requestId) {
            Timber.d("🪙 [CRYPTO] Ignoring failure for different request: ${event.requestId} (current: $currentCryptoRequestId)")
            return
        }

        val currentState = _state.value
        if (currentState !is PaymentState.AwaitingCryptoPayment) {
            Timber.w("🪙 [CRYPTO] Received failure but not in AwaitingCryptoPayment state: $currentState")
            return
        }

        Timber.w("🪙 [CRYPTO] Payment failed: ${event.reason} (status: ${event.status})")

        // Map B4Bit status to user-friendly message
        val errorMessage = when (event.status) {
            "EX" -> "El tiempo de pago expiró.\n\nEl cliente no completó el pago a tiempo."
            "OC" -> "Monto insuficiente.\n\nEl cliente envió menos de lo requerido."
            else -> "Pago crypto no completado.\n\n${event.reason}"
        }

        // Transition to Error state with retry option
        _state.value = PaymentState.Error(
            message = errorMessage,
            canRetry = true,
            context = createPaymentContext()
        )

        // Clear crypto state
        currentCryptoRequestId = null
    }

    /**
     * Start OFFLINE chip card payment (NO online authorization)
     *
     * Flow: PreTrans → DetectCard → StartEmvTrans → CompleteEmvTrans (OFFLINE)
     *
     * Advantages:
     * - Does NOT require internet connection
     * - Easier debugging (no network errors)
     * - Validates PAX hardware works correctly
     * - PIN pad functionality validates
     *
     * Limitations:
     * - NO real bank authorization
     * - For testing/development only
     * - Transaction marked as "OFFLINE" in success screen
     *
     * Recommended by Blumon consultant: Implement OFFLINE first, then migrate to ONLINE
     */
    // ═══════════════════════════════════════════════════════════════════════════
    // MULTI-MERCHANT SWITCHING
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Select a merchant account for payment processing
     *
     * **Flow:**
     * 1. Show loading overlay (3-5 seconds)
     * 2. Call MultiMerchantSDKManager.switchMerchant()
     *    - Updates TerminalConfig.serialNumber
     *    - Triggers SDK re-initialization (OAuth + DUKPT keys)
     * 3. Show success/error message
     * 4. Update current merchant state
     *
     * **Usage in UI:**
     * ```kotlin
     * Button(onClick = { viewModel.selectMerchant(accountA) }) {
     *     Text("Account A")
     * }
     * ```
     *
     * **User Experience:**
     * - Button click → "Cambiando a Account A..." (3-5s loading)
     * - Success → "✅ Ahora usando Account A. Puede procesar pago."
     * - Error → "❌ No se pudo cambiar. Intente nuevamente."
     *
     * @param account Target merchant account to switch to
     */
    fun selectMerchant(account: com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount) {
        Timber.i("🏪 [Merchants] User selected: ${account.displayName} (${account.serialNumber})")

        // Allow switching in Idle or SelectingMerchant states
        val currentState = _state.value
        if (currentState !is PaymentState.Idle && currentState !is PaymentState.SelectingMerchant) {
            Timber.w("⚠️ [Merchants] Cannot switch during active payment")
            _merchantSwitchMessage.value = "No puede cambiar de cuenta durante un pago activo"
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Step 1: Show loading
                _merchantSwitchingLoading.value = true
                _merchantSwitchMessage.value = "Iniciando cambio a ${account.displayName}..."
                Timber.d("🏪 [Merchants] Starting switch to: ${account.displayName}")

                // TODO: Future enhancement - Add progress callback from MultiMerchantSDKManager
                // Could show: OAuth (33%) → DUKPT (66%) → Done (100%)
                // For now, showing informative message

                // Step 2: Show intermediate progress message
                kotlinx.coroutines.delay(500)  // Brief delay for UI update
                _merchantSwitchMessage.value = "Autenticando con Blumon (3-5 segundos)..."

                // Step 3: Switch merchant (OAuth + DUKPT download + re-init)
                val result = multiMerchantSDKManager.switchMerchant(account)

                // Step 4: Handle result
                if (result.isSuccess) {
                    _currentMerchant.value = account
                    _merchantSwitchMessage.value = "✅ Ahora usando ${account.displayName}. Puede procesar pago."
                    Timber.i("✅ [Merchants] Successfully switched to: ${account.displayName}")
                    Timber.i("   Serial: ${account.serialNumber}")
                    Timber.i("   TerminalConfig.serialNumber: ${com.jaac.avoqado_tpv.core.domain.TerminalConfig.serialNumber}")
                    // 🔌 Circuit breaker: a healthy switch resets this merchant's failure counter.
                    merchantEligibilityRepository.recordChargeSuccess(account.merchantAccountId ?: account.id)
                } else {
                    val error = result.exceptionOrNull()
                    // Error message is already user-friendly from MultiMerchantSDKManager
                    _merchantSwitchMessage.value = "❌ ${error?.message ?: "Error desconocido al cambiar cuenta"}"
                    Timber.e(error, "❌ [Merchants] Failed to switch to: ${account.displayName}")
                    // 🔌 Circuit breaker: a technical switch failure (OAuth/DUKPT/re-init) counts against
                    // this merchant; after its configured threshold the rules hide it until cooldown.
                    merchantEligibilityRepository.recordChargeFailure(account.merchantAccountId ?: account.id)
                }

            } catch (e: Exception) {
                Timber.e(e, "❌ [TECHNICAL] Unexpected error during merchant switch")
                _merchantSwitchMessage.value = "❌ Error inesperado al cambiar de cuenta.\n\nCierre y vuelva a abrir la app."
            } finally {
                _merchantSwitchingLoading.value = false
            }
        }
    }

    /**
     * Clear merchant switch message (dismiss success/error notification)
     */
    fun clearMerchantSwitchMessage() {
        _merchantSwitchMessage.value = null
    }

    /**
     * 🔀 Set payment flow origin (navigation guardrail)
     */
    fun setFlowOrigin(origin: PaymentFlowOrigin) {
        _flowOrigin.value = origin
        updateSessionSnapshot(reason = "setFlowOrigin")
    }

    /**
     * 💵 D2 «Cobrar sin red» (21-oct-2026): este cobro sólo puede ir en efectivo (llegó sin red desde
     * Cobrar, sin esperar al lector). Es un argumento de la pantalla: no se borra en [resetPayment].
     */
    @Volatile
    private var soloEfectivo: Boolean = false

    @Volatile
    private var ventaLocal: VentaLocal? = null

    /** Un argumento ilegible bloquea el cobro: nunca se sustituye por una venta rápida sin artículos. */
    fun setVentaLocalJson(json: String?): Boolean {
        if (json == null) { ventaLocal = null; return true }
        return try {
            val venta = checkNotNull(Gson().fromJson(json, VentaLocal::class.java))
            check(venta.llave.isNotBlank() && venta.venueId.isNotBlank() && venta.staffId.isNotBlank())
            check(venta.totalCents >= 0 && venta.pedidoJson.isNotBlank() && venta.renglones.isNotEmpty())
            check(venta.renglones.all { it.cantidad > 0 && it.externalId.isNotBlank() })
            ventaLocal = venta
            true
        } catch (e: Exception) {
            ventaLocal = null
            _state.value = PaymentState.Error("No se pudo leer la venta guardada. Regresa a Cobrar y pide apoyo al gerente.", canRetry = false)
            false
        }
    }

    /** Se llama desde la pantalla de éxito, nunca desde el insert o desde la respuesta de la red. */
    fun marcarExitoDeVentaLocalMostrado() {
        val venta = ventaLocal ?: return
        val exito = _state.value as? PaymentState.Success ?: return
        if (exito.referenceNumber != referenciaDeEfectivo(venta.llave)) return
        viewModelScope.launch {
            try {
                withContext(NonCancellable) { pendingPaymentDao.marcarExitoMostrado(venta.llave) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Timber.w(e, "No se pudo marcar el éxito de la venta guardada como mostrado")
            }
        }
    }

    fun setSoloEfectivo(soloEfectivo: Boolean) {
        this.soloEfectivo = soloEfectivo
    }

    /**
     * 🧾 Tienda híbrida (P4): el folio de «Pedidos por pagar» que este cobro paga (null = cobro normal). La pantalla lo da antes de
     * cada arranque, también tras un [resetPayment] que la regresa a Idle. Con folio el cobro es ORDER (nunca venta de SIM, R78) y,
     * registrado, [DespuesDeCobrarFolio.alConfirmarse] lo acepta y prueba la comanda.
     */
    private var folioDelCobro: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio? = null

    fun setFolio(folio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio?) {
        folioDelCobro = folio
    }

    /**
     * 📱 PORTABILIDAD: Set portabilidad mode (1 photo vs 2 photos for proof-of-sale)
     */
    fun setIsPortabilidad(isPortabilidad: Boolean) {
        _isPortabilidad.value = isPortabilidad
        Timber.d("📱 [Portabilidad] isPortabilidad=$isPortabilidad (photos=${if (isPortabilidad) 2 else 1})")
        updateSessionSnapshot(reason = "setIsPortabilidad")
    }

    /**
     * 📱 SERIALIZED: Store serial number (ICCID) and category name for receipt printing
     */
    fun setSerializedItemInfo(serialNumber: String?, categoryName: String?) {
        _serialNumber = serialNumber
        _categoryName = categoryName
        Timber.d("📱 [Serialized] serialNumber=$serialNumber, categoryName=$categoryName")
    }

    /**
     * 🧾 Update immutable PaymentSession snapshot from current ViewModel state.
     *
     * NOTE: This is read-only today (no behavior changes), used for safe refactor.
     */
    private fun updateSessionSnapshot(
        reason: String,
        amountOverride: String? = null,
        tipOverride: String? = null,
        ratingOverride: Int? = null,
        orderContextOverride: OrderContext? = null,
        splitContextOverride: SplitContext? = null,
        kioskModeOverride: Boolean? = null,
        kioskStaffIdOverride: String? = null,
        socketProcessedByStaffIdOverride: String? = null,
        socketProcessedByStaffIdClear: Boolean = false,
        refundContextOverride: PaymentContext.RefundPayment? = null,
        refundContextClear: Boolean = false,
        verificationContextOverride: VerificationContext? = null,
        verificationContextClear: Boolean = false,
        track2Override: String? = null,
        track2Clear: Boolean = false,
        emvIssuerCountryOverride: String? = null,
        emvIssuerCountryClear: Boolean = false,
        selectedMsiMonthsOverride: Int? = null,
        selectedMsiMonthsClear: Boolean = false,
        // 🛡️ Idempotency key (2026-04-08)
        paymentAttemptIdOverride: String? = null,
        paymentAttemptIdClear: Boolean = false,
        // 🛡️ Refund idempotency key (2026-04-22)
        refundAttemptIdOverride: String? = null,
        refundAttemptIdClear: Boolean = false
    ) {
        val settings = tpvSettingsRepository.getCurrentSettings()
        val amountValue = amountOverride ?: getAmountForFlow()
        val tipValue = tipOverride ?: getTipForFlow()
        val ratingValue = ratingOverride ?: getRatingForFlow()

        val effectiveOrderContext = orderContextOverride ?: sessionSnapshot.orderContext
        val effectiveSplitContext = splitContextOverride ?: sessionSnapshot.splitContext
        // Mismo criterio que _flowOrigin: la bandera sola también viaja en cobros remotos.
        val isSerializedFlow = effectiveOrderContext?.skipLocalOrderValidation == true && _isSerializedInventoryActive.value
        val effectiveKioskMode = kioskModeOverride ?: sessionSnapshot.isKioskPayment
        val effectiveKioskStaffId = when {
            kioskModeOverride == false -> null
            kioskStaffIdOverride != null -> kioskStaffIdOverride
            else -> sessionSnapshot.kioskStaffId
        }
        val effectiveSocketProcessedByStaffId = when {
            socketProcessedByStaffIdClear -> null
            socketProcessedByStaffIdOverride != null -> socketProcessedByStaffIdOverride
            else -> sessionSnapshot.socketProcessedByStaffId
        }
        val effectiveRefundContext = when {
            refundContextClear -> null
            refundContextOverride != null -> refundContextOverride
            else -> sessionSnapshot.refundContext
        }
        val effectiveVerificationContext = when {
            verificationContextClear -> null
            verificationContextOverride != null -> verificationContextOverride
            else -> sessionSnapshot.verificationContext
        }
        val effectiveTrack2 = when {
            track2Clear -> ""
            track2Override != null -> track2Override
            else -> sessionSnapshot.track2
        }
        val effectiveEmvIssuerCountry = when {
            emvIssuerCountryClear -> ""
            emvIssuerCountryOverride != null -> emvIssuerCountryOverride
            else -> sessionSnapshot.emvIssuerCountry
        }
        val effectiveSelectedMsiMonths = when {
            selectedMsiMonthsClear -> null
            selectedMsiMonthsOverride != null -> selectedMsiMonthsOverride
            else -> sessionSnapshot.selectedMsiMonths
        }
        // 🛡️ Idempotency key: preserve existing unless explicitly cleared or overridden
        val effectivePaymentAttemptId = when {
            paymentAttemptIdClear -> null
            paymentAttemptIdOverride != null -> paymentAttemptIdOverride
            else -> sessionSnapshot.paymentAttemptId
        }
        // 🛡️ Refund idempotency key: preserve existing unless explicitly cleared or overridden
        val effectiveRefundAttemptId = when {
            refundAttemptIdClear -> null
            refundAttemptIdOverride != null -> refundAttemptIdOverride
            else -> sessionSnapshot.refundAttemptId
        }

        val features = mutableSetOf<PaymentFeature>()
        if (effectiveKioskMode) features += PaymentFeature.KIOSK
        if (isSerializedFlow) features += PaymentFeature.SERIALIZED_INVENTORY
        if (effectiveSplitContext != null) features += PaymentFeature.SPLIT
        // 🪑 D9: con la propina de la mesa ya elegida no hay pantalla de propina (ni de ida ni de regreso).
        if (settings.showTipScreen && propinaYaElegida == null) features += PaymentFeature.TIP_COLLECTION
        if (settings.showReviewScreen) features += PaymentFeature.RATING_COLLECTION
        if (settings.showVerificationScreen || effectiveVerificationContext != null) features += PaymentFeature.PRE_VERIFICATION
        if (_isSerializedInventoryActive.value) features += PaymentFeature.PROOF_OF_SALE

        val mode = when {
            effectiveRefundContext != null -> PaymentMode.REFUND
            effectiveOrderContext != null -> PaymentMode.ORDER
            else -> PaymentMode.FAST
        }

        sessionSnapshot = PaymentSession(
            amount = amountValue.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO,
            tip = tipValue.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO,
            rating = ratingValue,
            mode = mode,
            features = features,
            flowOrigin = _flowOrigin.value,
            orderContext = effectiveOrderContext,
            splitContext = effectiveSplitContext,
            refundContext = effectiveRefundContext,
            verificationContext = effectiveVerificationContext,
            merchantAccountId = _currentMerchant.value?.merchantAccountId,
            merchantLocalId = _currentMerchant.value?.id,
            isKioskPayment = effectiveKioskMode,
            kioskStaffId = effectiveKioskStaffId,
            socketProcessedByStaffId = effectiveSocketProcessedByStaffId,
            skipLocalOrderValidation = effectiveOrderContext?.skipLocalOrderValidation == true,
            track2 = effectiveTrack2,
            emvIssuerCountry = effectiveEmvIssuerCountry,
            selectedMsiMonths = effectiveSelectedMsiMonths,
            paymentAttemptId = effectivePaymentAttemptId,
            refundAttemptId = effectiveRefundAttemptId
        )

        _showProofOfSale.value = PaymentFeature.PROOF_OF_SALE in features
        Timber.d("🧾 [PaymentSession] Updated ($reason) | mode=$mode | origin=${_flowOrigin.value} | features=${features.joinToString()}")
    }

    /**
     * 🛡️ Get the current idempotency key, generating one if this is a fresh attempt.
     *
     * Called at the start of every payment flow (startPayment, processCashPayment,
     * processCryptoPayment) to establish a UUID v4 that uniquely identifies this
     * logical payment attempt across all retries and concurrent coroutines.
     *
     * The key is stored on the session snapshot so every subsequent read sees the
     * same value — even from coroutines that were launched in parallel. Cleared by
     * resetPayment() and cancelPayment().
     */
    private fun ensurePaymentAttemptId(): String {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        val existing = sessionSnapshot.paymentAttemptId
        if (existing != null) {
            Timber.d("🛡️ [Idempotency] Reusing existing paymentAttemptId=$existing")
            return existing
        }
        val generated = java.util.UUID.randomUUID().toString()
        updateSessionSnapshot(
            reason = "ensurePaymentAttemptId",
            paymentAttemptIdOverride = generated
        )
        Timber.i("🛡️ [Idempotency] Generated new paymentAttemptId=$generated")
        return generated
    }

    /**
     * 🛡️ Get or generate refund idempotency key for the current logical refund attempt.
     */
    private fun ensureRefundAttemptId(): String {
        val existing = sessionSnapshot.refundAttemptId
        if (existing != null) {
            Timber.d("🛡️ [Refund Idempotency] Reusing existing refundAttemptId=$existing")
            return existing
        }
        val generated = java.util.UUID.randomUUID().toString()
        updateSessionSnapshot(
            reason = "ensureRefundAttemptId",
            refundAttemptIdOverride = generated
        )
        Timber.i("🛡️ [Refund Idempotency] Generated new refundAttemptId=$generated")
        return generated
    }

    private fun getOrderIdForFlow(): String? {
        return sessionSnapshot.orderContext?.orderId
    }

    private fun getOrderNumberForFlow(): String? {
        return sessionSnapshot.orderContext?.orderNumber
    }

    private fun shouldSkipLocalValidation(): Boolean =
        sessionSnapshot.skipLocalOrderValidation

    /**
     * Card preflight gate. When the venue has requireAvoqadoServerForCardPayment=false AND this is a
     * cobro/kiosko-directo (orderId == null), only require device internet — the charge is always
     * online to Momentum and recording falls to the offline queue. Otherwise keep legacy behavior
     * (require our backend reachable). Order/table payments are unaffected (separate order-sync gate).
     */
    private fun cardPreflightBlocked(): Boolean {
        val settings = tpvSettingsRepository.getCurrentSettings()
        val isCobro = getOrderIdForFlow() == null &&
            !shouldSkipLocalValidation() &&
            sessionSnapshot.mode != PaymentMode.REFUND
        // 💵 D2: la MISMA regla que usa la entrada desde Cobrar para no esperar al lector ([tarjetaSinRed]).
        return tarjetaSinRed(
            requiereServidorDeAvoqado = settings.requireAvoqadoServerForCardPayment,
            esCobro = isCobro,
            hayInternet = connectionStateManager.hasInternet(),
            conexionCompleta = connectionStateManager.isFullyConnected(),
        )
    }

    /**
     * 💵 D2 «Cobrar sin red» (21-oct-2026): por qué «Método de pago» sale en sólo efectivo, o null si la
     * tarjeta puede cobrar ([decidirMotivoSinTarjeta]): con [soloEfectivo], sin red (la misma regla que
     * [cardPreflightBlocked] aplica al tocar «Tarjeta») o con las cuentas de respaldo sin refrescar. Nunca en un
     * cobro que mandó el POS: no ofrece efectivo y conserva sus caminos Error de antes (reloj H.3).
     */
    private fun motivoSinTarjeta(): String? = decidirMotivoSinTarjeta(
        soloEfectivo = soloEfectivo || ventaLocal != null,
        ofreceEfectivo = CobroRemotoDelPos.permiteEfectivoYCripto(_paymentSource),
        tarjetaSinRed = cardPreflightBlocked(),
        cuentasDeRespaldo = merchantRepository.isUsingFallback(),
        sinCuentas = merchantsLoadingDeferred.isCompleted && _merchants.value.isEmpty(),
    )

    /**
     * 💵 D2: mientras «Método de pago» está a la vista, el motivo sigue a la conexión: si la red se cayó justo al
     * entrar y vuelve, la tarjeta se vuelve a encender (y al revés). Con [soloEfectivo] el motivo es fijo, y en un
     * cobro remoto nunca hay motivo de red ([motivoSinTarjeta]). Sólo reescribe si la pantalla sigue en el MISMO
     * estado (compareAndSet): un toque de Efectivo o Tarjeta que ya cambió el estado nunca se pisa.
     */
    private fun vigilarMotivoSinTarjeta() {
        viewModelScope.launch {
            connectionStateManager.connectionState.collect {
                val estado = _state.value as? PaymentState.SelectingMerchant ?: return@collect
                if (_isPreparingMerchantSelection.value) return@collect
                val motivo = motivoSinTarjeta()
                if (motivo != estado.motivoSinTarjeta &&
                    _state.compareAndSet(estado, estado.copy(motivoSinTarjeta = motivo))
                ) {
                    Timber.i("💵 [Payment Flow] Cambió la conexión en «Método de pago»: sólo efectivo=${motivo != null}")
                }
            }
        }
    }

    /**
     * Resolves the current shift for the pre-charge shift check. Live backend fetch first.
     * If the live fetch FAILS (NetworkError) AND the venue relaxed the preflight
     * (requireAvoqadoServerForCardPayment=false), this is a cobro (orderId == null, not a refund),
     * and our backend is unreachable, fall back to the last cached OPEN shift so shifts-enabled
     * venues can still charge offline. On the flag's default (true), or when the backend
     * authoritatively returns no open shift (Success(null)), this behaves exactly as the previous
     * `getCurrentShift(...).getOrNull()`. Gating mirrors [cardPreflightBlocked].
     *
     * hz:6e9bf65f:D1: que el servidor NO conteste no es «no hay caja»: va aparte en [CajaParaCobrar.sinRespuesta]. No cambia si se
     * cobra o no, sólo lo que se dice.
     */
    private suspend fun resolveCurrentShiftForPayment(
        venueId: String,
        esEfectivo: Boolean = false,
        esTarjeta: Boolean = false,
    ): CajaParaCobrar {
        val settings = tpvSettingsRepository.getCurrentSettings()
        val isCobro = getOrderIdForFlow() == null &&
            !shouldSkipLocalValidation() &&
            sessionSnapshot.mode != PaymentMode.REFUND
        // 💵 El EFECTIVO no necesita al servidor: se encola y el servidor atribuye el turno al llegar
        // (`claimCapturedPaymentShift` no lee el shiftId del aparato). El flag de arriba es de TARJETA;
        // con él por defecto, arrancar sin servidor decía «No hay turno abierto» con la caja abierta y
        // guardada (N86, 23-sep-2026). Para efectivo vale el último turno abierto que ESTE aparato confirmó.
        val permiteUltimoConocido = esEfectivo || (!settings.requireAvoqadoServerForCardPayment && isCobro)
        // Fast path: when we ALREADY know our backend is unreachable AND the venue opted into
        // offline cobro, skip the live getCurrentShift — it would hang ~30s on the socket timeout
        // (the cashier reads that delay as "the terminal is broken") before falling back anyway.
        // Go straight to the cached OPEN shift. Only this exact offline-cobro case is short-circuited.
        if (permiteUltimoConocido && !connectionStateManager.isFullyConnected()) {
            val ultima = shiftRepository.getCachedOpenShift(venueId)?.also {
                Timber.w("⚠️ [Payment] Backend known-unreachable — offline shift fallback (skipped live fetch) to cached OPEN shift ${it.id}")
            }
            return CajaParaCobrar(ultima, sinRespuesta = ultima == null)
        }
        // Normal path: live fetch first, with fallback to the cache only on a network error.
        // hz:6e9bf65f:D1: la tarjeta que sin servidor no se cobra espera 12 s y no 25. A nadie más se le acorta: ahí la respuesta tardía
        // cambiaría con qué caja se acepta el cobro (Codex r1 #1 y r2 #2).
        val result = if (!esTarjeta || permiteUltimoConocido) shiftRepository.getCurrentShift(venueId)
            else withTimeoutOrNull(12_000L) { shiftRepository.getCurrentShift(venueId) } ?: return CajaParaCobrar(null, sinRespuesta = true)
        return when (result) {
            is com.jaac.avoqado_tpv.core.domain.models.Result.Success ->
                // Quien puede cobrar con la última caja conocida (efectivo) también puede con una abierta sin confirmar.
                CajaParaCobrar(result.data, sinRespuesta = result.data?.sinConfirmar == true && !(permiteUltimoConocido &&
                    result.data.status == com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN))
            is com.jaac.avoqado_tpv.core.domain.models.Result.Error -> {
                val ultima = if (esEfectivo && result.exception.servidorNoContesto) {
                    shiftRepository.getCachedOpenShift(venueId)?.also {
                        Timber.w("⚠️ [Payment] Servidor sin contestar — efectivo con el último turno abierto guardado ${it.id}")
                    }
                } else if (settings.requireAvoqadoServerForCardPayment || !isCobro ||
                    connectionStateManager.isFullyConnected()
                ) {
                    null // a failed fetch blocks the charge
                } else {
                    shiftRepository.getCachedOpenShift(venueId)?.also {
                        Timber.w("⚠️ [Payment] Backend unreachable — offline shift fallback to cached OPEN shift ${it.id}")
                    }
                }
                CajaParaCobrar(ultima, sinRespuesta = ultima == null && result.exception.servidorNoContesto)
            }
        }
    }

    private fun getSplitContextForFlow(): SplitContext? =
        sessionSnapshot.splitContext

    private fun hasFeature(feature: PaymentFeature): Boolean =
        sessionSnapshot.features.contains(feature)

    private fun shouldShowRatingScreen(): Boolean =
        hasFeature(PaymentFeature.RATING_COLLECTION)

    private fun shouldShowTipScreen(): Boolean =
        hasFeature(PaymentFeature.TIP_COLLECTION)

    private fun shouldShowPreVerification(): Boolean =
        hasFeature(PaymentFeature.PRE_VERIFICATION)

    private fun showTipScreen(amount: String, rating: Int?, settings: com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings) {
        val defaultTipPercentage = settings.defaultTipPercentage ?: 15
        val defaultTipAmount = calculateTipAmount(amount, defaultTipPercentage)
        _state.value = PaymentState.CollectingTip(
            amount = amount,
            rating = rating,
            selectedTipPercentage = defaultTipPercentage,
            tipAmount = defaultTipAmount
        )
    }

    private fun routeToPreVerificationOrMerchant(
        subtotal: String,
        tipAmount: String,
        rating: Int?,
        settings: com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings,
        source: String
    ): Boolean {
        if (PaymentFlowGate.nextAfterTip(sessionSnapshot.features) == PrePaymentNextStep.VERIFY_PRE_PAYMENT) {
            if (goToPrePaymentVerification(
                    amount = subtotal,
                    tipAmount = tipAmount,
                    rating = rating,
                    settings = settings,
                    source = source
                )
            ) {
                return true
            }
        }

        val totalAmount = calculateTotal(subtotal, tipAmount)
        proceedToMerchantSelection(subtotal, tipAmount, totalAmount, rating)
        return false
    }

    private fun handlePrePaymentGate(
        nextStep: PrePaymentNextStep,
        amount: String,
        rating: Int?,
        settings: com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings,
        skipReason: String,
        verificationSource: String,
        skipLog: String
    ) {
        when (nextStep) {
            PrePaymentNextStep.COLLECT_RATING -> {
                _state.value = PaymentState.CollectingRating(amount = amount, rating = rating ?: 0)
            }
            PrePaymentNextStep.COLLECT_TIP -> {
                Timber.d("➡️ [Payment Flow] Moving to tip screen")
                showTipScreen(amount, rating, settings)
            }
            PrePaymentNextStep.VERIFY_PRE_PAYMENT,
            PrePaymentNextStep.SELECT_MERCHANT -> {
                // 🪑 D9: sin pantalla de propina, la de la mesa (si la hay); si no, "0.00" como siempre.
                val tipAmount = propinaYaElegida ?: "0.00"
                Timber.d("⏭️ [Payment Flow] Skipping $skipLog (disabled in TPV settings) | tip=$tipAmount")
                updateSessionSnapshot(reason = skipReason, amountOverride = amount, tipOverride = tipAmount, ratingOverride = rating)

                routeToPreVerificationOrMerchant(
                    subtotal = amount,
                    tipAmount = tipAmount,
                    rating = rating,
                    settings = settings,
                    source = verificationSource
                )
            }
        }
    }

    /**
     * 🥝 KIOSK MODE: Enable/disable kiosk cash payment flow
     *
     * When enabled (true), cash payments go to AwaitingCashConfirmation state
     * instead of recording immediately. Staff must confirm they received
     * the cash before the payment is recorded to backend.
     *
     * **McDonald's/Cinépolis Pattern:**
     * - Customer selects "Efectivo" → Shows "Espera al empleado" screen
     * - Receipt auto-prints with amount owed
     * - Staff enters PIN to confirm they received cash
     * - ONLY THEN payment is recorded to backend
     *
     * @param isKiosk true = kiosk mode (deferred recording), false = normal flow
     */
    /**
     * 📡 Set socket payment source info (for sending result back via Socket.IO)
     *
     * 🔴 UN VM = UNA SOLICITUD (D.7, 2026-09-11). Este VM vive atado a SU entrada de navegación
     * (`hiltViewModel()` en PaymentScreen) y un cobro remoto nuevo siempre llega en una entrada
     * NUEVA. Pero la pantalla que sale se recomponía y releía el `previousBackStackEntry`, que ya
     * traía los argumentos del cobro SIGUIENTE: este VM adoptaba el id de B con el contexto de A,
     * y su cancelación (resetPayment) o su resultado salían en nombre de B. Por eso la PRIMERA
     * llamada fija el vínculo (la de un cobro local también: llega con null, null) y ninguna
     * posterior lo cambia. Tampoco un (null, null) posterior borra el enlace: el mismo defecto que
     * AngelPay cerró el 2026-08-10. La navegación ya lee los argumentos una sola vez; esto es la
     * segunda puerta, y si alguna vez se toca se registra (Crashlytics, sin datos del cobro).
     * El VM del kiosco (fuera del NavHost, con alcance de la Activity) sólo recibe (null, null).
     */
    fun setSocketPaymentSource(source: String?, requestId: String?) {
        if (vinculoDeSolicitudFijado) {
            if (source != null && requestId != null && requestId != solicitudVinculada) {
                Timber.w(
                    "📡 [Socket-Payment] Solicitud ajena ignorada: este cobro es de %s y llegó %s",
                    solicitudVinculada ?: "un cobro local", requestId,
                )
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.recordSolicitudRemotaAjena(
                    riel = "blumon",
                    solicitudDelCobro = solicitudVinculada,
                    solicitudRecibida = requestId,
                )
            }
            return
        }
        vinculoDeSolicitudFijado = true
        entradaOriginalRemota = source != null
        val idValido = requestId?.takeIf { it.isNotBlank() }
        solicitudVinculada = idValido?.takeIf { source != null }
        _paymentSource = source
        _socketRequestId = idValido
        if (source == "SOCKET") {
            Timber.i("📡 [Socket-Payment] Source set: source=$source, requestId=$requestId")
        }
    }

    /**
     * 🔒 D6 (2-nov, «ninguna duda de cobro sin salida»): ¿este cobro conserva la identidad con la que nació? La libreta acepta
     * contextos locales, así que sólo este VM sabe que nació remoto. Una entrada local siempre pasa; una remota sólo con su id
     * original, tal cual, en el enlace que va al contexto. Sin esto, tras limpiar el enlace (final ya emitido, cancel del POS,
     * [resetPayment]) el mismo VM cobraría como venta local y la sonda de esa solicitud no encontraría su ejecución. Nunca se
     * reconstruye el id desde otro lado: se rechaza. `RemotePaymentRequestEntity.from` marca la fila como nacida bajo la barrera
     * porque esta guarda existe.
     */
    private fun laIdentidadRemotaSigueIntacta(): Boolean =
        !entradaOriginalRemota || (solicitudVinculada != null && _socketRequestId == solicitudVinculada)

    fun setSocketProcessedByStaffId(staffId: String?) {
        updateSessionSnapshot(
            reason = "setSocketProcessedByStaffId",
            socketProcessedByStaffIdOverride = staffId?.takeIf { it.isNotBlank() },
            socketProcessedByStaffIdClear = staffId.isNullOrBlank()
        )
    }

    fun setKioskPaymentMode(isKiosk: Boolean, staffId: String? = null) {
        Timber.i("🥝 [KIOSK] Payment mode set: isKiosk=$isKiosk, staffId=$staffId")
        if (isKiosk) {
            _flowOrigin.value = PaymentFlowOrigin.KIOSK
        }
        updateSessionSnapshot(
            reason = "setKioskPaymentMode",
            kioskModeOverride = isKiosk,
            kioskStaffIdOverride = staffId
        )
    }

    private fun resolveAttributionStaffId(): String {
        sessionSnapshot.socketProcessedByStaffId?.takeIf { it.isNotBlank() }?.let {
            Timber.i("📡 [Socket] Using processedByStaffId override for attribution: $it")
            return it
        }

        if (sessionSnapshot.isKioskPayment && !sessionSnapshot.kioskStaffId.isNullOrBlank()) {
            Timber.i("🥝 [KIOSK] Using kiosk staff ID for payment attribution: ${sessionSnapshot.kioskStaffId}")
            return sessionSnapshot.kioskStaffId!!
        }

        return currentStaffId
    }

    /**
     * ⚡ Performance: Lazy-load merchants only when needed
     * Called before showing merchant selection or auto-selecting merchant
     *
     * 🔒 THREAD-SAFE: Uses CompletableDeferred to signal completion.
     * Callers can await merchantsLoadingDeferred to ensure merchants are loaded.
     */
    private fun ensureMerchantsLoaded() {
        if (merchantsLoaded) {
            Timber.d("🏪 [Merchants] Already observing, skipping...")
            return
        }
        merchantsLoaded = true
        Timber.d("🏪 [Merchants] Starting merchant flow observation...")

        // 🏪 OBSERVE merchants continuously (NOT .first() snapshot!)
        // This fixes race condition where backend fetch completes AFTER ViewModel loads
        // When MerchantRepository.updateMerchants() is called, this collector receives update
        viewModelScope.launch {
            try {
                getMerchantsUseCase().collect { merchantList ->
                    val previousCount = _merchants.value.size
                    _merchants.value = merchantList

                    // Log changes for debugging
                    if (previousCount != merchantList.size || previousCount == 0) {
                        Timber.i("🏪 [Merchants] Updated: ${merchantList.size} accounts")
                        merchantList.forEach { merchant ->
                            Timber.d("   📦 ${merchant.displayName} (${merchant.serialNumber}, posId: ${merchant.posId}, env: ${merchant.environment})")
                        }
                    }

                    // Track current merchant from SDK manager (only on first emission)
                    if (_currentMerchant.value == null) {
                        _currentMerchant.value = multiMerchantSDKManager.getCurrentMerchant()
                        Timber.d("🏪 [Merchants] Current account: ${_currentMerchant.value?.displayName ?: "Default"}")
                    }

                    // 🔒 Signal that merchants are loaded (first emission)
                    if (!merchantsLoadingDeferred.isCompleted) {
                        merchantsLoadingDeferred.complete(Unit)
                        Timber.d("✅ [Merchants] Initial load complete - deferred signaled")
                    }
                }
            } catch (e: CancellationException) {
                // Expected when ViewModel is destroyed during navigation - rethrow per coroutines best practice
                Timber.d("🏪 [Merchants] Observation cancelled (navigation)")
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [Merchants] Failed to observe merchants")
                // Complete anyway to avoid blocking forever
                if (!merchantsLoadingDeferred.isCompleted) {
                    merchantsLoadingDeferred.complete(Unit)
                }
            }
        }
    }

    /**
     * 🔒 Await until merchants are fully loaded
     * Use this before reading _merchants.value to avoid race conditions
     */
    private suspend fun awaitMerchantsLoaded() {
        ensureMerchantsLoaded()
        merchantsLoadingDeferred.await()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // NEW PAYMENT FLOW: Rating → Tip → Merchant → Payment
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Initiate payment flow - Start with amount input
     *
     * **New Flow (Phase 4):**
     * EnteringAmount → CollectingRating → CollectingTip → SelectingMerchant → Payment
     */
    fun initiatePaymentFlow() {
        Timber.d("🎯 [Payment Flow] Initiating new payment flow")
        _state.value = PaymentState.EnteringAmount()
    }

    /**
     * Submit amount and proceed to rating screen
     *
     * @param amount Payment amount (e.g., "10.00")
     * @param orderId Order ID (null = fast payment, non-null = order payment with inventory deduction)
     * @param orderNumber Order number (for display in receipt)
     * @param splitType Split type (EQUALPARTS, PERPRODUCT, CUSTOMAMOUNT, FULLPAYMENT)
     * @param equalPartsPartySize Total people for EQUALPARTS mode
     * @param equalPartsPayedFor How many parts being paid now
     * @param paidProductIds Product IDs for PERPRODUCT mode
     * @param skipLocalOrderValidation 📱 SERIALIZED SALE: Skip local order lookup (order exists only on backend)
     */
    private fun setOrderContext(
        orderId: String?,
        orderNumber: String?,
        splitType: String?,
        equalPartsPartySize: Int?,
        equalPartsPayedFor: Int?,
        paidProductIds: List<String>,
        skipLocalOrderValidation: Boolean
    ) {
        val orderContextOverride = orderId?.let { resolvedOrderId ->
            OrderContext(
                orderId = resolvedOrderId,
                orderNumber = orderNumber,
                tableId = null,
                skipLocalOrderValidation = skipLocalOrderValidation
            )
        }

        val splitContextOverride = splitType?.let { resolvedSplitType ->
            SplitContext(
                type = SplitType.fromValue(resolvedSplitType),
                equalPartsPartySize = equalPartsPartySize,
                equalPartsPayedFor = equalPartsPayedFor,
                paidProductIds = paidProductIds
            )
        }

        if (orderId == null) {
            if (splitType != null ||
                equalPartsPartySize != null ||
                equalPartsPayedFor != null ||
                paidProductIds.isNotEmpty()
            ) {
                Timber.w("⚠️ [Order Context] Fast payment received split data - clearing for safety")
            }
            updateSessionSnapshot(
                reason = "setOrderContext-fast",
                orderContextOverride = null,
                splitContextOverride = null
            )
            return
        }

        updateSessionSnapshot(
            reason = "setOrderContext-order",
            orderContextOverride = orderContextOverride,
            splitContextOverride = splitContextOverride
        )
    }

    fun submitAmount(
        amount: String,
        orderId: String? = null,
        orderNumber: String? = null,
        splitType: String? = null,
        equalPartsPartySize: Int? = null,
        equalPartsPayedFor: Int? = null,
        paidProductIds: List<String> = emptyList(),
        skipLocalOrderValidation: Boolean = false
    ) {
        propinaYaElegida = null
        iniciarCobroDelMonto(
            amount, orderId, orderNumber, splitType, equalPartsPartySize, equalPartsPayedFor, paidProductIds, skipLocalOrderValidation
        )
    }

    /**
     * 🪑 D9 (12-nov): el cobro con tarjeta de una mesa cuya propina ya escribió el mesero. Mismo camino que [submitAmount]
     * (calificación si está prendida), pero sin pantalla de propina: se cobra [propinaCents]. Con 0 o menos es un
     * [submitAmount] normal (la terminal la pregunta).
     */
    fun submitAmountConPropinaYaElegida(
        amount: String,
        propinaCents: Long,
        orderId: String? = null,
        orderNumber: String? = null,
        splitType: String? = null,
        equalPartsPartySize: Int? = null,
        equalPartsPayedFor: Int? = null,
        paidProductIds: List<String> = emptyList(),
        skipLocalOrderValidation: Boolean = false
    ) {
        propinaYaElegida = if (propinaCents > 0L) formatCentsToAmountString(propinaCents) else null
        Timber.d("🪑 [Payment Flow] Propina de la mesa: ${propinaYaElegida ?: "ninguna"}")
        iniciarCobroDelMonto(
            amount, orderId, orderNumber, splitType, equalPartsPartySize, equalPartsPayedFor, paidProductIds, skipLocalOrderValidation
        )
    }

    private fun iniciarCobroDelMonto(
        amount: String,
        orderId: String?,
        orderNumber: String?,
        splitType: String?,
        equalPartsPartySize: Int?,
        equalPartsPayedFor: Int?,
        paidProductIds: List<String>,
        skipLocalOrderValidation: Boolean
    ) {
        Timber.d("💰 [Payment Flow] Amount entered: $$amount")
        isSkipReviewFlow = false
        configurePaymentContext(
            logPrefix = "📦 [Payment Flow]",
            orderId = orderId,
            orderNumber = orderNumber,
            splitType = splitType,
            equalPartsPartySize = equalPartsPartySize,
            equalPartsPayedFor = equalPartsPayedFor,
            paidProductIds = paidProductIds,
            skipLocalOrderValidation = skipLocalOrderValidation
        )
        updateSessionSnapshot(reason = "submitAmount", amountOverride = amount)

        // ⚡ Performance: Pre-load merchants early so they're ready when needed
        // This runs async but gives time for merchants to load before submitTip() needs them
        ensureMerchantsLoaded()

        // ⚙️ TPV Settings: Check which screens to show in payment flow
        val tpvSettings = tpvSettingsRepository.getCurrentSettings()
        Timber.d("⚙️ [Payment Flow] showReview=${shouldShowRatingScreen()}, showTip=${shouldShowTipScreen()}, showPreVerification=${shouldShowPreVerification()}")

        handlePrePaymentGate(
            nextStep = PaymentFlowGate.nextAfterAmount(sessionSnapshot.features),
            amount = amount,
            rating = null,
            settings = tpvSettings,
            skipReason = "submitAmount-skipReviewTip",
            verificationSource = " (no rating/tip)",
            skipLog = "review and tip screens"
        )
    }

    /**
     * Wait for network connectivity with timeout.
     *
     * Used before merchant refresh when fallback accounts are detected.
     * Polls ConnectionStateManager every 500ms up to [timeoutMs].
     *
     * @return true if connected within timeout, false on timeout
     */
    private suspend fun awaitConnectivity(timeoutMs: Long): Boolean {
        if (connectionStateManager.isFullyConnected()) return true
        val startTime = System.currentTimeMillis()
        while (System.currentTimeMillis() - startTime < timeoutMs) {
            delay(500)
            if (connectionStateManager.isFullyConnected()) return true
        }
        return false
    }

    /**
     * Helper function to proceed to merchant selection (handles auto-skip for single merchant)
     *
     * 🔄 SMART RETRY: If merchants are fallback (startup fetch failed), waits for connectivity
     * and re-fetches from backend before showing the selection screen.
     *
     * 🥝 KIOSK MODE: When in kiosk mode with a configured default merchant,
     * automatically selects that merchant and starts payment immediately.
     * This prevents confusing customers with merchant selection.
     */
    private fun proceedToMerchantSelection(subtotal: String, tipAmount: String, totalAmount: String, rating: Int?) {
        if (_isPreparingMerchantSelection.value || merchantSelectionPreparationJob?.isActive == true) {
            Timber.d("⏳ [Payment Flow] Merchant selection preparation already running - duplicate request ignored")
            return
        }

        _isPreparingMerchantSelection.value = true
        val preparationGeneration = ++merchantSelectionPreparationGeneration
        val preparationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                awaitMerchantsLoaded()

            // 🔄 SMART RETRY: Detect fallback merchants and attempt refresh
            // 💵 D2 «Cobrar sin red» (21-oct-2026): sólo si la tarjeta podría cobrar. Sin red o con
            // `soloEfectivo` no se verifica nada por red, y si el refresco no se logra ya no es un error:
            // el efectivo no usa cuentas de pago (`merchantAccountId = null`) y la pantalla sale en sólo
            // efectivo ([motivoSinTarjeta]).
            // 🛑 Un cobro que mandó el POS no ofrece efectivo: ahí se conservan EXACTAMENTE los caminos de
            // antes (refresco siempre y sus dos `Error` con «Reintentar», que arman el reloj H.3 de abandono).
            val ofreceEfectivo = CobroRemotoDelPos.permiteEfectivoYCripto(_paymentSource)
            val intentarRefresco = if (ofreceEfectivo) !soloEfectivo && !cardPreflightBlocked() else true
            if (intentarRefresco && merchantRepository.isUsingFallback()) run refresco@{
                Timber.w("⚠️ [Payment Flow] Using fallback merchants - attempting refresh before payment")

                // Show SelectingMerchant state with loading overlay
                _state.value = PaymentState.SelectingMerchant(
                    subtotal = subtotal,
                    tipAmount = tipAmount,
                    totalAmount = totalAmount,
                    rating = rating
                )
                _merchantSwitchingLoading.value = true
                _merchantSwitchMessage.value = "Verificando cuentas de pago..."

                // Wait for network connectivity (SIM→WiFi transition typically 3-5s)
                if (!connectionStateManager.isFullyConnected()) {
                    _merchantSwitchMessage.value = "Esperando conexión..."
                }
                val hasConnection = awaitConnectivity(8_000)

                if (!hasConnection) {
                    _merchantSwitchingLoading.value = false
                    _merchantSwitchMessage.value = null
                    if (!ofreceEfectivo) {
                        _state.value = PaymentState.Error(
                            message = "Sin conexión a internet.\n\n" +
                                    "No se pudieron verificar las cuentas de pago. " +
                                    "Verifica tu conexión WiFi e intenta de nuevo.",
                            context = createPaymentContext()
                        )
                        return@launch
                    }
                    Timber.w("⚠️ [Payment Flow] Sin conexion para verificar las cuentas de pago - sólo efectivo")
                    return@refresco
                }

                // Fetch real merchants from backend
                _merchantSwitchMessage.value = "Cargando cuentas de pago..."
                val refreshResult = withContext(Dispatchers.IO) {
                    merchantRepository.refreshMerchants()
                }
                _merchantSwitchingLoading.value = false
                _merchantSwitchMessage.value = null

                if (refreshResult.isFailure || merchantRepository.isUsingFallback()) {
                    Timber.e("❌ [Payment Flow] Merchant refresh failed - still using fallback")
                    if (!ofreceEfectivo) {
                        _state.value = PaymentState.Error(
                            message = "No se pudieron cargar las cuentas de pago.\n\n" +
                                    "Cierra y vuelve a abrir la app, o contacta al administrador.",
                            context = createPaymentContext()
                        )
                        return@launch
                    }
                    return@refresco
                }

                Timber.i("✅ [Payment Flow] Merchants refreshed successfully - continuing payment flow")
            }

            val motivoSinTarjeta = motivoSinTarjeta()
            if (motivoSinTarjeta != null) {
                Timber.i("💵 [Payment Flow] Sólo efectivo | soloEfectivo=$soloEfectivo, cuentasDeRespaldo=${merchantRepository.isUsingFallback()}")
            }

            val merchants = _merchants.value

            // ❌ Sin cuentas y sin efectivo que ofrecer (cobro que mandó el POS): error. Si hay efectivo, sale en sólo efectivo
            // (`MOTIVO_SIN_CUENTA`): no usa cuentas de pago (hz:24d26862:D6).
            if (merchants.isEmpty() && !ofreceEfectivo) {
                Timber.e("❌ [Payment Flow] No merchants available - cannot proceed with payment")
                _state.value = PaymentState.Error(
                    message = "No hay cuentas de pago configuradas.\n\n" +
                            "Contacta al administrador para agregar una cuenta de procesador de pagos.",
                    context = createPaymentContext()
                )
                return@launch
            }

            // 🧭 MERCHANT_ROUTING_RULES (PREMIUM): decide which merchants to OFFER for this charge.
            // Fail-open — any error/offline returns shouldShowAll=true so a rule never blocks a sale.
            // Skipped for kiosk (it uses its own fixed default and hides the selector).
            // 💵 D2: en sólo efectivo tampoco: no hay cuenta que elegir y evaluate() espera hasta 3 s sin red.
            val routingEligibility = if (sessionSnapshot.isKioskPayment || motivoSinTarjeta != null) {
                com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility.disabled()
            } else {
                runCatching {
                    merchantEligibilityRepository.evaluate(
                        totalAmount = totalAmount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO,
                        staffId = resolveAttributionStaffId(),
                    )
                }.getOrElse {
                    if (it is CancellationException) throw it
                    Timber.w(it, "🧭 [Eligibility] evaluate() threw — fail-open (show all)")
                    com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility.disabled()
                }
            }
            _merchantRouting.value = routingEligibility

            // The merchants the cashier can actually pick for THIS charge (filtered by rules, or all).
            val selectableMerchants = if (routingEligibility.shouldShowAll) {
                merchants
            } else {
                merchants.filter { routingEligibility.eligibleMerchantAccountIds.contains(it.merchantAccountId) }
                    .ifEmpty { merchants } // safety net — never leave the selector empty
            }
            if (!routingEligibility.shouldShowAll && selectableMerchants.size < merchants.size) {
                Timber.i("🧭 [Eligibility] Rules narrowed merchants: ${merchants.size} → ${selectableMerchants.size} eligible")
            }

            // 🥝 KIOSK MODE: Pre-select default merchant but STILL show Step 3
            // This allows customers to see order summary and choose between Cash/Card
            val tpvSettings = tpvSettingsRepository.getCurrentSettings()
            val kioskDefaultMerchantId = tpvSettings.kioskDefaultMerchantId

            if (sessionSnapshot.isKioskPayment && !kioskDefaultMerchantId.isNullOrBlank()) {
                // Find the default merchant by ID and pre-select it
                val defaultKioskMerchant = merchants.find {
                    it.merchantAccountId == kioskDefaultMerchantId || it.id == kioskDefaultMerchantId
                }

                if (defaultKioskMerchant != null) {
                    Timber.i("🥝 [KIOSK] Pre-selecting default merchant: ${defaultKioskMerchant.displayName} - hiding merchant selector")
                    _currentMerchant.value = defaultKioskMerchant
                    // 🥝 Hide merchant selector in UI - customer doesn't need to see multiple accounts
                    _hideKioskMerchantSelector.value = true
                } else {
                    Timber.w("🥝 [KIOSK] Default merchant ID '$kioskDefaultMerchantId' not found in available merchants - showing selection")
                    _hideKioskMerchantSelector.value = false
                }
            } else {
                // Not kiosk or no default configured - show normal merchant selection
                _hideKioskMerchantSelector.value = false
            }

            // Pre-select the merchant for this charge (rules-aware). Still shows Step 3 for confirmation.
            val autoSelectId = routingEligibility.autoSelectMerchantAccountId
            val autoSelected = autoSelectId?.let { id -> selectableMerchants.find { it.merchantAccountId == id } }
            when {
                selectableMerchants.isEmpty() -> Unit // sólo efectivo: no hay cuenta que elegir
                autoSelected != null -> {
                    Timber.i("🧭 [Payment Flow] Rules auto-selected: ${autoSelected.displayName} (only eligible account)")
                    _currentMerchant.value = autoSelected
                }
                selectableMerchants.size == 1 -> {
                    val onlyMerchant = selectableMerchants.first()
                    Timber.d("🏪 [Payment Flow] Only 1 selectable merchant (${onlyMerchant.displayName}) → Pre-selecting")
                    _currentMerchant.value = onlyMerchant
                }
                // No selection yet, or the prior selection is no longer eligible → default to first selectable.
                _currentMerchant.value == null ||
                    selectableMerchants.none { it.merchantAccountId == _currentMerchant.value?.merchantAccountId } -> {
                    val defaultMerchant = selectableMerchants.first()
                    Timber.d("🏪 [Payment Flow] Defaulting to first selectable merchant: ${defaultMerchant.displayName}")
                    _currentMerchant.value = defaultMerchant
                }
            }

            // ✅ ALWAYS show Step 3 (SelectingMerchant) - user must see summary & confirm payment method
            _state.value = PaymentState.SelectingMerchant(
                subtotal = subtotal,
                tipAmount = tipAmount,
                totalAmount = totalAmount,
                rating = rating,
                motivoSinTarjeta = motivoSinTarjeta,
            )
            } finally {
                if (merchantSelectionPreparationGeneration == preparationGeneration) {
                    merchantSelectionPreparationJob = null
                    _isPreparingMerchantSelection.value = false
                    _merchantSwitchingLoading.value = false
                    _merchantSwitchMessage.value = null
                }
            }
        }
        merchantSelectionPreparationJob = preparationJob
        preparationJob.start()
    }

    private fun cancelMerchantSelectionPreparation(reason: String) {
        val pendingJob = merchantSelectionPreparationJob
        if (pendingJob == null && !_isPreparingMerchantSelection.value) return

        merchantSelectionPreparationGeneration++
        merchantSelectionPreparationJob = null
        _isPreparingMerchantSelection.value = false
        _merchantSwitchingLoading.value = false
        _merchantSwitchMessage.value = null
        pendingJob?.cancel()
        Timber.d("⏳ [Payment Flow] Merchant selection preparation cancelled: $reason")
    }

    /**
     * Navigate to PRE-payment verification if enabled for this flow (from settings snapshot).
     *
     * Returns true if navigation happened (caller should return), false otherwise.
     */
    private fun goToPrePaymentVerification(
        amount: String,
        tipAmount: String,
        rating: Int?,
        settings: com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings,
        source: String
    ): Boolean {
        if (!shouldShowPreVerification()) {
            return false
        }

        // 🔧 FIX: Generate orderReference ONCE for consistent naming
        val orderRef = OrderNumberFormatter.buildReference(getOrderNumberForFlow())
        Timber.d("📸 [Payment Flow] PRE-payment verification enabled → Going to VerifyingPrePayment$source")
        Timber.d("📸 [Payment Flow] Requirements: requirePhoto=${settings.requireVerificationPhoto}, requireBarcode=${settings.requireVerificationBarcode}, orderRef=$orderRef")

        _state.value = PaymentState.VerifyingPrePayment(
            amount = amount,
            rating = rating,
            tipAmount = tipAmount,
            requirePhoto = settings.requireVerificationPhoto,
            requireBarcode = settings.requireVerificationBarcode,
            orderReference = orderRef
        )
        return true
    }

    /**
     * Update selected merchant in SelectingMerchant state (visual only, no SDK switch yet)
     */
    fun updateSelectedMerchant(merchant: MerchantAccount) {
        if (_state.value is PaymentState.SelectingMerchant) {
            Timber.d("🏪 [Payment Flow] Merchant selected (visual): ${merchant.displayName}")
            _currentMerchant.value = merchant
            updateSessionSnapshot(reason = "updateSelectedMerchant")
        } else {
            Timber.w("⚠️ [Payment Flow] updateSelectedMerchant called outside SelectingMerchant state")
        }
    }

    /**
     * Update rating when user taps a star
     */
    fun updateRating(amount: String, rating: Int) {
        Timber.d("⭐ [Payment Flow] Rating updated: $rating stars")
        _state.value = PaymentState.CollectingRating(amount = amount, rating = rating)
    }

    /**
     * Submit rating and proceed to tip screen (or skip if disabled)
     */
    fun submitRating(amount: String, rating: Int) {
        Timber.d("⭐ [Payment Flow] Rating submitted: $rating stars")
        updateSessionSnapshot(reason = "submitRating", amountOverride = amount, ratingOverride = rating)

        // ⚙️ TPV Settings: Check if tip screen should be shown
        val tpvSettings = tpvSettingsRepository.getCurrentSettings()

        handlePrePaymentGate(
            nextStep = PaymentFlowGate.nextAfterRating(sessionSnapshot.features),
            amount = amount,
            rating = rating,
            settings = tpvSettings,
            skipReason = "submitRating-skipTip",
            verificationSource = " (from submitRating)",
            skipLog = "tip screen"
        )
    }

    /**
     * Skip rating and proceed to tip screen (or skip if disabled)
     */
    fun skipRating(amount: String) {
        Timber.d("⏭️  [Payment Flow] Rating skipped")
        updateSessionSnapshot(reason = "skipRating", amountOverride = amount, ratingOverride = null)

        // ⚙️ TPV Settings: Check if tip screen should be shown
        val tpvSettings = tpvSettingsRepository.getCurrentSettings()

        handlePrePaymentGate(
            nextStep = PaymentFlowGate.nextAfterRating(sessionSnapshot.features),
            amount = amount,
            rating = null,
            settings = tpvSettings,
            skipReason = "skipRating-skipTip",
            verificationSource = " (from skipRating)",
            skipLog = "tip screen"
        )
    }

    /**
     * ⭐ NEW: Select rating and proceed automatically to tip screen
     *
     * This function combines updateRating + submitRating to avoid state race condition
     * when auto-advancing from ReviewScreen after user selects stars.
     *
     * **Why needed:**
     * When ReviewScreen calls updateRating() + onContinue() sequentially,
     * onContinue() uses the OLD rating value before recomposition happens.
     * This function ensures the correct rating value is used when advancing.
     */
    fun selectRatingAndProceed(amount: String, rating: Int) {
        Timber.d("⭐ [Payment Flow] Rating selected and proceeding: $rating stars")
        // Call submitRating directly with the rating value (skip intermediate state update)
        submitRating(amount, rating)
    }

    /**
     * ⭐ TEST PAYMENT / SERIALIZED SALE: Submit amount and skip directly to merchant selection
     *
     * Used for test payments from SuperAdmin screen and serialized sales.
     * Skips rating and tip collection, goes directly to SelectingMerchant state.
     *
     * @param amount Payment amount (e.g., "10.00")
     * @param orderId Order ID (null = fast payment, non-null = order payment with inventory deduction)
     * @param orderNumber Order number (for display in receipt)
     * @param splitType Split type (EQUALPARTS, PERPRODUCT, CUSTOMAMOUNT, FULLPAYMENT)
     * @param equalPartsPartySize Total people for EQUALPARTS mode
     * @param equalPartsPayedFor How many parts being paid now
     * @param paidProductIds Product IDs for PERPRODUCT mode
     * @param skipLocalOrderValidation 📱 SERIALIZED SALE: Skip local order lookup (order exists only on backend)
     */
    fun submitAmountDirectToMerchant(
        amount: String,
        orderId: String? = null,
        orderNumber: String? = null,
        splitType: String? = null,
        equalPartsPartySize: Int? = null,
        equalPartsPayedFor: Int? = null,
        paidProductIds: List<String> = emptyList(),
        skipLocalOrderValidation: Boolean = false
    ) {
        Timber.d("🧪 [Test Payment] Skipping rating/tip, going directly to merchant selection: $$amount")
        propinaYaElegida = null  // 🪑 D9: sólo el cobro de la mesa la usa
        startPaymentWithResolvedInputs(
            amount = amount,
            tipAmount = "0.00",
            rating = null,
            reason = "submitAmountDirectToMerchant",
            logPrefix = "📦 [Test Payment]",
            source = " (direct)",
            orderId = orderId,
            orderNumber = orderNumber,
            splitType = splitType,
            equalPartsPartySize = equalPartsPartySize,
            equalPartsPayedFor = equalPartsPayedFor,
            paidProductIds = paidProductIds,
            skipLocalOrderValidation = skipLocalOrderValidation
        )
        return
    }

    /**
     * 📡 EXTERNAL PAYMENT: Submit amount with tip/rating coming from a remote POS (socket-routed)
     *
     * If required screens are enabled but missing data, falls back to on-device flow.
     */
    fun submitAmountWithExternalInputs(
        amount: String,
        tipCents: Long? = null,
        rating: Int? = null,
        skipReview: Boolean = false,
        orderId: String? = null,
        orderNumber: String? = null,
        splitType: String? = null,
        equalPartsPartySize: Int? = null,
        equalPartsPayedFor: Int? = null,
        paidProductIds: List<String> = emptyList(),
        skipLocalOrderValidation: Boolean = false
    ) {
        // 🪑 D9: el cobro remoto conserva sus reglas; la propina de la mesa no aplica aquí. Si este mismo ViewModel venía de
        // un cobro de mesa sin `resetPayment()`, la sesión todavía no trae TIP_COLLECTION: se vuelve a leer antes de decidir,
        // o la propina del POS saldría en $0.
        if (propinaYaElegida != null) {
            propinaYaElegida = null
            updateSessionSnapshot(reason = "submitAmountWithExternalInputs-sinPropinaDeMesa")
        }
        val settings = tpvSettingsRepository.getCurrentSettings()
        val needsRating = shouldShowRatingScreen()
        val needsTip = shouldShowTipScreen()

        val missingRating = needsRating && rating == null && !skipReview
        val missingTip = needsTip && tipCents == null && !skipReview

        if (missingRating || missingTip) {
            Timber.w("⚠️ [External Payment] Missing rating/tip for enabled screens - falling back to on-device flow")
            // 💵 D10 (Codex r2): falta sólo la calificación y la pantalla de propina está apagada → se califica aquí y se cobra
            // la propina del POS (mismo camino que la propina de Mesas, D9). Con submitAmount salía en $0 tras calificar.
            if (!missingTip && !needsTip && tipCents != null && tipCents > 0L) {
                submitAmountConPropinaYaElegida(
                    amount = amount,
                    propinaCents = tipCents,
                    orderId = orderId,
                    orderNumber = orderNumber,
                    splitType = splitType,
                    equalPartsPartySize = equalPartsPartySize,
                    equalPartsPayedFor = equalPartsPayedFor,
                    paidProductIds = paidProductIds,
                    skipLocalOrderValidation = skipLocalOrderValidation
                )
                return
            }
            submitAmount(
                amount = amount,
                orderId = orderId,
                orderNumber = orderNumber,
                splitType = splitType,
                equalPartsPartySize = equalPartsPartySize,
                equalPartsPayedFor = equalPartsPayedFor,
                paidProductIds = paidProductIds,
                skipLocalOrderValidation = skipLocalOrderValidation
            )
            return
        }

        Timber.d("🔵 [External Payment] Using external inputs | amount=$amount | tipCents=$tipCents | rating=$rating | skipReview=$skipReview")

        // 💵 D10 (16-nov): la propina que manda el POS se cobra SIEMPRE que venga. Apagar la «Pantalla de Propina» sólo
        // salta la pregunta en la terminal; antes también tiraba el monto y la PAX cobraba sólo el subtotal (desde 2.7.1).
        // La Nexgo ya la conservaba (`pendingTip`).
        val resolvedTip = if (tipCents != null && tipCents > 0L) formatCentsToAmountString(tipCents) else "0.00"
        val resolvedRating = if (needsRating) rating else null

        startPaymentWithResolvedInputs(
            amount = amount,
            tipAmount = resolvedTip,
            rating = resolvedRating,
            reason = "submitAmountExternal",
            logPrefix = "📦 [External Payment]",
            source = " (external)",
            orderId = orderId,
            orderNumber = orderNumber,
            splitType = splitType,
            equalPartsPartySize = equalPartsPartySize,
            equalPartsPayedFor = equalPartsPayedFor,
            paidProductIds = paidProductIds,
            skipLocalOrderValidation = skipLocalOrderValidation
        )
        return
    }

    /**
     * Submit tip and proceed to verification (if enabled) or merchant selection
     *
     * 🔒 RACE CONDITION FIX: Now awaits merchants to be fully loaded before reading them.
     * Previously, ensureMerchantsLoaded() was async and _merchants.value could be empty.
     *
     * 📸 PRE-PAYMENT VERIFICATION: If showVerificationScreen is enabled, route to
     * VerifyingPrePayment state BEFORE selecting merchant/processing payment.
     */
    fun submitTip(subtotal: String, tipAmount: String, rating: Int?) {
        if (_isPreparingMerchantSelection.value) {
            Timber.d("⏳ [Payment Flow] submitTip ignored while merchant selection is preparing")
            return
        }
        Timber.d("💵 [Payment Flow] submitTip called with: subtotal='$subtotal', tipAmount='$tipAmount', rating=$rating")

        val totalAmount = calculateTotal(subtotal, tipAmount)

        Timber.d("💵 [Payment Flow] Calculated total: '$totalAmount' (subtotal='$subtotal' + tip='$tipAmount')")

        // ⭐ Save tip and rating for backend recording
        updateSessionSnapshot(reason = "submitTip", amountOverride = subtotal, tipOverride = tipAmount, ratingOverride = rating)

        // 📸 PRE-PAYMENT VERIFICATION: Check if verification is enabled
        // ⚠️ CRITICAL: Use synchronous getCurrentSettings(), NOT async _tpvSettings.value
        // (same pattern as submitRating - _tpvSettings.value might be null due to async load)
        val settings = tpvSettingsRepository.getCurrentSettings()
        if (routeToPreVerificationOrMerchant(
                subtotal = subtotal,
                tipAmount = tipAmount,
                rating = rating,
                settings = settings,
                source = ""
            )
        ) {
            return
        }

        // routeToPreVerificationOrMerchant already handled merchant selection
    }

    /**
     * Skip tip (no tip) and proceed to verification (if enabled) or merchant selection
     *
     * 🔒 RACE CONDITION FIX: Now awaits merchants to be fully loaded before reading them.
     * Previously, ensureMerchantsLoaded() was async and _merchants.value could be empty.
     *
     * 📸 PRE-PAYMENT VERIFICATION: If showVerificationScreen is enabled, route to
     * VerifyingPrePayment state BEFORE selecting merchant/processing payment.
     */
    fun skipTip(subtotal: String, rating: Int?) {
        if (_isPreparingMerchantSelection.value) {
            Timber.d("⏳ [Payment Flow] skipTip ignored while merchant selection is preparing")
            return
        }
        Timber.d("⏭️  [Payment Flow] Tip skipped")

        // ⭐ Save zero tip and rating for backend recording
        updateSessionSnapshot(reason = "skipTip", amountOverride = subtotal, tipOverride = "0.00", ratingOverride = rating)

        // 📸 PRE-PAYMENT VERIFICATION: Check if verification is enabled
        // ⚠️ CRITICAL: Use synchronous getCurrentSettings(), NOT async _tpvSettings.value
        // (same pattern as submitRating - _tpvSettings.value might be null due to async load)
        val settings = tpvSettingsRepository.getCurrentSettings()
        if (routeToPreVerificationOrMerchant(
                subtotal = subtotal,
                tipAmount = "0.00",
                rating = rating,
                settings = settings,
                source = " (no tip)"
            )
        ) {
            return
        }

        // routeToPreVerificationOrMerchant already handled merchant selection
    }

    /**
     * Update tip percentage selection
     */
    fun updateTipPercentage(amount: String, rating: Int?, percentage: Int) {
        val tipAmount = calculateTipAmount(amount, percentage)
        Timber.d("💵 [Payment Flow] Tip percentage selected: $percentage% = $$tipAmount")
        _state.value = PaymentState.CollectingTip(
            amount = amount,
            rating = rating,
            selectedTipPercentage = percentage,
            tipAmount = tipAmount
        )
    }

    /**
     * Update custom tip amount
     */
    fun updateCustomTip(amount: String, rating: Int?, customTip: String) {
        Timber.d("💵 [Payment Flow] Custom tip entered: $$customTip")
        _state.value = PaymentState.CollectingTip(
            amount = amount,
            rating = rating,
            selectedTipPercentage = null,
            tipAmount = customTip
        )
    }

    /**
     * ⭐ NEW: Select tip percentage and proceed automatically to merchant selection
     *
     * This function combines updateTipPercentage + submitTip to avoid state race condition
     * when auto-advancing from TipScreen after user selects a percentage.
     *
     * **Why needed:**
     * When TipScreen calls updateTipPercentage() + onContinue() sequentially,
     * onContinue() uses the OLD state value before recomposition happens.
     * This function ensures the correct tip value is used when advancing.
     */
    fun selectTipPercentageAndProceed(amount: String, rating: Int?, percentage: Int) {
        val tipAmount = calculateTipAmount(amount, percentage)
        Timber.d("💵 [Payment Flow] Tip percentage selected and proceeding: $percentage% = $$tipAmount")

        // Call submitTip directly with calculated values (skip intermediate state update)
        submitTip(amount, tipAmount, rating)
    }

    /**
     * ⭐ NEW: Select custom tip and proceed automatically to merchant selection
     *
     * This function combines updateCustomTip + submitTip to avoid state race condition
     * when auto-advancing from TipScreen after user confirms custom amount.
     */
    fun selectCustomTipAndProceed(amount: String, rating: Int?, customTip: String) {
        Timber.d("💵 [Payment Flow] Custom tip selected and proceeding: $$customTip")

        // Call submitTip directly with custom value (skip intermediate state update)
        submitTip(amount, customTip, rating)
    }

    /**
     * Calculate tip amount based on percentage
     */
    private fun calculateTipAmount(subtotal: String, percentage: Int): String {
        val subtotalDecimal = subtotal.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val tip = subtotalDecimal.multiply(java.math.BigDecimal(percentage))
            .divide(java.math.BigDecimal(100), 2, java.math.RoundingMode.HALF_UP)
        return tip.toString()
    }

    /**
     * Calculate total amount (subtotal + tip)
     */
    private fun calculateTotal(subtotal: String, tipAmount: String): String {
        Timber.d("🧮 [calculateTotal] Input: subtotal='$subtotal', tipAmount='$tipAmount'")

        val subtotalDecimal = subtotal.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val tipDecimal = tipAmount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO

        Timber.d("🧮 [calculateTotal] Parsed: subtotalDecimal=$subtotalDecimal, tipDecimal=$tipDecimal")

        val total = subtotalDecimal.add(tipDecimal)

        Timber.d("🧮 [calculateTotal] Result: $total")

        return total.toString()
    }

    /**
     * Convert decimal amount to cents for PreTrans (EMV kernel)
     *
     * PreTrans/EMV kernel expects INTEGER cents (Long.parseLong compatible).
     * - Input: "10.00" → Output: "1000" (cents)
     * - Input: "10.50" → Output: "1050" (cents)
     *
     * ⚠️ IMPORTANT: This is ONLY for PreTrans. SaleIcc uses formatAmountDecimal() instead.
     */
    private fun convertToCents(amount: String): String {
        val amountDecimal = amount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val cents = amountDecimal.multiply(java.math.BigDecimal(100))
            .setScale(0, java.math.RoundingMode.HALF_UP)
        return cents.toLong().toString()
    }

    /**
     * Format amount as decimal string for SaleIcc (Blumon API)
     *
     * SaleIcc/Blumon API expects DECIMAL format with 2 decimal places.
     * - Input: "10" → Output: "10.00"
     * - Input: "10.5" → Output: "10.50"
     *
     * Per Edgardo Olvera (2025-01-21): "Es float... Si tienes que poner un decimal"
     */
    private fun formatAmountDecimal(amount: String): String {
        val amountDecimal = amount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        return String.format(java.util.Locale.US, "%.2f", amountDecimal)
    }

    /**
     * 🧾 SSOT helpers: prefer PaymentSession snapshot, fallback to legacy fields.
     *
     * These are transitional accessors while we migrate the full ViewModel to PaymentSession.
     */
    private fun getAmountForFlow(): String =
        sessionSnapshot.amount.toPlainString()

    private fun getTipForFlow(): String =
        sessionSnapshot.tip.toPlainString()

    private fun getRatingForFlow(): Int? =
        sessionSnapshot.rating

    private fun getAmountCentsForFlow(): String =
        convertToCents(getAmountForFlow())

    private fun configurePaymentContext(
        logPrefix: String,
        orderId: String? = null,
        orderNumber: String? = null,
        splitType: String? = null,
        equalPartsPartySize: Int? = null,
        equalPartsPayedFor: Int? = null,
        paidProductIds: List<String> = emptyList(),
        skipLocalOrderValidation: Boolean = false
    ) {
        setOrderContext(
            orderId = orderId,
            orderNumber = orderNumber,
            splitType = splitType,
            equalPartsPartySize = equalPartsPartySize,
            equalPartsPayedFor = equalPartsPayedFor,
            paidProductIds = paidProductIds,
            skipLocalOrderValidation = skipLocalOrderValidation
        )
        _flowOrigin.value = when {
            sessionSnapshot.isKioskPayment -> PaymentFlowOrigin.KIOSK
            // 🧾 R78: la cuenta de un folio sólo vive en el servidor (por eso salta Room), pero NUNCA es venta de SIM.
            folioDelCobro != null -> PaymentFlowOrigin.ORDER
            // 🔴 `skipLocalOrderValidation` NO implica venta serializada: el cobro remoto por
            // socket TAMBIÉN la manda en true ("la orden ya la validó el POS emisor",
            // AppNavigation). Clasificar solo por la bandera disfrazaba TODO cobro remoto de
            // orden como venta de SIM → pantalla de éxito SIN QR de recibo y botón "Nueva
            // Venta" (flujo de SIMs) en venues que ni tienen el módulo. SERIALIZED exige
            // además el módulo SERIALIZED_INVENTORY activo — igual que gatea el resto del app.
            skipLocalOrderValidation && _isSerializedInventoryActive.value -> PaymentFlowOrigin.SERIALIZED
            orderId != null -> PaymentFlowOrigin.ORDER
            else -> PaymentFlowOrigin.FAST
        }

        if (orderId != null) {
            Timber.d("$logPrefix Order payment mode: orderId=$orderId, orderNumber=$orderNumber, splitType=$splitType")
        } else {
            Timber.d("$logPrefix Fast payment mode (no order)")
        }
    }

    private fun startPaymentWithResolvedInputs(
        amount: String,
        tipAmount: String,
        rating: Int?,
        reason: String,
        logPrefix: String,
        source: String,
        orderId: String? = null,
        orderNumber: String? = null,
        splitType: String? = null,
        equalPartsPartySize: Int? = null,
        equalPartsPayedFor: Int? = null,
        paidProductIds: List<String> = emptyList(),
        skipLocalOrderValidation: Boolean = false
    ) {
        isSkipReviewFlow = true

        configurePaymentContext(
            logPrefix = logPrefix,
            orderId = orderId,
            orderNumber = orderNumber,
            splitType = splitType,
            equalPartsPartySize = equalPartsPartySize,
            equalPartsPayedFor = equalPartsPayedFor,
            paidProductIds = paidProductIds,
            skipLocalOrderValidation = skipLocalOrderValidation
        )

        updateSessionSnapshot(
            reason = reason,
            amountOverride = amount,
            tipOverride = tipAmount,
            ratingOverride = rating
        )

        val settings = tpvSettingsRepository.getCurrentSettings()
        routeToPreVerificationOrMerchant(
            subtotal = amount,
            tipAmount = tipAmount,
            rating = rating,
            settings = settings,
            source = source
        )
    }

    /**
     * Format cents to decimal string with 2 decimals
     */
    private fun formatCentsToAmountString(amountCents: Long): String {
        return java.math.BigDecimal(amountCents)
            .movePointLeft(2)
            .setScale(2, java.math.RoundingMode.HALF_UP)
            .toPlainString()
    }

    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Start chip card payment with ONLINE bank authorization via Momentum platform
     *
     * Flow: PreTrans → DetectCard → StartEmvTrans → GetEmvTags → SaleIcc (ONLINE) → CompleteEmvTrans (conditional)
     *
     * ⚠️ CRITICAL: CompleteEmvTrans is ONLY called if the card requires ARPC (AIP bit 3 = 1)
     * This prevents error -11 (FailureSecondGenerate) for cards that don't need ARPC.
     */
    fun startPayment(amount: String) {
        startPayment(amount, sessionSnapshot.selectedMsiMonths)
    }

    fun startPayment(amount: String, selectedMsiMonths: Int?) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        if (authorizationUnresolved) { showUnresolvedAuthorization(); return }
        // 🚦 GUARD: Prevent multiple concurrent payment flows (Square/Toast pattern)
        // Critical for slow network: User clicking "Tarjeta" multiple times during API delay
        // Without this guard, each click launches a new payment flow → chaos
        if (_isPaymentInProgress.value) {
            Timber.w("⚠️ [Payment] Payment already in progress - ignoring duplicate click")
            return
        }

        // 🔒 Lock payment immediately (BEFORE any async work)
        // This prevents race conditions where multiple clicks sneak through
        _isPaymentInProgress.value = true

        // 🛡️ IDEMPOTENCY KEY (2026-04-08): Generate the UUID NOW, before any async
        // work. This guarantees that EVERY coroutine that later records this payment
        // (including parallel handlePaymentSuccess calls — the Testarudo bug) reads
        // the same key from sessionSnapshot, so the backend dedupes them atomically.
        // 🧾 SDK propio (Task 7, E0): sin red no se decide; si no, la elección fija la forma del folio (32 hex = motor, siempre nuevo).
        val sinRed = cardPreflightBlocked()
        val eleccion = if (sinRed) null else eleccionDeEstaVenta(selectedMsiMonths)
        val conElMotor = eleccion as? EleccionDelMotor.ConElMotor
        val folioDelMotor = conElMotor?.let { AttemptId.nuevo().valor }
        // H4: el vigía de 60 s cuenta desde ESTE toque, antes de la primera suspensión.
        val toque = folioDelMotor?.let { Toque(AttemptId(it), monotonicClockMs()) }
        toqueDelMotor = toque
        if (folioDelMotor != null) updateSessionSnapshot(reason = "startPayment-motor", paymentAttemptIdOverride = folioDelMotor)
        else ensurePaymentAttemptId()

        // 🛑 Evidencia POR INTENTO (P1, 11-sep): un intento NUEVO arranca sin la evidencia del anterior.
        // Sin esto, un `PROCESSOR_DECLINED` del primer intento seguía pegado y certificaba «no se cobró»
        // sobre un segundo intento que quedó incierto (contactless con TIMEOUT, resultado desconocido).
        negativeOutcomeEvidence = null

        // 🔴 Observador de fases (Testarudo 8-sep-2026): un intento nuevo rearma su
        // único evento y arranca el reloj monotónico. Va DESPUÉS de generar el
        // attemptId para que el reporte diga a qué cobro pertenece.
        paymentPhaseTracker.beginAttempt(
            attemptId = sessionSnapshot.paymentAttemptId,
            flowOrigin = _flowOrigin.value.name,
        )
        startPhaseObserver()

        // 🛡️ Tag the in-flight Blumon card payment so any error during ICC / CTLS /
        // MAG / online auth carries processor + amount + merchant + msi context.
        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentContext(
            processor = "BLUMON",
            method = if (selectedMsiMonths != null) "CARD_MSI_${selectedMsiMonths}" else "CARD",
            merchantId = _currentMerchant.value?.merchantAccountId,
            amount = amount,
            orderId = getOrderIdForFlow(),
            attemptId = sessionSnapshot.paymentAttemptId,
        )

        // ⚡ Show loading state IMMEDIATELY (before coroutine launch)
        // This provides instant feedback even on slow networks
        _state.value = PaymentState.Processing("Iniciando pago...")

        Timber.d("🚦 [Payment] Payment flow started - guard locked")

        updateSessionSnapshot(
            reason = "startPayment",
            amountOverride = amount,
            track2Clear = true,
            emvIssuerCountryClear = true,
            selectedMsiMonthsOverride = selectedMsiMonths,
            selectedMsiMonthsClear = selectedMsiMonths == null
        )
        Timber.i("💳 [MSI] Starting card payment with msi=${selectedMsiMonths ?: "DIRECT"}")

        // ⭐ Get venue and staff context for backend recording
        val venueId = authRepository.getVenueId()
        val staffId = authRepository.getStaffId()

        // 🔐 SESSION VALIDATION: Prevent payment if session expired
        // Bug fix: User was kicked to login MID-PAYMENT because session expired
        // Now we catch this BEFORE starting, showing a clear error
        if (venueId.isNullOrBlank() || staffId.isNullOrBlank()) {
            Timber.w("⚠️ [Payment] No session - venueId=$venueId, staffId=$staffId")
            _isPaymentInProgress.value = false  // 🚦 Release guard
            _state.value = PaymentState.Error(
                message = "Tu sesión expiró.\n\nPor favor inicia sesión de nuevo.",
                canRetry = false
            )
            return
        }

        // 🌐 PREFLIGHT CONNECTIVITY CHECK
        // Block card flow early when terminal is offline and offer cash fallback.
        // cardPreflightBlocked() relaxes the gate to internet-only for cobros when the venue flag allows it.
        if (sinRed) {
            Timber.w("⚠️ [Payment] No connectivity - blocking card payment and offering cash fallback")
            _isPaymentInProgress.value = false  // 🚦 Release guard
            _state.value = PaymentState.Error(
                message = CobroRemotoDelPos.textoSinRedAntesDeCobrar(_paymentSource),
                context = createPaymentContext(),
                canRetry = true,
                showCashFallback = true
            )
            return
        }

        currentVenueId = venueId
        currentStaffId = staffId

        // 🧾 SDK propio (Task 7, punto 6): con el lector del motor, lo que el motor todavía no cobra dice su texto y ofrece efectivo,
        // sin fila y sin SDK, como la salida sin red de arriba (el folio es el UUID de hoy).
        val sinElMotor = when (eleccion) {
            is EleccionDelMotor.TodaviaNo -> eleccion.texto
            EleccionDelMotor.NoSePudoPreparar -> TextosDelMotor.NO_SE_PUDO_PREPARAR
            else -> null
        }
        if (sinElMotor != null) {
            _isPaymentInProgress.value = false  // 🚦 Release guard
            _state.value = PaymentState.Error(sinElMotor, context = createPaymentContext(), canRetry = false, showCashFallback = true)
            return
        }

        // ⚡ Performance: Start PIN dialog collectors only when payment begins
        collectPinDialogFlows()

        Timber.d("🎯 [BlumonPayment] Starting ONLINE chip payment flow: $$amount")
        Timber.d("   💰 Amount: $${getAmountForFlow()} → ${getAmountCentsForFlow()} centavos")
        Timber.d("   🏪 Venue: $currentVenueId | Staff: $currentStaffId | Tip: $${getTipForFlow()}")

        // ⭐ CRITICAL: Validate shift is open before processing payment (Square/Toast pattern)
        // Without an open shift, cash reconciliation is impossible and payments can't be properly tracked
        val preparacion = viewModelScope.launch {
            // 🔧 CRITICAL: Await SDK initialization before proceeding with payment
            // SDK init is triggered after login (LoginViewModel.initializeBlumonSDK)
            // This ensures SDK is ready even if user navigates quickly to payment screen

            // 📺 Update loading message if SDK needs initialization
            // 🧾 SDK propio (Task 7, punto 1): la rama del motor no espera al SDK (en su proceso el SDK no arranca).
            if (folioDelMotor == null && !initializationManager.isInitialized.value) {
                _state.value = PaymentState.Processing("Configurando sistema de pago...")
                Timber.d("⏳ [Payment] SDK not ready - updating loading indicator")
            }

            (if (folioDelMotor != null) Result.success(Unit) else initializationManager.awaitInitialization(antesDeUsarElLector = true)).onFailure { error ->
                Timber.e(error, "❌ [Payment] SDK initialization failed")
                _isPaymentInProgress.value = false  // 🚦 Release guard
                _state.value = PaymentState.Error(
                    message = "Error inicializando sistema de pago.\n\n" +
                             "Por favor, cierra sesión e intenta nuevamente.",
                    context = null
                )
                return@launch
            }

            // ⚡ Turnos desactivados = CERO red. Este fetch corria ANTES de preguntar
            // isShiftSystemEnabled() y un socket medio muerto congelo "iniciar pago"
            // 22s EN SILENCIO (bug real 2026-08-08) — esta fase no tiene vigilante.
            // AngelPay hace el gate desde 2026-05-20; paridad nunca portada a Blumon.
            val intento = sessionSnapshot.paymentAttemptId
            val caja = if (shiftRepository.isShiftSystemEnabled()) resolveCurrentShiftForPayment(currentVenueId, esTarjeta = true) else null
            val currentShift = caja?.shift

            // Durante la espera la cajera pudo salir o el POS cancelar: lo que ya está en pantalla no se pisa ni se pide tarjeta.
            if (!_isPaymentInProgress.value || sessionSnapshot.paymentAttemptId != intento) return@launch

            // hz:6e9bf65f:D1: el servidor no contestó. La caja puede estar abierta: se dice que es la conexión, como la salida sin red de arriba.
            if (caja?.sinRespuesta == true) {
                Timber.w("⚠️ [Payment] El servidor no contestó por la caja: no se pide tarjeta")
                negativeOutcomeEvidence = "PRE_AUTHORIZATION"  // no se llegó al lector: «Cobrar en Efectivo» estrena folio (el del motor no sirve)
                _isPaymentInProgress.value = false  // 🚦 Release guard
                _state.value = PaymentState.Error(
                    message = CobroRemotoDelPos.textoServidorCallado(_paymentSource),
                    context = createPaymentContext(),
                    canRetry = !CobroRemotoDelPos.esCobroDelPos(_paymentSource),
                    showCashFallback = true,
                )
                return@launch
            }

            // ⭐ CRITICAL: Shift System Validation
            // - If enabled (default): Block payment if no shift is open
            // - If disabled (Settings): Bypass check
            if (shiftRepository.isShiftSystemEnabled()) {
                if (currentShift == null || currentShift.status != com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN) {
                    Timber.w("⚠️ [Payment] No active shift - cannot process payment")
                    Timber.w("   → Shift validation required for cash reconciliation and audit trail")
                    Timber.w("   → Pattern: Square POS / Toast POS - always require open shift for payments")
                    _isPaymentInProgress.value = false  // 🚦 Release guard
                    _state.value = PaymentState.Error(
                        message = "No hay caja abierta.\n\n" +
                                 "Abre la caja para procesar pagos.",
                        context = null,
                        showOpenShiftButton = true  // ⭐ Show "Abrir Turno" button in dialog
                    )
                    return@launch
                }
                // Save shiftId for backend recording
                currentShiftId = currentShift.id
                Timber.d("✅ [Payment] Shift validation passed: ${currentShift.id} (${currentShift.staffName})")
            } else {
                currentShiftId = null
                Timber.i("ℹ️ [Payment] Shift system disabled - bypassing shift check")
            }

            // 🔓 Merchant Validation (Split Payment)
            // Allow multi-merchant split payments by default.
            // 📱 SERIALIZED SALE: Skip local validation when order was created by backend quick-sell API
            val orderIdForValidation = getOrderIdForFlow()
            val skipLocalValidation = shouldSkipLocalValidation()

            if (orderIdForValidation != null && !skipLocalValidation) {
                Timber.i("🔓 [Merchant Validation] Disabled - allowing multi-merchant split payments")
            } else if (orderIdForValidation != null && skipLocalValidation) {
                // 📱 SERIALIZED SALE: Order was created by backend quick-sell API, not synced locally
                Timber.i("📱 [Merchant Validation] Skipping local order validation (serialized sale - order exists on backend only)")
                Timber.d("   orderId=$orderIdForValidation | skipLocalOrderValidation=true")
            }

            /* Optional validation path (disabled):
            if (orderIdForValidation != null && !skipLocalValidation) {
                try {
                    val order = orderSyncCoordinator.getLocalOrder(orderIdForValidation)

                    if (order == null) {
                        Timber.e("❌ [Merchant Validation] Order not found: $orderIdForValidation")
                        _state.value = PaymentState.Error(
                            message = "Cuenta no encontrada.\n\nVerifica que la cuenta existe e intenta nuevamente.",
                            context = null
                        )
                        return@launch
                    }

                    // Check if order has partial payment with different merchant
                    if (order.merchantAccountId != null && order.paymentStatus == com.jaac.avoqado_tpv.features.ordering.domain.PaymentStatus.PARTIAL) {
                        val currentMerchantId = _currentMerchant.value?.merchantAccountId
                        val orderMerchantId = order.merchantAccountId

                        if (currentMerchantId != orderMerchantId) {
                            Timber.w("⚠️ [Merchant Validation] Split payment merchant mismatch")
                            Timber.w("   Order merchant: $orderMerchantId (${order.merchantAccountName})")
                            Timber.w("   Current merchant: $currentMerchantId (${_currentMerchant.value?.displayName})")

                            _state.value = PaymentState.Error(
                                message = "Esta cuenta tiene un pago parcial con otra cuenta de cobro (${order.merchantAccountName}).\n\n" +
                                         "Debes continuar pagando con la misma cuenta para evitar problemas de reconciliación.\n\n" +
                                         "Cuenta actual: ${_currentMerchant.value?.displayName ?: "Ninguna"}\n" +
                                         "Cuenta requerida: ${order.merchantAccountName ?: "Desconocida"}",
                                context = null
                            )
                            return@launch
                        }

                        Timber.d("✅ [Merchant Validation] Split payment merchant matches: $currentMerchantId")
                    } else {
                        Timber.d("✅ [Merchant Validation] No merchant lock (first payment or full payment)")
                    }
                } catch (e: Exception) {
                    Timber.e(e, "❌ [Merchant Validation] Error validating merchant")
                    _state.value = PaymentState.Error(
                        message = "Error validando cuenta de pago.\n\nIntenta nuevamente.",
                        context = null
                    )
                    return@launch
                }
            } else if (orderIdForValidation != null && skipLocalValidation) {
                // 📱 SERIALIZED SALE: Order was created by backend quick-sell API, not synced locally
                Timber.i("📱 [Merchant Validation] Skipping local order validation (serialized sale - order exists on backend only)")
                Timber.d("   orderId=$orderIdForValidation | skipLocalOrderValidation=true")
            }
            */

            // 🧾 SDK propio (Task 7): el motor se pide aquí, fuera del hilo principal y ANTES de reservar. Puede esperar a la vuelta del
            // motor: si mientras tanto la cajera canceló o la venta cambió, no se reserva ni se lee tarjeta. Si no se arma, se ve en
            // pantalla con «Cobrar en Efectivo», nunca una pantalla trabada. Task 16: el folio del motor no tiene fila de la app.
            val motor = conElMotor?.let { motorDelProceso?.motor(it.af) }
            if (folioDelMotor != null) {
                if (!_isPaymentInProgress.value || sessionSnapshot.paymentAttemptId != folioDelMotor) return@launch
                if (motor == null) {
                    negativeOutcomeEvidence = "PRE_AUTHORIZATION"  // sin fila: «Cobrar en Efectivo» no se queda con el folio del motor
                    _isPaymentInProgress.value = false
                    _state.value = PaymentState.Error(
                        TextosDelMotor.NO_SE_PUDO_PREPARAR, context = createPaymentContext(), canRetry = false, showCashFallback = true,
                    )
                    return@launch
                }
            }
            // Hito 3 (D-2): una cuenta con dinero de tarjeta que Avoqado todavía no tiene no pide otra tarjeta. Con el SDK se mira sólo el
            // motor (la reserva de abajo mira lo suyo y sabe nombrarlo). Si no se puede leer, tampoco se pide.
            getOrderIdForFlow()?.let { cuenta ->
                val apartada = try {
                    if (folioDelMotor != null) paymentAttemptLedger.hayDineroEnJuegoDeLaVenta(cuenta)
                    else paymentAttemptLedger.elMotorApartaLaVenta(cuenta)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w("🧾 [Motor] no se pudo leer si la cuenta tiene un cobro con tarjeta: %s", e.javaClass.simpleName)
                    null
                }
                if (!_isPaymentInProgress.value || sessionSnapshot.paymentAttemptId != intento) return@launch
                if (apartada != false) {
                    negativeOutcomeEvidence = "PRE_AUTHORIZATION"
                    _isPaymentInProgress.value = false
                    _state.value = PaymentState.Error(
                        if (apartada == null) TextosDelMotor.NO_SE_PUDO_PREPARAR else TARJETA_REGISTRANDOSE,
                        // Apartada no ofrece «Reintentar»: no relee la cuenta y, ya registrado el primero, cobraría otra vez el importe de antes.
                        context = createPaymentContext(), canRetry = apartada == null,
                    )
                    return@launch
                }
            }
            // Freeze complete business context after shift validation, BEFORE any card SDK work.
            // 🔒 D6: después de todo lo que suspende y antes de formar el contexto. `aplicarSolicitudCerrada` limpia el enlace ANTES
            // de pintar el error: un enlace ajeno no puede llevarse el negativo de este cobro.
            if (!laIdentidadRemotaSigueIntacta()) {
                Timber.e("🚨 [Socket-Payment] Cobro remoto sin su identidad original (era %s): no se reserva ni se pide tarjeta", solicitudVinculada)
                aplicarSolicitudCerrada()
                return@launch
            }
            // 🧾 Task 16 (DP3): la venta del motor no abre fila en payment_attempts. Su pertenencia a la Caja y su contexto viajan en la
            // solicitud y los anota la libreta (con `alAnotar`, que vuelve a mirar la caja). Sin caja abierta, no se pide tarjeta.
            val cajaDelMotor = if (folioDelMotor == null) null else cajaDelFolioDelMotor().getOrElse { error ->
                if (error is CancellationException) throw error
                Timber.w("🧾 [Motor] sin caja para la venta | folio=…%s | %s", folioDelMotor.takeLast(4), error.javaClass.simpleName)
                negativeOutcomeEvidence = "PRE_AUTHORIZATION"
                _isPaymentInProgress.value = false
                _state.value = PaymentState.Error(
                    (error as? IllegalStateException)?.message ?: TextosDelMotor.NO_SE_PUDO_PREPARAR,
                    context = createPaymentContext(), canRetry = false,
                )
                return@launch
            }
            val persisted = cajaDelMotor != null || runCatching {
                val attemptId = sessionSnapshot.paymentAttemptId ?: return@runCatching false
                val merchant = _currentMerchant.value
                val context: PaymentContext = if (getOrderIdForFlow() != null)
                    buildOrderPaymentContext(resolveAttributionStaffId(), merchant?.merchantAccountId, merchant?.serialNumber.orEmpty())
                else buildFastPaymentContext(resolveAttributionStaffId(), merchant?.merchantAccountId, merchant?.serialNumber.orEmpty())
                val json = com.google.gson.Gson().toJsonTree(context).asJsonObject.apply {
                    addProperty("processorAffiliation", merchant?.posId)
                }
                paymentAttemptLedger.openAttemptForShift(shiftRepository, 
                    attemptId, currentVenueId,
                    com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.PROCESSOR_BLUMON,
                    context.amount.movePointRight(2).longValueExact(), context.tip.movePointRight(2).longValueExact(),
                    if (context is PaymentContext.OrderPayment) "ORDER" else "FAST", json.toString(),
                )
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                false
            }
            if (!persisted) {
                _isPaymentInProgress.value = false
                // 🛑 La cerca de la solicitud remota se traduce a lo que pasó («el POS canceló este cobro»),
                // nunca a «no se pudo guardar el intento», que manda a llamar a soporte por algo resuelto.
                if (!traducirCercaDeSolicitud()) {
                    // 🔴 Y de las DOS causas que quedan se dice CUÁL, nombrando importe y antigüedad de la
                    // fila que estorba: «no se pudo guardar el intento O esta venta tiene un cobro pendiente»
                    // dejaba al cajero sin saber qué resolver (founder, 21-sep, viéndolo en la TPV).
                    val blockedAttempt = paymentAttemptLedger.retencionDelAparato()
                        ?: getOrderIdForFlow()?.let { paymentAttemptLedger.retencionDeLaVenta(it) }
                    // 🧾 SDK propio (r1 #1): una venta del motor que retiene nunca abre la recuperación: se está terminando (E2/E6).
                    val salida = salidaDeLaBarrera(blockedAttempt, { paymentAttemptLedger.puedeConciliarBlumon(it, currentVenueId) }) {
                        paymentAttemptLedger.motivoDeLaBarrera(
                            getOrderIdForFlow(), sessionSnapshot.paymentAttemptId,
                        )
                    }
                    _state.value = PaymentState.Error(
                        salida.mensaje,
                        context = createPaymentContext(), canRetry = salida.canRetry,
                        unresolvedAttemptId = salida.unresolvedAttemptId,
                    )
                }
                return@launch
            }
            if (cobroCanceladoPorElPos) {
                Timber.w("🛑 [Socket-Payment] El POS canceló este cobro mientras se preparaba — no se pide tarjeta")
                _isPaymentInProgress.value = false
                return@launch
            }
            // Continue with payment flow
            _state.value = PaymentState.ConfiguringKernel
            continuePaymentFlow(motor, cajaDelMotor)
        }
        toque?.let { vigilarElToque(it, preparacion) }
    }

    /**
     * Continue payment flow after shift validation
     *
     * Separated from startPayment() to allow coroutine launch for shift check
     */
    private fun continuePaymentFlow(motor: MotorDeCobro? = null, cajaDelMotor: CajaDelFolio? = null): Job {
        val preparationAttemptId = sessionSnapshot.paymentAttemptId
        return viewModelScope.launch(Dispatchers.IO) {
            var authorizationRequested = false
            try {
                // ═══════════════════════════════════════════════════════════════════════════
                // PASO -1: Sync order to backend (LOCAL-FIRST CRITICAL STEP)
                // ═══════════════════════════════════════════════════════════════════════════

                // ⭐ CRITICAL: If this is an order payment (not fast payment), we MUST sync
                // the order to the backend BEFORE processing payment. This ensures:
                // 1. Backend has the complete order with all items
                // 2. Inventory deduction happens correctly
                // 3. Payment can be properly linked to the order
                // 4. Multi-terminal consistency (other terminals see synced order)
                //
                // 📱 SERIALIZED SALE EXCEPTION: Skip sync when order was created by backend
                // quick-sell API (order already exists on backend, not in local DB)

                val orderIdForFlow = getOrderIdForFlow()
                val skipLocalValidation = shouldSkipLocalValidation()

                if (orderIdForFlow != null && !skipLocalValidation) {
                    Timber.d("💾 [Local-First] Order payment detected - syncing to backend before payment")
                    Timber.d("   📦 Order ID: $orderIdForFlow")

                    _state.value = PaymentState.Processing("Sincronizando cuenta...")

                    try {
                        // Force immediate sync (bypass 5s debounce - payment can't wait)
                        orderSyncCoordinator.syncOrderImmediately(orderIdForFlow)

                        Timber.i("✅ [Local-First] Order synced successfully before payment")
                    } catch (e: Exception) {
                        Timber.e(e, "❌ [Local-First] Failed to sync order before payment")
                        showPreparationError(preparationAttemptId, PaymentState.Error(
                            message = "Error sincronizando la cuenta antes del pago.\n\n" +
                                     "La cuenta se guardó localmente pero no se pudo enviar al servidor.\n" +
                                     "Verifica tu conexión e intenta nuevamente.",
                            context = createPaymentContext()
                        ))
                        return@launch
                    }
                } else if (orderIdForFlow != null && skipLocalValidation) {
                    // 📱 SERIALIZED SALE: Order was created by backend quick-sell API
                    // No local sync needed - order already exists on backend
                    Timber.i("📱 [Serialized Sale] Skipping order sync - order created by backend API")
                    Timber.d("   📦 Order ID: $orderIdForFlow | skipLocalOrderValidation=true")
                } else {
                    Timber.d("⚡ [Local-First] Fast payment mode - no order sync needed")
                }

                // ═══════════════════════════════════════════════════════════════════════════
                // PASO 0: Ensure correct merchant SDK is active (multi-merchant support)
                // ═══════════════════════════════════════════════════════════════════════════

                // 🛡️ CRITICAL: Prevent race condition if user rapidly clicks back/forward
                // during merchant switch. Without this check, user can trigger multiple
                // concurrent switches (queued by Mutex) leading to confusing UI states.
                if (_merchantSwitchingLoading.value) {
                    Timber.w("⚠️ [Merchant Switch] Switch already in progress, blocking duplicate request")
                    showPreparationError(preparationAttemptId, PaymentState.Error(
                        message = "Ya hay un cambio de cuenta en progreso.\n\n" +
                                  "Por favor espera a que termine la operación actual.",
                        context = createPaymentContext()
                    ))
                    return@launch
                }

                val selectedMerchant = _currentMerchant.value
                if (selectedMerchant == null) {
                    Timber.e("❌ [Merchant Switch] No merchant selected before payment")
                    showPreparationError(preparationAttemptId, PaymentState.Error(
                        message = "Debe seleccionar una cuenta de pago antes de continuar",
                        context = createPaymentContext()
                    ))
                    return@launch
                }

                // 🔴 El SDK cobra con la cuenta de SU tabla Init, no con la serie. 24-sep, PAX de pruebas: se
                // eligió 5729, la tabla traía 376 (misma serie) y Blumon contestó NO AUTORIZADO. Se repara
                // aquí, ANTES de pedir la tarjeta; si no se puede, no se pide y la reserva se cierra.
                // 🧾 SDK propio (Task 7, punto 6): el motor no usa la tabla Init del SDK (leerla puede reinicializarlo).
                val alineacion = if (motor != null) Result.success(Unit) else multiMerchantSDKManager.ensureEffectivelyActive(selectedMerchant) {
                    Timber.w("🔄 [Merchant Switch] El SDK no cobra con ${selectedMerchant.displayName} — se reinicializa")
                    if (sessionSnapshot.paymentAttemptId == preparationAttemptId) {
                        _state.value = PaymentState.Processing("Configurando cuenta ${selectedMerchant.displayName}...")
                    }
                }
                if (alineacion.isFailure) {
                    val error = alineacion.exceptionOrNull()
                    Timber.e(error, "❌ [Merchant Switch] El SDK no quedó con: ${selectedMerchant.displayName}")
                    showPreparationError(preparationAttemptId, PaymentState.Error(
                        message = "No se pidió la tarjeta ni se hizo ningún cargo.\n\n" +
                            (error?.message ?: "No se pudo preparar la cuenta de cobro."),
                        context = createPaymentContext()
                    ))
                    return@launch
                }
                // 📡 hz:29b088b2:D1: lo último antes del lector, para que la respuesta no envejezca mientras se prepara el cobro.
                val solicitudDelPos = _socketRequestId?.takeIf {
                    CobroRemotoDelPos.esCobroDelPos(_paymentSource) && sessionSnapshot.mode != PaymentMode.REFUND
                }
                val conexionAntes = socketManager.idDeConexion()
                suspend fun yaNoSeCobra(): Boolean {
                    if (attemptApi == null || solicitudDelPos == null) return false
                    val motivo = CobroRemotoDelPos.motivoParaNoAbrirElLector(attemptApi, currentVenueId, solicitudDelPos)
                    // Mientras contestaba, el POS pudo cancelar o la cajera salir: su pantalla ya está puesta y la respuesta no la pisa.
                    if (sessionSnapshot.paymentAttemptId == preparationAttemptId && !_isPaymentInProgress.value) return true
                    if (motivo == null) return false
                    Timber.w("📡 [Socket-Payment] No se pide tarjeta para $solicitudDelPos: $motivo")
                    showPreparationError(preparationAttemptId, PaymentState.Error(motivo, context = createPaymentContext(), canRetry = false))
                    return true
                }
                if (yaNoSeCobra()) return@launch
                // Sincronizar la orden o reparar la cuenta puede terminar cuando la venta ya se canceló
                // o cambió: esa venta ya no pide tarjeta, y su reserva no se queda apartando la terminal.
                if (sessionSnapshot.paymentAttemptId != preparationAttemptId) {
                    Timber.w("⬅️  [Payment Flow] La venta cambió mientras se preparaba — no se abre el lector")
                    preparationAttemptId?.let { id ->
                        withContext(NonCancellable) { descartarAntesDelCobro(id, "preparation_abandoned") }
                    }
                    return@launch
                }

                // 🧾 SDK propio (Task 7): la rama del motor sale aquí, antes de StopDetectCard y de PreTrans.
                if (motor != null) {
                    if (solicitudDelPos != null && !ligarElFolio(solicitudDelPos, preparationAttemptId)) return@launch
                    // La misma regla del SDK tras leer la tarjeta (abajo), pero sin pintar: el final del motor pone el texto.
                    cobrarConElMotor(motor, preparationAttemptId, cajaDelMotor) {
                        if (attemptApi == null || solicitudDelPos == null || (conexionAntes != null && socketManager.idDeConexion() == conexionAntes)) null
                        else CobroRemotoDelPos.motivoParaNoAbrirElLector(attemptApi, currentVenueId, solicitudDelPos)
                    }
                    return@launch
                }

                stopCardPollingBeforeEmv("sale")

                // ═══════════════════════════════════════════════════════════════════════════
                // PASO 1: PreTrans (configure EMV kernel)
                // ═══════════════════════════════════════════════════════════════════════════
                _state.value = PaymentState.ConfiguringKernel
                Timber.i("[PHASE 1] PreTrans - Configuring EMV kernel...")
                // 💰 TIP FIX: Pass tip in cents to Blumon SDK (was hardcoded to "0")
                val amountCents = getAmountCentsForFlow()
                val tipInCents = convertToCents(getTipForFlow())
                Timber.d("💰 [PreTrans] Amount: $amountCents cents | Tip: $tipInCents cents (from tip=${getTipForFlow()})")
                val transType = if (sessionSnapshot.mode == PaymentMode.REFUND) TransType.REFUND else TransType.SALE
                val preParams = PreTransParams(amountCents, tipInCents, transType, CountryConstants.MEX)
                // 👁️ SOLO OBSERVA — no cambia ninguna decisión del cobro.
                //
                // Marca de entrada a PHASE 1. Existe porque un CUELGUE sólo se puede detectar
                // por AUSENCIA: si `runInfallible` nunca regresa, ninguna línea posterior corre
                // y hoy eso es invisible (los `Timber.d` de esta fase ni siquiera llegan a
                // Crashlytics — `CrashReportingTree` filtra a partir de WARN).
                //
                // Cómo se lee, junto con la marca de 45s de `DetectingCard`:
                //   iniciado → cobro registrado ............ todo bien
                //   iniciado → stall de DetectingCard ...... colgado esperando tarjeta
                //   iniciado → NADA .......................  colgado dentro de PreTrans
                //
                // Motivo: el apagón de Doña Simona (2026-07-26, 11:51→13:31) no dejó UN SOLO
                // evento. Las fases 2, 3 y 4 sí reportan, así que el silencio total sólo es
                // compatible con un cuelgue antes de ellas, o con que no hubo intentos.
                // Esta línea distingue esos dos casos, que hoy son indistinguibles.
                observability.logInfo(
                    tag = TAG_PAYMENT_TRACE,
                    message = "PHASE 1 PreTrans iniciado",
                    metadata = mapOf(
                        "attemptId" to sessionSnapshot.paymentAttemptId,
                        "flowOrigin" to _flowOrigin.value.name,
                        "amountCents" to amountCents,
                    ),
                )
                paymentPhaseTracker.enterPhase(PaymentSdkPhase.PRE_TRANS)
                preTransUseCase.runInfallible(preParams)
                paymentPhaseTracker.exitPhase(PaymentSdkPhase.PRE_TRANS, PhaseOutcome.OK)
                Timber.d("✅ [PHASE 1] PreTrans completed")

                // PASO 2: StartDetectCard (wait for card tap)
                // 🛑 C.5: si el POS canceló mientras se preparaba el cobro, la terminal NO pide tarjeta.
                if (cobroCanceladoPorElPos) {
                    Timber.w("🛑 [Socket-Payment] Cancelado por el POS antes de pedir tarjeta — no se abre el lector")
                    return@launch
                }
                // ⚠️ FIX: Show TOTAL (subtotal + tip) - this is what customer will be charged
                val displayTotal = calculateTotal(getAmountForFlow(), getTipForFlow())
                _state.value = PaymentState.DetectingCard(displayTotal)
                Timber.i("[PHASE 2] StartDetectCard - Waiting for card tap...")
                // 🔴 Tras un rechazo del kernel contactless, ESTE intento abre el lector sin PICC:
                // volver a acercar la misma tarjeta sólo la denegaría otra vez. Se consume aquí.
                val detectReaderType = if (chipOnlyOnNextDetect) EReaderType.MAG_ICC else EReaderType.MAG_ICC_PICC
                if (chipOnlyOnNextDetect) Timber.i("[PHASE 2] Reintento tras rechazo contactless → lector sólo chip/banda (MAG_ICC)")
                chipOnlyOnNextDetect = false
                val detectParams = StartDetectCardParams(detectReaderType)
                paymentPhaseTracker.enterPhase(PaymentSdkPhase.DETECT_CARD)
                val detectResult = startDetectCardUseCase.run(detectParams)
                paymentPhaseTracker.exitPhase(PaymentSdkPhase.DETECT_CARD, if (detectResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

                // La conexión se cayó con el lector abierto, o ya venía caída: el servidor pudo soltar el cobro sin que la terminal se enterara.
                if (detectResult.isRight && (conexionAntes == null || socketManager.idDeConexion() != conexionAntes) && yaNoSeCobra()) return@launch
                if (sessionSnapshot.paymentAttemptId != preparationAttemptId ||
                    !_isPaymentInProgress.value || _state.value !is PaymentState.DetectingCard) {
                    Timber.d("⬅️  [Payment Flow] Detect card result ignored - payment cancelled/back")
                    return@launch
                }

                if (detectResult.isLeft) {
                    val error = detectResult.leftValue()
                    Timber.e("❌ [PHASE 2] Detect card failed: $error")
                    val userMessage = when {
                        error.toString().contains("Timeout", ignoreCase = true) ->
                            "Tiempo de espera agotado.\n\nPor favor, acerca o inserta la tarjeta nuevamente."
                        error.toString().contains("Cancel", ignoreCase = true) ->
                            "Operación cancelada."
                        error.toString().contains("Detect", ignoreCase = true) ->
                            "No se detectó la tarjeta.\n\nPor favor, inténtalo nuevamente."
                        else ->
                            "Error detectando tarjeta.\n\nPor favor, intenta de nuevo."
                    }
                    showPreparationError(preparationAttemptId, PaymentState.Error(
                        message = userMessage,
                        context = createPaymentContext()  // 🔄 Preserve context for smart retry
                    ))
                    return@launch
                }

                val detectResponse = detectResult.rightValue()
                val pollingResult = detectResponse.pollingResult
                val detectedReaderType = pollingResult.readerType
                val cardType = mapReaderTypeToCardType(detectedReaderType)

                if (sessionSnapshot.paymentAttemptId != preparationAttemptId ||
                    !_isPaymentInProgress.value || _state.value !is PaymentState.DetectingCard) {
                    Timber.d("⬅️  [Payment Flow] Card detected after cancel - ignoring result")
                    return@launch
                }

                Timber.i("✅ [PHASE 2] Card detected - Type: $cardType (ReaderType: $detectedReaderType)")

                // ═══════════════════════════════════════════════════════════════════════════
                // PASO 2.5: Route to correct payment processor based on card type
                // ═══════════════════════════════════════════════════════════════════════════
                when (cardType) {
                    CardType.PICC -> {
                        Timber.i("🔄 [ROUTING] Contactless card detected → Calling processContactlessPayment()")
                        processContactlessPayment(getAmountCentsForFlow())  // ✅ Pass cents format
                        return@launch  // Exit startPayment() - contactless flow handles everything
                    }
                    CardType.ICC, CardType.MAG -> {
                        Timber.i("🔄 [ROUTING] Chip/Mag card detected → Continuing with chip payment flow")
                        // Continue with chip payment below (PASO 3)
                    }
                    CardType.UNKNOWN -> {
                        Timber.e("❌ [ROUTING] Unknown card type detected: $detectedReaderType")
                        showPreparationError(preparationAttemptId, PaymentState.Error(
                            message = "Tipo de tarjeta no soportado",
                            context = createPaymentContext()  // 🔄 Preserve context for smart retry
                        ))
                        return@launch
                    }
                }

                // PASO 3: StartEmvTrans (process chip locally)
                _state.value = PaymentState.Processing("Procesando chip...")
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                    stage = "START_EMV_TRANS",
                    flowOrigin = _flowOrigin.value.name,
                    message = "Procesando chip...",
                )
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                    "StartEmvTrans sale started"
                )
                Timber.i("[PHASE 3] StartEmvTrans - Processing EMV chip...")
                val emvParams = StartEmvTransParams()
                paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
                val emvResult = startEmvTransUseCase.run(emvParams)
                paymentPhaseTracker.exitPhase(PaymentSdkPhase.START_EMV_TRANS, if (emvResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

                if (emvResult.isLeft) {
                    val error = emvResult.leftValue()
                    com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                        stage = "START_EMV_TRANS_FAILED",
                        flowOrigin = _flowOrigin.value.name,
                        message = error.toString(),
                    )
                    Timber.e("❌ [PHASE 3] EMV failed: $error")
                    // Convert SDK error class to user-friendly message
                    val friendlyMessage = when (error) {
                        is StartEmvTransFailure.WithdrawnCardFailure -> "Tarjeta retirada antes de tiempo. Por favor, mantén la tarjeta insertada hasta que se complete la operación."
                        is StartEmvTransFailure.TimeoutFailure -> "Tiempo de espera agotado. Por favor, intenta de nuevo."
                        is StartEmvTransFailure.CancelOperationFailure -> "Operación cancelada."
                        is StartEmvTransFailure.DetectChipFailure -> "Error al leer el chip. Por favor, limpia el chip e intenta de nuevo."
                        is StartEmvTransFailure.CardDeclineByEmvFailure -> "Tarjeta rechazada por el chip. Por favor, usa otra tarjeta."
                        is StartEmvTransFailure.EmvIncompleteFailure -> "Lectura de tarjeta incompleta. Por favor, intenta de nuevo."
                        is StartEmvTransFailure.EMVFailure -> "Error al procesar la tarjeta. Por favor, intenta de nuevo."
                        else -> "Error procesando tarjeta. Por favor, intenta de nuevo."
                    }
                    showPreparationError(preparationAttemptId, PaymentState.Error(
                        message = friendlyMessage,
                        context = createPaymentContext()  // 🔄 Preserve context for smart retry
                    ))
                    return@launch
                }

                val emvResponse = emvResult.rightValue()
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                    stage = "START_EMV_TRANS_OK",
                    flowOrigin = _flowOrigin.value.name,
                    message = "EMV processed successfully",
                )
                Timber.d("✅ [PHASE 3] EMV processed successfully")

                // ═══════════════════════════════════════════════════════════════════════════
                // PASO 3.5: Extract COMPLETE EMV Tag List (23 tags required by Blumon)
                // ═══════════════════════════════════════════════════════════════════════════
                _state.value = PaymentState.Processing("Leyendo datos de la tarjeta...")
                Timber.i("═══════════════════════════════════════════════════════════")
                Timber.i("[PHASE 3.5] GetEmvTagList - Extracting COMPLETE EMV data from chip...")
                Timber.i("═══════════════════════════════════════════════════════════")

                // Extract 21 EMV tags specified by Edgardo (2025-11-05)
                // CRITICAL: Order and list per Edgardo's specification from WhatsApp conversation
                // "Lista de tags para enviar en chip: CHIP(listOf(0x9F27, 0x9F26, ...))"
                val emvTagParams = GetEmvTagListParam(
                    emvTagList = listOf(
                        0x9F27,  // Cryptogram Information Data (CID)
                        0x9F26,  // Application Cryptogram (ARQC) ← CRÍTICO
                        0x9F37,  // Unpredictable Number ← CRÍTICO
                        0x9F36,  // Application Transaction Counter (ATC)
                        0x9C,    // Transaction Type
                        0x82,    // Application Interchange Profile (AIP)
                        0x9F33,  // Terminal Capabilities
                        0x9F34,  // Cardholder Verification Method (CVM) Results
                        0x9A,    // Transaction Date (YYMMDD)
                        0x5F2A,  // Transaction Currency Code
                        0x9F02,  // Amount, Authorized (Numeric)
                        0x9F03,  // Amount, Other (Numeric) - Cashback
                        0x9F35,  // Terminal Type
                        0x5F34,  // Application PAN Sequence Number
                        0x9F10,  // Issuer Application Data (IAD) ← CRÍTICO
                        0x84,    // Dedicated File (DF) Name / AID
                        0x9F09,  // Application Version Number ← ADDED per Edgardo
                        0x9F1A,  // Terminal Country Code
                        0x95,    // Terminal Verification Results (TVR)
                        0x9F1E,  // Interface Device (IFD) Serial Number ← ADDED per Edgardo
                        0x50,    // Application Label ← ADDED per Edgardo
                        0x5F28   // 🌍 Issuer Country Code (ISO 3166 numeric, e.g., "484" = Mexico)
                    ),
                    format = Format.DECIMAL,  // ⭐ CRITICAL: DECIMAL for CHIP (per Edgardo)
                    cardTech = CardTech.CHIP  // ICC transaction (chip card)
                )

                Timber.d("   Requesting ${emvTagParams.emvTagList.size} EMV tags from kernel...")

                paymentPhaseTracker.enterPhase(PaymentSdkPhase.GET_EMV_TAG_LIST)
                val tagListResult = getEmvTagListUseCase.runInfallible(emvTagParams)
                paymentPhaseTracker.exitPhase(PaymentSdkPhase.GET_EMV_TAG_LIST, PhaseOutcome.OK)
                val emvTagListStr = tagListResult.emvTagList  // Complete TLV string

                Timber.i("✅ [PHASE 3.5] Complete EMV tag extraction SUCCESS!")
                Timber.i("   Total TLV length: ${emvTagListStr.length} characters")
                Timber.i("   First 150 chars: ${emvTagListStr.take(150)}...")
                Timber.i("   Last 100 chars: ...${emvTagListStr.takeLast(100)}")
                Timber.i("═══════════════════════════════════════════════════════════")

                // ⚠️ CRITICAL: Extract Track2 using GetTagValueUseCase (not regex)
                // Regex was matching "57" inside other tags (e.g., 9F35012257...)
                // GetTagValueUseCase properly parses TLV structure
                Timber.d("   Extracting Track2 (tag 0x57) using GetTagValueUseCase...")
                val track2Params = GetTagValueParams(
                    tag = 0x57,  // Track 2 Equivalent Data
                    cardTech = CardTech.CHIP
                )
                val track2Result = getTagValueUseCase.run(track2Params)
                val track2Value = if (track2Result.isRight) {
                    track2Result.rightValue().tagValue ?: ""
                } else {
                    ""
                }
                updateSessionSnapshot(
                    reason = "track2-extracted-chip",
                    track2Override = track2Value
                )

                if (track2Value.isNotEmpty()) {
                    Timber.i("   ✅ Track2 extracted (length: ${track2Value.length})") // D64: nunca el número de tarjeta
                } else {
                    Timber.w("   ⚠️ Track2 not found in EMV tags - this may cause issues")
                }

                // 🌍 Extract Issuer Country Code (EMV tag 0x5F28) for international card detection
                try {
                    val countryParams = GetTagValueParams(
                        tag = 0x5F28,  // Issuer Country Code (ISO 3166 numeric)
                        cardTech = CardTech.CHIP
                    )
                    val countryResult = getTagValueUseCase.run(countryParams)
                    val issuerCountry = if (countryResult.isRight) {
                        countryResult.rightValue().tagValue ?: ""
                    } else {
                        ""
                    }
                    updateSessionSnapshot(
                        reason = "emv-issuer-country-chip",
                        emvIssuerCountryOverride = issuerCountry
                    )
                    if (issuerCountry.isNotEmpty()) {
                        Timber.i("🌍 [EMV 5F28] Issuer Country Code (CHIP): $issuerCountry")
                    } else {
                        Timber.d("🌍 [EMV 5F28] Not available for this card (CHIP)")
                    }
                } catch (e: Exception) {
                    Timber.w("🌍 [EMV 5F28] Could not extract (CHIP): ${e.message}")
                    updateSessionSnapshot(
                        reason = "emv-issuer-country-chip-error",
                        emvIssuerCountryClear = true
                    )
                }

                // ⚠️ NOTE: emvTagListStr already contains ALL 22 tags in correct TLV format
                // No need to manually construct - GetEmvTagListUseCase returned complete TLV string

                // ✅ REMOVED: Init logic (PASO 3.9 + 3.9.5) - Now handled by InitializationManager in init{}
                // This was causing 65 duplicate database rows because init was called on EVERY payment.
                // Per Edgardo (2025-11-05): "Es recomendable realizar el init solo una vez cada 24 horas"
                // InitializationManager now ensures init runs once every 24 hours via timestamp caching.

                // PASO 4: ⭐ SaleIcc - ONLINE AUTHORIZATION ⭐
                _state.value = PaymentState.Processing("Autorizando con banco...")
                Timber.i("[PHASE 4] SaleIcc - Sending to Momentum for ONLINE authorization...")
                // ⚠️ CRITICAL: SaleIcc (Blumon API) expects DECIMAL format, NOT cents!
                // Per Edgardo Olvera (2025-01-21): "Es float... Si tienes que poner un decimal"
                // PreTrans uses cents (Long.parseLong), but SaleIcc uses decimal format
                val amountForSaleIcc = formatAmountDecimal(calculateTotal(getAmountForFlow(), getTipForFlow()))
                if (sessionSnapshot.paymentAttemptId != preparationAttemptId) return@launch
                authorizationRequested = true
                val authResult = performOnlineAuthorization(
                    amount = amountForSaleIcc,  // ✅ Total (subtotal + tip) in decimal format
                    track2 = sessionSnapshot.track2,  // Extracted from emvTagListStr above
                    cardHolderName = "CARDHOLDER",  // TODO: Extract from tag 5F20 if available
                    emvTagList = emvTagListStr
                )

                if (authResult.response == null) {
                    Timber.e("❌ [PHASE 4] Online authorization FAILED")
                    // 🛑 El POS canceló: la pantalla ya lo dice y no se ofrece reintentar sobre una
                    // solicitud que el servidor dio por cancelada.
                    if (authResult.canceladoPorElPos) return@launch
                    pintarAutorizacionFallida(authResult.userFriendlyError)
                    return@launch
                }

                val saleData = authResult.response.saleData
                val operationNumber = authResult.response.operation?.toIntOrNull() // 💸 Extract for refunds (String → Int)
                Timber.i("✅ [PHASE 4] Online authorization SUCCESS!")
                Timber.i("   Auth Code: ${saleData.authorization}")
                Timber.i("   Reference: ${saleData.reference}")
                Timber.i("   Operation: $operationNumber") // 💸 Log for debugging
                Timber.i("   EMV Code: ${saleData.emvResponseCode}")
                Timber.i("   ARPC: ${saleData.arpc?.take(16)}...")

                // ⭐ PASO 4.5: AIP Checking - Determine if CompleteEmvTrans is required
                // Check AIP (Application Interchange Profile) bit 3 to know if card needs ARPC
                // Extract AIP (tag 82) using GetTagValueUseCase
                Timber.d("[PHASE 4.5] Extracting AIP (tag 0x82) to check ARPC requirement...")
                val aipParams = GetTagValueParams(
                    tag = 0x82,  // Application Interchange Profile
                    cardTech = CardTech.CHIP
                )
                val aipResult = getTagValueUseCase.run(aipParams)
                val aipHex = if (aipResult.isRight) {
                    aipResult.rightValue().tagValue ?: ""
                } else {
                    ""
                }

                val arpcRequired = if (aipHex.length >= 2) {
                    val firstByte = aipHex.substring(0, 2).toInt(16)
                    (firstByte and 0x04) != 0  // Bit 3 (0x04) indicates ARPC support
                } else {
                    false
                }

                Timber.i("[PHASE 4.5] AIP Checking - ARPC required: $arpcRequired (AIP: $aipHex)")

                if (arpcRequired) {
                    // PASO 5: CompleteEmvTrans with REAL ARPC from Momentum
                    Timber.i("[PHASE 5] CompleteEmvTrans - Card requires ARPC, updating chip...")
                    // ⭐ CRITICAL FIX (2026-05-06): Bytecode of Blumon SDK TransProcessRepositoryImpl.completeEmvTrans
                    // shows literal Intrinsics.areEqual checks: "3030" → APPROVE, "3035" → DENIAL, anything else → DENIAL.
                    // Blumon sandbox returns approved sales (status:true, APROBADA) without emvResponseCode field
                    // (saleData.emvResponseCode = null). Production returns "3030" explicitly.
                    // Defaulting null to "00" caused the SDK to treat approved sandbox sales as DENIAL,
                    // triggering FailureSecondGenerate (-11) — kernel AMEX K4 strict, kernel MC K2 permissive.
                    // We default to "3030" because (a) PHASE 4 already validated authResult.response was non-null
                    // and APROBADA (we'd return earlier on failure), and (b) production passes "3030" through this
                    // same path (the ?: branch only fires when null, which is the sandbox case).
                    val emvCodeForKernel = saleData.emvResponseCode ?: "3030"
                    val completeParams = CompleteEmvTransParams(
                        emvResponseCode = emvCodeForKernel,
                        authorization = saleData.authorization ?: "",
                        arpc = saleData.arpc ?: "",
                        script7172 = saleData.script ?: "",
                        arpcResponseCode = emvCodeForKernel  // Mirror — sandbox SDK builds authData from this
                    )
                    Timber.d("[PHASE 5] emvResponseCode=$emvCodeForKernel (raw=${saleData.emvResponseCode}) arpc=${saleData.arpc?.take(16)}")

                    paymentPhaseTracker.enterPhase(PaymentSdkPhase.COMPLETE_EMV_TRANS)
                    val completeResult = completeEmvTransUseCase.run(completeParams)
                    paymentPhaseTracker.exitPhase(PaymentSdkPhase.COMPLETE_EMV_TRANS, if (completeResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

                    // 🔴 D5 · Cobro simple (t2-decisiones #13, 26-nov): el −11 tras el aprobado deja el cargo (medido en el portal de Blumon
                    // TPV) ⇒ es un cobro: sigue por el MISMO camino que un cierre con éxito (fin del SDK, «Cobrado», registro con la llave
                    // del intento y `success` con `paymentId` al POS). Sólo VENTAS. Cualquier otro fallo del cierre sigue en la duda de abajo.
                    val elCargoSeQueda = completeResult.isLeft && sessionSnapshot.mode != PaymentMode.REFUND &&
                        com.jaac.avoqado_tpv.features.payment.domain.CierreDelChip.elCargoSeQueda(completeResult.leftValue(), emvCodeForKernel)
                    if (elCargoSeQueda) {
                        Timber.w("⚠️ [PHASE 5] CompleteEmvTrans −11 tras APROBADA: el cargo se queda ⇒ se registra como cobro (D5)")
                        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                            "CompleteEmvTrans −11 tras APROBADA — se registra como cobro (D5, Cobro simple)"
                        )
                    } else if (completeResult.isLeft) {
                        val error = completeResult.leftValue()
                        Timber.e("❌ [PHASE 5] Complete failed: $error")
                        // 🔴 D5 (encargo 533d77, opción C): el banco APROBÓ y la tarjeta rechazó el cierre. No se sabe si Blumon TPV
                        // revierte el cargo: ni «Reintentar» (cobro doble si no revierte) ni «cobrado» que la recuperación registre
                        // sola (venta sin cobro si revierte). Va a la duda que ya existe. Primero la libreta y DESPUÉS el fin del SDK:
                        // si el proceso muere entre los dos, la fila ya está en duda y no aprobada.
                        // Sólo VENTAS: una devolución (`kind = REFUND`) sigue como estaba.
                        val esVenta = sessionSnapshot.mode != PaymentMode.REFUND
                        val desenlace = if (!esVenta) null
                            else preparationAttemptId?.let { paymentAttemptLedger.markChipRechazoTrasAprobacion(it) }
                                ?: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger.ChipRechazo.SIN_ESCRIBIR
                        // 🔒 B1: `CompleteEmvTrans` REGRESÓ con error: aquí termina TODA la interacción de este intento con el SDK.
                        // Codex r3: si la duda NO se pudo escribir, el fin del SDK tampoco se marca todavía: la fila sigue contando como
                        // cobro corriendo y la recuperación no la reclama (dentro de su UPDATE). La libreta lo marca al escribir la duda.
                        if (desenlace != com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger.ChipRechazo.SIN_ESCRIBIR) {
                            marcarFinDelSdk(preparationAttemptId)
                        }
                        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                            "CompleteEmvTrans falló tras APROBADA (${error.javaClass.simpleName}) — $desenlace"
                        )
                        if (sessionSnapshot.paymentAttemptId != preparationAttemptId) return@launch
                        // En duda también si no se pudo escribir (Codex r1 #2): la recuperación no la registra en este proceso. Sólo
                        // con evidencia de cobro del SERVIDOR la pantalla conserva «Cobrado. Sincronización pendiente».
                        if (esVenta && desenlace != com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger.ChipRechazo.HAY_EVIDENCIA) {
                            authorizationApproved = false
                        }
                        showUnresolvedAuthorization()
                        return@launch
                    }
                    // 🔒 B1: `CompleteEmvTrans` REGRESÓ con éxito: aquí termina TODA la interacción de este intento con el SDK.
                    // El registro que falte es dinero y lo decide el servidor.
                    marcarFinDelSdk(preparationAttemptId)

                    Timber.i("✅ [PHASE 5] EMV completion SUCCESS!")
                } else {
                    // Card does NOT require ARPC - Skip CompleteEmvTrans
                    Timber.i("✅ [PHASE 5] Skipping CompleteEmvTrans (card does not require ARPC)")
                    // 🔒 B1: sin cierre EMV, la respuesta del host fue la última llamada al SDK de este intento.
                    marcarFinDelSdk(preparationAttemptId)
                }

                Timber.i("🎉 PAYMENT APPROVED WITH ONLINE AUTHORIZATION!")

                // 🔒 La salida de hoy (ronda 1, A): reserva el registro, publica «Cobrado» y registra (en background).
                pintarCobroAprobado(
                    importe = getAmountForFlow(),
                    autorizacion = saleData.authorization,
                    referencia = saleData.reference,
                    saleData = saleData,
                    entryMode = CardEntryMode.CHIP,
                    operacion = operationNumber, // 💸 Pass for refunds without webhook
                )

            } catch (cancelled: CancellationException) {
                // Cancelling a coroutine is not proof that a native SDK operation ended.
                throw cancelled
            } catch (e: Exception) {
                Timber.e(e, "❌ [BlumonPayment] Unexpected error in payment flow")
                if (sessionSnapshot.paymentAttemptId != preparationAttemptId) return@launch
                // 🧾 SDK propio (r3-lector-B #1): con un folio del motor, ni StopDetectCard ni «Error inesperado».
                preparationAttemptId?.takeIf { esFolioDelMotor(it) }?.let { salirDelMotorTrasUnaExcepcion(it); return@launch }
                try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
                val error = PaymentState.Error(
                    message = "Error inesperado: ${e.message}",
                    context = createPaymentContext(),
                    canRetry = true
                )
                if (!authorizationRequested) {
                    showPreparationError(preparationAttemptId, error)
                } else {
                    _isPaymentInProgress.value = false
                    _state.value = error
                }
            } finally {
                // 🔒 D26 (22-nov): el flujo terminó SIN cancelarse: este intento suelta el lector, salvo que su fila diga que una llamada
                // al SDK pudo quedar dentro sin regreso comprobado (una excepción a media llamada; Codex r1 #2): ésa cuenta hasta el tope.
                // Cancelado no se suelta: la llamada nativa pudo seguir.
                // 🧾 SDK propio (Task 7, punto 7): en la rama del motor el lector lo suelta E4, no este flujo.
                if (!esFolioDelMotor(preparationAttemptId)) {
                    if (isActive && preparationAttemptId != null) paymentAttemptLedger.sueltaElLectorAlTerminarElFlujo(preparationAttemptId)
                }
            }
        }.also { flujoDelCobro = it }
    }

    /**
     * 🔒 B1 (21-oct, «ninguna duda de cobro sin salida»): el SDK de Blumon REGRESÓ y este intento ya no vuelve a él — después
     * de `CompleteEmvTrans`, o donde el host contestó sin cierre EMV, o en una salida de rechazo / sin veredicto que no vuelve al
     * SDK. Es lo que deja certificar el cese de un intento de ESTE proceso ([PaymentAttemptLedger.marcarSdkRegreso]).
     * 🔴 NUNCA en un `catch` ni en un `finally`: una excepción no prueba que la llamada nativa terminó.
     */
    private suspend fun marcarFinDelSdk(attemptId: String?) {
        attemptId?.let { paymentAttemptLedger.marcarSdkRegreso(it) }
    }

    /**
     * «Nada salió al banco» antes de poder habilitar otro cobro. Task 16: el folio del motor no tiene fila de la app que descartar;
     * se prueba venciendo su toque (el motor ya no lo toma: contesta `Cortado`). Si el motor ya lo tomó, `false`: decide su fila.
     * Sin su toque no hay con qué probarlo: `false` (revisión de la Task 16).
     */
    private suspend fun descartarAntesDelCobro(attemptId: String, motivo: String): Boolean =
        if (!esFolioDelMotor(attemptId)) paymentAttemptLedger.markDiscardedBeforeCharge(attemptId, motivo)
        else toqueDelMotor?.takeIf { it.folio.valor == attemptId }?.let { it.vencer() || it.vencido } ?: false

    /** A failed read never reached SaleIcc. Persist that fact BEFORE enabling retry/navigation. */
    private suspend fun showPreparationError(attemptId: String?, error: PaymentState.Error) {
        // 🧾 Task 16: un folio del motor que todavía no llegó a `cobrar` no tiene fila en ninguna tabla: no hay nada que descartar.
        val discarded = attemptId != null && withContext(NonCancellable) { descartarAntesDelCobro(attemptId, "preparation_failed") }
        // A delayed write belongs to the original sale, never to a newer screen/session.
        if (sessionSnapshot.paymentAttemptId != attemptId) return
        if (cobroCanceladoPorElPos) return // el cancel del POS ya descartó el intento y puso su pantalla (Codex r3 #2)
        _isPaymentInProgress.value = false
        if (discarded) {
            negativeOutcomeEvidence = "PRE_AUTHORIZATION"
            _state.value = error
        } else {
            // Failed persistence or positive evidence must keep the original reservation intact.
            _state.value = error.copy(
                message = "No se pudo cerrar el intento anterior de forma segura. No vuelvas a pasar la tarjeta todavía.",
                canRetry = false,
            )
        }
    }

    private suspend fun stopCardPollingBeforeEmv(reason: String) {
        runCatching {
            stopDetectCardUseCase.runInfallible(StopDetectCardParams())
        }.onSuccess {
            Timber.d("🧹 [EMV Preflight] StopDetectCard completed before $reason")
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                "EMV preflight StopDetectCard completed before $reason"
            )
        }.onFailure { error ->
            Timber.w(error, "⚠️ [EMV Preflight] StopDetectCard failed before $reason; continuing")
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                "EMV preflight StopDetectCard failed before $reason: ${error.message}"
            )
        }
    }

    /**
     * 💸 Start refund transaction (devolución) with multi-merchant support.
     *
     * **Flow (Square/Toast Pattern):**
     * 1. User selects payment from history (PaymentsScreen)
     * 2. User confirms refund details (RefundConfirmationScreen)
     * 3. Navigate to PaymentScreen with RefundPayment context
     * 4. This function switches to original merchant, then processes with TransType.REFUND
     *
     * **Multi-Merchant Critical:**
     * ⚠️ The refund MUST use the same merchantAccountId as the original payment.
     * This ensures money goes back to the correct merchant's bank account.
     *
     * **Technical Flow:**
     * 1. Switch SDK to original payment's merchant (MultiMerchantSDKManager)
     * 2. Set TransType.REFUND in PreTransParams
     * 3. Process card (same as sale: PreTrans → DetectCard → EMV → SaleIcc)
     * 4. Call RecordRefundUseCase (instead of RecordPaymentUseCase)
     *
     * @param context RefundPayment context with original payment info + refund amount
     */
    fun startRefund(context: PaymentContext.RefundPayment) {
        // 🧾 SDK propio (hito 3): con el lector del motor también devuelve él, y su folio es la llave del registro.
        val conElMotor = if (initializationManager.lectorDelMotor()) {
            if (devolucionDelMotor != null) return // la de este VM sigue viva: no empieza otra
            DevolucionConElMotor(checkNotNull(motorDelProceso), refundQueueRepository, shiftRepository) { motor -> fabricaDelCobro(motor) { true } }
        } else null
        _flowOrigin.value = PaymentFlowOrigin.REFUND
        if (conElMotor == null) {
            paymentPhaseTracker.beginAttempt(
                attemptId = sessionSnapshot.refundAttemptId ?: sessionSnapshot.paymentAttemptId,
                flowOrigin = _flowOrigin.value.name,
            )
            startPhaseObserver()
        }

        // 🏢 CRITICAL FIX (2025-12-15): Use PAYMENT'S venueId, not auth context!
        // The refund API endpoint is /tpv/venues/{venueId}/refunds
        // Backend returns 404 if venueId doesn't match the original payment's venue
        // Context.venueId now comes from PaymentScreen → navigation → payment.venueId
        currentVenueId = context.venueId.ifBlank {
            Timber.w("⚠️ [REFUND] Payment venueId was empty, falling back to auth context (may cause 404!)")
            authRepository.getVenueId() ?: ""
        }
        // Staff is always from auth context (refunds are processed by the CURRENT staff)
        currentStaffId = authRepository.getStaffId() ?: ""
        currentShiftId = context.shiftId  // ShiftId from context (may be null, will be resolved later if needed)

        // Update context: venueId from payment, staffId from auth
        val refundContext = context.copy(
            venueId = currentVenueId,  // 🏢 Payment's venue (NOT auth venue!)
            staffId = currentStaffId   // Current staff processing the refund
        )
        // Set amount from context + refund context snapshot
        updateSessionSnapshot(
            reason = "startRefund",
            amountOverride = context.amount.toPlainString(),
            tipOverride = context.tip.toPlainString(),
            ratingOverride = null,
            refundContextOverride = refundContext,
            refundAttemptIdOverride = conElMotor?.folio?.valor,
            refundAttemptIdClear = conElMotor == null
        )
        if (conElMotor != null) {
            devolverConElMotor(refundContext, conElMotor)
            return
        }
        val refundAttemptId = ensureRefundAttemptId()

        // 💸 Copia FUERA del snapshot (auditoría de Codex F2): si `resetPayment()` limpia la sesión
        // entre la aprobación del SDK y el registro, el reembolso todavía tiene con qué registrarse.
        //
        // 🔴 Y LLEVA LA LLAVE (revisión 5-sep-2026). Antes se copiaba el contexto TAL CUAL, y
        // `PaymentScreen` lo construye SIN `idempotencyKey` (default null en `PaymentContext`). Por
        // eso, cuando este respaldo era el que se usaba —el cajero toca atrás durante «Autorizando
        // reembolso…» y `resetPayment()` vacía la sesión—, el POST del registro salía con la llave en
        // NULL mientras la fila de la cola nacía con una llave recién generada: el servidor guardaba
        // el REFUND sin llave y, si esa respuesta se perdía, el replay del worker mandaba la OTRA
        // llave ⇒ un SEGUNDO `Payment REFUND` sobre el mismo pago. Con la llave puesta aquí, el
        // respaldo es idéntico al camino normal (`buildRefundPaymentContext`, que ya la rellena).
        refundContextEnVuelo = refundContext.copy(idempotencyKey = refundAttemptId)

        Timber.i("═══════════════════════════════════════════════════════════")
        Timber.i("💸 [REFUND] Starting refund transaction")
        Timber.i("═══════════════════════════════════════════════════════════")
        Timber.i("   💰 Refund amount: $${getAmountForFlow()}")
        Timber.i("   📄 Original payment: ${context.originalPaymentId}")
        Timber.i("   🏪 Merchant: ${context.merchantAccountId}")
        Timber.i("   📟 Serial: ${context.blumonSerialNumber}")
        Timber.i("   📝 Reason: ${context.refundReason.displayName}")
        Timber.i("   👤 Staff: $currentStaffId")
        Timber.i("   🏢 Venue: $currentVenueId")

        // ⚡ Performance: Start PIN dialog collectors only when transaction begins
        collectPinDialogFlows()

        viewModelScope.launch {
            try {
                // Hito 3 (D-8): si el motor ya devolvió esa venta, o no sabe si la devolvió, el SDK no la devuelve otra vez.
                motorDelProceso?.devolucionQueEstorba(refundContext)?.let { motivo ->
                    _isPaymentInProgress.value = false
                    refundContextEnVuelo = null
                    _state.value = PaymentState.Error(message = motivo, canRetry = false)
                    return@launch
                }
                // ═══════════════════════════════════════════════════════════════════════════
                // STEP 0: Ensure merchants are loaded (CRITICAL for multi-merchant lookup)
                // ═══════════════════════════════════════════════════════════════════════════
                // 💸 CANDADO (auditoría de Codex F7): si este mismo pago ya tiene una devolución que el
                // SDK aprobó y que aún no está registrada en Avoqado, NO se lanza otra. El servidor
                // todavía la ve reembolsable, así que un segundo intento —con otra llave— devolvería el
                // dinero dos veces y el servidor sólo podría anotar uno.
                val sinRegistrar = runCatching { refundQueueRepository.unresolvedForPayment(context.originalPaymentId) }
                    .getOrDefault(emptyList())
                if (sinRegistrar.isNotEmpty()) {
                    val pendiente = sinRegistrar.first()
                    Timber.w("⛔ [REFUND] Bloqueado: el pago ${context.originalPaymentId} ya tiene ${sinRegistrar.size} devolución(es) sin registrar")
                    _isPaymentInProgress.value = false
                    refundContextEnVuelo = null
                    _state.value = PaymentState.Error(
                        // hz:876d904b:D1: el mismo texto que la Nexgo. Si la devolución anterior se rechazó para siempre, «espera a que
                        // se registre» era una espera infinita: dice el motivo y a quién avisar.
                        message = com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordAngelPayRefundUseCase.mensajeDelCandado(pendiente),
                        canRetry = false
                    )
                    return@launch
                }

                // 📒 [Libreta] Write-ahead del REEMBOLSO: la fila existe en disco ANTES de que corra
                // cualquier código del SDK, igual que en el cobro. Si el proceso muere entre la
                // aprobación de CancelIcc y el POST de registro, queda evidencia con la MISMA llave
                // (`attemptId == idempotencyKey`) que el servidor usa para deduplicar.
                // Un fallo de la libreta NUNCA bloquea el reembolso: el helper es runCatching por
                // dentro y este runCatching cubre además la construcción de los argumentos.
                runCatching {
                    val ledgerContext = buildRefundPaymentContext()
                    val attemptIdForLedger = sessionSnapshot.refundAttemptId
                    if (ledgerContext != null && attemptIdForLedger != null) {
                        paymentAttemptLedger.openAttemptForShift(shiftRepository, 
                            attemptId = attemptIdForLedger,
                            venueId = currentVenueId,
                            processor = com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.PROCESSOR_BLUMON,
                            amountCents = ledgerContext.amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact(),
                            tipCents = ledgerContext.tip.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact(),
                            recordingRoute = com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.ROUTE_REFUND,
                            contextJson = com.google.gson.GsonBuilder().serializeNulls().create().toJson(ledgerContext),
                            kind = com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.KIND_REFUND
                        )
                    }
                }

                _state.value = PaymentState.Processing("Cargando configuración...")
                awaitMerchantsLoaded()
                Timber.i("✅ [REFUND] Merchants loaded: ${_merchants.value.size} accounts")

                // ═══════════════════════════════════════════════════════════════════════════
                // STEP 1: Switch to original payment's merchant (CRITICAL for multi-merchant)
                // ═══════════════════════════════════════════════════════════════════════════
                _state.value = PaymentState.Processing("Configurando cuenta de comerciante...")

                // 🔒 FAIL-CLOSED: nunca reembolsar con merchants de fallback.
                // MerchantAccount.SANDBOX_ACCOUNT_* son suplentes hardcodeados que se usan cuando
                // la config del backend nunca cargó. Traen seriales REALES con un posId que puede
                // pertenecer a otro venue → reembolsar con ellos saca dinero de la afiliación
                // equivocada. La ruta de VENTA ya se niega a cobrar en fallback
                // (proceedToMerchantSelection, que además reintenta el fetch); el dinero que SALE
                // recibe el mismo trato, sin reintento: un reembolso puede esperar a que haya
                // configuración real.
                if (merchantRepository.isUsingFallback()) {
                    Timber.e("❌ [REFUND] Merchants en fallback (la config del backend nunca cargó) — no se reembolsa")
                    _state.value = PaymentState.Error(
                        message = "No se pudieron cargar las cuentas de pago reales.\n\n" +
                                "No es seguro reembolsar con la configuración de respaldo. " +
                                "Cierra y vuelve a abrir la app, o contacta al administrador.",
                        canRetry = false
                    )
                    return@launch
                }

                // Resolver el merchant DUEÑO del pago original.
                // Precedencia ESTRICTA (antes no existía — era un `find { serial == x || id == y }`
                // que devolvía el PRIMERO en cumplir cualquiera de las dos, dependiendo del orden
                // de la lista):
                //   1º merchantAccountId (CUID del backend = identidad real de la cuenta)
                //   2º serial, SOLO como fallback explícito y logueado
                // Además NUNCA se compara contra valores en blanco: los merchants AngelPay mapean
                // a serialNumber = "" (TerminalConfigMapper), así que un blumonSerialNumber vacío
                // en el contexto hacía match ("" == "") con un merchant que no es el dueño.
                // Ante 0 o >1 candidatos: ABORTAR, no adivinar.
                val contextMerchantAccountId = context.merchantAccountId?.takeIf { it.isNotBlank() }
                val contextSerial = context.blumonSerialNumber.takeIf { it.isNotBlank() }

                val matchesById = contextMerchantAccountId?.let { wanted ->
                    _merchants.value.filter { !it.merchantAccountId.isNullOrBlank() && it.merchantAccountId == wanted }
                }.orEmpty()

                val candidates = when {
                    matchesById.isNotEmpty() -> matchesById
                    contextSerial != null -> {
                        Timber.w(
                            "⚠️ [REFUND] Sin match por merchantAccountId ('${contextMerchantAccountId ?: "vacío"}') — " +
                                "usando serial '$contextSerial' como fallback explícito"
                        )
                        _merchants.value.filter { it.serialNumber.isNotBlank() && it.serialNumber == contextSerial }
                    }
                    else -> emptyList()
                }

                // Ambigüedad = no sabemos de qué cuenta sale el dinero → no adivinar.
                if (candidates.size > 1) {
                    Timber.e("❌ [REFUND] Ambiguo: ${candidates.size} merchants coinciden con el pago original")
                    candidates.forEach { m ->
                        Timber.e("      - ${m.displayName}: serial='${m.serialNumber}', merchantId='${m.merchantAccountId}', posId='${m.posId}'")
                    }
                    _state.value = PaymentState.Error(
                        message = "No se pudo identificar con certeza la cuenta del comerciante original.\n\n" +
                                "Hay varias cuentas que coinciden. No es seguro reembolsar. " +
                                "Contacta al administrador.",
                        canRetry = false
                    )
                    return@launch
                }

                val targetMerchant = candidates.firstOrNull()

                if (targetMerchant == null) {
                    Timber.e("❌ [REFUND] Merchant not found!")
                    Timber.e("   🔍 Looking for merchantId: '${context.merchantAccountId}' or serial: '${context.blumonSerialNumber}'")
                    Timber.e("   📋 Available merchants (${_merchants.value.size}):")
                    _merchants.value.forEach { m ->
                        Timber.e("      - ${m.displayName}: serial='${m.serialNumber}', merchantId='${m.merchantAccountId}'")
                    }
                    _state.value = PaymentState.Error(
                        message = "No se encontró la cuenta del comerciante original.\n\n" +
                                "El reembolso debe procesarse con la misma cuenta del pago original.",
                        canRetry = false
                    )
                    return@launch
                }

                // Switch SDK to target merchant.
                // ⚠️ isMerchantActive() compara SOLO el serial y NO prueba a qué afiliación va a
                // pegar el SDK: éste enruta con el posId de su propia tabla Init, y switchMerchant()
                // hace NO-OP cuando el serial coincide → puede dejar vivo el posId de otro merchant.
                // Para dinero que SALE verificamos el posId EFECTIVO y forzamos el re-init ante
                // cualquier duda (incluido "no se pudo leer"): un re-init de más cuesta 3-5s;
                // un reembolso mal ruteado cuesta dinero del comercio equivocado.
                if (!multiMerchantSDKManager.isMerchantEffectivelyActive(targetMerchant)) {
                    Timber.i("🔄 [REFUND] Switching to merchant: ${targetMerchant.displayName} (re-init forzado)")
                    val switchResult = multiMerchantSDKManager.switchMerchant(targetMerchant, force = true)

                    if (switchResult.isFailure) {
                        val error = switchResult.exceptionOrNull()
                        Timber.e(error, "❌ [REFUND] Failed to switch merchant")
                        _state.value = PaymentState.Error(
                            message = "Error configurando cuenta:\n${error?.message ?: "Error desconocido"}",
                            canRetry = true
                        )
                        return@launch
                    }
                    Timber.i("✅ [REFUND] Switched to merchant: ${targetMerchant.displayName}")
                }

                // Update current merchant state
                _currentMerchant.value = targetMerchant

                // 💸 CRITICAL FIX: Update refund context with merchant's serial number if it was missing
                // This fixes the "blumonSerialNumber is required" error when original payment
                // doesn't have blumonSerialNumber stored (older payments before this field was added)
                // NOTE: Use sessionSnapshot.refundContext to preserve the venueId/staffId we already fixed
                //
                // 🔴 Y EL `merchantAccountId` TAMBIÉN (revisión 5-sep-2026). Sólo se rellenaba el
                // serial; un `merchantAccountId` vacío sobrevivía hasta la fila de la cola (`?: ""`),
                // y desde ahí `RefundRecorder` lo rechaza con `IllegalArgumentException` en CADA
                // replay — que `classifySyncFailure` clasifica `Retryable`, así que la fila volvía a
                // PENDING para siempre, bloqueaba el cierre del turno y no se podía ni reconocer
                // (sólo se reconocen los rechazos permanentes). Aquí ya sabemos de qué cuenta salió
                // el dinero: se rellena. Se usa `merchantAccountId` (el CUID del backend), NUNCA `id`
                // (el id LOCAL): el CUID es lo que el servidor espera, y mandar el otro sería un dato
                // inventado que el servidor rechazaría.
                val refundContext = sessionSnapshot.refundContext
                if (refundContext != null) {
                    val serialBackfill = targetMerchant.serialNumber
                        .takeIf { it.isNotBlank() && refundContext.blumonSerialNumber.isNullOrBlank() }
                    val merchantBackfill = targetMerchant.merchantAccountId
                        ?.takeIf { it.isNotBlank() && refundContext.merchantAccountId.isNullOrBlank() }
                    if (serialBackfill != null || merchantBackfill != null) {
                        Timber.i(
                            "🔧 [REFUND] Rellenando del merchant dueño | serial=${serialBackfill != null} | merchantAccountId=${merchantBackfill != null}"
                        )
                        val updatedRefundContext = refundContext.copy(
                            blumonSerialNumber = serialBackfill ?: refundContext.blumonSerialNumber,
                            merchantAccountId = merchantBackfill ?: refundContext.merchantAccountId,
                        )
                        updateSessionSnapshot(
                            reason = "refund-merchant-backfill",
                            refundContextOverride = updatedRefundContext
                        )
                        // 🔴 El respaldo en vuelo se rellena TAMBIÉN: es justo el que se usa cuando
                        // `resetPayment()` ya vació la sesión, o sea el caso en el que el hueco duele.
                        // Conserva la llave que `startRefund` le puso arriba.
                        val enVuelo = refundContextEnVuelo
                        if (enVuelo != null) {
                            refundContextEnVuelo = enVuelo.copy(
                                blumonSerialNumber = serialBackfill ?: enVuelo.blumonSerialNumber,
                                merchantAccountId = merchantBackfill ?: enVuelo.merchantAccountId,
                            )
                        }
                    }
                }

                // ═══════════════════════════════════════════════════════════════════════════
                // STEP 2: Await SDK initialization (same as regular payment)
                // ═══════════════════════════════════════════════════════════════════════════
                if (!initializationManager.isInitialized.value) {
                    _state.value = PaymentState.Processing("Configurando sistema de pago...")
                }

                initializationManager.awaitInitialization(antesDeUsarElLector = true).onFailure { error ->
                    Timber.e(error, "❌ [REFUND] SDK initialization failed")
                    _state.value = PaymentState.Error(
                        message = "Error inicializando sistema de pago.\n\nPor favor, cierra sesión e intenta nuevamente.",
                        canRetry = false
                    )
                    return@launch
                }

                stopCardPollingBeforeEmv("refund")

                // ═══════════════════════════════════════════════════════════════════════════
                // STEP 3: PreTrans with TransType.REFUND
                // ═══════════════════════════════════════════════════════════════════════════
                _state.value = PaymentState.ConfiguringKernel
                Timber.i("[REFUND PHASE 1] PreTrans - Configuring EMV kernel for REFUND...")
                // 💰 TIP FIX: Pass tip in cents to Blumon SDK (was hardcoded to "0")
                val amountCents = getAmountCentsForFlow()
                val tipInCents = convertToCents(getTipForFlow())
                Timber.d("💰 [PreTrans REFUND] Amount: $amountCents cents | Tip: $tipInCents cents")
                val preParams = PreTransParams(amountCents, tipInCents, TransType.REFUND, CountryConstants.MEX)
                paymentPhaseTracker.enterPhase(PaymentSdkPhase.PRE_TRANS)
                preTransUseCase.runInfallible(preParams)
                paymentPhaseTracker.exitPhase(PaymentSdkPhase.PRE_TRANS, PhaseOutcome.OK)
                Timber.d("✅ [REFUND PHASE 1] PreTrans completed with TransType.REFUND")

                // ═══════════════════════════════════════════════════════════════════════════
                // STEP 4: Detect card (same as sale)
                // ═══════════════════════════════════════════════════════════════════════════
                // Note: For refunds, tip is usually 0 but we use same pattern for consistency
                val refundDisplayTotal = calculateTotal(getAmountForFlow(), getTipForFlow())
                _state.value = PaymentState.DetectingCard(refundDisplayTotal)
                Timber.i("[REFUND PHASE 2] Detecting card for refund...")

                val detectParams = StartDetectCardParams(EReaderType.MAG_ICC_PICC)
                paymentPhaseTracker.enterPhase(PaymentSdkPhase.DETECT_CARD)
                val detectResult = startDetectCardUseCase.run(detectParams)
                paymentPhaseTracker.exitPhase(PaymentSdkPhase.DETECT_CARD, if (detectResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

                if (detectResult.isLeft) {
                    val error = detectResult.leftValue()
                    Timber.e("❌ [REFUND PHASE 2] Card detection failed: $error")
                    _state.value = PaymentState.Error(
                        message = "Error detectando tarjeta: $error",
                        canRetry = true
                    )
                    return@launch
                }

                val detectResponse = detectResult.rightValue()
                val cardType = mapReaderTypeToCardType(detectResponse.pollingResult.readerType)
                Timber.i("✅ [REFUND PHASE 2] Card detected - Type: $cardType")

                // Route based on card type (same as sale)
                when (cardType) {
                    CardType.PICC -> {
                        Timber.i("🔄 [REFUND ROUTING] Contactless card → processContactlessRefund()")
                        processContactlessRefund(getAmountCentsForFlow())
                        return@launch
                    }
                    CardType.ICC, CardType.MAG -> {
                        Timber.i("🔄 [REFUND ROUTING] Chip/Mag card → processChipRefund()")
                        processChipRefund()
                    }
                    CardType.UNKNOWN -> {
                        _state.value = PaymentState.Error(
                            message = "Tipo de tarjeta no soportado para reembolso",
                            canRetry = true
                        )
                        return@launch
                    }
                }

            } catch (e: CancellationException) {
                throw e // Don't catch coroutine cancellation
            } catch (e: Exception) {
                Timber.e(e, "❌ [REFUND] Unexpected error")
                // ⭐ Clean up SDK state and release guard to allow retry
                try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
                _isPaymentInProgress.value = false
                _state.value = PaymentState.Error(
                    message = "Error inesperado en reembolso: ${e.message}",
                    canRetry = true
                )
            } finally {
                // 🔴 25-sep (founder: «nunca trabe nada, sólo avise»). Un reembolso que YA TERMINÓ no deja su intento «en
                // vuelo»: PREPARANDO/KERNEL_ACTIVO/AUTORIZANDO apartan la terminal hasta reiniciar la app. Lo que nunca
                // entró al lector se descarta; lo que entró sin veredicto queda «en duda», que en la PAX fuera del kiosco
                // avisa y no aparta. Las dos marcas sólo mueven filas SIN veredicto: nunca un reembolso aprobado. No corre
                // si el flujo se canceló: ahí la llamada del SDK puede seguir viva.
                if (isActive) {
                    paymentAttemptLedger.markDiscardedBeforeCharge(refundAttemptId, "reembolso_terminado_antes_del_lector")
                    paymentAttemptLedger.markIndeterminate(refundAttemptId, "reembolso_terminado_sin_veredicto")
                }
            }
        }
    }

    /**
     * Process chip card refund (EMV flow with TransType.REFUND)
     */
    private suspend fun processChipRefund() {
        try {
            val attemptId = sessionSnapshot.refundAttemptId
            if (attemptId == null || !paymentAttemptLedger.markKernelEntered(attemptId)) {
                _state.value = PaymentState.Error(message = "No se pudo guardar el reembolso. No se inició el lector.", canRetry = false)
                return
            }
            // STEP 1: Start EMV transaction
            _state.value = PaymentState.Processing("Procesando reembolso con chip...")
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                stage = "START_EMV_TRANS_REFUND",
                flowOrigin = _flowOrigin.value.name,
                message = "Procesando reembolso con chip...",
            )
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                "StartEmvTrans refund started"
            )
            Timber.i("[REFUND PHASE 3] StartEmvTrans...")

            val emvParams = StartEmvTransParams()
            paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
            val emvResult = startEmvTransUseCase.run(emvParams)
            paymentPhaseTracker.exitPhase(PaymentSdkPhase.START_EMV_TRANS, if (emvResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

            if (emvResult.isLeft) {
                val error = emvResult.leftValue()
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                    stage = "START_EMV_TRANS_REFUND_FAILED",
                    flowOrigin = _flowOrigin.value.name,
                    message = error.toString(),
                )
                Timber.e("❌ [REFUND PHASE 3] EMV failed: $error")
                // Convert SDK error class to user-friendly message
                val friendlyMessage = when (error) {
                    is StartEmvTransFailure.WithdrawnCardFailure -> "Tarjeta retirada antes de tiempo. Por favor, mantén la tarjeta insertada."
                    is StartEmvTransFailure.TimeoutFailure -> "Tiempo de espera agotado. Por favor, intenta de nuevo."
                    is StartEmvTransFailure.CancelOperationFailure -> "Operación cancelada."
                    is StartEmvTransFailure.DetectChipFailure -> "Error al leer el chip. Por favor, limpia el chip e intenta de nuevo."
                    is StartEmvTransFailure.CardDeclineByEmvFailure -> "Tarjeta rechazada por el chip. Por favor, usa otra tarjeta."
                    is StartEmvTransFailure.EmvIncompleteFailure -> "Lectura incompleta. Por favor, intenta de nuevo."
                    is StartEmvTransFailure.EMVFailure -> "Error al procesar la tarjeta. Por favor, intenta de nuevo."
                    else -> "Error procesando tarjeta. Por favor, intenta de nuevo."
                }
                _state.value = PaymentState.Error(message = friendlyMessage, canRetry = true)
                return
            }

            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentEmvContext(
                stage = "START_EMV_TRANS_REFUND_OK",
                flowOrigin = _flowOrigin.value.name,
                message = "Refund EMV processed successfully",
            )
            Timber.d("✅ [REFUND PHASE 3] EMV processed")

            // STEP 2: Extract EMV tags (same as sale)
            _state.value = PaymentState.Processing("Leyendo datos de la tarjeta...")
            Timber.i("[REFUND PHASE 4] Extracting EMV tags...")

            val emvTagParams = GetEmvTagListParam(
                emvTagList = listOf(
                    0x9F27, 0x9F26, 0x9F37, 0x9F36, 0x9C, 0x82, 0x9F33, 0x9F34,
                    0x9A, 0x5F2A, 0x9F02, 0x9F03, 0x9F35, 0x9F10, 0x9F1A, 0x9F09,
                    0x9F6C, 0x9F6E, 0x5F34, 0x84, 0x5F28
                ),
                format = Format.DECIMAL,
                cardTech = CardTech.CHIP
            )

            paymentPhaseTracker.enterPhase(PaymentSdkPhase.GET_EMV_TAG_LIST)
            val tagListResult = getEmvTagListUseCase.runInfallible(emvTagParams)
            paymentPhaseTracker.exitPhase(PaymentSdkPhase.GET_EMV_TAG_LIST, PhaseOutcome.OK)
            val emvTagList = tagListResult.emvTagList
            Timber.d("✅ [REFUND PHASE 4] EMV tags extracted")

            // STEP 3: Extract Track2 for SaleIcc
            val track2TagParams = GetTagValueParams(0x57, CardTech.CHIP)
            val track2Result = getTagValueUseCase.run(track2TagParams)
            val track2 = if (track2Result.isRight) track2Result.rightValue().tagValue else ""
            updateSessionSnapshot(
                reason = "track2-extracted-refund-chip",
                track2Override = track2
            )

            // STEP 4: Online authorization using CancelIccUseCase (NOT SaleIcc or ReverseIcc!)
            // CRITICAL: CancelIcc accepts operationID (original transaction reference)
            // ReverseIcc was failing because it reads from SDK's internal pending table
            _state.value = PaymentState.Processing("Autorizando reembolso...")
            Timber.i("[REFUND PHASE 5] 💸 CancelIcc online authorization...")

            // Get the original operation number from the refund context
            // NOTE: This is blumonOperationNumber (small int like 75656) NOT referenceNumber (12-digit)
            val refundContext = buildRefundPaymentContext()
            if (refundContext == null) {
                Timber.e("❌ [REFUND PHASE 5] No refund context available")
                _state.value = PaymentState.Error(message = "Error: contexto de reembolso no disponible", canRetry = false)
                return
            }
            val originalOperationNumber = refundContext.originalOperationNumber
            Timber.i("   Original operation number for CancelIcc: $originalOperationNumber")

            // 📒 [Libreta] Barrera pre-SDK: AUTORIZANDO queda en disco antes de que CancelIcc arranque.
            if (!paymentAttemptLedger.markAuthorizing(attemptId)) {
                _state.value = PaymentState.Error(message = "No se pudo guardar la autorización del reembolso.", canRetry = false)
                return
            }
            val authResult = performRefundAuthorization(
                amount = formatAmountDecimal(getAmountForFlow()),
                track2 = track2,
                cardHolderName = "",
                emvTagList = emvTagList,
                originalOperationNumber = originalOperationNumber
            )

            if (authResult.userFriendlyError != null) {
                Timber.e("❌ [REFUND PHASE 5] Authorization failed: ${authResult.userFriendlyError}")
                _state.value = PaymentState.Error(message = authResult.userFriendlyError, canRetry = true)
                return
            }

            val refundResponse = authResult.response!!
            val cancelData = refundResponse.cancelData

            // STEP 5: Complete EMV if required (same as sale)
            val continueParams = ContinueConfirmCardParams(emvCode = 0)
            continueConfirmCardUseCase.runInfallible(continueParams)

            Timber.i("🎉 REFUND APPROVED via CancelIcc!")
            Timber.i("   Reference: ${cancelData.reference}")
            Timber.i("   Description: ${cancelData.description}")

            // 🔒 Claim before publishing Success — see handlePaymentSuccess. A refund moves money
            // too, and unlike a sale it has NO offline queue: if the terminal is declared free
            // mid-record and a POS charge pops this screen, the refund record is simply lost.
            recordingInFlight = true

            // Note: CancelData uses 'reference' instead of 'authorization'
            _state.value = PaymentState.Success(
                authCode = cancelData.reference ?: "",
                amount = getAmountForFlow(),
                isRefund = true // 💸 Flag this as refund for UI
            )

            // Record refund to backend
            handleRefundSuccess(
                saleData = cancelData, // Pass cancelData (has reference, no authorization)
                entryMode = CardEntryMode.CHIP
            )

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ [REFUND] Unexpected error in chip refund flow")
            try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
            _isPaymentInProgress.value = false
            _state.value = PaymentState.Error(message = "Error inesperado: ${e.message}", canRetry = true)
        }
    }

    /**
     * Process contactless (NFC) refund
     */
    private suspend fun processContactlessRefund(amount: String) {
        try {
            Timber.i("🌊 [CONTACTLESS REFUND] Starting contactless refund flow")

            _state.value = PaymentState.Processing("Procesando reembolso contactless...")
            // 🔴 Write-ahead del kernel, igual que en la VENTA: el contactless puede aprobar
            // SOLO (offline) y este camino nunca pasa por la barrera de autorización online.
            // Comprometer KERNEL_ACTIVO antes de la llamada hace dos cosas a la vez:
            //  1) si el proceso muere tras un RESULT_OFFLINE_APPROVED, la fila no miente
            //     diciendo PREPARANDO («no empezó nada») sobre dinero que ya se movió, y
            //  2) si NO hay fila —porque la terminal está apartada por otro intento vivo—
            //     este CAS falla y el kernel no llega a correr.
            // 🔴 Cambia a propósito la política del comentario de `startRefund` («un fallo de la
            // libreta nunca bloquea el reembolso»): eso vale para la telemetría, no para entrar a
            // una llamada capaz de mover dinero que después no podríamos anotar en ninguna parte
            // — y el registro del reembolso, a diferencia del cobro, NO tiene cola offline.
            val refundKernelAttemptId = sessionSnapshot.refundAttemptId
            if (refundKernelAttemptId == null || !paymentAttemptLedger.markKernelEntered(refundKernelAttemptId)) {
                Timber.e("📒 [Libreta] no se pudo comprometer la entrada al kernel del reembolso — no se inicia")
                _state.value = PaymentState.Error(
                    message = "No se pudo guardar el intento o la terminal tiene un cobro sin resolver. No se inició el reembolso.",
                    context = createPaymentContext(), canRetry = false,
                )
                return
            }
            val ctlssParams = StartCtlssTransParams()
            paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_CTLS_TRANS)
            val ctlssResult = startCtlssTransUseCase.run(ctlssParams)
            paymentPhaseTracker.exitPhase(PaymentSdkPhase.START_CTLS_TRANS, if (ctlssResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

            if (ctlssResult.isLeft) {
                val error = ctlssResult.leftValue()
                Timber.e("❌ [CONTACTLESS REFUND] Failed: $error")
                // 🔴 Contrapeso del candado de arriba: sin esto, cada tarjeta que el kernel
                // rechaza dejaría la terminal retenida y la caja sin poder operar. Sólo libera
                // una negativa EXPLÍCITA (se decide dentro de la PAX, nunca llega al procesador);
                // un TIMEOUT o un fallo desconocido se retienen como INDETERMINADO.
                val veredicto = ContactlessKernelResult.classify(
                    failureClassName = error?.javaClass?.simpleName,
                    emvCode = (error as? StartCtlssTransFailure)?.emvCode,
                    failureText = error?.toString(),
                )
                if (veredicto.outcome in KERNEL_REFUSALS_WITHOUT_CHARGE) {
                    paymentAttemptLedger.markKernelRefused(refundKernelAttemptId, veredicto.outcome.name)
                } else {
                    paymentAttemptLedger.markIndeterminate(refundKernelAttemptId, veredicto.outcome.name)
                }
                _state.value = PaymentState.Error(
                    message = "Error en pago contactless para reembolso",
                    canRetry = true
                )
                return
            }

            val ctlssResponse = ctlssResult.rightValue()
            val transResultEnum = ctlssResponse.transResult?.transResult

            when (transResultEnum) {
                TransResultEnum.RESULT_REQ_ONLINE -> {
                    Timber.i("[CONTACTLESS REFUND] RESULT_REQ_ONLINE → Online authorization")
                    // 💰 TIP FIX: Pass total (subtotal + tip) for refund
                    val totalAmount = calculateTotal(getAmountForFlow(), getTipForFlow())
                    Timber.d("💰 [Contactless Refund Online] Passing total: $totalAmount (subtotal=${getAmountForFlow()} + tip=${getTipForFlow()})")
                    processContactlessRefundOnlineAuth(formatAmountDecimal(totalAmount))
                }
                TransResultEnum.RESULT_OFFLINE_APPROVED -> {
                    // 🔴 25-sep (founder: «ninguna transacción en Blumon ni AngelPay puede ser offline, no tienen esa
                    // función»). El «aprobado offline» es sólo del CHIP: el dinero lo devuelve Blumon (CancelIcc) o no se
                    // devuelve. Antes aquí se anotaba el reembolso SIN llamar a Blumon: el dashboard decía «reembolsado» y
                    // la tarjeta seguía cobrada (VISA en la PAX de pruebas, $254, operación Blumon 25238796). Va en línea
                    // igual que REQ_ONLINE y OFFLINE_DENIED.
                    Timber.w("[CONTACTLESS REFUND] RESULT_OFFLINE_APPROVED del chip → se autoriza en línea con Blumon (no existe reembolso offline)")
                    val totalAmount = calculateTotal(getAmountForFlow(), getTipForFlow())
                    processContactlessRefundOnlineAuth(formatAmountDecimal(totalAmount))
                }
                TransResultEnum.RESULT_OFFLINE_DENIED -> {
                    // 💸 EMV SPEC: Para REEMBOLSOS, OFFLINE_DENIED significa "requiero autorización online"
                    // Los bancos NO permiten reembolsos offline por seguridad anti-fraude
                    // Esto es diferente a pagos donde OFFLINE_DENIED es rechazo final
                    // Square/Toast behavior: Intentar online auth cuando el kernel dice "no puedo offline"
                    Timber.i("[CONTACTLESS REFUND] RESULT_OFFLINE_DENIED → Requiere autorización online (comportamiento EMV normal para reembolsos)")
                    processContactlessRefundOnlineAuth(formatAmountDecimal(getAmountForFlow()))
                }
                else -> {
                    _state.value = PaymentState.Error(
                        message = "Resultado desconocido: $transResultEnum",
                        canRetry = true
                    )
                }
            }

        } catch (e: Exception) {
            Timber.e(e, "❌ [CONTACTLESS REFUND] Unexpected error")
            try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
            _isPaymentInProgress.value = false
            _state.value = PaymentState.Error(message = "Error inesperado: ${e.message}", canRetry = true)
        }
    }

    /**
     * Process contactless refund with online authorization
     */
    private suspend fun processContactlessRefundOnlineAuth(amount: String) {
        try {
            _state.value = PaymentState.Processing("Leyendo datos de tarjeta contactless...")

            // Extract EMV tags with CONTACTLESS card tech
            val emvTagParams = GetEmvTagListParam(
                emvTagList = listOf(
                    0x9F27, 0x9F26, 0x9F37, 0x9F36, 0x9C, 0x82, 0x9F33, 0x9F34,
                    0x9A, 0x5F2A, 0x9F02, 0x9F03, 0x9F35, 0x9F10, 0x9F1A, 0x9F09,
                    0x9F6C, 0x9F6E, 0x5F34, 0x84, 0x5F28
                ),
                format = Format.DECIMAL,
                cardTech = CardTech.CONTACTLESS
            )

            paymentPhaseTracker.enterPhase(PaymentSdkPhase.GET_EMV_TAG_LIST)
            val tagListResult = getEmvTagListUseCase.runInfallible(emvTagParams)
            paymentPhaseTracker.exitPhase(PaymentSdkPhase.GET_EMV_TAG_LIST, PhaseOutcome.OK)
            val emvTagList = tagListResult.emvTagList

            // Get Track2
            val track2Params = GetTagValueParams(0x57, CardTech.CONTACTLESS)
            val track2Result = getTagValueUseCase.run(track2Params)
            val track2 = if (track2Result.isRight) track2Result.rightValue().tagValue else ""
            updateSessionSnapshot(
                reason = "track2-extracted-refund-contactless",
                track2Override = track2
            )

            // Online authorization using CancelIccUseCase (NOT SaleIcc or ReverseIcc!)
            // CRITICAL: CancelIcc accepts operationID (original transaction reference)
            // ReverseIcc was failing because it reads from SDK's internal pending table
            _state.value = PaymentState.Processing("Autorizando reembolso...")
            Timber.i("[CONTACTLESS REFUND] 💸 CancelIcc online authorization...")

            // Get the original operation number from the refund context
            // NOTE: This is blumonOperationNumber (small int like 75656) NOT referenceNumber (12-digit)
            val refundContext = buildRefundPaymentContext()
            if (refundContext == null) {
                Timber.e("❌ [CONTACTLESS REFUND] No refund context available")
                _state.value = PaymentState.Error(message = "Error: contexto de reembolso no disponible", canRetry = false)
                return
            }
            val originalOperationNumber = refundContext.originalOperationNumber
            Timber.i("   Original operation number for CancelIcc: $originalOperationNumber")

            // 📒 [Libreta] Barrera pre-SDK: AUTORIZANDO queda en disco antes de que CancelIcc arranque.
            if (sessionSnapshot.refundAttemptId?.let { paymentAttemptLedger.markAuthorizing(it) } != true) {
                _state.value = PaymentState.Error(message = "No se pudo guardar la autorización del reembolso.", canRetry = false)
                return
            }
            val authResult = performRefundAuthorization(
                amount = amount,
                track2 = track2,
                cardHolderName = "",
                emvTagList = emvTagList,
                originalOperationNumber = originalOperationNumber
            )

            if (authResult.userFriendlyError != null) {
                _state.value = PaymentState.Error(message = authResult.userFriendlyError, canRetry = true)
                return
            }

            val cancelData = authResult.response!!.cancelData

            Timber.i("🎉 CONTACTLESS REFUND APPROVED via CancelIcc!")
            Timber.i("   Reference: ${cancelData.reference}")

            // 🔒 Claim before publishing Success — see handlePaymentSuccess.
            recordingInFlight = true

            // Note: CancelData uses 'reference' instead of 'authorization'
            _state.value = PaymentState.Success(
                authCode = cancelData.reference ?: "",
                amount = getAmountForFlow(),
                isRefund = true
            )

            handleRefundSuccess(saleData = cancelData, entryMode = CardEntryMode.CONTACTLESS)

        } catch (e: Exception) {
            Timber.e(e, "❌ [CONTACTLESS REFUND ONLINE] Unexpected error")
            try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
            _isPaymentInProgress.value = false
            _state.value = PaymentState.Error(message = "Error inesperado: ${e.message}", canRetry = true)
        }
    }

    /**
     * ⭐ Perform online authorization with Momentum platform
     * Uses SaleIccUseCase for chip (entryMode=CHIP) or SaleCtlsUseCase for contactless (entryMode=CONTACTLESS)
     */
    /**
     * Result class for online authorization
     * @param response The successful response from Blumon, or null if failed
     * @param userFriendlyError User-friendly error message (Spanish), or null if success
     */
    // internal (not private): performOnlineAuthorization is @VisibleForTesting internal
    // (Task 2, vigilante de autorización) and returns this type — Kotlin forbids a
    // less-visible return type on a more-visible function.
    @Volatile private var authorizationUnresolved = false
    @Volatile private var authorizationReturned = false
    @Volatile private var authorizationApproved = false
    @Volatile private var negativeOutcomeEvidence: String? = null
    @Volatile private var financialOperationStarted = false

    /**
     * 🔴 D36 (hz:e82938e1:D36): esta pantalla de cobro YA intentó cobrar (tarjeta, efectivo, cripto o el efectivo del kiosco) al menos
     * una vez. A propósito NO se limpia en [resetPayment] ni en ningún otro lado: «atrás» desde Cobrar sólo pide anular la venta en el
     * SERVIDOR si esta pantalla NUNCA intentó cobrarla, y cada cobro abre su propia pantalla (un ViewModel por entrada de navegación).
     * Limpiarla haría que un reintento, un error o un reset borraran la prueba de que hubo un intento (Codex D36 r1 #4).
     */
    @Volatile private var seIntentoCobrar = false

    /** D36: ¿esta pantalla intentó cobrar alguna vez? Lo lee la navegación ANTES de pedir que se anule la venta de Cobrar. */
    fun yaSeIntentoCobrar(): Boolean = seIntentoCobrar

    /** 🛑 C.5: el POS canceló esta solicitud y la terminal lo aceptó — este cobro ya no continúa. */
    @Volatile private var cobroCanceladoPorElPos = false

    /** Reloj de abandono del cobro remoto (H.3). Sobreescribible en pruebas, como el de AngelPay. */
    @VisibleForTesting internal var msAbandonoDelCobroRemoto: Long = 120_000L
    private var cierreDelCobroRemotoJob: Job? = null

    /** Lo que la pantalla muestra cuando el POS canceló (o llegó tarde). Null = no hay nada que decir. */
    private val _mensajeDelPos = MutableStateFlow<String?>(null)
    val mensajeDelPos: StateFlow<String?> = _mensajeDelPos.asStateFlow()

    /**
     * 🛑 El ÚNICO sitio del riel Blumon que le manda al POS un desenlace negativo.
     *
     * Normaliza lo que el servidor sí acredita: `PROCESSOR_DECLINED` sólo viaja con `failed`; con
     * `cancelled` lo degrada a timeout, la fila queda UNKNOWN y la terminal y la tablet se quedan
     * bloqueadas hasta que una persona concilie (P1 medido el 11-sep). La evidencia final la vuelve a
     * decidir la bandeja contra la LIBRETA del último intento: aquí viaja la mejor conocida.
     */
    private fun emitirDesenlaceNegativo(requestId: String, statusPreferido: String, mensaje: String?) {
        cancelarCierreDelCobroRemoto()
        val evidencia = negativeOutcomeEvidence ?: "PRE_AUTHORIZATION".takeUnless { financialOperationStarted }
        val status = if (evidencia == "PROCESSOR_DECLINED" && statusPreferido == "cancelled") "failed" else statusPreferido
        socketManager.emitTerminalPaymentResult(
            requestId = requestId,
            status = status,
            transactionId = null,
            cardDetails = null,
            outcomeEvidence = evidencia,
            errorMessage = mensaje,
        )
        _socketRequestId = null
    }

    /**
     * 🛑 H.3 — si nadie retoma un cobro remoto que quedó en un error reintentable, su desenlace sale solo.
     * Sin esto la fila del POS se queda abierta hasta que el vigilante del servidor la parquea en UNKNOWN,
     * que RETIENE el slot de la terminal (incidente Testarudo: PAX bloqueada 3 h).
     */
    private fun programarCierreDelCobroRemoto(requestId: String) {
        if (cierreDelCobroRemotoJob?.isActive == true) return
        cierreDelCobroRemotoJob = viewModelScope.launch {
            delay(msAbandonoDelCobroRemoto)
            val estado = _state.value
            if (estado !is PaymentState.Error || !estado.canRetry) return@launch
            if (_paymentSource != "SOCKET" || _socketRequestId != requestId) return@launch
            Timber.w("📡 [Socket-Payment] Cobro remoto sin retomar en %d s — sale su desenlace", msAbandonoDelCobroRemoto / 1000)
            emitirDesenlaceNegativo(requestId, statusPreferido = "cancelled", mensaje = estado.message)
            _state.value = PaymentState.Error(
                message = CobroRemotoDelPos.CERRADO_POR_ABANDONO,
                context = null,
                canRetry = false,
            )
        }
    }

    private fun cancelarCierreDelCobroRemoto() {
        cierreDelCobroRemotoJob?.cancel()
        cierreDelCobroRemotoJob = null
    }

    /**
     * 🛑 Ruling 96 (D661): el desenlace que retiene el reloj H.3 (un rechazo reintentable de un cobro del POS) sale aunque la
     * pantalla se vaya sin `resetPayment()` —el «Ver» de la banda de pagados en línea, el salto a Turnos—. Al limpiarse el VM,
     * `viewModelScope` se cierra ANTES de `onCleared()` y se lleva el reloj: la tablet nunca se enteraba del rechazo y la terminal
     * quedaba apartada hasta el tope del servidor. Sale UNA vez y con lo mismo que mandaría el reloj (tras un rechazo del banco,
     * `failed + PROCESSOR_DECLINED`); nada si ya salió uno (`resetPayment()`, el propio reloj y todo otro desenlace lo desarman) y
     * nada con dinero en duda o aprobado, como `resetPayment()`. El reloj cuenta como pendiente si sigue vivo o si lo canceló el
     * cierre del scope; si ya corrió, él decidió. Es la red de `AngelPayPaymentViewModel.onCleared()` (`emitirDeclinacionRetenida`).
     */
    private fun enviarDesenlaceRetenidoAlSalir() {
        val reloj = cierreDelCobroRemotoJob ?: return
        if (!reloj.isActive && !reloj.isCancelled) return
        val requestId = _socketRequestId ?: return
        val estado = _state.value
        if (_paymentSource != "SOCKET" || estado !is PaymentState.Error || !estado.canRetry) return
        if (authorizationUnresolved || authorizationApproved) return
        Timber.w("📡 [Socket-Payment] La pantalla se fue sin resetPayment con el desenlace retenido: sale ahora | requestId=%s", requestId)
        emitirDesenlaceNegativo(requestId, statusPreferido = "cancelled", mensaje = estado.message)
    }

    /**
     * 🛑 C.5 — el POS canceló y la bandeja lo ACEPTÓ (el desenlace durable ya está escrito). Aquí sólo se
     * alinea la terminal: se deja de pedir tarjeta, no se emite otro desenlace y se dice qué pasó.
     */
    private fun aplicarCancelacionDelPos() {
        cancelarCierreDelCobroRemoto()
        cobroCanceladoPorElPos = true
        _isPaymentInProgress.value = false
        _socketRequestId = null // el desenlace durable lo escribió la bandeja: este VM no emite otro
        negativeOutcomeEvidence = null
        _mensajeDelPos.value = CobroRemotoDelPos.CANCELADO_POR_EL_POS
        _state.value = PaymentState.Error(
            message = CobroRemotoDelPos.CANCELADO_POR_EL_POS,
            context = null,
            canRetry = false,
        )
    }

    private fun aplicarSolicitudCerrada() {
        cancelarCierreDelCobroRemoto()
        _isPaymentInProgress.value = false
        _socketRequestId = null
        _mensajeDelPos.value = CobroRemotoDelPos.SOLICITUD_CERRADA
        _state.value = PaymentState.Error(
            message = CobroRemotoDelPos.SOLICITUD_CERRADA,
            context = null,
            canRetry = false,
        )
    }

    /**
     * Traduce el fallo de una barrera de la libreta a lo que DE VERDAD pasó. Devuelve true si fue la cerca
     * de la solicitud remota (y entonces la pantalla ya quedó puesta).
     */
    private suspend fun traducirCercaDeSolicitud(): Boolean =
        when (paymentAttemptLedger.cercaDeSolicitud(_socketRequestId)) {
            CercaDeSolicitud.CANCELADA_POR_EL_POS -> { aplicarCancelacionDelPos(); true }
            CercaDeSolicitud.CERRADA -> { aplicarSolicitudCerrada(); true }
            CercaDeSolicitud.LIBRE -> false
        }

    /** Aviso en pantalla que no depende de la composición (el cajero puede estar mirando otra cosa). */
    private fun avisarEnPantalla(texto: String) {
        runCatching { android.widget.Toast.makeText(appContext, texto, android.widget.Toast.LENGTH_LONG).show() }
    }

    /** Aviso del cancel del POS, filtrado por la solicitud de ESTE cobro (`events` tiene replay = 1). */
    @VisibleForTesting
    internal fun manejarCancelacionRemota(event: SocketEvent.TerminalPaymentCancel) {
        val requestId = event.requestId ?: return
        if (_paymentSource != "SOCKET" || requestId != _socketRequestId) return
        when (event.disposition) {
            "ACCEPTED" -> {
                Timber.w("🛑 [Socket-Payment] El POS canceló %s y la terminal lo aceptó", requestId)
                // La pantalla se alinea YA (síncrono): el aviso no puede quedar detrás de la cola.
                aplicarCancelacionDelPos()
                // Y se deja de pedir la tarjeta. NUNCA `cancelPayment()`: ese camino decide por su cuenta
                // y puede bloquear la pantalla como «sin resolver» sobre una cancelación ya acreditada.
                // 🧾 SDK propio (punto 6): con el lector del motor no hay SDK que detener.
                if (!initializationManager.lectorDelMotor()) viewModelScope.launch {
                    runCatching { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) }
                        .onFailure { Timber.w(it, "🛑 [Socket-Payment] StopDetectCard falló tras el cancel del POS") }
                }
            }
            "ACTIVE" -> {
                Timber.w("🛑 [Socket-Payment] El POS pidió cancelar %s, pero el cobro ya empezó", requestId)
                _mensajeDelPos.value = CobroRemotoDelPos.CANCEL_TARDE
                avisarEnPantalla(CobroRemotoDelPos.CANCEL_TARDE)
            }
            else -> Unit // ALREADY_RESOLVED: el desenlace durable ya se reprodujo
        }
    }

    /**
     * 🛑 C.5 — ancla el EFECTIVO o el CRIPTO de un cobro remoto ANTES de registrar nada. Si el cancel del
     * POS ya ganó, no se registra. En un cobro iniciado en la terminal no hay nada que anclar.
     */
    private suspend fun puedeArrancarEfectivoOCripto(): Boolean {
        val requestId = _socketRequestId?.takeIf { _paymentSource == "SOCKET" } ?: return true
        return when (paymentAttemptLedger.iniciarEjecucionNoTarjeta(requestId)) {
            CercaDeSolicitud.LIBRE -> true
            CercaDeSolicitud.CANCELADA_POR_EL_POS -> { aplicarCancelacionDelPos(); false }
            CercaDeSolicitud.CERRADA -> { aplicarSolicitudCerrada(); false }
        }
    }

    private fun showUnresolvedAuthorization() {
        // 🧾 SDK propio (r1 #1, punto 4): una venta del motor nunca pinta la duda; decide la FORMA del folio, sin leer la base.
        if (esFolioDelMotor(sessionSnapshot.paymentAttemptId)) { salirPorLaFilaDelMotor(); return }
        _state.value = PaymentState.Error(
            message = if (authorizationApproved) "Cobrado. Sincronización pendiente. No vuelvas a pasar la tarjeta."
                else "Estamos confirmando el cobro. No vuelvas a pasar la tarjeta.\n\n" +
                    "El intento está guardado para conciliación. No inicies otro cobro de esta venta.",
            context = createPaymentContext(), canRetry = false,
            unresolvedAttemptId = sessionSnapshot.paymentAttemptId.takeIf {
                authorizationReturned && !authorizationApproved && sessionSnapshot.refundContext == null
            },
        )
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 🧾 SDK PROPIO (Task 7): la rama del motor. Con el lector del motor (dirección B) el SDK de Blumon no corre.
    // ═══════════════════════════════════════════════════════════════════════════

    /** La elección pura (punto 6) con lo que trae ESTA venta. Sólo se llama con red (E0). */
    private fun eleccionDeEstaVenta(msi: Int?): EleccionDelMotor {
        val cuenta = _currentMerchant.value
        return eleccionDelMotor(
            config = terminalConfigRepository?.getCachedConfig(),
            msi = msi,
            cuentaElegida = cuenta?.merchantAccountId,
            serieElegida = cuenta?.serialNumber,
            posIdElegido = cuenta?.posId,
            lectorDelMotor = initializationManager.lectorDelMotor(),
        )
    }

    /**
     * Revisión final A5: un «Cobrado» del motor pide la pasada que registra desde `intentos` (`MotorDelProceso.pedirPasadaDeAprobados`),
     * no la de `payment_attempts`. Corre en el alcance del motor (IO): lee la base y sobrevive a la pantalla. Arreglo r2 (B.1): al
     * momento; si toma el folio de esta venta antes que `registroDelMotor`, la pantalla espera ese mismo registro y trae su recibo.
     */
    @VisibleForTesting internal fun agendarPasadaDeAprobados(folio: AttemptId) {
        val delProceso = motorDelProceso ?: return
        // hz:4583764e:D3: ANTES de la pasada, que puede registrar en el acto. Con la pantalla ya cerrada nadie lo vio.
        if (!despedido) recuperacionDeAprobados?.get()?.laCajeraLoVio(folio)
        val venue = currentVenueId
        delProceso.alcance.launch { runCatching { delProceso.pedirPasadaDeAprobados(venue) } }
    }

    /**
     * H4: el vigía de 60 s desde el toque mientras la venta todavía no entra al motor. Si vence primero, la venta ya no entra (un CAS
     * con [cobrarConElMotor]): se detiene su preparación y dice «No se pidió la tarjeta» con «No se pudo preparar el cobro.». Si ya
     * entró, decide el reloj del cobro, que cuenta desde el mismo toque.
     */
    private fun vigilarElToque(toque: Toque, preparacion: Job) {
        viewModelScope.launch {
            delay(toque.vence - monotonicClockMs())
            if (!toque.vencer()) return@launch
            Timber.w("⏱️ [Motor] 60 s desde el toque sin llegar al motor: no se pide tarjeta | folio=…%s", toque.folio.valor.takeLast(4))
            preparacion.cancel()
            // Revisión final C1 (a): la preparación casi siempre suelta al instante; si una escritura que no se interrumpe la
            // retiene, se pinta igual a los 5 s (la preparación vencida ya no entra al motor: su toque está vencido).
            if (withTimeoutOrNull(ESPERA_DE_LA_PREPARACION_MS) { preparacion.join() } == null) {
                Timber.w("⏱️ [Motor] la preparación no soltó en 5 s: se pinta igual | folio=…%s", toque.folio.valor.takeLast(4))
            }
            // Si la cajera ya canceló o la pantalla es de otra venta, no se pinta nada: sólo queda fuera del motor.
            if (sessionSnapshot.paymentAttemptId != toque.folio.valor || !_isPaymentInProgress.value) return@launch
            flujoDelCobro?.cancel()
            val error = PaymentState.Error(
                TextosDelMotor.NO_SE_PUDO_PREPARAR, context = createPaymentContext(), canRetry = false, showCashFallback = true,
            )
            // Task 16: el folio del motor no tiene fila de la app: no hay nada que descartar.
            negativeOutcomeEvidence = "PRE_AUTHORIZATION"
            _isPaymentInProgress.value = false
            _state.value = error
        }
    }

    /**
     * Task 16 (DP3): la caja de la venta del motor (`guardarNuevaObligacionDeCaja`, como la fila de hoy) y su contexto (`/fast` o el
     * de su cuenta) congelado con esa caja y el folio como llave, el mismo que exige `LedgerApprovalRecovery.contextoDelMotor`. Falla sin caja.
     */
    private suspend fun cajaDelFolioDelMotor(): Result<CajaDelFolio> = runCatching {
        val merchant = _currentMerchant.value
        val context: PaymentContext = if (getOrderIdForFlow() != null)
            buildOrderPaymentContext(resolveAttributionStaffId(), merchant?.merchantAccountId, merchant?.serialNumber.orEmpty())
        else buildFastPaymentContext(resolveAttributionStaffId(), merchant?.merchantAccountId, merchant?.serialNumber.orEmpty())
        shiftRepository.guardarNuevaObligacionDeCaja(currentVenueId) { caja ->
            cajaConSuContexto(context, caja, merchant?.posId)
        }
    }

    /**
     * Hito 3 (S1, como la Nexgo): antes de pedir la tarjeta el SERVIDOR sabe con qué folio se cobra [requestId], así el aviso de Blumon encuentra
     * su solicitud aunque la terminal ya no conteste. `false` = no se pide tarjeta y la pantalla ya dice por qué. Sin conexión, sin respuesta en
     * 4 s o con un SERVIDOR sin la liga, se cobra sin ella.
     */
    private suspend fun ligarElFolio(requestId: String, folio: String?): Boolean {
        if (folio == null || paymentAttemptLedger.capacidadDeVinculo(requestId) < 1) return true
        val decision = socketManager.emitAttemptOpened(requestId, folio)
        // Mientras contestaba, el POS pudo cancelar o la cajera salir: su pantalla ya está puesta.
        if (sessionSnapshot.paymentAttemptId != folio || !_isPaymentInProgress.value) return false
        val mensaje = when (decision) {
            is DecisionDelVinculo.Cobrar, is DecisionDelVinculo.Legacy -> return true
            is DecisionDelVinculo.NoEjecutable -> CobroRemotoDelPos.noEjecutable(decision.requestStatus, decision.yaCobrada)
            DecisionDelVinculo.NoEsDuena -> CobroRemotoDelPos.NO_ES_LA_DUENA
            DecisionDelVinculo.LlaveAjena, DecisionDelVinculo.Invalida -> CobroRemotoDelPos.LLAVE_RECHAZADA
        }
        Timber.e("🚨 [Motor] el SERVIDOR no deja cobrar la solicitud %s | folio=…%s | %s", requestId, folio.takeLast(4), decision)
        showPreparationError(folio, PaymentState.Error(
            mensaje, context = createPaymentContext(), canRetry = decision is DecisionDelVinculo.LlaveAjena || decision is DecisionDelVinculo.Invalida,
        ))
        return false
    }

    /**
     * La venta con el motor (punto 3). La cajera pudo cancelar mientras se preparaba: esa venta ya no pide tarjeta (Task 16: no
     * tiene fila que descartar). El reloj del folio (K1) se guarda justo antes de `cobrar`; `Autorizando` prende las banderas de cobro
     * en curso. C14: con el motor ocupado, «Terminando el cobro anterior…» hasta que quede libre. Hito 3: [motivoParaNoEnviar] se pregunta con la
     * tarjeta ya leída (`null` = sale al banco); si contesta, ese texto es el final. Mientras cobra, la tablet puede cortarla ([solicitudEnElMotor]).
     */
    private suspend fun cobrarConElMotor(motor: MotorDeCobro, folio: String?, caja: CajaDelFolio?, motivoParaNoEnviar: suspend () -> String?) {
        // H4: si el vigía del toque ya venció, esta venta no entra al motor (él ya pintó «No se pudo preparar el cobro.»). El CAS del
        // toque lo hace el motor (`cobrar(s, toque)`); si el vigía gana después de aquí, el motor contesta `Cortado`.
        val toque = toqueDelMotor?.takeIf { it.folio.valor == folio }
        if (folio == null || caja == null || !esFolioDelMotor(folio) || !_isPaymentInProgress.value || toque == null || toque.vencido) {
            Timber.w("⬅️  [Motor] la venta se canceló mientras se preparaba: no se pide tarjeta")
            return
        }
        // C14: el motor todavía no está libre (se prepara, cobra o termina la venta anterior). La pantalla espera a que quede LIBRE,
        // a lo más el plazo del toque, y dice «Terminando el cobro anterior…» sólo mientras de verdad termina una anterior;
        // `TerminalOcupada` queda sólo como red de seguridad. Al vencer, el texto de V20.
        if (motor.ocupacion.value != Ocupacion.LIBRE) {
            val libre = withTimeoutOrNull(minOf(ESPERA_DEL_ANTERIOR_MS, toque.vence - monotonicClockMs())) {
                motor.ocupacion.first { ocupacion ->
                    // Revisión de la Task 19: una venta ya cancelada, reemplazada o con su toque vencido deja de esperar y nunca
                    // se repinta encima; la de abajo regresa sin entrar al motor. Revisión final C2: la revisión y el pintado en
                    // UNA operación del hilo principal (cancelar corre ahí), así una cancelación no cae entre las dos.
                    withContext(Dispatchers.Main.immediate) {
                        val viva = _isPaymentInProgress.value && sessionSnapshot.paymentAttemptId == folio && !toque.vencido
                        if (viva && ocupacion != Ocupacion.LIBRE) _state.value = PaymentState.Processing(textoDeLaEspera(ocupacion), cancelable = true)
                        !viva || ocupacion == Ocupacion.LIBRE
                    }
                }
            }
            if (libre == null) {
                // Nunca entró al motor: se vence el toque aquí para que el vigía no pinte encima (si ganó él, ya pintó).
                if (toque.vencer() && !despedido) pintarFinalDelMotor(FinalDelMotor.NoSePudo(antesDelBanco = true), null)
                return
            }
            if (!_isPaymentInProgress.value || sessionSnapshot.paymentAttemptId != folio || toque.vencido) return
        }
        val total = calculateTotal(getAmountForFlow(), getTipForFlow())
        val requestId = _socketRequestId?.takeIf { CobroRemotoDelPos.esCobroDelPos(_paymentSource) }
        val solicitud = solicitudDelMotor(folio, currentVenueId, total, toque.t, caja, deLaTablet = requestId != null)
        // Revisión final A2 (la raíz): si Blumon la aprobara y el registrador no pudiera registrarla sola (contexto o caja que no
        // acepta), no entra al motor: «No se pudo preparar el cobro.» y nada sale al banco. Como la espera que vence, sin fila.
        if (!com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery.seRegistraraSolaDelMotor(solicitud)) {
            Timber.e("🧾 [Motor] la venta no se podría registrar sola: no entra al motor | folio=…%s", folio.takeLast(4))
            if (toque.vencer() && !despedido) pintarFinalDelMotor(FinalDelMotor.NoSePudo(antesDelBanco = true), null)
            return
        }
        // Task 16 (rutas A7): si algo lanza antes de que `cobrar` regrese, el toque no se queda pendiente: se vence (si el motor ya
        // lo tomó, no cambia nada). Así el motor ya no entra con él y el vigía no pinta encima de la salida de la excepción.
        val venta: VentaDelMotor
        var motivo: String? = null
        var viva: MotorDelProceso.SolicitudViva? = null
        val final = try {
            val cobro = fabricaDelCobro(motor) { motivoParaNoEnviar().also { motivo = it } == null }
            val reloj = RelojDelCobro(toque) // T4: los 60 s desde el toque, no desde aquí
            venta = VentaDelMotor(reloj, solicitud, motor, cobro)
            ventaDelMotor = venta
            viva = requestId?.let { solicitudEnElMotor(it, venta) }
            motorDelProceso?.solicitudViva = viva
            cobro.cobrar(solicitud, reloj) { paso ->
                when (paso) {
                    PasoDelMotor.PideTarjeta -> _state.value = PaymentState.DetectingCard(total)
                    PasoDelMotor.Autorizando -> {
                        // r2 #8: lo mismo que `performOnlineAuthorization` al lanzar el cobro. Ronda 1 (C): con la pantalla muerta, no.
                        synchronized(candadoDeLaDespedida) { if (!despedido) paymentStateHolder.setCharging(true) }
                        financialOperationStarted = true
                        authorizationUnresolved = true
                        _state.value = PaymentState.Processing("Autorizando con el banco...")
                    }
                }
            }
        } catch (e: Throwable) {
            toque.vencer()
            throw e
        } finally {
            // Sólo la suya: otra pantalla pudo empezar a cobrar mientras ésta terminaba.
            motorDelProceso?.let { if (viva != null && it.solicitudViva === viva) it.solicitudViva = null }
        }
        if (despedido) return  // ronda 1 (C): la pantalla murió; un «Cobrado» lo registra la pasada de `intentos` que `cobrar` ya pidió (A5)
        // H4: el vigía ganó el toque y el folio nunca entró (`Cortado`): la pantalla la decide el vigía. Ronda 1 (I1): si el motor
        // contestó sin tomarlo (TerminalOcupada, PorConfirmar), lo toma aquí para que el vigía no pinte encima a los 60 s.
        if (!toque.entregar() && toque.vencido) return
        // Ronda 1 (D): «Cancelar» o la flecha con el corte limpio (el motor contestó CORTADO y el final dice que nada llegó al banco)
        // van a donde van hoy, sin pantalla de error. Si la venta ya había salido al banco, el final real del motor.
        val corte = corteDeLaCajera?.takeIf { it.folio == folio }
        if (corte != null &&
            (final == FinalDelMotor.NoSeCobro || final is FinalDelMotor.NoSeCobroPor ||
                final == FinalDelMotor.NoSePudo(antesDelBanco = true)) &&
            withTimeoutOrNull(ESPERA_DEL_CORTE_MS) { corte.resultado.await() } == ResultadoDelCorte.CORTADO
        ) {
            authorizationUnresolved = false
            negativeOutcomeEvidence = "PRE_AUTHORIZATION"
            corte.salida()
            return
        }
        // Hito 3: la canceló la tablet y el corte salió limpio. El aviso («El POS canceló este cobro») llega en cuanto la bandeja lo guarda; pintar
        // antes el final del motor le mandaría a la tablet otro desenlace. Si no llega, el final del motor.
        val contesto = final is FinalDelMotor.Cobrado || final is FinalDelMotor.Rechazado
        val deLaTablet = corteDeLaTablet?.takeIf { it.folio == folio }
        val laCancelo = cobroCanceladoPorElPos || (deLaTablet != null && !contesto &&
            withTimeoutOrNull(ESPERA_DEL_CORTE_MS) { deLaTablet.resultado.await() } == ResultadoDelCorte.CORTADO &&
            withTimeoutOrNull(ESPERA_DEL_CORTE_MS) { _mensajeDelPos.first { it == CobroRemotoDelPos.CANCELADO_POR_EL_POS } } != null)
        if (laCancelo && !contesto) {
            authorizationUnresolved = false
            return
        }
        motivo?.takeIf { !contesto }?.let {
            authorizationUnresolved = false
            negativeOutcomeEvidence = "PRE_AUTHORIZATION"
            _isPaymentInProgress.value = false
            _state.value = PaymentState.Error(it, context = createPaymentContext(), canRetry = false)
            return
        }
        pintarElFinalDe(venta, final)
    }

    /** Lo que el proceso necesita para contestarle a la tablet mientras el motor cobra [requestId]: su folio y cómo cortarlo. */
    private fun solicitudEnElMotor(requestId: String, venta: VentaDelMotor) = MotorDelProceso.SolicitudViva(requestId, venta.solicitud.id) {
        val corte = pedirElCorte(venta) ?: return@SolicitudViva ResultadoDelCorte.SIN_CONFIRMAR
        corteDeLaTablet = CorteDeLaCajera(venta.solicitud.id.valor, corte) {} // antes de arrancarlo, como el de la cajera
        corte.start()
        corte.await() ?: ResultadoDelCorte.SIN_CONFIRMAR
    }

    /**
     * El final de [venta]. Hito 3: si la mandó la tablet y quedó en duda ([quedoEnDuda]), a la tablet le sale `timeout` en ese momento (el SERVIDOR
     * arranca sus 10 s y decide él) y la terminal no ofrece «Reintentar»: cobrarla otra vez aquí podría ser un segundo cargo.
     */
    private suspend fun pintarElFinalDe(venta: VentaDelMotor, final: FinalDelMotor) {
        val requestId = _socketRequestId?.takeIf { CobroRemotoDelPos.esCobroDelPos(_paymentSource) }
        val enDuda = requestId != null && final !is FinalDelMotor.Cobrado && final !is FinalDelMotor.Rechazado &&
            motorDelProceso?.let { quedoEnDuda(it.libreta(), venta.reloj.folio, it.alcance) } != false
        if (requestId != null && enDuda && !despedido) {
            Timber.w("🧾 [Motor] la venta de la tablet quedó en duda: decide el SERVIDOR | folio=…%s", venta.reloj.folio.valor.takeLast(4))
            socketManager.emitTerminalPaymentResult(requestId = requestId, status = "timeout", errorMessage = mensajeDelFinal(final))
            _socketRequestId = null
        }
        pintarFinalDelMotor(final, venta, enDuda)
    }

    /**
     * La tabla del punto 3 (v4): cada final por la salida de hoy. Todos menos «Cobrado» bajan la duda ANTES de pintar (si no, el
     * observador de estados la volvería a pedir); el cobro en curso lo sueltan «Reintentar» y «Cancelar», como hoy. «Cobrado»
     * reserva el registro antes de publicar.
     */
    private fun pintarFinalDelMotor(final: FinalDelMotor, venta: VentaDelMotor?, enDuda: Boolean = false) {
        if (despedido) return  // ronda 1 (C): con la pantalla muerta ni el estado ni el registro (lo hace la pasada de aprobados)
        if (final !is FinalDelMotor.Cobrado) authorizationUnresolved = false
        when (final) {
            is FinalDelMotor.Cobrado -> {
                val datos = final.datos
                authorizationApproved = true
                // Ronda 1 (A): la salida de hoy, con el importe que de verdad cobró el motor. Hito 3: su solicitud lleva la propina adentro y
                // `pintarCobroAprobado` la vuelve a sumar, así que aquí se le quita.
                val importe = venta?.solicitud?.importeCentavos
                    ?.let { java.math.BigDecimal.valueOf(it - convertToCents(getTipForFlow()).toLong(), 2).toPlainString() }
                pintarCobroAprobado(
                    importe = importe ?: getAmountForFlow(),
                    autorizacion = datos.autorizacion,
                    referencia = datos.referencia,
                    saleData = null,
                    entryMode = datos.tarjeta.entryMode,
                    operacion = datos.operacion,
                    aprobadoDelMotor = datos,
                )
            }
            is FinalDelMotor.Rechazado -> {
                negativeOutcomeEvidence = "PROCESSOR_DECLINED"
                pintarAutorizacionFallida(blumonDeclineMessage(authorization = null, description = final.leyenda, isRefund = false))
            }
            FinalDelMotor.NoSeCobro, is FinalDelMotor.NoSeCobroPor -> {
                negativeOutcomeEvidence = "PRE_AUTHORIZATION"
                // El lector colgado sólo lo suelta un proceso nuevo: reintentar aquí terminaría igual.
                val reiniciar = (final as? FinalDelMotor.NoSeCobroPor)?.causa == CausaDelNoSeCobro.REINICIAR
                _state.value = PaymentState.Error(
                    message = checkNotNull(mensajeDelFinal(final)),
                    context = createPaymentContext(),
                    canRetry = !reiniciar && !enDuda,
                    showRestartButton = reiniciar,
                )
            }
            is FinalDelMotor.NoSePudo -> _state.value = PaymentState.Error(
                message = checkNotNull(mensajeDelFinal(final)),
                context = createPaymentContext(),
                canRetry = false,
            )
        }
    }

    /** K13: la venta del motor de ESTE VM sigue viva: su reloj es del folio en memoria y su flujo corre. */
    private fun ventaDelMotorViva(): VentaDelMotor? = ventaDelMotor?.takeIf {
        it.reloj.folio.valor == sessionSnapshot.paymentAttemptId && flujoDelCobro?.isActive == true
    }

    /**
     * K13: «Cancelar» o «atrás» con la venta del motor viva sólo le piden el corte al motor, fuera del hilo principal y en el alcance
     * de la app. El final lo pinta el flujo; ronda 1 (D): si el corte sale limpio, la pantalla va a [salidaDeHoy]. Otro toque sobre
     * la misma venta no pide otro corte. `false` = no hay venta viva: lo de hoy.
     */
    private fun cortarLaVentaDelMotor(salidaDeHoy: () -> Unit): Boolean {
        val venta = ventaDelMotorViva() ?: return false
        val folio = venta.reloj.folio.valor
        if (corteDeLaCajera?.folio == folio) return true
        val corte = pedirElCorte(venta) ?: return false
        // El flujo de la venta sigue en IO en cuanto el motor la corta: el corte se anota ANTES de arrancarlo, o el flujo puede
        // no verlo y pintar «No se cobró» en lugar de regresar al monto.
        corteDeLaCajera = CorteDeLaCajera(folio, corte, salidaDeHoy)
        corte.start()
        return true
    }

    /** El corte de [venta] en el alcance de la app, fuera del hilo de la pantalla; arranca con `start()`. `null` = sin motor del proceso. */
    private fun pedirElCorte(venta: VentaDelMotor): Deferred<ResultadoDelCorte?>? =
        motorDelProceso?.alcance?.async(start = CoroutineStart.LAZY) { runCatching { venta.cobro.cortar() }.getOrNull() }

    /** Las dos salidas por la fila (la guarda y el `catch`): `salidaPorLaFilaDelMotor` con el MISMO reloj (K1) y el motor de esa venta. */
    private suspend fun salidaDeLaVentaDelMotor(venta: VentaDelMotor): FinalDelMotor {
        val delProceso = checkNotNull(motorDelProceso)
        return salidaPorLaFilaDelMotor(
            libreta = delProceso.libreta(),
            reloj = venta.reloj,
            flujoTerminado = false,
            tardias = venta.motor.resolucionesTardias,
            alcanceDeLaApp = delProceso.alcance,
            agendarPasada = ::agendarPasadaDeAprobados,
            relojMonotonico = { monotonicClockMs() },
            trabajoVivo = { venta.motor.trabajaEn(venta.solicitud.id) },
            cortar = { venta.cobro.cortarFolio(venta.solicitud) },
            limite = { venta.motor.limiteDelFolio(venta.solicitud.id) },
        )
    }

    /**
     * La guarda de `showUnresolvedAuthorization` (punto 4). Con la venta viva la pinta su flujo, y con su registro en curso, el registro.
     * D6: sin el reloj de ESE folio, «No se pudo preparar el cobro.».
     */
    private fun salirPorLaFilaDelMotor() {
        if (ventaDelMotorViva() != null || recordingInFlight || salidaDelMotor?.isActive == true) return
        val venta = ventaDelMotor?.takeIf { it.reloj.folio.valor == sessionSnapshot.paymentAttemptId }
        if (venta == null) {
            pintarFinalDelMotor(FinalDelMotor.NoSePudo(antesDelBanco = true), null)
            return
        }
        salidaDelMotor = viewModelScope.launch { pintarElFinalDe(venta, salidaDeLaVentaDelMotor(venta)) }
    }

    /**
     * r3-lector-B #1: una excepción en la rama del motor. Con el reloj de ESE folio ya se llamó a `cobrar`: sale por la fila con el
     * mismo reloj, como la guarda. Si no, la venta no empezó (sin fila: Task 16) y dice «No se pudo preparar el cobro.».
     */
    private suspend fun salirDelMotorTrasUnaExcepcion(folio: String) {
        val venta = ventaDelMotor?.takeIf { it.reloj.folio.valor == folio }
        if (venta != null) {
            pintarElFinalDe(venta, salidaDeLaVentaDelMotor(venta))
        } else {
            showPreparationError(folio, PaymentState.Error(TextosDelMotor.NO_SE_PUDO_PREPARAR, context = createPaymentContext(), canRetry = false))
        }
    }

    internal data class AuthorizationResult(
        val response: SaleIccResponse?,
        val userFriendlyError: String?,
        // True when a contactless failure is actually the card asking to be inserted (chip),
        // i.e. Momentum code "1A / INSERTE TARJETA" — prompt chip insertion, not a hard decline.
        val requiresChipInsertion: Boolean = false,
        /** 🛑 El POS canceló este cobro y la pantalla YA quedó puesta: quien llama no la sobreescribe. */
        val canceladoPorElPos: Boolean = false,
    )

    @VisibleForTesting
    internal suspend fun performOnlineAuthorization(
        amount: String,
        track2: String,
        cardHolderName: String,
        emvTagList: String,
        isContactless: Boolean = false
    ): AuthorizationResult {
        // 🔒 OPEN the money window: from here on an authorization can reach the host, so a
        // POS socket-cancel must be refused (it would destroy the coroutine that receives the
        // bank response → charge approved with nobody recording it). Closed by the init-block
        // collector on the next RESOLVED state (which is only reached AFTER recording), and
        // by onCleared() as a backstop.
        authorizationReturned = false
        paymentStateHolder.setCharging(true)
        // 📒 [Libreta] Barrier: AUTORIZANDO is committed BEFORE the SDK may fire (spec §4.4).
        val durableAttemptId = sessionSnapshot.paymentAttemptId
        val currentMerchantAccount = _currentMerchant.value
        val posIdToUse = currentMerchantAccount?.posId
        if (posIdToUse == null) {
            // No SDK call is possible, but a request proof also requires the durable row to agree.
            val discarded = durableAttemptId != null &&
                paymentAttemptLedger.markDiscardedBeforeCharge(durableAttemptId, "missing_pos_id")
            negativeOutcomeEvidence = if (discarded) "PRE_AUTHORIZATION" else null
            authorizationUnresolved = !discarded
            financialOperationStarted = !discarded
            paymentStateHolder.marcarResultadoALaVista(pantallaDeCobro, true) // D20: su error se ve antes de cualquier PIN
            paymentStateHolder.setCharging(!discarded)
            return AuthorizationResult(null, "Error de configuración del merchant. Selecciona un merchant antes de procesar el pago.")
        }

        negativeOutcomeEvidence = null
        financialOperationStarted = true
        authorizationUnresolved = true // Includes the suspendable durable barrier; cancel cannot race it.
        if (durableAttemptId == null || !paymentAttemptLedger.markAuthorizing(durableAttemptId)) {
            authorizationUnresolved = false
            paymentStateHolder.marcarResultadoALaVista(pantallaDeCobro, true) // D20 (Codex r5 #5): su error se ve antes del PIN
            paymentStateHolder.setCharging(false)
            // 🛑 La barrera pudo fallar porque el POS canceló (su CAS descartó la fila en la misma
            // transacción). La pantalla ya queda puesta por la traducción; quien llama no la pisa.
            if (traducirCercaDeSolicitud()) {
                // La traducción ya puso su pantalla (y quien llama no la pisa): la marca sigue a ESA pantalla.
                paymentStateHolder.marcarResultadoALaVista(pantallaDeCobro, esResultadoALaVista(_state.value))
                return AuthorizationResult(null, CobroRemotoDelPos.CANCELADO_POR_EL_POS, canceladoPorElPos = true)
            }
            return AuthorizationResult(null, "No se pudo guardar el intento. No se inició el cobro.")
        }
        authorizationUnresolved = true
        // 🔴 Fase ONLINE_AUTH: el ÚNICO tramo que sale a la red y al banco. Se marca
        // sobre la ventana de dinero entera (no sólo sobre saleIcc/saleCtls) para que
        // incluya la espera de conectividad y el reintento. NO impone timeout: el
        // observador sólo describe.
        paymentPhaseTracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)
        // 🔴 OBSERVADOR, NO TIMEOUT. Corre en paralelo y sólo publica avisos de
        // UI. Jamás cancela la autorización: si el procesador aprobó y
        // abandonáramos, habría dinero movido que la app no conoce.
        val watchdogJob = viewModelScope.launch {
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
                if (level != AuthWatchdogLevel.NONE) publishWatchdogLevel(level)
            }
        }
        // 📊 Task 6 — real wall-clock start (NOT the watchdog's virtual/test-driven `elapsed`
        // accumulator above) + the outcome code set by whichever branch below resolves.
        // Recorded fire-and-forget in the `finally` — never affects the charge.
        val authAttemptStartedAtMs = System.currentTimeMillis()
        var authAttemptOutcomeCode: String? = null
        return try {
        try {
            // ⚠️ This posId is NEVER sent anywhere. `SaleIccParams`/`SaleCtlsParams` have no posId
            // field — the SDK injects the one it reads from its own Init table
            // (`InitData.getPosId()`), written by InitializationManager. So the EFFECTIVE
            // affiliation is whatever that table holds, not what we read here.
            // This guard only asserts the merchant selection is complete: a merchant without a
            // posId means its config never loaded, so nothing about the SDK's state can be
            // trusted → refuse rather than charge blind.
            Timber.i(
                "💳 [Payment] Merchant seleccionado: ${currentMerchantAccount.displayName} " +
                    "(serial=${currentMerchantAccount.serialNumber}, posId configurado=$posIdToUse — " +
                    "el SDK usa el posId de su tabla Init, no éste)"
            )

            val saleType = if (isContactless) "SaleCtls (CONTACTLESS)" else "SaleIcc (CHIP)"
            val selectedMsiMonths = sessionSnapshot.selectedMsiMonths
            Timber.i("🌐 [$saleType] Sending online authorization to Momentum...")
            Timber.i("💳 [MSI] Sending $saleType with msi=${selectedMsiMonths ?: "DIRECT"}")
            Timber.d("   Amount: $amount")
            Timber.d("   Track2: presente (length: ${track2.length})") // D64: nunca el número de tarjeta
            Timber.d("   Cardholder: $cardHolderName")
            Timber.d("   EMV Tags: ${emvTagList.take(50)}...")

            // ⚠️ CRITICAL FIX: ALWAYS use CipherType.DUKPT (even in SANDBOX)
            // REASON: SaleIccUseCase has a bug where CipherType.KUSHKY throws NotImplementedError
            val cipherType = CipherType.DUKPT  // ✅ ALWAYS DUKPT (NEVER KUSHKY due to SDK bug)

            // ⭐ CRITICAL: Use SaleCtlsUseCase for contactless, SaleIccUseCase for chip
            // SaleIccUseCase sigue fijando entryMode = EntryMode.CHIP internamente.
            // SaleCtlsUseCase YA NO lo fija desde lib_services 1.6.1.2: ahora lo lee del
            // parámetro, y no tiene respaldo — hay que pasarlo explícito (abajo).
            // Using the wrong one causes Blumon's platform to misidentify the entry mode
            var saleResponse: SaleIccResponse? = null
            var saleFailure: Any? = null

            if (isContactless) {
                Timber.i("📡 Using SaleCtlsUseCase (entryMode=CONTACTLESS)")
                val ctlsParams = SaleCtlsParams(
                    idMembership = "",
                    amount = amount,
                    currency = "484",  // MXN (ISO 4217)
                    track2 = track2,
                    cardHolderName = cardHolderName,
                    authenticationCard = AuthenticationCard.SIGNATURE,
                    emvTagList = emvTagList,
                    cipherType = cipherType,
                    msi = selectedMsiMonths,
                    // 🔴 VACÍO A PROPÓSITO — no es un olvido. lib_services 1.6.1.2 hace
                    // `params.reference.ifEmpty { SimpleDateFormat("yyyyMMddHHmmss")… }`,
                    // que es EXACTAMENTE lo que generaba la librería anterior por su cuenta.
                    // Mandar un valor inventado cambiaría la referencia que Blumon registra
                    // para la transacción. Guardado por BlumonSaleReferenceTest; detalle en
                    // la memoria `blumon-1612-reference-vacio`.
                    reference = "",
                    // La librería vieja lo fijaba aquí dentro; la 1.6.1.2 lo exige y no
                    // tiene respaldo (es un enum, no puede caer a "vacío").
                    entryMode = EntryMode.CONTACTLESS
                )
                authorizationApproved = false
                authorizationUnresolved = true
                val ctlsResult = saleCtlsUseCase.run(ctlsParams)
                if (ctlsResult.isLeft) {
                    saleFailure = ctlsResult.leftValue()
                } else {
                    val r = ctlsResult.rightValue()
                    // Convert SaleCtlsResponse → SaleIccResponse (identical structure: operation + saleData)
                    saleResponse = SaleIccResponse(r.operation, r.saleData)
                }
            } else {
                Timber.i("💳 Using SaleIccUseCase (entryMode=CHIP)")
                val iccParams = SaleIccParams(
                    idMembership = "",
                    amount = amount,
                    currency = "484",  // MXN (ISO 4217)
                    track2 = track2,
                    cardHolderName = cardHolderName,
                    authenticationCard = AuthenticationCard.SIGNATURE,
                    emvTagList = emvTagList,
                    cipherType = cipherType,
                    msi = selectedMsiMonths,
                    // 🔴 VACÍO A PROPÓSITO — no es un olvido. lib_services 1.6.1.2 hace
                    // `params.reference.ifEmpty { SimpleDateFormat("yyyyMMddHHmmss")… }`,
                    // que es EXACTAMENTE lo que generaba la librería anterior por su cuenta.
                    // Mandar un valor inventado cambiaría la referencia que Blumon registra
                    // para la transacción. Guardado por BlumonSaleReferenceTest; detalle en
                    // la memoria `blumon-1612-reference-vacio`.
                    reference = ""
                )
                authorizationApproved = false
                authorizationUnresolved = true
                val iccResult = saleIccUseCase.run(iccParams)
                if (iccResult.isLeft) {
                    saleFailure = iccResult.leftValue()
                } else {
                    saleResponse = iccResult.rightValue()
                }
            }

            // Handle failure or success
            when {
                saleFailure != null -> {
                    // Handle failure - Translate SDK error to user-friendly message
                    val failure = saleFailure
                    // 📊 Task 6 — short code only (class name), NEVER the description string
                    // extracted below (that can carry amount/reference from the Blumon response).
                    authAttemptOutcomeCode = failure.javaClass.simpleName

                    // 🔬 SDK STALENESS TELEMETRY (read-only, no control-flow change)
                    // **MUST run BEFORE Timber.e** so the keys are attached to the non-fatal
                    // that CrashReportingTree records from the Timber.e call below.
                    runCatching {
                        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.recordSdkStalenessSnapshot(
                            failureClass = failure.javaClass.simpleName,
                            initFlagInMemory = initializationManager.isInitialized.value,
                            lastInitTimestampMs = secureStorage.getLastBlumonInitTimestamp(),
                            lastInitPosId = secureStorage.getLastBlumonInitPosId(),
                            currentMerchantPosId = currentMerchantAccount?.posId,
                            lastInitSerial = secureStorage.getLastBlumonInitSerial(),
                            currentSerial = com.jaac.avoqado_tpv.core.domain.TerminalConfig.serialNumber,
                            merchantIsFallback = runCatching { merchantRepository.isUsingFallback() }.getOrDefault(false),
                            processUptimeMs = android.os.SystemClock.elapsedRealtime(),
                            blumonEnv = com.jaac.avoqado_tpv.BuildConfig.BLUMON_ENV,
                            // 🔑 La ÚNICA señal autoritativa: el posId real de la tabla Init del SDK.
                            // Sin esto el snapshot compara dos creencias de la app y puede decir
                            // merchantMismatch=false mientras el SDK cobra a otro comercio.
                            effectivePosId = initializationManager.readEffectivePosId(),
                        )
                    }

                    Timber.e("❌ [$saleType] Failed: $failure")

                    // Extract error message from SDK failure object
                    val errorString = failure.toString()

                    // ⭐ NEW: Try to extract error description from Blumon response
                    var specificErrorDescription: String? = null
                    // D15: el cuerpo completo, no sólo `description`: el token vencido llega como `invalid_token` en otro campo.
                    val cuerpoDelFallo = StringBuilder()
                    try {
                        // Use reflection to access failure object's fields
                        val failureClass = failure.javaClass
                        Timber.d("🔍 [Error Parsing] Failure class: ${failureClass.name}")

                        // Try to find error-related fields
                        failureClass.declaredFields.forEach { field ->
                            try {
                                field.isAccessible = true
                                val value = field.get(failure)
                                if (value != null) {
                                    Timber.d("   • ${field.name}: $value")

                                    // Check if this field contains MomentumDataFailure object
                                    val valueStr = value.toString()
                                    cuerpoDelFallo.append(valueStr).append(' ')

                                    // Strategy 1: Extract from Kotlin object toString() format
                                    // Pattern: "description=TARJETA INVALIDA"
                                    if (valueStr.contains("description=", ignoreCase = true)) {
                                        val kotlinPattern = """description=([^,)]+)""".toRegex()
                                        val match = kotlinPattern.find(valueStr)
                                        if (match != null) {
                                            specificErrorDescription = match.groupValues[1].trim()
                                            Timber.i("✅ [Error Parsing] Extracted description from Kotlin object: $specificErrorDescription")
                                        }
                                    }

                                    // Strategy 2: Extract from JSON format (fallback)
                                    // Pattern: "description":"TARJETA INVALIDA"
                                    if (specificErrorDescription == null &&
                                        (valueStr.contains("\"description\":", ignoreCase = true) ||
                                         valueStr.contains("\"error\":", ignoreCase = true))) {

                                        val jsonPattern = """"description"\s*:\s*"([^"]+)"""".toRegex()
                                        val match = jsonPattern.find(valueStr)
                                        if (match != null) {
                                            specificErrorDescription = match.groupValues[1]
                                            Timber.i("✅ [Error Parsing] Extracted description from JSON: $specificErrorDescription")
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                // Ignore fields we can't access
                            }
                        }
                    } catch (e: Exception) {
                        Timber.w(e, "⚠️ [Error Parsing] Failed to parse error details from failure object")
                    }

                    // 👁️ SOLO OBSERVA — el MOTIVO real del fallo, a nuestra base y a Crashlytics.
                    //
                    // Por qué existe: el `Timber.e` de arriba escribe `failure.toString()`, y estas
                    // clases del SDK no lo sobreescriben, así que lo que queda guardado es
                    // `SaleIccFailure$MomentumFailure@75c4246` — el hash de identidad del objeto,
                    // que no dice absolutamente nada.
                    //
                    // El problema medido (Doña Simona, 25-jul): 12 fallos de autorización guardados
                    // en Crashlytics, todos con `blumon_sdk_status=READY`, chip leído y red sana
                    // (~1s de latencia) — y ninguno se puede leer, porque `MomentumFailure` es la
                    // MISMA clase para "FONDOS INSUFICIENTES" (el banco dijo que no, terminal sana)
                    // que para un fallo de estado del SDK. Sin el cuerpo, son indistinguibles.
                    //
                    // La descripción ya se extrae aquí arriba por reflexión; sólo faltaba mandarla.
                    // D26: el código y el httpCode de Momentum deciden si es rechazo o duda (`blumonRechazoDefinitivo`).
                    val (codigoDelHost, httpDelHost) = blumonCodigoYHttp(failure)
                    observability.logWarning(
                        tag = TAG_PAYMENT_TRACE,
                        message = "Autorización rechazada: ${specificErrorDescription ?: "motivo no extraído"}",
                        metadata = mapOf(
                            "saleType" to saleType,
                            "failureClass" to failure.javaClass.name,
                            "descripcion" to specificErrorDescription,
                            "attemptId" to sessionSnapshot.paymentAttemptId,
                            "codigo" to codigoDelHost,
                            "httpCode" to httpDelHost,
                        ),
                    )


                    // Translate SDK errors to user-friendly Spanish messages
                    // 💸 Use "Reembolso" for refund mode, "Pago" for sales
                    val isRefund = sessionSnapshot.mode == PaymentMode.REFUND
                    val rejectedPrefix = if (isRefund) "Reembolso rechazado" else "Pago rechazado"
                    val userMessage = when {
                        // ⭐ NEW: Use specific error description if available
                        specificErrorDescription != null -> {
                            "$rejectedPrefix:\n\n$specificErrorDescription\n\n" +
                            "Por favor, solicita otra forma de pago."
                        }
                        errorString.contains("AMOUNT' must be greater than", ignoreCase = true) -> {
                            "El monto del pago debe ser mayor a $0.00\n\n" +
                            "Por favor, verifica el monto e intenta nuevamente."
                        }
                        errorString.contains("RQ_002", ignoreCase = true) -> {
                            "Error en validación de datos.\n\n" +
                            "Verifica el monto del pago e intenta nuevamente."
                        }
                        errorString.contains("401", ignoreCase = true) ||
                        errorString.contains("Unauthorized", ignoreCase = true) -> {
                            "Error de autenticación con el banco.\n\n" +
                            "Verifica la configuración de la terminal."
                        }
                        errorString.contains("timeout", ignoreCase = true) -> {
                            "Tiempo de espera agotado.\n\n" +
                            "Verifica tu conexión a internet e intenta nuevamente."
                        }
                        errorString.contains("network", ignoreCase = true) -> {
                            "Error de conexión.\n\n" +
                            "Verifica tu conexión a internet e intenta nuevamente."
                        }
                        errorString.contains("declined", ignoreCase = true) ||
                        errorString.contains("rechazado", ignoreCase = true) -> {
                            "$rejectedPrefix por el banco.\n\n" +
                            "Solicita otra forma de pago."
                        }
                        else -> {
                            // Always include raw Blumon error so it's never swallowed
                            Timber.e("⚠️ [SaleIcc] Unrecognized error — showing raw: $errorString")
                            "$rejectedPrefix.\n\n$errorString"
                        }
                    }

                    // Rule #3 (card-present): a contactless "1A / INSERTE TARJETA" is NOT a real
                    // decline — the card is asking to be inserted (chip), e.g. amount over the
                    // contactless limit or issuer-forced chip. Signal the caller to prompt chip
                    // insertion + retry instead of a hard decline. Match both the parsed
                    // description and the raw Momentum codeResponse.
                    // El código del banco se lee del OBJETO del SDK (`momentumFailure`), no de `errorString`:
                    // ahí nunca viene y todo rechazo del emisor quedaba "desconocido" (ver blumonIssuerCode).
                    val issuerCode = blumonIssuerCode(failure)
                    // D15 (3-nov): con el SDK en mal estado (token vencido) cada intento salía rechazado hasta reiniciar la app. Se deja
                    // marcado el lector y el SIGUIENTE intento —que pide el cajero— lo reinicializa. 🔴 Nunca se reintenta el cobro solo.
                    // Con código del emisor es una declinación normal del banco (un «NO AUTORIZADO» con code=57), no el SDK (Codex r1 #2).
                    if (issuerCode == null &&
                        com.jaac.avoqado_tpv.features.payment.data.SdkFailureClassifier.isSdkStateFailure("$specificErrorDescription $cuerpoDelFallo")
                    ) {
                        initializationManager.marcarLectorParaReparar(specificErrorDescription ?: failure.javaClass.simpleName)
                    }
                    val requiresChipInsertion = isContactless && (
                        (specificErrorDescription?.contains("INSERTE TARJETA", ignoreCase = true) == true) ||
                            issuerCode == "1A"
                    )

                    // Only an explicit issuer/EMV refusal resolves this authorization.
                    val definitive = blumonRechazoDefinitivo(failure, isContactless)
                    if (definitive) {
                        negativeOutcomeEvidence = "PROCESSOR_DECLINED"
                        authorizationUnresolved = false
                        sessionSnapshot.paymentAttemptId?.let {
                            paymentAttemptLedger.markHostResponded(it, false, null, null, null)
                        }
                    } else {
                        // Lo que contestó Blumon viaja con el intento: sin esto la pantalla sólo podía decir
                        // «estamos confirmando» aunque Blumon hubiera dicho «NO AUTORIZADO» (PAX de pruebas, 24-sep).
                        sessionSnapshot.paymentAttemptId?.let {
                            paymentAttemptLedger.markIndeterminate(it, blumonMotivoSinVeredicto(failure, specificErrorDescription))
                        }
                        showUnresolvedAuthorization()
                    }
                    // 🔒 B1: SaleIcc/SaleCtls REGRESÓ (con rechazo o sin veredicto) y quien llama ya no vuelve al SDK con
                    // este intento (ni cierre EMV ni otra llamada): aquí termina su interacción con el SDK.
                    marcarFinDelSdk(durableAttemptId)
                    AuthorizationResult(
                        response = null,
                        userFriendlyError = if (definitive) userMessage else
                            "Estamos confirmando el cobro. No vuelvas a pasar la tarjeta.",
                        requiresChipInsertion = requiresChipInsertion
                    )
                }
                saleResponse != null -> {
                    // Handle success
                    val response = saleResponse
                    Timber.i("✅ [$saleType] Success!")
                    Timber.i("   Operation: ${response.operation}")
                    Timber.i("   Auth: ${response.saleData.authorization}")
                    Timber.i("   Reference: ${response.saleData.reference}")

                    // ⭐ DETAILED LOGGING: Full Blumon response structure
                    Timber.d("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
                    Timber.d("📋 [BLUMON RESPONSE] Full SaleIccResponse structure:")
                    Timber.d("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
                    try {
                        Timber.d("🔹 operation: ${response.operation}")
                        Timber.d("🔹 saleData.authorization: ${response.saleData.authorization}")
                        Timber.d("🔹 saleData.reference: ${response.saleData.reference}")
                        Timber.d("🔹 saleData.emvResponseCode: ${response.saleData.emvResponseCode}")
                        Timber.d("🔹 saleData.arpc: ${response.saleData.arpc}")
                        Timber.d("🔹 saleData.script: ${response.saleData.script}")

                        // Try to access fields that might exist via reflection
                        val saleDataClass = response.saleData::class.java
                        Timber.d("🔍 SaleData class: ${saleDataClass.simpleName}")
                        Timber.d("🔍 SaleData fields:")
                        saleDataClass.declaredFields.forEach { field ->
                            try {
                                field.isAccessible = true
                                val value = field.get(response.saleData)
                                if (value != null) {
                                    Timber.d("   • ${field.name}: $value (${value.javaClass.simpleName})")
                                }
                            } catch (e: Exception) {
                                // Ignore fields we can't access
                            }
                        }
                    } catch (e: Exception) {
                        Timber.w(e, "Could not extract full response structure")
                    }
                    Timber.d("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")

                    // 🛑 DECLINE GUARD (2026-06-29): Momentum returns ISSUER declines (e.g. "PAGO NO
                    // PERMITIDO EMISOR") as a NON-null response with authorization BLANK + description
                    // set (error=null). The caller only checks `response == null`, so without this the
                    // flow proceeds to CompleteEmvTrans and HANGS ("se queda pasmada"). Verified in prod
                    // (2026-06-29): 2850/2850 real Blumon approvals have a non-blank authorization, so
                    // blank authorization == declined (no false declines). Route through the existing
                    // (already-tested) `response == null` decline path so the merchant sees the reason.
                    val declineMessage = blumonDeclineMessage(
                        authorization = response.saleData.authorization,
                        description = response.saleData.description,
                        isRefund = sessionSnapshot.mode == PaymentMode.REFUND,
                    )
                    // Una respuesta sin código ni motivo no es un rechazo: está incompleta.
                    if (declineMessage != null && !blumonRespuestaEsRechazo(response.saleData.emvResponseCode, response.saleData.description)) {
                        sessionSnapshot.paymentAttemptId?.let {
                            paymentAttemptLedger.markIndeterminate(it, "IncompleteHostResponse")
                        }
                        // 🔒 B1: el SDK regresó con una respuesta incompleta y no se sigue al cierre EMV.
                        marcarFinDelSdk(durableAttemptId)
                        showUnresolvedAuthorization()
                        return AuthorizationResult(response = null, userFriendlyError = "Estamos confirmando el cobro. No vuelvas a pasar la tarjeta.")
                    }
                    // 📒 [Libreta] The instant the host answered — BEFORE EMV completion and
                    // BEFORE publishing Success. This closes the Mindform window: from here on,
                    // a process death leaves an operationId on disk to reconcile against.
                    sessionSnapshot.paymentAttemptId?.let { attemptIdForLedger ->
                        paymentAttemptLedger.markHostResponded(
                            attemptId = attemptIdForLedger,
                            approved = declineMessage == null,
                            operationId = response.operation,
                            referenceNumber = response.saleData.reference,
                            authCode = response.saleData.authorization
                        )
                    }
                    authorizationApproved = declineMessage == null
                    // 📊 Task 6 — short outcome code only, no description strings (those can
                    // carry amount/reference — see the entity's KDoc for the exact invariant).
                    authAttemptOutcomeCode = if (declineMessage != null) "DECLINED" else "SUCCESS"
                    if (declineMessage != null) {
                        negativeOutcomeEvidence = "PROCESSOR_DECLINED"
                        authorizationUnresolved = false
                        Timber.w("❌ [$saleType] Issuer DECLINE (authorization blank) — emv=${response.saleData.emvResponseCode} desc='${response.saleData.description}'")
                        // 🔒 B1: rechazo del emisor — quien llama no sigue al cierre EMV: termina la interacción con el SDK.
                        marcarFinDelSdk(durableAttemptId)
                        AuthorizationResult(response = null, userFriendlyError = declineMessage)
                    } else {
                        // 🔒 B1: en CONTACTLESS la autorización es la última llamada al SDK (no hay cierre EMV). En CHIP no:
                        // falta `CompleteEmvTrans`, y lo marca quien lo llama cuando regresa (nunca aquí).
                        if (isContactless) marcarFinDelSdk(durableAttemptId)
                        AuthorizationResult(response = response, userFriendlyError = null)
                    }
                }
                else -> {
                    Timber.e("❌ [$saleType] Unexpected state: both response and failure are null")
                    authAttemptOutcomeCode = "ERROR_UNEXPECTED_STATE"
                    // 🔒 B1: el SDK sí regresó (vacío) y quien llama no vuelve a él. La fila sigue AUTORIZANDO: cuenta como viva igual.
                    marcarFinDelSdk(durableAttemptId)
                    AuthorizationResult(response = null, userFriendlyError = "Error inesperado procesando el pago.")
                }
            }

        } catch (e: Exception) {
            // 🔬 SDK STALENESS TELEMETRY — keys must be set BEFORE Timber.e fires recordException
            runCatching {
                val currentMerchantAccount = _currentMerchant.value
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.recordSdkStalenessSnapshot(
                    failureClass = "EXCEPTION:" + (e.javaClass.simpleName ?: "Unknown"),
                    initFlagInMemory = initializationManager.isInitialized.value,
                    lastInitTimestampMs = secureStorage.getLastBlumonInitTimestamp(),
                    lastInitPosId = secureStorage.getLastBlumonInitPosId(),
                    currentMerchantPosId = currentMerchantAccount?.posId,
                    lastInitSerial = secureStorage.getLastBlumonInitSerial(),
                    currentSerial = com.jaac.avoqado_tpv.core.domain.TerminalConfig.serialNumber,
                    merchantIsFallback = runCatching { merchantRepository.isUsingFallback() }.getOrDefault(false),
                    processUptimeMs = android.os.SystemClock.elapsedRealtime(),
                    blumonEnv = com.jaac.avoqado_tpv.BuildConfig.BLUMON_ENV,
                    // 🔑 Señal autoritativa — ver el otro call site.
                    effectivePosId = initializationManager.readEffectivePosId(),
                )
            }

            Timber.e(e, "❌ [Sale] Exception in online authorization")
            // 📊 Task 6 — exception class name only, never e.message (can carry a raw Blumon
            // error string with amount/reference embedded, same rationale as the SDK failure branch).
            authAttemptOutcomeCode = "EXCEPTION_" + e.javaClass.simpleName

            if (authorizationUnresolved) {
                sessionSnapshot.paymentAttemptId?.let { paymentAttemptLedger.markIndeterminate(it, e.javaClass.simpleName) }
                showUnresolvedAuthorization()
            }
            AuthorizationResult(
                response = null,
                userFriendlyError = if (authorizationUnresolved)
                    "Estamos confirmando el cobro. No vuelvas a pasar la tarjeta."
                else "No se pudo iniciar el cobro."
            )
        }
        } finally {
            // Finishing a cancelled coroutine is not proof that the native SDK stopped charging.
            authorizationReturned = authAttemptOutcomeCode?.endsWith("CancellationException") == false &&
                kotlinx.coroutines.currentCoroutineContext().isActive
            if (authorizationUnresolved && !authorizationApproved && authorizationReturned) showUnresolvedAuthorization()
            // Cubre éxito, declinación, error y cancelación. Un observador que
            // no se apaga es una fuga que sigue escalando avisos sobre una
            // pantalla que ya cambió.
            watchdogJob.cancel()
            publishWatchdogLevel(AuthWatchdogLevel.NONE)
            // Cierra la fase pase lo que pase. `authAttemptOutcomeCode` nulo aquí sólo
            // ocurre si la corrutina murió antes de resolver (cancelación o excepción):
            // eso NO es un desenlace del banco, por eso CANCELLED y no FAILED.
            paymentPhaseTracker.exitPhase(
                PaymentSdkPhase.ONLINE_AUTH,
                if (authAttemptOutcomeCode != null) PhaseOutcome.OK else PhaseOutcome.CANCELLED,
            )
            // 📊 Task 6 — fire-and-forget local telemetry. authAttemptOutcomeCode is always
            // non-null by this point (every branch above sets it before producing its
            // AuthorizationResult); the null check is defensive only. A telemetry failure
            // here must NEVER affect the charge — record() itself never throws, but this
            // still isolates the call from the cleanup above.
            authAttemptOutcomeCode?.let { code ->
                runCatching {
                    authAttemptTelemetryStore.record(
                        code = code,
                        durationMs = System.currentTimeMillis() - authAttemptStartedAtMs,
                        rail = "BLUMON"
                    )
                }
            }
        }
    }

    /**
     * Aplica el aviso del vigilante de autorización al estado de espera actual, si sigue
     * vigente. No-op si `_state` ya avanzó a otra cosa (éxito, error, cancelación) — evita
     * pintar un aviso sobre una pantalla que el usuario ya dejó atrás.
     */
    private fun publishWatchdogLevel(level: AuthWatchdogLevel) {
        val current = _state.value
        if (current is PaymentState.Processing) {
            _state.value = current.copy(watchdogLevel = level)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════════════════════
    // 💸 REFUND AUTHORIZATION - Uses CancelIccUseCase (NOT ReverseIcc!)
    // CancelIcc accepts operationID for completed transactions, ReverseIcc reads from pending table
    // ═══════════════════════════════════════════════════════════════════════════════════════════

    /**
     * Result class for refund authorization (CancelIcc)
     * Note: CancelData has 'reference' field (no 'authorization' like SaleData)
     */
    private data class RefundAuthorizationResult(
        val response: CancelIccResponse?,
        val userFriendlyError: String?
    )

    /**
     * 💸 Perform REFUND authorization with Momentum platform using CancelIccUseCase
     *
     * ⚠️ CRITICAL: Why CancelIcc instead of ReverseIcc?
     * - ReverseIcc is designed for PENDING transactions (gets reference from SDK's internal pending table)
     * - CancelIcc accepts operationID parameter for COMPLETED transactions
     * - operationID = the original payment's referenceNumber from Blumon SaleData
     * - Without the correct operationID, Blumon rejects with "NO AUTORIZADO"
     *
     * This ensures:
     * 1. Blumon registers the transaction as a REFUND (not a sale)
     * 2. Money is returned TO the customer (not charged)
     * 3. Correct ticket type ("Ticket de Devolución" vs "Ticket de Venta")
     *
     * @param amount Amount to refund (positive value)
     * @param track2 Track2 data from the card
     * @param cardHolderName Cardholder name from chip
     * @param emvTagList EMV tags in TLV format
     * @param originalOperationNumber CRITICAL: Blumon operation number for CancelIcc (small int from webhook)
     * @return RefundAuthorizationResult with response or error message
     */
    private suspend fun performRefundAuthorization(
        amount: String,
        track2: String,
        cardHolderName: String,
        emvTagList: String,
        originalOperationNumber: Int
    ): RefundAuthorizationResult {
        // 🔒 OPEN the money window — a refund moves money too (see performOnlineAuthorization).
        paymentStateHolder.setCharging(true)
        return try {
            // ⚠️ This posId is NEVER sent anywhere. `ValidateCancelParams` has ONE field
            // (`operation`) and `CancelIccParams` has no posId either — the SDK injects the one
            // it reads from its own Init table (`InitData.getPosId()`). This guard only asserts
            // the merchant selection is complete: no posId ⇒ config never loaded ⇒ refuse.
            val currentMerchantAccount = _currentMerchant.value
            val posIdToUse = currentMerchantAccount?.posId

            if (posIdToUse == null) {
                Timber.e("❌ [Refund] Merchant sin posId configurado - current merchant: ${currentMerchantAccount?.displayName ?: "null"}")
                return RefundAuthorizationResult(
                    response = null,
                    userFriendlyError = "Error de configuración del merchant.\n\n" +
                        "Por favor, elige un merchant antes de procesar el reembolso."
                )
            }

            // ═══════════════════════════════════════════════════════════════════════════
            // DIAGNÓSTICO DE AFILIACIÓN REAL (leer esto antes de creerle a cualquier log)
            // ═══════════════════════════════════════════════════════════════════════════
            // Como ningún parámetro lleva posId, la ÚNICA forma de saber a qué afiliación pegó
            // de verdad un reembolso es leer la tabla Init del SDK — que es lo que hace
            // readEffectivePosId(). Este es el ÚLTIMO punto con evidencia autoritativa antes de
            // que el dinero se mueva, así que un MISMATCH aquí CORTA el reembolso (fail-closed).
            //
            // ⚠️ NO degradar esto a "observabilidad pura" argumentando que el guard de startRefund
            // ya cortó: entre aquel guard y esta línea corre awaitInitialization(), que puede
            // re-inicializar el SDK con OTRO posId. Un MISMATCH aquí es exactamente el caso en que
            // ese guard falló — que es cuando más importa cortar, no cuando menos.
            //
            // Asimetría deliberada con isMerchantEffectivelyActive (allá "desconocido" ⇒ desalineado,
            // acá "NO VERIFICABLE" ⇒ se procede): allá un desconocido cuesta un re-init de 3-5s y es
            // recuperable; acá bloquearía TODO reembolso cada vez que falle la lectura de la tabla
            // Init — y no tenemos ni un dato de fierro sobre con qué frecuencia devuelve null.
            // Revisar esta decisión en cuanto haya QA en dispositivo.
            val effectivePosId = initializationManager.readEffectivePosId()
            val activeSerial = com.jaac.avoqado_tpv.core.domain.TerminalConfig.serialNumber
            val posIdDiagnostic = "posId efectivo (SDK Init) = ${effectivePosId ?: "desconocido"} | " +
                "esperado (merchant '${currentMerchantAccount.displayName}') = $posIdToUse | " +
                "serial activo = $activeSerial"
            val posIdVerdict = when {
                effectivePosId == null -> "NO VERIFICABLE"
                effectivePosId == posIdToUse -> "MATCH"
                else -> "MISMATCH"
            }
            when (posIdVerdict) {
                "MATCH" -> Timber.i("🔍 [Refund] $posIdDiagnostic | MATCH")
                "NO VERIFICABLE" -> Timber.w(
                    "🔍 [Refund] $posIdDiagnostic | ⚠️ NO VERIFICABLE (no se pudo leer la tabla Init del SDK)"
                )
                else -> Timber.e(
                    "🚨 [Refund] $posIdDiagnostic | ❌ MISMATCH — el reembolso NO va a pegar a la " +
                        "afiliación esperada; el dinero sale de otro comercio. ABORTADO."
                )
            }
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                "Refund posId check [$posIdVerdict]: $posIdDiagnostic"
            )

            // 🔒 FAIL-CLOSED: probado que el SDK pegaría a otra afiliación ⇒ no se reembolsa.
            // La tarjeta ya se leyó, así que el cajero tiene que reintentar — es el precio correcto:
            // la alternativa es sacar el dinero del comercio equivocado en silencio.
            if (posIdVerdict == "MISMATCH") {
                return RefundAuthorizationResult(
                    response = null,
                    userFriendlyError = "No se pudo reembolsar: la terminal está configurada con otra " +
                        "cuenta de cobro (esperada: ${currentMerchantAccount.displayName}).\n\n" +
                        "El reembolso debe salir de la misma cuenta del pago original. " +
                        "Vuelve a intentar; si persiste, avísale a soporte."
                )
            }

            // ═══════════════════════════════════════════════════════════════════════════
            // PASO 0: ValidateCancel preflight (Blumon SDK contract)
            // ═══════════════════════════════════════════════════════════════════════════
            // Blumon backend rejects /retail/present/cancel/{operationID} with TX_024
            // ("TIEMPO EXCEDIDO PARA REALIZAR CANCELACIÓN"). The closed-source SDK bytecode
            // shows a validate→cancel handshake, which is why this preflight exists.
            //
            // ⚠️ CAUSA RAÍZ DESCONOCIDA (2026-07-15). Este preflight NO resolvió el TX_024:
            // con el preflight ya implementado el error SIGUE saliendo, tanto a los 28 segundos
            // como a los 2.5 minutos de la venta original → el tiempo tampoco es la causa
            // (falla igual en ambos extremos). Ningún reembolso Blumon se ha verificado exitoso,
            // ni en sandbox ni en producción. Pendiente de respuesta de Blumon; no sustituir
            // esto por otra teoría sin evidencia.
            Timber.i("🔍 [ValidateCancel] Preflight for operation: $originalOperationNumber")
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                "ValidateCancel preflight starting for op=$originalOperationNumber"
            )
            val validateResult = validateCancelUseCase.run(
                ValidateCancelParams(operation = originalOperationNumber.toString())
            )
            if (validateResult.isLeft) {
                val validateFailure = validateResult.leftValue()
                Timber.e("❌ [ValidateCancel] Preflight failed: $validateFailure")
                com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                    "ValidateCancel failed: $validateFailure"
                )
                val failureString = validateFailure.toString()
                val userMessage = when {
                    failureString.contains("NetworkConnection", ignoreCase = true) ->
                        "Sin conexión a internet.\n\nVerifica tu conexión e intenta nuevamente."
                    failureString.contains("Momentum", ignoreCase = true) ->
                        "Esta transacción no puede ser cancelada.\n\n" +
                            "Posiblemente ya fue reembolsada o está fuera del periodo permitido por el procesador."
                    else ->
                        "No se pudo validar la cancelación.\n\nIntenta nuevamente o contacta a soporte."
                }
                // 🔴 25-sep: si Blumon contestó que no (4xx), la cancelación nunca se mandó: se cierra el intento para
                // que la terminal siga cobrando. Lo que no se sabe queda «en duda» por la red del final de startRefund.
                if (blumonReembolsoRechazado(validateFailure)) {
                    sessionSnapshot.refundAttemptId?.let { paymentAttemptLedger.markHostResponded(it, false, null, null, null) }
                }
                return RefundAuthorizationResult(response = null, userFriendlyError = userMessage)
            }
            val validateData = validateResult.rightValue().validateCancelData
            Timber.i("✅ [ValidateCancel] OK — operationValidated=${validateData.operationValidated}")
            com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.logPaymentBreadcrumb(
                "ValidateCancel OK operationValidated=${validateData.operationValidated}"
            )

            Timber.i("🌐 [CancelIcc] Sending REFUND authorization to Momentum...")
            Timber.d("   Amount: $amount")
            Timber.d("   Track2: presente (length: ${track2.length})") // D64: nunca el número de tarjeta
            Timber.d("   Cardholder: $cardHolderName")
            Timber.d("   EMV Tags: ${emvTagList.take(50)}...")
            Timber.d("   OperationID (blumon operation number): $originalOperationNumber")

            // Build CancelIccParams with operationID for the original transaction
            // NOTE: operationID expects String, but we pass the Int as String
            // CRITICAL: This must be the small int from webhook (e.g., 75656), NOT referenceNumber!
            val cipherType = CipherTypeCancel.DUKPT  // ✅ ALWAYS DUKPT (same as sales)

            val params = CancelIccParams(
                operationID = originalOperationNumber.toString(),  // 🎫 CRITICAL: Blumon operation number (fits in Integer)
                idMembership = "",  // Empty = no loyalty program
                amount = amount,
                currency = "484",  // MXN (ISO 4217)
                track2 = track2,
                cardHolderName = cardHolderName,
                authenticationCard = AuthenticationCardCancel.SIGNATURE,
                emvTagList = emvTagList,
                cipherType = cipherType
            )

            // Call CancelIccUseCase (returns Either<Failure, Success>)
            val result = cancelIccUseCase.run(params)

            // Handle Either<Failure, Success> result
            when {
                result.isLeft -> {
                    // Handle failure
                    val failure = result.leftValue()
                    Timber.e("❌ [CancelIcc] Refund failed: $failure")

                    // Extract error description from failure
                    var specificErrorDescription: String? = null
                    try {
                        val failureClass = failure.javaClass
                        failureClass.declaredFields.forEach { field ->
                            try {
                                field.isAccessible = true
                                val value = field.get(failure)
                                if (value != null) {
                                    val valueStr = value.toString()
                                    if (valueStr.contains("description=", ignoreCase = true)) {
                                        val pattern = """description=([^,)]+)""".toRegex()
                                        val match = pattern.find(valueStr)
                                        if (match != null) {
                                            specificErrorDescription = match.groupValues[1].trim()
                                        }
                                    }
                                }
                            } catch (e: Exception) { }
                        }
                    } catch (e: Exception) {
                        Timber.w(e, "⚠️ [Error Parsing] Failed to parse refund error details")
                    }

                    val refundErrorString = failure.toString()
                    val userMessage = when {
                        specificErrorDescription != null -> {
                            "Reembolso rechazado:\n\n$specificErrorDescription" +
                                if (specificErrorDescription?.contains("TARJETA INVALIDA", ignoreCase = true) == true)
                                    "\n\nEl reembolso se hace con la MISMA tarjeta con la que se cobró." else ""
                        }
                        refundErrorString.contains("NetworkConnection", ignoreCase = true) -> {
                            "Sin conexión a internet.\n\nVerifica tu conexión e intenta nuevamente."
                        }
                        refundErrorString.contains("timeout", ignoreCase = true) -> {
                            "El banco no respondió a tiempo.\n\nPor favor, intenta nuevamente."
                        }
                        else -> {
                            Timber.e("⚠️ [CancelIcc] Unrecognized error — showing raw: $refundErrorString")
                            "Reembolso rechazado.\n\n$refundErrorString"
                        }
                    }

                    // 🔴 25-sep (PAX de pruebas): Blumon rechazó la cancelación (400, TX_010 TARJETA INVALIDA: otra
                    // tarjeta) y el intento se quedaba AUTORIZANDO, apartando la terminal hasta reiniciar la app. Un 4xx de
                    // Blumon es un «no»: nada se devolvió. Sin 4xx (red, 5xx) queda «en duda» por la red de startRefund.
                    if (blumonReembolsoRechazado(failure)) {
                        sessionSnapshot.refundAttemptId?.let { paymentAttemptLedger.markHostResponded(it, false, null, null, null) }
                    }
                    RefundAuthorizationResult(response = null, userFriendlyError = userMessage)
                }
                else -> {
                    // Success - extract response
                    val response = result.rightValue()
                    Timber.i("✅ [CancelIcc] REFUND Success!")
                    // 📒 [Libreta] El instante en que el host contestó — ANTES de completar EMV y
                    // ANTES de publicar Success. Desde aquí, una muerte del proceso deja en disco la
                    // referencia del reembolso para conciliar. `isLeft` NO se marca a propósito: un
                    // timeout o un fallo de red no son un rechazo del emisor — el desenlace queda
                    // INDETERMINADO y lo cuarentena el barrido, igual que en el cobro.
                    sessionSnapshot.refundAttemptId?.let { attemptIdForLedger ->
                        paymentAttemptLedger.markHostResponded(
                            attemptId = attemptIdForLedger,
                            approved = true,
                            operationId = null, // CancelIcc no expone un id propio de operación
                            referenceNumber = response.cancelData.reference,
                            authCode = null
                        )
                    }
                    Timber.i("   Reference: ${response.cancelData.reference}")
                    Timber.i("   Description: ${response.cancelData.description}")

                    // Log full response structure
                    Timber.d("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
                    Timber.d("📋 [BLUMON RESPONSE] Full CancelIccResponse structure:")
                    Timber.d("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
                    try {
                        Timber.d("🔹 cancelData.reference: ${response.cancelData.reference}")
                        Timber.d("🔹 cancelData.description: ${response.cancelData.description}")
                        Timber.d("🔹 cancelData.arpc: ${response.cancelData.arpc}")
                        Timber.d("🔹 cancelData.batch: ${response.cancelData.batch}")
                        Timber.d("🔹 cancelData.membership: ${response.cancelData.membership}")
                        Timber.d("🔹 cancelData.simulation: ${response.cancelData.simulation}")
                        Timber.d("🔹 cancelData.binInformation: ${response.cancelData.binInformation}")
                    } catch (e: Exception) {
                        Timber.w(e, "Could not extract full refund response structure")
                    }
                    Timber.d("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")

                    RefundAuthorizationResult(response = response, userFriendlyError = null)
                }
            }

        } catch (e: Exception) {
            Timber.e(e, "❌ [CancelIcc] Exception in refund authorization")
            RefundAuthorizationResult(
                response = null,
                userFriendlyError = "Error inesperado procesando el reembolso.\n\nPor favor, intenta nuevamente."
            )
        }
    }

    /**
     * Process contactless (NFC tap-and-go) payment
     *
     * Flow: PreTrans → StartCtlssTransUseCase → Extract TransResultEnum → Route by result
     *
     * Possible results:
     * - RESULT_REQ_ONLINE: Card requires online authorization (call SaleIcc)
     * - RESULT_OFFLINE_APPROVED: Card approved offline (no bank authorization needed)
     * - RESULT_OFFLINE_DENIED: Card declined offline
     *
     * Based on AvoqadoPOS/BlumonPaymentViewModel.kt:1105-1271
     */
    private suspend fun processContactlessPayment(amount: String) {
        try {
            Timber.i("═══════════════════════════════════════════════════════════")
            Timber.i("🌊 [CONTACTLESS] Starting contactless (NFC) payment flow")
            Timber.i("═══════════════════════════════════════════════════════════")

            // PreTrans already called in startPayment() - we're ready to process

            // PASO 1: StartCtlssTransUseCase (process contactless transaction)
            _state.value = PaymentState.Processing("Procesando pago contactless...")
            Timber.i("[CONTACTLESS PHASE 1] StartCtlssTransUseCase - Processing NFC transaction...")

            // 🔴 Write-ahead del kernel: el contactless puede aprobar SOLO (offline), sin pasar
            // nunca por la barrera online de AUTORIZANDO. Se compromete KERNEL_ACTIVO ANTES de
            // la llamada, porque si el proceso muere después de un RESULT_OFFLINE_APPROVED la
            // fila diría PREPARANDO — el estado que autoriza a afirmar «no se cobró».
            // 🔒 B1: el intento que ENTRA al kernel, fijado aquí: el regreso del SDK se marca sobre ÉL, aunque la pantalla cambie.
            // 🔒 D6: sin id tampoco se entra. Con `?.let`, un id perdido (reset, cancel) se saltaba la barrera y llamaba al kernel.
            val intentoDelKernel = sessionSnapshot.paymentAttemptId
            if (intentoDelKernel == null || !paymentAttemptLedger.markKernelEntered(intentoDelKernel)) {
                Timber.e("📒 [Libreta] no se pudo comprometer la entrada al kernel — no se inicia el cobro")
                // 🛑 Si la barrera falló porque el POS canceló (su CAS descartó la fila), se dice ESO.
                if (!traducirCercaDeSolicitud()) {
                    _state.value = PaymentState.Error(
                        message = "No se pudo guardar el intento. No se inició el cobro.",
                        context = createPaymentContext(), canRetry = false,
                    )
                }
                return
            }
            val ctlssParams = StartCtlssTransParams()
            paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_CTLS_TRANS)
            val ctlssResult = startCtlssTransUseCase.run(ctlssParams)
            paymentPhaseTracker.exitPhase(PaymentSdkPhase.START_CTLS_TRANS, if (ctlssResult.isRight) PhaseOutcome.OK else PhaseOutcome.FAILED)

            if (ctlssResult.isLeft) {
                val error = ctlssResult.leftValue()
                // 🔴 El kernel contactless del SDK decide DENTRO de la PAX y ANTES de autorizar: un
                // `CtlssDenied` / `CtlssUseContact` / `EmvNoApp` nunca llega a Blumon TPV, así que su
                // portal no lo muestra. Lo único que da el SDK es la CLASE del fallo y su `emvCode`
                // (el toString() imprime el hash). Testarudo 2026-09-07: 9 toques denegados en 3 ventas.
                val emvCode = (error as? StartCtlssTransFailure)?.emvCode
                val verdict = ContactlessKernelResult.classify(
                    failureClassName = error?.javaClass?.simpleName,
                    emvCode = emvCode,
                    failureText = error?.toString(),
                )
                Timber.e("❌ [CONTACTLESS PHASE 1] ${verdict.outcome} emvCode=$emvCode (${error?.javaClass?.simpleName})")
                // 👁️ El MOTIVO real, a nuestra base y a Crashlytics — antes sólo quedaba el hash del objeto.
                observability.logWarning(
                    tag = TAG_PAYMENT_TRACE,
                    message = "Contactless no aceptado por el kernel: ${verdict.outcome}",
                    metadata = mapOf(
                        "failureClass" to error?.javaClass?.name,
                        "emvCode" to emvCode,
                        "outcome" to verdict.outcome.name,
                        "chipOnlyOnRetry" to verdict.chipOnlyOnRetry,
                    ),
                )
                chipOnlyOnNextDetect = verdict.chipOnlyOnRetry
                // 🔴 El kernel rechazó ANTES de autorizar: nunca llegó al procesador, así que la
                // terminal se libera. Sólo con negativa EXPLÍCITA — un TIMEOUT o un fallo
                // desconocido pueden esconder una transacción que sí avanzó, y ésos se retienen.
                sessionSnapshot.paymentAttemptId?.let { durableId ->
                    if (verdict.outcome in KERNEL_REFUSALS_WITHOUT_CHARGE) {
                        paymentAttemptLedger.markKernelRefused(durableId, verdict.outcome.name)
                    } else {
                        paymentAttemptLedger.markIndeterminate(durableId, verdict.outcome.name)
                    }
                }
                // 🔒 B1: `StartCtlssTrans` REGRESÓ (rechazo o sin veredicto) y este intento no vuelve al SDK.
                marcarFinDelSdk(intentoDelKernel)
                _state.value = PaymentState.Error(
                    message = verdict.userMessage,
                    context = createPaymentContext()  // 🔄 Preserve context for smart retry
                )
                return
            }

            val ctlssResponse = ctlssResult.rightValue()
            Timber.i("✅ [CONTACTLESS PHASE 1] Contactless transaction processed")

            // PASO 2: Read TransResult directly from the SDK response (no reflection)
            Timber.i("[CONTACTLESS PHASE 2] Extracting transaction result...")
            val transResult = ctlssResponse.transResult ?: run {
                Timber.e("❌ [CONTACTLESS PHASE 2] transResult is null in SDK response")
                // 🔴 Codex H4: el kernel YA regresó, sin veredicto — nada corre. En duda ANTES del error, no KERNEL_ACTIVO.
                sessionSnapshot.paymentAttemptId?.let { paymentAttemptLedger.markIndeterminate(it, "kernel_sin_veredicto:transResult_nulo") }
                marcarFinDelSdk(intentoDelKernel) // 🔒 B1: el kernel regresó sin veredicto y no se vuelve a él
                _state.value = PaymentState.Error(
                    message = "Error procesando resultado contactless",
                    context = createPaymentContext()  // 🔄 Preserve context for smart retry
                )
                return
            }
            val transResultEnum = transResult.transResult
            if (transResultEnum == null) {
                Timber.e("❌ [CONTACTLESS PHASE 2] transResultEnum is null (resultCode=${transResult.resultCode})")
                sessionSnapshot.paymentAttemptId?.let { paymentAttemptLedger.markIndeterminate(it, "kernel_sin_veredicto:resultado_nulo") }
                marcarFinDelSdk(intentoDelKernel) // 🔒 B1: el kernel regresó sin veredicto y no se vuelve a él
                _state.value = PaymentState.Error(
                    message = "Error procesando resultado contactless",
                    context = createPaymentContext()  // 🔄 Preserve context for smart retry
                )
                return
            }
            Timber.i(
                "✅ [CONTACTLESS PHASE 2] Transaction result: $transResultEnum (resultCode=${transResult.resultCode})"
            )

            // PASO 3: Route based on transaction result
            when (transResultEnum) {
                TransResultEnum.RESULT_REQ_ONLINE -> {
                    // Card requires online authorization with bank
                    Timber.i("[CONTACTLESS PHASE 3] RESULT_REQ_ONLINE → Extracting EMV tags and calling SaleIcc...")
                    // ⚠️ SaleIcc expects DECIMAL format, NOT cents (per Edgardo 2025-01-21)
                    // 💰 TIP FIX: Pass total (subtotal + tip) to SaleIcc
                    val totalAmount = calculateTotal(getAmountForFlow(), getTipForFlow())
                    Timber.d("💰 [Contactless Online] Passing total to SaleIcc: $totalAmount (subtotal=${getAmountForFlow()} + tip=${getTipForFlow()})")
                    processContactlessOnlineAuthorization(formatAmountDecimal(totalAmount))
                }

                TransResultEnum.RESULT_OFFLINE_APPROVED -> {
                    // 🔴 25-sep (founder: «ninguna transacción en Blumon ni AngelPay puede ser offline»). Un «aprobado
                    // offline» del CHIP no cobra nada: Blumon no tiene cobro offline. Antes aquí se anotaba la venta sin que
                    // Blumon la viera (0 casos en producción al 25-sep; el mismo defecto sí pasó con un reembolso).
                    Timber.w("[CONTACTLESS PHASE 3] RESULT_OFFLINE_APPROVED del chip → se autoriza en línea con Blumon (no existe cobro offline)")
                    // El kernel ya dio un veredicto: por la regla del cobro remoto (entrar al lector cuenta como operación
                    // capaz de autorizar), un reset a medias NO puede afirmar PRE_AUTHORIZATION al POS — sale «en duda».
                    financialOperationStarted = true
                    val totalAmount = calculateTotal(getAmountForFlow(), getTipForFlow())
                    processContactlessOnlineAuthorization(formatAmountDecimal(totalAmount))
                }

                TransResultEnum.RESULT_OFFLINE_DENIED -> {
                    // Card declined offline
                    Timber.e("❌ [CONTACTLESS PHASE 3] RESULT_OFFLINE_DENIED → Card declined")
                    // 🔴 Negativa EXPLÍCITA del chip: decidió OFFLINE y ANTES de cualquier autorización,
                    // así que nunca llegó al procesador y la terminal se libera. Sin esto la fila se queda
                    // en KERNEL_ACTIVO, que `findTerminalHold` cuenta como terminal apartada y
                    // `findUnresolvedCharge` como dinero de desenlace desconocido: la caja no vuelve a
                    // cobrar hasta el barrido. Testarudo 2026-09-07: nueve rechazos en tres ventas.
                    // El `else ->` de abajo NO libera: un resultado desconocido o un timeout sí pueden esconder
                    // una transacción que avanzó; queda en duda (INDETERMINADO, Codex H4), nunca DESCARTADA.
                    sessionSnapshot.paymentAttemptId?.let { durableId ->
                        paymentAttemptLedger.markKernelRefused(durableId, "RESULT_OFFLINE_DENIED")
                    }
                    marcarFinDelSdk(intentoDelKernel) // 🔒 B1: negativa del chip; no se vuelve al SDK
                    _state.value = PaymentState.Error(
                        message = "Tarjeta declinada",
                        context = createPaymentContext()  // 🔄 Preserve context for smart retry
                    )
                }

                else -> {
                    // Unknown result
                    Timber.e("❌ [CONTACTLESS PHASE 3] Unknown transaction result: $transResultEnum")
                    sessionSnapshot.paymentAttemptId?.let { paymentAttemptLedger.markIndeterminate(it, "kernel_sin_veredicto:$transResultEnum") }
                    marcarFinDelSdk(intentoDelKernel) // 🔒 B1: el kernel regresó sin veredicto conocido y no se vuelve a él
                    _state.value = PaymentState.Error(
                        message = "Resultado desconocido: $transResultEnum",
                        context = createPaymentContext()  // 🔄 Preserve context for smart retry
                    )
                }
            }

        } catch (e: Exception) {
            Timber.e(e, "❌ [CONTACTLESS] Unexpected error in contactless payment flow")
            // ⭐ Clean up SDK state and release guard to allow retry
            try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
            _isPaymentInProgress.value = false
            _state.value = PaymentState.Error(
                message = "Error inesperado en pago contactless: ${e.message}",
                context = createPaymentContext(),
                canRetry = true
            )
        }
    }

    /**
     * Process contactless payment with online authorization
     *
     * Called when StartCtlssTransUseCase returns RESULT_REQ_ONLINE
     */
    private suspend fun processContactlessOnlineAuthorization(amount: String) {
        try {
            Timber.i("[CONTACTLESS ONLINE] Starting online authorization flow...")

            // PASO 1a: Extract AID (tag 0x4F) for reliable brand detection
            // Per Edgardo (2026-03-09): "Tendrías que considerar hacer este ajuste por AID"
            // AID prefix maps directly to contactless kernel: A000000004=MC(K2), A000000003=Visa(K3), A000000025=AMEX(K4)
            _state.value = PaymentState.Processing("Leyendo datos de la tarjeta contactless...")
            Timber.i("[CONTACTLESS ONLINE PHASE 1a] Extracting AID (0x4F) for brand detection...")

            val aidParams = GetTagValueParams(
                tag = 0x4F,  // Application Identifier (AID)
                cardTech = CardTech.CONTACTLESS
            )
            val aidResult = getTagValueUseCase.run(aidParams)
            val aid = if (aidResult.isRight) {
                aidResult.rightValue().tagValue ?: ""
            } else {
                ""
            }
            if (aid.isNotEmpty()) {
                Timber.i("   ✅ AID extracted: $aid")
            } else {
                Timber.w("   ⚠️ AID not available - will fall back to PAN-based detection")
            }

            // PASO 1b: Extract Track2 (still needed for SaleCtls authorization call)
            Timber.i("[CONTACTLESS ONLINE PHASE 1b] Extracting Track2 (0x57)...")

            val track2Params = GetTagValueParams(
                tag = 0x57,
                cardTech = CardTech.CONTACTLESS
            )
            val track2Result = getTagValueUseCase.run(track2Params)
            val track2 = if (track2Result.isRight) {
                track2Result.rightValue().tagValue ?: ""
            } else {
                ""
            }
            updateSessionSnapshot(
                reason = "track2-extracted-contactless",
                track2Override = track2
            )

            // Brand detection: AID-based (preferred) with PAN fallback
            val aidBrand = if (aid.isNotEmpty()) detectCardBrandFromAid(aid) else CardBrand.UNKNOWN
            val pan = if (track2.isNotEmpty()) track2.split("D", "=").firstOrNull() ?: "" else ""
            val panBrand = if (pan.isNotEmpty()) detectCardBrand(pan) else CardBrand.UNKNOWN
            val contactlessBrand = if (aidBrand != CardBrand.UNKNOWN) aidBrand else panBrand

            if (track2.isNotEmpty()) {
                Timber.i("   ✅ Track2 extracted (length: ${track2.length})") // D64: nunca el número de tarjeta
            } else {
                Timber.w("   ⚠️ Track2 not found")
            }
            Timber.i("   🏷️ [CONTACTLESS] Brand detection: AID=$aidBrand, PAN=$panBrand → using: $contactlessBrand")

            // PASO 2: Build brand-specific EMV tag list (per Edgardo's specification 2026-03-09)
            // Each contactless kernel (K2=MC, K3=Visa, K4=AMEX) requires different EMV tags.
            // Without the correct tags (especially 0x9F6E for Visa/MC), Blumon registers as "chip".
            val contactlessTagList = when (contactlessBrand) {
                CardBrand.AMEX -> {
                    Timber.i("[CONTACTLESS ONLINE PHASE 2] Using AMEX K4 tag list")
                    listOf(
                        0x9F27, 0x9F26, 0x9F37, 0x9F36, 0x9C, 0x82, 0x9F33,
                        0x9F71,  // AMEX CVM Results (replaces 0x9F34)
                        0x9A, 0x5F2A,
                        0x9F02, 0x9F03, 0x9F35, 0x5F34, 0x9F10,
                        // Note: no 0x84 (DF Name) for AMEX K4
                        0x9F09, 0x9F1A, 0x95, 0x9F1E,
                        0x9F67,  // AMEX Form Factor (replaces 0x9F6E)
                        0x50,
                        0x5F28   // Issuer Country Code (our addition for international card detection)
                    )
                }
                else -> {
                    // Visa K3 / Mastercard K2 / Unknown — identical tag lists
                    Timber.i("[CONTACTLESS ONLINE PHASE 2] Using Visa/MC K2/K3 tag list")
                    listOf(
                        0x9F27, 0x9F26, 0x9F37, 0x9F36, 0x9C, 0x82, 0x9F33,
                        0x9F34,  // CVM Results
                        0x9A, 0x5F2A,
                        0x9F02, 0x9F03, 0x9F35, 0x5F34, 0x9F10,
                        0x84,    // DF Name / AID
                        0x9F09, 0x9F1A, 0x95, 0x9F1E,
                        0x9F6E,  // Form Factor Indicator (identifies contactless to processor)
                        0x50,
                        0x5F28   // Issuer Country Code (our addition for international card detection)
                    )
                }
            }

            val emvTagParams = GetEmvTagListParam(
                emvTagList = contactlessTagList,
                format = Format.DECIMAL,
                cardTech = CardTech.CONTACTLESS
            )

            paymentPhaseTracker.enterPhase(PaymentSdkPhase.GET_EMV_TAG_LIST)
            val tagListResult = getEmvTagListUseCase.runInfallible(emvTagParams)
            paymentPhaseTracker.exitPhase(PaymentSdkPhase.GET_EMV_TAG_LIST, PhaseOutcome.OK)
            val emvTagListStr = tagListResult.emvTagList

            Timber.i("✅ [CONTACTLESS ONLINE PHASE 2] EMV tags extracted (${emvTagListStr.length} chars)")
            Timber.i("   First 100 chars: ${emvTagListStr.take(100)}...")

            // 🌍 Extract Issuer Country Code (EMV tag 0x5F28) for international card detection
            try {
                val countryParams = GetTagValueParams(
                    tag = 0x5F28,  // Issuer Country Code (ISO 3166 numeric)
                    cardTech = CardTech.CONTACTLESS
                )
                val countryResult = getTagValueUseCase.run(countryParams)
                if (countryResult.isRight) {
                    val issuerCountry = countryResult.rightValue().tagValue ?: ""
                    updateSessionSnapshot(
                        reason = "emv-issuer-country-contactless",
                        emvIssuerCountryOverride = issuerCountry
                    )
                    if (issuerCountry.isNotEmpty()) {
                        Timber.i("🌍 [EMV 5F28] Issuer Country Code (CONTACTLESS): $issuerCountry")
                    }
                } else {
                    updateSessionSnapshot(
                        reason = "emv-issuer-country-contactless",
                        emvIssuerCountryClear = true
                    )
                    Timber.d("🌍 [EMV 5F28] Not available for this card (CONTACTLESS)")
                }
            } catch (e: Exception) {
                updateSessionSnapshot(
                    reason = "emv-issuer-country-contactless-error",
                    emvIssuerCountryClear = true
                )
                Timber.w("🌍 [EMV 5F28] Could not extract (CONTACTLESS): ${e.message}")
            }

            // ✅ REMOVED: Init logic (PASO 2 + 2.5) - Now handled by InitializationManager in init{}
            // This was causing duplicate database rows on every contactless payment.
            // InitializationManager ensures init runs once every 24 hours per Edgardo's recommendation.

            // PASO 2: Call SaleCtls for online authorization (CONTACTLESS entry mode)
            _state.value = PaymentState.Processing("Autorizando con banco...")
            Timber.i("[CONTACTLESS ONLINE PHASE 2] Calling SaleCtls for online authorization (entryMode=CONTACTLESS)...")

            val authResult = performOnlineAuthorization(
                amount = amount,
                track2 = track2,
                cardHolderName = "CARDHOLDER",
                emvTagList = emvTagListStr,
                isContactless = true  // ⭐ Use SaleCtlsUseCase (entryMode=CONTACTLESS)
            )

            if (authResult.response == null || authResult.userFriendlyError != null) {
                // Rule #3: the contactless card asked to be inserted (1A / INSERTE TARJETA) — this
                // is NOT a decline. Prompt chip insertion + retry (same recoverable Error+context
                // path the user already knows) instead of dead-ending on "Pago rechazado".
                if (authResult.requiresChipInsertion) {
                    Timber.w("🔄 [CONTACTLESS] 1A INSERTE TARJETA — prompting chip insertion instead of hard decline")
                    _state.value = PaymentState.Error(
                        message = "Esta tarjeta requiere chip.\n\nInserta la tarjeta y presiona Reintentar.",
                        context = createPaymentContext()  // retry re-runs DetectCard → detects chip
                    )
                    return
                }
                Timber.e("❌ [CONTACTLESS ONLINE PHASE 2] Online authorization FAILED: ${authResult.userFriendlyError}")
                // 🛑 El POS canceló: la pantalla ya quedó puesta por la traducción de la cerca.
                if (authResult.canceladoPorElPos) return
                pintarAutorizacionFallida(authResult.userFriendlyError)
                return
            }

            val saleResponse = authResult.response!!
            val saleData = saleResponse.saleData
            val operationNumber = saleResponse.operation?.toIntOrNull() // 💸 Extract for refunds (String → Int)
            Timber.i("✅ [CONTACTLESS ONLINE PHASE 2] Online authorization SUCCESS!")
            Timber.i("   Auth Code: ${saleData.authorization}")
            Timber.i("   Reference: ${saleData.reference}")
            Timber.i("   Operation: $operationNumber") // 💸 Log for debugging

            // ⚠️ NOTE: Contactless typically does NOT require CompleteEmvTrans (ARPC)
            // Skip ARPC checking for contactless transactions
            Timber.i("ℹ️  [CONTACTLESS ONLINE] Skipping CompleteEmvTrans (not required for contactless)")

            Timber.i("🎉 CONTACTLESS PAYMENT APPROVED WITH ONLINE AUTHORIZATION!")

            // 🔒 La salida de hoy (ronda 1, A): reserva el registro, publica «Cobrado» y registra (en background).
            pintarCobroAprobado(
                importe = getAmountForFlow(),
                autorizacion = saleData.authorization,
                referencia = saleData.reference,
                saleData = saleData,
                entryMode = CardEntryMode.CONTACTLESS,
                operacion = operationNumber, // 💸 Pass for refunds without webhook
            )

        } catch (e: Exception) {
            Timber.e(e, "❌ [CONTACTLESS ONLINE] Unexpected error")
            // ⭐ Clean up SDK state and release guard to allow retry
            try { stopDetectCardUseCase.runInfallible(StopDetectCardParams()) } catch (_: Exception) {}
            _isPaymentInProgress.value = false
            _state.value = PaymentState.Error(
                message = "Error inesperado: ${e.message}",
                context = createPaymentContext(),
                canRetry = true
            )
        }
    }

    /**
     * Process cash payment (skip card reading, direct backend recording)
     *
     * Flow:
     * 1. Extract payment context from SelectingMerchant state
     * 2. Set state to Processing
     * 3. Call recordPaymentUseCase with CardDetails.CASH
     * 4. Set state to Success or Error
     *
     * ⚠️ CRITICAL: This skips ALL Blumon SDK operations (no PreTrans, no card reading, no EMV)
     */
    /** C3: un único escritor Room, antes de cualquier red; después sólo se sincroniza esa misma fila. */
    private suspend fun procesarEfectivoDeVentaLocal(venta: VentaLocal) {
        val seleccion = _state.value as? PaymentState.SelectingMerchant
            ?: throw IllegalStateException("La venta todavía no está lista para cobrar")
        check(_paymentSource != "SOCKET" && _socketRequestId == null) { "Una venta local no es un cobro remoto" }
        check(authRepository.getVenueId() == venta.venueId && authRepository.getStaffId() == venta.staffId) {
            "La venta pertenece a otra sesión. Regresa a Cobrar y pide apoyo al gerente."
        }
        currentVenueId = venta.venueId // hz:6e9bf65f:D12: «Email», «WhatsApp» y sus clientes salen con éste; en blanco, el SERVIDOR contestaba 404
        check(seleccion.subtotal.toBigDecimal().movePointRight(2).intValueExact() == venta.totalCents) {
            "El importe de la venta cambió. Regresa a Cobrar y pide apoyo al gerente."
        }
        val propina = seleccion.tipAmount.toBigDecimal().movePointRight(2).intValueExact()
        check(propina >= 0) { "La propina no puede ser negativa" }
        _state.value = PaymentState.Processing("Guardando venta en la terminal...", esEfectivo = true)
        val guardada = ventaLocalRepository.guardar(
            venta, com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.PROCESSOR_BLUMON,
            blumonSerialNumber = "", deviceSerialNumber = secureStorage.getSerialNumber(), reclamada = true, propinaCents = propina,
            relojMonotonoAlVender = monotonicClockMs(),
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
            fila.paymentProcessor == com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.PROCESSOR_BLUMON) {
            "Esta llave ya tiene una venta con datos distintos. Pide al gerente que la revise."
        }
        if (!repetida) {
            val token = checkNotNull(guardada.getOrThrow().claimToken)
            // 📴 Con la franja de «sin servidor» no se sube aquí: la venta ya está guardada y la cola la manda (encargo 97042c: antes
            // esperaba ~25 s sin respuesta en cada venta). Sin intento no se suma intento; se despierta a la cola como siempre.
            val subida = if (connectionStateManager.servidorMudo()) null else subirVentaGuardadaUseCase.subir(fila.toQueuedPayment())
            subida?.recibo?.let { paymentQueueRepository.recordarRecibo(venta.llave, it) } // hz:6e9bf65f:D12: lo pone vigilarEfectivoEnCola
            when (val resultado = subida?.desenlace) {
                null -> {
                    paymentQueueRepository.release(fila.id, token, fila.retryCount, "Sin conexión con el servidor: se manda sola al volver")
                    runCatching { PaymentSyncScheduler.runNow(appContext) }
                }
                SyncOutcome.Synced -> paymentQueueRepository.markSynced(fila.id, token)
                is SyncOutcome.Permanent -> paymentQueueRepository.markPermanentlyFailed(fila.id, token, resultado.reason)
                SyncOutcome.Retryable -> {
                    paymentQueueRepository.release(fila.id, token, fila.retryCount + 1, "Pendiente de sincronizar con el servidor")
                    runCatching { PaymentSyncScheduler.runNow(appContext) }
                }
            }
            fila = pendingPaymentDao.findByReference(fila.referenceNumber, fila.venueId)
                ?: throw IllegalStateException("No se pudo recuperar la venta guardada")
        } else if (fila.syncStatus == com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.SYNC_STATUS_PENDING) {
            // Una fila existente conserva su identidad y el claim de su dueño; sólo el worker puede reclamarla de nuevo.
            runCatching { PaymentSyncScheduler.runNow(appContext) }
        }
        if (ventaLocal?.llave != venta.llave) return // Un reset no debe publicar el éxito sobre el siguiente cobro.
        val ticket = checkNotNull(Gson().fromJson<List<RenglonDeTicket>>(fila.ticketJson, object : TypeToken<List<RenglonDeTicket>>() {}.type))
        val ventaDelTicket = venta.copy(
            llave = checkNotNull(fila.idempotencyKey), venueId = fila.venueId, staffId = fila.staffId, shiftId = fila.shiftId,
            createdAtLocal = fila.createdAt, totalCents = fila.amount.toBigDecimal().movePointRight(2).intValueExact(),
            pedidoJson = checkNotNull(fila.orderRequestJson), renglones = ticket,
        )
        ventaLocal = ventaDelTicket
        val aviso = when {
            fila.syncStatus == com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.SYNC_STATUS_FAILED || fila.requiereRevision ->
                "Venta guardada: necesita revisión. Pide apoyo al gerente."
            fila.syncStatus == com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.SYNC_STATUS_SUCCESS -> null
            else -> "Venta guardada sin conexión: se manda sola al volver el internet"
        }
        // hz:6e9bf65f:D17: la fila de arriba ya dice que subió limpia: el éxito nace con su ticket, sin esperar a que la cola avise.
        val recibo = if (aviso != null) null else
            (paymentQueueRepository.reciboDe(ventaDelTicket.llave) ?: PaymentReceipt("", "", "", fila.amount.toBigDecimal(), fila.tip.toBigDecimal()))
                .takeIf { it.veredictoDelServidor.esVentaNormal }
        _state.value = PaymentState.Success(
            authCode = "EFECTIVO", amount = fila.amount.toBigDecimal().add(fila.tip.toBigDecimal()).setScale(2).toPlainString(),
            tipAmount = fila.tip, rating = seleccion.rating, receipt = recibo, cardDetails = CardDetails.CASH,
            referenceNumber = fila.referenceNumber, orderId = fila.orderId, orderNumber = fila.orderNumber,
            orderItems = renglonesParaImprimir(ventaDelTicket), discountAmount = descuentoParaImprimir(ventaDelTicket).toPlainString(),
            pendingSyncMessage = aviso,
        )
    }

    fun processCashPayment(totalAmount: String) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        financialOperationStarted = true
        negativeOutcomeEvidence = null
        Timber.d("💵 [Cash Payment] Processing cash payment: \$$totalAmount")

        // 🔴 CANDADO DE COBRO EN EFECTIVO EN VUELO (2026-09-07). Se toma SÍNCRONO, antes de
        // lanzar nada: el guard de estado de abajo vive DENTRO de la corrutina y no protege
        // mientras se consulta el turno por red. Ver [cobroEnEfectivoEnVuelo].
        if (!cobroEnEfectivoEnVuelo.compareAndSet(false, true)) {
            Timber.w("💵 [Cash Payment] Toque ignorado: ya hay un cobro en efectivo en vuelo | attempt=${sessionSnapshot.paymentAttemptId}")
            return
        }

        // 🛡️ IDEMPOTENCY KEY (2026-04-08): UNA llave por intento, capturada AQUÍ (síncrona) y
        // llevada explícita al contexto, a la referencia y a la fila de la cola. Leerla de la
        // sesión DESPUÉS de la espera es lo que mandó llave vacía en producción: cancelar o
        // reiniciar la pantalla mientras el toque estaba estacionado la borra.
        val ventaLocalCongelada = ventaLocal
        val folioDelIntento = folioDelCobro  // 🧾 P4: congelado con el toque, como la llave
        val attemptId = ventaLocalCongelada?.llave ?: ensurePaymentAttemptId()

        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentContext(
            processor = "BLUMON",
            method = "CASH",
            merchantId = _currentMerchant.value?.merchantAccountId,
            amount = totalAmount,
            orderId = getOrderIdForFlow(),
            attemptId = sessionSnapshot.paymentAttemptId,
        )

        viewModelScope.launch {
            try {
                if (ventaLocalCongelada != null) {
                    procesarEfectivoDeVentaLocal(ventaLocalCongelada)
                    return@launch
                }
                // 🛑 C.5: el efectivo de un cobro del POS se ancla ANTES de registrar. Si el cancel del POS
                // ya ganó, aquí se para: registrar sería cobrar algo que el servidor dio por cancelado.
                if (!puedeArrancarEfectivoOCripto()) return@launch
                // Get current payment context from SelectingMerchant state BEFORE changing state
                val currentState = _state.value as? PaymentState.SelectingMerchant
                    ?: throw IllegalStateException("Invalid state for cash payment. Expected SelectingMerchant, got: ${_state.value}")

                // 🔴 OCUPADO ANTES DEL PRIMER AWAIT: la tarjeta «Efectivo» vive en la pantalla
                // de SelectingMerchant. Fijar «Procesando» sólo DESPUÉS de resolver el turno
                // (que con el socket medio muerto tarda hasta 30 s) dejaba el botón tocable
                // durante toda la espera — la ventana exacta de la ráfaga de SN00396.
                _state.value = PaymentState.Processing("Verificando caja...", esEfectivo = true)

                // 🧾 Keep snapshot aligned with UI state before cash processing
                updateSessionSnapshot(
                    reason = "processCashPayment",
                    amountOverride = currentState.subtotal,
                    tipOverride = currentState.tipAmount,
                    ratingOverride = currentState.rating
                )

                // 🔐 SESSION VALIDATION: Prevent payment if session expired
                val venueId = authRepository.getVenueId()
                val staffId = authRepository.getStaffId()

                if (venueId.isNullOrBlank() || staffId.isNullOrBlank()) {
                    Timber.w("⚠️ [Cash Payment] No session - venueId=$venueId, staffId=$staffId")
                    _state.value = PaymentState.Error(
                        message = "Tu sesión expiró.\n\nPor favor inicia sesión de nuevo.",
                        canRetry = false
                    )
                    return@launch
                }

                currentVenueId = venueId
                currentStaffId = staffId

                // 🔴 INTENTO CONGELADO ANTES DEL PRIMER AWAIT (auditoría Codex, 2026-09-07).
                // La ronda 1 congeló la LLAVE (`attemptId`) y ahí se quedó: monto, propina, orden,
                // split, seriales, portabilidad y el enlace del arbitraje se leían DESPUÉS de esperar
                // el turno. `resetPayment()` a media espera pone la sesión en $0.00 y deja
                // `_serialNumber`/`_socketRequestId` en null ⇒ el POST salía con $0, sin seriales o
                // sin cerrar la solicitud del POS. Todo se lee AHORA, de una vez; lo único que se
                // añade después es el turno, que es lo único que de verdad hay que ir a buscar.
                val orderIdForFlow = getOrderIdForFlow()
                val orderNumberCongelado = getOrderNumberForFlow()
                // 🛡️ `.copy(idempotencyKey = attemptId)`: los helpers la leen de la sesión, que
                // pudo vaciarse mientras este toque esperaba. La llave capturada al arrancar es
                // la única que sobrevive a un reset a media espera.
                val contextoCongelado: PaymentContext = if (orderIdForFlow != null) {
                    buildOrderPaymentContext(
                        staffId = currentStaffId!!,
                        merchantAccountId = null,  // ✅ null = cash (no processor)
                        blumonSerial = ""  // No Blumon SDK for cash payments
                    ).copy(idempotencyKey = attemptId)
                } else {
                    buildFastPaymentContext(
                        staffId = currentStaffId!!,
                        merchantAccountId = null,  // ✅ null = cash (no processor)
                        blumonSerial = ""  // No Blumon SDK for cash payments
                    ).copy(idempotencyKey = attemptId)
                }

                // ⭐ CRITICAL: Validate shift is open before processing payment (Square/Toast pattern)
                // Without an open shift, cash reconciliation is impossible
                // ⚡ Turnos desactivados = CERO red. Este fetch corria ANTES de preguntar
                // isShiftSystemEnabled() y un socket medio muerto congelo "iniciar pago"
                // 22s EN SILENCIO (bug real 2026-08-08) — esta fase no tiene vigilante.
                // AngelPay hace el gate desde 2026-05-20; paridad nunca portada a Blumon.
                val caja = if (shiftRepository.isShiftSystemEnabled()) resolveCurrentShiftForPayment(currentVenueId!!, esEfectivo = true) else null
                val currentShift = caja?.shift

                if (shiftRepository.isShiftSystemEnabled()) {
                    if (currentShift == null || currentShift.status != com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN) {
                        Timber.w("⚠️ [Cash Payment] No active shift - cannot process payment")
                        Timber.w("   → Cash payments REQUIRE shift for reconciliation (starting cash + payments = expected cash)")
                        // Sin servidor, «no hay turno» no es un hecho: es no poder confirmarlo (y abrir
                        // la caja también necesita al servidor, así que no se ofrece el botón).
                        val sinConexion = caja?.sinRespuesta == true
                        _state.value = PaymentState.Error(
                            message = if (sinConexion) {
                                "Sin conexión con el servidor.\n\n" +
                                    "No se pudo confirmar que la caja esté abierta. Intenta de nuevo cuando regrese la conexión."
                            } else {
                                "No hay caja abierta.\n\n" +
                                    "Abre la caja para procesar pagos."
                            },
                            context = null,
                            showOpenShiftButton = !sinConexion  // ⭐ Show "Abrir Turno" button in dialog
                        )
                        return@launch
                    }
                    // Save shiftId for backend recording
                    currentShiftId = currentShift.id
                    Timber.d("✅ [Cash Payment] Shift validation passed: ${currentShift.id}")
                } else {
                    currentShiftId = null
                    Timber.i("ℹ️ [Cash Payment] Shift system disabled - bypassing shift check")
                }

                // 🥝 KIOSK MODE: Defer recording until staff confirms cash received
                // McDonald's/Cinépolis pattern - prevents walk-away fraud
                if (sessionSnapshot.isKioskPayment) {
                    Timber.i("🥝 [KIOSK CASH] Deferring payment recording - awaiting staff confirmation")
                    Timber.d("   💵 Subtotal: ${currentState.subtotal}, Tip: ${currentState.tipAmount}, Total: ${currentState.totalAmount}")

                    // 🖨️ Auto-print cash receipt for staff (shows amount customer owes)
                    // Check printer status and capture warning for UI display
                    var printerWarning: String? = null
                    try {
                        Timber.d("🖨️ [KIOSK CASH] Auto-printing cash confirmation receipt...")

                        // 🖨️ Check printer status before printing
                        val printerStatus = withContext(Dispatchers.IO) { printerManager.checkPrinterStatus() }  // R86: espera el candado fuera de Main
                        if (!printerStatus.hasPaper) {
                            Timber.w("⚠️ [KIOSK CASH] No paper in printer - skipping receipt print")
                            printerWarning = printerStatus.message  // D19: papel o tapa (la A910S no los distingue)
                        } else if (!printerStatus.isReady && !printerStatus.isPaperLow) {
                            Timber.w("⚠️ [KIOSK CASH] Printer not ready: ${printerStatus.message} - skipping receipt print")
                            printerWarning = "Impresora no disponible: ${printerStatus.message}"
                        } else {
                            // Printer is ready, attempt to print
                            val printResult = withContext(Dispatchers.IO) { printerManager.printCashConfirmationReceipt(
                                totalAmount = currentState.totalAmount,
                                tipAmount = currentState.tipAmount,
                                orderNumber = getOrderNumberForFlow()
                            ) }

                            printResult.onSuccess {
                                Timber.d("🖨️ [KIOSK CASH] Receipt printed successfully")
                            }.onFailure { error ->
                                Timber.e(error, "⚠️ [KIOSK CASH] Failed to print receipt - continuing anyway")
                                printerWarning = "Error al imprimir ticket"
                            }
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "⚠️ [KIOSK CASH] Failed to print receipt - continuing anyway")
                        printerWarning = "Error de impresora: ${e.message}"
                    }

                    // Transition to AwaitingCashConfirmation state
                    // Payment data is stored but NOT recorded to backend yet
                    _state.value = PaymentState.AwaitingCashConfirmation(
                        subtotal = currentState.subtotal,
                        tipAmount = currentState.tipAmount,
                        totalAmount = currentState.totalAmount,
                        rating = currentState.rating,
                        orderId = orderIdForFlow,
                        orderNumber = orderNumberCongelado,
                        printerWarning = printerWarning
                    )

                    Timber.i("🥝 [KIOSK CASH] Now in AwaitingCashConfirmation - staff must confirm to record payment")
                    if (printerWarning != null) {
                        Timber.w("⚠️ [KIOSK CASH] Printer warning will be shown in UI: $printerWarning")
                    }
                    return@launch  // Exit early - don't record until confirmed
                }

                // Now change state to Processing
                _state.value = PaymentState.Processing("Registrando pago en efectivo...", esEfectivo = true)

                Timber.d("💵 [Cash Payment] Context: Venue=$currentVenueId, Staff=$currentStaffId, Shift=$currentShiftId")
                Timber.d("💵 [Cash Payment] Details: Subtotal=${currentState.subtotal}, Tip=${currentState.tipAmount}, Total=${currentState.totalAmount}, Rating=${currentState.rating}")

                // Create payment context for cash
                // ✅ RECONCILIATION: null merchantAccountId = proper separation (cash has no processor cost)
                // 🆕 Order vs Fast: If orderId present, create OrderPayment (triggers inventory deduction)
                // El TURNO es lo único que se resuelve por red, así que es lo único que se añade
                // al intento congelado arriba. Reconstruir el contexto aquí volvería a leer la
                // sesión viva y reabriría el hueco de la auditoría.
                val context: PaymentContext = when (contextoCongelado) {
                    is PaymentContext.OrderPayment -> contextoCongelado.copy(shiftId = currentShiftId)
                    is PaymentContext.FastPayment -> contextoCongelado.copy(shiftId = currentShiftId)
                    else -> contextoCongelado
                }

                // Referencia derivada de la LLAVE del intento (no del reloj): un reintento del
                // mismo intento manda la MISMA referencia. Ver [referenciaDeEfectivo].
                val cashReference = referenciaDeEfectivo(attemptId)

                Timber.d("💵 [Cash Payment] Recording payment to backend...")
                Timber.d("   💰 Amount: ${context.amount} + Tip: ${context.tip} = Total: ${currentState.totalAmount}")
                Timber.d("   📝 Reference: $cashReference")

                // Record payment directly (skip Blumon SDK)
                // 🔴 NonCancellable: si el proceso muere/la pantalla se abandona a media
                // espera, la llamada NO debe abortarse a medio camino — sin esto el cobro
                // puede saltarse la cola offline por completo.
                val result = withContext(NonCancellable) {
                    recordPaymentUseCase(
                        context = context,
                        cardDetails = CardDetails.CASH,
                        authorizationNumber = "EFECTIVO",
                        referenceNumber = cashReference
                    )
                }

                result.onSuccess { receipt ->
                    Timber.d("✅ [Cash Payment] Successfully recorded to backend")
                    // 🧾 P4: registrado ⇒ aceptar el folio y la comanda de apoyo, ANTES del recibo de siempre. No espera.
                    folioDelIntento?.let { despuesDeCobrarFolio?.alConfirmarse(it) }
                    Timber.d("   🧾 Payment ID: ${receipt.paymentId} | Receipt URL: ${receipt.receiptUrl}")

                    // 📦 Load order data if this is an order payment (Pedido Rápido or Servicio de Mesa)
                    val orderData = loadOrderData(orderIdForFlow)

                    _state.value = PaymentState.Success(
                        authCode = "EFECTIVO",
                        amount = currentState.totalAmount,  // ✅ FIX: Use totalAmount (subtotal + tip) for display
                        tipAmount = currentState.tipAmount,
                        rating = currentState.rating,
                        receipt = receipt,
                        cardDetails = CardDetails.CASH,
                        referenceNumber = cashReference,
                        orderId = orderIdForFlow,  // 🆕 Order ID (for loading order items in success screen)
                        orderNumber = orderNumberCongelado,  // 🆕 Order number (for display)
                        orderItems = orderData?.items,  // 🆕 Order items (for displaying itemized receipt)
                        remainingBalance = orderData?.remainingBalance,  // ⭐ NEW: Amount left to pay (for "Continuar pagando" button)
                        discountAmount = orderData?.discountAmount?.toPlainString()  // 🆕 Discount for receipt printing
                    )

                    Timber.d("💚 [Cash Payment] Payment completed successfully")
                }.onFailure { error ->
                    if ((com.jaac.avoqado_tpv.features.payment.domain.usecase.CashAdmissionRejectedException.identifica(error) ||
                        error is com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException)) {
                        _state.value = PaymentState.Error(message = if (error is com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException)
                            error.message ?: "Consulta la venta guardada." else "No se guardó el cobro: ${error.message}", canRetry = false)
                        return@onFailure
                    }
                    Timber.e(error, "❌ [Cash Payment] Failed to record payment to backend")
                    Timber.w("💾 [Offline Queue] Queueing CASH payment for retry | ref=$cashReference")

                    // 🔴 La fila de la cola nace del contexto CONGELADO, nunca del estado vivo
                    // (2ª auditoría de Codex, 2026-09-07). Cuando esta línea corre, el registro ya
                    // esperó al servidor: un `resetPayment()` a media espera deja la sesión en
                    // $0.00, sin seriales y sin socket, y la fila nacía así — con el cobro YA hecho.
                    // Todo lo que necesita (monto, propina, turno, orden, split, llave, seriales,
                    // aparato y el enlace del arbitraje) viaja dentro de `context`, construido ANTES
                    // de tocar la red. Ver `QueuedPayment.desdeContexto`.
                    val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment.desdeContexto(
                        context = context,
                        orderNumber = orderNumberCongelado,
                        cardDetails = CardDetails.CASH,
                        authorizationNumber = "EFECTIVO",
                        referenceNumber = cashReference,
                        error = error,
                    )

                    val queueResult = paymentQueueRepository.enqueue(queuedPayment)
                    queueResult.onSuccess {
                        Timber.i("✅ [Offline Queue] CASH payment queued successfully | ref=$cashReference")
                        Timber.i("   → PaymentSyncWorker will retry when connectivity is available")
                        // 🔴 Hueco 2: mismo kick que el camino de tarjeta (ver handleOfflineQueueOutcome) —
                        // esta fila lleva el terminalPaymentRequestId del cobro que mandó la tablet.
                        runCatching { PaymentSyncScheduler.runNow(appContext) }

                        // 📴 El efectivo quedó EN COLA: con la franja de «sin servidor», la copia local (97042c, Codex r3 #3).
                        val orderData = loadOrderData(orderIdForFlow, copiaLocalSiServidorMudo = true)
                        _state.value = PaymentState.Success(
                            authCode = "EFECTIVO",
                            amount = currentState.totalAmount,
                            tipAmount = currentState.tipAmount,
                            rating = currentState.rating,
                            receipt = null, // Pending backend sync
                            cardDetails = CardDetails.CASH,
                            referenceNumber = cashReference,
                            orderId = orderIdForFlow,
                            orderNumber = orderNumberCongelado,
                            orderItems = orderData?.items,
                            remainingBalance = null,  // hz:59bd10f3:D2: sigue en cola: el SERVIDOR quizá no lo cuenta
                            discountAmount = orderData?.discountAmount?.toPlainString()
                        )
                    }.onFailure { queueError ->
                        Timber.e(queueError, "❌ [Offline Queue] Failed to queue CASH payment - CRITICAL")
                        // 🔴 Fix round 1 ("worth doing while you're there"): cash already
                        // surfaces a real Error here (not silent — the cashier sees it and can
                        // retry safely, since a cash retry only re-attempts the RECORD, never a
                        // re-charge). But it sent no telemetry and never surfaced the reference,
                        // so a lost cash record had no supervisor-visible thread back to the
                        // sale either. Reuse the card path's structured alarm.
                        reportRecordingLost(
                            queuedPayment = queuedPayment,
                            recordError = error,
                            queueError = queueError,
                            orderIdForFlow = orderIdForFlow
                        )
                        val errorDelEfectivo = PaymentState.Error(
                            message = "Error registrando pago en efectivo:\n\n${error.message ?: "Error desconocido"}",
                            // 🔴 a1ff27: «Reintentar» vuelve a REGISTRAR este efectivo (misma llave), nunca abre la
                            // tarjeta. `amount` es el SUBTOTAL: la propina va aparte, como en cualquier RetryContext.
                            context = RetryContext(
                                amount = currentState.subtotal,
                                tipAmount = currentState.tipAmount,
                                rating = currentState.rating,
                                merchantAccountId = null,  // null = efectivo (no hay comercio)
                                flowOrigin = sessionSnapshot.flowOrigin,
                                reintentoDeEfectivo = com.jaac.avoqado_tpv.features.payment.domain.ReintentoDeEfectivo.EFECTIVO,
                            ),
                            canRetry = true
                        )
                        // 6a2254: mientras este error se vea, el cobro del POS de ESTA cuenta no se inicia (el efectivo pudo
                        // entrar al cajón sin registro). Se anota ANTES de publicar: el colector del estado pone la marca.
                        errorDeEfectivoSinRegistro = orderIdForFlow?.let { errorDelEfectivo to it }
                        _state.value = errorDelEfectivo
                    }
                }

            } catch (e: CancellationException) {
                // CancellationException es RuntimeException en Kotlin: relanzar ANTES de
                // los catches de abajo, o se traga y rompe la cancelacion estructurada.
                throw e
            } catch (e: IllegalStateException) {
                Timber.e(e, "❌ [Cash Payment] Invalid state or missing context")
                _state.value = PaymentState.Error(
                    message = "Error procesando pago en efectivo:\n\n${e.message}",
                    context = null,
                    canRetry = false
                )
            } catch (e: Exception) {
                Timber.e(e, "❌ [Cash Payment] Unexpected error")
                _state.value = PaymentState.Error(
                    message = "Error inesperado procesando pago en efectivo:\n\n${e.message}",
                    context = null,
                    canRetry = false
                )
            } finally {
                // 🔴 Un solo punto de salida para el candado: TODOS los `return@launch` de arriba
                // (sesión vencida, sin turno, kiosco) y las tres ramas de `catch` pasan por aquí.
                cobroEnEfectivoEnVuelo.set(false)
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 🪙 CRYPTO PAYMENT (B4Bit Integration)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 🪙 Process crypto payment via B4Bit gateway
     *
     * Creates a crypto payment order and shows QR code for customer to scan.
     * Backend handles B4Bit API integration and webhook callbacks.
     *
     * **Flow:**
     * 1. TPV calls backend `/crypto/initiate` endpoint
     * 2. Backend creates B4Bit order, returns payment URL
     * 3. TPV shows QR code (AwaitingCryptoPayment state)
     * 4. Customer scans QR with crypto wallet app
     * 5. Customer pays via B4Bit gateway (selects crypto, confirms)
     * 6. B4Bit webhook → Backend → Socket.IO event → handleCryptoPaymentConfirmed()
     * 7. TPV transitions to Success state
     *
     * **Supported Cryptos:**
     * BTC, ETH, USDT, USDC, DAI, SOL, AVAX, XRP, TRX, ALGO, DASH, BCH
     *
     * **Important:**
     * - Crypto payments ALWAYS go online (no offline support)
     * - No card details are captured (payment is done via customer's wallet)
     * - Backend creates a "fast order" if no orderId is provided
     *
     * @param totalAmount Formatted total amount string (e.g., "55.00")
     */
    fun processCryptoPayment(totalAmount: String) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        financialOperationStarted = true
        negativeOutcomeEvidence = null
        Timber.d("🪙 [Crypto Payment] Processing crypto payment: \$$totalAmount")

        // 🛡️ Tag the in-flight crypto payment for Crashlytics context.
        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setPaymentContext(
            processor = "B4BIT",
            method = "CRYPTO",
            merchantId = _currentMerchant.value?.merchantAccountId,
            amount = totalAmount,
            orderId = getOrderIdForFlow(),
            attemptId = sessionSnapshot.paymentAttemptId,
        )

        // 🛡️ IDEMPOTENCY KEY (2026-04-08): Generate UUID for this crypto payment attempt
        ensurePaymentAttemptId()

        viewModelScope.launch {
            try {
                // 🛑 C.5: mismo ancla que el efectivo — el QR del cliente es dinero en camino.
                if (!puedeArrancarEfectivoOCripto()) return@launch
                // Get current payment context from SelectingMerchant state BEFORE changing state
                val currentState = _state.value as? PaymentState.SelectingMerchant
                    ?: throw IllegalStateException("Invalid state for crypto payment. Expected SelectingMerchant, got: ${_state.value}")

                // 🧾 Keep snapshot aligned with UI state before crypto processing
                updateSessionSnapshot(
                    reason = "processCryptoPayment",
                    amountOverride = currentState.subtotal,
                    tipOverride = currentState.tipAmount,
                    ratingOverride = currentState.rating
                )

                // 🔐 SESSION VALIDATION: Prevent payment if session expired
                val venueId = authRepository.getVenueId()
                val staffId = authRepository.getStaffId()

                if (venueId.isNullOrBlank() || staffId.isNullOrBlank()) {
                    Timber.w("⚠️ [Crypto Payment] No session - venueId=$venueId, staffId=$staffId")
                    _state.value = PaymentState.Error(
                        message = "Tu sesión expiró.\n\nPor favor inicia sesión de nuevo.",
                        canRetry = false
                    )
                    return@launch
                }

                currentVenueId = venueId
                currentStaffId = staffId

                // ⭐ CRITICAL: Validate shift is open before processing payment
                // ⚡ Turnos desactivados = CERO red. Este fetch corria ANTES de preguntar
                // isShiftSystemEnabled() y un socket medio muerto congelo "iniciar pago"
                // 22s EN SILENCIO (bug real 2026-08-08) — esta fase no tiene vigilante.
                // AngelPay hace el gate desde 2026-05-20; paridad nunca portada a Blumon.
                val currentShift = if (shiftRepository.isShiftSystemEnabled()) resolveCurrentShiftForPayment(currentVenueId!!).shift else null

                if (shiftRepository.isShiftSystemEnabled()) {
                    if (currentShift == null || currentShift.status != com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN) {
                        Timber.w("⚠️ [Crypto Payment] No active shift - cannot process payment")
                        _state.value = PaymentState.Error(
                            message = "No hay caja abierta.\n\n" +
                                     "Abre la caja para procesar pagos.",
                            context = null,
                            showOpenShiftButton = true
                        )
                        return@launch
                    }
                    currentShiftId = currentShift.id
                    Timber.d("✅ [Crypto Payment] Shift validation passed: ${currentShift.id}")
                } else {
                    currentShiftId = null
                    Timber.i("ℹ️ [Crypto Payment] Shift system disabled - bypassing shift check")
                }

                // Transition to GeneratingCryptoQR state (shows loading)
                _state.value = PaymentState.GeneratingCryptoQR(
                    subtotal = currentState.subtotal,
                    tipAmount = currentState.tipAmount,
                    totalAmount = currentState.totalAmount,
                    rating = currentState.rating
                )

                // Get device serial number for terminal attribution
                val deviceSerial = secureStorage.getSerialNumber() ?: "UNKNOWN"

                // Convert amounts to centavos for API
                val amountCentavos = try {
                    (java.math.BigDecimal(currentState.totalAmount.replace(",", "")) * java.math.BigDecimal(100)).toInt()
                } catch (e: Exception) {
                    Timber.e(e, "❌ [Crypto Payment] Failed to parse amount: ${currentState.totalAmount}")
                    throw IllegalStateException("Monto inválido: ${currentState.totalAmount}")
                }

                val tipCentavos = try {
                    val tip = currentState.tipAmount.replace(",", "")
                    if (tip.isBlank() || tip == "0") 0
                    else (java.math.BigDecimal(tip) * java.math.BigDecimal(100)).toInt()
                } catch (e: Exception) {
                    0 // Default to 0 if tip parsing fails
                }

                val cryptoOrderId = getOrderIdForFlow()
                val cryptoOrderNumber = getOrderNumberForFlow()

                Timber.d("🪙 [Crypto Payment] Calling backend to initiate crypto payment")
                Timber.d("   💰 Amount: $amountCentavos centavos, Tip: $tipCentavos centavos")
                Timber.d("   📦 Order: ${cryptoOrderId ?: "Fast payment"}")

                // Call backend API to initiate crypto payment
                val request = com.jaac.avoqado_tpv.core.data.network.CryptoPaymentRequest(
                    amount = amountCentavos,
                    tip = if (tipCentavos > 0) tipCentavos else null,
                    staffId = staffId,
                    orderId = cryptoOrderId,
                    orderNumber = cryptoOrderNumber,
                    deviceSerialNumber = deviceSerial
                )

                val cryptoKey = currentCryptoOperationKey ?: com.jaac.avoqado_tpv.core.util.CuidV1.next().also { currentCryptoOperationKey = it }
                val cryptoData = shiftRepository.iniciarCriptoDurable(venueId, request.copy(idempotencyKey = cryptoKey),
                    terminalRequestId = _socketRequestId)

                Timber.i("✅ [Crypto Payment] B4Bit order created: requestId=${cryptoData.requestId}")
                Timber.d("   🔗 Payment URL: ${cryptoData.paymentUrl}")
                Timber.d("   ⏰ Expires in: ${cryptoData.expiresInSeconds}s")

                // Store request ID for matching Socket.IO callback
                currentCryptoRequestId = cryptoData.requestId

                // Transition to AwaitingCryptoPayment state (shows QR code)
                _state.value = PaymentState.AwaitingCryptoPayment(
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
                    cryptoSymbol = cryptoData.cryptoSymbol
                )

                Timber.i("🪙 [Crypto Payment] Now waiting for B4Bit webhook callback...")
                Timber.i("   📡 Socket.IO will receive CryptoPaymentConfirmed event when customer pays")

            } catch (e: IllegalStateException) {
                Timber.e(e, "❌ [Crypto Payment] Invalid state or missing context")
                _state.value = PaymentState.Error(
                    message = "Error procesando pago crypto:\n\n${e.message}",
                    context = null,
                    canRetry = false
                )
            } catch (e: Exception) {
                Timber.e(e, "❌ [Crypto Payment] Unexpected error")
                _state.value = PaymentState.Error(
                    message = "Error inesperado procesando pago crypto:\n\n${e.message}",
                    context = createPaymentContext(),
                    canRetry = true
                )
            }
        }
    }

    /**
     * 🪙 Cancel pending crypto payment
     *
     * Called when user taps "Cancel" on QR screen or when timeout occurs.
     * Notifies backend to cancel the B4Bit order (if possible).
     *
     * @param reason Optional reason for cancellation (for logging)
     */
    fun cancelCryptoPayment(reason: String? = null) {
        Timber.i("🪙 [Crypto Payment] Cancelling crypto payment: ${currentCryptoRequestId ?: "no request ID"}")

        val currentState = _state.value
        if (currentState !is PaymentState.AwaitingCryptoPayment && currentState !is PaymentState.GeneratingCryptoQR) {
            Timber.w("🪙 [Crypto Payment] Cannot cancel - not in crypto state: $currentState")
            return
        }

        viewModelScope.launch {
            try {
                // Notify backend to cancel (best effort - payment may still complete)
                currentCryptoRequestId?.let { requestId ->
                    val venueId = authRepository.getVenueId() ?: return@let
                    val cancelRequest = com.jaac.avoqado_tpv.core.data.network.CancelCryptoPaymentRequest(
                        requestId = requestId,
                        reason = reason ?: "User cancelled"
                    )
                    val response = apiService.cancelCryptoPayment(venueId, cancelRequest)
                    if (response.isSuccessful) {
                        Timber.d("✅ [Crypto Payment] Cancel request sent to backend")
                    } else {
                        Timber.w("⚠️ [Crypto Payment] Failed to cancel on backend: ${response.code()}")
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "⚠️ [Crypto Payment] Error cancelling on backend (proceeding anyway)")
            }

            // Clear state regardless of backend response
            currentCryptoRequestId = null

            // Return to SelectingMerchant state with previous values
            val subtotal = when (currentState) {
                is PaymentState.AwaitingCryptoPayment -> currentState.subtotal
                is PaymentState.GeneratingCryptoQR -> currentState.subtotal
                else -> sessionSnapshot.amount.toPlainString()
            }
            val tipAmount = when (currentState) {
                is PaymentState.AwaitingCryptoPayment -> currentState.tipAmount
                is PaymentState.GeneratingCryptoQR -> currentState.tipAmount
                else -> sessionSnapshot.tip.toPlainString()
            }
            val totalAmount = when (currentState) {
                is PaymentState.AwaitingCryptoPayment -> currentState.totalAmount
                is PaymentState.GeneratingCryptoQR -> currentState.totalAmount
                else -> (sessionSnapshot.amount + sessionSnapshot.tip).toPlainString()
            }
            val rating = when (currentState) {
                is PaymentState.AwaitingCryptoPayment -> currentState.rating
                is PaymentState.GeneratingCryptoQR -> currentState.rating
                else -> sessionSnapshot.rating
            }

            _state.value = PaymentState.SelectingMerchant(
                subtotal = subtotal,
                tipAmount = tipAmount,
                totalAmount = totalAmount,
                rating = rating,
                motivoSinTarjeta = motivoSinTarjeta(),
            )

            Timber.i("🪙 [Crypto Payment] Returned to SelectingMerchant state")
        }
    }

    /**
     * 🪙 Handle crypto payment timeout
     *
     * Called when the QR screen countdown reaches zero.
     * Same behavior as cancel but with "timeout" reason.
     */
    fun handleCryptoTimeout() {
        Timber.w("🪙 [Crypto Payment] Payment timed out - customer did not complete payment")
        cancelCryptoPayment(reason = "Timeout - customer did not pay")

        // Show error message (UI will show this after cancelCryptoPayment returns to SelectingMerchant)
        _state.value = PaymentState.Error(
            message = "El tiempo de pago expiró.\n\nEl cliente no completó el pago crypto a tiempo.",
            context = createPaymentContext(),
            canRetry = true
        )
    }

    /**
     * 🥝 KIOSK CASH: Staff confirms they received cash payment
     *
     * Called when staff enters PIN and confirms they received the cash.
     * This ACTUALLY records the payment to backend (deferred from processCashPayment).
     *
     * **Flow:**
     * 1. Customer selects "Efectivo" → AwaitingCashConfirmation state
     * 2. Staff sees amount on screen + printed receipt
     * 3. Staff collects cash from customer
     * 4. Staff enters PIN → This function is called
     * 5. Payment is recorded to backend → Success state
     *
     * **Security:**
     * - Only callable from AwaitingCashConfirmation state
     * - Staff must already be authenticated (PIN validated in UI layer)
     *
     * @param confirmedByStaffId Optional: The staff ID who confirmed (for audit trail)
     */
    fun confirmCashPayment(confirmedByStaffId: String? = null) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        Timber.i("🥝 [KIOSK CASH] Staff confirmed cash payment received")

        val currentState = _state.value as? PaymentState.AwaitingCashConfirmation
        if (currentState == null) {
            Timber.e("❌ [KIOSK CASH] Invalid state for confirmCashPayment. Expected AwaitingCashConfirmation, got: ${_state.value}")
            _state.value = PaymentState.Error(
                message = "Error interno: Estado inválido para confirmar pago.",
                context = null,
                canRetry = false
            )
            return
        }

        // 🔴 MISMO CANDADO que processCashPayment: aquí el PIN puede tocarse dos veces
        // mientras el POST viaja, y cada toque registraría su propio cobro.
        if (!cobroEnEfectivoEnVuelo.compareAndSet(false, true)) {
            Timber.w("🥝 [KIOSK CASH] Toque ignorado: ya hay un cobro en efectivo en vuelo | attempt=${sessionSnapshot.paymentAttemptId}")
            return
        }

        // 🛡️ IDEMPOTENCY KEY: reuse the one from processCashPayment() if still present,
        // otherwise generate a new one (safety net for reset edge cases)
        val attemptId = ensurePaymentAttemptId()

        viewModelScope.launch {
            try {
                // 🧾 Keep snapshot aligned with UI state before recording kiosk cash
                updateSessionSnapshot(
                    reason = "confirmCashPayment",
                    amountOverride = currentState.subtotal,
                    tipOverride = currentState.tipAmount,
                    ratingOverride = currentState.rating
                )

                _state.value = PaymentState.Processing("Registrando pago confirmado...", esEfectivo = true)

                // 🥝 KIOSK CASH ATTRIBUTION LOGIC:
                // - If kiosk session exists → commission/tip goes to SESSION user
                // - If no kiosk session → commission/tip goes to PIN-confirming staff
                // PIN is always required to confirm cash receipt, but attribution is separate
                val effectiveStaffId = if (!sessionSnapshot.socketProcessedByStaffId.isNullOrBlank()) {
                    Timber.i("📡 [SOCKET CASH] Using socket staff for attribution: ${sessionSnapshot.socketProcessedByStaffId}")
                    sessionSnapshot.socketProcessedByStaffId!!
                } else if (sessionSnapshot.isKioskPayment && !sessionSnapshot.kioskStaffId.isNullOrBlank()) {
                    Timber.i("🥝 [KIOSK CASH] Using SESSION staff for attribution: ${sessionSnapshot.kioskStaffId}")
                    Timber.i("   👤 Confirmed by: ${confirmedByStaffId ?: "unknown"} (for audit only)")
                    sessionSnapshot.kioskStaffId!!  // Session user gets commission/tip
                } else {
                    Timber.i("🥝 [KIOSK CASH] No kiosk session - using PIN staff for attribution: ${confirmedByStaffId ?: currentStaffId}")
                    confirmedByStaffId ?: currentStaffId!!  // PIN staff gets attribution
                }

                Timber.d("🥝 [KIOSK CASH] Recording confirmed payment to backend")
                Timber.d("   💵 Subtotal: ${currentState.subtotal}, Tip: ${currentState.tipAmount}, Total: ${currentState.totalAmount}")
                Timber.d("   👤 Attribution (processedById): $effectiveStaffId")

                // Create payment context (same as processCashPayment)
                val context = if (currentState.orderId != null) {
                    buildOrderPaymentContext(
                        staffId = effectiveStaffId,  // 🥝 Session staff for commission/tip
                        merchantAccountId = null,  // Cash has no processor
                        blumonSerial = ""
                    ).copy(idempotencyKey = attemptId)
                } else {
                    buildFastPaymentContext(
                        staffId = effectiveStaffId,  // 🥝 Session staff for commission/tip
                        merchantAccountId = null,
                        blumonSerial = ""
                    ).copy(idempotencyKey = attemptId)
                }

                val cashReference = referenciaDeEfectivo(attemptId, prefijo = "CASH-KIOSK-")

                // Record payment to backend
                // 🔴 NonCancellable: si el proceso muere/la pantalla se abandona a media
                // espera, la llamada NO debe abortarse a medio camino — sin esto el cobro
                // puede saltarse la cola offline por completo.
                val result = withContext(NonCancellable) {
                    recordPaymentUseCase(
                        context = context,
                        cardDetails = CardDetails.CASH,
                        authorizationNumber = "EFECTIVO-CONFIRMADO",
                        referenceNumber = cashReference
                    )
                }

                result.onSuccess { receipt ->
                    Timber.d("✅ [KIOSK CASH] Payment successfully recorded to backend")
                    Timber.d("   🧾 Payment ID: ${receipt.paymentId}")

                    // Load order data for success screen
                    val orderData = loadOrderData(currentState.orderId)

                    _state.value = PaymentState.Success(
                        authCode = "EFECTIVO",
                        amount = currentState.totalAmount,
                        tipAmount = currentState.tipAmount,
                        rating = currentState.rating,
                        receipt = receipt,
                        cardDetails = CardDetails.CASH,
                        referenceNumber = cashReference,
                        orderId = currentState.orderId,
                        orderNumber = currentState.orderNumber,
                        orderItems = orderData?.items,
                        remainingBalance = orderData?.remainingBalance,
                        discountAmount = orderData?.discountAmount?.toPlainString()
                    )

                    Timber.i("💚 [KIOSK CASH] Staff-confirmed cash payment completed successfully")

                }.onFailure { error ->
                    if ((com.jaac.avoqado_tpv.features.payment.domain.usecase.CashAdmissionRejectedException.identifica(error) ||
                        error is com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException)) {
                        _state.value = PaymentState.Error(message = if (error is com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException)
                            error.message ?: "Consulta la venta guardada." else "No se guardó el cobro: ${error.message}", canRetry = false)
                        return@onFailure
                    }
                    Timber.e(error, "❌ [KIOSK CASH] Failed to record confirmed payment")
                    Timber.w("💾 [Offline Queue] Queueing KIOSK CASH payment for retry | ref=$cashReference")

                    // 🔴 La fila de la cola nace del contexto CONGELADO, nunca del estado vivo
                    // (2ª auditoría de Codex, 2026-09-07). Cuando esta línea corre, el registro ya
                    // esperó al servidor: un `resetPayment()` a media espera deja la sesión en
                    // $0.00, sin seriales y sin socket, y la fila nacía así — con el cobro YA hecho.
                    // Todo lo que necesita (monto, propina, turno, orden, split, llave, seriales,
                    // aparato y el enlace del arbitraje) viaja dentro de `context`, construido ANTES
                    // de tocar la red. Ver `QueuedPayment.desdeContexto`.
                    val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment.desdeContexto(
                        context = context,
                        orderNumber = currentState.orderNumber,
                        cardDetails = CardDetails.CASH,
                        authorizationNumber = "EFECTIVO-CONFIRMADO",
                        referenceNumber = cashReference,
                        error = error,
                    )

                    val queueResult = paymentQueueRepository.enqueue(queuedPayment)
                    queueResult.onSuccess {
                        Timber.i("✅ [Offline Queue] KIOSK CASH payment queued successfully | ref=$cashReference")
                        // 🔴 Hueco 2: mismo kick que el camino de tarjeta (ver handleOfflineQueueOutcome).
                        runCatching { PaymentSyncScheduler.runNow(appContext) }
                        val orderData = loadOrderData(currentState.orderId)

                        _state.value = PaymentState.Success(
                            authCode = "EFECTIVO",
                            amount = currentState.totalAmount,
                            tipAmount = currentState.tipAmount,
                            rating = currentState.rating,
                            receipt = null, // Pending backend sync
                            cardDetails = CardDetails.CASH,
                            referenceNumber = cashReference,
                            orderId = currentState.orderId,
                            orderNumber = currentState.orderNumber,
                            orderItems = orderData?.items,
                            remainingBalance = orderData?.remainingBalance,
                            discountAmount = orderData?.discountAmount?.toPlainString()
                        )
                    }.onFailure { queueError ->
                        Timber.e(queueError, "❌ [Offline Queue] Failed to queue KIOSK CASH payment - CRITICAL")
                        // 🔴 Fix round 1: same reasoning as the non-kiosk cash sibling above —
                        // already a real (non-silent) Error, just missing the supervisor-visible
                        // telemetry/reference thread the card path already has.
                        reportRecordingLost(
                            queuedPayment = queuedPayment,
                            recordError = error,
                            queueError = queueError,
                            orderIdForFlow = currentState.orderId
                        )
                        _state.value = PaymentState.Error(
                            message = "Error registrando pago confirmado:\n\n${error.message ?: "Error desconocido"}",
                            // 🔴 a1ff27: igual que el efectivo de arriba: reintentar es registrar, nunca la tarjeta.
                            context = RetryContext(
                                amount = currentState.subtotal,
                                tipAmount = currentState.tipAmount,
                                rating = currentState.rating,
                                merchantAccountId = null,
                                flowOrigin = sessionSnapshot.flowOrigin,
                                orderId = currentState.orderId,
                                orderNumber = currentState.orderNumber,
                                reintentoDeEfectivo = com.jaac.avoqado_tpv.features.payment.domain.ReintentoDeEfectivo.KIOSCO,
                            ),
                            canRetry = true
                        )
                    }
                }

            } catch (e: CancellationException) {
                // CancellationException es RuntimeException en Kotlin: relanzar ANTES del
                // catch(Exception) general, o se traga y rompe la cancelacion estructurada.
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [KIOSK CASH] Unexpected error during confirmation")
                _state.value = PaymentState.Error(
                    message = "Error inesperado:\n\n${e.message}",
                    context = null,
                    canRetry = false
                )
            } finally {
                cobroEnEfectivoEnVuelo.set(false)
            }
        }
    }

    /**
     * 🥝 KIOSK CASH: Cancel pending cash payment (customer left without paying)
     *
     * Called when:
     * - Staff presses "Cancelar" on the confirmation screen
     * - 3-minute timeout expires without confirmation
     * - Customer decides not to pay in cash
     *
     * **Security:**
     * - Only callable from AwaitingCashConfirmation state
     * - No backend call needed (payment was never recorded)
     */
    fun cancelCashPayment() {
        Timber.i("🥝 [KIOSK CASH] Cancelling pending cash payment")

        val currentState = _state.value as? PaymentState.AwaitingCashConfirmation
        if (currentState == null) {
            Timber.w("⚠️ [KIOSK CASH] cancelCashPayment called in invalid state: ${_state.value}")
            return
        }

        Timber.d("🥝 [KIOSK CASH] Cancelled payment: Total=${currentState.totalAmount}, OrderId=${currentState.orderId}")

        // Return to cancelled state
        // Since payment was never recorded, we can simply cancel
        _state.value = PaymentState.Cancelled
        Timber.i("🚫 [KIOSK CASH] Cash payment cancelled - no backend record created")
    }

    /**
     * Cancel payment (remove card)
     */
    fun cancelPayment() {
        if (cortarLaDevolucionDelMotor()) return
        if (cortarLaVentaDelMotor(::cancelarElPagoComoHoy)) return  // K13: la venta del motor viva sólo se corta; su final lo pinta el flujo
        cancelarElPagoComoHoy()
    }

    /** Lo de hoy de «Cancelar». Ronda 1 (D): también a donde va un corte limpio de la venta del motor, sin un segundo toque. */
    private fun cancelarElPagoComoHoy() {
        if (authorizationUnresolved) { showUnresolvedAuthorization(); return }
        cancelMerchantSelectionPreparation("cancelPayment")
        stopPhaseObserver()
        viewModelScope.launch {
            if (authorizationUnresolved || authorizationApproved) { showUnresolvedAuthorization(); return@launch }
            if (!initializationManager.lectorDelMotor()) stopDetectCardUseCase.runInfallible(StopDetectCardParams())  // K13: el motor no usa el SDK
            if (authorizationUnresolved || authorizationApproved) { showUnresolvedAuthorization(); return@launch }
            _isPaymentInProgress.value = false  // 🚦 Release guard
            // 📒 [Libreta] Only a row still in PREPARANDO can be discarded by a user cancel —
            // once AUTORIZANDO, the outcome is unknown and the row must survive (spec §4.2).
            val attemptId = sessionSnapshot.paymentAttemptId
            val safelyDiscarded = if (attemptId != null) descartarAntesDelCobro(attemptId, "user_cancel")
                else !financialOperationStarted
            if (authorizationUnresolved || authorizationApproved) { showUnresolvedAuthorization(); return@launch }
            negativeOutcomeEvidence = if (safelyDiscarded) "PRE_AUTHORIZATION" else negativeOutcomeEvidence
            if (negativeOutcomeEvidence == null) {
                // A failed CAS/write is not proof; preserve this identity through reset too.
                financialOperationStarted = true
                authorizationUnresolved = true
                showUnresolvedAuthorization()
                return@launch
            }
            // 🛡️ Clear idempotency keys so the next attempt generates a fresh one
            updateSessionSnapshot(
                reason = "cancelPayment",
                selectedMsiMonthsClear = true,
                paymentAttemptIdClear = true,
                refundAttemptIdClear = true
            )
            ventaLocal = null
            _state.value = PaymentState.Cancelled
            Timber.d("🚫 Payment cancelled by user")
            chipOnlyOnNextDetect = false  // un cancel no debe heredar el lector recortado a la siguiente venta
        }
    }

    /**
     * Reset payment state to idle (ONLY for cancel/success).
     *
     * ⚠️ WARNING: Do NOT use this for error retry!
     * Use retryPayment() instead to preserve user's entered data.
     */
    fun resetPayment() {
        if (authorizationUnresolved) {
            val attemptId = sessionSnapshot.paymentAttemptId
            if (!authorizationReturned || authorizationApproved || attemptId == null || sessionSnapshot.refundContext != null) {
                showUnresolvedAuthorization()
                return
            }
            val venueId = currentVenueId
            val requestId = _socketRequestId
            viewModelScope.launch {
                val resolution = blumonAttemptResolver.current(venueId, attemptId)
                // The kiosk keeps this ViewModel alive. A suspended read must never reset a newer sale.
                if (sessionSnapshot.paymentAttemptId != attemptId || currentVenueId != venueId ||
                    _socketRequestId != requestId || !authorizationReturned || authorizationApproved) return@launch
                val resolved = resolution.state == com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver.State.RELEASED ||
                    resolution.state == com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver.State.RECORDED
                if (!resolved || resolution.row?.terminalPaymentRequestId != requestId) {
                    showUnresolvedAuthorization()
                    return@launch
                }
                authorizationUnresolved = false
                // Recovery already owns the durable POS result. Exiting must not invent a cancellation,
                // PRE_AUTHORIZATION evidence or a second outcome for a payment already recorded.
                _socketRequestId = null
                resetPayment()
            }
            return
        }
        val hadApprovedAuthorization = authorizationApproved
        authorizationApproved = false
        authorizationReturned = false
        cancelMerchantSelectionPreparation("resetPayment")
        stopPhaseObserver()
        cancelarCierreDelCobroRemoto()
        if (!hadApprovedAuthorization && _paymentSource == "SOCKET" && _socketRequestId != null) {
            val requestId = _socketRequestId!!
            // 🛑 H.3: al salir sale UN solo desenlace, y con la evidencia del ÚLTIMO intento: tras un rechazo
            // acreditado eso es `failed + PROCESSOR_DECLINED` aunque el cajero salga por «Cancelar».
            emitirDesenlaceNegativo(requestId, statusPreferido = "cancelled", mensaje = "Pago cancelado en la terminal")
            Timber.i("📡 [Socket-Payment] Emitted final outcome from resetPayment for requestId=$requestId")
        }

        ventaLocal = null
        folioDelCobro = null  // 🧾 P4: la pantalla lo vuelve a dar al arrancar el siguiente cobro
        _state.value = PaymentState.Idle
        _isPaymentInProgress.value = false  // 🚦 Release payment guard
        chipOnlyOnNextDetect = false  // el siguiente cobro arranca con el lector completo
        isSkipReviewFlow = false
        propinaYaElegida = null  // 🪑 D9: el siguiente cobro vuelve a preguntar la propina
        _flowOrigin.value = PaymentFlowOrigin.FAST

        // 📸 «Nuevo Pago»: la pantalla olvida sus ranuras; lo ya encolado se sube solo (no se borra nada).
        _isPortabilidad.value = false
        proofSlots.reset()
        _serialNumber = null
        _categoryName = null

        // Termina sólo el gesto UI. Su operación/fila sigue conciliándose por su solicitud original.
        currentCryptoOperationKey = null
        currentCryptoRequestId = null

        // 📡 Clear socket payment source
        _paymentSource = null
        _socketRequestId = null
        negativeOutcomeEvidence = null
        financialOperationStarted = false

        // 🔄 Clear merchant retry state (prevents stuck loading overlay)
        _merchantSwitchingLoading.value = false
        _merchantSwitchMessage.value = null

        // 🧭 Clear routing eligibility so the next charge re-evaluates from scratch (no stale filter/banner)
        _merchantRouting.value = null

        // 🔄 Clear pending receipt retry so a stale reconnect handler can't fire for the next payment
        pendingReceiptRetry = null

        updateSessionSnapshot(
            reason = "resetPayment",
            amountOverride = "0.00",
            tipOverride = "0.00",
            ratingOverride = null,
            kioskModeOverride = false,
            kioskStaffIdOverride = null,
            socketProcessedByStaffIdClear = true,
            refundContextClear = true,
            verificationContextClear = true,
            track2Clear = true,
            emvIssuerCountryClear = true,
            selectedMsiMonthsClear = true,
            // 🛡️ Clear idempotency keys so the next attempt generates fresh ones
            paymentAttemptIdClear = true,
            refundAttemptIdClear = true
        )
        Timber.d("🔄 Payment state reset (cleared payment-level context)")
    }

    /**
     * Create immutable RetryContext from current ViewModel state.
     *
     * **Philosophy (Toast/Square pattern):**
     * Snapshot the current transaction data to enable smart retry.
     * If payment fails, context can be restored without losing user input.
     *
     * @return RetryContext with amount, tip, rating, merchant, and order context
     */
    private fun createPaymentContext(): RetryContext {
        val session = sessionSnapshot
        val split = getSplitContextForFlow()
        val context = RetryContext(
            amount = session.amount.toPlainString(),
            tipAmount = session.tip.toPlainString(),
            rating = session.rating,
            merchantAccountId = session.merchantAccountId,  // Backend CUID (may be null for cash)
            merchantLocalId = session.merchantLocalId,  // 🆕 Local ID fallback for merchants without backend CUID
            flowOrigin = session.flowOrigin,
            // 🆕 Order context (FIX: preserve order data for retry)
            orderId = session.orderContext?.orderId,
            orderNumber = session.orderContext?.orderNumber,
            splitType = split?.type?.value,
            equalPartsPartySize = split?.equalPartsPartySize,
            equalPartsPayedFor = split?.equalPartsPayedFor,
            paidProductIds = split?.paidProductIds,
            selectedMsiMonths = session.selectedMsiMonths
        )
        Timber.d("📸 [Context Snapshot] amount=${context.amount} | tip=${context.tipAmount} | rating=${context.rating} | merchant_cuid=${context.merchantAccountId ?: "NULL"} | local_id=${context.merchantLocalId}")
        Timber.d("📸 [Context Snapshot] orderId=${context.orderId} | orderNumber=${context.orderNumber} | splitType=${context.splitType}")
        Timber.d("📸 [Context Snapshot] isValid=${context.isValid()} | isOrderPayment=${context.isOrderPayment()}")
        return context
    }

    /**
     * Build FastPayment context using PaymentSession snapshot (read-only refactor step).
     */
    private fun buildFastPaymentContext(
        staffId: String,
        merchantAccountId: String?,
        blumonSerial: String,
        blumonOperationNumber: Int? = null
    ): PaymentContext.FastPayment {
        val session = sessionSnapshot
        val verification = session.verificationContext
        return PaymentContext.FastPayment(
            venueId = currentVenueId,
            staffId = staffId,
            shiftId = currentShiftId,
            amount = session.amount,
            tip = session.tip,
            rating = session.rating,
            merchantAccountId = merchantAccountId,
            blumonSerialNumber = blumonSerial,
            deviceSerialNumber = secureStorage.getSerialNumber(),
            // 🛡️ Idempotency key: generated in startPayment/processCashPayment/etc., reused across retries
            idempotencyKey = session.paymentAttemptId,
            // 📡 POS→TPV arbitration link — closes the TerminalPaymentRequest row server-side
            terminalPaymentRequestId = _socketRequestId,
            orderReference = verification?.orderReference,
            verificationPhotos = verification?.photos ?: emptyList(),
            verificationBarcodes = verification?.barcodes?.map { it.barcode } ?: emptyList(),
            blumonOperationNumber = blumonOperationNumber,
            // 📸 NON-BLOCKING PROOF-OF-SALE: Send serialized item metadata for PENDING verification
            isPortabilidad = _isPortabilidad.value,
            serialNumbers = listOfNotNull(_serialNumber), // ICCID(s) from scanned SIMs
        )
    }

    /**
     * Build OrderPayment context using PaymentSession snapshot (read-only refactor step).
     */
    private fun buildOrderPaymentContext(
        staffId: String,
        merchantAccountId: String?,
        blumonSerial: String,
        blumonOperationNumber: Int? = null
    ): PaymentContext.OrderPayment {
        val session = sessionSnapshot
        val orderId = getOrderIdForFlow() ?: error("OrderPayment requires orderId")
        val split = getSplitContextForFlow()
        val splitType = split?.type ?: SplitType.FULLPAYMENT

        val amount = getAmountForFlow().toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val tip = getTipForFlow().toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO

        return PaymentContext.OrderPayment(
            venueId = currentVenueId,
            staffId = staffId,
            shiftId = currentShiftId,
            orderId = orderId,
            amount = amount,
            tip = tip,
            rating = getRatingForFlow(),
            merchantAccountId = merchantAccountId,
            blumonSerialNumber = blumonSerial,
            deviceSerialNumber = secureStorage.getSerialNumber(),
            // 🛡️ Idempotency key: generated in startPayment/processCashPayment/etc., reused across retries
            idempotencyKey = session.paymentAttemptId,
            // 📡 POS→TPV arbitration link — closes the TerminalPaymentRequest row server-side
            terminalPaymentRequestId = _socketRequestId,
            splitType = splitType,
            paidProductIds = split?.paidProductIds ?: emptyList(),
            equalPartsPartySize = split?.equalPartsPartySize,
            equalPartsPayedFor = split?.equalPartsPayedFor,
            blumonOperationNumber = blumonOperationNumber,
            // 📸 NON-BLOCKING PROOF-OF-SALE: Send serialized item metadata for PENDING verification
            isPortabilidad = _isPortabilidad.value,
            serialNumbers = listOfNotNull(_serialNumber),
        )
    }

    /**
     * Build RefundPayment context using PaymentSession snapshot (read-only refactor step).
     */
    private fun buildRefundPaymentContext(): PaymentContext.RefundPayment? {
        val session = sessionSnapshot
        val base = session.refundContext ?: return null

        val venueId = if (!currentVenueId.isNullOrBlank()) currentVenueId else base.venueId
        val staffId = if (!currentStaffId.isNullOrBlank()) currentStaffId else base.staffId
        val shiftId = currentShiftId ?: base.shiftId
        val refundAttemptId = session.refundAttemptId ?: ensureRefundAttemptId()

        return base.copy(
            venueId = venueId,
            staffId = staffId,
            shiftId = shiftId,
            idempotencyKey = refundAttemptId,
        )
    }

    /**
     * hz:6e9bf65f:D1: los botones de un aviso siguen a la vista un instante tras el primer toque. El segundo no cuenta: «Reintentar» y
     * luego «Cobrar en Efectivo» dejaban los dos cobros con el mismo folio.
     */
    private fun yaNoEsElAviso(context: RetryContext?): Boolean =
        (context != null && _state.value !is PaymentState.Error).also { if (it) Timber.w("👆 [Payment] Segundo toque en un aviso que ya se atendió: se ignora") }

    /**
     * Convert an error state with preserved context into cash payment fallback.
     *
     * Used by PaymentErrorContent when offline card flow offers "Cobrar en Efectivo".
     */
    fun processCashPaymentFromError(context: RetryContext?) {
        if (authorizationUnresolved) { showUnresolvedAuthorization(); return }
        if (yaNoEsElAviso(context)) return
        Timber.i("💵 [Error Fallback] Requested cash fallback from error | context=$context")

        if (context == null || !context.isValid()) {
            Timber.w("⚠️ [Error Fallback] Missing/invalid context - resetting payment flow")
            resetPayment()
            return
        }

        returnToSelectingMerchantFromError(context)
        processCashPayment(context.amount)
    }

    /**
     * Smart retry with preserved context (Toast/Square/Stripe pattern).
     *
     * **Philosophy:**
     * When payment fails (card timeout, declined, SDK error), user should
     * NEVER have to re-enter amount, tip, rating, or merchant selection.
     *
     * **Flow:**
     * 1. User enters $50 + 10% tip + 5★ rating
     * 2. Card times out during payment
     * 3. Error state preserves context
     * 4. User taps "Reintentar"
     * 5. → Restore context (amount/tip/rating/merchant)
     * 6. → Go directly to ConfiguringKernel → DetectingCard
     * 7. User presents card again (NO re-entering data!)
     *
     * **Called from:** PaymentErrorContent when user taps "Reintentar"
     *
     * @param context Preserved payment data from Error state
     */
    fun retryPayment(context: RetryContext?) {
        seIntentoCobrar = true  // D36: cualquier entrada al dinero cuenta como intento, aunque luego no pase nada
        if (authorizationUnresolved) { showUnresolvedAuthorization(); return }
        if (yaNoEsElAviso(context)) return
        Timber.i("🔄 [Smart Retry] Called with context: $context")

        // 🚦 Release guard from failed attempt (allow startPayment to re-acquire it)
        _isPaymentInProgress.value = false

        if (context == null) {
            Timber.w("⚠️ [Retry] Context is NULL, resetting to idle")
            resetPayment()
            return
        }

        // 🔴 a1ff27: el cliente YA pagó en efectivo y lo que falló fue el REGISTRO. Reintentar es volver a
        // registrar ese efectivo por el mismo camino de «Cobrar en efectivo» (misma llave del intento, misma
        // referencia), nunca `startPayment`, que abre la TARJETA por el mismo importe: cobro doble.
        // Si la venta ya quedó guardada en la terminal (el registro guarda la fila ANTES de enviar), el registro lo dice
        // («La venta ya está guardada; no vuelvas a cobrarla») y no deja reintentar: la cola es la dueña de esa fila.
        // Un segundo toque (o uno tardío) no puede repintar los métodos mientras el primero registra: sólo se reintenta desde
        // el error y sin otro efectivo en camino (Codex r2). Sin esto, la tarjeta quedaba a un toque durante el registro.
        if (context.reintentoDeEfectivo != null &&
            (_state.value !is PaymentState.Error || cobroEnEfectivoEnVuelo.get())) {
            Timber.w("🔄 [Smart Retry] Efectivo: toque ignorado, ya se está registrando | estado=${_state.value::class.simpleName}")
            return
        }
        when (context.reintentoDeEfectivo) {
            com.jaac.avoqado_tpv.features.payment.domain.ReintentoDeEfectivo.EFECTIVO -> {
                Timber.i("🔄 [Smart Retry] Efectivo: se reintenta el REGISTRO, no se abre la tarjeta | attempt=${sessionSnapshot.paymentAttemptId}")
                processCashPaymentFromError(context)
                return
            }
            com.jaac.avoqado_tpv.features.payment.domain.ReintentoDeEfectivo.KIOSCO -> {
                // El empleado ya recibió el dinero: vuelve a la confirmación (misma llave del intento), sin imprimir otra vez.
                Timber.i("🔄 [Smart Retry] Kiosco: de vuelta a confirmar el efectivo | attempt=${sessionSnapshot.paymentAttemptId}")
                if (!context.isValid()) { resetPayment(); return }
                _state.value = PaymentState.AwaitingCashConfirmation(
                    subtotal = context.amount,
                    tipAmount = context.tipAmount,
                    totalAmount = calculateTotal(context.amount, context.tipAmount),
                    rating = context.rating,
                    orderId = context.orderId,
                    orderNumber = context.orderNumber,
                )
                return
            }
            null -> Unit
        }

        if (!context.isValid()) {
            Timber.w("⚠️ [Retry] Context is INVALID")
            Timber.w("   - amount: ${context.amount} (valid: ${context.amount.toBigDecimalOrNull()?.let { it > java.math.BigDecimal.ZERO }})")
            Timber.w("   - tipAmount: ${context.tipAmount}")
            Timber.w("   - rating: ${context.rating}")
            Timber.w("   - merchantAccountId: '${context.merchantAccountId ?: "null"}' (is null/blank: ${context.merchantAccountId?.isBlank() ?: true})")
            resetPayment()
            return
        }

        // Restore context to ViewModel state
        // Tip/rating handled via snapshot overrides below
        _flowOrigin.value = context.flowOrigin

        // 🧾 R78: la cuenta de un folio sólo vive en el servidor (ORDER, no SERIALIZED): reintentar tampoco la busca en el aparato.
        val retrySkipLocalValidation = context.flowOrigin == PaymentFlowOrigin.SERIALIZED || folioDelCobro != null
        val orderContextOverride = context.orderId?.let { orderId ->
            OrderContext(
                orderId = orderId,
                orderNumber = context.orderNumber,
                tableId = null,
                skipLocalOrderValidation = retrySkipLocalValidation
            )
        }

        val splitContextOverride = context.splitType?.let { splitType ->
            SplitContext(
                type = SplitType.fromValue(splitType),
                equalPartsPartySize = context.equalPartsPartySize,
                equalPartsPayedFor = context.equalPartsPayedFor,
                paidProductIds = context.paidProductIds ?: emptyList()
            )
        }

        Timber.d("🔄 [Smart Retry] Order context restored: orderId=${context.orderId} | orderNumber=${context.orderNumber} | splitType=${context.splitType}")

        // Restore merchant selection (if not cash payment)
        // ✅ CASH HANDLING: null merchantAccountId = cash payment (no merchant to restore)
        // 🆕 FIX: Try merchantAccountId first (backend CUID), fallback to merchantLocalId
        val merchant = context.merchantAccountId?.let { merchantCuid ->
            // Try to find by backend CUID
            _merchants.value.firstOrNull { it.merchantAccountId == merchantCuid }
        } ?: context.merchantLocalId?.let { localId ->
            // Fallback: Try to find by local ID (for fallback merchants without backend CUID)
            _merchants.value.firstOrNull { it.id == localId }
        }

        if (merchant != null) {
            _currentMerchant.value = merchant
            Timber.d("🔄 [Smart Retry] Merchant restored: ${merchant.displayName} (id=${merchant.id}, cuid=${merchant.merchantAccountId})")
        } else if (context.merchantAccountId == null && context.merchantLocalId == null) {
            Timber.d("🔄 [Smart Retry] Cash payment - no merchant to restore")
        } else {
            Timber.w("🔄 [Smart Retry] Merchant not found | cuid=${context.merchantAccountId} | localId=${context.merchantLocalId}")
            // 🆕 FIX: If merchant not found but we have merchants loaded, use first one as fallback
            if (_merchants.value.isNotEmpty()) {
                val fallbackMerchant = _merchants.value.first()
                _currentMerchant.value = fallbackMerchant
                Timber.w("🔄 [Smart Retry] Using fallback merchant: ${fallbackMerchant.displayName}")
            }
        }

        Timber.i("🔄 [Smart Retry] Restored context | amount=${context.amount} | tip=${context.tipAmount} | rating=${context.rating} | merchant=${_currentMerchant.value?.displayName ?: "NONE"} | orderId=${context.orderId ?: "null"}")
        updateSessionSnapshot(
            reason = "retryPayment",
            paymentAttemptIdClear = true,
            amountOverride = context.amount,
            tipOverride = context.tipAmount,
            ratingOverride = context.rating,
            orderContextOverride = orderContextOverride,
            splitContextOverride = splitContextOverride,
            selectedMsiMonthsOverride = context.selectedMsiMonths,
            selectedMsiMonthsClear = context.selectedMsiMonths == null
        )

        // ✅ Go directly to payment processing (skip amount/tip/rating steps)
        startPayment(context.amount)
    }

    fun returnToSelectingMerchantFromError(context: RetryContext?) {
        if (authorizationUnresolved || authorizationApproved) { showUnresolvedAuthorization(); return }
        if (yaNoEsElAviso(context)) return
        Timber.i("↩️ [Error Cancel] Returning to SelectingMerchant | context=$context")

        _isPaymentInProgress.value = false

        if (context == null || !context.isValid()) {
            Timber.w("⚠️ [Error Cancel] Context missing/invalid - resetting")
            resetPayment()
            return
        }

        _flowOrigin.value = context.flowOrigin

        // 🧾 R78: la cuenta de un folio sólo vive en el servidor (ORDER, no SERIALIZED): reintentar tampoco la busca en el aparato.
        val retrySkipLocalValidation = context.flowOrigin == PaymentFlowOrigin.SERIALIZED || folioDelCobro != null
        val orderContextOverride = context.orderId?.let { orderId ->
            OrderContext(
                orderId = orderId,
                orderNumber = context.orderNumber,
                tableId = null,
                skipLocalOrderValidation = retrySkipLocalValidation
            )
        }

        val splitContextOverride = context.splitType?.let { splitType ->
            SplitContext(
                type = SplitType.fromValue(splitType),
                equalPartsPartySize = context.equalPartsPartySize,
                equalPartsPayedFor = context.equalPartsPayedFor,
                paidProductIds = context.paidProductIds ?: emptyList()
            )
        }

        val merchant = context.merchantAccountId?.let { merchantCuid ->
            _merchants.value.firstOrNull { it.merchantAccountId == merchantCuid }
        } ?: context.merchantLocalId?.let { localId ->
            _merchants.value.firstOrNull { it.id == localId }
        }

        if (merchant != null) {
            _currentMerchant.value = merchant
            Timber.d("↩️ [Error Cancel] Merchant restored: ${merchant.displayName}")
        } else if (context.merchantAccountId == null && context.merchantLocalId == null) {
            Timber.d("↩️ [Error Cancel] Cash payment - no merchant to restore")
        } else if (_merchants.value.isNotEmpty()) {
            val fallbackMerchant = _merchants.value.first()
            _currentMerchant.value = fallbackMerchant
            Timber.w("↩️ [Error Cancel] Merchant not found - using fallback: ${fallbackMerchant.displayName}")
        }

        updateSessionSnapshot(
            reason = "error-cancel",
            // Only a proven negative card outcome starts a new attempt. Cash recording keeps its key.
            paymentAttemptIdClear = negativeOutcomeEvidence != null,
            amountOverride = context.amount,
            tipOverride = context.tipAmount,
            ratingOverride = context.rating,
            orderContextOverride = orderContextOverride,
            splitContextOverride = splitContextOverride,
            track2Clear = true,
            emvIssuerCountryClear = true,
            selectedMsiMonthsOverride = context.selectedMsiMonths,
            selectedMsiMonthsClear = context.selectedMsiMonths == null
        )

        _state.value = PaymentState.SelectingMerchant(
            subtotal = context.amount,
            tipAmount = context.tipAmount,
            totalAmount = calculateTotal(context.amount, context.tipAmount),
            rating = context.rating,
            motivoSinTarjeta = motivoSinTarjeta(),
        )
    }

    /**
     * Navigate back one step in the payment flow.
     *
     * **Flow:**
     * - EnteringAmount → NO back (return false, caller should navigate to home)
     * - CollectingRating → EnteringAmount(preserve amount)
     * - CollectingTip → CollectingRating(preserve amount + rating)
     * - SelectingMerchant → CollectingTip(preserve amount + rating + tip)
     * - Processing states → NO back (return false, transaction in progress)
     *
     * **Returns:** true if handled, false if caller should handle navigation (e.g., go to home)
     */
    fun goBackOneStep(): Boolean {
        cancelMerchantSelectionPreparation("back navigation")
        val currentState = _state.value

        return when (currentState) {
            is PaymentState.EnteringAmount -> {
                // First step - caller should navigate to home
                Timber.d("⬅️  [Payment Flow] Back from EnteringAmount → Return to home")
                false
            }

            is PaymentState.CollectingRating -> {
                // ✅ NEW FLOW: Amount comes from WelcomeScreen modal, not EnteringAmount screen
                // Return false to let PaymentScreen navigate back to WelcomeScreen
                Timber.d("⬅️  [Payment Flow] Back from CollectingRating → Return to home (WelcomeScreen)")
                false
            }

            is PaymentState.CollectingTip -> {
                if (shouldShowRatingScreen()) {
                    // Go back to rating
                    Timber.d("⬅️  [Payment Flow] Back from CollectingTip → CollectingRating")
                    _state.value = PaymentState.CollectingRating(
                        amount = currentState.amount,
                        rating = currentState.rating ?: 0
                    )
                    true
                } else {
                    // Review screen disabled - go back to home
                    Timber.d("⬅️  [Payment Flow] Back from CollectingTip → Home (review disabled)")
                    false
                }
            }

            // 📸 PRE-payment verification - go back to previous screen
            is PaymentState.VerifyingPrePayment -> {
                if (isSkipReviewFlow) {
                    Timber.d("⬅️  [Payment Flow] Back from VerifyingPrePayment → Home (skip review flow)")
                    false
                } else {
                    Timber.d("⬅️  [Payment Flow] Back from VerifyingPrePayment")
                    goBackFromPrePaymentVerification()
                    true
                }
            }

            is PaymentState.SelectingMerchant -> {
                // 🐛 DEBUG: Log back navigation state
                Timber.d("⬅️  [Payment Flow] Back from SelectingMerchant - isSkipReviewFlow=$isSkipReviewFlow")
                Timber.d("⬅️  [Payment Flow] Features: ${sessionSnapshot.features}")
                Timber.d("⬅️  [Payment Flow] shouldShowTipScreen=${shouldShowTipScreen()}, shouldShowRatingScreen=${shouldShowRatingScreen()}, shouldShowPreVerification=${shouldShowPreVerification()}")

                if (isSkipReviewFlow) {
                    Timber.d("⬅️  [Payment Flow] Back from SelectingMerchant → Home (skip review flow)")
                    return false
                }
                when {
                    // 📸 PRE-payment verification: If enabled, go back to verification
                    shouldShowPreVerification() -> {
                        val tpvSettings = tpvSettingsRepository.getCurrentSettings()
                        Timber.d("⬅️  [Payment Flow] Back from SelectingMerchant → VerifyingPrePayment")
                        val storedVerification = sessionSnapshot.verificationContext
                        // Reconstruct VerificationPhoto objects from saved Firebase URLs
                        val restoredPhotos = storedVerification?.photos?.map { url ->
                            VerificationPhoto(
                                localPath = url, // Use URL as path (already uploaded)
                                status = PhotoUploadStatus.UPLOADED,
                                firebaseUrl = url
                            )
                        } ?: emptyList()
                        _state.value = PaymentState.VerifyingPrePayment(
                            amount = currentState.subtotal,
                            rating = currentState.rating,
                            tipAmount = currentState.tipAmount,
                            photos = restoredPhotos,
                            scannedBarcodes = storedVerification?.barcodes ?: emptyList(),
                            requirePhoto = tpvSettings.requireVerificationPhoto,
                            requireBarcode = tpvSettings.requireVerificationBarcode,
                            // 🔧 FIX: Restore saved order reference (ensures consistency on go-back)
                            orderReference = storedVerification?.orderReference
                        )
                        true
                    }
                    shouldShowTipScreen() -> {
                        // Go back to tip
                        Timber.d("⬅️  [Payment Flow] Back from SelectingMerchant → CollectingTip")
                        _state.value = PaymentState.CollectingTip(
                            amount = currentState.subtotal,
                            rating = currentState.rating,
                            tipAmount = currentState.tipAmount
                        )
                        true
                    }
                    shouldShowRatingScreen() -> {
                        // Tip disabled, go back to rating
                        Timber.d("⬅️  [Payment Flow] Back from SelectingMerchant → CollectingRating (tip disabled)")
                        _state.value = PaymentState.CollectingRating(
                            amount = currentState.subtotal,
                            rating = currentState.rating ?: 0
                        )
                        true
                    }
                    else -> {
                        // Both disabled - go back to home
                        Timber.d("⬅️  [Payment Flow] Back from SelectingMerchant → Home (tip & review disabled)")
                        false
                    }
                }
            }

            // During payment processing - no back allowed
            is PaymentState.ConfiguringKernel,
            is PaymentState.Processing -> {
                Timber.w("⚠️  [Payment Flow] Back not allowed during payment processing")
                true // Consumed: false tells PaymentScreen to reset and navigate away.
            }

            is PaymentState.DetectingCard -> {
                if (sessionSnapshot.mode == PaymentMode.REFUND) {
                    Timber.w("⚠️  [Payment Flow] Back from DetectingCard (refund) → Return to previous screen")
                    cortarLaDevolucionDelMotor() // `true` = la del motor sólo se corta y su final saca la pantalla
                } else if (cortarLaVentaDelMotor { returnToSelectingMerchantFromCardDetection(elMotorNoCobro = true) }) {
                    true  // K13: la venta del motor viva sólo se corta; su final lo pinta el flujo
                } else {
                    Timber.d("⬅️  [Payment Flow] Back from DetectingCard → SelectingMerchant")
                    returnToSelectingMerchantFromCardDetection()
                    true
                }
            }

            // 🪙 Crypto payment states - cancel instead of back
            is PaymentState.GeneratingCryptoQR,
            is PaymentState.AwaitingCryptoPayment -> {
                Timber.d("⬅️  [Payment Flow] Back from crypto state → Cancel crypto payment")
                cancelCryptoPayment(reason = "User pressed back")
                true // Handled - will return to SelectingMerchant
            }

            // Final states - no back
            is PaymentState.Success,
            is PaymentState.Error,
            is PaymentState.Cancelled,
            is PaymentState.Idle,
            // 🆕 NEW: Printing states - no back
            is PaymentState.Printing,
            is PaymentState.PrintError,
            // 📸 Step 4: Verification - no back (must confirm or skip)
            is PaymentState.Verifying,
            // 🥝 KIOSK: Cash confirmation - no back (staff must confirm or cancel)
            is PaymentState.AwaitingCashConfirmation -> {
                Timber.d("⬅️  [Payment Flow] Back from final state → Return to home")
                false
            }
        }
    }

    /** Ronda 1 (D): [elMotorNoCobro] = el corte limpio del motor ya probó que no hubo cobro (su fila ya no está en PREPARANDO). */
    private fun returnToSelectingMerchantFromCardDetection(elMotorNoCobro: Boolean = false) {
        val previous = sessionSnapshot
        val attemptId = previous.paymentAttemptId
        // Reject late detection callbacks immediately; keep new attempts out until the close is durable.
        _state.value = PaymentState.Processing("Cancelando lectura de tarjeta...")
        viewModelScope.launch {
            try {
                if (!initializationManager.lectorDelMotor()) stopDetectCardUseCase.runInfallible(StopDetectCardParams())  // K13: el motor no usa el SDK
                val discarded = elMotorNoCobro || attemptId != null && withContext(NonCancellable) {
                    descartarAntesDelCobro(attemptId, "back_from_card_detection")
                }
                if (sessionSnapshot.paymentAttemptId != attemptId) return@launch
                if (!discarded) {
                    _isPaymentInProgress.value = false
                    _state.value = PaymentState.Error(
                        "No se pudo cerrar el intento anterior de forma segura. No vuelvas a pasar la tarjeta todavía.",
                        context = createPaymentContext(), canRetry = false,
                    )
                    return@launch
                }
                negativeOutcomeEvidence = "PRE_AUTHORIZATION"
                updateSessionSnapshot(
                    reason = "back-from-detecting-card",
                    paymentAttemptIdClear = true,
                    track2Clear = true,
                    emvIssuerCountryClear = true,
                )
                _isPaymentInProgress.value = false
                _state.value = PaymentState.SelectingMerchant(
                    subtotal = previous.amount.toPlainString(),
                    tipAmount = previous.tip.toPlainString(),
                    totalAmount = (previous.amount + previous.tip).toPlainString(),
                    rating = previous.rating,
                    motivoSinTarjeta = motivoSinTarjeta(),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.e(error, "No se pudo detener la lectura de tarjeta")
                if (sessionSnapshot.paymentAttemptId != attemptId) return@launch
                _state.value = PaymentState.Error(
                    "No se pudo detener la lectura de tarjeta. No vuelvas a pasar la tarjeta todavía.",
                    canRetry = false,
                )
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // EMV TLV HELPER FUNCTIONS
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Helper function to validate and format EMV tag in TLV format
     * TLV = Tag + Length + Value
     *
     * ⚠️ NOTE: Blumon SDK's GetEmvTagUseCase response values likely ALREADY include
     * the LENGTH field. This function just prepends the TAG.
     *
     * @param tag Tag identifier (e.g., "9F26", "57", "5A")
     * @param value Hex string value (should already include length prefix from SDK)
     * @return Properly formatted TLV string, or null if value is invalid
     */
    private fun formatTLV(tag: String, value: String?): String? {
        if (value.isNullOrEmpty()) return null

        return try {
            // Blumon SDK responses typically return value WITH length already included
            // So we just prepend the tag
            val tlv = "$tag$value"
            Timber.v("   📦 TLV formatted: Tag=$tag, Value=${value.take(20)}... → $tlv")
            tlv
        } catch (e: Exception) {
            Timber.e(e, "Failed to format TLV for tag $tag")
            null
        }
    }

    /**
     * Helper function to calculate hex length for TLV format
     * @param hexValue Hex string (without length prefix)
     * @return 2-character hex length string (e.g., "08" for 8 bytes)
     */
    private fun calculateHexLength(hexValue: String): String {
        val byteLength = hexValue.length / 2  // Each byte is 2 hex chars
        return byteLength.toString(16).padStart(2, '0').uppercase()
    }

    /**
     * Validate if a hex string already has TLV format (Tag-Length-Value)
     * This checks if the first 2 chars represent a valid length
     * @return true if appears to have valid TLV structure
     */
    private fun valueHasLengthPrefix(hexValue: String): Boolean {
        if (hexValue.length < 4) return false  // Minimum: 2 char length + 2 char value

        return try {
            // Extract potential length byte (first 2 characters)
            val lengthHex = hexValue.substring(0, 2)
            val declaredLength = lengthHex.toInt(16) * 2  // Convert to hex char count

            // Check if declared length matches actual remaining string length
            val actualValueLength = hexValue.length - 2
            actualValueLength >= declaredLength

        } catch (e: Exception) {
            false
        }
    }

    /**
     * Add tag to EMV tag list if value exists
     * This is a convenience function that handles null checking
     */
    private fun StringBuilder.appendTag(tag: String, value: String?) {
        formatTLV(tag, value)?.let { append(it) }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // ⭐ NEW: BACKEND PAYMENT RECORDING
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Handle successful payment and record to backend.
     *
     * This function is called after Blumon SDK approves the payment.
     * It runs in background to avoid blocking the UI.
     *
     * **Flow:**
     * 1. Show success to user immediately (already done by caller)
     * 2. Extract card details from Blumon SDK response (binInformation)
     * 3. Build PaymentContext (FastPayment for now)
     * 4. Call RecordPaymentUseCase
     * 5. Handle response (success → receipt ready, error → retry/queue)
     *
     * **Important:** This function does NOT block the success state.
     * Even if backend call fails, the payment was already approved by Blumon.
     *
     * @param saleData Complete sale data from Blumon SDK (includes binInformation)
     * @param entryMode How the card was read (CHIP, CONTACTLESS, SWIPE)
     */
    @JvmOverloads // 🧾 SDK propio (punto 8): la firma de 3 parámetros sigue existiendo (las pruebas la buscan por reflexión)
    private fun handlePaymentSuccess(
        saleData: Any?, // Blumon SDK SaleData object (null for offline-approved contactless)
        entryMode: CardEntryMode,
        blumonOperationNumber: Int? = null, // 💸 Operation number from SDK for refunds
        aprobadoDelMotor: AprobadoDelMotor? = null, // 🧾 SDK propio (punto 8): la tarjeta y los números del motor, sin país del emisor
    ) {
        // 🔒 Claim the flags BEFORE launching: the caller has ALREADY published
        // PaymentState.Success (the card is approved — money moved), and the state collector is a
        // separate coroutine that has not observed it yet. Setting this synchronously here means
        // that when the collector does wake up on Success it sees `recordingInFlight == true` and
        // leaves the flags to our `finally`, instead of declaring the terminal free mid-record.
        recordingInFlight = true
        // 🔴 D3 (encargo 9308a7): la llave del intento se toma AQUÍ, al mismo tiempo que el éxito. Un cierre de sesión a media
        // espera vacía la sesión, y sin esta llave el cobro aprobado no se podría señalar en la libreta.
        val attemptIdDelCobro = sessionSnapshot.paymentAttemptId
        // Hito 3: y con ella la cuenta y el comercio de ESTE cobro, por la misma razón (los usa la rama del motor).
        val cuentaDelCobro = getOrderIdForFlow()
        val comercioDelCobro = _currentMerchant.value
        // 🔒 R89: ATOMIC = arranca aunque la pantalla se vaya antes de que la corrutina empiece (se lanza de IO a Main). Sin esto
        // el cuerpo no corría, su `finally` tampoco, y la ventana del dinero —que onCleared ya no cierra con un registro
        // pendiente (R86)— se quedaba abierta; además el dinero aprobado ni siquiera intentaba registrarse.
        viewModelScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                // Extract authorization and reference using reflection (SDK type not directly accessible)
                // Null-safe: offline-approved contactless has no saleData (same pattern as handleRefundSuccess)
                val authorizationNumber = if (aprobadoDelMotor != null) aprobadoDelMotor.autorizacion else if (saleData != null) {
                    try {
                        val authField = saleData::class.java.getDeclaredField("authorization")
                        authField.isAccessible = true
                        authField.get(saleData)?.toString() ?: ""
                    } catch (e: Exception) {
                        Timber.w("Could not extract authorization from saleData: ${e.message}")
                        ""
                    }
                } else {
                    "OFFLINE_APPROVED"
                }

                val referenceNumber = if (aprobadoDelMotor != null) aprobadoDelMotor.referencia else if (saleData != null) {
                    try {
                        val refField = saleData::class.java.getDeclaredField("reference")
                        refField.isAccessible = true
                        refField.get(saleData)?.toString() ?: ""
                    } catch (e: Exception) {
                        Timber.w("Could not extract reference from saleData: ${e.message}")
                        ""
                    }
                } else {
                    "OFFLINE-${System.currentTimeMillis()}"
                }

                Timber.d("💾 [Backend Recording] Starting payment record | auth=$authorizationNumber | ref=$referenceNumber")

                // 1. Extract card details from Blumon SDK response (includes real card brand from binInformation)
                // (Antes de mirar la sesión: el camino sin sesión también los deja en la libreta.)
                val cardDetails = if (aprobadoDelMotor != null) aprobadoDelMotor.tarjeta else if (saleData != null) {
                    extractCardDetailsFromBlumonResponse(
                        saleData = saleData,
                        entryMode = entryMode
                    )
                } else {
                    // Offline-approved contactless - minimal card details
                    val emvIssuerCountry = sessionSnapshot.emvIssuerCountry.trim().takeIf { it.isNotEmpty() }
                    CardDetails(
                        maskedPan = "****",
                        cardBrand = CardBrand.UNKNOWN,
                        entryMode = entryMode,
                        isInternational = false,
                        issuerCountryCode = emvIssuerCountry,
                        issuerCountrySource = emvIssuerCountry?.let { IssuerCountrySource.EMV_5F28 },
                    )
                }

                Timber.d("💾 [Backend Recording] Card details: brand=${cardDetails.cardBrand} | entry=${cardDetails.entryMode}")

                // ⚠️ CRITICAL: Validate authentication before backend recording
                // Payment already succeeded with Blumon SDK, so we don't block the user
                // But backend recording requires auth token + staffId
                val hasAuth = authRepository.isAuthenticated()
                val hasStaffId = currentStaffId.isNotBlank()
                val hasVenueId = currentVenueId.isNotBlank()

                // 🧾 SDK propio (Task 16, DP7): un «Cobrado» del motor no toca payment_attempts ni la cola. Lo registra el mismo POST
                // `/fast` por folio que la recuperación: con recibo, el QR; sin él a tiempo, «quedó en cola» con la sesión abierta y el
                // aviso del PIN sólo con la sesión cerrada. La fila `intentos` sigue PENDIENTE y la recuperación lo termina.
                if (aprobadoDelMotor != null) {
                    esperaDelReciboDelMotor?.cancel() // el éxito se volvió a pintar: la espera de antes no le pone el recibo a la mitad de éste
                    val folioDelIntento = folioDelCobro
                    // hz:6e9bf65f:D8: lo que sigue al registro es lo mismo si llega aquí o, minutos después, a la espera.
                    val alRegistrarse: suspend (RegistroDelFolio) -> Unit = { registro ->
                        authorizationUnresolved = false // como `markRecorded` en el camino del SDK: sin esto, salir del éxito vuelve a pintarlo
                        folioDelIntento?.let { despuesDeCobrarFolio?.alConfirmarse(it) }
                        // Hito 3: como el camino del SDK de abajo, la cuenta recuerda con qué comercio se pagó.
                        if (cuentaDelCobro != null && comercioDelCobro != null) {
                            orderSyncCoordinator.updateOrderMerchant(
                                cuentaDelCobro, comercioDelCobro.merchantAccountId, comercioDelCobro.displayName,
                            )
                        }
                        applyRecordedReceiptToSuccessState(registro.recibo, cardDetails, referenceNumber, cuentaDelCobro, attemptIdDelCobro)
                    }
                    val registro = attemptIdDelCobro?.let { withContext(NonCancellable) { preguntarRegistroDelMotor(it) } }
                    when {
                        registro != null -> alRegistrarse(registro)
                        hasAuth && hasStaffId && hasVenueId -> alExitoVisible(attemptIdDelCobro) { buildPendingSyncState(it, referenceNumber) }
                        else -> alExitoVisible(attemptIdDelCobro) { buildPendingLoginState(it, referenceNumber) }
                    }
                    if (registro == null) attemptIdDelCobro?.let { esperarElReciboDelMotor(it, alRegistrarse) }
                    return@launch
                }

                if (!hasAuth || !hasStaffId || !hasVenueId) {
                    Timber.w("⚠️ [Backend Recording] Sin sesión al registrar: el cobro aprobado queda en la libreta hasta que alguien entre")
                    Timber.w("   → hasAuth: $hasAuth | staffId: ${if (hasStaffId) "✓" else "✗"} | venueId: ${if (hasVenueId) "✓" else "✗"}")
                    Timber.w("   → Payment details: auth=$authorizationNumber | ref=$referenceNumber | amount=${getAmountForFlow()}")
                    // 🔴 D3 (encargo 9308a7, 16-nov): antes era un `return` mudo (sin cola ni aviso). El banco YA aprobó y el chip ya
                    // cerró: es dinero. Se deja en la libreta como AUTORIZADO, con la tarjeta: cerca la venta y la recuperación de
                    // aprobaciones lo toma aunque `host_approved` no se haya podido escribir (Codex r1 #3: REGISTRO_FALLIDO sin
                    // esa bandera dejaba de ser candidato). Lo registra con el contexto CONGELADO antes de la tarjeta (el personal y
                    // la caja de ese momento, nunca los de quien entre después) cuando vuelve a haber sesión y red: entrar y
                    // reconectar piden la pasada. La misma llave: el servidor nunca lo duplica.
                    attemptIdDelCobro?.let { attemptId ->
                        // Codex r2: la marca «el banco aprobó» (`host_approved = 1`) tiene que quedar durable ANTES de AUTORIZADO.
                        // Si su escritura falló al contestar el banco (se ignora su resultado), un primer registro fallido de la
                        // recuperación dejaba la fila en REGISTRO_FALLIDO sin la marca, y esa consulta ya no la vuelve a tomar.
                        // Repetirla es inocuo: si ya quedó en HOST_RESPONDIO el CAS no cambia nada.
                        paymentAttemptLedger.markHostResponded(
                            attemptId = attemptId,
                            approved = true,
                            operationId = blumonOperationNumber?.toString(),
                            referenceNumber = referenceNumber,
                            authCode = authorizationNumber
                        )
                        paymentAttemptLedger.markAuthorized(
                            attemptId = attemptId,
                            maskedPan = cardDetails.maskedPan,
                            cardBrand = cardDetails.cardBrand.name,
                            entryMode = cardDetails.entryMode.name
                        )
                    }
                    // Codex r3–r5: se pide la pasada de la recuperación para cuando la fila cumpla su espera (2 min). Con el
                    // token vivo pero sin personal o sin negocio en memoria, registra sin esperar al siguiente login o a las 6 h;
                    // sin sesión o sin red no gasta nada y la vuelven a pedir entrar y reconectar. Por el carril de seguimiento
                    // (APPEND), no por `runOnceNow` (KEEP): una pasada en curso absorbía la petición sin haber visto la fila.
                    runCatching {
                        com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler.runApprovalFollowUp(
                            appContext,
                            com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery.ESPERA_MS +
                                com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery.MARGEN_MS
                        )
                    }
                    // 🔴 D13 (ff3278): si la aprobación del banco tampoco se pudo guardar en este equipo, no hay nada que lo
                    // registre al volver a entrar: la alarma de «no quedó registrado», nunca «quedó guardado en este equipo».
                    val sinGuardar = attemptIdDelCobro?.let(paymentAttemptLedger::aprobacionPendienteDeGuardar) == true
                    alExitoVisible(attemptIdDelCobro) {
                        if (sinGuardar) buildRecordingLostState(it, referenceNumber) else buildPendingLoginState(it, referenceNumber)
                    }
                    return@launch
                }

                // 2. Build payment context
                // ⭐ PROVIDER-AGNOSTIC MERCHANT TRACKING: Use merchant account ID (primary)
                // 🆕 Order vs Fast: If orderId present, create OrderPayment (triggers inventory deduction)
                val merchantAccountId = _currentMerchant.value?.merchantAccountId  // ✅ FIX: Use backend CUID, not local ID

                // ⚠️ CRITICAL: Log warning if merchantAccountId is missing (backend will reject with 400)
                if (merchantAccountId == null && _currentMerchant.value != null) {
                    Timber.w("⚠️ [Payment] Merchant account missing backend CUID | local_id=${_currentMerchant.value?.id} | serial=${_currentMerchant.value?.serialNumber}")
                    Timber.w("   → Backend will reject this payment with 400 validation error")
                    Timber.w("   → Fetch merchant accounts from backend or add CUIDs to hardcoded accounts")
                }

                val blumonSerial = _currentMerchant.value?.serialNumber ?: "" // ✅ CRITICAL FIX: Use VIRTUAL serial (e.g., "2841548417"), not physical terminal serial

                val effectiveStaffId = resolveAttributionStaffId()

                val orderIdForFlow = getOrderIdForFlow()
                // 🔴 El número de orden se captura AQUÍ, en la misma respiración que el contexto:
                // es el único dato de la fila de la cola que no vive dentro de él, y leerlo después
                // del POST lo expone al mismo `resetPayment()` que vaciaba todo lo demás.
                val numeroDeOrdenDelIntento = getOrderNumberForFlow()
                // 🧾 P4: el folio también se captura aquí, antes del POST, por la misma razón.
                val folioDelIntento = folioDelCobro
                val context = if (orderIdForFlow != null) {
                    buildOrderPaymentContext(
                        staffId = effectiveStaffId,  // 🥝 Use effective staff ID (kiosk or auth)
                        merchantAccountId = merchantAccountId, // 🆕 PRIMARY: Merchant account ID
                        blumonSerial = blumonSerial, // ⚠️ LEGACY: Fallback (FIXED: virtual serial)
                        blumonOperationNumber = blumonOperationNumber
                    )
                } else {
                    buildFastPaymentContext(
                        staffId = effectiveStaffId,  // 🥝 Use effective staff ID (kiosk or auth)
                        merchantAccountId = merchantAccountId, // 🆕 PRIMARY: Merchant account ID
                        blumonSerial = blumonSerial, // ⚠️ LEGACY: Fallback (FIXED: virtual serial)
                        blumonOperationNumber = blumonOperationNumber
                    )
                }

                // 📒 [Libreta] Money moved (covers offline-approved contactless too, via from-PREPARANDO).
                context.idempotencyKey?.let { attemptIdForLedger ->
                    paymentAttemptLedger.markAuthorized(
                        attemptId = attemptIdForLedger,
                        maskedPan = cardDetails.maskedPan,
                        cardBrand = cardDetails.cardBrand.name,
                        entryMode = cardDetails.entryMode.name
                    )
                    // 🔴 D13 (ff3278): el banco aprobó y la libreta no pudo guardarlo (ni al contestar el banco ni ahora). No es un
                    // «Aprobado» limpio: la pantalla lo dice en ámbar mientras el servidor o la cola no lo tengan. Lo quita o lo
                    // cambia lo de siempre: el recibo registrado, la cola o la alarma de «no quedó registrado».
                    if (paymentAttemptLedger.aprobacionPendienteDeGuardar(attemptIdForLedger)) {
                        alExitoVisible(attemptIdForLedger) { buildApprovalNotSavedState(it, referenceNumber) }
                        vigilarAprobacionSinGuardar(attemptIdForLedger)
                    } else {
                        // AUTORIZADO la selló: el aviso del primer «Aprobado» ya no es cierto.
                        quitarAvisoDeAprobacionSinGuardar(_state.value)?.let { _state.value = it }
                    }
                }

                Timber.d("💾 [Backend Recording] Context: venue=$currentVenueId, staff=$currentStaffId, shift=$currentShiftId, amount=${getAmountForFlow()}, tip=${getTipForFlow()}, rating=${getRatingForFlow()}, merchantId=${context.merchantAccountId}, blumonSerial=${context.blumonSerialNumber}")

                // 🔍 DEBUG: Trace blumonOperationNumber being passed to recorder
                val contextOpNumber = when (context) {
                    is PaymentContext.FastPayment -> context.blumonOperationNumber
                    is PaymentContext.OrderPayment -> context.blumonOperationNumber
                    is PaymentContext.RefundPayment -> context.originalOperationNumber
                    is PaymentContext.AngelPayPayment -> null // AngelPay doesn't use Blumon operation numbers
                }
                Timber.i("═══════════════════════════════════════════════════════════")
                Timber.i("🔍 DEBUG TRACE - ViewModel → Recorder handoff")
                Timber.i("   blumonOperationNumber param received: $blumonOperationNumber")
                Timber.i("   context type: ${context::class.simpleName}")
                Timber.i("   context.blumonOperationNumber: $contextOpNumber")
                Timber.i("═══════════════════════════════════════════════════════════")

                // 3. Call use case to record payment
                // 🔴 NonCancellable: si el proceso muere/la pantalla se abandona a media
                // espera, la llamada NO debe abortarse a medio camino — sin esto el cobro
                // puede saltarse la cola offline por completo.
                val result = withContext(NonCancellable) {
                    recordPaymentUseCase(
                        context = context,
                        cardDetails = cardDetails,
                        authorizationNumber = authorizationNumber,
                        referenceNumber = referenceNumber,
                    )
                }

                // 4. Handle result
                result.onSuccess { receipt ->
                    // 📒 [Libreta] REGISTRADO — the backend owns the money record from here on.
                    context.idempotencyKey?.let { authorizationUnresolved = false
                        paymentAttemptLedger.markRecorded(it) }
                    // 🧾 P4: registrado ⇒ aceptar el folio y la comanda de apoyo, ANTES del recibo de siempre. No espera.
                    // R91: justo después de la libreta, como el efectivo. El candado de la cuenta de abajo (`updateOrderMerchant`)
                    // es un withContext(IO) cancelable: si la pantalla ya se fue, truena al entrar y lo que sigue no corre.
                    // ⚠️ OJO: esta línea sólo sobrevive a que la cajera salga del éxito porque `markRecorded` corre en
                    // `withContext(NonCancellable + IO)` DENTRO de `runCatching`, que se traga la cancelación de su regreso.
                    // Cualquier cosa que suspenda (cancelable) y se ponga ANTES de esta línea, o quitarle ese runCatching, regresa el error:
                    // el folio no se acepta y la cocina no se entera. La prueba R91 de PaymentViewModelTest usa un doble de la
                    // libreta, así que NO lo detectaría.
                    folioDelIntento?.let { despuesDeCobrarFolio?.alConfirmarse(it) }
                    Timber.i("✅ [Backend Recording] Payment recorded successfully | paymentId=${receipt.paymentId}")
                    Timber.i("📄 [Backend Recording] Receipt URL: ${receipt.receiptUrl}")

                    // ⭐ P0 FIX: Update order's merchant account after successful payment
                    // This locks the order to the merchant used for the first payment, preventing split payment mismatches
                    val orderId = orderIdForFlow  // Local immutable copy to avoid smart cast issues
                    if (orderId != null && _currentMerchant.value != null) {
                        Timber.d("🔒 [Merchant Lock] Updating order merchant | orderId=$orderId | merchant=${_currentMerchant.value?.displayName}")
                        orderSyncCoordinator.updateOrderMerchant(
                            orderId = orderId,
                            merchantAccountId = _currentMerchant.value?.merchantAccountId,
                            merchantAccountName = _currentMerchant.value?.displayName
                        )
                    }

                    // 🎫 Update Success state with receipt + card details (QR, WhatsApp, Email, printing)
                    applyRecordedReceiptToSuccessState(
                        receipt = receipt,
                        cardDetails = cardDetails,
                        referenceNumber = referenceNumber,
                        orderIdForFlow = orderIdForFlow,
                        llave = context.idempotencyKey,
                    )
                    // 🔄 Clear any pending retry (recording succeeded on the happy path) — Codex r2 #1: sólo el de ESTE cobro.
                    if (pendingReceiptRetry?.context?.idempotencyKey == context.idempotencyKey) pendingReceiptRetry = null
                }.onFailure { error ->
                    // 📒 [Libreta] REGISTRO_FALLIDO — the row is the evidence until the queue takes over.
                    context.idempotencyKey?.let { paymentAttemptLedger.markRecordFailed(it, error.message) }
                    Timber.e("❌ [Backend Recording] Failed to record payment: ${error.message}")

                    // 🔄 Store retry context so listenToConnectionRestored() can re-attempt when connectivity returns
                    // The backend deduplicates via (venueId, idempotencyKey) — re-calling with same key is always safe
                    pendingReceiptRetry = PendingReceiptRetry(
                        context = context,
                        cardDetails = cardDetails,
                        authorizationNumber = authorizationNumber,
                        referenceNumber = referenceNumber,
                        orderIdForFlow = orderIdForFlow
                    )
                    Timber.w("🔄 [PaymentViewModel] Stored pendingReceiptRetry for reconnect retry | ref=$referenceNumber")

                    // ⭐ Queue payment for offline sync
                    Timber.w("💾 [Offline Queue] Queueing payment for retry | ref=$referenceNumber")

                    // 🔴 La fila de la cola nace del contexto CONGELADO, nunca del estado vivo
                    // (2ª auditoría de Codex, 2026-09-07). Cuando esta línea corre, el registro ya
                    // esperó al servidor: un `resetPayment()` a media espera deja la sesión en
                    // $0.00, sin seriales y sin socket, y la fila nacía así — con el cobro YA hecho.
                    // Todo lo que necesita (monto, propina, turno, orden, split, llave, seriales,
                    // aparato y el enlace del arbitraje) viaja dentro de `context`, construido ANTES
                    // de tocar la red. Ver `QueuedPayment.desdeContexto`.
                    val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment.desdeContexto(
                        context = context,
                        orderNumber = numeroDeOrdenDelIntento,
                        cardDetails = cardDetails,
                        authorizationNumber = authorizationNumber,
                        referenceNumber = referenceNumber,
                        error = error,
                    )

                    // 🔴 Fix round 1: the entire enqueue-and-handle sequence now lives in
                    // handleOfflineQueueOutcome, wrapped in NonCancellable — see its kdoc for
                    // why (a cancel racing enqueue() could otherwise skip the alarm/telemetry).
                    // hz:59bd10f3:D2 (Codex r1 #2): aquí mismo y no en un `viewModelScope.launch`: si el mesero ya salió del recibo
                    // («Continuar pagando», «Inicio»), ese scope está cancelado, el launch no arranca y el cobro se quedaba sin cola.
                    handleOfflineQueueOutcome(
                        queuedPayment = queuedPayment,
                        context = context,
                        recordError = error,
                        referenceNumber = referenceNumber,
                        orderIdForFlow = orderIdForFlow
                    )
                }

            } catch (e: CancellationException) {
                // CancellationException es RuntimeException en Kotlin: relanzar ANTES del
                // catch(Exception) general, o se traga y rompe la cancelacion estructurada.
                // El `finally` de abajo SIGUE corriendo (libera recordingInFlight/charging).
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [Backend Recording] Unexpected error")
            } finally {
                // 🔒 THE money-work is over (recorded, or enqueued, or failed) — only NOW is the
                // terminal free. Both flags MUST be closed here and NOT by the state collector,
                // because PaymentState.Success is published BEFORE this function even runs (the
                // card is already approved at that point but nothing is recorded yet). Closing on
                // Success would tell the guards "free" while this coroutine is still doing the
                // recording HTTP call — a POS charge or cancel would then pop this screen, cancel
                // viewModelScope, and kill BOTH the record AND the offline-queue fallback (which
                // is itself viewModelScope-bound) → money moved, no record, no queue, no alert.
                recordingInFlight = false
                // 🔴 D666 (Codex r2 #2): este `finally` sigue tras salir del éxito; si mientras tanto nació otra pantalla de cobro, las
                // banderas ya son suyas y no se tocan (PaymentStateHolder.soltarBanderasDe).
                paymentStateHolder.soltarBanderasDe(pantallaDeCobro, soltarVentanaDelDinero = true)
            }
        }
    }

    /**
     * 💸 Handle successful refund and record to backend.
     *
     * This function is called after Blumon SDK approves the refund.
     * It runs in background to avoid blocking the UI.
     *
     * **Flow:**
     * 1. Show success to user immediately (already done by caller)
     * 2. Extract card details from Blumon SDK response (binInformation)
     * 3. Call RecordRefundUseCase with RefundPayment context
     * 4. Handle response (success → receipt ready, error → log warning)
     *
     * **Important:** This function does NOT block the success state.
     * Even if backend call fails, the refund was already approved by Blumon.
     *
     * @param saleData Complete sale data from Blumon SDK (includes binInformation), null for offline refunds
     * @param entryMode How the card was read (CHIP, CONTACTLESS, SWIPE)
     */
    /** Sólo para pruebas: [handleRefundSuccess] es privado y el SDK no se puede recorrer en la JVM. */
    @VisibleForTesting
    internal fun handleRefundSuccessForTest(saleData: Any?, entryMode: CardEntryMode, seedState: PaymentState? = null) {
        // `seedState` deja al test poner la pantalla en el estado que tiene en PRODUCCIÓN al llegar
        // aquí (Success tras el CancelIcc). Con mocks relajados, `startRefund` cae en su catch y
        // deja Error — y desde Error el aviso ámbar no tiene dónde pintarse (se relee el estado
        // fresco a propósito: el cajero pudo haber navegado).
        seedState?.let { _state.value = it }
        handleRefundSuccess(saleData, entryMode)
    }

    /** El desenlace del registro de una devolución que el banco ya hizo (con el SDK o con el motor): cierra su fila y pone el recibo, o dice que falta. */
    private suspend fun asentarElReembolso(
        fila: QueuedRefund,
        claimToken: String,
        enLaCola: Boolean,
        result: Result<RefundReceipt>,
        cardDetails: CardDetails,
        propina: java.math.BigDecimal = java.math.BigDecimal.ZERO,
        forzarPermanente: Boolean = false,
    ) {
        val refundKey = fila.idempotencyKey
        result.onSuccess { receipt ->
            Timber.i("✅ [Refund Recording] Refund recorded successfully | refundId=${receipt.refundId}")
            Timber.i("📄 [Refund Recording] Receipt URL: ${receipt.receiptUrl}")
            // 📒 [Libreta] REGISTRADO — el servidor lo tiene.
            authorizationUnresolved = false
            paymentAttemptLedger.markRecorded(refundKey)
            // 3️⃣ La fila write-ahead se cierra con el MISMO token (compare-and-swap).
            if (enLaCola) {
                val affected = refundQueueRepository.markSuccess(refundKey, claimToken)
                if (affected == 0) Timber.w("💸 [Refund Recording] markSuccess no afectó filas (otro dueño del claim) | key=$refundKey")
            }

            // Update Success state with refund receipt — na16c21f (Codex r1 #3): también si se ve «No se pudo
            // imprimir» (al éxito que guarda), y sólo si ESTA devolución sigue en pantalla.
            if (exitoVisible(_state.value) != null) {
                // Convert RefundReceipt to PaymentReceipt for display
                val paymentReceipt = PaymentReceipt(
                    paymentId = receipt.refundId,
                    receiptUrl = receipt.receiptUrl ?: "", // Fallback to empty if no receipt URL
                    accessKey = "", // Refunds may not have separate access key
                    amount = fila.amount.add(propina),
                    tipAmount = propina,
                    autofacturaAvailable = receipt.autofacturaAvailable
                )

                alExitoVisible(refundKey) { currentState ->
                    currentState.copy(
                        receipt = paymentReceipt,
                        cardDetails = cardDetails,
                        referenceNumber = fila.referenceNumber,
                        isRefund = true
                    )
                }
                Timber.d("🎫 [Refund Receipt] Updated Success state with refund receipt")
            }
        }.onFailure { error ->
            Timber.e(error, "❌ [Refund Recording] Failed to record refund: ${error.message}")
            // 📒 [Libreta] REGISTRO_FALLIDO, y de ahí a ENTREGADA_A_COLA si el encolado entra.
            paymentAttemptLedger.markRecordFailed(refundKey, error.message)
            settleRefundRecordingFailure(fila, claimToken, enLaCola, error, fila.referenceNumber, forzarPermanente)
        }
    }

    /**
     * Hito 3 (D-8): la devolución con el motor. Corre en el alcance de la app: salir de la pantalla la corta si todavía no sale al banco y, si ya salió, la
     * deja terminar. El renglón por registrar lo escribe la libreta junto con el «sí» del banco ([guardarLaDevolucion]).
     */
    private fun devolverConElMotor(pedido: PaymentContext.RefundPayment, devolucion: DevolucionConElMotor) {
        devolucionDelMotor = devolucion
        _state.value = PaymentState.Processing(TextosDeLaDevolucion.PREPARANDO, cancelable = true)
        checkNotNull(motorDelProceso).alcance.launch {
            val final = devolucion.devolver(pedido, terminalConfigRepository?.getCachedConfig()) { paso ->
                if (paso == PasoDelMotor.Autorizando) synchronized(candadoDeLaDespedida) { if (!despedido) paymentStateHolder.setCharging(true) }
                if (!despedido) _state.value = when (paso) {
                    PasoDelMotor.PideTarjeta -> PaymentState.DetectingCard(getAmountForFlow())
                    PasoDelMotor.Autorizando -> PaymentState.Processing(TextosDeLaDevolucion.AUTORIZANDO)
                }
            }
            devolucionDelMotor = null // antes de pintar el final: «Reintentar» empieza otra
            when {
                final == FinalDeLaDevolucion.Hecha -> registrarElReembolsoDelMotor(devolucion.folio.valor)
                despedido -> Unit
                final is FinalDeLaDevolucion.No -> _state.value = PaymentState.Error(final.texto, canRetry = final.reintentar)
                else -> _state.value = PaymentState.Cancelled
            }
        }
    }

    /** El banco ya devolvió y el renglón [folio] ya está en la cola. Con la pantalla viva se manda de una vez, para dar el recibo; si no, lo sube la cola. */
    private suspend fun registrarElReembolsoDelMotor(folio: String) {
        if (despedido) {
            PaymentSyncScheduler.runNow(appContext)
            return
        }
        recordingInFlight = true // antes de publicar el éxito: ver `handlePaymentSuccess`
        try {
            val fila = runCatching { refundQueueRepository.reclamar(folio) }.getOrNull() // `null` = la cola ya lo tomó
            // El comprobante lleva la operación del banco, no nuestro folio.
            _state.value = PaymentState.Success(authCode = fila?.authorizationNumber ?: folio, amount = getAmountForFlow(), isRefund = true)
            val asentado = fila != null && runCatching {
                asentarElReembolso(fila, checkNotNull(fila.claimToken), enLaCola = true, refundQueueRepository.registrar(fila), fila.toCardDetails())
            }.onFailure { Timber.e(it, "💸 [Motor] el registro del reembolso se interrumpió: sigue en la cola | folio=…%s", folio.takeLast(4)) }.isSuccess
            if (!asentado) { // el renglón sigue ahí con su llave: lo sube la cola
                alExitoVisible(folio) { if (it.receipt == null) buildRefundPendingSyncState(it, folio) else null }
                PaymentSyncScheduler.runNow(appContext)
            }
        } finally {
            if (sessionSnapshot.refundAttemptId == folio) {
                updateSessionSnapshot(reason = "refund-reset", refundContextClear = true, refundAttemptIdClear = true)
            }
            recordingInFlight = false
            paymentStateHolder.soltarBanderasDe(pantallaDeCobro, soltarVentanaDelDinero = true)
        }
    }

    /** «Cancelar», la flecha o salir de la pantalla con una devolución del motor viva: sólo se corta, y su final lo pinta ella. `false` = no hay ninguna. */
    private fun cortarLaDevolucionDelMotor(): Boolean {
        val devolucion = devolucionDelMotor ?: return false
        checkNotNull(motorDelProceso).alcance.launch { runCatching { devolucion.cortar() } }
        return true
    }

    /** El contexto del reembolso en vuelo, fuera del snapshot de sesión (auditoría F2). */
    @Volatile
    private var refundContextEnVuelo: PaymentContext.RefundPayment? = null

    private fun handleRefundSuccess(
        saleData: Any?, // Blumon SDK SaleData object (null for offline refunds)
        entryMode: CardEntryMode,
    ) {
        // 🔒 R89: ATOMIC, igual que handlePaymentSuccess: quien publica Success reclamó recordingInFlight y sólo este `finally`
        // cierra la ventana del dinero, así que tiene que correr aunque la pantalla se vaya antes de que esto arranque.
        // R91: en esa ventana el registro de la devolución NO se intenta: la primera suspensión cancelable
        // (restaurarContextoDelIntento, un getById de Room) truena con la cancelación. ATOMIC sólo garantiza que las banderas bajen.
        viewModelScope.launch(start = CoroutineStart.ATOMIC) {
            var referenciaParaAviso = "sin referencia"
            try {
                val rawRefundContext = buildRefundPaymentContext() ?: refundContextEnVuelo
                if (rawRefundContext == null) {
                    // 🔴 El SDK YA devolvió el dinero y no hay con qué registrarlo: JAMÁS un return mudo
                    // (auditoría de Codex F2). Se grita en el canal vigilado y la pantalla lo dice.
                    Timber.e("💸🔴 [Refund Recording] Sin contexto tras la aprobación del SDK — devolución SIN registro")
                    observability.logCritical(
                        tag = "RefundContextLostAfterApproval",
                        message = "El SDK aprobó una devolución y el contexto ya no existía: no se pudo registrar ni encolar",
                        metadata = mapOf("attemptId" to sessionSnapshot.refundAttemptId, "venueId" to currentVenueId),
                    )
                    alExitoVisible(null) { buildRefundLostState(it, referenciaParaAviso) }
                    return@launch
                }
                val refundContext = shiftRepository.restaurarContextoDelIntento(rawRefundContext) as PaymentContext.RefundPayment


                // Extract authorization and reference from SDK response
                val authorizationNumber = if (saleData != null) {
                    try {
                        val authField = saleData::class.java.getDeclaredField("authorization")
                        authField.isAccessible = true
                        authField.get(saleData)?.toString() ?: ""
                    } catch (e: Exception) {
                        Timber.w("Could not extract authorization from saleData: ${e.message}")
                        ""
                    }
                } else {
                    "OFFLINE"
                }

                val referenceNumber = if (saleData != null) {
                    try {
                        val refField = saleData::class.java.getDeclaredField("reference")
                        refField.isAccessible = true
                        refField.get(saleData)?.toString() ?: ""
                    } catch (e: Exception) {
                        Timber.w("Could not extract reference from saleData: ${e.message}")
                        ""
                    }
                } else {
                    "OFFLINE-${System.currentTimeMillis()}"
                }
                referenciaParaAviso = referenceNumber

                Timber.d("💸 [Refund Recording] Starting refund record | auth=$authorizationNumber | ref=$referenceNumber")
                Timber.d("   Original payment: ${refundContext.originalPaymentId}")
                Timber.d("   Refund amount: ${refundContext.amount}")
                Timber.d("   Reason: ${refundContext.refundReason.displayName}")

                // 🔴 La sesión NO decide si el reembolso se guarda. Antes, sin sesión, se hacía
                // `return@launch` y el reembolso —que el SDK YA aprobó— se perdía sin rastro. Ahora
                // sin sesión se ENCOLA igual y el worker lo registra cuando haya login; sólo se omite
                // la llamada de red, que sin token está condenada de antemano.
                val hasAuth = authRepository.isAuthenticated() && currentStaffId.isNotBlank() && currentVenueId.isNotBlank()

                // Extract card details (if saleData available)
                val cardDetails = if (saleData != null) {
                    extractCardDetailsFromBlumonResponse(saleData, entryMode)
                } else {
                    // Offline refund - minimal card details
                    CardDetails(
                        maskedPan = "****",
                        cardBrand = CardBrand.UNKNOWN,
                        entryMode = entryMode,
                        isInternational = false
                    )
                }

                Timber.d("💸 [Refund Recording] Card: ${cardDetails.cardBrand} | Entry: ${entryMode}")

                // La MISMA llave que viaja al servidor es la PK de la fila encolada — así el
                // reintento local y el remoto hablan de la misma cosa (Fase 0 del servidor).
                val refundKey = refundContext.idempotencyKey ?: ensureRefundAttemptId()

                // 🔴 EL CONTEXTO QUE VIAJA AL SERVIDOR LLEVA ESA MISMA LLAVE (revisión 5-sep-2026).
                // Antes `refundKey` sólo se usaba para la fila y al use case iba `refundContext` tal
                // cual: por el camino de respaldo (`refundContextEnVuelo` tras un `resetPayment()`)
                // eso era `idempotencyKey = null`, el servidor guardaba el REFUND sin llave, y el
                // replay del worker —que sí manda la llave de la fila— nacía como un reembolso NUEVO.
                // Una sola llave para la fila (`queuedRefund.idempotencyKey`), el POST y la libreta.
                val contextoConLlave = refundContext.copy(idempotencyKey = refundKey)

                // 🔴 El payload se guarda VERBATIM — autorización y referencia incluidas — y jamás se
                // recalcula al reproducir. En Blumon salen por reflexión del SaleData del SDK, que
                // ya no existe cuando el worker corre; el servidor las mete en su huella de
                // idempotencia, así que derivarlas otra vez rompería la deduplicación.
                val queuedRefund = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund(
                    idempotencyKey = refundKey,
                    venueId = refundContext.venueId,
                    staffId = refundContext.staffId,
                    processor = com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.BLUMON,
                    originalPaymentId = refundContext.originalPaymentId,
                    originalOrderId = refundContext.originalOrderId,
                    amount = refundContext.amount,
                    originalTotalAmount = refundContext.originalTotalAmount,
                    tipRefundCents = refundContext.tipRefundCents,
                    isPartialRefund = refundContext.isPartialRefund,
                    refundReason = refundContext.refundReason,
                    merchantAccountId = refundContext.merchantAccountId ?: "",
                    blumonSerialNumber = refundContext.blumonSerialNumber,
                    originalOperationNumber = refundContext.originalOperationNumber,
                    authorizationNumber = authorizationNumber,
                    referenceNumber = referenceNumber,
                    maskedPan = cardDetails.maskedPan,
                    cardBrand = cardDetails.cardBrand.name,
                    entryMode = cardDetails.entryMode.name,
                    createdAt = System.currentTimeMillis()
                )

                // 🔴 Un `merchantAccountId` en blanco NO puede registrarse nunca (ver el bloque del
                // POST): se marca aquí para que el desenlace nazca PERMANENTE en vez de reintentarse
                // eternamente. `startRefund` ya lo rellena desde el merchant dueño cuando se puede;
                // llegar aquí en blanco significa que no había de dónde sacarlo.
                val sinMerchant = queuedRefund.merchantAccountId.isBlank()
                if (sinMerchant) {
                    Timber.e("💸🔴 [Refund Recording] Sin merchantAccountId — la fila nace PERMANENTE, no en bucle | key=$refundKey")
                }

                // 🔴 NonCancellable sobre el REGISTRO y su desenlace entero, no sólo sobre el insert
                // de la cola: el scope muere cuando el cajero sale de la pantalla, que es justo
                // después de leer «devolución aprobada». Sin esto, un cancel a media llamada se
                // llevaba también el encolado y el aviso — el defecto original, un nivel más abajo.
                withContext(NonCancellable) {
                    // 1️⃣ WRITE-AHEAD (auditoría de Codex F1): la fila existe en Room ANTES del primer POST,
                    // nacida ya reclamada por ESTE intento (SYNCING + token). Si el proceso muere a media
                    // petición, el worker la rescata al caducar el lease y la reproduce con la MISMA llave;
                    // el servidor deduplica. Un fallo aquí NO detiene la red: el dinero ya salió y hay que
                    // intentar anotarlo igual — si también falla, se cae al encolado de respaldo.
                    val claimToken = java.util.UUID.randomUUID().toString()
                    val writeAhead = refundQueueRepository.enqueueClaimed(queuedRefund, claimToken)
                    writeAhead.onFailure { Timber.e(it, "💸🔴 [Refund Recording] No se pudo escribir la fila write-ahead | key=$refundKey") }

                    // 2️⃣ El POST
                    // 🔴 Sin `merchantAccountId` el registro es IMPOSIBLE, no «todavía no» (revisión
                    // 5-sep-2026). `RefundRecorder` lo rechaza con `IllegalArgumentException` ANTES de
                    // tocar la red, y `classifySyncFailure` clasifica eso `Retryable`: la fila volvía a
                    // PENDING en cada pasada del worker, para siempre, bloqueando el cierre del turno
                    // sin que nadie pudiera reconocerla (sólo se reconocen los rechazos permanentes).
                    // La fila SE ESCRIBE igual —el dinero ya salió y borrarla sería el defecto que esta
                    // cola vino a arreglar— pero nace PERMANENTE: el cajero ve «necesita una persona»
                    // con el motivo y puede liberar el cierre. Y no se intenta el POST: no hay nada
                    // que el servidor pueda aceptar.
                    val result = when {
                        writeAhead.exceptionOrNull() is com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentOwnerContractConflictException ->
                            Result.failure(requireNotNull(writeAhead.exceptionOrNull()))
                        sinMerchant -> Result.failure(
                            IllegalArgumentException(
                                "No se pudo identificar la cuenta del comerciante del pago original. " +
                                    "El reembolso SÍ se hizo en la terminal: hay que registrarlo a mano."
                            )
                        )
                        !hasAuth -> {
                            Timber.w("⚠️ [Refund Recording] Sin sesión — se encola sin intentar la red")
                            Result.failure(IllegalStateException("Sin sesión de staff: el reembolso quedó en cola"))
                        }
                        else -> {
                            // Call RecordRefundUseCase — pass the tip-split override (if any)
                            // from the RefundConfirmationScreen.
                            recordRefundUseCase(
                                context = contextoConLlave,
                                cardDetails = cardDetails,
                                authorizationNumber = authorizationNumber,
                                referenceNumber = referenceNumber,
                                tipRefundCents = contextoConLlave.tipRefundCents,
                            )
                        }
                    }

                    asentarElReembolso(queuedRefund, claimToken, writeAhead.isSuccess, result, cardDetails, refundContext.tip, forzarPermanente = sinMerchant)
                }

                // Clear refund context after refund completes
                refundContextEnVuelo = null
                updateSessionSnapshot(
                    reason = "refund-reset",
                    refundContextClear = true,
                    refundAttemptIdClear = true
                )

            } catch (e: CancellationException) {
                // R91: la pantalla se fue (p. ej. antes de que esto arrancara); no es un fallo del registro, así que no va
                // como «RefundRecordingCrashed». El `finally` de abajo SIGUE corriendo y baja las banderas.
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [Refund Recording] Unexpected error")
                // 🔴 Auditoría de Codex F2: el `catch` sólo limpiaba el contexto — el reembolso aprobado
                // desaparecía sin rastro. Se grita en el canal vigilado y la pantalla dice que SÍ se hizo.
                observability.logCritical(
                    tag = "RefundRecordingCrashed",
                    message = "Excepción inesperada registrando una devolución que el SDK YA aprobó",
                    error = e,
                    metadata = mapOf("attemptId" to sessionSnapshot.refundAttemptId, "venueId" to currentVenueId, "reference" to referenciaParaAviso),
                )
                alExitoVisible(null) { buildRefundLostState(it, referenciaParaAviso) }
                refundContextEnVuelo = null
                // Reset state even on error
                updateSessionSnapshot(
                    reason = "refund-reset",
                    refundContextClear = true,
                    refundAttemptIdClear = true
                )
            } finally {
                // 🔒 Release the money window — mirrors handlePaymentSuccess. The caller claimed
                // `recordingInFlight` before publishing Success, so the state collector left the
                // flags to us; if we did not close them here the terminal would refuse every
                // future POS charge until the app restarts.
                recordingInFlight = false
                // 🔴 D666 (Codex r2 #2): este `finally` sigue tras salir del éxito; si mientras tanto nació otra pantalla de cobro, las
                // banderas ya son suyas y no se tocan (PaymentStateHolder.soltarBanderasDe).
                paymentStateHolder.soltarBanderasDe(pantallaDeCobro, soltarVentanaDelDinero = true)
            }
        }
    }

    /**
     * Extract CardDetails from Blumon SDK response.
     *
     * ⭐ NEW: Extracts card brand from binInformation.brand instead of Track2 BIN detection.
     * This provides accurate card brand (MASTERCARD, VISA, etc.) from the issuer.
     *
     * @param saleData Complete sale data from Blumon SDK
     * @param entryMode How the card was read (CHIP, CONTACTLESS, SWIPE)
     * @return CardDetails with real card brand from binInformation
     */
    private fun extractCardDetailsFromBlumonResponse(
        saleData: Any, // Blumon SDK SaleData object
        entryMode: CardEntryMode,
    ): CardDetails {
        return try {
            // Extract binInformation from Blumon response (available via reflection)
            val saleDataClass = saleData.javaClass
            val binInfoField = saleDataClass.getDeclaredField("binInformation")
            binInfoField.isAccessible = true
            val binInfo = binInfoField.get(saleData)

            var cardBrand = CardBrand.UNKNOWN
            var bin = ""
            var bank = ""
            var issuerCountryFromBlumon = ""
            var cardNatureStr = ""

            if (binInfo != null) {
                val binInfoClass = binInfo::class.java

                // 🔍 DISCOVERY: List available fields in binInformation (DEBUG only)
                // ⚠️ SECURITY: Only log in debug builds - may contain sensitive card data
                if (BuildConfig.DEBUG) {
                    try {
                        val allFields = binInfoClass.declaredFields
                        Timber.d("🔍 [BinInformation] Available fields: ${allFields.map { it.name }}")

                        // Log field values for discovery (debug only)
                        allFields.forEach { field ->
                            try {
                                field.isAccessible = true
                                val value = field.get(binInfo)
                                Timber.d("🔍 [BinInformation] Field '${field.name}' = $value (type: ${field.type.simpleName})")
                            } catch (e: Exception) {
                                Timber.w("🔍 [BinInformation] Could not read field '${field.name}': ${e.message}")
                            }
                        }
                    } catch (e: Exception) {
                        Timber.w("🔍 [BinInformation] Could not list fields: ${e.message}")
                    }
                }

                // Extract brand from binInformation
                try {
                    val brandField = binInfoClass.getDeclaredField("brand")
                    brandField.isAccessible = true
                    val brandStr = brandField.get(binInfo)?.toString() ?: ""

                    // Map Blumon brand to our CardBrand enum
                    cardBrand = when (brandStr.uppercase()) {
                        "VISA" -> CardBrand.VISA
                        "MASTERCARD" -> CardBrand.MASTERCARD
                        "AMERICAN EXPRESS", "AMEX" -> CardBrand.AMEX
                        "DISCOVER" -> CardBrand.DISCOVER
                        "DINERS CLUB", "DINERS" -> CardBrand.DINERS
                        "JCB" -> CardBrand.JCB
                        else -> CardBrand.UNKNOWN
                    }

                    Timber.d("🎯 [BinInformation] Extracted real card brand: $brandStr → $cardBrand")
                } catch (e: Exception) {
                    Timber.w("Could not extract brand from binInformation: ${e.message}")
                }

                // Extract BIN
                try {
                    val binField = binInfoClass.getDeclaredField("bin")
                    binField.isAccessible = true
                    bin = binField.get(binInfo)?.toString() ?: ""
                    Timber.d("🎯 [BinInformation] Extracted BIN")
                } catch (e: Exception) {
                    Timber.w("Could not extract bin from binInformation: ${e.message}")
                }

                // Extract bank
                try {
                    val bankField = binInfoClass.getDeclaredField("bank")
                    bankField.isAccessible = true
                    bank = bankField.get(binInfo)?.toString() ?: ""
                    Timber.d("🎯 [BinInformation] Extracted bank: $bank")
                } catch (e: Exception) {
                    Timber.w("Could not extract bank from binInformation: ${e.message}")
                }

                // 💳 Extract card nature (CREDITO/DEBITO) from binInformation.type
                try {
                    val typeField = binInfoClass.getDeclaredField("type")
                    typeField.isAccessible = true
                    cardNatureStr = typeField.get(binInfo)?.toString() ?: ""
                    Timber.d("🎯 [BinInformation] Extracted card type: $cardNatureStr")
                } catch (e: Exception) {
                    Timber.w("Could not extract type from binInformation: ${e.message}")
                }

                // 🌍 Extract country/issuerCountry for international card detection
                val countryFieldNames = listOf(
                    "country", "countryCode", "issuerCountry", "issuerCountryCode",
                    "cardOrigin", "cardCountry", "origin", "issuingCountry", "emisor"
                )
                for (fieldName in countryFieldNames) {
                    try {
                        val countryField = binInfoClass.getDeclaredField(fieldName)
                        countryField.isAccessible = true
                        val countryValue = countryField.get(binInfo)?.toString() ?: ""
                        if (countryValue.isNotEmpty()) {
                            issuerCountryFromBlumon = countryValue
                            Timber.i("🌍 [BinInformation] Found country field '$fieldName' = $countryValue")
                            break
                        }
                    } catch (e: NoSuchFieldException) {
                        // Field doesn't exist, try next
                    } catch (e: Exception) {
                        Timber.w("🌍 [BinInformation] Error reading '$fieldName': ${e.message}")
                    }
                }
            }

            // Mask PAN from Track2 or BIN
            val maskedPan = if (sessionSnapshot.track2.isNotEmpty()) {
                maskPan(panDelTrack2(sessionSnapshot.track2))
            } else if (bin.isNotEmpty()) {
                "$bin******XXXX" // Use BIN with masked suffix
            } else {
                "************"
            }

            // 🌍 Determine if international card (3-level strategy)
            val isInternational = determineIsInternational(
                binInfoCountry = issuerCountryFromBlumon,
                emvIssuerCountry = sessionSnapshot.emvIssuerCountry,
                bin = bin
            )
            val processorCountry = issuerCountryFromBlumon.trim().takeIf { it.isNotEmpty() }
            val emvIssuerCountry = sessionSnapshot.emvIssuerCountry.trim().takeIf { it.isNotEmpty() }

            CardDetails(
                maskedPan = maskedPan,
                cardBrand = cardBrand,
                entryMode = entryMode,
                isInternational = isInternational,
                cardNature = CardNature.fromBlumonType(cardNatureStr),
                issuerCountryCode = processorCountry ?: emvIssuerCountry,
                issuerCountrySource = when {
                    processorCountry != null -> IssuerCountrySource.PROCESSOR
                    emvIssuerCountry != null -> IssuerCountrySource.EMV_5F28
                    else -> null
                },
            )
        } catch (e: Exception) {
            Timber.e(e, "Failed to extract card details from Blumon response - falling back to Track2 detection")
            // Fallback to old Track2 extraction method
            extractCardDetailsFromTrack2(
                track2 = sessionSnapshot.track2,
                entryMode = entryMode
            )
        }
    }

    /**
     * Extract CardDetails from Track2 data.
     *
     * Track2 format: PAN=Separator=Expiry=ServiceCode=Discretionary
     * Example: 4111111111111111=2512101...
     *
     * @param track2 Track2 data from chip/contactless (EMV tag 0x57)
     * @param entryMode How the card was read (CHIP, CONTACTLESS, SWIPE)
     * @return CardDetails with masked PAN, brand, entry mode
     */
    private fun extractCardDetailsFromTrack2(
        track2: String,
        entryMode: CardEntryMode,
    ): CardDetails {
        return try {
            // El número va antes del separador: `D` en el tag 57 del chip, `=` en la banda (ver panDelTrack2).
            val pan = panDelTrack2(track2)

            // Mask PAN (show first 6 and last 4 digits)
            val maskedPan = maskPan(pan)

            // Detect card brand from BIN (first 6 digits)
            val cardBrand = detectCardBrand(pan)

            // Extract BIN for international detection
            val bin = pan.take(6)

            // 🌍 Determine if international (using EMV + BIN lookup since no Blumon binInfo here)
            val isInternational = determineIsInternational(
                binInfoCountry = null,
                emvIssuerCountry = sessionSnapshot.emvIssuerCountry,
                bin = bin
            )
            val emvIssuerCountry = sessionSnapshot.emvIssuerCountry.trim().takeIf { it.isNotEmpty() }

            CardDetails(
                maskedPan = maskedPan,
                cardBrand = cardBrand,
                entryMode = entryMode,
                isInternational = isInternational,
                issuerCountryCode = emvIssuerCountry,
                issuerCountrySource = emvIssuerCountry?.let { IssuerCountrySource.EMV_5F28 },
            )
        } catch (e: Exception) {
            Timber.e(e, "Failed to extract card details from Track2")
            // Return safe default
            CardDetails(
                maskedPan = "************",
                cardBrand = CardBrand.UNKNOWN,
                entryMode = entryMode,
                isInternational = false,
            )
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // INTERNATIONAL CARD DETECTION (3-LEVEL STRATEGY)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 🌍 Determine if a card is international using a 3-level strategy.
     *
     * **Level 1 (Most Reliable):** binInformation.country from Blumon
     * - Blumon has BIN database and returns issuer country
     * - Works for ALL transaction types
     *
     * **Level 2 (Chip/Contactless):** EMV Tag 0x5F28 (Issuer Country Code)
     * - ISO 3166 numeric code (e.g., "484" = Mexico)
     * - May not be available for swipe/fallback
     *
     * **Level 3 (Fallback):** BIN lookup against known Mexican BINs
     * - Less reliable, only used when Level 1 and 2 unavailable
     * - Has false positives/negatives
     *
     * @param binInfoCountry Country from Blumon's binInformation (Level 1)
     * @param emvIssuerCountry EMV tag 0x5F28 Issuer Country Code (Level 2)
     * @param bin First 6-8 digits of card number (Level 3 fallback)
     * @return true if card is international, false if domestic (Mexico)
     */
    private fun determineIsInternational(
        binInfoCountry: String?,
        emvIssuerCountry: String? = null,
        bin: String?
    ): Boolean {
        // Level 1: binInformation.country from Blumon (most reliable)
        if (!binInfoCountry.isNullOrEmpty()) {
            val isMexico = binInfoCountry.equals("MX", ignoreCase = true) ||
                    binInfoCountry.equals("MEX", ignoreCase = true) ||
                    binInfoCountry.equals("Mexico", ignoreCase = true) ||
                    binInfoCountry.equals("México", ignoreCase = true) ||
                    binInfoCountry.contains("484") ||  // ISO 3166 numeric
                    binInfoCountry.contains("Mexico", ignoreCase = true)

            val result = !isMexico
            Timber.i("🌍 [International] Level 1 (Blumon): country='$binInfoCountry' → ${if (result) "INTERNATIONAL" else "DOMESTIC"}")
            return result
        }

        // Level 2: EMV Tag 0x5F28 (Issuer Country Code from chip/contactless)
        if (!emvIssuerCountry.isNullOrEmpty()) {
            // ISO 3166-1 numeric code: "484" = Mexico
            // May come as "484", "0484", or with padding
            val normalizedCode = emvIssuerCountry.trim().padStart(3, '0')
            val isMexico = normalizedCode == "484" ||
                    emvIssuerCountry == "484" ||
                    emvIssuerCountry == "0484"

            val result = !isMexico
            Timber.i("🌍 [International] Level 2 (EMV 5F28): code='$emvIssuerCountry' (normalized: $normalizedCode) → ${if (result) "INTERNATIONAL" else "DOMESTIC"}")
            return result
        }

        // Level 3: BIN lookup against known Mexican bank BINs (fallback)
        if (!bin.isNullOrEmpty() && bin.length >= 6) {
            val isLikelyMexican = isLikelyMexicanBin(bin)
            val result = !isLikelyMexican
            Timber.i("🌍 [International] Level 3 (BIN lookup) → ${if (result) "LIKELY INTERNATIONAL" else "LIKELY DOMESTIC"}")
            return result
        }

        // Default: Assume domestic if no data available
        Timber.w("🌍 [International] No country data available, assuming DOMESTIC")
        return false
    }

    /**
     * Check if a BIN is likely from a Mexican bank.
     *
     * ⚠️ WARNING: This is a FALLBACK method with known limitations:
     * - BIN ranges change frequently
     * - Some Mexican banks use international BINs
     * - Some international banks have Mexican BINs
     *
     * Only use when Blumon's binInformation.country is unavailable.
     *
     * Source: Common Mexican bank BIN prefixes
     */
    private fun isLikelyMexicanBin(bin: String): Boolean {
        // Known Mexican bank BIN prefixes (6 digits)
        // This list should be expanded based on actual transaction data
        val mexicanBinPrefixes = setOf(
            // BBVA Bancomer
            "400000", "400001", "400895", "403684", "406334", "410180",
            "411111", "415231", "417100", "417101", "422222", "428331",
            // Banamex / Citibanamex
            "432420", "451510", "454671", "455000", "489363", "493193",
            // Banorte
            "500000", "504363", "511785", "512912", "516758", "520000",
            // Santander
            "521000", "523456", "530000", "542418", "546554",
            // HSBC México
            "400360", "402191", "404091", "407440", "411250",
            // Scotiabank México
            "400217", "400835", "402658", "417432",
            // Inbursa
            "400470", "431510", "432920",
            // Banregio
            "410160", "410161", "423514",
            // Banco Azteca
            "451100", "464401", "464402",
        )

        val binPrefix = bin.take(6)

        // Check if BIN starts with any known Mexican prefix
        val isKnownMexican = mexicanBinPrefixes.any { prefix ->
            binPrefix.startsWith(prefix.take(binPrefix.length.coerceAtMost(prefix.length)))
        }

        // Additional heuristics for common Mexican patterns
        // Most Mexican cards use certain BIN ranges
        val isLikelyMexicanRange = when {
            binPrefix.startsWith("4") -> {
                // VISA: Many Mexican banks use 4xxxxx
                // But this is too broad - only trust explicit prefixes
                isKnownMexican
            }
            binPrefix.startsWith("5") -> {
                // Mastercard: 51-55 range
                // Mexican banks commonly use 51xxxx, 52xxxx
                isKnownMexican
            }
            binPrefix.startsWith("3") -> {
                // AMEX: 34, 37 - Usually international
                false
            }
            binPrefix.startsWith("6") -> {
                // Discover: Usually international
                false
            }
            else -> false
        }

        return isKnownMexican || isLikelyMexicanRange
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // ORDER ITEMS LOADING (for displaying in success screen receipt)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 📦 Load order items for displaying in payment success screen.
     *
     * **Purpose:**
     * When payment is for an order (Pedido Rápido or Servicio de Mesa), load the order items
     * to display itemized receipt in the success screen.
     *
     * **Flow:**
     * 1. Check if orderId is present (null = fast payment, skip loading)
     * 2. Call orderRepository.getOrder() to fetch full order details
     * 3. Extract items list from order
     * 4. Return items or null on error
     *
     * **Called from:**
     * - processCashPayment (after cash payment recorded successfully)
     * - handlePaymentSuccess (after card payment recorded successfully)
     *
     * @param orderId Order ID to load items for (null = fast payment, skip loading)
     * @return OrderData with items and remainingBalance, or null if error/not applicable
     */
    private data class OrderData(
        val items: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>,
        /** hz:59bd10f3:D2: sólo del SERVIDOR; `null` = no contestó (la copia de la terminal es de antes de este cobro). */
        val remainingBalance: java.math.BigDecimal?,
        val discountAmount: java.math.BigDecimal = java.math.BigDecimal.ZERO  // 🆕 Discount for receipt printing
    )

    private suspend fun loadOrderData(
        orderId: String?,
        /** Sólo el efectivo que quedó EN COLA: con la franja, el GET sólo esperaría su plazo (~25 s) y el servidor aún no tiene ese pago. */
        copiaLocalSiServidorMudo: Boolean = false,
    ): OrderData? {
        if (orderId == null) {
            Timber.d("📦 [Order Data] Skipping load - Fast payment (no order)")
            return null
        }

        Timber.d("📦 [Order Data] Loading data for order: $orderId")
        return try {
            val venueId = currentVenueId ?: authRepository.getVenueId()
            val backendOrder = if (!venueId.isNullOrBlank() && !(copiaLocalSiServidorMudo && connectionStateManager.servidorMudo())) {
                val result = orderRepository.getOrder(
                    venueId = venueId,
                    orderId = orderId
                )

                result.onSuccess { order ->
                    Timber.d("✅ [Order Data] Loaded ${order.items.size} items | remainingBalance=${order.remainingBalance} | paidAmount=${order.paidAmount}")
                    order.items.forEach { item ->
                        Timber.d("   - ${item.quantity}x ${item.productName} @ ${item.formattedTotalPrice}")

                        // ✅ FIX: Log modifiers to debug backend response
                        if (item.modifiers.isNotEmpty()) {
                            Timber.d("      Modifiers (${item.modifiers.size}):")
                            item.modifiers.forEach { modifier ->
                                Timber.d("         • ${modifier.name} (${modifier.formattedPrice})")
                            }
                        }
                    }

                    // ⭐ FIX: Update Room with fresh order data (paidAmount, remainingBalance)
                    // This ensures MenuScreen shows correct remaining balance after split payment
                    try {
                        orderSyncCoordinator.cacheBackendOrder(order)
                        Timber.d("💾 [Order Data] Updated Room with fresh payment data | paidAmount=${order.paidAmount} | remainingBalance=${order.remainingBalance}")
                    } catch (e: Exception) {
                        Timber.w(e, "⚠️ [Order Data] Failed to cache order to Room (non-blocking)")
                    }
                }.onFailure { error ->
                    Timber.e(error, "❌ [Order Data] Failed to load data for order $orderId")
                }

                result.getOrNull()
            } else {
                Timber.w("⚠️ [Order Data] Missing venueId - skipping backend fetch")
                null
            }

            val effectiveOrder = if (backendOrder != null && backendOrder.items.isNotEmpty()) {
                backendOrder
            } else {
                val localOrder = orderSyncCoordinator.getLocalOrder(orderId)
                if (localOrder != null) {
                    Timber.d("💾 [Order Data] Using local order fallback | items=${localOrder.items.size}")
                } else {
                    Timber.w("⚠️ [Order Data] Local order not found for $orderId")
                }
                localOrder
            }

            effectiveOrder?.let { order ->
                OrderData(
                    items = order.items,
                    remainingBalance = backendOrder?.remainingBalance,
                    discountAmount = order.discountAmount  // 🆕 Include discount for receipt printing
                )
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ [Order Data] Exception loading data for order $orderId")
            null
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // RECEIPT PRINTING
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 🖨️ Print physical receipt using PAX thermal printer.
     *
     * **Flow:**
     * 1. Get current Success state with payment data
     * 2. Call PrinterManager to print (generic receipt if backend registration failed)
     * 3. Update state to Printing (loading indicator)
     * 4. On success: Return to Success state
     * 5. On failure: Show PrintError state with retry option
     *
     * **Called from:** PaymentSuccessContent when user taps "Imprimir Recibo" button
     *
     * **Requirements:**
     * - Current state must be PaymentState.Success
     * - PAX printer must be available
     *
     * **Behavior:**
     * - If receipt exists (backend registration succeeded): Print full receipt with URL
     * - If receipt is null (backend failed/offline): Print generic receipt with basic payment data
     */
    fun printReceipt() {
        val currentState = _state.value
        if (currentState !is PaymentState.Success) {
            Timber.w("⚠️ [Print] Cannot print: Not in Success state")
            return
        }

        // ✅ REMOVED: No longer require receipt to exist - can print generic receipt
        if (currentState.receipt == null) {
            Timber.i("📄 [Print] No receipt from backend - will print generic receipt with payment data")
        }

        // R91: «Imprimiendo» desde el toque, ANTES de revisar la impresora: esa revisión espera el candado si la comanda de
        // apoyo de un folio está imprimiendo, y sin la bandera el botón seguía activo (dos toques = dos recibos).
        if (!_isPrinting.compareAndSet(false, true)) {
            Timber.d("🖨️ [Print] Ya hay una impresión en curso - se ignora el toque")
            return
        }
        val ventaGuardada = ventaLocal
        // na16c21f (Codex r1 #1): de qué VENTA es esta impresión; una devolución se compara por sus datos (su llave se borra al registrarla).
        val llaveDelCobro = if (currentState.isRefund) null else sessionSnapshot.paymentAttemptId
        // D50: de qué NEGOCIO es este cobro, tomado junto con su pantalla; sin él, el ticket sale sin razón social ni RFC.
        val negocioDelCobro = currentVenueId
        // Al tocar: `resetPayment()` los borra si la cajera sale mientras el recibo espera su turno.
        val esPortabilidad = if (_isSerializedInventoryActive.value) _isPortabilidad.value else null
        val serie = _serialNumber
        val categoria = _categoryName
        // hz:a5bfc2b4:D1: «Nuevo Pago», «Inicio» o «atrás» matan la pantalla; el recibo que espera la impresora sale de todos modos.
        viewModelScope.launch { withContext(NonCancellable) {
            try {
                Timber.i("🖨️ [Print] Starting receipt print")

                // 🖨️ Check printer status before printing
                val printerStatus = withContext(Dispatchers.IO) { printerManager.checkPrinterStatus() }  // R86: espera el candado fuera de Main
                Timber.d("🖨️ [Print] Printer status: code=${printerStatus.code}, ready=${printerStatus.isReady}, paper=${printerStatus.hasPaper}")

                if (!printerStatus.hasPaper) {
                    Timber.w("⚠️ [Print] No paper in printer")
                    mostrarErrorDeImpresion(printerStatus.message, currentState, llaveDelCobro, deRecibo = true)  // D19: papel o tapa, lo que diga la impresora
                    return@withContext
                }

                if (!printerStatus.isReady && !printerStatus.isPaperLow) {
                    Timber.w("⚠️ [Print] Printer not ready: ${printerStatus.message}")
                    mostrarErrorDeImpresion(printerStatus.message, currentState, llaveDelCobro, deRecibo = true)
                    return@withContext
                }

                if (printerStatus.isPaperLow) {
                    Timber.w("⚠️ [Print] Paper low - proceeding with print")
                }

                val orderDataForPrint = if (ventaGuardada == null && currentState.orderId != null && currentState.orderItems.isNullOrEmpty()) {
                    loadOrderData(currentState.orderId)
                } else {
                    null
                }
                val itemsForPrint = currentState.orderItems ?: orderDataForPrint?.items
                val discountForPrint = currentState.discountAmount ?: orderDataForPrint?.discountAmount?.toPlainString()

                if (currentState.orderId != null && itemsForPrint.isNullOrEmpty()) {
                    Timber.w("⚠️ [Print] Order has no items to print")
                    mostrarErrorDeImpresion("No se encontraron productos de la venta para imprimir. Intenta de nuevo.", currentState, llaveDelCobro, deRecibo = true)
                    return@withContext
                }

                val result = if (ventaGuardada != null) {
                    val propinaCents = currentState.tipAmount.orEmpty().ifBlank { "0" }.toBigDecimal().movePointRight(2).intValueExact()
                    com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada.imprimirEnPax(
                        ventaGuardada,
                        propinaCents,
                        printerManager,
                        secureStorage,
                        // hz:6e9bf65f:D17: el que ya se ve en pantalla; si todavía no llega, se mira la cola
                        recibo = currentState.receipt ?: com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada
                            .reciboSiYaSeRegistro(paymentQueueRepository, ventaGuardada, propinaCents),
                    )
                } else withContext(Dispatchers.IO) {
                    val fiscal = secureStorage.datosFiscalesDelTicket(negocioDelCobro)  // D50: sólo los del negocio del cobro
                    printerManager.printReceipt(
                        receiptUrl = currentState.receipt?.receiptUrl,  // ✅ FIX: Can be null for generic receipt
                        amount = currentState.amount,  // ⚠️ TOTAL (already includes tip)
                        authCode = currentState.authCode,
                        tipAmount = currentState.tipAmount,  // For display only (not added to amount)
                        cardDetails = currentState.cardDetails,  // 🎫 Pass card info for professional receipt
                        referenceNumber = currentState.referenceNumber,  // 🎫 Pass reference for receipt
                        venueName = secureStorage.getVenueName(),  // 🏪 Venue name for receipt header
                        venueLogoUrl = secureStorage.getVenueLogo(),  // 🏪 Venue logo (fallback to Avoqado)
                        venueLegalName = fiscal.legalName,  // 🧾 Razón social (D50: del negocio del cobro)
                        venueRfc = fiscal.rfc,  // 🧾 RFC
                        venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                        venueAddress = secureStorage.getVenueAddress(),  // 📍 Address
                        venueCity = secureStorage.getVenueCity(),
                        venueState = secureStorage.getVenueState(),
                        venueZipCode = secureStorage.getVenueZipCode(),
                        staffName = secureStorage.getStaffName(),  // 👤 Cashier name
                        orderNumber = OrderNumberFormatter.display(currentState.orderNumber ?: currentState.receipt?.orderNumber),  // 🆕 Order number (FOLIO)
                        orderItems = itemsForPrint,  // 🆕 Order items (for itemized receipt)
                        discountAmount = discountForPrint,  // 🆕 Discount for receipt printing
                        descuentos = currentState.receipt?.descuentos, // hz:eee2741e:D3: con su nombre
                        serviceChargeAmount = currentState.receipt?.cargo?.toPlainString(),
                        isRefund = currentState.isRefund,  // 💸 Pass refund flag for receipt header
                        isPortabilidad = esPortabilidad,  // 📱 Sale type for serialized inventory
                        serialNumber = serie,  // 📱 ICCID/serial for receipt
                        categoryName = categoria,  // 📱 Category name for receipt
                        autofacturaAvailable = currentState.receipt?.autofacturaAvailable ?: false,  // 🧾 Same QR, caption mentions autofactura
                        textosDelPie = secureStorage.textosDelPie(negocioDelCobro),  // hz:41d22374:D2 (D50: del negocio del cobro)
                    )
                }

                result.onSuccess {
                    Timber.i("✅ [Print] Receipt printed successfully")
                    // Done printing - button returns to "Imprimir"
                    _isPrinting.value = false
                }.onFailure { error ->
                    Timber.e(error, "❌ [Print] Failed to print receipt")
                    _isPrinting.value = false
                    mostrarErrorDeImpresion(error.message ?: "Error al imprimir ticket", currentState, llaveDelCobro, deRecibo = true)
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [Print] Unexpected error during print")
                _isPrinting.value = false
                mostrarErrorDeImpresion("Error inesperado al imprimir: ${e.message}", currentState, llaveDelCobro, deRecibo = true)
            } finally {
                _isPrinting.value = false // también en las salidas tempranas (sin papel, no lista, sin productos)
            }
        } }
    }

    /**
     * Dismiss print error and return to success screen.
     *
     * **Called from:** Error dialog in PaymentScreen when user taps "Cerrar"
     */
    fun dismissPrintError() {
        val currentState = _state.value
        if (currentState is PaymentState.PrintError) {
            // El recibo se arma de nuevo al volver: sin la marca repetía «Pago aprobado».
            val restaurado = currentState.previousState.copy(approvedAnimationShown = true)
            // D13: la copia del éxito pudo guardarse con el aviso de «no se pudo guardar»; si la libreta ya la dejó a salvo
            // mientras se veía el error de la impresora, ese aviso ya no es cierto.
            val sigueSinGuardar = sessionSnapshot.paymentAttemptId?.let(paymentAttemptLedger::aprobacionPendienteDeGuardar) == true
            _state.value = if (restaurado.aprobacionSinGuardar && !sigueSinGuardar) clearApprovalNotSavedState(restaurado) ?: restaurado else restaurado
            Timber.d("🔙 [Print] Dismissed print error, returned to Success state")
        }
    }

    /**
     * D19 (hz:b0c28cec:D19): «Reintentar impresión» del aviso «No se pudo imprimir». Sólo si el aviso salió del RECIBO: vuelve
     * al éxito guardado y pide ese mismo recibo una vez. No toca el cobro ni su registro. Un segundo toque rápido ya no
     * encuentra el aviso (y `printReceipt` tiene su candado de un recibo a la vez, R91): imprime uno.
     */
    fun reintentarImpresion() {
        val aviso = _state.value as? PaymentState.PrintError ?: return
        if (!aviso.deRecibo) return
        dismissPrintError()
        printReceipt()
    }

    /**
     * Send receipt to customer via email.
     *
     * **Called from:** PaymentSuccessContent "Enviar recibo" button dialog
     *
     * **Backend Endpoint:** POST /tpv/venues/{venueId}/payments/{paymentId}/send-receipt
     *
     * @param email Customer email address (validated in UI before calling)
     */
    fun sendReceiptByEmail(email: String) {
        val currentState = _state.value
        if (currentState !is PaymentState.Success) {
            Timber.w("⚠️ [SendReceipt] Cannot send: Not in Success state")
            _sendReceiptMessage.value = "Error: No hay pago completado"
            return
        }

        val receipt = currentState.receipt
        if (receipt == null) {
            Timber.w("⚠️ [SendReceipt] Cannot send: No receipt available (backend recording may have failed)")
            _sendReceiptMessage.value = "Error: No hay ticket disponible"
            return
        }

        viewModelScope.launch {
            try {
                Timber.i("📧 [SendReceipt] Sending receipt to: $email")
                _isSendingReceipt.value = true

                val request = com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptRequest(
                    recipientEmail = email
                )

                val response = paymentApiService.sendReceipt(
                    venueId = currentVenueId,
                    paymentId = receipt.paymentId,
                    request = request
                )

                if (response.isSuccessful && response.body()?.success == true) {
                    Timber.i("✅ [SendReceipt] Receipt sent successfully to $email")
                    _sendReceiptMessage.value = "✓ Ticket enviado a $email"
                } else {
                    val errorMessage = response.body()?.message ?: "Error al enviar ticket"
                    Timber.e("❌ [SendReceipt] Failed: $errorMessage")
                    _sendReceiptMessage.value = "Error: $errorMessage"
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [SendReceipt] Unexpected error sending receipt")
                _sendReceiptMessage.value = "Error de conexión: ${e.message}"
            } finally {
                _isSendingReceipt.value = false
            }
        }
    }

    /**
     * Send digital receipt via WhatsApp to the given phone number.
     *
     * **Called from:** PaymentSuccessContent WhatsApp dialog
     *
     * **Backend Endpoint:** POST /tpv/venues/{venueId}/payments/{paymentId}/send-whatsapp
     *
     * @param phone Full phone number with country code (e.g., "525512345678")
     */
    fun sendReceiptByWhatsApp(phone: String) {
        val currentState = _state.value
        if (currentState !is PaymentState.Success) {
            Timber.w("⚠️ [SendWhatsApp] Cannot send: Not in Success state")
            _sendReceiptMessage.value = "Error: No hay pago completado"
            return
        }

        val receipt = currentState.receipt
        if (receipt == null) {
            Timber.w("⚠️ [SendWhatsApp] Cannot send: No receipt available")
            _sendReceiptMessage.value = "Error: No hay ticket disponible"
            return
        }

        viewModelScope.launch {
            try {
                Timber.i("💬 [SendWhatsApp] Sending receipt to: $phone")
                _isSendingReceipt.value = true

                val request = com.jaac.avoqado_tpv.features.payment.data.dto.SendWhatsAppReceiptRequest(
                    recipientPhone = phone
                )

                val response = paymentApiService.sendReceiptWhatsApp(
                    venueId = currentVenueId,
                    paymentId = receipt.paymentId,
                    request = request
                )

                if (response.isSuccessful && response.body()?.success == true) {
                    Timber.i("✅ [SendWhatsApp] Receipt sent successfully to $phone")
                    _sendReceiptMessage.value = "✓ Ticket enviado por WhatsApp"
                } else {
                    val errorMessage = response.body()?.message ?: "Error al enviar por WhatsApp"
                    Timber.e("❌ [SendWhatsApp] Failed: $errorMessage")
                    _sendReceiptMessage.value = "Error: $errorMessage"
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [SendWhatsApp] Unexpected error sending receipt")
                _sendReceiptMessage.value = "Error de conexión: ${e.message}"
            } finally {
                _isSendingReceipt.value = false
            }
        }
    }

    /**
     * Clear send receipt message after displaying to user.
     *
     * **Called from:** PaymentScreen after showing toast/snackbar
     */
    fun clearSendReceiptMessage() {
        _sendReceiptMessage.value = null
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 📸 PROOF-OF-SALE (for SERIALIZED_INVENTORY module)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 📸 «Confirmar» de la foto de comprobante (bloque 0). La encola en la cola durable, con el número en su ranura y la
     * tienda de la sesión (la carpeta de Firebase es la de la tienda que la tomó), y la pantalla ve el estado de esa
     * ranura en [proofSlotStates]. No sube nada: la sube `PaymentSyncWorker`.
     */
    fun confirmProofOfSalePhoto(photoPath: String, paymentId: String, slot: ProofSlot, number: String?) {
        Timber.i("📸 [PROOF-OF-SALE] Confirmada | slot=$slot | paymentId=$paymentId")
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

    // ═══════════════════════════════════════════════════════════════════════════
    // 👤 CUSTOMER SEARCH (for email receipt dialog)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Search customers by name, email, or phone for the email receipt dialog.
     *
     * **Debounce:** Should be called from UI with 300ms debounce (via LaunchedEffect).
     *
     * @param query Search query (min 2 characters)
     */
    fun searchCustomersForReceipt(query: String) {
        if (query.length < 2) {
            _customerSearchState.value = CustomerSearchState.Idle
            return
        }

        viewModelScope.launch {
            _customerSearchState.value = CustomerSearchState.Loading
            Timber.d("🔍 [CustomerSearch] Searching for: $query")

            customerRepository.searchCustomers(
                venueId = currentVenueId,
                query = query,
                limit = 10
            ).onSuccess { customers ->
                _customerSearchState.value = CustomerSearchState.Success(customers)
                Timber.d("✅ [CustomerSearch] Found ${customers.size} customers")
            }.onFailure { error ->
                _customerSearchState.value = CustomerSearchState.Error(
                    error.message ?: "Error buscando clientes"
                )
                Timber.e(error, "❌ [CustomerSearch] Failed to search")
            }
        }
    }

    /**
     * Load recent customers for quick selection in email receipt dialog.
     *
     * **Called from:** Dialog's LaunchedEffect(Unit) on open.
     */
    fun loadRecentCustomersForReceipt() {
        viewModelScope.launch {
            _isLoadingRecentCustomers.value = true
            Timber.d("🕐 [CustomerSearch] Loading recent customers")

            customerRepository.getRecentCustomers(
                venueId = currentVenueId,
                limit = 10
            ).onSuccess { customers ->
                _recentCustomers.value = customers
                Timber.d("✅ [CustomerSearch] Loaded ${customers.size} recent customers")
            }.onFailure { error ->
                _recentCustomers.value = emptyList()
                Timber.e(error, "❌ [CustomerSearch] Failed to load recent customers")
            }

            _isLoadingRecentCustomers.value = false
        }
    }

    /**
     * Reset customer search state when dialog closes or user clears search.
     */
    fun resetCustomerSearch() {
        _customerSearchState.value = CustomerSearchState.Idle
    }

    /**
     * Print kitchen ticket (comanda) for food preparation.
     *
     * **Purpose:** Informative ticket for kitchen staff - NO prices, NO payment info.
     * Focus on products, modifiers, and special instructions.
     *
     * **Called from:** Order details modal in PaymentSuccessContent
     *
     * @param orderNumber Order number for identification
     * @param tableName Optional table name
     * @param orderItems List of order items with modifiers and notes
     */
    fun printKitchenTicket(
        orderNumber: String?,
        tableName: String? = null,
        orderItems: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>
    ) {
        val currentState = _state.value
        if (currentState !is PaymentState.Success) {
            Timber.w("⚠️ [Print] Cannot print kitchen ticket: Not in Success state")
            return
        }

        if (orderItems.isEmpty()) {
            Timber.w("⚠️ [Print] Cannot print kitchen ticket: No order items")
            return
        }
        val llaveDelCobro = if (currentState.isRefund) null else sessionSnapshot.paymentAttemptId
        viewModelScope.launch {
            // D19 (Codex r1 #3, r2 #1 y #2): la comanda nunca se tira (espera su turno en la impresora) y sólo suelta el candado
            // si ella lo tomó. Antes lo prendía y apagaba a ciegas: si terminaba mientras el recibo seguía, «Imprimir» volvía a
            // quedar activo y otro toque sacaba un segundo recibo. Se toma dentro de la corrutina para que una cancelación antes
            // de arrancar no lo deje prendido.
            val tomoElCandado = _isPrinting.compareAndSet(false, true)
            try {
                Timber.i("🖨️ [Print] Starting kitchen ticket print")

                val result = withContext(Dispatchers.IO) { printerManager.printKitchenTicket(
                    orderNumber = orderNumber,
                    tableName = tableName,
                    orderItems = orderItems,
                    staffName = null  // TODO: Get from auth context if needed
                ) }

                result.onSuccess {
                    Timber.i("✅ [Print] Kitchen ticket printed successfully")
                }.onFailure { error ->
                    Timber.e(error, "❌ [Print] Failed to print kitchen ticket")
                    mostrarErrorDeImpresion(error.message ?: "Error al imprimir comanda", currentState, llaveDelCobro)
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [Print] Unexpected error during kitchen ticket print")
                mostrarErrorDeImpresion("Error inesperado al imprimir: ${e.message}", currentState, llaveDelCobro)
            } finally {
                if (tomoElCandado) _isPrinting.value = false
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // CARD DETAIL HELPERS
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Mask PAN (Primary Account Number) for security.
     *
     * Format: First 6 digits + ******* + Last 4 digits
     * Example: 4111111111111111 → 411111******1111
     *
     * @param pan Full PAN (16 digits typically)
     * @return Masked PAN safe to log/store
     */
    private fun maskPan(pan: String): String {
        return when {
            pan.length < 10 -> "************"  // Too short, fully mask
            pan.length <= 16 -> {
                val first6 = pan.substring(0, 6)
                val last4 = pan.substring(pan.length - 4)
                val maskedCount = pan.length - 10
                "$first6${"*".repeat(maskedCount)}$last4"
            }
            else -> {
                // Very long PAN (Amex can be 15 digits)
                val first6 = pan.substring(0, 6)
                val last4 = pan.substring(pan.length - 4)
                "$first6******$last4"
            }
        }
    }

    /**
     * Detect card brand from BIN (Bank Identification Number).
     *
     * BIN = First 6 digits of PAN
     *
     * **Ranges:**
     * - VISA: 4xxxxx
     * - MASTERCARD: 51-55xxxx, 222100-272099xxxx
     * - AMEX: 34xxxx, 37xxxx
     * - DISCOVER: 6011xx, 622126-622925xxxx, 644-649xxx, 65xxxx
     *
     * @param pan Full PAN
     * @return CardBrand enum
     */
    /**
     * Detect card brand from AID (Application Identifier) — preferred for contactless.
     * AID prefix directly maps to the contactless kernel used.
     * Per Edgardo (2026-03-09): "Tendrías que considerar hacer este ajuste por AID"
     */
    private fun detectCardBrandFromAid(aid: String): CardBrand {
        if (aid.length < 10) return CardBrand.UNKNOWN
        val aidUpper = aid.uppercase()
        return when {
            aidUpper.startsWith("A000000004") -> CardBrand.MASTERCARD  // K2
            aidUpper.startsWith("A000000003") -> CardBrand.VISA        // K3
            aidUpper.startsWith("A000000025") -> CardBrand.AMEX        // K4
            else -> CardBrand.UNKNOWN
        }
    }

    private fun detectCardBrand(pan: String): CardBrand {
        if (pan.length < 4) return CardBrand.UNKNOWN

        return try {
            when {
                pan.startsWith("4") -> CardBrand.VISA
                pan.substring(0, 2).toInt() in 51..55 -> CardBrand.MASTERCARD
                pan.length >= 6 && pan.substring(0, 6).toInt() in 222100..272099 -> CardBrand.MASTERCARD
                pan.startsWith("34") || pan.startsWith("37") -> CardBrand.AMEX
                pan.startsWith("6011") -> CardBrand.DISCOVER
                pan.length >= 6 && pan.substring(0, 6).toInt() in 622126..622925 -> CardBrand.DISCOVER
                pan.length >= 3 && pan.substring(0, 3).toInt() in 644..649 -> CardBrand.DISCOVER
                pan.startsWith("65") -> CardBrand.DISCOVER
                else -> CardBrand.UNKNOWN
            }
        } catch (e: Exception) {
            Timber.w("Failed to detect card brand from PAN: %s", e.javaClass.simpleName) // revisión final E2: nunca el mensaje
            CardBrand.UNKNOWN
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 📸 STEP 4: SALE VERIFICATION (Photo + Barcode)
    // ═══════════════════════════════════════════════════════════════════════════

    // ─────────────────────────────────────────────────────────────────────────────
    // 🆕 PRE-PAYMENT VERIFICATION FUNCTIONS
    // These functions handle verification BEFORE payment processing.
    // Flow: CollectingTip → VerifyingPrePayment → SelectingMerchant → Payment
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * 📸 Add photo to PRE-payment verification state with immediate Firebase upload.
     *
     * **Flow:**
     * 1. Create VerificationPhoto with PENDING status
     * 2. Add to state immediately (shows local preview)
     * 3. Launch background coroutine to upload to Firebase
     * 4. Update state with UPLOADING → UPLOADED/ERROR
     *
     * @param photoPath Local file path of captured photo
     */
    fun addPrePaymentPhoto(photoPath: String) {
        val currentState = _state.value
        if (currentState is PaymentState.VerifyingPrePayment) {
            // Step 1: Create photo with PENDING status
            val newPhoto = VerificationPhoto(
                localPath = photoPath,
                status = PhotoUploadStatus.PENDING
            )

            // Step 2: Add to state immediately (shows local preview)
            val updatedPhotos = currentState.photos + newPhoto
            val photoIndex = updatedPhotos.size - 1
            _state.value = currentState.copy(photos = updatedPhotos)
            Timber.d("📸 [PRE-Verification] Added photo: $photoPath | index=$photoIndex | status=PENDING")

            // Step 3: Launch background upload
            viewModelScope.launch {
                uploadPhotoInBackground(photoPath, photoIndex)
            }
        } else {
            Timber.w("📸 [PRE-Verification] Cannot add photo - state is not VerifyingPrePayment: $currentState")
        }
    }

    /**
     * 📸 Upload photo to Firebase Storage in background.
     *
     * **Path Structure:**
     * venues/{venueSlug}/verifications/{YYYY-MM-DD}/{orderRef}_{index}.jpg
     *
     * Updates state with progress and final status (UPLOADED/ERROR).
     *
     * @param localPath Local file path of photo
     * @param photoIndex Index of photo in photos list (0-based)
     */
    private suspend fun uploadPhotoInBackground(localPath: String, photoIndex: Int) {
        val venueSlug = authRepository.getVenueSlug()
        if (venueSlug.isNullOrBlank()) {
            Timber.e("📸 [PRE-Verification] Cannot upload - no venueSlug")
            updatePhotoStatus(photoIndex, PhotoUploadStatus.ERROR, error = "No venueSlug disponible")
            return
        }

        // 🔧 FIX: Use orderReference from state (generated ONCE when entering VerifyingPrePayment)
        // This ensures photos match the orderNumber that will be sent to backend
        val currentState = _state.value
        val orderReference = if (currentState is PaymentState.VerifyingPrePayment) {
            currentState.orderReference ?: OrderNumberFormatter.buildReference(getOrderNumberForFlow())
        } else {
            OrderNumberFormatter.buildReference(getOrderNumberForFlow())
        }

        Timber.d("📸 [PRE-Verification] Uploading with orderRef=$orderReference | venue=$venueSlug | fromState=${currentState is PaymentState.VerifyingPrePayment}")

        // Update to UPLOADING status
        updatePhotoStatus(photoIndex, PhotoUploadStatus.UPLOADING)

        // Upload with progress tracking
        verificationUploadManager.uploadPhoto(
            localPath = localPath,
            venueSlug = venueSlug,
            orderReference = orderReference,
            photoIndex = photoIndex + 1,  // Convert to 1-based index for filename
            onProgress = { progress ->
                updatePhotoProgress(photoIndex, progress)
            }
        ).fold(
            onSuccess = { downloadUrl ->
                Timber.i("📸 [PRE-Verification] Upload complete | index=$photoIndex | url=$downloadUrl")
                updatePhotoStatus(photoIndex, PhotoUploadStatus.UPLOADED, firebaseUrl = downloadUrl)
            },
            onFailure = { error ->
                Timber.e(error, "📸 [PRE-Verification] Upload failed | index=$photoIndex")
                updatePhotoStatus(photoIndex, PhotoUploadStatus.ERROR, error = error.message ?: "Error desconocido")
            }
        )
    }

    /**
     * 📸 Update photo upload status in state.
     */
    private fun updatePhotoStatus(
        photoIndex: Int,
        status: PhotoUploadStatus,
        firebaseUrl: String? = null,
        error: String? = null
    ) {
        val currentState = _state.value
        if (currentState is PaymentState.VerifyingPrePayment && photoIndex in currentState.photos.indices) {
            val updatedPhoto = currentState.photos[photoIndex].copy(
                status = status,
                firebaseUrl = firebaseUrl,
                error = error
            )
            val updatedPhotos = currentState.photos.toMutableList().apply {
                set(photoIndex, updatedPhoto)
            }
            _state.value = currentState.copy(photos = updatedPhotos)
            Timber.d("📸 [PRE-Verification] Photo $photoIndex status → $status")
        }
    }

    /**
     * 📸 Update photo upload progress in state.
     */
    private fun updatePhotoProgress(photoIndex: Int, progress: Float) {
        val currentState = _state.value
        if (currentState is PaymentState.VerifyingPrePayment && photoIndex in currentState.photos.indices) {
            val updatedPhoto = currentState.photos[photoIndex].copy(
                uploadProgress = progress
            )
            val updatedPhotos = currentState.photos.toMutableList().apply {
                set(photoIndex, updatedPhoto)
            }
            _state.value = currentState.copy(photos = updatedPhotos)
            // Don't log every progress update to avoid log spam
        }
    }

    /**
     * 📸 Remove photo from PRE-payment verification state.
     *
     * Also deletes from Firebase Storage if already uploaded.
     *
     * @param index Index of photo to remove
     */
    fun removePrePaymentPhoto(index: Int) {
        val currentState = _state.value
        if (currentState is PaymentState.VerifyingPrePayment && index in currentState.photos.indices) {
            val photoToRemove = currentState.photos[index]

            // Delete from Firebase if already uploaded
            if (photoToRemove.isUploaded() && photoToRemove.firebaseUrl != null) {
                viewModelScope.launch {
                    verificationUploadManager.deletePhoto(photoToRemove.firebaseUrl)
                        .onFailure { Timber.w(it, "📸 [PRE-Verification] Failed to delete from Firebase") }
                }
            }

            val updatedPhotos = currentState.photos.toMutableList().apply {
                removeAt(index)
            }
            _state.value = currentState.copy(photos = updatedPhotos)
            Timber.d("📸 [PRE-Verification] Removed photo at index $index | remaining=${updatedPhotos.size}")
        }
    }

    /**
     * 📸 Add scanned barcode to PRE-payment verification state.
     *
     * @param barcode The scanned barcode value
     * @param format The barcode format (EAN_13, UPC_A, QR_CODE, etc.)
     */
    fun addPrePaymentBarcode(barcode: String, format: String) {
        val currentState = _state.value
        if (currentState is PaymentState.VerifyingPrePayment) {
            // Check if already scanned (prevent duplicates)
            if (currentState.scannedBarcodes.any { it.barcode == barcode }) {
                Timber.w("📸 [PRE-Verification] Barcode already scanned: $barcode")
                return
            }

            val scannedProduct = ScannedProduct(
                barcode = barcode,
                format = format,
                productName = null, // TODO: Lookup product by barcode from inventory
                productId = null,
                hasInventory = false
            )
            val updatedBarcodes = currentState.scannedBarcodes + scannedProduct
            _state.value = currentState.copy(scannedBarcodes = updatedBarcodes)
            Timber.d("📸 [PRE-Verification] Added barcode: $barcode ($format) | total=${updatedBarcodes.size}")
        } else {
            Timber.w("📸 [PRE-Verification] Cannot add barcode - state is not VerifyingPrePayment: $currentState")
        }
    }

    /**
     * 📸 Remove scanned barcode from PRE-payment verification state.
     *
     * @param barcode Barcode value to remove
     */
    fun removePrePaymentBarcode(barcode: String) {
        val currentState = _state.value
        if (currentState is PaymentState.VerifyingPrePayment) {
            val updatedBarcodes = currentState.scannedBarcodes.filter { it.barcode != barcode }
            _state.value = currentState.copy(scannedBarcodes = updatedBarcodes)
            Timber.d("📸 [PRE-Verification] Removed barcode: $barcode | remaining=${updatedBarcodes.size}")
        }
    }

    /**
     * 📸 Complete PRE-payment verification and proceed to merchant selection.
     *
     * Called when user taps "Continuar" in VerifyingPrePayment screen.
     * Stores verification data (Firebase URLs) and proceeds to SelectingMerchant state.
     *
     * **Validation:**
     * - If requirePhoto=true, at least one photo must be captured AND uploaded
     * - If requireBarcode=true, at least one barcode must be scanned
     * - All photos must be uploaded (canProceed() checks this)
     * - Only proceeds if canProceed() returns true
     */
    fun completePrePaymentVerification() {
        val currentState = _state.value
        if (currentState !is PaymentState.VerifyingPrePayment) {
            Timber.w("📸 [PRE-Verification] Cannot complete - state is not VerifyingPrePayment")
            return
        }

        if (!currentState.canProceed()) {
            Timber.w("📸 [PRE-Verification] Cannot proceed - requirements not met")
            Timber.w("📸 [PRE-Verification] requirePhoto=${currentState.requirePhoto} | photos=${currentState.photos.size}")
            Timber.w("📸 [PRE-Verification] allUploaded=${currentState.allPhotosUploaded} | hasError=${currentState.hasUploadError}")
            Timber.w("📸 [PRE-Verification] requireBarcode=${currentState.requireBarcode} | barcodes=${currentState.scannedBarcodes.size}")
            return
        }

        // 💾 Store verification data in session snapshot (Firebase URLs)
        val verificationContext = VerificationContext(
            photos = currentState.uploadedPhotoUrls,
            barcodes = currentState.scannedBarcodes,
            orderReference = currentState.orderReference
        )
        Timber.d("📸 [PRE-Verification] Stored verification data: photos=${verificationContext.photos.size} (Firebase URLs) | barcodes=${verificationContext.barcodes.size} | orderRef=${verificationContext.orderReference}")
        updateSessionSnapshot(
            reason = "completePrePaymentVerification",
            amountOverride = currentState.amount,
            tipOverride = currentState.tipAmount,
            ratingOverride = currentState.rating,
            verificationContextOverride = verificationContext
        )

        // Calculate total and proceed to merchant selection
        val totalAmount = calculateTotal(currentState.amount, currentState.tipAmount)
        Timber.d("📸 [PRE-Verification] Proceeding to merchant selection: amount=${currentState.amount} | tip=${currentState.tipAmount} | total=$totalAmount")
        proceedToMerchantSelection(currentState.amount, currentState.tipAmount, totalAmount, currentState.rating)
    }

    /**
     * 📸 Skip PRE-payment verification and proceed to merchant selection.
     *
     * Called when user taps "Saltar" in VerifyingPrePayment screen.
     * Only available when canSkip() returns true (no mandatory requirements).
     *
     * **Logic:**
     * - If requirePhoto=false AND requireBarcode=false → Skip allowed
     * - If ANY requirement is mandatory → Skip NOT allowed (button hidden in UI)
     */
    fun skipPrePaymentVerification() {
        val currentState = _state.value
        if (currentState !is PaymentState.VerifyingPrePayment) {
            Timber.w("📸 [PRE-Verification] Cannot skip - state is not VerifyingPrePayment")
            return
        }

        if (!currentState.canSkip()) {
            Timber.w("📸 [PRE-Verification] Cannot skip - verification is required")
            Timber.w("📸 [PRE-Verification] requirePhoto=${currentState.requirePhoto} | requireBarcode=${currentState.requireBarcode}")
            return
        }

        Timber.d("📸 [PRE-Verification] Skipped - no verification data stored")
        updateSessionSnapshot(
            reason = "skipPrePaymentVerification",
            amountOverride = currentState.amount,
            tipOverride = currentState.tipAmount,
            ratingOverride = currentState.rating,
            verificationContextClear = true
        )

        // Calculate total and proceed to merchant selection
        val totalAmount = calculateTotal(currentState.amount, currentState.tipAmount)
        Timber.d("📸 [PRE-Verification] Skipping → merchant selection: amount=${currentState.amount} | tip=${currentState.tipAmount} | total=$totalAmount")
        proceedToMerchantSelection(currentState.amount, currentState.tipAmount, totalAmount, currentState.rating)
    }

    /**
     * 📸 Go back from PRE-payment verification to previous step.
     *
     * Called when user taps back button in VerifyingPrePayment screen.
     * Returns to CollectingTip (or CollectingRating if tip is disabled).
     */
    fun goBackFromPrePaymentVerification() {
        val currentState = _state.value
        if (currentState !is PaymentState.VerifyingPrePayment) {
            Timber.w("📸 [PRE-Verification] Cannot go back - state is not VerifyingPrePayment")
            return
        }

        // Go back to appropriate previous screen
        when {
            shouldShowTipScreen() -> {
                Timber.d("📸 [PRE-Verification] Going back to CollectingTip")
                _state.value = PaymentState.CollectingTip(
                    amount = currentState.amount,
                    rating = currentState.rating,
                    tipAmount = currentState.tipAmount
                )
            }
            shouldShowRatingScreen() -> {
                Timber.d("📸 [PRE-Verification] Going back to CollectingRating (tip disabled)")
                _state.value = PaymentState.CollectingRating(
                    amount = currentState.amount,
                    rating = currentState.rating ?: 0
                )
            }
            else -> {
                Timber.d("📸 [PRE-Verification] Going back to EnteringAmount (rating & tip disabled)")
                _state.value = PaymentState.EnteringAmount(amount = currentState.amount)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // POST-PAYMENT VERIFICATION FUNCTIONS (Legacy - to be removed after migration)
    // These functions handle verification AFTER payment processing.
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * 📸 Add captured photo to verification state.
     *
     * Called from VerificationScreen when user captures a photo with CameraPreviewScreen.
     *
     * @param photoPath Local file path of captured photo
     */
    fun addVerificationPhoto(photoPath: String) {
        val currentState = _state.value
        if (currentState is PaymentState.Verifying) {
            val updatedPhotos = currentState.capturedPhotos + photoPath
            _state.value = currentState.copy(capturedPhotos = updatedPhotos)
            Timber.d("📸 [Verification] Added photo: $photoPath | total=${updatedPhotos.size}")
        } else {
            Timber.w("📸 [Verification] Cannot add photo - state is not Verifying: $currentState")
        }
    }

    /**
     * 📸 Remove photo from verification state.
     *
     * @param index Index of photo to remove
     */
    fun removeVerificationPhoto(index: Int) {
        val currentState = _state.value
        if (currentState is PaymentState.Verifying) {
            val updatedPhotos = currentState.capturedPhotos.toMutableList().apply {
                if (index in indices) removeAt(index)
            }
            _state.value = currentState.copy(capturedPhotos = updatedPhotos)
            Timber.d("📸 [Verification] Removed photo at index $index | remaining=${updatedPhotos.size}")
        }
    }

    /**
     * 📸 Add scanned barcode to verification state.
     *
     * Called from VerificationScreen when user scans a barcode with BarcodeScannerScreen.
     *
     * @param barcode The scanned barcode value
     * @param format The barcode format (EAN_13, UPC_A, QR_CODE, etc.)
     */
    fun addScannedBarcode(barcode: String, format: String) {
        val currentState = _state.value
        if (currentState is PaymentState.Verifying) {
            // Check if already scanned (prevent duplicates)
            if (currentState.scannedBarcodes.any { it.barcode == barcode }) {
                Timber.w("📸 [Verification] Barcode already scanned: $barcode")
                return
            }

            val scannedProduct = ScannedProduct(
                barcode = barcode,
                format = format,
                productName = null, // TODO: Lookup product by barcode from inventory
                productId = null,
                hasInventory = false
            )
            val updatedBarcodes = currentState.scannedBarcodes + scannedProduct
            _state.value = currentState.copy(scannedBarcodes = updatedBarcodes)
            Timber.d("📸 [Verification] Added barcode: $barcode ($format) | total=${updatedBarcodes.size.toString()}")
        } else {
            Timber.w("📸 [Verification] Cannot add barcode - state is not Verifying: $currentState")
        }
    }

    /**
     * 📸 Remove scanned barcode from verification state.
     *
     * @param barcode Barcode value to remove
     */
    fun removeScannedBarcode(barcode: String) {
        val currentState = _state.value
        if (currentState is PaymentState.Verifying) {
            val updatedBarcodes = currentState.scannedBarcodes.filter { it.barcode != barcode }
            _state.value = currentState.copy(scannedBarcodes = updatedBarcodes)
            Timber.d("📸 [Verification] Removed barcode: $barcode | remaining=${updatedBarcodes.size}")
        }
    }

    /**
     * 📸 Confirm verification and upload data.
     *
     * **Flow:**
     * 1. Validate requirements (photo/barcode if required)
     * 2. Upload photos to Firebase Storage
     * 3. Send verification data to backend API
     * 4. Transition to Success state
     *
     * Called when user taps "Confirmar" in VerificationScreen.
     */
    fun confirmVerification() {
        val currentState = _state.value
        if (currentState !is PaymentState.Verifying) {
            Timber.w("📸 [Verification] Cannot confirm - state is not Verifying")
            return
        }

        viewModelScope.launch {
            try {
                // Mark as uploading
                _state.value = currentState.copy(isUploading = true, error = null)
                Timber.d("📸 [Verification] Starting upload | photos=${currentState.capturedPhotos.size} | barcodes=${currentState.scannedBarcodes.size}")

                // TODO: Phase 6 - Upload photos to Firebase Storage
                // TODO: Phase 6 - Send verification data to backend API

                // For now, just log and transition to success
                Timber.i("✅ [Verification] Verification confirmed | paymentId=${currentState.paymentId}")

                // Transition back to Success state with verificationCompleted=true to prevent loop
                _state.value = PaymentState.Success(
                    authCode = currentState.paymentId, // Use paymentId as authCode
                    amount = currentState.amount,
                    orderId = currentState.orderId,
                    orderNumber = currentState.orderNumber,
                    receipt = currentState.receipt, // 🆕 Preserve receipt for QR code display
                    cardDetails = null,
                    referenceNumber = null,
                    orderItems = null,
                    remainingBalance = null,
                    discountAmount = null,
                    verificationCompleted = true  // ⚠️ CRITICAL: Prevents infinite verification loop
                )

            } catch (e: Exception) {
                Timber.e(e, "📸 [Verification] Upload failed")
                _state.value = currentState.copy(
                    isUploading = false,
                    error = "Error al subir verificación: ${e.message}"
                )
            }
        }
    }

    /**
     * 📸 Skip verification step.
     *
     * Transitions directly to Success state without uploading verification data.
     * Used when verification is optional or user chooses to skip.
     */
    fun skipVerification() {
        val currentState = _state.value
        if (currentState !is PaymentState.Verifying) {
            Timber.w("📸 [Verification] Cannot skip - state is not Verifying")
            return
        }

        Timber.d("📸 [Verification] Skipped by user | paymentId=${currentState.paymentId}")

        // Transition to Success state
        _state.value = PaymentState.Success(
            authCode = currentState.paymentId, // Use paymentId as authCode
            amount = currentState.amount,
            orderId = currentState.orderId,
            orderNumber = currentState.orderNumber,
            receipt = currentState.receipt, // 🆕 Preserve receipt for QR code display
            cardDetails = null,
            referenceNumber = null,
            orderItems = null,
            remainingBalance = null,
            discountAmount = null,
            verificationCompleted = true  // 🆕 Prevent re-triggering verification
        )
    }

    /**
     * 📸 Check if verification step should be shown for this venue.
     *
     * Conditions:
     * 1. showVerificationScreen is enabled in TpvSettings
     * 2. Venue type is in list of applicable types (retail, telecomunicaciones, etc.)
     *
     * @return true if verification should be shown
     */
    fun shouldShowVerificationStep(): Boolean {
        if (!hasFeature(PaymentFeature.PROOF_OF_SALE)) {
            Timber.d("📸 [Verification] Not showing - proof-of-sale disabled")
            return false
        }
        // TODO: Check venue type against applicable types
        Timber.d("📸 [Verification] Should show verification screen (proof-of-sale)")
        return true
    }

    /**
     * 📸 Start verification step after successful payment.
     *
     * Called from PaymentScreen after PaymentState.Success to transition to Verifying.
     *
     * @param paymentId The payment ID from success state
     * @param amount The payment amount
     * @param orderId Optional order ID
     * @param orderNumber Optional order number for display
     */
    fun startVerificationStep(
        paymentId: String,
        amount: String,
        orderId: String? = null,
        orderNumber: String? = null,
        receipt: com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt? = null  // 🆕 Preserve receipt for QR code
    ) {
        // Removed: Internal shouldShowVerificationStep() check
        // Caller (PaymentScreen) already validated using collected tpvSettings StateFlow
        // This fixes the race condition where _tpvSettings.value could be null

        Timber.i("📸 [Verification] Starting verification step | paymentId=$paymentId | amount=$amount | hasReceipt=${receipt != null}")
        _state.value = PaymentState.Verifying(
            paymentId = paymentId,
            amount = amount,
            orderId = orderId,
            orderNumber = orderNumber,
            capturedPhotos = emptyList(),
            scannedBarcodes = emptyList(),
            isUploading = false,
            uploadProgress = 0f,
            error = null,
            receipt = receipt  // 🆕 Preserve receipt for QR code after verification
        )
    }

    override fun onCleared() {
        super.onCleared()
        // 🧾 SDK propio (ronda 1, C): la venta del motor no sobrevive a su pantalla, y desde aquí nada del motor toca las banderas.
        // `isActive` ya es false (el alcance se canceló antes): vale el Job del flujo que todavía no termina.
        synchronized(candadoDeLaDespedida) { despedido = true }
        val corte = ventaDelMotor?.takeIf { it.reloj.folio.valor == sessionSnapshot.paymentAttemptId && flujoDelCobro?.isCompleted == false }
            ?.let { pedirElCorte(it) }?.also { it.start() }
        cortarLaDevolucionDelMotor()
        // 🛑 Ruling 96: una salida sin resetPayment() no se lleva el desenlace retenido de un cobro del POS.
        enviarDesenlaceRetenidoAlSalir()
        // 🔓 D26: la pantalla dueña se fue: se suelta la propiedad de SU solicitud (la vinculada, que sobrevive a `resetPayment` y a
        // emitir; Codex r2 #7) y la terminal le dice al SERVIDOR lo que diría la sonda (con un final ya emitido, sólo lo repite).
        // El venue del cobro se fija al empezar a cobrar; si la pantalla se fue antes (p. ej. en «Seleccionar Cuenta»), el de la sesión.
        socketManager.alMorirUnaPantallaDeCobro(solicitudVinculada, currentVenueId.ifBlank { authRepository.getVenueId() ?: secureStorage.getVenueId() }) {
            // Hito 3: primero el corte del motor, para que lo que se le conteste a la tablet ya lo sepa.
            corte?.let { withTimeoutOrNull(ESPERA_DEL_CORTE_MS) { it.await() } }
        }
        // 6a2254: la pantalla que se va ya no muestra el error del efectivo. Sólo quita SU marca (D666).
        paymentStateHolder.quitarEfectivoSinRegistro(pantallaDeCobro)
        // 🔒 The state collector died with viewModelScope — never leave the singleton flags stuck
        // true. A stuck money-window flag would refuse every future POS cancel; a stuck
        // charge-active flag would refuse every future POS CHARGE («La terminal tiene otro cobro en curso…»)
        // until an app restart — the exact bug this signal exists to fix.
        // 🧾 R86: con un registro de tarjeta en vuelo la ventana del dinero NO se cierra aquí. El POST es NonCancellable y sigue
        // tras salir del éxito (que se ve ANTES de que termine el registro); el `finally` de handlePaymentSuccess suelta las dos
        // banderas al terminar. Cerrarla aquí dejaba a «Pedidos por pagar» cobrar el mismo folio otra vez a media espera.
        // 🔴 D666: sólo si ninguna otra pantalla de cobro nació después. Ésta muere ~700 ms después de salir (la animación de la
        // navegación) y en ese rato otra ya pudo encender sus banderas: apagarlas aquí le quitaba la protección a esa venta.
        if (paymentStateHolder.salePantallaDeCobro(pantallaDeCobro, soltarVentanaDelDinero = !recordingInFlight)) {
            criticalNetworkOperationManager.setPaymentFlowInProgress(false)
            Timber.d("♻️ [PaymentViewModel] onCleared: pantalla #%d soltó las banderas", pantallaDeCobro)
        } else {
            Timber.d("♻️ [PaymentViewModel] onCleared: pantalla #%d; otra pantalla de cobro nació después, sus banderas no se tocan", pantallaDeCobro)
        }
    }
}
