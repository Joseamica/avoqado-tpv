package com.jaac.avoqado_tpv.features.payment.data.api

import com.jaac.avoqado_tpv.core.data.network.interceptors.PruebaDeOrigenInterceptor
import com.jaac.avoqado_tpv.features.payment.data.dto.ClienteDelCobroResponse
import com.jaac.avoqado_tpv.features.payment.data.dto.FastPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.OrderPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentResponse
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundResponse
import com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptResponse
import com.jaac.avoqado_tpv.features.payment.data.dto.SendWhatsAppReceiptRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Path

/**
 * Retrofit service interface para payment endpoints del backend.
 *
 * **Base URL:** https://api.avoqado.io/api/v1/ (producción)
 *              https://patchiest-noncommemorational-willia.ngrok-free.dev/api/v1/ (desarrollo)
 *
 * **Autenticación:** Todas las requests requieren Bearer token en header.
 * ```
 * Authorization: Bearer {access_token}
 * ```
 *
 * **Endpoints disponibles:**
 * 1. POST /tpv/venues/{venueId}/fast - Fast payment sin orden
 * 2. POST /tpv/venues/{venueId}/orders/{orderId} - Payment para orden existente
 *
 * **Rate Limiting:**
 * - Producción: 1000 requests/hora
 * - Desarrollo: 10,000 requests/hora
 *
 * **Error Codes:**
 * - 401: Token inválido o expirado → Renovar token
 * - 403: Sin permisos (payments:create) → Mostrar error al usuario
 * - 404: Venue o Order no encontrado → Verificar IDs
 * - 429: Rate limit excedido → Retry después de 60s
 * - 500: Error interno del servidor → Retry con backoff
 */
interface PaymentApiService {
    /**
     * Graba un fast payment (sin orden previa).
     *
     * **Endpoint:** POST /tpv/venues/{venueId}/fast
     *
     * **Comportamiento del backend:**
     * 1. Crea una orden virtual con orderNumber "FAST-{timestamp}"
     * 2. Crea el Payment vinculado a esa orden
     * 3. Genera DigitalReceipt automáticamente
     * 4. Crea VenueTransaction para settlement tracking
     * 5. Crea TransactionCost para tracking de fees
     * 6. Emite evento Socket.IO para dashboard real-time
     *
     * **Request Body:** FastPaymentRequest
     * ```json
     * {
     *   "amount": 5000,
     *   "tip": 500,
     *   "status": "COMPLETED",
     *   "method": "CREDIT_CARD",
     *   "source": "AVOQADO_TPV",
     *   "splitType": "FULLPAYMENT",
     *   "staffId": "staff_xxx",
     *   "authorizationNumber": "502511",
     *   "referenceNumber": "000000188231",
     *   "maskedPan": "411111******1111",
     *   "cardBrand": "VISA",
     *   "entryMode": "CHIP",
     *   "currency": "MXN",
     *   "isInternational": false
     * }
     * ```
     *
     * **Success Response (201):** PaymentResponse
     * ```json
     * {
     *   "success": true,
     *   "data": {
     *     "id": "clxxx...",
     *     "amount": 50.00,
     *     "tipAmount": 5.00,
     *     "authorizationNumber": "502511",
     *     "digitalReceipt": {
     *       "receiptUrl": "https://api.avoqado.io/api/v1/public/receipt/key_123"
     *     }
     *   }
     * }
     * ```
     *
     * **Error Responses:**
     * - 400: Invalid request data (validation error)
     * - 401: Unauthorized (token missing or expired)
     * - 403: Forbidden (no payments:create permission)
     * - 404: Venue not found
     * - 429: Too many requests
     * - 500: Internal server error
     *
     * @param venueId ID del venue donde se procesa el pago
     * @param request Datos del fast payment (amount, tip, card details)
     * @return Response con PaymentResponse o error HTTP
     */
    @Headers("${PruebaDeOrigenInterceptor.REGISTRA_UN_COBRO}: 1")
    @POST("tpv/venues/{venueId}/fast")
    suspend fun recordFastPayment(
        @Path("venueId") venueId: String,
        @Body request: FastPaymentRequest,
    ): Response<PaymentResponse>

