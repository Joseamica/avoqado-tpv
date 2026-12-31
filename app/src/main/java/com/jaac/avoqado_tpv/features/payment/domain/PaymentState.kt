package com.jaac.avoqado_tpv.features.payment.domain

import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFlowOrigin

/**
 * 💵 D2 «Cobrar sin red» (21-oct-2026): lo que se lee bajo «Tarjeta» cuando el cobro sólo puede ir en
 * efectivo — sin red, con las cuentas de pago sin poder verificarse o con una venta guardada en la
 * terminal. Es un estado normal, no un error: nunca en rojo. Lo comparten Blumon y AngelPay.
 */
const val MOTIVO_SIN_TARJETA = "Necesita internet. Cobra en efectivo; la venta se guarda en la terminal."

/** hz:24d26862:D6: la terminal no tiene ninguna cuenta de pago. No es falta de red: el efectivo se cobra como siempre. */
const val MOTIVO_SIN_CUENTA = "Esta terminal no tiene cuenta para cobrar con tarjeta. Cobra en efectivo."

/** Una venta de $0 hecha en la terminal (el regalo de una SIM) no va al banco: se cierra en efectivo, como en la PAX. */
const val MOTIVO_MONTO_CERO = "Una venta de \$0 se registra en efectivo."

/** hz:nube0000:nac9e359: el efectivo de Pago rápido o de una cuenta quedó en la cola. Cierto sin red, con el SERVIDOR mudo y con un error suyo. */
const val EFECTIVO_EN_COLA = "El cobro se guardó en la terminal y se sube solo: no lo cobres otra vez."

/** Una venta guardada que la cola ya no sube sola. */
const val VENTA_POR_REVISAR = "Venta guardada: necesita revisión. Pide apoyo al gerente."

/**
 * Immutable retry context - preserves all transaction data for smart retry.
 *
 * **Philosophy (Toast/Square/Stripe Pattern):**
 * When a payment fails, the user should NEVER lose their entered data.
 * Professional POS systems preserve amount, tip, rating, and merchant selection.
 *
 * **Used for:**
 * - Smart retry (go back to DetectingCard, not EnteringAmount)
 * - Error recovery (preserve context when card times out)
 * - State restoration (maintain flow continuity)
 *
 * **NOTE:** This is different from `PaymentContext` in domain/model which represents
 * the full payment request context (venueId, staffId, orderId). `RetryContext` only
 * preserves user-entered form data for retry purposes.
 *
 * @param amount Payment amount in decimal format (e.g., "500.00")
 * @param tipAmount Tip amount in decimal format (e.g., "50.00", "0" if no tip)
 * @param rating User rating (1-5 stars, null if skipped)
 * @param merchantAccountId Selected merchant account ID (backend CUID)
 * @param merchantLocalId Local merchant ID (for fallback merchants without CUID)
 * @param orderId Order ID (null = fast payment, non-null = order payment)
 * @param orderNumber Order number for display
 * @param splitType Split payment type (EQUALPARTS, PERPRODUCT, CUSTOMAMOUNT, FULLPAYMENT)
 * @param equalPartsPartySize Total people for EQUALPARTS mode
 * @param equalPartsPayedFor People already paid for in EQUALPARTS mode
 * @param paidProductIds Product IDs already paid for in PERPRODUCT mode
 * @param selectedMsiMonths Selected months without interest, null for direct payment
 */
