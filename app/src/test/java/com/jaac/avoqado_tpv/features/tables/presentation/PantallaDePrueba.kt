package com.jaac.avoqado_tpv.features.tables.presentation

import android.content.res.Resources
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jaac.avoqado_tpv.esperarHilosDeFondo
import kotlinx.coroutines.CancellationException
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

/*
 * Pinta una pantalla de verdad en una prueba de la Mac (`createComposeRule` sólo está en `androidTest`) y da lo que lee TalkBack y responde al
 * dedo. La clase va con `@RunWith(RobolectricTestRunner::class)`, `@Config(…, qualifiers = TAMANO_DE_LA_TERMINAL)` y
 * `@After fun cerrar() = cerrarPantallas()`.
 */

internal const val TAMANO_DE_LA_TERMINAL = "w360dp-h640dp-xhdpi"

/** La letra más grande de los ajustes de la N86. La prueba lleva `@GraphicsMode(NATIVE)`: sin él, cada letra mide 1 pixel y todo cabe. */
internal fun conLetraGrande() = RuntimeEnvironment.setFontScale(1.3f)

/** Lo que se ve de [contenido]. Con [enVentana], lo que se ve de la ventana que abre. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun nodos(enVentana: Boolean = false, contenido: @Composable () -> Unit): List<SemanticsNode> {
    val activity = Robolectric.buildActivity(ActividadSinRecursos::class.java).also { abiertas += it }.setup().get()
    val cuadros = activity.findViewById<View>(android.R.id.content).createLifecycleAwareWindowRecomposer(SinRueditas, activity.lifecycle)
    // Sin `AvoqadoTheme`: su letra es un recurso de la app y aquí no hay.
    activity.setContent(parent = cuadros) { MaterialTheme { contenido() } }
    if (enVentana) return laVentanaAhora()
    esperar()
    return leer(activity.window.decorView)
}

private val abiertas = mutableListOf<ActivityController<out ComponentActivity>>()

/** Al terminar cada prueba: lo que se queda abierto le quita cuadros a la que sigue. */
internal fun cerrarPantallas() {
    val deEstaPrueba = abiertas.toList()
    abiertas.clear() // antes: si una truena al cerrarse, no hace tronar a todas las que siguen
    deEstaPrueba.forEach { it.pause().stop().destroy() }
    // El reloj de Robolectric empieza de cero en cada prueba: los toques de la anterior no cuentan.
    listOf("rachaHasta", "ultimoToqueMs").forEach { ReflectionHelpers.setStaticField(Class.forName("com.jaac.avoqado_tpv.features.tables.presentation.SinDobleToqueKt"), it, -SIN_PAUSA_MS) }
    // Un QR se dibuja en un hilo de fondo. Si termina entre esta prueba y la siguiente, Robolectric tira el aviso de que cambió y Compose, que lo
    // da por pedido, ya no avisa de nada: las que siguen en ese proceso pintan una vez y se quedan congeladas (hz:6e9bf65f:D18).
    esperarHilosDeFondo()
    esperar()
}

/** Lo mismo, de la última pantalla. */
internal fun laPantallaAhora(): List<SemanticsNode> {
    esperar()
    return leer(abiertas.last().get().window.decorView)
}

/** Cada texto de la última pantalla con cómo quedó pintado, uno por uno: un botón o una tarjeta juntan los suyos en un solo nodo. */
internal fun textosPintados(): List<Pair<SemanticsNode, TextLayoutResult>> {
    esperar()
    val raiz = (vistaDeCompose(abiertas.last().get().window.decorView) as RootForTest).semanticsOwner.unmergedRootSemanticsNode
    return aplanar(raiz).mapNotNull { nodo ->
        val medida = mutableListOf<TextLayoutResult>()
        nodo.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(medida)
        medida.firstOrNull()?.let { nodo to it }
    }
}

