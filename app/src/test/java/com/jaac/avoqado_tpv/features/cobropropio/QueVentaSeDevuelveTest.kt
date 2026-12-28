package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ANOTADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.APROBADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.CANCELADA
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ENVIADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SALIO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE
import com.avoqado.cobropropio.libreta.EstadoDelIntento.RECHAZADO
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** Hito 3, entrega 3 (D-7): qué venta devuelve el motor de esta terminal, y qué lee la cajera con cada final. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class QueVentaSeDevuelveTest {

    private lateinit var db: AvoqadoDatabase

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AvoqadoDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun cerrar() = db.close()

    @Test fun `la encuentra por su folio, y sin el por el pago con que se registro`() {
        val folio = venta()
        assertEquals(VentaParaDevolver.Lista(AttemptId(folio)), decide(pedido(folio)))
        assertEquals(VentaParaDevolver.Lista(AttemptId(folio)), decide(pedido(referencia = null)))
        assertNull(estorba(pedido(folio)))
    }

    @Test fun `una venta del motor que no esta en esta libreta se cobro en otra terminal`() {
        venta(pago = "otro-pago")
        assertEquals(TextosDeLaDevolucion.EN_OTRA_TERMINAL, no(pedido(AttemptId.nuevo().valor)))
    }

    /** El SDK trae su referencia de 12 dígitos y su llave es un UUID con guiones: ninguna es un folio del motor. */
    @Test fun `una venta del SDK no se devuelve con el motor`() {
        for (referencia in listOf("000000188231", "3f2504e0-4f89-11d3-9a0c-0305e82c3301", "", null)) {
            assertEquals("$referencia", TextosDeLaDevolucion.NO_DESDE_AQUI, no(pedido(referencia)))
            assertNull("$referencia", estorba(pedido(referencia)))
        }
    }

    @Test fun `solo la venta completa`() {
        val folio = venta()
        for (monto in listOf("99.99", "50.00", "100.01")) assertEquals(monto, TextosDeLaDevolucion.NO_DESDE_AQUI, no(pedido(folio, monto)))
        assertEquals("100 y 100.00 son lo mismo", VentaParaDevolver.Lista(AttemptId(folio)), decide(pedido(folio, "100")))
        assertEquals(TextosDeLaDevolucion.YA_TIENE_UNO, no(pedido(folio).copy(alreadyRefunded = BigDecimal("0.01"))))
    }

    @Test fun `lo ya devuelto o en duda no se repite, con el motor ni con el SDK`() {
        val casos = mapOf(
            ANOTADO to TextosDeLaDevolucion.VERIFICANDO, ENVIADO to TextosDeLaDevolucion.VERIFICANDO, NO_SE to TextosDeLaDevolucion.VERIFICANDO,
            CANCELADA to TextosDeLaDevolucion.YA_SE_REEMBOLSO, RECHAZADO to null, NO_SALIO to null,
        )
        for ((estado, texto) in casos) {
            val folio = venta(pago = "pago-$estado")
            cancelacion(folio, estado)
            assertEquals("$estado con el motor", texto?.let { VentaParaDevolver.No(it) } ?: VentaParaDevolver.Lista(AttemptId(folio)), decide(pedido(folio)))
            assertEquals("$estado con el SDK", texto, estorba(pedido(folio)))
        }
        // Un intento que no salió no borra que otro sí la devolvió.
        val folio = venta(pago = "pago-dos")
        cancelacion(folio, CANCELADA)
        cancelacion(folio, NO_SALIO)
        assertEquals(TextosDeLaDevolucion.YA_SE_REEMBOLSO, no(pedido(folio)))
    }

    // ── Los finales ─────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `manda la fila, no el evento`() {
        for (evento in listOf(null, EventoDeCobro.PorConfirmar(10_000), EventoDeCobro.Cortado, EventoDeCobro.TerminalOcupada)) {
            assertEquals("$evento", FinalDeLaDevolucion.Hecha, finalDeLaDevolucion(evento, fila(CANCELADA)))
        }
    }

    /** Sin un «no» claro, el dinero pudo salir: nunca se ofrece reintentar. */
    @Test fun `sin un final claro queda en verificacion`() {
        val duda = FinalDeLaDevolucion.No(TextosDeLaDevolucion.VERIFICANDO, reintentar = false)
        for (evento in listOf(null, EventoDeCobro.PorConfirmar(0), EventoDeCobro.ContratoDistinto, EventoDeCobro.Cancelada(4242))) {
            assertEquals("$evento", duda, finalDeLaDevolucion(evento, fila(ENVIADO)))
            assertEquals("$evento sin fila", duda, finalDeLaDevolucion(evento, null))
        }
    }

    @Test fun `cada motivo dice lo suyo`() {
        fun final(motivo: MotivoNoSalio, codigo: String? = null) =
            finalDeLaDevolucion(EventoDeCobro.NoSalioAlBanco(motivo, null), fila(NO_SALIO).copy(codigo = codigo))
        fun no(texto: String, reintentar: Boolean) = FinalDeLaDevolucion.No(texto, reintentar)

        assertEquals(no(TextosDeLaDevolucion.OTRA_TARJETA, true), final(MotivoNoSalio.OTRA_TARJETA))
        assertEquals(no(TextosDeLaDevolucion.SIN_CONEXION, true), final(MotivoNoSalio.SIN_RED))
        assertEquals(no(TextosDeLaDevolucion.NO_DESDE_AQUI, false), final(MotivoNoSalio.OTRO_AMBITO))
        assertEquals(no(TextosDeLaDevolucion.VERIFICANDO, false), final(MotivoNoSalio.CANCELACION_YA_EXISTE))
        assertEquals(no(TextosDeLaDevolucion.EL_BANCO_YA_CERRO, false), final(MotivoNoSalio.CANCELACION_NO_PERMITIDA, "TX_024"))
        for (c in listOf("TX_013", "TX_014")) assertEquals(no(TextosDeLaDevolucion.EL_BANCO_YA_LA_CANCELO, false), final(MotivoNoSalio.CANCELACION_NO_PERMITIDA, c))
        assertEquals(no("${TextosDeLaDevolucion.NO_SE_PUDO} (TX_099)", true), final(MotivoNoSalio.CANCELACION_NO_PERMITIDA, "TX_099"))
        assertEquals(no("${TextosDeLaDevolucion.NO_LO_ACEPTO} (05)", true), finalDeLaDevolucion(EventoDeCobro.Rechazado("05", "NEGADA"), fila(RECHAZADO)))
        for (m in listOf(MotivoNoSalio.NIP_INCORRECTO, MotivoNoSalio.TARJETA_RETIRADA, MotivoNoSalio.TERMINAL_OCUPADA)) {
            assertEquals("$m", no(TextosDeLaDevolucion.NO_SE_HIZO, true), final(m))
        }
    }

    /** hz:c833ea6b:D3: se acabó la espera (la insertaron, o nadie la acercó). Dice qué hacer; ningún otro motivo lo dice. */
    @Test fun `la espera que se acaba pide acercarla y no insertarla`() {
        val esperado = FinalDeLaDevolucion.No("No se hizo el reembolso: toca «Reintentar» y acerca la tarjeta, no la insertes", reintentar = true)
        assertEquals(
            listOf(MotivoNoSalio.LECTURA_VENCIDA),
            MotivoNoSalio.entries.filter { finalDeLaDevolucion(EventoDeCobro.NoSalioAlBanco(it, null), fila(NO_SALIO)) == esperado },
        )
    }

    /** hz:9fdee65f:D1: con el lector colgado, «Reintentar» vuelve a fallar hasta reiniciar la app. Sólo ese motivo lo dice. */
    @Test fun `con el lector colgado pide reiniciar y no reintentar`() {
        val esperado = FinalDeLaDevolucion.No("No se hizo el reembolso: la terminal necesita reiniciarse", reintentar = false)
        assertEquals(
            listOf(MotivoNoSalio.LECTOR_COLGADO),
            MotivoNoSalio.entries.filter { finalDeLaDevolucion(EventoDeCobro.NoSalioAlBanco(it, null), fila(NO_SALIO)) == esperado },
        )
    }

    /** «Cancelar» en el mismo instante en que se acaba la espera no enseña un error; una duda o un «no» del banco sí se dicen. */
    @Test fun `cortada con la espera vencida se va sin error`() {
        fun no(texto: String) = FinalDeLaDevolucion.No(texto, reintentar = true)
        for (texto in listOf(TextosDeLaDevolucion.NO_SE_HIZO, TextosDeLaDevolucion.NO_LA_ACERCARON, TextosDeLaDevolucion.NECESITA_REINICIARSE)) {
            assertEquals(texto, FinalDeLaDevolucion.Cortada, finalSiLaCortaron(true, no(texto)))
            assertEquals(texto, no(texto), finalSiLaCortaron(false, no(texto)))
        }
        for (final in listOf(no(TextosDeLaDevolucion.VERIFICANDO), no(TextosDeLaDevolucion.NO_LO_ACEPTO), FinalDeLaDevolucion.Hecha)) {
            assertEquals("$final", final, finalSiLaCortaron(true, final))
        }
    }

    /** La espera se acabó y tocaron «Cancelar» antes de que [DevolucionConElMotor.devolver] diera su final: se va sin error. */
    @Test fun `cancelar justo al vencer se va sin el error`() {
        lateinit var devolucion: DevolucionConElMotor
        val proceso = mockk<MotorDelProceso> {
            coEvery { ventaParaDevolver(any()) } coAnswers { devolucion.cortar(); VentaParaDevolver.No(TextosDeLaDevolucion.NO_LA_ACERCARON) }
        }
        devolucion = DevolucionConElMotor(proceso, mockk { coEvery { unresolvedForPayment(any()) } returns emptyList() }, mockk()) { error("no se cobra") }
        assertEquals(FinalDeLaDevolucion.Cortada, runBlocking { devolucion.devolver(pedido("x"), null) {} })
    }

    /** D14: antes decía «No se hizo el reembolso.», igual que cualquier otra falla. Ningún otro motivo lo dice. */
    @Test fun `la tarjeta que la terminal no acepta lo dice, y se puede reintentar`() {
        val esperado = FinalDeLaDevolucion.No(
            "La terminal no aceptó esa tarjeta para el reembolso. No se devolvió nada. Acércala otra vez, o escríbenos para regresar el dinero a la tarjeta.",
            reintentar = true,
        )
        assertEquals(
            listOf(MotivoNoSalio.NO_ADMITIDA),
            MotivoNoSalio.entries.filter { finalDeLaDevolucion(EventoDeCobro.NoSalioAlBanco(it, null), fila(NO_SALIO)) == esperado },
        )
    }

    /** Una tarjeta sólo se reembolsa a la tarjeta (founder, 30-sep), y para dinero se dice «reembolso» (glosario, 12-dic). */
    @Test fun `ningun texto sugiere efectivo ni dice devolucion`() {
        val textos = TextosDeLaDevolucion::class.java.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(null) as String }
        assertTrue("no se leyó ninguno", textos.isNotEmpty())
        for (t in textos) assertFalse(t, Regex("efectivo|devoluci[oó]n", RegexOption.IGNORE_CASE).containsMatchIn(t))
    }

    // ───────────── ─────────────

    private fun decide(p: PaymentContext.RefundPayment) = ventaParaDevolver(db.libretaDao(), p)

    private fun no(p: PaymentContext.RefundPayment) = (decide(p) as VentaParaDevolver.No).texto

    private fun estorba(p: PaymentContext.RefundPayment) = devolucionDelMotorQueEstorba(db.libretaDao(), p)

    private fun venta(pago: String? = PAGO): String =
        fila(APROBADO).copy(operacion = Operacion.VENTA, servidorPagoId = pago).also { db.libretaDao().insertar(it) }.attemptId

    private fun cancelacion(venta: String, estado: EstadoDelIntento) {
        db.libretaDao().insertar(fila(estado).copy(operacionOriginal = venta))
    }

    private fun fila(estado: EstadoDelIntento) = IntentoEntity(
        attemptId = AttemptId.nuevo().valor, operacion = Operacion.CANCELACION, venueId = "venue-1", importeCentavos = 10_000, vinculado = false,
        posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba", origen = Origen.LOCAL_SIN_SOLICITUD, estado = estado,
    )

    private fun pedido(referencia: String?, monto: String = "100.00") = PaymentContext.RefundPayment(
        venueId = "venue-1", staffId = "staff-1", amount = BigDecimal(monto), tip = BigDecimal.ZERO, originalPaymentId = PAGO, originalOrderId = null,
        originalTotalAmount = BigDecimal("100.00"), refundReason = RefundReason.CUSTOMER_REQUEST, merchantAccountId = "cm1caja0001",
        blumonSerialNumber = "SERIE00099", originalOperationNumber = 4242, originalReferenceNumber = referencia,
    )

    private companion object {
        const val PAGO = "cm1pago00001"
    }
}
