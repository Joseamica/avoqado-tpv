package com.jaac.avoqado_tpv.features.timeclock.presentation

import android.app.Application
import android.content.ComponentName
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.tables.presentation.ActividadSinRecursos
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * hz:4c6cc82a:D17 — el botón Atrás de Android quitaba la pantalla sin avisarle a Inicio, que seguía en «TRABAJANDO» aunque el checador
 * acabara de decir que no había entrada abierta. Ahora hace lo mismo que la flecha «Volver».
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class AtrasEnElChecadorTest {
    private val compose = createAndroidComposeRule<ActividadSinRecursos>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ActividadSinRecursos::class.java))
        }
    }).around(compose)

    private val vm = mockk<TimeclockViewModel>(relaxed = true)
    private val estado = MutableStateFlow<TimeclockState>(TimeclockState.Terminado)
    private var termino = 0

    private fun pinta(como: TimeclockState) {
        estado.value = como
        every { vm.state } returns estado
        every { vm.listo() } answers { estado.value = TimeclockState.Terminado }
        compose.setContent {
            AvoqadoTheme { MaterialTheme(typography = Typography()) { TimeclockScreen(onTerminar = { termino++ }, viewModel = vm) } }
        }
    }

    private fun atras() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun `Atrás de Android regresa por el mismo camino que la flecha Volver`() {
        pinta(TimeclockState.Error("No se registró tu salida."))
        atras()
        assertThat(termino).isEqualTo(1)
    }

    /** hz:47a60776:D2 */
    @Test
    fun `P1 Atrás en un aviso regresa a Inicio sin darlo por leído, y ahí lo vuelve a ver`() {
        pinta(TimeclockState.Resultado("Salida guardada a las 6:05 p. m.", "Sin conexión: se manda sola."))
        compose.onNodeWithText("Sin conexión: se manda sola.").assertIsDisplayed()
        atras()
        verify(exactly = 0) { vm.listo() }
        assertThat(termino).isEqualTo(1)
    }

    @Test
    fun `P1 con la foto pedida, Atrás regresa a Inicio y no registra nada`() {
        pinta(TimeclockState.RequiresPhoto("Ana", canSkip = false, photoType = PhotoType.CLOCK_IN_SELFIE))
        atras()
        assertThat(termino).isEqualTo(1)
        verify(exactly = 0) { vm.confirmPhoto() }
    }

    @Test
    fun `al quedar registrada regresa sola a Inicio`() {
        pinta(TimeclockState.Processing("Registrando…"))
        compose.waitForIdle()
        assertThat(termino).isEqualTo(0)
        estado.value = TimeclockState.Terminado
        compose.waitForIdle()
        assertThat(termino).isEqualTo(1)
    }
}
