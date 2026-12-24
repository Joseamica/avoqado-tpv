package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CampoDelBanco
import com.avoqado.cobropropio.dominio.CampoDelBanco.Falta
import com.avoqado.cobropropio.dominio.CampoDelBanco.Invalido
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.entrega
import com.avoqado.cobropropio.red.Respuesta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bloque 2: lo que el chip toma del sobre ya clasificado. Valores inventados, con la forma de los sobres reales. */
class RespuestaParaElChipTest {

    private val arpc = "AABBCCDDEEFF0011"
    private val autorizacion = "ABC123"

    private fun http(cuerpo: String) = Respuesta.Http(200, cuerpo, cuerpoVaciado = true)
    private val intento = AttemptId("0f8fad5bd9cb469fa165b0867728950e")
    private val esperado = Clasificador.Esperado(intento, 100, "4111111111111111")

    /** Un aprobado de verdad: primero lo juzga el `Clasificador`, y su autorización es la que se entrega. [extra] va en `dataResponse`. */
    private fun aprobadaPorElClasificador(extra: String): RespuestaDelBanco.Aprobada {
        val r = http(
            """{"status":true,"id":"12345","dataResponse":{"authorization":"$autorizacion","batch":"${intento.valor}","simulation":false$extra}}""",
        )
        val d = Clasificador.venta(r, esperado, CatalogoDeRechazos.BLUMON) as DesenlaceDeVenta.Aprobada
        return RespuestaParaElChip.aprobada(r, d.autorizacion)
    }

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

