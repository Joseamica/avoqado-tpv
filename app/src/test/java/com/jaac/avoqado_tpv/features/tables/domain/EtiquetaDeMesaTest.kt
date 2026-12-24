package com.jaac.avoqado_tpv.features.tables.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class EtiquetaDeMesaTest {
    @Test
    fun `un numero o un codigo lleva Mesa`() {
        assertEquals("Mesa 5", etiquetaDeMesa("5"))
        assertEquals("Mesa A1", etiquetaDeMesa("A1"))
        assertEquals("Mesa 12B", etiquetaDeMesa(" 12B "))
    }

    @Test
    fun `un nombre propio va tal cual (D4)`() {
        assertEquals("Bar 1", etiquetaDeMesa("Bar 1"))
        assertEquals("Terraza 3", etiquetaDeMesa("Terraza 3"))
        assertEquals("Mesada 2", etiquetaDeMesa("Mesada 2"))
    }

    @Test
    fun `nunca Mesa Mesa 1`() {
        assertEquals("Mesa 1", etiquetaDeMesa("Mesa 1"))
        assertEquals("Mesa 3", etiquetaDeMesa("mesa-3"))
        assertEquals("Mesa 2", etiquetaDeMesa("Table 2"))
        assertEquals("Mesa", etiquetaDeMesa("Mesa"))
    }

    @Test
    fun `con varias cuentas la primera es la mesa y las demas dicen su lugar (D5)`() {
        assertEquals(listOf("Mesa 4", "Mesa 4 - 2", "Mesa 4 - 3"), (1..3).map { etiquetaDeCuenta("4", it) })
        assertEquals("Bar 1 - 2", etiquetaDeCuenta("Bar 1", 2))
    }

    /** hz:9a3fa1e1:D4: en la lista salían M1, M13, M3… */
    @Test
    fun `las mesas van en el orden en que se cuentan (D4)`() {
        assertEquals(
            listOf("1", "2", "10", "Bar 2", "Bar 10", "M1", "m2", "M3", "M13"),
            listOf("M13", "Bar 10", "10", "M3", "2", "M1", "Bar 2", "m2", "1").sortedWith(ordenDeMesas),
        )
    }
}
