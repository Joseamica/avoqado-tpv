package com.jaac.avoqado_tpv.features.refund.domain

import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordAngelPayRefundUseCase
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import java.math.BigDecimal
import kotlinx.coroutines.withTimeoutOrNull

/** The amount sent to the processor and the optional backend bookkeeping override. */
internal data class RefundTipSelection(
    val amount: BigDecimal,
    val tipRefundCents: Int?,
)

/**
 * Keeping the staff tip requires a processor that supports a partial refund and an exact
 * sale-side balance. The TPV currently receives only the aggregate amount already refunded,
 * not its sale/tip split, so after the first refund it must use the backend default.
 */
internal fun canKeepStaffTip(
    originalTotalAmount: BigDecimal,
    originalTipAmount: BigDecimal,
    alreadyRefundedAmount: BigDecimal,
    supportsSaleOnlyRefund: Boolean,
): Boolean =
    supportsSaleOnlyRefund &&
        originalTipAmount > BigDecimal.ZERO &&
        originalTotalAmount > originalTipAmount &&
        alreadyRefundedAmount.compareTo(BigDecimal.ZERO) == 0

/** Lo más que se puede reembolsar con esa elección: sin la propina, sólo la venta (hz:15ec4b14:D7: el botón decía más de lo que salía). */
internal fun topeDelReembolso(
    originalTotalAmount: BigDecimal,
    originalTipAmount: BigDecimal,
    alreadyRefundedAmount: BigDecimal,
    includeTip: Boolean,
    canKeepTip: Boolean,
): BigDecimal =
    if (canKeepTip && !includeTip) originalTotalAmount - originalTipAmount
    else (originalTotalAmount - alreadyRefundedAmount).coerceAtLeast(BigDecimal.ZERO)

/**
 * Converts the operator's choice into a request the processor can actually honor.
 *
 * `tipRefundCents = 0` is sent only when the refund amount fits entirely inside the original
 * sale. Otherwise the override is omitted and the backend uses its proportional default.
 */
internal fun resolveRefundTipSelection(
    requestedAmount: BigDecimal,
    originalTotalAmount: BigDecimal,
    originalTipAmount: BigDecimal,
    alreadyRefundedAmount: BigDecimal,
    includeTip: Boolean,
    supportsSaleOnlyRefund: Boolean,
): RefundTipSelection {
    val canKeepTip = canKeepStaffTip(
        originalTotalAmount = originalTotalAmount,
        originalTipAmount = originalTipAmount,
        alreadyRefundedAmount = alreadyRefundedAmount,
        supportsSaleOnlyRefund = supportsSaleOnlyRefund,
    )
    if (includeTip || !canKeepTip) {
        return RefundTipSelection(amount = requestedAmount, tipRefundCents = null)
    }

    val saleAmount = (originalTotalAmount - originalTipAmount).coerceAtLeast(BigDecimal.ZERO)
    return RefundTipSelection(
        amount = requestedAmount.min(saleAmount),
        tipRefundCents = 0,
    )
}

/**
 * Antes de CADA intento de abrir el lector: por qué ya no vale lo que se confirmó, o null. Mientras la confirmación estuvo abierta, o la tarjeta no se
 * leyó, se pudo registrar otro reembolso del mismo cobro, y su total y su propina ya son otros (hz:15ec4b14:D7, Codex r3 y r4). La cola va primero: con ella
 * vacía, el SERVIDOR ya tiene todos los de esta terminal. Si no contesta se sigue como siempre: el registro ajusta lo que haga falta.
 */
internal suspend fun otroReembolsoDelCobro(
    paymentId: String,
    venueId: String,
    yaReembolsado: BigDecimal,
    cola: RefundQueueRepository,
    pagos: PaymentRepository,
): String? {
    runCatching { cola.unresolvedForPayment(paymentId) }.getOrDefault(emptyList()).firstOrNull()
        ?.let { return RecordAngelPayRefundUseCase.mensajeDelCandado(it) }
    val ahora = withTimeoutOrNull(5_000) { pagos.getPaymentHistory(venueId, pageSize = 1, paymentId = paymentId) }
    val cobro = (ahora as? Result.Success)?.data?.payments?.firstOrNull { it.id == paymentId } ?: return null
    return "A este cobro ya se le hizo otro reembolso. No se hizo éste: revisa cuánto queda y ábrelo otra vez."
        .takeIf { (cobro.refundedAmount ?: BigDecimal.ZERO) > yaReembolsado }
}
