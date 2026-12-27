package com.jaac.avoqado_tpv.features.payment.data.repository

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.DigitalReceiptData
import com.jaac.avoqado_tpv.features.payment.data.dto.OrderPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentData
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.CardNature
import com.jaac.avoqado_tpv.features.payment.domain.model.IssuerCountrySource
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftReplayGate
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.math.BigDecimal

/**
 * Unit tests for [OrderPaymentRecorder] focused on:
 * 1. The `normalizedCashMerchantAccount()` shim that drops `merchantAccountId` for CASH.
 * 2. The `parseBackendErrorMessage()` JSON-error parser cascade.
 *
 * Both helpers are private. We exercise them through the public `recordPayment(...)` API
 * by capturing the [OrderPaymentRequest] sent to the mocked apiService and the resulting
 * [Result.failure] message.
 *
 * Background: production bug 2026-05-06 — see
 * `/Avoqado-HQ/specs/payment-recording-400-audit-2026-05-06.md`.
 */
class OrderPaymentRecorderTest {

    private val apiService = mockk<PaymentApiService>()
    private val recorder = OrderPaymentRecorder(apiService)

    // region — helpers

    private val merchantCuid = "cmlah9251000ik628rhkkwhp0"

    /** Builds an `OrderPayment` context that mimics the production session leaking a CUID. */
    private fun cashContextWithLeakedMerchantId(): PaymentContext.OrderPayment =
        PaymentContext.OrderPayment(
            venueId = "venue_123",
            staffId = "staff_456",
            shiftId = "shift_789",
            orderId = "order_abc",
            amount = BigDecimal("100.00"),
            tip = BigDecimal.ZERO,
            merchantAccountId = merchantCuid, // ← THE BUG: a CUID is set even though this is CASH
            blumonSerialNumber = "",
            splitType = SplitType.FULLPAYMENT,
        )

    private fun cardContext(): PaymentContext.OrderPayment =
        PaymentContext.OrderPayment(
            venueId = "venue_123",
            staffId = "staff_456",
            orderId = "order_abc",
            amount = BigDecimal("100.00"),
            tip = BigDecimal("5.00"),
            merchantAccountId = merchantCuid, // ← legitimately set for cards
            blumonSerialNumber = "AVQD-2841548417",
            splitType = SplitType.FULLPAYMENT,
        )

    private fun successResponse(): Response<PaymentResponse> = Response.success(
        PaymentResponse(
            success = true,
            data = PaymentData(
                id = "pmt_123",
                amount = BigDecimal("100.00"),
                tipAmount = BigDecimal.ZERO,
                authorizationNumber = "EFECTIVO",
                referenceNumber = "CASH-1",
                digitalReceipt = DigitalReceiptData(
                    id = "rcp_1",
                    accessKey = "key1",
                    receiptUrl = "https://api.avoqado.io/api/v1/public/receipt/key1",
                ),
            ),
        ),
    )

    private fun errorResponse(body: String): Response<PaymentResponse> =
        Response.error(
            400,
            body.toResponseBody("application/json".toMediaTypeOrNull()),
        )

    // endregion

    @Test
    fun `recordPayment drops merchantAccountId when method is CASH`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery {
            apiService.recordOrderPayment(
                venueId = any(),
                orderId = any(),
                request = capture(captured),
            )
        } returns successResponse()

        val result = recorder.recordPayment(
            context = cashContextWithLeakedMerchantId(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        assertThat(result.isSuccess).isTrue()
        assertThat(captured.captured.method).isEqualTo("CASH")
        // The shim normalised the leaked CUID to null before the POST.
        assertThat(captured.captured.merchantAccountId).isNull()
    }

    @Test
    fun `recordPayment preserves merchantAccountId when method is CREDIT_CARD`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery {
            apiService.recordOrderPayment(
                venueId = any(),
                orderId = any(),
                request = capture(captured),
            )
        } returns successResponse()

        val cardDetails = CardDetails(
            maskedPan = "411111******1111",
            cardBrand = CardBrand.VISA,
            entryMode = CardEntryMode.CHIP,
            cardNature = CardNature.CREDIT,
        )

        recorder.recordPayment(
            context = cardContext(),
            cardDetails = cardDetails,
            authorizationNumber = "067718",
            referenceNumber = "000000067718",
        )

        // Card flow must NOT be touched by the shim.
        assertThat(captured.captured.method).isEqualTo("CREDIT_CARD")
        assertThat(captured.captured.merchantAccountId).isEqualTo(merchantCuid)
    }

