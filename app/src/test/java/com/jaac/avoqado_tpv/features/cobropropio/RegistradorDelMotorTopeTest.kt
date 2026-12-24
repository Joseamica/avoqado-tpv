package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.google.gson.Gson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import java.math.BigDecimal
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Revisión final C1 (b) · arreglo r4: tras aprobar, la espera del recibo es el tope del registro más la lectura final de la fila
 * (acotada). Sin registro a tiempo, `null`: la pantalla pinta el «Cobrado» sin recibo que ya existe. Las dos primeras, con reloj real
 * y un tope corto (miden que una lectura colgada no estira la espera); las de B3, con reloj virtual, los topes de producción y la
 * lectura final en un despachador que controla la prueba (arreglo r5, R5.9).
 */
class RegistradorDelMotorTopeTest {

    private val folio = AttemptId.nuevo()
    private val libreta = mockk<Libreta>()
    private val recovery = mockk<LedgerApprovalRecovery>()

    private fun fila(registro: EstadoDelRegistro, recibo: PaymentReceipt? = null) = mockk<IntentoEntity>().also {
        every { it.registro } returns registro
        every { it.servidorPagoId } returns (recibo?.paymentId ?: "pago-1")
        every { it.registroRecibo } returns recibo?.let { r -> Gson().toJson(r) }
    }

    private fun medir(bloque: suspend () -> Any?): Pair<Any?, Long> = runBlocking {
        val t0 = System.nanoTime()
        val r = bloque()
        r to (System.nanoTime() - t0) / 1_000_000
    }

    /** Arreglo r3: el registro colgado (su lectura no contesta) y la lectura final también: a lo más el tope más la lectura acotada. */
    @Test fun `una lectura de la libreta colgada no estira la espera mas alla del tope`() {
        val colgada = CountDownLatch(1)
        val entro = CountDownLatch(1)
        every { libreta.buscar(folio) } answers { entro.countDown(); colgada.await(); null }
        coEvery { recovery.registrarFolio(libreta, folio, any()) } coAnswers { delay(10_000); null }
        val (r, ms) = try { medir { RegistradorDelMotor(libreta, recovery, tope = TOPE).registrarYa(folio) } } finally { colgada.countDown() }
        assertNull(r)
        assertEquals("la lectura final sí empezó (y se colgó)", 0L, entro.count)
        val limite = TOPE + LECTURA
        assertTrue("esperó $ms ms con un tope de $TOPE y la lectura", ms < limite + HOLGURA)
    }

    @Test fun `el registro que queda al tope no suma otra espera encima`() {
        every { libreta.buscar(folio) } returns fila(EstadoDelRegistro.REGISTRADO)
        coEvery { recovery.registrarFolio(libreta, folio, any()) } coAnswers { delay(10_000); null }
        coEvery { recovery.reciboDelServidor(any()) } returns DEL_SERVIDOR
        val (r, ms) = medir { RegistradorDelMotor(libreta, recovery, tope = TOPE).registrarYa(folio) }
        assertEquals("REGISTRADO sin recibo en la fila (la evidencia del SERVIDOR): se le pide", RegistroDelFolio("pago-1", DEL_SERVIDOR), r)
        assertTrue("esperó $ms ms con un tope de $TOPE", ms < TOPE + HOLGURA)
    }

    /** hz:6e9bf65f:D8: sin el ticket no hay registro que pintar (antes, uno en ceros); con el recibo en la fila no se pide. */
    @Test fun `registrado sin su ticket no se da por completo`() {
        every { libreta.buscar(folio) } returns fila(EstadoDelRegistro.REGISTRADO)
        coEvery { recovery.registrarFolio(libreta, folio, any()) } returns null
        coEvery { recovery.reciboDelServidor(any()) } returns null
        assertNull(runBlocking { RegistradorDelMotor(libreta, recovery).registrarYa(folio) })
        coVerify(exactly = 1) { recovery.reciboDelServidor(any()) }

        every { libreta.buscar(folio) } returns fila(EstadoDelRegistro.REGISTRADO, DE_LA_FILA)
        assertEquals(DE_LA_FILA, runBlocking { RegistradorDelMotor(libreta, recovery).registrarYa(folio) }?.recibo)
        coVerify(exactly = 1) { recovery.reciboDelServidor(any()) }
    }

