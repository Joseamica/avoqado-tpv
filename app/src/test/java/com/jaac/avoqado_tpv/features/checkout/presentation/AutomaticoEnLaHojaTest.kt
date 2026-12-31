package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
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
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.VoidItemsSubView
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.apagado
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
import com.jaac.avoqado_tpv.features.tables.presentation.textosPintados
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import com.jaac.avoqado_tpv.features.tables.presentation.tocarConElDedo
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** hz:2eb4740a:D13 · El descuento que se pone solo, en la hoja de la venta y en la ficha del producto de Cobrar. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomaticoEnLaHojaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val latte = CartItem(type = CartItemType.ProductItem("p-1"), name = "Latte", unitPriceCents = 5000, automatico = horaFeliz)
    private val venta = mutableStateOf(CartState(items = listOf(latte)))
    private val tocados = mutableListOf<String>()

    private fun hoja() = nodos {
        CartDetailsSheet(
            cartState = venta.value, customerName = null, onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = { tocados += "bote $it" },
            onIncrementQuantity = { tocados += "+ $it" }, onDecrementQuantity = { tocados += "− $it" }, onAddNote = {}, onApplyTax = null, onCharge = {},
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
        assertThat(laVentanaAhora().textos()).containsAtLeast("1× Latte", "¿Quitar la cortesía? El producto se vuelve a cobrar: $40.00.")
    }

    /** Codex código r1 #2 (hz:2eb4740a:D14): con «$10 menos», dos dulces de $8 decían los dos «$8.00 · −$10.00», y con sus extras cuestan $3 y $8. */
    @Test
    fun `en Cortesia dos iguales con extras distintos se distinguen en la lista y en la pregunta, y el importe es el del renglon`() {
        val regalado = dulce("Coco", 200).copy(isCortesia = true, cortesiaReason = "VIP")
        val venta = CartState(items = listOf(dulce("Fresa", 500), dulce("Nuez", 1000), latte.copy(id = "dos", quantity = 2), regalado))
        val lista = nodos { CortesiaSubView(venta, onApply = { _, _ -> }, onRemove = {}, onBack = {}, canCompItems = true) }
        assertThat(lista.textos()).containsAtLeast("Fresa", "−$10.00", "$13.00", "Nuez", "−$10.00", "$18.00", "2× Latte", "$100.00", "Coco", "$10.00").inOrder()
        assertThat(lista.textos()).doesNotContain("$8.00")

        lista.queSeTocan().single { it.dice("Nuez") }.tocar()
        assertThat(laVentanaAhora().textos()).containsAtLeast("Marcar cortesía", "1× Dulce", "Nuez", "Se deja de cobrar: $8.00.").inOrder()

        lista.queSeTocan().single { it.dice("Coco") }.tocar()
        assertThat(laVentanaAhora().textos())
            .containsAtLeast("Quitar cortesía", "1× Dulce", "Coco", "¿Quitar la cortesía? El producto se vuelve a cobrar: $0.00.").inOrder()
    }

    private fun dulce(extra: String, centavos: Int, antes: List<String> = emptyList()) = latte.copy(
        id = extra, name = "Dulce", unitPriceCents = 800, automatico = diezMenos,
        selectedModifiers = antes.map { SelectedModifier("g", "Relleno", it, it, 0) } + SelectedModifier("g", "Relleno", extra, extra, centavos),
    )

    private val quinceExtras = (1..15).map { "Cubierta de temporada sin azúcar añadida número $it" }

    /** Baja hasta el final lo que se desliza de la ventana. */
    private fun hastaAbajo(): List<SemanticsNode> {
        laVentanaAhora().mapNotNull { it.config.getOrNull(SemanticsActions.ScrollBy)?.action }.forEach { it(0f, 100_000f) }
        return laVentanaAhora()
    }

    private fun SemanticsNode.seVeCompleto() =
        size.height > 0 && boundsInRoot.height >= size.height - 1 && boundsInRoot.width >= size.width - 1

    /** Codex código r2 #1 (hz:2eb4740a:D14): los extras empujaban el motivo fuera de la ventana y «Aplicar» nunca se prendía. */
    @Test
    fun `con muchos extras y letra grande se llega al motivo de la cortesia, se escribe y se aplica`() {
        conLetraGrande()
        var regalado: Pair<String, String>? = null
        val venta = CartState(items = listOf(dulce("Fresa", 500, antes = quinceExtras)))
        nodos { CortesiaSubView(venta, onApply = { id, motivo -> regalado = id to motivo }, onRemove = {}, onBack = {}, canCompItems = true) }
            .queSeTocan().single { it.dice("1× Dulce") }.tocar()

        val motivo = hastaAbajo().single { it.config.getOrNull(SemanticsActions.SetText) != null }
        assertThat(motivo.seVeCompleto()).isTrue()
        motivo.config[SemanticsActions.SetText].action!!(AnnotatedString("Cumpleaños"))
        laVentanaAhora().queSeTocan().single { it.dice("Aplicar") }.also { assertThat(it.apagado()).isFalse() }.tocar()
        assertThat(regalado).isEqualTo("Fresa" to "Cumpleaños")
    }

    @Test
    fun `con muchos extras se lee completa la pregunta de quitar la cortesia`() {
        conLetraGrande()
        val venta = CartState(items = listOf(dulce("Fresa", 500, antes = quinceExtras).copy(isCortesia = true, cortesiaReason = "VIP")))
        nodos { CortesiaSubView(venta, onApply = { _, _ -> }, onRemove = {}, onBack = {}, canCompItems = true) }
            .queSeTocan().single { it.dice("1× Dulce") }.tocar()
        assertThat(hastaAbajo().single { it.dice("¿Quitar la cortesía? El producto se vuelve a cobrar: $3.00.") }.seVeCompleto()).isTrue()
    }

    /** Codex código r2 #3 (hz:2eb4740a:D14): los extras se cortaban a un renglón y la pregunta no los decía. */
    @Test
    fun `en Quitar del carrito dos iguales se distinguen por su ultimo extra en la lista y en la pregunta`() {
        conLetraGrande()
        var quitado: String? = null
        fun abrir(vararg productos: CartItem) = nodos { VoidItemsSubView(CartState(items = productos.toList()), onRemove = { quitado = it }, onBack = {}) }
        val cuatro = quinceExtras.take(4)
        val lista = abrir(dulce("Fresa", 500, cuatro), dulce("Nuez", 500, cuatro))
        assertThat(textosCortados()).isEmpty()

        fun tocarElDeNuez(lista: List<SemanticsNode>) = lista.queSeTocan().single { boton -> listOf(boton).textos().any { it.endsWith("Nuez") } }.tocar()
        tocarElDeNuez(lista)
        assertThat(laVentanaAhora().textos().single { "Nuez" in it }).isEqualTo((cuatro + "Nuez").joinToString())
        assertThat(laVentanaAhora().textos()).contains("1× Dulce")
        laVentanaAhora().queSeTocan().single { it.dice("Quitar") }.tocar()
        assertThat(quitado).isEqualTo("Nuez")

        tocarElDeNuez(abrir(dulce("Nuez", 500, quinceExtras)))
        assertThat(hastaAbajo().single { it.dice(PREGUNTA_DE_QUITAR) }.seVeCompleto()).isTrue()
    }

    /** hz:2eb4740a:D14 · Los extras se cortaban a un renglón junto al bote, que borra al primer toque. */
    @Test
    fun `en la hoja dos iguales se leen con todos sus extras, y menos, mas y el bote son de cada uno`() {
        conLetraGrande()
        val lattes = listOf("Vainilla", "Caramelo").map { extra ->
            latte.copy(id = extra, automatico = null, selectedModifiers = listOf("Leche de avena", extra).map { SelectedModifier("g", "Extras", it, it, 0) })
        }
        venta.value = CartState(items = lattes)
        val pantalla = hoja()

        for (uno in lattes) {
            val losExtras = "Leche de avena, ${uno.id}"
            assertThat(textosCortados()).containsNoneOf("Latte", losExtras) // el Total queda abajo: se desliza hasta él
            val extras = pantalla.single { it.dice(losExtras) }
            for (boton in listOf("Quitar uno", "Agregar uno", "Quitar")) {
                val suyo = pantalla.queSeTocan().filter { it.seLlama(boton) }.minBy { abs(it.boundsInRoot.center.y - extras.boundsInRoot.center.y) }
                assertThat(suyo.seVeCompleto()).isTrue()
                suyo.tocar()
            }
        }
        assertThat(tocados).containsExactly("− Vainilla", "+ Vainilla", "bote Vainilla", "− Caramelo", "+ Caramelo", "bote Caramelo").inOrder()
    }

    @Test
    fun `en la hoja un nombre largo se lee completo sin esperar a que se deslice`() {
        conLetraGrande()
        venta.value = CartState(items = listOf(latte.copy(name = "Corte de cabello y barba", automatico = null)))
        val menos = hoja().queSeTocan().single { it.seLlama("Quitar uno") }
        val (nombre, medida) = textosPintados().single { (nodo, _) -> nodo.dice("Corte de cabello y barba") }
        assertThat(nombre.positionInRoot.x + medida.size.width).isAtMost(menos.positionInRoot.x)
        assertThat(textosCortados()).doesNotContain("Corte de cabello y barba")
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

private const val PREGUNTA_DE_QUITAR = "¿Quitar del carrito? La cuenta aún no se ha creado, así que esta acción solo limpia el carrito local."
