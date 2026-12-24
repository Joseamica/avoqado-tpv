package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import org.junit.Test
import java.math.BigDecimal

/** hz:d9cc7052:D2 (3b): «Calcular el cambio» sólo hace la cuenta y enseña el resultado; no cobra distinto ni guarda nada. */
class CalcularElCambioTest {

    private fun pesos(texto: String) = BigDecimal(texto)

    @Test
    fun el_total_suma_importe_y_propina_ya_en_centavos_como_se_cobran() {
        assertThat(totalEnEfectivo(pesos("71.50"), BigDecimal.ZERO)).isEqualTo(pesos("71.50"))
        // Codex plan r1 #6: 71.504 + 10.004 se cobran como 71.50 + 10.00; sumados antes de redondear darían 81.51.
        assertThat(totalEnEfectivo(pesos("71.504"), pesos("10.004"))).isEqualTo(pesos("81.50"))
    }

    @Test
    fun ofrece_los_tres_billetes_siguientes() {
        assertThat(billetesParaElCambio(pesos("71.50"))).containsExactly(100, 200, 500).inOrder()
        assertThat(billetesParaElCambio(pesos("100.00"))).containsExactly(200, 500, 1000).inOrder()
        assertThat(billetesParaElCambio(pesos("640.00"))).containsExactly(1000, 1500, 2000).inOrder()
        assertThat(billetesParaElCambio(pesos("1000.00"))).containsExactly(1500, 2000, 2500).inOrder()
        assertThat(billetesParaElCambio(pesos("12345.00"))).containsExactly(12500, 13000, 13500).inOrder()
    }

    @Test
    fun dice_el_cambio_o_lo_que_falta_recibir() {
        assertThat(textoDelCambio(pesos("71.50"), pesos("100"))).isEqualTo("Cambio $28.50")
        assertThat(textoDelCambio(pesos("71.50"), pesos("71.50"))).isEqualTo("Cambio $0.00")
        assertThat(textoDelCambio(pesos("71.50"), pesos("50"))).isEqualTo("Falta recibir $21.50")
        assertThat(textoDelCambio(pesos("71.50"), null)).isNull()
    }

    @Test
    fun solo_deja_cobrar_si_lo_recibido_esta_bien_escrito_y_alcanza() {
        val total = pesos("81.50")
        assertThat(recibidoQueAlcanza(total, "100")).isEqualTo(pesos("100"))
        assertThat(recibidoQueAlcanza(total, " 81.5 ")).isEqualTo(pesos("81.5"))
        for (texto in listOf("", "50", "81.49", "100.505", "1,000", "-100", ".")) {
            assertThat(recibidoQueAlcanza(total, texto)).isNull()
        }
    }

    private val cien = pesos("100.00")
    private val porCobrar = TableCheckoutState(
        isLoading = false,
        check = OrderDetail(id = "orden-1", total = cien, amountLeft = cien),
        remaining = cien,
    )

    @Test
    fun se_ofrece_solo_donde_Efectivo_se_puede_tocar() {
        assertThat(efectivoDisponible(porCobrar, cien)).isTrue()
        // Con un cobro en curso el enlace se queda en su lugar (apagado): el pie no brinca.
        assertThat(efectivoDisponible(porCobrar.copy(isProcessingCash = true), cien)).isTrue()
        assertThat(efectivoDisponible(porCobrar, BigDecimal.ZERO)).isFalse()
        assertThat(efectivoDisponible(porCobrar.copy(splitType = CheckoutSplitType.PERPRODUCT), cien)).isFalse()
        assertThat(efectivoDisponible(porCobrar.copy(pendienteSinSubir = "Un cobro…"), cien)).isFalse()
        assertThat(efectivoDisponible(TableCheckoutState(), cien)).isFalse()
    }

    @Test
    fun la_hoja_se_cierra_si_cambia_lo_que_falta_o_el_efectivo_deja_de_poderse() {
        assertThat(laHojaDelCambioSigue(porCobrar, porCobrar.copy(check = porCobrar.check?.copy(version = 9)), cien)).isTrue()
        assertThat(laHojaDelCambioSigue(porCobrar, porCobrar.copy(remaining = pesos("60.00")), pesos("60.00"))).isFalse()
        assertThat(laHojaDelCambioSigue(porCobrar, porCobrar.copy(tipInput = "5"), cien)).isFalse()
        assertThat(laHojaDelCambioSigue(porCobrar, porCobrar.copy(pendienteSinSubir = "Un cobro…"), cien)).isFalse()
    }

    @Test
    fun el_recibo_dice_lo_recibido_y_el_cambio_solo_si_se_calculo() {
        val recibo = CashReceiptSummary(
            amount = pesos("71.504"),
            tipAmount = pesos("10.004"),
            totalAmount = pesos("81.508"),
            orderNumber = null,
            receiptUrl = null,
            autofacturaAvailable = false,
            queued = true,
            isSettlingPayment = true,
        )
        assertThat(recibidoYCambio(recibo)).isNull()
        assertThat(recibidoYCambio(recibo.copy(recibido = pesos("100")))).isEqualTo("Recibió $100.00" to "Cambio $18.50")
        assertThat(recibidoYCambio(recibo.copy(recibido = pesos("81.50")))).isEqualTo("Recibió $81.50" to "Sin cambio")
    }
}
