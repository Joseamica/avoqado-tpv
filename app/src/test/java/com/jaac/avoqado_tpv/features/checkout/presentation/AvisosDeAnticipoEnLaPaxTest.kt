package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.SearchBarView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.TabSelectorView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartPanelView
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.seLlama
import com.jaac.avoqado_tpv.features.tables.presentation.textosPintados
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hz:0e9fdf20:D1 · A 360 × 640 dp y con las letras medidas: el aviso no empuja «Cobrar» fuera de la terminal ni tapa los productos. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvisosDeAnticipoEnLaPaxTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val aviso = "Ana trae $300.00 de anticipo (cita de hoy, 4:00 p. m.). No le cobres aquí: marca su llegada en el panel o la tablet " +
        "y su cuenta sale con el anticipo descontado."

    /** El alto en dp que les queda a los productos, con «Cobrar» entero dentro de la pantalla. */
    private fun altoDeLosProductos(anticipos: Int, conDescuento: Boolean): Float {
        val pantalla = nodos {
            Column(Modifier.fillMaxSize()) {
                SearchBarView(isLoading = false, onSearchTap = {}, onRefresh = {}, onBarcodeScan = {})
                TabSelectorView(selectedTab = InputTab.PRODUCTS, onTabSelected = {})
                Box(Modifier.fillMaxWidth().weight(1f).semantics { contentDescription = "productos" })
                CartPanelView(
                    cartState = CartState(items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000))),
                    onTap = {},
                    avisoDescuentoDelCliente = AvisoDescuentoDelCliente.YaHayOtro("Ana", "10 %").takeIf { conDescuento },
                    avisosDeAnticipo = List(anticipos) { aviso },
                )
            }
        }
        val cobrar = pantalla.first { it.dice("Cobrar $250.00") }.boundsInRoot
        assertWithMessage("«Cobrar» cabe entero").that(cobrar.bottom).isAtMost(1280f)
        assertThat(cobrar.height).isAtLeast(104f) // 52 dp a 2 px por dp
        val productos = pantalla.first { it.seLlama("productos") }.boundsInRoot.height / 2
        println("anticipos=$anticipos descuento=$conDescuento: $productos dp para los productos")
        return productos
    }

    @Test
    fun `el aviso de un anticipo se lee completo sin deslizar`() {
        assertThat(altoDeLosProductos(anticipos = 1, conDescuento = false)).isAtLeast(180f)
        val (nodo, letras) = textosPintados().single { (nodo, _) -> nodo.dice(aviso) }
        assertThat(nodo.boundsInRoot.height).isAtLeast(letras.multiParagraph.height.toInt().toFloat())
    }

    @Test
    fun `con el del descuento a la vez siguen a la vista los productos y Cobrar`() {
        assertThat(altoDeLosProductos(anticipos = 1, conDescuento = true)).isAtLeast(80f)
    }

    @Test
    fun `con varios anticipos, el del descuento y letra grande, Cobrar no se sale`() {
        conLetraGrande()
        altoDeLosProductos(anticipos = 5, conDescuento = true)
    }
}
