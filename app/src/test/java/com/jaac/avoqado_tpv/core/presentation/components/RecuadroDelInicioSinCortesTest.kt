package com.jaac.avoqado_tpv.core.presentation.components

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.presentation.screens.RecuadroPorPagar
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * hz:16b4e757:D5. En 360 dp (PAX A910S y N86, 720 px a 320 dpi) el recuadro «Pedidos por pagar» del Inicio cortaba a la mitad su
 * renglón de abajo. Se mide el texto ya acomodado, con las letras reales: la PAX y la Nexgo usan las mismas (hz:9a3fa1e1:D4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecuadroDelInicioSinCortesTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private data class Caso(val subtitulo: String, val motivo: String? = null, val insignia: String? = "2", val aviso: Boolean = false)

    private val casos = listOf(
        Caso("21 por entregar"),
        Caso("1 por entregar · 2 se preparan al llegar"),
        Caso("12 por entregar · 15 se preparan al llegar"),
        Caso("Sin conexión", aviso = true),
        Caso("1 pagado en línea"),
        Caso("1 pagado en línea", motivo = "Registra tu entrada"),
    )

    private val letras = mapOf("PAX y Nexgo" to listOf("dmsans_regular", "dmsans_medium", "dmsans_bold"))

    private var caso by mutableStateOf(casos[0])
    private var sinCaja by mutableStateOf(false)
    private var escala by mutableStateOf(1f)
    private var letra by mutableStateOf("PAX y Nexgo")

    private fun familia(nombre: String): FontFamily {
        val pesos = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.Bold)
        val archivos = letras.getValue(nombre)
        return FontFamily(pesos.mapIndexed { i, peso -> Font(File("src/main/res/font/${archivos.getOrElse(i) { archivos[0] }}.ttf"), peso) })
    }

    private fun pintar() = compose.setContent {
        val densidad = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(densidad.density, escala)) {
            AvoqadoTheme {
                val f = familia(letra)
                val t = MaterialTheme.typography
                MaterialTheme(
                    typography = t.copy(
                        titleMedium = t.titleMedium.copy(fontFamily = f),
                        labelMedium = t.labelMedium.copy(fontFamily = f),
                        labelSmall = t.labelSmall.copy(fontFamily = f),
                    )
                ) {
                    // Como el Inicio: las medidas de la PAX.
                    CompositionLocalProvider(LocalResponsiveSizes provides ResponsiveSizes.calculate(640.dp, 360.dp)) {
                    StaticActionButtonGrid(
                        buttons = listOf(
                            ActionButton(icon = Icons.Default.Receipt, label = "Cobrar", onClick = {}),
                            ActionButton(
                                icon = Icons.Default.Receipt,
                                label = "Pedidos por pagar",
                                enabled = caso.motivo == null,
                                badge = caso.motivo ?: caso.insignia,
                                subtitle = caso.subtitulo,
                                subtitleIsWarning = caso.aviso,
                                subtitleMaxLines = RecuadroPorPagar(true, null, null, false).renglonesDelSubtitulo,
                                onClick = {}
                            ),
                            ActionButton(icon = Icons.Default.Receipt, label = "Reportes", onClick = {}),
                            ActionButton(icon = Icons.Default.Receipt, label = "Caja", onClick = {}),
                            // hz:0e9fdf20:D11: con la caja cerrada decía «Cuentas por cob…» (N86).
                            ActionButton(
                                icon = Icons.Default.Receipt,
                                label = "Cuentas por cobrar",
                                enabled = !sinCaja,
                                badge = "Abre la caja primero".takeIf { sinCaja },
                                onClick = {}
                            ),
                        )
                    )
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.acomodo(): TextLayoutResult {
        val salida = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(salida) }
        return salida.single()
    }

    private fun alto(texto: String) = compose.onNodeWithText(texto).getUnclippedBoundsInRoot().height.value

    /** null = se lee completo y dentro de su tarjeta. */
    private fun corte(texto: String, nombre: String = "Pedidos por pagar"): String? {
        val nodo = compose.onNodeWithText(texto, useUnmergedTree = true)
        val r = nodo.acomodo()
        val caja = nodo.getUnclippedBoundsInRoot()
        val tarjeta = compose.onNodeWithText(nombre).getUnclippedBoundsInRoot()
        val px = compose.density.density
        return when {
            (0 until r.lineCount).any { r.isLineEllipsized(it) } -> "con puntos suspensivos"
            // `hasVisualOverflow` no sirve aquí: el acomodo que da la semántica marca de más el ancho de un texto corto.
            r.didOverflowHeight -> "recortado (${r.size.height / px} de ${r.multiParagraph.height / px} dp)"
            (0 until r.lineCount).any { r.getLineRight(it) > r.size.width + 1f } -> "cortado a lo ancho"
            caja.bottom > tarjeta.bottom || caja.right > tarjeta.right -> "se sale de la tarjeta"
            else -> null
        }
    }

    @Test
    fun `en 360 dp el nombre y el renglon de abajo se leen completos`() {
        pintar()
        val cortes = mutableListOf<String>()
        for (l in letras.keys) for (e in listOf(1f, 1.15f, 1.3f)) for (c in casos) {
            letra = l; escala = e; caso = c
            compose.waitForIdle()
            val donde = "$l · letra $e · «${c.subtitulo}»" + (c.motivo?.let { " + «$it»" } ?: "")
            val problemas = listOfNotNull("Pedidos por pagar", c.subtitulo, c.motivo).mapNotNull { t -> corte(t)?.let { "«$t» $it" } }
            println("$donde: tarjeta ${alto("Pedidos por pagar")} dp, vecina ${alto("Cobrar")} dp, otro renglón ${alto("Caja")} dp ${problemas.ifEmpty { "completo" }}")
            if (problemas.isNotEmpty()) cortes += "$donde: $problemas"
            assertWithMessage("$donde · misma altura en el renglón").that(alto("Cobrar")).isEqualTo(alto("Pedidos por pagar"))
        }
        assertWithMessage(cortes.joinToString("\n")).that(cortes).isEmpty()
    }

    @Test
    fun `Cuentas por cobrar se lee completo con y sin la caja abierta`() {
        pintar()
        for (e in listOf(1f, 1.15f, 1.3f)) for (cerrada in listOf(false, true)) {
            escala = e; sinCaja = cerrada
            compose.waitForIdle()
            val textos = listOfNotNull("Cuentas por cobrar", "Abre la caja primero".takeIf { cerrada })
            val cortes = textos.mapNotNull { t -> corte(t, "Cuentas por cobrar")?.let { "«$t» $it" } }
            println("letra $e · caja cerrada=$cerrada: tarjeta ${alto("Cuentas por cobrar")} dp, otra ${alto("Caja")} dp ${cortes.ifEmpty { "completo" }}")
            assertWithMessage("letra $e · caja cerrada=$cerrada").that(cortes).isEmpty()
        }
    }

    @Test
    fun `sin renglon de abajo la tarjeta sigue en 1,5 a 1, y con uno solo no crece`() {
        pintar()
        for (l in letras.keys) {
            letra = l; caso = casos[0]
            compose.waitForIdle()
            val proporcion = compose.onNodeWithText("Caja").getUnclippedBoundsInRoot().let { (it.right - it.left).value / 1.5f }
            assertWithMessage("$l Caja").that(alto("Caja")).isWithin(0.5f).of(proporcion)
            assertWithMessage("$l Pedidos por pagar").that(alto("Pedidos por pagar")).isWithin(0.5f).of(proporcion)
        }
    }
}
