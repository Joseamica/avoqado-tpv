package com.jaac.avoqado_tpv.features.tables.data

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeExtrasEnviados
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail

private val gson = Gson()

/**
 * hz:14c40593:D5: un producto de la cuenta como lo enseña la hoja «Separar cuenta». [parteCents] = lo que le toca del total, con su parte
 * del descuento y del servicio: lo reparte el SERVIDOR (`null` si no se puede repartir). [combo] = los que se van juntos. Así se guarda en
 * la cola (`renglones`): cambiar el nombre de un campo deja sin leer lo que guardó la versión anterior. [extras] como se leen («Fresa, 2x
 * Nuez»), para distinguir dos iguales cuando ya no hay lectura del SERVIDOR; `null` si no tiene o si lo guardó una versión anterior.
 */
data class RenglonDeCuenta(
    val id: String,
    val nombre: String,
    val cantidad: Int,
    val parteCents: Long?,
    val combo: String? = null,
    val extras: String? = null,
)

/**
 * hz:14c40593:D5: la cuenta tal como está antes de separarla. [sinAjustes] = sin cargos, IVA aparte ni más descuentos que los de UN solo
 * producto (hz:2eb4740a:D13), que no cambian lo que se le agregue. [cobrable] = se sabe cuánto debe cada parte: si no, se separa igual,
 * pero las dos esperan a la conexión para cobrarse. [version] = la de la lectura del SERVIDOR de la que salen esos importes.
 */
data class CuentaParaSeparar(val renglones: List<RenglonDeCuenta>, val sinAjustes: Boolean, val cobrable: Boolean, val version: Int? = null)

/** La cuenta que se leyó del SERVIDOR, lista para separarse. */
internal fun OrderDetail.paraSeparar(cobrable: Boolean) = CuentaParaSeparar(
    renglones = items.map {
        RenglonDeCuenta(it.id, it.productName ?: "Producto", it.quantity, it.parteCents, it.orderPromotionId, etiquetaDeExtrasEnviados(it.modifiers))
    },
    sinAjustes = orderDiscounts.all { it.itemId != null } && orderDiscounts.sumOf { it.amount }.compareTo(discountAmount) == 0 &&
        serviceCharges.isEmpty() && serviceChargeAmount.signum() == 0 && total.compareTo(subtotal - discountAmount) == 0,
    cobrable = cobrable,
    version = version,
)

/** De [filas] (la cola, en orden), las que separan la cuenta [original] o deshacen una separación suya y todavía no suben, con sus datos. */
internal fun separacionesPorSubir(original: String, filas: List<SyncIntentEntity>): List<Pair<SyncIntentEntity, JsonObject>> =
    filas.filter { it.status == SyncIntentEntity.STATUS_PENDING }
        .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.let { fila to it } }
        .filter { (fila, datos) -> datos.texto("orderId") == original && (fila.type == SyncIntentTypes.SPLIT_ORDER || deshaceUnaSeparacion(fila, datos)) }

/** «Deshacer» una separación es una fusión con esta marca: la cuenta nueva regresa a la original. */
internal fun deshaceUnaSeparacion(fila: SyncIntentEntity, datos: JsonObject): Boolean =
    fila.type == SyncIntentTypes.MERGE_ORDERS && datos.get("deshacerSeparacion")?.takeIf { it.isJsonPrimitive }?.asBoolean == true

/** ¿[filas] es sólo separar, y deshacer algo que se separó en ellas mismas? Eso ya está en la foto y en el importe con que quedó la cuenta. */
internal fun soloSeparan(filas: List<Pair<SyncIntentEntity, JsonObject>>): Boolean {
    val nuevas = filas.filter { (fila, _) -> fila.type == SyncIntentTypes.SPLIT_ORDER }.map { (_, datos) -> datos.texto("newLocalOrderId") }
    return filas.all { (fila, datos) ->
        fila.type == SyncIntentTypes.SPLIT_ORDER || (deshaceUnaSeparacion(fila, datos) && datos.texto("sourceLocalOrderId") in nuevas)
    }
}