data class RetryContext(
    val amount: String,
    val tipAmount: String,
    val rating: Int?,
    val merchantAccountId: String?,  // ✅ NULLABLE: null for cash payments
    val merchantLocalId: String? = null,  // 🆕 Fallback for merchants without backend CUID
    val flowOrigin: PaymentFlowOrigin = PaymentFlowOrigin.FAST,
    // 🆕 Order context fields (FIX: preserve order data for retry)
    val orderId: String? = null,
    val orderNumber: String? = null,
    val splitType: String? = null,
    val equalPartsPartySize: Int? = null,
    val equalPartsPayedFor: Int? = null,
    val paidProductIds: List<String>? = null,
    val selectedMsiMonths: Int? = null,
    /**
     * 🔴 a1ff27: no nulo ⇒ el error vino de REGISTRAR un cobro en efectivo (el dinero ya está en el cajón).
     * «Reintentar» vuelve a registrar ese efectivo con la misma llave; nunca abre el cobro con tarjeta.
     */
    val reintentoDeEfectivo: ReintentoDeEfectivo? = null,
) {
    /**
     * Calculate total amount (amount + tip).
     * @return Total as BigDecimal for precise calculation
     */
    fun calculateTotal(): java.math.BigDecimal {
        val amountValue = amount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        val tipValue = tipAmount.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO
        return amountValue + tipValue
    }

    /**
     * Check if context is valid for payment processing.
     * ✅ FIXED: Removed merchantAccountId check (cash payments have null merchant)
     * @return true if amount > 0 (merchant can be null for cash)
     */
    fun isValid(): Boolean {
        val importe = amount.toBigDecimalOrNull() ?: return false
        // 🔴 a1ff27: un efectivo de $0 (regalar una SIM) también se vuelve a registrar; una tarjeta exige importe.
        return importe > java.math.BigDecimal.ZERO || (reintentoDeEfectivo != null && importe.signum() == 0)
        // ✅ Removed: merchantAccountId.isNotBlank() check (cash has null merchant)
    }

    /**
     * Check if this is an order payment (vs fast payment)
     */
    fun isOrderPayment(): Boolean = orderId != null
}

/**
 * 🔴 a1ff27: de qué registro de efectivo vino el error que ofrece «Reintentar».
 * - [EFECTIVO]: «Cobrar en efectivo»; se reintenta por el mismo camino (misma llave y referencia).
 * - [KIOSCO]: el efectivo confirmado del kiosco (legacy); se regresa a la confirmación, sin volver a imprimir.
 */
enum class ReintentoDeEfectivo { EFECTIVO, KIOSCO }

/**
 * Payment flow states
 *
 * **New Flow (Pre-Payment Steps):**
 * 1. EnteringAmount → User inputs amount
 * 2. CollectingTip → User adds tip (optional, can skip)
 * 3. SelectingMerchant → User selects merchant account
 *
 * **Payment Processing (Existing Flow):**
 * 4. ConfiguringKernel → Blumon SDK PreTrans
 * 5. DetectingCard → Waiting for card
 * 6. Processing → EMV transaction
 * 7. Success/Error/Cancelled → Final states
 *
 * **Error Handling Philosophy:**
 * Error state preserves PaymentContext to enable smart retry.
 * User should NEVER have to re-enter amount/tip/rating after card error.
 */
sealed class PaymentState {
    // Pre-payment states (Tip flow; la calificación se pide ya pagado)
    data class EnteringAmount(
        val amount: String = ""
    ) : PaymentState()

    data class CollectingTip(
        val amount: String,
        val rating: Int?,  // null = skipped, 1-5 = rated
        val selectedTipPercentage: Int? = null,  // 10, 15, 20
        val tipAmount: String = "0"
    ) : PaymentState()

