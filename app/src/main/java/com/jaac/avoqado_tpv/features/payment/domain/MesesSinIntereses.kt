package com.jaac.avoqado_tpv.features.payment.domain

/** Por qué una venta a meses no pasó, cuando se sabe: decide qué botones sirven ([botonesDeMeses]). */
enum class NoDeMeses { LA_TARJETA, EL_CHIP, EL_PLAZO }

/** Las mismas palabras en la espera, en «Cobrado» y en el ticket. */
internal fun textoDeMeses(meses: Int): String = "$meses meses sin intereses"

/** Las mismas palabras en la ventana que lo pregunta y en la espera. */
internal const val DE_CONTADO = "Pago de contado"

/** Lo que se lee junto al importe mientras se cobra; `null` = el comercio no ofrece meses y no hay nada que aclarar. */
internal fun textoDelPlazo(meses: Int?, hayMeses: Boolean): String? = when {
    meses != null -> textoDeMeses(meses)
    hayMeses -> DE_CONTADO
    else -> null
}

internal fun textoDelNo(no: NoDeMeses, meses: Int): String = when (no) {
    NoDeMeses.LA_TARJETA -> "Esta tarjeta no acepta meses sin intereses"
    NoDeMeses.EL_CHIP -> "Esta terminal no puede cobrar a meses con esta tarjeta; de contado, acércala"
    NoDeMeses.EL_PLAZO -> "Los ${textoDeMeses(meses)} no están disponibles"
}

/** Los botones de un cobro que no pasó: lo que dice el de reintentar (`null` = no sale) y si sale «Cobrar de contado». */
internal data class BotonesDeMeses(val reintentar: String?, val deContado: Boolean)

/**
 * De contado, los de hoy. A meses, cada botón dice qué va a cobrar, y no se ofrece el que volvería a fallar: si no están los meses, otra
 * tarjeta tampoco pasaría; sin red tampoco pasaría de contado (ahí ya sale «Cobrar en Efectivo»). Sin [PaymentState.Error.canRetry] (un
 * cobro en duda) ninguno, y volver a registrar un efectivo ya recibido no es un cobro a meses.
 */
internal fun botonesDeMeses(error: PaymentState.Error): BotonesDeMeses {
    val meses = error.context?.takeIf { it.reintentoDeEfectivo == null }?.selectedMsiMonths
    return when {
        !error.canRetry -> BotonesDeMeses(null, deContado = false)
        meses == null -> BotonesDeMeses("Reintentar", deContado = false)
        error.noDeMeses == NoDeMeses.EL_PLAZO -> BotonesDeMeses(null, deContado = true)
        error.noDeMeses != null -> BotonesDeMeses("Usar otra tarjeta a $meses meses", deContado = true)
        else -> BotonesDeMeses("Reintentar a $meses meses", deContado = !error.showCashFallback)
    }
}
