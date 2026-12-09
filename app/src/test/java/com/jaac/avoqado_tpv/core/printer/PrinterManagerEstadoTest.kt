package com.jaac.avoqado_tpv.core.printer

import android.graphics.Bitmap
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import org.junit.Test

/**
 * D19 (hz:b0c28cec:D19): qué le dice a la cajera cada código de `IPrinter.getStatus()` (NeptuneLite 4.10, doc oficial).
 * La A910S contesta 2 también con la TAPA abierta (medido en la PAX el 4-dic): el texto no puede decir sólo «sin papel».
 */
class PrinterManagerEstadoTest {

    private class ImpresoraConEstado(private val codigo: Int, private val alImprimir: Int = 0) : ImpresoraTermica {
        override fun init() = Unit
        override fun printStr(str: String, charset: String?) = Unit
        override fun printBitmap(bitmap: Bitmap) = Unit
        override fun start(): Int = alImprimir
        override fun getStatus(): Int = codigo
    }

    private fun manager(impresora: ImpresoraTermica): PrinterManager {
        val manager = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(impresora))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        return manager
    }

    private fun estado(codigo: Int): PrinterStatusResult = manager(ImpresoraConEstado(codigo)).checkPrinterStatus()

    @Test
    fun `si el papel se acaba a media impresion la comanda dice papel y tapa y no el codigo`() {
        // Codex r1 #2: start() devuelve los mismos códigos que getStatus(); antes salía «(código: 2)».
        val renglon = com.jaac.avoqado_tpv.features.ordering.domain.OrderItem(
            id = "r1", orderId = "ord-1", productId = "", productName = "Latte", productSku = null, quantity = 1,
            unitPrice = java.math.BigDecimal.ZERO, totalPrice = java.math.BigDecimal.ZERO, notes = null,
            kitchenStatus = com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus.PENDING,
            createdAt = java.time.Instant.EPOCH, sentToKitchenAt = null,
        )
        val resultado = manager(ImpresoraConEstado(codigo = 0, alImprimir = 2)).printKitchenTicket("W7K3P", null, listOf(renglon))
        assertThat(resultado.exceptionOrNull()?.message).isEqualTo("Revisa que la impresora tenga papel y que la tapa esté bien cerrada.")
    }

    @Test
    fun `codigo 2 dice papel y tapa porque la A910S no los distingue`() {
        val e = estado(2)
        assertThat(e.isReady).isFalse()
        assertThat(e.hasPaper).isFalse()
        assertThat(e.message).isEqualTo("Revisa que la impresora tenga papel y que la tapa esté bien cerrada.")
    }

    @Test
    fun `codigo -5 es la tapa abierta en los modelos que si la distinguen`() {
        val e = estado(-5)
        assertThat(e.isReady).isFalse()
        assertThat(e.message).isEqualTo("La tapa de la impresora está abierta: ciérrala.")
    }

    @Test
    fun `codigos 4 8 y 9 dicen lo que dice la doc de PAX y ninguno cuenta como lista`() {
        assertThat(estado(4).message).isEqualTo("La impresora tiene una falla.")
        assertThat(estado(8).message).isEqualTo("La impresora está muy caliente: espera un momento.")
        assertThat(estado(9).message).isEqualTo("Batería baja para imprimir: conecta el cargador.")
        listOf(4, 8, 9).forEach { assertThat(estado(it).isReady).isFalse() }
        assertThat(estado(8).isPaperLow).isFalse()
    }

    @Test
    fun `codigo 0 sigue lista`() {
        val e = estado(0)
        assertThat(e.isReady).isTrue()
        assertThat(e.hasPaper).isTrue()
    }
}
