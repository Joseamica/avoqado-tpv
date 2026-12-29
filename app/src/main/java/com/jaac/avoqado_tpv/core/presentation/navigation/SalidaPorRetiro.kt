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

    /**
     * [suPantalla]: sigue en la que tenía al enterarse, o en la que movió dinero por última vez. [sinCobroMs]: cuánto lleva retirada y sin cobro.
     *
     * En ésa ve su «Aprobado» y su recibo, y el reembolso de la NEXGO termina de registrarse: sale ella, con el tope de D20. También puede acabar de
     * cobrar ESA cuenta (el resto tras un abono, «Intentar de nuevo»): deja lo mismo que haberla cobrado un minuto antes del retiro, y frenarlo al
     * guardar rechazaba el efectivo ya recibido (Codex r3 #1, r4 #1). Así lo eligió el founder (28-dic):
     * docs/audit/2026-12-28-retirada-app-abierta/direccion.md. En cuanto pasa a otra pantalla se cierra, aunque también sea de cobro: la
     * cuenta original al deshacer una separación, un «Nuevo Pago», la mesa que quedó debajo de un cobro de la tablet (r5 #1 a #3).
     */
    fun toca(ruta: String?, kiosco: Boolean, suPantalla: Boolean, cobroEnCurso: Boolean, dineroEnCurso: Boolean, sinCobroMs: Long): Boolean = when {
        dineroEnCurso -> false
        kiosco -> !cobroEnCurso
        ruta == null || ruta == NavRoute.Splash.route || ruta == NavRoute.Activation.route -> false
        suPantalla && ruta in RUTAS_DEL_COBRO -> !cobroEnCurso && sinCobroMs >= SalidaAlPin.TOPE_MS
        else -> true
    }
}
