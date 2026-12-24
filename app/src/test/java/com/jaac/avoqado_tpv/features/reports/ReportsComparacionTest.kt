package com.jaac.avoqado_tpv.features.reports

import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.reports.data.dto.ShiftsSummaryData
import com.jaac.avoqado_tpv.features.reports.data.dto.ShiftsSummaryResponse
import com.jaac.avoqado_tpv.features.reports.data.dto.SummaryDto
import com.jaac.avoqado_tpv.features.reports.data.repository.ReportsRepositoryImpl
import com.jaac.avoqado_tpv.features.reports.domain.models.PeriodType
import com.jaac.avoqado_tpv.features.reports.domain.models.ReportPeriod
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsState
import com.jaac.avoqado_tpv.features.reports.presentation.ReportsViewModel
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Los % de «Comparar con período anterior» salen de los cobros que enseñan las tarjetas (hz:3f3a16d1:D6). Corre la pantalla (ViewModel)
 * con el repositorio de verdad; de mentiras son el SERVIDOR, que suma los [cobros] de las fechas que le piden, y los [cortes] de caja.
 */
class ReportsComparacionTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val cobros = mutableListOf<Pair<Instant, Double>>()
    private val cortes = mutableListOf<Pair<Instant, String>>()

    /** Qué contesta el SERVIDOR a cada petición en vez de la suma; `null` = la suma. */
    private var enVezDeSumar: (desde: Instant) -> Response<ShiftsSummaryResponse>? = { null }

    private val storage = mockk<SecureStorage>(relaxed = true) { every { getVenueId() } returns "venue" }

    private val vm by lazy {
        val api = mockk<ApiService>()
        coEvery { api.getShiftsSummary(any(), any(), any(), any()) } answers {
            val desde = Instant.parse(secondArg<String>())
            val hasta = Instant.parse(thirdArg<String>())
            enVezDeSumar(desde) ?: run {
                val delPeriodo = cobros.filter { (hora, _) -> hora in desde..hasta }.map { it.second }
                Response.success(
                    ShiftsSummaryResponse(
                        true, ShiftsSummaryData(SummaryDto(delPeriodo.sum(), 0.0, delPeriodo.size, 0.0), paymentMethods = emptyList())
                    )
                )
            }
        }
        val turnos = mockk<ShiftRepository>()
        coEvery { turnos.getShiftHistory(any(), any(), any()) } answers {
            Result.Success(cortes.mapIndexed { i, (apertura, ventas) ->
                mockk<Shift>(relaxed = true) {
                    every { id } returns "corte$i"
                    every { startTime } returns apertura.toString()
                    every { totalSales } returns BigDecimal(ventas)
                    every { totalOrders } returns 1
                }
            })
        }
        val sockets = mockk<SocketManager>(relaxed = true) { every { events } returns MutableSharedFlow() }
        ReportsViewModel(ReportsRepositoryImpl(turnos, api, mockk()), storage, sockets, mockk(relaxed = true))
            .also { it.espera(PeriodType.TODAY, comparado = false) }
    }

    private fun ReportsViewModel.espera(tipo: PeriodType, comparado: Boolean): ReportsState.Success = runBlocking {
        withTimeout(10_000) {
            state.filterIsInstance<ReportsState.Success>()
                .first { it.period.type == tipo && (it.period.previousPeriodStart != null) == comparado }
        }
    }

    private val hoy: LocalDate by lazy { LocalDate.now(vm.venueZoneId) }
    private fun dia(haceDias: Long, hora: Int = 12): Instant =
        hoy.minusDays(haceDias).atTime(hora, 0).atZone(vm.venueZoneId).toInstant()

    /** Prende la comparación en «Hoy» y, ya cargada, elige otro período con [accion]. */
    private fun comparado(tipo: PeriodType = PeriodType.TODAY, accion: ReportsViewModel.() -> Unit = {}): ReportsState.Success {
        vm.toggleComparison(true)
        val deHoy = vm.espera(PeriodType.TODAY, comparado = true)
        if (tipo == PeriodType.TODAY) return deHoy
        vm.accion()
        return vm.espera(tipo, comparado = true)
    }

    private fun assertCambio(esperado: String, real: BigDecimal?) = assertEquals(BigDecimal(esperado), real)

    @Test
    fun `hoy se compara con los cobros de todo ayer aunque no haya cortes de caja`() {
        cobros += listOf(dia(0, 0) to 600.0, dia(0, 0) to 400.0, dia(1, 0) to 1500.0, dia(1, 23) to 2500.0, dia(2, 23) to 7000.0)

        val estado = comparado()

        assertCambio("1000.0", estado.summary.totalSales)
        assertCambio("-75.00", estado.comparison?.salesChange)
        assertCambio("0.00", estado.comparison?.ordersChange)
        assertCambio("-75.00", estado.comparison?.avgOrderValueChange)
    }

    @Test
    fun `con cortes de caja el cambio sigue saliendo de los cobros`() {
        val ahora = Instant.now()
        // 7 días contra los 7 pegados: el cobro de hace 7 días y medio también es del período anterior.
        cobros += listOf(2.0 to 1000.0, 7.5 to 500.0, 10.0 to 4000.0, 14.5 to 9000.0)
            .map { (dias, importe) -> ahora.minus(Duration.ofMinutes((dias * 1440).toLong())) to importe }
        cortes += listOf(ahora.minus(Duration.ofDays(2)) to "900.00", ahora.minus(Duration.ofDays(10)) to "300.00")

        val estado = comparado(PeriodType.LAST_7_DAYS) { changePeriod(PeriodType.LAST_7_DAYS) }

        assertCambio("1000.0", estado.summary.totalSales)
        assertCambio("-77.78", estado.comparison?.salesChange)
        assertCambio("-50.00", estado.comparison?.ordersChange)
    }

    @Test
    fun `un rango a mano de tres dias se compara con los tres de antes`() {
        cobros += (1L..8L).map { dia(it, 23) to 100.0 * it }

        val estado = comparado(PeriodType.CUSTOM) {
            loadCustomDateRange(dia(3, 0), hoy.minusDays(1).atTime(23, 59, 59).atZone(venueZoneId).toInstant())
        }

        // Días 1 a 3 = $600; días 4 a 6 = $1,500.
        assertCambio("600.0", estado.summary.totalSales)
        assertCambio("-60.00", estado.comparison?.salesChange)
    }

    @Test
    fun `en la frontera los dias de 23 y de 25 horas cuentan como un dia`() {
        val tijuana = ZoneId.of("America/Los_Angeles")
        fun anterior(desde: String, hasta: String): Pair<String, String> {
            val inicio = LocalDate.parse(desde).atStartOfDay(tijuana).toInstant()
            val fin = LocalDate.parse(hasta).atTime(23, 59, 59).atZone(tijuana).toInstant()
            return ReportPeriod.comparison(inicio, fin, PeriodType.CUSTOM, tijuana)
                .let { it.previousPeriodStart.toString() to it.previousPeriodEnd.toString() }
        }
        // 1-nov-2026 dura 25 h y 8-mar-2026 dura 23 h.
        assertEquals("2026-10-31T07:00:00Z" to "2026-11-01T06:59:59.999Z", anterior("2026-11-01", "2026-11-01"))
        assertEquals("2026-11-01T07:00:00Z" to "2026-11-02T07:59:59.999Z", anterior("2026-11-02", "2026-11-02"))
        assertEquals("2026-03-07T08:00:00Z" to "2026-03-08T07:59:59.999Z", anterior("2026-03-08", "2026-03-08"))
        assertEquals("2026-03-07T08:00:00Z" to "2026-03-09T06:59:59.999Z", anterior("2026-03-09", "2026-03-10"))
    }

    @Test
    fun `contra un periodo anterior sin ventas o en negativo no se inventa un porcentaje`() {
        cobros += dia(0, 0) to 1000.0
        val sinVentas = comparado().comparison!!
        assertNull(sinVentas.salesChange)
        assertNull(sinVentas.ordersChange)
        assertNull(sinVentas.avgOrderValueChange)

        cobros += dia(1) to -50.0
        val enNegativo = comparado().comparison!!
        assertNull(enNegativo.salesChange)
        assertCambio("0.00", enNegativo.ordersChange)
        assertNull(enNegativo.avgOrderValueChange)

        // Todo devuelto: 99.90 + 49.90 − 99.90 − 49.90 en JavaScript (y en Double) no da 0, da 7.1e-15.
        cobros += listOf(50.0, 99.9, 49.9, -99.9, -49.9).map { dia(1) to it }
        assertNull(comparado().comparison!!.salesChange)
    }

    @Test
    fun `si el periodo anterior no contesta se ven las ventas sin porcentajes`() {
        cobros += listOf(dia(0, 0) to 1000.0, dia(1) to 4000.0)
        cortes += listOf(dia(0, 0) to "900.00", dia(1, 0) to "300.00")
        enVezDeSumar = { desde -> if (desde < dia(0, 0)) Response.error(503, "".toResponseBody()) else null }
        val con503 = comparado()
        assertCambio("1000.0", con503.summary.totalSales)
        assertNull(con503.comparison)

        enVezDeSumar = { desde -> if (desde < dia(0, 0)) throw IOException("sin red") else null }
        assertNull(comparado().comparison)
    }

    @Test
    fun `si las tarjetas salieron de los cortes no se comparan contra cobros`() {
        cobros += listOf(dia(0, 0) to 1000.0, dia(1) to 4000.0)
        cortes += dia(0, 0) to "900.00"
        enVezDeSumar = { desde -> if (desde < dia(0, 0)) null else Response.error(503, "".toResponseBody()) }

        val estado = comparado()

        assertCambio("900.00", estado.summary.totalSales)
        assertNull(estado.comparison)
    }
}
