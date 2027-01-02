package com.jaac.avoqado_tpv.features.checkout.presentation

import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.interceptors.TokenAuthenticator
import com.jaac.avoqado_tpv.core.di.NetworkModule
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.checkout.sinAutomaticos
import com.jaac.avoqado_tpv.features.checkout.VentaSinRedEnMemoria
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.ordering.data.api.CustomerApiService
import com.jaac.avoqado_tpv.features.ordering.data.dto.AnticipoSinUsarDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.AnticiposSinUsarResponse
import com.jaac.avoqado_tpv.features.ordering.data.dto.CuentaDeCitaDto
import com.jaac.avoqado_tpv.features.ordering.data.repository.CustomerRepositoryImpl
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerRepository
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.PaymentStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.util.TimeZone

/**
 * hz:0e9fdf20:D1 · Al elegir en «Cobrar» a un cliente que ya pagó en línea el anticipo de su cita de hoy, la terminal lo avisa, y también
 * si la cuenta de esa cita ya está abierta o ya se cobró. Es sólo un aviso: sin red no pregunta, si falla o tarda no enseña nada, y nunca toca el carrito, la llave de la venta ni el cobro.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CheckoutAnticipoDelClienteTest {

    private lateinit var clientes: CustomerRepository
    private lateinit var ordenes: OrderRepository
    private lateinit var pagos: PendingPaymentDao
    private lateinit var almacen: SecureStorage
    private lateinit var conexion: ConnectionStateManager
    private lateinit var aparato: VentaSinRedEnMemoria
    private val enviados = mutableListOf<TpvCreateOrderWithItemsRequest>()

    private val ana = cliente("c-ana", "Ana")
    private val beto = cliente("c-beto", "Beto")

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Unconfined
        VenueTimeZone.invalidateCache()
        clientes = mockk(relaxed = true)
        coEvery { clientes.anticiposSinUsar(any(), any()) } returns Result.success(AnticiposSinUsarResponse())
        ordenes = mockk(relaxed = true)
        coEvery { ordenes.createOrderWithItems(any(), capture(enviados), any()) } returns Result.success(orden())
        pagos = mockk(relaxed = true) {
            every { contarVentasGuardadas(any()) } returns MutableStateFlow(0)
            every { contarConProblema(any()) } returns MutableStateFlow(0)
        }
        almacen = mockk(relaxed = true) {
            every { getVenueId() } returns "venue-1"
            every { getStaffId() } returns "staff-1"
            every { getStaffName() } returns "María"
            every { getVenueTimezone() } returns "America/Mexico_City"
            every { getTpvSettings() } returns TpvSettings(restaurantModeEnabled = true)
        }
        conexion = ConnectionStateManager() // arranca con red
        aparato = VentaSinRedEnMemoria()
    }

    @After
    fun tearDown() {
        soltarMain()
        CheckoutViewModel.despachadorDelCatalogo = Dispatchers.Default
        VenueTimeZone.invalidateCache()
    }

    private fun viewModel() = CheckoutViewModel(
        productRepository = mockk(relaxed = true) { coEvery { getCategories(any()) } returns Result.success(emptyList()) },
        customerRepository = clientes,
        orderRepository = ordenes,
        discountRepository = mockk(relaxed = true),
        savedCartsRepository = mockk(relaxed = true) { coEvery { observeAll() } returns MutableStateFlow(emptyList()) },
        mosaicRepository = mockk(relaxed = true) { coEvery { observe(any()) } returns MutableStateFlow(emptyList()) },
        activeCartState = ActiveCartState(),
        secureStorage = almacen,
        validateReferralUseCase = mockk(relaxed = true),
        productDao = mockk(relaxed = true) { coEvery { getAllProducts(any()) } returns emptyList() },
        productCategoryDao = mockk(relaxed = true) { coEvery { getAllCategories(any()) } returns emptyList() },
        catalogoGuardado = mockk { coEvery { refrescar(any()) } returns Result.success(emptyList()) },
        connectionStateManager = conexion,
        ventaSinRed = aparato,
        impresoraDeVentaGuardada = mockk(relaxed = true),
        pendingPaymentDao = pagos,
        ponAutomaticos = sinAutomaticos(),
        permissionsRepository = mockk(relaxed = true) {
            coEvery { hasPermission(any()) } returns true
            every { ultimaListaGuardada() } returns setOf("orders:create")
        },
        autorizacionDeGerente = mockk(), // sin respuestas: si el aviso pidiera un PIN, truena
    )

    private fun cliente(id: String, nombre: String) = Customer(
        id = id, firstName = nombre, lastName = null, email = null, phone = null, loyaltyPoints = 0, totalVisits = 0,
        totalSpent = BigDecimal.ZERO, customerGroup = null, descuentoDelCliente = null,
    )

    /** 22:00 UTC = 4:00 p. m. en la Ciudad de México. */
    private fun anticipo(nombre: String?, importe: String = "300", inicia: String = "2026-12-25T22:00:00.000Z") =
        AnticipoSinUsarDto(reservationId = "r-1", guestName = nombre, startsAt = inicia, serviceName = "Corte", amount = importe)

    private fun texto(quien: String, importe: String = "$300.00", hora: String = "4:00 p. m.") = AvisoDeAnticipo(
        corto = "No le cobres completo: ${if (quien == "Este cliente") "este cliente" else quien} trae $importe de anticipo de su cita de hoy.",
        completo = "$quien trae $importe de anticipo (cita de hoy, $hora).",
    )

    private fun trae(cliente: Customer, vararg anticipos: AnticipoSinUsarDto, cuentas: List<CuentaDeCitaDto> = emptyList()) {
        coEvery { clientes.anticiposSinUsar("venue-1", cliente.id) } returns Result.success(AnticiposSinUsarResponse(anticipos.toList(), cuentas))
    }

    /** La cuenta de su corte (p-1), de hoy a las 10:00 a. m. */
    private fun cuenta(
        falta: String, nombre: String? = "Ana", inicia: String = "2026-12-25T16:00:00.000Z", folio: String? = "RES-12241430",
        productos: List<String>? = listOf("p-1"),
    ) = CuentaDeCitaDto(guestName = nombre, startsAt = inicia, orderNumber = folio, productIds = productos, remaining = falta)

    private val faltanQuinientos = AvisoDeAnticipo(
        corto = "No cobres aquí la cita de Ana: su cuenta está en «Cuentas por cobrar».",
        completo = "La cuenta de la cita de Ana de hoy a las 10:00 a. m. ya está abierta, con su anticipo descontado: faltan $500.00. En el " +
            "inicio, toca «Cuentas por cobrar» y cóbrala ahí (RES-12241430). Si su servicio está en esta venta, quítalo.",
        sinUsar = false,
    )
    private val yaCobrada = AvisoDeAnticipo(
        corto = "La cita de Ana de hoy ya se cobró.",
        completo = "La cita de Ana de hoy a las 10:00 a. m. ya se cobró. Si es la que estás cobrando, quítala de esta venta. Si se la " +
            "reembolsaron, cobra sólo lo que le devolvieron.",
        sinUsar = false,
        soloCon = listOf("p-1"),
    )

    private fun producto(id: String) = Product(
        id = id, name = "Servicio $id", sku = id, price = BigDecimal("800.00"), categoryId = "cat-1", categoryName = "Servicios",
        description = null, emoji = "", imageUrl = null, available = true, catalogAt = null,
    )

    private fun carrito() = CartState(
        items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 10000)),
        selectedStaffId = "staff-1",
        selectedStaffName = "María",
    )

    private fun orden() = Order(
        id = "ord-1", orderNumber = "T-001", venueId = "venue-1", tableId = null, tableName = null, covers = 1, waiterId = "staff-1",
        waiterName = "María", status = OrderStatus.OPEN, kitchenStatus = KitchenStatus.PENDING, paymentStatus = PaymentStatus.PENDING,
        orderType = OrderType.TAKEOUT, items = emptyList(), subtotal = BigDecimal.ZERO, tax = BigDecimal.ZERO, total = BigDecimal.ZERO,
        notes = null, createdAt = java.time.Instant.now(), updatedAt = java.time.Instant.now(), version = 1,
    )

    // ── El texto ─────────────────────────────────────────────────────────

    @Test
    fun `el texto dice quien, cuanto y a que hora, con y sin nombre y con centavos`() {
        val zona = VenueTimeZone.MEXICO
        assertEquals(texto("Ana"), textoDelAnticipo(anticipo("Ana"), zona))
        assertEquals(texto("Ana"), textoDelAnticipo(anticipo(" Ana "), zona))
        assertEquals(texto("Este cliente"), textoDelAnticipo(anticipo(null), zona))
        assertEquals(texto("Este cliente"), textoDelAnticipo(anticipo("  "), zona))
        assertEquals(texto("Ana", importe = "$1,250.50"), textoDelAnticipo(anticipo("Ana", importe = "1250.5"), zona))
    }

    @Test
    fun `la hora es la del negocio y no la del aparato`() {
        val delAparato = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals(texto("Ana", hora = "4:00 p. m."), textoDelAnticipo(anticipo("Ana"), VenueTimeZone.zona("America/Mexico_City")))
            assertEquals(texto("Ana", hora = "5:00 p. m."), textoDelAnticipo(anticipo("Ana"), VenueTimeZone.zona("America/Cancun")))
        } finally {
            TimeZone.setDefault(delAparato)
        }
        val zona = VenueTimeZone.MEXICO
        assertEquals(texto("Ana", hora = "9:05 a. m."), textoDelAnticipo(anticipo("Ana", inicia = "2026-12-25T15:05:00.000Z"), zona))
        assertEquals(texto("Ana", hora = "12:30 p. m."), textoDelAnticipo(anticipo("Ana", inicia = "2026-12-25T18:30:00.000Z"), zona))
        assertEquals(texto("Ana", hora = "12:15 a. m."), textoDelAnticipo(anticipo("Ana", inicia = "2026-12-25T06:15:00.000Z"), zona))
    }

    @Test
    fun `un importe o una hora que no se leen no dan aviso ni truenan`() {
        val zona = VenueTimeZone.MEXICO
        assertNull(textoDelAnticipo(anticipo("Ana", importe = ""), zona))
        assertNull(textoDelAnticipo(anticipo("Ana", importe = "trescientos"), zona))
        assertNull(textoDelAnticipo(anticipo("Ana", inicia = "hoy a las 4"), zona))
        // Gson deja en null lo que no venga, aunque el tipo diga que no.
        assertNull(textoDelAnticipo(Gson().fromJson("""{"reservationId":"r-1","guestName":"Ana"}""", AnticipoSinUsarDto::class.java), zona))
    }

    @Test
    fun `la cuenta con saldo dice cuanto falta y donde cobrarla, con y sin folio y con y sin nombre`() {
        val zona = VenueTimeZone.MEXICO
        assertEquals(faltanQuinientos, textoDeLaCuenta(cuenta("500"), zona))
        val sinFolio = faltanQuinientos.copy(completo = faltanQuinientos.completo.replace(" (RES-12241430)", ""))
        assertEquals(sinFolio, textoDeLaCuenta(cuenta("500", folio = null), zona))
        assertEquals(sinFolio, textoDeLaCuenta(cuenta("500", folio = " "), zona))

        val sinNombre = textoDeLaCuenta(cuenta("1250.5", nombre = " ", inicia = "2026-12-25T19:05:00.000Z"), zona)!!
        assertEquals("No cobres aquí la cita de este cliente: su cuenta está en «Cuentas por cobrar».", sinNombre.corto)
        assertTrue(sinNombre.completo, sinNombre.completo.startsWith("La cuenta de la cita de este cliente de hoy a la 1:05 p. m. ya está abierta, "))
        assertTrue(sinNombre.completo, "faltan $1,250.50." in sinNombre.completo)

        val deMesa = textoDeLaCuenta(cuenta("500").copy(isTableOrder = true), zona)!!
        assertEquals("No cobres aquí la cita de Ana: su cuenta está en «Mesas».", deMesa.corto)
        assertTrue(deMesa.completo, "En el inicio, toca «Mesas» y cóbrala ahí (RES-12241430)." in deMesa.completo)
    }

    /** hz:6099256e:D1 · El Inicio enseña «Mesas» sólo si la terminal lo tiene prendido: sin él, el aviso mandaba a un botón que no existe. */
    @Test
    fun `sin Mesas en esta terminal, la cuenta de una mesa se cobra donde se atienden las mesas`() = runTest {
        every { almacen.getTpvSettings() } returns TpvSettings(restaurantModeEnabled = false)
        trae(ana, anticipo("Ana"), cuentas = listOf(cuenta("500").copy(isTableOrder = true), cuenta("300")))
        val vm = viewModel()
        vm.selectCustomer(ana)

        val (sinUsar, deMesa, deCita) = vm.avisosDeAnticipo.value
        assertEquals("No cobres aquí la cita de Ana: su cuenta está en una mesa.", deMesa.corto)
        assertEquals(
            "La cuenta de la cita de Ana de hoy a las 10:00 a. m. ya está abierta, con su anticipo descontado: faltan $500.00. Esta terminal " +
                "no tiene «Mesas»: cóbrala en la terminal o la tablet donde se atienden las mesas (RES-12241430). Si su servicio está en " +
                "esta venta, quítalo.",
            deMesa.completo,
        )
        assertTrue(deCita.completo, "En el inicio, toca «Cuentas por cobrar» y cóbrala ahí (RES-12241430)." in deCita.completo)
        assertFalse(sinUsar.conMesas)
    }

    @Test
    fun `la cuenta ya cobrada lo dice, con que hacer si se reembolso, y lleva los servicios de la cita`() {
        val zona = VenueTimeZone.MEXICO
        for (cero in listOf("0", "0.00")) assertEquals(yaCobrada, textoDeLaCuenta(cuenta(cero), zona))
        assertEquals("Sin servicios, sólo con un importe suelto", emptyList<String>(), textoDeLaCuenta(cuenta("0", productos = null), zona)?.soloCon)
        assertEquals("La cita de este cliente de hoy ya se cobró.", textoDeLaCuenta(cuenta("0", nombre = null), zona)?.corto)
    }

    /** hz:4088e050:D1 · El giro sale del aparato; sin él, «cita», como antes. */
    @Test
    fun `en un restaurante dice reserva y nunca cita ni servicio`() = runTest {
        every { almacen.getVenueType() } returns "RESTAURANT"
        trae(ana, anticipo("Ana"), cuentas = listOf(cuenta("500"), cuenta("0")))
        val vm = viewModel()
        vm.selectCustomer(ana)
        vm.addCustomAmount("", 80000)

        val avisos = vm.avisosDeAnticipo.value
        assertEquals(
            listOf(
                "No le cobres completo: Ana trae $300.00 de anticipo de su reserva de hoy.",
                "Ana trae $300.00 de anticipo (reserva de hoy, 4:00 p. m.).",
                "No cobres aquí la reserva de Ana: su cuenta está en «Cuentas por cobrar».",
                "La cuenta de la reserva de Ana de hoy a las 10:00 a. m. ya está abierta, con su anticipo descontado: faltan $500.00. En el " +
                    "inicio, toca «Cuentas por cobrar» y cóbrala ahí (RES-12241430). Si algo de esa cuenta está en esta venta, quítalo.",
                "La reserva de Ana de hoy ya se cobró.",
                "La reserva de Ana de hoy a las 10:00 a. m. ya se cobró. Si es la que estás cobrando, quítala de esta venta. Si se la " +
                    "reembolsaron, cobra sólo lo que le devolvieron.",
            ),
            avisos.flatMap { listOf(it.corto, it.completo) },
        )
    }

    /** hz:0e9fdf20:D4 · Con el JSON del SERVIDOR: uno anterior no manda `paidWhenBooking`. */
    @Test
    fun `lo pagado al reservar es un deposito, y sin el campo sigue siendo un anticipo`() {
        fun avisos(campo: String): List<AvisoDeAnticipo> {
            val cita = """"guestName":"Ana","orderNumber":"RES-12241430","productIds":["p-1"],"startsAt":"2026-12-25T"""
            val respuesta = Gson().fromJson(
                """{"deposits":[{${cita}22:00:00.000Z","amount":"300"$campo}],""" +
                    """"accounts":[{${cita}16:00:00.000Z","remaining":"500"$campo},{${cita}16:00:00.000Z","remaining":"0"$campo}]}""",
                AnticiposSinUsarResponse::class.java,
            )
            val zona = VenueTimeZone.MEXICO
            return respuesta.deposits!!.map { textoDelAnticipo(it, zona)!! } + respuesta.accounts!!.map { textoDeLaCuenta(it, zona)!! }
        }
        for (campo in listOf("", ""","paidWhenBooking":false""", ""","paidWhenBooking":null""")) {
            assertEquals(campo, listOf(texto("Ana"), faltanQuinientos, yaCobrada), avisos(campo))
        }

        val (sinUsar, conSaldo, cobrada) = avisos(""","paidWhenBooking":true""")
        assertEquals("No le cobres completo: Ana trae $300.00 de depósito de su cita de hoy.", sinUsar.corto)
        assertEquals("Ana trae $300.00 de depósito (cita de hoy, 4:00 p. m.).", sinUsar.completo)
        assertEquals(faltanQuinientos.corto, conSaldo.corto)
        assertEquals(
            "La cuenta de la cita de Ana de hoy a las 10:00 a. m. ya está abierta, con su depósito descontado: faltan $500.00. En el " +
                "inicio, toca «Cuentas por cobrar» y cóbrala ahí (RES-12241430). Si su servicio está en esta venta, quítalo.",
            conSaldo.completo,
        )
        assertEquals(yaCobrada.corto to yaCobrada.completo, cobrada.corto to cobrada.completo)
    }

    @Test
    fun `una cuenta sin importe o sin hora que se lean no da aviso ni truena`() {
        val zona = VenueTimeZone.MEXICO
        assertNull(textoDeLaCuenta(cuenta("quinientos"), zona))
        assertNull(textoDeLaCuenta(cuenta(""), zona))
        assertNull(textoDeLaCuenta(cuenta("500", inicia = "hoy a las 10"), zona))
        assertNull(textoDeLaCuenta(Gson().fromJson("""{"guestName":"Ana"}""", CuentaDeCitaDto::class.java), zona))
    }

    // ── La cuenta de la cita ─────────────────────────────────────────────

    @Test
    fun `la cuenta con saldo sale con la venta vacia, con otro producto y con el suyo, y no toca la venta`() = runTest {
        trae(ana, cuentas = listOf(cuenta("no se lee"), cuenta("500")))
        val vm = viewModel()
        vm.selectCustomer(ana)
        assertEquals(listOf(faltanQuinientos), vm.avisosDeAnticipo.value)

        for (id in listOf("p-otro", "p-1")) {
            vm.addProduct(producto(id))
            assertEquals(id, listOf(faltanQuinientos), vm.avisosDeAnticipo.value)
        }
        assertEquals("El aviso no quita nada", 2, vm.cartState.value.items.size)
        assertTrue(vm.prepareForPayment().isSuccess)
        coVerify(exactly = 1) { clientes.anticiposSinUsar(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `la cita ya cobrada sale solo mientras la venta traiga su servicio o un importe suelto`() = runTest {
        trae(ana, cuentas = listOf(cuenta("0")))
        val vm = viewModel()
        vm.selectCustomer(ana)
        fun saleHastaQueSeQuite(que: String, agrega: () -> Unit) {
            agrega()
            assertEquals(que, listOf(yaCobrada), vm.avisosDeAnticipo.value)
            vm.removeItem(vm.cartState.value.items.last().id)
            assertTrue("se quitó $que", vm.avisosDeAnticipo.value.isEmpty())
        }
        assertTrue("venta vacía", vm.avisosDeAnticipo.value.isEmpty())
        saleHastaQueSeQuite("un importe suelto, que puede ser su cita") { vm.addCustomAmount("", 80000) }

        vm.addProduct(producto("p-otro"))
        assertTrue("otro producto", vm.avisosDeAnticipo.value.isEmpty())
        saleHastaQueSeQuite("otro producto y un importe suelto") { vm.addCustomAmount("", 80000) }
        saleHastaQueSeQuite("otro producto y su servicio") { vm.addProduct(producto("p-1")) }
        coVerify(exactly = 1) { clientes.anticiposSinUsar(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `primero el anticipo sin usar, luego la cuenta con saldo y al final la ya cobrada`() = runTest {
        trae(ana, anticipo("Ana"), cuentas = listOf(cuenta("0"), cuenta("500")))
        val vm = viewModel()
        vm.addProduct(producto("p-1"))
        vm.selectCustomer(ana)

        assertEquals(listOf(texto("Ana"), faltanQuinientos, yaCobrada), vm.avisosDeAnticipo.value)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `cambiar o quitar al cliente borra tambien sus cuentas, aunque el siguiente no conteste`() = runTest {
        trae(ana, cuentas = listOf(cuenta("500"), cuenta("0")))
        coEvery { clientes.anticiposSinUsar("venue-1", "c-beto") } coAnswers { awaitCancellation() }
        val vm = viewModel()
        vm.addProduct(producto("p-1"))

        for (siguiente in listOf(beto, null)) {
            vm.selectCustomer(ana)
            assertEquals(listOf(faltanQuinientos, yaCobrada), vm.avisosDeAnticipo.value)
            vm.selectCustomer(siguiente)
            assertTrue(vm.avisosDeAnticipo.value.isEmpty())
            vm.addProduct(producto("p-1"))
            assertTrue("Lo que se agregue ya no es de Ana", vm.avisosDeAnticipo.value.isEmpty())
        }
        vm.viewModelScope.cancel()
    }

    // ── Elegir, cambiar y quitar al cliente ──────────────────────────────

    @Test
    fun `al elegir al cliente avisa con el nombre de la cita y la hora del negocio, uno por cita`() = runTest {
        every { almacen.getVenueTimezone() } returns "America/Cancun"
        trae(ana, anticipo("Luis"), anticipo("Ana", importe = "no se lee"), anticipo(null, importe = "80.5", inicia = "2026-12-25T23:30:00.000Z"))
        val vm = viewModel()
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())

        vm.selectCustomer(ana)

        assertEquals(
            listOf(texto("Luis", hora = "5:00 p. m."), texto("Este cliente", importe = "$80.50", hora = "6:30 p. m.")),
            vm.avisosDeAnticipo.value,
        )
        coVerify(exactly = 1) { clientes.anticiposSinUsar(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `cambiar de cliente con la consulta en el aire deja solo lo del segundo`() = runTest {
        val deAna = CompletableDeferred<Result<AnticiposSinUsarResponse>>()
        val deBeto = CompletableDeferred<Result<AnticiposSinUsarResponse>>()
        coEvery { clientes.anticiposSinUsar("venue-1", "c-ana") } coAnswers { deAna.await() }
        coEvery { clientes.anticiposSinUsar("venue-1", "c-beto") } coAnswers { deBeto.await() }
        val vm = viewModel()

        vm.selectCustomer(ana)
        vm.selectCustomer(beto)
        deAna.complete(Result.success(AnticiposSinUsarResponse(listOf(anticipo("Ana")))))
        assertTrue("El de Ana llegó tarde", vm.avisosDeAnticipo.value.isEmpty())
        deBeto.complete(Result.success(AnticiposSinUsarResponse(listOf(anticipo("Beto")))))

        assertEquals(listOf(texto("Beto")), vm.avisosDeAnticipo.value)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `cambiar o quitar al cliente borra su aviso al instante, aunque el siguiente no conteste`() = runTest {
        trae(ana, anticipo("Ana"))
        coEvery { clientes.anticiposSinUsar("venue-1", "c-beto") } coAnswers { awaitCancellation() }
        val vm = viewModel()

        vm.selectCustomer(ana)
        assertEquals(listOf(texto("Ana")), vm.avisosDeAnticipo.value)
        vm.selectCustomer(beto)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())

        vm.selectCustomer(ana)
        assertEquals(listOf(texto("Ana")), vm.avisosDeAnticipo.value)
        vm.selectCustomer(null)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        vm.viewModelScope.cancel()
    }

    // ── Sin red, con errores y con demora ────────────────────────────────

    @Test
    fun `sin red no se pregunta, ni con el cliente de una venta que vuelve`() = runTest {
        trae(ana, anticipo("Ana"))
        conexion.setInternetConnected(false)
        aparato.carritos["venue-1"] = VentaSinRedEnMemoria.Guardado("llave-1", carrito(), ana, System.currentTimeMillis())

        val vm = viewModel()

        assertEquals("c-ana", vm.selectedCustomer.value?.id)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        coVerify(exactly = 0) { clientes.anticiposSinUsar(any(), any()) }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `si la consulta falla o truena no hay aviso, y el siguiente cliente si pregunta`() = runTest {
        coEvery { clientes.anticiposSinUsar("venue-1", "c-ana") } returns Result.failure(Exception("HTTP 500"))
        val vm = viewModel()
        vm.selectCustomer(ana)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        assertNull(vm.aviso.value)

        coEvery { clientes.anticiposSinUsar("venue-1", "c-beto") } throws IllegalStateException("boom")
        vm.selectCustomer(beto)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        assertNull(vm.aviso.value)

        trae(ana, anticipo("Ana"))
        vm.selectCustomer(ana)
        assertEquals(listOf(texto("Ana")), vm.avisosDeAnticipo.value)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `un elemento nulo en la lista no truena y el siguiente cliente si pregunta`() = runTest {
        val respuesta = Gson().fromJson("""{"deposits":[null]}""", AnticiposSinUsarResponse::class.java)
        coEvery { clientes.anticiposSinUsar("venue-1", "c-ana") } returns Result.success(respuesta)
        trae(beto, anticipo("Beto"))
        val vm = viewModel()

        vm.selectCustomer(ana)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        vm.selectCustomer(beto)
        assertEquals(listOf(texto("Beto")), vm.avisosDeAnticipo.value)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `a los 5 segundos deja de esperar`() = runTest {
        coEvery { clientes.anticiposSinUsar("venue-1", "c-ana") } coAnswers { delay(4_900); Result.success(AnticiposSinUsarResponse(listOf(anticipo("Ana")))) }
        coEvery { clientes.anticiposSinUsar("venue-1", "c-beto") } coAnswers { delay(5_100); Result.success(AnticiposSinUsarResponse(listOf(anticipo("Beto")))) }
        val vm = viewModel()

        vm.selectCustomer(ana)
        advanceTimeBy(4_901)
        assertEquals("Red lenta, pero a tiempo", listOf(texto("Ana")), vm.avisosDeAnticipo.value)

        vm.selectCustomer(beto)
        advanceTimeBy(10_000)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test
    fun `con la consulta en el aire se cobra igual que hoy`() = runTest {
        coEvery { clientes.anticiposSinUsar(any(), any()) } coAnswers { awaitCancellation() }
        val vm = viewModel()
        vm.addCustomAmount("Importe", 5000)
        val antes = vm.cartState.value

        vm.selectCustomer(ana)

        assertEquals(antes, vm.cartState.value)
        assertFalse(vm.ventaEnPreparacion.value)
        assertTrue(vm.prepareForPayment().isSuccess)
        coVerify(exactly = 1) { clientes.anticiposSinUsar("venue-1", "c-ana") }
        vm.viewModelScope.cancel()
    }

    @Test
    fun `por HTTP - 200 trae la lista, y 403, 404, 500 o un cuerpo ilegible son un fallo sin lista`() {
        val servidor = MockWebServer()
        try {
            val api = NetworkModule.provideRetrofit(OkHttpClient(), servidor.url("/api/v1/").toString()).create(CustomerApiService::class.java)
            val repo = CustomerRepositoryImpl(api)
            fun pedir(codigo: Int, cuerpo: String): Result<AnticiposSinUsarResponse> {
                servidor.enqueue(MockResponse().setResponseCode(codigo).setBody(cuerpo))
                return runBlocking { repo.anticiposSinUsar("venue-1", "c-ana") }
            }

            val cita = """{"reservationId":"r-1","guestName":null,"startsAt":"2026-12-25T22:00:00.000Z","serviceName":null,"amount":"300"}"""
            // Un SERVIDOR anterior no manda `accounts`.
            assertEquals(AnticiposSinUsarResponse(listOf(anticipo(null).copy(serviceName = null))), pedir(200, """{"deposits":[$cita]}""").getOrThrow())
            val peticion = servidor.takeRequest()
            assertEquals("/api/v1/mobile/venues/venue-1/customers/c-ana/unused-deposits", peticion.path)
            assertEquals("Nadie la pidió en pantalla", "1", peticion.getHeader(TokenAuthenticator.SEGUNDO_PLANO))
            val cuenta = """{"reservationId":"r-2","guestName":"Ana","startsAt":"2026-12-25T16:00:00.000Z","serviceName":"Corte","orderId":"o-1",""" +
                """"orderNumber":"RES-12241430","isTableOrder":false,"productIds":["p-1"],"amount":"300","remaining":"500"}"""
            assertEquals(AnticiposSinUsarResponse(emptyList(), listOf(cuenta("500").copy(isTableOrder = false))), pedir(200, """{"deposits":[],"accounts":[$cuenta]}""").getOrThrow())
            assertEquals(AnticiposSinUsarResponse(), pedir(200, "{}").getOrThrow())

            for (codigo in listOf(403, 404, 500)) assertTrue("HTTP $codigo", pedir(codigo, """{"message":"no"}""").isFailure)
            assertTrue("cuerpo ilegible", pedir(200, "<html>portal del WiFi</html>").isFailure)
        } finally {
            servidor.shutdown()
        }
    }

    /** Con la sesión vencida, renovarla desde aquí taparía «Cobrar» con «Verificando sesión…» o mandaría al PIN a media venta. */
    @Test
    fun `un 401 no renueva la sesion ni tapa Cobrar, solo no hay aviso`() {
        val servidor = MockWebServer()
        try {
            val sesion = mockk<SessionManager>(relaxed = true)
            val conSesion = OkHttpClient.Builder().authenticator(TokenAuthenticator(almacen, { mockk(relaxed = true) }, sesion)).build()
            val api = NetworkModule.provideRetrofit(conSesion, servidor.url("/api/v1/").toString()).create(CustomerApiService::class.java)
            servidor.enqueue(MockResponse().setResponseCode(401))

            assertTrue(runBlocking { CustomerRepositoryImpl(api).anticiposSinUsar("venue-1", "c-ana") }.isFailure)

            verify { sesion wasNot Called }
            assertEquals("No se reintenta", 1, servidor.requestCount)
        } finally {
            servidor.shutdown()
        }
    }

    // ── La venta que vuelve y la que termina ─────────────────────────────

    @Test
    fun `la venta a medias que vuelve pregunta una vez y conserva su carrito y su llave`() = runTest {
        trae(ana, anticipo("Ana"))
        val guardado = carrito()
        aparato.carritos["venue-1"] = VentaSinRedEnMemoria.Guardado("llave-1", guardado, ana, System.currentTimeMillis())

        val vm = viewModel()

        assertEquals(listOf(texto("Ana")), vm.avisosDeAnticipo.value)
        assertEquals(guardado, vm.cartState.value)
        vm.actualizarEstadoDeCobrar()
        vm.prepareForPayment().getOrThrow()
        assertEquals("llave-1", enviados.single().externalId)
        coVerify(exactly = 1) { clientes.anticiposSinUsar(any(), any()) }
        vm.viewModelScope.cancel()
    }

    /** Al volver de una venta ya cobrada con la misma pantalla viva, «Cobrar» suelta al cliente: su aviso no se queda para el que sigue. */
    @Test
    fun `al terminar la venta el cliente se suelta y su aviso se va`() = runTest {
        trae(ana, anticipo("Ana"))
        val vm = viewModel()
        vm.addCustomAmount("Importe", 5000)
        vm.selectCustomer(ana)
        conexion.setInternetConnected(false)
        vm.prepareForPayment().getOrThrow()
        assertEquals("El cliente sigue elegido", listOf(texto("Ana")), vm.avisosDeAnticipo.value)

        // Se cobró en efectivo: la llave ya tiene su fila de pago.
        val llave = aparato.carritos.getValue("venue-1").llave
        aparato.llavesConFila += llave
        coEvery { pagos.existeFilaConLlave(llave) } returns true
        vm.actualizarEstadoDeCobrar()

        assertNull(vm.selectedCustomer.value)
        assertTrue(vm.avisosDeAnticipo.value.isEmpty())
        vm.viewModelScope.cancel()
    }
}
