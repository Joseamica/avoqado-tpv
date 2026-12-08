package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.EstadoDelReversoEnServidor
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.REVERSO
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.Companion.RESULTADO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS

/**
 * Task 10 (§8.4): lo que hará la PAX con `am force-stop`, sobre el banco. El proceso muere con el reverso confirmado en el
 * disco (`NO_SE_COBRO`, reporte `PENDIENTE`) y el reporte sin entregar; otro proceso abre el MISMO archivo (no una copia) y
 * `recuperar()` entrega el reporte UNA vez, sin otra venta ni otro reverso.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
@OptIn(ExperimentalCoroutinesApi::class)
class ReabrirLaMismaBaseTest {

    @get:Rule val carpeta = TemporaryFolder()

    @Test(timeout = T) fun `el acuse y el reporte siguen al reabrir y fondo los entrega sin repetir`() =
        BancoSobreLaBase(carpeta.newFolder()).use { p1 ->
            // El hilo de Room se detiene justo después del commit de `cerrarVuelta`: antes de que el motor lance la entrega.
            val llego = CountDownLatch(1)
            val sigue = CountDownLatch(1)
            p1.enCompuerta = { cuando, op ->
                if (op == CIERRE && cuando == Compuerta.DESPUES_DEL_COMMIT) { llego.countDown(); sigue.await(T, MILLISECONDS) }
            }
            val s = p1.venta(20) // Blumon calla la venta y confirma el reverso en la vuelta 1
            p1.cobrar(s)
            p1.bombearHasta("la venta llegó a Blumon") { p1.blumon.simulador.pedidas(VENTA, s.id).isNotEmpty() }
            p1.reloj.avanzar(15_000)
            p1.bombearHasta("el reverso confirmado ya está en el disco") { llego.count == 0L }

            val antes = p1.fila(s.id)!!
            assertEquals(EstadoDelIntento.NO_SE_COBRO, antes.estado)
            assertEquals(EstadoDelReporte.PENDIENTE, antes.reporte)
            assertTrue(antes.reversoSalio)
            assertTrue("el reporte todavía no sale", p1.servidor.pedidas(RESULTADO, s.id).isEmpty())
            val reversos = p1.reversos.size
            assertEquals(1, p1.blumon.simulador.pedidas(REVERSO, s.id).size)

            // Muere aquí (base cerrada, nada de p1 vuelve a correr) y otro proceso abre el MISMO archivo.
            p1.reabrir(procesoId = "p2").use { p2 ->
                sigue.countDown()
                p2.recuperar()
                p2.bombearHasta("el reporte se entregó") { p2.fila(s.id)!!.reporte == EstadoDelReporte.ENTREGADO }
                p2.reloj.avanzar(60_000)
                p2.bombearDurante(MEDIO_SEGUNDO)

                assertEquals("UN reporte, el del reverso", listOf("REVERSADA"), p2.servidor.pedidas(RESULTADO, s.id).map { it.reportado })
                val f = p2.fila(s.id)!!
                assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
                assertEquals(EstadoDelReversoEnServidor.REVERSED, f.estadoEnServidor)
                assertEquals("una sola venta", 1, p2.ventas)
                assertEquals("ningún reverso nuevo", 1, p2.blumon.simulador.pedidas(REVERSO, s.id).size)
                assertEquals("ni un byte de reverso más", reversos, p2.reversos.size)

                // Un segundo arranque ya no encuentra nada que entregar.
                p2.recuperar()
                p2.bombearDurante(MEDIO_SEGUNDO)
                assertEquals(1, p2.servidor.pedidas(RESULTADO, s.id).size)
            }
        }

    private companion object {
        const val T = 60_000L
        const val MEDIO_SEGUNDO = 500L
        const val CIERRE = "cerrarVuelta"
    }
}
