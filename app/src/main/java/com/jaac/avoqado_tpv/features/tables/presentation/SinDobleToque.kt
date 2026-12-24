package com.jaac.avoqado_tpv.features.tables.presentation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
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
private var ultimoToqueConTeclado = false

/**
 * Entre un toque impaciente y el siguiente pasa menos que esto; quien ya vio el botón y lo quiere, hace una pausa mayor. Chrome usa 500 ms y Firefox
 * de 500 a 1,000, y los dos la renuevan con cada toque que descartan. Con 1,000, quien cobra rápido sentía que «Efectivo» no agarraba.
 */
internal const val SIN_PAUSA_MS = 700L

/** Los toques seguidos en un mismo lugar, hayan entrado o no: dónde van, desde cuándo y cuándo fue el último. Desde 0: ya se rechazó uno. */
private var rachaDonde = Offset.Unspecified
private var rachaDesde = 0L
private var rachaHasta = 0L
private var seRepite = false

private fun anotaEnLaRacha(aqui: Offset, ahora: Long, cerca: Float) {
    seRepite = rachaDonde.isSpecified && (aqui - rachaDonde).getDistance() < cerca
    if (!seRepite || ahora - rachaHasta >= SIN_PAUSA_MS) rachaDesde = ahora
    rachaDonde = aqui
    rachaHasta = ahora
}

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
            anotaEnLaRacha(aqui, toque.uptimeMillis, MISMO_LUGAR.toPx())
            val esElDeAntes = ultimoToqueMs < desde.longValue && ultimoToque.isSpecified && (aqui - ultimoToque).getDistance() < MISMO_LUGAR.toPx()
            val (alto, cuando) = destapado.value
            // También lo que la pantalla cree tapado todavía: el teclado deja de tomar toques un instante antes de que Android lo avise.
            val tapado = maxOf(tapaAhora, if (toque.uptimeMillis - cuando < RECIEN_ABIERTO_MS) alto else 0)
            val ibaAlTeclado = coordenadas.localToRoot(toque.position).y > coordenadas.findRootCoordinates().size.height - tapado
            if (!ibaAlTeclado && (!esElDeAntes || toque.uptimeMillis - desde.longValue >= RECIEN_ABIERTO_MS)) {
                ultimoToque = aqui
                ultimoToqueMs = toque.uptimeMillis
                ultimoToqueConTeclado = tapaAhora > 0
                // Un botón hace lo suyo al SOLTAR. Si con el dedo abajo llegó la cuenta o terminó el cobro, ese final ya cae en otro botón.
                val alBajar = mutableMapOf(toque.id to cambios.intValue)
                do {
                    val sigue = awaitPointerEvent(PointerEventPass.Initial).changes
                    sigue.forEach {
                        if (it.changedToDown()) {
                            alBajar[it.id] = cambios.intValue
                            // Con el pulgar que sostiene la terminal ya apoyado, los toques son los de la otra mano. Antes de eso es un roce, y no cuenta.
                            if (it.uptimeMillis - toque.uptimeMillis >= SIN_PAUSA_MS) {
                                ultimoToque = coordenadas.localToScreen(it.position)
                                ultimoToqueMs = it.uptimeMillis
                                ultimoToqueConTeclado = tapaAhora > 0
                                anotaEnLaRacha(ultimoToque, it.uptimeMillis, MISMO_LUGAR.toPx())
                            }
                        }
                        if (!it.pressed && alBajar[it.id] != cambios.intValue) it.consume()
                    }
                } while (sigue.any { it.pressed })
                return@awaitEachGesture
            }
            if (ibaAlTeclado) vista.requestApplyInsets() // si el aviso de Android se perdió, el siguiente toque ya entra
            rachaDesde = 0
            toque.consume()
            do {
                val sigue = awaitPointerEvent(PointerEventPass.Initial).changes.onEach { it.consume() }
            } while (sigue.any { it.pressed })
        }
    }
}

/**
 * hz:9a3fa1e1:D4 (founder, 23-dic: «B»): lo que además llevan los botones que cobran, mandan la ronda o cancelan la cuenta. Va dentro de una pantalla
 * con [sinDobleToque], que anota los toques. Con internet lento, picando sin parar sobre «Cargando cuenta…» (16 toques, N86), uno caía en «Efectivo»
 * pasado su medio segundo. Aquí no entra ninguno de esos: los que ya venían de antes de que el botón saliera, se destapara, se moviera o se prendiera ([prendido])
 * se rechazan hasta que haya una pausa. El botón lo sabe solo, sin que nadie escriba una clave. Un toque nuevo, o en otro lugar, entra siempre.
 */
