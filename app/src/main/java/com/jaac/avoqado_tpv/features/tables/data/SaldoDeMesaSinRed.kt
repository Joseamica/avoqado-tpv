package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.features.payment.data.repository.toQueuedPayment
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment
import com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber
import kotlinx.coroutines.withContext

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

/**
 * hz:14c40593:D5: se separó y no se sabe cuánto debe (la cuenta no estaba al día, el SERVIDOR no la repartió o una separación de antes no
 * procedió).
 */
internal const val SEPARADA_SIN_IMPORTE =
    "Esta cuenta se separó sin internet y falta confirmar su importe: cóbrala cuando vuelva la conexión."

/** D86: aviso de «Cobrar» en una mesa que esta terminal abrió sin red. */
internal const val COBRO_CON_LO_DE_ESTA_TERMINAL =
    "Sin conexión: se cobra con lo que esta terminal le mandó a la mesa; se sube solo al volver la conexión."

/** hz:14c40593:D5: el mismo aviso en una cuenta que se separó aquí: sin conexión, y con ella mientras el SERVIDOR no la confirma. */
internal const val SEPARADA_SIN_RED = "Sin conexión: se cobra en efectivo y se sube sola al volver la conexión."
internal const val SEPARADA_POR_CONFIRMAR = "Falta confirmar la separación: mientras, se cobra en efectivo."

/** Lo que esta terminal puede tener sin subir y no mueve lo que debe la cuenta. */
internal val NO_CAMBIAN_EL_IMPORTE = setOf(
    SyncIntentTypes.OPEN_TABLE, SyncIntentTypes.MOVE_ORDER, SyncIntentTypes.ASSIGN_ORDER, SyncIntentTypes.UPDATE_DETAILS, SyncIntentTypes.CLEAR_TABLE,
)

/** D86: cuánta calma espera el aviso de la cola antes de que las pantallas recalculen (un replay escribe muchas filas). */
internal const val CALMA_DE_LA_COLA_MS = 500L

/** D86: el saldo de una cuenta que esta terminal abrió (o, desde hz:14c40593:D5, separó) sin red. */
sealed interface SaldoSinRed {
    /**
     * [rondas] = lo que esta terminal le mandó (al precio al mandarlo), más lo que debía al separarse; [cobrado] = el efectivo que ya encoló
     * (sin propina). [separada] = parte de lo que debía al separarse aquí (hz:14c40593:D5), no de lo que esta terminal le mandó. [version] = la de
     * la lectura del SERVIDOR de la que parte; `null` si no hubo.
     */
    data class Conocido(
        val rondas: BigDecimal,
        val cobrado: BigDecimal,
        val separada: Boolean = false,
        val version: Int? = null,
    ) : SaldoSinRed {
        val porPagar: BigDecimal get() = (rondas - cobrado).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
    }

    data class EnGris(val motivo: String) : SaldoSinRed
}

/**
 * hz:14c40593:D5: lo que debía la cuenta para quien la cobra y la [version] de la lectura del SERVIDOR de la que PARTE ese [saldo], aunque encima
 * lleve cosas de la cola: con ella el SERVIDOR sabe si ya había visto que la cuenta se separó o se juntó. `null` = no hubo lectura.
 */
data class SaldoVisto(val saldo: BigDecimal, val version: Int?)

/**
 * D86 (encargo 3af794, como el B2a de ANDROID, `SaldoSinRed.kt`): el saldo de una cuenta que ESTA terminal abrió sin red,
 * calculado de la cola (en disco) y del valor de cada ronda al mandarla ([rondas], en memoria, por id del ADD_ITEMS). Es el
 * ÚNICO número con el que se cobra una mesa provisional. Todo lo que no se puede asegurar queda en gris con su razón:
 *
 * - sin su OPEN_TABLE PENDING (sin él, el SERVIDOR ya pudo conocerla, o la app murió a media apertura);
 * - cualquier fila de la cuenta que no sea OPEN_TABLE/ADD_ITEMS/PAY_CASH PENDING, o sólo su nombre (mover, cancelar, descuento, liberar, un
 *   rechazo…): la cuenta ya no es la suma de lo que le mandó esta terminal;
 * - un ADD_ITEMS sin su valor (la app se reinició: la libreta murió con el proceso) o un valor sin su ADD_ITEMS PENDING;
 * - un PAY_CASH con un importe ilegible.
 *
 * hz:14c40593:D5: también el de las dos cuentas de una separación que sigue en la cola: en vez de la apertura, parten de lo que debían al
 * separarse ([cuentaSeparadaDe]) y sólo cuenta lo que va detrás. Con descuentos o cargos, lo que vale lo pedido después lo dice el SERVIDOR.
 *
 * [filas]: las vivas de la cola que mencionan la cuenta (filtro grueso); aquí se queda sólo con las que la NOMBRAN. De sus separaciones, también
 * las que ya no están vivas ([cuentaSeparadaDe]).
 */
