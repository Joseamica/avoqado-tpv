package com.jaac.avoqado_tpv.features.cobropropio

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.motorlab.AvisoDelLector
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Bloque 2 (N37): la franja sólo se queda con los toques de su propio rectángulo, y la alta baja sola a los 60 s. */
class FranjaDelLectorTest {
    @get:Rule val compose = createComposeRule()
    private val folio = AttemptId.nuevo()
    private var toques = 0

    /** Como en `MainActivity`: la app llena la pantalla y la franja va encima. */
    private fun pintar(aviso: AvisoDelLector) = compose.setContent {
        AvoqadoTheme {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().testTag(APP).pointerInput(Unit) { detectTapGestures { toques++ } })
                FranjaDelLector(aviso)
            }
        }
    }

    /** Toca la pantalla a esa parte de su altura (0 = arriba) y dice cuántos toques le han llegado a la app. */
    private fun tocarA(parte: Float): Int {
        compose.onNodeWithTag(APP).performTouchInput { click(Offset(centerX, height * parte)) }
        return compose.runOnIdle { toques }
    }

    @Test fun la_normal_va_debajo_de_la_barra_y_deja_tocar_la_flecha_y_lo_de_abajo() {
        pintar(AvisoDelLector.PideNip(folio, 1))
        compose.onNodeWithText("No retires la tarjeta").assertTopPositionInRootIsEqualTo(48.dp)
        assertEquals("la barra", 1, tocarA(0.03f))
        assertEquals("la franja", 1, tocarA(0.12f))
        assertEquals("lo de abajo", 2, tocarA(0.3f))
    }

    @Test fun la_alta_tapa_un_tercio_y_deja_tocar_los_otros_dos() {
        pintar(AvisoDelLector.RetiraLaTarjeta(folio))
        compose.onNodeWithText("Retira la tarjeta").assertTopPositionInRootIsEqualTo(0.dp).assertHeightIsAtLeast(150.dp)
        assertEquals("la franja", 0, tocarA(0.3f))
        assertEquals("lo de abajo", 1, tocarA(0.36f))
    }

    @Test fun la_alta_baja_a_la_normal_a_los_60_s_y_ahi_se_queda() {
        pintar(AvisoDelLector.RetiraLaAnterior(folio))
        val franja = compose.onNodeWithText("Retira la tarjeta anterior. Para insertar, vuelve a cobrar")
        compose.mainClock.advanceTimeBy(59_000)
        franja.assertTopPositionInRootIsEqualTo(0.dp)
        compose.mainClock.advanceTimeBy(2_000)
        franja.assertTopPositionInRootIsEqualTo(48.dp)
    }

    /** La única alta con dos textos. Cada uno se busca sin juntar: el nodo de la franja trae los dos aunque uno no se vea. */
    @Test fun la_alta_de_meterla_otra_vez_ensena_sus_dos_textos() {
        pintar(AvisoDelLector.MeteOtraVez(folio))
        compose.onNodeWithText("Saca la tarjeta y métela otra vez", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("No se leyó el chip", useUnmergedTree = true).assertIsDisplayed()
    }

    private companion object {
        const val APP = "la app"
    }
}
