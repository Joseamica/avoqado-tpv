package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** La cuenta y las palabras del descuento automático de un renglón (hz:2eb4740a:D13 y D14). Los centavos son los de ANDROID y el SERVIDOR. */
class AutomaticoDelRenglonTest {

    private fun auto(porcentaje: Double = 15.0, id: String = "regla-1", nombre: String = "Hora feliz") =
        AutomaticoDelRenglon(id, nombre, porcentaje, "firma-1", "2026-12-29T00:30:00Z")

    /** Pesos por pieza (D14): el % va en 0. */
    private fun monto(centavos: Int, nombre: String = "Cafés") = auto(porcentaje = 0.0, nombre = nombre).copy(montoCents = centavos)

    private fun comprobar(vararg casos: Triple<Long, Double, Long>) = casos.forEach { (base, porcentaje, centavos) ->
        assertEquals("$base x $porcentaje %", centavos, auto(porcentaje).rebajaCents(base, piezas = 1))
    }

    @Test
    fun `la rebaja se redondea al centavo y no se desborda`() = comprobar(
        Triple(5_000L, 20.0, 1_000L), Triple(3_333L, 12.5, 417L), Triple(100L, 0.01, 0L), Triple(100L, 99.5, 100L),
        Triple(5_000_000_000L, 20.0, 1_000_000_000L),
    )

    /** La tabla que también corren el SERVIDOR y ANDROID: [regla, base, piezas, gramos, rebaja]. Con gramos no aplica: la terminal no vende por peso. */
    @Test
    fun `la rebaja de cada renglon es la de la tabla de las tres apps`() {
        val filas = JsonParser.parseString(File("src/test/resources/rebajaDelAutomatico.json").readText()).asJsonObject.getAsJsonArray("rebaja")
            .map { it.asJsonArray }.filter { it[3].isJsonNull }
        assertTrue("La tabla llegó con ${filas.size} filas sin peso", filas.size >= 7)

        for (fila in filas) {
            val regla = fila[0].asJsonObject
            val automatico = auto(regla["value"]?.asDouble ?: 0.0).copy(montoCents = regla["montoCents"]?.asInt)
            assertEquals("$fila", fila[4].asLong, automatico.rebajaCents(fila[1].asLong, fila[2].asInt))
        }
    }

    @Test
    fun `un monto enorme no da la vuelta y nunca baja de cero`() {
        assertEquals(1_500_000_000_000L, monto(1_500_000_000).rebajaCents(9_000_000_000_000L, piezas = 1_000))
        assertEquals(0L, monto(1_000).rebajaCents(-500L, piezas = 1))
    }

    @Test
    fun `los centavos son los de calculateDiscountCents del servidor`() = comprobar(
        Triple(18_270L, 15.0, 2_741L), Triple(2_135L, 10.0, 214L), Triple(375L, 9.2, 34L), Triple(3_333L, 33.33, 1_111L),
        Triple(20_000L, 12.5, 2_500L), Triple(105L, 50.0, 53L), Triple(5L, 10.0, 1L), Triple(4L, 10.0, 0L), Triple(1_000L, 0.01, 0L),
    )

    @Test
    fun `la rebaja nunca pasa de la base ni baja de cero`() = comprobar(
        Triple(10_000L, 150.0, 10_000L), Triple(10_000L, -5.0, 0L), Triple(0L, 20.0, 0L), Triple(-500L, 20.0, 0L),
    )

    @Test
    fun `el porcentaje se lee sin ceros de mas y con punto en cualquier idioma`() {
        val antes = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY) // coma decimal
        try {
            assertEquals(
                listOf("20", "12.5", "100", "0.01", "33.33"),
                listOf(20.0, 12.5, 100.0, 0.01, 33.33).map { auto(it).porcentajeLeido },
            )
        } finally {
            Locale.setDefault(antes)
        }
    }

    @Test
    fun `la etiqueta dice el porcentaje una sola vez`() {
        fun etiqueta(nombre: String, porcentaje: Double = 20.0) = auto(porcentaje, nombre = nombre).etiqueta
        assertEquals("Hora feliz (20 %)", etiqueta("Hora feliz"))
        assertEquals("Hora feliz (12.5 %)", etiqueta("Hora feliz", 12.5))
        listOf("20% café", "Café al 20 %").forEach { assertEquals(it, etiqueta(it)) }
        assertEquals("12,5 % café", etiqueta("12,5 % café", 12.5))
        // Otro número que sólo termina igual sí necesita el suyo.
        listOf("120% café", "2.20 % café", "20 cafés").forEach { assertEquals("$it (20 %)", etiqueta(it)) }
    }

    @Test
    fun `la etiqueta de un monto dice sus pesos por pieza una sola vez, y nunca 0 %`() {
        val antes = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY) // coma decimal
        try {
            assertEquals("Cafés ($10 c/u)", monto(1000).etiqueta)
            assertEquals("Cafés ($10.50 c/u)", monto(1050).etiqueta)
            assertEquals("Salas ($1,500 c/u)", monto(150_000, "Salas").etiqueta)
            for ((centavos, nombre) in listOf(
                1000 to "$10 menos en cafés", 1000 to "$10.00 menos en cafés", 1000 to "Cafés con \$ 10", 1000 to "Cafés, menos $10.",
                1050 to "$10.50 en cremas", 150_000 to "$1500 menos en salas", 150_000 to "$1,500 menos en salas",
            )) assertEquals(nombre, monto(centavos, nombre).etiqueta)
            // Otro importe que sólo empieza igual, o un número que no son pesos, sí necesita el suyo.
            for (nombre in listOf("$100 en cafés", "$10.50 en cafés", "$10,000 en premios", "10 cafés", "10 % en cafés")) {
                assertEquals("$nombre ($10 c/u)", monto(1000, nombre).etiqueta)
            }
        } finally {
            Locale.setDefault(antes)
        }
    }

    @Test
    fun `dos montos distintos no son el mismo, ni un monto y un porcentaje`() {
        val diez: AutomaticoDelRenglon? = monto(1000)
        assertTrue(diez.esElMismoQue(monto(1000).copy(firma = "otra", agregadoEn = "2026-12-29T01:00:00Z")))
        listOf(monto(1500), auto(porcentaje = 0.0, nombre = "Cafés"), null).forEach { assertFalse("$it", diez.esElMismoQue(it)) }
    }

    @Test
    fun `es el mismo si coinciden regla, porcentaje y nombre, aunque cambien la firma y la hora`() {
        val uno: AutomaticoDelRenglon? = auto()
        val nada: AutomaticoDelRenglon? = null
        assertTrue(uno.esElMismoQue(auto().copy(firma = "otra", agregadoEn = "2026-12-29T01:00:00Z")))
        assertTrue(nada.esElMismoQue(null))
        listOf(auto(id = "regla-2"), auto(porcentaje = 10.0), auto(nombre = "Otra"), null).forEach {
            assertFalse("$it", uno.esElMismoQue(it))
        }
        assertFalse(nada.esElMismoQue(uno))
    }
}
