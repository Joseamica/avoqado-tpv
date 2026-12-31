package com.jaac.avoqado_tpv.core.printer

import com.angelpay.angelpaysdk.models.PrintTicketRequest
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.ordering.data.dto.OrderItemDetailDto
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toOrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.payment.data.ImpresoraDelCobroEnEfectivo
import com.jaac.avoqado_tpv.features.payment.data.TicketDeEfectivo
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * hz:2d85d6fc:D1 (N86, 30-dic): medio kilo de jamón a $180 el kilo salía «1 x Jamón $90.00» y nada más; quien lo compra no podía comprobar
 * cuánto le pesaron. Va debajo del producto, como en el papel de la tablet, en las dos marcas.
 */
class TicketConKilosTest {

    /** Como lo contesta el SERVIDOR en la cuenta: los decimales vienen como texto. */
    private fun delServidor(nombre: String, precio: String, total: String, kilos: String?): OrderItem = Gson().fromJson(
        """{"id":"i-$nombre","orderId":"o1","productId":"p1","productName":"$nombre","quantity":1,"unitPrice":"$precio","total":"$total",
           "notes":null,"createdAt":"2026-12-30T22:00:00.000Z","sentToKitchenAt":null${kilos?.let { ""","weightQuantity":"$it"""" }.orEmpty()}}""",
        OrderItemDetailDto::class.java,
    ).toOrderItem()

    private val cuenta = listOf(delServidor("Jamón", "180", "90", "0.5"), delServidor("Pan", "10", "10", null))

    private fun dictadoEnLaPax(imprimir: (PrinterManager) -> Result<Unit>): List<String> {
        val device = io.mockk.mockk<com.pax.dal.IPrinter>(relaxed = true)
        val dictado = mutableListOf<String>()
        io.mockk.every { device.printStr(capture(dictado), any()) } answers { Unit }
        io.mockk.every { device.start() } returns 0
        val manager = PrinterManager(io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(manager, lazyOf(ImpresoraPax(device)))
        val resultado = imprimir(manager)
        assertThat(resultado.exceptionOrNull()).isNull()
        return dictado.joinToString("").lines()
    }

    @Test
    fun `en la Nexgo, los kilos y el precio por kilo van debajo del producto`() {
        val papel: PrintTicketRequest = AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO, authCode = "EFECTIVO", referenceNumber = null,
            venueName = "Negocio A", staffName = null, orderNumber = "42", orderItems = cuenta, isCash = true,
        )
        val renglones = papel.body.map { it.left ?: it.text }
        val jamon = renglones.indexOf("1 x Jamón")
        assertThat(renglones[jamon + 1]).isEqualTo("  0.500 kg x \$180.00/kg")
        assertThat(renglones[jamon + 2]).isEqualTo("1 x Pan")
        assertThat(renglones.count { it?.contains(" kg") == true }).isEqualTo(1)
    }

    @Test
    fun `en la PAX, igual y sin pasarse del renglon`() {
        val pesado = delServidor("Lomo", "12345.5", "1234537.65", "99.999")
        val renglones = dictadoEnLaPax {
            it.printReceipt(receiptUrl = null, amount = "100.00", authCode = "auth", venueName = "Negocio A", orderItems = cuenta + pesado)
        }
        val jamon = renglones.indexOfFirst { it.startsWith("1     Jamón") }
        assertThat(renglones[jamon + 1]).isEqualTo("  0.500 kg x \$180.00/kg")
        assertThat(renglones[jamon + 2]).startsWith("1     Pan")
        assertThat(renglones).contains("  99.999 kg x \$12,345.50/kg")
        assertThat(renglones.filter { " kg" in it }).hasSize(2)
        assertThat(renglones.filter { " kg" in it }.all { it.length <= TextosDelPie.ANCHO }).isTrue()
    }

    /** El efectivo de Mesas ya decía los kilos junto al nombre, sin el precio por kilo: ahora es el mismo renglón que en los demás. */
    @Test
    fun `el papel del efectivo de Mesas dice lo mismo`() {
        val guardado = io.mockk.mockk<SecureStorage>(relaxed = true)
        val renglones = dictadoEnLaPax { impresora ->
            runBlocking {
                ImpresoraDelCobroEnEfectivo(impresora, guardado).imprimir(
                    TicketDeEfectivo(
                        total = BigDecimal("90.00"), propina = BigDecimal.ZERO,
                        renglones = listOf(TicketDeEfectivo.Renglon(1, "Jamón", BigDecimal("90.00"), kilos = 0.5, precioPorKilo = BigDecimal("180"))),
                    ),
                )
            }
        }
        val jamon = renglones.indexOfFirst { it.startsWith("1     Jamón") }
        assertThat(renglones[jamon + 1]).isEqualTo("  0.500 kg x \$180.00/kg")
    }

    @Test
    fun `sin el precio por kilo salen sólo los kilos`() {
        assertThat(delServidor("Jamón", "0", "0", "0.35").kilosDelPapel).isEqualTo("0.350 kg")
        assertThat(delServidor("Pan", "10", "10", null).kilosDelPapel).isNull()
    }

    /** Como `nombreEnCocina` del SERVIDOR y la comanda de la tablet: la cocina necesita saber cuánto preparar. */
    @Test
    fun `la comanda dice los kilos junto al nombre, sin precio`() {
        val renglones = dictadoEnLaPax { it.printKitchenTicket(orderNumber = "42", orderItems = cuenta) }
        assertThat(renglones).contains("1x Jamón (0.500 kg)")
        assertThat(renglones).contains("1x Pan")
        assertThat(renglones.none { "$" in it }).isTrue()
    }
}
