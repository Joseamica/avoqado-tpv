package com.jaac.avoqado_tpv.features.cobropropio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bloque 2 · T14: cobrar por chip con el motor propio es sólo del laboratorio. La app real nunca lo abre (hasta T23). */
class ChipCerradoEnLaAppTest {

    @Test fun `la app no pasa abrirChipMastercard, formaDelSobre ni perderLaRespuesta`() {
        // Todos los sabores, no sólo `main`: cada uno puede traer su propio armado. Las pruebas no cuentan.
        val fuentes = File("src").listFiles { f -> f.isDirectory && !f.name.contains("test", ignoreCase = true) }!!
            .flatMap { it.walkTopDown().filter { f -> f.extension in setOf("kt", "java") } }
        assertTrue("no leyó la fábrica de la app", fuentes.any { "crearMotorDeCobro(" in it.readText() })
        val delLaboratorio = Regex("""\b(abrirChipMastercard|formaDelSobre|perderLaRespuesta)\b""")
        assertEquals(emptyList<String>(), fuentes.filter { delLaboratorio.containsMatchIn(it.readText()) }.map { it.path })
    }
}
