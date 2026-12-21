package com.jaac.avoqado_tpv.core.util

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connection Event Manager
 *
 * Singleton service for broadcasting connection restoration events.
 * Allows ViewModels to listen to connection changes without directly coupling them.
 *
 * **Architecture Pattern (Toast POS / Square POS):**
 * ```
 * ConnectionViewModel → detects reconnection → emits event via ConnectionEventManager
 * ShiftViewModel → listens to event → reloads shift data
 * HomeViewModel → listens to event → reloads config (future)
 * OrderViewModel → listens to event → reloads orders (future)
 * ```
 *
 * **Why not inject ViewModels?**
 * - Hilt prohibits injecting @HiltViewModel into other ViewModels
 * - ViewModels should not depend on each other
 * - Use singleton services for cross-ViewModel communication
 *
 * **Usage:**
 * ```kotlin
 * // In ConnectionViewModel (emitter):
 * connectionEventManager.emitConnectionRestored(
 *     attemptsBeforeReconnection = reconnectionAttempts
 * )
 *
 * // In ShiftViewModel (listener):
 * connectionEventManager.connectionRestoredEvents.collect { event ->
 *     loadCurrentShift() // Reload data
 * }
 * ```
 */
@Singleton
class ConnectionEventManager @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val colaDeVentas: com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository,
) {

    private val _connectionRestoredEvents = MutableSharedFlow<ConnectionRestoredEvent>(
        replay = 0,
        extraBufferCapacity = 10
    )

    /**
     * Connection Restored Events
     *
     * Emitted when backend connection is restored after being disconnected.
     * Multiple ViewModels can subscribe to this event.
     */
    val connectionRestoredEvents: SharedFlow<ConnectionRestoredEvent> = _connectionRestoredEvents.asSharedFlow()

    /**
     * Emit connection restored event
     *
     * Called by ConnectionViewModel when heartbeat succeeds after failures.
     */
    suspend fun emitConnectionRestored(
        attemptsBeforeReconnection: Int
    ) {
        // Encargo 29ef3d: la pasada de reconexión revive primero las ventas FAILED y después reclama la tanda.
        runCatching { PaymentSyncScheduler.alVolverElServidor(appContext) }
            .onFailure { timber.log.Timber.w(it, "Caja y registros conservan el respaldo periódico de sincronización.") }
        _connectionRestoredEvents.emit(
            ConnectionRestoredEvent(
                timestamp = java.time.Instant.now().toString(),
                attemptsBeforeReconnection = attemptsBeforeReconnection
            )
        )
    }

    /**
     * hz:1c2e2347:D6: el SERVIDOR contestó al aviso de conexión sin que hubiera una caída declarada. Si una subida de la cola falló
     * sin respuesta en un corte más corto que eso, otra pasada ([PaymentSyncScheduler.alResponderElServidor]).
     *
     * hz:ee73fffa:D1: y si hay una venta que ya puede subir (se cumplió su cita, se confirmó la apertura de su caja o nadie la tomó), la
     * pasada de ventas ([PaymentSyncScheduler.pedirPasadaDeVentas]).
     */
    suspend fun alResponderElServidor() {
        runCatching { PaymentSyncScheduler.alResponderElServidor(appContext) }
            .onFailure { timber.log.Timber.w(it, "Caja y registros conservan el respaldo periódico de sincronización.") }
        if (!colaDeVentas.hayVentasPorSubir()) return
        runCatching { PaymentSyncScheduler.pedirPasadaDeVentas(appContext) }
            .onFailure { timber.log.Timber.w(it, "No se pudo pedir la pasada de ventas; la pide el siguiente aviso o el periódico.") }
    }
}

/**
 * Connection Restored Event
 *
 * Emitted when backend connection is restored after being disconnected.
 * Triggers "reconciliation sync" pattern (Toast POS / Square POS).
 *
 * **What to sync:**
 * - Shift status (critical - drives "Sin turno activo" UI)
 * - Terminal config (merchant accounts, settings)
 * - Open orders (if any)
 * - Pending transactions (if any)
 *
 * @param timestamp ISO-8601 timestamp of reconnection
 * @param attemptsBeforeReconnection Number of failed attempts before success
 */
data class ConnectionRestoredEvent(
    val timestamp: String,
    val attemptsBeforeReconnection: Int
)