internal fun Modifier.sinToquesDeAntes(prendido: Boolean): Modifier = composed {
    val alFrente = LocalWindowInfo.current.isWindowFocused // al cerrarse el recibo, el botón que tapaba acaba de salir
    val desde = remember { mutableLongStateOf(0L) }
    DisposableEffect(prendido, alFrente) {
        desde.longValue = SystemClock.uptimeMillis()
        onDispose {}
    }
    val lugar = remember { mutableStateOf(Offset.Unspecified) }
    onGloballyPositioned {
        val aqui = it.localToScreen(Offset.Zero)
        if (aqui != lugar.value) {
            lugar.value = aqui
            desde.longValue = SystemClock.uptimeMillis()
        }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val toque = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val salio = desde.longValue
            val deAntes = rachaDesde < salio || (seRepite && toque.uptimeMillis - salio < RECIEN_ABIERTO_MS)
            if (deAntes) {
                rachaDesde = 0
                toque.consume()
            }
            do {
                val sigue = awaitPointerEvent(PointerEventPass.Initial).changes
                if (deAntes || desde.longValue != salio) sigue.forEach { it.consume() }
            } while (sigue.any { it.pressed })
        }
    }
}

/**
 * hz:9a3fa1e1:D4 (N86): dos toques en «Propina» y el segundo caía en el «4» del teclado que acababa de salir: $4 de propina que nadie escribió. El
 * teclado es otra ventana y ahí no se puede rechazar el toque, pero nadie escribe a propósito tan pronto después de tocar el campo.
 */
internal fun loEscribioElDobleToque(antes: String, ahora: String): Boolean =
    ahora.length > antes.length && !ultimoToqueConTeclado && SystemClock.uptimeMillis() - ultimoToqueMs < DOBLE_TOQUE_MS

/**
 * Una casilla de cifras. Lo que se teclea se ve desde aquí, no desde [valor]: al abrirse el teclado la lista se recorre y pinta el campo con el valor de
 * antes, el cursor se quedaba atrás y «12.5» terminaba en «1.52». De afuera sólo se toma cuando cambia: al cobrar se vacía, un billete lo llena.
 * Con [TextFieldValue]: el campo de puro texto recuerda la última cifra que avisó y, rechazada ([loEscribioElDobleToque]), esa tecla ya no respondía.
 */
@Composable
internal fun CampoDeCifras(
    valor: String,
    onCambio: (String) -> Unit,
    titulo: String,
    malEscrito: Boolean,
    debajo: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var texto by remember { mutableStateOf(TextFieldValue(valor, TextRange(valor.length))) }
    var deAfuera by remember { mutableStateOf(valor) }
    if (valor != deAfuera) {
        deAfuera = valor
        if (valor != texto.text) texto = TextFieldValue(valor, TextRange(valor.length))
    }
    OutlinedTextField(
        value = texto,
        onValueChange = {
            if (!loEscribioElDobleToque(texto.text, it.text)) {
                val cambio = it.text != texto.text
                texto = it
                if (cambio) onCambio(it.text)
            }
        },
        enabled = enabled,
        label = { Text(titulo) },
        prefix = { Text("$") },
        singleLine = true,
        isError = malEscrito,
        supportingText = debajo?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.fillMaxWidth(),
    )
}

/** Lo que Android da entre los dos toques de un doble toque (300 ms), más lo que dura el segundo. */
private const val DOBLE_TOQUE_MS = 400L

/**
 * hz:9a3fa1e1:D4: el botón físico de «atrás», una pantalla por toque. Mientras ésta va entrando (0.7 s) no hace nada: el segundo de dos seguidos en
 * «Cobrar» dejaba la cuenta en blanco o salía hasta el inicio.
 */
@Composable
internal fun AtrasDelAparato(alRegresar: () -> Unit) {
    val pantalla = LocalLifecycleOwner.current.lifecycle
    BackHandler { if (pantalla.currentState.isAtLeast(Lifecycle.State.RESUMED)) alRegresar() }
}
