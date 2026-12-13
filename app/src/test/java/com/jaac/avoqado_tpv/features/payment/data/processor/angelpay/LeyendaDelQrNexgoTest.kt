package com.jaac.avoqado_tpv.features.payment.data.processor.angelpay

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.printer.TextosDelPie
import java.math.BigDecimal
import org.junit.Test

/**
 * hz:abdd85a0:D2: «Escanea para tu ticket y factura» mide 32 letras y en la Nexgo caben 28 (`TextosDelPie.ANCHO_NEXGO`):
 * en un solo renglón el papel la partía a media palabra. Va partida por palabras, como el régimen fiscal.
 */
class LeyendaDelQrNexgoTest {

    private fun renglones(autofactura: Boolean): List<String> =
        AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO, authCode = "A1", referenceNumber = "R1",
            venueName = "Negocio", staffName = "Ana", orderNumber = "7",
            receiptUrl = "https://pay.avoqado.io/r/x", autofacturaAvailable = autofactura,
        ).let { t -> (t.header + t.body + t.footer).mapNotNull { it.text } }

    @Test
    fun `P2 la leyenda con factura cabe en la Nexgo y no corta palabras`() {
        val r = renglones(autofactura = true)
        val i = r.indexOf("Escanea para tu ticket y")
        assertThat(i).isAtLeast(0)
        assertThat(r[i + 1]).isEqualTo("factura")
        assertThat(r.subList(i, i + 2).all { it.length <= TextosDelPie.ANCHO_NEXGO }).isTrue()
    }

    @Test
    fun `P2 la leyenda sin factura tambien cabe sin cortar palabras`() {
        val r = renglones(autofactura = false)
        val i = r.indexOf("Escanea para tu ticket")
        assertThat(i).isAtLeast(0)
        assertThat(r[i + 1]).isEqualTo("digital")
    }
}
