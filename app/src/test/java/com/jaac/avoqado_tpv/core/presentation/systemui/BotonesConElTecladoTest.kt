package com.jaac.avoqado_tpv.core.presentation.systemui

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.NoteDialog
import com.jaac.avoqado_tpv.features.checkout.presentation.components.TaxPercentDialog
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.CouponSubView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.ManualDiscountSubView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.ReasonDialog
import com.jaac.avoqado_tpv.features.shift.presentation.OpenShiftDialog
import com.jaac.avoqado_tpv.features.support.presentation.FeedbackDialog
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.elTecladoTapa
import com.jaac.avoqado_tpv.features.tables.presentation.laVentanaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** hz:2d85d6fc:D19 (N86, 1-ene): al escribir, el teclado tapaba «Guardar», «Aplicar» y «Enviar», y había que tocar «Atrás» para verlos. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BotonesConElTecladoTest {

    private val corte = CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000)
    private val venta = CartState(items = listOf(corte))

    @After
    fun cerrar() = cerrarPantallas()

    @Test fun `nota`() = seVenEnLaVentana("Quitar nota", "Cancelar") { NoteDialog(initialText = "", onDismiss = {}, onSave = {}) }

    @Test fun `impuesto`() = seVenEnLaVentana("Aplicar", "Cancelar") { TaxPercentDialog(currentPercent = null, onDismiss = {}, onApply = {}) }

    @Test fun `motivo de la cortesia`() = seVenEnLaVentana("Aplicar", "Cancelar") { ReasonDialog(corte, onDismiss = {}, onConfirm = {}) }

    @Test fun `abrir caja`() = seVenEnLaVentana("Abrir caja", "Cancelar") { OpenShiftDialog(onDismiss = {}, onConfirm = {}) }

    @Test fun `reportar un error`() = seVenEnLaVentana("Cancelar", "Enviar") { Reporte() }

    @Test fun `reportar un error con letra grande`() {
        conLetraGrande()
        seVenEnLaVentana("Cancelar", "Enviar") { Reporte() }
    }

    @Test fun `descuento`() = seVenEnCobrar("Aplicar") { Descuento(venta) }

    /** El caso más apretado: la línea del gerente, el descuento que ya está y la letra grande. */
    @Test fun `cambiar el descuento con letra grande`() {
        conLetraGrande()
        seVenEnCobrar("Reemplazar descuento") { Descuento(venta.copy(manualDiscountFixedCents = 1000)) }
    }

    @Test fun `cupon`() = seVenEnCobrar("Aplicar cupón") { CouponSubView(venta, onValidate = { Result.success(Unit) }, onClear = {}, onBack = {}) }

    @Composable private fun Reporte() =
        FeedbackDialog("Reportar Bug", "Cuéntanos qué pasó", Icons.Default.BugReport, Color.Red, onDismiss = {}, onSend = { _, _, _ -> })

    @Composable private fun Descuento(conQue: CartState) = ManualDiscountSubView(
        cartState = conQue, onApply = { _, _ -> }, onApplyPercent = { _, _ -> }, onClear = {}, onBack = {}, loAutorizaUnGerente = true,
    )

    private fun seVenEnLaVentana(vararg botones: String, ventana: @Composable () -> Unit) {
        nodos(enVentana = true, contenido = ventana)
        // En el aparato la ventana no crece al salir el teclado: o ya mide toda la pantalla, o el teclado le quita el lugar a la casilla.
        val alto = laVentanaAhora().first().size.height
        assertWithMessage("alto de la ventana").that(alto).isAtLeast(900)
        val comoSePidio = ShadowDialog.getLatestDialog().window!!.attributes.flags
        assertWithMessage("oscurece lo de atrás").that(comoSePidio and WindowManager.LayoutParams.FLAG_DIM_BEHIND).isNotEqualTo(0)
        val leTapa = TECLADO - (PANTALLA - alto) / 2 // centrada: abajo le sobra la mitad de lo que no ocupa
        elTecladoTapa(leTapa)
        seVen(laVentanaAhora(), hastaDonde = alto - leTapa, botones = botones)
    }

    /** Como en «Cobrar»: debajo queda la barra del total, que el teclado sí tapa. Dentro de una ventana, que es donde se puede simular el teclado. */
    private fun seVenEnCobrar(vararg botones: String, contenido: @Composable () -> Unit) {
        nodos(enVentana = true) {
            Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.height(104.dp)) // el buscador y las pestañas
                    Box(Modifier.weight(1f)) { contenido() }
                    Box(Modifier.fillMaxWidth().height(BARRA_DEL_TOTAL.dp))
                }
            }
        }
        val arriba = laVentanaAhora().boton(botones.last()).boundsInRoot
        val teclado = laVentanaAhora().first().size.height - TECLADO
        elTecladoTapa(TECLADO)
        seVen(laVentanaAhora(), hastaDonde = teclado, botones = botones)
        // Ni de más: queda junto al teclado. Con `imePadding()` a secas subía también lo que mide la barra del total.
        assertThat(laVentanaAhora().boton(botones.last()).boundsInRoot.bottom).isAtLeast(teclado - 2f * (16 + 8))

        elTecladoTapa(0)
        assertThat(laVentanaAhora().boton(botones.last()).boundsInRoot).isEqualTo(arriba)
    }

    private fun seVen(nodos: List<SemanticsNode>, hastaDonde: Int, botones: Array<out String>) {
        botones.forEach { texto ->
            val boton = nodos.boton(texto)
            assertWithMessage("«$texto» completo").that(boton.boundsInRoot.height).isAtLeast(boton.size.height - 1f)
            assertWithMessage("«$texto» arriba del teclado").that(boton.boundsInRoot.bottom).isAtMost(hastaDonde.toFloat())
        }
        // Y donde se escribe: que quepa. En el aparato, al tocarla se desplaza sola hasta verse.
        val dondeSeEscribe = nodos.firstOrNull { it.config.getOrNull(SemanticsActions.ScrollBy) != null }
            ?: nodos.first { it.config.getOrNull(SemanticsProperties.EditableText) != null }
        assertWithMessage("lugar para la casilla").that(dondeSeEscribe.boundsInRoot.height).isAtLeast(80f)
    }

    private fun List<SemanticsNode>.boton(texto: String) = queSeTocan().single { it.dice(texto) }

    private companion object {
        const val PANTALLA = 1280
        const val TECLADO = 622 // el de letras de la N86, el más alto
        const val BARRA_DEL_TOTAL = 72
    }
}