    /**
     * Arreglo r3 (B3) · r5 (R5.9): el registro contesta a medio segundo del tope de producción (reloj virtual) con SU recibo, y la fila
     * ya es `REGISTRADO` con OTRO (distinguible). Con la lectura final que sí contesta, la pantalla trae el de la FILA, sin esperar más.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `B3 con la fila legible la pantalla trae el recibo de la fila`() = runTest {
        registroAMedioSegundoDelTope()
        val r = RegistradorDelMotor(libreta, recovery, lectura = StandardTestDispatcher(testScheduler)).registrarYa(folio)
        assertEquals(DE_LA_FILA.receiptUrl, r?.recibo?.receiptUrl)
        assertEquals(29_500L, currentTime)
    }

    /** B3 · r5 (R5.9): la lectura final no contesta (su despachador nunca corre): al vencer su tope, el recibo del REGISTRO. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `B3 con la lectura vencida la pantalla trae el recibo del registro`() = runTest {
        registroAMedioSegundoDelTope()
        val nunca = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        val r = RegistradorDelMotor(libreta, recovery, lectura = nunca).registrarYa(folio)
        assertEquals(DEL_REGISTRO.receiptUrl, r?.recibo?.receiptUrl)
        assertEquals(30_500L, currentTime)
    }

    /** Arreglo r7: el tope de producción es exactamente 30 s (las pruebas de B3 con reloj virtual dependen de ese valor). */
    @Test fun `el tope de produccion es exactamente 30 segundos`() = assertEquals(30_000L, RegistradorDelMotor.TOPE_MS)

    /** Arreglo r5 (prueba 7): un recibo dañado o a medias en la fila se lee como «sin recibo»; nunca lanza. */
    @Test fun `un recibo danado o a medias en la fila es sin recibo`() {
        fun con(texto: String?) = mockk<IntentoEntity>().also { every { it.registroRecibo } returns texto }
        val entero = Gson().toJson(DE_LA_FILA)
        assertEquals("el entero sí se lee", DE_LA_FILA, LedgerApprovalRecovery.reciboDeLaFila(con(entero)))
        for (danado in listOf(null, "", "{", "no es json", "[]", "\"texto\"", entero.take(entero.length / 2), """{"paymentId":"x"}""")) {
            assertNull("«$danado»", LedgerApprovalRecovery.reciboDeLaFila(con(danado)))
        }
    }

    /** El registro contesta a los 29,5 s (FIJO: medio segundo antes del tope de 30 s de producción) con [DEL_REGISTRO]; desde ahí la fila es `REGISTRADO` con [DE_LA_FILA]. */
    private fun registroAMedioSegundoDelTope() {
        val registrado = java.util.concurrent.atomic.AtomicBoolean()
        every { libreta.buscar(folio) } answers { if (registrado.get()) fila(EstadoDelRegistro.REGISTRADO, DE_LA_FILA) else fila(EstadoDelRegistro.PENDIENTE) }
        coEvery { recovery.registrarFolio(libreta, folio, any()) } coAnswers {
            delay(29_500L) // FIJO (r6, R6.6): un tope de producción más corto deja la pantalla sin recibo y pone roja la prueba
            registrado.set(true) // el commit de `REGISTRADO` con su recibo, como `registrarUnaVez`
            RegistroDelFolio(DEL_REGISTRO.paymentId, DEL_REGISTRO)
        }
    }

    private companion object {
        const val TOPE = 1_500L
        const val HOLGURA = 500L

        /** `RegistradorDelMotor.TOPE_DE_LA_LECTURA_MS`. */
        const val LECTURA = 1_000L

        val DEL_REGISTRO = PaymentReceipt("cpagodelaprueba0000000003", "https://recibos.ejemplo/r/b3-registro", "llave-r", BigDecimal.ONE, BigDecimal.ZERO)
        val DE_LA_FILA = PaymentReceipt("cpagodelaprueba0000000003", "https://recibos.ejemplo/r/b3-fila", "llave-f", BigDecimal.ONE, BigDecimal.ZERO)
        val DEL_SERVIDOR = PaymentReceipt("pago-1", "https://recibos.ejemplo/r/del-servidor", "llave-s", BigDecimal.ONE, BigDecimal.ZERO)
    }
}