/** Los que no se leen completos: no cupieron, o la orilla de lo que los contiene se come un pedazo. */
internal fun textosCortados(): List<String> = textosPintados()
    .filter { (nodo, medida) -> medida.multiParagraph.didExceedMaxLines || nodo.boundsInRoot.height < medida.multiParagraph.height.toInt() }
    .map { (nodo, _) -> nodo }.textos()

/** Cómo quedó la última ventana abierta después de tocar algo o de que cambió lo que recibe. Sin [espera], como está en este instante. */
internal fun laVentanaAhora(espera: Boolean = true): List<SemanticsNode> {
    if (espera) esperar()
    acomodarLaVentana()
    return leer(ShadowDialog.getLatestDialog().window!!.decorView)
}

/** La lista que se acaba de desplegar: no es una ventana de diálogo, sino la última vista que se puso encima. */
internal fun laListaDesplegada(): List<SemanticsNode> {
    esperar()
    val encima = Class.forName("android.view.WindowManagerGlobal")
    val vistas = encima.getDeclaredField("mViews").apply { isAccessible = true }.get(encima.getMethod("getInstance").invoke(null)) as List<*>
    return leer(vistas.last() as View)
}

/** Aquí una ventana no se dibuja, y sin esto se queda donde salió: abajo, fuera de la pantalla, y con lo que cambió después sin medir. */
@OptIn(ExperimentalComposeUiApi::class)
private fun acomodarLaVentana() = (vistaDeCompose(ShadowDialog.getLatestDialog().window!!.decorView) as RootForTest).measureAndLayoutForTest()

internal fun esperar(segundos: Long = 1) = shadowOf(Looper.getMainLooper()).idleFor(segundos, TimeUnit.SECONDS)

