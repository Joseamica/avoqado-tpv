package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.motorlab.AvisoDelLector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bloque 2 (N37): el pitido de los avisos de sacar la tarjeta, en el reloj virtual, y cuáles salen altos. No suena nada: se apunta a qué
 * hora se pidió cada pitido.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PitidoDelLectorTest {
    private val folio = AttemptId.nuevo()
    private val aviso = MutableStateFlow<AvisoDelLector>(AvisoDelLector.Nada)
    private val pitidos = mutableListOf<Long>()

    private fun TestScope.escuchar() = backgroundScope.launch { pitarMientrasPidaRetirar(aviso) { pitidos += currentTime } }

    /** El aviso aparece a los 500 ms y se quita entre un pitido y el siguiente: lo que se detiene es la espera, no un pitido. */
    @Test fun `n37a RetiraLaTarjeta pita al aparecer y cada 2 s y se calla con Nada`() = runTest {
        escuchar()
        advanceTimeBy(500)
        aviso.value = AvisoDelLector.RetiraLaTarjeta(folio)
        advanceTimeBy(5_000)
        assertEquals(listOf(500L, 2_500L, 4_500L), pitidos)
        aviso.value = AvisoDelLector.Nada
        advanceTimeBy(30_000)
        assertEquals(3, pitidos.size)
    }

    /** El aviso sigue puesto 70 s, como cuando ya sacaron la tarjeta: mientras la antena escucha, el lector no mira la ranura. */
    @Test fun `n37b RetiraLaAnterior suena una vez y se calla`() = runTest {
        escuchar()
        advanceTimeBy(500)
        aviso.value = AvisoDelLector.RetiraLaAnterior(folio)
        advanceTimeBy(70_000)
        assertEquals(listOf(500L), pitidos)
    }

    /** El sensor trabado: el aviso no se quita en 10 min. El tope es de cada aviso: el siguiente trae su propio minuto. */
    @Test fun `n37c nunca pasa de 60 s`() = runTest {
        escuchar()
        aviso.value = AvisoDelLector.RetiraLaTarjeta(folio)
        advanceTimeBy(600_000)
        assertEquals((0L until 60_000L step 2_000L).toList(), pitidos)
        aviso.value = AvisoDelLector.RetiraLaTarjeta(AttemptId.nuevo())
        advanceTimeBy(600_000)
        assertEquals((600_000L until 660_000L step 2_000L).toList(), pitidos.drop(30))
    }

    @Test fun `n37d PideNip, NoRetiresLaTarjeta y Nada no suenan`() = runTest {
        escuchar()
        for (mudo in listOf(AvisoDelLector.PideNip(folio, 1), AvisoDelLector.NoRetiresLaTarjeta(folio), AvisoDelLector.Nada)) {
            aviso.value = mudo
            advanceTimeBy(70_000)
            assertEquals("$mudo", emptyList<Long>(), pitidos)
        }
        // Control: quien escucha sigue ahí y sí oye uno de retirar.
        aviso.value = AvisoDelLector.RetiraLaTarjeta(folio)
        advanceTimeBy(1_000)
        assertEquals(1, pitidos.size)
    }

    /** El aviso sigue puesto después de sacar la tarjeta: repetir el pitido diría que sigue adentro. */
    @Test fun `n37e MeteOtraVez suena una vez y se calla`() = runTest {
        escuchar()
        advanceTimeBy(500)
        aviso.value = AvisoDelLector.MeteOtraVez(folio)
        advanceTimeBy(70_000)
        assertEquals(listOf(500L), pitidos)
        // La metió y el chip tampoco contestó: vuelve a aparecer, y vuelve a sonar una vez.
        aviso.value = AvisoDelLector.NoRetiresLaTarjeta(folio)
        advanceTimeBy(3_000)
        aviso.value = AvisoDelLector.MeteOtraVez(folio)
        advanceTimeBy(70_000)
        assertEquals(listOf(500L, 73_500L), pitidos)
    }

    @Test fun `n37f salen altos RetiraLaTarjeta y MeteOtraVez y ningun otro`() {
        for (alto in listOf(AvisoDelLector.RetiraLaTarjeta(folio), AvisoDelLector.MeteOtraVez(folio))) {
            assertTrue("$alto", saleAlta(alto))
        }
        for (bajo in listOf(
            AvisoDelLector.RetiraLaAnterior(folio), AvisoDelLector.PideNip(folio, 1), AvisoDelLector.NoRetiresLaTarjeta(folio), AvisoDelLector.Nada,
        )) assertFalse("$bajo", saleAlta(bajo))
    }

    // ── hz:c833ea6b:D3: el reembolso del motor sólo se lee acercando, y con la tarjeta insertada el lector no se entera ──

    private val escucha = MutableStateFlow(false)
    private val recordatorio = mutableListOf<Pair<Long, Boolean>>()

    private fun TestScope.esperarLaTarjeta() =
        backgroundScope.launch { recordarQueSeAcerca(escucha, { pitidos += currentTime }) { recordatorio += currentTime to it } }

    @Test fun `d3a si nadie la acerca en 6 s lo dice y suena una sola vez`() = runTest {
        esperarLaTarjeta()
        advanceTimeBy(500)
        escucha.value = true
        advanceTimeBy(29_000)
        assertEquals(listOf(6_500L), pitidos)
        assertEquals(6_500L to true, recordatorio.last())
    }

    /** Leída o vencida, el lector deja de escuchar: el recordatorio se quita, y no aparece mientras el banco contesta. */
    @Test fun `d3b si la acercan antes no sale, y si ya salio se quita al leerla`() = runTest {
        esperarLaTarjeta()
        escucha.value = true
        advanceTimeBy(5_900)
        escucha.value = false
        advanceTimeBy(60_000)
        assertEquals(emptyList<Long>(), pitidos)
        assertFalse(recordatorio.any { it.second })
        escucha.value = true // «Reintentar»: vuelve a contar desde cero
        advanceTimeBy(6_500)
        assertTrue(recordatorio.last().second)
        escucha.value = false
        advanceTimeBy(60_000)
        assertFalse(recordatorio.last().second)
        assertEquals(1, pitidos.size)
    }
}
