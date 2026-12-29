package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * TABLE_SERVICE — la mesa activa que envuelve el flujo normal de venta
 * (patrón Square: una mesa no es un registro aparte, es una cuenta sobre la
 * que trabaja el registro normal). Puerto deliberado de
 * `avoqado-android/tables/data/TableSession.kt` (Plan C, Task 5), adaptado a
 * los modelos y convenciones YA establecidos por Tasks 2-4 de este repo:
 *
 * - Dinero en `BigDecimal` pesos (major units) — igual que [OrderDetail]/[TableOrder]
 *   ([com.jaac.avoqado_tpv.features.tables.domain.model]), NO cents (android
 *   usa `totalCents: Int`; este módulo no introduce una tercera convención) y
 *   NUNCA `Double` (ver `avoqado-server/.claude/rules/critical-warnings.md`,
 *   "Money = Decimal, Never Float").
 * - `AddOrderItemRequest`/payload en `com.google.gson.JsonObject` — Retrofit +
 *   Gson, no kotlinx.serialization.
 *
 * Singleton: la Mesas screen (Task 6) escribe, Checkout/Payment (Task 7/8)
 * leen. Sin sesión activa, todo flujo existente queda byte-idéntico.
 *
 * Modos:
 * - [Mode.ORDERING]: el CTA del carrito se vuelve "Enviar a cocina" — los
 *   items se agregan a la orden abierta de la mesa (ADD_ITEMS/ronda).
 * - [Mode.PAYING]: el flujo de pago cobra la orden EXISTENTE de la mesa (no
 *   crea una nueva) y la mesa se libera al completar.
 */
@Singleton
class TableSession @Inject constructor() {

    enum class Mode { ORDERING, PAYING }

    /** Efectivo ya tocado y todavía sin guardar: mientras haya uno, una terminal retirada no cierra la pantalla (hz:44e1b3e6:D1). */
    val efectivoSinGuardar = AtomicInteger()

    data class Active(
        val tableId: String,
        val tableNumber: String? = null,
        val areaName: String? = null,
        /** Id real del server, O un UUID local mientras [isProvisional]. */
        val orderId: String,
        val orderNumber: String? = null,
        /** `Order.version` — CAS optimista para el siguiente ADD_ITEMS. */
        val version: Int = 1,
        /** Total del cheque en PESOS (major units, mismo tipo que OrderDetail.total). */
        val total: BigDecimal = BigDecimal.ZERO,
        val mode: Mode = Mode.ORDERING,
        /**
         * Offline-first: la mesa se abrió SIN red — [orderId] es un UUID
         * generado en el dispositivo hasta que el ack de OPEN_TABLE lo
         * promueva al id real ([promoteProvisional], vía
         * [com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator]).
         */
        val isProvisional: Boolean = false,
        /**
         * D86: el UUID local con el que se abrió sin red, conservado al promoverla. Lo que esta terminal encoló ANTES del ACK
         * nombra la cuenta por ese id (`localOrderId`), no por el real: sin él no se ve el efectivo propio todavía sin subir.
         */
        val localOrderId: String? = null,
        /** hz:d0449812:D1: las personas que faltan por pagar si el último cobro fue en «Partes iguales»; `null` = ninguna. */
        val partes: PartesPorCobrar? = null,
        /**
         * hz:9a3fa1e1:D4: al entrar, esta cuenta no tenía nada sin enviar: lo que haya después lo capturó quien está aquí. Se anota al entrar
         * porque, del plano directo al menú, «Ver cuenta» nace cuando ya hay productos. `false` = no se sabe.
         */
        val sinBorradorAlEntrar: Boolean = false,
        /** hz:9a3fa1e1:D4: cómo se llama y quién la atiende, según el plano. Mientras la cuenta no carga es lo único que lo dice. */
        val nombre: String? = null,
        /** hz:d5513640:D2: cuántas personas, según el plano. Sin internet «Nombre y personas» decía 1 en una cuenta de 3. */
        val personas: Int? = null,
        /** hz:14c40593:D5: qué lugar tiene esta cuenta entre las [cuentas] que tenía la mesa al entrar: la segunda es «Mesa 4 - 2» ([titulo]). */
        val lugar: Int = 1,
        val cuentas: Int = 1,
        /** Cómo se llaman las cuentas de la mesa: al deshacer una separación, la original regresa con lo suyo ([regresarALaOriginal]). */
        val rotulos: Map<String, Rotulo> = emptyMap(),
        val meseroId: String? = null,
        val mesero: String? = null,
        /** hz:14c40593:D5: qué pasó para llegar a esta cuenta («Separación deshecha»): lo dice la pantalla que se abre ([tomarAviso]). */
        val aviso: String? = null,
    ) {
        val label: String get() = titulo(nombre)

        /**
         * La mesa con el nombre de la cuenta; sin nombre, con su lugar («Mesa 4 - 2») y su área. hz:9a3fa1e1:D4: el nombre iba abajo, junto a las
         * personas y a quién atiende, y no cabía: «Comida de Luis · 3 personas · Atien…».
         */
        fun titulo(nombre: String?): String {
            val mesa = tableNumber ?: tableId
            nombre?.trim()?.ifBlank { null }?.let { return "${etiquetaDeMesa(mesa)} · $it" }
            return etiquetaDeCuenta(mesa, lugar) + areaName?.let { " · $it" }.orEmpty()
        }
    }

