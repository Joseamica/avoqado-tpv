package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.Lectura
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
 * Bloque 2 · T1: el chip está CERRADO. Sin abrirlo a propósito, una lectura por chip no llega al banco. Corre en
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

    @Test fun `ab1 con el motor por omision ninguna de las tres marcas por chip con NIP verificado sale al banco`() {
        for (tarjeta in listOf(LecturasDePrueba::mastercardChipVenta, LecturasDePrueba::visaChipVenta, LecturasDePrueba::amexChipVenta))
            noSaleAlBanco(tarjeta)
    }

    private fun noSaleAlBanco(tarjeta: (Long) -> Lectura) = runTest {
        val m = MundoDelDueno(this, File(carpeta.root, "${UUID.randomUUID()}.db")).also { abiertas += it.db }
        m.motor.recuperar()
        try {
            // La ranura sigue abierta tras leer por chip: `Leida` llega SIN_ACREDITAR.
            m.lector.lectura = { ResultadoDeLectura.Leida(tarjeta(it), CierreDelLector.SIN_ACREDITAR) }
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

    /** La pareja de `ab1` con la Mastercard: la MISMA lectura y el mismo importe; lo único que cambia es el parámetro. Visa y Amex: `a31`. */
    @Test fun `ab1b con chipAbierto la misma lectura sale una vez con entryMode chip y authentication pin`() = runTest {
        val m = MundoDelDueno(this, File(carpeta.root, "${UUID.randomUUID()}.db"), chipAbierto = true).also { abiertas += it.db }
        m.motor.recuperar()
        try {
            m.lector.lectura = { ResultadoDeLectura.Leida(LecturasDePrueba.mastercardChipVenta(it), CierreDelLector.SIN_ACREDITAR) }
            val eventos = m.cobrar(m.solicitud())
            assertTrue("${eventos.last()}", eventos.last() is Aprobado)
            assertEquals(1, m.blumon.ventas)
            val cuerpo = m.blumon.cuerpos.single()
            assertTrue("entryMode", "\"entryMode\":\"chip\"" in cuerpo)
            assertTrue("authentication", "\"authentication\":\"pin\"" in cuerpo)
        } finally {
            m.cerrar()
        }
    }
}
