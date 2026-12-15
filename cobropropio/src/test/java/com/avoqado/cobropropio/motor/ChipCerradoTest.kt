package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.LibretaDatabase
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
import java.util.UUID

/**
 * Bloque 2 · T1 (regla 10): el chip está CERRADO. Sin abrirlo a propósito, una lectura por chip no llega al banco. Corre en
 * todas las puertas hasta el final del bloque y nunca se invierte. Reloj virtual, Blumon simulado y la libreta real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ChipCerradoTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val abiertas = mutableListOf<LibretaDatabase>()

    @After fun cerrar() {
        abiertas.forEach { if (it.isOpen) it.close() }
    }

    @Test fun `ab1 con el motor por omision una Mastercard por chip con NIP verificado no sale al banco`() = runTest {
        val m = MundoDelDueno(this, File(carpeta.root, "${UUID.randomUUID()}.db")).also { abiertas += it.db }
        m.motor.recuperar()
        try {
            // La ranura sigue abierta tras leer por chip: `Leida` llega SIN_ACREDITAR.
            m.lector.lectura = { ResultadoDeLectura.Leida(LecturasDePrueba.mastercardChipVenta(it), CierreDelLector.SIN_ACREDITAR) }
            val s = m.solicitud()
            val eventos = m.cobrar(s)
            assertTrue("$eventos", eventos.last() is NoSalioAlBanco)
            assertEquals(1, m.lector.lecturas)
            assertEquals(0, m.blumon.ventas)
            assertEquals(EstadoDelIntento.NO_SALIO, m.libreta.buscar(s.id)?.estado)
        } finally {
            m.cerrar()
        }
    }
}
