package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.libreta.IntentoEntity
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.entity.PendingRefundEntity
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext

/**
 * Hito 3 (D-8): la devolución que el banco ya hizo nace con su renglón por registrar. Corre DENTRO de la transacción que deja la cancelación en
 * `CANCELADA`: o quedan las dos escrituras o ninguna, y entonces la devolución sigue en duda y nadie la repite.
 */
internal fun guardarLaDevolucion(db: AvoqadoDatabase, cancelacion: IntentoEntity) {
    val fila = checkNotNull(filaDeLaDevolucion(cancelacion)) { "una devolución sin contexto no se puede registrar" }
    db.pendingRefundDao().insertarDelMotor(fila)
}

/**
 * El renglón de [cancelacion]. El importe es el que el banco devolvió (venta más propina; el SERVIDOR reparte la propina como la original). La llave
 * y la referencia son el folio de la CANCELACIÓN: el mismo que repite el aviso de Blumon, para que el SERVIDOR los junte.
 */
internal fun filaDeLaDevolucion(cancelacion: IntentoEntity, ahora: Long = System.currentTimeMillis()): PendingRefundEntity? {
    val contexto = contextoDeLaDevolucion(cancelacion.contextoJson) ?: return null
    val tarjeta = tarjetaDelAprobado(cancelacion.marca, cancelacion.bin, cancelacion.ultimos4, cancelacion.entrada)
    return PendingRefundEntity(
        idempotencyKey = cancelacion.attemptId,
        venueId = cancelacion.venueId,
        staffId = contexto.staffId,
        processor = PendingRefundEntity.PROCESSOR_BLUMON,
        originalPaymentId = contexto.originalPaymentId,
        originalOrderId = contexto.originalOrderId,
        amount = cancelacion.importeCentavos.toBigDecimal().movePointLeft(2).toPlainString(),
        originalTotalAmount = contexto.originalTotalAmount.toPlainString(),
        isPartialRefund = false,
        refundReason = contexto.refundReason.name,
        merchantAccountId = contexto.merchantAccountId.orEmpty(),
        blumonSerialNumber = contexto.blumonSerialNumber,
        originalOperationNumber = contexto.originalOperationNumber,
        authorizationNumber = cancelacion.operationNumber?.toString().orEmpty(),
        referenceNumber = cancelacion.attemptId,
        maskedPan = tarjeta.maskedPan,
        cardBrand = tarjeta.cardBrand.name,
        entryMode = tarjeta.entryMode.name,
        createdAt = ahora,
        shiftMembership = cancelacion.shiftMembership ?: "UNKNOWN",
        localShiftSessionId = cancelacion.localShiftSessionId,
        cashDrawerSessionId = cancelacion.cashDrawerSessionId,
    )
}

/** El contexto congelado, sólo si trae lo que exige el registro. La pantalla lo pregunta ANTES de pedir la tarjeta; `null` = no se empieza. */
internal fun contextoDeLaDevolucion(json: String?): PaymentContext.RefundPayment? = runCatching {
    Gson().fromJson(json, PaymentContext.RefundPayment::class.java)?.takeIf { c ->
        c.refundReason.name // Gson deja `null` en lo que no conoce: aquí truena y no se empieza
        c.originalTotalAmount.signum() > 0 &&
            listOf(c.venueId, c.staffId, c.originalPaymentId, c.merchantAccountId, c.blumonSerialNumber).none { it.isNullOrBlank() }
    }
}.getOrNull()
