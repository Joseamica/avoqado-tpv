package com.jaac.avoqado_tpv.features.cobropropio

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** El botón solo, sin ViewModel ni cobro: al tocarlo aquí no se reinicia nada. (`minSdk` 27: los nombres con espacios no compilan.) */
class BotonReiniciarTest {
    @get:Rule val compose = createComposeRule()
    private var toques = 0

    private fun pintar(visible: Boolean) = compose.setContent { AvoqadoTheme { BotonReiniciar(visible) { toques++ } } }

    @Test fun el_boton_Reiniciar_se_pinta_con_visible_y_llama_onRestart() {
        pintar(visible = true)
        compose.onNodeWithText("Reiniciar").performClick()
        assertEquals(1, toques)
    }

    @Test fun sin_visible_no_hay_boton() {
        pintar(visible = false)
        compose.onNodeWithText("Reiniciar").assertDoesNotExist()
    }
}
