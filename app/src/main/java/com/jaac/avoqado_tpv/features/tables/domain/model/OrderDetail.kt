package com.jaac.avoqado_tpv.features.tables.domain.model

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeExtrasEnviados
import java.math.BigDecimal

/**
 * El detalle completo de una cuenta — espejo por campo de lo que devuelven
 * (envuelto en `{ success, data }`):
 *  - `GET /tpv/venues/{venueId}/orders/{orderId}` (`order.tpv.controller.ts::getOrder`
 *    → `order.tpv.service.ts::getOrder`) — el shape COMPLETO, con `amount_left`,
 *    `tableName`, `lastSplitType`, `paidItemIds`.
 *  - `PATCH /tpv/venues/{venueId}/orders/{orderId}/items` (`addItemsToOrder`) — el
 *    mismo `Order` con `tableName`, pero SIN `amount_left`/`lastSplitType`/
 *    `paidItemIds` (ese servicio no los calcula). Por eso esos 3 campos son
 *    nullable: ausentes en la respuesta de PATCH, presentes en la de GET.
 *
 * Verificado contra el server 2026-07-28 (Plan C Task 2) — NO se copió el
 * `OrderDetail` de `avoqado-android` (que mira `/mobile` y trae `discounts`/
 * `serviceCharges` como listas).
 *
 * 🔴 ACTUALIZADO 2026-07-29 (Task 8, commit server `a7d2f7b6`): el `include` de
 * Prisma en `order.tpv.service.ts::getOrder` YA selecciona `orderDiscounts`
 * (`{id, name, amount}`) y `serviceCharges` (`OrderServiceCharge` completo) —
 * verificado directo contra el servicio, no contra el comentario viejo de este
 * archivo (que decía lo contrario y ya estaba desactualizado). Son las listas
 * que permiten desglosar el cheque en vez de solo mostrar los totales planos
 * (`discountAmount`, `serviceChargeAmount`, que siguen existiendo y no
 * cambian). Solo llegan en `getOrder` (GET) — `addItemsToOrder` (PATCH) no las
 * trae, por eso son listas vacías por default y no un campo obligatorio.
 */
