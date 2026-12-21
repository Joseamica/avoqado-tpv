package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoColors
import com.jaac.avoqado_tpv.core.presentation.theme.DarkAvoqadoColors
import com.jaac.avoqado_tpv.core.presentation.theme.DarkColorScheme
import com.jaac.avoqado_tpv.core.presentation.theme.LightAvoqadoColors
import com.jaac.avoqado_tpv.core.presentation.theme.LightColorScheme
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera
import org.junit.Test
import java.io.File

/** hz:d9cc7052:D2 (bloque 4): cómo se pinta cada mesa. Los mismos colores que el POS (`tableColors` de avoqado-android). */
class ColoresDeMesaTest {

    private val temas: Map<String, Pair<ColorScheme, AvoqadoColors>> =
        mapOf("oscuro" to (DarkColorScheme to DarkAvoqadoColors), "claro" to (LightColorScheme to LightAvoqadoColors))

    private fun contraste(a: Color, b: Color): Float {
        val (mas, menos) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (mas + 0.05f) / (menos + 0.05f)
    }

    @Test
    fun `libre no lleva verde ni rojo y ocupada se invierte`() {
        temas.forEach { (tema, colores) ->
            val (esquema, avoqado) = colores
            val libre = coloresDeMesa(TableDisplayStatus.FREE, NivelDeEspera.NORMAL, esquema, avoqado)
            assertWithMessage(tema).that(libre.relleno).isEqualTo(esquema.surfaceContainerHigh)
            // El contorno gris es lo que la dibuja sobre el plano: 3:1 como mínimo (`outline` en oscuro da 1.2:1).
            assertWithMessage(tema).that(contraste(libre.borde, esquema.surface)).isAtLeast(3f)

            val ocupada = coloresDeMesa(TableDisplayStatus.OCCUPIED, NivelDeEspera.NORMAL, esquema, avoqado)
            assertWithMessage(tema).that(ocupada.relleno).isEqualTo(esquema.onSurface)
            assertWithMessage(tema).that(ocupada.letra).isEqualTo(esquema.surface)
        }
    }

    @Test
    fun `naranja y rojo son los del POS en los dos temas`() {
        temas.values.forEach { (esquema, avoqado) ->
            assertThat(coloresDeMesa(TableDisplayStatus.OCCUPIED, NivelDeEspera.NARANJA, esquema, avoqado).relleno).isEqualTo(Color(0xFFC2410C))
            assertThat(coloresDeMesa(TableDisplayStatus.OCCUPIED, NivelDeEspera.ROJO, esquema, avoqado).relleno).isEqualTo(Color(0xFFB91C1C))
        }
    }

    @Test
    fun `reservada y en atencion conservan su color`() {
        temas.values.forEach { (esquema, avoqado) ->
            assertThat(coloresDeMesa(TableDisplayStatus.RESERVED, NivelDeEspera.NORMAL, esquema, avoqado).borde).isEqualTo(avoqado.tableReserved)
            assertThat(coloresDeMesa(TableDisplayStatus.NEEDS_ATTENTION, NivelDeEspera.NORMAL, esquema, avoqado).borde).isEqualTo(avoqado.statusWarning)
        }
    }

    @Test
    fun `todo lo que se escribe en la mesa se alcanza a leer`() {
        temas.forEach { (tema, colores) ->
            val (esquema, avoqado) = colores
            TableDisplayStatus.entries.forEach { estado ->
                NivelDeEspera.entries.forEach { nivel ->
                    val c = coloresDeMesa(estado, nivel, esquema, avoqado)
                    val caso = "$tema · $estado · $nivel"
                    assertWithMessage("$caso · letra").that(contraste(c.letra, c.relleno)).isAtLeast(4.5f)
                    assertWithMessage("$caso · letra chica").that(contraste(c.letraChica.compositeOver(c.relleno), c.relleno)).isAtLeast(4.5f)
                }
            }
        }
    }
}

