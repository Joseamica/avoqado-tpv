package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File

/** La misma tabla del SERVIDOR y de ANDROID. */
private val tabla: JsonObject by lazy {
    JsonParser.parseString(File("src/test/resources/descuentoAlCambiarDeCliente.json").readText()).asJsonObject
}

/** Un mediodía sin hora feliz, un día después de los casos: si algo decide con la hora de ahora, se nota. */
private const val AHORA = "2026-12-30T18:00:00Z"
internal const val EN_HORA_FELIZ = "2026-12-29T00:58:00Z"
private const val DESPUES = "2026-12-29T01:03:00Z"

private fun bajada(reglas: JsonElement, catalogAt: String) = AutomaticosGuardados("v", leerReglas(reglas)!!, catalogAt, "1", 0, 0)

private fun ponCon(vararg bajadas: AutomaticosGuardados, sucursal: String = "v") = PonAutomaticos(
    mockk { every { this@mockk.bajadas } returns bajadas.toList(); every { marcaDeSalida() } returns ReglasDeCaja.Marca("1", 0, 0) },
    mockk { every { getVenueId() } returns sucursal; every { getVenueTimezone() } returns "America/Mexico_City" },
)

/** El que decide de verdad, con las reglas de la tabla: A30 (30 %) y A5 ($2.50) del grupo A, B15 del B, C12 ($12) del C, G10 y HF generales. */
internal fun ponDeLaTabla() = ponCon(bajada(tabla["reglas"], AHORA))

/** hz:2eb4740a:D14: qué descuento le queda a un renglón al elegir, quitar o cambiar al cliente. */
class AlCambiarDeClienteTest {

    private val pon = ponDeLaTabla()

    @Before @After fun limpiar() = VenueTimeZone.invalidateCache()

    private fun cafe(agregadoEn: String? = DESPUES, baseCents: Long = 5000, piezas: Int = 1, catalogAt: String? = AHORA) =
        Agregado("cafe", "bebidas", 5000, catalogAt, agregadoEn, baseCents, piezas)

    private fun de(id: String, grupoId: String?, agregadoEn: String = DESPUES) = AutomaticoDelRenglon(id, id, 20.0, "vieja", agregadoEn, null, grupoId)

    private fun trae(automatico: AutomaticoDelRenglon?, quitado: Boolean = false, quitadas: Set<String> = emptySet()) =
        Decidido(automatico, quitado, quitadas)

    @Test
    fun `la tabla compartida, menos lo que se vende por peso`() {
        val casos = tabla.getAsJsonArray("casos").map { it.asJsonObject }
        val (porPeso, porPieza) = casos.partition { !it.getAsJsonObject("renglon")["gramos"].isJsonNull }
        println("La terminal no vende por peso, se saltan: ${porPeso.map { it["nombre"].asString }}")
        assertEquals("casos que corre la terminal", 20, porPieza.size)

        val producto = tabla.getAsJsonObject("producto")
        val distintos = porPieza.mapNotNull { caso ->
            val renglon = caso.getAsJsonObject("renglon")
            val hora = caso["hora"].asString
            val hoy = Decidido(
                automatico = caso["trae"].takeUnless { it.isJsonNull }?.asJsonObject?.let {
                    AutomaticoDelRenglon(
                        it["id"].asString, it["id"].asString, it["value"]?.asDouble ?: 0.0, "vieja", hora,
                        it["montoCents"]?.asInt, it["grupoId"].takeUnless { grupo -> grupo.isJsonNull }?.asString,
                    )
                },
                quitado = false,
                quitadas = caso.getAsJsonArray("quitadas").map { it.asString }.toSet(),
            )
            val queda = pon.alCambiarDeCliente(
                Agregado(
                    producto["id"].asString, producto["categoryId"].asString, producto["precioCents"].asLong, AHORA, hora,
                    renglon["baseCents"].asLong, renglon["piezas"].asInt,
                ),
                hoy,
                caso["grupo"].takeUnless { it.isJsonNull }?.asString,
            )
            val esperado = caso["queda"].takeUnless { it.isJsonNull }?.asString
            // Lo que se queda, se queda entero: con la firma con que ya viajó.
            val bien = queda.automatico?.id == esperado && queda.quitadas == hoy.quitadas && !queda.quitado &&
                (esperado != hoy.automatico?.id || queda == hoy)
            if (bien) null else "${caso["nombre"].asString}: $queda"
        }
        assertEquals(emptyList<String>(), distintos)
    }

