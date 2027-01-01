package com.jaac.avoqado_tpv.core.domain.automaticos

import java.math.BigDecimal
import java.util.Locale

/**
 * El descuento automático que le tocó a un renglón al agregarlo (hz:2eb4740a:D13): sólo se vuelve a decidir si cambia el cliente
 * ([PonAutomaticos.alCambiarDeCliente]). La [firma] es la del SERVIDOR y [agregadoEn], su hora (ISO-8601) al agregar el producto, aunque
 * el descuento haya entrado después. Con [montoCents] (pesos por pieza, D14) el [porcentaje] es 0. [grupoId] = de qué grupo de clientes es;
 * `null` = general.
 */
data class AutomaticoDelRenglon(
    val id: String,
    val nombre: String,
    val porcentaje: Double,
    val firma: String,
    val agregadoEn: String,
    val montoCents: Int? = null,
    val grupoId: String? = null,
) {

    /**
     * La rebaja del renglón completo ([baseCents] = precio + extras × cantidad), con la cuenta de ANDROID y el SERVIDOR: el % va sobre el
     * renglón, el monto una vez por pieza. Entre 0 y la base.
     */
    fun rebajaCents(baseCents: Long, piezas: Int): Long =
        (if (montoCents != null) montoCents.toLong() * piezas else Math.round(baseCents * porcentaje / 100.0)).coerceAtMost(baseCents).coerceAtLeast(0)

    /** «20», «12.5»: sin decimales de sobra y siempre con punto. */
    val porcentajeLeido: String get() = BigDecimal.valueOf(porcentaje).stripTrailingZeros().toPlainString()

    /** «Hora feliz (20 %)», «Cafés ($10 c/u)». Si el nombre ya lo dice («20% café», «$10 menos en cafés»), no se repite. */
    val etiqueta: String
        get() {
            if (montoCents != null) return etiquetaDelMonto(montoCents)
            val yaLoDice = Regex("(?<![\\d.,])${porcentajeLeido.replace(".", "[.,]")}\\s*%").containsMatchIn(nombre)
            return if (yaLoDice) nombre else "$nombre ($porcentajeLeido %)"
        }

    /** Sin centavos si son cero. «$100», «$10.50» y «$10,000» no cuentan como «$10». */
    private fun etiquetaDelMonto(centavos: Int): String {
        val pesos = String.format(Locale.US, if (centavos % 100 == 0) "%,.0f" else "%,.2f", centavos / 100.0)
        val yaLoDice = Regex("\\$\\s*${pesos.replace(",", ",?").replace(".", "[.,]")}([.,]00)?(?![.,]?\\d)").containsMatchIn(nombre)
        return if (yaLoDice) nombre else "$nombre ($$pesos c/u)"
    }
}

/** La misma rebaja para juntar renglones: regla, % o monto, y nombre. Dos renglones sin descuento también son iguales. */
fun AutomaticoDelRenglon?.esElMismoQue(otro: AutomaticoDelRenglon?): Boolean =
    this?.id == otro?.id && this?.porcentaje == otro?.porcentaje && this?.montoCents == otro?.montoCents && this?.nombre == otro?.nombre
