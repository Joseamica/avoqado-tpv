package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CartDetailsSheet
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.ManualDiscountSubView
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.textosCortados
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hz:f0195707:D3 · Con un descuento de nombre largo, la hoja de Cobrar no enseñaba cuánto se descontó: el nombre se llevaba todo el renglón. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImporteDelDescuentoEnLaHojaTest {

    @After
    fun cerrar() = cerrarPantallas()

    @Test
    fun `el importe descontado se lee entero aunque el nombre sea largo, tambien con letra grande`() {
        for (letraGrande in listOf(false, true)) {
            if (letraGrande) conLetraGrande()
            for (motivo in listOf("Referido por QA Recomienda (15%)", "Promo")) {
                val pantalla = nodos {
                    CartDetailsSheet(
                        cartState = CartState(
                            items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Papas", unitPriceCents = 4900)),
                            manualDiscountFixedCents = 735, manualDiscountReason = motivo,
                        ),
                        customerName = null, onCustomerTap = {}, onClose = {}, onClearCart = {}, onRemoveItem = {}, onIncrementQuantity = {},
                        onDecrementQuantity = {}, onAddNote = {}, onApplyTax = null, onCharge = {},
                    )
                }
                val importe = pantalla.filter { it.dice("−$7.35") }
                assertWithMessage("«$motivo», letra grande: $letraGrande").that(importe).hasSize(1)
                assertThat(importe.single().boundsInRoot.width).isGreaterThan(40f)
                assertThat(textosCortados()).containsNoneOf("−$7.35", "Descuento ($motivo)")
            }
        }
    }

    /** hz:717fda70:D1 (Codex r1 #1) · Con todo en cortesía el 10 % rebaja $0.00, pero sigue puesto: vuelve con el siguiente producto. */
    @Test
    fun `un porcentaje que ahora rebaja cero se sigue viendo y se puede quitar`() {
        var quitado = false
        val pantalla = nodos {
            ManualDiscountSubView(
                cartState = CartState(
                    items = listOf(
                        CartItem(
                            type = CartItemType.ProductItem("p-1"), name = "Papas", unitPriceCents = 4900,
                            isCortesia = true, cortesiaReason = "VIP",
                        ),
                    ),
                    manualDiscountPercent = 10,
                ),
                onApply = { _, _ -> }, onApplyPercent = { _, _ -> }, onClear = { quitado = true }, onBack = {},
            )
        }
        assertThat(pantalla.filter { it.dice("−$0.00 · 10%") }).hasSize(1)
        assertThat(pantalla.filter { it.dice("Reemplazar descuento") }).hasSize(1)
        pantalla.queSeTocan().single { it.dice("Quitar descuento") }.tocar()
        assertThat(quitado).isTrue()
    }
}