internal fun saldoDeCuentaProvisional(cuenta: String, filas: List<SyncIntentEntity>, rondas: Map<String, BigDecimal>): SaldoSinRed {
    val deLaCuenta = filas.filter { it.status == SyncIntentEntity.STATUS_PENDING || it.status == SyncIntentEntity.STATUS_REJECTED }
        .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.takeIf { nombra(it, cuenta) }?.let { fila to it } }
    if (deLaCuenta.any { (fila, _) -> fila.status == SyncIntentEntity.STATUS_REJECTED && fila.type == SyncIntentTypes.PAY_CASH }) {
        return SaldoSinRed.EnGris(MESA_COBRO_POR_REVISAR)
    }
    val separada = cuentaSeparadaDe(cuenta, filas)
    if (separada != null && separada.centavos == null) return SaldoSinRed.EnGris(SEPARADA_SIN_IMPORTE)
    val (antes, despues) = deLaCuenta.partition { (fila, _) -> separada != null && fila.seq <= separada.desde }
    // hz:d5513640:D2: corregir sólo el nombre no mueve lo que se debe. Las personas sí pueden: el cargo por grupo del SERVIDOR.
    val permitidos = setOf(SyncIntentTypes.OPEN_TABLE, SyncIntentTypes.ADD_ITEMS, SyncIntentTypes.PAY_CASH)
    val seEntiende = deLaCuenta.all { (fila, _) -> fila.status == SyncIntentEntity.STATUS_PENDING } &&
        despues.all { (fila, datos) -> fila.type in permitidos || (fila.type == SyncIntentTypes.UPDATE_DETAILS && !datos.has("covers")) } && soloSeparan(antes)
    if (!seEntiende) return SaldoSinRed.EnGris(CAMBIOS_SIN_SINCRONIZAR)
    if (separada == null && despues.none { (fila, _) -> fila.type == SyncIntentTypes.OPEN_TABLE }) return SaldoSinRed.EnGris(SALDO_NO_RECUPERADO)
    val rondasEnCola = despues.filter { (fila, _) -> fila.type == SyncIntentTypes.ADD_ITEMS }.map { (fila, _) -> fila.id }.toSet()
    if (rondasEnCola.isNotEmpty() && separada?.sinAjustes == false) return SaldoSinRed.EnGris(CAMBIOS_SIN_SINCRONIZAR)
    if (!rondas.keys.containsAll(rondasEnCola)) return SaldoSinRed.EnGris(SALDO_NO_RECUPERADO)
    // La original ya existía: la libreta también recuerda rondas suyas que ya subieron, y ésas ya están en su importe.
    if (separada?.esLaOriginal != true && !rondasEnCola.containsAll(rondas.keys)) return SaldoSinRed.EnGris(CUENTA_SE_ACTUALIZA)
    var cobradoCentavos = 0L
    for ((fila, datos) in despues) {
        if (fila.type != SyncIntentTypes.PAY_CASH) continue
        cobradoCentavos = Math.addExact(cobradoCentavos, datos.centavos("amountCents") ?: return SaldoSinRed.EnGris(SALDO_NO_RECUPERADO))
    }
    return SaldoSinRed.Conocido(
        rondas = rondasEnCola.fold(BigDecimal.valueOf(separada?.centavos ?: 0L, 2)) { total, id -> total + rondas.getValue(id) }
            .setScale(2, RoundingMode.HALF_UP),
        cobrado = BigDecimal.valueOf(cobradoCentavos, 2),
        separada = separada != null,
        version = separada?.version,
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

/** D86: una cuenta que nació sin red en esta terminal, ya confirmada por el SERVIDOR (lo que trae su ACK). */
data class AperturaConfirmada(val orderId: String, val orderNumber: String?, val version: Int?)

/**
 * hz:14c40593:D5: la cuenta que nació con este [acuse]: su id local y cómo quedó en el SERVIDOR; `null` si no nació ninguna. Nacen al
 * abrir la mesa (`localOrderId` → `orderId`) y al separar (`newLocalOrderId` → `createdOrderId`; ahí `orderId` es la original).
 */
internal fun cuentaNacidaDe(tipo: String, datos: JsonObject?, acuse: JsonObject): Pair<String, AperturaConfirmada>? {
    val (local, id, folio, version) = when (tipo) {
        SyncIntentTypes.OPEN_TABLE -> listOf("localOrderId", "orderId", "orderNumber", "version")
        SyncIntentTypes.SPLIT_ORDER -> listOf("newLocalOrderId", "createdOrderId", "createdOrderNumber", "createdVersion")
        else -> return null
    }
    val llave = datos?.texto(local) ?: acuse.texto(local) ?: return null
    val real = acuse.texto(id)?.takeIf { it.isNotBlank() } ?: return null
    return llave to AperturaConfirmada(real, orderNumber = acuse.texto(folio), version = acuse.numero(version)?.toInt())
}

private fun cuentasNacidas(filas: List<SyncIntentEntity>): List<Pair<String, AperturaConfirmada>> =
    filas.filter { it.status == SyncIntentEntity.STATUS_ACKED }.mapNotNull { fila ->
        val acuse = fila.resultJson?.let(::parsear)?.asJsonObject ?: return@mapNotNull null
        cuentaNacidaDe(fila.type, parsear(fila.payloadJson)?.asJsonObject, acuse)
    }

/**
 * D86 (Codex r1 #2): los ids locales con que nació sin red en ESTA terminal la cuenta [orderId], leídos de las confirmadas de la cola. No
 * dependen de la sesión en memoria. hz:14c40593:D5: y los de las que se quisieron separar de ella y no se pudo ([noSeSeparo]): el SERVIDOR
 * pone lo que se cobró ahí donde siguen sus productos, casi siempre en ella.
 */
internal fun idsLocalesDe(orderId: String, filas: List<SyncIntentEntity>): List<String> {
    val noSeSepararon = filas.filter { it.noSeSeparo }
        .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.takeIf { it.texto("orderId") == orderId }?.texto("newLocalOrderId") }
    return (cuentasNacidas(filas).mapNotNull { (local, cuenta) -> local.takeIf { cuenta.orderId == orderId } } + noSeSepararon).distinct()
}

/** D86: de las confirmadas, la de [cuenta] (su id local) con su id real; `null` si no hay. */
internal fun aperturaConfirmadaDe(cuenta: String, filas: List<SyncIntentEntity>): AperturaConfirmada? =
    cuentasNacidas(filas).firstOrNull { (local, _) -> local == cuenta }?.second

/**
 * D16: la cuenta aparte en la que el SERVIDOR puso una ronda que esta terminal mandó a [orderId] cuando otra caja ya la había
 * cobrado (D7). [orderNumber], [version] y [total] son los del ACK (un reintento sólo trae el id).
 */
data class CuentaAparte(val orderId: String, val orderNumber: String?, val version: Int?, val total: BigDecimal?)

