package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_CAMBIO
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Un rechazo, ya traducido a algo que un mesero puede leer y accionar — nunca
 * el `errorCode`/stack trace crudo del server (ver KDoc de
 * [resolutionHintFor]).
 */
data class QuarantineItem(
    val id: String,
    val type: String,
    val label: String,
    val resolutionHint: String,
    val message: String?,
    val createdAt: Long,
    /** De qué mesa era, con los productos si es una ronda y el importe si es efectivo. */
    val descripcion: String? = null,
)

data class QuarantineUiState(
    val isLoading: Boolean = false,
    val items: List<QuarantineItem> = emptyList(),
    /**
     * Gate de rol para [QuarantineViewModel.dismiss] — espejo de
     * `avoqado-android`'s `QuarantineViewModel.canResolve` (`roleManager.canIssueRefund`,
     * `payments:refund`, MANAGER+). Descartar un rechazo puede ser dinero
     * (ej. `PAY_CASH` rechazado: el efectivo sigue en caja) — un WAITER no
     * debe poder hacerlo desaparecer sin supervisión. Arranca en `false`
     * (fail-closed) hasta que [PermissionsRepository.hasPermission] resuelve.
     */
    val canResolve: Boolean = false,
)

/**
 * Cuarentena visible (Plan C, Task 9) — la mitad de la regla de oro offline
 * que faltaba: un `REJECTED` (rechazo de NEGOCIO permanente) tiene que ser
 * VISIBLE para un humano, nunca solo un contador que nadie mira. Puerto
 * deliberado de `avoqado-android/sync/presentation/QuarantineViewModel.kt`
 * (`describeType`/`resolutionHint`), recortado a lo que Mesas tiene hoy:
 * solo [SyncOutbox] — sin cola de pagos ni de reservas (no existen en este
 * módulo). El gate de rol de [dismiss] (paridad Android, auditoría
 * 2026-08-06 — Hallazgo #3 de `paridad-android-tpv.md`) usa
 * [PermissionsRepository.hasPermission] con `payments:refund` en vez de un
 * `RoleManager` propio: la TPV no tiene ese objeto, pero SÍ tiene el mismo
 * permiso mirroreado por nombre exacto contra el backend
 * (`checkPermission('payments:refund')`) — mismo patrón que
 * `PaymentsViewModel.canProcessRefund` y `MenuViewModel.canApplyDiscount`.
 *
 * 🔴 NO confundir `REJECTED` con `RETRY` — ver
 * `avoqado-server/.claude/rules/offline-first-y-hub-lan.md` §2.2. Esta
 * pantalla SOLO lee [SyncOutbox.rejectedIntents], que en Room es
 * `status = 'REJECTED'` (ver
 * [com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao.rejectedForVenue]).
 * Un intent en `RETRY` (hoy solo `VERSION_CONFLICT`) NUNCA aparece aquí — se
 * queda `PENDING` y el próximo replay lo reintenta solo; convertirlo en
 * `REJECTED` lo perdería para siempre (fue un P1 real). Un tipo que el
 * server no reconoce SÍ cae en `REJECTED` con `errorCode = UNKNOWN_INTENT_TYPE`
 * (`sync.mobile.service.ts`) — también termina visible aquí, nunca perdido
 * en silencio.
 */
