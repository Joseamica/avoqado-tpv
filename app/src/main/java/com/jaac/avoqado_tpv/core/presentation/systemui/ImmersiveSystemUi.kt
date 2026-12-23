package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Activity
import android.graphics.Rect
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
import androidx.core.view.WindowCompat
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
 * encabezado se salía de la pantalla y quedaba un hueco sobre las teclas (PAX, 22-dic). Al salir de la pantalla vuelve el del manifiesto.
 */
@Composable
fun TecladoSinEmpujarEffect() {
    val ventana = (LocalContext.current as? Activity)?.window ?: return
    // Con la pantalla al frente, no mientras exista: al pasar de una a otra, la que sale se pausa ANTES de que ésta lo pida.
    LifecycleResumeEffect(ventana) {
        @Suppress("DEPRECATION")
        ventana.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Esto corre dos veces: al pausarse y al irse. La segunda ya no es suya: se lo quitaría a la pantalla que llegó.
        var suyo = true
        onPauseOrDispose {
            if (suyo) ventana.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
            suyo = false
        }
    }
}

/**
 * Hasta Android 10, si el teclado se guarda mientras es Android el que empuja la pantalla (`adjustPan`), nadie le avisa a Compose:
 * `imePadding()` se queda con el alto del teclado y media pantalla en blanco, también al volver a entrar (N86, 23-dic). Una vez por ventana.
 */
fun avisarCuandoSeGuardeElTeclado(ventana: Window) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
    val vista = ventana.decorView
    var antes = 0
    vista.viewTreeObserver.addOnGlobalLayoutListener {
        val abajo = Rect().also(vista::getWindowVisibleDisplayFrame).bottom
        if (abajo > antes) vista.requestApplyInsets()
        antes = abajo
    }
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
