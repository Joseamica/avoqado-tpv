package com.jaac.avoqado_tpv.features.payment.data.dto

import com.google.gson.annotations.SerializedName

/**
 * DTO para request de fast payment al backend.
 *
 * **Endpoint:** POST /tpv/venues/{venueId}/fast
 *
 * **Backend Response:** PaymentResponse
 *
 * Este DTO mapea exactamente al schema esperado por el backend
 * (ver avoqado-server/src/services/tpv/payment.tpv.service.ts:669-707)
 *
 * **IMPORTANTE:**
 * - amount y tip deben estar en CENTAVOS (Int), no pesos (BigDecimal)
 * - Backend convierte: 5000 cents → $50.00 MXN
 * - Ejemplo: $30.50 → 3050 cents
 * - venueId debe estar en el body (además de la URL path) para validación
 *
 * @param venueId ID del venue (requerido en body además del path)
 * @param amount Monto total en centavos (ej. 5000 = $50.00)
 * @param tip Propina en centavos (ej. 500 = $5.00)
 * @param status Estado del pago ("COMPLETED", "PENDING", "FAILED")
 * @param method Método de pago ("CASH", "CREDIT_CARD", "DEBIT_CARD", "DIGITAL_WALLET")
 * @param source Origen del pago ("AVOQADO_TPV" para esta app)
 * @param splitType Tipo de split ("FULLPAYMENT", "PERPRODUCT", "EQUALPARTS", "CUSTOMAMOUNT")
 * @param staffId ID del staff que procesa el pago
 * @param authorizationNumber Código de autorización de Blumon (ej. "502511")
 * @param referenceNumber Referencia de transacción de Blumon (ej. "000000188231")
 * @param maskedPan Número de tarjeta enmascarado (ej. "411111******1111")
 * @param cardBrand Marca de tarjeta ("VISA", "MASTERCARD", "AMEX", etc.)
 * @param entryMode Método de entrada ("CHIP", "CONTACTLESS", "SWIPE")
 * @param currency Moneda del pago (default: "MXN")
 * @param isInternational true si es tarjeta internacional
 * @param reviewRating Calificación opcional ("EXCELLENT", "GOOD", "POOR")
 */
