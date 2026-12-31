package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.checkout.cafe
import com.jaac.avoqado_tpv.features.checkout.diezMenos
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import com.jaac.avoqado_tpv.features.checkout.presentation.components.ProductDetailSheet
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartDetailsSheet
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.CortesiaSubView
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaQueda
import com.jaac.avoqado_tpv.features.tables.presentation.laVentanaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.seLlama
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.textosCortados
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import com.jaac.avoqado_tpv.features.tables.presentation.tocarConElDedo
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hz:2eb4740a:D13 · El descuento que se pone solo, en la hoja de la venta y en la ficha del producto de Cobrar. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomaticoEnLaHojaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val latte = CartItem(type = CartItemType.ProductItem("p-1"), name = "Latte", unitPriceCents = 5000, automatico = horaFeliz)
    private val venta = mutableStateOf(CartState(items = listOf(latte)))

    private fun hoja() = nodos {
        CartDetailsSheet(
            cartState = venta.value, customerName = null, onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = {},
            onIncrementQuantity = {}, onDecrementQuantity = {}, onAddNote = {}, onApplyTax = null, onCharge = {},
            onCambiarAutomatico = { id, quitar ->
                venta.value = venta.value.copy(items = venta.value.items.map { if (it.id == id) it.copy(automaticoQuitado = quitar) else it })
            },
        )
    }

    @Test
    fun `el precio va completo, el descuento debajo con Quitar, y quitado se puede volver a poner`() {
        val puesto = hoja()
        assertThat(puesto.textos()).containsAtLeast("$50.00", "Hora feliz (20 %)", "−$10.00", "Quitar", "Cobrar $40.00")

        puesto.queSeTocan().single { it.seLlama("Quitar Hora feliz de Latte") }.tocar()
        val quitado = laPantallaAhora()
        assertThat(quitado.textos()).containsAtLeast("$50.00", "Hora feliz (20 %)", "Volver a poner", "Cobrar $50.00")
        assertThat(quitado.textos()).doesNotContain("−$10.00")

        quitado.queSeTocan().single { it.seLlama("Volver a poner Hora feliz de Latte") }.tocar()
        assertThat(laPantallaAhora().textos()).contains("Cobrar $40.00")
    }

    /** hz:2eb4740a:D14 · 3 piezas dicen −$30.00, también al volver a ponerlo: con el importe de una sola diría −$10.00. */
    @Test
    fun `un monto dice sus pesos por pieza y rebaja todas, puesto y vuelto a poner`() {
        venta.value = CartState(items = listOf(latte.copy(automatico = diezMenos, quantity = 3)))
        val puesto = hoja()
        assertThat(puesto.textos()).containsAtLeast("$150.00", "Cafés ($10 c/u)", "−$30.00", "Quitar", "Cobrar $120.00")

        puesto.queSeTocan().single { it.seLlama("Quitar Cafés de Latte") }.tocar()
        assertThat(laPantallaAhora().textos()).containsAtLeast("Cafés ($10 c/u)", "Volver a poner", "Cobrar $150.00")

        laPantallaAhora().queSeTocan().single { it.seLlama("Volver a poner Cafés de Latte") }.tocar()
        assertThat(laPantallaAhora().textos()).containsAtLeast("−$30.00", "Cobrar $120.00")
        assertThat(laPantallaAhora().textos().filter { "0 %" in it }).isEmpty()
    }

    /** Visto en la PAX: los renglones sumaban $159.00 y abajo decía «Subtotal $137.00»; el papel sí decía $159.00. */
    @Test
    fun `el subtotal suma los renglones completos y cada descuento sale una vez con su nombre`() {
        val pan = CartItem(type = CartItemType.ProductItem("p-2"), name = "Pan", unitPriceCents = 3000)
        venta.value = CartState(items = listOf(latte, latte.copy(id = "otro"), pan), manualDiscountPercent = 10)
        assertThat(venta.value.subtotalDisplay).isEqualTo("$130.00")
        assertThat(venta.value.rebajasQueSePusieronSolas).containsExactly("Hora feliz", "$20.00")
        assertThat(hoja().textos()).containsAtLeast("$130.00", "Hora feliz", "−$20.00", "−$11.00", "Cobrar $99.00")

        venta.value = CartState(items = listOf(pan))
        assertThat(venta.value.subtotalDisplay to venta.value.rebajasQueSePusieronSolas).isEqualTo("$30.00" to emptyMap<String, String>())
    }

    /** Codex código r1 #3: con dos iguales y uno sin su descuento, los dos decían lo mismo y regalar uno u otro no deja el mismo total. */
    @Test
    fun `en Cortesia se distingue el producto rebajado, y al quitarla dice en cuanto se vuelve a cobrar`() {
        val deDos = CartState(items = listOf(latte, latte.copy(id = "otro", automaticoQuitado = true)))
        val lista = nodos { CortesiaSubView(deDos, onApply = { _, _ -> }, onRemove = {}, onBack = {}, canCompItems = true) }
        assertThat(lista.textos().filter { it == "Hora feliz (20 %)" || it == "−$10.00" }).containsExactly("Hora feliz (20 %)", "−$10.00")

        val regalado = CartState(items = listOf(latte.copy(isCortesia = true, cortesiaReason = "VIP")))
        nodos { CortesiaSubView(regalado, onApply = { _, _ -> }, onRemove = {}, onBack = {}, canCompItems = true) }.queSeTocan().single { it.dice("1× Latte") }.tocar()
        assertThat(laVentanaAhora().textos()).contains("¿Quitar la cortesía de \"Latte\"? El producto se vuelve a cobrar: $40.00.")
    }

    /** Codex código r1 #2 (hz:2eb4740a:D14): con «$10 menos», dos dulces de $8 decían los dos «$8.00 · −$10.00», y con sus extras cuestan $3 y $8. */
    @Test
    fun `en Cortesia dos iguales con extras distintos se distinguen en la lista y en la pregunta, y el importe es el del renglon`() {
        fun dulce(extra: String, centavos: Int) = latte.copy(
            id = extra, name = "Dulce", unitPriceCents = 800, automatico = diezMenos,
            selectedModifiers = listOf(SelectedModifier("g", "Relleno", extra, extra, centavos)),
        )
        val regalado = dulce("Coco", 200).copy(isCortesia = true, cortesiaReason = "VIP")
        val venta = CartState(items = listOf(dulce("Fresa", 500), dulce("Nuez", 1000), latte.copy(id = "dos", quantity = 2), regalado))
        val lista = nodos { CortesiaSubView(venta, onApply = { _, _ -> }, onRemove = {}, onBack = {}, canCompItems = true) }
        assertThat(lista.textos()).containsAtLeast("Fresa", "−$10.00", "$13.00", "Nuez", "−$10.00", "$18.00", "2× Latte", "$100.00", "Coco", "$10.00").inOrder()
        assertThat(lista.textos()).doesNotContain("$8.00")

        lista.queSeTocan().single { it.dice("Nuez") }.tocar()
        assertThat(laVentanaAhora().textos()).containsAtLeast("Marcar cortesía", "Dulce", "Nuez")
    }

    @Test
    fun `con cortesia o si rebaja cero centavos no se nombra`() {
        for (item in listOf(latte.copy(isCortesia = true, cortesiaReason = "VIP"), latte.copy(automatico = horaFeliz.copy(porcentaje = 0.001)))) {
            venta.value = CartState(items = listOf(item))
            assertThat(hoja().textos().filter { "Hora feliz" in it || it == "Quitar" || it == "Volver a poner" }).isEmpty()
        }
    }

    @Test
    fun `con un nombre largo y letra grande se lee el importe y el boton mide lo que un dedo`() {
        conLetraGrande()
        val largo = horaFeliz.copy(nombre = "Descuento de temporada para estudiantes")
        for (quitado in listOf(false, true)) {
            venta.value = CartState(items = listOf(latte.copy(automatico = largo, automaticoQuitado = quitado)))
            val boton = if (quitado) "Volver a poner" else "Quitar"
            val pantalla = hoja()
            assertThat(textosCortados()).containsNoneOf("−$10.00", boton)
            assertThat(pantalla.queSeTocan().single { it.seLlama("$boton ${largo.nombre} de Latte") }.size.height).isAtLeast(96) // 48 dp
        }
    }

    /** «Quitar» se vuelve «Volver a poner» debajo del dedo, como en Mesas: un doble toque lo dejaba como estaba. */
    @Test
    fun `un doble toque en Quitar no lo vuelve a poner`() {
        val quitar = hoja().queSeTocan().single { it.seLlama("Quitar Hora feliz de Latte") }.boundsInRoot.center
        laPantallaQueda(alFrente = true)
        esperar()
        tocarConElDedo(quitar)
        tocarConElDedo(quitar)
        assertThat(venta.value.items.single().automaticoQuitado).isTrue()

        esperar()
        tocarConElDedo(quitar)
        assertThat(venta.value.items.single().automaticoQuitado).isFalse()
    }

    @Test
    fun `la ficha ensena el descuento y su boton ya lo trae`() {
        val ficha = nodos { ProductDetailSheet(cafe(), onClose = {}, onAddToCart = {}, automatico = horaFeliz) }
        assertThat(ficha.textos()).containsAtLeast("$50.00", "Hora feliz (20 %)", "−$10.00", "Agregar al carrito $40.00")

        val conMonto = nodos { ProductDetailSheet(cafe(), onClose = {}, onAddToCart = {}, automatico = diezMenos) }
        assertThat(conMonto.textos()).containsAtLeast("$50.00", "Cafés ($10 c/u)", "−$10.00", "Agregar al carrito $40.00")

        val sinDescuento = nodos { ProductDetailSheet(cafe(), onClose = {}, onAddToCart = {}) }
        assertThat(sinDescuento.textos()).contains("Agregar al carrito $50.00")
        assertThat(sinDescuento.filter { it.dice("Hora feliz (20 %)") }).isEmpty()
    }

    /** La decisión se toma al ABRIR la ficha y es la que entra (`CheckoutViewModelAutomaticoTest` prueba lo que hace con ella). */
    @Test
    fun `la pantalla de Cobrar decide al abrir la ficha y conecta la hoja con el carrito`() {
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/checkout/presentation/CheckoutScreen.kt").readText()
        assertThat(pantalla).contains("val automatico = remember(product) { viewModel.automaticoPara(product) }")
        assertThat(pantalla).contains("viewModel.addProduct(product, modifiers = selectedModifiers, automatico = automatico)")
        assertThat(pantalla).contains("if (quitar) viewModel.quitarAutomatico(id) else viewModel.volverAPonerAutomatico(id)")
        assertThat(pantalla).contains("message = payload.aviso")
    }
}
