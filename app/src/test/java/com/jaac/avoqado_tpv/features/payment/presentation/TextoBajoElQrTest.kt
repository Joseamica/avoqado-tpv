package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import org.junit.Test
import java.math.BigDecimal

/** hz:6e9bf65f:D12: sin liga del ticket no hay QR, y la pantalla no puede pedir que lo escaneen. */
class TextoBajoElQrTest {
    private fun recibo(liga: String, estado: String? = null) =
        PaymentReceipt("pago-1", liga, "abc", BigDecimal("100.00"), BigDecimal.ZERO, serverStatus = estado)
    private val escanea = "Escanea el código QR para descargar el ticket y dejar una calificación"

    @Test fun `con liga pide escanear como siempre`() {
        assertThat(textoBajoElQr(recibo("https://example.invalid/r/abc"))).isEqualTo(escanea)
    }

    @Test fun `mientras no llega el recibo no pide escanear un cuadro vacio`() {
        assertThat(textoBajoElQr(null)).isEqualTo("Preparando el ticket…")
    }

    @Test fun `registrado sin liga dice que ya quedo registrado`() {
        assertThat(textoBajoElQr(recibo(""))).isEqualTo("Ya quedó registrado en Avoqado")
    }

    @Test fun `un pago que el servidor guardo con duda no dice registrado`() {
        assertThat(textoBajoElQr(recibo("", estado = "PENDING"))).isEqualTo(escanea)
    }
}