@HiltViewModel
class QuarantineViewModel @Inject constructor(
    private val outbox: SyncOutbox,
    private val deviceInfoManager: DeviceInfoManager,
    private val permissionsRepository: PermissionsRepository,
    private val secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
) : ViewModel() {

    /** La hora que se le enseña al mesero es la del negocio, no la del aparato. */
    val zonaDelNegocio: java.time.ZoneId get() = com.jaac.avoqado_tpv.core.util.VenueTimeZone.get(secureStorage)

    private val _state = MutableStateFlow(QuarantineUiState())
    val state: StateFlow<QuarantineUiState> = _state.asStateFlow()

    private var venueId: String? = null

    init {
        refreshCanResolve()
    }

    /**
     * `payments:refund` (MANAGER+) — mismo permiso que gatea reembolsos
     * (`PaymentsViewModel.canProcessRefund`). Se resuelve una vez al crear el
     * ViewModel, no en cada [load]: [PermissionsRepository.hasPermission] ya
     * cachea 5 min, y recalcularlo en cada recarga (p.ej. tras cada [dismiss])
     * no cambiaría el resultado salvo que cambie el rol de sesión — no aplica
     * aquí.
     */
    private fun refreshCanResolve() {
        viewModelScope.launch {
            val canResolve = permissionsRepository.hasPermission("payments:refund")
            _state.update { it.copy(canResolve = canResolve) }
        }
    }

    /**
     * Carga explícita por venue. El id se guarda internamente para que
     * [dismiss] no lo vuelva a necesitar como parámetro. Usa `copy` (no
     * reconstruye [QuarantineUiState] desde cero) para no pisar
     * [QuarantineUiState.canResolve] ya resuelto por [refreshCanResolve].
     */
    fun load(venueId: String) {
        this.venueId = venueId
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val rejected = outbox.rejectedIntents(venueId)
            _state.update {
                it.copy(
                    isLoading = false,
                    items = rejected.map { intent -> intent.toUiItem() },
                )
            }
        }
    }

    /**
     * Conveniencia para [QuarantineSheet]: resuelve el venue de esta
     * terminal por su cuenta, para que la pantalla no lo tenga que conocer
     * (mismo criterio que `TablesViewModel`/`TableCheckoutViewModel` con
     * `deviceInfoManager.getVenueId()`).
     */
    fun load() {
        deviceInfoManager.getVenueId()?.let { load(it) }
    }

    /**
     * El gerente (o superior) ya resolvió el rechazo a mano (recobró el
     * efectivo, repitió la acción…) y lo descarta. No-op seguro si
     * [QuarantineUiState.canResolve] es `false` — WAITER/CASHIER ven la lista
     * pero no pueden descartar (paridad Android, `canResolve = roleManager.canIssueRefund`).
     * Recarga después de descartar — la lista siempre refleja lo que Room
     * tiene, nunca un borrado optimista que se pueda desincronizar si
     * [SyncOutbox.dismissRejected] no encuentra la fila (p.ej. otro
     * dispositivo ya la descartó).
     */
    fun dismiss(id: String) {
        val vId = venueId ?: return
        if (!_state.value.canResolve) return
        viewModelScope.launch {
            outbox.dismissRejected(vId, id)
            load(vId)
        }
    }

    private fun SyncOutbox.RejectedIntent.toUiItem() = QuarantineItem(
        id = id,
        type = type,
        label = labelFor(type),
        resolutionHint = resolutionHintFor(errorCode, type),
        message = describirMotivo(type, message),
        createdAt = createdAt,
        descripcion = descripcion,
    )
}

/**
 * Texto humano por tipo de intent — un mesero no puede accionar sobre el
 * string crudo `"ADD_ITEMS"`. Mismas 14 etiquetas que
 * `avoqado-android`'s `describeType` donde el tipo existe en ambos clientes.
 * Un tipo NO reconocido (server más nuevo que esta build) nunca se esconde
 * detrás de un texto genérico — se muestra tal cual entre paréntesis para
 * que sea reportable.
 */
fun labelFor(type: String): String = when (type) {
    SyncIntentTypes.OPEN_TABLE -> "Abrir mesa"
    SyncIntentTypes.ADD_ITEMS -> "Enviar ronda"
    SyncIntentTypes.PAY_CASH -> "Cobro en efectivo"
    SyncIntentTypes.APPLY_DISCOUNT -> "Aplicar descuento"
    SyncIntentTypes.APPLY_SERVICE_CHARGE -> "Cargo por servicio"
    SyncIntentTypes.COMP_ORDER -> "Cortesía de cuenta"
    SyncIntentTypes.UPDATE_DETAILS -> "Nombre y personas"
    SyncIntentTypes.CANCEL_ORDER -> "Cancelar cuenta"
    SyncIntentTypes.MOVE_ORDER -> "Mover a otra mesa"
    SyncIntentTypes.ASSIGN_ORDER -> "Cambiar mesero"
    SyncIntentTypes.CLEAR_TABLE -> "Liberar mesa"
    SyncIntentTypes.SPLIT_ORDER -> "Separar cuenta"
    SyncIntentTypes.SPLIT_BY_SEAT -> "Separar por asiento"
    SyncIntentTypes.MERGE_ORDERS -> "Juntar cuentas"
    else -> "Acción sin reconocer ($type)"
}

