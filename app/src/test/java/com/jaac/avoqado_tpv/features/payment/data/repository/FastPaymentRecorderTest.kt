package com.jaac.avoqado_tpv.features.payment.data.repository

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.DigitalReceiptData
import com.jaac.avoqado_tpv.features.payment.data.dto.FastPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentData
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.CardNature
import com.jaac.avoqado_tpv.features.payment.domain.model.IssuerCountrySource
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.model.VeredictoDelServidor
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
 * Unit tests for [FastPaymentRecorder] focused on:
 * 1. The `normalizedCashMerchantAccount()` shim that drops `merchantAccountId` for CASH.
 * 2. The `parseBackendErrorMessage()` JSON-error parser cascade.
 *
 * Mirror of [OrderPaymentRecorderTest] — the helpers are duplicated across both
 * recorders, so both must be exercised. If the helpers are ever extracted to a
 * shared file, these test classes should consolidate.
 *
 * Background: production bug 2026-05-06 — see
 * `/Avoqado-HQ/specs/payment-recording-400-audit-2026-05-06.md`.
 */
class FastPaymentRecorderTest {

    private val apiService = mockk<PaymentApiService>()
    private val recorder = FastPaymentRecorder(apiService)

    // region — helpers

    private val merchantCuid = "cmlah9251000ik628rhkkwhp0"

    private fun cashContextWithLeakedMerchantId(): PaymentContext.FastPayment =
        PaymentContext.FastPayment(
            venueId = "venue_123",
            staffId = "staff_456",
            shiftId = "shift_789",
            amount = BigDecimal("100.00"),
            tip = BigDecimal.ZERO,
            merchantAccountId = merchantCuid, // ← THE BUG
            blumonSerialNumber = "",
        )