    // 🆕 PRE-payment verification state (Step 4: Verificación de Venta)
    /**
     * Verification state BEFORE payment processing.
     *
     * **Flow (NEW - PRE-Payment):**
     * CollectingTip → VerifyingPrePayment → SelectingMerchant → Payment
     *
     * **Purpose:**
     * Retail/telecomunicaciones venues capture evidence (photos + barcodes) BEFORE processing payment.
     * This ensures verification requirements are met BEFORE the transaction is authorized.
     *
     * **Skip Logic:**
     * - If BOTH requirePhoto=false AND requireBarcode=false → "Saltar" button visible
     * - If ANY requirement is mandatory → "Saltar" button hidden (user MUST complete)
     *
     * **UI:**
     * - Grid of captured photos (local paths)
     * - List of scanned products
     * - "Tomar Foto" / "Escanear Código" buttons
     * - "Continuar" (enabled when requirements met)
     * - "Saltar" (only visible if no mandatory requirements)
     * - Back button (returns to Tip/Rating screen)
     *
     * @param amount Original payment amount
     * @param rating User rating (null = skipped, 1-5 = rated)
     * @param tipAmount Tip amount ("0" if skipped)
     * @param capturedPhotos List of local file paths to captured photos
     * @param scannedBarcodes List of scanned product data
     * @param requirePhoto true if photo is mandatory (from TpvSettings)
     * @param requireBarcode true if barcode is mandatory (from TpvSettings)
     * @param isUploading true while uploading photos to Firebase (future)
     * @param error Error message if capture/upload failed
     */
    data class VerifyingPrePayment(
        val amount: String,
        val rating: Int?,
        val tipAmount: String,
        val photos: List<VerificationPhoto> = emptyList(),
        val scannedBarcodes: List<ScannedProduct> = emptyList(),
        val requirePhoto: Boolean = false,
        val requireBarcode: Boolean = false,
        val error: String? = null,
        /**
         * Pre-generated order reference for consistent naming.
         *
         * For fast payments (no existing order): "FAST-{timestamp}" generated ONCE when entering this state.
         * For order payments: Uses the existing order number (e.g., "ORDER-12345").
         *
         * This ensures photos uploaded to Firebase match the orderNumber created in backend.
         * Without this, photos would have different timestamps than the final order.
         */
        val orderReference: String? = null
    ) : PaymentState() {
        /**
         * Get local paths for UI display (backward compatibility).
         */
        val capturedPhotos: List<String>
            get() = photos.map { it.localPath }

        /**
         * Get successfully uploaded Firebase URLs.
         */
        val uploadedPhotoUrls: List<String>
            get() = photos.mapNotNull { it.firebaseUrl }

        /**
         * Check if any photo is currently uploading.
         */
        val isUploading: Boolean
            get() = photos.any { it.isUploading() }

        /**
         * Check if all photos are successfully uploaded.
         */
        val allPhotosUploaded: Boolean
            get() = photos.isNotEmpty() && photos.all { it.isUploaded() }

        /**
         * Check if any photo has upload error.
         */
        val hasUploadError: Boolean
            get() = photos.any { it.hasError() }

        /**
         * Get overall upload progress (0.0 to 1.0).
         */
        val overallUploadProgress: Float
            get() {
                if (photos.isEmpty()) return 0f
                val uploaded = photos.count { it.isUploaded() }
                val uploading = photos.find { it.isUploading() }?.uploadProgress ?: 0f
                return (uploaded + uploading) / photos.size
            }

        /**
         * Check if user can skip verification.
         * @return true if NO mandatory requirements (both requirePhoto=false AND requireBarcode=false)
         */
        fun canSkip(): Boolean = !requirePhoto && !requireBarcode

        /**
         * Check if user can proceed to payment.
         * Requirements must be met AND all photos must be uploaded.
         * @return true if all mandatory requirements are satisfied AND uploads complete
         */
        fun canProceed(): Boolean {
            val photoMet = !requirePhoto || photos.isNotEmpty()
            val barcodeMet = !requireBarcode || scannedBarcodes.isNotEmpty()
            val uploadsComplete = photos.isEmpty() || allPhotosUploaded
            val noErrors = !hasUploadError
            return photoMet && barcodeMet && uploadsComplete && noErrors
        }
    }

    data class SelectingMerchant(
        val subtotal: String,      // Original amount
        val tipAmount: String,     // Calculated tip
        val totalAmount: String,   // subtotal + tip
        val rating: Int?,          // null = skipped, 1-5 = rated
        // 💵 D2 «Cobrar sin red»: no nulo ⇒ sólo efectivo; tarjeta, MSI y cripto en gris con este texto.
        val motivoSinTarjeta: String? = null,
    ) : PaymentState()

    // ==========================================
    // CRYPTO PAYMENT STATES (B4Bit Integration)
    // ==========================================

    /**
     * 🔗 CRYPTO: Generating QR code from B4Bit.
     *
     * **Flow:**
     * SelectingMerchant → [User taps "Cripto"] → GeneratingCryptoQR → AwaitingCryptoPayment
     *
     * **Purpose:**
     * Displays loading spinner while calling backend `/crypto/initiate` endpoint.
     * Backend calls B4Bit API to create payment order and returns payment URL.
     *
     * @param subtotal Original payment amount
     * @param tipAmount Tip amount
     * @param totalAmount Total (subtotal + tip)
     * @param rating User rating (null = skipped)
     */
    data class GeneratingCryptoQR(
        val subtotal: String,
        val tipAmount: String,
        val totalAmount: String,
        val rating: Int?
    ) : PaymentState()

