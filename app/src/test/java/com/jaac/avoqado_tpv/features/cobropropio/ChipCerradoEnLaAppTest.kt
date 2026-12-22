package com.jaac.avoqado_tpv.features.cobropropio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Bloque 2 · T23: la app abre el chip del motor propio, y en un solo lugar (el nombre de la clase es de cuando estaba cerrado). Lo demás sigue
 * igual: `formaDelSobre` es sólo del laboratorio y la respuesta de un cobro sólo se tira por la compuerta de QA.
 */
class ChipCerradoEnLaAppTest {

    // Todos los sabores, no sólo `main`: cada uno puede traer su propio armado. Las pruebas no cuentan. `app/build.gradle.kts` los
    // declara como entrada de las pruebas: sin eso, un cambio aquí podría salir verde del caché.
    private val fuentes = File("src").listFiles { f -> f.isDirectory && !f.name.contains("test", ignoreCase = true) }!!
        .flatMap { it.walkTopDown().filter { f -> f.extension in setOf("kt", "java") } }

    private fun quienNombra(palabra: String) =
        fuentes.filter { Regex("""\b$palabra\b""").containsMatchIn(it.readText()) }.map { it.name }.sorted()

    /** Cada trozo de las fuentes que casa con [patron], con su archivo. */
    private fun enLaApp(patron: Regex) = fuentes.flatMap { f -> patron.findAll(f.readText()).map { "${f.name}: ${it.value}" } }

    @Test fun `p13a la app abre el chip en un solo lugar`() =
        assertEquals(listOf("MotorDelProceso.kt: abrirChipMastercard = true"), enLaApp(Regex("""\babrirChipMastercard\b[^,\n]*""")))

    /** T22: `perderLaRespuesta` llega sólo por la compuerta de QA, que en el APK de los negocios contesta que no (`CompuertasDeQaTest`). */
    @Test fun `solo MotorDelProceso nombra abrirChipMastercard, nadie formaDelSobre, y perderLaRespuesta solo por la compuerta de QA`() {
        assertTrue("no leyó la fábrica de la app", fuentes.any { "crearMotorDeCobro(" in it.readText() })
        assertEquals(listOf("MotorDelProceso.kt"), quienNombra("abrirChipMastercard"))
        assertEquals(emptyList<String>(), quienNombra("formaDelSobre"))
        assertEquals(listOf("CompuertasDeQa.kt", "MotorDelProceso.kt"), quienNombra("perderLaRespuesta"))
    }

    /** Los tres que la app pone a propósito. `formaDelSobre` va entre el chip y la compuerta: uno de más, aun sin nombre, la pasaría. */
    @Test fun `la llamada de la app a la fabrica termina en libreta, el chip abierto y la compuerta de QA`() {
        val llamada = Regex("""\bcrearMotorDeCobro\((.*?)\n\s*\)""", RegexOption.DOT_MATCHES_ALL)
        val llamadas = fuentes.flatMap { llamada.findAll(it.readText()) }.map { it.groupValues[1].trim().removeSuffix(",") }
        assertEquals("$llamadas", 1, llamadas.size)
        assertEquals(
            listOf("libreta", "abrirChipMastercard = true", "perderLaRespuesta = qa::perderLaRespuesta.takeIf { qa.depurable }"),
            llamadas.single().split(',').map { it.trim() }.takeLast(3),
        )
    }

    /** Con otro valor, un archivo en el APK de los negocios tiraría la respuesta de un cobro, y todo lo demás seguiría verde. */
    @Test fun `la compuerta de QA solo nace de BuildConfig DEBUG`() = assertEquals(
        listOf("CompuertasDeQa.kt: val depurable: Boolean = BuildConfig.DEBUG", "MotorDelProceso.kt: CompuertasDeQa(contexto.noBackupFilesDir)"),
        enLaApp(Regex("""val depurable\b[^,)]*""")) + enLaApp(Regex("""(?<!class )\bCompuertasDeQa\([^)]*\)""")),
    )
}
