package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.lifecycle.compose.LifecycleResumeEffect
import timber.log.Timber

fun applyTpvImmersiveMode(window: Window) {
    runCatching {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        window.decorView.post {
            runCatching {
                WindowInsetsControllerCompat(window, window.decorView)
                    .hide(WindowInsetsCompat.Type.systemBars())
            }.onFailure { error ->
                Timber.w(error, "Could not reapply TPV immersive mode")
            }
        }
    }.onFailure { error ->
        Timber.w(error, "Could not apply TPV immersive mode")
    }
}

/**
 * Para una pantalla que ya se acomoda con `imePadding()`: que Android no la empuje además hacia arriba al salir el teclado. Con los dos, el
 * encabezado se salía de la pantalla y quedaba un hueco sobre las teclas (PAX, 22-dic). Al salir de la pantalla queda como estaba.
 */
@Composable
fun TecladoSinEmpujarEffect() {
    val ventana = (LocalContext.current as? Activity)?.window ?: return
    // Con la pantalla al frente, no mientras exista: al pasar de una a otra, la que sale se pausa ANTES de que ésta lo pida.
    LifecycleResumeEffect(ventana) {
        val antes = ventana.attributes.softInputMode
        @Suppress("DEPRECATION")
        ventana.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onPauseOrDispose { ventana.setSoftInputMode(antes) }
    }
}

/**
 * Hasta Android 10, si el teclado se guarda mientras es Android el que empuja la pantalla (`adjustPan`), nadie le avisa a Compose:
 * `imePadding()` se queda con el alto del teclado y media pantalla en blanco, también al volver a entrar (N86, 23-dic). Una vez por ventana: la de
 * la app, desde `MainActivity`; la de cada hoja o diálogo, desde [ImmersiveSystemUiEffect] (hz:2d85d6fc:D10).
 */
fun avisarCuandoSeGuardeElTeclado(ventana: Window) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
    val vista = ventana.decorView
    fun tecladoPuesto() = ViewCompat.getRootWindowInsets(vista)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    // Lo último que se le repartió a la pantalla, contra lo que Android dice al dibujar: en un mismo pase reparte las medidas ANTES de anotar que el
    // teclado ya no tapa, a veces varias seguidas, y nadie lo corregía: la hoja se quedaba a la mitad hasta el siguiente toque (N86, 1-ene).
    var repartidoConTeclado = false
    vista.viewTreeObserver.addOnPreDrawListener {
        if (repartidoConTeclado && !tecladoPuesto()) {
            repartidoConTeclado = false // el siguiente reparto dice cómo quedó: si vuelve a traer el teclado, se pide otra vez
            vista.requestApplyInsets()
        }
        true
    }
    // Ahí mismo, la librería anima cada cambio de medidas desde la que recuerda, y cada vista recuerda la suya: la de Compose se quedaba con el
    // teclado puesto y, al moverse las barras, la pantalla se encogía otra vez, a veces para siempre. Sin esa animación, a Compose le llega la medida
    // de ahora y ya. Se quita antes de cada reparto, que baja de aquí hacia Compose, porque él la vuelve a poner cuando la necesita.
    ventana.findViewById<View>(android.R.id.content).setOnApplyWindowInsetsListener { v, medidas ->
        repartidoConTeclado = tecladoPuesto()
        v.sinAnimarMedidas()
        v.onApplyWindowInsets(medidas)
    }
}

private fun View.sinAnimarMedidas() {
    if (getTag(androidx.core.R.id.tag_window_insets_animation_callback) != null) ViewCompat.setWindowInsetsAnimationCallback(this, null)
    (this as? ViewGroup)?.children?.forEach { it.sinAnimarMedidas() }
}

/**
 * Para una ventana con botones donde se escribe, junto con [enLoQueDejaElTeclado]: con lo de fábrica, Android 9 la deja centrada y el teclado tapa
 * los botones; «Guardar» de la nota no se veía sin tocar «Atrás» (N86, 1-ene, hz:2d85d6fc:D19). Va con [ImmersiveSystemUiEffect].
 */
val VentanaDondeSeEscribe = DialogProperties(decorFitsSystemWindows = false)

/** Con `decorFitsSystemWindows = false`, Android 9 no oscurece lo que queda detrás y la ventana se confunde con la pantalla (N86, 2-ene). */
@Composable
fun FondoOscuroEffect() {
    val view = LocalView.current
    DisposableEffect(view) {
        (view.parent as? DialogWindowProvider)?.window?.run {
            setDimAmount(0.6f) // lo que pone Android en las demás
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        onDispose {}
    }
}

/**
 * La ventana mide lo alto de la pantalla, sin que se note, y lo suyo se centra en lo que deja libre el teclado. Con `imePadding()` a secas no crecía
 * al salir el teclado, y lo que éste tapaba se le quitaba a la casilla: se veían los botones, pero no lo que se escribía (N86, 2-ene).
 */
fun Modifier.enLoQueDejaElTeclado(alTocarFuera: () -> Unit): Modifier = composed {
    FondoOscuroEffect()
    val cerrar by rememberUpdatedState(alTocarFuera)
    var loSuyo by remember { mutableStateOf(Rect.Zero) }
    fillMaxHeight()
        .pointerInput(Unit) { detectTapGestures { if (it.y < loSuyo.top || it.y > loSuyo.bottom) cerrar() } }
        .imePadding()
        .wrapContentHeight()
        .onGloballyPositioned { loSuyo = it.boundsInRoot() }
}

/**
 * `imePadding()` para un pedazo de pantalla que tiene algo debajo (en «Cobrar», la barra del total): sube sólo lo que el teclado le tapa a él, no el
 * teclado entero. Va con [TecladoSinEmpujarEffect].
 */
fun Modifier.arribaDelTeclado(): Modifier = composed {
    var loDeAbajo by remember { mutableIntStateOf(0) }
    onGloballyPositioned { loDeAbajo = (it.findRootCoordinates().size.height - it.boundsInRoot().bottom.toInt()).coerceAtLeast(0) }
        .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets(bottom = loDeAbajo)))
}

@Composable
fun ImmersiveSystemUiEffect() {
    val view = LocalView.current

    DisposableEffect(view) {
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window

        if (dialogWindow == null) {
            // Un menú (Popup) no trae Window: se pide en su propia vista raíz. Si no, al tomar el foco regresa la barra del sistema.
            @Suppress("DEPRECATION")
            view.rootView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            onDispose {}
        } else {
            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) {
                    applyTpvImmersiveMode(dialogWindow)
                }
            }

            applyTpvImmersiveMode(dialogWindow)
            avisarCuandoSeGuardeElTeclado(dialogWindow)
            dialogWindow.decorView.viewTreeObserver
                .addOnWindowFocusChangeListener(focusListener)

            onDispose {
                val observer = dialogWindow.decorView.viewTreeObserver
                if (observer.isAlive) {
                    observer.removeOnWindowFocusChangeListener(focusListener)
                }
            }
        }
    }
}
