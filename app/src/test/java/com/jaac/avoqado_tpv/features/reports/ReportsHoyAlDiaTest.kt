package com.jaac.avoqado_tpv.features.reports

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.presentation.components.ResponsiveScaffold
import com.jaac.avoqado_tpv.features.reports.data.repository.ReportsRepositoryImpl
import com.jaac.avoqado_tpv.features.reports.domain.models.ComparisonMetrics
import com.jaac.avoqado_tpv.features.reports.domain.models.PeriodType
import com.jaac.avoqado_tpv.features.reports.domain.models.ReportPeriod
import com.jaac.avoqado_tpv.features.reports.domain.models.SalesSummary
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsScreen
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsState
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.tables.presentation.ActividadSinRecursos
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import retrofit2.Response
import java.math.BigDecimal
import java.time.Duration
import java.time.ZoneId

/** Como si la cifra que se ve se hubiera leído hace [segundos]. */
private fun ReportsViewModel.leidoHace(segundos: Long) {
    @Suppress("UNCHECKED_CAST")
    val estado = ReportsViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(this) as MutableStateFlow<ReportsState>
    val visto = estado.value as ReportsState.Success
    estado.value = visto.copy(lastUpdated = visto.lastUpdated.minusSeconds(segundos))
}

/** Lo que cambia la venta sin avisar a la terminal (devolución, liga de pago, pedido en línea) se ve sin jalar (hz:3813e5ba:D3). */
class ReportsHoyAlDiaTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val negocio = NegocioDePrueba()
    private lateinit var vm: ReportsViewModel

    /** Aquí y no como propiedad: el ViewModel lee al nacer y la regla ya tiene que haber puesto el Main de pruebas. */
    @Before
    fun abreReportes() {
        vm = negocio.viewModel()
    }

    private fun visto() = vm.state.value as ReportsState.Success

    /** Una devolución de $100 de Ana en otro aparato: el SERVIDOR no avisa. */
    private val conDevolucion = negocio.deTodos.copy(
        totalSales = BigDecimal("1100.00"),
        staffSales = negocio.deTodos.staffSales.map { if (it.staffId == "ana") it.copy(totalSales = BigDecimal("500.00")) else it },
    )

    private fun contesta(resumen: Result<SalesSummary>) = coEvery { negocio.repo.getSalesSummary(any(), any()) } returns resumen

    private fun relee(segundos: Long = 60) {
        vm.leidoHace(segundos)
        runBlocking { vm.ponerAlDia() }
    }

    @Test
    fun `una devolucion se ve sin jalar y no quita el filtro por mesero`() {
        vm.toggleStaffSelection("ana")
        contesta(Result.Success(conDevolucion))

        relee()

        assertEquals(BigDecimal("1100.00"), visto().summary.totalSales)
        assertEquals(setOf("ana"), vm.selectedStaffIds.value)
        assertEquals(BigDecimal("500.00"), vm.filteredSummary.value?.totalSales)
    }

    @Test
    fun `mientras relee se sigue viendo la cifra y no la de cargando`() = runBlocking {
        val respuesta = CompletableDeferred<Result<SalesSummary>>()
        coEvery { negocio.repo.getSalesSummary(any(), any()) } coAnswers { respuesta.await() }
        vm.leidoHace(60)
        val relectura = CoroutineScope(Dispatchers.Unconfined).launch { vm.ponerAlDia() }

        assertEquals(BigDecimal("1200.00"), visto().summary.totalSales)
        respuesta.complete(Result.Success(conDevolucion))
        relectura.join()
        assertEquals(BigDecimal("1100.00"), visto().summary.totalSales)
    }

    @Test
    fun `sin red o con el servidor fallando se queda la cifra que estaba`() {
        contesta(Result.Error(ApiException.NetworkError(Exception("sin red"))))
        relee()
        assertEquals(BigDecimal("1200.00"), visto().summary.totalSales)

        // Un error que nadie esperaba tampoco cierra la app.
        coEvery { negocio.repo.getSalesSummary(any(), any()) } throws IllegalStateException("raro")
        relee()
        assertEquals(BigDecimal("1200.00"), visto().summary.totalSales)

        // El respaldo con cortes de caja es otra cuenta: no sustituye a una cifra buena.
        contesta(Result.Success(conDevolucion.copy(deCortes = true)))
        relee()
        assertEquals(BigDecimal("1200.00"), visto().summary.totalSales)
    }

    @Test
    fun `una lectura a medias no quita los porcentajes ni las formas de pago`() {
        vm.toggleComparison(true)
        val bueno = vm.state.value

        contesta(Result.Success(conDevolucion))
        negocio.compara(null)
        vm.leidoHace(60)
        val conPorcentajes = vm.state.value
        runBlocking { vm.ponerAlDia() }
        assertSame("falló sólo la comparación", conPorcentajes, vm.state.value)

        negocio.compara(negocio.deTodos)
        val formas = (bueno as ReportsState.Success).paymentBreakdown
        coEvery { negocio.repo.getPaymentMethodBreakdown(any(), any()) } returns Result.Success(formas.copy(deCortes = true))
        runBlocking { vm.ponerAlDia() }
        assertSame("fallaron sólo las formas de pago", conPorcentajes, vm.state.value)
    }

    @Test
    fun `al regresar pronto a Hoy no se espera otro minuto entero`() {
        relee(segundos = 15)
        coVerify(exactly = 2) { negocio.repo.getSalesSummary(any(), any()) }
    }

    @Test
    fun `si la persona cambia de periodo a media relectura no le cambia lo que ve`() = runBlocking {
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        vm.changePeriod(PeriodType.TODAY)
        val respuesta = CompletableDeferred<Result<SalesSummary>>()
        coEvery { negocio.repo.getSalesSummary(any(), any()) } coAnswers { respuesta.await() }
        vm.leidoHace(60)
        val relectura = CoroutineScope(Dispatchers.Unconfined).launch { vm.ponerAlDia() }
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        val sieteDias = vm.state.value

        respuesta.complete(Result.Success(conDevolucion))
        relectura.join()

        assertSame(sieteDias, vm.state.value)
    }

    @Test
    fun `salir de la pantalla a media relectura no cambia nada`() = runBlocking {
        coEvery { negocio.repo.getSalesSummary(any(), any()) } coAnswers { CompletableDeferred<Result<SalesSummary>>().await() }
        vm.leidoHace(60)
        val antes = vm.state.value
        CoroutineScope(Dispatchers.Unconfined).launch { vm.ponerAlDia() }.cancelAndJoin()
        assertSame(antes, vm.state.value)
    }

    @Test
    fun `lo releido queda guardado para cuando se vuelve a Hoy`() {
        contesta(Result.Success(conDevolucion))
        relee()
        vm.changePeriod(PeriodType.LAST_7_DAYS)
        vm.changePeriod(PeriodType.TODAY)
        assertEquals(BigDecimal("1100.00"), visto().summary.totalSales)
        coVerify(exactly = 3) { negocio.repo.getSalesSummary(any(), any()) }
    }

    @Test
    fun `una cifra recien leida no se vuelve a pedir`() {
        relee(segundos = 5)
        coVerify(exactly = 1) { negocio.repo.getSalesSummary(any(), any()) }
    }

    @Test
    fun `un rango que ya termino no se vuelve a pedir`() {
        val inicio = visto().period.startDate
        vm.loadCustomDateRange(inicio.minus(Duration.ofDays(20)), inicio.minus(Duration.ofDays(10)))
        relee()
        coVerify(exactly = 2) { negocio.repo.getSalesSummary(any(), any()) }
    }

    @Test
    fun `los porcentajes se recalculan con la cifra nueva`() {
        vm.toggleComparison(true)
        contesta(Result.Success(conDevolucion))
        coEvery { negocio.repo.getComparisonMetrics(any(), any(), conDevolucion) } returns
            Result.Success(ComparisonMetrics.from(conDevolucion, negocio.deTodos.copy(totalSales = BigDecimal("1000.00"), totalOrders = 10)))

        relee()

        assertEquals(0, BigDecimal("10").compareTo(visto().comparison?.salesChange))
        vm.toggleComparison(false)
        assertNull(visto().comparison)
        assertEquals(BigDecimal("1100.00"), visto().summary.totalSales)
    }

    @Test
    fun `pasada la medianoche Hoy es el dia nuevo`() {
        val estado = ReportsViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val flujo = estado.get(vm) as MutableStateFlow<ReportsState>
        val hoy = visto().period
        flujo.value = visto().copy(period = hoy.copy(startDate = hoy.startDate.minusSeconds(86_400), endDate = hoy.endDate.minusSeconds(86_400)))

        relee()

        assertEquals(hoy, visto().period)
    }

    @Test
    fun `si el mesero elegido ya no sale en la venta se quita el filtro`() {
        vm.toggleStaffSelection("ana")
        contesta(Result.Success(conDevolucion.copy(staffSales = conDevolucion.staffSales.filter { it.staffId != "ana" })))
        relee()
        assertNull(vm.filteredSummary.value)
        assertEquals(emptySet<String>(), vm.selectedStaffIds.value)
    }

    @Test
    fun `si queda una sola persona se quita el filtro porque la pantalla ya no lo ensena`() {
        vm.toggleStaffSelection("ana")
        contesta(Result.Success(conDevolucion.copy(staffSales = conDevolucion.staffSales.filter { it.staffId == "ana" })))
        relee()
        assertNull(vm.filteredSummary.value)
        assertEquals(emptySet<String>(), vm.selectedStaffIds.value)
    }
}

