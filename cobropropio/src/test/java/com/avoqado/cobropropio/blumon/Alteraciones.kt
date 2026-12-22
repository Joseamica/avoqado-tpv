package com.avoqado.cobropropio.blumon

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * El «no» del BANCO a una venta (hz:2de177a6:D3): los nombres y las formas son los medidos el 22-dic; los valores son inventados. Con
 * [simulacion], el del sandbox; sin ella, el de producción. [emv] va crudo, como en el JSON; `null` = no viene. [folio]: el de este cobro.
 */
internal fun noDelBanco(
    codigo: String,
    simulacion: Boolean = false,
    http: Int = 200,
    leyenda: String = CatalogoDeRechazos.BLUMON.leyenda(codigo).orEmpty(),
    emv: String? = if (simulacion) null else codigo.toByteArray().joinToString("", "\"", "\"") { "%02X".format(it) },
    folio: String = "0f8fad5bd9cb469fa165b0867728950e",
): String =
    """{"status":false,"requestId":"a1234567-1a23-1a23-1a23-12a1a1a12a12","id":"12345678","date":"2026-12-22","time":"00:05:56",""" +
        """"error":{"httpStatusCode":$http,"code":"$codigo","description":"$leyenda","membership":"1234567",""" +
        """"binInformation":{"bin":"555555","bank":"BANCO DE PRUEBAS","product":"PRODUCTO PRUEBA","type":"DEBITO","brand":"MARCA"},""" +
        emv?.let { """"emvResponseCode":$it,""" }.orEmpty() +
        """"batch":"$folio","reference":"612345678901","simulation":$simulacion}}"""

/**
 * Todas las copias de un sobre medido con UN dato quitado, cambiado o de más, en cualquier nivel: `qué se alteró` a `cuerpo`. Una
 * «Rechazada» no manda reverso, así que con cualquiera de ellas la regla tiene que seguir en duda.
 */
internal class Alteraciones(private val medido: String) {

    /** Lo que se pone en lugar de cada dato, o de más: vacíos, otros tipos, listas, objetos y lo que se lee como un éxito. */
    private val ajenos: List<JsonElement> = listOf(
        "null", "true", "false", "0", "1", "\"\"", "\" \"", "\"APROBADA\"", "\" Aprobada \"", "\"REVERSADA\"", "\"00\"", "\"10\"", "\"51\"", "\"N0\"", "\"TX_002\"",
        "{}", "[]", "[null]", "[{}]", "[\"APROBADA\"]", "{\"description\":\"APROBADA\"}", "{\"authorization\":\"ABC123\"}",
        // El error corto, sin el folio de este cobro (Codex r1 de hz:2de177a6:D3).
        "{\"code\":\"54\"}", "{\"httpStatusCode\":409,\"code\":\"51\",\"description\":\"FONDOS INSUFICIENTES\",\"simulation\":false}",
    ).map(JsonParser::parseString)

    /** Cada objeto del sobre, con el camino para llegar a él en una copia. */
    private val objetos = listOf(emptyList(), listOf("error"), listOf("error", "binInformation"))
    private fun copia() = JsonParser.parseString(medido).asJsonObject
    private fun JsonObject.bajar(ruta: List<String>) = ruta.fold(this) { o, k -> o.getAsJsonObject(k) }
    private fun alterado(ruta: List<String>, cambio: (JsonObject) -> Unit) = copia().also { cambio(it.bajar(ruta)) }.toString()

    fun quitando(): List<Pair<String, String>> =
        objetos.flatMap { ruta -> copia().bajar(ruta).keySet().map { k -> "sin ${ruta + k}" to alterado(ruta) { it.remove(k) } } }

    fun cambiando(): List<Pair<String, String>> = objetos.flatMap { ruta ->
        copia().bajar(ruta).entrySet().flatMap { (k, valor) ->
            ajenos.filter { it != valor }.map { ajeno -> "${ruta + k} = $ajeno" to alterado(ruta) { it.add(k, ajeno) } }
        }
    }

    fun agregando(): List<Pair<String, String>> {
        val claves = listOf("otra", "dataResponse", "authorization", "codeResponse", "responseCode", "reference", "amount", "batch", "id", "Status", "emvResponseCode")
        return objetos.flatMap { ruta ->
            claves.filterNot { copia().bajar(ruta).has(it) }.flatMap { k ->
                ajenos.map { ajeno -> "${ruta + k} de más = $ajeno" to alterado(ruta) { it.add(k, ajeno) } }
            }
        } + listOf(
            // Una clave repetida: Gson se queda con la última, así que va en el texto.
            "status repetido" to medido.replaceFirst("{", """{"status":true,"""),
            "code repetido" to medido.replaceFirst(""""code":""", """"code":"00","code":"""),
            "basura al final" to "$medido{}",
        )
    }
}
