package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Las reglas que bajan con el catálogo (hz:2eb4740a:D13): una ilegible se salta y no tumba a las demás. */
class ReglaAutomaticaTest {

    private fun leer(json: String) = leerReglas(JsonParser.parseString(json))

    private val completa = """{"id":"r1","name":"Panes","value":12.5,"priority":2,"scope":"CATEGORY","productIds":["p1"],
        "categoryIds":["c1"],"validFrom":"2026-10-01T00:00:00.000Z","validUntil":"2026-10-31T00:00:00.000Z","daysOfWeek":[1,5],
        "timeFrom":"16:00","timeUntil":"18:00","firma":"f1","campoNuevo":true}"""
    private val minima = """{"id":"r2","name":"Cafés","value":10,"scope":"ITEM","validFrom":null,"timeFrom":null,"firma":"f2"}"""

    @Test
    fun `lee cada campo y pone los de fabrica a los que no vienen`() {
        assertEquals(
            listOf(
                ReglaAutomatica(
                    "r1", "Panes", 12.5, 2, "CATEGORY", listOf("p1"), listOf("c1"), "2026-10-01T00:00:00.000Z",
                    "2026-10-31T00:00:00.000Z", listOf(1, 5), "16:00", "18:00", "f1",
                ),
                ReglaAutomatica(id = "r2", name = "Cafés", value = 10.0, scope = "ITEM", firma = "f2"),
            ),
            leer("[$completa,$minima]"),
        )
    }

    @Test
    fun `una regla ilegible o incompleta se salta`() {
        // Sin cada uno de los obligatorios, y con uno en null.
        val incompletas = listOf("id", "name", "value", "scope", "firma").flatMap { falta ->
            val base = JsonParser.parseString(minima).asJsonObject
            listOf(
                base.deepCopy().apply { remove(falta) }.toString(),
                """{${base.entrySet().joinToString(",") { "\"${it.key}\":${if (it.key == falta) "null" else it.value.toString()}" }}}""",
            )
        }
        // De otro tipo. Una lista mal formada nunca se vuelve «vacía», que significa «todos los productos».
        val deOtroTipo = listOf(
            """{"id":"r3","name":"x","value":"mucho","scope":"ITEM","firma":"f3"}""",
            """{"id":"r3","name":"x","value":10,"scope":"ITEM","firma":"f3","productIds":"p1"}""",
            """{"id":"r3","name":"x","value":10,"scope":"ITEM","firma":"f3","productIds":null}""",
            """{"id":"r3","name":"x","value":10,"scope":"ITEM","firma":"f3","categoryIds":[null]}""",
            """{"id":"r3","name":"x","value":10,"scope":"ITEM","firma":"f3","daysOfWeek":["lunes"]}""",
            "null", "7", "\"regla\"", "[]",
        )

        val leidas = leer("[${(incompletas + minima + deOtroTipo).joinToString(",")}]")

        assertEquals(listOf("r2"), leidas?.map { it.id })
    }

    @Test
    fun `lo que no es una lista cuenta como que no vino`() {
        assertNull(leerReglas(null))
        assertNull(leer("null"))
        assertNull(leer("""{"r1":true}"""))
        assertEquals(emptyList<ReglaAutomatica>(), leer("[]"))
    }
}