/** ¿Esta separación no procedió? El SERVIDOR la rechazó, aunque ya esté marcada como resuelta: la cuenta que iba a nacer no existe. */
internal val SyncIntentEntity.noSeSeparo: Boolean
    get() = type == SyncIntentTypes.SPLIT_ORDER && status != SyncIntentEntity.STATUS_PENDING && status != SyncIntentEntity.STATUS_ACKED

/** Los productos que se lleva una separación. */
private fun productosDe(datos: JsonObject): Set<String> =
    runCatching { datos.getAsJsonArray("itemRefs").map { it.asString }.toSet() }.getOrNull().orEmpty()

/**
 * hz:14c40593:D5: lo que la cola sabe de una cuenta que se separó sin red. [centavos] = lo que debía al quedar así (`null` si no se sabe); lo
 * que va detrás de la fila [desde] se le suma o se le cobra. [renglones] = los productos con que se quedó (ninguno: no se sabe). [version] = la
 * de la lectura de la que salió ese importe; la cuenta nueva no tiene: el SERVIDOR todavía no la conoce.
 */
internal class CuentaSeparada(
    val desde: Long,
    val centavos: Long?,
    val sinAjustes: Boolean,
    val esLaOriginal: Boolean,
    val renglones: List<RenglonDeCuenta>,
    val version: Int? = null,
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

    val version = runCatching { datos.get("versionLeida").asInt }.getOrNull()
    val resto = datos.centavos("restoCents").takeIf { suyas.all { (_, d) -> d.centavos("importeCents") != null && d.centavos("restoCents") != null } }
    val siguiente = leidas.firstOrNull { (otra, d) -> otra.seq > fila.seq && (nombra(d, cuenta) || nueva != null && nombra(d, nueva)) }
    val deshecha = siguiente?.takeIf { (otra, d) ->
        otra.status == SyncIntentEntity.STATUS_PENDING && deshaceUnaSeparacion(otra, d) && d.texto("sourceLocalOrderId") == nueva
    } ?: return CuentaSeparada(fila.seq, resto, sinAjustes, esLaOriginal = true, foto.filter { it.id !in seVan }, version)
    val completa = if (resto != null && importe != null) resto + importe else null
    return CuentaSeparada(deshecha.first.seq, completa, sinAjustes, esLaOriginal = true, foto, version)
}

internal const val SEPARAR_SIN_LEER_LA_COLA = "No se pudo revisar si esta mesa tiene cambios sin sincronizar. Intenta de nuevo."
internal const val SEPARAR_CON_COBRO = "Esta cuenta ya tiene un cobro registrado: ya no se puede separar."
internal const val SEPARAR_CON_RONDA_EN_CAMINO = "Espera a que termine de enviarse la ronda e intenta otra vez"
internal const val SEPARAR_SIN_ENVIAR = "Envía o quita los productos pendientes antes de dividir"
internal const val SEPARAR_CON_CAMBIOS = "Esta mesa tiene cambios sin sincronizar: sepárala cuando se sincronicen."

private fun deOtroMesero(mesaDe: String) = "Mesa de $mesaDe: tu puesto no puede separar mesas de otro mesero."

private fun lasQueNombran(ids: Collection<String>, filas: List<SyncIntentEntity>?): List<Pair<SyncIntentEntity, JsonObject>> =
    filas.orEmpty().mapNotNull { fila ->
        parsear(fila.payloadJson)?.asJsonObject?.takeIf { datos -> ids.any { nombra(datos, it) } }?.let { fila to it }
    }

/**
 * hz:14c40593:D5: por qué [cuenta] no se separa ahora; `null` = se puede. Lo dice igual el chip de «Cobrar» y el menú de «Ver cuenta», antes de
 * abrir la hoja. [filas] = lo de la cola, con cualquiera de sus [ids] (`null` = no se pudo leer); sus propias separaciones no la frenan.
 * [mesaDe] = de quién es, si esta persona no la puede tocar. [conCobro] = un abono, un cobro en curso o una tarjeta de esta terminal por
 * subir. [delServidor] = su razón, si la cuenta tiene algo que no sabe repartir.
 */
