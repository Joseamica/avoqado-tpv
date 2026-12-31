package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** Qué descuento automático toca (hz:3d4be3d8:D3). La ventana sale de la tabla que también corre el SERVIDOR: manda él. */
class AutomaticosDeCajaTest {

    private val zona = ZoneId.of("America/Mexico_City")
    private val ahora = Instant.parse("2026-10-02T23:00:00Z") // viernes, 17:00 en la Ciudad de México

    private fun regla(
        id: String = "r1",
        value: Double? = 10.0,
        montoCents: Int? = null,
        priority: Int = 0,
        scope: String = "ITEM",
        productIds: List<String> = emptyList(),
        categoryIds: List<String> = emptyList(),
        validFrom: String? = null,
        validUntil: String? = null,
        daysOfWeek: List<Int> = emptyList(),
        timeFrom: String? = null,
        timeUntil: String? = null,
        grupo: String? = null,
        porcentaje: Double? = null,
    ) = ReglaAutomatica(
        id = id, name = "Regla $id", value = value, montoCents = montoCents, priority = priority, scope = scope,
        productIds = productIds, categoryIds = categoryIds, validFrom = validFrom, validUntil = validUntil,
        daysOfWeek = daysOfWeek, timeFrom = timeFrom, timeUntil = timeUntil, firma = "firma-$id",
        customerGroupId = grupo, porcentaje = porcentaje,
    )

    private fun elegida(
        vararg reglas: ReglaAutomatica, producto: String = "p1", categoria: String? = "c1", precioCents: Long = 5000, grupo: String? = null,
    ) = AutomaticosDeCaja.elegir(reglas.toList(), producto, categoria, precioCents, ahora, zona, grupo)?.id

    @Test
    fun `la ventana de dias y horas contesta igual que el SERVIDOR`() {
        val casos = JsonParser.parseString(File("src/test/resources/ventanaDeDescuento.json").readText()).asJsonArray
        assertTrue("La tabla llegó con ${casos.size()} casos", casos.size() >= 30)

        fun JsonElement.textoONulo(): String? = takeUnless { it.isJsonNull }?.asString

        val distintos = casos.map { it.asJsonObject }.filter { caso ->
            val r = caso.getAsJsonObject("regla")
            val vigente = AutomaticosDeCaja.vigente(
                regla(
                    daysOfWeek = r.getAsJsonArray("daysOfWeek").map { it.asInt },
                    timeFrom = r.get("timeFrom").textoONulo(),
                    timeUntil = r.get("timeUntil").textoONulo(),
                ),
                Instant.parse(caso.get("instanteUtc").asString),
                VenueTimeZone.zona(caso.get("zona").asString),
            )
            vigente != caso.get("vigente").asBoolean
        }.map { it.get("caso").asString }

        assertEquals(emptyList<String>(), distintos)
    }

    @Test
    fun `la vigencia incluye sus dos extremos`() {
        fun vigente(validFrom: String? = null, validUntil: String? = null) =
            AutomaticosDeCaja.vigente(regla(validFrom = validFrom, validUntil = validUntil), ahora, zona)

        assertTrue(vigente())
        assertTrue(vigente(validFrom = "2026-10-02T23:00:00.000Z", validUntil = "2026-10-02T23:00:00.000Z"))
        assertEquals(false, vigente(validFrom = "2026-10-02T23:00:00.001Z"))
        assertEquals(false, vigente(validUntil = "2026-10-02T22:59:59.999Z"))
    }

    @Test
    fun `una fecha de vigencia ilegible deja precio completo`() {
        assertNull(elegida(regla(validFrom = "ayer")))
        assertNull(elegida(regla(validUntil = "31/12/2026")))
        assertNull(elegida(regla(validUntil = "")))
    }

    @Test
    fun `por producto cubre los de su lista, y vacia cubre todos`() {
        assertEquals("r1", elegida(regla(productIds = listOf("p1"))))
        assertNull(elegida(regla(productIds = listOf("p2"))))
        assertEquals("r1", elegida(regla(), categoria = null))
    }

    @Test
    fun `por categoria cubre las de su lista, y un producto sin categoria solo entra con lista vacia`() {
        val deC1 = regla(scope = "CATEGORY", categoryIds = listOf("c1"))
        assertEquals("r1", elegida(deC1))
        assertNull(elegida(deC1, categoria = "c2"))
        assertNull(elegida(deC1, categoria = null))
        assertEquals("r1", elegida(regla(scope = "CATEGORY"), categoria = null))
    }

