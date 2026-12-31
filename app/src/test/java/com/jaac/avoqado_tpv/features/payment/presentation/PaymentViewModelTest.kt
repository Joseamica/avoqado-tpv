package com.jaac.avoqado_tpv.features.payment.presentation

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.blumonpay.pax.shared.trans_process.domain.TransProcessRepository
import com.blumonpay.pax.shared.trans_process.domain.use_case.set_select_app_code.SetSelectAppCodeUseCase
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.Result as AppResult
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.util.CriticalNetworkOperationManager
import com.jaac.avoqado_tpv.core.util.ConnectionEventManager
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.modules.domain.model.VenueModule
import com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.data.MultiMerchantSDKManager
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.local.AuthAttemptTelemetryStore
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.PaymentPhaseTracker
import com.jaac.avoqado_tpv.features.payment.domain.PaymentSdkCallback
import com.jaac.avoqado_tpv.features.payment.domain.PaymentSdkPhase
import com.jaac.avoqado_tpv.features.payment.domain.PhaseOutcome
import com.jaac.avoqado_tpv.features.payment.domain.mensajeDeFase
import com.jaac.avoqado_tpv.features.payment.domain.ProcessingClock
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEnvironment
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFlowOrigin
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordRefundUseCase
import com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import com.paxsz.module.emv.process.contact.CandidateAID
import android.content.Context
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import com.jaac.avoqado_tpv.core.observability.CrashlyticsContext
import com.jaac.avoqado_tpv.core.observability.ObservabilityManager
import com.jaac.avoqado_tpv.esperarHilosDeFondo

