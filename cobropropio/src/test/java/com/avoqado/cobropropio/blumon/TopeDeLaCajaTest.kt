package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.blumon.Clasificador.Esperado
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.red.Respuesta
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hz:4583764e:D2 y hz:2de177a6:D2: el tope de la caja (`TX_001`) es un rechazo de la venta, al momento y sin reverso, SÓLO con el
 * sobre que manda producción, medido en la PAX el 21-dic con una copia de diagnóstico. Una «Rechazada» no manda reverso, así que
 * aquí se prueba la familia entera: cada alteración del sobre (quitar, cambiar o agregar algo, en cualquier nivel) sigue en duda.
 */
class TopeDeLaCajaTest {

    private val catalogo = CatalogoDeRechazos.BLUMON
    private val intento = AttemptId("0f8fad5bd9cb469fa165b0867728950e")
    private val esperado = Esperado(intento, 200, "4111111111111111")
    private val rechazada = DesenlaceDeVenta.Rechazada("TX_001", "LA TRANSACCIÓN EXCEDE EL MONTO PERMITIDO")

    /** Los nombres y las formas son los de producción; los valores son inventados. */
    private val medido =
        """{"status":false,"requestId":"a1234567-1a23-1a23-1a23-12a1a1a12a12","id":"12345678","date":"2026-12-21","time":"13:20:56",""" +
            """"error":{"httpStatusCode":400,"code":"TX_001","description":"LA TRANSACCIÓN EXCEDE EL MONTO PERMITIDO",""" +
            """"membership":"1234567890","binInformation":{"bin":"555555","bank":"BANCO DE PRUEBAS","product":"PRODUCTO PRUEBA",""" +
            """"type":"CRED","brand":"MARCA"},"batch":"${intento.valor}","simulation":false}}"""

    /** Lo que se pone en lugar de cada dato, o de más: vacíos, otros tipos, listas, objetos y lo que se lee como un éxito. */
    private val ajenos = listOf(
        "null", "true", "false", "0", "1", "\"\"", "\" \"", "\"APROBADA\"", "\" Aprobada \"", "\"REVERSADA\"", "\"00\"", "\"10\"", "\"51\"", "\"N0\"", "\"TX_002\"",
        "{}", "[]", "[null]", "[{}]", "[\"APROBADA\"]", "{\"description\":\"APROBADA\"}", "{\"authorization\":\"ABC123\"}",
    ).mapNotNull { runCatching { JsonParser.parseString(it) }.getOrNull() }

    private fun venta(cuerpo: String, http: Int = 200, e: Esperado = esperado) = Clasificador.venta(Respuesta.Http(http, cuerpo, true), e, catalogo)

    private fun nuncaRechazada(porque: String, cuerpo: String, http: Int = 200) =
        assertFalse("$porque: $cuerpo", venta(cuerpo, http) is DesenlaceDeVenta.Rechazada)

    /** Cada objeto del sobre, con el camino para llegar a él en una copia. */
    private val objetos = listOf(emptyList(), listOf("error"), listOf("error", "binInformation"))
    private fun copia() = JsonParser.parseString(medido).asJsonObject
    private fun JsonObject.bajar(ruta: List<String>) = ruta.fold(this) { o, k -> o.getAsJsonObject(k) }

    private fun alterado(ruta: List<String>, cambio: (JsonObject) -> Unit) = copia().also { cambio(it.bajar(ruta)) }.toString()

    @Test fun `el sobre medido en produccion es el rechazo del tope`() {
        assertEquals(rechazada, venta(medido))
        // Visa y Mastercard van con otra afiliación (7 dígitos) y cada banco escribe su nombre a su modo.
        for (banco in listOf("BANCO DEL BAJÍO, S.A.", "Banco de Pruebas (débito) ", " NU*MÉXICO+", "7 BANCOS")) {
            assertEquals(banco, rechazada, venta(medido.replace("1234567890", "1234567").replace("BANCO DE PRUEBAS", banco)))
        }
    }

    @Test fun `quitar cualquier dato lo deja en duda`() {
        for (ruta in objetos) for (clave in copia().bajar(ruta).keySet()) {
            nuncaRechazada("sin ${ruta + clave}", alterado(ruta) { it.remove(clave) })
        }
    }

    @Test fun `cambiar cualquier dato por otra cosa lo deja en duda`() {
        var probados = 0
        for (ruta in objetos) for ((clave, valor) in copia().bajar(ruta).entrySet()) for (ajeno in ajenos) {
            if (ajeno == valor) continue
            nuncaRechazada("${ruta + clave} = $ajeno", alterado(ruta) { it.add(clave, ajeno) })
            probados++
        }
        assertTrue("probados=$probados", probados > 300)
    }

    @Test fun `agregar cualquier dato en cualquier nivel lo deja en duda`() {
        val claves = listOf("otra", "dataResponse", "authorization", "codeResponse", "responseCode", "reference", "amount", "batch", "id", "Status")
        for (ruta in objetos) for (clave in claves) for (ajeno in ajenos) {
            if (copia().bajar(ruta).has(clave)) continue
            nuncaRechazada("${ruta + clave} de más = $ajeno", alterado(ruta) { it.add(clave, ajeno) })
        }
        // Una clave repetida: Gson se queda con la última, así que va en el texto.
        nuncaRechazada("status repetido", medido.replaceFirst("{", """{"status":true,"""))
        nuncaRechazada("code repetido", medido.replaceFirst(""""code":"TX_001"""", """"code":"TX_001","code":"00""""))
        nuncaRechazada("basura al final", "$medido{}")
    }

    @Test fun `solo con el eco de este intento y con el HTTP medido`() {
        nuncaRechazada("eco de otro intento", medido.replace(intento.valor, "0123456789abcdef0123456789abcdef"))
        nuncaRechazada("eco en mayúsculas", medido.replace(intento.valor, intento.valor.uppercase()))
        for (http in listOf(201, 204, 301, 400, 401, 403, 404, 408, 409, 422, 429, 500, 502, 503)) nuncaRechazada("HTTP $http", medido, http)
    }

    @Test fun `la leyenda y el codigo van exactos`() {
        val leyenda = "LA TRANSACCIÓN EXCEDE EL MONTO PERMITIDO"
        for (otra in listOf("LA TRANSACCION EXCEDE EL MONTO PERMITIDO", "$leyenda ", leyenda.lowercase(), "LA TRANSACCIÓN E\u0338XCEDE EL MONTO PERMITIDO")) {
            nuncaRechazada("leyenda «$otra»", medido.replace(leyenda, otra))
        }
        for (sinMedir in listOf("TX_002", "TX_003", "TX_015")) {
            val suya = requireNotNull(catalogo.leyenda(sinMedir))
            nuncaRechazada(sinMedir, medido.replace("TX_001", sinMedir).replace(leyenda, suya))
        }
    }

    @Test fun `la forma que se supuso el 14 de diciembre ya no vale y la cancelacion no cambia`() {
        nuncaRechazada(
            "sin el eco ni la tarjeta",
            """{"status":false,"error":{"httpStatusCode":409,"code":"TX_001","description":"LA TRANSACCIÓN EXCEDE EL MONTO PERMITIDO","simulation":false}}""",
        )
        assertEquals(DesenlaceDeCancelacion.NoSe, Clasificador.cancelacion(Respuesta.Http(200, medido, true), esperado, catalogo))
        val simulado = medido.replace("\"simulation\":false", "\"simulation\":true")
        assertEquals(DesenlaceDeVenta.NoSe, venta(simulado, e = Esperado(intento, 200, "4111111111111111", Ambiente.SANDBOX)))
    }
}
