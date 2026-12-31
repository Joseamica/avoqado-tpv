package com.jaac.avoqado_tpv.core.presentation.viewmodels

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.manager.LockScreenManager
import com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.session.SessionEvent
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.domain.events.VenueStatusEvent
import com.jaac.avoqado_tpv.features.authentication.domain.models.VenueStatus
import com.jaac.avoqado_tpv.core.util.HeartbeatScheduler
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommand
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandPriority
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandType
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutor
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandExpiry
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandTarget
import com.jaac.avoqado_tpv.core.data.repository.HeartbeatRepository
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.features.ordering.domain.ProductRepository
import com.jaac.avoqado_tpv.core.data.local.mappers.toCategoryEntities
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRepository
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.ImpresionNoEmpezada
import com.jaac.avoqado_tpv.core.util.ConnectionEventManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.core.util.UpdateCheckManager
import com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator
import com.jaac.avoqado_tpv.features.modules.domain.model.ModuleSalesGoal
import com.jaac.avoqado_tpv.features.modules.domain.model.SalesGoalPeriod
import com.jaac.avoqado_tpv.features.modules.domain.model.SalesGoalSource
import com.jaac.avoqado_tpv.features.modules.domain.model.SalesGoalType
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.timeclock.data.Asistencia
import com.jaac.avoqado_tpv.features.timeclock.data.ColaDeChecadas
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import javax.inject.Inject