    /**
     * 🪙 CRYPTO: Awaiting customer payment via QR code.
     *
     * **Flow:**
     * GeneratingCryptoQR → AwaitingCryptoPayment → Success (via Socket.IO event)
     *                                            → Error (on timeout/failure)
     *
     * **Purpose:**
     * Displays QR code for customer to scan with their crypto wallet.
     * Listens for `crypto:payment_confirmed` Socket.IO event from backend.
     * Has countdown timer for order expiration.
     *
     * **UI:**
     * - Large QR code (generated from paymentUrl)
     * - Total amount in MXN
     * - Countdown timer ("Expira en 4:32")
     * - "Cancelar" button
     * - Optional: crypto address for manual copy
     *
     * @param requestId B4Bit request ID for tracking
     * @param paymentId Our internal payment ID
     * @param paymentUrl URL to encode in QR (customer scans this)
     * @param subtotal Original payment amount
     * @param tipAmount Tip amount
     * @param totalAmount Total (subtotal + tip)
     * @param rating User rating (null = skipped)
     * @param expiresAt ISO timestamp when order expires
     * @param expiresInSeconds Seconds until expiration (for countdown)
     * @param cryptoAddress Optional: wallet address for manual transfer
     * @param cryptoSymbol Optional: selected cryptocurrency (BTC, ETH, etc.)
     */
    data class AwaitingCryptoPayment(
        val requestId: String,
        val paymentId: String,
        val paymentUrl: String,
        val subtotal: String,
        val tipAmount: String,
        val totalAmount: String,
        val rating: Int?,
        val expiresAt: String,
        val expiresInSeconds: Int,
        val cryptoAddress: String? = null,
        val cryptoSymbol: String? = null
    ) : PaymentState()

    /**
     * 🥝 KIOSK CASH CONFIRMATION: Awaiting staff to confirm cash received.
     *
     * **Purpose (McDonald's/Cinépolis Pattern):**
     * In kiosk mode, cash payments are NOT recorded until a staff member
     * confirms they actually received the money. This prevents walk-away fraud
     * where customer selects cash, order is marked paid, but customer leaves
     * without paying.
     *
     * **Flow:**
     * 1. Customer selects "Efectivo" in kiosk
     * 2. System shows "Espera al empleado" screen (this state)
     * 3. Receipt auto-prints with amount owed
     * 4. Staff enters PIN to confirm cash received
     * 5. ONLY THEN payment is recorded to backend
     * 6. Success screen shown
     *
     * **Timeout:**
     * After 3 minutes without confirmation, order can be cancelled.
     *
     * @param subtotal Original payment amount
     * @param tipAmount Tip amount (usually 0 for kiosk)
     * @param totalAmount subtotal + tip
     * @param rating Customer rating (usually null for kiosk)
     * @param orderId Order ID (for order payment)
     * @param orderNumber Display order number
     * @param orderItems Items in the order (for receipt printing)
     */
    data class AwaitingCashConfirmation(
        val subtotal: String,
        val tipAmount: String,
        val totalAmount: String,
        val rating: Int?,
        val orderId: String?,
        val orderNumber: String?,
        val orderItems: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>? = null,
        val printerWarning: String? = null  // 🖨️ Warning message if printer has issues (no paper, etc.)
    ) : PaymentState()

    // Legacy: Kept for backward compatibility (redirects to EnteringAmount)
    data object Idle : PaymentState()

