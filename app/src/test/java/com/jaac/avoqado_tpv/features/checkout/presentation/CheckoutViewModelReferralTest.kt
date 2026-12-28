package com.jaac.avoqado_tpv.features.checkout.presentation

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.MosaicShortcut
import com.jaac.avoqado_tpv.features.checkout.domain.model.SavedCart
import com.jaac.avoqado_tpv.features.checkout.domain.repository.MosaicRepository
import com.jaac.avoqado_tpv.features.checkout.domain.repository.SavedCartsRepository
import com.jaac.avoqado_tpv.features.ordering.domain.CouponCode
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountRepository
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductRepository
import com.jaac.avoqado_tpv.features.referrals.domain.model.ValidationResult as ReferralValidationResult
import com.jaac.avoqado_tpv.features.referrals.domain.repository.ReferralValidationException
import com.jaac.avoqado_tpv.features.referrals.domain.usecase.CaptureReferralUseCase
import com.jaac.avoqado_tpv.features.referrals.domain.usecase.ValidateReferralUseCase
import com.jaac.avoqado_tpv.features.referrals.presentation.ReferralCaptureUiState
import com.jaac.avoqado_tpv.features.checkout.domain.model.PaymentNavigationPayload
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/**
 * Plan 5A — TPV Referral Capture: ViewModel-level coverage of the
 * referral validation + capture wiring. Mocks the use cases (which wrap
 * the Retrofit repository) so we only test the orchestration that lives
 * in CheckoutViewModel.
 *
 * Mirrors the setup pattern of `CheckoutViewModelTest` (UnconfinedTestDispatcher
 * for eager init, `viewModelScope.cancel()` to keep `runTest` happy).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CheckoutViewModelReferralTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var productRepository: ProductRepository
    private lateinit var customerRepository: CustomerRepository
    private lateinit var orderRepository: OrderRepository
    private lateinit var discountRepository: DiscountRepository
    private lateinit var savedCartsRepository: SavedCartsRepository
    private lateinit var mosaicRepository: MosaicRepository
    private lateinit var secureStorage: SecureStorage
    private lateinit var activeCartState: ActiveCartState
    private lateinit var validateReferralUseCase: ValidateReferralUseCase
    private lateinit var captureReferralUseCase: CaptureReferralUseCase
    private val conexion = ConnectionStateManager()

    private val savedCartsFlow = MutableStateFlow<List<SavedCart>>(emptyList())
    private val shortcutsFlow = MutableStateFlow<List<MosaicShortcut>>(emptyList())

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined

        productRepository = mockk(relaxed = true)
        customerRepository = mockk(relaxed = true)
        orderRepository = mockk(relaxed = true)
        discountRepository = mockk(relaxed = true)
        savedCartsRepository = mockk(relaxed = true)
        mosaicRepository = mockk(relaxed = true)
        secureStorage = mockk(relaxed = true)
        activeCartState = ActiveCartState()
        validateReferralUseCase = mockk()
        captureReferralUseCase = mockk()

        coEvery { secureStorage.getVenueId() } returns "venue-1"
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

    private fun createViewModel() = CheckoutViewModel(
        productRepository = productRepository,
        customerRepository = customerRepository,
        orderRepository = orderRepository,
        discountRepository = discountRepository,
        savedCartsRepository = savedCartsRepository,
        mosaicRepository = mosaicRepository,
        activeCartState = activeCartState,
        secureStorage = secureStorage,
        validateReferralUseCase = validateReferralUseCase,
        captureReferralUseCase = captureReferralUseCase,
        productDao = mockk(relaxed = true) { coEvery { getAllProducts(any()) } returns emptyList() },
        productCategoryDao = mockk(relaxed = true) { coEvery { getAllCategories(any()) } returns emptyList() },
        catalogoGuardado = mockk { coEvery { refrescar(any()) } coAnswers { productRepository.getProducts(firstArg()) } },
        connectionStateManager = conexion,
        ventaSinRed = com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria(),
        impresoraDeVentaGuardada = mockk(relaxed = true),
        pendingPaymentDao = mockk(relaxed = true) {
            io.mockk.every { contarVentasGuardadas(any()) } returns kotlinx.coroutines.flow.MutableStateFlow(0)
            io.mockk.every { contarConProblema(any()) } returns kotlinx.coroutines.flow.MutableStateFlow(0)
        },
        autorizacionDeGerente = mockk {
                coEvery { paraCortesia(any(), any(), any()) } returns com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion.NoHaceFalta
            },
        permissionsRepository = mockk(relaxed = true) {
            io.mockk.coEvery { hasPermission(any()) } returns true
        },
    )

    private fun fakeProduct(priceCents: Int = 10_000) = Product(
        id = "p-1",
        name = "Café",
        sku = "P1",
        price = BigDecimal(priceCents).divide(BigDecimal(100)),
        categoryId = "cat-1",
        categoryName = "Bebidas",
        description = null,
        emoji = "☕",
        imageUrl = null,
        available = true,
    )

    private fun fakeCustomer(id: String = "c-1") = Customer(
        id = id,
        firstName = "Beto",
        lastName = null,
        email = null,
        phone = "5551112222",
        loyaltyPoints = 0,
        totalVisits = 0,
        totalSpent = BigDecimal.ZERO,
        customerGroup = null,
    )

    // ─────────────────────────────────────────────────────────────────────
    // Happy path
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `valid code applies referral discount to cart and sets Valid state`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000)) // subtotal $100

        coEvery {
            validateReferralUseCase(
                venueId = "venue-1",
                referralCode = "ANA-2026",
                newCustomerId = "c-1",
            )
        } returns Result.success(
            ReferralValidationResult.Valid(
                referrerName = "Ana López",
                discountPercent = 10,
                referrerCustomerId = "c-2",
            ),
        )

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()

        val ui = viewModel.referralValidation.value
        assertTrue("expected Valid, got $ui", ui is ReferralCaptureUiState.Valid)
        ui as ReferralCaptureUiState.Valid
        assertEquals("Ana López", ui.referrerName)
        assertEquals(10, ui.discountPercent)

        val cart = viewModel.cartState.value
        assertEquals(1000, cart.manualDiscountCents) // 10% of $100
        assertEquals("REFERRAL_NEW_CUSTOMER", cart.manualDiscountSource)
        assertEquals(9_000, cart.totalCents)

        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Rejection reasons — one test per branch
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `PROGRAM_INACTIVE rejection flips state to Invalid and leaves cart untouched`() = runTest {
        rejectionPathFor(ReferralValidationResult.Reason.PROGRAM_INACTIVE)
    }

    @Test
    fun `CODE_NOT_FOUND rejection flips state to Invalid`() = runTest {
        rejectionPathFor(ReferralValidationResult.Reason.CODE_NOT_FOUND)
    }

    @Test
    fun `SELF_REFERRAL rejection flips state to Invalid`() = runTest {
        rejectionPathFor(ReferralValidationResult.Reason.SELF_REFERRAL)
    }

    @Test
    fun `EXISTING_CUSTOMER rejection flips state to Invalid`() = runTest {
        rejectionPathFor(ReferralValidationResult.Reason.EXISTING_CUSTOMER)
    }

    private suspend fun rejectionPathFor(reason: ReferralValidationResult.Reason) {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(
                venueId = "venue-1",
                referralCode = "BAD",
                newCustomerId = "c-1",
            )
        } returns Result.success(ReferralValidationResult.Invalid(reason))

        viewModel.onReferralCodeChange("BAD")
        viewModel.validateReferralCode()

        val ui = viewModel.referralValidation.value
        assertTrue("expected Invalid($reason), got $ui", ui is ReferralCaptureUiState.Invalid)
        assertEquals(reason, (ui as ReferralCaptureUiState.Invalid).reason)

        val cart = viewModel.cartState.value
        assertEquals(0, cart.manualDiscountCents)
        // The subtotal should remain untouched, no discount applied.
        assertEquals(10_000, cart.totalCents)

        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Edge cases
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `validateReferralCode is a noop when no customer is selected`() = runTest {
        val viewModel = createViewModel()
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()

        // No customer means the use case must NOT be called and the state
        // must remain Idle.
        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        coVerify(exactly = 0) { validateReferralUseCase(any(), any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `editing the code after a Valid result resets state to Idle`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(any(), any(), any())
        } returns Result.success(
            ReferralValidationResult.Valid(
                referrerName = "Ana",
                discountPercent = 10,
                referrerCustomerId = "c-2",
            ),
        )

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()
        assertTrue(viewModel.referralValidation.value is ReferralCaptureUiState.Valid)

        viewModel.onReferralCodeChange("ANA-2027")

        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `switching customer clears referral state and discount`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer(id = "c-1"))
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(any(), any(), any())
        } returns Result.success(
            ReferralValidationResult.Valid(
                referrerName = "Ana",
                discountPercent = 10,
                referrerCustomerId = "c-2",
            ),
        )

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()
        assertEquals(1000, viewModel.cartState.value.manualDiscountCents)

        viewModel.selectCustomer(fakeCustomer(id = "c-3"))

        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        assertEquals("", viewModel.referralCode.value)
        assertEquals(0, viewModel.cartState.value.manualDiscountCents)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `clearReferral wipes the manual discount when source is the referral tag`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(any(), any(), any())
        } returns Result.success(
            ReferralValidationResult.Valid(
                referrerName = "Ana",
                discountPercent = 10,
                referrerCustomerId = "c-2",
            ),
        )

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()
        assertEquals(1000, viewModel.cartState.value.manualDiscountCents)

        viewModel.clearReferral()

        assertEquals(0, viewModel.cartState.value.manualDiscountCents)
        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        assertEquals("", viewModel.referralCode.value)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `clearReferral does NOT wipe a manual discount that was set by the operator`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        // Operator-typed manual discount (no source tag).
        viewModel.applyManualOrderDiscount(amountCents = 500, reason = "Cliente frecuente")
        assertEquals(500, viewModel.cartState.value.manualDiscountCents)

        viewModel.clearReferral()

        // The manual discount stays — only referral state is reset.
        assertEquals(500, viewModel.cartState.value.manualDiscountCents)

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `network failure during validate surfaces UNKNOWN reason`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(any(), any(), any())
        } returns Result.failure(RuntimeException("boom"))

        viewModel.onReferralCodeChange("ANY")
        viewModel.validateReferralCode()

        val ui = viewModel.referralValidation.value
        assertTrue(ui is ReferralCaptureUiState.Invalid)
        assertEquals(
            ReferralValidationResult.Reason.UNKNOWN,
            (ui as ReferralCaptureUiState.Invalid).reason,
        )

        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Capture-on-payment behavior
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `captureReferralOnPayment is a noop when state is not Valid`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())

        val ok = viewModel.captureReferralOnPayment(orderId = "ord_1")

        assertTrue(ok)
        coVerify(exactly = 0) { captureReferralUseCase(any(), any(), any(), any(), any()) }

        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `captureReferralOnPayment calls use case when state is Valid`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(any(), any(), any())
        } returns Result.success(
            ReferralValidationResult.Valid(
                referrerName = "Ana",
                discountPercent = 10,
                referrerCustomerId = "c-2",
            ),
        )
        coEvery {
            captureReferralUseCase(
                venueId = "venue-1",
                referralCode = "ANA-2026",
                newCustomerId = "c-1",
                capturedByStaffVenueId = "staff-1",
                intendedOrderId = "ord_1",
            )
        } returns Result.success("ref_1")

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()

        val ok = viewModel.captureReferralOnPayment(orderId = "ord_1")

        assertTrue(ok)
        coVerify(exactly = 1) {
            captureReferralUseCase(
                venueId = "venue-1",
                referralCode = "ANA-2026",
                newCustomerId = "c-1",
                capturedByStaffVenueId = "staff-1",
                intendedOrderId = "ord_1",
            )
        }

        viewModel.viewModelScope.cancel()
    }

    private suspend fun importesConReferidoValido(viewModel: CheckoutViewModel) {
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addCustomAmount("Servicio", 10_000)
        coEvery { validateReferralUseCase(any(), any(), any()) } returns Result.success(
            ReferralValidationResult.Valid(referrerName = "Ana", discountPercent = 10, referrerCustomerId = "c-2"),
        )
        coEvery { captureReferralUseCase(any(), any(), any(), any(), any()) } returns Result.success("ref_1")
        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()
        assertTrue(viewModel.referralValidation.value is ReferralCaptureUiState.Valid)
    }

    @Test
    fun `P1 sólo importes con referido válido y servidor - Fast captura el referido como hoy`() = runTest {
        val viewModel = createViewModel()
        importesConReferidoValido(viewModel)

        val payload = viewModel.prepareForPayment().getOrThrow()

        assertTrue("Se esperaba Fast y salió $payload", payload is PaymentNavigationPayload.Fast)
        coVerify(exactly = 1) { captureReferralUseCase(any(), "ANA-2026", "c-1", any(), null) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `P1 sólo importes con referido válido y la franja de sin servidor - Fast sin esperar la captura`() = runTest {
        // Encargo 97042c (Codex r2 #7 / r3 #4): la captura esperaba ~25 s contra el servidor mudo y fallaba igual.
        val viewModel = createViewModel()
        importesConReferidoValido(viewModel)
        conexion.setServerConnected(false)

        val payload = viewModel.prepareForPayment().getOrThrow()

        assertTrue("Se esperaba Fast y salió $payload", payload is PaymentNavigationPayload.Fast)
        coVerify(exactly = 0) { captureReferralUseCase(any(), any(), any(), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `captureReferralOnPayment surfaces ReferralValidationException as Invalid state`() = runTest {
        val viewModel = createViewModel()
        viewModel.selectCustomer(fakeCustomer())
        viewModel.addProduct(fakeProduct(priceCents = 10_000))

        coEvery {
            validateReferralUseCase(any(), any(), any())
        } returns Result.success(
            ReferralValidationResult.Valid(
                referrerName = "Ana",
                discountPercent = 10,
                referrerCustomerId = "c-2",
            ),
        )
        // Backend now says EXISTING_CUSTOMER between validate + capture
        // (e.g., a duplicate order race). The ViewModel should reflect it.
        coEvery {
            captureReferralUseCase(any(), any(), any(), any(), any())
        } returns Result.failure(
            ReferralValidationException(ReferralValidationResult.Reason.EXISTING_CUSTOMER),
        )

        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()

        val ok = viewModel.captureReferralOnPayment(orderId = "ord_2")

        assertFalse(ok)
        val ui = viewModel.referralValidation.value
        assertTrue(ui is ReferralCaptureUiState.Invalid)
        assertEquals(
            ReferralValidationResult.Reason.EXISTING_CUSTOMER,
            (ui as ReferralCaptureUiState.Invalid).reason,
        )
        // Discount was wiped because capture rejected.
        assertEquals(0, viewModel.cartState.value.manualDiscountCents)

        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // hz:0dc01bdd:D15 — la respuesta de «Validar» llega tarde
    // ─────────────────────────────────────────────────────────────────────

    private val validoDe15 = Result.success<ReferralValidationResult>(
        ReferralValidationResult.Valid(referrerName = "Ana", discountPercent = 15, referrerCustomerId = "c-2"),
    )

    /** La clienta «c-1» con $100 y su código validándose: la respuesta espera a que la prueba complete lo que regresa. */
    private fun validandoLento(viewModel: CheckoutViewModel): CompletableDeferred<Result<ReferralValidationResult>> {
        val respuesta = CompletableDeferred<Result<ReferralValidationResult>>()
        // El peor caso: la respuesta ya venía en camino y llega completa aunque la validación se haya soltado.
        coEvery { validateReferralUseCase(any(), "ANA-2026", "c-1") } coAnswers {
            withContext(NonCancellable) { respuesta.await() }
        }
        viewModel.selectCustomer(fakeCustomer("c-1"))
        viewModel.addProduct(fakeProduct(priceCents = 10_000))
        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()
        assertEquals(ReferralCaptureUiState.Validating, viewModel.referralValidation.value)
        return respuesta
    }

    private fun assertSinReferido(viewModel: CheckoutViewModel) {
        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        assertEquals("", viewModel.referralCode.value)
        assertEquals(0, viewModel.cartState.value.manualDiscountCents)
        assertEquals(null, viewModel.cartState.value.manualDiscountSource)
    }

    @Test
    fun `D15 limpiar y atender a otro cliente - la respuesta tardía no le pone el descuento`() = runTest {
        val viewModel = createViewModel()
        val respuesta = validandoLento(viewModel)

        viewModel.clearCart()
        viewModel.selectCustomer(fakeCustomer("c-9"))
        viewModel.addProduct(fakeProduct(priceCents = 20_000))
        respuesta.complete(validoDe15)

        assertSinReferido(viewModel)
        assertEquals(20_000, viewModel.cartState.value.totalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 quitar el último producto y seguir con la misma clienta - la respuesta tardía no cuenta`() = runTest {
        val viewModel = createViewModel()
        val respuesta = validandoLento(viewModel)

        viewModel.removeItem(viewModel.cartState.value.items.single().id)
        viewModel.addProduct(fakeProduct(priceCents = 20_000))
        respuesta.complete(validoDe15)

        assertSinReferido(viewModel)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 cambiar de cliente con el mismo carrito - la respuesta del anterior no cuenta`() = runTest {
        val viewModel = createViewModel()
        val respuesta = validandoLento(viewModel)

        viewModel.selectCustomer(fakeCustomer("c-9"))
        respuesta.complete(validoDe15)

        assertSinReferido(viewModel)
        assertEquals(10_000, viewModel.cartState.value.totalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 un rechazo o una falla tardía no le quita el referido válido al siguiente`() = runTest {
        listOf(
            Result.success<ReferralValidationResult>(ReferralValidationResult.Invalid(ReferralValidationResult.Reason.CODE_NOT_FOUND)),
            Result.failure(RuntimeException("boom")),
        ).forEach { tardia ->
            val viewModel = createViewModel()
            val respuesta = validandoLento(viewModel)
            coEvery { validateReferralUseCase(any(), "LUIS-1", "c-9") } returns Result.success(
                ReferralValidationResult.Valid(referrerName = "Luis", discountPercent = 10, referrerCustomerId = "c-5"),
            )

            viewModel.selectCustomer(fakeCustomer("c-9"))
            viewModel.onReferralCodeChange("LUIS-1")
            viewModel.validateReferralCode()
            respuesta.complete(tardia)

            assertEquals(ReferralCaptureUiState.Valid("Luis", 10), viewModel.referralValidation.value)
            assertEquals(1_000, viewModel.cartState.value.manualDiscountCents)
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D15 dos códigos de la misma clienta - manda el último aunque el primero conteste después`() = runTest {
        val viewModel = createViewModel()
        val respuesta = validandoLento(viewModel)
        coEvery { validateReferralUseCase(any(), "LUIS-1", "c-1") } returns Result.success(
            ReferralValidationResult.Valid(referrerName = "Luis", discountPercent = 10, referrerCustomerId = "c-5"),
        )

        viewModel.onReferralCodeChange("LUIS-1")
        viewModel.validateReferralCode()
        respuesta.complete(validoDe15)

        assertEquals(ReferralCaptureUiState.Valid("Luis", 10), viewModel.referralValidation.value)
        assertEquals(1_000, viewModel.cartState.value.manualDiscountCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 cambiar de sucursal - la respuesta de la otra no cuenta`() = runTest {
        val viewModel = createViewModel()
        val respuesta = validandoLento(viewModel)

        coEvery { secureStorage.getVenueId() } returns "venue-2"
        viewModel.actualizarEstadoDeCobrar()
        viewModel.addProduct(fakeProduct(priceCents = 20_000))
        respuesta.complete(validoDe15)

        assertSinReferido(viewModel)
        assertEquals(20_000, viewModel.cartState.value.totalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 cobrar mientras valida - la respuesta que llega después no cambia el carrito que ya viajó`() = runTest {
        val viewModel = createViewModel()
        val respuesta = CompletableDeferred<Result<ReferralValidationResult>>()
        coEvery { validateReferralUseCase(any(), any(), any()) } coAnswers { runCatching { respuesta.await().getOrThrow() } }
        viewModel.selectCustomer(fakeCustomer("c-1"))
        viewModel.addCustomAmount("Servicio", 10_000)
        viewModel.onReferralCodeChange("ANA-2026")
        viewModel.validateReferralCode()

        val payload = viewModel.prepareForPayment().getOrThrow()
        assertTrue("Se esperaba Fast y salió $payload", payload is PaymentNavigationPayload.Fast)
        // El código escrito se queda: si la cajera regresa, lo valida otra vez con un toque.
        assertEquals("ANA-2026", viewModel.referralCode.value)
        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        respuesta.complete(validoDe15)

        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        assertEquals(10_000, viewModel.cartState.value.totalCents)
        coVerify(exactly = 0) { captureReferralUseCase(any(), any(), any(), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 Pagar después mientras valida - la respuesta que llega después no cambia el carrito`() = runTest {
        val viewModel = createViewModel()
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns Result.failure(IllegalStateException("422"))
        val respuesta = validandoLento(viewModel)

        assertTrue(viewModel.createPayLaterOrder().isFailure)
        respuesta.complete(validoDe15)

        assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
        assertEquals(10_000, viewModel.cartState.value.totalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D15 agregar otro producto a la MISMA venta mientras valida - el descuento sí entra, sobre todo el carrito`() = runTest {
        val viewModel = createViewModel()
        val respuesta = validandoLento(viewModel)

        viewModel.addCustomAmount("Extra", 10_000)
        respuesta.complete(validoDe15)

        assertEquals(ReferralCaptureUiState.Valid("Ana", 15), viewModel.referralValidation.value)
        assertEquals(3_000, viewModel.cartState.value.manualDiscountCents)
        viewModel.viewModelScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────
    // hz:0dc01bdd:D16 — la respuesta de «Aplicar cupón» llega tarde
    // ─────────────────────────────────────────────────────────────────────

    private fun cupon(codigo: String = "DESC10", porciento: Int = 10) = CouponCode(
        id = "cup-$codigo", name = codigo, type = DiscountType.PERCENTAGE, value = BigDecimal(porciento),
        usesRemaining = null, validFrom = null, validUntil = null, isValid = true, invalidReason = null, code = codigo, scope = "ORDER",
    )

    private class CuponEnCamino(val respuesta: CompletableDeferred<Result<CouponCode>>, val resultado: Deferred<Result<Unit>>)

    /** La clienta «c-1» con $100 y su cupón validándose. El peor caso: la respuesta llega completa aunque ya lo hayan soltado. */
    private fun TestScope.aplicandoLento(viewModel: CheckoutViewModel): CuponEnCamino {
        val respuesta = CompletableDeferred<Result<CouponCode>>()
        coEvery { discountRepository.validateCoupon(any(), "DESC10", any(), any()) } coAnswers {
            withContext(NonCancellable) { respuesta.await() }
        }
        viewModel.selectCustomer(fakeCustomer("c-1"))
        viewModel.addProduct(fakeProduct(priceCents = 10_000))
        return CuponEnCamino(respuesta, async(testDispatcher) { viewModel.validateAndApplyCoupon("DESC10") })
    }

    /** La respuesta vieja llega y no cambia nada; a la pantalla del cupón le dice que no se aplicó. */
    private suspend fun CuponEnCamino.llegaTarde(viewModel: CheckoutViewModel) {
        val antes = viewModel.cartState.value
        respuesta.complete(Result.success(cupon()))
        assertEquals(TEXTO_CUPON_DE_OTRA_VENTA, resultado.await().exceptionOrNull()?.message)
        assertEquals(antes, viewModel.cartState.value)
        assertEquals(null, viewModel.cartState.value.couponCode)
    }

    @Test
    fun `D16 limpiar y atender a otro cliente - el cupón tardío no le toca`() = runTest {
        val viewModel = createViewModel()
        val enCamino = aplicandoLento(viewModel)

        viewModel.clearCart()
        viewModel.selectCustomer(fakeCustomer("c-9"))
        viewModel.addProduct(fakeProduct(priceCents = 20_000))

        enCamino.llegaTarde(viewModel)
        assertEquals(20_000, viewModel.cartState.value.totalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D16 quitar el último producto - el cupón tardío no se queda en el carrito vacío`() = runTest {
        val viewModel = createViewModel()
        val enCamino = aplicandoLento(viewModel)

        viewModel.removeItem(viewModel.cartState.value.items.single().id)

        enCamino.llegaTarde(viewModel)
        assertEquals(null, viewModel.cartState.value.orderDiscount)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D16 cambiar de cliente con el mismo carrito - el cupón se validó para el anterior`() = runTest {
        val viewModel = createViewModel()
        val enCamino = aplicandoLento(viewModel)

        viewModel.selectCustomer(fakeCustomer("c-9"))

        enCamino.llegaTarde(viewModel)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D16 cambiar de sucursal - el cupón de la otra no cuenta`() = runTest {
        val viewModel = createViewModel()
        val enCamino = aplicandoLento(viewModel)

        coEvery { secureStorage.getVenueId() } returns "venue-2"
        viewModel.actualizarEstadoDeCobrar()
        viewModel.addProduct(fakeProduct(priceCents = 20_000))

        enCamino.llegaTarde(viewModel)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D16 cobrar o Pagar después mientras valida - el cupón no cambia el carrito que ya viajó`() = runTest {
        coEvery { orderRepository.createOrderWithItems(any(), any(), any()) } returns Result.failure(IllegalStateException("422"))
        listOf<suspend (CheckoutViewModel) -> Result<*>>({ it.prepareForPayment() }, { it.createPayLaterOrder() }).forEach { mandar ->
            val viewModel = createViewModel()
            val enCamino = aplicandoLento(viewModel)

            assertTrue(mandar(viewModel).isFailure)

            enCamino.llegaTarde(viewModel)
            assertEquals(10_000, viewModel.cartState.value.totalCents)
            viewModel.viewModelScope.cancel()
        }
        coVerify(exactly = 2) { orderRepository.createOrderWithItems(any(), any(), any()) } // las dos sí salieron a la red
    }

    @Test
    fun `D16 otro descuento en la misma venta - manda lo último que puso la cajera, no el cupón tardío`() = runTest {
        val delCatalogo = Discount(
            id = "d-1", name = "Martes", type = DiscountType.PERCENTAGE, value = BigDecimal(20), scope = DiscountScope.ORDER,
            conditions = null, active = true, requiresAuthorization = false,
        )
        coEvery { validateReferralUseCase(any(), "ANA-2026", "c-1") } returns validoDe15
        listOf<Pair<Int, (CheckoutViewModel) -> Unit>>(
            8_000 to { it.applyManualOrderDiscount(2_000, "Detalle") },
            8_000 to { it.applyOrderDiscount(delCatalogo) },
            8_500 to { it.onReferralCodeChange("ANA-2026"); it.validateReferralCode() },
        ).forEach { (total, poner) ->
            val viewModel = createViewModel()
            val enCamino = aplicandoLento(viewModel)

            poner(viewModel)

            enCamino.llegaTarde(viewModel)
            assertEquals(total, viewModel.cartState.value.totalCents)
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D16 otro descuento mientras valida el referido - la respuesta tardía no lo reemplaza`() = runTest {
        coEvery { discountRepository.validateCoupon(any(), "VEINTE", any(), any()) } returns Result.success(cupon("VEINTE", 20))
        listOf<suspend (CheckoutViewModel) -> Unit>(
            { it.applyManualOrderDiscount(2_000, "Detalle") },
            { assertTrue(it.validateAndApplyCoupon("VEINTE").isSuccess) },
        ).forEach { poner ->
            val viewModel = createViewModel()
            val respuesta = validandoLento(viewModel)

            poner(viewModel)
            respuesta.complete(validoDe15)

            assertEquals(ReferralCaptureUiState.Idle, viewModel.referralValidation.value)
            assertEquals(8_000, viewModel.cartState.value.totalCents)
            assertEquals(null, viewModel.cartState.value.manualDiscountSource)
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D16 la misma venta sigue abierta - el cupón lento sí entra, sobre todo el carrito`() = runTest {
        val viewModel = createViewModel()
        val enCamino = aplicandoLento(viewModel)

        viewModel.addCustomAmount("Extra", 10_000)
        enCamino.respuesta.complete(Result.success(cupon()))

        assertTrue(enCamino.resultado.await().isSuccess)
        assertEquals("DESC10", viewModel.cartState.value.couponCode)
        assertEquals(18_000, viewModel.cartState.value.totalCents)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `D16 quitar lo que ya estaba puesto no es arrepentirse del cupón que se valida`() = runTest {
        // Codex r1 #2: «Intentar otro código» de un referido rechazado es clearReferral(), y soltaba también el cupón.
        coEvery { validateReferralUseCase(any(), "NO-EXISTE", "c-1") } returns
            Result.success(ReferralValidationResult.Invalid(ReferralValidationResult.Reason.CODE_NOT_FOUND))
        listOf<Pair<(CheckoutViewModel) -> Unit, (CheckoutViewModel) -> Unit>>(
            { vm: CheckoutViewModel -> vm.onReferralCodeChange("NO-EXISTE"); vm.validateReferralCode() } to { it.clearReferral() },
            { vm: CheckoutViewModel -> vm.applyManualOrderDiscount(500, "Detalle") } to { it.clearManualOrderDiscount(); it.applyOrderDiscount(null) },
        ).forEach { (poner, quitar) ->
            val viewModel = createViewModel()
            viewModel.selectCustomer(fakeCustomer("c-1"))
            viewModel.addProduct(fakeProduct(priceCents = 10_000))
            poner(viewModel)
            val respuesta = CompletableDeferred<Result<CouponCode>>()
            coEvery { discountRepository.validateCoupon(any(), "DESC10", any(), any()) } coAnswers { respuesta.await() }
            val resultado = async(testDispatcher) { viewModel.validateAndApplyCoupon("DESC10") }

            quitar(viewModel)
            respuesta.complete(Result.success(cupon()))

            assertTrue(resultado.await().isSuccess)
            assertEquals(9_000, viewModel.cartState.value.totalCents)
            assertEquals("", viewModel.referralCode.value)
            viewModel.viewModelScope.cancel()
        }
    }
}
