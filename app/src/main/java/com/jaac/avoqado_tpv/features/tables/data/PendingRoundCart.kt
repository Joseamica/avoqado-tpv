package com.jaac.avoqado_tpv.features.tables.data

import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * La ronda que se está armando — SIN enviar todavía (Plan C, Task 7). Singleton
 * compartido por [com.jaac.avoqado_tpv.features.tables.presentation.TableMenuViewModel]
 * (escribe, un tap en el grid agrega una línea) y
 * [com.jaac.avoqado_tpv.features.tables.presentation.TableOrderViewModel] (lee,
 * arma el payload de `sendRound()` y limpia al enviar) — mismo patrón que
 * [TableSession]: un singleton `@Inject` en vez de un ViewModel compartido, para
 * que dos pantallas de Compose Navigation distintas (`TableMenuScreen` empuja
 * sobre `TableOrderScreen` en el back stack, cada una con su PROPIO
 * `hiltViewModel()`) vean el MISMO estado sin acoplar sus ciclos de vida.
 *
 * Dinero en `BigDecimal` pesos — NUNCA `Double` (P1 de hoy, ver
 * `avoqado-server/.claude/rules/critical-warnings.md`).
 */
@Singleton
class PendingRoundCart @Inject constructor() {

    data class Modifier(val id: String, val name: String, val price: BigDecimal = BigDecimal.ZERO)

    data class Line(
        val lineId: String = UUID.randomUUID().toString(),
        val productId: String,
        val name: String,
        val unitPrice: BigDecimal = BigDecimal.ZERO,
        val quantity: Int = 1,
        val modifiers: List<Modifier> = emptyList(),
        val notes: String? = null,
    ) {
        /** Precio por unidad, YA incluidos los modificadores seleccionados. */
        val effectiveUnitPrice: BigDecimal get() = unitPrice + modifiers.sumOf { it.price }
        val lineTotal: BigDecimal get() = effectiveUnitPrice.multiply(BigDecimal(quantity))
    }

    /** La mesa/orden dueña del carrito actual — ver [ensureOrder]. `@Volatile`: [promote] llega desde la cola de sincronización. */
    @Volatile private var ownerOrderId: String? = null

    /** Rondas sin enviar de las OTRAS cuentas, por su id (hz:403fe421:D6): abrir otra mesa las guarda, no las tira. Sólo en memoria. */
    private val deOtrasCuentas = ConcurrentHashMap<String, List<Line>>()

    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    val itemCount: Int get() = _lines.value.sumOf { it.quantity }
    val total: BigDecimal get() = _lines.value.fold(BigDecimal.ZERO) { acc, line -> acc + line.lineTotal }

    /**
     * hz:d9cc7052:D2 (Codex r1 #1): ¿hay una ronda sin enviar de ESTA cuenta? Salir al PIN por sesión caducada vacía la pila sin pasar
     * por la limpieza de «Ver cuenta», así que el plano sí puede verse con productos sin enviar.
     */
    fun tieneSinEnviar(orderId: String): Boolean =
        if (ownerOrderId == orderId) _lines.value.isNotEmpty() else deOtrasCuentas.containsKey(orderId)

    /**
     * Llamado al entrar a `TableOrderScreen`/`TableMenuScreen` con el
     * `orderId`/`localOrderId` de la sesión activa. Si el carrito quedó de
     * OTRA mesa, se guarda con SU cuenta y ésta arranca con lo suyo. Sin esto,
     * items de la mesa 3 podrían aparecer en la cuenta de la mesa 7.
     *
     * hz:403fe421:D6 (Codex r1 #5): antes se tiraba. Se llega aquí sin pasar por la pregunta de salir cuando la mesa se quitó de la
     * pila sola: el «Inicio» del recibo de un cobro que mandó el POS, o el PIN por sesión caducada.
     */
    fun ensureOrder(orderId: String) {
        val anterior = ownerOrderId
        if (anterior == orderId) return
        if (anterior != null && _lines.value.isNotEmpty()) deOtrasCuentas[anterior] = _lines.value
        ownerOrderId = orderId
        _lines.value = deOtrasCuentas.remove(orderId).orEmpty()
    }

