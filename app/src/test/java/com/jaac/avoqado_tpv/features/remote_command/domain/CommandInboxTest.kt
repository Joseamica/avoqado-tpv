package com.jaac.avoqado_tpv.features.remote_command.domain

import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.dto.PendingCommandDto
import com.jaac.avoqado_tpv.core.data.network.dto.toTpvCommand
import com.jaac.avoqado_tpv.features.remote_command.data.model.CommandResult
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandResultStatus
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * D665 r2: la bandeja de comandos se guarda en JSON y se relee en cada entrega. Un mismo comando que llega otra vez del
 * SERVIDOR (cada 60 s mientras espera) trae sus números como `LazilyParsedNumber`, y el guardado los devuelve como `Double`.
 * La identidad tiene que compararse por valor, no por el tipo de Java del número.
 */
class CommandInboxTest {

    private val guardado = mutableMapOf<String, String>()
    private val almacen = mockk<SecureStorage>(relaxed = true).also {
        every { it.getString(any(), any()) } answers { guardado[firstArg()] }
        every { it.putStringDurably(any(), any()) } answers { guardado[firstArg()] = secondArg(); Unit }
    }

    private fun delServidor(payloadJson: String) = PendingCommandDto(
        commandId = "cmd-1", correlationId = "corr-1", type = "MAINTENANCE_MODE",
        payload = JsonParser.parseString(payloadJson).asJsonObject, priority = "NORMAL", requiresPin = false,
        expiresAt = null, requestedBy = "sa", requestedByName = null, createdAt = Instant.now().toString(),
    ).toTpvCommand()!!

    @Test
    fun `P1 D665 el mismo comando con números no cambia de identidad al releerse del almacén`() {
        val payload = """{"_deliveryProtocol":2,"intentos":3,"monto":12.5,"reason":"rescate"}"""
        assertTrue(CommandInbox(almacen).remember(delServidor(payload)))
        // Otra entrega (otro proceso o el siguiente latido) relee la bandeja: los números vuelven como Double.
        assertTrue(CommandInbox(almacen).remember(delServidor(payload)))
        assertEquals(1, CommandInbox(almacen).pending().size)
    }

    @Test
    fun `P1 D665 la revisión de identidad sigue - el mismo id con otro contenido se rechaza`() {
        CommandInbox(almacen).remember(delServidor("""{"_deliveryProtocol":2,"intentos":3}"""))
        assertThrows(IllegalStateException::class.java) {
            CommandInbox(almacen).remember(delServidor("""{"_deliveryProtocol":2,"intentos":4}"""))
        }
    }

    // hz:c833ea6b:D1: lo guardado lo escribió otra versión de la app. Con R8 los campos quedaban como a, b, c, d; sin R8, con su nombre.

    private fun orden(id: String, tipo: String = "RESTART") =
        """{"commandId":"$id","correlationId":"corr","type":"$tipo","payload":{"motivo":"MOTOR_DE_COBRO"},"requiresPin":false,""" +
            """"priority":"HIGH","expiresAt":"2026-12-26T17:06:00Z","requestedBy":"sa"}"""

    private fun bandejaCon(json: String) = CommandInbox(almacen.also { guardado[LLAVE] = json })

    @Test
    fun `D1 lee lo que guardan hoy las terminales de los negocios`() {
        val bandeja = bandejaCon(
            """[{"a":${orden("sin-empezar")},"b":false,"d":false},{"a":${orden("a-medias")},"b":true,"d":false},""" +
                """{"a":${orden("hecho")},"b":true,"c":{"status":"SUCCESS","message":"ok"},"d":true}]""",
        )
        assertEquals(listOf("sin-empezar", "a-medias"), bandeja.pending().map { it.commandId })
        assertNull(bandeja.previousResult("sin-empezar"))
        assertEquals(TpvCommandResultStatus.FAILED, bandeja.previousResult("a-medias")!!.status)
        assertEquals("ok", bandeja.previousResult("hecho")!!.message)
    }

    @Test
    fun `D1 lee lo que guardo una copia sin compactar`() {
        val bandeja = bandejaCon(
            """[{"command":${orden("vieja")},"started":true,"result":{"status":"SUCCESS","message":"ok"},"acknowledged":false}]""",
        )
        assertEquals(listOf("vieja"), bandeja.pending().map { it.commandId })
        assertEquals("ok", bandeja.previousResult("vieja")!!.message)
        assertTrue(bandeja.remember(delServidor("""{"reason":"rescate"}""")))
        assertEquals(listOf("vieja", "cmd-1"), bandeja.pending().map { it.commandId })
    }

