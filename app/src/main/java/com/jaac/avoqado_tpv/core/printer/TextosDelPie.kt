package com.jaac.avoqado_tpv.core.printer

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.text.Normalizer

enum class Alineacion { IZQUIERDA, CENTRO, DERECHA }

/** Un bloque «Texto» del Diseño del ticket (hz:41d22374:D2): sus renglones, como los escribió el dueño, y su alineación. */
data class TextoDelPie(val renglones: List<String>, val alineacion: Alineacion)

/**
 * hz:41d22374:D2 (founder, 8-dic, opción B): de todo el Diseño del ticket, la terminal sólo imprime los bloques «Texto»
 * (p. ej. la política de cambios), al pie y en lugar de su «Gracias por su compra» fijo: TODAS las plantillas del
 * SERVIDOR ya traen ahí su propio «Gracias…» (`templates.ts`), así que agregarlos lo imprimiría dos veces. El resto del
 * diseño (orden, logo, negritas y letra doble del texto) llega con el diseñador completo (hz:41d22374:D1).
 *
 * Copia las reglas del intérprete de referencia del SERVIDOR para que la terminal parta igual que el POS:
 * `sanitizeText.ts forceReceiptText` y `columns.ts wrap`. Puro: se prueba en `TextosDelPieTest`.
 */
object TextosDelPie {
    /** Lo que imprimía la terminal antes de saber del diseño, y lo que imprime si nunca lo ha bajado. */
    const val GRACIAS = "Gracias por tu compra"

    /** Letras por renglón del ticket de la terminal (el `LINE_WIDTH` de la PAX). */
    const val ANCHO = 32

    /**
     * En la Nexgo la letra es de ancho variable (`Typeface.DEFAULT` del SDK de AngelPay): 32 mayúsculas no caben y el papel
     * las partiría otra vez a media palabra (32 «=» ya no caben, `TicketDictado`). Medido en la N86: ver CHANGELOG de D2.
     */
    const val ANCHO_NEXGO = 28

    // Los topes del SERVIDOR (`schema.ts`): un dato roto nunca imprime un rollo entero.
    private const val MAX_BLOQUES = 8
    private const val MAX_RENGLONES = 6
    private const val MAX_LETRAS = 48

    private val INVISIBLES = Regex("[\\u0000-\\u001F\\u007F-\\u009F\\u202A-\\u202E\\u2066-\\u2069\\u200B-\\u200D\\u2060\\uFEFF]")
    private val FUERA_DE_LATIN1 = Regex("[^ -~\\u00A0-\\u00FF]")

    /**
     * Los textos del `receiptLayout` que manda el SERVIDOR. null = la respuesta no lo trae o no se entiende: se conserva lo
     * guardado. Una lista (aun vacía) = lo que el negocio tiene hoy. Un bloque mal formado se salta; nunca lanza.
     */
    fun deLaRespuesta(layout: JsonElement?): List<TextoDelPie>? {
        val bloques = (layout as? JsonObject)?.get("blocks") as? JsonArray ?: return null
        return bloques.mapNotNull { bloque ->
            val b = bloque as? JsonObject ?: return@mapNotNull null
            if (b.texto("type") != "text") return@mapNotNull null
            val renglones = (b.get("lines") as? JsonArray)
                ?.mapNotNull { r -> r.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.take(MAX_LETRAS) }
                ?.take(MAX_RENGLONES)
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val alineacion = when (b.texto("align")) {
                "left" -> Alineacion.IZQUIERDA
                "right" -> Alineacion.DERECHA
                else -> Alineacion.CENTRO
            }
            TextoDelPie(renglones, alineacion)
        }.take(MAX_BLOQUES)
    }

    /** Lo que se escribe al guardar: la misma forma del SERVIDOR, para leerlo otra vez con [deLaRespuesta]. */
    fun comoLayout(textos: List<TextoDelPie>): JsonObject = JsonObject().apply {
        add("blocks", JsonArray().apply {
            textos.forEach { t ->
                add(JsonObject().apply {
                    addProperty("type", "text")
                    add("lines", JsonArray().apply { t.renglones.forEach(::add) })
                    addProperty("align", when (t.alineacion) {
                        Alineacion.IZQUIERDA -> "left"
                        Alineacion.CENTRO -> "center"
                        Alineacion.DERECHA -> "right"
                    })
                })
            }
        })
    }

    /** Los renglones que se imprimen, ya saneados y partidos a [ancho]. [textos] null = nunca bajó el diseño: «Gracias». */
    fun renglones(textos: List<TextoDelPie>?, ancho: Int = ANCHO): List<Pair<String, Alineacion>> =
        textos?.flatMap { t -> t.renglones.flatMap { partir(sanear(it), ancho) }.map { it to t.alineacion } }
            ?: listOf(GRACIAS to Alineacion.CENTRO)

    /** Un texto suelto (p. ej. el régimen fiscal, hz:41d22374:D3), saneado y partido por palabras a [ancho]. */
    fun partirPorPalabras(texto: String, ancho: Int): List<String> = partir(sanear(texto), ancho)

    /**
     * El nombre o la nota de un producto, por palabras y con SUS letras: aquí «—» no se vuelve «?», porque siempre se han impreso como los
     * escribió el negocio. Respeta los saltos de línea: el POS manda cada pieza de un paquete en su renglón. Nunca da un renglón vacío:
     * el SDK de la Nexgo lo rechaza y no imprime nada del ticket.
     */
    fun partirComoVino(texto: String, ancho: Int): List<String> =
        texto.lines().filter { it.isNotBlank() }.flatMap { partir(it, ancho) }.ifEmpty { listOf(" ") }

    /** Para la PAX, que alinea con espacios en letra de ancho fijo. */
    fun acomodar(renglon: String, alineacion: Alineacion, ancho: Int = ANCHO): String = when (alineacion) {
        Alineacion.IZQUIERDA -> renglon
        Alineacion.CENTRO -> " ".repeat(((ancho - renglon.length) / 2).coerceAtLeast(0)) + renglon
        Alineacion.DERECHA -> " ".repeat((ancho - renglon.length).coerceAtLeast(0)) + renglon
    }

    /** `forceReceiptText`: controles, bidi y ancho cero se borran; lo que no es Latin-1 sale como «?». */
    private fun sanear(texto: String): String =
        Normalizer.normalize(texto, Normalizer.Form.NFC).replace(INVISIBLES, "").replace(FUERA_DE_LATIN1, "?")

    /** `wrap` del SERVIDOR: por palabras; una palabra más larga que el renglón se corta a pedazos. */
    private fun partir(texto: String, ancho: Int): List<String> {
        val palabras = texto.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (palabras.isEmpty()) return listOf("")
        val renglones = mutableListOf<String>()
        var actual = ""
        for (palabra in palabras) {
            var resto = palabra
            while (resto.length > ancho) {
                if (actual.isNotEmpty()) { renglones += actual; actual = "" }
                val corte = if (resto[ancho - 1].isHighSurrogate()) ancho - 1 else ancho // un emoji son dos: no se parte a la mitad
                renglones += resto.take(corte)
                resto = resto.drop(corte)
            }
            actual = when {
                actual.isEmpty() -> resto
                actual.length + 1 + resto.length <= ancho -> "$actual $resto"
                else -> { renglones += actual; resto }
            }
        }
        if (actual.isNotEmpty()) renglones += actual
        return renglones
    }

    private fun JsonObject.texto(llave: String): String? =
        get(llave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
}
