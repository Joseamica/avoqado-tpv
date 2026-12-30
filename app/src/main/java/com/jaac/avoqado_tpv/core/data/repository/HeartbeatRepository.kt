package com.jaac.avoqado_tpv.core.data.repository

import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.dto.PendingCommandDto
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.AuthAttemptDto
import com.jaac.avoqado_tpv.core.data.network.dto.CommandAckRequestDto
import com.jaac.avoqado_tpv.core.data.network.dto.HeartbeatResponseDto
import com.jaac.avoqado_tpv.core.data.network.dto.toDto
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Heartbeat
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.cobropropio.LectorDelProceso
import com.jaac.avoqado_tpv.features.payment.data.local.AuthAttemptRecord
import com.jaac.avoqado_tpv.features.payment.data.local.AuthAttemptTelemetryStore
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateProvider
import com.jaac.avoqado_tpv.features.remote_command.data.model.CommandResult
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Wire-shape mapper — kept next to its only caller (sendHeartbeat) rather than in the
 *  DTO file, so `core.data.network.dto` doesn't take a dependency on `features.payment`. */
private fun AuthAttemptRecord.toDto(): AuthAttemptDto = AuthAttemptDto(
    code = code,
    durationMs = durationMs,
    rail = rail,
    timestamp = timestamp,
)

/**
 * Heartbeat Repository
 *
 * Handles sending device health metrics to the backend.
 * Follows offline-first pattern (Toast POS architecture).
 *
 * **Responsibilities:**
 * - Send heartbeat to backend API
 * - Handle network errors gracefully
 * - Return server status for synchronization
 *
 * **Phase 1:** Simple HTTP POST implementation
 * **Phase 2:** Add offline queue + batch sync (Future)
 *
 * **Usage:**
 * ```kotlin
 * val result = heartbeatRepository.sendHeartbeat(heartbeat)
 * when (result) {
 *     is Result.Success -> {
 *         Timber.d("Heartbeat sent: ${result.data.serverStatus}")
 *     }
 *     is Result.Error -> {
 *         Timber.w("Heartbeat failed: ${result.exception.message}")
 *         // WorkManager will retry automatically
 *     }
 * }
 * ```
 */
