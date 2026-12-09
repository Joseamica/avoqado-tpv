package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import android.database.sqlite.SQLiteDiskIOException
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.REVERSO
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.Companion.RESULTADO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS

/**
 * Task 0: el banco de pruebas sobre la base de la app. Cada prueba comprueba UNA pieza inyectada (el reloj, el transporte,
 * el ejecutor, la falla dentro de la transacción y el proceso), con el motor real y la base real de la app en archivo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
@OptIn(ExperimentalCoroutinesApi::class)
class SondaDelBancoTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    @Test(timeout = T) fun `el reloj manda`() = banco { b ->
        val t0 = b.reloj.ahora()
        val aprobada = b.venta(0)
        assertTrue(b.esperar(b.cobrar(aprobada)).last() is EventoDeCobro.Aprobado)
        assertEquals("t0 es el del reloj virtual", t0, b.fila(aprobada.id)!!.enviadoEnMs)

        val callada = b.venta(20)
        val inicio = System.nanoTime()
        b.cobrar(callada)
        b.bombearHasta("la venta callada llegó a Blumon") { b.blumon.simulador.pedidas(VENTA, callada.id).isNotEmpty() }
        assertEquals(t0, b.fila(callada.id)!!.enviadoEnMs)
        b.bombearDurante(MEDIO_SEGUNDO)
        // Task 6: la venta salió con el pendiente (PENDIENTE), que no es compromiso.
        assertEquals("sin mover el reloj nadie se compromete", EstadoDelReverso.PENDIENTE, b.fila(callada.id)!!.reverso)

        b.reloj.avanzar(20_000)
        b.bombearHasta("el motor se comprometió a reversar") {
            b.fila(callada.id)!!.reverso !in setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE)
        }
        assertTrue("el plazo lo midió el reloj virtual, no 15 s de pared", System.nanoTime() - inicio < 15_000_000_000L)
    }

    @Test(timeout = T) fun `el transporte es el local`() = banco { b ->
        val s = b.venta(0)
        assertTrue(b.esperar(b.cobrar(s)).last() is EventoDeCobro.Aprobado)
        assertEquals(1, b.ventas)
        assertTrue("se resolvió algún nombre", b.hosts.isNotEmpty())
        assertEquals("ninguna conexión a otro host", setOf("localhost"), b.hosts.toSet())
    }

    @Test(timeout = T) fun `el ejecutor es el de la prueba`() = banco { b ->
        // Se deja de bombear con el cierre del reverso detenido antes de su commit: así nada que lance la entrega corrió ya.
        // (Parar al ver NO_SE_COBRO es una carrera: una misma pasada de runCurrent puede llegar hasta el POST del reporte.)
        val enElCierre = CountDownLatch(1)
        val sigue = CountDownLatch(1)
        b.antesDelCommit = { if (it == "cerrarVuelta") { enElCierre.countDown(); sigue.await(T, MILLISECONDS) } }
        val s = b.venta(20)
        b.cobrar(s)
        b.bombearHasta("la venta llegó a Blumon") { b.blumon.simulador.pedidas(VENTA, s.id).isNotEmpty() }
        b.reloj.avanzar(15_000)
        b.bombearHasta("el reverso confirmado se está guardando") { enElCierre.count == 0L }
        sigue.countDown()
        assertEquals(1, b.blumon.simulador.pedidas(REVERSO, s.id).size)

        Thread.sleep(MEDIO_SEGUNDO)
        assertEquals("el cierre ya está en la base", EstadoDelIntento.NO_SE_COBRO, b.fila(s.id)?.estado)
        assertTrue("sin el ejecutor de la prueba el reporte no sale", b.servidor.registro.value.isEmpty())

        b.fondo.advanceUntilIdle()
        b.bombearHasta("salió el reporte") { b.servidor.registro.value.isNotEmpty() }
        assertEquals(listOf("REVERSADA"), b.servidor.pedidas(RESULTADO, s.id).map { it.reportado })
    }

    @Test(timeout = T) fun `antesDelCommit revierte`() = banco { b ->
        val s = b.venta(0)
        // Cada operación con lo que OTRA conexión ve del folio dentro de su transacción, antes de su commit.
        val vistas = CopyOnWriteArrayList<Pair<String, EstadoDelIntento?>>()
        b.antesDelCommit = {
            vistas += it to b.fila(s.id)?.estado
            if (it == "anotar") throw SQLiteDiskIOException("disco simulado")
        }
        runCatching { b.esperar(b.cobrar(s)) }
        b.bombearDurante(MEDIO_SEGUNDO)
        val f = b.fila(s.id)
        val final = b.esperar(b.cobrar(s)).lastOrNull()
        // «anotar»: su INSERT ya está hecho y no se ve (el gancho corre antes del commit). «transicionar»: el INSERT de anotar se
        // revirtió. «vetarPorCorte»: su propio INSERT tampoco se ve antes de su commit.
        for (op in listOf("anotar", "transicionar", "vetarPorCorte")) {
            val v = vistas.firstOrNull { it.first == op }
            assertTrue("«$op» corrió: $vistas", v != null)
            assertNull("otra conexión no ve el folio dentro de «$op», antes de su commit: $vistas", v!!.second)
        }
        assertEquals("nada salió al banco", 0, b.ventas)
        // El INSERT de anotar se revirtió; la fila que queda es el veto posterior (`vetarPorCorte`, NO_SALIO), nunca una viva.
        assertTrue(
            "ninguna fila viva (ANOTADO o ENVIADO) ni con un reverso empezado: ${f?.let { "${it.estado}/${it.motivoNoSalio}/${it.reverso}" }}",
            f == null || (f.estado != EstadoDelIntento.ANOTADO && f.estado != EstadoDelIntento.ENVIADO && f.reverso == EstadoDelReverso.NINGUNO),
        )
        assertTrue("el final del folio es «no salió» (la app: «No se pudo preparar el cobro.»)", final is EventoDeCobro.NoSalioAlBanco)
    }

    @Test(timeout = T) fun `el proceso p2 recupera`() = banco { p1 ->
        val s = p1.venta(20)
        p1.cobrar(s)
        p1.bombearHasta("la venta salió") { p1.blumon.simulador.pedidas(VENTA, s.id).isNotEmpty() }
        assertEquals(EstadoDelIntento.ENVIADO, p1.fila(s.id)!!.estado)

        p1.reabrir(procesoId = "p2").use { p2 ->
            assertEquals(listOf(s.id), p2.recuperar())
            val f = p2.fila(s.id)!!
            assertEquals(EstadoDelIntento.NO_SE, f.estado)
            assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
            assertEquals("la recuperación no estampa el proceso", "p1", f.procesoId)

            val nueva = p2.venta(0)
            assertTrue(p2.esperar(p2.cobrar(nueva)).last() is EventoDeCobro.Aprobado)
            assertEquals("una venta nueva en p2 lleva p2", "p2", p2.fila(nueva.id)!!.procesoId)
        }
    }

    private companion object {
        const val T = 60_000L
        const val MEDIO_SEGUNDO = 500L
    }
}