    @Test
    fun `recordPayment sends processor country evidence without changing legacy flag`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(any(), any(), capture(captured)) } returns successResponse()

        val cardDetails = CardDetails(
            maskedPan = "411111******1111",
            cardBrand = CardBrand.VISA,
            entryMode = CardEntryMode.CHIP,
            isInternational = false,
            cardNature = CardNature.CREDIT,
            issuerCountryCode = "US",
            issuerCountrySource = IssuerCountrySource.PROCESSOR,
        )

        recorder.recordPayment(
            context = cardContext(),
            cardDetails = cardDetails,
            authorizationNumber = "067718",
            referenceNumber = "000000067718",
        )

        assertThat(captured.captured.isInternational).isFalse()
        assertThat(captured.captured.issuerCountryCode).isEqualTo("US")
        assertThat(captured.captured.issuerCountrySource).isEqualTo("PROCESSOR")
    }

    @Test
    fun `si cambia la sesion durante el envio se conserva el 426 y se revalida una respuesta exitosa`() = runTest {
        val gate = mockk<ShiftReplayGate>()
        val grabador = OrderPaymentRecorder(apiService, gate)
        val contexto = cashContextWithLeakedMerchantId().copy(shiftMembership = "MANAGED", localShiftSessionId = "local")
        var cambio = false
        coEvery { gate.reference(any(), any()) } coAnswers {
            if (cambio) throw ShiftMappingPendingException()
            "shift_789"
        }
        suspend fun enviar(respuesta: Response<PaymentResponse>): Throwable? {
            cambio = false
            coEvery { apiService.recordOrderPayment(any(), any(), any()) } coAnswers {
                cambio = true
                respuesta
            }
            return grabador.recordPayment(contexto, CardDetails.CASH, "EFECTIVO", "CASH-1").exceptionOrNull()
        }

        val error = enviar(Response.error(426, "{}".toResponseBody()))
        assertThat((error as? BackendHttpException)?.statusCode).isEqualTo(426)
        assertThat(enviar(successResponse())).isInstanceOf(ShiftMappingPendingException::class.java)
    }

    @Test
    fun `recordPayment surfaces parsed JSON message field on 400`() = runTest {
        val backendMessage =
            "Error de validación: merchantAccountId: Card payments require " +
                "merchantAccountId OR blumonSerialNumber for merchant resolution. " +
                "Cash payments should not have merchantAccountId."
        val errorBody = """{"message":"$backendMessage"}"""
        coEvery {
            apiService.recordOrderPayment(any(), any(), any())
        } returns errorResponse(errorBody)

        val result = recorder.recordPayment(
            context = cashContextWithLeakedMerchantId(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        assertThat(result.isFailure).isTrue()
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertThat(message).contains("400")
        assertThat(message).contains("Cash payments should not have merchantAccountId")
        // Should NOT fall back to the opaque HTTP status text.
        assertThat(message).doesNotContain("Error desconocido (400): Bad Request")
    }

    @Test
    fun `recordPayment falls back to error field when message is absent`() = runTest {
        val errorBody = """{"error":"PAYMENT_VALIDATION_FAILED"}"""
        coEvery {
            apiService.recordOrderPayment(any(), any(), any())
        } returns errorResponse(errorBody)

        val result = recorder.recordPayment(
            context = cashContextWithLeakedMerchantId(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        val message = result.exceptionOrNull()?.message.orEmpty()
        assertThat(message).contains("PAYMENT_VALIDATION_FAILED")
    }

    @Test
    fun `recordPayment falls back to raw body when JSON is malformed`() = runTest {
        val rawBody = "<html><body>502 Bad Gateway from Cloudflare</body></html>"
        coEvery {
            apiService.recordOrderPayment(any(), any(), any())
        } returns errorResponse(rawBody)

        val result = recorder.recordPayment(
            context = cashContextWithLeakedMerchantId(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        val message = result.exceptionOrNull()?.message.orEmpty()
        // The first 300 chars of raw body bubble up so a future ops engineer can grep it.
        assertThat(message).contains("502 Bad Gateway from Cloudflare")
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // El 404 dice POR QUÉ (auditoría 2 de Codex, P1 nuevo — 2026-09-07)
    //
    // `PaymentSyncWorker.esOrdenQueYaNoExiste` aceptaba CUALQUIER 404 y reproducía el cobro
    // como venta rápida. Este mismo recorder contesta «Venue or Order not found» a los dos
    // casos: un venue equivocado o una ruta caída convertían una orden VIVA en una venta
    // suelta, y otra terminal podía volver a cobrarla. El servidor ahora manda
    // `code: "ORDER_NOT_FOUND"` y el recorder lo sube tal cual en [BackendHttpException.errorCode];
    // quien decide es el worker, no el texto del mensaje.
    // ═══════════════════════════════════════════════════════════════════════════

    private fun errorResponse404(body: String): Response<PaymentResponse> =
        Response.error(
            404,
            body.toResponseBody("application/json".toMediaTypeOrNull()),
        )

    @Test
    fun `P1 un 404 con code ORDER_NOT_FOUND lo propaga en errorCode`() = runTest {
        coEvery {
            apiService.recordOrderPayment(any(), any(), any())
        } returns errorResponse404("""{"message":"Order order_abc not found in venue venue_123","code":"ORDER_NOT_FOUND"}""")

        val result = recorder.recordPayment(
            context = cardContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        val error = result.exceptionOrNull()
        assertThat(error).isInstanceOf(BackendHttpException::class.java)
        assertThat((error as BackendHttpException).statusCode).isEqualTo(404)
        assertThat(error.errorCode).isEqualTo("ORDER_NOT_FOUND")
    }

    @Test
    fun `P1 un 404 SIN cuerpo deja errorCode nulo - no se adivina que la orden no existe`() = runTest {
        coEvery {
            apiService.recordOrderPayment(any(), any(), any())
        } returns errorResponse404("")

        val result = recorder.recordPayment(
            context = cardContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        val error = result.exceptionOrNull()
        assertThat(error).isInstanceOf(BackendHttpException::class.java)
        assertThat((error as BackendHttpException).errorCode).isNull()
    }

    @Test
    fun `P1 un 404 con un cuerpo que NO es JSON tampoco inventa un codigo`() = runTest {
        coEvery {
            apiService.recordOrderPayment(any(), any(), any())
        } returns errorResponse404("<html><body>404 Not Found</body></html>")

        val result = recorder.recordPayment(
            context = cardContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        assertThat((result.exceptionOrNull() as BackendHttpException).errorCode).isNull()
    }

    @Test
    fun `C4 la cola order PAX envia turno, replay booleano, hora de la venta y centavos intactos`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val vivo = cashContextWithLeakedMerchantId().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")
        val fila = QueuedPayment.desdeContexto(vivo, null, CardDetails.CASH, "EFECTIVO", "CASH-replay", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), CardDetails.CASH, "EFECTIVO", "CASH-replay").getOrThrow()

        val esperado = JsonParser.parseString("""{"venueId":"venue_123","amount":10000,"tip":575,"status":"COMPLETED","method":"CASH","source":"AVOQADO_TPV","splitType":"FULLPAYMENT","staffId":"staff_456","paidProductsId":[], "authorizationNumber":"EFECTIVO","referenceNumber":"CASH-replay","maskedPan":"","entryMode":"MANUAL","currency":"MXN","isInternational":false,"idempotencyKey":"k-replay","shiftIdDeLaVenta":"shift_789","isOfflineReplay":true,"createdAtLocal":1762900000000}""")
        assertThat(Gson().toJsonTree(captured.captured)).isEqualTo(esperado)
    }

    @Test
    fun `C4 el cobro order PAX en vivo omite turno de venta, replay y hora de la venta en el JSON`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val vivo = cashContextWithLeakedMerchantId().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")

        recorder.recordPayment(vivo, CardDetails.CASH, "EFECTIVO", "CASH-replay").getOrThrow()

        val cuerpo = Gson().toJsonTree(captured.captured).asJsonObject
        assertThat(cuerpo.has("shiftIdDeLaVenta")).isFalse()
        assertThat(cuerpo.has("isOfflineReplay")).isFalse()
        assertThat(cuerpo.has("createdAtLocal")).isFalse()
        assertThat(cuerpo["amount"].asInt).isEqualTo(10000)
        assertThat(cuerpo["tip"].asInt).isEqualTo(575)
    }

    // Codex r1 #2: en una fila de TARJETA, `createdAt` es la hora en que falló el registro y se encoló, no la del cobro. Sólo el
    // efectivo manda la hora de la venta; la tarjeta queda fechada a la llegada, como hoy.
    @Test
    fun `D5 la cola order PAX con TARJETA no manda la hora de la venta`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val tarjeta = CardDetails(maskedPan = "411111******1111", cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.CREDIT)
        val fila = QueuedPayment.desdeContexto(cardContext().copy(idempotencyKey = "k-tarjeta"), null, tarjeta, "067718", "000000067718", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), "067718", "000000067718").getOrThrow()

        val cuerpo = Gson().toJsonTree(captured.captured).asJsonObject
        assertThat(cuerpo["isOfflineReplay"].asBoolean).isTrue()
        assertThat(cuerpo.has("createdAtLocal")).isFalse()
    }

    // hz:nube0000:na45839e: una tarjeta que se registra tarde desde la cola dice HACE CUÁNTO fue (duración con el reloj de la terminal).
    private val tarjetaDeCocina = com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails(
        maskedPan = "411111******1111",
        cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA,
        entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP,
        cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.CREDIT,
    )

    private suspend fun enviadoDesdeLaCola(vivo: PaymentContext, tarjeta: CardDetails, guardadaEn: Long): OrderPaymentRequest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        // La cola reconoce el efectivo por sus marcas (EFECTIVO / CASH-…), no por lo que diga el contexto.
        val autorizacion = if (tarjeta.isCash) "EFECTIVO" else "067718"
        val referencia = if (tarjeta.isCash) "CASH-edad" else "000000067718"
        val fila = QueuedPayment.desdeContexto(vivo, null, tarjeta, autorizacion, referencia, null, createdAt = guardadaEn)
        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), autorizacion, referencia).getOrThrow()
        return captured.captured
    }

    @Test
    fun `cobro de cuenta PAX con TARJETA desde la cola dice hace cuanto se guardo, sin hora`() = runTest {
        val hace40min = 40 * 60_000L
        val enviado = enviadoDesdeLaCola(cardContext().copy(idempotencyKey = "k-edad"), tarjetaDeCocina, System.currentTimeMillis() - hace40min)

        assertThat(enviado.edadDelIntentoMs).isAtLeast(hace40min)
        assertThat(enviado.edadDelIntentoMs).isLessThan(hace40min + 60_000L)
        assertThat(enviado.createdAtLocal).isNull()
    }

    @Test
    fun `cobro de cuenta PAX con reloj atrasado despues de guardar manda 0, nunca negativo`() = runTest {
        val enviado = enviadoDesdeLaCola(cardContext().copy(idempotencyKey = "k-atras"), tarjetaDeCocina, System.currentTimeMillis() + 10 * 60_000L)

        assertThat(enviado.edadDelIntentoMs).isEqualTo(0L)
    }

    @Test
    fun `cobro de cuenta PAX en EFECTIVO desde la cola no manda edad y conserva la hora de la venta`() = runTest {
        val enviado = enviadoDesdeLaCola(cardContext().copy(idempotencyKey = "k-efectivo"), CardDetails.CASH, 1_762_900_000_000L)

        assertThat(enviado.edadDelIntentoMs).isNull()
        assertThat(enviado.createdAtLocal).isEqualTo(1_762_900_000_000L)
    }

    @Test
    fun `cobro de cuenta PAX en linea manda el cuerpo de siempre, letra por letra`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()

        // Con createdAtLocal pero SIN venir de la cola: la edad sólo sale de un reenvío.
        recorder.recordPayment(cardContext().copy(createdAtLocal = 1_762_900_000_000L), tarjetaDeCocina, "067718", "000000067718").getOrThrow()

        assertThat(Gson().toJson(captured.captured)).isEqualTo(
            """{"venueId":"venue_123","amount":10000,"tip":500,"status":"COMPLETED","method":"CREDIT_CARD","source":"AVOQADO_TPV","splitType":"FULLPAYMENT","staffId":"staff_456","paidProductsId":[],"authorizationNumber":"067718","referenceNumber":"000000067718","maskedPan":"411111******1111","cardBrand":"VISA","entryMode":"CHIP","currency":"MXN","isInternational":false,"merchantAccountId":"cmlah9251000ik628rhkkwhp0"}""",
        )
    }

    @Test
    fun `cobro de cuenta PAX en EFECTIVO no manda edad aunque traiga la hora del intento`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()

        recorder.recordPayment(cardContext().copy(capturadoEnAparato = 1_763_830_000_000L), CardDetails.CASH, "EFECTIVO", "CASH-1").getOrThrow()

        assertThat(captured.captured.edadDelIntentoMs).isNull()
    }
}
