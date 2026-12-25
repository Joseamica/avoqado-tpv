package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.NumericKeypadView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.SearchBarView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.TabSelectorView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartDetailsSheet
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartPanelView
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.textosPintados
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hz:0e9fdf20:D1 · A 360 × 640 dp y con las letras medidas: los avisos no sacan «Cobrar» de la terminal ni aplastan el teclado. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvisosDeAnticipoEnLaPaxTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val aviso = "Ana trae $300.00 de anticipo (cita de hoy, 4:00 p. m.). No le cobres aquí: marca su llegada en el panel o la tablet " +
        "y su cuenta sale con el anticipo descontado."

    /** El más alto de los dos que salen con red: dos renglones y su botón. */
    private val sinPermiso = AvisoDescuentoDelCliente.SinPermiso("Ana", "10 %", puedePedirPin = true)

    private val venta = CartState(items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000)))

    /** El alto en dp de una tecla del teclado de «Cobrar», con el botón «Cobrar» entero dentro de la pantalla. */
    private fun altoDeLaTecla(anticipos: Int, descuento: AvisoDescuentoDelCliente? = null): Float {
        val pantalla = nodos {
            Column(Modifier.fillMaxSize()) {
                SearchBarView(isLoading = false, onSearchTap = {}, onRefresh = {}, onBarcodeScan = {})
                TabSelectorView(selectedTab = InputTab.KEYPAD, onTabSelected = {})
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    NumericKeypadView(amountCents = 0, onAmountChange = {}, onAddToCart = {}, useCompactSizing = true)
                }
                CartPanelView(
                    cartState = venta,
                    onTap = {},
                    avisoDescuentoDelCliente = descuento,
                    avisosDeAnticipo = List(anticipos) { aviso },
                )
            }
        }
        val cobrar = pantalla.first { it.dice("Cobrar $250.00") }.boundsInRoot
        assertWithMessage("«Cobrar» cabe entero").that(cobrar.bottom).isAtMost(1280f)
        assertThat(cobrar.height).isAtLeast(104f) // 52 dp a 2 px por dp
        return pantalla.first { it.dice("5") }.boundsInRoot.height / 2
    }

    @Test
    fun `el aviso de un anticipo se lee completo sin deslizar y las teclas se pueden tocar`() {
        assertThat(altoDeLaTecla(anticipos = 1)).isAtLeast(45f)
        val (nodo, letras) = textosPintados().single { (nodo, _) -> nodo.dice(aviso) }
        assertThat(nodo.boundsInRoot.height).isAtLeast(letras.multiParagraph.height.toInt().toFloat())
    }

    @Test
    fun `con el aviso del descuento a la vez, abajo sale el del anticipo y la hoja trae los dos`() {
        assertThat(altoDeLaTecla(anticipos = 1, descuento = sinPermiso)).isAtLeast(45f)

        val hoja = nodos {
            CartDetailsSheet(
                cartState = venta, customerName = "Ana", onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = {},
                onIncrementQuantity = {}, onDecrementQuantity = {}, onAddNote = {}, onApplyTax = null, onCharge = {},
                avisoDescuentoDelCliente = sinPermiso, avisosDeAnticipo = listOf(aviso),
            )
        }
        assertWithMessage("el del anticipo, en la hoja").that(hoja.any { it.dice(aviso) }).isTrue()
        assertWithMessage("el del descuento, en la hoja").that(hoja.any { it.dice("Pedir autorización") }).isTrue()
    }

    @Test
    fun `con varios anticipos no crece mas, tampoco con letra grande`() {
        assertThat(altoDeLaTecla(anticipos = 5, descuento = sinPermiso)).isAtLeast(44f)
        conLetraGrande()
        assertThat(altoDeLaTecla(anticipos = 5, descuento = sinPermiso)).isAtLeast(40f) // 70 sin avisos
    }
}
