package com.jaac.avoqado_tpv.features.payment.domain.model

import java.math.BigDecimal

/**
 * Contexto unificado de pago que funciona para fast payment y order payment.
 *
 * Esta sealed class encapsula AMBOS escenarios de pago en la app:
 * 1. Fast Payment: Pago directo sin orden (como Square Quick Sale)
 * 2. Order Payment: Pago para una orden existente (como Toast full service)
 *
 * **Ventajas:**
 * - Type-safe: Compiler garantiza exhaustive when
 * - Single interface: PaymentViewModel no distingue entre tipos
 * - Extensible: Fácil agregar nuevos tipos (split payment, refund, etc.)
 *
 * **Uso actual:**
 * Solo FastPayment está implementado. OrderPayment está listo para cuando
 * se implemente la feature de "crear orden".
 */
sealed class PaymentContext {
    abstract val venueId: String
    abstract val staffId: String
    abstract val queueClaimToken: String?
    abstract val shiftId: String? // 🆕 CRITICAL: Shift ID for cash reconciliation (Square/Toast pattern, null = no shift validation bypass)
    abstract val shiftMembership: String?
    abstract val localShiftSessionId: String?
    abstract val cashDrawerSessionId: String?
    abstract val amount: BigDecimal
    abstract val tip: BigDecimal
    abstract val rating: Int? // 🆕 Optional rating from user (1-5 stars, null if skipped)

    // ⭐ PROVIDER-AGNOSTIC MERCHANT TRACKING (2025-01-11)
    // ✅ NULLABLE: null for cash payments (proper reconciliation separation)
    abstract val merchantAccountId: String?  // 🆕 PRIMARY: Merchant account ID (null = cash payment, no processor)
    abstract val blumonSerialNumber: String // ⚠️ LEGACY: Blumon-specific serial (deprecated, kept for fallback)

    // ⭐ Device Serial Number for Terminal attribution (2026-01-08)
    // Links payment to the Terminal that processed it (for device-based reporting)
    // This is the Terminal.serialNumber (e.g., "AVQD-2841548417"), NOT blumonSerialNumber
    abstract val deviceSerialNumber: String?

    // 🛡️ IDEMPOTENCY KEY (2026-04-08) — Stripe/Square/Toast pattern
    // UUID v4 generated ONCE per logical payment attempt in the ViewModel and
    // propagated here. Used by the backend to dedupe retries atomically via
    // @@unique([venueId, idempotencyKey]). Nullable for refunds (which have
    // their own type-based dedup) and for contexts that predate this feature.
    abstract val idempotencyKey: String?

    // POS→TPV arbitration link — closes the TerminalPaymentRequest row server-side
    abstract val terminalPaymentRequestId: String?

    /**
     * Fast Payment: Pago directo sin orden existente.
     *
     * El backend creará automáticamente una orden virtual con:
     * - orderNumber: últimos 8 dígitos del timestamp
     * - No items
     * - status: CONFIRMED + PAID
     *
     * **Cuándo usar:**
     * - Usuario solo quiere cobrar un monto (ej. $50.00)
     * - No hay orden previa creada
     * - Flujo rápido similar a Square Terminal Quick Sale
     *
     * **Endpoint backend:**
     * POST /tpv/venues/{venueId}/fast
     *
     * @param venueId ID del venue actual (de AuthContext)
     * @param staffId ID del staff que procesa el pago (de AuthContext)
     * @param amount Monto total del pago en pesos (ej. 50.00)
     * @param tip Propina opcional en pesos (default: 0.00)
     */
    data class FastPayment(
        override val venueId: String,
        override val staffId: String,
        override val shiftId: String? = null, // 🆕 CRITICAL: Shift ID for reconciliation (required for production, null for testing)
        override val amount: BigDecimal,
        override val tip: BigDecimal = BigDecimal.ZERO,
        override val rating: Int? = null, // 🆕 Optional rating (1-5 stars, null if skipped)
        override val merchantAccountId: String?, // ✅ NULLABLE: null for cash (no processor, proper reconciliation)
        override val blumonSerialNumber: String = "", // ⚠️ LEGACY: Blumon serial (deprecated)
        override val deviceSerialNumber: String? = null, // ⭐ Terminal attribution (2026-01-08)
        override val idempotencyKey: String? = null, // 🛡️ Idempotency key (2026-04-08)
        override val terminalPaymentRequestId: String? = null, // 📡 POS→TPV arbitration link
        // 📸 PRE-PAYMENT VERIFICATION (2025-01-14)
        // Order reference generated ONCE when entering VerifyingPrePayment state
        // Ensures Firebase photos match the order number created in backend
        val orderReference: String? = null, // e.g., "87654321"
        // Firebase Storage URLs of verification photos (uploaded before payment)
        val verificationPhotos: List<String> = emptyList(),
        // Scanned barcodes from verification screen
        val verificationBarcodes: List<String> = emptyList(),
        // 💸 Blumon Operation Number (2025-12-16) - For refunds without webhook
        // This comes from response.operation in SaleIccResponse
        val blumonOperationNumber: Int? = null,
        // 📸 NON-BLOCKING PROOF-OF-SALE (2026-03-10)
        val isPortabilidad: Boolean = false,
        val serialNumbers: List<String> = emptyList(), // ICCID(s) from scanned SIMs
        val isOfflineReplay: Boolean = false,
        /** Epoch ms en que la venta entró a la cola (`QueuedPayment.createdAt`); sólo lo llena el replay. Lealtad: hora de la venta. */
        val createdAtLocal: Long? = null,
        /**
         * D7 (encargo a25cd7): epoch ms en que se ABRIÓ el intento de tarjeta (`payment_attempts.created_at`). Sólo lo llena la
         * recuperación de la libreta (`LedgerApprovalRecovery`): el servidor lo usa para avisar si en Pago rápido se cobró lo mismo
         * en efectivo mientras esta tarjeta estaba por confirmar. Nunca cambia el cobro.
         */
        val capturadoEnAparato: Long? = null,
        override val queueClaimToken: String? = null,
        override val shiftMembership: String? = "UNKNOWN",
        override val localShiftSessionId: String? = null,
        override val cashDrawerSessionId: String? = null,
    ) : PaymentContext()