    // Payment processing states (EXISTING - No changes)
    data object ConfiguringKernel : PaymentState()
    data class DetectingCard(val amount: String) : PaymentState()
    data class Processing(
        val message: String = "Procesando...",
        // Aviso del vigilante de autorizacion (Task 2, riel Blumon/PAX). Por defecto
        // NONE: en el camino feliz nadie lo ve y el comportamiento queda byte-identico.
        // El vigilante NUNCA cancela la autorizacion, solo publica este aviso.
        val watchdogLevel: AuthWatchdogLevel = AuthWatchdogLevel.NONE,
        // D96: el cobro que se está registrando es en EFECTIVO; la barra dice «Pago en Efectivo», no «Pago con Tarjeta».
        val esEfectivo: Boolean = false,
        // 9e r5b: todavía no se pidió la tarjeta (el motor espera el reverso de la venta anterior): «Cancelar» desde el inicio.
        val cancelable: Boolean = false
    ) : PaymentState()
    data class Success(
        val authCode: String,
        val amount: String,
        val tipAmount: String? = null,  // NEW: Include tip in success
        val rating: Int? = null,        // NEW: Include rating in success
        val receipt: PaymentReceipt? = null,  // 🆕 NEW: Digital receipt with QR code URL
        val cardDetails: com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails? = null,  // Card info for receipt printing
        val referenceNumber: String? = null,  // Reference number for receipt
        val orderId: String? = null,  // 🆕 Order ID (for loading order items in success screen)
        val orderNumber: String? = null,  // 🆕 Order number (for display)
        val orderItems: List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>? = null,  // 🆕 Order items (for displaying itemized receipt)
        val remainingBalance: java.math.BigDecimal? = null,  // ⭐ NEW: Amount left to pay (for split payments - shows "Continuar pagando" button)
        val discountAmount: String? = null,  // 🆕 Discount applied to order (for receipt printing)
        /** hz:2eb4740a:D13: los de una venta guardada sin internet, mientras no llega su recibo. */
        val descuentos: List<com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre>? = null,
        val verificationCompleted: Boolean = false,  // 📸 Prevents verification loop after confirmation
        val isRefund: Boolean = false,  // 💸 Indicates this was a refund transaction (for UI display)
        /**
         * 🚨 MONEY-SAFETY (2026-07): non-null ONLY when a Blumon card charge succeeded but
         * NEITHER the backend recording NOR the local offline queue could capture it — the
         * charge is real money moved with genuinely no record anywhere except this screen.
         *
         * Deliberately a flag ON [Success], not a new [PaymentState] subtype: Success is
         * published optimistically the instant the card is approved, BEFORE recording even
         * starts (see PaymentViewModel's handlePaymentSuccess), so by the time this failure
         * resolves the cashier is already looking at a Success screen with receipt/QR/print
         * wiring live. Swapping to a different sealed subtype would require every one of the
         * ~13 `PaymentState.Success(...)` sites and every `is/!is PaymentState.Success` check
         * across PaymentViewModel.kt and PaymentScreen.kt to learn about it. A nullable field
         * (default null — every existing site is unaffected) lets `.copy()` alarm the EXACT
         * live Success in place, the same pattern [applyRecordedReceiptToSuccessState] already
         * uses to attach a late-arriving receipt.
         *
         * Non-null renders an amber "don't recharge, reconcile via [referenceNumber]" banner
         * (visually distinct from a clean success, never red — the charge did NOT fail) and is
         * cleared back to null the moment a reconnect-triggered retry actually records the
         * payment (see `applyRecordedReceiptToSuccessState`'s `recordingLostMessage = null`).
         */
        val recordingLostMessage: String? = null,
        /**
         * 🟡 MONEY-SAFETY (2026-07): non-null ONLY when a Blumon card charge succeeded, backend
         * recording failed, but the LOCAL OFFLINE QUEUE captured it — the far more common sibling
         * of [recordingLostMessage] (that one requires BOTH to fail). The charge is safe: a queue
         * row exists and `PaymentSyncWorker` (or a reconnect retry) will record it automatically.
         *
         * Deliberately a flag on [Success], not a new [PaymentState] subtype — same reasoning as
         * [recordingLostMessage]: Success publishes optimistically the instant the card is
         * approved, seconds before backend recording is even attempted, so by the time the queue
         * outcome is known the cashier is already on a live Success screen with receipt/QR/print
         * wiring in place. `AngelPayPaymentViewModel` models this equivalent case as a distinct
         * `Queued` sealed state (see `AngelPayPaymentState.Queued`), which works there because its
         * state machine reaches `Success` and `Queued` as two DIFFERENT terminal transitions out of
         * `RecordingPayment` — Blumon has no such fork; only one `Success` is ever published, and
         * this outcome is learned strictly after the fact. A separate subtype here would require
         * every one of the ~13 `PaymentState.Success(...)` construction sites and every
         * `is/!is PaymentState.Success` check in `PaymentViewModel.kt` / `PaymentScreen.kt`
         * (including the money-window `state.collect` guard) to learn about it; a nullable field
         * lets `.copy()` attach the note to the EXACT live Success in place, same pattern already
         * proven for `recordingLostMessage` and `applyRecordedReceiptToSuccessState`'s late-arriving
         * receipt.
         *
         * Renders an amber "queued, don't recharge" note (never red — the charge did NOT fail) and
         * is cleared back to null the moment a reconnect-triggered retry actually records the
         * payment (`applyRecordedReceiptToSuccessState` clears it alongside `recordingLostMessage`).
         * hz:6e9bf65f:D12: en EFECTIVO lo quita `vigilarEfectivoEnCola` cuando la cola registra esa venta, con el éxito a la vista.
         * If the cashier has already navigated away by the time `PaymentSyncWorker`'s background
         * sync succeeds, this flag is never live to clear — same accepted limitation as
         * `recordingLostMessage` (the worker has no reference back to this ViewModel/state).
         *
         * Mutually exclusive with [recordingLostMessage] in practice: they are set on the two
         * branches (`onSuccess`/`onFailure`) of the SAME queue-enqueue call in
         * `handleOfflineQueueOutcome` — never both non-null on the same instance.
         */
        val pendingSyncMessage: String? = null,
        /**
         * 🔴 D13 (encargo ff3278): [pendingSyncMessage] NO es «quedó en cola»: es el aviso de que el banco aprobó y la libreta de
         * este equipo no pudo guardarlo (todavía no hay fila en la cola). Lo lee quien antes deducía «en cola» de
         * [pendingSyncMessage] (la prueba de venta de SERIALIZED_INVENTORY). Lo prende sólo `buildApprovalNotSavedState`; cualquier
         * otro aviso o el recibo registrado lo apagan.
         */
        val aprobacionSinGuardar: Boolean = false,
        /**
         * na783d44 (encargo 1df453): [pendingSyncMessage] es el aviso de «se cerró la sesión antes de registrarlo»: el cobro está
         * en la libreta, NO en la cola, y lo registra la recuperación cuando alguien vuelve a entrar con su PIN. La prueba de venta
         * no debe decir «la venta quedó en cola». Lo prende sólo `buildPendingLoginState`; cualquier otro aviso o el recibo
         * registrado lo apagan.
         */
        val sesionCerradaSinRegistrar: Boolean = false,
        /**
         * La animación de «Pago aprobado» ya se vio para ESTE cobro. Sólo `dismissPrintError`
         * lo prende: al volver de «No se pudo imprimir» la pantalla del recibo se arma de nuevo
         * (su `remember` murió mientras se veía el error) y, sin esto, repetía la animación como
         * si se hubiera cobrado otra vez (PAX en producción, 1-oct-2026, impresora sin papel).
         * Cada cobro nuevo nace en `false`; `.copy()` lo conserva cuando llega el recibo tarde.
         */
        val approvedAnimationShown: Boolean = false
    ) : PaymentState()
    /**
     * Payment error with preserved context for smart retry.
     *
     * **Philosophy (Toast/Square pattern):**
     * When payment fails (card timeout, declined, etc.), preserve user's entered data.
     * On retry, restore amount/tip/rating/merchant and go directly to DetectingCard.
     *
     * **Example:**
     * User enters $50, 10% tip, 5-star rating → Card times out
     * Error state preserves RetryContext($50, $5, 5★, merchant_id)
     * User taps "Reintentar" → Goes back to DetectingCard (NOT EnteringAmount)
     *
     * **Shift Validation:**
     * When no shift (turno de caja) is open, showOpenShiftButton = true displays "Abrir caja" button
     * This enforces Square/Toast pattern of requiring a shift for cash reconciliation
     *
     * @param message User-friendly error message (translated from SDK errors)
     * @param context Preserved payment data (amount, tip, rating, merchant)
     * @param canRetry true if user can retry with same context
     * @param showOpenShiftButton true if error is "no shift open" - shows "Abrir caja" button
     * @param showCashFallback true if error should offer "Cobrar en Efectivo" fallback action
     * @param showRestartButton true if the card reader hung: only restarting the app frees it - shows "Reiniciar" button
     */
    data class Error(
        val message: String,
        val context: RetryContext? = null,  // Preserved context for smart retry
        val canRetry: Boolean = true,
        val showOpenShiftButton: Boolean = false,  // Show "Abrir caja" button for shift validation errors
        val showCashFallback: Boolean = false,
        /** Saved PAX attempt whose SDK call has ended; never offered during authorization. */
        val unresolvedAttemptId: String? = null,
        val showRestartButton: Boolean = false,
    ) : PaymentState()
    data object Cancelled : PaymentState()

