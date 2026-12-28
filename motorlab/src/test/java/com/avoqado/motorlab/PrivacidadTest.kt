package com.avoqado.motorlab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Bloque 4-L · L-c: una GUARDIA DE PATRONES sobre los `.kt` y `.java` propios de `:motorlab` (`src/main`). El laboratorio maneja la banda
 * (57, con el PAN) y el criptograma, y este código no escribe al log (tampoco con el `LogUtils` de las bibliotecas de PAX; la
 * excepción son las tres escrituras de [permitidas], abajo) ni a
 * la consola, no enseña el mensaje ni la traza de una excepción, no usa lo que `Lectura` deja ver hacia afuera (bin, últimos 4,
 * país) ni las huellas ni el KSN de la libreta, ni toca la banda 2 del kernel. Lee los fuentes como texto. No prueba que las bibliotecas de PAX o de Blumon no escriban:
 * ésas sí escriben en `debug`.
 *
 * ponytail: es una heurística de texto y NO ve `"$it"` dentro de un `getOrElse { }` / `onFailure { }`, `"${e.cause}"`, `"" + e`
 * ni `e.toString()`. `it` no puede entrar a la lista: `src/main` tiene ~25 usos legítimos de `$it`. Si eso llega a importar, el
 * arreglo es un analizador de verdad (detekt), no más regex.
 */
class PrivacidadTest {
    @get:Rule val carpeta = TemporaryFolder()

    private val prohibido = Regex(
        """\bLog\.[a-z]+\(|\bLogUtils\.[a-z]+\(|\bprint(ln)?\(|printStackTrace|stackTraceToString|\bTimber\b|System\.(out|err)|""" +
            """\.message\b|localizedMessage|\b(bin|ultimos4|paisEmisor|huellaTarjeta|huellaLectura|ksnBase)\b|[tT]rack2|""" +
            // Una excepción interpolada (`"$e"`, `"$e."`, `"${e}"`) trae su mensaje; `"${e.javaClass.simpleName}"` sigue permitido.
            """\${'$'}(e|ex|error|excepcion|throwable|causa)(?!\w)|\${'$'}\{(e|ex|error|excepcion|throwable|causa)(?![\w.])""",
    )

    /**
     * Task 10 (§8.4): la única LÍNEA que puede escribir al log, exacta. Con ella hay tres escrituras, todas en `AppDelLaboratorio.kt` y con
     * textos fijos, nada de la tarjeta: la compuerta que se detiene (`COMPUERTA <op>-<compuerta>`, para que el script de la PAX sepa cuándo
     * matar la app), la que pasa de largo (`PASA <compuerta>`) y la respuesta que se pierde a propósito.
     */
    private val permitidas = setOf("AppDelLaboratorio.kt" to """escribir = { Log.i("motorlab", it) },""")

    private fun hallazgos(raiz: File, permitidas: Set<Pair<String, String>> = emptySet()): List<String> =
        raiz.walk().filter { it.extension in setOf("kt", "java") }.toList().flatMap { f ->
            f.readLines().withIndex()
                .filter { prohibido.containsMatchIn(it.value) && (f.name to it.value.trim()) !in permitidas }
                .map { "${f.name}:${it.index + 1}" }
        }

    @Test fun `src main no escribe al log ni ensena datos de la tarjeta`() {
        val raices = listOf(File("src/main/java"), File("src/lector/java"))
        assertTrue("no encontró los fuentes de src/main y src/lector", raices.sumOf { r -> r.walk().count { it.extension == "kt" } } >= 4)
        assertEquals(emptyList<String>(), raices.flatMap { hallazgos(it, permitidas) })
    }

    @Test fun `la excepcion es solo esa linea en ese archivo`() {
        val raiz = carpeta.root
        File(raiz, "AppDelLaboratorio.kt").writeText("""    escribir = { Log.i("motorlab", it) },""" + "\n" + """escribir = { Log.i("motorlab", it.message) },""" + "\n")
        File(raiz, "Otro.kt").writeText("""escribir = { Log.i("motorlab", it) },""" + "\n")
        assertEquals(listOf("AppDelLaboratorio.kt:2", "Otro.kt:1"), hallazgos(raiz, permitidas).sorted())
    }

    /** D14: las bibliotecas de PAX (`emv`, `commonlib`) escriben datos de la tarjeta al registro del aparato si este interruptor está prendido. */
    @Test fun `el interruptor de registro de las bibliotecas de PAX esta apagado`() {
        val campo = com.pax.commonlib.utils.LogUtils::class.java.getDeclaredField("IS_DEBUG").apply { isAccessible = true }
        assertEquals(false, campo.getBoolean(null))
    }

    /**
     * La medición de chip (26-nov) corre el kernel de contacto: sólo le pide la lista blanca [TAGS_QUE_SE_ENSENAN] (CVM, TVR, TSI,
     * capacidades de la terminal, tipo de criptograma, intentos de NIP, qué comprueba la tarjeta y su lista de comprobaciones), nunca la banda (57), el PAN (5A), el nombre (5F20), el
     * criptograma (9F26) ni el ARPC (91); y la guardia de arriba la cubre (vive en `src/main/java`).
     */
    @Test fun `la medicion de chip solo pide al kernel los tags de la lista blanca`() {
        assertEquals(listOf(0x9F34, 0x95, 0x9B, 0x9F33, 0x9F27, 0x9F17, 0x82, 0x8E), TAGS_QUE_SE_ENSENAN)
        val fuentes = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
        val medicion = fuentes.singleOrNull { it.name == "MedicionDeChip.kt" }
        assertTrue("la guardia no ve MedicionDeChip.kt", medicion != null)
        // Fuera de los comentarios, `tagDelChip` sólo sale en su declaración y en la lectura de la lista blanca.
        val usos = fuentes.flatMap { f -> f.readLines().map(String::trim).filter { "tagDelChip" in it && !it.startsWith("*") && !it.startsWith("/") } }
        assertTrue(usos.toString(), usos.any { "TAGS_QUE_SE_ENSENAN.associateWith(chip::tagDelChip)" in it })
        assertTrue(usos.toString(), usos.all { "fun tagDelChip(tag: Int)" in it || "TAGS_QUE_SE_ENSENAN.associateWith(chip::tagDelChip)" in it })
        val otros = Regex("""\b0x(57|5A|5F20|9F26|91)\b""", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), medicion!!.readLines().filter { otros.containsMatchIn(it) })
    }

    @Test fun `la guardia ve nombres sueltos excepciones interpoladas y archivos java`() {
        val raiz = carpeta.root
        File(raiz, "A.kt").writeText("with(l) { val x = bin }\n")
        File(raiz, "B.kt").writeText("val s = \"fallo: \$e\"\n")
        File(raiz, "C.java").writeText("Log.d(\"x\", \"y\");\n")
        // Lo permitido no se marca: la clase de la excepción y un nombre que sólo empieza como uno de la lista.
        File(raiz, "D.kt").writeText("val a = \"\${e.javaClass.simpleName}\"\nval b = \"\$estado\"\nval c = \"\${estado}\"\n")
        File(raiz, "E.kt").writeText("val s = \"fallo: \$e.\"\n")
        // Entre llaves con un operador detrás también se interpola la excepción entera.
        File(raiz, "F.kt").writeText("val a = \"\${e!!}\"\nval b = \"\${e }\"\nval c = \"\${e ?: \"x\"}\"\n")
        assertEquals(
            listOf("A.kt:1", "B.kt:1", "C.java:1", "E.kt:1", "F.kt:1", "F.kt:2", "F.kt:3"),
            hallazgos(raiz).sorted(),
        )
    }
}
