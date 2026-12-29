package com.jaac.avoqado_tpv.features.checkout.domain.model

import androidx.compose.runtime.Immutable
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Immutable snapshot of the unified cart.
 *
 * Money lives in integer cents inside the cart (matching avoqado-android).
 * The conversion to TPV's BigDecimal domain happens only when handing the
 * cart off to `OrderRepository` in Phase 5.
 *
 * The "taxable" properties exist because [CartItemType.CustomAmount] entries
 * — which are typically tips, manual adjustments, or legacy "pago rápido"
 * inputs — should not be taxed. Only catalog products are taxable.
 */
@Immutable
data class CartState(
    val items: List<CartItem> = emptyList(),
    val orderDiscount: Discount? = null,
    /**
     * Operator-typed order-level discount. Mutually exclusive with
     * [orderDiscount] (predefined). Used by the Shortcuts → Descuento manual
     * subview when no Discount entity backs the reduction.
     *
     * hz:717fda70:D1 · Es lo que escribió la cajera: un % ([manualDiscountPercent], también el del referido) o, si es null, estos centavos.
     * Lo que rebaja ahora, y lo que viaja, es [manualDiscountCents].
     */
    val manualDiscountFixedCents: Int = 0,
    val manualDiscountPercent: Int? = null,
    val manualDiscountReason: String? = null,
    /**
     * Optional tag identifying who created the manual discount. Used by the
     * referrals capture flow to mark its 10% reduction as
     * `"REFERRAL_NEW_CUSTOMER"`. The backend doesn't read this — it's purely
     * a TPV-side hint to prevent the operator from accidentally stacking a
     * referral discount with a manual one and to enable analytics later.
     */
    val manualDiscountSource: String? = null,
    val orderNote: String? = null,
    val orderTaxPercent: Int? = null,
    val selectedStaffId: String = "",
    val selectedStaffName: String = "Staff",
    /** [orderDiscount] vino del cliente seleccionado (no lo eligió el cajero). */
    val descuentoEsDelCliente: Boolean = false,
    /** Ids de los clientes a los que el cajero les quitó su descuento en esta venta: el suyo no se vuelve a poner solo (el de otro cliente sí). */
    val descuentosDelClienteQuitados: Set<String> = emptySet(),
    /** Token del PIN que autorizó el descuento, si hizo falta. */
    val autorizacionDelDescuento: String? = null,
    /** hz:0dc01bdd:D3 · Lo que eligió la cajera en la hoja. Lo que se guarda y se enseña es [tipoDelPedido]. */
    val orderType: OrderType = OrderType.DINE_IN,
    /** hz:0dc01bdd:D17 · El referido que «Validar» aceptó. Es de la venta: viaja y se guarda con ella, y el SERVIDOR lo registra al crearla. */
    val referido: ReferidoDeLaVenta? = null,
) {
    /** Cómo se entrega la venta. Sin productos no se ofrece elegirlo, así que tampoco viaja uno que la pantalla no enseña. */
    val tipoDelPedido: OrderType
        get() = if (hasProductItems) orderType else OrderType.DINE_IN

    val itemCount: Int
        get() = items.sumOf { it.quantity }

    /** El cupón de la venta (D5). Es online a propósito, como el premio en el POS: una venta con cupón no se guarda como venta local. */
    val couponCode: String?
        get() = orderDiscount?.couponCode?.takeIf { it.isNotBlank() }

    val subtotalCents: Int
        get() = items.sumOf { it.totalPriceCents }

    /** Los centavos van en un Int: arriba de ~$21 millones la suma da la vuelta y la venta saldría en $0. */
    val cabeEnLaTerminal: Boolean
        get() = items.sumOf { i ->
            (i.effectiveUnitPriceCents.toLong() + i.selectedModifiers.sumOf { it.priceInCents.toLong() }) * i.quantity
        } <= Int.MAX_VALUE

    val taxableSubtotalCents: Int
        get() = items
            .filter { it.type is CartItemType.ProductItem }
            .sumOf { it.totalPriceCents }

    /** hz:2eb4740a:D13: en $0.00 sólo por los descuentos que se ponen solos: nadie regaló nada, así que no es una cortesía. */
    val enCeroPorAutomatico: Boolean
        get() = totalCents == 0 && discountCents == 0 && items.none { it.isCortesia } && items.any { it.automaticoVigente != null }

    val hayDescuentoAMano: Boolean
        get() = manualDiscountPercent != null || manualDiscountFixedCents > 0

    /** ¿Hay algo que «Quitar descuento» quite? El de a mano (o el del referido), el del catálogo o el cupón. */
    val hayDescuentoDeCuenta: Boolean
        get() = hayDescuentoAMano || orderDiscount != null

    /** El referido puede seguir en la venta con su descuento ya cambiado por otro o quitado. Lo guardado en pesos por la 2.25.x ya no es su %. */
    val descuentoDelReferidoPuesto: Boolean
        get() = orderDiscount == null && manualDiscountSource != null && manualDiscountPercent != null

    /**
     * Lo que rebaja AHORA el descuento a mano: el % sigue a la venta y el monto fijo nunca pasa de lo que vale. Travels as `discount` (no
     * `orderDiscountId`) to the createOrderWithItems endpoint, which accepts freeform amounts.
     */
    val manualDiscountCents: Int
        get() = (manualDiscountPercent?.let { porcentajeEnCentavos(subtotalCents, it) } ?: manualDiscountFixedCents)
            .coerceIn(0, subtotalCents.coerceAtLeast(0))

    /** Cómo se llama en la hoja. El % se dice porque su importe cambia con la venta; el referido ya lo trae en su motivo. */
    val manualDiscountLabel: String?
        get() = listOfNotNull(manualDiscountPercent?.takeIf { manualDiscountSource == null }?.let { "$it%" }, manualDiscountReason)
            .joinToString(" · ").ifEmpty { null }

    val discountCents: Int
        get() = orderDiscount?.calculateDiscountCents(subtotalCents) ?: manualDiscountCents

    /**
     * Portion of the discount that "lands on" taxable items, proportional to
     * their share of the subtotal. Used to reduce the taxable base before
     * applying the tax percent — matches avoqado-android tax math exactly.
     */
    val taxableDiscountCents: Int
        get() = if (subtotalCents <= 0 || discountCents <= 0 || taxableSubtotalCents <= 0) {
            0
        } else {
            ((discountCents.toDouble() * taxableSubtotalCents.toDouble()) / subtotalCents.toDouble())
                .toInt()
                .coerceAtMost(taxableSubtotalCents)
        }

    val taxableAmountAfterDiscountCents: Int
        get() = (taxableSubtotalCents - taxableDiscountCents).coerceAtLeast(0)

    val taxCents: Int
        get() {
            val percent = orderTaxPercent ?: return 0
            if (percent <= 0 || taxableAmountAfterDiscountCents <= 0) return 0
            return ((taxableAmountAfterDiscountCents * percent) / 100.0).toInt()
        }

    val totalCents: Int
        get() = (subtotalCents - discountCents + taxCents).coerceAtLeast(0)

    val isEmpty: Boolean
        get() = items.isEmpty()

    fun sinDescuentoAMano() = copy(
        manualDiscountFixedCents = 0, manualDiscountPercent = null, manualDiscountReason = null, manualDiscountSource = null,
    )

    /** Completo, como los renglones de la hoja y como el papel: lo que se rebajó solo va aparte ([rebajasQueSePusieronSolas]). */
    val subtotalDisplay: String get() = formatCents(subtotalCents + items.sumOf { it.rebajaAutomaticaCents })

    /** hz:2eb4740a:D13: «Hora feliz» y su importe, juntos los que se llaman igual. */
    val rebajasQueSePusieronSolas: Map<String, String>
        get() = items.filter { it.rebajaAutomaticaCents > 0 }.groupBy { it.automaticoVigente?.nombre.orEmpty() }
            .mapValues { (_, suyos) -> formatCents(suyos.sumOf { it.rebajaAutomaticaCents }) }
    val discountDisplay: String get() = formatCents(discountCents)
    val taxDisplay: String get() = formatCents(taxCents)
    val totalDisplay: String get() = formatCents(totalCents)
}

