package com.jaac.avoqado_tpv.features.refund.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavBackStackEntry
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import java.math.BigDecimal

/**
 * Lo que se eligió en la caja para reembolsar en esta terminal (hz:15ec4b14:D7). Llega en la ruta de «Pagos» y sólo vale para ESE pago y mientras
 * no se le reembolse nada más: el siguiente reembolso, ya sin la caja, vuelve a empezar con lo que queda.
 *
 * @param tipRefundCents cuánto de [amount] es propina. Null = la reparte el SERVIDOR.
 */
data class ImportePedido(val amount: BigDecimal, val tipRefundCents: Int?) {
    companion object {
        private const val IMPORTE = "importePedido"
        private const val PROPINA = "propinaPedida"

        fun pasarALaConfirmacion(pagos: NavBackStackEntry, pago: Payment, handle: SavedStateHandle) {
            val ruta = pagos.arguments?.takeIf { it.getString("autoOpenPaymentId") == pago.id }
            val reembolsado = (pago.refundedAmount ?: BigDecimal.ZERO).stripTrailingZeros().toPlainString()
            val alPedirlo = "reembolsadoAlPedirlo:${ruta?.getString("solicitud")}"
            if (ruta != null && handle.get<String>(alPedirlo) == null) handle[alPedirlo] = reembolsado
            val vale = ruta != null && handle.get<String>(alPedirlo) == reembolsado
            handle[IMPORTE] = ruta?.getString("importe").takeIf { vale }
            handle[PROPINA] = ruta?.getString("propina").takeIf { vale }
        }

        fun de(handle: SavedStateHandle?): ImportePedido? {
            val centavos = handle?.get<String>(IMPORTE)?.toLongOrNull() ?: return null
            return ImportePedido(BigDecimal.valueOf(centavos, 2), handle.get<String>(PROPINA)?.toIntOrNull())
        }
    }
}
