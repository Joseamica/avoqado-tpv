package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** D86: la mesa tiene en la cola algo que no es abrir, pedir o cobrar (mover, cancelar, descuento…) o un rechazo. */
internal const val CAMBIOS_SIN_SINCRONIZAR = "Esta mesa tiene cambios sin sincronizar: cóbrala cuando se sincronicen."

/** D86: falta algo para saber el saldo (la apertura, el valor de una ronda o un importe legible). */
internal const val SALDO_NO_RECUPERADO =
    "No se pudo saber el saldo de esta mesa sin conexión: cóbrala cuando vuelva la conexión. Lo pedido sigue guardado."

/** D86: la libreta y la cola no coinciden por un instante (una ronda acaba de subir o se descartó). */
internal const val CUENTA_SE_ACTUALIZA = "La cuenta se está actualizando. Intenta en un momento."

/** D86: «Cobrar» de una mesa del SERVIDOR que no pudo leer su cuenta (fuera del piloto `MESAS_SIN_RED`, como ANDROID). */
internal const val SIN_CUENTA_SIN_RED = "Sin conexión: esta mesa se cobra cuando vuelva la conexión."

/**
 * D86 (Codex r0 #1, como el D45 de ANDROID): un cobro en efectivo de ESTA terminal para esta cuenta sigue en la cola y el
 * SERVIDOR todavía no lo cuenta: su saldo es de antes de ese cobro.
 */
internal const val MESA_COBRO_SIN_SINCRONIZAR = "Esta mesa tiene un cobro sin sincronizar: cóbrala cuando se sincronice."

/**
 * D86 (Codex r6 #1, como el D45 de ANDROID): un cobro en efectivo de esta terminal para esta cuenta fue RECHAZADO por el
 * SERVIDOR: el dinero está en el cajón pero la cuenta no lo cuenta. Hasta que un gerente lo resuelva, no se cobra otra vez.
 */
internal const val MESA_COBRO_POR_REVISAR =
    "Esta mesa tiene un cobro por revisar: un gerente lo resuelve en «Acciones rechazadas» antes de cobrarla otra vez."

/** D86: aviso de «Cobrar» en una mesa que esta terminal abrió sin red. */
internal const val COBRO_CON_LO_DE_ESTA_TERMINAL =
    "Sin conexión: se cobra con lo que esta terminal le mandó a la mesa; se sube solo al volver la conexión."

/** D86: cuánta calma espera el aviso de la cola antes de que las pantallas recalculen (un replay escribe muchas filas). */
internal const val CALMA_DE_LA_COLA_MS = 500L

/** D86: el saldo de una cuenta que esta terminal abrió sin red. */
sealed interface SaldoSinRed {
    /** [rondas] = lo que esta terminal le mandó (al precio al mandarlo); [cobrado] = el efectivo que ya encoló (sin propina). */
    data class Conocido(val rondas: BigDecimal, val cobrado: BigDecimal) : SaldoSinRed {
        val porPagar: BigDecimal get() = (rondas - cobrado).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
    }

    data class EnGris(val motivo: String) : SaldoSinRed
}

/**
 * D86 (encargo 3af794, como el B2a de ANDROID, `SaldoSinRed.kt`): el saldo de una cuenta que ESTA terminal abrió sin red,
 * calculado de la cola (en disco) y del valor de cada ronda al mandarla ([rondas], en memoria, por id del ADD_ITEMS). Es el
 * ÚNICO número con el que se cobra una mesa provisional. Todo lo que no se puede asegurar queda en gris con su razón:
 *
 * - sin su OPEN_TABLE PENDING (sin él, el SERVIDOR ya pudo conocerla, o la app murió a media apertura);
 * - cualquier fila de la cuenta que no sea OPEN_TABLE/ADD_ITEMS/PAY_CASH PENDING (mover, cancelar, descuento, liberar, un
 *   rechazo…): la cuenta ya no es la suma de lo que le mandó esta terminal;
 * - un ADD_ITEMS sin su valor (la app se reinició: la libreta murió con el proceso) o un valor sin su ADD_ITEMS PENDING;
 * - un PAY_CASH con un importe ilegible.
 *
 * [filas]: las vivas de la cola que mencionan la cuenta (filtro grueso); aquí se queda sólo con las que la NOMBRAN.
 */
