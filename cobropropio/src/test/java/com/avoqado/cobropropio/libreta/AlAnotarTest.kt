package com.avoqado.cobropropio.libreta

import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.motor.DuenoDelMotorTest
import com.avoqado.cobropropio.motor.MundoDelDueno
import com.avoqado.cobropropio.motor.Ocupacion
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * DP3 (corrección #10): el gancho `alAnotar` corre DENTRO de la transacción de `anotar`, antes del INSERT. Con `false` no hay fila,
 * nada sale al banco y el motor contesta `NoSalioAlBanco`. El gancho de aquí imita al de la app: una Caja `MANAGED` necesita su
 * sesión abierta; `NO_SHIFT_SYSTEM` anota sin sesión.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AlAnotarTest {

    @get:Rule val carpeta = TemporaryFolder()

    private var sesionAbierta = false
    private val enTransaccion = mutableListOf<Boolean>()
    private lateinit var m: MundoDelDueno

    @After fun cerrar() {
        if (::m.isInitialized && m.db.isOpen) m.db.close()
    }

    private fun prueba(bloque: suspend MundoDelDueno.() -> Unit) = runTest {
        m = MundoDelDueno(this, File(carpeta.root, "libreta.db")) { f ->
            enTransaccion += m.db.inTransaction()
            f.shiftMembership != "MANAGED" || sesionAbierta
        }
        m.motor.recuperar()
        try {
            m.bloque()
        } finally {
            m.cerrar()
        }
    }

    @Test fun `NO_SHIFT_SYSTEM sin sesion anota`() = prueba {
        val s = solicitud(CajaDelFolio("NO_SHIFT_SYSTEM", null, null, null, DuenoDelMotorTest.CONTEXTO))
        assertTrue(cobrar(s).last() is Aprobado)
        assertEquals("NO_SHIFT_SYSTEM", libreta.buscar(s.id)?.shiftMembership)
        assertEquals(listOf(true), enTransaccion)
    }

    @Test fun `MANAGED con la sesion cerrada no anota`() = prueba {
        val s = solicitud(CajaDelFolio("MANAGED", "turno-local-1", "cajon-1", null, DuenoDelMotorTest.CONTEXTO))
        assertEquals(NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null), cobrar(s).last())
        assertEquals(listOf(true), enTransaccion)
        assertEquals(0, filas())
        assertEquals(0, lector.lecturas)
        assertEquals(0, blumon.ventas)
        prueba.testScheduler.runCurrent()
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
    }
}
