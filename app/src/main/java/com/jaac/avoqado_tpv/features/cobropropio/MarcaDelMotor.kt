package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity

/**
 * V19: una venta del motor propio lleva esta marca en el `payment_context_json` de su cobro (Gson la escribe sin espacios) y no tiene
 * camino de una persona: ni el resolvedor de la PAX, ni el «No se cobró» del aviso verde, ni «Por revisar», ni «Entendido», ni el aviso
 * general de cobros sin confirmar. Esas consultas llevan el mismo texto en su SQL (`instr(…, '"cobradoPor":"MOTOR"') = 0`). La caja
 * la sigue contando para el cierre.
 */
internal const val MARCA_DEL_MOTOR = "\"cobradoPor\":\"MOTOR\""

internal fun PaymentAttemptEntity.esDelMotor(): Boolean = paymentContextJson.contains(MARCA_DEL_MOTOR)
