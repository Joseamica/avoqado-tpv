package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail

private val gson = Gson()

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

/** La cuenta que se leyó del SERVIDOR, lista para separarse. */
internal fun OrderDetail.paraSeparar(cobrable: Boolean) = CuentaParaSeparar(
    renglones = items.map { RenglonDeCuenta(it.id, it.productName ?: "Producto", it.quantity, it.parteCents, it.orderPromotionId) },
    sinAjustes = orderDiscounts.isEmpty() && serviceCharges.isEmpty() && discountAmount.signum() == 0 && serviceChargeAmount.signum() == 0 &&
        total.compareTo(subtotal) == 0,
    cobrable = cobrable,
)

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

/** Los productos que se lleva una separación. */
private fun productosDe(datos: JsonObject): Set<String> =
    runCatching { datos.getAsJsonArray("itemRefs").map { it.asString }.toSet() }.getOrNull().orEmpty()

/**
 * hz:14c40593:D5: lo que la cola sabe de una cuenta que se separó sin red. [centavos] = lo que debía al quedar así (`null` si no se sabe); lo
 * que va detrás de la fila [desde] se le suma o se le cobra. [renglones] = los productos con que se quedó (ninguno: no se sabe).
 */
internal class CuentaSeparada(
    val desde: Long,
    val centavos: Long?,
    val sinAjustes: Boolean,
    val esLaOriginal: Boolean,
    val renglones: List<RenglonDeCuenta>,
)

/**
 * De [filas] (la cola en orden, con lo de las cuentas que salieron de ella y con sus separaciones en cualquier estado), cómo quedó [cuenta] tras
 * su última separación que sigue en espera; `null` si no tiene ninguna. La nueva se lleva sus productos y su importe; la original, el resto que
 * dejó ESA separación: ya cuenta las de antes, hayan subido o no. Si justo detrás viene su «Deshacer», la original recupera todo; con algo en
 * medio ese «Deshacer» no se adivina.
 */
internal fun cuentaSeparadaDe(cuenta: String, filas: List<SyncIntentEntity>): CuentaSeparada? {
    val leidas = filas.mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.let { fila to it } }
    val suyas = leidas.filter { (fila, datos) ->
        fila.type == SyncIntentTypes.SPLIT_ORDER && fila.status == SyncIntentEntity.STATUS_PENDING &&
            (datos.texto("orderId") == cuenta || datos.texto("newLocalOrderId") == cuenta)
    }
    val (fila, datos) = suyas.lastOrNull() ?: return null
    val nueva = datos.texto("newLocalOrderId")
    // La versión anterior no guardaba la foto: sin ella no se sabe qué productos se fueron.
    val foto = runCatching { gson.fromJson(datos.get("renglones"), Array<RenglonDeCuenta>::class.java).toList() }.getOrNull().orEmpty()
    val seVan = productosDe(datos)
    val sinAjustes = runCatching { datos.get("sinAjustes").asBoolean }.getOrDefault(false)
    val importe = datos.centavos("importeCents")
    if (nueva == cuenta) return CuentaSeparada(fila.seq, importe, sinAjustes, esLaOriginal = false, foto.filter { it.id in seVan })

    // Una de antes no procedió: sus productos siguen en la original. Si esta foto ya no los traía, ni se fueron luego en otra, su resto está corto.
    val antes = leidas.filter { (otra, d) -> otra.type == SyncIntentTypes.SPLIT_ORDER && otra.seq < fila.seq && d.texto("orderId") == cuenta }
    val restoCorto = antes.any { (otra, d) ->
        val contados = foto.map { it.id } + antes.filter { (p, _) -> p.seq > otra.seq && !p.noSeSeparo }.flatMap { (_, p) -> productosDe(p) }
        otra.noSeSeparo && !contados.containsAll(productosDe(d))
    }
    if (restoCorto) return CuentaSeparada(fila.seq, centavos = null, sinAjustes, esLaOriginal = true, renglones = emptyList())

    val resto = datos.centavos("restoCents").takeIf { suyas.all { (_, d) -> d.centavos("importeCents") != null && d.centavos("restoCents") != null } }
    val siguiente = leidas.firstOrNull { (otra, d) -> otra.seq > fila.seq && (nombra(d, cuenta) || nueva != null && nombra(d, nueva)) }
    val deshecha = siguiente?.takeIf { (otra, d) ->
        otra.status == SyncIntentEntity.STATUS_PENDING && deshaceUnaSeparacion(otra, d) && d.texto("sourceLocalOrderId") == nueva
    } ?: return CuentaSeparada(fila.seq, resto, sinAjustes, esLaOriginal = true, foto.filter { it.id !in seVan })
    val completa = if (resto != null && importe != null) resto + importe else null
    return CuentaSeparada(deshecha.first.seq, completa, sinAjustes, esLaOriginal = true, foto)
}
