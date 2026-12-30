package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.checkout.sinAutomaticos
import com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.presentation.components.ProductGridView
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductCategory
import com.jaac.avoqado_tpv.features.permissions.di.PermissionsEntryPoint
import com.jaac.avoqado_tpv.soltarMain
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * hz:2218efb2:D2. En «Cobrar», «atrás» del aparato sacaba al Inicio desde cualquier lado (una acción de Atajos, la búsqueda, el escáner) y
 * la venta capturada se perdía sin aviso. Aquí corre la pantalla real dentro de un NavHost real, con el «atrás» del aparato.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = AtrasEnCobrarTest.AppConHilt::class, sdk = [28], qualifiers = "w360dp-h640dp-xhdpi")
class AtrasEnCobrarTest {
    /** «Cobrar» le pide el plan a Hilt por la aplicación; aquí no hay plan conocido (nada bloqueado). */
    class AppConHilt : Application(), GeneratedComponentManager<Any> {
        private val componente = mockk<PermissionsEntryPoint>(relaxed = true, moreInterfaces = arrayOf(GeneratedComponent::class)) {
            every { planManager() } returns mockk(relaxed = true) { every { planInfo } returns MutableStateFlow(null) }
        }

        override fun generatedComponent(): Any = componente
    }

    /** Las pruebas no cargan los recursos de las librerías: los textos de accesibilidad de Material (campos, diálogos) salen vacíos. */
    class ActividadSinRecursos : ComponentActivity() {
        private val sinTextos by lazy {
            val r = super.getResources()
            @Suppress("DEPRECATION")
            object : Resources(r.assets, r.displayMetrics, r.configuration) {
                override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            }
        }

        override fun getResources(): Resources = sinTextos
    }

    private val compose = createAndroidComposeRule<ActividadSinRecursos>()