    private fun cardContext(): PaymentContext.FastPayment =
        PaymentContext.FastPayment(
            venueId = "venue_123",
            staffId = "staff_456",
            amount = BigDecimal("100.00"),
            tip = BigDecimal("5.00"),
            merchantAccountId = merchantCuid, // ← legitimately set for cards
            blumonSerialNumber = "AVQD-2841548417",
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

    /**
     * Respuesta 200 con `digitalReceipt: null` — el cuerpo REAL que manda el backend cuando el
     * pago existente no tiene fila en `DigitalReceipt` (rama idempotente) o cuando
     * `generateDigitalReceipt()` falló en el cobro fresco.
     */
    private fun successResponseWithoutReceipt(): Response<PaymentResponse> = Response.success(
        PaymentResponse(
            success = true,
            data = PaymentData(
                id = "pmt_sin_recibo",
                amount = BigDecimal("70.00"),
                tipAmount = BigDecimal("7.00"),
                authorizationNumber = "486728",
                referenceNumber = "855502456783",
                digitalReceipt = null,
            ),
        ),
    )

    /**
     * Checkpoint 2 (Codex P1-2, 16-sep): el cuerpo REAL de un 201 de SEGUNDA CAPTURA — el servidor conserva el dinero
     * como Payment `PENDING` con `processorData.reconciliation.kind = POSSIBLE_SECOND_CAPTURE` (S0/S3 del checkpoint 1).
     */
    private fun secondCaptureResponse(): Response<PaymentResponse> = Response.success(
        PaymentResponse(
            success = true,
            data = PaymentData(
                id = "pmt_segunda",
                amount = BigDecimal("100.00"),
                tipAmount = BigDecimal("5.00"),
                authorizationNumber = "111222",
                referenceNumber = "260916000001",
                digitalReceipt = null,
                status = "PENDING",
                processorData = com.google.gson.JsonParser.parseString(
                    """{"reconciliation":{"kind":"POSSIBLE_SECOND_CAPTURE","requestId":"req-1","winnerPaymentId":"pmt_ganador"},
                       "registradoVia":"webhook","possibleSecondCapture":true}""",
                ).asJsonObject,
            ),
        ),
    )

    private fun errorResponse(body: String): Response<PaymentResponse> =
        Response.error(
            400,
            body.toResponseBody("application/json".toMediaTypeOrNull()),
        )

    // endregion

    // region Regresión — bucle infinito de Testarudo Café (2026-08-05)

    /**
     * 🔴 REGRESIÓN. `digitalReceipt` venía declarado NO-NULO en el DTO; Gson no respeta la
     * no-nulabilidad de Kotlin, así que un `null` del JSON entraba igual y reventaba con NPE al
     * primer acceso. La NPE se clasificaba como error TRANSITORIO → 5 reintentos internos × 10 del
     * worker = 50 requests por ciclo, indefinidamente. Una terminal de Testarudo Café reintentó el
     * MISMO pago del 23-jun 2,781 veces en 6.3 h (verificado en logs de prod + Crashlytics
     * `FastPaymentRecorder$recordPayment$2` NPE, ref=855502456783).
     *
     * El cobro SIEMPRE estuvo registrado y no hubo doble cargo — la idempotencia del server hizo
     * su trabajo las 2,781 veces. Lo único que faltaba era el QR.
     */
    @Test
    fun `un 2xx con Payment PENDING de segunda captura NO es una venta normal y conserva al ganador`() = runTest {
        coEvery { apiService.recordFastPayment(venueId = any(), request = any()) } returns secondCaptureResponse()

        val receipt = recorder.recordPayment(
            context = cardContext(), cardDetails = CardDetails.CASH, authorizationNumber = "111222", referenceNumber = "260916000001",
        ).getOrThrow()

        // Sigue siendo `success` (el dinero se movió y el servidor lo tiene durable), pero el veredicto lo distingue.
        assertThat(receipt.paymentId).isEqualTo("pmt_segunda")
        assertThat(receipt.serverStatus).isEqualTo("PENDING")
        assertThat(receipt.reconciliationKind).isEqualTo("POSSIBLE_SECOND_CAPTURE")
        assertThat(receipt.winnerPaymentId).isEqualTo("pmt_ganador")
        assertThat(receipt.veredictoDelServidor).isEqualTo(VeredictoDelServidor.SECOND_CAPTURE_EVIDENCE)
        assertThat(receipt.veredictoDelServidor.esVentaNormal).isFalse()
        assertThat(receipt.serverRecordedVia).isEqualTo("webhook")
        // El ganador acreditado es el que nombra el servidor, nunca el Payment PENDING de este intento.
        assertThat(receipt.ganadorAcreditado).isEqualTo("pmt_ganador")
        assertThat(receipt.copy(winnerPaymentId = null).ganadorAcreditado).isNull()
        assertThat(receipt.copy(reconciliationKind = "POSSIBLE_REFERENCE_COLLISION").ganadorAcreditado).isNull()
        assertThat(receipt.copy(reconciliationKind = null).ganadorAcreditado).isNull()
    }

    @Test
    fun `N0b un COMPLETED con la solicitud ligada en el 2xx acredita al ganador`() = runTest {
        coEvery { apiService.recordFastPayment(venueId = any(), request = any()) } returns Response.success(
            PaymentResponse(
                success = true,
                data = PaymentData(
                    id = "pmt_ligado", amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO,
                    authorizationNumber = "123456", referenceNumber = "REF-LIGADA", digitalReceipt = null,
                    status = "COMPLETED", terminalPaymentRequestId = "req-ligada",
                ),
            ),
        )
        val receipt = recorder.recordPayment(
            context = cardContext(), cardDetails = CardDetails.CASH, authorizationNumber = "123456", referenceNumber = "REF-LIGADA",
        ).getOrThrow()
        assertThat(receipt.veredictoDelServidor).isEqualTo(VeredictoDelServidor.RECORDED)
        assertThat(receipt.solicitudLigada).isEqualTo("req-ligada")
        assertThat(receipt.ganadorAcreditado).isEqualTo("pmt_ligado")
    }

    @Test
    fun `un 2xx sin status (servidor anterior) o COMPLETED sigue siendo una venta normal`() = runTest {
        coEvery { apiService.recordFastPayment(venueId = any(), request = any()) } returns successResponse()
        val sinStatus = recorder.recordPayment(
            context = cardContext(), cardDetails = CardDetails.CASH, authorizationNumber = "EFECTIVO", referenceNumber = "CASH-1",
        ).getOrThrow()
        assertThat(sinStatus.serverStatus).isNull()
        assertThat(sinStatus.veredictoDelServidor).isEqualTo(VeredictoDelServidor.RECORDED)
        assertThat(sinStatus.serverRecordedVia).isEqualTo("terminal")
        // N0b: un COMPLETED NO basta — sin la solicitud ligada en el 2xx no acredita ganador (registrado, no ligado).
        assertThat(sinStatus.solicitudLigada).isNull()
        assertThat(sinStatus.ganadorAcreditado).isNull()
        assertThat(sinStatus.copy(solicitudLigada = "req-1").ganadorAcreditado).isEqualTo("pmt_123")
        assertThat(sinStatus.copy(solicitudLigada = "").ganadorAcreditado).isNull()

        assertThat(VeredictoDelServidor.de("COMPLETED", null)).isEqualTo(VeredictoDelServidor.RECORDED)
        assertThat(VeredictoDelServidor.de("completed", "POSSIBLE_SECOND_CAPTURE")).isEqualTo(VeredictoDelServidor.RECORDED)
        assertThat(VeredictoDelServidor.de("PENDING", "POSSIBLE_REFERENCE_COLLISION")).isEqualTo(VeredictoDelServidor.REFERENCE_COLLISION_EVIDENCE)
        assertThat(VeredictoDelServidor.de("PENDING", null)).isEqualTo(VeredictoDelServidor.PENDING_EVIDENCE)
        assertThat(VeredictoDelServidor.de("PROCESSING", "algo-nuevo")).isEqualTo(VeredictoDelServidor.PENDING_EVIDENCE)
        assertThat(VeredictoDelServidor.porNombre("SECOND_CAPTURE_EVIDENCE")).isEqualTo(VeredictoDelServidor.SECOND_CAPTURE_EVIDENCE)
        assertThat(VeredictoDelServidor.porNombre("NOT_RECORDED")).isNull()
        assertThat(VeredictoDelServidor.porNombre(null)).isNull()
    }

    @Test
    fun `recordPayment succeeds when backend returns null digitalReceipt`() = runTest {
        coEvery {
            apiService.recordFastPayment(venueId = any(), request = any())
        } returns successResponseWithoutReceipt()

        val result = recorder.recordPayment(
            context = cardContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "486728",
            referenceNumber = "855502456783",
        )

        // Un recibo faltante NO invalida el cobro: tiene que resolverse OK para que la fila
        // salga de la cola. Si esto falla, el pago se reintenta para siempre.
        assertThat(result.isSuccess).isTrue()
        val receipt = result.getOrThrow()
        assertThat(receipt.paymentId).isEqualTo("pmt_sin_recibo")
        assertThat(receipt.receiptUrl).isEmpty()
        assertThat(receipt.accessKey).isEmpty()
        assertThat(receipt.autofacturaAvailable).isFalse()
    }

    /** El camino normal (CON recibo) sigue intacto: el blindaje no degrada el happy path. */
    @Test
    fun `recordPayment still maps receiptUrl when digitalReceipt is present`() = runTest {
        coEvery {
            apiService.recordFastPayment(venueId = any(), request = any())
        } returns successResponse()

        val result = recorder.recordPayment(
            context = cardContext(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        assertThat(result.isSuccess).isTrue()
        val receipt = result.getOrThrow()
        assertThat(receipt.receiptUrl).isEqualTo("https://api.avoqado.io/api/v1/public/receipt/key1")
        assertThat(receipt.accessKey).isEqualTo("key1")
    }

    // endregion

    @Test
    fun `recordPayment drops merchantAccountId when method is CASH`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery {
            apiService.recordFastPayment(
                venueId = any(),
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
        assertThat(captured.captured.merchantAccountId).isNull()
    }

    @Test
    fun `recordPayment preserves merchantAccountId when method is CREDIT_CARD`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery {
            apiService.recordFastPayment(
                venueId = any(),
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

        assertThat(captured.captured.method).isEqualTo("CREDIT_CARD")
        assertThat(captured.captured.merchantAccountId).isEqualTo(merchantCuid)
    }

    @Test
    fun `D7 la tarjeta recuperada manda la edad de su intento y una venta normal o el efectivo no`() = runTest {
        val captured = mutableListOf<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(any(), capture(captured)) } returns successResponse()
        val tarjeta = CardDetails(
            maskedPan = "411111******1111",
            cardBrand = CardBrand.VISA,
            entryMode = CardEntryMode.CHIP,
            cardNature = CardNature.CREDIT,
        )

        recorder.recordPayment(cardContext().copy(capturadoEnAparato = 1_763_830_000_000L), tarjeta, "067718", "000000067718")
        recorder.recordPayment(cardContext(), tarjeta, "067719", "000000067719")
        recorder.recordPayment(
            cashContextWithLeakedMerchantId().copy(capturadoEnAparato = 1_763_830_000_000L),
            CardDetails.CASH,
            "EFECTIVO",
            "CASH-1",
        )

        // Una DURACIÓN con el reloj de la terminal (ahora − intento), nunca la hora: el servidor la resta a su propia llegada.
        val edad = captured[0].edadDelIntentoMs!!
        assertThat(edad).isAtLeast(System.currentTimeMillis() - 1_763_830_000_000L - 60_000L)
        assertThat(captured.drop(1).map { it.edadDelIntentoMs }).containsExactly(null, null).inOrder()
    }

    @Test
    fun `recordPayment sends issuer evidence without changing legacy international flag`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(any(), capture(captured)) } returns successResponse()

        val cardDetails = CardDetails(
            maskedPan = "477291******5280",
            cardBrand = CardBrand.VISA,
            entryMode = CardEntryMode.CONTACTLESS,
            isInternational = true,
            cardNature = CardNature.CREDIT,
            issuerCountryCode = "0484",
            issuerCountrySource = IssuerCountrySource.EMV_5F28,
        )

        recorder.recordPayment(
            context = cardContext(),
            cardDetails = cardDetails,
            authorizationNumber = "623288",
            referenceNumber = "297648987740",
        )

        assertThat(captured.captured.isInternational).isTrue()
        assertThat(captured.captured.issuerCountryCode).isEqualTo("0484")
        assertThat(captured.captured.issuerCountrySource).isEqualTo("EMV_5F28")
    }

    @Test
    fun `si cambia la sesion durante el envio se conserva el 426 y se revalida una respuesta exitosa`() = runTest {
        val gate = mockk<ShiftReplayGate>()
        val grabador = FastPaymentRecorder(apiService, gate)
        val contexto = cashContextWithLeakedMerchantId().copy(shiftMembership = "MANAGED", localShiftSessionId = "local")
        var cambio = false
        coEvery { gate.reference(any(), any()) } coAnswers {
            if (cambio) throw ShiftMappingPendingException()
            "shift_789"
        }
        suspend fun enviar(respuesta: Response<PaymentResponse>): Throwable? {
            cambio = false
            coEvery { apiService.recordFastPayment(any(), any()) } coAnswers {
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
        coEvery { apiService.recordFastPayment(any(), any()) } returns errorResponse(errorBody)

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
        assertThat(message).doesNotContain("Error desconocido (400): Bad Request")
    }

    @Test
    fun `recordPayment falls back to error field when message is absent`() = runTest {
        val errorBody = """{"error":"PAYMENT_VALIDATION_FAILED"}"""
        coEvery { apiService.recordFastPayment(any(), any()) } returns errorResponse(errorBody)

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
        coEvery { apiService.recordFastPayment(any(), any()) } returns errorResponse(rawBody)

        val result = recorder.recordPayment(
            context = cashContextWithLeakedMerchantId(),
            cardDetails = CardDetails.CASH,
            authorizationNumber = "EFECTIVO",
            referenceNumber = "CASH-1",
        )

        val message = result.exceptionOrNull()?.message.orEmpty()
        assertThat(message).contains("502 Bad Gateway from Cloudflare")
    }

    @Test
    fun `C4 la cola fast PAX envia turno, replay booleano, hora de la venta y centavos intactos`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
        val vivo = cashContextWithLeakedMerchantId().copy(shiftId = "shift_789", tip = BigDecimal("5.75"), idempotencyKey = "k-replay")
        val fila = QueuedPayment.desdeContexto(vivo, null, CardDetails.CASH, "EFECTIVO", "CASH-replay", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), CardDetails.CASH, "EFECTIVO", "CASH-replay").getOrThrow()

        val esperado = JsonParser.parseString("""{"venueId":"venue_123","amount":10000,"tip":575,"status":"COMPLETED","method":"CASH","source":"AVOQADO_TPV","splitType":"FULLPAYMENT","staffId":"staff_456","authorizationNumber":"EFECTIVO","referenceNumber":"CASH-replay","maskedPan":"","entryMode":"MANUAL","currency":"MXN","isInternational":false,"idempotencyKey":"k-replay","shiftIdDeLaVenta":"shift_789","isOfflineReplay":true,"createdAtLocal":1762900000000}""")
        assertThat(Gson().toJsonTree(captured.captured)).isEqualTo(esperado)
    }

    @Test
    fun `C4 el cobro fast PAX en vivo omite turno de venta, replay y hora de la venta en el JSON`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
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
    fun `D5 la cola fast PAX con TARJETA no manda la hora de la venta`() = runTest {
        val captured = slot<FastPaymentRequest>()
        coEvery { apiService.recordFastPayment(venueId = any(), request = capture(captured)) } returns successResponse()
        val tarjeta = CardDetails(maskedPan = "411111******1111", cardBrand = com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand.VISA, entryMode = com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode.CHIP, cardNature = com.jaac.avoqado_tpv.features.payment.domain.model.CardNature.CREDIT)
        val fila = QueuedPayment.desdeContexto(cardContext().copy(idempotencyKey = "k-tarjeta"), null, tarjeta, "067718", "000000067718", null, createdAt = 1_762_900_000_000L)

        recorder.recordPayment(fila.toPaymentContext(), fila.toCardDetails(), "067718", "000000067718").getOrThrow()

        val cuerpo = Gson().toJsonTree(captured.captured).asJsonObject
        assertThat(cuerpo["isOfflineReplay"].asBoolean).isTrue()
        assertThat(cuerpo.has("createdAtLocal")).isFalse()
    }
}