/** D16: de las rondas ACKED (o los cobros, con [tipo]), la cuenta aparte del ACK más nuevo (`seq`) que nombra [orderId]; `null` si no hay. */
internal fun cuentaAparteDe(orderId: String, filas: List<SyncIntentEntity>, tipo: String = SyncIntentTypes.ADD_ITEMS): CuentaAparte? =
    filas.asSequence()
        .filter { it.type == tipo && it.status == SyncIntentEntity.STATUS_ACKED }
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
    // hz:80ad6cb1:D2 (paso C, Codex c-r1 #3): uno que el SERVIDOR confirmó en una cuenta aparte es de esa cuenta, no de la que nombra.
    val aparte = destinoAparte(fila)
    val payload = parsear(fila.payloadJson)?.takeIf { p -> if (aparte != null) aparte in cuentas else cuentas.any { nombra(p, it) } }
        ?: return null
    return payload.asJsonObject.numero("amountCents")
        ?.let { runCatching { it.longValueExact() }.getOrNull() }
        ?.takeIf { it > 0 }
}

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
    cuentas: Collection<String> = emptyList(),
): BigDecimal {
    val leidas = pagos.filter { it.status == "COMPLETED" && it.type != "REFUND" }.mapNotNull { it.idempotencyKey }.toSet()
    val centavos = alLeer.entries.sumOf { (id, importe) ->
        val fila = ahora[id]
        val sigueSiendoDeEstaCuenta = when (fila?.status) {
            SyncIntentEntity.STATUS_PENDING -> true
            SyncIntentEntity.STATUS_ACKED -> destinoAparte(fila)?.let { it in cuentas } ?: true
            else -> false
        }
        if (sigueSiendoDeEstaCuenta && id !in leidas) importe else 0L
    }
    return BigDecimal.valueOf(centavos, 2)
}

/**
 * hz:80ad6cb1:D2 (paso C, Codex c-r2 #3/#4): el efectivo de la cuenta cobrado desde la pantalla de tarjeta (su respaldo o «Método de
 * Pago», con «Por artículo» incluido), que vive en la cola de pagos. Cuenta igual que el de Mesas: sigue subiendo, o subió cuando la
 * lectura ya había salido ([salidas], con [RelojDeLaCola.idDePago]), y su llave no está en la lectura. Uno rechazado lo frena el
 * candado D9 («sin registrar»); sin llave no se puede comparar con la lectura y no se cuenta (lo frena el mismo candado mientras sube).
 */
internal fun efectivoDeLaColaDePagosEn(
    filas: List<PendingPaymentEntity>,
    salidas: Set<String>,
    pagos: List<OrderDetailPayment>,
): BigDecimal {
    val leidas = pagos.filter { it.status == "COMPLETED" && it.type != "REFUND" }.mapNotNull { it.idempotencyKey }.toSet()
    return filas.filter { fila ->
        val llave = fila.idempotencyKey
        val sigue = when (fila.syncStatus) {
            PendingPaymentEntity.SYNC_STATUS_PENDING, PendingPaymentEntity.SYNC_STATUS_SYNCING -> true
            // Codex c-plan-b #2: un fallo pasajero vuelve a subir solo (`resetAllFailed`).
            PendingPaymentEntity.SYNC_STATUS_FAILED -> !fila.permanent
            PendingPaymentEntity.SYNC_STATUS_SUCCESS -> RelojDeLaCola.idDePago(fila.id) in salidas
            else -> false
        }
        sigue && !llave.isNullOrBlank() && llave !in leidas && runCatching { fila.toQueuedPayment().toCardDetails().isCash }.getOrDefault(false)
    }.sumOf { runCatching { BigDecimal(it.amount) }.getOrDefault(BigDecimal.ZERO) }.setScale(2, RoundingMode.HALF_UP)
}

/**
 * hz:80ad6cb1:D2 (paso C, dirección A, founder 14-dic): una fila de dinero propio de una cuenta en una cola de esta terminal (la de Mesas,
 * la de la pantalla de tarjeta o la libreta). [llave] = con la que el SERVIDOR la guarda (`null` = no se puede comparar con la lectura);
 * [estado] tal como está; [quieta] = ya no sube sola (confirmada, o revisada por un gerente).
 */
data class DineroPropio(val llave: String?, val estado: String, val quieta: Boolean)

/**
 * hz:80ad6cb1:D2 (paso C, dirección A, founder 14-dic: «lo que recomiendes»; Codex c-r5 #1): la regla única de «Tarjeta». [antes] y
 * [despues] son la foto del dinero propio de la cuenta justo antes y justo después de releerla ([SaldoDeMesaSinRed.fotoDelDinero]);
 * [salidas], lo que el reloj vio salir de las colas desde antes de la primera foto. La lectura ([pagos]) no sirve para cobrar si alguna
 * fila tiene dinero que su llave no trae, salvo una que ya estaba quieta antes y nadie tocó mientras (un cobro viejo, uno revisado).
 * Así da igual en qué cola o en qué paso estaba: efectivo o tarjeta, subiendo, reintentado a mano o subido mientras viajaba la lectura.
 */
internal fun laLecturaNoTraeDineroPropio(
    antes: Map<String, DineroPropio>,
    despues: Map<String, DineroPropio>,
    salidas: Set<String>,
    pagos: List<OrderDetailPayment>,
): Boolean {
    val leidas = pagos.filter { it.status == "COMPLETED" && it.type != "REFUND" }.mapNotNull { it.idempotencyKey }.toSet()
    return (antes.keys + despues.keys).any { id ->
        val a = antes[id]
        val d = despues[id]
        val nadieLaToco = a != null && a.quieta && (d == null || d == a) && id !in salidas
        val llave = a?.llave ?: d?.llave
        !nadieLaToco && (llave == null || llave !in leidas)
    }
}

/** La fila de la cola de pagos como [DineroPropio]: sube sola o falta revisarla igual que en el candado D9 (`dineroDeTarjetaDeLaCuenta`). */
private fun PendingPaymentEntity.comoDineroPropio(): DineroPropio {
    val sinRegistrar = (syncStatus == PendingPaymentEntity.SYNC_STATUS_FAILED || requiereRevision) && !acknowledged
    val subiendo = syncStatus == PendingPaymentEntity.SYNC_STATUS_PENDING || syncStatus == PendingPaymentEntity.SYNC_STATUS_SYNCING ||
        (syncStatus == PendingPaymentEntity.SYNC_STATUS_FAILED && !permanent)
    return DineroPropio(
        llave = idempotencyKey?.takeIf { it.isNotBlank() },
        estado = listOf(syncStatus, permanent, acknowledged, requiereRevision).joinToString("·"),
        quieta = !sinRegistrar && !subiendo,
    )
}

