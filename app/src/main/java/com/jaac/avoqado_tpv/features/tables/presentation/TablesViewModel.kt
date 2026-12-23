package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.presentation.components.ScreenProfile
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.tables.data.ABIERTA_SIN_INTERNET
import com.jaac.avoqado_tpv.features.tables.data.CuentaSinSubir
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.PlanoGuardado
import com.jaac.avoqado_tpv.features.tables.data.conCuentasSinSubir
import com.jaac.avoqado_tpv.features.tables.data.conLoQueFaltaSubir
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.Traslado
import com.jaac.avoqado_tpv.features.tables.data.conAbiertasConRed
import com.jaac.avoqado_tpv.features.tables.data.conTraslados
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.TiempoEnMesa
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.CuentaSaliendo
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SIN_AREA
import com.jaac.avoqado_tpv.features.tables.domain.model.SIN_MESA
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.IOException
import java.text.Collator
import java.util.Locale
import javax.inject.Inject

/**
 * Canvas ⇄ lista — el toggle vive EN la pantalla (requisito explícito del
 * founder, no un ajuste en Settings).
 */
enum class TableViewMode { CANVAS, LIST }

/**
 * Cómo abre Mesas la primera vez en una terminal; después, como la dejaron ([TablesViewModel.setViewMode]). La PAX y la N86 miden lo
 * mismo (360 × 640 dp) aunque caigan en perfiles distintos por lo que ocupan sus barras: las dos abren en el plano (hz:9a3fa1e1:D4). Sólo la
 * cuadrada de 480 × 480 abre en la lista: ahí un plano no se puede tocar.
 */
fun defaultViewMode(profile: ScreenProfile): TableViewMode = when (profile) {
    ScreenProfile.CompactSquare -> TableViewMode.LIST
    ScreenProfile.CompactPortrait, ScreenProfile.RegularPortrait -> TableViewMode.CANVAS
}

/**
 * Estado visual de una mesa — lo que el mesero lee en un segundo caminando
 * por el salón. Deliberadamente solo 4 valores (no el status crudo del
 * server) para que canvas y lista pinten SIEMPRE el mismo color/etiqueta por
 * el mismo criterio.
 */
enum class TableDisplayStatus { FREE, OCCUPIED, NEEDS_ATTENTION, RESERVED }

/**
 * Mapea el `status` crudo del server (Prisma `TableStatus`:
 * AVAILABLE/OCCUPIED/RESERVED/CLEANING) al estado visual. Un status
 * desconocido — el server agregó uno nuevo que esta TPV todavía no conoce —
 * SIEMPRE cae en [TableDisplayStatus.NEEDS_ATTENTION], nunca se esconde
 * como si la mesa estuviera libre.
 */
fun tableDisplayStatus(rawStatus: String): TableDisplayStatus = when (rawStatus) {
    "AVAILABLE" -> TableDisplayStatus.FREE
    "OCCUPIED" -> TableDisplayStatus.OCCUPIED
    "RESERVED" -> TableDisplayStatus.RESERVED
    "CLEANING" -> TableDisplayStatus.NEEDS_ATTENTION
    else -> TableDisplayStatus.NEEDS_ATTENTION
}

/**
 * El dinero manda primero — una mesa con cuenta abierta jamás se pinta libre,
 * sin importar qué diga `status` ([DiningTable.hasOpenCheck], fix
 * `avoqado-android`/`avoqado-ios` 2026-07-28). RESERVED sigue siendo la única
 * ocupación legítima sin cuenta. Solo al final se usa la clasificación cruda
 * de `status` — y ahí se corrige el drift INVERSO: `status = OCCUPIED` sin
 * cuenta viva se ve LIBRE, nunca "ocupada fantasma" (CLEANING/desconocido
 * siguen cayendo en [TableDisplayStatus.NEEDS_ATTENTION] como antes).
 */
fun DiningTable.displayStatus(): TableDisplayStatus = when {
    hasOpenCheck || enTraslado -> TableDisplayStatus.OCCUPIED
    isReserved -> TableDisplayStatus.RESERVED
    else -> tableDisplayStatus(status).let { raw ->
        if (raw == TableDisplayStatus.OCCUPIED) TableDisplayStatus.FREE else raw
    }
}

/**
 * hz:ad478f92:D3: lo que dice una mesa de la que esta terminal sacó una cuenta sin que el SERVIDOR lo confirme: «Moviéndose a Mesa 2…»,
 * o «Actualizando mesas…» si ya subió o se rechazó y falta el plano. `null` = no tiene.
 */
fun DiningTable.avisoDeTraslado(): String? = saliendo?.firstOrNull()?.let {
    if (it.actualizando) "Actualizando mesas…" else "Moviéndose a ${etiquetaDeMesa(it.destinoNumero)}…"
}

/** Una pestaña de Mesas: un área del DUEÑO, «Sin área» o «Sin mesa». [id] = [DiningTable.llaveDeArea] de sus mesas. */
data class AreaSummary(
    val id: String,
    val name: String,
)

private val EN_ESPANOL = Collator.getInstance(Locale("es", "MX")).apply { strength = Collator.SECONDARY }

/** Las áreas como las acomodó el DUEÑO (sin orden propio, por nombre), luego «Sin área» y al final «Sin mesa». Igual que ANDROID. */
internal val ORDEN_DE_AREAS: Comparator<DiningTable> =
    compareBy<DiningTable> { if (it.isTabSlot) 2 else if (it.areaId == null) 1 else 0 }
        .thenBy { it.areaSortOrder ?: 0 }
        .thenBy(EN_ESPANOL) { it.areaName.orEmpty() }
        .thenBy { it.llaveDeArea }