    /** hz:14c40593:D5: el lugar de una cuenta en su mesa y el nombre que le pusieron. */
    data class Rotulo(val lugar: Int = 1, val nombre: String? = null)

    /**
     * hz:d0449812:D1: una cuenta a media división en «Partes iguales». Antes cada cobro volvía a dividir lo que faltaba entre TODOS:
     * $300 entre 3 cobraba $100, $66.67, $44.45. Sólo vive en memoria, con la mesa abierta: al salir al plano se empieza de cero.
     */
    data class PartesPorCobrar(
        val faltan: Int,
        /** Lo cobrado de la cuenta, sin propina, mientras faltan [faltan]. Si el SERVIDOR trae otra cosa, cobró o devolvió alguien más. */
        val cobrado: BigDecimal,
        /** El cobro que salió de aquí y todavía no se sabe si entró. */
        val enCamino: CobroEnCamino? = null,
    )

    /**
     * [personas] = por cuántas paga; `null` = salió en otra forma (monto, artículos, completa): si entra, la división se olvida.
     * [pagosAntes] = sólo con tarjeta: los pagos que la cuenta ya traía al salir.
     */
    data class CobroEnCamino(val importe: BigDecimal, val personas: Int?, val pagosAntes: Set<String>? = null)

    private val gson = Gson()

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active.asStateFlow()

    private val _epoch = AtomicLong()

    /**
     * Sube cada vez que alguien ARRANCA, abre o limpia una sesión (no al promoverla ni al refrescar su versión o total). Una
     * operación que espera a la red la captura al empezar: si al volver cambió, el mesero ya entró a otra cuenta —o a la
     * misma otra vez— y la respuesta tardía no debe reemplazarla (Codex r3/r4: comparar el orderId no basta).
     */
    val epoch: Long get() = _epoch.get()

    fun current(): Active? = _active.value

    /** El [Active.aviso] de la sesión, una sola vez. */
    fun tomarAviso(): String? = _active.getAndUpdate { it?.copy(aviso = null) }?.aviso

    /** Arranca la sesión directo con un [Active] ya completo (camino ONLINE feliz — id real desde el inicio). */
    fun start(session: Active) {
        _epoch.incrementAndGet()
        _active.value = session
    }

    /**
     * Abre una mesa de forma PROVISIONAL con un UUID generado en el
     * dispositivo — la UI sigue de inmediato (offline-first) sin esperar la
     * respuesta del server. [localOrderId] se promueve al id real cuando
     * llega el ack de OPEN_TABLE ([promoteProvisional]).
     */
    fun open(
        tableId: String,
        localOrderId: String,
        tableNumber: String? = null,
        areaName: String? = null,
        mode: Mode = Mode.ORDERING,
        sinBorradorAlEntrar: Boolean = false,
        nombre: String? = null,
        personas: Int? = null,
        lugar: Int = 1,
        cuentas: Int = 1,
        rotulos: Map<String, Rotulo> = emptyMap(),
    ) {
        _epoch.incrementAndGet()
        _active.value = Active(
            tableId = tableId,
            tableNumber = tableNumber,
            areaName = areaName,
            orderId = localOrderId,
            mode = mode,
            isProvisional = true,
            sinBorradorAlEntrar = sinBorradorAlEntrar,
            nombre = nombre,
            personas = personas,
            lugar = lugar,
            cuentas = cuentas,
            rotulos = rotulos,
        )
    }

    /**
     * Refresca la `version` (CAS) tras una ronda/ack exitosos. Sólo avanza (hz:80ad6cb1:D2, Codex c-r1 #4): una lectura que salió antes
     * de una ronda y llega después no regresa la versión que la ronda ya confirmó (la siguiente ronda salía con la vieja: 409 propio).
     */
    fun updateVersion(version: Int) {
        _active.update { a -> a?.takeIf { version > it.version }?.copy(version = version) ?: a }
    }

    /**
     * "Dividir la cuenta": tras un pago PARCIAL el objetivo de cobro pasa a
     * ser el restante — cualquier re-siembra del carrito cobra lo que
     * realmente se debe, no el total original.
     */
    fun updateTotal(total: BigDecimal) {
        _active.value = _active.value?.copy(total = total)
    }

