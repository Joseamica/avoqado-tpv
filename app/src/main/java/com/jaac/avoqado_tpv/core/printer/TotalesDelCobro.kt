package com.jaac.avoqado_tpv.core.printer

import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Los renglones de dinero del papel del COBRO de la PAX (IVA por producto, plan 7a, Tarea 6 ronda 1). Misma regla que el papel del
 * cobro de las apps (`TotalesDelTicket.desdeLoCobrado`) y el recibo del servidor: Subtotal BRUTO − Descuento + Cargo explícito + Propina = TOTAL = lo
 * cobrado. La terminal no sabe si este cobro es el único de la cuenta: el descuento sólo se desglosa cuando los renglones de la cuenta
 * menos su descuento dan EXACTAMENTE lo cobrado. Si no (pago parcial, sin renglones, cargo o IVA aparte que la terminal no ve), el
 * subtotal es lo cobrado y no hay renglón de descuento: nunca se prorratea ni se adivina, y nunca sale un renglón de $0.00.
 */
object TotalesDelCobro {
    private const val ANCHO = TextosDelPie.ANCHO

    data class Papel(val subtotal: BigDecimal, val descuento: BigDecimal, val propina: BigDecimal, val total: BigDecimal, val cargo: BigDecimal = BigDecimal.ZERO)

    /** [total] es lo cobrado CON propina (como el `amount` de `PrinterManager.printReceipt`). */
    fun desdeLoCobrado(total: BigDecimal, propina: BigDecimal, descuento: BigDecimal, renglones: List<BigDecimal>, cargo: BigDecimal = BigDecimal.ZERO): Papel {
        cargo.setScale(2, RoundingMode.UNNECESSARY)
        require(cargo >= BigDecimal.ZERO && (cargo.signum() == 0 || cargo <= total - propina)) { "Cargo del recibo inválido" }
        val cobrado = total - propina - cargo
        val bruto = renglones.fold(BigDecimal.ZERO, BigDecimal::add)
        val cubreLaCuenta = descuento > BigDecimal.ZERO && renglones.isNotEmpty() && (bruto - descuento).compareTo(cobrado) == 0
        return if (cubreLaCuenta) Papel(bruto, descuento, propina, total, cargo) else Papel(cobrado, BigDecimal.ZERO, propina, total, cargo)
    }

    /**
     * hz:eee2741e:D3: el descuento del papel con su nombre, uno por renglón. Los nombres los manda el SERVIDOR y sólo salen si se leen y
     * suman EXACTO lo que el papel rebaja; si no (cobro parcial, sin recibo, SERVIDOR viejo), un «Descuento» como siempre.
     */
    fun descuentosDelPapel(p: Papel, nombres: List<DescuentoConNombre>?): List<DescuentoConNombre> {
        if (p.descuento <= BigDecimal.ZERO) return emptyList()
        val limpios = nombres.orEmpty().map { it.copy(nombre = TextosDelPie.partirComoVino(it.nombre, Int.MAX_VALUE).joinToString(" ")) }
        val sirven = limpios.isNotEmpty() && limpios.all { d -> d.nombre.any(Char::isLetterOrDigit) && d.monto > BigDecimal.ZERO } &&
            limpios.fold(BigDecimal.ZERO) { s, d -> s + d.monto }.compareTo(p.descuento) == 0
        return if (sirven) limpios else listOf(DescuentoConNombre("Descuento", p.descuento))
    }

