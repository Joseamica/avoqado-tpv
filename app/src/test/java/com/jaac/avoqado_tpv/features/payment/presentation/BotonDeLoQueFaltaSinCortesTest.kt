package com.jaac.avoqado_tpv.features.payment.presentation

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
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
 * hz:a71fa74a:D3. En la PAX (360 dp) el botón «Listo · faltan $231.00 en el POS» no cabe en un renglón y el segundo salía cortado a la
 * mitad. Se mide ya acomodado, con la letra real, en el hueco que le dejan los dos iconos de la barra: 360 − 2×8 − 2×48 = 248 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BotonDeLoQueFaltaSinCortesTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private var texto by mutableStateOf("Listo")
    private var escala by mutableStateOf(1f)

    private fun pintar() = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, escala)) {
            AvoqadoTheme {
                val letra = FontFamily(Font(File("src/main/res/font/dmsans_variable.ttf"), FontWeight.Medium))
                val t = MaterialTheme.typography
                MaterialTheme(typography = t.copy(labelLarge = t.labelLarge.copy(fontFamily = letra))) {
                    Box(Modifier.width(248.dp), contentAlignment = Alignment.Center) { BotonDeLoQueFalta(texto) {} }
                }
            }
        }
    }

    private fun acomodo(): TextLayoutResult {
        val salida = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(texto, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(salida) }
        return salida.single()
    }

    private fun altoDelBoton() = compose.onNodeWithText(texto).getUnclippedBoundsInRoot().height.value

    @Test
    fun `el texto de lo que falta se lee completo`() {
        pintar()
        val cortes = mutableListOf<String>()
        val textos = listOf(
            "Listo · faltan $50.50 en el POS", "Listo · faltan $231.00 en el POS",
            "Listo · faltan $1,231.00 en el POS", "Listo · faltan $12,345.00 en el POS",
            "Continuar pagando $50.00", "Continuar pagando $12,345.00",
        )
        for (e in listOf(1f, 1.15f, 1.3f)) for (t in textos) {
            texto = t; escala = e
            compose.waitForIdle()
            val r = acomodo()
            val renglones = (0 until r.lineCount).map { t.substring(r.getLineStart(it), r.getLineEnd(it)).trim() }
            println("letra $e · $renglones · botón ${altoDelBoton()} dp")
            val b = compose.onNodeWithText(t).getUnclippedBoundsInRoot()
            assertWithMessage("letra $e · «$t» no se pega a los iconos").that(minOf(b.left, 248.dp - b.right).value).isAtLeast(7.5f)
            if (r.didOverflowHeight || (0 until r.lineCount).any { r.isLineEllipsized(it) }) cortes += "letra $e · $renglones"
        }
        assertWithMessage(cortes.joinToString("\n")).that(cortes).isEmpty()
    }

    @Test
    fun `con un solo renglon el boton mide lo mismo que sus vecinos`() {
        pintar()
        for (t in listOf("Listo", "Continuar pagando $50.00")) {
            texto = t
            compose.waitForIdle()
            assertWithMessage(t).that(altoDelBoton()).isWithin(0.5f).of(48f)
        }
    }
}