/** hz:2790c379:D3 · La misma cuenta con los precios que dijo el SERVIDOR. Sólo los renglones que mostraban el precio que cambió, de ese menú. */
fun CartState.conPreciosDeHoy(cambios: List<CambioDePrecio>): CartState = copy(
    items = items.map { renglon ->
        val productId = (renglon.type as? CartItemType.ProductItem)?.productId ?: return@map renglon
        fun deHoy(extra: String?, visto: Int) = cambios.firstOrNull {
            it.productId == productId && it.modifierId == extra && it.displayedUnitPriceCents == visto.toLong() &&
                it.catalogAt == renglon.catalogAt
        }?.unitPriceCents?.toInt() ?: visto
        renglon.copy(
            unitPriceCents = deHoy(null, renglon.unitPriceCents),
            selectedModifiers = renglon.selectedModifiers.map { it.copy(priceInCents = deHoy(it.modifierId, it.priceInCents)) },
        )
    },
)

/** Quién recomendó a la clienta de esta venta. [nombre] y [porcentaje] sólo son para volver a enseñarlo. */
@Immutable
data class ReferidoDeLaVenta(val codigo: String, val nombre: String, val porcentaje: Int)

/** Un % entero al centavo, como el SERVIDOR y avoqado-android. En `Long`: en `Int` se desborda arriba de $214,748. */
internal fun porcentajeEnCentavos(subtotalCents: Int, percent: Int): Int = ((subtotalCents.toLong() * percent + 50) / 100).toInt()

