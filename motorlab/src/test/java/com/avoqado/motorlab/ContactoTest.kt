package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.CampoDelBanco.Falta
import com.avoqado.cobropropio.dominio.CampoDelBanco.Invalido
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.TipoDeCriptograma
import com.avoqado.cobropropio.dominio.entrega
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.OnlineResult
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import com.paxsz.module.emv.xmlparam.entity.contact.EmvAid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Bloque 2 (chip con NIP) · la costura del contacto: lo que se le arma al chip con la respuesta del banco, qué criptograma vale y,
 * leyendo el fuente, que la PAX de verdad la cumple (lo nativo no corre en la JVM). Datos inventados: [ARPC_DE_MENTIRA] y compañía.
 */
class ContactoTest {

    private val terminal = File("src/lector/java/com/avoqado/motorlab/PaxDeLaTerminal.kt").readText()

    /** El método completo, desde su firma hasta la línea en blanco que lo separa del siguiente. */
    private fun metodo(nombre: String): String {
        val firma = "override fun $nombre("
        assertTrue("PaxDeLaTerminal no sobreescribe $nombre", firma in terminal)
        return firma + terminal.substringAfter(firma).substringBefore("\n\n")
    }

    private fun assertSinCampos(rsp: IssuerRspData) {
        assertEquals(OnlineResult.ONLINE_FAILED.toByte(), rsp.onlineResult)
        assertEquals(0, rsp.respCode.size + rsp.authCode.size + rsp.authData.size + rsp.script.size)
    }

    /**
     * Los tres valores de `emv_param.json` › México en el AAR de producción (Visa, Mastercard y Amex); el de pruebas trae E0B8C8 en los tres.
     * El 0x40 del segundo byte es «NIP en línea»: con él, una Visa con el NIP bloqueado salía «No se cobró» sin decir por qué.
     */
    @Test fun `el contacto no ofrece NIP en linea ni saltarse el NIP aunque el AAR lo declare`() {
        val aids = listOf(0xF8, 0xB8, 0xB0).mapTo(ArrayList()) {
            EmvAid().apply {
                terminalCapability = byteArrayOf(0xE0.toByte(), it.toByte(), 0xC8.toByte())
                bypassPINEntry = 1
                subsequentBypassPINEntry = 1
            }
        }
        val listos = sinNipEnLinea(aids)
        assertEquals(listOf("E0B8C8", "E0B8C8", "E0B0C8"), listos.map { a -> a.terminalCapability.joinToString("") { "%02X".format(it) } })
        assertTrue(listos.all { it.bypassPINEntry == 0 && it.subsequentBypassPINEntry == 0 })
    }

    @Test fun `prepararContacto le pasa al kernel la lista sin NIP en linea`() {
        assertTrue(".setEmvAidList(sinNipEnLinea(p.getEmvAidList(CountryConstants.MEX)))" in metodo("prepararContacto"))
    }

    @Test fun `p10c issuerRsp de una aprobada completa lleva 8A 89 y 91`() {
        val r = RespuestaDelBanco.Aprobada(Presente("00"), Presente(AUTORIZACION_DE_MENTIRA), Presente(ARPC_DE_MENTIRA))
        val rsp = issuerRspDe(r, r.entrega())
        assertEquals(OnlineResult.ONLINE_APPROVE.toByte(), rsp.onlineResult)
        assertEquals("3030", hex(rsp.respCode))
        assertEquals(AUTORIZACION_DE_MENTIRA, String(rsp.authCode, Charsets.US_ASCII))
        assertEquals("${ARPC_DE_MENTIRA}3030", hex(rsp.authData)) // 91 = ARPC + 8A, como el SDK
        assertEquals(0, rsp.script.size)
        // La autorización que falta se permite: el 89 no se carga y lo demás va igual.
        val sinAutorizacion = RespuestaDelBanco.Aprobada(Presente("00"), Falta, Presente(ARPC_DE_MENTIRA))
        val sin89 = issuerRspDe(sinAutorizacion, sinAutorizacion.entrega())
        assertEquals(OnlineResult.ONLINE_APPROVE.toByte(), sin89.onlineResult)
        assertEquals(0, sin89.authCode.size)
        assertEquals("${ARPC_DE_MENTIRA}3030", hex(sin89.authData))
    }

