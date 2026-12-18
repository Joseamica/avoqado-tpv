package com.jaac.avoqado_tpv.features.tables.presentation

import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Los renglones que todavía se pueden elegir en «Por producto»: ni pagados ni de cortesía. hz:97eaf58b:D2: el SERVIDOR deja el renglón
 * regalado con su precio en `total` (lo descuenta de la cuenta), así que sumarlo se lo cobraba al cliente.
 */
internal fun OrderDetail.renglonesPorCobrar(): Set<String> =
    items.filterNot { it.isCortesia }.map { it.id }.toSet() - paidItemIds.toSet()

private val PAGOS_QUE_APARTAN = setOf("COMPLETED", "PENDING", "PROCESSING")

/** Lo abonado sin decir qué producto pagaba. El SERVIDOR ya lo restó de lo que falta, pero no abarata ningún producto. */
private fun OrderDetail.abonosSueltos(): BigDecimal = payments
    .filter { pago -> pago.amount.signum() > 0 && pago.status in PAGOS_QUE_APARTAN && pago.allocations.none { it.orderItemId != null } }
    .fold(BigDecimal.ZERO) { suma, pago -> suma + pago.amount }

/**
 * hz:2c97a6ba:D1 (founder, 27-oct: cada producto lleva su parte del descuento): cuánto pagan [elegidos] en «Por producto», sin topar a lo
 * que falta. Antes se sumaba el precio lleno: con 10 % en una cuenta de $60 el primero pagaba $30 por un café de $27 y el último, de menos.
 *
 * Lo que se reparte es lo que deben los productos sin pagar: lo que falta de la cuenta, más lo abonado sin producto, menos lo que una
 * devolución volvió a deber (eso se cobra con las otras formas). Cada producto lleva su parte según lo que cobra ya con su descuento
 * ([OrderDetailItem.chargedTotal]) o, si algún renglón no lo trae, según su precio.
 */
internal fun TableCheckoutState.importePorProducto(elegidos: Set<String>): BigDecimal {
    val cuenta = check ?: return BigDecimal.ZERO
    val vivos = cuenta.renglonesPorCobrar().let { ids -> cuenta.items.filter { it.id in ids } }
    val conSuDescuento = vivos.all { it.chargedTotal != null }
    fun peso(renglones: List<OrderDetailItem>) = renglones.fold(BigDecimal.ZERO) { suma, renglon ->
        suma + ((if (conSuDescuento) renglon.chargedTotal else null) ?: renglon.total).max(BigDecimal.ZERO)
    }
    val todos = peso(vivos)
    if (todos.signum() == 0) return BigDecimal.ZERO
    val vueltoADeber = cuenta.payments.fold(BigDecimal.ZERO) { suma, pago -> suma + (pago.reopenedAmount ?: BigDecimal.ZERO).abs() }
    val porRepartir = (remaining + efectivoPorConfirmar + cuenta.abonosSueltos() - vueltoADeber).max(BigDecimal.ZERO)
    return (porRepartir * peso(vivos.filter { it.id in elegidos })).divide(todos, 2, RoundingMode.HALF_UP)
}
