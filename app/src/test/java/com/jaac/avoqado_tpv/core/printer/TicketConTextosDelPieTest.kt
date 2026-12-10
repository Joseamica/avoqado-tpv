package com.jaac.avoqado_tpv.core.printer

import com.angelpay.angelpaysdk.models.PrintAlignmentRequest
import com.angelpay.angelpaysdk.models.PrintTicketItemRequest
import com.angelpay.angelpaysdk.models.PrintTicketItemType
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hz:41d22374:D2: lo que sale en papel al pie del ticket de venta, en las dos marcas. La PAX con su impresora real dictada
 * renglón por renglón (sólo se sustituye el aparato `IPrinter`), la Nexgo con el ticket que se le entrega al SDK.
 */
class TicketConTextosDelPieTest {

    private val politica = listOf(
        TextoDelPie(listOf("Gracias por tu compra"), Alineacion.CENTRO),
        TextoDelPie(listOf("Cambios por talla o gusto dentro de 15 dias con tu ticket"), Alineacion.IZQUIERDA),
    )

    private fun papelPax(textos: List<TextoDelPie>?, devolucion: Boolean = false): List<String> {
        val device = io.mockk.mockk<com.pax.dal.IPrinter>(relaxed = true)
        val dictado = mutableListOf<String>()
        io.mockk.every { device.printStr(capture(dictado), any()) } answers { Unit }
        io.mockk.every { device.start() } returns 0
        val manager = PrinterManager(io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        val resultado = manager.printReceipt(
            receiptUrl = null, amount = "100.00", authCode = "auth", venueName = "Negocio A", isRefund = devolucion,
            textosDelPie = textos,
        )
        assertTrue(resultado.toString(), resultado.isSuccess)
        // El pie: desde el separador que abre el cierre hasta la versión de la app. Sin textos, el cierre es un solo separador.
        val renglones = dictado.joinToString("").lines()
        val version = renglones.indexOfFirst { "AVOQADO TPV v" in it }
        val separadores = (0 until version).filter { renglones[it] == "=".repeat(32) }
        return renglones.subList(separadores[separadores.size - (if (textos?.isEmpty() == true && !devolucion) 1 else 2)], version)
    }

    @Test
    fun `P1 nunca bajo el diseno y sale exactamente el pie de siempre`() {
        assertEquals(listOf("=".repeat(32), "     Gracias por su compra", "=".repeat(32)), papelPax(null))
    }

    @Test
    fun `la PAX imprime los textos del negocio en lugar del Gracias, partidos a 32 y con su alineacion`() {
        assertEquals(
            listOf(
                "=".repeat(32),
                "     Gracias por tu compra",
                "Cambios por talla o gusto dentro",
                "de 15 dias con tu ticket",
                "=".repeat(32),
            ),
            papelPax(politica),
        )
    }

    @Test
    fun `un diseno sin textos no imprime nada ni un segundo separador`() {
        assertEquals(listOf("=".repeat(32)), papelPax(emptyList()))
    }

    @Test
    fun `P1 una devolucion no lleva la politica de cambios, conserva su Gracias`() {
        val pie = papelPax(politica, devolucion = true)
        assertTrue(pie.toString(), pie.contains("     Gracias por su compra"))
        assertFalse(pie.toString(), pie.any { "Cambios" in it })
    }

    private fun ticketNexgo(textos: List<TextoDelPie>?): List<PrintTicketItemRequest> =
        AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO, authCode = "A1", referenceNumber = "1",
            venueName = "Negocio A", staffName = "Ana", orderNumber = "1", appVersionName = "9.9.9", textosDelPie = textos,
        ).let { it.header + it.body + it.footer }

    /** Igual que en la PAX: del separador que abre el cierre hasta la versión de la app. */
    private fun pieNexgo(textos: List<TextoDelPie>?): List<PrintTicketItemRequest> {
        val todo = ticketNexgo(textos)
        val version = todo.indexOfFirst { it.text?.startsWith("AVOQADO TPV v") == true }
        val separadores = (0 until version).filter { todo[it].type == PrintTicketItemType.DIVIDER }
        return todo.subList(separadores[separadores.size - (if (textos?.isEmpty() == true) 1 else 2)], version)
    }

    @Test
    fun `P1 en la Nexgo, nunca bajo el diseno y sale el Gracias en negritas de siempre`() {
        val pie = pieNexgo(null)
        val gracias = pie.single { it.type == PrintTicketItemType.TEXT }
        assertEquals("Gracias por su compra", gracias.text)
        assertTrue(gracias.style!!.isBold)
    }

