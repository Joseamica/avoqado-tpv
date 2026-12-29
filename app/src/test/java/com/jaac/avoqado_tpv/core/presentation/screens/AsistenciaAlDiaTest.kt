package com.jaac.avoqado_tpv.core.presentation.screens

import android.app.Application
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.remote_command.presentation.LocalPantallaTapada
import com.jaac.avoqado_tpv.features.tables.presentation.ActividadSinRecursos
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/** hz:784afc7f:D3: cuándo vuelve a preguntar el Inicio por la asistencia. Qué hace con la respuesta: `AsistenciaSinRedTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class AsistenciaAlDiaTest {

    private val pantalla = Robolectric.buildActivity(ActividadSinRecursos::class.java).setup()
    private var abierta by mutableStateOf(false)
    private var tapada by mutableStateOf(false)
    private var lecturas = 0
    private var alLeer: suspend () -> Unit = {}

    @After
    fun cierra() {
        pantalla.pause().stop().destroy()
        pasa(1) // Un cuadro sin pintar deja a Compose esperándolo, y la siguiente prueba ya no pinta.
    }

    /**
     * Se compone en el segundo cuadro: el reloj de cuadros de Compose es uno para todas las pruebas y, al pintar el primero, adelanta la hora
     * hasta alcanzar a la prueba anterior. Con la lectura ya puesta, contaría esos minutos.
     */
    private fun abre() {
        pantalla.get().setContent {
            if (abierta) CompositionLocalProvider(LocalPantallaTapada provides tapada) { AsistenciaAlDia { lecturas++; alLeer() } }
        }
        shadowOf(Looper.getMainLooper()).idle()
        abierta = true
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pasa(segundos: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(segundos))

    @Test
    fun `cada 15 segundos con el Inicio a la vista, y se detiene al salir`() {
        abre()
        assertWithMessage("al abrir ya leyó el ViewModel").that(lecturas).isEqualTo(0)
        pasa(61)
        assertWithMessage("en un minuto").that(lecturas).isEqualTo(4)

        pantalla.pause()
        pasa(300)
        assertWithMessage("cinco minutos fuera de la pantalla").that(lecturas).isEqualTo(4)

        pantalla.resume()
        pasa(16)
        assertWithMessage("al regresar").that(lecturas).isEqualTo(5)
    }

    /** Codex r1 #1: si la respuesta no llega, salir del Inicio la suelta; si no, llegaría después de lo que lee el checador. */
    @Test
    fun `al salir del Inicio suelta la lectura que no ha contestado`() {
        var soltada = false
        alLeer = { try { awaitCancellation() } finally { soltada = true } }
        abre()
        pasa(76)
        assertWithMessage("una a la vez").that(lecturas).isEqualTo(1)
        assertThat(soltada).isFalse()

        pantalla.pause()
        pasa(1)
        assertThat(soltada).isTrue()
    }

    /** Codex r1 #5: el bloqueo y el mantenimiento a distancia se pintan encima sin pausar la pantalla. */
    @Test
    fun `con la terminal bloqueada no pregunta, y sigue al desbloquearla`() {
        abre()
        tapada = true
        pasa(300)
        assertThat(lecturas).isEqualTo(0)

        tapada = false
        pasa(16)
        assertThat(lecturas).isEqualTo(1)
    }

    /** `WelcomeScreen` pide Hilt y aquí no se puede pintar: se lee la fuente, como en `RecuadroPorPagarCableadoTest`. */
    @Test
    fun `el Inicio la usa con la lectura de fondo`() {
        val inicio = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/screens/WelcomeScreen.kt").readText()
        assertThat(inicio).containsMatch("(?m)^    AsistenciaAlDia\\(viewModel::ponerAlDiaLaAsistencia\\)")
    }
}
