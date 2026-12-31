package com.jaac.avoqado_tpv.features.payment.data.repository

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure
import com.jaac.avoqado_tpv.features.shift.presentation.textoDelReembolsoRechazado
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/**
 * El recorder REAL contra respuestas HTTP reales — auditoría de Codex F3 (4-sep-2026).
 *
 * Antes, todo HTTP no-2xx salía como `Exception("texto amigable")` y hasta el `IOException` se
 * envolvía: `classifySyncFailure` nunca veía un `BackendHttpException`, así que con el recorder de
 * producción la rama «permanente» de la cola de reembolsos era inalcanzable y un 400/422 se
 * reintentaba como si fuera la red. Las pruebas de la cola no lo veían porque inyectaban el
 * `BackendHttpException` directo al mock del recorder — pasaban por el motivo equivocado.
 */
class RefundRecorderTest {

    private val api = mockk<PaymentApiService>()
    private val recorder = RefundRecorder(api)

    private fun contexto() = PaymentContext.RefundPayment(
        venueId = "v1",
        staffId = "s1",
        shiftId = null,
        amount = BigDecimal("50.00"),
        merchantAccountId = "m1",
        blumonSerialNumber = "SER1",
        idempotencyKey = "k-1",
        originalPaymentId = "pay-orig",
        originalOrderId = null,
        originalTotalAmount = BigDecimal("100.00"),
        refundReason = RefundReason.CUSTOMER_REQUEST,
        isPartialRefund = true,
        originalOperationNumber = 1,
        tipRefundCents = null,
    )

    private val tarjeta = CardDetails(maskedPan = "411111******1111", cardBrand = CardBrand.VISA, entryMode = CardEntryMode.CHIP)

    /** Quién contesta: el SERVIDOR devuelve el `X-Correlation-ID` de la petición (`requestLogger.ts`); un intermediario no. */
    private enum class Contesta { AVOQADO, SIN_MARCA, OTRA_MARCA }

    private fun http(code: Int, cuerpo: String = """{"success":false,"message":"x"}""", quien: Contesta = Contesta.AVOQADO) {
        coEvery { api.recordRefund(any(), any(), any(), any()) } answers {
            val marca = when (quien) {
                Contesta.AVOQADO -> arg<String?>(3)
                Contesta.SIN_MARCA -> null
                Contesta.OTRA_MARCA -> "5ca30faf-8f15-4105-bcda-b27aa054a290"
            }
            val cruda = okhttp3.Response.Builder()
                .request(okhttp3.Request.Builder().url("https://api.avoqado.io/api/v1/tpv/venues/v1/refunds").build())
                .protocol(okhttp3.Protocol.HTTP_2).code(code).message("")
                .apply { marca?.let { header("x-correlation-id", it) } }
                .build()
            Response.error(cuerpo.toResponseBody("application/json".toMediaType()), cruda)
        }
    }

    private suspend fun registrar() = recorder.recordRefund(
        context = contexto(), cardDetails = tarjeta, authorizationNumber = "502511",
        referenceNumber = "000000188231", tipRefundCents = null, processor = null,
    )

    @Test
    fun `P1 un 422 llega como BackendHttpException y la cola lo clasifica PERMANENTE`() = runTest {
        http(422)
        val error = registrar().exceptionOrNull()
        assertThat(error).isInstanceOf(BackendHttpException::class.java)
        assertThat((error as BackendHttpException).statusCode).isEqualTo(422)
        assertThat(classifySyncFailure(error)).isInstanceOf(SyncOutcome.Permanent::class.java)
    }

    @Test
    fun `400 y 404 tambien son permanentes, con su codigo intacto`() = runTest {
        for (code in listOf(400, 404)) {
            http(code)
            val error = registrar().exceptionOrNull() as BackendHttpException
            assertThat(error.statusCode).isEqualTo(code)
            assertThat(classifySyncFailure(error)).isInstanceOf(SyncOutcome.Permanent::class.java)
        }
    }

    @Test
    fun `401 403 409 429 y 500 se reintentan - la sesion, el ritmo y el servidor no son la operacion`() = runTest {
        for (code in listOf(401, 403, 409, 429, 500)) {
            http(code)
            val error = registrar().exceptionOrNull() as BackendHttpException
            assertThat(error.statusCode).isEqualTo(code)
            assertThat(classifySyncFailure(error)).isEqualTo(SyncOutcome.Retryable)
        }
    }