    /**
     * Order Payment: Pago para una orden existente.
     *
     * La orden ya tiene:
     * - Items (productos)
     * - Subtotal, tax, total calculados
     * - orderNumber generado
     *
     * El pago se vincula a esa orden y marca como PAID.
     *
     * **Cuándo usar:**
     * - Usuario creó orden con productos
     * - Orden ya existe en backend con status PENDING
     * - Flujo full service similar a Toast POS
     *
     * **Endpoint backend:**
     * POST /tpv/venues/{venueId}/orders/{orderId}
     *
     * **NOTA:** Esta feature NO está implementada todavía.
     * El código está listo para cuando se implemente.
     *
     * @param venueId ID del venue actual
     * @param staffId ID del staff que procesa el pago
     * @param orderId ID de la orden existente (REQUERIDO)
     * @param amount Monto total del pago (debe coincidir con order.total)
     * @param tip Propina opcional
     */
    data class OrderPayment(
        override val venueId: String,
        override val staffId: String,
        override val shiftId: String? = null, // 🆕 CRITICAL: Shift ID for reconciliation (required for production, null for testing)
        val orderId: String,
        override val amount: BigDecimal,
        override val tip: BigDecimal = BigDecimal.ZERO,
        override val rating: Int? = null, // 🆕 Optional rating (1-5 stars, null if skipped)
        override val merchantAccountId: String?, // ✅ NULLABLE: null for cash (no processor, proper reconciliation)
        override val blumonSerialNumber: String = "", // ⚠️ LEGACY: Blumon serial (deprecated)
        override val deviceSerialNumber: String? = null, // ⭐ Terminal attribution (2026-01-08)
        override val idempotencyKey: String? = null, // 🛡️ Idempotency key (2026-04-08)
        override val terminalPaymentRequestId: String? = null, // 📡 POS→TPV arbitration link
        // ⭐ SPLIT PAYMENT FIELDS
        val splitType: SplitType = SplitType.FULLPAYMENT,
        val paidProductIds: List<String> = emptyList(), // Product IDs for PERPRODUCT mode
        val equalPartsPartySize: Int? = null, // Total people for EQUALPARTS mode
        val equalPartsPayedFor: Int? = null, // How many parts being paid now
        // 💸 Blumon Operation Number (2025-12-16) - For refunds without webhook
        // This comes from response.operation in SaleIccResponse
        val blumonOperationNumber: Int? = null,
        // 📸 NON-BLOCKING PROOF-OF-SALE (2026-03-10)
        val isPortabilidad: Boolean = false,
        val serialNumbers: List<String> = emptyList(),
        val isOfflineReplay: Boolean = false,
        /** Epoch ms en que la venta entró a la cola (`QueuedPayment.createdAt`); sólo lo llena el replay. Lealtad: hora de la venta. */
        val createdAtLocal: Long? = null,
        /** Epoch ms en que se ABRIÓ el intento de tarjeta; sólo lo llena la recuperación de la libreta (`LedgerApprovalRecovery`). */
        val capturadoEnAparato: Long? = null,
        override val queueClaimToken: String? = null,
        override val shiftMembership: String? = "UNKNOWN",
        override val localShiftSessionId: String? = null,
        override val cashDrawerSessionId: String? = null,
    ) : PaymentContext()

