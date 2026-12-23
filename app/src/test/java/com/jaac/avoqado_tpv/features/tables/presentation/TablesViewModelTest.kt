package com.jaac.avoqado_tpv.features.tables.presentation

import com.jaac.avoqado_tpv.soltarMain
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.presentation.components.ScreenProfile
import com.jaac.avoqado_tpv.core.util.ConnectionState
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.Latido
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.PlanoGuardado
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SIN_AREA
import com.jaac.avoqado_tpv.features.tables.domain.model.SIN_MESA
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.TableOrder
import com.jaac.avoqado_tpv.features.tables.domain.model.TableTimeColors
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import com.jaac.avoqado_tpv.features.tables.data.Traslado
import org.junit.Test
import com.jaac.avoqado_tpv.features.tables.data.AperturaConfirmada
import com.jaac.avoqado_tpv.features.tables.data.CuentaSinSubir
import com.jaac.avoqado_tpv.features.tables.domain.TiempoEnMesa
import java.io.IOException
import java.math.BigDecimal

/**
 * `TablesScreen` view-state logic (Plan C, Task 6). Cubre lo que el plan pide
 * explícitamente: el toggle canvas/lista (default por tamaño de pantalla +
 * persistencia de la elección del usuario), el mapeo de estado de mesa, y el
 * render offline-first (nunca tapar un plano que ya cargó con una pantalla de
 * error — `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.3). La
 * corrección visual (colores, contraste, layout) se verifica en el
 * dispositivo, no aquí.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TablesViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val repository = mockk<TablesRepository>()
    private val coordinator = mockk<TableSyncCoordinator>()
    private val deviceInfoManager = mockk<DeviceInfoManager>()
    private val socketManager = mockk<SocketManager>()
    private val syncOutbox = mockk<SyncOutbox>()
    private val connectionStateManager = mockk<ConnectionStateManager>()
    private val pendingCart = PendingRoundCart()
    private val saldoDeMesaSinRed = mockk<SaldoDeMesaSinRed>()
    /** Lo guardado en la terminal: sobrevive a cada `createViewModel()`, como al cerrar y abrir Mesas. */
    private val guardado = mutableMapOf<String, String>()
    private val secureStorage = mockk<SecureStorage> {
        every { putString(any(), any()) } answers { guardado[firstArg()] = secondArg() }
        every { getString(any(), any()) } answers { guardado[firstArg()] ?: secondArg() }
        every { getStaffId() } returns "mesero-1"
    }
    /** El último plano que quedó en la terminal ([PlanoGuardado]). */
    private var plano: PlanoGuardado.Plano? = null
    private val planoGuardado = mockk<PlanoGuardado> {
        coEvery { guardar(any()) } answers { plano = firstArg() }
        coEvery { leer(any()) } answers { plano?.takeIf { it.venueId == firstArg<String>() } }
    }
    private val cambiosDeLaCola = MutableSharedFlow<Unit>()
    private val ownership = MutableStateFlow(TablesRepository.TableOwnership())
    /** El latido de la TPV: cada escritura trae si el SERVIDOR contestó (D13). Arranca con uno viejo que sí contestó. */
    private val latido = MutableStateFlow(Latido(escrituras = 5, contesto = true))
    /** Lo que pinta la franja de arriba de toda la app. */
    private val red = MutableStateFlow(ConnectionState())
    private lateinit var tableSession: TableSession
    private lateinit var socketEvents: MutableSharedFlow<SocketEvent>

    private val venueId = "venue-1"

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        clearMocks(repository, coordinator, deviceInfoManager, socketManager, syncOutbox, connectionStateManager)
        latido.value = Latido(escrituras = 5, contesto = true)
        every { connectionStateManager.latido } returns latido
        red.value = ConnectionState()
        every { connectionStateManager.connectionState } returns red
        ownership.value = TablesRepository.TableOwnership()
        every { repository.ownership } returns ownership
        every { repository.usarElGuardado(any(), any()) } returns Unit
        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(any(), any(), any()) } returns false
        every { saldoDeMesaSinRed.cambiosDeLaCola(any(), any()) } returns cambiosDeLaCola
        coEvery { saldoDeMesaSinRed.cuentasSinSubir(any(), any()) } returns emptyList()
        coEvery { saldoDeMesaSinRed.aperturasSubidas(any()) } returns 0
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(any()) } returns emptyList()
        coEvery { saldoDeMesaSinRed.cuentasPorSincronizar(any()) } returns emptySet()
        coEvery { saldoDeMesaSinRed.aperturaConfirmada(any(), any()) } returns null
        every { repository.tiempoEnMesa } returns MutableStateFlow(TiempoEnMesa())

        tableSession = TableSession()
        socketEvents = MutableSharedFlow()

        every { deviceInfoManager.getVenueId() } returns venueId
        every { socketManager.events } returns socketEvents
        coEvery { coordinator.replay(any()) } returns Unit
        // Sin rechazos por default (Task 9) — los tests dedicados al badge lo sobre-escriben.
        coEvery { syncOutbox.rejectedIntents(any()) } returns emptyList()
    }

    @After
    fun tearDown() {
        soltarMain()
    }

    private fun createViewModel(): TablesViewModel = TablesViewModel(
        tablesRepository = repository,
        tableSyncCoordinator = coordinator,
        tableSession = tableSession,
        deviceInfoManager = deviceInfoManager,
        socketManager = socketManager,
        syncOutbox = syncOutbox,
        connectionStateManager = connectionStateManager,
        pendingCart = pendingCart,
        saldoDeMesaSinRed = saldoDeMesaSinRed,
        secureStorage = secureStorage,
        planoGuardado = planoGuardado,
    )

    private fun table(
        id: String = "t1",
        number: String = "1",
        status: String = "AVAILABLE",
        areaId: String? = "a1",
        areaName: String? = "Terraza",
    ) = DiningTable(id = id, number = number, status = status, areaId = areaId, areaName = areaName)

    // region — defaultViewMode: literal del plan + extensión documentada

    @Test
    fun en_pantalla_chica_el_modo_por_default_es_LISTA() {
        // Un canvas de 20 mesas en 480x480 (NEXGO) es inoperable.
        assertThat(defaultViewMode(ScreenProfile.CompactSquare)).isEqualTo(TableViewMode.LIST)
    }

    @Test
    fun D4_la_PAX_y_la_N86_abren_igual_en_el_plano() {
        // Las dos miden 360 × 640 dp; por lo que ocupan sus barras la PAX cae en RegularPortrait y la N86 en CompactPortrait.
        assertThat(defaultViewMode(ScreenProfile.RegularPortrait)).isEqualTo(TableViewMode.CANVAS)
        assertThat(defaultViewMode(ScreenProfile.CompactPortrait)).isEqualTo(TableViewMode.CANVAS)
    }

    // endregion

    // region — el toggle persiste la elección del usuario

    @Test
    fun el_toggle_persiste_la_eleccion_del_usuario() = runTest {
        val vm = createViewModel()

        vm.setViewMode(TableViewMode.CANVAS)

        assertThat(vm.viewMode.value).isEqualTo(TableViewMode.CANVAS)
    }

    @Test
    fun initialize_no_pisa_la_eleccion_del_usuario_en_llamadas_posteriores() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.initialize(ScreenProfile.CompactSquare) // default → LIST
        vm.setViewMode(TableViewMode.CANVAS) // el usuario elige a mano
        vm.initialize(ScreenProfile.CompactSquare) // p.ej. una rotación re-dispara initialize()

        assertThat(vm.viewMode.value).isEqualTo(TableViewMode.CANVAS)
    }

    @Test
    fun D4_al_volver_a_Mesas_se_abre_como_se_dejo_y_cada_negocio_con_lo_suyo() = runTest {
        coEvery { repository.getTables(any()) } returns Result.success(listOf(table(id = "1", areaId = "barra"), table(id = "2", areaId = "salon")))
        coEvery { repository.getFloorElements(any()) } returns Result.success(emptyList())
        createViewModel().apply { setViewMode(TableViewMode.LIST); setAreaFilter("salon") }

        val otraVez = createViewModel().apply { initialize(ScreenProfile.RegularPortrait) }
        assertThat(otraVez.viewMode.value).isEqualTo(TableViewMode.LIST)
        assertThat(otraVez.uiState.value.selectedAreaId).isEqualTo("salon")

        every { deviceInfoManager.getVenueId() } returns "otro-negocio"
        val enOtroNegocio = createViewModel().apply { initialize(ScreenProfile.RegularPortrait) }
        assertThat(enOtroNegocio.viewMode.value).isEqualTo(TableViewMode.CANVAS)
        assertThat(enOtroNegocio.uiState.value.selectedAreaId).isNull()
    }

    @Test
    fun D4_volver_a_Todas_tambien_se_recuerda() = runTest {
        createViewModel().apply { setAreaFilter("salon"); setAreaFilter(null) }

        assertThat(createViewModel().uiState.value.selectedAreaId).isNull()
    }

    // endregion

    // region — mapeo de estado visual de mesa

    @Test
    fun mapea_los_4_status_crudos_del_server_al_estado_visual() {
        assertThat(tableDisplayStatus("AVAILABLE")).isEqualTo(TableDisplayStatus.FREE)
        assertThat(tableDisplayStatus("OCCUPIED")).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(tableDisplayStatus("RESERVED")).isEqualTo(TableDisplayStatus.RESERVED)
        assertThat(tableDisplayStatus("CLEANING")).isEqualTo(TableDisplayStatus.NEEDS_ATTENTION)
    }

    @Test
    fun un_status_desconocido_del_server_se_ve_como_NEEDS_ATTENTION_nunca_como_libre() {
        // El server agregó un status nuevo que esta TPV no conoce todavía —
        // nunca se debe esconder como si la mesa estuviera disponible.
        assertThat(tableDisplayStatus("SOME_NEW_STATUS")).isEqualTo(TableDisplayStatus.NEEDS_ATTENTION)
    }

    // endregion

    // region — DiningTable.displayStatus(): el dinero manda, no el status crudo
    // (mismo fix que avoqado-android/avoqado-ios 2026-07-28, mesa M2 $603.50)

    @Test
    fun mesa_status_AVAILABLE_con_cuenta_abierta_se_pinta_OCCUPIED_en_el_plano() {
        val m2 = table(status = "AVAILABLE").copy(currentOrder = TableOrder(id = "o1", orderNumber = "A-1", total = BigDecimal("603.50")))

        assertThat(m2.displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
    }

    @Test
    fun mesa_status_OCCUPIED_sin_ninguna_cuenta_abierta_se_pinta_LIBRE_drift_inverso() {
        val ghost = table(status = "OCCUPIED") // currentOrder/openOrders vacíos por default

        assertThat(ghost.displayStatus()).isEqualTo(TableDisplayStatus.FREE)
    }

    @Test
    fun mesa_RESERVED_sin_cuenta_sigue_pintandose_RESERVED() {
        val reserved = table(status = "RESERVED")

        assertThat(reserved.displayStatus()).isEqualTo(TableDisplayStatus.RESERVED)
    }

    @Test
    fun mesa_CLEANING_sin_cuenta_sigue_pintandose_NEEDS_ATTENTION() {
        val cleaning = table(status = "CLEANING")

        assertThat(cleaning.displayStatus()).isEqualTo(TableDisplayStatus.NEEDS_ATTENTION)
    }

    // endregion

    // region — agrupación por área (TablesUiState.areas)

    @Test
    fun D4_las_pestanas_van_en_el_orden_del_dueno_y_al_final_Sin_area_y_Sin_mesa() {
        val state = TablesUiState(
            tables = listOf(
                table(id = "b", number = "Barra 1", areaId = null, areaName = null).copy(isTabSlot = true),
                table(id = "4", areaId = null, areaName = null),
                table(id = "1", areaId = "a1", areaName = "Terraza").copy(areaSortOrder = 2),
                table(id = "2", areaId = "a1", areaName = "Terraza").copy(areaSortOrder = 2),
                // Sin orden propio (o con un SERVIDOR viejo) van primero y por nombre, sin que el acento cuente.
                table(id = "3", areaId = "a2", areaName = "Salón"),
                table(id = "5", areaId = "a3", areaName = "Ático"),
            ),
        )

        assertThat(state.areas.map { it.name }).containsExactly("Ático", "Salón", "Terraza", "Sin área", "Sin mesa").inOrder()
        assertThat(state.areas.takeLast(2).map { it.id }).containsExactly(SIN_AREA, SIN_MESA).inOrder()
    }

    @Test
    fun D4_el_plano_ensena_un_area_a_la_vez_y_la_lista_todas() {
        val state = TablesUiState(tables = listOf(table(id = "1", areaId = "b", areaName = "Barra"), table(id = "2", areaId = null, areaName = null)))

        assertThat(state.areaALaVista(TableViewMode.CANVAS)).isEqualTo("b")
        assertThat(state.areaALaVista(TableViewMode.LIST)).isNull()
        // «Sin área» se elige: antes su llave vacía era la misma que la de «Todas» y no filtraba nada.
        val sinArea = state.copy(selectedAreaId = SIN_AREA)
        assertThat(sinArea.areaALaVista(TableViewMode.CANVAS)).isEqualTo(SIN_AREA)
        assertThat(sinArea.areaALaVista(TableViewMode.LIST)).isEqualTo(SIN_AREA)
    }

    @Test
    fun D4_los_lugares_de_barra_no_se_cuentan_como_mesas() {
        val libre = table(id = "1")
        val lugares = List(30) { table(id = "b$it", number = "Barra $it", areaId = null).copy(isTabSlot = true) }

        assertThat(tablesSubtitle(listOf(libre) + lugares)).isEqualTo("1 libre")
    }

    // endregion

    // region — offline-first de LECTURA: nunca tapar un plano cargado con un error

    @Test
    fun al_cargar_con_exito_puebla_el_plano() = runTest {
        val tables = listOf(table())
        coEvery { repository.getTables(venueId) } returns Result.success(tables)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.tables).isEqualTo(tables)
        assertThat(vm.uiState.value.isLoading).isFalse()
        assertThat(vm.uiState.value.isOffline).isFalse()
        assertThat(vm.uiState.value.errorMessage).isNull()
    }

    @Test
    fun la_carga_inicial_en_frio_NUNCA_prende_isRefreshing_solo_isLoading() = runTest {
        // El spinner de pull-to-refresh es SOLO para el gesto manual con datos
        // ya en pantalla — el primer arranque en frío usa el loader de
        // pantalla completa (isLoading), nunca los dos indicadores a la vez.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    @Test
    fun refresh_con_datos_ya_cargados_prende_isRefreshing_mientras_dura_y_lo_apaga_al_terminar() = runTest {
        val tables = listOf(table())
        coEvery { repository.getTables(venueId) } returns Result.success(tables)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait) // primera carga: ya hay datos

        // El segundo refresco tarda un poco — para poder observar el estado
        // A MEDIA carga, no solo el final.
        coEvery { repository.getTables(venueId) } coAnswers {
            kotlinx.coroutines.delay(100)
            Result.success(tables)
        }

        vm.refresh()
        assertThat(vm.uiState.value.isRefreshing).isTrue() // a media carga
        assertThat(vm.uiState.value.isLoading).isFalse() // NUNCA el loader de pantalla completa aquí

        advanceTimeBy(101)

        assertThat(vm.uiState.value.isRefreshing).isFalse() // terminó
    }

    @Test
    fun un_refresh_manual_que_falla_tambien_apaga_isRefreshing() = runTest {
        val tables = listOf(table())
        coEvery { repository.getTables(venueId) } returns Result.success(tables)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh()

        assertThat(vm.uiState.value.isRefreshing).isFalse()
        assertThat(vm.uiState.value.isOffline).isTrue()
    }

    @Test
    fun sin_plano_cacheado_y_sin_red_muestra_error_con_reintentar() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        coEvery { repository.getFloorElements(venueId) } returns Result.failure(java.io.IOException("sin red"))
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.tables).isEmpty()
        assertThat(vm.uiState.value.errorMessage).isNotNull()
        assertThat(vm.uiState.value.isOffline).isFalse() // no hay nada que "seguir mostrando"
    }

    @Test
    fun con_plano_ya_cargado_un_refresco_fallido_NO_tapa_la_pantalla_con_un_error() = runTest {
        // 🔴 La regla de oro del módulo, aplicada a lectura: "offline es
        // estado normal, no error" — ver offline-first-y-hub-lan.md §2.3.
        val tables = listOf(table())
        coEvery { repository.getTables(venueId) } returns Result.success(tables)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait) // primera carga: éxito

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh() // segundo refresco: falla

        assertThat(vm.uiState.value.tables).isEqualTo(tables) // el plano sigue ahí
        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.uiState.value.errorMessage).isNull() // NUNCA un error duro
    }

    // region — hz:518a5782:D2: al volver el SERVIDOR, la lista se pone al día sola aunque el socket nunca se haya caído

    /** El plano cargado y luego un refresco que falla sin red: «Mostrando el último plano guardado». */
    private fun conLaListaViejaSinRed(): TablesViewModel {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh()
        assertThat(vm.uiState.value.isOffline).isTrue()
        return vm
    }

    @Test
    fun con_el_aviso_de_plano_guardado_cada_latido_que_contesta_lo_vuelve_a_pedir_hasta_que_llega() = runTest {
        // PAX, 7-dic: el aviso llegó sin red, su recarga falló y la pantalla se quedó en «Mostrando el último plano guardado»;
        // el socket sobrevivió, así que no hubo `Connected` que la repitiera (más de 3 min con el total viejo).
        val vm = conLaListaViejaSinRed()
        latido.value = Latido(escrituras = 6, contesto = false) // sigue sin red: no se pide nada
        coVerify(exactly = 2) { repository.getTables(venueId) }

        latido.value = Latido(escrituras = 7, contesto = true) // contesta, pero Mesas sigue fallando (corte corto, otro bache)
        coVerify(exactly = 3) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.isOffline).isTrue()

        val alDia = listOf(table(id = "nueva"))
        coEvery { repository.getTables(venueId) } returns Result.success(alDia)
        latido.value = Latido(escrituras = 8, contesto = true) // el siguiente latido lo vuelve a pedir y llega

        assertThat(vm.uiState.value.tables).isEqualTo(alDia)
        assertThat(vm.uiState.value.isOffline).isFalse()
        coVerify(exactly = 4) { repository.getTables(venueId) }

        latido.value = Latido(escrituras = 9, contesto = true) // ya al día: se apaga solo
        coVerify(exactly = 4) { repository.getTables(venueId) }
    }

    @Test
    fun sin_plano_por_falta_de_red_al_volver_el_servidor_la_lista_aparece_sola() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        coEvery { repository.getFloorElements(venueId) } returns Result.failure(java.io.IOException("sin red"))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        assertThat(vm.uiState.value.errorMessage).isNotNull()

        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        latido.value = Latido(escrituras = 6, contesto = true)

        assertThat(vm.uiState.value.tables).hasSize(1)
        assertThat(vm.uiState.value.errorMessage).isNull()
    }

    @Test
    fun con_la_pantalla_al_dia_el_latido_no_pide_nada() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        createViewModel().initialize(ScreenProfile.RegularPortrait)

        latido.value = Latido(escrituras = 6, contesto = false)
        latido.value = Latido(escrituras = 7, contesto = true)
        latido.value = Latido(escrituras = 8, contesto = true)

        coVerify(exactly = 1) { repository.getTables(venueId) }
    }

    @Test
    fun el_primer_latido_no_pide_otra_vez_mientras_carga_la_primera_vez() = runTest {
        // Codex r3 #4: el mesero entra a Mesas antes del primer latido y ve «Cargando plano de mesas…».
        val primera = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { primera.await() }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        latido.value = Latido(escrituras = 6, contesto = true)

        coVerify(exactly = 1) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.isLoading).isTrue()
        primera.complete(Result.success(listOf(table())))
    }

    @Test
    fun con_un_reintentar_en_camino_el_latido_no_pide_otra_vez() = runTest {
        // Codex r1 #4: sin plano, el mesero toca «Reintentar» y ve «Cargando plano de mesas…».
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        val delMesero = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { delMesero.await() }
        vm.refresh()

        latido.value = Latido(escrituras = 6, contesto = true)

        coVerify(exactly = 2) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.isLoading).isTrue()
        delMesero.complete(Result.success(listOf(table())))
        assertThat(vm.uiState.value.isLoading).isFalse()
    }

    @Test
    fun con_la_carga_del_latido_en_camino_otro_latido_no_la_encima() = runTest {
        val vm = conLaListaViejaSinRed()
        val lenta = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { lenta.await() }

        latido.value = Latido(escrituras = 6, contesto = true)
        latido.value = Latido(escrituras = 7, contesto = true)

        coVerify(exactly = 3) { repository.getTables(venueId) }
        lenta.complete(Result.success(listOf(table(id = "nueva"))))
        assertThat(vm.uiState.value.isOffline).isFalse()
    }

    @Test
    fun una_carga_vieja_que_sigue_en_camino_no_frena_al_latido() = runTest {
        // Codex r5 #1: la carga del socket sigue en camino cuando el latido contesta. Desde hz:518a5782:D8 una lista fallida ya no
        // espera la decoración (se cancela), así que lo que sigue en camino es la lista misma, con un plano más viejo.
        val vm = conLaListaViejaSinRed()
        val lista = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { lista.await() }
        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801) // la del socket: la lista sigue en camino

        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))
        latido.value = Latido(escrituras = 6, contesto = true)

        coVerify(exactly = 4) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.tables.single().id).isEqualTo("nueva")
        lista.complete(Result.success(listOf(table(id = "vieja")))) // D88: la vieja no tapa el plano bueno
        assertThat(vm.uiState.value.tables.single().id).isEqualTo("nueva")
    }

    @Test
    fun con_un_aviso_del_socket_en_su_espera_el_latido_no_pide_aparte_ni_la_retrasa() = runTest {
        // Codex r1 #3 y r3 #3: vuelve la red y llegan casi juntos el `Connected` del socket y el latido.
        val vm = conLaListaViejaSinRed()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))

        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(750)
        latido.value = Latido(escrituras = 6, contesto = true)
        advanceTimeBy(51) // a los 801 ms del aviso, como siempre

        coVerify(exactly = 3) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.tables.single().id).isEqualTo("nueva")
    }

    // endregion

    // region — hz:518a5782:D8: con el SERVIDOR colgado, el aviso no espera a la decoración del plano

    /** El SERVIDOR colgado: cada petición espera su tope (25 s en la PAX) y falla. */
    private fun servidorColgado() {
        coEvery { repository.getTables(venueId) } coAnswers {
            kotlinx.coroutines.delay(25_000)
            Result.failure(java.io.IOException("timeout"))
        }
        coEvery { repository.getFloorElements(venueId) } coAnswers {
            kotlinx.coroutines.delay(25_000)
            Result.failure(java.io.IOException("timeout"))
        }
    }

    @Test
    fun con_el_servidor_colgado_el_aviso_sale_al_fallar_la_lista_no_50_s_despues() = runTest {
        // PAX, 8-dic: la lista (25 s) y luego la decoración (otros 25 s), una tras otra: 50 s con el total viejo y sin aviso.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        servidorColgado()

        vm.initialize(ScreenProfile.RegularPortrait) // el regreso a Mesas: recarga callada
        advanceTimeBy(25_001)

        assertThat(vm.uiState.value.isOffline).isTrue()
    }

    @Test
    fun con_la_lista_fallida_la_decoracion_no_deja_la_carga_viva_y_el_latido_vuelve_a_pedir() = runTest {
        val vm = conLaListaViejaSinRed()
        servidorColgado()
        // La decoración no se vence nunca: sólo la cancelación deja terminar la carga (Codex D8 r1: con 25 s pasaba sin cancel()).
        coEvery { repository.getFloorElements(venueId) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        latido.value = Latido(escrituras = 6, contesto = true) // primera vuelta: también se cuelga
        advanceTimeBy(25_001)

        latido.value = Latido(escrituras = 7, contesto = true) // la siguiente vuelta ya no la frena una carga que sigue viva

        coVerify(exactly = 4) { repository.getTables(venueId) }
    }

    @Test
    fun con_red_lenta_la_lista_y_la_decoracion_se_piden_a_la_vez() = runTest {
        coEvery { repository.getTables(venueId) } coAnswers {
            kotlinx.coroutines.delay(3_000)
            Result.success(listOf(table(id = "nueva")))
        }
        // Codex r3: con una pared de verdad, para que la prueba falle si el dibujo dejara de pedirse o de pintarse.
        val pared = mockk<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>(relaxed = true)
        coEvery { repository.getFloorElements(venueId) } coAnswers {
            kotlinx.coroutines.delay(3_000)
            Result.success(listOf(pared))
        }
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)
        advanceTimeBy(3_001)

        assertThat(vm.uiState.value.isLoading).isFalse()
        assertThat(vm.uiState.value.tables.single().id).isEqualTo("nueva")
        assertThat(vm.uiState.value.floorElements).containsExactly(pared)
    }

    @Test
    fun al_volver_el_aviso_se_queda_2_s_como_plano_al_dia_y_luego_se_va() = runTest {
        // PAX, 8-dic (caso 6a de D2): el aviso se iba de golpe, la lista subía ~120 px y el toque a «Reintentar» cayó en un filtro.
        val vm = conLaListaViejaSinRed()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))

        latido.value = Latido(escrituras = 6, contesto = true)

        assertThat(vm.uiState.value.isOffline).isFalse()
        assertThat(vm.uiState.value.planAlDia).isTrue()
        advanceTimeBy(1_999)
        assertThat(vm.uiState.value.planAlDia).isTrue()
        advanceTimeBy(2)
        assertThat(vm.uiState.value.planAlDia).isFalse()
    }

    @Test
    fun una_lista_que_llego_antes_de_un_fallo_y_se_pinta_despues_no_dice_plano_al_dia() = runTest {
        // Codex D8 r1 #1: la lista llegó antes del corte y la carga esperaba la decoración; mientras, una recarga posterior falló.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "de antes")))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        val decoracion = CompletableDeferred<Result<List<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>>>()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "antes del corte")))
        coEvery { repository.getFloorElements(venueId) } coAnswers { decoracion.await() }
        vm.initialize(ScreenProfile.RegularPortrait) // regreso a Mesas: la lista llega y espera la decoración
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh() // se corta: falla
        assertThat(vm.uiState.value.isOffline).isTrue()

        decoracion.complete(Result.success(emptyList()))

        assertThat(vm.uiState.value.tables.single().id).isEqualTo("antes del corte") // D88: es más nueva que la que se veía
        assertThat(vm.uiState.value.isOffline).isTrue() // la última petición falló: el aviso sigue y el latido sigue pidiendo
        assertThat(vm.uiState.value.planAlDia).isFalse()
    }

    @Test
    fun si_falla_otra_vez_dentro_de_los_2_s_el_verde_se_apaga() = runTest {
        // Codex D8 r1 #2: «Mesas actualizadas» junto a un fallo nuevo.
        val vm = conLaListaViejaSinRed()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))
        latido.value = Latido(escrituras = 6, contesto = true)
        assertThat(vm.uiState.value.planAlDia).isTrue()

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh()

        assertThat(vm.uiState.value.planAlDia).isFalse()
        assertThat(vm.uiState.value.isOffline).isTrue()
    }

    @Test
    fun una_recarga_que_no_venia_del_aviso_no_pinta_plano_al_dia() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.planAlDia).isFalse()
    }

    @Test
    fun si_se_vuelve_a_caer_y_a_volver_el_plano_al_dia_cuenta_sus_2_s_desde_la_ultima_vuelta() = runTest {
        val vm = conLaListaViejaSinRed()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        latido.value = Latido(escrituras = 6, contesto = true)
        advanceTimeBy(1_500)

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh()
        assertThat(vm.uiState.value.isOffline).isTrue()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        vm.refresh()
        advanceTimeBy(1_000) // la primera vuelta ya cumplió sus 2 s: no apaga la segunda

        assertThat(vm.uiState.value.planAlDia).isTrue()
    }

    // endregion

    // region — hz:9a3fa1e1:D4: un solo aviso de conexión a la vez

    @Test
    fun D4_sin_conexion_lo_dice_la_franja_de_arriba_y_el_aviso_del_plano_no_se_le_encima() = runTest {
        red.value = ConnectionState(hasInternet = false)
        val vm = conLaListaViejaSinRed()
        advanceTimeBy(60_000)
        assertThat(vm.avisaDelPlano.value).isFalse()

        // Vuelve la red y el plano llega 3 s después: ni naranja ni verde, que la lista no brinque.
        red.value = ConnectionState()
        advanceTimeBy(3_000)
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))
        latido.value = Latido(escrituras = 6, contesto = true)

        assertThat(vm.uiState.value.isOffline).isFalse()
        advanceTimeBy(60_000)
        assertThat(vm.avisaDelPlano.value).isFalse()
    }

    @Test
    fun D4_con_conexion_pero_sin_plano_el_aviso_sale_a_los_4_s_y_se_va_en_verde() = runTest {
        val vm = conLaListaViejaSinRed()
        advanceTimeBy(3_999)
        assertThat(vm.avisaDelPlano.value).isFalse()
        advanceTimeBy(2)
        assertThat(vm.avisaDelPlano.value).isTrue()

        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))
        vm.refresh()

        assertThat(vm.uiState.value.planAlDia).isTrue()
        assertThat(vm.avisaDelPlano.value).isTrue() // «Mesas actualizadas», en el lugar del naranja
        advanceTimeBy(2_001)
        assertThat(vm.avisaDelPlano.value).isFalse()
    }

    @Test
    fun D4_si_la_conexion_se_cae_con_el_aviso_puesto_se_quita_y_queda_solo_el_de_arriba() = runTest {
        val vm = conLaListaViejaSinRed()
        advanceTimeBy(4_001)
        assertThat(vm.avisaDelPlano.value).isTrue()

        red.value = ConnectionState(hasServer = false)

        assertThat(vm.avisaDelPlano.value).isFalse()
    }

    // endregion

    @Test
    fun refresh_drena_el_outbox_antes_de_pedir_el_plano() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        coVerify(exactly = 1) { coordinator.replay(venueId) }
    }

    @Test
    fun un_replay_que_falla_no_tumba_el_refresco_del_plano() = runTest {
        // replay() es best-effort — si truena (bug propio, lo que sea), el
        // refresco de mesas se sigue de todos modos.
        coEvery { coordinator.replay(any()) } throws RuntimeException("boom")
        val tables = listOf(table())
        coEvery { repository.getTables(venueId) } returns Result.success(tables)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.tables).isEqualTo(tables)
        assertThat(vm.uiState.value.errorMessage).isNull()
    }

    // endregion

    // region — TableSession: resaltar "tu mesa"

    @Test
    fun refleja_la_mesa_de_la_sesion_activa_de_este_dispositivo() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        tableSession.start(TableSession.Active(tableId = "mesa-9", orderId = "orden-1"))

        assertThat(vm.uiState.value.activeSessionTableId).isEqualTo("mesa-9")
    }

    @Test
    fun sin_sesion_activa_activeSessionTableId_es_null() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.activeSessionTableId).isNull()
    }

    // endregion

    // region — tiempo real: socket dispara un refresco debounced

    @Test
    fun un_cambio_de_status_por_socket_dispara_un_refresco_tras_el_debounce() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        coVerify(exactly = 1) { repository.getTables(venueId) } // solo la carga inicial hasta aquí

        val refreshedTables = listOf(table(id = "new"))
        coEvery { repository.getTables(venueId) } returns Result.success(refreshedTables)

        socketEvents.emit(
            SocketEvent.TableStatusChange(type = "status", userId = "u1", role = "WAITER", tableId = "t1", venueId = venueId, timestamp = ""),
        )
        advanceTimeBy(801)

        assertThat(vm.uiState.value.tables).isEqualTo(refreshedTables)
        coVerify(exactly = 2) { repository.getTables(venueId) }
    }

    @Test
    fun D7_cuando_el_dueno_guarda_el_plano_en_el_panel_mesas_se_vuelve_a_pedir() = runTest {
        // hz:518a5782:D7: el DUEÑO agrega una mesa en «Plano de mesas» › «Guardar»; el SERVIDOR avisa `floor_plan_updated`.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        coVerify(exactly = 1) { repository.getTables(venueId) }

        val conLaNueva = listOf(table(), table(id = "t2", number = "2"))
        coEvery { repository.getTables(venueId) } returns Result.success(conLaNueva)
        socketEvents.emit(SocketEvent.FloorPlanUpdated)
        advanceTimeBy(801)

        assertThat(vm.uiState.value.tables).isEqualTo(conLaNueva)
        coVerify(exactly = 2) { repository.getTables(venueId) }
    }

    @Test
    fun D7_si_el_dueno_deja_vacia_el_area_filtrada_el_filtro_vuelve_a_todas() = runTest {
        // Codex r1 #2: el MESERO filtra «Terraza» y el DUEÑO mueve su última mesa a «Salón».
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table(id = "t1", areaId = "terraza", areaName = "Terraza"), table(id = "t2", areaId = "salon", areaName = "Salón")))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        vm.setAreaFilter("terraza")

        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table(id = "t1", areaId = "salon", areaName = "Salón"), table(id = "t2", areaId = "salon", areaName = "Salón")))
        socketEvents.emit(SocketEvent.FloorPlanUpdated)
        advanceTimeBy(801)

        assertThat(vm.uiState.value.selectedAreaId).isNull()
    }

    @Test
    fun D7_si_los_elementos_del_plano_se_quedan_sin_respuesta_se_dice_y_el_latido_los_vuelve_a_pedir() = runTest {
        // Codex r1 #3: llegan las mesas pero las paredes no: sin aviso el mesero veía la pared vieja.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val pared = mockk<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>(relaxed = true)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(listOf(pared))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        coEvery { repository.getFloorElements(venueId) } returns Result.failure(java.io.IOException("sin red"))
        socketEvents.emit(SocketEvent.FloorPlanUpdated)
        advanceTimeBy(801)
        assertThat(vm.uiState.value.isOffline).isTrue()

        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        latido.value = Latido(escrituras = 6, contesto = true)
        assertThat(vm.uiState.value.isOffline).isFalse()
    }

    @Test
    fun D7_en_la_primera_carga_sin_paredes_no_se_dice_plano_guardado() = runTest {
        // Codex r2 #1: llegan las mesas y fallan las paredes en la primera carga: no hay ningún plano guardado que enseñar.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.failure(java.io.IOException("sin red"))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.isOffline).isFalse()
        assertThat(vm.uiState.value.tables).hasSize(1)
    }

    @Test
    fun eventos_irrelevantes_de_socket_NO_disparan_un_refresco() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        socketEvents.emit(SocketEvent.Disconnected)
        advanceTimeBy(1000)

        coVerify(exactly = 1) { repository.getTables(venueId) } // solo la carga inicial
    }

    @Test
    fun al_reconectar_el_socket_el_plano_se_vuelve_a_pedir_con_la_cola_reproducida_antes() = runTest {
        // D88 (PAX, 16-nov): la cola sin red subió la apertura de M5 mientras el socket estaba caído; su aviso se perdió y el
        // plano siguió con M5 libre (ofrecía «Abrir mesa» sobre una mesa con cuenta) hasta salir y volver a entrar a Mesas.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "m5")))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.FREE)

        coEvery { repository.getTables(venueId) } returns Result.success(listOf(m5ConCuenta()))
        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801)

        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        coVerifyOrder {
            coordinator.replay(venueId)
            repository.getTables(venueId)
            coordinator.replay(venueId)
            repository.getTables(venueId)
        }
    }

    @Test
    fun una_carga_vieja_del_plano_que_termina_despues_no_pisa_a_la_mas_nueva() = runTest {
        // D88 (Codex r1 #1): el mesero refresca (carga A, que tarda) y en eso se reconecta el socket (carga B, ya con M5
        // ocupada). Si A terminaba al último, volvía a pintar M5 libre y a ofrecer «Abrir mesa».
        val viejo = CompletableDeferred<Result<List<DiningTable>>>()
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            when (++llamadas) {
                1 -> Result.success(listOf(table(id = "m5")))
                2 -> viejo.await()
                else -> Result.success(listOf(m5ConCuenta()))
            }
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        vm.refresh() // carga A: se queda esperando
        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801) // carga B: M5 ocupada
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)

        viejo.complete(Result.success(listOf(table(id = "m5"))))

        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    @Test
    fun con_cargas_encimadas_la_que_termina_pinta_aunque_otra_mas_nueva_siga_en_camino() = runTest {
        // D88 (Codex r2 #1): avisos seguidos con cargas lentas (cada una termina después de que empezó la siguiente). Exigir «la
        // última que empezó» las tiraba todas y el plano no se movía. La más nueva que TERMINA pinta.
        val segunda = CompletableDeferred<Result<List<DiningTable>>>()
        val tercera = CompletableDeferred<Result<List<DiningTable>>>()
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            when (++llamadas) {
                1 -> Result.success(listOf(table(id = "m5")))
                2 -> segunda.await()
                else -> tercera.await()
            }
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        vm.refresh() // carga 2
        vm.refresh() // carga 3, empieza antes de que termine la 2
        segunda.complete(Result.success(listOf(m5ConCuenta())))
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)

        tercera.complete(Result.success(listOf(table(id = "m5"))))
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.FREE)
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    @Test
    fun un_fallo_mas_nuevo_no_hace_tirar_un_exito_que_llega_despues() = runTest {
        // D88 (Codex r3 #1): la carga 2 (buena, lenta) sigue en camino y la 3 falla sin red. Un fallo no es un plano pintado:
        // cuando llega la 2, pinta. hz:518a5782:D8 (Codex r2 #1): pero el fallo se pintó después de que la 2 pidió el plano, así
        // que no dice «Mesas actualizadas»: el aviso se queda y el latido lo confirma.
        val lenta = CompletableDeferred<Result<List<DiningTable>>>()
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            when (++llamadas) {
                1 -> Result.success(listOf(table(id = "m5")))
                2 -> lenta.await()
                3 -> Result.failure(java.io.IOException("sin red"))
                else -> Result.success(listOf(m5ConCuenta()))
            }
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        vm.refresh() // carga 2
        vm.refresh() // carga 3: falla
        assertThat(vm.uiState.value.isOffline).isTrue()

        lenta.complete(Result.success(listOf(m5ConCuenta())))
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.uiState.value.planAlDia).isFalse()
        assertThat(vm.uiState.value.isRefreshing).isFalse()

        latido.value = Latido(escrituras = 6, contesto = true) // el SERVIDOR contesta: la carga 4 ya no tiene fallos detrás
        assertThat(llamadas).isEqualTo(4)
        assertThat(vm.uiState.value.isOffline).isFalse()
        assertThat(vm.uiState.value.planAlDia).isTrue()
    }

    @Test
    fun al_volver_con_las_paredes_sin_respuesta_el_aviso_se_queda_y_con_un_error_del_servidor_sale_el_verde() = runTest {
        // hz:518a5782:D8 con D7: viniendo del naranja, las paredes sin respuesta lo dejan (D7: el latido las vuelve a pedir) y no sale
        // «Mesas actualizadas»; un error CON respuesta del SERVIDOR no lo enseña (D7) y sí sale el verde. Las paredes de antes se quedan.
        val pared = mockk<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>(relaxed = true)
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(listOf(pared))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh()
        assertThat(vm.uiState.value.isOffline).isTrue()

        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))
        coEvery { repository.getFloorElements(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.refresh()
        assertThat(vm.uiState.value.tables.single().id).isEqualTo("nueva")
        assertThat(vm.uiState.value.floorElements).containsExactly(pared)
        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.uiState.value.planAlDia).isFalse()

        coEvery { repository.getFloorElements(venueId) } returns
            Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(statusCode = 500, message = "falló"))
        vm.refresh()
        assertThat(vm.uiState.value.floorElements).containsExactly(pared)
        assertThat(vm.uiState.value.isOffline).isFalse()
        assertThat(vm.uiState.value.planAlDia).isTrue()
    }

    @Test
    fun las_paredes_sin_respuesta_cuentan_como_fallo_y_una_recarga_pedida_antes_no_quita_el_naranja() = runTest {
        // hz:518a5782:D8 con D7 (Codex, unión): una recarga del socket (O) sigue en camino, el MESERO jala (M) y M recibe las
        // paredes de antes; O se queda sin paredes y prende el naranja (D7). M, pedida ANTES de ese fallo, no lo quita.
        val pared = mockk<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>(relaxed = true)
        val paredVieja = mockk<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>(relaxed = true)
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(listOf(pared))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        val tablasO = CompletableDeferred<Result<List<DiningTable>>>()
        val paredesO = CompletableDeferred<Result<List<com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement>>>()
        coEvery { repository.getTables(venueId) } coAnswers { tablasO.await() }
        coEvery { repository.getFloorElements(venueId) } coAnswers { paredesO.await() }
        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801)

        val tablasM = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { tablasM.await() }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(listOf(paredVieja))
        vm.refresh()

        paredesO.complete(Result.failure(java.io.IOException("sin respuesta")))
        tablasO.complete(Result.success(listOf(table())))
        assertThat(vm.uiState.value.isOffline).isTrue()

        tablasM.complete(Result.success(listOf(table())))
        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.uiState.value.planAlDia).isFalse()
    }

    @Test
    fun una_rafaga_de_avisos_del_socket_sin_pausa_recarga_a_los_5_s_como_mucho() = runTest {
        // hz:518a5782:D8 (Codex r3 #2 y r4 #3): otras cajas mandan avisos cada 0.5 s. La espera de 0.8 s se reiniciaba con cada
        // uno y la recarga no salía hasta que la ráfaga paraba; el latido no pide aparte mientras el socket espera.
        val vm = conLaListaViejaSinRed()
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "nueva")))

        repeat(10) {
            socketEvents.emit(SocketEvent.Connected)
            advanceTimeBy(500)
        }
        advanceTimeBy(1)

        coVerify(exactly = 3) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.isOffline).isFalse()
    }

    @Test
    fun una_rafaga_sin_pausa_con_la_recarga_colgada_no_apila_otra_recarga_cada_5_s() = runTest {
        // hz:518a5782:D8 (Codex r5 #2): con la lista colgada, el tope de la ráfaga no lanza otra recarga mientras la suya sigue en
        // camino; si no, «Reintentar» esperaba detrás de varias.
        val vm = conLaListaViejaSinRed()
        coEvery { repository.getTables(venueId) } coAnswers { kotlinx.coroutines.awaitCancellation() }

        repeat(40) {
            socketEvents.emit(SocketEvent.Connected)
            advanceTimeBy(500)
        }

        coVerify(exactly = 3) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.isOffline).isTrue()
    }

    @Test
    fun una_lista_vacia_que_llega_despues_de_un_fallo_deja_el_aviso_y_el_latido_vuelve_a_pedir() = runTest {
        // hz:518a5782:D8 (Codex r2 #2): el DUEÑO quitó la última mesa; la carga 2 trae la lista vacía y llega después de que la 3
        // falló. Antes la pantalla quedaba vacía, sin aviso, y el latido ya no volvía a pedir.
        val lenta = CompletableDeferred<Result<List<DiningTable>>>()
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            when (++llamadas) {
                1 -> Result.success(listOf(table(id = "m5")))
                2 -> lenta.await()
                3 -> Result.failure(java.io.IOException("sin red"))
                else -> Result.success(emptyList())
            }
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        vm.refresh() // carga 2
        vm.refresh() // carga 3: falla

        lenta.complete(Result.success(emptyList()))
        assertThat(vm.uiState.value.tables).isEmpty()
        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.uiState.value.planAlDia).isFalse()

        latido.value = Latido(escrituras = 6, contesto = true)
        assertThat(llamadas).isEqualTo(4)
        assertThat(vm.uiState.value.isOffline).isFalse()
    }

    @Test
    fun en_arranque_en_frio_un_fallo_mas_nuevo_no_tapa_el_unico_plano_que_llego() = runTest {
        // D88 (Codex r3 #1): la carga inicial tarda; un aviso dispara otra que falla (sin plano: error). Al llegar la inicial,
        // el plano se ve y el error se va.
        val inicial = CompletableDeferred<Result<List<DiningTable>>>()
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            if (++llamadas == 1) inicial.await() else Result.failure(java.io.IOException("sin red"))
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801)
        assertThat(vm.uiState.value.errorMessage).isNotNull()

        inicial.complete(Result.success(listOf(m5ConCuenta())))
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(vm.uiState.value.errorMessage).isNull()
        assertThat(vm.uiState.value.isLoading).isFalse()
        // hz:518a5782:D8: el fallo se pintó después de que la inicial pidió el plano: se ve el plano con el aviso naranja.
        assertThat(vm.uiState.value.isOffline).isTrue()
    }

    @Test
    fun la_carga_que_empezo_antes_pero_pidio_el_plano_despues_si_pinta() = runTest {
        // D88 (Codex r4): A (refresco a mano) se queda esperando la cuarentena; B (reconexión) empieza después, se le adelanta y
        // pinta M5 libre; luego A PIDE el plano y ya trae M5 con cuenta. El orden que cuenta es el de la petición, no el de inicio.
        val cuarentenaDeA = CompletableDeferred<Unit>()
        var lecturasDeCuarentena = 0
        coEvery { syncOutbox.rejectedIntents(venueId) } coAnswers {
            if (++lecturasDeCuarentena == 2) cuarentenaDeA.await()
            emptyList()
        }
        var peticiones = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            if (++peticiones <= 2) Result.success(listOf(table(id = "m5"))) else Result.success(listOf(m5ConCuenta()))
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait) // petición 1

        vm.refresh() // A: espera la cuarentena
        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801) // B: petición 2, M5 libre, pinta
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.FREE)

        cuarentenaDeA.complete(Unit) // A: petición 3, M5 con cuenta
        assertThat(vm.uiState.value.tables.single().displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    private fun m5ConCuenta() = table(id = "m5", status = "OCCUPIED").copy(
        currentOrder = TableOrder(id = "orden-m5", orderNumber = "ORD-5", total = BigDecimal("49.00")),
    )

    // endregion

    // region — una apertura que responde tarde no reemplaza la cuenta en la que ya está el mesero (Codex r3, 20-oct)

    @Test
    fun abrir_una_mesa_que_responde_tarde_no_reemplaza_la_cuenta_en_la_que_ya_esta_el_mesero() = runTest {
        // El mesero toca «Abrir» en A (red lenta), cierra la hoja y entra a «Ver cuenta» de B. Cuando A por fin responde, no
        // debe quitarle la sesión de B ni llevárselo a A: el carrito sin enviar de B se vaciaba en ensureOrder(A).
        val servidor = CompletableDeferred<Unit>()
        coEvery { repository.openTable(venueId, "mesa-A", 2) } coAnswers {
            servidor.await()
            Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-A", orderNumber = "A-1", version = 1, isProvisional = false))
        }
        val vm = createViewModel()
        var aAbierta = false
        vm.openTableAndOrder(table(id = "mesa-A", number = "A"), covers = 2) { aAbierta = true }
        val b = table(id = "mesa-B", number = "B").copy(
            openOrders = listOf(OpenCheckSummary(id = "orden-B", orderNumber = "B-1", total = BigDecimal("50.00"), version = 3)),
        )
        vm.viewExistingCheck(b) {}
        servidor.complete(Unit)

        assertThat(tableSession.current()?.orderId).isEqualTo("orden-B")
        assertThat(aAbierta).isFalse()
    }

    @Test
    fun abrir_otra_mesa_que_responde_tarde_no_reemplaza_la_misma_cuenta_a_la_que_el_mesero_volvio_a_entrar() = runTest {
        // Codex r4: la sesión A seguía activa al tocar «Abrir B» (p. ej. tras un abono con tarjeta y «Inicio»); el mesero
        // vuelve a entrar a A con «Ver cuenta» y agrega productos. Comparar el orderId (A == A) dejaba que B la reemplazara.
        tableSession.start(TableSession.Active(tableId = "mesa-A", orderId = "orden-A"))
        val servidor = CompletableDeferred<Unit>()
        coEvery { repository.openTable(venueId, "mesa-B", 2) } coAnswers {
            servidor.await()
            Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-B", orderNumber = "B-1", version = 1, isProvisional = false))
        }
        val vm = createViewModel()
        var bAbierta = false
        vm.openTableAndOrder(table(id = "mesa-B", number = "B"), covers = 2) { bAbierta = true }
        val a = table(id = "mesa-A", number = "A").copy(
            openOrders = listOf(OpenCheckSummary(id = "orden-A", orderNumber = "A-1", total = BigDecimal("80.00"), version = 2)),
        )
        vm.viewExistingCheck(a) {}
        servidor.complete(Unit)

        assertThat(tableSession.current()?.orderId).isEqualTo("orden-A")
        assertThat(bAbierta).isFalse()
    }

    @Test
    fun abrir_una_mesa_con_una_sesion_que_ya_estaba_antes_de_tocar_si_la_abre() = runTest {
        // El candado anterior no debe dejar «Abrir» sin efecto si ya había una sesión vieja ANTES del toque.
        tableSession.start(TableSession.Active(tableId = "mesa-vieja", orderId = "orden-vieja"))
        coEvery { repository.openTable(venueId, "mesa-A", 2) } returns
            Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-A", orderNumber = "A-1", version = 1, isProvisional = false))
        val vm = createViewModel()
        var aAbierta = false

        vm.openTableAndOrder(table(id = "mesa-A", number = "A"), covers = 2) { aAbierta = true }

        assertThat(tableSession.current()?.orderId).isEqualTo("orden-A")
        assertThat(aAbierta).isTrue()
    }

    /** La mesa se veía libre, pero otro aparato la acababa de abrir: el mesero cae en la cuenta, no en un menú en blanco. */
    @Test
    fun D4_al_abrir_se_sabe_si_la_cuenta_ya_existia() = runTest {
        val vm = createViewModel()
        val yaExistia = mutableListOf<Boolean>()

        // La de otro, recién abierta y sin nada mandado, también viene en versión 1 (auditoría r1 #6).
        listOf(true, false).forEach { nueva ->
            coEvery { repository.openTable(venueId, "mesa-A", 2) } returns
                Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-$nueva", orderNumber = "A-1", version = 1, isProvisional = false, isNewOrder = nueva))
            vm.openTableAndOrder(table(id = "mesa-A", number = "A"), covers = 2) { yaExistia += it }
        }

        assertThat(yaExistia).containsExactly(false, true).inOrder()
    }

    private fun lugarDeBarra(n: Int) = table(id = "b$n", number = "Barra $n", areaId = null, areaName = null).copy(isTabSlot = true)

    private val lugarOcupado = Result.failure<TablesRepository.TableOpenOutcome>(
        BackendHttpException(statusCode = 403, message = "Ese lugar ya lo ocupa otra cuenta"),
    )

    /** El plano después de que otro aparato ganó «Barra 1». */
    private val lugarGanado = lugarDeBarra(1).copy(openOrders = listOf(OpenCheckSummary(id = "la-de-otro")))

    /** hz:d5513640:D2: el nombre sigue a la cuenta aunque otro aparato gane el lugar; una que ya existía conserva el suyo. */
    @Test
    fun D2_el_nombre_escrito_queda_en_la_cuenta_que_nace() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(lugarGanado, lugarDeBarra(2)))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.openTable(venueId, "b1", 2, "Juan") } returns lugarOcupado
        for ((nueva, esperado) in listOf(true to "Juan", false to null)) {
            coEvery { repository.openTable(venueId, "b2", 2, "Juan") } returns
                Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-b2", orderNumber = "B-2", version = 1, isProvisional = false, isNewOrder = nueva))
            createViewModel().openTableAndOrder(lugarDeBarra(1), covers = 2, nombre = "Juan") {}
            assertThat(tableSession.current()?.nombre).isEqualTo(esperado)
        }
    }

    /** Auditoría r1 #2: dos meseros tocan «Abrir cuenta» a la vez y a los dos les toca el mismo lugar de barra. */
    @Test
    fun D4_si_otro_aparato_gana_el_lugar_Abrir_cuenta_toma_el_siguiente() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(lugarDeBarra(10), lugarGanado, lugarDeBarra(2)))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.openTable(venueId, "b1", 2) } returns lugarOcupado
        coEvery { repository.openTable(venueId, "b2", 2) } returns
            Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-b2", orderNumber = "B-2", version = 1, isProvisional = false))
        val vm = createViewModel()
        var abierta = false

        vm.openTableAndOrder(lugarDeBarra(1), covers = 2) { abierta = true }

        assertThat(abierta).isTrue()
        assertThat(tableSession.current()?.tableId).isEqualTo("b2")
        assertThat(tableSession.current()?.tableNumber).isEqualTo("Barra 2")
        assertThat(vm.openTableError.value).isNull()
        assertThat(vm.isOpeningTable.value).isFalse()
    }

    @Test
    fun D4_sin_otro_lugar_o_en_una_mesa_se_dice_por_que_y_no_se_abre_otra() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(lugarGanado, table(id = "t1"), table(id = "t2")))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.openTable(any(), any(), any()) } returns lugarOcupado
        val vm = createViewModel()
        var abiertas = 0

        listOf(lugarDeBarra(1), table(id = "t1")).forEach { tocada ->
            vm.clearOpenTableError()
            vm.openTableAndOrder(tocada, covers = 2) { abiertas++ }
            assertThat(vm.openTableError.value).isEqualTo("Ese lugar ya lo ocupa otra cuenta")
            coVerify(exactly = 1) { repository.openTable(venueId, tocada.id, 2) }
        }

        assertThat(abiertas).isEqualTo(0)
        coVerify(exactly = 0) { repository.openTable(venueId, "t2", any()) }
    }

    /** hz:d5513640:D2: el 403 no dice por qué. Si el lugar sigue libre es otra cosa (un permiso), y en el siguiente saldría igual. */
    @Test
    fun D2_un_403_con_el_lugar_todavia_libre_no_prueba_en_otro() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(lugarDeBarra(1), lugarDeBarra(2)))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.openTable(any(), any(), any()) } returns
            Result.failure(BackendHttpException(statusCode = 403, message = "No tienes permiso para abrir mesas"))
        val vm = createViewModel()

        vm.openTableAndOrder(lugarDeBarra(1), covers = 2) {}

        assertThat(vm.openTableError.value).isEqualTo("No tienes permiso para abrir mesas")
        coVerify(exactly = 0) { repository.openTable(venueId, "b2", any()) }
    }

    /** Auditoría r1 #1: si al entrar no había nada sin enviar, lo que aparezca después es de quien está aquí, no de otro mesero. */
    @Test
    fun D4_la_sesion_sabe_si_al_entrar_ya_habia_algo_sin_enviar() = runTest {
        pendingCart.ensureOrder("con-borrador")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        val vm = createViewModel()

        listOf("con-borrador" to false, "limpia" to true).forEach { (orden, limpia) ->
            coEvery { repository.openTable(venueId, "mesa-A", 2) } returns
                Result.success(TablesRepository.TableOpenOutcome(orderId = orden, orderNumber = "A-1", version = 1, isProvisional = false))
            vm.openTableAndOrder(table(id = "mesa-A", number = "A"), covers = 2) {}
            assertThat(tableSession.current()?.orderId).isEqualTo(orden)
            assertThat(tableSession.current()?.sinBorradorAlEntrar).isEqualTo(limpia)

            tableSession.clear()
            vm.viewExistingCheck(table(id = "mesa-A", number = "A").copy(openOrders = listOf(OpenCheckSummary(id = orden, total = BigDecimal("50.00"))))) {}
            assertThat(tableSession.current()?.orderId).isEqualTo(orden)
            assertThat(tableSession.current()?.sinBorradorAlEntrar).isEqualTo(limpia)
        }
    }

    /** Auditoría r2 #2: lo de una cuenta abierta sin red sigue con su folio local un rato después de confirmarse; no se da por «no había nada». */
    @Test
    fun D4_lo_capturado_en_una_cuenta_abierta_sin_red_tambien_cuenta_como_borrador() = runTest {
        pendingCart.ensureOrder("local-1", mesaSinRed = "mesa-A")
        pendingCart.addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("40.00"))
        pendingCart.ensureOrder("otra-cuenta")
        val vm = createViewModel()
        val yaConfirmada = OpenCheckSummary(id = "orden-1", total = BigDecimal("50.00"))

        listOf("mesa-A" to false, "mesa-B" to true).forEach { (mesa, limpia) ->
            tableSession.clear()
            vm.viewExistingCheck(table(id = mesa, number = mesa).copy(openOrders = listOf(yaConfirmada))) {}
            assertThat(tableSession.current()?.sinBorradorAlEntrar).isEqualTo(limpia)
        }
    }

    // endregion

    // region — viewExistingCheck: primaryCheck, NUNCA currentOrder directo

    @Test
    fun ver_cuenta_arranca_la_sesion_con_primaryCheck_cuando_currentOrder_apunta_a_una_orden_ya_cobrada() {
        // El caso real de un cheque dividido: currentOrder quedó apuntando a
        // la orden que YA se pagó, pero openOrders trae la que sigue viva.
        val vivo = OpenCheckSummary(id = "viva", orderNumber = "B-2", total = BigDecimal("144.00"), version = 5)
        val mesa = table(id = "mesa-9").copy(
            currentOrder = TableOrder(id = "ya-pagada", orderNumber = "B-1", total = BigDecimal("310.50")),
            openOrders = listOf(vivo),
        )
        val vm = createViewModel()
        var readyCalled = false

        vm.viewExistingCheck(mesa) { readyCalled = true }

        assertThat(readyCalled).isTrue()
        val session = tableSession.current()
        assertThat(session?.orderId).isEqualTo("viva")
        assertThat(session?.total).isEqualTo(BigDecimal("144.00"))
        assertThat(session?.version).isEqualTo(5)
    }

    @Test
    fun D85_ver_cuenta_de_la_segunda_cuenta_de_la_mesa_arranca_la_sesion_con_ESA_cuenta() {
        // La mesa tiene la cuenta de María (principal) y la que la terminal abrió sin red (aparte, D51/D71). El cajero
        // toca la de la terminal en la hoja de la mesa: la sesión debe ser ésa, no la principal.
        val deMaria = OpenCheckSummary(id = "de-maria", orderNumber = "ORD-1", total = BigDecimal("30.00"), version = 2)
        val deLaTerminal = OpenCheckSummary(id = "de-la-terminal", orderNumber = "ORD-2", total = BigDecimal("20.00"), version = 4)
        val mesa = table(id = "m8", number = "M8").copy(
            currentOrder = TableOrder(id = "de-maria", orderNumber = "ORD-1", total = BigDecimal("30.00")),
            openOrders = listOf(deLaTerminal, deMaria),
        )
        val vm = createViewModel()
        var readyCalled = false

        vm.viewExistingCheck(mesa, deLaTerminal) { readyCalled = true }

        assertThat(readyCalled).isTrue()
        val session = tableSession.current()
        assertThat(session?.tableId).isEqualTo("m8")
        assertThat(session?.orderId).isEqualTo("de-la-terminal")
        assertThat(session?.orderNumber).isEqualTo("ORD-2")
        assertThat(session?.total).isEqualTo(BigDecimal("20.00"))
        assertThat(session?.version).isEqualTo(4)
    }

    @Test
    fun D85_ver_cuenta_con_una_cuenta_que_ya_no_esta_en_la_mesa_no_hace_nada() {
        // La hoja quedó abierta con una lista vieja y el plano se refrescó sin esa cuenta: no se arranca una sesión sobre
        // una cuenta que la mesa ya no tiene.
        val mesa = table(id = "m8", number = "M8").copy(
            openOrders = listOf(OpenCheckSummary(id = "de-maria", orderNumber = "ORD-1", total = BigDecimal("30.00"))),
        )
        val ajena = OpenCheckSummary(id = "otra", orderNumber = "ORD-9", total = BigDecimal("5.00"))
        val vm = createViewModel()
        var readyCalled = false

        vm.viewExistingCheck(mesa, ajena) { readyCalled = true }

        assertThat(readyCalled).isFalse()
        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun D85_ver_cuenta_lee_la_mesa_del_plano_vigente_no_la_copia_que_tenia_la_hoja() = runTest {
        // Codex r1 #1: la hoja se abrió cuando M8 tenía la cuenta B; otro aparato la movió a otra mesa y el plano se
        // refrescó. Tocar B en la hoja vieja no debe abrir B bajo M8.
        val b = OpenCheckSummary(id = "b", orderNumber = "ORD-B", total = BigDecimal("20.00"))
        val a = OpenCheckSummary(id = "a", orderNumber = "ORD-A", total = BigDecimal("30.00"))
        val copiaDeLaHoja = table(id = "m8", number = "M8").copy(openOrders = listOf(a, b))
        val mesaVigente = table(id = "m8", number = "M8").copy(openOrders = listOf(a))
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(mesaVigente))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        var readyCalled = false

        vm.viewExistingCheck(copiaDeLaHoja, b) { readyCalled = true }

        assertThat(readyCalled).isFalse()
        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun D85_ver_cuenta_de_una_mesa_que_ya_no_esta_en_el_plano_no_hace_nada() = runTest {
        // Codex r2 #1: una mesa archivada sólo se veía por su cuenta B; B se movió y el plano ya no trae la mesa. La hoja
        // vieja no debe revivirla.
        val b = OpenCheckSummary(id = "b", orderNumber = "ORD-B", total = BigDecimal("20.00"))
        val copiaDeLaHoja = table(id = "archivada", number = "M20").copy(openOrders = listOf(b))
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(id = "m9", number = "M9").copy(openOrders = listOf(b))))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        var readyCalled = false

        vm.viewExistingCheck(copiaDeLaHoja, b) { readyCalled = true }

        assertThat(readyCalled).isFalse()
        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun D85_ver_cuenta_toma_la_version_vigente_de_la_cuenta_del_plano() = runTest {
        // La hoja vieja traía B en versión 1; el plano ya la trae en 3 (alguien agregó una ronda). La sesión arranca con la
        // del plano vigente.
        val bVieja = OpenCheckSummary(id = "b", orderNumber = "ORD-B", total = BigDecimal("20.00"), version = 1)
        val bVigente = bVieja.copy(total = BigDecimal("35.00"), version = 3)
        val copiaDeLaHoja = table(id = "m8", number = "M8").copy(openOrders = listOf(bVieja))
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table(id = "m8", number = "M8").copy(openOrders = listOf(bVigente))))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        vm.viewExistingCheck(copiaDeLaHoja, bVieja) {}

        assertThat(tableSession.current()?.orderId).isEqualTo("b")
        assertThat(tableSession.current()?.version).isEqualTo(3)
        assertThat(tableSession.current()?.total).isEqualTo(BigDecimal("35.00"))
    }

    // hz:d9cc7052:D2: «Cobrar» desde la ventana de la mesa

    private val conAbono = OpenCheckSummary(
        id = "orden-12",
        orderNumber = "ORD-12",
        total = BigDecimal("199.00"),
        waiterId = "mesero-1",
        name = "Cumpleaños de Ana",
        saldo = SaldoDeLaCuenta(total = BigDecimal("199.00"), pagado = BigDecimal("160.00"), restante = BigDecimal("39.00")),
    )

    @Test
    fun D2_la_sesion_arranca_con_lo_que_falta_no_con_el_total() {
        val vm = createViewModel()

        vm.viewExistingCheck(table(id = "m12").copy(openOrders = listOf(conAbono)), conAbono) {}

        assertThat(tableSession.current()?.total).isEqualTo(BigDecimal("39.00"))
        // Sin internet la cuenta no carga: cómo se llama y de quién es lo dice el plano (hz:9a3fa1e1:D4).
        assertThat(tableSession.current()?.meseroId).isEqualTo("mesero-1")
        assertThat(tableSession.current()?.nombre).isEqualTo("Cumpleaños de Ana")
    }

    /** hz:9a3fa1e1:D4: con dos cuentas sin nombre en la mesa, el encabezado dice cuál se abrió, como la ventana. */
    @Test
    fun D4_con_varias_cuentas_el_encabezado_dice_cual_es() {
        val vm = createViewModel()
        val sinNombre = conAbono.copy(name = null)
        val mesa = table(id = "m12").copy(openOrders = listOf(sinNombre, sinNombre.copy(id = "orden-13", orderNumber = "ORD-13")))

        vm.viewExistingCheck(mesa, sinNombre) {}
        assertThat(tableSession.current()?.titulo(null)).endsWith(" · ${sinNombre.etiqueta}")

        vm.viewExistingCheck(mesa.copy(openOrders = listOf(sinNombre)), sinNombre) {}
        assertThat(tableSession.current()?.cuenta).isNull()
    }

    @Test
    fun D2_se_ofrece_cobrar_si_falta_dinero_y_no_si_ya_no_debe_nada() {
        val vm = createViewModel()
        val pagada = conAbono.copy(saldo = SaldoDeLaCuenta(BigDecimal("199"), BigDecimal("199"), BigDecimal.ZERO))

        assertThat(vm.sePuedeCobrar(conAbono)).isTrue()
        assertThat(vm.sePuedeCobrar(pagada)).isFalse()
        assertThat(vm.sePuedeCobrar(conAbono.copy(saldo = null, total = BigDecimal.ZERO))).isFalse()
    }

    @Test
    fun D2_la_mesa_de_otro_solo_se_ofrece_a_quien_puede_cobrarla() {
        val vm = createViewModel()
        ownership.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "mesero-2")
        assertThat(vm.sePuedeCobrar(conAbono)).isFalse()

        ownership.value = ownership.value.copy(canPayAny = true)
        assertThat(vm.sePuedeCobrar(conAbono)).isTrue()
    }

    @Test
    fun D4_a_la_mesa_de_otro_no_se_le_ofrece_agregar_aunque_se_pueda_cobrar() {
        val vm = createViewModel()
        assertThat(vm.sePuedeAgregar(conAbono)).isTrue()

        ownership.value = TablesRepository.TableOwnership(enforced = true, canManageAll = false, canPayAny = true, staffId = "mesero-2")
        assertThat(vm.sePuedeAgregar(conAbono)).isFalse()
        assertThat(vm.sePuedeCobrar(conAbono)).isTrue()
    }

    @Test
    fun D2_con_una_ronda_sin_enviar_de_esa_cuenta_no_se_ofrece_cobrar() {
        // Codex r1 #1: la sesión caducó con productos en el carrito; el PIN vacía la pila sin pasar por «Ver cuenta».
        val vm = createViewModel()
        pendingCart.ensureOrder("orden-12")
        pendingCart.addSimple(productId = "p1", name = "Agua", unitPrice = BigDecimal("20.00"))

        assertThat(vm.sePuedeCobrar(conAbono)).isFalse()
        assertThat(vm.sePuedeCobrar(conAbono.copy(id = "otra"))).isTrue()
    }

    @Test
    fun D6_un_rechazo_guardado_con_el_plano_ya_en_pantalla_tambien_se_avisa() = runTest {
        val vm = createViewModel()
        assertThat(vm.uiState.value.quarantineCount).isEqualTo(0)
        coEvery { syncOutbox.rejectedIntents(venueId) } returns listOf(
            SyncOutbox.RejectedIntent(id = "r1", type = SyncIntentTypes.ADD_ITEMS, errorCode = null, message = "Se vende por peso", createdAt = 0L),
        )

        cambiosDeLaCola.emit(Unit)

        assertThat(vm.uiState.value.quarantineCount).isEqualTo(1)
    }

    @Test
    fun D6_con_algo_sin_enviar_de_la_mesa_abierta_sin_red_tampoco_se_ofrece_cobrar() {
        // Codex r3 #5: el plano ya trae la cuenta real, pero lo capturado sigue con el id local hasta que llega su acuse.
        val vm = createViewModel()
        val mesa = table(id = "m12").copy(openOrders = listOf(conAbono))
        assertThat(vm.cuentaPorCobrar(mesa)).isNotNull()
        pendingCart.ensureOrder(TableSession.Active(tableId = "m12", orderId = "local-12", isProvisional = true))
        pendingCart.addSimple(productId = "p1", name = "Agua", unitPrice = BigDecimal("20.00"))

        assertThat(vm.cuentaPorCobrar(mesa)).isNull()
        assertThat(vm.cuentaPorCobrar(mesa.copy(id = "m13"))).isNotNull()
    }

    @Test
    fun D2_si_la_cuenta_se_separo_mientras_tanto_cobrar_no_elige_una_por_el_mesero() {
        // Codex código r1 #1: el toque salió de la ventana con una cuenta; el plano vigente ya trae dos.
        val mesaDeLaVentana = table(id = "m12").copy(openOrders = listOf(conAbono))
        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(mesaDeLaVentana.copy(openOrders = listOf(conAbono, conAbono.copy(id = "orden-13")))),
        )
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        var abrio = false

        vm.cobrarDesdeLaMesa(mesaDeLaVentana, conAbono) { abrio = true }

        assertThat(abrio).isFalse()
        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun D2_si_la_mesa_ya_tiene_otra_cuenta_cobrar_no_abre_la_que_el_mesero_no_vio() {
        // Codex código r2 #1: otro aparato movió la cuenta del botón y dejó otra, sola, en la misma mesa.
        val mesaDeLaVentana = table(id = "m12").copy(openOrders = listOf(conAbono))
        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(mesaDeLaVentana.copy(openOrders = listOf(conAbono.copy(id = "orden-13")))),
        )
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        var abrio = false

        vm.cobrarDesdeLaMesa(mesaDeLaVentana, conAbono) { abrio = true }

        assertThat(abrio).isFalse()
        assertThat(tableSession.current()).isNull()
    }

    @Test
    fun D2_cobrar_abre_la_unica_cuenta_de_la_mesa() {
        val mesa = table(id = "m12").copy(openOrders = listOf(conAbono))
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(mesa))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        var abrio = false

        vm.cobrarDesdeLaMesa(mesa, conAbono) { abrio = true }

        assertThat(abrio).isTrue()
        assertThat(tableSession.current()?.orderId).isEqualTo("orden-12")
    }

    @Test
    fun D2_el_importe_solo_se_promete_con_el_servidor_contestando_y_sin_nada_propio_por_subir() = runTest {
        val vm = createViewModel()
        assertThat(vm.importeAlDia(conAbono)).isTrue()

        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", null) } returns true
        assertThat(vm.importeAlDia(conAbono)).isFalse()

        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", null) } throws IllegalStateException("disco")
        assertThat(vm.importeAlDia(conAbono)).isFalse()

        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", null) } returns false
        latido.value = Latido(escrituras = 6, contesto = false)
        assertThat(vm.importeAlDia(conAbono)).isFalse()
    }

    @Test
    fun D2_al_subir_lo_que_estaba_en_la_cola_el_importe_vuelve_sin_cerrar_la_ventana() = runTest {
        // Codex código r2 #3: el acuse de algo que ya estaba aplicado no cambia el plano; sólo cambia la cola.
        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", null) } returns true
        val vm = createViewModel()
        val vistos = mutableListOf<Boolean>()
        val mirando = launch(testDispatcher) { vm.importeAlDiaEnVivo(conAbono).collect { vistos += it } }

        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", null) } returns false
        cambiosDeLaCola.emit(Unit)

        assertThat(vistos).containsExactly(false, true).inOrder()
        mirando.cancel()
    }

    @Test
    fun D2_un_acuse_entre_la_primera_consulta_y_la_escucha_no_se_pierde() = runTest {
        // Codex código r3 #3: la primera foto de la cola ya trae el acuse; si se descarta, el botón se queda en «Cobrar».
        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", null) } returnsMany listOf(true, false)
        every { saldoDeMesaSinRed.cambiosDeLaCola(venueId, conLaDeAhora = true) } returns kotlinx.coroutines.flow.flowOf(Unit)
        val vistos = mutableListOf<Boolean>()

        createViewModel().importeAlDiaEnVivo(conAbono).collect { vistos += it }

        assertThat(vistos).containsExactly(false, true).inOrder()
    }

    @Test
    fun D2_el_importe_revisa_tambien_la_cuenta_de_la_que_nacio() = runTest {
        coEvery { saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, "orden-12", "original") } returns true

        assertThat(createViewModel().importeAlDia(conAbono.copy(cuentaAparteDe = "original"))).isFalse()
    }

    @Test
    fun D2_con_el_ultimo_plano_guardado_no_se_promete_importe() = runTest {
        val vm = conLaListaViejaSinRed()
        latido.value = Latido(escrituras = 6, contesto = false)
        latido.value = Latido(escrituras = 7, contesto = true)

        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.importeAlDia(conAbono)).isFalse()
    }

    @Test
    fun ver_cuenta_es_un_no_op_si_la_mesa_no_tiene_ninguna_cuenta_abierta() {
        val libre = table(id = "libre", status = "AVAILABLE")
        val vm = createViewModel()
        var readyCalled = false

        vm.viewExistingCheck(libre) { readyCalled = true }

        assertThat(readyCalled).isFalse()
        assertThat(tableSession.current()).isNull()
    }

    // endregion

    // region — D2 (hz:bfdfe409:D2): al regresar de la cuenta, el plano se vuelve a pedir

    @Test
    fun D2_al_regresar_de_la_cuenta_se_vuelve_a_pedir_el_plano_y_la_mesa_pinta_el_total_nuevo() = runTest {
        // El mesero aplica un descuento en la cuenta y regresa con «atrás». El SERVIDOR no avisa por socket de ese
        // descuento: si nadie vuelve a pedir el plano, el cuadro de la mesa se queda con el total de antes.
        val antes = OpenCheckSummary(id = "o13", orderNumber = "ORD-13", total = BigDecimal("100.00"))
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table(id = "m13", number = "M13").copy(openOrders = listOf(antes))))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait) // entra a Mesas

        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(table(id = "m13", number = "M13").copy(openOrders = listOf(antes.copy(total = BigDecimal("90.00"))))),
        )
        vm.initialize(ScreenProfile.RegularPortrait) // regresa de la cuenta: la pantalla vuelve a entrar

        coVerify(exactly = 2) { repository.getTables(venueId) }
        assertThat(vm.uiState.value.tables.single().primaryCheck?.total).isEqualTo(BigDecimal("90.00"))
    }

    @Test
    fun D2_el_refresco_al_regresar_no_prende_ningun_indicador_de_carga() = runTest {
        // Lo que ya se ve se queda mientras llega lo nuevo: ni el loader de pantalla completa ni el de arrastrar.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        coEvery { repository.getTables(venueId) } coAnswers {
            kotlinx.coroutines.delay(3_000) // red lenta
            Result.success(listOf(table()))
        }

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.isRefreshing).isFalse()
        assertThat(vm.uiState.value.isLoading).isFalse()
        assertThat(vm.uiState.value.tables).hasSize(1)
        advanceTimeBy(3_001)
        coVerify(exactly = 2) { repository.getTables(venueId) }
    }

    @Test
    fun D2_sin_red_al_regresar_se_queda_la_lista_buena_sin_error() = runTest {
        val tables = listOf(table(id = "m13", number = "M13").copy(openOrders = listOf(OpenCheckSummary(id = "o13", total = BigDecimal("100.00")))))
        coEvery { repository.getTables(venueId) } returns Result.success(tables)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        coEvery { repository.getTables(venueId) } returns Result.failure(java.io.IOException("sin red"))
        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.tables).isEqualTo(tables)
        assertThat(vm.uiState.value.isOffline).isTrue()
        assertThat(vm.uiState.value.errorMessage).isNull()
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    @Test
    fun D2_la_carga_callada_del_regreso_no_apaga_la_ruedita_de_un_jalon_que_sigue_en_camino() = runTest {
        // Codex r1 #3: con red lenta el mesero regresa a Mesas (carga callada, 3 s) y al segundo jala para refrescar (carga
        // con ruedita, 5 s). Cuando termina la callada, la ruedita debe seguir: lo que él pidió todavía no llega.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            kotlinx.coroutines.delay(if (++llamadas == 1) 3_000 else 5_000)
            Result.success(listOf(table()))
        }

        vm.initialize(ScreenProfile.RegularPortrait) // regreso: callada, 3 s
        advanceTimeBy(1_000)
        vm.refresh() // jalón: ruedita, 5 s (termina a los 6 s)
        assertThat(vm.uiState.value.isRefreshing).isTrue()

        advanceTimeBy(2_500) // 3.5 s: ya terminó la callada
        assertThat(vm.uiState.value.isRefreshing).isTrue()

        advanceTimeBy(3_000) // 6.5 s: terminó el jalón
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    @Test
    fun D2_en_la_primera_carga_un_aviso_que_llega_antes_no_prende_la_ruedita_de_jalar() = runTest {
        // Codex r2 #3: el mesero abre Mesas («Cargando plano de mesas…», lento) y un aviso del socket pide el plano y llega
        // primero. Se ve el plano, sin la ruedita de jalar: nadie jaló.
        val inicial = CompletableDeferred<Result<List<DiningTable>>>()
        var llamadas = 0
        coEvery { repository.getTables(venueId) } coAnswers {
            if (++llamadas == 1) inicial.await() else Result.success(listOf(table()))
        }
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        assertThat(vm.uiState.value.isLoading).isTrue()

        socketEvents.emit(SocketEvent.Connected)
        advanceTimeBy(801)
        assertThat(vm.uiState.value.tables).hasSize(1)
        assertThat(vm.uiState.value.isRefreshing).isFalse()

        inicial.complete(Result.success(listOf(table())))
        assertThat(vm.uiState.value.isRefreshing).isFalse()
        assertThat(vm.uiState.value.isLoading).isFalse()
    }

    // endregion

    // region — quarantineCount (Plan C, Task 9): badge de acciones rechazadas

    @Test
    fun al_cargar_el_plano_tambien_refresca_el_conteo_de_cuarentena() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { syncOutbox.rejectedIntents(venueId) } returns listOf(
            SyncOutbox.RejectedIntent(id = "i1", type = "ADD_ITEMS", errorCode = "TABLE_OWNED_BY_OTHER", message = null, createdAt = 1L),
            SyncOutbox.RejectedIntent(id = "i2", type = "PAY_CASH", errorCode = "OUTCOME_UNKNOWN", message = null, createdAt = 2L),
        )
        val vm = createViewModel()

        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.quarantineCount).isEqualTo(2)
    }

    @Test
    fun sin_rechazos_el_conteo_de_cuarentena_es_cero_badge_oculto() = runTest {
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        // El @Before ya deja syncOutbox.rejectedIntents(any()) -> emptyList() por default.

        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)

        assertThat(vm.uiState.value.quarantineCount).isEqualTo(0)
    }

    @Test
    fun un_fallo_al_refrescar_cuarentena_conserva_el_ultimo_conteo_conocido_nunca_lo_resetea_a_cero() = runTest {
        // Un rechazo real no debe desaparecer del badge solo porque ESTE
        // refresco puntual del conteo falló (p.ej. un IOException aislado) —
        // eso sería esconder algo que sigue sin resolverse.
        coEvery { repository.getTables(venueId) } returns Result.success(emptyList())
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { syncOutbox.rejectedIntents(venueId) } returns listOf(
            SyncOutbox.RejectedIntent(id = "i1", type = "ADD_ITEMS", errorCode = "TABLE_OWNED_BY_OTHER", message = null, createdAt = 1L),
        )
        val vm = createViewModel()
        vm.initialize(ScreenProfile.RegularPortrait)
        assertThat(vm.uiState.value.quarantineCount).isEqualTo(1)

        coEvery { syncOutbox.rejectedIntents(venueId) } throws java.io.IOException("sin red")
        vm.refresh()

        assertThat(vm.uiState.value.quarantineCount).isEqualTo(1) // se conserva, no se resetea a 0
    }

    // endregion

    // region — hz:403fe421:D5: la mesa abierta sin red

    private val sinSubir = CuentaSinSubir("t1", OpenCheckSummary(id = "local-1", name = "Abierta sin internet", total = BigDecimal("85.00"), sinSubir = true))

    @Test
    fun D5_sin_red_la_mesa_que_abrio_esta_terminal_se_ve_ocupada_y_reabre_la_misma_cuenta() = runTest {
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)
        assertThat(vm.uiState.value.tables.single().isAvailable).isTrue()

        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns listOf(sinSubir)
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("sin red"))
        vm.refresh()

        val mesa = vm.uiState.value.tables.single()
        assertThat(mesa.displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(vm.cuentaPorCobrar(mesa)).isNull() // se cobra desde «Ver cuenta», que sabe de la cola
        var entro = false
        vm.viewExistingCheck(mesa) { entro = true }
        assertThat(entro).isTrue()
        assertThat(tableSession.current()!!.orderId).isEqualTo("local-1")
        assertThat(tableSession.current()!!.isProvisional).isTrue()
    }

    /** hz:d5513640:D2: al volver a entrar sin internet (o tras cerrar la app), el encabezado sigue diciendo «Juan». */
    @Test
    fun D2_al_volver_a_entrar_a_la_cuenta_sin_subir_no_pierde_su_nombre() = runTest {
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        for ((enElPlano, enElEncabezado) in listOf("Juan" to "Juan", "Abierta sin internet" to null)) {
            coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns listOf(sinSubir.copy(cuenta = sinSubir.cuenta.copy(name = enElPlano)))
            val vm = createViewModel()
            vm.initialize(ScreenProfile.CompactPortrait)

            vm.viewExistingCheck(vm.uiState.value.tables.single()) {}

            assertThat(tableSession.current()!!.isProvisional).isTrue()
            assertThat(tableSession.current()!!.nombre).isEqualTo(enElEncabezado)
        }
    }

    @Test
    fun D5_al_subir_la_mesa_no_se_ve_libre_ni_un_momento() = runTest {
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns listOf(sinSubir)
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns emptyList()
        coEvery { saldoDeMesaSinRed.aperturaConfirmada(venueId, "local-1") } returns AperturaConfirmada("orden-1", "ORD-1", 2)
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("todavía lenta"))
        cambiosDeLaCola.emit(Unit)

        assertThat(vm.uiState.value.tables.single().primaryCheck!!.id).isEqualTo("orden-1")
        vm.viewExistingCheck(vm.uiState.value.tables.single()) {}
        assertThat(tableSession.current()!!.isProvisional).isFalse()
    }

    @Test
    fun D5_una_lectura_del_plano_pedida_antes_de_abrir_la_mesa_no_la_deja_libre() = runTest {
        // Codex r1 #1
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        val plano = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { plano.await() }
        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns emptyList()
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns listOf(sinSubir)
        plano.complete(Result.success(listOf(table())))

        assertThat(vm.uiState.value.tables.single().primaryCheck!!.id).isEqualTo("local-1")
    }

    @Test
    fun D5_si_subio_mientras_viajaba_el_plano_ese_plano_no_se_pinta_y_se_pide_otro() = runTest {
        // Codex r1 #2, r10 #2 y r11 #1: sin que nadie avise de la cola.
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)
        val viejo = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { viejo.await() }
        vm.refresh() // pedido con M1 libre

        // M1 se abre sin red, sube, y el plano pedido después ya la trae.
        coEvery { saldoDeMesaSinRed.aperturasSubidas(venueId) } returns 1
        val alDia = OpenCheckSummary(id = "orden-1", total = BigDecimal("140.00"))
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table().copy(openOrders = listOf(alDia))))
        viejo.complete(Result.success(listOf(table())))

        assertThat(vm.uiState.value.tables.single().openOrders.single().porCobrarDisplay).isEqualTo("$140.00")
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    @Test
    fun D5_si_el_plano_nuevo_falla_la_mesa_que_subio_sigue_ocupada() = runTest {
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table()))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)
        val viejo = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { viejo.await() }
        vm.refresh()
        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns listOf(sinSubir)
        cambiosDeLaCola.emit(Unit)

        coEvery { saldoDeMesaSinRed.cuentasSinSubir(venueId, any()) } returns emptyList()
        coEvery { saldoDeMesaSinRed.aperturasSubidas(venueId) } returns 1
        coEvery { saldoDeMesaSinRed.aperturaConfirmada(venueId, "local-1") } returns AperturaConfirmada("orden-1", "ORD-1", 2)
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("lenta"))
        viejo.complete(Result.success(listOf(table()))) // antes de que llegue el aviso de la cola

        assertThat(vm.uiState.value.tables.single().primaryCheck!!.id).isEqualTo("orden-1")
        assertThat(vm.uiState.value.isRefreshing).isFalse()
    }

    // endregion

    // region — hz:ad478f92:D3: mover sin red una cuenta que ya tiene folio (B: la mesa de origen espera al SERVIDOR)

    @Test
    fun D3_sin_red_la_cuenta_se_ve_en_la_nueva_y_la_vieja_espera_hasta_un_plano_pedido_despues_del_rechazo() = runTest {
        val cuenta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1", total = BigDecimal("140.00"))
        val delServidor = listOf(table().copy(status = "OCCUPIED", openOrders = listOf(cuenta)), table(id = "t2", number = "2"))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(delServidor)
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        // El MESERO la mueve de la 1 a la 2 sin internet: el movimiento queda en la cola.
        val traslado = Traslado("orden-1", listOf("t2"))
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns listOf(traslado)
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("sin red"))
        cambiosDeLaCola.emit(Unit)
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-1")
            // La 1 no se ofrece para abrir otra cuenta: si el movimiento se rechaza, la cuenta sigue ahí.
            assertThat(m1.isAvailable).isFalse()
            assertThat(m1.avisoDeTraslado()).isEqualTo("Moviéndose a Mesa 2…")
        }

        // Un plano que llega mientras sigue sin subir pinta lo mismo, calculado desde el plano (no encima de lo ya movido).
        coEvery { repository.getTables(venueId) } returns Result.success(delServidor)
        vm.refresh()
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-1")
            assertThat(m1.avisoDeTraslado()).isEqualTo("Moviéndose a Mesa 2…")
        }

        // El SERVIDOR lo rechaza (la 2 se ocupó en otra caja) y el plano tarda: salir de la cola NO libera la 1.
        val plano = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { plano.await() }
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns emptyList()
        cambiosDeLaCola.emit(Unit)
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m1.isAvailable).isFalse()
            assertThat(m1.avisoDeTraslado()).isEqualTo("Actualizando mesas…")
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-1")
        }

        // Llega el plano pedido después del rechazo: las dos mesas se actualizan juntas.
        val otraCaja = OpenCheckSummary(id = "orden-8")
        plano.complete(Result.success(listOf(delServidor[0], table(id = "t2", number = "2").copy(openOrders = listOf(otraCaja)))))
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m1.primaryCheck!!.id).isEqualTo("orden-1")
            assertThat(m1.enTraslado).isFalse()
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-8")
        }
    }

    @Test
    fun D3_si_el_plano_falla_despues_de_subir_la_mesa_vieja_sigue_esperando() = runTest {
        val cuenta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1")
        val delServidor = listOf(table().copy(status = "OCCUPIED", openOrders = listOf(cuenta)), table(id = "t2", number = "2"))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(delServidor)
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns listOf(Traslado("orden-1", listOf("t2")))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        // Subió, pero la lectura del plano falla: nada de suponer que la 1 quedó libre.
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns emptyList()
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("sin red"))
        cambiosDeLaCola.emit(Unit)
        assertThat(vm.uiState.value.tables[0].isAvailable).isFalse()
        assertThat(vm.uiState.value.tables[0].avisoDeTraslado()).isEqualTo("Actualizando mesas…")

        // Ya con red, el plano dice dónde quedó.
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(), table(id = "t2", number = "2").copy(openOrders = listOf(cuenta))))
        vm.refresh()
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m1.isAvailable).isTrue()
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-1")
        }
    }

    /** El recorrido de la PAX del 17-dic: el plano guardado era de antes de abrir la 1, y la 1 salía libre. */
    @Test
    fun D3_abierta_con_red_movida_sin_red_y_el_plano_no_carga_la_mesa_vieja_espera() = runTest {
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(), table(id = "t2", number = "2")))
        coEvery { repository.openTable(venueId, "t1", 2) } returns
            Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-1", orderNumber = "ORD-1", version = 1, isProvisional = false))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)
        vm.openTableAndOrder(vm.uiState.value.tables[0], covers = 2) {}

        // Ya sin red: la cuenta se movió a la 2 y el plano no carga al volver.
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("sin red"))
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns listOf(Traslado("orden-1", listOf("t2")))
        vm.refresh()
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m1.isAvailable).isFalse()
            assertThat(m1.avisoDeTraslado()).isEqualTo("Moviéndose a Mesa 2…")
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-1")
        }

        // Un plano pedido después manda.
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns emptyList()
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table(), table(id = "t2", number = "2").copy(openOrders = listOf(OpenCheckSummary(id = "orden-1")))))
        vm.refresh()
        vm.uiState.value.tables.let { (m1, m2) ->
            assertThat(m1.isAvailable).isTrue()
            assertThat(m2.primaryCheck!!.id).isEqualTo("orden-1")
        }
    }

    /** Codex B r1 H1: de la 1 a la 2 y luego a la 3; sube el primero y el segundo sigue en la cola. En el SERVIDOR la cuenta está en la 2. */
    @Test
    fun D3_sube_el_primero_de_dos_movimientos_y_la_intermedia_sigue_esperando() = runTest {
        val cuenta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1")
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(table().copy(status = "OCCUPIED", openOrders = listOf(cuenta)), table(id = "t2", number = "2"), table(id = "t3", number = "3")),
        )
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns listOf(Traslado("orden-1", listOf("t2", "t3")))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns listOf(Traslado("orden-1", listOf("t3")))
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("sin red"))
        cambiosDeLaCola.emit(Unit)
        vm.uiState.value.tables.let { (m1, m2, m3) ->
            assertThat(m1.isAvailable).isFalse()
            assertThat(m2.isAvailable).isFalse()
            assertThat(m2.avisoDeTraslado()).isEqualTo("Moviéndose a Mesa 3…")
            assertThat(m3.primaryCheck!!.id).isEqualTo("orden-1")
        }

        // Un plano pedido después dice dónde quedó (la 2) y la 1 se libera; la 2 sigue esperando el segundo.
        coEvery { repository.getTables(venueId) } returns Result.success(
            listOf(table(), table(id = "t2", number = "2").copy(openOrders = listOf(cuenta)), table(id = "t3", number = "3")),
        )
        vm.refresh()
        vm.uiState.value.tables.let { (m1, m2, m3) ->
            assertThat(m1.isAvailable).isTrue()
            assertThat(m2.avisoDeTraslado()).isEqualTo("Moviéndose a Mesa 3…")
            assertThat(m3.primaryCheck!!.id).isEqualTo("orden-1")
        }
    }

    /** Codex B r1 H3: la mesa que se acaba de abrir con red se ve ocupada al momento, también si el mesero ya entró a otra cuenta. */
    @Test
    fun D3_abierta_con_red_se_ve_ocupada_al_momento_aunque_el_mesero_ya_este_en_otra_cuenta() = runTest {
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns Result.success(listOf(table(), table(id = "t2", number = "2")))
        val respuesta = CompletableDeferred<Result<TablesRepository.TableOpenOutcome>>()
        coEvery { repository.openTable(venueId, "t1", 2) } coAnswers { respuesta.await() }
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        vm.openTableAndOrder(vm.uiState.value.tables[0], covers = 2) {}
        tableSession.start(TableSession.Active(tableId = "t2", orderId = "orden-7"))
        respuesta.complete(Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-1", orderNumber = "ORD-1", version = 1, isProvisional = false)))

        assertThat(vm.uiState.value.tables[0].isAvailable).isFalse()
        assertThat(vm.uiState.value.tables[0].primaryCheck!!.id).isEqualTo("orden-1")
    }

    /** N86, 23-dic: con el SERVIDOR sin contestar, el MESERO salía al Inicio y al volver a Mesas no había ninguna mesa. */
    @Test
    fun D4_volver_a_mesas_sin_internet_ensena_el_ultimo_plano_con_lo_de_esta_terminal() = runTest {
        val abierta = OpenCheckSummary(id = "orden-7", total = BigDecimal("50.00"))
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table(), table(id = "t2", number = "2").copy(status = "OCCUPIED", openOrders = listOf(abierta))))
        coEvery { repository.openTable(venueId, "t1", 2) } returns
            Result.success(TablesRepository.TableOpenOutcome(orderId = "orden-1", orderNumber = "ORD-1", version = 1, isProvisional = false))
        createViewModel().apply {
            initialize(ScreenProfile.CompactPortrait)
            openTableAndOrder(uiState.value.tables[0], covers = 2) {}
        }

        // Se cae la red, sale de Mesas y vuelve a entrar.
        coEvery { repository.getTables(venueId) } returns Result.failure(IOException("sin red"))
        coEvery { saldoDeMesaSinRed.cuentasPorSincronizar(venueId) } returns setOf("orden-7")
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        val estado = vm.uiState.value
        assertThat(estado.errorMessage).isNull()
        assertThat(estado.isOffline).isTrue()
        assertThat(estado.isLoading).isFalse()
        // La que esta terminal abrió después de leer el plano no sale libre, y la que tiene algo sin subir lo dice.
        assertThat(estado.tables.map { it.primaryCheck?.id }).containsExactly("orden-1", "orden-7").inOrder()
        assertThat(estado.tables[1].openChecksTotalDisplay).isEqualTo("Sin subir")
        verify { repository.usarElGuardado(plano!!, "mesero-1") }
    }

    @Test
    fun D4_entrar_a_mesas_ensena_el_plano_guardado_mientras_llega_el_del_servidor() = runTest {
        plano = PlanoGuardado.Plano(venueId, listOf(table(number = "7")), emptyList(), mesasPorMesero = false, colores = null)
        val viaja = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } coAnswers { viaja.await() }
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        assertThat(vm.uiState.value.tables.single().number).isEqualTo("7")
        assertThat(vm.uiState.value.isLoading).isTrue() // el encabezado dice «Actualizando…»
        // Es de la última vez: el botón de la ventana dice «Cobrar», sin prometer un importe viejo (auditoría r4).
        assertThat(vm.importeAlDia(conAbono)).isFalse()

        viaja.complete(Result.success(listOf(table(number = "8"))))
        assertThat(vm.uiState.value.tables.single().number).isEqualTo("8")
        assertThat(vm.uiState.value.isLoading).isFalse()
        assertThat(vm.importeAlDia(conAbono)).isTrue()
        assertThat(vm.uiState.value.isOffline).isFalse()
        assertThat(plano!!.mesas.single().number).isEqualTo("8")
    }

    /** N86, 23-dic: el SERVIDOR trajo las mismas mesas que ya estaban guardadas, y los minutos que puso el DUEÑO no se guardaban. */
    @Test
    fun D4_el_plano_guardado_lleva_los_colores_del_dueno_aunque_las_mesas_no_cambien() = runTest {
        val tiempo = MutableStateFlow(TiempoEnMesa())
        val delDueno = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60)
        every { repository.tiempoEnMesa } returns tiempo
        plano = PlanoGuardado.Plano(venueId, listOf(table()), emptyList(), mesasPorMesero = false, colores = null)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } coAnswers {
            tiempo.value = TiempoEnMesa(ajuste = delDueno)
            Result.success(listOf(table()))
        }
        createViewModel().initialize(ScreenProfile.CompactPortrait)

        assertThat(plano!!.colores).isEqualTo(delDueno)
    }

    /** N86, 23-dic: con una ronda guardada sin subir, la mesa decía «$0.00» y parecía que se perdió. */
    @Test
    fun D4_con_una_ronda_sin_subir_la_mesa_no_ensena_un_importe_que_no_la_cuenta() = runTest {
        fun plano(total: String) = Result.success(
            listOf(table().copy(status = "OCCUPIED", openOrders = listOf(OpenCheckSummary(id = "orden-1", total = BigDecimal(total))))),
        )
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns plano("0.00")
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)
        fun importe() = vm.uiState.value.tables.single().openChecksTotalDisplay
        assertThat(importe()).isEqualTo("$0.00")

        // El MESERO manda la ronda y no hay SERVIDOR.
        coEvery { saldoDeMesaSinRed.cuentasPorSincronizar(venueId) } returns setOf("orden-1")
        cambiosDeLaCola.emit(Unit)
        assertThat(importe()).isEqualTo("Sin subir")
        vm.refresh()
        assertThat(importe()).isEqualTo("Sin subir")

        // Subió, y el plano que la cuenta todavía viaja: no regresa a «$0.00». Si falla, tampoco.
        coEvery { saldoDeMesaSinRed.cuentasPorSincronizar(venueId) } returns emptySet()
        val viaja = CompletableDeferred<Result<List<DiningTable>>>()
        coEvery { repository.getTables(venueId) } coAnswers { viaja.await() }
        cambiosDeLaCola.emit(Unit)
        assertThat(importe()).isEqualTo("Sin subir")
        viaja.complete(Result.failure(IOException("sin red")))
        assertThat(importe()).isEqualTo("Sin subir")

        coEvery { repository.getTables(venueId) } returns plano("89.00")
        vm.refresh()
        assertThat(importe()).isEqualTo("$89.00")
    }

    @Test
    fun D3_desde_la_mesa_vieja_se_llega_a_la_misma_cuenta_en_la_nueva() = runTest {
        val cuenta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1", version = 4)
        coEvery { repository.getFloorElements(venueId) } returns Result.success(emptyList())
        coEvery { repository.getTables(venueId) } returns
            Result.success(listOf(table().copy(status = "OCCUPIED", openOrders = listOf(cuenta)), table(id = "t2", number = "2")))
        coEvery { saldoDeMesaSinRed.trasladosSinSubir(venueId) } returns listOf(Traslado("orden-1", listOf("t2")))
        val vm = createViewModel()
        vm.initialize(ScreenProfile.CompactPortrait)

        var abrio = false
        vm.verCuentaTrasladada(vm.uiState.value.tables[0].saliendo!!.single()) { abrio = true }

        assertThat(abrio).isTrue()
        assertThat(tableSession.current()!!.tableId).isEqualTo("t2")
        assertThat(tableSession.current()!!.orderId).isEqualTo("orden-1")
    }

    // endregion
}
