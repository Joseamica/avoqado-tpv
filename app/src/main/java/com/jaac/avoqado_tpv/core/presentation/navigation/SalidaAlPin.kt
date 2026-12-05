package com.jaac.avoqado_tpv.core.presentation.navigation

import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder.Retencion

/**
 * hz:b0c28cec:D20 (founder, 4-dic: «A»): si la sesión muere («Cerrar sesión en todos lados») con la tarjeta ya en el banco,
 * registrándose o con su resultado a la vista, la terminal NO salta al PIN: la cajera ve su «Aprobado» y su recibo. Salta en
 * cuanto sale de ese resultado. Lo autenticado nuevo no pasa igual: la sesión ya se borró del aparato.
 */
internal object SalidaAlPin {
    /** A los 10 min la clienta ya se fue (la misma ventana de los avisos de cobros pendientes): al PIN aunque siga ahí. */
    const val TOPE_MS = 10 * 60 * 1000L

    const val MOTIVO_SIN_SESION = "La sesión de la terminal se cerró; alguien debe entrar con su PIN"

    private val RUTAS_DE_COBRO = setOf(NavRoute.Payment.route, NavRoute.AngelPayPayment.route)

    /** ¿Se aplaza el salto al PIN? El kiosco (legacy) no aplaza. */
    fun aplazar(ruta: String?, kiosco: Boolean, retencion: Retencion): Boolean =
        !kiosco && ruta in RUTAS_DE_COBRO && retencion.activa

    /** ¿Ya salió del resultado que se retuvo con [marca]? (otra pantalla, se soltó, o se soltó y empezó otro cobro) */
    fun yaSalio(ruta: String?, retencion: Retencion, marca: Long): Boolean =
        ruta !in RUTAS_DE_COBRO || !retencion.activa || retencion.vecesSoltada != marca
}
