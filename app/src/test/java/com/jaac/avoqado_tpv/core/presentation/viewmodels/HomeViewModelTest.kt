package com.jaac.avoqado_tpv.core.presentation.viewmodels

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCoordinator
import com.jaac.avoqado_tpv.core.data.local.DatosFiscalesDelTicket
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.manager.LockScreenManager
import com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.repository.HeartbeatRepository
import com.jaac.avoqado_tpv.core.domain.events.VenueStatusEvent
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.core.util.ConnectionEventManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.UpdateCheckManager
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator
import com.jaac.avoqado_tpv.features.ordering.domain.ProductRepository
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutor
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import timber.log.Timber
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Uses UnconfinedTestDispatcher so init coroutines run eagerly through
 * their first iteration, then suspend at delay(). Each test cancels
 * viewModelScope at the end to prevent runTest from hanging.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val createdViewModels = mutableListOf<HomeViewModel>()

    private lateinit var authRepository: AuthRepository
    private lateinit var socketManager: SocketManager
    private lateinit var secureStorage: SecureStorage
    private lateinit var initializationManager: InitializationManager
    private lateinit var getMerchantsUseCase: GetMerchantsUseCase
    private lateinit var commandExecutor: CommandExecutor
    private lateinit var heartbeatRepository: HeartbeatRepository
    private lateinit var lockScreenManager: LockScreenManager
    private lateinit var maintenanceManager: MaintenanceManager
    private lateinit var productRepository: ProductRepository
    private lateinit var catalogoGuardado: CatalogoGuardado
    private lateinit var productCategoryDao: ProductCategoryDao
    private lateinit var apiService: ApiService
    private lateinit var connectionEventManager: ConnectionEventManager
    private lateinit var terminalConfigRepository: TerminalConfigRepository
    private lateinit var merchantRepository: MerchantRepository
    private lateinit var deviceInfoManager: DeviceInfoManager
    private lateinit var angelPaySdkGatewayProvider: javax.inject.Provider<com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway>
    private lateinit var angelPayAuthRepositoryProvider: javax.inject.Provider<com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRepository>
    private lateinit var angelPayAuthRecoveryProvider: javax.inject.Provider<com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRecovery>
    private lateinit var connectionStateManager: com.jaac.avoqado_tpv.core.util.ConnectionStateManager
    private val fakeConnectionState = MutableStateFlow(com.jaac.avoqado_tpv.core.util.ConnectionState())
    private lateinit var remotePaymentCoordinator: RemotePaymentCoordinator
    private lateinit var updateCheckManager: UpdateCheckManager
    private lateinit var sessionManager: SessionManager
    private lateinit var paymentQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
    private lateinit var paymentQueueStateManager: com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
    private lateinit var observabilityManager: com.jaac.avoqado_tpv.core.observability.ObservabilityManager
    private lateinit var orderSyncCoordinator: OrderSyncCoordinator
    private lateinit var timeEntryRepository: com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
    private lateinit var tpvSettingsRepository: com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
    private lateinit var actionableSales: com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository
    private lateinit var modulesRepository: com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
    private val pendientes = MutableStateFlow(com.jaac.avoqado_tpv.features.verification.data.ActionableState(emptyList(), isOffline = false, nextCursor = null))
    private lateinit var printerManager: com.jaac.avoqado_tpv.core.printer.PrinterManager
    private lateinit var paymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger

    private val fakeSessionEvents = MutableSharedFlow<com.jaac.avoqado_tpv.core.session.SessionEvent>()
    private val fakeSocketEvents = MutableSharedFlow<com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent>()
    private val fakeConnectionRestoredEvents = MutableSharedFlow<com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent>()
    private val fakePendingUpdate = MutableStateFlow<com.jaac.avoqado_tpv.core.data.network.AvoqadoUpdateInfo?>(null)
    private val fakeIsConnected = MutableSharedFlow<Boolean>()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)

        authRepository = mockk(relaxed = true)
        socketManager = mockk(relaxed = true)
        secureStorage = mockk(relaxed = true)
        initializationManager = mockk(relaxed = true)
        getMerchantsUseCase = mockk(relaxed = true)
        commandExecutor = mockk(relaxed = true)
        heartbeatRepository = mockk(relaxed = true)
        lockScreenManager = mockk(relaxed = true)
        maintenanceManager = mockk(relaxed = true)
        productRepository = mockk(relaxed = true)
        catalogoGuardado = mockk(relaxed = true)
        productCategoryDao = mockk(relaxed = true)
        apiService = mockk(relaxed = true)
        connectionEventManager = mockk(relaxed = true)
        terminalConfigRepository = mockk(relaxed = true)
        merchantRepository = mockk(relaxed = true)
        deviceInfoManager = mockk(relaxed = true)
        angelPaySdkGatewayProvider = mockk(relaxed = true)
        angelPayAuthRepositoryProvider = mockk(relaxed = true)
        angelPayAuthRecoveryProvider = mockk(relaxed = true)
        connectionStateManager = mockk(relaxed = true)
        every { connectionStateManager.connectionState } returns fakeConnectionState
        remotePaymentCoordinator = mockk(relaxed = true)
        every { remotePaymentCoordinator.esDevolucionNueva(any()) } returns true
        updateCheckManager = mockk(relaxed = true)
        sessionManager = mockk(relaxed = true)
        paymentQueueRepository = mockk(relaxed = true)
        paymentQueueStateManager = com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager()
        observabilityManager = mockk(relaxed = true)
        orderSyncCoordinator = mockk(relaxed = true)
        timeEntryRepository = mockk(relaxed = true)
        tpvSettingsRepository = mockk(relaxed = true)
        actionableSales = mockk(relaxed = true)
        every { actionableSales.observe(any()) } returns pendientes
        coEvery { actionableSales.refresh() } returns Result.success(Unit)
        modulesRepository = mockk(relaxed = true)
        every { modulesRepository.isModuleEnabled("SERIALIZED_INVENTORY") } returns true
        printerManager = mockk(relaxed = true)
        paymentAttemptLedger = mockk(relaxed = true)

        every { sessionManager.sessionEvents } returns fakeSessionEvents
        every { socketManager.events } returns fakeSocketEvents
        every { socketManager.isConnected } returns fakeIsConnected
        every { connectionEventManager.connectionRestoredEvents } returns fakeConnectionRestoredEvents
        every { updateCheckManager.pendingUpdate } returns fakePendingUpdate

        every { secureStorage.getVenueStatus() } returns VenueStatus.ACTIVE
        every { secureStorage.getVenueId() } returns "venue-123"
        every { secureStorage.getToken() } returns "jwt-token"
        // Note: socketManager.isCurrentlyConnected() returns false by default (relaxed mock)
        // No need to mock explicitly — the SharedFlow property and the function used to
        // share the name `isConnected` and confused MockK; the function was renamed to
        // `isCurrentlyConnected()` to disambiguate.
    }

    @After
    fun tearDown() {
        try {
            runBlocking {
                createdViewModels.forEach { it.viewModelScope.cancel() }
                createdViewModels.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            createdViewModels.clear()
            soltarMain()
            unmockkAll()
        }
    }

    private fun createViewModel(): HomeViewModel {
        return HomeViewModel(
            authRepository = authRepository,
            socketManager = socketManager,
            secureStorage = secureStorage,
            initializationManager = initializationManager,
            getMerchantsUseCase = getMerchantsUseCase,
            commandExecutor = commandExecutor,
            heartbeatRepository = heartbeatRepository,
            lockScreenManager = lockScreenManager,
            maintenanceManager = maintenanceManager,
            productRepository = productRepository,
            catalogoGuardado = catalogoGuardado,
            productCategoryDao = productCategoryDao,
            apiService = apiService,
            connectionEventManager = connectionEventManager,
            terminalConfigRepository = terminalConfigRepository,
            merchantRepository = merchantRepository,
            deviceInfoManager = deviceInfoManager,
            angelPaySdkGatewayProvider = angelPaySdkGatewayProvider,
            angelPayAuthRepositoryProvider = angelPayAuthRepositoryProvider,
            angelPayAuthRecoveryProvider = angelPayAuthRecoveryProvider,
            connectionStateManager = connectionStateManager,
            remotePaymentCoordinator = remotePaymentCoordinator,
            printerManager = printerManager,
            updateCheckManager = updateCheckManager,
            sessionManager = sessionManager,
            paymentQueueRepository = paymentQueueRepository,
            paymentQueueStateManager = paymentQueueStateManager,
            observabilityManager = observabilityManager,
            orderSyncCoordinator = orderSyncCoordinator,
            timeEntryRepository = timeEntryRepository,
            colaDeChecadas = mockk { every { cambios } returns MutableSharedFlow(); coEvery { asistencia(any(), any(), any()) } returns com.jaac.avoqado_tpv.features.timeclock.data.Asistencia(null) },
            tpvSettingsRepository = tpvSettingsRepository,
            actionableSales = actionableSales,
            modulesRepository = modulesRepository,
            paymentAttemptLedger = paymentAttemptLedger,
        ).also { createdViewModels.add(it) }
    }

    // ========================================
    // BLUMON SDK INITIALIZATION TESTS
    // ========================================
    // NOTE: Blumon SDK init tests removed — the init coroutine uses Dispatchers.IO
    // with delay(2000), which can't be controlled via test dispatcher. These would
    // require injecting a dispatcher parameter to test properly.

    // ========================================
    // STAFF NAME LOADING TESTS
    // ========================================

    @Test
    fun `staffName gets loaded from authRepository`() = runTest(testDispatcher) {
        coEvery { authRepository.getStaffName() } returns "Maria Garcia"

        val viewModel = createViewModel()

        assertThat(viewModel.staffName.value).isEqualTo("Maria Garcia")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `staffName defaults to Usuario when null`() = runTest(testDispatcher) {
        coEvery { authRepository.getStaffName() } returns null

        val viewModel = createViewModel()

        assertThat(viewModel.staffName.value).isEqualTo("Usuario")
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // LOGOUT TESTS
    // ========================================

    @Test
    fun `logout disconnects socket and calls authRepository`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        viewModel.logout()

        verify { socketManager.disconnect() }
        verify { authRepository.logout() }
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // VENUE STATUS TESTS
    // ========================================

    @Test
    fun `venueStatus is loaded from secureStorage`() = runTest(testDispatcher) {
        every { secureStorage.getVenueStatus() } returns VenueStatus.TRIAL

        val viewModel = createViewModel()

        assertThat(viewModel.venueStatus.value).isEqualTo(VenueStatus.TRIAL)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `checkVenueStatusChange emits event when status changes`() = runTest(testDispatcher) {
        every { secureStorage.getVenueStatus() } returns VenueStatus.ACTIVE
        val viewModel = createViewModel()

        viewModel.venueStatusEvents.test {
            viewModel.checkVenueStatusChange(VenueStatus.SUSPENDED)

            val event = awaitItem()
            assertThat(event).isInstanceOf(VenueStatusEvent.VenueSuspended::class.java)
            cancelAndIgnoreRemainingEvents()
        }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `checkVenueStatusChange does not emit when unchanged`() = runTest(testDispatcher) {
        every { secureStorage.getVenueStatus() } returns VenueStatus.ACTIVE
        val viewModel = createViewModel()

        viewModel.venueStatusEvents.test {
            viewModel.checkVenueStatusChange(VenueStatus.ACTIVE)

            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // MAINTENANCE MODE TESTS
    // ========================================

    @Test
    fun `exitMaintenance calls maintenanceManager`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        viewModel.exitMaintenance()

        verify { maintenanceManager.exitMaintenance() }
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // CANCEL BLUMON INIT TESTS
    // ========================================
    // NOTE: initializeBlumonSDK() uses Dispatchers.IO which can't be controlled
    // by test dispatcher. But cancelBlumonInit() is synchronous — we can test
    // it sets the correct state even if the init hasn't actually started.

    @Test
    fun `cancelBlumonInit sets initializing to false`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        viewModel.cancelBlumonInit()

        assertThat(viewModel.isBlumonInitializing.value).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cancelBlumonInit sets ready to false`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        viewModel.cancelBlumonInit()

        assertThat(viewModel.isBlumonReady.value).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cancelBlumonInit sets error message for retry`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        viewModel.cancelBlumonInit()

        assertThat(viewModel.blumonInitError.value).isNotNull()
        assertThat(viewModel.blumonInitError.value).contains("cancelada")
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // BLUMON INIT ELAPSED SECONDS TESTS
    // ========================================

    @Test
    fun `blumonInitElapsedSeconds starts at zero`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        assertThat(viewModel.blumonInitElapsedSeconds.value).isEqualTo(0)
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // NETWORK ERROR CLASSIFICATION TESTS (Task 8 / F-5)
    // ========================================
    // isNetworkRelatedInitError is a pure Throwable -> Boolean function (no coroutines
    // involved), so it can be called directly on the ViewModel instance without hitting
    // the Dispatchers.IO limitation noted above for the full init flow.

    @Test
    fun `isNetworkRelatedInitError detecta UnknownHostException directo`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        assertThat(viewModel.isNetworkRelatedInitError(java.net.UnknownHostException("api.avoqado.io"))).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `isNetworkRelatedInitError detecta UnknownHostException envuelto 2 niveles de profundidad`() = runTest(testDispatcher) {
        // El check viejo (1 nivel: error.cause is UnknownHostException) no alcanzaba esto.
        val viewModel = createViewModel()
        val wrapped = Exception("outer", Exception("middle", java.net.UnknownHostException("api.avoqado.io")))

        assertThat(viewModel.isNetworkRelatedInitError(wrapped)).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `isNetworkRelatedInitError detecta ConnectException y SocketTimeoutException`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        assertThat(viewModel.isNetworkRelatedInitError(java.net.ConnectException("Connection refused"))).isTrue()
        assertThat(viewModel.isNetworkRelatedInitError(java.net.SocketTimeoutException("timeout"))).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `isNetworkRelatedInitError NO clasifica un error de negocio generico como red`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        assertThat(viewModel.isNetworkRelatedInitError(IllegalStateException("posId invalido"))).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `isNetworkRelatedInitError sigue reconociendo el fallback de texto del SDK Blumon`() = runTest(testDispatcher) {
        // InitializerFailure.NetworkConnectionFailure (SDK Blumon, com.example.clean_lib_services)
        // no es Throwable - InitializationManager lo aplana a texto antes de que llegue
        // aqui. Ver KDoc de isNetworkRelatedInitError para el detalle verificado
        // (decompilado del .aar) y por que este fallback de texto se queda.
        val viewModel = createViewModel()
        val flattened = Exception("InitializerUseCase failed: NetworkConnectionFailure")

        assertThat(viewModel.isNetworkRelatedInitError(flattened)).isTrue()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // T26 (Testarudo, 2026-09-11)
    // ========================================

    @Test
    fun `app_terminal_serial lleva el serial del aparato, no el serial por defecto`() = runTest(testDispatcher) {
        // Antes la escribía Application.onCreate con TerminalConfig.serialNumber, que ahí
        // todavía vale DEFAULT_SERIAL "2841548417" (y es el serial del comercio Blumon):
        // los reportes de la N86 de Testarudo decían venir de una PAX.
        val crashlytics = mockk<com.google.firebase.crashlytics.FirebaseCrashlytics>(relaxed = true)
        mockkStatic(com.google.firebase.crashlytics.FirebaseCrashlytics::class)
        every { com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance() } returns crashlytics
        every { deviceInfoManager.getSerialNumber() } returns "N860W173397"

        val viewModel = createViewModel()

        verify(atLeast = 1) { crashlytics.setCustomKey("app_terminal_serial", "N860W173397") }
        verify(exactly = 0) { crashlytics.setCustomKey("app_terminal_serial", "2841548417") }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `P1 en PAX volver la red o el servidor jamas resuelve la recuperacion de AngelPay`() = runTest(testDispatcher) {
        org.junit.Assume.assumeTrue("Caso PAX; Nexgo prueba su recuperación AngelPay", com.jaac.avoqado_tpv.BuildConfig.FLAVOR in setOf("sandbox", "production", "gymDemo"))
        // El sabor de pruebas es BLUMON (sandbox). Resolver el Provider cargaría clases de
        // AngelPay en una PAX: el candado de sabor va ANTES del get(), igual que el arranque.
        val viewModel = createViewModel()
        advanceTimeBy(2_000)
        runCurrent()

        fakeConnectionRestoredEvents.emit(
            com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 3),
        )
        fakeConnectionState.value = fakeConnectionState.value.copy(hasServer = false)
        fakeConnectionState.value = fakeConnectionState.value.copy(hasServer = true)
        runCurrent()

        verify(exactly = 0) { angelPayAuthRecoveryProvider.get() }
        verify(exactly = 0) { angelPayAuthRepositoryProvider.get() }
        viewModel.viewModelScope.cancel()
    }

    private suspend fun remoteReceiptT11(
        receipt: Map<String, Any>, expectedStatus: String,
        expectedCargo: String? = null, printerFails: Boolean = false,
        eventVenueId: String = "venue-123",
    ): List<Any?> {
        val ack = kotlinx.coroutines.CompletableDeferred<String>()
        val printed = java.util.concurrent.CopyOnWriteArrayList<List<Any?>>()
        every {
            printerManager.printReceipt(
                receiptUrl = any(),
                amount = any(),
                authCode = any(),
                tipAmount = any(),
                cardDetails = any(),
                referenceNumber = any(),
                venueName = any(),
                venueLogoUrl = any(),
                venueLegalName = any(),
                venueRfc = any(),
                venueRegimenFiscal = any(),
                venueAddress = any(),
                venueCity = any(),
                venueState = any(),
                venueZipCode = any(),
                staffName = any(),
                orderNumber = any(),
                orderItems = any(),
                discountAmount = any(),
                isRefund = any(),
                isPortabilidad = any(),
                serialNumber = any(),
                categoryName = any(),
                autofacturaAvailable = any(),
                serviceChargeAmount = any(),
                textosDelPie = any(),
            )
        } answers {
            printed.add(args.toList())
            if (printerFails) kotlin.Result.failure(IllegalStateException("papel agotado")) else kotlin.Result.success(Unit)
        }
        every { socketManager.emitTerminalReceiptPrintResult("receipt-T11", any(), any()) } answers {
            ack.complete(secondArg())
            Unit
        }
        val vm = createViewModel()
        vm.usaPaxParaReciboRemoto = true
        try {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5_000) { fakeSocketEvents.subscriptionCount.first { it > 0 } }
            }
            fakeSocketEvents.emit(com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalReceiptPrintRequest(
                requestId = "receipt-T11", receipt = receipt, venueId = eventVenueId, timestamp = "2026-10-10T12:00:00Z",
            ))
            // El renderer corre en IO real. Esperar su ACK, no asumir que runCurrent terminó IO.
            val status = kotlinx.coroutines.withContext(Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5_000) { ack.await() }
            }
            assertThat(status).isEqualTo(expectedStatus)
            if (expectedStatus == "success" || printerFails) {
                assertThat(printed).hasSize(1)
                assertThat(printed.single()[1]).isEqualTo("120.00")
                assertThat(printed.single()[3]).isEqualTo("5.00")
                // hz:41d22374:D3: el régimen va en la posición 10, después del RFC; lo de abajo se recorrió uno.
                assertThat(printed.single()[18]).isEqualTo("20.00")
                assertThat(printed.single()[24]).isEqualTo(expectedCargo)
                val items = printed.single()[17] as List<*>
                assertThat(items).hasSize(1)
                assertThat((items.single() as com.jaac.avoqado_tpv.features.ordering.domain.OrderItem).totalPrice.toPlainString()).isEqualTo("120.00")
            } else {
                assertThat(printed).isEmpty()
            }
            verify(exactly = 1) { socketManager.emitTerminalReceiptPrintResult("receipt-T11", expectedStatus, any()) }
            if (expectedStatus == "failed") verify(exactly = 0) { socketManager.emitTerminalReceiptPrintResult("receipt-T11", "success", any()) }
            return printed.singleOrNull().orEmpty()
        } finally {
            vm.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
            clearMocks(socketManager, answers = false, recordedCalls = true)
        }
    }

    private fun receiptT11(): Map<String, Any> = mapOf(
        "total" to 12000, "tipAmount" to 500, "discountAmount" to 2000,
        "venueName" to "Negocio A", "paymentMethod" to "Efectivo",
        "items" to listOf(mapOf("name" to "Producto", "quantity" to 1, "unitPrice" to 12000, "totalPrice" to 12000)),
    )

    @Test
    fun `T11 evento remoto pasa cargo original y demas cifras a impresora`() = runTest(testDispatcher) {
        remoteReceiptT11(receiptT11() + ("serviceChargeAmount" to 1500), "success", "15.00")
    }

    @Test
    fun `T11 evento remoto conserva cargo ausente y cero`() = runTest(testDispatcher) {
        remoteReceiptT11(receiptT11(), "success")
        remoteReceiptT11(receiptT11() + ("serviceChargeAmount" to 0), "success", "0.00")
    }

    @Test
    fun `T11 evento remoto rechaza fraccion overflow negativo y cargo mayor a base`() = runTest(testDispatcher) {
        for (value in listOf<Any>(1500.5, "1500.5", 2147483648L, "2147483648", -1, 11501, "NaN", true)) {
            remoteReceiptT11(receiptT11() + ("serviceChargeAmount" to value), "failed")
        }
    }

    @Test
    fun `T11 evento remoto propaga fallo real de impresora sin success`() = runTest(testDispatcher) {
        remoteReceiptT11(receiptT11() + ("serviceChargeAmount" to 1500), "failed", "15.00", printerFails = true)
    }

    /** D50: lo guardado en la terminal es el emisor del negocio de la terminal ("venue-123"), con la regla real de SecureStorage. */
    private fun terminalConEmisorDelNegocio123() {
        every { secureStorage.getVenueName() } returns "Negocio A" // el nombre que trae receiptT11()
        every { secureStorage.getVenueId() } returns "venue-123"
        every { secureStorage.getVenueLogo() } returns "https://sitio/logo-123.png"
        every { secureStorage.datosFiscalesDelTicket(any()) } answers {
            if (firstArg<String?>() == "venue-123") DatosFiscalesDelTicket("Emisor 123 SA", "AAA010101AA1") else DatosFiscalesDelTicket.NINGUNO
        }
    }

    @Test
    fun `P1 D50 el ticket remoto que pide el POS de otro negocio sale sin razon social ni RFC en la PAX`() = runTest(testDispatcher) {
        terminalConEmisorDelNegocio123()
        val printed = remoteReceiptT11(receiptT11(), "success", eventVenueId = "venue-B")
        assertThat(printed[7]).isNull() // hz:23711749:D1: venueLogoUrl, tampoco su logo
        assertThat(printed[8]).isNull() // venueLegalName
        assertThat(printed[9]).isNull() // venueRfc
    }

    @Test
    fun `control D50 el ticket remoto del mismo negocio lleva su emisor en la PAX`() = runTest(testDispatcher) {
        terminalConEmisorDelNegocio123()
        val printed = remoteReceiptT11(receiptT11(), "success")
        assertThat(printed[7]).isEqualTo("https://sitio/logo-123.png")
        assertThat(printed[8]).isEqualTo("Emisor 123 SA")
        assertThat(printed[9]).isEqualTo("AAA010101AA1")
    }

    @Test
    fun `P1 D50 Codex r1 1 la copia del recibo de otro negocio que manda un POS de este negocio sale sin RFC`() = runTest(testDispatcher) {
        terminalConEmisorDelNegocio123()
        val printed = remoteReceiptT11(receiptT11() + ("venueName" to "Negocio Z"), "success")
        assertThat(printed[7]).isNull()
        assertThat(printed[8]).isNull()
        assertThat(printed[9]).isNull()
    }

    @Test
    fun `P1 D50 el ticket remoto de otro negocio sale sin RFC en la Nexgo y el del mismo negocio con el suyo`() = runTest(testDispatcher) {
        terminalConEmisorDelNegocio123()
        val otro = remotePublicNexgoT11(receiptT11(), "success", eventVenueId = "venue-B").joinToString("\n")
        assertThat(otro).doesNotContain("AAA010101AA1")
        assertThat(otro).doesNotContain("Emisor 123 SA")
        val mismo = remotePublicNexgoT11(receiptT11(), "success").joinToString("\n")
        assertThat(mismo).contains("AAA010101AA1")
    }

    @Test
    fun `D50 al abrir Inicio se refrescan los datos fiscales del negocio de la terminal`() = runTest(testDispatcher) {
        val vm = createViewModel()
        // warmUpProductCache corre en IO real con su espera de 3 s.
        // Codex r3 #2: el del Inicio es de segundo plano (un 401 no renueva la sesión ni tapa un cobro).
        coVerify(timeout = 8_000) { authRepository.refrescarDatosDelNegocio("venue-123", enSegundoPlano = true) }
        vm.viewModelScope.cancel()
    }
    @Test
    fun `P1 D34 sin la pantalla de Ordenes, el Inicio sube las cuentas de Ordenes que quedaron sin red`() = runTest(testDispatcher) {
        // Antes sólo las subía la pantalla de «Órdenes» al abrirse; sin ella, una cuenta pendiente no subiría nunca.
        val vm = createViewModel()
        coVerify(timeout = 8_000, exactly = 1) { orderSyncCoordinator.syncPendingOrders("venue-123") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 D34 al volver la red el Inicio vuelve a subir las cuentas de Ordenes pendientes`() = runTest(testDispatcher) {
        val vm = createViewModel()
        coVerify(timeout = 8_000, exactly = 1) { orderSyncCoordinator.syncPendingOrders("venue-123") }
        advanceTimeBy(2_000)
        runCurrent()
        fakeConnectionRestoredEvents.emit(
            com.jaac.avoqado_tpv.core.util.ConnectionRestoredEvent(timestamp = "t", attemptsBeforeReconnection = 1),
        )
        runCurrent()
        coVerify(timeout = 8_000, exactly = 2) { orderSyncCoordinator.syncPendingOrders("venue-123") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `D34 si subir las cuentas de Ordenes falla, el Inicio no truena`() = runTest(testDispatcher) {
        coEvery { orderSyncCoordinator.syncPendingOrders(any()) } throws IllegalStateException("Room cerrada")
        val vm = createViewModel()
        coVerify(timeout = 8_000) { orderSyncCoordinator.syncPendingOrders("venue-123") }
        assertThat(vm.viewModelScope.isActive).isTrue()
        vm.viewModelScope.cancel()
    }

    private suspend fun remotePublicNexgoT11(
        receipt: Map<String, Any>, expectedStatus: String,
        callbackCode: Int = 0, statusCode: Int = 0, expectedStarts: Int = 1,
        eventVenueId: String = "venue-123",
    ): List<String> {
        every {
            printerManager.printReceipt(
                receiptUrl = any(),
                amount = any(),
                authCode = any(),
                tipAmount = any(),
                cardDetails = any(),
                referenceNumber = any(),
                venueName = any(),
                venueLogoUrl = any(),
                venueLegalName = any(),
                venueRfc = any(),
                venueRegimenFiscal = any(),
                venueAddress = any(),
                venueCity = any(),
                venueState = any(),
                venueZipCode = any(),
                staffName = any(),
                orderNumber = any(),
                orderItems = any(),
                discountAmount = any(),
                isRefund = any(),
                isPortabilidad = any(),
                serialNumber = any(),
                categoryName = any(),
                autofacturaAvailable = any(),
                serviceChargeAmount = any(),
                textosDelPie = any(),
            )
        } returns kotlin.Result.success(Unit)
        val printer = mockk<com.nexgo.oaf.apiv3.device.printer.Printer>(relaxed = true)
        val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
        every { printer.status } returns statusCode
        every { printer.initPrinter() } returns 0
        every { printer.appendPrnStr(any<String>(), any<Int>(), any<com.nexgo.oaf.apiv3.device.printer.AlignEnum>(), any<Boolean>()) } answers {
            lines.add(firstArg()); 0
        }
        every { printer.appendPrnStr(any<String>(), any<String>(), any<Int>(), any<Boolean>()) } answers {
            lines.add(firstArg<String>() + "|" + secondArg<String>()); 0
        }
        val started = kotlinx.coroutines.CompletableDeferred<com.nexgo.oaf.apiv3.device.printer.OnPrintListener>()
        every { printer.startPrint(any(), any()) } answers { started.complete(secondArg()); 0 }
        val gateway = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway()
        gateway.receiptPrinterFactory = { printer }
        every { angelPaySdkGatewayProvider.get() } returns gateway
        val ack = kotlinx.coroutines.CompletableDeferred<Pair<String, String?>>()
        every { socketManager.emitTerminalReceiptPrintResult("public-Nexgo", any(), any()) } answers {
            ack.complete(secondArg<String>() to thirdArg<String?>()); Unit
        }
        val vm = createViewModel()
        vm.usaPaxParaReciboRemoto = false
        try {
            fakeSocketEvents.subscriptionCount.first { it > 0 }
            fakeSocketEvents.emit(com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalReceiptPrintRequest(
                requestId = "public-Nexgo", receipt = receipt, venueId = eventVenueId, timestamp = "2026-10-10T12:00:00Z"))
            if (expectedStarts > 0) {
                val observed = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeout(5_000) {
                        kotlinx.coroutines.selects.select<String> {
                            started.onAwait { "start" }
                            ack.onAwait { "premature ack" }
                        }
                    }
                }
                assertThat(observed).isEqualTo("start")
                verify(exactly = 0) { socketManager.emitTerminalReceiptPrintResult("public-Nexgo", any(), any()) }
                started.await().onPrintResult(callbackCode)
            }
            val response = kotlinx.coroutines.withContext(Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5_000) { ack.await() }
            }
            assertThat(response.first).isEqualTo(expectedStatus)
            verify(exactly = expectedStarts) { printer.startPrint(any(), any()) }
            verify { printerManager wasNot Called }
            verify(exactly = 0) { remotePaymentCoordinator.submitSocketPaymentRequest(any()) }
            verify(exactly = 1) { socketManager.emitTerminalReceiptPrintResult("public-Nexgo", expectedStatus, any()) }
            if (expectedStatus == "failed") {
                assertThat(response.second).isNotEmpty()
                verify(exactly = 0) { socketManager.emitTerminalReceiptPrintResult("public-Nexgo", "success", any()) }
            }
            return lines.toList()
        } finally {
            // Own fixture completion only: no live printer. Cancellation never manufactures success.
            if (started.isCompleted) started.await().onPrintResult(callbackCode)
            vm.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
            clearMocks(socketManager, answers = false, recordedCalls = true)
            clearMocks(printerManager, answers = false, recordedCalls = true)
        }
    }

    /** hz:a5bfc2b4:D1: con la fila de la impresora, el mismo recibo pedido dos veces desde el POS sería dos papeles. */
    @Test fun `D1 el mismo recibo pedido dos veces a la Nexgo es un papel y el de otro cobro hace fila`() = runTest(testDispatcher) {
        val printer = mockk<com.nexgo.oaf.apiv3.device.printer.Printer>(relaxed = true)
        every { printer.status } returns 0
        every { printer.initPrinter() } returns 0
        val saliendo = java.util.concurrent.LinkedBlockingQueue<com.nexgo.oaf.apiv3.device.printer.OnPrintListener>()
        every { printer.startPrint(any(), any()) } answers { saliendo.add(secondArg()); 0 }
        val gateway = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway()
        gateway.receiptPrinterFactory = { printer }
        every { angelPaySdkGatewayProvider.get() } returns gateway
        val respuestas = java.util.concurrent.LinkedBlockingQueue<List<String?>>()
        every { socketManager.emitTerminalReceiptPrintResult(any(), any(), any()) } answers {
            respuestas.add(listOf<String?>(firstArg(), secondArg(), thirdArg())); Unit
        }
        suspend fun <T : Any> java.util.concurrent.BlockingQueue<T>.siguiente(): T =
            checkNotNull(withContext(Dispatchers.IO) { poll(5, TimeUnit.SECONDS) }) { "no llegó nada" }
        suspend fun pide(id: String, cobro: String) = fakeSocketEvents.emit(
            com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalReceiptPrintRequest(
                requestId = id, receipt = receiptT11() + ("paymentId" to cobro), venueId = "venue-123", timestamp = "2026-10-10T12:00:00Z"))
        val vm = createViewModel()
        vm.usaPaxParaReciboRemoto = false
        try {
            fakeSocketEvents.subscriptionCount.first { it > 0 }
            pide("primera", "pay-A")
            val papelDeA = saliendo.siguiente()
            pide("repetida", "pay-A")
            assertThat(respuestas.siguiente()).containsExactly("repetida", "failed", "La impresora está ocupada").inOrder()

            pide("la de otro cobro", "pay-B")
            withContext(Dispatchers.IO) { Thread.sleep(300) }
            assertThat(respuestas).isEmpty() // espera su turno
            assertThat(saliendo).isEmpty()
            papelDeA.onPrintResult(0)
            assertThat(respuestas.siguiente().take(2)).containsExactly("primera", "success").inOrder()
            saliendo.siguiente().onPrintResult(0)
            assertThat(respuestas.siguiente().take(2)).containsExactly("la de otro cobro", "success").inOrder()

            // Ya salió: pedirlo otra vez saca otro papel, como hoy.
            pide("reimpresion", "pay-A")
            saliendo.siguiente().onPrintResult(0)
            assertThat(respuestas.siguiente().take(2)).containsExactly("reimpresion", "success").inOrder()
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            clearMocks(socketManager, answers = false, recordedCalls = true)
        }
    }

    /** hz:16b4e757:D8: una Nexgo a la que un POS le pide recibos. [lector]: una venta tiene el lector; [ahora]: el reloj del tope. */
    private inner class ReciboPedidoALaNexgo {
        val lector = AtomicBoolean(false)
        val ahora = java.util.concurrent.atomic.AtomicLong(0)
        val saliendo = java.util.concurrent.LinkedBlockingQueue<com.nexgo.oaf.apiv3.device.printer.OnPrintListener>()
        val respuestas = java.util.concurrent.LinkedBlockingQueue<List<String?>>()
        val printer = mockk<com.nexgo.oaf.apiv3.device.printer.Printer>(relaxed = true)
        val gateway = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway()

        init {
            every { printer.status } returns 0
            every { printer.initPrinter() } returns 0
            every { printer.startPrint(any(), any()) } answers { saliendo.add(secondArg()); 0 }
            gateway.receiptPrinterFactory = { printer }
            every { angelPaySdkGatewayProvider.get() } returns gateway
            every { paymentAttemptLedger.hayVentaConElLector() } answers { lector.get() }
            every { socketManager.emitTerminalReceiptPrintResult(any(), any(), any()) } answers {
                respuestas.add(listOf<String?>(firstArg(), secondArg(), thirdArg())); Unit
            }
        }

        suspend fun <T : Any> java.util.concurrent.BlockingQueue<T>.siguiente(): T =
            checkNotNull(withContext(Dispatchers.IO) { poll(5, TimeUnit.SECONDS) }) { "no llegó nada" }

        suspend fun pide(id: String, cobro: String = "pay-A") = fakeSocketEvents.emit(
            com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalReceiptPrintRequest(
                requestId = id, receipt = receiptT11() + ("paymentId" to cobro), venueId = "venue-123", timestamp = "2026-10-10T12:00:00Z"))

        /** Más que la pausa con la que el recibo vuelve a preguntar por el lector. */
        suspend fun unRato() = withContext(Dispatchers.IO) { Thread.sleep(1_200) }
    }

    private fun conReciboPedidoALaNexgo(prueba: suspend ReciboPedidoALaNexgo.() -> Unit) = runTest(testDispatcher) {
        val nexgo = ReciboPedidoALaNexgo()
        val vm = createViewModel()
        vm.usaPaxParaReciboRemoto = false
        vm.relojDelReciboRemoto = nexgo.ahora::get
        try {
            fakeSocketEvents.subscriptionCount.first { it > 0 }
            nexgo.prueba()
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            clearMocks(socketManager, answers = false, recordedCalls = true)
        }
    }

    @Test fun `P1 D8 con el lector esperando la tarjeta el recibo del POS no arranca y sale al soltarse`() = conReciboPedidoALaNexgo {
        lector.set(true)
        pide("espera")
        unRato()
        assertThat(saliendo).isEmpty()
        assertThat(respuestas).isEmpty()
        verify(exactly = 0) { printer.status } // ni le pregunta a la impresora: es el mismo chip

        lector.set(false)
        saliendo.siguiente().onPrintResult(0)
        assertThat(respuestas.siguiente().take(2)).containsExactly("espera", "success").inOrder()
    }

    @Test fun `P1 D8 si el cobro no suelta el lector a tiempo el POS lee que no salio y ya no sale despues`() = conReciboPedidoALaNexgo {
        lector.set(true)
        pide("no alcanza")
        ahora.set(4_999)
        unRato()
        assertThat(respuestas).isEmpty()
        ahora.set(5_000) // la cajera sigue mirando esa pantalla: con más espera ya se fue y no se entera (Codex D8 r1 #1)
        assertThat(respuestas.siguiente()).containsExactly("no alcanza", "failed",
            "El ticket no salió: la terminal está cobrando con tarjeta. Inténtalo otra vez cuando termine.").inOrder()

        lector.set(false)
        unRato()
        assertThat(saliendo).isEmpty()
        assertThat(respuestas).isEmpty()

        // La cajera lo pide otra vez: es otra petición y sale.
        pide("otra vez")
        saliendo.siguiente().onPrintResult(0)
        assertThat(respuestas.siguiente().take(2)).containsExactly("otra vez", "success").inOrder()
    }

    @Test fun `P1 D8 un cobro que toma el lector justo antes de arrancar detiene el recibo`() = conReciboPedidoALaNexgo {
        val abreElCobro = AtomicBoolean(true)
        every { printer.initPrinter() } answers { if (abreElCobro.getAndSet(false)) lector.set(true); 0 }
        pide("detenido")
        unRato()
        assertThat(saliendo).isEmpty()
        assertThat(respuestas).isEmpty()

        lector.set(false)
        saliendo.siguiente().onPrintResult(0)
        assertThat(respuestas.siguiente().take(2)).containsExactly("detenido", "success").inOrder()
    }

    @Test fun `P1 D8 el recibo que hizo fila hasta pasarse del tope ya no sale`() = conReciboPedidoALaNexgo {
        pide("primero", cobro = "pay-A")
        val papelDelPrimero = saliendo.siguiente()
        pide("en la fila", cobro = "pay-B")
        unRato()
        ahora.set(22_000)
        papelDelPrimero.onPrintResult(0)
        assertThat(listOf(respuestas.siguiente(), respuestas.siguiente()).map { it.take(2) })
            .containsExactly(listOf("primero", "success"), listOf("en la fila", "failed"))
        assertThat(saliendo).isEmpty()
    }

    @Test fun `P1 D8 el recibo ya atendido que el socket reentrega a otro Inicio no vuelve a salir`() = conReciboPedidoALaNexgo {
        every { remotePaymentCoordinator.esDevolucionNueva("reentregado") } returns false
        pide("reentregado")
        unRato()
        assertThat(saliendo).isEmpty()
        assertThat(respuestas).isEmpty()
    }

    @Test fun `T11 public Nexgo Home waits callback and renders discount charge tip cash`() = runTest(testDispatcher) {
        val lines = remotePublicNexgoT11(receiptT11() + mapOf(
            "serviceChargeAmount" to 1500, "paymentMethod" to "CASH", "cashierName" to "Ana",
            "receiptUrl" to "", "items" to listOf(mapOf("name" to "Producto A", "quantity" to 2,
                "unitPrice" to 6000, "totalPrice" to 12000, "modifiers" to listOf("Azul"), "note" to "Entregar junto"))), "success")
        assertThat(lines).containsAtLeast("Subtotal|$120.00 MXN", "Descuento|-$20.00 MXN", "Cargo|$15.00 MXN", "Propina|$5.00 MXN", "TOTAL|$120.00 MXN")
        assertThat(lines.joinToString("\n")).contains("Forma de pago: EFECTIVO")
        assertThat(lines.joinToString("\n")).doesNotContain("Autorización|")
        assertThat(lines.joinToString("\n")).doesNotContain("Referencia|")
        assertThat(lines.joinToString("\n")).contains("2 x Producto A")
        assertThat(lines.joinToString("\n")).contains("Azul")
        assertThat(lines.joinToString("\n")).contains("Ana")
        assertThat(lines).contains(com.jaac.avoqado_tpv.core.printer.LeyendaIva.TEXTO)
    }

    /** El papel de corrido: el SDK mete espacios entre renglones. */
    private fun List<String>.seguido() = joinToString(" ").replace(Regex("\\s+"), " ")

    @Test fun `D3 el recibo remoto en la Nexgo dice el nombre de cada descuento`() = runTest(testDispatcher) {
        val largo = "Descuento de empleados del corporativo"
        val lines = remotePublicNexgoT11(receiptT11() + mapOf("serviceChargeAmount" to 1500, "receiptUrl" to "",
            "discounts" to listOf(mapOf("name" to "Martes 2x1", "amount" to 500), mapOf("name" to largo, "amount" to 1500.0))), "success")
        assertThat(lines).contains("Martes 2x1|-$5.00 MXN")
        assertThat(lines.seguido()).contains("$largo -\$15.00 MXN")
        assertThat(lines.none { it.startsWith("Descuento|") }).isTrue()
    }

    @Test fun `D2 un paquete de nombre largo y sus piezas salen completos en la Nexgo`() = runTest(testDispatcher) {
        val piezas = "1x Hamburguesa con queso, 1x Papas grandes, 1x Refresco (Cortesía)"
        val lines = remotePublicNexgoT11(receiptT11() + mapOf("receiptUrl" to "", "items" to listOf(mapOf("name" to "Paquete Desayuno Familiar",
            "quantity" to 1, "unitPrice" to 12000, "totalPrice" to 12000, "note" to piezas))), "success")
        assertThat(lines.seguido()).contains("1 x Paquete Desayuno Familiar \$120.00 MXN $piezas")
        val porRenglon = remotePublicNexgoT11(receiptT11() + mapOf("receiptUrl" to "", "items" to listOf(mapOf("name" to "Té negro — Vainilla de Veracruz",
            "quantity" to 1, "unitPrice" to 12000, "totalPrice" to 12000, "note" to "1x Pan\n       2x Papas"))), "success")
        assertThat(porRenglon).containsAtLeast("1x Pan", "2x Papas").inOrder()
        assertThat(porRenglon.seguido()).contains("Té negro — Vainilla de Veracruz")
    }

    @Test fun `T11 public Nexgo partial never subtracts whole order discount`() = runTest(testDispatcher) {
        val lines = remotePublicNexgoT11(receiptT11() + mapOf("total" to 5500, "serviceChargeAmount" to 1500, "receiptUrl" to ""), "success")
        assertThat(lines).containsAtLeast("Subtotal|$35.00 MXN", "Cargo|$15.00 MXN", "Propina|$5.00 MXN", "TOTAL|$55.00 MXN")
        assertThat(lines.joinToString("\n")).doesNotContain("Descuento")
    }

    @Test fun `T11 public Nexgo charge equal total has zero base`() = runTest(testDispatcher) {
        val lines = remotePublicNexgoT11(receiptT11() + mapOf("total" to 1500, "tipAmount" to 0, "serviceChargeAmount" to 1500, "items" to emptyList<Any>(), "receiptUrl" to ""), "success")
        assertThat(lines).containsAtLeast("Subtotal|$0.00 MXN", "Cargo|$15.00 MXN", "TOTAL|$15.00 MXN")
        assertThat(lines.joinToString("\n")).doesNotContain("Propina")
    }

    @Test fun `T11 public Nexgo absent and zero charge preserve legacy totals`() = runTest(testDispatcher) {
        for (cargo in listOf(emptyMap<String, Any>(), mapOf("serviceChargeAmount" to 0))) {
            val lines = remotePublicNexgoT11(receiptT11() + cargo + ("receiptUrl" to ""), "success")
            assertThat(lines).containsAtLeast("Subtotal|$115.00 MXN", "Propina|$5.00 MXN", "TOTAL|$120.00 MXN")
            assertThat(lines.joinToString("\n")).doesNotContain("Cargo|")
        }
    }

    @Test fun `T11 public Nexgo callback paper error is failed and never another payment`() = runTest(testDispatcher) {
        for (code in listOf(-1005, -1001, -1008, -1009)) {
            remotePublicNexgoT11(receiptT11() + mapOf("serviceChargeAmount" to 1500, "receiptUrl" to ""), "failed", callbackCode = code)
        }
    }

    @Test fun `T11 public Nexgo invalid charge and busy never start printing`() = runTest(testDispatcher) {
        for (cargo in listOf<Any>(1500.5, "1500.5", 2147483648L, -1, 11501)) {
            remotePublicNexgoT11(receiptT11() + ("serviceChargeAmount" to cargo), "failed", expectedStarts = 0)
        }
        remotePublicNexgoT11(receiptT11() + mapOf("serviceChargeAmount" to 1500, "receiptUrl" to ""), "failed", statusCode = -1004, expectedStarts = 0)
    }

    @Test
    fun `cancelBlumonInit remains cancelled after already entered IO initialization completes`() = runTest(testDispatcher) {
        org.junit.Assume.assumeTrue("Caso PAX: inicialización Blumon", com.jaac.avoqado_tpv.BuildConfig.FLAVOR in setOf("sandbox", "production", "gymDemo"))
        assertThat(com.jaac.avoqado_tpv.BuildConfig.ENABLE_PAX_SDK).isTrue()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val releasedNormally = AtomicBoolean(false)
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (message == "[PERF] HomeVM.initBlumonSDK START") {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS)) { "Initialization latch was not released" }
                    releasedNormally.set(true)
                }
            }
        }
        Timber.plant(tree)
        var viewModel: HomeViewModel? = null
        try {
            val vm = createViewModel()
            viewModel = vm
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
            vm.cancelBlumonInit()
            assertThat(vm.isBlumonInitializing.value).isFalse()
            release.countDown()
            // Join the actual scope: the blocked init must run through cancellation/finally.
            vm.viewModelScope.coroutineContext[Job]!!.cancelAndJoin()
            assertThat(releasedNormally.get()).isTrue()
            assertThat(vm.isBlumonInitializing.value).isFalse()
            assertThat(vm.isBlumonReady.value).isFalse()
            assertThat(vm.blumonInitError.value)
                .isEqualTo("Inicialización cancelada. Puedes reintentar cuando la conexión mejore.")
            coVerify(exactly = 0) { initializationManager.ensureInitialized(defaultMerchantPosId = any()) }
        } finally {
            release.countDown()
            try {
                withContext(NonCancellable) {
                    viewModel?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
                }
            } finally {
                Timber.uproot(tree)
            }
        }
    }

    // ========================================
    // C6 — la puerta de «Pendientes» también sin señal
    // ========================================

    private fun tarjeta(payment: String, status: String = "PENDING", local: Boolean = false) =
        com.jaac.avoqado_tpv.features.verification.data.ActionableItem(
            detail = com.jaac.avoqado_tpv.core.data.network.VerificationDetailDto(
                id = if (local) "" else "ver-$payment", paymentId = payment, amount = 149.0, orderNumber = null,
                date = "2026-11-01T10:00:00.000Z", serialNumbers = listOf("8952"), isPortabilidad = false,
                photos = listOf("https://fb/v.jpg"), requiredPhotos = 1, status = status,
            ),
            paymentId = payment, queued = emptyList(), localOnly = local,
        )

    private fun guardadas(vararg items: com.jaac.avoqado_tpv.features.verification.data.ActionableItem, sinRed: Boolean = false) {
        pendientes.value = com.jaac.avoqado_tpv.features.verification.data.ActionableState(items.toList(), isOffline = sinRed, nextCursor = null)
    }

    @Test
    fun `C6 sin senal tras reiniciar la tarjeta de Pendientes cuenta la lista guardada`() = runTest(testDispatcher) {
        every { secureStorage.getStaffId() } returns "staff-1"
        coEvery { actionableSales.refresh() } returns Result.failure(java.io.IOException("sin red"))
        guardadas(tarjeta("pay-1"), tarjeta("pay-2"), sinRed = true)

        val vm = createViewModel()
        advanceTimeBy(3_500); runCurrent()

        assertThat(vm.pendingVerificationsCount.value).isEqualTo(2) // > 0: la tarjeta de Inicio (la única puerta) se ve
        verify { actionableSales.observe("staff-1") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `C6 una venta sola en Revisar o una venta local tambien abren la puerta`() = runTest(testDispatcher) {
        every { secureStorage.getStaffId() } returns "staff-1"
        val vm = createViewModel()
        runCurrent()

        guardadas(tarjeta("pay-f", status = "FAILED")); runCurrent()
        assertThat(vm.pendingVerificationsCount.value).isEqualTo(1)
        guardadas(tarjeta("pay-l", local = true)); runCurrent()
        assertThat(vm.pendingVerificationsCount.value).isEqualTo(1)
        guardadas(); runCurrent()
        assertThat(vm.pendingVerificationsCount.value).isEqualTo(0)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `C6 al volver a Inicio refresca la lista guardada y un fallo del servidor no pone la cuenta en cero`() = runTest(testDispatcher) {
        every { secureStorage.getStaffId() } returns "staff-1"
        guardadas(tarjeta("pay-1"))
        val vm = createViewModel()
        advanceTimeBy(3_500); runCurrent()
        coEvery { actionableSales.refresh() } returns Result.failure(
            com.jaac.avoqado_tpv.core.data.network.BackendHttpException(500, "boom"),
        )

        vm.refreshPendingVerifications(); runCurrent()

        coVerify(atLeast = 2) { actionableSales.refresh() } // el arranque diferido y el regreso
        assertThat(vm.pendingVerificationsCount.value).isEqualTo(1)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `C6 sin el modulo de inventario serializado Inicio no le pregunta al servidor`() = runTest(testDispatcher) {
        every { modulesRepository.isModuleEnabled("SERIALIZED_INVENTORY") } returns false
        val vm = createViewModel()
        advanceTimeBy(3_500); runCurrent()

        vm.refreshPendingVerifications(); runCurrent()

        coVerify(exactly = 0) { actionableSales.refresh() }
        vm.viewModelScope.cancel()
    }

    // ========================================
    // D669: DEVOLUCIÓN PEDIDA POR EL POS CON LA TERMINAL BLOQUEADA
    // ========================================

    private suspend fun pedirDevolucion(requestId: String, amountCents: Long? = null, tipRefundCents: Int? = null) {
        withContext(Dispatchers.IO) {
            kotlinx.coroutines.withTimeout(5_000) { fakeSocketEvents.subscriptionCount.first { it > 0 } }
        }
        fakeSocketEvents.emit(com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalRefundRequest(
            requestId = requestId, paymentId = "pay-1", maxRefundableCents = 1000, reason = null,
            venueId = "venue-123", timestamp = "2026-11-21T12:00:00Z", amountCents = amountCents, tipRefundCents = tipRefundCents,
        ))
    }

    @Test
    fun `P2 D669 terminal bloqueada - la devolucion del POS no se abre y se le dice por que`() = runTest(testDispatcher) {
        every { lockScreenManager.isCurrentlyLocked() } returns true
        val vm = createViewModel()

        pedirDevolucion("refund-bloqueada")

        verify(exactly = 1) {
            socketManager.emitTerminalRefundResult("refund-bloqueada", "rejected", "La terminal está bloqueada desde Avoqado. No se abrió el reembolso.")
        }
        verify(exactly = 0) { socketManager.emitTerminalRefundResult("refund-bloqueada", "opened", any()) }
        verify(exactly = 0) { remotePaymentCoordinator.submitSocketRefundRequest(any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P2 D669 terminal en mantenimiento - la devolucion del POS tampoco se abre`() = runTest(testDispatcher) {
        every { maintenanceManager.isCurrentlyInMaintenance() } returns true
        val vm = createViewModel()

        pedirDevolucion("refund-mantenimiento")

        verify(exactly = 1) {
            socketManager.emitTerminalRefundResult("refund-mantenimiento", "rejected", "La terminal está en mantenimiento. No se abrió el reembolso.")
        }
        verify(exactly = 0) { remotePaymentCoordinator.submitSocketRefundRequest(any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `D669 sin candado la devolucion del POS se abre como siempre`() = runTest(testDispatcher) {
        val vm = createViewModel()

        pedirDevolucion("refund-libre")

        verify(exactly = 1) { remotePaymentCoordinator.submitSocketRefundRequest(match { it.socketRequestId == "refund-libre" }) }
        // «La abrí» lo contesta la pantalla cuando el pago ya quedó enfrente (`HojaDelPagoTrasDevolverTest`).
        verify(exactly = 0) { socketManager.emitTerminalRefundResult("refund-libre", any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    // D669 (Codex r2 #2): el último evento del socket se reentrega a cada HomeViewModel nuevo; una devolución ya contestada no se
    // vuelve a abrir (con la terminal ya desbloqueada abría lo que la tablet dio por rechazado) ni a contestar.
    @Test
    fun `P2 D669 una devolucion ya contestada que se reentrega no se vuelve a abrir ni a contestar`() = runTest(testDispatcher) {
        every { remotePaymentCoordinator.esDevolucionNueva("refund-repetida") } returns false
        val vm = createViewModel()

        pedirDevolucion("refund-repetida")

        verify(exactly = 0) { socketManager.emitTerminalRefundResult("refund-repetida", any(), any()) }
        verify(exactly = 0) { remotePaymentCoordinator.submitSocketRefundRequest(any()) }
        vm.viewModelScope.cancel()
    }

    // ========================================
    // hz:15ec4b14:D7: LA CAJA ELIGIÓ UN IMPORTE
    // ========================================

    @Test
    fun `P1 D7 el importe y la propina que se eligieron en la caja llegan a la pantalla, y aqui no se dice que ya abrio`() = runTest(testDispatcher) {
        val vm = createViewModel().apply { devuelveUnaParte = { true } }

        pedirDevolucion("refund-parcial", amountCents = 5_000, tipRefundCents = 0)

        verify(exactly = 1) {
            remotePaymentCoordinator.submitSocketRefundRequest(
                match { it.socketRequestId == "refund-parcial" && it.amountCents == 5_000L && it.tipRefundCents == 0 },
            )
        }
        verify(exactly = 0) { socketManager.emitTerminalRefundResult("refund-parcial", any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 D7 la terminal que solo reembolsa completo no se abre con el total cuando le piden una parte`() = runTest(testDispatcher) {
        val vm = createViewModel().apply { devuelveUnaParte = { false } }

        pedirDevolucion("refund-parcial", amountCents = 5_000)

        verify(exactly = 0) { remotePaymentCoordinator.submitSocketRefundRequest(any()) }
        verify(exactly = 1) {
            socketManager.emitTerminalRefundResult("refund-parcial", "rejected", match { it.startsWith("Esta terminal sólo reembolsa el cobro completo") }, any())
        }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `D7 sin importe se abre como siempre, tambien en la que solo reembolsa completo`() = runTest(testDispatcher) {
        val vm = createViewModel().apply { devuelveUnaParte = { false } }

        pedirDevolucion("refund-completa")

        verify(exactly = 1) { remotePaymentCoordinator.submitSocketRefundRequest(match { it.amountCents == null && it.tipRefundCents == null }) }
        verify(exactly = 0) { socketManager.emitTerminalRefundResult("refund-completa", any(), any(), any()) }
        vm.viewModelScope.cancel()
    }
}
