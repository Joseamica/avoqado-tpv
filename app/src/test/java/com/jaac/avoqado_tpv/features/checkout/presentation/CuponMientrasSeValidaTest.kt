package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts.CouponSubView
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hz:0dc01bdd:D16 · La pantalla «Cupón» mientras el SERVIDOR no contesta. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CuponMientrasSeValidaTest {

    private val conProducto = CartState(items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000)))
    private var venta by mutableStateOf(conProducto)
    private val respuesta = CompletableDeferred<Result<Unit>>()
    private val pedidos = mutableListOf<String>()

    @After
    fun cerrar() = cerrarPantallas()

    private fun codigo() = laPantallaAhora().first { it.config.getOrNull(SemanticsProperties.EditableText) != null }
    private fun escrito() = codigo().config[SemanticsProperties.EditableText].text

    /** Escribe el código y toca «Aplicar cupón» dos veces en el mismo instante, antes de que la pantalla alcance a apagar el botón. */
    private fun aplicaDosVeces() {
        nodos { CouponSubView(venta, onValidate = { pedidos += it; respuesta.await() }, onClear = {}, onBack = {}) }
        codigo().config[SemanticsActions.SetText].action!!(AnnotatedString("PROMO5"))
        val toque = laPantallaAhora().first { it.dice("Aplicar cupón") }.config[SemanticsActions.OnClick].action!!
        toque()
        // Codex r4 #1: el cupón ya está pedido en cuanto se toca; si no, otro botón tocado enseguida no tendría qué soltar.
        assertThat(pedidos).containsExactly("PROMO5")
        toque()
    }

    @Test
    fun `dos toques mandan una validacion y el codigo no se puede cambiar mientras contesta`() {
        aplicaDosVeces()

        assertThat(laPantallaAhora().any { it.dice("Validando…") }).isTrue()
        assertThat(pedidos).containsExactly("PROMO5")
        assertThat(codigo().config.getOrNull(SemanticsProperties.Disabled)).isNotNull()

        respuesta.complete(Result.failure(Exception(TEXTO_CUPON_DE_OTRA_VENTA)))
        assertThat(laPantallaAhora().any { it.dice("Aplicar cupón") }).isTrue()
        assertThat(laPantallaAhora().any { it.dice(TEXTO_CUPON_DE_OTRA_VENTA) }).isTrue()
        assertThat(codigo().config.getOrNull(SemanticsProperties.Disabled)).isNull()
        assertThat(escrito()).isEqualTo("PROMO5")
    }

    @Test
    fun `al vaciarse el carrito el siguiente cliente no ve el codigo ni el resultado del anterior`() {
        aplicaDosVeces()
        venta = CartState()
        assertThat(laPantallaAhora().any { it.dice("El carrito está vacío") }).isTrue()
        venta = conProducto.copy()
        respuesta.complete(Result.failure(Exception(TEXTO_CUPON_DE_OTRA_VENTA)))

        assertThat(escrito()).isEmpty()
        assertThat(laPantallaAhora().any { it.dice(TEXTO_CUPON_DE_OTRA_VENTA) }).isFalse()
        assertThat(laPantallaAhora().any { it.dice("Aplicar cupón") }).isTrue()
    }

    /** hz:9c525806:D1 · El panel deja crear `VERANO_20` y el campo lo mandaba como `VERANO20`. */
    @Test
    fun `el codigo se manda con su guion bajo y sin lo que ningun cupon lleva`() {
        nodos { CouponSubView(venta, onValidate = { pedidos += it; respuesta.await() }, onClear = {}, onBack = {}) }
        codigo().config[SemanticsActions.SetText].action!!(AnnotatedString("VERANO_20-A !"))

        assertThat(escrito()).isEqualTo("VERANO_20-A")
        laPantallaAhora().first { it.dice("Aplicar cupón") }.config[SemanticsActions.OnClick].action!!()
        assertThat(pedidos).containsExactly("VERANO_20-A")
    }

    /** Cambiarlo a mayúsculas al escribir se come letras con algunos teclados (visto en la D3, hz:9520ac8a:D2): las pone el ViewModel. */
    @Test
    fun `el campo no le cambia las letras al teclado`() {
        nodos { CouponSubView(venta, onValidate = { pedidos += it; respuesta.await() }, onClear = {}, onBack = {}) }
        codigo().config[SemanticsActions.SetText].action!!(AnnotatedString("verano_20"))

        assertThat(escrito()).isEqualTo("verano_20")
    }
}
