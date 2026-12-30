package com.jaac.avoqado_tpv.core.data.realtime.events

/**
 * SocketEvent - Type-safe Socket.IO events
 *
 * Sealed class representing ALL possible Socket.IO events from server.
 * Pattern: Each event type corresponds to server events in
 * `avoqado-server/src/communication/sockets/types/index.ts`
 *
 * @see avoqado-server/src/communication/sockets/types/index.ts:SocketEventType
 */
sealed interface SocketEvent {

    // ========================================
    // Connection Events
    // ========================================

    data object Connected : SocketEvent
    data object Disconnected : SocketEvent

    /**
     * hz:518a5782:D7: el DUEÑO guardó el plano de mesas en el panel (mesa nueva, movida o quitada). El SERVIDOR lo avisa como
     * `floor_plan_updated` con una huella (`fingerprint`) que la TPV no necesita: Mesas vuelve a pedir el plano.
     */
    data object FloorPlanUpdated : SocketEvent
    data class ConnectionError(val message: String, val cause: Throwable? = null) : SocketEvent

    // ========================================
    // Authentication Events
    // ========================================

    data class AuthSuccess(
        val userId: String,
        val venueId: String,
        val role: String,
        val connectedAt: String
    ) : SocketEvent

    data class AuthError(val error: String, val message: String) : SocketEvent

    // ========================================
    // Room Events
    // ========================================

    data class RoomJoined(
        val success: Boolean,
        val roomType: String,
        val venueId: String,
        val tableId: String? = null,
        val orderId: String? = null
    ) : SocketEvent

    data class RoomLeft(
        val success: Boolean,
        val roomType: String,
        val venueId: String
    ) : SocketEvent

    // ========================================
    // Payment Events (CRITICAL for TPV)
    // ========================================

