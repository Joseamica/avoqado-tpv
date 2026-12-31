package com.jaac.avoqado_tpv.core.data.realtime

import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.observability.CrashlyticsContext
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import dagger.Lazy
import io.socket.client.IO
import io.socket.client.Socket
import com.jaac.avoqado_tpv.core.remotepayment.DecisionDelVinculo
import io.socket.client.Ack
import io.socket.emitter.Emitter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCoordinator
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentInbox
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentReceiveDecision

/**
 * SocketManager - Centralized Socket.IO client management
 *
 * Pattern: Singleton instance managed by Hilt
 * Architecture: Clean Architecture - Data Layer (external communication)
 *
 * Responsibilities:
 * - Socket connection lifecycle (connect, disconnect, reconnect)
 * - JWT authentication (4 sources: auth object, query param, header, cookie)
 * - Room management (venue, table, order rooms)
 * - Event parsing (JSON → SocketEvent sealed class)
 * - Connection state monitoring
 * - Error handling & logging
 *
 * Based on: avoqado-server Socket.IO implementation
 * @see avoqado-server/src/communication/sockets/
 *
 * Usage (in ViewModel):
 * ```kotlin
 * viewModelScope.launch {
 *     socketManager.events.collect { event ->
 *         when (event) {
 *             is SocketEvent.PaymentCompleted -> handlePaymentComplete(event)
 *             is SocketEvent.SystemAlert -> showAlert(event)
 *             else -> {}
 *         }
 *     }
 * }
 * ```
 */
