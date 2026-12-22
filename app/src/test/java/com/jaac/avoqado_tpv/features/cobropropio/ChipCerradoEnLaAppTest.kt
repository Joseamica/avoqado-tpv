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

    private fun quienNombra(palabra: String) =
        fuentes.filter { Regex("""\b$palabra\b""").containsMatchIn(it.readText()) }.map { it.name }.sorted()

    /** T22: `perderLaRespuesta` llega sólo por la compuerta de QA, que en el APK de los negocios contesta que no (`CompuertasDeQaTest`). */
    @Test fun `la app no pasa abrirChipMastercard ni formaDelSobre, y perderLaRespuesta solo por la compuerta de QA`() {
        assertTrue("no leyó la fábrica de la app", fuentes.any { "crearMotorDeCobro(" in it.readText() })
        assertEquals(emptyList<String>(), quienNombra("abrirChipMastercard") + quienNombra("formaDelSobre"))
        assertEquals(listOf("CompuertasDeQa.kt", "MotorDelProceso.kt"), quienNombra("perderLaRespuesta"))
    }

    /** `abrirChipMastercard` es el parámetro que sigue de `libreta`: un argumento de más, aun sin nombre, lo abriría. */
    @Test fun `la llamada de la app a la fabrica termina en libreta y la compuerta de QA`() {
        val llamada = Regex("""\bcrearMotorDeCobro\((.*?)\n\s*\)""", RegexOption.DOT_MATCHES_ALL)
        val llamadas = fuentes.flatMap { llamada.findAll(it.readText()) }.map { it.groupValues[1].trim().removeSuffix(",") }
        assertEquals("$llamadas", 1, llamadas.size)
        assertEquals(
            listOf("libreta", "perderLaRespuesta = qa::perderLaRespuesta.takeIf { qa.depurable }"),
            llamadas.single().split(',').map { it.trim() }.takeLast(2),
        )
    }
}
