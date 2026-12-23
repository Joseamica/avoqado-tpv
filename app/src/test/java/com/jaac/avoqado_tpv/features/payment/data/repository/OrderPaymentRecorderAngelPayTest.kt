package com.jaac.avoqado_tpv.features.payment.data.repository

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.DigitalReceiptData
import com.jaac.avoqado_tpv.features.payment.data.dto.OrderPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentData
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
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
 * Verifies that serialized-inventory (SIM) proof-of-sale metadata rides along on
 * AngelPay ORDER payments — the path SIM sales take (they always carry an orderId).
 *
 * Guards the "no rompe el cobro normal" property: a normal AngelPay order payment
 * (no SIM) must send `isPortabilidad`/`serialNumbers` as null.
 */
class OrderPaymentRecorderAngelPayTest {

    private val apiService = mockk<PaymentApiService>()
    private val recorder = OrderPaymentRecorder(apiService)

    private fun successResponse(): Response<PaymentResponse> = Response.success(
        PaymentResponse(
            success = true,
            data = PaymentData(
                id = "pmt_1",
                amount = BigDecimal("100.00"),
                tipAmount = BigDecimal.ZERO,
                authorizationNumber = "AUTH",
                referenceNumber = "REF-1",
                digitalReceipt = DigitalReceiptData(
                    id = "rcp_1",
                    accessKey = "key1",
                    receiptUrl = "https://api.avoqado.io/api/v1/public/receipt/key1",
                ),
            ),
        ),
    )

    private fun angelPayOrderContext(
        isPortabilidad: Boolean = false,
        serialNumbers: List<String> = emptyList(),
    ): PaymentContext.AngelPayPayment = PaymentContext.AngelPayPayment(
        venueId = "venue_1",
        staffId = "staff_1",
        amount = BigDecimal("100.00"),
        orderId = "order_1",
        isPortabilidad = isPortabilidad,
        serialNumbers = serialNumbers,
    )