internal fun motivoParaNoSeparar(
    cuenta: String,
    ids: Collection<String>,
    filas: List<SyncIntentEntity>?,
    mesaDe: String?,
    conCobro: Boolean,
    rondaEnCamino: Boolean,
    sinEnviar: Boolean,
    provisional: Boolean,
    delServidor: String?,
): String? {
    if (mesaDe != null) return deOtroMesero(mesaDe)
    val suyas = lasQueNombran(ids, filas)
    val pendientes = suyas.filter { (fila, _) -> fila.status == SyncIntentEntity.STATUS_PENDING }
    return when {
        filas == null -> SEPARAR_SIN_LEER_LA_COLA
        conCobro || suyas.any { (fila, _) -> fila.type == SyncIntentTypes.PAY_CASH } -> SEPARAR_CON_COBRO
        rondaEnCamino -> SEPARAR_CON_RONDA_EN_CAMINO
        sinEnviar -> SEPARAR_SIN_ENVIAR
        provisional || !soloSeparan(pendientes) ||
            pendientes.any { (fila, _) -> fila.seq > (cuentaSeparadaDe(cuenta, filas)?.desde ?: 0L) } -> SEPARAR_CON_CAMBIOS
        else -> delServidor?.takeIf { it.isNotBlank() }
    }
}

internal const val DESHACER_CON_COBRO = "Ya se cobró después de separar: esta separación ya no se puede deshacer."
internal const val DESHACER_CON_CAMBIOS = "Hubo cambios después de separar: para deshacer, espera a que se sincronicen."
internal const val DESHACER_SIN_RED = "Esta separación ya se sincronizó: para deshacer hace falta internet."
internal const val DESHACER_SIN_ENVIAR = "Envía o quita los productos pendientes antes de deshacer"

/** El «no» del SERVIDOR (`SEPARACION_CAMBIO`) con las palabras de aquí: el suyo manda a «Fusionar cuentas», que en la terminal no existe. */
internal const val DESHACER_CAMBIO = "La cuenta cambió después de separar. Para unirlas usa «Juntar cuentas»: se quedan los importes de ahora."

/**
 * hz:14c40593:D5: por qué una separación no se deshace ahora; `null` = se puede. [filas] = lo de la cola con cualquiera de los [ids] de las DOS
 * cuentas (`null` = no se pudo leer) y [separacion] = el lugar en la cola de la que las separó, si todavía no sube: detrás de ella no puede ir
 * nada de ninguna. [conCobro] = un abono, un cobro en curso o una tarjeta de esta terminal por subir, de cualquiera de las dos. Lo demás, como en
 * [motivoParaNoSeparar]. La que ya subió pide además internet: eso cambia solo y lo dice la pantalla ([DESHACER_SIN_RED]).
 */
internal fun motivoParaNoDeshacer(
    ids: Collection<String>,
    filas: List<SyncIntentEntity>?,
    separacion: Long?,
    mesaDe: String?,
    conCobro: Boolean,
    rondaEnCamino: Boolean,
    sinEnviar: Boolean,
    delServidor: String?,
): String? {
    if (mesaDe != null) return deOtroMesero(mesaDe)
    val suyas = lasQueNombran(ids, filas).map { (fila, _) -> fila }
    return when {
        filas == null -> SEPARAR_SIN_LEER_LA_COLA
        conCobro || suyas.any { it.type == SyncIntentTypes.PAY_CASH } -> DESHACER_CON_COBRO
        rondaEnCamino -> SEPARAR_CON_RONDA_EN_CAMINO
        sinEnviar -> DESHACER_SIN_ENVIAR
        suyas.any { it.status == SyncIntentEntity.STATUS_PENDING && it.type != SyncIntentTypes.CLEAR_TABLE && it.seq > (separacion ?: 0L) } ->
            DESHACER_CON_CAMBIOS
        else -> delServidor?.takeIf { it.isNotBlank() }
    }
}
