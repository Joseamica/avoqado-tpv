package com.jaac.avoqado_tpv.features.authentication.data.local

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.authentication.data.dto.AuthResponseDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.StaffMemberDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.VenueInfoDto
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** hz:5930cb52:D1: a quién reconoce esta terminal cuando no hay internet. */
class PersonasRecordadasTest {

    private val disco = mutableMapOf<String, String>()
    private val almacen = mockk<SecureStorage> {
        every { getString(any(), any()) } answers { disco[firstArg()] ?: secondArg() }
        every { putStringDurably(any(), any()) } answers { disco[firstArg()] = secondArg() }
    }
    private var reloj = 1_800_000_000_000L
    private val dia = 24 * 60 * 60 * 1000L

    /** Otra instancia sobre el mismo disco: la app que se volvió a abrir. */
    private fun abrir() = PersonasRecordadas(almacen).also { it.ahora = { reloj } }
    private val personas = abrir()

    private fun entrada(staffId: String, venueId: String = "venue-1", token: String = "token-$staffId") = AuthResponseDto(
        accessToken = token, refreshToken = "refresh-$staffId", expiresIn = 2_592_000, tokenType = "Bearer",
        staffId = staffId, venueId = venueId, role = "WAITER", permissions = null,
        staff = StaffMemberDto(staffId, "Ana", "Ruiz", "ana@correo.mx", "5512345678", null, "https://foto", true),
        venue = VenueInfoDto(venueId, "Negocio", null, null, null, null, "ACTIVE"),
        correlationId = "c", issuedAt = "2026-12-29T00:00:00Z", pinVersion = "sv-$staffId:1",
    )

    /** Entra con internet y baja su lista. */
    private fun entra(staffId: String, pin: String, venueId: String = "venue-1", token: String = "token-$staffId") {
        personas.recordar(personas.comprobacion(pin), entrada(staffId, venueId, token))
        personas.permisosDeHoy(venueId, staffId, listOf("orders:read"), "WAITER", personas.turno())
    }

    private fun quien(pin: String, venueId: String = "venue-1") = abrir().let { it.de(venueId, it.comprobacion(pin)) }

    @Test
    fun `P1 reconoce a quien ya entro con su PIN y a nadie mas`() {
        entra("ana", "1234")
        entra("beto", "5678")

        assertEquals("token-ana", quien("1234")?.entrada?.accessToken)
        assertEquals("token-beto", quien("5678")?.entrada?.accessToken)
        assertEquals(listOf("orders:read"), quien("1234")?.permisos)
        assertNull(quien("0000"))
    }

    @Test
    fun `P1 en otra sucursal no vale`() {
        entra("ana", "1234")
        assertNull(quien("1234", venueId = "venue-2"))
    }

    @Test
    fun `P1 vale 30 dias desde que entro con internet`() {
        entra("ana", "1234")
        reloj += 30 * dia - 60_000
        assertNotNull(quien("1234"))
        reloj += 60_001
        assertNull(quien("1234"))
    }

    @Test
    fun `P1 el PIN no queda escrito, ni el correo ni el telefono`() {
        entra("ana", "1234")
        val guardado = disco.values.joinToString()
        listOf("\"1234\"", "ana@correo.mx", "5512345678", "https://foto").forEach { assertFalse(it, it in guardado) }
    }

    @Test
    fun `P1 un PIN que pasa a otra persona deja de abrir a la primera`() {
        entra("ana", "1234")
        entra("beto", "1234")
        assertEquals("beto", quien("1234")?.entrada?.staffId)
        assertEquals(1, personas.todas("venue-1").size)
    }

    @Test
    fun `P1 quien cambia de PIN ya no entra con el viejo`() {
        entra("ana", "1234")
        entra("ana", "4321")
        assertNull(quien("1234"))
        assertNotNull(quien("4321"))
    }

