package com.jaac.avoqado_tpv.core.presentation.screens

import android.app.Application
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.tables.presentation.ActividadSinRecursos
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
    private var laPide by mutableStateOf(true)
    private var lecturas = 0

    @After
    fun cierra() {
        pantalla.pause().stop().destroy()
        pasa(1) // Un cuadro sin pintar deja a Compose esperándolo, y la siguiente prueba ya no pinta.
    }

    private fun abre() {
        pantalla.get().setContent { AsistenciaAlDia(laPide) { lecturas++ } }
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

    @Test
    fun `si el negocio no pide la entrada no pregunta, y empieza en cuanto la pide`() {
        laPide = false
        abre()
        pasa(300)
        assertThat(lecturas).isEqualTo(0)

        laPide = true
        pasa(16)
        assertThat(lecturas).isEqualTo(1)
    }

    /** `WelcomeScreen` pide Hilt y aquí no se puede pintar: se lee la fuente, como en `RecuadroPorPagarCableadoTest`. */
    @Test
    fun `el Inicio la usa con el ajuste del negocio y la lectura de fondo`() {
        val inicio = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/screens/WelcomeScreen.kt").readText()
        assertThat(inicio).containsMatch("(?m)^    AsistenciaAlDia\\(requireClockInToLogin, viewModel::ponerAlDiaLaAsistencia\\)")
    }
}