    @Test fun `r1b el codigo de produccion viene en hexadecimal de ASCII y da COMPLETA`() {
        val r = aprobadaPorElClasificador(""","arpc":"$arpc","emvResponseCode":"3030"""")
        assertEquals(Presente("00"), r.codigoEmv)
        assertEquals(EntregaAlChip.COMPLETA, r.entrega())
    }

    @Test fun `r1c el codigo que falta o viene null en un aprobado es 00`() {
        for (codigo in listOf("", ""","emvResponseCode":null""")) {
            val r = aprobadaPorElClasificador(""","arpc":"$arpc"$codigo""")
            assertEquals(codigo, Presente("00"), r.codigoEmv)
            assertEquals(codigo, EntregaAlChip.COMPLETA, r.entrega())
        }
    }

    @Test fun `r1d un aprobado con un codigo que no es 00 se contradice y da DATO_INVALIDO`() {
        for (codigo in listOf("3035", "05", "Z7", "", "0", "000", "303", "30303", "ZZZZ", " 00", "APROBADA")) {
            val r = aprobadaPorElClasificador(""","arpc":"$arpc","emvResponseCode":"$codigo"""")
            assertEquals(codigo, Invalido, r.codigoEmv)
            assertEquals(codigo, EntregaAlChip.DATO_INVALIDO, r.entrega())
        }
    }

    @Test fun `r2 sin arpc o con arpc null da SIN_ARPC`() {
        for (sinArpc in listOf("", ""","arpc":null""")) {
            val r = aprobadaPorElClasificador(""","emvResponseCode":"3030"$sinArpc""")
            assertEquals(sinArpc, Falta, r.arpc)
            assertEquals(sinArpc, EntregaAlChip.SIN_ARPC, r.entrega())
        }
        // el mismo nombre en otra ruta no cuenta
        val enOtraRuta = http("""{"arpc":"$arpc","dataResponse":{"emvResponseCode":"00","otro":{"arpc":"$arpc"}}}""")
        assertEquals(Falta, RespuestaParaElChip.aprobada(enOtraRuta, autorizacion).arpc)
    }

    @Test fun `r3 arpc mal formado da DATO_INVALIDO`() {
        for (malo in listOf("", "XYZ", "AABBCC", arpc + "A", "ZZZZZZZZZZZZZZZZ")) {
            val r = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00","arpc":"$malo""""), autorizacion)
            assertEquals(Presente(malo), r.arpc)
            assertEquals(EntregaAlChip.DATO_INVALIDO, r.entrega())
        }
    }

    @Test fun `r3b codigo o arpc presentes con tipo no texto son Invalido y no Falta`() {
        for (otroTipo in listOf("0", "true", "{}", "[]", """["00"]""")) {
            val codigo = sobre(""""emvResponseCode":$otroTipo,"arpc":"$arpc"""")
            assertEquals(otroTipo, Invalido, RespuestaParaElChip.aprobada(codigo, autorizacion).codigoEmv)
            val r = RespuestaParaElChip.aprobada(sobre(""""emvResponseCode":"00","arpc":$otroTipo"""), autorizacion)
            assertEquals(otroTipo, Invalido, r.arpc)
            assertEquals(otroTipo, EntregaAlChip.DATO_INVALIDO, r.entrega())
        }
    }

    /** Un rechazo definitivo no trae `dataResponse` (error puro): el código sale de lo que ya sacó el `Clasificador`. */
    @Test fun `r4 un rechazo definitivo siempre da COMPLETA con el codigo del Clasificador`() {
        for (codigo in listOf("51", "05", "N0")) {
            val d = Clasificador.venta(http(noDelBanco(codigo)), esperado, CatalogoDeRechazos.BLUMON) as DesenlaceDeVenta.Rechazada
            val r = RespuestaParaElChip.rechazada(d.codigo)
            assertEquals(codigo, Presente(codigo), r.codigoEmv)
            assertEquals(codigo, EntregaAlChip.COMPLETA, r.entrega())
        }
    }

    /** De una venta llegan los `TX_…` que pone Blumon mismo: el tope de la caja y las promociones apagadas (`TopeDeLaCajaTest`). Los demás son de la cancelación. */
    @Test fun `r4b un codigo que no es de dos caracteres es 05 la negativa generica`() {
        assertEquals(DesenlaceDeVenta.NoSe, Clasificador.venta(http(noDelBanco("TX_024")), esperado, CatalogoDeRechazos.BLUMON))
        val d = Clasificador.cancelacion(error("TX_024"), esperado, CatalogoDeRechazos.BLUMON) as DesenlaceDeCancelacion.Rechazada
        // «00» le diría a la tarjeta que se aprobó: un rechazo nunca lo lleva.
        for (codigo in listOf(d.codigo, "TX_001", "TX_005", "00", "TX_051", "", "5", "n0", "051", "5１", "51\n")) {
            val r = RespuestaParaElChip.rechazada(codigo)
            assertEquals(codigo, Presente("05"), r.codigoEmv)
            assertEquals(codigo, EntregaAlChip.COMPLETA, r.entrega())
        }
    }

    private fun error(codigo: String) = http("""{"status":false,"error":{"code":"$codigo"}}""")

    @Test fun `r5 sobre ambiguo o sin cuerpo no inventa nada`() {
        val ambiguo = sobre(""""emvResponseCode":"00","arpc":"$arpc","arpc":"$arpc"""")
        for (r in listOf(ambiguo, http(""), http("no es json"), http("[]"), Respuesta.SinRespuesta("TIEMPO", true), Respuesta.NoEnviada)) {
            val aprobada = RespuestaParaElChip.aprobada(r, null)
            assertEquals(listOf<CampoDelBanco>(Falta, Falta, Falta), listOf(aprobada.codigoEmv, aprobada.autorizacion, aprobada.arpc))
            if (r !== ambiguo) assertNull(RespuestaParaElChip.forma(r))
        }
    }

    @Test fun `r6 las rutas del sobre del chip solo viven en RespuestaParaElChip`() {
        val fuentes = File("src/main").walk().filter { it.extension == "kt" }.toList()
        // `error.emvResponseCode` es otra ruta: la del rechazo, que juzga el `Clasificador`.
        for (llave in listOf("\"dataResponse\", \"emvResponseCode\"", "\"arpc\""))
            assertEquals(llave, listOf("RespuestaParaElChip.kt"), fuentes.filter { llave in it.readText() }.map { it.name })
    }

    /** El sobre de un aprobado por chip como lo midió la PAX: las mismas llaves, tipos y largos, con valores inventados. */
    @Test fun `r7 el sobre con la forma confirmada en la PAX da COMPLETA`() {
        val cuerpo = """{"status":true,"requestId":"00000000-0000-0000-0000-000000000000","id":"12345","date":"2000-01-01","time":"00:00:00",
            "dataResponse":{"amountInfo":{"taxAmount":"0.00","subtotal":"11.11","total":"11.11","taxes":null,"tipAmount":null},
            "authorization":"$autorizacion","arpc":"$arpc","renewKey":false,"description":"APROBADA","membership":"0000000",
            "binInformation":{"bin":"411111","bank":"PRUEBAS","product":"PRODUCTOPRUEBAS","type":"CREDITO","brand":"MASTERCARD"},
            "reference":"000000000000","batch":"${intento.valor}","simulation":false}}"""
        assertEquals(
            "status:booleano; requestId:texto:36; id:texto:5; date:texto:10; time:texto:8; dataResponse:compuesto; " +
                "dataResponse.amountInfo:compuesto; dataResponse.amountInfo.taxAmount:texto:4; dataResponse.amountInfo.subtotal:texto:5; " +
                "dataResponse.amountInfo.total:texto:5; dataResponse.amountInfo.taxes:nulo; dataResponse.amountInfo.tipAmount:nulo; " +
                "dataResponse.authorization:texto:6; dataResponse.arpc:texto:16; dataResponse.renewKey:booleano; " +
                "dataResponse.description:texto:8; dataResponse.membership:texto:7; dataResponse.binInformation:compuesto; " +
                "dataResponse.binInformation.bin:texto:6; dataResponse.binInformation.bank:texto:7; " +
                "dataResponse.binInformation.product:texto:15; dataResponse.binInformation.type:texto:7; " +
                "dataResponse.binInformation.brand:texto:10; dataResponse.reference:texto:12; dataResponse.batch:texto:32; " +
                "dataResponse.simulation:booleano",
            RespuestaParaElChip.forma(http(cuerpo)),
        )
        val esperadoDelSobre = Clasificador.Esperado(intento, 1111, "4111111111111111")
        val d = Clasificador.venta(http(cuerpo), esperadoDelSobre, CatalogoDeRechazos.BLUMON) as DesenlaceDeVenta.Aprobada
        val r = RespuestaParaElChip.aprobada(http(cuerpo), d.autorizacion)
        assertEquals(Presente("00"), r.codigoEmv) // `emvResponseCode` no vino
        assertEquals(Presente(autorizacion), r.autorizacion)
        assertEquals(Presente(arpc), r.arpc)
        assertEquals(EntregaAlChip.COMPLETA, r.entrega())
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

    /** Una clave que no parece un nombre (pudo venir un dato en su lugar) sale sólo con su largo. */
    @Test fun `r9b una clave que no parece nombre sale como su largo`() {
        val larga = "a".repeat(41)
        val cuerpo = """{"4111111111111111":"x","a:b":1,"pan_411111":true,"lote12345":null,"$larga":"y","_ok":{"ñandú":"z"},"arqcA1B2C3D4":"w","x_ab12cd34e":1,"tagA1B2C3D":true}"""
        assertEquals(
            "clave(16):texto:1; clave(3):numero:1; clave(10):booleano; lote12345:nulo; clave(41):texto:1; _ok:compuesto; _ok.clave(5):texto:1; " +
                "clave(12):texto:1; clave(11):numero:1; tagA1B2C3D:booleano",
            RespuestaParaElChip.forma(http(cuerpo)),
        )
    }

    @Test fun `privacidad lo que regresa no trae valores en su toString`() {
        val r = sobre(""""emvResponseCode":"3030","arpc":"$arpc"""")
        val textos = listOf(RespuestaParaElChip.aprobada(r, autorizacion).toString(), RespuestaParaElChip.rechazada("Z7").toString())
        for (texto in textos) {
            assertTrue(texto, texto.contains("Presente(<oculto>)"))
            for (valor in listOf("Z7", "3030", arpc, autorizacion)) assertFalse(texto.contains(valor))
        }
    }
}
