package com.jaac.avoqado_tpv.features.reports

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveScaffold
import com.jaac.avoqado_tpv.core.printer.ImpresoraPax
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.reports.domain.models.ComparisonMetrics
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalGrouping
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod
import com.jaac.avoqado_tpv.features.reports.domain.models.PaymentMethodBreakdown
import com.jaac.avoqado_tpv.features.reports.domain.models.PeriodType
import com.jaac.avoqado_tpv.features.reports.domain.models.SalesSummary
import com.jaac.avoqado_tpv.features.reports.domain.models.StaffSales
import com.jaac.avoqado_tpv.features.reports.domain.models.TenderBreakdownResult
import com.jaac.avoqado_tpv.features.reports.domain.models.TenderRow
import com.jaac.avoqado_tpv.features.reports.domain.models.WaiterTip
import com.jaac.avoqado_tpv.features.reports.domain.repository.ReportsRepository
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsScreen
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsState
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel
import com.jaac.avoqado_tpv.features.reports.presentation.components.HistoricalPeriodCard
import com.pax.dal.IPrinter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun d(valor: String) = BigDecimal(valor)

/** Un negocio de mentiras con la impresora de verdad (sólo se sustituye el aparato). */
internal class NegocioDePrueba {
    /** Lo que contesta la impresora en cada papel; al acabarse la lista, 0 (salió). 2 = sin papel. */
    val codigos = java.util.concurrent.ConcurrentLinkedQueue<Int>()
    val renglones = mutableListOf<String>()
    val salioElPapel = CountDownLatch(1)
    private lateinit var vm: ReportsViewModel
    private lateinit var alNacer: Set<Job>
    val repo = mockk<ReportsRepository>()
    val eventos = MutableSharedFlow<SocketEvent>(extraBufferCapacity = 1)

    /** Todo el negocio: $1,200 en 12 órdenes, $200 sin persona. Ana: $600 en 4, $60 de propina. Beto: $400 en 6. */
    val deTodos = SalesSummary(
        totalSales = d("1200.00"), totalOrders = 12, totalProductsSold = 0, totalTips = d("90.00"), totalShifts = 0,
        averageOrderValue = d("100.00"), averageProductsPerOrder = BigDecimal.ZERO, averageTipPercentage = d("7.50"),
        ratingsCount = 77,
        waiterTips = listOf(WaiterTip("ana", "Ana Ruiz", d("60.00"), 3), WaiterTip("beto", "Beto Paz", d("30.00"), 2)),
        staffSales = listOf(
            StaffSales("ana", "Ana Ruiz", d("600.00"), 4, d("60.00")),
            StaffSales("beto", "Beto Paz", d("400.00"), 6, d("30.00")),
        ),
        // Leído hoy a mediodía.
        leidoA = LocalDate.now(VenueTimeZone.MEXICO).atTime(12, 0).atZone(VenueTimeZone.MEXICO).toInstant(),
    )

    fun viewModel(): ReportsViewModel {
        val cero = BigDecimal.ZERO
        coEvery { repo.getSalesSummary(any(), any()) } returns Result.Success(deTodos)
        coEvery { repo.getPaymentMethodBreakdown(any(), any()) } returns Result.Success(
            PaymentMethodBreakdown(d("1200.00"), cero, cero, cero, cero, cero, d("1200.00"), d("100"), cero, cero, cero, cero, cero)
        )
        coEvery { repo.getShiftHistory(any(), any()) } returns Result.Success(
            // El corte lleva el nombre de quien abrió la caja y lo de TODA la caja.
            listOf(mockk(relaxed = true) {
                every { id } returns "corte"
                every { staffName } returns "Ana Ruiz"
                every { totalSales } returns d("1200.00")
                every { totalOrders } returns 12
            })
        )
        coEvery { repo.getComparisonMetrics(any(), any(), any()) } returns Result.Success(
            ComparisonMetrics.from(deTodos, deTodos.copy(totalSales = d("500.00"), totalOrders = 10))
        )
        coEvery { repo.getTenderBreakdown(any(), any()) } returns
            TenderBreakdownResult.Available(listOf(TenderRow("CASH", d("1290.00"), d("90.00"))))

        val device = mockk<IPrinter>(relaxed = true)
        every { device.printStr(capture(renglones), any()) } answers { }
        every { device.start() } answers { salioElPapel.countDown(); codigos.poll() ?: 0 }
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getVenueId() } returns "venue"
        every { storage.getVenueName() } returns "Negocio de prueba"
        val impresora = PrinterManager(mockk(relaxed = true), storage, mockk(relaxed = true))
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
            .set(impresora, lazyOf(ImpresoraPax(device)))
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(impresora, true)

