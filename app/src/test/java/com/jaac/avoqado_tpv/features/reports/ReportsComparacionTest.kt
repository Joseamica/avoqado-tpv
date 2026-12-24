package com.jaac.avoqado_tpv.features.reports

import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.HistoricalPeriodDao
import com.jaac.avoqado_tpv.core.data.local.entities.HistoricalPeriodEntity
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.reports.data.dto.HistoricalDataDto
import com.jaac.avoqado_tpv.features.reports.data.dto.HistoricalPeriodDto
import com.jaac.avoqado_tpv.features.reports.data.dto.HistoricalReportsResponse
import com.jaac.avoqado_tpv.features.reports.data.dto.PaginationDto
import com.jaac.avoqado_tpv.features.reports.data.dto.ShiftsSummaryData
import com.jaac.avoqado_tpv.features.reports.data.dto.ShiftsSummaryResponse
import com.jaac.avoqado_tpv.features.reports.data.dto.SummaryDto
import com.jaac.avoqado_tpv.features.reports.data.repository.ReportsRepositoryImpl
import com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalGrouping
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
import okhttp3.Headers
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Los % de «Comparar con período anterior» salen de los cobros que enseñan las tarjetas (hz:3f3a16d1:D6). Corre la pantalla (ViewModel)
 * con el repositorio de verdad; de mentiras son el SERVIDOR, que suma los [cobros] de las fechas que le piden, y los [cortes] de caja. Si el
 * período va a la mitad, el anterior llega hasta la misma hora en que el SERVIDOR contestó esas cifras.
 */
class ReportsComparacionTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val cobros = mutableListOf<Pair<Instant, Double>>()
    private val cortes = mutableListOf<Pair<Instant, String>>()

    /** Hasta dónde se pidió cada `shifts-summary` y si pidió sólo las órdenes ya terminadas a esa hora. */
    private val pedidos = CopyOnWriteArrayList<Pair<Instant, Boolean?>>()

    /** Qué contesta el SERVIDOR a cada petición en vez de la suma; `null` = la suma. */
    private var enVezDeSumar: (desde: Instant) -> Response<ShiftsSummaryResponse>? = { null }

    private val storage = mockk<SecureStorage>(relaxed = true) { every { getVenueId() } returns "venue" }

    private val zona: ZoneId = VenueTimeZone.run { invalidateCache(); get(storage) }
    private val hoy: LocalDate = LocalDate.now(zona)
    private fun dia(haceDias: Long, hora: Int = 12, minuto: Int = 0): Instant =
        hoy.minusDays(haceDias).atTime(hora, minuto).atZone(zona).toInstant()

    /** El reloj del SERVIDOR al contestar (cabecera `Date`). Las 23:00: cabe casi todo el día, corra la prueba a la hora que corra. */
    private var relojDelServidor: Instant = dia(0, 23)

    private fun <T> contesta(cuerpo: T): Response<T> = Response.success(
        cuerpo, Headers.headersOf("Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(relojDelServidor.atOffset(ZoneOffset.UTC)))
    )

    private val vm by lazy {
        val api = mockk<ApiService>()
        coEvery { api.getShiftsSummary(any(), any(), any(), any(), any()) } answers {
            val desde = Instant.parse(secondArg<String>())
            val hasta = Instant.parse(thirdArg<String>())
            pedidos += hasta to arg<Boolean?>(4)
            enVezDeSumar(desde) ?: run {
                val delPeriodo = cobros.filter { (hora, _) -> hora in desde..hasta }.map { it.second }
                contesta(
                    ShiftsSummaryResponse(
                        true, ShiftsSummaryData(SummaryDto(delPeriodo.sum(), 0.0, delPeriodo.size, 0.0), paymentMethods = emptyList())
                    )
                )
            }
        }
        val turnos = mockk<ShiftRepository>()
        coEvery { turnos.getShiftHistory(any(), any(), any(), any()) } answers {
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

    private val finDeHoy: Instant = hoy.atTime(23, 59, 59).atZone(zona).toInstant()

    /** Prende la comparación en «Hoy» y, ya cargada, elige otro período con [accion]. */
    private fun comparado(tipo: PeriodType = PeriodType.TODAY, accion: ReportsViewModel.() -> Unit = {}): ReportsState.Success {
        vm.toggleComparison(true)
        val deHoy = vm.espera(PeriodType.TODAY, comparado = true)
        if (tipo == PeriodType.TODAY) return deHoy
        vm.accion()
        return vm.espera(tipo, comparado = true)
    }

    /** Contra qué dicen la pantalla y el papel que se compara, y si las dos peticiones (éste y el anterior) avisaron que van a la mitad. */
    private fun assertContra(esperado: String, cortado: Boolean, estado: ReportsState.Success) {
        assertEquals(esperado, estado.period.contraQue(zona))
        assertEquals(estado.period.previousPeriodEnd to true.takeIf { cortado }, pedidos.last())
        assertEquals(true.takeIf { cortado }, pedidos.first { it.first == estado.period.endDate }.second)
    }

    private fun fecha(haceDias: Long): String =
        SimpleDateFormat("dd MMM", Locale("es", "ES")).apply { timeZone = TimeZone.getTimeZone(zona) }.format(Date.from(dia(haceDias)))

    private fun assertCambio(esperado: String, real: BigDecimal?) = assertEquals(BigDecimal(esperado), real)

    @Test
    fun `a mediodia hoy se compara con ayer hasta mediodia aunque no haya cortes de caja`() {
        relojDelServidor = dia(0, 12)
        cobros += listOf(dia(0, 9) to 600.0, dia(0, 11) to 400.0)
        cobros += listOf(dia(1, 0) to 1500.0, dia(1, 12) to 2500.0, dia(1, 12, 1) to 900.0, dia(1, 23) to 5000.0, dia(2, 23) to 7000.0)

        val estado = comparado()

        assertCambio("1000.0", estado.summary.totalSales)
        assertCambio("-75.00", estado.comparison?.salesChange)
        assertCambio("0.00", estado.comparison?.ordersChange)
        assertCambio("-75.00", estado.comparison?.avgOrderValueChange)
        assertContra("vs. ayer hasta las 12:00 p. m.", cortado = true, estado)
    }

    @Test
    fun `justo pasada la medianoche hoy se compara con los primeros minutos de ayer`() {
        relojDelServidor = dia(0, 0, 5)
        cobros += listOf(dia(0, 0) to 100.0, dia(1, 0, 3) to 50.0, dia(1, 0, 6) to 900.0, dia(1, 23) to 5000.0)

        val estado = comparado()

        assertCambio("100.00", estado.comparison?.salesChange)
        assertContra("vs. ayer hasta las 12:05 a. m.", cortado = true, estado)
    }

    @Test
    fun `si las cifras se releen el anterior llega hasta la hora nueva`() {
        relojDelServidor = dia(0, 12, 50)
        cobros += listOf(dia(0, 9) to 300.0, dia(1, 9) to 200.0, dia(1, 13) to 400.0)
        assertCambio("50.00", comparado().comparison?.salesChange)

        relojDelServidor = dia(0, 13, 5)
        vm.refresh()

        val releido = vm.espera(PeriodType.TODAY, comparado = true)
        assertCambio("-50.00", releido.comparison?.salesChange)
        assertContra("vs. ayer hasta la 1:05 p. m.", cortado = true, releido)
    }

    @Test
    fun `si el dia se acabo mientras contestaba se comparan los dos dias completos`() {
        relojDelServidor = dia(-1, 0)
        cobros += listOf(dia(0, 23) to 300.0, dia(1, 0) to 100.0, dia(1, 23, 59) to 100.0)

        val estado = comparado()

        assertCambio("50.00", estado.comparison?.salesChange)
        assertEquals("vs. ayer", estado.period.contraQue(zona))
        assertEquals(dia(0, 0).minusMillis(1) to null, pedidos.last())
    }

    @Test
    fun `un rango a mano que llega a hoy se compara con los dias de antes hasta la misma hora`() {
        relojDelServidor = dia(0, 12)
        // Los tres de antes: hace 5, 4 y 3 días; el último, hasta mediodía.
        cobros += listOf(dia(0, 11) to 300.0, dia(1, 23) to 300.0)
        cobros += listOf(dia(5, 0) to 100.0, dia(4, 23) to 200.0, dia(3, 11) to 100.0, dia(3, 13) to 5000.0, dia(6, 23) to 7000.0)

        val estado = comparado(PeriodType.CUSTOM) { loadCustomDateRange(dia(2, 0), finDeHoy) }

        assertCambio("50.00", estado.comparison?.salesChange)
        assertContra("vs. ${fecha(5)} - ${fecha(3)} hasta las 12:00 p. m.", cortado = true, estado)
    }

    @Test
    fun `con cortes de caja el cambio sigue saliendo de los cobros`() {
        val ahora = Instant.now()
        relojDelServidor = ahora.plusSeconds(60)
        // 7 días contra los 7 pegados: el cobro de hace 7 días y medio también es del período anterior.
        cobros += listOf(2.0 to 1000.0, 7.5 to 500.0, 10.0 to 4000.0, 14.5 to 9000.0)
            .map { (dias, importe) -> ahora.minus(Duration.ofMinutes((dias * 1440).toLong())) to importe }
        cortes += listOf(ahora.minus(Duration.ofDays(2)) to "900.00", ahora.minus(Duration.ofDays(10)) to "300.00")

        val estado = comparado(PeriodType.LAST_7_DAYS) { changePeriod(PeriodType.LAST_7_DAYS) }

        assertCambio("1000.0", estado.summary.totalSales)
        assertCambio("-77.78", estado.comparison?.salesChange)
        assertCambio("-50.00", estado.comparison?.ordersChange)
        // Los dos lados ya terminan a la hora en que se pidieron: son ventanas de 7 × 24 h pegadas.
        assertEquals(estado.period.startDate.minusMillis(1) to true, pedidos.last())
        assertEquals(true, pedidos.first { it.first == estado.period.endDate }.second)
        assertTrue(estado.period.contraQue(zona).orEmpty().contains(" hasta la"))
    }

    @Test
    fun `un rango a mano de tres dias se compara con los tres de antes`() {
        cobros += (1L..8L).map { dia(it, 23) to 100.0 * it }

        val estado = comparado(PeriodType.CUSTOM) {
            loadCustomDateRange(dia(3, 0), hoy.minusDays(1).atTime(23, 59, 59).atZone(zona).toInstant())
        }

        // Días 1 a 3 = $600; días 4 a 6 = $1,500.
        assertCambio("600.0", estado.summary.totalSales)
        assertCambio("-60.00", estado.comparison?.salesChange)
        assertContra("vs. ${fecha(6)} - ${fecha(4)}", cortado = false, estado)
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

        // El corte va a la misma hora de pared, no 24 h antes: las 12:00 del 1-nov (ya invierno) contra las 12:00 del 31-oct (verano).
        fun corte(dia: String, leidoA: String): String {
            val inicio = LocalDate.parse(dia).atStartOfDay(tijuana).toInstant()
            val fin = LocalDate.parse(dia).atTime(23, 59, 59).atZone(tijuana).toInstant()
            return ReportPeriod.comparison(inicio, fin, PeriodType.TODAY, tijuana).comparadoHasta(Instant.parse(leidoA), tijuana)
                .also { assertTrue(it.anteriorCortado) }.previousPeriodEnd.toString()
        }
        assertEquals("2026-10-31T19:00:00Z", corte("2026-11-01", "2026-11-01T20:00:00Z"))
        assertEquals("2026-03-07T20:00:00Z", corte("2026-03-08", "2026-03-08T19:00:00Z"))
        // «90 días» con el cambio de horario en medio: empieza, y el anterior termina, a la misma hora de pared y no una después.
        val ultimos90 = ReportPeriod.last90Days(tijuana, Instant.parse("2026-12-24T20:00:30Z"))
        assertEquals("2026-09-25T19:00:30Z", ultimos90.startDate.toString())
        assertEquals("vs. 27 jun - 25 sep hasta las 12:00 p. m.",
            ReportPeriod.comparison(ultimos90.startDate, ultimos90.endDate, ultimos90.type, tijuana).contraQue(tijuana)?.replace("sept", "sep"))
        // La terminal ya cree que es mañana y el SERVIDOR no: el anterior queda vacío, nunca al revés.
        assertEquals("2026-11-02T08:00:00Z", corte("2026-11-03", "2026-11-03T07:50:00Z"))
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

    // ── Historial: el período que va a la mitad ──

    private fun fila(haceDias: Long, cambio: Double?) = HistoricalPeriodDto(
        periodStart = dia(haceDias, 0).toString(), periodEnd = dia(haceDias - 1, 0).minusMillis(1).toString(), grouping = "DAILY",
        label = "hace $haceDias", subtitle = "", totalSales = 100.0, totalOrders = 1, totalProducts = 0, averageOrderValue = 100.0,
        salesChange = cambio, ordersChange = cambio,
    )

    @Test
    fun `en Historial el dia de hoy va en curso y sin porcentaje, tambien guardado sin red`() = runBlocking {
        relojDelServidor = dia(0, 12)
        val api = mockk<ApiService>()
        coEvery { api.getHistoricalReports(any(), any(), any(), any(), any(), any()) } returns
            contesta(HistoricalReportsResponse(true, HistoricalDataDto(listOf(fila(0, -60.0), fila(1, 5.0)), PaginationDto(null, false))))
        val guardadas = mutableListOf<HistoricalPeriodEntity>()
        val dao = mockk<HistoricalPeriodDao>(relaxed = true)
        coEvery { dao.insertPeriods(any()) } answers { guardadas += firstArg<List<HistoricalPeriodEntity>>() }
        val repo = ReportsRepositoryImpl(mockk(), api, dao)
        suspend fun filas() = (repo.getHistoricalSummaries("venue", HistoricalGrouping.DAILY, dia(30), dia(0), null, 20) as Result.Success)
            .data.periods.map { Triple(it.enCurso, it.salesChange?.toInt(), it.ordersChange?.toInt()) }
        val esperado = listOf(Triple(true, null, null), Triple(false, 5, 5))

        assertEquals(esperado, filas())

        // Lo que una versión anterior guardó hoy a mediodía traía el %.
        val deAntes = guardadas.map { it.copy(cachedAt = dia(0, 12).toEpochMilli(), salesChange = it.salesChange ?: "-60", ordersChange = it.ordersChange ?: "-60") }
        coEvery { api.getHistoricalReports(any(), any(), any(), any(), any(), any()) } throws IOException("sin red")
        coEvery { dao.getPeriods(any(), any(), any(), any(), any()) } returns deAntes
        assertEquals(esperado, filas())
    }
}