data class TablesUiState(
    val isLoading: Boolean = true,
    val tables: List<DiningTable> = emptyList(),
    val floorElements: List<FloorElement> = emptyList(),
    /** La pestaña que tocó el mesero; `null` = ninguna o «Todas». Ver [areaALaVista]. */
    val selectedAreaId: String? = null,
    /**
     * true = se está mostrando la última copia buena porque el refresco más
     * reciente falló (sin red, o el server no respondió). Nunca es un error
     * duro mientras haya algo que mostrar — ver
     * `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.3.
     */
    val isOffline: Boolean = false,
    /**
     * hz:518a5782:D8 (PAX, 8-dic): el plano volvió tras [isOffline]. El aviso se queda [PLAN_AL_DIA_MS] en verde «Mesas actualizadas», sin
     * botón y en su lugar, como el «Conectado» del aviso de conexión: si se iba de golpe, la lista subía ~120 px y el toque que iba a
     * «Reintentar» caía en el filtro de un área.
     */
    val planAlDia: Boolean = false,
    /** Solo se llena cuando NO hay nada que mostrar (arranque en frío sin red/backend). */
    val errorMessage: String? = null,
    /** Mesa de la sesión activa de ESTE dispositivo ([TableSession]), si hay una. */
    val activeSessionTableId: String? = null,
    /**
     * Spinner de pull-to-refresh — SOLO para el gesto manual del mesero
     * ([TablesViewModel.refresh]), nunca para los refrescos silenciosos que
     * dispara el socket ([listenToSocketEvents]). Distinto de [isLoading]:
     * ese es el loader de PANTALLA COMPLETA del primer arranque en frío
     * (sin nada que mostrar todavía); este es el indicador chico de "ya
     * había datos, el mesero pidió refrescar".
     */
    val isRefreshing: Boolean = false,
    /**
     * Cuántas acciones offline el server rechazó de forma permanente
     * (`REJECTED`, Plan C Task 9) y siguen sin que un mesero/gerente las
     * descarte. Maneja el badge de [QuarantineBadgeButton] en la topbar —
     * `0` = badge oculto. Se refresca en cada [loadTables] (junto con el
     * plano), NUNCA se resetea a 0 por un fallo transitorio del refresco
     * (ver [refreshQuarantineCount]) para que un mesero no pierda de vista
     * un rechazo real solo porque el conteo no pudo actualizarse.
     */
    val quarantineCount: Int = 0,
) {
    /** Las pestañas, en su orden. «Sin mesa» son los lugares de barra del SERVIDOR: ahí viven las cuentas que no son de una mesa. */
    val areas: List<AreaSummary>
        get() = tables.sortedWith(ORDEN_DE_AREAS).distinctBy { it.llaveDeArea }.map { mesa ->
            AreaSummary(
                id = mesa.llaveDeArea,
                name = when (mesa.llaveDeArea) {
                    SIN_MESA -> "Sin mesa"
                    SIN_AREA -> "Sin área"
                    else -> mesa.areaName?.takeIf { it.isNotBlank() } ?: "Sin área"
                },
            )
        }

    /** La pestaña que se ve en [modo]. Sin elegir una, la lista enseña todas (`null`) y el plano la primera: dibuja una a la vez. */
    fun areaALaVista(modo: TableViewMode): String? =
        selectedAreaId ?: if (modo == TableViewMode.CANVAS) areas.firstOrNull()?.id else null
}

/**
 * `TablesScreen` (Plan C, Task 6) — plano en vivo con toggle canvas/lista.
 * Consume [TablesRepository] (Task 4, lecturas del plano) y [TableSession]
 * (Task 5, para resaltar "tu mesa") + [TableSyncCoordinator] (Task 5, para
 * drenar el outbox antes de refrescar).
 *
 * Offline-first de LECTURA: a diferencia de [TablesRepository.addItems]
 * (Task 4), un GET nunca se encola — no hay nada que reproducir. Lo que sí
 * aplica aquí es la otra mitad de la regla de
 * `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.3 ("offline es
 * estado normal, no error"): si el refresco falla pero YA había un plano
 * cargado, se sigue mostrando ese plano ([TablesUiState.isOffline] = true,
 * `errorMessage` = null) — nunca se tapa una pantalla que funcionaba con un
 * error. Solo una terminal que nunca ha visto el plano de este negocio
 * produce [TablesUiState.errorMessage]: el último queda guardado
 * ([PlanoGuardado]) y se ve al entrar mientras llega el del SERVIDOR.
 */
