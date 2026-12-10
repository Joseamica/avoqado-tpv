package com.jaac.avoqado_tpv.core.printer

import com.angelpay.angelpaysdk.models.PrintTicketItemType
import com.jaac.avoqado_tpv.core.data.local.DatosFiscalesDelTicket
import com.jaac.avoqado_tpv.core.data.network.dto.ReceiptInfoDto
import com.jaac.avoqado_tpv.core.data.network.dto.VenueDetailsDto
import com.jaac.avoqado_tpv.core.data.network.dto.datosFiscalesDeLaRespuesta
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hz:41d22374:D3 (CFF 29-A fr. I): el régimen fiscal del emisor sale debajo del RFC, sólo si el negocio capturó sus datos
 * fiscales; con el RFC de las columnas de siempre (legacy) no sale nada.
 */
class TicketConRegimenFiscalTest {

    private val regimen = "612 Personas Físicas con Actividades Empresariales y Profesionales"

    private fun papelPax(regimenFiscal: String?): List<String> {
        val device = io.mockk.mockk<com.pax.dal.IPrinter>(relaxed = true)
        val dictado = mutableListOf<String>()
        io.mockk.every { device.printStr(capture(dictado), any()) } answers { Unit }
        io.mockk.every { device.start() } returns 0
        val manager = PrinterManager(io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        val resultado = manager.printReceipt(
            receiptUrl = null, amount = "100.00", authCode = "auth", venueName = "Negocio A",
            venueLegalName = "Negocio A SA de CV", venueRfc = "NAA010101AA1", venueRegimenFiscal = regimenFiscal,
        )
        assert(resultado.isSuccess) { resultado.toString() }
        return dictado.joinToString("").lines()
    }

    @Test
    fun `P1 la PAX imprime el regimen debajo del RFC, partido a 32 por palabras`() {
        val papel = papelPax(regimen)
        val rfc = papel.indexOf("RFC: NAA010101AA1")
        assertEquals(
            listOf("Régimen: 612 Personas Físicas", "con Actividades Empresariales y", "Profesionales"),
            papel.subList(rfc + 1, rfc + 4),
        )
    }

    @Test
    fun `P1 sin regimen la PAX no imprime un Regimen vacio`() {
        assertFalse(papelPax(null).any { "Régimen" in it })
        assertFalse(papelPax("  ").any { "Régimen" in it })
    }

    private fun ticketNexgo(regimenFiscal: String?) =
        AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO, authCode = "A1", referenceNumber = "1",
            venueName = "Negocio A", venueLegalName = "Negocio A SA de CV", venueRfc = "NAA010101AA1",
            venueRegimenFiscal = regimenFiscal, staffName = "Ana", orderNumber = "1", appVersionName = "9.9.9",
        ).header

    @Test
    fun `P1 la Nexgo lleva el regimen justo debajo del RFC, partido por palabras a 28`() {
        val header = ticketNexgo(regimen)
        val rfc = header.indexOfFirst { it.text == "RFC: NAA010101AA1" }
        val renglones = header.subList(rfc + 1, rfc + 5)
        assertEquals(
            listOf("Régimen: 612 Personas", "Físicas con Actividades", "Empresariales y", "Profesionales"),
            renglones.map { it.text },
        )
        // Codex D3 r1 #3: nunca un PARAGRAPH, que el SDK corta cada 32 letras a media palabra.
        assert(renglones.all { it.type == PrintTicketItemType.TEXT })
    }

    @Test
    fun `P1 ningun regimen del catalogo se parte a media palabra en la Nexgo`() {
        val resico = "626 Régimen Simplificado de Confianza (RESICO)"
        val textos = ticketNexgo(resico).dropWhile { it.text != "RFC: NAA010101AA1" }.drop(1)
            .takeWhile { it.type == PrintTicketItemType.TEXT }.map { it.text!! }
        assert(textos.all { it.length <= TextosDelPie.ANCHO_NEXGO }) { textos.toString() }
        assertEquals("Régimen: $resico", textos.joinToString(" "))
    }

    // ── Codex D3 r1 #2: la copia que se pide desde «Pagos» ────────────────────────────────────────────────────────────

