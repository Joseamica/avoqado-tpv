package com.jaac.avoqado_tpv.features.payment.data.repository

import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundRequest
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReceipt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.payment.domain.sync.PERMANENT_HTTP_CODES
import com.google.gson.JsonParser
import retrofit2.Response
import timber.log.Timber
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject

/**
 * Implementación de refund recording para reembolsos.
 *
 * **Endpoint:** POST /tpv/venues/{venueId}/refunds
 *
 * **⚠️ MULTI-MERCHANT CRITICAL:**
 * Refunds MUST be processed through the same merchant account that processed
 * the original payment. This recorder ensures proper merchant routing by:
 * 1. Validating merchantAccountId is present in RefundPayment context
 * 2. Including merchantAccountId in the API request
 * 3. Using blumonSerialNumber for SDK merchant switching
 *
 * **Responsabilidades:**
 * 1. Validar que el contexto sea RefundPayment
 * 2. Validar que merchantAccountId is present (required for multi-merchant)
 * 3. Convertir domain models a DTOs
 * 4. Convertir amounts de pesos (BigDecimal) a centavos (Int)
 * 5. Llamar backend API vía Retrofit
 * 6. Mapear response DTO a domain model (RefundReceipt)
 * 7. Manejar errores de red y business logic errors
 *
 * **Flujo:**
 * ```
 * PaymentViewModel
 *   ↓ (TransType.REFUND completed)
 * RecordRefundUseCase
 *   ↓ (validates context)
 * RefundRecorder
 *   ↓ (validates merchantAccountId)
 * Backend API /tpv/venues/{venueId}/refunds
 * ```
 *
 * **Ejemplo de uso:**
 * ```kotlin
 * val context = PaymentContext.RefundPayment(
 *     venueId = "venue_123",
 *     staffId = "staff_456",
 *     amount = BigDecimal("50.00"),
 *     originalPaymentId = "payment_789",
 *     merchantAccountId = "merchant_abc", // MUST match original payment
 *     blumonSerialNumber = "PAX123456",
 *     refundReason = RefundReason.CUSTOMER_REQUEST
 * )
 *
 * val result = refundRecorder.recordRefund(
 *     context = context,
 *     cardDetails = CardDetails(...),
 *     authorizationNumber = "502511",
 *     referenceNumber = "000000188231"
 * )
 * ```
 */
