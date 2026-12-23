package com.jaac.avoqado_tpv.features.tables.presentation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Lo que esperan Chrome y Firefox antes de aceptar un clic en un aviso que acaba de abrirse. */
internal const val RECIEN_ABIERTO_MS = 500L

/** Lo que mide un dedo: el segundo toque de un doble toque cae más cerca que esto. */
private val MISMO_LUGAR = 48.dp

private const val TAPADA = Long.MAX_VALUE

/** Dónde y cuándo entró el último toque, en la pantalla del aparato: una hoja o el recibo son otra ventana, con sus propias coordenadas. */
private var ultimoToque = Offset.Unspecified
private var ultimoToqueMs = 0L

/**
 * hz:9a3fa1e1:D4 (N86, 23-dic): el segundo toque de un doble toque caía en lo que acababa de salir debajo del dedo. «Listo» del recibo cobraba en
 * efectivo la parte que faltaba y «Agregar» mandaba la ronda a cocina. Va en la raíz de cada pantalla y cada ventana de Mesas (nunca una dentro de
 * otra; la que no la lleve tampoco anota dónde se tocó): durante su primer medio segundo, o el primero desde que se quita lo que la tapaba, no toma un toque en el mismo lugar que el de antes de que
 * saliera. En otro lugar entra siempre, y dos toques seguidos al mismo producto también: quien trabaja rápido no pierde toques.
 *
 * [loQueSeVe]: lo que cambia debajo del dedo sin abrir otra ventana ni otra pantalla: una lista que por fin llega, un renglón que se quita.
 * El teclado no hace falta decirlo: al salir o guardarse mueve los botones, y cuenta solo.
 */
internal fun Modifier.sinDobleToque(loQueSeVe: Any? = null): Modifier = composed {
    // `composed`: en una ventana tiene que leer SU foco, no el de la pantalla que la abre.
    val ventana = LocalWindowInfo.current
    val teclado = WindowInsets.ime.getBottom(LocalDensity.current)
    val desde = remember { mutableLongStateOf(TAPADA) }
    // En el mismo cuadro del cambio: lo de abajo corre después de pintar, y el toque que caía en medio entraba.
    DisposableEffect(ventana, loQueSeVe, teclado) {
        desde.longValue = TAPADA
        onDispose {}
    }
    LaunchedEffect(ventana, loQueSeVe, teclado) {
        snapshotFlow { ventana.isWindowFocused }.collect { alFrente -> desde.longValue = if (alFrente) SystemClock.uptimeMillis() else TAPADA }
    }
    val cambios = remember { mutableIntStateOf(0) }
    DisposableEffect(loQueSeVe) {
        cambios.intValue++
        onDispose {}
    }
    // El teclado es otra ventana y lo que se toca en él no se anota: dos toques en su lupa lo guardaban y mandaban la ronda, que quedaba debajo.
    val tapaAhora by rememberUpdatedState(teclado)
    val vista = LocalView.current
    val destapado = remember { mutableStateOf(0 to 0L) } // cuánto tapaba, desde abajo, y cuándo se movió
    DisposableEffect(teclado) {
        onDispose {
            val ahora = SystemClock.uptimeMillis()
            val (alto, cuando) = destapado.value
            destapado.value = maxOf(teclado, if (ahora - cuando < RECIEN_ABIERTO_MS) alto else 0) to ahora
        }
    }
    val lugar = remember { mutableStateOf<LayoutCoordinates?>(null) }
    onPlaced { lugar.value = it }.pointerInput(Unit) {
        awaitEachGesture {
            val toque = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val coordenadas = lugar.value?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val aqui = coordenadas.localToScreen(toque.position)
            val esElDeAntes = ultimoToqueMs < desde.longValue && ultimoToque.isSpecified && (aqui - ultimoToque).getDistance() < MISMO_LUGAR.toPx()
            val (alto, cuando) = destapado.value
            // También lo que la pantalla cree tapado todavía: el teclado deja de tomar toques un instante antes de que Android lo avise.
            val tapado = maxOf(tapaAhora, if (toque.uptimeMillis - cuando < RECIEN_ABIERTO_MS) alto else 0)
            val ibaAlTeclado = coordenadas.localToRoot(toque.position).y > coordenadas.findRootCoordinates().size.height - tapado
            if (!ibaAlTeclado && (!esElDeAntes || toque.uptimeMillis - desde.longValue >= RECIEN_ABIERTO_MS)) {
                ultimoToque = aqui
                ultimoToqueMs = toque.uptimeMillis
                // Un botón hace lo suyo al SOLTAR. Si con el dedo abajo llegó la cuenta o terminó el cobro, ese final ya cae en otro botón.
                val antes = cambios.intValue
                do {
                    val sigue = awaitPointerEvent(PointerEventPass.Initial).changes
                    if (cambios.intValue != antes) sigue.forEach { if (!it.pressed) it.consume() }
                } while (sigue.any { it.pressed })
                return@awaitEachGesture
            }
            if (ibaAlTeclado) vista.requestApplyInsets() // si el aviso de Android se perdió, el siguiente toque ya entra
            toque.consume()
            do {
                val sigue = awaitPointerEvent(PointerEventPass.Initial).changes.onEach { it.consume() }
            } while (sigue.any { it.pressed })
        }
    }
}

/**
 * hz:9a3fa1e1:D4: el botón físico de «atrás», una pantalla por toque. Mientras ésta va entrando (0.7 s) no hace nada: el segundo de dos seguidos en
 * «Cobrar» dejaba la cuenta en blanco o salía hasta el inicio.
 */
@Composable
internal fun AtrasDelAparato(alRegresar: () -> Unit) {
    val pantalla = LocalLifecycleOwner.current.lifecycle
    BackHandler { if (pantalla.currentState.isAtLeast(Lifecycle.State.RESUMED)) alRegresar() }
}
