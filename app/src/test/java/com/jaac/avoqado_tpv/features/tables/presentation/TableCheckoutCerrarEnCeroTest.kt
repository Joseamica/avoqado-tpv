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
        assertThat(tituloDelRecibo(recibo("45.00", queued = false))).isEqualTo("Cobro registrado")
    }

    @Test
    fun D1_codex_r1_2_lo_que_falta_en_cero_con_total_positivo_no_es_regalada() {
        // Un QR pendiente aparta el saldo (amount_left 0) o la cuenta ya se pagó: el total sigue arriba de 0.
        val apartada = regalada.copy(total = BigDecimal("348.00"), amountLeft = BigDecimal.ZERO)
        assertThat(TableCheckoutState(check = apartada, remaining = BigDecimal.ZERO).cierraEnCero).isFalse()
    }

    @Test
    fun D1_codex_r1_4_sin_red_el_cierre_espera_con_el_texto_de_android() {
        val sinRed = TableCheckoutState(check = regalada, remaining = BigDecimal.ZERO, isOnline = false)
        assertThat(sinRed.cierraEnCero).isTrue()
        assertThat(sinRed.cierreEnCeroEsperaPor).isEqualTo("Esta cuenta está en \$0.00: ciérrala cuando vuelva la conexión.")
        assertThat(avisosDelPie(sinRed, cardSupportsThisSplit = true).aviso).isEqualTo(sinRed.cierreEnCeroEsperaPor)
        assertThat(avisosDelPie(sinRed, cardSupportsThisSplit = true).razonDeLaTarjeta).isNull()
        assertThat(TableCheckoutState(check = regalada, remaining = BigDecimal.ZERO).cierreEnCeroEsperaPor).isNull()
    }

    /** hz:2eb4740a:D14: $10 menos en una crema de $8; no hubo cortesía y el cierre es el mismo. */
    @Test
    fun D14_la_cuenta_que_su_descuento_dejo_en_cero_tambien_espera_la_conexion() {
        val crema = OrderDetailItem(id = "item-1", productName = "Crema", total = BigDecimal("8.00"))
        val rebajada = regalada.copy(items = listOf(crema), subtotal = BigDecimal("8.00"), discountAmount = BigDecimal("8.00"))
        val sinRed = TableCheckoutState(check = rebajada, remaining = BigDecimal.ZERO, isOnline = false)

        assertThat(sinRed.cierraEnCero).isTrue()
        assertThat(avisosDelPie(sinRed, cardSupportsThisSplit = true).aviso)
            .isEqualTo("Esta cuenta está en \$0.00: ciérrala cuando vuelva la conexión.")
        assertThat(sinRed.copy(isOnline = true).cierreEnCeroEsperaPor).isNull()
    }

    @Test
    fun D1_codex_r1_1_la_cuenta_regalada_completa_ensena_Pagar_en_la_mesa() {
        assertThat(checkoutButtonVisible(readOnlyForPayment = false, isProvisional = false, checkTotal = BigDecimal.ZERO, regaladaCompleta = true)).isTrue()
        assertThat(checkoutButtonVisible(readOnlyForPayment = true, isProvisional = false, checkTotal = BigDecimal.ZERO, regaladaCompleta = true)).isFalse()
        assertThat(checkoutButtonVisible(readOnlyForPayment = false, isProvisional = true, checkTotal = BigDecimal.ZERO, regaladaCompleta = true)).isFalse()
        assertThat(regalada.regaladaCompleta()).isTrue()
        assertThat(regalada.copy(items = emptyList()).regaladaCompleta()).isFalse()
    }

    @Test
    fun D1_codex_r3_3_sin_red_el_pie_no_repite_el_aviso_de_la_red_caida_a_medio_cierre() {
        val sinRed = TableCheckoutState(isLoading = false, check = regalada, remaining = BigDecimal.ZERO, isOnline = false)
        // Codex r4 #4: también una copia del propio aviso sin red (la red cayó entre el toque y la relectura).
        for (aviso in listOf(CIERRE_SIN_CONFIRMAR, com.jaac.avoqado_tpv.features.tables.data.TablesRepository.CIERRE_SIN_RESPUESTA, CUENTA_EN_CERO_SIN_RED)) {
            assertThat(avisoDelCobroVisible(sinRed.copy(avisoDelCobro = aviso))).isNull()
            assertThat(avisoDelCobroVisible(sinRed.copy(avisoDelCobro = aviso, isOnline = true))).isEqualTo(aviso)
        }
        assertThat(avisosDelPie(sinRed, cardSupportsThisSplit = true).aviso).isEqualTo(CUENTA_EN_CERO_SIN_RED)
        // Otro aviso (un rechazo) sí se queda aunque no haya red.
        assertThat(avisoDelCobroVisible(sinRed.copy(avisoDelCobro = "Esta cuenta ya está cerrada."))).isEqualTo("Esta cuenta ya está cerrada.")
    }

    @Test
    fun D1_codex_r3_3_con_el_servidor_mudo_el_cierre_espera() {
        val state = TableCheckoutState(isLoading = false, check = regalada, remaining = BigDecimal.ZERO, servidorContesta = false)
        assertThat(state.cierreEnCeroEsperaPor).isEqualTo(CUENTA_EN_CERO_SIN_RED)
        val wifiSinSalida = com.jaac.avoqado_tpv.core.util.ConnectionState(wifiSinSalida = com.jaac.avoqado_tpv.core.util.EstadoWifiSinSalida.DETECTADO)
        assertThat(wifiSinSalida.contestaElServidor).isFalse()
        assertThat(com.jaac.avoqado_tpv.core.util.ConnectionState().contestaElServidor).isTrue()
    }
}
