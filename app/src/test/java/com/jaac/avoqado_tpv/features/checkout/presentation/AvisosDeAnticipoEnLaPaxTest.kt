package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.NumericKeypadView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.SearchBarView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.TabSelectorView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartDetailsSheet
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartPanelView
import com.jaac.avoqado_tpv.features.ordering.data.dto.AnticipoSinUsarDto
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.textosCortados
import com.jaac.avoqado_tpv.features.tables.presentation.textosPintados
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.math.BigDecimal

/** hz:0e9fdf20:D1 · A 360 × 640 dp y con las letras medidas: los avisos no sacan «Cobrar» de la terminal ni aplastan el teclado. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvisosDeAnticipoEnLaPaxTest {

    @After
    fun cerrar() = cerrarPantallas()

    private fun aviso(nombre: String = "Ana", importe: String = "300") =
        textoDelAnticipo(AnticipoSinUsarDto("r-1", nombre, "2026-12-25T22:00:00.000Z", "Corte", importe), VenueTimeZone.MEXICO)!!

    private val nombreLargo = aviso("Ana Sofía Hernández", "1300")

    /** El más alto de los dos que salen con red: dos renglones y su botón. */
    private val sinPermiso = AvisoDescuentoDelCliente.SinPermiso("Ana", "10 %", puedePedirPin = true)

    private val venta = CartState(items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000)))

    /** Con «Descuento (Ana)  −$25.00  Quitar» abajo. */
    private val conDescuentoPuesto = venta.copy(
        orderDiscount = Discount(
            id = "d-1", name = "Ana", type = DiscountType.PERCENTAGE, value = BigDecimal.TEN, scope = DiscountScope.ORDER, conditions = null,
            active = true, requiresAuthorization = false, maxDiscountAmount = null, couponCode = null,
        ),
        descuentoEsDelCliente = true,
    )

    /** El alto en dp de una tecla del teclado de «Cobrar», con el botón «Cobrar» entero dentro de la pantalla. */
    private fun altoDeLaTecla(anticipos: List<AvisoDeAnticipo>, descuento: AvisoDescuentoDelCliente? = null, venta: CartState = this.venta): Float {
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
                    onQuitarDescuentoDelCliente = {},
                    avisosDeAnticipo = anticipos,
                )
            }
        }
        val cobrar = pantalla.first { it.dice("Cobrar ${venta.totalDisplay}") }.boundsInRoot
        assertWithMessage("«Cobrar» cabe entero").that(cobrar.bottom).isAtMost(1280f)
        assertThat(cobrar.height).isAtLeast(104f) // 52 dp a 2 px por dp
        return pantalla.first { it.dice("5") }.boundsInRoot.height / 2
    }

    private fun pintados() = textosPintados().map { (_, medida) -> medida.layoutInput.text.text }

    @Test
    fun `con el descuento ya puesto el aviso cabe entero y las teclas quedan en 38 dp, tambien con un nombre completo`() {
        for (anticipo in listOf(aviso(), nombreLargo)) {
            assertThat(altoDeLaTecla(listOf(anticipo), venta = conDescuentoPuesto)).isAtLeast(38f) // 62 sin el anticipo
            assertThat(pintados()).containsAtLeast(anticipo.corto, "Quitar") // el descuento ya cambió el total: no se esconde
            assertThat(textosCortados()).doesNotContain(anticipo.corto)
        }
    }

    @Test
    fun `con letra grande y nombre completo se lee No le cobres aqui`() {
        conLetraGrande()
        assertThat(altoDeLaTecla(listOf(nombreLargo), venta = conDescuentoPuesto)).isAtLeast(29f) // 58 sin el anticipo
        val (nodo, medida) = textosPintados().single { (_, medida) -> medida.layoutInput.text.text == nombreLargo.corto }
        assertThat(nombreLargo.corto.take(medida.getLineEnd(0))).startsWith("No le cobres aquí")
        assertThat(nodo.boundsInRoot.height).isAtLeast(medida.getLineBottom(0))
    }

    @Test
    fun `con varios anticipos y el aviso del descuento, abajo sale solo el primer anticipo y la hoja trae todo`() {
        val anticipos = listOf(aviso(), aviso("Luis", "80.5"), nombreLargo)
        assertThat(altoDeLaTecla(anticipos, descuento = sinPermiso)).isAtLeast(50f)
        assertThat(pintados()).contains(anticipos[0].corto)
        assertThat(pintados()).containsNoneOf(anticipos[1].corto, anticipos[2].corto, "Pedir autorización")

        nodos {
            CartDetailsSheet(
                cartState = venta, customerName = "Ana", onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = {},
                onIncrementQuantity = {}, onDecrementQuantity = {}, onAddNote = {}, onApplyTax = null, onCharge = {},
                avisoDescuentoDelCliente = sinPermiso, avisosDeAnticipo = anticipos,
            )
        }
        assertThat(pintados()).containsAtLeastElementsIn(anticipos.map { it.completo } + "Pedir autorización")
    }
}
