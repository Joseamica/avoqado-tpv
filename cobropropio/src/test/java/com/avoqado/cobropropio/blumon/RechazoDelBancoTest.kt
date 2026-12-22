package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.blumon.Clasificador.Esperado
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.red.Respuesta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hz:2de177a6:D3: lo que contesta el BANCO (`51` sin fondos, `05`, `54`…) es un rechazo al momento y sin reverso, con el sobre que
 * manda Blumon de verdad. Medido en el sandbox el 22-dic con tarjetas de prueba publicadas: siete códigos, siempre las mismas 19
 * rutas (`docs/audit/2026-12-21-rechazos-del-banco/`). Son las del tope de producción más `error.reference`, la referencia de Blumon.
 */
class RechazoDelBancoTest {

    private val catalogo = CatalogoDeRechazos.BLUMON
    private val intento = AttemptId("0f8fad5bd9cb469fa165b0867728950e")
    private val pan = "5555555555554444"
    private val enProduccion = Esperado(intento, 200, pan)
    private val enSandbox = Esperado(intento, 200, pan, Ambiente.SANDBOX)

    /** Los nombres y las formas son los medidos; los valores son inventados. */
    private fun sobre(codigo: String, simulacion: Boolean = false, http: Int = 200, leyenda: String = catalogo.leyenda(codigo).orEmpty()) =
        """{"status":false,"requestId":"a1234567-1a23-1a23-1a23-12a1a1a12a12","id":"12345678","date":"2026-12-22","time":"00:05:56",""" +
            """"error":{"httpStatusCode":$http,"code":"$codigo","description":"$leyenda","membership":"1234567",""" +
            """"binInformation":{"bin":"555555","bank":"BANCO DE PRUEBAS","product":"PRODUCTO PRUEBA","type":"DEBITO","brand":"MARCA"},""" +
            """"batch":"${intento.valor}","reference":"612345678901","simulation":$simulacion}}"""

    private fun venta(cuerpo: String, e: Esperado = enProduccion, http: Int = 200) = Clasificador.venta(Respuesta.Http(http, cuerpo, true), e, catalogo)
    private fun rechazada(codigo: String) = DesenlaceDeVenta.Rechazada(codigo, requireNotNull(catalogo.leyenda(codigo)))
    private fun nuncaRechazada(porque: String, cuerpo: String, e: Esperado = enProduccion, http: Int = 200) =
        assertFalse("$porque: $cuerpo", venta(cuerpo, e, http) is DesenlaceDeVenta.Rechazada)

    @Test fun `los siete codigos medidos en el sandbox son rechazo con su motivo`() {
        for (codigo in listOf("05", "12", "43", "51", "54", "56", "61")) {
            // En el sandbox el folio trae 5 dígitos y todo viene marcado como simulación.
            val medido = sobre(codigo, simulacion = true).replace("\"12345678\"", "\"84712\"")
            assertEquals(codigo, rechazada(codigo), venta(medido, enSandbox))
        }
    }

    @Test fun `en produccion cada no del banco es rechazo con su motivo`() {
        // Los 20 de la lista de siempre que traen motivo en el catálogo, más `56` y `1A` («INSERTE TARJETA», visto en producción).
        for (codigo in listOf("01", "03", "04", "05", "12", "13", "14", "15", "41", "43", "51", "54", "55", "57", "58", "61", "62", "65", "75", "N0", "56", "1A")) {
            assertEquals(codigo, rechazada(codigo), venta(sobre(codigo)))
        }
    }

    @Test fun `el http de adentro puede ser 200 o uno de negocio`() {
        for (http in listOf(200, 400, 402, 404, 409, 422)) assertEquals("$http", rechazada("51"), venta(sobre("51", http = http)))
        for (http in listOf(100, 201, 301, 401, 403, 408, 429, 500, 502, 503, 504)) nuncaRechazada("adentro $http", sobre("51", http = http))
        for (http in listOf(201, 204, 301, 400, 401, 403, 404, 408, 409, 422, 429, 500, 502, 503)) nuncaRechazada("afuera $http", sobre("51"), http = http)
    }

    @Test fun `un codigo que no es un no definitivo sigue en duda`() {
        val noSabe = listOf("68", "09", "94", "90", "91", "92", "96", "R9", "RQ_006", "TX_033", "TX_035")
        // Sin leyenda en el catálogo (`07`, `59`), o que nadie ha medido con esta forma.
        val sinMedir = listOf("07", "59", "30", "82", "89", "N7", "00", "11", "TX_001", "TX_002", "TX_007", "TX_012", "TX_024", "RQ_004", "NF_001", "DV_002", "ZZ")
        for (codigo in noSabe + sinMedir) {
            nuncaRechazada(codigo, sobre(codigo))
            nuncaRechazada("$codigo con el motivo de otro", sobre(codigo, leyenda = "FONDOS INSUFICIENTES"))
        }
    }

    @Test fun `el motivo tiene que ser el de su codigo`() {
        for (otra in listOf("TARJETA VENCIDA", "FONDOS INSUFICIENTES ", "fondos insuficientes", "APROBADA", "")) {
            nuncaRechazada("51 con «$otra»", sobre("51", leyenda = otra))
        }
    }

    @Test fun `quitar, cambiar o agregar cualquier dato lo deja en duda`() {
        for ((e, simulacion) in listOf(enProduccion to false, enSandbox to true)) {
            val alterado = Alteraciones(sobre("54", simulacion))
            val todos = alterado.quitando() + alterado.cambiando() + alterado.agregando()
            assertTrue("probados=${todos.size}", todos.size > 800)
            todos.forEach { (que, cuerpo) -> nuncaRechazada(que, cuerpo, e) }
        }
    }

    @Test fun `la referencia es la de Blumon y el eco el de este intento`() {
        for (otra in listOf("61234567890", "6123456789012", "61234567890A", " 612345678901", intento.valor)) {
            nuncaRechazada("referencia «$otra»", sobre("51").replace("612345678901", otra))
        }
        nuncaRechazada("referencia en número", sobre("51").replace("\"612345678901\"", "612345678901"))
        nuncaRechazada("un pedazo de la tarjeta", sobre("51").replace("612345678901", pan.take(12)))
        nuncaRechazada("eco de otro intento", sobre("51").replace(intento.valor, "0123456789abcdef0123456789abcdef"))
        nuncaRechazada("eco en mayúsculas", sobre("51").replace(intento.valor, intento.valor.uppercase()))
    }

    @Test fun `una simulacion no vale en produccion ni al reves`() {
        nuncaRechazada("simulación en producción", sobre("51", simulacion = true))
        nuncaRechazada("sin simulación en el sandbox", sobre("51"), enSandbox)
    }

    @Test fun `la cancelacion y el reverso no cambian`() {
        assertEquals(DesenlaceDeCancelacion.NoSe, Clasificador.cancelacion(Respuesta.Http(200, sobre("51"), true), enProduccion, catalogo))
        val reverso = Clasificador.reverso(Respuesta.Http(200, sobre("51"), true), enProduccion, catalogo)
        assertTrue("$reverso", reverso is ClaseDelReverso.Reintentar && !reverso.pruebaQueNoEntro)
    }
}
