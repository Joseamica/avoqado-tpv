package com.jaac.avoqado_tpv.core.printer

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** hz:41d22374:D2: los bloques «Texto» del Diseño del ticket que la terminal imprime al pie. */
class TextosDelPieTest {

    private fun layout(json: String) = JsonParser.parseString(json)

    @Test
    fun `sin diseno en la respuesta no se sabe nada y se conserva lo guardado`() {
        assertNull(TextosDelPie.deLaRespuesta(null))
        assertNull(TextosDelPie.deLaRespuesta(layout("null")))
        assertNull(TextosDelPie.deLaRespuesta(layout("\"roto\"")))
        assertNull(TextosDelPie.deLaRespuesta(layout("""{"schemaVersion":1}""")))
        assertNull(TextosDelPie.deLaRespuesta(layout("""{"blocks":"no es lista"}""")))
    }

    @Test
    fun `solo los bloques de texto, en su orden y con su alineacion`() {
        val textos = TextosDelPie.deLaRespuesta(layout("""
            {"schemaVersion":1,"revision":3,"blocks":[
              {"type":"businessName","align":"center"},
              {"type":"text","lines":["Gracias por tu compra","Conserva tu ticket para cambios"],"align":"center","emphasis":"normal"},
              {"type":"qr","caption":"Escanea"},
              {"type":"text","lines":["Cambios por talla: 15 dias"],"align":"left"},
              {"type":"text","lines":["Sin alinear"]}
            ]}
        """))

        assertEquals(
            listOf(
                TextoDelPie(listOf("Gracias por tu compra", "Conserva tu ticket para cambios"), Alineacion.CENTRO),
                TextoDelPie(listOf("Cambios por talla: 15 dias"), Alineacion.IZQUIERDA),
                TextoDelPie(listOf("Sin alinear"), Alineacion.CENTRO),
            ),
            textos,
        )
    }

    @Test
    fun `un diseno sin bloques de texto es una lista vacia, no un no se`() {
        assertEquals(emptyList<TextoDelPie>(), TextosDelPie.deLaRespuesta(layout("""{"blocks":[{"type":"qr"}]}""")))
    }

    @Test
    fun `un bloque mal formado se salta sin tumbar a los demas`() {
        val textos = TextosDelPie.deLaRespuesta(layout("""
            {"blocks":[
              "no es objeto",
              {"type":"text","lines":"no es lista"},
              {"type":"text","lines":[123, {"a":1}, "Vale"],"align":"derecha-inventada"},
              {"type":"text","lines":[]},
              {"type":"text","lines":["Ok"],"align":"right"}
            ]}
        """))

        assertEquals(
            listOf(TextoDelPie(listOf("Vale"), Alineacion.CENTRO), TextoDelPie(listOf("Ok"), Alineacion.DERECHA)),
            textos,
        )
    }

    @Test
    fun `nunca mas de 8 bloques de 6 renglones de 48 letras, los topes del SERVIDOR`() {
        val renglon = "x".repeat(60)
        val bloque = """{"type":"text","lines":[${List(9) { "\"$renglon\"" }.joinToString(",")}]}"""
        val textos = TextosDelPie.deLaRespuesta(layout("""{"blocks":[${List(10) { bloque }.joinToString(",")}]}"""))!!

        assertEquals(8, textos.size)
        textos.forEach { t ->
            assertEquals(6, t.renglones.size)
            t.renglones.forEach { assertEquals(48, it.length) }
        }
    }

    @Test
    fun `nunca bajo el diseno sale Gracias por su compra como hoy`() {
        assertEquals(listOf("Gracias por su compra" to Alineacion.CENTRO), TextosDelPie.renglones(null))
    }

    @Test
    fun `el negocio quito todos sus textos y no sale nada`() {
        assertEquals(emptyList<Pair<String, Alineacion>>(), TextosDelPie.renglones(emptyList()))
    }

    @Test
    fun `un renglon largo se parte por palabras a 32 letras, como el interprete del SERVIDOR`() {
        val texto = TextoDelPie(listOf("Cambios por talla o gusto dentro de 15 dias con tu ticket"), Alineacion.CENTRO)

        assertEquals(
            listOf("Cambios por talla o gusto dentro" to Alineacion.CENTRO, "de 15 dias con tu ticket" to Alineacion.CENTRO),
            TextosDelPie.renglones(listOf(texto)),
        )
    }

    @Test
    fun `una palabra de mas de 32 letras se corta a pedazos`() {
        val texto = TextoDelPie(listOf("www.mitienda.com.mx/politica-de-cambios ok"), Alineacion.IZQUIERDA)

        assertEquals(
            listOf("www.mitienda.com.mx/politica-de-", "cambios ok").map { it to Alineacion.IZQUIERDA },
            TextosDelPie.renglones(listOf(texto)),
        )
    }

    @Test
    fun `un renglon vacio se respeta como renglon en blanco`() {
        val texto = TextoDelPie(listOf("Arriba", "", "Abajo"), Alineacion.CENTRO)

        assertEquals(listOf("Arriba", "", "Abajo").map { it to Alineacion.CENTRO }, TextosDelPie.renglones(listOf(texto)))
    }

    @Test
    fun `los caracteres de control se borran y lo que la impresora no tiene sale como signo de interrogacion`() {
        val texto = TextoDelPie(listOf("Hola\u001B@ mundo​", "Días ñandú 😀"), Alineacion.CENTRO)

        assertEquals(
            listOf("Hola@ mundo", "Días ñandú ?").map { it to Alineacion.CENTRO },
            TextosDelPie.renglones(listOf(texto)),
        )
    }

    @Test
    fun `la PAX lo acomoda con espacios a 32 columnas`() {
        assertEquals("     Gracias por su compra", TextosDelPie.acomodar("Gracias por su compra", Alineacion.CENTRO))
        assertEquals("Izquierda", TextosDelPie.acomodar("Izquierda", Alineacion.IZQUIERDA))
        assertEquals(" ".repeat(25) + "Derecha", TextosDelPie.acomodar("Derecha", Alineacion.DERECHA))
    }
}