    // 🆕 NEW: Receipt printing states
    data object Printing : PaymentState()
    data class PrintError(
        val message: String,
        val previousState: Success,  // Return to success state after error
        /** D19: el aviso salió del RECIBO (no de la comanda): «Reintentar impresión» vuelve a imprimir ese recibo. */
        val deRecibo: Boolean = false,
    ) : PaymentState()

    // 📸 Step 4: Sale Verification (for retail/telecomunicaciones venues)
    /**
     * Verification state after successful payment.
     *
     * **Flow (Step 4):**
     * Success → Verifying → Final (return to Idle or OrderScreen)
     *
     * **Purpose:**
     * Retail/telecomunicaciones venues capture evidence (photos + barcodes) to:
     * - Prove sale occurred (photo of purchased items)
     * - Link specific products to payment (barcode scan)
     * - Enable automatic inventory deduction
     *
     * **UI:**
     * - Grid of captured photos (local paths)
     * - List of scanned products
     * - "Tomar Foto" / "Escanear Código" buttons
     * - "Confirmar" (uploads to Firebase + syncs to backend)
     * - "Saltar" (skip verification)
     *
     * @param paymentId Backend payment ID (for linking verification)
     * @param amount Payment amount for display
     * @param orderId Optional order ID (null for fast payments)
     * @param orderNumber Optional order number for display
     * @param capturedPhotos List of local file paths to captured photos
     * @param scannedBarcodes List of scanned product data
     * @param isUploading true while uploading photos to Firebase
     * @param uploadProgress Upload progress (0.0 to 1.0)
     * @param error Error message if upload/sync failed
     */
    data class Verifying(
        val paymentId: String,
        val amount: String,
        val orderId: String? = null,
        val orderNumber: String? = null,
        val capturedPhotos: List<String> = emptyList(),  // Local file paths
        val scannedBarcodes: List<ScannedProduct> = emptyList(),
        val isUploading: Boolean = false,
        val uploadProgress: Float = 0f,
        val error: String? = null,
        val receipt: PaymentReceipt? = null  // 🆕 Preserve receipt for QR code after verification
    ) : PaymentState()
}

