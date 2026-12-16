package com.jaac.avoqado_tpv.features.cobropropio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bloque 2 · T14: cobrar por chip con el motor propio es sólo del laboratorio. La app real nunca lo abre (hasta T23). */
class ChipCerradoEnLaAppTest {

    // Todos los sabores, no sólo `main`: cada uno puede traer su propio armado. Las pruebas no cuentan. `app/build.gradle.kts` los
    // declara como entrada de las pruebas: sin eso, un cambio aquí podría salir verde del caché.
    private val fuentes = File("src").listFiles { f -> f.isDirectory && !f.name.contains("test", ignoreCase = true) }!!
        .flatMap { it.walkTopDown().filter { f -> f.extension in setOf("kt", "java") } }

    @Test fun `la app no pasa abrirChipMastercard, formaDelSobre ni perderLaRespuesta`() {
        assertTrue("no leyó la fábrica de la app", fuentes.any { "crearMotorDeCobro(" in it.readText() })
        val delLaboratorio = Regex("""\b(abrirChipMastercard|formaDelSobre|perderLaRespuesta)\b""")
        assertEquals(emptyList<String>(), fuentes.filter { delLaboratorio.containsMatchIn(it.readText()) }.map { it.path })
    }

    /** `abrirChipMastercard` es el parámetro que sigue de `libreta`: un argumento de más, aun sin nombre, lo abriría. */
    @Test fun `la llamada de la app a la fabrica termina en libreta`() {
        val llamada = Regex("""\bcrearMotorDeCobro\((.*?)\n\s*\)""", RegexOption.DOT_MATCHES_ALL)
        val llamadas = fuentes.flatMap { llamada.findAll(it.readText()) }.map { it.groupValues[1].trim().removeSuffix(",") }
        assertEquals("$llamadas", 1, llamadas.size)
        assertEquals("libreta", llamadas.single().substringAfterLast(',').trim())
    }
}
