package com.jaac.avoqado_tpv.features.tables.data

import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.CuentaSaliendo
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import java.math.BigDecimal
import java.time.Instant

/** Cómo se llama en el plano la que no tiene nombre. */
internal const val ABIERTA_SIN_INTERNET = "Abierta sin internet"

/**
 * hz:403fe421:D5: una cuenta que esta terminal abrió sin red, con la mesa donde está. Desde hz:14c40593:D5 también las dos de una separación sin
 * red: la nueva y la original, que ya está en el plano (no es `sinSubir`) y sólo se corrige; [cerrada] = la original ya no se debe.
 */
data class CuentaSinSubir(val tableId: String, val cuenta: OpenCheckSummary, val cerrada: Boolean = false)

/**
 * hz:403fe421:D5: las cuentas que esta terminal abrió sin red y todavía no suben, leídas de la cola ([filas], en orden). Sin
 * esto el plano las pintaba «Libre» y el mesero abría otra. No cuenta la que ya se canceló o se soltó, ni la que ya se cobró completa.
 * [haceMs] = cuánto hace de una hora de ESTA terminal; [horaMs] = la del plano: así el tiempo de la mesa no depende de su reloj.
 *
 * hz:14c40593:D5: también las que nacieron de separar otra (menos la que ya se deshizo o se juntó) y las originales, con lo que les quedó. Lo que
 * ya no está PENDING sólo dice si una separación no procedió ([cuentaSeparadaDe]).
 */
