package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.Ocupacion
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.domain.NoDeMeses
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.shift.domain.ShiftBelonging
import java.math.BigDecimal

/** Los textos de la pantalla de cobro con el lector del motor (Global Constraints, «Pantallas»). Los del chip, en [TextosDelChip]. */
internal object TextosDelMotor {
    const val NO_SE_PUDO_PREPARAR = "No se pudo preparar el cobro."
    const val SE_ESTA_TERMINANDO = "No se pudo preparar el cobro. Se está terminando el cobro anterior; intenta en un minuto."
    const val NO_SE_PUDO_TERMINAR = "No se pudo terminar el cobro."
    /** C14: el motor todavía termina la venta anterior y la siguiente espera a que quede libre. Texto exacto del founder. */
    const val TERMINANDO_EL_ANTERIOR = "Terminando el cobro anterior…"
    /** El texto con que arranca la preparación de la venta (`startPayment`), reusado mientras el motor no termina una anterior. */
    const val INICIANDO_PAGO = "Iniciando pago..."
}

/** C14: la venta espera al motor; «Terminando el cobro anterior…» sólo si de verdad termina una anterior (revisión de la Task 16). */
internal fun textoDeLaEspera(ocupacion: Ocupacion): String =
    if (ocupacion == Ocupacion.TERMINANDO_ANTERIOR) TextosDelMotor.TERMINANDO_EL_ANTERIOR else TextosDelMotor.INICIANDO_PAGO

/**
 * Task 16 (rutas A2): el texto de error que pinta la pantalla con un final del motor que no es cobro ni rechazo (esos tienen el
 * suyo): lo usan los dos PVM, así que la prueba afirma lo que de verdad se pinta. «No se cobró» sólo sale de `NoSeCobro` y de
 * `NoSeCobroPor` (que además dice por qué), y los dos únicamente los devuelve la fila (`textoDeLaCajera`), también tras un corte de la
 * pantalla; ahí, sin porqué y sin chip, se queda «No se pudo preparar el cobro.» (`finalDelCorte`).
 */
internal fun mensajeDelFinal(final: FinalDelMotor): String? = when (final) {
    FinalDelMotor.NoSeCobro -> com.jaac.avoqado_tpv.features.payment.presentation.angelpay.TextosNoSeCobro.TITULO
    is FinalDelMotor.NoSeCobroPor -> textoDeLaCausa(final.causa)
    is FinalDelMotor.NoSePudo -> if (final.antesDelBanco) TextosDelMotor.NO_SE_PUDO_PREPARAR else TextosDelMotor.NO_SE_PUDO_TERMINAR
    is FinalDelMotor.Cobrado, is FinalDelMotor.Rechazado -> null
}

/**
 * hz:e3330e43:D22: tras mandar la venta sin saber cómo terminó (el banco pudo aprobar), la pantalla no dice «Error en el Pago».
 * `null` = el título de siempre: «preparar» falla antes del banco y «No se cobró» ya trae su prueba.
 */
internal fun tituloDelError(mensaje: String): String? = when (mensaje) {
    TextosDelMotor.NO_SE_PUDO_TERMINAR -> "Cobro sin terminar"
    TextosDeLaDevolucion.VERIFICANDO -> "Reembolso en verificación"
    else -> null
}

/** Lo que pinta la barrera de `startPayment` cuando no deja reservar. */
internal data class SalidaDeLaBarrera(val mensaje: String, val canRetry: Boolean, val unresolvedAttemptId: String?)

/**
 * r1 #1: una venta del motor que retiene el aparato nunca abre la pantalla de recuperación (la cierran el final del motor y el
 * registrador de su folio, no una persona; revisión final D3, Task 17 m4):
 * dice que el cobro anterior se está terminando y deja reintentar. Cualquier otra fila, lo de hoy.
 */
internal suspend fun salidaDeLaBarrera(
    retenida: PaymentAttemptEntity?,
    puedeConciliar: (PaymentAttemptEntity) -> Boolean,
    motivoDeHoy: suspend () -> String,
): SalidaDeLaBarrera =
    if (retenida?.esDelMotor() == true) {
        SalidaDeLaBarrera(TextosDelMotor.SE_ESTA_TERMINANDO, canRetry = true, unresolvedAttemptId = null)
    } else {
        SalidaDeLaBarrera(motivoDeHoy(), canRetry = false, unresolvedAttemptId = retenida?.takeIf(puedeConciliar)?.attemptId)
    }

/** La venta del motor de UN folio en el ViewModel: su reloj (K1), su solicitud, el motor que la cobra y su cobro. */
internal class VentaDelMotor(
    val reloj: RelojDelCobro,
    val solicitud: SolicitudDeVenta,
    val motor: MotorDeCobro,
    val cobro: CobroConElMotor,
)

/** La [caja] de un folio del motor con su [contexto] congelado: lo que la app necesita para registrarlo sola, sin datos de la tarjeta. */
internal fun cajaConSuContexto(contexto: PaymentContext, caja: ShiftBelonging, posId: String?): CajaDelFolio {
    val json = Gson().toJsonTree(contexto).asJsonObject.apply {
        addProperty("processorAffiliation", posId)
        addProperty("shiftMembership", caja.kind)
        addProperty("localShiftSessionId", caja.localSessionId)
        addProperty("cashDrawerSessionId", caja.cashDrawerSessionId)
        addProperty("shiftId", caja.serverShiftId)
    }
    return CajaDelFolio(caja.kind, caja.localSessionId, caja.cashDrawerSessionId, caja.serverShiftId, json.toString())
}

/**
 * La solicitud del motor: el total (con propina) en centavos exactos; [tocadoEn] es el del toque; [caja], la pertenencia a la Caja
 * (DP3, Task 16); [meses], el plazo que se tocó (`null` = de contado; sin valor de fábrica, para que olvidarlo no compile y nunca se cobre
 * de contado lo que se pidió a meses); [deLaTablet], si la mandó el POS.
 */
internal fun solicitudDelMotor(
    folio: String, venueId: String, total: String, tocadoEn: Long, caja: CajaDelFolio?, meses: Int?, deLaTablet: Boolean = false,
): SolicitudDeVenta = SolicitudDeVenta(
    AttemptId(folio), venueId, BigDecimal(total).movePointRight(2).longValueExact(),
    if (deLaTablet) Origen.VINCULADO_AL_POS else Origen.LOCAL_SIN_SOLICITUD, tocadoEn, caja, meses,
)

/**
 * Por qué una venta a [meses] no pasó, si su fila lo dice (`null` = de contado, o un «no» que no es de los meses). Un código de Blumon o del
 * banco sólo llega aquí como `Rechazado` si el motor lo midió como negativa; los demás siguen en duda y no traen código. Un chip que el motor
 * no puede cobrar (de firma, por ejemplo) no dice nada de los meses: sólo que aquí no se puede, porque acercando la tarjeta no hay.
 */
internal fun noDeMesesDe(final: FinalDelMotor, meses: Int?): NoDeMeses? = when {
    meses == null -> null
    final is FinalDelMotor.NoSeCobroPor && final.causa == CausaDelNoSeCobro.ACERCA_LA_TARJETA -> NoDeMeses.EL_CHIP
    final is FinalDelMotor.Rechazado -> when (final.codigo) {
        "TX_012" -> NoDeMeses.LA_TARJETA // BIN no válido para promociones
        "TX_005", "TX_006", "89" -> NoDeMeses.EL_PLAZO // promociones no activas; plan o plazo inválido
        else -> null
    }
    else -> null
}
