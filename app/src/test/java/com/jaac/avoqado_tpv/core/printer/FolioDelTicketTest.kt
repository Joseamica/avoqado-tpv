package com.jaac.avoqado_tpv.core.printer

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.pax.dal.IPrinter
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import org.junit.Test

/**
 * Visto en papel (PAX y N86, 14-dic): la pantalla decía «000134» y el papel «ORD-0000000000134». El papel usa el mismo
 * recorte que la pantalla (`OrderNumberFormatter.display`), y el ticket de Pago rápido toma el número que devuelve el SERVIDOR.
 */
class FolioDelTicketTest {

    private fun papelDe(imprime: (PrinterManager) -> Unit): String {
        val device = mockk<IPrinter>(relaxed = true)
        val lines = mutableListOf<String>()
        every { device.printStr(capture(lines), any()) } answers { Unit }
        every { device.start() } returns 0
        val manager = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        imprime(manager)
        return lines.joinToString("")
    }

    private fun pago(folio: String) = Payment(
        id = "cmvmqk85c003owatlt6wu9pge", orderId = null, orderNumber = folio,
        venueId = "cmvjzw7r70002wamrlf6igos2", amount = BigDecimal("45.00"),
        tipAmount = BigDecimal.ZERO, totalAmount = BigDecimal("45.00"), method = PaymentMethod.CASH,
        processedBy = null, createdAt = Instant.parse("2026-12-14T17:51:07Z"),
        status = PaymentStatus.COMPLETED, tableName = null,
    )

    private fun ticketNexgo(folio: String?): String {
        val t = AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal("45.00"), tipAmount = BigDecimal.ZERO, authCode = "EFECTIVO",
            referenceNumber = "CASH-1", venueName = "Negocio", staffName = "Ana", orderNumber = folio, isCash = true,
        )
        return (t.header + t.body + t.footer).filter { it.left == "FOLIO" }.joinToString { it.right.orEmpty() }
    }

    @Test
    fun `P1 la reimpresion desde Pagos imprime el folio de la pantalla`() {
        val papel = papelDe { it.printPaymentHistoryReceipt(pago("ORD-0000000000134"), venueName = "Negocio") }
        assertThat(papel).contains("Folio: 000134\n")
        assertThat(papel).doesNotContain("ORD-")
    }

    @Test
    fun `P1 el ticket del cobro imprime el folio de la pantalla`() {
        val papel = papelDe { it.printReceipt(
                receiptUrl = null, amount = "45.00", authCode = "EFECTIVO", venueName = "Negocio",
                orderNumber = "ORD-0000000000134",
            ) }
        assertThat(papel).contains("FOLIO: 000134\n")
        assertThat(papel).doesNotContain("ORD-")
    }

    @Test
    fun `P1 el ticket de la Nexgo imprime el folio de la pantalla`() {
        assertThat(ticketNexgo("ORD-0000000000133")).isEqualTo("000133")
    }

    @Test
    fun `control - el folio de la tienda en linea sale entero y sin folio no hay renglon`() {
        assertThat(ticketNexgo("W7K3P")).isEqualTo("W7K3P")
        assertThat(ticketNexgo(null)).isEmpty()
    }

    @Test
    fun `P1 al imprimir, el Pago rapido usa el numero que devolvio el SERVIDOR`() {
        val nexgo = "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPayPaymentViewModel.kt"
        val rutas = mapOf(
            nexgo to "valfolioDelCobro=pendingOrderNumber?:receipt?.orderNumber", // hz:7a1c7b0b:D2: se toma antes de esperar la cuenta
            "src/sandbox/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt" to
                "currentState.orderNumber?:currentState.receipt?.orderNumber",
            "src/production/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt" to
                "currentState.orderNumber?:currentState.receipt?.orderNumber",
        )
        rutas.forEach { (ruta, esperado) ->
            val codigo = File(ruta).readLines().joinToString("\n") { it.substringBefore("//") }.filterNot { it.isWhitespace() }
            assertThat(codigo).contains(esperado)
            if (ruta == nexgo) assertThat(codigo.split("orderNumber=folioDelCobro,")).hasSize(3) // PAX y Nexgo
        }
    }
}
