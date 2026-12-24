package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.PostFast
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.PostOrden
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentInbox
import com.jaac.avoqado_tpv.features.cobropropio.RegistradorDelMotor
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery.Companion.seRegistraraSolaDelMotor
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.payments.domain.models.ResultadoLigaRecibo
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.math.BigDecimal

/**
 * Hito 3, entrega 1 (D-6): el aprobado del motor de una CUENTA se registra en su cuenta, una sola vez y con su propina aparte, en vivo o
 * por la pasada. Los dos registradores son los REALES, contra el SERVIDOR simulado (idempotente por llave en las dos rutas).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RegistroDeCuentaTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    @Test(timeout = T) fun `un aprobado de una cuenta se registra en su cuenta y no como venta suelta`() = banco { b ->
        val folio = ventaAprobada(b)

        assertEquals(1, pasada(b))

        assertEquals(listOf(PostOrden(VENUE, ORDEN, folio.valor, folio.valor)), b.servidor.postsOrden.toList())
        assertEquals("nada por la venta suelta", 0, b.servidor.postsFast.size)
        val f = b.fila(folio)!!
        assertEquals(EstadoDelRegistro.REGISTRADO, f.registro)
        assertNotNull("guarda el pago del SERVIDOR", f.servidorPagoId)
        assertEquals("otra pasada no lo vuelve a mandar", 0, pasada(b))
        assertEquals(1, b.servidor.postsOrden.size)
    }

    @Test(timeout = T) fun `el cuerpo lleva 8500 mas 1500 de propina, PERPRODUCT y su renglon`() = banco { b ->
        ventaAprobada(b)

        pasada(b)

        val cuerpo = JsonParser.parseString(b.postsOrden.single().body.clone().readUtf8()).asJsonObject
        assertEquals(8_500, cuerpo["amount"].asInt)
        assertEquals(1_500, cuerpo["tip"].asInt)
        assertEquals("PERPRODUCT", cuerpo["splitType"].asString)
        assertEquals(listOf("cm1renglon01"), cuerpo["paidProductsId"].asJsonArray.map { it.asString })
    }

    /** Hito 3 (POS → TPV): con la solicitud en el cuerpo, el SERVIDOR cierra la de la tablet al registrar, también si la app murió. */
    @Test(timeout = T) fun `el registro lleva la solicitud de la tablet, con cuenta y como venta suelta`() = banco { b ->
        ventaAprobada(b) { contextoDeCuenta(it, solicitud = "req-1") }
        ventaAprobada(b) { contextoSuelto(it, solicitud = "req-2") }

        assertEquals(2, pasada(b))

        fun solicitud(cuerpo: String) = JsonParser.parseString(cuerpo).asJsonObject["terminalPaymentRequestId"].asString
        assertEquals("req-1", solicitud(b.postsOrden.single().body.clone().readUtf8()))
        assertEquals("req-2", solicitud(b.postsFast.single().body.clone().readUtf8()))
    }

    /** Condición 13 (hz:4583764e:D3): la edad abre el caso «Tarjeta aprobada tarde» de Pago rápido, y en una cuenta fecha su comanda. */
    @Test(timeout = T) fun `solo la venta suelta que la cajera ya vio cobrada va sin la edad de su intento`() = banco { b ->
        val vista = ventaAprobada(b) { contextoSuelto(it) }
        val sinVer = ventaAprobada(b) { contextoSuelto(it) }
        val cuenta = ventaAprobada(b)
        val r = recuperacion(b)
        r.laCajeraLoVio(vista)
        r.laCajeraLoVio(cuenta)

        assertEquals(3, runBlocking { r.recoverDelMotor(VENUE, pared(b)) })

        val conEdad = (b.postsFast + b.postsOrden).map { JsonParser.parseString(it.body.clone().readUtf8()).asJsonObject }
            .associate { it["idempotencyKey"].asString to it.has("edadDelIntentoMs") }
        assertEquals(mapOf(vista.valor to false, sinVer.valor to true, cuenta.valor to true), conEdad)
    }

    @Test(timeout = T) fun `respuesta perdida, la segunda pasada manda la misma llave y hay un solo pago`() = banco { p1 ->
        val folio = ventaAprobada(p1)
        val copia = p1.copiarEn("marcarRegistrado", Compuerta.ANTES_DE_ABRIR)
        assertEquals(1, pasada(p1))

        p1.reabrir(copia, "p2").use { p2 ->
            p2.reloj.avanzar(p2.fila(folio)!!.registroArriendoHastaMs!! - pared(p2) + 1)
            assertEquals(1, pasada(p2))

            assertEquals(List(2) { PostOrden(VENUE, ORDEN, folio.valor, folio.valor) }, p2.servidor.postsOrden.toList())
            assertEquals("el SERVIDOR guarda UN solo pago", 1, p2.servidor.pagosFast)
            assertEquals("pago-sim-1", p2.fila(folio)!!.servidorPagoId)
        }
    }

    @Test(timeout = T) fun `404 ORDER_NOT_FOUND se registra una vez como venta suelta con la misma llave`() = banco { b ->
        val folio = ventaAprobada(b)
        b.servidor.rechazoDeLaOrden = { 404 to "ORDER_NOT_FOUND" }

        assertEquals(1, runBlocking { recuperacion(b).apply { laCajeraLoVio(folio) }.recoverDelMotor(VENUE, pared(b)) })

        assertEquals(1, b.servidor.postsOrden.size)
        assertEquals(listOf(PostFast(VENUE, folio.valor, folio.valor)), b.servidor.postsFast.toList())
        val cuerpo = JsonParser.parseString(b.postsFast.single().body.clone().readUtf8()).asJsonObject
        assertEquals("con su importe y su propina", 8_500 to 1_500, cuerpo["amount"].asInt to cuerpo["tip"].asInt)
        assertFalse("la CAJERA la vio cobrada: suelta, tampoco abre el caso de tarjeta tardía", cuerpo.has("edadDelIntentoMs"))
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
    }

    @Test(timeout = T) fun `404 ORDER_NOT_IN_VENUE o sin codigo no se vuelve venta suelta`() {
        for (codigo in listOf("ORDER_NOT_IN_VENUE", null)) banco { b ->
            val folio = ventaAprobada(b)
            b.servidor.rechazoDeLaOrden = { 404 to codigo }
            val ahora = pared(b)

            assertEquals(0, pasada(b))

            assertEquals("$codigo", 0, b.servidor.postsFast.size)
            val f = b.fila(folio)!!
            assertEquals(EstadoDelRegistro.PENDIENTE, f.registro)
            assertEquals(ahora + LedgerApprovalRecovery.pausaBlumon(0), f.registroArriendoHastaMs)
        }
    }

    /** D-6: un 409 quiere decir «no quedó registrado» (otro aparato cambió la cuenta en ese instante), aunque su texto diga otra cosa. */
    @Test(timeout = T) fun `409 y 500 dejan el folio pendiente con su pausa y al volver entra a su cuenta`() {
        for (http in listOf(409, 500)) banco { b ->
            val folio = ventaAprobada(b)
            var caido = true
            b.servidor.rechazoDeLaOrden = { (http to "ORDER_PAYMENT_CONFLICT").takeIf { caido } }

            assertEquals(0, pasada(b))
            caido = false

            val f = b.fila(folio)!!
            assertEquals("$http", EstadoDelRegistro.PENDIENTE to 1, f.registro to f.registroIntentos)
            b.reloj.avanzar(f.registroArriendoHastaMs!! - pared(b) + 1)
            assertEquals(1, pasada(b))
            assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
            assertEquals("nunca como venta suelta", 0, b.servidor.postsFast.size)
        }
    }

    /** Sin esto, la segunda parte de una cuenta dividida espera los 5 min de la pausa por un tropiezo de un segundo. */
    @Test(timeout = T) fun `la primera toma repite un tropiezo de un segundo, la pida la pantalla o la pasada`() {
        for (pantalla in listOf(true, false)) banco { b ->
            val folio = ventaAprobada(b)
            b.servidor.rechazoDeLaOrden = { n -> (503 to null).takeIf { n == 1 } }

            if (pantalla) assertNotNull(runBlocking { RegistradorDelMotor(b.libreta, recuperacion(b)).registrarYa(folio) }?.recibo)
            else assertEquals(1, pasada(b))

            assertEquals("la misma llave las dos veces", List(2) { PostOrden(VENUE, ORDEN, folio.valor, folio.valor) }, b.servidor.postsOrden.toList())
            val f = b.fila(folio)!!
            assertEquals("en una sola toma", EstadoDelRegistro.REGISTRADO to 1, f.registro to f.registroIntentos)
        }
    }

    @Test(timeout = T) fun `un rechazo definitivo no se repite`() = banco { b ->
        val folio = ventaAprobada(b)
        b.servidor.rechazoDeLaOrden = { 422 to null }

        assertNull(runBlocking { RegistradorDelMotor(b.libreta, recuperacion(b)).registrarYa(folio) })

        assertEquals(1, b.servidor.postsOrden.size)
    }

    @Test(timeout = T) fun `desde la segunda toma va un solo POST por pausa`() = banco { b ->
        val folio = ventaAprobada(b)
        b.servidor.rechazoDeLaOrden = { 503 to null }

        assertEquals(0, pasada(b))
        assertEquals("la primera, con sus repeticiones", 5, b.servidor.postsOrden.size)
        b.reloj.avanzar(b.fila(folio)!!.registroArriendoHastaMs!! - pared(b) + 1)
        assertEquals(0, pasada(b))

        assertEquals(6, b.servidor.postsOrden.size)
        assertEquals(2, b.fila(folio)!!.registroIntentos)
    }

    @Test(timeout = T) fun `una venta sin cuenta sigue yendo a fast`() = banco { b ->
        val folio = ventaAprobada(b, contexto = ::contextoSuelto)

        assertEquals(1, pasada(b))

        assertEquals(listOf(PostFast(VENUE, folio.valor, folio.valor)), b.servidor.postsFast.toList())
        assertEquals(0, b.servidor.postsOrden.size)
    }

    /** La venta con SIM llega a «Pendientes» cuando se registra, en vivo o por la pasada; si guardarla falla, el registro no cambia. */
    @Test(timeout = T) fun `una venta registrada avisa una sola vez a lo que sigue, y su falla no cambia el registro`() {
        for (enVivo in listOf(true, false)) for (falla in listOf(true, false)) banco { b ->
            val folio = ventaAprobada(b)
            val avisos = mutableListOf<Pair<String?, String>>()
            val r = recuperacion(b) { c, recibo -> avisos += c.idempotencyKey to recibo.paymentId; if (falla) error("sin espacio") }

            if (enVivo) runBlocking { RegistradorDelMotor(b.libreta, r).registrarYa(folio) }
            runBlocking { r.recoverDelMotor(VENUE, pared(b)) }

            assertEquals("enVivo=$enVivo falla=$falla", listOf(folio.valor to b.fila(folio)!!.servidorPagoId), avisos)
            assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
            assertEquals(1, b.servidor.postsOrden.size)
        }
    }

    /** El cableado de la app: al registrarse, la solicitud de la tablet se cierra con su cobro; una venta de la terminal no toca ninguna. Con SIM, va a «Pendientes». */
    @Test(timeout = T) fun `el registro cierra la solicitud de la tablet, y sin solicitud no cierra nada`() {
        for (solicitud in listOf("req-1", null)) banco { b ->
            val folio = ventaAprobada(b) { contextoDeCuenta(it, solicitud = solicitud, seriales = listOf("sim-1")) }
            val ventas = mockk<ActionableSalesRepository>(relaxed = true)
            val bandeja = mockk<RemotePaymentInbox>()
            coEvery { bandeja.cerrarConCobro(any(), any(), any(), any(), any()) } returns "{}"

            runBlocking { RegistradorDelMotor(b.libreta, cableada(b, ventas, bandeja)).registrarYa(folio) }

            val pago = checkNotNull(b.fila(folio)!!.servidorPagoId)
            coVerify(exactly = if (solicitud != null) 1 else 0) { bandeja.cerrarConCobro("req-1", folio.valor, pago, any(), any()) }
            coVerify(exactly = if (solicitud != null) 1 else 0) { bandeja.cerrarConCobro(any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { ventas.addLocalSale(pago, BigDecimal("85.00"), any(), any(), listOf("sim-1"), VENUE, "staff-prueba") }
        }
    }

    /** hz:6e9bf65f:D8, el cableado de la app: el ticket de un cobro que registró el SERVIDOR se pide con la consulta de la reimpresión. */
    @Test(timeout = T) fun `el ticket de lo que registro el SERVIDOR se pide con la consulta de la reimpresion`() = banco { b ->
        val folio = ventaAprobada(b)
        assertTrue(b.libreta.guardarEvidenciaDelServidor(folio, "pago-del-servidor"))
        val pagos = mockk<PaymentRepository>()
        coEvery { pagos.getReceiptLink(VENUE, "pago-del-servidor") } returns ResultadoLigaRecibo.Obtenida("https://recibos.ejemplo/r/1", false)

        val r = runBlocking { RegistradorDelMotor(b.libreta, cableada(b, pagos = pagos)).registrarYa(folio) }

        assertEquals("https://recibos.ejemplo/r/1", r?.recibo?.receiptUrl)
        assertEquals("el cobro no se vuelve a mandar", 0, b.servidor.postsOrden.size)
    }

    /** El SERVIDOR exige un cuid en la ruta (`recordPaymentParamsSchema`): con otra cosa el cobro no se registraría nunca. */
    @Test fun `un orderId que no es cuid no se podria registrar`() {
        for (malo in listOf("local_4f1c", "3f2b8c1e-0000-4000-8000-000000000000", "")) {
            assertFalse("«$malo»", seRegistraraSolaDelMotor(venta(AttemptId.nuevo()) { contextoDeCuenta(it, malo) }))
        }
        assertTrue(seRegistraraSolaDelMotor(venta(AttemptId.nuevo()) { contextoDeCuenta(it) }))
    }

    /** Un `orderId` presente pero nulo no puede volverse venta suelta en silencio: algo se perdió al congelar el contexto. */
    @Test fun `un orderId nulo en el contexto no se vuelve venta suelta`() {
        val s = venta(AttemptId.nuevo()) { id ->
            JsonParser.parseString(contextoDeCuenta(id)).asJsonObject.apply { add("orderId", null) }.let(JsonObject::toString)
        }
        assertFalse(seRegistraraSolaDelMotor(s))
    }

    // ── el armado ──

    private fun recuperacion(
        b: BancoSobreLaBase,
        alRegistrar: suspend (PaymentContext, PaymentReceipt) -> Unit = { _, _ -> },
    ): LedgerApprovalRecovery {
        val api = apiDe(b)
        return LedgerApprovalRecovery(
            b.db.paymentAttemptDao(), FastPaymentRecorder(api), OrderPaymentRecorder(api),
            libretaDelMotor = { b.libreta }, daoDelMotor = { b.db.libretaDao() }, relojDePared = { pared(b) },
            alRegistrar = alRegistrar,
        )
    }

    /** Con el constructor que usa Hilt: lo que de verdad corre en la app. */
    private fun cableada(
        b: BancoSobreLaBase, ventas: ActionableSalesRepository = mockk(relaxed = true), bandeja: RemotePaymentInbox = mockk(relaxed = true),
        pagos: PaymentRepository = mockk(),
    ): LedgerApprovalRecovery {
        val api = apiDe(b)
        return LedgerApprovalRecovery(
            b.db.paymentAttemptDao(), FastPaymentRecorder(api), OrderPaymentRecorder(api),
            mockk { every { isAuthenticated() } returns true }, mockk { every { isConnected() } returns true }, mockk(relaxed = true), b.db,
            { mockk { every { libreta() } returns b.libreta } }, ventas, { bandeja }, pagos,
        )
    }

    private fun apiDe(b: BancoSobreLaBase) = Retrofit.Builder().baseUrl(b.urlDelServidor + "api/v1/")
        .addConverterFactory(GsonConverterFactory.create()).build().create(PaymentApiService::class.java)

    private fun pasada(b: BancoSobreLaBase): Int = runBlocking { recuperacion(b).recoverDelMotor(VENUE, pared(b)) }

    private fun pared(b: BancoSobreLaBase): Long = b.reloj.pared().toEpochMilli()

    private fun venta(id: AttemptId, tocadoEn: Long = 0, contexto: (AttemptId) -> String) = SolicitudDeVenta(
        id, VENUE, IMPORTE, Origen.LOCAL_SIN_SOLICITUD, tocadoEn = tocadoEn, caja = CajaDelFolio("NO_SHIFT_SYSTEM", null, null, null, contexto(id)),
    )

    /** Una venta REAL del motor: Blumon la aprueba y la libreta deja el registro `PENDIENTE`. */
    private fun ventaAprobada(b: BancoSobreLaBase, contexto: (AttemptId) -> String = { contextoDeCuenta(it) }): AttemptId {
        val s = venta(AttemptId.nuevo(), b.reloj.ahora(), contexto)
        assertTrue(b.esperar(b.cobrar(s)).last() is EventoDeCobro.Aprobado)
        assertEquals(EstadoDelRegistro.PENDIENTE, b.fila(s.id)?.registro)
        return s.id
    }

    /** El contexto que congela la pantalla: $85 de su parte de la cuenta más $15 de propina. */
    private fun contextoDeCuenta(id: AttemptId, orden: String = ORDEN, solicitud: String? = null, seriales: List<String> = emptyList()): String = Gson().toJson(
        PaymentContext.OrderPayment(
            venueId = VENUE, staffId = "staff-prueba", orderId = orden, amount = BigDecimal("85.00"), tip = BigDecimal("15.00"),
            merchantAccountId = "cuenta-prueba", deviceSerialNumber = "serie-prueba", idempotencyKey = id.valor,
            splitType = SplitType.PERPRODUCT, paidProductIds = listOf("cm1renglon01"), shiftMembership = "NO_SHIFT_SYSTEM",
            terminalPaymentRequestId = solicitud, serialNumbers = seriales,
        ),
    )

    private fun contextoSuelto(id: AttemptId, solicitud: String? = null): String = Gson().toJson(
        PaymentContext.FastPayment(
            venueId = VENUE, staffId = "staff-prueba", amount = BigDecimal("100.00"), merchantAccountId = "cuenta-prueba",
            deviceSerialNumber = "serie-prueba", idempotencyKey = id.valor, shiftMembership = "NO_SHIFT_SYSTEM",
            terminalPaymentRequestId = solicitud,
        ),
    )

    private companion object {
        const val T = 60_000L
        const val VENUE = "venue-1"
        const val ORDEN = "cm1orden0001"

        /** $100.00: el Blumon simulado aprueba (centavos `00`). */
        const val IMPORTE = 10_000L
    }
}
