package com.jaac.avoqado_tpv.core.util

import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connection State Manager
 *
 * Singleton that holds the current connection state.
 * This bridges ConnectionViewModel (which handles reconnection logic)
 * with DeviceHealthViewModel (which shows unified alerts).
 *
 * **Why Singleton?**
 * - ConnectionViewModel updates connection state
 * - DeviceHealthViewModel observes and includes in unified alert list
 * - Single source of truth for connection status across the app
 *
 * **Alert Priority:**
 * - P0: No internet (most critical)
 * - P2: Server down
 *
 * **Slow Connection Detection:**
 * Uses hysteresis to prevent the "Internet lento" banner from flickering.
 * Once a slow measurement (>= 5000ms) is detected, the alert stays active
 * for at least [SLOW_COOLDOWN_MS] even if subsequent measurements are fast
 * (heartbeat payloads are small, so warm connections appear fast even on slow networks).
 */
@Singleton
class ConnectionStateManager @Inject constructor() {

    companion object {
        const val SLOW_THRESHOLD_MS = 5_000L
        const val SLOW_COOLDOWN_MS = 60_000L
    }

    private val _connectionState = MutableStateFlow(ConnectionState())
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    /** Timestamp (epoch ms) when a slow measurement was last observed */
    @Volatile
    private var lastSlowDetectedAt: Long = 0L

    /** Skip the first measurement (cold TCP + TLS + DNS is always slow) */
    @Volatile
    private var measurementCount: Int = 0

    private val _latido = MutableStateFlow(Latido())

    /**
     * Cada escritura del LATIDO (su respuesta, o «sin red» tras su gracia), con lo que dejó: una sola emisión por escritura,
     * así nunca se empareja un latido con el estado de otro (D13, Codex r3 #1), y se ve también un latido idéntico al
     * anterior, que no cambia [connectionState] (Codex r2). Con `escrituras = 0`, el `true/true` de arriba es el supuesto
     * del arranque, no evidencia de que el servidor conteste (Codex r1 #1). `setWifiSinSalida` no es del latido.
     */
    val latido: StateFlow<Latido> = _latido.asStateFlow()

    private fun publicarLatido() =
        _latido.update { Latido(escrituras = it.escrituras + 1, contesto = _connectionState.value.isFullyConnected) }

    /**
     * Update internet connectivity status
     */
    fun setInternetConnected(connected: Boolean) {
        val current = _connectionState.value
        if (current.hasInternet != connected) {
            Timber.i("🌐 [ConnectionState] Internet: $connected")
            _connectionState.value = current.copy(hasInternet = connected)
        }
        publicarLatido()
    }

    /**
     * Update server connectivity status
     */
    fun setServerConnected(connected: Boolean) {
        val current = _connectionState.value
        if (current.hasServer != connected) {
            Timber.i("🖥️ [ConnectionState] Server: $connected")
            _connectionState.value = current.copy(hasServer = connected)
        }
        publicarLatido()
    }

