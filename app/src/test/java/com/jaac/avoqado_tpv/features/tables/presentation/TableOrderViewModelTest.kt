package com.jaac.avoqado_tpv.features.tables.presentation

import com.jaac.avoqado_tpv.soltarMain
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS
import com.jaac.avoqado_tpv.features.tables.data.EnvioDeRondas
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.RondaNoGuardadaException
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.model.ActiveStaffMember
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/**
 * `TableOrderScreen` — "Enviar ronda" (Plan C, Task 7). Literal del plan
 * adaptado a la arquitectura REAL ya establecida por Tasks 3-6: el plan
 * mockeaba `api`/`outbox` directo como si el ViewModel los llamara — en este
 * repo esa responsabilidad YA vive en [TablesRepository.addItems] (P1
 * write-ahead, ver su KDoc), así que aquí se mockea [TablesRepository], no
 * sus dependencias internas. Misma cobertura de comportamiento, límite
 * correcto.
 *
 * Cubre lo que pidió el enunciado: una ronda encolada sin red se ve como
 * pendiente (nunca error), propiedad de mesa bloquea a quien no es dueño, y
 * (en [com.jaac.avoqado_tpv.features.tables.data.PendingRoundCartTest]) la
 * aritmética de dinero es `BigDecimal` exacto donde `Double` divergiría.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TableOrderViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val repository = mockk<TablesRepository>()
    private val tableSyncCoordinator = mockk<TableSyncCoordinator>()
    private val syncOutbox = mockk<SyncOutbox>()
    private val preciosCobrados = kotlinx.coroutines.flow.MutableSharedFlow<SyncOutbox.PreciosCobrados>(extraBufferCapacity = 4)
    private val reloj = com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola()
    private val deviceInfoManager = mockk<DeviceInfoManager>()
    private val secureStorage = mockk<SecureStorage>()
    private val networkMonitor = mockk<NetworkMonitor>()
    private val autorizacion = mockk<AutorizacionDeGerente>()
    private val separarCuenta = sinSeparar()
    private val socketManager = mockk<SocketManager>()
    private val conexion = com.jaac.avoqado_tpv.core.util.ConnectionStateManager()
    private val avisosDelSocket = MutableSharedFlow<SocketEvent>()
    private var secuenciaDeLaCola = 0L
    private lateinit var tableSession: TableSession
    private lateinit var pendingCart: PendingRoundCart
    private lateinit var saldoDeMesaSinRed: SaldoDeMesaSinRed
    private lateinit var envioDeRondas: EnvioDeRondas
    private val cambiosDeLaCola = MutableStateFlow(0)
    private lateinit var ownershipFlow: MutableStateFlow<TablesRepository.TableOwnership>

    private val venueId = "venue-1"

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        clearMocks(repository, tableSyncCoordinator, syncOutbox, deviceInfoManager, secureStorage, networkMonitor)

        tableSession = TableSession()
        pendingCart = PendingRoundCart()
        ownershipFlow = MutableStateFlow(TablesRepository.TableOwnership())

        every { deviceInfoManager.getVenueId() } returns venueId
        every { repository.ownership } returns ownershipFlow
        coEvery { tableSyncCoordinator.replay(any()) } returns Unit
        coEvery { syncOutbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
        every { secureStorage.getStaffId() } returns "staff-1"
        every { networkMonitor.isConnected() } returns true
        coEvery { autorizacion.paraCortesia(any(), any(), any()) } returns Autorizacion.NoHaceFalta
        coEvery { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.NoHaceFalta
        every { networkMonitor.networkStateFlow } returns emptyFlow()
        coEvery { syncOutbox.vivasQueMencionan(any(), any()) } returns emptyList()
        coEvery { syncOutbox.porSubir(any()) } returns emptyList()
        coEvery { syncOutbox.separacionesQueMencionan(any(), any()) } returns emptyList()
        coEvery { repository.esperaSuSeparacion(any(), any()) } returns false
        coEvery { syncOutbox.aperturasConfirmadasQueMencionan(any(), any()) } returns emptyList()
        coEvery { syncOutbox.aperturasConfirmadasConResultado(any(), any()) } returns emptyList()
        coEvery { syncOutbox.confirmadasConCuentaAparte(any(), any()) } returns emptyList()
        every { syncOutbox.observarCambios(any()) } returns cambiosDeLaCola
        every { syncOutbox.reloj } returns reloj
        every { syncOutbox.preciosCobrados } returns preciosCobrados
        every { socketManager.events } returns avisosDelSocket
        coEvery { syncOutbox.ultimaSecuencia(any()) } coAnswers { secuenciaDeLaCola }
        coEvery { syncOutbox.dismissRejected(any(), any()) } returns true
        saldoDeMesaSinRed = SaldoDeMesaSinRed(syncOutbox)
        envioDeRondas = EnvioDeRondas(pendingCart, tableSession, repository, syncOutbox)
    }

    @After
    fun tearDown() {
        soltarMain()
    }

    private fun createViewModel(): TableOrderViewModel = TableOrderViewModel(
        repository = repository,
        tableSession = tableSession,
        pendingCart = pendingCart,
        tableSyncCoordinator = tableSyncCoordinator,
        syncOutbox = syncOutbox,
        deviceInfoManager = deviceInfoManager,
        secureStorage = secureStorage,
        networkMonitor = networkMonitor,
        autorizacionDeGerente = autorizacion,
        saldoDeMesaSinRed = saldoDeMesaSinRed,
        envioDeRondas = envioDeRondas,
        socketManager = socketManager,
        connectionStateManager = conexion,
        separarCuenta = separarCuenta,
        ponAutomaticos = mockk(),
    ).apply { alVolverAlFrente() } // la pantalla al frente

    // region — D1 (hz:163ad26c:D1): la pantalla de la mesa se entera de lo que OTRO aparato le hace a la cuenta

    /**
     * hz:80ad6cb1:D2 (visto en la N86, 12-dic): el descuento o el abono puestos en «Cobrar» de ESTA terminal no llegan por el aviso
     * del SERVIDOR (no le avisa a quien hizo el cambio): al regresar de «Cobrar», la cuenta se relee una vez, sin reproducir la cola.
     */
    @Test
    fun D2_al_regresar_de_Cobrar_la_cuenta_se_relee_con_el_descuento_puesto_ahi() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            val total = if (++lecturas == 1) "90.00" else "81.00"
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal(total), amountLeft = BigDecimal(total)))
        }
        val vm = createViewModel()

        vm.alIrACobrar()
        vm.alVolverAlFrente() // regresa de «Cobrar», donde se puso un 10 %

        assertThat(vm.check.value?.total).isEqualTo(BigDecimal("81.00"))
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
        coVerify(exactly = 1) { tableSyncCoordinator.replay(any()) } // sólo la carga al entrar
    }

    /**
     * hz:80ad6cb1:D2 (Codex r5 #2 y #3): volver al frente SIN haber ido a «Cobrar» (del menú de productos, o de otra app con
     * «Editar detalles» abierto) no relee: una lectura de más podía pisar la versión de una ronda recién mandada o el borrador
     * del nombre de la cuenta.
     */
    @Test
    fun D2_volver_al_frente_sin_pasar_por_Cobrar_no_relee() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("90.00"), amountLeft = BigDecimal("90.00")))
        val vm = createViewModel()

        vm.alVolverAlFrente() // la primera vez al frente
        vm.alVolverAlFrente() // regresa del menú de productos o de otra app
        vm.alIrACobrar()
        vm.alVolverAlFrente() // regresa de «Cobrar»: relee una vez
        vm.alVolverAlFrente() // otra vez al frente sin «Cobrar»: no

        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    /**
     * hz:80ad6cb1:D2 (Codex r5 #1 y r6): si la relectura al regresar de «Cobrar» falla, se queda lo último que se sabía, como
     * cualquier relectura de esta pantalla, sin un reintento propio (abría carreras con el aviso y la relectura de D86).
     */
    @Test
    fun D2_si_la_relectura_al_regresar_de_Cobrar_falla_se_queda_lo_ultimo_sin_reintento_propio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (++lecturas == 1) {
                Result.success(OrderDetail(id = "orden-1", total = BigDecimal("90.00"), amountLeft = BigDecimal("90.00")))
            } else {
                Result.failure(java.net.SocketTimeoutException("el SERVIDOR no contestó"))
            }
        }
        val vm = createViewModel()

        vm.alIrACobrar()
        vm.alVolverAlFrente()
        advanceTimeBy(RELECTURA_MS * 3)

        assertThat(vm.check.value?.total).isEqualTo(BigDecimal("90.00"))
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    /**
     * hz:80ad6cb1:D2 (Codex b-r4 #3): una lectura que falla calcula «Efectivo por confirmar» contra la cuenta de $115 que se ve;
     * mientras lee la cola, otra lectura pinta la cuenta que ya trae el abono. El cálculo viejo no cae sobre la nueva (restaba dos veces).
     */
    @Test
    fun D2_el_calculo_de_una_lectura_fallida_no_cae_sobre_la_cuenta_que_otra_pinto_mientras() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("115.00"))
        val sinAbono = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00"), tarjeta = tarjeta)
        val conAbono = sinAbono.copy(
            paidAmount = BigDecimal("50.00"),
            amountLeft = BigDecimal("65.00"),
            payments = listOf(
                com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment(
                    id = "p1", amount = BigDecimal("50.00"), status = "COMPLETED", idempotencyKey = "c1", type = "REGULAR",
                ),
            ),
        )
        val lenta = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> Result.success(sinAbono)
                2 -> lenta.await()
                else -> Result.failure(java.io.IOException("sin red"))
            }
        }
        val subido = SyncIntentEntity(
            id = "c1", venueId = venueId, seq = 1, type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"orden-1","amountCents":5000,"tipCents":0}""",
            status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"orderId":"orden-1"}""",
        )
        val colaLenta = CompletableDeferred<Unit>()
        var leidas = 0
        coEvery { syncOutbox.leer(venueId, "c1") } coAnswers {
            if (++leidas == 1) colaLenta.await()
            subido
        }
        val vm = createViewModel() // lectura 1: $115
        reloj.alSalir("c1") // «Cobrar» cobró $50 con red (la cola lo confirmó)

        vm.loadCheck() // lectura 2: lenta, ya trae el abono
        vm.loadCheck() // lectura 3: falla y calcula contra la de $115 (se queda leyendo la cola)
        lenta.complete(Result.success(conAbono)) // la 2 pinta «Ya pagado −$50»
        colaLenta.complete(Unit) // la 3 termina su cálculo

        assertThat(vm.check.value?.amountLeft).isEqualTo(BigDecimal("65.00"))
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("0")
    }

    /**
     * hz:80ad6cb1:D2 (Codex b-r5 #3): dos relecturas fallidas sobre la misma cuenta. La primera vio el abono en la cola y se quedó
     * leyendo; el SERVIDOR lo rechazó y la segunda quitó el renglón. La primera, al terminar tarde, no vuelve a ponerlo.
     */
    @Test
    fun D2_una_relectura_fallida_vieja_no_vuelve_a_poner_un_abono_rechazado() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("115.00"))
        val cuenta = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00"), tarjeta = tarjeta)
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (++lecturas == 1) Result.success(cuenta) else Result.failure(java.io.IOException("sin red"))
        }
        val pendiente = SyncIntentEntity(
            id = "c1", venueId = venueId, seq = 1, type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"orden-1","amountCents":5000,"tipCents":0}""",
        )
        val rechazado = pendiente.copy(status = SyncIntentEntity.STATUS_REJECTED)
        var cola = listOf(pendiente)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } coAnswers { cola }
        val colaLenta = CompletableDeferred<Unit>()
        var leidas = 0
        coEvery { syncOutbox.leer(venueId, "c1") } coAnswers {
            when (++leidas) {
                1 -> pendiente // la carga al entrar
                2 -> { colaLenta.await(); pendiente } // la relectura vieja: vio el abono pendiente
                else -> rechazado
            }
        }
        val vm = createViewModel()
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")

        vm.loadCheck() // relectura vieja: falla y se queda leyendo la cola
        cola = listOf(rechazado) // el SERVIDOR rechazó el abono
        vm.loadCheck() // relectura nueva: falla y quita el renglón
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("0")
        colaLenta.complete(Unit) // la vieja termina tarde

        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("0")
    }

    /**
     * hz:80ad6cb1:D2 (Codex b-r6 #2): una lectura buena llega con los MISMOS datos (la pantalla conserva el objeto de antes) y ya sabe
     * que el abono se rechazó; una fallida que empezó después y vio el abono pendiente termina tarde: no lo vuelve a poner.
     */
    @Test
    fun D2_una_relectura_fallida_no_pisa_una_pintada_con_los_mismos_datos() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("115.00"))
        val cuenta = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00"), tarjeta = tarjeta)
        val lenta = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> Result.success(cuenta)
                2 -> lenta.await()
                else -> Result.failure(java.io.IOException("sin red"))
            }
        }
        val pendiente = SyncIntentEntity(
            id = "c1", venueId = venueId, seq = 1, type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"orden-1","amountCents":5000,"tipCents":0}""",
        )
        val rechazado = pendiente.copy(status = SyncIntentEntity.STATUS_REJECTED)
        var cola = listOf(pendiente)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } coAnswers { cola }
        val colaLenta = CompletableDeferred<Unit>()
        var leidas = 0
        coEvery { syncOutbox.leer(venueId, "c1") } coAnswers {
            when (++leidas) {
                1 -> pendiente
                2 -> { colaLenta.await(); pendiente } // la fallida: vio el abono pendiente
                else -> rechazado
            }
        }
        val vm = createViewModel()
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")

        vm.loadCheck() // lectura buena, lenta
        vm.loadCheck() // lectura fallida, se queda leyendo la cola
        cola = listOf(rechazado)
        lenta.complete(Result.success(cuenta.copy())) // pinta los mismos datos y ya no cuenta el abono rechazado
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("0")
        colaLenta.complete(Unit)

        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("0")
    }

    /**
     * hz:80ad6cb1:D2 (Codex b-r7 #2, paso C): una lectura buena lenta y una que falla; mientras, el SERVIDOR rechaza el abono de $50. Con
     * las lecturas una a la vez, la buena saca el renglón al terminar (ya rechazado: nada) y la fallida no lo vuelve a poner.
     */
    @Test
    fun D2_una_lectura_buena_lenta_no_vuelve_a_restar_un_abono_que_rechazaron() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("115.00"))
        val cuenta = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00"), tarjeta = tarjeta)
        val lenta = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> Result.success(cuenta)
                2 -> lenta.await()
                else -> Result.failure(java.io.IOException("sin red"))
            }
        }
        val pendiente = SyncIntentEntity(
            id = "c1", venueId = venueId, seq = 1, type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"orden-1","amountCents":5000,"tipCents":0}""",
        )
        var cola = listOf(pendiente)
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } coAnswers { cola }
        coEvery { syncOutbox.leer(venueId, "c1") } coAnswers { cola.firstOrNull() }
        val vm = createViewModel()
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")

        vm.loadCheck() // la buena, lenta
        vm.loadCheck() // la que va a fallar: espera turno
        cola = listOf(pendiente.copy(status = SyncIntentEntity.STATUS_REJECTED))
        reloj.alSalir("c1") // el SERVIDOR lo rechaza
        lenta.complete(Result.success(cuenta.copy()))

        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("0")
    }

    /**
     * hz:80ad6cb1:D2 (paso C, Codex c-r1 #3): la MESERA abre la cuenta aparte y, mientras se lee, el SERVIDOR confirma EN ELLA un abono de
     * $50 de esta terminal. La cuenta aparte abre con «Efectivo por confirmar −$50.00», no con los $89 completos.
     */
    @Test
    fun D2_el_efectivo_confirmado_en_la_cuenta_aparte_mientras_se_abre_sale_por_confirmar() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("89.00"))
        val efectivo = SyncIntentEntity(
            id = "c1", venueId = venueId, seq = 3, type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"O1","amountCents":5000,"tipCents":0}""",
            status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"orderId":"O1","cuentaAparte":{"orderId":"O2"}}""",
        )
        coEvery { syncOutbox.leer(venueId, "c1") } returns efectivo
        val relectura = CompletableDeferred<Result<OrderDetail>>()
        var lecturasDeO2 = 0
        coEvery { repository.getOrder(venueId, "O2") } coAnswers {
            if (++lecturasDeO2 == 1) {
                reloj.alSalir("c1") // la cola lo confirma, en la cuenta aparte, mientras se lee
                Result.success(cuentaAparteLeida().copy(tarjeta = tarjeta))
            } else {
                relectura.await()
            }
        }
        val vm = createViewModel()

        vm.abrirCuentaAparte()

        assertThat(tableSession.current()?.orderId).isEqualTo("O2")
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")
        relectura.complete(Result.failure(java.io.IOException("sin red")))
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")
    }

    /**
     * hz:80ad6cb1:D2 (Codex c-r2 #5): la MESERA toca «Abrir cuenta aparte» y la cola no se puede leer para su «Efectivo por confirmar»:
     * no se abre con un cero que no se sabe; se queda en la cobrada, lo dice y el aviso queda para volver a intentar.
     */
    @Test
    fun D2_con_la_cola_ilegible_la_cuenta_aparte_no_se_abre() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("89.00"))
        coEvery { repository.getOrder(venueId, "O2") } returns Result.success(cuentaAparteLeida().copy(tarjeta = tarjeta))
        coEvery { syncOutbox.aperturasConfirmadasConResultado(venueId, "O2") } throws IllegalStateException("cola ilegible")
        val vm = createViewModel()

        vm.abrirCuentaAparte()

        assertThat(tableSession.current()?.orderId).isEqualTo("O1")
        assertThat(vm.error.value).isEqualTo(TableOrderViewModel.NO_SE_ABRIO_LA_CUENTA_APARTE)
        assertThat(vm.cuentaAparte.value?.orderId).isEqualTo("O2")
    }

    /** hz:80ad6cb1:D2 (Codex b-r6 #3): con la cola ilegible, una lectura buena no esconde el abono que ya se veía. */
    @Test
    fun D2_con_la_cola_ilegible_la_lectura_buena_no_esconde_el_abono_que_se_veia() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("150.00"))
        val cuenta = OrderDetail(id = "orden-1", total = BigDecimal("150.00"), amountLeft = BigDecimal("115.00"), tarjeta = tarjeta)
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            if (++lecturas == 1) Result.success(cuenta) else Result.success(cuenta.copy(orderNumber = "otra lectura"))
        }
        val pendiente = SyncIntentEntity(
            id = "c1", venueId = venueId, seq = 1, type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"orden-1","amountCents":5000,"tipCents":0}""",
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns listOf(pendiente)
        coEvery { syncOutbox.leer(venueId, "c1") } returns pendiente
        val vm = createViewModel()
        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")

        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } throws java.io.IOException("la cola no se pudo leer")
        vm.loadCheck()

        assertThat(vm.efectivoPorConfirmar.value).isEqualToIgnoringScale("50.00")
        assertThat(vm.check.value).isSameInstanceAs(cuenta)
    }

    /**
     * hz:80ad6cb1:D2 (Codex c-r3 #3): la MESERA entra a la mesa y la cola no se puede leer: no se sabe qué efectivo propio le falta a la
     * lectura. Sale «No se pudo cargar la cuenta» con «Reintentar», nunca «Pagar · $115.00» sin restar ese efectivo.
     */
    @Test
    fun D2_en_la_primera_entrada_con_la_cola_ilegible_la_cuenta_no_se_pinta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(total = BigDecimal("115.00"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00"), tarjeta = tarjeta))
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } throws java.io.IOException("la cola no se pudo leer")

        val vm = createViewModel()

        assertThat(vm.check.value).isNull()
        assertThat(vm.checkLoadFailed.value).isTrue()
    }

    /**
     * Otra caja abona $40 a la cuenta de $118 con la pantalla de la mesa abierta en la TPV. Antes la pantalla no se enteraba
     * hasta salir y volver: «Pagar» decía $118 mientras «Cobrar» decía $78. El aviso del SERVIDOR de ESA orden la relee sola,
     * sin reproducir la cola (la reproduce el trabajador; reproducirla desde un aviso puede dar vueltas, D86 r8).
     */
    @Test
    fun D1_un_abono_de_otro_aparato_a_esta_cuenta_la_relee_sola() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            val restante = if (++lecturas == 1) "118.00" else "78.00"
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("118.00"), amountLeft = BigDecimal(restante)))
        }
        val vm = createViewModel()
        assertThat(vm.check.value?.amountLeft).isEqualTo(BigDecimal("118.00"))

        avisosDelSocket.emit(
            SocketEvent.PaymentCompleted(paymentId = "p1", amount = 4000, currency = "MXN", tableId = "mesa-1", orderId = "orden-1", venueId = venueId, timestamp = ""),
        )
        advanceTimeBy(801)

        assertThat(vm.check.value?.amountLeft).isEqualTo(BigDecimal("78.00"))
        coVerify(exactly = 1) { tableSyncCoordinator.replay(any()) } // sólo la carga al entrar
    }

    @Test
    fun D1_una_ronda_de_otro_aparato_a_esta_cuenta_la_relee_sola() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val vm = createViewModel()

        avisosDelSocket.emit(
            SocketEvent.OrderUpdated(orderId = "orden-1", venueId = venueId, tableId = "mesa-1", status = null, items = null, total = null, timestamp = ""),
        )
        advanceTimeBy(801)

        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    @Test
    fun D1_el_aviso_de_otra_cuenta_no_la_relee() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val vm = createViewModel()

        avisosDelSocket.emit(
            SocketEvent.OrderUpdated(orderId = "otra", venueId = venueId, tableId = "mesa-2", status = null, items = null, total = null, timestamp = ""),
        )
        advanceTimeBy(801)

        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }
    }

    /**
     * D1 (Codex D88-D90 r6): la ronda propia relee (A) y su aviso del SERVIDOR relee otra vez (B). Si B fallaba después, la
     * guarda vieja («la que empezó al último manda») tiraba A, que traía la cuenta buena: la pantalla se quedaba atrasada.
     */
    @Test
    fun D1_la_lectura_buena_no_se_tira_si_la_del_aviso_falla_despues() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val lecturaA = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> Result.success(OrderDetail(id = "orden-1", amountLeft = BigDecimal("118.00")))
                2 -> lecturaA.await()
                else -> Result.failure(java.io.IOException("sin red"))
            }
        }
        val vm = createViewModel()

        vm.loadCheck() // A
        avisosDelSocket.emit(
            SocketEvent.OrderUpdated(orderId = "orden-1", venueId = venueId, tableId = "mesa-1", status = null, items = null, total = null, timestamp = ""),
        )
        advanceTimeBy(801) // B: falla
        lecturaA.complete(Result.success(OrderDetail(id = "orden-1", amountLeft = BigDecimal("78.00"))))

        assertThat(vm.check.value?.amountLeft).isEqualTo(BigDecimal("78.00"))
        assertThat(vm.isLoadingCheck.value).isFalse()
    }

    /**
     * D1 (Codex D88-D90 r7): A pide la cuenta; mientras viaja, se manda una ronda sin red («Por sincronizar»), la del aviso (B)
     * falla y el trabajador sube la ronda. A vuelve con la cuenta de ANTES de la ronda: puede pintarse, pero no puede quitar
     * «Por sincronizar» ni dejar de releer (las dos revisiones de la cola la ven vacía: nació y subió en medio).
     */
    @Test
    fun D1_una_lectura_anterior_a_una_ronda_propia_no_quita_por_sincronizar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val lecturaA = CompletableDeferred<Result<OrderDetail>>()
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            when (++lecturas) {
                1 -> Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00")))
                2 -> lecturaA.await()
                3 -> Result.failure(java.io.IOException("sin red"))
                else -> Result.success(OrderDetail(id = "orden-1", total = BigDecimal("140.00")))
            }
        }
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "pending-0", productId = "prod-1", quantity = 1))))
        val vm = createViewModel()

        vm.loadCheck() // A
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("40.00"))
        vm.sendRound()
        secuenciaDeLaCola = 1L // la ronda entró a la cola
        assertThat(vm.queuedLines.value).hasSize(1)
        avisosDelSocket.emit(
            SocketEvent.OrderUpdated(orderId = "orden-1", venueId = venueId, tableId = "mesa-1", status = null, items = null, total = null, timestamp = ""),
        )
        advanceTimeBy(801) // B: falla
        lecturaA.complete(Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"))))

        assertThat(vm.queuedLines.value).hasSize(1)
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(vm.check.value?.total).isEqualTo(BigDecimal("140.00"))
        assertThat(vm.queuedLines.value).isEmpty()
    }

    /** D1 (Codex D88-D90 r6): A espera la cola y pide DESPUÉS que B (la del aviso, sin cola): la respuesta de A sí pinta. */
    @Test
    fun D1_la_lectura_que_espera_la_cola_y_pide_despues_si_pinta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val colaDeA = CompletableDeferred<Unit>()
        var replays = 0
        coEvery { tableSyncCoordinator.replay(any()) } coAnswers { if (++replays == 2) colaDeA.await() }
        var lecturas = 0
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers {
            val restante = if (++lecturas <= 2) "118.00" else "78.00"
            Result.success(OrderDetail(id = "orden-1", amountLeft = BigDecimal(restante)))
        }
        val vm = createViewModel()

        vm.loadCheck() // A: espera la cola
        avisosDelSocket.emit(
            SocketEvent.OrderUpdated(orderId = "orden-1", venueId = venueId, tableId = "mesa-1", status = null, items = null, total = null, timestamp = ""),
        )
        advanceTimeBy(801) // B: pide y pinta $118
        assertThat(vm.check.value?.amountLeft).isEqualTo(BigDecimal("118.00"))

        colaDeA.complete(Unit) // A: pide después y trae $78
        assertThat(vm.check.value?.amountLeft).isEqualTo(BigDecimal("78.00"))
    }

    // endregion

    // region — D85: una lectura de la cuenta nunca cambia la mesa de la sesión (Codex r5: se quitó corregirMesa)

    @Test
    fun D85_una_lectura_que_llega_despues_de_mover_mesa_no_regresa_la_sesion_a_la_mesa_vieja() = runTest {
        // Codex r3 #1: el getOrder de B sale con la sesión en M8; el cajero mueve B a M9 y se confirma; después llega la
        // lectura vieja (M8). La sesión se queda en M9.
        tableSession.start(TableSession.Active(tableId = "m8", tableNumber = "M8", orderId = "b", version = 3))
        val lectura = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "b") } coAnswers { lectura.await() }
        coEvery { repository.moveOrder(venueId, "b", false, "m9") } returns
            Result.success(TablesRepository.MoveOutcome(queued = false, targetTableId = "m9", version = 4))
        val viewModel = createViewModel()

        viewModel.moveOrder(DiningTable(id = "m9", number = "M9", status = "AVAILABLE"))
        lectura.complete(Result.success(OrderDetail(id = "b", version = 3, tableId = "m8", tableName = "Mesa M8")))

        assertThat(tableSession.current()?.tableId).isEqualTo("m9")
    }

    // endregion

    // region — enviar ronda sin red: se ve como pendiente, NUNCA error

    @Test
    fun enviar_ronda_sin_red_encola_ADD_ITEMS_y_la_ronda_se_ve_como_pendiente() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 3))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        // TablesRepository.addItems YA encola internamente cuando no hay red
        // (P1 write-ahead) y regresa éxito con el OrderDetail OPTIMISTA — este
        // es el contrato documentado que TableOrderViewModel usa para
        // distinguir "se envió online" de "se encoló": TablesRepository.wasQueuedOffline().
        coEvery { repository.addItems(venueId, "orden-1", any(), 3, any(), any()) } returns Result.success(
            OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "pending-0", productId = "prod-1", quantity = 1))),
        )

        viewModel.sendRound()

        assertThat(viewModel.pendingLines.value).isEmpty()
        assertThat(viewModel.queuedLines.value).hasSize(1)
        assertThat(viewModel.queuedLines.value.first().productId).isEqualTo("prod-1")
        assertThat(viewModel.error.value).isNull() // NO es un error
        assertThat(viewModel.notice.value).contains("Sin conexión")
        coVerify(exactly = 1) { repository.addItems(venueId, "orden-1", any(), 3, any(), any()) }
    }

    // endregion

    // region — lo que el mesero agrega MIENTRAS se envía la ronda no se borra (QA de variantes, 20-oct)

    @Test
    fun lo_que_se_agrega_mientras_se_envia_la_ronda_se_queda_en_el_carrito() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 3))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
        val servidor = CompletableDeferred<Unit>()
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } coAnswers {
            servidor.await()
            Result.success(OrderDetail(id = "orden-1", version = 4))
        }

        viewModel.sendRound() // envío lento: el server no contesta todavía
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00")) // otro café: se suma a la línea en vuelo
        pendingCart.addSimple(productId = "prod-2", name = "Agua", unitPrice = BigDecimal("20.00"))
        servidor.complete(Unit)

        // Se quita SÓLO lo que se mandó (1 café); el segundo café y el agua esperan la siguiente ronda.
        assertThat(viewModel.pendingLines.value.map { it.productId to it.quantity })
            .containsExactly("prod-1" to 1, "prod-2" to 1)
        coVerify(exactly = 1) { repository.addItems(venueId, "orden-1", match { it.size == 1 && it.first().quantity == 1 }, any(), any(), any()) }
    }

    @Test
    fun el_cafe_de_mas_mandado_en_otra_ronda_sin_red_no_repite_la_llave_de_la_lista() = runTest {
        // Codex r1: lo que queda de una línea en vuelo conservaba su lineId; al encolarse también, «Por sincronizar»
        // tenía dos renglones con la misma llave y la LazyColumn truena (`queued-<lineId>`).
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 3))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
        val servidor = CompletableDeferred<Unit>()
        val encolada = OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "pending-0", productId = "prod-1", quantity = 1)))
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } coAnswers { servidor.await(); Result.success(encolada) }

        viewModel.sendRound()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
        servidor.complete(Unit)
        viewModel.sendRound() // el café de más, también sin red

        assertThat(viewModel.queuedLines.value.map { it.quantity }).containsExactly(1, 1)
        assertThat(viewModel.queuedLines.value.map { it.lineId }.distinct()).hasSize(2)
        assertThat(viewModel.pendingLines.value).isEmpty()
    }

    @Test
    fun sesion_provisional_lo_que_se_agrega_mientras_se_encola_la_ronda_se_queda_en_el_carrito() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-uuid-123")
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
        val disco = CompletableDeferred<Unit>()
        coEvery { syncOutbox.enqueue(any(), any(), any(), any()) } coAnswers { disco.await(); "intent-id" }

        viewModel.sendRound()
        pendingCart.addSimple(productId = "prod-2", name = "Agua", unitPrice = BigDecimal("20.00"))
        disco.complete(Unit)

        assertThat(viewModel.pendingLines.value.map { it.productId }).containsExactly("prod-2")
        assertThat(viewModel.queuedLines.value.map { it.productId }).containsExactly("prod-1")
    }

    // endregion

    // region — 409 VERSION_CONFLICT: recarga la cuenta y avisa, sin perder el carrito

    @Test
    fun un_VERSION_CONFLICT_recarga_la_cuenta_y_avisa_sin_perder_el_carrito() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        // El init() de la ViewModel YA dispara un loadCheck() que llama a
        // getOrder y actualiza tableSession.version al valor que regrese este
        // mock — por eso `addItems` abajo matchea la version con any(), no un
        // literal: fijarla en 3 acopla el test al orden interno de llamadas.
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 4))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.failure(BackendHttpException(statusCode = 409, message = "version conflict"))

        viewModel.sendRound()

        assertThat(viewModel.notice.value).contains("cambió")
        assertThat(viewModel.error.value).isNull()
        // El carrito NO se pierde — el mesero reintenta tras ver la cuenta fresca.
        assertThat(viewModel.pendingLines.value).hasSize(1)
        coVerify(atLeast = 1) { repository.getOrder(venueId, "orden-1") } // la del init() + la del reintento
    }

    // endregion

    // region — checkLoadFailed (Mesa M1, cmsds40wp000cc9ixmm8u71f4, bug real en vivo):
    // la carga INICIAL de la cuenta fallando (blip de red, timeout, 500) dejaba
    // `check == null` sin ninguna señal — la pantalla no podía distinguir
    // "cuenta vacía" de "no se pudo cargar" y mostraba "Todavía no hay nada en
    // esta cuenta" sobre una orden con 3 artículos y $199.00 reales en el
    // server. Ver KDoc de TableOrderViewModel.checkLoadFailed.

    @Test
    fun getOrder_falla_por_red_en_la_carga_inicial_enciende_checkLoadFailed_sin_marcar_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(java.io.IOException("blip de red"))

        val viewModel = createViewModel()

        // "Sin red NO es un error" (regla de oro offline) — pero la pantalla
        // SÍ necesita saber que la carga falló para no disfrazarlo de "cuenta
        // vacía" (ver resolveTableOrderBodyState).
        assertThat(viewModel.checkLoadFailed.value).isTrue()
        assertThat(viewModel.error.value).isNull()
        assertThat(viewModel.check.value).isNull()
    }

    @Test
    fun getOrder_falla_por_error_de_servidor_en_la_carga_inicial_enciende_checkLoadFailed_Y_mantiene_el_error_toast() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.failure(BackendHttpException(statusCode = 500, message = "boom"))

        val viewModel = createViewModel()

        assertThat(viewModel.checkLoadFailed.value).isTrue()
        assertThat(viewModel.error.value).isNotNull() // el toast de error existente se conserva
        assertThat(viewModel.check.value).isNull()
    }

    @Test
    fun getOrder_exitoso_apaga_checkLoadFailed_y_puebla_el_cheque_con_sus_items() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(
                id = "orden-1",
                total = BigDecimal("199"),
                items = listOf(OrderDetailItem(id = "i1", productName = "Coca-Cola 600ml", quantity = 1, total = BigDecimal("25"))),
            ),
        )

        val viewModel = createViewModel()

        assertThat(viewModel.checkLoadFailed.value).isFalse()
        assertThat(viewModel.check.value?.items).hasSize(1)
    }

    @Test
    fun un_refresh_fallido_sobre_una_cuenta_YA_cargada_NO_enciende_checkLoadFailed_ni_la_borra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        val loaded = OrderDetail(id = "orden-1", total = BigDecimal("199"), items = listOf(OrderDetailItem(id = "i1", quantity = 1)))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(loaded)
        val viewModel = createViewModel()
        assertThat(viewModel.check.value).isNotNull()

        // Un refresco posterior (p.ej. tras un 409) falla — la cuenta YA
        // visible no debe reemplazarse por la pantalla de "no se pudo cargar".
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(java.io.IOException("blip de red"))
        viewModel.loadCheck()

        assertThat(viewModel.checkLoadFailed.value).isFalse()
        assertThat(viewModel.check.value).isEqualTo(loaded)
    }

    // endregion

    // region — sesión provisional (mesa abierta offline): NUNCA llama TablesRepository.addItems

    @Test
    fun sesion_provisional_rutea_por_el_outbox_directo_nunca_por_repository_addItems() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-uuid-123")
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        viewModel.sendRound()

        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { syncOutbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) }
        assertThat(viewModel.pendingLines.value).isEmpty()
        assertThat(viewModel.queuedLines.value).hasSize(1)
        assertThat(viewModel.error.value).isNull()
    }

    /** hz:nube0000:na9926fa: «Ronda enviada a cocina» no lo tapa, dos rondas que suben juntas se dicen juntas, y lo de otra mesa no sale aquí. */
    @Test
    fun el_precio_que_cobro_el_servidor_se_dice_solo_en_la_cuenta_que_se_ve() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        fun cobro(cuenta: String, producto: String) = SyncOutbox.PreciosCobrados(
            cuenta, listOf(com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio(producto, producto, null, 2000, 1500)),
        )

        preciosCobrados.emit(cobro("otra-mesa", "Té"))
        assertThat(viewModel.avisoDePrecio.value).isNull()
        preciosCobrados.emit(cobro("orden-1", "Café"))
        repeat(2) { preciosCobrados.emit(cobro("orden-1", "Pan")) } // confirmada por la red y por la cola

        val aviso = "Café bajó de precio: ahora cuesta $15.00.\nPan bajó de precio: ahora cuesta $15.00."
        assertThat(viewModel.avisoDePrecio.value).isEqualTo(aviso)
        viewModel.consumeAvisoDePrecio("uno más viejo")
        assertThat(viewModel.avisoDePrecio.value).isEqualTo(aviso)
        viewModel.consumeAvisoDePrecio(aviso)
        assertThat(viewModel.avisoDePrecio.value).isNull()
    }

    /** Codex código r1 #5: su ronda puede confirmarse antes de que la mesa abierta sin red estrene su id real. */
    @Test
    fun el_aviso_de_precio_espera_a_que_la_mesa_abierta_sin_red_estrene_su_id() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "local-1", version = 0, isProvisional = true))
        coEvery { repository.getOrder(venueId, any()) } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        val cambio = com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio("cafe", "Café", null, 2000, 1500)

        repeat(20) { preciosCobrados.emit(SyncOutbox.PreciosCobrados("otra-$it", listOf(cambio))) } // esperar por una no detiene a las demás
        preciosCobrados.emit(SyncOutbox.PreciosCobrados("orden-1", listOf(cambio)))
        assertThat(viewModel.avisoDePrecio.value).isNull()
        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 1)

        assertThat(viewModel.avisoDePrecio.value).isEqualTo("Café bajó de precio: ahora cuesta $15.00.")
    }

    /** Codex código r2 #4: lo de A no espera a que se regrese a A; con otra cuenta en pantalla se descarta, también si es una sin red. */
    @Test
    fun el_aviso_de_precio_de_una_cuenta_que_ya_no_se_ve_no_sale_al_volver_a_ella() = runTest {
        coEvery { repository.getOrder(venueId, any()) } returns Result.success(OrderDetail(id = "orden-1"))
        val cambio = com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio("cafe", "Café", null, 2000, 1500)
        val enA = TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1)

        tableSession.start(TableSession.Active(tableId = "mesa-2", orderId = "orden-2", version = 1))
        val viewModel = createViewModel()
        preciosCobrados.emit(SyncOutbox.PreciosCobrados("orden-1", listOf(cambio)))
        tableSession.start(enA)
        assertThat(viewModel.avisoDePrecio.value).isNull()

        tableSession.start(TableSession.Active(tableId = "mesa-3", orderId = "local-3", version = 0, isProvisional = true))
        preciosCobrados.emit(SyncOutbox.PreciosCobrados("orden-1", listOf(cambio)))
        tableSession.promoteProvisional("local-3", "orden-3", "ORD-3", 1)
        tableSession.start(enA)
        assertThat(viewModel.avisoDePrecio.value).isNull()
    }

    @Test
    fun ownership_bloquea_a_quien_no_es_dueno_readOnly_true() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )

        val viewModel = createViewModel()

        assertThat(viewModel.readOnly.value).isTrue()
        assertThat(viewModel.lockOwnerName.value).isEqualTo("Fátima Flores")
    }

    @Test
    fun ownership_bloquea_sendRound_nunca_llama_addItems_y_marca_error() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        viewModel.sendRound()

        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).isNotNull()
        assertThat(viewModel.error.value).contains("Fátima Flores")
        // El carrito no se toca — sigue ahí si el gerente resuelve la mesa y reintenta.
        assertThat(viewModel.pendingLines.value).hasSize(1)
    }

    /** hz:9a3fa1e1:D4 (22-dic): un producto de más en «Por enviar» sólo se quitaba saliéndose de la mesa y perdiendo toda la ronda. */
    @Test
    fun D4_lo_que_falta_por_enviar_se_corrige_y_se_quita() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("45.00"))
        pendingCart.addSimple(productId = "pan", name = "Pan", unitPrice = BigDecimal("20.00"))
        val (cafe, pan) = viewModel.pendingLines.value.map { it.lineId }

        viewModel.cambiarCantidad(cafe, 3)
        viewModel.cambiarCantidad(pan, 0)

        assertThat(viewModel.pendingLines.value.map { it.name to it.quantity }).containsExactly("Café" to 3)
        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun D4_lo_capturado_en_la_mesa_de_otro_mesero_no_se_cambia() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("45.00"))

        viewModel.cambiarCantidad(viewModel.pendingLines.value.single().lineId, 0)

        assertThat(viewModel.pendingLines.value).hasSize(1)
        assertThat(viewModel.error.value).contains("Fátima Flores")
    }

    private val horaFeliz = AutomaticoDelRenglon("r1", "Hora feliz", 20.0, "firma-1", "2026-12-29T18:59:00Z")

    @Test
    fun D13_quitar_el_descuento_que_se_puso_solo_y_volver_a_ponerlo() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("50.00"), automatico = horaFeliz)
        val cafe = viewModel.pendingLines.value.single().lineId

        viewModel.quitarAutomatico(cafe, quitar = true)
        assertThat(viewModel.pendingLines.value.single().lineTotal).isEqualTo(BigDecimal("50.00"))
        viewModel.quitarAutomatico(cafe, quitar = false)
        assertThat(viewModel.pendingLines.value.single().lineTotal).isEqualTo(BigDecimal("40.00"))
    }

    @Test
    fun D13_en_la_mesa_de_otro_mesero_no_se_quita_el_descuento() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("50.00"), automatico = horaFeliz)

        viewModel.quitarAutomatico(viewModel.pendingLines.value.single().lineId, quitar = true)

        assertThat(viewModel.pendingLines.value.single().automaticoQuitado).isFalse()
        assertThat(viewModel.error.value).contains("Fátima Flores")
    }

    // MARK: - El CAJERO cobra la mesa ajena (`tables:pay-any`)

    @Test
    fun el_CAJERO_no_edita_pero_SI_cobra_readOnly_true_readOnlyForPayment_false() = runTest {
        // 🔴 DINERO. Mismo estado exacto que `ownership_bloquea_a_quien_no_es_dueno_readOnly_true`
        // — la única diferencia es `canPayAny`, que sale de `tables:pay-any`.
        // Los DOS flujos tienen que divergir aquí: si `readOnlyForPayment` copiara
        // a `readOnly`, el botón "Pagar" seguiría escondido y el cajero seguiría
        // sin poder hacer su trabajo.
        ownershipFlow.value = TablesRepository.TableOwnership(
            enforced = true, canManageAll = false, staffId = "yo", canPayAny = true,
        )
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )

        val viewModel = createViewModel()

        assertThat(viewModel.readOnly.value).isTrue()
        assertThat(viewModel.readOnlyForPayment.value).isFalse()
        // El banner "Mesa de {mesero}" sigue: no puede editarla, y hay que decírselo.
        assertThat(viewModel.lockOwnerName.value).isEqualTo("Fátima Flores")
    }

    @Test
    fun el_CAJERO_con_pay_any_sigue_sin_poder_enviar_ronda() = runTest {
        // Contención: el arreglo abre COBRAR y nada más. Si abriera editar sería
        // peor que el defecto — le regalaría descuentos, cortesías y cancelaciones
        // sobre CUALQUIER mesa.
        ownershipFlow.value = TablesRepository.TableOwnership(
            enforced = true, canManageAll = false, staffId = "yo", canPayAny = true,
        )
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        viewModel.sendRound()

        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).contains("Fátima Flores")
    }

    @Test
    fun el_MESERO_en_mesa_ajena_sigue_bloqueado_para_cobrar() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(
            enforced = true, canManageAll = false, staffId = "yo", canPayAny = false,
        )
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )

        val viewModel = createViewModel()

        assertThat(viewModel.readOnly.value).isTrue()
        assertThat(viewModel.readOnlyForPayment.value).isTrue()
    }

    @Test
    fun sin_ownership_habilitado_el_dueño_de_otra_mesa_no_bloquea_read_only() = runTest {
        // enforced = false (switch del venue apagado) — nunca debe bloquear,
        // aunque servedBy sea de otro staff.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )

        val viewModel = createViewModel()

        assertThat(viewModel.readOnly.value).isFalse()
    }

    // endregion

    // region — guardas: sin mesa activa / carrito vacío

    @Test
    fun sendRound_con_carrito_vacio_marca_error_sin_llamar_al_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()

        viewModel.sendRound()

        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).isNotNull()
    }

    // endregion

    // region — Fase 1: compWholeOrder / compItems / moveOrder

    @Test
    fun compWholeOrder_encolado_sin_red_se_ve_como_pendiente_NUNCA_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo del cliente", "staff-1", null, any(), any()) } returns
            Result.success(TablesRepository.CompOutcome(queued = true, total = null, version = null))
        val viewModel = createViewModel()

        viewModel.compWholeOrder("Reclamo del cliente")

        assertThat(viewModel.notice.value).contains("Sin conexión")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun D4_la_cortesia_guardada_sin_conexion_se_dice_hasta_que_una_lectura_la_trae() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        var cola = emptyList<SyncIntentEntity>()
        var lectura = Result.success(OrderDetail(id = "orden-1"))
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } coAnswers { cola }
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lectura }
        val viewModel = createViewModel()
        assertThat(viewModel.totalPorCambiar.value).isFalse()

        cola = listOf(
            SyncIntentEntity(id = "c1", venueId = venueId, seq = 1, type = SyncIntentTypes.COMP_ORDER, payloadJson = """{"orderId":"orden-1"}"""),
        )
        lectura = Result.failure(java.io.IOException("sin red"))
        viewModel.loadCheck()
        assertThat(viewModel.totalPorCambiar.value).isTrue()

        cola = emptyList() // ya subió, pero la cuenta que se ve sigue siendo la de antes
        viewModel.loadCheck()
        assertThat(viewModel.totalPorCambiar.value).isTrue()

        lectura = Result.success(OrderDetail(id = "orden-1"))
        viewModel.loadCheck()
        assertThat(viewModel.totalPorCambiar.value).isFalse()
    }

    /**
     * "Comp de un artículo ya enviado se rechaza offline con una razón clara"
     * — pedido explícito del enunciado. [TablesRepository.compOrder] es quien
     * decide esto (ver su test dedicado); aquí se prueba que el ViewModel
     * PROPAGA ese mensaje tal cual, nunca lo esconde ni lo reintenta como si
     * fuera un encolado exitoso.
     */
    @Test
    fun compItems_sin_red_se_rechaza_con_razon_clara_NUNCA_se_ve_como_pendiente() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.compOrder(venueId, "orden-1", listOf("i1"), "Error de entrada", "staff-1", null, any(), any()) } returns
            Result.failure(TablesRepository.ItemCompRequiresConnectionException())
        val viewModel = createViewModel()

        viewModel.compItems(setOf("i1"), "Error de entrada")

        assertThat(viewModel.error.value).contains("conexión")
        assertThat(viewModel.notice.value).isNull()
    }

    @Test
    fun compItems_sin_seleccion_marca_error_sin_llamar_al_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()

        viewModel.compItems(emptySet(), "Error de entrada")

        coVerify(exactly = 0) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).isNotNull()
    }

    @Test
    fun moveOrder_exitoso_reparienta_la_sesion_a_la_mesa_destino() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", tableNumber = "1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val target = DiningTable(id = "mesa-9", number = "9", areaName = "Terraza", status = "AVAILABLE")
        coEvery { repository.moveOrder(venueId, "orden-1", false, "mesa-9") } returns
            Result.success(TablesRepository.MoveOutcome(queued = false, targetTableId = "mesa-9", version = 4))
        val viewModel = createViewModel()

        viewModel.moveOrder(target)

        val session = tableSession.current()!!
        assertThat(session.tableId).isEqualTo("mesa-9")
        assertThat(session.tableNumber).isEqualTo("9")
        assertThat(session.areaName).isEqualTo("Terraza")
        assertThat(session.orderId).isEqualTo("orden-1") // MISMA cuenta, mesa nueva
        assertThat(viewModel.notice.value).contains("9")
        assertThat(viewModel.error.value).isNull()
    }

    /** hz:cf2c4372:D6 (Codex r3): el acuse leído tarde de la cola trae la versión 8; si otra caja ya la dejó en 9, se queda 9. */
    @Test
    fun moveOrder_con_un_acuse_de_version_vieja_no_regresa_la_version_de_la_sesion() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", tableNumber = "1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.moveOrder(venueId, "orden-1", false, "mesa-9") } coAnswers {
            tableSession.updateVersion(9) // mientras esperaba, otra caja cambió la cuenta
            Result.success(TablesRepository.MoveOutcome(queued = false, targetTableId = "mesa-9", version = 8))
        }
        val viewModel = createViewModel()

        viewModel.moveOrder(DiningTable(id = "mesa-9", number = "9", status = "AVAILABLE"))

        assertThat(tableSession.current()!!.version).isEqualTo(9)
        assertThat(tableSession.current()!!.tableId).isEqualTo("mesa-9")
    }

    @Test
    fun mover_la_mesa_mientras_llega_el_id_real_no_regresa_la_cuenta_al_id_local_ni_vacia_el_carrito() = runTest {
        // Codex r2: moveOrder escribía encima la copia de la sesión de ANTES de esperar al servidor. Si el ack de
        // OPEN_TABLE la promovía mientras tanto, la cuenta volvía al id local y el carrito (ya del id real) se vaciaba.
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1", tableNumber = "1")
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
        val servidor = CompletableDeferred<Unit>()
        coEvery { repository.moveOrder(venueId, "local-1", true, "mesa-9") } coAnswers {
            servidor.await()
            Result.success(TablesRepository.MoveOutcome(queued = true, targetTableId = "mesa-9", version = null))
        }
        coEvery { repository.getOrder(venueId, "real-1") } returns Result.success(OrderDetail(id = "real-1", version = 2))

        viewModel.moveOrder(DiningTable(id = "mesa-9", number = "9", areaName = "Terraza", status = "AVAILABLE"))
        // Mientras se mueve vuelve la red: el ack de OPEN_TABLE promueve carrito y cuenta (lo que hace TableSyncCoordinator).
        pendingCart.promote("local-1", "real-1")
        tableSession.promoteProvisional("local-1", "real-1", orderNumber = null, version = 2)
        servidor.complete(Unit)
        viewModel.loadCheck()

        val session = tableSession.current()!!
        assertThat(session.orderId).isEqualTo("real-1")
        assertThat(session.isProvisional).isFalse()
        assertThat(session.tableId).isEqualTo("mesa-9")
        assertThat(viewModel.pendingLines.value.map { it.productId }).containsExactly("prod-1")
    }

    @Test
    fun hz1fe59a0f_D2_mover_encolado_que_el_servidor_rechaza_regresa_el_titulo_a_la_mesa_de_la_cuenta() = runTest {
        // Sin red el mesero movió de la 1 a la 9 (la sesión ya dice 9); al volver la red el SERVIDOR rechazó el movimiento.
        tableSession.start(TableSession.Active(tableId = "mesa-9", tableNumber = "9", areaName = "Terraza", orderId = "orden-1"))
        val rechazado = SyncIntentEntity(
            id = "m1", venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER,
            payloadJson = """{"orderId":"orden-1","targetTableId":"mesa-9"}""", status = SyncIntentEntity.STATUS_REJECTED,
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns listOf(rechazado)
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "mesa-1", tableName = "Mesa 1"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(DiningTable(id = "mesa-1", number = "1", areaName = "Salón", status = "OCCUPIED")))
        val viewModel = createViewModel()
        val epoca = tableSession.epoch

        viewModel.loadCheck()

        val session = tableSession.current()!!
        assertThat(session.tableId).isEqualTo("mesa-1")
        assertThat(session.tableNumber).isEqualTo("1")
        assertThat(session.areaName).isEqualTo("Salón")
        assertThat(session.orderId).isEqualTo("orden-1")
        assertThat(tableSession.epoch).isEqualTo(epoca) // misma cuenta: no tumba un cobro en vuelo
        assertThat(viewModel.notice.value).isEqualTo("La cuenta está en Mesa 1")
    }

    @Test
    fun hz1fe59a0f_D2_cuenta_de_barra_toma_el_nombre_del_plano_y_no_el_de_la_cuenta() = runTest {
        // Codex r1 #2: en una cuenta de barra el SERVIDOR manda en `tableName` el nombre de la cuenta («7»), no el lugar.
        tableSession.start(TableSession.Active(tableId = "mesa-9", tableNumber = "9", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "barra-4", tableName = "7"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(DiningTable(id = "barra-4", number = "Barra 4", areaName = "Barra", status = "OCCUPIED")))
        val viewModel = createViewModel()

        viewModel.loadCheck()

        assertThat(tableSession.current()?.tableId).isEqualTo("barra-4")
        assertThat(tableSession.current()?.tableNumber).isEqualTo("Barra 4")
        assertThat(viewModel.notice.value).isEqualTo("La cuenta está en Barra 4")
    }

    @Test
    fun hz1fe59a0f_D2_mover_rechazado_regresa_a_la_mesa_de_origen_sin_esperar_el_plano() = runTest {
        // Codex r2 #1 y r3 #2: la mesa se corrige con el plano que cargó «Mover mesa»; después el plano ya no contesta.
        tableSession.start(TableSession.Active(tableId = "mesa-1", tableNumber = "provisional", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "mesa-1", tableName = "Mesa 1"))
        coEvery { repository.moveOrder(venueId, "orden-1", false, "mesa-9") } returns
            Result.success(TablesRepository.MoveOutcome(queued = true, targetTableId = "mesa-9", version = null))
        val destino = DiningTable(id = "mesa-9", number = "9", areaName = "Terraza", status = "AVAILABLE")
        coEvery { repository.getTables(venueId) } returnsMany listOf(
            Result.success(listOf(DiningTable(id = "mesa-1", number = "1", areaName = "Salón", status = "OCCUPIED"), destino)),
            Result.failure(java.io.IOException("sin red")),
        )
        val viewModel = createViewModel()
        viewModel.loadAvailableTargetTables()
        viewModel.moveOrder(destino)
        assertThat(tableSession.current()?.tableId).isEqualTo("mesa-9")
        val rechazado = SyncIntentEntity(
            id = "m1", venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER,
            payloadJson = """{"orderId":"orden-1","targetTableId":"mesa-9"}""", status = SyncIntentEntity.STATUS_REJECTED,
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns listOf(rechazado)

        viewModel.loadCheck()

        val session = tableSession.current()!!
        assertThat(session.tableId).isEqualTo("mesa-1")
        assertThat(session.tableNumber).isEqualTo("1")
        assertThat(session.areaName).isEqualTo("Salón")
        assertThat(viewModel.notice.value).isEqualTo("La cuenta está en Mesa 1")
        coVerify(exactly = 1) { repository.getTables(venueId) }
    }

    @Test
    fun hz1fe59a0f_D2_si_el_plano_falla_la_siguiente_lectura_le_pone_el_nombre_a_la_cuenta_de_barra() = runTest {
        // Codex r2 #2: la mesa ya es la buena, pero el nombre salió de la cuenta («7»); al volver el plano se corrige.
        tableSession.start(TableSession.Active(tableId = "mesa-9", tableNumber = "9", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "barra-4", tableName = "7"))
        coEvery { repository.getTables(venueId) } returnsMany listOf(
            Result.failure(java.io.IOException("sin red")),
            Result.success(listOf(DiningTable(id = "barra-4", number = "Barra 4", areaName = "Barra", status = "OCCUPIED"))),
        )
        val viewModel = createViewModel()
        assertThat(tableSession.current()?.tableId).isEqualTo("barra-4")

        viewModel.loadCheck()

        assertThat(tableSession.current()?.tableNumber).isEqualTo("Barra 4")
        assertThat(tableSession.current()?.areaName).isEqualTo("Barra")
        assertThat(viewModel.notice.value).isEqualTo("La cuenta está en Barra 4")
    }

    @Test
    fun hz1fe59a0f_D2_un_plano_atrasado_no_anuncia_la_mesa_que_el_mesero_ya_dejo() = runTest {
        // Codex r3 #1: mientras se pide el nombre de la mesa, el mesero mueve la cuenta a otra.
        tableSession.start(TableSession.Active(tableId = "mesa-9", tableNumber = "9", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "barra-4", tableName = "7"))
        val plano = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { plano.await() }
        val viewModel = createViewModel()
        assertThat(tableSession.current()?.tableId).isEqualTo("barra-4")

        tableSession.cambiarDeMesa("orden-1", "barra-4", "mesa-8", "8", null) // lo que deja un «Mover mesa» en línea
        viewModel.notice.value?.let(viewModel::consumeNotice)
        plano.complete(Result.success(listOf(DiningTable(id = "barra-4", number = "Barra 4", areaName = "Barra", status = "OCCUPIED"))))

        assertThat(tableSession.current()?.tableId).isEqualTo("mesa-8")
        assertThat(viewModel.notice.value).isNull()
    }

    @Test
    fun hz1fe59a0f_D2_con_un_mover_mesa_en_camino_la_lectura_no_corrige_la_mesa() = runTest {
        // Codex r1 #1: la fila del nuevo «Mover mesa» pudo entrar a la cola después de que la lectura la revisó.
        tableSession.start(TableSession.Active(tableId = "mesa-9", tableNumber = "9", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "mesa-1", tableName = "Mesa 1"))
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        val guardando = CompletableDeferred<Unit>()
        coEvery { repository.moveOrder(venueId, "orden-1", false, "mesa-8") } coAnswers {
            guardando.await()
            Result.success(TablesRepository.MoveOutcome(queued = true, targetTableId = "mesa-8", version = null))
        }
        val viewModel = createViewModel()

        viewModel.moveOrder(DiningTable(id = "mesa-8", number = "8", status = "AVAILABLE"))
        viewModel.loadCheck()
        guardando.complete(Unit)

        assertThat(tableSession.current()?.tableId).isEqualTo("mesa-8")
    }

    @Test
    fun hz1fe59a0f_D2_mover_encolado_sin_subir_no_regresa_la_mesa_con_la_lectura_vieja() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-9", tableNumber = "9", orderId = "orden-1"))
        val pendiente = SyncIntentEntity(
            id = "m1", venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER,
            payloadJson = """{"orderId":"orden-1","targetTableId":"mesa-9"}""",
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns listOf(pendiente)
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", tableId = "mesa-1", tableName = "Mesa 1"))
        val viewModel = createViewModel()

        viewModel.loadCheck()

        assertThat(tableSession.current()?.tableId).isEqualTo("mesa-9")
    }

    @Test
    fun moveOrder_rechazado_NO_toca_la_sesion() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", tableNumber = "1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val target = DiningTable(id = "mesa-9", number = "9", status = "AVAILABLE")
        coEvery { repository.moveOrder(venueId, "orden-1", false, "mesa-9") } returns
            Result.failure(TablesRepository.MoveOrderRejectedException("La mesa 9 ya tiene una cuenta abierta", "BUSINESS_RULE"))
        val viewModel = createViewModel()

        viewModel.moveOrder(target)

        assertThat(tableSession.current()?.tableId).isEqualTo("mesa-1")
        assertThat(viewModel.error.value).contains("ya tiene una cuenta")
    }

    // endregion

    // region — Fase 2 (2026-08-03): MERGE_ORDERS · CANCEL_ORDER · ASSIGN_ORDER

    @Test
    fun mergeOrders_exitoso_recarga_la_cuenta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val source = DiningTable(
            id = "mesa-7", number = "7", status = "OCCUPIED",
            openOrders = listOf(OpenCheckSummary(id = "orden-2", orderNumber = "A-202", total = BigDecimal("120.00"))),
        )
        coEvery { repository.mergeOrders(venueId, "orden-1", "orden-2") } returns
            Result.success(TablesRepository.MergeOutcome(queued = false, targetTotal = BigDecimal("560.00"), mergedOrderNumber = "A-202", tableFreed = true))
        val viewModel = createViewModel()

        viewModel.mergeOrders(CuentaParaJuntar(source, source.openOrders.single()))

        coVerify(exactly = 1) { repository.mergeOrders(venueId, "orden-1", "orden-2") }
        // init() + la recarga tras éxito = 2 llamadas a getOrder.
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.notice.value).isEqualTo("La cuenta de Mesa 7 se juntó con ésta")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun D4_de_una_mesa_con_dos_cuentas_se_junta_la_que_se_toco() = runTest {
        // Antes se elegía la MESA y se juntaba siempre su primera cuenta: la otra ni se veía.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(
                DiningTable(id = "mesa-1", number = "1", openOrders = listOf(OpenCheckSummary(id = "orden-1", itemCount = 1), OpenCheckSummary(id = "orden-4", itemCount = 1))),
                DiningTable(id = "mesa-6", number = "6", openOrders = listOf(OpenCheckSummary(id = "orden-2", itemCount = 2), OpenCheckSummary(id = "orden-3", itemCount = 1))),
            ),
        )
        coEvery { repository.mergeOrders(any(), any(), any(), any()) } returns
            Result.success(TablesRepository.MergeOutcome(queued = false, targetTotal = null, mergedOrderNumber = null, tableFreed = false))
        val viewModel = createViewModel()

        viewModel.loadMergeCandidates()
        // Todas las abiertas menos ésta, también la otra cuenta de esta misma mesa.
        assertThat(viewModel.mergeCandidates.value.map { it.cuenta.id }).containsExactly("orden-4", "orden-2", "orden-3").inOrder()
        viewModel.mergeOrders(viewModel.mergeCandidates.value.last())

        coVerify(exactly = 1) { repository.mergeOrders(venueId, "orden-1", "orden-3") }

        // hz:14c40593:D5 (H9): a la 2 se le quedó un café sin enviar.
        pendingCart.ensureOrder("orden-2")
        pendingCart.addSimple("cafe", "Café", BigDecimal("45.00"))
        pendingCart.ensureOrder("orden-1")
        viewModel.loadMergeCandidates()
        assertThat(viewModel.mergeCandidates.value.filter { it.motivo?.startsWith("Envía o quita") == true }.map { it.cuenta.id }).containsExactly("orden-2")
    }

    /** hz:14c40593:D5: el SERVIDOR todavía no sabe de ese cobro y las juntaría: llegaría a una cuenta que ya no existe. */
    @Test
    fun D5_con_un_cobro_sin_subir_de_cualquiera_de_las_dos_no_se_junta_nada() = runTest {
        val viewModel = conCuenta()
        for (cobrada in listOf("orden-1", "orden-2")) {
            coEvery { separarCuenta.cobroPorSubir(venueId, any(), any()) } returns "Esta cuenta tiene un cobro sin sincronizar".takeIf { cobrada == "orden-1" }
            coEvery { separarCuenta.conCobroPorSubir(venueId, any()) } answers { cobrada in secondArg<List<String>>() }

            viewModel.mergeOrders(cuentaDeOtraMesa)

            assertThat(viewModel.error.value).isEqualTo("Una de estas cuentas ya tiene un pago: ya no se pueden juntar.")
            assertThat(viewModel.isMerging.value).isFalse()
            viewModel.consumeError(viewModel.error.value!!, cortesias = 0)
        }
        coVerify(exactly = 0) { repository.mergeOrders(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }

        coEvery { repository.getTables(venueId) } returns Result.success(listOf(DiningTable(id = "mesa-7", number = "7", openOrders = listOf(OpenCheckSummary(id = "orden-2", itemCount = 1)))))
        viewModel.loadMergeCandidates()
        assertThat(viewModel.mergeCandidates.value.single().motivo).isEqualTo("Ya tiene un pago")
    }

    private val cuentaDeOtraMesa = CuentaParaJuntar(DiningTable(id = "mesa-7", number = "7"), OpenCheckSummary(id = "orden-2"))
    private val juntadas = Result.success(TablesRepository.MergeOutcome(queued = false, targetTotal = null, mergedOrderNumber = null, tableFreed = true))

    private fun conPinAlJuntar(forzar: Boolean, respuesta: Autorizacion) =
        coEvery { autorizacion.paraPermiso(venueId, "orders:merge", "orders:merge", any(), any(), forzar) } returns respuesta

    @Test
    fun D4_el_mesero_junta_con_el_PIN_de_un_gerente() = runTest {
        conPinAlJuntar(forzar = false, Autorizacion.ConPin("tok-1"))
        coEvery { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-1") } returns juntadas
        val viewModel = conCuenta()

        viewModel.mergeOrders(cuentaDeOtraMesa)

        coVerify(exactly = 1) { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-1") }
        assertThat(viewModel.notice.value).isEqualTo("La cuenta de Mesa 7 se juntó con ésta")
        assertThat(viewModel.isMerging.value).isFalse()
    }

    /** Con PIN no se guarda para después: si lo que faltaba subió mientras llegaba el gerente, se juntan y no se le dice que no. */
    @Test
    fun D4_si_lo_que_faltaba_subio_mientras_llegaba_el_gerente_se_juntan() = runTest {
        var falta = rondaSinSubir("orden-1")
        coEvery { syncOutbox.porSubir(venueId) } answers { falta }
        coEvery { autorizacion.paraPermiso(venueId, "orders:merge", "orders:merge", any(), any(), false) } coAnswers {
            falta = emptyList()
            Autorizacion.ConPin("tok-1")
        }
        coEvery { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-1") } returns juntadas
        val viewModel = conCuenta()

        viewModel.mergeOrders(cuentaDeOtraMesa)

        coVerify(exactly = 1) { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-1") }
        assertThat(viewModel.notice.value).isEqualTo("La cuenta de Mesa 7 se juntó con ésta")
    }

    @Test
    fun D4_si_cierran_el_PIN_no_se_junta_nada_y_se_puede_volver_a_intentar() = runTest {
        conPinAlJuntar(forzar = false, Autorizacion.Cancelada)
        val viewModel = conCuenta()

        viewModel.mergeOrders(cuentaDeOtraMesa)

        coVerify(exactly = 0) { repository.mergeOrders(any(), any(), any(), any(), any()) }
        assertThat(viewModel.isMerging.value).isFalse()
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun D4_si_la_terminal_creia_que_podia_juntar_el_403_pide_el_PIN_y_reintenta_una_vez() = runTest {
        conPinAlJuntar(forzar = true, Autorizacion.ConPin("tok-2"))
        coEvery { repository.mergeOrders(venueId, "orden-1", "orden-2", false, null) } returns
            Result.failure(PermisoRequeridoException("orders:merge", true, "sin permiso"))
        coEvery { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-2") } returns juntadas
        val viewModel = conCuenta()

        viewModel.mergeOrders(cuentaDeOtraMesa)

        coVerify(exactly = 1) { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-2") }
        assertThat(viewModel.error.value).isNull()
        assertThat(viewModel.notice.value).isEqualTo("La cuenta de Mesa 7 se juntó con ésta")
    }

    /** Con el PIN ya gastado, un 403 o el silencio no prueban que no se juntaron: se dice y se vuelve a leer la cuenta. */
    @Test
    fun D4_juntar_con_PIN_y_sin_saber_si_paso_lo_dice_y_relee_la_cuenta() = runTest {
        conPinAlJuntar(forzar = false, Autorizacion.ConPin("tok-1"))
        coEvery { repository.mergeOrders(venueId, "orden-1", "orden-2", false, "tok-1") } returns
            Result.failure(PermisoRequeridoException("orders:merge", true, "sin permiso"))
        val viewModel = conCuenta()

        viewModel.mergeOrders(cuentaDeOtraMesa)

        assertThat(viewModel.error.value).isEqualTo(TablesRepository.JUNTAR_SIN_CONFIRMAR)
        assertThat(viewModel.isMerging.value).isFalse()
        coVerify(exactly = 1) { repository.mergeOrders(any(), any(), any(), any(), any()) }
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") } // al entrar y al releerla
    }

    @Test
    fun mergeOrders_bloqueado_por_propiedad_de_mesa_no_llama_al_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero")))
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        val source = DiningTable(
            id = "mesa-7", number = "7", status = "OCCUPIED",
            openOrders = listOf(OpenCheckSummary(id = "orden-2", total = BigDecimal("120.00"))),
        )
        val viewModel = createViewModel()

        viewModel.mergeOrders(CuentaParaJuntar(source, source.openOrders.single()))

        coVerify(exactly = 0) { repository.mergeOrders(any(), any(), any(), any()) }
        assertThat(viewModel.error.value).contains("otro mesero")
    }

    @Test
    fun cancelOrder_encolado_sin_red_se_ve_como_guardado_NUNCA_error_y_dispara_la_salida() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.cancelOrder(venueId, "orden-1", false, "Cliente se fue") } returns
            Result.success(TablesRepository.CancelOutcome(queued = true))
        val viewModel = createViewModel()

        viewModel.cancelOrder("Cliente se fue")

        assertThat(viewModel.error.value).isNull() // NUNCA un error — regla de oro offline
        // hz:1fe59a0f:D1: el aviso va aparte de `notice` (la pantalla sale antes del Snackbar y lo dice con un Toast).
        assertThat(viewModel.avisoAlSalir).contains("Sin conexión")
        assertThat(viewModel.cancelled.value).isTrue()
        assertThat(tableSession.current()).isNull() // sesión limpiada -> TableOrderScreen sale sola al plano
    }

    @Test
    fun cancelOrder_exitoso_online_limpia_la_sesion_y_dispara_la_salida() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.cancelOrder(venueId, "orden-1", false, null) } returns
            Result.success(TablesRepository.CancelOutcome(queued = false))
        val viewModel = createViewModel()

        viewModel.cancelOrder(null)

        assertThat(viewModel.avisoAlSalir).isEqualTo("Cuenta cancelada")
        assertThat(viewModel.cancelled.value).isTrue()
        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun cancelOrder_rechazado_por_cuenta_pagada_NO_limpia_la_sesion() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.cancelOrder(venueId, "orden-1", false, null) } returns
            Result.failure(TablesRepository.CancelOrderRejectedException("Cannot cancel a paid order", "BUSINESS_RULE"))
        val viewModel = createViewModel()

        viewModel.cancelOrder(null)

        assertThat(viewModel.error.value).contains("paid order")
        assertThat(viewModel.cancelled.value).isFalse()
        assertThat(tableSession.current()).isNotNull() // la mesa sigue activa — nada que cancelar se perdió
    }

    // 🔴 Fix online-primero (2026-08-07): el rechazo ahora puede llegar como
    // BackendHttpException directo de la ruta online (no solo como
    // CancelOrderRejectedException de un ack offline) — ver KDoc de
    // TablesRepository.cancelOrder. Mismo criterio que mergeOrders.
    @Test
    fun cancelOrder_rechazado_online_BackendHttpException_muestra_el_mensaje_real_y_NO_limpia_la_sesion() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.cancelOrder(venueId, "orden-1", false, null) } returns
            Result.failure(BackendHttpException(statusCode = 409, message = "Hay un cobro en curso en la terminal para esta orden."))
        val viewModel = createViewModel()

        viewModel.cancelOrder(null)

        assertThat(viewModel.error.value).contains("cobro en curso")
        assertThat(viewModel.cancelled.value).isFalse()
        assertThat(tableSession.current()).isNotNull()
    }

    @Test
    fun assignOrder_exitoso_recarga_la_cuenta_para_reflejar_el_nuevo_servedBy() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val staff = ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz")
        coEvery { repository.assignOrder(venueId, "orden-1", false, "staff-9") } returns
            Result.success(TablesRepository.AssignOutcome(queued = false, version = 8))
        val viewModel = createViewModel()

        viewModel.assignOrder(staff)

        coVerify(exactly = 1) { repository.assignOrder(venueId, "orden-1", false, "staff-9") }
        // init() + la recarga tras el ACKED = 2 llamadas — así el `check.servedBy`
        // (y por tanto `readOnly`) refleja al mesero nuevo de inmediato.
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.notice.value).contains("Diego Ruiz")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun assignOrder_encolado_sin_red_NO_recarga_y_nunca_es_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val staff = ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz")
        coEvery { repository.assignOrder(venueId, "orden-1", false, "staff-9") } returns
            Result.success(TablesRepository.AssignOutcome(queued = true, version = null))
        val viewModel = createViewModel()

        viewModel.assignOrder(staff)

        // Solo la del init() — encolado no dispara recarga (nada cambió todavía en el server).
        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.error.value).isNull()
        assertThat(viewModel.notice.value).contains("Sin conexión")
    }

    @Test
    fun assignOrder_rechazado_por_permiso_propaga_el_mensaje_del_server() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val staff = ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz")
        coEvery { repository.assignOrder(venueId, "orden-1", false, "staff-9") } returns
            Result.failure(TablesRepository.AssignOrderRejectedException("No tienes permiso para reproducir ASSIGN_ORDER.", "PERMISSION_DENIED"))
        val viewModel = createViewModel()

        viewModel.assignOrder(staff)

        assertThat(viewModel.error.value).contains("permiso")
    }

    @Test
    fun loadActiveStaff_puebla_activeStaff_desde_el_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getActiveStaff(venueId) } returns
            Result.success(listOf(ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz")))
        val viewModel = createViewModel()

        viewModel.loadActiveStaff()

        assertThat(viewModel.activeStaff.value).hasSize(1)
        assertThat(viewModel.activeStaff.value.first().staffId).isEqualTo("staff-9")
    }

    // endregion

    // region — pickers offline: "unavailable" ≠ "vacío" (mismo bug de 7df5819,
    // aquí en Mover mesa / Fusionar cuentas / Reasignar mesero). Reproducido en
    // hardware sin red: los 3 pickers mostraban "no hay X" en vez de señalar
    // que no se pudo verificar.

    @Test
    fun loadAvailableTargetTables_exitoso_puebla_la_lista_de_mesas_libres() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(DiningTable(id = "mesa-9", number = "9", status = "AVAILABLE")))
        val viewModel = createViewModel()

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value).hasSize(1)
        assertThat(viewModel.targetTablesUnavailable.value).isFalse()
    }

    /** hz:cf2c4372:D5: un lugar de barra nunca es destino de «Mover mesa» (el SERVIDOR lo rechaza: TAB_SLOT_NOT_ALLOWED, «usa Unir»). */
    @Test
    fun loadAvailableTargetTables_no_ofrece_lugares_de_barra() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(
            DiningTable(id = "mesa-9", number = "9", status = "AVAILABLE"),
            DiningTable(id = "barra-10", number = "Barra 10", status = "AVAILABLE", isTabSlot = true),
            DiningTable(id = "mesa-8", number = "8", status = "AVAILABLE", isTabSlot = false),
        ))
        val viewModel = createViewModel()

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value.map { it.id }).containsExactly("mesa-9", "mesa-8")
    }

    @Test
    fun mover_mesa_no_ofrece_la_mesa_de_donde_salio_una_cuenta_sin_confirmar_ni_la_abierta_sin_red_hz_ad478f92_D3() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-5", orderId = "orden-5"))
        coEvery { repository.getOrder(venueId, "orden-5") } returns Result.success(OrderDetail(id = "orden-5"))
        // La cuenta de la 1 se movió a la 2 sin internet; la 3 se abrió sin internet. El SERVIDOR todavía no sabe nada.
        coEvery { syncOutbox.porSubir(venueId) } returns listOf(
            SyncIntentEntity(id = "m", venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER, payloadJson = """{"orderId":"orden-1","targetTableId":"mesa-2"}"""),
            SyncIntentEntity(id = "a", venueId = venueId, seq = 2, type = SyncIntentTypes.OPEN_TABLE, payloadJson = """{"tableId":"mesa-3","localOrderId":"local-3"}"""),
        )
        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(
                DiningTable(id = "mesa-1", number = "1", status = "OCCUPIED", openOrders = listOf(OpenCheckSummary(id = "orden-1"))),
                DiningTable(id = "mesa-2", number = "2"),
                DiningTable(id = "mesa-3", number = "3"),
                DiningTable(id = "mesa-4", number = "4"),
            ),
        )
        val viewModel = createViewModel()

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value.map { it.id }).containsExactly("mesa-4")
    }

    /** Codex B r1 H4: el movimiento sube mientras viaja la lista de mesas; la lista es de antes y la cola ya no lo trae. */
    @Test
    fun mover_mesa_no_ofrece_la_destino_de_un_movimiento_que_subio_mientras_viajaba_la_lista_hz_ad478f92_D3() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-5", orderId = "orden-5"))
        coEvery { repository.getOrder(venueId, "orden-5") } returns Result.success(OrderDetail(id = "orden-5"))
        coEvery { syncOutbox.porSubir(venueId) } returns listOf(
            SyncIntentEntity(id = "m", venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER, payloadJson = """{"orderId":"orden-1","targetTableId":"mesa-2"}"""),
        )
        coEvery { repository.getTables(venueId) } coAnswers {
            // El SERVIDOR acepta el movimiento justo después de armar esta lista.
            coEvery { syncOutbox.porSubir(venueId) } returns emptyList()
            Result.success(
                listOf(
                    DiningTable(id = "mesa-1", number = "1", status = "OCCUPIED", openOrders = listOf(OpenCheckSummary(id = "orden-1"))),
                    DiningTable(id = "mesa-2", number = "2"),
                    DiningTable(id = "mesa-4", number = "4"),
                ),
            )
        }
        val viewModel = createViewModel()

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value.map { it.id }).containsExactly("mesa-4")
    }

    /** Codex B r2 #4: al revés de H4, una apertura sin red de esta terminal entra a la cola mientras viaja la lista. */
    @Test
    fun mover_mesa_no_ofrece_una_mesa_que_esta_terminal_abrio_sin_red_mientras_viajaba_la_lista_hz_ad478f92_D3() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-5", orderId = "orden-5"))
        coEvery { repository.getOrder(venueId, "orden-5") } returns Result.success(OrderDetail(id = "orden-5"))
        coEvery { repository.getTables(venueId) } coAnswers {
            coEvery { syncOutbox.porSubir(venueId) } returns listOf(
                SyncIntentEntity(id = "a", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = """{"tableId":"mesa-2","localOrderId":"local-2"}"""),
            )
            Result.success(listOf(DiningTable(id = "mesa-2", number = "2"), DiningTable(id = "mesa-4", number = "4")))
        }
        val viewModel = createViewModel()

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value.map { it.id }).containsExactly("mesa-4")
    }

    /** Codex B r2 #5: si la cola no se puede leer no se sabe qué abrió esta terminal sin red: no se ofrecen mesas. */
    @Test
    fun mover_mesa_con_la_cola_ilegible_no_ofrece_mesas_hz_ad478f92_D3() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-5", orderId = "orden-5"))
        coEvery { repository.getOrder(venueId, "orden-5") } returns Result.success(OrderDetail(id = "orden-5"))
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(DiningTable(id = "mesa-2", number = "2")))
        val viewModel = createViewModel()
        coEvery { syncOutbox.porSubir(venueId) } throws IllegalStateException("disco")

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value).isEmpty()
        assertThat(viewModel.targetTablesUnavailable.value).isTrue()
    }

    /**
     * 🔴 El defecto reportado en hardware: sin red, [MoveTableSheet] pintaba
     * "No hay mesas libres en este momento" — un hecho plausible pero FALSO
     * (no sabemos si hay mesas libres, no pudimos preguntar). El ViewModel
     * ahora expone [TableOrderViewModel.targetTablesUnavailable] para que la
     * UI distinga los dos casos.
     */
    @Test
    fun loadAvailableTargetTables_sin_red_marca_unavailable_NUNCA_se_ve_como_vacio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        val viewModel = createViewModel()

        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value).isEmpty()
        assertThat(viewModel.targetTablesUnavailable.value).isTrue()
        assertThat(viewModel.error.value).isNotNull()
    }

    /**
     * "Mover mesa" NUNCA sirve una lista vieja — a diferencia de "Reasignar
     * mesero" (ver `loadActiveStaff_sin_red_con_cache_previa_*` abajo), una
     * mesa "libre" desactualizada es un choque real con otro dispositivo. Un
     * éxito seguido de un fallo (reabrir el sheet sin red) debe BORRAR la
     * lista, no dejar la del último éxito en pantalla disfrazada de fresca.
     */
    @Test
    fun loadAvailableTargetTables_fallo_tras_exito_previo_borra_la_lista_vieja() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(DiningTable(id = "mesa-9", number = "9", status = "AVAILABLE")))
        val viewModel = createViewModel()
        viewModel.loadAvailableTargetTables()
        assertThat(viewModel.availableTargetTables.value).hasSize(1) // precondición: sí hubo un éxito antes

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        viewModel.loadAvailableTargetTables()

        assertThat(viewModel.availableTargetTables.value).isEmpty()
        assertThat(viewModel.targetTablesUnavailable.value).isTrue()
    }

    @Test
    fun loadMergeCandidates_exitoso_puebla_la_lista_de_cuentas_abiertas() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(
                listOf(
                    DiningTable(
                        id = "mesa-7", number = "7", status = "OCCUPIED",
                        openOrders = listOf(OpenCheckSummary(id = "orden-2", total = BigDecimal("120.00"))),
                    ),
                ),
            )
        val viewModel = createViewModel()

        viewModel.loadMergeCandidates()

        assertThat(viewModel.mergeCandidates.value).hasSize(1)
        assertThat(viewModel.mergeCandidatesUnavailable.value).isFalse()
    }

    /**
     * Mismo defecto que Mover mesa, aquí para "Fusionar cuentas" — el riesgo
     * es TODAVÍA mayor: una fila vieja puede apuntar a una cuenta que ya se
     * cobró. Nunca "no hay otras mesas con cuenta abierta" cuando en realidad
     * es "no se pudo preguntar".
     */
    @Test
    fun loadMergeCandidates_sin_red_marca_unavailable_y_borra_lista_vieja() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(
                listOf(
                    DiningTable(
                        id = "mesa-7", number = "7", status = "OCCUPIED",
                        openOrders = listOf(OpenCheckSummary(id = "orden-2", total = BigDecimal("120.00"))),
                    ),
                ),
            )
        val viewModel = createViewModel()
        viewModel.loadMergeCandidates()
        assertThat(viewModel.mergeCandidates.value).hasSize(1) // precondición: sí hubo un éxito antes

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        viewModel.loadMergeCandidates()

        assertThat(viewModel.mergeCandidates.value).isEmpty()
        assertThat(viewModel.mergeCandidatesUnavailable.value).isTrue()
        assertThat(viewModel.error.value).isNotNull()
    }

    /**
     * "Reasignar mesero" primer intento sin red y SIN caché previa — no hay
     * nada que servir, así que es "unavailable" (mismo trato que Mover/Fusionar
     * cuando tampoco hay caché), nunca "no hay personal en turno".
     */
    @Test
    fun loadActiveStaff_sin_red_y_sin_cache_previa_marca_unavailable() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getActiveStaff(venueId) } returns Result.failure(java.io.IOException("sin red"))
        val viewModel = createViewModel()

        viewModel.loadActiveStaff()

        assertThat(viewModel.activeStaff.value).isEmpty()
        assertThat(viewModel.activeStaffUnavailable.value).isTrue()
        assertThat(viewModel.activeStaffStale.value).isFalse()
        assertThat(viewModel.error.value).isNotNull()
    }

    /**
     * 🔴 A diferencia de Mover/Fusionar: "Reasignar mesero" SÍ sigue sirviendo
     * la última lista conocida cuando el refresh falla — riesgo bajo
     * (reasignar a alguien que ya salió es corregible, `ASSIGN_ORDER` ya es
     * offline-capable) — marcada [TableOrderViewModel.activeStaffStale] para
     * que la UI avise, nunca oculta las filas ni las reemplaza por "no hay
     * personal en turno".
     */
    @Test
    fun loadActiveStaff_sin_red_con_cache_previa_mantiene_la_lista_y_marca_stale() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getActiveStaff(venueId) } returns
            Result.success(listOf(ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz")))
        val viewModel = createViewModel()
        viewModel.loadActiveStaff()
        assertThat(viewModel.activeStaff.value).hasSize(1) // precondición: sí hubo un éxito antes

        coEvery { repository.getActiveStaff(venueId) } returns Result.failure(java.io.IOException("sin red"))
        viewModel.loadActiveStaff()

        // La lista de la carga anterior SIGUE ahí — nunca se borra ni se
        // reemplaza por "no hay personal en turno".
        assertThat(viewModel.activeStaff.value).hasSize(1)
        assertThat(viewModel.activeStaff.value.first().staffId).isEqualTo("staff-9")
        assertThat(viewModel.activeStaffStale.value).isTrue()
        assertThat(viewModel.activeStaffUnavailable.value).isFalse()
    }

    @Test
    fun loadActiveStaff_reintento_exitoso_tras_stale_limpia_la_bandera() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.getActiveStaff(venueId) } returns
            Result.success(listOf(ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz")))
        val viewModel = createViewModel()
        viewModel.loadActiveStaff()
        coEvery { repository.getActiveStaff(venueId) } returns Result.failure(java.io.IOException("sin red"))
        viewModel.loadActiveStaff()
        assertThat(viewModel.activeStaffStale.value).isTrue() // precondición

        coEvery { repository.getActiveStaff(venueId) } returns
            Result.success(listOf(ActiveStaffMember(staffId = "staff-9", name = "Diego Ruiz"), ActiveStaffMember(staffId = "staff-10", name = "Fátima Flores")))
        viewModel.loadActiveStaff()

        assertThat(viewModel.activeStaff.value).hasSize(2)
        assertThat(viewModel.activeStaffStale.value).isFalse()
    }

    // endregion

    // region — Fase 3 (2026-08-03): SPLIT_BY_SEAT · UPDATE_DETAILS

    @Test
    fun splitOrderBySeat_exitoso_recarga_la_cuenta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.splitOrderBySeat(venueId, "orden-1") } returns
            Result.success(TablesRepository.SplitBySeatOutcome(queued = false, createdCount = 2, sourceSeat = 1))
        val viewModel = createViewModel()

        viewModel.splitOrderBySeat()

        coVerify(exactly = 1) { repository.splitOrderBySeat(venueId, "orden-1") }
        // init() + la recarga tras éxito = 2 llamadas a getOrder.
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.notice.value).contains("separada por asiento")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun splitOrderBySeat_encolado_sin_red_se_ve_como_pendiente_NUNCA_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.splitOrderBySeat(venueId, "orden-1") } returns
            Result.success(TablesRepository.SplitBySeatOutcome(queued = true, createdCount = null, sourceSeat = null))
        val viewModel = createViewModel()

        viewModel.splitOrderBySeat()

        assertThat(viewModel.notice.value).contains("Sin conexión")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun splitOrderBySeat_sesion_provisional_marca_error_sin_llamar_al_repositorio() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-uuid-123")
        val viewModel = createViewModel()

        viewModel.splitOrderBySeat()

        coVerify(exactly = 0) { repository.splitOrderBySeat(any(), any()) }
        assertThat(viewModel.error.value).contains("sincroniza")
    }

    @Test
    fun splitOrderBySeat_bloqueado_por_propiedad_de_mesa_no_llama_al_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero")))
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        val viewModel = createViewModel()

        viewModel.splitOrderBySeat()

        coVerify(exactly = 0) { repository.splitOrderBySeat(any(), any()) }
        assertThat(viewModel.error.value).contains("otro mesero")
    }

    @Test
    fun splitOrderBySeat_rechazado_por_menos_de_dos_asientos_marca_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.splitOrderBySeat(venueId, "orden-1") } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Se necesitan al menos dos asientos con artículos para dividir por puesto"))
        val viewModel = createViewModel()

        viewModel.splitOrderBySeat()

        assertThat(viewModel.error.value).contains("al menos dos asientos")
    }

    @Test
    fun updateOrderDetails_exitoso_recarga_la_cuenta() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.updateOrderDetails(venueId, "orden-1", false, "Cumpleaños de Ana", 6) } returns
            Result.success(TablesRepository.UpdateDetailsOutcome(queued = false))
        val viewModel = createViewModel()

        viewModel.updateOrderDetails("Cumpleaños de Ana", 6)

        coVerify(exactly = 1) { repository.updateOrderDetails(venueId, "orden-1", false, "Cumpleaños de Ana", 6) }
        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.notice.value).isEqualTo("Cambios guardados")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun updateOrderDetails_encolado_sin_red_se_ve_como_guardado_NUNCA_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.updateOrderDetails(venueId, "orden-1", false, "Ana", null) } returns
            Result.success(TablesRepository.UpdateDetailsOutcome(queued = true))
        val viewModel = createViewModel()

        viewModel.updateOrderDetails("Ana", null)

        assertThat(viewModel.notice.value).contains("Sin conexión")
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun updateOrderDetails_funciona_con_sesion_provisional() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-uuid-123")
        coEvery { repository.updateOrderDetails(venueId, "local-uuid-123", true, "Ana", 4) } returns
            Result.success(TablesRepository.UpdateDetailsOutcome(queued = true))
        val viewModel = createViewModel()

        viewModel.updateOrderDetails("Ana", 4)

        coVerify(exactly = 1) { repository.updateOrderDetails(venueId, "local-uuid-123", true, "Ana", 4) }
        assertThat(viewModel.error.value).isNull()
    }

    /** hz:d5513640:D2: sin internet la cuenta no carga: decía «Cambios guardados» con el nombre de antes arriba. Rechazado, se queda el suyo. */
    @Test
    fun D2_al_cambiarle_el_nombre_sin_internet_el_encabezado_ya_dice_el_nuevo() = runTest {
        tableSession.open(tableId = "b7", localOrderId = "local-uuid-123", tableNumber = "Barra 7", nombre = "Juan")
        coEvery { repository.updateOrderDetails(venueId, "local-uuid-123", true, "Ana", 4) } returns
            Result.success(TablesRepository.UpdateDetailsOutcome(queued = true))
        coEvery { repository.updateOrderDetails(venueId, "local-uuid-123", true, "Luis", 4) } returns
            Result.failure(TablesRepository.UpdateDetailsRejectedException("La cuenta ya está cerrada", null))
        val viewModel = createViewModel()
        assertThat(tableSession.current()!!.label).isEqualTo("Barra 7 · Juan") // lo que dice el menú de productos

        viewModel.updateOrderDetails("Ana", 4)
        viewModel.updateOrderDetails("Luis", 4)

        assertThat(tableSession.current()!!.label).isEqualTo("Barra 7 · Ana")
    }

    /** hz:d5513640:D2: con la cuenta ya cargada, el encabezado seguía con «Juan» y volver a abrir «Nombre y personas» lo mandaba detrás de «Pedro». */
    @Test
    fun D2_lo_cambiado_sin_internet_se_ve_en_la_cuenta_que_ya_estaba_cargada() = runTest {
        tableSession.start(TableSession.Active(tableId = "b7", tableNumber = "Barra 7", orderId = "orden-1", nombre = "Ana"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", customerName = "Juan", covers = 4))
        coEvery { repository.updateOrderDetails(venueId, "orden-1", false, any(), any()) } returns
            Result.success(TablesRepository.UpdateDetailsOutcome(queued = true))
        val viewModel = createViewModel()
        assertThat(tableSession.current()!!.label).isEqualTo("Barra 7 · Juan") // otro aparato le había cambiado el nombre

        viewModel.updateOrderDetails("Pedro", null)
        assertThat(viewModel.check.value!!.run { customerName to covers }).isEqualTo("Pedro" to 4)

        viewModel.updateOrderDetails(null, 2)
        assertThat(viewModel.check.value!!.run { customerName to covers }).isEqualTo("Pedro" to 2)
        assertThat(tableSession.current()!!.label).isEqualTo("Barra 7 · Pedro")

        viewModel.updateOrderDetails("", null)
        assertThat(viewModel.check.value!!.customerName).isNull()
    }

    @Test
    fun updateOrderDetails_rechazado_marca_error() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        coEvery { repository.updateOrderDetails(venueId, "orden-1", false, null, 999) } returns
            Result.failure(TablesRepository.UpdateDetailsRejectedException("covers inválido", "INVALID_PAYLOAD"))
        val viewModel = createViewModel()

        viewModel.updateOrderDetails(null, 999)

        assertThat(viewModel.error.value).contains("covers inválido")
    }

    @Test
    fun updateOrderDetails_bloqueado_por_propiedad_de_mesa_no_llama_al_repositorio() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero")))
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        val viewModel = createViewModel()

        viewModel.updateOrderDetails("Ana", 4)

        coVerify(exactly = 0) { repository.updateOrderDetails(any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).contains("otro mesero")
    }

    // endregion

    // region — "se quedó trabado" (founder, PAX en vivo): un envío lento
    // debe distinguirse de uno congelado, y un doble-tap nunca debe duplicar
    // la ronda. Ver KDoc de `TableOrderViewModel._sendTakingLong`.

    @Test
    fun ronda_lenta_enciende_la_senal_de_reafirmacion_pasado_el_umbral_y_la_apaga_al_terminar() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 3))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        // Servidor lento (ngrok/red real) — nunca responde antes del umbral
        // de reafirmación. classifyTablesSyncFailure ni siquiera entra en
        // juego aquí: esto es puramente "¿el mesero puede distinguir
        // 'sigue trabajando' de 'se congeló'?", no una falla de red.
        coEvery { repository.addItems(venueId, "orden-1", any(), 3, any(), any()) } coAnswers {
            delay(20_000)
            Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "i1", productId = "prod-1", quantity = 1))))
        }

        viewModel.sendRound()

        // Justo tras el tap: sigue enviando, pero AÚN no pasó el umbral — un
        // envío rápido normal nunca debe mostrar la señal de reafirmación.
        assertThat(viewModel.isSending.value).isTrue()
        assertThat(viewModel.sendTakingLong.value).isFalse()

        // Pasado el umbral, la petición SIGUE en vuelo — el mesero debe ver
        // una señal de "sigue trabajando", nunca un spinner mudo
        // indistinguible de "se congeló".
        advanceTimeBy(TableOrderViewModel.SEND_ROUND_REASSURANCE_DELAY_MS + 100)
        runCurrent()
        assertThat(viewModel.isSending.value).isTrue()
        assertThat(viewModel.sendTakingLong.value).isTrue()

        // Cuando por fin responde, la señal se apaga junto con isSending —
        // nunca se queda pegada en pantalla.
        advanceTimeBy(20_000)
        runCurrent()
        assertThat(viewModel.isSending.value).isFalse()
        assertThat(viewModel.sendTakingLong.value).isFalse()
        assertThat(viewModel.notice.value).isEqualTo("Ronda enviada a cocina")
    }

    @Test
    fun ronda_rapida_nunca_enciende_la_senal_de_reafirmacion() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 3))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        coEvery { repository.addItems(venueId, "orden-1", any(), 3, any(), any()) } returns Result.success(
            OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "i1", productId = "prod-1", quantity = 1))),
        )

        viewModel.sendRound()
        advanceTimeBy(TableOrderViewModel.SEND_ROUND_REASSURANCE_DELAY_MS + 100)
        runCurrent()

        assertThat(viewModel.sendTakingLong.value).isFalse()
    }

    @Test
    fun doble_tap_en_enviar_ronda_manda_addItems_UNA_sola_vez_nunca_duplica_la_ronda() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 3))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 3))
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        // Servidor lento — es justo la ventana donde un mesero impaciente
        // vuelve a tocar el botón mientras el primer tap sigue en vuelo.
        coEvery { repository.addItems(venueId, "orden-1", any(), 3, any(), any()) } coAnswers {
            delay(5_000)
            Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "i1", productId = "prod-1", quantity = 1))))
        }

        viewModel.sendRound() // primer tap
        viewModel.sendRound() // segundo tap, "impaciente", mientras el primero sigue en vuelo
        viewModel.sendRound() // por si las dudas, un tercero

        advanceTimeBy(5_100)
        runCurrent()

        coVerify(exactly = 1) { repository.addItems(venueId, "orden-1", any(), 3, any(), any()) }
        assertThat(viewModel.isSending.value).isFalse()
    }

    // endregion

    // region — PIN de gerente en la cortesía

    private fun conCuenta(): TableOrderViewModel {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        return createViewModel()
    }

    private val okComp = Result.success(TablesRepository.CompOutcome(queued = false, total = null, version = null))

    @Test
    fun con_permiso_no_pide_pin_ni_manda_header() = runTest {
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns okComp
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        coVerify(exactly = 1) { autorizacion.paraCortesia(venueId, "Para dar esta cortesía", false) }
        coVerify(exactly = 1) { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) }
        assertThat(viewModel.notice.value).isEqualTo("Cortesía aplicada")
    }

    /** hz:9a3fa1e1:D4 (N86, 23-dic): con internet lento, «Cortesía aplicada» salía junto a «Cobrar $119.00» mientras se releía. */
    @Test
    fun D4_tras_la_cortesia_la_cuenta_de_antes_no_vale_hasta_releerla() = runTest {
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns okComp
        val viewModel = conCuenta()
        val relectura = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { relectura.await() }
        assertThat(viewModel.porActualizar.value).isFalse()

        viewModel.compWholeOrder("Reclamo")
        assertThat(viewModel.porActualizar.value).isTrue()

        relectura.complete(Result.success(OrderDetail(id = "orden-1", total = BigDecimal.ZERO)))
        assertThat(viewModel.porActualizar.value).isFalse()
    }

    /** Auditoría r5 #2: la lectura que ya iba en camino al dar la cortesía trae la cuenta de antes; la que la confirma es la siguiente. */
    @Test
    fun D4_una_lectura_que_salio_antes_de_la_cortesia_no_la_da_por_releida() = runTest {
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns okComp
        val viewModel = conCuenta()
        val lecturas = ArrayDeque(List(2) { CompletableDeferred<Result<OrderDetail>>() })
        val pedidas = lecturas.toList()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas.removeFirst().await() }

        viewModel.loadCheck() // otro aparato mandó algo y la cuenta ya se está releyendo
        viewModel.compWholeOrder("Reclamo")
        pedidas[0].complete(Result.success(OrderDetail(id = "orden-1", total = BigDecimal("119.00"))))
        assertThat(viewModel.porActualizar.value).isTrue()

        pedidas[1].complete(Result.success(OrderDetail(id = "orden-1", total = BigDecimal.ZERO)))
        assertThat(viewModel.porActualizar.value).isFalse()
    }

    @Test
    fun sin_permiso_pide_pin_y_manda_token() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.ConPin("tok-1")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-1", any(), any()) } returns okComp
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        coVerify(exactly = 1) { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-1", any(), any()) }
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun negada_muestra_el_texto_y_no_llama_al_repositorio() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.Negada("Esta cortesía la da un gerente con su sesión")
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        coVerify(exactly = 0) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).isEqualTo("Esta cortesía la da un gerente con su sesión")
        assertThat(viewModel.isComping.value).isFalse()
    }

    @Test
    fun cancelada_no_llama_al_repositorio_ni_muestra_error_y_deja_isComping_en_false() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.Cancelada
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        coVerify(exactly = 0) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).isNull()
        assertThat(viewModel.isComping.value).isFalse()

        // una segunda cortesía sí arranca
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.NoHaceFalta
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns okComp
        viewModel.compWholeOrder("Reclamo")
        coVerify(exactly = 1) { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) }
    }

    @Test
    fun no_confirmada_muestra_el_texto_y_recarga_la_cuenta() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.ConPin("tok-1")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-1", any(), any()) } returns
            Result.failure(TablesRepository.NoConfirmadaException())
        val viewModel = conCuenta()
        clearMocks(repository, answers = false, recordedCalls = true)

        viewModel.compWholeOrder("Reclamo")

        assertThat(viewModel.error.value).isEqualTo("No pudimos confirmar la cortesía. Revisa la cuenta")
        coVerify(atLeast = 1) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.isComping.value).isFalse()
    }

    @Test
    fun `403_orders_comp_tras_NoHaceFalta_pide_pin_forzado_y_reintenta_una_vez`() = runTest {
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns
            Result.failure(PermisoRequeridoException("orders:comp", true, "x"))
        coEvery { autorizacion.paraCortesia(venueId, any(), true) } returns Autorizacion.ConPin("tok-2")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-2", any(), any()) } returns okComp
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        coVerify(exactly = 1) { autorizacion.paraCortesia(venueId, "Para dar esta cortesía", true) }
        coVerify(exactly = 1) { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-2", any(), any()) }
        assertThat(viewModel.notice.value).isEqualTo("Cortesía aplicada")
    }

    @Test
    fun segundo_403_no_reintenta_otra_vez_y_muestra_el_texto() = runTest {
        val e = PermisoRequeridoException("orders:comp", true, "Esta cortesía la da un gerente con su sesión")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns Result.failure(e)
        coEvery { autorizacion.paraCortesia(venueId, any(), true) } returns Autorizacion.ConPin("tok-2")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-2", any(), any()) } returns Result.failure(e)
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        coVerify(exactly = 1) { autorizacion.paraCortesia(venueId, any(), true) }
        coVerify(exactly = 2) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
        assertThat(viewModel.error.value).isEqualTo("No pudimos confirmar la cortesía. Revisa la cuenta")
        assertThat(viewModel.isComping.value).isFalse()
    }

    @Test
    fun conPin_primer_intento_403_es_NoConfirmada_recarga_y_no_pide_otra_vez() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.ConPin("tok-1")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-1", any(), any()) } returns
            Result.failure(PermisoRequeridoException("orders:comp", true, "x"))
        val viewModel = conCuenta()
        clearMocks(repository, answers = false, recordedCalls = true)

        viewModel.compWholeOrder("Reclamo")

        assertThat(viewModel.error.value).isEqualTo("No pudimos confirmar la cortesía. Revisa la cuenta")
        coVerify(atLeast = 1) { repository.getOrder(venueId, "orden-1") }
        coVerify(exactly = 1) { autorizacion.paraCortesia(any(), any(), any()) }
        assertThat(viewModel.isComping.value).isFalse()
    }

    @Test
    fun NoHaceFalta_403_luego_ConPin_403_es_NoConfirmada_recarga_y_sin_tercera_llamada() = runTest {
        val e = PermisoRequeridoException("orders:comp", true, "x")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns Result.failure(e)
        coEvery { autorizacion.paraCortesia(venueId, any(), true) } returns Autorizacion.ConPin("tok-2")
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", "tok-2", any(), any()) } returns Result.failure(e)
        val viewModel = conCuenta()
        clearMocks(repository, answers = false, recordedCalls = true)

        viewModel.compWholeOrder("Reclamo")

        assertThat(viewModel.error.value).isEqualTo("No pudimos confirmar la cortesía. Revisa la cuenta")
        coVerify(atLeast = 1) { repository.getOrder(venueId, "orden-1") }
        coVerify(exactly = 2) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun forzada_cancelada_es_silenciosa_e_isComping_false() = runTest {
        coEvery { repository.compOrder(venueId, "orden-1", emptyList(), "Reclamo", "staff-1", null, any(), any()) } returns
            Result.failure(PermisoRequeridoException("orders:comp", true, "x"))
        coEvery { autorizacion.paraCortesia(venueId, any(), true) } returns Autorizacion.Cancelada
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        assertThat(viewModel.error.value).isNull()
        assertThat(viewModel.isComping.value).isFalse()
        coVerify(exactly = 1) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun si_el_coordinador_lanza_se_muestra_error_e_isComping_false() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } throws IllegalStateException("boom")
        val viewModel = conCuenta()

        viewModel.compWholeOrder("Reclamo")

        assertThat(viewModel.error.value).isEqualTo("No se pudo aplicar la cortesía")
        assertThat(viewModel.isComping.value).isFalse()
    }

    /**
     * D4 (N86, 10-nov, TPV 2.18.0): con el PIN de gerente apagado, la 1.ª cortesía espera la red y la hoja se cierra; la
     * 2.ª, con «apagado» ya guardado, termina sin esperar nada. La pantalla observa el ViewModel con un colector que corre
     * DESPUÉS del toque (Compose), no dentro de él: eso es [observar]. Mirando [TableOrderViewModel.isComping], la 2.ª vez
     * nunca veía el true (la hoja se quedaba abierta tapando el aviso); por eso la hoja se cierra con
     * [TableOrderViewModel.compTerminadas].
     */
    private fun <T> TestScope.observar(flow: StateFlow<T>): List<T> {
        val vistos = mutableListOf<T>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { flow.collect { vistos += it } }
        runCurrent()
        return vistos
    }

    private val textoNegada = "Esta cortesía la da un gerente con su sesión"

    @Test
    fun D4_misma_pantalla_primera_vez_espera_la_red_segunda_contesta_al_instante_y_las_dos_terminan_y_avisan() = runTest {
        val red = CompletableDeferred<Autorizacion>()
        var llamadas = 0
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } coAnswers {
            if (++llamadas == 1) red.await() else Autorizacion.Negada(textoNegada)
        }
        val viewModel = conCuenta()
        val terminadas = observar(viewModel.compTerminadas)
        val avisos = observar(viewModel.error)

        // 1.ª: no hay nada guardado, espera la red.
        viewModel.compWholeOrder("Reclamo")
        runCurrent()
        red.complete(Autorizacion.Negada(textoNegada))
        runCurrent()
        assertThat(terminadas).containsExactly(0, 1).inOrder()
        viewModel.consumeError(textoNegada, 1) // la pantalla vacía el aviso al mostrarlo
        runCurrent()

        // 2.ª, en el mismo ViewModel: «apagado» ya guardado, termina dentro del toque.
        viewModel.compWholeOrder("Reclamo")
        runCurrent()
        assertThat(terminadas).containsExactly(0, 1, 2).inOrder()
        assertThat(avisos).containsExactly(null, textoNegada, null, textoNegada).inOrder()

        // 3.ª, con el aviso de la 2.ª aún en pantalla (sin vaciar): el error no cambia, sólo el contador. Por eso la
        // pantalla también repite el aviso con compTerminadas.
        viewModel.compWholeOrder("Reclamo")
        runCurrent()
        assertThat(terminadas).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(avisos).containsExactly(null, textoNegada, null, textoNegada).inOrder()
        coVerify(exactly = 0) { repository.compOrder(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun D4_el_aviso_viejo_no_vacia_uno_mas_nuevo_aunque_traiga_el_mismo_texto() = runTest {
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.Negada(textoNegada)
        val viewModel = conCuenta()
        viewModel.compWholeOrder("Reclamo") // 1.ª: la pantalla lo muestra con el contador en 1
        viewModel.compWholeOrder("Reclamo") // 2.ª: mismo texto, contador en 2, antes de que la pantalla recomponga

        viewModel.consumeError(textoNegada, 1) // vence el 1.er aviso
        assertThat(viewModel.error.value).isEqualTo(textoNegada)
        viewModel.consumeError("Otro aviso", 2)
        assertThat(viewModel.error.value).isEqualTo(textoNegada)
        viewModel.consumeError(textoNegada, 2) // la pantalla ya mostró el 2.º
        assertThat(viewModel.error.value).isNull()
    }

    @Test
    fun D4_con_la_pantalla_mirando_isComping_la_segunda_vez_no_se_ve_el_aplicando() = runTest {
        // La causa, fijada: si alguien vuelve a cerrar la hoja con la bajada de isComping, esto explica por qué no sirve.
        coEvery { autorizacion.paraCortesia(venueId, any(), false) } returns Autorizacion.Negada(textoNegada)
        val viewModel = conCuenta()
        val aplicando = observar(viewModel.isComping)

        viewModel.compWholeOrder("Reclamo")
        runCurrent()

        assertThat(aplicando).containsExactly(false)
        assertThat(viewModel.error.value).isEqualTo(textoNegada)
    }

    // endregion

    // region — D86: la pantalla de la mesa se pone al día sola y «Pagar» de una mesa abierta sin red

    @Test
    fun D86_mesa_abierta_sin_red_enseña_pagar_con_lo_que_le_mandó_esta_terminal() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        coEvery { syncOutbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) } returns "r1"
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            SyncIntentEntity(id = "abrir", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}"""),
            SyncIntentEntity(id = "r1", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"localOrderId":"local-1","items":[],"valorLocal":90.00}"""),
        )
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        viewModel.sendRound()

        val saldo = viewModel.saldoSinRed.value
        assertThat(saldo).isInstanceOf(SaldoSinRed.Conocido::class.java)
        assertThat((saldo as SaldoSinRed.Conocido).porPagar).isEqualTo(BigDecimal("90.00"))
        assertThat(checkoutButtonVisible(readOnlyForPayment = false, isProvisional = true, checkTotal = null, saldoProvisional = saldo.porPagar)).isTrue()
    }

    /** N86 sin internet, 23-dic: con la app reabierta y una ronda en la cola, tras cambiar las personas decía «Todavía no hay nada en esta cuenta». */
    @Test
    fun D2_reabierta_sin_red_dice_que_hay_una_ronda_y_cuantas_personas_son() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1", personas = 3)
        val cola = mutableListOf(
            SyncIntentEntity(id = "abrir", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1","covers":3}"""),
            SyncIntentEntity(id = "r1", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"localOrderId":"local-1","items":[]}"""),
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } answers { cola.toList() }
        coEvery { repository.updateOrderDetails(venueId, "local-1", true, null, 4) } answers {
            cola += SyncIntentEntity(id = "p", venueId = venueId, seq = 3, type = SyncIntentTypes.UPDATE_DETAILS, payloadJson = """{"localOrderId":"local-1","covers":4}""")
            Result.success(TablesRepository.UpdateDetailsOutcome(queued = true))
        }
        val viewModel = createViewModel()
        assertThat(viewModel.rondaSinSubir.value).isTrue()

        viewModel.updateOrderDetails(null, 4)
        viewModel.recalcularSaldoSinRed()

        assertThat(viewModel.saldoSinRed.value).isInstanceOf(SaldoSinRed.EnGris::class.java)
        assertThat(viewModel.rondaSinSubir.value).isTrue()
        assertThat(tableSession.current()?.personas).isEqualTo(4)
    }

    @Test
    fun D86_al_confirmarse_la_apertura_la_pantalla_lee_la_cuenta_sola() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", total = BigDecimal("20.00")))
        val viewModel = createViewModel()
        coVerify(exactly = 0) { repository.getOrder(any(), any()) }

        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 2)

        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }
        assertThat(viewModel.check.value?.total).isEqualTo(BigDecimal("20.00"))
        assertThat(viewModel.saldoSinRed.value).isNull()
    }

    @Test
    fun D86_al_volver_la_red_la_pantalla_lee_la_cuenta_sola() = runTest {
        val red = MutableStateFlow(NetworkInfo(type = NetworkType.WIFI, isMetered = false, isConnected = false, signalStrength = null))
        every { networkMonitor.isConnected() } returns false
        every { networkMonitor.networkStateFlow } returns red
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        createViewModel()
        coVerify(exactly = 1) { repository.getOrder(venueId, "orden-1") }

        red.value = red.value.copy(isConnected = true)

        coVerify(exactly = 2) { repository.getOrder(venueId, "orden-1") }
    }

    /** PAX, 23-dic: el Wi‑Fi nunca se cayó, sólo el SERVIDOR dejó de contestar: la cuenta se quedaba en «No se pudo cargar» hasta «Reintentar». */
    @Test
    fun D4_al_volver_a_contestar_el_servidor_la_cuenta_se_lee_sola() = runTest {
        conexion.updateState(hasInternet = true, hasServer = false)
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(java.io.IOException("timeout"))
        val viewModel = createViewModel()
        assertThat(viewModel.checkLoadFailed.value).isTrue()

        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        conexion.updateState(hasInternet = true, hasServer = true)

        assertThat(viewModel.check.value?.id).isEqualTo("orden-1")
        assertThat(viewModel.checkLoadFailed.value).isFalse()
    }

    // endregion

    @Test
    fun D86_r4_un_calculo_viejo_del_saldo_que_llega_tarde_no_esconde_pagar() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val apertura = SyncIntentEntity(id = "abrir", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}""")
        val ronda = SyncIntentEntity(id = "r1", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"localOrderId":"local-1","items":[],"valorLocal":100.00}""")
        val vieja = CompletableDeferred<Unit>()
        var consultas = 0
        // La primera consulta (antes de la ronda) tarda y llega al final, sin la ronda.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } coAnswers {
            consultas++
            if (consultas == 1) { vieja.await(); listOf(apertura) } else listOf(apertura, ronda)
        }
        coEvery { syncOutbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) } returns "r1"
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("100.00"))
        viewModel.sendRound()
        assertThat((viewModel.saldoSinRed.value as SaldoSinRed.Conocido).porPagar).isEqualTo(BigDecimal("100.00"))

        vieja.complete(Unit)

        assertThat((viewModel.saldoSinRed.value as SaldoSinRed.Conocido).porPagar).isEqualTo(BigDecimal("100.00"))
    }

    @Test
    fun D86_r5_2_si_la_apertura_se_confirma_antes_que_su_ronda_por_sincronizar_se_queda_hasta_que_suba() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        coEvery { syncOutbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) } returns "r1"
        val viewModel = createViewModel()
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("100.00"))
        viewModel.sendRound()
        assertThat(viewModel.queuedLines.value).hasSize(1)

        // La apertura sube, la ronda todavía no: el SERVIDOR devuelve la cuenta vacía.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns listOf(
            SyncIntentEntity(id = "r1", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"localOrderId":"local-1","items":[]}"""),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        pendingCart.promote("local-1", "orden-1") // las dos, como TableSyncCoordinator.onAck
        tableSession.promoteProvisional("local-1", "orden-1", "ORD-1", 2)

        assertThat(viewModel.queuedLines.value).hasSize(1)

        // Sube la ronda: la siguiente lectura sola ya la trae y «Por sincronizar» se va.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns emptyList()
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(viewModel.queuedLines.value).isEmpty()
    }

    @Test
    fun D86_r7_H2_cuando_la_ronda_sube_por_otro_camino_la_pantalla_se_relee_sola() = runTest {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val viewModel = createViewModel()
        // La ronda se encola sin red y aparece «Por sincronizar».
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "pending-0", productId = "prod-1", quantity = 1))))
        pendingCart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("100.00"))
        viewModel.sendRound()
        assertThat(viewModel.queuedLines.value).hasSize(1)

        // El trabajador la sube: la cola cambia y, tras la calma, la pantalla relee sola.
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", total = BigDecimal("100.00"), items = listOf(OrderDetailItem(id = "i1", productId = "prod-1", quantity = 1, total = BigDecimal("100.00")))))
        cambiosDeLaCola.value = 1
        testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertThat(viewModel.queuedLines.value).isEmpty()
        assertThat(viewModel.check.value?.total).isEqualTo(BigDecimal("100.00"))
    }

    // region — D16 (hz:033d44ca:D16): la ronda que cayó en una cuenta aparte se avisa en la cuenta cobrada

    /** El ACK de la ronda sin red tal cual lo grabó la N86 el 16-nov (acta de D7). Un reintento sólo trae `cuentaAparte.orderId`. */
    private fun ackDeRondaEnCuentaAparte(cuentaAparte: String = """{"total":89,"orderId":"O2","version":2,"orderNumber":"ORD-2"}""") = SyncIntentEntity(
        id = "ronda-sin-red", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"orderId":"O1"}""",
        status = SyncIntentEntity.STATUS_ACKED,
        resultJson = """{"total":25,"orderId":"O1","version":3,"cuentaAparte":$cuentaAparte}""",
    )

    private fun cuentaCobrada() = OrderDetail(
        id = "O1", total = BigDecimal("25.00"), amountLeft = BigDecimal.ZERO, paymentStatus = "PAID", version = 3,
        items = listOf(OrderDetailItem(id = "i1", productId = "coca", quantity = 1, total = BigDecimal("25.00"))),
    )

    /** La cuenta aparte como la lee el SERVIDOR (`getOrder`: `tableName` = «Mesa <número>»). */
    private fun cuentaAparteLeida(mesa: String = "mesa-5", nombreDeMesa: String = "Mesa M5", version: Int = 2) = OrderDetail(
        id = "O2", orderNumber = "ORD-2", total = BigDecimal("89.00"), amountLeft = BigDecimal("89.00"), paymentStatus = "PENDING",
        version = version, tableId = mesa, tableName = nombreDeMesa,
        items = listOf(OrderDetailItem(id = "i2", productId = "tacos", quantity = 1, total = BigDecimal("89.00"))),
    )

    /** Con [yaSeSabe] en `false`, otro aparato la cobró y esta terminal todavía la ve abierta: a una que ya ve cobrada no le manda rondas. */
    private fun enLaCuentaCobradaDeM5(yaSeSabe: Boolean = true) {
        tableSession.start(TableSession.Active(tableId = "mesa-5", tableNumber = "M5", areaName = "Barra", orderId = "O1", total = BigDecimal("25.00")))
        val cuenta = if (yaSeSabe) cuentaCobrada() else cuentaCobrada().copy(paymentStatus = "PENDING", amountLeft = BigDecimal("25.00"))
        coEvery { repository.getOrder(venueId, "O1") } returns Result.success(cuenta)
    }

    private fun calmaDeLaCola() {
        testDispatcher.scheduler.advanceTimeBy(com.jaac.avoqado_tpv.features.tables.data.CALMA_DE_LA_COLA_MS + 1)
        testDispatcher.scheduler.runCurrent()
    }

    /** hz:cf2c4372:D3: no dice el porqué (pudieron juntarla o separarla, no sólo cobrarla) ni una mesa que no conoce (la de ahora no es la de la cuenta aparte). */
    private val avisoDeM5 = "Tu ronda no se perdió: quedó en otra cuenta por $89.00."

    @Test
    fun D16_al_entrar_a_la_cuenta_cobrada_avisa_que_la_ronda_quedo_en_la_cuenta_aparte() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())

        val vm = createViewModel()

        assertThat(vm.cuentaAparte.value?.texto).isEqualTo(avisoDeM5)
        assertThat(vm.cuentaAparte.value?.orderId).isEqualTo("O2")
        // La cuenta que se ve sigue siendo la cobrada (el aviso no la cambia solo) y el aviso no le pregunta nada al SERVIDOR:
        // sólo dice lo que el ACK guardó, que ya no cambia (Codex r2).
        assertThat(tableSession.current()?.orderId).isEqualTo("O1")
        coVerify(exactly = 0) { repository.getOrder(venueId, "O2") }
    }

    @Test
    fun D16_el_ack_que_llega_con_la_pantalla_abierta_da_el_aviso() = runTest {
        enLaCuentaCobradaDeM5()
        val vm = createViewModel()
        assertThat(vm.cuentaAparte.value).isNull()

        // El trabajador sube la ronda con la pantalla abierta: el ACK se guarda en la cola y la cola avisa.
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        cambiosDeLaCola.value = 1
        calmaDeLaCola()

        assertThat(vm.cuentaAparte.value?.texto).isEqualTo(avisoDeM5)
    }

    /** Codex r1 #1: el ACK ya está en la cola, pero la relectura de la cuenta cobrada falla (timeout): el aviso sale igual. */
    @Test
    fun D16_el_aviso_sale_aunque_la_cuenta_cobrada_no_se_pueda_releer() = runTest {
        enLaCuentaCobradaDeM5()
        val vm = createViewModel()

        coEvery { repository.getOrder(venueId, "O1") } returns Result.failure(java.net.SocketTimeoutException("timeout"))
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        cambiosDeLaCola.value = 1
        calmaDeLaCola()

        assertThat(vm.cuentaAparte.value?.texto).isEqualTo(avisoDeM5)
    }

    @Test
    fun D16_el_reintento_que_solo_trae_el_id_avisa_sin_monto() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte("""{"orderId":"O2"}"""))

        val vm = createViewModel()

        assertThat(vm.cuentaAparte.value?.texto)
            .isEqualTo("Tu ronda no se perdió: quedó en otra cuenta.")
    }

    @Test
    fun D16_sin_ronda_en_cuenta_aparte_no_hay_aviso() = runTest {
        enLaCuentaCobradaDeM5()
        val vm = createViewModel()
        assertThat(vm.cuentaAparte.value).isNull()
    }

    @Test
    fun D16_abrir_la_cuenta_aparte_la_lee_y_la_carga_en_la_misma_mesa_con_el_carrito() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        coEvery { repository.getOrder(venueId, "O2") } returns Result.success(cuentaAparteLeida())
        val vm = createViewModel()
        // Lo que tenía sin mandar en la cuenta cobrada no se pierde: se va a la cuenta aparte.
        pendingCart.addSimple(productId = "agua", name = "Agua", unitPrice = BigDecimal("20.00"))
        tableSession.updatePartes(TableSession.PartesPorCobrar(faltan = 2, cobrado = BigDecimal("25.00")))

        vm.abrirCuentaAparte()

        val sesion = tableSession.current()!!
        assertThat(sesion.orderId).isEqualTo("O2")
        // hz:d0449812:D1: las personas que faltaban eran de la otra cuenta.
        assertThat(sesion.partes).isNull()
        assertThat(sesion.tableId).isEqualTo("mesa-5")
        assertThat(sesion.label).isEqualTo("Mesa M5 · Barra")
        assertThat(sesion.orderNumber).isEqualTo("ORD-2")
        assertThat(sesion.version).isEqualTo(2)
        assertThat(sesion.total).isEqualTo(BigDecimal("89.00"))
        assertThat(sesion.isProvisional).isFalse()
        assertThat(sesion.localOrderId).isNull()
        assertThat(sesion.mode).isEqualTo(TableSession.Mode.ORDERING)
        assertThat(vm.check.value?.id).isEqualTo("O2")
        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("agua")
        assertThat(vm.abriendoCuentaAparte.value).isFalse()
        // En la cuenta aparte (que debe) no hay aviso.
        assertThat(vm.cuentaAparte.value).isNull()
    }

    /** Codex r1 #3 y r2 #2: otro aparato movió la cuenta aparte a M6: se abre donde el SERVIDOR dice que está AL TOCAR. */
    @Test
    fun D16_si_movieron_la_cuenta_aparte_a_otra_mesa_se_abre_en_esa() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        coEvery { repository.getOrder(venueId, "O2") } returns Result.success(cuentaAparteLeida(mesa = "mesa-6", nombreDeMesa = "Mesa M6"))
        val vm = createViewModel()

        vm.abrirCuentaAparte()

        val sesion = tableSession.current()!!
        assertThat(sesion.tableId).isEqualTo("mesa-6")
        assertThat(sesion.label).isEqualTo("Mesa M6")
        assertThat(sesion.orderId).isEqualTo("O2")
    }

    @Test
    fun D16_si_no_se_puede_leer_la_cuenta_aparte_no_se_mueve_y_lo_dice() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        coEvery { repository.getOrder(venueId, "O2") } returns Result.failure(java.io.IOException("sin red"))
        val vm = createViewModel()
        pendingCart.addSimple(productId = "agua", name = "Agua", unitPrice = BigDecimal("20.00"))

        vm.abrirCuentaAparte()

        assertThat(tableSession.current()?.orderId).isEqualTo("O1")
        assertThat(vm.error.value).isEqualTo(TableOrderViewModel.NO_SE_ABRIO_LA_CUENTA_APARTE)
        assertThat(vm.cuentaAparte.value?.orderId).isEqualTo("O2") // el aviso se queda para volver a intentar
        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("agua")
        assertThat(vm.abriendoCuentaAparte.value).isFalse()
    }

    /**
     * Codex r3: otra ronda de esta terminal a la cobrada sigue sin subir (su reenvío dio RETRY). Esa ronda nombra la cobrada: en la
     * cuenta aparte nadie la vería («Por sincronizar» se vaciaba) ni frenaría su cobro. No se abre hasta que suba.
     */
    @Test
    fun D16_con_otra_ronda_de_la_cobrada_sin_subir_no_abre_la_cuenta_aparte() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        coEvery { repository.getOrder(venueId, "O2") } returns Result.success(cuentaAparteLeida())
        val vm = createViewModel()
        coEvery { syncOutbox.vivasQueMencionan(venueId, "O1") } returns listOf(
            SyncIntentEntity(id = "otra-ronda", venueId = venueId, seq = 3, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"orderId":"O1","items":[]}"""),
        )

        vm.abrirCuentaAparte()

        assertThat(tableSession.current()?.orderId).isEqualTo("O1")
        assertThat(vm.error.value).isEqualTo(TableOrderViewModel.ESPERA_A_QUE_SE_SUBA_PARA_ABRIR)
        assertThat(vm.cuentaAparte.value?.orderId).isEqualTo("O2")
        assertThat(vm.abriendoCuentaAparte.value).isFalse()
    }

    /** Codex r4: «Abrir» y «Enviar ronda» no se cruzan: una ronda nueva nunca nace para la cobrada a media apertura. */
    @Test
    fun D16_mientras_se_abre_la_cuenta_aparte_no_se_manda_una_ronda() = runTest {
        enLaCuentaCobradaDeM5(yaSeSabe = false)
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        val tarde = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "O2") } coAnswers { tarde.await() }
        val vm = createViewModel()
        pendingCart.addSimple(productId = "agua", name = "Agua", unitPrice = BigDecimal("20.00"))

        vm.abrirCuentaAparte()
        vm.sendRound()
        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { syncOutbox.enqueue(any(), any(), any(), any()) }

        tarde.complete(Result.success(cuentaAparteLeida()))
        runCurrent()
        assertThat(tableSession.current()?.orderId).isEqualTo("O2")
        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("agua")
    }

    @Test
    fun D16_mientras_se_manda_una_ronda_no_se_abre_la_cuenta_aparte() = runTest {
        enLaCuentaCobradaDeM5(yaSeSabe = false)
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        val enviando = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.addItems(venueId, "O1", any(), any(), any(), any()) } coAnswers { enviando.await() }
        val vm = createViewModel()
        pendingCart.addSimple(productId = "agua", name = "Agua", unitPrice = BigDecimal("20.00"))

        vm.sendRound()
        vm.abrirCuentaAparte()

        coVerify(exactly = 0) { repository.getOrder(venueId, "O2") }
        assertThat(tableSession.current()?.orderId).isEqualTo("O1")
        enviando.complete(Result.failure(java.io.IOException("sin red")))
        runCurrent()
    }

    // region — hz:403fe421:D6: salir de la mesa con productos sin enviar

    private fun mesaConDosCafes(): TableOrderViewModel {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val vm = createViewModel()
        repeat(2) { pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00")) }
        return vm
    }

    @Test
    fun D6_lo_capturado_sin_mandar_cuenta_por_piezas() = runTest {
        val vm = mesaConDosCafes()
        assertThat(vm.productosSinEnviar.value).isEqualTo(2)
        pendingCart.clear()
        assertThat(vm.productosSinEnviar.value).isEqualTo(0)
    }

    @Test
    fun D6_la_ronda_en_camino_no_se_pierde_al_salir_pero_lo_agregado_despues_si() = runTest {
        val enviando = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } coAnswers { enviando.await() }
        val vm = mesaConDosCafes()

        vm.sendRound()
        assertThat(vm.productosSinEnviar.value).isEqualTo(0) // ya está en la cola: salir no la tira
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        assertThat(vm.productosSinEnviar.value).isEqualTo(1)

        enviando.complete(Result.success(OrderDetail(id = "orden-1")))
        runCurrent()
        assertThat(vm.productosSinEnviar.value).isEqualTo(1)
    }

    @Test
    fun D6_si_el_servidor_rechaza_la_ronda_vuelve_a_contar_como_sin_enviar() = runTest {
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Producto agotado"))
        val vm = mesaConDosCafes()

        vm.sendRound()
        assertThat(vm.productosSinEnviar.value).isEqualTo(2)
    }

    /** La ronda queda en camino hasta que la prueba contesta por el SERVIDOR. */
    private fun servidorQueTarda() = CompletableDeferred<Result<OrderDetail>>().also { respuesta ->
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } coAnswers { respuesta.await() }
    }

    /** El «atrás» de la mesa: la pantalla se destruye. */
    private fun TableOrderViewModel.saleAlPlano() {
        exitToFloor()
        androidx.lifecycle.ViewModelStore().apply { put("cuenta", this@saleAlPlano) }.clear()
    }

    private fun vuelveAEntrar(): TableOrderViewModel {
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        return createViewModel()
    }

    @Test
    fun D6_salir_no_corta_el_envio_y_la_ronda_aceptada_no_vuelve_a_salir_por_enviar() = runTest {
        val servidor = servidorQueTarda()
        val vm = mesaConDosCafes()
        vm.sendRound()

        vm.saleAlPlano()
        assertThat(pendingCart.tieneSinEnviar("orden-1")).isTrue() // el plano no ofrece «Cobrar» sin ella
        servidor.complete(Result.success(OrderDetail(id = "orden-1", version = 8)))

        assertThat(pendingCart.tieneSinEnviar("orden-1")).isFalse()
        val otra = vuelveAEntrar()
        assertThat(otra.pendingLines.value).isEmpty()
        coVerify(exactly = 1) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { syncOutbox.dismissRejected(any(), any()) }
    }

    @Test
    fun D6_al_volver_a_entrar_con_la_ronda_en_camino_se_ve_enviando_y_no_se_manda_otra_vez() = runTest {
        val servidor = servidorQueTarda()
        mesaConDosCafes().apply { sendRound() }.saleAlPlano()

        val vm = vuelveAEntrar()
        assertThat(vm.isSending.value).isTrue()
        assertThat(vm.pendingLines.value.single().quantity).isEqualTo(2)
        assertThat(vm.productosSinEnviar.value).isEqualTo(0) // salir otra vez no pregunta
        pendingCart.addSimple(productId = "te", name = "Té", unitPrice = BigDecimal("30.00"))
        vm.sendRound()
        coVerify(exactly = 1) { repository.addItems(any(), any(), any(), any(), any(), any()) }

        servidor.complete(Result.success(OrderDetail(id = "orden-1", version = 8)))

        assertThat(vm.isSending.value).isFalse()
        assertThat(vm.notice.value).isEqualTo("Ronda enviada a cocina")
        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("te")
        assertThat(tableSession.current()?.version).isEqualTo(8)
    }

    @Test
    fun D6_rechazada_cuando_ya_salio_queda_en_acciones_rechazadas_y_no_por_enviar() = runTest {
        val servidor = servidorQueTarda()
        mesaConDosCafes().apply { sendRound() }.saleAlPlano()

        servidor.complete(Result.failure(BackendHttpException(statusCode = 400, message = "Producto agotado")))

        assertThat(pendingCart.tieneSinEnviar("orden-1")).isFalse()
        coVerify(exactly = 0) { syncOutbox.dismissRejected(any(), any()) } // se queda a la vista
    }

    @Test
    fun D6_rechazada_despues_de_la_salida_al_PIN_queda_en_acciones_rechazadas() = runTest {
        // Codex r6 #3: la sesión caducada quita la pantalla sin cerrar la mesa.
        val servidor = servidorQueTarda()
        val vm = mesaConDosCafes()
        vm.sendRound()
        androidx.lifecycle.ViewModelStore().apply { put("cuenta", vm) }.clear()

        servidor.complete(Result.failure(BackendHttpException(statusCode = 400, message = "Producto agotado")))

        assertThat(pendingCart.tieneSinEnviar("orden-1")).isFalse()
        coVerify(exactly = 0) { syncOutbox.dismissRejected(any(), any()) }
    }

    @Test
    fun D6_con_la_ronda_en_camino_no_se_cancela_la_cuenta() = runTest {
        // Codex r6 #5
        servidorQueTarda()
        val vm = mesaConDosCafes()
        vm.sendRound()

        vm.cancelOrder("se fueron")

        assertThat(vm.error.value).contains("Espera a que termine de enviarse")
        coVerify(exactly = 0) { repository.cancelOrder(any(), any(), any(), any(), any()) }
    }

    @Test
    fun D6_con_la_apertura_sin_confirmar_de_esa_mesa_la_cuenta_no_se_da_por_completa() = runTest {
        // Codex r6 #2: el plano ya trae la cuenta real, pero esta terminal no sabe que es la que abrió sin red.
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val apertura = SyncIntentEntity(
            id = "a1", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE,
            payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}""",
            createdAt = java.time.Instant.parse("2026-12-16T22:03:45.949Z").toEpochMilli(),
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "localOrderId") } returns listOf(apertura)

        // Sin nada colgando de ella no le falta nada a nadie: no frena la otra cuenta de la mesa (Codex r7 #3).
        assertThat(saldoDeMesaSinRed.pendienteDeSubir(venueId, "orden-1", mesa = "mesa-1")).isNull()
        coEvery { syncOutbox.vivasQueMencionan(venueId, "localOrderId") } returns listOf(
            apertura,
            SyncIntentEntity(
                id = "r1", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"localOrderId":"local-1"}""",
            ),
        )
        assertThat(saldoDeMesaSinRed.pendienteDeSubir(venueId, "orden-1", mesa = "mesa-1")).isNotNull()
        assertThat(saldoDeMesaSinRed.pendienteDeSubir(venueId, "orden-2", mesa = "mesa-2")).isNull()
        // La movieron de mesa antes de que llegara el acuse: se reconoce por la hora en que la abrió esta terminal (Codex r7 #2).
        assertThat(saldoDeMesaSinRed.pendienteDeSubir(venueId, "orden-1", mesa = "mesa-2", abiertaEn = "2026-12-16T22:03:45.949Z")).isNotNull()
        assertThat(saldoDeMesaSinRed.pendienteDeSubir(venueId, "orden-2", mesa = "mesa-2", abiertaEn = "2026-12-16T22:03:45.950Z")).isNull()
    }

    @Test
    fun D6_rechazada_con_la_cuenta_enfrente_vuelve_a_por_enviar_y_sale_de_acciones_rechazadas() = runTest {
        val llave = slot<String>()
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), capture(llave), any()) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Producto agotado"))
        val vm = mesaConDosCafes()

        vm.sendRound()

        assertThat(vm.error.value).isEqualTo("Producto agotado")
        assertThat(vm.pendingLines.value.single().quantity).isEqualTo(2)
        coVerify(exactly = 1) { syncOutbox.dismissRejected(venueId, llave.captured) }
    }

    @Test
    fun D6_rechazada_con_la_cuenta_tapada_por_otra_pantalla_queda_solo_en_acciones_rechazadas_y_lo_dice() = runTest {
        // Codex r7 #4: el recibo de un cobro que mandó el POS, o el menú, queda encima de la cuenta.
        val servidor = servidorQueTarda()
        val vm = mesaConDosCafes()
        vm.sendRound()
        vm.alDejarElFrente()

        servidor.complete(Result.failure(BackendHttpException(statusCode = 400, message = "Producto agotado")))

        assertThat(vm.pendingLines.value).isEmpty()
        assertThat(vm.error.value).contains("Acciones rechazadas")
        coVerify(exactly = 0) { syncOutbox.dismissRejected(any(), any()) }
    }

    @Test
    fun D6_si_no_se_pudo_sacar_de_acciones_rechazadas_no_regresa_tambien_a_por_enviar() = runTest {
        // Codex r7 #5: en un solo lugar.
        coEvery { syncOutbox.dismissRejected(any(), any()) } throws IllegalStateException("disco lleno")
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Producto agotado"))
        val vm = mesaConDosCafes()

        vm.sendRound()

        assertThat(vm.pendingLines.value).isEmpty()
        assertThat(vm.error.value).contains("Acciones rechazadas")
    }

    private fun rondaSinSubir(cuenta: String, estado: String = SyncIntentEntity.STATUS_PENDING) = listOf(
        SyncIntentEntity(
            id = "intent-id", venueId = venueId, seq = 2, type = SyncIntentTypes.ADD_ITEMS, status = estado,
            payloadJson = """{"orderId":"$cuenta","localOrderId":"$cuenta"}""",
        ),
    )

    @Test
    fun D6_con_una_ronda_sin_subir_cancelar_va_detras_de_ella_en_la_cola() = runTest {
        // Codex r7 #6
        coEvery { syncOutbox.porSubir(venueId) } returns rondaSinSubir("orden-1")
        coEvery { repository.cancelOrder(any(), any(), any(), any(), any()) } returns Result.success(TablesRepository.CancelOutcome(queued = true))
        mesaConDosCafes().cancelOrder("se fueron")

        coVerify(exactly = 1) { repository.cancelOrder(venueId, "orden-1", false, "se fueron", detrasDeLaCola = true) }
    }

    @Test
    fun D6_un_abono_sin_subir_de_otra_mesa_no_frena_cancelar_esta() = runTest {
        // Codex r11 #2
        coEvery { syncOutbox.porSubir(venueId) } returns rondaSinSubir("orden-9").map { it.copy(type = SyncIntentTypes.PAY_CASH) }
        coEvery { repository.cancelOrder(any(), any(), any(), any(), any()) } returns Result.success(TablesRepository.CancelOutcome(queued = false))
        mesaConDosCafes().cancelOrder("se fueron")

        coVerify(exactly = 1) { repository.cancelOrder(venueId, "orden-1", false, "se fueron", detrasDeLaCola = false) }
    }

    @Test
    fun D6_tras_reiniciar_la_cuenta_dice_que_falta_subir_una_ronda() = runTest {
        // Codex r11 #3 y r12 #3: también con un abono en la cola; un abono solo tiene su propio renglón.
        val ronda = rondaSinSubir("orden-1")
        val abono = ronda.map { it.copy(id = "abono", type = SyncIntentTypes.PAY_CASH) }
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns abono + ronda
        val vm = mesaConDosCafes()
        assertThat(vm.rondaSinSubir.value).isTrue()

        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns abono
        vm.loadCheck()
        assertThat(vm.rondaSinSubir.value).isFalse()
    }

    @Test
    fun D6_tras_reiniciar_sin_el_acuse_de_la_apertura_la_cuenta_tambien_lo_dice() = runTest {
        // Codex r13: el folio ya existe, pero la ronda sigue a nombre de la apertura local.
        val ronda = rondaSinSubir("local-1")
        val apertura = ronda.single().copy(
            id = "apertura", seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}""",
        )
        coEvery { syncOutbox.vivasQueMencionan(venueId, "localOrderId") } returns listOf(apertura) + ronda
        assertThat(mesaConDosCafes().rondaSinSubir.value).isTrue()
    }

    @Test
    fun D6_si_la_apertura_se_confirma_al_revisar_la_cola_el_abono_de_esa_mesa_tambien_espera() = runTest {
        // Codex r12 #1: el abono va a nombre de la apertura local; su folio se conoce justo después de leer la cola.
        var confirmada = false
        val apertura = rondaSinSubir("local-1", SyncIntentEntity.STATUS_ACKED).single()
            .copy(type = SyncIntentTypes.OPEN_TABLE, resultJson = """{"orderId":"orden-1"}""")
        coEvery { syncOutbox.aperturasConfirmadasConResultado(venueId, "orden-1") } answers { if (confirmada) listOf(apertura) else emptyList() }
        coEvery { syncOutbox.porSubir(venueId) } answers {
            confirmada = true
            rondaSinSubir("local-1").map { it.copy(type = SyncIntentTypes.PAY_CASH) }
        }
        coEvery { repository.cancelOrder(any(), any(), any(), any(), any()) } returns Result.success(TablesRepository.CancelOutcome(queued = true))
        mesaConDosCafes().cancelOrder("se fueron")

        coVerify(exactly = 1) { repository.cancelOrder(venueId, "orden-1", false, "se fueron", detrasDeLaCola = true) }
    }

    @Test
    fun D6_si_la_ronda_alcanza_a_subir_cancelar_va_directo() = runTest {
        val vm = mesaConDosCafes()
        coEvery { syncOutbox.porSubir(venueId) } returns rondaSinSubir("orden-1")
        coEvery { tableSyncCoordinator.replay(any()) } coAnswers {
            coEvery { syncOutbox.porSubir(venueId) } returns emptyList()
        }
        coEvery { repository.cancelOrder(any(), any(), any(), any(), any()) } returns Result.success(TablesRepository.CancelOutcome(queued = false))
        vm.cancelOrder("se fueron")

        coVerify(exactly = 1) { repository.cancelOrder(venueId, "orden-1", false, "se fueron", detrasDeLaCola = false) }
    }

    @Test
    fun D6_fusionar_una_mesa_con_su_ronda_sin_subir_va_detras_de_ella_en_la_cola() = runTest {
        coEvery { syncOutbox.porSubir(venueId) } returns rondaSinSubir("local-2") // a nombre de su apertura: no se sabe de qué cuenta es (Codex r9 #1)
        coEvery { repository.mergeOrders(any(), any(), any(), any()) } returns
            Result.success(TablesRepository.MergeOutcome(queued = true, targetTotal = null, mergedOrderNumber = null, tableFreed = null))
        val origen = CuentaParaJuntar(DiningTable(id = "mesa-2", number = "2"), OpenCheckSummary(id = "orden-2"))
        mesaConDosCafes().mergeOrders(origen)

        coVerify(exactly = 1) { repository.mergeOrders(venueId, "orden-1", "orden-2", detrasDeLaCola = true) }
    }

    @Test
    fun D6_si_rechazan_la_apertura_sin_red_su_ronda_deja_de_decir_por_sincronizar() = runTest {
        // Codex r7 #7
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        val vm = createViewModel()
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns rondaSinSubir("local-1")
        vm.sendRound()
        assertThat(vm.queuedLines.value.map { it.productId }).containsExactly("cafe")

        coEvery { syncOutbox.vivasQueMencionan(venueId, "local-1") } returns rondaSinSubir("local-1", SyncIntentEntity.STATUS_REJECTED)
        vm.recalcularSaldoSinRed()

        assertThat(vm.queuedLines.value).isEmpty()
        assertThat(vm.error.value).contains("Acciones rechazadas")
    }

    @Test
    fun D6_sobre_lo_capturado_por_otro_no_se_agrega_hasta_saber_de_quien_es_la_mesa() = runTest {
        // Codex r7 #1
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cuenta = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuenta.await() }
        pendingCart.ensureOrder("orden-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        val vm = createViewModel()
        assertThat(vm.esperaSaberDeQuienEs.value).isTrue()
        vm.sendRound() // Codex r8 #1
        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }

        cuenta.complete(Result.success(OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "yo", firstName = "Ana", lastName = "Ruiz"))))

        assertThat(vm.esperaSaberDeQuienEs.value).isFalse()
        assertThat(vm.readOnly.value).isFalse()
    }

    /**
     * hz:9a3fa1e1:D4: al abrir una mesa se entra directo al menú, y «Enviar ronda» se toca antes de que exista la cuenta: nace al regresar,
     * con el carrito lleno y sin saber todavía de quién es la mesa. Antes ese toque se perdía sin decir nada.
     */
    @Test
    fun D4_enviar_desde_el_menu_espera_a_saber_de_quien_es_la_mesa_y_la_manda_una_vez() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        val cuenta = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { cuenta.await() }
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns Result.success(OrderDetail(id = "orden-1", version = 2))
        pendingCart.ensureOrder("orden-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        val vm = createViewModel()

        vm.enviarDesdeElMenu()
        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }

        cuenta.complete(Result.success(OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "yo", firstName = "Ana", lastName = "Ruiz"))))
        coVerify(exactly = 1) { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) }
        assertThat(vm.pendingLines.value).isEmpty()
    }

    /** El aviso que se quedó a medias al salir a «Cobrar» se vacía, y no se lleva uno más nuevo. */
    @Test
    fun D4_vaciar_el_aviso_que_ya_se_mostro_no_borra_uno_mas_nuevo() = runTest {
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns Result.success(OrderDetail(id = "orden-1", version = 2))
        val vm = mesaConDosCafes().apply { sendRound() }

        vm.consumeNotice("Cuenta separada")
        assertThat(vm.notice.value).isEqualTo("Ronda enviada a cocina")
        vm.consumeNotice("Ronda enviada a cocina")
        assertThat(vm.notice.value).isNull()
    }

    /** N86, 23-dic: la caja acababa de cobrar la mesa, y el SERVIDOR dijo que no en 30 ms, antes de que la cuenta terminara de entrar. */
    @Test
    fun D4_la_ronda_del_menu_que_rechazan_vuelve_a_por_enviar_en_espanol_y_ya_no_se_manda_otra_vez() = runTest {
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = "Cannot add items to a paid order"))
        val vm = mesaConDosCafes()
        vm.alDejarElFrente() // el menú encima
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", paymentStatus = "PAID"))

        vm.enviarDesdeElMenu()

        assertThat(vm.pendingLines.value.single().quantity).isEqualTo(2)
        assertThat(vm.error.value).isEqualTo("Esta cuenta ya está cobrada.")
        assertThat(vm.check.value?.paymentStatus).isEqualTo("PAID")
        vm.sendRound()
        coVerify(exactly = 1) { repository.addItems(any(), any(), any(), any(), any(), any()) }
    }

    /** hz:2eb4740a:D13: el SERVIDOR no pudo comprobar un descuento; se lee su texto tal cual y el renglón vuelve con su «Quitar». */
    @Test
    fun D13_un_descuento_que_no_se_pudo_comprobar_dice_el_texto_del_servidor() = runTest {
        val texto = "Un descuento de esta ronda no se pudo comprobar. Quítalo y vuelve a enviarla."
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns
            Result.failure(BackendHttpException(statusCode = 400, message = texto, errorCode = "AUTO_DISCOUNT_INVALIDO"))
        val vm = mesaConDosCafes()
        pendingCart.addSimple(productId = "te", name = "Té", unitPrice = BigDecimal("50.00"), automatico = horaFeliz)

        vm.sendRound()

        assertThat(vm.error.value).isEqualTo(texto)
        assertThat(vm.pendingLines.value.map { it.automatico }).containsExactly(null, horaFeliz).inOrder()
    }

    /** Mesas por mesero, una ronda capturada en el menú y el SERVIDOR que no contesta de quién es la mesa. */
    private fun rondaDelMenuConElServidorMudo(sinBorradorAlEntrar: Boolean): TableOrderViewModel {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", sinBorradorAlEntrar = sinBorradorAlEntrar))
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { CompletableDeferred<Result<OrderDetail>>().await() }
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns Result.success(OrderDetail(id = "orden-1", version = 2))
        pendingCart.ensureOrder("orden-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        return createViewModel()
    }

    /** Auditoría r1 #1: la ronda ni salía ni se veía, y al salir de la mesa no se preguntaba por ella. */
    @Test
    fun D4_si_al_entrar_no_habia_nada_la_ronda_del_menu_sale_aunque_el_servidor_no_conteste() = runTest {
        val vm = rondaDelMenuConElServidorMudo(sinBorradorAlEntrar = true)
        assertThat(vm.productosSinEnviar.value).isEqualTo(1)

        vm.enviarDesdeElMenu()

        coVerify(exactly = 1) { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) }
        assertThat(vm.porMandar.value).isFalse()
        assertThat(vm.productosSinEnviar.value).isEqualTo(0)
    }

    @Test
    fun D4_si_ya_habia_algo_capturado_la_ronda_del_menu_espera_y_salir_pregunta() = runTest {
        val vm = rondaDelMenuConElServidorMudo(sinBorradorAlEntrar = false)
        assertThat(vm.productosSinEnviar.value).isEqualTo(0) // puede ser de otro mesero: no se cuenta como suyo

        vm.enviarDesdeElMenu()

        coVerify(exactly = 0) { repository.addItems(any(), any(), any(), any(), any(), any()) }
        assertThat(vm.porMandar.value).isTrue()
        assertThat(vm.productosSinEnviar.value).isEqualTo(1)
        // Auditoría r2 #3: salir no los borra, y la pregunta lo dice.
        assertThat(vm.esDeOtroMesero()).isTrue()
        vm.exitToFloor()
        assertThat(pendingCart.tieneSinEnviar("orden-1")).isTrue()
    }

    @Test
    fun D4_enviar_desde_el_menu_una_segunda_ronda_espera_a_que_llegue_la_primera() = runTest {
        val servidor = servidorQueTarda()
        val vm = mesaConDosCafes().apply { sendRound() }
        pendingCart.addSimple(productId = "te", name = "Té", unitPrice = BigDecimal("30.00"))

        vm.enviarDesdeElMenu()
        coVerify(exactly = 1) { repository.addItems(any(), any(), any(), any(), any(), any()) }

        servidor.complete(Result.success(OrderDetail(id = "orden-1", version = 2)))
        coVerify(exactly = 2) { repository.addItems(any(), any(), any(), any(), any(), any()) }
    }

    /** N86 con red lenta, 23-dic: la ronda ya estaba en cocina y durante 3 s la cuenta decía que no había nada o que se mandó sin conexión. */
    @Test
    fun D4_la_ronda_que_ya_entro_sigue_a_la_vista_hasta_que_la_cuenta_la_trae_aunque_una_lectura_falle() = runTest {
        val vm = mesaConDosCafes()
        val relectura = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } returns Result.success(OrderDetail(id = "orden-1", version = 2))
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { relectura.await() }

        vm.sendRound()

        assertThat(vm.isSending.value).isFalse()
        assertThat(vm.queuedLines.value).isEmpty()
        assertThat(vm.recienEnviadas.value.single().quantity).isEqualTo(2)

        relectura.complete(Result.failure(java.io.IOException("sin red")))
        assertThat(vm.recienEnviadas.value.single().quantity).isEqualTo(2)

        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1", version = 2, total = BigDecimal("80.00")))
        testDispatcher.scheduler.advanceTimeBy(RELECTURA_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertThat(vm.recienEnviadas.value).isEmpty()
        assertThat(vm.check.value?.total).isEqualTo(BigDecimal("80.00"))
    }

    /** Auditoría r4 #2: con red lenta la lectura que sale durante el envío ya trae la ronda y llega antes o después que su respuesta. */
    @Test
    fun D4_con_red_lenta_la_ronda_no_se_ve_dos_veces_aunque_la_lectura_salga_antes_de_que_conteste_el_envio() = runTest {
        val envio = servidorQueTarda()
        val vm = mesaConDosCafes()
        val lecturas = List(2) { CompletableDeferred<Result<OrderDetail>>() }
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { lecturas[0].await() } coAndThen { lecturas[1].await() }

        vm.sendRound()
        vm.loadCheck() // la dispara la cola, medio segundo después de guardar la ronda
        val ronda = slot<String>()
        coVerify { repository.addItems(venueId, "orden-1", any(), any(), capture(ronda), any()) }
        val conLaRonda = Result.success(
            OrderDetail(
                id = "orden-1", version = 2, total = BigDecimal("80.00"),
                items = listOf(OrderDetailItem(id = "i1", productName = "Café", quantity = 2, externalId = "sync:${ronda.captured}:0")),
            ),
        )

        // El envío contesta primero: queda en «Enviada a cocina» hasta que llega ESA lectura, sin esperar otra.
        envio.complete(Result.success(OrderDetail(id = "orden-1", version = 2)))
        assertThat(vm.recienEnviadas.value).hasSize(1)
        lecturas[0].complete(conLaRonda)
        assertThat(vm.check.value?.items).hasSize(1)
        assertThat(vm.recienEnviadas.value).isEmpty()
    }

    @Test
    fun D4_si_la_cuenta_llega_antes_que_la_respuesta_del_envio_la_ronda_se_ve_solo_en_la_cuenta() = runTest {
        val envio = servidorQueTarda()
        val vm = mesaConDosCafes()
        vm.sendRound()
        val ronda = slot<String>()
        coVerify { repository.addItems(venueId, "orden-1", any(), any(), capture(ronda), any()) }
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", version = 2, items = listOf(OrderDetailItem(id = "i1", externalId = "sync:${ronda.captured}:0"))),
        )
        assertThat(vm.pendingLines.value).hasSize(1)

        vm.loadCheck()
        assertThat(vm.pendingLines.value).isEmpty()
        assertThat(vm.isSending.value).isTrue()

        // Se perdió la respuesta: la cola la va a repetir con la misma llave, pero la cuenta ya la trae.
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns
            rondaSinSubir("orden-1").map { it.copy(id = ronda.captured) }
        envio.complete(Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "pending-0")))))
        assertThat(vm.queuedLines.value).isEmpty()
        assertThat(vm.recienEnviadas.value).isEmpty()
        vm.loadCheck()
        assertThat(vm.rondaSinSubir.value).isFalse()
    }

    /** Auditoría r4 #4: sin internet la cuenta de otro mesero no carga y se dejaba capturar con «Lo que agregues se guarda y sube solo.» */
    @Test
    fun D4_mientras_la_cuenta_no_carga_el_plano_dice_de_quien_es() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", meseroId = "luis", mesero = "Luis Paz"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(java.io.IOException("sin red"))
        val vm = createViewModel()

        assertThat(vm.readOnly.value).isTrue()
        assertThat(vm.lockOwnerName.value).isEqualTo("Luis Paz")

        // La cuenta ya leída manda: otro aparato me la pasó y el plano todavía no lo sabía.
        coEvery { repository.getOrder(venueId, "orden-1") } returns
            Result.success(OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "yo", firstName = "Ana", lastName = "Ruiz")))
        vm.loadCheck()
        assertThat(vm.readOnly.value).isFalse()
        assertThat(vm.lockOwnerName.value).isNull()
    }

    /** La ronda se guarda en la cola antes de mandarla; si la rechazan, la cuenta no puede decir que está guardada y va a subir. */
    @Test
    fun D4_la_ronda_en_camino_no_cuenta_como_mandada_sin_conexion() = runTest {
        val servidor = servidorQueTarda()
        val vm = mesaConDosCafes()
        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns rondaSinSubir("orden-1")

        vm.sendRound()
        vm.loadCheck()
        assertThat(vm.rondaSinSubir.value).isFalse()

        coEvery { syncOutbox.vivasQueMencionan(venueId, "orden-1") } returns emptyList()
        servidor.complete(Result.failure(RondaNoGuardadaException(IllegalStateException("disco lleno"))))
        assertThat(vm.pendingLines.value.single().quantity).isEqualTo(2)
        assertThat(vm.rondaSinSubir.value).isFalse()
    }

    @Test
    fun D6_si_la_terminal_no_pudo_guardar_la_ronda_vuelve_a_su_cuenta_aunque_ya_haya_salido() = runTest {
        // Codex r5 #1: no salió de la terminal ni está en la cola.
        val servidor = servidorQueTarda()
        mesaConDosCafes().apply { sendRound() }.saleAlPlano()

        servidor.complete(Result.failure(RondaNoGuardadaException(IllegalStateException("disco lleno"))))

        assertThat(vuelveAEntrar().pendingLines.value.single().quantity).isEqualTo(2)
    }

    @Test
    fun D6_un_error_inesperado_no_deja_la_mesa_enviando_para_siempre() = runTest {
        coEvery { repository.addItems(venueId, "orden-1", any(), any(), any(), any()) } throws IllegalStateException("bug")
        val vm = mesaConDosCafes()

        vm.sendRound()

        assertThat(vm.isSending.value).isFalse()
        assertThat(vm.queuedLines.value.single().quantity).isEqualTo(2)
    }

    @Test
    fun D6_lo_mandado_sin_red_sigue_a_la_vista_al_volver_a_entrar() = runTest {
        // Si la cuenta saliera vacía, el mesero lo capturaría otra vez y saldría doble al volver la red.
        val servidor = servidorQueTarda()
        mesaConDosCafes().apply { sendRound() }.saleAlPlano()
        servidor.complete(
            Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "pending-0", productId = "cafe", quantity = 2)))),
        )
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.failure(java.io.IOException("sin red"))

        val vm = vuelveAEntrar()

        assertThat(vm.queuedLines.value.single().quantity).isEqualTo(2)
        assertThat(vm.pendingLines.value).isEmpty()
    }

    @Test
    fun D6_la_ronda_de_una_mesa_no_avisa_ni_mueve_la_version_de_otra() = runTest {
        val servidor = servidorQueTarda()
        mesaConDosCafes().apply { sendRound() }.saleAlPlano()
        tableSession.start(TableSession.Active(tableId = "mesa-2", orderId = "orden-2", version = 1))
        coEvery { repository.getOrder(venueId, "orden-2") } returns Result.success(OrderDetail(id = "orden-2", version = 1))
        val vm = createViewModel()

        servidor.complete(Result.success(OrderDetail(id = "orden-1", version = 8)))

        assertThat(vm.notice.value).isNull()
        assertThat(tableSession.current()?.version).isEqualTo(1)
    }

    @Test
    fun D6_quien_solo_consulta_la_mesa_de_otro_no_le_tira_lo_capturado() = runTest {
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1", version = 1))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(
            OrderDetail(id = "orden-1", servedBy = OrderStaffSummary(id = "otro-mesero", firstName = "Fátima", lastName = "Flores")),
        )
        pendingCart.ensureOrder("orden-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        val vm = createViewModel()
        assertThat(vm.readOnly.value).isTrue()

        assertThat(vm.productosSinEnviar.value).isEqualTo(0) // no le pregunta por algo que no es suyo
        vm.exitToFloor()

        assertThat(pendingCart.tieneSinEnviar("orden-1")).isTrue()
    }

    @Test
    fun D6_con_mesas_por_mesero_salir_antes_de_que_cargue_la_cuenta_no_tira_lo_capturado() = runTest {
        // Codex r3 #2 y r5 #2: todavía no se sabe de quién es.
        ownershipFlow.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo")
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } coAnswers { CompletableDeferred<Result<OrderDetail>>().await() }
        pendingCart.ensureOrder("orden-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        val vm = createViewModel()

        assertThat(vm.check.value).isNull()
        assertThat(vm.productosSinEnviar.value).isEqualTo(0)
        assertThat(vm.readOnly.value).isFalse()
        vm.exitToFloor()

        assertThat(pendingCart.tieneSinEnviar("orden-1")).isTrue()
    }

    @Test
    fun D6_lo_guardado_de_una_mesa_sin_red_aparece_al_abrir_su_cuenta_real() = runTest {
        pendingCart.ensureOrder("local-1", mesaSinRed = "mesa-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        coEvery { syncOutbox.aperturasConfirmadasQueMencionan(venueId, "local-1") } returns listOf(
            SyncIntentEntity(
                id = "abrir", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, status = SyncIntentEntity.STATUS_ACKED,
                payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}""", resultJson = """{"orderId":"orden-1"}""",
            ),
        )
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))

        val vm = createViewModel()

        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("cafe")
    }

    @Test
    fun D6_lo_guardado_sin_red_aparece_antes_de_que_se_vea_la_cuenta_con_su_Pagar() = runTest {
        pendingCart.ensureOrder("local-1", mesaSinRed = "mesa-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        val lectura = CompletableDeferred<List<SyncIntentEntity>>()
        coEvery { syncOutbox.aperturasConfirmadasQueMencionan(venueId, "local-1") } coAnswers { lectura.await() }
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))

        val vm = createViewModel()
        assertThat(vm.check.value).isNull() // sin cuenta no hay «Pagar»

        lectura.complete(
            listOf(
                SyncIntentEntity(
                    id = "abrir", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, status = SyncIntentEntity.STATUS_ACKED,
                    payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}""", resultJson = """{"orderId":"orden-1"}""",
                ),
            ),
        )

        assertThat(vm.check.value).isNotNull()
        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("cafe")
    }

    @Test
    fun D6_el_acuse_que_llega_con_la_cuenta_abierta_trae_lo_guardado() = runTest {
        pendingCart.ensureOrder("local-1", mesaSinRed = "mesa-1")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        tableSession.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        coEvery { repository.getOrder(venueId, "orden-1") } returns Result.success(OrderDetail(id = "orden-1"))
        val vm = createViewModel()
        assertThat(vm.pendingLines.value).isEmpty()

        // Codex r3 #3: el acuse se guarda sin otro cambio en la cola; la primera foto ya lo trae.
        coEvery { syncOutbox.aperturasConfirmadasQueMencionan(venueId, "local-1") } returns listOf(
            SyncIntentEntity(
                id = "abrir", venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, status = SyncIntentEntity.STATUS_ACKED,
                payloadJson = """{"tableId":"mesa-1","localOrderId":"local-1"}""", resultJson = """{"orderId":"orden-1"}""",
            ),
        )
        advanceTimeBy(CALMA_DE_LA_COLA_MS + 1)
        runCurrent()

        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("cafe")
    }

    @Test
    fun D6_en_la_mesa_abierta_sin_red_un_disco_que_falla_devuelve_la_ronda() = runTest {
        tableSession.open(tableId = "mesa-1", localOrderId = "local-1")
        coEvery { syncOutbox.enqueue(any(), any(), any(), any()) } throws IllegalStateException("disco lleno")
        val vm = createViewModel()
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))

        vm.sendRound()

        assertThat(vm.pendingLines.value.map { it.productId }).containsExactly("cafe")
        assertThat(vm.queuedLines.value).isEmpty()
        assertThat(vm.error.value).contains("No se pudo guardar la ronda")
    }

    // endregion

    @Test
    fun D16_si_sale_de_la_cuenta_mientras_se_lee_la_aparte_no_la_abre() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        val tarde = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "O2") } coAnswers { tarde.await() }
        val vm = createViewModel()

        vm.abrirCuentaAparte()
        vm.abrirCuentaAparte() // doble toque: una sola lectura
        assertThat(vm.abriendoCuentaAparte.value).isTrue()
        vm.exitToFloor()
        tarde.complete(Result.success(cuentaAparteLeida()))
        runCurrent()

        assertThat(tableSession.current()).isNull()
        coVerify(exactly = 1) { repository.getOrder(venueId, "O2") }
    }

    @Test
    fun D16_una_lectura_vieja_de_la_cuenta_cobrada_no_se_pinta_sobre_la_cuenta_aparte() = runTest {
        enLaCuentaCobradaDeM5()
        coEvery { syncOutbox.confirmadasConCuentaAparte(venueId, any()) } returns listOf(ackDeRondaEnCuentaAparte())
        // La lectura al tocar «Abrir» contesta; la carga que sigue se queda esperando (la red está lenta).
        var lecturasDeO2 = 0
        val tardeO2 = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "O2") } coAnswers { if (++lecturasDeO2 == 1) Result.success(cuentaAparteLeida()) else tardeO2.await() }
        val vm = createViewModel()
        // Una relectura de la cobrada sale y tarda; mientras, la mesera abre la cuenta aparte.
        val tardeO1 = CompletableDeferred<Result<OrderDetail>>()
        coEvery { repository.getOrder(venueId, "O1") } coAnswers { tardeO1.await() }
        vm.actualizarCuenta()
        vm.abrirCuentaAparte()
        assertThat(tableSession.current()?.orderId).isEqualTo("O2")

        tardeO1.complete(Result.success(cuentaCobrada()))
        runCurrent()
        // La cuenta cobrada llega tarde: no se pinta ni le pone su versión (3) a la sesión de la cuenta aparte.
        assertThat(vm.check.value?.id).isEqualTo("O2")
        assertThat(tableSession.current()?.version).isEqualTo(2)
    }

    // endregion
}
