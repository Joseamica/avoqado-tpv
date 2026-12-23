package com.jaac.avoqado_tpv.features.tables.presentation

import android.content.res.Resources
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/*
 * Pinta una pantalla de verdad en una prueba de la Mac (`createComposeRule` sólo está en `androidTest`) y da lo que lee TalkBack y responde al
 * dedo. La clase va con `@RunWith(RobolectricTestRunner::class)`, `@Config(…, qualifiers = TAMANO_DE_LA_TERMINAL)` y
 * `@After fun cerrar() = cerrarPantallas()`.
 */

internal const val TAMANO_DE_LA_TERMINAL = "w360dp-h640dp-xhdpi"

/** Lo que se ve de [contenido]. Con [enVentana], lo que se ve de la ventana que abre. Cierra lo que se haya pintado antes. */
internal fun nodos(enVentana: Boolean = false, contenido: @Composable () -> Unit): List<SemanticsNode> {
    cerrarPantallas()
    val activity = Robolectric.buildActivity(ActividadSinRecursos::class.java).also { abiertas += it }.setup().get()
    // Sin `AvoqadoTheme`: su letra es un recurso de la app y aquí no hay.
    activity.setContent { MaterialTheme { contenido() } }
    if (enVentana) return laVentanaAhora()
    esperar()
    return leer(activity.window.decorView)
}

private val abiertas = mutableListOf<ActivityController<*>>()

/** Con una ruedita girando en la de antes, Robolectric no termina nunca de abrir la que sigue. */
internal fun cerrarPantallas() {
    if (abiertas.isEmpty()) return
    abiertas.forEach { it.pause().stop().destroy() }
    abiertas.clear()
    esperar()
}

/** Cómo quedó la última ventana abierta después de tocar algo o de que cambió lo que recibe. */
internal fun laVentanaAhora(): List<SemanticsNode> {
    esperar()
    return leer(ShadowDialog.getLatestDialog().window!!.decorView)
}

/**
 * Tarea por tarea y con tope. En Robolectric cada cuadro da el siguiente en el acto: con una ruedita girando, `idleFor` no regresa nunca y la
 * corrida se queda colgada. Pausar su reloj tampoco sirve: lo olvida entre pruebas, y desde la segunda la pantalla ya no recibe cuadros.
 */
internal fun esperar(segundos: Long = 1) {
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    val cola = shadowOf(Looper.getMainLooper())
    val fin = SystemClock.uptimeMillis() + segundos * 1_000
    while (cola.nextScheduledTaskTime.toMillis() in 1 until fin) cola.runOneTask()
    SystemClock.setCurrentTimeMillis(fin)
}

private fun leer(raiz: View): List<SemanticsNode> {
    fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
    return aplanar((vistaDeCompose(raiz) as RootForTest).semanticsOwner.rootSemanticsNode)
}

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