/** Lo que el repositorio le dice a la relectura, con el SERVIDOR fallando a medias. */
class ReportsRepositorioAlReleerTest {

    private val api = mockk<ApiService>()
    private val turnos = mockk<ShiftRepository> { coEvery { getShiftHistory(any(), any(), any(), any()) } returns Result.Success(emptyList()) }
    private val repo = ReportsRepositoryImpl(turnos, api, mockk())
    private val hoy = ReportPeriod.today(ZoneId.of("America/Mexico_City"))

    @Test
    fun `si fallan las formas de pago dice que salieron de los cortes`() = runBlocking {
        coEvery { api.getShiftsSummary(any(), any(), any(), any(), any()) } returns Response.error(503, "".toResponseBody())
        assertTrue((repo.getPaymentMethodBreakdown("venue", hoy) as Result.Success).data.deCortes)
    }

    @Test
    fun `los cortes de Hoy se piden de 10 en 10`() = runBlocking {
        repo.getShiftHistory("venue", hoy)
        coVerify(exactly = 1) { turnos.getShiftHistory("venue", 200, hoy.startDate, 10) }
    }

    @Test
    fun `una lectura cancelada no se vuelve un error`() = runBlocking {
        coEvery { api.getShiftsSummary(any(), any(), any(), any(), any()) } throws CancellationException("salió de Hoy")
        assertTrue(runCatching { repo.getSalesSummary("venue", hoy) }.exceptionOrNull() is CancellationException)
    }
}

