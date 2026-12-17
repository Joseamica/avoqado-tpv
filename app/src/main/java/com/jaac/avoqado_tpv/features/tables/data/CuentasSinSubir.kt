package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import java.math.BigDecimal
import java.time.Instant

/** hz:403fe421:D5: una cuenta que esta terminal abrió sin red, con la mesa donde está. */
data class CuentaSinSubir(val tableId: String, val cuenta: OpenCheckSummary)

/**
 * hz:403fe421:D5: las cuentas que esta terminal abrió sin red y todavía no suben, leídas de la cola ([filas], PENDING en orden). Sin
 * esto el plano las pintaba «Libre» y el mesero abría otra. No cuenta la que ya se canceló o se soltó, ni la que ya se cobró completa.
 * [haceMs] = cuánto hace de una hora de ESTA terminal; [horaMs] = la del plano: así el tiempo de la mesa no depende de su reloj.
 */
internal fun cuentasSinSubir(
    filas: List<SyncIntentEntity>,
    rondasDe: (String) -> Map<String, BigDecimal>,
    haceMs: (Long) -> Long,
    horaMs: Long,
): List<CuentaSinSubir> {
    val leidas = filas.mapNotNull { fila -> leer(fila.payloadJson)?.let { fila to it } }
    return leidas.filter { (fila, _) -> fila.type == SyncIntentTypes.OPEN_TABLE }.mapNotNull { (apertura, datos) ->
        val id = datos.texto("localOrderId") ?: return@mapNotNull null
        val suyas = leidas.filter { (_, p) -> p.texto("localOrderId") == id }
        val tipos = suyas.map { (fila, _) -> fila.type }.toSet()
        // Con un abono el SERVIDOR rechaza la cancelación: la mesa sigue ocupada (Codex r1 #4).
        val cancelada = SyncIntentTypes.CANCEL_ORDER in tipos && SyncIntentTypes.PAY_CASH !in tipos
        if (cancelada || SyncIntentTypes.CLEAR_TABLE in tipos) return@mapNotNull null
        val mesa = suyas.lastOrNull { (fila, _) -> fila.type == SyncIntentTypes.MOVE_ORDER }?.second?.texto("targetTableId")
            ?: datos.texto("tableId") ?: return@mapNotNull null
        val saldo = saldoDeCuentaProvisional(id, filas, rondasDe(id)) as? SaldoSinRed.Conocido
        if (saldo != null && saldo.cobrado.signum() > 0 && saldo.porPagar.signum() == 0) return@mapNotNull null
        CuentaSinSubir(
            tableId = mesa,
            cuenta = OpenCheckSummary(
                id = id,
                name = "Abierta sin internet",
                covers = datos.get("covers")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() },
                total = saldo?.porPagar ?: BigDecimal.ZERO,
                itemCount = suyas.filter { (fila, _) -> fila.type == SyncIntentTypes.ADD_ITEMS }.sumOf { (_, p) ->
                    p.get("items")?.takeIf { it.isJsonArray }?.asJsonArray?.sumOf { runCatching { it.asJsonObject.get("quantity").asInt }.getOrDefault(1) } ?: 0
                },
                createdAt = Instant.ofEpochMilli(horaMs - haceMs(apertura.createdAt).coerceAtLeast(0L)).toString(),
                sinSubir = true,
                importeDesconocido = saldo == null,
            ),
        )
    }
}

/**
 * El plano con las [cuentas] de la cola encima. Una que ya se pintaba y ya no está en la cola: si el SERVIDOR la confirmó
 * ([confirmadas], por id local) se queda con su id real, y sin importe porque pudo caer en una cuenta con más consumo (Codex r1 #3),
 * hasta que llegue el plano nuevo; si no (se canceló, se rechazó), se quita.
 */
