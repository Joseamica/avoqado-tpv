package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFlowOrigin

/** Por dónde va un cobro con tarjeta de la PAX (Task 7). */
sealed interface EleccionDelMotor {
    /** El camino del SDK de hoy, sin un solo cambio. */
    data object ComoHoy : EleccionDelMotor

    /** Pago rápido sin contacto con el motor propio y esta afiliación. */
    data class ConElMotor(val af: AfiliacionDelMotor) : EleccionDelMotor

    /** «No se pudo preparar el cobro.»: el lector es del motor, pero esta venta no puede ir por él. */
    data object NoSePudoPreparar : EleccionDelMotor

    /** «Con tarjeta, esta terminal sólo cobra Pago rápido…»: el lector es del motor y esta venta no es Pago rápido. */
    data object SoloPagoRapido : EleccionDelMotor
}

/**
 * Pura y síncrona (D1, D3). En un proceso del SDK (`lectorDelMotor = false`) siempre `ComoHoy`, aunque la caché traiga la
 * bandera: ahí el motor sólo recupera. Con el lector del motor nunca `ComoHoy`, porque el SDK de Blumon no arrancó (dirección B):
 * sin afiliación, `NoSePudoPreparar`; lo que no es Pago rápido (orden, cobro del POS, MSI, propina, otro origen o el «Test
 * Payment»), `SoloPagoRapido`; otra cuenta, serie o `posId` que la afiliación, `NoSePudoPreparar`.
 */
fun eleccionDelMotor(
    config: TerminalConfigData?,
    orderId: String?,
    conSolicitudDelPos: Boolean,
    msi: Int?,
    propinaCentavos: Long,
    origen: PaymentFlowOrigin,
    isSkipReviewFlow: Boolean,
    cuentaElegida: String?,
    serieElegida: String?,
    posIdElegido: String?,
    lectorDelMotor: Boolean,
): EleccionDelMotor {
    if (!lectorDelMotor) return EleccionDelMotor.ComoHoy
    val af = afiliacionDelMotor(config) ?: return EleccionDelMotor.NoSePudoPreparar
    if (orderId != null || conSolicitudDelPos || msi != null || propinaCentavos > 0 || origen != PaymentFlowOrigin.FAST || isSkipReviewFlow) {
        return EleccionDelMotor.SoloPagoRapido
    }
    if (cuentaElegida != af.merchantAccountId || serieElegida != af.serieBlumon || posIdElegido != af.posId) {
        return EleccionDelMotor.NoSePudoPreparar
    }
    return EleccionDelMotor.ConElMotor(af)
}