@Singleton
class HeartbeatRepository @Inject constructor(
    private val apiService: ApiService,
    private val secureStorage: SecureStorage,
    private val commandInbox: com.jaac.avoqado_tpv.features.remote_command.domain.CommandInbox,
    // 📊 Task 6 — local batch of card-authorization-attempt telemetry, attached below
    // ONLY when no charge is in flight. Never its own network call — purely additive
    // to the heartbeat this repository already sends.
    private val authAttemptTelemetryStore: AuthAttemptTelemetryStore,
    // 🔒 Same "is a charge in progress?" signal both payment rails already publish
    // (PaymentStateHolder, via this interface) — reused here rather than inventing a
    // second one. See PaymentStateProvider's KDoc.
    private val paymentStateProvider: PaymentStateProvider,
    // hz:41d22374:D2 · B: Provider, para no atar la creación del latido a la de la sesión.
    private val authRepository: javax.inject.Provider<com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository>,
    private val lectorDelProceso: LectorDelProceso,
    // hz:77a30fe8:D2: Provider por lo mismo; sólo se pide al volver a operar.
    private val socketManager: javax.inject.Provider<com.jaac.avoqado_tpv.core.data.realtime.SocketManager>,
) {
    /** hz:41d22374:D2 · B: bajar el ticket nunca hace esperar al latido (la sonda tiene 8 s y marcaría «sin servidor»). */
    private val alcanceDelTicket = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)


    /**
     * Send heartbeat to backend
     *
     * **Network Failure Handling:**
     * - Returns Result.Error on network failures
     * - WorkManager handles exponential backoff retry
     * - Terminal continues to function offline
     *
     * **Success Response:**
     * - Backend confirms heartbeat received
     * - Returns server's view of terminal status
     * - Can detect status mismatches (e.g., server set to MAINTENANCE)
     *
     * @param heartbeat Domain model with health metrics
     * @return Result with server response or error
     */
    private val commandSessionId = java.util.UUID.randomUUID().toString()

    /**
     * hz:f41aa8e2:D2: con [resumeMigration] el SERVIDOR repite el permiso de un traslado que ya movió la terminal y cuya respuesta se perdió. Lo pide sólo
     * quien no guarda nada: el borrado que sigue no puede llevarse una venta sin subir. Las versiones anteriores no lo mandan y reciben lo de siempre.
     */
    suspend fun permitCommand(commandId: String, terminalId: String, resumeMigration: Boolean): Result<Boolean> = try {
        val body = mapOf("commandId" to commandId, "terminalId" to terminalId, "sessionId" to commandSessionId)
        val response = apiService.permitCommand(if (resumeMigration) body + ("resumeMigration" to "true") else body)
        when {
            response.isSuccessful -> Result.Success(response.body()?.permitted == true)
            response.code() in listOf(403, 404, 409) -> Result.Success(false)
            else -> Result.Error(ApiException.HttpError(response.code(), "No se pudo autorizar el comando"))
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Result.Error(ApiException.NetworkError(e))
    }

    @Volatile private var llaveDeOrdenesReparada = false

    /** Da de alta la llave con la sesión del cajero y regresa el código de la respuesta. */
    private suspend fun darDeAltaLaLlaveDeOrdenes(terminalId: String): Int {
        val alta = apiService.provisionCommandCredential(mapOf("terminalId" to terminalId))
        alta.body()?.commandToken?.let {
            secureStorage.putStringDurably("tpv_command_token", it)
            secureStorage.putStringDurably("tpv_command_enrolled", "true")
        }
        return alta.code()
    }

    // Event-triggered only: safe foreground, network recovery or socket notification.
    suspend fun commandsReady(terminalId: String): Result<List<PendingCommandDto>> = try {
        if (secureStorage.getString("tpv_command_enrolled") != "true" && secureStorage.getToken() != null) {
            if (secureStorage.getString("tpv_command_token") == null) {
                val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                secureStorage.putStringDurably("tpv_command_token", bytes.joinToString("") { "%02x".format(it) })
            }
            darDeAltaLaLlaveDeOrdenes(terminalId)
        }
        var response = apiService.commandsReady(mapOf("terminalId" to terminalId, "sessionId" to commandSessionId))
        // 401 = la llave de órdenes no coincide con el servidor (base restaurada, otra app en la terminal). Con la sesión del cajero se da
        // de alta otra vez. El servidor la da o la niega una sola vez por proceso: el latido llama esto seguido y, si no se arregla, se
        // calla hasta el siguiente arranque. Sin respuesta, un 5xx o una sesión vencida no gastan el intento.
        if (response.code() == 401 && !llaveDeOrdenesReparada && secureStorage.getToken() != null) {
            val alta = darDeAltaLaLlaveDeOrdenes(terminalId)
            if (alta in 200..299 || alta == 403) llaveDeOrdenesReparada = true
            if (alta in 200..299) response = apiService.commandsReady(mapOf("terminalId" to terminalId, "sessionId" to commandSessionId))
        }
        if (response.isSuccessful && response.body() != null) Result.Success(response.body()!!.pendingCommands)
        else Result.Error(ApiException.HttpError(response.code(), "No se pudieron recuperar los comandos"))
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Result.Error(ApiException.NetworkError(e))
    }

    /**
     * hz:41d22374:D2 · A (founder, 9-dic): al terminar cada vuelta del latido, salga bien o mal (Codex r14 #1: con el latido
     * rechazado y el resto del SERVIDOR bien, el ticket se quedaba viejo todo el turno), se le avisa a la sesión, que vuelve a
     * bajar el ticket (texto del pie, régimen…) aparte y a lo más cada 2 min 30 s. DESPUÉS del POST, no a la vez (Codex r15 #2:
     * no le quita otro lugar de la red a un cobro). El latido no lo espera ni se cae por él.
     */
    suspend fun sendHeartbeat(heartbeat: Heartbeat): Result<HeartbeatResponseDto> = enviarLatido(heartbeat).also {
        alcanceDelTicket.launch {
            try {
                authRepository.get().alLatido()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.w(e, "⚠️ [Heartbeat] No se pudo volver a bajar el ticket del negocio")
            }
        }
    }

    /**
     * hz:77a30fe8:D2: apaga o prende los cobros según lo que dijo el SERVIDOR de la sucursal de ESTA terminal. Sin el dato (SERVIDOR anterior) o
     * con el de otra sucursal no cambia nada. Al volver a operar reconecta el canal en vivo: suspendida, el SERVIDOR le negó la entrada y
     * Socket.IO no reintenta un rechazo. Nunca tumba el latido.
     */
    private fun aplicarEstadoDeLaSucursal(venue: com.jaac.avoqado_tpv.core.data.network.dto.VenueDelLatidoDto?) {
        val opera = venue?.operational ?: return
        try {
            if (venue.id == null || venue.id != secureStorage.getVenueId()) return
            val estabaSuspendida = secureStorage.sucursalSuspendida()
            secureStorage.guardarSucursalSuspendida(if (opera) null else venue.id)
            if (opera && estabaSuspendida) socketManager.get().let { if (!it.isCurrentlyConnected()) it.reconnectWithFreshToken() }
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Heartbeat] No se pudo aplicar el estado de la sucursal")
        }
    }

    private suspend fun enviarLatido(heartbeat: Heartbeat): Result<HeartbeatResponseDto> {
        return try {
            Timber.d("📡 Sending heartbeat for terminal ${heartbeat.terminalId}")

            // 📊 Task 6 — attach the locally-batched auth-attempt telemetry, if any.
            // batchForHeartbeat already enforces "never while a charge is active" AND
            // "never an empty list" (null either way) — this call is the ONLY place
            // that invariant is read, so a heartbeat that fires mid-charge goes out
            // with authAttempts = null, same as if the buffer were empty.
            val telemetryBatch = authAttemptTelemetryStore.batchForHeartbeat(
                chargeInProgress = paymentStateProvider.isCharging()
            )
            val latido = heartbeat.toDto()
            val request = latido.copy(
                systemInfo = latido.systemInfo?.copy(lectorDeTarjetas = lectorDelProceso.dueno.name.takeIf { BuildConfig.ENABLE_PAX_SDK }),
                authAttempts = telemetryBatch?.map { it.toDto() }
            )
            val response = apiService.sendHeartbeat(request)

            if (response.isSuccessful && response.body() != null) {
                val responseBody = response.body()!!
                Timber.d("✅ Heartbeat accepted. Server status: ${responseBody.serverStatus}")

                // 🔍 DEBUG: Log raw response body to see what backend actually sent
                // Note: response.raw() gives us the Request/Response info, not the body
                Timber.d("📥 Raw response info: ${response.raw()}")
                Timber.d("📥 Response headers: ${response.headers()}")

                // 🔍 DEBUG: Log what Gson actually deserialized for pendingCommands
                Timber.d("📥 Heartbeat response - success: ${responseBody.success}")
                Timber.d("📥 Heartbeat response - message: ${responseBody.message}")
                Timber.d("📥 Heartbeat response - serverStatus: ${responseBody.serverStatus}")
                Timber.d("📥 Heartbeat response - timestamp: ${responseBody.timestamp}")
                Timber.d("📥 Heartbeat response - pendingCommands: ${responseBody.pendingCommands}")
                Timber.d("📥 Heartbeat response - pendingCommands size: ${responseBody.pendingCommands?.size ?: 0}")
                if (!responseBody.pendingCommands.isNullOrEmpty()) {
                    responseBody.pendingCommands.forEachIndexed { index, cmd ->
                        Timber.d("📥 Command[$index]: type=${cmd.type}, id=${cmd.commandId}, priority=${cmd.priority}")
                    }
                }

                aplicarEstadoDeLaSucursal(responseBody.venue)

                Result.Success(responseBody)
            } else {
                // Read error body for detailed error message (e.g., "Terminal not found")
                val errorBody = try {
                    response.errorBody()?.string() ?: response.message()
                } catch (e: Exception) {
                    response.message()
                }
                Timber.w("⚠️ Heartbeat rejected: HTTP ${response.code()} - $errorBody")
                Result.Error(ApiException.HttpError(response.code(), errorBody))
            }
        } catch (e: Exception) {
            // Network errors, JSON parsing errors, etc.
            Timber.w(e, "❌ Heartbeat failed")
            Result.Error(ApiException.NetworkError(e))
        }
    }

    /**
     * Build heartbeat from current device state
     *
     * **Design Pattern:** Factory method in repository
     * - Keeps domain logic separate from data layer
     * - Worker just calls this method, doesn't need to know how to build heartbeat
     */
    // Note: This will be moved to HeartbeatWorker for cleaner separation

    /**
     * Send command acknowledgment to backend
     *
     * **Square Terminal API Pattern:**
     * Commands are received via heartbeat response (polling).
     * After executing a command, terminal sends ACK via HTTP (not socket).
     *
     * **Why HTTP instead of Socket?**
     * - Works even when socket is not connected (login screen)
     * - More reliable delivery (HTTP retry vs socket fire-and-forget)
     * - Follows proven Square/Toast enterprise patterns
     *
     * **Security: Terminal Ownership Validation**
     * The terminalId is required so backend can verify that the terminal
     * sending the ACK is the one that owns the command.
     *
     * @param commandId The command ID to acknowledge
     * @param terminalId The terminal's serial number (for security validation)
     * @param result The execution result from CommandExecutor
     * @return Result indicating success or error
     */
    suspend fun sendCommandAck(commandId: String, terminalId: String, result: CommandResult): Result<Unit> {
        if (result.status == com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandResultStatus.DEFERRED)
            return Result.Error(ApiException.HttpError(425, result.message ?: "Comando pendiente"))
        return try {
            Timber.d("📤 Sending command ACK: $commandId → ${result.status.name} (terminal: $terminalId)")

            val request = CommandAckRequestDto(
                commandId = commandId,
                terminalId = terminalId,
                resultStatus = result.status.name,
                resultMessage = result.message,
                resultPayload = result.data
            )

            val response = apiService.sendCommandAck(request)
            if (response.isSuccessful) commandInbox.acknowledge(commandId)

            if (response.isSuccessful) {
                Timber.d("✅ Command ACK accepted for: $commandId")
                Result.Success(Unit)
            } else {
                val errorBody = try {
                    response.errorBody()?.string() ?: response.message()
                } catch (e: Exception) {
                    response.message()
                }
                Timber.w("⚠️ Command ACK rejected: HTTP ${response.code()} - $errorBody")
                Result.Error(ApiException.HttpError(response.code(), errorBody))
            }
        } catch (e: Exception) {
            Timber.w(e, "❌ Command ACK failed for: $commandId")
            Result.Error(ApiException.NetworkError(e))
        }
    }
}
