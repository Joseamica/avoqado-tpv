package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.ShortcutsGridView
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.referrals.presentation.ReferralCaptureSection
import com.jaac.avoqado_tpv.features.referrals.presentation.ReferralCaptureUiState
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import java.math.BigDecimal
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:ec8ddb18:D2 · Sin internet, «Cobrar» pedía quitar el descuento y el atajo «Descuento» no se podía abrir. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class QuitarDescuentoSinRedTest {
    @After fun cerrar() = cerrarPantallas()

    private var venta by mutableStateOf(CartState())

    private val papas = CartState(items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Papas", unitPriceCents = 4900)))
    private val cupon = Discount(
        id = "c-1", name = "Verano (VERANO)", type = DiscountType.PERCENTAGE, value = BigDecimal.TEN, scope = DiscountScope.ORDER,
        conditions = null, active = true, requiresAuthorization = false, couponCode = "VERANO",
    )

    private fun atajosSinRed(planBloqueado: Boolean = false, conPermiso: Boolean = false) = nodos {
        ShortcutsGridView(
            cartState = venta, shortcuts = emptyList(), selectedCustomer = null, onShortcutTap = {}, onConfigureTap = {},
            onApplyCortesia = { _, _ -> }, onRemoveCortesia = {}, onApplyManualDiscount = { _, _ -> }, onApplyManualPercentDiscount = { _, _ -> },
            onClearManualDiscount = { venta = venta.sinDescuentoAMano().copy(orderDiscount = null) },
            onValidateCoupon = { Result.success(Unit) }, onRemoveItem = {}, onSelectCustomer = {}, onConfirmPayLater = { Result.success(Unit) },
            manualDiscountPlanLocked = planBloqueado, sinRed = true, canApplyDiscount = conPermiso,
        )
    }

    private fun seQuita(antes: CartState, seLee: String, planBloqueado: Boolean = false, conPermiso: Boolean = false) {
        venta = antes
        val atajos = atajosSinRed(planBloqueado, conPermiso)
        assertThat(atajos.textos()).doesNotContain("Descuento\nNecesita internet")
        atajos.single { it.dice("Descuento") }.tocar()

        val abierto = laPantallaAhora()
        assertThat(abierto.textos()).contains(seLee)
        assertThat(abierto.textos()).containsNoneOf("Aplicar", "Reemplazar descuento", "Porcentaje", "Al cobrar, un gerente lo autoriza con su PIN")
        abierto.single { it.dice("Quitar descuento") }.tocar()

        assertThat(venta).isEqualTo(papas)
        assertThat(laPantallaAhora().textos()).contains(if (conPermiso) "Descuento" else "Descuento\nNecesita internet")
    }

    @Test fun `sin internet y sin permiso, el descuento a mano ya puesto se abre solo para quitarlo`() =
        seQuita(papas.copy(manualDiscountPercent = 10), "−$4.90 · 10%")

    @Test fun `sin internet y sin permiso, el cupon ya puesto tambien se quita desde Descuento`() =
        seQuita(papas.copy(orderDiscount = cupon), "Descuento actual: Verano (VERANO) (10%).")

    @Test fun `sin el plan del descuento a mano tambien se puede quitar el que ya esta`() =
        seQuita(papas.copy(manualDiscountPercent = 15, manualDiscountSource = "REFERRAL_NEW_CUSTOMER"), "−$7.35", planBloqueado = true)

    @Test fun `con permiso pero sin el plan, el cupon tambien se quita sin internet`() =
        seQuita(papas.copy(orderDiscount = cupon), "Descuento actual: Verano (VERANO) (10%).", planBloqueado = true, conPermiso = true)

    @Test fun `sin internet y sin descuento puesto, el atajo sigue apagado`() {
        venta = papas
        assertThat(atajosSinRed().textos()).contains("Descuento\nNecesita internet")
    }

    @Test fun `el aviso del referido solo dice su descuento mientras sigue puesto`() {
        fun aviso(puesto: Boolean) = nodos {
            ReferralCaptureSection(
                code = "VECINA", uiState = ReferralCaptureUiState.Valid("Vecina", 15), customerSelected = true,
                onCodeChange = {}, onValidate = {}, onClear = {}, onForceOverride = {}, descuentoPuesto = puesto,
            )
        }.textos()
        assertThat(aviso(puesto = true)).containsAtLeast("Referido por Vecina", "Se aplicó 15% descuento")
        val reemplazado = aviso(puesto = false)
        assertThat(reemplazado).contains("Referido por Vecina")
        assertThat(reemplazado).doesNotContain("Se aplicó 15% descuento")
    }
}
