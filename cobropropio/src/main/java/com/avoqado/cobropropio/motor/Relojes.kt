package com.avoqado.cobropropio.motor

/**
 * Los plazos del motor, en milisegundos del reloj monotónico (Global Constraints). Antes de salir todo vence como
 * `NO_SALIO`; desde t0 (el commit de `ENVIADO`) corren los demás. El `connectTimeout` de 3 s vive en el transporte.
 */
internal data class Relojes(
    val esperaSesion: Long = 15_000,
    val esperaLectura: Long = 30_000,
    val esperaRespuesta: Long = 15_000,
    val peorCasoCajera: Long = 30_000,
    val esperaReverso: Long = 10_000,
    /** 9e #1: una vuelta sin red muere en 2–3 s (el connect corta a los 3 s); una pausa larga se come la red que regresa. */
    val pausaEntreReversos: Long = 1_000,
    /** El último byte de un reverso se escribe antes de t0 + 45 s: un esfuerzo de puntualidad, no la corrección (parada 2). */
    val techoDelReverso: Long = 45_000,
    // C12 (Task 3): los plazos absolutos desde t0. Los dos de la venta van al transporte desde aquí; los demás, en las Tasks 5 y 6.
    /** El primer byte de la venta sale antes de t0 + 5 s; después, ni uno (y un corte sin bytes es `NoEnviada`). */
    val primerByteVenta: Long = 5_000,
    /** Una venta empezada a tiempo termina de escribir su cuerpo antes de t0 + 10 s. */
    val envioVenta: Long = 10_000,
    val limiteCompromiso: Long = 40_000,
    /** Lo más que escribe UNA vuelta del reverso desde que empieza (nunca después del techo). */
    val envioVuelta: Long = 5_000,
    /** Task 9 (§4, «Guardar un resultado leído»): lo leído se intenta guardar hasta `t0 +` esto, cada [pausaDelGuardado]. */
    val guardadoHasta: Long = 60_000,
    val pausaDelGuardado: Long = 1_000,
    val plazoToque: Long = 60_000,
    /** Bloque 2: una venta por chip pasa el punto sin retorno antes de esto desde su `Leida` (el NIP se tardó lo que se tardó). */
    val margenDelChip: Long = 15_000,
) {
    /**
     * r2 familia E: una vuelta del reverso que empezó antes del techo puede seguir escribiendo hasta `esperaReverso` después.
     * El veto de renovar llaves y la reserva de la sesión cuentan hasta `t0 +` esto (reemplaza el ruling de r1 c1).
     */
    val finDelVeto: Long get() = techoDelReverso + esperaReverso
}
