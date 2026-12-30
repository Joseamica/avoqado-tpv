package com.jaac.avoqado_tpv.features.payment.data.dto

import com.google.gson.annotations.SerializedName

/**
 * DTO para request de envío de recibo por email.
 *
 * **Endpoint:** POST /tpv/venues/{venueId}/payments/{paymentId}/send-receipt
 *
 * **Backend Response:** SendReceiptResponse
 *
 * @param recipientEmail Email del cliente donde enviar el recibo
 * @param recipientCustomerId En lugar del email: la ficha elegida, cuyo correo esta persona no ve (hz:e255fb63:D1)
 */
data class SendReceiptRequest(
    @SerializedName("recipientEmail")
    val recipientEmail: String? = null,
    @SerializedName("recipientCustomerId")
    val recipientCustomerId: String? = null
)