    /** El SERVIDOR comprueba la regla a la hora en que se agregó el producto, no a la del cambio de cliente. */
    @Test
    fun `el que entra lleva su firma, su grupo y la hora en que se agrego el producto`() {
        assertEquals(
            trae(AutomaticoDelRenglon("A30", "Empleados", 30.0, "firma-A30", DESPUES, null, "A")),
            pon.alCambiarDeCliente(cafe(), trae(null), "A"),
        )
        assertEquals(
            trae(AutomaticoDelRenglon("C12", "\$12 menos en cafés", 0.0, "firma-C12", DESPUES, 1200, "C")),
            pon.alCambiarDeCliente(cafe(), trae(de("G10", null).copy(porcentaje = 10.0)), "C"),
        )
    }

    @Test
    fun `uno quitado de otro grupo se suelta y no regresa con ese grupo`() {
        val quitado = trae(de("A30", "A"), quitado = true, quitadas = setOf("HF"))

        assertEquals(trae(null, quitadas = setOf("HF", "A30")), pon.alCambiarDeCliente(cafe(), quitado, null))
        assertEquals(trae(null, quitadas = setOf("HF", "A30")), pon.alCambiarDeCliente(cafe(), quitado, "sin-reglas"))

        val conB = pon.alCambiarDeCliente(cafe(), quitado, "B")
        assertEquals("B15" to setOf("HF", "A30"), conB.automatico?.id to conB.quitadas)
        assertEquals("G10", pon.alCambiarDeCliente(cafe(), conB, "A").automatico?.id)
    }

    @Test
    fun `uno quitado sigue quitado si es de ese grupo, o si es general y el grupo no trae otro`() {
        val delGrupo = trae(de("A5", "A"), quitado = true)
        assertEquals(delGrupo, pon.alCambiarDeCliente(cafe(), delGrupo, "A"))

        val general = trae(de("HF", null), quitado = true)
        assertEquals(general, pon.alCambiarDeCliente(cafe(), general, null))
        assertEquals(general, pon.alCambiarDeCliente(cafe(), general, "sin-reglas"))
        val conA = pon.alCambiarDeCliente(cafe(), general, "A")
        assertEquals(Triple("A30", false, setOf("HF")), Triple(conA.automatico?.id, conA.quitado, conA.quitadas))
    }

    @Test
    fun `sin su hora usa la del descuento que traia, y sin ninguna la de ahora`() {
        for (sinHora in listOf(null, "ayer")) {
            val feliz = pon.alCambiarDeCliente(cafe(sinHora), trae(de("A30", "A", EN_HORA_FELIZ)), null)
            assertEquals("HF" to EN_HORA_FELIZ, feliz.automatico?.id to feliz.automatico?.agregadoEn)
            assertEquals(AHORA, pon.alCambiarDeCliente(cafe(sinHora), trae(null), "A").automatico?.agregadoEn)
        }
    }

    @Test
    fun `usa las reglas de la bajada del producto`() {
        fun una(id: String) = """[{"id":"$id","name":"x","customerGroupId":"A","porcentaje":10,"requiere":["GRUPO"],"scope":"ITEM","firma":"f"}]"""
        val dos = ponCon(bajada(JsonParser.parseString(una("nueva")), AHORA), bajada(JsonParser.parseString(una("vieja")), DESPUES))

        assertEquals("vieja", dos.alCambiarDeCliente(cafe(catalogAt = DESPUES), trae(null), "A").automatico?.id)
        assertEquals("nueva", dos.alCambiarDeCliente(cafe(catalogAt = null), trae(null), "A").automatico?.id)
    }

    @Test
    fun `sabe si el negocio tiene alguno para un grupo`() {
        val soloGenerales = JsonArray().apply { tabla.getAsJsonArray("reglas").filterNot { it.asJsonObject.has("customerGroupId") }.forEach(::add) }

        assertEquals(true, pon.hayDeGrupo())
        assertEquals(false, ponCon(bajada(soloGenerales, AHORA)).hayDeGrupo())
        assertEquals(false, ponCon().hayDeGrupo())
    }

    /** Sin con qué decidir, el del grupo se va con su cliente y el general se queda. */
    @Test
    fun `sin reglas, o con las de otra sucursal, solo se va el de otro grupo`() {
        for (nada in listOf(ponCon(), ponCon(bajada(tabla["reglas"], AHORA), sucursal = "otra"))) {
            assertEquals(trae(null), nada.alCambiarDeCliente(cafe(), trae(de("A30", "A")), null))
            assertEquals(trae(de("G10", null)), nada.alCambiarDeCliente(cafe(), trae(de("G10", null)), "A"))
        }
    }
}
