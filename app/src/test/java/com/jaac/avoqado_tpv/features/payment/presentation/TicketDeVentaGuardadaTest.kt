package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.DatosFiscalesDelTicket
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.printer.ImpresoraPax
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.checkout.data.ImpresoraDeVentaGuardada
import com.jaac.avoqado_tpv.features.checkout.diezMenos
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.ExtraDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.descuentoParaImprimir
import com.jaac.avoqado_tpv.features.checkout.domain.descuentosParaImprimir
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesParaImprimir
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayTicketBuilder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.math.BigDecimal

/** Renderer real hasta IPrinter, sin red ni SDK nativo. No acredita papel físico. */
class TicketDeVentaGuardadaTest {
    private val venta = VentaLocal("c000000000000000000000001", "venue", "staff", null, 1760000000000L, 9000, "{}", listOf(
        RenglonDeTicket("linea-1", "Blusa guardada", 2, 10000, 12000, listOf(
            ExtraDeTicket("extra-1", "Bolsa", 500, "MULTIPLE_CHOICE")), "Para regalo"),
        RenglonDeTicket("linea-2", "Cortesia", 1, 0, 2000, emptyList(), null)))

    @Test fun `ticket local imprime renglones extras descuento total y leyenda sin folio ni QR`() = runTest {
        val device = mockk<com.pax.dal.IPrinter>(relaxed = true)
        val texto = mutableListOf<String>()
        every { device.printStr(capture(texto), any()) } answers { Unit }
        every { device.start() } returns 0
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getVenueName() } returns "Boutique"
        every { storage.getVenueLogo() } returns null
        val printer = PrinterManager(mockk(relaxed = true), storage, io.mockk.mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(printer, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(printer, true)
        val result = ImpresoraDeVentaGuardada.imprimirEnPax(venta, 500, printer, storage)
        assertThat(result.isSuccess).isTrue()
        val papel = texto.joinToString("")
        assertThat(papel).contains("Blusa guardada")
        assertThat(papel).contains("Bolsa")
        assertThat(papel).contains("Para regalo")
        assertThat(papel).contains("Cortesia")
        assertThat(papel).contains("TOTAL: $95.00")
        assertThat(papel).contains("-$10.00")
        assertThat(papel).contains("Venta guardada sin conexión")
        assertThat(papel).doesNotContain("FOLIO")
        assertThat(papel).doesNotContain("Escanea")
    }

    private suspend fun papelDe(venta: VentaLocal, razonSocial: String = "Boutique SA de CV"): String {
        val device = mockk<com.pax.dal.IPrinter>(relaxed = true)
        val texto = mutableListOf<String>()
        every { device.printStr(capture(texto), any()) } answers { Unit }
        every { device.start() } returns 0
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getVenueName() } returns "Boutique"
        every { storage.getVenueLogo() } returns null
        // D50: la terminal está en "venue" y guarda el emisor de "venue" (regla real: sólo se da al ticket de ese negocio).
        every { storage.getVenueId() } returns "venue"
        every { storage.datosFiscalesDelTicket(any()) } answers {
            if (firstArg<String?>() == "venue") DatosFiscalesDelTicket(razonSocial, "BOU010101AA1", delEmisor = true) else DatosFiscalesDelTicket.NINGUNO
        }
        val printer = PrinterManager(mockk(relaxed = true), storage, io.mockk.mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(printer, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(printer, true)
        assertThat(ImpresoraDeVentaGuardada.imprimirEnPax(venta, 0, printer, storage).isSuccess).isTrue()
        return texto.joinToString("")
    }

    @Test fun `hz23711749 D1 la venta guardada lleva el logo de su negocio y nunca el de otro`() = runTest {
        val printer = mockk<PrinterManager>(relaxed = true)
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getVenueLogo() } returns "https://sitio/logo.png"
        for ((terminal, logo) in listOf(venta.venueId to "https://sitio/logo.png", "otro" to null)) {
            every { storage.getVenueId() } returns terminal
            ImpresoraDeVentaGuardada.imprimirEnPax(venta, 0, printer, storage)
            io.mockk.verify(exactly = 1) {
                printer.printReceipt(
                    receiptUrl = any(), amount = any(), authCode = any(), tipAmount = any(), cardDetails = any(), referenceNumber = any(),
                    venueName = any(), venueLogoUrl = logo, venueLegalName = any(), venueRfc = any(), venueRegimenFiscal = any(),
                    venueAddress = any(), venueCity = any(), venueState = any(), venueZipCode = any(), staffName = any(), orderNumber = any(),
                    orderItems = any(), discountAmount = any(), autofacturaAvailable = any(), ventaGuardadaSinConexion = any(), textosDelPie = any(),
                )
            }
        }
    }

    @Test fun `control D50 el ticket de la venta guardada lleva el emisor de su negocio`() = runTest {
        val papel = papelDe(venta)
        assertThat(papel).contains("Boutique SA de CV")
        assertThat(papel).contains("RFC: BOU010101AA1")
    }

    @Test fun `D50 Codex r1 2 la razon social larga del emisor sale completa en varios renglones`() = runTest {
        val papel = papelDe(venta, razonSocial = "OPERADORA GASTRONOMICA DEL VALLE DE MEXICO SA DE CV")
        assertThat(papel).contains("OPERADORA GASTRONOMICA DEL VALLE")
        assertThat(papel).contains("DE MEXICO SA DE CV")
        assertThat(papel).contains("RFC: BOU010101AA1")
    }

    @Test fun `P1 D50 la venta guardada de otro negocio sale sin la razon social ni el RFC del negocio de la terminal`() = runTest {
        // Se guardó sin red en "venue-B"; la terminal se reactivó en "venue" antes de imprimirla.
        val papel = papelDe(venta.copy(venueId = "venue-B"))
        assertThat(papel).doesNotContain("BOU010101AA1")
        assertThat(papel).doesNotContain("Boutique SA de CV")
    }

    /** hz:2eb4740a:D13 · Un café de $50 con 20 %: a precio completo, «Hora feliz» aparte y el total cobrado. En las dos marcas. */
    private val conHoraFeliz = venta.copy(totalCents = 4000, renglones = listOf(
        RenglonDeTicket("linea-1", "Cafe", 1, 4000, 5000, emptyList(), null, descuentoAutomatico = "Hora feliz", descuentoAutomaticoCents = 1000)))

    @Test fun `el papel de la PAX trae el descuento que se puso solo con su nombre`() = runTest {
        val papel = papelDe(conHoraFeliz)
        assertThat(papel).containsMatch("Cafe +\\$50.00")
        assertThat(papel).containsMatch("Hora feliz: +-\\$10.00 MXN")
        assertThat(papel).contains("TOTAL: $40.00")
    }

    private fun nexgoDe(venta: VentaLocal): List<String> {
        val ticket = AngelPayTicketBuilder().buildPaymentTicket(
            amount = BigDecimal.valueOf(venta.totalCents.toLong(), 2), tipAmount = BigDecimal.ZERO, authCode = "EFECTIVO", referenceNumber = null,
            venueName = "Boutique", staffName = null, orderNumber = null, orderItems = renglonesParaImprimir(venta),
            discountAmount = descuentoParaImprimir(venta), descuentos = descuentosParaImprimir(venta), isCash = true,
        )
        return (ticket.header + ticket.body + ticket.footer).map { "${it.left} ${it.right}" }
    }

    @Test fun `el papel de la Nexgo trae el descuento que se puso solo con su nombre`() {
        assertThat(nexgoDe(conHoraFeliz)).containsAtLeast("1 x Cafe $50.00 MXN", "Subtotal $50.00 MXN", "Hora feliz -$10.00 MXN").inOrder()
    }

    /** hz:2eb4740a:D14 · «$10 menos» en 3 cremas de $50, del carrito al papel de las dos marcas. */
    @Test fun `con pesos por pieza el papel dice lo que rebajan todas y el total de la pantalla`() = runTest {
        val cremas = CartItem(type = CartItemType.ProductItem("p-1"), name = "Crema", unitPriceCents = 5000, quantity = 3, automatico = diezMenos.copy(nombre = "Cremas"))
        val cart = CartState(items = listOf(cremas))
        val tres = venta.copy(totalCents = cart.totalCents, renglones = renglonesDeTicket(cart, venta.llave, emptyMap()))

        val papel = papelDe(tres)
        assertThat(papel).containsMatch("Crema +\\$150.00")
        assertThat(papel).containsMatch("Cremas: +-\\$30.00 MXN")
        assertThat(papel).contains("TOTAL: $120.00")
        assertThat(nexgoDe(tres)).containsAtLeast("3 x Crema $150.00 MXN", "Subtotal $150.00 MXN", "Cremas -$30.00 MXN").inOrder()
    }
}
