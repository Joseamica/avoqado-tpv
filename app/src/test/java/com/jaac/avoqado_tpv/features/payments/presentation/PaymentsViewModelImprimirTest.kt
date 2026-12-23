package com.jaac.avoqado_tpv.features.payments.presentation

import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.payments.domain.models.PaginatedPayments
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.jaac.avoqado_tpv.features.payments.domain.models.ResultadoLigaRecibo
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** hz:7a1c7b0b:D1: «Imprimir pagos» dice qué no salió y conserva seleccionado sólo eso. */
class PaymentsViewModelImprimirTest {
    @get:Rule val dispatcher = MainDispatcherRule()
    private val repository = mockk<PaymentRepository>()
    private val printer = mockk<PrinterManager>()
    private val mandados = CopyOnWriteArrayList<String>()
    private val sinPapel = "No salió el ticket. Revisa que la impresora tenga papel y que la tapa esté bien cerrada."

    private fun pago(id: String) = Payment(
        id = id, orderId = "orden-$id", orderNumber = "120", venueId = "venue", amount = BigDecimal("90"),
        tipAmount = BigDecimal.ZERO, totalAmount = BigDecimal("90"), method = PaymentMethod.CASH, processedBy = null,
        createdAt = Instant.parse("2026-10-13T13:08:00Z"), status = PaymentStatus.COMPLETED, tableName = null,
    )

    /** ViewModel con [ids] seleccionados y la ventana «Imprimir pagos» abierta. */
    private fun conSeleccion(vararg ids: String, enLaLista: List<String> = ids.toList()): PaymentsViewModel {
        val pagos = enLaLista.map(::pago)
        val storage = mockk<SecureStorage>()
        every { storage.getVenueId() } returns "venue"
        every { storage.getVenueName() } returns "Negocio de prueba"
        every { storage.getSerialNumber() } returns "TEST"
        val permissions = mockk<PermissionsRepository>()
        coEvery { permissions.hasPermission(any()) } returns false
        coEvery { repository.getPaymentHistory(any(), any(), any(), any(), any(), any()) } returns
            Result.Success(PaginatedPayments(pagos, pagos.size, 1, 20))
        coEvery { repository.getReceiptLink(any(), any()) } returns ResultadoLigaRecibo.SinRed
        return PaymentsViewModel(repository, storage, permissions, printer).apply {
            togglePrintMode(true)
            ids.map(::pago).forEach(::togglePaymentSelection)
            showPrintDialog()
        }
    }

    private fun imprimeUnoPorUno(fallo: (id: String) -> String?) {
        every { printer.printPaymentHistoryReceipt(any(), any(), any(), any()) } answers {
            val id = firstArg<Payment>().id
            mandados += id
            fallo(id)?.let { kotlin.Result.failure<Unit>(Exception(it)) } ?: kotlin.Result.success(Unit)
        }
    }

    private fun PaymentsViewModel.imprimirYEsperar(modo: PaymentPrintMode) {
        printSelectedPayments(modo)
        runBlocking { withTimeout(5_000) { imprimiendo.first { !it } } }
    }

    @Test fun `si todos salen se cierra y sale del modo de imprimir como siempre`() {
        imprimeUnoPorUno { null }
        val vm = conSeleccion("a", "b")

        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        assertEquals(listOf("a", "b"), mandados)
        assertFalse(vm.showPrintDialog.value)
        assertFalse(vm.isPrintMode.value)
        assertTrue(vm.selectedPaymentsForPrint.value.isEmpty())
        assertNull(vm.avisoDeImpresion.value)
    }

    @Test fun `si uno no sale se detiene, lo dice y quedan seleccionados solo los que faltan`() {
        imprimeUnoPorUno { if (it == "b") sinPapel else null }
        val vm = conSeleccion("a", "b", "c")

        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        assertEquals("sin papel no se manda el siguiente", listOf("a", "b"), mandados)
        assertEquals(setOf("b", "c"), vm.selectedPaymentsForPrint.value)
        assertTrue(vm.showPrintDialog.value)
        assertTrue(vm.isPrintMode.value)
        assertEquals("$sinPapel Van 1 de 3 tickets; lo que falta sigue seleccionado.", vm.avisoDeImpresion.value)

        // Ya con papel: sólo lo que faltó, sin repetir «a».
        mandados.clear()
        imprimeUnoPorUno { null }
        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        assertEquals(listOf("b", "c"), mandados)
        assertFalse(vm.showPrintDialog.value)
        assertNull(vm.avisoDeImpresion.value)
    }

    @Test fun `si no sale ninguno el aviso trae solo la causa`() {
        imprimeUnoPorUno { sinPapel }
        val vm = conSeleccion("a", "b")

        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        assertEquals(setOf("a", "b"), vm.selectedPaymentsForPrint.value)
        assertEquals(sinPapel, vm.avisoDeImpresion.value)
    }

