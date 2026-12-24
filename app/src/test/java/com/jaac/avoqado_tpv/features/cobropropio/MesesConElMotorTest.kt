package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.jaac.avoqado_tpv.features.payment.domain.NoDeMeses
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentSession
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.payment.presentation.PaymentViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import java.io.File
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hito 2, bloque 3d: a cuántos meses se cobra, del toque al motor y de la fila a la pantalla. La pantalla de verdad ([ArmadoDelMotor]) con el
 * motor guionizado; el cuerpo que sale a Blumon lo prueba `ArmadoDelMensajeTest`, y el registro, `RegistroConChipTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MesesConElMotorTest {

    private val solicitudes = CopyOnWriteArrayList<SolicitudDeVenta>()
    private val pintado = CopyOnWriteArrayList<PaymentState>()

    private fun conArmado(prueba: ArmadoDelMotor.() -> Unit) {
        assumeElMotorSeOfrece()
        solicitudes.clear()
        pintado.clear()
        val armado = ArmadoDelMotor()
        try {
            armado.prueba()
        } finally {
            armado.cerrar()
        }
    }

    private fun ArmadoDelMotor.elComercioOfreceMeses() {
        every { obtenerCuentas.invoke() } returns flowOf(listOf(cuenta.copy(availableMsiMonths = listOf(3, 6))))
        coEvery { cuentasDelServidor.getOrder(any(), any()) } returns Result.failure(IllegalStateException("prueba"))
    }

    /** El motor contesta [finales] en orden, y guarda lo que la pantalla pintó en cada paso. Un aprobado dice los meses de SU solicitud, como la fila. */
    private fun ArmadoDelMotor.elMotorContesta(vararg finales: (SolicitudDeVenta) -> FinalDelMotor) {
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            val s = firstArg<SolicitudDeVenta>()
            solicitudes += s
            every { libreta.buscar(s.id) } returns null // sin duda: a la tablet no se le dice que la hay
            for (paso in listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando)) {
                thirdArg<(PasoDelMotor) -> Unit>()(paso)
                pintado += vm.state.value
            }
            finales[solicitudes.size - 1](s)
        }
        vm.registroDelMotor = { RegistroDelFolio("pay-1", ArmadoDelMotor.recibo()) }
    }

    private val aprobado = { s: SolicitudDeVenta ->
        FinalDelMotor.Cobrado(AprobadoDelMotor(CardDetails("****", CardBrand.VISA, CardEntryMode.CHIP, meses = s.meses), "AUT123", "ref-1", 4_321))
    }

    private fun rechazado(codigo: String) = { _: SolicitudDeVenta -> FinalDelMotor.Rechazado("PROMOCIONES NO ACTIVAS", codigo) }

    private fun ArmadoDelMotor.exito(): PaymentState.Success {
        esperar("el éxito con su recibo") { (vm.state.value as? PaymentState.Success)?.receipt != null }
        return vm.state.value as PaymentState.Success
    }

    @Test fun `f una venta a meses va con el motor, suelta, con su cuenta y propina, y de la tablet`() {
        val suelta: PaymentViewModel.() -> Unit = { submitAmount("100.00") }
        val conPropina: PaymentViewModel.() -> Unit = { submitAmountConPropinaYaElegida("100.00", 1_500, orderId = ORDEN) }
        for ((nombre, entrada, centavos) in listOf(
            Triple("suelta", suelta, 10_000L), Triple("cuenta con propina", conPropina, 11_500L), Triple(DE_LA_TABLET, suelta, 10_000L),
        )) conArmado {
            elComercioOfreceMeses()
            elMotorContesta(aprobado)
            if (nombre == DE_LA_TABLET) vm.setSocketPaymentSource("SOCKET", REQ)
            metodoDePago(entrada)
            vm.startPayment("100.00", 3)

            val exito = exito()
            val s = solicitudes.single()
            assertEquals(nombre, 3, s.meses)
            assertEquals(nombre, centavos, s.importeCentavos)
            assertEquals(nombre, if (nombre == DE_LA_TABLET) Origen.VINCULADO_AL_POS else Origen.LOCAL_SIN_SOLICITUD, s.origen)
            val (espera, autorizando) = pintado
            assertEquals(nombre, "3 meses sin intereses" to true, (espera as PaymentState.DetectingCard).let { it.plazo to it.soloChip })
            assertEquals(nombre, "3 meses sin intereses", (autorizando as PaymentState.Processing).plazo)
            assertEquals(nombre, 3, exito.cardDetails?.meses)
        }
    }

    /** Con el SDK de Blumon se podría acercar la tarjeta y nadie guardaría a cuántos meses fue: no los ofrece, aunque la cuenta los tenga. */
    @Test fun `solo el motor propio ofrece meses, con el SDK de Blumon no`() {
        assumeElMotorSeOfrece()
        for (dueno in DuenoDelLector.entries) ArmadoDelMotor(dueno).run {
            try { assertEquals("$dueno", dueno == DuenoDelLector.MOTOR, vm.ofreceMeses) } finally { cerrar() }
        }
    }

    /** El ticket que se imprime antes de registrar, o sin red, sale de la pantalla: ya dice los meses. */
    @Test fun `el exito dice los meses antes de registrarse`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta(aprobado)
        vm.registroDelMotor = { awaitCancellation() }
        metodoDePago()
        vm.startPayment("100.00", 3)

        esperar("el éxito") { vm.state.value is PaymentState.Success }
        assertEquals(null to 3, (vm.state.value as PaymentState.Success).let { it.receipt to it.cardDetails?.meses })
    }

    /** La cajera eligió meses, regresó y tocó «Pago de contado»: la espera lo dice, para que nadie cobre de contado creyendo que va a meses. */
    @Test fun `de contado la espera lo dice solo si el comercio ofrece meses`() {
        for ((ofrece, plazo) in listOf(true to "Pago de contado", false to null)) conArmado {
            if (ofrece) elComercioOfreceMeses()
            elMotorContesta(aprobado)
            metodoDePago()
            vm.startPayment("100.00", null)

            assertNull(exito().cardDetails?.meses)
            assertNull(solicitudes.single().meses)
            assertEquals(plazo to false, (pintado.first() as PaymentState.DetectingCard).let { it.plazo to it.soloChip })
        }
    }

    /** Entre el toque y la solicitud hay esperas (la caja, la cuenta, la terminal): si la sesión cambia ahí, sale lo que la cajera tocó. */
    @Test fun `se cobra a los meses del toque aunque la sesion cambie mientras se prepara`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta({ FinalDelMotor.NoSeCobro })
        coEvery { motorDelProceso.motor(any()) } coAnswers { ponerEnLaSesion(6); motor }
        metodoDePago()
        vm.startPayment("100.00", 3)

        assertEquals("el botón repite lo que se intentó", 3, esperarError().context?.selectedMsiMonths)
        assertEquals(3, solicitudes.single().meses)
        assertEquals("3 meses sin intereses", (pintado.first() as PaymentState.DetectingCard).plazo)
    }

    @Test fun `tras un no por los meses, Cobrar de contado cobra de contado con otro folio y no revive el plazo`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta(rechazado("TX_005"), { FinalDelMotor.NoSeCobro }, aprobado)
        metodoDePago()
        vm.startPayment("100.00", 3)

        val no = esperarError()
        assertEquals("Los 3 meses sin intereses no están disponibles", no.message)
        assertEquals(NoDeMeses.EL_PLAZO to 3, no.noDeMeses to no.context?.selectedMsiMonths)
        assertTrue(no.canRetry)

        vm.retryPayment(no.context!!.copy(selectedMsiMonths = null)) // «Cobrar de contado»
        esperar("el segundo no") { solicitudes.size == 2 && vm.state.value is PaymentState.Error }
        val deContado = vm.state.value as PaymentState.Error
        assertNull("«Reintentar» ya es de contado", deContado.context?.selectedMsiMonths)
        vm.retryPayment(deContado.context)

        assertNull(exito().cardDetails?.meses)
        assertEquals(listOf(3, null, null), solicitudes.map { it.meses })
        assertEquals(List(3) { 10_000L }, solicitudes.map { it.importeCentavos })
        assertEquals("cada cobro con su folio", 3, solicitudes.map { it.id }.toSet().size)
    }

    /** Un chip de firma, por ejemplo: no se le achaca a los meses, porque esa tarjeta puede que sí los acepte en otra terminal. */
    @Test fun `con un chip que la terminal no puede cobrar, Usar otra tarjeta vuelve a ir a los mismos meses`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta({ FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.ACERCA_LA_TARJETA) }, aprobado)
        metodoDePago()
        vm.startPayment("100.00", 6)

        val no = esperarError()
        assertEquals("Esta terminal no puede cobrar a meses con esta tarjeta; de contado, acércala", no.message)
        assertEquals(NoDeMeses.EL_CHIP, no.noDeMeses)
        vm.retryPayment(no.context)

        assertEquals(6, exito().cardDetails?.meses)
        assertEquals(listOf(6, 6), solicitudes.map { it.meses })
        assertNotEquals(solicitudes[0].id, solicitudes[1].id)
    }

    /** Fondos, NIP o el reverso confirmado: el texto de siempre, y el error conserva los meses para que su botón los diga. */
    @Test fun `un no que no es por los meses conserva su texto y su plazo`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta({ FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.NIP_NO_TECLEADO) })
        metodoDePago()
        vm.startPayment("100.00", 3)

        val no = esperarError()
        assertEquals("No se cobró: no se tecleó el NIP", no.message)
        assertEquals(null to 3, no.noDeMeses to no.context?.selectedMsiMonths)
    }

    /** La TABLET manda $100, la **CAJERA** elige 3 meses en la terminal y no pasan: de contado sigue siendo la MISMA solicitud. */
    @Test fun `de la tablet, un no a meses y luego de contado le dan un solo final`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta(rechazado("TX_006"), aprobado)
        vm.setSocketPaymentSource("SOCKET", REQ)
        metodoDePago()
        vm.startPayment("100.00", 3)
        val no = esperarError()
        verify(exactly = 0) { socket.emitTerminalPaymentResult(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }

        vm.retryPayment(no.context!!.copy(selectedMsiMonths = null))
        exito()

        assertEquals(List(2) { Origen.VINCULADO_AL_POS }, solicitudes.map { it.origen })
        verify(exactly = 1) { socket.emitTerminalPaymentResult(REQ, "success", "pay-1", any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { socket.emitTerminalPaymentResult(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    /** La sesión conserva el plazo tras el «no»: el efectivo que sigue no se registra a meses. */
    @Test fun `el efectivo tras un no a meses no lleva meses`() = conArmado {
        elComercioOfreceMeses()
        elMotorContesta(rechazado("TX_005"))
        metodoDePago()
        vm.startPayment("100.00", 3)
        val no = esperarError()

        vm.processCashPaymentFromError(no.context)

        val tarjeta = slot<CardDetails>()
        coVerify(timeout = 5_000) {
            registrarPago(context = any<PaymentContext>(), cardDetails = capture(tarjeta), authorizationNumber = any(), referenceNumber = any())
        }
        assertEquals("CASH" to null, tarjeta.captured.toPaymentMethod() to tarjeta.captured.meses)
    }

    /** «Reintentar» de un reembolso nunca dice los meses de una venta que se hizo antes en la misma pantalla. */
    @Test fun `un reembolso no hereda los meses de la venta anterior`() = conArmado {
        ponerEnLaSesion(3)
        vm.startRefund(
            PaymentContext.RefundPayment(
                venueId = ArmadoDelMotor.VENUE, staffId = "staff-1", amount = BigDecimal("50.00"), tip = BigDecimal.ZERO,
                originalPaymentId = "pay-001", originalOrderId = null, originalTotalAmount = BigDecimal("50.00"),
                refundReason = RefundReason.CUSTOMER_REQUEST, merchantAccountId = ArmadoDelMotor.CUENTA,
                blumonSerialNumber = ArmadoDelMotor.SERIE, originalOperationNumber = 75_656,
            ),
        )
        esperarError()
        assertNull((sesion.get(vm) as PaymentSession).selectedMsiMonths)
    }

    /** Las pruebas de production no se compilan: lo que aquí se prueba en sandbox, se le exige a los dos. */
    @Test fun `los dos sabores llevan los meses del toque al motor y de la solicitud a los botones`() {
        for (sabor in listOf("sandbox", "production")) {
            val vm = File("src/$sabor/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt").readText()
            for (linea in listOf(
                "val ofreceMeses: Boolean get() = initializationManager.lectorDelMotor()",
                "continuePaymentFlow(motor, cajaDelMotor, selectedMsiMonths)",
                "cobrarConElMotor(motor, preparationAttemptId, cajaDelMotor, mesesDelToque) {",
                "solicitudDelMotor(folio, currentVenueId, total, toque.t, caja, meses, deLaTablet = requestId != null)",
                "PaymentState.DetectingCard(total, plazo, soloChip = meses != null)",
                "PaymentState.Processing(\"Autorizando con el banco...\", plazo = plazo)",
                "val meses = venta?.solicitud?.meses",
                "val noDeMeses = noDeMesesDe(final, meses)",
                "createPaymentContext().let { if (venta != null) it.copy(selectedMsiMonths = meses) else it }",
                "porLosMeses ?: blumonDeclineMessage(authorization = null, description = final.leyenda, isRefund = false), contexto(), noDeMeses,",
                "message = porLosMeses ?: checkNotNull(mensajeDelFinal(final)),",
                "cardDetails = aprobadoDelMotor?.tarjeta,",
                "startPayment(context.amount, context.selectedMsiMonths)",
            )) assertEquals("$sabor: $linea", 2, vm.split(linea).size)
            val sinCobrar = vm.substringAfter("message = porLosMeses ?: checkNotNull(mensajeDelFinal(final)),").substringBefore("is FinalDelMotor.NoSePudo ->")
            assertTrue("$sabor: el «no» lleva su plazo y su motivo", "context = contexto()," in sinCobrar && "noDeMeses = noDeMeses," in sinCobrar)
            val alReembolsar = vm.substringAfter("reason = \"startRefund\",").substringBefore("if (conElMotor != null)")
            assertTrue("$sabor: el reembolso limpia los meses", "selectedMsiMonthsClear = true," in alReembolsar)
        }
    }

    private val sesion = PaymentViewModel::class.java.getDeclaredField("sessionSnapshot").apply { isAccessible = true }

    private fun ArmadoDelMotor.ponerEnLaSesion(meses: Int?) = sesion.set(vm, (sesion.get(vm) as PaymentSession).copy(selectedMsiMonths = meses))

    private companion object {
        const val DE_LA_TABLET = "de la tablet"
        const val REQ = "req-1"
        const val ORDEN = "cm1orden0001"
    }
}
