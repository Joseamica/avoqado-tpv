package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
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
}