/**
 * Guía de resolución en español ACCIONABLE — nunca el `errorCode` crudo ni
 * un stack trace (la app ya repite ese error en otro lado con el
 * procesador de pagos; esta pantalla no debe sumarse a esa lista). Espejo de
 * `avoqado-android`'s `resolutionHint`, acotado a los `errorCode` que el
 * reducer realmente emite como `REJECTED`
 * (`avoqado-server/src/services/mobile/sync.mobile.service.ts`, confirmado
 * 2026-08-03): `ACTOR_MISMATCH`, `FEATURE_LOCKED`, `INVALID_PAYLOAD`,
 * `ITEMS_NOT_RESOLVED`, `ORDER_NOT_FOUND`, `OUTCOME_UNKNOWN`,
 * `PERMISSION_DENIED`, `STALE_DEVICE_SEQUENCE`, `TABLE_OWNED_BY_OTHER`,
 * `UNKNOWN_INTENT_TYPE`. `VERSION_CONFLICT`/`INTENT_IN_PROGRESS` NUNCA
 * llegan aquí — son `RETRY`, no `REJECTED` (ver KDoc de la clase).
 */
private const val RONDA_RECHAZADA = "Estos productos no entraron a la cuenta. Si el cliente los sigue esperando, vuelve a capturarlos en su mesa."

/** hz:14c40593:D5: la cuenta nueva no nació; lo suyo que va detrás en la cola le cae a la original. */
private const val NO_SE_SEPARO = "Lo que agregaste y cobraste se quedó en la cuenta original."

/** Prefijo con que el SERVIDOR rechaza un «Liberar mesa» con saldo (`table.tpv.service.ts`); ANDROID lo traduce igual. */
private const val RECHAZO_MESA_CON_SALDO = "Cannot clear table with unpaid order"

/**
 * D2 (hz:2a215c44:D2): el texto con que el SERVIDOR rechaza desde la cola un descuento que no es de toda la cuenta
 * (`SOLO_DESCUENTOS_DE_ORDEN`, `order.mobile.service.ts`), DESPUÉS de ver que la cuenta no lo trae: el toque no llegó, o llegó y
 * alguien lo quitó antes del reenvío (Codex r10 #1). Por eso el motivo sólo dice lo que se sabe: no estaba en la cuenta
 * cuando la terminal intentó sincronizarlo, que puede ser un rato después de volver la conexión (Codex r11 #2).
 */
private const val RECHAZO_POR_AMBITO = "Solo descuentos de orden aplican a la cuenta completa"

/**
 * D49: el motivo del SERVIDOR, legible. El «Liberar mesa» rechazado por saldo llega en inglés y sin código propio (`BUSINESS_RULE`):
 * se traduce por tipo y texto, como `describeMessage` de ANDROID. Lo demás pasa igual.
 */