    /**
     * Refund Payment: Devolución de un pago existente.
     *
     * Procesa un reembolso al cliente por un pago previamente completado.
     * Usa TransType.REFUND con el SDK de Blumon.
     *
     * **Flujo Square Pattern:**
     * 1. Usuario navega a historial de pagos (PaymentsScreen)
     * 2. Selecciona un pago → ve detalles (PaymentDetailBottomSheet)
     * 3. Toca "Reembolso" → confirma monto/razón (RefundConfirmationScreen)
     * 4. SDK procesa con TransType.REFUND → Dinero regresa al cliente
     *
     * **Multi-Merchant Critical:**
     * ⚠️ El reembolso DEBE usar el mismo merchantAccountId del pago original.
     * MultiMerchantSDKManager debe cambiar al merchant correcto ANTES de procesar.
     *
     * **Endpoint backend:**
     * POST /tpv/venues/{venueId}/refunds
     *
     * @param venueId ID del venue actual
     * @param staffId ID del staff que procesa el reembolso
     * @param shiftId ID del turno actual (para reconciliación)
     * @param amount Monto a reembolsar (puede ser menor que original para parcial)
     * @param originalPaymentId ID del pago original siendo reembolsado
     * @param originalOrderId ID de la orden original (si aplica)
     * @param originalTotalAmount Monto total del pago original (para validación)
     * @param refundReason Razón del reembolso
     * @param merchantAccountId MUST match original payment (multi-merchant routing)
     * @param blumonSerialNumber Terminal serial for SDK initialization
     * @param originalOperationNumber CRITICAL: Blumon operation number for CancelIcc (from webhook)
     */
    data class RefundPayment(
        override val venueId: String,
        override val staffId: String,
        override val shiftId: String? = null,
        override val amount: BigDecimal, // Monto a reembolsar (puede ser parcial)
        override val tip: BigDecimal = BigDecimal.ZERO, // Tip to refund (usually 0 for partial, original tip for full)
        override val rating: Int? = null, // Not used for refunds
        override val merchantAccountId: String?, // ⚠️ CRITICAL: MUST match original payment!
        override val blumonSerialNumber: String, // ⚠️ REQUIRED: For SDK merchant switch
        override val deviceSerialNumber: String? = null, // ⭐ Terminal attribution (2026-01-08)
        override val idempotencyKey: String? = null, // 🛡️ El servidor la mete en su huella de idempotencia (Fase 0, 3-sep-2026): con ella un reintento NO duplica; sin ella no hay deduplicación
        override val terminalPaymentRequestId: String? = null, // 📡 POS→TPV arbitration link

        // Refund-specific fields
        val originalPaymentId: String, // Payment being refunded
        val originalOrderId: String?, // Order (if order payment, null for fast payment)
        val originalTotalAmount: BigDecimal, // Original payment total (for validation)
        val refundReason: RefundReason, // Why the refund is being processed
        val isPartialRefund: Boolean = false, // True if refunding less than original amount

        // 🎫 CRITICAL: Blumon Operation Number (2025-12-XX)
        // This is passed as operationID to CancelIccUseCase
        // Without this, Blumon cannot identify which transaction to cancel/refund
        //
        // ⚠️ IMPORTANT: This is the OPERATION NUMBER (small int like 75656), NOT referenceNumber!
        // referenceNumber (12-digit SDK value like "195978383755") exceeds Integer.MAX_VALUE
        // operationNumber comes from Blumon webhook (processorData.blumonOperationNumber)
        val originalOperationNumber: Int, // e.g., 75656 (fits in Integer)

        /** La referencia del cobro original; si lo cobró el motor propio, su folio (32 hex). */
        val originalReferenceNumber: String? = null,
        /** Lo que ese cobro ya tiene devuelto en el SERVIDOR. */
        val alreadyRefunded: BigDecimal = BigDecimal.ZERO,

        /**
         * Optional tip portion of the refund (in cents) the caller wants booked
         * against `Payment.tipAmount` instead of `Payment.amount`.
         *
         *   - null   → backend default: proportional split sale/tip.
         *   - 0      → refund 100% from sale; staff tip ledger stays intact.
         *   - amount → refund booked as tip-only.
         *
         * **This does NOT affect Blumon.** Blumon always refunds the full
         * requested amount to the cardholder. This only drives internal
         * accounting (shift totals, reports).
         */
        val tipRefundCents: Int? = null,
        override val queueClaimToken: String? = null,
        override val shiftMembership: String? = "UNKNOWN",
        override val localShiftSessionId: String? = null,
        override val cashDrawerSessionId: String? = null,
    ) : PaymentContext() {

        /**
         * Validate refund amount doesn't exceed original
         */
        fun isValidRefundAmount(): Boolean {
            return amount <= originalTotalAmount && amount > BigDecimal.ZERO
        }

        /**
         * Calculate remaining refundable amount
         * (Used for partial refunds - in future, track already refunded amounts)
         */
        fun getRemainingRefundable(): BigDecimal {
            return originalTotalAmount - amount
        }
    }

