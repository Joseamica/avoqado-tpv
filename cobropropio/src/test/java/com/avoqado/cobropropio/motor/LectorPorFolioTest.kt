package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.CierreDelLector.ACREDITADO
import com.avoqado.cobropropio.dominio.CierreDelLector.NO_SE_ABRIO
import com.avoqado.cobropropio.dominio.CierreDelLector.SIN_ACREDITAR
import com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.PideTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.libreta.LibretaDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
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
import java.io.File
import java.util.UUID

/**
 * Task 13 (DP5, invariante 11): el lector le contesta al motor POR FOLIO. `leer` trae el cierre de su folio; si `leer` no regresó
 * (se colgó y lo cortó el reloj de lectura, o lanzó), el cierre es el que da `soltar(folio)`. El motor lo guarda en la fila de ESE
 * folio (`lectorCierre`); un folio que reservó y no llegó a leer (sin llaves en el paso 2) queda con lo que dijo su `soltar`. Reloj
 * virtual, la libreta real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LectorPorFolioTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val abiertas = mutableListOf<LibretaDatabase>()

    @After fun cerrar() {
        abiertas.forEach { if (it.isOpen) it.close() }
    }

    private fun prueba(bloque: suspend MundoDelDueno.() -> Unit) = runTest {
        val m = MundoDelDueno(this, File(carpeta.root, "${UUID.randomUUID()}.db")).also { abiertas += it.db }
        m.motor.recuperar()
        try {
            m.bloque()
        } finally {
            m.cerrar()
        }
    }

    private fun MundoDelDueno.cierreDe(s: SolicitudDeVenta): CierreDelLector? = requireNotNull(libreta.buscar(s.id)).lectorCierre

    @Test fun `leer devuelve el cierre de su folio`() = prueba {
        lector.alSoltar = { SIN_ACREDITAR } // si el motor decidiera con `soltar`, la fila diría otra cosa
        val a = solicitud()
        assertTrue(cobrar(a).last() is Aprobado)
        assertEquals(ACREDITADO, cierreDe(a))
    }

    @Test fun `soltar devuelve el cierre cuando leer no regreso`() = prueba {
        // B se corta a media lectura: el lector se cuelga, la cajera corta, y el corte cancela la espera de `leer` (el motor no le pone reloj).
        lector.lectura = { awaitCancellation() }
        lector.alSoltar = { SIN_ACREDITAR }
        val b = solicitud()
        val enCurso = prueba.async { cobrar(b) }
        prueba.advanceTimeBy(2_000)
        assertEquals(ResultadoDelCorte.CORTADO, motor.cortar(b))
        enCurso.await()
        assertEquals(SIN_ACREDITAR, cierreDe(b))
        assertEquals(EstadoDelIntento.NO_SALIO, libreta.buscar(b.id)?.estado)

        // Y si `leer` lanza: también el de `soltar`.
        motor.ocupacion.first { it == Ocupacion.LIBRE }
        lector.lectura = { throw IllegalStateException("la PAX tronó") }
        val c = solicitud()
        cobrar(c)
        assertEquals(SIN_ACREDITAR, cierreDe(c))
    }

    /** Task 16 (rutas A8, M3): el corte llega justo cuando `leer` regresa: el cierre que trajo `leer` sí se guarda. */
    @Test fun `el cierre de leer se guarda aunque el corte llegue al regresar`() = prueba {
        val b = solicitud()
        lector.lectura = { importe ->
            prueba.launch { motor.cortar(b) } // corre antes de la escritura del cierre
            ResultadoDeLectura.Leida(LecturasDePrueba.visaPlasticoVenta(importe).toque(lector.lecturas), ACREDITADO)
        }
        val eventos = prueba.async { cobrar(b) }.await()
        assertTrue("${eventos.last()}", eventos.last() is NoSalioAlBanco)
        assertEquals(ACREDITADO, cierreDe(b))
        assertEquals(EstadoDelIntento.NO_SALIO, libreta.buscar(b.id)?.estado)
        assertEquals(0, blumon.ventas)
    }

    /**
     * Task 16 (rutas A8, M1): el corte leyó cuando el folio no tenía `Registro` ni dueño, y su veto se escribe cuando ya nació y
     * anotó: el `Registro` también se corta, así que nunca pide la tarjeta.
     */
    @Test fun `el corte que leyo antes del alta corta al Registro que nacio despues`() = prueba {
        val b = solicitud()
        val anotada = CompletableDeferred<Unit>()
        val cortado = CompletableDeferred<Unit>()
        motor.antesDeVetar = { anotada.await() }
        lector.alReservar = { anotada.complete(Unit); cortado.await(); true }
        val corte = prueba.async { motor.cortar(b) }
        prueba.runCurrent() // el corte ya leyó (sin `Registro` ni dueño) y espera antes de vetar
        val enCurso = prueba.async { cobrar(b) }
        assertEquals(ResultadoDelCorte.CORTADO, corte.await())
        cortado.complete(Unit)
        val eventos = enCurso.await()
        assertTrue("${eventos.last()}", eventos.last() is NoSalioAlBanco)
        assertEquals("nunca pidió la tarjeta", 0, lector.lecturas)
        assertEquals(EstadoDelIntento.NO_SALIO, libreta.buscar(b.id)?.estado)
        assertEquals(0, blumon.ventas)
    }

    /**
     * Task 16 (rutas A8, M4): el corte llega mientras el folio se admite (dueño sin `Registro`) y su veto durable no se escribe
     * (la libreta no contestó: `SIN_CONFIRMAR`): el `Registro` nace cortado por `Dueno.Folio.cortado` y no toca el lector.
     */
    @Test fun `el corte durante la admision nace cortado aunque el veto no se escriba`() = prueba {
        val b = solicitud()
        val buscando = CompletableDeferred<Unit>()
        val sigue = CompletableDeferred<Unit>()
        motor.antesDeBuscar = { if (it == b.id) { buscando.complete(Unit); sigue.await() } }
        motor.antesDeVetar = { throw IllegalStateException("la libreta no contestó") }
        val enCurso = prueba.async { cobrar(b) }
        buscando.await()
        assertEquals(ResultadoDelCorte.SIN_CONFIRMAR, motor.cortar(b))
        sigue.complete(Unit)
        val eventos = enCurso.await()
        assertEquals(MotivoNoSalio.INTERRUMPIDO, (eventos.last() as NoSalioAlBanco).motivo)
        assertTrue("ni reservó el lector", lector.reservados.isEmpty())
        assertEquals(0, lector.lecturas)
    }

    @Test fun `cada folio recibe su propio cierre aunque otro folio lea despues`() = prueba {
        for (orden in listOf(listOf(ACREDITADO, SIN_ACREDITAR), listOf(SIN_ACREDITAR, ACREDITADO))) {
            val inicio = lector.lecturas
            lector.cierreDeLeer = { n -> orden[n - inicio - 1] }
            val a = solicitud()
            assertTrue(cobrar(a).last() is Aprobado)
            val b = solicitud()
            assertTrue(cobrar(b).last() is Aprobado)
            assertEquals("$orden", orden, listOf(cierreDe(a), cierreDe(b)))
        }
    }

    /** La ranura se mira al reservar: lo que entre mientras la terminal se conecta ya es de esta venta. La tarjeta se pide con la sesión. */
    @Test fun `el lector se reserva antes de pedir la sesion`() = prueba {
        val s = solicitud()
        val pasos = mutableListOf<String>()
        fun paso(p: String) = pasos.add(p + if (PideTarjeta in motor.intentos.getValue(s.id).historia.value) " con la tarjeta pedida" else "")
        lector.alReservar = { paso("reservar") }
        blumon.alIniciarSesion = { paso("sesion") }
        val leer = lector.lectura
        lector.lectura = { paso("leer"); leer(it) }
        assertTrue(cobrar(s).last() is Aprobado)
        assertEquals(listOf("reservar", "sesion", "leer con la tarjeta pedida"), pasos)
    }

    /** Dos cortes: el que cancela la espera, y el que cae cuando la sesión ya viene de regreso. Al siguiente se le reserva sólo si A ya se soltó. */
    @Test fun `un corte mientras espera la sesion suelta el lector`() {
        for (laSesionLlega in listOf(false, true)) prueba {
            lector.alReservar = { lector.soltados.containsAll(lector.reservados.dropLast(1)) }
            val a = solicitud()
            val sigue = CompletableDeferred<Unit>()
            blumon.alIniciarSesion = {
                if (blumon.inits == 1) { if (laSesionLlega) withContext(NonCancellable) { sigue.await() } else sigue.await() }
            }
            val enCurso = prueba.async { cobrar(a) }
            prueba.runCurrent()
            assertEquals("ya reservó", listOf(a.id), lector.reservados)
            assertEquals(ResultadoDelCorte.CORTADO, motor.cortar(a))
            sigue.complete(Unit)
            val eventos = enCurso.await()
            assertEquals(NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null), eventos.last())
            assertFalse("$eventos", PideTarjeta in eventos)
            motor.ocupacion.first { it == Ocupacion.LIBRE }
            assertEquals(MotivoNoSalio.INTERRUMPIDO, libreta.buscar(a.id)?.motivoNoSalio)
            assertEquals("nunca leyó", 0, lector.lecturas)
            assertTrue(cobrar(solicitud()).last() is Aprobado)
        }
    }

    /** El cierre lo contesta `soltar`: en la segunda vuelta dice otra cosa, y la fila la repite. */
    @Test fun `SIN_LLAVES con el lector ya reservado lo suelta y guarda su cierre`() {
        for (cierre in listOf(NO_SE_ABRIO, SIN_ACREDITAR)) prueba {
            blumon.sinSesion = true
            lector.alSoltar = { cierre }
            val s = solicitud()
            assertEquals(NoSalioAlBanco(MotivoNoSalio.SIN_LLAVES, null), cobrar(s).last())
            assertEquals(listOf(s.id), lector.reservados)
            assertTrue("lo soltó", s.id in lector.soltados)
            assertEquals(0, lector.lecturas)
            val f = requireNotNull(libreta.buscar(s.id))
            assertEquals(EstadoDelIntento.NO_SALIO, f.estado)
            assertEquals(cierre, f.lectorCierre)
        }
    }

    @Test fun `una lectura cerrada sin acreditar guarda SIN_ACREDITAR y el siguiente folio espera su cerrarPendiente`() = prueba {
        // El lector de mentira retiene al siguiente folio en su reserva hasta que el cierre pendiente se acredita.
        val cerrarPendiente = CompletableDeferred<Unit>()
        lector.cierreDeLeer = { n -> if (n == 1) SIN_ACREDITAR else ACREDITADO }
        lector.alReservar = { if (lector.lecturas >= 1) cerrarPendiente.await(); true }
        val a = solicitud()
        assertTrue(cobrar(a).last() is Aprobado)
        assertEquals(SIN_ACREDITAR, cierreDe(a))

        val b = solicitud()
        val enCurso = prueba.async { cobrar(b) }
        prueba.advanceTimeBy(10_000)
        prueba.runCurrent()
        assertEquals("B no lee mientras el cierre de A sigue pendiente", 1, lector.lecturas)
        assertEquals(EstadoDelIntento.ANOTADO, libreta.buscar(b.id)?.estado)
        cerrarPendiente.complete(Unit)
        assertTrue(enCurso.await().last() is Aprobado)
        assertEquals(listOf(SIN_ACREDITAR, ACREDITADO), listOf(cierreDe(a), cierreDe(b)))
    }
}