internal fun cuentasSinSubir(
    filas: List<SyncIntentEntity>,
    haceMs: (Long) -> Long,
    horaMs: Long,
): List<CuentaSinSubir> {
    val leidas = filas.filter { it.status == SyncIntentEntity.STATUS_PENDING }
        .mapNotNull { fila -> parsear(fila.payloadJson)?.asJsonObject?.let { fila to it } }
    val cuentas = leidas.flatMap { (fila, datos) ->
        val ids = when (fila.type) {
            SyncIntentTypes.OPEN_TABLE -> listOf(datos.texto("localOrderId"))
            SyncIntentTypes.SPLIT_ORDER -> listOf(datos.texto("newLocalOrderId"), datos.texto("orderId"))
            else -> emptyList()
        }
        ids.filterNotNull().map { Triple(it, fila, datos) }
    }.distinctBy { (id, _, _) -> id }
    return cuentas.mapNotNull { (id, nace, datos) ->
        val esLaOriginal = nace.type == SyncIntentTypes.SPLIT_ORDER && datos.texto("orderId") == id
        val suyas = leidas.filter { (_, p) -> p.texto(if (esLaOriginal) "orderId" else "localOrderId") == id }
        val tipos = suyas.map { (fila, _) -> fila.type }.toSet()
        // Con un abono el SERVIDOR rechaza la cancelación: la mesa sigue ocupada (Codex r1 #4).
        val cancelada = SyncIntentTypes.CANCEL_ORDER in tipos && SyncIntentTypes.PAY_CASH !in tipos
        val saldo = saldoDeCuentaProvisional(id, filas) as? SaldoSinRed.Conocido
        val cobrada = saldo != null && saldo.cobrado.signum() > 0 && saldo.porPagar.signum() == 0
        // La nueva regresó a la original o se juntó con otra.
        val yaNoEsta = nace.type == SyncIntentTypes.SPLIT_ORDER && leidas.any { (_, p) -> p.texto("sourceLocalOrderId") == id }
        val cerrada = cancelada || cobrada || yaNoEsta || SyncIntentTypes.CLEAR_TABLE in tipos
        if (cerrada && !esLaOriginal) return@mapNotNull null
        // En la mesa donde se abrió: si se movió, la pinta [conTraslados] (hz:ad478f92:D3), que también cuida la mesa de donde salió. La
        // original se corrige donde la traiga el plano.
        val mesa = datos.texto("tableId") ?: if (esLaOriginal) "" else return@mapNotNull null
        val productos = cuentaSeparadaDe(id, filas)?.renglones.orEmpty().sumOf { it.cantidad }
        CuentaSinSubir(
            tableId = mesa,
            cuenta = OpenCheckSummary(
                id = id,
                // El último que le pusieron: el de «Nombre y personas» también espera en la cola.
                name = suyas.mapNotNull { (fila, p) -> p.texto(if (fila.type == SyncIntentTypes.UPDATE_DETAILS) "name" else "customerName") }
                    .lastOrNull()?.ifBlank { null } ?: ABIERTA_SIN_INTERNET.takeIf { nace.type == SyncIntentTypes.OPEN_TABLE },
                covers = suyas.mapNotNull { (_, p) -> p.get("covers")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } }.lastOrNull(),
                total = saldo?.porPagar ?: BigDecimal.ZERO,
                saldo = saldo?.let { SaldoDeLaCuenta(total = it.rondas, pagado = it.cobrado, restante = it.porPagar) },
                itemCount = productos + suyas.filter { (fila, _) -> fila.type == SyncIntentTypes.ADD_ITEMS }.sumOf { (_, p) ->
                    p.get("items")?.takeIf { it.isJsonArray }?.asJsonArray?.sumOf { runCatching { it.asJsonObject.get("quantity").asInt }.getOrDefault(1) } ?: 0
                },
                createdAt = Instant.ofEpochMilli(horaMs - haceMs(nace.createdAt).coerceAtLeast(0L)).toString(),
                sinSubir = !esLaOriginal,
                importeDesconocido = saldo == null,
            ),
            cerrada = cerrada,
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
): List<DiningTable> {
    val (nuevas, originales) = cuentas.partition { it.cuenta.sinSubir }
    val porMesa = nuevas.groupBy({ it.tableId }, { it.cuenta })
    val restos = originales.associateBy { it.cuenta.id }
    // Si el plano ya la trae, manda dónde la puso: la pudieron mover de mesa (Codex r9 #3).
    val yaEstan = flatMap { it.openOrders }.filter { !it.sinSubir }.map { it.id }.toSet()
    return map { delPlano ->
        val mesa = delPlano.conLoQueLeQuedo(restos)
        val suyas = porMesa[mesa.id].orEmpty()
        if (suyas.isEmpty() && mesa.openOrders.none { it.sinSubir }) return@map mesa
        val delSalon = mesa.openOrders.mapNotNull { cuenta ->
            if (!cuenta.sinSubir) return@mapNotNull cuenta
            confirmadas[cuenta.id]?.takeIf { it.orderId !in yaEstan }?.let {
                cuenta.copy(id = it.orderId, orderNumber = it.orderNumber.orEmpty(), version = it.version ?: 1, name = cuenta.name.takeIf { n -> n != ABIERTA_SIN_INTERNET }, saldo = null, sinSubir = false, importeDesconocido = true)
            }
        }
        mesa.copy(openOrders = (delSalon + suyas).distinctBy { it.id })
    }
}

/** hz:9a3fa1e1:D4: marca las [cuentas] a las que les falta subir algo de esta terminal: con «$0.00» parecía que la ronda se perdió. */
internal fun List<DiningTable>.conLoQueFaltaSubir(cuentas: Set<String>): List<DiningTable> =
    if (cuentas.isEmpty()) this
    else map { mesa -> mesa.copy(openOrders = mesa.openOrders.map { if (it.id in cuentas) it.copy(faltaSubir = true) else it }) }

/**
 * hz:14c40593:D5: la cuenta que se separó sin red dice lo que le quedó (o «Actualizando…» si no se sabe) en vez del total de cuando se pidió el
 * plano, esté en la mesa que esté. Ya cobrada o cancelada, sale de la mesa, también del puntero.
 */
private fun DiningTable.conLoQueLeQuedo(restos: Map<String, CuentaSinSubir>): DiningTable {
    if (openOrders.none { it.id in restos }) return this
    return copy(
        currentOrder = currentOrder?.takeIf { restos[it.id]?.cerrada != true },
        openOrders = openOrders.filter { restos[it.id]?.cerrada != true }.map { cuenta ->
            val resto = restos[cuenta.id]?.cuenta ?: return@map cuenta
            cuenta.copy(total = resto.total, itemCount = resto.itemCount, saldo = resto.saldo, importeDesconocido = resto.importeDesconocido)
        },
    )
}

/**
 * hz:ad478f92:D3 (recorrido en la PAX, 17-dic): el plano con las cuentas que esta terminal abrió CON red después de pedirlo ([abiertas]:
 * mesa → cuenta). Sin red, lo que se ve es el último plano guardado, de antes de abrirlas: la mesa salía libre (se le podía abrir otra
 * cuenta) y un movimiento sin red de esa cuenta no sabía de qué mesa salió. Una cuenta que el plano ya trae en alguna mesa se deja donde
 * él dice, y no se inventa una mesa que el plano no trae.
 */
internal fun List<DiningTable>.conAbiertasConRed(abiertas: List<Pair<String, OpenCheckSummary>>): List<DiningTable> {
    val yaEstan = flatMap { it.openOrders }.map { it.id }.toSet()
    val porMesa = abiertas.filter { (_, cuenta) -> cuenta.id !in yaEstan }.groupBy({ it.first }, { it.second })
    if (porMesa.isEmpty()) return this
    return map { mesa -> porMesa[mesa.id]?.let { mesa.copy(openOrders = (mesa.openOrders + it).distinctBy { c -> c.id }) } ?: mesa }
}

/**
 * hz:ad478f92:D3: una cuenta que esta terminal movió de mesa y el SERVIDOR no ha confirmado. [hacia] = las mesas a las que se movió,
 * en orden: la última es donde se ve. [actualizando] = ya subió o se rechazó, y falta el plano que lo diga.
 */
data class Traslado(val cuenta: String, val hacia: List<String>, val actualizando: Boolean = false, val local: String? = null) {
    /** La misma cuenta antes y después de que suba su apertura sin red ([local] = su id local, si ya tiene el real). */
    val clave: String get() = local ?: cuenta
}

/**
 * hz:ad478f92:D3: los movimientos de mesa de la cola ([filas] = PENDING, en orden), uno por cuenta. Una que se abrió sin red va por su
 * id local, o por el real si su apertura ya subió ([idReal]: id local → id del SERVIDOR).
 */
internal fun trasladosSinSubir(filas: List<SyncIntentEntity>, idReal: Map<String, String> = emptyMap()): List<Traslado> =
    filas.filter { it.type == SyncIntentTypes.MOVE_ORDER }.mapNotNull { fila ->
        val datos = parsear(fila.payloadJson)?.asJsonObject ?: return@mapNotNull null
        val local = datos.texto("localOrderId")
        val cuenta = datos.texto("orderId") ?: local?.let { idReal[it] ?: it } ?: return@mapNotNull null
        Traslado(cuenta, listOf(datos.texto("targetTableId") ?: return@mapNotNull null), local = local?.takeIf { idReal[it] == cuenta })
    }.groupBy { it.cuenta }.map { (cuenta, ts) -> Traslado(cuenta, ts.flatMap { it.hacia }, local = ts.firstNotNullOfOrNull { it.local }) }

/**
 * hz:ad478f92:D3: cada cuenta de [traslados] se ve en su última mesa, y la mesa de donde salió (la que dice el plano: así no importa
 * qué creía la pantalla) y las intermedias quedan ocupadas con [DiningTable.saliendo] hasta que el SERVIDOR lo confirme: si se
 * rechaza, la cuenta sigue ahí, y abrir otra en esa mesa mezclaba dos grupos (Codex Astra). Se calcula siempre sobre el plano sin
 * traslados. Sólo una cuenta que el plano trae y a una mesa que el plano trae: no se inventa ninguna.
 */
internal fun List<DiningTable>.conTraslados(traslados: List<Traslado>): List<DiningTable> {
    val mesas = associateBy { it.id }
    val donde = flatMap { mesa -> mesa.openOrders.map { it.id to (mesa.id to it) } }.toMap()
    // Una por cuenta, la que se encontró en el plano: la cuenta se busca también por su id local (si su apertura subió entre dos
    // lecturas de la cola, el plano la trae con el local y el traslado ya con el real, Codex B r1 H2), y lo que espera plano y lo que
    // sigue en la cola se juntan aunque uno venga por el id local y otro por el real (B r2 #1). [traslados] va de lo más viejo (lo que
    // espera plano) a lo que sigue en la cola: manda el último destino (B r1 H1). Lo que espera plano desde antes de que subiera la
    // apertura sólo trae el id local; si el plano ya la trae con el real, lo da otro traslado de la misma cuenta (B r3 #1).
    val real = traslados.mapNotNull { t -> t.local?.let { it to t.cuenta } }.toMap()
    val porCuenta = traslados.mapNotNull { t ->
        (donde[t.cuenta] ?: real[t.cuenta]?.let { donde[it] } ?: t.local?.let { donde[it] })?.let { it to t }
    }
        .groupBy({ it.first }, { it.second })
    // cuenta → (si espera plano, la cuenta, a dónde) y qué mesas esperan
    val van = porCuenta.mapNotNull { (encontrada, ts) ->
        val (origen, cuenta) = encontrada
        val hacia = ts.flatMap { it.hacia }
        val destino = hacia.lastOrNull()?.takeIf { it in mesas } ?: return@mapNotNull null
        val esperan = (listOf(origen) + hacia.dropLast(1)).filter { it != destino && it in mesas }.distinct()
        if (destino == origen && esperan.isEmpty()) return@mapNotNull null
        Triple(ts.all { it.actualizando }, cuenta, destino) to esperan
    }
    if (van.isEmpty()) return this
    val ids = van.map { (mueve, _) -> mueve.second.id }.toSet()
    return map { mesa ->
        val llegan = van.filter { (mueve, _) -> mueve.third == mesa.id }.map { (mueve, _) -> mueve.second }
        val salen = van.filter { (_, esperan) -> mesa.id in esperan }.map { (mueve, _) ->
            val (actualizando, cuenta, destino) = mueve
            CuentaSaliendo(cuenta, destinoId = destino, destinoNumero = mesas.getValue(destino).number, actualizando = actualizando)
        }
        val quedan = mesa.openOrders.filter { it.id !in ids }
        if (llegan.isEmpty() && salen.isEmpty() && quedan.size == mesa.openOrders.size) return@map mesa
        mesa.copy(
            openOrders = quedan + llegan,
            currentOrder = mesa.currentOrder?.takeIf { it.id !in ids },
            saliendo = salen.takeIf { it.isNotEmpty() },
        )
    }
}
