package com.jaac.avoqado_tpv.core.presentation.components

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/** hz:4c6cc82a:D17 — en descanso, Inicio decía «Sin registro de entrada», pedía la entrada y regresaba sin decir nada. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class TimeclockStatusCardTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private val tocado = mutableListOf<String>()

    private fun pinta(estado: TimeEntryStatus?) = compose.setContent {
        // Las letras de la app no cargan sin manifiesto: aquí sólo importa qué dice y qué pide.
        AvoqadoTheme { MaterialTheme(typography = Typography()) {
            TimeclockStatusCard(
                currentEntry = estado?.let {
                    TimeEntry(
                        id = "t1", staffId = "s1", staffName = "Ana", venueId = "v1", clockInTime = LocalDateTime.of(2026, 12, 28, 9, 0),
                        clockOutTime = null, jobRole = null, totalHours = null, breakMinutes = 0, status = it, checkInPhotoUrl = null,
                        breaks = emptyList(),
                    )
                },
                isLoading = false, onClockIn = { tocado += "entrada" }, onClockOut = { tocado += "salida" },
            )
        } }
    }

    @Test
    fun `P1 en descanso dice EN DESCANSO y al tocarla pide la salida, no la entrada`() {
        pinta(TimeEntryStatus.ON_BREAK)
        compose.onNodeWithText("EN DESCANSO", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Registrar Salida").performClick()
        assertThat(tocado).containsExactly("salida")
    }

    @Test
    fun `trabajando sigue igual`() {
        pinta(TimeEntryStatus.CLOCKED_IN)
        compose.onNodeWithText("TRABAJANDO", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `sin entrada sigue pidiendo la entrada`() {
        pinta(null)
        compose.onNodeWithText("Sin registro de entrada", useUnmergedTree = true).performClick()
        assertThat(tocado).containsExactly("entrada")
    }
}
