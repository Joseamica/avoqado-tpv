package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import org.junit.Test
import java.io.File
import java.math.BigDecimal

/** hz:nube0000:na3cbfc9: sin el recibo del SERVIDOR la PAX decía «Monto $26.40 · Propina $0.00» de un cobro de $24.00 + $2.40. */
class MontoYPropinaDelReciboTest {
    private fun desglose(total: String, propina: String?, recibo: PaymentReceipt? = null, esReembolso: Boolean = false) =
        montoYPropina(recibo, total, propina, esReembolso)?.let { (monto, tip) -> monto.toPlainString() to tip.toPlainString() }

    @Test fun `sin recibo la propina sale de lo que ya sabe la terminal`() {
        assertThat(desglose("26.40", "2.40")).isEqualTo("24.00" to "2.40")
        assertThat(desglose("71.30", "9.30")).isEqualTo("62.00" to "9.30")
    }

    @Test fun `sin recibo y sin propina el monto es el total`() {
        listOf(null, "", "0").forEach { assertThat(desglose("37.00", it)).isEqualTo("37.00" to "0") }
    }

    @Test fun `con recibo manda el SERVIDOR`() {
        val recibo = PaymentReceipt("pago-1", "https://example.invalid/r/abc", "abc", BigDecimal("37.00"), BigDecimal("3.70"))
        assertThat(desglose("99.00", "1.00", recibo)).isEqualTo("37.00" to "3.70")
    }

    @Test fun `un reembolso no ensena desglose, la parte de propina la reparte el SERVIDOR y no la regresa`() {
        val recibo = PaymentReceipt("dev-1", "https://example.invalid/r/dev", "", BigDecimal("30.00"), BigDecimal.ZERO)
        assertThat(desglose("30.00", null, esReembolso = true)).isNull()
        assertThat(desglose("30.00", null, recibo, esReembolso = true)).isNull()
    }

    @Test fun `la pantalla del recibo recibe la propina de la terminal`() {
        val llamada = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
            .substringAfter("                            PaymentSuccessContent(\n").substringBefore("onPrintReceipt")
        assertThat(llamada).contains("propinaDeLaTerminal = currentState.tipAmount,")
    }
}
