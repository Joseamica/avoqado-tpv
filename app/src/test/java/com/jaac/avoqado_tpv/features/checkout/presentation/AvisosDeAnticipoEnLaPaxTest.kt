package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.NumericKeypadView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.SearchBarView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.TabSelectorView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartDetailsSheet
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartPanelView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.CouponSubView
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.PayLaterSubView
import com.jaac.avoqado_tpv.features.ordering.data.dto.AnticipoSinUsarDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.CuentaDeCitaDto
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.textosCortados
import com.jaac.avoqado_tpv.features.tables.presentation.textosPintados
import com.jaac.avoqado_tpv.features.tables.presentation.tocarConElDedo
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.math.BigDecimal

/**
 * hz:0e9fdf20:D1 · Con las letras medidas: los avisos no sacan «Cobrar» de la terminal, ni aplastan el teclado, ni dejan sin lugar los botones de
 * Atajos. Aquí quedan 360 × 584 dp: la prueba pinta una barra de título de 56 que la PAX (640) no tiene; allá cada tecla mide 14 más.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvisosDeAnticipoEnLaPaxTest {

    @After
    fun cerrar() = cerrarPantallas()

    private fun aviso(nombre: String = "Ana", importe: String = "300", cosa: String = "cita") =
        textoDelAnticipo(AnticipoSinUsarDto("r-1", nombre, "2026-12-25T22:00:00.000Z", "Corte", importe), VenueTimeZone.MEXICO, cosa)!!

    private val nombreLargo = aviso("Ana Sofía Hernández", "1300")

    private fun cuenta(falta: String, nombre: String = "Ana Sofía Hernández", cosa: String = "cita") = textoDeLaCuenta(
        CuentaDeCitaDto(nombre, "2026-12-25T16:00:00.000Z", "RES-12241430", listOf("p-1"), falta), VenueTimeZone.MEXICO, cosa,
    )!!

    /** hz:4088e050:D1 · «reserva», donde se reservan mesas, es más larga que «cita». */
    private val cosas = listOf("cita", "reserva")

    /** El más alto de los dos que salen con red: dos renglones y su botón. */
    private val sinPermiso = AvisoDescuentoDelCliente.SinPermiso("Ana", "10 %", puedePedirPin = true)

    private val venta = CartState(items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000)))

    private val cliente = Customer(
        id = "c-ana", firstName = "Ana", lastName = null, email = null, phone = null, loyaltyPoints = 0, totalVisits = 0,
        totalSpent = BigDecimal.ZERO, customerGroup = null, descuentoDelCliente = null,
    )

    /** Con «Descuento (Ana)  −$25.00  Quitar» abajo. */
    private val conDescuentoPuesto = venta.copy(
        orderDiscount = Discount(
            id = "d-1", name = "Ana", type = DiscountType.PERCENTAGE, value = BigDecimal.TEN, scope = DiscountScope.ORDER, conditions = null,
            active = true, requiresAuthorization = false, maxDiscountAmount = null, couponCode = null,
        ),
        descuentoEsDelCliente = true,
    )

    private fun enCobrar(
        anticipos: List<AvisoDeAnticipo>, descuento: AvisoDescuentoDelCliente?, venta: CartState, pestana: @Composable () -> Unit,
    ): List<SemanticsNode> {
        val pantalla = nodos {
            Column(Modifier.fillMaxSize()) {
                SearchBarView(isLoading = false, onSearchTap = {}, onRefresh = {}, onBarcodeScan = {})
                TabSelectorView(selectedTab = InputTab.KEYPAD, onTabSelected = {})
                Box(Modifier.fillMaxWidth().weight(1f)) { pestana() }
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
        return pantalla
    }

    /** El alto en dp de una tecla del teclado, con el botón «Cobrar» entero dentro de la pantalla. */
    private fun altoDeLaTecla(anticipos: List<AvisoDeAnticipo>, descuento: AvisoDescuentoDelCliente? = null, venta: CartState = this.venta) =
        enCobrar(anticipos, descuento, venta) {
            NumericKeypadView(amountCents = 0, onAmountChange = {}, onAddToCart = {}, useCompactSizing = true)
        }.first { it.dice("5") }.boundsInRoot.height / 2

    /** Con el anticipo, con el descuento del cliente además, y con sólo el aviso de su descuento: así ya se perdía «Pagar después» (r1, 5). */
    private fun conCadaAviso(revisa: (List<AvisoDeAnticipo>, AvisoDescuentoDelCliente?, CartState) -> Unit) {
        val productos = List(3) { CartItem(type = CartItemType.ProductItem("p-$it"), name = "Corte $it", unitPriceCents = 25000) }
        revisa(listOf(aviso()), null, venta.copy(items = productos))
        revisa(listOf(aviso()), null, conDescuentoPuesto.copy(items = productos))
        revisa(emptyList(), sinPermiso, venta.copy(items = productos))
    }

    /** Se desliza hasta abajo y se toca con el dedo: el botón tiene que estar entero y a la vista. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun deslizarYTocar(boton: String) {
        val forma = laPantallaAhora().firstOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
        forma?.config?.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, 5_000f)
        esperar()
        forma?.root?.measureAndLayoutForTest() // aquí nada se dibuja: lo deslizado no se acomoda solo
        val donde = laPantallaAhora().first { it.dice(boton) }.boundsInRoot
        assertWithMessage("alto de «$boton», en pixeles").that(donde.height).isAtLeast(80f) // 40 dp
        tocarConElDedo(donde.center)
        esperar()
    }

    private fun pintados() = textosPintados().map { (_, medida) -> medida.layoutInput.text.text }

    @Test
    fun `con el descuento ya puesto el aviso cabe entero y las teclas quedan en 43 dp, tambien con un nombre completo`() {
        // Con «reserva» y un nombre completo son tres renglones, no dos: 5 dp menos por tecla (en la PAX, 14 más que aquí).
        for ((cosa, tecla) in listOf("cita" to 43f, "reserva" to 38f)) for (anticipo in listOf(
            aviso(cosa = cosa), aviso("Ana Sofía Hernández", "1300", cosa), cuenta("1300", cosa = cosa), cuenta("0", cosa = cosa),
        )) {
            assertWithMessage(anticipo.corto).that(altoDeLaTecla(listOf(anticipo), venta = conDescuentoPuesto)).isAtLeast(tecla) // 62 sin el anticipo
            assertThat(pintados()).containsAtLeast(anticipo.corto, "Quitar") // el descuento ya cambió el total: no se esconde
            assertThat(textosCortados()).doesNotContain(anticipo.corto)
        }
    }

    @Test
    fun `con letra grande y nombre completo se lee No le cobres completo`() {
        conLetraGrande()
        assertThat(altoDeLaTecla(listOf(nombreLargo), venta = conDescuentoPuesto)).isAtLeast(29f) // 58 sin el anticipo
        val (nodo, medida) = textosPintados().single { (_, medida) -> medida.layoutInput.text.text == nombreLargo.corto }
        assertThat(nombreLargo.corto.take(medida.getLineEnd(0))).startsWith("No le cobres completo")
        assertThat(nodo.boundsInRoot.height).isAtLeast(medida.getLineBottom(0))
    }

    @Test
    fun `con letra grande la cuenta de la cita se lee entera`() {
        conLetraGrande()
        for (cuenta in cosas.flatMap { listOf(cuenta("1300", cosa = it), cuenta("0", cosa = it)) }) {
            assertThat(altoDeLaTecla(listOf(cuenta), venta = conDescuentoPuesto)).isAtLeast(29f) // 58 sin el aviso
            assertThat(pintados()).contains(cuenta.corto)
            assertThat(textosCortados()).doesNotContain(cuenta.corto)
        }
    }

    @Test
    fun `con letra grande y un nombre muy largo se corta el final, nunca No cobres aqui la cita de`() {
        conLetraGrande()
        val cuenta = cuenta("1300", nombre = "María Fernanda de los Ángeles Robles")
        assertThat(altoDeLaTecla(listOf(cuenta), venta = conDescuentoPuesto)).isAtLeast(29f)
        val (nodo, medida) = textosPintados().single { (_, medida) -> medida.layoutInput.text.text == cuenta.corto }
        val ultimo = medida.lineCount - 1
        assertThat(nodo.boundsInRoot.height).isAtLeast(medida.getLineBottom(ultimo))
        assertThat(cuenta.corto.take(medida.getLineEnd(ultimo, visibleEnd = true))).startsWith("No cobres aquí la cita de María Fernanda")
    }

    private fun hoja(anticipos: List<AvisoDeAnticipo>) = nodos {
        CartDetailsSheet(
            cartState = venta, customerName = "Ana", onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = {},
            onIncrementQuantity = {}, onDecrementQuantity = {}, onAddNote = {}, onApplyTax = null, onCharge = {},
            avisoDescuentoDelCliente = sinPermiso, avisosDeAnticipo = anticipos,
        )
    }

    /** Con el aviso de su descuento arriba, que es el caso con menos lugar. */
    @Test
    fun `en la hoja, la cita ya cobrada se lee entera sin deslizar, tambien con letra grande`() {
        for ((letraGrande, cosa) in listOf(false, true).flatMap { grande -> cosas.map { grande to it } }) {
            if (letraGrande) conLetraGrande()
            hoja(listOf(cuenta("0", cosa = cosa)))
            val completo = pintados().single { "ya se cobró" in it }
            assertThat(completo).endsWith("quítala de esta venta. Si se la reembolsaron, cobra sólo lo que le devolvieron.")
            assertWithMessage("letra grande: $letraGrande").that(textosCortados()).doesNotContain(completo)
        }
    }

    @Test
    fun `con anticipo y cuentas, abajo sale el anticipo, y la hoja trae todo con que hacer una vez, en el anticipo`() {
        val cuentas = listOf(cuenta("1300"), cuenta("0"))
        altoDeLaTecla(listOf(aviso()) + cuentas)
        assertThat(pintados()).contains(aviso().corto)
        assertThat(pintados()).containsNoneOf(cuentas[0].corto, cuentas[1].corto)

        hoja(listOf(aviso()) + cuentas)
        assertThat(pintados()).containsAtLeastElementsIn(cuentas.map { it.completo })
        val conQueHacer = pintados().filter { "Pide que marquen su llegada" in it }
        assertThat(conQueHacer).hasSize(1)
        assertThat(conQueHacer.single()).startsWith(aviso().completo)

        hoja(cuentas)
        assertThat(pintados()).containsAtLeastElementsIn(cuentas.map { it.completo })
        assertThat(pintados().filter { "Pide que marquen su llegada" in it }).isEmpty()
    }

    @Test
    fun `con varios anticipos y el aviso del descuento, abajo sale solo el primer anticipo y la hoja trae todo`() {
        val anticipos = listOf(aviso(), aviso("Luis", "80.5"), nombreLargo)
        assertThat(altoDeLaTecla(anticipos, descuento = sinPermiso)).isAtLeast(55f)
        assertThat(pintados()).contains(anticipos[0].corto)
        assertThat(pintados()).containsNoneOf(anticipos[1].corto, anticipos[2].corto, "Pedir autorización")

        hoja(anticipos)
        assertThat(pintados()).contains("Pedir autorización")
        val todo = pintados().joinToString("\n")
        anticipos.forEach { assertThat(todo).contains(it.completo) }
        assertWithMessage("qué hacer, una sola vez").that(todo.split("Pide que marquen su llegada")).hasSize(2)

        hoja(anticipos.take(1))
        assertThat(pintados()).contains(
            "Ana trae $300.00 de anticipo (cita de hoy, 4:00 p. m.). Pide que marquen su llegada; luego cobra su cuenta " +
                "en «Cuentas por cobrar» (o en «Mesas», si es de una mesa), ya con el anticipo descontado. Si no pueden marcarla, cóbrale " +
                "lo que falta y pide que en el panel contesten «Le cobramos sólo lo que faltaba».",
        )
    }

    /** hz:6099256e:D1 · Con «Mesas» apagado en esta terminal, la hoja no manda a un botón que no está en el Inicio. */
    @Test
    fun `sin Mesas en la terminal, la hoja dice donde se atienden las mesas`() {
        hoja(listOf(aviso().copy(conMesas = false)))
        assertThat(pintados()).contains(
            "Ana trae $300.00 de anticipo (cita de hoy, 4:00 p. m.). Pide que marquen su llegada; luego cobra su cuenta en «Cuentas por " +
                "cobrar» (o en la terminal o la tablet donde se atienden las mesas, si es de una mesa), ya con el anticipo descontado. Si no " +
                "pueden marcarla, cóbrale lo que falta y pide que en el panel contesten «Le cobramos sólo lo que faltaba».",
        )
    }

    /** hz:0e9fdf20:D4 · Una cita con anticipo y otra con depósito: cada recuadro usa su palabra, también en qué hacer. */
    @Test
    fun `en la hoja, el anticipo y el deposito se dicen cada uno con su palabra`() {
        val anticipo = aviso("Luis", "80.5")
        val deposito = textoDelAnticipo(
            Gson().fromJson(
                """{"guestName":"Ana","startsAt":"2026-12-25T22:00:00.000Z","amount":"300","paidWhenBooking":true}""",
                AnticipoSinUsarDto::class.java,
            ),
            VenueTimeZone.MEXICO,
        )!!
        fun queHacer(avisos: List<AvisoDeAnticipo>): String {
            hoja(avisos)
            assertThat(pintados()).containsAtLeastElementsIn(avisos.dropLast(1).map { it.completo })
            return pintados().single { "Pide que marquen su llegada" in it }
        }

        val conDeposito = queHacer(listOf(anticipo, deposito))
        assertThat(conDeposito).startsWith("Ana trae $300.00 de depósito (cita de hoy, 4:00 p. m.). Pide que marquen su llegada")
        assertThat(conDeposito).contains("ya con el depósito descontado")
        assertThat(conDeposito).doesNotContain("anticipo")

        val conAnticipo = queHacer(listOf(deposito, anticipo))
        assertThat(conAnticipo).contains("ya con el anticipo descontado")
        assertThat(conAnticipo).doesNotContain("depósito")
    }

    @Test
    fun `Pagar despues con tres productos se alcanza a confirmar`() = conCadaAviso { anticipos, descuento, venta ->
        var confirmado = 0
        enCobrar(anticipos, descuento, venta) {
            PayLaterSubView(venta, cliente, onSelectCustomer = {}, onConfirm = { confirmado++; Result.success(Unit) }, onBack = {})
        }
        deslizarYTocar("Confirmar Pagar después")
        assertThat(confirmado).isEqualTo(1)
    }

    @Test
    fun `el cupon se alcanza a aplicar`() = conCadaAviso { anticipos, descuento, venta ->
        val codigos = mutableListOf<String>()
        enCobrar(anticipos, descuento, venta) {
            CouponSubView(venta, onValidate = { codigos += it; Result.success(Unit) }, onClear = {}, onBack = {})
        }
        laPantallaAhora().firstNotNullOf { it.config.getOrNull(SemanticsActions.SetText) }.action!!(AnnotatedString("PROMO5"))
        deslizarYTocar("Aplicar cupón")
        assertThat(codigos).containsExactly("PROMO5")
    }
}
