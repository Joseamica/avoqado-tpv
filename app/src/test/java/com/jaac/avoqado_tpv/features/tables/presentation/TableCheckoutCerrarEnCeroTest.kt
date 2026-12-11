package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:f0b1dac7:D1 (N86, 11-dic): una cuenta de Mesas regalada completa (cortesía) queda en Total $0.00 / Restante $0.00 y
 * «Cobrar» no tenía con qué cerrarla: Efectivo exige más de $0 y Tarjeta no aplica. Se cierra como en ANDROID, con un
 * cobro en efectivo de $0.00 («Cerrar cuenta ($0.00)»); el SERVIDOR sólo lo acepta si el saldo de verdad es 0.
 */
class TableCheckoutCerrarEnCeroTest {

    private val renglon = OrderDetailItem(id = "item-1", productName = "Café", total = BigDecimal("45.00"))
    private val regalada = OrderDetail(id = "orden-1", total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO, items = listOf(renglon))

    @Test
    fun D1_cuenta_regalada_completa_con_productos_se_cierra_en_cero() {
        val state = TableCheckoutState(isLoading = false, check = regalada, remaining = BigDecimal.ZERO)

        assertThat(state.cierraEnCero).isTrue()
    }

    @Test
    fun D1_cuenta_vacia_sin_productos_no_se_cierra_en_cero() {
        val state = TableCheckoutState(isLoading = false, check = regalada.copy(items = emptyList()), remaining = BigDecimal.ZERO)

        assertThat(state.cierraEnCero).isFalse()
    }

    @Test
    fun D1_cuenta_que_todavia_debe_no_se_cierra_en_cero() {
        val state = TableCheckoutState(isLoading = false, check = regalada.copy(amountLeft = BigDecimal("10.00")), remaining = BigDecimal("10.00"))

        assertThat(state.cierraEnCero).isFalse()
    }

    @Test
    fun D1_cuenta_ya_cobrada_o_anulada_no_se_cierra_otra_vez() {
        assertThat(TableCheckoutState(check = regalada.copy(paymentStatus = "PAID"), remaining = BigDecimal.ZERO).cierraEnCero).isFalse()
        assertThat(TableCheckoutState(check = regalada.copy(status = "CANCELLED"), remaining = BigDecimal.ZERO).cierraEnCero).isFalse()
    }

    @Test
    fun D1_sin_la_cuenta_leida_o_abierta_sin_red_aqui_no_se_cierra_en_cero() {
        assertThat(TableCheckoutState(isLoading = true, remaining = BigDecimal.ZERO).cierraEnCero).isFalse()
        assertThat(TableCheckoutState(check = regalada, isProvisional = true, remaining = BigDecimal.ZERO).cierraEnCero).isFalse()
    }

    @Test
    fun D1_el_recibo_de_un_cierre_en_cero_dice_cuenta_cerrada() {
        fun recibo(total: String, queued: Boolean) = CashReceiptSummary(
            amount = BigDecimal(total), tipAmount = BigDecimal.ZERO, totalAmount = BigDecimal(total), orderNumber = "A-1",
            receiptUrl = null, autofacturaAvailable = false, queued = queued, isSettlingPayment = true,
        )
        assertThat(tituloDelRecibo(recibo("0.00", queued = false))).isEqualTo("Cuenta cerrada")
        assertThat(tituloDelRecibo(recibo("0.00", queued = true))).isEqualTo("Cierre guardado")
        assertThat(tituloDelRecibo(recibo("45.00", queued = false))).isEqualTo("Cobro registrado")
    }
}
