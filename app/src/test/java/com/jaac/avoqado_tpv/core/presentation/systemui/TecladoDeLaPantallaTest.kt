package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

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

    /**
     * hz:2d85d6fc:D10 (N86, 1-ene): hasta Android 10 cada cambio de medidas corre su propia animación. Si las barras empiezan a esconderse con el
     * teclado puesto (250 ms) y el teclado se guarda en ese rato (160 ms), la de las barras acababa después y regresaba la medida CON teclado:
     * la hoja crecía y se volvía a encoger.
     */
    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun `una hoja no regresa a la medida del teclado si las barras se esconden al mismo tiempo`() {
        lateinit var teclado: WindowInsets
        nodos(enVentana = true) {
            ModalBottomSheet(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                ImmersiveSystemUiEffect()
                teclado = WindowInsets.ime
                Text("Carrito")
            }
        }

        barrasYTecladoALaVez(ShadowDialog.getLatestDialog().window!!, teclado)
    }

    @Test
    fun `una pantalla tampoco`() {
        lateinit var teclado: WindowInsets
        lateinit var ventana: Window
        nodos {
            ventana = (LocalContext.current as Activity).window
            teclado = WindowInsets.ime
            Text("Cobrar")
        }
        applyTpvImmersiveMode(ventana)
        avisarCuandoSeGuardeElTeclado(ventana)

        barrasYTecladoALaVez(ventana, teclado)
    }

    private fun barrasYTecladoALaVez(ventana: Window, teclado: WindowInsets) {
        val vista = ventana.decorView
        val adjunto = ReflectionHelpers.getField<Any>(vista, "mAttachInfo")
        val raiz = ReflectionHelpers.getField<Any>(adjunto, "mViewRootImpl")
        fun llegan(barra: Int, alto: Int, ms: Long): Int {
            // Lo que el sistema le dice a la ventana: de ahí sale lo que se reparte a cada vista.
            ReflectionHelpers.getField<Rect>(adjunto, "mContentInsets").set(0, barra, 0, alto)
            ReflectionHelpers.getField<Rect>(raiz, "mPendingContentInsets").set(0, barra, 0, alto)
            vista.requestApplyInsets()
            shadowOf(Looper.getMainLooper()).idle()
            vista.viewTreeObserver.dispatchOnPreDraw() // aquí nada se dibuja, y las animaciones arrancan al dibujar
            shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
            return teclado.getBottom(Density(1f))
        }
        vista.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        vista.layout(0, 0, 720, 1280)
        // Robolectric corre cada animación completa al instante; así van cuadro por cuadro y se enciman, como en la terminal.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))

        llegan(barra = 48, alto = 446, ms = 1_000)
        assertThat(llegan(barra = 0, alto = 446, ms = 50)).isEqualTo(446)
        assertThat(llegan(barra = 0, alto = 0, ms = 1_000)).isEqualTo(0)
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