/**
 * Scanned product data from barcode.
 *
 * **ML Kit Barcode Scan Result:**
 * When user scans a barcode, we attempt to look up the product in local cache.
 * If found, we populate productName/productId/hasInventory.
 * If not found, we still capture the barcode for backend resolution.
 *
 * @param barcode Raw barcode value (EAN-13, UPC-A, QR, etc.)
 * @param format Barcode format (e.g., "EAN_13", "UPC_A", "QR_CODE")
 * @param productName Product name if found in local cache (null if unknown)
 * @param productId Backend product ID if found (null if unknown)
 * @param hasInventory true if product has trackInventory=true (for auto-deduction)
 * @param quantity Number of units scanned (default 1, can increment if same barcode scanned multiple times)
 */
data class ScannedProduct(
    val barcode: String,
    val format: String = "UNKNOWN",
    val productName: String? = null,
    val productId: String? = null,
    val hasInventory: Boolean = false,
    val quantity: Int = 1
)

/**
 * Verification photo with upload tracking.
 *
 * **Upload Flow:**
 * 1. Photo captured → status = PENDING, localPath set
 * 2. Upload starts → status = UPLOADING, uploadProgress updating
 * 3. Upload success → status = UPLOADED, firebaseUrl set
 * 4. Upload fails → status = ERROR, error message set
 *
 * @param localPath Local file path for preview display
 * @param status Current upload status
 * @param firebaseUrl Firebase Storage download URL (null until uploaded)
 * @param uploadProgress Upload progress 0.0 to 1.0 (only during UPLOADING)
 * @param error Error message if upload failed
 */
data class VerificationPhoto(
    val localPath: String,
    val status: PhotoUploadStatus = PhotoUploadStatus.PENDING,
    val firebaseUrl: String? = null,
    val uploadProgress: Float = 0f,
    val error: String? = null
) {
    /**
     * Check if photo is successfully uploaded.
     */
    fun isUploaded(): Boolean = status == PhotoUploadStatus.UPLOADED && firebaseUrl != null

    /**
     * Check if photo is currently uploading.
     */
    fun isUploading(): Boolean = status == PhotoUploadStatus.UPLOADING

    /**
     * Check if photo upload failed.
     */
    fun hasError(): Boolean = status == PhotoUploadStatus.ERROR
}

/**
 * Upload status for verification photos.
 */
enum class PhotoUploadStatus {
    /** Photo captured, waiting to upload */
    PENDING,
    /** Currently uploading to Firebase Storage */
    UPLOADING,
    /** Successfully uploaded, URL available */
    UPLOADED,
    /** Upload failed, can retry */
    ERROR
}
