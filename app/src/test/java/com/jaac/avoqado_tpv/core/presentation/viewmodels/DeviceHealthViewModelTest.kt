package com.jaac.avoqado_tpv.core.presentation.viewmodels

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.dao.AprobadoPorSubir
import com.jaac.avoqado_tpv.core.data.network.AvoqadoUpdateInfo
import com.jaac.avoqado_tpv.core.data.network.UpdateMode
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.ConnectivityObserver
import com.jaac.avoqado_tpv.core.util.DeviceHealthMonitor
import com.jaac.avoqado_tpv.core.util.EstadoWifiSinSalida
import com.jaac.avoqado_tpv.core.util.MemoryInfo
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.core.util.NetworkStatus
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.SimulatedAlertsManager
import com.jaac.avoqado_tpv.core.util.SystemHealth
import com.jaac.avoqado_tpv.core.util.UpdateCheckManager
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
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
class DeviceHealthViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var deviceHealthMonitor: DeviceHealthMonitor
    private lateinit var networkMonitor: NetworkMonitor
    private lateinit var connectivityObserver: ConnectivityObserver
    private lateinit var simulatedAlertsManager: SimulatedAlertsManager
    private lateinit var connectionStateManager: ConnectionStateManager
    private lateinit var updateCheckManager: UpdateCheckManager
    private lateinit var paymentQueueStateManager: com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
    private lateinit var paymentQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository

    private val fakeNetworkStatus = MutableSharedFlow<NetworkStatus>()
    private val fakeSimulatedAlerts = MutableStateFlow<Set<DeviceAlert>>(emptySet())
    private val fakeConnectionState = MutableStateFlow(
        com.jaac.avoqado_tpv.core.util.ConnectionState(hasInternet = true, hasServer = true)
    )
    private val fakePendingUpdate = MutableStateFlow<AvoqadoUpdateInfo?>(null)

    private fun healthySystem() = SystemHealth(
        platform = "Android",
        osVersion = "Android 13",
        deviceModel = "PAX A80",
        manufacturer = "PAX",
        batteryLevel = 80,
        batteryCharging = false,
        storageAvailableGB = 5.0f,
        memoryInfo = MemoryInfo(totalMB = 1024, usedMB = 512, freeMB = 512),
        uptime = 100000L
    )

    private val connectedNetworkInfo = NetworkInfo(
        type = NetworkType.WIFI,
        isMetered = false,
        isConnected = true,
        signalStrength = 3
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)

        deviceHealthMonitor = mockk(relaxed = true)
        networkMonitor = mockk(relaxed = true)
        connectivityObserver = mockk(relaxed = true)
        simulatedAlertsManager = mockk(relaxed = true)
        connectionStateManager = mockk(relaxed = true)
        updateCheckManager = mockk(relaxed = true)
        paymentQueueStateManager = com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager()
        paymentQueueRepository = mockk(relaxed = true)

        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem()
        every { networkMonitor.getCurrentNetworkInfo() } returns connectedNetworkInfo
        every { connectivityObserver.observe() } returns fakeNetworkStatus
        every { simulatedAlertsManager.simulatedAlerts } returns fakeSimulatedAlerts
        every { connectionStateManager.connectionState } returns fakeConnectionState
        every { updateCheckManager.pendingUpdate } returns fakePendingUpdate
    }

    @After
    fun tearDown() {
        soltarMain()
        unmockkAll()
    }

    private fun createViewModel(): DeviceHealthViewModel {
        return DeviceHealthViewModel(
            deviceHealthMonitor = deviceHealthMonitor,
            networkMonitor = networkMonitor,
            connectivityObserver = connectivityObserver,
            simulatedAlertsManager = simulatedAlertsManager,
            connectionStateManager = connectionStateManager,
            updateCheckManager = updateCheckManager,
            paymentQueueStateManager = paymentQueueStateManager,
            paymentQueueRepository = paymentQueueRepository
        )
    }

    // ========================================
    // HEALTHY DEVICE TESTS
    // ========================================

    @Test
    fun `no alerts when device is healthy`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        assertThat(viewModel.activeAlerts.value).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // BATTERY ALERT TESTS
    // ========================================

    @Test
    fun `battery critical alert at 5 percent`() = runTest(testDispatcher) {
        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem().copy(
            batteryLevel = 5,
            batteryCharging = false
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts).hasSize(1)
        assertThat(alerts.first()).isInstanceOf(DeviceAlert.BatteryCritical::class.java)
        assertThat((alerts.first() as DeviceAlert.BatteryCritical).level).isEqualTo(5)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `battery low alert at 15 percent`() = runTest(testDispatcher) {
        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem().copy(
            batteryLevel = 15,
            batteryCharging = false
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts).hasSize(1)
        assertThat(alerts.first()).isInstanceOf(DeviceAlert.BatteryLow::class.java)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `no battery alert when charging`() = runTest(testDispatcher) {
        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem().copy(
            batteryLevel = 5,
            batteryCharging = true
        )

        val viewModel = createViewModel()

        val batteryAlerts = viewModel.activeAlerts.value.filter {
            it is DeviceAlert.BatteryCritical || it is DeviceAlert.BatteryLow
        }
        assertThat(batteryAlerts).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // PRIORITY & SORTING TESTS
    // ========================================

    @Test
    fun `alerts sorted by priority`() = runTest(testDispatcher) {
        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem().copy(
            batteryLevel = 5,
            batteryCharging = false,
            memoryInfo = MemoryInfo(totalMB = 1024, usedMB = 960, freeMB = 64)
        )
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = false,
            hasServer = false
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.size).isAtLeast(2)
        for (i in 0 until alerts.size - 1) {
            assertThat(alerts[i].priority).isAtMost(alerts[i + 1].priority)
        }
        assertThat(alerts.first()).isInstanceOf(DeviceAlert.NoInternet::class.java)
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // DISMISS TESTS
    // ========================================

    @Test
    fun `critical alerts cannot be dismissed`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = false,
            hasServer = false
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts).isNotEmpty()

        viewModel.dismissAlert(alerts.first())

        assertThat(viewModel.activeAlerts.value).contains(alerts.first())
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `non-critical alerts can be dismissed`() = runTest(testDispatcher) {
        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem().copy(
            memoryInfo = MemoryInfo(totalMB = 1024, usedMB = 960, freeMB = 64)
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts).hasSize(1)
        assertThat(alerts.first()).isInstanceOf(DeviceAlert.MemoryLow::class.java)

        viewModel.dismissAlert(alerts.first())

        assertThat(viewModel.activeAlerts.value).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // UI STATE TESTS
    // ========================================

    @Test
    fun `toggleExpanded works`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        assertThat(viewModel.isExpanded.value).isFalse()

        viewModel.toggleExpanded()
        assertThat(viewModel.isExpanded.value).isTrue()

        viewModel.toggleExpanded()
        assertThat(viewModel.isExpanded.value).isFalse()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // UPDATE ALERT TESTS
    // ========================================

    @Test
    fun `update available has highest priority`() = runTest(testDispatcher) {
        every { deviceHealthMonitor.getSystemHealth() } returns healthySystem().copy(
            batteryLevel = 15,
            batteryCharging = false
        )
        fakePendingUpdate.value = AvoqadoUpdateInfo(
            id = "update-1",
            versionName = "2.0.0",
            versionCode = 200,
            downloadUrl = "https://example.com/update.apk",
            fileSize = "50000000",
            checksum = "abc123",
            releaseNotes = "New features",
            updateMode = UpdateMode.BANNER,
            minAndroidSdk = 28,
            publishedAt = "2025-01-01T00:00:00Z"
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.size).isAtLeast(2)
        assertThat(alerts[0]).isInstanceOf(DeviceAlert.UpdateAvailable::class.java)
        assertThat(alerts[1]).isInstanceOf(DeviceAlert.BatteryLow::class.java)
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // CONNECTION STATE ALERT TESTS
    // ========================================

    @Test
    fun `no internet alert when disconnected`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = false,
            hasServer = false
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.NoInternet }).isTrue()
        viewModel.viewModelScope.cancel()
    }

    // WiFi «conectado pero sin datos» (Testarudo, 29-sep-2026): el banner dice QUÉ se cayó.

    @Test
    fun `wifi sin salida reemplaza a sin conexion al servidor`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = true,
            hasServer = false,
            wifiSinSalida = EstadoWifiSinSalida.DETECTADO
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.WifiSinSalida && !it.reiniciando }).isTrue()
        assertThat(alerts.any { it is DeviceAlert.ServerDown }).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `reiniciando con el wifi apagado no dice sin conexion a internet`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = false,
            hasServer = false,
            wifiSinSalida = EstadoWifiSinSalida.REINICIANDO
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.WifiSinSalida && it.reiniciando }).isTrue()
        assertThat(alerts.any { it is DeviceAlert.NoInternet }).isFalse()
        viewModel.viewModelScope.cancel()
    }

    // hz:9a3fa1e1:D4: al volver, la franja se queda 2 s en verde; quitándose de golpe, lo de abajo subía bajo el dedo.

    @Test
    fun `al volver la conexión dice Conectado 2 s y se quita`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(hasInternet = false, hasServer = false)
        val viewModel = createViewModel()

        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState()

        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.Conectado)
        advanceTimeBy(CONECTADO_MS - 1)
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.Conectado)
        advanceTimeBy(2)
        assertThat(viewModel.activeAlerts.value).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `si se vuelve a caer antes de los 2 s no dice Conectado, y al volver cuenta otros 2 s`() = runTest(testDispatcher) {
        val sinRed = com.jaac.avoqado_tpv.core.util.ConnectionState(hasInternet = false, hasServer = false)
        fakeConnectionState.value = sinRed
        val viewModel = createViewModel()
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState()
        advanceTimeBy(1_500)

        fakeConnectionState.value = sinRed
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.NoInternet)
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState()
        advanceTimeBy(1_500) // la primera vuelta ya cumplió sus 2 s: no quita la segunda

        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.Conectado)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `con la terminal siempre conectada nunca sale Conectado`() = runTest(testDispatcher) {
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 1, failedCount = 0)
        val viewModel = createViewModel()

        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 0, failedCount = 0)

        assertThat(viewModel.activeAlerts.value).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `sin internet se dice antes que la versión nueva, que sin internet no se puede bajar`() = runTest(testDispatcher) {
        fakePendingUpdate.value = AvoqadoUpdateInfo(
            id = "update-1",
            versionName = "2.0.0",
            versionCode = 200,
            downloadUrl = "https://example.com/update.apk",
            fileSize = "50000000",
            checksum = "abc123",
            releaseNotes = "New features",
            updateMode = UpdateMode.BANNER,
            minAndroidSdk = 28,
            publishedAt = "2025-01-01T00:00:00Z"
        )
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(hasInternet = false, hasServer = false)

        val viewModel = createViewModel()

        assertThat(viewModel.activeAlerts.value.map { it.type })
            .containsExactly(DeviceAlertType.NO_INTERNET, DeviceAlertType.UPDATE_AVAILABLE).inOrder()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // SLOW CONNECTION ALERT TESTS
    // ========================================

    @Test
    fun `slow connection alert when isSlowConnection is true`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = true,
            hasServer = true,
            latencyMs = 3732,
            isSlowConnection = true
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.SlowConnection }).isTrue()
        val slowAlert = alerts.first { it is DeviceAlert.SlowConnection } as DeviceAlert.SlowConnection
        assertThat(slowAlert.latencyMs).isEqualTo(3732)
        assertThat(slowAlert.message).isEqualTo("Internet lento")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `no slow connection alert when isSlowConnection is false`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = true,
            hasServer = true,
            latencyMs = 1578,
            isSlowConnection = false
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.none { it is DeviceAlert.SlowConnection }).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `slow connection alert with null latencyMs during cooldown does not crash`() = runTest(testDispatcher) {
        // During hysteresis cooldown, isSlowConnection can be true while latencyMs is null
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = true,
            hasServer = true,
            latencyMs = null,
            isSlowConnection = true
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.SlowConnection }).isTrue()
        val slowAlert = alerts.first { it is DeviceAlert.SlowConnection } as DeviceAlert.SlowConnection
        assertThat(slowAlert.latencyMs).isEqualTo(0L)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `no slow connection alert when disconnected even with slow flag`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = false,
            hasServer = false,
            latencyMs = 10000,
            isSlowConnection = true
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        // Should have NoInternet, not SlowConnection
        assertThat(alerts.none { it is DeviceAlert.SlowConnection }).isTrue()
        assertThat(alerts.any { it is DeviceAlert.NoInternet }).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `slow connection alert is dismissable`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(
            hasInternet = true,
            hasServer = true,
            latencyMs = 6000,
            isSlowConnection = true
        )

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.SlowConnection }).isTrue()

        viewModel.dismissAlert(alerts.first { it is DeviceAlert.SlowConnection })

        assertThat(viewModel.activeAlerts.value.none { it is DeviceAlert.SlowConnection }).isTrue()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // PENDING PAYMENTS ALERT TESTS
    // ========================================

    @Test
    fun `pending payments alert when queue has pending items`() = runTest(testDispatcher) {
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 3, failedCount = 0)

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.PendingPayments }).isTrue()
        val paymentAlert = alerts.first { it is DeviceAlert.PendingPayments } as DeviceAlert.PendingPayments
        assertThat(paymentAlert.pendingCount).isEqualTo(3)
        assertThat(paymentAlert.failedCount).isEqualTo(0)
        assertThat(paymentAlert.message).isEqualTo("3 pagos pendientes")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `pending payments alert shows failed count when failures exist`() = runTest(testDispatcher) {
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 1, failedCount = 2)

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.PendingPayments }).isTrue()
        val paymentAlert = alerts.first { it is DeviceAlert.PendingPayments } as DeviceAlert.PendingPayments
        assertThat(paymentAlert.failedCount).isEqualTo(2)
        assertThat(paymentAlert.message).isEqualTo("2 pagos fallidos")
        assertThat(paymentAlert.description).isEqualTo("Todavía no llegan a Avoqado")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `sin conexión, los pagos que esperan no suman otro aviso - los fallidos sí`() = runTest(testDispatcher) {
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(hasInternet = false, hasServer = false)
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 3, failedCount = 0)
        val viewModel = createViewModel()
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.NoInternet)

        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 3, failedCount = 1)

        assertThat(viewModel.activeAlerts.value.map { it.type })
            .containsExactly(DeviceAlertType.NO_INTERNET, DeviceAlertType.PENDING_PAYMENTS).inOrder()
        viewModel.viewModelScope.cancel()
    }

    private fun aprobado(centavos: Long, haceMs: Long, enLaCola: Boolean = false, id: String = "a", fallo: Boolean = false) =
        AprobadoPorSubir(id, centavos, System.currentTimeMillis() - haceMs, enLaCola, fallo)

    /** hz:15ec4b14:D11: la PAX guarda lo aprobado en la libreta de su motor, que la cola de pagos no cuenta. */
    @Test
    fun `sin conexión dice qué tarjeta ya se aprobó, y al subir deja de decirlo`() = runTest(testDispatcher) {
        val aprobados = MutableStateFlow(listOf(aprobado(2_000, haceMs = 5_000)))
        every { paymentQueueRepository.observarAprobadosPorSubir() } returns aprobados
        fakeConnectionState.value = com.jaac.avoqado_tpv.core.util.ConnectionState(hasInternet = true, hasServer = false)
        val viewModel = createViewModel()

        assertThat(viewModel.loCobrado.value).isEqualTo("Cobro aprobado de $20.00 por subir: no lo cobres otra vez")
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.ServerDown)

        aprobados.value = emptyList()
        assertThat(viewModel.loCobrado.value).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `con conexión sólo avisa si lo aprobado tarda en subir, esté o no en la cola`() = runTest(testDispatcher) {
        // La hora de la libreta es la del INICIO: el cliente tardó 40 s en acercar su tarjeta (Codex plan r1).
        val aprobados = MutableStateFlow(listOf(aprobado(2_000, haceMs = 40_000)))
        every { paymentQueueRepository.observarAprobadosPorSubir() } returns aprobados
        val viewModel = createViewModel()
        // Un cobro normal tarda 1 a 3 s en registrarse: nada parpadea.
        advanceTimeBy(3_000)
        assertThat(viewModel.activeAlerts.value).isEmpty()

        advanceTimeBy(TARDA_EN_SUBIR_MS)
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.AprobadoPorSubir)

        // Codex código r1 #2: ya en la cola, pero el contador sigue en 0 mientras el primer envío está colgado. Al salir del recibo, algo lo tiene que decir.
        // Y sin volver a esperar (r2 #2): es el mismo cobro, con su misma llave.
        aprobados.value = listOf(aprobado(2_000, haceMs = 60_000, enLaCola = true))
        runCurrent()
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.AprobadoPorSubir)

        // En cuanto la cola lo cuenta, un solo aviso; si lo cierran, el de la tarjeta sigue.
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 1, failedCount = 0)
        runCurrent()
        val deLaCola = DeviceAlert.PendingPayments(1, 0, sonLoCobrado = true)
        assertThat(viewModel.activeAlerts.value).containsExactly(deLaCola)
        viewModel.dismissAlert(deLaCola)
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.AprobadoPorSubir)
        viewModel.viewModelScope.cancel()
    }

    /** Codex código r1 #3: la cola tiene más que la tarjeta recién aprobada; cada cosa dice lo suyo. */
    @Test
    fun `el pago fallido de antes y el reembolso rechazado conservan su aviso junto al de lo aprobado`() = runTest(testDispatcher) {
        every { paymentQueueRepository.observarAprobadosPorSubir() } returns MutableStateFlow(listOf(aprobado(2_000, haceMs = 5_000, enLaCola = true)))
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 1, failedCount = 1)
        val viewModel = createViewModel()
        advanceTimeBy(TARDA_EN_SUBIR_MS + 1)
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.AprobadoPorSubir, DeviceAlert.PendingPayments(1, 1)).inOrder()

        // El contador todavía no cuenta la recién aprobada: el que falló sigue siendo el de antes.
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 0, failedCount = 1)
        runCurrent()
        assertThat(viewModel.activeAlerts.value).containsExactly(DeviceAlert.AprobadoPorSubir, DeviceAlert.PendingPayments(0, 1)).inOrder()

        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 1, failedCount = 0)
        paymentQueueStateManager.refreshRefundCounts(pendingRefundCount = 0, failedRefundCount = 1)
        runCurrent()
        assertThat(viewModel.activeAlerts.value)
            .containsExactly(DeviceAlert.AprobadoPorSubir, DeviceAlert.PendingPayments(1, 0, failedRefundCount = 1)).inOrder()
        viewModel.viewModelScope.cancel()
    }

    /** La libreta del motor no siempre anota la hora de pared: sin ella cuenta desde que la app lo vio, no desde 1970 (Codex plan r1). */
    @Test
    fun `un aprobado sin hora también se nombra`() = runTest(testDispatcher) {
        every { paymentQueueRepository.observarAprobadosPorSubir() } returns MutableStateFlow(listOf(AprobadoPorSubir("m", 2_000, 0, false)))
        val viewModel = createViewModel()
        assertThat(viewModel.loCobrado.value).isEqualTo("Cobro aprobado de $20.00 por subir: no lo cobres otra vez")
        viewModel.viewModelScope.cancel()
    }

    /** La franja cerrada sólo enseña el primer aviso: lo aprobado no se queda escondido detrás de la batería (Codex plan r1). */
    @Test
    fun `lo aprobado va antes que los avisos del aparato, y sin nada que nombrar todo sigue en su orden`() = runTest(testDispatcher) {
        val aprobados = MutableStateFlow(listOf(aprobado(2_000, haceMs = 5_000, enLaCola = true, fallo = true)))
        every { paymentQueueRepository.observarAprobadosPorSubir() } returns aprobados
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 0, failedCount = 1)
        val viewModel = createViewModel()
        fakeSimulatedAlerts.value = setOf(DeviceAlert.BatteryCritical(5))
        assertThat(viewModel.activeAlerts.value.map { it.type })
            .containsExactly(DeviceAlertType.PENDING_PAYMENTS, DeviceAlertType.BATTERY_CRITICAL).inOrder()

        aprobados.value = emptyList()
        assertThat(viewModel.activeAlerts.value.map { it.type })
            .containsExactly(DeviceAlertType.BATTERY_CRITICAL, DeviceAlertType.PENDING_PAYMENTS).inOrder()
        viewModel.viewModelScope.cancel()
    }

    /** Founder, 24 y 25-sep: a los 10 min el cliente ya se fue; la franja vuelve a «Lo cobrado se guarda y sube solo». */
    @Test
    fun `a los diez minutos deja de nombrarlo`() = runTest(testDispatcher) {
        every { paymentQueueRepository.observarAprobadosPorSubir() } returns MutableStateFlow(listOf(aprobado(2_000, haceMs = 11 * 60_000L)))
        val viewModel = createViewModel()
        assertThat(viewModel.loCobrado.value).isNull()
        assertThat(viewModel.activeAlerts.value).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `no pending payments alert when queue is empty`() = runTest(testDispatcher) {
        // Default state — no payments
        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.none { it is DeviceAlert.PendingPayments }).isTrue()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cerrar el pendiente no oculta un pago fallido ni un reembolso rechazado`() = runTest(testDispatcher) {
        paymentQueueStateManager.refreshPaymentCounts(1, 0)
        val vm = createViewModel()
        fun aviso() = vm.activeAlerts.value.filterIsInstance<DeviceAlert.PendingPayments>().single()
        vm.dismissAlert(aviso())

        paymentQueueStateManager.refreshPaymentCounts(0, 1)
        assertThat(aviso().message).isEqualTo("1 pago fallido")
        vm.dismissAlert(aviso())
        assertThat(vm.activeAlerts.value.none { it is DeviceAlert.PendingPayments }).isTrue()

        paymentQueueStateManager.refreshRefundCounts(0, 1)
        assertThat(aviso().message).contains("1 reembolso rechazado")
        paymentQueueStateManager.refreshCounts(0, 0, 0, 0)
        paymentQueueStateManager.refreshPaymentCounts(0, 1)
        assertThat(aviso().failedCount).isEqualTo(1)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `pending payments alert is dismissable`() = runTest(testDispatcher) {
        paymentQueueStateManager.refreshPaymentCounts(pendingCount = 2, failedCount = 0)

        val viewModel = createViewModel()

        val alerts = viewModel.activeAlerts.value
        assertThat(alerts.any { it is DeviceAlert.PendingPayments }).isTrue()

        viewModel.dismissAlert(alerts.first { it is DeviceAlert.PendingPayments })

        assertThat(viewModel.activeAlerts.value.none { it is DeviceAlert.PendingPayments }).isTrue()
        viewModel.viewModelScope.cancel()
    }

    // ========================================
    // RETRY FAILED PAYMENTS TESTS (fix round 1 — Critical + Important)
    // ========================================
    // Before this fix, retryFailedPayments() called resetAllFailed() — the SAME method
    // the automatic reconnect path uses, which (correctly) excludes permanent=true rows.
    // If every FAILED row happened to be permanent, the human tap reset 0 rows, the
    // `if (count > 0)` guard skipped everything (no refresh, no feedback), and the
    // «Reintentar» banner kept inviting a tap that did nothing.
    // Forever. These tests pin the fix: the human path calls the INCLUDING-permanent
    // method, always refreshes, and always reports its real result to the caller.

    @Test
    fun `retryFailedPayments calls resetAllFailedIncludingPermanent, never resetAllFailed`() = runTest(testDispatcher) {
        coEvery { paymentQueueRepository.resetAllFailedIncludingPermanent() } returns 2
        coEvery { paymentQueueRepository.getPendingCount() } returns 0
        coEvery { paymentQueueRepository.getFailedCount() } returns 0
        val viewModel = createViewModel()

        viewModel.retryFailedPayments()

        coVerify(exactly = 1) { paymentQueueRepository.resetAllFailedIncludingPermanent() }
        coVerify(exactly = 1) { paymentQueueRepository.adelantarCitas() } // hz:ee73fffa:D1: las pendientes tampoco esperan su hora
        coVerify(exactly = 0) { paymentQueueRepository.resetAllFailed() }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `retryFailedPayments reports the real reset count to onResult, even zero`() = runTest(testDispatcher) {
        // The dead-affordance scenario: everything FAILED was permanent, so even the
        // INCLUDING-permanent reset legitimately finds nothing (or, post fix, a real
        // write failure). Either way the caller must be told — not left to infer
        // "probably nothing happened" from silence.
        coEvery { paymentQueueRepository.resetAllFailedIncludingPermanent() } returns 0
        coEvery { paymentQueueRepository.getPendingCount() } returns 0
        coEvery { paymentQueueRepository.getFailedCount() } returns 3
        val viewModel = createViewModel()
        var observedResult: Int? = null

        viewModel.retryFailedPayments { resetCount -> observedResult = resetCount }

        assertThat(observedResult).isEqualTo(0)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `retryFailedPayments reports a positive count to onResult`() = runTest(testDispatcher) {
        coEvery { paymentQueueRepository.resetAllFailedIncludingPermanent() } returns 2
        coEvery { paymentQueueRepository.getPendingCount() } returns 2
        coEvery { paymentQueueRepository.getFailedCount() } returns 0
        val viewModel = createViewModel()
        var observedResult: Int? = null

        viewModel.retryFailedPayments { resetCount -> observedResult = resetCount }

        assertThat(observedResult).isEqualTo(2)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `retryFailedPayments always refreshes queue counts, even when nothing was reset`() = runTest(testDispatcher) {
        // Before fix round 1 this refresh lived INSIDE `if (count > 0)` — a 0-return left
        // the badge showing stale counts with no corroboration the tap was even processed.
        coEvery { paymentQueueRepository.resetAllFailedIncludingPermanent() } returns 0
        coEvery { paymentQueueRepository.getPendingCount() } returns 5
        coEvery { paymentQueueRepository.getFailedCount() } returns 1
        val viewModel = createViewModel()

        viewModel.retryFailedPayments()

        coVerify(exactly = 1) { paymentQueueRepository.getPendingCount() }
        coVerify(exactly = 1) { paymentQueueRepository.getFailedCount() }
        assertThat(paymentQueueStateManager.queueState.value.pendingCount).isEqualTo(5)
        assertThat(paymentQueueStateManager.queueState.value.failedCount).isEqualTo(1)
        viewModel.viewModelScope.cancel()
    }
    // ── «Reintentar» con devoluciones en el banner (founder, N86, 7-sep-2026) ──────────────
    // Con «1 devolución rechazada» el botón contestaba «No hay pagos pendientes de reintentar».

    @Test
    fun `mensaje tras reintentar - pagos reencolados mandan sobre todo lo demas`() {
        val alerta = DeviceAlert.PendingPayments(pendingCount = 0, failedCount = 2, pendingRefundCount = 1, failedRefundCount = 1)
        assertThat(alerta.mensajeTrasReintentar(pagosReencolados = 2)).isEqualTo("Reintentando 2 pago(s)...")
    }

    @Test
    fun `mensaje tras reintentar - devoluciones PENDING se reintentan solas y lo dice`() {
        val alerta = DeviceAlert.PendingPayments(pendingCount = 0, failedCount = 0, pendingRefundCount = 1, failedRefundCount = 0)
        assertThat(alerta.mensajeTrasReintentar(pagosReencolados = 0)).isEqualTo("Reintentando 1 reembolso sin registrar...")
    }

    @Test
    fun `mensaje tras reintentar - una devolucion RECHAZADA no se reintenta, manda a Caja`() {
        val alerta = DeviceAlert.PendingPayments(pendingCount = 0, failedCount = 0, pendingRefundCount = 0, failedRefundCount = 1)
        assertThat(alerta.mensajeTrasReintentar(pagosReencolados = 0))
            .isEqualTo("Los reembolsos rechazados no se reintentan: revísalos en Caja al cerrar la caja")
    }

    @Test
    fun `mensaje tras reintentar - sin nada que reintentar lo dice como antes`() {
        val alerta = DeviceAlert.PendingPayments(pendingCount = 0, failedCount = 0)
        assertThat(alerta.mensajeTrasReintentar(pagosReencolados = 0)).isEqualTo("No hay pagos pendientes de reintentar en este momento")
    }
}
