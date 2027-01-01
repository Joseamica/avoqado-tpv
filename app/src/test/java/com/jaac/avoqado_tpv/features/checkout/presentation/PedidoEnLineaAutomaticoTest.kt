package com.jaac.avoqado_tpv.features.checkout.presentation

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.features.checkout.HORA_DE_AGREGAR
import com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria
import com.jaac.avoqado_tpv.features.checkout.cafe
import com.jaac.avoqado_tpv.features.checkout.cobrarDePrueba
import com.jaac.avoqado_tpv.features.checkout.diezMenos
import com.jaac.avoqado_tpv.features.checkout.domain.descuentosParaImprimir
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesParaImprimir
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import com.jaac.avoqado_tpv.features.checkout.ordenesQueAnotan
import com.jaac.avoqado_tpv.features.checkout.rechazo
import com.jaac.avoqado_tpv.features.ordering.data.dto.ApiResponse
import com.jaac.avoqado_tpv.features.ordering.data.dto.OrderDto
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** hz:2eb4740a:D13 (DINERO) · Lo que «Cobrar» le manda al SERVIDOR de un descuento que se puso solo, con internet, sin él y al reintentar. */
@OptIn(ExperimentalCoroutinesApi::class)
class PedidoEnLineaAutomaticoTest {

    private val pon = mockk<PonAutomaticos> {
        every { para(any(), any(), any(), any(), any()) } returns horaFeliz
        every { horaDeAgregar() } returns HORA_DE_AGREGAR
    }
    private val mandados = mutableListOf<JsonObject>()
    private var contesta: Response<ApiResponse<OrderDto>> = rechazo(503, "")

    private val ordenes = ordenesQueAnotan(mandados) { contesta }
    private val aparato = VentaSinRedEnMemoria()
    private val abiertas = mutableListOf<CheckoutViewModel>()
    private val vm by lazy { abrir() }
    private val leche = SelectedModifier("g-1", "Extras", "m-1", "Leche de avena", 1000)

    private val firma = """{"firma":"v1.firma","addedAt":"2026-12-29T18:00:00.000Z"}"""

    private fun abrir() = cobrarDePrueba(pon, ordenes, aparato).also { abiertas += it }