    @Test
    fun `P1 la lista de hoy cambia solo a esa persona y no le alarga los 30 dias`() {
        entra("ana", "1234")
        entra("beto", "5678")
        reloj += 29 * dia
        personas.permisosDeHoy("venue-1", "ana", listOf("tpv-payments:create"), "CASHIER", personas.turno())

        assertEquals(listOf("tpv-payments:create"), quien("1234")?.permisos)
        assertEquals("CASHIER", quien("1234")?.entrada?.role)
        assertEquals(listOf("orders:read"), quien("5678")?.permisos)
        reloj += dia + 1
        assertNull(quien("1234"))
    }

    @Test
    fun `P1 una lista vacia es que la dieron de baja, se olvida`() {
        entra("ana", "1234")
        personas.permisosDeHoy("venue-1", "ana", emptyList(), "WAITER", personas.turno())
        assertNull(quien("1234"))
    }

    @Test
    fun `P1 si se cae la red antes de bajar su lista, conserva la de la vez pasada`() {
        entra("ana", "1234")
        personas.recordar(personas.comprobacion("1234"), entrada("ana", token = "nueva"))
        assertEquals("nueva", quien("1234")?.entrada?.accessToken)
        assertEquals(listOf("orders:read"), quien("1234")?.permisos)
    }

    @Test
    fun `P1 confirmar, con otra version del PIN o sin permisos se olvida, y si sigue igual se queda con lo de hoy`() {
        entra("ana", "1111"); entra("beto", "2222"); entra("caro", "3333")
        personas.confirmar("token-ana", "sv-ana:2", listOf("orders:read"), "WAITER", personas.turno())
        personas.confirmar("token-beto", "sv-beto:1", emptyList(), "WAITER", personas.turno())
        personas.confirmar("token-caro", "sv-caro:1", listOf("tpv-payments:create"), "CASHIER", personas.turno())

        assertNull(quien("1111"))
        assertNull(quien("2222"))
        assertEquals(listOf("tpv-payments:create"), quien("3333")?.permisos)
        assertEquals("CASHIER", quien("3333")?.entrada?.role)
    }

    @Test
    fun `P1 una respuesta vieja no pisa a quien ya volvio a entrar con internet`() {
        entra("ana", "1234", token = "vieja")
        entra("ana", "1234", token = "nueva")
        personas.confirmar("vieja", "sv-ana:1", listOf("tpv-payments:create"), "CASHIER", personas.turno())
        personas.confirmar("vieja", "sv-ana:9", listOf("tpv-payments:create"), "CASHIER", personas.turno())
        assertEquals(listOf("orders:read"), quien("1234")?.permisos)
    }

    @Test
    fun `P1 entre Inicio y el latido manda la consulta que empezo despues, y un PIN cambiado se olvida igual`() {
        entra("ana", "1234"); entra("beto", "5678")
        val delLatido = personas.turno()
        val deInicio = personas.turno()
        val nueva = listOf("orders:read", "tpv-payments:create")
        personas.permisosDeHoy("venue-1", "ana", nueva, "CASHIER", deInicio)
        personas.confirmar("token-ana", "sv-ana:1", listOf("orders:read"), "WAITER", delLatido)
        assertEquals(nueva, quien("1234")?.permisos)
        assertEquals("CASHIER", quien("1234")?.entrada?.role)
        personas.confirmar("token-ana", "sv-ana:2", listOf("orders:read"), "WAITER", delLatido)
        assertNull(quien("1234"))

        personas.confirmar("token-beto", "sv-beto:1", nueva, "CASHIER", deInicio)
        personas.permisosDeHoy("venue-1", "beto", listOf("orders:read"), "WAITER", delLatido)
        personas.permisosDeHoy("venue-1", "beto", emptyList(), "WAITER", delLatido) // una baja vieja, ya deshecha
        assertEquals(nueva, quien("5678")?.permisos)
    }

    @Test
    fun `guardada con un SERVIDOR sin version, se queda con la primera que llega`() {
        personas.recordar(personas.comprobacion("1234"), entrada("ana").copy(pinVersion = null))
        personas.confirmar("token-ana", null, listOf("orders:read"), "WAITER", personas.turno())
        personas.confirmar("token-ana", "sv-ana:4", listOf("orders:read"), "WAITER", personas.turno())
        assertEquals("sv-ana:4", quien("1234")?.entrada?.pinVersion)
        personas.confirmar("token-ana", "sv-ana:5", listOf("orders:read"), "WAITER", personas.turno())
        assertNull(quien("1234"))
    }

