package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData

/** Por dónde va un cobro con tarjeta de la PAX (Task 7). */
sealed interface EleccionDelMotor {
    /** El camino del SDK de hoy, sin un solo cambio. */
    data object ComoHoy : EleccionDelMotor

    /** La venta va con el motor propio y esta afiliación. */
    data class ConElMotor(val af: AfiliacionDelMotor) : EleccionDelMotor

    /** «No se pudo preparar el cobro.»: el lector es del motor, pero esta venta no puede ir por él. */
    data object NoSePudoPreparar : EleccionDelMotor
}

/**
 * Pura y síncrona (D1, D3). En un proceso del SDK (`lectorDelMotor = false`) siempre `ComoHoy`, aunque la caché traiga la
 * bandera: ahí el motor sólo recupera. Con el lector del motor nunca `ComoHoy`, porque el SDK de Blumon no arrancó (dirección B), y por
 * eso tampoco mira la bandera: apagado, cobra con el motor hasta reiniciar. Sin afiliación, o con otra cuenta, serie o `posId` que la
 * suya, `NoSePudoPreparar`. Hito 3: una cuenta (Cobrar, Mesas, folio, venta serializada), la propina, lo que manda la tablet y los meses
 * sin intereses van con el motor como un Pago rápido de contado.
 */
fun eleccionDelMotor(
    config: TerminalConfigData?,
    cuentaElegida: String?,
    serieElegida: String?,
    posIdElegido: String?,
    lectorDelMotor: Boolean,
): EleccionDelMotor {
    if (!lectorDelMotor) return EleccionDelMotor.ComoHoy
    val af = afiliacionDelMotor(config, conBandera = false) ?: return EleccionDelMotor.NoSePudoPreparar
    if (cuentaElegida != af.merchantAccountId || serieElegida != af.serieBlumon || posIdElegido != af.posId) {
        return EleccionDelMotor.NoSePudoPreparar
    }
    return EleccionDelMotor.ConElMotor(af)
}