    /**
     * Graba un payment para una orden existente.
     *
     * **Endpoint:** POST /tpv/venues/{venueId}/orders/{orderId}
     *
     * **Comportamiento del backend:**
     * 1. Valida que la orden existe y pertenece al venue
     * 2. Verifica que la orden no esté ya pagada completamente
     * 3. Crea el Payment vinculado a la orden
     * 4. Actualiza order.paymentStatus (PENDING → PARTIALLY_PAID → PAID)
     * 5. Si la orden queda PAID, deduce inventory automáticamente
     * 6. Genera DigitalReceipt
     * 7. Emite evento Socket.IO
     *
     * **NOTA:** Este endpoint NO se usa todavía (no hay create order).
     * Está aquí para cuando se implemente la feature.
     *
     * **Request Body:** OrderPaymentRequest
     * ```json
     * {
     *   "venueId": "venue_xxx",
     *   "amount": 5000,
     *   "tip": 500,
     *   "status": "COMPLETED",
     *   "method": "CREDIT_CARD",
     *   "source": "AVOQADO_TPV",
     *   "splitType": "FULLPAYMENT",
     *   "staffId": "staff_xxx",
     *   "paidProductsId": ["prod_1", "prod_2"],
     *   "authorizationNumber": "502511",
     *   "referenceNumber": "000000188231",
     *   "maskedPan": "411111******1111",
     *   "cardBrand": "VISA",
     *   "entryMode": "CHIP"
     * }
     * ```
     *
     * **Success Response (201):** PaymentResponse (idéntico a fast payment)
     *
     * **Error Responses:**
     * - 400: Invalid request data or order already fully paid
     * - 401: Unauthorized
     * - 403: Forbidden
     * - 404: Venue or Order not found
     * - 409: Conflict (concurrent payment update)
     * - 429: Too many requests
     * - 500: Internal server error
     *
     * @param venueId ID del venue donde se procesa el pago
     * @param orderId ID de la orden existente
     * @param request Datos del payment (amount, tip, card details)
     * @return Response con PaymentResponse o error HTTP
     */
    @Headers("${PruebaDeOrigenInterceptor.REGISTRA_UN_COBRO}: 1")
    @POST("tpv/venues/{venueId}/orders/{orderId}")
    suspend fun recordOrderPayment(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body request: OrderPaymentRequest,
    ): Response<PaymentResponse>

    /**
     * Procesa un reembolso para un pago existente.
     *
     * **Endpoint:** POST /tpv/venues/{venueId}/refunds
     *
     * **⚠️ MULTI-MERCHANT CRITICAL:**
     * The refund MUST be processed through the same merchant account that
     * processed the original payment. The merchantAccountId in the request
     * is used for settlement reconciliation.
     *
     * **Comportamiento del backend:**
     * 1. Valida que el payment existe y pertenece al venue
     * 2. Verifica que el refund amount <= remaining refundable amount
     * 3. Verifica que merchantAccountId matches original payment
     * 4. Crea el Refund record vinculado al Payment
     * 5. Updates Payment.refundedAmount (for partial refund tracking)
     * 6. Genera DigitalReceipt para el refund (optional)
     * 7. Emite evento Socket.IO para dashboard real-time
     *
     * **Request Body:** RefundRequest
     * ```json
     * {
     *   "venueId": "venue_xxx",
     *   "originalPaymentId": "payment_xxx",
     *   "originalOrderId": "order_xxx",
     *   "amount": 5000,
     *   "reason": "CUSTOMER_REQUEST",
     *   "staffId": "staff_xxx",
     *   "shiftId": "shift_xxx",
     *   "merchantAccountId": "merchant_xxx",
     *   "blumonSerialNumber": "PAX123456",
     *   "authorizationNumber": "502511",
     *   "referenceNumber": "000000188231",
     *   "maskedPan": "411111******1111",
     *   "cardBrand": "VISA",
     *   "entryMode": "CHIP",
     *   "isPartialRefund": false
     * }
     * ```
     *
     * **Success Response (201):** RefundResponse
     *
     * **Error Responses:**
     * - 400: Invalid request data, or refund exceeds original amount
     * - 401: Unauthorized (token missing or expired)
     * - 403: Forbidden (no refunds:create permission or role not authorized)
     * - 404: Payment not found
     * - 409: Conflict (payment already fully refunded)
     * - 429: Too many requests
     * - 500: Internal server error
     *
     * @param venueId ID del venue donde se procesa el reembolso
     * @param request Datos del refund (originalPaymentId, amount, reason, etc.)
     * @param correlationId El SERVIDOR lo devuelve igual: es la prueba de que contestó él (hz:ac5a6c53:D2)
     * @return Response con RefundResponse o error HTTP
     */
    @POST("tpv/venues/{venueId}/refunds")
    suspend fun recordRefund(
        @Path("venueId") venueId: String,
        @Body request: RefundRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
        @Header("X-Correlation-ID") correlationId: String? = null,
    ): Response<RefundResponse>