    @Test
    fun `AngelPay order payment with SIM attaches serialNumbers and isPortabilidad`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery {
            apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured))
        } returns successResponse()

        recorder.recordPayment(
            context = angelPayOrderContext(
                isPortabilidad = true,
                serialNumbers = listOf("8952140061234567890"),
            ),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "AUTH",
            referenceNumber = "REF-1",
        )

        assertThat(captured.captured.isPortabilidad).isTrue()
        assertThat(captured.captured.serialNumbers).containsExactly("8952140061234567890")
    }

    @Test
    fun `normal AngelPay order payment leaves serialized fields null`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery {
            apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured))
        } returns successResponse()

        recorder.recordPayment(
            context = angelPayOrderContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "AUTH",
            referenceNumber = "REF-1",
        )

        assertThat(captured.captured.isPortabilidad).isNull()
        assertThat(captured.captured.serialNumbers).isNull()
    }

    @Test
    fun `C4 la cola order AngelPay envia turno, replay booleano, hora de la venta y centavos intactos`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val vivo = angelPayOrderContext().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")
        val fila = QueuedPayment.desdeContexto(vivo, null, CardDetails.CASH, "EFECTIVO", "CASH-replay", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), CardDetails.CASH, "EFECTIVO", "CASH-replay").getOrThrow()

        val esperado = JsonParser.parseString("""{"venueId":"venue_1","amount":10000,"tip":575,"status":"COMPLETED","method":"CASH","source":"AVOQADO_TPV","splitType":"FULLPAYMENT","staffId":"staff_1","paidProductsId":[], "authorizationNumber":"EFECTIVO","referenceNumber":"CASH-replay","maskedPan":"","entryMode":"MANUAL","currency":"MXN","isInternational":false,"idempotencyKey":"k-replay","shiftIdDeLaVenta":"shift_789","isOfflineReplay":true,"createdAtLocal":1762900000000}""")
        assertThat(Gson().toJsonTree(captured.captured)).isEqualTo(esperado)
    }

    @Test
    fun `C4 el cobro order AngelPay en vivo omite turno de venta, replay y hora de la venta en el JSON`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val vivo = angelPayOrderContext().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")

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
    fun `D5 la cola order AngelPay con TARJETA no manda la hora de la venta`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val tarjeta = CardDetails(maskedPan = "411111******1111", cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.CREDIT)
        val fila = QueuedPayment.desdeContexto(angelPayOrderContext().copy(idempotencyKey = "k-tarjeta"), null, tarjeta, "067718", "000000067718", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), "067718", "000000067718").getOrThrow()

        val cuerpo = Gson().toJsonTree(captured.captured).asJsonObject
        assertThat(cuerpo["isOfflineReplay"].asBoolean).isTrue()
        assertThat(cuerpo.has("createdAtLocal")).isFalse()
    }

    // D5 (Codex r1): el cuerpo REAL que sale con una tarjeta de débito — directo y reproducido desde la cola — dice DEBIT_CARD.
    private val debito = CardDetails(maskedPan = "", cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.OTHER, cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.DEBIT)

    @Test
    fun `D5 order AngelPay con debito manda DEBIT_CARD`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()

        recorder.recordPayment(angelPayOrderContext().copy(idempotencyKey = "k-debito"), debito, "067718", "000000067718").getOrThrow()

        assertThat(Gson().toJsonTree(captured.captured).asJsonObject["method"].asString).isEqualTo("DEBIT_CARD")
    }

    @Test
    fun `D5 order AngelPay con debito reproducido desde la cola manda el MISMO DEBIT_CARD`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()
        val fila = QueuedPayment.desdeContexto(angelPayOrderContext().copy(idempotencyKey = "k-debito-cola"), null, debito, "067718", "000000067718", null)

        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), "067718", "000000067718").getOrThrow()

        assertThat(Gson().toJsonTree(captured.captured).asJsonObject["method"].asString).isEqualTo("DEBIT_CARD")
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
    fun `cobro de cuenta AngelPay con TARJETA desde la cola dice hace cuanto se guardo, sin hora`() = runTest {
        val hace40min = 40 * 60_000L
        val enviado = enviadoDesdeLaCola(angelPayOrderContext().copy(merchantAccountId = "cmlah9251000ik628rhkkwhp0").copy(idempotencyKey = "k-edad"), tarjetaDeCocina, System.currentTimeMillis() - hace40min)

        assertThat(enviado.edadDelIntentoMs).isAtLeast(hace40min)
        assertThat(enviado.edadDelIntentoMs).isLessThan(hace40min + 60_000L)
        assertThat(enviado.createdAtLocal).isNull()
    }

    @Test
    fun `cobro de cuenta AngelPay con reloj atrasado despues de guardar manda 0, nunca negativo`() = runTest {
        val enviado = enviadoDesdeLaCola(angelPayOrderContext().copy(merchantAccountId = "cmlah9251000ik628rhkkwhp0").copy(idempotencyKey = "k-atras"), tarjetaDeCocina, System.currentTimeMillis() + 10 * 60_000L)

        assertThat(enviado.edadDelIntentoMs).isEqualTo(0L)
    }

    @Test
    fun `cobro de cuenta AngelPay en EFECTIVO desde la cola no manda edad y conserva la hora de la venta`() = runTest {
        val enviado = enviadoDesdeLaCola(angelPayOrderContext().copy(merchantAccountId = "cmlah9251000ik628rhkkwhp0").copy(idempotencyKey = "k-efectivo"), CardDetails.CASH, 1_762_900_000_000L)

        assertThat(enviado.edadDelIntentoMs).isNull()
        assertThat(enviado.createdAtLocal).isEqualTo(1_762_900_000_000L)
    }

    @Test
    fun `cobro de cuenta AngelPay en linea manda el cuerpo de siempre, letra por letra`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()

        // Con createdAtLocal pero SIN venir de la cola: la edad sólo sale de un reenvío.
        recorder.recordPayment(angelPayOrderContext().copy(merchantAccountId = "cmlah9251000ik628rhkkwhp0").copy(createdAtLocal = 1_762_900_000_000L), tarjetaDeCocina, "067718", "000000067718").getOrThrow()

        assertThat(Gson().toJson(captured.captured)).isEqualTo(
            """{"venueId":"venue_1","amount":10000,"tip":0,"status":"COMPLETED","method":"CREDIT_CARD","source":"AVOQADO_TPV","splitType":"FULLPAYMENT","staffId":"staff_1","paidProductsId":[],"authorizationNumber":"067718","referenceNumber":"000000067718","maskedPan":"411111******1111","cardBrand":"VISA","entryMode":"CHIP","currency":"MXN","isInternational":false,"merchantAccountId":"cmlah9251000ik628rhkkwhp0"}""",
        )
    }

    @Test
    fun `cobro de cuenta AngelPay en EFECTIVO no manda edad aunque traiga la hora del intento`() = runTest {
        val captured = slot<OrderPaymentRequest>()
        coEvery { apiService.recordOrderPayment(venueId = any(), orderId = any(), request = capture(captured)) } returns successResponse()

        recorder.recordPayment(angelPayOrderContext().copy(capturadoEnAparato = 1_763_830_000_000L), CardDetails.CASH, "EFECTIVO", "CASH-1").getOrThrow()

        assertThat(captured.captured.edadDelIntentoMs).isNull()
    }
}