    /**
     * Update both states at once (with optional latency measurement).
     * Applies hysteresis for slow connection detection.
     */
    fun updateState(hasInternet: Boolean, hasServer: Boolean, latencyMs: Long? = null) {
        val now = System.currentTimeMillis()

        // Skip first measurement (cold TCP + TLS handshake is always slow)
        if (latencyMs != null) measurementCount++
        val isWarm = measurementCount > 1

        // Track slow detection with hysteresis (only after first measurement)
        val isMeasurementSlow = isWarm && latencyMs != null && latencyMs >= SLOW_THRESHOLD_MS
        if (isMeasurementSlow) {
            lastSlowDetectedAt = now
        }
        val inCooldown = (now - lastSlowDetectedAt) < SLOW_COOLDOWN_MS
        val effectiveSlow = isMeasurementSlow || (inCooldown && lastSlowDetectedAt > 0L)

        val newState = ConnectionState(
            hasInternet = hasInternet,
            hasServer = hasServer,
            latencyMs = latencyMs,
            isSlowConnection = effectiveSlow,
            // Lo publica WifiSinSalidaMonitor; un heartbeat no lo borra.
            wifiSinSalida = _connectionState.value.wifiSinSalida,
        )
        if (_connectionState.value != newState) {
            val latencyStr = if (latencyMs != null) ", latency=${latencyMs}ms" else ""
            val slowStr = if (effectiveSlow) " [SLOW]" else ""
            Timber.i("🔄 [ConnectionState] Updated: internet=$hasInternet, server=$hasServer$latencyStr$slowStr")
            _connectionState.value = newState

            // 🛡️ CRASHLYTICS KEYS (2026-04-09) — Network state at crash time.
            // Updated every time connection state changes so ANY crash (fatal or non-fatal)
            // automatically includes the exact network conditions. No more guessing from
            // WhatsApp screenshots — Crashlytics "Claves" tab shows these directly.
            try {
                FirebaseCrashlytics.getInstance().apply {
                    setCustomKey("network_internet", hasInternet)
                    setCustomKey("network_server", hasServer)
                    setCustomKey("network_slow", effectiveSlow)
                    if (latencyMs != null) setCustomKey("network_latency_ms", latencyMs)
                }
            } catch (_: Exception) { /* Firebase not initialized yet during early startup */ }
        }
        publicarLatido()
    }

    /** Lo publican [WifiSinSalidaMonitor] (DETECTADO / NO) y [ControlDeWifi] vía el VM (REINICIANDO). */
    fun setWifiSinSalida(estado: EstadoWifiSinSalida) {
        val current = _connectionState.value
        if (current.wifiSinSalida != estado) {
            Timber.i("📶 [ConnectionState] WiFi sin salida: $estado")
            _connectionState.value = current.copy(wifiSinSalida = estado)
        }
    }

    /**
     * Check if fully connected (has internet AND server)
     */
    fun isFullyConnected(): Boolean {
        val state = _connectionState.value
        return state.hasInternet && state.hasServer
    }

    /**
     * ¿Hay internet pero el SERVIDOR no contesta? Es la franja roja «Sin conexión al servidor» (2 latidos fallidos). Ahí una
     * petición al servidor sólo espera su plazo: el efectivo va directo a la cola (encargo 97042c). Sin internet NO cuenta:
     * esa petición falla al instante y conserva su camino de siempre.
     */
    fun servidorMudo(): Boolean {
        val state = _connectionState.value
        return state.hasInternet && !state.hasServer
    }

    /**
     * Check if device has internet connectivity (regardless of server reachability).
     * Used by flag-gated preflight that only requires processor connectivity, not our backend.
     */
    fun hasInternet(): Boolean = _connectionState.value.hasInternet

    /**
     * Reset to connected state (e.g., after successful reconnection)
     */
    fun resetToConnected() {
        lastSlowDetectedAt = 0L
        measurementCount = 0
        _connectionState.value = ConnectionState(hasInternet = true, hasServer = true, latencyMs = null)
        Timber.i("✅ [ConnectionState] Reset to fully connected")
    }
}

/**
 * Connection state data class
 *
 * [isSlowConnection] is computed by [ConnectionStateManager] with hysteresis,
 * not purely from a single [latencyMs] measurement.
 */
/** Una escritura del latido: cuántas van y si con ella quedó internet Y servidor (lo que el aviso rojo llama conectado). */
data class Latido(val escrituras: Long = 0L, val contesto: Boolean = false)

data class ConnectionState(
    val hasInternet: Boolean = true,
    val hasServer: Boolean = true,
    val latencyMs: Long? = null,
    val isSlowConnection: Boolean = false,
    val wifiSinSalida: EstadoWifiSinSalida = EstadoWifiSinSalida.NO,
) {
    val isFullyConnected: Boolean get() = hasInternet && hasServer
    /** hz:f0b1dac7:D1 (Codex r3 #3): internet, el SERVIDOR contesta y el Wi‑Fi no está «conectado sin salida». */
    val contestaElServidor: Boolean get() = isFullyConnected && wifiSinSalida == EstadoWifiSinSalida.NO
    val hasAnyIssue: Boolean get() = !hasInternet || !hasServer
}
