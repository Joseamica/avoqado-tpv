package com.jaac.avoqado_tpv.features.payment.data

import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** Dónde tiene esta terminal dinero de una cuenta que el SERVIDOR todavía no confirma. */
enum class DineroSinConfirmar {
    /** Un cobro con tarjeta en curso o registrándose en esta terminal. */
    EN_CURSO,
    /** La cola: el SERVIDOR lo rechazó y nadie lo ha revisado (el mismo predicado que frena el cierre de caja). */
    SIN_REGISTRAR,
    /** La cola: todavía subiendo. */
    SUBIENDOSE,
    /** La libreta (PAX y Nexgo): una tarjeta aprobada sin registrar, aunque ya no tenga fila en la cola. */
    TARJETA_SIN_REGISTRAR,
    /** Falla CERRADO: si una fuente no se puede leer, tampoco se arriesga un segundo cobro. */
    NO_SE_PUDO_LEER,
}

/**
 * R89: el ÚNICO lugar que responde «¿esta terminal tiene dinero de esta cuenta que el SERVIDOR todavía no confirma?». Si sí, la lista del
 * SERVIDOR la sigue viendo por cobrar y cobrarla otra vez sería cobrarle dos veces al cliente. Lo preguntan «Pedidos por pagar» y «Cuentas
 * por cobrar» antes de abrir el cobro. null = nada.
 */
suspend fun dineroSinConfirmar(
    cobroEnCurso: PaymentStateHolder,
    cola: PendingPaymentDao,
    libreta: PaymentAttemptLedger,
    venueId: String,
    orderId: String,
): DineroSinConfirmar? = try {
    when {
        cobroEnCurso.isCharging() -> DineroSinConfirmar.EN_CURSO
        cola.hayCobroSinRegistrar(venueId, orderId) -> DineroSinConfirmar.SIN_REGISTRAR
        cola.hayCobroSubiendose(venueId, orderId) -> DineroSinConfirmar.SUBIENDOSE
        libreta.hayDineroEnJuegoDeLaVenta(orderId) -> DineroSinConfirmar.TARJETA_SIN_REGISTRAR
        else -> null
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Timber.e(e, "🧾 No se pudo leer la cola de cobros de la terminal: no se abre el cobro")
    DineroSinConfirmar.NO_SE_PUDO_LEER
}
