package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
    var puesto = false
    vista.viewTreeObserver.addOnGlobalLayoutListener {
        val ahora = ViewCompat.getRootWindowInsets(vista)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (puesto && !ahora) vista.requestApplyInsets()
        puesto = ahora
    }
    // Ahí mismo, cada cambio de medidas corre su propia animación: la de esconder las barras, empezada con el teclado puesto, acababa después que la
    // del teclado y regresaba la medida CON teclado. Quien va arriba de Compose se queda las animaciones y a él le llega sólo la medida final.
    ViewCompat.setWindowInsetsAnimationCallback(
        ventana.findViewById(android.R.id.content),
        object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
            override fun onProgress(insets: WindowInsetsCompat, runningAnimations: List<WindowInsetsAnimationCompat>) = insets
        },
    )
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