@Singleton
class SocketManager @Inject constructor(
    private val secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
    /**
     * Lazy<AuthRepository> to break the Hilt dependency cycle:
     *   AuthRepository → ApiService → OkHttpClient → TokenAuthenticator → AuthRepository
     * SocketManager doesn't sit in that cycle, but AuthRepository.refreshAccessToken()
     * uses ApiService which uses the same OkHttpClient — Lazy<> defers resolution.
     */
    private val authRepositoryLazy: Lazy<AuthRepository>,
    /**
     * Used to emit SessionEvent.Expired when the refresh-token itself is rejected
     * (HTTP 401/403 on /auth/refresh) — only path that should NOT keep retrying.
     */
    private val sessionManager: SessionManager,
    private val remotePaymentInbox: RemotePaymentInbox,
    private val remotePaymentCoordinator: RemotePaymentCoordinator,
    /** Checkpoint 2 · N2: el aviso S5 se aplica DURABLE en la libreta (libreta + bandeja en una transacción) antes de la pantalla. */
    private val paymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger,
    /** Task 16 (C15): la evidencia del aviso S5 va a la tabla donde vive el folio (`intentos` o `payment_attempts`). */
    /** Sin valor por omisión a propósito: un armado que no la pase (como `SocketModule`) no compila. */
    private val evidenciaEnElFolio: com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio,
) {

    // ========================================
    // Properties
    // ========================================

    private var socket: Socket? = null
    private var currentUrl: String? = null
    private var currentToken: String? = null

    private var currentTerminalId: String? = null

    /**
     * Tracks consecutive socket auth failures. Drives the exponential backoff
     * for reconnect attempts. Reset to 0 on successful connection (see [onConnect]).
     *
     * Unlike the previous design, there is NO maximum — the socket NEVER permanently
     * gives up. The previous "MAX_AUTH_RETRIES = 3 → quit until app restart" left
     * Doña Simona-style terminals dead for hours after a transient JWT expiry,
     * confirmed in `TerminalHealth` via 18-76 minute heartbeat gaps.
     */
    @Volatile private var authRetryCount = 0

    /**
     * Guards against multiple simultaneous HTTP refresh attempts when several
     * connect_error events fire in quick succession (Socket.IO emits one per
     * websocket and per polling fallback). Without this guard we'd burn 5+
     * concurrent /auth/refresh calls per outage, last-write-wins on the saved token.
     */
    private val refreshInProgress = AtomicBoolean(false)

    /**
     * Coroutine scope for socket-side auth refresh + reconnect orchestration.
     * Replaces the previous android.os.Handler approach so we can use
     * suspend functions (withTimeout, delay) and rely on structured cancellation.
     * SupervisorJob so a single failed refresh doesn't tear down sibling jobs.
     */
    private val socketScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Currently scheduled refresh+reconnect coroutine. Cancellable on disconnect/connect. */
    @Volatile private var pendingReconnectJob: Job? = null

    /**
     * Rate-limit Crashlytics non-fatals — one event per outage incident, not per
     * retry attempt. Reset on successful connection so the next true outage
     * is reported again.
     */
    @Volatile private var lastSocketAuthNonFatalAt: Long = 0L

    companion object {
        /** Base delay for exponential backoff (1st retry waits ~2s before reconnect) */
        private const val SOCKET_AUTH_BACKOFF_BASE_MS = 2_000L
        /** Cap on exponential backoff so we keep trying every 5 min during long outages */
        private const val SOCKET_AUTH_BACKOFF_MAX_MS = 300_000L
        /** HTTP refresh hard cap so a hung TCP can't block reconnect forever */
        private const val SOCKET_REFRESH_TIMEOUT_MS = 8_000L
        /** Min retries before we start emitting Crashlytics non-fatals */
        private const val SOCKET_AUTH_NONFATAL_MIN_RETRIES = 3
        /** Cooldown between non-fatals during one extended outage */
        private const val SOCKET_AUTH_NONFATAL_COOLDOWN_MS = 5 * 60_000L
        /** S1 (N1): el cliente espera al POS hasta 330 s; estos 4 s sólo se pagan si el servidor no contesta el vínculo. */
        const val ATTEMPT_LINK_ACK_TIMEOUT_MS = 4_000L
    }

    /**
     * Shared Flow for all Socket.IO events
     * Replay = 1: New subscribers get the last emitted event
     * BufferOverflow.DROP_OLDEST: Prevent memory leaks from buffering too many events
     */
    private val _events = MutableSharedFlow<SocketEvent>(
        replay = 1,
        extraBufferCapacity = 10,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<SocketEvent> = _events.asSharedFlow()

    /**
     * Connection state
     */
    private val _isConnected = MutableSharedFlow<Boolean>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val isConnected: SharedFlow<Boolean> = _isConnected.asSharedFlow()

    // ========================================
    // Connection Management
    // ========================================

    /**
     * Connect to Socket.IO server with JWT authentication
     *
     * @param url Server URL (e.g., "https://api.avoqado.io" or dev URL)
     * @param token JWT access token from login
     * @param reconnection Enable automatic reconnection (default: true)
     * @param reconnectionAttempts Max reconnection attempts (default: unlimited for 3G resilience)
     */
    fun connect(
        url: String,
        token: String,
        terminalId: String? = null,
        reconnection: Boolean = true,
        reconnectionAttempts: Int = Int.MAX_VALUE
    ) {
        try {
            // Cancel any pending auth reconnect from a previous socket
            cancelPendingReconnect()

            // Disconnect existing socket if any
            disconnect()

            // Store for reconnection
            currentUrl = url
            currentToken = token
            currentTerminalId = terminalId

            // Socket.IO connection options
            val options = IO.Options().apply {
                // Authentication - Server checks 4 sources (auth, query, header, cookie)
                // We use auth object (most reliable for mobile)
                auth = buildMap {
                    put("token", token)
                    if (terminalId != null) put("terminalId", terminalId)
                    // Capability gate para que el backend sólo reentregue a APKs con
                    // inbox durable; una APK vieja no puede deduplicar con seguridad.
                    put("terminalPaymentAckVersion", "1")
                    // v2 = acepta el cancel del POS DESPUÉS de reclamar (CAS con la libreta + cerca, C.5).
                    put("terminalPaymentCancelDispositionVersion", "2")
                    // v1 = responde `terminal:payment_probe` desde la bandeja durable, sin entregar.
                    put("terminalPaymentProbeVersion", "1")
                    // v1 = la sonda y la disposición del cancel traen `executionAlive`/`closedForExecution` (B3, 22-oct):
                    // sin esta capacidad el servidor no los toma como evidencia de que la ejecución cesó.
                    put("terminalPaymentExecutionVersion", "1")
                }

                // Transports: WebSocket preferred, fallback to polling
                transports = arrayOf("websocket", "polling")

                // Reconnection settings
                this.reconnection = reconnection
                this.reconnectionAttempts = reconnectionAttempts
                reconnectionDelay = 1000 // 1 second
                reconnectionDelayMax = 30000 // 30 seconds max (slow 3G needs longer backoff)
                randomizationFactor = 0.5 // Add jitter to prevent thundering herd

                // Timeouts
                timeout = 30000 // 30 seconds connection timeout (3G WebSocket upgrade can be slow)

                // Force new connection (don't reuse existing)
                forceNew = true
            }

            // Create socket
            socket = IO.socket(URI(url), options).apply {
                // Attach event listeners
                setupEventListeners()

                // Connect
                connect()
            }

            Timber.d("✅ Socket.IO connecting to $url")

        } catch (e: URISyntaxException) {
            Timber.e(e, "❌ Invalid Socket.IO URL: $url")
            _events.tryEmit(SocketEvent.ConnectionError("Invalid server URL", e))
        } catch (e: Exception) {
            Timber.e(e, "❌ Socket.IO connection error")
            _events.tryEmit(SocketEvent.ConnectionError("Connection failed", e))
        }
    }

    /**
     * Disconnect from server
     */
    fun disconnect() {
        cancelPendingReconnect()
        socket?.apply {
            // Remove all listeners before disconnecting
            off()
            disconnect()
        }
        socket = null
        currentUrl = null
        currentToken = null
        _isConnected.tryEmit(false)
        Timber.d("🔌 Socket.IO disconnected")
    }

    /** Cancel any scheduled auth reconnect */
    private fun cancelPendingReconnect() {
        pendingReconnectJob?.let {
            it.cancel()
            Timber.d("🔄 [Socket.IO] Cancelled pending auth reconnect")
        }
        pendingReconnectJob = null
    }

    /**
     * Calculates exponential backoff with jitter for the auth retry path.
     * Sequence (no jitter): 2s, 4s, 8s, 16s, 32s, 64s, 128s, 256s, 300s (cap), 300s, ...
     * With ±25% jitter to avoid thundering-herd when many terminals reconnect
     * after the same outage (a real risk in Doña Simona-style multi-TPV venues).
     */
    private fun calculateAuthBackoffMs(attempt: Int): Long {
        val exp = (SOCKET_AUTH_BACKOFF_BASE_MS shl minOf(attempt - 1, 8))
            .coerceIn(SOCKET_AUTH_BACKOFF_BASE_MS, SOCKET_AUTH_BACKOFF_MAX_MS)
        val jitterRange = (exp * 0.25).toLong()
        val jitter = if (jitterRange > 0) Random.nextLong(-jitterRange, jitterRange + 1) else 0L
        return (exp + jitter).coerceAtLeast(SOCKET_AUTH_BACKOFF_BASE_MS)
    }

    private fun maybeRecordSocketAuthFailure(
        originalError: String,
        refreshOutcome: String,
    ) {
        if (authRetryCount < SOCKET_AUTH_NONFATAL_MIN_RETRIES) return

        val now = System.currentTimeMillis()
        if (now - lastSocketAuthNonFatalAt <= SOCKET_AUTH_NONFATAL_COOLDOWN_MS) return

        CrashlyticsContext.recordSocketAuthFailure(
            retryCount = authRetryCount,
            lastError = originalError,
            refreshOutcome = refreshOutcome,
        )
        lastSocketAuthNonFatalAt = now
    }

    /**
     * Reconnect using stored credentials
     */
    fun reconnect() {
        val url = currentUrl
        val token = currentToken

        if (url != null && token != null) {
            Timber.d("🔄 Socket.IO reconnecting...")
            connect(url, token, currentTerminalId)
        } else {
            Timber.w("⚠️ Cannot reconnect: No stored credentials")
        }
    }

    /**
     * Reconnect using fresh token from SecureStorage (source of truth)
     *
     * Called when TokenAuthenticator refreshes the JWT. The in-memory `currentToken`
     * may be stale (expired), so we read the fresh token directly from SecureStorage.
     * This breaks the infinite reconnection loop caused by Socket.IO auto-reconnect
     * using the expired in-memory token.
     */
    fun reconnectWithFreshToken() {
        val url = currentUrl
        val freshToken = secureStorage.getToken()

        if (url != null && freshToken != null) {
            Timber.d("🔄 [Socket.IO] Reconnecting with fresh token from SecureStorage")
            connect(url, freshToken, currentTerminalId)
        } else {
            Timber.w("⚠️ [Socket.IO] Cannot reconnect with fresh token: url=$url, hasToken=${freshToken != null}")
        }
    }

    /**
     * Check if socket is connected (synchronous snapshot).
     *
     * Renamed from `isConnected()` to disambiguate from the [isConnected] SharedFlow
     * property — the JVM bytecode clash (getter `getIsConnected()` + method
     * `isConnected()`) confused MockK during testing.
     */
    fun isCurrentlyConnected(): Boolean {
        return socket?.connected() == true
    }

    // ========================================
    // Room Management
    // ========================================

    /**
     * Join venue room (automatic on authentication, but can be called manually)
     *
     * Pattern: Server auto-joins venue room on authentication
     * This method is for explicit joining after connection
     */
    fun joinVenueRoom(venueId: String) {
        socket?.emit("join_room", JSONObject().apply {
            put("roomType", "venue")
            put("venueId", venueId)
        })
        Timber.d("📡 Joining venue room: venue_$venueId")
    }

    /**
     * Join table room
     */
    fun joinTableRoom(venueId: String, tableId: String) {
        socket?.emit("join_room", JSONObject().apply {
            put("roomType", "table")
            put("venueId", venueId)
            put("tableId", tableId)
        })
        Timber.d("📡 Joining table room: venue_${venueId}_table_${tableId}")
    }

    /**
     * Join order room
     */
    fun joinOrderRoom(venueId: String, orderId: String) {
        socket?.emit("join_room", JSONObject().apply {
            put("roomType", "order")
            put("venueId", venueId)
            put("orderId", orderId)
        })
        Timber.d("📡 Joining order room: venue_${venueId}_order_${orderId}")
    }

    /**
     * Leave room
     */
    fun leaveRoom(roomType: String, venueId: String, tableId: String? = null, orderId: String? = null) {
        socket?.emit("leave_room", JSONObject().apply {
            put("roomType", roomType)
            put("venueId", venueId)
            tableId?.let { put("tableId", it) }
            orderId?.let { put("orderId", it) }
        })
        Timber.d("📡 Leaving $roomType room")
    }

    // ========================================
    // Event Listeners Setup
    // ========================================

    private fun Socket.setupEventListeners() {
        // ========================================
        // Connection Lifecycle Events
        // ========================================

        on(Socket.EVENT_CONNECT, onConnect)
        on(Socket.EVENT_DISCONNECT, onDisconnect)
        on(Socket.EVENT_CONNECT_ERROR, onConnectError)
        // Note: EVENT_CONNECT_TIMEOUT and EVENT_ERROR don't exist in Socket.io 2.1.x
        // Connection errors are handled by EVENT_CONNECT_ERROR

        // ========================================
        // Authentication Events
        // ========================================

        on("authentication_success", onAuthSuccess)
        on("authentication_error", onAuthError)

        // ========================================
        // Room Events
        // ========================================

        on("room_joined", onRoomJoined)
        on("room_left", onRoomLeft)

        // ========================================
        // Payment Events (CRITICAL for TPV)
        // ========================================

        on("payment_initiated", onPaymentInitiated)
        on("payment_processing", onPaymentProcessing)
        on("payment_completed", onPaymentCompleted)
        on("payment_failed", onPaymentFailed)

        // ========================================
        // Crypto Payment Events (B4Bit Integration)
        // ========================================

        on("crypto:payment_confirmed", onCryptoPaymentConfirmed)
        on("crypto:payment_failed", onCryptoPaymentFailed)

        // ========================================
        // Order Events
        // ========================================

        on("order_created", onOrderCreated)
        on("order_updated", onOrderUpdated)
        on("order_status_changed", onOrderStatusChanged)
        on("order_deleted", onOrderDeleted)

        // ========================================
        // System Events
        // ========================================

        on("system_alert", onSystemAlert)
        on("venue_update", onVenueUpdate)
        on("table_status_change", onTableStatusChange)
        on("floor_plan_updated", onFloorPlanUpdated) // hz:518a5782:D7: el DUEÑO guardó el plano en el panel

        // ========================================
        // Notification Events
        // ========================================

        on("notification_new", onNotificationNew)
        on("notification_read", onNotificationRead)
        on("notification_deleted", onNotificationDeleted)
        on("notification_count_updated", onNotificationCountUpdated)

        // ========================================
        // TPV Admin Commands (Enterprise Command System)
        // ========================================

        on("tpv_command", onTPVCommand)
        on("tpv_command_cancelled", onTPVCommandCancelled)
        on("tpv_command_response", onTPVCommandResponse)
        on("tpv_status_update", onTPVStatusUpdate)

        // ========================================
        // Inventory Events (NEW)
        // ========================================

        on("inventory_low_stock", onInventoryLowStock)
        on("inventory_out_of_stock", onInventoryOutOfStock)
        on("inventory_updated", onInventoryUpdated)

        // ========================================
        // Menu & Product Events (NEW)
        // ========================================

        on("menu_updated", onMenuUpdated)
        on("menu_item_created", onMenuItemCreated)
        on("menu_item_updated", onMenuItemUpdated)
        on("menu_item_deleted", onMenuItemDeleted)
        on("menu_item_availability_changed", onMenuItemAvailabilityChanged)
        on("product_price_changed", onProductPriceChanged)
        on("menu_category_updated", onMenuCategoryUpdated)
        on("menu_category_deleted", onMenuCategoryDeleted)

        // ========================================
        // Terminal Payment Request (iOS → Backend → TPV)
        // ========================================

        on("terminal:payment_request", onTerminalPaymentRequest)
        on("terminal:payment_cancel", onTerminalPaymentCancel)
        on("terminal:payment_probe", onTerminalPaymentProbe)
        on("terminal:payment_confirmed", onTerminalPaymentConfirmed) // S5 (checkpoint 2 · N2)
        on("terminal:print_receipt_request", onTerminalReceiptPrintRequest)
        on("terminal:refund_request", onTerminalRefundRequest)

        // ========================================
        // Hardware Events (NEW)
        // ========================================

        on("printer_status", onPrinterStatus)
        on("card_reader_status", onCardReaderStatus)
        on("peripheral_error", onPeripheralError)

        // ========================================
        // TPV Messages (Dashboard → Terminal)
        // ========================================

        on("tpv_message", onTpvMessage)
        on("tpv_message_cancelled", onTpvMessageCancelled)

        // ========================================
        // SIM Custody (PlayTelecom chain-of-custody, plan §1.8)
        // ========================================

        on("sim-custody.assigned-to-promoter", onSimCustodyAssignedToPromoter)
        on("sim-custody.recollected-from-promoter", onSimCustodyRecollectedFromPromoter)

        // ========================================
        // Sale Verification Review (PlayTelecom / Walmart documentation flow)
        // ========================================

        on("sale-verification.reviewed", onSaleVerificationReviewed)

        // ========================================
        // Error Events
        // ========================================

        on("error", onSocketError)
        on("rate_limit_exceeded", onRateLimitExceeded)
    }

    // ========================================
    // Event Handlers - Connection
    // ========================================

    private val onConnect = Emitter.Listener {
        Timber.d("✅ Socket.IO connected: ${socket?.id()}")
        // 🛡️ Reset ALL backoff/retry state on successful connection. Without this,
        // a previous outage's retry count would persist into the next outage and
        // cause unnecessarily long initial backoffs.
        authRetryCount = 0
        lastSocketAuthNonFatalAt = 0L
        // 🛡️ Cancel any pending refresh job — if onConnect fired we don't need it
        cancelPendingReconnect()
        refreshInProgress.set(false)
        _isConnected.tryEmit(true)
        _events.tryEmit(SocketEvent.Connected)
        CrashlyticsContext.logNetworkBreadcrumb("socket connected (id=${socket?.id()})")
    }

    /** null sin conexión, y otro distinto en cada reconexión: dos lecturas iguales = no hubo corte en medio (hz:29b088b2:D1). */
    fun idDeConexion(): String? = socket?.id()

    private val onDisconnect = Emitter.Listener { args ->
        val reason = args.getOrNull(0)?.toString() ?: "unknown"
        Timber.w("⚠️ Socket.IO disconnected: $reason")
        _isConnected.tryEmit(false)
        _events.tryEmit(SocketEvent.Disconnected)
    }

    private val onConnectError = Emitter.Listener { args ->
        val error = args.getOrNull(0)
        val errorMsg = error?.toString() ?: ""
        _isConnected.tryEmit(false)
        _events.tryEmit(SocketEvent.ConnectionError("Connection error: $errorMsg"))

        // 🛡️ Detect auth errors via the same string patterns Socket.IO server uses.
        // Server emits these from middleware (see avoqado-server/src/communication/sockets/auth.middleware.ts)
        val isAuthError = errorMsg.contains("token", ignoreCase = true) ||
            errorMsg.contains("expired", ignoreCase = true) ||
            errorMsg.contains("authentication", ignoreCase = true) ||
            errorMsg.contains("unauthorized", ignoreCase = true)

        if (!isAuthError) {
            Timber.e("❌ Socket.IO connect error: $errorMsg")
            return@Listener
        }

        // 🛡️ Race guard: when polling+websocket transports both fail, Socket.IO
        // can fire connect_error twice in <100ms. AtomicBoolean ensures only ONE
        // refresh + reconnect attempt is launched per outage.
        if (!refreshInProgress.compareAndSet(false, true)) {
            Timber.d("🔄 [Socket.IO] Refresh+reconnect already in progress, ignoring duplicate connect_error")
            return@Listener
        }

        authRetryCount++
        Timber.w("🔄 [Socket.IO] Auth error #$authRetryCount detected: $errorMsg")
        CrashlyticsContext.logNetworkBreadcrumb(
            "socket auth_error #$authRetryCount: ${errorMsg.take(160)}"
        )

        // Stop Socket.IO's built-in auto-reconnect (it would use the stale token).
        // We control the reconnect explicitly below after a successful HTTP refresh.
        socket?.off()
        socket?.disconnect()

        cancelPendingReconnect()
        pendingReconnectJob = socketScope.launch {
            try {
                handleSocketAuthRefresh(errorMsg)
            } finally {
                refreshInProgress.set(false)
            }
        }
    }

    /**
     * Socket auth refresh + reconnect orchestrator.
     *
     * Flow:
     *   1. Snapshot current token to detect "refresh returned same token" (no-op refresh).
     *   2. Trigger explicit HTTP `authRepository.refreshAccessToken()` with 8s timeout.
     *   3. Decide outcome:
     *      - Dead session (`ApiException.sesionMuertaAlRenovar`: 401/403 from /auth/refresh, or no
     *        refresh token / venue on the device) → emit SessionEvent.Expired and STOP retrying.
     *        User must re-login.
     *      - Same token/network/timeout → backoff, then retry HTTP refresh.
     *      - Success with new token → reconnect socket after jittered backoff.
     *   4. [reconnectWithFreshToken] only runs once SecureStorage holds a token
     *      different from the JWT the server already rejected. Server auto-joins
     *      venue room on auth.
     *
     * No "give up forever" path — see SOCKET_AUTH_BACKOFF_MAX_MS = 5min cap.
     * The only stop condition is permanent auth failure (refresh token rejected).
     */
    private suspend fun handleSocketAuthRefresh(originalError: String) {
        val tokenBefore = secureStorage.getToken()
        var refreshOutcome = "skipped"
        var sessionEnded = false

        try {
            while (true) {
                val refreshResult: Result<*> = try {
                    withTimeout(SOCKET_REFRESH_TIMEOUT_MS) {
                        authRepositoryLazy.get().refreshAccessToken()
                    }
                } catch (e: TimeoutCancellationException) {
                    refreshOutcome = "timeout"
                    Timber.w("⏱️ [Socket.IO] Refresh timed out after ${SOCKET_REFRESH_TIMEOUT_MS}ms")
                    CrashlyticsContext.logNetworkBreadcrumb("socket refresh: timeout")
                    Result.Error(ApiException.NetworkError(e))
                } catch (e: Exception) {
                    refreshOutcome = "exception"
                    Timber.w(e, "⚠️ [Socket.IO] Refresh threw")
                    Result.Error(ApiException.NetworkError(e))
                }

                val tokenAfter = secureStorage.getToken()

                when {
                    refreshResult is Result.Success<*> && tokenAfter != null && tokenAfter != tokenBefore -> {
                        refreshOutcome = "success_new_token"
                        Timber.i("✅ [Socket.IO] Refresh succeeded with NEW token")
                        CrashlyticsContext.logNetworkBreadcrumb("socket refresh: new token")
                        break
                    }
                    refreshResult is Result.Success<*> -> {
                        refreshOutcome = "success_same_token"
                        Timber.w("⚠️ [Socket.IO] Refresh succeeded but token unchanged — retrying refresh after backoff")
                        CrashlyticsContext.logNetworkBreadcrumb("socket refresh: same token, retrying refresh")
                    }
                    refreshResult is Result.Error -> {
                        val ex = refreshResult.exception
                        if (ex.sesionMuertaAlRenovar) {
                            // 🛡️ Session dead (refresh rejected, or nothing to refresh with) — STOP retrying, force re-login
                            val motivo = (ex as? ApiException.HttpError)?.code?.toString() ?: ex.javaClass.simpleName
                            refreshOutcome = "fail_$motivo"
                            Timber.e("🚪 [Socket.IO] Refresh says session is dead ($motivo) — emitting SessionExpired, NOT retrying socket")
                            CrashlyticsContext.logNetworkBreadcrumb("socket refresh: dead session ($motivo) — session expired")
                            sessionEnded = true
                            sessionManager.notifySessionExpired()
                            return
                        }
                        if (refreshOutcome == "skipped") refreshOutcome = "fail_other"
                        Timber.w("⚠️ [Socket.IO] Refresh failed (${ex.javaClass.simpleName}) — retrying refresh after backoff")
                    }
                }

                val retryBackoff = calculateAuthBackoffMs(authRetryCount)
                Timber.d("⏱️ [Socket.IO] Backing off ${retryBackoff}ms before next HTTP refresh (attempt $authRetryCount)")
                maybeRecordSocketAuthFailure(originalError, refreshOutcome)
                delay(retryBackoff)
                authRetryCount++
            }

            val reconnectBackoff = calculateAuthBackoffMs(authRetryCount)
            Timber.d("⏱️ [Socket.IO] Backing off ${reconnectBackoff}ms before reconnect (attempt $authRetryCount)")
            delay(reconnectBackoff)

            // Only reconnect after SecureStorage contains a JWT different from
            // the one Socket.IO already rejected.
            reconnectWithFreshToken()
        } finally {
            // Rate-limited Crashlytics non-fatal — only after threshold retries
            // AND only once per cooldown window per outage.
            if (!sessionEnded && authRetryCount >= SOCKET_AUTH_NONFATAL_MIN_RETRIES) {
                maybeRecordSocketAuthFailure(originalError, refreshOutcome)
            }
        }
    }

    // Note: onConnectTimeout and onError handlers removed
    // Socket.io 2.1.x doesn't support EVENT_CONNECT_TIMEOUT or EVENT_ERROR constants
    // All connection errors are handled by onConnectError (EVENT_CONNECT_ERROR)

    // ========================================
    // Event Handlers - Authentication
    // ========================================

    private val onAuthSuccess = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            Timber.d("✅ Socket.IO authenticated: ${data.optString("authContext")}")
            _events.tryEmit(
                SocketEvent.AuthSuccess(
                    userId = data.optJSONObject("authContext")?.optString("userId") ?: "",
                    venueId = data.optJSONObject("authContext")?.optString("venueId") ?: "",
                    role = data.optJSONObject("authContext")?.optString("role") ?: "",
                    connectedAt = data.optString("connectedAt", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing auth success")
        }
    }

    private val onAuthError = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val error = data.optString("error", "Unknown error")
            val message = data.optString("message", "")
            Timber.e("❌ Socket.IO auth error: $error - $message")
            _events.tryEmit(SocketEvent.AuthError(error, message))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing auth error")
        }
    }

    // ========================================
    // Event Handlers - Rooms
    // ========================================

    private val onRoomJoined = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.RoomJoined(
                    success = data.optBoolean("success", false),
                    roomType = data.optString("roomType", ""),
                    venueId = data.optString("venueId", ""),
                    tableId = data.optString("tableId").takeIf { it.isNotEmpty() },
                    orderId = data.optString("orderId").takeIf { it.isNotEmpty() }
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing room_joined")
        }
    }

    private val onRoomLeft = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.RoomLeft(
                    success = data.optBoolean("success", false),
                    roomType = data.optString("roomType", ""),
                    venueId = data.optString("venueId", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing room_left")
        }
    }

    // ========================================
    // Event Handlers - Payment (CRITICAL)
    // ========================================

    private val onPaymentInitiated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parsePaymentEvent(data, "initiated"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing payment_initiated")
        }
    }

    private val onPaymentProcessing = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parsePaymentEvent(data, "processing"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing payment_processing")
        }
    }

    private val onPaymentCompleted = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parsePaymentEvent(data, "completed"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing payment_completed")
        }
    }

    private val onPaymentFailed = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parsePaymentEvent(data, "failed"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing payment_failed")
        }
    }

    private fun parsePaymentEvent(data: JSONObject, status: String): SocketEvent {
        val paymentId = data.optString("paymentId", "")
        val amount = data.optInt("amount", 0)
        val currency = data.optString("currency", "USD")
        val tableId = data.optString("tableId").takeIf { it.isNotEmpty() }
        val orderId = data.optString("orderId").takeIf { it.isNotEmpty() }
        val venueId = data.optString("venueId", "")
        val timestamp = data.optString("timestamp", "")
        val metadata = data.optJSONObject("metadata")?.toMap()

        return when (status) {
            "initiated" -> SocketEvent.PaymentInitiated(paymentId, amount, currency, tableId, orderId, venueId, timestamp)
            "processing" -> SocketEvent.PaymentProcessing(paymentId, amount, currency, tableId, orderId, venueId, timestamp)
            "completed" -> SocketEvent.PaymentCompleted(paymentId, amount, currency, tableId, orderId, venueId, timestamp, metadata)
            "failed" -> SocketEvent.PaymentFailed(paymentId, amount, currency, tableId, orderId, venueId, timestamp, metadata)
            else -> throw IllegalArgumentException("Unknown payment status: $status")
        }
    }

    // ========================================
    // Event Handlers - Crypto Payment (B4Bit)
    // ========================================

    private val onCryptoPaymentConfirmed = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            Timber.i("🪙 [Socket] Crypto payment confirmed: ${data.optString("requestId")}")
            _events.tryEmit(
                SocketEvent.CryptoPaymentConfirmed(
                    requestId = data.optString("requestId", ""),
                    paymentId = data.optString("paymentId", ""),
                    amount = data.optInt("amount", 0),
                    currency = data.optString("currency", "MXN"),
                    txHash = data.optString("txHash", ""),
                    cryptoAmount = data.optString("cryptoAmount", ""),
                    cryptoCurrency = data.optString("cryptoCurrency", ""),
                    confirmations = data.optInt("confirmations").takeIf { data.has("confirmations") },
                    orderId = data.optString("orderId").takeIf { it.isNotEmpty() },
                    orderNumber = data.optString("orderNumber").takeIf { it.isNotEmpty() },
                    receiptUrl = data.optString("receiptUrl").takeIf { it.isNotEmpty() },
                    receiptAccessKey = data.optString("receiptAccessKey").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing crypto:payment_confirmed")
        }
    }

    private val onCryptoPaymentFailed = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            Timber.w("🪙 [Socket] Crypto payment failed: ${data.optString("requestId")} - ${data.optString("reason")}")
            _events.tryEmit(
                SocketEvent.CryptoPaymentFailed(
                    requestId = data.optString("requestId", ""),
                    paymentId = data.optString("paymentId").takeIf { it.isNotEmpty() },
                    reason = data.optString("reason", "Payment failed"),
                    status = data.optString("status", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing crypto:payment_failed")
        }
    }

    // ========================================
    // Event Handlers - Orders
    // ========================================

    private val onOrderCreated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parseOrderEvent(data))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing order_created")
        }
    }

    private val onOrderUpdated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parseOrderUpdatedEvent(data))  // ✅ FIX: Use parseOrderUpdatedEvent
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing order_updated")
        }
    }

    private val onOrderStatusChanged = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.OrderStatusChanged(
                    orderId = data.optString("orderId", ""),
                    venueId = data.optString("venueId", ""),
                    tableId = data.optString("tableId").takeIf { it.isNotEmpty() },
                    status = data.optString("status", ""),
                    previousStatus = data.optJSONObject("metadata")?.optString("previousStatus"),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing order_status_changed")
        }
    }

    private val onOrderDeleted = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.OrderDeleted(
                    orderId = data.optString("orderId", ""),
                    venueId = data.optString("venueId", ""),
                    userId = data.optString("userId").takeIf { it.isNotEmpty() },
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing order_deleted")
        }
    }

    private fun parseOrderEvent(data: JSONObject): SocketEvent.OrderCreated {
        return SocketEvent.OrderCreated(
            orderId = data.optString("orderId", ""),
            venueId = data.optString("venueId", ""),
            tableId = data.optString("tableId").takeIf { it.isNotEmpty() },
            status = data.optString("status").takeIf { it.isNotEmpty() },
            items = data.optJSONArray("items")?.toList(),
            total = data.optDouble("total").takeIf { !it.isNaN() },
            timestamp = data.optString("timestamp", "")
        )
    }

    /**
     * Parse order updated event (critical fix for real-time inventory sync)
     */
    private fun parseOrderUpdatedEvent(data: JSONObject): SocketEvent.OrderUpdated {
        return SocketEvent.OrderUpdated(
            orderId = data.optString("orderId", ""),
            venueId = data.optString("venueId", ""),
            tableId = data.optString("tableId").takeIf { it.isNotEmpty() },
            status = data.optString("status").takeIf { it.isNotEmpty() },
            items = data.optJSONArray("items")?.toList(),
            total = data.optDouble("total").takeIf { !it.isNaN() },
            timestamp = data.optString("timestamp", "")
        )
    }

    // ========================================
    // Event Handlers - System
    // ========================================

    private val onSystemAlert = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.SystemAlert(
                    level = data.optString("level", "info"),
                    title = data.optString("title", ""),
                    message = data.optString("message", ""),
                    targetRoles = data.optJSONArray("targetRoles")?.toStringList(),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing system_alert")
        }
    }

    private val onVenueUpdate = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.VenueUpdate(
                    type = data.optString("type", ""),
                    userId = data.optString("userId", ""),
                    role = data.optString("role", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing venue_update")
        }
    }

    /** hz:518a5782:D7: el payload sólo trae la huella del plano; Mesas lo vuelve a pedir entero. */
    private val onFloorPlanUpdated = Emitter.Listener {
        _events.tryEmit(SocketEvent.FloorPlanUpdated)
    }

    private val onTableStatusChange = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.TableStatusChange(
                    type = data.optString("type", ""),
                    userId = data.optString("userId", ""),
                    role = data.optString("role", ""),
                    tableId = data.optString("tableId", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing table_status_change")
        }
    }

    // ========================================
    // Event Handlers - Notifications
    // ========================================

    private val onNotificationNew = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.NotificationNew(
                    notificationId = data.optString("notificationId", ""),
                    recipientId = data.optString("recipientId", ""),
                    type = data.optString("type", ""),
                    title = data.optString("title", ""),
                    message = data.optString("message", ""),
                    priority = data.optString("priority", "NORMAL"),
                    isRead = data.optBoolean("isRead", false),
                    actionUrl = data.optString("actionUrl").takeIf { it.isNotEmpty() },
                    actionLabel = data.optString("actionLabel").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing notification_new")
        }
    }

    private val onNotificationRead = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.NotificationRead(
                    notificationId = data.optString("notificationId", ""),
                    recipientId = data.optString("recipientId", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing notification_read")
        }
    }

    private val onNotificationDeleted = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.NotificationDeleted(
                    notificationId = data.optString("notificationId", ""),
                    recipientId = data.optString("recipientId", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing notification_deleted")
        }
    }

    private val onNotificationCountUpdated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.NotificationCountUpdated(
                    action = data.optString("action", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing notification_count_updated")
        }
    }

    // ========================================
    // Event Handlers - TPV Commands (Enterprise Command System)
    // ========================================

    private val onTPVCommand = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            Timber.d("📡 [TPV Command] Received: ${data.optString("type")}")
            _events.tryEmit(
                SocketEvent.TPVCommand(
                    terminalId = data.optString("terminalId", ""),
                    commandId = data.optString("commandId", ""),
                    correlationId = data.optString("correlationId", ""),
                    commandType = data.optString("type", ""),
                    payload = data.optJSONObject("payload")?.toMap(),
                    requiresPin = data.optBoolean("requiresPin", false),
                    priority = data.optString("priority", "NORMAL"),
                    expiresAt = data.optString("expiresAt", ""),
                    requestedBy = data.optString("requestedBy", ""),
                    requestedByName = data.optString("requestedByName").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap(),
                    // optLong devolvería 0 si falta el campo = «ya vencido»: se distingue ausente de 0
                    expiresInSeconds = if (data.has("expiresInSeconds") && !data.isNull("expiresInSeconds")) {
                        data.optLong("expiresInSeconds")
                    } else {
                        null
                    }
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing tpv_command")
        }
    }

    private val onTPVCommandCancelled = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            Timber.d("🚫 [TPV Command] Cancelled: ${data.optString("commandId")}")
            _events.tryEmit(
                SocketEvent.TPVCommandCancelled(
                    terminalId = data.optString("terminalId", ""),
                    commandId = data.optString("commandId", ""),
                    correlationId = data.optString("correlationId", ""),
                    cancelledBy = data.optString("cancelledBy", ""),
                    reason = data.optString("reason").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing tpv_command_cancelled")
        }
    }

    private val onTPVCommandResponse = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.TPVCommandResponse(
                    terminalId = data.optString("terminalId", ""),
                    commandType = data.optString("commandType", ""),
                    status = data.optString("status", ""),
                    message = data.optString("message").takeIf { it.isNotEmpty() },
                    executedAt = data.optString("executedAt", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing tpv_command_response")
        }
    }

    private val onTPVStatusUpdate = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.TPVStatusUpdate(
                    terminalId = data.optString("terminalId", ""),
                    status = data.optString("status", ""),
                    lastHeartbeat = data.optString("lastHeartbeat").takeIf { it.isNotEmpty() },
                    version = data.optString("version").takeIf { it.isNotEmpty() },
                    ipAddress = data.optString("ipAddress").takeIf { it.isNotEmpty() },
                    systemInfo = data.optJSONObject("systemInfo")?.toMap(),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing tpv_status_update")
        }
    }

    // ========================================
    // Event Handlers - Inventory (NEW)
    // ========================================

    private val onInventoryLowStock = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parseInventoryEvent(data, "low_stock"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing inventory_low_stock")
        }
    }

    private val onInventoryOutOfStock = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parseInventoryEvent(data, "out_of_stock"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing inventory_out_of_stock")
        }
    }

    private val onInventoryUpdated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(parseInventoryEvent(data, "updated"))
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing inventory_updated")
        }
    }

    private fun parseInventoryEvent(data: JSONObject, type: String): SocketEvent {
        val rawMaterialId = data.optString("rawMaterialId", "")
        val rawMaterialName = data.optString("rawMaterialName", "")
        val currentStock = data.optDouble("currentStock", 0.0)
        val unit = data.optString("unit", "")
        val threshold = data.optDouble("threshold").takeIf { !it.isNaN() }
        val batchInfo = data.optJSONObject("batchInfo")?.toMap()
        val venueId = data.optString("venueId", "")
        val timestamp = data.optString("timestamp", "")
        val metadata = data.optJSONObject("metadata")?.toMap()

        return when (type) {
            "low_stock" -> SocketEvent.InventoryLowStock(rawMaterialId, rawMaterialName, currentStock, unit, threshold, batchInfo, venueId, timestamp, metadata)
            "out_of_stock" -> SocketEvent.InventoryOutOfStock(rawMaterialId, rawMaterialName, currentStock, unit, threshold, batchInfo, venueId, timestamp, metadata)
            "updated" -> SocketEvent.InventoryUpdated(rawMaterialId, rawMaterialName, currentStock, unit, threshold, batchInfo, venueId, timestamp, metadata)
            else -> throw IllegalArgumentException("Unknown inventory event type: $type")
        }
    }

    // ========================================
    // Event Handlers - Menu & Products (NEW)
    // ========================================

    private val onMenuUpdated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuUpdated(
                    updateType = data.optString("updateType", "FULL_REFRESH"),
                    categoryIds = data.optJSONArray("categoryIds")?.toStringList(),
                    productIds = data.optJSONArray("productIds")?.toStringList(),
                    reason = data.optString("reason", ""),
                    updatedBy = data.optString("updatedBy").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("🍽️ Menu updated: ${data.optString("reason")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_updated")
        }
    }

    private val onMenuItemCreated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuItemCreated(
                    itemId = data.optString("itemId", ""),
                    itemName = data.optString("itemName", ""),
                    sku = data.optString("sku").takeIf { it.isNotEmpty() },
                    categoryId = data.optString("categoryId").takeIf { it.isNotEmpty() },
                    categoryName = data.optString("categoryName").takeIf { it.isNotEmpty() },
                    price = data.optDouble("price").takeIf { !it.isNaN() },
                    available = data.optBoolean("available"),
                    imageUrl = data.optString("imageUrl").takeIf { it.isNotEmpty() },
                    description = data.optString("description").takeIf { it.isNotEmpty() },
                    modifierGroupIds = data.optJSONArray("modifierGroupIds")?.toStringList(),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("✅ Menu item created: ${data.optString("itemName")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_item_created")
        }
    }

    private val onMenuItemUpdated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuItemUpdated(
                    itemId = data.optString("itemId", ""),
                    itemName = data.optString("itemName", ""),
                    sku = data.optString("sku").takeIf { it.isNotEmpty() },
                    categoryId = data.optString("categoryId").takeIf { it.isNotEmpty() },
                    categoryName = data.optString("categoryName").takeIf { it.isNotEmpty() },
                    price = data.optDouble("price").takeIf { !it.isNaN() },
                    available = data.optBoolean("available"),
                    imageUrl = data.optString("imageUrl").takeIf { it.isNotEmpty() },
                    description = data.optString("description").takeIf { it.isNotEmpty() },
                    modifierGroupIds = data.optJSONArray("modifierGroupIds")?.toStringList(),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("🔄 Menu item updated: ${data.optString("itemName")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_item_updated")
        }
    }

    private val onMenuItemDeleted = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuItemDeleted(
                    itemId = data.optString("itemId", ""),
                    itemName = data.optString("itemName", ""),
                    sku = data.optString("sku").takeIf { it.isNotEmpty() },
                    categoryId = data.optString("categoryId").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("🗑️ Menu item deleted: ${data.optString("itemName")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_item_deleted")
        }
    }

    private val onMenuItemAvailabilityChanged = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuItemAvailabilityChanged(
                    itemId = data.optString("itemId", ""),
                    itemName = data.optString("itemName", ""),
                    available = data.optBoolean("available"),
                    previousAvailability = data.optBoolean("previousAvailability"),
                    reason = data.optString("reason").takeIf { it.isNotEmpty() },
                    affectedOrders = data.optJSONArray("affectedOrders")?.toStringList(),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("🔔 Item availability changed: ${data.optString("itemName")} -> ${data.optBoolean("available")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_item_availability_changed")
        }
    }

    private val onProductPriceChanged = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.ProductPriceChanged(
                    productId = data.optString("productId", ""),
                    productName = data.optString("productName", ""),
                    sku = data.optString("sku", ""),
                    oldPrice = data.optDouble("oldPrice"),
                    newPrice = data.optDouble("newPrice"),
                    priceChange = data.optDouble("priceChange"),
                    priceChangePercent = data.optDouble("priceChangePercent"),
                    categoryId = data.optString("categoryId", ""),
                    categoryName = data.optString("categoryName", ""),
                    updatedBy = data.optString("updatedBy").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("💰 Price changed: ${data.optString("productName")} ${data.optDouble("oldPrice")} -> ${data.optDouble("newPrice")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing product_price_changed")
        }
    }

    private val onMenuCategoryUpdated = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuCategoryUpdated(
                    categoryId = data.optString("categoryId", ""),
                    categoryName = data.optString("categoryName", ""),
                    action = data.optString("action", "UPDATED"),
                    displayOrder = data.optInt("displayOrder").takeIf { data.has("displayOrder") },
                    active = data.optBoolean("active").takeIf { data.has("active") },
                    parentId = data.optString("parentId").takeIf { it.isNotEmpty() },
                    affectedItemCount = data.optInt("affectedItemCount").takeIf { data.has("affectedItemCount") },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("📂 Category updated: ${data.optString("categoryName")} (${data.optString("action")})")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_category_updated")
        }
    }

    private val onMenuCategoryDeleted = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.MenuCategoryDeleted(
                    categoryId = data.optString("categoryId", ""),
                    categoryName = data.optString("categoryName", ""),
                    action = data.optString("action", "DELETED"),
                    displayOrder = data.optInt("displayOrder").takeIf { data.has("displayOrder") },
                    active = data.optBoolean("active").takeIf { data.has("active") },
                    parentId = data.optString("parentId").takeIf { it.isNotEmpty() },
                    affectedItemCount = data.optInt("affectedItemCount").takeIf { data.has("affectedItemCount") },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
            Timber.d("🗑️ Category deleted: ${data.optString("categoryName")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing menu_category_deleted")
        }
    }

    // ========================================
    // Event Handlers - Hardware (NEW)
    // ========================================

    private val onPrinterStatus = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.PrinterStatus(
                    terminalId = data.optString("terminalId", ""),
                    printerType = data.optString("printerType", ""),
                    status = data.optString("status", ""),
                    errorMessage = data.optString("errorMessage").takeIf { it.isNotEmpty() },
                    lastPrintedAt = data.optString("lastPrintedAt").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing printer_status")
        }
    }

    private val onCardReaderStatus = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.CardReaderStatus(
                    terminalId = data.optString("terminalId", ""),
                    readerType = data.optString("readerType", ""),
                    status = data.optString("status", ""),
                    errorMessage = data.optString("errorMessage").takeIf { it.isNotEmpty() },
                    lastReadAt = data.optString("lastReadAt").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing card_reader_status")
        }
    }

    private val onPeripheralError = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.PeripheralError(
                    terminalId = data.optString("terminalId", ""),
                    peripheralType = data.optString("peripheralType", ""),
                    errorCode = data.optString("errorCode", ""),
                    errorMessage = data.optString("errorMessage", ""),
                    severity = data.optString("severity", "medium"),
                    recoverable = data.optBoolean("recoverable", true),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    metadata = data.optJSONObject("metadata")?.toMap()
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing peripheral_error")
        }
    }

    // ========================================
    // Event Handler - Terminal Payment Request
    // ========================================

    private val onTerminalPaymentRequest = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val ack = args.lastOrNull() as? Ack

            Timber.i("💳 [Socket] Terminal payment request received: ${data.optString("requestId")}")
            val event = SocketEvent.TerminalPaymentRequest(
                requestId = data.optString("requestId", ""),
                amountCents = data.optLong("amountCents", 0),
                tipCents = data.optLong("tipCents", 0),
                rating = data.optInt("rating").takeIf { data.has("rating") },
                skipReview = data.optBoolean("skipReview", true),
                orderId = data.optString("orderId").takeIf { it.isNotEmpty() },
                processedByStaffId = data.optString("processedByStaffId").takeIf { it.isNotEmpty() },
                senderDeviceName = data.optString("senderDeviceName").takeIf { it.isNotEmpty() },
                venueId = data.optString("venueId", ""),
                timestamp = data.optString("timestamp", ""),
                attemptLinkVersion = data.optInt("attemptLinkVersion", 0).coerceAtLeast(0),
            )

            socketScope.launch {
                when (val decision = remotePaymentInbox.receive(event)) {
                    is RemotePaymentReceiveDecision.Deliver -> {
                        val queued = remotePaymentCoordinator.submitSocketPaymentRequest(decision.request)
                        // ACK means durable receipt, even when navigation has no free slot.
                        ack?.call(JSONObject().put("accepted", true).put("requestId", event.requestId))
                        if (!queued) {
                            // Only reject if RECEIVED still wins against a concurrent claim.
                            remotePaymentInbox.rejectUnclaimed(event.requestId)
                                ?.let(::emitPersistedTerminalPaymentResult)
                        }
                    }
                    RemotePaymentReceiveDecision.AckOnly -> {
                        ack?.call(JSONObject().put("accepted", true).put("requestId", event.requestId))
                    }
                    is RemotePaymentReceiveDecision.ReplayResult -> {
                        ack?.call(JSONObject().put("accepted", true).put("requestId", event.requestId))
                        emitPersistedTerminalPaymentResult(decision.finalResultJson)
                    }
                    is RemotePaymentReceiveDecision.Reject -> {
                        Timber.e("❌ [Socket] Remote payment rejected before ACK: ${decision.reason}")
                        ack?.call(
                            JSONObject()
                                .put("accepted", false)
                                .put("requestId", event.requestId)
                                .put("error", decision.reason),
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing terminal:payment_request")
        }
    }

    private val onTerminalPaymentCancel = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener

            Timber.i("🚫 [Socket] Terminal payment cancel received: ${data.optString("requestId")}")
            val requestId = data.optString("requestId").takeIf { it.isNotBlank() } ?: return@Listener
            // Handle admission even before Home begins collecting. Room owns the
            // decision; never navigate away from a claimed execution on remote cancel.
            socketScope.launch {
                try {
                    val decision = remotePaymentCoordinator.cancelSocketPaymentRequest(requestId)
                    socket?.emit("terminal:payment_cancel_disposition", JSONObject().apply {
                        put("requestId", requestId)
                        put("disposition", decision.disposition.name)
                        ponerEstadoDeEjecucion(decision.executionAlive, decision.closedForExecution)
                    })
                    decision.finalResultJson?.let(::emitPersistedTerminalPaymentResult)
                    // …y recién ENTONCES se avisa a la pantalla: primero lo durable, después el efecto
                    // visible. El evento lleva la disposición para que el cobro en curso sepa si de verdad
                    // quedó cancelado (ACCEPTED) o si el POS llegó tarde (ACTIVE). Los ViewModels filtran
                    // por su propio requestId: `_events` tiene replay = 1 y un suscriptor nuevo recibe el último.
                    _events.tryEmit(
                        SocketEvent.TerminalPaymentCancel(
                            requestId = requestId,
                            reason = data.optString("reason").ifBlank { "El POS canceló el cobro" },
                            timestamp = data.optString("timestamp"),
                            disposition = decision.disposition.name,
                        ),
                    )
                } catch (error: Exception) {
                    // No durable decision means no cancellation acknowledgement.
                    Timber.e(error, "❌ Failed to persist terminal payment cancellation")
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing terminal:payment_cancel")
        }
    }

    /**
     * SONDA de conciliación: el servidor pregunta por una solicitud sin desenlace acreditado. La
     * respuesta sale de la bandeja DURABLE (Room), nunca de la UI, y jamás entrega ni arranca un cobro.
     * Si hay resultado final, además se reproduce por `terminal:payment_result` (el servidor ya sabe
     * aplicarlo tarde). Un servidor viejo nunca manda este evento; un APK viejo no lo declara.
     */
    private val onTerminalPaymentProbe = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val ack = args.getOrNull(1) as? Ack
            val requestId = data.optString("requestId").takeIf { it.isNotBlank() } ?: return@Listener
            val venueId = data.optString("venueId") // tenant de la lápida NOT_FOUND; el servidor lo manda siempre
            Timber.i("🔎 [Socket] Terminal payment probe received: $requestId")
            socketScope.launch {
                try {
                    val answer = remotePaymentCoordinator.probeSocketPaymentRequest(requestId, venueId)
                    val payload = JSONObject().apply {
                        put("requestId", requestId)
                        put("disposition", answer.disposition.name)
                        answer.finalResultJson?.let { put("finalResult", JSONObject(it)) }
                        ponerEstadoDeEjecucion(answer.executionAlive, answer.closedForExecution)
                    }
                    socket?.emit("terminal:payment_probe_result", payload)
                    ack?.call(JSONObject().put("accepted", true).put("requestId", requestId))
                    answer.finalResultJson?.let(::emitPersistedTerminalPaymentResult)
                } catch (error: Exception) {
                    // Sin respuesta durable no hay respuesta: el servidor conserva la reserva.
                    Timber.e(error, "❌ Failed to answer terminal payment probe")
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing terminal:payment_probe")
        }
    }

    /**
     * B3 (22-oct, «ninguna duda de cobro sin salida»): lo que la bandeja certificó de la ejecución, en la sonda y en la
     * disposición del cancel. El SERVIDOR suelta SÓLO la ranura de la terminal con `ACTIVE` + `executionAlive = false` +
     * `closedForExecution = true` y la capacidad `terminalPaymentExecutionVersion`; nunca lo lee como «no se cobró». Van como
     * booleanos de JSON (el servidor compara con `===`). «Sin ejecución viva» sólo sale junto con el cierre que lo respalda: a
     * medias, sale «puede seguir viva», el lado seguro, y queda un aviso en el log (revisión B3, m1).
     *
     * Viajan en TODA disposición (también RESOLVED, NOT_FOUND, RECEIVED_CANCELLED, ACCEPTED y ALREADY_RESOLVED, con lo que traiga
     * la bandeja; por defecto «viva» y «sin cerrar»), pero el SERVIDOR sólo los lee con `ACTIVE` (`ejecucionCerradaAcreditada`):
     * fuera de `ACTIVE` no significan nada y nadie debe leerlos (revisión B3, m2).
     */
    private fun JSONObject.ponerEstadoDeEjecucion(executionAlive: Boolean, closedForExecution: Boolean): JSONObject = apply {
        if (!executionAlive && !closedForExecution) {
            Timber.w(
                "⚠️ [Socket] %s: la bandeja dijo executionAlive=false sin closedForExecution — sale «puede seguir viva»",
                optString("requestId"),
            )
        }
        put("executionAlive", executionAlive || !closedForExecution)
        put("closedForExecution", closedForExecution)
    }

    /**
     * S5 (checkpoint 2 · N2): el webhook fue el PRIMER confirmador y el servidor avisa `{requestId, attemptId, paymentId,
     * amountCents, tipCents, via}`. DURABLE PRIMERO: la libreta aplica el veredicto (libreta + bandeja en una transacción,
     * REGISTRADO sólo desde un estado sin SDK dentro — con el SDK dentro la evidencia se guarda y se reaplica cuando salga);
     * después, si la bandeja quedó RESOLVED aquí, se emite; y por último la pantalla (`SocketEvent.TerminalPaymentConfirmed`).
     */
    private val onTerminalPaymentConfirmed = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val requestId = data.optString("requestId").takeIf { it.isNotBlank() } ?: return@Listener
            val attemptId = data.optString("attemptId").takeIf { it.isNotBlank() } ?: return@Listener
            val paymentId = data.optString("paymentId").takeIf { it.isNotBlank() } ?: return@Listener
            val venueId = secureStorage.getVenueId() ?: return@Listener
            Timber.i("📣 [Socket] terminal:payment_confirmed | requestId=%s attemptId=%s paymentId=%s", requestId, attemptId, paymentId)
            socketScope.launch {
                val veredicto = com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento.desdeAvisoS5(
                    venueId = venueId, requestId = requestId, attemptId = attemptId, paymentId = paymentId,
                    via = data.optString("via", "webhook"), amountCents = data.optLong("amountCents", -1L), tipCents = data.optLong("tipCents", -1L),
                )
                // 🔴 Codex r13 (P2-3) / r14: sin la pantalla de ese intento nadie más persiste la evidencia (el `SharedFlow` puede perder
                // el aviso). La marca que APARTA el aparato va PRIMERO —sin atribuir el Payment— y después el veredicto, en el MISMO
                // tramo: ni una transacción caída, ni una pertenencia rechazada, ni un GUARDADO_SIN_LIBERAR la dejan sin escribir.
                // (El scope del socket nunca se cancela; el tramo es defensivo.)
                val r = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // Codex r15 (P1): sin la marca, el veredicto NO se guarda — lo retoma la consulta siguiente, que sí puede protegerlo.
                    // Task 16 (C15): un folio del motor guarda la evidencia (con su pago) en `intentos` y no lleva veredicto aquí.
                    when (val d = evidenciaEnElFolio.marcar(venueId, attemptId, paymentId, System.currentTimeMillis())) {
                        // Hito 3: y con la evidencia guardada, la solicitud queda cobrada aquí (el SERVIDOR ya lo sabe: no se le repite).
                        is com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio.Destino.Motor -> {
                            if (d.marca.isSuccess) {
                                val recibo = data.optJSONObject("receipt")
                                // Con la base caída no se cierra aquí: la cierra [BandejaServerRecovery] después.
                                try {
                                    remotePaymentInbox.cerrarConCobro(
                                        requestId, attemptId, paymentId,
                                        recibo?.optString("receiptUrl")?.takeIf { it.isNotBlank() },
                                        recibo?.optString("receiptAccessKey")?.takeIf { it.isNotBlank() },
                                    )
                                } catch (cancelada: kotlinx.coroutines.CancellationException) {
                                    throw cancelada
                                } catch (error: Exception) {
                                    Timber.e(error, "📣 [Socket] terminal:payment_confirmed | requestId=%s: no se pudo cerrar su solicitud", requestId)
                                }
                            }
                            null
                        }
                        is com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio.Destino.App ->
                            if (d.marca.isFailure) null else paymentAttemptLedger.aplicarVeredictoDelServidor(veredicto).getOrNull()
                    }
                }
                r?.bandejaResueltaJson?.let(::emitPersistedTerminalPaymentResult)
                val liga = data.optJSONObject("receipt")
                _events.tryEmit(
                    SocketEvent.TerminalPaymentConfirmed(
                        requestId = requestId, attemptId = attemptId, paymentId = paymentId,
                        amountCents = veredicto.amountCents ?: -1L, tipCents = veredicto.tipCents ?: -1L,
                        registrado = r?.decision == com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO,
                        receiptUrl = liga?.optString("receiptUrl")?.takeIf { it.isNotBlank() },
                        receiptAccessKey = liga?.optString("receiptAccessKey")?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing terminal:payment_confirmed")
        }
    }

    private val onTerminalReceiptPrintRequest = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val receipt = data.optJSONObject("receipt") ?: JSONObject()

            Timber.i("🖨️ [Socket] Terminal receipt print request received: ${data.optString("requestId")}")
            _events.tryEmit(
                SocketEvent.TerminalReceiptPrintRequest(
                    requestId = data.optString("requestId", ""),
                    receipt = receipt.toMap(),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing terminal:print_receipt_request")
        }
    }

    private val onTerminalRefundRequest = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val paymentId = data.optString("paymentId", "")
            if (paymentId.isBlank()) {
                // Sin pago no hay pantalla que abrir; no se inventa un destino.
                Timber.w("⚠️ [Socket] terminal:refund_request sin paymentId — ignorado")
                return@Listener
            }

            Timber.i("↩️ [Socket] Terminal refund request received: ${data.optString("requestId")} | payment=$paymentId")
            _events.tryEmit(
                SocketEvent.TerminalRefundRequest(
                    requestId = data.optString("requestId", ""),
                    paymentId = paymentId,
                    maxRefundableCents = data.optLong("maxRefundableCents", 0),
                    reason = data.optString("reason").takeIf { it.isNotEmpty() },
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", ""),
                    amountCents = data.optLong("amountCents", 0).takeIf { it > 0 },
                    tipRefundCents = data.optInt("tipRefundCents", -1).takeIf { it >= 0 },
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing terminal:refund_request")
        }
    }

    // ========================================
    // Event Handlers - TPV Messages
    // ========================================

    private val onTpvMessage = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener

            Timber.i("📨 [Socket] TPV message received: ${data.optString("title")} (${data.optString("type")})")

            // Parse survey options from JSON array
            val surveyOptionsArray = data.optJSONArray("surveyOptions")
            val surveyOptions = if (surveyOptionsArray != null) {
                (0 until surveyOptionsArray.length()).map { surveyOptionsArray.getString(it) }
            } else null

            _events.tryEmit(
                SocketEvent.TpvMessageReceived(
                    messageId = data.optString("messageId", ""),
                    type = data.optString("type", "ANNOUNCEMENT"),
                    title = data.optString("title", ""),
                    body = data.optString("body", ""),
                    priority = data.optString("priority", "NORMAL"),
                    requiresAck = data.optBoolean("requiresAck", false),
                    surveyOptions = surveyOptions,
                    surveyMultiSelect = data.optBoolean("surveyMultiSelect", false),
                    actionLabel = data.optString("actionLabel").takeIf { it.isNotEmpty() },
                    actionType = data.optString("actionType").takeIf { it.isNotEmpty() },
                    expiresAt = data.optString("expiresAt").takeIf { it.isNotEmpty() && it != "null" },
                    createdByName = data.optString("createdByName", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing tpv_message")
        }
    }

    private val onTpvMessageCancelled = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener

            Timber.i("📨 [Socket] TPV message cancelled: ${data.optString("messageId")}")
            _events.tryEmit(
                SocketEvent.TpvMessageCancelled(
                    messageId = data.optString("messageId", ""),
                    venueId = data.optString("venueId", ""),
                    timestamp = data.optString("timestamp", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing tpv_message_cancelled")
        }
    }

    // ========================================
    // Emit Methods - TPV Messages
    // ========================================

    /**
     * Emit message acknowledgment to server
     */
    fun emitMessageAck(messageId: String, terminalId: String, action: String, staffId: String? = null) {
        socket?.emit("tpv_message_ack", JSONObject().apply {
            put("messageId", messageId)
            put("terminalId", terminalId)
            put("action", action) // ACKNOWLEDGED | DISMISSED
            put("staffId", staffId ?: JSONObject.NULL)
            put("timestamp", java.time.Instant.now().toString())
        })
        Timber.d("📤 Emitted tpv_message_ack: $messageId ($action)")
    }

    /**
     * Emit survey response to server
     */
    fun emitMessageResponse(
        messageId: String,
        terminalId: String,
        selectedOptions: List<String>,
        staffId: String? = null,
        staffName: String? = null
    ) {
        socket?.emit("tpv_message_response", JSONObject().apply {
            put("messageId", messageId)
            put("terminalId", terminalId)
            put("selectedOptions", org.json.JSONArray(selectedOptions))
            put("staffId", staffId ?: JSONObject.NULL)
            put("staffName", staffName ?: JSONObject.NULL)
            put("timestamp", java.time.Instant.now().toString())
        })
        Timber.d("📤 Emitted tpv_message_response: $messageId options=$selectedOptions")
    }

    // ========================================
    // Event Handlers - SIM Custody (plan §1.8)
    // ========================================

    private val onSimCustodyAssignedToPromoter = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject
            val targetStaffId = data?.optString("targetStaffId", "") ?: ""
            val count = data?.optJSONObject("data")?.optString("count")?.toIntOrNull()
            _events.tryEmit(
                SocketEvent.SimCustodyAssignedToPromoter(
                    targetStaffId = targetStaffId,
                    count = count
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing sim-custody.assigned-to-promoter")
        }
    }

    private val onSimCustodyRecollectedFromPromoter = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject
            val targetStaffId = data?.optString("targetStaffId", "") ?: ""
            val serialNumber = data?.optJSONObject("data")?.optString("serialNumber")
            _events.tryEmit(
                SocketEvent.SimCustodyRecollectedFromPromoter(
                    targetStaffId = targetStaffId,
                    serialNumber = serialNumber
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing sim-custody.recollected-from-promoter")
        }
    }

    // ========================================
    // Event Handlers - Sale Verification Review
    // ========================================

    private val onSaleVerificationReviewed = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            val reasonsArray = data.optJSONArray("rejectionReasons")
            val reasons: List<String>? = if (reasonsArray != null) {
                buildList<String> {
                    for (i in 0 until reasonsArray.length()) add(reasonsArray.optString(i))
                }
            } else null

            _events.tryEmit(
                SocketEvent.SaleVerificationReviewed(
                    saleVerificationId = data.optString("saleVerificationId", ""),
                    paymentId = data.optString("paymentId").takeIf { it.isNotEmpty() },
                    status = data.optString("status", ""),
                    reviewedAt = data.optString("reviewedAt").takeIf { it.isNotEmpty() },
                    reviewNotes = data.optString("reviewNotes").takeIf { it.isNotEmpty() },
                    rejectionReasons = reasons,
                    reviewedBy = data.optString("reviewedBy").takeIf { it.isNotEmpty() }
                )
            )
            Timber.d("📨 sale-verification.reviewed status=${data.optString("status")} id=${data.optString("saleVerificationId")}")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing sale-verification.reviewed")
        }
    }

    // ========================================
    // Event Handlers - Errors
    // ========================================

    private val onSocketError = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.Error(
                    correlationId = data.optString("correlationId").takeIf { it.isNotEmpty() },
                    error = data.optString("error", ""),
                    statusCode = data.optInt("statusCode").takeIf { it > 0 },
                    message = data.optString("message").takeIf { it.isNotEmpty() }
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing socket error event")
        }
    }

    private val onRateLimitExceeded = Emitter.Listener { args ->
        try {
            val data = args.getOrNull(0) as? JSONObject ?: return@Listener
            _events.tryEmit(
                SocketEvent.RateLimitExceeded(
                    error = data.optString("error", ""),
                    message = data.optString("message", "")
                )
            )
        } catch (e: Exception) {
            Timber.e(e, "❌ Error parsing rate_limit_exceeded")
        }
    }

    // ========================================
    // Generic Emit Methods
    // ========================================

    /**
     * Emit a custom event with data (for observability and other use cases)
     */
    fun emit(event: String, data: Map<String, Any?>) {
        try {
            val jsonData = mapToJsonObject(data)
            socket?.emit(event, jsonData)
            Timber.d("📤 Emitted event: $event")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit event: $event")
        }
    }

    /**
     * Convert Map to JSONObject (helper for emit)
     */
    private fun mapToJsonObject(map: Map<String, Any?>): JSONObject {
        val json = JSONObject()
        map.forEach { (key, value) ->
            when (value) {
                is Map<*, *> -> json.put(key, mapToJsonObject(value as Map<String, Any?>))
                is List<*> -> json.put(key, JSONArray(value))
                else -> json.put(key, value)
            }
        }
        return json
    }

    // ========================================
    // TPV Command ACK Emissions
    // ========================================

    /**
     * Send acknowledgment that command was received
     * Called immediately when tpv_command event arrives
     */
    fun emitCommandAck(commandId: String, terminalId: String) {
        try {
            socket?.emit("tpv_command_ack", JSONObject().apply {
                put("commandId", commandId)
                put("terminalId", terminalId)
                put("receivedAt", java.time.Instant.now().toString())
            })
            Timber.d("✅ [ACK] Command received: $commandId")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit command ACK")
        }
    }

    /**
     * Notify server that command execution has started
     * Called after ACK, before actual execution
     */
    fun emitCommandStarted(commandId: String, terminalId: String) {
        try {
            socket?.emit("tpv_command_started", JSONObject().apply {
                put("commandId", commandId)
                put("terminalId", terminalId)
                put("startedAt", java.time.Instant.now().toString())
            })
            Timber.d("🚀 [STARTED] Command executing: $commandId")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit command started")
        }
    }

    /**
     * Send command execution result to server
     * Called after command completes (success or failure)
     *
     * @param commandId Unique command ID
     * @param terminalId This terminal's ID
     * @param resultStatus SUCCESS, FAILED, TIMEOUT, REJECTED
     * @param message Human-readable result message
     * @param resultData Optional result data (e.g., exported log URL)
     */
    fun emitCommandResult(
        commandId: String,
        terminalId: String,
        resultStatus: String,
        message: String?,
        resultData: Map<String, Any>? = null
    ) {
        try {
            socket?.emit("tpv_command_result", JSONObject().apply {
                put("commandId", commandId)
                put("terminalId", terminalId)
                put("resultStatus", resultStatus)
                put("message", message ?: JSONObject.NULL)
                put("resultData", resultData?.let { JSONObject(it) } ?: JSONObject.NULL)
                put("completedAt", java.time.Instant.now().toString())
            })
            Timber.d("📊 [RESULT] Command $commandId: $resultStatus")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit command result")
        }
    }

    // ========================================
    // Terminal Payment Result Emission
    // ========================================

    /**
     * Send payment result back to backend via Socket.IO.
     * Backend resolves the pending HTTP request from iOS.
     *
     * @param requestId The original request ID from terminal:payment_request
     * @param status "success", "failed", "cancelled", or non-final "timeout"
     * @param paymentId Backend Payment ID (if success)
     * @param transactionId Blumon transaction ID (if success)
     * @param cardDetails Card info for receipt
     * @param errorMessage Error description (if failed)
     * @param receiptUrl Receipt URL (if available)
     * @param receiptAccessKey Receipt access key for QR (if available)
     */
    fun emitTerminalPaymentResult(
        requestId: String,
        status: String,
        paymentId: String? = null,
        transactionId: String? = null,
        cardDetails: Map<String, String?>? = null,
        errorMessage: String? = null,
        receiptUrl: String? = null,
        receiptAccessKey: String? = null,
        outcomeEvidence: String? = null,
        /** D3: corre en cuanto [RemotePaymentInbox.persistResult] terminó (guardó, repitió al ganador o la libreta lo negó). */
        alGuardar: (() -> Unit)? = null,
    ) {
        try {
            val payload = JSONObject().apply {
                put("requestId", requestId)
                put("status", status)
                if (outcomeEvidence in setOf("PRE_AUTHORIZATION", "PROCESSOR_DECLINED")) put("outcomeEvidence", outcomeEvidence)
                put("paymentId", paymentId ?: JSONObject.NULL)
                put("transactionId", transactionId ?: JSONObject.NULL)
                put("errorMessage", errorMessage ?: JSONObject.NULL)
                if (cardDetails != null) {
                    put("cardDetails", JSONObject().apply {
                        cardDetails.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
                    })
                }
                if (receiptUrl != null || receiptAccessKey != null) {
                    put("receipt", JSONObject().apply {
                        put("receiptUrl", receiptUrl ?: JSONObject.NULL)
                        put("receiptAccessKey", receiptAccessKey ?: JSONObject.NULL)
                    })
                }
                put("completedAt", java.time.Instant.now().toString())
            }
            // Dinero: un resultado FINAL va a disco ANTES del socket. Si el proceso muere
            // entre ambos, la reentrega del mismo requestId reproduce este JSON.
            socketScope.launch {
                val persisted = try {
                    remotePaymentInbox.persistResult(requestId, payload.toString())
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Codex r3 #4 (D3): con la base fallando dos veces (guardar y releer), la excepción salía de este `launch` sin
                    // manejador y cerraba la app. No se manda NADA, ni el aviso de `timeout` (Codex r4 #1: ese aviso abre la ventana
                    // de 30 s del SERVIDOR, que puede liberar la venta antes de que llegue el aviso del banco). La bandeja sigue
                    // como estaba y la contesta la siguiente sonda o reentrega, como cuando no hay socket.
                    Timber.e(error, "❌ [Socket] No se pudo guardar el resultado de $requestId; no se manda nada, contesta la siguiente sonda")
                    return@launch
                } finally {
                    alGuardar?.invoke()
                }
                if (persisted == null) {
                    if (status == "timeout") {
                        // Incertidumbre es un AVISO, nunca un cierre de la bandeja/libreta.
                        // Sin él, el POS sigue cargando hasta agotar sus cinco minutos.
                        // Ventana de confirmación (16-sep): con este `timeout` el servidor mete
                        // la solicitud a su ventana de 30 s (`TIMED_OUT` + sobre del resultado);
                        // si el banco no la aprobó en ese plazo la libera como
                        // `FAILED/NO_EVIDENCE_AFTER_WINDOW`, y un `Payment` tardío la REABRE
                        // como cobro con dinero. Un resultado durable ya existente gana arriba
                        // y un resultado tardío conserva su requestId.
                        try {
                            socket?.emit("terminal:payment_result", JSONObject().apply {
                                put("requestId", requestId)
                                put("status", "timeout")
                                put("errorMessage", errorMessage ?: JSONObject.NULL)
                                put("completedAt", payload.getString("completedAt"))
                            })
                            Timber.i("📡 [Socket] Submitted uncertainty notice; request remains unresolved | requestId=$requestId")
                        } catch (error: Exception) {
                            Timber.e(error, "❌ Failed to notify uncertain terminal payment; request remains unresolved")
                        }
                        return@launch
                    }
                    Timber.w("⚠️ [Socket] Result not final or no durable inbox row | requestId=$requestId")
                    return@launch
                }
                emitPersistedTerminalPaymentResult(persisted)
                Timber.i("📡 [Socket] Emitted durable terminal:payment_result | requestId=$requestId | status=$status")
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit terminal:payment_result")
        }
    }

    /**
     * S1 (checkpoint 2 · N1): anuncia el intento ANTES de tocar el SDK y espera la decisión del servidor.
     * `terminal:payment_attempt_opened {requestId, attemptId}` con ACK; el ACK se lee ESTRICTAMENTE
     * ([DecisionDelVinculo.de]). Sin socket, sin ACK en [ATTEMPT_LINK_ACK_TIMEOUT_MS] o con cualquier error ⇒
     * [DecisionDelVinculo.Legacy] (cobrar sin vínculo, el camino certificado): un fallo aquí nunca bloquea el cobro ni
     * autoriza otro intento. La correlación es por OPERACIÓN (el `CompletableDeferred` de ESTE emit), no por ids en el ACK.
     * Cancelar la corrutina que espera deja el ACK tardío sin consumidor: se ignora.
     */
    suspend fun emitAttemptOpened(requestId: String, attemptId: String): DecisionDelVinculo {
        val s = socket ?: return DecisionDelVinculo.Legacy("sin socket")
        if (!s.connected()) return DecisionDelVinculo.Legacy("socket desconectado")
        val respuesta = kotlinx.coroutines.CompletableDeferred<Array<out Any?>>()
        return try {
            s.emit(
                "terminal:payment_attempt_opened",
                JSONObject().put("requestId", requestId).put("attemptId", attemptId),
                Ack { args -> respuesta.complete(args) },
            )
            val ack = kotlinx.coroutines.withTimeoutOrNull(ATTEMPT_LINK_ACK_TIMEOUT_MS) { respuesta.await() }
            val decision = DecisionDelVinculo.de(ack)
            Timber.i("🔗 [Socket] attempt_opened | requestId=%s attemptId=%s ⇒ %s", requestId, attemptId, decision)
            decision
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e(error, "❌ [Socket] terminal:payment_attempt_opened falló; se sigue por el camino legacy")
            DecisionDelVinculo.Legacy("error al emitir: ${error.message}")
        }
    }

    /**
     * Checkpoint 2: un `success` de bandeja que la LIBRETA ya dejó durable (S5/S6/replay, en su transacción) se emite tal
     * cual — el persist ocurrió antes, en [PaymentAttemptDao.aplicarVeredictoDelServidor]. Sin socket, no pasa nada: la
     * sonda y la reentrega contestan RESOLVED desde la bandeja.
     */
    fun emitDurableTerminalPaymentResult(finalResultJson: String) = emitPersistedTerminalPaymentResult(finalResultJson)

    private fun emitPersistedTerminalPaymentResult(finalResultJson: String) {
        try {
            socket?.emit("terminal:payment_result", JSONObject(finalResultJson))
        } catch (error: Exception) {
            Timber.e(error, "❌ Failed to replay durable terminal:payment_result")
        }
    }

    /**
     * 🔒 D26 (22-nov): murió una pantalla de cobro. En el scope de la app (la de la pantalla ya se canceló): primero [cerrarFilas] (lo
     * que esa pantalla sabe que dejó sin veredicto), después, si era un cobro del POS, se suelta la propiedad y se contesta como a una
     * sonda (`RemotePaymentInbox.probe`, la misma respuesta que daría la siguiente). Si la respuesta ya no es «viva» se manda al SERVIDOR
     * sin esperar a que pregunte: así la ranura se suelta en segundos aunque nadie cancele en la tablet. «Viva» no se manda: no hay nada
     * nuevo que decir. Sin socket no sale nada y la siguiente sonda la vuelve a pedir.
     */
    fun alMorirUnaPantallaDeCobro(requestId: String?, venueId: String?, cerrarFilas: suspend () -> Unit = {}) {
        socketScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { cerrarFilas() }
            } catch (error: Exception) {
                Timber.e(error, "❌ [D26] No se pudieron cerrar las filas de la pantalla que se fue")
            }
            val solicitud = requestId?.takeIf { it.isNotBlank() } ?: return@launch
            remotePaymentCoordinator.soltarPropiedad(solicitud)
            val venue = venueId?.takeIf { it.isNotBlank() } ?: run {
                Timber.w("🔓 [D26] La pantalla de %s se fue sin venue: se soltó la propiedad; contesta la siguiente sonda", solicitud)
                return@launch
            }
            try {
                val answer = remotePaymentCoordinator.probeSocketPaymentRequest(solicitud, venue)
                if (answer.disposition == com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE && answer.executionAlive) {
                    Timber.i("🔓 [D26] La pantalla de %s se fue con una llamada al SDK en vuelo: sigue viva hasta que regrese o venza el tope", solicitud)
                    return@launch
                }
                Timber.i("🔓 [D26] La pantalla de %s se fue: la terminal avisa %s sin esperar la sonda", solicitud, answer.disposition)
                socket?.emit("terminal:payment_probe_result", JSONObject().apply {
                    put("requestId", solicitud)
                    put("disposition", answer.disposition.name)
                    answer.finalResultJson?.let { put("finalResult", JSONObject(it)) }
                    ponerEstadoDeEjecucion(answer.executionAlive, answer.closedForExecution)
                })
                answer.finalResultJson?.let(::emitPersistedTerminalPaymentResult)
            } catch (error: Exception) {
                Timber.e(error, "❌ [D26] No se pudo contestar por la pantalla que se fue; la siguiente sonda la pide")
            }
        }
    }

    fun emitTerminalReceiptPrintResult(
        requestId: String,
        status: String,
        errorMessage: String? = null
    ) {
        try {
            socket?.emit("terminal:print_receipt_result", JSONObject().apply {
                put("requestId", requestId)
                put("status", status)
                put("errorMessage", errorMessage ?: JSONObject.NULL)
                put("completedAt", java.time.Instant.now().toString())
            })
            Timber.i("📡 [Socket] Emitted terminal:print_receipt_result | requestId=$requestId | status=$status")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit terminal:print_receipt_result")
        }
    }

    /**
     * ACK de una devolución pedida desde el POS.
     *
     * 🔴 `status` contesta "¿abrí la pantalla?" — `opened` o `rejected` —, NUNCA
     * "¿devolví el dinero?". Mandar aquí un éxito de dinero movido le diría al
     * cajero del POS que ya se devolvió algo que sigue sin devolverse.
     *
     * [amountCents] repite el importe con el que abrió: sin él, la caja sabe que esta terminal es de una versión que lo ignora.
     */
    fun emitTerminalRefundResult(
        requestId: String,
        status: String,
        errorMessage: String? = null,
        amountCents: Long? = null,
    ) {
        try {
            socket?.emit("terminal:refund_result", JSONObject().apply {
                put("requestId", requestId)
                put("status", status)
                amountCents?.let { put("amountCents", it) }
                put("errorMessage", errorMessage ?: JSONObject.NULL)
                put("completedAt", java.time.Instant.now().toString())
            })
            Timber.i("📡 [Socket] Emitted terminal:refund_result | requestId=$requestId | status=$status")
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to emit terminal:refund_result")
        }
    }

    // ========================================
    // Helper Extension Functions
    // ========================================

    /**
     * Convert JSONObject to Map<String, Any>
     */
    private fun JSONObject.toMap(): Map<String, Any> {
        val map = mutableMapOf<String, Any>()
        val iterator = keys()
        while (iterator.hasNext()) {
            val key = iterator.next() as String
            val value = this.opt(key) ?: continue
            map[key] = when (value) {
                is JSONObject -> value.toMap()
                is JSONArray -> value.toList()
                else -> value
            }
        }
        return map
    }

    /**
     * Convert JSONArray to List<Any>
     */
    private fun JSONArray.toList(): List<Any> {
        val list = mutableListOf<Any>()
        for (i in 0 until length()) {
            val value = get(i)
            list.add(when (value) {
                is JSONObject -> value.toMap()
                is JSONArray -> value.toList()
                else -> value
            })
        }
        return list
    }

    /**
     * Convert JSONArray to List<String>
     */
    private fun JSONArray.toStringList(): List<String> {
        val list = mutableListOf<String>()
        for (i in 0 until length()) {
            list.add(getString(i))
        }
        return list
    }
}
