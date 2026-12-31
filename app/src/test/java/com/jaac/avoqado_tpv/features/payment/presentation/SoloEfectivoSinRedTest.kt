package com.jaac.avoqado_tpv.features.payment.presentation

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result as Respuesta
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.PaymentStatus
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud
import com.jaac.avoqado_tpv.features.payment.domain.MOTIVO_SIN_CUENTA
import com.jaac.avoqado_tpv.features.payment.domain.MOTIVO_SIN_TARJETA
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.cobrarSaltaElLector
import com.jaac.avoqado_tpv.features.payment.domain.hayLectorQueEsperar
import com.jaac.avoqado_tpv.features.payment.domain.decidirMotivoSinTarjeta
import com.jaac.avoqado_tpv.features.payment.domain.rutaDePagoEsperaAlLector
import com.jaac.avoqado_tpv.features.payment.domain.yaCobro
import com.jaac.avoqado_tpv.features.payment.domain.tarjetaSinRed
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEnvironment
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentState
import com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayPaymentViewModel
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * 💵 D2 «Cobrar sin red» (21-oct-2026): el efectivo no espera al lector ni a las cuentas de pago.
 *
 * Hoy, en una PAX que arrancó sin red, ni el efectivo se cobra: verificar las cuentas de pago por red
 * termina en «Sin conexión…» y el lector de Blumon nunca termina de prepararse. Sin red (o con
 * `soloEfectivo`, o con cuentas de respaldo que no se pueden refrescar) la pantalla «Método de pago»
 * sale en sólo efectivo: tarjeta, MSI y cripto en gris con [MOTIVO_SIN_TARJETA]. Con red y cuentas
 * reales, todo como hoy. Blumon corre contra la copia de SANDBOX (la de producción no tiene pruebas
 * unitarias que corran, ver memoria `testproduction-unit-roto-desde-2-8-2`); Nexgo, contra la única.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SoloEfectivoSinRedTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val cuentaReal = MerchantAccount(
        id = "merchant_a",
        serialNumber = "2841548417",
        posId = "376",
        displayName = "Account A",
        environment = MerchantEnvironment.SANDBOX,
        isActive = true,
    )

    private lateinit var conexion: ConnectionStateManager
    private lateinit var cuentas: MerchantRepository
    private lateinit var lector: InitializationManager
    private lateinit var registrarPago: RecordPaymentUseCase
    private val obtenerCuentas: com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase = mockk(relaxed = true)

    private fun recibo() = PaymentReceipt(
        paymentId = "pay-1",
        receiptUrl = "https://receipt.avoqado.io/pay-1",
        accessKey = "k",
        amount = BigDecimal("100.00"),
        tipAmount = BigDecimal.ZERO,
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(TerminalConfig)
        every { TerminalConfig.serialNumber } returns "TEST-SERIAL"
        every { TerminalConfig.brand } returns "PAX"
        every { TerminalConfig.model } returns "A80"
        mockkObject(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler)
        every { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(any()) } just runs

        // La de verdad (arranca conectada): las pruebas la apagan y la prenden como pasa en el aparato.
        conexion = ConnectionStateManager()
        cuentas = mockk(relaxed = true) {
            every { isUsingFallback() } returns false
            coEvery { refreshMerchants() } returns Result.success(Unit)
        }
        // El lector de Blumon que nunca termina de prepararse: lo que pasa en una PAX que arrancó sin red.
        lector = mockk(relaxed = true) {
            every { isInitialized } returns MutableStateFlow(false)
            coEvery { awaitInitialization(any()) } coAnswers { awaitCancellation() }
            coEvery { ensureInitialized(any()) } coAnswers { awaitCancellation() }
        }
        registrarPago = mockk(relaxed = true)
        coEvery { registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
            Result.success(recibo())
        every { obtenerCuentas.invoke() } returns flowOf(listOf(cuentaReal))
    }

    private fun sinRed() {
        conexion.setInternetConnected(false)
        conexion.setServerConnected(false)
    }

    private fun conRed() {
        conexion.setInternetConnected(true)
        conexion.setServerConnected(true)
    }

    /** Espera activa corta a que se cumpla [condicion] (los colectores corren fuera del cuerpo de la prueba). */
    private fun esperarQue(descripcion: String, timeoutMs: Long = 5000, condicion: () -> Boolean) {
        val limite = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < limite) {
            if (condicion()) return
            Thread.sleep(20)
        }
        throw AssertionError("No se cumplió: $descripcion")
    }

    @After
    fun tearDown() {
        unmockkAll()
        soltarMain()
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Blumon (PAX)
    // ═══════════════════════════════════════════════════════════════════════════

    private fun blumon(
        ordenes: OrderRepository = mockk(relaxed = true),
        copiaLocal: OrderSyncCoordinator = mockk(relaxed = true),
        cola: PaymentQueueRepository = mockk(relaxed = true),
    ): PaymentViewModel = PaymentViewModel(
        preTransUseCase = mockk(relaxed = true),
        startDetectCardUseCase = mockk(relaxed = true),
        stopDetectCardUseCase = mockk(relaxed = true),
        startEmvTransUseCase = mockk(relaxed = true),
        startCtlssTransUseCase = mockk(relaxed = true),
        getEmvTagUseCase = mockk(relaxed = true),
        completeEmvTransUseCase = mockk(relaxed = true),
        continueConfirmCardUseCase = mockk(relaxed = true),
        setSelectAppCodeUseCase = mockk(relaxed = true),
        saleIccUseCase = mockk(relaxed = true),
        saleCtlsUseCase = mockk(relaxed = true),
        cancelIccUseCase = mockk(relaxed = true),
        validateCancelUseCase = mockk(relaxed = true),
        transProcessRepository = mockk(relaxed = true) {
            every { getEventPinDialogStateFlow() } returns MutableStateFlow(mockk(relaxed = true) {
                every { show } returns false
                every { dismiss } returns false
            })
            every { getKeyboardPinStateFlow() } returns MutableStateFlow("")
            every { getPinResultFlow() } returns MutableStateFlow(null)
            every { getSelectAppStateFlow() } returns MutableStateFlow(null)
            every { confirmCardReadingFlow() } returns MutableStateFlow(false)
        },
        initializerUseCase = mockk(relaxed = true),
        getInitDataUseCase = mockk(relaxed = true),
        insertInitUseCase = mockk(relaxed = true),
        initializationManager = lector,
        getMerchantsUseCase = obtenerCuentas,
        multiMerchantSDKManager = mockk(relaxed = true) { every { getCurrentMerchant() } returns null },
        recordPaymentUseCase = registrarPago,
        recordRefundUseCase = mockk(relaxed = true),
        authRepository = mockk(relaxed = true) {
            every { getVenueId() } returns "venue-test-001"
            every { getStaffId() } returns "staff-test-001"
        },
        paymentQueueRepository = cola,
        refundQueueRepository = mockk(relaxed = true),
        printerManager = mockk(relaxed = true),
        socketManager = mockk(relaxed = true) { every { events } returns MutableSharedFlow() },
        shiftRepository = mockk(relaxed = true) { every { isShiftSystemEnabled() } returns false },
        orderRepository = ordenes,
        orderSyncCoordinator = copiaLocal,
        tpvSettingsRepository = mockk(relaxed = true) { every { getCurrentSettings() } returns TpvSettings.DEFAULT },
        verificationUploadManager = mockk(relaxed = true),
        paymentApiService = mockk(relaxed = true),
        apiService = mockk(relaxed = true),
        customerRepository = mockk(relaxed = true),
        secureStorage = mockk(relaxed = true) { every { getSerialNumber() } returns "TEST-SERIAL" },
        modulesRepository = mockk(relaxed = true) { every { modules } returns MutableStateFlow(emptyList()) },
        connectionStateManager = conexion,
        merchantRepository = cuentas,
        merchantEligibilityRepository = mockk(relaxed = true) {
            coEvery { evaluate(any(), any(), any()) } returns MerchantEligibility.disabled()
        },
        criticalNetworkOperationManager = mockk(relaxed = true),
        paymentStateHolder = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder(),
        connectionEventManager = mockk(relaxed = true) { every { connectionRestoredEvents } returns MutableSharedFlow() },
        paymentAttemptLedger = mockk(relaxed = true) {
            coEvery { cercaDeSolicitud(any()) } returns CercaDeSolicitud.LIBRE
            coEvery { iniciarEjecucionNoTarjeta(any()) } returns CercaDeSolicitud.LIBRE
        },
        blumonAttemptResolver = mockk(relaxed = true),
        observability = mockk(relaxed = true),
        authAttemptTelemetryStore = mockk(relaxed = true),
        appContext = mockk(relaxed = true),
        ventaLocalRepository = mockk(relaxed = true),
        pendingPaymentDao = mockk(relaxed = true),
        subirVentaGuardadaUseCase = mockk(relaxed = true),
    )

    /**
     * Espera a que «Método de pago» quede LISTO (la preparación terminó) o a un error. Espera activa corta, como
     * `esperarSelectingMerchant` de PaymentViewModelTest: el refresco de cuentas corre en Dispatchers.IO.
     */
    private fun esperarMetodoDePago(viewModel: PaymentViewModel, timeoutMs: Long = 5000): PaymentState {
        val limite = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < limite) {
            // Primero la bandera: leyendo antes el estado se podía devolver el «Verificando cuentas…» viejo (rojo al azar en el CI).
            val preparando = viewModel.isPreparingMerchantSelection.value
            val estado = viewModel.state.value
            if (estado is PaymentState.Error) return estado
            if (estado is PaymentState.SelectingMerchant && !preparando) return estado
            Thread.sleep(20)
        }
        throw AssertionError(
            "«Método de pago» no quedó listo. Estado=${viewModel.state.value}, " +
                "preparando=${viewModel.isPreparingMerchantSelection.value}"
        )
    }

    @Test
    fun `sin red y cuentas de respaldo ⇒ SelectingMerchant con motivoSinTarjeta (no Error)`() = runTest {
        sinRed()
        every { cuentas.isUsingFallback() } returns true
        val viewModel = blumon()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)
            // Sin red no se intenta verificar las cuentas: el efectivo no las necesita.
            coVerify(exactly = 0) { cuentas.refreshMerchants() }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `con red pero cuentas de respaldo que no se pueden refrescar ⇒ sólo efectivo (no Error)`() = runTest {
        every { cuentas.isUsingFallback() } returns true
        coEvery { cuentas.refreshMerchants() } returns Result.failure(RuntimeException("HTTP 503"))
        val viewModel = blumon()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `con red y cuentas reales ⇒ motivoSinTarjeta null`() = runTest {
        val viewModel = blumon()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `con soloEfectivo y red ⇒ sólo efectivo y el efectivo se registra sin cuenta ni refresco de cuentas`() = runTest {
        // Con red: lo único que pide «sólo efectivo» es el argumento del cobro. (Que la NAVEGACIÓN no espere al lector
        // se prueba en las reglas puras de abajo: cobrarSaltaElLector / rutaDePagoEsperaAlLector.)
        val viewModel = blumon()
        try {
            viewModel.setSoloEfectivo(true)
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)

            val contexto = slot<PaymentContext>()
            coEvery {
                registrarPago(context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            } returns Result.success(recibo())
            viewModel.processCashPayment("100.00")

            coVerify(timeout = 5000) {
                registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
            assertThat(contexto.captured.merchantAccountId).isNull()
            coVerify(exactly = 0) { cuentas.refreshMerchants() }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ── hz:24d26862:D6: la terminal no tiene ninguna cuenta de pago

    @Test
    fun `sin ninguna cuenta de pago ⇒ sólo efectivo con su propio motivo, y el efectivo se registra`() = runTest {
        every { obtenerCuentas.invoke() } returns flowOf(emptyList())
        val viewModel = blumon()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(PaymentState.SelectingMerchant::class.java)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_CUENTA)

            viewModel.processCashPayment("100.00")
            coVerify(timeout = 5000) {
                registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `cobro que mandó el POS sin ninguna cuenta ⇒ Error como antes, no ofrece efectivo`() = runTest {
        every { obtenerCuentas.invoke() } returns flowOf(emptyList())
        val viewModel = blumon()
        try {
            viewModel.setSocketPaymentSource("SOCKET", "req-sin-cuenta")
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(PaymentState.Error::class.java)
            assertThat((estado as PaymentState.Error).message).startsWith("No hay cuentas de pago configuradas.")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ── hz:59bd10f3:D2: «Queda por pagar» del recibo

    /** La cuenta de una mesa con [falta] por pagar; la copia de la terminal es de antes del efectivo que se está cobrando. */
    private fun cuentaConSaldo(falta: String) = Order(
        id = "orden-1", orderNumber = "ORD-1", venueId = "venue-test-001", tableId = null, tableName = null, covers = 1, waiterId = null,
        waiterName = null, status = OrderStatus.OPEN, kitchenStatus = KitchenStatus.PENDING, paymentStatus = PaymentStatus.PARTIAL,
        orderType = OrderType.DINE_IN,
        items = listOf(
            OrderItem(
                id = "renglon-1", orderId = "orden-1", productId = "p1", productName = "Tacos", productSku = null, quantity = 1,
                unitPrice = BigDecimal("272.00"), totalPrice = BigDecimal("272.00"), notes = null, kitchenStatus = KitchenStatus.PENDING,
                createdAt = Instant.EPOCH, sentToKitchenAt = null,
            ),
        ),
        subtotal = BigDecimal("272.00"), tax = BigDecimal.ZERO, total = BigDecimal("272.00"), remainingBalance = BigDecimal(falta),
        notes = null, createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH, version = 4,
    )

    private var relecturas = 0

    /** El MESERO cobra $25.00 en efectivo de una mesa que debía $272.00. [lectura] = lo que contesta el SERVIDOR al releer la cuenta. */
    private fun reciboDeUnAbonoEnEfectivo(
        seRegistra: Boolean,
        lectura: Result<Order>,
        falla: Exception = java.io.IOException("sin conexión"),
    ): PaymentState.Success {
        relecturas = 0
        val viewModel = blumon(
            ordenes = mockk(relaxed = true) { coEvery { getOrder(any(), any()) } answers { relecturas++; lectura } },
            copiaLocal = mockk(relaxed = true) { coEvery { getLocalOrder("orden-1") } returns cuentaConSaldo("272.00") },
            cola = mockk(relaxed = true) { coEvery { enqueue(any()) } returns Result.success(Unit) },
        )
        try {
            coEvery { registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
                if (seRegistra) Result.success(recibo()) else Result.failure(falla)
            viewModel.setSoloEfectivo(true)
            viewModel.submitAmountDirectToMerchant("25.00", orderId = "orden-1", orderNumber = "ORD-1", skipLocalOrderValidation = true)
            esperarMetodoDePago(viewModel)
            viewModel.processCashPayment("25.00")
            esperarQue("el recibo del efectivo") { viewModel.state.value is PaymentState.Success || viewModel.state.value is PaymentState.Error }
            return viewModel.state.value as PaymentState.Success
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D2 sin red el recibo no toma lo que falta de la copia de antes del cobro`() = runTest {
        val exito = reciboDeUnAbonoEnEfectivo(seRegistra = false, lectura = Result.failure(java.io.IOException("sin conexión")))
        assertThat(exito.remainingBalance).isNull() // lo dice «Cobrar mesa», que sí sabe lo que se cobró
        assertThat(exito.orderItems).hasSize(1) // los productos sí salen de la copia
    }

    @Test
    fun `D2 el efectivo en cola no usa una lectura del SERVIDOR que quizá no lo trae`() = runTest {
        val exito = reciboDeUnAbonoEnEfectivo(seRegistra = false, lectura = Result.success(cuentaConSaldo("272.00")))
        assertThat(exito.remainingBalance).isNull()
    }

    /** hz:cceb81fb:D1: el cobro ya agotó su plazo; releer la cuenta le sumaba hasta 25 s más a la CAJERA antes de «Total pagado». */
    @Test
    fun `D1 si el SERVIDOR no contesto el cobro no se relee la cuenta - los productos salen de la copia`() = runTest {
        val exito = reciboDeUnAbonoEnEfectivo(
            seRegistra = false, lectura = Result.success(cuentaConSaldo("272.00")), falla = java.net.SocketTimeoutException("timeout"),
        )
        assertThat(relecturas).isEqualTo(0)
        assertThat(exito.orderItems).hasSize(1)
        assertThat(exito.remainingBalance).isNull()
        // Lo que falla al instante sigue releyendo, como siempre.
        reciboDeUnAbonoEnEfectivo(seRegistra = false, lectura = Result.success(cuentaConSaldo("272.00")))
        assertThat(relecturas).isEqualTo(1)
    }

    @Test
    fun `D2 registrado pero sin poder releer la cuenta tampoco se usa la copia vieja`() = runTest {
        val exito = reciboDeUnAbonoEnEfectivo(seRegistra = true, lectura = Result.failure(java.io.IOException("sin conexión")))
        assertThat(exito.remainingBalance).isNull()
    }

    @Test
    fun `D2 registrado y con la cuenta releída manda el SERVIDOR`() = runTest {
        val exito = reciboDeUnAbonoEnEfectivo(seRegistra = true, lectura = Result.success(cuentaConSaldo("247.00")))
        assertThat(exito.remainingBalance).isEqualToIgnoringScale("247.00")
    }

    /** La copia de producción no tiene pruebas que corran: su código es el mismo. Y la pantalla completa el dato con «Cobrar mesa». */
    @Test
    fun `D2 las dos copias de la PAX y la pantalla siguen la misma regla`() {
        listOf("sandbox", "production").forEach { variante ->
            val vm = java.io.File("src/$variante/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt").readText()
            assertThat(vm).contains("remainingBalance = backendOrder?.remainingBalance,")
            val enCola = vm.substringAfter("loadOrderData(orderIdForFlow, copiaLocal = sinRespuesta || connectionStateManager.servidorMudo())").substringBefore("}.onFailure")
            assertThat(enCola).contains("remainingBalance = null,")
            // Codex r1 #2: el encolado de la tarjeta no se lanza desde la pantalla, que puede haberse cerrado (D2 en PaymentViewModelTest).
            assertThat(Regex("""viewModelScope\.launch \{\s*handleOfflineQueueOutcome\(""").containsMatchIn(vm)).isFalse()
        }
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        assertThat(pantalla).contains("remainingBalance = currentState.remainingBalance ?: cobroDeMesa?.quedaPorPagar?.invoke(),")
        // Visto en la PAX: con la tarjeta aprobada y todavía sin registrar, el éxito no trae la cuenta y «Continuar pagando» no hacía nada.
        assertThat(pantalla).contains("(currentState.orderId ?: orderId)?.let { orderIdValue ->")
        val mesa = java.io.File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/CobroDeMesaEnLaNavegacion.kt").readText()
        assertThat(mesa).contains("quedaPorPagar = { cobrarMesa?.quedaDespuesDeLoEntregado() },")
    }

    @Test
    fun `D96 mientras registra el efectivo la pantalla sabe que es efectivo (el título no dice «Pago con Tarjeta»)`() = runTest {
        val viewModel = blumon()
        try {
            viewModel.setSoloEfectivo(true)
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarMetodoDePago(viewModel)

            var estadoAlRegistrar: PaymentState? = null
            coEvery {
                registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            } coAnswers {
                estadoAlRegistrar = viewModel.state.value
                Result.success(recibo())
            }
            viewModel.processCashPayment("100.00")

            coVerify(timeout = 5000) {
                registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
            val procesando = estadoAlRegistrar as PaymentState.Processing
            assertThat(procesando.message).isEqualTo("Registrando pago en efectivo...")
            assertThat(procesando.esEfectivo).isTrue()
            assertThat(tituloAlProcesar(procesando, esReembolso = false)).isEqualTo("Pago en Efectivo")
            assertThat(tituloAlProcesar(PaymentState.Processing("Autorizando con banco..."), esReembolso = false))
                .isEqualTo("Pago con Tarjeta")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `entra sin red con sólo efectivo y al volver la red la tarjeta se vuelve a encender`() = runTest {
        sinRed()
        val viewModel = blumon()
        try {
            viewModel.submitAmountDirectToMerchant("100.00")
            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)

            conRed()
            esperarQue("la tarjeta se vuelve a encender al volver la red") {
                (viewModel.state.value as? PaymentState.SelectingMerchant)?.motivoSinTarjeta == null
            }
            assertThat(viewModel.state.value).isInstanceOf(PaymentState.SelectingMerchant::class.java)

            sinRed()
            esperarQue("se vuelve a apagar si la red se cae otra vez") {
                (viewModel.state.value as? PaymentState.SelectingMerchant)?.motivoSinTarjeta == MOTIVO_SIN_TARJETA
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `con soloEfectivo el motivo es fijo aunque vuelva la red`() = runTest {
        sinRed()
        val viewModel = blumon()
        try {
            viewModel.setSoloEfectivo(true)
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarMetodoDePago(viewModel)

            conRed()
            Thread.sleep(200)
            assertThat((viewModel.state.value as PaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ── D36 (hz:e82938e1:D36): la pantalla recuerda si ALGUNA VEZ intentó cobrar (no se borra con un reset ni un error) ──

    @Test
    fun `D36 Blumon «Método de pago» sin tocar nada no es un intento de cobro (ni tras un reset)`() = runTest {
        val viewModel = blumon()
        try {
            assertThat(viewModel.yaSeIntentoCobrar()).isFalse()
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarMetodoDePago(viewModel)
            assertThat(viewModel.yaSeIntentoCobrar()).isFalse()

            viewModel.resetPayment()
            assertThat(viewModel.yaSeIntentoCobrar()).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D36 Blumon tocar Efectivo es un intento de cobro y resetPayment no lo borra`() = runTest {
        val viewModel = blumon()
        try {
            viewModel.setSoloEfectivo(true)
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarMetodoDePago(viewModel)

            viewModel.processCashPayment("100.00")
            assertThat(viewModel.yaSeIntentoCobrar()).isTrue()

            viewModel.resetPayment()
            assertThat(viewModel.yaSeIntentoCobrar()).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D36 Blumon tocar Tarjeta que falla y regresar a Método de pago sigue contando como intento (Codex r1 #4)`() = runTest {
        sinRed()
        val viewModel = blumon()
        try {
            viewModel.setSocketPaymentSource("SOCKET", "req-d36")
            viewModel.submitAmountDirectToMerchant("100.00")
            esperarMetodoDePago(viewModel)

            viewModel.startPayment("100.00")
            esperarQue("el toque de Tarjeta sin red termina en Error") { viewModel.state.value is PaymentState.Error }
            assertThat(viewModel.yaSeIntentoCobrar()).isTrue()

            viewModel.returnToSelectingMerchantFromError((viewModel.state.value as PaymentState.Error).context)
            viewModel.resetPayment()
            assertThat(viewModel.yaSeIntentoCobrar()).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ── Cobro que mandó el POS (SOCKET): no ofrece efectivo ⇒ se conservan los caminos Error de antes (reloj H.3) ──

    @Test
    fun `cobro remoto con cuentas de respaldo que no se refrescan ⇒ Error con Reintentar como hoy`() = runTest {
        every { cuentas.isUsingFallback() } returns true
        coEvery { cuentas.refreshMerchants() } returns Result.failure(RuntimeException("HTTP 503"))
        val viewModel = blumon()
        try {
            viewModel.setSocketPaymentSource("SOCKET", "req-remoto-1")
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(PaymentState.Error::class.java)
            estado as PaymentState.Error
            assertThat(estado.message).startsWith("No se pudieron cargar las cuentas de pago.")
            assertThat(estado.canRetry).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `cobro remoto sin red ⇒ sin motivo y el toque de Tarjeta da Error con Reintentar como hoy`() = runTest {
        sinRed()
        val viewModel = blumon()
        try {
            viewModel.setSocketPaymentSource("SOCKET", "req-remoto-2")
            viewModel.submitAmountDirectToMerchant("100.00")

            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as PaymentState.SelectingMerchant).motivoSinTarjeta).isNull()

            viewModel.startPayment("100.00")
            esperarQue("el toque de Tarjeta sin red termina en Error") { viewModel.state.value is PaymentState.Error }
            val error = viewModel.state.value as PaymentState.Error
            assertThat(error.canRetry).isTrue()
            assertThat(error.showCashFallback).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Nexgo (AngelPay)
    // ═══════════════════════════════════════════════════════════════════════════

    /** [turnos] = el negocio trabaja con turnos y ésta es su caja; sin él, el cobro no la mira. */
    private fun nexgo(
        registrar: RecordPaymentUseCase = mockk(relaxed = true),
        turnos: ShiftRepository? = null,
    ): AngelPayPaymentViewModel = AngelPayPaymentViewModel(
        appContext = mockk(relaxed = true),
        recordPaymentUseCase = registrar,
        shiftRepository = turnos ?: mockk(relaxed = true),
        authRepository = mockk(relaxed = true) {
            every { getVenueId() } returns "venue-test-001"
            every { getStaffId() } returns "staff-test-001"
        },
        merchantRepository = mockk(relaxed = true) {
            every { getActiveMerchants() } returns MutableStateFlow<List<MerchantAccount>>(emptyList())
        },
        merchantEligibilityRepository = mockk(relaxed = true),
        secureStorage = mockk(relaxed = true),
        terminalConfigRepository = mockk(relaxed = true),
        intentBuilder = mockk(relaxed = true),
        sdkGateway = mockk(relaxed = true),
        angelPayAuthRepository = mockk(relaxed = true) {
            every { state } returns MutableStateFlow(
                com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthState.Authenticated
            )
        },
        angelPayMerchantRepository = mockk(relaxed = true) {
            every { activeAngelPayMerchantId } returns MutableStateFlow(null)
            every { inFlightSwitch } returns MutableStateFlow(null)
            every { observeCachedMerchants() } returns MutableStateFlow(emptyList())
        },
        paymentStateHolder = mockk(relaxed = true),
        // Sin turnos y sin pantallas de calificación/propina: initPayment va directo a «Método de pago».
        tpvSettingsRepository = mockk(relaxed = true) {
            every { getCurrentSettings() } returns
                TpvSettings(enableShifts = turnos != null, showReviewScreen = false, showTipScreen = false)
        },
        printerManager = mockk(relaxed = true),
        angelPayTicketBuilder = mockk(relaxed = true),
        paymentApiService = mockk(relaxed = true),
        apiService = mockk(relaxed = true),
        socketManager = mockk(relaxed = true) { every { events } returns MutableSharedFlow() },
        observability = mockk(relaxed = true),
        paymentQueueRepository = mockk(relaxed = true),
        paymentAttemptLedger = mockk(relaxed = true) {
            coEvery { cobroSinResolver() } returns null
            coEvery { intentoDeLaSolicitud(any()) } returns null
            coEvery { cercaDeSolicitud(any()) } returns CercaDeSolicitud.LIBRE
            coEvery { iniciarEjecucionNoTarjeta(any()) } returns CercaDeSolicitud.LIBRE
        },
        authAttemptTelemetryStore = mockk(relaxed = true),
        angelPayAuthRecovery = mockk(relaxed = true),
        chargeVerifier = mockk(relaxed = true),
        ledgerServerRecovery = mockk(relaxed = true),
        attemptApi = mockk(relaxed = true),
        savedStateHandle = SavedStateHandle(),
        connectionStateManager = conexion,
        ventaLocalRepository = mockk(relaxed = true),
        pendingPaymentDao = mockk(relaxed = true),
        subirVentaGuardadaUseCase = mockk(relaxed = true),
        impresoraDeVentaGuardada = mockk(relaxed = true),
    )

    private fun esperarMetodoDePago(viewModel: AngelPayPaymentViewModel, timeoutMs: Long = 5000): AngelPayPaymentState {
        val limite = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < limite) {
            val estado = viewModel.state.value
            if (estado is AngelPayPaymentState.SelectingMerchant || estado is AngelPayPaymentState.Error) return estado
            Thread.sleep(20)
        }
        throw AssertionError("«Método de pago» no quedó listo. Estado=${viewModel.state.value}")
    }

    @Test
    fun `Nexgo sin red ⇒ bloqueo de tarjeta y cripto con el texto`() = runTest {
        sinRed()
        val viewModel = nexgo()
        try {
            viewModel.initPayment(amount = "100.00", skipReview = true)

            val estado = esperarMetodoDePago(viewModel)
            assertThat(estado).isInstanceOf(AngelPayPaymentState.SelectingMerchant::class.java)
            assertThat((estado as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `Nexgo con soloEfectivo ⇒ sólo efectivo aunque haya red`() = runTest {
        val viewModel = nexgo()
        try {
            viewModel.initPayment(amount = "100.00", skipReview = true, soloEfectivo = true)

            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `Nexgo con red ⇒ motivoSinTarjeta null`() = runTest {
        val viewModel = nexgo()
        try {
            viewModel.initPayment(amount = "100.00", skipReview = true)

            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `Nexgo con internet pero sin servidor de Avoqado ⇒ tarjeta habilitada (paridad con su toque)`() = runTest {
        // El toque de Tarjeta de Nexgo no revisa la conexión con el servidor: AngelPay sólo necesita internet.
        conexion.setServerConnected(false)
        val viewModel = nexgo()
        try {
            viewModel.initPayment(amount = "100.00", skipReview = true)

            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `Nexgo entra sin red y al volver la red la tarjeta se vuelve a encender`() = runTest {
        sinRed()
        val viewModel = nexgo()
        try {
            viewModel.initPayment(amount = "100.00", skipReview = true)
            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta).isEqualTo(MOTIVO_SIN_TARJETA)

            conRed()
            esperarQue("la tarjeta de Nexgo se vuelve a encender al volver la red") {
                (viewModel.state.value as? AngelPayPaymentState.SelectingMerchant)?.motivoSinTarjeta == null
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ── hz:4c6cc82a:D20: con turnos, la caja que se quedó sin confirmar al entrar sin red se confirma al tocar «Tarjeta» ──

    private fun turno(id: String, estado: ShiftStatus = ShiftStatus.OPEN, sinConfirmar: Boolean = false) = Shift(
        id = id, venueId = "venue-test-001", staffId = "staff-test-001", staffName = "Cajera", startTime = "2026-12-28T15:00:00Z",
        endTime = null, status = estado, startingCash = BigDecimal.ZERO, endingCash = null, totalSales = BigDecimal.ZERO,
        totalTips = BigDecimal.ZERO, totalOrders = 0, totalCashPayments = BigDecimal.ZERO, totalCardPayments = BigDecimal.ZERO,
        totalVoucherPayments = BigDecimal.ZERO, totalOtherPayments = BigDecimal.ZERO, totalProductsSold = 0, durationMinutes = null,
        sinConfirmar = sinConfirmar,
    )

    private val nadieContesta = Respuesta.Error(
        ApiException.NetworkError(java.net.ConnectException("sin red")),
    )

    /** La caja contesta [alPreguntar] mientras hay red; sin red, nadie contesta y queda la última que esta terminal confirmó. */
    private fun cajaConTurnos(alPreguntar: suspend () -> Respuesta<Shift?>): ShiftRepository =
        mockk(relaxed = true) {
            coEvery { getCurrentShift(any(), any()) } coAnswers { if (conexion.isFullyConnected()) alPreguntar() else nadieContesta }
            coEvery { getCachedOpenShift(any()) } returns turno("turno-guardado")
        }

    private fun AngelPayPaymentViewModel.motivoALaVista() =
        (state.value as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta

    /** Entra sin red y con la caja guardada; vuelve la red con «Forma de pago» a la vista. */
    private fun nacidaSinRed(turnos: ShiftRepository, registrar: RecordPaymentUseCase = mockk(relaxed = true)): AngelPayPaymentViewModel {
        sinRed()
        val viewModel = nexgo(registrar = registrar, turnos = turnos)
        viewModel.initPayment(amount = "100.00", skipReview = true)
        esperarMetodoDePago(viewModel)
        assertThat(viewModel.motivoALaVista()).isEqualTo(MOTIVO_SIN_TARJETA)
        conRed()
        esperarQue("la tarjeta se enciende sin salir de la pantalla") { viewModel.motivoALaVista() == null }
        return viewModel
    }

    @Test
    fun `D20 Nexgo con turnos, al volver la red la tarjeta se enciende y al tocarla confirma la caja y sigue`() = runTest {
        var preguntas = 0
        val contexto = slot<PaymentContext>()
        coEvery { registrarPago(context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
            Result.success(recibo())
        val viewModel = nacidaSinRed(cajaConTurnos { preguntas++; Respuesta.Success(turno("turno-de-hoy")) }, registrarPago)
        try {
            Thread.sleep(100)
            assertThat(preguntas).isEqualTo(0) // nadie pregunta por la caja mientras no la toquen: el efectivo no cambia por debajo

            sinRed()
            esperarQue("se apaga si la red se cae otra vez") { viewModel.motivoALaVista() == MOTIVO_SIN_TARJETA }
            conRed()
            esperarQue("y vuelve") { viewModel.motivoALaVista() == null }

            // La prueba no trae cuenta de AngelPay: el cobro sigue hasta ahí, con la caja ya confirmada, y regresa a «Forma de pago».
            viewModel.startCardPayment()
            esperarQue("pregunta por la caja") { preguntas == 1 }
            esperarQue("sigue con el cobro") { viewModel.state.value !is AngelPayPaymentState.ConectandoAngelPay }
            assertThat((viewModel.state.value as? AngelPayPaymentState.Error)?.message.orEmpty()).doesNotContain("Sin conexión con el servidor")

            viewModel.startCardPayment()
            Thread.sleep(100)
            assertThat(preguntas).isEqualTo(1) // ya está confirmada
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D20 Nexgo sin una caja abierta que confirme el SERVIDOR no se pide la tarjeta, y se dice`() = runTest {
        val sinRespuesta = "Sin conexión con el servidor"
        val casos = listOf(
            nadieContesta to sinRespuesta,
            Respuesta.Error(ApiException.HttpError(500, "")) to sinRespuesta,
            Respuesta.Success(turno("t", sinConfirmar = true)) to sinRespuesta,
            Respuesta.Success(null) to "Debes abrir la caja",
            Respuesta.Success(turno("t", ShiftStatus.CLOSED)) to "Debes abrir la caja",
        )
        for ((respuesta, texto) in casos) {
            val viewModel = nacidaSinRed(cajaConTurnos { respuesta })
            try {
                viewModel.startCardPayment()
                esperarQue("lo dice: $texto") { (viewModel.state.value as? AngelPayPaymentState.Error)?.message?.contains(texto) == true }
                assertThat((viewModel.state.value as AngelPayPaymentState.Error).canRetry).isEqualTo(texto == sinRespuesta)
                if (texto == sinRespuesta) { // «Reintentar» regresa a «Forma de pago», donde está el efectivo
                    viewModel.retryAfterError()
                    esperarMetodoDePago(viewModel)
                }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }
    }

    @Test
    fun `D20 Nexgo la cripto de una venta nacida sin red pregunta por la caja una sola vez`() = runTest {
        var preguntas = 0
        val viewModel = nacidaSinRed(cajaConTurnos { preguntas++; Respuesta.Success(null) })
        try {
            viewModel.processCryptoPayment("100.00")
            esperarQue("lo dice") { (viewModel.state.value as? AngelPayPaymentState.Error)?.message?.contains("Debes abrir la caja") == true }
            assertThat(preguntas).isEqualTo(1)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D20 Nexgo si la cripto ya confirmo la caja, la tarjeta de esa venta no la vuelve a preguntar`() = runTest {
        var preguntas = 0
        val viewModel = nacidaSinRed(cajaConTurnos { preguntas++; Respuesta.Success(turno("turno-de-hoy")) })
        try {
            viewModel.processCryptoPayment("100.00")
            esperarQue("enseña el QR") { viewModel.state.value is AngelPayPaymentState.AwaitingCryptoPayment }
            viewModel.cancelCryptoPayment()
            esperarQue("regresa a «Forma de pago»") { viewModel.state.value is AngelPayPaymentState.SelectingMerchant }
            assertThat(preguntas).isEqualTo(1)

            // Si volviera a preguntar y nadie contestara, «Reintentar» se quedaría trabado (Codex r3 #1).
            viewModel.startCardPayment()
            Thread.sleep(100)
            assertThat(preguntas).isEqualTo(1)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D20 Nexgo la cripto que no confirma la caja no deja sin confirmar una venta que nacio con ella confirmada`() = runTest {
        var preguntas = 0
        val viewModel = nacidaSinRed(cajaConTurnos { preguntas++; Respuesta.Success(turno("t", sinConfirmar = preguntas > 1)) })
        try {
            repeat(2) { // la primera confirma la caja; la segunda pierde esa respuesta (Codex r4 #1)
                viewModel.processCryptoPayment("100.00")
                esperarQue("enseña el QR") { viewModel.state.value is AngelPayPaymentState.AwaitingCryptoPayment }
                viewModel.cancelCryptoPayment()
                esperarQue("regresa a «Forma de pago»") { viewModel.state.value is AngelPayPaymentState.SelectingMerchant }
            }
            viewModel.startCardPayment()
            Thread.sleep(100)
            assertThat(preguntas).isEqualTo(2) // la tarjeta no pregunta: la caja ya estaba confirmada
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D20 Nexgo el efectivo de una venta nacida sin red no pregunta por la caja ni cambia de caja`() = runTest {
        var preguntas = 0
        val contexto = slot<PaymentContext>()
        coEvery { registrarPago(context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
            Result.success(recibo())
        val viewModel = nacidaSinRed(cajaConTurnos { preguntas++; Respuesta.Success(turno("otra")) }, registrarPago)
        try {
            viewModel.startCashPayment()
            esperarQue("el efectivo se registra") { contexto.isCaptured }
            assertThat(contexto.captured.shiftId).isEqualTo("turno-guardado")
            assertThat(preguntas).isEqualTo(0)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D20 Nexgo la respuesta de la caja que llega cuando ya salió de la pantalla no toca nada`() = runTest {
        val respuesta = CompletableDeferred<Unit>()
        var pregunto = false
        val viewModel = nacidaSinRed(cajaConTurnos { pregunto = true; respuesta.await(); Respuesta.Success(turno("t")) })
        try {
            viewModel.startCardPayment()
            esperarQue("pregunta") { pregunto }
            assertThat(viewModel.state.value).isEqualTo(AngelPayPaymentState.ConectandoAngelPay)
            viewModel.resetPayment()
            respuesta.complete(Unit)
            Thread.sleep(100)
            assertThat(viewModel.state.value).isEqualTo(AngelPayPaymentState.Idle)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `D36 Nexgo «Método de pago» sin tocar nada no es intento (aunque la llave del intento ya exista), Efectivo sí y no se borra`() =
        runTest {
            // El registro del efectivo con un doble de verdad (el relajado no devuelve un `Result` y truena al registrar).
            val viewModel = nexgo(registrar = registrarPago)
            try {
                viewModel.initPayment(amount = "100.00", skipReview = true, soloEfectivo = true)
                esperarMetodoDePago(viewModel)
                assertThat(viewModel.yaSeIntentoCobrar()).isFalse()

                viewModel.startCashPayment()
                assertThat(viewModel.yaSeIntentoCobrar()).isTrue()

                viewModel.resetPayment()
                assertThat(viewModel.yaSeIntentoCobrar()).isTrue()
            } finally {
                viewModel.viewModelScope.cancel()
            }
        }

    @Test
    fun `D36 Nexgo tocar Tarjeta cuenta como intento aunque no llegue al procesador`() = runTest {
        sinRed()
        val viewModel = nexgo()
        try {
            viewModel.initPayment(amount = "100.00", skipReview = true)
            esperarMetodoDePago(viewModel)

            viewModel.startCardPayment()
            assertThat(viewModel.yaSeIntentoCobrar()).isTrue()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `Nexgo cobro remoto sin red ⇒ sin motivo, como hoy`() = runTest {
        sinRed()
        val viewModel = nexgo()
        try {
            viewModel.setSocketPaymentSource("SOCKET", "req-remoto-3")
            viewModel.initPayment(amount = "100.00", skipReview = true)

            val estado = esperarMetodoDePago(viewModel)
            assertThat((estado as AngelPayPaymentState.SelectingMerchant).motivoSinTarjeta).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Reglas puras (CobroSinRed.kt): las comparten la navegación y los dos rieles
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `tarjetaSinRed es la regla del toque de Tarjeta en Blumon`() {
        // Por defecto (exige el servidor de Avoqado): hace falta la conexión completa.
        assertThat(tarjetaSinRed(requiereServidorDeAvoqado = true, esCobro = true, hayInternet = true, conexionCompleta = false)).isTrue()
        assertThat(tarjetaSinRed(requiereServidorDeAvoqado = true, esCobro = true, hayInternet = true, conexionCompleta = true)).isFalse()
        // Negocio que no exige el servidor: en un cobro basta internet…
        assertThat(tarjetaSinRed(requiereServidorDeAvoqado = false, esCobro = true, hayInternet = true, conexionCompleta = false)).isFalse()
        assertThat(tarjetaSinRed(requiereServidorDeAvoqado = false, esCobro = true, hayInternet = false, conexionCompleta = false)).isTrue()
        // …pero no en una orden.
        assertThat(tarjetaSinRed(requiereServidorDeAvoqado = false, esCobro = false, hayInternet = true, conexionCompleta = false)).isTrue()
    }

    @Test
    fun `decidirMotivoSinTarjeta - soloEfectivo manda, el remoto conserva lo de antes`() {
        assertThat(decidirMotivoSinTarjeta(soloEfectivo = true, ofreceEfectivo = true, tarjetaSinRed = false, cuentasDeRespaldo = false))
            .isEqualTo(MOTIVO_SIN_TARJETA)
        assertThat(decidirMotivoSinTarjeta(soloEfectivo = false, ofreceEfectivo = true, tarjetaSinRed = true, cuentasDeRespaldo = false))
            .isEqualTo(MOTIVO_SIN_TARJETA)
        assertThat(decidirMotivoSinTarjeta(soloEfectivo = false, ofreceEfectivo = true, tarjetaSinRed = false, cuentasDeRespaldo = true))
            .isEqualTo(MOTIVO_SIN_TARJETA)
        assertThat(decidirMotivoSinTarjeta(soloEfectivo = false, ofreceEfectivo = true, tarjetaSinRed = false, cuentasDeRespaldo = false))
            .isNull()
        // Cobro del POS (no ofrece efectivo): ni la red ni las cuentas de respaldo lo pasan a «sólo efectivo».
        assertThat(decidirMotivoSinTarjeta(soloEfectivo = false, ofreceEfectivo = false, tarjetaSinRed = true, cuentasDeRespaldo = true))
            .isNull()
    }

    @Test
    fun `cobrarSaltaElLector sólo cuando esperar no serviría`() {
        // PAX, lector sin preparar y la tarjeta sin red ⇒ sólo efectivo, sin esperar.
        assertThat(cobrarSaltaElLector(hayLectorBlumon = true, lectorListo = false, tarjetaSinRed = true)).isTrue()
        // Con red la tarjeta espera al lector como siempre.
        assertThat(cobrarSaltaElLector(hayLectorBlumon = true, lectorListo = false, tarjetaSinRed = false)).isFalse()
        // Lector listo: no hay espera que saltar; la pantalla decide sola.
        assertThat(cobrarSaltaElLector(hayLectorBlumon = true, lectorListo = true, tarjetaSinRed = true)).isFalse()
        // Nexgo no tiene lector Blumon.
        assertThat(cobrarSaltaElLector(hayLectorBlumon = false, lectorListo = false, tarjetaSinRed = true)).isFalse()
    }

    @Test
    fun `sin ninguna cuenta de pago no hay lector que esperar`() {
        assertThat(hayLectorQueEsperar(hayLectorBlumon = true, cuentas = emptyList<Any>())).isFalse()
        assertThat(hayLectorQueEsperar(hayLectorBlumon = true, cuentas = listOf("una"))).isTrue()
        // Todavía no se sabe: se espera, como siempre.
        assertThat(hayLectorQueEsperar(hayLectorBlumon = true, cuentas = null)).isTrue()
        assertThat(hayLectorQueEsperar(hayLectorBlumon = false, cuentas = listOf("una"))).isFalse()
    }

    @Test
    fun `rutaDePagoEsperaAlLector - no con un cobro en sólo efectivo`() {
        assertThat(rutaDePagoEsperaAlLector(hayLectorBlumon = true, lectorListo = false, soloEfectivo = true)).isFalse()
        assertThat(rutaDePagoEsperaAlLector(hayLectorBlumon = true, lectorListo = false, soloEfectivo = false)).isTrue()
        assertThat(rutaDePagoEsperaAlLector(hayLectorBlumon = true, lectorListo = true, soloEfectivo = false)).isFalse()
        assertThat(rutaDePagoEsperaAlLector(hayLectorBlumon = false, lectorListo = false, soloEfectivo = false)).isFalse()
    }

    // 🧾 hz:nube0000:na572d47 (24-nov): la renovación diaria del SDK apaga «lector listo» con el recibo «Total pagado» a la vista; la
    // espera lo tapaba y, si la preparación fallaba, regresaba sola al carrito de la venta ya cobrada. Antes de cobrar, como siempre.
    @Test
    fun `rutaDePagoEsperaAlLector - nunca encima de una pantalla que ya cobró`() {
        assertThat(rutaDePagoEsperaAlLector(hayLectorBlumon = true, lectorListo = false, soloEfectivo = false, yaCobro = true)).isFalse()
        assertThat(rutaDePagoEsperaAlLector(hayLectorBlumon = true, lectorListo = false, soloEfectivo = false, yaCobro = false)).isTrue()
    }

    @Test
    fun `yaCobro - el recibo, su impresión y la verificación ya cobraron, lo de antes y los finales sin dinero no`() {
        val exito = PaymentState.Success(authCode = "A1", amount = "10.00")
        assertThat(exito.yaCobro()).isTrue()
        assertThat(PaymentState.Printing.yaCobro()).isTrue()
        assertThat(PaymentState.PrintError(message = "sin papel", previousState = exito).yaCobro()).isTrue()
        assertThat(PaymentState.Verifying(paymentId = "p1", amount = "10.00").yaCobro()).isTrue()

        assertThat(PaymentState.DetectingCard(amount = "10.00").yaCobro()).isFalse()
        assertThat(PaymentState.Error(message = "rechazada").yaCobro()).isFalse()
        assertThat(PaymentState.Cancelled.yaCobro()).isFalse()
    }
}
