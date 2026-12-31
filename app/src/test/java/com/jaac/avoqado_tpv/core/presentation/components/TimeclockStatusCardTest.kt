package com.jaac.avoqado_tpv.core.presentation.components

import android.app.Application
import android.content.ComponentName
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.tables.presentation.ActividadSinRecursos
import com.jaac.avoqado_tpv.features.timeclock.data.Asistencia
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import kotlinx.coroutines.awaitCancellation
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
    private val compose = createAndroidComposeRule<ActividadSinRecursos>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ActividadSinRecursos::class.java))
        }
    }).around(compose)

    private val tocado = mutableListOf<String>()

    private fun turno(estado: TimeEntryStatus) = TimeEntry(
        id = "t1", staffId = "s1", staffName = "Ana", venueId = "v1", clockInTime = LocalDateTime.of(2026, 12, 28, 9, 0),
        clockOutTime = null, jobRole = null, totalHours = null, breakMinutes = 0, status = estado, checkInPhotoUrl = null,
        breaks = emptyList(),
    )

    private fun pinta(estado: TimeEntryStatus?) = pinta(Asistencia(estado?.let(::turno)))

    private fun pinta(asistencia: Asistencia, alPreguntar: suspend () -> Unit = {}) = compose.setContent {
        // Las letras de la app no cargan sin manifiesto: aquí sólo importa qué dice y qué pide.
        AvoqadoTheme { MaterialTheme(typography = Typography()) {
            TimeclockStatusCard(asistencia, isLoading = false, onChecar = { accion, turno -> tocado += "$accion:$turno" }, alPreguntar = alPreguntar)
        } }
    }

    /** hz:47a60776:D2 — tocar la tarjeta para verla marcaba la salida, sin preguntar. */
    @Test
    fun `P1 con turno abierto, tocar la tarjeta no marca nada`() {
        pinta(TimeEntryStatus.CLOCKED_IN)
        compose.onNodeWithText("TRABAJANDO", useUnmergedTree = true).performClick()
        compose.onNodeWithText("¿Registrar tu salida?").assertDoesNotExist()
        assertThat(tocado).isEmpty()
    }

    @Test
    fun `P1 «Registrar salida» pregunta primero, con la hora de entrada, y «Cancelar» no marca nada`() {
        pinta(TimeEntryStatus.CLOCKED_IN)
        compose.onNodeWithText("Registrar salida").performClick()
        compose.onNodeWithText("¿Registrar tu salida?").assertIsDisplayed()
        compose.onNodeWithText("Entraste a las 9:00", substring = true).assertIsDisplayed()
        assertThat(tocado).isEmpty()

        compose.onNodeWithText("Cancelar").performClick()
        compose.onNodeWithText("¿Registrar tu salida?").assertDoesNotExist()
        assertThat(tocado).isEmpty()
    }

    @Test
    fun `P1 en descanso dice EN DESCANSO y al confirmar pide la salida, una sola vez`() {
        pinta(TimeEntryStatus.ON_BREAK)
        compose.onNodeWithText("EN DESCANSO", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Registrar salida").performClick()
        // El botón de la tarjeta y el de la ventana dicen lo mismo: el de la ventana es el último.
        val confirmar = compose.onAllNodesWithText("Registrar salida").onLast().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { confirmar(); confirmar() } // dos toques antes de que se quite la ventana
        assertThat(tocado).containsExactly("SALIDA:t1") // el turno que vio
    }

    @Test
    fun `el botón de la salida se alcanza con el dedo`() {
        pinta(TimeEntryStatus.CLOCKED_IN)
        compose.onNodeWithText("Registrar salida").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `sin entrada sigue pidiendo la entrada`() {
        pinta(null)
        compose.onNodeWithText("Sin registro de entrada", useUnmergedTree = true).performClick()
        assertThat(tocado).containsExactly("ENTRADA:")
    }

    // ───────────── Sin internet (hz:47a60776:D2) ─────────────

    @Test
    fun `P1 sin conexion dice que es lo ultimo que supo, y deja marcar la salida de quien si entro en otro aparato`() {
        pinta(Asistencia(null, sinConexion = true))
        compose.onNodeWithText("Sin conexión: es lo último que supo esta terminal. ¿No es así?").assertIsDisplayed()
        compose.onNodeWithText("Marcar salida").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Esta terminal no sabe a qué hora entraste.").assertIsDisplayed()
        assertThat(tocado).isEmpty()
        compose.onNodeWithText("Registrar salida").performClick()
        assertThat(tocado).containsExactly("SALIDA:") // sin turno: el SERVIDOR busca el abierto
    }

    /** Codex r4 #1: entró ayer aquí mismo y nadie marcó su salida. La terminal sí sabe de qué turno es. */
    @Test
    fun `P1 la salida de un turno que ya se dio por acabado dice cual es`() {
        pinta(Asistencia(null, sinConexion = true, sinSalida = turno(TimeEntryStatus.CLOCKED_IN)))
        compose.onNodeWithText("Sin registro de entrada", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Marcar salida").performClick()
        compose.onNodeWithText("Entraste el 28 dic", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Registrar salida").performClick()
        assertThat(tocado).containsExactly("SALIDA:t1")
    }

    @Test
    fun `P1 sin conexion deja marcar la entrada de quien ya habia salido en otro aparato`() {
        pinta(Asistencia(turno(TimeEntryStatus.CLOCKED_IN), sinConexion = true))
        compose.onNodeWithText("Marcar entrada").performClick()
        compose.onNodeWithText("Esta terminal te tiene trabajando desde las 9:00", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Registrar entrada").performClick()
        assertThat(tocado).containsExactly("ENTRADA:")
    }

    /** Codex r10 #3: quería regresar de su descanso, y otra entrada no lo termina. Se deja: puede haber salido en otro aparato. */
    @Test
    fun `P1 sin conexion y en descanso, la entrada avisa que no termina el descanso`() {
        pinta(Asistencia(turno(TimeEntryStatus.ON_BREAK), sinConexion = true))
        compose.onNodeWithText("Marcar entrada").performClick()
        compose.onNodeWithText("Tu regreso se marca en el reloj checador de la tablet", substring = true).assertIsDisplayed()
        assertThat(tocado).isEmpty()
    }

    @Test
    fun `lo que se checo aqui y sigue por subir lo dice, y ya no pregunta si no es asi`() {
        pinta(Asistencia(turno(TimeEntryStatus.CLOCKED_IN), sinConexion = true, porEnviar = true))
        compose.onNodeWithText("Por enviar: se manda sola.").assertIsDisplayed()
        compose.onNodeWithText("¿No es así?", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Registrar salida").assertIsDisplayed()
    }

    @Test
    fun `P1 no deja confirmar hasta saber si pide foto, y si nadie contesta espera 3 s`() {
        compose.mainClock.autoAdvance = false
        pinta(Asistencia(turno(TimeEntryStatus.CLOCKED_IN))) { awaitCancellation() }
        compose.onNodeWithText("Registrar salida").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodesWithText("Registrar salida").onLast().assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(3_000)
        compose.onAllNodesWithText("Registrar salida").onLast().assertIsEnabled()
    }

    @Test
    fun `P1 el aviso de una checada se queda hasta «Entendido»`() {
        compose.setContent { AvoqadoTheme { MaterialTheme(typography = Typography()) { AvisoDeLaChecada("Tu salida no se registró.") { tocado += "leído" } } } }
        compose.onNodeWithText("Tu salida no se registró.").assertIsDisplayed()
        compose.onNodeWithText("Entendido").assertHeightIsAtLeast(48.dp).performClick()
        assertThat(tocado).containsExactly("leído")
    }
}