    @Test
    fun `la Nexgo imprime los textos partidos a 28 letras con su alineacion y sin Gracias fijo`() {
        val textos = pieNexgo(politica).filter { it.type == PrintTicketItemType.TEXT }
        assertEquals(
            listOf(
                "Gracias por tu compra" to PrintAlignmentRequest.CENTER,
                "Cambios por talla o gusto" to PrintAlignmentRequest.LEFT,
                "dentro de 15 dias con tu" to PrintAlignmentRequest.LEFT,
                "ticket" to PrintAlignmentRequest.LEFT,
            ),
            textos.map { it.text to it.style!!.alignment },
        )
        assertTrue(textos.all { it.text!!.length <= TextosDelPie.ANCHO_NEXGO })
    }

    @Test
    fun `en la Nexgo un diseno sin textos deja un solo separador`() {
        val todo = ticketNexgo(emptyList())
        assertFalse(todo.any { it.text == "Gracias por su compra" })
        val version = todo.indexOfFirst { it.text?.startsWith("AVOQADO TPV v") == true }
        assertEquals(PrintTicketItemType.DIVIDER, todo[version - 1].type)
        assertTrue("dos separadores seguidos", todo[version - 2].type != PrintTicketItemType.DIVIDER)
    }
    // ── Codex r2 #2 y #3: la copia que se pide desde «Pagos» ───────────────────────────────────────────────────────────

    private fun managerCon(textos: List<TextoDelPie>?, pax: Boolean): PrinterManager {
        val storage = io.mockk.mockk<com.jaac.avoqado_tpv.core.data.local.SecureStorage>(relaxed = true)
        io.mockk.every { storage.getVenueId() } returns "venue-a"
        io.mockk.every { storage.textosDelPie(any()) } returns textos
        return PrinterManager(io.mockk.mockk(relaxed = true), storage, io.mockk.mockk(relaxed = true)).also {
            PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(it, pax)
        }
    }

    private fun copiaPax(devolucion: Boolean): String {
        val device = io.mockk.mockk<com.pax.dal.IPrinter>(relaxed = true)
        val dictado = mutableListOf<String>()
        io.mockk.every { device.printStr(capture(dictado), any()) } answers { Unit }
        io.mockk.every { device.start() } returns 0
        val manager = managerCon(politica, pax = true)
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(ImpresoraPax(device)))
        val pago = com.jaac.avoqado_tpv.features.payments.domain.models.Payment(
            id = "cmvmqk85c003owatlt6wu9pge", orderId = null, orderNumber = null, venueId = "venue-a",
            amount = BigDecimal(if (devolucion) "-90.00" else "90.00"), tipAmount = BigDecimal.ZERO,
            totalAmount = BigDecimal(if (devolucion) "-90.00" else "90.00"),
            method = com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CASH, processedBy = null,
            createdAt = java.time.Instant.parse("2026-12-08T18:32:12Z"),
            status = com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus.COMPLETED, tableName = null,
            isRefundTransaction = devolucion,
        )
        assertTrue(manager.printPaymentHistoryReceipt(pago, venueName = "Negocio A").isSuccess)
        return dictado.joinToString("")
    }

    @Test
    fun `la copia de una venta desde Pagos lleva la politica`() {
        assertTrue(copiaPax(devolucion = false).contains("Cambios por talla o gusto dentro"))
    }

    @Test
    fun `P1 la copia de una devolucion desde Pagos no lleva la politica de cambios`() {
        val papel = copiaPax(devolucion = true)
        assertFalse(papel, "Cambios" in papel)
        assertFalse(papel, "Gracias por tu compra" in papel)
    }

    @Test
    fun `P1 la copia en la Nexgo conserva la alineacion del dueno y un texto de guiones no se vuelve divisor`() {
        val textos = listOf(
            TextoDelPie(listOf("Conserva el ticket original"), Alineacion.CENTRO), // 27 letras: centrado con sólo 0-2 espacios
            TextoDelPie(listOf("--------"), Alineacion.CENTRO),
            TextoDelPie(listOf("tienda.mx"), Alineacion.DERECHA),
        )
        val enviados = mutableListOf<com.angelpay.angelpaysdk.models.PrintTicketRequest>()
        val impresora = ImpresoraAngelPay(enviar = { enviados += it; Result.success(Unit) })
        PrinterManager::class.java.getDeclaredMethod("imprimirTextosDelPie", ImpresoraTermica::class.java, List::class.java)
            .apply { isAccessible = true }.invoke(managerCon(textos, pax = false), impresora, textos)
        impresora.start()
        val piezas = enviados.single().body
        assertEquals(
            listOf(
                "Conserva el ticket original" to PrintAlignmentRequest.CENTER,
                "--------" to PrintAlignmentRequest.CENTER,
                "tienda.mx" to PrintAlignmentRequest.RIGHT,
            ),
            piezas.filter { it.type == PrintTicketItemType.TEXT }.map { it.text to it.style!!.alignment },
        )
        assertEquals("solo el separador de cierre", 1, piezas.count { it.type == PrintTicketItemType.DIVIDER })
    }
}
