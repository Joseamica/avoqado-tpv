package com.jaac.avoqado_tpv.features.payment.presentation

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.elegido
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.seLlama
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:9a3fa1e1:D4 (22-dic): lo que lee el CLIENTE con la terminal en la mano, igual en la PAX y en la Nexgo. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class CalificacionYPropinaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private fun propina(porcentaje: Int? = null, otra: String? = null, sinPropina: () -> Unit = {}) = nodos {
        TipScreen(
            subtotal = "1071.9",
            selectedTipPercentage = porcentaje,
            customTipAmount = otra,
            tipSuggestions = listOf(10, 15, 20),
            defaultTipPercentage = 15,
            onTipPercentageSelected = {},
            onCustomTipSelected = {},
            onContinue = {},
            onSkipTip = sinPropina,
        )
    }

    @Test
    fun `D4 propina dice de cuanto es la cuenta antes de elegir`() {
        assertThat(propina().textos()).containsAtLeast("Tu cuenta", "$1,071.90", "10%", "$107.19", "15%", "$160.79", "Otra cantidad")
    }

    @Test
    fun `D4 al elegir una propina dice el total y como se suma`() {
        val con15 = propina(porcentaje = 15)

        assertThat(con15.textos()).containsAtLeast("Total", "$1,232.69", "$1,071.90 + $160.79 de propina")
        assertThat(con15.queSeTocan().single { it.elegido() }.dice("15%")).isTrue()
    }

    @Test
    fun `D4 otra cantidad se suma igual y es la unica elegida`() {
        val conOtra = propina(otra = "1250.5")

        assertThat(conOtra.textos()).containsAtLeast("Total", "$2,322.40", "$1,071.90 + $1,250.50 de propina")
        assertThat(conOtra.queSeTocan().single { it.elegido() }.dice("Otra cantidad: $1,250.50")).isTrue()
    }

    @Test
    fun `D4 sin propina se toca como boton`() {
        var toques = 0

        propina(sinPropina = { toques++ }).queSeTocan().single { it.dice("Sin propina") }.tocar()

        assertThat(toques).isEqualTo(1)
    }

    @Test
    fun `D4 calificacion pregunta que se califica y cada estrella tiene nombre`() {
        var estrellas = 0
        val pantalla = nodos {
            ReviewScreen(currentReview = 0, amount = "1071.9", onReviewChange = { estrellas = it }, onContinue = {}, onSkip = {})
        }

        assertThat(pantalla.textos()).containsAtLeast("¿Cómo fue tu experiencia?", "Saltar")
        assertThat(pantalla.any { it.seLlama("1 estrella") }).isTrue()
        pantalla.queSeTocan().single { it.seLlama("4 estrellas") }.tocar()
        assertThat(estrellas).isEqualTo(4)
    }
}
