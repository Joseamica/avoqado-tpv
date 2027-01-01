package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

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
                    "r1", "Panes", 12.5, null, 2, "CATEGORY", listOf("p1"), listOf("c1"), "2026-10-01T00:00:00.000Z",
                    "2026-10-31T00:00:00.000Z", listOf(1, 5), "16:00", "18:00", "f1",
                ),
                ReglaAutomatica(id = "r2", name = "Cafés", value = 10.0, scope = "ITEM", firma = "f2"),
            ),
            leer("[$completa,$minima]"),
        )
    }

    private fun deGrupo(id: String, campos: String) = """{"id":"$id","name":"Empleados","priority":9,"scope":"ITEM","firma":"f"$campos}"""

    /** hz:2eb4740a:D14: como baja una de un grupo de clientes. Sin nadie de ese grupo en la venta no se le pone a cualquiera. */
    @Test
    fun `la de un grupo de clientes se lee, en porciento o en pesos, y sin ese grupo no se aplica`() {
        val treinta = deGrupo("g30", ""","customerGroupId":"g1","porcentaje":30,"requiere":["GRUPO"]""")
        val diez = deGrupo("g10", ""","customerGroupId":"g2","montoCents":1000,"value":null,"requiere":["GRUPO"]""")
        val reglas = leer("[$treinta,$minima,$diez]")!!

        val base = ReglaAutomatica(id = "g30", name = "Empleados", value = null, priority = 9, scope = "ITEM", firma = "f")
        assertEquals(base.copy(customerGroupId = "g1", porcentaje = 30.0), reglas[0])
        assertEquals(base.copy(id = "g10", customerGroupId = "g2", montoCents = 1000), reglas[2])
        assertEquals(listOf(30.0, 10.0, null), reglas.map { it.porCiento })

        fun toca(grupo: String?) = AutomaticosDeCaja.elegir(reglas, "p1", null, 5000, Instant.EPOCH, ZoneOffset.UTC, grupo)?.id
        assertEquals(listOf("r2", "g30", "g10", "r2"), listOf(null, "g1", "g2", "g3").map { toca(it) })
    }

    /** Leída a medias se le pondría a cualquiera, o con la rebaja que no es: precio completo. */
    @Test
    fun `la de un grupo va completa o se salta`() {
        val requiere = ""","requiere":["GRUPO"]"""
        val grupo = ""","customerGroupId":"g1""""
        val seSaltan = listOf(
            """$grupo,"porcentaje":30""", """$grupo,"porcentaje":30,"requiere":[]""", ""","porcentaje":30$requiere""",
            """$grupo,"porcentaje":30,"requiere":["GRUPO","MINIMO"]""", """$grupo,"porcentaje":30,"requiere":["MINIMO"]""",
            """$grupo,"porcentaje":30,"requiere":"GRUPO"""", """$grupo,"value":30$requiere""", """$grupo,"value":30,"porcentaje":30$requiere""",
            """$grupo,"value":30,"montoCents":1000$requiere""", """$grupo,"porcentaje":30,"montoCents":1000$requiere""", "$grupo$requiere",
            """$grupo,"montoCents":0$requiere""", """$grupo,"porcentaje":"mucho"$requiere""", ""","value":10$requiere""",
            ""","porcentaje":30""", ""","value":10,"porcentaje":30""",
        ).map { deGrupo("mal", it) }

        assertEquals(listOf("r2"), leer((seSaltan + minima).joinToString(",", "[", "]"))?.map { it.id })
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
    fun `el aviso de una regla que se salta dice cual es, y una sin id no lo tumba`() {
        val avisos = mutableListOf<String>()
        val arbol = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { avisos += message }
        }
        Timber.plant(arbol)
        try {
            leer("""[{"id":"r-cortes","name":"Cortes","montoCents":-1,"scope":"ITEM","firma":"f"},{"montoCents":1000},7,null]""")
        } finally {
            Timber.uproot(arbol)
        }
        assertEquals(4, avisos.size)
        assertEquals(true, "r-cortes" in avisos.first())
    }

    /** Cada una llegaría con dos rebajas, con ninguna o con una condición que esta versión no revisa: precio completo. */
    @Test
    fun `una regla lleva porcentaje o monto, uno solo, y ninguna condicion que esta version no conozca`() {
        fun con(campos: String) = """{"id":"r3","name":"Cortes","scope":"ITEM","firma":"f3"$campos}"""
        val seSaltan = listOf(
            con(""), con(""","value":10,"montoCents":1000"""), con(""","value":null,"montoCents":null"""),
            con(""","montoCents":0"""), con(""","montoCents":-1"""), con(""","montoCents":10.5"""), con(""","montoCents":"diez""""),
            con(""","montoCents":4294968296"""), // 2^32 + 1000: recortado a 32 bits serían $10
            con(""","montoCents":1000,"requiere":["MINIMO"]"""), con(""","value":10,"requiere":["MINIMO"]"""),
            con(""","montoCents":1000,"requiere":"MINIMO""""),
        )
        assertEquals(listOf("r2"), leer((seSaltan + minima).joinToString(",", "[", "]"))?.map { it.id })

        val entran = listOf("", ""","requiere":[]""", ""","requiere":null""", ""","value":null""").map { con(""","montoCents":1000$it""") }
        val monto = ReglaAutomatica(id = "r3", name = "Cortes", value = null, montoCents = 1000, scope = "ITEM", firma = "f3")
        assertEquals(List(4) { monto }, leer(entran.joinToString(",", "[", "]")))
        assertEquals(10.0, leer("[${con(""","value":10,"montoCents":null,"requiere":null""")}]")!!.single().value)
    }

    @Test
    fun `COMPAT un monto se lee y se pone, toda la cuenta se lee y no se pone, y la de siempre entra`() {
        val monto = """{"id":"m","name":"Diez pesos menos","montoCents":1000,"priority":9,"scope":"ITEM","productIds":["cr"],"categoryIds":[],"validFrom":null,"validUntil":null,"daysOfWeek":[],"timeFrom":null,"timeUntil":null,"requiere":[],"firma":"m"}"""
        val cuenta = """{"id":"c","name":"10 % en todo","value":10,"priority":8,"scope":"ORDER","productIds":[],"categoryIds":[],"validFrom":null,"validUntil":null,"daysOfWeek":[],"timeFrom":null,"timeUntil":null,"firma":"c"}"""
        val siempre = """{"id":"s","name":"20 % en pan","value":20,"priority":0,"scope":"ITEM","productIds":["pa","cr"],"categoryIds":[],"validFrom":null,"validUntil":null,"daysOfWeek":[],"timeFrom":null,"timeUntil":null,"firma":"s"}"""
        val reglas = leer("[$monto,$cuenta,$siempre]")!!

        assertEquals(listOf("m", "c", "s"), reglas.map { it.id })
        fun toca(producto: String) = AutomaticosDeCaja.elegir(
            reglas, producto, "cat", 5000, Instant.parse("2026-12-28T18:00:00.000Z"), ZoneId.of("America/Mexico_City"), null,
        )?.id
        assertEquals("m", toca("cr"))
        assertEquals("s", toca("pa"))
        assertNull(toca("otro"))
    }

    @Test
    fun `lo que no es una lista cuenta como que no vino`() {
        assertNull(leerReglas(null))
        assertNull(leer("null"))
        assertNull(leer("""{"r1":true}"""))
        assertEquals(emptyList<ReglaAutomatica>(), leer("[]"))
    }
}
