package com.jaac.avoqado_tpv.features.checkout.presentation

import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.payment.presentation.components.NO_SE_PUDO_BUSCAR_CLIENTE
import com.jaac.avoqado_tpv.features.payment.presentation.components.SIN_PERMISO_DE_VER_CLIENTES
import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import app.cash.turbine.test
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.ProductCategoryDao
import com.jaac.avoqado_tpv.core.data.local.dao.ProductDao
import com.jaac.avoqado_tpv.core.data.local.mappers.toCategoryEntities
import com.jaac.avoqado_tpv.core.data.local.mappers.toEntities
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.domain.variantes.EntradaDeCatalogo
import com.jaac.avoqado_tpv.features.checkout.sinAutomaticos
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.MosaicShortcut
import com.jaac.avoqado_tpv.features.checkout.domain.model.SavedCart
import com.jaac.avoqado_tpv.features.checkout.domain.repository.MosaicRepository
import com.jaac.avoqado_tpv.features.checkout.domain.repository.SavedCartsRepository
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.PaymentStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductCategory
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import com.jaac.avoqado_tpv.features.ordering.domain.ProductRepository
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.tables.domain.PreciosCambiaronException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/**
 * Follows the TPV ViewModel test pattern documented in MEMORY.md:
 * `UnconfinedTestDispatcher` so init coroutines run eagerly, with
 * `viewModelScope.cancel()` after each test to keep `runTest` from hanging.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CheckoutViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var productRepository: ProductRepository
    private lateinit var customerRepository: CustomerRepository
    private lateinit var orderRepository: OrderRepository
    private lateinit var discountRepository: com.jaac.avoqado_tpv.features.ordering.domain.DiscountRepository
    private lateinit var savedCartsRepository: SavedCartsRepository
    private lateinit var mosaicRepository: MosaicRepository
    private lateinit var secureStorage: SecureStorage
    private lateinit var activeCartState: ActiveCartState
    private lateinit var validateReferralUseCase: com.jaac.avoqado_tpv.features.referrals.domain.usecase.ValidateReferralUseCase
    private lateinit var productDao: ProductDao
    private lateinit var productCategoryDao: ProductCategoryDao
    private lateinit var catalogoGuardado: CatalogoGuardado
    private lateinit var connectionStateManager: ConnectionStateManager
    private lateinit var permisos: PermissionsRepository
    private lateinit var autorizacion: com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente

    private val savedCartsFlow = MutableStateFlow<List<SavedCart>>(emptyList())
    private val shortcutsFlow = MutableStateFlow<List<MosaicShortcut>>(emptyList())

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined // el catálogo guardado se pinta síncrono en las pruebas

        productRepository = mockk(relaxed = true)
        customerRepository = mockk(relaxed = true)
        orderRepository = mockk(relaxed = true)
        discountRepository = mockk(relaxed = true)
        savedCartsRepository = mockk(relaxed = true)
        mosaicRepository = mockk(relaxed = true)
        secureStorage = mockk(relaxed = true)
        activeCartState = ActiveCartState() // real instance — no behavior to mock
        validateReferralUseCase = mockk(relaxed = true)
        productDao = mockk(relaxed = true)
        productCategoryDao = mockk(relaxed = true)
        catalogoGuardado = mockk()
        connectionStateManager = ConnectionStateManager() // real: arranca con red
        permisos = mockk(relaxed = true) { coEvery { hasPermission(any()) } returns true; every { ultimaListaGuardada() } returns setOf("orders:create") }
        autorizacion = mockk()
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.NoHaceFalta

        coEvery { secureStorage.getVenueId() } returns "venue-1"
        coEvery { productDao.getAllProducts(any()) } returns emptyList()
        coEvery { productDao.getProductByCodigo(any(), any()) } returns null
        coEvery { productCategoryDao.getAllCategories(any()) } returns emptyList()
        // El refresco real pasa por CatalogoGuardado → ProductRepository.getProducts: el «servidor» se siembra en el repositorio.
        coEvery { catalogoGuardado.refrescar(any()) } coAnswers { productRepository.getProducts(firstArg()) }
        coEvery { secureStorage.getStaffId() } returns "staff-1"
        coEvery { secureStorage.getStaffName() } returns "María"
        coEvery { productRepository.getProducts(any(), any()) } returns Result.success(emptyList())
        coEvery { productRepository.getCategories(any()) } returns Result.success(emptyList())
        coEvery { savedCartsRepository.observeAll() } returns savedCartsFlow
        coEvery { mosaicRepository.observe(any()) } returns shortcutsFlow
        coEvery { customerRepository.getRecentCustomers(any(), any()) } returns Result.success(emptyList())
        coEvery { customerRepository.searchCustomers(any(), any(), any()) } returns Result.success(emptyList())
    }

    @After
    fun tearDown() {
        soltarMain()
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
    }

    private fun createViewModel(
        ventaSinRed: com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria = com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria(),
    ) = CheckoutViewModel(
        productRepository = productRepository,
        customerRepository = customerRepository,
        orderRepository = orderRepository,
        discountRepository = discountRepository,
        savedCartsRepository = savedCartsRepository,
        mosaicRepository = mosaicRepository,
        activeCartState = activeCartState,
        secureStorage = secureStorage,
        validateReferralUseCase = validateReferralUseCase,
        productDao = productDao,
        productCategoryDao = productCategoryDao,
        catalogoGuardado = catalogoGuardado,
        connectionStateManager = connectionStateManager,
        ventaSinRed = ventaSinRed,
        impresoraDeVentaGuardada = mockk(relaxed = true),
        pendingPaymentDao = mockk(relaxed = true) {
            io.mockk.every { contarVentasGuardadas(any()) } returns kotlinx.coroutines.flow.MutableStateFlow(0)
            io.mockk.every { contarConProblema(any()) } returns kotlinx.coroutines.flow.MutableStateFlow(0)
        },
        autorizacionDeGerente = autorizacion,
        ponAutomaticos = sinAutomaticos(),
        permissionsRepository = permisos,
    )

    private fun fakeProduct(
        id: String = "p-1",
        name: String = "Café",
        priceCents: Int = 5000,
    ) = Product(
        id = id,
        name = name,
        sku = id,
        price = BigDecimal(priceCents).divide(BigDecimal(100)),
        categoryId = "cat-1",
        categoryName = "Bebidas",
        description = null,
        emoji = "☕",
        imageUrl = null,
        available = true,
    )

    @Test
    fun `addCustomAmount adds a CustomAmount line to the cart`() = runTest {
        val viewModel = createViewModel()

        viewModel.addCustomAmount(name = "Servicio", amountCents = 1500)

        val state = viewModel.cartState.value
        assertEquals(1, state.items.size)
        assertTrue(state.items.first().type is CartItemType.CustomAmount)
        assertEquals(1500, state.subtotalCents)
        assertEquals(1, activeCartState.itemCount.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `addCustomAmount with zero or negative is a noop`() = runTest {
        val viewModel = createViewModel()

        viewModel.addCustomAmount("Algo", 0)
        viewModel.addCustomAmount("Algo", -100)

        assertTrue(viewModel.cartState.value.isEmpty)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `addProduct converts BigDecimal price to cents and stores reference`() = runTest {
        val viewModel = createViewModel()

        viewModel.addProduct(fakeProduct(id = "p-7", priceCents = 12000), quantity = 2)

        val state = viewModel.cartState.value
        assertEquals(1, state.items.size)
        val item = state.items.first()
        assertEquals(CartItemType.ProductItem("p-7"), item.type)
        assertEquals(12000, item.unitPriceCents)
        assertEquals(2, item.quantity)
        assertEquals(24000, state.subtotalCents)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `incrementQuantity bumps an existing line by one`() = runTest {
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(priceCents = 5000))
        val itemId = viewModel.cartState.value.items.first().id

        viewModel.incrementQuantity(itemId)

        assertEquals(2, viewModel.cartState.value.items.first().quantity)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `decrementQuantity removes the line when reaching zero`() = runTest {
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct())
        val itemId = viewModel.cartState.value.items.first().id

        viewModel.decrementQuantity(itemId) // 1 → would be 0, line removed

        assertTrue(viewModel.cartState.value.isEmpty)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `removeItem deletes the specified line`() = runTest {
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "a"))
        viewModel.addProduct(fakeProduct(id = "b"))
        val firstId = viewModel.cartState.value.items.first().id

        viewModel.removeItem(firstId)

        assertEquals(1, viewModel.cartState.value.items.size)
        assertEquals(CartItemType.ProductItem("b"), viewModel.cartState.value.items.first().type)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `clearCart wipes state and updates ActiveCartState`() = runTest {
        val viewModel = createViewModel()
        viewModel.addCustomAmount("Item", 5000)
        assertEquals(1, activeCartState.itemCount.value)

        viewModel.clearCart()

        assertTrue(viewModel.cartState.value.isEmpty)
        assertEquals(0, activeCartState.itemCount.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `applyOrderTaxPercent is a no-op in Cobrar V1 — tax is disabled`() = runTest {
        val viewModel = createViewModel()

        // V1 of new Cobrar disables order tax until payment math, receipts,
        // and dashboard totals support it together. Any non-null call
        // is silently ignored — orderTaxPercent stays null regardless of input.
        viewModel.applyOrderTaxPercent(16)
        assertNull(viewModel.cartState.value.orderTaxPercent)

        viewModel.applyOrderTaxPercent(150)
        assertNull(viewModel.cartState.value.orderTaxPercent)

        viewModel.applyOrderTaxPercent(-5)
        assertNull(viewModel.cartState.value.orderTaxPercent)

        viewModel.applyOrderTaxPercent(null)
        assertNull(viewModel.cartState.value.orderTaxPercent)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `applyOrderDiscount stores the discount on the cart state`() = runTest {
        val viewModel = createViewModel()
        val discount = Discount(
            id = "d-1",
            name = "10 por ciento",
            type = DiscountType.PERCENTAGE,
            value = BigDecimal(10),
            scope = DiscountScope.ORDER,
            conditions = null,
            active = true,
            requiresAuthorization = false,
        )

        viewModel.applyOrderDiscount(discount)

        assertEquals(discount, viewModel.cartState.value.orderDiscount)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `setOrderNote stores trimmed non-blank note and clears on blank`() = runTest {
        val viewModel = createViewModel()

        viewModel.setOrderNote("Sin cebolla")
        assertEquals("Sin cebolla", viewModel.cartState.value.orderNote)

        viewModel.setOrderNote("")
        assertNull(viewModel.cartState.value.orderNote)

        viewModel.setOrderNote("   ")
        assertNull(viewModel.cartState.value.orderNote)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `setItemNote sets and clears the note on a specific line`() = runTest {
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct())
        val itemId = viewModel.cartState.value.items.first().id

        viewModel.setItemNote(itemId, "Bien caliente")
        assertEquals("Bien caliente", viewModel.cartState.value.items.first().itemNote)

        viewModel.setItemNote(itemId, "")
        assertNull(viewModel.cartState.value.items.first().itemNote)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `selectStaff stores staff id and name`() = runTest {
        val viewModel = createViewModel()

        viewModel.selectStaff("staff-42", "María")

        assertEquals("staff-42", viewModel.cartState.value.selectedStaffId)
        assertEquals("María", viewModel.cartState.value.selectedStaffName)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `saveCurrentCart returns false when cart is empty`() = runTest {
        val viewModel = createViewModel()

        val saved = viewModel.saveCurrentCart()

        assertFalse(saved)
        coVerify(exactly = 0) { savedCartsRepository.save(any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `saveCurrentCart persists a snapshot when cart has items`() = runTest {
        val viewModel = createViewModel()
        viewModel.addCustomAmount("Algo", 5000)

        val saved = viewModel.saveCurrentCart(name = "Mesa 3 set aside")

        assertTrue(saved)
        coVerify(exactly = 1) {
            savedCartsRepository.save(match { it.name == "Mesa 3 set aside" && it.items.size == 1 })
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `refreshProducts fetches both products and categories`() = runTest {
        val viewModel = createViewModel()

        // init already triggers refreshProducts once
        coVerify(atLeast = 1) { productRepository.getProducts("venue-1", null) }
        coVerify(atLeast = 1) { productRepository.getCategories("venue-1") }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `updateSearchQuery filters products by name and sku`() = runTest {
        // Seed cached products via direct repository mock before VM construction
        coEvery { productRepository.getProducts(any(), any()) } returns Result.success(
            listOf(
                fakeProduct(id = "p-1", name = "Café Americano"),
                fakeProduct(id = "p-2", name = "Latte"),
                fakeProduct(id = "p-3", name = "Té verde"),
            ),
        )
        val viewModel = createViewModel()

        // searchResults uses SharingStarted.Lazily — it only starts emitting when
        // a collector subscribes. Use Turbine to subscribe and inspect emissions.
        viewModel.searchResults.test {
            // First emission: full list (empty query)
            assertEquals(3, awaitItem().size)

            viewModel.updateSearchQuery("caf")
            val filtered = awaitItem()
            assertEquals(1, filtered.size)
            // searchResults ahora trae entradas de catálogo (familia o producto suelto); sin familias, cada una es un producto suelto.
            assertEquals("p-1", (filtered.first() as EntradaDeCatalogo.Suelto<Product>).producto.id)

            viewModel.updateSearchQuery("")
            assertEquals(3, awaitItem().size)

            cancelAndIgnoreRemainingEvents()
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `findProductByBarcode invokes callback with product on success`() = runTest {
        coEvery { productRepository.getProductByBarcode("venue-1", "1234") } returns
            Result.success(fakeProduct(id = "by-barcode"))
        val viewModel = createViewModel()

        var captured: Product? = null
        var delGuardado: Boolean? = null
        viewModel.findProductByBarcode("1234") { p, guardado -> captured = p; delGuardado = guardado }

        assertNotNull(captured)
        assertEquals("by-barcode", captured?.id)
        assertEquals(false, delGuardado)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `findProductByBarcode returns null when repo fails and the saved catalog has no match`() = runTest {
        coEvery { productRepository.getProductByBarcode("venue-1", "9999") } returns
            Result.failure(RuntimeException("timeout"))
        val viewModel = createViewModel()

        var captured: Product? = fakeProduct() // sentinel non-null
        var delGuardado: Boolean? = null
        viewModel.findProductByBarcode("9999") { p, guardado -> captured = p; delGuardado = guardado }

        assertNull(captured)
        // La red falló: se buscó en el catálogo guardado y la pantalla lo dice («No está en el catálogo guardado»).
        assertEquals(true, delGuardado)
        coVerify(exactly = 1) { productDao.getProductByCodigo("venue-1", "9999") }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `addProduct ignores non-positive quantity`() = runTest {
        val viewModel = createViewModel()

        viewModel.addProduct(fakeProduct(), quantity = 0)
        viewModel.addProduct(fakeProduct(), quantity = -1)

        assertTrue(viewModel.cartState.value.isEmpty)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `assignShortcut creates a new shortcut at the given position`() = runTest {
        val viewModel = createViewModel()

        viewModel.assignShortcut(fakeProduct(id = "p-9", name = "Café"), position = 2)

        coVerify(exactly = 1) {
            mosaicRepository.upsert(
                match { it.productId == "p-9" && it.position == 2 && it.label == "Café" && it.venueId == "venue-1" },
            )
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `assignShortcut preserves existing id when overwriting a slot`() = runTest {
        // Stub the synchronous repo getter — that's the source-of-truth
        // assignShortcut uses to look up an existing slot.
        coEvery { mosaicRepository.get("venue-1") } returns listOf(
            MosaicShortcut(
                id = "existing-id",
                venueId = "venue-1",
                productId = "old-product",
                position = 0,
                label = "Old",
            ),
        )
        val viewModel = createViewModel()

        viewModel.assignShortcut(fakeProduct(id = "new-product", name = "New"), position = 0)

        coVerify(exactly = 1) {
            mosaicRepository.upsert(
                match { it.id == "existing-id" && it.productId == "new-product" && it.label == "New" },
            )
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `removeShortcut delegates to repository`() = runTest {
        val viewModel = createViewModel()

        viewModel.removeShortcut("shortcut-7")

        coVerify(exactly = 1) { mosaicRepository.delete("shortcut-7") }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `addShortcutToCart adds the underlying product when it exists in cache`() = runTest {
        coEvery { productRepository.getProducts(any(), any()) } returns Result.success(
            listOf(fakeProduct(id = "p-3", name = "Latte", priceCents = 6500)),
        )
        val viewModel = createViewModel()
        val shortcut = MosaicShortcut(
            id = "s-1",
            venueId = "venue-1",
            productId = "p-3",
            position = 0,
            label = "Latte",
        )

        viewModel.addShortcutToCart(shortcut)

        assertEquals(1, viewModel.cartState.value.items.size)
        assertEquals(6500, viewModel.cartState.value.subtotalCents)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cart state pre-seeds staff from SecureStorage at construction`() = runTest {
        val viewModel = createViewModel()

        assertEquals("staff-1", viewModel.cartState.value.selectedStaffId)
        assertEquals("María", viewModel.cartState.value.selectedStaffName)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `selectCustomer updates selectedCustomer flow`() = runTest {
        val viewModel = createViewModel()
        val customer = fakeCustomer(id = "c-1", firstName = "Ana", phone = "5551234567")

        viewModel.selectCustomer(customer)

        assertEquals(customer, viewModel.selectedCustomer.value)

        viewModel.selectCustomer(null)
        assertNull(viewModel.selectedCustomer.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `loadRecentCustomers fetches from repo when results are empty`() = runTest {
        coEvery { customerRepository.getRecentCustomers("venue-1", any()) } returns
            Result.success(listOf(fakeCustomer(id = "c-1", firstName = "Ana", phone = "555")))
        val viewModel = createViewModel()

        viewModel.loadRecentCustomers()

        assertEquals(1, viewModel.customerResults.value.size)
        assertEquals("c-1", viewModel.customerResults.value.first().id)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `updateCustomerSearchQuery delegates to searchCustomers when length is at least 2`() = runTest {
        coEvery { customerRepository.searchCustomers("venue-1", "An", any()) } returns
            Result.success(listOf(fakeCustomer(id = "c-2", firstName = "Andrea", phone = "555")))
        val viewModel = createViewModel()

        viewModel.updateCustomerSearchQuery("An")

        coVerify(exactly = 1) { customerRepository.searchCustomers("venue-1", "An", any()) }
        assertEquals("c-2", viewModel.customerResults.value.first().id)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `updateCustomerSearchQuery falls back to recent customers below 2 chars`() = runTest {
        coEvery { customerRepository.getRecentCustomers("venue-1", any()) } returns
            Result.success(emptyList())
        val viewModel = createViewModel()

        viewModel.updateCustomerSearchQuery("A")

        coVerify(atLeast = 1) { customerRepository.getRecentCustomers("venue-1", any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `clearCustomerSearch resets query and results`() = runTest {
        coEvery { customerRepository.getRecentCustomers(any(), any()) } returns
            Result.success(listOf(fakeCustomer(id = "c-3", firstName = "Berta", phone = "555")))
        val viewModel = createViewModel()
        viewModel.loadRecentCustomers()
        viewModel.updateCustomerSearchQuery("Berta")

        viewModel.clearCustomerSearch()

        assertEquals("", viewModel.customerSearchQuery.value)
        assertTrue(viewModel.customerResults.value.isEmpty())

        viewModel.viewModelScope.cancel()
    }

    // hz:2d85d6fc:D13: con el servidor sin contestar, la hoja decía «Sin resultados», como si la clienta no estuviera registrada.
    @Test
    fun `una busqueda de cliente que falla lo dice, y Reintentar repite lo escrito`() = runTest {
        coEvery { customerRepository.searchCustomers("venue-1", "Lupita", any()) } returns
            Result.failure(java.net.SocketTimeoutException("timeout"))
        val viewModel = createViewModel()

        viewModel.updateCustomerSearchQuery("Lupita")
        assertEquals(NO_SE_PUDO_BUSCAR_CLIENTE, viewModel.falloBusquedaDeClientes.value)
        assertFalse(viewModel.isSearchingCustomers.value)

        coEvery { customerRepository.searchCustomers("venue-1", "Lupita", any()) } returns
            Result.success(listOf(fakeCustomer(id = "c-9", firstName = "Lupita", phone = "555")))
        viewModel.reintentarBusquedaDeClientes()
        assertNull(viewModel.falloBusquedaDeClientes.value)
        assertEquals("c-9", viewModel.customerResults.value.single().id)

        viewModel.viewModelScope.cancel()
    }

    // Sin el permiso «ver clientes» también decía «Sin resultados», y «revisa la conexión» sería falso.
    @Test
    fun `sin permiso de ver clientes se dice eso, no que falle la conexion`() = runTest {
        coEvery { customerRepository.searchCustomers("venue-1", "Lupita", any()) } returns
            Result.failure(BackendHttpException(403, "HTTP 403"))
        val viewModel = createViewModel()

        viewModel.updateCustomerSearchQuery("Lupita")
        assertEquals(SIN_PERMISO_DE_VER_CLIENTES, viewModel.falloBusquedaDeClientes.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `los recientes que fallan tambien lo dicen, y una lista vacia de verdad no`() = runTest {
        coEvery { customerRepository.getRecentCustomers("venue-1", any()) } returns Result.failure(java.io.IOException("sin respuesta"))
        val viewModel = createViewModel()

        viewModel.loadRecentCustomers()
        assertEquals(NO_SE_PUDO_BUSCAR_CLIENTE, viewModel.falloBusquedaDeClientes.value)

        viewModel.updateCustomerSearchQuery("Nadie") // el servidor contesta que no hay nadie
        assertNull(viewModel.falloBusquedaDeClientes.value)
        assertTrue(viewModel.customerResults.value.isEmpty())

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `si la red se cae a media busqueda tampoco dice que no existe`() = runTest {
        coEvery { customerRepository.getRecentCustomers("venue-1", any()) } returns
            Result.success(listOf(fakeCustomer(id = "c-1", firstName = "Nadia", phone = "555")))
        val respuesta = CompletableDeferred<Result<List<Customer>>>()
        coEvery { customerRepository.searchCustomers("venue-1", "Lupita", any()) } coAnswers { respuesta.await() }
        val viewModel = createViewModel()

        viewModel.loadRecentCustomers()
        assertEquals("Nadia", viewModel.customerResults.value.single().firstName)
        viewModel.updateCustomerSearchQuery("Lupita")
        connectionStateManager.setInternetConnected(false)
        respuesta.complete(Result.success(emptyList()))
        assertEquals(NO_SE_PUDO_BUSCAR_CLIENTE, viewModel.falloBusquedaDeClientes.value)
        assertTrue("los recientes no son la respuesta de «Lupita»", viewModel.customerResults.value.isEmpty())

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cerrar la hoja corta la busqueda, y lo que llega tarde no cae en la siguiente`() = runTest {
        val respuesta = CompletableDeferred<Result<List<Customer>>>()
        coEvery { customerRepository.searchCustomers("venue-1", "Lupita", any()) } coAnswers { respuesta.await() }
        val viewModel = createViewModel()

        viewModel.updateCustomerSearchQuery("Lupita")
        assertTrue(viewModel.isSearchingCustomers.value)
        viewModel.clearCustomerSearch()
        assertFalse(viewModel.isSearchingCustomers.value)
        respuesta.complete(Result.failure(java.net.SocketTimeoutException("timeout")))
        assertNull(viewModel.falloBusquedaDeClientes.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `prepareForPayment returns Fast when cart has only custom amounts`() = runTest {
        val viewModel = createViewModel()
        viewModel.addCustomAmount("Servicio", amountCents = 15000)

        val result = viewModel.prepareForPayment()

        assertTrue(result.isSuccess)
        val payload = result.getOrThrow()
        assertTrue(payload is PaymentNavigationPayload.Fast)
        assertEquals("150.0", payload.amountPesosString)
        coVerify(exactly = 0) { orderRepository.createOrder(any(), any(), any(), any(), any(), any(), any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `prepareForPayment returns Order with orderId when cart has product items`() = runTest {
        val fakeOrderWithItems = fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1)
        coEvery {
            orderRepository.createOrderWithItems("venue-1", any())
        } returns Result.success(fakeOrderWithItems)

        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 2)

        val result = viewModel.prepareForPayment()

        assertTrue(result.isSuccess)
        val payload = result.getOrThrow()
        assertTrue(payload is PaymentNavigationPayload.Order)
        payload as PaymentNavigationPayload.Order
        assertEquals("ord-1", payload.orderId)
        assertEquals("T-001", payload.orderNumber)
        assertFalse(payload.wasPayLaterOrder)
        coVerify(exactly = 1) {
            orderRepository.createOrderWithItems(
                "venue-1",
                match { req ->
                    req.items.size == 1 &&
                        req.items.first().productId == "p-1" &&
                        req.items.first().quantity == 2
                },
            )
        }

        viewModel.viewModelScope.cancel()
    }

    // hz:5fad4f26:D9: «Verde ×2» de $10 en unos tacos de $50 viaja con el id repetido a /tpv/.../orders/with-items (el SERVIDOR lo
    // cobra cada vez) y el subtotal y el total que manda la terminal ya lo cuentan dos veces: los dos lados cuadran.
    @Test
    fun `prepareForPayment sends a repeated extra once per pick and counts it in the totals`() = runTest {
        coEvery { orderRepository.createOrderWithItems("venue-1", any()) } returns
            Result.success(fakeOrder(id = "ord-3", orderNumber = "T-003", version = 1))
        val verde = com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier("g-salsas", "Salsas", "m-verde", "Verde", 1000)

        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000), modifiers = listOf(verde, verde))

        assertTrue(viewModel.prepareForPayment().isSuccess)
        coVerify(exactly = 1) {
            orderRepository.createOrderWithItems(
                "venue-1",
                match { req ->
                    req.items.single().modifierIds == listOf("m-verde", "m-verde") &&
                        req.subtotal.compareTo(BigDecimal("70.00")) == 0 &&
                        req.total.compareTo(BigDecimal("70.00")) == 0
                },
            )
        }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `prepareForPayment with mixed cart sends both products and custom items in single call`() = runTest {
        // New TPV /tpv/.../orders/with-items endpoint accepts catalog-less
        // items (productId=null + name + unitPrice) so mixed carts are now
        // persisted faithfully on the backend with both products AND custom
        // amounts as line items — no more "phantom propina" on the receipt.
        val fakeOrderWithItems = fakeOrder(id = "ord-2", orderNumber = "T-002", version = 1)
        coEvery {
            orderRepository.createOrderWithItems(any(), any())
        } returns Result.success(fakeOrderWithItems)

        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
        viewModel.addCustomAmount("Otro importe", amountCents = 2500)

        val result = viewModel.prepareForPayment()

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) {
            orderRepository.createOrderWithItems(
                any(),
                match { req ->
                    req.items.size == 2 &&
                        req.items.any { it.productId == "p-1" } &&
                        req.items.any { it.productId == null && it.name == "Otro importe" }
                },
            )
        }
        // Legacy 2-call path must NOT be invoked anymore.
        coVerify(exactly = 0) { orderRepository.createOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { orderRepository.addItemsToOrder(any(), any(), any(), any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    // ── hz:2790c379:D3: el dueño cambia un precio con el producto ya en la cuenta ──────────────────────────────────────────────

    private val LECHE = com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier("g-leches", "Leches", "m-avena", "Avena", 1000)
    private fun cafeDelMenu(priceCents: Int) = fakeProduct(id = "p-1", priceCents = priceCents).copy(catalogAt = "2026-12-29T10:00:00.000Z")
    private fun cambio(extra: String?, visto: Long, hoy: Long, catalogAt: String = "2026-12-29T10:00:00.000Z") =
        com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio("p-1", "Café", extra, visto, hoy, catalogAt)

    @Test
    fun `cada producto viaja con el precio que vio el cliente y la hora de su menu, y un importe tecleado no`() = runTest {
        val pedido = slot<com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedido)) } returns
            Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1))
        val vm = createViewModel()
        vm.addProduct(cafeDelMenu(6900), modifiers = listOf(LECHE))
        vm.addProduct(fakeProduct(id = "p-viejo", priceCents = 5000)) // un SERVIDOR que no manda la hora del menú: como antes
        vm.addCustomAmount("Otro importe", amountCents = 2500)

        assertTrue(vm.prepareForPayment().isSuccess)

        val (cafe, sinHora, importe) = pedido.captured.items
        assertEquals(6900, cafe.displayedUnitPrice)
        assertEquals("2026-12-29T10:00:00.000Z", cafe.catalogAt)
        assertEquals(mapOf("m-avena" to 1000), cafe.displayedModifierPrices)
        for (renglon in listOf(sinHora, importe)) {
            assertNull(renglon.displayedUnitPrice)
            assertNull(renglon.catalogAt)
            assertNull(renglon.displayedModifierPrices)
        }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `si el precio bajo, la cuenta queda con el nuevo, se dice cual fue y el siguiente Cobrar es la misma venta`() = runTest {
        val pedidos = mutableListOf<com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedidos)) } returnsMany listOf(
            Result.failure(PreciosCambiaronException(listOf(cambio(null, 6900, 5000), cambio("m-avena", 1000, 800)))),
            Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1)),
        )
        val vm = createViewModel()
        vm.addProduct(cafeDelMenu(6900), quantity = 2, modifiers = listOf(LECHE))
        vm.addCustomAmount("Otro importe", amountCents = 6900) // vale lo mismo, pero lo tecleó la cajera

        val fallo = vm.prepareForPayment().exceptionOrNull()!!

        assertEquals(
            "Café bajó de precio: ahora cuesta ${'$'}50.00.\nUn extra de Café bajó de precio: ahora cuesta ${'$'}8.00.\n" +
                "Revisa el total y toca «Cobrar» otra vez.",
            com.jaac.avoqado_tpv.features.checkout.domain.textoDelErrorParaElCajero(fallo, "otro"),
        )
        assertEquals(5800 * 2 + 6900, vm.cartState.value.totalCents)

        assertTrue(vm.prepareForPayment().isSuccess)
        assertEquals(5000, pedidos[1].items[0].displayedUnitPrice)
        assertEquals(mapOf("m-avena" to 800), pedidos[1].items[0].displayedModifierPrices)
        assertEquals(0, pedidos[1].total.compareTo(BigDecimal("185.00")))
        // Codex r1 #2: con la misma llave, si el primer envío todavía andaba por ahí, el SERVIDOR devuelve ésa y no nace otra cuenta.
        assertEquals(pedidos[0].externalId, pedidos[1].externalId)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `solo cambia el renglon del menu que dijo el SERVIDOR, aunque otro muestre el mismo precio`() = runTest {
        val DE_HACE_4_DIAS = "2026-12-25T10:00:00.000Z"
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.failure(
            PreciosCambiaronException(listOf(cambio(null, 5000, 6000, DE_HACE_4_DIAS), cambio("m-avena", 1000, 1200, DE_HACE_4_DIAS))),
        )
        val vm = createViewModel()
        vm.addProduct(cafeDelMenu(5000).copy(catalogAt = DE_HACE_4_DIAS), modifiers = listOf(LECHE))
        vm.addProduct(cafeDelMenu(5000), modifiers = listOf(LECHE))

        assertTrue(vm.prepareForPayment().isFailure)

        val precios = vm.cartState.value.items.map { it.unitPriceCents to it.selectedModifiers.single().priceInCents }
        assertEquals(listOf(6000 to 1200, 5000 to 1000), precios)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `la cuenta corregida queda en el aparato - si se apaga antes del segundo toque, vuelve con el precio de hoy y su llave`() = runTest {
        val pedidos = mutableListOf<com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedidos)) } returnsMany listOf(
            Result.failure(PreciosCambiaronException(listOf(cambio(null, 8000, 5000)))),
            Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1)),
        )
        val aparato = com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria()
        val antes = createViewModel(aparato)
        antes.addProduct(cafeDelMenu(8000))
        assertTrue(antes.prepareForPayment().isFailure)
        antes.viewModelScope.cancel()

        activeCartState = ActiveCartState()
        val reabierta = createViewModel(aparato)

        assertEquals(5000, reabierta.cartState.first { !it.isEmpty }.totalCents)
        assertTrue(reabierta.prepareForPayment().isSuccess)
        assertEquals(pedidos[0].externalId, pedidos[1].externalId)
        reabierta.viewModelScope.cancel()
    }

    @Test
    fun `al cambiar un precio se pone al dia el menu, y Pagar despues lo dice con su nombre`() = runTest {
        val aparato = com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria()
        val vm = createViewModel(aparato)
        vm.selectCustomer(fakeCustomer(id = "c-1"))
        vm.addProduct(cafeDelMenu(6900))
        coEvery { productRepository.getProducts(any(), any()) } returns Result.success(listOf(cafeDelMenu(5000)))
        coEvery { orderRepository.createOrderWithItems(any(), any()) } answers {
            aparato.guardarCarritoFalla = true // vuelve corregida al regresar al carrito, sin una segunda escritura (Codex código r2 #3)
            Result.failure(PreciosCambiaronException(listOf(cambio(null, 6900, 5000))))
        }

        val fallo = vm.createPayLaterOrder().exceptionOrNull()!!

        assertTrue(fallo.message!!.endsWith("Revisa el total y toca «Confirmar Pagar después» otra vez."))
        assertEquals(0, vm.products.first { it.isNotEmpty() }.single().price.compareTo(BigDecimal("50.00")))
        // hz:ec8ddb18:D3: el SERVIDOR no creó nada, así que la venta corregida vive en el carrito y no se queda otra por subir.
        assertEquals(5000, vm.cartState.value.totalCents)
        assertEquals(5000, aparato.carritos["venue-1"]!!.cart.totalCents)
        assertTrue(aparato.cuentasPorSubir.value.isEmpty())
        val llave = aparato.carritos["venue-1"]!!.llave

        aparato.guardarCarritoFalla = false
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1))
        assertTrue(vm.createPayLaterOrder().isSuccess)
        coVerify(exactly = 2) { orderRepository.createOrderWithItems(any(), match { it.externalId == llave }) }
        assertTrue(aparato.carritos.isEmpty() && aparato.cuentasPorSubir.value.isEmpty())
        vm.viewModelScope.cancel()
    }

    // ── D36 (hz:e82938e1:D36): la venta declara su intención y «Cobrar»/«Pagar después» comparten la llave ──────────────────────

    @Test
    fun `D36 Cobrar declara la venta para cobrarse en el momento (payLater false)`() = runTest {
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns
            Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1))
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)

        assertTrue(vm.prepareForPayment().isSuccess)

        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", match { it.payLater == false }) }
        vm.viewModelScope.cancel()
    }

    // hz:0dc01bdd:D2: el carrito dice «En el local» y la venta se guardaba «Para llevar»: así salía en los reportes del dueño.
    @Test
    fun `Cobrar guarda la venta En el local, como dice el carrito`() = runTest {
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns
            Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1))
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)

        assertTrue(vm.prepareForPayment().isSuccess)

        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", match { it.orderType == OrderType.DINE_IN }) }
        vm.viewModelScope.cancel()
    }

    // hz:0dc01bdd:D3 · Lo que la cajera elige en la hoja es lo que se guarda, y la venta que sigue empieza de cero.
    @Test
    fun `cada tipo elegido viaja en la venta, y tras cobrar vuelve a En el local`() = runTest {
        for (tipo in OrderType.entries) {
            coEvery { orderRepository.createOrderWithItems(any(), any()) } returns
                Result.success(fakeOrder(id = "ord-1", orderNumber = "T-001", version = 1))
            val vm = createViewModel()
            vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
            vm.setOrderType(tipo)

            assertTrue(vm.prepareForPayment().isSuccess)

            coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", match { it.orderType == tipo && it.payLater == false }) }
            vm.clearCart() // lo que hace la pantalla al terminar el cobro
            assertEquals(OrderType.DINE_IN, vm.cartState.value.orderType)
            io.mockk.clearMocks(orderRepository, answers = false)
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `cambiar el tipo no hace otra venta - la misma llave, con lo ultimo elegido`() = runTest {
        val pedidos = mutableListOf<com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedidos)) } returns
            Result.failure(com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(500, "no", "no"))
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)

        vm.prepareForPayment()
        vm.setOrderType(OrderType.TAKEOUT)
        vm.prepareForPayment()

        assertEquals(listOf(OrderType.DINE_IN, OrderType.TAKEOUT), pedidos.map { it.orderType })
        assertEquals(pedidos[0].externalId, pedidos[1].externalId) // si la primera sí se creó, el SERVIDOR le corrige el tipo
        vm.addProduct(fakeProduct(id = "p-2", priceCents = 3000), quantity = 1)
        vm.prepareForPayment()
        assertNotEquals("otros productos sí son otra venta", pedidos[1].externalId, pedidos[2].externalId)
        vm.viewModelScope.cancel()
    }

    // Codex terminal r1 #2: el cliente se arrepintió, la cajera quitó lo último y «Recoger» se le pegaba al que sigue.
    @Test
    fun `quitar el ultimo renglon regresa a En el local, con el menos y con el bote`() = runTest {
        for (quitar in listOf<CheckoutViewModel.(String) -> Unit>({ decrementQuantity(it) }, { removeItem(it) })) {
            val vm = createViewModel()
            vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
            vm.setOrderType(OrderType.PICKUP)

            vm.quitar(vm.cartState.value.items.single().id)
            vm.addProduct(fakeProduct(id = "p-2", priceCents = 3000), quantity = 1)

            assertEquals(OrderType.DINE_IN, vm.cartState.value.tipoDelPedido)
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `quitar un renglon y que quede otro no mueve lo elegido`() = runTest {
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
        vm.addProduct(fakeProduct(id = "p-2", priceCents = 3000), quantity = 2)
        vm.setOrderType(OrderType.PICKUP)

        vm.removeItem(vm.cartState.value.items.first().id)
        vm.decrementQuantity(vm.cartState.value.items.single().id)

        assertEquals(OrderType.PICKUP, vm.cartState.value.tipoDelPedido)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `el tipo se ofrece donde se vende comida o hay duda, no en una estetica ni en una tienda de ropa`() = runTest {
        val vm = createViewModel()
        for ((giro, ofrece) in listOf(
            "RESTAURANT" to true, "CAFE" to true, "CONVENIENCE_STORE" to true, "OTHER" to true, null to true, "GIRO_NUEVO" to true,
            "SALON" to false, "CLOTHING" to false, "CLINIC" to false, " fitness " to false,
        )) {
            every { secureStorage.getVenueType() } returns giro
            assertEquals("giro $giro", ofrece, vm.ofreceTipoDePedido)
        }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `D36 Pagar despues declara la cuenta abierta a proposito (payLater true)`() = runTest {
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns
            Result.success(fakeOrder(id = "ord-2", orderNumber = "T-002", version = 1))
        val vm = createViewModel()
        vm.selectCustomer(fakeCustomer(id = "c-1"))
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)

        assertTrue(vm.createPayLaterOrder().isSuccess)

        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", match { it.payLater == true }) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `D36 Cobrar que fallo y luego Pagar despues con el mismo carrito usan la MISMA llave (una sola venta)`() = runTest {
        // Codex D36 r1 #3: si la intención entrara en la huella, una creación que SÍ llegó (respuesta perdida) más el «Pagar después»
        // dejarían DOS ventas. Con la misma llave, el SERVIDOR devuelve la primera y la marca como «Pagar después».
        val pedidos = mutableListOf<com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedidos)) } returnsMany listOf(
            Result.failure(Exception("rechazo del servidor")),
            Result.success(fakeOrder(id = "ord-3", orderNumber = "T-003", version = 1)),
        )
        val vm = createViewModel()
        vm.selectCustomer(fakeCustomer(id = "c-1"))
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)

        assertTrue(vm.prepareForPayment().isFailure)
        assertTrue(vm.createPayLaterOrder().isSuccess)

        assertEquals(2, pedidos.size)
        assertEquals(false, pedidos[0].payLater)
        assertEquals(true, pedidos[1].payLater)
        assertEquals(pedidos[0].externalId, pedidos[1].externalId)
        vm.viewModelScope.cancel()
    }

    private val VENTA_EN_DUDA = "No pudimos confirmar la venta. Revisa las órdenes antes de volver a cobrar"

    private fun carritoConCortesia(vm: CheckoutViewModel) {
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
        vm.applyCortesiaToItem(vm.cartState.value.items.first().id, "Cliente frecuente")
    }

    @Test
    fun `linea_de_cortesia_sin_permiso_pide_pin_y_manda_token`() = runTest {
        coEvery { permisos.hasPermission(any()) } returns false // la cajera NO tiene tpv-orders:comp
        coEvery { autorizacion.paraCortesia("venue-1", "Para cobrar con cortesía", false) } returns Autorizacion.ConPin("tok-1")
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns Result.success(fakeOrder())
        val vm = createViewModel()
        carritoConCortesia(vm)

        assertTrue(vm.cartState.value.items.first().isCortesia)
        assertTrue(vm.prepareForPayment().isSuccess)

        coVerify(exactly = 1) { autorizacion.paraCortesia("venue-1", "Para cobrar con cortesía", false) }
        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", any(), "tok-1") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `descuento_manual_que_deja_productos_en_cero_pide_pin`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.ConPin("tok-2")
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns Result.success(fakeOrder())
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
        vm.applyManualOrderDiscount(5000, "Todo")

        assertTrue(vm.prepareForPayment().isSuccess)

        coVerify(exactly = 1) { autorizacion.paraCortesia("venue-1", "Para cobrar con cortesía", false) }
        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", any(), "tok-2") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `venta_sin_cortesia_no_pide_pin`() = runTest {
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns Result.success(fakeOrder())
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
        vm.applyManualOrderDiscount(1000, "Poquito")

        assertTrue(vm.prepareForPayment().isSuccess)

        coVerify(exactly = 0) { autorizacion.paraCortesia(any(), any(), any()) }
        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", any(), null) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `cancelado_devuelve_failure_Cortesia_sin_autorizar_y_no_crea_la_orden`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.Cancelada
        val vm = createViewModel()
        carritoConCortesia(vm)

        val r = vm.prepareForPayment()

        assertEquals("Cortesía sin autorizar", r.exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `negada_devuelve_failure_con_su_texto_y_no_crea_la_orden`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.Negada("Esta cortesía la da un gerente con su sesión")
        val vm = createViewModel()
        carritoConCortesia(vm)

        val r = vm.prepareForPayment()

        assertEquals("Esta cortesía la da un gerente con su sesión", r.exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `403_orders_comp_reintenta_una_vez_con_pin_forzado`() = runTest {
        coEvery { autorizacion.paraCortesia("venue-1", any(), false) } returns Autorizacion.NoHaceFalta
        coEvery { autorizacion.paraCortesia("venue-1", any(), true) } returns Autorizacion.ConPin("tok-3")
        val pedidos = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedidos), null) } returns
            Result.failure(PermisoRequeridoException("orders:comp", true, "x"))
        coEvery { orderRepository.createOrderWithItems(any(), capture(pedidos), "tok-3") } returns Result.success(fakeOrder())
        val vm = createViewModel()
        carritoConCortesia(vm)

        assertTrue(vm.prepareForPayment().isSuccess)

        coVerify(exactly = 1) { autorizacion.paraCortesia("venue-1", any(), true) }
        assertEquals(2, pedidos.size)
        assertEquals(pedidos[0], pedidos[1]) // la MISMA venta: mismo externalId
        vm.viewModelScope.cancel()
    }

    @Test
    fun `segundo_403_no_hace_bucle`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.ConPin("tok-4")
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns
            Result.failure(PermisoRequeridoException("orders:comp", true, "x"))
        val vm = createViewModel()
        carritoConCortesia(vm)

        val r = vm.prepareForPayment()

        assertEquals("Esta cortesía la da un gerente con su sesión", r.exceptionOrNull()?.message)
        coVerify(exactly = 2) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `con token y sin red no se encola y falla con el texto de volver a cobrar`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.ConPin("tok-5")
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red")))
        val vm = createViewModel()
        carritoConCortesia(vm)

        val r = vm.prepareForPayment()

        assertEquals("No pudimos confirmar la venta. Toca Cobrar otra vez", r.exceptionOrNull()?.message)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `tras un intento con token en duda, cancelar el PIN en el reintento dice no confirmada`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returnsMany
            listOf(Autorizacion.ConPin("tok-7"), Autorizacion.Cancelada)
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red")))
        val vm = createViewModel()
        carritoConCortesia(vm)

        assertEquals("No pudimos confirmar la venta. Toca Cobrar otra vez", vm.prepareForPayment().exceptionOrNull()?.message)
        // Mismo carrito = misma llave, que ya salió: la orden pudo crearse, así que "sin autorizar" mentiría.
        assertEquals(VENTA_EN_DUDA, vm.prepareForPayment().exceptionOrNull()?.message)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `token gastado - 403 con token y PIN forzado cancelado dice no confirmada`() = runTest {
        // La respuesta del primer envío se perdió y el reenvío llegó con el token ya gastado: la orden pudo crearse.
        coEvery { autorizacion.paraCortesia(any(), any(), false) } returns Autorizacion.ConPin("tok-8")
        coEvery { autorizacion.paraCortesia(any(), any(), true) } returns Autorizacion.Cancelada
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns
            Result.failure(PermisoRequeridoException("orders:comp", true, "x"))
        val vm = createViewModel()
        carritoConCortesia(vm)

        assertEquals(VENTA_EN_DUDA, vm.prepareForPayment().exceptionOrNull()?.message)
        coVerify(exactly = 1) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    private fun marca(vm: CheckoutViewModel, campo: String): Any? =
        CheckoutViewModel::class.java.getDeclaredField(campo).apply { isAccessible = true }.get(vm)

    @Test
    fun `100 envios fallidos editando el carrito no acumulan llaves - una sola marca de la venta actual`() = runTest {
        val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems(any(), capture(enviados), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(422, "Producto archivado", "Producto archivado"))
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)

        repeat(100) {
            assertTrue(vm.prepareForPayment().isFailure)
            vm.incrementQuantity(vm.cartState.value.items.first().id) // editar = llave nueva
        }

        assertEquals(100, enviados.map { it.externalId }.toSet().size)
        assertEquals(enviados.last().externalId, marca(vm, "llaveMandada")) // sólo la última, nunca un acumulado
        assertNull(marca(vm, "llaveRecuperada"))
        vm.clearCart()
        assertNull(marca(vm, "llaveMandada"))
        vm.viewModelScope.cancel()
    }

    @Test
    fun `con permiso la cortesia no cambia - tras un fallo el reintento crea la orden sin PIN`() = runTest {
        // autorizacion: NoHaceFalta (default)
        val error422 = com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(422, "Producto archivado", "Producto archivado")
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returnsMany listOf(Result.failure(error422), Result.success(fakeOrder()))
        val vm = createViewModel()
        carritoConCortesia(vm)

        assertEquals(error422, vm.prepareForPayment().exceptionOrNull())
        assertTrue(vm.prepareForPayment().isSuccess)
        coVerify(exactly = 2) { orderRepository.createOrderWithItems("venue-1", any(), null) }
        coVerify(exactly = 0) { autorizacion.paraCortesia(any(), any(), true) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `si el coordinador truena no se puede autorizar la cortesia`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } throws IllegalStateException("boom")
        val vm = createViewModel()
        carritoConCortesia(vm)

        val r = vm.prepareForPayment()

        assertEquals("No se pudo autorizar la cortesía", r.exceptionOrNull()?.message)
        coVerify(exactly = 0) { orderRepository.createOrderWithItems(any(), any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `pagar despues con cortesia pide el PIN y manda el token`() = runTest {
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.ConPin("tok-6")
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns Result.success(fakeOrder())
        val vm = createViewModel()
        vm.addProduct(fakeProduct(id = "p-1", priceCents = 5000), quantity = 1)
        vm.addProduct(fakeProduct(id = "p-2", priceCents = 3000), quantity = 1)
        vm.applyCortesiaToItem(vm.cartState.value.items.first().id, "Cliente frecuente")
        vm.selectCustomer(fakeCustomer(id = "c-1"))

        assertTrue(vm.createPayLaterOrder().isSuccess)

        coVerify(exactly = 1) { orderRepository.createOrderWithItems("venue-1", any(), "tok-6") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `prepareForPayment fails when cart is empty`() = runTest {
        val viewModel = createViewModel()

        val result = viewModel.prepareForPayment()

        assertTrue(result.isFailure)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `createPayLaterOrder fails when no customer is selected`() = runTest {
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(), quantity = 1)

        val result = viewModel.createPayLaterOrder()

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { orderRepository.createOrder(any(), any(), any(), any(), any(), any(), any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `createPayLaterOrder succeeds with cart of custom amounts when customer is selected`() = runTest {
        // Pay-later doesn't require catalog products specifically — any
        // non-empty cart with a customer + non-zero total is valid. The
        // operator might legitimately give credit on a "$50 service" custom
        // line and need to record who owes it.
        val fakeOrder = fakeOrder(id = "ord-pl", orderNumber = "T-PL", version = 1)
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.success(fakeOrder)

        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer(id = "c-1"))
        viewModel.addCustomAmount("Servicio", amountCents = 5000)

        val result = viewModel.createPayLaterOrder()

        assertTrue(result.isSuccess)
        assertEquals("Cuenta T-PL guardada como Pagar después", viewModel.aviso.value)
        coVerify(exactly = 1) { orderRepository.createOrderWithItems(any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `createPayLaterOrder creates an order via the with-items endpoint when customer is set`() = runTest {
        // Pay-later in V1 reuses the new createOrderWithItems endpoint — the
        // order stays PENDING because the customerId travels in the request
        // but no Payment row is created. Dashboard "Cuentas por Cobrar"
        // picks it up via `onlyPayLater`.
        val fakeOrder = fakeOrder(id = "ord-99", orderNumber = "T-099", version = 1)
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.success(fakeOrder)

        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer(id = "c-1", firstName = "Ana"))
        viewModel.addProduct(fakeProduct(id = "p-1"), quantity = 1)

        val result = viewModel.createPayLaterOrder()

        assertTrue(result.isSuccess)
        assertEquals("Cuenta 099 guardada como Pagar después", viewModel.aviso.value)
        coVerify(exactly = 1) {
            orderRepository.createOrderWithItems(
                any(),
                match { req -> req.customerId == "c-1" && req.items.any { it.productId == "p-1" } },
            )
        }
        // Legacy 2-call path must NOT be invoked anymore.
        coVerify(exactly = 0) { orderRepository.createOrder(any(), any(), any(), any(), any(), any(), any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    private fun fakeOrder(
        id: String = "ord-1",
        orderNumber: String = "T-001",
        version: Int = 0,
    ) = Order(
        id = id,
        orderNumber = orderNumber,
        venueId = "venue-1",
        tableId = null,
        tableName = null,
        covers = 1,
        waiterId = "staff-1",
        waiterName = "María",
        status = OrderStatus.OPEN,
        kitchenStatus = KitchenStatus.PENDING,
        paymentStatus = PaymentStatus.PENDING,
        orderType = OrderType.TAKEOUT,
        items = emptyList(),
        subtotal = java.math.BigDecimal.ZERO,
        tax = java.math.BigDecimal.ZERO,
        total = java.math.BigDecimal.ZERO,
        notes = null,
        createdAt = java.time.Instant.now(),
        updatedAt = java.time.Instant.now(),
        version = version,
    )

    private fun fakeCustomer(
        id: String = "c-1",
        firstName: String? = "Ana",
        phone: String? = "5551234567",
    ) = Customer(
        id = id,
        firstName = firstName,
        lastName = null,
        email = null,
        phone = phone,
        loyaltyPoints = 0,
        totalVisits = 0,
        totalSpent = java.math.BigDecimal.ZERO,
        customerGroup = null,
    )

    @Test
    fun `addShortcutToCart is a noop when the product is not cached`() = runTest {
        val viewModel = createViewModel()
        val shortcut = MosaicShortcut(
            id = "s-1",
            venueId = "venue-1",
            productId = "missing-product",
            position = 0,
            label = "Ghost",
        )

        viewModel.addShortcutToCart(shortcut)

        assertTrue(viewModel.cartState.value.isEmpty)

        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Idempotencia de createOrderWithItems (externalId por venta)
    //
    // Contexto (auditoría de inventario 2026-08-12, C6): un retry tras perder
    // la respuesta creaba una SEGUNDA orden (y en free-cart $0, segunda
    // deducción). El server ya deduplica por venueId+externalId; estos tests
    // fijan el ciclo de vida de la llave del lado del cliente:
    //   · MISMO carrito → misma llave (el retry recupera SU orden)
    //   · carrito EDITADO → llave nueva (jamás regresar una orden con items viejos)
    //   · venta CREADA → llave nueva para la siguiente venta
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `reintento con el mismo carrito manda el MISMO externalId`() = runTest {
        val captured = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(captured)) } returnsMany listOf(
            Result.failure(java.io.IOException("respuesta perdida")),
            Result.success(fakeOrder(id = "ord-r1", orderNumber = "T-R1", version = 1)),
        )
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000))

        viewModel.prepareForPayment() // primer intento: la respuesta se pierde
        viewModel.prepareForPayment() // retry idéntico

        assertEquals(2, captured.size)
        assertNotNull(captured[0].externalId)
        assertEquals(captured[0].externalId, captured[1].externalId)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `carrito editado genera externalId NUEVO`() = runTest {
        val captured = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(captured)) } returnsMany listOf(
            Result.failure(java.io.IOException("respuesta perdida")),
            Result.success(fakeOrder(id = "ord-r2", orderNumber = "T-R2", version = 1)),
        )
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000))

        viewModel.prepareForPayment() // falla
        viewModel.addProduct(fakeProduct(id = "p-2", priceCents = 3000)) // el cajero edita
        viewModel.prepareForPayment()

        assertEquals(2, captured.size)
        assertNotNull(captured[1].externalId)
        assertNotEquals(captured[0].externalId, captured[1].externalId)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `tras crear con exito, la siguiente venta lleva externalId nuevo`() = runTest {
        val captured = mutableListOf<TpvCreateOrderWithItemsRequest>()
        coEvery { orderRepository.createOrderWithItems("venue-1", capture(captured)) } returnsMany listOf(
            Result.success(fakeOrder(id = "ord-a", orderNumber = "T-A", version = 1)),
            Result.success(fakeOrder(id = "ord-b", orderNumber = "T-B", version = 1)),
        )
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000))
        viewModel.prepareForPayment() // venta 1 creada

        viewModel.clearCart()
        viewModel.addProduct(fakeProduct(id = "p-1", priceCents = 5000)) // venta 2, MISMO contenido
        viewModel.prepareForPayment()

        assertEquals(2, captured.size)
        assertNotEquals(captured[0].externalId, captured[1].externalId)
        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Cobrar sin red (C1): catálogo guardado primero, códigos y atajos sin red
    // ─────────────────────────────────────────────────────────────────────

    private fun guardados(venueId: String, vararg productos: Product) = productos.toList().toEntities(venueId, 0L)

    @Test
    fun `sin red refreshProducts pinta la cache`() = runTest {
        connectionStateManager.setInternetConnected(false)
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-g", name = "Guardado"))
        coEvery { productCategoryDao.getAllCategories("venue-1") } returns
            listOf(ProductCategory(id = "cat-1", name = "Bebidas", displayOrder = 0, productCount = 1)).toCategoryEntities("venue-1", 0L)

        val viewModel = createViewModel()

        assertEquals(listOf("p-g"), viewModel.products.value.map { it.id })
        assertEquals(listOf("cat-1"), viewModel.categories.value.map { it.id })
        assertFalse(viewModel.isLoading.value)
        // Sin red no se espera a la red (ni a su tiempo de espera): lo guardado es todo lo que hay.
        coVerify(exactly = 0) { catalogoGuardado.refrescar(any()) }
        coVerify(exactly = 0) { productRepository.getCategories(any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `con red refresca y reemplaza`() = runTest {
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-viejo"))
        coEvery { productRepository.getProducts("venue-1", any()) } returns Result.success(listOf(fakeProduct(id = "p-nuevo")))
        coEvery { productRepository.getCategories("venue-1") } returns
            Result.success(listOf(ProductCategory(id = "cat-n", name = "Nueva", displayOrder = 0, productCount = 1)))

        val viewModel = createViewModel()

        assertEquals(listOf("p-nuevo"), viewModel.products.value.map { it.id })
        assertEquals(listOf("cat-n"), viewModel.categories.value.map { it.id })
        coVerify(exactly = 1) { catalogoGuardado.refrescar("venue-1") }
        // Las categorías del servidor también se guardan, para pintarlas sin red la próxima vez.
        coVerify(exactly = 1) { productCategoryDao.upsertCategories(match { it.map { c -> c.categoryId } == listOf("cat-n") }) }
        assertFalse(viewModel.isLoading.value)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `red falla con cache conserva productos`() = runTest {
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-g"))
        coEvery { productCategoryDao.getAllCategories("venue-1") } returns
            listOf(ProductCategory(id = "cat-1", name = "Bebidas", displayOrder = 0, productCount = 1)).toCategoryEntities("venue-1", 0L)
        coEvery { catalogoGuardado.refrescar("venue-1") } returns Result.failure(java.io.IOException("sin salida"))
        coEvery { productRepository.getCategories("venue-1") } returns Result.failure(java.io.IOException("sin salida"))

        val viewModel = createViewModel()
        viewModel.refreshProducts() // y el botón de refrescar tampoco borra lo pintado

        assertEquals(listOf("p-g"), viewModel.products.value.map { it.id })
        assertEquals(listOf("cat-1"), viewModel.categories.value.map { it.id })
        assertFalse(viewModel.isLoading.value)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `codigo por gtin sin red da el producto guardado con su hora de catalogo`() = runTest {
        connectionStateManager.setInternetConnected(false)
        val conGtin = fakeProduct(id = "p-gtin", name = "Galletas").copy(
            sku = "GAL-1",
            gtin = "7501234567890",
            catalogAt = "2026-10-20T15:00:00.000Z",
        )
        coEvery { productDao.getProductByCodigo("venue-1", "7501234567890") } returns guardados("venue-1", conGtin).single()
        val viewModel = createViewModel()

        var captured: Product? = null
        var delGuardado: Boolean? = null
        viewModel.findProductByBarcode("7501234567890") { p, guardado -> captured = p; delGuardado = guardado }

        assertEquals("p-gtin", captured?.id)
        assertEquals("2026-10-20T15:00:00.000Z", captured?.catalogAt)
        assertEquals(true, delGuardado)
        coVerify(exactly = 0) { productRepository.getProductByBarcode(any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `codigo con red que no existe da el texto de hoy`() = runTest {
        coEvery { productRepository.getProductByBarcode("venue-1", "0000") } returns Result.success(null) // 404 del servidor
        val viewModel = createViewModel()

        var captured: Product? = fakeProduct()
        var delGuardado: Boolean? = null
        viewModel.findProductByBarcode("0000") { p, guardado -> captured = p; delGuardado = guardado }

        assertNull(captured)
        assertEquals(false, delGuardado)
        coVerify(exactly = 0) { productDao.getProductByCodigo(any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `atajo sin red agrega desde la cache`() = runTest {
        connectionStateManager.setInternetConnected(false)
        coEvery { productDao.getAllProducts("venue-1") } returns
            guardados("venue-1", fakeProduct(id = "p-3", name = "Latte", priceCents = 6500))
        val viewModel = createViewModel()

        val abrirHoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-3", position = 0, label = "Latte"),
        )

        assertNull(abrirHoja)
        assertEquals(1, viewModel.cartState.value.items.size)
        assertEquals(6500, viewModel.cartState.value.subtotalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `atajo de un producto con extra obligatorio abre la hoja y no agrega directo`() = runTest {
        fun grupo(id: String, obligatorio: Boolean) = ModifierGroup(
            id = id, name = "Leche", type = ModifierType.SINGLE_CHOICE, required = obligatorio,
            modifiers = listOf(ProductModifier("m-$id", "Deslactosada", BigDecimal.ZERO, ModifierType.SINGLE_CHOICE)),
        )
        val conObligatorio = fakeProduct(id = "p-obl", name = "Capuchino").copy(modifierGroups = listOf(grupo("g-1", obligatorio = true)))
        val conOpcional = fakeProduct(id = "p-opc", name = "Americano").copy(modifierGroups = listOf(grupo("g-2", obligatorio = false)))
        coEvery { productRepository.getProducts("venue-1", any()) } returns Result.success(listOf(conObligatorio, conOpcional))
        val viewModel = createViewModel()

        val hoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-obl", position = 0, label = "Capuchino"),
        )
        assertEquals("p-obl", hoja?.id)
        assertTrue(viewModel.cartState.value.isEmpty)

        // Sin obligatorios, igual que hoy: directo al carrito.
        val sinHoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-2", venueId = "venue-1", productId = "p-opc", position = 1, label = "Americano"),
        )
        assertNull(sinHoja)
        assertEquals(1, viewModel.cartState.value.items.size)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `cambio de venue muestra solo el catalogo del venue actual`() = runTest {
        coEvery { catalogoGuardado.refrescar(any()) } returns Result.failure(java.io.IOException("sin salida"))
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-de-1"))
        coEvery { productDao.getAllProducts("venue-2") } returns guardados("venue-2", fakeProduct(id = "p-de-2"))
        coEvery { productDao.getAllProducts("venue-3") } returns emptyList()
        val viewModel = createViewModel()
        assertEquals(listOf("p-de-1"), viewModel.products.value.map { it.id })

        every { secureStorage.getVenueId() } returns "venue-2"
        viewModel.refreshProducts()
        assertEquals(listOf("p-de-2"), viewModel.products.value.map { it.id })

        // Otro negocio sin nada guardado y sin red: vacío, nunca lo del negocio anterior.
        every { secureStorage.getVenueId() } returns "venue-3"
        viewModel.refreshProducts()
        assertTrue(viewModel.products.value.isEmpty())
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `el catalogo guardado se lee y se mapea en el despachador del catalogo, no en Main`() = runTest {
        connectionStateManager.setInternetConnected(false)
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-g"))
        CheckoutViewModel.despachadorDelCatalogo = StandardTestDispatcher(testScheduler)

        val viewModel = createViewModel()
        assertTrue(viewModel.products.value.isEmpty()) // la lectura espera en el otro despachador, Main no se bloquea

        advanceUntilIdle()
        assertEquals(listOf("p-g"), viewModel.products.value.map { it.id })
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `con cache y red lenta el boton de refrescar gira y los productos siguen pintados`() = runTest {
        val lenta = CompletableDeferred<Result<List<Product>>>()
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-g"))
        coEvery { catalogoGuardado.refrescar("venue-1") } coAnswers { lenta.await() }

        val viewModel = createViewModel()
        assertTrue(viewModel.isLoading.value)
        assertEquals(listOf("p-g"), viewModel.products.value.map { it.id })

        // Insistir con la consulta en vuelo no la reinicia (en WiFi malo nunca terminaría).
        viewModel.refreshProducts()
        coVerify(exactly = 1) { catalogoGuardado.refrescar("venue-1") }

        lenta.complete(Result.success(listOf(fakeProduct(id = "p-nuevo"))))
        assertFalse(viewModel.isLoading.value)
        assertEquals(listOf("p-nuevo"), viewModel.products.value.map { it.id })
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `la respuesta tardia del negocio anterior no pisa la del actual`() = runTest {
        val tarde = CompletableDeferred<Result<List<Product>>>()
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(id = "p-de-1"))
        coEvery { catalogoGuardado.refrescar("venue-1") } coAnswers { tarde.await() }
        coEvery { catalogoGuardado.refrescar("venue-2") } returns Result.success(listOf(fakeProduct(id = "p-red-2")))
        val viewModel = createViewModel() // la consulta de venue-1 queda en vuelo

        every { secureStorage.getVenueId() } returns "venue-2"
        viewModel.refreshProducts()
        assertEquals(listOf("p-red-2"), viewModel.products.value.map { it.id })

        tarde.complete(Result.success(listOf(fakeProduct(id = "p-tarde-de-1"))))
        assertEquals(listOf("p-red-2"), viewModel.products.value.map { it.id })
        assertFalse(viewModel.isLoading.value)
        viewModel.viewModelScope.cancel()
    }

    // hz:5fad4f26:D9: un grupo OPCIONAL no exige su mínimo (como el POS de ANDROID): la hoja no lo pide, así que el atajo tampoco
    // la abre y agrega el producto directo, igual que con cualquier grupo opcional. Antes esta prueba fijaba lo contrario.
    @Test
    fun `atajo con minSelections 2 sin required se agrega directo`() = runTest {
        val dosObligatorios = ModifierGroup(
            id = "g-salsas", name = "Salsas", type = ModifierType.MULTIPLE_CHOICE, required = false, minSelections = 2,
            modifiers = listOf(
                ProductModifier("m-1", "Verde", BigDecimal.ZERO, ModifierType.MULTIPLE_CHOICE),
                ProductModifier("m-2", "Roja", BigDecimal.ZERO, ModifierType.MULTIPLE_CHOICE),
            ),
        )
        coEvery { productRepository.getProducts("venue-1", any()) } returns
            Result.success(listOf(fakeProduct(id = "p-tacos", name = "Tacos").copy(modifierGroups = listOf(dosObligatorios))))
        val viewModel = createViewModel()

        val hoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-tacos", position = 0, label = "Tacos"),
        )

        assertNull(hoja)
        assertEquals(listOf("Tacos"), viewModel.cartState.value.items.map { it.name })
        viewModel.viewModelScope.cancel()
    }

    // Codex r1 #1: un grupo obligatorio con mínimo 0 guardado pide al menos una; el atajo no puede meterlo directo al carrito.
    @Test
    fun `atajo con un grupo obligatorio de minimo 0 abre la hoja`() = runTest {
        val salsas = ModifierGroup(
            id = "g-salsas", name = "Salsas", type = ModifierType.MULTIPLE_CHOICE, required = true, minSelections = 0,
            modifiers = listOf(ProductModifier("m-1", "Verde", BigDecimal.ZERO, ModifierType.MULTIPLE_CHOICE)),
        )
        coEvery { productRepository.getProducts("venue-1", any()) } returns
            Result.success(listOf(fakeProduct(id = "p-tacos", name = "Tacos").copy(modifierGroups = listOf(salsas))))
        val viewModel = createViewModel()

        val hoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-tacos", position = 0, label = "Tacos"),
        )

        assertEquals("p-tacos", hoja?.id)
        assertTrue(viewModel.cartState.value.isEmpty)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `atajo con un grupo obligatorio sigue abriendo la hoja`() = runTest {
        val salsas = ModifierGroup(
            id = "g-salsas", name = "Salsas", type = ModifierType.MULTIPLE_CHOICE, required = true, minSelections = 2,
            allowMultiple = true, allowRepeat = true,
            modifiers = listOf(ProductModifier("m-1", "Verde", BigDecimal.ZERO, ModifierType.MULTIPLE_CHOICE)),
        )
        coEvery { productRepository.getProducts("venue-1", any()) } returns
            Result.success(listOf(fakeProduct(id = "p-tacos", name = "Tacos").copy(modifierGroups = listOf(salsas))))
        val viewModel = createViewModel()

        val hoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-tacos", position = 0, label = "Tacos"),
        )

        assertEquals("p-tacos", hoja?.id)
        assertTrue(viewModel.cartState.value.isEmpty)
        viewModel.viewModelScope.cancel()
    }

    /** hz:d5513640:D1: el DUEÑO apaga «Desayunos»: ni su botón, ni sus productos, ni el buscador, ni el atajo. */
    @Test
    fun `D1 lo de una categoria desactivada no se ofrece en Cobrar`() = runTest {
        coEvery { productRepository.getProducts("venue-1", any()) } returns Result.success(listOf(fakeProduct(), chilaquiles(encendida = false)))
        coEvery { productRepository.getCategories("venue-1") } returns Result.success(
            listOf(
                ProductCategory(id = "cat-1", name = "Bebidas", displayOrder = 0, productCount = 1),
                ProductCategory(id = "cat-2", name = "Desayunos", displayOrder = 1, productCount = 1, isActive = false),
            ),
        )
        val viewModel = createViewModel()

        assertEquals(listOf("p-1"), viewModel.products.value.map { it.id })
        assertEquals(listOf("cat-1"), viewModel.categories.value.map { it.id })
        assertNull(viewModel.productoVigente("p-chilaquiles"))
        viewModel.searchResults.test {
            viewModel.updateSearchQuery("chilaquiles")
            assertTrue(expectMostRecentItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        val hoja = viewModel.addShortcutToCart(
            MosaicShortcut(id = "s-1", venueId = "venue-1", productId = "p-chilaquiles", position = 0, label = "Chilaquiles"),
        )
        assertNull(hoja)
        assertTrue(viewModel.cartState.value.isEmpty)
        assertEquals("«Chilaquiles» no está a la venta: su categoría «Desayunos» está desactivada.", viewModel.aviso.value)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D1 sin red tampoco se ofrece`() = runTest {
        connectionStateManager.setInternetConnected(false)
        coEvery { productDao.getAllProducts("venue-1") } returns guardados("venue-1", fakeProduct(), chilaquiles(encendida = false))
        val viewModel = createViewModel()

        assertEquals(listOf("p-1"), viewModel.products.value.map { it.id })
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D1 lo que ya estaba en la venta se queda y se cobra aunque apaguen su categoria`() = runTest {
        coEvery { productRepository.getProducts("venue-1", any()) } returns Result.success(listOf(chilaquiles(encendida = true)))
        coEvery { orderRepository.createOrderWithItems(any(), any()) } returns Result.success(fakeOrder())
        val viewModel = createViewModel()
        viewModel.addProduct(viewModel.products.value.single())

        coEvery { productRepository.getProducts("venue-1", any()) } returns Result.success(listOf(chilaquiles(encendida = false)))
        viewModel.refreshProducts()

        assertTrue(viewModel.products.value.isEmpty())
        assertEquals(listOf("Chilaquiles"), viewModel.cartState.value.items.map { it.name })
        assertTrue(viewModel.prepareForPayment().isSuccess)
        coVerify { orderRepository.createOrderWithItems(any(), match { r -> r.items.map { it.productId } == listOf("p-chilaquiles") }) }
        viewModel.viewModelScope.cancel()
    }

    private fun chilaquiles(encendida: Boolean) = fakeProduct(id = "p-chilaquiles", name = "Chilaquiles", priceCents = 12000)
        .copy(categoryId = "cat-2", categoryName = "Desayunos", categoryIsActive = encendida)
}