    /**
     * Envía un recibo de pago por email al cliente.
     *
     * **Endpoint:** POST /tpv/venues/{venueId}/payments/{paymentId}/send-receipt
     *
     * **Comportamiento del backend:**
     * 1. Valida que el payment existe y pertenece al venue
     * 2. Genera el DigitalReceipt si no existe
     * 3. Envía el email usando el template del dashboard
     * 4. Retorna confirmación de envío
     *
     * **Request Body:** SendReceiptRequest
     * ```json
     * {
     *   "recipientEmail": "cliente@ejemplo.com"
     * }
     * ```
     *
     * **Success Response (200):** SendReceiptResponse
     * ```json
     * {
     *   "success": true,
     *   "receiptId": "receipt_xxx",
     *   "message": "Recibo enviado exitosamente"
     * }
     * ```
     *
     * **Error Responses:**
     * - 400: Invalid email format
     * - 401: Unauthorized (token missing or expired)
     * - 404: Payment not found
     * - 429: Too many requests
     * - 500: Internal server error (email sending failed)
     *
     * @param venueId ID del venue donde está el pago
     * @param paymentId ID del pago para enviar el recibo
     * @param request Datos del envío (recipientEmail)
     * @return Response con SendReceiptResponse o error HTTP
     */
    @POST("tpv/venues/{venueId}/payments/{paymentId}/send-receipt")
    suspend fun sendReceipt(
        @Path("venueId") venueId: String,
        @Path("paymentId") paymentId: String,
        @Body request: SendReceiptRequest,
    ): Response<SendReceiptResponse>

    /**
     * Envía recibo de pago por WhatsApp.
     *
     * @param venueId ID del venue actual
     * @param paymentId ID del pago para enviar el recibo
     * @param request Datos del envío (recipientPhone)
     * @return Response con SendReceiptResponse o error HTTP
     */
    @POST("tpv/venues/{venueId}/payments/{paymentId}/send-whatsapp")
    suspend fun sendReceiptWhatsApp(
        @Path("venueId") venueId: String,
        @Path("paymentId") paymentId: String,
        @Body request: SendWhatsAppReceiptRequest,
    ): Response<SendReceiptResponse>

    /** hz:20bf198f:D8: de quién es este cobro. `customer` null = la venta no tiene cliente o la pagaron entre varios. Un SERVIDOR anterior contesta 404. */
    @GET("tpv/venues/{venueId}/payments/{paymentId}/customer")
    suspend fun getPaymentCustomer(@Path("venueId") venueId: String, @Path("paymentId") paymentId: String): Response<ClienteDelCobroResponse>

    // La foto de comprobante ya no se sube desde aquí: la sube la cola durable por ApiService (ProofOfSaleRemote).
}
