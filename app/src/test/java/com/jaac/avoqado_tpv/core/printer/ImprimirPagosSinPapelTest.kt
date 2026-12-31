package com.jaac.avoqado_tpv.core.printer

import com.angelpay.angelpaysdk.AngelPaySDK
import com.angelpay.angelpaysdk.models.AngelPaySdkException
import com.angelpay.angelpaysdk.models.CallResult
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalGrouping
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod
import com.nexgo.oaf.apiv3.SdkResult
import com.nexgo.oaf.apiv3.device.printer.Printer
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import java.math.BigDecimal
import java.time.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * hz:7a1c7b0b:D1: el ticket y el resumen de «Pagos». En la Nexgo, `AngelPaySDK.printTicket` contesta éxito al ENVIAR: aquí la
 * impresora de mentiras (la misma que usa el SDK) dice después si salió.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = android.app.Application::class, sdk = [28])
class ImprimirPagosSinPapelTest {
    private val sinPapel = "No salió el ticket. Revisa que la impresora tenga papel y que la tapa esté bien cerrada."
    private val nexgo = mockk<Printer>(relaxed = true)
    private var estado = SdkResult.Success
    /** Cuántas consultas más va a contestar «ocupada». */
    private var ocupada = 0
    private val pago = Payment(
        id = "p1", orderId = null, orderNumber = null, venueId = "v1", amount = BigDecimal("90"), tipAmount = BigDecimal.ZERO,
        totalAmount = BigDecimal("90"), method = PaymentMethod.CASH, processedBy = null,
        createdAt = Instant.parse("2026-10-24T18:32:12Z"), status = PaymentStatus.COMPLETED, tableName = null,
    )

    private val periodo = HistoricalPeriod(
        periodStart = pago.createdAt, periodEnd = pago.createdAt, grouping = HistoricalGrouping.DAILY, label = "24 de octubre de 2026",
        subtitle = "Sábado", totalSales = BigDecimal("90"), totalOrders = 1, totalProducts = 0, averageOrderValue = BigDecimal("90"),
        salesChange = null, ordersChange = null,
    )

    @Before fun setup() {
        mockkObject(AngelPaySDK)
        every { AngelPaySDK.getDeviceInfo() } returns null
        every { nexgo.initPrinter() } answers { if (ocupada > 0) { ocupada--; SdkResult.Printer_Busy } else SdkResult.Success }
        every { nexgo.status } answers { estado }
        every { AngelPaySDK.printTicket(any()) } returns Result.success(Unit)
    }

    @After fun finish() = unmockkAll()

    private fun manager(pax: ImpresoraTermica? = null): PrinterManager {
        val gateway = AngelPaySdkGateway().apply { receiptPrinterFactory = { nexgo } }
        // Contexto de verdad: con uno de mentiras, leer el logo del ticket no acaba nunca y se come la memoria.
        val manager = PrinterManager(org.robolectric.RuntimeEnvironment.getApplication(), mockk(relaxed = true), javax.inject.Provider { gateway })
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, pax != null)
        if (pax != null) PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(manager, lazyOf(pax))
        return manager
    }

    private fun PrinterManager.todos() = listOf(
        { printPaymentHistoryReceipt(pago) },
        { printPaymentsSummary(listOf(pago), "Últimos 7 días") },
        // hz:3f3a16d1:D5: los reportes, por el mismo camino.
        { printReport(periodLabel = "Hoy", dateRange = "23 dic", totalOrders = 1, avgOrderValue = "90.00", bloqueDePagos = emptyList()) },
        { printHistoricalPeriod(periodo, venueId = "v1") },
        { printHistoricalReport(listOf(periodo), venueId = "v1") },
    )

    /** hz:f423222d:D2: el ticket del efectivo de Mesas, el resumen provisional de la caja y la prueba de Configuración decían «impreso» sin papel. */
    private fun PrinterManager.todosEnNexgo() = todos() + listOf(
        { printReceipt(receiptUrl = null, amount = "90.00", authCode = "EFECTIVO") },
        { printLocalShiftSummary(mockk { every { paper() } returns "RESUMEN PROVISIONAL" }) },
        { printTest() },
    )

    private fun Result<Unit>.aviso() = exceptionOrNull()?.message

    @Test fun `Nexgo sin papel no manda el ticket y dice la causa`() {
        estado = SdkResult.Printer_PaperLack
        manager().todosEnNexgo().forEach { assertEquals(sinPapel, it().aviso()) }
        verify(exactly = 0) { AngelPaySDK.printTicket(any()) }
    }

    @Test fun `Nexgo si el papel se acaba a media impresion lo dice aunque el SDK haya contestado exito`() {
        every { AngelPaySDK.printTicket(any()) } answers {
            ocupada = 2
            estado = SdkResult.Printer_PaperLack
            Result.success(Unit)
        }
        manager().todosEnNexgo().forEach {
            estado = SdkResult.Success
            assertEquals(sinPapel, it().aviso())
        }
        verify(exactly = 8) { AngelPaySDK.printTicket(any()) }
    }

    @Test fun `Nexgo espera a que la impresora termine antes de decir que salio`() {
        every { AngelPaySDK.printTicket(any()) } answers { ocupada = 3; Result.success(Unit) }
        manager().todosEnNexgo().forEach {
            assertTrue(it().isSuccess)
            assertEquals("contestó antes de que terminara", 0, ocupada)
        }
    }

    @Test fun `Nexgo espera a la impresion anterior antes de mandar la suya`() {
        var ocupadaAlMandar = -1
        every { AngelPaySDK.printTicket(any()) } answers { ocupadaAlMandar = ocupada; Result.success(Unit) }
        ocupada = 2
        assertTrue(manager().printPaymentHistoryReceipt(pago).isSuccess)
        assertEquals(0, ocupadaAlMandar)
    }

    @Test fun `Nexgo conserva la negativa del SDK y dice su causa`() {
        val negativa = AngelPaySdkException(
            CallResult("C219", "ERROR", "CONFIG", "La reimpresión de tickets está deshabilitada para este comercio"),
        )
        every { AngelPaySDK.printTicket(any()) } returns Result.failure<Unit>(negativa)
        manager().todosEnNexgo().forEach {
            assertEquals("No salió el ticket. La reimpresión de tickets está deshabilitada para este comercio.", it().aviso())
        }
        verify(exactly = 0) { nexgo.startPrint(any(), any()) }
    }

    @Test fun `PAX dice la causa y no el codigo`() {
        val pax = mockk<ImpresoraTermica>(relaxed = true)
        for ((codigo, aviso) in listOf(
            2 to sinPapel,
            8 to "No salió el ticket. La impresora está muy caliente: espera un momento.",
            -4 to "No se pudo imprimir. Intenta de nuevo.",
        )) {
            every { pax.start() } returns codigo
            manager(pax).todos().forEach { assertEquals(aviso, it().aviso()) }
        }
        verify(exactly = 0) { AngelPaySDK.printTicket(any()) }
    }
}