internal fun saldoDeCuentaProvisional(cuenta: String, filas: List<SyncIntentEntity>, rondas: Map<String, BigDecimal>): SaldoSinRed {
    val deLaCuenta = filas.mapNotNull { fila -> parsear(fila.payloadJson)?.takeIf { nombra(it, cuenta) }?.let { fila to it } }
    val enCamino = deLaCuenta.filter { (fila, _) -> fila.status == SyncIntentEntity.STATUS_PENDING }
    val permitidos = setOf(SyncIntentTypes.OPEN_TABLE, SyncIntentTypes.ADD_ITEMS, SyncIntentTypes.PAY_CASH)
    if (deLaCuenta.any { (fila, _) -> fila.status == SyncIntentEntity.STATUS_REJECTED && fila.type == SyncIntentTypes.PAY_CASH }) {
        return SaldoSinRed.EnGris(MESA_COBRO_POR_REVISAR)
    }
    if (deLaCuenta.any { (fila, _) -> fila.status != SyncIntentEntity.STATUS_PENDING || fila.type !in permitidos }) {
        return SaldoSinRed.EnGris(CAMBIOS_SIN_SINCRONIZAR)
    }
    if (enCamino.none { (fila, _) -> fila.type == SyncIntentTypes.OPEN_TABLE }) return SaldoSinRed.EnGris(SALDO_NO_RECUPERADO)
    val rondasEnCola = enCamino.filter { (fila, _) -> fila.type == SyncIntentTypes.ADD_ITEMS }.map { (fila, _) -> fila.id }.toSet()
    if (!rondas.keys.containsAll(rondasEnCola)) return SaldoSinRed.EnGris(SALDO_NO_RECUPERADO)
    if (!rondasEnCola.containsAll(rondas.keys)) return SaldoSinRed.EnGris(CUENTA_SE_ACTUALIZA)
    var cobradoCentavos = 0L
    for ((fila, payload) in enCamino) {
        if (fila.type != SyncIntentTypes.PAY_CASH) continue
        val importe = payload.asJsonObject.get("amountCents")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.let { runCatching { it.asBigDecimal.longValueExact() }.getOrNull() }
            ?.takeIf { it >= 0 }
            ?: return SaldoSinRed.EnGris(SALDO_NO_RECUPERADO)
        cobradoCentavos = Math.addExact(cobradoCentavos, importe)
    }
    return SaldoSinRed.Conocido(
        rondas = rondas.values.fold(BigDecimal.ZERO) { total, valor -> total + valor }.setScale(2, RoundingMode.HALF_UP),
        cobrado = BigDecimal.valueOf(cobradoCentavos, 2),
    )
}

/**
 * D86 (Codex r0 #1): una cuenta del SERVIDOR que esta terminal todavía tiene cosas sin subir (con su id real o, si se abrió sin
 * red, con su id local [cuentas]). El saldo que acaba de leer el SERVIDOR no las cuenta: un cobro propio sin subir haría
 * cobrar de más y una ronda propia sin subir, de menos. De los rechazos sólo cuenta el de un COBRO (r6 #1): el de otra cosa
 * ya no va a llegar y el SERVIDOR manda. `null` = nada propio sin subir.
 */
internal fun pendienteDeSubirEn(cuentas: Collection<String>, filas: List<SyncIntentEntity>): String? {
    val propias = filas.filter { fila -> parsear(fila.payloadJson)?.let { payload -> cuentas.any { nombra(payload, it) } } == true }
    val pendientes = propias.filter { it.status == SyncIntentEntity.STATUS_PENDING }
    return when {
        // D86 (Codex r6 #1): un cobro propio rechazado (sin resolver) sigue siendo dinero en el cajón que la cuenta no cuenta.
        propias.any { it.status == SyncIntentEntity.STATUS_REJECTED && it.type == SyncIntentTypes.PAY_CASH } -> MESA_COBRO_POR_REVISAR
        pendientes.isEmpty() -> null
        pendientes.any { it.type == SyncIntentTypes.PAY_CASH } -> MESA_COBRO_SIN_SINCRONIZAR
        else -> CAMBIOS_SIN_SINCRONIZAR
    }
}

/**
 * D86 (Codex r1 #2): los ids locales con que ESTA terminal abrió sin red la cuenta [orderId], leídos de las aperturas
 * confirmadas de la cola (payload `localOrderId`, resultado `orderId`). No dependen de la sesión en memoria.
 */
internal fun idsLocalesDe(orderId: String, filas: List<SyncIntentEntity>): List<String> =
    filas.asSequence()
        .filter { it.type == SyncIntentTypes.OPEN_TABLE && it.status == SyncIntentEntity.STATUS_ACKED }
        .filter { fila -> fila.resultJson?.let(::parsear)?.asJsonObject?.get("orderId")?.takeIf { it.isJsonPrimitive }?.asString == orderId }
        .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.get("localOrderId")?.takeIf { it.isJsonPrimitive }?.asString }
        .distinct()
        .toList()

