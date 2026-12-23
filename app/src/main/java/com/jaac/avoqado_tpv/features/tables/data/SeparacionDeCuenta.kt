package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes

/**
 * hz:14c40593:D5: un producto de la cuenta como lo enseña la hoja «Separar cuenta». [parteCents] = lo que le toca del total, con su parte
 * del descuento y del servicio: lo reparte el SERVIDOR (`null` si no se puede repartir). [combo] = los que se van juntos. Así se guarda en
 * la cola (`renglones`): cambiar el nombre de un campo deja sin leer lo que guardó la versión anterior.
 */
data class RenglonDeCuenta(val id: String, val nombre: String, val cantidad: Int, val parteCents: Long?, val combo: String? = null)

/**
 * hz:14c40593:D5: la cuenta tal como está antes de separarla. [sinAjustes] = sin descuentos, cargos ni IVA aparte. [cobrable] = se sabe
 * cuánto debe cada parte: si no, se separa igual, pero las dos esperan a la conexión para cobrarse.
 */
data class CuentaParaSeparar(val renglones: List<RenglonDeCuenta>, val sinAjustes: Boolean, val cobrable: Boolean)

/** De [filas] (la cola, en orden), las que separan la cuenta [original] o deshacen una separación suya y todavía no suben, con sus datos. */
internal fun separacionesPorSubir(original: String, filas: List<SyncIntentEntity>): List<Pair<SyncIntentEntity, JsonObject>> =
    filas.filter { it.status == SyncIntentEntity.STATUS_PENDING }
        .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.let { fila to it } }
        .filter { (fila, datos) -> datos.texto("orderId") == original && (fila.type == SyncIntentTypes.SPLIT_ORDER || deshaceUnaSeparacion(fila, datos)) }

/** «Deshacer» una separación es una fusión con esta marca: la cuenta nueva regresa a la original. */
internal fun deshaceUnaSeparacion(fila: SyncIntentEntity, datos: JsonObject): Boolean =
    fila.type == SyncIntentTypes.MERGE_ORDERS && datos.get("deshacerSeparacion")?.takeIf { it.isJsonPrimitive }?.asBoolean == true

/** ¿Esta separación no procedió? El SERVIDOR la rechazó, aunque ya esté marcada como resuelta: la cuenta que iba a nacer no existe. */
internal val SyncIntentEntity.noSeSeparo: Boolean
    get() = type == SyncIntentTypes.SPLIT_ORDER && status != SyncIntentEntity.STATUS_PENDING && status != SyncIntentEntity.STATUS_ACKED
