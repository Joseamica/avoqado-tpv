package com.jaac.avoqado_tpv.core.printer

import com.angelpay.angelpaysdk.models.PrintTicketItemType
import com.angelpay.angelpaysdk.models.PrintTicketRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** hz:5aca39b0:D3: el importe con letra se parte entre palabras («… 00/1» + «00 M.N» no), en las dos marcas. */
class TicketConImporteConLetraTest {

    private val casos = mapOf(
        "45.00" to "SON: CUARENTA Y CINCO PESOS 00/100 M.N",
        "987654.32" to "SON: NOVECIENTOS OCHENTA Y SIETE MIL SEISCIENTOS CINCUENTA Y CUATRO PESOS 32/100 M.N",
    )

    private fun manager(pax: Boolean) =
        PrinterManager(io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true)).also {
            PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(it, pax)
        }

    private fun imprimir(manager: PrinterManager, importe: String) {
        val resultado = manager.printReceipt(receiptUrl = null, amount = importe, authCode = "auth", venueName = "Negocio A")
        assertTrue(resultado.toString(), resultado.isSuccess)
    }

    private fun comprobar(renglones: List<String>, esperado: String, ancho: Int) {
        assertTrue("renglón más ancho que $ancho: $renglones", renglones.all { it.length <= ancho })
        // Unidos con un espacio dan el texto entero: no se partió una palabra ni se perdió nada.
        assertEquals(esperado, renglones.joinToString(" "))
    }

    @Test
    fun `la PAX parte el importe con letra entre palabras a 32`() {
        for ((importe, esperado) in casos) {
            val device = io.mockk.mockk<com.pax.dal.IPrinter>(relaxed = true)
            val dictado = mutableListOf<String>()
            io.mockk.every { device.printStr(capture(dictado), any()) } answers { Unit }
            io.mockk.every { device.start() } returns 0
            val manager = manager(pax = true)
            PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
                .set(manager, lazyOf(ImpresoraPax(device)))
            imprimir(manager, importe)
            val renglones = dictado.joinToString("").lines().dropWhile { !it.startsWith("SON:") }.takeWhile { it.isNotEmpty() }
            comprobar(renglones, esperado, TextosDelPie.ANCHO)
        }
    }

    @Test
    fun `la Nexgo parte el importe con letra entre palabras a 28`() {
        io.mockk.mockkObject(ImpresoraAngelPay.Companion)
        try {
            for ((importe, esperado) in casos) {
                val enviados = mutableListOf<PrintTicketRequest>()
                io.mockk.every { ImpresoraAngelPay.paraEstaTerminal(any()) } returns
                    ImpresoraAngelPay(enviar = { enviados += it; Result.success(Unit) })
                imprimir(manager(pax = false), importe)
                val renglones = enviados.single().body
                    .dropWhile { it.text?.startsWith("SON:") != true }
                    .takeWhile { it.type == PrintTicketItemType.TEXT }
                    .map { it.text!! }
                comprobar(renglones, esperado, TextosDelPie.ANCHO_NEXGO)
            }
        } finally {
            io.mockk.unmockkObject(ImpresoraAngelPay.Companion)
        }
    }
}
