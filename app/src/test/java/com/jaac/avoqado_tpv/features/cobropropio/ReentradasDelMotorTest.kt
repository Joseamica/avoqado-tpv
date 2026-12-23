package com.jaac.avoqado_tpv.features.cobropropio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Bloque 2 · T20, sobre el texto: quien espera a un folio le pregunta su límite al motor y sólo lo corta `cortarFolio`. Las pruebas no
 * compilan el sabor de producción, así que su reentrada y lo que pinta del chip se vigilan aquí. `app/build.gradle.kts` declara los
 * fuentes como entrada de las pruebas: sin eso, un cambio podría salir verde del caché.
 */
class ReentradasDelMotorTest {

    private val cobro = File("src/main/java/com/jaac/avoqado_tpv/features/cobropropio/CobroConElMotor.kt").readText()
    private val pantallas = listOf("sandbox", "production").associateWith {
        File("src/$it/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt").readText()
    }

    /** Cada llamada a [funcion], con sus argumentos completos; su declaración no cuenta. */
    private fun llamadas(texto: String, funcion: String): List<String> = Regex("""(?<!fun )\b$funcion\(""").findAll(texto).map { m ->
        var abiertos = 0
        val fin = (m.range.last until texto.length).first { i ->
            if (texto[i] == '(') abiertos++ else if (texto[i] == ')') abiertos--
            abiertos == 0
        }
        texto.substring(m.range.first, fin + 1)
    }.toList()

    @Test fun `z9 salida y las dos reentradas de los dos sabores pasan el limite del folio y cortarFolio`() {
        for ((donde, texto) in pantallas + ("CobroConElMotor" to cobro)) {
            val salidas = llamadas(texto, "salidaPorLaFilaDelMotor")
            assertEquals("$donde: $salidas", 1, salidas.size)
            val salida = salidas.single()
            assertTrue("$donde no pasa el límite del folio: $salida", Regex("""\blimite = \{ [\w.]*motor\.limiteDelFolio\(""").containsMatchIn(salida))
            assertTrue("$donde no corta por cortarFolio: $salida", Regex("""\bcortar = \{ [\w.]*cortarFolio\(""").containsMatchIn(salida))
        }
        // Las dos reentradas de cada pantalla (la guarda y el `catch`) salen por la misma función.
        for ((donde, texto) in pantallas) assertEquals(donde, 2, llamadas(texto, "salidaDeLaVentaDelMotor").size)
        // Y nadie más le pide el corte al motor: ni un sabor, ni otro archivo de la app.
        val quienCorta = File("src").listFiles { f -> f.isDirectory && !f.name.contains("test", ignoreCase = true) }!!
            .flatMap { it.walkTopDown().filter { f -> f.extension in setOf("kt", "java") } }.filter { "motor.cortar(" in it.readText() }
        assertEquals(listOf("CobroConElMotor.kt"), quienCorta.map { it.name })
        val cuerpo = cobro.substringAfter("suspend fun cortarFolio(").substringBefore("\n    }\n")
        assertEquals("fuera de cortarFolio", listOf(1, 1), listOf(cuerpo, cobro).map { Regex("""motor\.cortar\(""").findAll(it).count() })
    }

    @Test fun `z9b los dos sabores pintan por donde entro la tarjeta y su corte limpio acepta un No se cobro con causa`() {
        for ((donde, texto) in pantallas) {
            val cobrado = llamadas(texto, "pintarCobroAprobado").single { "aprobadoDelMotor = datos" in it }
            assertTrue("$donde: $cobrado", "entryMode = datos.tarjeta.entryMode," in cobrado)
            val corteLimpio = texto.substringAfter("if (corte != null &&").substringBefore("== ResultadoDelCorte.CORTADO")
            assertTrue("$donde: $corteLimpio", "final is FinalDelMotor.NoSeCobroPor" in corteLimpio)
        }
    }
}