    @Test fun `p10d sin arpc va aprobada sin 91 y dato invalido o sin respuesta van como ONLINE_FAILED sin campos`() {
        val sinArpc = RespuestaDelBanco.Aprobada(Presente("00"), Presente(AUTORIZACION_DE_MENTIRA), Falta)
        assertEquals(EntregaAlChip.SIN_ARPC, sinArpc.entrega())
        val rsp = issuerRspDe(sinArpc, sinArpc.entrega())
        assertEquals(OnlineResult.ONLINE_APPROVE.toByte(), rsp.onlineResult)
        assertEquals("3030", hex(rsp.respCode))
        assertEquals(AUTORIZACION_DE_MENTIRA, String(rsp.authCode, Charsets.US_ASCII))
        assertEquals(0, rsp.authData.size)
        listOf(
            RespuestaDelBanco.Aprobada(Presente("00"), Presente(AUTORIZACION_DE_MENTIRA), Invalido),
            RespuestaDelBanco.Aprobada(Falta, Presente(AUTORIZACION_DE_MENTIRA), Presente(ARPC_DE_MENTIRA)),
            RespuestaDelBanco.Rechazada(Falta),
            RespuestaDelBanco.SinRespuesta,
        ).forEach { assertSinCampos(issuerRspDe(it, it.entrega())) }
    }

    @Test fun `p10e un rechazo va ONLINE_DENIAL con su 8A`() {
        val r = RespuestaDelBanco.Rechazada(Presente("05"))
        val rsp = issuerRspDe(r, r.entrega())
        assertEquals(OnlineResult.ONLINE_DENIAL.toByte(), rsp.onlineResult)
        assertEquals("3035", hex(rsp.respCode))
        assertEquals(0, rsp.authCode.size + rsp.authData.size + rsp.script.size)
    }

    @Test fun `p10g criptograma solo da TC o AAC`() {
        fun de(ac: Int, ret: Int = RetCode.EMV_OK) = completadoDe(ret, ac, null).criptograma
        assertEquals(TipoDeCriptograma.TC, de(ACType.AC_TC))
        assertEquals(TipoDeCriptograma.AAC, de(ACType.AC_AAC))
        assertNull(de(ACType.AC_ARQC))
        assertNull(de(99))
        assertNull("si la llamada falló, su criptograma no vale", de(ACType.AC_TC, ret = -11))
    }

    /** Sin sobreescribir nada, el contacto no se prepara y lo que necesita un chip armado truena: nunca se arma solo. */
    @Test fun `por omision el contacto nunca arma el chip`() {
        val pax = object : Pax {
            override fun preparar(importeCentavos: Long, operacion: Operacion) = 0
            override fun sondear(esperaMs: Long) = Sondeo.VENCIO
            override fun pararSondeo() = Unit
            override fun leerConElKernel() = Kernel(null, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_NO_CVM)
            override fun tag(tag: Int): ByteArray? = null
            override fun cerrarPicc() = Unit
        }
        assertFalse(pax.ranuraOcupada())
        assertEquals(-1, pax.prepararContacto(2_550L))
        val medicion = Medicion(1, ModoDeSondeo.CHIP, ModoDeCierre.BANCO_NO_CONTESTO, t0 = 0, tope = 1)
        listOf<() -> Any?>(
            { pax.sondearAmbos(1) },
            { pax.sondearRanura(1) },
            { pax.leerChip(OyenteDeMedicion(medicion, { 0L }) { _, _ -> }) },
            { pax.tagDelChip(0x95) },
            { pax.cargarRespuesta(IssuerRspData()) },
            { pax.segundaGeneracion(IssuerRspData()) { true } },
        ).forEach { assertEquals("sin chip", assertThrows(IllegalStateException::class.java) { it() }.message) }
    }