    /**
     * AngelPay Payment: Pago procesado via AngelPay app-to-app Intent en terminales Nexgo.
     *
     * A diferencia de Blumon (SDK integrado), AngelPay se invoca como app externa
     * via Android Intent. Los datos de tarjeta los devuelve la app de AngelPay.
     *
     * **Flujo:**
     * 1. TPV construye Intent con DO_SALE action + TransactionRequest JSON
     * 2. AngelPay app procesa el pago (EMV, NFC, etc.)
     * 3. AngelPay devuelve resultado via onActivityResult
     * 4. TPV registra en backend usando este PaymentContext
     *
     * **Endpoint backend:**
     * POST /tpv/venues/{venueId}/fast (para fast payments)
     * POST /tpv/venues/{venueId}/orders/{orderId} (para order payments)
     *
     * @param venueId ID del venue actual
     * @param staffId ID del staff que procesa el pago
     * @param shiftId ID del turno actual
     * @param amount Monto total del pago
     * @param tip Propina
     * @param cardDetails Detalles de tarjeta (del resultado de AngelPay)
     * @param authorizationCode Codigo de autorizacion de AngelPay
     * @param referenceNumber Numero de referencia de AngelPay
     * @param angelPayTransactionId ID unico de transaccion de AngelPay
     * @param orderId ID de orden existente (null para fast payment)
     */
    data class AngelPayPayment(
        override val venueId: String,
        override val staffId: String,
        override val shiftId: String? = null,
        override val amount: BigDecimal,
        override val tip: BigDecimal = BigDecimal.ZERO,
        override val rating: Int? = null,
        override val merchantAccountId: String? = null,
        override val blumonSerialNumber: String = "",
        override val deviceSerialNumber: String? = null,
        override val idempotencyKey: String? = null, // 🛡️ Idempotency key (2026-04-08)
        override val terminalPaymentRequestId: String? = null, // 📡 POS→TPV arbitration link
        val cardDetails: CardDetails? = null,
        val authorizationCode: String = "",
        val referenceNumber: String = "",
        val angelPayTransactionId: String? = null,
        val orderId: String? = null,
        val orderNumber: String? = null,
        // 📸 NON-BLOCKING PROOF-OF-SALE (serialized inventory / SIM) — additive, default off.
        // Photos are NOT carried here (mirrors Blumon: they're POSTed separately,
        // post-payment, via the proof-of-sale endpoint keyed by paymentId). Only
        // isPortabilidad/serialNumbers ride on the payment record itself, so the
        // SaleVerification created at record time already has the ICCID.
        val isPortabilidad: Boolean = false,
        val serialNumbers: List<String> = emptyList(),
        val isOfflineReplay: Boolean = false,
        /** Epoch ms en que la venta entró a la cola (`QueuedPayment.createdAt`); sólo lo llena el replay. Lealtad: hora de la venta. */
        val createdAtLocal: Long? = null,
        /**
         * D7 (encargo a25cd7): epoch ms en que se ABRIÓ el intento de tarjeta (`payment_attempts.created_at`). Sólo lo llena la
         * recuperación de la libreta (`LedgerApprovalRecovery`): el servidor lo usa para avisar si en Pago rápido se cobró lo mismo
         * en efectivo mientras esta tarjeta estaba por confirmar. Nunca cambia el cobro.
         */
        val capturadoEnAparato: Long? = null,
        override val queueClaimToken: String? = null,
        override val shiftMembership: String? = "UNKNOWN",
        override val localShiftSessionId: String? = null,
        override val cashDrawerSessionId: String? = null,
    ) : PaymentContext()
}

/**
 * Reasons for processing a refund
 *
 * Following PCI compliance and payment processor requirements,
 * refunds should have documented reasons.
 */
