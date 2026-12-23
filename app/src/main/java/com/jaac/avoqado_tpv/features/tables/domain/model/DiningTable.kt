package com.jaac.avoqado_tpv.features.tables.domain.model

import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.ordenDeMesas
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Mesa con su estado en vivo — espejo EXACTO por campo de `TableStatusResponse`
 * (avoqado-server `src/services/tpv/table.tpv.service.ts::getTablesWithStatus`),
 * lo que `GET /tpv/venues/{venueId}/tables` devuelve envuelto en `{ success, data }`.
 *
 * Verificado contra el server 2026-07-28 (Plan C Task 2). A diferencia del
 * `DiningTable` de `avoqado-android` (que mira `/mobile`, con `settings`/`viewer`
 * de propiedad de mesa en el sobre), `/tpv`'s `tableController.getTables` NO manda
 * esos dos campos — `table.tpv.controller.ts::getTables` solo hace
 * `{ success: true, data: tables }`. Si una tarea futura los agrega ahí, esta
 * clase no necesita cambiar (son campos del SOBRE, no de la mesa).
 */
data class DiningTable(
    val id: String,
    val number: String,
    val capacity: Int = 2,
    /** Coordenadas normalizadas 0–1 del plano del venue. Null = mesa sin posicionar. */
    val positionX: Float? = null,
    val positionY: Float? = null,
    /** SQUARE | ROUND | RECTANGLE (Prisma `TableShape`). */
    val shape: String = "SQUARE",
    val rotation: Int = 0,
    /** AVAILABLE | OCCUPIED | RESERVED | CLEANING (Prisma `TableStatus`). */
    val status: String = "AVAILABLE",
    val areaId: String? = null,
    val areaName: String? = null,
    /** El orden que el DUEÑO le dio al área en el plano. `null` = no se lo ha dado, o un SERVIDOR viejo. */
    val areaSortOrder: Int? = null,
    /** La forma del área en el editor: WIDE | SQUARE | TALL (ver `cuadricula`). `null` = WIDE. */
    val areaFloorShape: String? = null,
    /** El tamaño que le dio el DUEÑO, 0–1 de cada eje de su área. `null` = el automático. Aquí sólo dice si la larga va parada o acostada. */
    val width: Float? = null,
    val height: Float? = null,
    /** Cuenta "principal" denormalizada de la mesa — la que apunta `Table.currentOrderId`. */
    val currentOrder: TableOrder? = null,
    /**
     * Multi-cheque (Square's separate checks): TODAS las cuentas abiertas de la
     * mesa, no solo `currentOrder`. Aditivo — additivo: un cliente viejo que solo
     * lee `currentOrder` no se rompe si esto llega vacío.
     */
    val openOrders: List<OpenCheckSummary> = emptyList(),
    /**
     * hz:cf2c4372:D5: lugar de barra (`Table.isTabSlot`, lo manda el plano del SERVIDOR). Nunca es destino de «Mover mesa»: el SERVIDOR lo
     * rechaza (TAB_SLOT_NOT_ALLOWED). `Boolean` primitivo: Gson deja `false` si un SERVIDOR viejo no lo manda.
     */
    val isTabSlot: Boolean = false,
    /**
     * hz:ad478f92:D3: cuentas que esta terminal movió de aquí a otra mesa y el SERVIDOR todavía no confirma. La mesa sigue ocupada
     * hasta que llegue un plano que lo diga: si el movimiento se rechaza, la cuenta sigue aquí. Nunca viene del SERVIDOR (por eso
     * puede ser `null`: Gson no usa los valores por default).
     */
    val saliendo: List<CuentaSaliendo>? = null,
) {
    /** hz:ad478f92:D3: ver [saliendo]. */
    val enTraslado: Boolean get() = !saliendo.isNullOrEmpty()

    /**
     * ¿Hay dinero vivo en esta mesa? Se mira la CUENTA, no el campo `status`
     * denormalizado — mismo fix que `avoqado-android`/`avoqado-ios`
     * (2026-07-28): mesa M2 traía una orden PENDING de $603.50 con
     * `Table.status = AVAILABLE`, así que el plano la pintaba LIBRE. Un
     * mesero sentaba gente nueva ahí y la cuenta anterior quedaba huérfana —
     * nadie la cobraba. No se sabe qué desincroniza `status`, así que esto es
     * defensa en profundidad: pase lo que pase en la base, una mesa con
     * cuenta abierta se ve ocupada.
     */
    val hasOpenCheck: Boolean get() = openOrders.isNotEmpty() || currentOrder != null

    /**
     * La cuenta sobre la que actúan las acciones de la mesa (ver cuenta,
     * cobrar…). Prefiere el puntero denormalizado `currentOrder`; si viene
     * nulo, o apunta a una orden que YA NO ESTÁ ABIERTA (el server nulea/deja
     * atrás `currentOrder` al completarse un cheque dividido —
     * `table.tpv.service.ts:143`), cae a la cuenta abierta MÁS ANTIGUA.
     *
     * El complemento obligatorio de [hasOpenCheck]: ese arregla cómo se PINTA
     * la mesa, pero no cómo se ABRE — sin esto, cualquier acción que
     * dependiera de `currentOrder` directo moría en silencio (`currentOrder
     * ?: return`) justo cuando quedaba una parte de un cheque dividido por
     * cobrar. Las acciones de mesa SIEMPRE deben leer esto, nunca
     * `currentOrder` directo.
     */
    val primaryCheck: OpenCheckSummary?
        get() = currentOrder?.let { o ->
            // La misma orden ya viene en la lista casi siempre; se prefiere
            // esa para no duplicar la fuente de verdad de total/versión.
            openOrders.firstOrNull { it.id == o.id }
                // El puntero apunta a una orden que ya no está abierta — si
                // hay otra cuenta abierta, ESA manda.
                ?: openOrders.firstOrNull()
                // Solo si no hay ninguna abierta se cree al puntero: server
                // viejo que no manda `openOrders`.
                ?: OpenCheckSummary(
                    id = o.id,
                    orderNumber = o.orderNumber,
                    covers = o.covers,
                    total = o.total,
                    itemCount = o.itemCount,
                    version = o.version,
                    waiterId = o.waiter?.id,
                    waiterName = o.waiter?.name,
                    createdAt = o.createdAt,
                )
        } ?: openOrders.firstOrNull()

    /**
     * TODAS las cuentas vivas de la mesa, con [primaryCheck] primero y las demás en el orden del SERVIDOR (por
     * antigüedad). Es lo que pintan el plano, la lista y la hoja de la mesa (D85, 15-nov): cuando la terminal abrió la
     * mesa sin red y otro mesero la abrió en línea mientras tanto, el SERVIDOR deja la cuenta de la terminal APARTE en
     * la misma mesa (D51/D71). Leyendo sólo [primaryCheck], esa cuenta —con consumo y sin pagar— no se veía ni se podía
     * cobrar desde la TPV. Con un servidor viejo sin `openOrders`, es sólo [primaryCheck].
     */
    val openChecks: List<OpenCheckSummary>
        get() {
            val principal = primaryCheck ?: return emptyList()
            return listOf(principal) + openOrders.filter { it.id != principal.id }
        }

    /** hz:14c40593:D5: qué lugar tiene la cuenta [id] en la mesa, por antigüedad; la primera si no se sabe. */
    fun lugarDe(id: String): Int = openOrders.indexOfFirst { it.id == id }.coerceAtLeast(0) + 1

    /** hz:14c40593:D5: cómo se llama [cuenta] cuando hay que distinguirla: su nombre o, si nadie le puso, «Mesa 4 - 2». */
    fun nombreDe(cuenta: OpenCheckSummary): String = cuenta.name?.trim()?.ifBlank { null } ?: etiquetaDeCuenta(number, lugarDe(cuenta.id))

    /** Lo que debe la mesa entera: la suma de [openChecks] (pesos, `BigDecimal`), de cada una lo que le falta. */
    val openChecksTotal: BigDecimal
        get() = openChecks.fold(BigDecimal.ZERO) { acc, c -> acc + c.porCobrar }

    val openChecksTotalDisplay: String
        get() = openChecks.firstOrNull { it.importeDesconocido || it.faltaSubir }?.porCobrarDisplay ?: pesos(openChecksTotal)

    /** hz:d9cc7052:D2: alguna cuenta de la mesa tiene un abono: el importe que se pinta es lo que falta, no el total. */
    val diceRestante: Boolean get() = openChecks.none { it.faltaSubir } && openChecks.any { it.diceRestante }

    /**
     * La CUENTA manda, no `status` — `status` solo sigue mandando para
     * RESERVED, la única ocupación legítima sin cuenta abierta. Mirror EXACTO
     * de `avoqado-android`/`avoqado-ios` `DiningTable` (2026-07-28) — no
     * rediseñar esta semántica sin actualizar los tres clientes.
     */
    val isAvailable: Boolean get() = !hasOpenCheck && !enTraslado && status != "RESERVED"
    val isOccupied: Boolean get() = hasOpenCheck
    val isReserved: Boolean get() = status == "RESERVED"
    val hasPosition: Boolean get() = positionX != null && positionY != null

    /** En qué pestaña de Mesas va: su área, [SIN_AREA] o, si es un lugar de barra, [SIN_MESA]. */
    val llaveDeArea: String get() = if (isTabSlot) SIN_MESA else areaId ?: SIN_AREA
}