    /** hz:d0449812:D1: como [updateTotal], no arranca otra sesión. */
    fun updatePartes(partes: PartesPorCobrar?) {
        _active.update { it?.copy(partes = partes) }
    }

    /** hz:d5513640:D2: «Nombre y personas» u otro aparato se lo cambió: el menú y, sin internet, el encabezado dicen el nuevo, no el de cuando se abrió. */
    fun renombrar(orderId: String, nombre: String?) {
        _active.update { a -> a?.takeIf { it.orderId == orderId || it.localOrderId == orderId }?.copy(nombre = nombre) ?: a }
    }

    fun cambiarPersonas(orderId: String, personas: Int) {
        _active.update { a -> a?.takeIf { it.orderId == orderId || it.localOrderId == orderId }?.copy(personas = personas) ?: a }
    }

    fun clear() {
        _epoch.incrementAndGet()
        _active.value = null
    }

    /**
     * hz:1fe59a0f:D2: la MISMA cuenta está en otra mesa según el SERVIDOR (p. ej. rechazó un «Mover mesa» encolado). Como
     * refrescar la versión, no sube la [epoch]: no es otra cuenta y no debe tumbar un cobro en vuelo. Sólo si la sesión sigue
     * siendo esa cuenta en [deMesa]; `true` si la cambió.
     */
    fun cambiarDeMesa(orderId: String, deMesa: String, aMesa: String, tableNumber: String?, areaName: String?): Boolean {
        val session = _active.value ?: return false
        if (session.orderId != orderId || session.tableId != deMesa) return false
        return _active.compareAndSet(session, session.copy(tableId = aMesa, tableNumber = tableNumber, areaName = areaName))
    }

    /**
     * Offline-first: el ack de OPEN_TABLE llegó — intercambia el UUID local
     * por el id real del server y la sesión deja de ser provisional. No-op
     * si la sesión activa ya es otra (se cerró o se abrió otra mesa mientras
     * el intent viajaba) — mismo guard que `avoqado-android`.
     */
    fun promoteProvisional(localOrderId: String, orderId: String, orderNumber: String?, version: Int) {
        val session = _active.value ?: return
        if (session.orderId != localOrderId) return
        _active.value = session.copy(
            orderId = orderId,
            orderNumber = orderNumber ?: session.orderNumber,
            version = version,
            isProvisional = false,
            localOrderId = localOrderId,
        )
    }

    /**
     * hz:14c40593:D5: la cuenta [nueva] no se pudo separar: la sesión regresa a la [original], donde siguen sus productos. Como al promoverla,
     * no sube la [epoch]. La versión es la mínima y el total el de antes: la relectura trae los buenos.
     */
    fun regresarALaOriginal(nueva: String, original: String) {
        val session = _active.value?.takeIf { it.orderId == nueva } ?: return
        val suyo = session.rotulos[original] ?: Rotulo()
        _active.value = session.copy(
            orderId = original, orderNumber = null, version = 1, isProvisional = false, localOrderId = nueva, nombre = suyo.nombre, partes = null,
            lugar = suyo.lugar, cuentas = (session.cuentas - 1).coerceAtLeast(1),
        )
    }

    /**
     * Payload de ADD_ITEMS CONSCIENTE de si la sesión sigue provisional — ver
     * `resolveOrderId` en `avoqado-server/src/services/mobile/sync.mobile.service.ts`:
     * un `orderId` con un UUID local (nunca promovido) NO resuelve ahí, el
     * server solo mapea `localOrderId` vía el `localRefMap` del batch. Caso
     * real que esto protege: OPEN_TABLE y un ADD_ITEMS inmediato, ambos
     * encolados sin red, reproducidos en el MISMO batch de replay — sin este
     * distingo, el ADD_ITEMS viajaría con `orderId = <uuid-local>` y el
     * server lo trataría como un id de server real (inexistente) en vez de
     * resolverlo contra el OPEN_TABLE que acababa de crear la orden.
     *
     * @throws IllegalStateException si no hay sesión activa — llamarlo sin
     *   mesa abierta es un bug del caller (Task 7), no un estado válido a
     *   tolerar en silencio.
     */
    fun buildAddItemsPayload(
        items: List<AddOrderItemRequest>,
        session: Active = checkNotNull(current()) { "buildAddItemsPayload() sin sesión de mesa activa" },
    ): JsonObject {
        return JsonObject().apply {
            if (session.isProvisional) {
                addProperty("localOrderId", session.orderId)
            } else {
                addProperty("orderId", session.orderId)
            }
            add("items", gson.toJsonTree(items))
        }
    }
}
