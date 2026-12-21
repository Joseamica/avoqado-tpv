package com.jaac.avoqado_tpv.features.tables.domain.model

/** Naranja desde [orangeMinutes] y rojo desde [redMinutes] de la cuenta abierta más vieja de la mesa (ajuste de la sucursal, en el panel). */
data class TableTimeColors(val enabled: Boolean = false, val orangeMinutes: Int = 45, val redMinutes: Int = 90)
