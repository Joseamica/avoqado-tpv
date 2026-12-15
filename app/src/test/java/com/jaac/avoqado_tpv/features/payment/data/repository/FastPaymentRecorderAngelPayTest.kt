package com.jaac.avoqado_tpv.features.payment.data.repository

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.DigitalReceiptData
import com.jaac.avoqado_tpv.features.payment.data.dto.FastPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentData
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Test
import retrofit2.Response
import java.math.BigDecimal

/**
 * Verifies serialized-inventory (SIM) metadata (isPortabilidad/serialNumbers) rides
 * along on AngelPay FAST payments (order-less). Symmetry with
 * [OrderPaymentRecorderAngelPayTest]; also guards the "normal payment unchanged"
 * property. Proof-of-sale photos are NOT part of the payment record — they're POSTed
 * separately, post-payment, keyed by paymentId (mirrors Blumon).
 */
class FastPaymentRecorderAngelPayTest {

    private val apiService = mockk<PaymentApiService>()
    private val recorder = FastPaymentRecorder(apiService)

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

    private fun angelPayFastContext(
        isPortabilidad: Boolean = false,
        serialNumbers: List<String> = emptyList(),
    ): PaymentContext.AngelPayPayment = PaymentContext.AngelPayPayment(
        venueId = "venue_1",
        staffId = "staff_1",
        amount = BigDecimal("100.00"),
        orderId = null, // order-less → FastPaymentRecorder
        isPortabilidad = isPortabilidad,
        serialNumbers = serialNumbers,
    )

    @Test
    fun `AngelPay fast payment with SIM attaches isPortabilidad and serialNumbers`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery {
            apiService.recordFastPayment(venueId = any(), request = capture(captured))
        } returns successResponse()

        recorder.recordPayment(
            context = angelPayFastContext(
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
    fun `normal AngelPay fast payment leaves serialized fields null`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery {
            apiService.recordFastPayment(venueId = any(), request = capture(captured))
        } returns successResponse()

        recorder.recordPayment(
            context = angelPayFastContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "AUTH",
            referenceNumber = "REF-1",
        )

        assertThat(captured.captured.isPortabilidad).isNull()
        assertThat(captured.captured.serialNumbers).isNull()
    }

    @Test
    fun `C4 la cola fast AngelPay envia turno, replay booleano, hora de la venta y centavos intactos`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
        val vivo = angelPayFastContext().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")
        val fila = QueuedPayment.desdeContexto(vivo, null, CardDetails.CASH, "EFECTIVO", "CASH-replay", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), CardDetails.CASH, "EFECTIVO", "CASH-replay").getOrThrow()

        val esperado = JsonParser.parseString("""{"venueId":"venue_1","amount":10000,"tip":575,"status":"COMPLETED","method":"CASH","source":"AVOQADO_TPV","splitType":"FULLPAYMENT","staffId":"staff_1","authorizationNumber":"EFECTIVO","referenceNumber":"CASH-replay","maskedPan":"","entryMode":"MANUAL","currency":"MXN","isInternational":false,"idempotencyKey":"k-replay","shiftIdDeLaVenta":"shift_789","isOfflineReplay":true,"createdAtLocal":1762900000000}""")
        assertThat(Gson().toJsonTree(captured.captured)).isEqualTo(esperado)
    }

    @Test
    fun `C4 el cobro fast AngelPay en vivo omite turno de venta, replay y hora de la venta en el JSON`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
        val vivo = angelPayFastContext().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")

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
    fun `D5 la cola fast AngelPay con TARJETA no manda la hora de la venta`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
        val tarjeta = CardDetails(maskedPan = "411111******1111", cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.CREDIT)
        val fila = QueuedPayment.desdeContexto(angelPayFastContext().copy(idempotencyKey = "k-tarjeta"), null, tarjeta, "067718", "000000067718", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), "067718", "000000067718").getOrThrow()

        val cuerpo = Gson().toJsonTree(captured.captured).asJsonObject
        assertThat(cuerpo["isOfflineReplay"].asBoolean).isTrue()
        assertThat(cuerpo.has("createdAtLocal")).isFalse()
    }

    // D5 (Codex r1): el cuerpo REAL que sale con una tarjeta de débito — directo y reproducido desde la cola — dice DEBIT_CARD.
    private val debito = CardDetails(maskedPan = "", cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.OTHER, cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.DEBIT)

    @Test
    fun `D5 fast AngelPay con debito manda DEBIT_CARD`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()

        recorder.recordPayment(angelPayFastContext().copy(idempotencyKey = "k-debito"), debito, "067718", "000000067718").getOrThrow()

        assertThat(Gson().toJsonTree(captured.captured).asJsonObject["method"].asString).isEqualTo("DEBIT_CARD")
    }

    @Test
    fun `D5 fast AngelPay con debito reproducido desde la cola manda el MISMO DEBIT_CARD`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
        val fila = QueuedPayment.desdeContexto(angelPayFastContext().copy(idempotencyKey = "k-debito-cola"), null, debito, "067718", "000000067718", null)

        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), "067718", "000000067718").getOrThrow()

        assertThat(Gson().toJsonTree(captured.captured).asJsonObject["method"].asString).isEqualTo("DEBIT_CARD")
    }

    @Test
    fun `el recibo del Pago rapido trae el numero de venta que devolvio el SERVIDOR, y sin el queda nulo`() = runTest {
        val conNumero = successResponse().body()!!.let { it.copy(data = it.data.copy(orderNumber = "FAST-1765728000182473")) }
        coEvery { apiService.recordFastPayment(venueId = any(), request = any()) } returns Response.success(conNumero)
        val con = recorder.recordPayment(angelPayFastContext(), CardDetails.CASH, "EFECTIVO", "CASH-1").getOrThrow()
        assertThat(con.orderNumber).isEqualTo("FAST-1765728000182473")

        coEvery { apiService.recordFastPayment(venueId = any(), request = any()) } returns successResponse()
        val sin = recorder.recordPayment(angelPayFastContext(), CardDetails.CASH, "EFECTIVO", "CASH-2").getOrThrow()
        assertThat(sin.orderNumber).isNull()
    }
}
