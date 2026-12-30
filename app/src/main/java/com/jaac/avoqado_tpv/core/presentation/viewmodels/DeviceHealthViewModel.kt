package com.jaac.avoqado_tpv.core.presentation.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.dao.AprobadoPorSubir
import com.jaac.avoqado_tpv.core.data.network.UpdateMode
import com.jaac.avoqado_tpv.core.remotepayment.AvisoDeCobrosPendientes
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.ConnectivityObserver
import com.jaac.avoqado_tpv.core.util.DeviceHealthMonitor
import com.jaac.avoqado_tpv.core.util.EstadoWifiSinSalida
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.core.util.NetworkStatus
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.core.util.SimulatedAlertsManager
import com.jaac.avoqado_tpv.core.util.UpdateCheckManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Device Health ViewModel
 *
 * Monitors device health (battery, storage, memory, WiFi signal) and emits alerts.
 * Follows Square/Toast/Shopify POS patterns for device health monitoring.
 *
 * **Pattern: Single Banner with Priority**
 * - Only shows the MOST CRITICAL alert in the banner
 * - User can tap to see all active alerts
 * - Alerts are sorted by priority (P0 = most critical)
 *
 * **Priority Hierarchy:**
 * - P0: No internet (handled by ConnectionViewModel)
 * - P1: Battery critical (<10%)
 * - P2: Server down (handled by ConnectionViewModel)
 * - P3: Battery low (<20%)
 * - P4: Storage low (<1GB)
 * - P5: WiFi weak (signal 0-1)
 * - P6: Memory low (<100MB)
 *
 * **Usage:**
 * ```kotlin
 * val alerts by deviceHealthViewModel.activeAlerts.collectAsStateWithLifecycle()
 * val topAlert = alerts.firstOrNull()
 *
 * if (topAlert != null) {
 *     DeviceAlertBanner(
 *         alert = topAlert,
 *         totalAlerts = alerts.size,
 *         onExpand = { /* show all alerts */ }
 *     )
 * }
 * ```
 */
