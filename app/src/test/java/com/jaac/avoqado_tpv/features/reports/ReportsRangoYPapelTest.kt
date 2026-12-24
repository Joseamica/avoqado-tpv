package com.jaac.avoqado_tpv.features.reports

import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalGrouping
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod
import com.jaac.avoqado_tpv.features.reports.domain.models.PaginatedHistoricalData
import com.jaac.avoqado_tpv.features.reports.domain.models.PeriodType
import com.jaac.avoqado_tpv.features.reports.domain.models.ReportPeriod
import com.jaac.avoqado_tpv.features.reports.domain.models.SalesSummary
import com.jaac.avoqado_tpv.features.reports.domain.models.StaffSales
import com.jaac.avoqado_tpv.features.reports.presentation.HistoricalPrintMode
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsState
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

/** «Personalizado» enseña el rango elegido (hz:3f3a16d1:D4) y el papel de Reportes sale bien o dice por qué no (D5). */
class ReportsRangoYPapelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val negocio = NegocioDePrueba()

    private fun dia(texto: String) = Instant.parse("${texto}T06:00:00Z")

    private fun ventasEnPantalla(vm: ReportsViewModel) = (vm.state.value as ReportsState.Success).summary.totalSales

    private fun ReportsViewModel.avisoQueSale(): String =
        runBlocking { withTimeout(10_000) { avisoDeImpresion.first { it != null }!! } }

    // ── D4 ──

    @Test
    fun `un segundo rango personalizado ensena sus cifras y no las del primero`() {
        val vm = negocio.viewModel()
        coEvery { negocio.repo.getSalesSummary(any(), match { it.startDate == dia("2026-11-01") }) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("111.00")))
        coEvery { negocio.repo.getSalesSummary(any(), match { it.startDate == dia("2026-12-01") }) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("222.00")))

        vm.loadCustomDateRange(dia("2026-11-01"), dia("2026-11-15"))
        assertEquals(BigDecimal("111.00"), ventasEnPantalla(vm))

        vm.loadCustomDateRange(dia("2026-12-01"), dia("2026-12-15"))

        assertEquals(BigDecimal("222.00"), ventasEnPantalla(vm))
        assertEquals(dia("2026-12-01"), (vm.state.value as ReportsState.Success).period.startDate)
    }

    @Test
    fun `volver a un periodo ya visto sigue saliendo de memoria`() {
        val vm = negocio.viewModel()
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        vm.changePeriod(PeriodType.TODAY)
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        coVerify(exactly = 2) { negocio.repo.getSalesSummary(any(), any()) }
    }

    @Test
    fun `Hoy guardado ayer no se ensena como el de hoy`() {
        val vm = negocio.viewModel()
        // Lo guardado al abrir Reportes, como si hubiera sido ayer.
        @Suppress("UNCHECKED_CAST")
        val guardado = ReportsViewModel::class.java.getDeclaredField("reportsCache").apply { isAccessible = true }
            .get(vm) as MutableMap<PeriodType, ReportsState.Success>
        val hoy = guardado.getValue(PeriodType.TODAY)
        guardado[PeriodType.TODAY] = hoy.copy(period = hoy.period.copy(startDate = hoy.period.startDate.minusSeconds(86_400)))
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("5.00")))

        vm.changePeriod(PeriodType.TODAY)

        assertEquals(BigDecimal("5.00"), ventasEnPantalla(vm))
    }

    // ── Al día (hz:3813e5ba:D2) ──

    private fun llegaUnCobro() = assertTrue(
        negocio.eventos.tryEmit(
            SocketEvent.PaymentCompleted(
                paymentId = "p", amount = 5_00, currency = "MXN", tableId = null, orderId = "o", venueId = "venue", timestamp = "t",
            )
        )
    )

    private fun seCaeLaRed() {
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns Result.Error(ApiException.NetworkError(Exception("sin red")))
    }

    private fun pedidos(): List<ReportPeriod> {
        val pedidos = mutableListOf<ReportPeriod>()
        coVerify { negocio.repo.getSalesSummary(any(), capture(pedidos)) }
        return pedidos
    }

    private fun ultimoPeriodoPedido() = pedidos().last()

    /** Como si Reportes se hubiera quedado abierto desde hace tres días (con uno, ayer termina justo al empezar hoy). */
    private fun ReportsViewModel.abiertoDesdeHaceDias() {
        val campo = ReportsViewModel::class.java.getDeclaredField("currentPeriod").apply { isAccessible = true }
        val hoy = campo.get(this) as ReportPeriod
        campo.set(this, hoy.copy(startDate = hoy.startDate.minusSeconds(259_200), endDate = hoy.endDate.minusSeconds(259_200)))
    }

    private val inicioDeHoy = ReportPeriod.today().startDate

    @Test
    fun `un cobro que llega viendo otro periodo tambien actualiza Hoy`() {
        val vm = negocio.viewModel()
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("1205.00")))

        llegaUnCobro()
        vm.changePeriod(PeriodType.TODAY)

        assertEquals(BigDecimal("1205.00"), ventasEnPantalla(vm))
    }

    @Test
    fun `un cobro que llega viendo un rango ya terminado tambien actualiza Hoy`() {
        val vm = negocio.viewModel()
        vm.loadCustomDateRange(dia("2026-11-01"), dia("2026-11-15"))
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("1205.00")))

        llegaUnCobro()
        vm.changePeriod(PeriodType.TODAY)

        assertEquals(BigDecimal("1205.00"), ventasEnPantalla(vm))
    }

    @Test
    fun `pasada la medianoche actualizar, comparar o recibir un cobro piden el dia nuevo`() {
        val acciones = mapOf<String, (ReportsViewModel) -> Unit>(
            // El cobro va primero: su aviso le llega a toda pantalla abierta, y aquí sólo debe haber una.
            "cobro" to { llegaUnCobro() },
            "actualizar" to { it.refresh() },
            "comparar" to { it.toggleComparison(true) },
        )
        acciones.forEach { (nombre, accion) ->
            val vm = negocio.viewModel()
            vm.abiertoDesdeHaceDias()
            val antes = pedidos().size
            accion(vm)
            assertEquals("$nombre no pidió nada", antes + 1, pedidos().size)
            assertEquals(nombre, inicioDeHoy, ultimoPeriodoPedido().startDate)
        }
    }

    @Test
    fun `actualizar 7 dias pide hasta este momento y conserva la comparacion`() {
        val vm = negocio.viewModel()
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        vm.toggleComparison(true)
        val antesDeActualizar = Instant.now()
        Thread.sleep(5)

        vm.refresh()

        val pedido = ultimoPeriodoPedido()
        assertTrue("${pedido.endDate} es de cuando se eligió", pedido.endDate.isAfter(antesDeActualizar))
        assertTrue(pedido.previousPeriodStart != null)
    }

    @Test
    fun `volver a cargar el Historial pide hasta este momento y cargar mas conserva el rango`() {
        val finales = mutableListOf<Instant>()
        val vm = negocio.viewModel()
        coEvery { negocio.repo.getHistoricalSummaries(any(), any(), any(), capture(finales), any(), any()) } returns
            Result.Success(PaginatedHistoricalData(listOf(periodo(1)), nextCursor = "2", hasMore = true))
        vm.loadHistoricalSummaries()
        val antesDeRecargar = Instant.now()
        Thread.sleep(5)

        vm.loadHistoricalSummaries()
        vm.loadMoreHistoricalSummaries()

        assertTrue("${finales[1]} es de cuando se abrió", finales[1].isAfter(antesDeRecargar))
        assertEquals(finales[1], finales[2])
    }

    @Test
    fun `actualizar un rango personalizado conserva sus fechas`() {
        val vm = negocio.viewModel()
        vm.loadCustomDateRange(dia("2026-11-01"), dia("2026-11-15"))
        vm.refresh()
        assertEquals(dia("2026-11-01") to dia("2026-11-15"), ultimoPeriodoPedido().let { it.startDate to it.endDate })
    }

    // ── Comparación en «Personalizado» (hz:3813e5ba:D1) ──

    @Test
    fun `apagar la comparacion en Personalizado quita los porcentajes y conserva el rango`() {
        val vm = negocio.viewModel()
        val rango = ReportPeriod.custom(dia("2026-11-01"), dia("2026-11-15"))
        coEvery { negocio.repo.getSalesSummary(any(), match { it.startDate == rango.startDate }) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("111.00")))
        fun enPantalla() = vm.state.value as ReportsState.Success

        vm.loadCustomDateRange(rango.startDate, rango.endDate)
        vm.toggleComparison(true)
        assertNotNull(enPantalla().comparison)

        vm.toggleComparison(false)
        assertNull("siguen los porcentajes con la comparación apagada", enPantalla().comparison)
        assertEquals(rango, enPantalla().period)
        assertEquals(BigDecimal("111.00"), ventasEnPantalla(vm))

        vm.toggleComparison(true)
        assertNotNull(enPantalla().comparison)
        assertEquals(rango.startDate to rango.endDate, enPantalla().period.let { it.startDate to it.endDate })
    }

    @Test
    fun `apagar la comparacion en 7 dias deja la cifra que se veia y no la guardada antes`() {
        val vm = negocio.viewModel()
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns
            Result.Success(negocio.deTodos.copy(totalSales = BigDecimal("950.00")))
        vm.toggleComparison(true)
        assertEquals(BigDecimal("950.00"), ventasEnPantalla(vm))
        seCaeLaRed()

        vm.toggleComparison(false)

        assertEquals(BigDecimal("950.00"), ventasEnPantalla(vm))
        assertNull((vm.state.value as ReportsState.Success).comparison)
    }

    @Test
    fun `tras un cobro, apagar la comparacion de un rango ya terminado conserva la cifra aun sin red`() {
        val vm = negocio.viewModel()
        vm.loadCustomDateRange(dia("2026-11-01"), dia("2026-11-15"))
        vm.toggleComparison(true)
        val ventas = ventasEnPantalla(vm)
        llegaUnCobro()
        seCaeLaRed()

        vm.toggleComparison(false)

        assertEquals(ventas, ventasEnPantalla(vm))
        assertNull((vm.state.value as ReportsState.Success).comparison)
    }

    // ── D5 ──

    private fun periodo(n: Int) = HistoricalPeriod(
        periodStart = dia("2026-12-0$n"), periodEnd = dia("2026-12-0$n"), grouping = HistoricalGrouping.DAILY,
        label = "$n Diciembre 2026", subtitle = "Lunes", totalSales = BigDecimal("1234.00"), totalOrders = 12,
        totalProducts = 0, averageOrderValue = BigDecimal("102.83"), salesChange = null, ordersChange = null,
    )

    private fun historialContesta(vararg periodos: HistoricalPeriod) =
        coEvery { negocio.repo.getHistoricalSummaries(any(), any(), any(), any(), any(), any()) } returns
            Result.Success(PaginatedHistoricalData(periodos.toList(), nextCursor = null, hasMore = false))

    private fun historialElegido(vararg periodos: HistoricalPeriod): ReportsViewModel {
        val vm = negocio.viewModel()
        historialContesta(*periodos)
        vm.loadHistoricalSummaries()
        vm.toggleHistoricalPrintMode(true)
        periodos.forEach(vm::togglePeriodSelection)
        vm.showHistoricalPrintDialog()
        return vm
    }

    @Test
    fun `el ticket de un periodo lleva un solo signo de pesos`() {
        historialElegido(periodo(1)).printHistoricalReports(printMode = HistoricalPrintMode.INDIVIDUAL)
        val papel = negocio.papel()
        assertFalse(papel, papel.contains("$$"))
        assertTrue(papel, papel.contains(" $1,234.00\n") && papel.contains(" $102.83\n"))
        assertEquals("-$30.00", periodo(1).copy(totalSales = BigDecimal("-30.00")).formatTotalSales())
    }

    @Test
    fun `ventas por usuario nunca pasa de 32 letras ni parte un numero`() {
        val vm = negocio.viewModel()
        val casos = listOf("600.00" to 4, "99999.99" to 999, "100000.00" to 100, "1234567.89" to 12345, "50.00" to 1000)
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns Result.Success(
            negocio.deTodos.copy(staffSales = casos.mapIndexed { i, (venta, ordenes) ->
                StaffSales("p$i", "Persona $i", BigDecimal(venta), ordenes, BigDecimal.ZERO)
            })
        )
        vm.refresh()
        vm.printReport(includeStaffSales = true)
        negocio.papel()

        val renglones = negocio.renglones.joinToString("").lines()
        assertEquals(emptyList<String>(), renglones.filter { it.length > 32 })
        casos.forEach { (venta, ordenes) ->
            assertTrue("$venta\n$renglones", renglones.any { it.contains("Ventas: ${com.jaac.avoqado_tpv.core.util.CurrencyFormatter.format(venta)}") })
            assertTrue("$ordenes\n$renglones", renglones.any { it.endsWith("Ordenes: $ordenes") })
        }
    }

    @Test
    fun `imprimir mientras el reporte se actualiza lo dice`() {
        val vm = negocio.viewModel()
        val respuesta = CompletableDeferred<Result<SalesSummary>>()
        coEvery { negocio.repo.getSalesSummary(any(), any()) } coAnswers { respuesta.await() }
        vm.refresh()

        vm.printReport()

        assertEquals("El reporte se está actualizando. Intenta imprimir otra vez.", vm.avisoDeImpresion.value)
        assertTrue(negocio.renglones.isEmpty())
        respuesta.complete(Result.Success(negocio.deTodos))
    }

    @Test
    fun `imprimir un reporte que no cargo lo dice`() {
        val vm = negocio.viewModel()
        coEvery { negocio.repo.getSalesSummary(any(), any()) } returns Result.Error(ApiException.NetworkError(Exception("sin red")))
        vm.refresh()

        vm.printReport()

        assertEquals("El reporte no se pudo cargar. Actualízalo para imprimir.", vm.avisoDeImpresion.value)
    }

    @Test
    fun `sin papel el resumen y el historial dicen que revise la impresora`() {
        val sinPapel = "No salió el ticket. Revisa que la impresora tenga papel y que la tapa esté bien cerrada."
        val vm = historialElegido(periodo(1), periodo(2))
        negocio.codigos += listOf(2, 2)

        vm.printReport()
        assertEquals(sinPapel, vm.avisoQueSale())
        vm.avisoDeImpresionMostrado()

        vm.printHistoricalReports(printMode = HistoricalPrintMode.BATCH)
        assertEquals(sinPapel, vm.avisoQueSale())
        // Lo elegido se queda, para volver a intentar sin escogerlo otra vez.
        assertEquals(2, vm.selectedPeriodsForPrint.value.size)
        assertTrue(vm.isHistoricalPrintMode.value)
    }

    @Test
    fun `si se acaba el papel a medio historial, se detiene y solo queda elegido lo que falto`() {
        val vm = historialElegido(periodo(1), periodo(2), periodo(3))
        negocio.codigos += listOf(0, 2)

        vm.printHistoricalReports(printMode = HistoricalPrintMode.INDIVIDUAL)
        vm.avisoQueSale()

        val papel = negocio.renglones.joinToString("")
        assertTrue(papel, papel.contains("2 Diciembre") && !papel.contains("3 Diciembre"))
        assertEquals(setOf(periodo(2), periodo(3)).map { it.claveParaImprimir }.toSet(), vm.selectedPeriodsForPrint.value)
    }

    @Test
    fun `imprimir el historial con la lista caida o cargando lo dice y conserva lo elegido`() {
        val vm = historialElegido(periodo(1))
        coEvery { negocio.repo.getHistoricalSummaries(any(), any(), any(), any(), any(), any()) } returns
            Result.Error(ApiException.NetworkError(Exception("sin red")))
        vm.loadHistoricalSummaries()
        vm.printHistoricalReports()
        assertEquals("El reporte no se pudo cargar. Actualízalo para imprimir.", vm.avisoDeImpresion.value)

        val respuesta = CompletableDeferred<Result<PaginatedHistoricalData>>()
        coEvery { negocio.repo.getHistoricalSummaries(any(), any(), any(), any(), any(), any()) } coAnswers { respuesta.await() }
        vm.loadHistoricalSummaries()
        vm.printHistoricalReports()
        assertEquals("El reporte se está actualizando. Intenta imprimir otra vez.", vm.avisoDeImpresion.value)
        assertEquals(1, vm.selectedPeriodsForPrint.value.size)
        respuesta.cancel()
    }

    @Test
    fun `si un cobro cambia el total de un periodo elegido, sigue elegido y sale con lo nuevo`() {
        val vm = historialElegido(periodo(1), periodo(2))
        historialContesta(periodo(1), periodo(2).copy(totalSales = BigDecimal("9999.00")))
        vm.loadHistoricalSummaries()

        vm.printHistoricalReports()

        val papel = negocio.papel()
        assertTrue(papel, papel.contains("2 períodos") && papel.contains("$9,999.00\n"))
    }

    @Test
    fun `si un periodo elegido ya no esta en la lista, avisa antes de imprimir y deja los que siguen`() {
        val vm = historialElegido(periodo(1), periodo(2))
        historialContesta(periodo(1))
        vm.loadHistoricalSummaries()

        vm.printHistoricalReports()

        assertEquals(
            "La lista cambió y algunos períodos ya no están. Revisa tu selección e imprime otra vez.",
            vm.avisoDeImpresion.value,
        )
        assertTrue(negocio.renglones.isEmpty())
        assertEquals(setOf(periodo(1).claveParaImprimir), vm.selectedPeriodsForPrint.value)
    }

    @Test
    fun `cambiar de dia a semana quita lo elegido y recargar el mismo no`() {
        val vm = historialElegido(periodo(1))
        vm.changeHistoricalGrouping(HistoricalGrouping.DAILY)
        assertEquals(1, vm.selectedPeriodsForPrint.value.size)
        vm.changeHistoricalGrouping(HistoricalGrouping.WEEKLY)
        assertTrue(vm.selectedPeriodsForPrint.value.isEmpty())
    }

    @Test
    fun `el resumen del historial cabe en 32 letras con fechas largas`() {
        fun largo(n: Int) = periodo(n).copy(label = "2$n de septiembre de 2026")
        historialElegido(largo(1), largo(2)).printHistoricalReports(printMode = HistoricalPrintMode.BATCH)
        negocio.papel()
        val renglones = negocio.renglones.joinToString("").lines()
        assertEquals(emptyList<String>(), renglones.filter { it.length > 32 })
    }
}