/** Las pestañas que no son un área del DUEÑO, con llave propia: un `areaId` vacío se confundía con «Todas». */
internal const val SIN_AREA = "sin_area"
internal const val SIN_MESA = "sin_mesa"

/** El lugar de barra que toma «Abrir cuenta»: el primero libre. */
internal fun List<DiningTable>.lugarLibre(excepto: Set<String> = emptySet()): DiningTable? =
    filter { it.isTabSlot && it.isAvailable && it.id !in excepto }.minWithOrNull(compareBy(ordenDeMesas) { it.number })

/**
 * Resumen ligero de una cuenta abierta en la mesa (picker multi-cheque) — espejo
 * EXACTO del `openOrders[]` de `TableStatusResponse` en el server.
 */
data class OpenCheckSummary(
    val id: String,
    val orderNumber: String = "",
    val covers: Int? = null,
    /** Pesos (major units), `BigDecimal` — NUNCA `Double` (ver `critical-warnings.md`). */
    val total: BigDecimal = BigDecimal.ZERO,
    val itemCount: Int = 0,
    /** `Order.version` para CAS optimista al agregar una ronda. */
    val version: Int = 1,
    val name: String? = null,
    /**
     * Dueño de la cuenta — se compara contra el `staffId` propio para pintar
     * read-only cuando `enforceTableOwnership` está encendido (VenueSettings).
     */
    val waiterId: String? = null,
    val waiterName: String? = null,
    val createdAt: String? = null,
    /** hz:d9cc7052:D2: lo que falta según el SERVIDOR. `null` con un SERVIDOR viejo o en una cuenta de otro sistema. */
    val saldo: SaldoDeLaCuenta? = null,
    /** hz:d9cc7052:D2: la cuenta de la que nació por una ronda tardía: el efectivo sin red de ésa puede caer aquí. `null` = no nació así. */
    val cuentaAparteDe: String? = null,
    /** hz:403fe421:D5: la abrió ESTA terminal sin red y todavía no sube: [id] es el local. Nunca viene del SERVIDOR. */
    val sinSubir: Boolean = false,
    /**
     * hz:403fe421:D5: no se sabe cuánto lleva (sin subir y la app se reinició, o recién subida y el plano nuevo no llega): no se pinta un importe inventado. En negativo a
     * propósito: Gson no usa los valores por default, y lo que viene del SERVIDOR sin este campo queda en `false`.
     */
    val importeDesconocido: Boolean = false,
    /** hz:9a3fa1e1:D4: esta terminal le mandó algo que todavía no sube: el importe del SERVIDOR no lo cuenta. Nunca viene del SERVIDOR. */
    val faltaSubir: Boolean = false,
) {
    val totalDisplay: String get() = pesos(total)

    /** Recién subida (ver [importeDesconocido]) tampoco se sabe cuántos productos trae: el renglón queda vacío. */
    val productosDisplay: String
        get() = if (importeDesconocido && !sinSubir) "" else "$itemCount producto${if (itemCount == 1) "" else "s"}"

    /** ¿Falta algo distinto del Total? Misma regla que «Restante» en «Cobrar mesa» (`muestraRestante`). */
    val diceRestante: Boolean get() = !faltaSubir && saldo != null && saldo.restante.compareTo(saldo.total) != 0

    /**
     * Lo que falta por cobrar, que es lo que pintan el plano, la lista y la ventana. Sale del saldo del SERVIDOR (el de «Ver cuenta») y
     * no de [total]: la columna `Order.total` puede no ser el Total de la cuenta, y el botón y el importe dirían números distintos.
     * Informativo: quien cobra es «Cobrar mesa», que relee la cuenta.
     */
    val porCobrar: BigDecimal get() = saldo?.restante ?: total
    val porCobrarDisplay: String
        get() = when {
            importeDesconocido && !sinSubir -> "Actualizando…"
            importeDesconocido || faltaSubir -> SIN_SUBIR
            else -> pesos(porCobrar)
        }

    /** «Cobrar $39.00», o «Cobrar» a secas si no se puede prometer el importe (SERVIDOR viejo, sin red, algo propio por subir). */
    fun textoDeCobrar(importeAlDia: Boolean): String =
        if (importeAlDia && saldo != null && !faltaSubir) "Cobrar $porCobrarDisplay" else "Cobrar"
}

