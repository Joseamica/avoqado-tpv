package com.jaac.avoqado_tpv.features.payment.domain

/**
 * 💵 D2 «Cobrar sin red» (21-oct-2026): las decisiones de «sólo efectivo», en un solo lugar y sin Android, para que
 * la navegación y los dos rieles (Blumon y AngelPay) usen la MISMA regla y se puedan probar sin pantalla.
 */

/**
 * ¿La tarjeta no puede cobrar por falta de red? Es la regla del toque de «Tarjeta» en Blumon (`cardPreflightBlocked`):
 * un negocio que no exige el servidor de Avoqado para la tarjeta sólo necesita internet en un cobro (sin orden, sin
 * venta serializada, no reembolso); en todo lo demás hace falta también el servidor.
 */
fun tarjetaSinRed(
    requiereServidorDeAvoqado: Boolean,
    esCobro: Boolean,
    hayInternet: Boolean,
    conexionCompleta: Boolean,
): Boolean = if (!requiereServidorDeAvoqado && esCobro) !hayInternet else !conexionCompleta

/**
 * Por qué «Método de pago» sale en sólo efectivo, o null si la tarjeta puede cobrar.
 *  - `soloEfectivo` (argumento del cobro) manda siempre: es fijo para la venta.
 *  - Un cobro que mandó el POS no ofrece efectivo ([ofreceEfectivo] = false): «sólo efectivo» lo dejaría sin salida y
 *    sin el reloj de abandono H.3, que sólo arma un `Error`. Ahí se conservan los caminos de antes (sin motivo).
 *  - Si no, sin red para la tarjeta o con las cuentas de respaldo sin refrescar (con ésas nunca se cobra con tarjeta).
 *  - Con red pero sin ninguna cuenta de pago en la terminal ([sinCuentas], hz:24d26862:D6), lo mismo con su propio texto.
 */
fun decidirMotivoSinTarjeta(
    soloEfectivo: Boolean,
    ofreceEfectivo: Boolean,
    tarjetaSinRed: Boolean,
    cuentasDeRespaldo: Boolean,
    sinCuentas: Boolean = false,
): String? = when {
    soloEfectivo -> MOTIVO_SIN_TARJETA
    !ofreceEfectivo -> null
    tarjetaSinRed || cuentasDeRespaldo -> MOTIVO_SIN_TARJETA
    sinCuentas -> MOTIVO_SIN_CUENTA
    else -> null
}

/**
 * ¿La entrada desde Cobrar se salta la espera del lector de Blumon (y el cobro va en sólo efectivo)? Sólo cuando
 * esperar no serviría: hay lector Blumon (PAX), todavía no está listo (sin red no termina de prepararse) y la tarjeta
 * tampoco podría cobrar por falta de red ([tarjetaSinRed]). Con red, la tarjeta espera al lector como siempre.
 */
fun cobrarSaltaElLector(hayLectorBlumon: Boolean, lectorListo: Boolean, tarjetaSinRed: Boolean): Boolean =
    hayLectorBlumon && !lectorListo && tarjetaSinRed

/**
 * ¿La ruta de pago Blumon espera al lector antes de mostrarse? No con un cobro en sólo efectivo, y nunca encima de una pantalla que
 * [yaCobro] (hz:nube0000:na572d47, 24-nov): la renovación diaria del SDK apaga «lector listo» con el recibo «Total pagado» a la vista,
 * y la espera lo tapaba y, si la preparación fallaba, regresaba sola al carrito de la venta ya cobrada. Antes de cobrar, como siempre.
 */
fun rutaDePagoEsperaAlLector(hayLectorBlumon: Boolean, lectorListo: Boolean, soloEfectivo: Boolean, yaCobro: Boolean = false): Boolean =
    hayLectorBlumon && !lectorListo && !soloEfectivo && !yaCobro

/** ¿La pantalla de cobro ya cobró? Su recibo, su impresión o la verificación de la venta: el dinero ya entró. */
fun PaymentState.yaCobro(): Boolean =
    this is PaymentState.Success || this is PaymentState.Printing || this is PaymentState.PrintError || this is PaymentState.Verifying

/**
 * ¿Hay un lector que esperar? Sin ninguna cuenta de pago (el SERVIDOR contestó «0 cuentas»; `null` = todavía no se sabe) la tarjeta no puede
 * cobrar, y en producción el lector nunca termina de prepararse (Blumon no conoce la serie de respaldo): esperarlo tapaba el Inicio y no
 * dejaba cobrar ni en efectivo (hz:24d26862:D6, auditoría r1 #1).
 */
fun hayLectorQueEsperar(hayLectorBlumon: Boolean, cuentas: List<*>?): Boolean = hayLectorBlumon && cuentas?.isEmpty() != true

/** El lector no debe impedir entrar a las funciones locales del Inicio. */
internal fun inicioEsperaAlLector(hayLectorBlumon: Boolean, lectorPendiente: Boolean, sinConexion: Boolean): Boolean =
    hayLectorBlumon && lectorPendiente && !sinConexion

/**
 * Segunda línea de «Confirmar pago en efectivo», o null si no hay nada que avisar. [conectado] es internet Y servidor. Con conexión
 * no se promete nada: al empezar una caída el monitor todavía no lo sabe. Sin ella sólo se dice lo que ya es cierto (el efectivo se
 * guarda en la terminal antes de cualquier envío), sin prometer cuándo sube: el servidor aún puede rechazarlo.
 */
fun avisoAlConfirmarEfectivo(conectado: Boolean): String? =
    if (conectado) null else "Sin conexión: se guarda en la terminal."
