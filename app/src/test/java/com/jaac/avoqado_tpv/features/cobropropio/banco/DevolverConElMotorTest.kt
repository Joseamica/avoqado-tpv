package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.CANCELACION
import com.jaac.avoqado_tpv.core.data.local.entity.PendingRefundEntity
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.cobropropio.ArmadoDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.cobropropio.RegistradorDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.TextosDeLaDevolucion
import com.jaac.avoqado_tpv.features.cobropropio.assumeElMotorSeOfrece
import com.jaac.avoqado_tpv.features.cobropropio.ofreceReiniciar
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundData
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundResponse
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.awaitCancellation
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
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hito 3, entrega 3 (D-7, D-8): el reembolso con el lector del motor, de «Procesar Reembolso» a lo que lee la cajera, lo que queda en la base y lo que
 * recibe el SERVIDOR. La pantalla (su VM), el motor, la libreta, la base y la cola son los de producción; Blumon y el SERVIDOR, simulados.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class DevolverConElMotorTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val lector = LectorDelReembolso()
    private val cuerpos = CopyOnWriteArrayList<RefundRequest>()
    @Volatile private var servidor: () -> Response<RefundResponse> = {
        Response.success(RefundResponse(true, RefundData("reembolso-1", PAGO, BigDecimal("100.00"), "COMPLETED", null, null, null)))
    }
    private val api = mockk<PaymentApiService> {
        coEvery { recordRefund(any(), any(), any(), any()) } answers { cuerpos += secondArg<RefundRequest>(); servidor() }
    }

    // ── Lo normal ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `el reembolso pide la misma tarjeta, lo hace el banco y queda registrado una vez`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla {
            val folio = reembolsar(venta)
            hasta("reembolsado y registrado") { exito()?.receipt != null }

            val exito = exito()!!
            assertTrue(exito.isRefund)
            assertEquals("reembolso-1", exito.receipt!!.paymentId)
            assertEquals("el ticket lleva la operación del banco", b.fila(AttemptId(folio))!!.operationNumber.toString(), exito.authCode)
            assertTrue("pidió la tarjeta: $historia", historia.any { it is PaymentState.DetectingCard })
            assertTrue("dijo que autorizaba: $historia", historia.any { (it as? PaymentState.Processing)?.message == TextosDeLaDevolucion.AUTORIZANDO })

            val c = cuerpos.single()
            assertEquals(
                listOf(10_000, folio, folio, PAGO, ArmadoDelMotor.CUENTA, exito.authCode),
                listOf(c.amount, c.idempotencyKey, c.referenceNumber, c.originalPaymentId, c.merchantAccountId, c.authorizationNumber),
            )
            armado.esperar("la pantalla soltó la terminal") { !armado.estadoDelCobro.isCharging() && armado.folioDeDevolucion() == null }
            assertEquals(PendingRefundEntity.SYNC_STATUS_SUCCESS, renglon(b, folio)!!.syncStatus)
            assertEquals(1, alBanco(b))
            verify { armado.delSdk wasNot io.mockk.Called }
        }
        // Otra vez, con la pantalla abierta de nuevo: ni pide la tarjeta.
        b.pantalla {
            reembolsar(venta)
            assertEquals(TextosDeLaDevolucion.YA_SE_REEMBOLSO, sinReintento())
            assertTrue(historia.none { it is PaymentState.DetectingCard })
            assertEquals(1, alBanco(b))
        }
    }

    /** Entrega 4: el lector de este proceso es del motor hasta reiniciar, también para reembolsar. */
    @Test(timeout = T) fun `apagado con el lector del motor tambien reembolsa`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla {
            armado.config = ArmadoDelMotor.configConElMotor(bandera = false)
            reembolsar(venta)
            hasta("reembolsado y registrado") { exito()?.receipt != null }
        }
    }

    /**
     * El banco la aprobó y la terminal no lo oyó (`NO_SE`, sin número de operación); Avoqado la registró por el aviso de Blumon y ya la enseña en
     * Pagos. Es el cobro que más se devuelve (el cliente pagó otra vez), y el número de operación viene con el pago.
     */
    @Test(timeout = T) fun `la venta que el banco aprobo tarde se reembolsa en su terminal`() = banco { b ->
        val venta = aprobada(b)
        val operacion = b.fila(venta.id)!!.operationNumber!!.toInt()
        b.db.openHelper.writableDatabase.execSQL(
            "UPDATE intentos SET estado = 'NO_SE', operationNumber = NULL, autorizacion = NULL, servidorEvidencia = 'APROBADO', " +
                "servidorPagoId = '$PAGO', registro = 'REGISTRADO' WHERE attemptId = '${venta.id.valor}'",
        )
        b.pantalla {
            vm.startRefund(pedido(venta).copy(originalOperationNumber = 0))
            hasta("sin su número no hay qué cancelar") { error() != null }
            assertEquals(TextosDeLaDevolucion.NO_DESDE_AQUI, sinReintento())
            assertEquals(0, alBanco(b))
            vm.resetPayment()

            vm.startRefund(pedido(venta).copy(originalOperationNumber = operacion))
            hasta("reembolsado y registrado") { exito()?.receipt != null }
            assertEquals(1, alBanco(b))
            assertEquals(PAGO, cuerpos.single().originalPaymentId)
        }
    }

    @Test(timeout = T) fun `dos toques son un solo reembolso`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla {
            val folio = reembolsar(venta)
            assertEquals("el segundo toque no empieza otro", folio, reembolsar(venta))
            hasta("reembolsado") { exito()?.receipt != null }
            assertEquals(1, alBanco(b))
            assertEquals(1, cuerpos.size)
        }
    }

    // ── Lo que el banco o la tarjeta no dejan ───────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `con otra tarjeta no sale nada, y con la buena el reintento si`() = banco { b ->
        val venta = aprobada(b)
        lector.otraTarjeta = true
        b.pantalla {
            val folio = reembolsar(venta)
            hasta("no la aceptó") { error() != null }
            assertEquals(TextosDeLaDevolucion.OTRA_TARJETA, error()!!.message)
            assertTrue("con «Reintentar»", error()!!.canRetry)
            assertFalse("una tarjeta sólo se reembolsa a la tarjeta", error()!!.showCashFallback)
            assertEquals(0, alBanco(b))
            assertNull(renglon(b, folio))

            // «Reintentar» = la pantalla vuelve a empezar (`resetPayment` y otra vez `startRefund`).
            lector.otraTarjeta = false
            vm.resetPayment()
            val otro = reembolsar(venta)
            hasta("reembolsado") { exito()?.receipt != null }
            assertFalse("con otro folio", otro == folio)
            assertEquals(1, alBanco(b))
        }
    }

    @Test(timeout = T) fun `si el banco ya cerro la venta se dice y no se reintenta`() = banco { b ->
        val venta = aprobada(b, 11) // el permiso de la cancelación: TX_024
        b.pantalla {
            val folio = reembolsar(venta)
            hasta("no dejó") { error() != null }
            assertEquals(TextosDeLaDevolucion.EL_BANCO_YA_CERRO, sinReintento())
            assertEquals(0, alBanco(b))
            assertNull(renglon(b, folio))
        }
    }

    @Test(timeout = T) fun `sin respuesta del banco queda en verificacion y nadie la repite, tampoco el SDK`() = banco { b ->
        val venta = aprobada(b, 12)
        b.pantalla {
            val folio = reembolsar(venta)
            avanzarHasta("la pantalla decidió") { error() != null }
            assertEquals(TextosDeLaDevolucion.VERIFICANDO, sinReintento())
            armado.esperar("la terminal queda libre") { !armado.estadoDelCobro.isCharging() && !armado.estadoDelCobro.isChargeAttemptActive() }
            // La pantalla decide con su reloj; el motor cierra la fila con el suyo, un instante después. Las dos (`ENVIADO` y `NO_SE`) la frenan.
            avanzarHasta("la fila queda en duda") { b.fila(AttemptId(folio))!!.estado == EstadoDelIntento.NO_SE }
            assertNull(renglon(b, folio))

            vm.resetPayment()
            reembolsar(venta)
            assertEquals(TextosDeLaDevolucion.VERIFICANDO, sinReintento())
            assertEquals("una sola al banco", 1, alBanco(b))
        }
        // El motor se apagó en esta terminal: la duda sigue siendo de esa venta.
        b.pantalla(DuenoDelLector.SDK) {
            vm.startRefund(pedido(venta))
            assertEquals(TextosDeLaDevolucion.VERIFICANDO, sinReintento())
            coVerify(exactly = 0) { armado.multiMerchant.isMerchantEffectivelyActive(any()) }
            verify { armado.validateCancel wasNot io.mockk.Called }
            verify { armado.cancelIcc wasNot io.mockk.Called }
            verify { armado.startDetect wasNot io.mockk.Called }
        }
        assertEquals(1, alBanco(b))
    }

    /** Con el lector del SDK y una venta que el motor no conoce, el reembolso es el de siempre. */
    @Test(timeout = T) fun `con el SDK una venta que no es del motor sigue su camino`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla(DuenoDelLector.SDK) {
            vm.startRefund(pedido(venta).copy(originalReferenceNumber = "000000188231", originalPaymentId = "pago-del-sdk"))
            coVerify(timeout = 5_000) { armado.multiMerchant.isMerchantEffectivelyActive(any()) }
            assertFalse("su espera sigue diciendo «Acerca o inserta la tarjeta para reembolso»", vm.reembolsaElMotor)
        }
    }

    /** hz:c833ea6b:D3: si la insertan no se lee, así que se acaba la espera. La pantalla dice «No la insertes» sin depender de `soloAntena`. */
    @Test(timeout = T) fun `si nadie la acerca dice que no se inserta, nada sale al banco y se puede reintentar`() = banco { b ->
        val venta = aprobada(b)
        lector.vence = true
        b.pantalla {
            val folio = reembolsar(venta)
            assertTrue(vm.reembolsaElMotor)
            hasta("lo dice") { error() != null }
            assertEquals(TextosDeLaDevolucion.NO_LA_ACERCARON, error()!!.message)
            assertTrue(error()!!.canRetry)
            assertEquals(EstadoDelIntento.NO_SALIO, b.fila(AttemptId(folio))!!.estado)
            assertEquals(0, alBanco(b))
        }
        lector.vence = false
        b.pantalla {
            reembolsar(venta)
            hasta("reembolsado") { exito()?.receipt != null }
            assertEquals(1, alBanco(b))
        }
    }

    /**
     * hz:9fdee65f:D1: una llamada de la PAX que no regresa cuelga el lector hasta reiniciar la app. Lo dice, ofrece «Reiniciar» en vez de
     * «Reintentar» y aparta la terminal mientras se ve. Quien sale con la flecha y vuelve a entrar lee lo mismo, ya desde la reserva.
     */
    @Test(timeout = T) fun `con el lector colgado ofrece Reiniciar y no Reintentar, y nada sale al banco`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla {
            for (vez in listOf("al leer", "al volver a entrar")) {
                lector.cuelga = true
                val folio = reembolsar(venta)
                hasta("lo dice") { error() != null }
                assertEquals(vez, TextosDeLaDevolucion.NECESITA_REINICIARSE, sinReintento())
                assertTrue("$vez: «Reiniciar»", ofreceReiniciar(error()!!))
                armado.esperar("$vez: un cobro de la tablet no le quita la pantalla") { armado.estadoDelCobro.isChargeAttemptActive() }
                b.fila(AttemptId(folio))!!.let { assertEquals(vez, EstadoDelIntento.NO_SALIO to MotivoNoSalio.LECTOR_COLGADO, it.estado to it.motivoNoSalio) }
                assertNull(renglon(b, folio))

                vm.resetPayment() // la flecha o «Cancelar»
                armado.esperar("$vez: al salir, la terminal ya no está apartada") { !armado.estadoDelCobro.isChargeAttemptActive() }
            }
            assertEquals(0, alBanco(b))
        }
        // La app reiniciada trae otro lector: el intento que no salió no estorba.
        lector.cuelga = false
        lector.colgado = false
        b.pantalla {
            reembolsar(venta)
            hasta("reembolsado") { exito()?.receipt != null }
            assertEquals(1, alBanco(b))
        }
    }

    // ── La cajera se arrepiente o se va ─────────────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `cancelar con el lector abierto no reembolsa, y se puede volver a empezar`() = banco { b ->
        val venta = aprobada(b)
        for (salida in listOf<Escena.() -> Unit>({ vm.cancelPayment() }, { assertTrue("la flecha espera a su final", vm.goBackOneStep()) })) b.pantalla {
            lector.alDevolver = { awaitCancellation() }
            val folio = reembolsar(venta)
            hasta("pide la tarjeta") { vm.state.value is PaymentState.DetectingCard }
            salida()
            hasta("la pantalla se fue") { vm.state.value == PaymentState.Cancelled }
            hasta("se cortó") { b.fila(AttemptId(folio))!!.estado == EstadoDelIntento.NO_SALIO } // el motor lo escribe un instante después
            assertEquals(0, alBanco(b))
            assertNull(renglon(b, folio))
        }
        lector.alDevolver = {}
        b.pantalla {
            reembolsar(venta)
            hasta("reembolsado") { exito()?.receipt != null }
            assertEquals(1, alBanco(b))
        }
    }

    @Test(timeout = T) fun `si la pantalla muere con el lector abierto no sale nada`() = banco { b ->
        val venta = aprobada(b)
        lector.alDevolver = { awaitCancellation() }
        b.pantalla {
            val folio = reembolsar(venta)
            hasta("pide la tarjeta") { vm.state.value is PaymentState.DetectingCard }
            armado.esperar("un cobro de la tablet no le quita la pantalla") { armado.estadoDelCobro.isChargeAttemptActive() }
            armado.morir()
            hasta("se cortó") { b.fila(AttemptId(folio))!!.estado == EstadoDelIntento.NO_SALIO }
            assertEquals(0, alBanco(b))
            assertNull(renglon(b, folio))
        }
    }

    @Test(timeout = T) fun `si la pantalla muere con el banco contestando, el reembolso queda en la cola`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla {
            val folio = reembolsar(venta)
            // «Autorizando» llega después de escribir ENVIADO y de prender la bandera: con la fila sola, la bandera podía faltar.
            hasta("salió al banco") { historia.any { (it as? PaymentState.Processing)?.message == TextosDeLaDevolucion.AUTORIZANDO } }
            assertTrue("nadie reinicia la app con el dinero en el banco", armado.estadoDelCobro.isCharging())
            armado.morir() // desde aquí el motor sólo corre si se bombea
            hasta("el banco lo hizo") { b.fila(AttemptId(folio))!!.estado == EstadoDelIntento.CANCELADA }
            hasta("se le pidió a la cola") { runCatching { verify { PaymentSyncScheduler.runNow(any()) } }.isSuccess }
            assertTrue("no lo manda la pantalla muerta", cuerpos.isEmpty())
            assertEquals(PendingRefundEntity.SYNC_STATUS_PENDING, renglon(b, folio)!!.syncStatus)
        }
    }

    // ── El registro en Avoqado ──────────────────────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `si Avoqado no contesta el reembolso si se hizo, se manda solo y no se repite`() = banco { b ->
        val venta = aprobada(b)
        servidor = { throw IOException("sin respuesta") }
        b.pantalla {
            val folio = reembolsar(venta)
            hasta("lo dice") { exito()?.pendingSyncMessage != null }
            assertTrue(exito()!!.pendingSyncMessage!!.startsWith("El reembolso SÍ se hizo."))
            val r = renglon(b, folio)!!
            assertEquals(listOf(PendingRefundEntity.SYNC_STATUS_PENDING, null), listOf(r.syncStatus, r.claimToken))
            verify { PaymentSyncScheduler.runNow(any()) }
        }
        b.pantalla {
            reembolsar(venta)
            sinReintento()
            assertEquals("ni pidió la tarjeta ni fue al banco otra vez", 1, alBanco(b))
        }
    }

    @Test(timeout = T) fun `si la cola ya tomo el renglon la pantalla lo dice y no lo manda dos veces`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla(cola = { real -> object : RefundQueueRepository by real { override suspend fun reclamar(idempotencyKey: String): QueuedRefund? = null } }) {
            val folio = reembolsar(venta)
            hasta("lo dice") { exito()?.pendingSyncMessage != null }
            assertTrue(cuerpos.isEmpty())
            assertNotNull(renglon(b, folio))
            verify(timeout = 5_000) { PaymentSyncScheduler.runNow(any()) }
        }
    }

    @Test(timeout = T) fun `sin la cuenta de la terminal no empieza`() = banco { b ->
        val venta = aprobada(b)
        b.pantalla {
            armado.config = null
            val folio = reembolsar(venta)
            armado.esperar("lo dice") { error() != null }
            assertEquals(TextosDeLaDevolucion.NO_SE_PUDO_PREPARAR, error()!!.message)
            assertTrue(error()!!.canRetry)
            assertNull(b.fila(AttemptId(folio)))
        }
    }

    // ── La base ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun banco(prueba: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder(), lector = lector).use(prueba)

    private fun BancoSobreLaBase.pantalla(
        dueno: DuenoDelLector = DuenoDelLector.MOTOR, cola: (RefundQueueRepository) -> RefundQueueRepository = { it }, prueba: Escena.() -> Unit,
    ) {
        val real = RefundQueueRepositoryImpl(db.pendingRefundDao(), RefundRecorder(api), PaymentQueueStateManager())
        val e = Escena(this, legacyShiftBoundaryFixture(), RegistradorDelMotor.TOPE_MS, dueno, cola(real))
        try {
            assumeElMotorSeOfrece()
            e.prueba()
        } finally {
            e.cerrar()
        }
    }

    private fun aprobada(b: BancoSobreLaBase, centavos: Int = 0): SolicitudDeVenta = b.venta(centavos).also {
        assertTrue(b.esperar(b.cobrar(it)).last() is EventoDeCobro.Aprobado)
    }

    private fun Escena.reembolsar(venta: SolicitudDeVenta): String {
        vm.startRefund(pedido(venta))
        return checkNotNull(armado.folioDeDevolucion())
    }

    /** Un error que no ofrece reintentar ni el efectivo; regresa lo que lee la cajera. */
    private fun Escena.sinReintento(): String {
        armado.esperar("un error") { error() != null }
        assertFalse(error()!!.canRetry)
        assertFalse(error()!!.showCashFallback)
        return error()!!.message
    }

    private fun alBanco(b: BancoSobreLaBase) = b.blumon.simulador.pedidas(CANCELACION).size

    private fun renglon(b: BancoSobreLaBase, folio: String) = runBlocking { b.db.pendingRefundDao().existingRow(ArmadoDelMotor.VENUE, folio) }

    /** Lo que arma la pantalla de confirmación: el cobro completo, por su referencia (en uno del motor, su folio). */
    private fun pedido(venta: SolicitudDeVenta) = venta.importeCentavos.toBigDecimal().movePointLeft(2).let { total ->
        PaymentContext.RefundPayment(
            venueId = ArmadoDelMotor.VENUE, staffId = "", amount = total, tip = BigDecimal.ZERO, originalPaymentId = PAGO, originalOrderId = null,
            originalTotalAmount = total, refundReason = RefundReason.CUSTOMER_REQUEST, merchantAccountId = ArmadoDelMotor.CUENTA,
            blumonSerialNumber = ArmadoDelMotor.SERIE, originalOperationNumber = 4242, originalReferenceNumber = venta.id.valor,
        )
    }

    /** La Visa de plástico del banco; al devolver puede ser otra tarjeta, o quedarse esperándola. */
    private class LectorDelReembolso : LectorDeTarjeta {
        private val toques = AtomicInteger()
        @Volatile var otraTarjeta = false
        @Volatile var alDevolver: suspend () -> Unit = {}
        @Volatile var vence = false
        @Volatile var cuelga = false
        @Volatile var colgado = false

        override fun colgado() = colgado
        override suspend fun reservar(folio: AttemptId) = !colgado

        override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
            if (operacion != Operacion.VENTA) alDevolver()
            if (operacion != Operacion.VENTA && cuelga) {
                colgado = true
                return ResultadoDeLectura.Colgada(CierreDelLector.SIN_ACREDITAR)
            }
            if (operacion != Operacion.VENTA && vence) return ResultadoDeLectura.Vencida(CierreDelLector.ACREDITADO)
            val lectura = when {
                operacion == Operacion.VENTA -> LecturasDePrueba.visaPlasticoVenta(importeCentavos)
                otraTarjeta -> LecturasDePrueba.mastercardPlasticoCancelacion(importeCentavos)
                else -> LecturasDePrueba.visaPlasticoCancelacion(importeCentavos)
            }
            return ResultadoDeLectura.Leida(lectura.toque(toques.incrementAndGet()), CierreDelLector.ACREDITADO)
        }

        override fun soltar(folio: AttemptId) = CierreDelLector.NO_SE_ABRIO
    }

    private companion object {
        const val T = 120_000L
        const val PAGO = "cm1pago00001"
    }
}
