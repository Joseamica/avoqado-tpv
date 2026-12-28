package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.admision.Admision
import com.avoqado.cobropropio.admision.Combinacion
import com.avoqado.cobropropio.admision.Perfiles
import com.avoqado.cobropropio.admision.TablaDeAdmision
import com.avoqado.cobropropio.cripto.Dukpt
import com.avoqado.cobropropio.cripto.aHex
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.IMPORTE_MAXIMO_CENTAVOS
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.con
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ArmadoDelMensajeTest {
    // Identidad inventada (nunca la del piloto) y el vector público de ANSI X9.24-1 para el DUKPT.
    private val identidad = Identidad("COMERCIO DE PRUEBA", "12345", "0000000001", "00000000011", "A910S", "1.0", Ambiente.SANDBOX)
    private val armado = ArmadoDelMensaje(identidad)
    private val ipek = "6AC292FAA1315B4D858AB3A3D7D5933A".hexABytes()
    private val base = "FFFF9876543210E00000".hexABytes()
    private val id = AttemptId("0f8fad5bd9cb469fa165b0867728950e")
    private val importe = 12_345L

    private fun dukpt() = MaterialDukpt(ipek, base, 7)

    /** El cuerpo tal como sale al cable: se escribe a un Buffer y se parsea, sin ningún accesor al JSON. */
    private fun json(c: CuerpoDeBlumon): JsonObject =
        JsonParser.parseString(Buffer().also { c.comoRequestBody().writeTo(it) }.readUtf8()).asJsonObject

    private fun venta(l: Lectura) = json(armado.venta(id, importe, l, if (armado.necesitaDukpt(l)) dukpt() else null, meses = null))
    private fun tags(l: Lectura) = venta(l).getAsJsonObject("presentCardData").get("emvTags").asString

    /** «0000000001» en ASCII-hex: 20 caracteres ⇒ largo «20». */
    private val SERIE_9F1E = "9F1E2030303030303030303031"

    private val tagsVisa = listOf(
        "9F270280", "9F2616A1B2C3D4E5F60718", "9F3708A1B2C3D4", "9F36040001", "9C0200", "82042000", "9F34061E0302",
        "5F2A03484", "9F0212000000012345", "9F0312000000000000", "9F101406010A03A00000", "9F1A03484", "95100000000000",
        SERIE_9F1E,
    ).joinToString("")

    @Test fun `venta trae posId amount reference currency 484 entryMode contactless authentication signature`() {
        val b = venta(LecturasDePrueba.visaPlasticoVenta(importe))
        assertTrue(b.get("posId").asJsonPrimitive.isNumber); assertEquals(12345, b.get("posId").asInt)
        assertTrue(b.get("amount").asJsonPrimitive.isNumber); assertEquals("123.45", b.get("amount").asString)
        assertEquals(id.valor, b.get("reference").asString)
        assertEquals("484", b.get("currency").asString)
        assertEquals("contactless", b.get("entryMode").asString)
        assertEquals("signature", b.get("authentication").asString)
        assertEquals("", b.get("idMembership").asString)
        val card = b.getAsJsonObject("presentCardData")
        assertEquals("411111", card.get("bin").asString); assertEquals("1111", card.get("last4").asString)
        assertEquals(LecturasDePrueba.PAN_VISA, card.get("data").asString)
        assertEquals("", card.get("cardholderName").asString)
        assertEquals(35, card.get("track2Length").asInt)  // la banda sin la F de relleno
        // un peso exacto viaja con sus dos decimales
        assertEquals("1.00", json(armado.venta(id, 100, LecturasDePrueba.visaPlasticoVenta(), dukpt(), meses = null)).get("amount").asString)
        // nada sensible en el texto de los objetos
        val c = armado.venta(id, importe, LecturasDePrueba.visaPlasticoVenta(importe), dukpt(), meses = null)
        assertEquals("CuerpoDeBlumon(oculto)", c.toString()); assertEquals("MaterialDukpt(oculto)", dukpt().toString())
    }

    @Test fun `cancelacion arma el mismo cuerpo que la venta`() {
        val l = LecturasDePrueba.visaPlasticoCancelacion(importe)
        assertEquals(json(armado.venta(id, importe, l, dukpt(), meses = null)), json(armado.cancelacion(id, importe, l, dukpt())))
        // D14: con firma sale el mismo mensaje
        assertEquals(json(armado.cancelacion(id, importe, l, dukpt())), json(armado.cancelacion(id, importe, l.con(cvm = Cvm.FIRMA), dukpt())))
    }

    @Test fun `largo de cada tag en decimal contando caracteres hex`() {
        val t = tags(LecturasDePrueba.visaPlasticoVenta(importe))
        assertEquals(tagsVisa, t)
        assertTrue(t.contains("9F101406010A03A00000"))  // 14 caracteres ⇒ «14», no 7 bytes
        assertTrue(t.contains("9F2616A1B2C3D4E5F60718"))
    }

    @Test fun `5F2A y 9F1A sin el primer caracter`() {
        val t = tags(LecturasDePrueba.mastercardPlasticoVenta(importe))
        assertTrue(t.contains("5F2A03484")); assertTrue(t.contains("9F1A03484"))
        assertFalse(t.contains("5F2A040484")); assertFalse(t.contains("9F1A040484"))
    }

    @Test fun `visa y mastercard omiten un tag faltante`() {
        for (l in listOf(LecturasDePrueba.visaPlasticoVenta(importe), LecturasDePrueba.mastercardCelularVenta(importe))) {
            val t = tags(l.con(sin = setOf(0x9F37)))
            for (falta in listOf("9F37", "9F3300", "9A00", "9F3500", "5F3400", "9F0900", "9F1E00", "5000")) assertFalse(falta, t.contains(falta))
        }
        assertTrue(tags(LecturasDePrueba.mastercardCelularVenta(importe)).contains("9F34063F0002"))
    }

    @Test fun `amex manda TAG00 y usa 9F71 9F67 sin 84`() {
        val plastico = tags(LecturasDePrueba.amexPlasticoVenta(importe))
        assertEquals(listOf(
            "9F270280", "9F2616A1B2C3D4E5F60718", "9F3708A1B2C3D4", "9F36040001", "9C0200", "82042000", "9F3300", "9F7100",
            "9A00", "5F2A03484", "9F0212000000012345", "9F0312000000000000", "9F3500", "5F3400", "9F101406010A03A00000",
            "9F0900", "9F1A03484", "95100000000000", SERIE_9F1E, "9F6706010203", "5000",
        ).joinToString(""), plastico)
        for (fuera in listOf("A000000025010801", "9F6E", "9F3406")) assertFalse(fuera, plastico.contains(fuera))
        val celular = tags(LecturasDePrueba.amexCelularVenta(importe))
        assertTrue(celular.contains("9F7106010203")); assertTrue(celular.contains("9F6700"))
    }

    @Test fun `amex sin dukpt ni track2Crc32`() {
        val b = venta(LecturasDePrueba.amexPlasticoVenta(importe))
        val card = b.getAsJsonObject("presentCardData")
        assertEquals(LecturasDePrueba.banda(LecturasDePrueba.PAN_AMEX), card.get("track2").asString)
        assertFalse(card.has("track2Crc32")); assertFalse(b.has("dukptData"))
        // la marca la dice el kernel, nunca el BIN
        assertFalse(armado.necesitaDukpt(LecturasDePrueba.amexPlasticoVenta()))
        assertFalse(armado.necesitaDukpt(LecturasDePrueba.visaPlasticoVenta().con(kernel = Marca.AMEX)))
        assertTrue(armado.necesitaDukpt(LecturasDePrueba.amexPlasticoVenta().con(kernel = Marca.VISA)))
        assertTrue(armado.necesitaDukpt(LecturasDePrueba.mastercardPlasticoVenta()))
        // Amex no gasta contador; Visa y Mastercard no salen sin él
        assertThrows(IllegalArgumentException::class.java) { armado.venta(id, importe, LecturasDePrueba.amexPlasticoVenta(), dukpt(), meses = null) }
        assertThrows(IllegalArgumentException::class.java) { armado.venta(id, importe, LecturasDePrueba.visaPlasticoVenta(), null, meses = null) }
        assertThrows(IllegalArgumentException::class.java) { armado.venta(id, importe, LecturasDePrueba.visaPlasticoVenta().con(kernel = null), dukpt(), meses = null) }
    }

    /** Blumon busca por folio y contador la venta que se reversa: sin él, el reverso de una Amex contesta `E_000` y nunca se confirma. */
    @Test fun `amex lleva plainData con contador 1 en la venta y su reverso, no en la cancelación`() {
        val contador = JsonObject().apply { addProperty("realCounter", 1) }
        for (l in listOf(
            LecturasDePrueba.amexPlasticoVenta(importe), LecturasDePrueba.amexCelularVenta(importe), LecturasDePrueba.amexChipVenta(importe),
        )) {
            val c = armado.venta(id, importe, l, null, meses = null)
            assertEquals(contador, json(c).get("plainData"))
            assertEquals(contador, json(armado.reverso(c)).get("plainData"))
            assertFalse(json(armado.cancelacion(id, importe, l, null)).has("plainData"))
        }
        val conDukpt = listOf(
            LecturasDePrueba.visaPlasticoVenta(importe), LecturasDePrueba.visaCelularVenta(importe), LecturasDePrueba.mastercardPlasticoVenta(importe),
            LecturasDePrueba.mastercardCelularVenta(importe), LecturasDePrueba.mastercardChipVenta(importe), LecturasDePrueba.visaChipVenta(importe),
        )
        for (l in conDukpt) {
            val c = armado.venta(id, importe, l, dukpt(), meses = null)
            for (cuerpo in listOf(c, armado.reverso(c), armado.cancelacion(id, importe, l, dukpt()))) assertFalse(json(cuerpo).has("plainData"))
        }
    }

    /** El cuerpo entero, letra por letra: el que salía antes del `plainData`, más él. */
    @Test fun `la venta de una amex de plastico arma el mismo cuerpo que antes mas plainData`() {
        val cuerpo = armado.venta(id, importe, LecturasDePrueba.amexPlasticoVenta(importe), null, meses = null)
        val deAntes = """{"idMembership":"","posId":12345,"amount":123.45,"reference":"0f8fad5bd9cb469fa165b0867728950e","currency":"484","entryMode":"contactless","authentication":"signature",""" +
            """"presentCardData":{"track2Length":34,"cardholderName":"","emvTags":"9F2702809F2616A1B2C3D4E5F607189F3708A1B2C3D49F360400019C0200820420009F33009F71009A005F2A034849F02120000000123459F03120000000000009F35005F34009F101406010A03A000009F09009F1A03484951000000000009F1E20303030303030303030319F67060102035000",""" +
            """"bin":"378282","last4":"0005","data":"378282246310005",""" +
            """"encryptedData":"CF0D185E93B8B9C6B556D91D34E1B3A3A5B899E39F10568FD73A06CFBEF00F3B","track2":"378282246310005D291210100000000000"}"""
        assertEquals("""$deAntes,"plainData":{"realCounter":1}}""", Buffer().also { cuerpo.comoRequestBody().writeTo(it) }.readUtf8())
    }

    @Test fun `visa viaja cifrada con crc y dukptData del contador`() {
        val b = venta(LecturasDePrueba.visaPlasticoVenta(importe))
        val card = b.getAsJsonObject("presentCardData")
        val banda = LecturasDePrueba.banda(LecturasDePrueba.PAN_VISA)
        val esperado = Dukpt.cifrarTrack2(Dukpt.llaveDeTransaccion(ipek, Dukpt.ksnCon(base, 7)), banda)
        assertEquals(esperado, card.get("track2").asString); assertFalse(esperado.contains(LecturasDePrueba.PAN_VISA))
        assertEquals(Dukpt.crc32(esperado), card.get("track2Crc32").asString)
        val d = b.getAsJsonObject("dukptData")
        assertEquals(0, d.get("failedCounter").asInt); assertEquals(7, d.get("realCounter").asInt)
        assertEquals(Dukpt.ksnCon(base, 7).aHex(), d.get("serialKey").asString)
    }

    @Test fun `9F1E es siempre la serie fisica en ASCII hex en las tres marcas y pisa la de la lectura`() {
        val propia = mapOf(0x9F1E to "4142434445")
        val lecturas = listOf(
            LecturasDePrueba.visaPlasticoVenta(importe), LecturasDePrueba.mastercardPlasticoVenta(importe),
            LecturasDePrueba.amexPlasticoVenta(importe), LecturasDePrueba.amexCelularVenta(importe),
        )
        for (l in lecturas) {
            val d = if (armado.necesitaDukpt(l)) dukpt() else null
            val conPropia = l.con(tags = propia)
            for (c in listOf(armado.venta(id, importe, conPropia, d, meses = null), armado.cancelacion(id, importe, conPropia, d))) {
                for (b in listOf(json(c), json(armado.reverso(c)))) {
                    val t = b.getAsJsonObject("presentCardData").get("emvTags").asString
                    assertTrue(t.contains(SERIE_9F1E)); assertFalse(t.contains("4142434445"))
                }
            }
        }
        val otra = ArmadoDelMensaje(identidad.copy(serieFisica = "PAX-A910S1"))
        assertTrue(json(otra.venta(id, importe, LecturasDePrueba.visaPlasticoVenta(importe), dukpt(), meses = null))
            .getAsJsonObject("presentCardData").get("emvTags").asString.contains("9F1E205041582D413931305331"))
        for (mala in listOf("", "con espacio", "serie\u00f1", "A".repeat(33), "tab\t")) {
            assertThrows(mala, IllegalArgumentException::class.java) { ArmadoDelMensaje(identidad.copy(serieFisica = mala)) }
        }
    }

    @Test fun `9F03 en ceros si falta en visa y amex`() {
        assertTrue(tags(LecturasDePrueba.visaPlasticoVenta(importe)).contains("9F0312000000000000"))
        assertTrue(tags(LecturasDePrueba.amexPlasticoVenta(importe)).contains("9F0312000000000000"))
        // Mastercard que no lo trae lo omite; uno que sí vino nunca se pisa
        assertFalse(tags(LecturasDePrueba.mastercardPlasticoVenta(importe).con(sin = setOf(0x9F03))).contains("9F03"))
        assertTrue(tags(LecturasDePrueba.visaPlasticoVenta(importe).con(tags = mapOf(0x9F03 to "000000000001"))).contains("9F0312000000000001"))
    }

    @Test fun `reverso es la venta exacta mas reverseReason cancelled mas sendReverse true y amount texto 123_45`() {
        val c = armado.venta(id, importe, LecturasDePrueba.visaPlasticoVenta(importe), dukpt(), meses = null)
        val venta = json(c)
        val r = json(armado.reverso(c))
        assertEquals(MOTIVO_DEL_REVERSO, r.get("reverseReason").asString); assertEquals("cancelled", MOTIVO_DEL_REVERSO)
        assertTrue(r.get("sendReverse").asBoolean)
        assertTrue(r.get("amount").asJsonPrimitive.isString); assertEquals("123.45", r.get("amount").asString)
        val resto = r.deepCopy().apply { remove("reverseReason"); remove("sendReverse"); remove("amount") }
        assertEquals(venta.deepCopy().apply { remove("amount") }, resto)
        assertEquals(venta, json(c))  // la venta congelada no cambió
    }

    /**
     * v4 (j): todo cuerpo de venta que se arma hoy (contactless; Visa, Mastercard y Amex, plástico y celular; de 1 centavo al
     * máximo) se puede reversar: `CaminoDelReverso` nunca se queda sin cuerpo que mandar.
     */
    @Test fun `todo cuerpo de venta se puede reversar`() {
        val lecturas = listOf<(Long) -> Lectura>(
            LecturasDePrueba::visaPlasticoVenta, LecturasDePrueba::visaCelularVenta,
            LecturasDePrueba::mastercardPlasticoVenta, LecturasDePrueba::mastercardCelularVenta,
            LecturasDePrueba::amexPlasticoVenta, LecturasDePrueba::amexCelularVenta,
        )
        for (lectura in lecturas) for (centavos in listOf(1L, 100L, importe, IMPORTE_MAXIMO_CENTAVOS)) {
            val l = lectura(centavos)
            val c = armado.venta(id, centavos, l, if (armado.necesitaDukpt(l)) dukpt() else null, meses = null)
            val r = json(c.conMotivoDeReverso())
            assertEquals(MOTIVO_DEL_REVERSO, r.get("reverseReason").asString)
            assertTrue(r.get("sendReverse").asBoolean)
            assertEquals(BigDecimal.valueOf(centavos, 2).toPlainString(), r.get("amount").asString)
        }
    }

    @Test fun `reverso no cambia reference ni dukptData`() {
        for (l in listOf(LecturasDePrueba.visaPlasticoVenta(importe), LecturasDePrueba.amexPlasticoVenta(importe))) {
            val c = armado.venta(id, importe, l, if (armado.necesitaDukpt(l)) dukpt() else null, meses = null)
            val v = json(c); val r = json(armado.reverso(c))
            for (campo in listOf("reference", "dukptData", "plainData", "presentCardData", "posId", "currency")) assertEquals(campo, v.get(campo), r.get(campo))
        }
    }

    // ── Bloque 2: el mensaje de chip con NIP ──

    /** La Mastercard por chip con los seis tags que la admisión no exige, y un 9F6E que el chip nunca manda. */
    private val chipCompleta = LecturasDePrueba.mastercardChipVenta(importe).con(tags = mapOf(
        0x9F33 to "E0B8C8", 0x9A to "261215", 0x9F35 to "22", 0x5F34 to "01", 0x9F09 to "0002", 0x50 to "4D43", 0x9F6E to "20700000",
    ))

    @Test fun `k1 chip lleva entryMode chip y authentication pin`() {
        val b = venta(LecturasDePrueba.mastercardChipVenta(importe))
        assertEquals("chip", b.get("entryMode").asString)
        assertEquals("pin", b.get("authentication").asString)
    }

    /** D2: sin NIP va `signature`, lo que el SDK de Blumon manda hoy en todo chip. Lo demás del cuerpo no cambia: el 9F34 dice la verdad al banco. */
    @Test fun `k1b chip sin NIP lleva authentication signature y su 9F34, de contado y a meses`() {
        for ((tag9F34, cvm) in listOf("1E0300" to Cvm.FIRMA, "1F0302" to Cvm.SIN_CVM)) for (meses in listOf(null, 3)) {
            val sinNip = chipCompleta.con(cvm = cvm, tags = mapOf(0x9F34 to tag9F34))
            assertEquals(
                texto(armado.venta(id, importe, chipCompleta, dukpt(), meses))
                    .replace(""""authentication":"pin"""", """"authentication":"signature"""").replace("9F3406440302", "9F3406$tag9F34"),
                texto(armado.venta(id, importe, sinNip, dukpt(), meses)),
            )
        }
    }

    @Test fun `k2 chip manda los 21 tags en orden con largo decimal y sin 9F6E`() {
        val esperados = listOf(
            "9F270280", "9F2616A1B2C3D4E5F60718", "9F3708A1B2C3D4", "9F36040001", "9C0200", "82042000", "9F3306E0B8C8", "9F3406440302",
            "9A06261215", "5F2A03484", "9F0212000000012345", "9F0312000000000000", "9F350222", "5F340201", "9F101406010A03A00000",
            "8414A0000000041010", "9F09040002", "9F1A03484", "95100000000000", SERIE_9F1E, "50044D43",
        )
        assertEquals(21, esperados.size)
        assertFalse("la lectura por chip no trae 9F03: va en ceros", 0x9F03 in chipCompleta.tags)
        assertEquals(esperados.joinToString(""), tags(chipCompleta))
        // uno que falta se omite, como sin contacto
        assertEquals((esperados - "9F3306E0B8C8" - "50044D43").joinToString(""), tags(chipCompleta.con(sin = setOf(0x9F33, 0x50))))
    }

    /**
     * Los mismos 21 y en el mismo orden que k2, no los de la Amex sin contacto. Al fixture le faltan siete y ninguno se omite: seis van con
     * largo 00, y el 9F03, que el kernel de contacto no devuelve, en ceros.
     */
    @Test fun `k2b chip Amex manda los mismos 21 tags en orden y el que falta va con largo 00`() = assertEquals(listOf(
        "9F270280", "9F2616A1B2C3D4E5F60718", "9F3708A1B2C3D4", "9F36040001", "9C0200", "82042000", "9F3300", "9F3406440302",
        "9A00", "5F2A03484", "9F0212000000012345", "9F0312000000000000", "9F3500", "5F3400", "9F101406010A03A00000",
        "8416A000000025010801", "9F0900", "9F1A03484", "95100000008000", SERIE_9F1E, "5000",
    ).joinToString(""), tags(LecturasDePrueba.amexChipVenta(importe)))

    @Test fun `k3 chip Mastercard lleva DUKPT`() {
        val l = LecturasDePrueba.mastercardChipVenta(importe)
        assertTrue(armado.necesitaDukpt(l))
        val b = venta(l)
        val card = b.getAsJsonObject("presentCardData")
        val cifrada = Dukpt.cifrarTrack2(Dukpt.llaveDeTransaccion(ipek, Dukpt.ksnCon(base, 7)), LecturasDePrueba.banda(LecturasDePrueba.PAN_MASTERCARD))
        assertEquals(cifrada, card.get("track2").asString)
        assertEquals(Dukpt.crc32(cifrada), card.get("track2Crc32").asString)
        assertEquals(7, b.getAsJsonObject("dukptData").get("realCounter").asInt)
        assertThrows(IllegalArgumentException::class.java) { armado.venta(id, importe, l, null, meses = null) }
    }

    /** El cuerpo entero, letra por letra, que salía antes de que existiera el chip. */
    @Test fun `k4 la misma lectura sin contacto arma el mismo cuerpo que hoy`() {
        val cuerpo = armado.venta(id, importe, chipCompleta.con(entrada = Entrada.SIN_CONTACTO, tags = mapOf(0x9F03 to "000000000000")), dukpt(), meses = null)
        val deHoy = """{"idMembership":"","posId":12345,"amount":123.45,"reference":"0f8fad5bd9cb469fa165b0867728950e","currency":"484","entryMode":"contactless","authentication":"signature",""" +
            """"presentCardData":{"track2Length":35,"cardholderName":"","emvTags":"9F2702809F2616A1B2C3D4E5F607189F3708A1B2C3D49F360400019C0200820420009F3306E0B8C89F34064403029A062612155F2A034849F02120000000123459F03120000000000009F3502225F3402019F101406010A03A000008414A00000000410109F090400029F1A03484951000000000009F1E20303030303030303030319F6E082070000050044D43",""" +
            """"bin":"555555","last4":"4444","data":"5555555555554444",""" +
            """"encryptedData":"96EB1E213357E35CDDA400E5EC6425D219D1204E06C20C3390E6D5492EBE450B","track2":"59ECA95E85437393F3B953FD2E49EA8E7D939C25B1F83D51","track2Crc32":"2BF6B879"},""" +
            """"dukptData":{"failedCounter":0,"realCounter":7,"serialKey":"FFFF9876543210E00007"}}"""
        assertEquals(deHoy, Buffer().also { cuerpo.comoRequestBody().writeTo(it) }.readUtf8())
    }

    @Test fun `k5 chip arma 9F1E con la serie de la identidad aunque la lectura no lo traiga`() {
        assertTrue(tags(LecturasDePrueba.mastercardChipVenta(importe)).contains(SERIE_9F1E))
        val t = tags(LecturasDePrueba.mastercardChipVenta(importe).con(tags = mapOf(0x9F1E to "4142434445")))
        assertTrue(t.contains(SERIE_9F1E)); assertFalse(t.contains("4142434445"))
    }

    /** Las tres marcas. Lo único que cambia por marca, además de su 84 y su BIN: la Amex va sin DUKPT y con el contador que copia su reverso. */
    @Test fun `k6 el cuerpo final de la lectura que la admision acepta trae 84 y su marca`() {
        for ((marca, lectura, esperado) in listOf(
            Triple(Marca.MASTERCARD, LecturasDePrueba.mastercardChipVenta(importe), "8414A0000000041010" to "555555"),
            Triple(Marca.VISA, LecturasDePrueba.visaChipVenta(importe), "8414A0000000031010" to "411111"),
            Triple(Marca.AMEX, LecturasDePrueba.amexChipVenta(importe), "8416A000000025010801" to "378282"),
        )) {
            val l = lectura.con(tags = mapOf(0x9F6E to "20700000")) // sólo existe sin contacto: aunque viniera, por chip no va
            assertEquals(
                Admision.Admitida(Combinacion(marca, Medio.PLASTICO, Entrada.CHIP, Operacion.VENTA)),
                TablaDeAdmision.evaluar(l, Operacion.VENTA, importe, Perfiles.MEDIDOS + Perfiles.CHIP),
            )
            val b = venta(l)
            assertEquals("$marca", listOf("chip", "pin"), listOf("entryMode", "authentication").map { b.get(it).asString })
            assertTrue("$marca", tags(l).contains(esperado.first)); assertFalse("$marca", tags(l).contains("9F6E"))
            assertEquals(esperado.second, b.getAsJsonObject("presentCardData").get("bin").asString)
            assertEquals("$marca", marca != Marca.AMEX, b.has("dukptData"))
            assertEquals("$marca", if (marca == Marca.AMEX) 1 else null, b.getAsJsonObject("plainData")?.get("realCounter")?.asInt)
        }
    }

    // ── Bloque 3: meses sin intereses ──

    private fun texto(c: CuerpoDeBlumon): String = Buffer().also { c.comoRequestBody().writeTo(it) }.readUtf8()

    /** El cuerpo entero de contado por chip, letra por letra, partido donde va el plazo (`k4` sólo congela el de sin contacto). */
    private val hastaElNip = """{"idMembership":"","posId":12345,"amount":123.45,"reference":"0f8fad5bd9cb469fa165b0867728950e","currency":"484","entryMode":"chip","authentication":"pin","""
    private val desdeLaTarjeta = """"presentCardData":{"track2Length":35,"cardholderName":"","emvTags":"9F2702809F2616A1B2C3D4E5F607189F3708A1B2C3D49F360400019C0200820420009F3306E0B8C89F34064403029A062612155F2A034849F02120000000123459F03120000000000009F3502225F3402019F101406010A03A000008414A00000000410109F090400029F1A03484951000000000009F1E203030303030303030303150044D43",""" +
        """"bin":"555555","last4":"4444","data":"5555555555554444",""" +
        """"encryptedData":"96EB1E213357E35CDDA400E5EC6425D219D1204E06C20C3390E6D5492EBE450B","track2":"59ECA95E85437393F3B953FD2E49EA8E7D939C25B1F83D51","track2Crc32":"2BF6B879"},""" +
        """"dukptData":{"failedCounter":0,"realCounter":7,"serialKey":"FFFF9876543210E00007"}}"""

    @Test fun `msi5 la venta a meses lleva promotion y todo lo demas igual`() {
        assertEquals(hastaElNip + desdeLaTarjeta, texto(armado.venta(id, importe, chipCompleta, dukpt(), meses = null)))
        for (meses in SolicitudDeVenta.PLAZOS) assertEquals(
            """$hastaElNip"promotion":{"firstPayment":0,"month":$meses,"planType":"no_interest"},$desdeLaTarjeta""",
            texto(armado.venta(id, importe, chipCompleta, dukpt(), meses)),
        )
    }

    /** El reverso de una venta a meses es el mismo que el de esa venta de contado. En una Amex, con el contador que Blumon busca. */
    @Test fun `msi6 ni el reverso ni la cancelacion llevan promotion`() {
        val amexPorChip = LecturasDePrueba.amexChipVenta(importe)
        for ((lectura, llaves) in listOf(chipCompleta to dukpt(), amexPorChip to null)) {
            val aTres = armado.venta(id, importe, lectura, llaves, 3)
            assertEquals(texto(armado.reverso(armado.venta(id, importe, lectura, llaves, meses = null))), texto(armado.reverso(aTres)))
            assertTrue("la venta congelada conserva la suya", json(aTres).has("promotion"))
            assertFalse(json(armado.cancelacion(id, importe, lectura, llaves)).has("promotion"))
        }
        val reverso = json(armado.reverso(armado.venta(id, importe, amexPorChip, null, 3)))
        assertFalse(reverso.has("promotion"))
        assertEquals(JsonObject().apply { addProperty("realCounter", 1) }, reverso.get("plainData"))
    }
}