    @Before
    fun preparar() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined
    }

    @After
    fun limpiar() {
        abiertas.forEach { it.viewModelScope.cancel() }
        soltarMain()
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
    }

    private suspend fun cobrarSinRespuesta(): VentaLocal = Gson().fromJson(
        (vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.VentaLocal).ventaLocalJson, VentaLocal::class.java,
    )

    private fun JsonObject.automaticos() = getAsJsonArray("items").map { it.asJsonObject["autoDiscount"]?.toString() }

    /** El 503 deja la misma venta guardada para subir después: las dos rutas llevan lo mismo. */
    @Test
    fun `con internet y sin el viaja la misma firma, el subtotal completo y el total rebajado`() = runTest {
        vm.addProduct(cafe(), quantity = 2, modifiers = listOf(leche))

        val venta = cobrarSinRespuesta()

        val enLinea = mandados.single()
        val guardado = JsonParser.parseString(venta.pedidoJson).asJsonObject
        assertThat(enLinea.automaticos()).containsExactly(firma)
        assertThat(guardado.automaticos()).containsExactly(firma)
        assertThat(enLinea["subtotal"].asDouble to enLinea["total"].asDouble).isEqualTo(120.0 to 96.0)
        assertThat(guardado["subtotal"].asInt to guardado["total"].asInt).isEqualTo(12000 to 9600)
        assertThat(venta.totalCents).isEqualTo(9600)
        assertThat(enLinea["discount"].asDouble).isEqualTo(0.0)
        assertThat(guardado["discount"].asInt).isEqualTo(0)
        assertThat(guardado["externalId"]).isEqualTo(enLinea["externalId"])
    }

    /** hz:2eb4740a:D14 · El monto no viaja: el SERVIDOR lo saca de la firma. Los totales sí tienen que ser los suyos. */
    @Test
    fun `con pesos por pieza viaja la misma firma y el total ya rebajado, y uno de cero centavos no viaja`() = runTest {
        every { pon.para(any(), any(), any(), any(), any()) } returns diezMenos
        vm.addProduct(cafe(), quantity = 3)
        vm.addProduct(cafe(centavos = 0))

        val venta = cobrarSinRespuesta()

        val enLinea = mandados.single()
        val guardado = JsonParser.parseString(venta.pedidoJson).asJsonObject
        assertThat(enLinea.automaticos()).containsExactly(firma, null).inOrder()
        assertThat(guardado.automaticos()).containsExactly(firma, null).inOrder()
        assertThat(enLinea["subtotal"].asDouble to enLinea["total"].asDouble).isEqualTo(150.0 to 120.0)
        assertThat(guardado["subtotal"].asInt to guardado["total"].asInt).isEqualTo(15000 to 12000)
        assertThat(venta.renglones.first().descuentoAutomatico to venta.renglones.first().descuentoAutomaticoCents).isEqualTo("Cafés" to 3000)
        // Lo mismo en la pantalla y en el papel sin internet: a precio completo y lo rebajado aparte, con su nombre.
        assertThat(vm.cartState.value.totalCents to venta.totalCents).isEqualTo(12000 to 12000)
        assertThat(renglonesParaImprimir(venta).map { it.totalPrice.toPlainString() }).containsExactly("150.00", "0.00").inOrder()
        assertThat(descuentosParaImprimir(venta)!!.map { it.nombre to it.monto.toPlainString() }).containsExactly("Cafés" to "30.00")
    }

    @Test
    fun `quitado, tapado por una cortesia o de cero centavos no viaja por ninguna de las dos`() = runTest {
        vm.addProduct(cafe())
        vm.addProduct(cafe())
        vm.addProduct(cafe(centavos = 1))
        vm.addProduct(cafe())
        val (quitado, regalado) = vm.cartState.value.items
        vm.quitarAutomatico(quitado.id)
        vm.applyCortesiaToItem(regalado.id, "Se cayó")

        val venta = cobrarSinRespuesta()

        assertThat(mandados.single().automaticos().map { it != null }).containsExactly(false, false, false, true).inOrder()
        assertThat(JsonParser.parseString(venta.pedidoJson).asJsonObject.automaticos().map { it != null })
            .containsExactly(false, false, false, true).inOrder()
        assertThat(venta.totalCents).isEqualTo(5000 + 0 + 1 + 4000)
    }

    @Test
    fun `el reintento es la misma venta aunque la hora ya paso, y quitar el descuento la vuelve otra`() = runTest {
        contesta = rechazo(422, "{}")
        vm.addProduct(cafe())
        vm.prepareForPayment()
        every { pon.para(any(), any(), any(), any(), any()) } returns null
        vm.prepareForPayment()
        vm.quitarAutomatico(vm.cartState.value.items.single().id)
        vm.prepareForPayment()

        val (primero, reintento, sinDescuento) = mandados
        assertThat(reintento).isEqualTo(primero)
        assertThat(sinDescuento["externalId"]).isNotEqualTo(primero["externalId"])
        assertThat(sinDescuento["total"].asDouble).isEqualTo(50.0)
    }

    @Test
    fun `si la app muere a medio cobro, vuelve rebajada y es la misma venta`() = runTest {
        contesta = rechazo(422, "{}")
        vm.addProduct(cafe())
        vm.addProduct(cafe())
        vm.quitarAutomatico(vm.cartState.value.items.last().id)
        vm.prepareForPayment()
        vm.viewModelScope.cancel()
        every { pon.para(any(), any(), any(), any(), any()) } returns null // ya no es su hora
        aparato.pasarPorElDisco()

        val reabierta = abrir()
        assertThat(reabierta.cartState.value.items.map { it.totalPriceCents }).containsExactly(4000, 5000).inOrder()
        reabierta.prepareForPayment()

        assertThat(mandados[1]).isEqualTo(mandados[0])
        reabierta.volverAPonerAutomatico(reabierta.cartState.value.items.last().id)
        assertThat(reabierta.cartState.value.totalCents).isEqualTo(8000)
    }

    /**
     * hz:2eb4740a:D14 · Con eso el SERVIDOR vuelve a decidir si cambia el cliente. Las dos se anotan al tocar: la hora de la ficha es la de
     * cuando se abrió, y al mandar nunca se vuelve a mirar el reloj.
     */
    @Test
    fun `cuando se agrego y lo que se quito viajan igual con internet, sin el y al reintentar`() = runTest {
        vm.addProduct(cafe())
        every { pon.para(any(), any(), any(), any(), any()) } returns null
        vm.addProduct(cafe())
        vm.addCustomAmount("Otro importe", 5000)
        vm.quitarAutomatico(vm.cartState.value.items.first().id)
        every { pon.horaDeAgregar() } returns "2026-12-30T00:00:00Z"

        val sinRespuesta = cobrarSinRespuesta()
        vm.prepareForPayment()

        val alCrear = mandados.first()
        val alSubir = JsonParser.parseString(sinRespuesta.pedidoJson).asJsonObject
        for (pedido in listOf(alCrear, alSubir)) {
            val renglones = pedido.getAsJsonArray("items").map { it.asJsonObject }
            assertThat(renglones.map { it["addedAt"]?.asString }).containsExactly(horaFeliz.agregadoEn, HORA_DE_AGREGAR, null).inOrder()
            assertThat(renglones.map { it["removedAutoDiscounts"]?.toString() }).containsExactly("[\"r-1\"]", null, null).inOrder()
            assertThat(pedido.automaticos()).containsExactly(null, null, null)
        }
        assertThat(mandados[1]).isEqualTo(alCrear)
    }

    /** hz:2790c379:D3 · El SERVIDOR corrige el precio y la rebaja, que es un %, sale del nuevo. La llave es la misma. */
    @Test
    fun `si el dueño cambio el precio, la rebaja se calcula del corregido`() = runTest {
        contesta = rechazo(
            409,
            """{"code":"ORDER_PRICE_CHANGED","message":"x","details":{"priceChanges":[{"productId":"p-1","productName":"Café",""" +
                """"displayedUnitPriceCents":5000,"unitPriceCents":6000,"catalogAt":"2026-12-29T17:00:00.000Z"}]}}""",
        )
        vm.addProduct(cafe())
        assertThat(vm.prepareForPayment().isFailure).isTrue()
        assertThat(vm.cartState.value.totalCents).isEqualTo(4800)

        vm.prepareForPayment()
        val (antes, corregido) = mandados
        assertThat(corregido["externalId"]).isEqualTo(antes["externalId"])
        assertThat(antes.automaticos() + corregido.automaticos()).containsExactly(firma, firma)
        assertThat(corregido["subtotal"].asDouble to corregido["total"].asDouble).isEqualTo(60.0 to 48.0)
    }
}
