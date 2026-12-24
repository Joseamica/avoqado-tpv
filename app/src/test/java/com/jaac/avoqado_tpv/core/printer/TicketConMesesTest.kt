package com.jaac.avoqado_tpv.core.printer

import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.pax.dal.IPrinter
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** hz:4583764e:D3, bloque 3d: el ticket dice a cuántos meses se cobró, debajo de la tarjeta, y el de contado no cambia. */
class TicketConMesesTest {

    private fun papel(tarjeta: CardDetails): List<String> {
        val device = mockk<IPrinter>(relaxed = true)
        val dictado = mutableListOf<String>()
        every { device.printStr(capture(dictado), any()) } answers { Unit }
        every { device.start() } returns 0
        val manager = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(manager, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        val resultado = manager.printReceipt(receiptUrl = null, amount = "900.00", authCode = "auth", venueName = "Negocio A", cardDetails = tarjeta)
        assert(resultado.isSuccess) { resultado.toString() }
        return dictado.joinToString("").lines()
    }

    private val deContado = CardDetails("****0010", CardBrand.VISA, CardEntryMode.CHIP)

    @Test fun `a meses agrega su linea debajo de la tarjeta y lo demas es igual`() {
        val aMeses = papel(deContado.copy(meses = 3))
        val linea = aMeses.indexOfFirst { "3 meses sin intereses" in it }
        assert(linea > 0) { aMeses.toString() }
        assert(CardEntryMode.CHIP.displayName in aMeses[linea - 1]) { aMeses.toString() }
        assertEquals(sinHora(papel(deContado)), sinHora(aMeses - aMeses[linea]))
    }

    @Test fun `de contado no habla de meses`() = assertFalse(papel(deContado).any { "meses" in it })

    /** El ticket lleva la hora de impresión: las dos tiras pueden caer en minutos distintos. */
    private fun sinHora(papel: List<String>) = papel.map { it.replace(Regex("""\d{1,2}:\d{2}(:\d{2})?"""), "HH:mm") }
}