private fun formatCents(cents: Int): String =
    "$${String.format(java.util.Locale.US, "%,.2f", cents / 100.0)}"

/**
 * Bridges TPV's BigDecimal-based [Discount.calculateAmount] (which works in
 * currency units, e.g. 50.00) with the cart's integer-cents math (5000).
 *
 * Se redondea al centavo como avoqado-android y el SERVIDOR (`calculateDiscountCents`): truncar le daba al cliente un centavo menos de
 * rebaja y el SERVIDOR rechazaba la venta por no coincidir (D5).
 */
private fun Discount.calculateDiscountCents(subtotalCents: Int): Int {
    if (subtotalCents <= 0) return 0
    // hz:2eb4740a:D13: el cupón se calcula en el SERVIDOR en punto flotante y sin esto salían centavos distintos: 19.9 % de $55.00 son $10.94.
    if (!couponCode.isNullOrBlank() && type == DiscountType.PERCENTAGE) {
        val tope = maxDiscountAmount?.let { Math.round(it.toDouble() * 100) } ?: Long.MAX_VALUE
        return Math.round(subtotalCents * value.toDouble() / 100).coerceAtMost(tope).coerceIn(0, subtotalCents.toLong()).toInt()
    }
    val subtotal = BigDecimal(subtotalCents).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    val amountUnits = calculateAmount(subtotal)
    val amountCents = amountUnits.multiply(BigDecimal(100)).setScale(0, RoundingMode.HALF_UP).toInt()
    return amountCents.coerceIn(0, subtotalCents)
}

/**
 * Hint used by callers (e.g. CheckoutViewModel.prepareForPayment) to decide
 * whether to navigate as `PaymentFlowOrigin.FAST` (no items, only manual
 * amounts) or `PaymentFlowOrigin.ORDER` (catalog products exist and an Order
 * must be created in the backend first).
 */
val CartState.hasOnlyCustomAmounts: Boolean
    get() = items.isNotEmpty() && items.all { it.type is CartItemType.CustomAmount }

val CartState.hasProductItems: Boolean
    get() = items.any { it.type is CartItemType.ProductItem }
