package com.jaac.avoqado_tpv.features.reports.data.repository

import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.reports.data.aggregators.ShiftAggregator
import com.jaac.avoqado_tpv.features.reports.data.dto.toTenderRows
import com.jaac.avoqado_tpv.features.reports.domain.models.TenderBreakdownResult
import com.jaac.avoqado_tpv.features.reports.data.dto.toDomain
import com.jaac.avoqado_tpv.features.reports.data.dto.toPaymentBreakdown
import com.jaac.avoqado_tpv.features.reports.data.dto.toSalesSummary
import com.jaac.avoqado_tpv.features.reports.domain.models.ComparisonMetrics
import com.jaac.avoqado_tpv.features.reports.domain.models.PaymentMethodBreakdown
import com.jaac.avoqado_tpv.features.reports.domain.models.PeriodType
import com.jaac.avoqado_tpv.features.reports.domain.models.ReportPeriod
import com.jaac.avoqado_tpv.features.reports.domain.models.SalesSummary
import com.jaac.avoqado_tpv.features.reports.domain.repository.ReportsRepository
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reports Repository Implementation
 *
 * Aggregates shift data into report metrics.
 * Uses ShiftRepository as data source and client-side aggregation.
 *
 * **Data Flow:**
 * 1. Fetch all shifts from ShiftRepository
 * 2. Filter shifts by report period
 * 3. Aggregate using ShiftAggregator
 * 4. Return domain models
 *
 * **Performance Considerations:**
 * - Fetches large batch of shifts (limit = 200) for historical data
 * - Client-side filtering and aggregation
 * - Future optimization: Backend reporting endpoint
 *
 * @param shiftRepository Source for shift data
 */