    private fun copiaPax(fiscal: DatosFiscalesDelTicket): List<String> {
        val device = io.mockk.mockk<com.pax.dal.IPrinter>(relaxed = true)
        val dictado = mutableListOf<String>()
        io.mockk.every { device.printStr(capture(dictado), any()) } answers { Unit }
        io.mockk.every { device.start() } returns 0
        val storage = io.mockk.mockk<com.jaac.avoqado_tpv.core.data.local.SecureStorage>(relaxed = true)
        io.mockk.every { storage.getVenueId() } returns "venue-a"
        io.mockk.every { storage.textosDelPie(any()) } returns null
        io.mockk.every { storage.datosFiscalesDelTicket("venue-a") } returns fiscal
        val manager = PrinterManager(io.mockk.mockk(relaxed = true), storage, io.mockk.mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        val pago = com.jaac.avoqado_tpv.features.payments.domain.models.Payment(
            id = "cmvmqk85c003owatlt6wu9pge", orderId = null, orderNumber = null, venueId = "venue-a",
            amount = BigDecimal("90.00"), tipAmount = BigDecimal.ZERO, totalAmount = BigDecimal("90.00"),
            method = com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CASH, processedBy = null,
            createdAt = java.time.Instant.parse("2026-12-08T18:32:12Z"),
            status = com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus.COMPLETED, tableName = null,
        )
        assert(manager.printPaymentHistoryReceipt(pago, venueName = "Negocio A").isSuccess)
        return dictado.joinToString("").lines()
    }

    @Test
    fun `P1 la copia desde Pagos lleva razon social, RFC y regimen como el ticket del cobro`() {
        val papel = copiaPax(DatosFiscalesDelTicket("Negocio A SA de CV", "NAA010101AA1", delEmisor = true, regimenFiscal = regimen))
        val rfc = papel.indexOf("RFC: NAA010101AA1")
        assert(rfc > 0) { papel.toString() }
        assert(papel.subList(0, rfc).any { "Negocio A SA de CV" in it })
        assertEquals("Régimen: 612 Personas Físicas", papel[rfc + 1])
    }

    @Test
    fun `la copia desde Pagos sin datos fiscales sale como antes, con el nombre y sin RFC ni regimen`() {
        val papel = copiaPax(DatosFiscalesDelTicket.NINGUNO)
        assert(papel.any { "Negocio A" in it })
        assertFalse(papel.any { "RFC:" in it || "Régimen" in it })
    }

    @Test
    fun `P1 sin regimen la Nexgo no lo menciona`() {
        assertFalse(ticketNexgo(null).any { it.text?.contains("Régimen") == true })
    }

    // ── De dónde sale: sólo del emisor de Facturación ───────────────────────────────────────────────────────────────────

    @Test
    fun `el regimen viaja con el emisor principal`() {
        val venue = VenueDetailsDto(
            id = "v1", name = "Negocio A",
            receiptInfo = ReceiptInfoDto(legalName = "Negocio A SA de CV", rfc = "NAA010101AA1", regimenFiscal = regimen),
        )
        assertEquals(regimen, datosFiscalesDeLaRespuesta(venue, emisorGuardadoDeEsteNegocio = false)!!.regimenFiscal)
    }

    @Test
    fun `P1 con el RFC legacy no hay regimen`() {
        val venue = VenueDetailsDto(id = "v1", name = "Negocio A", legalName = "VIEJO SA", rfc = "VIE900101AAA", receiptInfo = ReceiptInfoDto())
        val datos = datosFiscalesDeLaRespuesta(venue, emisorGuardadoDeEsteNegocio = false)!!
        assertEquals("VIE900101AAA", datos.rfc)
        assertNull(datos.regimenFiscal)
    }

    @Test
    fun `un SERVIDOR anterior a D3 no manda regimen y el ticket sale como siempre`() {
        val venue = VenueDetailsDto(id = "v1", name = "Negocio A", receiptInfo = ReceiptInfoDto(legalName = "Negocio A SA de CV", rfc = "NAA010101AA1"))
        assertEquals(
            DatosFiscalesDelTicket("Negocio A SA de CV", "NAA010101AA1", delEmisor = true, regimenFiscal = null),
            datosFiscalesDeLaRespuesta(venue, emisorGuardadoDeEsteNegocio = false),
        )
    }
}
