package com.avoqado.cobropropio.admision

import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.ResultadoKernel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Bloque 2 · T2: lo que dice la tarjeta del NIP (9F34 + 95) y su marca por AID (84), con valores inventados: ningún dato de
 * una tarjeta. El veredicto es el mismo que ya medía el laboratorio; aquí vive en el dominio del motor.
 */
class NipDelChipTest {

    private fun bytes(hex: String): ByteArray = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun lectura(tags: Map<Int, String>) =
        Lectura(Marca.VISA, Entrada.CHIP, ResultadoKernel.PIDE_BANCO, 0, Cvm.PIN, tags)

    @Test fun `p4a el NIP correcto medido da VERIFICADO metodo 04 resultado 02`() {
        assertEquals(VeredictoDelNip.VERIFICADO, veredictoDelNip(bytes("440302"), bytes("0000000000")))
        assertEquals(0x04, metodoDelNip(bytes("440302")))
        val l = lectura(mapOf(0x9F34 to "440302", 0x95 to "0000000000"))
        assertEquals(VeredictoDelNip.VERIFICADO, l.nipDelChip())
        assertEquals(0x04, l.metodoDelNip())
        assertEquals(0x02, l.resultadoDelNip())
    }

    @Test fun `p4b Enter vacio medido da NO_TECLEADO`() {
        assertEquals(VeredictoDelNip.NO_TECLEADO, veredictoDelNip(bytes("1E0300"), bytes("0000080000")))
        assertEquals(0x1E, metodoDelNip(bytes("1E0300")))
        val l = lectura(mapOf(0x9F34 to "1E0300", 0x95 to "0000080000"))
        assertEquals(VeredictoDelNip.NO_TECLEADO, l.nipDelChip())
        assertEquals(0x1E, l.metodoDelNip())
        assertEquals(0x00, l.resultadoDelNip())
    }

    @Test fun `p4c marca por AID de las tres marcas y un AID desconocido`() {
        assertEquals(Marca.MASTERCARD, marcaPorAid(bytes("A0000000041010")))
        assertEquals(Marca.MASTERCARD, marcaPorAid(bytes("A0000000043060"))) // por prefijo: cualquier producto de la marca
        assertEquals(Marca.VISA, marcaPorAid(bytes("A0000000031010")))
        assertEquals(Marca.VISA, marcaPorAid(bytes("A000000003")))
        assertEquals(Marca.AMEX, marcaPorAid(bytes("A00000002501")))
        assertEquals(Marca.AMEX, marcaPorAid(bytes("A000000025010801")))
        assertNull("el prefijo de Amex lleva el 01", marcaPorAid(bytes("A000000025")))
        assertNull("otra red", marcaPorAid(bytes("A0000000651010")))
        assertNull("sin AID", marcaPorAid(null))
        assertNull("AID vacío", marcaPorAid(ByteArray(0)))
    }

    @Test fun `p4d la Lectura saca metodo, resultado, veredicto y marca de su 84`() {
        val l = lectura(mapOf(0x84 to "A0000000041010", 0x9F34 to "440302", 0x95 to "0000000000"))
        assertEquals(VeredictoDelNip.VERIFICADO, l.nipDelChip())
        assertEquals(0x04, l.metodoDelNip())
        assertEquals(0x02, l.resultadoDelNip())
        assertEquals(Marca.MASTERCARD, l.marcaPorAid())
    }

    @Test fun `p4e una Lectura con 4F y sin 84 no tiene marca por AID`() {
        val l = lectura(mapOf(0x4F to "A0000000031010", 0x9F34 to "440302", 0x95 to "0000000000"))
        assertNull(l.marcaPorAid())
    }

    @Test fun `una Lectura sin 9F34 ni 95, o con ellos mal formados, no sabe del NIP`() {
        for (tags in listOf(emptyMap<Int, String>(), mapOf(0x9F34 to "44030", 0x95 to "ZZ00000000"), mapOf(0x9F34 to "4403", 0x95 to "0000000000"))) {
            val l = lectura(tags)
            assertEquals(VeredictoDelNip.DESCONOCIDO, l.nipDelChip())
            assertNull(l.resultadoDelNip())
        }
        assertNull(lectura(emptyMap()).metodoDelNip())
        assertNull(metodoDelNip(bytes("4403")))
        assertNull(metodoDelNip(null))
    }
}
