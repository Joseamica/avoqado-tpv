package com.jaac.avoqado_tpv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * hz:a5bfc2b4:D1 · en una N86 (Android 9), «atrás» en el Inicio cerraba la app: sin proceso ni alarma, nadie sacaba la comanda del pedido
 * que esperaba su hora.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class AtrasNoCierraLaAppTest {

    class Actividad : ComponentActivity() {
        var vecesAtras = 0
        override fun moveTaskToBack(nonRoot: Boolean): Boolean {
            if (nonRoot) vecesAtras++
            return true
        }
    }

    private val actividad = Robolectric.buildActivity(Actividad::class.java).setup().get().apply { atrasNoCierraLaApp() }

    private fun atras() = actividad.onBackPressedDispatcher.onBackPressed()

    @Test
    fun `en el Inicio la app se va atras y sigue viva`() {
        repeat(2) { atras() }
        assertThat(actividad.vecesAtras).isEqualTo(2)
        assertThat(actividad.isFinishing).isFalse()
    }

    @Test
    fun `en una pantalla de adentro el atras es de la pantalla, como siempre`() {
        var dePantalla = 0
        val pantalla = actividad.onBackPressedDispatcher.addCallback(actividad) { dePantalla++ }
        atras()
        assertThat(dePantalla).isEqualTo(1)
        assertThat(actividad.vecesAtras).isEqualTo(0)
        assertThat(actividad.isFinishing).isFalse()

        pantalla.remove() // ya de regreso en el Inicio
        atras()
        assertThat(actividad.vecesAtras).isEqualTo(1)
    }

    @Test
    fun `una segunda ventana encima de otra si se cierra`() {
        shadowOf(actividad).setIsTaskRoot(false)
        atras()
        assertThat(actividad.vecesAtras).isEqualTo(0)
        assertThat(actividad.isFinishing).isTrue()
    }

    /** `MainActivity` no se puede crear aquí (Hilt y los SDK de cobro): se lee que lo ponga en `onCreate`, antes que las pantallas. */
    @Test
    fun `MainActivity lo pone al crearse, antes que sus pantallas`() {
        val alCrearse = File("src/main/java/com/jaac/avoqado_tpv/MainActivity.kt").readText()
            .substringAfter("super.onCreate(estado)").substringBefore("setContent {")
        assertThat(alCrearse).contains("atrasNoCierraLaApp()")
    }
}