fun describirMotivo(type: String, message: String?): String? {
    if (type == SyncIntentTypes.ADD_ITEMS) return when {
        message == "Cannot add items to a paid order" -> CUENTA_YA_COBRADA
        message?.startsWith("Products not found") == true -> "Un producto de esta ronda ya no está en el menú."
        else -> message
    }
    if (type == SyncIntentTypes.APPLY_DISCOUNT && message == RECHAZO_POR_AMBITO) {
        return "El descuento no estaba en la cuenta cuando la terminal intentó sincronizarlo. Revisa la cuenta antes de darlo otra vez."
    }
    if (type == SyncIntentTypes.MERGE_ORDERS && message?.startsWith("La cuenta cambió después de separar") == true) return DESHACER_CAMBIO
    // hz:ece191fe:D1: «PAY_CASH: el turno o la terminal…» trae delante la clave de la acción.
    if (message?.startsWith("$type: ") == true) return message.removePrefix("$type: ").replaceFirstChar(Char::uppercase)
    if (type != SyncIntentTypes.CLEAR_TABLE || message?.startsWith(RECHAZO_MESA_CON_SALDO) != true) return message
    val cuenta = message.removePrefix(RECHAZO_MESA_CON_SALDO).trim()
    return "La mesa sigue ocupada: la cuenta ${if (cuenta.isEmpty()) "" else "$cuenta "}todavía debe."
}

fun resolutionHintFor(errorCode: String?, type: String): String = when (errorCode) {
    "TABLE_OWNED_BY_OTHER" -> "Otro mesero ya tenía esta mesa abierta. Revisa con él antes de repetir la acción."
    // D6: la terminal ya reintenta sola con un número nuevo; si llega aquí, otra instalación con el mismo serial sigue adelante.
    "STALE_DEVICE_SEQUENCE" -> "El servidor no aceptó la numeración de esta terminal (¿se reinstaló la app?). No se aplicó: revisa la cuenta antes de repetir."
    "ACTOR_MISMATCH" -> "La cuenta cambió de dueño antes de sincronizar. Revisa quién la atiende ahora."
    "PERMISSION_DENIED" -> "Tu usuario no tiene permiso para esta acción — pide a un gerente que la haga."
    "ORDER_NOT_FOUND" ->
        // hz:403fe421:D6: el cliente sigue esperando esos productos; «no requiere ninguna acción» los dejaba sin pedir.
        if (type == SyncIntentTypes.ADD_ITEMS) RONDA_RECHAZADA
        else "La cuenta ya no existe (probablemente ya se cerró). No requiere ninguna acción."
    "ITEMS_NOT_RESOLVED" -> if (type == SyncIntentTypes.SPLIT_ORDER) NO_SE_SEPARO else "No se encontraron todos los productos al separar la cuenta. Revisa las dos cuentas."
    "INVALID_PAYLOAD" -> "Faltó información para completar la acción. Repítela desde la terminal."
    "FEATURE_LOCKED" -> "El plan de esta sucursal no tiene esta función activa. Contacta a administración."
    "OUTCOME_UNKNOWN" -> "El servidor no confirmó si se aplicó. Revisa la cuenta y la caja antes de repetir la acción."
    "UNKNOWN_INTENT_TYPE" -> "Esta versión de la app no reconoce esta acción. Actualiza la terminal."
    else -> if (type == SyncIntentTypes.PAY_CASH) {
        "El cobro no se registró. El efectivo sigue en caja: vuelve a cobrarlo desde la terminal y luego márcalo como resuelto."
    } else if (type == SyncIntentTypes.CLEAR_TABLE) {
        // nab0e38e: el «Liberar mesa» sin red suele llegar antes que el cobro con tarjeta de su cuenta; al registrarse ese cobro,
        // el SERVIDOR libera la mesa solo (`releaseTableIfSettled`).
        // D49: el SERVIDOR no libera la mesa si tiene OTRA cuenta abierta. Sin «cobra lo que falta» (Codex r1 #7): la mesa pudo quedar
        // con la cuenta del siguiente cliente.
        "La cuenta todavía tenía saldo cuando llegó. Si ya se cobró y la mesa no tiene otra cuenta abierta, se libera sola: márcala como resuelta."
    } else if (type == SyncIntentTypes.ADD_ITEMS) {
        RONDA_RECHAZADA
    } else if (type == SyncIntentTypes.SPLIT_ORDER) {
        NO_SE_SEPARO
    } else {
        "El servidor rechazó esta acción. Revísala y repítela a mano si sigue aplicando."
    }
}
