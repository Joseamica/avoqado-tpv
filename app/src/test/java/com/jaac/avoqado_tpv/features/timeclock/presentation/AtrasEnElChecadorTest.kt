package com.jaac.avoqado_tpv.features.timeclock.presentation

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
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
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    @Test
    fun `Atrás de Android regresa por el mismo camino que la flecha Volver`() {
        val vm = mockk<TimeclockViewModel>(relaxed = true)
        every { vm.state } returns MutableStateFlow<TimeclockState>(TimeclockState.Error("No se pudo confirmar tu salida."))
        every { vm.events } returns MutableSharedFlow<TimeclockEvent>()
        var volvio = 0
        compose.setContent {
            AvoqadoTheme { MaterialTheme(typography = Typography()) {
                TimeclockScreen(onNavigateBack = { volvio++ }, onNavigateToLogin = {}, onAutoLogin = {}, viewModel = vm)
            } }
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        assertThat(volvio).isEqualTo(1)
    }
}
