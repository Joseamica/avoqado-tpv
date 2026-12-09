package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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

    @Test fun `una lectura de la libreta colgada no estira la espera mas alla del tope`() {
        every { libreta.buscar(folio) } answers { Thread.sleep(3_000); null }
        val (r, ms) = medir { RegistradorDelMotor(libreta, recovery, tope = TOPE).registrarYa(folio) }
        assertNull(r)
        assertTrue("esperó $ms ms con un tope de $TOPE", ms < TOPE + HOLGURA)
    }

    @Test fun `el registro que queda al tope no suma otra espera encima`() {
        var lecturas = 0
        every { libreta.buscar(folio) } answers { if (lecturas++ == 0) fila(EstadoDelRegistro.PENDIENTE) else fila(EstadoDelRegistro.REGISTRADO) }
        coEvery { recovery.registrarFolio(libreta, folio, any(), any()) } coAnswers { delay(10_000); null }
        val (r, ms) = medir { RegistradorDelMotor(libreta, recovery, tope = TOPE).registrarYa(folio) }
        assertEquals(RegistroDelFolio("pago-1", null), r)
        assertTrue("esperó $ms ms con un tope de $TOPE", ms < TOPE + HOLGURA)
    }

    private companion object {
        const val TOPE = 1_500L
        const val HOLGURA = 500L
    }
}