class LetraDeLaFichaTest {
    /** Codex b4 r2 #2: un importe largo se achica; nunca se corta ni empuja el tiempo fuera de la ficha. */
    @Test
    fun `la letra se achica con el renglon mas largo`() {
        assertThat(letraDeLaFicha("$30.00\n12 min").value).isEqualTo(10f)
        assertThat(letraDeLaFicha("Restante\n$9,999.99\n1 h 35").value).isEqualTo(10f)
        listOf("$12,000.00", "Restante\n$123,456.78\n1 h 35", "$1,234,567.89").forEach { texto ->
            val masLargo = texto.lines().maxOf { it.length }
            assertWithMessage(texto).that(letraDeLaFicha(texto).value * masLargo).isWithin(0.01f).of(90f)
        }
    }
}

/** El cableado, que aquí no se puede ejecutar (`createComposeRule` sólo está en `androidTest`): se lee la fuente. */
class ColoresDeMesaCableadoTest {
    private val carpeta = "src/main/java/com/jaac/avoqado_tpv/features/tables/presentation"
    private val plano = File("$carpeta/TablesScreen.kt").readText()
    private val ventana = File("$carpeta/TableSheet.kt").readText()

    private fun funcion(fuente: String, nombre: String) =
        fuente.substring(fuente.indexOf("fun $nombre(")).let { it.substring(0, it.indexOf("\n}\n")) }

    @Test
    fun `el plano y la lista escriben el tiempo y pintan con la misma regla`() {
        listOf("TableChip", "TableListRow").forEach { pieza ->
            val codigo = funcion(plano, pieza)
            assertWithMessage(pieza).that(codigo).contains("coloresDeMesa(status, espera?.nivel)")
            assertWithMessage(pieza).that(codigo).contains("espera?.texto")
        }
    }

    @Test
    fun `la ventana de la mesa dice el tiempo junto a Ocupada`() {
        val codigo = funcion(ventana, "TableSheet")
        assertThat(codigo).contains("StatusDot(status, espera?.nivel)")
        assertThat(codigo).contains("espera?.texto")
    }

    /** hz:403fe421:D7: en la N86, «Cuenta ORD-…» no cedía espacio y una cuenta de $1,000 o más salía «$1234.0» / «0». */
    @Test
    fun `en la ventana el folio cede el espacio y el importe sale en un renglón`() {
        val codigo = funcion(ventana, "OccupiedTableContent")
        val folio = codigo.substring(codigo.indexOf("Column("), codigo.indexOf("if (!order.diceRestante)"))
        assertThat(folio).contains("Modifier.weight(1f)")
        // El folio no se recorta: en la ventana es el único lugar donde el mesero lo ve antes de cobrar.
        assertThat(folio).doesNotContain("maxLines")
        val importe = codigo.substring(codigo.indexOf("if (!order.diceRestante)")).let { it.substring(0, it.indexOf("order.saldo")) }
        assertThat(importe).contains("softWrap = false")
    }

    @Test
    fun `el reloj vuelve a leer la hora con un ajuste nuevo y al regresar a la pantalla`() {
        val codigo = funcion(plano, "rememberHoraDelPlano")
        assertThat(codigo).contains("tiempo, dueno")
        assertThat(codigo).contains("repeatOnLifecycle(Lifecycle.State.STARTED)")
        assertThat(codigo).contains("tiempo.horaMs()")
    }

    /** Codex b4 r1 #3 y #4: la letra del aparato no empuja el tiempo fuera de la ficha, y el aro de «Tu mesa» no se pega a la mesa clara. */
    @Test
    fun `en el plano el tiempo siempre cabe y el aro de Tu mesa se separa de la mesa`() {
        assertThat(funcion(plano, "TableFloorCanvas")).contains("fontScale = minOf(density.fontScale, chipSize / 56.dp)")
        val codigo = funcion(plano, "TableChip")
        assertThat(codigo).contains("softWrap = false")
        assertThat(codigo).contains("fontSize = letraDeLaFicha(textoChico)")
        assertThat(codigo).contains("overflow = TextOverflow.Visible")
        assertThat(codigo).contains("Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)")
        assertThat(codigo).contains(".padding(if (isMySession) 3.dp else 1.dp)")
    }
}
