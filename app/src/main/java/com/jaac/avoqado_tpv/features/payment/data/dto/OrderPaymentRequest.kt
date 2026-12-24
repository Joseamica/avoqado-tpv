package com.jaac.avoqado_tpv.features.payment.data.dto

import com.google.gson.annotations.SerializedName

/**
 * DTO para request de order payment al backend.
 *
 * **Endpoint:** POST /tpv/venues/{venueId}/orders/{orderId}
 *
 * **Backend Response:** PaymentResponse
 *
 * Este DTO es similar a FastPaymentRequest pero incluye campos
 * específicos para pagos de órdenes existentes:
 * - venueId (requerido en body)
 * - paidProductsId (lista de productos pagados)
 *
 * **NOTA:** Este DTO NO se usa todavía (no hay create order implementado).
 * Está listo para cuando se implemente la feature.
 *
 * @param venueId ID del venue (requerido en body además del path)
 * @param amount Monto total en centavos
 * @param tip Propina en centavos
 * @param status Estado del pago ("COMPLETED", "PENDING", "FAILED")
 * @param method Método de pago ("CASH", "CREDIT_CARD", "DEBIT_CARD")
 * @param source Origen del pago ("AVOQADO_TPV")
 * @param splitType Tipo de split ("FULLPAYMENT", "PERPRODUCT", etc.)
 * @param staffId ID del staff que procesa el pago
 * @param paidProductsId IDs de productos incluidos en este pago (para split payments)
 * @param authorizationNumber Código de autorización de Blumon
 * @param referenceNumber Referencia de transacción de Blumon
 * @param maskedPan Número de tarjeta enmascarado
 * @param cardBrand Marca de tarjeta
 * @param entryMode Método de entrada
 * @param currency Moneda del pago
 * @param isInternational true si es tarjeta internacional
 * @param reviewRating Calificación opcional
 */
data class OrderPaymentRequest(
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

    // Cuántos ms pasaron, con el reloj de ESTA terminal, desde que se abrió el intento de tarjeta (libreta) o se guardó la
    // venta en la cola, hasta este envío tardío (hz:nube0000:na45839e). Una duración, no una hora: el servidor la usa sólo para la hora de la cocina. Nulo se omite.
    @SerializedName("edadDelIntentoMs")
    val edadDelIntentoMs: Long? = null,

    @SerializedName("paidProductsId")
    val paidProductsId: List<String> = emptyList(),

    // Datos de Blumon SDK
    @SerializedName("authorizationNumber")
    val authorizationNumber: String?,

    @SerializedName("referenceNumber")
    val referenceNumber: String?,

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

    // ⭐ Provider-agnostic merchant tracking (2025-01-17)
    // ✅ RECONCILIATION: null for cash, CUID for card payments
    @SerializedName("merchantAccountId")
    val merchantAccountId: String? = null,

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
    @SerializedName("isPortabilidad")
    val isPortabilidad: Boolean? = null,

    @SerializedName("serialNumbers")
    val serialNumbers: List<String>? = null,

    // 🛡️ IDEMPOTENCY KEY (2026-04-08) — Stripe/Square/Toast pattern
    // UUID v4 generated ONCE per logical payment attempt. See FastPaymentRequest
    // for full explanation. Backend dedupes atomically via @@unique([venueId, idempotencyKey]).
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

    // hz:14c40593:D5: la versión de la cuenta que se releyó antes de pasar la tarjeta: con ella el servidor sabe si quien cobró ya había
    // visto que la cuenta se separó o se juntó. Nulo se omite.
    @SerializedName("versionVista")
    val versionVista: Int? = null,
)