    @Test
    fun `un alcance que la caja no conoce no se pone solo`() {
        assertNull(elegida(regla(scope = "ORDER")))
    }

    @Test
    fun `gana la prioridad mayor aunque descuente menos`() {
        val menor = regla(id = "a", value = 50.0, priority = 1)
        val mayor = regla(id = "b", value = 5.0, priority = 2)
        assertEquals("b", elegida(menor, mayor))
        assertEquals("b", elegida(mayor, menor))
    }

    @Test
    fun `a igual prioridad gana el porcentaje mayor`() {
        val diez = regla(id = "a", value = 10.0)
        val veinte = regla(id = "b", value = 20.0)
        assertEquals("b", elegida(diez, veinte))
        assertEquals("b", elegida(veinte, diez))
    }

    @Test
    fun `a igual prioridad y porcentaje gana el id menor`() {
        val a = regla(id = "a")
        val b = regla(id = "b")
        assertEquals("a", elegida(a, b))
        assertEquals("a", elegida(b, a))
    }

    /** Tabla `rebajaDelAutomatico.json`, la misma del SERVIDOR y de ANDROID: gana la que más le rebaja a una pieza de ese precio. */
    @Test
    fun `entre un porcentaje y un monto gana la misma que en el SERVIDOR, lleguen en el orden que lleguen`() {
        val casos = JsonParser.parseString(File("src/test/resources/rebajaDelAutomatico.json").readText()).asJsonObject.getAsJsonArray("gana")
        assertTrue("La tabla llegó con ${casos.size()} casos", casos.size() >= 8)

        casos.map { it.asJsonArray }.forEach { caso ->
            val reglas = caso[1].asJsonArray.map { it.asJsonObject }.map {
                regla(id = it["id"].asString, value = it["value"]?.asDouble, montoCents = it["montoCents"]?.asInt, priority = it["priority"].asInt)
            }
            listOf(reglas, reglas.reversed()).forEach {
                assertEquals("$caso", caso[2].asString, elegida(*it.toTypedArray(), precioCents = caso[0].asLong))
            }
        }
    }

    @Test
    fun `un precio grande se compara sin desbordarse`() {
        // $300,000.00: el 20 % son $60,000 contra $1. En 32 bits, ese 20 % saldría negativo.
        assertEquals("b", elegida(regla(id = "a", value = null, montoCents = 100), regla(id = "b", value = 20.0), precioCents = 30_000_000))
    }

    @Test
    fun `dos porcentajes que se firman igual empatan y gana el id menor`() {
        assertEquals("a", elegida(regla(id = "a", value = 10.001), regla(id = "b", value = 10.004)))
    }

    /** hz:2eb4740a:D14 */
    @Test
    fun `la de un grupo solo cuenta para ese grupo, y ahi compite como cualquiera`() {
        fun deEmpleados(id: String, porciento: Double, priority: Int = 0) =
            regla(id = id, value = null, porcentaje = porciento, grupo = "empleados", priority = priority)
        val general = regla(id = "general", value = 20.0)
        val treinta = deEmpleados("treinta", 30.0)

        assertEquals("general", elegida(treinta, general))
        assertEquals("general", elegida(treinta, general, grupo = "socios"))
        assertNull(elegida(treinta))
        assertEquals("treinta", elegida(general, treinta, grupo = "empleados"))
        assertEquals("general", elegida(general, deEmpleados("quince", 15.0), grupo = "empleados"))
        assertEquals("quince", elegida(general, deEmpleados("quince", 15.0, priority = 1), grupo = "empleados"))
    }

    @Test
    fun `la que no toca ahora o no cubre el producto no le gana a la que si`() {
        val si = regla(id = "si", value = 5.0)
        val fueraDeHora = regla(id = "hora", value = 90.0, priority = 9, timeFrom = "09:00", timeUntil = "10:00")
        val deOtroProducto = regla(id = "otro", value = 90.0, priority = 9, productIds = listOf("p2"))
        assertEquals("si", elegida(fueraDeHora, si, deOtroProducto))
        assertNull(elegida(fueraDeHora, deOtroProducto))
        assertNull(elegida())
    }
}
