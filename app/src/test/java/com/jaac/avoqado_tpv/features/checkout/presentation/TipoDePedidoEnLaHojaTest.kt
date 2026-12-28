package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.checkout.domain.etiqueta
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartDetailsSheet
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.apagado
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.seLlama
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.textosCortados
import com.jaac.avoqado_tpv.features.tables.presentation.tocarConElDedo
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hz:0dc01bdd:D3 · «Tipo de pedido» en la hoja de Cobrar, al tamaño de la terminal. El menú abierto se ve en el aparato. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TipoDePedidoEnLaHojaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val latte = CartItem(type = CartItemType.ProductItem("p-1"), name = "Latte", unitPriceCents = 6500)
    private val importe = CartItem(type = CartItemType.CustomAmount, name = "Importe", unitPriceCents = 6500)

    private var cobros = 0

    private fun hoja(venta: CartState, seOfrece: Boolean = true, preparando: Boolean = false, tipoFijo: Boolean = false): List<SemanticsNode> = nodos {
        CartDetailsSheet(
            cartState = venta, customerName = null, onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = {},
            onIncrementQuantity = {}, onDecrementQuantity = {}, onAddNote = {}, onApplyTax = null, onCharge = { cobros++ },
            isChargeInFlight = preparando, onElegirTipo = if (seOfrece) { {} } else null, tipoFijo = tipoFijo,
        )
    }

    @Test
    fun `cada tipo se lee entero junto a Tipo de pedido y se puede tocar, tambien con letra grande`() {
        for (letraGrande in listOf(false, true)) {
            if (letraGrande) conLetraGrande()
            for (tipo in OrderType.entries) {
                val pantalla = hoja(CartState(items = listOf(latte), orderType = tipo))
                assertThat(pantalla.textos()).containsAtLeast("Tipo de pedido", tipo.etiqueta)
                val pastilla = pantalla.queSeTocan().single { it.dice(tipo.etiqueta) }
                assertWithMessage("alto, en pixeles").that(pastilla.boundsInRoot.height).isAtLeast(96f) // 48 dp
                assertWithMessage("letra grande: $letraGrande").that(textosCortados()).containsNoneOf("Tipo de pedido", tipo.etiqueta)
            }
        }
    }

    @Test
    fun `las palabras son las del POS`() {
        assertThat(OrderType.entries.map { it.etiqueta }).containsExactly("En el local", "Para llevar", "Entrega", "Recoger").inOrder()
    }

    /** Un giro sin comida, o una venta de puros importes (se cobra sin cuenta: no hay dónde guardar el tipo): como hasta hoy. */
    @Test
    fun `donde no se elige, la hoja dice En el local sin boton`() {
        for (pantalla in listOf(
            { hoja(CartState(items = listOf(latte)), seOfrece = false) },
            { hoja(CartState(items = listOf(importe), orderType = OrderType.PICKUP)) },
        )) {
            val nodos = pantalla()
            assertThat(nodos.textos()).contains("En el local")
            assertThat(nodos.textos()).containsNoneOf("Tipo de pedido", "Recoger")
            assertThat(nodos.queSeTocan().filter { it.dice("En el local") }).isEmpty()
        }
    }

    @Test
    fun `con Preparando el tipo se lee pero no se toca`() {
        val pastilla = hoja(CartState(items = listOf(latte), orderType = OrderType.TAKEOUT), preparando = true).single { it.dice("Para llevar") }
        assertThat(pastilla.apagado()).isTrue()
    }

    @Test
    fun `una venta a medias dice por que el tipo no se cambia, entero tambien con letra grande`() {
        val porque = "Esta venta quedó a medias: se cobra con este tipo."
        for (letraGrande in listOf(false, true)) {
            if (letraGrande) conLetraGrande()
            val pantalla = hoja(CartState(items = listOf(latte), orderType = OrderType.PICKUP), tipoFijo = true)
            assertThat(pantalla.textos()).contains(porque)
            assertThat(pantalla.single { it.dice("Recoger") }.apagado()).isTrue()
            assertThat(textosCortados()).doesNotContain(porque)
        }
        assertThat(hoja(CartState(items = listOf(latte))).textos()).doesNotContain(porque)
    }

    /** Codex terminal r1 #4, visto en la PAX: el toque que cierra el menú también cobraba. Igual con el ⋮, que ya estaba. */
    @Test
    fun `con un menu abierto, tocar Cobrar no cobra - al siguiente toque si`() {
        for (menu in listOf("En el local", "Más opciones")) {
            cobros = 0
            val pantalla = hoja(CartState(items = listOf(latte)))
            val cobrar = pantalla.queSeTocan().single { it.dice("Cobrar $65.00") }.boundsInRoot.center
            tocarConElDedo(pantalla.queSeTocan().single { it.dice(menu) || it.seLlama(menu) }.boundsInRoot.center)
            esperar()

            tocarConElDedo(cobrar)
            assertWithMessage("con «$menu» abierto").that(cobros).isEqualTo(0)
        }
        cobros = 0
        val pantalla = hoja(CartState(items = listOf(latte)))
        tocarConElDedo(pantalla.queSeTocan().single { it.dice("Cobrar $65.00") }.boundsInRoot.center)
        assertThat(cobros).isEqualTo(1)
    }

    /** Lo que la hoja recibe de verdad: sólo donde se vende comida, y lo elegido llega al carrito. */
    @Test
    fun `la pantalla de Cobrar conecta el tipo con el carrito`() {
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/checkout/presentation/CheckoutScreen.kt").readText()
        assertThat(pantalla).contains("onElegirTipo = if (viewModel.ofreceTipoDePedido) viewModel::setOrderType else null")
        assertThat(pantalla).contains("tipoFijo = tipoFijo,")
    }
}