/**
 * hz:ad478f92:D3: una [cuenta] que salió de la mesa hacia [destinoId] sin que el SERVIDOR lo confirme. [actualizando] = ya subió o
 * se rechazó y falta el plano que lo diga.
 */
data class CuentaSaliendo(
    val cuenta: OpenCheckSummary,
    val destinoId: String,
    val destinoNumero: String,
    val actualizando: Boolean = false,
)

/** hz:d9cc7052:D2: espejo de `openOrders[].saldo` del SERVIDOR; los mismos números que la tarjeta de «Ver cuenta». Pesos. */
data class SaldoDeLaCuenta(
    val total: BigDecimal = BigDecimal.ZERO,
    val pagado: BigDecimal = BigDecimal.ZERO,
    val restante: BigDecimal = BigDecimal.ZERO,
)

internal const val SIN_SUBIR = "Sin subir"

/** Cómo dice Mesas cuánta gente hay, en todas sus pantallas. */
internal fun personas(cuantas: Int): String = if (cuantas == 1) "1 persona" else "$cuantas personas"

/** Cómo escribe Mesas un importe, en todas sus pantallas: `$12,540.00`. */
internal fun pesos(monto: BigDecimal): String = CurrencyFormatter.format(monto.setScale(2, RoundingMode.HALF_UP))