    /** Un método de [Pax] sin sobreescribir en la PAX de verdad se quedaría con el cuerpo por omisión, sin que nada lo avise. */
    @Test fun `p3a PaxDeLaTerminal sobreescribe cada metodo del contacto`() {
        val nombres = Pax::class.java.declaredMethods.map { it.name }.filter { '$' !in it }
        assertTrue(nombres.toString(), "segundaGeneracion" in nombres && "ranuraOcupada" in nombres)
        nombres.forEach { metodo(it) }
    }

    /** Lo nativo no corre aquí: si pidiera `ICC_PICC`, la antena se prendería a meses y nadie más lo notaría. */
    @Test fun `msi24 a meses PaxDeLaTerminal sondea solo la ranura`() {
        val cuerpo = metodo("sondearRanura")
        assertTrue(cuerpo, "EReaderType.ICC," in cuerpo)
    }

    @Test fun `p3c la segunda generacion usa el onlineResult y el script de la rsp que recibe`() {
        val cuerpo = metodo("segundaGeneracion")
        assertTrue(cuerpo, cuerpo.startsWith("override fun segundaGeneracion(rsp: IssuerRspData"))
        val llamada = "EMVApi.EMVCompleteTrans(rsp.onlineResult.toInt(), rsp.script, rsp.script.size, "
        assertTrue(cuerpo, llamada in cuerpo)
        val comprobacion = "if (!antesDeLlamar()) return null"
        assertTrue("sin el sí de la última comprobación no hay llamada", cuerpo.indexOf(comprobacion) in 0 until cuerpo.indexOf(llamada))
        assertEquals("una sola segunda generación en el archivo", 1, terminal.split("EMVCompleteTrans(").size - 1)
        assertFalse("no arma otra respuesta", "IssuerRspData(" in terminal)
    }

    /**
     * N81: con el `0` que pone PAX, la verde sin números deja la marca «no se tecleó el NIP» y un NIP bueno después ya no la quita. Los largos
     * nuestros valen porque van después de los suyos: si PAX los pusiera también al leer, volvería el `0` y esto tiene que tronar.
     * N83: y porque el aparato ya está registrado: sin él se pierden callados y la primera tarjeta del proceso va con el `0`.
     */
    @Test fun `p3d el teclado del NIP no acepta la verde sin numeros`() {
        val cuerpo = metodo("prepararContacto")
        val nuestra = "EMVCallback.EMVSetPCIModeParam(1, \"${(4..12).joinToString(",")}\".toByteArray(), 60_000)"
        assertTrue(cuerpo, cuerpo.indexOf(".preTransProcess(") in 0 until cuerpo.indexOf(nuestra))
        val aparato = cuerpo.indexOf("DeviceManager.getInstance().setIDevice(DeviceImplNeptune.getInstance())")
        val aTiempo = cuerpo.indexOf("iniciar()") in 0 until aparato && aparato < cuerpo.indexOf(".preTransProcess(")
        assertTrue("el aparato no se registra entre iniciar() y preTransProcess:\n$cuerpo", aTiempo)

        val dePax = File("../emv/src/main/java/com/paxsz/module/emv/process/contact/EmvProcess.java").readText()
        assertEquals("PAX configura el teclado una sola vez", 1, dePax.split("EMVSetPCIModeParam(").size - 1)
        val preparacion = dePax.substringAfter("public int preTransProcess(").substringBefore("\n    }")
        assertTrue("PAX ya no lo configura en preTransProcess", "EMVSetPCIModeParam(" in preparacion)
    }

    @Test fun `p7a PaxDeLaTerminal inicia antes de tocar la ranura`() {
        for (nombre in listOf("ranuraOcupada", "prepararContacto", "cerrarIcc", "tagDelChip")) {
            val cuerpo = metodo(nombre)
            val toca = Regex("AppManager|EmvProcess").find(cuerpo)?.range?.first ?: -1
            assertTrue("$nombre no toca la PAX", toca >= 0)
            assertTrue("$nombre no inicia antes de tocar la PAX", cuerpo.indexOf("iniciar()") in 0 until toca)
        }
    }
}
