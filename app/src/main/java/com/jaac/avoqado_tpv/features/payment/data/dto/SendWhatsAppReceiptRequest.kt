package com.jaac.avoqado_tpv.features.payment.data.dto

import com.google.gson.annotations.SerializedName

/**
 * DTO para request de envío de recibo por WhatsApp.
 *
 * **Endpoint:** POST /tpv/venues/{venueId}/payments/{paymentId}/send-whatsapp
 *
 * **Backend Response:** SendReceiptResponse (reused)
 *
 * @param recipientPhone Phone number with country code (e.g., "525512345678")
 * @param recipientCustomerId En lugar del teléfono: la ficha elegida, cuyo teléfono esta persona no ve (hz:e255fb63:D1)
 */
data class SendWhatsAppReceiptRequest(
    @SerializedName("recipientPhone")
    val recipientPhone: String? = null,
    @SerializedName("recipientCustomerId")
    val recipientCustomerId: String? = null
)
