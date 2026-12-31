package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.features.permissions.presentation.override.conGerente
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.NetworkMonitor
import com.jaac.avoqado_tpv.features.tables.data.CAMBIO_CON_COBRO_POR_REVISAR
import com.jaac.avoqado_tpv.features.tables.data.EnvioDeRondas
import com.jaac.avoqado_tpv.features.tables.data.MOTIVO_PIN_JUNTAR
import com.jaac.avoqado_tpv.features.tables.data.PERMISO_DE_JUNTAR
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.RondaNoGuardadaException
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.SepararCuenta
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.avisoDeCambioDePrecio
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.ActiveStaffMember
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import dagger.hilt.android.lifecycle.HiltViewModel
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import com.jaac.avoqado_tpv.features.tables.domain.model.ronda
import com.jaac.avoqado_tpv.features.tables.domain.model.rondasQueTrae
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject

/**
 * `TableOrderScreen` (Plan C, Task 7) — lo ya enviado a cocina (agrupado por
 * ronda) vs lo pendiente de enviar. Puerto RECORTADO de
 * `avoqado-android/tables/presentation/TableOrderViewModel.kt` (`sendRound`
 * :403, write-ahead offline :539-576) — sin cursos/tiempos (menú por
 * horario), sin comandas (la TPV no tiene `PrintConfigRepository`/
 * `ComandaPrinter` — infraestructura que este repo no tiene todavía, no un
 * recorte silencioso), sin lealtad/descuentos/cargos por servicio (Task 8,
 * `TableCheckoutScreen`). El alcance real de esta tarea: ver el cheque, armar
 * y enviar una ronda, ofline-first, respetando propiedad de mesa.
 *
 * **Provisional-aware a propósito** (hallazgo documentado en el reporte de la
 * Task 5): [TablesRepository.addItems] SIEMPRE construye la URL con
 * `orderId` real — nunca se le debe llamar mientras
 * [TableSession.Active.isProvisional] sea true (la orden aún no existe en el
 * server). Mientras la sesión sea provisional, [sendRound] rutea por
 * [TableSession.buildAddItemsPayload] + [SyncOutbox.enqueue] directo, nunca
 * por el repositorio.
 */
