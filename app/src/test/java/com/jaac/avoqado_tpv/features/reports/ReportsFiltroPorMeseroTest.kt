package com.jaac.avoqado_tpv.features.reports

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.printer.ImpresoraPax
import androidx.compose.material3.MaterialTheme
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveScaffold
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
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsScreen
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsState
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel
import com.jaac.avoqado_tpv.features.reports.presentation.components.MetricCard
import com.pax.dal.IPrinter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.math.BigDecimal
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun d(valor: String) = BigDecimal(valor)

/** Un negocio de mentiras con la impresora de verdad (sólo se sustituye el aparato). */
private class NegocioDePrueba {
    val renglones = mutableListOf<String>()
    val salioElPapel = CountDownLatch(1)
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
    )

    fun viewModel(): ReportsViewModel {
        val cero = BigDecimal.ZERO
        coEvery { repo.getSalesSummary(any(), any()) } returns Result.Success(deTodos)
        coEvery { repo.getPaymentMethodBreakdown(any(), any()) } returns Result.Success(
            PaymentMethodBreakdown(d("1200.00"), cero, cero, cero, cero, cero, d("1200.00"), d("100"), cero, cero, cero, cero, cero)
        )
        coEvery { repo.getShiftHistory(any(), any()) } returns Result.Success(emptyList())
        coEvery { repo.getComparisonMetrics(any(), any()) } returns Result.Success(
            ComparisonMetrics.from(deTodos, deTodos.copy(totalSales = d("500.00"), totalOrders = 5))
        )
        coEvery { repo.getTenderBreakdown(any(), any()) } returns
            TenderBreakdownResult.Available(listOf(TenderRow("CASH", d("1290.00"), d("90.00"))))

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
        every { sockets.events } returns eventos
        return ReportsViewModel(repo, storage, sockets, impresora)
    }

    fun papel(): String {
        assertTrue("no salió el papel", salioElPapel.await(10, TimeUnit.SECONDS))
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
    }
}

/** Lo mismo, en la pantalla de verdad (sin aparato). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h2400dp-xhdpi")
class ReportsPantallaConFiltroTest {

    private val negocio = NegocioDePrueba()

    private fun abrir(contenido: @Composable () -> Unit): Activity {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MaterialTheme { ResponsiveScaffold { contenido() } } } // sin AvoqadoTheme: las pruebas de JVM no traen los recursos (su letra)
        esperar()
        return activity
    }

    private fun esperar() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

    private fun Activity.nodos(): List<SemanticsNode> {
        fun compose(view: View): View? = when (view) {
            is ViewRootForTest -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { compose(view.getChildAt(it)) }
            else -> null
        }
        fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
        return aplanar((compose(window.decorView) as RootForTest).semanticsOwner.rootSemanticsNode)
    }

    private fun Activity.textos() = nodos().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    @Test
    fun con_un_mesero_se_esconde_lo_que_es_de_todos_y_sin_filtro_vuelve() {
        val vm = negocio.viewModel()
        vm.toggleComparison(true)
        val pantalla = abrir { ReportsScreen(viewModel = vm) }
        val sinFiltro = pantalla.textos()
        assertTrue("$sinFiltro", sinFiltro.containsAll(listOf("$1,200.00", "Formas de pago", "CORTES DE CAJA")))
        assertTrue("$sinFiltro", sinFiltro.any { it.endsWith("%") && it.startsWith("+") })

        vm.toggleStaffSelection("ana")
        esperar()

        val conFiltro = pantalla.textos()
        assertTrue("$conFiltro", conFiltro.containsAll(listOf("$600.00", "4", "$150.00")))
        assertTrue("$conFiltro", conFiltro.any { it.endsWith("Quita el filtro para verlos.") })
        assertFalse("$conFiltro", conFiltro.any { it.contains("%") || it == "Formas de pago" || it == "CORTES DE CAJA" || it.contains("1,200") })

        vm.clearStaffFilter()
        esperar()
        assertEquals(sinFiltro, pantalla.textos())
    }

    @Test
    fun si_un_cobro_quita_el_filtro_con_la_ventana_de_imprimir_abierta_la_ventana_se_cierra() {
        val vm = negocio.viewModel()
        val pantalla = abrir { ReportsScreen(viewModel = vm) }
        vm.toggleStaffSelection("ana")
        esperar()
        pantalla.nodos().first { n ->
            n.config.getOrNull(SemanticsActions.OnClick) != null &&
                (listOf(n) + n.children).any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Imprimir reporte") == true }
        }.config[SemanticsActions.OnClick].action!!.invoke()
        esperar()
        val ventana = ShadowDialog.getLatestDialog()
        assertTrue("la ventana no se abrió", ventana.isShowing)

        assertTrue(negocio.eventos.tryEmit(mockk<SocketEvent.PaymentCompleted>(relaxed = true)))
        esperar()

        assertNull(vm.filteredSummary.value)
        assertFalse("la ventana siguió abierta, ya sin filtro", ventana.isShowing)
    }

    @Test
    fun un_importe_grande_se_lee_completo_en_media_pantalla() {
        val pantalla = abrir { MetricCard(value = "$1,234,567.89", label = "Ventas", modifier = Modifier.width(160.dp)) }
        val medidas = mutableListOf<TextLayoutResult>()
        pantalla.nodos().first { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "$1,234,567.89" } == true }
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(medidas)
        val letra = medidas.single()
        assertFalse("se cortó", letra.didOverflowWidth)
        assertTrue("no hizo falta achicarla: la prueba no mide nada", letra.layoutInput.style.fontSize < 24.sp)
    }
}
