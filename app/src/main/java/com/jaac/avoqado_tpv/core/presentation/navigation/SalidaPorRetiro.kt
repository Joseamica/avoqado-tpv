package com.jaac.avoqado_tpv.core.presentation.navigation

/**
 * hz:44e1b3e6:D1: Avoqado retiró la terminal con la app abierta (`isDeviceActivated()` ya dice que no). Se va sola a «Activar Terminal»
 * desde cualquier pantalla, pero nunca corta un cobro ni un reembolso, y deja ver su resultado.
 */
internal object SalidaPorRetiro {
    const val REVISION_MS = 2_000L

    /** Lo que se le contesta al POS que le manda un cobro a esta terminal. */
    const val MOTIVO = "Avoqado retiró esta terminal; cobra en otra"

    /** Donde se cobra y se ve el resultado: también el efectivo de Mesas (se guarda y enseña su recibo en `table_checkout`) y el saldo de regalo. */
    val RUTAS_DEL_COBRO: Set<String> by lazy {
        NavRoute.RUTAS_DEL_COBRO_CON_TARJETA + NavRoute.TableCheckout.route + NavRoute.SaldoDeRegalo.route
    }

    /** [sinCobroMs]: cuánto lleva retirada y sin nada en curso. */
    fun toca(ruta: String?, kiosco: Boolean, cobroEnCurso: Boolean, sinCobroMs: Long): Boolean = when {
        cobroEnCurso -> false
        kiosco -> true
        ruta == null || ruta == NavRoute.Splash.route || ruta == NavRoute.Activation.route -> false
        // Aquí ve su «Aprobado» y su recibo, y el reembolso de la NEXGO termina de registrarse: sale ella, con el tope de D20. Puede acabar de
        // cobrar ESA cuenta (el resto tras un abono, «Intentar de nuevo»): es lo mismo que haberla cobrado un minuto antes del retiro. Frenarlo al
        // guardar rechazaba el efectivo ya recibido (Codex r3 #1 y r4 #1). Otra venta sale de estas rutas, y ahí se cierra.
        ruta in RUTAS_DEL_COBRO -> sinCobroMs >= SalidaAlPin.TOPE_MS
        else -> true
    }
}
