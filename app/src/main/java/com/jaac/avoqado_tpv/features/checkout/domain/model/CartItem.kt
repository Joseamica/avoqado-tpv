package com.jaac.avoqado_tpv.features.checkout.domain.model

import androidx.compose.runtime.Immutable
import com.jaac.avoqado_tpv.core.domain.automaticos.Agregado
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.Decidido
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.features.checkout.domain.juntarExtrasRepetidos
import java.util.UUID

/**
 * A line item in the unified cart.
 *
 * Money is held in integer cents to mirror avoqado-android. Conversion to
 * BigDecimal happens at the boundary where the cart talks to TPV's
 * [com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository].
 */
@Immutable
data class CartItem(
    val id: String = UUID.randomUUID().toString(),
    val type: CartItemType,
    val name: String,
    val subtitle: String? = null,
    val unitPriceCents: Int,
    val quantity: Int = 1,
    val imageUrl: String? = null,
    val colorHex: String? = null,
    val categoryId: String? = null,

    // Customizations
    val selectedModifiers: List<SelectedModifier> = emptyList(),
    val itemNote: String? = null,
    val priceAdjustmentCents: Int? = null, // overrides unitPriceCents when set
    val isCortesia: Boolean = false,
    val cortesiaReason: String? = null,
    val itemDiscountId: String? = null,

    /**
     * `catalogAt` (hora del SERVIDOR, ISO) del catálogo con que se AGREGÓ esta línea. Se congela aquí al agregar el producto y no se
     * vuelve a leer del catálogo vigente: es lo que el servidor usa para reconocer el precio que vio el cliente. null = importe
     * tecleado, producto de un servidor viejo o un carrito guardado antes de este campo (viaja sin precio visto).
     */
    val catalogAt: String? = null,

    /**
     * hz:2eb4740a:D13: el descuento que se puso solo al agregarlo, o al cambiar de cliente ([alCambiarDeCliente]). Se queda aquí aunque se
     * quite o algo lo tape: así puede volver.
     */
    val automatico: AutomaticoDelRenglon? = null,
    val automaticoQuitado: Boolean = false,
    /** hz:2eb4740a:D14: la hora del SERVIDOR al agregarlo, lleve o no descuento. */
    val agregadoEn: String? = null,
    /** Los que se le quitaron y ya no trae: no le vuelven solos. */
    val automaticosQuitados: Set<String> = emptySet(),
) {
    init {
        // Cortesía already wipes the line to $0; layering a per-item discount
        // on top is meaningless and the backend rejects it with 400. Enforce
        // the mutex here so the UI cannot compose an invalid cart even by
        // programming error.
        require(!(isCortesia && itemDiscountId != null)) {
            "CartItem cannot be both cortesía and have an itemDiscountId"
        }
    }

    /** Modifiers contribute to price per-unit, multiplied by quantity. */
    val modifiersPriceCents: Int
        get() = selectedModifiers.sumOf { it.priceInCents } * quantity

    /** When the operator overrides the unit price, this wins. */
    val effectiveUnitPriceCents: Int
        get() = priceAdjustmentCents ?: unitPriceCents

    /** El automático que se enseña, puesto o quitado: una cortesía, otro descuento del renglón o un precio a mano lo tapan. Uno de $0.00 no cuenta. */
    val automaticoALaVista: AutomaticoDelRenglon?
        get() = automatico?.takeIf {
            !isCortesia && itemDiscountId == null && priceAdjustmentCents == null && it.rebajaCents(grossLineCents().toLong(), quantity) > 0
        }

    /** El que rebaja ahora: es el que viaja y el que se imprime. */
    val automaticoVigente: AutomaticoDelRenglon?
        get() = automaticoALaVista?.takeIf { !automaticoQuitado }

    /** Nunca se guarda en dinero: sale del precio que tenga el renglón. */
    val rebajaAutomaticaCents: Int
        get() = automaticoVigente?.rebajaCents(grossLineCents().toLong(), quantity)?.toInt() ?: 0

    /**
     * Final line total in cents. Cortesía wipes the line to zero — operators
     * still see the original price in the UI but the math collapses to 0.
     */
    val totalPriceCents: Int
        get() = if (isCortesia) 0 else grossLineCents() - rebajaAutomaticaCents

    /** "Salsa picante, Sin cebolla" — for inline UI display under the name. A repeated extra reads "2x Verde" (hz:5fad4f26:D9). */
    val modifiersSummary: String?
        get() {
            val names = juntarExtrasRepetidos(selectedModifiers)
            return if (names.isEmpty()) null else names.joinToString(", ")
        }

    val hasCustomizations: Boolean
        get() = selectedModifiers.isNotEmpty() ||
            itemNote != null ||
            priceAdjustmentCents != null ||
            isCortesia
}

/**
 * Bruto de la línea: (precio + extras) × cantidad ANTES de descuentos. En cortesía NO es 0 (el total sí). Lo usan el `subtotal` del
 * pedido y el renglón del ticket de una venta guardada.
 */
fun CartItem.grossLineCents(): Int =
    (effectiveUnitPriceCents + selectedModifiers.sumOf { it.priceInCents }) * quantity

/** hz:2eb4740a:D14: todos los que se le quitaron, también el que trae: con ellos el SERVIDOR no se los vuelve a poner. */
val CartItem.quitadas: Set<String> get() = automaticosQuitados + listOfNotNull(automatico?.id?.takeIf { automaticoQuitado })

/**
 * hz:2eb4740a:D14: el renglón cuando el cliente de la venta pasa a ser de [grupoId] (`null` = sin cliente, o sin grupo). También se decide por
 * debajo de una cortesía, otro descuento o un precio a mano, y con el precio del catálogo: es lo que vuelve al deshacerlos.
 */
fun CartItem.alCambiarDeCliente(pon: PonAutomaticos, grupoId: String?): CartItem {
    val producto = type as? CartItemType.ProductItem ?: return this
    val baseCents = copy(priceAdjustmentCents = null).grossLineCents().toLong()
    val queda = pon.alCambiarDeCliente(
        Agregado(producto.productId, categoryId, unitPriceCents.toLong(), catalogAt, agregadoEn, baseCents, quantity),
        Decidido(automatico, automaticoQuitado, automaticosQuitados),
        grupoId,
    )
    return copy(automatico = queda.automatico, automaticoQuitado = queda.quitado, automaticosQuitados = queda.quitadas)
}
