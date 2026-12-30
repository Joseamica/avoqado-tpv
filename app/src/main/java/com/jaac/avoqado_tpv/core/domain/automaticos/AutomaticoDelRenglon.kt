package com.jaac.avoqado_tpv.core.domain.automaticos

import java.math.BigDecimal

/**
 * El descuento automático que le tocó a un renglón al agregarlo (hz:2eb4740a:D13): se decide esa vez y nada lo recalcula. La [firma] es la
 * del SERVIDOR y [agregadoEn], su hora (ISO-8601) en ese momento. Con [montoCents] (pesos por pieza, D14) el [porcentaje] es 0.
 */
data class AutomaticoDelRenglon(
    val id: String,
    val nombre: String,
    val porcentaje: Double,
    val firma: String,
    val agregadoEn: String,
    val montoCents: Int? = null,
) {

    /** La rebaja sobre el renglón completo (precio + extras × cantidad), con la cuenta de ANDROID y el SERVIDOR. Entre 0 y la base. */
    fun rebajaCents(baseCents: Long): Long = Math.round(baseCents * porcentaje / 100.0).coerceAtMost(baseCents).coerceAtLeast(0)

    /** «20», «12.5»: sin decimales de sobra y siempre con punto. */
    val porcentajeLeido: String get() = BigDecimal.valueOf(porcentaje).stripTrailingZeros().toPlainString()

    /** «Hora feliz (20 %)». Si el nombre ya dice su porcentaje («20% café»), no se repite. */
    val etiqueta: String
        get() {
            val yaLoDice = Regex("(?<![\\d.,])${porcentajeLeido.replace(".", "[.,]")}\\s*%").containsMatchIn(nombre)
            return if (yaLoDice) nombre else "$nombre ($porcentajeLeido %)"
        }
}

/** La misma rebaja para juntar renglones: regla, % y nombre. Dos renglones sin descuento también son iguales. */
fun AutomaticoDelRenglon?.esElMismoQue(otro: AutomaticoDelRenglon?): Boolean =
    this?.id == otro?.id && this?.porcentaje == otro?.porcentaje && this?.nombre == otro?.nombre