@HiltViewModel
class DeviceHealthViewModel @Inject constructor(
    private val deviceHealthMonitor: DeviceHealthMonitor,
    private val networkMonitor: NetworkMonitor,
    private val connectivityObserver: ConnectivityObserver,
    private val simulatedAlertsManager: SimulatedAlertsManager,
    private val connectionStateManager: ConnectionStateManager,
    private val updateCheckManager: UpdateCheckManager,
    private val paymentQueueStateManager: PaymentQueueStateManager,
    private val paymentQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
) : ViewModel() {

    // ══════════════════════════════════════════════════════════════════════
    // STATE
    // ══════════════════════════════════════════════════════════════════════

    private val _activeAlerts = MutableStateFlow<List<DeviceAlert>>(emptyList())
    val activeAlerts: StateFlow<List<DeviceAlert>> = _activeAlerts.asStateFlow()

    private val _isExpanded = MutableStateFlow(false)
    val isExpanded: StateFlow<Boolean> = _isExpanded.asStateFlow()

    // ══════════════════════════════════════════════════════════════════
    // CICLO DE VIDA DEL REINTENTO DE CONEXION
    // ══════════════════════════════════════════════════════════════════
    //
    // 🔴 Vive AQUI y no en ConnectionViewModel a proposito. El banner se alimenta de
    // `ConnectionStateManager` (el data class con hasInternet/hasServer), NO de la clase
    // sellada `ConnectionState` de ConnectionViewModel — esa casi nadie la lee, y su
    // estado `Reconnecting` solo lo consume ConnectionBanner.kt, que esta MUERTO (sus
    // unicas referencias son sus propios @Preview). Poner el ciclo alla habria sido
    // escribir en una capa que el banner no observa.
    //
    // Y el fallo tiene que ser un estado PROPIO: la maquina anterior iba
    // Reconnecting -> Disconnected*, o sea de vuelta al MISMO estado de reposo. Por eso
    // no salia error — no habia NADA que renderizar, no es que se nos olvidara pintarlo.
    private val _connectionRetry = MutableStateFlow<ConnectionRetryState>(ConnectionRetryState.Idle)
    val connectionRetry: StateFlow<ConnectionRetryState> = _connectionRetry.asStateFlow()

    private var connectionRetryJob: Job? = null

    /**
     * Arranca el ciclo VISIBLE del reintento. Quien dispara el sondeo real es
     * `ConnectionViewModel.forceCheck()`; esto solo observa el desenlace, asi que
     * funciona sin importar quien reconecte (incluso el sondeo periodico).
     *
     * 🔴 NO toca la cola de pagos. Ese fue un bug real: el mismo boton llamaba a
     * retryFailedPayments() y reseteaba pagos FAILED->PENDING, permanentes incluidos —
     * un boton que decia "reintentar conexion" manoseando dinero. Siguen separados.
     */
    fun markConnectionRetryStarted() {
        connectionRetryJob?.cancel()
        _connectionRetry.value = ConnectionRetryState.Retrying
        connectionRetryJob = viewModelScope.launch {
            // Exito = el servidor responde. Si no lo hace dentro de la ventana, es fallo
            // VISIBLE. Sin este limite el spinner giraria para siempre, que es la version
            // elegante de mentir.
            val reconnected = withTimeoutOrNull(CONNECTION_RETRY_TIMEOUT_MS) {
                connectionStateManager.connectionState.first { it.hasServer }
                true
            } ?: false
            _connectionRetry.value =
                if (reconnected) ConnectionRetryState.Idle else ConnectionRetryState.Failed
        }
    }

    /** Vuelve a reposo: al reconectar por cualquier via, o al descartar el aviso. */
    fun clearConnectionRetry() {
        connectionRetryJob?.cancel()
        _connectionRetry.value = ConnectionRetryState.Idle
    }

    private var aprobados: List<AprobadoPorSubir> = emptyList()

    /** Cuándo vio esta app cada aprobado por primera vez (ahí se aprobó, o ahí se abrió la app), y los que llevan [TARDA_EN_SUBIR_MS] sin subir. */
    private val vistosDesde = mutableMapOf<String, Long>()
    private val tardanEnSubir = mutableSetOf<String>()

    /** hz:15ec4b14:D11: qué tarjeta ya se aprobó y no ha subido, para la franja; null = ninguna en los últimos 10 min. */
    private val _loCobrado = MutableStateFlow<String?>(null)
    val loCobrado: StateFlow<String?> = _loCobrado.asStateFlow()

    private var monitoringJob: Job? = null
    private var networkObserverJob: Job? = null
    private var simulatedAlertsObserverJob: Job? = null
    private var connectionStateObserverJob: Job? = null
    private var updateObserverJob: Job? = null
    private var paymentQueueObserverJob: Job? = null

    // Dismissed alerts (user can dismiss non-critical alerts)
    private val dismissedAlerts = mutableSetOf<DeviceAlertType>()
    private var dismissedPayments: DeviceAlert.PendingPayments? = null

    /** Activo mientras la franja dice «Conectado» ([DeviceAlert.Conectado]). */
    private var conectadoJob: Job? = null

    // ══════════════════════════════════════════════════════════════════════
    // INITIALIZATION
    // ══════════════════════════════════════════════════════════════════════

    init {
        Timber.i("🏥 [DeviceHealth] ViewModel initialized")
        startMonitoring()
        observeNetworkChanges()
        observeSimulatedAlerts()
        observeConnectionState()
        observeUpdates()
        observePaymentQueue()
        viewModelScope.launch {
            paymentQueueRepository.observarAprobadosPorSubir().collect { lista ->
                aprobados = lista
                val ids = lista.mapTo(mutableSetOf()) { it.id }
                vistosDesde.keys.retainAll(ids)
                tardanEnSubir.retainAll(ids)
                lista.filter { vistosDesde.putIfAbsent(it.id, System.currentTimeMillis()) == null }.forEach {
                    viewModelScope.launch {
                        delay(TARDA_EN_SUBIR_MS)
                        if (it.id in vistosDesde) tardanEnSubir += it.id
                        updateAlerts()
                    }
                }
                updateAlerts()
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // PUBLIC METHODS
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Toggle expanded state to show all alerts
     */
    fun toggleExpanded() {
        _isExpanded.value = !_isExpanded.value
    }

    /**
     * Collapse the alerts panel
     */
    fun collapse() {
        _isExpanded.value = false
    }

    /**
     * Dismiss a non-critical alert
     * Critical alerts (P0-P2) cannot be dismissed
     */
    fun dismissAlert(alert: DeviceAlert) {
        if (alert.priority > 2) { // Only non-critical alerts can be dismissed
            if (alert is DeviceAlert.PendingPayments) dismissedPayments = alert.copy(sonLoCobrado = false) else dismissedAlerts.add(alert.type)
            updateAlerts()
            Timber.d("🏥 [DeviceHealth] Alert dismissed: ${alert.type}")
        }
    }

    /**
     * Clear all dismissed alerts (show them again)
     */
    fun clearDismissedAlerts() {
        dismissedAlerts.clear()
        dismissedPayments = null
        updateAlerts()
    }

    // ══════════════════════════════════════════════════════════════════════
    // DEBUG/TESTING METHODS (delegate to singleton SimulatedAlertsManager)
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Simulate an alert for testing purposes
     * Uses SimulatedAlertsManager singleton so alerts persist across navigation
     */
    fun simulateAlert(alert: DeviceAlert) {
        simulatedAlertsManager.simulateAlert(alert)
    }

    /**
     * Clear a simulated alert
     */
    fun clearSimulatedAlert(alert: DeviceAlert) {
        simulatedAlertsManager.clearAlert(alert)
    }

    /**
     * Clear all simulated alerts
     */
    fun clearAllSimulatedAlerts() {
        simulatedAlertsManager.clearAll()
    }

    /**
     * Simulate multiple alerts at once (for testing priority display)
     */
    fun simulateMultipleAlerts() {
        simulatedAlertsManager.simulateMultipleAlerts()
    }

    // ══════════════════════════════════════════════════════════════════════
    // PRIVATE METHODS
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Start periodic health monitoring
     * Checks device health every 30 seconds
     */
    private fun startMonitoring() {
        monitoringJob?.cancel()
        monitoringJob = viewModelScope.launch {
            while (true) {
                updateAlerts()
                delay(30_000) // Check every 30 seconds
            }
        }
    }

    /**
     * Observe network changes for WiFi signal strength updates
     */
    private fun observeNetworkChanges() {
        networkObserverJob?.cancel()
        networkObserverJob = viewModelScope.launch {
            connectivityObserver.observe().collect { status ->
                // Update alerts when network status changes
                updateAlerts()
            }
        }
    }

    /**
     * Observe simulated alerts from singleton manager
     * This ensures alerts persist across navigation (SuperAdmin → AppNavigation)
     */
    private fun observeSimulatedAlerts() {
        simulatedAlertsObserverJob?.cancel()
        simulatedAlertsObserverJob = viewModelScope.launch {
            simulatedAlertsManager.simulatedAlerts.collect { alerts ->
                Timber.d("🧪 [DeviceHealth] Simulated alerts changed: ${alerts.map { it.type }}")
                updateAlerts()
            }
        }
    }

    /**
     * Observe connection state from ConnectionStateManager
     * This unifies connection alerts with device health alerts
     */
    private fun observeConnectionState() {
        connectionStateObserverJob?.cancel()
        connectionStateObserverJob = viewModelScope.launch {
            connectionStateManager.connectionState.collect { state ->
                Timber.d("🌐 [DeviceHealth] Connection state changed: internet=${state.hasInternet}, server=${state.hasServer}")
                // Al volver el servidor, el ciclo del reintento vuelve a reposo — por
                // cualquier via, no solo por el boton. Sin esto, `Failed` se quedaba pegado
                // y reaparecia en la siguiente alerta de conexion aunque ya hubiera red.
                if (state.hasServer) clearConnectionRetry()
                updateAlerts()
            }
        }
    }

    /**
     * Observe pending updates from UpdateCheckManager
     * Updates are checked after login and periodically
     */
    private fun observeUpdates() {
        updateObserverJob?.cancel()
        updateObserverJob = viewModelScope.launch {
            updateCheckManager.pendingUpdate.collect { update ->
                if (update != null) {
                    Timber.i("📦 [DeviceHealth] Update available: ${update.versionName} (mode=${update.updateMode})")
                }
                updateAlerts()
            }
        }
    }

    /**
     * Observe payment queue state from PaymentQueueStateManager
     * Shows alert when there are pending or failed payments
     */
    private fun observePaymentQueue() {
        paymentQueueObserverJob?.cancel()
        paymentQueueObserverJob = viewModelScope.launch {
            paymentQueueStateManager.queueState.collect { state ->
                if (state.hasAnyPayments) {
                    Timber.d("💳 [DeviceHealth] Payment queue: pending=${state.pendingCount}, failed=${state.failedCount}")
                }
                updateAlerts()
            }
        }
    }

    /**
     * Update the list of active alerts based on current device state
     */
    private fun updateAlerts() {
        val alerts = mutableListOf<DeviceAlert>()

        // Get current states
        val health = deviceHealthMonitor.getSystemHealth()
        val networkInfo = networkMonitor.getCurrentNetworkInfo()
        val connectionState = connectionStateManager.connectionState.value
        val pendingUpdate = updateCheckManager.pendingUpdate.value

        // ══════════════════════════════════════════════════════════════════════
        // UPDATE ALERTS (P-1) - Highest priority (special blue color)
        // ══════════════════════════════════════════════════════════════════════

        // P-1: Update available (BANNER or FORCE mode)
        if (pendingUpdate != null && pendingUpdate.updateMode != UpdateMode.NONE) {
            alerts.add(
                DeviceAlert.UpdateAvailable(
                    versionName = pendingUpdate.versionName,
                    versionCode = pendingUpdate.versionCode,
                    releaseNotes = pendingUpdate.releaseNotes,
                    isForced = pendingUpdate.updateMode == UpdateMode.FORCE
                )
            )
        }

        // ══════════════════════════════════════════════════════════════════════
        // CONNECTION ALERTS (P0, P2) - Highest priority
        // ══════════════════════════════════════════════════════════════════════

        val wifi = connectionState.wifiSinSalida
        // P0: No internet — salvo que la app esté reiniciando el WiFi a propósito.
        if (!connectionState.hasInternet) {
            alerts.add(if (wifi == EstadoWifiSinSalida.REINICIANDO) DeviceAlert.WifiSinSalida(reiniciando = true) else DeviceAlert.NoInternet)
        }

        // P2: Server down — si el detector confirmó que es el WiFi de la terminal, se dice ESO.
        if (connectionState.hasInternet && !connectionState.hasServer) {
            alerts.add(
                when (wifi) {
                    EstadoWifiSinSalida.NO -> DeviceAlert.ServerDown
                    EstadoWifiSinSalida.DETECTADO -> DeviceAlert.WifiSinSalida(reiniciando = false)
                    EstadoWifiSinSalida.REINICIANDO -> DeviceAlert.WifiSinSalida(reiniciando = true)
                }
            )
        }

        // P3: Slow connection (only if connected but latency >5s)
        // latencyMs can be null during cooldown (e.g., heartbeat error), use last known or 0
        if (connectionState.isFullyConnected && connectionState.isSlowConnection) {
            alerts.add(DeviceAlert.SlowConnection(connectionState.latencyMs ?: 0L))
        }

        // hz:15ec4b14:D11: las tarjetas aprobadas que siguen sólo aquí. A los 10 min el cliente ya se fue, como en el aviso verde.
        val ahora = System.currentTimeMillis()
        val recientes = aprobados.filter {
            val desde = it.desdeMillis.takeIf { hora -> hora > 0 } ?: vistosDesde[it.id] ?: ahora
            ahora - desde < AvisoDeCobrosPendientes.VENTANA_AVISO_MS
        }
        _loCobrado.value = AvisoDeCobrosPendientes.aprobadosPorSubir(recientes.map { it.totalCentavos })

        // ══════════════════════════════════════════════════════════════════════
        // DEVICE HEALTH ALERTS (P1, P3-P6)
        // ══════════════════════════════════════════════════════════════════════

        // P1: Battery critical
        if (health.batteryLevel in 0..10 && !health.batteryCharging) {
            alerts.add(DeviceAlert.BatteryCritical(health.batteryLevel))
        }
        // P3: Battery low
        else if (health.batteryLevel in 11..20 && !health.batteryCharging) {
            alerts.add(DeviceAlert.BatteryLow(health.batteryLevel))
        }

        // P4: Storage low
        if (health.storageAvailableGB in 0f..1f) {
            alerts.add(DeviceAlert.StorageLow(health.storageAvailableGB))
        }

        // P5: Weak signal (WiFi or cellular, not ethernet)
        if (networkInfo.isConnected && networkInfo.signalStrength != null && networkInfo.signalStrength in 0..1) {
            when (networkInfo.type) {
                NetworkType.WIFI -> alerts.add(DeviceAlert.WeakWifi(networkInfo.signalStrength, NetworkType.WIFI))
                NetworkType.CELLULAR -> alerts.add(DeviceAlert.WeakWifi(networkInfo.signalStrength, NetworkType.CELLULAR))
                else -> { /* Ethernet/Other — no signal alert */ }
            }
        }

        // P6: Memory low
        if (health.memoryInfo.isLow) {
            alerts.add(DeviceAlert.MemoryLow(health.memoryInfo.freeMB))
        }

        // ══════════════════════════════════════════════════════════════════════
        // PAYMENT QUEUE ALERTS (P4) - Pending or failed payments
        // ══════════════════════════════════════════════════════════════════════
        val queueState = paymentQueueStateManager.queueState.value
        val payments = DeviceAlert.PendingPayments(
            pendingCount = queueState.pendingCount,
            failedCount = queueState.failedCount,
            pendingRefundCount = queueState.pendingRefundCount,
            failedRefundCount = queueState.failedRefundCount,
            sonLoCobrado = queueState.hasAnyPayments && queueState.pendingRefundCount == 0 && queueState.failedRefundCount == 0 &&
                queueState.pendingCount <= recientes.count { it.enLaCola && !it.fallo } && queueState.failedCount <= recientes.count { it.fallo },
        )
        // Sin conexión, los cobros que esperan ya los explica su franja: «Lo cobrado se guarda y sube solo», o qué tarjeta es.
        val yaLoDice = (queueState.totalCount == queueState.pendingCount && alerts.any { it is DeviceAlert.NoInternet || it is DeviceAlert.ServerDown }) ||
            (payments.sonLoCobrado && alerts.any { it.esSinConexion })
        // Cerrar el pendiente sólo oculta ese aviso, nunca una falla posterior.
        if (payments.copy(sonLoCobrado = false) != dismissedPayments) dismissedPayments = null
        val seVeLaCola = queueState.hasAnyPayments && !yaLoDice && dismissedPayments == null
        if (seVeLaCola) alerts.add(payments)
        // hz:15ec4b14:D11: con conexión, si tarda en subir (uno normal tarda 1 a 3 s) y nadie más la está nombrando.
        if (alerts.none { it.esSinConexion } && !(seVeLaCola && payments.sonLoCobrado) && recientes.any { it.id in tardanEnSubir }) {
            alerts.add(DeviceAlert.AprobadoPorSubir)
        }

        // ══════════════════════════════════════════════════════════════════════
        // SIMULATED ALERTS (for testing)
        // ══════════════════════════════════════════════════════════════════════
        alerts.addAll(simulatedAlertsManager.simulatedAlerts.value)

        // Al volver la conexión, la franja no se quita de golpe: 2 s en verde en el mismo lugar. Si no, todo lo de abajo sube en ese
        // instante y el toque que iba a «Reintentar» cae en otro botón (deuda de hz:518a5782:D8).
        if (alerts.any { it.esSinConexion }) {
            conectadoJob?.cancel()
        } else if (_activeAlerts.value.any { it.esSinConexion }) {
            conectadoJob = viewModelScope.launch {
                delay(CONECTADO_MS)
                conectadoJob = null
                updateAlerts()
            }
        }
        if (conectadoJob?.isActive == true) alerts.add(DeviceAlert.Conectado)

        // ══════════════════════════════════════════════════════════════════════
        // FILTER AND SORT
        // ══════════════════════════════════════════════════════════════════════
        val filteredAlerts = alerts
            .distinctBy { it.type } // Remove duplicates (real + simulated)
            .filter { it.type !in dismissedAlerts || it.priority <= 2 } // Critical alerts can't be dismissed
            // Lowest number = highest priority. Sin conexión va antes que «Nueva versión»: sin internet no se puede bajar, y Mesas ya no
            // repite el aviso (hz:9a3fa1e1:D4). El que nombra una tarjeta ya aprobada también va arriba: la franja cerrada sólo enseña el primero.
            .sortedBy {
                val nombraLoCobrado = it is DeviceAlert.AprobadoPorSubir || (it is DeviceAlert.PendingPayments && it.sonLoCobrado)
                if (it.esSinConexion || it is DeviceAlert.Conectado || nombraLoCobrado) -2 else it.priority
            }

        _activeAlerts.value = filteredAlerts

        if (filteredAlerts.isNotEmpty()) {
            Timber.d("🏥 [DeviceHealth] Active alerts: ${filteredAlerts.map { it.type }}")
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // LIFECYCLE
    // ══════════════════════════════════════════════════════════════════════

    /**
     * Reset FAILED payments back to PENDING for retry — INCLUDING `permanent` rows
     * (fix round 1). Called when the user deliberately taps the "pending payments" alert.
     *
     * **Why `resetAllFailedIncludingPermanent`, not `resetAllFailed`:** the automatic
     * reconnect path ([com.jaac.avoqado_tpv.core.presentation.viewmodels.HomeViewModel])
     * must keep excluding `permanent = true` rows (F-10 — that's the infinite-retry loop
     * this whole change exists to kill). But a HUMAN tap is different: the badge reads
     * "$failedCount pagos fallidos" with a «Reintentar» button, counting ALL
     * FAILED rows regardless of `permanent` ([DeviceAlert.PendingPayments], driven by
     * [getFailedCount]), so if every failed row happened to be permanent (e.g. a stuck
     * token refresh misfired a 401 before fix round 1 — see `SyncOutcome.kt`),
     * `resetAllFailed()` would silently reset 0 rows: the operator taps, nothing
     * happens, the banner keeps inviting them to tap again — a dead affordance.
     * `resetAllFailedIncludingPermanent()` is the intended escape hatch instead.
     *
     * @param onResult Always invoked with the actual reset count, even 0 — so the caller
     *   can surface real feedback instead of the previous `if (count > 0)` silence (a
     *   genuine 0, e.g. from an underlying DB write failure, used to leave the operator
     *   with zero indication the tap did anything at all).
     */
    fun retryFailedPayments(onResult: (resetCount: Int) -> Unit = {}) {
        viewModelScope.launch {
            paymentQueueRepository.adelantarCitas() // hz:ee73fffa:D1: lo pidió una persona; las pendientes tampoco esperan su hora
            val count = paymentQueueRepository.resetAllFailedIncludingPermanent()
            if (count > 0) {
                Timber.i("🔄 [DeviceHealth] Reset $count failed payments (incl. permanent) back to PENDING for retry")
            } else {
                Timber.w("⚠️ [DeviceHealth] retryFailedPayments(): nothing was reset")
            }
            // Siempre refresca, no solo cuando count > 0 (fix round 1) — antes, un 0
            // dejaba el badge mostrando el conteo viejo sin ninguna corroboración de que
            // el tap se procesó de verdad.
            val pending = paymentQueueRepository.getPendingCount()
            val failed = paymentQueueRepository.getFailedCount()
            paymentQueueStateManager.refreshPaymentCounts(pending, failed) // sólo pagos: las devoluciones las publica RefundQueueRepositoryImpl
            onResult(count)
        }
    }

    override fun onCleared() {
        super.onCleared()
        monitoringJob?.cancel()
        networkObserverJob?.cancel()
        simulatedAlertsObserverJob?.cancel()
        connectionStateObserverJob?.cancel()
        updateObserverJob?.cancel()
        paymentQueueObserverJob?.cancel()
    }
}

// ══════════════════════════════════════════════════════════════════════
// DEVICE ALERT MODEL
// ══════════════════════════════════════════════════════════════════════

/**
 * Device Alert Types (for tracking dismissed alerts)
 */
/**
 * Cuanto esperamos a que el servidor responda tras un reintento MANUAL antes de
 * declararlo fallido en pantalla. 12s: arriba de una reconexion normal de WiFi/LTE
 * (medido 1-2s) y abajo de la paciencia de un cajero con fila.
 */
private const val CONNECTION_RETRY_TIMEOUT_MS = 12_000L

/** Con conexión, a partir de cuándo se avisa que un cobro aprobado no ha subido. */
internal const val TARDA_EN_SUBIR_MS = 15_000L

/** Lo que dura «Conectado» en la franja al volver la conexión. */
internal const val CONECTADO_MS = 2_000L

/**
 * Estado del reintento de conexion, tal como lo VE el cajero.
 *
 * [Failed] existe porque sin el no hay error posible: la maquina anterior volvia al
 * mismo estado de reposo tras fallar, asi que "no se pudo conectar" no tenia donde vivir.
 */
sealed interface ConnectionRetryState {
    /** En reposo, o ya reconectado. */
    data object Idle : ConnectionRetryState

    /** Sondeo en curso — el boton muestra spinner y el banner dice "Reconectando...". */
    data object Retrying : ConnectionRetryState

    /** Se agoto la ventana sin respuesta del servidor. El banner LO DICE. */
    data object Failed : ConnectionRetryState
}

enum class DeviceAlertType {
    UPDATE_AVAILABLE,  // P-1 - Highest priority (special - blue color)
    NO_INTERNET,       // P0 - Most critical
    CONECTADO,         // P0 - la conexión acaba de volver (2 s)
    BATTERY_CRITICAL,  // P1
    SERVER_DOWN,       // P2
    WIFI_SIN_SALIDA,   // P2 - WiFi enlazado sin pasar datos
    APROBADO_POR_SUBIR, // P2 - una tarjeta aprobada que tarda en llegar a Avoqado
    SLOW_CONNECTION,   // P3 - Slow internet (latency >5s)
    BATTERY_LOW,       // P3
    STORAGE_LOW,       // P4
    PENDING_PAYMENTS,  // P4 - Payments waiting to sync
    WEAK_WIFI,         // P5
    MEMORY_LOW         // P6
}

/**
 * Device Alert - Represents a device/connection warning
 *
 * Sealed class with priority for sorting.
 * Lower priority number = more critical.
 *
 * **Priority Hierarchy (Unified):**
 * - P-1: Update available - BLUE (highest priority, special color)
 * - P0: No internet - ORANGE (sin red es un estado normal, no una falla: nunca en rojo)
 * - P1: Battery critical (<10%) - RED
 * - P2: Server down - ORANGE
 * - P3: Battery low (<20%) - ORANGE
 * - P4: Storage low (<1GB) - YELLOW
 * - P5: WiFi weak (signal 0-1) - YELLOW
 * - P6: Memory low (<100MB) - YELLOW
 */
sealed class DeviceAlert(
    val priority: Int,
    val type: DeviceAlertType
) {
    private companion object {
        /** Sólo lo YA cobrado: con tarjeta no se puede cobrar sin conexión (hz:e3330e43:D23). */
        const val LO_COBRADO_SE_GUARDA = "Lo cobrado se guarda y sube solo"
    }

    /**
     * ¿Esta alerta muestra botón "Reintentar"?
     *
     * Dos significados distintos detrás del MISMO botón: en las de conexión reintenta el
     * enlace con el servidor; en PendingPayments reencola los pagos fallidos. Quien maneje
     * el tap debe distinguirlos — el feedback al operador no es intercambiable.
     */
    val isRetryable: Boolean
        get() = this is NoInternet || this is ServerDown || this is PendingPayments

    /** ¿Dice que la terminal no llega a Avoqado? Al quitarse deja un momento «Conectado». */
    val esSinConexion: Boolean
        get() = this is NoInternet || this is ServerDown || this is WifiSinSalida

    /**
     * Update available (P-1) - Highest priority, special blue color
     * Shows banner for BANNER mode, triggers blocking modal for FORCE mode
     */
    data class UpdateAvailable(
        val versionName: String,
        val versionCode: Int,
        val releaseNotes: String?,
        val isForced: Boolean // true = FORCE mode (blocking), false = BANNER mode
    ) : DeviceAlert(-1, DeviceAlertType.UPDATE_AVAILABLE) {
        val message: String get() = if (isForced) "Actualización obligatoria" else "Nueva versión disponible"
        val description: String get() = "v$versionName ${if (isForced) "- Requerida para continuar" else "- Toca para actualizar"}"
    }

    /**
     * No internet connection (P0). Con tarjeta no se puede cobrar; lo demás se guarda en la terminal. No manda a revisar el WiFi: la
     * terminal también usa su chip.
     */
    data object NoInternet : DeviceAlert(0, DeviceAlertType.NO_INTERNET) {
        val message: String get() = "Sin internet"
        val description: String get() = LO_COBRADO_SE_GUARDA
    }

    /** La conexión acaba de volver: [CONECTADO_MS] en verde, en el lugar del aviso que se va. */
    data object Conectado : DeviceAlert(0, DeviceAlertType.CONECTADO) {
        val message: String get() = "Conectado"
    }

    /**
     * Battery critical (<10%) - Requires immediate action
     * Device may shut down during transaction
     */
    data class BatteryCritical(val level: Int) : DeviceAlert(1, DeviceAlertType.BATTERY_CRITICAL) {
        val message: String get() = "Batería crítica ($level%)"
        val description: String get() = "Conecta el cargador para evitar apagado"
    }

    /**
     * Server down (P2) - Cannot reach Avoqado servers
     * Avoqado no contesta (2 latidos fallidos)
     */
    data object ServerDown : DeviceAlert(2, DeviceAlertType.SERVER_DOWN) {
        val message: String get() = "Sin conexión con Avoqado"
        val description: String get() = LO_COBRADO_SE_GUARDA
    }

    /**
     * WiFi de ESTA terminal enlazado sin pasar datos (P2): Google tampoco contesta. Testarudo, 29-sep-2026.
     * Sin botón «Reintentar» (fuera de [isRetryable]): su texto ya dice qué hacer.
     */
    data class WifiSinSalida(val reiniciando: Boolean) : DeviceAlert(2, DeviceAlertType.WIFI_SIN_SALIDA) {
        val message: String get() = "El WiFi de esta terminal no está pasando datos"
        val description: String get() =
            if (reiniciando) "Reiniciando el WiFi…" else "Apaga y prende el WiFi de la terminal, o usa el chip"
    }

    /** hz:15ec4b14:D11: ya hay conexión y una tarjeta aprobada todavía no llega a Avoqado. Cuál, lo dice [DeviceHealthViewModel.loCobrado]; se quita al subir. */
    data object AprobadoPorSubir : DeviceAlert(2, DeviceAlertType.APROBADO_POR_SUBIR) {
        val message: String get() = "Subiendo lo cobrado"
    }

    /**
     * Battery low (<20%) - Warning state
     * User should charge soon
     */
    data class BatteryLow(val level: Int) : DeviceAlert(3, DeviceAlertType.BATTERY_LOW) {
        val message: String get() = "Batería baja ($level%)"
        val description: String get() = "Conecta el cargador pronto"
    }

    /**
     * Slow internet connection (P3) - Latency >5 seconds
     * Payments may take longer, warn the cashier
     */
    data class SlowConnection(val latencyMs: Long) : DeviceAlert(3, DeviceAlertType.SLOW_CONNECTION) {
        val message: String get() = "Internet lento"
        val description: String get() = "Los cobros pueden tardar más"
    }

    /**
     * Pending payments in sync queue (P4)
     * Orange if failed, yellow if only pending
     */
    data class PendingPayments(
        val pendingCount: Int,
        val failedCount: Int,
        val pendingRefundCount: Int = 0,
        val failedRefundCount: Int = 0,
        /** hz:15ec4b14:D11: todo lo que cuenta son tarjetas aprobadas que la franja ya nombra. Con algo más en la cola, cada cosa conserva su aviso. */
        val sonLoCobrado: Boolean = false,
    ) : DeviceAlert(4, DeviceAlertType.PENDING_PAYMENTS) {
        // 💸 Las devoluciones se nombran aparte (auditoría de Codex F10): «3 pagos pendientes» que en
        // realidad son devoluciones sin registrar engañan al cajero sobre qué falta en la caja.
        val message: String get() {
            val partes = mutableListOf<String>()
            if (failedCount > 0) partes += "$failedCount ${if (failedCount == 1) "pago fallido" else "pagos fallidos"}"
            if (failedRefundCount > 0) partes += "$failedRefundCount ${if (failedRefundCount == 1) "reembolso" else "reembolsos"} rechazado${if (failedRefundCount == 1) "" else "s"}"
            if (partes.isEmpty() && pendingCount > 0) partes += "$pendingCount ${if (pendingCount == 1) "pago pendiente" else "pagos pendientes"}"
            if (partes.isEmpty() && pendingRefundCount > 0) partes += "$pendingRefundCount ${if (pendingRefundCount == 1) "reembolso" else "reembolsos"} sin registrar"
            if (partes.isEmpty()) partes += "$pendingCount pagos pendientes"
            return partes.joinToString(" · ")
        }
        val description: String get() = when {
            failedRefundCount > 0 -> "Revísalos en Caja antes de cerrar la caja"
            failedCount > 0 -> "Todavía no llegan a Avoqado"
            pendingRefundCount > 0 -> "Se registran solos al volver la red"
            else -> "Pendientes de sincronizar"
        }

        /**
         * Qué se le dice al cajero tras tocar «Reintentar», sabiendo cuántos PAGOS se
         * reencolaron. Las devoluciones no se «reintentan» con el botón: las PENDING las
         * reproduce el worker solo (el toque ya pidió `runNow`) y las RECHAZADAS necesitan a
         * una persona en Caja. Antes el texto sólo conocía pagos: con «1 devolución rechazada»
         * en el banner, el botón contestaba «No hay pagos pendientes de reintentar» (founder, N86,
         * 7-sep-2026).
         */
        fun mensajeTrasReintentar(pagosReencolados: Int): String = when {
            pagosReencolados > 0 -> "Reintentando $pagosReencolados pago(s)..."
            pendingRefundCount > 0 ->
                "Reintentando $pendingRefundCount reembolso${if (pendingRefundCount == 1) "" else "s"} sin registrar..."
            failedRefundCount > 0 ->
                "Los reembolsos rechazados no se reintentan: revísalos en Caja al cerrar la caja"
            else -> "No hay pagos pendientes de reintentar en este momento"
        }
    }

    /**
     * Storage low (<1GB) - May cause write failures
     * Database operations could fail
     */
    data class StorageLow(val availableGB: Float) : DeviceAlert(4, DeviceAlertType.STORAGE_LOW) {
        val message: String get() = "Almacenamiento bajo"
        val description: String get() = "Solo ${String.format("%.1f", availableGB)} GB disponibles"
    }

    /**
     * WiFi weak (signal 0-1 out of 4) - May cause slow/failed requests
     * Payments may timeout
     */
    data class WeakWifi(
        val signalStrength: Int,
        val networkType: NetworkType = NetworkType.WIFI
    ) : DeviceAlert(5, DeviceAlertType.WEAK_WIFI) {
        val message: String get() = when (networkType) {
            NetworkType.CELLULAR -> "Señal celular débil"
            else -> "Señal WiFi débil"
        }
        val description: String get() = "Los pagos pueden ser lentos"
    }

    /**
     * Memory low (<100MB free) - App may crash
     * System may kill the app
     */
    data class MemoryLow(val freeMB: Long) : DeviceAlert(6, DeviceAlertType.MEMORY_LOW) {
        val message: String get() = "Memoria baja"
        val description: String get() = "Solo $freeMB MB disponibles"
    }
}

/**
 * Extension to get alert color based on priority
 */
fun DeviceAlert.getAlertColor(): AlertColor {
    return when {
        priority == -1 -> AlertColor.UPDATE        // Blue - Update available (special)
        this is DeviceAlert.Conectado -> AlertColor.OK
        esSinConexion || this is DeviceAlert.AprobadoPorSubir -> AlertColor.WARNING        // Naranja: sin red se sigue trabajando, no es una falla
        priority in 0..2 -> AlertColor.CRITICAL    // Red - P1 (Battery critical)
        this is DeviceAlert.SlowConnection -> AlertColor.WARNING  // Orange - Slow connection
        this is DeviceAlert.PendingPayments && (this as DeviceAlert.PendingPayments).failedCount > 0 -> AlertColor.WARNING  // Orange - Failed payments
        priority == 3 -> AlertColor.WARNING        // Orange - P3 (Battery low)
        else -> AlertColor.CAUTION                 // Yellow - P4-P6
    }
}

/**
 * Alert color categories
 */
enum class AlertColor {
    UPDATE,    // Blue - Update available (special, not an error)
    OK,        // Green - la conexión acaba de volver
    CRITICAL,  // Red - Immediate action required
    WARNING,   // Orange - Action needed soon
    CAUTION    // Yellow - Informational warning
}