    /**
     * hz:2eb4740a:D13: si la venta trae descuento, lo que «Ver detalles de la venta» dice debajo de los productos para que sumen lo cobrado, con
     * su signo: lo mismo que el papel, sin la cortesía, que ahí ya se ve en $0.00 (la de «Cobrar» se guarda a precio completo, con su descuento
     * aparte). Sin descuento, o si algo no cuadra, nada: sólo los productos, como siempre.
     */
    fun debajoDelDetalle(cobro: PaymentState.Success): List<Pair<String, BigDecimal>> = runCatching {
        fun dinero(texto: String?) = texto?.toBigDecimalOrNull() ?: BigDecimal.ZERO
        val renglones = cobro.orderItems.orEmpty()
        val papel = desdeLoCobrado(
            dinero(cobro.amount), dinero(cobro.tipAmount), dinero(cobro.discountAmount), renglones.map { it.totalPrice }, cobro.receipt?.cargo ?: BigDecimal.ZERO,
        )
        val rebajas = descuentosDelPapel(
            papel.copy(descuento = papel.descuento - renglones.filter { it.isCortesia }.sumOf { it.totalPrice }),
            (cobro.receipt?.descuentos ?: cobro.descuentos)?.filterNot { it.nombre == "Cortesía" },
        ).map { it.nombre to it.monto.negate() }
        if (rebajas.isEmpty()) rebajas else rebajas + listOf("Cargo" to papel.cargo, "Propina" to papel.propina).filter { it.second.signum() > 0 }
    }.getOrDefault(emptyList())

    /** Lo que imprime la PAX antes del divisor y el TOTAL, en el orden de las apps: Subtotal → Descuento → Cargo → leyenda → Propina. */
    fun renglonesPax(p: Papel, leyenda: List<String>, descuentos: List<DescuentoConNombre>? = null): List<String> = buildList {
        add(renglon("Subtotal:", "${ReportPaymentBlock.money(p.subtotal)} MXN"))
        descuentosDelPapel(p, descuentos).forEach { d ->
            val importe = "-${ReportPaymentBlock.money(d.monto)} MXN"
            // Un nombre que no cabe junto a su importe va arriba, completo, y el importe abajo a la derecha (como el ticket de las apps).
            if (d.nombre.length + 2 + importe.length <= ANCHO) add(renglon("${d.nombre}:", importe))
            else addAll(TextosDelPie.partirComoVino("${d.nombre}:", ANCHO) + importe.padStart(ANCHO))
        }
        if (p.cargo > BigDecimal.ZERO) add(renglon("Cargo:", "${ReportPaymentBlock.money(p.cargo)} MXN"))
        addAll(leyenda)
        if (p.propina > BigDecimal.ZERO) add(renglon("Propina:", "${ReportPaymentBlock.money(p.propina)} MXN"))
    }

    /** El extra de un producto: su nombre cede letras para que el precio quepa. */
    fun renglonDelExtra(nombre: String, precio: String): String =
        ReportPaymentBlock.dosColumnas("  + $nombre".take(minOf(22, ANCHO - 1 - precio.length)), precio)

    /** «Tarjeta (3):   $12,500.00», en el papel «RESUMEN DE PAGOS». */
    fun totalDelResumen(titulo: String, cuantos: Int, total: BigDecimal, unidad: String = ""): String =
        ReportPaymentBlock.dosColumnas("$titulo ($cuantos$unidad):", ReportPaymentBlock.money(total))

    /** «CANT DESCRIPCION IMPORTE» de la PAX. El nombre que no cabe en su columna sigue abajo: dos paquetes parecidos no se confunden. */
    fun renglonesDelProducto(cantidad: String, nombre: String, importe: String): List<String> {
        // Un importe largo le quita letras al nombre, nunca se corta. Quedan dos espacios: con uno, la Nexgo no separa las columnas.
        val columna = minOf(16, ANCHO - 8 - importe.length)
        return TextosDelPie.partirComoVino(nombre, columna).mapIndexed { i, parte ->
            if (i == 0) cantidad.padEnd(6, ' ') + parte.padEnd(columna, ' ') + importe.padStart(ANCHO - 6 - columna, ' ') else " ".repeat(6) + parte
        }
    }

    /** La nota del producto (ahí vienen las piezas de un paquete): por palabras, porque la PAX corta sin avisar lo que pasa del renglón. */
    fun renglonesDeNota(nota: String): List<String> = TextosDelPie.partirComoVino("(${nota.trim()})", ANCHO - 6).map { " ".repeat(6) + it }

    private fun renglon(etiqueta: String, importe: String) = etiqueta.padEnd((ANCHO - importe.length).coerceAtLeast(etiqueta.length + 1), ' ') + importe
}
