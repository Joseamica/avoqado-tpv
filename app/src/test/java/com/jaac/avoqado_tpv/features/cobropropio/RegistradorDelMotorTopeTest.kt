package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Revisión final C1 (b): tras aprobar, TODA la espera del recibo (las lecturas de la libreta y el POST) cabe en un solo tope.
 * Al vencer, `null`: la pantalla pinta el «Cobrado» sin recibo que ya existe. Reloj real, con un tope corto.
 */
class RegistradorDelMotorTopeTest {

    private val folio = AttemptId.nuevo()
    private val libreta = mockk<Libreta>()
    private val recovery = mockk<LedgerApprovalRecovery>().also { every { it.registroReciente(folio) } returns null }

    private fun fila(registro: EstadoDelRegistro) = mockk<IntentoEntity>().also {
        every { it.registro } returns registro
        every { it.servidorPagoId } returns "pago-1"
    }

    private fun medir(bloque: suspend () -> Any?): Pair<Any?, Long> = runBlocking {
        val t0 = System.nanoTime()
        val r = bloque()
        r to (System.nanoTime() - t0) / 1_000_000
    }

    /** Arreglo r3: el registro colgado (su lectura no contesta) y la lectura final también: a lo más el tope más la lectura acotada. */
    @Test fun `una lectura de la libreta colgada no estira la espera mas alla del tope`() {
        every { libreta.buscar(folio) } answers { Thread.sleep(3_000); null }
        coEvery { recovery.registrarFolio(libreta, folio, any(), any()) } coAnswers { delay(10_000); null }
        val (r, ms) = medir { RegistradorDelMotor(libreta, recovery, tope = TOPE).registrarYa(folio) }
        assertNull(r)
        val limite = TOPE + LECTURA
        assertTrue("esperó $ms ms con un tope de $TOPE y la lectura", ms < limite + HOLGURA)
    }

    @Test fun `el registro que queda al tope no suma otra espera encima`() {
        every { libreta.buscar(folio) } returns fila(EstadoDelRegistro.REGISTRADO)
        coEvery { recovery.registrarFolio(libreta, folio, any(), any()) } coAnswers { delay(10_000); null }
        val (r, ms) = medir { RegistradorDelMotor(libreta, recovery, tope = TOPE).registrarYa(folio) }
        assertEquals(RegistroDelFolio("pago-1", null), r)
        assertTrue("esperó $ms ms con un tope de $TOPE", ms < TOPE + HOLGURA)
    }

    /**
     * Arreglo r3 (B3): el registro contesta a los 29.5 s de un tope de 30 s (reloj virtual). La pantalla trae su recibo, no «quedó en
     * cola», aunque la fila siga `PENDIENTE` cuando faltaba un segundo.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `el recibo que llega a los 29 s y medio de un tope de 30 llega a la pantalla`() = runTest {
        val recibo = PaymentReceipt("cpagodelaprueba0000000003", "https://recibos.ejemplo/r/b3", "llave", BigDecimal.ONE, BigDecimal.ZERO)
        every { libreta.buscar(folio) } returns fila(EstadoDelRegistro.PENDIENTE)
        coEvery { recovery.registrarFolio(libreta, folio, any(), any()) } coAnswers { delay(29_500); RegistroDelFolio(recibo.paymentId, recibo) }

        val r = RegistradorDelMotor(libreta, recovery, tope = 30_000).registrarYa(folio)

        assertEquals("https://recibos.ejemplo/r/b3", r?.recibo?.receiptUrl)
        assertEquals("contestó a los 29.5 s", 29_500L, currentTime)
    }

    private companion object {
        const val TOPE = 1_500L
        const val HOLGURA = 500L

        /** `RegistradorDelMotor.TOPE_DE_LA_LECTURA_MS`. */
        const val LECTURA = 1_000L
    }
}