    // hz:ac5a6c53:D2: el dinero ya salió. Un 4xx que armó algo del camino (el borde de Render contesta 404 «Not Found», medido el
    // 15-dic) daba el reembolso por rechazado para siempre y el SERVIDOR nunca se enteraba.
    @Test
    fun `P1 un 400, 404 o 422 que no contesto Avoqado se reintenta como si fuera la red`() = runTest {
        val cuerpos = listOf("", "Not Found", "<html>Bad Request</html>", """{"message":"Bad Request"}""")
        for (quien in listOf(Contesta.SIN_MARCA, Contesta.OTRA_MARCA)) for (code in listOf(400, 404, 422)) for (cuerpo in cuerpos) {
            http(code, cuerpo, quien)
            val error = registrar().exceptionOrNull()
            assertThat(error).isInstanceOf(IOException::class.java)
            assertThat(error!!.message).contains("$code")
            assertThat(classifySyncFailure(error)).isEqualTo(SyncOutcome.Retryable)
        }
    }

    @Test
    fun `cada envio lleva su propio X-Correlation-ID y la misma llave de idempotencia`() = runTest {
        http(400)
        repeat(2) { registrar() }
        val marcas = mutableListOf<String?>()
        coVerify(exactly = 2) { api.recordRefund(any(), any(), "k-1", captureNullable(marcas)) }
        assertThat(marcas).containsNoDuplicates()
        assertThat(marcas).doesNotContain(null)
    }

    @Test
    fun `con la marca de Avoqado pero sin un motivo legible tampoco es definitivo`() = runTest {
        val cuerpos = listOf("", "<pre>Cannot POST</pre>", """{"success":false}""", """{"message":"  "}""", """{"message":false}""", """{"message":{"a":1}}""")
        for (code in listOf(400, 404, 422)) for (cuerpo in cuerpos) {
            http(code, cuerpo)
            assertThat(classifySyncFailure(registrar().exceptionOrNull())).isEqualTo(SyncOutcome.Retryable)
        }
    }

    // hz:876d904b:D1: el 400 traía el motivo real («de este cobro sólo quedan…», «Avoqado ya abrió un caso…») y la terminal
    // lo tiraba. Ahora lo lee el cajero en la tarjeta roja del cierre de caja.
    @Test
    fun `el 400, el 404 y el 422 traen el motivo que manda el servidor, con su codigo intacto`() = runTest {
        val motivo = "No se encontró el cobro de este reembolso en esta sucursal. Avoqado ya abrió un caso para revisarlo con tu gerente."
        for (code in listOf(400, 404, 422)) {
            http(code, """{"message":"$motivo"}""")
            val error = registrar().exceptionOrNull() as BackendHttpException
            assertThat(error.message).isEqualTo(motivo)
            assertThat(error.statusCode).isEqualTo(code)
            // Lo que lee la cajera en el cierre: el motivo, y sin pedirle al gerente que lo concilie a mano.
            val fila = (classifySyncFailure(error) as SyncOutcome.Permanent).reason
            assertThat(textoDelReembolsoRechazado(fila)).isEqualTo(
                "No se pudo registrar. Motivo: ${motivo.removeSuffix(".")}. El reembolso SÍ se hizo — NO lo repitas.",
            )
        }
    }

    @Test
    fun `el 409 se queda como estaba - se reintenta y nadie lee su motivo`() = runTest {
        http(409, """{"message":"El cobro cambió mientras iniciaba el reembolso"}""")
        assertThat(registrar().exceptionOrNull()!!.message).contains("Este pago ya fue reembolsado completamente")
    }

    @Test
    fun `un motivo larguisimo se corta a 300 caracteres`() = runTest {
        http(400, """{"message":"${"a".repeat(1000)}"}""")
        assertThat(registrar().exceptionOrNull()!!.message).hasLength(300)
    }

    @Test
    fun `P1 un IOException NO se envuelve - sigue siendo fallo de red reintentable`() = runTest {
        coEvery { api.recordRefund(any(), any(), any(), any()) } throws IOException("sin red")
        val error = registrar().exceptionOrNull()
        assertThat(error).isInstanceOf(IOException::class.java)
        assertThat(classifySyncFailure(error)).isEqualTo(SyncOutcome.Retryable)
    }

    @Test
    fun `un 200 devuelve el recibo`() = runTest {
        coEvery { api.recordRefund(any(), any(), any(), any()) } returns Response.success(mockk<RefundResponse>(relaxed = true))
        assertThat(registrar().isSuccess).isTrue()
    }

    /** hz:736a17d8:D3: «Pagos» recarga con este aviso; si no se registró, no hay nada nuevo que enseñar. */
    @Test
    fun `avisa a Pagos solo cuando Avoqado confirma el reembolso`() = runTest {
        val antes = RefundRecorder.registrados.value
        http(500)
        registrar()
        assertThat(RefundRecorder.registrados.value).isEqualTo(antes)
        coEvery { api.recordRefund(any(), any(), any(), any()) } returns Response.success(mockk<RefundResponse>(relaxed = true))
        registrar()
        assertThat(RefundRecorder.registrados.value).isEqualTo(antes + "pay-orig")
    }
}
