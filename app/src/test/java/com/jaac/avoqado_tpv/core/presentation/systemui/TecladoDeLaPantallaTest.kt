package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.Window
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle.State.RESUMED
import androidx.lifecycle.Lifecycle.State.STARTED
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.File

/**
 * hz:9a3fa1e1:D4 (N86, 23-dic): con la propina a medio escribir, la terminal se dormía; al despertarla y cerrar el teclado, «Cobrar» se quedaba
 * con media pantalla en blanco, también al salir y volver a entrar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class TecladoDeLaPantallaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private class Pantalla : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    /** Sin escribirlo, Android 9 lo calcula otra vez cada vez que la ventana vuelve a verse y borra lo que pidió la pantalla. */
    @Test
    fun `el manifiesto dice el modo del teclado`() {
        val actividad = File("src/main/AndroidManifest.xml").readText().substringAfter("android:name=\".MainActivity\"").substringBefore("<intent-filter>")

        assertThat(actividad).contains("android:windowSoftInputMode=\"adjustPan\"")
    }

    /** hz:52f9dbb7:D2: sin `uiMode`, el cambio solo de noche a día destruye la pantalla y cierra la hoja de la mesa. */
    @Test
    fun `el manifiesto no vuelve a crear la pantalla al cambiar el modo noche`() {
        val actividad = File("src/main/AndroidManifest.xml").readText().substringAfter("android:name=\".MainActivity\"").substringBefore("<intent-filter>")

        assertThat(actividad.substringAfter("android:configChanges=\"").substringBefore("\"").split("|")).contains("uiMode")
    }

    @Test
    fun `la pantalla al frente pide su modo de teclado y al irse lo regresa, sin quitarselo a la que llego`() {
        val seVa = Pantalla()
        val llega = Pantalla()
        var sigue by mutableStateOf(true)
        lateinit var ventana: Window
        nodos {
            ventana = (LocalContext.current as Activity).window
            if (sigue) CompositionLocalProvider(LocalLifecycleOwner provides seVa) { TecladoSinEmpujarEffect() }
            CompositionLocalProvider(LocalLifecycleOwner provides llega) { TecladoSinEmpujarEffect() }
        }
        fun modo() = ventana.attributes.softInputMode and SOFT_INPUT_MASK_ADJUST
        ventana.setSoftInputMode(SOFT_INPUT_ADJUST_PAN) // el del manifiesto

        seVa.lifecycle.currentState = RESUMED
        assertThat(modo()).isEqualTo(SOFT_INPUT_ADJUST_RESIZE)
        seVa.lifecycle.currentState = STARTED
        assertThat(modo()).isEqualTo(SOFT_INPUT_ADJUST_PAN)
        llega.lifecycle.currentState = RESUMED
        sigue = false
        esperar()

        assertThat(modo()).isEqualTo(SOFT_INPUT_ADJUST_RESIZE)
    }

    @Test
    fun `cuando el teclado se guarda se le vuelve a preguntar a Android cuanto mide`() {
        val ventana = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().window.also(::avisarCuandoSeGuardeElTeclado)

        alGuardarElTecladoPregunta(ventana)
    }

    /**
     * hz:2d85d6fc:D10 (N86, 31-dic): en «Cobrar», al elegir un cliente escribiendo su nombre, la hoja del carrito se quedaba a la mitad, sin
     * productos y con otro «Cobrar» debajo. Cada hoja es otra ventana, con su propio `imePadding()`.
     */
    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun `una hoja tambien vuelve a preguntar cuando el teclado se guarda`() {
        nodos(enVentana = true) {
            ModalBottomSheet(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                ImmersiveSystemUiEffect()
                Text("Carrito")
            }
        }

        alGuardarElTecladoPregunta(ShadowDialog.getLatestDialog().window!!)
    }

    private fun alGuardarElTecladoPregunta(ventana: Window) {
        val vista = ventana.decorView
        var preguntas = 0
        vista.setOnApplyWindowInsetsListener { v, margenes -> v.onApplyWindowInsets(margenes).also { preguntas++ } }
        val tapado = ReflectionHelpers.getField<Rect>(ReflectionHelpers.getField(vista, "mAttachInfo"), "mVisibleInsets")
        fun teclado(alto: Int): Int {
            preguntas = 0
            tapado.bottom = alto
            vista.viewTreeObserver.dispatchOnGlobalLayout()
            esperar()
            return preguntas
        }
        esperar()

        assertThat(teclado(446)).isEqualTo(0) // al salir, Android ya avisa cuando le toca
        assertThat(teclado(0)).isAtLeast(1)
        assertThat(teclado(0)).isEqualTo(0) // nada cambió: no se pregunta en cada cuadro
    }
}