data class FastPaymentRequest(
    @SerializedName("venueId")
    val venueId: String,

    @SerializedName("amount")
    val amount: Int,

    @SerializedName("tip")
    val tip: Int,

    @SerializedName("status")
    val status: String,

    @SerializedName("method")
    val method: String,

    @SerializedName("source")
    val source: String,

    @SerializedName("splitType")
    val splitType: String,

    @SerializedName("staffId")
    val staffId: String,

    @SerializedName("shiftIdDeLaVenta")
    val shiftIdDeLaVenta: String? = null,

    @SerializedName("isOfflineReplay")
    val isOfflineReplay: Boolean? = null,

    // Lealtad: epoch ms en que esta terminal guardó la venta EN EFECTIVO en su cola (antes del primer envío). Sólo viaja con
    // isOfflineReplay y en efectivo; el servidor la acota a la llegada. Nulo se omite: un servidor viejo lo borra en su validador.
    @SerializedName("createdAtLocal")
    val createdAtLocal: Long? = null,

    // D7 (encargo a25cd7): cuántos ms pasaron, con el reloj de ESTA terminal, desde que se abrió el intento de tarjeta hasta este
    // envío; sólo lo manda la recuperación de la libreta (el «Aprobado» que se registra tarde). Una duración, no una hora: un reloj
    // desfasado no la cambia. El servidor sólo la usa para avisar al dueño (LATE_CARD_RECORDED). Nulo se omite.
    @SerializedName("edadDelIntentoMs")
    val edadDelIntentoMs: Long? = null,

    // Datos de Blumon SDK
    @SerializedName("authorizationNumber")
    val authorizationNumber: String?,

    @SerializedName("referenceNumber")
    val referenceNumber: String?,

    // ⭐ PROVIDER-AGNOSTIC MERCHANT TRACKING (2025-01-10)
    @SerializedName("merchantAccountId")
    val merchantAccountId: String?, // 🆕 PRIMARY: Merchant account ID (FK to MerchantAccount)

    @SerializedName("blumonSerialNumber")
    val blumonSerialNumber: String?, // ⚠️ LEGACY: Blumon serial (deprecated, kept for fallback)

    @SerializedName("maskedPan")
    val maskedPan: String?,

    @SerializedName("cardBrand")
    val cardBrand: String?,

    @SerializedName("entryMode")
    val entryMode: String?,

    @SerializedName("currency")
    val currency: String = "MXN",

    @SerializedName("isInternational")
    val isInternational: Boolean = false,

    @SerializedName("reviewRating")
    val reviewRating: String? = null,

    // 📸 PRE-PAYMENT VERIFICATION (2025-01-14)
    // Order reference generated ONCE when entering VerifyingPrePayment state
    // Ensures Firebase photos match the order number created in backend
    @SerializedName("orderReference")
    val orderReference: String? = null, // e.g., "87654321"

    // Firebase Storage URLs of verification photos (uploaded before payment)
    @SerializedName("verificationPhotos")
    val verificationPhotos: List<String>? = null,

    // Scanned barcodes from verification screen
    @SerializedName("verificationBarcodes")
    val verificationBarcodes: List<String>? = null,

    // 💸 Blumon Operation Number (2025-12-16)
    // Small integer from SDK response (response.operation) needed for CancelIcc refunds
    // This allows refunds to work WITHOUT waiting for Blumon webhook
    // Example: 12945658 (fits in Int, unlike the 12-digit referenceNumber)
    @SerializedName("blumonOperationNumber")
    val blumonOperationNumber: Int? = null,

    // ⭐ Device Serial Number for Terminal attribution (2026-01-08)
    // Links payment to the Terminal that processed it (for device-based reporting)
    // This is the Terminal.serialNumber (e.g., "AVQD-2841548417"), NOT blumonSerialNumber
    @SerializedName("deviceSerialNumber")
    val deviceSerialNumber: String? = null,

    // 📸 NON-BLOCKING PROOF-OF-SALE (2026-03-10)
    // For SERIALIZED_INVENTORY mode: backend creates PENDING SaleVerification record
    // Staff can upload photos later from "Pendientes Verificacion" screen
    @SerializedName("isPortabilidad")
    val isPortabilidad: Boolean? = null,

    @SerializedName("serialNumbers")
    val serialNumbers: List<String>? = null, // ICCID(s) from scanned SIMs

    // 🛡️ IDEMPOTENCY KEY (2026-04-08) — Stripe/Square/Toast pattern
    // UUID v4 generated ONCE per logical payment attempt. Reused on every retry
    // of the same attempt (including offline queue retries and concurrent coroutines)
    // so the backend can dedupe atomically via @@unique([venueId, idempotencyKey]).
    //
    // Incident: Testarudo Cafe 2026-04-08 — 5 duplicates from 2 parallel retry chains
    // that each had their own "attempt" but were actually retrying the same Blumon
    // transaction. This key, generated ONCE in startPayment() and stored on the
    // ViewModel, guarantees all coroutines recording the same payment share it.
    @SerializedName("idempotencyKey")
    val idempotencyKey: String? = null,

    // 📡 POS→TPV ARBITRATION LINK — when present, backend closes the matching
    // TerminalPaymentRequest row (single-flight terminal arbitration). Additive/optional.
    @SerializedName("terminalPaymentRequestId")
    val terminalPaymentRequestId: String? = null,

    // 🌍 Shadow-only issuer evidence. Optional so old/backend-offline flows remain compatible.
    @SerializedName("issuerCountryCode")
    val issuerCountryCode: String? = null,

    @SerializedName("issuerCountrySource")
    val issuerCountrySource: String? = null,

    /** A cuántos meses sin intereses se cobró; de contado no se manda. */
    @SerializedName("installments")
    val installments: Int? = null,
)