internal fun List<DiningTable>.conCuentasSinSubir(
    cuentas: List<CuentaSinSubir>,
    confirmadas: Map<String, AperturaConfirmada> = emptyMap(),
    movidas: Map<String, String> = emptyMap(),
): List<DiningTable> {
    val porMesa = cuentas.groupBy({ it.tableId }, { it.cuenta })
    // Si el plano ya la trae, manda dónde la puso: la pudieron mover de mesa (Codex r9 #3).
    val yaEstan = flatMap { it.openOrders }.filter { !it.sinSubir }.map { it.id }.toSet()
    return map { mesa ->
        val suyas = porMesa[mesa.id].orEmpty()
        if (suyas.isEmpty() && mesa.openOrders.none { it.sinSubir }) return@map mesa
        val delSalon = mesa.openOrders.mapNotNull { cuenta ->
            if (!cuenta.sinSubir) return@mapNotNull cuenta
            confirmadas[cuenta.id]?.takeIf { it.orderId !in yaEstan }?.let {
                cuenta.copy(id = it.orderId, orderNumber = it.orderNumber.orEmpty(), version = it.version ?: 1, name = null, sinSubir = false, importeDesconocido = true)
            }
        }
        mesa.copy(openOrders = (delSalon + suyas).distinctBy { it.id })
    }.conMovidasSinSubir(movidas)
}

/**
 * hz:ad478f92:D3: las cuentas con folio que esta terminal movió sin red y no han subido ([movidas]: cuenta → mesa destino) se pintan
 * ya en la mesa destino, y la de origen queda libre si no le queda otra. Sólo una cuenta que el plano trae y a una mesa que el plano
 * trae: no se inventa ninguna. Al subir (o rechazarse) el movimiento, el plano del SERVIDOR vuelve a mandar.
 */
private fun List<DiningTable>.conMovidasSinSubir(movidas: Map<String, String>): List<DiningTable> {
    if (movidas.isEmpty()) return this
    val mesas = map { it.id }.toSet()
    val van = flatMap { mesa ->
        mesa.openOrders.filter { !it.sinSubir && movidas[it.id].let { destino -> destino != null && destino != mesa.id && destino in mesas } }
    }.associateBy { it.id }
    if (van.isEmpty()) return this
    return map { mesa ->
        val quedan = mesa.openOrders.filter { it.id !in van }
        val llegan = van.values.filter { movidas[it.id] == mesa.id }
        if (quedan.size == mesa.openOrders.size && llegan.isEmpty()) return@map mesa
        mesa.copy(openOrders = quedan + llegan, currentOrder = mesa.currentOrder?.takeIf { it.id !in van })
    }
}

/**
 * hz:ad478f92:D3: a qué mesa va cada cuenta con folio del SERVIDOR que esta terminal movió sin red ([filas] = la cola PENDING, en
 * orden): cuenta → mesa destino, y el último movimiento manda. Las que se abrieron sin red las mueve [cuentasSinSubir]; si su
 * apertura ya subió, su id real viene en [idReal] (id local → id del SERVIDOR).
 */
internal fun movimientosSinSubir(filas: List<SyncIntentEntity>, idReal: Map<String, String> = emptyMap()): Map<String, String> =
    filas.filter { it.type == SyncIntentTypes.MOVE_ORDER }.mapNotNull { fila ->
        val datos = leer(fila.payloadJson) ?: return@mapNotNull null
        val cuenta = datos.texto("orderId") ?: datos.texto("localOrderId")?.let(idReal::get) ?: return@mapNotNull null
        val destino = datos.texto("targetTableId") ?: return@mapNotNull null
        cuenta to destino
    }.toMap()

/** hz:ad478f92:D3 (Codex r1 #1): ¿la cola ([filas], PENDING) tiene un movimiento que saca una cuenta de [tableId]? */
internal fun salioDeLaMesaSinSubir(filas: List<SyncIntentEntity>, tableId: String): Boolean =
    filas.any { it.type == SyncIntentTypes.MOVE_ORDER && leer(it.payloadJson)?.texto("fromTableId") == tableId }

private fun leer(json: String): JsonObject? = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()

private fun JsonObject.texto(clave: String): String? = get(clave)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