        val sockets = mockk<SocketManager>(relaxed = true)
        every { sockets.events } returns eventos
        vm = ReportsViewModel(repo, storage, sockets, impresora)
        alNacer = vm.trabajos().toSet() // Los que oyen avisos no terminan nunca.
        return vm
    }

    /** Contra qué se compara; `null` = el período anterior no contestó. */
    fun compara(anterior: SalesSummary?) {
        coEvery { repo.getComparisonMetrics(any(), any(), any()) } returns
            (anterior?.let { Result.Success(ComparisonMetrics.from(deTodos, it)) } ?: Result.Error(ApiException.Unknown(Exception("503"))))
    }

    private fun ReportsViewModel.trabajos() = viewModelScope.coroutineContext.job.children

    /** Espera también a que la impresión termine: si su hilo regresa a Main mientras la regla lo cambia, la prueba truena al azar (hz:ae12f620:D1). */
    fun papel(): String {
        assertTrue("no salió el papel", salioElPapel.await(10, TimeUnit.SECONDS))
        runBlocking { withTimeout(10_000) { vm.trabajos().filter { it !in alNacer }.toList().joinAll() } }
        return renglones.joinToString("").replace(Regex(" +"), " ")
    }
}

/** Con un mesero elegido, ninguna cifra de todo el negocio puede verse ni imprimirse como si fuera suya. */
class ReportsFiltroPorMeseroTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val negocio = NegocioDePrueba()
    private fun viewModel() = negocio.viewModel()

    private fun ReportsViewModel.imprimirTodo(): String {
        printReport(includeWaiterTips = true, includeRatings = true, includeStaffSales = true)
        return negocio.papel()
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
    fun `el filtro se quita con lo que llega de la red - periodo nuevo y cobro de otro aparato`() {
        val vm = viewModel()
        vm.toggleStaffSelection("ana")
        vm.changePeriod(PeriodType.LAST_30_DAYS)
        assertNull(vm.filteredSummary.value)

        vm.toggleStaffSelection("ana")
        assertTrue(negocio.eventos.tryEmit(mockk<SocketEvent.PaymentCompleted>(relaxed = true)))

        coVerify(exactly = 3) { negocio.repo.getSalesSummary(any(), any()) }
        assertNull(vm.filteredSummary.value)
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
        listOf("Beto", "1,200", "1200", "COMPARACION", "Efectivo", "RESEÑAS", "TOTAL COBRADO").forEach {
            assertFalse("salió «$it»:\n$papel", papel.contains(it))
        }
        coVerify(exactly = 0) { negocio.repo.getTenderBreakdown(any(), any()) }
    }

    @Test
    fun `el papel dice de quien es aunque no se pida ninguna seccion extra`() {
        val vm = viewModel()
        vm.toggleStaffSelection("ana")
        vm.printReport()
        val papel = negocio.papel()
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
    fun `cambiar el filtro mientras se consulta el desglose no mezcla el papel`() {
        val vm = viewModel()
        val desglose = CompletableDeferred<TenderBreakdownResult>()
        coEvery { negocio.repo.getTenderBreakdown(any(), any()) } coAnswers { desglose.await() }
        vm.printReport(includeWaiterTips = true, includeStaffSales = true)

        vm.toggleStaffSelection("ana")
        desglose.complete(TenderBreakdownResult.Available(listOf(TenderRow("CASH", d("1290.00"), d("90.00")))))

        val papel = negocio.papel()
        assertFalse(papel, papel.contains("Filtrado"))
        assertTrue(papel, papel.contains("Total Ordenes: 12\n") && papel.contains("Beto Paz"))
    }

    @Test
    fun `sin filtro el papel sigue trayendo lo de todos`() {
        val vm = viewModel()
        vm.toggleComparison(true)

        val papel = vm.imprimirTodo()

        assertFalse(papel, papel.contains("Filtrado"))
        listOf(
            "Total Ordenes: 12\n", "Ticket Promedio: $100.00\n", "DESGLOSE POR FORMA DE PAGO", "Efectivo", "TOTAL VENTA $1,200.00\n",
            "TOTAL COBRADO $1,290.00\n", "COMPARACION", "Ana Ruiz", "Beto Paz", "Total reseñas: 77",
        ).forEach { assertTrue("faltó «$it»:\n$papel", papel.contains(it)) }
        assertTrue(papel, papel.contains("Ventas: +140.0% ↑\nOrdenes: +20.0% ↑\n"))
    }

    @Test
    fun `sin porcentajes el papel dice por que en vez de inventarlos`() {
        val vm = viewModel()
        negocio.compara(anterior = null)
        vm.toggleComparison(true)
        assertTrue(vm.imprimirTodo().comparaSolo("No se pudo comparar.\n"))
    }

    @Test
    fun `contra un periodo en cero el papel no pone porcentajes`() {
        val vm = viewModel()
        negocio.compara(anterior = SalesSummary.empty())
        vm.toggleComparison(true)
        assertTrue(vm.imprimirTodo().comparaSolo("Ventas: antes $0 o menos\nOrdenes: antes ninguna\n"))
    }

    @Test
    fun `el papel de un rango que llega a hoy dice contra que fechas y hasta que hora, sin pasar de 32 letras`() {
        val vm = viewModel()
        vm.toggleComparison(true)
        val hoy = LocalDate.now(VenueTimeZone.MEXICO)
        fun fecha(haceDias: Long) = DateTimeFormatter.ofPattern("dd MMM", Locale("es", "ES")).format(hoy.minusDays(haceDias))
        vm.loadCustomDateRange(
            hoy.minusDays(2).atStartOfDay(VenueTimeZone.MEXICO).toInstant(), hoy.atTime(23, 59, 59).atZone(VenueTimeZone.MEXICO).toInstant()
        )

        val papel = vm.imprimirTodo()

        assertTrue(papel, papel.contains("COMPARACION\nvs. ${fecha(5)} - ${fecha(3)}\nhasta las 12:00 p. m.\n\nVentas: +140.0% ↑\n"))
        val comparacion = negocio.renglones.joinToString("").substringAfter("COMPARACION\n").substringBefore("---").lines()
        assertTrue("$comparacion", comparacion.all { it.length <= 32 })
    }

    @Test
    fun `con comparacion la venta del papel es la que se leyo en pantalla y no la de despues`() {
        val vm = viewModel()
        vm.toggleComparison(true)
        vm.imprimirTodo()
        coVerify(exactly = 1) { negocio.repo.getTenderBreakdown(any(), match { it.endDate == negocio.deTodos.leidoA }) }
    }

    /** Lo que sigue a «COMPARACION» es contra qué y sólo [renglones], sin ningún %. */
    private fun String.comparaSolo(renglones: String): Boolean =
        substringAfter("COMPARACION\n").substringBefore("---").trim() == "vs. ayer hasta las 12:00 p. m.\n\n$renglones".trim()
}

/**
 * Lo mismo, en la pantalla de verdad (sin aparato). Cada caso se pinta desde cero: en la JVM Compose no siempre repinta.
 * Lo que necesita aparato: la ventana de imprimir (su texto vive en recursos) y la letra que se achica en «Ventas».
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h2400dp-xhdpi")
class ReportsPantallaConFiltroTest {

    private fun textos(vm: ReportsViewModel): List<String> = textos { ReportsScreen(viewModel = vm) }

    private fun textos(pantalla: @Composable () -> Unit): List<String> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        // Sin AvoqadoTheme: su letra es un recurso y las pruebas de JVM no los traen.
        activity.setContent { MaterialTheme { ResponsiveScaffold { pantalla() } } }
        shadowOf(Looper.getMainLooper()).idle()
        fun compose(view: View): View? = when (view) {
            is ViewRootForTest -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { compose(view.getChildAt(it)) }
            else -> null
        }
        fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
        return aplanar((compose(activity.window.decorView) as RootForTest).semanticsOwner.rootSemanticsNode)
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    }

    /** Los % de la comparación llevan signo; el reparto de «Formas de pago» no. */
    private fun cambios(textos: List<String>) = textos.filter { it.matches(Regex("[+-].*%")) }

    private val deTodoElNegocio = listOf("Formas de pago", "CORTES DE CAJA", "Ventas: $1,200.00", "$1,200.00", "+140.00%", "+20.00%")

    @Test
    fun con_un_mesero_se_esconde_lo_que_es_de_todos() {
        val vm = NegocioDePrueba().viewModel()
        vm.toggleComparison(true)
        vm.toggleStaffSelection("ana")

        val textos = textos(vm)

        assertTrue("$textos", textos.containsAll(listOf("$600.00", "4", "$150.00", "1")))
        assertTrue("$textos", textos.any { it.endsWith("Quita el filtro para verlos.") })
        assertFalse("$textos", textos.any { it in deTodoElNegocio || it.contains("%") || it.startsWith("vs. ") })
    }

    @Test
    fun sin_filtro_se_ve_todo_lo_del_negocio() {
        val vm = NegocioDePrueba().viewModel()
        vm.toggleComparison(true)

        val textos = textos(vm)

        assertTrue("$textos", textos.containsAll(deTodoElNegocio))
        assertEquals("cada % va en su tarjeta", listOf("+140.00%", "+20.00%", "+0.00%"), cambios(textos))
        assertTrue("$textos", "vs. ayer hasta las 12:00 p. m." in textos)
        assertFalse("$textos", textos.any { it.contains("Quita el filtro") || it.contains("compar") && it != "Comparar con período anterior" })
    }

    @Test
    fun sin_porcentajes_la_pantalla_dice_por_que() {
        listOf(
            null to "No se pudo comparar. Actualiza el reporte para intentarlo otra vez.",
            SalesSummary.empty() to "El período anterior quedó en $0 o menos hasta esa hora: no hay con qué comparar.",
            SalesSummary.empty().copy(totalSales = d("-1400.00"), totalOrders = 0) to "El período anterior quedó en $0 o menos hasta esa hora: no hay con qué comparar.",
        ).forEach { (anterior, aviso) ->
            val negocio = NegocioDePrueba()
            val vm = negocio.viewModel()
            negocio.compara(anterior)
            vm.toggleComparison(true)

            val textos = textos(vm)

            assertTrue("$textos", textos.containsAll(listOf("vs. ayer hasta las 12:00 p. m.", aviso, "$1,200.00")))
            assertEquals(emptyList<String>(), cambios(textos))
        }
    }

    @Test
    fun con_ventas_y_sin_ordenes_antes_se_dice_cual_falta() {
        val negocio = NegocioDePrueba()
        val vm = negocio.viewModel()
        negocio.compara(negocio.deTodos.copy(totalSales = d("500.00"), totalOrders = 0, averageOrderValue = BigDecimal.ZERO))
        vm.toggleComparison(true)

        val textos = textos(vm)

        assertTrue("$textos", "El período anterior no tuvo órdenes que comparar hasta esa hora." in textos)
        assertEquals(listOf("+140.00%"), cambios(textos))
    }

    @Test
    fun en_historial_lo_que_va_a_la_mitad_dice_en_curso() {
        val terminado = HistoricalPeriod(
            periodStart = Instant.EPOCH, periodEnd = Instant.EPOCH, grouping = HistoricalGrouping.DAILY, label = "Un día", subtitle = "",
            totalSales = d("100.00"), totalOrders = 1, totalProducts = 0, averageOrderValue = d("100.00"), salesChange = d("5"), ordersChange = d("5"),
        )
        val enCurso = textos { HistoricalPeriodCard(period = terminado.copy(enCurso = true, salesChange = null, ordersChange = null), onClick = {}) }
        assertTrue("$enCurso", "En curso" in enCurso && enCurso.none { it.contains("%") })
        val completo = textos { HistoricalPeriodCard(period = terminado, onClick = {}) }
        assertTrue("$completo", "En curso" !in completo && completo.any { it.contains("%") })
    }
}