/** El minutero vive en la pantalla: sólo corre con el Resumen a la vista. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h2400dp-xhdpi")
class ReportsMinuteroTest {

    private val negocio = NegocioDePrueba()
    private val pantalla = Robolectric.buildActivity(ActividadSinRecursos::class.java).setup()

    @After
    fun cierra() {
        pantalla.pause().stop().destroy()
        pasa(1) // Un cuadro sin pintar deja a Compose esperándolo, y la siguiente prueba ya no pinta.
    }

    private fun abre(vm: ReportsViewModel) {
        pantalla.get().setContent { MaterialTheme { ResponsiveScaffold { ReportsScreen(viewModel = vm) } } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pasa(segundos: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(segundos))

    /** Cuántas veces se pidió el resumen desde que se abrió la pantalla. */
    private var pedidos = 0

    private fun cuentaPedidos() = coEvery { negocio.repo.getSalesSummary(any(), any()) } coAnswers {
        pedidos++
        Result.Success(negocio.deTodos)
    }

    @Test
    fun hoy_se_relee_cada_minuto_y_se_detiene_al_salir() {
        val vm = negocio.viewModel()
        cuentaPedidos()
        abre(vm)
        assertEquals("acabada de leer", 0, pedidos)

        vm.leidoHace(60)
        pasa(61)
        assertEquals("al minuto", 1, pedidos)

        pantalla.pause()
        vm.leidoHace(600)
        pasa(300)
        assertEquals("fuera de la pantalla", 1, pedidos)

        pantalla.resume()
        pasa(1)
        assertEquals("al regresar", 2, pedidos)
    }

    @Test
    fun con_opciones_de_impresion_abierta_espera_a_que_se_cierre() {
        val vm = negocio.viewModel()
        cuentaPedidos()
        abre(vm)
        toca("Imprimir reporte")
        val ventana = ShadowDialog.getLatestDialog() as ComponentDialog
        vm.leidoHace(60)
        pasa(130)
        assertEquals("abierta", 0, pedidos)

        ventana.onBackPressedDispatcher.onBackPressed()
        pasa(1)
        assertEquals("al cerrarla", 1, pedidos)
    }

    /** Toca el botón que tiene esa descripción. */
    private fun toca(descripcion: String) {
        fun compose(view: View): View? = when (view) {
            is ViewRootForTest -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { compose(view.getChildAt(it)) }
            else -> null
        }
        fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
        val raiz = (compose(pantalla.get().window.decorView) as RootForTest).semanticsOwner.rootSemanticsNode
        aplanar(raiz).first { descripcion in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .config[SemanticsActions.OnClick].action!!()
        pasa(1)
    }

    @Test
    fun noventa_dias_se_pone_al_dia_al_abrirlo_y_no_cada_minuto() {
        val vm = negocio.viewModel()
        vm.changePeriod(PeriodType.LAST_90_DAYS)
        vm.leidoHace(600)
        cuentaPedidos()
        abre(vm)
        assertEquals("al abrirlo", 1, pedidos)
        vm.leidoHace(600)
        pasa(300)
        assertEquals("cinco minutos después", 1, pedidos)
        assertTrue(vm.state.value is ReportsState.Success)
    }
}