/**
 * HomeViewModel
 *
 * Handles home screen actions including logout.
 * Also handles Socket.IO events for system alerts, admin commands, and hardware status.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val socketManager: SocketManager,
    private val secureStorage: SecureStorage,
    // 🔧 Blumon SDK Initialization - Triggered after login for early payment readiness
    private val initializationManager: InitializationManager,
    // 🏪 Get merchants from backend to use correct serial for SDK init
    private val getMerchantsUseCase: GetMerchantsUseCase,
    // 🎮 Remote Command System
    private val commandExecutor: CommandExecutor,
    // 📡 HTTP ACK for commands received via Socket.IO
    private val heartbeatRepository: HeartbeatRepository,
    val lockScreenManager: LockScreenManager,
    val maintenanceManager: MaintenanceManager,
    // 📦 Product Cache Warm-up (Performance Optimization)
    private val productRepository: ProductRepository,
    private val catalogoGuardado: CatalogoGuardado,
    private val productCategoryDao: ProductCategoryDao,
    // 🎯 Sales Goal API
    private val apiService: ApiService,
    // 🔄 Connection restored events for auto-retry
    private val connectionEventManager: ConnectionEventManager,
    private val terminalConfigRepository: TerminalConfigRepository,
    private val merchantRepository: MerchantRepository,
    private val deviceInfoManager: DeviceInfoManager,
    // 🔶 AngelPay startup auth — fires automatically when AngelPay flavor + creds
    // available so discovery happens without waiting for the cashier to click
    // Cobrar. Provider<T> defers construction so PAX flavors don't pay the SDK
    // init cost at HomeViewModel creation time.
    private val angelPaySdkGatewayProvider: javax.inject.Provider<AngelPaySdkGateway>,
    private val angelPayAuthRepositoryProvider: javax.inject.Provider<AngelPayAuthRepository>,
    // 🔁 T26: la Nexgo recupera su auth de AngelPay SOLA al volver la red. Provider por la misma
    // razón que el de arriba: en PAX nunca se resuelve (el candado de sabor va antes del get()).
    private val angelPayAuthRecoveryProvider: javax.inject.Provider<com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRecovery>,
    // 🔁 T26: `hasServer` que sube a true también despierta la recuperación de AngelPay.
    private val connectionStateManager: com.jaac.avoqado_tpv.core.util.ConnectionStateManager,
    // 📡 Socket.IO Payment Bridge - Forward socket payment requests to the remote-payment bus
    private val remotePaymentCoordinator: com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCoordinator,
    private val printerManager: com.jaac.avoqado_tpv.core.printer.PrinterManager,
    // 📦 Update Check Manager - Check for app updates after login
    private val updateCheckManager: UpdateCheckManager,
    // 🔄 Session Manager - Observe token refresh for Socket.IO reconnection
    private val sessionManager: SessionManager,
    // 💳 Payment Queue - Reset failed payments on reconnection
    private val paymentQueueRepository: PaymentQueueRepository,
    private val paymentQueueStateManager: PaymentQueueStateManager,
    // 📊 Observability - Production error tracking (Crashlytics + Remote + File)
    private val observabilityManager: com.jaac.avoqado_tpv.core.observability.ObservabilityManager,
    // 🔄 Order Sync - Cleanup on logout to prevent memory leaks (PAX A80 1GB)
    private val orderSyncCoordinator: OrderSyncCoordinator,
    // ⏱ Attendance state for WelcomeScreen timeclock card
    private val timeEntryRepository: TimeEntryRepository,
    // ⏱ Lo que la terminal sabe del turno de ESTA persona, con y sin red, y lo que checó aquí y sigue por subir
    private val colaDeChecadas: ColaDeChecadas,
    private val tpvSettingsRepository: TpvSettingsRepository,
    // 📸 La tarjeta «Pendientes» de Inicio: la lista guardada en la terminal (también sin señal) y su refresco
    private val actionableSales: com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository,
    private val modulesRepository: com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository,
    // 🖨️ ¿Un cobro tiene ahora el lector? (el recibo que pide un POS espera a que lo suelte)
    private val paymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger,
) : ViewModel() {

    // ═══════════════════════════════════════════════════════════════════════════
    // BLUMON SDK INITIALIZATION STATE
    // Used to block UI until SDK is ready for payments
    // ═══════════════════════════════════════════════════════════════════════════

    // True while SDK is initializing (shows loader)
    private val _isBlumonInitializing = MutableStateFlow(true)
    val isBlumonInitializing: StateFlow<Boolean> = _isBlumonInitializing.asStateFlow()

    // True when SDK is ready for payments
    private val _isBlumonReady = MutableStateFlow(false)
    val isBlumonReady: StateFlow<Boolean> = _isBlumonReady.asStateFlow()

    /** Vacía = el SERVIDOR contestó que esta terminal no tiene cuentas de pago: el Inicio no espera al lector. */
    val cuentasDePago by lazy { merchantRepository.getMerchants() }

    // Error message if initialization failed (null if no error)
    private val _blumonInitError = MutableStateFlow<String?>(null)
    val blumonInitError: StateFlow<String?> = _blumonInitError.asStateFlow()

    // Elapsed seconds since Blumon init started (for progressive warnings)
    private val _blumonInitElapsedSeconds = MutableStateFlow(0)
    val blumonInitElapsedSeconds: StateFlow<Int> = _blumonInitElapsedSeconds.asStateFlow()

    // Job reference for Blumon init (so it can be cancelled)
    private var blumonInitJob: Job? = null

    private companion object {
        const val BLUMON_INIT_MAX_ATTEMPTS = 4
        const val BLUMON_INIT_SETTLE_DELAY_MS = 2_000L

        /** Lo más que un recibo pedido desde un POS espera para ARRANCAR. A los 30 s el SERVIDOR deja de esperar: quedan 8 s para el papel. */
        const val TOPE_PARA_ARRANCAR_EL_RECIBO_MS = 22_000L
        const val SOLO_REEMBOLSA_COMPLETO = "Esta terminal sólo reembolsa el cobro completo y no se abrió. Devuelve ese importe de otra forma, " +
            "o reembolsa todo y vuelve a cobrar la diferencia."

        /** Lo más que ese recibo espera a que un cobro suelte el lector: poco, para que la cajera lea la respuesta antes de pasar a otra venta. */
        const val ESPERA_DEL_LECTOR_MS = 5_000L
        const val PAUSA_DEL_LECTOR_MS = 500L
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // USER PROFILE STATE
    // ═══════════════════════════════════════════════════════════════════════════

    // Staff name for personalized greeting
    private val _staffName = MutableStateFlow("Usuario")
    val staffName: StateFlow<String> = _staffName.asStateFlow()

    // Clock-in time (placeholder for future clock-in feature)
    private val _clockInTime = MutableStateFlow<String?>(null)
    val clockInTime: StateFlow<String?> = _clockInTime.asStateFlow()

    // ═══════════════════════════════════════════════════════════════════════════
    // SYSTEM ALERTS & ADMIN COMMANDS
    // ═══════════════════════════════════════════════════════════════════════════

    // System alerts for UI (info, warning, error, critical)
    private val _systemAlerts = MutableSharedFlow<SocketEvent.SystemAlert>(replay = 0, extraBufferCapacity = 10)
    val systemAlerts: SharedFlow<SocketEvent.SystemAlert> = _systemAlerts.asSharedFlow()

    // Admin commands from dashboard (maintenance mode, reload, disable, shutdown)
    private val _adminCommands = MutableSharedFlow<SocketEvent.TPVCommand>(replay = 0, extraBufferCapacity = 5)
    val adminCommands: SharedFlow<SocketEvent.TPVCommand> = _adminCommands.asSharedFlow()

    // Inventory alerts (low stock, out of stock)
    private val _inventoryAlerts = MutableSharedFlow<SocketEvent>(replay = 0, extraBufferCapacity = 10)
    val inventoryAlerts: SharedFlow<SocketEvent> = _inventoryAlerts.asSharedFlow()

    // Hardware status updates (printer, card reader)
    private val _hardwareStatus = MutableSharedFlow<SocketEvent>(replay = 0, extraBufferCapacity = 10)
    val hardwareStatus: SharedFlow<SocketEvent> = _hardwareStatus.asSharedFlow()

    // ═══════════════════════════════════════════════════════════════════════════
    // VENUE STATUS (for mid-session detection)
    // ═══════════════════════════════════════════════════════════════════════════

    // Current venue status from SecureStorage
    private val _venueStatus = MutableStateFlow(secureStorage.getVenueStatus())
    val venueStatus: StateFlow<VenueStatus> = _venueStatus.asStateFlow()

    // Venue status change events (for UI reactions like forced logout)
    private val _venueStatusEvents = MutableSharedFlow<VenueStatusEvent>(replay = 0, extraBufferCapacity = 5)
    val venueStatusEvents: SharedFlow<VenueStatusEvent> = _venueStatusEvents.asSharedFlow()

    // ═══════════════════════════════════════════════════════════════════════════
    // SALES GOAL (staff performance tracking)
    // ═══════════════════════════════════════════════════════════════════════════

    // All effective sales goals for the logged-in staff (resolved via venue > org hierarchy)
    private val _salesGoals = MutableStateFlow<List<ModuleSalesGoal>>(emptyList())
    val salesGoals: StateFlow<List<ModuleSalesGoal>> = _salesGoals.asStateFlow()

    // ═══════════════════════════════════════════════════════════════════════════
    // PENDING VERIFICATIONS (non-blocking proof-of-sale)
    // ═══════════════════════════════════════════════════════════════════════════

    // La única puerta a «Pendientes» es la tarjeta de Inicio: su cuenta sale de la lista GUARDADA (servidor + ventas locales +
    // capturas en la cola, PENDING y FAILED), no de una consulta, para que sin señal y tras reiniciar la puerta siga ahí.
    private val pendingStaff = MutableStateFlow<String?>(null)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val pendingVerificationsCount: StateFlow<Int> = pendingStaff
        .flatMapLatest { staff -> staff?.let { actionableSales.observe(it).map { s -> s.items.size } } ?: flowOf(0) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    // Pull-to-refresh state
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // ═══════════════════════════════════════════════════════════════════════════
    // ATTENDANCE STATE (for WelcomeScreen timeclock card + button gating)
    // ═══════════════════════════════════════════════════════════════════════════

    private val _asistencia = MutableStateFlow(Asistencia(null))
    val asistencia: StateFlow<Asistencia> = _asistencia.asStateFlow()

    private val _requireClockInToLogin = MutableStateFlow(false)
    val requireClockInToLogin: StateFlow<Boolean> = _requireClockInToLogin.asStateFlow()

    private val _isAttendanceLoading = MutableStateFlow(true)
    val isAttendanceLoading: StateFlow<Boolean> = _isAttendanceLoading.asStateFlow()
    private var lecturaDeAsistencia: Job? = null
    @Volatile private var yaSeLeyo = false
    @Volatile private var firmaPedida = false

    private val initStartTime = System.currentTimeMillis()

    // hz:41d22374:D2 (Codex r2 #5): ANTES del `init`. Declaradas después, Kotlin las inicializaba DESPUÉS de que el `init`
    // arrancaba el primer refresco: `refrescoDelNegocio` quedaba en null (al volver la red no se cancelaba el que esperaba y
    // corrían dos series de reintentos) y el «último refresco» en 0.
    private var refrescoDelNegocio: Job? = null

    init {
        Timber.d("[PERF] HomeVM.init START at ${initStartTime}ms")

        // ═══════════════════════════════════════════════════════════════════
        // CRITICAL (immediate) — needed for UI and real-time
        // ═══════════════════════════════════════════════════════════════════
        initializeObservability()
        loadStaffInfo()
        connectSocketIfNeeded()
        collectSocketEvents()
        observeTokenRefresh()

        // ═══════════════════════════════════════════════════════════════════
        // DEFERRED — staggered to avoid thread pool congestion on 1GB RAM
        // Each function has an internal delay before doing real work.
        // UnconfinedTestDispatcher skips delays automatically in tests.
        // ═══════════════════════════════════════════════════════════════════
        fetchAttendanceState()                // immediate — needed for button gating
        viewModelScope.launch { colaDeChecadas.cambios.collect { fetchAttendanceState(deFondo = true, primeroLoDeAqui = true) } }
        listenForConnectionRestored()       // delay(1_000)
        if (BuildConfig.ENABLE_PAX_SDK) {
            initializeBlumonSDK()           // delay(2_000) — blocks UI until ready (PAX only)
        } else {
            // Nexgo/AngelPay builds do not have Pax native libs.
            _isBlumonInitializing.value = false
            _isBlumonReady.value = true
            _blumonInitError.value = null
            Timber.i("🔶 [HomeViewModel] Skipping Blumon init on non-PAX build")
            // Auto-trigger AngelPay auth on startup so discovery fires without
            // waiting for the cashier to click Cobrar. Without this, the auth
            // is lazy on first payment attempt → discovered merchants only
            // appear in the dashboard AFTER the cashier triggers a charge,
            // which forces a chicken-and-egg setup. Fire-and-forget on IO so
            // it never blocks UI rendering. Provider<T> defers actual class
            // construction so this is a no-op on PAX flavors (where AngelPay
            // AAR isn't on the runtime classpath).
            triggerAngelPayStartupAuthIfApplicable()
        }
        fetchSalesGoal()                    // delay(2_500)
        warmUpProductCache()                // delay(3_000)
        refrescarDatosDelNegocio()          // delay(3_000) — D50: razón social y RFC del ticket
        subirCuentasDeOrdenesPendientes()   // delay(3_500) — D34: lo que quedó de «Órdenes» sin subir
        checkForUpdates()                   // delay(4_000)
        loadInitialQueueCounts()            // delay(3_000)
        fetchPendingVerificationsCount()    // delay(3_000)

        Timber.d("[PERF] HomeVM.init ALL LAUNCHED in ${System.currentTimeMillis() - initStartTime}ms")
    }


    /**
     * D50: los datos del negocio para el ticket (el emisor de Facturación) al abrir Inicio y al volver la red, no sólo con el PIN:
     * tras actualizar la app, lo que dejó la versión anterior ya no se imprime (no dice de qué negocio es), y una sesión guardada
     * no pasa por el PIN. Una vez: si falla o llega incompleto, lo trae la vuelta siguiente del latido (`AuthRepository.alLatido`,
     * cada 2 min 30 s), el único que lo vuelve a pedir (hz:41d22374:D2, Codex r12 #3: dos series sumaban GET de más).
     * Uno a la vez (Codex r1 #5): al volver la red, el nuevo reemplaza al que esperaba. El orden entre éste y el del PIN lo cuida
     * `AuthRepository`.
     */
    private fun refrescarDatosDelNegocio(skipDelay: Boolean = false) {
        refrescoDelNegocio?.cancel()
        refrescoDelNegocio = viewModelScope.launch(Dispatchers.IO) {
            if (!skipDelay) delay(3_000)
            val venueId = secureStorage.getVenueId() ?: return@launch
            authRepository.refrescarDatosDelNegocio(venueId, enSegundoPlano = true)
        }
    }

    /**
     * D34 (founder, 20-nov): «Órdenes» se quitó de la terminal. Su pantalla era la ÚNICA que subía las cuentas que se
     * guardaron en la terminal sin red (`OrderSyncCoordinator.syncPendingOrders`, al abrirla y al volver la red con ella
     * abierta). Sin pantalla, una cuenta que quedó pendiente en una terminal que se actualiza no subiría nunca: ahora la sube
     * el Inicio, al abrir y cada vez que vuelve la red. Sin nada pendiente no hace nada (consulta Room y sale). Nunca truena el
     * Inicio: un fallo sólo se anota y se reintenta con la siguiente red.
     */
    private fun subirCuentasDeOrdenesPendientes(skipDelay: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!skipDelay) delay(3_500)
            val venueId = secureStorage.getVenueId() ?: return@launch
            runCatching { orderSyncCoordinator.syncPendingOrders(venueId) }
                .onFailure { Timber.w(it, "🔁 [D34] No se pudieron subir las cuentas de Órdenes pendientes; se reintenta con la red") }
        }
    }

    /**
     * 📦 Warm up product cache in background
     *
     * Fetches products and categories from backend and saves to Room DB.
     * This ensures that when user clicks "Quick Order" or opens a table,
     * the menu loads INSTANTLY from cache (0ms latency).
     *
     * Solves: "Skipped 40+ frames" delay on Quick Order click.
     */
    private fun warmUpProductCache(skipDelay: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Stagger: wait for critical coroutines + Blumon SDK to settle
                if (!skipDelay) delay(3_000)

                val start = System.currentTimeMillis()
                Timber.d("[PERF] HomeVM.warmUpProductCache START")
                val venueId = secureStorage.getVenueId() ?: return@launch
                val cachedAt = System.currentTimeMillis()

                // Fetch products
                catalogoGuardado.refrescar(venueId).fold(
                    onSuccess = { products ->
                        Timber.i("✅ [HomeViewModel] Cached ${products.size} products")
                    },
                    onFailure = { e ->
                        Timber.w(e, "⚠️ [HomeViewModel] Failed to cache products")
                    }
                )

                // Fetch categories
                productRepository.getCategories(venueId).fold(
                    onSuccess = { categories ->
                        productCategoryDao.upsertCategories(categories.toCategoryEntities(venueId, cachedAt))
                        Timber.i("✅ [HomeViewModel] Cached ${categories.size} categories")
                    },
                    onFailure = { e ->
                        Timber.w(e, "⚠️ [HomeViewModel] Failed to cache categories")
                    }
                )

                Timber.d("[PERF] HomeVM.warmUpProductCache DONE (${System.currentTimeMillis() - start}ms)")
            } catch (e: Exception) {
                Timber.e(e, "⚠️ [HomeViewModel] Error warming up cache")
            }
        }
    }

    /**
     * 👤 Load Staff Information
     *
     * Loads the current logged-in staff member's name for personalized greeting.
     * Clock-in time is a placeholder for future implementation.
     */
    /**
     * 📊 Initialize Observability System
     *
     * Sets up Crashlytics custom keys (venueId, terminalId, userId) so that
     * non-fatal errors in Firebase Console can be filtered by terminal.
     * Also activates RemoteLogger (Socket.IO) and FileLogger (offline).
     */
    private fun initializeObservability() {
        val terminalId = deviceInfoManager.getSerialNumber()
        // T26: el serial REAL del aparato. Application.onCreate ya no lo escribe (allí sólo
        // existía TerminalConfig.serialNumber = DEFAULT_SERIAL, el serial de un comercio Blumon).
        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setTerminalSerial(terminalId)
        val venueId = secureStorage.getVenueId() ?: return
        val userId = secureStorage.getStaffId() ?: "unknown"
        observabilityManager.initialize(
            venueId = venueId,
            terminalId = terminalId,
            userId = userId
        )
    }

    private fun loadStaffInfo() {
        viewModelScope.launch {
            val start = System.currentTimeMillis()
            Timber.d("[PERF] HomeVM.loadStaffInfo START")
            val name = authRepository.getStaffName() ?: "Usuario"
            _staffName.value = name
            Timber.d("[PERF] HomeVM.loadStaffInfo DONE (${System.currentTimeMillis() - start}ms)")

            // Clock-in time - placeholder for now
            // TODO: Implement clock-in feature and load actual clock-in time
            _clockInTime.value = null
        }
    }

    /**
     * ⏱ Fetch Attendance State
     *
     * Loads the current time entry and requireClockInToLogin setting
     * for the logged-in staff member. Used by WelcomeScreen to:
     * - Show TimeclockStatusCard with real-time status
     * - Gate action buttons when clock-in is required
     *
     * [deFondo] = nadie la pidió ([ponerAlDiaLaAsistencia]): no dice «Cargando…» y, si falla, deja lo que se veía.
     * [primeroLoDeAqui] = mientras el SERVIDOR contesta, enseña lo que ya sabe la terminal, sin «Cargando…».
     */
    private fun fetchAttendanceState(deFondo: Boolean = false, primeroLoDeAqui: Boolean = false): Job {
        lecturaDeAsistencia?.cancel() // si llegara al final, una respuesta vieja taparía la salida que se acaba de registrar
        return viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!deFondo && !primeroLoDeAqui) _isAttendanceLoading.value = true
                val venueId = secureStorage.getVenueId() ?: return@launch
                val staffId = secureStorage.getStaffId() ?: return@launch

                // Load requireClockInToLogin setting
                val settings = tpvSettingsRepository.getCurrentSettings()
                _requireClockInToLogin.value = settings.requireClockInToLogin

                if (primeroLoDeAqui) {
                    val ultima = _asistencia.value
                    val deAqui = colaDeChecadas.loQueSabe(venueId, staffId, ultima.sinConexion)
                    // Antes de la primera respuesta, o tras un «no» del SERVIDOR, lo guardado puede apagar los botones (acaba de salir), nunca encenderlos.
                    val puedeEncender = yaSeLeyo && (ultima.error == null || ultima.sinConexion)
                    if (puedeEncender || deAqui.turno == null) publicar(deAqui) else if (!deFondo) _isAttendanceLoading.value = true
                }
                val leida = colaDeChecadas.asistencia(venueId, staffId) { timeEntryRepository.ultimosTurnos(venueId, staffId, deFondo) }
                if (!isActive) return@launch
                // Un «no» del SERVIDOR a una lectura que nadie pidió deja el turno que se veía. Sin conexión sí se publica: la tarjeta lo dice.
                val noContestoDelTurno = deFondo && leida.error != null && !leida.sinConexion
                publicar(if (noContestoDelTurno) leida.copy(turno = _asistencia.value.turno) else leida)
                yaSeLeyo = true
                if (!leida.sinConexion && (settings.requireClockInToLogin || leida.turno != null)) pedirFirmaDelChecador()
                Timber.d("⏱ [Attendance] Turno: ${leida.turno?.status ?: "ninguno"} | sin conexión: ${leida.sinConexion} | por enviar: ${leida.porEnviar}")
            } catch (e: CancellationException) {
                throw e // la cortó una lectura más nueva: no es un error
            } catch (e: Exception) {
                Timber.e(e, "❌ [Attendance] Error fetching attendance state")
            } finally {
                if (isActive) _isAttendanceLoading.value = false
            }
        }.also { lecturaDeAsistencia = it }
    }

    private fun publicar(asistencia: Asistencia) {
        _asistencia.value = asistencia
        _clockInTime.value = asistencia.turno?.let { "Desde las ${it.clockInTime.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}" }
    }

    /** La hora de las checadas y el cronómetro de la tarjeta. */
    val zonaDelNegocio: java.time.ZoneId get() = com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)

    /**
     * hz:47a60776:D2: sin su firma, lo que checara sin internet no se podría mandar. Le falta a quien ya estaba adentro cuando se actualizó la app:
     * se pide de fondo, para que no lo descubra el día que se caiga la red. Donde la entrada es opcional, sólo a quien tiene turno abierto. Una vez
     * por Inicio y por reconexión: la asistencia se lee cada 15 s, y con un PIN que ya cambió serían intentos de entrar.
     */
    private fun pedirFirmaDelChecador() {
        if (firmaPedida || secureStorage.getFirmaChecador() != null) return
        firmaPedida = true
        viewModelScope.launch(Dispatchers.IO) { authRepository.comprobarMiPin() }
    }

    /** Al abrir «¿Registrar tu salida?»: tras un turno largo, la terminal puede no saber que el negocio ya pide foto. Sin red vale lo guardado. */
    suspend fun ponerAlDiaLasFotos() {
        secureStorage.getSerialNumber()?.let { tpvSettingsRepository.refreshFromTerminalConfig(it) }
    }

    /** «Entendido»: su persona ya leyó qué pasó con esa checada. */
    fun entendido(llave: String) = colaDeChecadas.quitar(llave)

    /**
     * 🔄 Refresh Attendance State
     *
     * Public method to re-fetch attendance status after returning
     * from TimeclockScreen (clock-in/out). Con el SERVIDOR lento, Inicio no deja vender a quien acaba de leer «Salida guardada».
     */
    fun refreshAttendance() {
        fetchAttendanceState(primeroLoDeAqui = true)
    }

    /**
     * hz:784afc7f:D3: la vuelve a leer con el Inicio a la vista ([com.jaac.avoqado_tpv.core.presentation.screens.AsistenciaAlDia]): la entrada
     * o el descanso se pudo marcar en la tablet. Nunca corta una lectura en curso: con el SERVIDOR lento, ninguna terminaría. Y si la persona
     * sale del Inicio, la suelta: nadie la está viendo.
     */
    suspend fun ponerAlDiaLaAsistencia() {
        val laPide = tpvSettingsRepository.getCurrentSettings().requireClockInToLogin // pudo cambiar en Ajustes sin que el Inicio naciera otra vez
        _requireClockInToLogin.value = laPide
        if (!laPide || lecturaDeAsistencia?.isActive == true) return
        val lectura = fetchAttendanceState(deFondo = true)
        try {
            lectura.join()
        } finally {
            lectura.cancel()
        }
    }

    /**
     * 🎯 Fetch Sales Goals
     *
     * Fetches all effective sales goals from the backend using the plural endpoint.
     * Falls back to the singular endpoint for backward compatibility with older backends.
     *
     * **Resolution hierarchy (handled by backend):**
     * 1. Venue-level goals (if configured) → source: VENUE
     * 2. Organization-level goals (fallback) → source: ORGANIZATION
     * 3. Empty list (no goals configured)
     */
    private fun fetchSalesGoal(skipDelay: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!skipDelay) delay(2_500) // Stagger: sales goal is non-critical for initial render
                val start = System.currentTimeMillis()
                Timber.d("[PERF] HomeVM.fetchSalesGoal START")

                // Try plural endpoint first (new backend)
                try {
                    val multiResponse = apiService.getSalesGoals()
                    if (multiResponse.isSuccessful) {
                        val goals = multiResponse.body()?.salesGoals?.map { dto ->
                            mapDtoToGoal(dto)
                        } ?: emptyList()
                        _salesGoals.value = goals
                        Timber.i("✅ [HomeViewModel] Sales goals loaded: ${goals.size} goals")
                        goals.forEach { g ->
                            Timber.d("  → ${g.currentSales}/${g.goal} (${g.period}, source=${g.source})")
                        }
                        Timber.d("[PERF] HomeVM.fetchSalesGoal DONE (${System.currentTimeMillis() - start}ms)")
                        return@launch
                    }
                } catch (e: Exception) {
                    Timber.d("ℹ️ [HomeViewModel] Plural endpoint not available, falling back to singular")
                }

                // Fallback to singular endpoint (old backend — backward compat)
                val response = apiService.getSalesGoal()
                if (response.isSuccessful) {
                    val goalDto = response.body()?.salesGoal
                    if (goalDto != null) {
                        _salesGoals.value = listOf(mapDtoToGoal(goalDto))
                        Timber.i("✅ [HomeViewModel] Sales goal loaded (singular fallback): ${goalDto.currentSales}/${goalDto.goal}")
                    } else {
                        _salesGoals.value = emptyList()
                        Timber.d("ℹ️ [HomeViewModel] No sales goal configured for this staff/venue")
                    }
                } else {
                    Timber.w("⚠️ [HomeViewModel] Failed to fetch sales goal: ${response.code()}")
                    _salesGoals.value = emptyList()
                }
                Timber.d("[PERF] HomeVM.fetchSalesGoal DONE (${System.currentTimeMillis() - start}ms)")
            } catch (e: Exception) {
                Timber.e(e, "❌ [HomeViewModel] Error fetching sales goals")
                _salesGoals.value = emptyList()
            }
        }
    }

    /**
     * Map a SalesGoalDto to domain model ModuleSalesGoal
     */
    private fun mapDtoToGoal(dto: com.jaac.avoqado_tpv.core.data.network.SalesGoalDto): ModuleSalesGoal {
        return ModuleSalesGoal(
            goal = dto.goal.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO,
            goalType = when (dto.goalType?.uppercase()) {
                "QUANTITY" -> SalesGoalType.QUANTITY
                else -> SalesGoalType.AMOUNT
            },
            period = when (dto.period.uppercase()) {
                "WEEKLY" -> SalesGoalPeriod.WEEKLY
                "MONTHLY" -> SalesGoalPeriod.MONTHLY
                else -> SalesGoalPeriod.DAILY
            },
            currentSales = dto.currentSales.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO,
            staffId = dto.staffId,
            source = when (dto.source?.lowercase()) {
                "organization" -> SalesGoalSource.ORGANIZATION
                else -> SalesGoalSource.VENUE
            }
        )
    }

    /**
     * 🔄 Refresh Sales Goals
     *
     * Public method to manually refresh the sales goals.
     * Called after a payment is completed to update progress.
     */
    fun refreshSalesGoal() {
        fetchSalesGoal()
    }

    /**
     * 📸 La cuenta de «Pendientes» se ve en cuanto abre Inicio (la lista guardada); el refresco del servidor va diferido.
     */
    private fun fetchPendingVerificationsCount() {
        pendingStaff.value = secureStorage.getStaffId()
        viewModelScope.launch {
            delay(3_000) // Deferred startup
            refreshActionableSales()
        }
    }

    /**
     * 📸 Cada vez que Inicio vuelve: la cuenta sigue a la sesión y la lista guardada se refresca con el servidor. Un fallo (sin
     * señal o del servidor) no la pone en cero: se queda lo guardado.
     */
    fun refreshPendingVerifications() {
        pendingStaff.value = secureStorage.getStaffId()
        viewModelScope.launch { refreshActionableSales() }
    }

    /** Sólo con SERIALIZED_INVENTORY: sin el módulo, el servidor contestaría 403 en cada regreso a Inicio. */
    private suspend fun refreshActionableSales() {
        if (!modulesRepository.isModuleEnabled(com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository.MODULE_SERIALIZED_INVENTORY)) return
        actionableSales.refresh().onFailure { Timber.w(it, "📸 No se pudo refrescar «Pendientes»: se queda la lista guardada") }
    }

    /**
     * 🔄 Refresh Dashboard (Pull-to-Refresh)
     *
     * Public method to manually refresh all dashboard data.
     * Called from WelcomeScreen pull-to-refresh gesture.
     * Refreshes sales goal and staff info without init delays.
     */
    fun refreshDashboard() {
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                fetchSalesGoal(skipDelay = true)
                loadStaffInfo()
                fetchAttendanceState()
                refreshPendingVerifications()
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    /**
     * 📦 Check for App Updates
     *
     * Called on app startup after login to check if a newer version is available.
     * If an update is available:
     * - BANNER mode: Shows update alert in DeviceAlertBanner
     * - FORCE mode: DeviceAlertBanner + shows blocking modal
     */
    private fun checkForUpdates() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                delay(4_000) // Stagger: lowest priority, check after everything else settled
                val start = System.currentTimeMillis()
                Timber.d("[PERF] HomeVM.checkForUpdates START")
                val update = updateCheckManager.checkForUpdates()
                Timber.d("[PERF] HomeVM.checkForUpdates DONE (${System.currentTimeMillis() - start}ms)")
                if (update != null) {
                    Timber.i("✅ [HomeViewModel] Update available: ${update.versionName} (mode=${update.updateMode})")
                } else {
                    Timber.d("ℹ️ [HomeViewModel] App is up to date")
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [HomeViewModel] Error checking for updates")
            }
        }
    }

    /**
     * 🔄 Observe Token Refresh Events
     *
     * When TokenAuthenticator refreshes the JWT, Socket.IO may still be using
     * the old expired token in memory, causing infinite reconnection loops.
     * This observer reconnects Socket.IO with the fresh token from SecureStorage.
     */
    private fun observeTokenRefresh() {
        viewModelScope.launch {
            sessionManager.sessionEvents.collect { event ->
                if (event is SessionEvent.TokenRefreshed) {
                    Timber.d("🔄 [HomeViewModel] Token refreshed - reconnecting socket with fresh token")
                    socketManager.reconnectWithFreshToken()
                }
            }
        }
    }

    /**
     * 🔌 Connect Socket.IO if session was restored
     *
     * When the app restarts with a valid session, LoginViewModel is bypassed,
     * so we need to connect to Socket.IO from HomeViewModel.
     *
     * This ensures:
     * - Real-time events work after app restart
     * - TPV commands are received from dashboard
     * - System alerts are delivered
     *
     * Pattern: Check if already connected, if not, connect using stored credentials.
     */
    private fun connectSocketIfNeeded() {
        viewModelScope.launch {
            try {
                val start = System.currentTimeMillis()
                Timber.d("[PERF] HomeVM.connectSocket START")
                // Check if socket is already connected (e.g., from LoginViewModel)
                if (socketManager.isCurrentlyConnected()) {
                    Timber.d("[PERF] HomeVM.connectSocket DONE (${System.currentTimeMillis() - start}ms) - already connected")
                    return@launch
                }

                // Get stored credentials
                val jwtToken = secureStorage.getToken()
                val venueId = secureStorage.getVenueId()

                if (jwtToken == null || venueId == null) {
                    Timber.w("⚠️ [Socket.IO] No credentials found - cannot connect")
                    return@launch
                }

                // Use BLUMON_ENV to determine URL (matches NetworkModule logic)
                val socketUrl = if (BuildConfig.BLUMON_ENV == "PROD") {
                    BuildConfig.SOCKET_URL  // Production: https://api.avoqado.io
                } else {
                    BuildConfig.SOCKET_URL_DEV  // Sandbox: ngrok URL
                }

                Timber.d("[PERF] HomeVM.connectSocket connecting (${System.currentTimeMillis() - start}ms since start)")
                Timber.d("🔌 [Socket.IO] URL: $socketUrl")
                Timber.d("🔌 [Socket.IO] Venue ID: $venueId")

                // Connect with JWT authentication + terminalId for direct socket routing
                socketManager.connect(
                    url = socketUrl,
                    token = jwtToken,
                    terminalId = deviceInfoManager.getSerialNumber()
                )

                // Wait for connection and join venue room
                viewModelScope.launch {
                    socketManager.isConnected.collect { connected ->
                        if (connected) {
                            Timber.i("✅ [Socket.IO] Connected on session restore")
                            socketManager.joinVenueRoom(venueId)
                            Timber.i("✅ [Socket.IO] Joined venue room: $venueId")
                        }
                    }
                }

            } catch (e: Exception) {
                Timber.e(e, "❌ [Socket.IO] Connection failed on session restore")
                // Don't block home screen on socket failure - app can work without real-time events
            }
        }
    }

    /**
     * 🔧 Initialize Blumon SDK after successful login
     *
     * **BLOCKS UI** until SDK is ready - shows loader to prevent user from going to payment
     * before SDK is initialized.
     *
     * **Why in HomeViewModel (not LoginViewModel)?**
     * - LoginViewModel gets destroyed when navigating to HomeScreen
     * - HomeViewModel persists throughout the logged-in session
     * - No risk of coroutine cancellation due to navigation
     *
     * **Flow:**
     * 1. Set isBlumonInitializing = true (shows loader)
     * 2. Wait 2 seconds for other operations to settle
     * 3. Fetch merchants from backend (to get real serial numbers)
     * 4. Use first merchant's serial for TerminalConfig
     * 5. Initialize SDK with correct serial
     * 6. Set isBlumonReady = true (hides loader, enables payment)
     *
     * Benefits:
     * - User cannot proceed to payment until SDK is ready
     * - No "NO AUTORIZADO" errors from uninitialized SDK
     * - Clear feedback to user that system is preparing
     * - OAuth + DUKPT keys downloaded in advance
     */
    private fun initializeBlumonSDK() {
        // Reset elapsed timer
        _blumonInitElapsedSeconds.value = 0

        blumonInitJob?.cancel()
        // 🔄 Start initialization - show loader
        _isBlumonInitializing.value = true
        _isBlumonReady.value = false
        _blumonInitError.value = null
        blumonInitJob = viewModelScope.launch(Dispatchers.IO) {
            val timerJob = launch {
                while (true) {
                    delay(1_000)
                    _blumonInitElapsedSeconds.value++
                }
            }

            try {
                val start = System.currentTimeMillis()
                Timber.d("[PERF] HomeVM.initBlumonSDK START")

                var attempt = 1
                while (attempt <= BLUMON_INIT_MAX_ATTEMPTS) {
                    if (attempt == 1) {
                        // ⏳ Wait for startup operations to settle on first attempt
                        delay(BLUMON_INIT_SETTLE_DELAY_MS)
                    }

                    Timber.i("🔧 [Blumon] SDK init attempt $attempt/$BLUMON_INIT_MAX_ATTEMPTS")

                    // Step 1: Fetch merchants from backend to get real serial numbers
                    val merchants = getMerchantsUseCase().firstOrNull()
                    val defaultMerchant = if (merchants.isNullOrEmpty()) {
                        Timber.w("⚠️ [Blumon] No merchants found - SDK init will use default serial")
                        null
                    } else {
                        // Step 2: Use first merchant's serial for TerminalConfig
                        val merchant = merchants.first()
                        Timber.i("🏪 [Blumon] Using merchant for SDK init: ${merchant.displayName} (${merchant.serialNumber})")
                        TerminalConfig.updateSerial(merchant.serialNumber)
                        merchant
                    }

                    // Step 3: Initialize SDK with correct serial AND posId
                    // CRITICAL: Pass posId to handle app restart after merchant switch
                    // Without this, SDK database has stale posId → "NO AUTORIZADO" on first payment
                    val result = initializationManager.ensureInitialized(defaultMerchantPosId = defaultMerchant?.posId)
                    if (result.isSuccess) {
                        Timber.d("[PERF] HomeVM.initBlumonSDK DONE (${System.currentTimeMillis() - start}ms)")
                        _isBlumonInitializing.value = false
                        _isBlumonReady.value = true
                        _blumonInitError.value = null
                        // 🛡️ CRASHLYTICS: Track Blumon SDK init success
                        try { com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().setCustomKey("blumon_sdk_status", "READY") } catch (_: Exception) {}
                        return@launch
                    }

                    val error = result.exceptionOrNull() ?: IllegalStateException("Blumon init failed without exception")
                    val canRetry = isNetworkRelatedInitError(error) && attempt < BLUMON_INIT_MAX_ATTEMPTS
                    if (canRetry) {
                        val retryDelayMs = getRetryDelayMs(attempt)
                        Timber.w(
                            error,
                            "⚠️ [Blumon] SDK init attempt $attempt failed (network). Retrying in ${retryDelayMs}ms..."
                        )
                        delay(retryDelayMs)
                        attempt++
                        continue
                    }

                    Timber.e(error, "❌ [Blumon] SDK initialization failed")
                    _isBlumonInitializing.value = false
                    _isBlumonReady.value = false
                    _blumonInitError.value = getBlumonInitUserMessage(error)
                    // 🛡️ CRASHLYTICS: Track Blumon SDK init failure with reason
                    try {
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().apply {
                            setCustomKey("blumon_sdk_status", "FAILED")
                            setCustomKey("blumon_sdk_error", error.message?.take(100) ?: "unknown")
                        }
                    } catch (_: Exception) {}
                    return@launch
                }
            } catch (e: CancellationException) {
                // Coroutine was cancelled (user tapped Cancel) — don't overwrite error state
                Timber.d("[Blumon] SDK init coroutine cancelled")
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [Blumon] Unexpected error during SDK initialization")
                _isBlumonInitializing.value = false
                _isBlumonReady.value = false
                _blumonInitError.value = getBlumonInitUserMessage(e)
            } finally {
                timerJob.cancel()
            }
        }
    }

    /**
     * ¿Este fallo de init del SDK Blumon es de red (reintentable) o no?
     *
     * Task 8 / F-5. Camina TODA la cadena de `cause` (antes solo miraba un nivel) — un
     * error de red puede llegar envuelto más de una vez antes de aterrizar aquí.
     *
     * Los dos `message.contains(...)` que quedan NO son un descuido: verificado leyendo
     * `InitializationManager.kt` (`executeInitialization()`, STEP 1, flavor `production`)
     * y decompilando `lib_services-1.2.0.0-PROD.aar` — cuando `InitializerUseCase` falla,
     * devuelve un `InitializerFailure` (tipo sellado del SDK Blumon,
     * `com.example.clean_lib_services`, NO es `Throwable`) con exactamente dos casos
     * confirmados en el .aar: `GenericFailure` y `NetworkConnectionFailure` (este último
     * es un `object` sin ninguna causa envuelta adentro — no hay nada más que
     * desenvolver). `InitializationManager` lo aplana a texto vía
     * `Exception("InitializerUseCase failed: $failure")`, así que para cuando el error
     * llega aquí el tipo real ya se perdió — solo sobrevive su representación en texto.
     *
     * Arreglo de raíz (fuera del alcance de Task 8 — NO se tocó `InitializationManager.kt`
     * aquí, es un archivo distinto a los 4 de este task): en el `if (initResult.isLeft)`
     * de `executeInitialization()`, distinguir
     * `failure is InitializerFailure.NetworkConnectionFailure` ANTES de aplanar a
     * `Exception(String)`, y envolver ese caso en un `IOException` real para que este
     * chequeo deje de necesitar texto. El mismo patrón (`message.contains("NetworkConnectionFailure")`)
     * vive también en `KioskViewModel.kt:272` — no tocado aquí por la misma razón.
     * Documentado para la siguiente tarea en vez de dejarlo en silencio.
     */
    @VisibleForTesting
    internal fun isNetworkRelatedInitError(error: Throwable): Boolean {
        val causeChain = generateSequence(error) { it.cause }.take(10)
        val matchesByType = causeChain.any {
            it is java.net.UnknownHostException ||
                it is java.net.ConnectException ||
                it is java.net.SocketTimeoutException
        }
        if (matchesByType) return true

        return error.message?.contains("NetworkConnectionFailure", ignoreCase = true) == true ||
            error.message?.contains("UnknownHostException", ignoreCase = true) == true
    }

    private fun getRetryDelayMs(attempt: Int): Long {
        return when (attempt) {
            1 -> 2_000L
            2 -> 5_000L
            3 -> 10_000L
            else -> 15_000L
        }
    }

    private fun getBlumonInitUserMessage(error: Throwable): String {
        return if (isNetworkRelatedInitError(error)) {
            "Sin conexión a internet. Verifica tu conexión WiFi e intenta de nuevo."
        } else {
            "Error al inicializar sistema de pagos. Intenta reiniciar."
        }
    }

    /**
     * 🔄 Retry Blumon SDK initialization
     * Called from UI when user taps "Reintentar" after init failure
     */
    fun retryBlumonInit() {
        if (!BuildConfig.ENABLE_PAX_SDK) {
            _isBlumonInitializing.value = false
            _isBlumonReady.value = true
            _blumonInitError.value = null
            Timber.i("🔶 [HomeViewModel] Ignoring Blumon retry on non-PAX build")
            return
        }
        Timber.i("🔧 [Blumon] Retrying SDK initialization...")
        initializeBlumonSDK()
    }

    /**
     * ❌ Cancel Blumon SDK initialization
     * Called from UI when user taps "Cancelar" after progressive warning (30s+)
     * Sets error state so user can retry later via "Reintentar" button.
     */
    fun cancelBlumonInit() {
        Timber.w("🚫 [Blumon] SDK initialization cancelled by user after ${_blumonInitElapsedSeconds.value}s")
        blumonInitJob?.cancel()
        blumonInitJob = null
        _isBlumonInitializing.value = false
        _isBlumonReady.value = false
        _blumonInitError.value = "Inicialización cancelada. Puedes reintentar cuando la conexión mejore."
    }

    /**
     * 🔄 Listen for connection restored events
     *
     * When connection is restored:
     * 1. Re-fetch merchants if still using fallback accounts
     * 2. Re-check for app updates (in case server was down on initial check)
     * 3. Reset failed payments + trigger immediate sync
     */
    private fun listenForConnectionRestored() {
        viewModelScope.launch {
            delay(1_000) // Stagger: wait for critical coroutines to settle
            connectionEventManager.connectionRestoredEvents.collect { event ->
                Timber.i("🔄 [HomeViewModel] Connection restored (after ${event.attemptsBeforeReconnection} attempts)")

                // Re-fetch merchants if still using fallback, or with none: the business may have just assigned one (hz:24d26862:D6)
                if (merchantRepository.isUsingFallback() || cuentasDePago.firstOrNull()?.isEmpty() == true) {
                    Timber.i("🔄 [HomeViewModel] Merchants are fallback or none - re-fetching from backend...")
                    retryFetchMerchantsAndReinitSDK()
                } else if (!_isBlumonReady.value && !_isBlumonInitializing.value) {
                    Timber.i("🔄 [HomeViewModel] SDK not ready after reconnection - retrying init...")
                    initializeBlumonSDK()
                }

                // 🔁 T26: la auth de AngelPay que falló sin red se recupera SOLA (sólo Nexgo).
                recuperarAngelPaySiAtorada("RED_RECUPERADA")

                // Re-fetch data that may have failed during init due to no connection
                firmaPedida = false
                fetchAttendanceState()
                fetchSalesGoal(skipDelay = true)
                warmUpProductCache(skipDelay = true)
                refrescarDatosDelNegocio(skipDelay = true)
                subirCuentasDeOrdenesPendientes(skipDelay = true)

                // Re-check for updates (in case initial check failed due to no connection)
                // Only if there's no pending update already
                if (updateCheckManager.pendingUpdate.value == null) {
                    Timber.i("📦 [HomeViewModel] Re-checking for app updates after connection restored...")
                    checkForUpdates()
                }

                // Reset failed payments. La pasada de reconexión (PaymentSyncScheduler.alVolverElServidor) también las
                // revive ANTES de reclamar (encargo 29ef3d); esto queda para refrescar los conteos del aviso. Idempotente.
                launch(Dispatchers.IO) {
                    try {
                        val resetCount = paymentQueueRepository.resetAllFailed()
                        if (resetCount > 0) {
                            Timber.i("💳 [HomeViewModel] Reset $resetCount failed payments after reconnection")
                        }
                        refreshQueueCounts()
                    } catch (e: Exception) {
                        Timber.e(e, "❌ [HomeViewModel] Error resetting failed payments")
                    }
                }
            }
        }
    }

    /**
     * Re-fetch merchants from backend and re-initialize Blumon SDK
     */
    private fun retryFetchMerchantsAndReinitSDK() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = merchantRepository.refreshMerchants()
                result.onSuccess {
                    Timber.i("✅ [HomeViewModel] Merchants refreshed from backend")
                    // 🔁 T26: la config (y con ella las credenciales de AngelPay) ya está en caché.
                    recuperarAngelPaySiAtorada("CONFIG_ACTUALIZADA")
                    // Re-init SDK with real merchants if it was initialized with fallback
                    Timber.i("🔧 [HomeViewModel] Re-initializing Blumon SDK with real merchants...")
                    initializeBlumonSDK()
                }.onFailure { error ->
                    Timber.w(error, "⚠️ [HomeViewModel] Still can't fetch merchants from backend")
                    if (!_isBlumonReady.value && !_isBlumonInitializing.value) {
                        Timber.i("🔁 [HomeViewModel] Retrying SDK init with current merchant cache")
                        initializeBlumonSDK()
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [HomeViewModel] Error re-fetching merchants")
            }
        }
    }

    /**
     * 🔌 Collect Socket.IO Real-time Events
     *
     * Listen to system-wide events:
     * - SystemAlert: Critical alerts from server (info, warning, error, critical)
     * - TPVCommand: Admin commands from dashboard (maintenance mode, reload, disable, shutdown, restart)
     * - InventoryLowStock/OutOfStock: Stock alerts for venue
     * - PrinterStatus/CardReaderStatus/PeripheralError: Hardware status updates
     *
     * Pattern: Centralized event handling for global app state
     */
    private fun collectSocketEvents() {
        viewModelScope.launch {
            socketManager.events.collect { event ->
                when (event) {
                    // ═══════════════════════════════════════════════════════════
                    // SYSTEM ALERTS
                    // ═══════════════════════════════════════════════════════════
                    is SocketEvent.SystemAlert -> {
                        Timber.i("🚨 [Socket] System Alert [${event.level}]: ${event.title} - ${event.message}")
                        _systemAlerts.tryEmit(event)

                        // Log based on severity
                        when (event.level) {
                            "critical" -> Timber.e("🔴 [CRITICAL] ${event.title}: ${event.message}")
                            "error" -> Timber.e("❌ [ERROR] ${event.title}: ${event.message}")
                            "warning" -> Timber.w("⚠️ [WARNING] ${event.title}: ${event.message}")
                            "info" -> Timber.i("ℹ️ [INFO] ${event.title}: ${event.message}")
                        }
                    }

                    // ═══════════════════════════════════════════════════════════
                    // TPV ADMIN COMMANDS (from dashboard)
                    // ═══════════════════════════════════════════════════════════
                    is SocketEvent.TPVCommand -> {
                        // El servidor difunde este evento al VENUE entero, no a una terminal.
                        // Sin este filtro, un FACTORY_RESET dirigido a UNA terminal lo ejecutan
                        // TODOS los aparatos conectados del negocio y todos pierden su activación.
                        if (!CommandTarget.isForThisTerminal(
                                objetivo = event.terminalId,
                                serialPropio = secureStorage.getSerialNumber(),
                                idPropio = secureStorage.getTerminalId(),
                            )
                        ) {
                            Timber.i(
                                "🙈 [Socket] TPV Command ${event.commandType} ignorado: era para ${event.terminalId}"
                            )
                            return@collect
                        }

                        Timber.w("⚙️ [Socket] TPV Command received: ${event.commandType} (requested by: ${event.requestedBy})")
                        _adminCommands.tryEmit(event)

                        // Execute command via CommandExecutor
                        executeRemoteCommand(event)
                    }

                    // TPV COMMAND CANCELLED (command cancelled before execution)
                    is SocketEvent.TPVCommandCancelled -> {
                        Timber.w("🚫 [Socket] Command cancelled: ${event.commandId} by ${event.cancelledBy}")
                        // Command was cancelled - no action needed, just log
                    }

                    // ═══════════════════════════════════════════════════════════
                    // INVENTORY ALERTS
                    // ═══════════════════════════════════════════════════════════
                    is SocketEvent.InventoryLowStock -> {
                        Timber.w("📦 [Socket] Low stock alert: ${event.rawMaterialName} (${event.currentStock} ${event.unit})")
                        _inventoryAlerts.tryEmit(event)
                    }

                    is SocketEvent.InventoryOutOfStock -> {
                        Timber.e("🚫 [Socket] OUT OF STOCK: ${event.rawMaterialName}")
                        _inventoryAlerts.tryEmit(event)
                    }

                    is SocketEvent.InventoryUpdated -> {
                        Timber.d("📦 [Socket] Inventory updated: ${event.rawMaterialName} (${event.currentStock} ${event.unit})")
                        _inventoryAlerts.tryEmit(event)
                    }

                    // ═══════════════════════════════════════════════════════════
                    // HARDWARE STATUS
                    // ═══════════════════════════════════════════════════════════
                    is SocketEvent.PrinterStatus -> {
                        Timber.d("🖨️ [Socket] Printer status: ${event.status} (${event.printerType})")
                        _hardwareStatus.tryEmit(event)

                        if (event.status in listOf("OFFLINE", "PAPER_OUT", "ERROR")) {
                            Timber.e("❌ [Printer] ${event.status}: ${event.errorMessage ?: "No details"}")
                        }
                    }

                    is SocketEvent.CardReaderStatus -> {
                        Timber.d("💳 [Socket] Card reader status: ${event.status} (${event.readerType})")
                        _hardwareStatus.tryEmit(event)

                        if (event.status in listOf("ERROR", "DISCONNECTED")) {
                            Timber.e("❌ [Card Reader] ${event.status}: ${event.errorMessage ?: "No details"}")
                        }
                    }

                    is SocketEvent.PeripheralError -> {
                        Timber.e("⚠️ [Socket] Peripheral error: ${event.peripheralType} - ${event.errorMessage} (severity: ${event.severity})")
                        _hardwareStatus.tryEmit(event)
                    }

                    // ═══════════════════════════════════════════════════════════
                    // TERMINAL PAYMENT REQUEST (iOS → Backend → Socket.IO → TPV)
                    // ═══════════════════════════════════════════════════════════
                    is SocketEvent.TerminalPaymentRequest -> {
                        Timber.i("💳 [Socket] Terminal payment request: ${event.requestId} | amount=${event.amountCents} cents")
                        val request = com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentRequest(
                            amountCents = event.amountCents,
                            tipCents = event.tipCents,
                            rating = event.rating,
                            skipReview = event.skipReview,
                            orderId = event.orderId,
                            processedByStaffId = event.processedByStaffId,
                            source = com.jaac.avoqado_tpv.core.remotepayment.PaymentSource.SOCKET,
                            socketRequestId = event.requestId
                        )
                        remotePaymentCoordinator.submitSocketPaymentRequest(request)
                    }

                    // SocketManager handles cancellation admission durably, including
                    // cold startup before this collector exists.
                    is SocketEvent.TerminalPaymentCancel -> Unit

                    is SocketEvent.TerminalReceiptPrintRequest -> {
                        Timber.i("🖨️ [Socket] Terminal receipt print request: requestId=${event.requestId}")
                        printRemoteReceipt(event)
                    }

                    is SocketEvent.TerminalRefundRequest -> {
                        Timber.i("↩️ [Socket] Terminal refund request: requestId=${event.requestId} payment=${event.paymentId}")
                        openRemoteRefund(event)
                    }

                    // Other events handled by other ViewModels (PaymentViewModel, OrderViewModel, etc.)
                    else -> {
                        // Ignore events not relevant to HomeViewModel
                    }
                }
            }
        }
    }

    /**
     * Un POS pidió abrir aquí la devolución de un cobro.
     *
     * Se publica en el bus para que la navegación lleve al operador al pago. «La abrí» lo contesta `AppNavigation`, cuando el pago ya quedó
     * enfrente (hz:15ec4b14:D7); aquí sólo se contesta lo que no se va a abrir. Ese «la abrí» NO afirma que se haya devuelto nada.
     */
    private fun openRemoteRefund(event: SocketEvent.TerminalRefundRequest) {
        // D669 (Codex r2 #2): el último evento del socket se reentrega a cada HomeViewModel nuevo; lo ya contestado no se repite.
        if (!remotePaymentCoordinator.esDevolucionNueva(event.requestId)) {
            Timber.i("↩️ [Refund] ${event.requestId} ya se contestó (reentrega del último evento del socket): se ignora")
            return
        }
        // D669: bloqueada o en mantenimiento desde Avoqado, la devolución no se abre y el POS sabe por qué (`rejected` es del
        // contrato del ACK desde que existe; el SERVIDOR lo contesta como 422 con este `errorMessage`).
        com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos.motivoDelCandado(
            bloqueada = lockScreenManager.isCurrentlyLocked(),
            enMantenimiento = maintenanceManager.isCurrentlyInMaintenance(),
            esDevolucion = true,
        )?.let { motivo ->
            Timber.w("↩️ [Refund] No se abre la devolución del pago ${event.paymentId}: $motivo")
            socketManager.emitTerminalRefundResult(requestId = event.requestId, status = "rejected", errorMessage = motivo)
            return
        }
        // hz:15ec4b14:D7: abrir con el total cuando la caja pidió una parte es regalar la diferencia: aquí no se abre y la caja dice por qué.
        if (event.amountCents != null && !devuelveUnaParte()) {
            Timber.w("↩️ [Refund] No se abre el pago ${event.paymentId}: esta terminal sólo devuelve completo")
            socketManager.emitTerminalRefundResult(requestId = event.requestId, status = "rejected", errorMessage = SOLO_REEMBOLSA_COMPLETO)
            return
        }
        remotePaymentCoordinator.submitSocketRefundRequest(
            com.jaac.avoqado_tpv.core.remotepayment.RemoteRefundRequest(
                socketRequestId = event.requestId,
                paymentId = event.paymentId,
                maxRefundableCents = event.maxRefundableCents,
                reason = event.reason,
                amountCents = event.amountCents,
                tipRefundCents = event.tipRefundCents,
            )
        )
    }

    /** La misma regla que `RefundConfirmation` en `AppNavigation`: ni AngelPay ni el motor propio devuelven una parte. */
    @VisibleForTesting
    internal var devuelveUnaParte: () -> Boolean = { BuildConfig.ENABLE_PAX_SDK && !initializationManager.lectorDelMotor() }

    // Default de producción por flavor; sólo permite ejercitar ambos receivers en pruebas JVM.
    @VisibleForTesting
    internal var usaPaxParaReciboRemoto: Boolean = BuildConfig.ENABLE_PAX_SDK

    /** Reloj monótono que también cuenta con la terminal dormida: de él sale hasta cuándo puede arrancar un recibo pedido desde un POS. */
    @VisibleForTesting
    internal var relojDelReciboRemoto: () -> Long = android.os.SystemClock::elapsedRealtime

    /** Nexgo: los cobros cuyo recibo, pedido desde un POS, va en camino a la impresora. */
    private val recibosRemotosEnCamino: MutableSet<Any> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val remoteAngelPayTicketBuilder by lazy {
        com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder()
    }

    /** D50: el nombre que trae el recibo remoto (ANDROID lo manda siempre) es el del negocio de la terminal; sin nombre, no se sabe en contra. */
    private fun reciboEsDeEsteNegocio(nombreDelRecibo: String?): Boolean =
        nombreDelRecibo == null || nombreDelRecibo.trim().equals(secureStorage.getVenueName()?.trim(), ignoreCase = true)

    /**
     * 🔴 hz:16b4e757:D8: en la N86 el lector y la impresora usan el mismo chip: imprimir con un cobro esperando la tarjeta lo congela ~33 s.
     * El recibo espera [ESPERA_DEL_LECTOR_MS] a que el cobro suelte el lector y sólo arranca antes de [TOPE_PARA_ARRANCAR_EL_RECIBO_MS]
     * (la fila de la impresora también cuenta): después el POS ya leyó que no salió.
     */
    private suspend fun imprimirSinEstorbarAlLector(
        ticket: com.angelpay.angelpaysdk.models.PrintTicketRequest,
        pedidoEn: Long,
    ): kotlin.Result<Unit> {
        fun lleva() = relojDelReciboRemoto() - pedidoEn
        fun aTiempo() = lleva() < TOPE_PARA_ARRANCAR_EL_RECIBO_MS
        while (aTiempo()) {
            if (paymentAttemptLedger.hayVentaConElLector()) {
                if (lleva() >= ESPERA_DEL_LECTOR_MS) break
                delay(PAUSA_DEL_LECTOR_MS)
                continue
            }
            val papel = angelPaySdkGatewayProvider.get().printTicket(ticket) { aTiempo() && !paymentAttemptLedger.hayVentaConElLector() }
            if (papel.exceptionOrNull() !is ImpresionNoEmpezada) return papel
        }
        return kotlin.Result.failure(
            IllegalStateException(
                if (paymentAttemptLedger.hayVentaConElLector()) {
                    "El ticket no salió: la terminal está cobrando con tarjeta. Inténtalo otra vez cuando termine."
                } else {
                    "La impresora está ocupada"
                }
            )
        )
    }

    private fun printRemoteReceipt(event: SocketEvent.TerminalReceiptPrintRequest) {
        // El socket reentrega su último evento a cada Inicio nuevo: un recibo ya atendido no sale otra vez (como en la devolución).
        if (!remotePaymentCoordinator.esDevolucionNueva(event.requestId)) return
        val pedidoEn = relojDelReciboRemoto()
        viewModelScope.launch {
            val result: kotlin.Result<Unit> = withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val receipt = event.receipt
                    val serviceChargeAmount = receipt.serviceChargeForReceipt()
                    val items = (receipt["items"] as? List<*>)
                        ?.mapNotNull { it as? Map<*, *> }
                        ?.mapIndexed { index, item ->
                            val name = item.stringValue("name") ?: "Producto"
                            val quantity = item.intValue("quantity") ?: 1
                            val unitPrice = item.centsValue("unitPrice").toMoney()
                            val totalPrice = item.centsValue("totalPrice").toMoney()
                            val modifiers = (item["modifiers"] as? List<*>)
                                ?.mapNotNull { modifier -> modifier?.toString()?.takeIf { it.isNotBlank() } }
                                ?.mapIndexed { modifierIndex, modifierName ->
                                    com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier(
                                        id = "remote-${event.requestId}-$index-$modifierIndex",
                                        name = modifierName,
                                        priceAdjustment = java.math.BigDecimal.ZERO,
                                        type = com.jaac.avoqado_tpv.features.ordering.domain.ModifierType.MULTIPLE_CHOICE
                                    )
                                }
                                ?: emptyList()

                            com.jaac.avoqado_tpv.features.ordering.domain.OrderItem(
                                id = "remote-${event.requestId}-$index",
                                orderId = event.requestId,
                                productId = item.stringValue("productId") ?: "remote",
                                productName = name,
                                productSku = null,
                                quantity = quantity,
                                unitPrice = unitPrice,
                                totalPrice = totalPrice,
                                modifiers = modifiers,
                                notes = item.stringValue("note"),
                                kitchenStatus = com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus.PENDING,
                                createdAt = java.time.Instant.now(),
                                sentToKitchenAt = null
                            )
                        }
                        ?: emptyList()

                    val paymentMethod = receipt.stringValue("paymentMethod")
                    val cardDetails = if (paymentMethod.equals("Efectivo", ignoreCase = true)) {
                        com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails.CASH
                    } else {
                        val lastFour = receipt.stringValue("cardLastFour")
                        if (!lastFour.isNullOrBlank()) {
                            com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails(
                                maskedPan = "****$lastFour",
                                cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.UNKNOWN,
                                entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.MANUAL
                            )
                        } else {
                            null
                        }
                    }

                    // D50: UNA lectura para los dos impresores, con el negocio del POS que lo pide (el SERVIDOR ya comprobó que
                    // esta terminal es de ese negocio): si no es el de los datos guardados, sale sin razón social ni RFC. Y si
                    // el recibo dice ser de otro negocio (Codex r1 #1: un POS de B mandando la copia de una venta de A), tampoco.
                    val esDeEsteNegocio = reciboEsDeEsteNegocio(receipt.stringValue("venueName"))
                    val fiscal = if (esDeEsteNegocio) {
                        secureStorage.datosFiscalesDelTicket(event.venueId)
                    } else {
                        Timber.w("🖨️ [Socket] El recibo remoto dice ser de otro negocio: sale sin razón social ni RFC")
                        com.jaac.avoqado_tpv.core.data.local.DatosFiscalesDelTicket.NINGUNO
                    }
                    // hz:41d22374:D2: los textos del pie, con la misma regla: los de otro negocio nunca; ahí sale «Gracias».
                    val textosDelPie = if (esDeEsteNegocio) secureStorage.textosDelPie(event.venueId) else null
                    // hz:eee2741e:D3: los nombres que manda el POS, en centavos; uno viejo no los manda y sale «Descuento».
                    val descuentos = (receipt["discounts"] as? List<*>)?.mapNotNull { it as? Map<*, *> }?.map {
                        com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre(it.stringValue("name").orEmpty(), it.centsValue("amount").toMoney())
                    }
                    if (usaPaxParaReciboRemoto) {
                    printerManager.printReceipt(
                        receiptUrl = receipt.stringValue("receiptUrl"),
                        amount = receipt.centsValue("total").toMoneyString(),
                        authCode = receipt.stringValue("authCode") ?: receipt.stringValue("transactionId")?.takeLast(6) ?: "",
                        tipAmount = receipt.optionalCentsValue("tipAmount")?.toMoneyString(),
                        cardDetails = cardDetails,
                        referenceNumber = receipt.stringValue("transactionId"),
                        venueName = receipt.stringValue("venueName") ?: secureStorage.getVenueName(),
                        venueLogoUrl = secureStorage.getVenueLogo().takeIf { esDeEsteNegocio && event.venueId == secureStorage.getVenueId() }, // hz:23711749:D1
                        venueLegalName = fiscal.legalName,
                        venueRfc = fiscal.rfc,
                        venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                        venueAddress = receipt.stringValue("venueAddress") ?: secureStorage.getVenueAddress(),
                        venueCity = secureStorage.getVenueCity(),
                        venueState = secureStorage.getVenueState(),
                        venueZipCode = secureStorage.getVenueZipCode(),
                        staffName = receipt.stringValue("cashierName") ?: secureStorage.getStaffName(),
                        orderNumber = receipt.stringValue("orderNumber"),
                        orderItems = items,
                        discountAmount = receipt.optionalCentsValue("discountAmount")?.toMoneyString(),
                        descuentos = descuentos,
                        serviceChargeAmount = serviceChargeAmount,
                        // 🔴 La bandera venía en el payload y se tiraba: la terminal imprimía
                        // siempre «…y factura», también para negocios sin autofacturación.
                        autofacturaAvailable = receipt.booleanValue("autofacturaAvailable"),
                        textosDelPie = textosDelPie,
                    )
                    } else {
                        // El builder recibe importe SIN propina; el payload remoto trae el TOTAL.
                        val total = receipt.centsValue("total").toMoney()
                        val tip = (receipt.optionalCentsValue("tipAmount") ?: 0).toMoney()
                        val ticket = remoteAngelPayTicketBuilder.buildPaymentTicket(
                            amount = total - tip,
                            tipAmount = tip,
                            authCode = receipt.stringValue("authCode") ?: receipt.stringValue("transactionId")?.takeLast(6) ?: "",
                            referenceNumber = receipt.stringValue("transactionId"),
                            venueName = receipt.stringValue("venueName") ?: secureStorage.getVenueName(),
                            venueLegalName = fiscal.legalName,
                            venueRfc = fiscal.rfc,
                            venueRegimenFiscal = fiscal.regimenFiscal, // hz:41d22374:D3
                            venueAddress = receipt.stringValue("venueAddress") ?: secureStorage.getVenueAddress(),
                            venueCity = secureStorage.getVenueCity(),
                            venueState = secureStorage.getVenueState(),
                            venueZipCode = secureStorage.getVenueZipCode(),
                            venueTimeZone = java.util.TimeZone.getTimeZone(com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)),
                            staffName = receipt.stringValue("cashierName") ?: secureStorage.getStaffName(),
                            orderNumber = receipt.stringValue("orderNumber"),
                            receiptUrl = receipt.stringValue("receiptUrl"),
                            appVersionName = BuildConfig.VERSION_NAME,
                            maskedPan = receipt.stringValue("cardLastFour")?.let { "****$it" },
                            autofacturaAvailable = receipt.booleanValue("autofacturaAvailable"),
                            textosDelPie = textosDelPie,
                            orderItems = items,
                            discountAmount = (receipt.optionalCentsValue("discountAmount") ?: 0).toMoney(),
                            descuentos = descuentos,
                            serviceChargeAmount = serviceChargeAmount?.toBigDecimal() ?: java.math.BigDecimal.ZERO,
                            paymentMethod = when {
                                paymentMethod.equals("CASH", ignoreCase = true) || paymentMethod.equals("Efectivo", ignoreCase = true) -> "Efectivo"
                                paymentMethod.equals("CARD", ignoreCase = true) || paymentMethod.equals("Tarjeta", ignoreCase = true) -> null
                                else -> paymentMethod
                            },
                            isCash = paymentMethod.equals("CASH", ignoreCase = true) ||
                                paymentMethod.equals("Efectivo", ignoreCase = true),
                        )
                        // El mismo recibo pedido otra vez mientras sale no hace fila: contesta como siempre (hz:a5bfc2b4:D1).
                        val cobro: Any = receipt.stringValue("paymentId") ?: receipt
                        if (!recibosRemotosEnCamino.add(cobro)) {
                            return@withContext kotlin.Result.failure(IllegalStateException("La impresora está ocupada"))
                        }
                        // Gateway lazy sólo en Nexgo: el ACK espera el callback público final.
                        try {
                            imprimirSinEstorbarAlLector(ticket, pedidoEn)
                        } finally {
                            recibosRemotosEnCamino.remove(cobro)
                        }
                    }
                } catch (e: Exception) {
                    kotlin.Result.failure(e)
                }
            }

            result.onSuccess {
                socketManager.emitTerminalReceiptPrintResult(event.requestId, "success")
            }.onFailure { error ->
                socketManager.emitTerminalReceiptPrintResult(
                    requestId = event.requestId,
                    status = "failed",
                    errorMessage = error.message ?: "No se pudo imprimir en la TPV"
                )
            }
        }
    }

    /** Cargo nuevo: centavos íntegros del snapshot; nunca truncar ni inferir desde la cuenta. */
    private fun Map<*, *>.serviceChargeForReceipt(): String? {
        if (!containsKey("serviceChargeAmount")) return null
        fun exactCents(key: String): Int {
            val value = this[key]
            require(value is Number || value is String) { "Cargo del recibo inválido" }
            return java.math.BigDecimal(value.toString()).intValueExact()
        }
        val charge = exactCents("serviceChargeAmount")
        val total = exactCents("total")
        val tip = if (containsKey("tipAmount")) exactCents("tipAmount") else 0
        require(charge >= 0 && tip >= 0 && total >= tip && charge <= total - tip) { "Cargo del recibo inválido" }
        return charge.toMoneyString()
    }

    private fun Map<*, *>.stringValue(key: String): String? =
        this[key]?.toString()?.takeIf { it.isNotBlank() && it != "null" }

    private fun Map<*, *>.intValue(key: String): Int? = when (val value = this[key]) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }

    private fun Map<*, *>.centsValue(key: String): Int = intValue(key) ?: 0

    /**
     * Lee una bandera del payload. Ausente o ilegible ⇒ `false`: en el único uso de hoy
     * (`autofacturaAvailable`) el lado seguro es NO prometer una factura que quizá no exista.
     * Acepta también la cadena "true" porque el payload viaja como JSON genérico.
     */
    private fun Map<*, *>.booleanValue(key: String): Boolean = when (val value = this[key]) {
        is Boolean -> value
        is String -> value.equals("true", ignoreCase = true)
        else -> false
    }

    private fun Map<*, *>.optionalCentsValue(key: String): Int? =
        if (containsKey(key)) intValue(key) else null

    private fun Int.toMoney(): java.math.BigDecimal =
        java.math.BigDecimal(this).divide(java.math.BigDecimal(100), 2, java.math.RoundingMode.HALF_UP)

    private fun Int.toMoneyString(): String = toMoney().toPlainString()

    // ═══════════════════════════════════════════════════════════════════════════
    // REMOTE COMMAND EXECUTION
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 🎮 Execute Remote Command
     *
     * Converts Socket.IO event to TpvCommand and executes via CommandExecutor.
     * Handles full lifecycle: ACK → STARTED → EXECUTE → RESULT
     *
     * @param event The TPVCommand socket event received from server
     */
    private fun executeRemoteCommand(event: SocketEvent.TPVCommand) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if ((event.payload?.get("_deliveryProtocol") as? Number)?.toInt() == 2) {
                    commandExecutor.recoverPending()
                    return@launch
                }
                // Parse command type
                val commandType = TpvCommandType.fromString(event.commandType)
                if (commandType == null) {
                    Timber.e("❌ [Command] Unknown command type: ${event.commandType}")
                    return@launch
                }

                // Convert SocketEvent to TpvCommand
                val command = TpvCommand(
                    commandId = event.commandId,
                    correlationId = event.correlationId,
                    type = commandType,
                    payload = event.payload,
                    requiresPin = event.requiresPin,
                    priority = TpvCommandPriority.fromString(event.priority),
                    // Medida con el reloj de ESTE aparato + lo que le queda según el servidor:
                    // un reloj adelantado ya no da por vencido un comando vigente (N86, 24-sep-2026).
                    expiresAt = CommandExpiry.fechaLimite(
                        expiresInSeconds = event.expiresInSeconds,
                        expiresAt = event.expiresAt,
                        serverTimestamp = event.timestamp,
                        ahora = Instant.now(),
                        porDefectoSegundos = 3600, // Default 1 hour, como antes
                    ),
                    requestedBy = event.requestedBy,
                    requestedByName = event.requestedByName
                )

                commandExecutor.rememberCommands(listOf(command))
                commandExecutor.recoverPending()

            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.e(e, "❌ [Command] Failed to execute command: ${event.commandType}")
            }
        }
    }

    /**
     * 🛠️ Exit Maintenance Mode (Local Action)
     *
     * Called when staff clicks "Exit Maintenance" button on overlay.
     * Staff can exit maintenance mode locally without admin intervention.
     */
    fun exitMaintenance() {
        Timber.i("🛠️ [Maintenance] Staff exiting maintenance mode locally")
        maintenanceManager.exitMaintenance()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // PAYMENT QUEUE STATE
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Load initial payment queue counts for DeviceAlertBanner.
     * Deferred to avoid slowing down critical init path.
     */
    private fun loadInitialQueueCounts() {
        viewModelScope.launch(Dispatchers.IO) {
            delay(3_000) // Stagger: non-critical, after Blumon SDK init
            try {
                val pending = paymentQueueRepository.getPendingCount()
                val failed = paymentQueueRepository.getFailedCount()
                paymentQueueStateManager.refreshPaymentCounts(pending, failed) // sólo pagos: las devoluciones las publica RefundQueueRepositoryImpl
                if (pending > 0 || failed > 0) {
                    Timber.i("💳 [HomeViewModel] Payment queue: pending=$pending, failed=$failed")
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ [HomeViewModel] Error loading queue counts")
            }
        }
    }

    /**
     * Refresh payment queue counts (called after sync events)
     */
    private suspend fun refreshQueueCounts() {
        try {
            val pending = paymentQueueRepository.getPendingCount()
            val failed = paymentQueueRepository.getFailedCount()
            paymentQueueStateManager.refreshPaymentCounts(pending, failed) // sólo pagos: las devoluciones las publica RefundQueueRepositoryImpl
            Timber.d("💳 [HomeViewModel] Queue counts refreshed: pending=$pending, failed=$failed")
        } catch (e: Exception) {
            Timber.e(e, "❌ [HomeViewModel] Error refreshing queue counts")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // VENUE STATUS CHANGE DETECTION
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 📊 Check for Venue Status Changes
     *
     * Called after token refresh to detect if venue status changed mid-session.
     * Emits appropriate VenueStatusEvent based on the change.
     *
     * @param newStatus The new venue status from server response
     */
    fun checkVenueStatusChange(newStatus: VenueStatus) {
        viewModelScope.launch {
            val oldStatus = secureStorage.getVenueStatus()

            if (oldStatus != newStatus) {
                Timber.w("📊 [VenueStatus] Status changed: $oldStatus → $newStatus")

                // Update storage and state
                secureStorage.saveVenueStatus(newStatus)
                _venueStatus.value = newStatus

                // Emit appropriate event based on new status
                when {
                    // Venue suspended - force logout
                    newStatus == VenueStatus.SUSPENDED || newStatus == VenueStatus.ADMIN_SUSPENDED -> {
                        Timber.e("🚫 [VenueStatus] Venue suspended - forcing logout")
                        _venueStatusEvents.emit(VenueStatusEvent.VenueSuspended)
                    }

                    // Venue closed - force logout
                    newStatus == VenueStatus.CLOSED -> {
                        Timber.e("🚫 [VenueStatus] Venue closed - forcing logout")
                        _venueStatusEvents.emit(VenueStatusEvent.VenueClosed)
                    }

                    // Venue activated - show success
                    newStatus == VenueStatus.ACTIVE && oldStatus != VenueStatus.ACTIVE -> {
                        Timber.i("✅ [VenueStatus] Venue activated!")
                        _venueStatusEvents.emit(VenueStatusEvent.VenueActivated)
                    }

                    // Other status changes - just notify
                    else -> {
                        Timber.i("📊 [VenueStatus] Status changed: $oldStatus → $newStatus")
                        _venueStatusEvents.emit(VenueStatusEvent.StatusChanged(oldStatus, newStatus))
                    }
                }
            }
        }
    }

    /**
     * Force logout due to venue status change
     *
     * Called when venue becomes SUSPENDED or CLOSED mid-session.
     */
    fun forceLogoutDueToVenueStatus() {
        Timber.w("🚫 [VenueStatus] Force logout triggered")
        logout()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // LOGOUT
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Logout user
     *
     * Clears session, stops heartbeat, and disconnects Socket.IO.
     */
    fun logout() {
        Timber.d("🚪 User initiated logout")

        // 🧹 Cancel pending syncs and release maps before disconnecting
        orderSyncCoordinator.cleanup()

        // 🔌 Disconnect Socket.IO
        socketManager.disconnect()
        Timber.d("🔌 Socket.IO disconnected")

        // Clear session from SecureStorage
        authRepository.logout()

        Timber.d("✅ Logout complete")
    }

    /**
     * Fire-and-forget AngelPay auth on Home load. Only runs when:
     *   - BuildConfig.SUPPORTED_PROCESSOR == "ANGELPAY" (Nexgo flavors)
     *   - SDK not already authenticated (idempotent — re-entry is a no-op)
     *
     * Self-healing inside `ensureAuthenticated` handles the case where the
     * cached terminal config doesn't yet have `angelpayAuth` (forces a fresh
     * fetch + retry). After auth succeeds, the Auth repo automatically reports
     * discovered merchants to the backend; backend auto-creates + assigns
     * them to VenuePaymentConfig slots — fully zero-touch onboarding.
     *
     * Provider<T> deferral means PAX flavors never instantiate the AngelPay
     * graph at all (the get() call is guarded by the BuildConfig check).
     */
    private fun triggerAngelPayStartupAuthIfApplicable() {
        if (BuildConfig.SUPPORTED_PROCESSOR != "ANGELPAY") {
            Timber.d("🔶 [HomeViewModel] Not AngelPay flavor — skipping startup auth")
            return
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                // ALWAYS call ensureAuthenticated() — do NOT short-circuit on
                // gateway.isAuthenticated() here. The repository's
                // ensureAuthenticated() has its own short-circuit that ALSO
                // updates the state machine (_state.value = Authenticated) and
                // runs the report/refresh/validate chain. Short-circuiting here
                // leaves _state at its initial Unauthenticated value → the auth
                // banner shows "requiere autenticación" even though SDK is fine.
                Timber.i("🔶 [HomeViewModel] Auto-triggering AngelPay startup auth (zero-touch discovery)")
                val authRepo = angelPayAuthRepositoryProvider.get()
                // 🔴 T26: con el candado de dueño de la sesión. Si un cobro ya lo tiene (p. ej. un
                // cobro remoto que llegó durante el arranque), el cobro autentica la cuenta que
                // eligió; el arranque NO se le encima con la primaria (incidente de Amaena).
                val corrio = authRepo.siLaSesionEstaLibre {
                    authRepo.ensureAuthenticated(esperaCorta = true)
                        .onSuccess { Timber.i("🔶 [HomeViewModel] AngelPay startup auth success") }
                        .onFailure { Timber.w(it, "🔶 [HomeViewModel] AngelPay startup auth failed — banner will surface state") }
                }
                if (!corrio) Timber.i("🔶 [HomeViewModel] Startup auth omitida: un cobro es dueño de la sesión")
            } catch (e: Throwable) {
                Timber.e(e, "🔶 [HomeViewModel] Startup auth threw — non-fatal, ignoring")
            }
        }
        // 🔁 T26: `hasServer` que SUBE a true también despierta la recuperación. Mismo candado de
        // sabor que arriba (esta función ya salió en PAX); el get() va dentro de él.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                angelPayAuthRecoveryProvider.get().observarServidor(
                    connectionStateManager.connectionState.map { it.hasServer },
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.e(e, "🔁 [HomeViewModel] Observador de servidor para AngelPay terminó con error")
            }
        }
    }

    /**
     * 🔁 T26 (Testarudo, 2026-09-11): la N86 arrancó sin red, la auth de AngelPay falló UNA vez
     * y nada la reintentó — ~4 h sin poder cobrar con tarjeta. Cada disparador (red recuperada,
     * config leída, servidor alcanzable) pide la recuperación; los candados (sin cobro en
     * curso, sin tocar una sesión viva, una corrida a la vez, enfriamiento) viven en
     * `AngelPayAuthRecovery`.
     *
     * 🔴 Candado de sabor ANTES del `get()`: en PAX nunca se resuelve el Provider, así que las
     * clases de AngelPay no se cargan (mismo patrón que el arranque y que Application). El
     * disparador llega como TEXTO a propósito: el argumento se evalúa antes del candado, y un
     * `DisparadorRecuperacion.X` en la llamada cargaría esa clase del paquete de AngelPay en PAX.
     */
    private fun recuperarAngelPaySiAtorada(disparador: String) {
        if (BuildConfig.SUPPORTED_PROCESSOR != "ANGELPAY") return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val resultado = angelPayAuthRecoveryProvider.get().recoverIfStuck(
                    com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.DisparadorRecuperacion.valueOf(disparador),
                )
                Timber.i("🔁 [HomeViewModel] Recuperación AngelPay ($disparador) → $resultado")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.e(e, "🔁 [HomeViewModel] Recuperación AngelPay ($disparador) lanzó — no fatal")
            }
        }
    }
}
