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

    private val espera = MutableStateFlow(false)
    private val recordatorio = MutableStateFlow(false)

    private fun TestScope.recordar() {
        backgroundScope.launch { recordarQueSeAcerca(espera) { recordatorio.value = it } }
        mirar()
    }

    private fun TestScope.mirar() = backgroundScope.launch { pitarSiNadieLaAcerca(recordatorio) { pitidos += currentTime } }

    @Test fun `d3a si nadie la acerca en 6 s lo dice y avisa una sola vez`() = runTest {
        recordar()
        advanceTimeBy(500)
        espera.value = true
        advanceTimeBy(5_900)
        assertFalse(recordatorio.value)
        advanceTimeBy(24_000)
        assertTrue(recordatorio.value)
        assertEquals(listOf(6_500L), pitidos)
    }

    @Test fun `d3b si la acercan antes no sale, si ya salio se quita al sentirla, y Reintentar cuenta desde cero`() = runTest {
        recordar()
        espera.value = true
        advanceTimeBy(5_900)
        espera.value = false
        advanceTimeBy(60_000)
        assertEquals(emptyList<Long>(), pitidos)
        espera.value = true
        advanceTimeBy(5_900)
        assertFalse(recordatorio.value)
        advanceTimeBy(200)
        assertTrue(recordatorio.value)
        espera.value = false
        advanceTimeBy(60_000)
        assertFalse(recordatorio.value)
        assertEquals(1, pitidos.size)
    }

    /** Android recreó la actividad con el recordatorio puesto: se sigue leyendo y no vuelve a sonar. */
    @Test fun `d3c quien empieza a mirar con el recordatorio puesto no lo repite, y el siguiente si suena`() = runTest {
        recordatorio.value = true
        mirar()
        advanceTimeBy(10_000)
        assertEquals(emptyList<Long>(), pitidos)
        recordatorio.value = false
        advanceTimeBy(100)
        recordatorio.value = true
        advanceTimeBy(100)
        assertEquals(1, pitidos.size)
    }
}
