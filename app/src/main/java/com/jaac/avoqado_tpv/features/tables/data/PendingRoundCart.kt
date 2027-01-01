package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.domain.automaticos.Agregado
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.Decidido
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.domain.automaticos.esElMismoQue
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AutoDiscountRequest
import com.jaac.avoqado_tpv.features.tables.domain.enCentavos
import com.jaac.avoqado_tpv.features.tables.domain.enCentavosLong
import com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.sigueContando
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.math.BigDecimal
import java.math.RoundingMode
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
        /** La hora del menú que mostró este precio y el de sus extras: se congela al tocarlo, con ellos. */
        val catalogAt: String? = null,
        /** El descuento que se puso solo al agregarlo (hz:2eb4740a:D13). Su rebaja no se guarda: sale del precio de ahora. */
        val automatico: AutomaticoDelRenglon? = null,
        /** Se le dio «Quitar»: deja de rebajar hasta «Volver a poner». */
        val automaticoQuitado: Boolean = false,
        /** hz:2eb4740a:D14: la hora del SERVIDOR al agregarlo, lleve o no descuento. */
        val agregadoEn: String? = null,
        /** Los que se le quitaron y ya no trae: no le vuelven solos. */
        val automaticosQuitados: Set<String> = emptySet(),
        val categoryId: String? = null,
        /** Con un cliente de qué grupo se decidió su descuento (`null` = sin grupo, o antes de leer la cuenta). Ver [cambiarDeCliente]. */
        val grupoId: String? = null,
    ) {
        /**
         * Este renglón con el menú [ahora] (hz:nube0000:na9926fa): si algo bajó, el efectivo que se cobre sin red tiene que ser el nuevo; si
         * subió, se queda lo que vio el cliente mientras el SERVIDOR lo vaya a respetar. Con algo conservado sigue la hora de antes, que es
         * la que lo prueba. Un extra que el menú ya no trae se queda como estaba.
         */
        fun alMasBajo(ahora: MenuProduct): Line {
            val cuenta = sigueContando(catalogAt, ahora.catalogAt)
            val extras = ahora.modifierGroups.flatMap { it.modifiers }.associate { it.id to it.price }
            fun precio(visto: BigDecimal, hoy: BigDecimal) = if (cuenta && visto < hoy) visto else hoy
            val nuevos = modifiers.map { extra -> extras[extra.id]?.let { extra.copy(price = precio(extra.price, it)) } ?: extra }
            val alDeHoy = precio(unitPrice, ahora.price).compareTo(ahora.price) == 0 && nuevos.all { extras[it.id]?.compareTo(it.price) == 0 }
            return copy(unitPrice = precio(unitPrice, ahora.price), modifiers = nuevos, catalogAt = if (alDeHoy) ahora.catalogAt else catalogAt)
        }

        /** Los precios de [nueva] (este mismo renglón, ver [alMasBajo]) que no son los que se mostraron. */
        fun cambiosHacia(nueva: Line): List<CambioDePrecio> =
            (listOf(null to (unitPrice to nueva.unitPrice)) + modifiers.zip(nueva.modifiers) { antes, ahora -> antes.id to (antes.price to ahora.price) })
                .filter { (_, precios) -> precios.first.compareTo(precios.second) != 0 }
                .map { (extra, precios) ->
                    CambioDePrecio(productId, name, extra, precios.first.enCentavos().toLong(), precios.second.enCentavos().toLong())
                }

        /** Precio por unidad, YA incluidos los modificadores seleccionados. */
        val effectiveUnitPrice: BigDecimal get() = unitPrice + modifiers.sumOf { it.price }

        /** Antes de su descuento automático. */
        val importeCompleto: BigDecimal get() = effectiveUnitPrice.multiply(BigDecimal(quantity))

        /** Lo que rebaja su descuento automático, esté puesto o quitado; en 0 no se enseña ni viaja. */
        val rebajaDelAutomatico: Long get() = automatico?.rebajaCents(importeCents, quantity) ?: 0

        private val importeCents: Long get() = importeCompleto.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()
        private val rebajaCents: Long get() = if (automaticoQuitado) 0 else rebajaDelAutomatico

        /** Lo que se cobra: el importe menos su descuento automático. */
        val lineTotal: BigDecimal get() = if (rebajaCents == 0L) importeCompleto else BigDecimal.valueOf(importeCents - rebajaCents, 2)

        /** Lo que se le dice de él al SERVIDOR: nada si está quitado o no rebaja ni un centavo. */
        internal val autoDiscount: AutoDiscountRequest?
            get() = automatico?.takeIf { rebajaCents > 0 }?.let { AutoDiscountRequest(it.firma, it.agregadoEn) }

        /** Todos los que se le quitaron, también el que trae: con ellos el SERVIDOR no se los vuelve a poner. */
        internal val quitadas: Set<String> get() = automaticosQuitados + listOfNotNull(automatico?.id?.takeIf { automaticoQuitado })

        /** Con el mismo grupo no se mueve nada, ni regresa el que se quitó a mano. */
        internal fun alCambiarDeCliente(pon: PonAutomaticos, grupoId: String?): Line {
            if (this.grupoId == grupoId) return this
            val queda = pon.alCambiarDeCliente(
                Agregado(productId, categoryId, unitPrice.enCentavosLong(), catalogAt, agregadoEn, importeCents, quantity),
                Decidido(automatico, automaticoQuitado, automaticosQuitados), grupoId,
            )
            return copy(automatico = queda.automatico, automaticoQuitado = queda.quitado, automaticosQuitados = queda.quitadas, grupoId = grupoId)
        }
    }

    /**
     * hz:403fe421:D6: lo capturado sin enviar de CADA cuenta, por su id; todo se lee y se escribe aquí ([cambiar]). Antes había un
     * carrito activo y copias de los demás, y lo que terminaba tarde (un envío, un acuse) tocaba el equivocado. Sólo en memoria.
     */
    private val borradores = mutableMapOf<String, List<Line>>()

    /** Las rondas que ya se mandaron y todavía no se sabe cómo terminaron ([EnvioDeRondas]); a lo más una por cuenta. */
    private val rondasEnCamino = mutableListOf<RondaEnCamino>()

    /** Lo que ya se mandó de cada cuenta y la cola todavía no sube, para que siga a la vista al volver a entrar. */
    private val enLaCola = mutableMapOf<String, List<EnCola>>()

    /**
     * Una ronda en la cola, con su id ahí: cada una se quita sola cuando sube, aunque otra de la misma cuenta siga esperando. Con [yaEntro]
     * el SERVIDOR ya la tiene y sólo falta volver a leer la cuenta.
     */
    private data class EnCola(val intentId: String, val lineas: List<Line>, val yaEntro: Boolean)

    /** Las rondas que ya trae la cuenta que se ve: salen ahí y no otra vez aparte. Ver [yaVienen]. */
    private var enLaCuenta = emptySet<String>()

    /** La mesa de cada cuenta que sigue con su id local (abierta sin red), para reconocerla en el plano cuando ya trae el real. */
    private val mesasSinRed = mutableMapOf<String, String>()

    /** hz:2eb4740a:D14: el grupo del cliente de cada cuenta, según su última lectura completa; la que no está, no tiene o no se ha leído. */
    private val grupos = mutableMapOf<String, String>()

    /** La cuenta que se está viendo — ver [ensureOrder]. */
    private var cuenta = SIN_CUENTA

    private val _lines = MutableStateFlow<List<Line>>(emptyList())

    /** Lo capturado sin enviar de la cuenta que se está viendo. */
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    private val _enCamino = MutableStateFlow<List<Line>>(emptyList())

    /** La ronda en camino de la cuenta que se está viendo: ya no se edita ni se manda otra vez. */
    val enCamino: StateFlow<List<Line>> = _enCamino.asStateFlow()

    private val _porEnviar = MutableStateFlow<List<Line>>(emptyList())

    /** Lo que la cuenta enseña en «Por enviar»: lo que va en camino, si la cuenta no lo trae todavía, y lo capturado. */
    val porEnviar: StateFlow<List<Line>> = _porEnviar.asStateFlow()

    private val _porSincronizar = MutableStateFlow<List<Line>>(emptyList())

    /** Lo mandado sin red de la cuenta que se está viendo, hasta que una lectura de la cuenta ya lo trae. */
    val porSincronizar: StateFlow<List<Line>> = _porSincronizar.asStateFlow()

    private val _recienEnviadas = MutableStateFlow<List<Line>>(emptyList())

    /**
     * hz:9a3fa1e1:D4: lo que el SERVIDOR ya recibió y la cuenta que se está viendo todavía no trae. Antes desaparecía mientras se releía (3 s
     * con red lenta) y, si esa lectura fallaba, no volvía: el mesero creía que no salió y la mandaba otra vez.
     */
    val recienEnviadas: StateFlow<List<Line>> = _recienEnviadas.asStateFlow()

    private val _grupo = MutableStateFlow<String?>(null)

    /** El de la cuenta que se está viendo: con él se decide el descuento de lo que se agregue. */
    val grupo: StateFlow<String?> = _grupo.asStateFlow()

    val itemCount: Int get() = _lines.value.sumOf { it.quantity }
    val total: BigDecimal get() = _lines.value.fold(BigDecimal.ZERO) { acc, line -> acc + line.lineTotal }

    @Synchronized
    private fun cambiar(id: String = cuenta, cambio: (List<Line>) -> List<Line>) {
        val quedan = cambio(borradores[id].orEmpty())
        if (quedan.isEmpty()) borradores.remove(id) else borradores[id] = quedan
        pintar()
    }

    private fun pintar() {
        val suyas = rondasEnCamino.filter { it.cuenta == cuenta }
        _grupo.value = grupos[cuenta]
        _enCamino.value = suyas.flatMap { it.lineas }
        _lines.value = borradores[cuenta].orEmpty()
        _porEnviar.value = suyas.filterNot { it.intentId in enLaCuenta }.flatMap { it.lineas } + _lines.value
        val (entraron, esperan) = enLaCola[cuenta].orEmpty().partition { it.yaEntro }
        _recienEnviadas.value = entraron.flatMap { it.lineas }
        _porSincronizar.value = esperan.flatMap { it.lineas }
    }

    /** ¿Va una ronda de la cuenta [id] en camino? Mientras no termine, esa cuenta no se cancela ni se fusiona. */
    @Synchronized
    fun vaEnCamino(id: String): Boolean = rondasEnCamino.any { it.cuenta == id }

    private fun tieneAlgo(id: String) = id in borradores || rondasEnCamino.any { it.cuenta == id }

    /**
     * hz:d9cc7052:D2 (Codex r1 #1): ¿hay una ronda sin enviar, o en camino, de ESTA cuenta? Salir al PIN por sesión caducada vacía la pila sin pasar
     * por la limpieza de «Ver cuenta», así que el plano sí puede verse con productos sin enviar.
     */
    @Synchronized
    fun tieneSinEnviar(orderId: String): Boolean = tieneAlgo(orderId)

    /** hz:403fe421:D6 (Codex r3 #5): ¿en la mesa [tableId] quedó algo sin enviar de una cuenta abierta sin red, aún con su id local? */
    @Synchronized
    fun tieneSinEnviarSinRed(tableId: String): Boolean = mesasSinRed.any { (id, mesa) -> mesa == tableId && tieneAlgo(id) }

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
        pintar()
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
        rondasEnCamino.filter { it.cuenta == localOrderId }.forEach { it.cuenta = orderId }
        enLaCola.remove(localOrderId)?.let { enLaCola[orderId] = it + enLaCola[orderId].orEmpty() }
        val suyas = borradores.remove(localOrderId).orEmpty()
        if (cuenta == localOrderId) cuenta = orderId
        cambiar(orderId) { suyas + it }
    }

    /** Las cuentas abiertas sin red, aparte de la que se ve, que siguen con su id local y tienen productos sin enviar o sin subir. */
    @Synchronized
    fun guardadasSinRed(): Set<String> = mesasSinRed.keys.filterTo(mutableSetOf()) { it != cuenta && (tieneAlgo(it) || it in enLaCola) }

    /**
     * Tap simple en el grid, sin modificadores — agrupa con una línea igual existente (mismo producto, sin modificadores y al MISMO precio: si
     * el dueño lo cambió entre dos toques, el segundo es otro renglón, como en «Cobrar»). También con la misma regla de descuento
     * automático, aunque a ese renglón se le haya quitado: la pieza nueva sigue sin él y «Volver a poner» se lo regresa a todas. Con uno que
     * recuerda haber quitado otro no: a la pieza nueva nadie se lo ha quitado (hz:2eb4740a:D14).
     */
    fun addSimple(
        productId: String,
        name: String,
        unitPrice: BigDecimal,
        catalogAt: String? = null,
        automatico: AutomaticoDelRenglon? = null,
        categoryId: String? = null,
        agregadoEn: String? = null,
    ) {
        cambiar { lineas ->
            val existing = lineas.firstOrNull {
                it.productId == productId && it.modifiers.isEmpty() && it.notes == null && it.unitPrice.compareTo(unitPrice) == 0 &&
                    it.automatico.esElMismoQue(automatico) && it.automaticosQuitados.isEmpty()
            }
            if (existing != null) {
                // La más nueva de las dos horas: el SERVIDOR las manda siempre con el mismo formato ISO en UTC, así que se ordenan como texto.
                val hora = listOfNotNull(existing.catalogAt, catalogAt).maxOrNull()
                lineas.map { if (it.lineId == existing.lineId) it.copy(quantity = it.quantity + 1, catalogAt = hora) else it }
            } else {
                lineas + Line(
                    productId = productId, name = name, unitPrice = unitPrice, catalogAt = catalogAt, automatico = automatico,
                    categoryId = categoryId, agregadoEn = agregadoEn, grupoId = grupo.value,
                )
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
        catalogAt: String? = null,
        automatico: AutomaticoDelRenglon? = null,
        categoryId: String? = null,
        agregadoEn: String? = null,
        grupoId: String? = grupo.value,
    ) {
        if (quantity < 1) return
        val nueva = Line(
            productId = productId,
            name = name,
            unitPrice = unitPrice,
            quantity = quantity,
            modifiers = modifiers,
            notes = notes,
            catalogAt = catalogAt,
            automatico = automatico,
            categoryId = categoryId,
            agregadoEn = agregadoEn,
            grupoId = grupoId,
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

    /** «Quitar» y «Volver a poner» del descuento automático, para todas las piezas del renglón. */
    fun quitarAutomatico(lineId: String, quitar: Boolean) {
        cambiar { lineas -> lineas.map { if (it.lineId == lineId) it.copy(automaticoQuitado = quitar) else it } }
    }

    /**
     * hz:2eb4740a:D14: una lectura completa de la cuenta [id] dice que su cliente es de [grupoId] (`null` = sin cliente, o sin grupo). Lo
     * capturado que se decidió con otro se decide otra vez; lo que ya se mandó (en camino o en la cola) sale como estaba.
     */
    @Synchronized
    fun cambiarDeCliente(id: String, grupoId: String?, pon: PonAutomaticos) {
        if (grupoId == null) grupos.remove(id) else grupos[id] = grupoId
        cambiar(id) { lineas -> lineas.map { it.alCambiarDeCliente(pon, grupoId) } }
    }

    /** Se leyó la cuenta [id]. Si no dice el grupo (la respuesta de «Enviar ronda», un SERVIDOR anterior), se queda el que se sabía. */
    fun alLeerLaCuenta(id: String, leida: OrderDetail, pon: PonAutomaticos) {
        val grupo = leida.customerGroup ?: return
        cambiarDeCliente(id, (grupo as? JsonObject)?.get("id")?.asString, pon)
    }

    fun remove(lineId: String) {
        cambiar { lineas -> lineas.filterNot { it.lineId == lineId } }
    }

    /** Salir de la mesa o cancelar la cuenta: se tira lo que no se mandó de ESTA cuenta. */
    fun clear() {
        cambiar { emptyList() }
    }

    /** Una ronda que ya se tocó «Enviar»: sus productos no son del borrador ni de la pantalla, sino del envío. */
    class RondaEnCamino(cuenta: String, val lineas: List<Line>) {
        /** Su id en la cola. Va en la llave de cada renglón (`sync:<id>:<n>`): con él se reconoce la ronda en la cuenta. */
        val intentId: String = UUID.randomUUID().toString()

        /** Cambia sola si la cuenta estrena su id real a medio envío ([promote]). */
        var cuenta = cuenta
            internal set

        /** El shape que `TablesRepository.addItems` espera para `ADD_ITEMS`. */
        val items: List<AddOrderItemRequest> = lineas.map { line ->
            AddOrderItemRequest(
                productId = line.productId,
                quantity = line.quantity,
                notes = line.notes,
                modifierIds = line.modifiers.map { it.id }.ifEmpty { null },
                // Sin hora también dice su precio: el SERVIDOR cobra el de hoy y contesta el cambio, para avisarlo.
                displayedUnitPrice = line.unitPrice.enCentavos(),
                displayedModifierPrices = line.modifiers.takeIf { it.isNotEmpty() && line.catalogAt != null }?.associate { it.id to it.price.enCentavos() },
                catalogAt = line.catalogAt,
                autoDiscount = line.autoDiscount,
                addedAt = line.agregadoEn,
                removedAutoDiscounts = line.quitadas.toList().ifEmpty { null },
            )
        }
    }

    /**
     * Saca del borrador de [id] todo lo capturado para mandarlo: lo que el mesero agregue mientras tanto es otra ronda. `null` si no hay
     * nada o si la anterior sigue en camino (salir y volver a entrar no deja mandar lo mismo dos veces).
     */
    @Synchronized
    fun apartar(id: String): RondaEnCamino? {
        if (rondasEnCamino.any { it.cuenta == id }) return null
        val lineas = borradores[id] ?: return null
        val ronda = RondaEnCamino(id, lineas)
        rondasEnCamino += ronda
        cambiar(id) { emptyList() }
        return ronda
    }

    /**
     * La ronda ya no es asunto del mesero: está en «Acciones rechazadas» o, con [enLaColaComo], en la cola con ese id. Si [yaEntro], está en
     * la cuenta: sigue a la vista hasta que la siguiente lectura la traiga.
     */
    @Synchronized
    fun terminar(ronda: RondaEnCamino, enLaColaComo: String? = null, yaEntro: Boolean = false) {
        rondasEnCamino -= ronda
        if (enLaColaComo != null && enLaColaComo !in enLaCuenta) {
            enLaCola[ronda.cuenta] = enLaCola[ronda.cuenta].orEmpty() + EnCola(enLaColaComo, ronda.lineas, yaEntro)
        }
        pintar()
    }

    /** No entró: sus productos vuelven a «Por enviar» de SU cuenta, aunque ya se vea otra. */
    @Synchronized
    fun devolver(ronda: RondaEnCamino) {
        rondasEnCamino -= ronda
        cambiar(ronda.cuenta) { ronda.lineas + it }
    }

    /** Los ids de las rondas de la cuenta [id] que ya salieron de aquí y su cuenta todavía no trae. */
    @Synchronized
    fun idsPorSincronizar(id: String): Set<String> = enLaCola[id].orEmpty().mapTo(mutableSetOf()) { it.intentId }

    /** hz:nube0000:na12cf2a: la llave de cada renglón ya enviado de la cuenta [id] que ella todavía no trae: también está a la vista. */
    @Synchronized
    fun llavesPorLlegar(id: String): List<String> =
        (enLaCola[id].orEmpty().map { it.intentId to it.lineas } + rondasEnCamino.filter { it.cuenta == id }.map { it.intentId to it.lineas })
            .flatMap { (ronda, lineas) -> lineas.indices.map { "sync:$ronda:$it" } }

    /** Estas rondas de la cuenta [id] ya salieron de la cola y la lectura que se pinta es de después: ya vienen en ella. */
    @Synchronized
    fun yaSubieron(id: String, intentIds: Set<String>) {
        val quedan = enLaCola[id].orEmpty().filterNot { it.intentId in intentIds }
        if (quedan.isEmpty()) enLaCola.remove(id) else enLaCola[id] = quedan
        pintar()
    }

    /**
     * hz:9a3fa1e1:D4: la cuenta [id] que se va a pintar ya trae estas rondas. Con red lenta, o si se pierde la respuesta del envío, la
     * lectura las trae antes de que aquí se sepa que entraron: se veían dos veces, y el total «no incluía» una ronda que sí incluye.
     */
    @Synchronized
    fun yaVienen(id: String, rondas: Set<String>) {
        enLaCuenta = rondas
        yaSubieron(id, rondas)
    }

    /**
     * hz:9a3fa1e1:D4: llega un menú nuevo ([vigentes]). Lo capturado de [delGuardado] que ya no trae sale de la ronda;
     * lo demás queda al más bajo entre el precio que se mostró y el nuevo, como lo cobrará el SERVIDOR (ver [alMasBajo]). Dice qué cambió.
     */
    @Synchronized
    fun ponerAlDia(delGuardado: Set<String>, vigentes: List<MenuProduct>): AlDia {
        val menu = vigentes.associateBy { it.id }
        val yaNo = delGuardado - menu.keys
        val salen = _lines.value.filter { it.productId in yaNo }.map { it.name }.distinct()
        val cambios = mutableListOf<CambioDePrecio>()
        cambiar { lineas ->
            lineas.filterNot { it.productId in yaNo }.map { linea ->
                val nueva = menu[linea.productId]?.let(linea::alMasBajo) ?: return@map linea
                cambios += linea.cambiosHacia(nueva)
                nueva
            }
        }
        return AlDia(salen, cambios)
    }

    /** Lo que un menú nuevo le hizo a lo capturado: los nombres de lo que salió y los precios que ya no son los que se mostraron. */
    class AlDia(val salieron: List<String>, val cambios: List<CambioDePrecio>)

    private companion object {
        /** Todavía no se abre ninguna cuenta. */
        const val SIN_CUENTA = ""
    }
}
