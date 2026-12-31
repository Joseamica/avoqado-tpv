package com.jaac.avoqado_tpv.features.refund.presentation

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import java.math.BigDecimal

/**
 * Lo que se eligió en la caja para reembolsar en esta terminal (hz:15ec4b14:D7). Llega en la ruta de «Pagos», pero sólo vale para el pago que de verdad
 * se abrió con él y mientras no se le reembolse nada más (`PaymentsViewModel.importeDeLaCaja`).
 *
 * @param tipRefundCents cuánto de [amount] es propina. Null = la reparte el SERVIDOR.
 */
data class ImportePedido(val amount: BigDecimal, val tipRefundCents: Int?) {
    val centavos: Long get() = amount.movePointRight(2).toLong()

    companion object {
        private const val IMPORTE = "importePedido"
        private const val PROPINA = "propinaPedida"

        fun deLaRuta(pagos: Bundle?): ImportePedido? = de(pagos?.getString("importe"), pagos?.getString("propina"))

        /** De «Pagos» a la confirmación. Null borra lo del reembolso anterior. */
        fun pasar(pedido: ImportePedido?, handle: SavedStateHandle) {
            handle[IMPORTE] = pedido?.centavos?.toString()
            handle[PROPINA] = pedido?.tipRefundCents?.toString()
        }

        fun de(handle: SavedStateHandle?): ImportePedido? = de(handle?.get<String>(IMPORTE), handle?.get<String>(PROPINA))

        private fun de(importe: String?, propina: String?): ImportePedido? =
            importe?.toLongOrNull()?.let { ImportePedido(BigDecimal.valueOf(it, 2), propina?.toIntOrNull()) }
    }
}