enum class RefundReason(val displayName: String, val description: String) {
    /**
     * Customer requested the refund
     * Most common reason - customer changed mind, dissatisfied, etc.
     */
    CUSTOMER_REQUEST("Solicitud del cliente", "El cliente solicitó el reembolso"),

    /**
     * Duplicate charge was made
     * Technical issue - customer was charged twice for same transaction
     */
    DUPLICATE_CHARGE("Cargo duplicado", "Se cobró dos veces por error"),

    /**
     * Product or service was defective
     * Quality issue - item damaged, wrong order, service not provided
     */
    PRODUCT_ISSUE("Problema con producto/servicio", "Producto defectuoso o servicio no cumplido"),

    /**
     * Incorrect amount was charged
     * Pricing error - wrong price, wrong items, calculation error
     */
    INCORRECT_AMOUNT("Monto incorrecto", "Se cobró un monto erróneo"),

    /**
     * Fraud or unauthorized transaction
     * Security issue - requires additional verification
     */
    FRAUD_SUSPECTED("Fraude sospechado", "Transacción no autorizada o fraudulenta"),

    /**
     * Other reason not listed
     * Catch-all - should include notes for audit trail
     */
    OTHER("Otro motivo", "Otra razón no especificada");

    companion object {
        fun fromString(value: String): RefundReason {
            return values().find { it.name.equals(value, ignoreCase = true) } ?: OTHER
        }
    }
}

/** Copia sólo la pertenencia capturada; montos, autor, llave y contrato de la venta no cambian. */
fun PaymentContext.withShiftBelonging(b: com.jaac.avoqado_tpv.features.shift.domain.ShiftBelonging): PaymentContext = when (this) {
    is PaymentContext.FastPayment -> copy(shiftMembership = b.kind, localShiftSessionId = b.localSessionId,
        cashDrawerSessionId = b.cashDrawerSessionId, shiftId = if (b.kind == "UNKNOWN") shiftId else b.serverShiftId)
    is PaymentContext.OrderPayment -> copy(shiftMembership = b.kind, localShiftSessionId = b.localSessionId,
        cashDrawerSessionId = b.cashDrawerSessionId, shiftId = if (b.kind == "UNKNOWN") shiftId else b.serverShiftId)
    is PaymentContext.AngelPayPayment -> copy(shiftMembership = b.kind, localShiftSessionId = b.localSessionId,
        cashDrawerSessionId = b.cashDrawerSessionId, shiftId = if (b.kind == "UNKNOWN") shiftId else b.serverShiftId)
    is PaymentContext.RefundPayment -> copy(shiftMembership = b.kind, localShiftSessionId = b.localSessionId,
        cashDrawerSessionId = b.cashDrawerSessionId, shiftId = b.serverShiftId)
}

/** Sólo transporte de la reserva de cola; no cambia la captura ni se usa como identidad financiera. */
fun PaymentContext.withQueueClaimToken(token: String?): PaymentContext = if (queueClaimToken == token) this else when (this) {
    is PaymentContext.FastPayment -> copy(queueClaimToken = token)
    is PaymentContext.OrderPayment -> copy(queueClaimToken = token)
    is PaymentContext.AngelPayPayment -> copy(queueClaimToken = token)
    is PaymentContext.RefundPayment -> copy(queueClaimToken = token)
}

/**
 * El mismo cobro como venta suelta: sólo para la cuenta que ya no existe en ninguna sucursal (`ORDER_NOT_FOUND`). Conserva la llave, el importe,
 * la propina y la caja; lo único que se pierde es el vínculo con la cuenta. La misma caída que hace la cola (`PaymentSyncWorker`).
 */
internal fun PaymentContext.OrderPayment.comoVentaSuelta() = PaymentContext.FastPayment(
    venueId = venueId, staffId = staffId, shiftId = shiftId, amount = amount, tip = tip, rating = rating,
    merchantAccountId = merchantAccountId, blumonSerialNumber = blumonSerialNumber, deviceSerialNumber = deviceSerialNumber,
    idempotencyKey = idempotencyKey, terminalPaymentRequestId = terminalPaymentRequestId, blumonOperationNumber = blumonOperationNumber,
    isPortabilidad = isPortabilidad, serialNumbers = serialNumbers, isOfflineReplay = isOfflineReplay, createdAtLocal = createdAtLocal,
    capturadoEnAparato = capturadoEnAparato, queueClaimToken = queueClaimToken, shiftMembership = shiftMembership,
    localShiftSessionId = localShiftSessionId, cashDrawerSessionId = cashDrawerSessionId,
)
