package com.jaac.avoqado_tpv.features.checkout.presentation

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.features.checkout.HORA_DE_AGREGAR
import com.jaac.avoqado_tpv.features.checkout.cafe
import com.jaac.avoqado_tpv.features.checkout.cobrarDePrueba
import com.jaac.avoqado_tpv.features.checkout.diezMenos
import com.jaac.avoqado_tpv.features.checkout.diezPesosOVeintePorCiento
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import com.jaac.avoqado_tpv.features.checkout.ordenCreada
import com.jaac.avoqado_tpv.features.checkout.preciosQueNoCabenEnUnInt
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/** hz:2eb4740a:D13 · En Cobrar el descuento se pone solo al agregar el producto, y esa vez queda decidido. */
@OptIn(ExperimentalCoroutinesApi::class)
class CheckoutViewModelAutomaticoTest {

    private val pon = mockk<PonAutomaticos> {
        every { para(any(), any(), any(), any(), any()) } returns horaFeliz
        every { horaDeAgregar() } returns HORA_DE_AGREGAR
    }
    private val ordenes = mockk<OrderRepository>(relaxed = true)
    private val vm by lazy { cobrarDePrueba(pon, ordenes) }
    private val renglon get() = vm.cartState.value.items.single()

    @Before
    fun preparar() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined
    }

    @After
    fun limpiar() {
        vm.viewModelScope.cancel()
        soltarMain()
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
    }

    private fun yaPasoLaHora() = every { pon.para(any(), any(), any(), any(), any()) } returns null

    @Test
    fun `el cafe entra rebajado con el menu de ese producto, y una pieza mas no lo decide otra vez`() {
        vm.addProduct(cafe(catalogAt = "2026-12-29T17:00:00.000Z"))
        assertThat(renglon.automatico).isEqualTo(horaFeliz)
        assertThat(vm.cartState.value.totalCents).isEqualTo(4000)

        yaPasoLaHora()
        vm.incrementQuantity(renglon.id)
        assertThat(vm.cartState.value.totalCents).isEqualTo(8000)
        verify(exactly = 1) { pon.para("p-1", "cat-1", 5000, "2026-12-29T17:00:00.000Z", null) }
        verify(exactly = 1) { pon.para(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `quitar lo deja a precio completo y volver a ponerlo sirve aunque la hora ya paso`() {
        vm.addProduct(cafe())
        vm.addProduct(cafe())
        val (uno, otro) = vm.cartState.value.items
        vm.quitarAutomatico(uno.id)
        assertThat(vm.cartState.value.items.map { it.totalPriceCents }).containsExactly(5000, 4000).inOrder()

        yaPasoLaHora()
        vm.volverAPonerAutomatico(uno.id)
        vm.quitarAutomatico(otro.id)
        assertThat(vm.cartState.value.items.map { it.totalPriceCents }).containsExactly(4000, 5000).inOrder()
    }

    @Test
    fun `una cortesia lo tapa y al quitarla vuelve, tambien con la hora ya pasada`() {
        vm.addProduct(cafe())
        vm.applyCortesiaToItem(renglon.id, "Se cayó")
        assertThat(vm.cartState.value.totalCents).isEqualTo(0)
        yaPasoLaHora()
        vm.removeCortesiaFromItem(renglon.id)
        assertThat(vm.cartState.value.totalCents).isEqualTo(4000)
    }

    @Test
    fun `el precio que decide va en centavos y redondeado, no recortado`() {
        vm.automaticoPara(cafe().copy(price = BigDecimal("49.995")))
        verify { pon.para("p-1", "cat-1", 5000, any(), null) }
    }

    @Test
    fun `con un precio que no cabe en 32 bits gana el mismo que en el SERVIDOR`() {
        val cobrar = cobrarDePrueba(diezPesosOVeintePorCiento())
        val ganan = preciosQueNoCabenEnUnInt.map { cobrar.automaticoPara(cafe().copy(price = it))?.id }
        cobrar.viewModelScope.cancel()
        assertThat(ganan).containsExactly("veinte", "veinte")
    }

    /** La ficha se abre a las 18:59 con «−$10.00»; dan las 19:01 y entonces se toca «Agregar». Y al revés. */
    @Test
    fun `de la ficha entra lo que enseno al abrirse, aunque haya pasado la hora`() {
        val alAbrir = vm.automaticoPara(cafe())
        yaPasoLaHora()
        vm.addProduct(cafe(), automatico = alAbrir)
        assertThat(renglon.totalPriceCents).isEqualTo(4000)

        vm.clearCart()
        val sinDescuento = vm.automaticoPara(cafe())
        every { pon.para(any(), any(), any(), any(), any()) } returns horaFeliz
        vm.addProduct(cafe(), automatico = sinDescuento)
        assertThat(renglon.totalPriceCents).isEqualTo(5000)
    }

    @Test
    fun `un importe tecleado nunca lleva descuento automatico`() {
        vm.addCustomAmount("Otro importe", 5000)
        assertThat(renglon.automatico).isNull()
        assertThat(vm.cartState.value.totalCents).isEqualTo(5000)
        verify(exactly = 0) { pon.para(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `con la venta preparandose, Quitar y Volver a poner se rechazan`() = runTest {
        val respuesta = CompletableDeferred<Result<Order>>()
        coEvery { ordenes.createOrderWithItems(any(), any()) } coAnswers { respuesta.await() }
        vm.addProduct(cafe())
        vm.addProduct(cafe())
        vm.quitarAutomatico(vm.cartState.value.items.first().id)
        val antes = vm.cartState.value

        val cobro = async(start = CoroutineStart.UNDISPATCHED) { vm.prepareForPayment() }
        assertThat(vm.ventaEnPreparacion.value).isTrue()
        vm.volverAPonerAutomatico(antes.items.first().id)
        vm.quitarAutomatico(antes.items.last().id)
        assertThat(vm.cartState.value).isEqualTo(antes)
        respuesta.complete(Result.success(ordenCreada("90.00")))
        assertThat(cobro.await().isSuccess).isTrue()
    }

    private suspend fun avisoAlCobrarEnCero(): String {
        coEvery { ordenes.createOrderWithItems(any(), any()) } returns Result.success(ordenCreada("0.00"))
        return (vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.CompletedFreeCart).aviso
    }

    @Test
    fun `una venta que el automatico deja en cero no se anuncia como cortesia`() = runTest {
        every { pon.para(any(), any(), any(), any(), any()) } returns horaFeliz.copy(porcentaje = 100.0)
        vm.addProduct(cafe())
        assertThat(avisoAlCobrarEnCero()).isEqualTo("Venta T-1 completada en $0.00")
    }

    /** hz:2eb4740a:D14 */
    @Test
    fun `los pesos por pieza siguen a las piezas con mas y con menos`() {
        every { pon.para(any(), any(), any(), any(), any()) } returns diezMenos
        vm.addProduct(cafe(), quantity = 3)
        assertThat(vm.cartState.value.totalCents).isEqualTo(12000)
        vm.incrementQuantity(renglon.id)
        assertThat(vm.cartState.value.totalCents).isEqualTo(16000)
        repeat(3) { vm.decrementQuantity(renglon.id) }
        assertThat(vm.cartState.value.totalCents).isEqualTo(4000)
    }

    @Test
    fun `un producto que cuesta menos que el monto queda en cero, nunca negativo, y sus extras si se cobran`() = runTest {
        every { pon.para(any(), any(), any(), any(), any()) } returns diezMenos
        vm.addProduct(cafe(centavos = 800))
        assertThat(vm.cartState.value.totalCents).isEqualTo(0)
        assertThat(vm.cartState.value.enCeroPorAutomatico).isTrue()
        assertThat(avisoAlCobrarEnCero()).isEqualTo("Venta T-1 completada en $0.00")

        vm.clearCart()
        vm.addProduct(cafe(centavos = 800), modifiers = listOf(SelectedModifier("g", "Extras", "m", "Avena", 500)))
        assertThat(vm.cartState.value.totalCents).isEqualTo(300)
    }

    @Test
    fun `con una cortesia de verdad el aviso sigue igual`() = runTest {
        every { pon.para(any(), any(), any(), any(), any()) } returns horaFeliz.copy(porcentaje = 100.0)
        vm.addProduct(cafe())
        vm.addProduct(cafe())
        vm.applyCortesiaToItem(vm.cartState.value.items.first().id, "Se cayó")
        assertThat(avisoAlCobrarEnCero()).isEqualTo("Venta T-1 completada como cortesía")
    }

    @Test
    fun `lo que falta para llegar a cero lo puso la cajera, sigue siendo cortesia`() = runTest {
        vm.addProduct(cafe())
        vm.applyManualPercentDiscount(100, "Se cayó")
        assertThat(avisoAlCobrarEnCero()).isEqualTo("Venta T-1 completada como cortesía")
    }
}
