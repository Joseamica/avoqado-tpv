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
import com.jaac.avoqado_tpv.features.shift.presentation.CachedShiftInfo
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * hz:ce2d6088:D1. La caja se abre también sin internet, pero el Inicio decía «Estado desconocido · Sin conexión al servidor» y apagaba
 * los botones de venta con «Sin conexión»: parecía que no se podía vender.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class FranjaDeCajaSinRedTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private var toques = 0

    private fun pintar(ultima: CachedShiftInfo?, puedeAbrir: Boolean? = true) {
        compose.setContent {
            AvoqadoTheme {
                // La letra de la app vive en los recursos y estas pruebas no los cargan.
                MaterialTheme(typography = Typography()) {
                    ShiftStatusBanner(shift = null, isOffline = true, cachedInfo = ultima, puedeAbrir = puedeAbrir, onClick = { toques++ })
                }
            }
        }
    }

    @Test
    fun `sin internet y sin caja guardada dice que se toca para abrirla`() {
        pintar(null)
        compose.onNodeWithText("Sin caja abierta en este aparato").assertIsDisplayed()
        compose.onNodeWithText("Sin conexión · toca para abrir la caja").assertIsDisplayed().performClick()
        assertThat(toques).isEqualTo(1)
    }

    @Test
    fun `sin internet, si lo ultimo que se supo es una caja cerrada, tambien`() {
        pintar(CachedShiftInfo(isOpen = false, staffName = "", cachedMinutesAgo = 5))
        compose.onNodeWithText("Caja cerrada").assertIsDisplayed()
        compose.onNodeWithText("Sin conexión · toca para abrir la caja").assertIsDisplayed()
    }

    /** Mesero o Cocina: sin internet no hay PIN de gerente, así que no se le invita a tocar (Codex r1). */
    @Test
    fun `a quien no puede abrir la caja le dice quien la abre`() {
        pintar(null, puedeAbrir = false)
        compose.onNodeWithText("Sin conexión · la abre un cajero o gerente").assertIsDisplayed()
        compose.onNodeWithText("Sin conexión · toca para abrir la caja").assertDoesNotExist()
    }

    @Test
    fun `tampoco lo invita si lo ultimo que se supo es una caja cerrada`() {
        pintar(CachedShiftInfo(isOpen = false, staffName = "", cachedMinutesAgo = 5), puedeAbrir = false)
        compose.onNodeWithText("Sin conexión · la abre un cajero o gerente").assertIsDisplayed()
    }

    /** Codex r4 H2 y H3: el servidor ya dijo que no, o la terminal nunca bajó sus ajustes. Ahí abrirla se rechaza. */
    @Test
    fun `si aqui no se puede abrir sin el servidor, no invita ni manda con nadie`() {
        pintar(null, puedeAbrir = null)
        compose.onNodeWithText("Sin caja abierta en este aparato").assertIsDisplayed()
        compose.onNodeWithText("Sin conexión al servidor").assertIsDisplayed()
    }

    @Test
    fun `con una caja abierta guardada no pide abrir otra`() {
        pintar(CachedShiftInfo(isOpen = true, staffName = "", cachedMinutesAgo = 5))
        compose.onNodeWithText("Caja abierta").assertIsDisplayed()
        compose.onNodeWithText("Sin conexión · último estado conocido (hace 5 min)").assertIsDisplayed()
        compose.onNodeWithText("Sin conexión · toca para abrir la caja").assertDoesNotExist()
    }

    /** `WelcomeScreenContent` pide Hilt y aquí no se puede pintar: se lee la fuente, como en `RecuadroPorPagarCableadoTest`. */
    @Test
    fun `sin caja, los botones de venta dicen que se abra la caja, tambien sin internet`() {
        val inicio = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/screens/WelcomeScreen.kt").readText()
        assertThat(inicio).contains("val motivoSinTurno = if (isOffline && abrirAqui == null) \"Sin conexión\" else \"Abre la caja primero\"")
        // La negativa sale de la MISMA decisión que usa Caja, y sin ajustes tampoco se invita (Codex r4 H2 y H3).
        assertThat(inicio).contains("ShiftState.Error)?.sePuedeAbrirAqui(isOffline) == false")
        assertThat(inicio).contains("val abrirAqui = puedeAbrirCaja.takeUnless { cajaNegada || faltanLosAjustes }")
        // Pago rápido, Mesas y Cobrar (que comparte su motivo con Cuentas por cobrar).
        assertThat(Regex("!canOperate -> motivoSinTurno").findAll(inicio).count()).isEqualTo(3)
        // El permiso de abrir llega a la franja, y es el que Inicio acaba de bajar (Codex r2 #4). Sin lista no se invita (Codex r3 B3).
        assertThat(inicio).contains("puedeAbrirCaja = permissions?.contains(\"tpv-shifts:create\") == true")
        assertThat(inicio).contains("ultimaListaGuardada()?.contains(\"tpv-shifts:create\") == true")
        assertThat(inicio).contains("puedeAbrirCaja = abrirAqui,")
        // «Usar caja» se lee en vivo de los ajustes, sin una copia que se quede vieja (Codex r3 B4).
        assertThat(inicio).contains("val isShiftSystemEnabled = tpvSettings.enableShifts")
    }
}
