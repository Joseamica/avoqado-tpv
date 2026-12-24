package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.data.local.entity.PendingRefundEntity
import com.jaac.avoqado_tpv.features.cobropropio.contextoDeLaDevolucion
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.RefundRequest
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import java.io.IOException
import java.math.BigDecimal

/**
 * Hito 3, entrega 3 (D-8): la devolución que el banco hizo nace con su renglón por registrar, en la misma transacción, y la cola de devoluciones
 * que ya existe lo registra una sola vez. El motor, la libreta, la base y el gancho son los de producción; Blumon y el SERVIDOR, simulados.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class DevolucionDelMotorRoomTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    @Test(timeout = T) fun `una devolucion hecha deja su renglon por registrar, con el importe del banco y el folio de la cancelacion`() = banco { b ->
        val venta = aprobada(b)
        val (folio, final) = devolver(b, venta)

        assertTrue("$final", final is EventoDeCobro.Cancelada)
        val c = b.fila(folio)!!
        assertEquals(EstadoDelIntento.CANCELADA, c.estado)
        val r = renglon(b, folio)!!
        assertEquals("100.00", r.amount)
        assertEquals(folio.valor, r.referenceNumber)
        assertEquals(c.operationNumber.toString(), r.authorizationNumber)
        assertEquals(PendingRefundEntity.SYNC_STATUS_PENDING, r.syncStatus)
        assertEquals(PendingRefundEntity.PROCESSOR_BLUMON, r.processor)
        assertEquals(false, r.isPartialRefund)
        assertNull("la propina la reparte el SERVIDOR", r.tipRefundCents)
        assertEquals(listOf(VENUE, "staff-gerente", PAGO, "cm1orden0001", "cuenta-prueba", "serie-prueba"),
            listOf(r.venueId, r.staffId, r.originalPaymentId, r.originalOrderId, r.merchantAccountId, r.blumonSerialNumber))
        assertEquals(listOf("MANAGED", "turno-1", "cajon-1"), listOf(r.shiftMembership, r.localShiftSessionId, r.cashDrawerSessionId))
        assertEquals("VISA", r.cardBrand)
        assertEquals("CONTACTLESS", r.entryMode)
        assertTrue(r.maskedPan!!.endsWith(c.ultimos4!!) && "******" in r.maskedPan!!)
    }

    /** La app muere justo después de que el banco devolvió: lo que quedó en el disco trae las dos escrituras. */
    @Test(timeout = T) fun `si la app muere al guardar, el disco trae la devolucion y su renglon`() = banco { p1 ->
        val venta = aprobada(p1)
        val copia = p1.copiarEn("transicionar", Compuerta.DESPUES_DEL_COMMIT)
        val (folio, _) = devolver(p1, venta)

        p1.reabrir(copia, "p2").use { p2 ->
            assertEquals(EstadoDelIntento.CANCELADA, p2.fila(folio)?.estado)
            assertNotNull(renglon(p2, folio))
        }
    }

    @Test(timeout = T) fun `si el renglon no se puede escribir la devolucion no queda hecha, y queda en duda sin poder repetirse`() = banco { b ->
        val venta = aprobada(b)
        b.alCancelar = { error("disco lleno") }

        val (folio, final) = devolver(b, venta)

        assertTrue("$final", final is EventoDeCobro.PorConfirmar)
        assertTrue(b.fila(folio)?.estado in setOf(EstadoDelIntento.ENVIADO, EstadoDelIntento.NO_SE))
        assertNull(renglon(b, folio))
        val (_, otra) = devolver(b, venta)
        assertTrue("$otra", otra is EventoDeCobro.NoSalioAlBanco)
    }

    @Test(timeout = T) fun `lo que no se devolvio o esta en duda no deja renglon`() = banco { b ->
        val (negada, noSalio) = devolver(b, aprobada(b, 11))
        assertTrue("$noSalio", noSalio is EventoDeCobro.NoSalioAlBanco)
        val (dudosa, sinRespuesta) = devolver(b, aprobada(b, 12))
        assertTrue("$sinRespuesta", sinRespuesta is EventoDeCobro.PorConfirmar)

        assertNull(renglon(b, negada))
        assertNull(renglon(b, dudosa))
    }

    @Test(timeout = T) fun `con la respuesta perdida la cola manda otra vez lo mismo, con la misma llave`() = banco { b ->
        val (folio, _) = devolver(b, aprobada(b))
        val cuerpos = mutableListOf<RefundRequest>()
        val llaves = mutableListOf<String?>()
        val api = mockk<PaymentApiService>()
        coEvery { api.recordRefund(any(), capture(cuerpos), captureNullable(llaves), any()) } throws IOException("sin respuesta")
        val cola = RefundQueueRepositoryImpl(b.db.pendingRefundDao(), RefundRecorder(api), mockk(relaxed = true))

        runBlocking {
            repeat(2) {
                val r = cola.claimBatch(10).single()
                assertEquals(SyncOutcome.Retryable, cola.replay(r))
                cola.release(r.idempotencyKey, r.claimToken!!, r.retryCount + 1, "sin respuesta")
            }
        }

        assertEquals(List(2) { folio.valor }, llaves)
        assertEquals("el mismo cuerpo", cuerpos[0], cuerpos[1])
        assertEquals(10_000, cuerpos[0].amount)
        assertEquals(folio.valor, cuerpos[0].referenceNumber)
    }

    @Test(timeout = T) fun `la caja espera una sola devolucion sin registrar, y solo la suya`() = banco { b ->
        runBlocking { for (s in listOf("turno-1", "turno-2")) b.db.localShiftSessionDao().insertar(sesion(s)) }
        val venta = aprobada(b)
        val (folio, _) = devolver(b, venta)

        fun deLaDevolucion(turno: String) = runBlocking { b.db.localShiftSessionDao().paginaObligaciones(VENUE, turno, 0) }.filter { it.ownerId == folio.valor }
        assertEquals(listOf("REFUND"), deLaDevolucion("turno-1").map { it.owner })
        assertEquals(emptyList<Any>(), deLaDevolucion("turno-2"))
    }

    /** La pantalla lo pregunta antes de pedir la tarjeta: sin esto el SERVIDOR nunca podría registrarla. */
    @Test fun `un contexto incompleto no sirve para devolver`() {
        val completo = contexto()
        assertNotNull(contextoDeLaDevolucion(Gson().toJson(completo)))
        val malos = listOf(
            completo.copy(venueId = ""), completo.copy(staffId = " "), completo.copy(originalPaymentId = ""),
            completo.copy(merchantAccountId = null), completo.copy(blumonSerialNumber = ""), completo.copy(originalTotalAmount = BigDecimal.ZERO),
        ).map { Gson().toJson(it) } + listOf(null, "", "null", "{}", "roto{", Gson().toJson(completo).replace("CUSTOMER_REQUEST", "NO_EXISTE"))
        for (json in malos) assertNull("$json", contextoDeLaDevolucion(json))
    }

    // ───────────── ─────────────

    private fun aprobada(b: BancoSobreLaBase, centavos: Int = 0): AttemptId {
        val s = b.venta(centavos)
        assertTrue(b.esperar(b.cobrar(s)).last() is EventoDeCobro.Aprobado)
        return s.id
    }

    /** La devolución y su final; el reloj avanza lo que hace falta para que una sin respuesta termine en duda. */
    private fun devolver(b: BancoSobreLaBase, venta: AttemptId): Pair<AttemptId, EventoDeCobro> {
        val (folio, d) = b.cancelar(venta, CajaDelFolio("MANAGED", "turno-1", "cajon-1", null, Gson().toJson(contexto())))
        b.bombearHasta("la devolución terminó o espera al banco") { d.isCompleted || b.fila(folio)?.estado == EstadoDelIntento.ENVIADO }
        b.bombearDurante(300)
        if (!d.isCompleted) b.reloj.avanzar(31_000)
        return folio to b.esperar(d).last()
    }

    private fun renglon(b: BancoSobreLaBase, folio: AttemptId) = runBlocking { b.db.pendingRefundDao().existingRow(VENUE, folio.valor) }

    private fun contexto() = PaymentContext.RefundPayment(
        venueId = VENUE, staffId = "staff-gerente", amount = BigDecimal("100.00"), merchantAccountId = "cuenta-prueba", blumonSerialNumber = "serie-prueba",
        originalPaymentId = PAGO, originalOrderId = "cm1orden0001", originalTotalAmount = BigDecimal("100.00"), refundReason = RefundReason.CUSTOMER_REQUEST,
        originalOperationNumber = 4242,
    )

    private fun sesion(id: String) = LocalShiftSessionEntity(
        localSessionId = id, venueId = VENUE, openingKind = "LOCAL", openingOperationId = id, openingStatus = "CONFIRMED",
        cashDrawerSessionId = if (id == "turno-1") "cajon-1" else "cajon-2", originalOpenedAt = "2026-12-04T15:00:00Z", startingCash = "100.00",
        openedByStaffId = "staff-gerente", localStatus = if (id == "turno-1") "OPEN" else "CLOSED", openSlot = if (id == "turno-1") 1 else null,
        createdAt = 1, updatedAt = 1,
    )

    private companion object {
        const val T = 60_000L
        const val VENUE = "venue-1"
        const val PAGO = "cm1pago00001"
    }
}