    @Test fun `el resumen que no sale lo dice y conserva toda la seleccion`() {
        every { printer.printPaymentsSummary(any(), any(), any()) } returns kotlin.Result.failure(Exception(sinPapel))
        val vm = conSeleccion("a", "b")

        vm.imprimirYEsperar(PaymentPrintMode.SUMMARY)

        assertEquals(setOf("a", "b"), vm.selectedPaymentsForPrint.value)
        assertTrue(vm.showPrintDialog.value)
        assertEquals(sinPapel, vm.avisoDeImpresion.value)
    }

    @Test fun `una falla inesperada tambien se dice y no pierde lo que falta`() {
        every { printer.printPaymentHistoryReceipt(any(), any(), any(), any()) } answers {
            if (firstArg<Payment>().id == "b") throw IllegalStateException("boom") else kotlin.Result.success(Unit)
        }
        val vm = conSeleccion("a", "b")

        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        assertEquals(setOf("b"), vm.selectedPaymentsForPrint.value)
        assertEquals("No se pudo imprimir. Intenta de nuevo. Van 1 de 2 tickets; lo que falta sigue seleccionado.", vm.avisoDeImpresion.value)
    }

    @Test fun `dos toques mandan una sola impresion y cerrar la ventana a media impresion no esconde el fallo`() {
        val empezo = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        every { printer.printPaymentsSummary(any(), any(), any()) } answers {
            empezo.countDown()
            seguir.await(5, TimeUnit.SECONDS)
            kotlin.Result.failure(Exception(sinPapel))
        }
        val vm = conSeleccion("a")

        vm.printSelectedPayments(PaymentPrintMode.SUMMARY)
        assertTrue(empezo.await(5, TimeUnit.SECONDS))
        vm.printSelectedPayments(PaymentPrintMode.SUMMARY)
        vm.togglePrintMode(false)
        seguir.countDown()
        runBlocking { withTimeout(5_000) { vm.imprimiendo.first { !it } } }

        verify(exactly = 1) { printer.printPaymentsSummary(any(), any(), any()) }
        assertEquals(setOf("a"), vm.selectedPaymentsForPrint.value)
        assertTrue(vm.showPrintDialog.value)
        assertTrue(vm.isPrintMode.value)
        assertEquals(sinPapel, vm.avisoDeImpresion.value)
    }

    @Test fun `un pago elegido que ya no esta en la lista se dice antes de imprimir`() {
        imprimeUnoPorUno { null }
        val vm = conSeleccion("a", "b", "c", enLaLista = listOf("a"))

        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        assertTrue("no imprime hasta que la cajera lo sepa", mandados.isEmpty())
        assertTrue(vm.showPrintDialog.value)
        assertEquals(setOf("a"), vm.selectedPaymentsForPrint.value)
        assertTrue(vm.avisoDeImpresion.value!!.startsWith("La lista cambió y algunos pagos que elegiste ya no están."))

        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)
        assertEquals(listOf("a"), mandados)
        assertFalse(vm.showPrintDialog.value)
    }

    @Test fun `si ninguno de los elegidos sigue en la lista pide elegirlos otra vez`() {
        val vm = conSeleccion("b", enLaLista = listOf("a"))

        vm.imprimirYEsperar(PaymentPrintMode.SUMMARY)

        assertTrue(vm.selectedPaymentsForPrint.value.isEmpty())
        assertEquals("Los pagos que elegiste ya no están en la lista. Elígelos otra vez.", vm.avisoDeImpresion.value)
    }

    @Test fun `cancelar a media tanda acaba el ticket en curso y deja elegidos los que faltan`() {
        val empezo = CountDownLatch(1)
        val seguir = CountDownLatch(1)
        every { printer.printPaymentHistoryReceipt(any(), any(), any(), any()) } answers {
            mandados += firstArg<Payment>().id
            empezo.countDown()
            seguir.await(5, TimeUnit.SECONDS)
            kotlin.Result.success(Unit)
        }
        val vm = conSeleccion("a", "b", "c")

        vm.printSelectedPayments(PaymentPrintMode.INDIVIDUAL)
        assertTrue(empezo.await(5, TimeUnit.SECONDS))
        vm.dismissPrintDialog()
        assertTrue(vm.deteniendo.value)
        assertTrue("sigue a la vista hasta saber si salió el que está en curso", vm.showPrintDialog.value)
        seguir.countDown()
        runBlocking { withTimeout(5_000) { vm.imprimiendo.first { !it } } }

        assertEquals(listOf("a"), mandados)
        assertEquals(setOf("b", "c"), vm.selectedPaymentsForPrint.value)
        assertFalse(vm.showPrintDialog.value)
        assertTrue(vm.isPrintMode.value)
        assertFalse(vm.deteniendo.value)
    }

    @Test fun `cerrar la ventana quita el aviso y conserva la seleccion`() {
        imprimeUnoPorUno { sinPapel }
        val vm = conSeleccion("a")
        vm.imprimirYEsperar(PaymentPrintMode.INDIVIDUAL)

        vm.dismissPrintDialog()

        assertNull(vm.avisoDeImpresion.value)
        assertEquals(setOf("a"), vm.selectedPaymentsForPrint.value)
    }
}