data class OrderDetail(
    val id: String,
    val orderNumber: String = "",
    val status: String = "",
    val kitchenStatus: String = "",
    val paymentStatus: String = "",
    /**
     * Cumplimiento del cheque — el campo Prisma se llama `type`, no `orderType`
     * (`Order.type: OrderType`). Se remapea aquí para no chocar con la palabra
     * reservada `type` como nombre de propiedad idiomático en Kotlin.
     */
    @SerializedName("type")
    val orderType: String = "DINE_IN",
    /**
     * Pesos (major units), NUNCA `Double` — el server serializa `Decimal` como
     * Number y Gson deserializa un campo `BigDecimal` leyendo el literal JSON
     * tal cual (sin pasar por `Double`), preservando precisión exacta. Ver
     * `avoqado-server/.claude/rules/critical-warnings.md` ("Money = Decimal,
     * Never Float") — P1 real: con `Double`, 0.10 + 0.20 ≠ 0.30 en una cuenta.
     */
    val subtotal: BigDecimal = BigDecimal.ZERO,
    val discountAmount: BigDecimal = BigDecimal.ZERO,
    /** Cobros por servicio — SUMAN al total (ingreso gravable, no propina). */
    val serviceChargeAmount: BigDecimal = BigDecimal.ZERO,
    val taxAmount: BigDecimal = BigDecimal.ZERO,
    val tipAmount: BigDecimal = BigDecimal.ZERO,
    val total: BigDecimal = BigDecimal.ZERO,
    val paidAmount: BigDecimal = BigDecimal.ZERO,
    val remainingBalance: BigDecimal = BigDecimal.ZERO,
    /**
     * Restante a cobrar — solo lo calcula `getOrder` (GET), no `addItemsToOrder`
     * (PATCH). Null en la respuesta de PATCH.
     */
    @SerializedName("amount_left")
    val amountLeft: BigDecimal? = null,
    /** Cómo se dividió el ÚLTIMO pago (o `Order.splitType` si no hay pagos aún). */
    val splitType: String? = null,
    /**
     * Igual que `splitType` pero ya resuelto por el server (payments[0].splitType
     * ?? order.splitType) — Android lo usa para restringir splits incompatibles
     * (EQUALPARTS → PERPRODUCT). Solo en `getOrder` (GET).
     */
    val lastSplitType: String? = null,
    /** CAS optimista: version esperada para el próximo `ADD_ITEMS`/`PATCH items`. */
    val version: Int = 1,
    val covers: Int? = null,
    val customerName: String? = null,
    val customerPhone: String? = null,
    val customerId: String? = null,
    /**
     * hz:2eb4740a:D14: `{id, name}` del grupo del cliente que le pusieron en la tablet, o `JsonNull` si no tiene. `null` = no vino (la respuesta
     * de «Enviar ronda», o un SERVIDOR anterior) y no quiere decir «sin grupo»: por eso no es un objeto propio.
     */
    @SerializedName("customerGroup")
    val customerGroup: JsonElement? = null,
    val specialRequests: String? = null,
    val tableId: String? = null,
    /** "Mesa {number}" ya armado por el server — solo en `getOrder`/`addItemsToOrder`. */
    val tableName: String? = null,
    val createdBy: OrderStaffSummary? = null,
    val servedBy: OrderStaffSummary? = null,
    val items: List<OrderDetailItem> = emptyList(),
    val payments: List<OrderDetailPayment> = emptyList(),
    /**
     * Ids de `OrderItem` con al menos una `PaymentAllocation` — solo en `getOrder`
     * (GET). Usado para deshabilitar líneas ya pagadas en un split por producto.
     */
    val paidItemIds: List<String> = emptyList(),
    val createdAt: String? = null,
    /**
     * Desglose de descuentos aplicados — solo en `getOrder` (GET), ver KDoc de
     * la clase. `TableCheckoutScreen` (Task 8) los pinta como líneas propias
     * ("Descuentos" NUNCA se esconde dentro del total — regla del founder:
     * "si lo hace mal o feo puede enojar al cliente").
     */
    val orderDiscounts: List<OrderDiscountLine> = emptyList(),
    /** Desglose de cobros por servicio — SUMAN, no confundir con propina. Solo en `getOrder` (GET). */
    val serviceCharges: List<OrderServiceChargeLine> = emptyList(),
    /**
     * hz:80ad6cb1:D2 (paso B): la tarjeta de la cuenta armada por el SERVIDOR (`tarjetaDeLaCuenta.ts`), con lo que de verdad rebaja o
     * suma cada renglón; siempre cuadra. `null` con un SERVIDOR viejo, una cuenta de otro sistema o filas que no explican la cabecera:
     * la tarjeta se arma como antes. Sólo en `getOrder` (GET).
     */
    val tarjeta: TarjetaDeLaCuenta? = null,
    /** La hora exacta, al milisegundo, en que un aparato abrió esta cuenta sin red (ISO). Con ella se reconoce aunque la muevan de mesa. */
    val clientCreatedAt: String? = null,
    /** hz:14c40593:D5: de qué cuenta se separó ésta; `null` si de ninguna, si la separación se deshizo o con un SERVIDOR que no lo manda. */
    val separadaDe: SeparadaDe? = null,
    /** hz:14c40593:D5: por qué el SERVIDOR no la deja separar (un premio, vales, puntos…); `null` si se puede o si no lo manda. */
    val noSePuedeSeparar: String? = null,
    /** La cuenta con la que se juntó ésta: quedó cancelada y sus productos se cobran allá. */
    val mergedIntoOrderId: String? = null,
    /** hz:14c40593:D5: la cuenta donde HOY se cobra lo de ésta, si se juntó con otra; `null` si no, o con un SERVIDOR que no lo manda. */
    val juntadaCon: JuntadaCon? = null,
    /** Lo que esta ronda cobró distinto de lo que mostró la terminal: sólo al agregar productos (PATCH), y sólo si hubo. */
    val priceChanges: List<CambioDePrecio>? = null,
)

/** hz:80ad6cb1:D2: espejo de `TarjetaDeLaCuenta` del SERVIDOR. Pesos; `estado` = ABIERTA · SALDADA · ANULADA. */
data class TarjetaDeLaCuenta(
    val estado: String = "ABIERTA",
    /** false = las filas no explican la cuenta: sin renglones, sólo los totales (Codex b-r3 #4). */
    val desglose: Boolean = true,
    val renglones: List<RenglonDeLaTarjeta> = emptyList(),
    val total: BigDecimal = BigDecimal.ZERO,
    val pagado: BigDecimal = BigDecimal.ZERO,
    val enCurso: BigDecimal = BigDecimal.ZERO,
    val restante: BigDecimal = BigDecimal.ZERO,
    /**
     * hz:80ad6cb1:D2 (Codex c-plan-b #1): las cuentas de las que nació ésta por rondas tardías. El SERVIDOR manda aquí el efectivo sin
     * red de ellas, así que su efectivo propio sin subir también es de esta cuenta. `null` con un SERVIDOR que no lo manda.
     */
    val origenes: List<String>? = null,
    /** hz:80ad6cb1:D2 (Codex c-r4 #5): el aparato que abrió esta cuenta aparte; [origenes] sólo es de esta terminal si es ella. */
    val aparatoDeOrigen: String? = null,
    /** hz:80ad6cb1:D2 (Codex c-r4 #6): el SERVIDOR no pudo leer [origenes]: esta cuenta no se cobra con tarjeta. */
    val origenesIncompletos: Boolean = false,
)

