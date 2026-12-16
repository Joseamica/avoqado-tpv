package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.dominio.CampoDelBanco
import com.avoqado.cobropropio.dominio.CampoDelBanco.Falta
import com.avoqado.cobropropio.dominio.CampoDelBanco.Invalido
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.entrega
import com.avoqado.cobropropio.red.Respuesta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bloque 2: lo que el chip toma del sobre ya clasificado. Valores inventados; las rutas son provisionales hasta medirlas en la PAX. */
class RespuestaParaElChipTest {

    private val arpc = "AABBCCDDEEFF0011"
    private val autorizacion = "ABC123"

    private fun http(cuerpo: String) = Respuesta.Http(200, cuerpo, cuerpoVaciado = true)
    private fun sobre(datos: String) = http("""{"status":true,"dataResponse":{$datos}}""")

    @Test fun `r1 aprobada con codigo y arpc da COMPLETA`() {
        val r = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00","arpc":"$arpc""""), autorizacion)
        assertEquals(Presente("00"), r.codigoEmv)
        assertEquals(Presente(arpc), r.arpc)
        assertEquals(Presente(autorizacion), r.autorizacion)
        assertEquals(EntregaAlChip.COMPLETA, r.entrega())
        // sin autorización, Falta: el resto no cambia
        val sinAutorizacion = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00","arpc":"$arpc""""), null)
        assertEquals(Falta, sinAutorizacion.autorizacion)
        assertEquals(EntregaAlChip.COMPLETA, sinAutorizacion.entrega())
    }

    @Test fun `r2 sin arpc da SIN_ARPC`() {
        val r = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00""""), autorizacion)
        assertEquals(Falta, r.arpc)
        assertEquals(EntregaAlChip.SIN_ARPC, r.entrega())
        // el mismo nombre en otra ruta no cuenta
        val enOtraRuta = http("""{"arpc":"$arpc","dataResponse":{"emvResponseCode":"00","otro":{"arpc":"$arpc"}}}""")
        assertEquals(Falta, RespuestaParaElChip.aprobada(enOtraRuta, autorizacion).arpc)
    }

    @Test fun `r3 arpc mal formado da DATO_INVALIDO`() {
        for (malo in listOf("", "XYZ", "AABBCC", arpc + "A")) {
            val r = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00","arpc":"$malo""""), autorizacion)
            assertEquals(Presente(malo), r.arpc)
            assertEquals(EntregaAlChip.DATO_INVALIDO, r.entrega())
        }
    }

    @Test fun `r3b codigo o arpc presentes con tipo no texto son Invalido y no Falta`() {
        for (otroTipo in listOf("0", "true", "null", "{}", "[]", """["00"]""")) {
            val codigo = sobre(""""emvResponseCode":$otroTipo,"arpc":"$arpc"""")
            assertEquals(otroTipo, Invalido, RespuestaParaElChip.aprobada(codigo, autorizacion).codigoEmv)
            assertEquals(otroTipo, Invalido, RespuestaParaElChip.rechazada(codigo).codigoEmv)
            val r = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00","arpc":$otroTipo"""), autorizacion)
            assertEquals(otroTipo, Invalido, r.arpc)
            assertEquals(otroTipo, EntregaAlChip.DATO_INVALIDO, r.entrega())
        }
    }

    @Test fun `r4 rechazada lleva su codigo EMV`() {
        val r = RespuestaParaElChip.rechazada(sobre(""""emvResponseCode":"51""""))
        assertEquals(Presente("51"), r.codigoEmv)
        assertEquals(EntregaAlChip.COMPLETA, r.entrega())
        assertEquals(Falta, RespuestaParaElChip.rechazada(sobre("")).codigoEmv)
    }

    @Test fun `r5 sobre ambiguo o sin cuerpo no inventa nada`() {
        val ambiguo = sobre(""""emvResponseCode":"00","arpc":"$arpc","arpc":"$arpc"""")
        for (r in listOf(ambiguo, http(""), http("no es json"), http("[]"), Respuesta.SinRespuesta("TIEMPO", true), Respuesta.NoEnviada)) {
            val aprobada = RespuestaParaElChip.aprobada(r, null)
            assertEquals(listOf<CampoDelBanco>(Falta, Falta, Falta), listOf(aprobada.codigoEmv, aprobada.autorizacion, aprobada.arpc))
            assertEquals(Falta, RespuestaParaElChip.rechazada(r).codigoEmv)
            if (r !== ambiguo) assertNull(RespuestaParaElChip.forma(r))
        }
    }

    @Test fun `r6 las rutas del sobre del chip solo viven en RespuestaParaElChip`() {
        val fuentes = File("src/main").walk().filter { it.extension == "kt" }.toList()
        for (llave in listOf("\"emvResponseCode\"", "\"arpc\""))
            assertEquals(llave, listOf("RespuestaParaElChip.kt"), fuentes.filter { llave in it.readText() }.map { it.name })
    }

    @Test fun `r9 la forma del sobre solo trae rutas, tipos y largos`() {
        val cuerpo = """{"status":true,"nada":null,"dataResponse":{"arpc":"$arpc","monto":987.50,"lista":["VALORUNO",{"k":"VALORDOS2"}]}}"""
        val forma = RespuestaParaElChip.forma(http(cuerpo))!!
        assertEquals(
            "status:booleano; nada:nulo; dataResponse:compuesto; dataResponse.arpc:texto:16; dataResponse.monto:numero:6; " +
                "dataResponse.lista:compuesto; dataResponse.lista.[]:texto:8; dataResponse.lista.[]:compuesto; dataResponse.lista.[].k:texto:9",
            forma,
        )
        for (valor in listOf(arpc, "987", "VALORUNO", "VALORDOS2", "true")) assertFalse(valor, forma.contains(valor))
    }

    @Test fun `privacidad lo que regresa no trae valores en su toString`() {
        val r = sobre(""""emvResponseCode":"Z7","arpc":"$arpc"""")
        val textos = listOf(RespuestaParaElChip.aprobada(r, autorizacion).toString(), RespuestaParaElChip.rechazada(r).toString())
        for (texto in textos) {
            assertTrue(texto, texto.contains("Presente(<oculto>)"))
            for (valor in listOf("Z7", arpc, autorizacion)) assertFalse(texto.contains(valor))
        }
    }
}