    data class PaymentInitiated(
        val paymentId: String,
        val amount: Int, // in cents
        val currency: String,
        val tableId: String?,
        val orderId: String?,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    data class PaymentProcessing(
        val paymentId: String,
        val amount: Int,
        val currency: String,
        val tableId: String?,
        val orderId: String?,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    data class PaymentCompleted(
        val paymentId: String,
        val amount: Int,
        val currency: String,
        val tableId: String?,
        val orderId: String?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class PaymentFailed(
        val paymentId: String,
        val amount: Int,
        val currency: String,
        val tableId: String?,
        val orderId: String?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    // ========================================
    // Crypto Payment Events (B4Bit Integration)
    // ========================================

    /**
     * 🪙 Crypto payment confirmed by B4Bit webhook.
     *
     * Emitted when customer successfully pays with crypto and the blockchain
     * transaction has been confirmed.
     *
     * **Handling:**
     * - Transition from AwaitingCryptoPayment → Success
     * - Play success sound
     * - Show receipt with blockchain transaction hash
     *
     * @param requestId B4Bit request ID for matching
     * @param paymentId Our internal payment ID
     * @param amount Amount in centavos
     * @param currency Fiat currency ("MXN")
     * @param txHash Blockchain transaction hash
     * @param cryptoAmount Amount in crypto (e.g., "0.00123")
     * @param cryptoCurrency Cryptocurrency used (e.g., "BTC", "ETH")
     * @param confirmations Number of blockchain confirmations
     * @param orderId Associated order ID (if any)
     * @param orderNumber Order number for display
     * @param receiptUrl Digital receipt URL
     * @param receiptAccessKey Receipt access key for QR
     * @param venueId Venue ID
     * @param timestamp ISO timestamp
     */
    data class CryptoPaymentConfirmed(
        val requestId: String,
        val paymentId: String,
        val amount: Int,
        val currency: String,
        val txHash: String,
        val cryptoAmount: String,
        val cryptoCurrency: String,
        val confirmations: Int?,
        val orderId: String?,
        val orderNumber: String?,
        val receiptUrl: String?,
        val receiptAccessKey: String?,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    /**
     * 🚫 Crypto payment failed or expired.
     *
     * Emitted when:
     * - Customer didn't pay before order expired
     * - Customer paid insufficient amount
     * - Other blockchain/gateway error
     *
     * **Handling:**
     * - Transition from AwaitingCryptoPayment → Error
     * - Show error message with retry option
     *
     * @param requestId B4Bit request ID for matching
     * @param paymentId Our internal payment ID (if available)
     * @param reason Failure reason (human-readable)
     * @param status B4Bit status code ("OC" = insufficient, "EX" = expired)
     * @param venueId Venue ID
     * @param timestamp ISO timestamp
     */
    data class CryptoPaymentFailed(
        val requestId: String,
        val paymentId: String?,
        val reason: String,
        val status: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    // ========================================
    // Terminal Payment Request (iOS → Backend → TPV via Socket.IO)
    // ========================================

    /**
     * Payment request received via Socket.IO from backend.
     * iOS app sent an HTTP request to backend, which forwards it here.
     * TPV processes the payment and sends result back via Socket.IO.
     *
     * @param requestId Unique request ID for matching response
     * @param amountCents Payment amount in cents
     * @param tipCents Tip amount in cents
     * @param rating Customer rating (1-5)
     * @param skipReview Whether to skip review/tip screens
     * @param orderId Associated order ID (null for fast payments)
     * @param senderDeviceName Name of the iOS device that sent the request
     * @param venueId Venue ID
     * @param timestamp ISO timestamp
     */
    data class TerminalPaymentRequest(
        val requestId: String,
        val amountCents: Long,
        val tipCents: Long,
        val rating: Int?,
        val skipReview: Boolean,
        val orderId: String?,
        val processedByStaffId: String?,
        val senderDeviceName: String?,
        val venueId: String,
        val timestamp: String,
        /** N0 (checkpoint 2): capacidad del servidor que entregó la solicitud; 0 cuando el payload no la trae. */
        val attemptLinkVersion: Int = 0,
    ) : SocketEvent

    /**
     * S5 (checkpoint 2 · N2): el servidor confirma que el webhook registró el dinero de ESTE intento y cerró la solicitud.
     * Llega DESPUÉS de que la libreta aplicó el veredicto: `registrado` dice si la fila ya pasó a REGISTRADO (o ya lo
     * estaba); si el SDK sigue dentro, la evidencia quedó guardada y la fila se reaplica al salir.
     */
    data class TerminalPaymentConfirmed(
        val requestId: String,
        val attemptId: String,
        val paymentId: String,
        val amountCents: Long,
        val tipCents: Long,
        val registrado: Boolean,
        /**
         * La liga del recibo digital que el servidor ya generó (`receipt.receiptUrl` / `receiptAccessKey`), para que el
         * ticket de la terminal salga con QR desde este aviso y no sólo cuando el REST propio la rellene 2-3 s después.
         * Nulas con un servidor anterior al 21-sep-2026 (aditivo).
         */
        val receiptUrl: String? = null,
        val receiptAccessKey: String? = null,
    ) : SocketEvent

    /**
     * Received when iOS user cancels a pending terminal payment.
     * TPV should only cancel if currentRequestId matches (idempotency).
     *
     * @param requestId The request ID to cancel (if it matches current payment)
     * @param reason Cancellation reason
     * @param timestamp ISO timestamp
     */
    data class TerminalPaymentCancel(
        val requestId: String?,
        val reason: String,
        val timestamp: String,
        /**
         * Disposición DURABLE con la que la terminal contestó (`ACCEPTED` · `ACTIVE` · `ALREADY_RESOLVED`),
         * o null si la publica un emisor que no decidió nada. La pantalla sólo puede decir «el POS canceló
         * este cobro» cuando la bandeja YA lo escribió: sin eso sería un aviso sobre un cobro que sigue vivo.
         */
        val disposition: String? = null,
    ) : SocketEvent

    /**
     * Receipt print request received via Socket.IO from backend.
     * Android app sends a receipt snapshot to backend, which forwards it here.
     */
    data class TerminalReceiptPrintRequest(
        val requestId: String,
        val receipt: Map<String, Any>,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    /**
     * Un POS pidió abrir en ESTA terminal la devolución de un cobro con tarjeta.
     *
     * 🔴 No es una orden de devolver: es "abre la pantalla de ese cobro". El
     * dinero se mueve sólo cuando alguien lo confirma en el aparato, y el
     * registro en Avoqado lo hace el flujo de reembolso de siempre.
     *
     * @param maxRefundableCents informativo para la pantalla; quien valida el
     *   monto de verdad es el servicio de reembolsos del server.
     * @param amountCents lo que se eligió en la caja, con la propina incluida (hz:15ec4b14:D7). Null = todo lo que queda.
     * @param tipRefundCents cuánto de eso es propina. Null = la reparte el SERVIDOR, como siempre.
     */
    data class TerminalRefundRequest(
        val requestId: String,
        val paymentId: String,
        val maxRefundableCents: Long,
        val reason: String?,
        val venueId: String,
        val timestamp: String,
        val amountCents: Long? = null,
        val tipRefundCents: Int? = null,
    ) : SocketEvent

    // ========================================
    // Order Events
    // ========================================

    data class OrderCreated(
        val orderId: String,
        val venueId: String,
        val tableId: String?,
        val status: String?,
        val items: List<Any>?,
        val total: Double?,
        val timestamp: String
    ) : SocketEvent

    data class OrderUpdated(
        val orderId: String,
        val venueId: String,
        val tableId: String?,
        val status: String?,
        val items: List<Any>?,
        val total: Double?,
        val timestamp: String
    ) : SocketEvent

    data class OrderStatusChanged(
        val orderId: String,
        val venueId: String,
        val tableId: String?,
        val status: String,
        val previousStatus: String?,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class OrderDeleted(
        val orderId: String,
        val venueId: String,
        val userId: String?,
        val timestamp: String
    ) : SocketEvent

    // ========================================
    // System Events
    // ========================================

    data class SystemAlert(
        val level: String, // 'info' | 'warning' | 'error' | 'critical'
        val title: String,
        val message: String,
        val targetRoles: List<String>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class VenueUpdate(
        val type: String, // 'user_connected' | 'user_disconnected'
        val userId: String,
        val role: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    data class TableStatusChange(
        val type: String, // 'user_joined_table' | 'user_left_table'
        val userId: String,
        val role: String,
        val tableId: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    // ========================================
    // Notification Events
    // ========================================

    data class NotificationNew(
        val notificationId: String,
        val recipientId: String,
        val type: String,
        val title: String,
        val message: String,
        val priority: String, // 'LOW' | 'NORMAL' | 'HIGH'
        val isRead: Boolean,
        val actionUrl: String?,
        val actionLabel: String?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class NotificationRead(
        val notificationId: String,
        val recipientId: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    data class NotificationDeleted(
        val notificationId: String,
        val recipientId: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    data class NotificationCountUpdated(
        val action: String, // 'increment' | 'decrement'
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    // ========================================
    // TPV Admin Commands (Enterprise Command System)
    // ========================================

    /**
     * Remote command sent from dashboard to this terminal
     * @see avoqado-server/src/services/tpv/command-execution.service.ts:CommandPayload
     */
    data class TPVCommand(
        val terminalId: String,
        val commandId: String, // Unique command ID for ACK tracking
        val correlationId: String, // For linking request/response
        val commandType: String, // TpvCommandType enum value
        val payload: Map<String, Any>?,
        val requiresPin: Boolean, // Whether PIN verification is needed
        val priority: String, // LOW | NORMAL | HIGH | CRITICAL
        val expiresAt: String, // ISO 8601 - Command expiration time
        val requestedBy: String, // User ID who sent the command
        val requestedByName: String?, // Display name of requester
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null,
        // Segundos que le quedan según el servidor: la caducidad se mide con esto, no con el
        // reloj de pared de la terminal (ver CommandExpiry). Null en servidores viejos.
        val expiresInSeconds: Long? = null
    ) : SocketEvent

    /**
     * Command cancelled by admin before execution
     * @see avoqado-server event: tpv_command_cancelled
     */
    data class TPVCommandCancelled(
        val terminalId: String,
        val commandId: String,
        val correlationId: String,
        val cancelledBy: String, // User ID who cancelled
        val reason: String?, // Cancellation reason
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    /**
     * Response to a command (legacy - kept for backwards compatibility)
     */
    data class TPVCommandResponse(
        val terminalId: String,
        val commandType: String,
        val status: String, // 'success' | 'failed' | 'timeout'
        val message: String?,
        val executedAt: String,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class TPVStatusUpdate(
        val terminalId: String,
        val status: String, // 'ONLINE' | 'OFFLINE' | 'MAINTENANCE' | 'DISABLED'
        val lastHeartbeat: String?,
        val version: String?,
        val ipAddress: String?,
        val systemInfo: Map<String, Any>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    // ========================================
    // Inventory Real-time Events (NEW)
    // ========================================

    data class InventoryLowStock(
        val rawMaterialId: String,
        val rawMaterialName: String,
        val currentStock: Double,
        val unit: String,
        val threshold: Double?,
        val batchInfo: Map<String, Any>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class InventoryOutOfStock(
        val rawMaterialId: String,
        val rawMaterialName: String,
        val currentStock: Double,
        val unit: String,
        val threshold: Double?,
        val batchInfo: Map<String, Any>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class InventoryUpdated(
        val rawMaterialId: String,
        val rawMaterialName: String,
        val currentStock: Double,
        val unit: String,
        val threshold: Double?,
        val batchInfo: Map<String, Any>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    // ========================================
    // Menu & Product Real-time Events (NEW)
    // ========================================

    data class MenuUpdated(
        val updateType: String, // 'FULL_REFRESH' | 'PARTIAL_UPDATE'
        val categoryIds: List<String>?, // Categories affected (if partial)
        val productIds: List<String>?, // Products affected (if partial)
        val reason: String, // 'PRICE_CHANGE' | 'AVAILABILITY_CHANGE' | 'ITEM_ADDED' | 'ITEM_REMOVED' | 'CATEGORY_UPDATED'
        val updatedBy: String?, // User ID who made the change
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class MenuItemCreated(
        val itemId: String,
        val itemName: String,
        val sku: String?,
        val categoryId: String?,
        val categoryName: String?,
        val price: Double?,
        val available: Boolean?,
        val imageUrl: String?,
        val description: String?,
        val modifierGroupIds: List<String>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class MenuItemUpdated(
        val itemId: String,
        val itemName: String,
        val sku: String?,
        val categoryId: String?,
        val categoryName: String?,
        val price: Double?,
        val available: Boolean?,
        val imageUrl: String?,
        val description: String?,
        val modifierGroupIds: List<String>?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class MenuItemDeleted(
        val itemId: String,
        val itemName: String,
        val sku: String?,
        val categoryId: String?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class MenuItemAvailabilityChanged(
        val itemId: String,
        val itemName: String,
        val available: Boolean,
        val previousAvailability: Boolean,
        val reason: String?, // 'OUT_OF_STOCK' | 'MANUAL' | 'TIME_BASED' | 'INVENTORY_DEPLETION'
        val affectedOrders: List<String>?, // Order IDs that might be affected
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class ProductPriceChanged(
        val productId: String,
        val productName: String,
        val sku: String,
        val oldPrice: Double,
        val newPrice: Double,
        val priceChange: Double, // Absolute difference
        val priceChangePercent: Double, // Percentage change
        val categoryId: String,
        val categoryName: String,
        val updatedBy: String?, // User ID who made the change
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class MenuCategoryUpdated(
        val categoryId: String,
        val categoryName: String,
        val action: String, // 'CREATED' | 'UPDATED' | 'DELETED' | 'ENABLED' | 'DISABLED' | 'REORDERED'
        val displayOrder: Int?,
        val active: Boolean?,
        val parentId: String?,
        val affectedItemCount: Int?, // Number of products in category
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class MenuCategoryDeleted(
        val categoryId: String,
        val categoryName: String,
        val action: String, // Always 'DELETED'
        val displayOrder: Int?,
        val active: Boolean?,
        val parentId: String?,
        val affectedItemCount: Int?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    // ========================================
    // Hardware Events (NEW)
    // ========================================

    data class PrinterStatus(
        val terminalId: String,
        val printerType: String, // 'THERMAL' | 'RECEIPT' | 'KITCHEN'
        val status: String, // 'ONLINE' | 'OFFLINE' | 'PAPER_LOW' | 'PAPER_OUT' | 'ERROR'
        val errorMessage: String?,
        val lastPrintedAt: String?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class CardReaderStatus(
        val terminalId: String,
        val readerType: String, // 'CONTACTLESS' | 'CHIP' | 'MAGNETIC'
        val status: String, // 'READY' | 'READING' | 'ERROR' | 'DISCONNECTED'
        val errorMessage: String?,
        val lastReadAt: String?,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    data class PeripheralError(
        val terminalId: String,
        val peripheralType: String, // 'PRINTER' | 'CARD_READER' | 'CASH_DRAWER' | 'SCANNER' | 'OTHER'
        val errorCode: String,
        val errorMessage: String,
        val severity: String, // 'low' | 'medium' | 'high' | 'critical'
        val recoverable: Boolean,
        val venueId: String,
        val timestamp: String,
        val metadata: Map<String, Any>? = null
    ) : SocketEvent

    // ========================================
    // TPV Messages (Dashboard → Terminal)
    // ========================================

    /**
     * Message received from dashboard (announcement, survey, or action).
     * @see avoqado-server event: tpv_message
     */
    data class TpvMessageReceived(
        val messageId: String,
        val type: String,        // ANNOUNCEMENT | SURVEY | ACTION
        val title: String,
        val body: String,
        val priority: String,    // LOW | NORMAL | HIGH | URGENT
        val requiresAck: Boolean,
        val surveyOptions: List<String>?,
        val surveyMultiSelect: Boolean,
        val actionLabel: String?,
        val actionType: String?,
        val expiresAt: String?,
        val createdByName: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    /**
     * Message cancelled by dashboard admin.
     * @see avoqado-server event: tpv_message_cancelled
     */
    data class TpvMessageCancelled(
        val messageId: String,
        val venueId: String,
        val timestamp: String
    ) : SocketEvent

    // ========================================
    // SIM Custody (PlayTelecom chain-of-custody, plan §1.8)
    // ========================================

    /** Backend: 'sim-custody.assigned-to-promoter' — Supervisor assigned N new SIMs. */
    data class SimCustodyAssignedToPromoter(
        val targetStaffId: String,
        val count: Int? = null
    ) : SocketEvent

    /** Backend: 'sim-custody.recollected-from-promoter' — Supervisor reclaimed one. */
    data class SimCustodyRecollectedFromPromoter(
        val targetStaffId: String,
        val serialNumber: String? = null
    ) : SocketEvent

    // ========================================
    // Sale Verification Review (PlayTelecom / Walmart documentation flow)
    // ========================================

    /**
     * Backend: 'sale-verification.reviewed' — Back-office (dashboard) approved or rejected
     * the photo documentation for a sale. Emitted to the promoter (staffId) so their TPV
     * refreshes "Mis Ventas" in real time and shows the green/red badge.
     *
     * @param status One of "COMPLETED" (approved) or "FAILED" (rejected)
     */
    data class SaleVerificationReviewed(
        val saleVerificationId: String,
        val paymentId: String?,
        val status: String,
        val reviewedAt: String?,
        val reviewNotes: String?,
        val rejectionReasons: List<String>?,
        val reviewedBy: String?
    ) : SocketEvent

    // ========================================
    // Error Events
    // ========================================

    data class Error(
        val correlationId: String?,
        val error: String,
        val statusCode: Int?,
        val message: String? = null
    ) : SocketEvent

    data class RateLimitExceeded(
        val error: String,
        val message: String
    ) : SocketEvent
}
