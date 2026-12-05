package com.jaac.avoqado_tpv.features.payment.data.processor.angelpay

/**
 * Read-only view of "is a payment currently being processed?". Implemented by
 * [PaymentStateHolder] (singleton) and observed by [AngelPayMerchantRepository]
 * to reject switch attempts during in-flight charges (D2 race protection,
 * spec §18.1).
 *
 * Defined as an interface so the merchant repository doesn't take a direct
 * dependency on AngelPayPaymentViewModel (which lives in the presentation
 * layer — would create a Clean Architecture inversion).
 */
interface PaymentStateProvider {
    fun isCharging(): Boolean

    /**
     * True while the AngelPay payment screen is in ANY non-resolved (working) state —
     * i.e. a charge attempt is genuinely in progress: collecting rating/tip, selecting
     * merchant, launching the SDK, waiting for the result, or recording it. False when the
     * screen is showing a RESOLVED result (Idle / Success / Error / Cancelled), which is NOT
     * a live charge even though the payment route is still on-screen.
     *
     * Consumed by the socket/BLE charge dispatcher ([AppNavigation]) to tell a genuinely
     * busy terminal from a stale result screen: without this, a terminal left showing a
     * decline error rejected EVERY subsequent POS-initiated charge until the app restarted
     * (the route-only guard conflated "on the payment screen" with "busy").
     */
    fun isChargeAttemptActive(): Boolean

    /**
     * 🔴 Founder, 29-sep-2026: «nada puede detener las ventas». Verdadero SÓLO mientras una devolución de AngelPay está
     * hablando con AngelPay (segundos): un cobro del POS que llegue en ese instante se contesta «terminal ocupada,
     * reintenta» en vez de arrancar encima y dejar la devolución a medias. Vence SOLA
     * ([PaymentStateHolder.TOPE_DEVOLUCION_EN_CURSO_MS]): aunque algo no la soltara, nunca puede trabar las ventas.
     */
    fun isRefundInFlight(): Boolean = false

    /**
     * 6a2254 (founder, 24-nov): ¿alguna pantalla de cobro de la PAX tiene abierto «Error registrando pago en efectivo» de
     * [orderId]? (el efectivo pudo entrar al cajón sin registro). Sólo en memoria y sólo mientras esa pantalla siga en ese error,
     * a la vista o tapada por otra. La admisión del cobro del POS no inicia un cobro de ESA cuenta; las demás pasan. No aparta la
     * terminal.
     */
    fun hayEfectivoSinRegistro(orderId: String): Boolean = false

    /** hz:b0c28cec:D20: ¿una pantalla de cobro retiene la salida al PIN? Ver [PaymentStateHolder.Retencion]. */
    val retencion: kotlinx.coroutines.flow.StateFlow<PaymentStateHolder.Retencion>
        get() = kotlinx.coroutines.flow.MutableStateFlow(PaymentStateHolder.Retencion())
}