/** hz:80ad6cb1:D2: un renglón de la tarjeta. `tipo` = SUBTOTAL · DESCUENTO · CARGO · IVA · PROPINA; `id` = la fila (null si va agrupado). */
data class RenglonDeLaTarjeta(
    val tipo: String = "",
    val id: String? = null,
    val etiqueta: String = "",
    /** Negativo en los descuentos. */
    val importe: BigDecimal = BigDecimal.ZERO,
)

/** Espejo de `{id, name, amount}` — `OrderDiscount` seleccionado por `order.tpv.service.ts::getOrder`. */
data class OrderDiscountLine(
    val id: String = "",
    val name: String = "",
    val amount: BigDecimal = BigDecimal.ZERO,
    /**
     * D15 (18-nov): la rebaja quedó FIJA al cobrar los vales (la del vale y la del suelto de esa venta): el SERVIDOR no la deja quitar.
     * Mesas enseña su «Quitar» en gris con la razón. Un SERVIDOR viejo no lo manda y Gson lo deja en `false` (la fila queda como hoy).
     */
    val congeladoPorVales: Boolean = false,
    /** hz:2eb4740a:D13: el renglón rebajado, si es de UNO solo; `null` si es de la cuenta, de varios o con un SERVIDOR que no lo manda. */
    @SerializedName("itemId")
    val itemId: String? = null,
)

/** Espejo del modelo Prisma `OrderServiceCharge` completo (`include: true`, ver schema.prisma:6351). */
data class OrderServiceChargeLine(
    val id: String = "",
    val name: String = "",
    /** `FIXED` | `PERCENTAGE` — ver `ServiceChargeType` en el schema del server. */
    val type: String = "FIXED",
    val value: BigDecimal = BigDecimal.ZERO,
    /** Monto ya calculado sobre la base del cheque — este es el que se muestra. */
    val amount: BigDecimal = BigDecimal.ZERO,
    val taxable: Boolean = true,
    /** Lo puso la regla de comensales, no una persona. */
    val isAutomatic: Boolean = false,
)

data class OrderStaffSummary(
    val id: String,
    val firstName: String = "",
    val lastName: String = "",
)

data class OrderDetailItem(
    val id: String,
    /** Null para líneas de monto libre (sin producto de catálogo). */
    val productId: String? = null,
    val productName: String? = null,
    val quantity: Int = 1,
    val unitPrice: BigDecimal = BigDecimal.ZERO,
    val total: BigDecimal = BigDecimal.ZERO,
    /**
     * hz:2c97a6ba:D1: lo que cobra el renglón completo, ya sin su descuento ni su parte del de la cuenta (el mismo número que usan las
     * devoluciones). `null` sin descuentos, con un SERVIDOR que no lo manda o si no se puede repartir: cuenta [total].
     */
    val chargedTotal: BigDecimal? = null,
    /** hz:14c40593:D5: lo que le toca del total de la cuenta, en centavos; `null` si el SERVIDOR no lo manda o no lo puede repartir. */
    val parteCents: Long? = null,
    /** hz:14c40593:D5: el combo o la promoción de la que es parte: esos renglones se separan juntos. */
    val orderPromotionId: String? = null,
    val notes: String? = null,
    val modifiers: List<OrderDetailModifier> = emptyList(),
    /** Curso/tiempo bajo el que se envió la línea. Null = "Inmediato". */
    val course: String? = null,
    /** Asiento/comensal de la línea (Square's seats). */
    val seat: Int? = null,
    /** Venta por peso: kilos pesados. Null en líneas no pesadas. */
    val weightQuantity: Double? = null,
    val isCortesia: Boolean = false,
    val cortesiaReason: String? = null,
    val createdAt: String? = null,
    /** Timestamp de la RONDA (compartido por todas las filas de un mismo "Enviar"). */
    val sentToKitchenAt: String? = null,
    /** La llave con que salió de una terminal o tablet: `sync:<ronda>:<n>`. Ver [rondasQueTrae]. */
    val externalId: String? = null,
)

/** hz:9a3fa1e1:D4: el id con que salió su ronda, si la mandó una terminal o una tablet. */
internal val OrderDetailItem.ronda: String?
    get() = externalId?.takeIf { it.startsWith("sync:") }?.split(':')?.getOrNull(1)