    /** Los nombres guardados no cambian entre versiones: si cambian, la terminal que se actualiza ya no entiende su bandeja. */
    @Test
    fun `D1 guarda siempre con los mismos nombres`() {
        val bandeja = CommandInbox(almacen)
        bandeja.remember(delServidor("""{"reason":"rescate"}"""))
        bandeja.begin("cmd-1")
        bandeja.complete("cmd-1", CommandResult.success("ok"))
        val fila = JsonParser.parseString(guardado.getValue(LLAVE)).asJsonArray.single().asJsonObject
        assertEquals(setOf("a", "b", "c", "d"), fila.keySet())
        assertEquals("cmd-1", fila["a"].asJsonObject["commandId"].asString)
        assertEquals("true SUCCESS false", "${fila["b"]} ${fila["c"].asJsonObject["status"].asString} ${fila["d"]}")
    }

    @Test
    fun `D1 una bandeja rota no deja a la terminal sin obedecer`() {
        for (roto in listOf("{esto no es json", "", "null", """{"a":1}""", """"texto"""")) {
            val bandeja = bandejaCon(roto)
            assertEquals(roto, emptyList<String>(), bandeja.pending().map { it.commandId })
            assertTrue(roto, bandeja.remember(delServidor("""{"reason":"rescate"}""")))
            assertEquals(roto, listOf("cmd-1"), bandeja.pending().map { it.commandId })
        }
    }

    /** Sin nada que diga qué orden era no hay a quién contestarle: se quita y se reporta. */
    @Test
    fun `D1 un renglon sin orden se quita y los demas siguen`() {
        val bandeja = bandejaCon("""[{"x":1},null,7,{"a":{}},{"a":${orden("buena")}}]""")
        assertEquals(listOf("buena"), bandeja.pending().map { it.commandId })
        // Quedó limpia: no se vuelve a reportar en cada latido.
        assertEquals(1, JsonParser.parseString(guardado.getValue(LLAVE)).asJsonArray.size())
    }

    /** El SERVIDOR no vuelve a mandar lo que ya autorizó: si se quitara callada, se quedaría esperando la respuesta para siempre. */
    @Test
    fun `D1 una orden que no se entiende se contesta y no se repite`() {
        val raras = mapOf(
            "tipo de otra versión" to """{"a":${orden("rara", tipo = "ORDEN_QUE_NO_EXISTE")}}""",
            "tipo de otra versión, nombre largo" to """{"command":${orden("rara", tipo = "ORDEN_QUE_NO_EXISTE")}}""",
            "sin fecha" to """{"a":{"commandId":"rara","type":"RESTART"},"b":true}""",
            "fecha rota" to """{"a":{"commandId":"rara","type":"RESTART","expiresAt":"ayer"}}""",
            "resultado de otra versión" to """{"a":${orden("rara")},"c":{"status":"OTRO"}}""",
            "resultado que es un número" to """{"a":${orden("rara")},"c":7}""",
            "resultado con otra forma" to """{"a":${orden("rara")},"c":{"status":"SUCCESS","data":"vieja"}}""",
        )
        for ((caso, fila) in raras) {
            val bandeja = bandejaCon("[$fila,{\"a\":${orden("buena")}}]")
            assertEquals(caso, listOf("rara", "buena"), bandeja.pending().map { it.commandId })
            assertEquals(caso, TpvCommandResultStatus.FAILED, bandeja.previousResult("rara")!!.status)
            assertNull(caso, bandeja.previousResult("buena"))
            bandeja.acknowledge("rara")
            assertEquals(caso, listOf("buena"), CommandInbox(almacen).pending().map { it.commandId })
        }
    }

    @Test
    fun `D1 una orden rara que ya se habia contestado no se contesta otra vez`() {
        val bandeja = bandejaCon("""[{"a":${orden("rara", tipo = "ORDEN_QUE_NO_EXISTE")},"d":true}]""")
        assertEquals(emptyList<String>(), bandeja.pending().map { it.commandId })
    }

    private companion object {
        const val LLAVE = "tpv_command_inbox"
    }
}
