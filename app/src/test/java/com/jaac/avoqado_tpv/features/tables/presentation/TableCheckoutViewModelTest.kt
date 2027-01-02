package com.jaac.avoqado_tpv.features.tables.presentation

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.features.payment.presentation.RevisionDelLector
import com.jaac.avoqado_tpv.features.tables.data.CAMBIOS_SIN_SINCRONIZAR
import com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_SIN_SINCRONIZAR
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_POR_REVISAR
import com.jaac.avoqado_tpv.features.tables.data.COBRO_CON_LO_DE_ESTA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.data.SALDO_NO_RECUPERADO
import com.jaac.avoqado_tpv.features.tables.data.SIN_CUENTA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.features.tables.data.DineroPropio
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.features.tables.data.DineroDeTarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.SaldoVisto
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableDiscount
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableServiceCharge
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailAllocation
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment
import io.mockk.Runs
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal

/**
 * `TableCheckoutScreen` — la costura de pago (Plan C, Task 8, la tarea más
 * delicada del plan: conecta el módulo nuevo a dinero real). Literal del plan
 * adaptado a la arquitectura REAL establecida por Tasks 3-7: se mockea
 * [TablesRepository] (dueño de `payCash`/`clearTable`/`getOrder`), no sus
 * dependencias internas (`SyncOutbox`/`TablesApiService` — esas tienen su
 * propia cobertura en `TablesRepositoryPayCashTest.kt`).
 *
 * Cubre lo que pidió el enunciado explícitamente:
 * - un cargo con TARJETA apunta a la orden existente y NUNCA la crea de nuevo
 * - un cargo con TARJETA NUNCA se encola offline (es un ESTADO, no un error)
 * - EFECTIVO sí funciona offline
 * - dinero en BigDecimal exacto donde Double divergiría
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TableCheckoutViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val repository = mockk<TablesRepository>()
    private val tableSyncCoordinator = mockk<TableSyncCoordinator>()
    private val networkMonitor = mockk<NetworkMonitor>()
    private val deviceInfoManager = mockk<DeviceInfoManager>()
    private val syncOutbox = mockk<SyncOutbox>()
    private val reloj = com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola()
    private val dineroDeTarjeta = mockk<DineroDeTarjetaDeLaCuenta>()
    /** hz:f0b1dac7:D1: la caja está abierta y confirmada (el cierre en $0.00 la revisa). */
    private val caja = mockk<com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository> {
        io.mockk.coEvery { cajaParaCerrarEnVivo(any()) } returns Result.success("caja-1")
    }
    private val cambiosDeLaCola = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val propiedad = kotlinx.coroutines.flow.MutableStateFlow(TablesRepository.TableOwnership())
    private val avisosDelSocket = kotlinx.coroutines.flow.MutableSharedFlow<SocketEvent>(extraBufferCapacity = 16)
    private val socketManager = mockk<SocketManager> { every { events } returns avisosDelSocket }
    private lateinit var tableSession: TableSession
    private lateinit var letrero: ConnectionStateManager

    private val venueId = "venue-1"

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        clearMocks(repository, tableSyncCoordinator, networkMonitor, deviceInfoManager)

        tableSession = TableSession()
        letrero = ConnectionStateManager()
        every { repository.ownership } returns propiedad

        every { deviceInfoManager.getVenueId() } returns venueId
        every { networkMonitor.isConnected() } returns true
        every { networkMonitor.networkStateFlow } returns emptyFlow()
        coEvery { tableSyncCoordinator.replay(any()) } returns Unit
        coEvery { syncOutbox.vivasQueMencionan(any(), any()) } returns emptyList()
        coEvery { syncOutbox.separacionesQueMencionan(any(), any()) } returns emptyList()
        coEvery { repository.esperaSuSeparacion(any(), any()) } returns false
        coEvery { syncOutbox.aperturasConfirmadasQueMencionan(any(), any()) } returns emptyList()
        coEvery { syncOutbox.aperturasConfirmadasConResultado(any(), any()) } returns emptyList()
        coEvery { syncOutbox.confirmadasConCuentaAparte(any(), any()) } returns emptyList()
        every { syncOutbox.observarCambios(any()) } returns cambiosDeLaCola
        every { syncOutbox.reloj } returns reloj
        coEvery { dineroDeTarjeta.motivo(any(), any()) } returns null
        coEvery { dineroDeTarjeta.fotoDeLaLibreta(any()) } returns emptyMap()
        every { dineroDeTarjeta.anotarCuentaVista(any(), any()) } just Runs
    }

    @After
    fun tearDown() {
        soltarMain()
    }

    private fun createViewModel(saldo: SaldoDeMesaSinRed = SaldoDeMesaSinRed(syncOutbox)): TableCheckoutViewModel = TableCheckoutViewModel(
        repository = repository,
        tableSession = tableSession,
        tableSyncCoordinator = tableSyncCoordinator,
        networkMonitor = networkMonitor,
        deviceInfoManager = deviceInfoManager,
        saldoDeMesaSinRed = saldo,
        connectionStateManager = letrero,
        dineroDeTarjeta = dineroDeTarjeta,
        shiftRepository = caja,
        socketManager = socketManager,
        separarCuenta = sinSeparar(),
    )

    // region — el cobro con TARJETA apunta a la orden EXISTENTE, nunca crea una nueva

    @Test
    fun el_cobro_apunta_a_la_orden_de_la_mesa_y_NO_crea_una_nueva() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-real-456"))
        coEvery { repository.getOrder(venueId, "orden-real-456") } returns Result.success(OrderDetail(id = "orden-real-456"))
        val viewModel = createViewModel()

        val payload = viewModel.buildPaymentPayload(BigDecimal("150.00"))

        assertThat(payload.orderId).isEqualTo("orden-real-456")
        assertThat(payload.createsNewOrder).isFalse()
    }

    // endregion

    // region — sin red: TARJETA deshabilitada CON la razón — un ESTADO, nunca un error

    @Test
    fun sin_red_el_boton_de_tarjeta_queda_deshabilitado_con_la_razon() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()

        viewModel.onConnectivityChanged(online = false)

        val state = viewModel.state.value
        assertThat(state.cardPaymentEnabled).isFalse()
        assertThat(state.cardPaymentDisabledReason).isEqualTo("Necesita conexión")
        assertThat(state.error).isNull()
        assertThat(state.checkStaysOpen).isTrue()
    }

    /**
     * D90 (PAX, 16-nov): en «Cargando cuenta…» la tarjeta se veía habilitada, y con el TOTAL del plano (no lo que falta): un
     * toque ahí podía cobrar con la tarjeta una cuenta que ya tenía abonos. Mientras la cuenta no se lee, la tarjeta espera.
     */
    @Test
    fun D90_mientras_carga_la_cuenta_la_tarjeta_queda_en_gris() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("118.00")))
        val servidor = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { servidor.await() }
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.isLoading).isTrue()
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo("Cargando la cuenta…")

        servidor.complete(Result.success(OrderDetail(id = "orden-1", total = BigDecimal("118.00"), amountLeft = BigDecimal("78.00"))))

        assertThat(viewModel.state.value.cardPaymentEnabled).isTrue()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D90_si_la_cuenta_no_se_pudo_leer_la_tarjeta_queda_en_gris_aunque_haya_red() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("118.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(BackendHttpException(500, "falla"))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.check).isNull()
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo("No se pudo cargar la cuenta")
        viewModel.viewModelScope.cancel()
    }

    /**
     * D90: al volver la red, el aparato avisa ~2 s antes de que el letrero «Sin conexión a internet» se quite (lo quita la
     * comprobación de conexión, no el aviso del aparato). En ese rato la tarjeta se veía habilitada bajo el letrero.
     */
    @Test
    fun D90_con_el_letrero_de_sin_internet_puesto_la_tarjeta_queda_en_gris_aunque_el_aparato_ya_tenga_red() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("118.00"), amountLeft = BigDecimal("118.00")))
        letrero.setInternetConnected(false)
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.isOnline).isTrue()
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo("Necesita conexión")

        letrero.setInternetConnected(true)

        assertThat(viewModel.state.value.cardPaymentEnabled).isTrue()
        viewModel.viewModelScope.cancel()
    }

    /**
     * Garantía arquitectónica pedida explícitamente: "a card charge is never
     * queued offline". [TableCheckoutViewModel.buildPaymentPayload] es una
     * función PURA — nunca toca [TablesRepository.payCash] (el único punto
     * por el que algo se encola en este ViewModel). Sin red o con red, el
     * camino de tarjeta jamás pasa por el outbox.
     */
    @Test
    fun buildPaymentPayload_nunca_llama_al_camino_de_efectivo_o_encola_nada() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        viewModel.onConnectivityChanged(online = false)

        viewModel.buildPaymentPayload(BigDecimal("150.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
    }

    // endregion

    // region — sin red: EFECTIVO SÍ funciona

    @Test
    fun sin_red_el_cobro_en_efectivo_si_funciona() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        viewModel.onConnectivityChanged(online = false)
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        // El monto paga el restante COMPLETO — onPaymentCompleted libera la
        // mesa sola, así que releaseTable() sí llama clearTable.
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal("150.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) }
        assertThat(viewModel.state.value.error).isNull()
        assertThat(viewModel.state.value.notice).contains("Sin conexión")
    }

    @Test
    fun un_cobro_en_efectivo_rechazado_marca_error_y_NO_mueve_el_restante() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("El cobro fue rechazado", "INVALID_PAYLOAD"))

        viewModel.payCash(BigDecimal("150.00"))

        // D19: el motivo va en su propio aviso (una relectura ya no lo borra antes de verse).
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("El cobro fue rechazado")
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("150.00"))
        assertThat(viewModel.state.value.tableReleased).isFalse()
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
    }

    // hz:44e1b3e6:D1 (Codex r7): la terminal retirada no cierra la pantalla entre el toque y el guardado: el efectivo ya se recibió.
    @Test
    fun un_efectivo_avisa_que_se_esta_guardando_hasta_que_se_guarda_se_rechaza_o_la_pantalla_muere() = runTest {
        val cuenta = Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val guardado = Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        val rechazo = Result.failure<TablesRepository.PayCashOutcome>(TablesRepository.PayCashRejectedException("El cobro fue rechazado", "INVALID_PAYLOAD"))
        for (final in listOf(guardado, rechazo, null)) {
            tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
            coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta
            val viewModel = createViewModel()
            val contesta = kotlinx.coroutines.CompletableDeferred<Result<TablesRepository.PayCashOutcome>>()
            coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } coAnswers { contesta.await() }
            assertThat(tableSession.efectivoSinGuardar.get()).isEqualTo(0)

            viewModel.payCash(BigDecimal("150.00"))
            assertThat(tableSession.efectivoSinGuardar.get()).isEqualTo(1)

            if (final != null) contesta.complete(final) else viewModel.viewModelScope.cancel()
            assertThat(tableSession.efectivoSinGuardar.get()).isEqualTo(0)
        }
    }

    @Test
    fun un_efectivo_rechazado_por_numero_le_dice_a_la_cajera_que_no_se_cobro_y_donde_verlo() = runTest {
        // D6: el texto del servidor («La secuencia del dispositivo ya fue utilizada…») no le dice nada a la cajera.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException(
                "La secuencia del dispositivo ya fue utilizada. Requiere revisión antes de repetir la operación.",
                "STALE_DEVICE_SEQUENCE",
            ))

        viewModel.payCash(BigDecimal("150.00"))

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(
            "No se registró el cobro: la terminal perdió su numeración (¿se reinstaló la app?). Avisa al gerente: queda en «Acciones rechazadas» de Mesas.",
        )
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("150.00"))
    }

    @Test
    fun D1_cuenta_regalada_en_cero_se_cierra_con_un_efectivo_de_cero_y_libera_la_mesa() = runTest {
        // hz:f0b1dac7:D1: cortesía de toda la cuenta → Total $0.00. Antes «Ingresa un monto válido» y la mesa quedaba ocupada.
        val item = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = "item-1", total = BigDecimal("45.00"))
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO, items = listOf(item)))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.cierraEnCero).isTrue()
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns cierreRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        // Founder «A» (11-dic): en vivo, nunca por la cola.
        coVerify(exactly = 1) { repository.cerrarEnCero(venueId, "orden-1", any(), any()) }
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { repository.clearTable(venueId, "mesa-1", "orden-1", false) }
        assertThat(viewModel.state.value.notice).isEqualTo("Cuenta cerrada")
        assertThat(viewModel.state.value.tableReleased).isTrue()
        assertThat(viewModel.state.value.error).isNull()
        viewModel.viewModelScope.cancel()
    }

    /** hz:80ad6cb1:D2 (Codex c-r4 #3): en «Por artículo» sin nada elegido, la cuenta regalada en $0.00 también se cierra. */
    @Test
    fun D2_por_articulo_sin_nada_elegido_la_cuenta_regalada_se_cierra() = runTest {
        val item = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = "item-1", total = BigDecimal("45.00"))
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO, items = listOf(item)))
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.PERPRODUCT)
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns cierreRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 1) { repository.cerrarEnCero(venueId, "orden-1", any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r1_3_el_cierre_en_cero_no_lleva_la_propina_escrita() = runTest {
        val item = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = "item-1", total = BigDecimal("45.00"))
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO, items = listOf(item)))
        val viewModel = createViewModel()
        viewModel.setTip("50.00")
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns cierreRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        // El cierre no lleva propina (su cuerpo es 0 y 0) y el recibo tampoco la enseña.
        coVerify(exactly = 1) { repository.cerrarEnCero(venueId, "orden-1", any(), any()) }
        assertThat(viewModel.state.value.cashReceipt?.totalAmount).isEqualTo(BigDecimal.ZERO)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r1_4_sin_red_el_cierre_en_cero_no_se_guarda_en_la_cola() = runTest {
        val item = com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = "item-1", total = BigDecimal("45.00"))
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO, items = listOf(item)))
        val viewModel = createViewModel()
        viewModel.onConnectivityChanged(online = false)

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.cerrarEnCero(any(), any(), any()) }
        assertThat(viewModel.state.value.error).isNull() // Codex r5 #4: el pie ya lo dice (cierreEnCeroEsperaPor)
        viewModel.viewModelScope.cancel()
    }

    private fun regaladaCon(vararg ids: String): Result<OrderDetail> = Result.success(
        OrderDetail(
            id = "orden-1", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO,
            items = ids.map { com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = it, total = BigDecimal("45.00")) },
        ),
    )

    @Test
    fun D1_codex_r2_1_si_la_relectura_no_contesta_el_cierre_no_sale_ni_se_encola() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(regaladaCon("item-1"), Result.failure(RuntimeException("timeout")))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 0) { repository.cerrarEnCero(any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(CIERRE_SIN_CONFIRMAR)
        assertThat(viewModel.state.value.tableReleased).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r2_2_si_llego_otra_ronda_regalada_el_cierre_no_sale_y_ensena_la_cuenta_nueva() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(regaladaCon("item-1"), regaladaCon("item-1", "item-2"))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 0) { repository.cerrarEnCero(any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(CUENTA_CAMBIO_ANTES_DE_CERRAR)
        assertThat(viewModel.state.value.check?.items?.map { it.id }).containsExactly("item-1", "item-2")
        viewModel.viewModelScope.cancel()
    }

    private fun cierreRegistrado() = Result.success(TablesRepository.PayCashOutcome(paymentId = "pay-0", orderNumber = "A-1", queued = false))

    private fun cerradaCon(vararg ids: String): Result<OrderDetail> = Result.success(
        OrderDetail(
            id = "orden-1", status = "COMPLETED", paymentStatus = "PAID", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO,
            items = ids.map { com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = it, total = BigDecimal("45.00")) },
        ),
    )

    @Test
    fun D1_codex_r5_2_sin_respuesta_el_reintento_relee_y_si_ya_esta_cerrada_lo_dice_sin_mandar_otra_vez() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        // carga · relectura del primer toque · relectura del reintento (el primer envío sí entró: ya está cerrada)
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(regaladaCon("item-1"), regaladaCon("item-1"), cerradaCon("item-1"))
        val cajas = mutableListOf<String?>()
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), captureNullable(cajas)) } returns
            Result.failure(TablesRepository.CierreSinRespuestaException())
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TablesRepository.CIERRE_SIN_RESPUESTA)
        assertThat(viewModel.state.value.cierraEnCero).isTrue() // el botón sigue para reintentar
        assertThat(cajas).containsExactly("caja-1") // va con la caja abierta de la terminal (Codex r5 #3)

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 1) { repository.cerrarEnCero(any(), any(), any(), any()) }
        coVerify(exactly = 3) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TablesRepository.CUENTA_YA_CERRADA)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r4_1_sin_respuesta_y_luego_otra_ronda_el_reintento_no_la_cierra_y_la_llave_se_tira() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            regaladaCon("item-1"), regaladaCon("item-1"), regaladaCon("item-1", "item-2"), regaladaCon("item-1", "item-2"),
        )
        val llaves = mutableListOf<String>()
        coEvery { repository.cerrarEnCero(venueId, "orden-1", capture(llaves), any()) } returnsMany listOf(
            Result.failure(TablesRepository.CierreSinRespuestaException()),
            cierreRegistrado(),
        )
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)
        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO) // llegó otra ronda (también regalada)

        assertThat(llaves).hasSize(1)
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(CUENTA_CAMBIO_ANTES_DE_CERRAR)
        assertThat(viewModel.state.value.check?.items?.map { it.id }).containsExactly("item-1", "item-2")

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO) // la cajera ya la vio

        assertThat(llaves).hasSize(2)
        assertThat(llaves[1]).isNotEqualTo(llaves[0])
        assertThat(viewModel.state.value.notice).isEqualTo("Cuenta cerrada")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r5_1_una_relectura_sola_tras_un_cierre_sin_respuesta_dice_en_que_quedo() = runTest {
        for ((leida, aviso) in listOf(
            cerradaCon("item-1") to TablesRepository.CUENTA_YA_CERRADA,
            regaladaCon("item-1", "item-2") to CUENTA_CAMBIO_ANTES_DE_CERRAR,
            // Codex r6 #1: quitaron el descuento: mismos renglones, ya no en $0.00
            Result.success(
                OrderDetail(
                    id = "orden-1", total = BigDecimal("45.00"), amountLeft = BigDecimal("45.00"),
                    items = listOf(com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = "item-1", total = BigDecimal("45.00"))),
                ),
            ) to CUENTA_CAMBIO_ANTES_DE_CERRAR,
            regaladaCon("item-1") to TablesRepository.CIERRE_SIN_RESPUESTA, // sin cambios: el reintento sigue con su llave
        )) {
            tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
            coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(regaladaCon("item-1"), regaladaCon("item-1"), leida)
            coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns Result.failure(TablesRepository.CierreSinRespuestaException())
            val viewModel = createViewModel()

            viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)
            cambiosDeLaCola.value = cambiosDeLaCola.value + 1 // la cola de la sucursal cambió: la pantalla relee sola
            testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
            testDispatcher.scheduler.runCurrent()

            assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(aviso)
            viewModel.viewModelScope.cancel()
        }
        coVerify(exactly = 4) { repository.cerrarEnCero(any(), any(), any(), any()) } // nunca se manda solo
    }

    @Test
    fun D1_codex_r6_2_y_3_una_relectura_fallida_no_tira_la_llave_y_la_que_ve_cerrada_cambia_el_aviso() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            regaladaCon("item-1"), regaladaCon("item-1"), Result.failure(RuntimeException("timeout")), regaladaCon("item-1"), cerradaCon("item-1"),
        )
        val llaves = mutableListOf<String>()
        coEvery { repository.cerrarEnCero(venueId, "orden-1", capture(llaves), any()) } returns
            Result.failure(TablesRepository.CierreSinRespuestaException())
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO) // sin respuesta
        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO) // la relectura falla
        // Codex r7 #3: pudo cerrarse: no dice «no se cerró», pide tocar otra vez.
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TablesRepository.CIERRE_SIN_RESPUESTA)
        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO) // la cuenta sigue igual: MISMA llave

        assertThat(llaves).hasSize(2)
        assertThat(llaves[1]).isEqualTo(llaves[0])

        cambiosDeLaCola.value = cambiosDeLaCola.value + 1 // y una relectura sola la ve cerrada
        testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TablesRepository.CUENTA_YA_CERRADA)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r7_2_el_boton_viejo_compara_contra_la_lista_que_vio_la_cajera() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        // la pantalla pintó item-1; una relectura ya trajo item-1 + item-2 (también regalada) y aún no se repinta
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(regaladaCon("item-1"), regaladaCon("item-1", "item-2"))
        coEvery { repository.cerrarEnCero(any(), any(), any(), any()) } returns cierreRegistrado()
        val viewModel = createViewModel()
        val pintada = viewModel.state.value.check

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO, cuentaDeLaPantalla = pintada)

        coVerify(exactly = 0) { repository.cerrarEnCero(any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(CUENTA_CAMBIO_ANTES_DE_CERRAR)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r8_2_el_reintento_guarda_la_lista_que_se_valido_y_conserva_su_llave() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        // pintó item-1 · una relectura trajo item-1 + item-2 · el toque relee item-1 (anularon item-2) · el reintento relee item-1
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany
            listOf(regaladaCon("item-1"), regaladaCon("item-1", "item-2"), regaladaCon("item-1"), regaladaCon("item-1"))
        val llaves = mutableListOf<String>()
        coEvery { repository.cerrarEnCero(venueId, "orden-1", capture(llaves), any()) } returns
            Result.failure(TablesRepository.CierreSinRespuestaException())
        val viewModel = createViewModel()
        val pintada = viewModel.state.value.check
        cambiosDeLaCola.value = cambiosDeLaCola.value + 1 // la pantalla relee sola y trae item-2 antes de repintar
        testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
        testDispatcher.scheduler.runCurrent()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO, cuentaDeLaPantalla = pintada)
        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO, cuentaDeLaPantalla = pintada)

        assertThat(llaves).hasSize(2)
        assertThat(llaves[1]).isEqualTo(llaves[0])
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r4_3_con_la_caja_sin_confirmar_en_el_servidor_el_cierre_no_sale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns regaladaCon("item-1")
        coEvery { caja.cajaParaCerrarEnVivo(venueId) } returns Result.failure(IllegalStateException(com.jaac.avoqado_tpv.features.shift.data.repository.CAJA_SE_ESTA_ABRIENDO))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 0) { repository.cerrarEnCero(any(), any(), any()) }
        assertThat(viewModel.state.value.error).isEqualTo(com.jaac.avoqado_tpv.features.shift.data.repository.CAJA_SE_ESTA_ABRIENDO)
        assertThat(viewModel.state.value.isProcessingCash).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r3_2_un_rechazo_del_servidor_se_dice_y_se_relee_la_cuenta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns regaladaCon("item-1")
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("Esta cuenta debe 45.00. No se cerró.", null))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("Esta cuenta debe 45.00. No se cerró.")
        assertThat(viewModel.state.value.tableReleased).isFalse()
        coVerify(exactly = 3) { repository.getOrder(venueId, "orden-1") } // carga, relectura y la de después del rechazo
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r3_3_con_el_servidor_mudo_el_cierre_espera_como_sin_red() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.getOrder(venueId, "orden-1") } returns regaladaCon("item-1")
        val viewModel = createViewModel()
        letrero.setServerConnected(false) // Wi‑Fi conectado, el SERVIDOR no contesta

        assertThat(viewModel.state.value.cierreEnCeroEsperaPor).isEqualTo(CUENTA_EN_CERO_SIN_RED)
        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 0) { repository.cerrarEnCero(any(), any(), any()) }
        assertThat(viewModel.state.value.error).isNull() // Codex r5 #4: el pie ya lo dice (cierreEnCeroEsperaPor)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_codex_r3_5_con_red_lenta_el_cierre_espera_la_relectura_y_cierra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            if (lecturas == 2) kotlinx.coroutines.delay(8_000)
            regaladaCon("item-1")
        }
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns cierreRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)
        testScheduler.advanceTimeBy(8_001)
        testScheduler.runCurrent()

        coVerify(exactly = 1) { repository.cerrarEnCero(venueId, "orden-1", any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D1_un_efectivo_de_cero_en_una_cuenta_que_no_esta_regalada_no_se_manda() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal.ZERO)

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.error).isEqualTo("Ingresa un monto válido")
        viewModel.viewModelScope.cancel()
    }

    // endregion

    // region — D49: otro aparato cambió la cuenta mientras «Cobrar» seguía abierto

    private fun cuentaCon(saldo: String): Result<OrderDetail> =
        Result.success(OrderDetail(id = "orden-1", total = BigDecimal(saldo), amountLeft = BigDecimal(saldo)))

    private fun cobroRegistrado(): Result<TablesRepository.PayCashOutcome> =
        Result.success(TablesRepository.PayCashOutcome(paymentId = "pay-1", orderNumber = "A-1", queued = false, receiptUrl = "https://avoqado.io/r/1"))

    @Test
    fun D49_si_otro_aparato_agrego_una_ronda_el_efectivo_no_cobra_el_saldo_viejo_y_ensena_el_nuevo() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("25.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaCon("25.00"), cuentaCon("75.00"))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("25.00"))

        viewModel.payCash(BigDecimal("25.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
        val s = viewModel.state.value
        assertThat(s.remaining).isEqualTo(BigDecimal("75.00"))
        // Codex r1 #4: en el aviso del cobro (se queda hasta «Entendido»), no en el error que una relectura borra.
        assertThat(s.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta \$75.00. Revisa antes de cobrar.")
        assertThat(s.cashReceipt).isNull()
        assertThat(s.isProcessingCash).isFalse()
        assertThat(s.tableReleased).isFalse()
        assertThat(tableSession.current()?.total).isEqualTo(BigDecimal("75.00"))
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_si_otro_aparato_ya_cobro_una_parte_el_efectivo_no_cobra_de_mas() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaCon("100.00"), cuentaCon("40.00"))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("40.00"))
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta \$40.00. Revisa antes de cobrar.")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_una_cuenta_anulada_en_otro_aparato_no_se_cobra() = runTest {
        // Codex r1 #1: la anulación conserva los importes; comparar sólo el saldo la dejaba cobrar (y PAY_CASH la reabría).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            cuentaCon("100.00"),
            Result.success(OrderDetail(id = "orden-1", status = "CANCELLED", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00"))),
        )
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("Esta cuenta se canceló en otro aparato: no se cobró.")
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal.ZERO)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_una_cuenta_que_otro_aparato_ya_cobro_no_se_cobra_otra_vez() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            cuentaCon("100.00"),
            Result.success(OrderDetail(id = "orden-1", paymentStatus = "PAID", total = BigDecimal("100.00"), amountLeft = BigDecimal.ZERO)),
        )
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("Esta cuenta ya se cobró en otro aparato: no se cobró otra vez.")
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal.ZERO)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_un_importe_mayor_a_lo_que_falta_no_se_cobra_ni_sin_red() = runTest {
        // Codex r1 #3: el botón pudo dibujarse con el saldo anterior ($100) cuando la pantalla ya tenía $60.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("60.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaCon("60.00")
        val viewModel = createViewModel()
        viewModel.onConnectivityChanged(online = false)

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta \$60.00. Revisa antes de cobrar.")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_si_el_cajero_sale_de_la_cuenta_mientras_se_relee_no_se_cobra_ni_se_toca_la_otra_sesion() = runTest {
        // Codex r1 #2: la respuesta tardía no escribe sobre la sesión que quedó activa ni cobra la cuenta que se dejó.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            if (lecturas == 2) tableSession.start(TableSession.Active(tableId = "mesa-2", orderId = "orden-2", total = BigDecimal("30.00")))
            cuentaCon(if (lecturas == 2) "90.00" else "75.00")
        }
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("75.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(tableSession.current()?.orderId).isEqualTo("orden-2")
        assertThat(tableSession.current()?.total).isEqualTo(BigDecimal("30.00"))
        assertThat(viewModel.state.value.isProcessingCash).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_si_otro_cobro_de_la_cuenta_esta_en_curso_no_cobra_y_dice_que_vuelva_a_abrirla() = runTest {
        // Codex r4 #2: otra TPV abrió un QR por los $100; el SERVIDOR los aparta (D4) y la cuenta lee $0 sin estar cobrada.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            cuentaCon("100.00"),
            Result.success(OrderDetail(id = "orden-1", paymentStatus = "PENDING", total = BigDecimal("100.00"), amountLeft = BigDecimal.ZERO)),
        )
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(OTRO_COBRO_EN_CURSO)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_una_cuenta_anulada_que_llega_en_una_lectura_normal_queda_en_cero() = runTest {
        // Codex r2 #1: la recarga pendiente copiaba los $100 que el SERVIDOR conserva en la cuenta anulada y volvía a ofrecerlos.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", status = "CANCELLED", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal.ZERO)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal.ZERO)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_un_segundo_toque_del_boton_viejo_no_cobra_aunque_sea_menor_que_el_saldo_nuevo() = runTest {
        // Codex r2 #2: el botón quedó en $25; la pantalla ya tiene $75. Antes pasaban los $25 como abono.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaCon("75.00")
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("25.00"), restanteDeLaPantalla = BigDecimal("25.00"))
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("25.00"), restanteDeLaPantalla = BigDecimal("25.00"))).isNull()

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta \$75.00. Revisa antes de cobrar.")
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        // El botón ya repintado (mismo saldo) sí cobra.
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) } returns cobroRegistrado()
        coEvery { repository.clearTable(any(), any(), any(), any()) } returns Result.success(Unit)
        viewModel.payCash(BigDecimal("75.00"), restanteDeLaPantalla = BigDecimal("75.00"))
        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_una_lectura_de_la_cuenta_que_se_dejo_no_escribe_en_la_sesion_nueva() = runTest {
        // Codex r2 #3: la recarga que vuelve después de salir de la cuenta no toca la que quedó activa.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            if (lecturas == 2) tableSession.start(TableSession.Active(tableId = "mesa-2", orderId = "orden-2", total = BigDecimal("30.00")))
            cuentaCon(if (lecturas == 2) "90.00" else "75.00")
        }
        val viewModel = createViewModel()

        viewModel.loadCheck()

        assertThat(tableSession.current()?.total).isEqualTo(BigDecimal("30.00"))
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("75.00"))
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_un_abono_propio_con_fraccion_de_centavo_no_dispara_un_falso_cambio() = runTest {
        // Codex r1 #5: «Monto libre» acepta $10.004; la cola manda $10.00 y la pantalla queda en 89.996 (se ve $90.00).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas++; cuentaCon(if (lecturas <= 2) "100.00" else "90.00") }
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } returns cobroRegistrado()
        coEvery { repository.clearTable(any(), any(), any(), any()) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("10.004"))
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("89.996"))
        viewModel.payCash(viewModel.state.value.remaining)

        coVerify(exactly = 2) { repository.payCash(venueId, "orden-1", false, any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_con_red_relee_la_cuenta_justo_antes_de_cobrar_y_si_no_cambio_cobra_y_dice_saldada() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        var lecturas = 0
        var lecturasAlCobrar = -1
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas++; cuentaCon("75.00") }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) } coAnswers {
            lecturasAlCobrar = lecturas
            cobroRegistrado()
        }
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()
        assertThat(lecturas).isEqualTo(1)

        viewModel.payCash(BigDecimal("75.00"))

        assertWithMessage("la cuenta se volvió a leer antes de cobrar").that(lecturasAlCobrar).isEqualTo(2)
        assertThat(viewModel.state.value.cashReceipt?.isSettlingPayment).isTrue()
        assertThat(viewModel.state.value.error).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_si_la_relectura_falla_el_efectivo_cobra_como_siempre() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaCon("75.00"), Result.failure(IOException("sin datos")))
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) } returns cobroRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("75.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) }
        assertThat(viewModel.state.value.error).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_si_la_relectura_tarda_mas_de_3_segundos_el_efectivo_no_espera_y_cobra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            if (lecturas == 2) kotlinx.coroutines.delay(10_000)
            cuentaCon("75.00")
        }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) } returns cobroRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("75.00"))
        testScheduler.advanceTimeBy(2_999)
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        testScheduler.advanceTimeBy(2)
        testScheduler.runCurrent()

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D49_sin_red_no_se_relee_la_cuenta_y_el_efectivo_cobra_como_siempre() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("75.00")))
        var lecturas = 0
        var lecturasAlCobrar = -1
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas++; cuentaCon("75.00") }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("75.00"), any(), any()) } coAnswers {
            lecturasAlCobrar = lecturas
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        }
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()
        viewModel.onConnectivityChanged(online = false)

        viewModel.payCash(BigDecimal("75.00"))

        assertThat(lecturasAlCobrar).isEqualTo(1)
        assertThat(viewModel.state.value.notice).contains("Sin conexión")
        viewModel.viewModelScope.cancel()
    }

    /**
     * hz:14c40593:D5: la cuenta separada se cobró aquí sin red ($89.10, a su llave) y sigue sin subir. La primera lectura no dijo con qué
     * llave nació y la de «Efectivo» sí: ni la cuenta completa, ni un abono, ni una parte se cobran encima.
     */
    @Test
    fun hz14c40593_D5_si_al_releer_se_sabe_que_ya_se_cobro_aqui_el_efectivo_no_se_cobra_otra_vez() = runTest {
        coEvery { syncOutbox.vivasQueMencionan(venueId, "llave-k") } returns
            listOf(filaD86("c1", SyncIntentTypes.PAY_CASH, """{"orderId":"llave-k","amountCents":8910,"tipCents":0}"""))
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } returns cobroRegistrado()
        coEvery { repository.clearTable(any(), any(), any(), any()) } returns Result.success(Unit)

        for ((forma, importe) in listOf(
            CheckoutSplitType.FULLPAYMENT to "89.10", CheckoutSplitType.CUSTOMAMOUNT to "40", CheckoutSplitType.EQUALPARTS to "44.55",
        )) {
            val orden = "orden-$forma"
            var lecturas = 0
            coEvery { repository.getOrder(venueId, orden) } coAnswers {
                if (++lecturas == 2) reloj.nacioCon(orden, "llave-k") // lo que hace TablesRepository con `separadaDe`
                Result.success(OrderDetail(id = orden, total = BigDecimal("89.10"), amountLeft = BigDecimal("89.10")))
            }
            tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = orden, total = BigDecimal("89.10")))
            val viewModel = createViewModel()
            viewModel.selectSplitType(forma)
            viewModel.setCustomAmountInput("40")
            assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

            viewModel.payCash(BigDecimal(importe))

            assertWithMessage("$forma, tras $lecturas lecturas").that(viewModel.state.value.avisoDelCobro).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
            assertThat(viewModel.state.value.isProcessingCash).isFalse()
            viewModel.viewModelScope.cancel()
        }
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
    }

    // endregion

    // region — 🧾 recibo de EFECTIVO: cierra la asimetría con TARJETA (propina ya
    // viajaba; lo nuevo es receiptUrl/autofactura + el gate de "invitar a
    // calificar SOLO al saldar la cuenta"). Ver KDoc de [CashReceiptSummary].

    @Test
    fun un_cobro_en_efectivo_exitoso_arma_cashReceipt_con_monto_propina_y_total() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), BigDecimal("20.00"), any()) } returns
            Result.success(
                TablesRepository.PayCashOutcome(
                    paymentId = "pay-1",
                    orderNumber = "A-100",
                    queued = false,
                    receiptUrl = "https://avoqado.io/r/1",
                    autofacturaAvailable = true,
                ),
            )
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal("150.00"))

        val receipt = viewModel.state.value.cashReceipt
        assertThat(receipt).isNotNull()
        assertThat(receipt!!.amount).isEqualTo(BigDecimal("150.00"))
        assertThat(receipt.tipAmount).isEqualTo(BigDecimal("20.00"))
        assertThat(receipt.totalAmount).isEqualTo(BigDecimal("170.00"))
        assertThat(receipt.orderNumber).isEqualTo("A-100")
        assertThat(receipt.receiptUrl).isEqualTo("https://avoqado.io/r/1")
        assertThat(receipt.autofacturaAvailable).isTrue()
        assertThat(receipt.queued).isFalse()
    }

    /**
     * Regresión explícita de "Tip: on every payment": la propina tecleada en
     * pantalla SIEMPRE viaja al `payCash()` real — un refactor que la
     * olvidara (p.ej. al tocar el orden de los parámetros) pasaría en verde
     * si este test no capturara el valor EXACTO.
     */
    @Test
    fun la_propina_tecleada_SIEMPRE_viaja_al_payCash_de_EFECTIVO() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()
        viewModel.setTip("15.50")
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        // El monto paga el restante COMPLETO — onPaymentCompleted libera la
        // mesa sola, así que releaseTable() sí llama clearTable.
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), BigDecimal("15.50"), any()) }
    }

    /** Gate central del founder: solo el pago que SALDA la cuenta invita a calificar. */
    @Test
    fun isSettlingPayment_true_cuando_el_monto_paga_el_restante_completo() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = "pay-1", orderNumber = "A-1", queued = false))
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal("150.00"))

        assertThat(viewModel.state.value.cashReceipt?.isSettlingPayment).isTrue()
    }

    /**
     * La regla dura del founder: pedir rating en CADA pago de una cuenta
     * dividida crearía un `Review` por split para la MISMA visita y sesgaría
     * el promedio del venue (`Review.venueId` los promedia TODOS —
     * `avoqado-server/prisma/schema.prisma:3716`). Un pago parcial jamás
     * debe traer `isSettlingPayment=true`.
     */
    @Test
    fun isSettlingPayment_false_en_un_pago_PARCIAL_de_una_cuenta_dividida() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("200.00"), amountLeft = BigDecimal("200.00")))
        val viewModel = createViewModel()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = "pay-1", orderNumber = "A-1", queued = false))

        viewModel.payCash(BigDecimal("50.00")) // 1 de 4 partes de $200

        assertThat(viewModel.state.value.cashReceipt?.isSettlingPayment).isFalse()
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
    }

    @Test
    fun un_cobro_en_efectivo_encolado_offline_TAMBIEN_produce_cashReceipt_sin_receiptUrl() = runTest {
        // "Receipt: on every payment" incluye el camino offline — sin URL
        // digital todavía (el server no lo generó), pero la confirmación de
        // recibo SÍ aparece; nunca se queda en silencio como antes del fix.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)

        viewModel.payCash(BigDecimal("150.00"))

        val receipt = viewModel.state.value.cashReceipt
        assertThat(receipt).isNotNull()
        assertThat(receipt!!.queued).isTrue()
        assertThat(receipt.receiptUrl).isNull()
    }

    @Test
    fun consumeCashReceipt_limpia_el_recibo_del_estado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = "pay-1", orderNumber = "A-1", queued = false))
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        viewModel.payCash(BigDecimal("150.00"))
        assertThat(viewModel.state.value.cashReceipt).isNotNull()

        viewModel.consumeCashReceipt()

        assertThat(viewModel.state.value.cashReceipt).isNull()
    }

    /** Regresión: TARJETA sigue sin tocar el mecanismo de EFECTIVO ni su recibo. */
    @Test
    fun un_cargo_con_TARJETA_nunca_arma_cashReceipt() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()

        viewModel.buildPaymentPayload(BigDecimal("150.00"))

        assertThat(viewModel.state.value.cashReceipt).isNull()
    }

    // endregion

    // region — pago parcial regresa con el restante; llegar a cero libera la mesa sola

    @Test
    fun un_pago_parcial_regresa_al_cobro_con_el_restante() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("200.00"), amountLeft = BigDecimal("200.00")))
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("120.00"))

        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("80.00"))
        assertThat(viewModel.state.value.tableReleased).isFalse()
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
    }

    @Test
    fun al_llegar_a_cero_la_mesa_se_libera_sola() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("200.00"), amountLeft = BigDecimal("200.00")))
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("200.00"))

        // BigDecimal("200.00") - BigDecimal("200.00") = BigDecimal("0.00") —
        // NO es .equals() a BigDecimal.ZERO (escala 0 vs 2); lo que importa
        // para "se liberó la mesa" es compareTo == 0, no la escala exacta.
        assertThat(viewModel.state.value.remaining.compareTo(BigDecimal.ZERO)).isEqualTo(0)
        assertThat(viewModel.state.value.tableReleased).isTrue()
        coVerify(exactly = 1) { repository.clearTable(venueId, "mesa-1", "orden-1", false) }
    }

    @Test
    fun D85_cobrar_una_cuenta_de_la_mesa_mientras_otra_debe_suelta_su_sesion_y_deja_la_mesa_ocupada() = runTest {
        // Codex r1 #2: M8 tiene la cuenta B (de la terminal, $20) y la A (de otro mesero, $30). Se cobra B completa: el
        // SERVIDOR no libera la mesa porque A debe (400). B ya no debe, así que la sesión se suelta: no queda «Tu mesa»
        // pegada a una cuenta pagada. La mesa sigue ocupada por A (no se reintenta ni se encola nada).
        tableSession.start(TableSession.Active(tableId = "m8", orderId = "b", total = BigDecimal("20.00")))
        coEvery { repository.getOrder(venueId, "b") } returnsMany listOf(
            Result.success(OrderDetail(id = "b", total = BigDecimal("20.00"), amountLeft = BigDecimal("20.00"))),
            Result.success(OrderDetail(id = "b", status = "COMPLETED", paymentStatus = "PAID", total = BigDecimal("20.00"))),
        )
        coEvery { repository.clearTable(venueId, "m8", "b", false) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Cannot clear table with unpaid order ORD-A"))
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("20.00"))

        assertThat(viewModel.state.value.tableReleased).isTrue()
        assertThat(tableSession.current()).isNull()
        coVerify(exactly = 1) { repository.clearTable(venueId, "m8", "b", false) }
    }

    @Test
    fun D85_si_el_servidor_dice_que_SU_cuenta_todavia_debe_la_sesion_se_queda() = runTest {
        // El caso que ya protegía el rechazo: la propina de una tarjeta todavía no se refleja y el SERVIDOR ve la cuenta
        // con saldo. La sesión se queda para poder volver a ella.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00"))),
            Result.success(OrderDetail(id = "orden-1", status = "PENDING", paymentStatus = "PARTIAL", total = BigDecimal("100.00"))),
        )
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Cannot clear table with unpaid order ORD-1"))
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("100.00"))

        assertThat(tableSession.current()?.orderId).isEqualTo("orden-1")
    }

    @Test
    fun D85_cerrar_el_recibo_antes_de_que_conteste_no_deja_la_sesion_pegada_a_la_cuenta_pagada() = runTest {
        // Codex r2 #2: la pregunta por la cuenta tarda y el cajero cierra el recibo (la pantalla se va y su scope se
        // cancela). La liberación termina igual.
        tableSession.start(TableSession.Active(tableId = "m8", orderId = "b", total = BigDecimal("20.00")))
        val respuesta = CompletableDeferred<Result<OrderDetail>>()
        var llamadas = 0
        coEvery { repository.getOrder(venueId, "b") } coAnswers {
            llamadas++
            if (llamadas == 1) {
                Result.success(OrderDetail(id = "b", total = BigDecimal("20.00"), amountLeft = BigDecimal("20.00")))
            } else {
                respuesta.await()
            }
        }
        coEvery { repository.clearTable(venueId, "m8", "b", false) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Cannot clear table with unpaid order ORD-A"))
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("20.00"))
        viewModel.viewModelScope.cancel()
        respuesta.complete(Result.success(OrderDetail(id = "b", status = "COMPLETED", paymentStatus = "PAID")))

        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun D85_una_liberacion_que_llega_tarde_no_borra_la_sesion_de_otra_mesa_que_ya_abrio_el_mesero() = runTest {
        // La liberación ya no muere con la pantalla: si contesta tarde y el mesero ya entró a otra mesa, no la toca.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("50.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("50.00"), amountLeft = BigDecimal("50.00")))
        val servidor = CompletableDeferred<Result<Unit>>()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } coAnswers { servidor.await() }
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("50.00"))
        tableSession.start(TableSession.Active(tableId = "mesa-2", orderId = "orden-2"))
        servidor.complete(Result.success(Unit))

        assertThat(tableSession.current()?.orderId).isEqualTo("orden-2")
    }

    @Test
    fun D85_si_no_se_puede_preguntar_por_la_cuenta_la_sesion_se_queda() = runTest {
        tableSession.start(TableSession.Active(tableId = "m8", orderId = "b", total = BigDecimal("20.00")))
        coEvery { repository.getOrder(venueId, "b") } returnsMany listOf(
            Result.success(OrderDetail(id = "b", total = BigDecimal("20.00"), amountLeft = BigDecimal("20.00"))),
            Result.failure(java.io.IOException("sin red")),
        )
        coEvery { repository.clearTable(venueId, "m8", "b", false) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Cannot clear table with unpaid order ORD-A"))
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("20.00"))

        assertThat(tableSession.current()?.orderId).isEqualTo("b")
    }

    @Test
    fun un_pago_de_MAS_del_restante_nunca_deja_el_restante_en_negativo() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("50.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("50.00"), amountLeft = BigDecimal("50.00")))
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("60.00"))

        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal.ZERO)
        assertThat(viewModel.state.value.tableReleased).isTrue()
    }

    // endregion

    // region — dinero: BigDecimal exacto donde Double divergiría

    @Test
    fun chargeableAmount_por_articulo_suma_BigDecimal_exacto_donde_Double_divergiria() = runTest {
        // 0.10 + 0.20 + 0.05 = 0.35 exacto en BigDecimal. En Double da
        // 0.35000000000000003 (verificado — el mismo caso ya probado en
        // PendingRoundCartTest de la Task 7).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("0.35")))
        val check = OrderDetail(
            id = "orden-1",
            total = BigDecimal("0.35"),
            amountLeft = BigDecimal("0.35"),
            items = listOf(
                OrderDetailItem(id = "i1", total = BigDecimal("0.10")),
                OrderDetailItem(id = "i2", total = BigDecimal("0.20")),
                OrderDetailItem(id = "i3", total = BigDecimal("0.05")),
            ),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(check)
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.PERPRODUCT)
        viewModel.toggleItemSelected("i1")
        viewModel.toggleItemSelected("i2")
        viewModel.toggleItemSelected("i3")

        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("0.35"))
    }

    /**
     * "Split is all-or-nothing" para la selección de artículos: deseleccionar
     * UNO cambia el monto exacto de lo que se cobra — nunca se queda un
     * residuo fantasma de una línea que ya no está seleccionada.
     */
    @Test
    fun chargeableAmount_por_articulo_al_deseleccionar_uno_recalcula_exacto() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("0.35")))
        val check = OrderDetail(
            id = "orden-1",
            total = BigDecimal("0.35"),
            amountLeft = BigDecimal("0.35"),
            items = listOf(
                OrderDetailItem(id = "i1", total = BigDecimal("0.10")),
                OrderDetailItem(id = "i2", total = BigDecimal("0.20")),
                OrderDetailItem(id = "i3", total = BigDecimal("0.05")),
            ),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(check)
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.PERPRODUCT)
        viewModel.toggleItemSelected("i1")
        viewModel.toggleItemSelected("i2")
        viewModel.toggleItemSelected("i3")
        viewModel.toggleItemSelected("i2") // deselecciona i2

        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("0.15"))
    }

    // hz:97eaf58b:D2: el SERVIDOR deja el renglón regalado a su precio (total = 10) y lo descuenta de la cuenta: $60 en productos, $50 por pagar.
    private fun cuentaConRegalo(regalados: Set<String> = setOf("pan"), pagados: List<String> = emptyList(), restante: String = "50.00") = Result.success(
        OrderDetail(
            id = "orden-1", total = BigDecimal(restante), amountLeft = BigDecimal(restante), paidItemIds = pagados,
            items = listOf("cafe" to "30.00", "postre" to "20.00", "pan" to "10.00").map { (id, total) ->
                OrderDetailItem(id = id, productName = id, total = BigDecimal(total), isCortesia = id in regalados)
            },
            tarjeta = TarjetaDeLaCuenta(total = BigDecimal(restante), restante = BigDecimal(restante)),
        ),
    )

    private fun porProducto(vararg elegidos: String): TableCheckoutViewModel = createViewModel().apply {
        selectSplitType(CheckoutSplitType.PERPRODUCT)
        elegidos.forEach(::toggleItemSelected)
    }

    /** Visto en la PAX (16-dic): el pan de cortesía salía a $10.00 y el botón decía «Tarjeta $10.00». */
    @Test
    fun D2_por_producto_lo_regalado_no_se_cobra_ni_viaja_como_pagado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaConRegalo()

        assertThat(porProducto("pan").chargeableAmount()).isEqualToIgnoringScale("0")

        val viewModel = porProducto("cafe", "pan")
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("30.00")
        assertThat(viewModel.buildPaymentPayload(BigDecimal("30.00")).paidProductIds).containsExactly("cafe")
    }

    /** El café ya se pagó y el pan es cortesía: el postre cobra justo lo que falta. */
    @Test
    fun D2_por_producto_con_uno_pagado_y_uno_regalado_queda_el_que_falta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaConRegalo(pagados = listOf("cafe"), restante = "20.00")

        val viewModel = porProducto("cafe", "postre", "pan")

        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("20.00")
        assertThat(viewModel.buildPaymentPayload(BigDecimal("20.00")).paidProductIds).containsExactly("postre")
    }

    /** El GERENTE regala el pan desde otro aparato con el pan ya elegido, y esta pantalla relee la cuenta. */
    @Test
    fun D2_por_producto_lo_que_se_regala_ya_elegido_deja_de_estarlo_al_releer() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        var ahora = cuentaConRegalo(regalados = emptySet(), restante = "60.00")
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { ahora }
        val viewModel = porProducto("cafe", "pan")
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("40.00")
        ahora = cuentaConRegalo()

        viewModel.loadCheck()

        assertThat(viewModel.state.value.selectedItemIds).containsExactly("cafe")
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("30.00")
    }

    /** Lo mismo, pero la pantalla no se enteró: al tocar «Tarjeta $10.00» se relee, la tarjeta no sale y el pan deja de estar elegido. */
    @Test
    fun D2_por_producto_la_tarjeta_no_sale_con_algo_recien_regalado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaConRegalo(regalados = emptySet(), restante = "60.00"), cuentaConRegalo())
        val viewModel = porProducto("pan")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("10.00"))).isNull()

        assertThat(viewModel.state.value.selectedItemIds).isEmpty()
        assertThat(viewModel.state.value.avisoDelCobro).contains("La cuenta cambió")
        viewModel.viewModelScope.cancel()
    }

    /** Codex código r1 #3: lo regalado era lo único que faltaba. No hay ningún cobro en curso: se avisa que la cuenta cambió. */
    @Test
    fun D2_si_regalan_lo_unico_que_faltaba_no_dice_que_hay_otro_cobro() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        fun soloPan(regalado: Boolean, falta: String) = Result.success(
            OrderDetail(
                id = "orden-1", total = BigDecimal(falta), amountLeft = BigDecimal(falta),
                items = listOf(OrderDetailItem(id = "pan", productName = "pan", total = BigDecimal("10.00"), isCortesia = regalado)),
                tarjeta = TarjetaDeLaCuenta(total = BigDecimal(falta), restante = BigDecimal(falta)),
            ),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(soloPan(false, "10.00"), soloPan(true, "0.00"))
        val viewModel = porProducto("pan")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("10.00"))).isNull()

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta $0.00. Revisa antes de cobrar.")
        viewModel.viewModelScope.cancel()
    }

    // region — hz:2c97a6ba:D1: «Por producto» con descuento: cada quien paga lo suyo ya con su parte

    /** Café $30, postre $20 y pan $10 = $60 en productos. [netos] = lo que cobra cada uno según el SERVIDOR; sin ellos, uno que no lo manda. */
    private fun cuentaConDescuento(
        restante: String,
        netos: Map<String, String> = emptyMap(),
        pagados: List<String> = emptyList(),
        pagos: List<OrderDetailPayment> = emptyList(),
    ) = Result.success(
        OrderDetail(
            id = "orden-1", total = BigDecimal(restante), amountLeft = BigDecimal(restante), paidItemIds = pagados, payments = pagos,
            items = listOf("cafe" to "30.00", "postre" to "20.00", "pan" to "10.00").map { (id, total) ->
                OrderDetailItem(id = id, productName = id, total = BigDecimal(total), chargedTotal = netos[id]?.let(::BigDecimal))
            },
            tarjeta = TarjetaDeLaCuenta(total = BigDecimal(restante), restante = BigDecimal(restante)),
        ),
    )

    private fun abono(importe: String, producto: String? = null, vueltoADeber: String? = null) = OrderDetailPayment(
        id = "pago-$importe-$producto", amount = BigDecimal(importe), status = "COMPLETED",
        type = if (vueltoADeber != null) "REFUND" else "REGULAR",
        allocations = listOf(OrderDetailAllocation(orderItemId = producto)),
        reopenedAmount = vueltoADeber?.let(::BigDecimal),
    )

    private suspend fun loQueCuesta(cuenta: Result<OrderDetail>, vararg elegidos: String): BigDecimal {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta
        return porProducto(*elegidos).chargeableAmount()
    }

    /** Antes: $30 + $20 + $4, y quien pagaba al último pagaba de menos. */
    @Test
    fun hz2c97a6ba_D1_con_diez_por_ciento_cada_producto_lleva_su_parte() = runTest {
        assertThat(loQueCuesta(cuentaConDescuento("54.00"), "cafe")).isEqualToIgnoringScale("27.00")
        assertThat(loQueCuesta(cuentaConDescuento("54.00"), "postre")).isEqualToIgnoringScale("18.00")
        assertThat(loQueCuesta(cuentaConDescuento("54.00"), "pan")).isEqualToIgnoringScale("9.00")
        assertThat(loQueCuesta(cuentaConDescuento("54.00"), "cafe", "postre", "pan")).isEqualToIgnoringScale("54.00")
    }

    /** Uno por uno hasta cero: el último no hereda el descuento de los demás ni deja centavos. */
    @Test
    fun hz2c97a6ba_D1_uno_por_uno_termina_en_cero() = runTest {
        // $60 − $9.99 = $50.01: los centavos no dan exacto.
        val cafe = loQueCuesta(cuentaConDescuento("50.01"), "cafe")
        assertThat(cafe).isEqualToIgnoringScale("25.01")
        val trasElCafe = cuentaConDescuento("25.00", pagados = listOf("cafe"), pagos = listOf(abono("25.01", "cafe")))
        val postre = loQueCuesta(trasElCafe, "postre")
        assertThat(postre).isEqualToIgnoringScale("16.67")
        val alFinal = cuentaConDescuento(
            "8.33", pagados = listOf("cafe", "postre"), pagos = listOf(abono("25.01", "cafe"), abono("16.67", "postre")),
        )
        assertThat(loQueCuesta(alFinal, "pan")).isEqualToIgnoringScale("8.33")
    }

    /** La rebaja es de UN producto ($10 al postre): la lleva él, no todos. Lo dice el SERVIDOR. */
    @Test
    fun hz2c97a6ba_D1_la_rebaja_de_un_producto_se_queda_en_ese_producto() = runTest {
        val cuenta = cuentaConDescuento("50.00", netos = mapOf("cafe" to "30.00", "postre" to "10.00", "pan" to "10.00"))
        assertThat(loQueCuesta(cuenta, "cafe")).isEqualToIgnoringScale("30.00")
        assertThat(loQueCuesta(cuenta, "postre")).isEqualToIgnoringScale("10.00")
    }

    /** Alguien abonó $27 sin decir qué pagaba: los productos no bajan a la mitad, y lo último que se cobra es lo que falta. */
    @Test
    fun hz2c97a6ba_D1_un_abono_suelto_no_abarata_los_productos() = runTest {
        val cuenta = cuentaConDescuento("27.00", pagos = listOf(abono("27.00")))
        assertThat(loQueCuesta(cuenta, "postre")).isEqualToIgnoringScale("18.00")
        assertThat(loQueCuesta(cuenta, "cafe", "postre", "pan")).isEqualToIgnoringScale("27.00")
        // Sin descuento, igual que siempre.
        assertThat(loQueCuesta(cuentaConDescuento("30.00", pagos = listOf(abono("30.00"))), "postre")).isEqualToIgnoringScale("20.00")
    }

    /** Codex r1 #1: con un abono suelto el botón cobra menos que la suma de la lista; la pantalla lo dice. */
    @Test
    fun hz2c97a6ba_D1_la_pantalla_dice_por_que_se_cobra_menos() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaConDescuento("27.00", pagos = listOf(abono("27.00")))
        assertThat(avisoDePorProducto(porProducto("postre").state.value)).contains("su parte de los descuentos")
        assertThat(avisoDePorProducto(porProducto("cafe", "postre").state.value)).isEqualTo("Se cobra sólo lo que falta de la cuenta.")
        // Sin descuentos ni abonos no hay nada que explicar.
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaConDescuento("60.00")
        assertThat(avisoDePorProducto(porProducto("cafe", "postre").state.value)).isNull()
    }

    /** El café se pagó y se devolvió: vuelve a deberse, pero no se lo cobran a quien paga el postre. */
    @Test
    fun hz2c97a6ba_D1_una_devolucion_no_encarece_lo_que_falta() = runTest {
        val cuenta = cuentaConDescuento(
            "54.00", pagados = listOf("cafe"), pagos = listOf(abono("27.00", "cafe"), abono("-27.00", vueltoADeber = "27.00")),
        )
        assertThat(loQueCuesta(cuenta, "postre")).isEqualToIgnoringScale("18.00")
        // Una devolución que no volvió a deberse no mueve nada.
        val sinReabrir = cuentaConDescuento(
            "27.00", pagados = listOf("cafe"), pagos = listOf(abono("27.00", "cafe"), abono("-27.00", vueltoADeber = "0.00")),
        )
        assertThat(loQueCuesta(sinReabrir, "postre")).isEqualToIgnoringScale("18.00")
    }

    /** Todo lo que se eligió es gratis (100 % de descuento en ese producto): nada que cobrar, el botón se queda apagado. */
    @Test
    fun hz2c97a6ba_D1_un_producto_rebajado_a_cero_no_cobra_nada() = runTest {
        val cuenta = cuentaConDescuento("40.00", netos = mapOf("cafe" to "30.00", "postre" to "0.00", "pan" to "10.00"))
        assertThat(loQueCuesta(cuenta, "postre")).isEqualToIgnoringScale("0")
    }

    /** Codex r1 #1: $100.01 entre tres: la suma de los precios de la lista es, al centavo, lo que dice el botón, se elija lo que se elija. */
    @Test
    fun hz2c97a6ba_D1_la_lista_suma_lo_mismo_que_el_boton() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        for (restante in listOf("100.01", "50.01", "40.00", "53.99", "0.02")) {
            coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaConDescuento(restante)
            for (elegidos in listOf(listOf("cafe", "postre"), listOf("cafe", "pan"), listOf("postre", "pan"), listOf("cafe", "postre", "pan"))) {
                val viewModel = porProducto(*elegidos.toTypedArray())
                val lista = elegidos.fold(BigDecimal.ZERO) { suma, id -> suma + viewModel.state.value.importePorProducto(setOf(id)) }
                assertWithMessage("$restante $elegidos").that(viewModel.chargeableAmount()).isEqualToIgnoringScale(lista)
                viewModel.viewModelScope.cancel()
            }
            assertThat(loQueCuesta(cuentaConDescuento(restante), "cafe", "postre", "pan")).isEqualToIgnoringScale(restante)
        }
    }

    /** Codex r1 #2: todo con 100 % de descuento y un descorche fijo de $50: antes se podía cobrar eligiendo un producto; que siga así. */
    @Test
    fun hz2c97a6ba_D1_todo_gratis_con_un_cargo_por_servicio_se_puede_cobrar() = runTest {
        val cuenta = cuentaConDescuento("50.00", netos = mapOf("cafe" to "0.00", "postre" to "0.00", "pan" to "0.00"))
        assertThat(loQueCuesta(cuenta, "cafe", "postre", "pan")).isEqualToIgnoringScale("50.00")
        assertThat(loQueCuesta(cuenta, "cafe")).isEqualToIgnoringScale("25.00")
    }

    /** Al tocar «Tarjeta $27.00» se relee: con el mismo descuento sale; si el GERENTE lo quitó (ahora $30.00), no. */
    @Test
    fun hz2c97a6ba_D1_la_tarjeta_sale_con_el_precio_rebajado_y_no_si_cambio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var ahora = cuentaConDescuento("54.00")
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { ahora }
        val viewModel = porProducto("cafe")
        ahora = cuentaConDescuento("60.00")
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("27.00"))).isNull()
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("30.00")

        val solicitud = viewModel.prepararCobroConTarjeta(BigDecimal("30.00"))
        assertThat(solicitud?.amount).isEqualToIgnoringScale("30.00")
        assertThat(solicitud?.paidProductIds).containsExactly("cafe")
        viewModel.viewModelScope.cancel()
    }

    // endregion

    @Test
    fun chargeableAmount_nunca_excede_el_restante_sin_importar_el_monto_tecleado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("999.00")

        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    // endregion

    // region — regresión: offline-first de lectura (patrón ya establecido en Tasks 6/7)

    @Test
    fun un_refresco_fallido_no_borra_el_cheque_ya_cargado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("50.00"), amountLeft = BigDecimal("50.00")))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.check).isNotNull()

        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(IOException("sin red"))
        viewModel.loadCheck()

        assertThat(viewModel.state.value.check).isNotNull()
        assertThat(viewModel.state.value.errorMessage).isNull()
    }

    // endregion

    // region — sesión provisional: EFECTIVO puede cobrar (localOrderId), TARJETA no

    @Test
    fun sesion_provisional_deshabilita_tarjeta_pero_efectivo_sigue_disponible() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-uuid-123")
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo("La mesa aún no se sincroniza")
        coVerify(exactly = 0) { repository.getOrder(any(), any()) } // nada que cargar todavía
        // PAX sin Wi‑Fi, 23-dic (hz:9a3fa1e1:D4): lo que le falta al mesero es internet, no «sincronizar».
        letrero.updateState(hasInternet = false, hasServer = false)
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo("Necesita conexión")
    }

    @Test
    fun D79_mesa_abierta_sin_red_al_llegar_a_cero_libera_nombrando_su_cuenta_local() = runTest {
        // La mesa se abrió sin red: «Liberar mesa» debe decir QUÉ cuenta soltó (su id local), para que el SERVIDOR
        // no rechace por la otra cuenta que la mesa recibió mientras tanto (D51/D71) y no quede nada por revisar.
        tableSession.open(tableId = "mesa-1", localOrderId = "local-uuid-123")
        coEvery { repository.clearTable(any(), any(), any(), any()) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.onPaymentCompleted(BigDecimal("100.00"))

        coVerify(exactly = 1) { repository.clearTable(venueId, "mesa-1", "local-uuid-123", true) }
    }

    // endregion

    // region — Fase 1: APPLY_DISCOUNT

    @Test
    fun loadAvailableDiscounts_puebla_la_lista_desde_el_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        val discounts = listOf(
            AvailableDiscount(id = "d1", name = "Cliente frecuente", type = "PERCENTAGE", value = BigDecimal("10"), requiresApproval = false, estimatedSavings = BigDecimal("45.00")),
        )
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } returns Result.success(discounts)

        viewModel.loadAvailableDiscounts()

        assertThat(viewModel.availableDiscounts.value).isEqualTo(discounts)
        assertThat(viewModel.isLoadingDiscounts.value).isFalse()
        assertThat(viewModel.discountsLoadError.value).isNull()
    }

    // D2 (hz:6884f503:D2, N86 17-nov): sin red la hoja decía «No hay descuentos disponibles para esta cuenta», que es otra
    // cosa. La lista vacía de un ÉXITO y la de un fallo ya no se confunden, y el «sin red» sale de ESTA petición.
    @Test
    fun loadAvailableDiscounts_sin_red_dice_sin_conexion_y_no_que_no_hay_descuentos() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } returns Result.failure(java.io.IOException("Unable to resolve host"))

        viewModel.loadAvailableDiscounts()

        assertThat(viewModel.discountsLoadError.value).startsWith("Sin conexión")
        assertThat(viewModel.discountsLoadError.value).contains("necesita internet")
        assertThat(viewModel.availableDiscounts.value).isEmpty()
        assertThat(viewModel.isLoadingDiscounts.value).isFalse()
    }

    @Test
    fun loadAvailableDiscounts_rechazo_del_servidor_no_dice_sin_conexion() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 403, message = "Sin permiso"))

        viewModel.loadAvailableDiscounts()

        assertThat(viewModel.discountsLoadError.value).isEqualTo("No se pudieron cargar los descuentos.")
    }

    @Test
    fun loadAvailableDiscounts_que_vuelve_a_cargar_bien_borra_el_aviso_anterior() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } returns Result.failure(java.io.IOException("timeout"))
        viewModel.loadAvailableDiscounts()
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } returns Result.success(emptyList())

        viewModel.loadAvailableDiscounts()

        // Ahora sí es «no hay»: un éxito con la lista vacía.
        assertThat(viewModel.discountsLoadError.value).isNull()
        assertThat(viewModel.availableDiscounts.value).isEmpty()
    }

    // D2 (Codex r1): abrir, cerrar y volver a abrir la hoja deja dos cargas en vuelo. La que llega TARDE (la vieja) no pisa a la vigente.
    @Test
    fun una_carga_vieja_de_descuentos_que_falla_tarde_no_pisa_a_la_vigente() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        val vieja = CompletableDeferred<Result<List<AvailableDiscount>>>()
        val vigente = CompletableDeferred<Result<List<AvailableDiscount>>>()
        val respuestas = ArrayDeque(listOf(vieja, vigente))
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } coAnswers { respuestas.removeFirst().await() }

        viewModel.loadAvailableDiscounts()
        viewModel.loadAvailableDiscounts()
        vigente.complete(Result.success(emptyList()))
        assertThat(viewModel.isLoadingDiscounts.value).isFalse()
        vieja.complete(Result.failure(java.io.IOException("timeout")))

        assertThat(viewModel.discountsLoadError.value).isNull()
        assertThat(viewModel.availableDiscounts.value).isEmpty()
        assertThat(viewModel.isLoadingDiscounts.value).isFalse()
    }

    @Test
    fun un_exito_viejo_de_descuentos_no_borra_el_aviso_de_la_carga_vigente_ni_apaga_su_carga() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        val vieja = CompletableDeferred<Result<List<AvailableDiscount>>>()
        val vigente = CompletableDeferred<Result<List<AvailableDiscount>>>()
        val respuestas = ArrayDeque(listOf(vieja, vigente))
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } coAnswers { respuestas.removeFirst().await() }

        viewModel.loadAvailableDiscounts()
        viewModel.loadAvailableDiscounts()
        vieja.complete(Result.success(emptyList()))
        // La vigente sigue en camino: la hoja sigue cargando.
        assertThat(viewModel.isLoadingDiscounts.value).isTrue()
        vigente.complete(Result.failure(java.io.IOException("timeout")))

        assertThat(viewModel.discountsLoadError.value).startsWith("Sin conexión")
        assertThat(viewModel.isLoadingDiscounts.value).isFalse()
    }

    @Test
    fun applyDiscount_encolado_sin_red_se_ve_como_pendiente_NUNCA_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } returns
            Result.success(TablesRepository.DiscountOutcome(queued = true, amount = null, newOrderTotal = null))
        val viewModel = createViewModel()

        viewModel.applyDiscount("d1")

        assertThat(viewModel.state.value.notice).contains("Sin conexión")
        assertThat(viewModel.state.value.errorMessage).isNull()
        coVerify(exactly = 1) { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) }
    }

    // D2 (hz:2a215c44:D2): un descuento de categoría sin red ya no dice «guardado»: dice que no se pudo confirmar y que revise la cuenta.
    @Test
    fun d2_un_descuento_que_no_es_de_cuenta_sin_red_dice_que_no_se_pudo_confirmar_y_no_guardado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.getAvailableDiscounts(venueId, "orden-1") } returns Result.success(
            listOf(
                AvailableDiscount(
                    id = "d2", name = "Bebidas 20 %", type = "PERCENTAGE", value = BigDecimal("20"),
                    requiresApproval = false, estimatedSavings = BigDecimal("9.00"), deCuenta = false,
                ),
            ),
        )
        coEvery { repository.applyDiscount(venueId, "orden-1", "d2", false, any(), any()) } returns
            Result.failure(TablesRepository.ScopedDiscountRequiresConnectionException())
        val viewModel = createViewModel()
        viewModel.loadAvailableDiscounts()

        viewModel.applyDiscount("d2")
        // Codex r3 #3: la fila nueva de la cola dispara una relectura; si contesta, el aviso no se borra antes de verse.
        viewModel.loadCheck()

        // Codex r3 #3, r4, r5, r6: el aviso se queda en el pie (no es pasajero) hasta «Entendido»; abrir otra vez la lista no lo borra.
        assertThat(viewModel.state.value.descuentoSinConexion)
            .isEqualTo("Sin conexión: no pudimos confirmar el descuento. Cuando la cuenta se sincronice, revisa el total: si el descuento falta y todavía corresponde, dalo otra vez.")
        assertThat(viewModel.state.value.notice ?: "").doesNotContain("guardado")
        assertThat(viewModel.state.value.errorMessage).isNull()
        coVerify(exactly = 1) { repository.applyDiscount(venueId, "orden-1", "d2", false, any(), any()) }
        viewModel.loadAvailableDiscounts()
        assertThat(viewModel.state.value.descuentoSinConexion).isNotNull()

        viewModel.cerrarAvisoDelDescuento()

        assertThat(viewModel.state.value.descuentoSinConexion).isNull()
    }

    @Test
    fun D1_con_el_descuento_guardandose_atras_no_sale_de_cobrar_y_dice_que_espere() = runTest {
        // hz:518a5782:D1 «A»: la hoja ya se cerró; el MESERO toca «atrás» en la cuenta mientras el descuento sigue en camino.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val enCamino = kotlinx.coroutines.CompletableDeferred<Result<TablesRepository.DiscountOutcome>>()
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } coAnswers { enCamino.await() }
        val viewModel = createViewModel()
        viewModel.applyDiscount("d1")

        assertThat(viewModel.puedeSalir()).isFalse()
        assertThat(viewModel.state.value.notice).isEqualTo(ESPERA_AL_GUARDAR)

        enCamino.complete(Result.success(TablesRepository.DiscountOutcome(queued = false, amount = BigDecimal("20.00"), newOrderTotal = BigDecimal("80.00"))))
        assertThat(viewModel.puedeSalir()).isTrue()
    }

    @Test
    fun D1_si_el_guardado_tarda_mas_del_tope_atras_ya_deja_salir() = runTest {
        // Codex r3 #2: con red mala la petición tarda más de lo prometido; el MESERO no se queda atrapado en «Cobrar».
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val enCamino = kotlinx.coroutines.CompletableDeferred<Result<TablesRepository.DiscountOutcome>>()
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } coAnswers { enCamino.await() }
        val viewModel = createViewModel()
        var ahora = 1_000L
        viewModel.reloj = { ahora }
        viewModel.applyDiscount("d1")

        assertThat(viewModel.puedeSalir()).isFalse()
        ahora += TOPE_DE_ESPERA_AL_GUARDAR_MS - 1
        assertThat(viewModel.puedeSalir()).isFalse()
        ahora += 1
        assertThat(viewModel.puedeSalir()).isTrue()
        enCamino.complete(Result.success(TablesRepository.DiscountOutcome(queued = false, amount = null, newOrderTotal = null)))
    }

    @Test
    fun D1_sin_nada_guardandose_atras_sale_como_siempre() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()

        assertThat(viewModel.puedeSalir()).isTrue()
        assertThat(viewModel.state.value.notice).isNull()
    }

    @Test
    fun applyDiscount_rechazado_marca_errorMessage() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 400, message = "Ese descuento ya está aplicado a la cuenta"))
        val viewModel = createViewModel()

        viewModel.applyDiscount("d1")

        assertThat(viewModel.state.value.errorMessage).contains("ya está aplicado")
    }

    // endregion

    // region — hz:3f9045b4:D3 · cupón tecleado en la mesa

    private fun mesaDeCienParaCupon(provisional: Boolean = false) {
        tableSession.start(
            TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00"), isProvisional = provisional),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
    }

    @Test
    fun applyCoupon_manda_el_codigo_limpio_y_avisa() = runTest {
        mesaDeCienParaCupon()
        coEvery { repository.applyCoupon(venueId, "orden-1", "VERANO20") } returns
            Result.success(TablesRepository.DiscountOutcome(queued = false, amount = BigDecimal("20.00"), newOrderTotal = BigDecimal("80.00")))
        val viewModel = createViewModel()

        viewModel.applyCoupon("  verano20 ")

        coVerify(exactly = 1) { repository.applyCoupon(venueId, "orden-1", "VERANO20") }
        assertThat(viewModel.state.value.notice).isEqualTo("Cupón aplicado")
        assertThat(viewModel.state.value.cambiosEnCamino).isEqualTo(0)
        assertThat(viewModel.isApplyingDiscount.value).isFalse()
    }

    @Test
    fun applyCoupon_sin_red_no_se_manda_y_dice_que_necesita_internet() = runTest {
        mesaDeCienParaCupon()
        val viewModel = createViewModel()
        viewModel.onConnectivityChanged(online = false)

        viewModel.applyCoupon("VERANO20")

        coVerify(exactly = 0) { repository.applyCoupon(any(), any(), any()) }
        assertThat(viewModel.state.value.errorMessage).contains("el cupón necesita internet")
    }

    @Test
    fun applyCoupon_con_una_tarjeta_por_subir_no_se_manda_y_dice_por_que() = runTest {
        mesaDeCienParaCupon()
        coEvery { dineroDeTarjeta.motivo(venueId, "orden-1") } returns "Hay una tarjeta aprobada sin subir"
        val viewModel = createViewModel()

        viewModel.applyCoupon("VERANO20")

        coVerify(exactly = 0) { repository.applyCoupon(any(), any(), any()) }
        assertThat(viewModel.state.value.errorMessage).isEqualTo("Hay una tarjeta aprobada sin subir")
        assertThat(viewModel.state.value.cambiosEnCamino).isEqualTo(0)
    }

    @Test
    fun applyCoupon_con_otro_cambio_en_camino_no_se_manda() = runTest {
        mesaDeCienParaCupon()
        val enCamino = CompletableDeferred<Result<TablesRepository.DiscountOutcome>>()
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } coAnswers { enCamino.await() }
        val viewModel = createViewModel()
        viewModel.applyDiscount("d1")

        viewModel.applyCoupon("VERANO20")

        coVerify(exactly = 0) { repository.applyCoupon(any(), any(), any()) }
        enCamino.complete(Result.success(TablesRepository.DiscountOutcome(queued = false, amount = null, newOrderTotal = null)))
    }

    @Test
    fun applyCoupon_en_una_mesa_abierta_sin_red_no_se_manda() = runTest {
        mesaDeCienParaCupon(provisional = true)
        val viewModel = createViewModel()

        viewModel.applyCoupon("VERANO20")

        coVerify(exactly = 0) { repository.applyCoupon(any(), any(), any()) }
        assertThat(viewModel.state.value.errorMessage).isNotNull()
    }

    @Test
    fun applyCoupon_rechazado_ensena_el_motivo() = runTest {
        mesaDeCienParaCupon()
        coEvery { repository.applyCoupon(venueId, "orden-1", "NOEXISTE") } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 400, message = "Cupón no encontrado"))
        val viewModel = createViewModel()

        viewModel.applyCoupon("NOEXISTE")

        assertThat(viewModel.state.value.errorMessage).isEqualTo("Cupón no encontrado")
        assertThat(viewModel.isApplyingDiscount.value).isFalse()
    }

    // endregion

    // region — removeDiscount: paridad Android 2026-08-06 (paridad-android-tpv.md,
    // Hallazgo #4). SIEMPRE online — a diferencia de applyDiscount arriba,
    // aquí NUNCA hay una rama "queued".

    @Test
    fun removeDiscount_exitoso_avisa_y_recarga_el_cheque() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.success(TablesRepository.DiscountOutcome(queued = false, amount = BigDecimal("10.00"), newOrderTotal = BigDecimal("100.00")))
        val viewModel = createViewModel()

        viewModel.removeDiscount("d1")

        assertThat(viewModel.state.value.notice).isEqualTo("Descuento quitado")
        assertThat(viewModel.state.value.errorMessage).isNull()
        coVerify(exactly = 1) { repository.removeDiscount(venueId, "orden-1", "d1") }
        // "Recarga el cheque" = un segundo getOrder tras el de loadCheck() inicial.
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    @Test
    fun removeDiscount_sin_conexion_muestra_el_mensaje_explicito_NUNCA_generico() = runTest {
        // Regla dura del gap: quitar un descuento NUNCA se encola — un
        // fallo de red debe decir "necesita conexión", no un genérico que
        // sugiera que se guardó para después (no se guardó nada).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.failure(TablesRepository.RemoveDiscountRequiresConnectionException())
        val viewModel = createViewModel()

        viewModel.removeDiscount("d1")

        assertThat(viewModel.state.value.errorMessage).contains("necesita conexión")
        assertThat(viewModel.state.value.notice).isNull()
    }

    @Test
    fun removeDiscount_rechazado_marca_errorMessage() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 400, message = "No se puede quitar un descuento de una orden pagada"))
        val viewModel = createViewModel()

        viewModel.removeDiscount("d1")

        assertThat(viewModel.state.value.errorMessage).contains("orden pagada")
    }

    // endregion

    // region — Fase 3: APPLY_SERVICE_CHARGE

    @Test
    fun loadAvailableServiceCharges_puebla_la_lista_desde_el_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        val charges = listOf(
            AvailableServiceCharge(id = "sc1", name = "Propina automática", type = "PERCENTAGE", value = BigDecimal("15"), taxable = true, autoApplyMinCovers = 6),
        )
        coEvery { repository.getAvailableServiceCharges(venueId) } returns Result.success(charges)

        viewModel.loadAvailableServiceCharges()

        assertThat(viewModel.availableServiceCharges.value).isEqualTo(charges)
        assertThat(viewModel.isLoadingServiceCharges.value).isFalse()
        assertThat(viewModel.serviceChargesLoadError.value).isNull()
    }

    // D2: la hoja de cargos decía «Este venue no tiene cargos por servicio configurados» sin red.
    @Test
    fun loadAvailableServiceCharges_sin_red_dice_sin_conexion_y_no_que_no_hay_cargos() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        coEvery { repository.getAvailableServiceCharges(venueId) } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 503, message = "Service Unavailable"))

        viewModel.loadAvailableServiceCharges()

        assertThat(viewModel.serviceChargesLoadError.value).startsWith("Sin conexión")
        assertThat(viewModel.availableServiceCharges.value).isEmpty()
    }

    @Test
    fun una_carga_vieja_de_cargos_que_falla_tarde_no_pisa_a_la_vigente() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        val vieja = CompletableDeferred<Result<List<AvailableServiceCharge>>>()
        val vigente = CompletableDeferred<Result<List<AvailableServiceCharge>>>()
        val respuestas = ArrayDeque(listOf(vieja, vigente))
        coEvery { repository.getAvailableServiceCharges(venueId) } coAnswers { respuestas.removeFirst().await() }

        viewModel.loadAvailableServiceCharges()
        viewModel.loadAvailableServiceCharges()
        vigente.complete(Result.success(emptyList()))
        vieja.complete(Result.failure(java.io.IOException("timeout")))

        assertThat(viewModel.serviceChargesLoadError.value).isNull()
        assertThat(viewModel.isLoadingServiceCharges.value).isFalse()
    }

    @Test
    fun applyServiceCharge_encolado_sin_red_se_ve_como_pendiente_NUNCA_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.applyServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.success(TablesRepository.ServiceChargeOutcome(queued = true, total = null, serviceChargeAmount = null))
        val viewModel = createViewModel()

        viewModel.applyServiceCharge("sc1")

        assertThat(viewModel.state.value.notice).contains("Sin conexión")
        assertThat(viewModel.state.value.errorMessage).isNull()
        coVerify(exactly = 1) { repository.applyServiceCharge(venueId, "orden-1", "sc1") }
    }

    @Test
    fun applyServiceCharge_exitoso_online_recarga_la_cuenta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.applyServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.success(TablesRepository.ServiceChargeOutcome(queued = false, total = BigDecimal("115.00"), serviceChargeAmount = BigDecimal("15.00")))
        val viewModel = createViewModel()

        viewModel.applyServiceCharge("sc1")

        assertThat(viewModel.state.value.notice).isEqualTo("Cargo por servicio aplicado")
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") } // carga inicial + recarga tras aplicar
    }

    @Test
    fun applyServiceCharge_rechazado_por_duplicado_marca_errorMessage() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        coEvery { repository.applyServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 400, message = "Ese cobro ya está aplicado a la cuenta"))
        val viewModel = createViewModel()

        viewModel.applyServiceCharge("sc1")

        assertThat(viewModel.state.value.errorMessage).contains("ya está aplicado")
    }

    // endregion

    // region — removeServiceCharge: paridad Android 2026-08-06 (paridad-android-tpv.md,
    // Hallazgo #4, último hueco cerrado por avoqado-server commit a0470a74).
    // SIEMPRE online — a diferencia de applyServiceCharge arriba, aquí NUNCA
    // hay una rama "queued".

    @Test
    fun removeServiceCharge_exitoso_avisa_y_recarga_el_cheque() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("115.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00")))
        coEvery { repository.removeServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.success(TablesRepository.ServiceChargeOutcome(queued = false, total = BigDecimal("100.00"), serviceChargeAmount = BigDecimal.ZERO))
        val viewModel = createViewModel()

        viewModel.removeServiceCharge("sc1")

        assertThat(viewModel.state.value.notice).isEqualTo("Cargo por servicio quitado")
        assertThat(viewModel.state.value.errorMessage).isNull()
        coVerify(exactly = 1) { repository.removeServiceCharge(venueId, "orden-1", "sc1") }
        // "Recarga el cheque" = un segundo getOrder tras el de loadCheck() inicial —
        // así es como los totales/restante en pantalla reflejan el cargo quitado.
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    @Test
    fun removeServiceCharge_sin_conexion_muestra_el_mensaje_explicito_NUNCA_generico() = runTest {
        // Regla dura del gap: quitar un cargo por servicio NUNCA se encola —
        // un fallo de red debe decir "necesita conexión", no un genérico que
        // sugiera que se guardó para después (no se guardó nada).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("115.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00")))
        coEvery { repository.removeServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.failure(TablesRepository.RemoveServiceChargeRequiresConnectionException())
        val viewModel = createViewModel()

        viewModel.removeServiceCharge("sc1")

        assertThat(viewModel.state.value.errorMessage).contains("necesita conexión")
        assertThat(viewModel.state.value.notice).isNull()
    }

    @Test
    fun removeServiceCharge_rechazado_marca_errorMessage() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("115.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00")))
        coEvery { repository.removeServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 400, message = "No se puede modificar una orden ya pagada"))
        val viewModel = createViewModel()

        viewModel.removeServiceCharge("sc1")

        assertThat(viewModel.state.value.errorMessage).contains("orden ya pagada")
    }

    // endregion

    // region — hz:9a3fa1e1:D4 (22-dic): la propina tecleada es la que se cobra, con centavos

    private fun mesaDe(total: String) = createViewModel().also {
        assertThat(it.state.value.remaining).isEqualTo(BigDecimal(total))
    }

    private fun conMesaDe(total: String) {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal(total)))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal(total), amountLeft = BigDecimal(total)))
    }

    /**
     * Teclea como la terminal: cada tecla manda al campo lo que el campo YA enseñaba más la tecla. Antes el campo pintaba el número ya
     * convertido, el punto se perdía («12.» → «12») y $12.50 terminaba en $1,250.
     */
    private fun TableCheckoutViewModel.teclearPropina(teclas: String) = teclas.forEach { setTip(state.value.tipInput + it) }

    @Test
    fun D4_la_propina_con_centavos_se_queda_como_se_teclea() = runTest {
        conMesaDe("71.50")
        listOf("12.50" to "12.50", "0.50" to "0.50", "15.5" to "15.5", "10" to "10", ".5" to "0.5", "12." to "12").forEach { (teclas, propina) ->
            val viewModel = mesaDe("71.50")
            viewModel.teclearPropina(teclas)

            assertThat(viewModel.state.value.tipInput).isEqualTo(teclas)
            assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal(propina))
            assertThat(viewModel.buildPaymentPayload(BigDecimal("71.50")).tipAmount).isEqualTo(BigDecimal(propina))
        }
    }

    @Test
    fun D4_una_propina_mal_escrita_no_se_cobra_en_silencio() = runTest {
        conMesaDe("71.50")
        val viewModel = mesaDe("71.50")
        listOf("12.505", "12,50", "-5", "abc").forEach { mal ->
            viewModel.setTip(mal)

            // Se ve lo que se escribió, se marca y ni «Efectivo» ni «Tarjeta» salen: antes se cobraba sin propina y sin avisar.
            assertThat(viewModel.state.value.tipInput).isEqualTo(mal)
            assertThat(viewModel.state.value.propinaMalEscrita).isTrue()
            assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal.ZERO)
        }
        viewModel.setTip("12.50")
        assertThat(viewModel.state.value.propinaMalEscrita).isFalse()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("71.50"))
    }

    @Test
    fun D4_la_propina_que_vuelve_de_la_tarjeta_se_ve_como_se_escribio() = runTest {
        conMesaDe("71.50")
        val viewModel = mesaDe("71.50")
        viewModel.teclearPropina("12.50")

        viewModel.prepararCobroConTarjeta(BigDecimal("71.50"))
        viewModel.cobroConTarjetaEntregado()
        assertThat(viewModel.state.value.tipInput).isEmpty()

        viewModel.cobroConTarjetaNoSeIntento()
        assertThat(viewModel.state.value.tipInput).isEqualTo("12.50")
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("12.50"))
    }

    // endregion

    // region — D9 (12-nov): la propina que escribe el mesero viaja con el cobro con TARJETA, y se cobra UNA vez

    @Test
    fun d9_la_propina_escrita_viaja_en_la_solicitud_de_TARJETA() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("845.50")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("845.50"), amountLeft = BigDecimal("845.50")))
        val viewModel = createViewModel()
        viewModel.setTip("50.00")

        val payload = viewModel.buildPaymentPayload(BigDecimal("845.50"))

        assertThat(payload.amount).isEqualTo(BigDecimal("845.50"))
        assertThat(payload.tipAmount).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun d9_entregar_el_cobro_a_TARJETA_lleva_la_propina_y_al_abrirse_Cobrar_vacia_la_casilla() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("845.50")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("845.50"), amountLeft = BigDecimal("845.50")))
        val viewModel = createViewModel()
        viewModel.setTip("50.00")

        val payload = viewModel.prepararCobroConTarjeta(BigDecimal("400.00"))!!
        assertThat(payload.tipAmount).isEqualTo(BigDecimal("50.00"))
        assertThat(viewModel.state.value.isHandingOffToCard).isTrue()

        viewModel.cobroConTarjetaEntregado()

        // 🔴 Una propina, un cobro: si la pantalla vieja vuelve a cobrar (otra parte de la cuenta), no la repite.
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal.ZERO)
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        // Encargo 49276c: antes de otro cobro, la pantalla vieja relee la cuenta al volver al frente.
        viewModel.alVolverAlFrente()
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("445.50"))!!.tipAmount).isEqualTo(BigDecimal.ZERO)
    }

    @Test
    fun d9_si_Cobrar_no_se_abre_la_propina_se_queda_escrita() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("845.50")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("845.50"), amountLeft = BigDecimal("845.50")))
        val viewModel = createViewModel()
        viewModel.setTip("50.00")

        viewModel.prepararCobroConTarjeta(BigDecimal("845.50"))
        viewModel.cobroConTarjetaNoSalio()

        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("50.00"))
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        // El segundo intento la vuelve a llevar.
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("845.50"))!!.tipAmount).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun d9_con_efectivo_esperando_respuesta_TARJETA_no_arranca_y_la_propina_no_sale_dos_veces() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("1000.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("1000.00"), amountLeft = BigDecimal("1000.00")))
        val respuesta = kotlinx.coroutines.CompletableDeferred<Result<TablesRepository.PayCashOutcome>>()
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } coAnswers { respuesta.await() }
        val viewModel = createViewModel()
        viewModel.setTip("20.00")

        viewModel.payCash(BigDecimal("100.00"))
        assertThat(viewModel.state.value.isProcessingCash).isTrue()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("100.00"))).isNull()

        respuesta.complete(Result.success(TablesRepository.PayCashOutcome(paymentId = "p", orderNumber = null, queued = false)))
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal.ZERO)
    }

    @Test
    fun d9_con_TARJETA_abriendose_el_efectivo_no_cobra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("1000.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("1000.00"), amountLeft = BigDecimal("1000.00")))
        val viewModel = createViewModel()
        viewModel.setTip("20.00")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("100.00"))).isNotNull()
        viewModel.payCash(BigDecimal("100.00"))
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("100.00"))).isNull()

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun d9_sin_propina_escrita_la_solicitud_de_TARJETA_lleva_cero() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()

        val payload = viewModel.prepararCobroConTarjeta(BigDecimal("150.00"))!!

        assertThat(payload.tipAmount).isEqualTo(BigDecimal.ZERO)
        assertThat(payload.propinaEnCentavos).isNull()
    }

    @Test
    fun d9_la_propina_viaja_en_centavos_redondeada_a_dos_decimales() {
        fun centavos(propina: String) =
            CardChargeRequest(orderId = "o", orderNumber = null, amount = BigDecimal("100.00"), tipAmount = BigDecimal(propina)).propinaEnCentavos

        assertThat(centavos("50")).isEqualTo(5_000L)
        assertThat(centavos("50.00")).isEqualTo(5_000L)
        assertThat(centavos("12.345")).isEqualTo(1_235L)
        assertThat(centavos("0.004")).isNull()
        assertThat(centavos("0")).isNull()
        assertThat(centavos("-5")).isNull()
    }

    @Test
    fun d9_un_cobro_en_EFECTIVO_exitoso_vacia_la_casilla_y_la_siguiente_parte_no_repite_la_propina() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        // D49: el SERVIDOR simulado descuenta lo cobrado, como el real (la terminal relee la cuenta antes de cada efectivo).
        var cobrado = BigDecimal.ZERO
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("200.00"), amountLeft = BigDecimal("200.00") - cobrado))
        }
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } coAnswers {
            cobrado += arg<BigDecimal>(3)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p", orderNumber = null, queued = false))
        }

        viewModel.payCash(BigDecimal("100.00"))
        assertThat(viewModel.state.value.cashReceipt!!.tipAmount).isEqualTo(BigDecimal("20.00"))
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal.ZERO)

        viewModel.payCash(BigDecimal("50.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), BigDecimal("20.00"), any()) }
        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), BigDecimal.ZERO, any()) }
    }

    @Test
    fun d9_un_cobro_en_EFECTIVO_rechazado_conserva_la_propina_para_reintentar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("150.00")))
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), BigDecimal("20.00"), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("El cobro fue rechazado", "INVALID_PAYLOAD"))

        viewModel.payCash(BigDecimal("150.00"))

        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
    }

    // endregion

    // region — D9 · encargo 49276c: tras entregar una TARJETA, la «Cobrar mesa» vieja no cobra con el saldo de antes

    private fun cuenta(porPagar: String) =
        Result.success(OrderDetail(id = "orden-1", total = BigDecimal("200.00"), amountLeft = BigDecimal(porPagar)))

    private fun cobroEnEfectivoOk() {
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p", orderNumber = null, queued = false))
        // Saldar la cuenta libera la mesa (onPaymentCompleted → releaseTable → clearTable) — Codex r2 #2.
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
    }

    @Test
    fun p1_tras_entregar_TARJETA_el_efectivo_espera_a_releer_la_cuenta_y_cobra_lo_que_de_verdad_queda() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()

        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("50")
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        // La tarjeta pagó $50 en «Cobrar»; el mesero regresa con el «atrás» del sistema desde «Aprobado».
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("150.00")
        viewModel.selectSplitType(CheckoutSplitType.FULLPAYMENT)

        // Antes de releer: la pantalla todavía cree que se deben $200 y NO deja cobrar.
        assertThat(viewModel.state.value.saldoPorConfirmar).isTrue()
        viewModel.payCash(viewModel.chargeableAmount())
        assertThat(viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())).isNull()
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }

        viewModel.alVolverAlFrente()

        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        assertThat(viewModel.state.value.avisoDeSaldoPorConfirmar).isNull()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("150.00"))
        viewModel.payCash(viewModel.chargeableAmount())
        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) }
        coVerify(exactly = 0) { repository.payCash(venueId, "orden-1", false, BigDecimal("200.00"), any(), any()) }
    }

    @Test
    fun p1_si_no_se_puede_releer_tras_la_TARJETA_los_botones_siguen_esperando_y_lo_dice() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        viewModel.prepararCobroConTarjeta(BigDecimal("200.00"))!!
        viewModel.cobroConTarjetaEntregado()

        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(IOException("sin red"))
        viewModel.alVolverAlFrente()

        val estado = viewModel.state.value
        assertThat(estado.saldoPorConfirmar).isTrue()
        assertThat(estado.revisandoSaldo).isFalse()
        assertThat(estado.avisoDeSaldoPorConfirmar).contains("No se pudo confirmar cuánto queda")
        viewModel.payCash(BigDecimal("200.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }

        // «Reintentar» con la red de vuelta: la tarjeta saldó todo, ya no queda nada que cobrar.
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("0.00")
        viewModel.loadCheck()
        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal.ZERO)
    }

    /**
     * Con la cuenta ya leída sale otra lectura (p. ej. la relectura por un cambio de la cola) que se queda en vuelo. Desde la dirección B
     * (hz:80ad6cb1:D2) «Tarjeta» espera su turno detrás de ella y relee: la lectura vieja ya no puede llegar DESPUÉS de entregar la
     * tarjeta. Lo que sí sigue: tras entregarla, el saldo queda por confirmar hasta que la pantalla relea al volver.
     */
    @Test
    fun p1_la_tarjeta_espera_la_lectura_que_ya_iba_y_el_saldo_queda_por_confirmar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        val lecturaVieja = kotlinx.coroutines.CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturaVieja.await() }
        viewModel.loadCheck()

        val toque = async { viewModel.prepararCobroConTarjeta(BigDecimal("50.00")) }
        testScheduler.runCurrent()
        assertThat(toque.isCompleted).isFalse() // espera la lectura que ya iba
        lecturaVieja.complete(cuenta("200.00"))
        assertThat(toque.await()).isNotNull()
        viewModel.cobroConTarjetaEntregado()

        assertThat(viewModel.state.value.saldoPorConfirmar).isTrue()
        viewModel.payCash(BigDecimal("200.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }

        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("150.00")
        viewModel.alVolverAlFrente()
        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("150.00"))
    }

    @Test
    fun p1_una_lectura_que_empieza_con_Cobrar_abierto_no_confirma_el_saldo() = runTest {
        // Codex r2: «Quitar descuento» (o un cargo) relee la cuenta; si esa lectura empieza DESPUÉS de entregar la
        // tarjeta pero ANTES de que cobre, trae el saldo de antes del abono. No debe apagar el bloqueo.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()

        viewModel.prepararCobroConTarjeta(BigDecimal("50.00"))!!
        viewModel.cobroConTarjetaEntregado()
        viewModel.loadCheck() // con «Cobrar» abierto: la tarjeta aún no cobra, el servidor dice $200

        assertThat(viewModel.state.value.saldoPorConfirmar).isTrue()
        assertThat(viewModel.state.value.revisandoSaldo).isFalse()
        viewModel.payCash(BigDecimal("200.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }

        // La tarjeta cobró $50; al volver la pantalla relee y ahora sí confirma.
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("150.00")
        viewModel.alVolverAlFrente()
        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("150.00"))
    }

    @Test
    fun p1_una_lectura_de_cuando_Cobrar_estaba_abierto_que_llega_tarde_no_pisa_el_saldo_confirmado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        viewModel.prepararCobroConTarjeta(BigDecimal("50.00"))!!
        viewModel.cobroConTarjetaEntregado()

        // Con «Cobrar» abierto sale una lectura (p. ej. tras «Quitar descuento») que se queda en vuelo con $200.
        val lecturaDeEnMedio = kotlinx.coroutines.CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturaDeEnMedio.await() }
        viewModel.loadCheck()

        // La tarjeta cobra $50; la pantalla vuelve y su lectura espera turno detrás de la de en medio (D86: una sola fila).
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("150.00")
        viewModel.alVolverAlFrente()
        // Mientras espera, los dos botones siguen esperando y el aviso dice «Revisando…» (no «No se pudo confirmar»).
        assertThat(viewModel.state.value.saldoPorConfirmar).isTrue()
        assertThat(viewModel.state.value.revisandoSaldo).isTrue()
        assertThat(viewModel.state.value.avisoDeSaldoPorConfirmar).startsWith("Revisando")

        lecturaDeEnMedio.complete(cuenta("200.00")) // llega tarde: se tira, y luego la de la pantalla confirma $150

        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("150.00"))
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("150.00"))
    }

    // Codex r1 de la unión (16-nov): la PAX enseña «Aprobado» ANTES de registrar el cobro en el SERVIDOR. Si el cajero vuelve
    // con «atrás» mientras registra, la cuenta que lee el SERVIDOR todavía no descuenta la tarjeta.
    @Test
    fun d9_tarjeta_aprobada_que_todavia_se_registra_no_deja_cobrar_el_saldo_de_antes() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        viewModel.prepararCobroConTarjeta(BigDecimal("50.00"))!!
        viewModel.cobroConTarjetaEntregado()

        // «Aprobado» y «atrás» mientras el registro de la tarjeta sigue en camino: el SERVIDOR todavía dice $200.
        coEvery { dineroDeTarjeta.motivo(venueId, "orden-1") } returns TARJETA_REGISTRANDOSE
        viewModel.alVolverAlFrente()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(TARJETA_REGISTRANDOSE)
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        viewModel.payCash(BigDecimal("200.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }

        // La tarjeta ya se registró: la relectura sola trae lo que de verdad falta y se cobra eso.
        coEvery { dineroDeTarjeta.motivo(venueId, "orden-1") } returns null
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("150.00")
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("150.00"))
        viewModel.payCash(BigDecimal("150.00"))
        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("150.00"), any(), any()) }
    }

    @Test
    fun d9_si_no_se_puede_revisar_la_tarjeta_de_la_cuenta_no_se_cobra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        coEvery { dineroDeTarjeta.motivo(venueId, "orden-1") } throws IllegalStateException("libreta ilegible")
        cobroEnEfectivoOk()
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(SALDO_NO_RECUPERADO)
        viewModel.payCash(BigDecimal("200.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun volver_al_frente_sin_haber_entregado_TARJETA_no_relee() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("200.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuenta("200.00")
        val viewModel = createViewModel()

        viewModel.alVolverAlFrente()

        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
    }

    // endregion

    // region — D86: «Cobrar» sin red nunca cobra con un número que no es el de la cuenta

    private fun filaD86(id: String, tipo: String, payload: String, estado: String = SyncIntentEntity.STATUS_PENDING, result: String? = null) =
        SyncIntentEntity(id = id, venueId = venueId, seq = id.hashCode().toLong(), type = tipo, payloadJson = payload, status = estado, resultJson = result)

    @Test
    fun D90_sin_cuenta_leida_tocar_tarjeta_no_entrega_un_cobro() = runTest {
        // D90: se revalida al tocar, no sólo al pintar el botón.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("118.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(BackendHttpException(500, "falla"))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("118.00"))).isNull()
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D90_con_un_cobro_propio_sin_subir_y_la_lectura_fallida_la_tarjeta_dice_por_que() = runTest {
        // D90 (PAX, 16-nov, caso 6 del D86): $20 en efectivo propio sin subir y la lectura de la cuenta falla. La tarjeta salía
        // habilitada con $58 y el aviso de cobro sin sincronizar nunca salía.
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 2)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("c1", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":2000,"tipCents":0}"""),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(BackendHttpException(500, "falla"))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.check).isNull()
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** hz:9a3fa1e1:D4 (N86 con el SERVIDOR colgado, 23-dic): la lectura tarda ~1 min en vencer; mientras, nadie le vuelve a cobrar al cliente. */
    @Test
    fun D4_sin_conexion_el_cobro_propio_sin_subir_se_dice_antes_de_que_venza_la_lectura() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 2)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("c1", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":2000,"tipCents":0}"""),
        )
        coEvery { tableSyncCoordinator.replay(any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        letrero.updateState(hasInternet = true, hasServer = false)
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.isLoading).isTrue()
        assertThat(sinNadaQueCobrar(viewModel.state.value)?.aviso).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D86_mesa_del_servidor_sin_cuenta_y_sin_red_no_cobra_con_el_total_del_plano() = runTest {
        // «Ver cuenta» arranca la sesión con el TOTAL del plano (no el saldo): sin red, eso no se cobra.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("150.00")))
        every { networkMonitor.isConnected() } returns false
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(IOException("sin red"))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(SIN_CUENTA_SIN_RED)
        viewModel.payCash(BigDecimal("150.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.errorMessage).isEqualTo(SIN_CUENTA_SIN_RED)
    }

    @Test
    fun D86_mesa_abierta_sin_red_aqui_cobra_sus_rondas_menos_su_efectivo() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}"""),
            filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[],"valorLocal":65.00}"""),
            filaD86("c1", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":2000,"tipCents":0}"""),
        )
        coEvery { repository.payCash(venueId, "local-1", true, BigDecimal("45.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        coEvery { repository.clearTable(any(), any(), any(), any()) } returns Result.success(Unit)
        val viewModel = createViewModel(saldo)

        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("45.00"))
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        assertThat(viewModel.state.value.avisoSinRed).isEqualTo(COBRO_CON_LO_DE_ESTA_TERMINAL)
        viewModel.payCash(BigDecimal("45.00"))

        // La provisional no manda saldo esperado (como ANDROID) y libera nombrando su cuenta local (D79).
        coVerify(exactly = 1) { repository.payCash(venueId, "local-1", true, BigDecimal("45.00"), any(), null) }
        coVerify(exactly = 1) { repository.clearTable(venueId, "mesa-1", "local-1", true) }
    }

    @Test
    fun D86_mesa_abierta_sin_red_sin_saldo_seguro_queda_en_gris() = runTest {
        // La app se reinició: la ronda sigue en la cola pero su valor (en memoria) ya no.
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}"""),
            filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[]}"""),
        )
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(SALDO_NO_RECUPERADO)
        assertThat(viewModel.state.value.remaining.signum()).isEqualTo(0)
    }

    @Test
    fun D86_el_efectivo_de_una_cuenta_del_servidor_lleva_el_saldo_esperado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("120.00")))
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("50.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), SaldoVisto(BigDecimal("120.00"), version = 1)) }
    }

    @Test
    fun D86_un_cobro_propio_sin_subir_bloquea_efectivo_y_tarjeta_tras_leer_la_cuenta() = runTest {
        // Se abrió sin red, se cobró una parte sin red, la apertura ya subió pero el cobro todavía no: el SERVIDOR no lo cuenta.
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 2)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("c1", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":4000,"tipCents":0}"""),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
    }

    @Test
    fun D86_la_apertura_confirmada_por_otro_camino_promueve_y_lee_la_cuenta_del_servidor() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        coEvery { syncOutbox.aperturasConfirmadasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86(
                "abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}""",
                estado = SyncIntentEntity.STATUS_ACKED, result = """{"localOrderId":"local-1","orderId":"orden-1","orderNumber":"ORD-1","version":3}""",
            ),
        )
        every { tableSyncCoordinator.onAck(SyncIntentTypes.OPEN_TABLE, "local-1", "orden-1", "ORD-1", 3) } answers {
            tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 3)
        }
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("80.00"), amountLeft = BigDecimal("80.00")))
        val viewModel = createViewModel()

        assertThat(tableSession.current()?.isProvisional).isFalse()
        assertThat(viewModel.state.value.isProvisional).isFalse()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("80.00"))
        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }
    }

    // endregion

    // region — D86 · Codex r1: lo propio sin subir contra lo que sabe el SERVIDOR

    private fun aperturaConfirmadaD86() = filaD86(
        "abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}""",
        estado = SyncIntentEntity.STATUS_ACKED, result = """{"localOrderId":"local-1","orderId":"orden-1","orderNumber":"ORD-1","version":3}""",
    )

    @Test
    fun D86_r1_2_tras_volver_por_ver_cuenta_el_cobro_propio_sin_subir_se_encuentra_por_la_cola() = runTest {
        // La sesión de «Ver cuenta» ya no recuerda el id local: la cola sí (su apertura confirmada).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { syncOutbox.aperturasConfirmadasConResultado(venueId, "orden-1") } returns listOf(aperturaConfirmadaD86())
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("c1", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":4000,"tipCents":0}"""),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.payCash(BigDecimal("100.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun D86_r1_3_si_lo_propio_estaba_pendiente_ANTES_de_leer_la_lectura_no_sirve_para_cobrar() = runTest {
        // Pendiente antes del GET y ya subido después: la lectura pudo ser de antes de que subiera.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returnsMany listOf(
            listOf(filaD86("c1", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-1","amountCents":4000,"tipCents":0}""")),
            emptyList(),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
    }

    @Test
    fun D86_r1_4_cuando_lo_propio_sube_la_cuenta_se_desbloquea_sola() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns
            listOf(filaD86("c1", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-1","amountCents":4000,"tipCents":0}"""))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("60.00")))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)

        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns emptyList()
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("60.00"))
    }

    @Test
    fun D86_r1_1_la_promocion_durante_un_abono_no_lo_da_por_saldado() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}"""),
            filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[],"valorLocal":100.00}"""),
        )
        every { tableSyncCoordinator.onAck(any(), any(), any(), any(), any()) } returns Unit
        // Mientras el abono de $40 espera, otro camino confirma la apertura.
        // «Monto personalizado» da `40` (escala 0): se compara por valor, no por escala.
        coEvery { repository.payCash(venueId, "local-1", true, match { it.compareTo(BigDecimal("40")) == 0 }, any(), any()) } coAnswers {
            tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 3)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = "ORD-1", queued = false))
        }
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("60.00")))
        val viewModel = createViewModel(saldo)
        assertWithMessage("saldo sin red antes del abono").that(viewModel.state.value.remaining).isEqualTo(BigDecimal("100.00"))

        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("40")
        viewModel.payCash(viewModel.chargeableAmount())

        coVerify(exactly = 1) { repository.payCash(venueId, "local-1", true, match { it.compareTo(BigDecimal("40")) == 0 }, any(), any()) }
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
        assertWithMessage("el abono parcial no libera la mesa").that(viewModel.state.value.tableReleased).isFalse()
        assertWithMessage("tras el abono manda la cuenta del SERVIDOR").that(viewModel.state.value.isProvisional).isFalse()
        // Al terminar el abono se lee la cuenta del SERVIDOR: lo que falta es lo que él dice.
        assertWithMessage("lo que falta es lo del SERVIDOR").that(viewModel.state.value.remaining).isEqualTo(BigDecimal("60.00"))
    }

    // endregion

    // region — D86 · Codex r2: el saldo se valida al cobrar y una lectura vieja no lo pisa

    @Test
    fun D86_r2_1_una_lectura_que_salio_antes_de_un_cobro_no_vuelve_a_ofrecer_lo_cobrado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val lenta = kotlinx.coroutines.CompletableDeferred<Unit>()
        var cobrado = BigDecimal.ZERO
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            when (lecturas) {
                1 -> Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
                2 -> { lenta.await(); Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00"))) }
                // D49: el SERVIDOR simulado sólo descuenta el cobro DESPUÉS de recibirlo (la relectura antes de cobrar ve $100).
                else -> Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00") - cobrado))
            }
        }
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } coAnswers {
            cobrado += arg<BigDecimal>(3)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = null, queued = false))
        }
        val viewModel = createViewModel()

        viewModel.loadCheck() // sale con el saldo de antes del cobro y tarda
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("40")
        viewModel.payCash(viewModel.chargeableAmount())
        // hz:d9cc7052:D2 (Codex r5): el cobro cancela la lectura en curso, no la espera (D49), y se vuelve a leer al terminar.
        coVerify(exactly = 1) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("60.00"))

        lenta.complete(Unit) // llega la lectura vieja ($100): no vuelve a ofrecer lo cobrado

        coVerify(exactly = 1) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("60.00"))
    }

    @Test
    fun D86_r2_2_una_apertura_rechazada_despues_de_pintar_el_saldo_no_deja_cobrar() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        val ronda = filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[],"valorLocal":100.00}""")
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns
            listOf(filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}"""), ronda)
        val viewModel = createViewModel(saldo)
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("100.00"))

        // El SERVIDOR rechaza la apertura (p. ej. la mesa estaba reservada) y la red se vuelve a ir.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}""", estado = SyncIntentEntity.STATUS_REJECTED),
            ronda,
        )
        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.errorMessage).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        assertThat(viewModel.state.value.isProcessingCash).isFalse()
    }

    @Test
    fun D86_r2_3_una_lectura_fallida_no_detiene_el_desbloqueo() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns
            listOf(filaD86("c1", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-1","amountCents":4000,"tipCents":0}"""))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("60.00")))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)

        // El cobro sube, pero la siguiente lectura falla una vez.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns emptyList()
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 500, message = "error")),
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("60.00"))),
        )
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
    }

    // endregion

    // region — D86 · Codex r3: la primera lectura que tarda sí se aplica

    @Test
    fun D86_r3_la_primera_lectura_que_tarda_se_aplica_y_una_mas_vieja_no_pisa_a_la_nueva() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val primera = kotlinx.coroutines.CompletableDeferred<Unit>()
        val segunda = kotlinx.coroutines.CompletableDeferred<Unit>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            if (lecturas == 1) {
                primera.await(); Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")))
            } else {
                segunda.await(); Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), amountLeft = BigDecimal("70.00")))
            }
        }
        val viewModel = createViewModel() // el constructor termina con la primera lectura todavía en camino

        primera.complete(Unit)
        assertThat(viewModel.state.value.check).isNotNull()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("100.00"))

        viewModel.loadCheck() // la nueva
        segunda.complete(Unit)
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("70.00"))
    }

    // endregion

    @Test
    fun D86_r5_1_una_lectura_que_nace_durante_un_cobro_espera_su_turno_y_ve_el_cobro() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        var cobrado = BigDecimal.ZERO
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            lecturas++
            // D49: el SERVIDOR simulado descuenta el cobro sólo cuando lo recibe (la relectura antes de cobrar ve $110).
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("110.00"), amountLeft = BigDecimal("110.00") - cobrado))
        }
        val cobro = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } coAnswers {
            cobro.await()
            cobrado += arg<BigDecimal>(3)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = null, queued = false))
        }
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("40")
        viewModel.payCash(viewModel.chargeableAmount()) // espera al procesador

        viewModel.loadCheck() // p. ej. la relectura tras quitar un descuento: nace durante el cobro
        assertThat(lecturas).isEqualTo(2) // la carga y la relectura antes de cobrar (D49); la nueva espera su turno en la fila
        cobro.complete(Unit)

        assertThat(lecturas).isEqualTo(3)
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("70.00"))
    }

    @Test
    fun D86_r7_H3_un_rechazo_de_la_apertura_vuelve_gris_el_efectivo_sin_tocar_nada() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        val ronda = filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[],"valorLocal":100.00}""")
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns
            listOf(filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}"""), ronda)
        val viewModel = createViewModel(saldo)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}""", estado = SyncIntentEntity.STATUS_REJECTED),
            ronda,
        )
        cambiosDeLaCola.value = 1
        testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    // region — D92: un cambio de dinero desde «Cobrar» sin confirmar nunca deja cobrar con la cuenta de antes

    private fun cuentaD92(restante: String) = Result.success(
        OrderDetail(id = "orden-1", total = BigDecimal(restante), amountLeft = BigDecimal(restante)),
    )

    @Test
    fun D92_quitar_descuento_sin_respuesta_y_sin_red_no_cobra_con_la_cuenta_de_antes() = runTest {
        // El DELETE llegó al SERVIDOR (ya debe $100) pero la respuesta se perdió y la red se cayó: la cuenta en pantalla
        // ($90, con el descuento) ya no es la de verdad. Ni efectivo ni tarjeta hasta leerla otra vez.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("90.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD92("90.00"), Result.failure(IOException("sin red")))
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.failure(TablesRepository.RemoveDiscountRequiresConnectionException())
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        viewModel.removeDiscount("d1")
        viewModel.onConnectivityChanged(false)

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        viewModel.payCash(BigDecimal("90.00"))
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun D92_una_lectura_nueva_libera_el_cobro_con_la_cuenta_de_verdad() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("90.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD92("90.00"), cuentaD92("100.00"))
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.failure(TablesRepository.RemoveDiscountRequiresConnectionException())
        val viewModel = createViewModel()
        viewModel.removeDiscount("d1")
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)

        viewModel.reintentar()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun D92_quitar_descuento_con_exito_y_la_relectura_falla_no_cobra_con_la_cuenta_de_antes() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("90.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD92("90.00"), Result.failure(IOException("sin red")))
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.success(TablesRepository.DiscountOutcome(queued = false, amount = BigDecimal("10.00"), newOrderTotal = BigDecimal("100.00")))
        val viewModel = createViewModel()

        viewModel.removeDiscount("d1")

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
    }

    /** N86 con internet lento, 23-dic: ~3 s de «Falta confirmar el último cambio…» con «Reintentar» cuando la terminal ya la estaba leyendo. */
    @Test
    fun D4_mientras_la_cuenta_se_vuelve_a_leer_el_pie_dice_eso_y_no_que_falta_confirmar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        val lecturas = List(3) { CompletableDeferred<Result<OrderDetail>>() }
        var van = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas[van++].await() }
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } returns
            Result.success(TablesRepository.DiscountOutcome(queued = false, amount = BigDecimal("10.00"), newOrderTotal = BigDecimal("90.00")))
        lecturas[0].complete(cuentaD92("100.00"))
        val viewModel = createViewModel()
        fun elPieDice(aviso: String?, conRuedita: Boolean) {
            val pie = avisosDelPie(viewModel.state.value, cardSupportsThisSplit = true)
            assertThat(pie.aviso).isEqualTo(aviso)
            assertThat(pie.enCamino).isEqualTo(conRuedita)
            assertThat(pie.razonDeLaTarjeta).isNull() // la misma frase no sale dos veces
            assertThat(viewModel.state.value.cardPaymentEnabled).isEqualTo(aviso == null)
        }

        viewModel.applyDiscount("d1")
        elPieDice(CUENTA_SE_ACTUALIZA, conRuedita = true)

        lecturas[1].complete(Result.failure(IOException("sin red")))
        elPieDice(CUENTA_POR_CONFIRMAR, conRuedita = false)

        viewModel.reintentar()
        elPieDice(CUENTA_SE_ACTUALIZA, conRuedita = true)

        lecturas[2].complete(cuentaD92("90.00"))
        elPieDice(null, conRuedita = false)
    }

    @Test
    fun D92_la_lectura_que_ya_viajaba_antes_del_cambio_no_lo_libera() = runTest {
        // Una lectura salió ANTES de quitar el descuento y regresa DESPUÉS con la cuenta vieja: no cuenta como confirmación.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("90.00")))
        val vieja = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> cuentaD92("90.00")
                2 -> vieja.await()
                else -> Result.failure(IOException("sin red"))
            }
        }
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.failure(TablesRepository.RemoveDiscountRequiresConnectionException())
        val viewModel = createViewModel()
        viewModel.loadCheck() // la lectura 2 queda viajando

        viewModel.removeDiscount("d1")
        vieja.complete(cuentaD92("90.00"))

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
        // Y se vuelve a leer sola (sin red, sigue en gris).
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(lecturas).isEqualTo(3)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
    }

    @Test
    fun D92_quitar_cargo_por_servicio_sin_respuesta_no_cobra_con_la_cuenta_de_antes() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("110.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD92("110.00"), Result.failure(IOException("sin red")))
        coEvery { repository.removeServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.failure(TablesRepository.RemoveServiceChargeRequiresConnectionException())
        val viewModel = createViewModel()

        viewModel.removeServiceCharge("sc1")

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
    }

    @Test
    fun D92_aplicar_descuento_con_exito_y_la_relectura_falla_no_cobra_con_la_cuenta_de_antes() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD92("100.00"), Result.failure(IOException("sin red")))
        coEvery { repository.applyDiscount(venueId, "orden-1", "d1", any(), any(), any()) } returns
            Result.success(TablesRepository.DiscountOutcome(queued = false, amount = BigDecimal("10.00"), newOrderTotal = BigDecimal("90.00")))
        val viewModel = createViewModel()

        viewModel.applyDiscount("d1")

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
    }

    @Test
    fun D92_aplicar_cargo_con_exito_y_la_relectura_falla_no_cobra_con_la_cuenta_de_antes() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD92("100.00"), Result.failure(IOException("sin red")))
        coEvery { repository.applyServiceCharge(venueId, "orden-1", "sc1") } returns
            Result.success(TablesRepository.ServiceChargeOutcome(queued = false, total = BigDecimal("110.00"), serviceChargeAmount = BigDecimal("10.00")))
        val viewModel = createViewModel()

        viewModel.applyServiceCharge("sc1")

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
    }

    @Test
    fun D92_un_rechazo_del_servidor_tambien_se_confirma_releyendo() = runTest {
        // Codex r1 P1: el «no» puede ser el reenvío automático de un DELETE que sí pasó («ese descuento ya no está»).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD92("100.00")
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "No se puede quitar un descuento de una orden pagada"))
        val viewModel = createViewModel()

        viewModel.removeDiscount("d1")

        assertThat(viewModel.state.value.errorMessage).contains("orden pagada")
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
    }

    @Test
    fun D92_con_un_descuento_en_camino_no_se_cobra_ni_en_efectivo_ni_con_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("90.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD92("90.00")
        val enCamino = CompletableDeferred<Result<TablesRepository.DiscountOutcome>>()
        coEvery { repository.removeDiscount(venueId, "orden-1", "d1") } coAnswers { enCamino.await() }
        val viewModel = createViewModel()

        viewModel.removeDiscount("d1")
        // Codex r1 P2: los botones se ven en gris con su razón mientras va en camino, no sólo se niegan por dentro.
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_SE_ACTUALIZA)
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo(CUENTA_SE_ACTUALIZA)
        viewModel.payCash(BigDecimal("90.00"))
        val tarjeta = viewModel.prepararCobroConTarjeta(BigDecimal("90.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(tarjeta).isNull()
        enCamino.complete(Result.failure(TablesRepository.RemoveDiscountRequiresConnectionException()))
    }

    @Test
    fun D92_con_un_cobro_en_efectivo_en_curso_no_se_quita_el_descuento() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("90.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD92("90.00")
        val cobro = CompletableDeferred<Result<TablesRepository.PayCashOutcome>>()
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("10.00"), any(), any()) } coAnswers { cobro.await() }
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("10.00"))
        viewModel.removeDiscount("d1")

        coVerify(exactly = 0) { repository.removeDiscount(any(), any(), any()) }
        cobro.complete(Result.failure(IOException("fin de la prueba")))
    }

    // endregion

    // region — D19 (na78d478, PAX 18-nov): el desenlace del efectivo que NO entró

    private fun cuentaD19(total: String) =
        Result.success(OrderDetail(id = "orden-1", total = BigDecimal(total), amountLeft = BigDecimal(total)))

    @Test
    fun P1_D19_rechazado_no_descuenta_ni_libera_y_efectivo_y_tarjeta_esperan_una_lectura_nueva() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("203.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD19("203.00")
        val viewModel = createViewModel()
        val relectura = CompletableDeferred<Result<OrderDetail>>()
        // D49: la relectura antes de cobrar contesta; la de después del rechazo es la que espera.
        var tras = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (++tras == 1) cuentaD19("203.00") else relectura.await() }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("203.00"), any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("Order not found", "BUSINESS_RULE"))

        viewModel.payCash(BigDecimal("203.00"))

        val s = viewModel.state.value
        assertThat(s.avisoDelCobro).isEqualTo("Order not found")
        assertThat(s.cashReceipt).isNull()
        assertThat(s.notice).isNull()
        assertThat(s.remaining).isEqualTo(BigDecimal("203.00"))
        assertThat(s.tableReleased).isFalse()
        // Antes: los dos botones quedaban libres con el saldo de antes hasta que la cola avisara.
        assertThat(s.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
        assertThat(s.cardPaymentEnabled).isFalse()
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }

        // La relectura ve el cobro rechazado en la cola: la cuenta queda «por revisar», nunca libre con el saldo viejo.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns listOf(
            filaD86("c1", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-1","amountCents":20300,"tipCents":0}""", SyncIntentEntity.STATUS_REJECTED),
        )
        relectura.complete(cuentaD19("203.00"))

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_POR_REVISAR)
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("Order not found") // la relectura no lo borra
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D19_tras_un_rechazo_una_relectura_limpia_libera_los_botones_con_el_saldo_del_servidor() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("203.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD19("203.00")
        val viewModel = createViewModel()
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("Order not found", "BUSINESS_RULE"))
        // D49 (Codex r2 #4): la relectura ANTES de cobrar todavía ve $203 (si no, D49 frena antes del rechazo y esta prueba no lo
        // ejercita); la de DESPUÉS del rechazo trae el abono de otra caja.
        var tras = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (++tras == 1) cuentaD19("203.00") else cuentaD19("150.00") }

        viewModel.payCash(BigDecimal("203.00"))

        coVerify(exactly = 1) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("150.00"))
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        assertThat(viewModel.state.value.cardPaymentEnabled).isTrue()
    }

    @Test
    fun P1_D19_en_la_duda_no_descuenta_quita_la_propina_y_los_botones_esperan() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD19("100.00")
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        val relectura = CompletableDeferred<Result<OrderDetail>>()
        // D49: la relectura antes de cobrar contesta; la de después de la duda es la que espera.
        var tras = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (++tras == 1) cuentaD19("100.00") else relectura.await() }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), BigDecimal("20.00"), any()) } returns
            Result.failure(TablesRepository.PayCashSinConfirmarException())

        viewModel.payCash(BigDecimal("50.00"))

        val s = viewModel.state.value
        assertThat(s.avisoDelCobro).isEqualTo(TablesRepository.COBRO_SIN_CONFIRMAR)
        assertThat(s.tipAmount).isEqualTo(BigDecimal.ZERO) // pudo entrar con su propina: no se ofrece otra vez
        assertThat(s.remaining).isEqualTo(BigDecimal("100.00"))
        assertThat(s.cashReceipt).isNull()
        assertThat(s.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
        assertThat(s.cardPaymentEnabled).isFalse()
        relectura.complete(Result.failure(IOException("sin red")))
        // Una relectura fallida no libera nada: siguen esperando, con «Reintentar».
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_POR_CONFIRMAR)
        assertThat(viewModel.state.value.cardPaymentEnabled).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D19_si_el_cobro_no_se_pudo_guardar_lo_dice_sin_bloquear_la_cuenta_ni_releer() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD19("100.00")
        val viewModel = createViewModel()
        viewModel.setTip("10.00")
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(TablesRepository.PayCashNoGuardadoException("Abre la caja antes de iniciar otra venta."))

        viewModel.payCash(BigDecimal("100.00"))

        val s = viewModel.state.value
        assertThat(s.avisoDelCobro).isEqualTo("Abre la caja antes de iniciar otra venta.")
        assertThat(s.isProcessingCash).isFalse()
        assertThat(s.efectivoBloqueadoPor).isNull()
        assertThat(s.cardPaymentEnabled).isTrue()
        assertThat(s.tipAmount).isEqualTo(BigDecimal("10.00"))
        assertThat(s.remaining).isEqualTo(BigDecimal("100.00"))
        // La carga inicial y la relectura antes de cobrar (D49); ninguna después del fallo.
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    @Test
    fun D19_el_aviso_del_cobro_no_lo_borra_cambiar_la_division_y_se_consume_una_vez() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD19("100.00")
        val viewModel = createViewModel()
        coEvery { repository.payCash(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("Order not found", "BUSINESS_RULE"))

        viewModel.payCash(BigDecimal("100.00"))
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("Order not found")
        viewModel.consumeAvisoDelCobro()
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
    }

    @Test
    fun P1_D19_mesa_abierta_sin_red_aqui_rechazada_no_reofrece_efectivo_con_el_saldo_de_antes() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        var filas = listOf(
            filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}"""),
            filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[],"valorLocal":65.00}"""),
        )
        var espera: CompletableDeferred<Unit>? = null
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } coAnswers { espera?.await(); filas }
        coEvery { repository.payCash(venueId, "local-1", true, BigDecimal("65.00"), any(), any()) } coAnswers {
            espera = CompletableDeferred()
            filas = filas + filaD86("c1", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":6500,"tipCents":0}""", SyncIntentEntity.STATUS_REJECTED)
            Result.failure(TablesRepository.PayCashRejectedException("Order not found", "BUSINESS_RULE"))
        }
        val viewModel = createViewModel(saldo)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        viewModel.payCash(BigDecimal("65.00"))

        // Mientras recalcula, el efectivo espera (antes seguía libre con los $65 de antes).
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo("Calculando lo que debe la mesa…")
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("Order not found")
        espera!!.complete(Unit)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_POR_REVISAR)
        coVerify(exactly = 0) { repository.clearTable(any(), any(), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    // endregion

    // region — hz:80ad6cb1:D2 (paso B): «Efectivo por confirmar»

    /** La cuenta de $115 como la manda el SERVIDOR nuevo (con su tarjeta); [pagos] = los que la lectura ya trae. */
    private fun cuentaD2(restante: String = "115.00", pagos: List<OrderDetailPayment> = emptyList(), tarjeta: Boolean = true) = Result.success(
        OrderDetail(
            id = "orden-1",
            total = BigDecimal("115.00"),
            paidAmount = BigDecimal("115.00") - BigDecimal(restante),
            amountLeft = BigDecimal(restante),
            payments = pagos,
            tarjeta = TarjetaDeLaCuenta(total = BigDecimal("115.00"), restante = BigDecimal(restante)).takeIf { tarjeta },
        ),
    )

    private val cobroD2 = filaD86("c1", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-1","amountCents":5000,"tipCents":0}""")
    private val cobroD2Subido = cobroD2.copy(status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"orderId":"orden-1"}""")

    /** La cola de esta cuenta como está «ahora»: lo que se le pregunta a la cola sale de aquí. */
    private fun colaD2(inicial: List<SyncIntentEntity>): (List<SyncIntentEntity>) -> Unit {
        var cola = inicial
        var ultima: SyncIntentEntity? = inicial.firstOrNull()
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } coAnswers { cola }
        coEvery { syncOutbox.leer(venueId, "c1") } coAnswers { cola.firstOrNull { it.id == "c1" } ?: ultima }
        return { nueva ->
            // Lo que deja de estar pendiente sale de la cola, y la cola lo marca (SyncOutbox.persistTerminalAck).
            nueva.filter { it.status != SyncIntentEntity.STATUS_PENDING }.forEach { reloj.alSalir(it.id) }
            cola = nueva.filter { it.status != SyncIntentEntity.STATUS_ACKED }
            ultima = nueva.firstOrNull() ?: ultima
        }
    }

    /**
     * hz:80ad6cb1:D2 (dirección B, founder 13-dic): otra pantalla cobró $50 de la mesa y esta «Cobrar» todavía enseña $115. Al tocar
     * «Tarjeta» se relee la cuenta: no sale con $115, la cuenta queda en $65 con su aviso, y el siguiente toque sale con $65.
     */
    @Test
    fun D2_al_tocar_tarjeta_se_relee_y_no_sale_con_lo_de_antes() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), cuentaD2(restante = "65.00"))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("115.00")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        assertThat(viewModel.state.value.avisoDelCobro).contains("ahora falta")
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()

        val solicitud = viewModel.prepararCobroConTarjeta(BigDecimal("65.00"))
        assertThat(solicitud?.amount).isEqualToIgnoringScale("65.00")
        assertThat(viewModel.state.value.isHandingOffToCard).isTrue()
        viewModel.viewModelScope.cancel()
    }

    /** Dirección B: sin la lectura del SERVIDOR (falla o no llega), la tarjeta no sale; el efectivo no cambia (D49). */
    @Test
    fun D2_sin_la_relectura_la_tarjeta_no_sale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.failure(IOException("sin red")))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TARJETA_SIN_CONFIRMAR)
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-plan-b #6: el tope cuenta desde el toque: una lectura que no regresa tampoco deja el botón cargando para siempre. */
    @Test
    fun D2_una_relectura_que_no_llega_vence_y_la_tarjeta_no_sale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val nunca = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (lecturas++ == 0) cuentaD2() else nunca.await() }
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TARJETA_SIN_CONFIRMAR)
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-r3 #1: un efectivo de ESTA cuenta se sigue guardando al tocar «Tarjeta»: espera; si no termina, no sale. */
    @Test
    fun D2_la_tarjeta_espera_el_cobro_que_se_esta_guardando() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()
        val guardando = launch { reloj.escribiendo(setOf("orden-1")) { kotlinx.coroutines.awaitCancellation() } }
        testScheduler.runCurrent()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.errorMessage).isEqualTo(com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA)

        guardando.cancel()
        testScheduler.runCurrent()
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-plan-b #6: lo que se guarda de OTRA mesa no hace esperar a ésta. */
    @Test
    fun D2_lo_que_se_guarda_de_otra_mesa_no_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()
        val otraMesa = launch { reloj.escribiendo(setOf("orden-2")) { kotlinx.coroutines.awaitCancellation() } }
        testScheduler.runCurrent()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()

        otraMesa.cancel()
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-plan-b #2: un cobro entra a la cola mientras viaja la relectura (que todavía no lo trae): la tarjeta no sale. */
    @Test
    fun D2_lo_que_entra_a_la_cola_durante_la_relectura_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(emptyList())
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (lecturas++ > 0) cambiar(listOf(cobroD2)) // el trabajador vuelve a subir un abono de $50 mientras se lee
            cuentaD2()
        }
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()

        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-plan-b #1: la cuenta aparte frena la tarjeta con el efectivo sin subir de la cuenta de la que nació (lo dice el SERVIDOR). */
    @Test
    fun D2_la_cuenta_aparte_espera_el_efectivo_de_la_cuenta_de_la_que_nacio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val deLaOriginal = filaD86("c7", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-A","amountCents":5000,"tipCents":0}""")
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-A") } returns listOf(deLaOriginal)
        every { syncOutbox.deviceId } returns "TPV-1"
        val aparte = cuentaD2().getOrThrow().let { it.copy(tarjeta = it.tarjeta?.copy(origenes = listOf("orden-A"), aparatoDeOrigen = "TPV-1")) }
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(aparte)
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.pendienteSinSubir).isNotNull()
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-r4 #5: la cuenta aparte la abrió OTRA terminal. El SERVIDOR manda el efectivo tardío de ésta por SU cadena, así que el
     * efectivo sin subir de la original no cae aquí: no frena la tarjeta.
     */
    @Test
    fun D2_la_cuenta_aparte_de_otra_terminal_no_espera_el_efectivo_de_esta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val deLaOriginal = filaD86("c7", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-A","amountCents":5000,"tipCents":0}""")
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-A") } returns listOf(deLaOriginal)
        every { syncOutbox.deviceId } returns "TPV-1"
        val aparte = cuentaD2().getOrThrow().let { it.copy(tarjeta = it.tarjeta?.copy(origenes = listOf("orden-A"), aparatoDeOrigen = "TPV-2")) }
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(aparte)
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.pendienteSinSubir).isNull()
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-r4 #6: el SERVIDOR no pudo leer de qué cuentas nació ésta (la cuenta sí se leyó): la tarjeta no sale. */
    @Test
    fun D2_sin_los_origenes_del_servidor_la_tarjeta_no_sale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val incompleta = cuentaD2().getOrThrow().let { it.copy(tarjeta = it.tarjeta?.copy(origenes = null, origenesIncompletos = true)) }
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.success(incompleta))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TARJETA_SIN_CONFIRMAR)
        viewModel.viewModelScope.cancel()
    }

    // region — hz:80ad6cb1:D2 (dirección A, founder 14-dic): una regla por llaves para «Tarjeta» (Codex c-r5)

    private fun pagoD2(estado: String, permanente: Boolean = false, revisado: Boolean = false) =
        com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity(
            id = 7, referenceNumber = "REF-7", venueId = venueId, staffId = "s", amount = "50.00", tip = "0.00",
            rating = null, merchantAccountId = "m", blumonSerialNumber = "b", maskedPan = null, cardBrand = null, entryMode = "CHIP",
            isInternational = false, authorizationNumber = "123456", idempotencyKey = "k-tarjeta",
            orderId = "orden-1", createdAt = 0L, syncStatus = estado, permanent = permanente, acknowledged = revisado,
        )

    private fun saldoConColaDePagos(filas: () -> List<com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity>): SaldoDeMesaSinRed {
        val cola = mockk<com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao>()
        coEvery { cola.deLasCuentas(venueId, any()) } coAnswers { filas() }
        every { cola.observarCambios(any()) } returns emptyFlow()
        return SaldoDeMesaSinRed(syncOutbox, cola)
    }

    /**
     * Codex c-r5 #1: un cobro con tarjeta de $50 que el gerente marcó «Revisado» se reintenta a mano y sube mientras viaja la lectura de
     * «Tarjeta», que todavía no lo trae. La tarjeta no sale con $115; si la lectura ya lo trae, sí.
     */
    @Test
    fun D2_una_tarjeta_revisada_que_sube_mientras_se_lee_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var fila = pagoD2(PendingPaymentEntity.SYNC_STATUS_FAILED, permanente = true, revisado = true)
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (lecturas++ == 1) {
                reloj.alSalir(com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola.idDePago(7))
                fila = fila.copy(syncStatus = PendingPaymentEntity.SYNC_STATUS_SUCCESS)
            }
            if (lecturas > 2) cuentaD2(restante = "65.00", pagos = listOf(OrderDetailPayment(idempotencyKey = "k-tarjeta", status = "COMPLETED")))
            else cuentaD2()
        }
        val viewModel = createViewModel(saldoConColaDePagos { listOf(fila) })

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.viewModelScope.cancel()
    }

    /** Lo «Revisado» que nadie toca mientras se lee no frena (la regla de D9 lo deja pasar): la tarjeta sale. */
    @Test
    fun D2_una_tarjeta_revisada_quieta_no_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val fila = pagoD2(PendingPaymentEntity.SYNC_STATUS_FAILED, permanente = true, revisado = true)
        val viewModel = createViewModel(saldoConColaDePagos { listOf(fila) })

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Una tarjeta de esta cuenta que todavía sube y cuya llave ya trae la lectura no frena: el SERVIDOR ya la cuenta. */
    @Test
    fun D2_una_tarjeta_que_sube_y_ya_viene_en_la_lectura_no_frena() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            cuentaD2(restante = "65.00", pagos = listOf(OrderDetailPayment(idempotencyKey = "k-tarjeta", status = "COMPLETED")))
        val fila = pagoD2(PendingPaymentEntity.SYNC_STATUS_SYNCING)
        val viewModel = createViewModel(saldoConColaDePagos { listOf(fila) })

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("65.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Un intento de tarjeta de esta cuenta que aparece en la libreta mientras se lee (no trae llave): la tarjeta no sale. */
    @Test
    fun D2_un_intento_de_la_libreta_que_aparece_mientras_se_lee_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        coEvery { dineroDeTarjeta.fotoDeLaLibreta("orden-1") } returnsMany
            listOf(emptyMap(), mapOf("libreta:a1" to DineroPropio(llave = null, estado = "CERCA", quieta = false)))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.pendienteSinSubir).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Un intento ya registrado que se cierra mientras se lee (registrado → cerrado) no mueve dinero: la tarjeta sale. */
    @Test
    fun D2_un_intento_registrado_quieto_no_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        coEvery { dineroDeTarjeta.fotoDeLaLibreta("orden-1") } returns
            mapOf("libreta:a1" to DineroPropio(llave = null, estado = "HECHO", quieta = true))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-r5 #6: si lo propio no se puede leer DESPUÉS de la cuenta, sólo «Tarjeta» no sale; «Efectivo» sigue libre. */
    @Test
    fun D2_si_lo_propio_no_se_puede_leer_solo_se_apaga_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        var fotos = 0
        coEvery { dineroDeTarjeta.fotoDeLaLibreta("orden-1") } coAnswers {
            if (fotos++ == 0) emptyMap() else throw IllegalStateException("libreta ilegible")
        }
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TARJETA_SIN_CONFIRMAR)
        assertThat(viewModel.state.value.pendienteSinSubir).isNull()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-r5 #3: esta terminal mandó una ronda a la cuenta A y la caja la separó a esta cuenta. El efectivo sin subir de A no es de
     * ésta (el SERVIDOR no la dice nacida de A): no frena «Tarjeta» ni pinta «cobro sin sincronizar».
     */
    @Test
    fun D2_una_ronda_separada_a_esta_cuenta_no_trae_el_efectivo_de_la_otra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val ronda = filaD86(
            "r1", SyncIntentTypes.ADD_ITEMS, """{"orderId":"orden-A"}""", SyncIntentEntity.STATUS_ACKED,
            """{"orderId":"orden-A","cuentaAparte":{"orderId":"orden-1"}}""",
        )
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ronda)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-A") } returns
            listOf(filaD86("c7", SyncIntentTypes.PAY_CASH, """{"orderId":"orden-A","amountCents":5000,"tipCents":0}"""))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.pendienteSinSubir).isNull()
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-r5 #5: «Tarjeta» canceló la lectura de fondo que traía otros renglones; la del toque trae los nuevos con el mismo saldo. La
     * tarjeta sale con lo mismo y la pantalla ya enseña los renglones nuevos (antes se quedaba con los viejos).
     */
    @Test
    fun D2_la_lectura_del_toque_con_otros_renglones_se_pinta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val antes = cuentaD2().getOrThrow().copy(items = listOf(OrderDetailItem(id = "i1", productId = "taco", quantity = 1, total = BigDecimal("115.00"))))
        val ahora = antes.copy(items = listOf(OrderDetailItem(id = "i2", productId = "torta", quantity = 1, total = BigDecimal("115.00"))))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(Result.success(antes), Result.success(ahora))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.check?.items?.map { it.id }).containsExactly("i1")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        assertThat(viewModel.state.value.check?.items?.map { it.id }).containsExactly("i2")
        viewModel.viewModelScope.cancel()
    }

    /**
     * hz:80ad6cb1:D2 (dirección A tras Codex c-r7, founder 14-dic): con el sistema de pagos de la PAX preparándose, «Tarjeta» no espera
     * ni lee la cuenta: avisa, el botón queda libre y la propina escrita se queda.
     */
    @Test
    fun D2_con_el_sistema_de_pagos_sin_listo_la_tarjeta_avisa_sin_revisar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas++; cuentaD2() }
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        val alAbrir = lecturas

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"), terminalLista = false)).isNull()

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(SISTEMA_DE_PAGOS_PREPARANDOSE)
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
        assertThat(lecturas).isEqualTo(alAbrir)
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-r7 #4: el sistema de pagos se cae entre la revisión y la entrega: no sale, lo dice y el botón vuelve a quedar libre. */
    @Test
    fun D2_si_el_sistema_de_pagos_se_cae_tras_revisar_la_tarjeta_avisa() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()

        viewModel.sistemaDePagosNoListo()

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(SISTEMA_DE_PAGOS_PREPARANDOSE)
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-r8 #1: la CAJERA escribe $20 de propina y toca «Tarjeta»; la tarjeta se entrega, pero la PAX pierde «listo» al cambiar de
     * pantalla y no se prepara: «Cobrar» se cierra sin mostrar «Método de Pago». La propina vuelve a la casilla, con el aviso.
     */
    @Test
    fun D2_si_cobrar_se_cierra_sin_abrir_la_propina_vuelve() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()
        viewModel.setTip("20.00")
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.cobroConTarjetaEntregado()
        assertThat(viewModel.state.value.tipAmount.signum()).isEqualTo(0)

        viewModel.cobroConTarjetaNoAbrio()

        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(SISTEMA_DE_PAGOS_PREPARANDOSE)
        // c-r9 #3: no salió ninguna tarjeta, así que no hay saldo que confirmar: los botones no se quedan en gris (tampoco sin red).
        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        assertThat(viewModel.state.value.revisandoSaldo).isFalse()
        // Una segunda marca (sin otra entrega) ya no repite la propina sobre la que la cajera escriba.
        viewModel.setTip("5.00")
        viewModel.cobroConTarjetaNoAbrio()
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("5.00"))
        // Y la cajera vuelve a tocar «Tarjeta»: sale con la propina que ve.
        viewModel.consumeAvisoDelCobro()
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))?.tipAmount).isEqualTo(BigDecimal("5.00"))
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-r6 #4: el GERENTE cambia, desde otra caja, un descuento de $15 por otro de $15: mismos artículos, mismo saldo. La lectura
     * del toque se pinta: «Cobrar» no se queda con el descuento viejo y su «Quitar».
     */
    @Test
    fun D2_la_lectura_del_toque_con_otro_descuento_se_pinta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val antes = cuentaD2().getOrThrow().copy(orderDiscounts = listOf(OrderDiscountLine(id = "d1", name = "Viejo", amount = BigDecimal("15.00"))))
        val ahora = antes.copy(orderDiscounts = listOf(OrderDiscountLine(id = "d2", name = "Nuevo", amount = BigDecimal("15.00"))))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(Result.success(antes), Result.success(ahora))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.check?.orderDiscounts?.map { it.id }).containsExactly("d1")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        assertThat(viewModel.state.value.check?.orderDiscounts?.map { it.id }).containsExactly("d2")
        viewModel.viewModelScope.cancel()
    }

    // endregion

    /**
     * Codex c-r4 #2: un abono de $50 que estaba «Revisado» se reintenta a mano y sube COMPLETO mientras viaja la lectura de «Tarjeta»:
     * ya no está en la cola y la lectura no lo trae. La tarjeta no sale con $115 (la misma regla de «Ver cuenta» lo ve).
     */
    @Test
    fun D2_un_efectivo_que_sube_mientras_viaja_la_lectura_de_la_tarjeta_la_frena() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(emptyList())
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (lecturas++ > 0) cambiar(listOf(cobroD2Subido))
            cuentaD2()
        }
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-r4 #7: otra mesa cambió la cola y la relectura de fondo de ésta se colgó (red lenta). «Tarjeta» no espera 20 s detrás de
     * ella: la cancela y lee la cuenta ella misma.
     */
    @Test
    fun D2_la_tarjeta_no_espera_detras_de_una_lectura_de_fondo_colgada() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val nunca = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (lecturas++ == 1) nunca.await() else cuentaD2() }
        val viewModel = createViewModel()
        cambiosDeLaCola.value = cambiosDeLaCola.value + 1
        testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(lecturas).isEqualTo(2)

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        assertThat(lecturas).isEqualTo(3)
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-plan-b #5: la CAJERA cambia la propina mientras «Tarjeta» revisa: no sale una solicitud con la otra propina. */
    @Test
    fun D2_si_la_seleccion_cambia_mientras_se_revisa_la_tarjeta_no_sale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val lectura = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (lecturas++ == 0) cuentaD2() else lectura.await() }
        val viewModel = createViewModel()

        val toque = async { viewModel.prepararCobroConTarjeta(BigDecimal("115.00")) }
        testScheduler.runCurrent()
        viewModel.setTip("20.00")
        lectura.complete(cuentaD2())

        assertThat(toque.await()).isNull()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(SELECCION_CAMBIO)
        viewModel.viewModelScope.cancel()
    }

    /** Codex c-plan-b, compatibilidad: una lectura sin `amount_left` no confirma lo que falta: la tarjeta no sale. */
    @Test
    fun D2_sin_amount_left_la_tarjeta_no_sale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany
            listOf(cuentaD2(), Result.success(cuentaD2().getOrThrow().copy(amountLeft = null)))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNull()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(TARJETA_SIN_CONFIRMAR)
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex c-plan-b #4: la CAJERA eligió un artículo de $60 en «Por artículo»; el MESERO lo quitó y mandó otro igual. Lo que falta no
     * cambia, pero «Tarjeta $60.00» no sale con el renglón borrado: se relee, el elegido deja de estarlo y se avisa.
     */
    @Test
    fun D2_por_articulo_no_sale_con_un_renglon_que_ya_no_esta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        fun conArticulo(id: String) = Result.success(
            OrderDetail(
                id = "orden-1", total = BigDecimal("60.00"), amountLeft = BigDecimal("60.00"),
                items = listOf(com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem(id = id, total = BigDecimal("60.00"))),
                tarjeta = TarjetaDeLaCuenta(total = BigDecimal("60.00"), restante = BigDecimal("60.00")),
            ),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(conArticulo("renglon-1"), conArticulo("renglon-2"))
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.PERPRODUCT)
        viewModel.toggleItemSelected("renglon-1")
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("60.00")

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("60.00"))).isNull()

        assertThat(viewModel.state.value.selectedItemIds).isEmpty()
        assertThat(viewModel.state.value.avisoDelCobro).contains("La cuenta cambió")
        viewModel.viewModelScope.cancel()
    }

    /** El abono que esta pantalla cobró ya está en el SERVIDOR: la tarjeta del resto sale al primer toque (sin un paso de más). */
    @Test
    fun D2_tras_un_abono_propio_la_tarjeta_del_resto_sale_al_primer_toque() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var restante = "115.00"
        val pago = OrderDetailPayment(id = "p1", amount = BigDecimal("50.00"), status = "COMPLETED", idempotencyKey = "c1", type = "REGULAR")
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            cuentaD2(restante = restante, pagos = if (restante == "65.00") listOf(pago) else emptyList())
        }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), any()) } coAnswers {
            restante = "65.00"
            reloj.alSalir("c1")
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = null, queued = false, intentId = "c1"))
        }
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("50.00"))

        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("65.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    /** Un abono de $50 de esta terminal sigue en la cola (el replay no pudo) y el SERVIDOR todavía dice que faltan $115. */
    @Test
    fun D2_efectivo_propio_en_la_cola_se_ve_aparte_y_el_restante_no_lo_vuelve_a_pedir() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(listOf(cobroD2))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()

        val s = viewModel.state.value
        assertThat(s.efectivoPorConfirmar).isEqualToIgnoringScale("50.00")
        assertThat(s.remaining).isEqualToIgnoringScale("65.00")
        // Mientras siga en la cola, ni efectivo ni tarjeta (D86): el restante es sólo para que la tarjeta cuadre.
        assertThat(s.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.viewModelScope.cancel()
    }

    /** Subió mientras la lectura viajaba y la lectura ya lo trae: no se cuenta dos veces. */
    @Test
    fun D2_el_abono_que_la_lectura_ya_trae_no_se_cuenta_dos_veces() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(listOf(cobroD2))
        val pago = OrderDetailPayment(id = "p1", amount = BigDecimal("50.00"), status = "COMPLETED", idempotencyKey = "c1", type = "REGULAR")
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            cambiar(listOf(cobroD2Subido))
            cuentaD2(restante = "65.00", pagos = listOf(pago))
        }
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("0")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r3 #2: el abono sube y la relectura falla: sigue «por confirmar» y lo que falta no vuelve a $115. */
    @Test
    fun D2_el_abono_que_subio_sigue_por_confirmar_si_la_relectura_falla() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(listOf(cobroD2))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.failure(IOException("sin red")))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")

        cambiar(listOf(cobroD2Subido))
        viewModel.loadCheck()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("50.00")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r3 #3: el SERVIDOR rechaza el abono y la relectura falla: el renglón se va, lo que falta vuelve a $115 y se frena. */
    @Test
    fun D2_el_abono_rechazado_con_la_relectura_fallida_regresa_el_restante_y_frena() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(listOf(cobroD2))
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.failure(IOException("sin red")))
        val viewModel = createViewModel()

        cambiar(listOf(cobroD2.copy(status = SyncIntentEntity.STATUS_REJECTED)))
        viewModel.loadCheck()

        val s = viewModel.state.value
        assertThat(s.efectivoPorConfirmar).isEqualToIgnoringScale("0")
        assertThat(s.remaining).isEqualToIgnoringScale("115.00")
        assertThat(s.pendienteSinSubir).isEqualTo(MESA_COBRO_POR_REVISAR)
        assertThat(viewModel.prepararCobroConTarjeta(s.remaining)).isNull()
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r3 #1: aparece un efectivo propio sin subir y la relectura falla: la tarjeta no sale con lo de antes. */
    @Test
    fun D2_efectivo_sin_subir_con_la_relectura_fallida_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.failure(IOException("sin red")))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.pendienteSinSubir).isNull()

        cambiar(listOf(cobroD2))
        viewModel.loadCheck()

        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("65.00"))).isNull()
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r3 #6: un SERVIDOR viejo (sin tarjeta, quizá sin las llaves): nada se resta, como antes. */
    @Test
    fun D2_sin_tarjeta_del_servidor_no_se_resta_nada() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(listOf(cobroD2))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2(restante = "65.00", tarjeta = false)
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("0")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        viewModel.viewModelScope.cancel()
    }

    /** Con red, el efectivo sube al instante; si la relectura de después falla, la cuenta que se ve todavía no lo trae: sale aparte. */
    @Test
    fun D2_efectivo_cobrado_con_red_y_relectura_fallida_sale_por_confirmar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { syncOutbox.leer(venueId, "c1") } returns cobroD2Subido
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.failure(IOException("sin red")))
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), any()) } coAnswers {
            reloj.alSalir("c1") // la cola lo subió y lo marcó (SyncOutbox.persistTerminalAck)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = null, queued = false, intentId = "c1"))
        }
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("50.00"))
        viewModel.loadCheck()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("50.00")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r4 #4: con un SERVIDOR viejo, el efectivo cobrado no deja un renglón «por confirmar» si la relectura falla. */
    @Test
    fun D2_con_servidor_viejo_el_cobro_no_deja_efectivo_por_confirmar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { syncOutbox.leer(venueId, "c1") } returns cobroD2Subido
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(tarjeta = false), Result.failure(IOException("sin red")))
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), any()) } coAnswers {
            reloj.alSalir("c1") // la cola lo subió y lo marcó (SyncOutbox.persistTerminalAck)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = null, queued = false, intentId = "c1"))
        }
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("50.00"))
        viewModel.loadCheck()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("0")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r4 #1: el efectivo que quedó en la cola frena la tarjeta en cuanto termina el cobro, aunque la relectura siga en camino. */
    @Test
    fun D2_efectivo_en_la_cola_frena_la_tarjeta_antes_de_la_relectura() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val relectura = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (lecturas++ < 2) cuentaD2() else relectura.await() }
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true, intentId = "c1"))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("50.00"))

        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("65.00"))).isNull()
        relectura.complete(Result.failure(IOException("sin red")))
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r5 #1: si tras el cobro falla la relectura Y la cola no se puede leer, el abono no se borra (la tarjeta volvía a pedir $115). */
    @Test
    fun D2_con_la_relectura_y_la_cola_fallando_el_abono_se_queda() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { syncOutbox.leer(venueId, "c1") } throws IOException("la cola no se pudo leer")
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaD2(), Result.failure(IOException("sin red")))
        coEvery { repository.payCash(venueId, "orden-1", false, BigDecimal("50.00"), any(), any()) } coAnswers {
            reloj.alSalir("c1") // la cola lo subió y lo marcó (SyncOutbox.persistTerminalAck)
            Result.success(TablesRepository.PayCashOutcome(paymentId = "p1", orderNumber = null, queued = false, intentId = "c1"))
        }
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("50.00"))
        viewModel.loadCheck()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("50.00")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r5 #1: con la lectura buena pero la cola ilegible para el renglón, no se sabe qué falta: la cuenta espera en gris. */
    @Test
    fun D2_con_la_cola_ilegible_para_el_renglon_la_cuenta_espera() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        val viewModel = createViewModel(saldo)
        assertThat(viewModel.state.value.pendienteSinSubir).isNull()
        // Un efectivo se cobra mientras la lectura viaja: el renglón tiene que leerlo de la cola, y la cola no se puede leer.
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            reloj.alSalir("c1") // la cola lo confirma mientras la lectura viaja
            cuentaD2()
        }
        coEvery { syncOutbox.leer(venueId, "c1") } throws IOException("la cola no se pudo leer")

        viewModel.loadCheck()

        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(SALDO_NO_RECUPERADO)
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r6 #1: el efectivo que aparece en la cola durante una relectura fallida baja lo que falta Y frena la tarjeta. */
    @Test
    fun D2_efectivo_que_aparece_en_una_relectura_fallida_frena_la_tarjeta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cambiar = colaD2(emptyList())
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (++lecturas == 1) {
                cuentaD2()
            } else {
                cambiar(listOf(cobroD2)) // el efectivo que se guardaba al salir de «Cobrar» llega a la cola
                Result.failure(IOException("sin red"))
            }
        }
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.pendienteSinSubir).isNull()

        viewModel.loadCheck()

        assertThat(viewModel.state.value.efectivoPorConfirmar).isEqualToIgnoringScale("50.00")
        assertThat(viewModel.state.value.remaining).isEqualToIgnoringScale("65.00")
        assertThat(viewModel.state.value.pendienteSinSubir).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        viewModel.viewModelScope.cancel()
    }

    /** Codex b-r3 #7: lo pegado se ve tal cual; con un tercer decimal no se cobra nada (antes se quedaba el monto anterior). */
    @Test
    fun D2_monto_a_cobrar_con_un_tercer_decimal_no_cobra_y_se_ve() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2(restante = "100.00")
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)

        viewModel.setCustomAmountInput("30")
        viewModel.setCustomAmountInput("12.505")
        assertThat(viewModel.state.value.customAmountInput).isEqualTo("12.505")
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("0")

        viewModel.setCustomAmountInput("+12.50")
        assertThat(viewModel.chargeableAmount()).isEqualToIgnoringScale("12.50")
        viewModel.viewModelScope.cancel()
    }

    // endregion

    // region — hz:d9cc7052:D2 (bloque 2): la cuenta se revisa otra vez justo antes de preparar el lector

    /** La CAJERA escribió la propina y la tarjeta ya se entregó a «Cobrar»: lo que sigue es la puerta del lector. */
    private suspend fun entregada(propina: String = "0.00", importe: String = "115.00"): TableCheckoutViewModel {
        val viewModel = createViewModel()
        viewModel.setTip(propina)
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal(importe))).isNotNull()
        viewModel.cobroConTarjetaEntregado()
        return viewModel
    }

    /** Codex plan-r2 #1: al entregar, la casilla se vacía. La segunda revisión no puede tomar eso por «cambiaste lo que se va a cobrar». */
    @Test
    fun D2b2_con_propina_escrita_y_la_cuenta_igual_el_lector_sigue() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = entregada(propina = "20.00")

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)
        // «Reintentar» la vuelve a pedir: no es de un solo uso.
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
        assertThat(viewModel.state.value.tipAmount.signum()).isEqualTo(0)
        viewModel.viewModelScope.cancel()
    }

    /**
     * hz:14c40593:D5 (H5): la tarjeta se registra diciendo qué versión de la cuenta se vio, y es la de la relectura de justo antes del lector:
     * con la de la pantalla, el SERVIDOR creería que la CAJERA no vio lo último. En cada intento, también en «Reintentar».
     */
    @Test
    fun hz14c40593_D5_antes_del_lector_se_anota_la_version_que_se_acaba_de_leer() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var cuenta = cuentaD2()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuenta }
        val viewModel = entregada()
        verify(exactly = 0) { dineroDeTarjeta.anotarCuentaVista(any(), any()) }

        cuenta = Result.success(cuentaD2().getOrThrow().copy(version = 8))
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)
        cuenta = Result.success(cuentaD2().getOrThrow().copy(version = 9))
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = true)).isEqualTo(RevisionDelLector.Sigue)
        verifyOrder {
            dineroDeTarjeta.anotarCuentaVista("orden-1", 8)
            dineroDeTarjeta.anotarCuentaVista("orden-1", 9)
        }

        cuenta = Result.failure(IOException("colgado"))
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = true)).isEqualTo(RevisionDelLector.SinConfirmar(TARJETA_SIN_CONFIRMAR))
        verify(exactly = 2) { dineroDeTarjeta.anotarCuentaVista(any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    /**
     * El efectivo sigue sin poder releer: se anota la versión de la cuenta que se ve. Sin eso se quedaba la de una revisión anterior, y el SERVIDOR
     * juntaría una separación que la CAJERA sí vio.
     */
    @Test
    fun hz14c40593_D5_el_efectivo_sin_respuesta_anota_la_version_de_la_cuenta_que_se_ve() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var cuenta = Result.success(cuentaD2().getOrThrow().copy(version = 7))
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuenta }
        val viewModel = entregada()

        cuenta = Result.failure(IOException("colgado"))
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)).isEqualTo(RevisionDelLector.Sigue)
        verify(exactly = 1) { dineroDeTarjeta.anotarCuentaVista("orden-1", 7) }
        viewModel.viewModelScope.cancel()
    }

    /**
     * El CLIENTE elige propina y, en ese rato, otra caja abona $50: el lector no se abre con $115. «Cobrar mesa» vuelve con lo que falta,
     * su aviso y la propina escrita; el saldo sigue por confirmar (Codex plan-r1 #6) y el siguiente toque sale con $65.
     */
    @Test
    fun D2b2_si_otra_caja_abono_mientras_el_cliente_elegia_propina_regresa() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var restante = "115.00"
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuentaD2(restante = restante) }
        val viewModel = entregada(propina = "20.00")
        restante = "65.00"

        val revision = viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)

        assertThat(revision).isInstanceOf(RevisionDelLector.Regresa::class.java)
        assertThat((revision as RevisionDelLector.Regresa).aviso).contains("ahora falta $65.00")
        val alRegresar = viewModel.state.value
        assertThat(alRegresar.avisoDelCobro).isEqualTo(revision.aviso)
        assertThat(alRegresar.tipAmount).isEqualTo(BigDecimal("20.00"))
        assertThat(alRegresar.remaining).isEqualToIgnoringScale("65.00")
        assertThat(alRegresar.saldoPorConfirmar).isTrue()

        viewModel.alVolverAlFrente()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(revision.aviso)
        assertThat(viewModel.state.value.saldoPorConfirmar).isFalse()
        val otra = viewModel.prepararCobroConTarjeta(BigDecimal("65.00"))
        assertThat(otra?.amount).isEqualToIgnoringScale("65.00")
        assertThat(otra?.tipAmount).isEqualTo(BigDecimal("20.00"))
        viewModel.viewModelScope.cancel()
    }

    /** Otra caja ya la cobró toda, o la canceló: se dice eso, no «falta $0.00». */
    @Test
    fun D2b2_si_otra_caja_ya_la_cobro_o_la_cancelo_lo_dice() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var cuenta = cuentaD2()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuenta }
        val viewModel = entregada()

        cuenta = Result.success(cuentaD2(restante = "0.00").getOrThrow().copy(paymentStatus = "PAID"))
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Regresa(CUENTA_COBRADA_EN_OTRO_APARATO))
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex plan-r2 #5: el SERVIDOR no contesta. El lector no se abre, pero tampoco se regresa: la cajera se queda en «Método de Pago»,
     * donde «Efectivo» sigue sirviendo. «Cobrar mesa» no enseña un aviso que nadie vio.
     */
    @Test
    fun D2b2_sin_respuesta_del_servidor_no_abre_y_no_regresa() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var contesta = true
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (contesta) cuentaD2() else Result.failure(IOException("colgado")) }
        val viewModel = entregada(propina = "20.00")
        contesta = false

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.SinConfirmar(TARJETA_SIN_CONFIRMAR))
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
        assertThat(viewModel.state.value.tipAmount.signum()).isEqualTo(0)

        contesta = true
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)
        viewModel.viewModelScope.cancel()
    }

    /**
     * hz:59bd10f3:D2: sin red, el recibo de la PAX no puede releer la cuenta: lo que falta es lo que «Cobrar mesa» leyó menos lo que
     * entregó a cobrar (sin la propina). Con «Método de Pago» en «sólo efectivo» el dato sigue ahí; si no salió nada, no hay dato.
     */
    @Test
    fun hz59bd10f3_D2_lo_que_queda_es_lo_leido_menos_lo_entregado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var contesta = true
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (contesta) cuentaD2() else Result.failure(java.io.IOException("sin conexión"))
        }
        val viewModel = createViewModel()
        assertThat(viewModel.quedaDespuesDeLoEntregado()).isNull()
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("25")
        viewModel.setTip("10.00")
        assertThat(viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())).isNotNull()
        viewModel.cobroConTarjetaEntregado()

        contesta = false
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.SinConfirmar(TARJETA_SIN_CONFIRMAR))
        assertThat(viewModel.quedaDespuesDeLoEntregado()).isEqualToIgnoringScale("90.00")
        viewModel.viewModelScope.cancel()
    }

    /** Codex r2: el botón todavía decía $25 cuando el mesero ya había tecleado 250. Se cobran los $25 del botón, y eso se resta. */
    @Test
    fun hz59bd10f3_D2_se_resta_lo_que_viajo_al_cobro_y_no_lo_tecleado_despues() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("25")
        val delBoton = viewModel.chargeableAmount()
        viewModel.setCustomAmountInput("250")

        assertThat(viewModel.prepararCobroConTarjeta(delBoton)?.amount).isEqualToIgnoringScale("25.00")
        assertThat(viewModel.quedaDespuesDeLoEntregado()).isEqualToIgnoringScale("90.00")
        viewModel.viewModelScope.cancel()
    }

    /** La cuenta completa: no queda nada, aunque la copia de la terminal diga que sí. */
    @Test
    fun hz59bd10f3_D2_cobrar_todo_no_deja_nada_por_pagar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = entregada()
        assertThat(viewModel.quedaDespuesDeLoEntregado()).isEqualToIgnoringScale("0")
        viewModel.viewModelScope.cancel()
    }

    /** Y si la respuesta nunca llega, vence: no se queda en «Preparando la tarjeta…» para siempre. */
    @Test
    fun D2b2_una_lectura_que_no_llega_vence() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val nunca = CompletableDeferred<Result<OrderDetail>>()
        var cuelga = false
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (cuelga) nunca.await() else cuentaD2() }
        val viewModel = entregada()
        cuelga = true

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.SinConfirmar(TARJETA_SIN_CONFIRMAR))
        viewModel.viewModelScope.cancel()
    }

    /** Codex plan-r1 #4: en «Por artículo», lo elegido ya cuesta otra cosa aunque el saldo sea el mismo. */
    @Test
    fun D2b2_por_articulo_con_otro_precio_y_el_mismo_saldo_regresa() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        fun cuenta(elegido: String, otro: String) = Result.success(
            cuentaD2().getOrThrow().copy(
                items = listOf(
                    OrderDetailItem(id = "r1", productId = "taco", quantity = 1, total = BigDecimal(elegido)),
                    OrderDetailItem(id = "r2", productId = "agua", quantity = 1, total = BigDecimal(otro)),
                ),
            ),
        )
        var ahora = cuenta("60.00", "55.00")
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { ahora }
        val viewModel = createViewModel()
        viewModel.selectSplitType(CheckoutSplitType.PERPRODUCT)
        viewModel.toggleItemSelected("r1")
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("60.00"))).isNotNull()
        viewModel.cobroConTarjetaEntregado()
        ahora = cuenta("50.00", "65.00")

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isInstanceOf(RevisionDelLector.Regresa::class.java)
        viewModel.viewModelScope.cancel()
    }

    /** Decidido en el bloque 1 (c-r5 #5): cuenta completa, otros renglones y lo que falta es lo mismo = sigue. */
    @Test
    fun D2b2_cuenta_completa_con_otros_renglones_y_el_mismo_saldo_sigue() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var producto = "taco"
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            Result.success(
                cuentaD2().getOrThrow().copy(items = listOf(OrderDetailItem(id = producto, productId = producto, quantity = 1, total = BigDecimal("115.00")))),
            )
        }
        val viewModel = entregada()
        producto = "torta"

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)
        viewModel.viewModelScope.cancel()
    }

    /** Codex plan-r1 #5: un abono propio que sube justo mientras se relee y que la lectura no trae: no se cobra otra vez ese dinero. */
    @Test
    fun D2b2_dinero_propio_que_sube_mientras_se_relee_frena_el_lector() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cola = colaD2(emptyList())
        var alLeer: () -> Unit = {}
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { alLeer(); cuentaD2() }
        val viewModel = entregada(propina = "20.00")
        alLeer = { cola(listOf(cobroD2)); cola(listOf(cobroD2Subido)) }

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isInstanceOf(RevisionDelLector.Regresa::class.java)
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
        viewModel.viewModelScope.cancel()
    }

    /** Codex plan-r2 #1: la sesión de la mesa cambia mientras se revisa lo propio, ya con la cuenta leída. */
    @Test
    fun D2b2_si_la_mesa_cambio_mientras_se_revisaba_no_abre() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = entregada()
        var fotos = 0
        coEvery { dineroDeTarjeta.fotoDeLaLibreta(any()) } coAnswers {
            if (++fotos == 2) tableSession.start(TableSession.Active(tableId = "mesa-2", orderId = "orden-2"))
            emptyMap()
        }

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Regresa(SALISTE_DE_LA_CUENTA))
        viewModel.viewModelScope.cancel()
    }

    /**
     * QA N86 del 14-dic: el MESERO escribe $20, toca «Tarjeta» y se regresa sin cobrar: la casilla volvía vacía. Ahora vuelve con los $20,
     * una sola vez, y el saldo se relee antes de dejar cobrar.
     */
    @Test
    fun D2b2_salir_sin_haber_cobrado_devuelve_la_propina_una_vez() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = entregada(propina = "20.00")

        viewModel.cobroConTarjetaNoSeIntento()

        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
        assertThat(viewModel.state.value.saldoPorConfirmar).isTrue()
        assertThat(viewModel.state.value.avisoDelCobro).isNull()
        viewModel.setTip("")
        viewModel.cobroConTarjetaNoSeIntento()
        assertThat(viewModel.state.value.tipAmount.signum()).isEqualTo(0)
        // Y con esa entrega deshecha ya no se abre ningún lector.
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isInstanceOf(RevisionDelLector.Regresa::class.java)
        viewModel.viewModelScope.cancel()
    }

    /**
     * «Reintentar» después de un intento: si la cuenta ya cambió, regresa con el aviso pero SIN la propina: el intento de antes la llevaba y
     * pudo haberse cobrado (p. ej. uno en duda, que además frena la cuenta).
     */
    @Test
    fun D2b2_tras_un_intento_la_propina_no_vuelve() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var restante = "115.00"
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuentaD2(restante = restante) }
        val viewModel = entregada(propina = "20.00")
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)
        restante = "65.00"

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = true)).isInstanceOf(RevisionDelLector.Regresa::class.java)
        assertThat(viewModel.state.value.tipAmount.signum()).isEqualTo(0)
        assertThat(viewModel.state.value.avisoDelCobro).contains("ahora falta $65.00")
        viewModel.viewModelScope.cancel()
    }

    // hz:2c97a6ba:D2: «Efectivo» de «Método de Pago» hace la misma revisión con la regla del efectivo (D49): nunca espera a la red.

    @Test
    fun hz2c97a6ba_D2_el_efectivo_con_la_cuenta_igual_sigue() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = entregada(propina = "20.00")

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)).isEqualTo(RevisionDelLector.Sigue)
        viewModel.viewModelScope.cancel()
    }

    /** La CAJERA abrió «Método de Pago» con $115 y otra caja abonó $50: «Efectivo» cobraba $115. */
    @Test
    fun hz2c97a6ba_D2_el_efectivo_no_cobra_lo_de_antes_si_otra_caja_abono() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        var restante = "115.00"
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuentaD2(restante = restante) }
        val viewModel = entregada(propina = "20.00")
        restante = "65.00"

        val revision = viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)

        assertThat((revision as RevisionDelLector.Regresa).aviso).contains("ahora falta $65.00")
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(revision.aviso)
        assertThat(viewModel.state.value.tipAmount).isEqualTo(BigDecimal("20.00"))
        viewModel.viewModelScope.cancel()
    }

    /** SERVIDOR caído, colgado o la terminal sin red: el efectivo se cobra con lo último que se vio. */
    @Test
    fun hz2c97a6ba_D2_el_efectivo_no_espera_a_la_red() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val nunca = CompletableDeferred<Result<OrderDetail>>()
        var lee: suspend () -> Result<OrderDetail> = { cuentaD2() }
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lee() }
        val viewModel = entregada()

        lee = { Result.failure(IOException("caído")) }
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)).isEqualTo(RevisionDelLector.Sigue)
        lee = { nunca.await() }
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)).isEqualTo(RevisionDelLector.Sigue)
        viewModel.onConnectivityChanged(online = false)
        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)).isEqualTo(RevisionDelLector.Sigue)
        viewModel.viewModelScope.cancel()
    }

    /** Sin red pero con dinero propio de esa cuenta todavía en la terminal: la misma regla que «Efectivo» de «Cobrar mesa» (D86). */
    @Test
    fun hz2c97a6ba_D2_el_efectivo_espera_lo_propio_sin_subir() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cola = colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = entregada()
        cola(listOf(cobroD2))

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false, efectivo = true)).isInstanceOf(RevisionDelLector.Regresa::class.java)
        viewModel.viewModelScope.cancel()
    }

    /** Sin una tarjeta entregada no hay nada que abrir. */
    @Test
    fun D2b2_sin_tarjeta_entregada_no_abre() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaD2()
        val viewModel = createViewModel()

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Regresa(SALISTE_DE_LA_CUENTA))
        viewModel.viewModelScope.cancel()
    }

    // endregion

    // region — hz:d9cc7052:D2 (bloque 3): a «Cobrar mesa» se llega desde el plano, que puede ir atrás

    private val soloLoMio = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
    private val meseraAna = OrderStaffSummary(id = "ana", firstName = "Ana", lastName = "Ruiz")
    private val mesaDeAna = "Mesa de Ana Ruiz: tu puesto no puede cobrar mesas de otro mesero."

    private fun cuentaDe(duena: OrderStaffSummary?, saldo: String = "100.00") =
        Result.success(OrderDetail(id = "orden-1", total = BigDecimal(saldo), amountLeft = BigDecimal(saldo), servedBy = duena))

    private fun abrirCobrar() = tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal("100.00")))

    private fun avisoDeOtroAparato(orden: String = "orden-1") =
        SocketEvent.OrderUpdated(orderId = orden, venueId = venueId, tableId = "mesa-1", status = null, items = null, total = null, timestamp = "")

    @Test
    fun D2b3_la_cuenta_leida_es_de_otro_mesero_y_no_se_cobra_ni_en_efectivo_ni_con_tarjeta() = runTest {
        // El plano decía «tu mesa»; al leer la cuenta ya es de Ana (se la reasignaron).
        propiedad.value = soloLoMio
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(meseraAna)
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(mesaDeAna)
        assertThat(viewModel.state.value.cardPaymentDisabledReason).isEqualTo(mesaDeAna)
        viewModel.payCash(BigDecimal("100.00"))
        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("100.00"))).isNull()
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_la_caja_si_cobra_la_mesa_de_otro_y_cada_quien_la_suya() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(meseraAna)
        propiedad.value = soloLoMio.copy(canPayAny = true)
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        propiedad.value = soloLoMio.copy(staffId = "ana")
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        propiedad.value = soloLoMio
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(mesaDeAna)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_si_la_reasignan_con_la_pantalla_abierta_la_relectura_del_toque_no_deja_cobrar() = runTest {
        propiedad.value = soloLoMio
        abrirCobrar()
        val yo = OrderStaffSummary(id = "yo", firstName = "Beto")
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaDe(yo), cuentaDe(meseraAna))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(mesaDeAna)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(mesaDeAna)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_si_la_reasignan_la_tarjeta_tampoco_sale() = runTest {
        propiedad.value = soloLoMio
        abrirCobrar()
        val yo = OrderStaffSummary(id = "yo", firstName = "Beto")
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaDe(yo), cuentaDe(meseraAna))
        val viewModel = createViewModel()

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("100.00"))).isNull()

        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(mesaDeAna)
        assertThat(viewModel.state.value.isHandingOffToCard).isFalse()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_sin_cuenta_leida_se_recarga_sola_cuando_el_servidor_vuelve_a_contestar() = runTest {
        // Recorrido del 16-dic: el Wi-Fi avisó primero, la única relectura falló y la pantalla se quedaba hasta «Reintentar».
        letrero.updateState(hasInternet = true, hasServer = false)
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(Result.failure(IOException("sin datos")), cuentaDe(null))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.check).isNull()

        letrero.updateState(hasInternet = true, hasServer = true)

        assertThat(viewModel.state.value.check).isNotNull()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_con_la_cuenta_ya_leida_el_latido_no_la_relee() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(null)
        val viewModel = createViewModel()

        letrero.updateState(hasInternet = true, hasServer = false)
        letrero.updateState(hasInternet = true, hasServer = true)

        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_si_otro_aparato_cambia_esta_cuenta_se_relee_sola() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaDe(null), cuentaDe(null, saldo = "60.00"))
        val viewModel = createViewModel()

        avisosDelSocket.emit(avisoDeOtroAparato("otra"))
        testScheduler.advanceTimeBy(2_000)
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("100.00"))

        avisosDelSocket.emit(avisoDeOtroAparato())
        avisosDelSocket.emit(avisoDeOtroAparato())
        testScheduler.advanceTimeBy(2_000)

        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("60.00"))
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_con_una_tarjeta_entregada_el_aviso_no_relee_la_relee_al_volver() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(null)
        val viewModel = createViewModel()
        viewModel.prepararCobroConTarjeta(BigDecimal("100.00"))!!
        viewModel.cobroConTarjetaEntregado()

        avisosDelSocket.emit(avisoDeOtroAparato())
        testScheduler.advanceTimeBy(2_000)

        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") } // al abrir y al tocar «Tarjeta»
        viewModel.alVolverAlFrente()
        coVerify(exactly = 3) { repository.getOrder(venueId, "orden-1") }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_calcular_el_cambio_cobra_lo_mismo_que_Efectivo_y_lo_recibido_solo_sale_en_el_recibo() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(null)
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        viewModel.setTip("10.00")

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"), recibido = BigDecimal("200"))

        coVerify(exactly = 1) {
            repository.payCash(
                venueId, "orden-1", false, BigDecimal("100.00"), BigDecimal("10.00"), SaldoVisto(BigDecimal("100.00"), version = 1),
            )
        }
        val recibo = viewModel.state.value.cashReceipt!!
        assertThat(recibo.totalAmount).isEqualTo(BigDecimal("110.00"))
        assertThat(recibo.recibido).isEqualTo(BigDecimal("200"))
        assertThat(recibidoYCambio(recibo)).isEqualTo("Recibió \$200.00" to "Cambio \$90.00")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_calcular_el_cambio_con_la_cuenta_cambiada_no_cobra() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaDe(null), cuentaDe(null, saldo = "150.00"))
        val viewModel = createViewModel()

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"), recibido = BigDecimal("200"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.cashReceipt).isNull()
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta \$150.00. Revisa antes de cobrar.")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_si_la_hoja_del_cambio_se_cierra_porque_la_cuenta_cambio_lo_dice_una_vez() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(null, saldo = "60.00")
        val viewModel = createViewModel()

        viewModel.avisarSiCambioLaCuenta(restanteDeLaPantalla = BigDecimal("60.00"))
        assertThat(viewModel.state.value.avisoDelCobro).isNull()

        viewModel.avisarSiCambioLaCuenta(restanteDeLaPantalla = BigDecimal("100.00"))
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo("La cuenta cambió: ahora falta \$60.00. Revisa antes de cobrar.")
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r3_una_relectura_colgada_no_hace_esperar_al_efectivo() = runTest {
        // Codex r3 #1: otra caja cambia la cuenta, la relectura se cuelga y el efectivo esperaba su turno detrás de ella (hasta 25 s).
        abrirCobrar()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (++lecturas == 2) kotlinx.coroutines.delay(25_000)
            cuentaDe(null)
        }
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        avisosDelSocket.emit(avisoDeOtroAparato())
        testScheduler.advanceTimeBy(1_000)
        assertThat(lecturas).isEqualTo(2)

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), any(), any()) }
        assertThat(viewModel.state.value.cashReceipt).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r3_si_el_gerente_le_regresa_la_mesa_los_botones_vuelven_solos() = runTest {
        // Codex r3 #2: reasignar sólo avisa que cambió la MESA, no la cuenta.
        propiedad.value = soloLoMio
        abrirCobrar()
        val yo = OrderStaffSummary(id = "yo", firstName = "Beto")
        coEvery { repository.getOrder(venueId, "orden-1") } returnsMany listOf(cuentaDe(meseraAna), cuentaDe(yo))
        val viewModel = createViewModel()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(mesaDeAna)

        fun cambioLaMesa(mesa: String) =
            SocketEvent.TableStatusChange(type = "", userId = "", role = "", tableId = mesa, venueId = venueId, timestamp = "")
        avisosDelSocket.emit(cambioLaMesa("mesa-2"))
        testScheduler.advanceTimeBy(2_000)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(mesaDeAna)

        avisosDelSocket.emit(cambioLaMesa("mesa-1"))
        testScheduler.advanceTimeBy(2_000)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        viewModel.viewModelScope.cancel()
    }

    /** hz:2c97a6ba:D2: con esto la pregunta «¿Confirmas $X en efectivo?» se vuelve a revisar si otra caja cambia ESTA cuenta. */
    @Test
    fun D2_avisa_que_cambio_esta_cuenta_y_no_la_de_otra_mesa() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(null)
        val viewModel = createViewModel()
        var avisos = 0
        val escucha = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { viewModel.cambiosDeLaCuenta.collect { avisos++ } }
        avisosDelSocket.emit(avisoDeOtroAparato(orden = "orden-2"))
        assertThat(avisos).isEqualTo(0)
        avisosDelSocket.emit(avisoDeOtroAparato())
        assertThat(avisos).isEqualTo(1)
        escucha.cancel()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r3_sin_cuenta_leida_sigue_intentando_sola_y_avisa_una_sola_vez() = runTest {
        // Codex r3 #5: el latido ya contestaba, pero la primera lectura todavía falló: nadie volvía a intentar.
        letrero.updateState(hasInternet = true, hasServer = false)
        abrirCobrar()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (++lecturas < 4) Result.failure(IOException("sin datos")) else cuentaDe(null) }
        val viewModel = createViewModel()
        testScheduler.advanceTimeBy(60_000)
        assertWithMessage("con el SERVIDOR caído no insiste: espera al latido").that(lecturas).isEqualTo(1)

        letrero.updateState(hasInternet = true, hasServer = true)
        assertThat(lecturas).isEqualTo(2)
        viewModel.consumeError(viewModel.state.value.error!!)
        testScheduler.advanceTimeBy(RELECTURA_MS + 1)
        assertThat(lecturas).isEqualTo(3)
        assertWithMessage("el aviso no se repite en cada intento").that(viewModel.state.value.error).isNull()
        assertWithMessage("ni parpadea «Cargando…»").that(viewModel.state.value.isLoading).isFalse()

        testScheduler.advanceTimeBy(RELECTURA_MS + 1)
        assertThat(viewModel.state.value.check).isNotNull()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()
        // Codex r6 #1: los reintentos sólo leen (suben al abrir y al volver el SERVIDOR): la subida de otra mesa retenía el recibo.
        coVerify(exactly = 2) { tableSyncCoordinator.replay(venueId) }
        viewModel.viewModelScope.cancel()
    }

    /** Codex r4: la primera lectura falla, la del aviso recupera la cuenta y otra que ya esperaba su turno se cuelga 25 s. */
    private fun lecturaQueSobraSeCuelga() {
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> Result.failure(IOException("sin datos"))
                2 -> { kotlinx.coroutines.delay(1_000); cuentaDe(null) }
                else -> { kotlinx.coroutines.delay(25_000); cuentaDe(null) }
            }
        }
        cobroEnEfectivoOk()
    }

    @Test
    fun D2b3_r4_el_reintento_solo_que_ya_no_hace_falta_no_se_pone_delante_del_efectivo() = runTest {
        abrirCobrar()
        lecturaQueSobraSeCuelga()
        val viewModel = createViewModel()
        testScheduler.advanceTimeBy(RELECTURA_MS - 1_000)
        avisosDelSocket.emit(avisoDeOtroAparato()) // lee de 4.8 a 5.8 s; el reintento se forma a los 5 s
        testScheduler.advanceTimeBy(2_000)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"))
        testScheduler.advanceTimeBy(RELECTURA_ANTES_DE_COBRAR_MS + 1) // lo más que espera el efectivo (D49)

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r4_la_lectura_al_volver_el_servidor_que_ya_no_hace_falta_tampoco() = runTest {
        letrero.updateState(hasInternet = true, hasServer = false)
        abrirCobrar()
        lecturaQueSobraSeCuelga()
        val viewModel = createViewModel()
        avisosDelSocket.emit(avisoDeOtroAparato())
        testScheduler.advanceTimeBy(1_000)
        letrero.updateState(hasInternet = true, hasServer = true) // la del aviso va en camino
        testScheduler.advanceTimeBy(1_500)
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isNull()

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"))
        testScheduler.advanceTimeBy(RELECTURA_ANTES_DE_COBRAR_MS + 1) // lo más que espera el efectivo (D49)

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r4_la_relectura_tras_una_parte_en_efectivo_no_frena_la_siguiente() = runTest {
        // El toque canceló la lectura del aviso y la pide otra vez al terminar: esa también se cuelga.
        abrirCobrar()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            val n = ++lecturas // 1 abrir · 2 aviso · 3 antes de cobrar $40 · 4 al terminar · 5 antes de cobrar $60
            if (n == 2 || n == 4) kotlinx.coroutines.delay(25_000)
            cuentaDe(null, saldo = if (n < 4) "100.00" else "60.00")
        }
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        avisosDelSocket.emit(avisoDeOtroAparato())
        testScheduler.advanceTimeBy(1_000)
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("40")

        viewModel.payCash(BigDecimal("40.00"), restanteDeLaPantalla = BigDecimal("100.00"))
        assertThat(viewModel.state.value.remaining).isEqualTo(BigDecimal("60.00"))
        viewModel.selectSplitType(CheckoutSplitType.FULLPAYMENT)
        assertWithMessage("la relectura va en camino").that(lecturas).isEqualTo(4)
        viewModel.payCash(BigDecimal("60.00"), restanteDeLaPantalla = BigDecimal("60.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("60.00"), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    /**
     * Codex r5, la regla completa: con los botones prendidos, el toque que cobra cancela CUALQUIER lectura de la cuenta, venga de donde
     * venga (aviso, reintento, la que sigue a un rechazo). Aquí, una que también sube la cola y nunca contesta.
     */
    private fun conUnaLecturaColgada(cuenta: Result<OrderDetail>): TableCheckoutViewModel {
        val nunca = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { if (++lecturas == 2) nunca.await() else cuenta }
        val viewModel = createViewModel()
        viewModel.loadCheck()
        assertThat(lecturas).isEqualTo(2)
        return viewModel
    }

    @Test
    fun D2b3_r5_el_efectivo_no_espera_detras_de_ninguna_lectura() = runTest {
        abrirCobrar()
        cobroEnEfectivoOk()
        val viewModel = conUnaLecturaColgada(cuentaDe(null))

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"))

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r5_la_tarjeta_no_espera_detras_de_ninguna_lectura() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        colaD2(emptyList())
        val viewModel = conUnaLecturaColgada(cuentaD2())

        assertThat(viewModel.prepararCobroConTarjeta(BigDecimal("115.00"))).isNotNull()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r5_cerrar_en_cero_no_espera_detras_de_ninguna_lectura() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal.ZERO))
        coEvery { repository.cerrarEnCero(venueId, "orden-1", any(), any()) } returns cierreRegistrado()
        coEvery { repository.clearTable(venueId, "mesa-1", "orden-1", false) } returns Result.success(Unit)
        val viewModel = conUnaLecturaColgada(regaladaCon("item-1"))

        viewModel.payCash(BigDecimal.ZERO, restanteDeLaPantalla = BigDecimal.ZERO)

        coVerify(exactly = 1) { repository.cerrarEnCero(venueId, "orden-1", any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun D2b3_r5_cancelar_la_lectura_no_corta_la_subida_de_la_cola() = runTest {
        abrirCobrar()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaDe(null)
        cobroEnEfectivoOk()
        val viewModel = createViewModel()
        val sube = CompletableDeferred<Unit>()
        var termino = false
        coEvery { tableSyncCoordinator.replay(any()) } coAnswers { sube.await(); termino = true }
        viewModel.loadCheck()

        viewModel.payCash(BigDecimal("100.00"), restanteDeLaPantalla = BigDecimal("100.00"))
        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("100.00"), any(), any()) }

        sube.complete(Unit)
        assertThat(termino).isTrue()
        viewModel.viewModelScope.cancel()
    }

    // endregion

    // region — hz:d0449812:D1: «Partes iguales» recuerda cuántas personas faltan por pagar

    private fun cuentaEnPartes(falta: String, vararg pagos: OrderDetailPayment) = Result.success(
        OrderDetail(id = "orden-1", total = BigDecimal("300.00"), amountLeft = BigDecimal(falta), payments = pagos.toList()),
    )

    private fun pagoEnPartes(
        id: String,
        estado: String = "COMPLETED",
        forma: String = "EQUALPARTS",
        importe: String = "100.00",
        tipo: String = "REGULAR",
    ) = OrderDetailPayment(id = id, amount = BigDecimal(importe), status = estado, splitType = forma, type = tipo)

    /** Los efectivos que el SERVIDOR ya trae en la cuenta (los guarda como «Cuenta completa»). */
    private val efectivosDeLaMesa = mutableListOf<OrderDetailPayment>()

    /** Mesa de $300 en «Partes iguales» entre [personas], con la cuenta ya leída. */
    private fun mesaEnPartes(personas: Int, falta: String = "300.00"): TableCheckoutViewModel {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", total = BigDecimal(falta)))
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes(falta)
        cobroEnEfectivoOk()
        return createViewModel().apply {
            selectSplitType(CheckoutSplitType.EQUALPARTS)
            setEqualParts(personas)
        }
    }

    /** Cobra en efectivo lo que dice el botón; desde ahí el SERVIDOR contesta lo que de verdad falta. */
    private fun TableCheckoutViewModel.cobraEfectivo(): BigDecimal {
        val importe = chargeableAmount()
        val falta = (state.value.remaining - importe).toPlainString()
        payCash(importe, restanteDeLaPantalla = state.value.remaining)
        coVerify { repository.payCash(venueId, "orden-1", false, importe, any(), any()) }
        efectivosDeLaMesa += pagoEnPartes("efectivo-${efectivosDeLaMesa.size}", forma = "FULLPAYMENT", importe = importe.toPlainString())
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes(falta, *efectivosDeLaMesa.toTypedArray())
        return importe
    }

    @Test
    fun partes_en_efectivo_las_tres_personas_pagan_lo_mismo() = runTest {
        val viewModel = mesaEnPartes(personas = 3)

        val cobrado = List(3) { viewModel.cobraEfectivo() }

        assertThat(cobrado).containsExactly(BigDecimal("100.00"), BigDecimal("100.00"), BigDecimal("100.00"))
        assertThat(viewModel.state.value.tableReleased).isTrue()
    }

    @Test
    fun partes_los_centavos_se_reparten_y_suman_exacto() = runTest {
        val viewModel = mesaEnPartes(personas = 3, falta = "100.00")

        val cobrado = List(3) { viewModel.cobraEfectivo() }

        assertThat(cobrado).containsExactly(BigDecimal("33.34"), BigDecimal("33.33"), BigDecimal("33.33")).inOrder()
        assertThat(cobrado.reduce(BigDecimal::add)).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_una_persona_paga_dos_y_la_ultima_pasa_a_cuenta_completa() = runTest {
        val viewModel = mesaEnPartes(personas = 3)
        viewModel.setEqualPartsPayingFor(2)

        assertThat(viewModel.cobraEfectivo()).isEqualTo(BigDecimal("200.00"))

        // En la Nexgo la tarjeta sólo cobra «Cuenta completa»: la última persona también puede pagar con ella.
        assertThat(viewModel.state.value.splitType).isEqualTo(CheckoutSplitType.FULLPAYMENT)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
        assertThat(tableSession.current()!!.partes).isNull()
    }

    @Test
    fun partes_el_efectivo_guardado_sin_red_tambien_baja() = runTest {
        val viewModel = mesaEnPartes(personas = 4)
        viewModel.onConnectivityChanged(online = false)
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } returns
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))

        assertThat(viewModel.cobraEfectivo()).isEqualTo(BigDecimal("75.00"))

        assertThat(viewModel.state.value.equalParts).isEqualTo(3)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("75.00"))
        assertThat(tableSession.current()!!.partes!!.faltan).isEqualTo(3)
    }

    @Test
    fun partes_un_efectivo_rechazado_no_baja_a_nadie() = runTest {
        val viewModel = mesaEnPartes(personas = 3)
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } returns
            Result.failure(TablesRepository.PayCashRejectedException("El cobro fue rechazado", "INVALID_PAYLOAD"))

        viewModel.payCash(viewModel.chargeableAmount())

        assertThat(viewModel.state.value.equalParts).isEqualTo(3)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    /** Sale la tarjeta por una parte y el mesero vuelve por «Continuar pagando»: la pantalla nace de nuevo. */
    private suspend fun tarjetaDeUnaParteYPantallaNueva(alVolver: Result<OrderDetail>, personas: Int = 3): TableCheckoutViewModel {
        val vieja = mesaEnPartes(personas)
        vieja.prepararCobroConTarjeta(vieja.chargeableAmount())!!
        vieja.cobroConTarjetaEntregado()
        coEvery { repository.getOrder(venueId, "orden-1") } returns alVolver
        vieja.viewModelScope.cancel()
        return createViewModel()
    }

    @Test
    fun partes_tras_una_tarjeta_aprobada_la_pantalla_nueva_sigue_con_los_que_faltan() = runTest {
        val viewModel = tarjetaDeUnaParteYPantallaNueva(cuentaEnPartes("200.00", pagoEnPartes("p1")))

        assertThat(viewModel.state.value.splitType).isEqualTo(CheckoutSplitType.EQUALPARTS)
        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        assertThat(viewModel.state.value.faltanPartes).isTrue()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_tras_una_tarjeta_rechazada_siguen_faltando_las_tres() = runTest {
        val viewModel = tarjetaDeUnaParteYPantallaNueva(cuentaEnPartes("300.00", pagoEnPartes("p1", estado = "FAILED")))

        assertThat(viewModel.state.value.splitType).isEqualTo(CheckoutSplitType.EQUALPARTS)
        assertThat(viewModel.state.value.equalParts).isEqualTo(3)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    /** La pantalla dice «Cuenta completa» con lo que falta: no se sabe cuántas personas quedan, se empieza de cero. */
    private fun assertEmpiezaDeCero(viewModel: TableCheckoutViewModel, falta: String) {
        assertThat(tableSession.current()!!.partes).isNull()
        assertThat(viewModel.state.value.splitType).isEqualTo(CheckoutSplitType.FULLPAYMENT)
        assertThat(viewModel.state.value.faltanPartes).isFalse()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal(falta))
    }

    @Test
    fun partes_si_otra_caja_cobra_y_la_tarjeta_de_esta_se_cancela_se_empieza_de_cero() = runTest {
        // Codex r1 #1: «Cobrando 2» de 4 ($200) cancelada, y otra PAX cobra $100 en partes iguales: no es la tarjeta de aquí.
        val vieja = mesaEnPartes(personas = 4, falta = "400.00")
        vieja.setEqualPartsPayingFor(2)
        vieja.prepararCobroConTarjeta(vieja.chargeableAmount())!!
        vieja.cobroConTarjetaEntregado()
        vieja.viewModelScope.cancel()
        val antes = tableSession.current()!!.partes
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("300.00", pagoEnPartes("otra"))
        assertEmpiezaDeCero(createViewModel(), falta = "300.00")

        // Codex r2 #2: tampoco si el abono de la otra caja es del mismo importe, pero en otra forma.
        tableSession.updatePartes(antes)
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            cuentaEnPartes("200.00", pagoEnPartes("otra", forma = "CUSTOMAMOUNT", importe = "200.00"))
        assertEmpiezaDeCero(createViewModel(), falta = "200.00")
    }

    @Test
    fun partes_una_tarjeta_anterior_igual_no_da_por_buena_la_que_se_cancelo() = runTest {
        // Codex r3 #1: $500 entre 5; entra una tarjeta de $200 por dos, la segunda igual se cancela y otra caja abona $200 de una persona.
        val viewModel = mesaEnPartes(personas = 5, falta = "500.00")
        viewModel.setEqualPartsPayingFor(2)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        val primera = pagoEnPartes("t1", importe = "200.00")
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("300.00", primera)
        viewModel.alVolverAlFrente()
        assertThat(viewModel.state.value.equalParts).isEqualTo(3)

        viewModel.setEqualPartsPayingFor(2)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            cuentaEnPartes("100.00", primera, pagoEnPartes("otra", forma = "CUSTOMAMOUNT", importe = "200.00"))
        viewModel.alVolverAlFrente()

        assertEmpiezaDeCero(viewModel, falta = "100.00")
        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
    }

    @Test
    fun partes_lo_que_corrige_el_mesero_no_se_mueve_cuando_entra_la_tarjeta() = runTest {
        // Codex r5 #1: la tarjeta de $100 se aprobó y todavía se registra; el mesero ve «Faltan por pagar 3» y lo baja él a 2.
        val viewModel = mesaEnPartes(personas = 3)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        viewModel.alVolverAlFrente()
        viewModel.setEqualParts(2)

        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("200.00", pagoEnPartes("t1"))
        val otraVez = createViewModel()

        assertThat(otraVez.state.value.splitType).isEqualTo(CheckoutSplitType.EQUALPARTS)
        assertThat(otraVez.state.value.equalParts).isEqualTo(2)
        assertThat(otraVez.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_menos_con_dos_personas_no_cuenta_como_correccion() = runTest {
        // Codex r6: faltan 2, una tarjeta se registra lento y el mesero toca «−»: el mínimo es 2 y el número no cambia.
        val viewModel = mesaEnPartes(personas = 2, falta = "200.00")
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        viewModel.alVolverAlFrente()
        viewModel.setEqualParts(1)

        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("100.00", pagoEnPartes("t1"))
        val otraVez = createViewModel()

        assertThat(otraVez.state.value.splitType).isEqualTo(CheckoutSplitType.FULLPAYMENT)
        assertThat(otraVez.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_una_tarjeta_que_no_se_intento_no_se_confunde_con_la_de_otra_terminal() = runTest {
        // Codex r5 #2: $600 entre 6, dos salen a pagar $200 con tarjeta y se arrepienten; otra terminal cobra $200 a una persona.
        val viewModel = mesaEnPartes(personas = 6, falta = "600.00")
        viewModel.setEqualPartsPayingFor(2)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        viewModel.cobroConTarjetaNoSeIntento()
        viewModel.alVolverAlFrente()
        assertThat(viewModel.state.value.equalParts).isEqualTo(6)

        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("400.00", pagoEnPartes("otra", importe = "200.00"))

        assertEmpiezaDeCero(createViewModel(), falta = "400.00")
    }

    @Test
    fun partes_el_efectivo_de_un_boton_viejo_no_cobra_por_producto() = runTest {
        // Codex r3 #3: el botón decía «Efectivo $100» en partes y el mesero ya volvió a «Por producto», que también pide $100.
        val viewModel = mesaEnPartes(personas = 3, falta = "300.00")
        viewModel.selectSplitType(CheckoutSplitType.PERPRODUCT)

        viewModel.payCash(BigDecimal("100.00"))

        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isNotNull()
    }

    @Test
    fun partes_con_un_cobro_saliendo_no_se_cambian_las_personas() = runTest {
        // Codex r3 #2 y r4 #2: con la red lenta la revisión tarda; el mesero toca los controles antes de que salga el cobro de $300 por tres.
        val viewModel = mesaEnPartes(personas = 5, falta = "500.00")
        val revision = CompletableDeferred<Unit>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { revision.await(); cuentaEnPartes("500.00") }
        viewModel.setEqualPartsPayingFor(3)
        viewModel.payCash(BigDecimal("300.00"), restanteDeLaPantalla = BigDecimal("500.00"))
        viewModel.setEqualParts(4)
        viewModel.setEqualPartsPayingFor(1)
        revision.complete(Unit)

        coVerify(exactly = 1) { repository.payCash(venueId, "orden-1", false, BigDecimal("300.00"), any(), any()) }
        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_dos_abonos_de_otra_caja_no_dan_por_buena_la_tarjeta_que_se_cancelo() = runTest {
        // Codex r4 #1: $500 entre 5; la tarjeta de $200 por dos se cancela y otra caja cobra $100 en partes y $100 por monto.
        val viewModel = mesaEnPartes(personas = 5, falta = "500.00")
        viewModel.setEqualPartsPayingFor(2)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            cuentaEnPartes("300.00", pagoEnPartes("otra-1"), pagoEnPartes("otra-2", forma = "CUSTOMAMOUNT"))
        viewModel.alVolverAlFrente()

        assertEmpiezaDeCero(viewModel, falta = "300.00")
    }

    @Test
    fun partes_una_devolucion_a_media_cuenta_empieza_de_cero() = runTest {
        // Codex r1 #2: la persona que recibió su dinero vuelve a deber.
        val viewModel = mesaEnPartes(personas = 3)
        viewModel.cobraEfectivo()
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            cuentaEnPartes("300.00", efectivosDeLaMesa.single(), pagoEnPartes("dev", importe = "-100.00", tipo = "REFUND"))

        viewModel.loadCheck()

        assertEmpiezaDeCero(viewModel, falta = "300.00")
    }

    @Test
    fun partes_el_efectivo_que_se_guardaba_al_salir_de_la_pantalla_tambien_baja() = runTest {
        // Codex r1 #3: «atrás» con la respuesta lenta; la cola lo sube igual y la pantalla nueva lo cuenta.
        val vieja = mesaEnPartes(personas = 3)
        coEvery { repository.payCash(venueId, "orden-1", false, any(), any(), any()) } coAnswers { awaitCancellation() }
        vieja.payCash(vieja.chargeableAmount())
        vieja.viewModelScope.cancel()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("200.00", pagoEnPartes("efectivo", forma = "FULLPAYMENT"))

        val nueva = createViewModel()

        assertThat(nueva.state.value.equalParts).isEqualTo(2)
        assertThat(nueva.state.value.faltanPartes).isTrue()
        assertThat(nueva.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    /** Codex r1 #4: con dos por pagar, sale una tarjeta de $50 en «Monto personalizado»; el mesero vuelve a «Cobrar mesa». */
    private suspend fun tarjetaDeOtroMontoYPantallaNueva(entra: Boolean): TableCheckoutViewModel {
        val vieja = mesaEnPartes(personas = 3)
        vieja.cobraEfectivo()
        vieja.loadCheck()
        vieja.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        vieja.setCustomAmountInput("50")
        vieja.prepararCobroConTarjeta(BigDecimal("50"))!!
        vieja.cobroConTarjetaEntregado()
        vieja.viewModelScope.cancel()
        if (entra) {
            coEvery { repository.getOrder(venueId, "orden-1") } returns
                cuentaEnPartes("150.00", efectivosDeLaMesa.single(), pagoEnPartes("t", forma = "CUSTOMAMOUNT", importe = "50.00"))
        }
        return createViewModel()
    }

    @Test
    fun partes_una_tarjeta_de_otro_monto_rechazada_no_borra_la_division() = runTest {
        val viewModel = tarjetaDeOtroMontoYPantallaNueva(entra = false)

        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_una_tarjeta_de_otro_monto_que_si_entra_empieza_de_cero() = runTest {
        assertEmpiezaDeCero(tarjetaDeOtroMontoYPantallaNueva(entra = true), falta = "150.00")
    }

    @Test
    fun partes_cobrar_varias_juntas_suma_lo_mismo_que_una_por_una() = runTest {
        // Codex r1 #6: $100 entre 6, «Cobrando 5»: $83.34 y la última $16.66 (antes $83.35 y $16.65).
        val viewModel = mesaEnPartes(personas = 6, falta = "100.00")
        viewModel.setEqualPartsPayingFor(5)

        assertThat(viewModel.cobraEfectivo()).isEqualTo(BigDecimal("83.34"))
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("16.66"))
    }

    @Test
    fun partes_un_toque_con_el_importe_de_antes_de_cambiar_cobrando_no_cobra() = runTest {
        // Codex r1 #7: el botón decía $100 y «Cobrando» ya subió a 2: ni efectivo ni tarjeta salen con una mezcla de los dos.
        val viewModel = mesaEnPartes(personas = 3)
        val importeDelBoton = viewModel.chargeableAmount()
        val restante = viewModel.state.value.remaining
        viewModel.setEqualPartsPayingFor(2)

        viewModel.payCash(importeDelBoton, restanteDeLaPantalla = restante)
        val tarjeta = viewModel.prepararCobroConTarjeta(importeDelBoton, restanteDeLaPantalla = restante)

        assertThat(tarjeta).isNull()
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.state.value.avisoDelCobro).isEqualTo(DIVISION_CAMBIO)
        assertThat(viewModel.state.value.equalParts).isEqualTo(3)

        // Codex r2 #4: lo mismo al cambiar de forma: el botón decía la parte y ya está en «Monto personalizado» con $50.
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("50")
        assertThat(viewModel.prepararCobroConTarjeta(importeDelBoton, restanteDeLaPantalla = restante)).isNull()
        viewModel.payCash(importeDelBoton, restanteDeLaPantalla = restante)
        coVerify(exactly = 0) { repository.payCash(any(), any(), any(), any(), any(), any()) }
    }

    /** Lo que esta terminal tiene en la cola de la mesa que abrió sin red. Cada efectivo que se cobra se agrega, como la cola de verdad. */
    private val colaDeLaMesa = mutableListOf<SyncIntentEntity>()

    /** Mesa abierta sin red con una ronda de [total], lista para dividirse. */
    private fun mesaSinRedEnPartes(total: String): TableCheckoutViewModel {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val saldo = SaldoDeMesaSinRed(syncOutbox)
        colaDeLaMesa += filaD86("abrir", SyncIntentTypes.OPEN_TABLE, """{"tableId":"mesa-1","localOrderId":"local-1"}""")
        colaDeLaMesa += filaD86("r1", SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[],"valorLocal":$total}""")
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } answers { colaDeLaMesa.toList() }
        coEvery { repository.payCash(venueId, "local-1", true, any(), any(), any()) } coAnswers {
            val centavos = arg<BigDecimal>(3).movePointRight(2).toLong()
            colaDeLaMesa += filaD86("c${colaDeLaMesa.size}", SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":$centavos,"tipCents":0}""")
            Result.success(TablesRepository.PayCashOutcome(paymentId = null, orderNumber = null, queued = true))
        }
        return createViewModel(saldo)
    }

    private fun TableCheckoutViewModel.cobraSinRed() = payCash(chargeableAmount(), restanteDeLaPantalla = state.value.remaining)

    @Test
    fun partes_en_una_mesa_abierta_sin_red_con_un_abono_antes_siguen_al_volver_la_red() = runTest {
        // Codex r2 #1: $400; $100 en otro monto y luego $300 entre 3. Al sincronizar no se olvida que faltan dos.
        val sinRed = mesaSinRedEnPartes("400.00")
        sinRed.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        sinRed.setCustomAmountInput("100")
        sinRed.cobraSinRed()
        sinRed.selectSplitType(CheckoutSplitType.EQUALPARTS)
        sinRed.setEqualParts(3)
        sinRed.cobraSinRed()
        sinRed.loadCheck()
        assertThat(sinRed.state.value.equalParts).isEqualTo(2)
        assertThat(sinRed.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
        sinRed.viewModelScope.cancel()

        colaDeLaMesa.clear()
        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 3)
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            cuentaEnPartes("200.00", pagoEnPartes("e1", forma = "FULLPAYMENT"), pagoEnPartes("e2", forma = "FULLPAYMENT"))
        val conRed = createViewModel()

        assertThat(conRed.state.value.splitType).isEqualTo(CheckoutSplitType.EQUALPARTS)
        assertThat(conRed.state.value.equalParts).isEqualTo(2)
        assertThat(conRed.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_un_efectivo_sin_red_rechazado_y_descartado_empieza_de_cero() = runTest {
        // Codex r2 #3: rechazado, la mesa espera al gerente; descartado, esa persona vuelve a deber.
        val viewModel = mesaSinRedEnPartes("300.00")
        viewModel.selectSplitType(CheckoutSplitType.EQUALPARTS)
        viewModel.setEqualParts(3)
        viewModel.cobraSinRed()
        val cobro = colaDeLaMesa.removeAt(colaDeLaMesa.lastIndex)

        colaDeLaMesa += cobro.copy(status = SyncIntentEntity.STATUS_REJECTED)
        viewModel.loadCheck()
        assertThat(viewModel.state.value.efectivoBloqueadoPor).isEqualTo(MESA_COBRO_POR_REVISAR)

        colaDeLaMesa.removeAt(colaDeLaMesa.lastIndex)
        viewModel.loadCheck()
        assertEmpiezaDeCero(viewModel, falta = "300.00")
    }

    @Test
    fun partes_la_revision_antes_del_lector_no_cuenta_la_tarjeta_que_apenas_va_a_salir() = runTest {
        val viewModel = mesaEnPartes(personas = 3)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount(), restanteDeLaPantalla = viewModel.state.value.remaining)!!
        viewModel.cobroConTarjetaEntregado()

        assertThat(viewModel.revisarAntesDelLector(yaSeIntentoCobrar = false)).isEqualTo(RevisionDelLector.Sigue)

        assertThat(viewModel.state.value.equalParts).isEqualTo(3)
        assertThat(tableSession.current()!!.partes!!.faltan).isEqualTo(3)
    }

    @Test
    fun partes_la_tarjeta_que_sube_despues_se_cuenta_cuando_la_cuenta_la_trae() = runTest {
        val viewModel = tarjetaDeUnaParteYPantallaNueva(cuentaEnPartes("300.00"))
        assertThat(viewModel.state.value.equalParts).isEqualTo(3)

        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("200.00", pagoEnPartes("p1"))
        viewModel.loadCheck()
        assertThat(viewModel.state.value.equalParts).isEqualTo(2)

        // Y una sola vez: releer la misma cuenta no vuelve a bajar, ni tras otra tarjeta igual que se cancela.
        viewModel.loadCheck()
        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        viewModel.alVolverAlFrente()
        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_con_el_atras_del_sistema_la_misma_pantalla_tambien_baja() = runTest {
        val viewModel = mesaEnPartes(personas = 3)
        viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())!!
        viewModel.cobroConTarjetaEntregado()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("200.00", pagoEnPartes("p1"))

        viewModel.alVolverAlFrente()

        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun partes_la_tarjeta_de_la_penultima_deja_la_ultima_en_cuenta_completa() = runTest {
        val viewModel = tarjetaDeUnaParteYPantallaNueva(cuentaEnPartes("150.00", pagoEnPartes("p1", importe = "150.00")), personas = 2)

        assertThat(viewModel.state.value.splitType).isEqualTo(CheckoutSplitType.FULLPAYMENT)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("150.00"))
        assertThat(tableSession.current()!!.partes).isNull()
    }

    @Test
    fun partes_un_cobro_de_otra_forma_las_olvida() = runTest {
        val viewModel = mesaEnPartes(personas = 4)
        viewModel.cobraEfectivo()
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("50")

        viewModel.cobraEfectivo()

        assertThat(tableSession.current()!!.partes).isNull()
        assertThat(viewModel.state.value.faltanPartes).isFalse()
    }

    /** hz:9a3fa1e1:D4 (N86, 23-dic): tras cobrar $200 de una persona, la casilla seguía en 200 y «Efectivo $200.00» listo para otro toque. */
    @Test
    fun D4_el_monto_de_quien_ya_pago_en_efectivo_no_se_queda_para_la_siguiente_persona() = runTest {
        val viewModel = mesaEnPartes(personas = 4)
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("50")

        viewModel.cobraEfectivo()

        assertThat(viewModel.state.value.splitType).isEqualTo(CheckoutSplitType.CUSTOMAMOUNT)
        assertThat(viewModel.state.value.customAmountInput).isEmpty()
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal.ZERO)
    }

    @Test
    fun D4_el_monto_de_la_tarjeta_se_vacia_al_entrar_y_si_la_rechazaron_se_queda() = runTest {
        val viewModel = mesaEnPartes(personas = 4)
        viewModel.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        viewModel.setCustomAmountInput("50")
        suspend fun conTarjeta(queda: String) {
            assertThat(viewModel.prepararCobroConTarjeta(viewModel.chargeableAmount())).isNotNull()
            viewModel.cobroConTarjetaEntregado()
            coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes(queda)
            viewModel.alVolverAlFrente()
        }

        conTarjeta(queda = "300.00")
        assertThat(viewModel.state.value.customAmountInput).isEqualTo("50")

        conTarjeta(queda = "250.00")
        assertThat(viewModel.state.value.customAmountInput).isEmpty()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun partes_lo_que_el_mesero_ajusta_a_mano_manda_sobre_lo_recordado() = runTest {
        val viewModel = mesaEnPartes(personas = 4)
        viewModel.cobraEfectivo()
        viewModel.setEqualParts(2)
        viewModel.loadCheck()

        assertThat(viewModel.state.value.equalParts).isEqualTo(2)
        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("112.50"))

        // Codex r1 #5: y también si vuelve a la cuenta a revisar los productos y toca «Pagar» otra vez.
        viewModel.viewModelScope.cancel()
        assertThat(createViewModel().state.value.equalParts).isEqualTo(2)
    }

    @Test
    fun partes_un_platillo_agregado_a_media_cuenta_lo_reparten_los_que_faltan() = runTest {
        val viewModel = mesaEnPartes(personas = 3)
        viewModel.cobraEfectivo()
        coEvery { repository.getOrder(venueId, "orden-1") } returns cuentaEnPartes("260.00", efectivosDeLaMesa.single())
        viewModel.loadCheck()

        assertThat(viewModel.chargeableAmount()).isEqualTo(BigDecimal("130.00"))
    }

    // endregion
}
