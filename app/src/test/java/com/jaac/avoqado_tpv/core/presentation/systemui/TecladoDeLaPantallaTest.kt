package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.Window
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration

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
        val ventana = comoLaDeLaApp().setup().get().window.also(::applyTpvImmersiveMode).also(::avisarCuandoSeGuardeElTeclado)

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
     * hz:2d85d6fc:D10 (N86, 1-ene): hasta Android 10 cada cambio de medidas corre su propia animación, desde la que recuerda cada vista. Con las
     * barras escondiéndose (250 ms) y el teclado guardándose (160 ms) a la vez, la hoja crecía y se volvía a encoger; y ya sin teclado, brincaba.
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

    /**
     * hz:2d85d6fc:D10 (N86, 1-ene, 4 de 73): en un mismo pase, Android 9 reparte las medidas ANTES de anotar que ya nada tapa la ventana. Si ese
     * pase no reacomoda nada (las barras se esconden), nadie lo corregía y la hoja se quedaba a la mitad hasta el siguiente toque.
     */
    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun `una hoja se entera de que el teclado se fue aunque ese pase no reacomode nada`() {
        lateinit var teclado: WindowInsets
        nodos(enVentana = true) {
            ModalBottomSheet(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                ImmersiveSystemUiEffect()
                teclado = WindowInsets.ime
                Text("Carrito")
            }
        }

        elTecladoSeVaSinReacomodar(ShadowDialog.getLatestDialog().window!!, teclado)
    }

    @Test
    fun `una pantalla tambien se entera`() {
        lateinit var teclado: WindowInsets
        val cobrar = comoLaDeLaApp()
        cobrar.setup().get().setContent {
            teclado = WindowInsets.ime
            Text("Cobrar")
        }
        esperar()
        val ventana = cobrar.get().window
        applyTpvImmersiveMode(ventana)
        avisarCuandoSeGuardeElTeclado(ventana)

        elTecladoSeVaSinReacomodar(ventana, teclado)
        cobrar.pause().stop().destroy()
    }

    /** Sin barra de título: con ella, Android se queda con el reparto cuando lo único que cambia es lo que tapa. */
    private fun comoLaDeLaApp() =
        Robolectric.buildActivity(ComponentActivity::class.java).apply { get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }

    private fun elTecladoSeVaSinReacomodar(ventana: Window, teclado: WindowInsets) {
        val vista = ventana.decorView
        val adjunto = ReflectionHelpers.getField<Any>(vista, "mAttachInfo")
        val raiz = ReflectionHelpers.getField<Any>(adjunto, "mViewRootImpl")
        fun contesta(barra: Int, teclado: Int) {
            ReflectionHelpers.getField<Rect>(raiz, "mPendingContentInsets").set(0, barra, 0, 0) // el teclado sólo tapa: no cambia el contenido
            ReflectionHelpers.getField<Rect>(raiz, "mPendingVisibleInsets").set(0, barra, 0, teclado)
        }
        esperar()
        contesta(barra = 48, teclado = 446)
        vista.requestLayout()
        vista.requestApplyInsets()
        esperar()
        assertThat(teclado.getBottom(Density(1f))).isEqualTo(446)
        contesta(barra = 0, teclado = 446)
        vista.requestLayout()
        esperar()

        // El pase es el de Android, no uno imitado: esconder las barras le pregunta al sistema, y en la respuesta ya no viene el teclado.
        contesta(barra = 0, teclado = 0)
        ReflectionHelpers.setField(raiz, "mForceNextWindowRelayout", true)
        ReflectionHelpers.callInstanceMethod<Unit>(raiz, "scheduleTraversals")
        esperar()

        assertThat(teclado.getBottom(Density(1f))).isEqualTo(0)

        // Lo que dejó el registro de la N86 en una vuelta mala: ya guardado, llega tarde una medida vieja, se reparte, y en ese mismo pase Android la
        // corrige. Quien sólo mira antes de dibujar lee «guardado» las dos veces y no se entera de lo que se repartió en medio.
        var tarde = true
        vista.setOnApplyWindowInsetsListener { v, medidas -> v.onApplyWindowInsets(medidas).also { if (tarde) contesta(barra = 0, teclado = 0) } }
        contesta(barra = 0, teclado = 446)
        ReflectionHelpers.setField(raiz, "mForceNextWindowRelayout", true)
        vista.requestLayout()
        vista.requestApplyInsets()
        esperar()
        tarde = false

        assertThat(teclado.getBottom(Density(1f))).isEqualTo(0)
    }

    private fun barrasYTecladoALaVez(ventana: Window, teclado: WindowInsets) {
        val vista = ventana.decorView
        val adjunto = ReflectionHelpers.getField<Any>(vista, "mAttachInfo")
        val raiz = ReflectionHelpers.getField<Any>(adjunto, "mViewRootImpl")
        fun llegan(barra: Int, alto: Int, encima: Int = 0) {
            // Lo que el sistema le dice a la ventana: de ahí sale lo que se reparte a cada vista. [encima] sólo tapa: no cambia ninguna medida.
            ReflectionHelpers.getField<Rect>(adjunto, "mContentInsets").set(0, barra, 0, alto)
            ReflectionHelpers.getField<Rect>(raiz, "mPendingContentInsets").set(0, barra, 0, alto)
            ReflectionHelpers.getField<Rect>(adjunto, "mVisibleInsets").set(0, encima, 0, 0)
            ReflectionHelpers.getField<Rect>(raiz, "mPendingVisibleInsets").set(0, encima, 0, 0)
            vista.requestApplyInsets()
            vista.post { vista.viewTreeObserver.dispatchOnPreDraw() } // aquí una hoja no se dibuja, y las animaciones arrancan al dibujar
        }
        vista.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        vista.layout(0, 0, 720, 1280)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)) // los cuadros de la terminal; Robolectric no lo regresa solo
        try {
            llegan(barra = 48, alto = 446)
            esperar()
            llegan(barra = 48, alto = 446, encima = 48) // algo asoma encima mientras se escribe
            esperar()
            assertThat(teclado.getBottom(Density(1f))).isEqualTo(446)
            val medidas = mutableListOf<Int>()
            vista.post(object : Runnable {
                override fun run() {
                    medidas += teclado.getBottom(Density(1f))
                    if (medidas.size < 250) vista.postDelayed(this, 8)
                }
            })
            llegan(barra = 0, alto = 446)
            vista.postDelayed({ llegan(barra = 0, alto = 0) }, 50) // a media animación de las barras
            vista.postDelayed({ llegan(barra = 0, alto = 0, encima = 48) }, 600) // ya sin teclado, las barras asoman encima y se van
            vista.postDelayed({ llegan(barra = 0, alto = 0) }, 1_000)
            esperar(segundos = 3)
            assertThat(teclado.getBottom(Density(1f))).isEqualTo(0)
            assertThat(medidas).hasSize(250)
            // Una vez guardado, la medida del teclado no vuelve ni un cuadro: el carrito brincaba, y 1 de 18 veces se quedaba así (N86, 1-ene).
            assertThat(medidas.dropWhile { it > 0 }.filter { it > 0 }).isEmpty()
        } finally {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        }
    }

    private fun alGuardarElTecladoPregunta(ventana: Window) {
        val vista = ventana.decorView
        var preguntas = 0
        vista.setOnApplyWindowInsetsListener { v, margenes -> v.onApplyWindowInsets(margenes).also { preguntas++ } }
        val adjunto = ReflectionHelpers.getField<Any>(vista, "mAttachInfo")
        val loQueTapa = listOf(
            ReflectionHelpers.getField<Rect>(adjunto, "mVisibleInsets"),
            ReflectionHelpers.getField<Rect>(ReflectionHelpers.getField(adjunto, "mViewRootImpl"), "mPendingVisibleInsets"),
        )
        fun teclado(alto: Int): Int {
            loQueTapa.forEach { it.bottom = alto }
            if (alto > 0) {
                vista.requestApplyInsets() // al salir, Android se lo reparte a la pantalla
                esperar()
            }
            preguntas = 0
            vista.viewTreeObserver.dispatchOnPreDraw()
            esperar()
            return preguntas
        }
        esperar()

        assertThat(teclado(446)).isEqualTo(0) // puesto: no hay nada que corregir
        assertThat(teclado(0)).isAtLeast(1)
        assertThat(teclado(0)).isEqualTo(0) // nada cambió: no se pregunta en cada cuadro
    }
}
