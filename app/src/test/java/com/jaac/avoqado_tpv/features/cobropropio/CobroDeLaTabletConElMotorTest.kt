package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.remotepayment.DecisionDelVinculo
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalRequestStatusResponse
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos
import com.jaac.avoqado_tpv.features.payment.presentation.PaymentViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Hito 3, POS → TPV (Tasks 2, 4 y 5): lo que manda la tablet se cobra con el motor. La pantalla de verdad (`ArmadoDelMotor`) con el motor
 * guionizado; lo que contesta la bandeja lo prueba `BandejaConElMotorRoomTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CobroDeLaTabletConElMotorTest {

    private fun conArmado(armado: ArmadoDelMotor = ArmadoDelMotor(), prueba: ArmadoDelMotor.() -> Unit) = try {
        assumeElMotorSeOfrece()
        armado.prueba()
    } finally {
        armado.cerrar()
    }

    private val solicitudes = CopyOnWriteArrayList<SolicitudDeVenta>()
    private val vivas = CopyOnWriteArrayList<MotorDelProceso.SolicitudViva?>()

    private fun ArmadoDelMotor.cobraLaTablet(entrada: PaymentViewModel.() -> Unit = { submitAmount("100.00") }) {
        every { motorDelProceso.solicitudViva = any() } answers { vivas += firstArg<MotorDelProceso.SolicitudViva?>() }
        every { motorDelProceso.solicitudViva } answers { vivas.lastOrNull() }
        vm.setSocketPaymentSource("SOCKET", REQ)
        metodoDePago(entrada)
        vm.startPayment((vm.state.value as PaymentState.SelectingMerchant).subtotal) // como lo llama la pantalla
    }

    /** El motor contesta [final] y deja su fila en [estado]; `antes` corre con la tarjeta ya leída. */
    private fun ArmadoDelMotor.elMotorTermina(final: FinalDelMotor, estado: EstadoDelIntento? = null, antes: suspend () -> Unit = {}) {
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            val s = firstArg<SolicitudDeVenta>()
            solicitudes += s
            every { libreta.buscar(s.id) } returns estado?.let { fila(s.id, it) }
            withContext(NonCancellable) { antes() } // D10: como el de verdad (`CobroConElMotor.cobrar`): la pantalla que se va no lo termina
            final
        }
        vm.registroDelMotor = { RegistroDelFolio("pay-1", ArmadoDelMotor.recibo()) }
    }

    private val cobrado = FinalDelMotor.Cobrado(
        AprobadoDelMotor(CardDetails("****4242", CardBrand.VISA, CardEntryMode.CONTACTLESS), "AUT123", "ref-1", 4_321),
    )

    private fun ArmadoDelMotor.avisosALaTablet(status: String, veces: Int) =
        verify(exactly = veces) { socket.emitTerminalPaymentResult(REQ, status, any(), any(), any(), any(), any(), any(), any(), any()) }

    private fun ArmadoDelMotor.nadieCobro() = coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }

    private fun contexto(): JsonObject = JsonParser.parseString(solicitudes.single().caja!!.contextoJson).asJsonObject

    // ── La venta entra al motor ─────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `450 mas 50 de la tablet, el banco cobra 500 y se registra 450 mas 50 con su cuenta y su solicitud`() = conArmado {
        elMotorTermina(cobrado)
        cobraLaTablet { submitAmountConPropinaYaElegida("450.00", 5_000, orderId = ORDEN, orderNumber = "ORD-1") }
        esperar("el éxito") { (vm.state.value as? PaymentState.Success)?.receipt != null }

        val s = solicitudes.single()
        assertEquals(50_000L, s.importeCentavos)
        assertEquals(Origen.VINCULADO_AL_POS, s.origen)
        val c = contexto()
        assertEquals(0, BigDecimal("450").compareTo(c["amount"].asBigDecimal))
        assertEquals(0, BigDecimal("50").compareTo(c["tip"].asBigDecimal))
        assertEquals(ORDEN, c["orderId"].asString)
        assertEquals(REQ, c["terminalPaymentRequestId"].asString)
        verify(exactly = 1) { socket.emitTerminalPaymentResult(REQ, "success", "pay-1", any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `sin cuenta va como venta suelta con su solicitud`() = conArmado {
        elMotorTermina(cobrado)
        cobraLaTablet()
        esperar("el éxito") { (vm.state.value as? PaymentState.Success)?.receipt != null }

        assertFalse(contexto().has("orderId"))
        assertEquals(REQ, contexto()["terminalPaymentRequestId"].asString)
    }

    // ── La liga (S1) ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `el folio se liga antes de abrir el lector`() = conArmado {
        val orden = CopyOnWriteArrayList<String>()
        coEvery { ledger.capacidadDeVinculo(REQ) } returns 1
        coEvery { socket.emitAttemptOpened(REQ, any()) } coAnswers { orden += "liga ${secondArg<String>()}"; DecisionDelVinculo.Cobrar }
        elMotorTermina(cobrado) { orden += "lector" }
        cobraLaTablet()
        esperar("cobrado") { vm.state.value is PaymentState.Success }

        assertEquals(listOf("liga ${solicitudes.single().id.valor}", "lector"), orden.toList())
    }

    @Test fun `un SERVIDOR sin la liga no se espera, y sin respuesta se cobra igual`() {
        for (capacidad in listOf(0, 1)) conArmado {
            coEvery { ledger.capacidadDeVinculo(REQ) } returns capacidad
            coEvery { socket.emitAttemptOpened(any(), any()) } returns DecisionDelVinculo.Legacy("sin ACK")
            elMotorTermina(cobrado)
            cobraLaTablet()
            esperar("cobrado") { vm.state.value is PaymentState.Success }
            coVerify(exactly = capacidad) { socket.emitAttemptOpened(any(), any()) }
        }
    }

    @Test fun `lo que el SERVIDOR no deja cobrar no pide tarjeta y dice por que`() {
        for ((decision, texto, reintentar) in listOf(
            Triple(DecisionDelVinculo.NoEjecutable("CANCELLED", "LINKED"), CobroRemotoDelPos.noEjecutable("CANCELLED", false), false),
            Triple(DecisionDelVinculo.NoEjecutable("COMPLETED", "LINKED"), CobroRemotoDelPos.noEjecutable("COMPLETED", true), false),
            Triple(DecisionDelVinculo.NoEsDuena, CobroRemotoDelPos.NO_ES_LA_DUENA, false),
            Triple(DecisionDelVinculo.LlaveAjena, CobroRemotoDelPos.LLAVE_RECHAZADA, true),
            Triple(DecisionDelVinculo.Invalida, CobroRemotoDelPos.LLAVE_RECHAZADA, true),
        )) conArmado {
            coEvery { ledger.capacidadDeVinculo(REQ) } returns 1
            coEvery { socket.emitAttemptOpened(any(), any()) } returns decision
            cobraLaTablet()

            val error = esperarError()
            assertEquals("$decision", texto, error.message)
            assertEquals("$decision", reintentar, error.canRetry)
            assertFalse("$decision", vm.isPaymentInProgress.value)
            nadieCobro()
        }
    }

    // ── La segunda pregunta, con la tarjeta ya leída ────────────────────────────────────────────────────────────────────

    private fun estado(ejecutable: Boolean) = Response.success(TerminalRequestStatusResponse(
        success = true, requestId = REQ, request = JsonObject().apply { addProperty("status", if (ejecutable) "SENT" else "FAILED") }, ejecutable = ejecutable,
    ))

    /** Regresa si la venta salió al banco, con la conexión [antes] y [despues] de leer la tarjeta. */
    private fun conConexion(antes: String?, despues: String?, preguntas: Int, comprobar: ArmadoDelMotor.() -> Unit = {}): Boolean {
        var salio = false
        conArmado {
            var conexion = antes
            every { socket.idDeConexion() } answers { conexion }
            coEvery { attemptApi.getRequestStatus(any(), REQ) } returnsMany listOf(estado(true), estado(false))
            elMotorTermina(FinalDelMotor.NoSeCobro, EstadoDelIntento.NO_SALIO) {
                conexion = despues
                salio = checkNotNull(antesDeEnviar)()
            }
            cobraLaTablet()
            esperarError()
            coVerify(exactly = preguntas) { attemptApi.getRequestStatus(any(), REQ) }
            comprobar()
        }
        return salio
    }

    @Test fun `con la misma conexion no se pregunta otra vez`() {
        assertTrue(conConexion("c-1", "c-1", preguntas = 1))
    }

    @Test fun `si la conexion cambio o nunca la hubo y el SERVIDOR ya la cerro, nada sale al banco`() {
        for ((antes, despues) in listOf("c-1" to "c-2", "c-1" to null, null to null)) {
            assertFalse("$antes a $despues", conConexion(antes, despues, preguntas = 2) {
                val error = esperarError()
                assertEquals(CobroRemotoDelPos.SOLICITUD_CERRADA, error.message)
                assertFalse("cobrarla otra vez sería otra venta", error.canRetry)
                assertFalse(vm.isPaymentInProgress.value)
                avisosALaTablet("failed", 1)
            })
        }
    }

    // ── Cancelar desde la tablet ────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `la tablet cancela con el lector abierto y la terminal dice que el POS la cancelo`() = conArmado {
        val leyendo = CompletableDeferred<Unit>()
        coEvery { cobro.cortar() } coAnswers { leyendo.complete(Unit); ResultadoDelCorte.CORTADO }
        elMotorTermina(FinalDelMotor.NoSePudo(antesDelBanco = true), EstadoDelIntento.NO_SALIO) { leyendo.await() }
        cobraLaTablet()
        esperar("el motor cobrando") { solicitudes.isNotEmpty() }

        // Como la bandeja: primero el corte del motor y, con él guardado, el aviso a la pantalla.
        val viva = checkNotNull(vivas.last())
        assertEquals(REQ to solicitudes.single().id, viva.requestId to viva.folio)
        assertEquals(ResultadoDelCorte.CORTADO, runBlocking { viva.cortar() })
        vm.manejarCancelacionRemota(SocketEvent.TerminalPaymentCancel(REQ, "pos", "2026-12-23T00:00:00Z", "ACCEPTED"))

        esperar("el flujo terminó") { flujo()?.isCompleted == true }
        assertEquals(CobroRemotoDelPos.CANCELADO_POR_EL_POS, esperarError().message)
        avisosALaTablet("failed", 0)
        assertNull("ya nadie la cobra", vivas.last())
    }

    @Test fun `una venta de la terminal no queda como solicitud de la tablet`() = conArmado {
        elMotorTermina(cobrado)
        metodoDePago()
        vm.startPayment("100.00")
        esperar("cobrado") { vm.state.value is PaymentState.Success }

        assertEquals(Origen.LOCAL_SIN_SOLICITUD, solicitudes.single().origen)
        verify(exactly = 0) { motorDelProceso.solicitudViva = match { it != null } }
        coVerify(exactly = 0) { socket.emitAttemptOpened(any(), any()) }
    }

    @Test fun `la pantalla que se va espera el corte antes de contestarle a la tablet`() = conArmado {
        val corte = CompletableDeferred<ResultadoDelCorte>()
        coEvery { cobro.cortar() } coAnswers { corte.await() }
        // Como la lectura real: cerrar la pantalla no la termina, la termina el corte. Sin esto, en la prueba (Main = Unconfined)
        // el flujo cancelado a veces acababa antes de que `onCleared` lo mirara y la sonda no esperaba (hz:99798b09:D2).
        elMotorTermina(FinalDelMotor.NoSeCobro, EstadoDelIntento.NO_SALIO) { withContext(NonCancellable) { corte.await() } }
        val antesDeLaSonda = slot<suspend () -> Unit>()
        every { socket.alMorirUnaPantallaDeCobro(any(), any(), capture(antesDeLaSonda)) } returns Unit
        cobraLaTablet()
        esperar("el motor cobrando") { solicitudes.isNotEmpty() }

        morir()

        verify(exactly = 1) { socket.alMorirUnaPantallaDeCobro(REQ, ArmadoDelMotor.VENUE, any()) }
        val espera = Thread { runBlocking { antesDeLaSonda.captured() } }.apply { start() }
        espera.join(300)
        assertTrue("sigue esperando el corte", espera.isAlive)
        corte.complete(ResultadoDelCorte.CORTADO)
        espera.join(2_000)
        assertFalse(espera.isAlive)
    }

    // ── Lo que oye la tablet ────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `en duda la tablet oye timeout al momento y la terminal no ofrece Reintentar`() {
        for ((final, estado) in listOf(
            FinalDelMotor.NoSePudo(antesDelBanco = false) to EstadoDelIntento.NO_SE,
            FinalDelMotor.NoSePudo(antesDelBanco = false) to EstadoDelIntento.ENVIADO,
            // El reverso mandado y sin confirmar: la pantalla ya dice «No se cobró», pero nadie lo ha confirmado.
            FinalDelMotor.NoSeCobro to EstadoDelIntento.NO_SE,
        )) conArmado {
            elMotorTermina(final, estado)
            cobraLaTablet()

            val error = esperarError()
            assertEquals("$final/$estado", mensajeDelFinal(final), error.message)
            assertFalse("$final/$estado", error.canRetry)
            avisosALaTablet("timeout", 1)
            avisosALaTablet("failed", 0)
        }
    }

    @Test fun `con el reverso confirmado o sin salir ofrece Reintentar y sin nadie la tablet oye failed`() {
        for (estado in listOf(EstadoDelIntento.NO_SE_COBRO, EstadoDelIntento.NO_SALIO)) conArmado {
            vm.msAbandonoDelCobroRemoto = 1_000L
            elMotorTermina(FinalDelMotor.NoSeCobro, estado)
            cobraLaTablet()

            assertTrue("$estado", esperarError().canRetry)
            avisosALaTablet("timeout", 0)
            principal.scheduler.advanceTimeBy(1_001)
            esperar("cerrado por abandono") { (vm.state.value as? PaymentState.Error)?.message == CobroRemotoDelPos.CERRADO_POR_ABANDONO }
            avisosALaTablet("cancelled", 1)
        }
    }

    @Test fun `un rechazo del banco le llega a la tablet como rechazo al vencer Reintentar`() = conArmado {
        vm.msAbandonoDelCobroRemoto = 1_000L
        elMotorTermina(FinalDelMotor.Rechazado("Fondos insuficientes"), EstadoDelIntento.RECHAZADO)
        cobraLaTablet()

        assertTrue(esperarError().canRetry)
        principal.scheduler.advanceTimeBy(1_001)
        verify(timeout = 2_000, exactly = 1) {
            socket.emitTerminalPaymentResult(REQ, "failed", any(), any(), any(), any(), any(), any(), "PROCESSOR_DECLINED", any())
        }
        avisosALaTablet("timeout", 0)
    }

    @Test fun `en TPV SOLA la duda no cambia, No se cobro ofrece Reintentar`() = conArmado {
        elMotorTermina(FinalDelMotor.NoSeCobro, EstadoDelIntento.NO_SE)
        metodoDePago()
        vm.startPayment("100.00")

        assertTrue(esperarError().canRetry)
        verify(exactly = 0) { socket.emitTerminalPaymentResult(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `una fila que no se puede leer cuenta como duda y sin fila nada salio`() = conArmado {
        val folio = AttemptId.nuevo()
        every { libreta.buscar(folio) } throws IllegalStateException("base")
        assertTrue(runBlocking { quedoEnDuda(libreta, folio, alcance) })
        every { libreta.buscar(folio) } returns null
        assertFalse(runBlocking { quedoEnDuda(libreta, folio, alcance) })
    }

    private fun fila(id: AttemptId, estado: EstadoDelIntento) = IntentoEntity(
        attemptId = id.valor, operacion = Operacion.VENTA, venueId = ArmadoDelMotor.VENUE, importeCentavos = 10_000L, vinculado = true,
        posId = ArmadoDelMotor.POS_ID, serieBlumon = ArmadoDelMotor.SERIE, ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba",
        origen = Origen.VINCULADO_AL_POS, estado = estado,
    )

    private companion object {
        const val REQ = "req-1"
        const val ORDEN = "cm1orden0001"
    }
}
