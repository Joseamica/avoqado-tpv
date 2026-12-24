package com.jaac.avoqado_tpv.features.tables.domain.model

import java.math.BigDecimal

/**
 * Un cargo por servicio del catálogo del venue — espejo de `listServiceCharges`
 * (`avoqado-server src/services/mobile/service-charge.mobile.service.ts`). Ver
 * KDoc de [com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableServiceChargeDto]
 * para el porqué de [autoApplyMinCovers] y la diferencia con [AvailableDiscount]
 * (esta lista NO está filtrada por elegibilidad de una cuenta puntual).
 */
data class AvailableServiceCharge(
    val id: String,
    val name: String,
    /** PERCENTAGE | FIXED_AMOUNT. */
    val type: String,
    val value: BigDecimal,
    val taxable: Boolean,
    val autoApplyMinCovers: Int?,
) {
    val valueDisplay: String
        get() = when (type) {
            "PERCENTAGE" -> "${value.stripTrailingZeros().toPlainString()}%"
            else -> pesos(value)
        }

    /** "Automático desde 6 personas" — null cuando el cargo es SOLO manual. */
    val autoApplyDisplay: String?
        get() = autoApplyMinCovers?.let { "Automático desde $it personas" }
}