/** La cuenta aparte donde el SERVIDOR confirmó [fila] (`cuentaAparte.orderId` de su acuse); `null` si cayó en la que nombra. */
private fun destinoAparte(fila: SyncIntentEntity): String? =
    if (fila.status != SyncIntentEntity.STATUS_ACKED) null
    else fila.resultJson?.let(::parsear)?.takeIf { it.isJsonObject }?.asJsonObject?.get("cuentaAparte")
        ?.takeIf { it.isJsonObject }?.asJsonObject?.texto("orderId")

internal fun JsonObject.texto(clave: String): String? =
    get(clave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

internal fun JsonObject.numero(clave: String): BigDecimal? =
    get(clave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asBigDecimal

/** Un importe de la cola: centavos enteros, nunca negativos; `null` si no viene o no se entiende. */
internal fun JsonObject.centavos(clave: String): Long? =
    numero(clave)?.let { runCatching { it.longValueExact() }.getOrNull() }?.takeIf { it >= 0 }

internal fun parsear(json: String): JsonElement? = runCatching { JsonParser.parseString(json) }.getOrNull()?.takeIf { it.isJsonObject }

/** ¿Algún texto del payload (a cualquier profundidad) es exactamente [cuenta]? */
internal fun nombra(elemento: JsonElement, cuenta: String): Boolean = when {
    elemento.isJsonPrimitive -> elemento.asJsonPrimitive.isString && elemento.asString == cuenta
    elemento.isJsonObject -> elemento.asJsonObject.entrySet().any { nombra(it.value, cuenta) }
    elemento.isJsonArray -> elemento.asJsonArray.any { nombra(it, cuenta) }
    else -> false
}

/**
 * D86: dueño del saldo sin red de una cuenta que esta terminal abrió (o, desde hz:14c40593:D5, separó) sin red. La [Libreta] guarda en
 * memoria el valor de cada ronda al mandarla (la cola no trae precios); el saldo se recalcula de la cola cada vez, nunca se acumula.
 */
@Singleton
class SaldoDeMesaSinRed @Inject constructor(
    private val syncOutbox: SyncOutbox,
    /** hz:80ad6cb1:D2 (paso C, Codex c-r2 #3/#4): la cola de pagos de la pantalla de tarjeta (su efectivo también es de la mesa). */
    private val colaDePagos: PendingPaymentDao? = null,
) {

    /** Valor de cada ronda que se quedó en la cola, por cuenta (su id de entonces) y por id del ADD_ITEMS. Muere con el proceso a propósito. */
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
     *
     * [conLaDeAhora]: avisa también de la primera foto de la cola. Quien ya la consultó ANTES de escuchar la necesita: lo que cambió
     * en medio viene en esa foto (hz:d9cc7052:D2, Codex código r3 #3).
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun cambiosDeLaCola(venueId: String, conLaDeAhora: Boolean = false): kotlinx.coroutines.flow.Flow<Unit> =
        merge(
            syncOutbox.observarCambios(venueId).drop(if (conLaDeAhora) 0 else 1).map { },
            // hz:80ad6cb1:D2 (Codex c-r3 #2): también la cola de pagos de la pantalla de tarjeta (su efectivo sale en el renglón).
            colaDePagos?.observarCambios(venueId)?.drop(if (conLaDeAhora) 0 else 1)?.map { } ?: emptyFlow(),
        ).debounce(CALMA_DE_LA_COLA_MS)

    /** hz:403fe421:D5: las cuentas abiertas o separadas sin red que el plano tiene que enseñar. [horaMs] = la hora con que se pinta el plano. */
    suspend fun cuentasSinSubir(venueId: String, horaMs: Long): List<CuentaSinSubir> =
        withContext(Dispatchers.Default) {
            val filas = syncOutbox.porSubir(venueId)
            val separadas = filas.filter { it.type == SyncIntentTypes.SPLIT_ORDER }.mapNotNull { parsear(it.payloadJson)?.asJsonObject?.texto("orderId") }
            cuentasSinSubir(conSeparacionesDe(venueId, separadas, filas), libreta::rondasDe, haceMs = { System.currentTimeMillis() - it }, horaMs = horaMs)
        }

    /**
     * hz:9a3fa1e1:D4: las cuentas del SERVIDOR con algo de esta terminal sin subir que cambia su importe (en la cola o en la de pagos): lo
     * que trae el plano no lo cuenta, y con «$0.00» parecía que la ronda se perdió.
     */
    suspend fun cuentasPorSincronizar(venueId: String): Set<String> {
        val filas = syncOutbox.porSubir(venueId).filter { it.type !in NO_CAMBIAN_EL_IMPORTE }
        val idReal = idsReales(venueId, filas)
        val enCola = filas.mapNotNull { fila ->
            parsear(fila.payloadJson)?.asJsonObject?.let { it.texto("orderId") ?: idReal[it.texto("localOrderId")] }
        }.filter { cuentaSeparadaDe(it, filas) == null } // hz:14c40593:D5: ésa ya sale con lo que le quedó (ver [cuentasSinSubir])
        return (enCola + colaDePagos?.cuentasConCobroSinSubir(venueId).orEmpty()).toSet()
    }

    /** hz:ad478f92:D3: ver [trasladosSinSubir]. Una cuenta que se abrió sin red y cuya apertura ya subió va por su id real. */
    suspend fun trasladosSinSubir(venueId: String): List<Traslado> {
        val filas = syncOutbox.porSubir(venueId)
        val idReal = idsReales(venueId, filas.filter { it.type == SyncIntentTypes.MOVE_ORDER })
        return withContext(Dispatchers.Default) { trasladosSinSubir(filas, idReal) }
    }

    /** localOrderId → id real, de las cuentas abiertas sin red que nombra alguna de [filas] y cuya apertura ya subió. */
    private suspend fun idsReales(venueId: String, filas: List<SyncIntentEntity>): Map<String, String> {
        val locales = filas
            .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.get("localOrderId")?.takeIf { it.isJsonPrimitive }?.asString }
            .distinct()
        return buildMap { for (local in locales) aperturaConfirmada(venueId, local)?.let { put(local, it.orderId) } }
    }

    /** hz:ad478f92:D3: la cola de ahora, para [conLaCola]; se lee ANTES de pedir las mesas. `null` = no se pudo leer. */
    suspend fun fotoDeLaCola(venueId: String): List<SyncIntentEntity>? = try {
        syncOutbox.porSubir(venueId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo leer la cola para elegir mesa")
        null
    }

    /**
     * hz:ad478f92:D3: [mesas] (recién leídas del SERVIDOR) con lo que esta terminal tiene sin subir encima (las mesas abiertas sin red y los
     * traslados), para elegir mesa en «Mover mesa» con la misma regla que el plano. Se junta [antes] (la cola leída ANTES de pedir las
     * mesas) con la de ahora: lo que subió mientras viajaban sigue en la de antes (Codex B r1 H4) y lo que entró, en la de ahora (B r2 #4);
     * de más, sólo aparta mesas. `null` si la cola no se puede leer: no se sabe qué abrió esta terminal sin red (B r2 #5).
     */
    suspend fun conLaCola(venueId: String, mesas: List<DiningTable>, antes: List<SyncIntentEntity>): List<DiningTable>? = try {
        // Sin brincar de hilo: la cola es corta y esto corre una vez, al abrir el selector.
        val filas = (antes + syncOutbox.porSubir(venueId)).distinctBy { it.id }.sortedBy { it.seq }
        val cuentas = cuentasSinSubir(filas, libreta::rondasDe, haceMs = { System.currentTimeMillis() - it }, horaMs = 0L)
        mesas.conCuentasSinSubir(cuentas).conTraslados(trasladosSinSubir(filas, idsReales(venueId, filas.filter { it.type == SyncIntentTypes.MOVE_ORDER })))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo leer la cola para elegir mesa")
        null
    }

    /**
     * hz:403fe421:D5: cuántas mesas abiertas sin red ya subieron (y, desde hz:ad478f92:D3, cuántos movimientos de mesa). Si cambió
     * mientras viajaba un plano, ese plano se pidió antes.
     */
    suspend fun aperturasSubidas(venueId: String): Int = syncOutbox.aperturasConfirmadas(venueId)

    suspend fun saldo(venueId: String, cuenta: String): SaldoSinRed =
        saldoDeCuentaProvisional(cuenta, conSusSeparadas(venueId, cuenta), libreta.rondasDe(cuenta))

    /**
     * hz:14c40593:D5: la cuenta de [sesion] como está AHORA, para la hoja «Separar cuenta»; `null` si no se sabe qué productos tiene (falta
     * leerla, [leida] —la que salió con ese [sello]— es de antes de lo último que se supo de ella, o una separación de antes no procedió). Con una
     * separación en la cola manda la foto de esa separación: [leida] todavía trae lo que ya se fue. Sólo es [CuentaParaSeparar.cobrable] si no
     * debe nada por subir ni tiene abonos y las partes suman su total.
     * Lanza si la cola no se puede leer: quien llama no separa.
     */
    suspend fun paraSeparar(venueId: String, sesion: TableSession.Active, leida: OrderDetail?, sello: Long): CuentaParaSeparar? {
        val cuenta = sesion.orderId
        val filas = conSusSeparadas(venueId, cuenta)
        cuentaSeparadaDe(cuenta, filas)?.let { separada ->
            val saldo = saldoDeCuentaProvisional(cuenta, filas, libreta.rondasDe(cuenta)) as? SaldoSinRed.Conocido
            val cobrable = saldo != null && saldo.cobrado.signum() == 0 && sumanJusto(separada.renglones, saldo.rondas)
            return CuentaParaSeparar(separada.renglones, separada.sinAjustes, cobrable, separada.version).takeIf { separada.renglones.isNotEmpty() }
        }
        // Lo suyo pudo subir sin avisarle a la sesión: el acuse de otro cambio reproduce toda la cola (codex-cola r2 #4).
        if (leida == null || leida.version < sesion.version || salioAlgoDe(venueId, cuenta, sesion.localOrderId, sello)) return null
        val abonado = leida.tarjeta?.let { it.pagado + it.enCurso } ?: leida.paidAmount
        val nadaPorSubir = pendienteDeSubir(
            venueId, cuenta, listOfNotNull(sesion.localOrderId), origenesDelServidor(leida.tarjeta), sesion.tableId, leida.clientCreatedAt,
        ) == null
        val leidaAhora = leida.paraSeparar(cobrable = nadaPorSubir && abonado.signum() == 0)
        return leidaAhora.copy(cobrable = leidaAhora.cobrable && sumanJusto(leidaAhora.renglones, leida.tarjeta?.total ?: leida.total))
    }

    /** hz:14c40593:D5: para [motivoParaNoSeparar]: los ids de la cuenta de [sesion] y lo que la cola trae de ella. Lanza si no se puede leer. */
    suspend fun filasParaSeparar(venueId: String, sesion: TableSession.Active, leida: OrderDetail?): Pair<List<String>, List<SyncIntentEntity>> {
        val ids = cuentasDe(venueId, sesion.orderId, listOfNotNull(sesion.localOrderId), origenesDelServidor(leida?.tarjeta))
        return ids to (conSusSeparadas(venueId, sesion.orderId) + vivasDe(venueId, ids)).distinctBy { it.id }.sortedBy { it.seq }
    }

    /** hz:14c40593:D5: la separación que va a crear la cuenta [nueva], si todavía no sube. */
    suspend fun separacionEnEspera(venueId: String, nueva: String): SyncIntentEntity? =
        syncOutbox.separacionesQueMencionan(venueId, nueva).firstOrNull {
            it.status == SyncIntentEntity.STATUS_PENDING && parsear(it.payloadJson)?.asJsonObject?.texto("newLocalOrderId") == nueva
        }

    /** hz:14c40593:D5: de qué cuenta se separó una, para [motivoParaNoDeshacer]. [separacion] = su lugar en la cola; `null` si ya subió. */
    class DeDondeSeSeparo(val original: String, val separacion: Long?, val ids: List<String>, val filas: List<SyncIntentEntity>)

    /** `null` = la cuenta de [sesion] no salió de otra: la separación no está en la cola ni la trae [leida]. Lanza si la cola no se puede leer. */
    suspend fun deDondeSeSeparo(venueId: String, sesion: TableSession.Active, leida: OrderDetail?): DeDondeSeSeparo? {
        val separacion = separacionEnEspera(venueId, sesion.orderId)
        val original = separacion?.let { parsear(it.payloadJson)?.asJsonObject?.texto("orderId") } ?: leida?.separadaDe?.orderId ?: return null
        val suyos = listOfNotNull(sesion.localOrderId, leida?.separadaDe?.newLocalOrderId)
        val ids = cuentasDe(venueId, sesion.orderId, suyos, origenesDelServidor(leida?.tarjeta)) + cuentasDe(venueId, original, emptyList(), emptyList())
        return DeDondeSeSeparo(original, separacion?.seq, ids, vivasDe(venueId, ids))
    }

    /** ¿Salió de las colas algo de la cuenta [orderId] desde el [sello]? Un cobro de la pantalla de tarjeta no dice de cuál es: cuenta como suyo. */
    private suspend fun salioAlgoDe(venueId: String, orderId: String, local: String?, sello: Long): Boolean {
        val salieron = salidasDesde(sello).ifEmpty { return false }
        val ids = idsDe(venueId, orderId, listOfNotNull(local))
        return salieron.any { salida ->
            val datos = syncOutbox.leer(venueId, salida)?.payloadJson?.let(::parsear) ?: return@any true
            ids.any { nombra(datos, it) }
        }
    }

    private fun sumanJusto(renglones: List<RenglonDeCuenta>, total: BigDecimal): Boolean =
        renglones.all { it.parteCents != null } && BigDecimal.valueOf(renglones.sumOf { it.parteCents ?: 0L }, 2).compareTo(total) == 0

    /** Lo vivo de la cola que menciona [cuenta] y, si se separó sin red, lo de las cuentas que salieron de ella: con un cobro ahí ya no se deshace. */
    private suspend fun conSusSeparadas(venueId: String, cuenta: String): List<SyncIntentEntity> {
        val suyas = syncOutbox.vivasQueMencionan(venueId, cuenta)
        val nuevas = separacionesPorSubir(cuenta, suyas).mapNotNull { (_, datos) -> datos.texto("newLocalOrderId") }
        return if (nuevas.isEmpty()) suyas else conSeparacionesDe(venueId, listOf(cuenta), suyas + vivasDe(venueId, nuevas))
    }

    /** [filas] con todas las separaciones de [cuentas], también las que ya no están vivas: [cuentaSeparadaDe] ve si alguna no procedió. */
    private suspend fun conSeparacionesDe(venueId: String, cuentas: List<String>, filas: List<SyncIntentEntity>): List<SyncIntentEntity> =
        (filas + cuentas.distinct().flatMap { syncOutbox.separacionesQueMencionan(venueId, it) }).distinctBy { it.id }.sortedBy { it.seq }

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

    /** hz:14c40593:D5 (H41): lo mismo de un efectivo de esta terminal: la cuenta se juntó con otra antes de que llegara, y el cobro sí quedó. */
    suspend fun cobroEnOtraCuenta(venueId: String, orderId: String): CuentaAparte? =
        cuentaAparteDe(orderId, syncOutbox.confirmadasConCuentaAparte(venueId, orderId, SyncIntentTypes.PAY_CASH), SyncIntentTypes.PAY_CASH)

    /**
     * hz:80ad6cb1:D2 (Codex c-plan-b #1, c-r4 #5): las cuentas de las que nació la cuenta de [tarjeta] según el SERVIDOR, sólo si la
     * cuenta aparte la abrió ESTA terminal: el SERVIDOR manda el efectivo tardío de un aparato por la cadena de ese mismo aparato, así
     * que el de esta terminal sólo cae aquí si la cadena es suya.
     */
    fun origenesDelServidor(tarjeta: TarjetaDeLaCuenta?): List<String> =
        tarjeta?.origenes?.takeIf { it.isNotEmpty() && tarjeta.aparatoDeOrigen == syncOutbox.deviceId }.orEmpty()

    /**
     * [origenes]: las cuentas de las que nació [orderId] según el SERVIDOR ([origenesDelServidor] de la última lectura). [mesa] y
     * [abiertaEn] (la hora local de la apertura, [OrderDetail.clientCreatedAt]): si esta terminal la abrió sin red y su apertura sigue
     * sin confirmarse aquí, lo mandado a la apertura puede faltarle. Es ésa si nació a esa misma hora, aunque la hayan movido; en la misma
     * mesa puede serlo, porque el SERVIDOR adopta la que ya estaba (hz:403fe421:D6, Codex r6 #2, r7 #2 y #3).
     */
    suspend fun pendienteDeSubir(
        venueId: String,
        orderId: String,
        otrosIds: List<String> = emptyList(),
        origenes: List<String> = emptyList(),
        mesa: String? = null,
        abiertaEn: String? = null,
    ): String? {
        val sinAcuse = mesa != null && faltaConfirmarSuApertura(venueId, mesa, abiertaEn)
        val cuentas = cuentasDe(venueId, orderId, otrosIds, origenes)
        return pendienteDeSubirEn(cuentas, vivasDe(venueId, cuentas)) ?: CAMBIOS_SIN_SINCRONIZAR.takeIf { sinAcuse }
    }

    /** Se pregunta ANTES de buscar los ids: si el acuse llega en medio, los ids ya traen el local; al revés no la ve nadie (Codex r14 #1). */
    private suspend fun faltaConfirmarSuApertura(venueId: String, mesa: String, abiertaEn: String?): Boolean {
        val naceEn = abiertaEn?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        val sinRed = syncOutbox.vivasQueMencionan(venueId, "localOrderId").filter { it.status == SyncIntentEntity.STATUS_PENDING }
            .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.let { fila to it } }
        return sinRed.any { (apertura, datos) ->
            apertura.type == SyncIntentTypes.OPEN_TABLE && (apertura.createdAt == naceEn || nombra(datos, mesa)) &&
                // Una apertura de la que no cuelga nada no le quita nada a nadie.
                datos.texto("localOrderId")?.let { local -> sinRed.any { (fila, suyo) -> fila.id != apertura.id && nombra(suyo, local) } } == true
        }
    }

    /**
     * ¿Cancelar o fusionar [cuentas] le ganaría a algo sin subir? Las rondas, aperturas y separaciones cuentan sean de la mesa que sean:
     * sin el acuse no se sabe de qué cuenta son (Codex r9 #1). Lo demás (un abono), sólo si es de ellas: el de otra mesa, detenido por su
     * caja, no debe frenar a ésta (r10 #1, r11 #2).
     */
    suspend fun faltaSubirAlgo(venueId: String, cuentas: List<String>): Boolean {
        // Primero la cola y luego los ids: si la apertura se confirma en medio, todavía sale en la cola (Codex r12 #1).
        val porSubir = syncOutbox.porSubir(venueId)
        val ids = cuentas.flatMap { idsDe(venueId, it, emptyList()) }
        return porSubir.any { fila ->
            fila.type == SyncIntentTypes.ADD_ITEMS || fila.type == SyncIntentTypes.OPEN_TABLE || fila.type == SyncIntentTypes.SPLIT_ORDER ||
                ids.any { it in fila.payloadJson }
        }
    }

    /**
     * ¿Hay una ronda de la cuenta [orderId] en la cola? Tras reiniciar la app ya no se puede listar, pero se dice (Codex r11 #3, r12 #3).
     * Si la apertura de [mesa] sigue sin acuse, la ronda va a su nombre (r13): ver [pendienteDeSubir]. Las de [yaVienen] no cuentan: la
     * cuenta ya las trae y sólo falta el acuse (hz:9a3fa1e1:D4).
     */
    suspend fun rondaSinSubir(
        venueId: String,
        orderId: String,
        otrosIds: List<String>,
        mesa: String,
        abiertaEn: String?,
        yaVienen: Set<String> = emptySet(),
    ): Boolean =
        faltaConfirmarSuApertura(venueId, mesa, abiertaEn) ||
            vivasDe(venueId, idsDe(venueId, orderId, otrosIds))
                .any { it.type == SyncIntentTypes.ADD_ITEMS && it.status == SyncIntentEntity.STATUS_PENDING && it.id !in yaVienen }

    /** [rondaSinSubir] de una cuenta que se abrió sin red aquí: todas las suyas van con su id local. */
    suspend fun rondaDeProvisional(venueId: String, cuenta: String): Boolean =
        vivasDe(venueId, listOf(cuenta)).any { it.type == SyncIntentTypes.ADD_ITEMS && it.status == SyncIntentEntity.STATUS_PENDING }

    /**
     * hz:9a3fa1e1:D4: ¿espera en la cola algo que cambia el total de [orderId] y no es una ronda ni efectivo, que ya se dicen aparte (una
     * cortesía, un descuento, un cargo, separar o juntar)?
     */
    suspend fun totalPorCambiar(venueId: String, orderId: String, otrosIds: List<String>): Boolean =
        vivasDe(venueId, idsDe(venueId, orderId, otrosIds)).any {
            it.status == SyncIntentEntity.STATUS_PENDING && it.type !in NO_CAMBIAN_EL_IMPORTE && it.type !in setOf(SyncIntentTypes.ADD_ITEMS, SyncIntentTypes.PAY_CASH)
        }

    /** Cómo está en la cola lo que sigue vivo de la cuenta [orderId], por id: en espera o rechazado. */
    suspend fun estadosEnLaCola(venueId: String, orderId: String, otrosIds: List<String> = emptyList()): Map<String, String> =
        vivasDe(venueId, idsDe(venueId, orderId, otrosIds)).associate { it.id to it.status }

    /**
     * hz:d9cc7052:D2 (Codex r1 #5): ¿esta terminal tiene algo de la cuenta [orderId] que el plano del SERVIDOR quizá no cuenta (una
     * ronda o un cobro en la cola, o un cobro de la pantalla de tarjeta)? Entonces la ventana dice «Cobrar» sin importe.
     *
     * También lo de [aparteDe], la cuenta de la que nació (Codex código r1 #2): su efectivo sin red cae en ésta.
     */
    suspend fun tieneAlgoSinSubir(venueId: String, orderId: String, aparteDe: String? = null): Boolean =
        pendienteDeSubir(venueId, orderId, origenes = listOfNotNull(aparteDe)) != null ||
            colaDePagos?.deLasCuentas(venueId, idsDe(venueId, orderId, emptyList())).orEmpty().isNotEmpty()

    /** hz:80ad6cb1:D2 (paso C): el sello de una lectura de la cuenta que está por salir (ver [efectivoPorConfirmar]). */
    fun sello(): Long = syncOutbox.reloj.sello()

    /**
     * hz:80ad6cb1:D2 (dirección B, Codex c-r3 #1 y c-plan-b #6): espera a que terminen las escrituras de esta terminal que tocan la
     * cuenta [orderId] (una fila a medio escribir todavía no se ve en la cola); las de otra mesa no. `false` si no terminaron a tiempo:
     * quien iba a cobrar no cobra.
     */
    suspend fun esperarEscrituras(
        venueId: String,
        orderId: String,
        otrosIds: List<String> = emptyList(),
        origenes: List<String> = emptyList(),
    ): Boolean = syncOutbox.reloj.esperarEscrituras(cuentasDe(venueId, orderId, otrosIds, origenes))

    /**
     * hz:80ad6cb1:D2 (paso C, la regla única de «Ver cuenta» y «Cobrar»): el efectivo propio que [detalle] (la lectura que salió con el
     * sello [desde]) todavía no cuenta: el de la cuenta que sigue en la cola, o que la cola confirmó cuando la lectura ya había salido
     * ([RelojDeLaCola]), sin cuenta aparte y sin su llave en la lectura ([efectivoPorConfirmarEn]). Sin `tarjeta` (un SERVIDOR viejo,
     * que quizá no manda las llaves; otro sistema) no se calcula: la cuenta se queda como antes (Codex b-r3 #6). Lanza si la cola no se
     * puede leer: quien llama decide (no se pinta un cero que no se sabe).
     */
    suspend fun efectivoPorConfirmar(
        venueId: String,
        orderId: String,
        otrosIds: List<String>,
        desde: Long,
        detalle: OrderDetail,
    ): BigDecimal {
        if (detalle.tarjeta == null) return BigDecimal.ZERO
        val propias = idsDe(venueId, orderId, otrosIds)
        val cuentas = propias + origenesDe(venueId, orderId, origenesDelServidor(detalle.tarjeta))
        val pendientes = vivasDe(venueId, cuentas).filter { it.status == SyncIntentEntity.STATUS_PENDING }.associateBy { it.id }
        // Las que salieron de la cola después del sello, como están ahora; las que la primera lectura vio pendientes, como las vio.
        val salidas = syncOutbox.reloj.salidasDesde(desde).filterNot { it in pendientes }.associateWith { syncOutbox.leer(venueId, it) }
        val ahora: Map<String, SyncIntentEntity?> = pendientes + salidas
        val candidatos = ahora.mapNotNull { (id, fila) -> fila?.let { efectivoDe(cuentas, it) }?.let { id to it } }.toMap()
        val deTarjeta = colaDePagos?.let { cola ->
            // Sólo las propias: un cobro de la pantalla de tarjeta sube a la cuenta que nombra (no se va a la cuenta aparte).
            efectivoDeLaColaDePagosEn(cola.deLasCuentas(venueId, propias), syncOutbox.reloj.salidasDesde(desde), detalle.payments)
        } ?: BigDecimal.ZERO
        return efectivoPorConfirmarEn(candidatos, ahora, detalle.payments, cuentas) + deTarjeta
    }

    /**
     * hz:80ad6cb1:D2 (paso C, dirección A): la foto del dinero propio de la cuenta [orderId] en las colas de esta terminal, para
     * [laLecturaNoTraeDineroPropio]: el efectivo de Mesas que sigue en la cola (también el de las cuentas de las que nació, [origenes],
     * que el SERVIDOR le manda a ésta), más el que salió de la cola desde [desde] y era de esta cuenta, y todo lo de la cola de pagos de la
     * pantalla de tarjeta (efectivo y tarjeta), en cualquier estado. La libreta la pone `DineroDeTarjetaDeLaCuenta.fotoDeLaLibreta`. Lanza si
     * una cola no se puede leer.
     */
    suspend fun fotoDelDinero(
        venueId: String,
        orderId: String,
        otrosIds: List<String>,
        origenes: List<String>,
        desde: Long? = null,
    ): Map<String, DineroPropio> {
        val propias = idsDe(venueId, orderId, otrosIds)
        val cuentas = (propias + origenesDe(venueId, orderId, origenes)).distinct()
        val enLaCola = vivasDe(venueId, cuentas).filter { efectivoDe(cuentas, it) != null }
            .associate { it.id to DineroPropio(llave = it.id, estado = it.status, quieta = false) }
        val salieron = desde?.let { syncOutbox.reloj.salidasDesde(it) }.orEmpty().filterNot { it in enLaCola || RelojDeLaCola.esDePago(it) }
            .mapNotNull { id -> syncOutbox.leer(venueId, id)?.takeIf { efectivoDe(cuentas, it) != null } }
            .associate { it.id to DineroPropio(llave = it.id, estado = it.status, quieta = false) }
        val deTarjeta = colaDePagos?.deLasCuentas(venueId, propias).orEmpty()
            .associate { RelojDeLaCola.idDePago(it.id) to it.comoDineroPropio() }
        return enLaCola + salieron + deTarjeta
    }

    /** Lo que el reloj vio salir de las colas desde el sello [desde] (ver [laLecturaNoTraeDineroPropio]). */
    fun salidasDesde(desde: Long): Set<String> = syncOutbox.reloj.salidasDesde(desde)

    private suspend fun cuentasDe(venueId: String, orderId: String, otrosIds: List<String>, origenes: List<String>): List<String> =
        (idsDe(venueId, orderId, otrosIds) + origenesDe(venueId, orderId, origenes)).distinct()

    /** Los ids de la cuenta [orderId] en las colas: el real, [otrosIds], la llave que dice su lectura ([RelojDeLaCola.nacioCon]) y los de [idsLocalesDe]. */
    private suspend fun idsDe(venueId: String, orderId: String, otrosIds: List<String>): List<String> = (
        listOf(orderId) + otrosIds + listOfNotNull(syncOutbox.reloj.llaveDe(orderId)) +
            idsLocalesDe(orderId, syncOutbox.aperturasConfirmadasConResultado(venueId, orderId))
    ).distinct()

    /**
     * hz:80ad6cb1:D2 (Codex c-r3 #4, c-plan-b #1, c-r5 #3): las cuentas de las que [orderId] salió como cuenta aparte, con sus ids locales:
     * sólo las que dice el SERVIDOR ([delServidor]), que sigue la cadena del aparato que la abrió. El acuse local de una ronda no basta:
     * también dice dónde encontró el SERVIDOR una ronda que la caja separó a otra cuenta, y el efectivo no sigue ese camino (c-r5 #3).
     */
    private suspend fun origenesDe(venueId: String, orderId: String, delServidor: List<String>): List<String> =
        delServidor.filter { it != orderId }.distinct().flatMap { idsDe(venueId, it, emptyList()) }.distinct()

    private suspend fun vivasDe(venueId: String, cuentas: List<String>): List<SyncIntentEntity> =
        cuentas.flatMap { syncOutbox.vivasQueMencionan(venueId, it) }.distinctBy { it.id }
}
