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

    /** El lector es del motor y el motor todavía no cobra esta venta: [texto] dice cuál y qué hacer. */
    data class TodaviaNo(val texto: String) : EleccionDelMotor
}

/**
 * Pura y síncrona (D1, D3). En un proceso del SDK (`lectorDelMotor = false`) siempre `ComoHoy`, aunque la caché traiga la
 * bandera: ahí el motor sólo recupera. Con el lector del motor nunca `ComoHoy`, porque el SDK de Blumon no arrancó (dirección B):
 * sin afiliación, `NoSePudoPreparar`; un cobro del POS o a meses, `TodaviaNo`; otra cuenta, serie o `posId` que la afiliación,
 * `NoSePudoPreparar`. Hito 3: una cuenta (Cobrar, Mesas, folio, venta serializada) y la propina van con el motor como Pago rápido.
 */
fun eleccionDelMotor(
    config: TerminalConfigData?,
    conSolicitudDelPos: Boolean,
    msi: Int?,
    cuentaElegida: String?,
    serieElegida: String?,
    posIdElegido: String?,
    lectorDelMotor: Boolean,
): EleccionDelMotor {
    if (!lectorDelMotor) return EleccionDelMotor.ComoHoy
    val af = afiliacionDelMotor(config) ?: return EleccionDelMotor.NoSePudoPreparar
    if (conSolicitudDelPos) return EleccionDelMotor.TodaviaNo(TextosDelMotor.SIN_COBROS_DE_LA_TABLET)
    if (msi != null) return EleccionDelMotor.TodaviaNo(TextosDelMotor.SIN_MESES)
    if (cuentaElegida != af.merchantAccountId || serieElegida != af.serieBlumon || posIdElegido != af.posId) {
        return EleccionDelMotor.NoSePudoPreparar
    }
    return EleccionDelMotor.ConElMotor(af)
}
