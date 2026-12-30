package com.jaac.avoqado_tpv.features.checkout.domain

import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/**
 * 💵 «Cobrar» sin red: los renglones del ticket de una venta guardada, como los pide el impresor (`PrinterManager.printReceipt` y el
 * ticket de AngelPay), armados de SUS renglones (`ticket_json`) y nunca del catálogo ni de la red. `orderId` = la llave (no hay orden
 * todavía); cada extra con su tipo guardado (`MULTIPLE_CHOICE` si el guardado no se reconoce). El importe del renglón es el que se
 * cobró (en cortesía, $0), menos el que se rebajó solo: ése va a precio completo y su descuento, aparte ([descuentosParaImprimir]).
 */
fun renglonesParaImprimir(venta: VentaLocal): List<OrderItem> = venta.renglones.map { r ->
    OrderItem(
        id = r.externalId,
        orderId = venta.llave,
        productId = "",
        productName = r.nombre,
        productSku = null,
        quantity = r.cantidad,
        unitPrice = pesos(r.enElPapelCents).divide(BigDecimal(r.cantidad.coerceAtLeast(1)), 2, RoundingMode.HALF_UP),
        totalPrice = pesos(r.enElPapelCents),
        modifiers = r.extras.map { e ->
            ProductModifier(
                id = e.id,
                name = e.nombre,
                // Un extra gratis va como ZERO exacto (`formattedPrice` ya lo lee con signum: sale «Gratis» con cualquier escala).
                priceAdjustment = if (e.precioCents == 0) BigDecimal.ZERO else pesos(e.precioCents),
                type = runCatching { ModifierType.valueOf(e.tipo) }.getOrDefault(ModifierType.MULTIPLE_CHOICE),
            )
        },
        notes = r.nota,
        isCortesia = r.enElPapelCents == 0 && r.brutoCents > 0,
        kitchenStatus = KitchenStatus.PENDING,
        createdAt = Instant.ofEpochMilli(venta.createdAtLocal),
        sentToKitchenAt = null,
    )
}

/** El descuento de la cuenta en el papel: lo que los renglones suman de más sobre lo cobrado (nunca negativo). */
fun descuentoParaImprimir(venta: VentaLocal): BigDecimal =
    pesos((venta.renglones.sumOf { it.enElPapelCents } - venta.totalCents).coerceAtLeast(0))

/**
 * hz:2eb4740a:D13: ese descuento con sus nombres: los que se pusieron solos, juntos los que se llaman igual, y lo demás como «Descuento».
 * Null si ninguno se puso solo: el papel de siempre.
 */
fun descuentosParaImprimir(venta: VentaLocal): List<DescuentoConNombre>? {
    val solos = venta.renglones.filter { it.descuentoAutomatico != null }.groupBy { it.descuentoAutomatico.orEmpty() }
        .map { (nombre, suyos) -> DescuentoConNombre(nombre, pesos(suyos.sumOf { it.descuentoAutomaticoCents ?: 0 })) }
        .ifEmpty { return null }
    val resto = descuentoParaImprimir(venta) - solos.sumOf { it.monto }
    return if (resto.signum() > 0) solos + DescuentoConNombre("Descuento", resto) else solos
}

private val RenglonDeTicket.enElPapelCents: Int get() = totalCents + (descuentoAutomaticoCents ?: 0)

private fun pesos(cents: Int): BigDecimal = BigDecimal.valueOf(cents.toLong(), 2)