    /**
     * El ack de OPEN_TABLE cambió el id local de la cuenta por el real: el carrito sigue siendo de ESA cuenta. Sin esto, la
     * siguiente carga (`ensureOrder(real)`) la tomaba por otra cuenta y tiraba lo que no se había enviado.
     */
    fun promote(localOrderId: String, orderId: String) {
        if (ownerOrderId == localOrderId) ownerOrderId = orderId
        val guardadas = deOtrasCuentas.remove(localOrderId) ?: return
        // La cuenta real pudo abrirse desde el plano antes del ack: lo suyo aparece ahí mismo, no hasta la siguiente visita.
        if (ownerOrderId == orderId) _lines.value = guardadas + _lines.value
        else deOtrasCuentas[orderId] = guardadas + deOtrasCuentas[orderId].orEmpty()
    }

    /** Las cuentas, aparte de la activa, con productos sin enviar. Una mesa abierta sin red sale con su id local hasta [promote]. */
    fun cuentasGuardadas(): Set<String> = deOtrasCuentas.keys.toSet()

    /** Tap simple en el grid, sin modificadores — agrupa con una línea igual existente (mismo producto, sin modificadores). */
    fun addSimple(productId: String, name: String, unitPrice: BigDecimal) {
        val existing = _lines.value.firstOrNull { it.productId == productId && it.modifiers.isEmpty() && it.notes == null }
        _lines.value = if (existing != null) {
            _lines.value.map { if (it.lineId == existing.lineId) it.copy(quantity = it.quantity + 1) else it }
        } else {
            _lines.value + Line(productId = productId, name = name, unitPrice = unitPrice)
        }
    }

    /** Alta desde el sheet de modificadores — siempre su PROPIA línea (nunca se agrupa con otra). */
    fun addWithModifiers(
        productId: String,
        name: String,
        unitPrice: BigDecimal,
        quantity: Int,
        modifiers: List<Modifier>,
        notes: String? = null,
    ) {
        if (quantity < 1) return
        _lines.value = _lines.value + Line(
            productId = productId,
            name = name,
            unitPrice = unitPrice,
            quantity = quantity,
            modifiers = modifiers,
            notes = notes,
        )
    }

    fun updateQuantity(lineId: String, quantity: Int) {
        if (quantity < 1) {
            remove(lineId)
            return
        }
        _lines.value = _lines.value.map { if (it.lineId == lineId) it.copy(quantity = quantity) else it }
    }

    fun remove(lineId: String) {
        _lines.value = _lines.value.filterNot { it.lineId == lineId }
    }

    /** Salir de la mesa o cancelar la cuenta: se tira lo que no se mandó de ESTA cuenta. */
    fun clear() {
        _lines.value = emptyList()
    }

    /**
     * Tras un `sendRound()` exitoso (online u offline-encolado): quita SÓLO lo que viajó, tal como estaba al enviar. Lo que el
     * mesero agregó mientras tanto se queda para la siguiente ronda, incluido el café de más que `addSimple` sumó a la línea
     * en vuelo (por eso se resta la cantidad, no se borra la línea). Ese resto lleva un `lineId` NUEVO: si después también se
     * encola, «Por sincronizar» no puede tener dos renglones con la misma llave (la LazyColumn truena).
     */
    fun removeSent(sent: List<Line>) {
        val enviadas = sent.associate { it.lineId to it.quantity }
        _lines.value = _lines.value.mapNotNull { line ->
            val enviada = enviadas[line.lineId] ?: return@mapNotNull line
            (line.quantity - enviada).takeIf { it > 0 }?.let { line.copy(lineId = UUID.randomUUID().toString(), quantity = it) }
        }
    }

    /** Traduce el carrito al shape que `TablesRepository.addItems` espera para `ADD_ITEMS`. */
    fun toAddItemsRequests(): List<AddOrderItemRequest> = _lines.value.map { line ->
        AddOrderItemRequest(
            productId = line.productId,
            quantity = line.quantity,
            notes = line.notes,
            modifierIds = line.modifiers.map { it.id }.ifEmpty { null },
        )
    }
}
