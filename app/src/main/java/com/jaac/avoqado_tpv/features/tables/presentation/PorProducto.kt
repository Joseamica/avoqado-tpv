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
 * hz:2c97a6ba:D1 (founder, 27-oct: cada producto lleva su parte del descuento): cuánto paga cada producto en «Por producto», sin topar a lo
 * que falta. Antes se sumaba el precio lleno: con 10 % en una cuenta de $60 el primero pagaba $30 por un café de $27 y el último, de menos.
 *
 * Lo que se reparte es lo que deben los productos sin pagar: lo que falta de la cuenta, más lo abonado sin producto, menos lo que una
 * devolución volvió a deber (eso se cobra con las otras formas). Cada producto lleva su parte según lo que cobra ya con su descuento
 * ([OrderDetailItem.chargedTotal]) o, si algún renglón no lo trae o todos quedaron en $0.00 y sólo se debe un cargo, según su precio.
 * Es UN reparto al centavo para la lista y el botón: sumar los precios que se ven da siempre lo que se cobra (Codex r1 #1).
 */
internal fun TableCheckoutState.preciosPorProducto(): Map<String, BigDecimal> {
    val cuenta = check ?: return emptyMap()
    val vivos = cuenta.renglonesPorCobrar().let { ids -> cuenta.items.filter { it.id in ids } }
    val netos = vivos.mapNotNull { it.chargedTotal?.max(BigDecimal.ZERO) }
    val pesos = if (netos.size == vivos.size && netos.any { it.signum() > 0 }) netos else vivos.map { it.total.max(BigDecimal.ZERO) }
    val todos = pesos.fold(BigDecimal.ZERO, BigDecimal::add)
    if (todos.signum() == 0) return vivos.associate { it.id to BigDecimal.ZERO }
    val vueltoADeber = cuenta.payments.fold(BigDecimal.ZERO) { suma, pago -> suma + (pago.reopenedAmount ?: BigDecimal.ZERO).abs() }
    val porRepartir = (remaining + efectivoPorConfirmar + cuenta.abonosSueltos() - vueltoADeber).max(BigDecimal.ZERO)
    // Cada uno se lleva lo que crece el acumulado ya redondeado: entre todos suman exacto, sin centavos sueltos.
    val acumulados = pesos.runningFold(BigDecimal.ZERO, BigDecimal::add).map { (porRepartir * it).divide(todos, 2, RoundingMode.HALF_UP) }
    return vivos.mapIndexed { i, renglon -> renglon.id to acumulados[i + 1] - acumulados[i] }.toMap()
}

/** Lo que hay que saber para entender los precios de «Por producto»; `null` si son los de siempre. */
internal fun avisoDePorProducto(s: TableCheckoutState): String? {
    val precios = s.preciosPorProducto()
    return when {
        // El botón cobra menos que la suma de lo elegido: hay un abono sin producto, o un cobro todavía en proceso (Codex r2 #5: no se afirma
        // que ese dinero ya entró).
        s.importePorProducto(s.selectedItemIds) > s.remaining -> "Se cobra sólo lo que falta de la cuenta."
        s.check?.items.orEmpty().any { item -> precios[item.id]?.let { it.compareTo(item.total) != 0 } == true } ->
            "Cada precio ya trae su parte de los descuentos y cargos de la cuenta."
        else -> null
    }
}

/** Lo que suman [elegidos] en la lista de «Por producto». Puede pasar de lo que falta si ya hay un abono sin producto: el botón lo topa. */
internal fun TableCheckoutState.importePorProducto(elegidos: Set<String>): BigDecimal =
    preciosPorProducto().filterKeys { it in elegidos }.values.fold(BigDecimal.ZERO, BigDecimal::add)
