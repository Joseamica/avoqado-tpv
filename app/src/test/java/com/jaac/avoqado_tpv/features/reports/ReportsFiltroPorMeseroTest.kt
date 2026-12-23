package com.jaac.avoqado_tpv.features.reports

import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.printer.ImpresoraPax
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.reports.domain.models.ComparisonMetrics
import com.jaac.avoqado_tpv.features.reports.domain.models.PaymentMethodBreakdown
import com.jaac.avoqado_tpv.features.reports.domain.models.PeriodType
import com.jaac.avoqado_tpv.features.reports.domain.models.SalesSummary
import com.jaac.avoqado_tpv.features.reports.domain.models.StaffSales
import com.jaac.avoqado_tpv.features.reports.domain.models.TenderBreakdownResult
import com.jaac.avoqado_tpv.features.reports.domain.models.TenderRow
import com.jaac.avoqado_tpv.features.reports.domain.models.WaiterTip
import com.jaac.avoqado_tpv.features.reports.domain.repository.ReportsRepository
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsState
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel
import com.pax.dal.IPrinter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Con un mesero elegido, ninguna cifra de todo el negocio puede verse ni imprimirse como si fuera suya. */
class ReportsFiltroPorMeseroTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val renglones = mutableListOf<String>()
    private val salioElPapel = CountDownLatch(1)
    private val repo = mockk<ReportsRepository>()

    private fun d(valor: String) = BigDecimal(valor)

    /** Todo el negocio: $1,000 en 10 órdenes. Ana: $600 en 4, $60 de propina. Beto: $400 en 6. */
    private val deTodos = SalesSummary(
        totalSales = d("1000.00"), totalOrders = 10, totalProductsSold = 0, totalTips = d("90.00"), totalShifts = 0,
        averageOrderValue = d("100.00"), averageProductsPerOrder = BigDecimal.ZERO, averageTipPercentage = d("9.00"),
        ratingsCount = 77,
        waiterTips = listOf(WaiterTip("ana", "Ana Ruiz", d("60.00"), 3), WaiterTip("beto", "Beto Paz", d("30.00"), 2)),
        staffSales = listOf(
            StaffSales("ana", "Ana Ruiz", d("600.00"), 4, d("60.00")),
            StaffSales("beto", "Beto Paz", d("400.00"), 6, d("30.00")),
        ),
    )

    private fun viewModel(): ReportsViewModel {
        val cero = BigDecimal.ZERO
        coEvery { repo.getSalesSummary(any(), any()) } returns Result.Success(deTodos)
        coEvery { repo.getPaymentMethodBreakdown(any(), any()) } returns Result.Success(
            PaymentMethodBreakdown(d("1000.00"), cero, cero, cero, cero, cero, d("1000.00"), d("100"), cero, cero, cero, cero, cero)
        )
        coEvery { repo.getShiftHistory(any(), any()) } returns Result.Success(emptyList())
        coEvery { repo.getComparisonMetrics(any(), any()) } returns Result.Success(
            ComparisonMetrics.from(deTodos, deTodos.copy(totalSales = d("500.00"), totalOrders = 5))
        )
        coEvery { repo.getTenderBreakdown(any(), any()) } returns
            TenderBreakdownResult.Available(listOf(TenderRow("CASH", d("1090.00"), d("90.00"))))

        val device = mockk<IPrinter>(relaxed = true)
        every { device.printStr(capture(renglones), any()) } answers { }
        every { device.start() } answers { salioElPapel.countDown(); 0 }
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getVenueId() } returns "venue"
        every { storage.getVenueName() } returns "Negocio de prueba"
        val impresora = PrinterManager(mockk(relaxed = true), storage, mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(impresora, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(impresora, true)

        val sockets = mockk<SocketManager>(relaxed = true)
        every { sockets.events } returns MutableSharedFlow()
        return ReportsViewModel(repo, storage, sockets, impresora)
    }

    private fun ReportsViewModel.imprimirTodo(): String {
        printReport(includeWaiterTips = true, includeRatings = true, includeStaffSales = true)
        assertTrue("no salió el papel", salioElPapel.await(10, TimeUnit.SECONDS))
        return renglones.joinToString("").replace(Regex(" +"), " ")
    }

    @Test
    fun `el filtro se quita al volver a un periodo que ya estaba en memoria`() {
        val vm = viewModel()
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        vm.toggleStaffSelection("ana")
        assertEquals(d("600.00"), vm.filteredSummary.value?.totalSales)

        vm.changePeriod(PeriodType.TODAY)

        assertEquals(PeriodType.TODAY, (vm.state.value as ReportsState.Success).period.type)
        assertNull("«Hoy» enseñaba las ventas de Ana de los 7 días", vm.filteredSummary.value)
        assertEquals(emptySet<String>(), vm.selectedStaffIds.value)
    }

    @Test
    fun `el filtro se quita al apagar la comparacion`() {
        val vm = viewModel()
        vm.toggleComparison(true)
        vm.toggleStaffSelection("ana")

        vm.toggleComparison(false)

        assertNull(vm.filteredSummary.value)
        assertEquals(emptySet<String>(), vm.selectedStaffIds.value)
    }

    @Test
    fun `el papel con filtro solo trae lo del mesero y dice de quien es`() {
        val vm = viewModel()
        vm.toggleComparison(true)
        vm.toggleStaffSelection("ana")

        val papel = vm.imprimirTodo()

        assertTrue(papel, papel.contains("Filtrado por:\n Ana Ruiz\n"))
        assertTrue(papel, papel.contains("Total Ordenes: 4\n"))
        assertTrue(papel, papel.contains("Ticket Promedio: $150.00\n"))
        assertTrue(papel, papel.contains("TOTAL VENTA $600.00\n"))
        assertTrue(papel, papel.contains("TOTAL PROPINA $60.00\n"))
        assertTrue(papel, papel.contains("Propina prom.: 10.0%"))
        // Nada de los demás ni de todo el negocio.
        listOf("Beto", "1,000", "1000", "COMPARACION", "Efectivo", "RESEÑAS", "TOTAL COBRADO").forEach {
            assertFalse("salió «$it»:\n$papel", papel.contains(it))
        }
        coVerify(exactly = 0) { repo.getTenderBreakdown(any(), any()) }
    }

    @Test
    fun `el papel dice de quien es aunque no se pida ninguna seccion extra`() {
        val vm = viewModel()
        vm.toggleStaffSelection("ana")
        vm.printReport()
        assertTrue(salioElPapel.await(10, TimeUnit.SECONDS))
        val papel = renglones.joinToString("")
        assertTrue(papel, papel.contains("Filtrado por:") && papel.contains("Ana Ruiz"))
    }

    @Test
    fun `el papel con dos meseros suma a los dos y nombra a los dos`() {
        val vm = viewModel()
        vm.toggleStaffSelection("ana")
        vm.toggleStaffSelection("beto")
        val papel = vm.imprimirTodo()
        assertTrue(papel, papel.contains("Filtrado por:\n Ana Ruiz\n Beto Paz\n"))
        assertTrue(papel, papel.contains("TOTAL VENTA $1,000.00\n"))
    }

    @Test
    fun `sin filtro el papel sigue trayendo lo de todos`() {
        val vm = viewModel()
        vm.toggleComparison(true)

        val papel = vm.imprimirTodo()

        assertFalse(papel, papel.contains("Filtrado"))
        listOf(
            "Total Ordenes: 10\n", "Ticket Promedio: $100.00\n", "DESGLOSE POR FORMA DE PAGO", "Efectivo", "TOTAL VENTA $1,000.00\n",
            "TOTAL COBRADO $1,090.00\n", "COMPARACION", "Ana Ruiz", "Beto Paz", "Total reseñas: 77",
        ).forEach { assertTrue("faltó «$it»:\n$papel", papel.contains(it)) }
    }
}