@HiltViewModel
class TablesViewModel @Inject constructor(
    private val tablesRepository: TablesRepository,
    private val tableSyncCoordinator: TableSyncCoordinator,
    private val tableSession: TableSession,
    private val deviceInfoManager: DeviceInfoManager,
    private val socketManager: SocketManager,
    private val syncOutbox: SyncOutbox,
    /** El latido de la TPV, el mismo que quita el aviso rojo de «Sin conexión» (D13): ver [recargarAlVolverElServidor]. */
    private val connectionStateManager: ConnectionStateManager,
    private val pendingCart: PendingRoundCart,
    private val saldoDeMesaSinRed: SaldoDeMesaSinRed,
    private val secureStorage: SecureStorage,
    private val planoGuardado: PlanoGuardado,
) : ViewModel() {

    private val _viewMode = MutableStateFlow(TableViewMode.LIST)
    val viewMode: StateFlow<TableViewMode> = _viewMode.asStateFlow()

    /** El mesero ya eligió plano o lista (ahora o la última vez): el tamaño de la pantalla no le pisa la elección. */
    private var userOverrodeViewMode = false

    private val _uiState = MutableStateFlow(TablesUiState())
    val uiState: StateFlow<TablesUiState> = _uiState.asStateFlow()

    /** hz:d9cc7052:D2: los minutos del naranja y el rojo, y la hora con que se cuentan. */
    val tiempoEnMesa: StateFlow<TiempoEnMesa> get() = tablesRepository.tiempoEnMesa

    private var socketReloadJob: Job? = null

    /** hz:518a5782:D8 (Codex r3 #2 y r4 #3): el tope de una ráfaga de avisos del socket ([SOCKET_RELOAD_MAX_MS]). */
    private var socketTopeJob: Job? = null

    /** La recarga que lanzó ese tope: mientras siga en camino, otro tope no apila otra (Codex r5 #2). */
    private var cargaDelTope: Job? = null

    /** hz:518a5782:D8: quita el «Mesas actualizadas» a los [PLAN_AL_DIA_MS] de la última vuelta. */
    private var planAlDiaJob: Job? = null

    private val _avisaDelPlano = MutableStateFlow(false)

    /**
     * ¿Sale el aviso del plano guardado? No mientras la franja de arriba de toda la app diga que no hay conexión: eran dos avisos con dos
     * «Reintentar», 108 de los 640 dp. Ver [decidirElAvisoDelPlano].
     */
    val avisaDelPlano: StateFlow<Boolean> = _avisaDelPlano.asStateFlow()

    /** hz:518a5782:D2: la carga que pidió el latido, mientras sigue en camino ([recargarAlVolverElServidor]). */
    private var recargaDelLatido: Job? = null
    private var didLoadOnce = false

    /**
     * D88 (Codex r1–r4): cuántas veces se ha PEDIDO el plano al SERVIDOR y cuál es la petición del plano que se ve. El número se
     * toma justo al pedir (no al empezar la carga: antes de pedir, una carga puede esperar la cola o la cuarentena y otra que
     * empezó después adelantársele, r4). Una respuesta se tira sólo si una petición POSTERIOR ya pintó un plano bueno: así una
     * vieja no regresa el plano (la mesa volvía a verse libre); con avisos seguidos, cada carga que termina sí pinta; y un fallo
     * nunca cuenta como plano pintado, para que no haga tirar un éxito que llega después.
     * Tabla completa: `docs/audit/2026-11-16-d88-d90-tpv-mesas/pasada-exhaustiva-orden-de-cargas.md` (workspace).
     */
    private var cargasDelPlano = 0L
    private var planoPintado = 0L

    /**
     * hz:518a5782:D8 (Codex r1 #1 y r2 #1): cuántos fallos del plano se han pintado (la lista, o las paredes sin respuesta de D7). Una carga sólo dice «Mesas actualizadas» y quita el
     * aviso si ninguno se pintó después de que ELLA pidió el plano. Si se pintó uno, su lista se pinta igual (D88: es más nueva
     * que la que se ve), pero el aviso naranja se queda y el latido de D2 vuelve a pedir hasta confirmarlo (≤ 30 s). No depende
     * de cuándo llegó la lista ni de qué más espera la carga (la decoración, el permiso de cobrar): cada espera nueva abría
     * otro hueco con la regla anterior.
     */
    private var fallosPintados = 0

    /**
     * D2 (Codex r1 #3): refrescos con la ruedita de jalar (jalar o «Reintentar» con el plano ya en pantalla) que siguen en
     * camino. Una carga callada (el regreso a Mesas, un aviso del socket) no apaga la ruedita de un jalón que todavía no
     * llega; la apaga el último refresco con ruedita que termina, también si D88 lo tira.
     */
    private var cargasConIndicador = 0

    /**
     * hz:ad478f92:D3: el plano que se ve, SIN los traslados (SERVIDOR + lo abierto sin red). Lo que se ve = esto con [pintarConTraslados].
     * Antes del `init`: ahí arranca lo que guarda el plano, y lo lee de inmediato.
     */
    private var sinTraslados: List<DiningTable> = emptyList()

    init {
        viewModelScope.launch {
            tableSession.active.collect { active ->
                _uiState.update { it.copy(activeSessionTableId = active?.tableId) }
            }
        }
        listenToSocketEvents()
        recargarAlVolverElServidor()
        decidirElAvisoDelPlano()
        deviceInfoManager.getVenueId()?.let { venueId ->
            abrirComoSeDejo(venueId)
            viewModelScope.launch {
                combine(
                    _uiState.map { it.tables to it.floorElements }.distinctUntilChanged(),
                    tablesRepository.ownership.map { it.enforced },
                    tablesRepository.tiempoEnMesa.map { it.ajuste },
                ) { (mesas, decoracion), mesasPorMesero, colores ->
                    // Sin los traslados ni lo que falta por subir: eso sale de la cola cada vez que se pinta.
                    PlanoGuardado.Plano(venueId, sinTraslados, decoracion, mesasPorMesero, colores).takeIf { mesas.isNotEmpty() || planoPintado > 0L }
                }.collect { plano -> plano?.let { planoGuardado.guardar(it) } }
            }
            viewModelScope.launch {
                saldoDeMesaSinRed.cambiosDeLaCola(venueId).collect {
                    // Un rechazo que se guarda con el plano ya en pantalla también prende «Acciones rechazadas» (hz:403fe421:D6).
                    refreshQuarantineCount(venueId)
                    val antes = _uiState.value.tables.sinSubir()
                    pintarCuentasSinSubir(venueId)
                    // Una mesa que ya no está en la cola subió o se rechazó: el plano del SERVIDOR vuelve a mandar. (Un traslado pide
                    // su plano solo: [pintarConTraslados].)
                    if ((antes - _uiState.value.tables.sinSubir()).isNotEmpty()) {
                        loadTables(silent = true)
                    }
                }
            }
        }
    }

    private fun List<DiningTable>.cuentasSinSubir() =
        flatMap { mesa -> mesa.openOrders.filter { it.sinSubir }.map { CuentaSinSubir(mesa.id, it) } }

    private fun List<DiningTable>.sinSubir(): Set<String> = cuentasSinSubir().map { it.cuenta.id }.toSet()

    /** De uno en uno: lo que se leyó de la cola se pinta antes de que otro vuelva a leerla. */
    private val pintando = Mutex()

    /** hz:ad478f92:D3: los traslados de la cola que se pintaron la última vez. */
    private var trasladosPintados: List<Traslado> = emptyList()

    /**
     * hz:ad478f92:D3 (Codex Astra): traslados que ya salieron de la cola (subieron o se rechazaron) → [cargasDelPlano] cuando se vio.
     * Salir de la cola no dice que la mesa de origen esté libre: se siguen pintando («Actualizando…») hasta que pinte un plano pedido
     * DESPUÉS. Si esa lectura falla, se quedan, y el latido vuelve a pedir.
     */
    private var enEspera: Map<String, Pair<Traslado, Long>> = emptyMap()

    /**
     * hz:ad478f92:D3 (recorrido en la PAX, 17-dic): cuentas que esta terminal abrió CON red (cuenta → mesa, la cuenta y [cargasDelPlano] al
     * abrirla). Si al volver al plano no hay red, se ve el último guardado, de antes: sin esto la mesa salía libre y moverla sin red no
     * protegía la mesa de donde salió. Se quedan hasta que pinte un plano pedido DESPUÉS ([conAbiertasConRed]).
     */
    private var abiertasConRed: Map<String, Triple<String, OpenCheckSummary, Long>> = emptyMap()

    /**
     * hz:9a3fa1e1:D4: cuentas con algo de esta terminal que el plano no cuenta ([SaldoDeMesaSinRed.cuentasPorSincronizar]) →
     * [SIGUE_EN_LA_COLA], o [cargasDelPlano] cuando se vio que ya subió: como en [enEspera], falta un plano pedido DESPUÉS.
     */
    private var porSincronizar: Map<String, Long> = emptyMap()

    /**
     * hz:ad478f92:D3: [base] con los traslados de la cola ([cola]; `null` = no se pudo leer: los de antes) y los que esperan plano.
     * [faltanSubir]: igual, para [porSincronizar].
     */
    private fun pintarConTraslados(planoBase: List<DiningTable>, cola: List<Traslado>?, faltanSubir: Set<String>?): List<DiningTable> {
        val base = planoBase.conAbiertasConRed(abiertasConRed.values.map { (mesa, cuenta, _) -> mesa to cuenta })
        val pendientes = cola ?: trasladosPintados
        val ahora = pendientes.associateBy { it.clave }
        // Salió un movimiento de la cola (subió o se rechazó), aunque a esa cuenta le quede otro: sus mesas esperan plano (Codex B r1 H1).
        val salieron = trasladosPintados.filter { antes -> ahora[antes.clave]?.hacia?.take(antes.hacia.size) != antes.hacia }
        enEspera = enEspera + salieron.associate { t ->
            t.clave to (t.copy(hacia = enEspera[t.clave]?.first?.hacia.orEmpty() + t.hacia, actualizando = true) to cargasDelPlano)
        }
        val yaSubieron = faltanSubir?.let { porSincronizar.filterValues { cuando -> cuando == SIGUE_EN_LA_COLA }.keys - it }.orEmpty()
        porSincronizar = porSincronizar + yaSubieron.associateWith { cargasDelPlano } + faltanSubir.orEmpty().associateWith { SIGUE_EN_LA_COLA }
        trasladosPintados = pendientes
        sinTraslados = base
        // Lo note el aviso de la cola o una carga del plano, se pide el plano que diga cómo quedó.
        if (salieron.isNotEmpty() || yaSubieron.isNotEmpty()) loadTables(silent = true)
        return base.conTraslados(enEspera.values.map { it.first } + pendientes).conLoQueFaltaSubir(porSincronizar.keys)
    }

    /** hz:403fe421:D5: pone al día, sobre el último plano (sin traslados, hz:ad478f92:D3), las cuentas que esta terminal abrió sin red. */
    private suspend fun pintarCuentasSinSubir(venueId: String) = pintando.withLock {
        val cuentas = cuentasSinSubir(venueId) ?: return@withLock
        val yaNoEstan = sinTraslados.sinSubir() - cuentas.map { it.cuenta.id }.toSet()
        // Las que ya subieron se quedan con su id real hasta que llegue un plano que las traiga.
        val confirmadas = try {
            yaNoEstan.mapNotNull { id -> saldoDeMesaSinRed.aperturaConfirmada(venueId, id)?.let { id to it } }.toMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Tables] No se pudo leer la cola para el plano")
            return@withLock
        }
        val tables = pintarConTraslados(
            sinTraslados.conCuentasSinSubir(cuentas, confirmadas), trasladosSinSubir(venueId), cuentasPorSincronizar(venueId),
        )
        _uiState.update { it.copy(tables = tables) }
    }

    /**
     * hz:9a3fa1e1:D4: el último plano de esta terminal mientras contesta el SERVIDOR. Entrar a Mesas no espera «Cargando…», y sin internet hay
     * mesas que atender aunque se haya salido al Inicio o se haya cerrado la app.
     */
    private suspend fun mostrarElGuardado(venueId: String) {
        val guardado = planoGuardado.leer(venueId) ?: return
        pintando.withLock {
            if (planoPintado > 0L) return // el del SERVIDOR llegó mientras se leía
            tablesRepository.usarElGuardado(guardado, secureStorage.getStaffId())
            sinTraslados = guardado.mesas
            _uiState.update { it.copy(floorElements = guardado.decoracion) }
        }
        pintarCuentasSinSubir(venueId)
    }

    /** hz:ad478f92:D3: ver [SaldoDeMesaSinRed.trasladosSinSubir]. `null` = la cola no se pudo leer. */
    private suspend fun trasladosSinSubir(venueId: String): List<Traslado>? = try {
        saldoDeMesaSinRed.trasladosSinSubir(venueId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudieron leer los movimientos de mesa sin subir")
        null
    }

    /** `null` = la cola no se pudo leer. */
    private suspend fun cuentasPorSincronizar(venueId: String): Set<String>? = try {
        saldoDeMesaSinRed.cuentasPorSincronizar(venueId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo leer a qué cuentas les falta subir algo")
        null
    }

    /** Ver [SaldoDeMesaSinRed.aperturasSubidas]. `null` = no se pudo leer. */
    private suspend fun aperturasSubidas(venueId: String): Int? = try {
        saldoDeMesaSinRed.aperturasSubidas(venueId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo contar las aperturas que ya subieron")
        null
    }

    /** `null` = la cola no se pudo leer: se queda lo que ya se veía. */
    private suspend fun cuentasSinSubir(venueId: String): List<CuentaSinSubir>? = try {
        saldoDeMesaSinRed.cuentasSinSubir(venueId, tablesRepository.tiempoEnMesa.value.horaMs())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudieron leer las cuentas sin subir")
        null
    }

    /**
     * hz:518a5782:D2 (PAX, 7-dic): mientras lo que se ve quedó de una carga que falló («Mostrando el último plano guardado», o
     * «Sin conexión» sin plano) y nadie lo está pidiendo ya, cada latido que dice «el SERVIDOR contesta» vuelve a pedir el
     * plano callado (~2 s al volver el WiFi; después, cada vuelta del latido, de 30 s como mucho). Se apaga solo al llegar.
     * Antes sólo lo repetía la reconexión del socket, y un socket que sobrevive al corte nunca manda `Connected`: la PAX
     * se quedó más de 3 min con el total viejo. Va por el ESTADO de la pantalla, no por el momento del corte (Codex r1–r3:
     * cada cuenta de cargas o cada «vuelta» que se podía perder abría otro hueco).
     */
    private fun recargarAlVolverElServidor() {
        viewModelScope.launch {
            connectionStateManager.latido.collect { latido ->
                if (!latido.contesto) return@collect
                val s = _uiState.value
                val loQueSeVeFallo = s.isOffline || (s.tables.isEmpty() && s.errorMessage != null)
                // Ya lo está pidiendo alguien: el mesero (loader o ruedita), un aviso del socket en su espera o este mismo latido.
                // Una carga de otro que ya salió no lo frena (Codex r5 #1: una vieja que espera la decoración retrasaba ~30 s);
                // si se enciman, manda el orden de D88. Una ráfaga de avisos aplaza: la del socket sale al terminar o a los 5 s.
                val yaSePide = s.isLoading || s.isRefreshing || socketReloadJob?.isActive == true ||
                    recargaDelLatido?.isActive == true
                if (!loQueSeVeFallo || yaSePide) return@collect
                Timber.d("🔄 [Tables] El SERVIDOR contesta y la pantalla quedó de una carga que falló: se vuelve a pedir")
                recargaDelLatido = loadTables(silent = true)
            }
        }
    }

    /**
     * Llamado desde `TablesScreen` con el [ScreenProfile] real del dispositivo cada vez que la pantalla entra en
     * composición — decide el modo de vista inicial (solo mientras el usuario no haya tocado el toggle) y carga el
     * plano. La primera vez, con loader.
     *
     * D2 (hz:bfdfe409:D2): las siguientes son el REGRESO a Mesas (atrás desde la cuenta, o tras cobrar). Este
     * ViewModel sobrevive en la pila mientras el mesero está en la cuenta, y el SERVIDOR no avisa por socket de todo lo
     * que cambia el total (un descuento, un cargo por servicio): sin volver a pedir el plano, el cuadro de la mesa se
     * quedaba con el total de antes hasta salir a Inicio. Se pide callado: lo que ya se ve se queda mientras llega, y
     * sin red se queda la última lista buena ([loadTables]).
     */
    fun initialize(screenProfile: ScreenProfile) {
        if (!userOverrodeViewMode) {
            _viewMode.value = defaultViewMode(screenProfile)
        }
        if (didLoadOnce) {
            loadTables(silent = true)
            return
        }
        didLoadOnce = true
        loadTables(silent = false)
    }

    fun setViewMode(mode: TableViewMode) {
        userOverrodeViewMode = true
        _viewMode.value = mode
        recordar(VISTA_DE_MESAS, mode.name)
    }

    /** [areaId] = [AreaSummary.id]; `null` = «Todas». */
    fun setAreaFilter(areaId: String?) {
        _uiState.update { it.copy(selectedAreaId = areaId) }
        recordar(AREA_DE_MESAS, areaId.orEmpty())
    }

    /** hz:9a3fa1e1:D4: plano o lista, y en qué área: se queda en la terminal, por negocio, también al salir de la app o cambiar de mesero. */
    private fun recordar(que: String, valor: String) {
        deviceInfoManager.getVenueId()?.let { secureStorage.putString(que + it, valor) }
    }

    private fun abrirComoSeDejo(venueId: String) {
        val vista = secureStorage.getString(VISTA_DE_MESAS + venueId)
        TableViewMode.entries.firstOrNull { it.name == vista }?.let {
            userOverrodeViewMode = true
            _viewMode.value = it
        }
        // Un área que el DUEÑO ya quitó se suelta sola al llegar el plano ([loadTables]).
        val area = secureStorage.getString(AREA_DE_MESAS + venueId)?.ifBlank { null } ?: return
        _uiState.update { it.copy(selectedAreaId = area) }
    }

    /** Pull-to-refresh / botón de reintentar. */
    fun refresh() {
        loadTables(silent = false)
    }

    private fun listenToSocketEvents() {
        viewModelScope.launch {
            socketManager.events.collect { event ->
                // D88 (PAX, 16-nov): `Connected` también es la RECONEXIÓN. Los avisos que el SERVIDOR mandó mientras el socket
                // estaba caído (p. ej. la apertura que la cola sin red acababa de subir) se perdieron: el plano se vuelve a pedir,
                // con la cola reproducida antes ([loadTables]), o seguía ofreciendo «Abrir mesa» sobre una mesa con cuenta.
                val affectsTables = event is SocketEvent.Connected ||
                    event is SocketEvent.TableStatusChange ||
                    event is SocketEvent.OrderCreated ||
                    event is SocketEvent.OrderUpdated ||
                    event is SocketEvent.OrderStatusChanged ||
                    event is SocketEvent.OrderDeleted ||
                    // hz:518a5782:D7: el DUEÑO agregó, movió o quitó una mesa en el panel («Plano de mesas» › «Guardar»).
                    event is SocketEvent.FloorPlanUpdated
                if (!affectsTables) return@collect

                // Debounce: varios eventos pueden llegar en ráfaga (una ronda
                // completa dispara order_updated por línea) — un solo
                // refresco por ráfaga, no uno por evento.
                socketReloadJob?.cancel()
                // Una ráfaga sin pausa de 0.8 s aplazaba la recarga sin fin, y el latido no pide aparte mientras el socket espera:
                // a los [SOCKET_RELOAD_MAX_MS] del primer aviso se pide igual.
                if (socketTopeJob?.isActive != true) {
                    socketTopeJob = viewModelScope.launch {
                        delay(SOCKET_RELOAD_MAX_MS)
                        if (cargaDelTope?.isActive == true) return@launch
                        socketReloadJob?.cancel()
                        cargaDelTope = loadTables(silent = true)
                    }
                }
                socketReloadJob = viewModelScope.launch {
                    delay(SOCKET_RELOAD_DEBOUNCE_MS)
                    socketTopeJob?.cancel()
                    Timber.d("🔄 [Tables] Refresco por socket tras %s", event::class.simpleName)
                    loadTables(silent = true)
                }
            }
        }
    }

    private fun loadTables(silent: Boolean): Job? {
        val venueId = deviceInfoManager.getVenueId()
        if (venueId == null) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = "No hay sucursal configurada en esta terminal.")
            }
            return null
        }

        // Sólo un refresco con el plano ya en pantalla prende la ruedita de jalar; la primera carga usa el loader (Codex r2 #3).
        val conRuedita = !silent && _uiState.value.tables.isNotEmpty()
        // Otra carga con ruedita sigue en camino: se queda. Se lee al PINTAR, no al empezar ([cargasConIndicador]).
        fun ruedita() = cargasConIndicador > (if (conRuedita) 1 else 0)
        if (conRuedita) cargasConIndicador++

        val carga = viewModelScope.launch {
            if (!silent) {
                _uiState.update { it.copy(isLoading = !conRuedita, isRefreshing = conRuedita) }
            }
            if (_uiState.value.tables.isEmpty()) mostrarElGuardado(venueId)

            // Best-effort: drena el outbox antes de refrescar para que el GET
            // que sigue ya vea las mutaciones hechas sin red. replay() nunca
            // lanza salvo CancellationException — ver KDoc de
            // TableSyncCoordinator.replay — pero se blinda igual: un refresco
            // de plano nunca debe morir por un fallo del drenaje del outbox.
            try {
                tableSyncCoordinator.replay(venueId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [Tables] replay() del outbox falló antes del refresco — se sigue de todos modos")
            }

            // El replay que acaba de correr es el momento más probable para
            // que aparezca un rechazo NUEVO — refrescar el badge aquí, no
            // solo al abrir la pantalla.
            refreshQuarantineCount(venueId)

            val subidasAlPedir = aperturasSubidas(venueId)
            val miCarga = ++cargasDelPlano // sin suspensión entre este número y la petición: siguen el mismo orden
            val fallosAlPedir = fallosPintados
            // hz:518a5782:D8 (PAX, 8-dic): la decoración del plano se pide a la vez que la lista, no después. Con el SERVIDOR colgado
            // cada una espera su tope (25 s) y el aviso salía a los 50 s; con red lenta, el plano tardaba dos vueltas.
            val decoracion = async { tablesRepository.getFloorElements(venueId) }
            val tablesResult = tablesRepository.getTables(venueId)
            // Sin la lista, la decoración no se usa: se cancela para que esta carga termine ya y el latido pueda volver a pedir.
            val elementsResult = if (tablesResult.isSuccess) decoracion.await() else null.also { decoracion.cancel() }
            // D88: una petición POSTERIOR ya pintó un plano bueno (y apagó los indicadores de carga). Ver [planoPintado].
            if (miCarga < planoPintado) return@launch

            tablesResult.fold(
                onSuccess = { delServidor -> pintando.withLock {
                    if (miCarga < planoPintado) return@launch // otra más nueva pintó mientras se esperaba el turno
                    // Se cruza con la cola de AHORA antes de pintar. Y si una mesa subió después de pedir este plano, aquí faltaría y en la
                    // cola ya no está: la dejaría «Libre», así que se pide otro (hz:403fe421:D5, Codex r1 #1, r9 #2, r10 #2, r11 #1).
                    // Primero la cola y luego la cuenta: la que suba en medio todavía sale en la cola.
                    val traslados = trasladosSinSubir(venueId)
                    val faltanSubir = cuentasPorSincronizar(venueId)
                    val base = delServidor.conCuentasSinSubir(cuentasSinSubir(venueId) ?: sinTraslados.cuentasSinSubir())
                    if (aperturasSubidas(venueId) != subidasAlPedir) {
                        loadTables(silent = true)
                        return@launch
                    }
                    planoPintado = miCarga
                    // hz:ad478f92:D3: los traslados que salieron de la cola antes de pedir este plano ya vienen en él.
                    enEspera = enEspera.filterValues { (_, cuando) -> cuando >= miCarga }
                    porSincronizar = porSincronizar.filterValues { cuando -> cuando >= miCarga }
                    abiertasConRed = abiertasConRed.filterValues { (_, _, cuando) -> cuando >= miCarga }
                    val tables = pintarConTraslados(base, traslados, faltanSubir)
                    Timber.i("✅ [Tables] %d mesas cargadas (venue=%s)", tables.size, venueId)
                    // «Mesas actualizadas» dice lo que pasó (llegó la lista), no que nada cambió después: prometer «al día» abría un
                    // cruce nuevo en cada ronda (Codex r1–r5). Si las paredes fallan se conserva el dibujo de antes.
                    val alDia = fallosPintados == fallosAlPedir
                    var volvioDelAviso = false
                    var sinParedes = false
                    _uiState.update { current ->
                        // hz:518a5782:D7 (Codex r1 #3): si los elementos se quedaron sin respuesta, las paredes pueden ser las
                        // viejas: se dice con el aviso del plano guardado y el latido (D2) los vuelve a pedir. Un rechazo con
                        // respuesta (un SERVIDOR viejo sin la ruta) no lo enseña, como antes. Sólo si ya había paredes pintadas y
                        // hay mesas: en la primera carga o sin mesas no hay «plano guardado» que enseñar (Codex r2 #1).
                        val paredesSinRespuesta = elementsResult?.exceptionOrNull() is IOException &&
                            current.floorElements.isNotEmpty() && tables.isNotEmpty()
                        val avisoSeQueda =
                            (!alDia && (tables.isNotEmpty() || current.errorMessage == null)) || paredesSinRespuesta
                        val verde = alDia && !paredesSinRespuesta
                        volvioDelAviso = verde && current.isOffline
                        sinParedes = paredesSinRespuesta
                        current.copy(
                            isLoading = false,
                            isRefreshing = ruedita(),
                            tables = tables,
                            // Los floor elements son decoración del canvas — si fallan,
                            // no tumban la carga de mesas; se conserva lo que ya había.
                            floorElements = elementsResult?.getOrNull() ?: current.floorElements,
                            // Sin «al día», o con las paredes sin respuesta (D7), el aviso se queda; también con la lista vacía
                            // (Codex r2 #2), salvo que ya se vea el error de «sin plano»: ése también hace que el latido vuelva a pedir.
                            isOffline = avisoSeQueda,
                            planAlDia = verde && (current.planAlDia || current.isOffline),
                            // hz:518a5782:D7 (Codex r1 #2): si el DUEÑO dejó vacía el área que el mesero filtraba, vuelve a
                            // «Todas»; con un solo área ya no hay fila de filtros para salir de «No hay mesas en esta área.».
                            selectedAreaId = current.selectedAreaId?.takeIf { area -> tables.any { it.llaveDeArea == area } },
                            errorMessage = if (alDia || tables.isNotEmpty()) null else current.errorMessage,
                        )
                    }
                    // Las paredes sin respuesta prenden el naranja como un fallo de la lista: sólo lo quita una carga pedida
                    // DESPUÉS (Codex, unión D7 + D8: una pedida antes traía las paredes de antes del cambio del DUEÑO).
                    if (sinParedes) fallosPintados++
                    if (volvioDelAviso) quitarPlanAlDiaEnUnRato()
                } },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    fallosPintados++
                    pintarCuentasSinSubir(venueId)
                    _uiState.update { current ->
                        if (current.tables.isNotEmpty()) {
                            Timber.w(error, "⚠️ [Tables] Refresco falló — mostrando la última copia buena")
                            current.copy(isLoading = false, isRefreshing = ruedita(), isOffline = true, planAlDia = false)
                        } else {
                            Timber.e(error, "❌ [Tables] Sin plano en memoria y el refresco falló")
                            current.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isOffline = false,
                                planAlDia = false,
                                errorMessage = if (error is IOException) {
                                    "Sin conexión. Verifica tu red e intenta de nuevo."
                                } else {
                                    "No se pudo cargar el plano de mesas."
                                },
                            )
                        }
                    }
                },
            )
        }
        carga.invokeOnCompletion {
            if (conRuedita && --cargasConIndicador == 0) _uiState.update { it.copy(isRefreshing = false) }
        }
        return carga
    }

    /**
     * El aviso espera [AVISO_DEL_PLANO_MS]: al caerse la red, la franja de arriba tarda 3 s en salir, y al volver, el plano llega solo (D2)
     * mientras ella dice «Conectado». Mientras tanto lo dice el encabezado. El verde «Mesas actualizadas» sólo va en el lugar del naranja:
     * está para que la lista no brinque (hz:518a5782:D8).
     */
    private fun decidirElAvisoDelPlano() {
        viewModelScope.launch {
            combine(connectionStateManager.connectionState, _uiState) { red, s -> Triple(red.isFullyConnected, s.isOffline, s.planAlDia) }
                .distinctUntilChanged()
                .collectLatest { (conectada, guardado, alDia) ->
                    if (!conectada || !(guardado || alDia)) {
                        _avisaDelPlano.value = false
                    } else if (guardado) {
                        delay(AVISO_DEL_PLANO_MS)
                        _avisaDelPlano.value = true
                    }
                }
        }
    }

    private fun quitarPlanAlDiaEnUnRato() {
        planAlDiaJob?.cancel()
        planAlDiaJob = viewModelScope.launch {
            delay(PLAN_AL_DIA_MS)
            _uiState.update { it.copy(planAlDia = false) }
        }
    }

    /**
     * Refresca [TablesUiState.quarantineCount] desde
     * [SyncOutbox.rejectedIntents] (Plan C, Task 9). `CancellationException`
     * se repropaga; cualquier otro fallo se traga y deja el conteo anterior
     * intacto — un refresco fallido del badge nunca debe hacerlo desaparecer
     * de golpe (eso sería esconder un rechazo real, exactamente lo que este
     * badge existe para prevenir).
     */
    private suspend fun refreshQuarantineCount(venueId: String) {
        val count = try {
            syncOutbox.rejectedIntents(venueId).size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Tables] No se pudo refrescar el conteo de cuarentena (venue=%s)", venueId)
            return
        }
        _uiState.update { it.copy(quarantineCount = count) }
    }

    // MARK: - Abrir/ver cuenta (Plan C, Task 7) — enciende el CTA de TableSheet

    private val _isOpeningTable = MutableStateFlow(false)
    val isOpeningTable: StateFlow<Boolean> = _isOpeningTable.asStateFlow()

    private val _openTableError = MutableStateFlow<String?>(null)
    val openTableError: StateFlow<String?> = _openTableError.asStateFlow()

    fun clearOpenTableError() {
        _openTableError.value = null
    }

    /**
     * "Abrir mesa y ordenar" — abre (o reusa) la orden de [table] y arranca la
     * sesión activa; [onReady] navega, y recibe si la cuenta ya existía: otro aparato la abrió antes. Ver KDoc de
     * [TablesRepository.openTable] para el manejo offline (sesión provisional
     * con UUID local, promovida por [TableSyncCoordinator] al llegar el ack). [nombre]: el de «Abrir cuenta» («Juan»), si lo escribió.
     */
    fun openTableAndOrder(table: DiningTable, covers: Int, nombre: String? = null, onReady: (yaExistia: Boolean) -> Unit) {
        val venueId = deviceInfoManager.getVenueId() ?: return
        if (_isOpeningTable.value) return
        // Si al responder alguien ya arrancó o limpió una sesión (el mesero entró a otra cuenta —o a la MISMA otra vez— con
        // «Ver cuenta», que no espera esta apertura), la respuesta tardía no la reemplaza ni lo saca de ahí, y la mesa queda
        // abierta en el plano (Codex r3/r4; misma familia que «Mover mesa»).
        val epocaAlTocar = tableSession.epoch
        viewModelScope.launch {
            _isOpeningTable.value = true
            _openTableError.value = null
            // hz:9a3fa1e1:D4: si otro aparato acaba de ocupar ese lugar de barra, las dos cuentas quedan ahí, como en el POS. Antes salía «Ese
            // lugar de barra ya lo ocupa otra cuenta» y había que empezar otra vez.
            tablesRepository.openTable(venueId, table.id, covers, nombre, lugarDeBarra = table.isTabSlot).fold(
                onSuccess = { outcome ->
                    // Si ya existía (la abrió otro aparato), se llama como le pusieron allá: lo dice la cuenta al cargar.
                    val suNombre = nombre.takeIf { outcome.isProvisional || outcome.isNewOrder }
                    if (!outcome.isProvisional) {
                        // hz:ad478f92:D3: el plano que se ve es de antes de abrirla; si al volver no hay red, que no salga libre. Desde
                        // ya, sin esperar otro plano, y aunque el mesero ya esté en otra cuenta: ésta ya existe (Codex B r1 H3).
                        val cuenta = OpenCheckSummary(id = outcome.orderId, orderNumber = outcome.orderNumber.orEmpty(), version = outcome.version, name = suNombre, importeDesconocido = true)
                        abiertasConRed = abiertasConRed + (outcome.orderId to Triple(table.id, cuenta, cargasDelPlano))
                        pintando.withLock { _uiState.update { it.copy(tables = pintarConTraslados(sinTraslados, null, null)) } }
                    }
                    if (tableSession.epoch != epocaAlTocar) {
                        _isOpeningTable.value = false
                        return@fold
                    }
                    val sinBorrador = nadaCapturado(table.id, outcome.orderId)
                    if (outcome.isProvisional) {
                        tableSession.open(
                            tableId = table.id,
                            localOrderId = outcome.orderId,
                            tableNumber = table.number,
                            areaName = table.areaName,
                            sinBorradorAlEntrar = sinBorrador,
                            nombre = suNombre,
                            personas = covers,
                        )
                    } else {
                        tableSession.start(
                            TableSession.Active(
                                tableId = table.id,
                                tableNumber = table.number,
                                areaName = table.areaName,
                                orderId = outcome.orderId,
                                orderNumber = outcome.orderNumber,
                                version = outcome.version,
                                sinBorradorAlEntrar = sinBorrador,
                                nombre = suNombre,
                                personas = covers.takeIf { outcome.isNewOrder },
                            ),
                        )
                    }
                    _isOpeningTable.value = false
                    onReady(!outcome.isNewOrder)
                    // La cola abre la cuenta sin el cargo automático por grupo («15 % desde 12 personas»): el SERVIDOR no sabe si ya se cobró sin red.
                    // Ésta se abrió con red y no se ha cobrado nada: al fijar sus personas lo pone, como en una mesa. Queda en la cola si se corta.
                    if (table.isTabSlot && outcome.isNewOrder && !outcome.isProvisional) {
                        try {
                            tablesRepository.updateOrderDetails(venueId, outcome.orderId, isProvisional = false, name = null, covers = covers)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.e(e, "❌ [Tables] La cuenta %s quedó abierta sin revisar su cargo por grupo", outcome.orderId)
                        }
                    }
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    Timber.w(e, "❌ [Tables] No se pudo abrir la mesa %s", table.id)
                    _isOpeningTable.value = false
                    _openTableError.value = (e as? BackendHttpException)?.message ?: "No se pudo abrir la mesa"
                },
            )
        }
    }

    /** Al entrar no hay nada sin enviar de esa cuenta, ni de una abierta sin red en esa mesa que todavía no pasa a su folio (auditoría r2 #2). */
    private fun nadaCapturado(mesa: String, cuenta: String): Boolean =
        !pendingCart.tieneSinEnviar(cuenta) && !pendingCart.tieneSinEnviarSinRed(mesa)

    /**
     * "Ver cuenta" — mesa ocupada con dinero vivo. Lee `table.primaryCheck`,
     * NUNCA `table.currentOrder` directo: una mesa con el puntero
     * desincronizado (p.ej. tras cobrar una parte de un cheque dividido, el
     * server nulea/deja atrás `currentOrder` — `table.tpv.service.ts:143`) se
     * ve ocupada igual y tiene que poder abrirse (ver KDoc de
     * `DiningTable.primaryCheck`). No hace ninguna llamada de red: arranca la
     * sesión con lo que YA trae el plano y navega; `TableOrderScreen` recarga
     * el detalle completo al entrar.
     */
    fun viewExistingCheck(table: DiningTable, onReady: () -> Unit) {
        viewExistingCheck(table, check = null, onReady = onReady)
    }

    /**
     * "Ver cuenta" de UNA cuenta concreta de la mesa (D85): una mesa puede tener varias (la que la terminal abrió sin
     * red queda aparte junto a la de otro mesero, D51/D71) y la hoja de la mesa ofrece cada una. Sin [check], la
     * principal. Una cuenta que ya no está entre las de la mesa no arranca nada.
     *
     * La mesa se lee del plano VIGENTE (por id), no de la copia que traía la hoja al abrirse (Codex r1 #1): si mientras
     * la hoja estaba abierta otro aparato movió esa cuenta a otra mesa, no se abre bajo ésta; y la versión y el total
     * son los últimos que llegaron. Si la mesa ya no está en el plano (p. ej. una archivada que sólo se veía por esa
     * cuenta, Codex r2 #1), no se abre nada. Sólo sin plano cargado se usa la copia de la hoja. Un plano todavía
     * atrasado (el movimiento de otro aparato aún no llega) queda como antes de D85: es deuda aparte (Codex r5;
     * `docs/audit/deuda-encontrada.md`, 15-nov).
     */
    fun viewExistingCheck(table: DiningTable, check: OpenCheckSummary?, onReady: () -> Unit) {
        val plano = _uiState.value.tables
        val vigente = if (plano.isEmpty()) table else plano.firstOrNull { it.id == table.id } ?: return
        val order = if (check == null) {
            vigente.primaryCheck
        } else {
            vigente.openChecks.firstOrNull { it.id == check.id }
        } ?: return
        val sinBorrador = nadaCapturado(vigente.id, order.id)
        if (order.sinSubir) {
            // hz:403fe421:D5: la misma cuenta que abrió sin red, no otra.
            tableSession.open(
                tableId = vigente.id, localOrderId = order.id, tableNumber = vigente.number, areaName = vigente.areaName,
                sinBorradorAlEntrar = sinBorrador, nombre = order.name.takeIf { it != ABIERTA_SIN_INTERNET }, personas = order.covers,
            )
            onReady()
            return
        }
        tableSession.start(
            TableSession.Active(
                tableId = vigente.id,
                tableNumber = vigente.number,
                areaName = vigente.areaName,
                orderId = order.id,
                orderNumber = order.orderNumber,
                version = order.version,
                // hz:d9cc7052:D2: lo que falta; «Cobrar mesa» lo pinta mientras relee la cuenta.
                total = order.porCobrar,
                sinBorradorAlEntrar = sinBorrador,
                nombre = order.name,
                personas = order.covers,
                cuenta = order.etiqueta.takeIf { order.name.isNullOrBlank() && vigente.openChecks.size > 1 },
                meseroId = order.waiterId,
                mesero = order.waiterName,
            ),
        )
        onReady()
    }

    /** hz:ad478f92:D3: desde la mesa de donde salió, la MISMA cuenta en la mesa a donde se movió (Codex Astra: un solo folio). */
    fun verCuentaTrasladada(saliendo: CuentaSaliendo, onReady: () -> Unit) {
        val destino = _uiState.value.tables.firstOrNull { it.id == saliendo.destinoId } ?: return
        viewExistingCheck(destino, saliendo.cuenta, onReady)
    }

    // hz:d9cc7052:D2 — «Cobrar $X» desde la ventana de la mesa

    /** El último latido dice que el SERVIDOR contesta. La ventana lo observa para dejar de prometer un importe al caerse la red. */
    val servidorContesta: StateFlow<Boolean> = connectionStateManager.latido.map { it.contesto }
        .stateIn(viewModelScope, SharingStarted.Eagerly, connectionStateManager.latido.value.contesto)

    /**
     * ¿La ventana ofrece «Cobrar» de [cuenta]? Lo mismo que «Pagar» de «Ver cuenta»: falta dinero, la mesa es mía o puedo cobrar la de
     * otro, y no hay una ronda sin enviar (Codex r1 #1). Si no, sólo «Ver cuenta», que ya lo explica.
     */
    fun sePuedeCobrar(cuenta: OpenCheckSummary): Boolean =
        !cuenta.sinSubir && cuenta.porCobrar.signum() > 0 &&
            !tablesRepository.ownership.value.isLockedForPayment(cuenta.waiterId) &&
            !pendingCart.tieneSinEnviar(cuenta.id)

    /** ¿La ventana ofrece «Agregar productos» a [cuenta]? Como en «Ver cuenta»: con mesas por mesero, la de otro no se cambia. */
    fun sePuedeAgregar(cuenta: OpenCheckSummary): Boolean = !tablesRepository.ownership.value.isLockedForMe(cuenta.waiterId)

    /** La cuenta que la ventana de [table] ofrece cobrar; `null` = ninguna. Con varias, cada renglón abre la suya, como siempre. */
    fun cuentaPorCobrar(table: DiningTable): OpenCheckSummary? =
        table.openChecks.singleOrNull()?.takeIf { sePuedeCobrar(it) && !pendingCart.tieneSinEnviarSinRed(table.id) }

    /**
     * «Cobrar» de la ventana, de la [cuenta] que el mesero vio en el botón. Se decide con el plano VIGENTE: si otro aparato la acaba de
     * separar o de cambiar por otra (Codex código r1 #1, r2 #1), no abre nada; la ventana se repinta con lo que hay.
     */
    fun cobrarDesdeLaMesa(table: DiningTable, cuenta: OpenCheckSummary, onReady: () -> Unit) {
        val vigente = _uiState.value.tables.firstOrNull { it.id == table.id } ?: return
        if (cuentaPorCobrar(vigente)?.id == cuenta.id) viewExistingCheck(vigente, cuenta, onReady)
    }

    /**
     * ¿El importe de [cuenta] que trae el plano se puede poner en el botón? No con el último plano guardado (también mientras llega el
     * nuevo: `isLoading`), sin respuesta del SERVIDOR ni con algo propio sin subir (Codex r1 #5). Quien cobra es «Cobrar mesa», que relee
     * la cuenta: esto sólo decide el texto.
     */
    suspend fun importeAlDia(cuenta: OpenCheckSummary): Boolean {
        val venueId = deviceInfoManager.getVenueId() ?: return false
        if (_uiState.value.run { isOffline || isLoading && tables.isNotEmpty() } || !servidorContesta.value) return false
        return try {
            !saldoDeMesaSinRed.tieneAlgoSinSubir(venueId, cuenta.id, cuenta.cuentaAparteDe)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Tables] No se pudo revisar la cola de esta cuenta")
            false
        }
    }

    /** [importeAlDia], y otra vez cada que cambia la cola: un acuse puede vaciarla sin cambiar el plano (Codex código r2 #3). */
    fun importeAlDiaEnVivo(cuenta: OpenCheckSummary): Flow<Boolean> = flow {
        emit(importeAlDia(cuenta))
        val venueId = deviceInfoManager.getVenueId() ?: return@flow
        saldoDeMesaSinRed.cambiosDeLaCola(venueId, conLaDeAhora = true).collect { emit(importeAlDia(cuenta)) }
    }

    private companion object {
        const val VISTA_DE_MESAS = "vista_de_mesas_"
        const val AREA_DE_MESAS = "area_de_mesas_"
        /** Ver `porSincronizar`: mayor que cualquier carga, así que ningún plano la quita. */
        const val SIGUE_EN_LA_COLA = Long.MAX_VALUE
        const val SOCKET_RELOAD_DEBOUNCE_MS = 800L
        const val SOCKET_RELOAD_MAX_MS = 5_000L
        /** Lo mismo que el «Conectado» del aviso de conexión (`ConnectionViewModel`). */
        const val PLAN_AL_DIA_MS = 2_000L

        /** Más que los 3 s que tarda la franja de «Sin internet» y que los 2 s de su «Conectado». */
        const val AVISO_DEL_PLANO_MS = 4_000L
    }
}
