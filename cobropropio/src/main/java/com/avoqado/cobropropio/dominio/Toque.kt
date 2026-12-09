package com.avoqado.cobropropio.dominio

import com.avoqado.cobropropio.motor.Relojes
import java.util.concurrent.atomic.AtomicInteger

/**
 * DP6: el toque de «Cobrar» de UN folio, desde antes de la primera suspensión de la app. El vigía de 60 s de la app ([vencer]) y la
 * entrada al motor ([entregar], la hace `MotorDeCobro.cobrar`) compiten por él con UN CAS: `PREPARANDO` → `ENTREGADO` o
 * `VENCIDO`, y nunca vuelve. Si vence primero, el motor contesta `Cortado` («nunca entró»: ninguna fila). [t] es del reloj
 * monotónico del motor (`elapsedRealtime`).
 */
public class Toque(public val folio: AttemptId, public val t: Long) {
    private val estado = AtomicInteger(PREPARANDO)

    /** Cuándo vence la preparación: [t] + `Relojes.plazoToque`. */
    public val vence: Long = t + PLAZO

    /** El vigía ya ganó: la app no pinta nada de este folio después (lo pinta el vigía). */
    public val vencido: Boolean get() = estado.get() == VENCIDO

    /** El motor: `true` si el folio entra (ahora nadie lo vence). */
    public fun entregar(): Boolean = estado.compareAndSet(PREPARANDO, ENTREGADO)

    /** El vigía de la app: `true` si ganó (el folio ya no entra al motor). */
    public fun vencer(): Boolean = estado.compareAndSet(PREPARANDO, VENCIDO)

    private companion object {
        const val PREPARANDO = 0
        const val ENTREGADO = 1
        const val VENCIDO = 2
        val PLAZO = Relojes().plazoToque
    }
}