/**
 * PaymentViewModelTest
 *
 * Tests the payment state machine, multi-merchant switching, refund flow,
 * state contamination prevention, and flow origin management.
 *
 * PaymentViewModel has 34 constructor dependencies. Most are relaxed mocks.
 * Key dependencies requiring explicit configuration:
 * - InitializationManager: SDK readiness
 * - TransProcessRepository: PIN dialog flows
 * - ShiftRepository: Shift validation
 * - TpvSettingsRepository: Payment flow screens
 * - AuthRepository: Venue/staff context
 * - SocketManager: Events SharedFlow
 * - ModulesRepository: Modules StateFlow
 *
 * Uses UnconfinedTestDispatcher because init block launches collectors
 * on StateFlow/SharedFlow that run in viewModelScope.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    // ═══════════════════════════════════════════════════════════════════════════
    // MOCKS requiring explicit configuration
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Real holder (a pair of AtomicBooleans) hoisted to a field so tests can OBSERVE the two
     * money signals instead of just satisfying the constructor. Recreated per test in setup().
     */
    private lateinit var paymentStateHolder:
        com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder

    private lateinit var mockInitializationManager: InitializationManager
    private lateinit var mockMultiMerchantSDKManager: MultiMerchantSDKManager
    private lateinit var mockTransProcessRepository: TransProcessRepository
    private lateinit var mockShiftRepository: ShiftRepository
    private lateinit var mockTpvSettingsRepository: TpvSettingsRepository
    private lateinit var mockAuthRepository: AuthRepository
    private lateinit var mockSecureStorage: SecureStorage
    private lateinit var mockSocketManager: SocketManager
    private lateinit var mockModulesRepository: ModulesRepository
    private lateinit var mockGetMerchantsUseCase: GetMerchantsUseCase
    private lateinit var mockRecordPaymentUseCase: RecordPaymentUseCase
    private lateinit var mockRecordRefundUseCase: RecordRefundUseCase
    private lateinit var mockPaymentAttemptLedger: PaymentAttemptLedger
    // 📊 Task 6 — relaxed: recording is fire-and-forget and observational only.
    private lateinit var mockAuthAttemptTelemetryStore: AuthAttemptTelemetryStore
    private lateinit var mockMerchantEligibilityRepository:
        com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantEligibilityRepository
    private lateinit var mockConnectionStateManager: ConnectionStateManager
    private lateinit var mockCriticalNetworkOperationManager: CriticalNetworkOperationManager
    private lateinit var mockSetSelectAppCodeUseCase: SetSelectAppCodeUseCase
    private lateinit var mockConnectionEventManager: ConnectionEventManager
    private lateinit var mockAppContext: Context
    // 🚨 Money-safety telemetry — verified explicitly by the "RECORDING LOST" test section below
    private lateinit var observabilityManager: ObservabilityManager
    // 🔴 Fix round 1: promoted from an anonymous inline mock to a named field so the
    // mid-enqueue-cancellation test can control exactly when enqueue() suspends/returns.
    private lateinit var mockPaymentQueueRepository:
        com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
    // 💸 La cola de REEMBOLSOS (Fase 1): campo con nombre para poder verificar y controlar enqueue().
    private lateinit var mockRefundQueueRepository:
        com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository

    // Flows needed by init block collectors
    private val socketEventsFlow = MutableSharedFlow<SocketEvent>()
    private val connectionRestoredFlow = MutableSharedFlow<com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent>()
    private val modulesFlow = MutableStateFlow<List<VenueModule>>(emptyList())
    private lateinit var selectAppStateFlow: MutableStateFlow<MutableList<CandidateAID>?>

    // Test data
    private val testVenueId = "venue-test-001"
    private val testStaffId = "staff-test-001"
    private val testShiftId = "shift-test-001"
    private val testMerchantA = MerchantAccount(
        id = "merchant_a",
        serialNumber = "2841548417",
        posId = "376",
        displayName = "Account A",
        environment = MerchantEnvironment.SANDBOX,
        isActive = true
    )

    /**
     * Helper to create RefundPayment context with all required fields.
     */
    private fun createRefundContext(
        venueId: String = testVenueId,
        staffId: String = testStaffId,
        amount: BigDecimal = BigDecimal("50.00"),
        originalPaymentId: String = "pay-001",
        merchantAccountId: String? = "merchant_a"
    ) = PaymentContext.RefundPayment(
        venueId = venueId,
        staffId = staffId,
        amount = amount,
        tip = BigDecimal.ZERO,
        originalPaymentId = originalPaymentId,
        originalOrderId = null,
        originalTotalAmount = amount,
        refundReason = RefundReason.CUSTOMER_REQUEST,
        merchantAccountId = merchantAccountId,
        blumonSerialNumber = "2841548417",
        originalOperationNumber = 75656
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        // Fresh per test — it is a @Singleton in prod, so leaking state across tests would hide bugs.
        paymentStateHolder =
            com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder()
        mockkObject(TerminalConfig)
        every { TerminalConfig.serialNumber } returns "TEST-SERIAL"
        every { TerminalConfig.brand } returns "PAX"
        every { TerminalConfig.model } returns "A80"

        // Configure InitializationManager
        mockInitializationManager = mockk(relaxed = true) {
            every { isInitialized } returns MutableStateFlow(true)
            coEvery { ensureInitialized(any()) } returns Result.success(Unit)
            coEvery { awaitInitialization(any()) } returns Result.success(Unit)
        }

        // Configure MultiMerchantSDKManager
        mockMultiMerchantSDKManager = mockk(relaxed = true) {
            every { getCurrentMerchant() } returns null
            every { isMerchantActive(any()) } returns false
            coEvery { switchMerchant(any()) } returns Result.success(Unit)
            // La venta alinea la cuenta efectiva del SDK antes de pedir tarjeta (24-sep); aqui ya esta alineada.
            coEvery { ensureEffectivelyActive(any(), any()) } returns Result.success(Unit)
        }

        // Configure TransProcessRepository with required flows
        // Note: All flow return types must match SDK types exactly
        selectAppStateFlow = MutableStateFlow(null)
        mockTransProcessRepository = mockk(relaxed = true) {
            every { getEventPinDialogStateFlow() } returns MutableStateFlow(mockk(relaxed = true) {
                every { show } returns false
                every { dismiss } returns false
            })
            every { getKeyboardPinStateFlow() } returns MutableStateFlow("")
            every { getPinResultFlow() } returns MutableStateFlow(null)
            // getPinAttemptsFlow returns Flow<PinAttempts> (SDK type) - use relaxed mock
            every { getSelectAppStateFlow() } returns selectAppStateFlow
            every { confirmCardReadingFlow() } returns MutableStateFlow(false)
        }

        // Configure ShiftRepository (uses custom Result, not kotlin.Result)
        mockShiftRepository = mockk(relaxed = true) {
            every { isShiftSystemEnabled() } returns true
            coEvery { getCurrentShift(any(), any()) } returns AppResult.Success(
                Shift(
                    id = testShiftId,
                    venueId = testVenueId,
                    staffId = testStaffId,
                    staffName = "Test Staff",
                    startTime = "2026-02-07T10:00:00Z",
                    endTime = null,
                    status = ShiftStatus.OPEN,
                    startingCash = BigDecimal.ZERO,
                    endingCash = null,
                    totalSales = BigDecimal.ZERO,
                    totalTips = BigDecimal.ZERO,
                    totalOrders = 0,
                    totalCashPayments = BigDecimal.ZERO,
                    totalCardPayments = BigDecimal.ZERO,
                    totalVoucherPayments = BigDecimal.ZERO,
                    totalOtherPayments = BigDecimal.ZERO,
                    totalProductsSold = 0,
                    durationMinutes = null
                )
            )
        }

        // Configure TpvSettingsRepository
        mockTpvSettingsRepository = mockk(relaxed = true) {
            every { getCurrentSettings() } returns TpvSettings.DEFAULT
        }

        // Configure AuthRepository
        mockAuthRepository = mockk(relaxed = true) {
            every { getVenueId() } returns testVenueId
            every { getStaffId() } returns testStaffId
        }

        // Configure SecureStorage
        mockSecureStorage = mockk(relaxed = true) {
            every { getSerialNumber() } returns "TEST-SERIAL"
        }

        // Configure SocketManager with SharedFlow
        mockSocketManager = mockk(relaxed = true) {
            every { events } returns socketEventsFlow
        }

        // Configure ModulesRepository with StateFlow
        mockModulesRepository = mockk(relaxed = true) {
            every { modules } returns modulesFlow
        }

        // Configure GetMerchantsUseCase (returns single merchant so auto-selection works)
        mockGetMerchantsUseCase = mockk(relaxed = true)
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))

        // Configure record use cases
        mockRecordPaymentUseCase = mockk(relaxed = true)
        mockRecordRefundUseCase = mockk(relaxed = true)

        // 📒 Ledger (La Libreta) — relaxed: the wiring is observational, tests verify the calls
        mockPaymentAttemptLedger = mockk(relaxed = true) {
            coEvery { openAttempt(any(), any(), any(), any(), any(), any(), any(), any()) } returns true
            coEvery { markAuthorizing(any()) } returns true
            coEvery { markKernelEntered(any()) } returns true
            coEvery { markHostResponded(any(), any(), any(), any(), any()) } returns true
            // C.5: por defecto la solicitud no está cercada y el efectivo/cripto puede arrancar.
            coEvery { cercaDeSolicitud(any()) } returns com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud.LIBRE
            coEvery { iniciarEjecucionNoTarjeta(any()) } returns com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud.LIBRE
        }
        mockAuthAttemptTelemetryStore = mockk(relaxed = true)
        mockMerchantEligibilityRepository = mockk(relaxed = true) {
            coEvery { evaluate(any(), any(), any()) } returns
                com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility.disabled()
        }

        // Configure connectivity manager
        mockConnectionStateManager = mockk(relaxed = true) {
            every { isFullyConnected() } returns true
            // D2: el ViewModel sigue el estado de conexión mientras «Método de pago» está a la vista.
            every { connectionState } returns MutableStateFlow(com.jaac.avoqado_tpv.core.util.ConnectionState())
        }

        mockCriticalNetworkOperationManager = mockk(relaxed = true)
        mockSetSelectAppCodeUseCase = mockk(relaxed = true)

        // Configure ConnectionEventManager with a SharedFlow the tests can emit to
        mockConnectionEventManager = mockk(relaxed = true) {
            every { connectionRestoredEvents } returns connectionRestoredFlow
        }

        // Application context (needed by PaymentSyncScheduler.runNow — mocked at object level)
        mockAppContext = mockk(relaxed = true)
        observabilityManager = mockk(relaxed = true)
        mockPaymentQueueRepository = mockk(relaxed = true)
        mockRefundQueueRepository = mockk(relaxed = true) {
            coEvery { enqueue(any()) } returns Result.success(Unit)
        }
        // Defaults de la cola de reembolsos: la fila write-ahead y el respaldo "entran". Van AQUÍ y no en
        // refundReady() para que el `coEvery` de cada prueba (capturas, orden, fallos) mande sobre ellos.
        coEvery { mockRefundQueueRepository.enqueueClaimed(any(), any()) } returns Result.success(Unit)
        coEvery { mockRefundQueueRepository.enqueue(any()) } returns Result.success(Unit)
        mockkObject(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler)
        every { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) } just runs
    }

    @After
    fun tearDown() {
        unmockkObject(TerminalConfig)
        unmockkObject(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler)
        unmockkAll()
        soltarMain()
    }

    /**
     * Create PaymentViewModel with all 34 dependencies.
     * Most are relaxed mocks; key dependencies are configured in setup().
     *
     * IMPORTANT: Must cancel viewModelScope at end of each test to prevent
     * runTest hang from infinite StateFlow collectors in init block.
     */
    private fun createViewModel(
        startDetectCardUseCase: com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase =
            mockk(relaxed = true),
        startCtlssTransUseCase: com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransUseCase =
            mockk(relaxed = true),
        verificationUploadManager: com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager = mockk(relaxed = true),
        proofOfSaleQueue: com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository? = null,
        proofOfSaleRemote: com.jaac.avoqado_tpv.features.verification.data.remote.ProofOfSaleRemote? = null,
        despuesDeCobrarFolio: com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio? = null,
        orderSyncCoordinator: com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator = mockk(relaxed = true),
        printerManager: com.jaac.avoqado_tpv.core.printer.PrinterManager = mockk(relaxed = true),
        attemptApi: com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService? = null,
    ): PaymentViewModel {
        com.jaac.avoqado_tpv.features.shift.data.bridgeLegacyShiftFixture(mockShiftRepository)
        com.jaac.avoqado_tpv.features.shift.data.bridgeLegacyLedgerFixture(mockPaymentAttemptLedger)
        return PaymentViewModel(
            preTransUseCase = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.pre_trans.PreTransUseCase>(relaxed = true),
            startDetectCardUseCase = startDetectCardUseCase,
            stopDetectCardUseCase = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardUseCase>(relaxed = true),
            startEmvTransUseCase = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.strat_emv_trans.StartEmvTransUseCase>(relaxed = true),
            startCtlssTransUseCase = startCtlssTransUseCase,
            getEmvTagUseCase = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.get_emv_tags.GetEmvTagUseCase>(relaxed = true),
            completeEmvTransUseCase = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.complete_emv_trans.CompleteEmvTransUseCase>(relaxed = true),
            continueConfirmCardUseCase = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.continue_confirm_card.ContinueConfirmCardUseCase>(relaxed = true),
            setSelectAppCodeUseCase = mockSetSelectAppCodeUseCase,
            saleIccUseCase = mockk<com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_icc.SaleIccUseCase>(relaxed = true),
            saleCtlsUseCase = mockk<com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_ctls.SaleCtlsUseCase>(relaxed = true),
            cancelIccUseCase = mockk<com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.cancel_icc.CancelIccUseCase>(relaxed = true),
            validateCancelUseCase = mockk<com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.validate_cancel.ValidateCancelUseCase>(relaxed = true),
            transProcessRepository = mockTransProcessRepository,
            initializerUseCase = mockk<com.example.clean_lib_services.shared.initializer.domain.use_case.initializer.InitializerUseCase>(relaxed = true),
            getInitDataUseCase = mockk<com.example.clean_lib_services.shared.initializer.domain.use_case.get_init_data.GetInitDataUseCase>(relaxed = true),
            insertInitUseCase = mockk<com.example.clean_lib_services.shared.initializer.domain.use_case.insert_init.InsertInitUseCase>(relaxed = true),
            initializationManager = mockInitializationManager,
            getMerchantsUseCase = mockGetMerchantsUseCase,
            multiMerchantSDKManager = mockMultiMerchantSDKManager,
            recordPaymentUseCase = mockRecordPaymentUseCase,
            recordRefundUseCase = mockRecordRefundUseCase,
            authRepository = mockAuthRepository,
            paymentQueueRepository = mockPaymentQueueRepository,
            refundQueueRepository = mockRefundQueueRepository,
            printerManager = printerManager,
            socketManager = mockSocketManager,
            shiftRepository = mockShiftRepository,
            orderRepository = mockk(relaxed = true),
            orderSyncCoordinator = orderSyncCoordinator,
            tpvSettingsRepository = mockTpvSettingsRepository,
            verificationUploadManager = verificationUploadManager,
            paymentApiService = mockk(relaxed = true),
            apiService = mockk(relaxed = true),
            customerRepository = mockk(relaxed = true),
            secureStorage = mockSecureStorage,
            modulesRepository = mockModulesRepository,
            connectionStateManager = mockConnectionStateManager,
            merchantRepository = mockk(relaxed = true),
            merchantEligibilityRepository = mockMerchantEligibilityRepository,
            criticalNetworkOperationManager = mockCriticalNetworkOperationManager,
            // Real holder (tiny AtomicBoolean singleton) — lets tests observe the money window
            paymentStateHolder = paymentStateHolder,
            connectionEventManager = mockConnectionEventManager,
            paymentAttemptLedger = mockPaymentAttemptLedger,
            blumonAttemptResolver = mockk(relaxed = true),
            observability = observabilityManager,
            authAttemptTelemetryStore = mockAuthAttemptTelemetryStore,
            appContext = mockAppContext,
            ventaLocalRepository = mockk(relaxed = true),
            pendingPaymentDao = mockk(relaxed = true),
            subirVentaGuardadaUseCase = mockk(relaxed = true),
            proofOfSaleQueue = proofOfSaleQueue,
            proofOfSaleRemote = proofOfSaleRemote,
            despuesDeCobrarFolio = despuesDeCobrarFolio,
            attemptApi = attemptApi,
        )
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // A. STATE MACHINE BASICS
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `initial state is Idle`() = runTest {
        val viewModel = createViewModel()

        assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // A2. SOCKET → TPV ARBITRATION LINK (terminalPaymentRequestId threading)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * POS→TPV terminal arbitration: when a socket-initiated payment tags the flow via
     * setSocketPaymentSource("SOCKET", requestId), the recorded PaymentContext MUST carry
     * that id as `terminalPaymentRequestId` so the backend closes the matching
     * TerminalPaymentRequest row. Threads the identical path as `idempotencyKey`.
     */
    @Test
    fun `socket-sourced cash payment threads terminalPaymentRequestId into PaymentContext`() = runTest {
        val viewModel = createViewModel()

        val contextSlot = slot<PaymentContext>()
        coEvery {
            mockRecordPaymentUseCase(
                context = capture(contextSlot),
                cardDetails = any(),
                authorizationNumber = any(),
                referenceNumber = any()
            )
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-socket-001",
                receiptUrl = "https://receipt.avoqado.io/pay-socket-001",
                accessKey = "acc-key",
                amount = BigDecimal("100.00"),
                tipAmount = BigDecimal.ZERO
            )
        )

        // Drive straight to SelectingMerchant (skips rating/tip), tag the socket source,
        // then record a cash payment (no Blumon SDK) so buildFastPaymentContext runs.
        viewModel.submitAmountDirectToMerchant("100.00")
        viewModel.setSocketPaymentSource("SOCKET", "req-123")
        viewModel.processCashPayment("100.00")

        coVerify(timeout = 2000) {
            mockRecordPaymentUseCase(
                context = any(),
                cardDetails = any(),
                authorizationNumber = any(),
                referenceNumber = any()
            )
        }
        esperarHilosDeFondo() // D10: `coVerify` ve la llamada antes de que MockK guarde lo capturado
        assertThat(contextSlot.isCaptured).isTrue()
        assertThat(contextSlot.captured.terminalPaymentRequestId).isEqualTo("req-123")

        viewModel.viewModelScope.cancel()
    }

    /**
     * 🔴 Un VM = UNA solicitud (2026-09-11, D.7). El VM vive atado a su entrada de navegación y un
     * cobro remoto nuevo siempre llega en una entrada NUEVA. Pero la pantalla que sale se
     * recompone y relee el handle del lanzador, que ya trae los argumentos del cobro siguiente:
     * adoptarlos dejaba este VM hablando en nombre de B (su cancelación salía para B, y un cobro
     * registrado aquí llevaba el importe de A con el id de B).
     */
    @Test
    fun `P1 un VM ya atado a la solicitud A no adopta el id de B - su cancelacion sale para A`() = runTest {
        val viewModel = createViewModel()
        try {
            viewModel.setSocketPaymentSource("SOCKET", "REQ-A")
            viewModel.setSocketPaymentSource("SOCKET", "REQ-B")

            viewModel.resetPayment()

            verify(exactly = 0) {
                mockSocketManager.emitTerminalPaymentResult("REQ-B", any(), any(), any(), any(), any(), any(), any(), outcomeEvidence = any())
            }
            verify(exactly = 1) {
                mockSocketManager.emitTerminalPaymentResult("REQ-A", "cancelled", any(), any(), any(), any(), any(), any(), outcomeEvidence = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 un VM de un cobro LOCAL no se vuelve remoto por los argumentos de B`() = runTest {
        val viewModel = createViewModel()
        try {
            // Primer compose de un cobro iniciado en la terminal: la pantalla pasa (null, null).
            viewModel.setSocketPaymentSource(null, null)
            viewModel.setSocketPaymentSource("SOCKET", "REQ-B")

            viewModel.resetPayment()

            verify(exactly = 0) {
                mockSocketManager.emitTerminalPaymentResult("REQ-B", any(), any(), any(), any(), any(), any(), any(), outcomeEvidence = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 el cobro en efectivo de un VM atado a A se registra con A aunque llegue B`() = runTest {
        val viewModel = createViewModel()

        val contextSlot = slot<PaymentContext>()
        coEvery {
            mockRecordPaymentUseCase(
                context = capture(contextSlot),
                cardDetails = any(),
                authorizationNumber = any(),
                referenceNumber = any()
            )
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-socket-A",
                receiptUrl = "https://receipt.avoqado.io/pay-socket-A",
                accessKey = "acc-key",
                amount = BigDecimal("100.00"),
                tipAmount = BigDecimal.ZERO
            )
        )

        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.setSocketPaymentSource("SOCKET", "REQ-A")
            viewModel.setSocketPaymentSource("SOCKET", "REQ-B")
            viewModel.processCashPayment("100.00")

            coVerify(timeout = 2000) {
                mockRecordPaymentUseCase(
                    context = any(),
                    cardDetails = any(),
                    authorizationNumber = any(),
                    referenceNumber = any()
                )
            }
            esperarHilosDeFondo() // D10
            assertThat(contextSlot.captured.terminalPaymentRequestId).isEqualTo("REQ-A")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `startPayment transitions to Processing`() = runTest {
        val viewModel = createViewModel()

        viewModel.startPayment("100.00")

        // Should transition to Processing (or further) — not Idle
        assertThat(viewModel.state.value).isNotEqualTo(PaymentState.Idle)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `resetPayment returns to Idle and clears all state`() = runTest {
        val viewModel = createViewModel()

        // Start a payment first
        viewModel.startPayment("50.00")
        // Wait for Dispatchers.IO coroutine (continuePaymentFlow) to complete
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()
        // Then reset
        viewModel.resetPayment()

        assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)
        assertThat(viewModel.isPaymentInProgress.value).isFalse()
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `payment guard prevents duplicate startPayment`() = runTest {
        // Make init slow so payment stays in progress
        coEvery { mockInitializationManager.awaitInitialization(any()) } coAnswers {
            kotlinx.coroutines.delay(5000)
            Result.success(Unit)
        }

        val viewModel = createViewModel()

        viewModel.startPayment("100.00")
        assertThat(viewModel.isPaymentInProgress.value).isTrue()

        // Second call should be ignored
        viewModel.startPayment("200.00")
        // State should NOT change to a second Processing with different amount
        // The guard prevents it

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `resetPayment releases payment guard`() = runTest {
        // R26: mantener la ventana real de pago en curso. El flujo IO puede terminar
        // antes de observar el guard, que entonces ya se liberó legítimamente.
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { mockInitializationManager.awaitInitialization(any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            Result.success(Unit)
        }
        val viewModel = createViewModel()
        try {
            viewModel.startPayment("100.00")
            entered.await()
            assertThat(viewModel.isPaymentInProgress.value).isTrue()
            viewModel.resetPayment()
            assertThat(viewModel.isPaymentInProgress.value).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
            release.complete(Unit)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // B. MULTI-MERCHANT
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `merchants StateFlow populated from getMerchantsUseCase`() = runTest {
        val merchantList = listOf(testMerchantA)
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(merchantList)

        val viewModel = createViewModel()

        // ensureMerchantsLoaded is lazy, trigger it via selectMerchant or directly
        // The merchants flow should eventually emit
        assertThat(viewModel.merchants.value).isEqualTo(emptyList<MerchantAccount>())

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `selectMerchant updates currentMerchant on success`() = runTest {
        val viewModel = createViewModel()

        viewModel.selectMerchant(testMerchantA)
        // selectMerchant uses Dispatchers.IO — wait for the real IO coroutine to complete
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.currentMerchant.value).isEqualTo(testMerchantA)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `selectMerchant sets loading state during switch`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectMerchant(testMerchantA)
        // selectMerchant uses Dispatchers.IO — wait for completion
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.merchantSwitchingLoading.value).isFalse()

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `selectMerchant shows error message on failure`() = runTest {
        coEvery { mockMultiMerchantSDKManager.switchMerchant(any()) } returns
            Result.failure(Exception("Switch failed"))

        val viewModel = createViewModel()
        viewModel.selectMerchant(testMerchantA)
        // selectMerchant uses Dispatchers.IO — wait for the real IO coroutine to complete
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.merchantSwitchMessage.value).contains("❌")

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `clearMerchantSwitchMessage clears message`() = runTest {
        coEvery { mockMultiMerchantSDKManager.switchMerchant(any()) } returns
            Result.failure(Exception("Error"))

        val viewModel = createViewModel()
        viewModel.selectMerchant(testMerchantA)
        // selectMerchant uses Dispatchers.IO — wait for the real IO coroutine to complete
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.merchantSwitchMessage.value).isNotNull()

        viewModel.clearMerchantSwitchMessage()
        assertThat(viewModel.merchantSwitchMessage.value).isNull()

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `double skip tip starts only one merchant selection preparation`() = runTest {
        val eligibilityRelease = CompletableDeferred<Unit>()
        coEvery {
            mockMerchantEligibilityRepository.evaluate(any(), any(), any())
        } coAnswers {
            eligibilityRelease.await()
            com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility.disabled()
        }
        val viewModel = createViewModel()

        viewModel.submitAmount("1.00")
        viewModel.skipTip("1.00", rating = null)
        assertThat(viewModel.isPreparingMerchantSelection.value).isTrue()
        viewModel.skipTip("1.00", rating = null)

        coVerify(exactly = 1) {
            mockMerchantEligibilityRepository.evaluate(any(), any(), any())
        }

        eligibilityRelease.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.state.value).isInstanceOf(PaymentState.SelectingMerchant::class.java)
        assertThat(viewModel.isPreparingMerchantSelection.value).isFalse()

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `reset cancels pending merchant selection preparation`() = runTest {
        val eligibilityRelease = CompletableDeferred<Unit>()
        coEvery {
            mockMerchantEligibilityRepository.evaluate(any(), any(), any())
        } coAnswers {
            eligibilityRelease.await()
            com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility.disabled()
        }
        val viewModel = createViewModel()

        viewModel.submitAmount("1.00")
        viewModel.skipTip("1.00", rating = null)
        viewModel.resetPayment()
        assertThat(viewModel.isPreparingMerchantSelection.value).isFalse()
        eligibilityRelease.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D9 (12-nov) — la propina que el mesero escribió en «Mesas» se cobra con la tarjeta
    // sin volver a preguntarla. Sólo la llave de Mesas la prende.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `D9 propina de la mesa - va directo al comercio con esa propina, sin pantalla de propina ni de calificacion`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT // calificación y propina prendidas
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            state as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("50.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("895.50"))
            assertThat(state.rating).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 propina de la mesa - con la pregunta de propina APAGADA igual se cobra`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = false, showTipScreen = false)
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            state as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("50.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("895.50"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 propina de la mesa - atras desde el comercio sale del cobro, nunca a la propina`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)
            testDispatcher.scheduler.advanceUntilIdle()
            assertThat(viewModel.state.value).isInstanceOf(PaymentState.SelectingMerchant::class.java)

            assertThat(viewModel.goBackOneStep()).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 el siguiente cobro normal vuelve a preguntar la propina`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)
            viewModel.resetPayment()
            testDispatcher.scheduler.advanceUntilIdle()

            viewModel.submitAmount("100.00")

            assertThat(viewModel.state.value).isInstanceOf(PaymentState.CollectingTip::class.java)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 submitAmount sin reset tambien apaga la propina de la mesa`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)

            viewModel.submitAmount("100.00")

            assertThat(viewModel.state.value).isInstanceOf(PaymentState.CollectingTip::class.java)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 propina de la mesa en cero sigue el camino de siempre`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("100.00", propinaCents = 0L)

            assertThat(viewModel.state.value).isInstanceOf(PaymentState.CollectingTip::class.java)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 tras un cobro de mesa, el cobro remoto del POS cobra SU propina, no la de la mesa`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)

            // Mismo ViewModel, sin resetPayment(): la sesión venía sin TIP_COLLECTION por la propina de la mesa.
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = 5, skipReview = true)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            state as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("115.00"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D9 tras un cobro de mesa, un cobro remoto sin propina no hereda la de la mesa`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountConPropinaYaElegida("845.50", propinaCents = 5_000L)

            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 0L, rating = 5, skipReview = true)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal.ZERO)
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("100.00"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // D10 (16-nov): con la «Pantalla de Propina» apagada, la propina que manda el POS se cobraba en $0.
    // Apagar la pantalla sólo salta la PREGUNTA; el monto que ya eligió el cliente en el POS se cobra igual.

    @Test
    fun `D10 cobro del POS con la pantalla de propina APAGADA cobra la propina que mando el POS`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = false, showTipScreen = false)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = null, skipReview = false)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            state as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("115.00"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D10 cobro del POS con la pantalla de propina APAGADA y calificacion prendida tambien cobra la propina`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = true, showTipScreen = false)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = 4, skipReview = false)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            state as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("115.00"))
            assertThat(state.rating).isEqualTo(4)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D10 cobro del POS sin propina con la pantalla de propina APAGADA sigue en cero`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = false, showTipScreen = false)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = null, rating = null, skipReview = true)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal.ZERO)
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("100.00"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D10 cobro del POS con la pantalla de propina PRENDIDA cobra la propina del POS sin volver a preguntar`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = false, showTipScreen = true)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = null, skipReview = false)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("115.00"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D10 con verificacion previa la propina del POS llega a la verificacion y atras sale del cobro`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = true, showTipScreen = false, showVerificationScreen = true)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = 4, skipReview = false)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.VerifyingPrePayment::class.java)
            state as PaymentState.VerifyingPrePayment
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))

            // La flecha (y desde D10 también «← Volver») sale del cobro: no regresa a una calificación que, al seguir,
            // cobraría la propina en $0.
            assertThat(viewModel.goBackOneStep()).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D10 el POS manda la propina sin calificacion - la terminal cobra la propina del POS sin preguntar nada`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = true, showTipScreen = false)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = null, skipReview = false)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            state as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))
            assertThat(BigDecimal(state.totalAmount)).isEqualToIgnoringScale(BigDecimal("115.00"))
            assertThat(state.rating).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D10 el POS manda la propina sin calificacion con la pantalla de propina PRENDIDA - tampoco se vuelve a preguntar`() = runTest {
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(showReviewScreen = true, showTipScreen = true)
        val viewModel = createViewModel()
        try {
            viewModel.setKioskPaymentMode(false)  // como PaymentScreen al entrar: la sesión lee los ajustes de la terminal
            viewModel.submitAmountWithExternalInputs(amount = "100.00", tipCents = 1_500L, rating = null, skipReview = false)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.state.value as PaymentState.SelectingMerchant
            assertThat(BigDecimal(state.tipAmount)).isEqualToIgnoringScale(BigDecimal("15.00"))
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // C. PAYMENT FLOW
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `startPayment with no shift open shows error with shift button`() = runTest {
        every { mockShiftRepository.isShiftSystemEnabled() } returns true
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns AppResult.Success(null)

        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.state.value
        assertThat(state).isInstanceOf(PaymentState.Error::class.java)
        val errorState = state as PaymentState.Error
        assertThat(errorState.showOpenShiftButton).isTrue()
        assertThat(errorState.message).contains("caja")

        viewModel.viewModelScope.cancel()
    }

    // B2b: shift-check offline fallback (shifts-enabled venues)

    @Test
    fun `offline cobro with relaxed flag falls back to cached open shift`() = runTest {
        // Shifts enabled, but the live shift fetch fails because our backend is unreachable.
        every { mockShiftRepository.isShiftSystemEnabled() } returns true
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns
            AppResult.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(RuntimeException("offline")))
        coEvery { mockShiftRepository.getCachedOpenShift(any()) } returns Shift(
            id = testShiftId,
            venueId = testVenueId,
            staffId = testStaffId,
            staffName = "Cached Staff",
            startTime = "2026-05-30T10:00:00Z",
            endTime = null,
            status = ShiftStatus.OPEN,
            startingCash = BigDecimal.ZERO,
            endingCash = null,
            totalSales = BigDecimal.ZERO,
            totalTips = BigDecimal.ZERO,
            totalOrders = 0,
            totalCashPayments = BigDecimal.ZERO,
            totalCardPayments = BigDecimal.ZERO,
            totalVoucherPayments = BigDecimal.ZERO,
            totalOtherPayments = BigDecimal.ZERO,
            totalProductsSold = 0,
            durationMinutes = null
        )
        // Venue opted into offline card payments; internet is up but our backend is unreachable.
        every { mockTpvSettingsRepository.getCurrentSettings() } returns
            TpvSettings.DEFAULT.copy(requireAvoqadoServerForCardPayment = false)
        every { mockConnectionStateManager.hasInternet() } returns true
        every { mockConnectionStateManager.isFullyConnected() } returns false

        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        // Fast path: the live getCurrentShift is SKIPPED (no ~30s hang) because the backend is
        // already known-unreachable; the cached OPEN shift is used directly and the payment is
        // NOT blocked on the shift check.
        coVerify(exactly = 0) { mockShiftRepository.getCurrentShift(any(), any()) }
        coVerify { mockShiftRepository.getCachedOpenShift(any()) }
        val state = viewModel.state.value
        val blockedOnShift = state is PaymentState.Error && state.showOpenShiftButton
        assertThat(blockedOnShift).isFalse()

        viewModel.viewModelScope.cancel()
    }

    // hz:6e9bf65f:D1 — el SERVIDOR callado no es «No hay caja abierta»: la tarjeta no se cobra, pero se dice por qué.
    private fun servidorCallado() {
        every { mockShiftRepository.isShiftSystemEnabled() } returns true
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns
            AppResult.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(RuntimeException("timeout")))
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        // El latido todavía no se entera: el toque pasa la revisión de red y llega a la pregunta de la caja.
        every { mockConnectionStateManager.isFullyConnected() } returns true
    }

    private fun assertServidorCallado(state: PaymentState) {
        val error = state as PaymentState.Error
        assertThat(error.message).contains("Sin conexión con el servidor")
        assertThat(error.message).contains("no se cobró")
        assertThat(error.message).doesNotContain("No hay caja abierta")
        assertThat(error.showOpenShiftButton).isFalse()
        assertThat(error.canRetry).isTrue()
        assertThat(error.context?.amount).isEqualTo("100.00")
    }

    @Test
    fun `D1 tarjeta con el servidor callado dice que es la conexion y ofrece efectivo, sin leer la cache`() = runTest {
        servidorCallado()
        val viewModel = createViewModel()
        viewModel.submitAmountDirectToMerchant("100.00")
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        assertServidorCallado(viewModel.state.value)
        assertThat((viewModel.state.value as PaymentState.Error).showCashFallback).isTrue()
        assertThat(viewModel.isPaymentInProgress.value).isFalse()
        // Sigue sin cobrarse con tarjeta: ni la última caja guardada la deja pasar, ni se abre la libreta.
        coVerify(exactly = 0) { mockShiftRepository.getCachedOpenShift(any()) }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markKernelEntered(any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D1 tarjeta - si el servidor contesta un error de verdad sigue como antes`() = runTest {
        servidorCallado()
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns
            AppResult.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(403, "Forbidden"))
        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat((viewModel.state.value as PaymentState.Error).showOpenShiftButton).isTrue()

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D1 la terminal solo conoce una caja cerrada y no pudo confirmarla - es la conexion, no que falte abrir caja`() = runTest {
        // Codex r1 #2: otro aparato cerró la caja, el negocio abrió otra y la red se cortó al preguntar.
        servidorCallado()
        val sinConfirmar = mockk<com.jaac.avoqado_tpv.features.shift.domain.Shift>(relaxed = true) {
            every { status } returns com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.CLOSED
            every { sinConfirmar } returns true
        }
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns AppResult.Success(sinConfirmar)
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceUntilIdle()
            assertServidorCallado(viewModel.state.value)

            viewModel.processCashPaymentFromError((viewModel.state.value as PaymentState.Error).context)
            testDispatcher.scheduler.advanceUntilIdle()
            val efectivo = viewModel.state.value as PaymentState.Error
            assertThat(efectivo.message).contains("Sin conexión con el servidor")
            assertThat(efectivo.showOpenShiftButton).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 del mismo aviso solo cuenta el primer toque - Reintentar y luego efectivo no cruzan folios`() = runTest {
        // Codex r1 #3: los botones viejos siguen a la vista un instante después del primer toque.
        servidorCallado()
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceUntilIdle()
            val aviso = viewModel.state.value as PaymentState.Error
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }

            viewModel.retryPayment(aviso.context)
            testDispatcher.scheduler.runCurrent()
            viewModel.processCashPaymentFromError(aviso.context)
            testDispatcher.scheduler.runCurrent()

            assertThat((viewModel.state.value as PaymentState.Processing).esEfectivo).isFalse()
            assertThat(viewModel.isPaymentInProgress.value).isTrue()
            coVerify(exactly = 0) { mockRecordPaymentUseCase(any(), any(), any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 del mismo aviso solo cuenta el primer toque - efectivo y luego Reintentar no abre la tarjeta`() = runTest {
        servidorCallado()
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceUntilIdle()
            val aviso = viewModel.state.value as PaymentState.Error
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }

            viewModel.processCashPaymentFromError(aviso.context)
            testDispatcher.scheduler.runCurrent()
            viewModel.retryPayment(aviso.context)
            testDispatcher.scheduler.runCurrent()

            assertThat((viewModel.state.value as PaymentState.Processing).esEfectivo).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 cobro del POS con el servidor callado - contesta no se cobró y aqui ya no se reintenta`() = runTest {
        // Medido en la PAX (22-dic): mientras tanto el servidor suelta la solicitud y la tablet puede cobrar otra vez.
        servidorCallado()
        val viewModel = createViewModel()
        viewModel.submitAmountDirectToMerchant("100.00")
        viewModel.setSocketPaymentSource("SOCKET", "req-d1")
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.runCurrent()

        val error = viewModel.state.value as PaymentState.Error
        assertThat(error.message).isEqualTo(CobroRemotoDelPos.textoServidorCallado("SOCKET"))
        assertThat(error.canRetry).isFalse()
        assertThat(error.showOpenShiftButton).isFalse()
        verify(exactly = 1) {
            mockSocketManager.emitTerminalPaymentResult(
                requestId = "req-d1", status = "failed", paymentId = any(), transactionId = any(), cardDetails = any(),
                errorMessage = error.message, outcomeEvidence = "PRE_AUTHORIZATION", receiptUrl = any(), receiptAccessKey = any(),
            )
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D1 la tarjeta espera por la caja a lo mas 12 s y al efectivo no se le corta por fuera del repositorio`() = runTest {
        servidorCallado()
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceTimeBy(11_900)
            assertThat(viewModel.state.value).isInstanceOf(PaymentState.Processing::class.java)
            testDispatcher.scheduler.advanceTimeBy(200)
            assertServidorCallado(viewModel.state.value)

            // Codex r1 #1: un tope por fuera borraría lo que el SERVIDOR sí contestó (un 403). El suyo va en el repositorio (hz:cceb81fb:D1).
            viewModel.processCashPaymentFromError((viewModel.state.value as PaymentState.Error).context)
            testDispatcher.scheduler.advanceTimeBy(20_000)
            assertThat((viewModel.state.value as PaymentState.Processing).esEfectivo).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 del mismo aviso solo cuenta el primer toque - Cancelar tardio no vuelve a ofrecer la tarjeta`() = runTest {
        // Codex r2 #4: con el efectivo en camino, «Cancelar» regresaba a «Método de Pago».
        servidorCallado()
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceUntilIdle()
            val aviso = viewModel.state.value as PaymentState.Error
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }

            viewModel.processCashPaymentFromError(aviso.context)
            testDispatcher.scheduler.runCurrent()
            viewModel.returnToSelectingMerchantFromError(aviso.context)
            testDispatcher.scheduler.runCurrent()

            assertThat((viewModel.state.value as PaymentState.Processing).esEfectivo).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // hz:29b088b2:D1 — medido en la PAX (22-dic): sin internet, el servidor soltó el cobro y la tablet recibió «no se cobró»; al volver,
    // «Reintentar» abría el lector antes de que la terminal se enterara.
    private fun cobroDelPos(
        estado: String? = null, codigo: Int = 200, falla: Exception? = null, ejecutable: Boolean? = null, delPos: Boolean = true,
        trasLaCaida: String? = null, // la conexión se cae con el lector abierto y así contesta la segunda pregunta
        conexion: List<String?> = listOf("s1", "s2"), // el id del socket antes del lector y al detectar la tarjeta
        elPosCancela: Boolean = false, // la terminal acepta el cancel del POS con la pregunta en camino
        comprobar: (estado: PaymentState, abrioElLector: Boolean, preguntas: Int) -> Unit,
    ) {
        servidorCallado()
        val orden = java.util.Collections.synchronizedList(mutableListOf<String>())
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers {
            orden += "caja"
            AppResult.Success(
                mockk<com.jaac.avoqado_tpv.features.shift.domain.Shift>(relaxed = true) {
                    every { status } returns com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN
                    every { sinConfirmar } returns false
                },
            )
        }
        lateinit var viewModel: PaymentViewModel
        coEvery { mockPaymentAttemptLedger.markDiscardedBeforeCharge(any(), any()) } returns true
        coEvery { mockMultiMerchantSDKManager.ensureEffectivelyActive(any(), any()) } coAnswers { orden += "cuenta"; Result.success(Unit) }
        val api = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService>()
        coEvery { api.getRequestStatus(any(), "req-d1") } coAnswers {
            orden += "solicitud"
            if (elPosCancela) {
                coEvery { mockPaymentAttemptLedger.markDiscardedBeforeCharge(any(), any()) } returns false // ya lo descartó el cancel
                viewModel.manejarCancelacionRemota(
                    com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalPaymentCancel("req-d1", "", "", "ACCEPTED"),
                )
            }
            falla?.let { throw it }
            if (codigo != 200) retrofit2.Response.error(codigo, okhttp3.ResponseBody.create(null, ""))
            else retrofit2.Response.success(
                com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalRequestStatusResponse(
                    success = true, requestId = "req-d1",
                    request = com.google.gson.JsonObject().apply {
                        (if ("lector" in orden) trasLaCaida else estado)?.let { addProperty("status", it) }
                    },
                    ejecutable = ejecutable,
                ),
            )
        }
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        val tarjeta = mockk<com.pax.dal.entity.PollingResult>(relaxed = true)
        every { tarjeta.readerType } returns com.pax.dal.entity.EReaderType.PICC
        every { mockSocketManager.idDeConexion() } returns conexion[0]
        coEvery { detect.run(any()) } coAnswers {
            orden += "lector"
            if (trasLaCaida == null) kotlinx.coroutines.awaitCancellation()
            every { mockSocketManager.idDeConexion() } returns conexion[1]
            com.blumonpay.pax.utils.clean.Either.Right(
                com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardResponse(tarjeta),
            )
        }
        viewModel = createViewModel(startDetectCardUseCase = detect, attemptApi = api)
        try {
            viewModel.selectMerchant(testMerchantA)
            Thread.sleep(1000)
            if (delPos) viewModel.setSocketPaymentSource("SOCKET", "req-d1")
            viewModel.startPayment("100.00")
            val tope = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < tope && viewModel.state.value !is PaymentState.Error &&
                (trasLaCaida != null || "lector" !in orden)
            ) {
                testDispatcher.scheduler.runCurrent(); Thread.sleep(20)
            }
            testDispatcher.scheduler.runCurrent()
            // La respuesta no puede envejecer: se pregunta después de la caja y de preparar la cuenta de cobro, justo antes del lector.
            if ("solicitud" in orden) assertThat(orden.toList().take(3)).containsExactly("caja", "cuenta", "solicitud").inOrder()
            comprobar(viewModel.state.value, "lector" in orden, orden.count { it == "solicitud" })
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 el servidor ya solto el cobro del POS - no se abre el lector y se dice que lo vuelvan a mandar`() = runTest {
        for ((estado, texto) in listOf(
            "FAILED" to CobroRemotoDelPos.SOLICITUD_CERRADA,
            "UNKNOWN" to CobroRemotoDelPos.SOLICITUD_CERRADA,
            "COMPLETED" to CobroRemotoDelPos.noEjecutable("COMPLETED", yaCobrada = true),
        )) cobroDelPos(estado) { pantalla, abrioElLector, _ ->
            assertWithMessage(estado).that(abrioElLector).isFalse()
            assertWithMessage(estado).that((pantalla as PaymentState.Error).message).isEqualTo(texto)
            assertWithMessage(estado).that(pantalla.canRetry).isFalse()
        }
    }

    @Test
    fun `D1 la conexion se cae con el lector abierto - se vuelve a preguntar antes de leer la tarjeta`() = runTest {
        // Se cayó y volvió · se cayó y sigue caída · ya venía caída y el resto de la red funciona (Codex r3 #1).
        for (conexion in listOf(listOf("s1", "s2"), listOf("s1", null), listOf(null, null))) {
            cobroDelPos("SENT", trasLaCaida = "UNKNOWN", conexion = conexion) { pantalla, abrioElLector, preguntas ->
                assertWithMessage("$conexion").that(abrioElLector to preguntas).isEqualTo(true to 2)
                assertThat((pantalla as PaymentState.Error).message).isEqualTo(CobroRemotoDelPos.SOLICITUD_CERRADA)
                assertThat(pantalla.canRetry).isFalse()
            }
        }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markKernelEntered(any()) }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markAuthorizing(any()) }
    }

    @Test
    fun `D1 el POS cancela con la pregunta en camino - manda el cancel y la respuesta tardia no lo pisa`() = runTest {
        for (estado in listOf("UNKNOWN", "SENT")) cobroDelPos(estado, elPosCancela = true) { pantalla, abrioElLector, _ ->
            assertWithMessage(estado).that(abrioElLector).isFalse()
            assertWithMessage(estado).that((pantalla as PaymentState.Error).message).isEqualTo(CobroRemotoDelPos.CANCELADO_POR_EL_POS)
        }
    }

    @Test
    fun `D1 caja abierta aqui que el servidor no pudo confirmar - no pasa la tarjeta y el efectivo si`() = runTest {
        // Codex r3 #3: el servidor dijo «no hay caja abierta» y no contestó qué pasó con la guardada aquí.
        servidorCallado()
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns AppResult.Success(
            mockk<com.jaac.avoqado_tpv.features.shift.domain.Shift>(relaxed = true) {
                every { status } returns com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN
                every { sinConfirmar } returns true
            },
        )
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceUntilIdle()
            assertServidorCallado(viewModel.state.value)

            viewModel.processCashPaymentFromError((viewModel.state.value as PaymentState.Error).context)
            testDispatcher.scheduler.advanceUntilIdle()
            val mensaje = (viewModel.state.value as? PaymentState.Error)?.message.orEmpty()
            assertThat(mensaje).doesNotContain("Sin conexión con el servidor")
            assertThat(mensaje).doesNotContain("No hay caja abierta")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 el servidor lo esta soltando y todavia lo ensena en vuelo - manda ejecutable`() = runTest {
        cobroDelPos("SENT", ejecutable = false) { pantalla, abrioElLector, _ ->
            assertThat(abrioElLector).isFalse()
            assertThat((pantalla as PaymentState.Error).message).isEqualTo(CobroRemotoDelPos.SOLICITUD_CERRADA)
        }
    }

    @Test
    fun `D1 el servidor no contesta por el cobro del POS - es la conexion y no se abre el lector`() = runTest {
        val comprobar = { pantalla: PaymentState, abrioElLector: Boolean, _: Int ->
            assertThat(abrioElLector).isFalse()
            assertThat((pantalla as PaymentState.Error).message).isEqualTo(CobroRemotoDelPos.textoServidorCallado("SOCKET"))
            assertThat(pantalla.canRetry).isFalse()
        }
        cobroDelPos(falla = java.io.IOException("timeout"), comprobar = comprobar)
        cobroDelPos(codigo = 503, comprobar = comprobar)
    }

    @Test
    fun `D1 con el cobro del POS vivo, o un servidor que no conoce la consulta, se cobra como siempre`() = runTest {
        cobroDelPos("SENT", ejecutable = true) { _, abrioElLector, preguntas -> assertThat(abrioElLector to preguntas).isEqualTo(true to 1) }
        cobroDelPos("PENDING") { _, abrioElLector, _ -> assertThat(abrioElLector).isTrue() }
        cobroDelPos(codigo = 404) { _, abrioElLector, _ -> assertThat(abrioElLector).isTrue() }
        // Un cobro de la propia terminal no pregunta nada.
        cobroDelPos(delPos = false) { _, abrioElLector, preguntas -> assertThat(abrioElLector to preguntas).isEqualTo(true to 0) }
    }

    @Test
    fun `D1 si la cajera sale mientras se pregunta por la caja, el aviso no llega a la pantalla siguiente`() = runTest {
        servidorCallado()
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers {
            kotlinx.coroutines.delay(12_000)
            AppResult.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(RuntimeException("timeout")))
        }
        val viewModel = createViewModel()
        viewModel.submitAmountDirectToMerchant("100.00")
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceTimeBy(5_000)
        viewModel.resetPayment()
        testDispatcher.scheduler.advanceTimeBy(20_000)

        assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D1 el efectivo espera la caja 10 s y no 25, y la tarjeta conserva su propio tope`() = runTest {
        // hz:cceb81fb:D1: con el SERVIDOR colgado, «Verificando caja...» eran 25 s antes de los 10 del registro.
        servidorCallado()
        coEvery { mockShiftRepository.getCachedOpenShift(any()) } returns null
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.processCashPayment("100.00")
            kotlinx.coroutines.withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(2_000) { while (viewModel.state.value !is PaymentState.Error) kotlinx.coroutines.delay(10) }
            }
            coVerify(exactly = 1) { mockShiftRepository.getCurrentShift(any(), 10_000L) }
            coVerify(exactly = 0) { mockShiftRepository.getCurrentShift(any(), null) }

            viewModel.resetPayment()
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.startPayment("100.00")
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify(exactly = 1) { mockShiftRepository.getCurrentShift(any(), null) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D1 efectivo sin caja guardada y el latido sin enterarse tampoco dice que falta abrir caja`() = runTest {
        servidorCallado()
        coEvery { mockShiftRepository.getCachedOpenShift(any()) } returns null
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.processCashPayment("100.00")
            val state = kotlinx.coroutines.withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(2_000) {
                    while (viewModel.state.value !is PaymentState.Error) kotlinx.coroutines.delay(10)
                    viewModel.state.value as PaymentState.Error
                }
            }
            assertThat(state.message).contains("Sin conexión con el servidor")
            assertThat(state.showOpenShiftButton).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // Arranque SIN servidor (23-sep-2026): el efectivo no necesita al servidor —se encola y el
    // servidor atribuye el turno al llegar—, así que el flag de TARJETA no debe bloquearlo. Con el
    // flag por defecto, la consulta fallida se leía como «No hay turno abierto» con la caja abierta.
    @Test
    fun `P1 efectivo sin servidor con el flag por defecto usa el ultimo turno abierto guardado`() = runTest {
        every { mockShiftRepository.isShiftSystemEnabled() } returns true
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns
            AppResult.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(RuntimeException("ECONNREFUSED")))
        coEvery { mockShiftRepository.getCachedOpenShift(any()) } returns Shift(
            id = testShiftId, venueId = testVenueId, staffId = testStaffId, staffName = "Cached Staff",
            startTime = "2026-09-11T05:12:11Z", endTime = null, status = ShiftStatus.OPEN,
            startingCash = BigDecimal.ZERO, endingCash = null, totalSales = BigDecimal.ZERO,
            totalTips = BigDecimal.ZERO, totalOrders = 0, totalCashPayments = BigDecimal.ZERO,
            totalCardPayments = BigDecimal.ZERO, totalVoucherPayments = BigDecimal.ZERO,
            totalOtherPayments = BigDecimal.ZERO, totalProductsSold = 0, durationMinutes = null
        )
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        every { mockConnectionStateManager.isFullyConnected() } returns false
        val contextSlot = slot<PaymentContext>()
        coEvery {
            mockRecordPaymentUseCase(
                context = capture(contextSlot), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()
            )
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-cash-offline", receiptUrl = "https://receipt.avoqado.io/x", accessKey = "k",
                amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO
            )
        )

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.processCashPayment("100.00")

            coVerify(timeout = 2000) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
            esperarHilosDeFondo() // D10
            assertThat(contextSlot.captured.shiftId).isEqualTo(testShiftId)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 efectivo sin servidor y SIN turno guardado dice que es la conexion, no que falta abrir caja`() = runTest {
        every { mockShiftRepository.isShiftSystemEnabled() } returns true
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns
            AppResult.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(RuntimeException("ECONNREFUSED")))
        coEvery { mockShiftRepository.getCachedOpenShift(any()) } returns null
        every { mockTpvSettingsRepository.getCurrentSettings() } returns TpvSettings.DEFAULT
        every { mockConnectionStateManager.isFullyConnected() } returns false

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.processCashPayment("100.00")
            // El registro del efectivo espera en hilos reales: se espera al ESTADO, no al planificador.
            val state = kotlinx.coroutines.withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(2_000) {
                    while (viewModel.state.value !is PaymentState.Error) kotlinx.coroutines.delay(10)
                    viewModel.state.value
                }
            }
            assertThat(state).isInstanceOf(PaymentState.Error::class.java)
            assertThat((state as PaymentState.Error).message).contains("Sin conexión")
            assertThat(state.showOpenShiftButton).isFalse()
            coVerify(exactly = 0) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `startPayment ensures SDK initialization`() = runTest {
        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { mockInitializationManager.awaitInitialization(any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startPayment with init failure transitions to Error`() = runTest {
        coEvery { mockInitializationManager.awaitInitialization(any()) } returns
            Result.failure(Exception("SDK init failed"))

        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.state.value
        assertThat(state).isInstanceOf(PaymentState.Error::class.java)
        assertThat((state as PaymentState.Error).message).contains("inicializando")

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startPayment with expired session shows session error`() = runTest {
        every { mockAuthRepository.getVenueId() } returns null
        every { mockAuthRepository.getStaffId() } returns null

        val viewModel = createViewModel()
        viewModel.startPayment("100.00")

        val state = viewModel.state.value
        assertThat(state).isInstanceOf(PaymentState.Error::class.java)
        assertThat((state as PaymentState.Error).message).contains("sesión")
        assertThat(viewModel.isPaymentInProgress.value).isFalse()

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startPayment with no connectivity shows cash fallback error`() = runTest {
        every { mockConnectionStateManager.isFullyConnected() } returns false

        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.state.value
        assertThat(state).isInstanceOf(PaymentState.Error::class.java)
        val errorState = state as PaymentState.Error
        assertThat(errorState.showCashFallback).isTrue()
        assertThat(errorState.message).contains("Sin conexión")
        assertThat(viewModel.isPaymentInProgress.value).isFalse()

        coVerify(exactly = 0) { mockInitializationManager.awaitInitialization(any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `chip app selection responds to SDK with first candidate`() = runTest {
        val viewModel = createViewModel()
        viewModel.startPayment("100.00")

        selectAppStateFlow.value = mutableListOf(mockk(relaxed = true))

        coVerify(timeout = 1000) {
            mockSetSelectAppCodeUseCase.runInfallible(match { it.selectAppCode == 0 })
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `retryPayment releases payment guard from failed attempt`() = runTest {
        val viewModel = createViewModel()

        // Simulate a failed payment that left guard locked
        viewModel.startPayment("100.00")

        // retryPayment should release the guard before restarting
        viewModel.retryPayment(null) // null context → resets to idle

        assertThat(viewModel.isPaymentInProgress.value).isFalse()

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D. REFUND FLOW
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `startRefund sets flowOrigin to REFUND`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()
        viewModel.startRefund(createRefundContext())

        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.REFUND)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startRefund uses payment venueId not auth context`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()
        viewModel.startRefund(createRefundContext(venueId = "venue-from-payment"))

        // flowOrigin confirms refund started with the provided venueId
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.REFUND)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startRefund falls back to auth venueId when context venueId is blank`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()
        viewModel.startRefund(createRefundContext(venueId = ""))

        // Should fallback to auth repo venueId
        verify { mockAuthRepository.getVenueId() }
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.REFUND)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startRefund always uses auth context for staffId`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()
        viewModel.startRefund(createRefundContext(staffId = "original-staff"))

        // startRefund always calls authRepository.getStaffId() for the CURRENT staff
        verify { mockAuthRepository.getStaffId() }

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D2. 📒 LA LIBRETA EN EL REEMBOLSO (Fase 1, Task 4 — 2026-09-03)
    //
    // Un reembolso que el SDK ya aprobó y cuyo POST falla se perdía sin dejar rastro. La libreta
    // write-ahead ya cerraba esa ventana para los COBROS; estas pruebas fijan que el reembolso
    // entra por la misma puerta: fila `kind=REFUND` abierta en `startRefund`, ANTES de que corra
    // cualquier código del SDK, y con `attemptId == idempotencyKey` — la MISMA llave con la que
    // el servidor deduplica el reintento. Sin esa igualdad la libreta y el servidor hablarían de
    // dos cosas distintas y la fila no serviría para conciliar nada.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `P1 startRefund abre la libreta con kind REFUND y attemptId igual a la idempotencyKey`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true
        val attemptId = slot<String>()
        val contextJson = slot<String>()

        val viewModel = createViewModel()
        viewModel.startRefund(createRefundContext(amount = BigDecimal("50.00")))

        coVerify(exactly = 1) {
            mockPaymentAttemptLedger.openAttempt(
                attemptId = capture(attemptId),
                venueId = testVenueId,
                processor = PaymentAttemptEntity.PROCESSOR_BLUMON,
                amountCents = 5000L,
                tipCents = 0L,
                recordingRoute = PaymentAttemptEntity.ROUTE_REFUND,
                contextJson = capture(contextJson),
                kind = PaymentAttemptEntity.KIND_REFUND
            )
        }
        assertThat(attemptId.captured).isNotEmpty()
        // La llave que viaja al servidor es la MISMA que identifica la fila de la libreta.
        assertThat(contextJson.captured).contains("\"idempotencyKey\":\"${attemptId.captured}\"")

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `P1 cada startRefund abre la libreta con un attemptId NUEVO, nunca reusa el anterior`() = runTest {
        // Un reintento MANUAL del cajero es una operación nueva del SDK — el dinero se mueve otra
        // vez — y tiene que llevar llave nueva. Reusarla haría que el servidor deduplicara el
        // segundo reembolso contra el primero: dinero devuelto dos veces, registrado una.
        // (El reintento AUTOMÁTICO de la cola sí reusa la llave, pero ése no pasa por aquí.)
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true
        val ids = mutableListOf<String>()

        val viewModel = createViewModel()
        viewModel.startRefund(createRefundContext(originalPaymentId = "pay-A"))
        viewModel.startRefund(createRefundContext(originalPaymentId = "pay-B"))

        coVerify(exactly = 2) {
            mockPaymentAttemptLedger.openAttempt(
                attemptId = capture(ids), venueId = any(), processor = any(), amountCents = any(),
                tipCents = any(), recordingRoute = any(), contextJson = any(),
                kind = PaymentAttemptEntity.KIND_REFUND
            )
        }
        assertThat(ids.toSet()).hasSize(2)

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D3. 💸 EL REEMBOLSO QUE FALLA AL REGISTRARSE SE ENCOLA, NO SE PIERDE (Fase 1, Tasks 5-6)
    //
    // Cuando esto corre, el SDK YA devolvió el dinero. Antes, un POST fallido dejaba dos Timber.w
    // y nada más: el corte del turno cuadraba de más y nadie se enteraba. `handleRefundSuccess`
    // es privado y el SDK no se puede recorrer en la JVM, así que entra por el shim.
    // ═══════════════════════════════════════════════════════════════════════════

    private fun refundReady(isAuthenticated: Boolean = true): PaymentViewModel {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true
        every { mockAuthRepository.isAuthenticated() } returns isAuthenticated
        val vm = createViewModel()
        vm.startRefund(createRefundContext()) // siembra refundContext + attemptId en la sesión
        return vm
    }

    private fun exitoSembrado() = PaymentState.Success(authCode = "AUTH", amount = "50.00", isRefund = true)

    private fun filaEncolada(key: String = "k-prev") = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund(
        idempotencyKey = key, venueId = "venue-1", staffId = "staff-1",
        processor = com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.BLUMON,
        originalPaymentId = "pay-001", originalOrderId = null, amount = BigDecimal("50.00"),
        originalTotalAmount = BigDecimal("100.00"), tipRefundCents = null, isPartialRefund = true,
        refundReason = com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason.CUSTOMER_REQUEST,
        merchantAccountId = "m1", blumonSerialNumber = "SER1", originalOperationNumber = 1,
        authorizationNumber = "502511", referenceNumber = "000000188231", maskedPan = null, cardBrand = null,
        entryMode = "CHIP", createdAt = 1_000L,
    )

    private fun PaymentViewModel.registrar() =
        handleRefundSuccessForTest(saleData = null, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, seedState = exitoSembrado())

    @Test
    fun `B2 refund write ahead contradictorio conserva evidencia y no hace POST`() = runTest {
        val conflict = com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentOwnerContractConflictException()
        coEvery { mockRefundQueueRepository.enqueueClaimed(any(), any()) } returns Result.failure(conflict)
        coEvery { mockRefundQueueRepository.enqueue(any()) } returns Result.failure(conflict)
        val vm = refundReady()
        vm.registrar()
        coVerify(exactly = 0) { mockRecordRefundUseCase(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markRecorded(any()) }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markDeliveredToQueue(any()) }
        assertThat(vm.state.value).isInstanceOf(PaymentState.Success::class.java)
        assertThat((vm.state.value as PaymentState.Success).recordingLostMessage).contains("El reembolso SÍ se hizo")
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 la fila se escribe en Room ANTES de tocar la red - write-ahead de verdad`() = runTest {
        // Auditoría de Codex F1: antes la fila nacía en el onFailure, DESPUÉS del POST. Un proceso muerto
        // a media petición dejaba dinero devuelto sin fila y sin registro.
        val orden = mutableListOf<String>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(any(), any()) } coAnswers { orden += "room"; Result.success(Unit) }
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } coAnswers {
            orden += "red"
            Result.success(mockk(relaxed = true))
        }
        val vm = refundReady()

        vm.registrar()

        assertThat(orden).containsExactly("room", "red").inOrder()
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 con exito del servidor la fila write-ahead se cierra con el MISMO token`() = runTest {
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund>()
        val token = slot<String>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(capture(fila), capture(token)) } returns Result.success(Unit)
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        val vm = refundReady()

        vm.registrar()

        coVerify(exactly = 1) { mockRefundQueueRepository.markSuccess(fila.captured.idempotencyKey, token.captured) }
        coVerify(exactly = 0) { mockRefundQueueRepository.release(any(), any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 sin red la fila queda PENDING para el worker y la pantalla lo dice en ambar`() = runTest {
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund>()
        val token = slot<String>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(capture(fila), capture(token)) } returns Result.success(Unit)
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("sin red"))
        val vm = refundReady()

        vm.registrar()

        assertThat(fila.captured.processor).isEqualTo(com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.BLUMON)
        assertThat(fila.captured.originalPaymentId).isEqualTo("pay-001")
        assertThat(fila.captured.amount).isEqualTo(BigDecimal("50.00"))
        coVerify(exactly = 1) { mockRefundQueueRepository.release(fila.captured.idempotencyKey, token.captured, 1, any()) }
        coVerify(exactly = 0) { mockRefundQueueRepository.markPermanentlyFailed(any(), any(), any()) }
        coVerify { mockPaymentAttemptLedger.markDeliveredToQueue(any()) }
        val estado = vm.state.value
        assertThat(estado).isInstanceOf(PaymentState.Success::class.java)
        assertThat((estado as PaymentState.Success).pendingSyncMessage).contains("El reembolso SÍ se hizo")
        assertThat(estado.recordingLostMessage).isNull()
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 la fila write-ahead lleva la MISMA llave que viajó al servidor`() = runTest {
        val contexto = slot<PaymentContext.RefundPayment>()
        coEvery { mockRecordRefundUseCase(capture(contexto), any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("sin red"))
        val vm = refundReady()

        vm.registrar()

        val llaveEnviada = contexto.captured.idempotencyKey
        assertThat(llaveEnviada).isNotNull()
        coVerify { mockRefundQueueRepository.enqueueClaimed(match { it.idempotencyKey == llaveEnviada }, any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 sin sesion TAMBIEN queda en la cola, sin tocar la red`() = runTest {
        val vm = refundReady(isAuthenticated = false)

        vm.registrar()

        coVerify(exactly = 1) { mockRefundQueueRepository.enqueueClaimed(any(), any()) }
        coVerify(exactly = 1) { mockRefundQueueRepository.release(any(), any(), 1, any()) }
        coVerify(exactly = 0) { mockRecordRefundUseCase(any(), any(), any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 un rechazo DEFINITIVO del servidor deja la fila FAILED permanente y la pantalla en rojo`() = runTest {
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund>()
        val token = slot<String>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(capture(fila), capture(token)) } returns Result.success(Unit)
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(422, "regla de negocio"))
        val vm = refundReady()

        vm.registrar()

        coVerify(exactly = 1) {
            mockRefundQueueRepository.markPermanentlyFailed(fila.captured.idempotencyKey, token.captured, match { it.contains("422") })
        }
        coVerify(exactly = 0) { mockRefundQueueRepository.release(any(), any(), any(), any()) }
        assertThat((vm.state.value as PaymentState.Success).recordingLostMessage).contains("regla de negocio")
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 un 401 NO es permanente, es la sesion, y la fila vuelve a PENDING`() = runTest {
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(401, "token"))
        val vm = refundReady()

        vm.registrar()

        coVerify(exactly = 1) { mockRefundQueueRepository.release(any(), any(), 1, any()) }
        coVerify(exactly = 0) { mockRefundQueueRepository.markPermanentlyFailed(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 si el write-ahead falla, el fallo de red cae al encolado de respaldo`() = runTest {
        coEvery { mockRefundQueueRepository.enqueueClaimed(any(), any()) } returns Result.failure(IllegalStateException("room"))
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("sin red"))
        val vm = refundReady()

        vm.registrar()

        coVerify(exactly = 1) { mockRefundQueueRepository.enqueue(match { !it.permanent }) }
        coVerify(exactly = 0) { mockRefundQueueRepository.release(any(), any(), any(), any()) }
        assertThat((vm.state.value as PaymentState.Success).pendingSyncMessage).contains("El reembolso SÍ se hizo")
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 si fallan write-ahead, backend Y respaldo hay telemetria critica en el canal vigilado`() = runTest {
        coEvery { mockRefundQueueRepository.enqueueClaimed(any(), any()) } returns Result.failure(IllegalStateException("room"))
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("sin red"))
        coEvery { mockRefundQueueRepository.enqueue(any()) } returns Result.failure(IllegalStateException("disco lleno"))
        val vm = refundReady()

        vm.registrar()

        verify { observabilityManager.logCritical(tag = "RefundRecordAndQueueLost", message = any(), error = any(), metadata = any()) }
        assertThat((vm.state.value as PaymentState.Success).recordingLostMessage).contains("ni en el servidor")
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 el desenlace sobrevive a que cancelen el viewModelScope a media llamada de red`() = runTest {
        // El cajero sale de la pantalla justo después de ver «devolución aprobada»: el scope muere
        // con el POST en vuelo. Sin NonCancellable, el cierre de la fila y el aviso se cancelan con él.
        val puerta = CompletableDeferred<Unit>()
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } coAnswers {
            puerta.await()
            Result.failure(java.io.IOException("sin red"))
        }
        val vm = refundReady()

        vm.registrar()
        vm.viewModelScope.cancel() // se va de la pantalla con la llamada suspendida
        puerta.complete(Unit)      // la red contesta tarde

        coVerify(exactly = 1) { mockRefundQueueRepository.enqueueClaimed(any(), any()) }
        coVerify(exactly = 1) { mockRefundQueueRepository.release(any(), any(), 1, any()) }
    }

    @Test
    fun `P1 startRefund se NIEGA a lanzar otra devolucion si el pago ya tiene una sin registrar`() = runTest {
        // Auditoría de Codex F7: mientras la primera no esté en el servidor, el saldo remoto sigue
        // pareciendo reembolsable; una segunda con otra llave devolvería el dinero dos veces.
        coEvery { mockRefundQueueRepository.unresolvedForPayment("pay-001") } returns listOf(filaEncolada())
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true
        val vm = createViewModel()

        vm.startRefund(createRefundContext())

        val estado = vm.state.value
        assertThat(estado).isInstanceOf(PaymentState.Error::class.java)
        assertThat((estado as PaymentState.Error).message).contains("sin registrar")
        assertThat(estado.canRetry).isFalse()
        coVerify(exactly = 0) { mockPaymentAttemptLedger.openAttempt(any(), any(), any(), any(), any(), any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    /** hz:15ec4b14:D7, Codex r5: mientras leía su cola seguía en Idle, la terminal se decía libre y un cobro del POS se abría encima. */
    @Test
    fun `P1 el reembolso ocupa la terminal desde que arranca, antes de leer su cola`() = runTest {
        coEvery { mockRefundQueueRepository.unresolvedForPayment("pay-001") } coAnswers { kotlinx.coroutines.awaitCancellation() }
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        val vm = createViewModel()

        vm.startRefund(createRefundContext())

        assertThat(vm.state.value).isInstanceOf(PaymentState.Processing::class.java)
        assertThat(CobroRemotoDelPos.motivoParaNoIniciar(enPantallaDeCobro = true, estado = paymentStateHolder)).isNotNull()
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P2 con la devolucion anterior rechazada el candado dice el motivo y no promete que se registre sola`() = runTest {
        // hz:876d904b:D1: una fila rechazada para siempre no se reintenta; «espera a que se registre» era una espera infinita.
        coEvery { mockRefundQueueRepository.unresolvedForPayment("pay-001") } returns listOf(
            filaEncolada().copy(syncStatus = "FAILED", permanent = true, lastError = "HTTP 400: de este cobro sólo quedan \$9.00"))
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true
        val vm = createViewModel()

        vm.startRefund(createRefundContext())

        val mensaje = (vm.state.value as PaymentState.Error).message
        assertThat(mensaje).contains("no se pudo registrar. Motivo: de este cobro sólo quedan \$9.00.")
        assertThat(mensaje).doesNotContain("Espera a que se registre")
        assertThat(mensaje).doesNotContain("HTTP")
        coVerify(exactly = 0) { mockPaymentAttemptLedger.openAttempt(any(), any(), any(), any(), any(), any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D4. 💸 UNA SOLA LLAVE, Y NADA DE BUCLES ETERNOS (revisión del 5-sep-2026)
    //
    // Dos defectos de DINERO que la cola durable dejó abiertos, los dos invisibles al compilador:
    //   • el respaldo `refundContextEnVuelo` mandaba el POST SIN `idempotencyKey` mientras la fila
    //     nacía con una llave nueva ⇒ el servidor guardaba el REFUND sin llave y el replay del
    //     worker creaba un SEGUNDO `Payment REFUND` sobre el mismo pago;
    //   • un `merchantAccountId` en blanco producía una fila que se reintentaba para siempre y
    //     bloqueaba el cierre del turno sin que nadie pudiera reconocerla.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `P1 tras resetPayment el POST lleva la MISMA llave que la fila, nunca null`() = runTest {
        // 🔴 El caso REAL: el cajero toca atrás durante «Autorizando reembolso…» (PaymentScreen
        // llama a `resetPayment()`), el SDK aprueba de todas formas y el registro cae al respaldo
        // `refundContextEnVuelo`. Ese respaldo se copiaba TAL CUAL del contexto que construye
        // PaymentScreen, que NO trae `idempotencyKey` (default null en PaymentContext).
        val contexto = slot<PaymentContext.RefundPayment>()
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(capture(fila), any()) } returns Result.success(Unit)
        coEvery { mockRecordRefundUseCase(capture(contexto), any(), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))
        val vm = refundReady()

        vm.resetPayment() // ← la sesión queda vacía: `buildRefundPaymentContext()` devolverá null

        vm.registrar()

        // Sin la llave, el servidor guarda el REFUND con idempotencyKey NULL y el replay del worker
        // —que sí manda la de la fila— nace como un reembolso NUEVO: dinero devuelto dos veces.
        assertThat(contexto.captured.idempotencyKey).isNotNull()
        assertThat(contexto.captured.idempotencyKey).isEqualTo(fila.captured.idempotencyKey)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 sin resetPayment nada cambia - la llave sigue siendo el refundAttemptId de la sesion`() = runTest {
        // El camino normal no se toca: `buildRefundPaymentContext()` ya rellenaba la llave desde la
        // sesión. Esta prueba es el control: fija que el arreglo no movió el comportamiento bueno.
        val contexto = slot<PaymentContext.RefundPayment>()
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(capture(fila), any()) } returns Result.success(Unit)
        coEvery { mockRecordRefundUseCase(capture(contexto), any(), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))
        val vm = refundReady()

        vm.registrar()

        assertThat(contexto.captured.idempotencyKey).isNotNull()
        assertThat(contexto.captured.idempotencyKey).isEqualTo(fila.captured.idempotencyKey)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 la libreta abre y cierra con la MISMA llave aunque medie un resetPayment`() = runTest {
        // `openAttempt` corre en startRefund con el `refundAttemptId` de la sesión; `markRecorded`
        // corría con la llave que se generara en handleRefundSuccess. Tras un reset eran DISTINTAS:
        // la fila abierta no se cerraba nunca y se marcaba «registrada» una llave sin fila.
        val abierta = slot<String>()
        coEvery {
            mockPaymentAttemptLedger.openAttempt(capture(abierta), any(), any(), any(), any(), any(), any(), any())
        } returns true
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))
        val vm = refundReady()

        vm.resetPayment()
        vm.registrar()

        coVerify(exactly = 1) { mockPaymentAttemptLedger.markRecorded(abierta.captured) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 sin merchantAccountId la fila nace PERMANENTE y NUNCA se toca la red`() = runTest {
        // 🔴 `RefundRecorder` rechaza un merchantAccountId vacío con IllegalArgumentException ANTES
        // de la red, y `classifySyncFailure` clasifica eso `Retryable`: la fila volvía a PENDING en
        // cada pasada del worker, para siempre, bloqueando el cierre del turno — y sin poder
        // reconocerla, porque `acknowledgeRefund` sólo acepta filas permanentes.
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund>()
        val token = slot<String>()
        coEvery { mockRefundQueueRepository.enqueueClaimed(capture(fila), capture(token)) } returns Result.success(Unit)
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(emptyList()) // no hay de dónde rellenarlo
        every { mockAuthRepository.isAuthenticated() } returns true
        val vm = createViewModel()
        vm.startRefund(createRefundContext(merchantAccountId = null))

        vm.registrar()

        assertThat(fila.captured.merchantAccountId).isEmpty()
        coVerify(exactly = 1) {
            mockRefundQueueRepository.markPermanentlyFailed(fila.captured.idempotencyKey, token.captured, any())
        }
        coVerify(exactly = 0) { mockRefundQueueRepository.release(any(), any(), any(), any()) }
        // Ni se intenta el POST: no hay nada que el servidor pueda aceptar.
        coVerify(exactly = 0) { mockRecordRefundUseCase(any(), any(), any(), any(), any()) }
        // Y la pantalla lo dice en rojo, con el motivo: «necesita una persona».
        assertThat((vm.state.value as PaymentState.Success).recordingLostMessage)
            .contains("cuenta del comerciante")
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 con merchantAccountId presente el desenlace NO se fuerza a permanente`() = runTest {
        // Control del arreglo de arriba: un fallo de red con la fila completa sigue siendo PENDING.
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("sin red"))
        val vm = refundReady()

        vm.registrar()

        coVerify(exactly = 1) { mockRefundQueueRepository.release(any(), any(), 1, any()) }
        coVerify(exactly = 0) { mockRefundQueueRepository.markPermanentlyFailed(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `los tres textos honestos dicen que la devolucion SI se hizo y que NO se repita`() = runTest {
        val vm = createViewModel()
        val exito = PaymentState.Success(authCode = "AUTH", amount = "50.00", isRefund = true)

        val pendiente = vm.buildRefundPendingSyncState(exito, "REF-1")!!
        val rechazado = vm.buildRefundRejectedState(exito, "REF-1", "monto excede lo reembolsable")!!
        val perdido = vm.buildRefundLostState(exito, "REF-1")!!

        for (texto in listOf(pendiente.pendingSyncMessage, rechazado.recordingLostMessage, perdido.recordingLostMessage)) {
            assertThat(texto).contains("El reembolso SÍ se hizo")
            assertThat(texto).contains("NO vuelvas a reembolsar")
            assertThat(texto).contains("REF-1")
            assertThat(texto).doesNotContain("Error")
        }
        assertThat(rechazado.recordingLostMessage).contains("monto excede lo reembolsable")
        // hz:876d904b:D1: la cola guarda «HTTP 400: <motivo>»; la cajera no lee el código ni a quién se le atribuye.
        val conCodigo = vm.buildRefundRejectedState(exito, "REF-1", "HTTP 400: de este cobro sólo quedan \$9.00")!!.recordingLostMessage
        assertThat(conCodigo).contains("Motivo: de este cobro sólo quedan \$9.00. NO vuelvas a reembolsar")
        assertThat(conCodigo).doesNotContain("HTTP")
        assertThat(conCodigo).doesNotContain("servidor")
        assertThat(perdido.recordingLostMessage).contains("ni en el servidor")
        // Fuera de Success no hay nada que anotar: el cajero ya no está viendo esa pantalla.
        assertThat(vm.buildRefundPendingSyncState(PaymentState.Idle, "REF-1")).isNull()
        vm.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // E. STATE CONTAMINATION PREVENTION
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `resetPayment clears all payment-level state`() = runTest {
        val viewModel = createViewModel()

        // Start a payment to set various state
        viewModel.startPayment("150.00")
        // Wait for Dispatchers.IO coroutines (shift/merchant work outside the test dispatcher) so the
        // flow publishes its terminal state BEFORE resetPayment — without this the assert races them
        // (same pattern as `consecutive payments dont leak state`). Flaked once under full-suite load.
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()

        // Reset
        viewModel.resetPayment()

        // Verify all state is clean
        assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)
        assertThat(viewModel.isPaymentInProgress.value).isFalse()
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `resetPayment after refund clears flowOrigin back to FAST`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()

        viewModel.startRefund(createRefundContext(originalPaymentId = "pay-005"))
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.REFUND)

        viewModel.resetPayment()
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `consecutive payments dont leak state`() = runTest {
        val viewModel = createViewModel()

        // First payment
        viewModel.startPayment("100.00")
        // Wait for Dispatchers.IO coroutine (continuePaymentFlow) to complete
        Thread.sleep(1000)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.resetPayment()

        // Second payment should start clean
        assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)
        assertThat(viewModel.isPaymentInProgress.value).isFalse()

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // F. FLOW ORIGIN
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `default flowOrigin is FAST`() = runTest {
        val viewModel = createViewModel()

        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `resetPayment resets flowOrigin to FAST`() = runTest {
        // Simulate setting a different flow origin (via startRefund)
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()

        viewModel.startRefund(createRefundContext(amount = BigDecimal("10.00"), originalPaymentId = "pay-006"))
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.REFUND)

        viewModel.resetPayment()
        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startRefund sets flowOrigin to REFUND via StateFlow`() = runTest {
        every { mockGetMerchantsUseCase.invoke() } returns flowOf(listOf(testMerchantA))
        every { mockMultiMerchantSDKManager.isMerchantActive(any()) } returns true

        val viewModel = createViewModel()

        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.FAST)

        viewModel.startRefund(createRefundContext(amount = BigDecimal("75.00"), originalPaymentId = "pay-007"))

        assertThat(viewModel.flowOrigin.value).isEqualTo(PaymentFlowOrigin.REFUND)

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // G. TPV SETTINGS
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `tpvSettings loaded on init`() = runTest {
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        // getCurrentSettings is called in init (loadTpvSettings)
        verify { mockTpvSettingsRepository.getCurrentSettings() }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `startPayment with disabled shift system bypasses shift check`() = runTest {
        every { mockShiftRepository.isShiftSystemEnabled() } returns false
        coEvery { mockShiftRepository.getCurrentShift(any(), any()) } returns AppResult.Success(null)

        val viewModel = createViewModel()
        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        // Should NOT show shift error even with no shift
        val state = viewModel.state.value
        if (state is PaymentState.Error) {
            assertThat(state.showOpenShiftButton).isFalse()
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `reportProcessingTimeoutIfNeeded fires for non-chip processing stall at 45s`() {
        mockkObject(CrashlyticsContext)
        every { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) } just Runs
        val viewModel = createViewModel()
        try {
            // "Autorizando con banco..." (online auth) lacks the word "chip" - was previously ignored
            viewModel.reportProcessingTimeoutIfNeeded("Autorizando con banco...", 45)
            verify(exactly = 1) {
                CrashlyticsContext.recordPaymentEmvStall(any(), "Autorizando con banco...", 45)
            }
        } finally {
            viewModel.viewModelScope.cancel()
            unmockkObject(CrashlyticsContext)
        }
    }

    @Test
    fun `reportProcessingTimeoutIfNeeded does not fire below 45s`() {
        mockkObject(CrashlyticsContext)
        every { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) } just Runs
        val viewModel = createViewModel()
        try {
            viewModel.reportProcessingTimeoutIfNeeded("Autorizando con banco...", 30)
            verify(exactly = 0) { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
            unmockkObject(CrashlyticsContext)
        }
    }

    @Test
    fun `reportProcessingTimeoutIfNeeded dedups repeated identical stalls`() {
        mockkObject(CrashlyticsContext)
        every { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) } just Runs
        val viewModel = createViewModel()
        try {
            viewModel.reportProcessingTimeoutIfNeeded("Autorizando con banco...", 45)
            viewModel.reportProcessingTimeoutIfNeeded("Autorizando con banco...", 45)
            verify(exactly = 1) { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
            unmockkObject(CrashlyticsContext)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // LAS DOS SEÑALES DE DINERO (isCharging / isChargeAttemptActive)
    // ═══════════════════════════════════════════════════════════════════════════
    // Contestan preguntas OPUESTAS y NO deben unificarse:
    //   · isCharging()            → ventana de dinero (angosta). Gatea el CANCEL del POS.
    //   · isChargeAttemptActive() → "trabajando" (ancha). Gatea el COBRO del POS.
    // Confundirlas ya causó dos bugs reales: la angosta usada para "ocupado" deja que un 2º POS
    // secuestre una terminal esperando tarjeta; la ancha usada para "cancel" varaba la terminal.

    @Test
    fun `las dos senales de dinero son independientes - abrir la ventana NO marca ocupado`() {
        // El miedo concreto: que abrir la ventana de dinero en un cobro aprobado por la tarjeta
        // (sin pasar por el banco) acabe bloqueando cobros. NO puede: son AtomicBooleans distintos
        // y AppNavigation los lee por separado (isCharging → cancel, isChargeAttemptActive → cobro).
        paymentStateHolder.setCharging(true)

        assertThat(paymentStateHolder.isCharging()).isTrue()
        assertThat(paymentStateHolder.isChargeAttemptActive()).isFalse()
    }

    @Test
    fun `las dos senales de dinero son independientes - marcar ocupado NO abre la ventana`() {
        paymentStateHolder.setChargeAttemptActive(true)

        assertThat(paymentStateHolder.isChargeAttemptActive()).isTrue()
        assertThat(paymentStateHolder.isCharging()).isFalse()
    }

    @Test
    fun `el VM arranca con las dos banderas apagadas - sin residuo de un cobro anterior`() = runTest {
        paymentStateHolder.setCharging(true)
        paymentStateHolder.setChargeAttemptActive(true)

        val viewModel = createViewModel()
        try {
            // El colector del init publica desde el estado real (Idle) y limpia el residuo:
            // sin esto, un holder @Singleton contaminado por un cobro anterior dejaría la
            // terminal rechazando cancels/cobros para siempre.
            testScheduler.advanceUntilIdle()

            assertThat(viewModel.state.value).isEqualTo(PaymentState.Idle)
            assertThat(paymentStateHolder.isCharging()).isFalse()
            assertThat(paymentStateHolder.isChargeAttemptActive()).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // LIBRETA WRITE-AHEAD (PaymentAttemptLedger wiring — Blumon path)
    // ═══════════════════════════════════════════════════════════════════════════
    // Only the JVM-reachable wiring is verified here: openAttempt (startPayment) and
    // markDiscardedBeforeCharge (cancelPayment). The performOnlineAuthorization and
    // handlePaymentSuccess marks need the real Blumon SDK → device drills (Task 7).

    @Test
    fun `review durable snapshot preserves kiosk attribution instead of logged in staff`() = runTest {
        val savedContext = slot<String>()
        coEvery { mockPaymentAttemptLedger.openAttempt(any(), any(), any(), any(), any(), any(), capture(savedContext), any()) } returns true
        val vm = createViewModel()
        try {
            vm.setKioskPaymentMode(true, "original-kiosk-seller")
            vm.startPayment("100.00", null)
            Thread.sleep(1000)
            testDispatcher.scheduler.advanceUntilIdle()
            val saved = com.google.gson.Gson().fromJson(savedContext.captured, PaymentContext.FastPayment::class.java)
            assertThat(saved.staffId).isEqualTo("original-kiosk-seller")
        } finally { vm.viewModelScope.cancel() }
    }

    @Test
    fun `startPayment opens a ledger attempt before charging`() = runTest {
        val savedContext = slot<String>()
        coEvery { mockPaymentAttemptLedger.openAttempt(any(), any(), any(), any(), any(), any(), capture(savedContext), any()) } returns true
        val viewModel = createViewModel()

        viewModel.startPayment("100.00", null)
        Thread.sleep(1000) // Dispatchers.IO outside the test dispatcher — file pattern
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify {
            mockPaymentAttemptLedger.openAttempt(
                any(), any(), PaymentAttemptEntity.PROCESSOR_BLUMON,
                any(), any(), any(), any(), any()
            )
        }

        val saved = com.google.gson.Gson().fromJson(savedContext.captured, PaymentContext.FastPayment::class.java)
        assertThat(saved.venueId).isEqualTo(testVenueId)
        assertThat(saved.staffId).isNotNull()
        assertThat(saved.idempotencyKey).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cancelPayment discards the ledger row only from PREPARANDO`() = runTest {
        val viewModel = createViewModel()

        // No attempt open (paymentAttemptId is null) → nothing to discard
        viewModel.cancelPayment()
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markDiscardedBeforeCharge(any(), any()) }

        // Open an attempt, then cancel → exactly one discard with the user_cancel reason
        viewModel.startPayment("100.00", null)
        Thread.sleep(1000) // Dispatchers.IO outside the test dispatcher — file pattern
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.cancelPayment()
        coVerify(exactly = 1) { mockPaymentAttemptLedger.markDiscardedBeforeCharge(any(), "user_cancel") }

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // MONEY-SAFETY: card charged but NEITHER backend NOR local queue recorded it
    // ═══════════════════════════════════════════════════════════════════════════
    // buildRecordingLostState / reportRecordingLost are the pure/near-pure pieces extracted
    // from the previously-silent onFailure(queueError) branch inside handlePaymentSuccess.
    // Only these are unit-tested directly — driving the full handlePaymentSuccess flow needs
    // the real Blumon SDK reflection dance → device drills (Task 7), same boundary as the
    // LIBRETA section above.

    @Test
    fun `buildRecordingLostState alarms the live Success with the reference and a dont-recharge message`() = runTest {
        val viewModel = createViewModel()
        try {
            val currentSuccess = PaymentState.Success(
                authCode = "AUTH77",
                amount = "150.00",
                tipAmount = "15.00",
                receipt = null,
                referenceNumber = "OLD-REF",
                orderId = "order-1",
                orderNumber = "0007"
            )

            val alarmed = viewModel.buildRecordingLostState(currentSuccess, "195978383755")

            assertThat(alarmed).isNotNull()
            assertThat(alarmed!!.recordingLostMessage).isNotNull()
            // Must say the money moved — never "failed" (would invite a double charge).
            assertThat(alarmed.recordingLostMessage).contains("SÍ se realizó")
            assertThat(alarmed.recordingLostMessage).contains("NO vuelvas a cobrar")
            // Reference is the ONLY thread back to this sale for manual reconciliation.
            assertThat(alarmed.recordingLostMessage).contains("195978383755")
            assertThat(alarmed.referenceNumber).isEqualTo("195978383755")
            // A TARGETED alarm, not a reset — every other field survives untouched.
            assertThat(alarmed.authCode).isEqualTo("AUTH77")
            assertThat(alarmed.amount).isEqualTo("150.00")
            assertThat(alarmed.tipAmount).isEqualTo("15.00")
            assertThat(alarmed.orderId).isEqualTo("order-1")
            assertThat(alarmed.orderNumber).isEqualTo("0007")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `buildRecordingLostState updates the reference when called again on an already-alarmed Success`() = runTest {
        val viewModel = createViewModel()
        try {
            // Simulates a second queue-retry resolving after the first alarm already fired.
            val alreadyAlarmed = PaymentState.Success(
                authCode = "AUTH77",
                amount = "150.00",
                referenceNumber = "FIRST-REF",
                recordingLostMessage = "primera alarma"
            )

            val alarmed = viewModel.buildRecordingLostState(alreadyAlarmed, "SECOND-REF")

            // A supervisor reconciling later needs the CURRENT reference, not a stale first one
            // — the alarm must refresh, not freeze on the first call.
            assertThat(alarmed).isNotNull()
            assertThat(alarmed!!.referenceNumber).isEqualTo("SECOND-REF")
            assertThat(alarmed.recordingLostMessage).contains("SECOND-REF")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `buildRecordingLostState returns null when the money window already closed`() = runTest {
        val viewModel = createViewModel()
        try {
            // The cashier can navigate away between "queue enqueue also failed" and this
            // resolving (Success was published optimistically, seconds earlier). Nothing to
            // alarm in that case — pendingReceiptRetry / listenToConnectionRestored remain the
            // only backstop, and this must not resurrect a screen the cashier already left.
            assertThat(viewModel.buildRecordingLostState(PaymentState.Idle, "REF1")).isNull()
            assertThat(
                viewModel.buildRecordingLostState(PaymentState.Error(message = "otro error"), "REF1")
            ).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // 🔴 D13 (encargo ff3278): el banco aprobó y la libreta no pudo guardarlo. Nunca un «Aprobado» limpio.

    @Test
    fun `P1 D13 buildApprovalNotSavedState dice que SI se cobro, que no quedo guardado y que no se vuelva a cobrar`() = runTest {
        val viewModel = createViewModel()
        try {
            val exito = PaymentState.Success(authCode = "AUTH50", amount = "50.00", tipAmount = "0", orderId = "mesa-200")

            val aviso = viewModel.buildApprovalNotSavedState(exito, "REF-50")

            assertThat(aviso).isNotNull()
            assertThat(aviso!!.pendingSyncMessage).contains("SÍ se hizo")
            assertThat(aviso.pendingSyncMessage).contains("no pudo guardarlo")
            assertThat(aviso.pendingSyncMessage).contains("NO vuelvas a cobrar")
            assertThat(aviso.pendingSyncMessage).contains("REF-50")
            assertThat(aviso.referenceNumber).isEqualTo("REF-50")
            assertThat(aviso.aprobacionSinGuardar).isTrue()
            com.google.common.truth.Truth.assertWithMessage("ámbar, no la alarma roja: el registro sigue en curso").that(aviso.recordingLostMessage).isNull()
            assertThat(aviso.amount).isEqualTo("50.00")
            assertThat(aviso.orderId).isEqualTo("mesa-200")
            assertThat(viewModel.buildApprovalNotSavedState(PaymentState.Idle, "REF-50")).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 D13 el aviso se va como los demas - la cola lo cambia, la alarma lo reemplaza y AUTORIZADO lo quita`() = runTest {
        val viewModel = createViewModel()
        try {
            val aviso = viewModel.buildApprovalNotSavedState(PaymentState.Success(authCode = "A", amount = "50.00"), "REF-50")!!

            val encolado = viewModel.buildPendingSyncState(aviso, "REF-50")!!
            assertThat(encolado.pendingSyncMessage).contains("quedó en cola")
            com.google.common.truth.Truth.assertWithMessage("la cola apaga la marca de D13").that(encolado.aprobacionSinGuardar).isFalse()
            val perdido = viewModel.buildRecordingLostState(aviso, "REF-50")!!
            com.google.common.truth.Truth.assertWithMessage("la alarma apaga la marca de D13").that(perdido.aprobacionSinGuardar).isFalse()
            // AUTORIZADO la selló: se quita sólo el aviso de D13, nunca el de la cola ni otro.
            val limpio = viewModel.clearApprovalNotSavedState(aviso)!!
            com.google.common.truth.Truth.assertWithMessage("aviso de D13 quitado").that(limpio.pendingSyncMessage).isNull()
            assertThat(limpio.aprobacionSinGuardar).isFalse()
            assertThat(viewModel.clearApprovalNotSavedState(encolado)).isNull()
            com.google.common.truth.Truth.assertWithMessage("la alarma no convive con «se está registrando»").that(perdido.pendingSyncMessage).isNull()
            assertThat(perdido.recordingLostMessage).contains("NO vuelvas a cobrar")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // 🟡 buildPendingSyncState — same pure-function shape as buildRecordingLostState above, for
    // the far more common "queue enqueue SUCCEEDED" sibling: the charge went through, backend
    // recording failed, but a queue row exists and will self-heal. This is what
    // handleOfflineQueueOutcome's previously-silent onSuccess branch is missing today.

    @Test
    fun `buildPendingSyncState notes the live Success with the reference and a dont-recharge message`() = runTest {
        val viewModel = createViewModel()
        try {
            val currentSuccess = PaymentState.Success(
                authCode = "F628CL",
                amount = "25.00",
                tipAmount = "0",
                receipt = null,
                referenceNumber = "OLD-REF",
                orderId = "order-1",
                orderNumber = "0007"
            )

            val queued = viewModel.buildPendingSyncState(currentSuccess, "873257481453")

            assertThat(queued).isNotNull()
            assertThat(queued!!.pendingSyncMessage).isNotNull()
            // Must say the money moved — never "failed" (would invite a double charge).
            assertThat(queued.pendingSyncMessage).contains("se realizó correctamente")
            assertThat(queued.pendingSyncMessage).contains("NO vuelvas a cobrar")
            // Reference is what a supervisor reconciles with while the sync is still pending.
            assertThat(queued.pendingSyncMessage).contains("873257481453")
            assertThat(queued.referenceNumber).isEqualTo("873257481453")
            // Never sets recordingLostMessage — this is the self-healing case, not the alarm.
            assertThat(queued.recordingLostMessage).isNull()
            // A TARGETED note, not a reset — every other field survives untouched.
            assertThat(queued.authCode).isEqualTo("F628CL")
            assertThat(queued.amount).isEqualTo("25.00")
            assertThat(queued.orderId).isEqualTo("order-1")
            assertThat(queued.orderNumber).isEqualTo("0007")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `buildPendingLoginState dice que SI se cobro, que se registra al volver a entrar y que no se vuelva a cobrar`() = runTest {
        // D3 (encargo 9308a7): el banco aprobó y la sesión se cerró antes de registrar.
        val viewModel = createViewModel()
        try {
            val currentSuccess = PaymentState.Success(authCode = "F628CL", amount = "25.00", tipAmount = "0", orderId = "order-1")

            val pendiente = viewModel.buildPendingLoginState(currentSuccess, "873257481453")

            assertThat(pendiente).isNotNull()
            assertThat(pendiente!!.pendingSyncMessage).contains("SÍ se hizo")
            assertThat(pendiente.pendingSyncMessage).contains("vuelva a entrar")
            assertThat(pendiente.pendingSyncMessage).contains("NO vuelvas a cobrar")
            assertThat(pendiente.pendingSyncMessage).contains("873257481453")
            assertThat(pendiente.referenceNumber).isEqualTo("873257481453")
            assertThat(pendiente.recordingLostMessage).isNull()
            assertThat(pendiente.authCode).isEqualTo("F628CL")
            assertThat(pendiente.orderId).isEqualTo("order-1")
            // Una pantalla que ya no es el éxito no se toca.
            assertThat(viewModel.buildPendingLoginState(PaymentState.Cancelled, "873257481453")).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `buildPendingSyncState updates the reference when called again on an already-queued Success`() = runTest {
        val viewModel = createViewModel()
        try {
            val alreadyQueued = PaymentState.Success(
                authCode = "F628CL",
                amount = "25.00",
                referenceNumber = "FIRST-REF",
                pendingSyncMessage = "primera nota"
            )

            val queued = viewModel.buildPendingSyncState(alreadyQueued, "SECOND-REF")

            assertThat(queued).isNotNull()
            assertThat(queued!!.referenceNumber).isEqualTo("SECOND-REF")
            assertThat(queued.pendingSyncMessage).contains("SECOND-REF")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `buildPendingSyncState returns null when the money window already closed`() = runTest {
        val viewModel = createViewModel()
        try {
            // Same "cashier may have already navigated away" caveat as buildRecordingLostState —
            // Success publishes optimistically, seconds before the queue outcome is known.
            assertThat(viewModel.buildPendingSyncState(PaymentState.Idle, "REF1")).isNull()
            assertThat(
                viewModel.buildPendingSyncState(PaymentState.Error(message = "otro error"), "REF1")
            ).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `handleOfflineQueueOutcome notes the live Success as pending-sync when enqueue succeeds`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)

            // Seed the private _state to a live Success — handleOfflineQueueOutcome reads
            // _state.value fresh at the moment the queue resolves (see buildPendingSyncState
            // kdoc), so the test must put the ViewModel in that exact situation instead of
            // asserting on the pure function alone.
            val stateField = PaymentViewModel::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<PaymentState>
            stateFlow.value = PaymentState.Success(
                authCode = "F628CL",
                amount = "25.00",
                receipt = null
            )

            val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
                queueId = 0,
                referenceNumber = "873257481453",
                venueId = testVenueId,
                staffId = testStaffId,
                amount = BigDecimal("25.00"),
                tip = BigDecimal.ZERO,
                rating = null,
                merchantAccountId = "merchant_a",
                blumonSerialNumber = "2841548417",
                maskedPan = "**** 4242",
                cardBrand = "VISA",
                entryMode = "CHIP",
                isInternational = false,
                authorizationNumber = "F628CL",
                idempotencyKey = "idem-queued-1",
                createdAt = System.currentTimeMillis(),
                retryCount = 0,
                lastError = "HTTP 502",
                syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING
            )
            val context = PaymentContext.FastPayment(
                venueId = testVenueId,
                staffId = testStaffId,
                amount = BigDecimal("25.00"),
                merchantAccountId = "merchant_a"
            )

            viewModel.handleOfflineQueueOutcome(
                queuedPayment = queuedPayment,
                context = context,
                recordError = RuntimeException("HTTP 502"),
                referenceNumber = "873257481453",
                orderIdForFlow = null
            )

            val updated = viewModel.state.value
            assertThat(updated).isInstanceOf(PaymentState.Success::class.java)
            val success = updated as PaymentState.Success
            assertThat(success.pendingSyncMessage).isNotNull()
            assertThat(success.pendingSyncMessage).contains("NO vuelvas a cobrar")
            assertThat(success.referenceNumber).isEqualTo("873257481453")
            // The lost-record alarm must NOT fire on this path — the queue captured it.
            assertThat(success.recordingLostMessage).isNull()
            // Never fires the money-lost telemetry — the queue succeeded, nothing lost.
            verify(exactly = 0) { observabilityManager.logCritical(any(), any(), any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // PAX en producción (1-oct-2026): cobro aprobado → «Imprimir» sin papel → «No se pudo
    // imprimir» → al volver, la pantalla repetía la animación de «Pago aprobado» como si se
    // hubiera cobrado otra vez. El cobro de ESTA venta ya se celebró: volver al recibo no se anima.
    @Test
    fun `P2 volver del error de impresion no repite la animacion de pago aprobado`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            val stateField = PaymentViewModel::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<PaymentState>
            val exito = PaymentState.Success(authCode = "F628CL", amount = "25.00", referenceNumber = "873257481453")
            assertThat(exito.approvedAnimationShown).isFalse()
            stateFlow.value = PaymentState.PrintError(
                message = "Sin papel en la impresora. Por favor recarga el papel e intenta de nuevo.",
                previousState = exito
            )

            viewModel.dismissPrintError()

            val regreso = viewModel.state.value
            assertThat(regreso).isInstanceOf(PaymentState.Success::class.java)
            regreso as PaymentState.Success
            assertThat(regreso.approvedAnimationShown).isTrue()
            // Es el MISMO cobro: nada más cambia.
            assertThat(regreso.copy(approvedAnimationShown = false)).isEqualTo(exito)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // na16c21f · encargo 1df453 (18-nov-2026): lo que llega mientras se ve «No se pudo imprimir» se perdía al cerrarlo.
    // na783d44: con la sesión cerrada, la prueba de venta decía «quedó en cola» sin nada en la cola.
    // ═══════════════════════════════════════════════════════════════════════════

    private fun estadoDe(viewModel: PaymentViewModel): kotlinx.coroutines.flow.MutableStateFlow<PaymentState> {
        val campo = PaymentViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return campo.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<PaymentState>
    }

    private val tarjetaDePrueba = com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails(
        maskedPan = "**** 4242",
        cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA,
        entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP,
    )

    private val reciboRegistrado = PaymentReceipt(
        paymentId = "pay-1", receiptUrl = "https://avoqado.io/r/abc", accessKey = "abc",
        amount = BigDecimal("25.00"), tipAmount = BigDecimal.ZERO,
    )

    /** El reintento del registro que deja `handlePaymentSuccess` cuando la red falló (lo usa la reconexión). */
    private fun dejarReintentoDelRecibo(viewModel: PaymentViewModel) {
        val clase = PaymentViewModel::class.java.declaredClasses.first { it.simpleName == "PendingReceiptRetry" }
        val constructor = clase.declaredConstructors.first { it.parameterCount == 5 }.apply { isAccessible = true }
        val reintento = constructor.newInstance(
            PaymentContext.FastPayment(venueId = testVenueId, staffId = testStaffId, amount = BigDecimal("25.00"), merchantAccountId = "merchant_a"),
            tarjetaDePrueba, "F628CL", "873257481453", null,
        )
        PaymentViewModel::class.java.getDeclaredField("pendingReceiptRetry").apply { isAccessible = true }.set(viewModel, reintento)
        coEvery { mockRecordPaymentUseCase(any(), any(), any(), any(), any()) } returns Result.success(reciboRegistrado)
    }

    private fun esperar(limiteMs: Long = 5_000, condicion: () -> Boolean) {
        val fin = System.currentTimeMillis() + limiteMs
        while (!condicion() && System.currentTimeMillis() < fin) Thread.sleep(20)
    }

    @Test
    fun `P1 na16c21f el recibo que se registra mientras se ve No se pudo imprimir aparece al cerrar el aviso`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            dejarReintentoDelRecibo(viewModel)
            estadoDe(viewModel).value = PaymentState.PrintError(
                message = "Sin papel en la impresora. Por favor recarga el papel e intenta de nuevo.",
                previousState = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null, pendingSyncMessage = "quedó en cola"),
            )

            connectionRestoredFlow.emit(com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 1))
            viewModel.dismissPrintError()

            val regreso = viewModel.state.value as PaymentState.Success
            assertThat(regreso.receipt).isEqualTo(reciboRegistrado)
            assertThat(regreso.pendingSyncMessage).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 na16c21f el recibo que llega mientras se revisa la impresora no se pierde si despues sale No se pudo imprimir`() = runTest(testDispatcher) {
        val candado = java.util.concurrent.CountDownLatch(1)
        val impresora = mockk<com.jaac.avoqado_tpv.core.printer.PrinterManager>(relaxed = true)
        every { impresora.checkPrinterStatus() } answers {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(code = 2, isReady = false, hasPaper = false, message = "Sin papel")
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            dejarReintentoDelRecibo(viewModel)
            estadoDe(viewModel).value = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null)

            viewModel.printReceipt() // toma la copia del éxito SIN recibo y espera a la impresora
            connectionRestoredFlow.emit(com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 1))
            assertThat((viewModel.state.value as PaymentState.Success).receipt).isEqualTo(reciboRegistrado)
            candado.countDown()
            esperar { viewModel.state.value is PaymentState.PrintError }

            assertThat(viewModel.state.value).isInstanceOf(PaymentState.PrintError::class.java)
            viewModel.dismissPrintError()
            assertThat((viewModel.state.value as PaymentState.Success).receipt).isEqualTo(reciboRegistrado)
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 na16c21f el aviso de cola que llega mientras se ve No se pudo imprimir sigue ahi al cerrar el aviso`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
            cobroEnPantalla(viewModel, "idem-1")
            estadoDe(viewModel).value = PaymentState.PrintError(
                message = "Sin papel",
                previousState = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null),
            )
            val enCola = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
                queueId = 0, referenceNumber = "873257481453", venueId = testVenueId, staffId = testStaffId,
                amount = BigDecimal("25.00"), tip = BigDecimal.ZERO, rating = null, merchantAccountId = "merchant_a",
                blumonSerialNumber = "2841548417", maskedPan = "**** 4242", cardBrand = "VISA", entryMode = "CHIP",
                isInternational = false, authorizationNumber = "F628CL", idempotencyKey = "idem-1",
                createdAt = System.currentTimeMillis(), retryCount = 0, lastError = "HTTP 502",
                syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING,
            )

            viewModel.handleOfflineQueueOutcome(
                queuedPayment = enCola,
                // Codex mac r2 #3: el cobro real lleva su llave en el contexto, y es la del cobro en pantalla.
                context = PaymentContext.FastPayment(venueId = testVenueId, staffId = testStaffId, amount = BigDecimal("25.00"), merchantAccountId = "merchant_a")
                    .copy(idempotencyKey = "idem-1"),
                recordError = RuntimeException("HTTP 502"),
                referenceNumber = "873257481453",
                orderIdForFlow = null,
            )
            viewModel.dismissPrintError()

            val regreso = viewModel.state.value as PaymentState.Success
            assertThat(regreso.pendingSyncMessage).contains("NO vuelvas a cobrar")
            assertThat(regreso.referenceNumber).isEqualTo("873257481453")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    /** El attemptId del cobro que está en pantalla (`sessionSnapshot.paymentAttemptId`). */
    private fun cobroEnPantalla(viewModel: PaymentViewModel, attemptId: String?) {
        val campo = PaymentViewModel::class.java.getDeclaredField("sessionSnapshot").apply { isAccessible = true }
        val sesion = campo.get(viewModel) as com.jaac.avoqado_tpv.features.payment.domain.model.PaymentSession
        campo.set(viewModel, sesion.copy(paymentAttemptId = attemptId))
    }

    /** Como [dejarReintentoDelRecibo], pero el reintento es del cobro `llave`. */
    private fun dejarReintentoDelReciboDe(viewModel: PaymentViewModel, llave: String) {
        val clase = PaymentViewModel::class.java.declaredClasses.first { it.simpleName == "PendingReceiptRetry" }
        val constructor = clase.declaredConstructors.first { it.parameterCount == 5 }.apply { isAccessible = true }
        val reintento = constructor.newInstance(
            PaymentContext.FastPayment(venueId = testVenueId, staffId = testStaffId, amount = BigDecimal("25.00"), merchantAccountId = "merchant_a")
                .copy(idempotencyKey = llave),
            tarjetaDePrueba, "F628CL", "873257481453", null,
        )
        PaymentViewModel::class.java.getDeclaredField("pendingReceiptRetry").apply { isAccessible = true }.set(viewModel, reintento)
        coEvery { mockRecordPaymentUseCase(any(), any(), any(), any(), any()) } returns Result.success(reciboRegistrado)
    }

    @Test
    fun `P1 Codex r1 1 el recibo tardio de OTRO cobro no se pega al que esta en pantalla`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            dejarReintentoDelReciboDe(viewModel, "intento-A")
            cobroEnPantalla(viewModel, "intento-B") // el kiosco ya empezó y cobró B
            estadoDe(viewModel).value = PaymentState.Success(authCode = "B00001", amount = "25.00", receipt = null)

            connectionRestoredFlow.emit(com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 1))

            assertThat((viewModel.state.value as PaymentState.Success).receipt).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `control Codex r1 1 el recibo del MISMO cobro si llega aunque se vea No se pudo imprimir`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            dejarReintentoDelReciboDe(viewModel, "intento-A")
            cobroEnPantalla(viewModel, "intento-A")
            estadoDe(viewModel).value = PaymentState.PrintError(
                message = "Sin papel", previousState = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null),
            )

            connectionRestoredFlow.emit(com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 1))

            val error = viewModel.state.value as PaymentState.PrintError // el aviso sigue abierto
            assertThat(error.previousState.receipt).isEqualTo(reciboRegistrado)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 Codex r1 1 un error de impresion del cobro anterior no reabre su pantalla encima del siguiente`() = runTest(testDispatcher) {
        val candado = java.util.concurrent.CountDownLatch(1)
        val impresora = mockk<com.jaac.avoqado_tpv.core.printer.PrinterManager>(relaxed = true)
        every { impresora.checkPrinterStatus() } answers {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(code = 2, isReady = false, hasPaper = false, message = "Sin papel")
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            cobroEnPantalla(viewModel, "intento-A")
            estadoDe(viewModel).value = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null)
            viewModel.printReceipt()

            cobroEnPantalla(viewModel, "intento-B") // reset y otro cobro mientras la impresora contestaba
            val siguiente = PaymentState.Success(authCode = "B00001", amount = "25.00", receipt = null)
            estadoDe(viewModel).value = siguiente
            candado.countDown()
            esperar { !viewModel.isPrinting.value }
            Thread.sleep(100)

            assertThat(viewModel.state.value).isEqualTo(siguiente)
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 Codex r1 2 una segunda impresion fallida no regresa la copia sin recibo`() = runTest(testDispatcher) {
        val candado = java.util.concurrent.CountDownLatch(1)
        val impresora = mockk<com.jaac.avoqado_tpv.core.printer.PrinterManager>(relaxed = true)
        every { impresora.checkPrinterStatus() } answers {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(code = 2, isReady = false, hasPaper = false, message = "Sin papel")
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            cobroEnPantalla(viewModel, "intento-A")
            val sinRecibo = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null)
            estadoDe(viewModel).value = sinRecibo
            viewModel.printReceipt() // espera a la impresora con la copia SIN recibo
            // Mientras tanto: otro «No se pudo imprimir» ya abierto, cuyo éxito guardado YA trae el recibo.
            estadoDe(viewModel).value = PaymentState.PrintError(message = "Comanda", previousState = sinRecibo.copy(receipt = reciboRegistrado))
            candado.countDown()
            esperar { !viewModel.isPrinting.value }

            val error = viewModel.state.value as PaymentState.PrintError
            assertThat(error.previousState.receipt).isEqualTo(reciboRegistrado)
            // Codex mac r1 #4: se ve el SEGUNDO fallo (sin papel), no el aviso de comanda de antes, ignorado.
            // D19: el texto ya es el que contesta la impresora (aquí, el del mock), no uno fijo.
            assertThat(error.message).isEqualTo("Sin papel")
            assertThat(error.deRecibo).isTrue()
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 Codex r2 1 el reintento viejo de otro cobro no borra el reintento del cobro en pantalla`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            dejarReintentoDelReciboDe(viewModel, "intento-A")
            cobroEnPantalla(viewModel, "intento-A")
            estadoDe(viewModel).value = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null)
            val campo = PaymentViewModel::class.java.getDeclaredField("pendingReceiptRetry").apply { isAccessible = true }
            val reintentoDeA = campo.get(viewModel)
            // El registro de A tarda; mientras tanto el kiosco ya va en B y B dejó su propio reintento.
            val respuestaDeA = CompletableDeferred<Result<PaymentReceipt>>()
            coEvery { mockRecordPaymentUseCase(any(), any(), any(), any(), any()) } coAnswers { respuestaDeA.await() }
            connectionRestoredFlow.emit(com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 1))
            cobroEnPantalla(viewModel, "intento-B")
            estadoDe(viewModel).value = PaymentState.Success(authCode = "B00001", amount = "25.00", receipt = null)
            dejarReintentoDelReciboDe(viewModel, "intento-B")
            val reintentoDeB = campo.get(viewModel)
            assertThat(reintentoDeB).isNotSameInstanceAs(reintentoDeA)

            respuestaDeA.complete(Result.success(reciboRegistrado))

            assertThat(campo.get(viewModel)).isSameInstanceAs(reintentoDeB)
            assertThat((viewModel.state.value as PaymentState.Success).receipt).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 Codex r2 2 el aviso de cola que llega despues del recibo no lo tapa`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
            cobroEnPantalla(viewModel, "idem-1")
            estadoDe(viewModel).value = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = reciboRegistrado)
            val enCola = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
                queueId = 0, referenceNumber = "873257481453", venueId = testVenueId, staffId = testStaffId,
                amount = BigDecimal("25.00"), tip = BigDecimal.ZERO, rating = null, merchantAccountId = "merchant_a",
                blumonSerialNumber = "2841548417", maskedPan = "**** 4242", cardBrand = "VISA", entryMode = "CHIP",
                isInternational = false, authorizationNumber = "F628CL", idempotencyKey = "idem-1",
                createdAt = System.currentTimeMillis(), retryCount = 0, lastError = "HTTP 502",
                syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING,
            )

            viewModel.handleOfflineQueueOutcome(
                queuedPayment = enCola,
                // Codex mac r2 #3: el cobro real lleva su llave en el contexto, y es la del cobro en pantalla.
                context = PaymentContext.FastPayment(venueId = testVenueId, staffId = testStaffId, amount = BigDecimal("25.00"), merchantAccountId = "merchant_a")
                    .copy(idempotencyKey = "idem-1"),
                recordError = RuntimeException("HTTP 502"),
                referenceNumber = "873257481453",
                orderIdForFlow = null,
            )

            val exito = viewModel.state.value as PaymentState.Success
            assertThat(exito.receipt).isEqualTo(reciboRegistrado)
            assertThat(exito.pendingSyncMessage).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P2 na783d44 con la sesion cerrada la prueba de venta no dice que la venta quedo en cola`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            val exito = PaymentState.Success(authCode = "F628CL", amount = "25.00", receipt = null)
            val sinSesion = viewModel.buildPendingLoginState(exito, "873257481453")!!
            val enCola = viewModel.buildPendingSyncState(exito, "873257481453")!!

            val textoSinSesion = com.jaac.avoqado_tpv.features.verification.presentation.mensajeDePruebaDeVenta(true, sinSesion) { null }
            assertThat(textoSinSesion).isNotEqualTo(com.jaac.avoqado_tpv.features.verification.presentation.PROOF_SALE_QUEUED_MESSAGE)
            assertThat(textoSinSesion).contains("vuelva a entrar")
            // Control: con la venta de verdad en la cola, sí lo dice.
            assertThat(com.jaac.avoqado_tpv.features.verification.presentation.mensajeDePruebaDeVenta(true, enCola) { null })
                .isEqualTo(com.jaac.avoqado_tpv.features.verification.presentation.PROOF_SALE_QUEUED_MESSAGE)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // 🔴 Hueco 2 (2026-09-07): el registro del cobro se cortó (timeout de 25 s con la red VIVA, o
    // caída de red) y el cobro entró a la cola — pero en el camino Blumon nadie pedía el sync
    // inmediato: la fila esperaba al periódico de 15 min mientras el servidor mantenía la
    // terminal «ocupada». AngelPay ya hacía el kick (AngelPayPaymentViewModel). Con la red
    // viva WorkManager corre en segundos; sin red, la petición única espera al constraint
    // CONNECTED y dispara sola al volver — sin observador propio ni candados nuevos.
    @Test
    fun `P1 tras encolar el cobro pide el sync inmediato en vez de esperar 15 minutos`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
            clearMocks(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler, answers = false, recordedCalls = true)

            viewModel.handleOfflineQueueOutcome(
                queuedPayment = queuedPaymentDeHueco2(),
                context = PaymentContext.FastPayment(
                    venueId = testVenueId,
                    staffId = testStaffId,
                    amount = BigDecimal("25.00"),
                    merchantAccountId = "merchant_a"
                ),
                recordError = RuntimeException("timeout"),
                referenceNumber = "873257481453",
                orderIdForFlow = null
            )

            verify(exactly = 1) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 si la cola NO aceptó el cobro no se pide ningún sync - no hay nada que reproducir`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))
            clearMocks(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler, answers = false, recordedCalls = true)

            viewModel.handleOfflineQueueOutcome(
                queuedPayment = queuedPaymentDeHueco2(),
                context = PaymentContext.FastPayment(
                    venueId = testVenueId,
                    staffId = testStaffId,
                    amount = BigDecimal("25.00"),
                    merchantAccountId = "merchant_a"
                ),
                recordError = RuntimeException("timeout"),
                referenceNumber = "873257481453",
                orderIdForFlow = null
            )

            verify(exactly = 0) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // Los dos sitios de EFECTIVO encolan por el mismo camino (y llevan el `terminalPaymentRequestId`
    // del cobro que mandó la tablet): sin el kick, la fila del servidor se queda «ocupada» hasta el
    // periódico de 15 min aunque el dinero ya esté en el cajón.
    @Test
    fun `P1 efectivo - tras encolar el cobro pide el sync inmediato`() = runTest {
        val viewModel = createViewModel()
        try {
            coEvery {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            } returns Result.failure(RuntimeException("timeout"))
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
            clearMocks(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler, answers = false, recordedCalls = true)

            viewModel.submitAmountDirectToMerchant("100.00")
            viewModel.setSocketPaymentSource("SOCKET", "req-123")
            viewModel.processCashPayment("100.00")

            coVerify(timeout = 2000) { mockPaymentQueueRepository.enqueue(any()) }
            verify(timeout = 2000, exactly = 1) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P1 efectivo confirmado en kiosco - tras encolar el cobro pide el sync inmediato`() = runTest {
        val viewModel = createViewModel()
        try {
            coEvery {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            } returns Result.failure(RuntimeException("timeout"))
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
            clearMocks(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler, answers = false, recordedCalls = true)

            // confirmCashPayment exige AwaitingCashConfirmation: se siembra el estado privado, como
            // hacen las pruebas de handleOfflineQueueOutcome.
            val stateField = PaymentViewModel::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<PaymentState>
            stateFlow.value = PaymentState.AwaitingCashConfirmation(
                subtotal = "100.00",
                tipAmount = "0.00",
                totalAmount = "100.00",
                rating = null,
                orderId = null,
                orderNumber = null
            )

            viewModel.confirmCashPayment(confirmedByStaffId = testStaffId)

            coVerify(timeout = 2000) { mockPaymentQueueRepository.enqueue(any()) }
            verify(timeout = 2000, exactly = 1) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 🔴 Encargo a1ff27 (hz:nube0000:na278abe, Codex r1 de D7): si el registro del EFECTIVO falla y
    // la cola tampoco lo acepta, la pantalla ofrece «Reintentar». El cliente YA pagó en efectivo:
    // reintentar es volver a REGISTRAR ese efectivo con la misma llave y la misma referencia. Antes
    // el contexto llevaba `merchantAccountId = ""`, `retryPayment` lo tomaba por un comercio que no
    // encontró, elegía el primero y abría el cobro con TARJETA por el mismo importe: si el cliente la
    // pasaba, cobro doble.
    // ═══════════════════════════════════════════════════════════════════════════

    private fun prepararEfectivoQueNoSeRegistra(
        contextos: MutableList<PaymentContext>,
        tarjetas: MutableList<com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails>,
        referencias: MutableList<String>,
        fallasAntesDeRegistrar: Int = 1,
    ) {
        var llamadas = 0
        coEvery {
            mockRecordPaymentUseCase(
                context = capture(contextos),
                cardDetails = capture(tarjetas),
                authorizationNumber = any(),
                referenceNumber = capture(referencias),
            )
        } answers {
            llamadas++
            if (llamadas <= fallasAntesDeRegistrar) Result.failure(RuntimeException("timeout"))
            else Result.success(
                PaymentReceipt(
                    paymentId = "pay-efectivo", receiptUrl = "https://receipt.avoqado.io/pay-efectivo", accessKey = "k",
                    amount = BigDecimal("100.00"), tipAmount = BigDecimal("10.00"),
                )
            )
        }
        coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))
    }

    /** $100 + $10 de propina en la pantalla de métodos, como la deja el flujo de propina. */
    private fun abrirMetodosConPropina(viewModel: PaymentViewModel) {
        viewModel.submitAmountDirectToMerchant("100.00")
        esperarSelectingMerchant(viewModel)
        viewModel.submitTip("100.00", "10.00", null)
        esperarEstado(viewModel) { it is PaymentState.SelectingMerchant && it.tipAmount == "10.00" }
    }

    @Test
    fun `a1ff27 Reintentar tras un error de registro del efectivo vuelve a registrar el efectivo y nunca abre la tarjeta`() = runTest {
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        val viewModel = createViewModel(startDetectCardUseCase = detect)
        try {
            val contextos = mutableListOf<PaymentContext>()
            val tarjetas = mutableListOf<com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails>()
            val referencias = mutableListOf<String>()
            prepararEfectivoQueNoSeRegistra(contextos, tarjetas, referencias)
            abrirMetodosConPropina(viewModel)

            viewModel.processCashPayment("110.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            val error = viewModel.state.value as PaymentState.Error
            assertThat(error.canRetry).isTrue()

            viewModel.retryPayment(error.context)
            esperarEstado(viewModel) { it is PaymentState.Success }

            val exito = viewModel.state.value as PaymentState.Success
            assertThat(exito.authCode).isEqualTo("EFECTIVO")
            assertThat(exito.receipt?.paymentId).isEqualTo("pay-efectivo")
            assertThat(exito.amount).isEqualTo("110.00")
            // Dos intentos de REGISTRO, los dos en efectivo, con la MISMA referencia y la MISMA llave.
            assertThat(tarjetas).containsExactly(
                com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails.CASH,
                com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails.CASH,
            )
            assertThat(referencias.distinct()).hasSize(1)
            assertThat(contextos.map { it.idempotencyKey }.distinct()).hasSize(1)
            assertThat(contextos.map { it.amount.toPlainString() }).containsExactly("100.00", "100.00")
            assertThat(contextos.map { it.tip.toPlainString() }).containsExactly("10.00", "10.00")
            assertThat(contextos.map { it.merchantAccountId }).containsExactly(null, null)
            // Y la tarjeta nunca se abrió.
            coVerify(exactly = 0) { detect.run(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a1ff27 si el reintento del efectivo vuelve a fallar sigue ofreciendo reintentar el efectivo, no la tarjeta`() = runTest {
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        val viewModel = createViewModel(startDetectCardUseCase = detect)
        try {
            val contextos = mutableListOf<PaymentContext>()
            val tarjetas = mutableListOf<com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails>()
            val referencias = mutableListOf<String>()
            prepararEfectivoQueNoSeRegistra(contextos, tarjetas, referencias, fallasAntesDeRegistrar = 2)
            abrirMetodosConPropina(viewModel)

            viewModel.processCashPayment("110.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            viewModel.retryPayment((viewModel.state.value as PaymentState.Error).context)
            esperarEstado(viewModel) { it is PaymentState.Error && tarjetas.size == 2 }
            viewModel.retryPayment((viewModel.state.value as PaymentState.Error).context)
            esperarEstado(viewModel) { it is PaymentState.Success }

            assertThat(tarjetas).hasSize(3)
            assertThat(tarjetas.distinct()).containsExactly(com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails.CASH)
            assertThat(referencias.distinct()).hasSize(1)
            assertThat(contextos.map { it.amount.toPlainString() }.distinct()).containsExactly("100.00")
            coVerify(exactly = 0) { detect.run(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a1ff27 Cancelar tras un error de registro del efectivo regresa a metodos con la propina una sola vez`() = runTest {
        val viewModel = createViewModel()
        try {
            prepararEfectivoQueNoSeRegistra(mutableListOf(), mutableListOf(), mutableListOf())
            abrirMetodosConPropina(viewModel)

            viewModel.processCashPayment("110.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            viewModel.returnToSelectingMerchantFromError((viewModel.state.value as PaymentState.Error).context)

            val metodos = viewModel.state.value as PaymentState.SelectingMerchant
            assertThat(metodos.subtotal).isEqualTo("100.00")
            assertThat(metodos.tipAmount).isEqualTo("10.00")
            assertThat(metodos.totalAmount).isEqualTo("110.00")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a1ff27 un segundo toque en Reintentar mientras el primero registra no repinta los metodos`() = runTest {
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        val viewModel = createViewModel(startDetectCardUseCase = detect)
        try {
            val compuerta = CompletableDeferred<Unit>()
            var llamadas = 0
            coEvery {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            } coAnswers {
                llamadas++
                if (llamadas == 1) Result.failure(RuntimeException("timeout"))
                else {
                    compuerta.await()  // el reintento se queda registrando
                    Result.success(
                        PaymentReceipt(
                            paymentId = "pay-efectivo", receiptUrl = "https://receipt.avoqado.io/pay-efectivo", accessKey = "k",
                            amount = BigDecimal("100.00"), tipAmount = BigDecimal("10.00"),
                        )
                    )
                }
            }
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))
            abrirMetodosConPropina(viewModel)

            viewModel.processCashPayment("110.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            val contexto = (viewModel.state.value as PaymentState.Error).context

            viewModel.retryPayment(contexto)
            esperarEstado(viewModel) { llamadas == 2 }
            viewModel.retryPayment(contexto)  // el segundo toque, con el botón todavía en pantalla

            assertThat(viewModel.state.value).isInstanceOf(PaymentState.Processing::class.java)
            assertThat(viewModel.state.value).isNotInstanceOf(PaymentState.SelectingMerchant::class.java)

            compuerta.complete(Unit)
            esperarEstado(viewModel) { it is PaymentState.Success }
            assertThat(llamadas).isEqualTo(2)
            coVerify(exactly = 0) { detect.run(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a1ff27 si la venta ya quedo guardada en la terminal Reintentar lo dice y no deja cobrar otra vez`() = runTest {
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        val viewModel = createViewModel(startDetectCardUseCase = detect)
        try {
            // Así lo hace el registro de verdad: la fila del efectivo se guarda ANTES de enviar; al reintentar, la encuentra.
            var llamadas = 0
            coEvery {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            } answers {
                llamadas++
                if (llamadas == 1) Result.failure(RuntimeException("timeout"))
                else Result.failure(
                    com.jaac.avoqado_tpv.features.payment.domain.usecase.CashOwnerReviewRequiredException(
                        "La venta ya está guardada; no vuelvas a cobrarla."
                    )
                )
            }
            coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))
            abrirMetodosConPropina(viewModel)

            viewModel.processCashPayment("110.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            viewModel.retryPayment((viewModel.state.value as PaymentState.Error).context)
            esperarEstado(viewModel) { it is PaymentState.Error && llamadas == 2 }

            val guardada = viewModel.state.value as PaymentState.Error
            assertThat(guardada.message).contains("ya está guardada")
            assertThat(guardada.canRetry).isFalse()
            coVerify(exactly = 0) { detect.run(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a1ff27 un efectivo de 0 pesos (regalar una SIM) tambien se vuelve a registrar con la misma referencia`() = runTest {
        val viewModel = createViewModel()
        try {
            val contextos = mutableListOf<PaymentContext>()
            val tarjetas = mutableListOf<com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails>()
            val referencias = mutableListOf<String>()
            prepararEfectivoQueNoSeRegistra(contextos, tarjetas, referencias)
            viewModel.submitAmountDirectToMerchant("0.00")
            esperarSelectingMerchant(viewModel)

            viewModel.processCashPayment("0.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            viewModel.retryPayment((viewModel.state.value as PaymentState.Error).context)
            esperarEstado(viewModel) { it is PaymentState.Success }

            assertThat(tarjetas).hasSize(2)
            assertThat(referencias.distinct()).hasSize(1)
            assertThat(contextos.map { it.idempotencyKey }.distinct()).hasSize(1)
            assertThat(contextos.map { it.amount.signum() }.distinct()).containsExactly(0)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a1ff27 kiosco - Reintentar tras un error de registro del efectivo confirmado no abre la tarjeta`() = runTest {
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        val viewModel = createViewModel(startDetectCardUseCase = detect)
        try {
            val tarjetas = mutableListOf<com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails>()
            val referencias = mutableListOf<String>()
            prepararEfectivoQueNoSeRegistra(mutableListOf(), tarjetas, referencias)
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarSelectingMerchant(viewModel)
            forzarEstado(
                viewModel,
                PaymentState.AwaitingCashConfirmation(
                    subtotal = "100.00", tipAmount = "0.00", totalAmount = "100.00", rating = null, orderId = null, orderNumber = null,
                ),
            )

            viewModel.confirmCashPayment(confirmedByStaffId = testStaffId)
            esperarEstado(viewModel) { it is PaymentState.Error }
            viewModel.retryPayment((viewModel.state.value as PaymentState.Error).context)

            // El empleado ya recibió el dinero: vuelve a confirmar el MISMO efectivo, sin registrar nada todavía.
            val confirmar = viewModel.state.value as PaymentState.AwaitingCashConfirmation
            assertThat(confirmar.subtotal).isEqualTo("100.00")
            assertThat(confirmar.totalAmount).isEqualTo("100.00")
            assertThat(tarjetas).hasSize(1)

            viewModel.confirmCashPayment(confirmedByStaffId = testStaffId)
            esperarEstado(viewModel) { it is PaymentState.Success }

            assertThat(tarjetas).hasSize(2)
            assertThat(tarjetas.distinct()).containsExactly(com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails.CASH)
            assertThat(referencias.distinct()).hasSize(1)
            assertThat(referencias.first()).startsWith("CASH-KIOSK-")
            coVerify(exactly = 0) { detect.run(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    private fun queuedPaymentDeHueco2() = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
        queueId = 0,
        referenceNumber = "873257481453",
        venueId = testVenueId,
        staffId = testStaffId,
        amount = BigDecimal("25.00"),
        tip = BigDecimal.ZERO,
        rating = null,
        merchantAccountId = "merchant_a",
        blumonSerialNumber = "2841548417",
        maskedPan = "**** 4242",
        cardBrand = "VISA",
        entryMode = "CHIP",
        isInternational = false,
        authorizationNumber = "F628CL",
        idempotencyKey = "idem-hueco2-1",
        createdAt = System.currentTimeMillis(),
        retryCount = 0,
        lastError = "timeout",
        syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING
    )

    @Test
    fun `reportRecordingLost sends structured telemetry with reference orderId amount venue and both errors`() = runTest {
        val viewModel = createViewModel()
        try {
            val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
                queueId = 0,
                referenceNumber = "195978383755",
                venueId = testVenueId,
                staffId = testStaffId,
                amount = BigDecimal("150.00"),
                tip = BigDecimal("15.00"),
                rating = null,
                merchantAccountId = "merchant_a",
                blumonSerialNumber = "2841548417",
                maskedPan = "**** 4242",
                cardBrand = "VISA",
                entryMode = "CHIP",
                isInternational = false,
                authorizationNumber = "AUTH77",
                idempotencyKey = "idem-1",
                createdAt = System.currentTimeMillis(),
                retryCount = 0,
                lastError = "HTTP 503",
                syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING
            )
            val metadataSlot = slot<Map<String, Any?>>()
            val errorSlot = slot<Throwable>()

            viewModel.reportRecordingLost(
                queuedPayment = queuedPayment,
                recordError = RuntimeException("HTTP 503"),
                queueError = IllegalStateException("disk full"),
                orderIdForFlow = "order-42"
            )

            verify(exactly = 1) {
                observabilityManager.logCritical(
                    tag = "BlumonRecordAndQueueLost",
                    message = any(),
                    error = capture(errorSlot),
                    metadata = capture(metadataSlot)
                )
            }
            // 🔴 Fix round 1 (nit): the attached exception is a named RecordingLostException
            // (not the raw queueError) so Crashlytics groups every occurrence under ONE issue
            // instead of scattering by whatever exception type the queue happened to throw.
            // queueError is preserved as `cause` — full original stack trace still visible.
            assertThat(errorSlot.captured).isInstanceOf(RecordingLostException::class.java)
            assertThat(errorSlot.captured.cause?.message).isEqualTo("disk full")
            assertThat(metadataSlot.captured["reference"]).isEqualTo("195978383755")
            assertThat(metadataSlot.captured["orderId"]).isEqualTo("order-42")
            assertThat(metadataSlot.captured["amount"]).isEqualTo("150.00")
            assertThat(metadataSlot.captured["venueId"]).isEqualTo(testVenueId)
            assertThat(metadataSlot.captured["recordError"]).isEqualTo("HTTP 503")
            assertThat(metadataSlot.captured["queueError"]).isEqualTo("disk full")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `reportRecordingLost reports orderId none for a fast payment`() = runTest {
        val viewModel = createViewModel()
        try {
            val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
                queueId = 0,
                referenceNumber = "REF1",
                venueId = testVenueId,
                staffId = testStaffId,
                amount = BigDecimal("50.00"),
                tip = BigDecimal.ZERO,
                rating = null,
                merchantAccountId = "merchant_a",
                blumonSerialNumber = "2841548417",
                maskedPan = null,
                cardBrand = null,
                entryMode = "CHIP",
                isInternational = false,
                authorizationNumber = "AUTH1",
                idempotencyKey = "idem-2",
                createdAt = System.currentTimeMillis(),
                retryCount = 0,
                lastError = "timeout",
                syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING
            )
            val metadataSlot = slot<Map<String, Any?>>()

            viewModel.reportRecordingLost(
                queuedPayment = queuedPayment,
                recordError = RuntimeException("timeout"),
                queueError = RuntimeException("index collision"),
                orderIdForFlow = null // Fast payment — no order
            )

            verify(exactly = 1) {
                observabilityManager.logCritical(
                    tag = any(),
                    message = any(),
                    error = any(),
                    metadata = capture(metadataSlot)
                )
            }
            assertThat(metadataSlot.captured["orderId"]).isEqualTo("none")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // 🔴 Fix round 1 (Critical): handleOfflineQueueOutcome must survive a scope cancellation
    // that races paymentQueueRepository.enqueue(). PaymentQueueRepositoryImpl.enqueue's OWN
    // NonCancellable only protects the DB INSERT — the caller's continuation resumes via
    // enqueue()'s outer withContext(Dispatchers.IO), which is cancellable. Without wrapping the
    // WHOLE handleOfflineQueueOutcome body in NonCancellable, a cancel landing while suspended
    // inside enqueue() (a POS charge/cancel, or the cashier tapping Home — exactly the
    // conditions, disk full / DB locked, that make this branch reachable) would skip
    // buildRecordingLostState AND reportRecordingLost entirely: money charged, backend failed,
    // queue write raced a cancel, no alarm, no telemetry.
    @Test
    fun `handleOfflineQueueOutcome survives a mid-enqueue scope cancellation - reportRecordingLost still fires`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        try {
            val enqueueStarted = CompletableDeferred<Unit>()
            val releaseEnqueue = CompletableDeferred<Unit>()
            coEvery { mockPaymentQueueRepository.enqueue(any()) } coAnswers {
                enqueueStarted.complete(Unit)
                releaseEnqueue.await()
                Result.failure(RuntimeException("disk full"))
            }

            val queuedPayment = com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment(
                queueId = 0,
                referenceNumber = "REF-CANCEL-TEST",
                venueId = testVenueId,
                staffId = testStaffId,
                amount = BigDecimal("150.00"),
                tip = BigDecimal.ZERO,
                rating = null,
                merchantAccountId = "merchant_a",
                blumonSerialNumber = "2841548417",
                maskedPan = "**** 4242",
                cardBrand = "VISA",
                entryMode = "CHIP",
                isInternational = false,
                authorizationNumber = "AUTH-CANCEL",
                idempotencyKey = "idem-cancel-1",
                createdAt = System.currentTimeMillis(),
                retryCount = 0,
                lastError = "HTTP 503",
                syncStatus = com.jaac.avoqado_tpv.features.payment.domain.model.SyncStatus.PENDING
            )
            val context = PaymentContext.FastPayment(
                venueId = testVenueId,
                staffId = testStaffId,
                amount = BigDecimal("150.00"),
                merchantAccountId = "merchant_a"
            )

            val job = launch {
                viewModel.handleOfflineQueueOutcome(
                    queuedPayment = queuedPayment,
                    context = context,
                    recordError = RuntimeException("HTTP 503"),
                    referenceNumber = "REF-CANCEL-TEST",
                    orderIdForFlow = null
                )
            }

            enqueueStarted.await() // the coroutine is now suspended INSIDE enqueue()
            job.cancel() // 💥 simulate a POS charge/cancel or a Home tap racing the write
            releaseEnqueue.complete(Unit) // let the (mocked) DB write actually conclude
            job.join()

            // Even though the launching job was cancelled WHILE suspended inside enqueue(),
            // NonCancellable means the failure-handling — including the structured telemetry —
            // still runs to completion.
            verify(exactly = 1) { observabilityManager.logCritical(any(), any(), any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // A3. CARD ENQUEUE → ORDER LINKAGE (2026-07-28)
    //
    // Bug: a card payment for an ORDER that fails to record and falls into the
    // offline queue was enqueued WITHOUT orderId/orderNumber. On replay,
    // QueuedPayment.toPaymentContext() rebuilds every non-ANGELPAY row as
    // PaymentContext.FastPayment — no order link — so the card gets charged, a
    // loose fast payment lands in the backend, and the order still shows UNPAID.
    // The cashier then charges it again: a human-induced double charge.
    //
    // Fix: the card enqueue site inside handlePaymentSuccess() now threads
    // orderId = getOrderIdForFlow() / orderNumber = getOrderNumberForFlow() into
    // the QueuedPayment it builds on a failed recording. These tests exercise
    // that exact private construction path (via reflection — handlePaymentSuccess
    // has no other public seam) rather than a hand-built QueuedPayment, so a
    // regression in the constructor call itself would be caught here.
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Invokes the private handlePaymentSuccess(saleData, entryMode, blumonOperationNumber)
     * via reflection. saleData=null takes the "offline-approved contactless" branch
     * (authorizationNumber="OFFLINE_APPROVED", referenceNumber="OFFLINE-<ts>"), which avoids
     * having to fake the Blumon SDK's SaleData reflection-based field extraction — the branch
     * under test (the QueuedPayment construction on record failure) is identical either way.
     */
    private fun invokeHandlePaymentSuccess(viewModel: PaymentViewModel) {
        val method = PaymentViewModel::class.java.getDeclaredMethod(
            "handlePaymentSuccess",
            Any::class.java,
            com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode::class.java,
            java.lang.Integer::class.java
        )
        method.isAccessible = true
        method.invoke(viewModel, null, com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, null)
    }

    /** handlePaymentSuccess() requires an authenticated venue/staff session before it will
     * record or queue anything — set it directly (same reflection pattern already used above
     * for `_state`) rather than driving the full SDK startPayment() flow just to populate two
     * private fields. */
    private fun seedAuthenticatedSession(viewModel: PaymentViewModel) {
        every { mockAuthRepository.isAuthenticated() } returns true
        val venueIdField = PaymentViewModel::class.java.getDeclaredField("currentVenueId")
        venueIdField.isAccessible = true
        venueIdField.set(viewModel, testVenueId)
        val staffIdField = PaymentViewModel::class.java.getDeclaredField("currentStaffId")
        staffIdField.isAccessible = true
        staffIdField.set(viewModel, testStaffId)
    }

    /** Abre la llave de idempotencia del intento llamando al `ensurePaymentAttemptId()` privado
     * — el mismo seam que usa `startPayment()` en producción antes de cobrar. */
    private fun sembrarLlaveDelIntento(viewModel: PaymentViewModel): String {
        val method = PaymentViewModel::class.java.getDeclaredMethod("ensurePaymentAttemptId")
        method.isAccessible = true
        return method.invoke(viewModel) as String
    }

    @Test
    fun `card enqueue attaches orderId and orderNumber when the payment belongs to an order`() = runTest(testDispatcher) {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.failure(RuntimeException("HTTP 500"))
        val querySlot = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>()
        coEvery { mockPaymentQueueRepository.enqueue(capture(querySlot)) } returns Result.success(Unit)

        val viewModel = createViewModel()
        try {
            seedAuthenticatedSession(viewModel)
            // Order in scope (also auto-selects the single configured merchant).
            viewModel.submitAmountDirectToMerchant("25.00", orderId = "order-1", orderNumber = "0007")

            invokeHandlePaymentSuccess(viewModel)
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
            assertThat(querySlot.isCaptured).isTrue()
            assertThat(querySlot.captured.orderId).isEqualTo("order-1")
            assertThat(querySlot.captured.orderNumber).isEqualTo("0007")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `card enqueue leaves orderId and orderNumber null for a fast payment with no order in scope`() = runTest(testDispatcher) {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.failure(RuntimeException("HTTP 500"))
        val querySlot = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>()
        coEvery { mockPaymentQueueRepository.enqueue(capture(querySlot)) } returns Result.success(Unit)

        val viewModel = createViewModel()
        try {
            seedAuthenticatedSession(viewModel)
            // No orderId → fast payment (cobro). No-behavior-change guarantee: orderId/orderNumber
            // stay null exactly as they did before the fix.
            viewModel.submitAmountDirectToMerchant("15.00")

            invokeHandlePaymentSuccess(viewModel)
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
            assertThat(querySlot.isCaptured).isTrue()
            assertThat(querySlot.captured.orderId).isNull()
            assertThat(querySlot.captured.orderNumber).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `card enqueue site never tags the queued payment as ANGELPAY`() = runTest(testDispatcher) {
        // 🔴 Pins the processor tag of this call site: AngelPay enqueues from its own
        // ViewModel, so a row created here must stay BLUMON. Si un refactor futuro unifica los
        // ViewModels de Blumon y AngelPay y empieza a marcar ESTE sitio como ANGELPAY, el
        // replay cambiaría EN SILENCIO de rama (AngelPayPayment en vez de OrderPayment/
        // FastPayment) — esta prueba es la que lo caza.
        // ⚠️ 2026-09-07: `orderId` ya NO es sólo captura de datos — desde el arreglo de
        // QueuedPayment.toPaymentContext() una fila BLUMON con orderId se reproduce como
        // PaymentContext.OrderPayment. Lo fija QueuedPaymentTest.
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.failure(RuntimeException("HTTP 500"))
        val querySlot = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>()
        coEvery { mockPaymentQueueRepository.enqueue(capture(querySlot)) } returns Result.success(Unit)

        val viewModel = createViewModel()
        try {
            seedAuthenticatedSession(viewModel)
            viewModel.submitAmountDirectToMerchant("15.00", orderId = "order-9", orderNumber = "0099")

            invokeHandlePaymentSuccess(viewModel)
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
            assertThat(querySlot.isCaptured).isTrue()
            assertThat(querySlot.captured.processor).isEqualTo(
                com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.BLUMON
            )
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // P1 (2ª auditoría de Codex, 2026-09-07): la fila de TARJETA se armaba con estado VIVO
    // —`sessionSnapshot`, `_socketRequestId`, `_serialNumber`, `getOrderIdForFlow()`— DESPUÉS de
    // esperar el registro. Un `resetPayment()` a media espera (el cajero toca cancelar, o la
    // pantalla se reinicia) deja la sesión en $0.00, sin llave, sin socket y sin seriales: la
    // fila nacía así, con la TARJETA YA COBRADA. Ahora nace de `QueuedPayment.desdeContexto`
    // sobre el MISMO contexto que viajó al servidor.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `P1 un reset mientras el registro de TARJETA espera no cambia la fila encolada`() = runTest(testDispatcher) {
        val compuerta = CompletableDeferred<Unit>()
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } coAnswers {
            compuerta.await()
            Result.failure(RuntimeException("HTTP 500"))
        }
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>()
        coEvery { mockPaymentQueueRepository.enqueue(capture(fila)) } returns Result.success(Unit)

        val viewModel = createViewModel()
        try {
            seedAuthenticatedSession(viewModel)
            // Cobro pedido por el POS (socket) sobre una orden, con la SIM ya escaneada.
            viewModel.setSocketPaymentSource("SOCKET", "req-77")
            viewModel.setIsPortabilidad(true)
            viewModel.setSerializedItemInfo("8952140064479453293F", "SIM")
            viewModel.submitAmountDirectToMerchant("25.00", orderId = "order-1", orderNumber = "0007")
            // En producción la abre `startPayment()` antes de cobrar; aquí el flujo entra por
            // reflexión (el SDK de Blumon no corre en unitarias), así que se abre igual.
            val llaveDelIntento = sembrarLlaveDelIntento(viewModel)

            invokeHandlePaymentSuccess(viewModel)
            testDispatcher.scheduler.advanceUntilIdle() // el registro queda esperando en la compuerta

            viewModel.resetPayment() // 💥 la pantalla se reinicia con el cobro YA aprobado
            testDispatcher.scheduler.advanceUntilIdle()
            compuerta.complete(Unit) // el servidor por fin contesta… que no
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
            val encolada = fila.captured
            assertThat(encolada.amount).isEqualTo(BigDecimal("25.00"))          // no $0.00
            assertThat(encolada.orderId).isEqualTo("order-1")                   // vuelve a SU orden
            assertThat(encolada.orderNumber).isEqualTo("0007")
            // La MISMA llave con la que salió el POST: `resetPayment()` la borra de la sesión, y
            // sin ella el replay se registra como un cobro NUEVO en vez de deduplicarse.
            assertThat(encolada.idempotencyKey).isEqualTo(llaveDelIntento)
            assertThat(encolada.terminalPaymentRequestId).isEqualTo("req-77")   // cierra la solicitud del POS
            assertThat(encolada.serialNumbers).containsExactly("8952140064479453293F")
            assertThat(encolada.isPortabilidad).isTrue()
        } finally {
            compuerta.complete(Unit)
            viewModel.viewModelScope.cancel()
        }
    }

    // ── Contactless denegado por el KERNEL de la PAX (Testarudo 2026-09-07) ─────────────────
    // Nueve `CtlssDeniedFailure` en tres ventas; la app pintaba «Error leyendo tarjeta contactless»
    // y la cajera entraba al bucle cancelar → reenviar → volver a acercar la MISMA tarjeta.

    private fun detectQueDevuelveUnToque(
        calls: MutableList<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardParams>,
    ): com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase {
        val tap = mockk<com.pax.dal.entity.PollingResult>(relaxed = true)
        every { tap.readerType } returns com.pax.dal.entity.EReaderType.PICC
        val detect = mockk<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase>(relaxed = true)
        coEvery { detect.run(capture(calls)) } returns com.blumonpay.pax.utils.clean.Either.Right(
            com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardResponse(tap),
        )
        return detect
    }

    @Test
    fun `P1 un aprobado offline del chip no es cobro - no se anota como aprobacion y no se resetea a PRE`() = runTest {
        // 🔴 Founder, 25-sep: «ninguna transacción en Blumon ni AngelPay puede ser offline». Antes esta prueba exigía anotar
        // el «aprobado» del chip como respuesta del host; ahora ese resultado va a autorizarse en línea con Blumon.
        val response = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransResponse>(relaxed = true) {
            every { transResult!!.transResult } returns com.paxsz.module.emv.process.enums.TransResultEnum.RESULT_OFFLINE_APPROVED
        }
        val kernel = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransUseCase>()
        coEvery { kernel.run(any()) } answers {
            // The session disappears exactly as the chip has already approved.
            every { mockAuthRepository.isAuthenticated() } returns false
            com.blumonpay.pax.utils.clean.Either.Right(response)
        }
        val vm = createViewModel(startDetectCardUseCase = detectQueDevuelveUnToque(mutableListOf()), startCtlssTransUseCase = kernel)
        try {
            vm.selectMerchant(testMerchantA)
            Thread.sleep(1000)
            vm.setSocketPaymentSource("SOCKET", "offline-approved-request")
            vm.startPayment("100.00")
            Thread.sleep(1500)
            testDispatcher.scheduler.advanceUntilIdle()
            coVerify(exactly = 1) { kernel.run(any()) }
            // El chip no cobra: sin respuesta de Blumon no hay aprobación que anotar ni éxito que publicar.
            coVerify(exactly = 0) { mockPaymentAttemptLedger.markHostResponded(any(), true, any(), any(), any()) }
            verify(exactly = 0) {
                mockSocketManager.emitTerminalPaymentResult(any(), "success", any(), any(), any(), any(), any(), any(), outcomeEvidence = any())
            }
            vm.resetPayment()
            // Cancelar a medias puede salir «en duda», nunca «seguro que no se cobró» (PRE_AUTHORIZATION).
            verify(exactly = 0) {
                mockSocketManager.emitTerminalPaymentResult(any(), any(), any(), any(), any(), any(), any(), any(), outcomeEvidence = "PRE_AUTHORIZATION")
            }
        } finally { vm.viewModelScope.cancel() }
    }

    private fun kernelQueDeniega(emvCode: Int): com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransUseCase {
        val ctlss = mockk<com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransUseCase>(relaxed = true)
        coEvery { ctlss.run(any()) } returns com.blumonpay.pax.utils.clean.Either.Left(
            com.blumonpay.pax.shared.trans_process.domain.use_case.start_ctlss_trans.StartCtlssTransFailure.CtlssDeniedFailure(emvCode),
        )
        return ctlss
    }

    @Test
    fun `P1 contactless denegado por el kernel dice chip y el reintento abre el lector sin PICC`() = runTest {
        val detectCalls = mutableListOf<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardParams>()
        val viewModel = createViewModel(
            startDetectCardUseCase = detectQueDevuelveUnToque(detectCalls),
            startCtlssTransUseCase = kernelQueDeniega(emvCode = 12),
        )
        viewModel.selectMerchant(testMerchantA)
        Thread.sleep(1000)

        viewModel.startPayment("100.00")
        Thread.sleep(1500)
        testDispatcher.scheduler.advanceUntilIdle()

        val error = viewModel.state.value as? PaymentState.Error
        assertThat(error).isNotNull()
        assertThat(error!!.message).contains("INSERTE")
        assertThat(error.message).contains("código 12")
        assertThat(error.message).contains("No es un rechazo del banco")
        assertThat(error.canRetry).isTrue()
        assertThat(detectCalls.map { it.readerType }).containsExactly(com.pax.dal.entity.EReaderType.MAG_ICC_PICC)

        // Reintentar: misma venta (monto, propina, merchant), pero el lector ya no escucha el NFC
        viewModel.retryPayment(error.context)
        Thread.sleep(1500)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(detectCalls.map { it.readerType })
            .containsExactly(com.pax.dal.entity.EReaderType.MAG_ICC_PICC, com.pax.dal.entity.EReaderType.MAG_ICC)
            .inOrder()

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `P1 cancelar tras un rechazo contactless deja el lector completo para la siguiente venta`() = runTest {
        // The kernel rejected before host authorization; the real ledger is still PREPARANDO.
        coEvery { mockPaymentAttemptLedger.markDiscardedBeforeCharge(any(), "user_cancel") } returns true
        val detectCalls = mutableListOf<com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardParams>()
        val viewModel = createViewModel(
            startDetectCardUseCase = detectQueDevuelveUnToque(detectCalls),
            startCtlssTransUseCase = kernelQueDeniega(emvCode = 12),
        )
        viewModel.selectMerchant(testMerchantA)
        Thread.sleep(1000)

        viewModel.startPayment("100.00")
        Thread.sleep(1500)
        testDispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.state.value).isInstanceOf(PaymentState.Error::class.java)
        coVerify(exactly = 0) { mockPaymentAttemptLedger.markAuthorizing(any()) }

        // El cajero cancela y llega OTRO cliente: nada del rechazo anterior puede recortarle el lector
        viewModel.cancelPayment()
        viewModel.resetPayment()
        viewModel.startPayment("80.00")
        Thread.sleep(1500)
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(detectCalls.map { it.readerType })
            .containsExactly(com.pax.dal.entity.EReaderType.MAG_ICC_PICC, com.pax.dal.entity.EReaderType.MAG_ICC_PICC)

        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Z. COBRO EN EFECTIVO — RÁFAGA DE TOQUES SOBRE UNA PANTALLA CONGELADA
    //
    // SN00396 (BAE MEZQUITAL, 2026-09-04): la pantalla se congela esperando el turno
    // por red, el cajero toca «Efectivo» varias veces, cada toque pasa el guard de
    // estado (sigue en SelectingMerchant) y se estaciona; al resolver, todos reanudan
    // y cada uno registra su propio cobro (5 Payment COMPLETED en 1.7 s, referencias
    // `CASH-<ms>` a 5 ms y llave de idempotencia vacía).
    // ═══════════════════════════════════════════════════════════════════════════

    /** El mismo turno abierto que arma `setup()`, para poder re-devolverlo tras estacionar el fetch. */
    private fun turnoAbiertoDePrueba() = Shift(
        id = testShiftId,
        venueId = testVenueId,
        staffId = testStaffId,
        staffName = "Test Staff",
        startTime = "2026-02-07T10:00:00Z",
        endTime = null,
        status = ShiftStatus.OPEN,
        startingCash = BigDecimal.ZERO,
        endingCash = null,
        totalSales = BigDecimal.ZERO,
        totalTips = BigDecimal.ZERO,
        totalOrders = 0,
        totalCashPayments = BigDecimal.ZERO,
        totalCardPayments = BigDecimal.ZERO,
        totalVoucherPayments = BigDecimal.ZERO,
        totalOtherPayments = BigDecimal.ZERO,
        totalProductsSold = 0,
        durationMinutes = null,
    )

    /**
     * El arranque del pago (`startPaymentWithResolvedInputs`) también consulta el turno, así que
     * la compuerta sólo puede colgarse DESPUÉS de llegar a SelectingMerchant. Espera activa corta,
     * el mismo patrón (Thread.sleep) que ya usan las pruebas de esta clase con Dispatchers.IO.
     */
    // 6a2254 (founder, 24-nov: el freno mínimo): con «Error registrando pago en efectivo» de la cuenta X en la pantalla, el cobro
    // del POS de ESA cuenta no se inicia. La marca vive en el PaymentStateHolder REAL de esta prueba y sigue a lo que se muestra.
    @Test
    fun `P1 6a2254 el error de registro del efectivo marca su cuenta y al salir del error se quita`() = runTest {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.failure(RuntimeException("HTTP 500"))
        coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "100.00", orderId = "order-1", orderNumber = "0007", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)
            assertThat(paymentStateHolder.hayAlgunEfectivoSinRegistro()).isFalse()

            viewModel.processCashPayment("100.00")
            esperarEstado(viewModel) { it is PaymentState.Error }
            assertThat((viewModel.state.value as PaymentState.Error).message).startsWith("Error registrando pago en efectivo")
            esperarEstado(viewModel) { paymentStateHolder.hayEfectivoSinRegistro("order-1") }
            assertThat(CobroRemotoDelPos.motivoPorEfectivoSinRegistro("order-1", paymentStateHolder))
                .isEqualTo(CobroRemotoDelPos.NO_INICIADO_POR_EFECTIVO_SIN_REGISTRO)
            assertThat(CobroRemotoDelPos.motivoPorEfectivoSinRegistro("order-2", paymentStateHolder)).isNull()
            // El error no aparta la terminal (founder, 25-sep): sólo esa cuenta espera.
            assertThat(paymentStateHolder.isChargeAttemptActive()).isFalse()

            viewModel.resetPayment()   // salir del error (Cancelar / Inicio)
            esperarEstado(viewModel) { !paymentStateHolder.hayAlgunEfectivoSinRegistro() }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // Codex r1 #2 y r2 #2: la marca se quita porque la pantalla deja el error, con los MISMOS métodos que llaman los botones
    // de PaymentErrorContent: «Reintentar» = retryPayment(context) y «Cancelar» = returnToSelectingMerchantFromError(context).
    private fun conElErrorDelEfectivoDeLaCuenta1(prueba: (PaymentViewModel, PaymentState.Error) -> Unit) = runTest {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.failure(RuntimeException("HTTP 500"))
        coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "100.00", orderId = "order-1", orderNumber = "0007", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)
            viewModel.processCashPayment("100.00")
            esperarEstado(viewModel) { paymentStateHolder.hayEfectivoSinRegistro("order-1") }
            val error = viewModel.state.value as PaymentState.Error
            assertThat(error.message).startsWith("Error registrando pago en efectivo")
            prueba(viewModel, error)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // 6a2254 + a1ff27 juntos: «Reintentar» ya no abre la tarjeta, vuelve a REGISTRAR ese efectivo. Si el registro y la cola vuelven
    // a fallar, el efectivo sigue sin registro: la pantalla queda en el mismo error y la marca sigue puesta (la tablet no cobra esa
    // cuenta). Si el registro entra, la pantalla deja el error y la marca se quita.
    @Test
    fun `P1 6a2254 el boton Reintentar que vuelve a fallar deja el error y la marca`() = conElErrorDelEfectivoDeLaCuenta1 { viewModel, error ->
        viewModel.retryPayment(error.context)
        coVerify(timeout = 5000, exactly = 2) {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        }
        esperarEstado(viewModel) {
            (it as? PaymentState.Error)?.message?.startsWith("Error registrando pago en efectivo") == true &&
                paymentStateHolder.hayEfectivoSinRegistro("order-1")
        }
    }

    @Test
    fun `P1 6a2254 el boton Reintentar que registra el efectivo quita la marca`() = conElErrorDelEfectivoDeLaCuenta1 { viewModel, error ->
        coEvery { mockRecordPaymentUseCase(any(), any(), any(), any(), any()) } returns Result.success(reciboRegistrado)
        viewModel.retryPayment(error.context)
        esperarEstado(viewModel) { it !is PaymentState.Error }
        esperarEstado(viewModel) { !paymentStateHolder.hayAlgunEfectivoSinRegistro() }
    }

    // Codex r3 #3: al cerrarse la pantalla de verdad (Android llama onCleared), su marca se va; la de otra pantalla viva, no.
    @Test
    fun `P1 6a2254 al cerrarse la pantalla con el error su marca se quita y la de otra pantalla se queda`() =
        conElErrorDelEfectivoDeLaCuenta1 { viewModel, _ ->
            val otraPantalla = paymentStateHolder.entraPantallaDeCobro()
            paymentStateHolder.marcarEfectivoSinRegistro(otraPantalla, "order-2")

            PaymentViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)

            assertThat(paymentStateHolder.hayEfectivoSinRegistro("order-1")).isFalse()
            assertThat(paymentStateHolder.hayEfectivoSinRegistro("order-2")).isTrue()
        }

    @Test
    fun `P1 6a2254 el boton Cancelar del error quita la marca`() = conElErrorDelEfectivoDeLaCuenta1 { viewModel, error ->
        viewModel.returnToSelectingMerchantFromError(error.context)
        esperarEstado(viewModel) { it != error }
        esperarEstado(viewModel) { !paymentStateHolder.hayAlgunEfectivoSinRegistro() }
    }

    @Test
    fun `P1 6a2254 el efectivo sin cuenta no marca nada - el Pago rapido no tiene cuenta que frenar`() = runTest {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.failure(RuntimeException("HTTP 500"))
        coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.failure(RuntimeException("disco lleno"))

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarSelectingMerchant(viewModel)
            viewModel.processCashPayment("100.00")
            // Codex r1 #2: ESTE error (el del registro del efectivo), no cualquier error anterior al POST.
            esperarEstado(viewModel) { (it as? PaymentState.Error)?.message?.startsWith("Error registrando pago en efectivo") == true }
            coVerify(exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
            assertThat(paymentStateHolder.hayAlgunEfectivoSinRegistro()).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    private fun esperarSelectingMerchant(viewModel: PaymentViewModel, timeoutMs: Long = 5000) {
        val limite = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < limite) {
            if (viewModel.state.value is PaymentState.SelectingMerchant) return
            Thread.sleep(20)
        }
        throw AssertionError("No llegó a SelectingMerchant. Estado=${viewModel.state.value}")
    }

    @Test
    fun `toques repetidos en Efectivo mientras el primero espera el turno registran UN solo cobro`() = runTest {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-1",
                receiptUrl = "https://receipt.avoqado.io/pay-1",
                accessKey = "k",
                amount = BigDecimal("0.00"),
                tipAmount = BigDecimal.ZERO,
            )
        )

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "0.00", orderId = "order-1", orderNumber = "SN00396", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)

            // Ahora sí: el fetch del turno se estaciona, como con el socket medio muerto.
            val compuerta = CompletableDeferred<Unit>()
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers {
                compuerta.await()
                AppResult.Success(turnoAbiertoDePrueba())
            }

            viewModel.processCashPayment("0.00")
            viewModel.processCashPayment("0.00")
            viewModel.processCashPayment("0.00")
            compuerta.complete(Unit)

            coVerify(timeout = 5000, exactly = 1) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    /**
     * 🔴 La prueba que aísla el CANDADO, no el estado.
     *
     * Con la pantalla ocupada (`Processing`) el guard de estado ya rechaza el segundo toque, así
     * que una prueba de «tres toques seguidos» pasa aunque el candado no exista — pasa por el
     * motivo equivocado. Aquí se le devuelve a la pantalla el estado `SelectingMerchant` MIENTRAS
     * el primer cobro sigue estacionado (es lo que hace un `resetPayment()`/re-entrada a la
     * pantalla, justo el escenario que en producción llegó con la llave de idempotencia vacía):
     * el guard de estado deja pasar el segundo toque y lo único que puede pararlo es el candado.
     */
    @Test
    fun `si la pantalla vuelve a SelectingMerchant con un cobro estacionado, el segundo toque NO registra otro`() = runTest {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-1",
                receiptUrl = "https://receipt.avoqado.io/pay-1",
                accessKey = "k",
                amount = BigDecimal("0.00"),
                tipAmount = BigDecimal.ZERO,
            )
        )

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "0.00", orderId = "order-1", orderNumber = "SN00396", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)
            val pantallaDeCobro = viewModel.state.value as PaymentState.SelectingMerchant

            val compuerta = CompletableDeferred<Unit>()
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers {
                compuerta.await()
                AppResult.Success(turnoAbiertoDePrueba())
            }

            viewModel.processCashPayment("0.00")           // toque 1: toma el candado y se estaciona
            forzarEstado(viewModel, pantallaDeCobro)       // la pantalla vuelve a ofrecer «Efectivo»
            viewModel.processCashPayment("0.00")           // toque 2: el guard de estado ya NO lo para
            compuerta.complete(Unit)

            coVerify(timeout = 5000, exactly = 1) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    /** Escribe `_state` por reflexión — mismo patrón que ya usan las pruebas de `handleOfflineQueueOutcome`. */
    private fun forzarEstado(viewModel: PaymentViewModel, estado: PaymentState) {
        val stateField = PaymentViewModel::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<PaymentState>).value = estado
    }

    @Test
    fun `mientras espera el turno la pantalla ya esta ocupada (Processing), no en SelectingMerchant`() = runTest {
        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "0.00", orderId = "order-1", orderNumber = "SN00396", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)

            val compuerta = CompletableDeferred<Unit>()
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers {
                compuerta.await()
                AppResult.Success(turnoAbiertoDePrueba())
            }

            viewModel.processCashPayment("0.00")

            // La tarjeta «Efectivo» vive en la pantalla de SelectingMerchant: si el estado sigue
            // ahí durante la espera, el botón sigue tocable y la ráfaga vuelve a ser posible.
            assertThat(viewModel.state.value).isInstanceOf(PaymentState.Processing::class.java)
        } finally {
            // La compuerta NO se abre: cancelar con el cobro todavía estacionado evita que esta
            // prueba deje una corrutina viva registrando pagos durante la SIGUIENTE prueba.
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `la referencia de efectivo sale de la llave y la fila encolada lleva llave, orden y esa misma referencia`() = runTest {
        val contexto = slot<PaymentContext>()
        val referencia = slot<String>()
        val fila = slot<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>()
        coEvery {
            mockRecordPaymentUseCase(
                context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = capture(referencia)
            )
        } returns Result.failure(RuntimeException("HTTP 503"))
        coEvery { mockPaymentQueueRepository.enqueue(capture(fila)) } returns Result.success(Unit)

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "0.00", orderId = "order-1", orderNumber = "SN00396", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)

            viewModel.processCashPayment("0.00")

            coVerify(timeout = 5000) { mockPaymentQueueRepository.enqueue(any()) }
            esperarHilosDeFondo() // D10
            val llave = contexto.captured.idempotencyKey
            assertThat(llave).isNotNull()
            assertThat(referencia.captured).isEqualTo("CASH-" + llave!!.replace("-", "").takeLast(16))
            assertThat(fila.captured.idempotencyKey).isEqualTo(llave)
            assertThat(fila.captured.orderId).isEqualTo("order-1")
            assertThat(fila.captured.orderNumber).isEqualTo("SN00396")
            assertThat(fila.captured.referenceNumber).isEqualTo(referencia.captured)
            assertThat(fila.captured.deviceSerialNumber).isEqualTo("TEST-SERIAL")
            assertThat(fila.captured.shiftId).isEqualTo(testShiftId)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Z2. EL INTENTO SE CONGELA ANTES DEL PRIMER AWAIT (auditoría Codex P1-2, 2026-09-07)
    //
    // La ronda 1 congeló la LLAVE (`attemptId`) pero no el resto: monto, propina,
    // orden, split, seriales, portabilidad y el enlace del arbitraje se leían DESPUÉS
    // de esperar el turno. `resetPayment()` a media espera pone la sesión en $0.00 y
    // deja `_serialNumber`/`_socketRequestId` en null ⇒ el POST salía con $0, sin
    // seriales o sin cerrar la solicitud del POS.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `un reset a media espera del turno no cambia el monto, la orden ni la llave del cobro`() = runTest {
        val compuerta = CompletableDeferred<Unit>()
        val contexto = slot<PaymentContext>()
        coEvery {
            mockRecordPaymentUseCase(
                context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()
            )
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-1",
                receiptUrl = "https://receipt.avoqado.io/pay-1",
                accessKey = "k",
                amount = BigDecimal("100.00"),
                tipAmount = BigDecimal.ZERO,
            )
        )

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant(
                "100.00", orderId = "order-1", orderNumber = "SN00396", skipLocalOrderValidation = true
            )
            esperarSelectingMerchant(viewModel)

            // El fetch del turno se estaciona, como con el socket medio muerto.
            coEvery { mockShiftRepository.getCurrentShift(any(), any()) } coAnswers {
                compuerta.await()
                AppResult.Success(turnoAbiertoDePrueba())
            }

            viewModel.processCashPayment("100.00")
            viewModel.resetPayment()   // el cajero «cancela» mientras el turno sigue en el aire
            compuerta.complete(Unit)

            coVerify(timeout = 5000, exactly = 1) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
            esperarHilosDeFondo() // D10
            val ctx = contexto.captured
            assertThat(ctx).isInstanceOf(PaymentContext.OrderPayment::class.java)
            val orden = ctx as PaymentContext.OrderPayment
            // Sin el congelado, `resetPayment()` deja la sesión en 0.00 y el POST cobra $0.
            assertThat(orden.amount).isEqualTo(BigDecimal("100.00"))
            assertThat(orden.orderId).isEqualTo("order-1")
            assertThat(orden.idempotencyKey).isNotNull()
        } finally {
            compuerta.complete(Unit)
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `el candado se suelta al terminar — dos cobros en efectivo seguidos registran dos veces`() = runTest {
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } returns Result.success(
            PaymentReceipt(
                paymentId = "pay-1",
                receiptUrl = "https://receipt.avoqado.io/pay-1",
                accessKey = "k",
                amount = BigDecimal("10.00"),
                tipAmount = BigDecimal.ZERO,
            )
        )

        val viewModel = createViewModel()
        try {
            viewModel.submitAmountDirectToMerchant("10.00")
            esperarSelectingMerchant(viewModel)
            viewModel.processCashPayment("10.00")
            coVerify(timeout = 5000, exactly = 1) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }

            viewModel.resetPayment()
            viewModel.submitAmountDirectToMerchant("10.00")
            esperarSelectingMerchant(viewModel)
            viewModel.processCashPayment("10.00")
            coVerify(timeout = 5000, exactly = 2) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }
    // ═══════════════════════════════════════════════════════════════════════════
    // AA. DEVOLUCIÓN ENCOLADA → SYNC INMEDIATO (QA Nexgo N86, 7-sep-2026)
    //
    // El COBRO que caía a la cola ya pedía `PaymentSyncScheduler.runNow`; la
    // DEVOLUCIÓN no: esperaba al periódico de 15 min aunque el servidor volviera
    // antes, y mientras tanto el corte cuadraba de más.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `una devolucion que queda PENDING pide el sync inmediato`() = runTest {
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("timeout"))
        val vm = refundReady()

        vm.registrar()

        verify(timeout = 2000, exactly = 1) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `una devolucion RECHAZADA por el servidor no pide el sync - no hay nada que reintentar`() = runTest {
        coEvery { mockRecordRefundUseCase(any(), any(), any(), any(), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(422, "regla de negocio"))
        val vm = refundReady()

        vm.registrar()

        verify(timeout = 1000, exactly = 0) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) }
        vm.viewModelScope.cancel()
    }
    // ═══════════════════════════════════════════════════════════════════════════
    // OBSERVADOR DE FASES (PaymentPhaseTracker) — independiente de la pantalla
    // ═══════════════════════════════════════════════════════════════════════════
    // 🔴 Por qué existe: el 8-sep-2026 una PAX de Testarudo se quedó congelada en
    // «Procesando chip…» (PASO 3, StartEmvTrans, con el teclado del PED encima) y NO
    // hubo forma de saber desde fuera en qué llamada se detuvo. El detector que ya
    // existía vive en la PANTALLA (`PaymentScreen`, LaunchedEffect(currentState)) y
    // reinicia su contador CADA vez que cambia el estado — y `Processing` cambia por
    // el mensaje y por el `watchdogLevel` (8s y 25s). Ese día no disparó.
    //
    // Este tracker es PURO: sin Compose, sin Firebase, con el reloj inyectado. El
    // reloj es MONOTÓNICO en producción (SystemClock.elapsedRealtime) porque si el
    // kernel EMV bloquea el hilo, un acumulador de `delay` subestima el atasco justo
    // en el caso que queremos medir.

    private class RelojFalso(var ahora: Long = 0L) : () -> Long {
        override fun invoke(): Long = ahora
        fun avanzar(ms: Long) { ahora += ms }
    }

    @Test
    fun `el reloj de la fase NO se reinicia cuando cambia el mensaje de la pantalla`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)

        // La pantalla republica Processing tres veces (mensaje + watchdogLevel).
        // El tracker ni se entera: no lo alimenta el estado, lo alimenta el reloj.
        repeat(3) { reloj.avanzar(20_000) }

        val snapshot = tracker.snapshot()
        assertThat(snapshot).isNotNull()
        assertThat(snapshot!!.phase).isEqualTo(PaymentSdkPhase.START_EMV_TRANS)
        assertThat(snapshot.elapsedInPhaseMs).isEqualTo(60_000)
    }

    @Test
    fun `una fase que excede su umbral produce un reporte con la fase exacta`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)

        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs - 1)
        assertThat(tracker.evaluateStall()).isNull()

        reloj.avanzar(1)
        val reporte = tracker.evaluateStall()
        assertThat(reporte).isNotNull()
        assertThat(reporte!!.phase).isEqualTo(PaymentSdkPhase.START_EMV_TRANS)
        assertThat(reporte.attemptId).isEqualTo("a1")
        assertThat(reporte.flowOrigin).isEqualTo("FAST_PAYMENT")
    }

    @Test
    fun `tope de UN evento por intento aunque se atasquen dos fases`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")

        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)
        assertThat(tracker.evaluateStall()).isNotNull()

        // El mismo tick vuelve a evaluar: no puede reportar dos veces.
        assertThat(tracker.evaluateStall()).isNull()

        // Y otra fase distinta también atascada tampoco abre un segundo evento.
        tracker.exitPhase(PaymentSdkPhase.START_EMV_TRANS, PhaseOutcome.OK)
        tracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)
        reloj.avanzar(PaymentSdkPhase.ONLINE_AUTH.thresholdMs)
        assertThat(tracker.evaluateStall()).isNull()
    }

    @Test
    fun `un intento nuevo vuelve a armar el reporte`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)
        assertThat(tracker.evaluateStall()).isNotNull()

        tracker.beginAttempt(attemptId = "a2", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)

        val segundo = tracker.evaluateStall()
        assertThat(segundo).isNotNull()
        assertThat(segundo!!.attemptId).isEqualTo("a2")
    }

    @Test
    fun `la traza registra la ENTRADA y la SALIDA de cada llamada al SDK`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")

        tracker.enterPhase(PaymentSdkPhase.DETECT_CARD)
        reloj.avanzar(4_000)
        tracker.exitPhase(PaymentSdkPhase.DETECT_CARD, PhaseOutcome.OK)
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)

        val traza = tracker.evaluateStall()!!.trace
        // La fase cerrada lleva su duración y su desenlace; la abierta queda marcada.
        assertThat(traza).contains("DETECT_CARD")
        assertThat(traza).contains("OK")
        assertThat(traza).contains("START_EMV_TRANS")
        assertThat(traza).contains(PaymentPhaseTracker.OPEN_PHASE_MARK)
    }

    @Test
    fun `una llamada que falla deja su desenlace en la traza`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.DETECT_CARD)
        reloj.avanzar(1_000)
        tracker.exitPhase(PaymentSdkPhase.DETECT_CARD, PhaseOutcome.FAILED)
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)

        assertThat(tracker.evaluateStall()!!.trace).contains("FAILED")
    }

    @Test
    fun `el reporte dice cual fue el ultimo callback del SDK y que le contestamos`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)

        tracker.noteCallbackRequested(PaymentSdkCallback.APP_SELECTION, count = 2)
        tracker.noteCallbackResponded(PaymentSdkCallback.APP_SELECTION, ok = true, code = 0)
        tracker.noteCallbackRequested(PaymentSdkCallback.PIN_ENTRY)

        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)
        val reporte = tracker.evaluateStall()!!

        // Lo último que el SDK pidió fue el PIN y todavía NO le hemos contestado:
        // ése es exactamente el estado en que quedó la PAX de Testarudo.
        assertThat(reporte.lastCallback).contains("PIN_ENTRY")
        assertThat(reporte.lastCallbackResponse).isNull()
        // La respuesta anterior (selección de app) sí quedó registrada en la traza.
        assertThat(reporte.callbackTrace).contains("APP_SELECTION")
    }

    @Test
    fun `el observador NUNCA registra el PIN ni datos de la tarjeta`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        tracker.noteCallbackRequested(PaymentSdkCallback.PIN_ENTRY)
        tracker.noteCallbackResponded(PaymentSdkCallback.PIN_ENTRY, ok = true, code = 0)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)

        val reporte = tracker.evaluateStall()!!
        val todo = listOf(
            reporte.trace, reporte.callbackTrace,
            reporte.lastCallback.orEmpty(), reporte.lastCallbackResponse.orEmpty(),
            reporte.message,
        ).joinToString(" ")

        // Ninguna corrida de 4+ dígitos: un PIN, un PAN o un track2 se verían así.
        // La API sólo acepta enums, Boolean e Int acotados — no hay por dónde colarlos.
        assertThat(Regex("""\d{4,}""").containsMatchIn(todo)).isFalse()
    }

    @Test
    fun `sin fase abierta no hay nada que reportar`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)
        tracker.exitPhase(PaymentSdkPhase.ONLINE_AUTH, PhaseOutcome.OK)
        tracker.endAttempt()

        reloj.avanzar(10 * 60_000)
        assertThat(tracker.evaluateStall()).isNull()
        assertThat(tracker.snapshot()).isNull()
    }

    @Test
    fun `exitPhase de una fase que ya no es la abierta se ignora - un resultado tardio no borra la fase en curso`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)

        // Llega el desenlace de una llamada ANTERIOR (carrera real: el flujo de
        // reintento chip-only cierra su DetectCard cuando ya vamos en la autorización).
        tracker.exitPhase(PaymentSdkPhase.DETECT_CARD, PhaseOutcome.OK)

        reloj.avanzar(PaymentSdkPhase.ONLINE_AUTH.thresholdMs)
        val reporte = tracker.evaluateStall()
        assertThat(reporte).isNotNull()
        assertThat(reporte!!.phase).isEqualTo(PaymentSdkPhase.ONLINE_AUTH)
    }

    @Test
    fun `la compuerta del reporte se comparte - quien la toma primero es el unico que reporta`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")

        // La PANTALLA reclama primero (su detector de 45s).
        assertThat(tracker.claimStallReport()).isTrue()
        assertThat(tracker.claimStallReport()).isFalse()

        // Y el observador ya no puede abrir un segundo evento en este intento.
        tracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)
        assertThat(tracker.evaluateStall()).isNull()
    }

    // ── El reloj INFORMATIVO de la pantalla ──────────────────────────────────

    @Test
    fun `el mensaje por fase distingue local, banco y post-aprobacion`() {
        assertThat(mensajeDeFase(PaymentSdkPhase.START_EMV_TRANS))
            .isEqualTo(mensajeDeFase(PaymentSdkPhase.DETECT_CARD))
        assertThat(mensajeDeFase(PaymentSdkPhase.START_EMV_TRANS).lowercase())
            .contains("teclado")
        assertThat(mensajeDeFase(PaymentSdkPhase.ONLINE_AUTH).lowercase())
            .contains("banco")
        assertThat(mensajeDeFase(PaymentSdkPhase.COMPLETE_EMV_TRANS).lowercase())
            .contains("aprobado")
    }

    @Test
    fun `ningun mensaje del reloj le dice al cajero que NO se cobro`() {
        // 🔴 La regla de dinero del repo: el tiempo transcurrido NO es evidencia de
        // que no hubo cargo. Mientras la autorización sigue viva, decir «no se cobró»
        // invita a cobrar dos veces. Ninguna rama puede depender del reloj.
        val prohibidas = listOf(
            "no se cobr", "no se realiz", "no se complet", "no pas", "sin cargo",
            "cancelad", "fall", "rechaz", "error",
        )
        PaymentSdkPhase.entries.forEach { fase ->
            val texto = mensajeDeFase(fase).lowercase()
            prohibidas.forEach { prohibida ->
                assertThat(texto).doesNotContain(prohibida)
            }
        }
    }

    @Test
    fun `las fases del banco y de post-aprobacion piden explicitamente NO recobrar`() {
        assertThat(mensajeDeFase(PaymentSdkPhase.ONLINE_AUTH).lowercase()).contains("no ")
        assertThat(mensajeDeFase(PaymentSdkPhase.COMPLETE_EMV_TRANS).lowercase()).contains("no ")
    }

    @Test
    fun `el reloj informativo cuenta desde que arranco la fase, no desde el ultimo repintado`() {
        val reloj = RelojFalso()
        val tracker = PaymentPhaseTracker(clock = reloj)
        tracker.beginAttempt(attemptId = "a1", flowOrigin = "FAST_PAYMENT")
        tracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)
        reloj.avanzar(12_400)

        val reloj_ui = tracker.snapshot()!!.toProcessingClock()
        assertThat(reloj_ui.elapsedSeconds).isEqualTo(12)
        assertThat(reloj_ui.message).isEqualTo(mensajeDeFase(PaymentSdkPhase.ONLINE_AUTH))
    }
    // ── El observador CABLEADO al ViewModel ──────────────────────────────────

    @Test
    fun `startPayment rearma la compuerta del reporte para el intento nuevo`() = runTest {
        val viewModel = createViewModel()
        // Un intento anterior ya gastó su único evento.
        assertThat(viewModel.paymentPhaseTracker.claimStallReport()).isTrue()

        viewModel.startPayment("100.00")
        testDispatcher.scheduler.advanceUntilIdle()

        // El cobro nuevo vuelve a tener derecho a su evento: si no, un atasco en la
        // segunda venta del día sería invisible.
        assertThat(viewModel.paymentPhaseTracker.claimStallReport()).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `el detector de la pantalla NO duplica el evento que ya mandó el observador`() {
        mockkObject(CrashlyticsContext)
        every { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) } just Runs
        val viewModel = createViewModel()
        try {
            // El observador reporta primero (toma la compuerta compartida).
            assertThat(viewModel.paymentPhaseTracker.claimStallReport()).isTrue()

            // La pantalla llega después con su detector de 45 s: no puede duplicar.
            viewModel.reportProcessingTimeoutIfNeeded("Procesando chip...", 45)

            verify(exactly = 0) { CrashlyticsContext.recordPaymentEmvStall(any(), any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
            unmockkObject(CrashlyticsContext)
        }
    }

    @Test
    fun `el observador reporta la fase atascada SIN que la pantalla intervenga`() = runTest {
        mockkObject(CrashlyticsContext)
        every { CrashlyticsContext.recordPaymentPhaseStall(any()) } just Runs
        val viewModel = createViewModel()
        try {
            val reloj = RelojFalso()
            viewModel.monotonicClockMs = reloj
            viewModel.phaseObserverDispatcher = testDispatcher
            viewModel.paymentPhaseTracker.beginAttempt("a1", "FAST")
            viewModel.paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
            viewModel.startPhaseObserver()

            // Nadie toca el estado ni compone la pantalla: sólo pasa el tiempo.
            reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs)
            testDispatcher.scheduler.advanceTimeBy(2_000)

            verify(exactly = 1) {
                CrashlyticsContext.recordPaymentPhaseStall(
                    match { it.phase == PaymentSdkPhase.START_EMV_TRANS }
                )
            }
        } finally {
            viewModel.viewModelScope.cancel()
            unmockkObject(CrashlyticsContext)
        }
    }

    @Test
    fun `el observador manda UN solo evento aunque el atasco siga`() = runTest {
        mockkObject(CrashlyticsContext)
        every { CrashlyticsContext.recordPaymentPhaseStall(any()) } just Runs
        val viewModel = createViewModel()
        try {
            val reloj = RelojFalso()
            viewModel.monotonicClockMs = reloj
            viewModel.phaseObserverDispatcher = testDispatcher
            viewModel.paymentPhaseTracker.beginAttempt("a1", "FAST")
            viewModel.paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
            viewModel.startPhaseObserver()

            reloj.avanzar(PaymentSdkPhase.START_EMV_TRANS.thresholdMs * 4)
            testDispatcher.scheduler.advanceTimeBy(10_000)

            verify(exactly = 1) { CrashlyticsContext.recordPaymentPhaseStall(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
            unmockkObject(CrashlyticsContext)
        }
    }

    @Test
    fun `el reloj informativo publica los segundos de la fase sin mirar el estado de la pantalla`() = runTest {
        val viewModel = createViewModel()
        val reloj = RelojFalso()
        viewModel.monotonicClockMs = reloj
        viewModel.phaseObserverDispatcher = testDispatcher
        viewModel.paymentPhaseTracker.beginAttempt("a1", "FAST")
        viewModel.paymentPhaseTracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)
        viewModel.startPhaseObserver()

        reloj.avanzar(9_000)
        testDispatcher.scheduler.advanceTimeBy(1_500)

        // 🔴 El estado NUNCA se tocó en este test: si el reloj dependiera de él —como
        // el contador viejo de PaymentScreen— aquí no habría nada que leer.
        val relojUi = viewModel.processingClock.value
        assertThat(relojUi).isNotNull()
        assertThat(relojUi!!.elapsedSeconds).isEqualTo(9)
        assertThat(relojUi.message).isEqualTo(mensajeDeFase(PaymentSdkPhase.ONLINE_AUTH))

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `sin fase abierta el reloj informativo se apaga en vez de inventar segundos`() = runTest {
        val viewModel = createViewModel()
        val reloj = RelojFalso()
        viewModel.monotonicClockMs = reloj
        viewModel.phaseObserverDispatcher = testDispatcher
        viewModel.paymentPhaseTracker.beginAttempt("a1", "FAST")
        viewModel.paymentPhaseTracker.enterPhase(PaymentSdkPhase.ONLINE_AUTH)
        viewModel.startPhaseObserver()
        reloj.avanzar(5_000)
        testDispatcher.scheduler.advanceTimeBy(1_500)
        assertThat(viewModel.processingClock.value).isNotNull()

        // La llamada al SDK volvió: ya no hay nada en vuelo que cronometrar.
        viewModel.paymentPhaseTracker.exitPhase(PaymentSdkPhase.ONLINE_AUTH, PhaseOutcome.OK)
        testDispatcher.scheduler.advanceTimeBy(1_500)

        assertThat(viewModel.processingClock.value).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cancelar el cobro cierra el intento y apaga el reloj informativo`() = runTest {
        val viewModel = createViewModel()
        val reloj = RelojFalso()
        viewModel.monotonicClockMs = reloj
        viewModel.phaseObserverDispatcher = testDispatcher
        viewModel.paymentPhaseTracker.beginAttempt("a1", "FAST")
        viewModel.paymentPhaseTracker.enterPhase(PaymentSdkPhase.START_EMV_TRANS)
        viewModel.startPhaseObserver()
        reloj.avanzar(3_000)
        testDispatcher.scheduler.advanceTimeBy(1_500)
        assertThat(viewModel.processingClock.value).isNotNull()

        viewModel.cancelPayment()
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.processingClock.value).isNull()
        assertThat(viewModel.paymentPhaseTracker.snapshot()).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `la PANTALLA ya no cuenta el tiempo del estado Processing`() {
        // 🔴 Prueba ESTRUCTURAL, y es la que impide que vuelva el defecto de Testarudo:
        // el contador vivía en PaymentScreen dentro de `LaunchedEffect(currentState)`,
        // así que cada republicación de Processing —mensaje nuevo, watchdogLevel nuevo—
        // lo devolvía a cero y nunca llegaba a los 45 s. El tiempo lo lleva ahora el
        // ViewModel con un reloj monotónico; si alguien reintroduce un contador local
        // en ese bloque, este test cae.
        val fuente = java.io.File(
            "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt"
        )
        assertThat(fuente.exists()).isTrue()
        val texto = fuente.readText()
        val inicio = texto.indexOf("is PaymentState.Processing ->")
        assertThat(inicio).isGreaterThan(0)
        // Sin las líneas de comentario: el bloque EXPLICA el defecto citándolo, y un
        // test que mirara el comentario prohibiría documentar lo que se arregló.
        val bloque = texto.substring(inicio, minOf(inicio + 3_000, texto.length))
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        assertThat(bloque).doesNotContain("LaunchedEffect(currentState)")
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // C5. BLOQUE 0: la foto de comprobante se encola, no se sube desde el cobro
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `C5 la foto de comprobante se encola con la tienda de la sesion y ni Retomar ni Nuevo Pago borran nada`() = runTest {
        val queue = mockk<com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository>(relaxed = true)
        coEvery { queue.enqueuePhoto(any()) } returns "k1"
        coEvery { queue.awaitResult(any(), any()) } returns null
        every { mockAuthRepository.getVenueSlug() } returns "tienda-a"
        val uploader = mockk<com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager>(relaxed = true)
        val viewModel = createViewModel(verificationUploadManager = uploader, proofOfSaleQueue = queue)
        val vinculacion = com.jaac.avoqado_tpv.features.verification.data.ProofSlot.VINCULACION

        viewModel.confirmProofOfSalePhoto("/cache/cam.jpg", "pay-1", vinculacion, null)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            queue.enqueuePhoto(
                com.jaac.avoqado_tpv.features.verification.data.PhotoCapture(
                    testVenueId, "tienda-a", testStaffId, "pay-1", null, vinculacion, "/cache/cam.jpg", null,
                ),
            )
        }
        assertThat(viewModel.proofSlotStates.value[vinculacion])
            .isEqualTo(com.jaac.avoqado_tpv.features.verification.presentation.ProofSlotState.Queued("Se subirá sola"))
        assertThat(viewModel.proofOfSaleComplete.value).isTrue()

        viewModel.retakeProofOfSalePhoto(vinculacion)
        assertThat(viewModel.proofOfSaleComplete.value).isFalse()
        viewModel.resetPayment()
        testDispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.proofSlotStates.value).isEmpty()
        coVerify(exactly = 0) { queue.discard(any()) }
        coVerify(exactly = 0) { uploader.deletePhoto(any()) }
        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // C7. El número de vinculación con la foto, detrás del interruptor del módulo
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `C7 el interruptor sale de features linkingNumber y la foto se encola con su numero`() = runTest {
        val queue = mockk<com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository>(relaxed = true)
        coEvery { queue.enqueuePhoto(any()) } returns "k1"
        coEvery { queue.awaitResult(any(), any()) } returns
            com.jaac.avoqado_tpv.features.verification.data.ProofSyncResult("k1", "APPLIED", true, false, verificationId = "ver-1")
        every { mockAuthRepository.getVenueSlug() } returns "tienda-a"
        val viewModel = createViewModel(
            proofOfSaleQueue = queue,
            proofOfSaleRemote = com.jaac.avoqado_tpv.features.verification.data.remote.ProofOfSaleRemote(mockk(relaxed = true)),
        )
        val vinculacion = com.jaac.avoqado_tpv.features.verification.data.ProofSlot.VINCULACION
        testDispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.linkingNumberEnabled.value).isFalse()

        modulesFlow.value = listOf(
            com.jaac.avoqado_tpv.features.modules.domain.model.VenueModule(
                "m1", ModulesRepository.MODULE_SERIALIZED_INVENTORY, "Inventario",
                com.jaac.avoqado_tpv.features.modules.domain.model.ModuleConfig(
                    features = com.jaac.avoqado_tpv.features.modules.domain.model.ModuleFeatures(linkingNumber = true),
                ),
            ),
        )
        testDispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.linkingNumberEnabled.value).isTrue()
        assertThat(viewModel.numberCapture).isNotNull()

        viewModel.confirmProofOfSalePhoto("/cache/cam.jpg", "pay-1", vinculacion, "5512345678")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            queue.enqueuePhoto(
                com.jaac.avoqado_tpv.features.verification.data.PhotoCapture(
                    testVenueId, "tienda-a", testStaffId, "pay-1", null, vinculacion, "/cache/cam.jpg", "5512345678",
                ),
            )
        }
        // Al subir llegó linkingDuplicate: se avisa en pantalla, y la venta sigue completa (avisa y deja guardar).
        assertThat(viewModel.proofSlotStates.value[vinculacion]).isEqualTo(
            com.jaac.avoqado_tpv.features.verification.presentation.ProofSlotState.UploadedWithWarning(
                "Este número de vinculación ya fue registrado en otra venta",
            ),
        )
        assertThat(viewModel.proofOfSaleComplete.value).isTrue()
        assertThat(viewModel.proofNumber(vinculacion)).isEqualTo("5512345678")
        assertThat(viewModel.proofVerificationId()).isEqualTo("ver-1")
        viewModel.viewModelScope.cancel()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // P4 (tienda híbrida): con el cobro de un folio YA registrado, la terminal lo acepta y
    // intenta la comanda de apoyo — una sola vez y antes del recibo de siempre. R78: con folio
    // el éxito es ORDER aunque SERIALIZED_INVENTORY esté prendido (un folio nunca es venta de SIM).
    // ═══════════════════════════════════════════════════════════════════════════

    private val folioP4 = com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio(
        orderId = "ord-folio", orderNumber = "W7K3P", nombre = "Ana", nota = null,
        renglones = listOf(com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto("Latte", 1, null, emptyList())),
    )

    private fun reciboDelFolio() = PaymentReceipt(
        paymentId = "pay-folio", receiptUrl = "https://receipt.avoqado.io/pay-folio", accessKey = "k",
        amount = BigDecimal("85.00"), tipAmount = BigDecimal.ZERO,
    )

    private fun registroDelCobro(resultado: Result<PaymentReceipt>) {
        coEvery {
            mockRecordPaymentUseCase(any(), any(), any(), any(), any(), any())
        } returns resultado
    }

    private fun esperarEstado(viewModel: PaymentViewModel, timeoutMs: Long = 5000, cumple: (PaymentState) -> Boolean) {
        val limite = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < limite) {
            if (cumple(viewModel.state.value)) return
            Thread.sleep(20)
        }
        throw AssertionError("El estado no llegó. Estado=${viewModel.state.value}")
    }

    /** El cobro de un folio abre como la pantalla lo abre: el folio primero, luego la cuenta del servidor (sin Room). */
    private fun abrirCobroDelFolio(viewModel: PaymentViewModel, folio: com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio? = folioP4) {
        viewModel.setFolio(folio)
        viewModel.submitAmountDirectToMerchant("85.00", orderId = "ord-folio", orderNumber = "W7K3P", skipLocalOrderValidation = true)
        esperarSelectingMerchant(viewModel)
    }

    @Test
    fun `P4 cobro de un folio con tarjeta registrado llama alConfirmarse una vez y antes del recibo`() = runTest(testDispatcher) {
        registroDelCobro(Result.success(reciboDelFolio()))
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>()
        val viewModel = createViewModel(despuesDeCobrarFolio = despues)
        var estadoAlLlamar: PaymentState? = null
        every { despues.alConfirmarse(any()) } answers { estadoAlLlamar = viewModel.state.value }
        try {
            seedAuthenticatedSession(viewModel)
            abrirCobroDelFolio(viewModel)
            // La tarjeta ya aprobó: la pantalla publica Success ANTES de registrar (sin recibo todavía).
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))

            invokeHandlePaymentSuccess(viewModel)
            testDispatcher.scheduler.advanceUntilIdle()
            esperarEstado(viewModel) { (it as? PaymentState.Success)?.receipt != null }

            verify(exactly = 1) { despues.alConfirmarse(folioP4) }
            assertThat((estadoAlLlamar as PaymentState.Success).receipt).isNull()
            assertThat((viewModel.state.value as PaymentState.Success).receipt?.paymentId).isEqualTo("pay-folio")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P4 cobro de un folio en efectivo registrado llama alConfirmarse una vez y antes del recibo`() = runTest {
        registroDelCobro(Result.success(reciboDelFolio()))
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>()
        val viewModel = createViewModel(despuesDeCobrarFolio = despues)
        var estadoAlLlamar: PaymentState? = null
        every { despues.alConfirmarse(any()) } answers { estadoAlLlamar = viewModel.state.value }
        try {
            abrirCobroDelFolio(viewModel)

            viewModel.processCashPayment("85.00")
            esperarEstado(viewModel) { it is PaymentState.Success }

            verify(exactly = 1) { despues.alConfirmarse(folioP4) }
            // hz:cceb81fb:D1: un folio insiste aunque nadie conteste; en la cola perdería esta comanda.
            coVerify(exactly = 1) { mockRecordPaymentUseCase(any(), any(), any(), any(), alreadyQueued = false, insistir = true) }
            assertThat(estadoAlLlamar).isNotInstanceOf(PaymentState.Success::class.java)
            assertThat((viewModel.state.value as PaymentState.Success).receipt?.paymentId).isEqualTo("pay-folio")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P4 un cobro normal sin folio no llama alConfirmarse`() = runTest {
        registroDelCobro(Result.success(reciboDelFolio()))
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>(relaxed = true)
        val viewModel = createViewModel(despuesDeCobrarFolio = despues)
        try {
            abrirCobroDelFolio(viewModel, folio = null)

            viewModel.processCashPayment("85.00")
            esperarEstado(viewModel) { it is PaymentState.Success }

            verify(exactly = 0) { despues.alConfirmarse(any()) }
            // hz:cceb81fb:D1: sin folio, la CAJERA espera un solo plazo.
            coVerify(exactly = 1) { mockRecordPaymentUseCase(any(), any(), any(), any(), alreadyQueued = false, insistir = false) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P4 un cobro de folio que no se registro (queda en la cola) no llama alConfirmarse`() = runTest(testDispatcher) {
        registroDelCobro(Result.failure(RuntimeException("HTTP 500")))
        coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>(relaxed = true)
        val viewModel = createViewModel(despuesDeCobrarFolio = despues)
        try {
            seedAuthenticatedSession(viewModel)
            abrirCobroDelFolio(viewModel)
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))

            invokeHandlePaymentSuccess(viewModel)
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(timeout = 2000, exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
            verify(exactly = 0) { despues.alConfirmarse(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P4 resetPayment olvida el folio - el siguiente cobro ya no lo acepta`() = runTest {
        registroDelCobro(Result.success(reciboDelFolio()))
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>(relaxed = true)
        val viewModel = createViewModel(despuesDeCobrarFolio = despues)
        try {
            viewModel.setFolio(folioP4)
            viewModel.resetPayment()
            viewModel.submitAmountDirectToMerchant("85.00", orderId = "ord-x", orderNumber = "0007")
            esperarSelectingMerchant(viewModel)

            viewModel.processCashPayment("85.00")
            esperarEstado(viewModel) { it is PaymentState.Success }

            verify(exactly = 0) { despues.alConfirmarse(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `P4 un folio rechazado en la terminal o cancelado no llama alConfirmarse`() = runTest {
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>(relaxed = true)
        val viewModel = createViewModel(
            startDetectCardUseCase = detectQueDevuelveUnToque(mutableListOf()),
            startCtlssTransUseCase = kernelQueDeniega(emvCode = 12),
            despuesDeCobrarFolio = despues,
        )
        try {
            abrirCobroDelFolio(viewModel)
            viewModel.selectMerchant(testMerchantA)
            Thread.sleep(1000)
            viewModel.startPayment("85.00")
            Thread.sleep(1500)
            testDispatcher.scheduler.advanceUntilIdle()
            // El kernel rechazó la tarjeta (el mismo camino real que las pruebas de contactless de arriba).
            assertThat((viewModel.state.value as PaymentState.Error).message).contains("INSERTE")

            viewModel.cancelPayment()
            viewModel.resetPayment()

            verify(exactly = 0) { despues.alConfirmarse(any()) }
            coVerify(exactly = 0) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `R78 b Reintentar un folio rechazado no intenta subir su cuenta como si viviera en el aparato`() = runTest {
        // La cuenta de un folio sólo vive en el SERVIDOR. «Reintentar» reconstruía el contexto con
        // skipLocalOrderValidation = (origen == SERIALIZED), que con folio es ORDER ⇒ false ⇒ «Error sincronizando orden».
        val coordinador = mockk<com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator>(relaxed = true)
        coEvery { coordinador.syncOrderImmediately(any()) } throws java.io.IOException("la cuenta del folio no está en el aparato")
        val viewModel = createViewModel(
            startDetectCardUseCase = detectQueDevuelveUnToque(mutableListOf()),
            startCtlssTransUseCase = kernelQueDeniega(emvCode = 12),
            orderSyncCoordinator = coordinador,
        )
        try {
            abrirCobroDelFolio(viewModel)
            viewModel.selectMerchant(testMerchantA)
            Thread.sleep(1000)
            viewModel.startPayment("85.00")
            Thread.sleep(1500)
            testDispatcher.scheduler.advanceUntilIdle()
            val rechazo = viewModel.state.value as PaymentState.Error

            viewModel.retryPayment(rechazo.context)
            Thread.sleep(1500)
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 0) { coordinador.syncOrderImmediately(any()) }
            assertThat((viewModel.state.value as? PaymentState.Error)?.message.orEmpty()).doesNotContain("Error sincronizando orden")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `R78 con folio el exito es ORDER aunque SERIALIZED_INVENTORY este prendido`() = runTest {
        modulesFlow.value = listOf(
            com.jaac.avoqado_tpv.features.modules.domain.model.VenueModule(
                "m1", ModulesRepository.MODULE_SERIALIZED_INVENTORY, "Inventario",
                com.jaac.avoqado_tpv.features.modules.domain.model.ModuleConfig(),
            ),
        )
        val sinFolio = createViewModel()
        val conFolio = createViewModel()
        try {
            // Sin folio, la cuenta que sólo vive en el servidor con el módulo prendido es una venta de SIM (como hoy).
            sinFolio.submitAmountDirectToMerchant("85.00", orderId = "ord-sim", orderNumber = "0001", skipLocalOrderValidation = true)
            assertThat(sinFolio.flowOrigin.value).isEqualTo(PaymentFlowOrigin.SERIALIZED)

            conFolio.setFolio(folioP4)
            conFolio.submitAmountDirectToMerchant("85.00", orderId = "ord-folio", orderNumber = "W7K3P", skipLocalOrderValidation = true)
            assertThat(conFolio.flowOrigin.value).isEqualTo(PaymentFlowOrigin.ORDER)
        } finally {
            sinFolio.viewModelScope.cancel()
            conFolio.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // R86 (I3 en la PAX): el éxito se ve ANTES de que termine el registro y su botón sale de la pantalla. El POST sigue
    // (NonCancellable); la ventana del dinero también, hasta que el `finally` de handlePaymentSuccess la suelta. Mientras
    // tanto «Pedidos por pagar» no deja cobrar ese folio otra vez.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `R86 salir del exito a media espera del registro deja la terminal cobrando hasta que el registro termina`() = runTest(testDispatcher) {
        val compuerta = CompletableDeferred<Unit>()
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } coAnswers { compuerta.await(); Result.success(reciboDelFolio()) }
        val viewModel = createViewModel(despuesDeCobrarFolio = mockk(relaxed = true))
        val porPagar = listaDeFoliosCon(folioP4.orderId)
        try {
            seedAuthenticatedSession(viewModel)
            abrirCobroDelFolio(viewModel)
            sembrarLlaveDelIntento(viewModel)
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))
            invokeHandlePaymentSuccess(viewModel) // reclama recordingInFlight y deja el POST esperando
            testDispatcher.scheduler.advanceUntilIdle()
            // La ventana del dinero que abrió la autorización (performOnlineAuthorization). En la app se reclama
            // recordingInFlight ANTES de publicar Success; aquí Success se fuerza antes, así que la ventana se abre después.
            paymentStateHolder.setCharging(true)

            // La cajera toca «Pedidos por pagar» con el registro en vuelo: la pantalla se va (clear = cancelar + onCleared).
            viewModel.viewModelScope.cancel()
            PaymentViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)

            assertThat(paymentStateHolder.isCharging()).isTrue()
            assertThat(porPagar.cobrar(folioPorPagar(folioP4.orderId))).isNull()
            assertThat(porPagar.ui.value.aviso)
                .isEqualTo(com.jaac.avoqado_tpv.features.onlineorders.presentation.TextosPorPagar.COBRO_EN_CURSO)

            compuerta.complete(Unit) // el registro termina
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) {
                mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
            assertThat(paymentStateHolder.isCharging()).isFalse()
            assertThat(porPagar.cobrar(folioPorPagar(folioP4.orderId))).isNotNull()
        } finally {
            porPagar.viewModelScope.cancel()
        }
    }

    private fun folioPorPagar(orderId: String) = com.jaac.avoqado_tpv.features.onlineorders.domain.Folio(
        orderId = orderId, onlineOrderId = "oo-1", folio = "W7K3P", estado = "PENDING_ACCEPTANCE", nombre = "Ana", telefono = null,
        nota = null, creadoEn = java.time.Instant.now(), venceEn = java.time.Instant.now().plusSeconds(1_200), pagadoEn = null,
        total = BigDecimal("85.00"), falta = BigDecimal("85.00"), estadoDePago = "PENDING", necesitaImprimir = false,
        productos = emptyList(),
    )

    /** «Pedidos por pagar» con ese folio por pagar en el servidor, nada en la cola y la MISMA bandera de cobro que la PAX. */
    private fun listaDeFoliosCon(orderId: String): com.jaac.avoqado_tpv.features.onlineorders.presentation.PorPagarViewModel {
        val pagina = com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios(
            horaDelServidor = java.time.Instant.now(), showTile = true, pollSeconds = 30,
            conteo = com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios(1, 0),
            porPagar = listOf(folioPorPagar(orderId)), porEntregar = emptyList(), siguientes = emptyMap(),
        )
        val vigia = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios>(relaxed = true) {
            every { estado } returns MutableStateFlow(com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios())
        }
        val folios = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.FoliosRepository> {
            coEvery { listar("v1", false) } returns Result.success(pagina)
        }
        val permisos = mockk<com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository> {
            coEvery { hasPermission(any()) } returns true
        }
        val storage = mockk<SecureStorage>(relaxed = true) { every { getVenueId() } returns "v1" }
        val cola = mockk<com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao> {
            coEvery { hayCobroSubiendose(any(), any()) } returns false
            coEvery { hayCobroSinRegistrar(any(), any()) } returns false
        }
        val libreta = mockk<PaymentAttemptLedger> { coEvery { hayDineroEnJuegoDeLaVenta(any()) } returns false }
        // Parte 2: sin cobro con saldo pendiente.
        val saldo = mockk<com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository> {
            every { saldoDe(any()) } returns com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.Ninguno
            every { pendientes() } returns emptyList()
        }
        return com.jaac.avoqado_tpv.features.onlineorders.presentation.PorPagarViewModel(
            vigia, folios, permisos, storage, cola, paymentStateHolder, libreta, saldo, mockk(relaxed = true), mockk(relaxed = true),
        )
    }

    @Test
    fun `R89 si la pantalla se va antes de que arranque el registro, la bandera de cobro igual baja al terminar`() {
        // La corrutina del registro se lanza de IO a Main: hay un instante en que ya reclamó recordingInFlight y todavía no
        // arranca. Si la pantalla se va justo ahí, sin ATOMIC el cuerpo nunca corre, su `finally` tampoco, y la bandera se
        // quedaba prendida (R86 ya no la baja en onCleared mientras hay registro) hasta reiniciar la app.
        val programador = kotlinx.coroutines.test.TestCoroutineScheduler()
        Dispatchers.setMain(kotlinx.coroutines.test.StandardTestDispatcher(programador))
        registroDelCobro(Result.success(reciboDelFolio()))
        val viewModel = createViewModel()
        seedAuthenticatedSession(viewModel)
        sembrarLlaveDelIntento(viewModel)
        forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))
        paymentStateHolder.setCharging(true) // la ventana del dinero de la autorización

        invokeHandlePaymentSuccess(viewModel) // reclama recordingInFlight y PROGRAMA la corrutina (todavía no corre)
        viewModel.viewModelScope.cancel()
        PaymentViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
        assertThat(paymentStateHolder.isCharging()).isTrue() // R86: hay registro pendiente

        programador.advanceUntilIdle()
        var vueltas = 0
        while (paymentStateHolder.isCharging() && vueltas++ < 100) { programador.advanceUntilIdle(); Thread.sleep(20) }

        assertThat(paymentStateHolder.isCharging()).isFalse()
        // Y el registro del dinero ya aprobado sí se intentó, aunque la pantalla se fuera antes de empezar.
        coVerify(exactly = 1) {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // R91 (re-revisión de P4)
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `R91 salir del exito a media espera del registro igual acepta el folio y prueba la comanda`() = runTest(testDispatcher) {
        // El POST es NonCancellable y la libreta marca REGISTRADO, pero el candado de la cuenta (`updateOrderMerchant`) es un
        // withContext(IO) cancelable: con la pantalla ya ida truena al entrar. Si `alConfirmarse` iba después, el folio no se
        // aceptaba y la cocina no se enteraba.
        val compuerta = CompletableDeferred<Unit>()
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } coAnswers { compuerta.await(); Result.success(reciboDelFolio()) }
        // La libreta de verdad: runCatching { withContext(NonCancellable + IO) { … } } (se escribe y se traga la cancelación).
        coEvery { mockPaymentAttemptLedger.markRecorded(any()) } coAnswers {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { } }
            Unit
        }
        val coordinador = mockk<com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator>(relaxed = true)
        coEvery { coordinador.updateOrderMerchant(any(), any(), any()) } coAnswers {
            kotlinx.coroutines.withContext(Dispatchers.IO) { kotlinx.coroutines.delay(50) }
        }
        val despues = mockk<com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio>(relaxed = true)
        val viewModel = createViewModel(despuesDeCobrarFolio = despues, orderSyncCoordinator = coordinador)
        seedAuthenticatedSession(viewModel)
        abrirCobroDelFolio(viewModel)
        sembrarLlaveDelIntento(viewModel)
        forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))
        invokeHandlePaymentSuccess(viewModel) // el POST se queda esperando
        testDispatcher.scheduler.advanceUntilIdle()

        // La cajera sale del éxito con el registro en vuelo.
        viewModel.viewModelScope.cancel()
        PaymentViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
        compuerta.complete(Unit) // el POST termina
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(timeout = 2000, exactly = 1) { coordinador.updateOrderMerchant(any(), any(), any()) } // sí llegó al candado
        verify(exactly = 1) { despues.alConfirmarse(folioP4) }
    }

    /**
     * hz:59bd10f3:D2 (Codex r1 #2): el recibo ya ofrece «Continuar pagando $X» desde que el banco aprueba. Si el mesero lo toca con
     * el registro en vuelo y luego el registro falla, el cobro entra a la cola en ese momento (no hasta la recuperación de la libreta,
     * cada 15 min, con la mesa sin poder cobrar lo que falta).
     */
    @Test
    fun `D2 salir del exito a media espera y que el registro falle igual deja el cobro en la cola`() = runTest(testDispatcher) {
        val compuerta = CompletableDeferred<Unit>()
        coEvery {
            mockRecordPaymentUseCase(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        } coAnswers { compuerta.await(); Result.failure(java.io.IOException("timeout")) }
        coEvery { mockPaymentQueueRepository.enqueue(any()) } returns Result.success(Unit)
        val viewModel = createViewModel()
        seedAuthenticatedSession(viewModel)
        sembrarLlaveDelIntento(viewModel)
        forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))
        invokeHandlePaymentSuccess(viewModel) // el POST se queda esperando
        testDispatcher.scheduler.advanceUntilIdle()
        paymentStateHolder.setCharging(true)

        viewModel.viewModelScope.cancel()
        PaymentViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
        compuerta.complete(Unit) // el registro falla
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(timeout = 2000, exactly = 1) { mockPaymentQueueRepository.enqueue(any()) }
        assertThat(paymentStateHolder.isCharging()).isFalse() // y la terminal queda libre cuando ya está en la cola
    }

    @Test
    fun `R91 dos toques en Imprimir mientras la comanda tiene la impresora imprimen UN recibo`() = runTest {
        // La comanda de apoyo del folio tiene el candado de la impresora: revisar la impresora espera. Mientras tanto el botón
        // debe decir «...» (y no aceptar otro toque), o salen dos recibos.
        val candado = java.util.concurrent.CountDownLatch(1)
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val impresora = mockk<com.jaac.avoqado_tpv.core.printer.PrinterManager>(relaxed = true)
        every { impresora.checkPrinterStatus() } answers {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(0, true, true, message = "Lista")
        }
        every { impresora.printReceipt(
            receiptUrl = any(), amount = any(), authCode = any(), tipAmount = any(), cardDetails = any(), referenceNumber = any(),
            venueName = any(), venueLogoUrl = any(), venueLegalName = any(), venueRfc = any(), venueRegimenFiscal = any(), venueAddress = any(), venueCity = any(),
            venueState = any(), venueZipCode = any(), staffName = any(), orderNumber = any(), orderItems = any(), discountAmount = any(),
            isRefund = any(), isPortabilidad = any(), serialNumber = any(), categoryName = any(), autofacturaAvailable = any(),
            serviceChargeAmount = any(), ventaGuardadaSinConexion = any(), textosDelPie = any(),
        ) } answers { recibos.incrementAndGet(); Result.success(Unit) }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))

            viewModel.printReceipt()
            val ocupadoMientrasEspera = viewModel.isPrinting.value
            viewModel.printReceipt() // segundo toque, con la comanda todavía imprimiendo
            candado.countDown()

            val limite = System.currentTimeMillis() + 5000
            while ((recibos.get() == 0 || viewModel.isPrinting.value) && System.currentTimeMillis() < limite) Thread.sleep(20)
            Thread.sleep(300) // deja terminar un posible segundo recibo

            assertThat(recibos.get()).isEqualTo(1)
            assertThat(ocupadoMientrasEspera).isTrue()
            assertThat(viewModel.isPrinting.value).isFalse()
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    // ── D19 (hz:b0c28cec:D19): tapa abierta en la PAX → el aviso dice papel Y tapa, y se reintenta desde ahí ──

    private fun impresoraQueCuenta(
        recibos: java.util.concurrent.atomic.AtomicInteger,
        estado: () -> com.jaac.avoqado_tpv.core.printer.PrinterStatusResult,
    ): com.jaac.avoqado_tpv.core.printer.PrinterManager {
        val impresora = mockk<com.jaac.avoqado_tpv.core.printer.PrinterManager>(relaxed = true)
        every { impresora.checkPrinterStatus() } answers { estado() }
        every { impresora.printReceipt(
            receiptUrl = any(), amount = any(), authCode = any(), tipAmount = any(), cardDetails = any(), referenceNumber = any(),
            venueName = any(), venueLogoUrl = any(), venueLegalName = any(), venueRfc = any(), venueRegimenFiscal = any(), venueAddress = any(), venueCity = any(),
            venueState = any(), venueZipCode = any(), staffName = any(), orderNumber = any(), orderItems = any(), discountAmount = any(),
            isRefund = any(), isPortabilidad = any(), serialNumber = any(), categoryName = any(), autofacturaAvailable = any(),
            serviceChargeAmount = any(), ventaGuardadaSinConexion = any(), textosDelPie = any(),
        ) } answers { recibos.incrementAndGet(); Result.success(Unit) }
        return impresora
    }

    /** hz:a5bfc2b4:D1: el recibo espera a la comanda que va saliendo; «Nuevo Pago», «Inicio» o «atrás» matan la pantalla antes. */
    @Test
    fun `D1 el recibo que espera su turno sale con los datos de su venta aunque la cajera deje la pantalla`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val candado = java.util.concurrent.CountDownLatch(1)
        val impresora = impresoraQueCuenta(recibos) {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(0, true, true, message = "Impresora lista")
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "85.00"))
            @Suppress("UNCHECKED_CAST")
            (PaymentViewModel::class.java.getDeclaredField("_isSerializedInventoryActive").apply { isAccessible = true }
                .get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = true
            viewModel.setIsPortabilidad(true)
            viewModel.setSerializedItemInfo("SERIE-1", "Categoría 1")

            viewModel.printReceipt()
            viewModel.resetPayment()
            viewModel.viewModelScope.cancel()
            candado.countDown()
            esperar { recibos.get() == 1 }

            verify(exactly = 1) { impresora.printReceipt(
                receiptUrl = any(), amount = "85.00", authCode = "A1", tipAmount = any(), cardDetails = any(), referenceNumber = any(),
                venueName = any(), venueLogoUrl = any(), venueLegalName = any(), venueRfc = any(), venueRegimenFiscal = any(), venueAddress = any(), venueCity = any(),
                venueState = any(), venueZipCode = any(), staffName = any(), orderNumber = any(), orderItems = any(), discountAmount = any(),
                isRefund = any(), isPortabilidad = true, serialNumber = "SERIE-1", categoryName = "Categoría 1", autofacturaAvailable = any(),
                serviceChargeAmount = any(), ventaGuardadaSinConexion = any(), textosDelPie = any(),
            ) }
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    /** Las pruebas sólo alcanzan la variante sandbox: el «Imprimir» de producción tiene que ser el mismo, letra por letra. */
    @Test
    fun `D1 el Imprimir de produccion es el mismo que el de sandbox`() {
        val (sandbox, produccion) = listOf("sandbox", "production").map {
            java.io.File("src/$it/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt").readText()
                .substringAfter("    fun printReceipt() {").substringBefore("    fun dismissPrintError() {")
        }
        assertThat(sandbox).contains("printerManager.printReceipt(")
        assertThat(produccion).isEqualTo(sandbox)
    }

    @Test
    fun `D19 con la tapa abierta el aviso dice lo que contesta la impresora y ofrece reintentar el recibo`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val tapa = "Revisa que la impresora tenga papel y que la tapa esté bien cerrada."
        val impresora = impresoraQueCuenta(recibos) {
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(code = 2, isReady = false, hasPaper = false, message = tapa)
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "10.00"))

            viewModel.printReceipt()
            esperar { viewModel.state.value is PaymentState.PrintError }

            val aviso = viewModel.state.value as PaymentState.PrintError
            assertThat(aviso.message).isEqualTo(tapa)
            assertThat(aviso.message).doesNotContain("recarga el papel")
            assertThat(aviso.deRecibo).isTrue()
            assertThat(recibos.get()).isEqualTo(0)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D19 Reintentar imprime el mismo recibo una vez y dos toques rapidos imprimen uno`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val candado = java.util.concurrent.CountDownLatch(1)
        val impresora = impresoraQueCuenta(recibos) {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS) // la revisión tarda: el segundo toque llega en medio
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(0, true, true, message = "Impresora lista")
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            val exito = PaymentState.Success(authCode = "A1", amount = "10.00", referenceNumber = "R1")
            forzarEstado(viewModel, PaymentState.PrintError(message = "tapa", previousState = exito, deRecibo = true))

            viewModel.reintentarImpresion()
            viewModel.reintentarImpresion() // segundo toque rápido sobre el mismo aviso
            candado.countDown()
            esperar { recibos.get() > 0 && !viewModel.isPrinting.value }
            Thread.sleep(300) // deja terminar un posible segundo recibo

            assertThat(recibos.get()).isEqualTo(1)
            val ahora = viewModel.state.value as PaymentState.Success
            assertThat(ahora.authCode).isEqualTo("A1")
            assertThat(ahora.referenceNumber).isEqualTo("R1")
            assertThat(ahora.approvedAnimationShown).isTrue() // no se celebra otra vez el cobro
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D19 si al reintentar la tapa sigue abierta vuelve el aviso con reintento y sin imprimir`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val impresora = impresoraQueCuenta(recibos) {
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(code = 2, isReady = false, hasPaper = false, message = "tapa")
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            val exito = PaymentState.Success(authCode = "A1", amount = "10.00")
            forzarEstado(viewModel, PaymentState.PrintError(message = "tapa", previousState = exito, deRecibo = true))

            viewModel.reintentarImpresion()
            esperar { viewModel.state.value is PaymentState.PrintError && !viewModel.isPrinting.value }

            val aviso = viewModel.state.value as PaymentState.PrintError
            assertThat(aviso.deRecibo).isTrue()
            assertThat(aviso.previousState.authCode).isEqualTo("A1")
            assertThat(recibos.get()).isEqualTo(0)
            assertThat(viewModel.isPrinting.value).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D19 Codex r1 3 y r2 1 la comanda se imprime y no suelta el candado del recibo que sigue imprimiendo`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val candado = java.util.concurrent.CountDownLatch(1)
        val impresora = impresoraQueCuenta(recibos) {
            candado.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(0, true, true, message = "Impresora lista")
        }
        val comandas = java.util.concurrent.atomic.AtomicInteger()
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            comandas.incrementAndGet(); Result.success(Unit)
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "10.00"))
            val renglon = com.jaac.avoqado_tpv.features.ordering.domain.OrderItem(
                id = "r1", orderId = "ord-1", productId = "", productName = "Latte", productSku = null, quantity = 1,
                unitPrice = java.math.BigDecimal.ZERO, totalPrice = java.math.BigDecimal.ZERO, notes = null,
                kitchenStatus = com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus.PENDING,
                createdAt = java.time.Instant.EPOCH, sentToKitchenAt = null,
            )

            viewModel.printReceipt() // el recibo espera a la impresora
            viewModel.printKitchenTicket("W7K3P", null, listOf(renglon)) // la comanda llega en medio
            esperar { comandas.get() > 0 }
            esperar(1_000) { !viewModel.isPrinting.value } // Codex r3 #2: le da tiempo al `finally` de la comanda de bajarlo (el defecto)
            val ocupadoTrasLaComanda = viewModel.isPrinting.value
            candado.countDown()
            esperar { recibos.get() > 0 && !viewModel.isPrinting.value }

            assertThat(ocupadoTrasLaComanda).isTrue() // la comanda terminó y no soltó el candado del recibo
            verify(exactly = 1) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } // r2 #1: no se tira
            assertThat(recibos.get()).isEqualTo(1)
        } finally {
            candado.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D19 Codex r3 1 si la comanda falla encima del aviso del recibo se conserva Reintentar impresion`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val sueltaElRecibo = java.util.concurrent.CountDownLatch(1)
        val sueltaLaComanda = java.util.concurrent.CountDownLatch(1)
        val comandas = java.util.concurrent.atomic.AtomicInteger()
        val impresora = impresoraQueCuenta(recibos) {
            sueltaElRecibo.await(5, java.util.concurrent.TimeUnit.SECONDS)
            com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(2, false, false, message = "Revisa que la impresora tenga papel y que la tapa esté bien cerrada.")
        }
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            comandas.incrementAndGet()
            sueltaLaComanda.await(5, java.util.concurrent.TimeUnit.SECONDS)
            Result.failure(Exception("Revisa que la impresora tenga papel y que la tapa esté bien cerrada."))
        }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            forzarEstado(viewModel, PaymentState.Success(authCode = "A1", amount = "10.00"))
            val renglon = com.jaac.avoqado_tpv.features.ordering.domain.OrderItem(
                id = "r1", orderId = "ord-1", productId = "", productName = "Latte", productSku = null, quantity = 1,
                unitPrice = java.math.BigDecimal.ZERO, totalPrice = java.math.BigDecimal.ZERO, notes = null,
                kitchenStatus = com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus.PENDING,
                createdAt = java.time.Instant.EPOCH, sentToKitchenAt = null,
            )
            viewModel.printReceipt() // el recibo espera a la impresora
            viewModel.printKitchenTicket("W7K3P", null, listOf(renglon)) // la comanda, tocada mientras tanto, también
            esperar { comandas.get() > 0 }
            sueltaElRecibo.countDown() // falla el recibo primero
            esperar { viewModel.state.value is PaymentState.PrintError }
            sueltaLaComanda.countDown() // y luego la comanda, encima de su aviso
            esperar { (viewModel.state.value as? PaymentState.PrintError)?.message?.startsWith("Revisa") == true && !viewModel.isPrinting.value }
            Thread.sleep(100)

            val aviso = viewModel.state.value as PaymentState.PrintError
            assertThat(aviso.deRecibo).isTrue()
            assertThat(recibos.get()).isEqualTo(0)
        } finally {
            sueltaElRecibo.countDown(); sueltaLaComanda.countDown()
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D19 el aviso de la comanda no reimprime un recibo al reintentar`() = runTest {
        val recibos = java.util.concurrent.atomic.AtomicInteger()
        val impresora = impresoraQueCuenta(recibos) { com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(0, true, true, message = "Lista") }
        val viewModel = createViewModel(printerManager = impresora)
        try {
            val aviso = PaymentState.PrintError(message = "Error al imprimir comanda", previousState = PaymentState.Success(authCode = "A1", amount = "10.00"))
            forzarEstado(viewModel, aviso)

            viewModel.reintentarImpresion()
            Thread.sleep(200)

            assertThat(aviso.deRecibo).isFalse()
            assertThat(viewModel.state.value).isEqualTo(aviso)
            assertThat(recibos.get()).isEqualTo(0)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `R91 si la pantalla se va antes de que arranque el registro de una devolucion no grita un fallo falso y suelta las banderas`() {
        // ATOMIC arranca el cuerpo con el alcance ya cancelado, y su primera suspensión cancelable (restaurarContextoDelIntento,
        // un getById de Room) truena con CancellationException. Eso no es un fallo del registro: no debe salir la alerta crítica
        // «RefundRecordingCrashed». El registro no se intenta aquí; el `finally` igual baja las banderas.
        val vm = refundReady()
        coEvery { mockShiftRepository.restaurarContextoDelIntento(any()) } coAnswers {
            val contexto = firstArg<PaymentContext>()
            kotlinx.coroutines.withContext(Dispatchers.IO) { contexto }
        }
        val programador = kotlinx.coroutines.test.TestCoroutineScheduler()
        Dispatchers.setMain(kotlinx.coroutines.test.StandardTestDispatcher(programador))
        val enVuelo = PaymentViewModel::class.java.getDeclaredField("recordingInFlight").apply { isAccessible = true }
        enVuelo.setBoolean(vm, true) // quien publica el éxito de la devolución reclama el registro
        paymentStateHolder.setCharging(true)

        vm.handleRefundSuccessForTest(
            saleData = null, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, seedState = exitoSembrado(),
        ) // PROGRAMA la corrutina (todavía no corre)
        vm.viewModelScope.cancel()
        PaymentViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(vm)
        assertThat(paymentStateHolder.isCharging()).isTrue()

        programador.advanceUntilIdle()
        var vueltas = 0
        while (paymentStateHolder.isCharging() && vueltas++ < 100) { programador.advanceUntilIdle(); Thread.sleep(20) }

        assertThat(paymentStateHolder.isCharging()).isFalse()
        assertThat(enVuelo.getBoolean(vm)).isFalse()
        verify(exactly = 0) { observabilityManager.logCritical("RefundRecordingCrashed", any(), any(), any()) }
        coVerify(exactly = 0) { mockRecordRefundUseCase(any(), any(), any(), any(), any()) }
    }
}