@HiltViewModel
class TableOrderViewModel @Inject constructor(
    private val repository: TablesRepository,
    val tableSession: TableSession,
    val pendingCart: PendingRoundCart,
    private val tableSyncCoordinator: TableSyncCoordinator,
    private val syncOutbox: SyncOutbox,
    private val deviceInfoManager: DeviceInfoManager,
    private val secureStorage: SecureStorage,
    private val networkMonitor: NetworkMonitor,
    private val autorizacionDeGerente: AutorizacionDeGerente,
    /** D86: el saldo sin red de una cuenta que esta terminal abrió sin red (rondas propias menos efectivo propio). */
    private val saldoDeMesaSinRed: SaldoDeMesaSinRed,
    /** hz:403fe421:D6: quien termina el envío de la ronda aunque esta pantalla se cierre. */
    private val envioDeRondas: EnvioDeRondas,
    /** D1 (hz:163ad26c:D1): los avisos del SERVIDOR sobre ESTA cuenta (otro aparato abona o manda una ronda). */
    private val socketManager: SocketManager,
    /** hz:f0b1dac7:D1 (Codex r3 #3): si el SERVIDOR contesta (el Wi‑Fi puede estar conectado sin salida). */
    connectionStateManager: ConnectionStateManager,
    private val separarCuenta: SepararCuenta,
    private val ponAutomaticos: PonAutomaticos,
) : ViewModel() {
    /** La hora que se le enseña al mesero es la del negocio, no el desfase que trae el servidor. */
    val zonaDelNegocio: java.time.ZoneId get() = com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)


    /**
     * Fase 1 — solo consumido hoy por [compItems] (UI): cortesía de artículo
     * puntual es online-only (ver KDoc de esa función) y
     * [CompOrderSheet][com.jaac.avoqado_tpv.features.tables.presentation.CompOrderSheet]
     * necesita saber ANTES del tap si debe deshabilitar esa mitad del sheet —
     * mismo patrón que `TableCheckoutViewModel.networkMonitor`.
     */
    private val _isOnline = MutableStateFlow(networkMonitor.isConnected())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    /** hz:f0b1dac7:D1 (Codex r3 #3): la cuenta regalada sólo se cierra si el SERVIDOR contesta, no basta el Wi‑Fi. */
    val servidorContesta: StateFlow<Boolean> = connectionStateManager.connectionState
        .map { it.contestaElServidor }
        .stateIn(viewModelScope, SharingStarted.Eagerly, connectionStateManager.connectionState.value.contestaElServidor)

    private val _check = MutableStateFlow<OrderDetail?>(null)
    val check: StateFlow<OrderDetail?> = _check.asStateFlow()

    /** hz:80ad6cb1:D2 (paso B): el efectivo propio que la cuenta pintada todavía no cuenta (renglón «Efectivo por confirmar»). */
    private val _efectivoPorConfirmar = MutableStateFlow(java.math.BigDecimal.ZERO)

    /** hz:80ad6cb1:D2: el sello ([SaldoDeMesaSinRed.sello]) con que salió la lectura de la cuenta pintada. */
    private var selloDeLaPintada = 0L

    /**
     * hz:80ad6cb1:D2 (paso C, founder 13-dic): el carril de la cuenta. Leerla y pintarla (la cuenta y su «Efectivo por confirmar») pasa
     * aquí, una vez a la vez: así ningún cálculo cae sobre una cuenta que otro pintó mientras tanto (Codex b-r4 a b-r7). Hay a lo más
     * una lectura corriendo y una esperando; la que se pide mientras se junta con la que espera ([cargar]).
     */
    private val carril = kotlinx.coroutines.sync.Mutex()
    private var lecturaEnEspera = false
    val efectivoPorConfirmar: StateFlow<java.math.BigDecimal> = _efectivoPorConfirmar.asStateFlow()

    private val _isLoadingCheck = MutableStateFlow(false)
    val isLoadingCheck: StateFlow<Boolean> = _isLoadingCheck.asStateFlow()

    /** hz:9a3fa1e1:D4: algo de aquí ya la cambió y la que se ve es la de antes: «Cobrar» no promete su importe hasta releerla. */
    private val _porActualizar = MutableStateFlow(false)
    /** Cuántos cambios de aquí van: una lectura que salió antes del último trae la cuenta de antes. */
    private var cambiosDeAqui = 0
    val porActualizar: StateFlow<Boolean> = _porActualizar.asStateFlow()

    /**
     * 🔴 Bug real (Mesa M1, `cmsds40wp000cc9ixmm8u71f4`, encontrado en vivo en
     * el PAX del founder): [loadCheck] fallando (blip de red, timeout, un
     * 500) dejaba [_check] en `null` SIN ninguna señal — `TableOrderScreen`
     * no tenía forma de distinguir "cuenta genuinamente vacía" de "no se pudo
     * cargar", así que caía siempre en `EmptyOrderState`
     * ("Todavía no hay nada en esta cuenta"), IDÉNTICO a una mesa realmente
     * vacía. El server tenía los 3 artículos y $199.00 completos — la falla
     * era puramente de UI, y bloqueaba al mesero de cobrar una cuenta con
     * dinero real. `onRetryLoad` ya viajaba hasta `TableOrderScreenContent`
     * pero nunca se usaba ahí — el candado de retry existía a medias.
     *
     * Solo se enciende cuando [_check] TODAVÍA es `null` (primera carga) —
     * un refresh fallido sobre una cuenta YA visible nunca debe borrarla ni
     * disfrazarla de "no se pudo cargar" (ver el `_error` toast existente
     * para ese caso).
     */
    private val _checkLoadFailed = MutableStateFlow(false)
    val checkLoadFailed: StateFlow<Boolean> = _checkLoadFailed.asStateFlow()

    /** Va una ronda de esta cuenta en camino, la haya mandado esta pantalla o la de antes de salir y volver a entrar. */
    val isSending: StateFlow<Boolean> = pendingCart.enCamino.map { it.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * 🔴 Hallazgo real (founder, PAX en vivo — reporte "se quedó trabado" /
     * "tardó mucho" en "sincronizando orden"): [sendRound] SÍ tenía candado
     * anti-doble-tap (la ronda en camino se aparta, ver [EnvioDeRondas]) y el envío
     * en sí medía ~1s en condiciones sanas — el problema no era duplicar la
     * ronda, era la EXPERIENCIA durante la espera. El único cambio visible
     * mientras `isSending` es `true` es un `CircularProgressIndicator` mudo
     * ([AvoqadoButton][com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton]
     * con `loading=true`) — sin texto, sin tiempo transcurrido, sin ninguna
     * señal que distinga "sigue trabajando" de "se congeló". Contra el
     * sandbox (ngrok + servidor local), o cualquier bache real de red, el
     * `OkHttpClient` de `NetworkModule` no falla hasta su `callTimeout` de
     * 25s — así que un envío lento puede dejar ESE spinner mudo girando
     * hasta 25 segundos SIN que el mesero tenga forma de saber si algo va
     * a pasar.
     *
     * Esta bandera NO es otro candado de negocio — [isSending] sigue
     * siendo la única fuente de verdad para eso. Es puramente de
     * PRESENTACIÓN: pasado [SEND_ROUND_REASSURANCE_DELAY_MS] sin que el
     * envío haya terminado, `TableOrderScreen` pinta un texto de
     * reafirmación ("Sigue enviando…") junto al botón — nunca reemplaza al
     * spinner, nunca toca [AvoqadoButton] (compartido con "Cobrar",
     * intocable por regla dura), vive enteramente en `features/tables/`.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val sendTakingLong: StateFlow<Boolean> = isSending.transformLatest { enviando ->
        emit(false)
        if (enviando) {
            delay(SEND_ROUND_REASSURANCE_DELAY_MS)
            emit(true)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Líneas de «Por enviar», con las que ya van en camino — ver [PendingRoundCart]. */
    val pendingLines: StateFlow<List<PendingRoundCart.Line>> = pendingCart.porEnviar

    /**
     * Rondas "enviadas" SIN red — ya salieron del carrito, esperan el ack del
     * replay del outbox. `TableOrderScreen` las pinta con la etiqueta "Por
     * sincronizar", NUNCA como error (offline es estado normal — ver
     * `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.3).
     */
    val queuedLines: StateFlow<List<PendingRoundCart.Line>> = pendingCart.porSincronizar

    /** Ver [PendingRoundCart.recienEnviadas]. */
    val recienEnviadas: StateFlow<List<PendingRoundCart.Line>> = pendingCart.recienEnviadas

    // Antes del `init`: la primera lectura de la cuenta lo consulta (hz:1fe59a0f:D2).
    private val _isMoving = MutableStateFlow(false)
    val isMoving: StateFlow<Boolean> = _isMoving.asStateFlow()

    /** Número y área de las mesas según el último plano que contestó en esta pantalla («Mover mesa» o [nombrarDelPlano]) (Codex r2 #1, r3 #2). */
    private val mesasConocidas = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String?>>()

    /** La mesa que se corrigió sin conocer su nombre: las siguientes lecturas lo piden al plano (Codex r2 #2). */
    @Volatile private var mesaSinNombre: String? = null

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** hz:nube0000:na9926fa: el SERVIDOR cobró otro precio que el que mostró la terminal. Aparte de [notice]: «Ronda enviada a cocina» lo tapaba. */
    private val _avisoDePrecio = MutableStateFlow<String?>(null)
    val avisoDePrecio: StateFlow<String?> = _avisoDePrecio.asStateFlow()

    /** Como [consumeNotice]: sólo el que se mostró. */
    fun consumeAvisoDePrecio(mostrado: String) {
        _avisoDePrecio.compareAndSet(mostrado, null)
    }

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /**
     * Propiedad de mesa ("Solo el propietario puede modificar sus mesas") —
     * el cheque es de OTRO mesero, el switch del venue está encendido, y yo no
     * tengo `canManageAllTables` → la pantalla se pinta read-only. El server
     * refuerza la regla en el reducer de replay (`assertOwnership` en
     * `sync.mobile.service.ts`) de todos modos — esto es UX, no el candado real.
     *
     * Mientras la cuenta no carga manda lo que dice el plano ([duenoDe]). Sin dueño (mesa recién abierta) siempre da `false` —
     * [TableOwnership.isLockedForMe] exige `ownerId != null` —: nunca bloquea antes de saber quién es.
     */
    val readOnly: StateFlow<Boolean> = combine(_check, repository.ownership) { check, ownership ->
        ownership.isLockedForMe(duenoDe(check))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * hz:9a3fa1e1:D4: sin internet la cuenta de otro mesero no carga; se dejaba capturar con «Lo que agregues se guarda y sube solo.» y al
     * volver la red el SERVIDOR la rechazaba.
     */
    private fun duenoDe(check: OrderDetail?): String? = if (check == null) tableSession.current()?.meseroId else check.servedBy?.id

    /** hz:9a3fa1e1:D4: «Enviar ronda» del menú ya se tocó y espera su turno ([enviarDesdeElMenu]). */
    private val _porMandar = MutableStateFlow(false)
    val porMandar: StateFlow<Boolean> = _porMandar.asStateFlow()

    /** hz:403fe421:D6: cuántos productos se perderían al salir de la mesa; con alguno, la pantalla pregunta antes. Los de otro mesero (solo lectura) no los puede tirar. */
    val productosSinEnviar: StateFlow<Int> = combine(pendingCart.lines, _check, readOnly, _porMandar) { lineas, _, _, porMandar ->
        if (esDeOtroMesero() && !porMandar) 0 else lineas.sumOf { it.quantity }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Lo que ya estaba capturado al entrar puede ser de otro mesero. */
    private val habiaBorrador: Boolean = tableSession.current()?.let {
        pendingCart.ensureOrder(it)
        pendingCart.lines.value.isNotEmpty()
    } == true

    /** Con mesas por mesero, no se agrega ni se envía lo capturado por otro mientras se sabe de quién es la mesa (hz:403fe421:D6, Codex r7 #1). */
    val esperaSaberDeQuienEs: StateFlow<Boolean> = combine(_check, _isLoadingCheck) { _, cargando ->
        habiaBorrador && cargando && esDeOtroMesero()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * ¿Ni siquiera puedo COBRARLA?
     *
     * 🔴 Distinto de [readOnly] A PROPÓSITO. El server exime la ruta de cobro de
     * la propiedad de mesa con `tables:pay-any` (`PAYMENT_OWNERSHIP_OVERRIDES`,
     * aplicado también por el reducer de `PAY_CASH`), así que el CAJERO liquida
     * el cheque de un mesero sin poder editarlo. Mientras "Pagar" colgó de
     * [readOnly], el botón **ni se pintaba** para un cajero — la llamada nunca
     * salía, el 403 nunca llegaba, y el gate del cliente era lo ÚNICO que
     * bloqueaba (la forma cara del bug: no deja rastro en el log del server).
     *
     * Sólo gobierna el botón "Pagar". Todo lo que EDITA —enviar ronda,
     * descontar, cortesiar, cancelar, mover, fusionar, separar, reasignar—
     * sigue colgando de [readOnly] y de [blockedByOwnership].
     */
    val readOnlyForPayment: StateFlow<Boolean> = combine(_check, repository.ownership) { check, ownership ->
        ownership.isLockedForPayment(duenoDe(check))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Nombre del dueño para el aviso de arriba y las razones de ⋮. */
    val lockOwnerName: StateFlow<String?> = combine(_check, repository.ownership) { check, ownership ->
        if (!ownership.isLockedForMe(duenoDe(check))) return@combine null
        if (check == null) return@combine tableSession.current()?.mesero
        check.servedBy?.run { "$firstName $lastName".trim().ifBlank { null } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val venueId: String? get() = deviceInfoManager.getVenueId()

    /**
     * D86: el saldo de una cuenta que ESTA terminal abrió sin red, o que separó y no ha subido (hz:14c40593:D5); `null` = manda [check]. Es el
     * único número con el que «Pagar» de esas cuentas se pinta; en gris trae su razón. Ver [SaldoDeMesaSinRed].
     */
    /** hz:403fe421:D6: ver [SaldoDeMesaSinRed.rondaSinSubir], en la última lectura de la cuenta. */
    private val _rondaSinSubir = MutableStateFlow(false)
    val rondaSinSubir: StateFlow<Boolean> = _rondaSinSubir.asStateFlow()

    /** hz:9a3fa1e1:D4: ver [SaldoDeMesaSinRed.totalPorCambiar]: el total que se ve todavía no trae, p. ej., la cortesía guardada sin conexión. */
    private val _totalPorCambiar = MutableStateFlow(false)
    val totalPorCambiar: StateFlow<Boolean> = _totalPorCambiar.asStateFlow()

    private val _saldoSinRed = MutableStateFlow<SaldoSinRed?>(null)
    val saldoSinRed: StateFlow<SaldoSinRed?> = _saldoSinRed.asStateFlow()

    /**
     * D16 (hz:033d44ca:D16): una ronda que esta terminal mandó sin red a ESTA cuenta y que el SERVIDOR puso en una cuenta aparte
     * porque otra caja ya la había cobrado (D7). Sin el aviso, la ronda desaparecía de la cuenta cobrada y la mesera la creía
     * perdida (acta de D7, N86). Se arma de la cola en disco tras cada lectura de la cuenta, buena o fallida (Codex r1 #1); `null`
     * si no hay.
     *
     * Sólo dice lo que el ACK guardó y ya no cambia (Codex r2, regla de parada): a dónde fue la ronda y por cuánto quedó esa
     * cuenta. Nunca si la cuenta aparte se debe ahora ni en qué mesa está ahora: eso lo cambian otras cajas en cualquier momento
     * (la cobran, la mueven, la juntan) y un aviso guardado mentía. Eso lo dice la cuenta misma al abrirla.
     */
    private val _cuentaAparte = MutableStateFlow<AvisoDeCuentaAparte?>(null)
    val cuentaAparte: StateFlow<AvisoDeCuentaAparte?> = _cuentaAparte.asStateFlow()

    private val _abriendoCuentaAparte = MutableStateFlow(false)
    val abriendoCuentaAparte: StateFlow<Boolean> = _abriendoCuentaAparte.asStateFlow()

    /** D16: sólo la revisión más nueva del aviso se aplica (dos lecturas seguidas de la cuenta). Antes de `init`. */
    private var revisionesDeCuentaAparte = 0L

    /**
     * D16: «Abrir cuenta aparte». Lee la cuenta aparte del SERVIDOR en ese momento y la abre en la mesa donde está ahora (otro
     * aparato pudo moverla, Codex r1 #3 y r2 #2), sin salir de esta pantalla. Lo que la mesera tenía sin mandar en el carrito se va
     * con ella (en la cobrada no se podía mandar). Si no se puede leer, no cambia nada y lo dice. Si mientras leía la mesera salió
     * o entró a otra cuenta, no la mueve de ahí. Mientras abre no se puede «Enviar ronda», ni abrir mientras se envía (Codex r4).
     *
     * Codex r3: mientras esta terminal tenga algo sin subir (o por revisar) de la cobrada, no se abre: eso nombra la cobrada y en la
     * cuenta aparte nadie lo vería ni frenaría su cobro. Como «Abrir» y «Enviar ronda» se excluyen durante TODA la apertura (Codex
     * r4), nada nuevo para la cobrada nace entre esa revisión y el cambio de cuenta.
     */
    fun abrirCuentaAparte() {
        val aviso = _cuentaAparte.value ?: return
        val vId = venueId ?: return
        val original = tableSession.current() ?: return
        if (_abriendoCuentaAparte.value || pendingCart.enCamino.value.isNotEmpty()) return
        _abriendoCuentaAparte.value = true
        val epocaAlTocar = tableSession.epoch
        viewModelScope.launch {
            try {
                // hz:80ad6cb1:D2 (paso C, Codex c-r1 #3): el sello va ANTES de leer la cuenta aparte, y su «Efectivo por confirmar» cuenta el
                // efectivo que el SERVIDOR confirmó en ELLA mientras se leía. Con la cola ilegible no se abre (Codex c-r2 #5): no se sabe.
                val sello = saldoDeMesaSinRed.sello()
                val leida = repository.getOrder(vId, aviso.orderId).getOrNull()?.takeIf { it.id == aviso.orderId }
                val actual = tableSession.current()
                if (tableSession.epoch != epocaAlTocar || actual == null || actual.orderId != original.orderId) return@launch
                val mesa = leida?.tableId
                if (leida == null || mesa == null) {
                    _error.value = NO_SE_ABRIO_LA_CUENTA_APARTE
                    return@launch
                }
                if (pendienteDeLaMesa(vId, actual) != null) {
                    _error.value = ESPERA_A_QUE_SE_SUBA_PARA_ABRIR
                    return@launch
                }
                // Después de revisar lo pendiente: lo que ya no está pendiente ya salió de la cola y su marca lo trae.
                val porConfirmar = efectivoPorConfirmarDeLaCuenta(vId, leida.id, emptyList(), sello, leida)
                if (porConfirmar == null) {
                    _error.value = NO_SE_ABRIO_LA_CUENTA_APARTE
                    return@launch
                }
                if (tableSession.epoch != epocaAlTocar || tableSession.current()?.orderId != original.orderId) return@launch
                val mismaMesa = mesa == actual.tableId
                pendingCart.promote(actual.orderId, leida.id)
                tableSession.start(
                    actual.copy(
                        tableId = mesa,
                        tableNumber = if (mismaMesa) actual.tableNumber else leida.tableName?.removePrefix("Mesa ")?.takeIf { it.isNotBlank() },
                        areaName = actual.areaName.takeIf { mismaMesa },
                        orderId = leida.id,
                        orderNumber = leida.orderNumber.takeIf { it.isNotBlank() },
                        version = leida.version,
                        total = leida.total,
                        mode = TableSession.Mode.ORDERING,
                        isProvisional = false,
                        localOrderId = null,
                        partes = null,
                        sinBorradorAlEntrar = false,
                        nombre = leida.customerName,
                    ),
                )
                _cuentaAparte.value = null
                _efectivoPorConfirmar.value = porConfirmar
                selloDeLaPintada = sello
                pendingCart.yaVienen(leida.id, leida.rondasQueTrae)
                decidirPorSuCliente(leida.id, leida)
                _check.value = leida
                loadCheck()
            } finally {
                _abriendoCuentaAparte.value = false
            }
        }
    }

    /** hz:2eb4740a:D14: el cliente lo pone la tablet; aquí sólo se respeta el de la última lectura que lo dijo. */
    private fun decidirPorSuCliente(orderId: String, leida: OrderDetail) {
        val grupo = leida.customerGroup ?: return
        pendingCart.cambiarDeCliente(orderId, (grupo as? JsonObject)?.get("id")?.asString, ponAutomaticos)
    }

    /** D16: revisa en la cola (en disco) si una ronda de [session] cayó en una cuenta aparte. Sin red: no lee nada del SERVIDOR. */
    private fun revisarCuentaAparte(venueId: String, session: TableSession.Active) {
        val miRevision = ++revisionesDeCuentaAparte
        viewModelScope.launch {
            val aparte = try {
                saldoDeMesaSinRed.cuentaAparte(venueId, session.orderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [TableOrder] No se pudo revisar la cola por una cuenta aparte")
                return@launch // se conserva el aviso que hubiera
            }
            if (miRevision != revisionesDeCuentaAparte || tableSession.current()?.orderId != session.orderId) return@launch
            _cuentaAparte.value = aparte?.let {
                AvisoDeCuentaAparte(
                    orderId = it.orderId,
                    texto = textoDeCuentaAparte(monto = it.total),
                )
            }
        }
    }

    /** D86 (Codex r4): sólo el cálculo más nuevo del saldo sin red se aplica (uno viejo puede llegar después). Antes de `init`. */
    private var calculosDeSaldo = 0L

    /** D86 (Codex r5 #2): relectura de la cuenta mientras una ronda propia no sube (con tope). Antes de `init`. */
    private var relecturaDeLaMesa: kotlinx.coroutines.Job? = null
    private var relecturasDeLaMesa = 0

    /** D86 (Codex r7 H4): la última lectura vio algo propio sin subir de esta cuenta (aunque «Por sincronizar» esté vacío). */
    private var habiaPendienteSinSubir = false

    /** hz:14c40593:D5: qué se puede separar de la cuenta, y lo que trae mientras sólo lo sabe la cola; `null` = no se sabe qué tiene. */
    private val _separable = MutableStateFlow<SepararCuenta.Revisada?>(null)
    val separable: StateFlow<SepararCuenta.Revisada?> = _separable.asStateFlow()

    /** La hoja «Separar cuenta», si está abierta. */
    private val _separar = MutableStateFlow<HojaDeSeparar?>(null)
    val separar: StateFlow<HojaDeSeparar?> = _separar.asStateFlow()

    /** Se separó y la sesión ya es la de la cuenta nueva: la pantalla abre su «Cobrar» ([alIrACobrar]). */
    private val _cuentaNueva = MutableStateFlow(false)
    val cuentaNueva: StateFlow<Boolean> = _cuentaNueva.asStateFlow()

    init {
        tableSession.current()?.let { pendingCart.ensureOrder(it) }
        viewModelScope.launch { envioDeRondas.terminos.collect(::alTerminarUnaRonda) }
        viewModelScope.launch {
            syncOutbox.preciosCobrados.collect { cobrado ->
                val aviso = avisoDeCambioDePrecio(cobrado.cambios) ?: return@collect
                launch { // aparte: esperar aquí adentro detendría los avisos que siguen (Codex código r3 #1)
                    // La mesa abierta sin red puede estrenar su id real un momento después de que sube su ronda (Codex código r1 #5): se espera a
                    // saber cuál es. Con cualquier otra no se espera, o el aviso de una cuenta que ya se dejó saldría al volver a ella (r2 #4).
                    val enPantalla = withTimeoutOrNull(ESPERA_DEL_ID_REAL_MS) { tableSession.active.first { it?.isProvisional != true } }
                    if (enPantalla?.orderId != cobrado.orderId) return@launch
                    // Dos rondas que suben juntas se dicen juntas; la misma confirmada por la red y por la cola, una vez.
                    _avisoDePrecio.update { ya -> (ya.orEmpty().lines() + aviso.lines()).filter { it.isNotEmpty() }.distinct().joinToString("\n") }
                }
            }
        }
        viewModelScope.launch {
            // hz:14c40593:D5: con algo por enviar o en camino, «Separar cuenta» espera.
            pendingCart.porEnviar.drop(1).collect {
                val session = tableSession.current()
                val vId = venueId
                if (session != null && vId != null) revisarSiSeSepara(vId, session)
            }
        }
        viewModelScope.launch {
            // D86: al volver la red, la cuenta se relee sola (antes «Por sincronizar» se quedaba hasta otra acción).
            var conectadaAntes = networkMonitor.isConnected()
            networkMonitor.networkStateFlow.collect { info ->
                _isOnline.value = info.isConnected
                if (info.isConnected && !conectadaAntes) {
                    relecturasDeLaMesa = 0
                    loadCheck()
                }
                conectadaAntes = info.isConnected
            }
        }
        viewModelScope.launch {
            // hz:9a3fa1e1:D4 (PAX, 23-dic): con el Wi‑Fi arriba y el SERVIDOR mudo, la cuenta se quedaba en «No se pudo cargar…» aunque ya
            // contestara. Como «Cobrar» (hz:d9cc7052:D2), se relee sola.
            servidorContesta.drop(1).collect { contesta -> if (contesta) actualizarCuenta() }
        }
        viewModelScope.launch {
            // D86: el ACK de OPEN_TABLE promueve la sesión (mismo epoch): la cuenta ya existe en el SERVIDOR y se lee sola;
            // mientras siga provisional, cualquier cambio de la sesión (p. ej. un cobro en «Cobrar») recalcula su saldo.
            var antes = tableSession.current()
            tableSession.active.collect { ahora ->
                val previa = antes
                val promovida = previa != null && previa.isProvisional && ahora != null && !ahora.isProvisional && previa.tableId == ahora.tableId
                antes = ahora
                if (promovida) {
                    _saldoSinRed.value = null
                    loadCheck()
                } else if (previa != null && ahora != null && previa.orderId != ahora.orderId && _check.value?.id != ahora.orderId) {
                    // hz:14c40593:D5: se separó una cuenta (aquí o en «Cobrar», encima de ésta) y la sesión ya es la de la nueva. Quien le
                    // pregunta al SERVIDOR es «Cobrar».
                    soltarLaCuentaAnterior()
                    cargar(reproducir = false)
                } else if (ahora?.isProvisional == true) {
                    recalcularSaldoSinRed()
                }
            }
        }
        venueId?.let { vId ->
            viewModelScope.launch {
                // Con la foto de ahora: el acuse que llegue entre abrir la cuenta y empezar a observar viene en ella (Codex r3 #3).
                saldoDeMesaSinRed.cambiosDeLaCola(vId, conLaDeAhora = true).collect { pasarLoGuardadoASuCuenta(vId) }
            }
            viewModelScope.launch {
                // D86 (Codex r7 H2–H4): cada cambio de la cola (un ACK, un rechazo, una ronda que sube, también del trabajador)
                // vuelve a calcular: el saldo sin red de una mesa provisional, o la cuenta si algo propio estaba sin subir.
                // r8 H2: sin condiciones (una lectura vieja pudo apagar las banderas antes de que llegara el aviso), y r8 R1:
                // sin reproducir la cola (si no, la escritura del replay vuelve a avisar sin fin).
                saldoDeMesaSinRed.cambiosDeLaCola(vId).collect {
                    val actual = tableSession.current() ?: return@collect
                    if (actual.isProvisional) recalcularSaldoSinRed() else cargar(reproducir = false)
                }
            }
        }
        viewModelScope.launch {
            // D1 (hz:163ad26c:D1, 16-nov): si OTRO aparato le cambia esta cuenta con la pantalla abierta (abona, manda una
            // ronda), el SERVIDOR avisa con el id de la orden y la cuenta se relee sola; antes sólo al salir y volver, y «Pagar»
            // seguía con el restante viejo mientras «Cobrar» ya decía otro. Sin reproducir la cola (D86 r8). Un aviso por ráfaga.
            var relecturaPorAviso: kotlinx.coroutines.Job? = null
            socketManager.events.collect { event ->
                val actual = tableSession.current()
                if (actual == null || actual.isProvisional || !event.cambiaLaCuentaDe(actual)) return@collect
                relecturaPorAviso?.cancel()
                relecturaPorAviso = launch {
                    delay(RELECTURA_POR_AVISO_MS)
                    cargar(reproducir = false)
                }
            }
        }
        // D86: después de los colectores: si la carga promueve la sesión en el acto (apertura ya confirmada), alguien la ve.
        loadCheck()
    }

    /** D86: recalcula [saldoSinRed] de la cola. Sólo para una sesión provisional; si no, `null`. */
    fun recalcularSaldoSinRed() {
        val session = tableSession.current()
        val vId = venueId
        if (session == null || !session.isProvisional || vId == null) {
            _saldoSinRed.value = null
            return
        }
        viewModelScope.launch { pintarElSaldoDeLaCola(vId, session) }
    }

    /** Lo de [recalcularSaldoSinRed]. También para la original de una separación que no ha subido (hz:14c40593:D5). */
    private suspend fun pintarElSaldoDeLaCola(vId: String, session: TableSession.Active) {
        val miCalculo = ++calculosDeSaldo
        var conRonda = true // si la cola no se deja leer, no se dice «Todavía no hay nada en esta cuenta»
        val saldo = try {
            if (session.isProvisional) {
                // D86 (Codex r0 #2): si el ACK de la apertura llegó por otro camino (p. ej. el cobro en efectivo reprodujo la
                // cola), la cola en disco lo guardó: se promueve aquí y la pantalla lee la cuenta del SERVIDOR.
                val apertura = saldoDeMesaSinRed.aperturaConfirmada(vId, session.orderId)
                if (apertura != null) {
                    tableSyncCoordinator.onAck(SyncIntentTypes.OPEN_TABLE, session.orderId, apertura.orderId, apertura.orderNumber, apertura.version)
                    return
                }
                // hz:14c40593:D5: no se pudo separar: la sesión ya regresó a la original y el colector la lee.
                separarCuenta.regresarSiNoSeSeparo(vId, session)?.let { noSeSeparo ->
                    _error.value = noSeSeparo
                    return
                }
            }
            // Con la apertura rechazada, su ronda ya está en «Acciones rechazadas»: aquí deja de decir «Por sincronizar» (Codex r7 #7).
            rondasQueYaSubieron(vId, session)
            saldoDeMesaSinRed.saldo(vId, session.orderId).also { conRonda = saldoDeMesaSinRed.rondaDeProvisional(vId, session.orderId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [TableOrder] No se pudo leer la cola para el saldo sin red")
            SaldoSinRed.EnGris(com.jaac.avoqado_tpv.features.tables.data.SALDO_NO_RECUPERADO)
        }
        // Sólo si la sesión sigue siendo esa misma cuenta.
        val actual = tableSession.current()
        if (miCalculo != calculosDeSaldo || actual?.orderId != session.orderId || actual.isProvisional != session.isProvisional) return
        _check.value = null
        _efectivoPorConfirmar.value = java.math.BigDecimal.ZERO
        _porActualizar.value = false
        _totalPorCambiar.value = false
        _saldoSinRed.value = saldo
        _rondaSinSubir.value = conRonda
        revisarSiSeSepara(vId, session)
    }

    /** hz:14c40593:D5: la sesión pasó a otra cuenta: nada de la anterior se queda a la vista. */
    private fun soltarLaCuentaAnterior() {
        _check.value = null
        _checkLoadFailed.value = false
        _efectivoPorConfirmar.value = java.math.BigDecimal.ZERO
        _porActualizar.value = false
        _totalPorCambiar.value = false
        _cuentaAparte.value = null
        _avisoDePrecio.value = null
        _rondaSinSubir.value = false
        _saldoSinRed.value = null
        _separable.value = null
        habiaPendienteSinSubir = false
        mesaSinNombre = null
        relecturaDeLaMesa?.cancel()
        relecturaDeLaMesa = null
        relecturasDeLaMesa = 0
    }

    /** Carga (o recarga) el cheque desde el server. Sesión provisional = nada que cargar todavía. */
    fun loadCheck() = cargar(reproducir = true)

    private fun releerLoCambiado() {
        cambiosDeAqui++
        _porActualizar.value = true
        loadCheck()
    }

    private var fueACobrar = false

    /** Ver [EnvioDeRondas.cuentaALaVista]. */
    private val cuentaALaVista: () -> String? = { if (readOnly.value || esDeOtroMesero()) null else tableSession.current()?.orderId }

    /** Otra pantalla la tapó, o se salió. Sólo se quita la suya: al volver a entrar, la nueva pudo registrarse antes. */
    fun alDejarElFrente() {
        if (envioDeRondas.cuentaALaVista === cuentaALaVista) envioDeRondas.cuentaALaVista = { null }
    }

    override fun onCleared() {
        alDejarElFrente()
        super.onCleared()
    }

    /** hz:80ad6cb1:D2: la pantalla avisa que se va a «Cobrar» (ver [alVolverAlFrente]). */
    fun alIrACobrar() {
        fueACobrar = true
        _cuentaNueva.value = false
    }

    /**
     * hz:80ad6cb1:D2 (visto en la N86, 12-dic): al regresar de «Cobrar» (un descuento, un cargo o un abono puestos en ESTA terminal)
     * la cuenta se relee: el aviso del SERVIDOR no llega a quien hizo el cambio, y «Pagar» seguía con el total de antes. Sólo al
     * regresar de «Cobrar» (Codex r5 #2 y #3: volver del menú o de otra app releía y podía pisar la versión de una ronda recién
     * mandada o el borrador de «Editar detalles»). Sin reproducir la cola (D86 r8), como el aviso. Si falla, se queda lo último
     * que se sabía, como cualquier relectura de esta pantalla («Cobrar» relee la suya y cobra lo correcto): un reintento propio
     * abría carreras con el aviso y la relectura de D86 (Codex r6, `docs/audit/2026-12-12-d2-mesas-tpv/direccion.md`).
     */
    fun alVolverAlFrente() {
        envioDeRondas.cuentaALaVista = cuentaALaVista
        if (!fueACobrar) return
        fueACobrar = false
        cargar(reproducir = false)
    }

    /**
     * D86 (Codex r8 R1): con [reproducir] en `false` sólo lee (sin reproducir la cola). Es la que usa el aviso de la cola: el
     * replay escribe la cola (p. ej. la referencia del turno en cada intento) y, con él, el aviso volvería a disparar la lectura
     * sin fin. La cola ya la reproduce el trabajador; aquí sólo se lee lo que cambió.
     */
    private fun cargar(reproducir: Boolean) {
        val session = tableSession.current() ?: return
        pendingCart.ensureOrder(session)
        val vId = venueId
        if (reproducir && vId != null && !session.isProvisional) {
            // Best-effort: drena el outbox antes de leer, para que el GET ya vea las rondas que se mandaron sin red. Nunca lanza salvo
            // CancellationException — se blinda igual (mismo patrón que TablesViewModel.loadTables). Va FUERA del [carril] (Codex
            // c-r1 #5): subir varios lotes puede tardar, y mientras tanto la lectura de un aviso no espera; ésta se pide al terminar.
            viewModelScope.launch {
                _isLoadingCheck.value = true
                // hz:14c40593:D5: lo que se separó sin subir ya se sabe: no espera a que la subida conteste.
                if (repository.esperaSuSeparacion(vId, session.orderId)) pintarElSaldoDeLaCola(vId, session)
                try {
                    tableSyncCoordinator.replay(vId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "⚠️ [TableOrder] replay() del outbox falló antes de cargar la cuenta")
                }
                pedirLectura()
            }
            return
        }
        pedirLectura()
        // hz:14c40593:D5 (r1·3): la separación que crea esta cuenta sigue en la cola.
        if (reproducir && vId != null && _isOnline.value) viewModelScope.launch {
            if (separarCuenta.preguntar(vId, session)) recalcularSaldoSinRed()
        }
    }

    /**
     * hz:80ad6cb1:D2 (paso C, founder 13-dic): una lectura a la vez ([carril]). La que se pide mientras otra espera se junta con ella;
     * la que se pide mientras otra corre, espera a que termine. Antes cada aviso lanzaba su lectura y una guardia por caso decidía cuál
     * pintaba (D1 r6, D86 r6, b-r4 a b-r7).
     */
    private fun pedirLectura() {
        if (lecturaEnEspera) return
        lecturaEnEspera = true
        viewModelScope.launch {
            carril.withLock {
                lecturaEnEspera = false
                leerYPintar()
            }
        }
    }

    /**
     * hz:1fe59a0f:D2: con nada propio sin subir, la mesa que dice el SERVIDOR manda. Si rechazó un «Mover mesa» encolado (destino
     * ocupado, o un lugar de barra), la sesión se había ido a la mesa destino y el título seguía diciéndola aunque la cuenta siguiera
     * en la de origen. El nombre y el área son los que la sesión tenía antes de mover; de una mesa que no pasó por aquí, del plano,
     * porque en una cuenta de barra `tableName` es el nombre de la cuenta (Codex r1 #2).
     * No corrige si la sesión ya cambió de mesa mientras se leía (un «Mover mesa» en línea) ni con un «Mover mesa» en camino, cuya
     * fila pudo entrar a la cola después de revisarla (Codex r1 #1): la siguiente lectura lo hace.
     */
    private suspend fun seguirLaMesaDelServidor(vId: String, leida: TableSession.Active, detail: OrderDetail) {
        val mesa = detail.tableId ?: return
        if (_isMoving.value) return
        if (mesa == leida.tableId) {
            if (mesaSinNombre == mesa) nombrarDelPlano(vId, leida.orderId, mesa)
            return
        }
        // La mesa se corrige ya, sin esperar el plano: con la sesión en la mesa equivocada, «Pagar» liberaría ésa (Codex r2 #1).
        val conocida = mesasConocidas[mesa]
        val numero = conocida?.first ?: detail.tableName?.removePrefix("Mesa ")?.takeIf { it.isNotBlank() }
        if (!tableSession.cambiarDeMesa(leida.orderId, leida.tableId, mesa, numero, conocida?.second)) return
        if (conocida == null) {
            mesaSinNombre = mesa
            if (nombrarDelPlano(vId, leida.orderId, mesa)) return
            // Mientras se pedía el plano el mesero pudo mover la cuenta: no se anuncia la mesa que dejó (Codex r3 #1).
            if (tableSession.current()?.let { it.orderId == leida.orderId && it.tableId == mesa } != true) return
        }
        _notice.value = "La cuenta está en ${numero?.let(::etiquetaDeMesa) ?: "otra mesa"}"
    }

    /** Nombre y área de una mesa que esta pantalla no conocía, del plano. Si falla, lo vuelve a pedir la siguiente lectura. */
    private suspend fun nombrarDelPlano(vId: String, orderId: String, mesa: String): Boolean {
        val delPlano = repository.getTables(vId).getOrNull()?.firstOrNull { it.id == mesa } ?: return false
        if (!tableSession.cambiarDeMesa(orderId, mesa, mesa, delPlano.number, delPlano.areaName)) return false
        mesasConocidas[mesa] = delPlano.number to delPlano.areaName
        mesaSinNombre = null
        _notice.value = "La cuenta está en ${etiquetaDeMesa(delPlano.number)}"
        return true
    }

    /** Una lectura de la cuenta, ya en el [carril]. La sesión es la de ahora, no la de cuando se pidió. */
    private suspend fun leerYPintar() {
        val session = tableSession.current() ?: return
        if (session.isProvisional) {
            _check.value = null
            _efectivoPorConfirmar.value = java.math.BigDecimal.ZERO
            recalcularSaldoSinRed()
            return
        }
        val vId = venueId ?: return
        _isLoadingCheck.value = true
        // Nueva carga en vuelo — cualquier fallo VIEJO ya no aplica.
        _checkLoadFailed.value = false
        try {
            // hz:14c40593:D5: con algo separado de ella en la cola, la cuenta que lee el SERVIDOR todavía trae lo que ya se fue.
            if (repository.esperaSuSeparacion(vId, session.orderId)) {
                pintarElSaldoDeLaCola(vId, session)
                programarRelecturaDeLaMesa()
                return
            }
            _saldoSinRed.value = null
            // D86 (Codex r5 #2, r6 #2): «Por sincronizar» se va sólo si esta terminal no tenía nada sin subir de esta cuenta
            // ANTES de leer (así la lectura ya trae todo lo propio) ni lo tiene después. Si no, se conserva y se relee sola.
            val colaAntes = ultimaDeLaCola(vId)
            val pendienteAntes = pendienteDeLaMesa(vId, session)
            // Se dice ya, aunque la lectura tarde o falle; se deja de decir cuando ya subió y una lectura lo trae.
            val totalPorCambiar = hayCambioDelTotal(vId, session)
            if (totalPorCambiar) _totalPorCambiar.value = true
            // Lo que ya salió de la cola ANTES de leer viene en esta lectura.
            val subieron = rondasQueYaSubieron(vId, session)
            // hz:80ad6cb1:D2: el sello de esta lectura, justo antes de pedirla (ver [SaldoDeMesaSinRed.efectivoPorConfirmar]).
            val sello = saldoDeMesaSinRed.sello()
            val cambiosAntes = cambiosDeAqui
            val leida = repository.getOrder(vId, session.orderId)
            // Antes de enseñar la cuenta y su «Pagar»: lo capturado cuando la mesa todavía no tenía internet (hz:403fe421:D6, Codex r5 #3).
            pasarLoGuardadoASuCuenta(vId)
            val porConfirmar = leida.getOrNull()?.let { efectivoPorConfirmarDeLaMesa(vId, session, sello, it) }
            // hz:80ad6cb1:D2 (Codex b-r6 #3, c-r3 #3): con la cola ilegible no se sabe qué efectivo propio le falta a la lectura nueva: cuenta
            // como lectura fallida. Si ya se veía una cuenta, se queda (no se esconde un abono que ya se veía); en la primera entrada sale
            // «No se pudo cargar la cuenta» con «Reintentar», nunca un «Pagar» que no resta ese efectivo.
            val leidaUtil = if (leida.isSuccess && porConfirmar == null) {
                Result.failure(IllegalStateException("No se pudo leer el efectivo de la cola"))
            } else {
                leida
            }
            // D16: si mientras se leía la sesión pasó a otra cuenta («Abrir cuenta aparte», que no espera turno), esta lectura ya no es
            // de la que se ve: pintarla ponía la cuenta y la versión de la vieja sobre la nueva. Sin suspender entre esto y pintar.
            if (tableSession.current()?.orderId != session.orderId) return
            leidaUtil.fold(
                onSuccess = { detail ->
                    selloDeLaPintada = sello
                    _efectivoPorConfirmar.value = porConfirmar ?: java.math.BigDecimal.ZERO
                    pendingCart.yaVienen(session.orderId, detail.rondasQueTrae)
                    decidirPorSuCliente(session.orderId, detail)
                    _check.value = detail
                    if (cambiosAntes == cambiosDeAqui) _porActualizar.value = false
                    _totalPorCambiar.value = totalPorCambiar
                    _checkLoadFailed.value = false
                    tableSession.updateVersion(detail.version)
                    tableSession.renombrar(session.orderId, detail.customerName)
                    revisarCuentaAparte(vId, session)
                    // D1 (Codex D88-D90 r7): algo propio que nació Y subió mientras esta lectura viajaba no está en ella y no lo ve
                    // ninguna de las dos revisiones. Si la cola recibió algo nuevo, la lectura pinta pero no da lo propio por
                    // incluido: «Por sincronizar» se queda y se relee sola.
                    // La que va en camino también está en la cola, por si se cae la red: no es una mandada sin conexión (hz:9a3fa1e1:D4).
                    _rondaSinSubir.value = hayRondaSinSubir(vId, session, detail) && !pendingCart.vaEnCamino(session.orderId)
                    val pendiente = pendienteAntes ?: pendienteDeLaMesa(vId, session)
                        ?: if (ultimaDeLaCola(vId) != colaAntes) com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA else null
                    habiaPendienteSinSubir = pendiente != null
                    // Por cuenta y por ronda: en las lecturas de arriba la pantalla pudo pasar a otra cuenta (Codex r6 #6 y #7).
                    pendingCart.yaSubieron(session.orderId, subieron)
                    if (pendiente == null) {
                        relecturaDeLaMesa?.cancel()
                        relecturasDeLaMesa = 0
                    } else {
                        programarRelecturaDeLaMesa()
                    }
                    if (pendiente == null) seguirLaMesaDelServidor(vId, session, detail)
                },
                onFailure = { e ->
                    // 🔴 Sin red NO es un error — es el estado normal de un
                    // apagón. Avisar aquí hacía que el mesero viera "no se
                    // pudo cargar la cuenta" cada vez que entraba a una mesa
                    // con la cuenta perfectamente bien.
                    if (!esFallaDeRedEnMesas(e)) {
                        _error.value = "No se pudo actualizar la cuenta"
                    }
                    // Ver KDoc de [checkLoadFailed]: SOLO si esta es la
                    // primera carga (todavía no hay cheque visible) — un
                    // refresh fallido sobre una cuenta YA cargada la deja
                    // intacta, nunca la reemplaza por la pantalla de "no se
                    // pudo cargar".
                    val vista = _check.value
                    if (vista == null) {
                        _checkLoadFailed.value = true
                    } else {
                        // hz:80ad6cb1:D2 (paso C): sin lectura nueva, el renglón se vuelve a sacar contra la cuenta que se ve (el efectivo
                        // que subió, el que rechazaron). En el carril nadie más la pinta mientras tanto. Con la cola ilegible, se queda.
                        efectivoPorConfirmarDeLaMesa(vId, session, selloDeLaPintada, vista)
                            ?.takeIf { tableSession.current()?.orderId == session.orderId && _check.value === vista }
                            ?.let { _efectivoPorConfirmar.value = it }
                    }
                    // D16 (Codex r1 #1): el ACK ya está en la cola aunque la cuenta no se pudo leer: el aviso sale igual.
                    revisarCuentaAparte(vId, session)
                    // D86 (Codex r6 #3, r7 H4): con algo propio sin subir, una lectura fallida no detiene la relectura.
                    if (queuedLines.value.isNotEmpty() || recienEnviadas.value.isNotEmpty() || habiaPendienteSinSubir) programarRelecturaDeLaMesa()
                },
            )
            revisarSiSeSepara(vId, session)
        } finally {
            _isLoadingCheck.value = false
        }
    }

    /** D86 (Codex r6 #3): «Actualizar» de «Por sincronizar»: vuelve a leer y rearma las relecturas automáticas. */
    fun actualizarCuenta() {
        relecturasDeLaMesa = 0
        loadCheck()
    }

    /** D1: la secuencia más alta de la cola (`-1` si no se pudo leer: dos fallos se ven iguales y no bloquean de más). */
    private suspend fun ultimaDeLaCola(venueId: String): Long = try {
        syncOutbox.ultimaSecuencia(venueId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableOrder] No se pudo leer la secuencia de la cola")
        -1L
    }

    private suspend fun efectivoPorConfirmarDeLaMesa(
        venueId: String,
        session: TableSession.Active,
        desde: Long,
        detalle: OrderDetail,
    ): java.math.BigDecimal? = efectivoPorConfirmarDeLaCuenta(venueId, session.orderId, listOfNotNull(session.localOrderId), desde, detalle)

    private suspend fun efectivoPorConfirmarDeLaCuenta(
        venueId: String,
        orderId: String,
        otrosIds: List<String>,
        desde: Long,
        detalle: OrderDetail,
    ): java.math.BigDecimal? = try {
        saldoDeMesaSinRed.efectivoPorConfirmar(venueId, orderId, otrosIds, desde, detalle)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableOrder] No se pudo revisar el efectivo por confirmar")
        null
    }

    private suspend fun pendienteDeLaMesa(venueId: String, session: TableSession.Active): String? = try {
        // hz:80ad6cb1:D2 (Codex c-plan-b #1): con las cuentas de las que nació ésta, según la cuenta que se ve.
        saldoDeMesaSinRed.pendienteDeSubir(
            venueId, session.orderId, listOfNotNull(session.localOrderId), saldoDeMesaSinRed.origenesDelServidor(_check.value?.tarjeta),
            session.tableId, _check.value?.clientCreatedAt,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableOrder] No se pudo revisar la cola de esta cuenta")
        com.jaac.avoqado_tpv.features.tables.data.SALDO_NO_RECUPERADO
    }

    private suspend fun hayRondaSinSubir(venueId: String, session: TableSession.Active, detail: OrderDetail): Boolean = try {
        saldoDeMesaSinRed.rondaSinSubir(
            venueId, session.orderId, listOfNotNull(session.localOrderId), session.tableId, detail.clientCreatedAt, detail.rondasQueTrae,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableOrder] No se pudo revisar si falta subir una ronda")
        false
    }

    private suspend fun hayCambioDelTotal(venueId: String, session: TableSession.Active): Boolean = try {
        saldoDeMesaSinRed.totalPorCambiar(venueId, session.orderId, listOfNotNull(session.localOrderId))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableOrder] No se pudo revisar si falta subir un cambio del total")
        false
    }

    private suspend fun rondasQueYaSubieron(venueId: String, session: TableSession.Active): Set<String> {
        val alaVista = pendingCart.idsPorSincronizar(session.orderId).ifEmpty { return emptySet() }
        return try {
            val enLaCola = saldoDeMesaSinRed.estadosEnLaCola(venueId, session.orderId, listOfNotNull(session.localOrderId))
            val rechazadas = alaVista.filterTo(mutableSetOf()) { enLaCola[it] == SyncIntentEntity.STATUS_REJECTED }
            if (rechazadas.isNotEmpty()) {
                pendingCart.yaSubieron(session.orderId, rechazadas)
                _error.value = RONDA_EN_ACCIONES_RECHAZADAS
            }
            alaVista - enLaCola.keys
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet() // sin poder leer la cola, se quedan «Por sincronizar»
        }
    }

    private fun programarRelecturaDeLaMesa() {
        if (relecturaDeLaMesa?.isActive == true || relecturasDeLaMesa >= MAX_RELECTURAS) return
        relecturasDeLaMesa++
        relecturaDeLaMesa = viewModelScope.launch {
            kotlinx.coroutines.delay(RELECTURA_MS)
            relecturaDeLaMesa = null
            loadCheck()
        }
    }

    /**
     * "Enviar ronda" — manda TODO el carrito en un solo `ADD_ITEMS` atómico.
     * Ver KDoc de la clase para el ruteo provisional-aware.
     */
    fun sendRound() {
        val session = tableSession.current()
        if (session == null) {
            _error.value = "No hay mesa activa"
            return
        }
        if (blockedByOwnership()) return
        _check.value?.porQueSeCerro()?.let {
            _error.value = it
            return
        }
        if (pendingCart.enCamino.value.isNotEmpty() || _abriendoCuentaAparte.value || esperaSaberDeQuienEs.value) return // D16 (Codex r4): no mientras se abre la cuenta aparte
        if (pendingCart.lines.value.isEmpty()) {
            _error.value = "Agrega productos para enviar"
            return
        }
        val vId = venueId
        if (vId == null) {
            _error.value = "No hay sucursal configurada en esta terminal"
            return
        }
        envioDeRondas.enviar(vId, session)
    }

    /**
     * «Enviar ronda» del menú. La cuenta puede estar naciendo en ese momento (se entró directo al menú: hz:9a3fa1e1:D4) o traer otra ronda en
     * camino, y ahí [sendRound] no manda nada ni lo dice: se espera a que pueda y se manda.
     */
    fun enviarDesdeElMenu() {
        if (_porMandar.value) return
        _porMandar.value = true
        // La pantalla todavía está entrando: un «no» del SERVIDOR en esos ms mandaba la ronda a «Acciones rechazadas» (N86, 23-dic).
        envioDeRondas.cuentaALaVista = cuentaALaVista
        viewModelScope.launch {
            try {
                combine(esperaSaberDeQuienEs, pendingCart.enCamino, _abriendoCuentaAparte) { deQuienEs, enCamino, cuentaAparte ->
                    !deQuienEs && enCamino.isEmpty() && !cuentaAparte
                }.first { it }
                if (pendingCart.lines.value.isNotEmpty()) sendRound()
            } finally {
                _porMandar.value = false
            }
        }
    }

    /** «−», «+» y «Quitar» de «Por enviar» (0 = quitar). Lo que ya va en camino no está en el borrador: no se toca. */
    fun cambiarCantidad(lineId: String, cantidad: Int) {
        if (blockedByOwnership() || esperaSaberDeQuienEs.value) return
        pendingCart.updateQuantity(lineId, cantidad)
    }

    /** «Quitar» y «Volver a poner» del descuento automático de un renglón de «Por enviar» (hz:2eb4740a:D13): sin permiso ni PIN, como la cantidad. */
    fun quitarAutomatico(lineId: String, quitar: Boolean) {
        if (blockedByOwnership() || esperaSaberDeQuienEs.value) return
        pendingCart.quitarAutomatico(lineId, quitar)
    }

    /** Lo que se le dice al mesero si sigue viendo la cuenta de la ronda que acaba de terminar. */
    private fun alTerminarUnaRonda(termino: EnvioDeRondas.Termino) {
        val session = tableSession.current()?.takeIf { it.orderId == termino.cuenta } ?: return
        when (val desenlace = termino.desenlace) {
            EnvioDeRondas.Desenlace.Enviada -> {
                _notice.value = "Ronda enviada a cocina"
                loadCheck()
            }
            EnvioDeRondas.Desenlace.Encolada -> {
                // La cola pudo confirmarla antes de que se viera aquí (hz:ad478f92:D1).
                if (session.isProvisional) recalcularSaldoSinRed() else programarRelecturaDeLaMesa()
                val esperaLaSeparacion = _saldoSinRed.value?.separada == true && _isOnline.value && servidorContesta.value
                _notice.value = if (esperaLaSeparacion) {
                    "Ronda guardada: sale en cuanto suba la separación."
                } else {
                    "Sin conexión — ronda guardada; se sincronizará sola"
                }
            }
            is EnvioDeRondas.Desenlace.Devuelta -> {
                val e = desenlace.error
                if (e is BackendHttpException && e.statusCode == 409) {
                    // Otro dispositivo cambió la cuenta: los productos siguen en «Por enviar» y se reintenta tras verla actualizada.
                    _notice.value = "La cuenta cambió en otro aparato y ya se actualizó. Revísala y envía otra vez."
                    loadCheck()
                } else {
                    _error.value = (e as? BackendHttpException)?.let { describirMotivo(SyncIntentTypes.ADD_ITEMS, it.message) }
                        ?: (e as? RondaNoGuardadaException)?.message ?: "No se pudo enviar la ronda"
                    if (e is BackendHttpException) loadCheck() // la cuenta que se ve ya no es la de ahora: otro aparato la pudo cerrar
                }
            }
            EnvioDeRondas.Desenlace.Rechazada ->
                _error.value = RONDA_EN_ACCIONES_RECHAZADAS
        }
    }

    /**
     * hz:403fe421:D6 (Codex r2 #3): la apertura de una mesa sin red se pudo confirmar por un camino que no avisa a la pantalla (un
     * cobro, «Editar detalles»): lo capturado ahí pasa a su cuenta real. Casi siempre no hay nada guardado y no lee nada.
     */
    private suspend fun pasarLoGuardadoASuCuenta(venueId: String) = pendingCart.guardadasSinRed().forEach { id ->
        try {
            saldoDeMesaSinRed.aperturaConfirmada(venueId, id)?.let { pendingCart.promote(id, it.orderId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [TableOrder] No se pudo leer la apertura de %s", id)
        }
    }

    companion object {
        private const val MOTIVO_PIN_CORTESIA = "Para dar esta cortesía"
        private const val RONDA_EN_ACCIONES_RECHAZADAS =
            "La ronda no entró a la cuenta. Revísala en «Acciones rechazadas», en el plano de mesas."

        /**
         * Ver KDoc de [_sendTakingLong]. No-privado a propósito — el test
         * (`TableOrderViewModelTest`) lo referencia para no hardcodear el
         * umbral dos veces y desincronizarse en silencio si cambia.
         */
        const val SEND_ROUND_REASSURANCE_DELAY_MS = 4_000L

        /** Lo que un aviso de precio espera a que la cuenta en pantalla estrene su id real. */
        private const val ESPERA_DEL_ID_REAL_MS = 10_000L

        /** D16: «Abrir cuenta aparte» no pudo leer esa cuenta del SERVIDOR (sin red, o ya no existe). */
        const val NO_SE_ABRIO_LA_CUENTA_APARTE = "No se pudo abrir la cuenta aparte: vuelve a intentarlo o búscala en el plano de mesas."

        /** D16 (Codex r3): esta terminal todavía tiene algo sin subir (o un cobro por revisar) de la cuenta cobrada. */
        const val ESPERA_A_QUE_SE_SUBA_PARA_ABRIR =
            "Esta cuenta todavía tiene algo sin sincronizar o por revisar: abre la cuenta aparte cuando se resuelva."

    }

    /** Como [consumeError]: sólo el que se mostró, nunca uno más nuevo. */
    fun consumeNotice(mostrado: String) {
        _notice.compareAndSet(mostrado, null)
    }

    /**
     * Vacía el aviso que la pantalla acaba de mostrar, sólo si sigue siendo ése y no terminó otra cortesía mientras se
     * mostraba. Vaciar a ciegas se llevaba un aviso más nuevo sin mostrarlo: otro texto que llegó al final, o la 2.ª
     * cortesía negada con el mismo texto justo cuando vencía el 1.er aviso (D4, Codex r3).
     */
    fun consumeError(mostrado: String, cortesias: Int) {
        if (_compTerminadas.value == cortesias) _error.compareAndSet(mostrado, null)
    }

    /** Tira lo que no se mandó: la pantalla pregunta antes si hay [productosSinEnviar]. */
    fun exitToFloor() {
        // La ronda en camino no se toca: la termina [EnvioDeRondas].
        if (!esDeOtroMesero()) pendingCart.clear()
        tableSession.clear()
    }

    /**
     * Lo capturado en la mesa de otro no se tira. Con mesas por mesero, mientras la cuenta no carga no se sabe de quién es (el plano
     * pudo quedarse atrás): salir no pregunta ni borra, y lo capturado sigue ahí al volver a entrar (Codex r3 #2, r4 #2, r5 #2).
     * hz:9a3fa1e1:D4: si al entrar no había nada, lo que hay es de quien está aquí: se manda, y al salir se pregunta.
     */
    fun esDeOtroMesero(): Boolean {
        val sesion = tableSession.current()
        if (sesion?.sinBorradorAlEntrar == true) return false
        return readOnly.value || (
            _check.value == null && sesion?.isProvisional == false && repository.ownership.value.run { enforced && !canManageAll }
            )
    }

    // ══════════════════════════════════════════════════════════════════
    // Fase 1 (2026-08-03) — SPLIT_ORDER · COMP_ORDER · MOVE_ORDER
    // Las 3 acciones de esta pantalla que la auditoría de completitud
    // encontró sin UI (APPLY_DISCOUNT vive en TableCheckoutViewModel —
    // afecta el TOTAL de la cuenta, su lugar natural es "Cobrar").
    // ══════════════════════════════════════════════════════════════════

    private val _isComping = MutableStateFlow(false)
    val isComping: StateFlow<Boolean> = _isComping.asStateFlow()

    /**
     * Sube cada vez que termina una cortesía (aplicada, negada, cancelada o con error). La hoja se cierra con esto y no con
     * la bajada de [isComping]: con el PIN de gerente apagado y ya guardado, la cortesía termina dentro del mismo toque,
     * true→false pasa antes de que Compose mire, y la hoja se quedaba abierta tapando el aviso (D4, N86, 10-nov).
     */
    private val _compTerminadas = MutableStateFlow(0)
    val compTerminadas: StateFlow<Int> = _compTerminadas.asStateFlow()

    private val _availableTargetTables = MutableStateFlow<List<DiningTable>>(emptyList())
    val availableTargetTables: StateFlow<List<DiningTable>> = _availableTargetTables.asStateFlow()

    private val _isLoadingTargetTables = MutableStateFlow(false)
    val isLoadingTargetTables: StateFlow<Boolean> = _isLoadingTargetTables.asStateFlow()

    /**
     * 🔴 Misma clase de bug que [checkLoadFailed] (Mesa M1, `7df5819`), aquí en
     * el picker de "Mover mesa": [loadAvailableTargetTables] fallando (sin red,
     * timeout, 500) dejaba la lista en `emptyList()` SIN ninguna señal —
     * [MoveTableSheet][com.jaac.avoqado_tpv.features.tables.presentation.MoveTableSheet]
     * no tenía forma de distinguir "no hay mesas libres" de "no se pudo
     * verificar", así que un mesero sin señal veía "no hay mesas libres" y
     * concluía que el salón estaba lleno — un hecho plausible pero falso.
     *
     * A propósito NO se sirve una lista vieja aquí (a diferencia de
     * [activeStaffStale] más abajo): "mesa libre" es ocupación en tiempo real
     * — otro mesero pudo haber sentado ahí hace un minuto. Confirmar el
     * movimiento contra un dato caducado es el mismo riesgo de colisión que
     * documenta `offline-first-y-hub-lan.md` §3 para el hub LAN. Por eso
     * [loadAvailableTargetTables] BORRA la lista en cada fallo en vez de dejar
     * la del intento anterior — sin esto, reabrir el sheet una segunda vez sin
     * red mostraría mesas "libres" tal como estaban en el último éxito, no
     * como están ahora.
     */
    private val _targetTablesUnavailable = MutableStateFlow(false)
    val targetTablesUnavailable: StateFlow<Boolean> = _targetTablesUnavailable.asStateFlow()

    /** Bloqueo compartido de todo lo que cambia la cuenta: es de otro mesero. */
    private fun blockedByOwnership(): Boolean {
        if (!readOnly.value) return false
        _error.value = "Cuenta de ${lockOwnerName.value ?: "otro mesero"}: aquí no la puedes cambiar."
        return true
    }

    private suspend fun revisarSiSeSepara(venueId: String, session: TableSession.Active) {
        val revisada = separarCuenta.revisar(venueId, session, _check.value, selloDeLaPintada)
        if (tableSession.current()?.orderId != session.orderId) return
        _separable.value = revisada
        _separar.update { it?.alDia(revisada?.cuenta) }
    }

    /** «Separar cuenta» de ⋮: se mira la cola otra vez y se abre la hoja, o se dice por qué no. */
    fun abrirSeparar() {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        viewModelScope.launch {
            revisarSiSeSepara(vId, session)
            val revisada = _separable.value ?: return@launch
            if (revisada.motivo != null) {
                _error.value = revisada.motivo
            } else {
                _separar.value = HojaDeSeparar(revisada.cuenta, sinRed = !_isOnline.value || !servidorContesta.value)
            }
        }
    }

    fun cerrarSeparar() = _separar.update { hoja -> hoja?.takeIf { it.separando } }

    /** «Separar y cobrar»: [elegidos] se van a una cuenta nueva y se abre su «Cobrar» ([cuentaNueva]). */
    fun separar(elegidos: Set<String>) {
        val session = tableSession.current() ?: return
        val vId = venueId ?: return
        if (_separar.value?.separando != false) return
        val epoca = tableSession.epoch
        _separar.update { it?.copy(separando = true, fallo = null) }
        viewModelScope.launch {
            when (val desenlace = separarCuenta.separar(vId, session, epoca, _check.value, selloDeLaPintada, elegidos)) {
                SepararCuenta.Desenlace.Abierta -> {
                    _separar.value = null
                    _cuentaNueva.value = true
                }
                is SepararCuenta.Desenlace.NoSePudo -> {
                    _separar.update { it?.copy(separando = false, fallo = desenlace.motivo) }
                    loadCheck() // la cuenta pudo cambiar: la hoja enseña la de ahora
                }
                is SepararCuenta.Desenlace.SoloAvisa -> {
                    _separar.value = null
                    _error.value = desenlace.aviso
                    releerLoCambiado()
                }
            }
        }
    }

    /**
     * "Cortesía de toda la cuenta" — offline-capable (intent `COMP_ORDER`).
     * Ver KDoc de [TablesRepository.compOrder] para la asimetría con
     * [compItems].
     */
    fun compWholeOrder(reason: String) {
        compOrderInternal(itemIds = emptySet(), reason = reason)
    }

    /**
     * "Cortesía de artículo(s) puntual(es)" — SIEMPRE online (regla dura de
     * `offline-first-y-hub-lan.md` §5). Ver KDoc de [TablesRepository.compOrder].
     */
    fun compItems(itemIds: Set<String>, reason: String) {
        if (itemIds.isEmpty()) {
            _error.value = "Selecciona al menos un producto para dar de cortesía"
            return
        }
        compOrderInternal(itemIds = itemIds, reason = reason)
    }

    private fun compOrderInternal(itemIds: Set<String>, reason: String) {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        if (reason.isBlank()) {
            _error.value = "Selecciona una razón para la cortesía"
            return
        }
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        val staffId = secureStorage.getStaffId()
        if (staffId == null) {
            _error.value = "No se pudo identificar al mesero en esta terminal"
            return
        }
        if (_isComping.value) return

        _isComping.value = true
        viewModelScope.launch {
            try {
                val resultado = conGerente(
                    permiso = "orders:comp",
                    sinConfirmar = TablesRepository.NoConfirmadaException(),
                    alNegar = { _error.value = it },
                    // hz:14c40593:D17: antes del PIN, o el gerente lo teclearía en balde.
                    pedir = { forzar ->
                        separarCuenta.cobroPorSubir(vId, session, _check.value)?.let { Autorizacion.Negada(it) }
                            ?: autorizacionDeGerente.paraCortesia(vId, MOTIVO_PIN_CORTESIA, forzar)
                    },
                    accion = { token -> repository.compOrder(vId, session.orderId, itemIds.toList(), reason, staffId, token) },
                ) ?: return@launch
                resultado.fold(
                    onSuccess = { outcome ->
                        _notice.value = if (outcome.queued) {
                            "Sin conexión — cortesía guardada; se sincronizará sola"
                        } else {
                            "Cortesía aplicada"
                        }
                        if (!outcome.queued) releerLoCambiado()
                    },
                    onFailure = { e ->
                        if (e is CancellationException) throw e
                        _error.value = when (e) {
                            is TablesRepository.ItemCompRequiresConnectionException -> e.message
                            is TablesRepository.NoConfirmadaException -> e.message
                            is PermisoRequeridoException -> e.message
                            is BackendHttpException -> e.message
                            else -> "No se pudo aplicar la cortesía"
                        }
                        if (e is TablesRepository.NoConfirmadaException) loadCheck()
                    },
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _error.value = "No se pudo aplicar la cortesía"
            } finally {
                _isComping.value = false
                _compTerminadas.update { it + 1 }
            }
        }
    }

    /**
     * Carga las mesas LIBRES del venue (excluyendo la actual) para el picker
     * de [com.jaac.avoqado_tpv.features.tables.presentation.MoveTableSheet].
     * Lectura pura — mismo criterio que [TablesViewModel.loadTables], sin
     * offline-first de plano completo (esta pantalla no mantiene un caché del
     * plano; un fallo simplemente deja la lista vacía con un error visible).
     */
    fun loadAvailableTargetTables() {
        val vId = venueId ?: return
        val currentTableId = tableSession.current()?.tableId
        viewModelScope.launch {
            _isLoadingTargetTables.value = true
            _targetTablesUnavailable.value = false
            // hz:ad478f92:D3: con lo que esta terminal tiene sin subir, igual que el plano: no ofrece la mesa de donde salió una cuenta
            // que el SERVIDOR no ha confirmado, ni la que se abrió sin red. La cola se lee también ANTES de pedir las mesas (Codex B r1 H4).
            val antes = saldoDeMesaSinRed.fotoDeLaCola(vId)
            val tables = repository.getTables(vId).getOrElse { e ->
                if (e is CancellationException) throw e
                null
            }?.let { delServidor -> antes?.let { saldoDeMesaSinRed.conLaCola(vId, delServidor, it) } }
            _isLoadingTargetTables.value = false
            if (tables != null) {
                tables.forEach { mesasConocidas[it.id] = it.number to it.areaName }
                _availableTargetTables.value = tables.filter { it.isAvailable && !it.isTabSlot && it.id != currentTableId }
            } else {
                // Ver KDoc de [targetTablesUnavailable]: nunca se deja una lista vieja en pantalla — "libre" caduca rápido. Tampoco
                // si la cola no se pudo leer: no se sabe qué abrió esta terminal sin red (Codex B r2 #5).
                _availableTargetTables.value = emptyList()
                _targetTablesUnavailable.value = true
                _error.value = "No se pudo cargar la lista de mesas"
            }
        }
    }

    /**
     * "Mover mesa" — SIEMPRE vía intent (ver KDoc de [TablesRepository.moveOrder]).
     * Al confirmar, la sesión activa se actualiza a la mesa DESTINO — el
     * mesero se queda en esta pantalla (misma cuenta, mesa nueva en el título)
     * en vez de navegar de regreso al plano, igual que Toast/Square.
     */
    fun moveOrder(target: DiningTable) {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        if (_isMoving.value) return

        _isMoving.value = true
        viewModelScope.launch {
            repository.moveOrder(vId, session.orderId, session.isProvisional, target.id).fold(
                onSuccess = { outcome ->
                    _isMoving.value = false
                    // Sobre la sesión VIGENTE, no sobre la copia de antes de esperar: si el ack de OPEN_TABLE la promovió
                    // mientras tanto, la copia la regresaba al id local (y el carrito, ya del id real, se vaciaba). Si ya
                    // no es esta mesa (se salió), no se resucita.
                    tableSession.current()?.takeIf { it.tableId == session.tableId }?.let { actual ->
                        tableSession.start(
                            actual.copy(
                                tableId = target.id,
                                tableNumber = target.number,
                                areaName = target.areaName,
                                // Sólo avanza (Codex r3): un acuse leído tarde de la cola no regresa una versión más nueva.
                                version = maxOf(outcome.version ?: actual.version, actual.version),
                            ),
                        )
                    }
                    _notice.value = if (outcome.queued) {
                        "Sin conexión — movimiento a ${etiquetaDeMesa(target.number)} guardado; se sincronizará solo"
                    } else {
                        "Cuenta movida a ${etiquetaDeMesa(target.number)}"
                    }
                },
                onFailure = { e ->
                    _isMoving.value = false
                    if (e is CancellationException) throw e
                    _error.value = (e as? TablesRepository.MoveOrderRejectedException)?.message ?: "No se pudo mover la cuenta"
                },
            )
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // Fase 2 (2026-08-03) — MERGE_ORDERS · CANCEL_ORDER · ASSIGN_ORDER
    // ══════════════════════════════════════════════════════════════════

    private val _isMerging = MutableStateFlow(false)
    val isMerging: StateFlow<Boolean> = _isMerging.asStateFlow()

    private val _mergeCandidates = MutableStateFlow<List<CuentaParaJuntar>>(emptyList())
    val mergeCandidates: StateFlow<List<CuentaParaJuntar>> = _mergeCandidates.asStateFlow()

    private val _isLoadingMergeCandidates = MutableStateFlow(false)
    val isLoadingMergeCandidates: StateFlow<Boolean> = _isLoadingMergeCandidates.asStateFlow()

    /**
     * Como [targetTablesUnavailable], para «Juntar cuentas». Aquí una lista vieja es peor: un renglón viejo puede ser una cuenta que ya se
     * cobró hace un minuto. Por eso [loadMergeCandidates] también borra la lista en cada fallo.
     */
    private val _mergeCandidatesUnavailable = MutableStateFlow(false)
    val mergeCandidatesUnavailable: StateFlow<Boolean> = _mergeCandidatesUnavailable.asStateFlow()

    private val _isCancelling = MutableStateFlow(false)
    val isCancelling: StateFlow<Boolean> = _isCancelling.asStateFlow()

    /**
     * Señal de "la cuenta ya se canceló, sal al plano" — [cancelOrder] la
     * enciende DESPUÉS de limpiar [tableSession]/[pendingCart]. `TableOrderScreen`
     * ya tiene su propio guard `activeSession == null -> onNavigateBack()`
     * (ver su KDoc), pero ese guard depende de recomposición sobre
     * `tableSession.active` — esta señal es explícita para que el test de
     * ViewModel pueda verificar el efecto sin depender de Compose.
     */
    private val _cancelled = MutableStateFlow(false)
    val cancelled: StateFlow<Boolean> = _cancelled.asStateFlow()

    /**
     * hz:1fe59a0f:D1: el aviso de la cancelación, aparte de [notice]: la pantalla sale al plano antes del Snackbar y lo dice con un
     * Toast. Aparte para que el `consumeNotice()` de un Snackbar anterior no lo borre (Codex r1 #4).
     */
    var avisoAlSalir: String? = null
        private set

    private val _isAssigning = MutableStateFlow(false)
    val isAssigning: StateFlow<Boolean> = _isAssigning.asStateFlow()

    private val _activeStaff = MutableStateFlow<List<ActiveStaffMember>>(emptyList())
    val activeStaff: StateFlow<List<ActiveStaffMember>> = _activeStaff.asStateFlow()

    private val _isLoadingActiveStaff = MutableStateFlow(false)
    val isLoadingActiveStaff: StateFlow<Boolean> = _isLoadingActiveStaff.asStateFlow()

    /**
     * A diferencia de [targetTablesUnavailable]/[mergeCandidatesUnavailable],
     * "Reasignar mesero" SÍ sirve la última lista conocida cuando un refresh
     * falla — el riesgo es mucho más bajo: reasignar a alguien que ya salió de
     * turno es corregible después (nadie perdió dinero), y `ASSIGN_ORDER` ya
     * es offline-capable en el server (KDoc de [assignOrder]). Bloquear al
     * mesero aquí solo por un blip de red sería más dañino que dejarlo elegir
     * de una lista con unos minutos de vida — mismo espíritu que el fix de
     * `PrintConfigRepository` (`offline-first-y-hub-lan.md` §4): "fail-safe"
     * NO puede significar "no muestres nada".
     *
     * `true` SOLO cuando ya había una lista de una carga anterior en esta
     * sesión y el refresh falló — [MergeOrdersSheet] la pinta con un aviso de
     * "puede no estar actualizada", nunca oculta las filas.
     */
    private val _activeStaffStale = MutableStateFlow(false)
    val activeStaffStale: StateFlow<Boolean> = _activeStaffStale.asStateFlow()

    /**
     * `true` cuando NUNCA hubo una carga exitosa en esta sesión (primer
     * intento sin red) — sin caché que servir, el picker debe decir
     * "no se pudo cargar", nunca "no hay personal en turno".
     */
    private val _activeStaffUnavailable = MutableStateFlow(false)
    val activeStaffUnavailable: StateFlow<Boolean> = _activeStaffUnavailable.asStateFlow()

    /** Las cuentas que ofrece [MergeOrdersSheet]: todas las abiertas menos ésta. Lectura pura sin caché, como [loadAvailableTargetTables]. */
    fun loadMergeCandidates() {
        val vId = venueId ?: return
        viewModelScope.launch {
            _isLoadingMergeCandidates.value = true
            _mergeCandidatesUnavailable.value = false
            repository.getTables(vId).fold(
                onSuccess = { tables ->
                    _mergeCandidates.value = cuentasParaJuntar(tables, laDeAqui = tableSession.current()?.orderId, pendingCart::tieneSinEnviar)
                        .map { it.copy(conCobro = separarCuenta.conCobroPorSubir(vId, listOf(it.cuenta.id))) }
                    _isLoadingMergeCandidates.value = false
                },
                onFailure = { e ->
                    _isLoadingMergeCandidates.value = false
                    if (e is CancellationException) throw e
                    // Ver KDoc de [mergeCandidatesUnavailable]: nunca se deja
                    // una lista vieja en pantalla — podría apuntar a una
                    // cuenta que ya se cobró.
                    _mergeCandidates.value = emptyList()
                    _mergeCandidatesUnavailable.value = true
                    _error.value = "No se pudo cargar la lista de mesas"
                },
            )
        }
    }

    /**
     * ¿Cancelar o fusionar va detrás de lo que esta terminal no ha subido? Primero intenta subirlo. Por la ruta directa le ganaba a la
     * ronda o al abono y los dejaba fuera (hz:403fe421:D6, Codex r7 #6). Qué cuenta: [SaldoDeMesaSinRed.faltaSubirAlgo]. Con todo arriba,
     * que es lo normal, va directo.
     */
    private suspend fun vaDetrasDeLaCola(venueId: String, vararg cuentas: String): Boolean {
        suspend fun falta() = try {
            saldoDeMesaSinRed.faltaSubirAlgo(venueId, cuentas.asList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [TableOrder] No se pudo leer la cola antes de cambiar la cuenta")
            true
        }
        if (!falta()) return false
        withTimeoutOrNull(SyncOutbox.ESPERA_DE_LA_COLA_MS) { tableSyncCoordinator.replay(venueId) }
        return falta()
    }

    /** Cerrar una cuenta con su ronda en camino dejaba como «no entró» una que sí llegó (hz:403fe421:D6, Codex r6 #5). */
    private fun rondaEnCamino(orderId: String): Boolean = pendingCart.vaEnCamino(orderId).also {
        if (it) _error.value = "Espera a que termine de enviarse la ronda e intenta otra vez"
    }

    /** «Juntar cuentas»: la cuenta de ESTA pantalla absorbe la de [origen]. Sólo con la cuenta cargada (ver [TablesRepository.mergeOrders]). */
    fun mergeOrders(origen: CuentaParaJuntar) {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        val sourceOrderId = origen.cuenta.id
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        if (_isMerging.value || rondaEnCamino(session.orderId) || rondaEnCamino(sourceOrderId)) return

        _isMerging.value = true
        viewModelScope.launch {
            // hz:14c40593:D5: la lista pudo estar abierta un rato, y de ese cobro el SERVIDOR todavía no sabe: las juntaría.
            if (separarCuenta.cobroPorSubir(vId, session, _check.value) != null || separarCuenta.conCobroPorSubir(vId, listOf(sourceOrderId))) {
                _isMerging.value = false
                _error.value = JUNTAR_CON_COBRO
                return@launch
            }
            var detras = vaDetrasDeLaCola(vId, session.orderId, sourceOrderId)
            // El mesero no puede juntar por su cuenta: un gerente lo autoriza con su PIN, como la cortesía (hz:9a3fa1e1:D4). Antes sólo le
            // salía «Permission 'orders:merge' required».
            val resultado = conGerente(
                permiso = PERMISO_DE_JUNTAR,
                sinConfirmar = TablesRepository.NoConfirmadaException(TablesRepository.JUNTAR_SIN_CONFIRMAR),
                alNegar = { _error.value = it },
                pedir = { forzar -> autorizacionDeGerente.paraPermiso(vId, PERMISO_DE_JUNTAR, PERMISO_DE_JUNTAR, MOTIVO_PIN_JUNTAR, forzar = forzar) },
                accion = { token ->
                    // Con PIN no se guarda para después. Mientras llegaba el gerente casi siempre ya subió lo que faltaba: se vuelve a ver, o
                    // tecleaba su PIN en balde (auditoría r3 #1).
                    if (detras && token != null) detras = vaDetrasDeLaCola(vId, session.orderId, sourceOrderId)
                    repository.mergeOrders(vId, session.orderId, sourceOrderId, detrasDeLaCola = detras, overrideToken = token)
                },
            ) ?: run { _isMerging.value = false; return@launch }
            resultado.fold(
                onSuccess = { outcome ->
                    _isMerging.value = false
                    _notice.value = if (detras) {
                        "Guardado: las cuentas se juntan en cuanto suba lo que falta"
                    } else if (outcome.queued) {
                        "Sin conexión — guardado; las cuentas se juntan solas al volver"
                    } else {
                        "La cuenta de ${etiquetaDeMesa(origen.mesa.number)} se juntó con ésta"
                    }
                    if (!outcome.queued) releerLoCambiado()
                },
                onFailure = { e ->
                    _isMerging.value = false
                    if (e is CancellationException) throw e
                    _error.value = e.message.takeIf {
                        e is BackendHttpException || e is PermisoRequeridoException || e is TablesRepository.NoConfirmadaException
                    } ?: "No se pudieron juntar las cuentas"
                    if (e is TablesRepository.NoConfirmadaException) loadCheck()
                },
            )
        }
    }

    /**
     * "Cancelar cuenta" — destructivo, confirmado por
     * [com.jaac.avoqado_tpv.features.tables.presentation.CancelOrderSheet]
     * ANTES de llegar aquí (esta función ya asume que el mesero confirmó).
     * Ver KDoc de [TablesRepository.cancelOrder] para el rechazo permanente
     * si la cuenta ya está pagada y la liberación de mesa del server.
     *
     * Funciona con la sesión provisional también (una mesa recién abierta
     * offline se puede cancelar sin haber sincronizado nunca) — mismo
     * criterio que [moveOrder].
     *
     * El rechazo puede llegar por DOS caminos desde el fix online-primero
     * (2026-08-07, ver KDoc del repositorio): [BackendHttpException] si la
     * ruta online rechazó directo (mismo patrón que [mergeOrders]), o
     * [TablesRepository.CancelOrderRejectedException] si vino de un ack
     * `REJECTED` reproducido offline (sesión provisional, o sin red en el
     * momento del intento).
     */
    fun cancelOrder(reason: String?) {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        if (_isCancelling.value || rondaEnCamino(session.orderId)) return

        _isCancelling.value = true
        viewModelScope.launch {
            // hz:14c40593:D17: con un cobro en camino el SERVIDOR la rechaza al volver, ya sin nadie enfrente. Uno por revisar sí pasa: es la
            // salida de una cuenta cuyo cobro nunca entró.
            separarCuenta.cobroPorSubir(vId, session, _check.value)?.takeIf { it != CAMBIO_CON_COBRO_POR_REVISAR }?.let { conCobro ->
                _isCancelling.value = false
                _error.value = conCobro
                return@launch
            }
            val detras = !session.isProvisional && vaDetrasDeLaCola(vId, session.orderId)
            repository.cancelOrder(vId, session.orderId, session.isProvisional, reason, detrasDeLaCola = detras).fold(
                onSuccess = { outcome ->
                    _isCancelling.value = false
                    avisoAlSalir = if (detras) {
                        "Cancelación guardada: se hará en cuanto suba lo que falta"
                    } else if (outcome.queued) {
                        "Sin conexión — cancelación guardada; se sincronizará sola"
                    } else {
                        "Cuenta cancelada"
                    }
                    // La mesa ya se liberó (o se re-apuntó) del lado del server —
                    // limpiar la sesión local es lo que dispara la salida al
                    // plano (ver KDoc de [cancelled]).
                    pendingCart.clear()
                    tableSession.clear()
                    _cancelled.value = true
                },
                onFailure = { e ->
                    _isCancelling.value = false
                    if (e is CancellationException) throw e
                    _error.value = (e as? TablesRepository.CancelOrderRejectedException)?.message
                        ?: (e as? BackendHttpException)?.message
                        ?: "No se pudo cancelar la cuenta"
                },
            )
        }
    }

    /**
     * Carga el personal EN TURNO ahora mismo para el picker de
     * [com.jaac.avoqado_tpv.features.tables.presentation.AssignWaiterSheet].
     * Ver concern de permisos en KDoc de [TablesRepository.getActiveStaff]:
     * un WAITER puede fallar aquí con 403 aunque SÍ tenga permiso para
     * ejecutar la reasignación misma.
     */
    fun loadActiveStaff() {
        val vId = venueId ?: return
        viewModelScope.launch {
            _isLoadingActiveStaff.value = true
            _activeStaffStale.value = false
            _activeStaffUnavailable.value = false
            repository.getActiveStaff(vId).fold(
                onSuccess = { staff ->
                    _activeStaff.value = staff
                    _isLoadingActiveStaff.value = false
                },
                onFailure = { e ->
                    _isLoadingActiveStaff.value = false
                    if (e is CancellationException) throw e
                    // Ver KDoc de [activeStaffStale]/[activeStaffUnavailable]:
                    // con caché de una carga previa, se sigue sirviendo
                    // marcada como posiblemente vieja; sin caché, es
                    // "no disponible", nunca "no hay personal".
                    if (_activeStaff.value.isNotEmpty()) {
                        _activeStaffStale.value = true
                    } else {
                        _activeStaffUnavailable.value = true
                        _error.value = "No se pudo cargar el personal en turno"
                    }
                },
            )
        }
    }

    /**
     * "Reasignar mesero" — SIEMPRE vía intent (ver KDoc de
     * [TablesRepository.assignOrder]). [staff] siempre viene de una fila
     * tocada en [AssignWaiterSheet][com.jaac.avoqado_tpv.features.tables.presentation.AssignWaiterSheet],
     * nunca tecleado a mano — la atribución de propina/comisión de la
     * plataforma cuelga de este valor.
     */
    fun assignOrder(staff: ActiveStaffMember) {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        if (_isAssigning.value) return

        _isAssigning.value = true
        viewModelScope.launch {
            repository.assignOrder(vId, session.orderId, session.isProvisional, staff.staffId).fold(
                onSuccess = { outcome ->
                    _isAssigning.value = false
                    _notice.value = if (outcome.queued) {
                        "Sin conexión — guardado; la cuenta pasa a ${staff.name} al volver"
                    } else {
                        "Ahora la atiende ${staff.name}"
                    }
                    // Refresca `check.servedBy` — si la propiedad de mesa está
                    // encendida, quien reasignó puede quedar en solo-lectura
                    // de inmediato (mismo criterio que compOrder/applyDiscount).
                    if (!outcome.queued) loadCheck()
                },
                onFailure = { e ->
                    _isAssigning.value = false
                    if (e is CancellationException) throw e
                    _error.value = (e as? TablesRepository.AssignOrderRejectedException)?.message ?: "No se pudo cambiar de mesero"
                },
            )
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // Fase 3 (2026-08-03) — SPLIT_BY_SEAT · UPDATE_DETAILS. Los últimos 2
    // intents que vivían aquí (APPLY_SERVICE_CHARGE quedó en
    // TableCheckoutViewModel — afecta el total, ver su KDoc).
    // ══════════════════════════════════════════════════════════════════

    private val _isSplittingBySeat = MutableStateFlow(false)
    val isSplittingBySeat: StateFlow<Boolean> = _isSplittingBySeat.asStateFlow()

    private val _isUpdatingDetails = MutableStateFlow(false)
    val isUpdatingDetails: StateFlow<Boolean> = _isUpdatingDetails.asStateFlow()

    /**
     * "Dividir por puesto" — todo-o-nada garantizado por el server (ver KDoc de
     * [TablesRepository.splitOrderBySeat]). Sin selección de artículos —
     * [com.jaac.avoqado_tpv.features.tables.presentation.SplitBySeatDialog] solo
     * pide confirmación, el server decide los grupos por `seat`.
     */
    fun splitOrderBySeat() {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        if (session.isProvisional) {
            _error.value = "La mesa aún no se sincroniza"
            return
        }
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        if (_isSplittingBySeat.value) return

        _isSplittingBySeat.value = true
        viewModelScope.launch {
            separarCuenta.revisar(vId, session, _check.value, selloDeLaPintada)?.motivo?.let { motivo ->
                _isSplittingBySeat.value = false
                _error.value = motivo
                return@launch
            }
            repository.splitOrderBySeat(vId, session.orderId).fold(
                onSuccess = { outcome ->
                    _isSplittingBySeat.value = false
                    _notice.value = if (outcome.queued) {
                        "Sin conexión — separación guardada; se sincronizará sola"
                    } else {
                        "Cuenta separada por asiento" + (outcome.createdCount?.let { " — $it ${if (it == 1) "cuenta nueva" else "cuentas nuevas"}" } ?: "")
                    }
                    if (!outcome.queued) releerLoCambiado()
                },
                onFailure = { e ->
                    _isSplittingBySeat.value = false
                    if (e is CancellationException) throw e
                    _error.value = (e as? BackendHttpException)?.message ?: "No se pudo separar por asiento"
                },
            )
        }
    }

    /**
     * "Editar detalles" (comensales, nombre en el cheque) — SIEMPRE vía intent
     * (ver KDoc de [TablesRepository.updateOrderDetails]). Funciona con sesión
     * provisional también, mismo criterio que [moveOrder]/[cancelOrder].
     */
    fun updateOrderDetails(name: String?, covers: Int?) {
        if (blockedByOwnership()) return
        val session = tableSession.current() ?: run { _error.value = "No hay mesa activa"; return }
        val vId = venueId ?: run { _error.value = "No hay sucursal configurada en esta terminal"; return }
        if (_isUpdatingDetails.value) return

        _isUpdatingDetails.value = true
        viewModelScope.launch {
            // hz:14c40593:D17: con otras personas el SERVIDOR pone o quita solo el cargo por servicio; el nombre no toca el dinero.
            covers?.let { separarCuenta.cobroPorSubir(vId, session, _check.value) }?.let { conCobro ->
                _isUpdatingDetails.value = false
                _error.value = conCobro
                return@launch
            }
            repository.updateOrderDetails(vId, session.orderId, session.isProvisional, name, covers).fold(
                onSuccess = { outcome ->
                    _isUpdatingDetails.value = false
                    // Lo que se ve ya dice lo nuevo, aunque no haya internet para volver a leer la cuenta.
                    name?.let { tableSession.renombrar(session.orderId, it) }
                    covers?.let { tableSession.cambiarPersonas(session.orderId, it) }
                    _check.update { c ->
                        c?.takeIf { it.id == session.orderId }?.let {
                            it.copy(customerName = if (name == null) it.customerName else name.ifBlank { null }, covers = covers ?: it.covers)
                        } ?: c
                    }
                    _notice.value = if (outcome.queued) {
                        "Sin conexión — cambios guardados; se sincronizarán solos"
                    } else {
                        "Cambios guardados"
                    }
                    if (!outcome.queued) loadCheck()
                },
                onFailure = { e ->
                    _isUpdatingDetails.value = false
                    if (e is CancellationException) throw e
                    _error.value = (e as? TablesRepository.UpdateDetailsRejectedException)?.message ?: "No se pudieron actualizar los detalles"
                },
            )
        }
    }
}

internal const val JUNTAR_CON_COBRO = "Una de estas cuentas ya tiene un pago: ya no se pueden juntar."

/** D16: la ronda de esta terminal que cayó en una cuenta aparte de la mesa, ya con su texto para la mesera. */
data class AvisoDeCuentaAparte(val orderId: String, val texto: String)

/**
 * D16: el texto del aviso: lo que pasó cuando llegó la ronda (lo dice el ACK y ya no cambia), no el estado de ahora de la cuenta
 * aparte. [monto] es el total de esa cuenta en el ACK (un reintento no lo trae). hz:cf2c4372:D3: no dice el porqué (el SERVIDOR también
 * la manda ahí si otra caja juntó o separó la cuenta, no sólo si la cobró) ni la mesa: la de esta pantalla no es la de la cuenta aparte.
 */
internal fun textoDeCuentaAparte(monto: java.math.BigDecimal?): String {
    val importe = monto?.let { " por ${pesos(it)}" }.orEmpty()
    return "Tu ronda no se perdió: quedó en otra cuenta$importe."
}

/** Una ronda ya enviada. */
data class KitchenRound(val sentAt: String?, val items: List<OrderDetailItem>)

/**
 * Agrupa `check.items` por ronda (`sentToKitchenAt`, compartido por casi todas las
 * filas de un mismo "Enviar" — ver KDoc de [OrderDetailItem.sentToKitchenAt]),
 * más reciente primero. Un `null` es lo recién guardado, que el SERVIDOR todavía no marca: va por la hora en que se pidió (PAX, 23-dic:
 * salía 1–3 s hasta abajo, como si fuera la más vieja). Sin pantalla de cocina no lo marca nunca, y tres rondas mandadas desde aquí salían
 * juntas y sin hora. Van por la llave con que salieron: tres rondas mandadas sin red suben en el mismo minuto. Lo que no la trae, por minuto.
 */
fun OrderDetail.roundsSentToKitchen(): List<KitchenRound> = items
    .groupBy { it.ronda ?: it.horaDeSuRonda()?.take("2026-12-23T09:20".length) }
    .map { (_, lines) -> KitchenRound(lines.mapNotNull { it.horaDeSuRonda() }.maxOrNull(), lines) }
    .sortedByDescending { it.sentAt.orEmpty() }

private fun OrderDetailItem.horaDeSuRonda(): String? = sentToKitchenAt ?: createdAt

/** ¿El fallo es de la red (sin conexión, servidor caído o saturado) y no un rechazo del SERVIDOR? Lo usan la cuenta y el cobro de Mesas. */
internal fun esFallaDeRedEnMesas(e: Throwable): Boolean = when (e) {
    is IOException -> true
    is BackendHttpException -> e.statusCode in setOf(502, 503, 504, 408, 429)
    else -> false
}
