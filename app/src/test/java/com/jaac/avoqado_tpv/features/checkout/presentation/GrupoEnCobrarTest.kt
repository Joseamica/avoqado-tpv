package com.jaac.avoqado_tpv.features.checkout.presentation

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticosGuardados
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.domain.automaticos.ReglaAutomatica
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria
import com.jaac.avoqado_tpv.features.checkout.cafe
import com.jaac.avoqado_tpv.features.checkout.cobrarDePrueba
import com.jaac.avoqado_tpv.features.checkout.domain.armarPedidoParaMobile
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import com.jaac.avoqado_tpv.features.checkout.ordenCreada
import com.jaac.avoqado_tpv.features.checkout.ordenesQueAnotan
import com.jaac.avoqado_tpv.features.checkout.rechazo
import com.jaac.avoqado_tpv.features.ordering.data.dto.ApiResponse
import com.jaac.avoqado_tpv.features.ordering.data.dto.OrderDto
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerGroup
import com.jaac.avoqado_tpv.features.ordering.domain.DescuentoDelCliente
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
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
import retrofit2.Response
import java.math.BigDecimal
import java.time.Instant

/**
 * hz:2eb4740a:D14 (DINERO) · Al elegir, cambiar o quitar al cliente en Cobrar, cada producto vuelve a decidir su descuento, sólo si cambió el
 * grupo. Decide el de verdad: hora feliz (20 %) hasta las 7:00, 30 % para el grupo de Lupita y Ana, y $20 menos para el de Beto.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GrupoEnCobrarTest {

    private var ahora = EN_HORA_FELIZ
    private var reglas = listOf(
        ReglaAutomatica(id = "HF", name = "Hora feliz", value = 20.0, scope = "ITEM", timeFrom = "17:00", timeUntil = "18:59", firma = "firma-HF"),
        ReglaAutomatica(id = "V30", name = "Vecinos", value = null, porcentaje = 30.0, scope = "ITEM", firma = "firma-V30", customerGroupId = "vecinos"),
        ReglaAutomatica(id = "E20", name = "Equipo", value = null, montoCents = 2000, scope = "ITEM", firma = "firma-E20", customerGroupId = "equipo"),
    )
    private val pon = PonAutomaticos(
        mockk {
            every { bajadas } answers { listOf(AutomaticosGuardados("venue-1", reglas, BAJADA.toString(), "1", 0, 0)) }
            every { marcaDeSalida() } answers { (ahora.toEpochMilli() - BAJADA.toEpochMilli()).let { ReglasDeCaja.Marca("1", it, it) } }
        },
        mockk { every { getVenueId() } returns "venue-1"; every { getVenueTimezone() } returns "America/Mexico_City" },
    )

    private val lupita = cliente("c-lupita", "Lupita", "vecinos")
    private val ana = cliente("c-ana", "Ana", "vecinos")
    private val beto = cliente("c-beto", "Beto", "equipo")

    private val mandados = mutableListOf<JsonObject>()
    private var contesta: Response<ApiResponse<OrderDto>> = rechazo(422, "{}")
    private var ordenes: OrderRepository = ordenesQueAnotan(mandados) { contesta }
    private val aparato = VentaSinRedEnMemoria()
    private val conexion = ConnectionStateManager()
    private val abiertas = mutableListOf<CheckoutViewModel>()
    private val vm by lazy { abrir() }

    private fun abrir() = cobrarDePrueba(pon, ordenes, aparato, conexion).also { abiertas += it }

    @Before
    fun preparar() {
        VenueTimeZone.invalidateCache()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined
    }

    @After
    fun limpiar() {
        abiertas.forEach { it.viewModelScope.cancel() }
        soltarMain()
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
        VenueTimeZone.invalidateCache()
    }

    private fun cliente(id: String, nombre: String, grupo: String?, descuento: DescuentoDelCliente? = null) = Customer(
        id = id, firstName = nombre, lastName = null, email = null, phone = null, loyaltyPoints = 0, totalVisits = 0,
        totalSpent = BigDecimal.ZERO, customerGroup = grupo?.let { CustomerGroup(it, it, null) }, descuentoDelCliente = descuento,
    )

    private fun CheckoutViewModel.precios() = cartState.value.items.map { it.totalPriceCents }
    private fun CheckoutViewModel.descuentos() = cartState.value.items.map { it.automaticoVigente?.id }

    /** Uno a las 6:58 en su hora feliz ($40) y otro a las 7:03 ($50). */
    private fun CheckoutViewModel.dosCafes() {
        ahora = EN_HORA_FELIZ
        addProduct(cafe())
        ahora = DESPUES
        addProduct(cafe())
    }

    private fun JsonObject.renglones() = getAsJsonArray("items").map { it.asJsonObject }

    // ── Elegir, cambiar y quitar ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `dos cafes, uno con hora feliz, llega Lupita y al quitarla cada uno vuelve a lo suyo`() {
        vm.dosCafes()
        assertThat(vm.precios()).containsExactly(4000, 5000).inOrder()
        val antes = vm.cartState.value

        vm.selectCustomer(lupita)
        assertThat(vm.descuentos()).containsExactly("V30", "V30")
        assertThat(vm.cartState.value.totalCents).isEqualTo(7000)

        ahora = DESPUES.plusSeconds(600)
        vm.selectCustomer(null)
        assertThat(vm.cartState.value).isEqualTo(antes)
    }

    @Test
    fun `cambiar a otra del mismo grupo no mueve nada, tampoco el que se le quito a mano`() {
        vm.selectCustomer(lupita)
        vm.dosCafes()
        vm.quitarAutomatico(vm.cartState.value.items.first().id)
        val antes = vm.cartState.value
        assertThat(vm.precios()).containsExactly(5000, 3500).inOrder()

        reglas = emptyList()
        vm.selectCustomer(ana)

        assertThat(vm.cartState.value).isEqualTo(antes)
    }

    @Test
    fun `con otro de otro grupo entra el suyo, y uno quitado a mano no vuelve con su grupo`() {
        vm.selectCustomer(lupita)
        vm.dosCafes()
        vm.quitarAutomatico(vm.cartState.value.items.last().id)

        vm.selectCustomer(beto)
        assertThat(vm.descuentos()).containsExactly("E20", "E20")
        assertThat(vm.cartState.value.totalCents).isEqualTo(6000)

        vm.selectCustomer(lupita)
        assertThat(vm.descuentos()).containsExactly("V30", null).inOrder()
    }

    @Test
    fun `lo que se agrega con ella elegida ya sale con el suyo, tambien desde la ficha`() {
        vm.selectCustomer(lupita)
        vm.addProduct(cafe())
        vm.addProduct(cafe(), automatico = vm.automaticoPara(cafe()))
        vm.addCustomAmount("Otro importe", 5000)

        assertThat(vm.precios()).containsExactly(3500, 3500, 5000).inOrder()
    }

    @Test
    fun `la misma persona vuelve con otro grupo y se decide otra vez`() {
        vm.dosCafes()
        vm.selectCustomer(lupita)

        vm.selectCustomer(cliente("c-lupita", "Lupita", "equipo"))
        assertThat(vm.precios()).containsExactly(3000, 3000)

        vm.selectCustomer(cliente("c-lupita", "Lupita", grupo = null))
        assertThat(vm.precios()).containsExactly(4000, 5000).inOrder()
    }

    /** La ficha se abre a las 6:58 con «−$10.00» y se toca «Agregar» a las 7:03: su hora es la de la ficha. */
    @Test
    fun `lo que entro por la ficha con su hora feliz la recupera al quitar al cliente`() {
        val alAbrir = vm.automaticoPara(cafe())
        ahora = DESPUES
        vm.addProduct(cafe(), automatico = alAbrir)
        vm.selectCustomer(lupita)
        assertThat(vm.precios()).containsExactly(3500)

        vm.selectCustomer(null)
        assertThat(vm.precios()).containsExactly(4000)
    }

    /** 30 % en el producto y 10 % sobre lo que queda; al irse, se van los dos. */
    @Test
    fun `se suma con el descuento propio del cliente`() {
        vm.addProduct(cafe())
        ahora = DESPUES
        vm.selectCustomer(cliente("c-lupita", "Lupita", "vecinos", DescuentoDelCliente("d-10", "Cliente", DiscountType.PERCENTAGE, 10.0, null)))
        assertThat(vm.precios()).containsExactly(3500)
        assertThat(vm.cartState.value.totalCents).isEqualTo(3150)

        vm.selectCustomer(null)
        assertThat(vm.cartState.value.totalCents).isEqualTo(4000)
    }

    @Test
    fun `con la venta preparandose, ni elegir ni quitar al cliente mueve nada`() = runTest {
        val respuesta = CompletableDeferred<Result<Order>>()
        ordenes = mockk(relaxed = true) { coEvery { createOrderWithItems(any(), any(), any()) } coAnswers { respuesta.await() } }
        vm.dosCafes()
        vm.selectCustomer(lupita)
        val antes = vm.cartState.value
        assertThat(antes.totalCents).isEqualTo(7000)

        val cobro = async(start = CoroutineStart.UNDISPATCHED) { vm.prepareForPayment() }
        assertThat(vm.ventaEnPreparacion.value).isTrue()
        vm.selectCustomer(null)
        vm.selectCustomer(beto)
        vm.clearCart()
        assertThat(vm.cartState.value).isEqualTo(antes)
        assertThat(vm.selectedCustomer.value).isEqualTo(lupita)
        respuesta.complete(Result.failure(IllegalStateException("x")))
        cobro.await()
    }

    // ── Vaciar ──────────────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `Vaciar tambien quita al cliente, y la venta que sigue nace sin su descuento`() {
        vm.selectCustomer(lupita)
        vm.dosCafes()

        vm.clearCart()
        vm.addProduct(cafe())

        assertThat(vm.selectedCustomer.value).isNull()
        assertThat(vm.precios()).containsExactly(5000)
    }

    /** El café de Lupita, de cortesía y ya sin hora feliz. */
    private fun CheckoutViewModel.cortesiaDeLupita() {
        ahora = DESPUES
        selectCustomer(lupita)
        addProduct(cafe())
        applyCortesiaToItem(cartState.value.items.single().id, "Cortesía")
    }

    /** La siguiente en la fila no es Lupita: ni a su nombre ni con su descuento. */
    private fun CheckoutViewModel.laQueSigueNaceLimpia() {
        addProduct(cafe())
        assertThat(selectedCustomer.value).isNull()
        assertThat(precios()).containsExactly(5000)
    }

    @Test
    fun `terminar una venta en 0 pesos suelta a Lupita, y la que sigue nace sin su descuento`() = runTest {
        ordenes = mockk(relaxed = true) { coEvery { createOrderWithItems(any(), any(), any()) } returns Result.success(ordenCreada("0.00")) }
        vm.cortesiaDeLupita()

        assertThat(vm.prepareForPayment().getOrThrow()).isInstanceOf(PaymentNavigationPayload.CompletedFreeCart::class.java)
        vm.clearCart() // lo que hace la pantalla

        vm.laQueSigueNaceLimpia()
    }

    /** Sin internet era peor: la hoja de clientes no abre, así que no había cómo quitarla. */
    @Test
    fun `sin internet tambien la suelta, y la venta guardada y su ticket siguen siendo de Lupita`() = runTest {
        vm.cortesiaDeLupita()
        conexion.setInternetConnected(false)

        val venta = (vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.VentaEnCeroGuardada).venta

        vm.laQueSigueNaceLimpia()
        assertThat(aparato.filas).containsExactly(venta)
        assertThat(JsonParser.parseString(venta.pedidoJson).asJsonObject["customerId"].asString).isEqualTo("c-lupita")
        assertThat(vm.ventaEnCeroGuardada.value).isEqualTo(venta) // de aquí sale el ticket
    }

    @Test
    fun `borrar el ultimo producto lo deja elegido, y el que sigue sale con el suyo`() {
        vm.selectCustomer(lupita)
        vm.addProduct(cafe())

        vm.removeItem(vm.cartState.value.items.single().id)
        vm.addProduct(cafe())

        assertThat(vm.selectedCustomer.value).isEqualTo(lupita)
        assertThat(vm.precios()).containsExactly(3500)
    }

    // ── Lo que viaja y lo que vuelve del disco ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `si la app muere a medio cobro vuelve como la vio Lupita, y es la misma venta`() = runTest {
        vm.dosCafes()
        vm.quitarAutomatico(vm.cartState.value.items.first().id)
        vm.selectCustomer(lupita)
        vm.addProduct(cafe())
        vm.quitarAutomatico(vm.cartState.value.items.last().id)
        vm.prepareForPayment()
        val vista = vm.cartState.value
        vm.viewModelScope.cancel()
        val deAntes = reglas
        reglas = emptyList() // el dueño ya las borró
        ahora = DESPUES.plusSeconds(3600)
        aparato.pasarPorElDisco()

        val reabierta = abrir()
        assertThat(reabierta.cartState.value.items).isEqualTo(vista.items)
        assertThat(reabierta.cartState.value.totalCents).isEqualTo(3500 + 3500 + 5000)
        reabierta.prepareForPayment()

        assertThat(mandados[1]).isEqualTo(mandados[0])
        assertThat(mandados[0].renglones().map { it["addedAt"]?.asString })
            .containsExactly(EN_HORA_FELIZ.toString(), DESPUES.toString(), DESPUES.toString()).inOrder()
        assertThat(mandados[0].renglones().map { it["removedAutoDiscounts"]?.toString() })
            .containsExactly("[\"HF\"]", null, "[\"V30\"]").inOrder()
        assertThat(mandados[0].renglones().map { it["autoDiscount"]?.toString() }).containsExactly(
            """{"firma":"firma-V30","addedAt":"$EN_HORA_FELIZ"}""", """{"firma":"firma-V30","addedAt":"$DESPUES"}""", null,
        ).inOrder()

        // Sigue siendo ella: lo que se agregue después también lleva el suyo, y al quitarla no le vuelve el que se le quitó a mano.
        reglas = deAntes
        reabierta.addProduct(cafe())
        assertThat(reabierta.precios().last()).isEqualTo(3500)
        reabierta.selectCustomer(null)
        assertThat(reabierta.precios()).containsExactly(5000, 5000, 5000, 5000)
    }

    @Test
    fun `sin internet y en Pagar despues se manda la hora guardada, no la de cuando sube`() = runTest {
        vm.selectCustomer(lupita)
        vm.dosCafes()
        vm.quitarAutomatico(vm.cartState.value.items.last().id)
        conexion.setInternetConnected(false)
        ahora = DESPUES.plusSeconds(3600)

        assertThat(vm.createPayLaterOrder().isSuccess).isTrue()

        val cuenta = aparato.cuentasPorSubir.value.single()
        val pedido = JsonParser.parseString(
            armarPedidoParaMobile(cuenta.carrito.aCarrito(), cuenta.llave, "staff-1", null, 0, emptyMap(), cuenta.carrito.cliente?.id, pagarDespues = true),
        ).asJsonObject
        assertThat(pedido["customerId"].asString).isEqualTo("c-lupita")
        assertThat(pedido.renglones().map { it["addedAt"]?.asString }).containsExactly(EN_HORA_FELIZ.toString(), DESPUES.toString()).inOrder()
        assertThat(pedido.renglones().map { it["autoDiscount"]?.toString() })
            .containsExactly("""{"firma":"firma-V30","addedAt":"$EN_HORA_FELIZ"}""", null).inOrder()
        assertThat(pedido.renglones().map { it["removedAutoDiscounts"]?.toString() }).containsExactly(null, "[\"V30\"]").inOrder()
    }

    private companion object {
        val BAJADA: Instant = Instant.parse("2026-12-29T00:00:00Z")
        val EN_HORA_FELIZ: Instant = Instant.parse("2026-12-29T00:58:00Z")
        val DESPUES: Instant = Instant.parse("2026-12-29T01:03:00Z")
    }
}