@Singleton
class ReportsRepositoryImpl @Inject constructor(
    private val shiftRepository: ShiftRepository,
    private val apiService: com.jaac.avoqado_tpv.core.data.network.ApiService,
    private val historicalPeriodDao: com.jaac.avoqado_tpv.core.data.local.dao.HistoricalPeriodDao
) : ReportsRepository {

    /**
     * La hora del SERVIDOR al contestar: el reloj de la terminal puede ir corrido (hz:3f3a16d1:D6). `Date` no trae fracción; se toma el
     * final de ese segundo para no dejar fuera un cobro que sí viene en la respuesta.
     */
    private fun retrofit2.Response<*>.leidoA(): Instant =
        headers().getDate("Date")?.toInstant()?.plusMillis(999) ?: Instant.now()

    /**
     * Get sales summary for a specific period
     *
     * Uses backend shifts-summary endpoint which aggregates both
     * shift-based and orphan payments (venues without shifts module).
     */
    override suspend fun getSalesSummary(
        venueId: String,
        period: ReportPeriod
    ): Result<SalesSummary> = withContext(Dispatchers.IO) {
        try {
            Timber.d("📊 Fetching sales summary for period: ${period.getLabel()}")

            val response = apiService.getShiftsSummary(
                venueId = venueId,
                startTime = period.startDate.toString(),
                endTime = period.endDate.toString(),
                // Igual que el anterior al compararse: los dos lados cuentan las órdenes con la misma regla.
                soloCompletadasAlCorte = true.takeIf { period.vaALaMitad(Instant.now()) }
            )

            if (response.isSuccessful && response.body() != null) {
                val summary = response.body()!!.data.toSalesSummary().copy(leidoA = response.leidoA())
                Timber.i("✅ Sales summary: ${summary.totalSales}, ${summary.totalOrders} orders")
                Result.Success(summary)
            } else {
                Timber.w("⚠️ shifts-summary failed (${response.code()}), falling back to raw shifts")
                // Fallback: fetch raw shifts and aggregate client-side
                val shiftsResult = fetchShiftsForPeriod(venueId, period)
                when (shiftsResult) {
                    is Result.Success -> {
                        val summary = ShiftAggregator.getSummaryForPeriod(shiftsResult.data, period).copy(deCortes = true)
                        Result.Success(summary)
                    }
                    is Result.Error -> Result.Error(shiftsResult.exception)
                }
            }
        } catch (e: CancellationException) {
            throw e // Salir de «Hoy» a media lectura no es un error.
        } catch (e: Exception) {
            // Quedarse sin red es normal y «Hoy» se relee cada minuto: no va a Crashlytics.
            if (e is java.io.IOException) Timber.w(e, "⚠️ No connection for the sales summary") else Timber.e(e, "❌ Error calculating sales summary")
            Result.Error(ApiException.Unknown(e))
        }
    }

    /**
     * Get payment method breakdown for a specific period
     *
     * Uses backend shifts-summary endpoint which aggregates both
     * shift-based and orphan payments (venues without shifts module).
     */
    override suspend fun getPaymentMethodBreakdown(
        venueId: String,
        period: ReportPeriod
    ): Result<PaymentMethodBreakdown> = withContext(Dispatchers.IO) {
        try {
            Timber.d("💳 Fetching payment breakdown for period: ${period.getLabel()}")

            val response = apiService.getShiftsSummary(
                venueId = venueId,
                startTime = period.startDate.toString(),
                endTime = period.endDate.toString()
            )

            if (response.isSuccessful && response.body() != null) {
                val breakdown = response.body()!!.data.toPaymentBreakdown()
                Timber.i("✅ Payment breakdown: Cash ${breakdown.cashPercentage}%, Card ${breakdown.cardPercentage}%")
                Result.Success(breakdown)
            } else {
                Timber.w("⚠️ shifts-summary failed (${response.code()}), falling back to raw shifts")
                val shiftsResult = fetchShiftsForPeriod(venueId, period)
                when (shiftsResult) {
                    is Result.Success -> {
                        val breakdown = ShiftAggregator.getPaymentBreakdownForPeriod(shiftsResult.data, period).copy(deCortes = true)
                        Result.Success(breakdown)
                    }
                    is Result.Error -> Result.Error(shiftsResult.exception)
                }
            }
        } catch (e: CancellationException) {
            throw e // Salir de «Hoy» a media lectura no es un error.
        } catch (e: Exception) {
            Timber.e(e, "❌ Error calculating payment breakdown")
            Result.Error(ApiException.Unknown(e))
        }
    }

    /**
     * Desglose por metodo CON propina — el MISMO endpoint que el corte de la tablet.
     *
     * 🔴 Tres estados, no dos: `Available(vacia)` = el servidor contesto y no hubo
     * cobros; `Unavailable` = no se pudo preguntar. Confundirlos hace que el ticket
     * impreso —que se queda en el cajon como comprobante— mienta sobre por que falta
     * un numero. Es la leccion que ya costo un defecto visible en avoqado-android.
     */
    override suspend fun getTenderBreakdown(
        venueId: String,
        period: ReportPeriod
    ): TenderBreakdownResult = withContext(Dispatchers.IO) {
        try {
            Timber.d("💳 Fetching tender breakdown (con propina) for period: ${period.getLabel()}")

            val response = apiService.getTenderBreakdown(
                venueId = venueId,
                from = period.startDate.toString(),
                to = period.endDate.toString()
            )

            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Timber.w("⚠️ tender-breakdown failed (${response.code()}) — el ticket lo dira")
                return@withContext TenderBreakdownResult.Unavailable
            }

            val rows = body.data.toTenderRows()
            if (rows == null) {
                Timber.e("❌ tender-breakdown con renglones ilegibles: se reporta como NO consultado")
                return@withContext TenderBreakdownResult.Unavailable
            }

            Timber.i("✅ Tender breakdown: ${rows.size} metodo(s) con propina desglosada")
            TenderBreakdownResult.Available(rows)
        } catch (e: Exception) {
            Timber.e(e, "❌ Error fetching tender breakdown")
            TenderBreakdownResult.Unavailable
        }
    }

    /**
     * Get shift history for a specific period
     */
    override suspend fun getShiftHistory(
        venueId: String,
        period: ReportPeriod
    ): Result<List<Shift>> = withContext(Dispatchers.IO) {
        try {
            Timber.d("📋 Fetching shift history for period: ${period.getLabel()}")

            // Fetch shifts from repository
            val shiftsResult = fetchShiftsForPeriod(venueId, period)

            when (shiftsResult) {
                is Result.Success -> {
                    val shifts = shiftsResult.data

                    // Filter by period (already done in fetchShiftsForPeriod)
                    Timber.i("✅ Found ${shifts.size} shifts in period")
                    Result.Success(shifts)
                }

                is Result.Error -> {
                    Timber.e("❌ Failed to fetch shifts: ${shiftsResult.exception}")
                    Result.Error(shiftsResult.exception)
                }
            }
        } catch (e: CancellationException) {
            throw e // Salir de «Hoy» a media lectura no es un error.
        } catch (e: Exception) {
            Timber.e(e, "❌ Error fetching shift history")
            Result.Error(ApiException.Unknown(e))
        }
    }

    /**
     * Get comparison metrics (current vs previous period)
     *
     * 🔴 Los dos lados salen de `shifts-summary`: [actual] es lo que ya se ve y aquí sólo se pide el período anterior. Antes salían de los
     * cortes de caja y el % no era el de las ventas en pantalla (hz:3f3a16d1:D6). Si no contesta no hay respaldo con cortes: sería otra cuenta.
     * Si el anterior va cortado a una hora se piden sólo las órdenes ya terminadas a esa hora; un SERVIDOR viejo cuenta también las de después.
     */
    override suspend fun getComparisonMetrics(
        venueId: String,
        period: ReportPeriod,
        actual: SalesSummary
    ): Result<ComparisonMetrics> = withContext(Dispatchers.IO) {
        try {
            if (period.previousPeriodStart == null || period.previousPeriodEnd == null || actual.deCortes) {
                Timber.w("⚠️ Nothing to compare (deCortes=${actual.deCortes})")
                return@withContext Result.Error(ApiException.ValidationError("No se pudo comparar."))
            }

            val response = apiService.getShiftsSummary(
                venueId = venueId,
                startTime = period.previousPeriodStart.toString(),
                endTime = period.previousPeriodEnd.toString(),
                soloCompletadasAlCorte = true.takeIf { period.anteriorCortado }
            )
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Timber.w("⚠️ shifts-summary of the previous period failed (${response.code()})")
                return@withContext Result.Error(ApiException.ValidationError("No se pudo comparar."))
            }

            Result.Success(ComparisonMetrics.from(current = actual, previous = body.data.toSalesSummary()))
        } catch (e: CancellationException) {
            throw e // Salir de «Hoy» a media lectura no es un error.
        } catch (e: Exception) {
            Timber.e(e, "❌ Error calculating comparison metrics")
            Result.Error(ApiException.Unknown(e))
        }
    }

    /**
     * Get historical sales summaries grouped by time period
     *
     * **Cache Strategy (Toast POS Pattern):**
     * - Network-first: Try API call first (freshest data)
     * - On success: Cache response + return data
     * - On failure: Check cache, serve if available
     * - Show staleness indicator if cache > 24h old
     */
    override suspend fun getHistoricalSummaries(
        venueId: String,
        grouping: com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalGrouping,
        startDate: java.time.Instant,
        endDate: java.time.Instant,
        cursor: String?,
        limit: Int
    ): Result<com.jaac.avoqado_tpv.features.reports.domain.models.PaginatedHistoricalData> =
        withContext(Dispatchers.IO) {
            try {
                Timber.d("📊 [Cache Strategy] Fetching historical summaries: grouping=$grouping, range=${startDate}..${endDate}")

                // STEP 1: Try network first (freshest data)
                try {
                    val response = apiService.getHistoricalReports(
                        venueId = venueId,
                        grouping = grouping.name,
                        startDate = startDate.toString(),
                        endDate = endDate.toString(),
                        cursor = cursor,
                        limit = limit
                    )

                    if (response.isSuccessful && response.body() != null) {
                        val body = response.body()!!
                        val domainData = body.toDomain(response.leidoA())

                        Timber.i(
                            "✅ [Network Success] Fetched ${domainData.periods.size} periods, " +
                                    "hasMore=${domainData.hasMore}"
                        )

                        // STEP 2: Cache network response
                        cacheHistoricalPeriods(venueId, domainData.periods)

                        return@withContext Result.Success(domainData)
                    } else {
                        Timber.w("⚠️ [Network Error] API error: ${response.code()} ${response.message()}")
                        // Continue to cache fallback below
                    }
                } catch (networkException: Exception) {
                    Timber.w(networkException, "⚠️ [Network Error] Failed to fetch from API, trying cache...")
                    // Continue to cache fallback below
                }

                // STEP 3: Network failed → Try cache
                Timber.d("🗄️ [Cache Fallback] Loading from local cache...")

                val cachedPeriods = historicalPeriodDao.getPeriods(
                    venueId = venueId,
                    grouping = grouping.name,
                    startDate = startDate.toEpochMilli(),
                    endDate = endDate.toEpochMilli(),
                    limit = limit
                )

                if (cachedPeriods.isNotEmpty()) {
                    // Convert entities to domain models
                    val domainPeriods = cachedPeriods.map { it.toDomain() }

                    // Check cache staleness
                    val oldestCache = cachedPeriods.maxByOrNull { it.cachedAt }
                    val isStale = oldestCache?.isStale() == true

                    if (isStale) {
                        Timber.w("⚠️ [Cache Warning] Serving STALE cache (>24h old)")
                    } else {
                        Timber.i("✅ [Cache Hit] Serving FRESH cache (${cachedPeriods.size} periods)")
                    }

                    // Return cached data (paginated format)
                    val paginatedData = com.jaac.avoqado_tpv.features.reports.domain.models.PaginatedHistoricalData(
                        periods = domainPeriods,
                        nextCursor = null, // Cache doesn't support pagination
                        hasMore = false,
                        isFromCache = true,
                        cacheTimestamp = oldestCache?.cachedAt
                    )

                    Result.Success(paginatedData)
                } else {
                    // No cache available
                    Timber.e("❌ [Cache Miss] No cached data available for offline access")
                    Result.Error(
                        ApiException.ValidationError("No se pudo conectar al servidor y no hay datos en caché")
                    )
                }
            } catch (e: Exception) {
                Timber.e(e, "❌ Error fetching historical summaries")
                Result.Error(ApiException.Unknown(e))
            }
        }

    /**
     * Cache historical periods to Room database
     *
     * Upsert strategy: REPLACE on conflict (unique index on venue_id + grouping + period_start)
     *
     * @param venueId Current venue ID
     * @param periods List of periods to cache
     */
    private suspend fun cacheHistoricalPeriods(
        venueId: String,
        periods: List<com.jaac.avoqado_tpv.features.reports.domain.models.HistoricalPeriod>
    ) {
        try {
            // Convert domain models to entities
            val entities = periods.map { period ->
                com.jaac.avoqado_tpv.core.data.local.entities.HistoricalPeriodEntity.fromDomain(
                    period = period,
                    venueId = venueId
                )
            }

            // Upsert to database (REPLACE on conflict)
            historicalPeriodDao.insertPeriods(entities)

            Timber.d("💾 [Cache Write] Cached ${entities.size} periods for grouping ${periods.firstOrNull()?.grouping}")

            // Cleanup old cache (older than 24h)
            val cutoffTime = System.currentTimeMillis() - com.jaac.avoqado_tpv.core.data.local.entities.HistoricalPeriodEntity.CACHE_TTL_MILLIS
            val deletedCount = historicalPeriodDao.deleteOldPeriods(cutoffTime)

            if (deletedCount > 0) {
                Timber.d("🧹 [Cache Cleanup] Deleted $deletedCount stale periods (>24h old)")
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Error caching historical periods (non-fatal)")
            // Non-fatal: Don't fail the request if caching fails
        }
    }

    /**
     * Fetch shifts for a given period
     *
     * Fetches a large batch of shifts and filters by period client-side.
     * Uses limit = 200 to cover most reporting periods (max ~6 months).
     *
     * 🔴 El `limit = 200` era una MENTIRA hasta el 5-sep-2026: el servidor recorta el `pageSize` a
     * 50 y sólo llegaban 50 turnos, así que este reporte se calculaba con la cuarta parte de los
     * datos y sin decirlo. `getShiftHistory` ya pagina; aquí sólo hay que decirle hasta dónde
     * retroceder para no pedir páginas que el filtro de abajo va a tirar.
     *
     * @param venueId Venue ID for tenant isolation
     * @param period Report period filter
     * @return Result with filtered list of shifts
     */
    private suspend fun fetchShiftsForPeriod(
        venueId: String,
        period: ReportPeriod
    ): Result<List<Shift>> {
        // Fetch large batch of shifts (backend returns paginated)
        // TODO: Optimize with backend filtering by date range
        val shiftsResult = shiftRepository.getShiftHistory(
            venueId,
            limit = 200,
            desde = period.startDate,
            // El SERVIDOR suma los cobros de cada turno que manda y «Hoy» se relee cada minuto: 50 turnos serían semanas de cobros (hz:3813e5ba:D3).
            porPagina = if (period.type == PeriodType.TODAY) 10 else 50
        )

        return when (shiftsResult) {
            is Result.Success -> {
                val allShifts = shiftsResult.data

                // Filter shifts by period
                val filteredShifts = ShiftAggregator.filterShiftsByPeriod(allShifts, period)

                Timber.d("Filtered ${filteredShifts.size} shifts (from ${allShifts.size} total)")
                Result.Success(filteredShifts)
            }

            is Result.Error -> {
                shiftsResult
            }
        }
    }
}