/** D86: la apertura sin red de una cuenta ya confirmada por el SERVIDOR (lo que trae su ACK). */
data class AperturaConfirmada(val orderId: String, val orderNumber: String?, val version: Int?)

/** D86: de las filas ACKED de OPEN_TABLE, la de [cuenta] con su id real (del `result` del ACK); `null` si no hay. */
internal fun aperturaConfirmadaDe(cuenta: String, filas: List<SyncIntentEntity>): AperturaConfirmada? =
    filas.asSequence()
        .filter { it.type == SyncIntentTypes.OPEN_TABLE && it.status == SyncIntentEntity.STATUS_ACKED }
        .filter { fila -> parsear(fila.payloadJson)?.asJsonObject?.get("localOrderId")?.takeIf { it.isJsonPrimitive }?.asString == cuenta }
        .mapNotNull { fila ->
            val result = fila.resultJson?.let(::parsear)?.asJsonObject ?: return@mapNotNull null
            val orderId = result.get("orderId")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AperturaConfirmada(
                orderId = orderId,
                orderNumber = result.get("orderNumber")?.takeIf { it.isJsonPrimitive }?.asString,
                version = result.get("version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt,
            )
        }
        .firstOrNull()

/**
 * D16: la cuenta aparte en la que el SERVIDOR puso una ronda que esta terminal mandó a [orderId] cuando otra caja ya la había
 * cobrado (D7). [orderNumber], [version] y [total] son los del ACK (un reintento sólo trae el id).
 */
data class CuentaAparte(val orderId: String, val orderNumber: String?, val version: Int?, val total: BigDecimal?)

/** D16: de las rondas ACKED, la cuenta aparte del ACK más nuevo (`seq`) que nombra [orderId]; `null` si no hay. */
internal fun cuentaAparteDe(orderId: String, filas: List<SyncIntentEntity>): CuentaAparte? =
    filas.asSequence()
        .filter { it.type == SyncIntentTypes.ADD_ITEMS && it.status == SyncIntentEntity.STATUS_ACKED }
        .sortedByDescending { it.seq }
        .mapNotNull { fila ->
            val result = fila.resultJson?.let(::parsear)?.asJsonObject ?: return@mapNotNull null
            if (result.texto("orderId") != orderId) return@mapNotNull null
            val aparte = result.get("cuentaAparte")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = aparte.texto("orderId")?.takeIf { it.isNotBlank() && it != orderId } ?: return@mapNotNull null
            CuentaAparte(
                orderId = id,
                orderNumber = aparte.texto("orderNumber"),
                version = aparte.numero("version")?.toInt(),
                total = aparte.numero("total"),
            )
        }
        .firstOrNull()

/** hz:80ad6cb1:D2: los centavos de un cobro en efectivo de la cuenta ([cuentas]: su id real y los locales), en cualquier estado; si no, null. */
internal fun efectivoDe(cuentas: Collection<String>, fila: SyncIntentEntity): Long? {
    if (fila.type != SyncIntentTypes.PAY_CASH) return null
    val payload = parsear(fila.payloadJson)?.takeIf { p -> cuentas.any { nombra(p, it) } } ?: return null
    return payload.asJsonObject.numero("amountCents")
        ?.let { runCatching { it.longValueExact() }.getOrNull() }
        ?.takeIf { it > 0 }
}

/** hz:80ad6cb1:D2 (B v3, Codex b-r1 #1 y b-r2 #1): los cobros en efectivo de la cuenta que siguen en la cola, id del intent (= la llave de su `Payment`) → centavos. */
internal fun efectivoEnColaDe(cuentas: Collection<String>, filas: List<SyncIntentEntity>): Map<String, Long> =
    filas.asSequence()
        .filter { it.status == SyncIntentEntity.STATUS_PENDING }
        .mapNotNull { fila -> efectivoDe(cuentas, fila)?.let { fila.id to it } }
        .toMap()

/**
 * hz:80ad6cb1:D2 (B v3): de [alLeer] (el efectivo propio que la lectura quizá no trae, ver [SaldoDeMesaSinRed.efectivoPorConfirmar]),
 * lo que de verdad no cuenta: sigue en la cola, o ya subió a ESTA cuenta (sin `cuentaAparte`). Lo que la lectura ya trae (un cobro
 * COMPLETED, no reembolso, con esa llave) no se cuenta dos veces; uno rechazado lo frena «Cobro por revisar»; uno que cayó en otra
 * cuenta no es de ésta; uno que ya no está en la cola no cuenta. `ahora` = cada fila de [alLeer] como está ahora en la cola.
 */
internal fun efectivoPorConfirmarEn(
    alLeer: Map<String, Long>,
    ahora: Map<String, SyncIntentEntity?>,
    pagos: List<OrderDetailPayment>,
): BigDecimal {
    val leidas = pagos.filter { it.status == "COMPLETED" && it.type != "REFUND" }.mapNotNull { it.idempotencyKey }.toSet()
    val centavos = alLeer.entries.sumOf { (id, importe) ->
        val fila = ahora[id]
        val sigueSiendoDeEstaCuenta = when (fila?.status) {
            SyncIntentEntity.STATUS_PENDING -> true
            SyncIntentEntity.STATUS_ACKED -> fila.resultJson?.let(::parsear)?.asJsonObject?.has("cuentaAparte") != true
            else -> false
        }
        if (sigueSiendoDeEstaCuenta && id !in leidas) importe else 0L
    }
    return BigDecimal.valueOf(centavos, 2)
}

private fun com.google.gson.JsonObject.texto(clave: String): String? =
    get(clave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

private fun com.google.gson.JsonObject.numero(clave: String): BigDecimal? =
    get(clave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asBigDecimal

private fun parsear(json: String): JsonElement? = runCatching { JsonParser.parseString(json) }.getOrNull()?.takeIf { it.isJsonObject }

/** ¿Algún texto del payload (a cualquier profundidad) es exactamente [cuenta]? */
private fun nombra(elemento: JsonElement, cuenta: String): Boolean = when {
    elemento.isJsonPrimitive -> elemento.asJsonPrimitive.isString && elemento.asString == cuenta
    elemento.isJsonObject -> elemento.asJsonObject.entrySet().any { nombra(it.value, cuenta) }
    elemento.isJsonArray -> elemento.asJsonArray.any { nombra(it, cuenta) }
    else -> false
}

/**
 * D86: dueño del saldo sin red de una cuenta que esta terminal abrió sin red. La [Libreta] guarda en memoria el valor de cada
 * ronda al mandarla (la cola no trae precios); el saldo se recalcula de la cola cada vez, nunca se acumula.
 */
@Singleton
class SaldoDeMesaSinRed @Inject constructor(private val syncOutbox: SyncOutbox) {

    /** Valor de cada ronda mandada sin red, por cuenta provisional y por id del ADD_ITEMS. Muere con el proceso a propósito. */
    class Libreta {
        private val porCuenta = ConcurrentHashMap<String, Map<String, BigDecimal>>()

        fun anotarRonda(cuenta: String, intentId: String, valor: BigDecimal) {
            porCuenta.compute(cuenta) { _, rondas -> (rondas ?: emptyMap()) + (intentId to valor) }
        }

        fun rondasDe(cuenta: String): Map<String, BigDecimal> = porCuenta[cuenta] ?: emptyMap()

        fun olvidar(cuenta: String) {
            porCuenta.remove(cuenta)
        }
    }

    val libreta = Libreta()

    /**
     * D86 (Codex r7 H2–H4): avisa cuando la cola de [venueId] cambió (sin el valor inicial), con medio segundo de calma
     * para que un replay de muchas filas sea un solo aviso. Las pantallas lo usan para recalcular solas.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun cambiosDeLaCola(venueId: String): kotlinx.coroutines.flow.Flow<Unit> =
        syncOutbox.observarCambios(venueId).drop(1).map { }.debounce(CALMA_DE_LA_COLA_MS)

    suspend fun saldo(venueId: String, cuenta: String): SaldoSinRed =
        saldoDeCuentaProvisional(cuenta, syncOutbox.vivasQueMencionan(venueId, cuenta), libreta.rondasDe(cuenta))

    /**
     * D86 (Codex r0 #2): el ACK de la apertura pudo llegar por un camino que no avisa a la sesión (el cobro en efectivo, mover,
     * reasignar o editar reproducen la cola con su propio aviso). La cola en disco sí lo guardó: de ahí se promueve.
     */
    suspend fun aperturaConfirmada(venueId: String, cuenta: String): AperturaConfirmada? =
        aperturaConfirmadaDe(cuenta, syncOutbox.aperturasConfirmadasQueMencionan(venueId, cuenta))

    /**
     * D86 (Codex r0 #1, r1 #2): ¿esta terminal tiene algo sin subir de la cuenta del SERVIDOR [orderId]? Busca con el id real,
     * con [otrosIds] (p. ej. el local de la sesión) y con los ids locales que la cola recuerda de su apertura sin red.
     * Ver [pendienteDeSubirEn].
     */
    /** D16: ¿una ronda de esta terminal para [orderId] cayó en una cuenta aparte? Se lee de la cola en disco. */
    suspend fun cuentaAparte(venueId: String, orderId: String): CuentaAparte? =
        cuentaAparteDe(orderId, syncOutbox.confirmadasConCuentaAparte(venueId, orderId))

    suspend fun pendienteDeSubir(venueId: String, orderId: String, otrosIds: List<String> = emptyList()): String? {
        val cuentas = cuentasDe(venueId, orderId, otrosIds)
        return pendienteDeSubirEn(cuentas, vivasDe(venueId, cuentas))
    }

    // hz:80ad6cb1:D2 (Codex b-r3 #2): cada efectivo propio con el último [sello] en que se supo que la cuenta del SERVIDOR quizá no lo
    // trae (seguía en la cola, o se acaba de cobrar). Una lectura que salió con un sello menor o igual puede no traerlo; una que salió
    // después de su último sello, ya lo trae (o el efectivo está en otra cuenta).
    // ponytail: vive en memoria (se vacía al reiniciar la app) y crece con cada efectivo del día; podar por antigüedad si pesa.
    private val reloj = AtomicLong()
    private val sinSubirDesde = ConcurrentHashMap<String, Long>()

    /** hz:80ad6cb1:D2: el sello de una lectura que está por salir. */
    fun sello(): Long = reloj.incrementAndGet()

    /** hz:80ad6cb1:D2: el efectivo [intentId] se acaba de cobrar: una lectura que ya había salido puede no traerlo. */
    fun anotarCobro(intentId: String) {
        anotar(intentId, reloj.get())
    }

    /** hz:80ad6cb1:D2: el sello de la lectura de [orderId] que está por salir, anotando el efectivo propio que sigue sin subir. */
    suspend fun antesDeLeer(venueId: String, orderId: String, otrosIds: List<String> = emptyList()): Long {
        val sello = sello()
        anotarSinSubir(venueId, cuentasDe(venueId, orderId, otrosIds))
        return sello
    }

    /**
     * hz:80ad6cb1:D2: el efectivo propio que [detalle] (la lectura que salió con [desde]) todavía no cuenta: se vio sin subir después de
     * que salió, sigue en la cola o subió a ESTA cuenta, y la lectura no trae su llave ([efectivoPorConfirmarEn]). Sin `tarjeta` (un
     * SERVIDOR viejo, que quizá no manda las llaves; otro sistema) no se calcula: la cuenta se queda como antes (Codex b-r3 #6).
     */
    suspend fun efectivoPorConfirmar(
        venueId: String,
        orderId: String,
        otrosIds: List<String>,
        desde: Long,
        detalle: OrderDetail,
    ): BigDecimal {
        if (detalle.tarjeta == null) return BigDecimal.ZERO
        val cuentas = cuentasDe(venueId, orderId, otrosIds)
        anotarSinSubir(venueId, cuentas)
        val ahora = sinSubirDesde.filterValues { it >= desde }.keys.associateWith { syncOutbox.leer(venueId, it) }
        val candidatos = ahora.mapNotNull { (id, fila) -> fila?.let { efectivoDe(cuentas, it) }?.let { id to it } }.toMap()
        return efectivoPorConfirmarEn(candidatos, ahora, detalle.payments)
    }

    private suspend fun anotarSinSubir(venueId: String, cuentas: List<String>) {
        val enCola = efectivoEnColaDe(cuentas, vivasDe(venueId, cuentas)).keys
        val ahora = reloj.get()
        enCola.forEach { anotar(it, ahora) }
    }

    /** hz:80ad6cb1:D2 (Codex b-r4 #2): la marca sólo avanza; una revisión que termina tarde no la regresa. */
    private fun anotar(intentId: String, sello: Long) {
        sinSubirDesde.merge(intentId, sello, ::maxOf)
    }

    private suspend fun cuentasDe(venueId: String, orderId: String, otrosIds: List<String>): List<String> =
        (listOf(orderId) + otrosIds + idsLocalesDe(orderId, syncOutbox.aperturasConfirmadasConResultado(venueId, orderId))).distinct()

    private suspend fun vivasDe(venueId: String, cuentas: List<String>): List<SyncIntentEntity> =
        cuentas.flatMap { syncOutbox.vivasQueMencionan(venueId, it) }.distinctBy { it.id }
}
