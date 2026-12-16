package com.jaac.avoqado_tpv.features.tables.data

import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.math.BigDecimal
import java.util.UUID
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

    /**
     * hz:403fe421:D6: lo capturado sin enviar de CADA cuenta, por su id; todo se lee y se escribe aquí ([cambiar]). Antes había un
     * carrito activo y copias de los demás, y lo que terminaba tarde (un envío, un acuse) tocaba el equivocado. Sólo en memoria.
     */
    private val borradores = mutableMapOf<String, List<Line>>()

    /** La mesa de cada cuenta que sigue con su id local (abierta sin red), para reconocerla en el plano cuando ya trae el real. */
    private val mesasSinRed = mutableMapOf<String, String>()

    /** La cuenta que se está viendo — ver [ensureOrder]. */
    private var cuenta = SIN_CUENTA

    private val _lines = MutableStateFlow<List<Line>>(emptyList())

    /** Lo capturado sin enviar de la cuenta que se está viendo. */
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    val itemCount: Int get() = _lines.value.sumOf { it.quantity }
    val total: BigDecimal get() = _lines.value.fold(BigDecimal.ZERO) { acc, line -> acc + line.lineTotal }

    @Synchronized
    private fun cambiar(id: String = cuenta, cambio: (List<Line>) -> List<Line>) {
        val quedan = cambio(borradores[id].orEmpty())
        if (quedan.isEmpty()) borradores.remove(id) else borradores[id] = quedan
        _lines.value = borradores[cuenta].orEmpty()
    }

    /**
     * hz:d9cc7052:D2 (Codex r1 #1): ¿hay una ronda sin enviar de ESTA cuenta? Salir al PIN por sesión caducada vacía la pila sin pasar
     * por la limpieza de «Ver cuenta», así que el plano sí puede verse con productos sin enviar.
     */
    @Synchronized
    fun tieneSinEnviar(orderId: String): Boolean = orderId in borradores

    /** hz:403fe421:D6 (Codex r3 #5): ¿en la mesa [tableId] quedó algo sin enviar de una cuenta abierta sin red, aún con su id local? */
    @Synchronized
    fun tieneSinEnviarSinRed(tableId: String): Boolean = mesasSinRed.any { (id, mesa) -> mesa == tableId && id in borradores }

    /**
     * Llamado al entrar a `TableOrderScreen`/`TableMenuScreen` con la cuenta de la sesión activa: de aquí en adelante se ve y se
     * captura lo suyo. Lo de las otras cuentas se queda con cada una; sin esto, items de la mesa 3 podrían aparecer en la de la 7.
     *
     * hz:403fe421:D6 (Codex r1 #5): antes se tiraba. Se llega aquí sin pasar por la pregunta de salir cuando la mesa se quitó de la
     * pila sola: el «Inicio» del recibo de un cobro que mandó el POS, o el PIN por sesión caducada.
     */
    @Synchronized
    fun ensureOrder(orderId: String, mesaSinRed: String? = null) {
        if (mesaSinRed != null) mesasSinRed[orderId] = mesaSinRed
        if (cuenta == orderId) return
        borradores.remove(SIN_CUENTA)
        cuenta = orderId
        _lines.value = borradores[orderId].orEmpty()
    }

    fun ensureOrder(sesion: TableSession.Active) = ensureOrder(sesion.orderId, sesion.tableId.takeIf { sesion.isProvisional })

    /**
     * El ack de OPEN_TABLE cambió el id local de la cuenta por el real: lo capturado sigue siendo de ESA cuenta. Si la real ya se
     * había abierto desde el plano, se juntan y aparece ahí mismo.
     */
    @Synchronized
    fun promote(localOrderId: String, orderId: String) {
        if (localOrderId == orderId) return
        mesasSinRed.remove(localOrderId)
        val suyas = borradores.remove(localOrderId).orEmpty()
        if (cuenta == localOrderId) cuenta = orderId
        cambiar(orderId) { suyas + it }
    }

    /** Las cuentas abiertas sin red, aparte de la que se ve, que siguen con su id local y tienen productos sin enviar. */
    @Synchronized
    fun guardadasSinRed(): Set<String> = mesasSinRed.keys.filterTo(mutableSetOf()) { it != cuenta && it in borradores }

    /** Tap simple en el grid, sin modificadores — agrupa con una línea igual existente (mismo producto, sin modificadores). */
    fun addSimple(productId: String, name: String, unitPrice: BigDecimal) {
        cambiar { lineas ->
            val existing = lineas.firstOrNull { it.productId == productId && it.modifiers.isEmpty() && it.notes == null }
            if (existing != null) {
                lineas.map { if (it.lineId == existing.lineId) it.copy(quantity = it.quantity + 1) else it }
            } else {
                lineas + Line(productId = productId, name = name, unitPrice = unitPrice)
            }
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
        val nueva = Line(
            productId = productId,
            name = name,
            unitPrice = unitPrice,
            quantity = quantity,
            modifiers = modifiers,
            notes = notes,
        )
        cambiar { it + nueva }
    }

    fun updateQuantity(lineId: String, quantity: Int) {
        if (quantity < 1) {
            remove(lineId)
            return
        }
        cambiar { lineas -> lineas.map { if (it.lineId == lineId) it.copy(quantity = quantity) else it } }
    }

    fun remove(lineId: String) {
        cambiar { lineas -> lineas.filterNot { it.lineId == lineId } }
    }

    /** Salir de la mesa o cancelar la cuenta: se tira lo que no se mandó de ESTA cuenta. */
    fun clear() {
        cambiar { emptyList() }
    }

    /**
     * Tras un `sendRound()` exitoso (online u offline-encolado): quita SÓLO lo que viajó, tal como estaba al enviar. Lo que el
     * mesero agregó mientras tanto se queda para la siguiente ronda, incluido el café de más que `addSimple` sumó a la línea
     * en vuelo (por eso se resta la cantidad, no se borra la línea). Ese resto lleva un `lineId` NUEVO: si después también se
     * encola, «Por sincronizar» no puede tener dos renglones con la misma llave (la LazyColumn truena).
     *
     * Las busca por su llave en TODAS las cuentas (hz:403fe421:D6, Codex r3 #4): el envío puede terminar cuando ya se ve otra mesa, o
     * con la cuenta ya en su id real, y lo que viajó no puede volver a salir «Por enviar».
     */
    @Synchronized
    fun removeSent(sent: List<Line>) {
        val enviadas = sent.associate { it.lineId to it.quantity }
        borradores.keys.toList().forEach { id ->
            cambiar(id) { lineas ->
                lineas.mapNotNull { line ->
                    val enviada = enviadas[line.lineId] ?: return@mapNotNull line
                    (line.quantity - enviada).takeIf { it > 0 }?.let { line.copy(lineId = UUID.randomUUID().toString(), quantity = it) }
                }
            }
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

    private companion object {
        /** Todavía no se abre ninguna cuenta. */
        const val SIN_CUENTA = ""
    }
}
