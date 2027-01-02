package com.jaac.avoqado_tpv.features.checkout.presentation

import kotlinx.coroutines.awaitCancellation
import io.mockk.every
import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.core.data.local.dao.ProductDao
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.checkout.sinAutomaticos
import com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.repository.MosaicRepository
import com.jaac.avoqado_tpv.features.checkout.domain.repository.SavedCartsRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerRepository
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.PaymentStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductRepository
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest
import com.jaac.avoqado_tpv.features.referrals.domain.model.ValidationResult
import com.jaac.avoqado_tpv.features.referrals.domain.usecase.ValidateReferralUseCase
import com.jaac.avoqado_tpv.features.referrals.presentation.ReferralCaptureUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion

/**
 * «Cobrar» sin red, C2b: la regla de `prepareForPayment` (D3 del spec), el carrito en $0 sin abrir la pantalla de cobro, el carrito a
 * medias que vuelve al abrir Cobrar y el candado de «venta en preparación». El aparato (carrito en curso + filas) es
 * [VentaSinRedEnMemoria]: un ViewModel nuevo con el mismo objeto es el proceso que murió y se reabrió.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CheckoutVentaSinRedTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var productRepository: ProductRepository
    private lateinit var orderRepository: OrderRepository
    private lateinit var customerRepository: CustomerRepository
    private lateinit var discountRepository: com.jaac.avoqado_tpv.features.ordering.domain.DiscountRepository
    private lateinit var secureStorage: SecureStorage
    private lateinit var productDao: ProductDao
    private lateinit var productCategoryDao: ProductCategoryDao
    private lateinit var catalogoGuardado: CatalogoGuardado
    private lateinit var connectionStateManager: ConnectionStateManager
    private lateinit var impresora: ImpresoraDeVentaGuardada
    private lateinit var aparato: VentaSinRedEnMemoria
    private lateinit var permissions: PermissionsRepository
    private lateinit var paymentDao: PendingPaymentDao
    private lateinit var autorizacion: com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
    private val validarReferido = mockk<ValidateReferralUseCase>()
    private val guardadas = MutableStateFlow(0)
    private val problemas = MutableStateFlow(0)

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined

        productRepository = mockk(relaxed = true)
        orderRepository = mockk(relaxed = true)
        customerRepository = mockk(relaxed = true)
        discountRepository = mockk(relaxed = true)
        secureStorage = mockk(relaxed = true)
        productDao = mockk(relaxed = true)
        productCategoryDao = mockk(relaxed = true)
        catalogoGuardado = mockk()
        connectionStateManager = ConnectionStateManager() // arranca con red
        impresora = mockk(relaxed = true)
        aparato = VentaSinRedEnMemoria()
        permissions = mockk()
        every { permissions.ultimaListaGuardada() } returns setOf("orders:create")
        coEvery { permissions.hasPermission(any()) } returns true
        paymentDao = mockk(relaxed = true)
        autorizacion = mockk { coEvery { paraCortesia(any(), any(), any()) } returns com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion.NoHaceFalta }
        io.mockk.every { paymentDao.contarVentasGuardadas("venue-1") } returns guardadas
        io.mockk.every { paymentDao.contarConProblema("venue-1") } returns problemas
        io.mockk.every { paymentDao.contarVentasGuardadas("venue-2") } returns MutableStateFlow(7)
        io.mockk.every { paymentDao.contarConProblema("venue-2") } returns MutableStateFlow(2)
        guardadas.value = 0
        problemas.value = 0

        coEvery { secureStorage.getVenueId() } returns "venue-1"
        coEvery { secureStorage.getStaffId() } returns "staff-1"
        coEvery { secureStorage.getStaffName() } returns "María"
        coEvery { productDao.getAllProducts(any()) } returns emptyList()
        coEvery { productCategoryDao.getAllCategories(any()) } returns emptyList()
        coEvery { catalogoGuardado.refrescar(any()) } returns Result.success(emptyList())
        coEvery { productRepository.getCategories(any()) } returns Result.success(emptyList())
    }

    @After
    fun tearDown() {
        soltarMain()
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
    }

    private fun viewModel(): CheckoutViewModel {
        val savedCarts = mockk<SavedCartsRepository>(relaxed = true)
        coEvery { savedCarts.observeAll() } returns MutableStateFlow(emptyList())
        val mosaic = mockk<MosaicRepository>(relaxed = true)
        coEvery { mosaic.observe(any()) } returns MutableStateFlow(emptyList())

        return CheckoutViewModel(
            productRepository = productRepository,
            customerRepository = customerRepository,
            orderRepository = orderRepository,
            discountRepository = discountRepository,
            savedCartsRepository = savedCarts,
            mosaicRepository = mosaic,
            activeCartState = ActiveCartState(),
            secureStorage = secureStorage,
            validateReferralUseCase = validarReferido,
            productDao = productDao,
            productCategoryDao = productCategoryDao,
            catalogoGuardado = catalogoGuardado,
            connectionStateManager = connectionStateManager,
            ventaSinRed = aparato,
            impresoraDeVentaGuardada = impresora,
            pendingPaymentDao = paymentDao,
            autorizacionDeGerente = autorizacion,
            ponAutomaticos = sinAutomaticos(),
            permissionsRepository = permissions,
        )
    }

    private fun producto(id: String = "p-1", nombre: String = "Café", centavos: Int = 5000) = Product(
        id = id, name = nombre, sku = id, price = BigDecimal(centavos).divide(BigDecimal(100)), categoryId = "cat-1",
        categoryName = "Bebidas", description = null, emoji = "☕", imageUrl = null, available = true,
        catalogAt = "2026-10-20T15:00:00.000Z",
    )

    /** La orden como la contesta el SERVIDOR al crearla: lo que debe (`remainingBalance`) es su total. */
    private fun ordenDelServidor(total: BigDecimal, saldo: BigDecimal = total) = orden().copy(total = total, remainingBalance = saldo)

    private fun orden(id: String = "ord-1", numero: String = "T-001") = Order(
        id = id, orderNumber = numero, venueId = "venue-1", tableId = null, tableName = null, covers = 1, waiterId = "staff-1",
        waiterName = "María", status = OrderStatus.OPEN, kitchenStatus = KitchenStatus.PENDING, paymentStatus = PaymentStatus.PENDING,
        orderType = OrderType.TAKEOUT, items = emptyList(), subtotal = BigDecimal.ZERO, tax = BigDecimal.ZERO, total = BigDecimal.ZERO,
        notes = null, createdAt = java.time.Instant.now(), updatedAt = java.time.Instant.now(), version = 1,
    )

    private fun cliente(id: String = "c-1") = Customer(
        id = id, firstName = "Ana", lastName = "López", email = null, phone = "5551234567", loyaltyPoints = 0, totalVisits = 0,
        totalSpent = BigDecimal.ZERO, customerGroup = null,
    )

    private fun ventaDe(payload: PaymentNavigationPayload): VentaLocal {
        assertTrue("Se esperaba una venta local y salió $payload", payload is PaymentNavigationPayload.VentaLocal)
        return Gson().fromJson((payload as PaymentNavigationPayload.VentaLocal).ventaLocalJson, VentaLocal::class.java)
    }

    private fun pedido(venta: VentaLocal): JsonObject = JsonParser.parseString(venta.pedidoJson).asJsonObject

    /** Arranca la operación YA (hasta su primera espera) y deja seguir a la prueba con la operación en vuelo. */
    private fun <T> TestScope.arrancar(bloque: suspend () -> T) = async(start = CoroutineStart.UNDISPATCHED) { bloque() }

    private val error503 = ApiException.HttpError(503, "Error al crear orden: 503", "Error al crear orden: 503")
    private val error422 = ApiException.HttpError(422, "Producto archivado", "Producto archivado")

    // ─────────────────────────────────────────────────────────────────────
    // La regla de prepareForPayment
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `sin red con productos ⇒ VentaLocal con la llave del intento, guardada antes y sin llamar al servidor`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto(), quantity = 2)

        val payload = vm.prepareForPayment().getOrThrow()

        val venta = ventaDe(payload)
        assertEquals("100.0", payload.amountPesosString)
        assertEquals(10000, venta.totalCents)
        assertEquals("venue-1", venta.venueId)
        assertEquals("staff-1", venta.staffId)
        assertEquals("shift-1", venta.shiftId)
        // La llave del carrito durable es la de la venta y el externalId del pedido.
        assertEquals(venta.llave, aparato.carritos["venue-1"]?.llave)
        assertEquals(venta.llave, pedido(venta).get("externalId").asString)
        assertTrue(pedido(venta).get("isOfflineReplay").asBoolean)
        assertEquals("shift-1", pedido(venta).get("shiftIdDeLaVenta").asString)
        assertEquals(listOf("${venta.llave}:0"), venta.renglones.map { it.externalId })
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 con internet pero la franja de sin servidor ⇒ VentaLocal directa, sin esperar a crear la orden`() = runTest {
        // Encargo 97042c: antes esperaba ~25 s a que crear la orden venciera y luego caía a la venta local.
        connectionStateManager.setServerConnected(false)
        val vm = viewModel()
        vm.addProduct(producto(), quantity = 2)

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals(10000, venta.totalCents)
        assertEquals(venta.llave, aparato.carritos["venue-1"]?.llave)
        assertEquals(venta.llave, pedido(venta).get("externalId").asString)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `P1 con la franja de sin servidor y solo importes ⇒ Fast como hoy, sin crear orden`() = runTest {
        // Codex r1 #5/#6: sólo importes no lleva orden; su cobro rápido no espera al servidor y conserva la tarjeta y el referido.
        connectionStateManager.setServerConnected(false)
        val vm = viewModel()
        vm.addCustomAmount("Importe", 8000)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Se esperaba Fast y salió $payload", payload is PaymentNavigationPayload.Fast)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `createOrder falla con 503 ⇒ VentaLocal con la MISMA llave que el intento, guardada ANTES del POST`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        var llaveGuardadaAlLlamar: String? = null
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers {
            llaveGuardadaAlLlamar = aparato.carritos["venue-1"]?.llave
            Result.failure(error503)
        }
        val vm = viewModel()
        vm.addProduct(producto())

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        val externalId = enviados.single().externalId
        assertNotNull(externalId)
        assertEquals(externalId, llaveGuardadaAlLlamar) // el carrito durable ya estaba escrito cuando salió el POST
        assertEquals(externalId, venta.llave)
        assertEquals(externalId, pedido(venta).get("externalId").asString)
        vm.viewModelScope.cancel()
    }

    // hz:0dc01bdd:D3 · Se perdió la respuesta: lo guardado para subir después dice lo mismo que lo que quizá ya se creó.
    @Test
    fun `con el socket cortado, la venta local lleva la misma llave y el mismo tipo elegido`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.failure(ApiException.NetworkError(java.net.SocketTimeoutException("timeout")))
        val vm = viewModel()
        vm.addProduct(producto())
        vm.setOrderType(OrderType.TAKEOUT)

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals(OrderType.TAKEOUT, enviados.single().orderType)
        assertEquals("TAKEOUT", pedido(venta).get("orderType").asString)
        assertEquals(enviados.single().externalId, venta.llave)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `si la app muere a medias, la venta vuelve con su tipo y con la misma llave`() = runTest {
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.failure(error422)
        val antes = viewModel()
        antes.addProduct(producto())
        antes.setOrderType(OrderType.PICKUP)
        antes.prepareForPayment()
        val llave = aparato.carritos["venue-1"]?.llave
        antes.viewModelScope.cancel()

        val vm = viewModel() // el proceso que se reabrió
        assertEquals(OrderType.PICKUP, vm.cartState.value.orderType)
        vm.setOrderType(OrderType.TAKEOUT)
        vm.prepareForPayment()

        assertNotNull(llave)
        assertEquals(llave, aparato.carritos["venue-1"]?.llave)
        vm.viewModelScope.cancel()
    }

    // Codex terminal r1 #1 y r2 #1: con otro tipo nacía otra llave, y la que quizá ya se creó se quedaba de más (en $0, con su
    // inventario restado). El tipo no hace otra venta: el SERVIDOR devuelve la que ya existía, con el tipo corregido.
    @Test
    fun `si se perdio la respuesta y se cambia el tipo, el reintento es la misma venta`() = runTest {
        val sinRespuesta = ApiException.NetworkError(java.net.SocketTimeoutException("timeout"))
        for (fallo in listOf(sinRespuesta, ApiException.HttpError(500, "x", "x"), IllegalStateException("cuerpo ilegible"), error422)) {
            val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
            coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(fallo)
            val vm = viewModel()
            vm.addProduct(producto())
            vm.setOrderType(OrderType.PICKUP)
            vm.prepareForPayment()
            vm.setOrderType(OrderType.DELIVERY)
            vm.prepareForPayment()

            assertEquals("$fallo", listOf(OrderType.PICKUP, OrderType.DELIVERY), enviados.map { it.orderType })
            assertEquals("$fallo", 1, enviados.map { it.externalId }.distinct().size)
            vm.clearCart()
            vm.viewModelScope.cancel()
        }
    }

    // Codex terminal r3 #1 y r2 #2: con la misma llave, la cortesía del cliente que sigue se confundía con la del que se fue (el SERVIDOR
    // devolvía la primera), y al reabrir «Cobrar» regresaba la venta que la cajera ya había quitado. r4 #1 y #3: y su descuento pasaba
    // a la que sigue, así que volver a agregar el producto repetía la misma cortesía con otra llave.
    @Test
    fun `quitar el ultimo renglon termina esa venta - la que sigue es otra, y lo guardado se borra`() = runTest {
        for (quitar in listOf<CheckoutViewModel.(String) -> Unit>({ decrementQuantity(it) }, { removeItem(it) })) {
            val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
            coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(ApiException.HttpError(500, "x", "x"))
            val vm = viewModel()
            vm.addProduct(producto())
            vm.applyManualOrderDiscount(1000, "Cliente frecuente")
            vm.setOrderNote("sin cebolla")
            vm.prepareForPayment()
            assertNotNull(aparato.carritos["venue-1"])

            vm.quitar(vm.cartState.value.items.single().id)
            assertNull("no regresa al reabrir", aparato.carritos["venue-1"])
            assertEquals("como «Limpiar carrito»", CartState(), vm.cartState.value)
            vm.addProduct(producto())
            vm.prepareForPayment()

            assertEquals(2, enviados.map { it.externalId }.distinct().size)
            vm.clearCart()
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `sin internet, cambiar el tipo conserva la llave y se guarda el ultimo`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.setOrderType(OrderType.PICKUP)
        val primera = ventaDe(vm.prepareForPayment().getOrThrow())
        vm.setOrderType(OrderType.TAKEOUT)
        val segunda = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals(primera.llave, segunda.llave)
        assertEquals("TAKEOUT", pedido(segunda).get("orderType").asString)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `mientras la venta se prepara, el tipo no cambia`() = runTest {
        val respuesta = CompletableDeferred<Result<Order>>()
        coEvery { orderRepository.createOrderWithItems(any(), any()) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.addProduct(producto())
        vm.setOrderType(OrderType.TAKEOUT)
        val cobro = arrancar { vm.prepareForPayment() }

        vm.setOrderType(OrderType.DINE_IN)

        assertEquals(OrderType.TAKEOUT, vm.cartState.value.orderType)
        respuesta.complete(Result.success(ordenDelServidor(BigDecimal("50.00"))))
        cobro.await()
        vm.viewModelScope.cancel()
    }

    @Test
    fun `createOrder con el socket cortado ⇒ VentaLocal con la misma llave`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.failure(ApiException.NetworkError(java.net.SocketTimeoutException("timeout")))
        val vm = viewModel()
        vm.addProduct(producto())

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals(enviados.single().externalId, venta.llave)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `createOrder falla con 422 ⇒ error como hoy, sin venta local`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(error422)
        val vm = viewModel()
        vm.addProduct(producto())

        val resultado = vm.prepareForPayment()

        assertTrue(resultado.isFailure)
        assertEquals(error422, resultado.exceptionOrNull())
        assertEquals(1, vm.cartState.value.items.size)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test
    fun `con red todo como hoy - Order con su orden y el carrito durable se borra al crearla`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        var llaveGuardadaAlLlamar: String? = null
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers {
            llaveGuardadaAlLlamar = aparato.carritos["venue-1"]?.llave
            Result.success(orden())
        }
        val vm = viewModel()
        vm.addProduct(producto())

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue(payload is PaymentNavigationPayload.Order)
        assertEquals("ord-1", (payload as PaymentNavigationPayload.Order).orderId)
        assertEquals(enviados.single().externalId, llaveGuardadaAlLlamar)
        assertNull("La venta en línea terminó: no queda carrito a medias", aparato.carritos["venue-1"])
        vm.viewModelScope.cancel()
    }

    private fun ordenConAbono(total: String, falta: String) = orden().copy(
        total = BigDecimal(total), remainingBalance = BigDecimal(falta), paidAmount = BigDecimal(total) - BigDecimal(falta),
    )

    /**
     * Como el SERVIDOR: la misma llave devuelve la venta de antes (con lo que otro aparato le haya cobrado, [faltas] en orden), y una
     * llave nueva crea OTRA venta completa. Con un doble que contestaba siempre lo mismo, la segunda venta no se veía (N86, 2-ene).
     */
    private fun servidorConAbonos(total: String, vararg faltas: String): MutableList<String> {
        val llaves = mutableListOf<String>()
        val pedido = slot<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(pedido)) } answers {
            llaves += pedido.captured.externalId!!
            Result.success(
                if (llaves.last() == llaves.first()) ordenConAbono(total, faltas[minOf(llaves.size, faltas.size) - 1])
                else orden(id = "ord-OTRA").copy(total = BigDecimal(total), remainingBalance = BigDecimal(total)),
            )
        }
        return llaves
    }

    @Test
    fun `na9d2cff la venta ya tenia un abono ⇒ primero lo dice, y el segundo toque cobra solo lo que falta de ESA venta`() = runTest {
        val llaves = servidorConAbonos("135.00", "85.00")
        val vm = viewModel()
        vm.addProduct(producto(centavos = 13500))

        val primero = vm.prepareForPayment()
        assertEquals("Esta venta ya tiene un abono: faltan $85.00. Toca Cobrar otra vez para cobrar sólo eso.", primero.exceptionOrNull()?.message)
        assertEquals("el carrito se queda", 1, vm.cartState.value.items.size)
        assertNotNull("y su llave también", aparato.carritos["venue-1"])

        val segundo = vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.Order
        assertEquals("ord-1", segundo.orderId)
        assertEquals(0, BigDecimal("85.00").compareTo(BigDecimal(segundo.amountPesosString)))
        assertEquals("una sola llave: no nace otra venta", 1, llaves.toSet().size)

        // Regresa de «Propina» sin cobrar y vuelve a tocar: sigue siendo la misma venta y el mismo saldo.
        val tercero = vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.Order
        assertEquals("ord-1", tercero.orderId)
        assertEquals(1, llaves.toSet().size)
        vm.viewModelScope.cancel()
    }

    /** Auditoría r1, raro 1: ya se le dijo «faltan $85»; si la red vuelve a fallar no se le cobran $135 como venta local. */
    @Test
    fun `na9d2cff con el abono ya avisado, sin respuesta o sin red no sigue como venta local por el total`() = runTest {
        servidorConAbonos("135.00", "85.00")
        val vm = viewModel()
        vm.addProduct(producto(centavos = 13500))
        vm.prepareForPayment()

        connectionStateManager.setServerConnected(false)
        assertEquals(TEXTO_CON_DINERO_SIN_RED, vm.prepareForPayment().exceptionOrNull()?.message)
        connectionStateManager.setServerConnected(true)
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.failure(ApiException.NetworkError(java.io.IOException("timeout")))
        assertEquals(TEXTO_CON_DINERO_SIN_RED, vm.prepareForPayment().exceptionOrNull()?.message)

        // Vuelve la red: la misma venta, sólo lo que falta. Y otro carrito sin red sí sigue como venta local.
        servidorConAbonos("135.00", "85.00")
        assertEquals("ord-1", (vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.Order).orderId)
        vm.clearCart()
        vm.addProduct(producto(centavos = 13500))
        connectionStateManager.setServerConnected(false)
        assertEquals(13500, ventaDe(vm.prepareForPayment().getOrThrow()).totalCents)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `na9d2cff si el abono cambia entre los dos toques lo vuelve a decir`() = runTest {
        servidorConAbonos("135.00", "85.00", "35.00")
        val vm = viewModel()
        vm.addProduct(producto(centavos = 13500))

        vm.prepareForPayment()
        assertTrue(vm.prepareForPayment().exceptionOrNull()?.message.orEmpty().contains("faltan $35.00"))
        vm.viewModelScope.cancel()
    }

    @Test
    fun `na9d2cff la venta ya se pago completa en otro aparato ⇒ no se vuelve a cobrar, y al vaciar empieza otra`() = runTest {
        val llaves = servidorConAbonos("135.00", "0.00")
        val vm = viewModel()
        vm.addProduct(producto(centavos = 13500))

        repeat(3) {
            assertEquals("Esta venta ya se cobró. Vacía el carrito para empezar otra.", vm.prepareForPayment().exceptionOrNull()?.message)
        }
        assertEquals(1, llaves.toSet().size)

        vm.clearCart()
        vm.addProduct(producto(centavos = 13500))
        assertEquals("ord-OTRA", (vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.Order).orderId)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `guardar el carrito en el aparato falla ⇒ no sale a la red y se ve un error claro`() = runTest {
        aparato.guardarCarritoFalla = true
        val vm = viewModel()
        vm.addProduct(producto())

        val resultado = vm.prepareForPayment()

        assertTrue(resultado.isFailure)
        assertEquals("No se pudo guardar la venta en la terminal. Intenta de nuevo.", resultado.exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        assertEquals(1, vm.cartState.value.items.size)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `sin red sólo importes mayores a $0 ⇒ VentaLocal con líneas libres`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addCustomAmount("Otro importe", 2500)

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals(2500, venta.totalCents)
        val linea = pedido(venta).getAsJsonArray("items").single().asJsonObject
        assertFalse(linea.has("productId"))
        assertEquals("Otro importe", linea.get("name").asString)
        assertEquals(2500, linea.get("unitPrice").asInt)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `con red sólo importes ⇒ Fast como hoy y no deja un carrito a medias viejo`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(ApiException.HttpError(500, "x", "x"))
        val vm = viewModel()
        // Un intento anterior con productos dejó su carrito durable; el cajero quitó los productos y cobra sólo importes.
        vm.addProduct(producto())
        vm.addCustomAmount("Servicio", 15000)
        vm.prepareForPayment()
        assertNotNull(aparato.carritos["venue-1"])
        vm.removeItem(vm.cartState.value.items.first { it.name != "Servicio" }.id)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue(payload is PaymentNavigationPayload.Fast)
        assertEquals("150.0", payload.amountPesosString)
        assertNull(aparato.carritos["venue-1"])
        vm.viewModelScope.cancel()
    }

    @Test
    fun `sólo importes en $0 con red ⇒ venta local en $0 guardada, nunca Fast de $0`() = runTest {
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5000)
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "Cliente frecuente")
        assertEquals(0, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Salió $payload", payload is PaymentNavigationPayload.VentaEnCeroGuardada)
        val fila = aparato.filas.single()
        assertEquals(0, fila.totalCents)
        assertEquals(fila, (payload as PaymentNavigationPayload.VentaEnCeroGuardada).venta)
        assertTrue(pedido(fila).getAsJsonArray("items").single().asJsonObject.get("isCortesia").asBoolean)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `sin red carrito en $0 ⇒ fila guardada sin navegar al cobro y el diálogo ofrece imprimir`() = runTest {
        connectionStateManager.setInternetConnected(false)
        coEvery { impresora.imprimir(any()) } coAnswers { Result.success(Unit) }
        val vm = viewModel()
        vm.addProduct(producto(id = "p-galleta", nombre = "Galleta", centavos = 3000))
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "Cortesía de la casa")

        val payload = vm.prepareForPayment().getOrThrow()

        // No es un destino de la pantalla de cobro: la pantalla de Cobrar muestra «Venta en $0 guardada».
        assertTrue("Salió $payload", payload is PaymentNavigationPayload.VentaEnCeroGuardada)
        val venta = (payload as PaymentNavigationPayload.VentaEnCeroGuardada).venta
        assertEquals(listOf(venta), aparato.filas)
        assertEquals("Galleta", venta.renglones.single().nombre)
        assertEquals(3000, venta.renglones.single().brutoCents)
        assertNull("La fila ya quedó: no queda carrito a medias", aparato.carritos["venue-1"])
        assertTrue("La venta ya terminó: sólo su comprobante queda disponible", vm.cartState.value.isEmpty)

        // «Imprimir ticket» usa el impresor con la venta guardada; mostrar el diálogo marca la venta como vista.
        assertTrue(vm.imprimirVentaGuardada(venta).isSuccess)
        coVerify(exactly = 1) { impresora.imprimir(venta) }
        vm.ventaGuardadaVista(venta.llave)
        assertEquals(listOf(venta.llave), aparato.vistas)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `cortesía completa con red y servidor que no contesta ⇒ $0 local con la misma llave del intento`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error503)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "Cortesía")

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Salió $payload", payload is PaymentNavigationPayload.VentaEnCeroGuardada)
        assertEquals(enviados.single().externalId, aparato.filas.single().llave)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `el cliente seleccionado antes de perder red viaja en el pedido de la venta local`() = runTest {
        val vm = viewModel()
        vm.selectCustomer(cliente("c-7"))
        connectionStateManager.setInternetConnected(false)
        vm.addProduct(producto())

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals("c-7", pedido(venta).get("customerId").asString)
        assertEquals("c-7", aparato.carritos["venue-1"]?.cliente?.id)
        vm.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // El carrito a medias al abrir Cobrar
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `recuperar tarda ⇒ no acepta otro carrito ni sustituye la llave guardada`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto(), quantity = 3)
        val original = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        val lectura = CompletableDeferred<Unit>()
        aparato.antesDeLeerCarrito = { lectura.await() }
        val despues = viewModel()
        try {
            despues.addCustomAmount("Toque antes de recuperar", 1000)
            assertTrue("La recuperación debe terminar antes de aceptar entradas", despues.cartState.value.isEmpty)
            assertTrue(despues.prepareForPayment().isFailure)
            assertEquals(original.llave, aparato.carritos["venue-1"]?.llave)

            lectura.complete(Unit)
            assertEquals(3, despues.cartState.value.items.single().quantity)
            assertEquals("Recuperamos la venta que estaba a medias", despues.aviso.value)
            val recuperada = ventaDe(despues.prepareForPayment().getOrThrow())
            assertEquals(original.llave, recuperada.llave)
        } finally {
            lectura.complete(Unit)
            despues.viewModelScope.cancel()
        }
    }

    @Test
    fun `venta en cero guardada ⇒ perder la pantalla no permite registrar el mismo carrito otra vez`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        try {
            vm.addProduct(producto())
            vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "Cliente frecuente")
            val original = vm.prepareForPayment().getOrThrow() as PaymentNavigationPayload.VentaEnCeroGuardada

            // El ViewModel sigue vivo al recrear la Activity, pero se perdió el remember del diálogo.
            val repetida = vm.prepareForPayment()

            assertTrue("El carrito que ya terminó no se vuelve a cobrar", repetida.isFailure)
            assertEquals(1, aparato.filas.size)
            assertEquals(original.venta.llave, aparato.filas.single().llave)
            // La pantalla nueva se suscribe al mismo ViewModel y recibe el comprobante que la anterior dejó.
            assertEquals(original.venta, vm.ventaEnCeroGuardada.first())
            vm.imprimirVentaGuardada(original.venta)
            coVerify(exactly = 1) { impresora.imprimir(original.venta) }
            vm.cerrarVentaEnCero()
            assertNull(vm.ventaEnCeroGuardada.value)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `muere tras guardar y antes de la respuesta ⇒ al reabrir el carrito vuelve con la MISMA llave`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        val nuncaContesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers { nuncaContesta.await() }
        val antes = viewModel()
        antes.selectCustomer(cliente("c-1"))
        antes.addProduct(producto(), quantity = 3)
        val enVuelo = arrancar { antes.prepareForPayment() }
        val llaveDelIntento = enviados.single().externalId
        // El sistema mata el proceso: la petición y el ViewModel desaparecen sin respuesta.
        enVuelo.cancelAndJoin()
        antes.viewModelScope.cancel()

        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden(id = "ord-recuperada"))
        val despues = viewModel()

        assertEquals(3, despues.cartState.value.items.single().quantity)
        assertEquals("c-1", despues.selectedCustomer.value?.id)
        assertEquals("Recuperamos la venta que estaba a medias", despues.aviso.value)
        val payload = despues.prepareForPayment().getOrThrow()
        assertEquals("ord-recuperada", (payload as PaymentNavigationPayload.Order).orderId)
        assertEquals("El reintento debe encontrar la misma orden por externalId", llaveDelIntento, enviados.last().externalId)
        despues.viewModelScope.cancel()
    }

    @Test
    fun `con fila de pago ya insertada ⇒ no restaura y borra el carrito a medias`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto())
        val venta = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        aparato.llavesConFila += venta.llave // la pantalla de cobro insertó la fila (C3)

        val despues = viewModel()

        assertTrue(despues.cartState.value.isEmpty)
        assertNull(despues.aviso.value)
        assertNull(aparato.carritos["venue-1"])
        despues.viewModelScope.cancel()
    }

    @Test
    fun `vaciar el carrito borra el carrito a medias`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.prepareForPayment().getOrThrow()
        assertNotNull(aparato.carritos["venue-1"])

        vm.clearCart()

        assertNull(aparato.carritos["venue-1"])
        vm.viewModelScope.cancel()
    }

    @Test
    fun `el carrito restaurado queda a nombre de quien tiene la sesión ahora`() = runTest {
        // Lo empezó «staff-viejo»; lo termina quien tiene la sesión (precedente del founder del 20-oct: de quien lo termina).
        aparato.carritos["venue-1"] = VentaSinRedEnMemoria.Guardado(
            "llave-a-medias",
            CartState(selectedStaffId = "staff-viejo", selectedStaffName = "Pedro").let { c ->
                c.copy(items = listOf(com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem(
                    type = com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType.ProductItem("p-1"),
                    name = "Café", unitPriceCents = 5000,
                )))
            },
            null,
            System.currentTimeMillis(),
        )
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())

        val vm = viewModel()
        assertEquals("staff-1", vm.cartState.value.selectedStaffId)
        assertEquals("María", vm.cartState.value.selectedStaffName)
        vm.prepareForPayment().getOrThrow()

        assertEquals("llave-a-medias", enviados.single().externalId)
        assertEquals("staff-1", enviados.single().staffId)
        vm.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Candado de «venta en preparación»
    // ─────────────────────────────────────────────────────────────────────

    private fun intentarMutarTodo(vm: CheckoutViewModel, otro: Product) {
        val id = vm.cartState.value.items.first().id
        vm.addProduct(otro)
        vm.addCustomAmount("Otro importe", 1000)
        vm.incrementQuantity(id)
        vm.decrementQuantity(id)
        vm.removeItem(id)
        vm.setItemNote(id, "nota nueva")
        vm.setOrderNote("nota de la cuenta")
        vm.applyManualOrderDiscount(500, "descuento")
        vm.clearManualOrderDiscount()
        vm.applyOrderDiscount(null)
        vm.applyCortesiaToItem(id, "cortesía")
        vm.clearCart()
    }

    @Test
    fun `agregar mientras corre Pagar después ⇒ rechazado y nada se pierde`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        val respuesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.selectCustomer(cliente())
        vm.addProduct(producto())
        val antes = vm.cartState.value

        val enVuelo = arrancar { vm.createPayLaterOrder() }
        assertTrue(vm.ventaEnPreparacion.value)
        intentarMutarTodo(vm, producto(id = "p-2", nombre = "Pan"))
        vm.selectCustomer(null)
        assertEquals("Nada cambia mientras se prepara la venta", antes, vm.cartState.value)
        assertEquals("c-1", vm.selectedCustomer.value?.id)

        respuesta.complete(Result.success(orden()))
        assertTrue(enVuelo.await().isSuccess)
        assertFalse(vm.ventaEnPreparacion.value)
        // Se vacía exactamente lo que viajó: no tira nada que no se guardó.
        assertEquals(listOf("p-1"), enviados.single().items.map { it.productId })
        assertTrue(vm.cartState.value.isEmpty)
        assertNull(vm.selectedCustomer.value)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `agregar mientras corre prepareForPayment ⇒ rechazado`() = runTest {
        val respuesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.addProduct(producto())
        val antes = vm.cartState.value

        val enVuelo = arrancar { vm.prepareForPayment() }
        assertTrue(vm.ventaEnPreparacion.value)
        intentarMutarTodo(vm, producto(id = "p-2", nombre = "Pan"))
        assertNull("Un atajo tampoco entra (ni abre la hoja de extras)", vm.addShortcutToCart(
            com.jaac.avoqado_tpv.features.checkout.domain.model.MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-1", position = 0, label = "Café"),
        ))
        assertEquals(antes, vm.cartState.value)
        // Un segundo «Cobrar» encima no manda otra orden.
        assertTrue(vm.prepareForPayment().isFailure)

        respuesta.complete(Result.success(orden()))
        assertTrue(enVuelo.await().getOrThrow() is PaymentNavigationPayload.Order)
        coVerify(exactly = 1) { orderRepository.createOrderWithItems(any(), any()) }
        assertFalse(vm.ventaEnPreparacion.value)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `cortesía de total 0 esperando al servidor - agregar otro producto ⇒ rechazado, y al llegar CompletedFreeCart no se borra nada que no viajó`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        val respuesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.addProduct(producto(id = "p-galleta", nombre = "Galleta", centavos = 3000))
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "Cortesía")

        val enVuelo = arrancar { vm.prepareForPayment() }
        vm.addProduct(producto(id = "p-2", nombre = "Pan"))
        assertEquals(1, vm.cartState.value.items.size)

        respuesta.complete(Result.success(orden(id = "ord-cero", numero = "T-0")))
        val payload = enVuelo.await().getOrThrow()
        assertTrue(payload is PaymentNavigationPayload.CompletedFreeCart)
        assertEquals(enviados.single().items.map { it.productId }, vm.cartState.value.items.map { (it.type as com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType.ProductItem).productId })
        vm.clearCart() // lo que hace la pantalla al llegar CompletedFreeCart
        assertTrue(vm.cartState.value.isEmpty)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `el candado se suelta cuando la orden falla, con 4xx o sin red`() = runTest {
        val respuesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.addProduct(producto())

        val enVuelo = arrancar { vm.prepareForPayment() }
        assertTrue(vm.ventaEnPreparacion.value)
        respuesta.complete(Result.failure(error422))
        assertTrue(enVuelo.await().isFailure)
        assertFalse(vm.ventaEnPreparacion.value)
        vm.addProduct(producto(id = "p-2", nombre = "Pan"))
        assertEquals(2, vm.cartState.value.items.size)

        // Y con la red caída (va a venta local) también se suelta.
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.failure(ApiException.NetworkError(java.io.IOException("sin salida")))
        assertTrue(vm.prepareForPayment().getOrThrow() is PaymentNavigationPayload.VentaLocal)
        assertFalse(vm.ventaEnPreparacion.value)
        vm.addCustomAmount("Otro importe", 1000)
        assertEquals(3, vm.cartState.value.items.size)

        // Y si la pantalla se va (la corrutina se cancela) a media orden.
        val otraRespuesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } coAnswers { otraRespuesta.await() }
        val cancelada = arrancar { vm.prepareForPayment() }
        assertTrue(vm.ventaEnPreparacion.value)
        cancelada.cancelAndJoin()
        assertFalse(vm.ventaEnPreparacion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `sin permiso propio la cortesia se marca igual, el PIN se pide al cobrar`() = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns false
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        val antes = vm.cartState.value

        vm.applyCortesiaToItem(antes.items.single().id, "Cliente frecuente")

        assertTrue(vm.cartState.value.items.single().isCortesia)
    }

    @Test fun `4d sin discounts apply y sin red el descuento no se pone y dice que el PIN necesita conexion`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        val antes = vm.cartState.value

        vm.applyManualOrderDiscount(1000, "Rebaja autorizada en otro turno")

        assertEquals(antes, vm.cartState.value)
        assertEquals(0, vm.cartState.value.manualDiscountCents)
        assertEquals(TEXTO_DESCUENTO_SIN_RED, vm.aviso.value)
    }

    // ── Permisos como Square 4d (hz:a3cf9914:D28): el descuento a mano sin «Aplicar descuentos» lo autoriza un gerente al cobrar ──

    private fun pinDelDescuento(resultado: Autorizacion, llaves: MutableList<String>? = null) {
        coEvery { autorizacion.paraPermiso("venue-1", "discounts:apply", "discounts:apply", any(), any(), any()) } coAnswers {
            llaves?.add(arg<String?>(4).orEmpty())
            resultado
        }
    }

    @Test fun `4d con red el descuento sin permiso se pone y al cobrar pide el PIN atado a la llave y al importe`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val llaves = mutableListOf<String>()
        pinDelDescuento(Autorizacion.ConPin("tok-d"), llaves)
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.success(ordenDelServidor(BigDecimal("40.00")))
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(1000, "Cliente frecuente")
        assertEquals(1000, vm.cartState.value.manualDiscountCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Salió $payload", payload is PaymentNavigationPayload.Order)
        val enviado = enviados.single()
        assertEquals("tok-d", enviado.autorizacionDelDescuento)
        assertEquals(listOf("descuento-venta:manual:${enviado.externalId}:m1000"), llaves)
        vm.viewModelScope.cancel()
    }

    @Test fun `4d solo importes con descuento sin permiso crea primero la venta autorizada y no va como cobro rapido`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        pinDelDescuento(Autorizacion.ConPin("tok-d"))
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.success(ordenDelServidor(BigDecimal("70.00")))
        val vm = viewModel()
        vm.addCustomAmount("Importe", 8000)
        vm.applyManualOrderDiscount(1000, null)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Salió $payload", payload is PaymentNavigationPayload.Order)
        assertEquals("tok-d", enviados.single().autorizacionDelDescuento)
        vm.viewModelScope.cancel()
    }

    @Test fun `4d con permiso propio el descuento no pide PIN y viaja como siempre`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.success(ordenDelServidor(BigDecimal("40.00")))
        pinDelDescuento(Autorizacion.NoHaceFalta)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(1000, null)

        vm.prepareForPayment().getOrThrow()

        assertNull(enviados.single().autorizacionDelDescuento)
        vm.viewModelScope.cancel()
    }

    @Test fun `4d el gerente cancela el PIN y no se crea la venta, el descuento sigue en el carrito`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        pinDelDescuento(Autorizacion.Cancelada)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(1000, null)

        val resultado = vm.prepareForPayment()

        assertEquals("Descuento sin autorizar", resultado.exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        assertEquals(1000, vm.cartState.value.manualDiscountCents)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `4d respuesta perdida con el PIN no se encola y otro Cobrar usa el mismo PIN y la misma llave`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val llaves = mutableListOf<String>()
        pinDelDescuento(Autorizacion.ConPin("tok-d"), llaves)
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        var vez = 0
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers {
            if (vez++ == 0) Result.failure(error503) else Result.success(ordenDelServidor(BigDecimal("40.00")))
        }
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(1000, null)

        val primero = vm.prepareForPayment()
        assertEquals("No pudimos confirmar la venta. Toca Cobrar otra vez", primero.exceptionOrNull()?.message)
        assertTrue("Con el PIN no se guarda como venta local", aparato.filas.isEmpty())

        val segundo = vm.prepareForPayment().getOrThrow()

        assertTrue("Salió $segundo", segundo is PaymentNavigationPayload.Order)
        assertEquals("El gerente no vuelve a poner su PIN", 1, llaves.size)
        assertEquals(enviados[0].externalId, enviados[1].externalId)
        assertEquals(listOf("tok-d", "tok-d"), enviados.map { it.autorizacionDelDescuento })
        vm.viewModelScope.cancel()
    }

    @Test fun `4d el servidor rechaza el PIN guardado - dice su motivo y el siguiente Cobrar pide otro PIN`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val llaves = mutableListOf<String>()
        pinDelDescuento(Autorizacion.ConPin("tok-d"), llaves)
        val motivo = "El gerente que autorizó este descuento ya no está activo en el negocio."
        var vez = 0
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } coAnswers {
            when (vez++) {
                0 -> Result.failure(error503)
                1 -> Result.failure(com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException(null, false, motivo))
                else -> Result.success(ordenDelServidor(BigDecimal("40.00")))
            }
        }
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(1000, null)

        vm.prepareForPayment() // respuesta perdida: el PIN queda guardado para esta llave
        assertEquals(motivo, vm.prepareForPayment().exceptionOrNull()?.message)
        assertEquals("El PIN guardado no se vuelve a pedir en el reintento", 1, llaves.size)

        assertTrue(vm.prepareForPayment().getOrThrow() is PaymentNavigationPayload.Order)
        assertEquals("Tras el rechazo, el gerente pone su PIN otra vez", 2, llaves.size)
        vm.viewModelScope.cancel()
    }

    @Test fun `D3 pagar despues con PIN y respuesta perdida, no se manda otra vez, se pregunta si existe`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val llaves = mutableListOf<String>()
        pinDelDescuento(Autorizacion.ConPin("tok-d"), llaves)
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        val guardadaAlLlamar = mutableListOf<String?>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados), any()) } coAnswers {
            guardadaAlLlamar += aparato.cuentasPorSubir.value.singleOrNull()?.llave
            Result.failure(error503)
        }
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        vm.applyManualOrderDiscount(1000, null)

        assertTrue(vm.createPayLaterOrder().isSuccess)

        assertEquals(listOf(enviados.single().externalId), guardadaAlLlamar)
        assertEquals("tok-d", enviados.single().autorizacionDelDescuento)
        assertEquals("El gerente pone su PIN una sola vez", 1, llaves.size)
        assertFalse("con PIN no sube sola", aparato.cuentasPorSubir.value.single().subeSola)
        assertEquals("No sabemos si la cuenta de Ana López se guardó. La terminal lo revisa sola: mírala en «Cuentas por cobrar».", vm.aviso.value)
        assertTrue(vm.cartState.value.isEmpty)
        vm.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // hz:ec8ddb18:D3 (DINERO) — «Pagar después» sin respuesta: una sola cuenta aunque la cajera siga vendiendo
    // ─────────────────────────────────────────────────────────────────────

    private val sinRespuesta = ApiException.NetworkError(java.io.IOException("timeout"))

    @Test fun `D3 P1 se pierde la respuesta y la cajera sigue con otra venta, la primera se queda en la terminal con su llave`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        val alMandar = mutableListOf<Triple<Boolean, Boolean, Boolean>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } coAnswers {
            val llave = enviados.last().externalId!!
            alMandar += Triple(aparato.cuentasPorSubir.value.any { it.llave == llave }, "venue-1" in aparato.carritos, llave in aparato.reservadas)
            Result.failure(sinRespuesta)
        }
        PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())

        assertTrue(vm.createPayLaterOrder().isSuccess)

        assertEquals("guardada como cuenta, ya no como carrito, y apartada, ANTES de salir a la red", listOf(Triple(true, false, true)), alMandar)
        val cuenta = aparato.cuentasPorSubir.value.single()
        assertEquals(enviados.single().externalId, cuenta.llave)
        assertEquals(5000, cuenta.totalCents)
        assertEquals("c-1", cuenta.carrito.cliente?.id)
        assertEquals("staff-1", cuenta.carrito.selectedStaffId)
        assertTrue(cuenta.subeSola)
        assertTrue("la terminal la puede subir ya", aparato.reservadas.isEmpty())
        assertTrue("al contestar el servidor se pide otra pasada", PaymentSyncScheduler.tomarSubidaSinRespuesta())
        assertTrue(vm.cartState.value.isEmpty)
        assertNull(vm.selectedCustomer.value)
        assertEquals("La cuenta de Ana López quedó guardada en la terminal. Se sube sola al volver la conexión.", vm.aviso.value)

        // Lo que antes hacía la segunda deuda: la clienta agrega algo y se cobra.
        vm.addProduct(producto(id = "p-2", nombre = "Pan"))
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(ordenDelServidor(BigDecimal("50.00")))
        vm.prepareForPayment().getOrThrow()
        assertEquals(listOf("p-2"), enviados.last().items.map { it.productId })
        assertFalse(enviados.last().externalId == cuenta.llave)
        assertEquals(listOf(cuenta.llave), aparato.cuentasPorSubir.value.map { it.llave })
        vm.viewModelScope.cancel()
    }

    @Test fun `D3 P1 cualquier cosa que no sea un no del servidor deja la cuenta en la terminal`() = runTest {
        val sinSaber = listOf(sinRespuesta, error503, ApiException.HttpError(500, "x", "x"), ApiException.HttpError(408, "x", "x"),
            ApiException.HttpError(429, "x", "x"), IllegalStateException("cuerpo ilegible"),
            // Codex código r1 #2: el envío pudo repetirse solo tras perderse la respuesta; sólo un «no» comprobado regresa la venta.
            ApiException.HttpError(401, "x", "x"), ApiException.HttpError(409, "x", "x"), ApiException.HttpError(426, "x", "x"))
        for (fallo in sinSaber) {
            aparato = VentaSinRedEnMemoria()
            coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(fallo)
            val vm = viewModel()
            vm.addProduct(producto())
            vm.selectCustomer(cliente())
            assertTrue("$fallo", vm.createPayLaterOrder().isSuccess)
            assertEquals("$fallo", 1, aparato.cuentasPorSubir.value.size)
            assertTrue("$fallo", vm.cartState.value.isEmpty)
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D3 P1 si el servidor dice que no, la venta sigue en la pantalla con su misma llave y sin cuenta guardada`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        val noes = listOf(error422, ApiException.HttpError(404, "x", "x"), ApiException.HttpError(400, "x", "x"),
            PermisoRequeridoException("orders:create", false, "Sin permiso"))
        for (no in noes) {
            aparato = VentaSinRedEnMemoria()
            enviados.clear()
            coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returnsMany
                listOf(Result.failure(no), Result.success(orden()))
            val vm = viewModel()
            vm.addProduct(producto())
            vm.selectCustomer(cliente())
            val antes = vm.cartState.value

            assertTrue("$no", vm.createPayLaterOrder().isFailure)
            assertEquals(antes, vm.cartState.value)
            assertEquals("c-1", vm.selectedCustomer.value?.id)
            assertTrue(aparato.cuentasPorSubir.value.isEmpty())
            assertEquals(enviados.single().externalId, aparato.carritos["venue-1"]?.llave)

            assertTrue(vm.createPayLaterOrder().isSuccess)
            assertEquals(1, enviados.map { it.externalId }.distinct().size)
            assertTrue(aparato.cuentasPorSubir.value.isEmpty())
            vm.viewModelScope.cancel()
        }
    }

    /** El envío sale una vez (Codex código r2 #1): un 403 nunca es de una cuenta que sí se creó, tampoco con el PIN ya gastado. */
    @Test fun `D3 P1 con el PIN de una cortesia, un 403 regresa la venta al carrito`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.ConPin("tok-c")
        for (permiso in listOf("orders:comp", "orders:create")) {
            aparato = VentaSinRedEnMemoria()
            coEvery { orderRepository.createOrderWithItems("venue-1", any(), "tok-c") } returns
                Result.failure(PermisoRequeridoException(permiso, true, "x"))
            val vm = viewModel()
            vm.addProduct(producto())
            vm.addProduct(producto(id = "p-2", nombre = "Pan"))
            vm.applyCortesiaToItem(vm.cartState.value.items.first().id, "Cliente frecuente")
            vm.selectCustomer(cliente())
            assertTrue(permiso, vm.createPayLaterOrder().isFailure)
            assertTrue(permiso, aparato.cuentasPorSubir.value.isEmpty())
            assertEquals(permiso, 2, vm.cartState.value.items.size)
            vm.viewModelScope.cancel()
        }
    }

    /** Codex código r2 #2: el disco no aceptó la venta cambiada, así que ahí sigue la de antes, con SU llave. */
    @Test fun `D3 P1 vaciar quita la venta que quedo en el aparato aunque la ultima no se haya podido guardar`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(error422)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        assertTrue(vm.createPayLaterOrder().isFailure)
        val guardada = aparato.carritos["venue-1"]!!.llave
        aparato.guardarCarritoFalla = true
        vm.addProduct(producto(id = "p-2", nombre = "Pan"))
        assertTrue(vm.createPayLaterOrder().isFailure)
        assertEquals(guardada, aparato.carritos["venue-1"]!!.llave)

        vm.clearCart()

        assertTrue(aparato.carritos.isEmpty())
        vm.viewModelScope.cancel()
    }

    /** Codex código r3 #1: lo mismo si lo que quedó se cobra como puro importe, que no guarda nada. */
    @Test fun `D3 P1 cobrar solo el importe quita la venta que quedo en el aparato aunque la ultima no se haya podido guardar`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(error422)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.addCustomAmount("Otro importe", 2500)
        vm.selectCustomer(cliente())
        assertTrue(vm.createPayLaterOrder().isFailure)
        aparato.guardarCarritoFalla = true
        val delProducto = vm.cartState.value.items.first { it.type is CartItemType.ProductItem }.id
        vm.incrementQuantity(delProducto)
        assertTrue(vm.prepareForPayment().isFailure)
        assertEquals(1, aparato.carritos.size)
        vm.removeItem(delProducto)
        vm.selectCustomer(null) // hz:20bf198f:D7: con cliente ya no es puro importe: lleva su cuenta

        assertTrue(vm.prepareForPayment().getOrThrow() is PaymentNavigationPayload.Fast)

        assertTrue(aparato.carritos.isEmpty())
        vm.viewModelScope.cancel()
    }

    /** Codex código r3 #2: si no, la siguiente vez no se reconoce como la que volvió de una cuenta y a las 24 h se borra. */
    @Test fun `D3 P1 un cobro de la tablet justo al quedar la venta en el disco no hace olvidar su llave`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(error422)
        val vm = viewModel()
        vm.addProduct(producto())
        val seguir = CompletableDeferred<Unit>()
        aparato.alQuedarElCarrito = { seguir.await() }
        val pantalla = arrancar { vm.prepareForPayment() }
        val enElDisco = aparato.carritos["venue-1"]!!.llave
        pantalla.cancel()
        seguir.complete(Unit)
        pantalla.join()
        aparato.alQuedarElCarrito = null

        vm.prepareForPayment()

        assertEquals(listOf(null, enElDisco), aparato.anteriores)
        vm.viewModelScope.cancel()
    }

    /** Codex código r3 #4: un «Cobrar» de antes, con su misma llave, creó la cuenta con el precio viejo después del aviso. */
    @Test fun `D3 P1 si la cuenta quedo por otro importe se lo dice a la cajera`() = runTest {
        aparato.otroImporte = "Se guardó por $50.00, no por $40.00. Revísala en el panel."
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.success(ordenDelServidor(BigDecimal("50.00")))
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())

        assertTrue(vm.createPayLaterOrder().isSuccess)

        assertEquals(BigDecimal("50.00"), aparato.confirmadas.single().second)
        assertEquals(
            "Cuenta 001 guardada como Pagar después. Se guardó por $50.00, no por $40.00. Revísala en el panel.",
            vm.aviso.value,
        )
        // Y no se le queda pegado a la que sigue.
        aparato.otroImporte = null
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        assertTrue(vm.createPayLaterOrder().isSuccess)
        assertEquals("Cuenta 001 guardada como Pagar después", vm.aviso.value)
        vm.viewModelScope.cancel()
    }

    /** Codex código r3 #5: la subida tomó la llave de una lista vieja; con las dos a la vez, la suya cerraba la cuenta recién confirmada. */
    @Test fun `D3 P1 si la subida tiene apartada esta venta, se espera a que la suelte antes de guardarla y mandarla`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returnsMany listOf(Result.failure(error422), Result.success(orden()))
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        assertTrue(vm.createPayLaterOrder().isFailure)
        val llave = aparato.carritos["venue-1"]!!.llave
        assertTrue(aparato.reservarCuenta(llave))

        val envio = launch { vm.createPayLaterOrder() }
        testScheduler.advanceTimeBy(200)
        coVerify(exactly = 1) { orderRepository.createOrderWithItems(any(), any(), any()) }
        assertTrue(aparato.cuentasPorSubir.value.isEmpty())
        assertEquals(llave, aparato.carritos["venue-1"]?.llave)

        aparato.soltarCuenta(llave)
        envio.join()
        coVerify(exactly = 2) { orderRepository.createOrderWithItems(any(), any(), any()) }
        assertTrue(vm.cartState.value.isEmpty)
        assertTrue(aparato.reservadas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `D3 P1 si el aparato no pudo guardarla no se manda nada y la venta sigue ahi`() = runTest {
        aparato.guardarCuentaFalla = true
        for (conRed in listOf(true, false)) {
            connectionStateManager.setInternetConnected(true)
            val vm = viewModel()
            vm.addProduct(producto())
            vm.selectCustomer(cliente())
            connectionStateManager.setInternetConnected(conRed)
            assertTrue(vm.createPayLaterOrder().isFailure)
            assertFalse(vm.cartState.value.isEmpty)
            assertTrue(aparato.reservadas.isEmpty())
            vm.viewModelScope.cancel()
        }
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
    }

    @Test fun `D3 P1 dijo que no pero la venta no pudo volver al carrito, se queda como cuenta y no se pierde`() = runTest {
        aparato.volverAlCarritoFalla = true
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(error422)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        assertTrue(vm.createPayLaterOrder().isSuccess)
        assertEquals(1, aparato.cuentasPorSubir.value.size)
        assertTrue(vm.cartState.value.isEmpty)
        vm.viewModelScope.cancel()
    }

    /** Medido en la N86 (29-dic): con el SERVIDOR colgado la cajera esperaba 25 s una cuenta que ya estaba guardada. */
    @Test fun `D3 con el servidor mudo espera 10 s y la deja en la terminal, y la que no sube sola espera su respuesta`() = runTest {
        val respuesta = CompletableDeferred<Result<Order>>()
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } coAnswers { respuesta.await() }
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.ConPin("tok-c")
        for (conPin in listOf(false, true)) {
            aparato = VentaSinRedEnMemoria()
            val vm = viewModel()
            vm.addProduct(producto())
            vm.addProduct(producto(id = "p-2", nombre = "Pan"))
            if (conPin) vm.applyCortesiaToItem(vm.cartState.value.items.first().id, "Cliente frecuente")
            vm.selectCustomer(cliente())
            val envio = launch { vm.createPayLaterOrder() }
            testScheduler.advanceTimeBy(9_999)
            assertFalse("$conPin", vm.cartState.value.isEmpty)
            testScheduler.advanceTimeBy(2)
            assertEquals("$conPin", !conPin, vm.cartState.value.isEmpty)
            assertEquals(1, aparato.cuentasPorSubir.value.size)
            if (conPin) respuesta.complete(Result.success(orden()))
            envio.join()
            assertEquals(if (conPin) 0 else 1, aparato.cuentasPorSubir.value.size)
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D3 P1 un cobro de la tablet tapa la pantalla a medio envio, termina igual y vacia la venta`() = runTest {
        val respuesta = CompletableDeferred<kotlin.Result<Order>>()
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        val pantalla = arrancar { vm.createPayLaterOrder() }
        pantalla.cancel()
        assertTrue(vm.ventaEnPreparacion.value)

        respuesta.complete(Result.success(orden()))

        assertFalse(vm.ventaEnPreparacion.value)
        assertTrue(vm.cartState.value.isEmpty)
        assertTrue(aparato.cuentasPorSubir.value.isEmpty())
        assertEquals("Cuenta 001 guardada como Pagar después", vm.aviso.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `4d sin servidor el descuento sin permiso no se guarda como venta local`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        pinDelDescuento(Autorizacion.ConPin("tok-d"))
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(1000, null)
        connectionStateManager.setServerConnected(false)

        val resultado = vm.prepareForPayment()

        assertEquals(TEXTO_DESCUENTO_SIN_RED, resultado.exceptionOrNull()?.message)
        assertTrue(aparato.filas.isEmpty())
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `con permiso propio la cortesia sigue disponible sin red y conserva motivo`() = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns true
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())

        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "Cliente frecuente")

        assertTrue(vm.cartState.value.items.single().isCortesia)
        assertEquals("Cliente frecuente", vm.cartState.value.items.single().cortesiaReason)
        assertEquals(0, vm.cartState.value.totalCents)
    }

    @Test fun `D3 pagar despues sin red o sin servidor guarda la cuenta en la terminal sin llamar a nadie`() = runTest {
        for (cortar in listOf<() -> Unit>({ connectionStateManager.setInternetConnected(false) }, { connectionStateManager.setServerConnected(false) })) {
            aparato = VentaSinRedEnMemoria()
            connectionStateManager.setInternetConnected(true)
            connectionStateManager.setServerConnected(true)
            val vm = viewModel()
            vm.addProduct(producto())
            vm.selectCustomer(cliente())
            cortar()

            assertTrue(vm.createPayLaterOrder().isSuccess)

            assertTrue(aparato.cuentasPorSubir.value.single().subeSola)
            assertTrue(vm.cartState.value.isEmpty)
            assertEquals("La cuenta de Ana López quedó guardada en la terminal. Se sube sola al volver la conexión.", vm.aviso.value)
            vm.viewModelScope.cancel()
        }
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
    }

    @Test fun `D3 sin servidor, lo que necesita un PIN o el cliente no se guarda y la venta sigue ahi`() = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns false
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val casos = listOf<(CheckoutViewModel) -> Unit>(
            { it.applyManualOrderDiscount(1000, null) },
            { it.addProduct(producto(id = "p-2", nombre = "Pan")); it.applyCortesiaToItem(it.cartState.value.items.first().id, "Cliente frecuente") },
        )
        for (poner in casos) {
            connectionStateManager.setServerConnected(true)
            val vm = viewModel()
            vm.addProduct(producto())
            vm.selectCustomer(cliente())
            poner(vm)
            val antes = vm.cartState.value
            connectionStateManager.setServerConnected(false)
            assertTrue(vm.createPayLaterOrder().exceptionOrNull()?.message.orEmpty().contains("onexión"))
            assertEquals(antes, vm.cartState.value)
            assertTrue(aparato.cuentasPorSubir.value.isEmpty())
            vm.clearCart()
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D3 la franja cuenta las de Pagar despues que siguen en la terminal, sólo de esta sucursal`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        guardadas.value = 1
        aparato.guardarCuenta("venue-1", "k1", com.jaac.avoqado_tpv.features.checkout.domain.model.CartState(), cliente(), true)
        aparato.guardarCuenta("venue-2", "k2", com.jaac.avoqado_tpv.features.checkout.domain.model.CartState(), cliente(), true)
        assertEquals(AvisoSinConexion(true, 2, 0), vm.avisoSinConexion.value)
        aparato.cuentasPorSubir.value = aparato.cuentasPorSubir.value.map { it.copy(estado = com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir.Estado.RECHAZADA) }
        assertEquals(AvisoSinConexion(true, 1, 0, 1), vm.avisoSinConexion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `D3 la franja no anuncia la cuenta que se esta mandando, solo la que se quedo en la terminal`() = runTest {
        val respuesta = CompletableDeferred<Result<Order>>()
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } coAnswers { respuesta.await() }
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        val envio = launch { vm.createPayLaterOrder() }
        runCurrent()
        assertEquals(1, aparato.cuentasPorSubir.value.size)
        assertNull(vm.avisoSinConexion.value)

        respuesta.complete(Result.failure(java.io.IOException("se perdió la respuesta")))
        envio.join()
        assertEquals(AvisoSinConexion(false, 1, 0), vm.avisoSinConexion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `banner conserva pendientes y problemas al volver la red y cambia de venue`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        guardadas.value = 3
        problemas.value = 1
        assertEquals(AvisoSinConexion(true, 3, 1), vm.avisoSinConexion.value)
        connectionStateManager.setInternetConnected(true)
        assertEquals(AvisoSinConexion(false, 3, 1), vm.avisoSinConexion.value)
        coEvery { secureStorage.getVenueId() } returns "venue-2"
        vm.refreshProducts()
        assertEquals(AvisoSinConexion(false, 7, 2), vm.avisoSinConexion.value)
        guardadas.value = 9
        assertEquals(AvisoSinConexion(false, 7, 2), vm.avisoSinConexion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `banner sin motivo desaparece y fallo reconocido no se suma en VM`() = runTest {
        val vm = viewModel()
        assertNull(vm.avisoSinConexion.value)
        problemas.value = 1
        assertEquals(AvisoSinConexion(false, 0, 1), vm.avisoSinConexion.value)
        problemas.value = 0
        assertNull(vm.avisoSinConexion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `reabre la misma venta guardada desde ticket y entendido marca solo esa llave`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val anterior = viewModel()
        anterior.addProduct(producto(nombre = "Producto del ticket"))
        val venta = ventaDe(anterior.prepareForPayment().getOrThrow())
        anterior.viewModelScope.cancel()
        aparato.llavesConFila += venta.llave
        aparato.filas += venta
        aparato.filas += venta.copy(llave = "otra-venta", renglones = venta.renglones.map { it.copy(nombre = "Otro ticket") })
        val vm = viewModel()
        assertTrue(vm.cartState.value.isEmpty)
        assertEquals("otra-venta", vm.ventaSinMostrar.value?.venta?.llave)
        assertEquals("Otro ticket", vm.ventaSinMostrar.value?.venta?.renglones?.single()?.nombre)
        vm.ventaGuardadaVista("otra-venta")
        assertEquals(listOf("otra-venta"), aparato.vistas)
        assertEquals(venta, vm.ventaSinMostrar.value?.venta)
        vm.ventaGuardadaVista(venta.llave)
        assertNull(vm.ventaSinMostrar.value)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `recuperacion ilegible bloquea el cobro y conserva el carrito guardado`() = runTest {
        val anterior = viewModel()
        anterior.addProduct(producto())
        connectionStateManager.setInternetConnected(false)
        anterior.prepareForPayment().getOrThrow()
        anterior.viewModelScope.cancel()
        aparato.antesDeLeerCarrito = { throw java.io.IOException("almacenamiento ilegible") }
        val vm = viewModel()
        vm.addProduct(producto("p-2"))
        assertNotNull(vm.errorRecuperacion.value)
        val resultado = vm.prepareForPayment()
        assertTrue(resultado.isFailure)
        assertEquals(1, aparato.carritos.size)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `carrito restaurado con descuento no autorizado no llega a tomar efectivo`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val anterior = viewModel()
        anterior.addProduct(producto())
        anterior.applyManualOrderDiscount(1000, "Rebaja")
        val venta = ventaDe(anterior.prepareForPayment().getOrThrow())
        anterior.viewModelScope.cancel()
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val vm = viewModel()
        val antes = vm.cartState.value
        assertEquals(1000, antes.manualDiscountCents)
        assertTrue(vm.prepareForPayment().isFailure)
        assertEquals(antes, vm.cartState.value)
        assertEquals(venta.llave, aparato.carritos["venue-1"]?.llave)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `con red, cortesia de puros importes sin permiso no guarda venta en cero`() = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns false
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5000)
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "VIP")
        assertTrue(vm.prepareForPayment().isFailure)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `sin red, producto con cortesia sin permiso no se encola`() = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns false
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "VIP")
        val r = vm.prepareForPayment()
        assertTrue(r.exceptionOrNull()?.message?.startsWith("Sin conexión: el PIN") == true)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `sin red, descuento manual del 100 por ciento sin permiso de cortesia no se encola`() = runTest {
        coEvery { permissions.hasPermission(any()) } returns true
        coEvery { permissions.hasPermission("orders:comp") } returns false
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(5000, "regalo")
        val r = vm.prepareForPayment()
        assertTrue(r.exceptionOrNull()?.message?.startsWith("Sin conexión: el PIN") == true)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `sin red, con permiso la cortesia sigue como venta local`() = runTest {
        coEvery { permissions.hasPermission(any()) } returns true
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyCortesiaToItem(vm.cartState.value.items.single().id, "VIP")
        assertTrue(vm.prepareForPayment().isSuccess)
        assertEquals(1, aparato.filas.size)
        vm.viewModelScope.cancel()
    }

    @Test fun `carrito restaurado con cortesia no autorizada no guarda ni siquiera venta cero`() = runTest {
        val original = CartState(items = listOf(com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem(
            id = "i", type = com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType.CustomAmount,
            name = "Servicio", unitPriceCents = 5000, isCortesia = true, cortesiaReason = "VIP")))
        aparato.guardarCarrito("venue-1", "llave-antes", original, null)
        coEvery { permissions.hasPermission("orders:comp") } returns false
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        assertTrue(vm.cartState.value.items.single().isCortesia)
        assertTrue(vm.prepareForPayment().isFailure)
        assertTrue(aparato.filas.isEmpty())
        assertNotNull(aparato.carritos["venue-1"])
        vm.viewModelScope.cancel()
    }

    @Test fun `carrito restaurado con cortesia y PIN cancelado dice no confirmada, no sin autorizar`() = runTest {
        // Pudo salir a la red antes de que muriera el proceso: la orden pudo crearse.
        aparato.guardarCarrito("venue-1", "llave-antes", CartState(items = listOf(com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem(
            type = com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType.ProductItem("p-1"),
            name = "Café", unitPriceCents = 5000, isCortesia = true, cortesiaReason = "VIP"))), null)
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion.Cancelada
        val vm = viewModel()
        assertTrue(vm.cartState.value.items.single().isCortesia)

        assertEquals("No pudimos confirmar la venta. Revisa las órdenes antes de volver a cobrar", vm.prepareForPayment().exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `permisos mientras cargan quedan apagados y el descuento se pone para autorizarse al cobrar`() = runTest {
        val permiso = CompletableDeferred<Boolean>()
        coEvery { permissions.hasPermission(any()) } coAnswers { permiso.await() }
        val vm = viewModel()
        vm.addProduct(producto())
        assertFalse(vm.canCompItems.value)
        assertFalse(vm.canApplyDiscount.value)
        // 4d: el descuento a mano ya no espera al permiso: con red se pone y, si la sesión no lo tiene, un gerente lo autoriza al cobrar.
        vm.applyManualOrderDiscount(1000, "Rebaja")
        assertEquals(4000, vm.cartState.value.totalCents)
        permiso.complete(true)
        assertTrue(vm.canCompItems.value)
        assertTrue(vm.canApplyDiscount.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `sin red cliente cupon referido no mutan ni consultan servidor`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        connectionStateManager.setInternetConnected(false)
        vm.selectCustomer(cliente())
        vm.onReferralCodeChange("ALGUIEN")
        vm.validateReferralCode()
        vm.updateCustomerSearchQuery("Ana")
        vm.loadRecentCustomers()
        assertNull(vm.selectedCustomer.value)
        assertEquals("", vm.referralCode.value)
        assertTrue(vm.validateAndApplyCoupon("DESC10").isFailure)
        coVerify(exactly = 0) { customerRepository.searchCustomers(any(), any(), any()) }
        coVerify(exactly = 0) { customerRepository.getRecentCustomers(any(), any()) }
        coVerify(exactly = 0) { discountRepository.validateCoupon(any(), any(), any(), any()) }
        assertEquals(5000, vm.cartState.value.totalCents)
        vm.viewModelScope.cancel()
    }

    @Test fun `cambio de sesion no reutiliza el permiso cargado de otro cajero`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        coEvery { secureStorage.getStaffId() } returns "staff-nuevo"
        coEvery { permissions.hasPermission(any()) } returns false
        pinDelDescuento(Autorizacion.Cancelada)
        vm.applyManualOrderDiscount(1000, "Rebaja")
        assertEquals(4000, vm.cartState.value.totalCents)
        // 4d: al cobrar se mira el permiso de la sesión de AHORA: sin él se le pide el PIN al gerente, no se usa el del otro cajero.
        assertEquals("Descuento sin autorizar", vm.prepareForPayment().exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `volver del pago con el mismo VM consume el carrito durable antes de permitir otra venta`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        val venta = ventaDe(vm.prepareForPayment().getOrThrow())
        aparato.llavesConFila += venta.llave
        aparato.filas += venta
        coEvery { paymentDao.existeFilaConLlave(venta.llave) } returns true
        vm.actualizarEstadoDeCobrar()
        assertTrue("No debe quedar una copia cobrable de la venta guardada", vm.cartState.value.isEmpty)
        assertEquals(venta.llave, vm.ventaSinMostrar.value?.venta?.llave)
        vm.ventaGuardadaVista(venta.llave)
        assertTrue(vm.prepareForPayment().isFailure)
        assertEquals(1, aparato.filas.size)
        vm.viewModelScope.cancel()
    }

    @Test fun `cambio de venue mientras Entendido lee la siguiente no publica otro ticket del venue viejo`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto())
        val venta = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        aparato.llavesConFila += venta.llave
        aparato.filas += venta.copy(llave = "otra-anterior")
        aparato.filas += venta
        aparato.filas += venta.copy(llave = "venta-venue-2", venueId = "venue-2")
        val vm = viewModel()
        val leyendo = CompletableDeferred<Unit>()
        val seguir = CompletableDeferred<Unit>()
        aparato.antesDeLeerConfirmacion = { venue -> if (venue == "venue-1") { leyendo.complete(Unit); seguir.await() } }
        vm.ventaGuardadaVista(venta.llave)
        leyendo.await()
        coEvery { secureStorage.getVenueId() } returns "venue-2"
        vm.actualizarEstadoDeCobrar()
        seguir.complete(Unit)
        assertEquals("venta-venue-2", vm.ventaSinMostrar.value?.venta?.llave)
        assertEquals(listOf(venta.llave), aparato.vistas)
        vm.ventaGuardadaVista("otra-anterior")
        assertEquals(listOf(venta.llave), aparato.vistas)
        assertNull(vm.errorRecuperacion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `fallo tardio de Entendido del venue anterior no tapa la recuperacion actual`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto())
        val venta = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        aparato.filas += venta
        aparato.filas += venta.copy(llave = "venta-venue-2", venueId = "venue-2")
        val vm = viewModel()
        val seguir = CompletableDeferred<Unit>()
        aparato.antesDeMarcarVista = { seguir.await(); throw java.io.IOException("Fallo de escritura") }
        vm.ventaGuardadaVista(venta.llave)
        coEvery { secureStorage.getVenueId() } returns "venue-2"
        vm.actualizarEstadoDeCobrar()
        seguir.complete(Unit)
        assertNull(vm.errorRecuperacion.value)
        assertEquals("venta-venue-2", vm.ventaSinMostrar.value?.venta?.llave)
        assertTrue(aparato.vistas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `no acepta otro cobro mientras sigue leyendo la recuperacion inicial`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val continuar = CompletableDeferred<Unit>()
        aparato.antesDeLeerCarrito = { continuar.await() }
        val vm = viewModel()
        assertTrue(vm.ventaEnPreparacion.value)
        vm.addProduct(producto())
        assertTrue(vm.cartState.value.isEmpty)
        assertTrue(vm.prepareForPayment().isFailure)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        continuar.complete(Unit)
        assertFalse(vm.ventaEnPreparacion.value)
        vm.addProduct(producto())
        assertTrue(vm.prepareForPayment().isSuccess)
        vm.viewModelScope.cancel()
    }

    @Test fun `cambio de venue durante carga inicial solo restaura el borrador actual`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val otroCarrito = CartState(items = listOf(com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem(
            id = "i-2", type = com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType.CustomAmount,
            name = "Servicio de otra sucursal", unitPriceCents = 7500)))
        aparato.guardarCarrito("venue-2", "llave-2", otroCarrito, null)
        val seguir = CompletableDeferred<Unit>()
        aparato.antesDeLeerCarrito = { seguir.await() }
        val vm = viewModel()
        assertTrue(vm.ventaEnPreparacion.value)
        coEvery { secureStorage.getVenueId() } returns "venue-2"
        vm.actualizarEstadoDeCobrar()
        seguir.complete(Unit)
        assertEquals("Servicio de otra sucursal", vm.cartState.value.items.single().name)
        assertNull(vm.ventaSinMostrar.value)
        assertNull(vm.errorRecuperacion.value)
        assertEquals("llave-2", ventaDe(vm.prepareForPayment().getOrThrow()).llave)
        assertEquals(AvisoSinConexion(true, 7, 2), vm.avisoSinConexion.value)
        vm.viewModelScope.cancel()
    }

    @Test fun `fallo al leer confirmacion conserva venta y reintento muestra la misma llave y ticket`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto(nombre = "Snapshot cobrado"))
        val venta = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        aparato.llavesConFila += venta.llave
        aparato.filas += venta
        aparato.antesDeLeerConfirmacion = { throw java.io.IOException("Room temporal") }
        val vm = viewModel()
        assertNotNull(vm.errorRecuperacion.value)
        assertNull(vm.ventaSinMostrar.value)
        vm.addProduct(producto("nuevo"))
        assertTrue(vm.prepareForPayment().isFailure)
        assertEquals(listOf(venta), aparato.filas)
        aparato.antesDeLeerConfirmacion = null
        vm.actualizarEstadoDeCobrar()
        assertNull(vm.errorRecuperacion.value)
        assertEquals(venta, vm.ventaSinMostrar.value?.venta)
        assertTrue(vm.prepareForPayment().isFailure)
        vm.ventaGuardadaVista("llave-que-no-se-mostro")
        assertTrue(aparato.vistas.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test fun `fallo de Entendido conserva la confirmacion y permite reintentar sin marcar otra`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto())
        val venta = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        aparato.filas += venta
        val vm = viewModel()
        aparato.antesDeMarcarVista = { throw java.io.IOException("Sin escritura") }
        vm.ventaGuardadaVista(venta.llave)
        assertNotNull(vm.errorRecuperacion.value)
        assertEquals(venta, vm.ventaSinMostrar.value?.venta)
        assertTrue(aparato.vistas.isEmpty())
        aparato.antesDeMarcarVista = null
        vm.actualizarEstadoDeCobrar()
        assertNull(vm.errorRecuperacion.value)
        assertEquals(venta, vm.ventaSinMostrar.value?.venta)
        vm.ventaGuardadaVista(venta.llave)
        assertNull(vm.ventaSinMostrar.value)
        assertEquals(listOf(venta.llave), aparato.vistas)
        vm.viewModelScope.cancel()
    }

    @Test fun `permiso revocado tras restaurar se revisa otra vez antes de efectivo`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val antes = viewModel()
        antes.addProduct(producto())
        antes.applyManualOrderDiscount(1000, "Motivo durable")
        val venta = ventaDe(antes.prepareForPayment().getOrThrow())
        antes.viewModelScope.cancel()
        val vm = viewModel()
        assertTrue(vm.canApplyDiscount.value)
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val resultado = vm.prepareForPayment()
        assertTrue(resultado.isFailure)
        // 4d: sin red el PIN del gerente no se puede pedir; con red, se pediría al cobrar.
        assertEquals(TEXTO_DESCUENTO_SIN_RED, resultado.exceptionOrNull()?.message)
        assertEquals(1000, vm.cartState.value.manualDiscountCents)
        assertEquals("Motivo durable", vm.cartState.value.manualDiscountReason)
        assertEquals(venta.llave, aparato.carritos["venue-1"]?.llave)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    // ── hz:717fda70:D1: el descuento a mano que viaja es el que se ve ───────────────────────────────────────────────────────────

    @Test fun `D1 el porcentaje a mano sigue a la venta y viaja el importe de ahora`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.success(ordenDelServidor(BigDecimal("166.60")))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 4900))
        vm.applyManualPercentDiscount(15, "Vecina")
        assertEquals(735, vm.cartState.value.discountCents)
        repeat(3) { vm.addProduct(producto(centavos = 4900)) }
        assertEquals(2940, vm.cartState.value.discountCents)

        vm.prepareForPayment().getOrThrow()

        assertEquals(BigDecimal("29.40"), enviados.single().discount)
        assertEquals(BigDecimal("196.00"), enviados.single().subtotal)
        assertEquals(BigDecimal("166.60"), enviados.single().total)
        vm.viewModelScope.cancel()
    }

    @Test fun `D1 sin permiso, el gerente autoriza el importe con el que se cobra, no el de cuando se puso`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        val llaves = mutableListOf<String>()
        pinDelDescuento(Autorizacion.ConPin("tok-d"), llaves)
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.success(ordenDelServidor(BigDecimal("166.60")))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 4900))
        vm.applyManualPercentDiscount(15, null)
        repeat(3) { vm.addProduct(producto(centavos = 4900)) }

        vm.prepareForPayment().getOrThrow()

        assertEquals(listOf("descuento-venta:manual:${enviados.single().externalId}:m2940"), llaves)
        assertEquals(BigDecimal("29.40"), enviados.single().discount)
        vm.viewModelScope.cancel()
    }

    @Test fun `D1 un cien por ciento a mano sigue siendo cortesia aunque se agreguen productos`() = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns false
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualPercentDiscount(100, null)
        vm.addProduct(producto("p-2"))
        assertEquals(0, vm.cartState.value.totalCents)
        connectionStateManager.setInternetConnected(false)

        assertTrue("Sin red y sin permiso, una cortesía no se guarda", vm.prepareForPayment().isFailure)
        assertTrue(aparato.filas.isEmpty())
        vm.viewModelScope.cancel()
    }

    /** Codex r2 y r3: la suma va en un Int. Arriba de ~$21 millones daba la vuelta, salía «Cobrar $0.00» y sin red se guardaba regalada. */
    private fun noCabeEnLaTerminal(llenar: (CheckoutViewModel) -> Unit) = runTest {
        coEvery { permissions.hasPermission("orders:comp") } returns false
        for (conInternet in listOf(true, false)) {
            connectionStateManager.setInternetConnected(true)
            val vm = viewModel()
            vm.addProduct(producto(centavos = 4900))
            vm.applyManualPercentDiscount(10, null)
            llenar(vm)
            val antes = vm.cartState.value
            connectionStateManager.setInternetConnected(conInternet)

            assertEquals(
                "Esta venta es demasiado grande para la terminal. Cóbrala en varias partes",
                vm.prepareForPayment().exceptionOrNull()?.message,
            )
            assertTrue(aparato.filas.isEmpty())
            assertEquals("El carrito se queda como estaba", antes, vm.cartState.value)
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D1 una venta de importes que no cabe en la terminal no se cobra ni se guarda`() =
        noCabeEnLaTerminal { vm -> repeat(3) { vm.addCustomAmount("Otro importe", 750_000_000) } }

    @Test fun `D1 una venta de extras que no cabe en la terminal no se cobra ni se guarda`() = noCabeEnLaTerminal { vm ->
        vm.addProduct(producto("p-2", centavos = 100), modifiers = List(3) { SelectedModifier("g", "Extras", "m$it", "Extra $it", 750_000_000) })
    }

    @Test fun `D1 sin permiso y sin red el porcentaje tampoco se pone`() = runTest {
        coEvery { permissions.hasPermission("discounts:apply") } returns false
        connectionStateManager.setInternetConnected(false)
        val vm = viewModel()
        vm.addProduct(producto())
        val antes = vm.cartState.value

        vm.applyManualPercentDiscount(15, null)

        assertEquals(antes, vm.cartState.value)
        assertEquals(TEXTO_DESCUENTO_SIN_RED, vm.aviso.value)
    }

    @Test fun `D1 la app se cierra a media venta, vuelve con su porcentaje y la misma llave, y sigue a la venta`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error422)
        val antes = viewModel()
        antes.addProduct(producto(centavos = 4900))
        antes.applyManualPercentDiscount(15, "Vecina")
        antes.prepareForPayment()
        antes.viewModelScope.cancel()

        val despues = viewModel()
        assertEquals(735, despues.cartState.value.discountCents)
        despues.prepareForPayment()
        despues.addProduct(producto(centavos = 4900))
        assertEquals(1470, despues.cartState.value.discountCents)
        despues.prepareForPayment()
        assertEquals(listOf(BigDecimal("7.35"), BigDecimal("7.35"), BigDecimal("14.70")), enviados.map { it.discount })
        assertEquals("Sin cambios es la misma venta", enviados[0].externalId, enviados[1].externalId)
        assertTrue("Con otro producto es otra venta", enviados[1].externalId != enviados[2].externalId)
        despues.viewModelScope.cancel()
    }

    @Test fun `D1 un monto fijo mayor que lo que queda viaja topado, con el total que se ve`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns
            Result.success(ordenDelServidor(BigDecimal.ZERO))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 4900), quantity = 4)
        vm.applyManualOrderDiscount(5000, null)
        repeat(3) { vm.decrementQuantity(vm.cartState.value.items.single().id) }
        assertEquals(0, vm.cartState.value.totalCents)

        vm.prepareForPayment()

        assertEquals(BigDecimal("49.00"), enviados.single().discount)
        assertEquals(BigDecimal("0.00"), enviados.single().total)
        vm.viewModelScope.cancel()
    }

    // ── D5 (5-nov): el cupón baja el total, llega hasta el cable y, sin red, se dice ────────────────────────────────────────────

    private fun cuponDiez(valor: Int = 10, tope: java.math.BigDecimal? = null) = com.jaac.avoqado_tpv.features.ordering.domain.CouponCode(
        id = "cup-1",
        code = "DESC10",
        name = "Diez",
        type = com.jaac.avoqado_tpv.features.ordering.domain.DiscountType.PERCENTAGE,
        value = java.math.BigDecimal(valor),
        usesRemaining = null,
        validFrom = null,
        validUntil = null,
        isValid = true,
        invalidReason = null,
        scope = "ORDER",
        maxDiscountAmount = tope,
    )

    private suspend fun conCupon(vm: CheckoutViewModel, cupon: com.jaac.avoqado_tpv.features.ordering.domain.CouponCode = cuponDiez()) {
        coEvery { discountRepository.validateCoupon("venue-1", "DESC10", any(), any()) } returns Result.success(cupon)
        assertTrue(vm.validateAndApplyCoupon("desc10").isSuccess)
    }

    @Test fun `P1 un cupon valido baja el total y viaja con su codigo, sin id de catalogo`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(ordenDelServidor(BigDecimal("45.00")))
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)
        assertEquals(4500, vm.cartState.value.totalCents)
        assertEquals("Diez (DESC10)", vm.cartState.value.orderDiscount?.name)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("$payload", payload is PaymentNavigationPayload.Order)
        assertEquals("se cobra el total del servidor", "45.00", (payload as PaymentNavigationPayload.Order).amountPesosString)
        val pedido = enviados.single()
        assertEquals("DESC10", pedido.couponCode)
        assertNull(pedido.orderDiscountId)
        assertEquals(0, java.math.BigDecimal(5).compareTo(pedido.discount))
        assertEquals(0, java.math.BigDecimal(45).compareTo(pedido.total))
        vm.viewModelScope.cancel()
    }

    @Test fun `P1 validar manda lo que vale la venta y su cliente`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        conCupon(vm)
        coVerify { discountRepository.validateCoupon("venue-1", "DESC10", 50.0, cliente().id) }
        vm.viewModelScope.cancel()
    }

    @Test fun `el tope y el redondeo son los del servidor`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto(centavos = 2135))
        conCupon(vm)
        assertEquals("10 % de \$21.35 son \$2.14", 214, vm.cartState.value.discountCents)
        vm.clearCart()
        vm.addProduct(producto(centavos = 100000))
        conCupon(vm, cuponDiez(valor = 50, tope = java.math.BigDecimal(20)))
        assertEquals(2000, vm.cartState.value.discountCents)
        vm.viewModelScope.cancel()
    }

    @Test fun `P1 puros importes con cupon no salen como cobro rapido, porque ahi nunca contaria`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(ordenDelServidor(BigDecimal("45.00")))
        val vm = viewModel()
        vm.addCustomAmount("Otro importe", 5000)
        conCupon(vm)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("$payload", payload is PaymentNavigationPayload.Order)
        assertEquals("DESC10", enviados.single().couponCode)
        vm.viewModelScope.cancel()
    }

    @Test fun `P1 sin red con cupon en el carrito se dice y no se guarda como venta local`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)
        connectionStateManager.setInternetConnected(false)

        val fallo = vm.prepareForPayment().exceptionOrNull()

        assertEquals(TEXTO_CUPON_SIN_RED, fallo?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        assertEquals("el carrito se queda con su cupón", "DESC10", vm.cartState.value.couponCode)
        vm.viewModelScope.cancel()
    }

    @Test fun `P1 el servidor no contesto con cupon se dice, sin venta local, y el reintento usa la misma llave`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error503)
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)

        assertEquals(TEXTO_CUPON_SIN_RED, vm.prepareForPayment().exceptionOrNull()?.message)
        assertEquals(TEXTO_CUPON_SIN_RED, vm.prepareForPayment().exceptionOrNull()?.message)

        assertEquals(2, enviados.size)
        assertEquals(enviados[0].externalId, enviados[1].externalId)
        assertEquals("DESC10", vm.cartState.value.couponCode)
        vm.viewModelScope.cancel()
    }

    @Test fun `sin red al validar dice Sin conexion, no cupon invalido`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        connectionStateManager.setInternetConnected(false)
        assertEquals(
            com.jaac.avoqado_tpv.features.ordering.data.repository.TEXTO_CUPON_SIN_RED_AL_VALIDAR,
            vm.validateAndApplyCoupon("DESC10").exceptionOrNull()?.message,
        )
        vm.viewModelScope.cancel()
    }

    @Test fun `un cupon por producto se rechaza con su razon`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        coEvery { discountRepository.validateCoupon("venue-1", "CAFE10", any(), any()) } returns Result.success(cuponDiez().copy(scope = "ITEM"))
        assertTrue(vm.validateAndApplyCoupon("CAFE10").exceptionOrNull()!!.message!!.contains("ciertos productos"))
        assertEquals(5000, vm.cartState.value.totalCents)
        vm.viewModelScope.cancel()
    }

    // ── Permisos como Square 4d: el cupón sin «Canjear cupones» se pone y lo autoriza un gerente al cobrar ──

    private fun pinDelCupon(resultado: Autorizacion, llaves: MutableList<String>? = null) {
        coEvery { autorizacion.paraPermiso("venue-1", "coupons:redeem", "coupons:redeem", any(), any(), any()) } coAnswers {
            llaves?.add(arg<String?>(4).orEmpty())
            resultado
        }
    }

    @Test fun `4d sin canjear cupones el cupon se pone y al cobrar pide el PIN atado a la llave y al importe`() = runTest {
        coEvery { permissions.hasPermission("coupons:redeem") } returns false
        val llaves = mutableListOf<String>()
        pinDelCupon(Autorizacion.ConPin("tok-c"), llaves)
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados), any()) } returns
            Result.success(ordenDelServidor(BigDecimal("45.00")))
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)
        assertEquals(4500, vm.cartState.value.totalCents)

        assertTrue(vm.prepareForPayment().isSuccess)

        val enviado = enviados.single()
        assertEquals("DESC10", enviado.couponCode)
        assertEquals("tok-c", enviado.autorizacionDelDescuento)
        assertEquals(listOf("descuento-venta:cupon:${enviado.externalId}:m500"), llaves)
        vm.viewModelScope.cancel()
    }

    @Test fun `4d el cupon con permiso propio no pide PIN`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados), any()) } returns
            Result.success(ordenDelServidor(BigDecimal("45.00")))
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)

        assertTrue(vm.prepareForPayment().isSuccess)

        assertNull(enviados.single().autorizacionDelDescuento)
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), "coupons:redeem", any(), any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `4d el cupon que el gerente no autoriza no crea la venta`() = runTest {
        coEvery { permissions.hasPermission("coupons:redeem") } returns false
        pinDelCupon(Autorizacion.Cancelada)
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)

        assertEquals("Cupón sin autorizar", vm.prepareForPayment().exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `quitar el cupon regresa el total y ya no viaja`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)

        vm.clearManualOrderDiscount()
        vm.applyOrderDiscount(null)

        assertEquals(5000, vm.cartState.value.totalCents)
        vm.prepareForPayment().getOrThrow()
        assertNull(enviados.single().couponCode)
        vm.viewModelScope.cancel()
    }

    @Test fun `Codex r1 7 con cupon la cortesia la decide el total del servidor, no el de la pantalla`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(BigDecimal("0.01")))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 100))
        conCupon(vm, cuponDiez(valor = 100))
        assertEquals(0, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("una cuenta de \$0.01 se cobra, no se anuncia como cortesía: $payload", payload is PaymentNavigationPayload.Order)
        assertEquals("0.01", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `Codex r2 4 pagar despues con cupon y sin red dice lo del cupon`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        vm.selectCustomer(cliente())
        conCupon(vm)
        connectionStateManager.setInternetConnected(false)
        assertEquals(TEXTO_CUPON_SIN_RED, vm.createPayLaterOrder().exceptionOrNull()?.message)
        assertEquals("DESC10", vm.cartState.value.couponCode)
        // hz:ec8ddb18:D3: mandada y sin respuesta, el cupón pudo gastarse: no se manda otra vez, se pregunta si la cuenta existe.
        connectionStateManager.setInternetConnected(true)
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns Result.failure(error503)
        assertTrue(vm.createPayLaterOrder().isSuccess)
        assertFalse(aparato.cuentasPorSubir.value.single().subeSola)
        vm.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // hz:5fad4f26:D14 · el SERVIDOR acepta un centavo de diferencia y guarda SU total: ése es el que se cobra, con o sin cupón
    // ─────────────────────────────────────────────────────────────────────

    private fun descuentoFijo(pesos: String) = com.jaac.avoqado_tpv.features.ordering.domain.Discount(
        id = "desc-fijo", name = "Fijo", type = com.jaac.avoqado_tpv.features.ordering.domain.DiscountType.FIXED,
        value = BigDecimal(pesos), scope = com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope.ORDER, conditions = null,
        active = true, requiresAuthorization = false,
    )

    @Test fun `D14 descuento fijo que el dueno cambio por un centavo se cobra con el total que guardo el servidor`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(BigDecimal("135.00")))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 14000))
        vm.applyOrderDiscount(descuentoFijo("5.01"))
        assertEquals("la pantalla muestra lo que calculó la terminal", 13499, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("$payload", payload is PaymentNavigationPayload.Order)
        assertEquals("se cobra lo que la orden debe", "135.00", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 descuento libre con un centavo de diferencia tambien cobra el total del servidor`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(BigDecimal("44.99")))
        val vm = viewModel()
        vm.addProduct(producto())
        vm.applyManualOrderDiscount(500, "Rebaja")
        assertEquals(4500, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertEquals("44.99", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 un saldo del servidor a mas de un centavo no se usa y nunca vuelve gratis una venta`() = runTest {
        // El SERVIDOR rechaza más de un centavo de diferencia: un saldo lejano sólo puede ser una respuesta rara o un reintento sobre una
        // orden ya abonada. Se cobra lo de la pantalla, como antes, y la venta nunca se anuncia como cortesía.
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(BigDecimal.ZERO))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 14000))
        vm.applyOrderDiscount(descuentoFijo("5.01"))

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("una venta de \$134.99 no es cortesía: $payload", payload is PaymentNavigationPayload.Order)
        assertEquals("134.99", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 un carrito en cero que el servidor dejo en un centavo se cobra`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(BigDecimal("0.01")))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 500))
        vm.applyOrderDiscount(descuentoFijo("5.00"))
        assertEquals(0, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("$payload", payload is PaymentNavigationPayload.Order)
        assertEquals("0.01", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 Codex r1 1 sin total en la respuesta se cobra el saldo, no se anuncia cortesia`() = runTest {
        // Una respuesta sin `total` (Gson lo deja en 0) pero con el saldo: manda lo que la orden debe.
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(total = BigDecimal.ZERO, saldo = BigDecimal("0.01")))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 100))
        vm.applyOrderDiscount(descuentoFijo("0.99"))
        assertEquals(1, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("$payload", payload is PaymentNavigationPayload.Order)
        assertEquals("0.01", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 Codex r1 2 el reintento sobre una orden que ya no debe nada no vuelve a cobrarla`() = runTest {
        // Se perdió la respuesta y un encargado la liquidó en el panel: el reintento (misma llave) recibe la orden con saldo $0.
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(total = BigDecimal("0.51"), saldo = BigDecimal.ZERO))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 500))
        vm.applyOrderDiscount(descuentoFijo("5.00"))
        assertEquals(0, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("no se abre otro cobro sobre una orden pagada: $payload", payload is PaymentNavigationPayload.CompletedFreeCart)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 Codex r2 2 sin cupon, saldo en cero contra una pantalla que cobra, se cobra lo de la pantalla como antes`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(total = BigDecimal("0.01"), saldo = BigDecimal.ZERO))
        val vm = viewModel()
        vm.addProduct(producto(centavos = 100))
        vm.applyOrderDiscount(descuentoFijo("0.99"))
        assertEquals(1, vm.cartState.value.totalCents)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("nunca se anuncia cortesía por un saldo en \$0 que la pantalla no ve: $payload", payload is PaymentNavigationPayload.Order)
        assertEquals("0.01", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D14 Codex r2 1 y 3 con cupon nada cambia, manda el total del servidor aunque este lejos`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(ordenDelServidor(total = BigDecimal("5.00"), saldo = BigDecimal("4.00")))
        val vm = viewModel()
        vm.addProduct(producto())
        conCupon(vm)

        val payload = vm.prepareForPayment().getOrThrow()

        assertEquals("con cupón, el total del servidor, como antes de D14", "5.00", (payload as PaymentNavigationPayload.Order).amountPesosString)
        vm.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // hz:0dc01bdd:D17 — el referido viaja DENTRO de la venta y el SERVIDOR lo registra al crearla, por todos los caminos
    // ─────────────────────────────────────────────────────────────────────

    /** La clienta «c-1» da el código de Ana y «Validar» lo acepta. */
    private fun conReferido(vm: CheckoutViewModel, porcentaje: Int = 10, quien: String = "Ana", codigo: String = " ana-2026 ") {
        coEvery { validarReferido(any(), any(), "c-1") } returns
            Result.success(ValidationResult.Valid(referrerName = quien, discountPercent = porcentaje, referrerCustomerId = "c-2"))
        vm.selectCustomer(cliente("c-1"))
        vm.onReferralCodeChange(codigo)
        vm.validateReferralCode()
        assertEquals(ReferralCaptureUiState.Valid(quien, porcentaje), vm.referralValidation.value)
    }

    private fun codigoEn(venta: VentaLocal): String? = pedido(venta).get("referralCode")?.asString

    @Test fun `D17 en linea y en Pagar despues, la venta lleva el codigo del referido`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        for (pagarDespues in listOf(false, true)) {
            val vm = viewModel()
            vm.addProduct(producto())
            conReferido(vm)
            if (pagarDespues) vm.createPayLaterOrder().getOrThrow() else vm.prepareForPayment().getOrThrow()

            assertEquals(pagarDespues, enviados.last().payLater)
            assertEquals("ANA-2026", enviados.last().referralCode)
            assertEquals("c-1", enviados.last().customerId)
            assertEquals(BigDecimal("5.00"), enviados.last().discount.setScale(2))
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D17 se valido con internet y se cobro sin el, la venta guardada lleva el codigo`() = runTest {
        val vm = viewModel()
        vm.addProduct(producto())
        conReferido(vm)
        connectionStateManager.setInternetConnected(false)

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals("ANA-2026", codigoEn(venta))
        assertEquals("c-1", pedido(venta).get("customerId").asString)
        assertEquals(500, pedido(venta).get("discount").asInt)
        vm.viewModelScope.cancel()
    }

    @Test fun `D17 el servidor no contesto, el intento y la venta guardada llevan el mismo codigo y la misma llave`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error503)
        val vm = viewModel()
        vm.addProduct(producto())
        conReferido(vm)

        val venta = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals("ANA-2026", enviados.single().referralCode)
        assertEquals("ANA-2026", codigoEn(venta))
        assertEquals(enviados.single().externalId, venta.llave)
        vm.viewModelScope.cancel()
    }

    @Test fun `D17 la app se cierra a media venta, vuelve con su referido a la vista y lo manda con la misma llave`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error422)
        val antes = viewModel()
        antes.addProduct(producto())
        conReferido(antes)
        antes.prepareForPayment()
        antes.viewModelScope.cancel()

        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        val despues = viewModel()

        assertEquals(ReferralCaptureUiState.Valid("Ana", 10), despues.referralValidation.value)
        assertEquals("ANA-2026", despues.referralCode.value)
        assertEquals(500, despues.cartState.value.manualDiscountCents)
        despues.prepareForPayment().getOrThrow()
        assertEquals("ANA-2026", enviados.last().referralCode)
        assertEquals(1, enviados.map { it.externalId }.distinct().size)
        despues.viewModelScope.cancel()
    }

    @Test fun `D17 solo importes con referido lleva orden, porque un cobro rapido nunca contaria`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 10_000)
        conReferido(vm)

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Se esperaba Order y salió $payload", payload is PaymentNavigationPayload.Order)
        assertEquals("ANA-2026", enviados.single().referralCode)
        vm.viewModelScope.cancel()

        connectionStateManager.setServerConnected(false)
        val sinServidor = viewModel()
        sinServidor.addCustomAmount("Servicio", 10_000)
        conReferido(sinServidor)
        assertEquals("ANA-2026", codigoEn(ventaDe(sinServidor.prepareForPayment().getOrThrow())))
        sinServidor.viewModelScope.cancel()
    }

    @Test fun `D17 Codex r1 1 sin permiso de crear ventas, solo importes con referido se cobra como cobro rapido`() = runTest {
        every { permissions.ultimaListaGuardada() } returns setOf("payments:create")
        coEvery { permissions.getPermissions(forceRefresh = true) } returns Result.success(setOf("payments:create"))
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 10_000)
        conReferido(vm)

        val payload = vm.prepareForPayment().getOrThrow()

        assertEquals("90.0", (payload as PaymentNavigationPayload.Fast).amountPesosString)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test fun `D17 Codex r2 1 se perdio la respuesta y cambia quien recomendo, es la MISMA venta con el codigo nuevo`() = runTest {
        for (cobrar in listOf<suspend (CheckoutViewModel) -> Unit>({ it.prepareForPayment() }, { it.createPayLaterOrder() })) {
            val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
            coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error422)
            val vm = viewModel()
            vm.addProduct(producto())
            conReferido(vm, 10)
            cobrar(vm)

            vm.clearReferral()
            conReferido(vm, 10, quien = "Bea", codigo = "BEA-2026")
            cobrar(vm)

            // Con otra llave quedaban dos cuentas; con la misma, el SERVIDOR devuelve la que ya existía y le cambia quién recomendó.
            assertEquals(listOf("ANA-2026", "BEA-2026"), enviados.map { it.referralCode })
            assertEquals(1, enviados.map { it.externalId }.distinct().size)

            vm.addProduct(producto())
            cobrar(vm)
            assertEquals("con otros productos sí es otra venta", 2, enviados.map { it.externalId }.distinct().size)
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D17 un programa sin descuento tambien registra quien recomendo`() = runTest {
        connectionStateManager.setInternetConnected(true)
        val vm = viewModel()
        vm.addProduct(producto())
        conReferido(vm, porcentaje = 0)
        connectionStateManager.setInternetConnected(false)

        assertEquals("ANA-2026", codigoEn(ventaDe(vm.prepareForPayment().getOrThrow())))
        vm.viewModelScope.cancel()
    }

    @Test fun `D17 con otro descuento en lugar del suyo, quien recomendo cuenta igual`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        val vm = viewModel()
        vm.addProduct(producto())
        conReferido(vm)
        vm.applyManualOrderDiscount(1_000, "Gerente")

        vm.prepareForPayment().getOrThrow()

        assertEquals("ANA-2026", enviados.single().referralCode)
        assertEquals(BigDecimal("10.00"), enviados.single().discount.setScale(2))
        vm.viewModelScope.cancel()
    }

    @Test fun `D17 quitar el referido, cambiar de clienta, cambiar el codigo o vaciar no deja ni codigo ni descuento`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        val cambios = listOf<(CheckoutViewModel) -> Unit>(
            { it.clearReferral() },
            { it.selectCustomer(cliente("c-9")) },
            { it.onReferralCodeChange("OTRO") },
            { it.clearCart(); it.addProduct(producto()) },
        )
        for (cambio in cambios) {
            val vm = viewModel()
            vm.addProduct(producto())
            conReferido(vm)
            cambio(vm)
            vm.prepareForPayment().getOrThrow()

            assertNull(enviados.last().referralCode)
            assertEquals(0, enviados.last().discount.signum())
            vm.viewModelScope.cancel()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // hz:20bf198f:D7 — un importe tecleado con cliente lleva cuenta: el cobro rápido lo perdía (sin puntos ni historial)
    // ─────────────────────────────────────────────────────────────────────

    @Test fun `D7 solo importes con cliente crea su cuenta con ese cliente`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.success(orden())
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5_000)
        vm.selectCustomer(cliente())

        val payload = vm.prepareForPayment().getOrThrow()

        assertTrue("Se esperaba Order y salió $payload", payload is PaymentNavigationPayload.Order)
        assertEquals("c-1", enviados.single().customerId)
        assertEquals("Servicio", enviados.single().items.single().name)
        assertEquals(false, enviados.single().payLater)
        vm.viewModelScope.cancel()
    }

    @Test fun `D7 si el servidor no contesta, el segundo Cobrar sigue con la misma llave y el mismo cliente, nunca un cobro rapido`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(enviados)) } returns Result.failure(error503)
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5_000)
        vm.selectCustomer(cliente())

        val primera = ventaDe(vm.prepareForPayment().getOrThrow())
        // La cajera regresa con «Atrás» y la terminal ya sabe que no hay SERVIDOR: la cuenta del primer toque pudo haberse creado.
        connectionStateManager.setServerConnected(false)
        val segunda = ventaDe(vm.prepareForPayment().getOrThrow())

        assertEquals(enviados.single().externalId, primera.llave)
        assertEquals(primera.llave, segunda.llave)
        assertEquals("c-1", pedido(segunda).get("customerId").asString)
        vm.viewModelScope.cancel()
    }

    @Test fun `D7 el permiso de crear ventas sale de la lista guardada, sin esperar al servidor`() = runTest {
        coEvery { permissions.getPermissions(any()) } coAnswers { awaitCancellation() } // SERVIDOR colgado: nunca contesta
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.success(orden())
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5_000)
        vm.selectCustomer(cliente())

        assertTrue(vm.prepareForPayment().getOrThrow() is PaymentNavigationPayload.Order)
        coVerify(exactly = 0) { permissions.hasPermission("orders:create") } // también pregunta al servidor si la lista ya caducó
        vm.viewModelScope.cancel()
    }

    @Test fun `D7 si la lista guardada dice que no, se pregunta de nuevo aunque sea reciente - el permiso recien dado no pierde al cliente`() = runTest {
        every { permissions.ultimaListaGuardada() } returns setOf("payments:create")
        // `hasPermission` contestaría con esa misma lista durante 5 minutos (Codex r2 #1): sólo la consulta forzada trae el permiso nuevo.
        coEvery { permissions.hasPermission("orders:create") } returns false
        coEvery { permissions.getPermissions(forceRefresh = true) } returns Result.success(setOf("payments:create", "orders:create"))
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.success(orden())
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5_000)
        vm.selectCustomer(cliente())

        assertTrue(vm.prepareForPayment().getOrThrow() is PaymentNavigationPayload.Order)
        vm.viewModelScope.cancel()
    }

    @Test fun `D7 sin permiso de crear ventas, el importe con cliente se cobra como cobro rapido`() = runTest {
        every { permissions.ultimaListaGuardada() } returns setOf("payments:create")
        coEvery { permissions.getPermissions(forceRefresh = true) } returns Result.success(setOf("payments:create"))
        val vm = viewModel()
        vm.addCustomAmount("Servicio", 5_000)
        vm.selectCustomer(cliente())

        assertTrue(vm.prepareForPayment().getOrThrow() is PaymentNavigationPayload.Fast)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any()) }
        vm.viewModelScope.cancel()
    }
}