    @Test
    fun `olvidar una sesion que ya no esta no toca a quien volvio a entrar`() {
        entra("ana", "1234", token = "vieja")
        entra("ana", "1234", token = "nueva")
        personas.olvidar("vieja")
        assertEquals("nueva", quien("1234")?.entrada?.accessToken)
        personas.olvidar("nueva")
        assertNull(quien("1234"))
    }

    @Test
    fun `olvidar un PIN, a una persona o a todas`() {
        entra("ana", "1111"); entra("beto", "2222"); entra("caro", "3333"); entra("dani", "4444")
        personas.olvidarPin(personas.comprobacion("1111"))
        personas.olvidarA("venue-1", "beto")
        assertEquals(listOf("caro", "dani"), personas.todas("venue-1").map { it.entrada.staffId })
        personas.olvidarTodas()
        assertEquals(emptyList<PersonaRecordada>(), personas.todas("venue-1"))
    }

    @Test
    fun `P1 tras tres PIN desconocidos hay que esperar 30 segundos, tambien si reabren la app`() {
        repeat(2) { personas.fallo() }
        assertFalse(personas.debeEsperar())
        personas.fallo()
        assertTrue(abrir().debeEsperar())
        reloj += 30_000
        assertFalse(abrir().debeEsperar())
        repeat(2) { personas.fallo() } // la cuenta empezó otra vez
        assertFalse(personas.debeEsperar())
    }

    @Test
    fun `entrar bien borra la cuenta de fallos`() {
        repeat(2) { personas.fallo() }
        personas.acierto()
        repeat(2) { personas.fallo() }
        assertFalse(personas.debeEsperar())
    }

    @Test
    fun `un reloj que se atraso un dia no deja a nadie esperando`() {
        repeat(3) { personas.fallo() }
        reloj -= dia
        assertFalse(personas.debeEsperar())
    }

    @Test
    fun `P1 recuerda a todas las que entraron en 30 dias, no solo a las ultimas, y suelta a las vencidas`() {
        repeat(60) { entra("p$it", "%04d".format(it)) }
        assertEquals((0..59).map { "p$it" }, personas.todas("venue-1").map { it.entrada.staffId })
        reloj += 30 * dia
        entra("ana", "9999")
        assertFalse(disco.values.any { "token-p" in it })
    }

    @Test
    fun `P1 una ficha a la que le falta algo no impide entrar ni que se recuerde a las demas`() {
        entra("ana", "1111"); entra("beto", "2222")
        val llave = disco.keys.first { "token-ana" in disco.getValue(it) }
        val sano = JsonParser.parseString(disco.getValue(llave)).asJsonObject
        for (falta in listOf<(JsonObject) -> Unit>({ it.remove("pin") }, { it.remove("entrada") }, { it.getAsJsonObject("entrada").remove("staffId") }, { it.getAsJsonObject("entrada").remove("staff") })) {
            disco[llave] = sano.deepCopy().also { falta(it.getAsJsonArray("personas")[0].asJsonObject) }.toString()
            assertNull(quien("1111"))
            assertNotNull(quien("2222"))
            entra("caro", "3333")
            assertNotNull(quien("3333"))
        }
    }

    @Test
    fun `lo guardado que no se puede leer es que no conoce a nadie, y se puede volver a guardar`() {
        entra("ana", "1234")
        disco.keys.toList().forEach { disco[it] = "{roto" }
        assertNull(quien("1234"))
        assertFalse(personas.debeEsperar())
        entra("ana", "1234")
        assertNotNull(quien("1234"))
    }

    @Test
    fun `si el almacen falla no truena la entrada`() {
        every { almacen.putStringDurably(any(), any()) } throws IllegalStateException("disco lleno")
        entra("ana", "1234")
        personas.fallo()
        every { almacen.getString(any(), any()) } throws SecurityException("llave perdida")
        assertNull(quien("1234"))
        assertFalse(personas.debeEsperar())
    }
}
