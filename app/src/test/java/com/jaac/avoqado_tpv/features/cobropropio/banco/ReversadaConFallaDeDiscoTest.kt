package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.LoQueVe
import com.avoqado.cobropropio.libreta.ResultadoParaReportar
import com.avoqado.cobropropio.libreta.TextoDeLaCajera
import com.avoqado.cobropropio.libreta.obligaAlCierre
import com.avoqado.cobropropio.libreta.textoDeLaCajera
import com.avoqado.cobropropio.motor.Ocupacion
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.REVERSO
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Task 9 (§8.3, §4 «Guardar un resultado leído»): lo leído de Blumon (el `APROBADO`, la `REVERSADA`) se guarda reintentando el
 * GUARDADO, nunca el POST. Una falla pasajera de SQLite (en el commit o al leer la fila) se repite cada 1 s hasta `t0 + 60`; una
 * permanente, o pasar de ahí, suelta al dueño y deja el folio como huérfano, pintado desde lo guardado (L10). Sobre el banco:
 * motor real, base real de la app y Blumon simulado por HTTPS. Escenarios por los centavos: 0 aprueba; 20 se calla con la venta
 * y confirma el reverso (`REVERSADA`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
@OptIn(ExperimentalCoroutinesApi::class)
class ReversadaConFallaDeDiscoTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    /** La venta sale y llega a Blumon (el reloj no se movió: su t0 es el de antes de cobrar). */
    private fun salida(b: BancoSobreLaBase, s: SolicitudDeVenta) = b.cobrar(s).also {
        b.bombearHasta("la venta llegó a Blumon") { b.blumon.simulador.pedidas(VENTA, s.id).isNotEmpty() }
    }

    /** Mueve el reloj de 250 en 250 ms, dejando correr Room y la red entre pasos, hasta [cond]. */
    private fun avanzarHasta(b: BancoSobreLaBase, nombre: String, cond: () -> Boolean) {
        val tope = b.reloj.ahora() + 120_000
        while (!cond()) {
            assertTrue("«$nombre» no pasó en 120 s del reloj", b.reloj.ahora() < tope)
            b.bombearDurante(50)
            b.reloj.avanzar(250)
        }
    }

    /** Una sola vez: `true` la primera vez que se pide. */
    private class UnaVez {
        private val quedan = AtomicBoolean(true)
        fun ahora(): Boolean = quedan.compareAndSet(true, false)
        val usada: Boolean get() = !quedan.get()
    }

    /** La lectura del folio [s] falla UNA vez (base ocupada) dentro de la escritura [op] de la libreta. */
    private fun leerFallaUnaVez(b: BancoSobreLaBase, s: SolicitudDeVenta, op: String): UnaVez {
        val falla = UnaVez()
        val escritura = AtomicReference<String?>()
        b.enCompuerta = { cuando, o -> if (cuando == Compuerta.ANTES_DE_ABRIR) escritura.set(o) }
        b.alBuscar = { folio -> if (folio == s.id.valor && escritura.get() == op && falla.ahora()) throw SQLiteDatabaseLockedException("ocupada") }
        return falla
    }

    @Test(timeout = T) fun `cerrarVuelta falla una vez`() = banco { b ->
        val s = b.venta(20)
        val cobro = salida(b, s)
        val falla = UnaVez()
        b.antesDelCommit = { if (it == CIERRE && falla.ahora()) throw SQLiteDiskIOException("disco") }
        avanzarHasta(b, "el cobro terminó") { cobro.isCompleted }

        assertTrue("la falla se inyectó", falla.usada)
        assertEquals(EventoDeCobro.NoSeCobro, cobro.getCompleted().last())
        val f = b.fila(s.id)!!
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
        assertEquals(EstadoDelReverso.CONFIRMADO, f.reverso)
        assertTrue("M7: NO_SE_COBRO sólo con el reverso salido", f.reversoSalio)
        assertEquals(ResultadoParaReportar.CONFIRMADO, f.resultadoParaReportar)
        assertEquals("ninguna otra vuelta", 1, b.reversos.size)
        assertEquals(1, b.ventas)
    }

    @Test(timeout = T) fun `cerrarVuelta falla siempre para esa fila`() = banco { b ->
        val t0 = b.reloj.ahora()
        val s = b.venta(20)
        val cobro = salida(b, s)
        b.antesDelCommit = { if (it == CIERRE) throw SQLiteDiskIOException("disco") }

        avanzarHasta(b, "t0+59") { b.reloj.ahora() >= t0 + 59_000 }
        assertEquals(t0 + 59_000, b.reloj.ahora())
        assertEquals(EventoDeCobro.PorConfirmar(s.importeCentavos), cobro.getCompleted().last())
        assertEquals("a +59 sigue reintentando el guardado", Ocupacion.TERMINANDO_ANTERIOR, b.motor.ocupacion.value)
        assertEquals(EstadoDelReverso.RECLAMADO, b.fila(s.id)!!.reverso)

        b.reloj.avanzar(1_000) // t0+60: el último intento falla y el dueño se suelta
        b.bombearHasta("el dueño se soltó en t0+60") { b.motor.ocupacion.value == Ocupacion.LIBRE }

        // La fila quedó como la dejó `cerrarHuerfana`: el acuse nunca se guardó, así que se pinta desde lo guardado (L10).
        val f = b.fila(s.id)!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReverso.NO_CONCLUYENTE, f.reverso)
        assertTrue(f.pudoEntrar)
        assertEquals(EstadoDelReporte.PENDIENTE, f.reporte)
        assertEquals(ResultadoParaReportar.PUDO_ENTRAR, f.resultadoParaReportar)
        assertFalse(f.reversoSalio)
        assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true), textoDeLaCajera(f, trabajoVivo = false))

        // Las demás ventas siguen, y no sale ningún POST de más.
        val otra = b.venta(0)
        val segundo = b.cobrar(otra)
        b.bombearHasta("la otra venta terminó") { segundo.isCompleted }
        assertTrue(segundo.getCompleted().last() is EventoDeCobro.Aprobado)
        assertEquals(2, b.ventas)
        assertEquals("una sola vuelta del primer folio", 1, b.reversos.size)
        assertEquals(1, b.blumon.simulador.pedidas(REVERSO, s.id).size)
    }

    @Test(timeout = T) fun `el APROBADO leido con falla pasajera se guarda sin repetir el POST`() = banco { b ->
        val s = b.venta(0)
        val falla = UnaVez()
        b.antesDelCommit = { if (it == APROBACION && falla.ahora()) throw SQLiteDiskIOException("disco") }
        val cobro = b.cobrar(s)
        avanzarHasta(b, "el cobro terminó") { cobro.isCompleted }

        assertTrue("la falla se inyectó", falla.usada)
        assertTrue(cobro.getCompleted().last() is EventoDeCobro.Aprobado)
        assertEquals(EstadoDelIntento.APROBADO, b.fila(s.id)!!.estado)
        assertEquals(1, b.ventas)
    }

    @Test(timeout = T) fun `la LECTURA de la fila falla una vez al guardar el APROBADO`() = banco { b ->
        val s = b.venta(0)
        val falla = leerFallaUnaVez(b, s, APROBACION)
        val cobro = b.cobrar(s)
        avanzarHasta(b, "el cobro terminó") { cobro.isCompleted }

        assertTrue("la falla se inyectó", falla.usada)
        assertTrue(cobro.getCompleted().last() is EventoDeCobro.Aprobado)
        assertEquals(EstadoDelIntento.APROBADO, b.fila(s.id)!!.estado)
        assertEquals("un POST", 1, b.ventas)
    }

    @Test(timeout = T) fun `la LECTURA de la fila falla una vez al cerrar la vuelta con la REVERSADA`() = banco { b ->
        val s = b.venta(20)
        val cobro = salida(b, s)
        val falla = leerFallaUnaVez(b, s, CIERRE)
        avanzarHasta(b, "el cobro terminó") { cobro.isCompleted }

        assertTrue("la falla se inyectó", falla.usada)
        assertEquals(EventoDeCobro.NoSeCobro, cobro.getCompleted().last())
        val f = b.fila(s.id)!!
        assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
        assertTrue(f.reversoSalio)
        assertEquals("una vuelta", 1, b.reversos.size)
        assertEquals(1, b.ventas)
    }

    /** §4 paso 11: «si lanza, la regla de guardado». El compromiso es lo leído (sin respuesta): se repite, la vuelta sale igual. */
    @Test(timeout = T) fun `el compromiso falla una vez y el reverso sale igual`() = banco { b ->
        val s = b.venta(20)
        val cobro = salida(b, s)
        val falla = UnaVez()
        b.antesDelCommit = { if (it == COMPROMISO && falla.ahora()) throw SQLiteDatabaseLockedException("ocupada") }
        avanzarHasta(b, "el cobro terminó") { cobro.isCompleted }

        assertTrue("la falla se inyectó", falla.usada)
        assertEquals(EventoDeCobro.NoSeCobro, cobro.getCompleted().last())
        assertEquals(EstadoDelIntento.NO_SE_COBRO, b.fila(s.id)!!.estado)
        assertEquals(1, b.reversos.size)
        assertEquals(1, b.ventas)
    }

    /**
     * M6: un aprobado leído que no se puede guardar NUNCA (una validación) suelta al dueño en el acto y queda huérfano desde su
     * último estado guardado (`ENVIADO` + `PENDIENTE` ⇒ `NO_SE` + `NINGUNO`): la cajera ve «No se pudo terminar el cobro.», nunca
     * «No se cobró», sin efectivo para ese monto, y pasa a conciliación (el aviso de Blumon crea el cobro en el SERVIDOR).
     */
    @Test(timeout = T) fun `un APROBADO que nunca se puede guardar no dice No se cobro`() = banco { b ->
        val s = b.venta(0)
        b.antesDelCommit = { if (it == APROBACION) throw IllegalArgumentException("validacion") }
        val cobro = b.cobrar(s)
        b.bombearHasta("el motor se rindió") { cobro.isCompleted }
        b.bombearHasta("el dueño se soltó") { b.motor.ocupacion.value == Ocupacion.LIBRE }

        assertEquals(EventoDeCobro.PorConfirmar(s.importeCentavos), cobro.getCompleted().last())
        val f = b.fila(s.id)!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
        assertFalse(f.reversoSalio)
        assertEquals(EstadoDelReporte.NO_APLICA, f.reporte)
        assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true), textoDeLaCajera(f, trabajoVivo = false))
        assertFalse(obligaAlCierre(f))
        assertEquals(1, b.ventas)
        assertTrue(b.reversos.isEmpty())
    }

    private companion object {
        const val T = 60_000L
        const val APROBACION = "guardarAprobacion"
        const val COMPROMISO = "comprometerYReclamar"
        const val CIERRE = "cerrarVuelta"
    }
}