/** Las rondas que ya vienen en esta cuenta. El SERVIDOR guarda cada una entera. */
internal val OrderDetail.rondasQueTrae: Set<String>
    get() = items.mapNotNullTo(mutableSetOf()) { it.ronda }

/** Como se lee en la cuenta y en el papel; lo que se vendió por peso lleva sus kilos («Queso · 0.35 kg»). */
internal val OrderDetailItem.nombre: String
    get() = (productName ?: "Producto") +
        weightQuantity?.let { " · ${BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()} kg" }.orEmpty()

/** Lo que se cobra por el renglón, ya con sus descuentos; su precio si el SERVIDOR no lo manda. */
internal val OrderDetailItem.loQueSeCobra: BigDecimal
    get() = chargedTotal ?: total

/**
 * hz:2eb4740a:D13: «Hora feliz · Café americano (Leche de avena)» si [descuento] es de un solo producto de esta cuenta; si no, [etiqueta] a
 * secas. Con sus extras: dos iguales con el mismo descuento sólo se distinguen por ellos.
 */
internal fun OrderDetail.conSuProducto(etiqueta: String, descuento: OrderDiscountLine): String {
    val producto = items.firstOrNull { it.id == descuento.itemId } ?: return etiqueta
    return "$etiqueta · ${producto.nombre}" + etiquetaDeExtrasEnviados(producto.modifiers)?.let { " ($it)" }.orEmpty()
}

data class OrderDetailModifier(
    /**
     * Con `flattenOrderModifiers` del SERVIDOR (lo que contestan las rutas /tpv de la cuenta) es el id de la OPCIÓN del menú: «Verde ×2»
     * son dos renglones con el mismo `id`. Sin aplanar es el id del renglón (`OrderItemModifier`) y la opción viene en [modifierId].
     */
    val id: String = "",
    /** La opción del menú cuando la respuesta no viene aplanada (hz:5fad4f26:D12); null si viene aplanada. */
    val modifierId: String? = null,
    val name: String = "",
    val price: BigDecimal = BigDecimal.ZERO,
)

data class OrderDetailPayment(
    val id: String = "",
    val amount: BigDecimal = BigDecimal.ZERO,
    val tipAmount: BigDecimal = BigDecimal.ZERO,
    val method: String = "",
    val status: String = "",
    val splitType: String? = null,
    /** hz:80ad6cb1:D2: la llave del cobro (la de un efectivo de la cola = el id de su intent); null en SERVIDORES viejos. */
    val idempotencyKey: String? = null,
    /** hz:80ad6cb1:D2: `REGULAR`, `REFUND`…; null en SERVIDORES viejos. */
    val type: String? = null,
    /** hz:2c97a6ba:D1: qué pagó este cobro. Sin ningún `orderItemId` es un abono a la cuenta, no a un producto. */
    val allocations: List<OrderDetailAllocation> = emptyList(),
    /** hz:2c97a6ba:D1: de una devolución, lo que volvió a deberse de la cuenta (sin propina). */
    val reopenedAmount: BigDecimal? = null,
)

data class OrderDetailAllocation(val orderItemId: String? = null)

/**
 * hz:14c40593:D5: la cuenta de la que se separó una que sigue abierta. [newLocalOrderId] es la llave que le puso la terminal que la separó:
 * a nombre de ella está en su cola hasta el acuse. `null` si nació sin llave o con un SERVIDOR que no la manda. [noSePuedeDeshacer] = por qué
 * el SERVIDOR ya no deja deshacer la separación, con el texto para el mesero; `null` si se puede.
 */
data class SeparadaDe(
    val orderId: String = "",
    val orderNumber: String = "",
    val newLocalOrderId: String? = null,
    val noSePuedeDeshacer: String? = null,
)

/** Ver [OrderDetail.juntadaCon]. */
data class JuntadaCon(val orderId: String = "", val orderNumber: String = "")

/**
 * Lo que el SERVIDOR cobró distinto de lo que mostró la terminal (`priceChanges`), en centavos. Con [modifierId], es de ESE extra del
 * renglón. Todo opcional: viene de Gson y un SERVIDOR distinto no debe tumbar la respuesta de una ronda que ya entró.
 */
data class CambioDePrecio(
    @SerializedName("productId") val productId: String? = null,
    @SerializedName("productName") val productName: String? = null,
    @SerializedName("modifierId") val modifierId: String? = null,
    @SerializedName("displayedUnitPriceCents") val displayedUnitPriceCents: Long? = null,
    @SerializedName("unitPriceCents") val unitPriceCents: Long? = null,
    /** La hora del menú del renglón, tal como la mandó la terminal: el mismo producto puede venir dos veces, de menús distintos. */
    @SerializedName("catalogAt") val catalogAt: String? = null,
)