class RefundRecorder @Inject constructor(
    private val apiService: PaymentApiService,
) {
    companion object {
        private val _registrados = MutableStateFlow(emptyList<String>())

        /**
         * De qué cobro es cada reembolso que Avoqado confirmó desde que abrió la app, venga de la PAX, de la Nexgo o de la cola sin red. «Pagos» lo
         * observa para recargar: el registro puede acabar cuando la cajera ya está en otra pantalla (hz:736a17d8:D3).
         */
        val registrados: StateFlow<List<String>> = _registrados.asStateFlow()

        /** Lo que se eligió antes de otro reembolso de ese cobro ya no vale: su total y su propina son otros (hz:15ec4b14:D7). */
        fun cuantosDe(paymentId: String): Int = registrados.value.count { it == paymentId }

        internal fun avisarRegistrado(paymentId: String) = _registrados.update { it + paymentId }
    }

    /**
     * Records a refund in the backend.
     *
     * @param context Must be PaymentContext.RefundPayment with valid merchantAccountId
     * @param cardDetails Card details from Blumon SDK (for audit trail)
     * @param authorizationNumber Authorization code from Blumon SDK for the REFUND transaction
     * @param referenceNumber Reference number from Blumon SDK for the REFUND transaction
     * @return Result with RefundReceipt on success or Exception on failure
     */
    suspend fun recordRefund(
        context: PaymentContext.RefundPayment,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
        tipRefundCents: Int? = null,
        /**
         * Optional processor tag for backend persistence. Null = backend
         * defaults to `'blumon'` (legacy behavior). Pass `"angelpay"` for
         * Nexgo refunds so reports can separate them.
         */
        processor: String? = null,
    ): Result<RefundReceipt> = withContext(Dispatchers.IO) {
        try {
            // 1. Validate merchantAccountId is present (multi-merchant critical)
            if (context.merchantAccountId.isNullOrBlank()) {
                Timber.e("❌ RefundRecorder: merchantAccountId is required for refund processing")
                return@withContext Result.failure(
                    IllegalArgumentException(
                        "No se puede procesar el reembolso: información del comerciante no disponible. " +
                        "El pago original no tiene información de merchant account."
                    )
                )
            }

            Timber.d(
                "🔄 Recording refund | venue=${context.venueId} | originalPayment=${context.originalPaymentId} | " +
                "amount=${context.amount} | merchant=${context.merchantAccountId} | reason=${context.refundReason}"
            )

            // 2. Build request DTO
            val request = buildRefundRequest(
                context = context,
                cardDetails = cardDetails,
                authorizationNumber = authorizationNumber,
                referenceNumber = referenceNumber,
                tipRefundCents = tipRefundCents,
                processor = processor,
            )
            val idempotencyKey = context.idempotencyKey
            val correlacion = UUID.randomUUID().toString()

            // 3. Call backend API
            val response = apiService.recordRefund(
                venueId = context.venueId,
                request = request,
                idempotencyKey = idempotencyKey,
                correlationId = correlacion,
            )

            // 4. Process response
            // 🔴 Todo HTTP no-2xx sale como `BackendHttpException(código, mensaje amigable)`: el mensaje
            // es lo que ve el cajero; el código es lo que `classifySyncFailure` necesita para decidir si
            // un reembolso encolado se reintenta (401/408/429/5xx) o es rechazo definitivo (400/404/422,
            // y sólo si lo contestó Avoqado: ver [motivoDeAvoqado]).
            when {
                response.isSuccessful && response.body() != null -> {
                    val body = response.body()!!
                    val receipt = RefundReceipt(
                        refundId = body.data.id,
                        originalPaymentId = body.data.originalPaymentId,
                        receiptUrl = body.data.digitalReceipt?.receiptUrl,
                        accessKey = body.data.digitalReceipt?.accessKey,
                        amount = body.data.amount,
                        status = body.data.status,
                        autofacturaAvailable = body.data.digitalReceipt?.autofacturaAvailable ?: false,
                    )

                    Timber.i(
                        "✅ Refund recorded | refundId=${receipt.refundId} | " +
                        "originalPayment=${receipt.originalPaymentId} | amount=${receipt.amount}"
                    )

                    avisarRegistrado(context.originalPaymentId)
                    Result.success(receipt)
                }

                response.code() in PERMANENT_HTTP_CODES -> {
                    // hz:876d904b:D1 · hz:ac5a6c53:D2: la cajera lee el motivo del SERVIDOR («de este cobro sólo quedan…», «Avoqado ya
                    // abrió un caso…»). Si no lo contestó Avoqado, el SERVIDOR nunca supo de este reembolso y el dinero ya salió: es el
                    // camino, no un rechazo. Sale como fallo de red y la cola lo vuelve a mandar con la misma llave.
                    val motivo = motivoDeAvoqado(response, correlacion)
                    Timber.w("⚠️ Refund ${response.code()} | originalPayment=${context.originalPaymentId} | correlacion=$correlacion | deAvoqado=${motivo != null}")
                    Result.failure(
                        if (motivo != null) BackendHttpException(response.code(), motivo)
                        else IOException("Respuesta ${response.code()} que no es de Avoqado")
                    )
                }

                response.code() == 401 -> {
                    Timber.w("⚠️ Unauthorized (401) - Token may be expired")
                    Result.failure(
                        BackendHttpException(
                            response.code(),
                            "Token de autenticación inválido o expirado. " +
                            "Por favor, cierra sesión y vuelve a iniciar sesión."
                        )
                    )
                }

                response.code() == 403 -> {
                    Timber.w("⚠️ Forbidden (403) - Missing refunds:create permission or role not authorized")
                    Result.failure(
                        BackendHttpException(
                            response.code(),
                            "No tienes permisos para procesar reembolsos. " +
                            "Solo administradores y gerentes pueden realizar reembolsos."
                        )
                    )
                }

                response.code() == 409 -> {
                    Timber.w("⚠️ Conflict (409) - Payment already fully refunded or concurrent refund")
                    Result.failure(
                        BackendHttpException(
                            response.code(),
                            "Este pago ya fue reembolsado completamente o hay otro reembolso en proceso."
                        )
                    )
                }

                response.code() == 429 -> {
                    Timber.w("⚠️ Rate Limit (429) - Too many requests")
                    Result.failure(
                        BackendHttpException(
                            response.code(),
                            "Demasiadas solicitudes. Por favor, espera un momento e intenta nuevamente."
                        )
                    )
                }

                response.code() in 500..599 -> {
                    Timber.e("❌ Server Error (${response.code()}) - ${response.message()}")
                    Result.failure(
                        BackendHttpException(
                            response.code(),
                            "Error del servidor (${response.code()}). " +
                            "Por favor, intenta nuevamente en unos minutos."
                        )
                    )
                }

                else -> {
                    Timber.e("❌ Unknown error (${response.code()}) - ${response.message()}")
                    Result.failure(
                        BackendHttpException(
                            response.code(),
                            "Error desconocido (${response.code()}): ${response.message()}"
                        )
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            // 🔴 Se devuelve TAL CUAL (auditoría de Codex F3, 4-sep-2026): `classifySyncFailure` lo
            // reconoce como fallo de red → Retryable. Envolverlo en una `Exception` pelona —como se
            // hacía— lo volvía inclasificable, igual que los 4xx de arriba: con este recorder la rama
            // «permanente» (400/404/422) de la cola de reembolsos era INALCANZABLE.
            Timber.e(e, "❌ Failed to record refund (red)")
            Result.failure(e)
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to record refund")
            Result.failure(
                Exception(
                    "Error registrando el reembolso: ${e.message ?: "Error desconocido"}. " +
                    "Verifica tu conexión a internet.",
                    e,
                )
            )
        }
    }

    /**
     * El `message` de un rechazo que contestó NUESTRO servidor, o null si no se puede afirmar. Pide las dos cosas:
     * - que regrese el mismo `X-Correlation-ID` que salió con ESTA petición, como `conPruebaDeOrigen` de avoqado-android: el
     *   SERVIDOR lo devuelve en toda respuesta (`requestLogger.ts`; medido el 15-dic en producción) y el borde de Render o de
     *   Cloudflare no;
     * - un cuerpo JSON con `message` de texto, que todo rechazo de la API lleva.
     */
    private fun motivoDeAvoqado(response: Response<*>, correlacion: String): String? {
        if (response.headers()["X-Correlation-ID"] != correlacion) return null
        return runCatching {
            JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject.get("message")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(300)
    }

    /**
     * Builds the RefundRequest DTO from domain models.
     *
     * **Conversiones importantes:**
     * - amount: BigDecimal ($50.00) → Int (5000 cents)
     * - refundReason: RefundReason enum → String ("CUSTOMER_REQUEST")
     * - cardBrand: CardBrand enum → String ("VISA", "MASTERCARD")
     * - entryMode: CardEntryMode enum → String ("CHIP", "CONTACTLESS")
     *
     * @return RefundRequest ready to send to backend
     */
    private fun buildRefundRequest(
        context: PaymentContext.RefundPayment,
        cardDetails: CardDetails,
        authorizationNumber: String,
        referenceNumber: String,
        tipRefundCents: Int? = null,
        processor: String? = null,
    ): RefundRequest {
        return RefundRequest(
            // Venue and payment identification
            venueId = context.venueId,
            originalPaymentId = context.originalPaymentId,
            originalOrderId = context.originalOrderId,

            // Amount in cents
            amount = (context.amount * BigDecimal(100)).toInt(),

            // Refund metadata
            reason = context.refundReason.name,
            staffId = context.staffId,
            shiftId = context.shiftId,

            // ⭐ MULTI-MERCHANT CRITICAL
            // These fields ensure refund goes to correct merchant
            merchantAccountId = context.merchantAccountId,
            blumonSerialNumber = context.blumonSerialNumber,

            // Blumon SDK response data (from TransType.REFUND)
            authorizationNumber = authorizationNumber,
            referenceNumber = referenceNumber,

            // Card details (for audit trail)
            maskedPan = cardDetails.maskedPan,
            cardBrand = cardDetails.cardBrand.backendName,
            entryMode = cardDetails.entryMode.toBackendString(),
            idempotencyKey = context.idempotencyKey,

            // Partial refund flag
            isPartialRefund = context.isPartialRefund,

            // Currency
            currency = "MXN",

            // Optional tip-split override — null = backend default (proportional).
            // Does NOT change the Blumon charge; only affects internal booking.
            tipRefundCents = tipRefundCents,

            // Optional processor tag (null = backend defaults to 'blumon')
            processor = processor,
        )
    }
}
