package com.jaac.avoqado_tpv.features.tables.domain.model

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Un descuento elegible para la cuenta actual — espejo de
 * `AvailableDiscount` (`avoqado-server src/services/tpv/discount.tpv.service.ts:21-31`),
 * ya filtrado por el server (elegibilidad + no repetir uno ya aplicado). Ver
 * KDoc de [com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableDiscountDto]
 * para el porqué de [requiresApproval].
 */
data class AvailableDiscount(
    val id: String,
    val name: String,
    /** PERCENTAGE | FIXED_AMOUNT | COMP. */
    val type: String,
    val value: BigDecimal,
    val requiresApproval: Boolean,
    val estimatedSavings: BigDecimal,
    /** D51: por qué QUIEN ESTÁ EN LA TERMINAL no la puede tocar (el SERVIDOR lo marca con `missingPermission`); null = sí puede. */
    val bloqueadaPor: String? = null,
    /**
     * D2 (hz:2a215c44:D2): es de TODA la cuenta (`scope` ORDER, o sin ámbito: SERVIDOR viejo). Sólo ésos los sabe APLICAR la cola
     * sin red del SERVIDOR; uno de producto, categoría, grupo de clientes o 2x1 se encola igual, pero sin red no se da por guardado:
     * el reenvío sólo lo acepta si la cuenta ya lo trae (ver `TablesRepository.applyDiscount`).
     */
    val deCuenta: Boolean = true,
) {
    /** La razón que pinta la fila apagada; null = se puede tocar. */
    val razonApagado: String?
        get() = if (requiresApproval) "Requiere autorización de gerente" else bloqueadaPor

    val valueDisplay: String
        get() = when (type) {
            "PERCENTAGE" -> "${value.setScale(0, RoundingMode.HALF_UP).toPlainString()}%"
            "COMP" -> "Cortesía"
            else -> "$${value.setScale(2, RoundingMode.HALF_UP).toPlainString()}"
        }

    val savingsDisplay: String
        get() = "-$${estimatedSavings.setScale(2, RoundingMode.HALF_UP).toPlainString()}"
}