internal fun esperarMs(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

/**
 * Un toque con el dedo (no la acción que usa TalkBack) en la última pantalla, o en la última ventana, y 90 ms: lo que tarda el segundo de un doble
 * toque. Con [yaMismo], en este instante: lo pendiente corre después.
 */
internal fun tocarConElDedo(donde: Offset, enVentana: Boolean = false, yaMismo: Boolean = false) {
    val ventana = if (enVentana) ShadowDialog.getLatestDialog().window!! else abiertas.last().get().window
    val vista = vistaDeCompose(ventana.decorView)!!
    if (!yaMismo) {
        vista.dispatchWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
    }
    val baja = SystemClock.uptimeMillis()
    listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { accion ->
        MotionEvent.obtain(baja, SystemClock.uptimeMillis(), accion, donde.x, donde.y, 0).also(vista::dispatchTouchEvent).recycle()
        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
    }
}

/** Un dedo se queda apoyado en [pulgar] mientras [hace]; ahí `toca(donde)` es un toque con el otro. */
internal fun conElPulgarApoyado(pulgar: Offset, hace: (toca: (Offset) -> Unit) -> Unit) {
    val vista = vistaDeCompose(abiertas.last().get().window.decorView)!!
    vista.dispatchWindowFocusChanged(true)
    val baja = SystemClock.uptimeMillis()
    fun manda(accion: Int, dedos: List<Offset>) {
        val quienes = Array(dedos.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val donde = Array(dedos.size) { i -> MotionEvent.PointerCoords().apply { x = dedos[i].x; y = dedos[i].y; pressure = 1f; size = 1f } }
        MotionEvent.obtain(baja, SystemClock.uptimeMillis(), accion, dedos.size, quienes, donde, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            .also(vista::dispatchTouchEvent).recycle()
        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
    }
    val elSegundo = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    manda(MotionEvent.ACTION_DOWN, listOf(pulgar))
    hace { donde ->
        manda(MotionEvent.ACTION_POINTER_DOWN or elSegundo, listOf(pulgar, donde))
        manda(MotionEvent.ACTION_POINTER_UP or elSegundo, listOf(pulgar, donde))
    }
    manda(MotionEvent.ACTION_UP, listOf(pulgar))
}

/** Corre lo pendiente de una tarea en una hasta que la última pantalla ya diga [texto]: se queda en ese mismo cuadro, sin lo que sigue después de pintar. */
internal fun justoCuandoDiga(texto: String) {
    Snapshot.sendApplyNotifications()
    repeat(500) {
        if (texto in leer(abiertas.last().get().window.decorView).textos()) return
        shadowOf(Looper.getMainLooper()).runOneTask()
    }
    error("Nunca dijo «$texto»")
}

/** El teclado del aparato sale con [alto] pixeles, o se guarda con 0. */
internal fun elTecladoMide(alto: Int) {
    val medidas = WindowInsetsCompat.Builder().setSystemWindowInsets(Insets.of(0, 0, 0, alto)).build()
    ViewCompat.dispatchApplyWindowInsets(vistaDeCompose(abiertas.last().get().window.decorView)!!, medidas)
    shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
}

/** El botón físico de «atrás». */
internal fun atrasDelAparato() = abiertas.last().get().onBackPressedDispatcher.onBackPressed()

/** El teclado sale en la última ventana y tapa [altoPx] de abajo; con 0, se guarda. En Android 9 AndroidX lo mueve en 160 ms. */
internal fun elTecladoTapa(altoPx: Int) {
    // Desde arriba de Compose: cada vez que el sistema las vuelva a repartir, repartirá éstas. El constructor es el que usa Android: no es público.
    val orillas = ReflectionHelpers.callConstructor(
        WindowInsets::class.java, ReflectionHelpers.ClassParameter.from(Rect::class.java, Rect(0, 0, 0, altoPx)),
    )
    (vistaDeCompose(ShadowDialog.getLatestDialog().window!!.decorView)!!.parent as View).run {
        setOnApplyWindowInsetsListener { _, _ -> orillas }
        dispatchApplyWindowInsets(orillas)
    }
    shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
    acomodarLaVentana()
}

/** Algo tapó la última pantalla ([alFrente] = false) o se quitó. */
internal fun laPantallaQueda(alFrente: Boolean) {
    vistaDeCompose(abiertas.last().get().window.decorView)!!.dispatchWindowFocusChanged(alFrente)
    shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
}

/**
 * Las rueditas no giran, igual que en `createComposeRule`. En Robolectric cada cuadro da el siguiente en el acto: con una girando, `idleFor` no
 * regresa nunca y la corrida se queda colgada.
 */
private object SinRueditas : InfiniteAnimationPolicy {
    override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R = throw CancellationException("En las pruebas las rueditas no giran")
}

private fun leer(raiz: View): List<SemanticsNode> = aplanar((vistaDeCompose(raiz) as RootForTest).semanticsOwner.rootSemanticsNode)

private fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)

/** Las pruebas de la Mac no cargan recursos: lo que Material le dice a TalkBack en sus ventanas («Cerrar hoja») sale vacío en vez de tronar. */
internal class ActividadSinRecursos : ComponentActivity() {
    private val sinTextos by lazy {
        val r = super.getResources()
        @Suppress("DEPRECATION")
        object : Resources(r.assets, r.displayMetrics, r.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (e: NotFoundException) { "" }
        }
    }

    override fun getResources(): Resources = sinTextos
}

private fun vistaDeCompose(view: View): View? = when {
    view is ViewRootForTest -> view
    view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { vistaDeCompose(view.getChildAt(it)) }
    else -> null
}

internal fun SemanticsNode.dice(texto: String) = config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto }
internal fun SemanticsNode.seLlama(texto: String) = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(texto)
internal fun SemanticsNode.apagado() = config.getOrNull(SemanticsProperties.Disabled) != null
internal fun SemanticsNode.elegido() = config.getOrNull(SemanticsProperties.Selected) == true
internal fun SemanticsNode.tocar() = config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
/** Como se leen: un espacio que no se parte es un espacio. */
internal fun List<SemanticsNode>.textos() =
    flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text.replace('\u00A0', ' ') }
internal fun List<SemanticsNode>.queSeTocan() = filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