    // Sin manifiesto en las pruebas, la actividad de Compose se registra a mano ANTES de que la regla la abra.
    @get:Rule
    val reglas: TestRule = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ActividadSinRecursos::class.java))
        }
    }).around(compose)

    private val aparato = VentaSinRedEnMemoria()
    private val conexion = ConnectionStateManager()
    private val ordenes = mockk<OrderRepository>(relaxed = true)
    private lateinit var vm: CheckoutViewModel
    private lateinit var nav: NavHostController

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined
        vm = viewModel()
    }

    @After
    fun tearDown() {
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
        soltarMain()
    }

    private fun viewModel() = CheckoutViewModel(
        productRepository = mockk(relaxed = true) { coEvery { getCategories(any()) } returns Result.success(emptyList()) },
        customerRepository = mockk(relaxed = true),
        orderRepository = ordenes,
        discountRepository = mockk(relaxed = true),
        savedCartsRepository = mockk(relaxed = true) { coEvery { observeAll() } returns MutableStateFlow(emptyList()) },
        mosaicRepository = mockk(relaxed = true) { coEvery { observe(any()) } returns MutableStateFlow(emptyList()) },
        activeCartState = ActiveCartState(),
        secureStorage = mockk(relaxed = true) {
            every { getVenueId() } returns "venue-1"
            every { getStaffId() } returns "staff-1"
            every { getStaffName() } returns "María"
        },
        validateReferralUseCase = mockk(relaxed = true),
        productDao = mockk(relaxed = true) { coEvery { getAllProducts(any()) } returns emptyList() },
        productCategoryDao = mockk(relaxed = true) { coEvery { getAllCategories(any()) } returns emptyList() },
        catalogoGuardado = mockk { coEvery { refrescar(any()) } returns Result.success(emptyList()) },
        connectionStateManager = conexion,
        ventaSinRed = aparato,
        impresoraDeVentaGuardada = mockk(relaxed = true),
        pendingPaymentDao = mockk(relaxed = true) {
            every { contarVentasGuardadas(any()) } returns MutableStateFlow(0)
            every { contarConProblema(any()) } returns MutableStateFlow(0)
        },
        autorizacionDeGerente = mockk(relaxed = true),
        ponAutomaticos = sinAutomaticos(),
        permissionsRepository = mockk(relaxed = true) { coEvery { hasPermission(any()) } returns true },
    )

    private val cafe = Product(
        id = "p-1", name = "Café", sku = "p-1", price = BigDecimal("50.00"), categoryId = "cat-1", categoryName = "Bebidas",
        description = null, emoji = "☕", imageUrl = null, available = true, catalogAt = "2026-12-23T15:00:00.000Z",
    )

    private fun abrirCobrar(productos: Int = 0) {
        if (productos > 0) vm.addProduct(cafe, quantity = productos)
        compose.setContent {
            MaterialTheme {
                nav = rememberNavController()
                NavHost(nav, startDestination = "inicio") {
                    composable("inicio") { Text("INICIO") }
                    composable("cobrar") { CheckoutScreen(onNavigateBack = { nav.popBackStack() }, viewModel = vm) }
                }
            }
        }
        compose.runOnIdle { nav.navigate("cobrar") }
        compose.waitForIdle()
        assertEquals("cobrar", ruta())
    }

    private fun ruta() = nav.currentDestination?.route

    private fun atras() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun preguntas() = compose.onAllNodesWithText("Productos en el carrito").fetchSemanticsNodes().size

    /** La cuadrícula de Atajos es perezosa: en 360 × 640 dp las últimas acciones quedan abajo. */
    private fun irALaAccion(accion: String): SemanticsNodeInteraction {
        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("Favoritos") or hasText("Acciones")))
            .performScrollToNode(hasText(accion))
        return compose.onNodeWithText(accion)
    }

    private fun atrasEnLaAccion(accion: String) {
        abrirCobrar(productos = 2)
        compose.onNodeWithText("Atajos").performClick()
        irALaAccion(accion).performClick()
        compose.onNodeWithContentDescription("Regresar").assertIsDisplayed()

        atras()

        assertEquals("«atrás» en «$accion» no sale de Cobrar", "cobrar", ruta())
        compose.onNodeWithContentDescription("Regresar").assertDoesNotExist()
        irALaAccion(accion).assertIsDisplayed()
        assertEquals("La venta sigue", 2, vm.cartState.value.itemCount)
        assertEquals("Regresar de una acción no pregunta nada", 0, preguntas())
    }

    @Test fun `atras en Cortesia regresa a Atajos con la venta completa`() = atrasEnLaAccion("Cortesía")

    @Test fun `atras en Descuento regresa a Atajos`() = atrasEnLaAccion("Descuento")

    @Test fun `atras en Cupon regresa a Atajos`() = atrasEnLaAccion("Cupón")

    @Test fun `atras en Quitar del carrito regresa a Atajos`() = atrasEnLaAccion("Quitar del carrito")

    @Test fun `atras en Pagar despues regresa a Atajos`() = atrasEnLaAccion("Pagar después")

    /** Auditoría r1 #1: cerrar la acción cancela el envío, y la cajera no sabría si la cuenta quedó en el servidor. */
    @Test
    fun `atras mientras se guarda Pagar despues no corta el envio y al terminar vuelve a funcionar`() {
        conexion.setInternetConnected(true)
        val respuesta = CompletableDeferred<Result<Order>>()
        coEvery { ordenes.createOrderWithItems(any(), any()) } coAnswers { respuesta.await() }
        abrirCobrar(productos = 2)
        vm.selectCustomer(Customer("c-1", "Ana", null, null, null, 0, 0, BigDecimal.ZERO, null))
        compose.onNodeWithText("Atajos").performClick()
        irALaAccion("Pagar después").performClick()
        compose.onNodeWithText("Confirmar Pagar después").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Guardando…").assertExists()

        atras()

        compose.onNodeWithText("Guardando…").assertExists()
        assertEquals(0, preguntas())

        // r2 #1: irse el WiFi a medio envío tampoco lo corta.
        conexion.setInternetConnected(false)
        compose.waitForIdle()
        compose.onNodeWithText("Guardando…").assertExists()
        conexion.setInternetConnected(true)

        respuesta.complete(Result.failure(com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(404, "El cliente ya no existe", "El cliente ya no existe")))
        compose.waitForIdle()
        compose.onNodeWithText("Confirmar Pagar después").assertExists()

        atras()
        compose.onNodeWithContentDescription("Regresar").assertDoesNotExist()
        assertEquals(2, vm.cartState.value.itemCount)
    }

    /** Auditoría r1 #2: dentro de una categoría, «atrás» sube a las categorías; no ofrece descartar la venta. */
    @Test
    fun `atras dentro de una categoria regresa a las categorias`() {
        var salidas = 0
        compose.setContent {
            MaterialTheme {
                BackHandler { salidas++ }
                ProductGridView(
                    products = listOf(cafe), categories = listOf(ProductCategory("cat-1", "Bebidas", 1, 1)), isLoading = false, onProductTap = {},
                )
            }
        }
        compose.onNodeWithText("Bebidas").performClick()
        compose.onNodeWithContentDescription("Regresar a categorías").assertIsDisplayed()

        atras()
        compose.onNodeWithContentDescription("Regresar a categorías").assertDoesNotExist()
        assertEquals(0, salidas)

        atras()
        assertEquals("Ya en las categorías, «atrás» es de la pantalla", 1, salidas)
    }

    @Test
    fun `atras en la busqueda la cierra y no sale de Cobrar`() {
        abrirCobrar(productos = 2)
        compose.onNodeWithContentDescription("Buscar").performClick()
        compose.onNodeWithContentDescription("Cerrar búsqueda").assertIsDisplayed()

        atras()

        assertEquals("cobrar", ruta())
        compose.onNodeWithContentDescription("Cerrar búsqueda").assertDoesNotExist()
        assertEquals(0, preguntas())
    }

    @Test
    fun `atras en el escaner lo cierra y no sale de Cobrar`() {
        abrirCobrar(productos = 2)
        compose.onNodeWithContentDescription("Escanear código").performClick()
        compose.waitForIdle()

        atras()

        assertEquals("cobrar", ruta())
        assertEquals("«atrás» cerró el escáner, no preguntó por la venta", 0, preguntas())
        atras()
        assertEquals("Ya sin escáner, «atrás» sí pregunta", 1, preguntas())
    }

    @Test
    fun `con el carrito vacio atras sale al Inicio sin preguntar`() {
        abrirCobrar()
        atras()
        assertEquals("inicio", ruta())
    }

    @Test
    fun `con productos atras pregunta y Volver al carrito los conserva`() {
        abrirCobrar(productos = 3)
        atras()

        assertEquals("cobrar", ruta())
        compose.onNodeWithText("Productos en el carrito").assertIsDisplayed()
        compose.onNodeWithText("Tienes 3 productos en el carrito. Si sales ahora se descartan.").assertIsDisplayed()

        compose.onNodeWithText("Volver al carrito").performClick()
        compose.waitForIdle()
        assertEquals(0, preguntas())
        assertEquals("cobrar", ruta())
        assertEquals(3, vm.cartState.value.itemCount)
    }

    @Test
    fun `la flecha Volver pregunta lo mismo que atras, con el texto en singular`() {
        abrirCobrar(productos = 1)
        compose.onNodeWithContentDescription("Volver").performClick()
        compose.waitForIdle()

        assertEquals("cobrar", ruta())
        compose.onNodeWithText("Tienes 1 producto en el carrito. Si sales ahora se descarta.").assertIsDisplayed()
    }

    @Test
    fun `Descartar y salir se lleva la venta y sale`() {
        abrirCobrar(productos = 2)
        atras()
        compose.onNodeWithText("Descartar y salir").performClick()
        compose.waitForIdle()

        assertEquals("inicio", ruta())
        assertTrue(vm.cartState.value.isEmpty)
    }

    /**
     * Una venta que ya pasó al cobro dejó su copia en el aparato (D34: no debe reaparecer). Si la terminal regresa a Cobrar con ese carrito
     * y se descarta, el siguiente «Cobrar» abre vacío, sin «Recuperamos la venta que estaba a medias».
     */
    @Test
    fun `una venta que ya paso al cobro y se descarta no revive al abrir Cobrar otra vez`() {
        conexion.setInternetConnected(false)
        abrirCobrar(productos = 2)
        runBlocking { vm.prepareForPayment().getOrThrow() }
        assertNotNull("El cobro dejó la copia en el aparato", aparato.carritos["venue-1"])

        atras()
        compose.onNodeWithText("Descartar y salir").performClick()
        compose.waitForIdle()

        assertNull(aparato.carritos["venue-1"])
        val otraVez = viewModel()
        assertTrue(otraVez.cartState.value.isEmpty)
        assertNull(otraVez.aviso.value)
    }

    /** Con «Preparando…» la venta ya está guardada en el aparato y no se puede descartar: se sale como siempre y vuelve al reabrir. */
    @Test
    fun `con la venta preparandose atras sale sin ofrecer descartarla y la copia se queda`() {
        coEvery { ordenes.createOrderWithItems(any(), any()) } coAnswers { CompletableDeferred<Result<Order>>().await() }
        abrirCobrar(productos = 2)
        val cobro = CoroutineScope(Dispatchers.Unconfined)
        cobro.launch { vm.prepareForPayment() }
        compose.waitForIdle()
        assertTrue(vm.ventaEnPreparacion.value)

        atras()

        assertEquals(0, preguntas())
        assertEquals("inicio", ruta())
        assertNotNull(aparato.carritos["venue-1"])
        cobro.cancel()
    }
}
