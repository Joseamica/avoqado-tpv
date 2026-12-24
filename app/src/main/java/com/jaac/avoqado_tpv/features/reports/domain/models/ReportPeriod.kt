package com.jaac.avoqado_tpv.features.reports.domain.models

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Report Period Selector
 *
 * Represents different time ranges for filtering reports:
 * - Quick filters: Last 7/30/90 days
 * - Custom date range
 * - Comparison mode (current vs previous period)
 *
 * @property startDate Start of the period (inclusive)
 * @property endDate End of the period (inclusive)
 * @property type Type of period for UI display
 * @property previousPeriodStart Start of previous period (for comparison mode)
 * @property previousPeriodEnd End of previous period (for comparison mode)
 */
data class ReportPeriod(
    val startDate: Instant,
    val endDate: Instant,
    val type: PeriodType,
    val previousPeriodStart: Instant? = null,
    val previousPeriodEnd: Instant? = null
) {
    /**
     * Check if this period includes the current time
     * (used to determine if real-time updates should be enabled)
     */
    fun includesCurrentTime(): Boolean {
        val now = Instant.now()
        return now.isAfter(startDate) && now.isBefore(endDate.plus(1, ChronoUnit.DAYS))
    }

    /**
     * Get human-readable label for this period
     */
    fun getLabel(zoneId: ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO): String = when (type) {
        PeriodType.TODAY -> "Hoy"
        PeriodType.LAST_7_DAYS -> "Últimos 7 días"
        PeriodType.LAST_30_DAYS -> "Últimos 30 días"
        PeriodType.LAST_90_DAYS -> "Últimos 90 días"
        PeriodType.CUSTOM -> fecha(startDate, zoneId) + " - " + fecha(endDate, zoneId)
    }

    private fun fecha(dia: Instant, zoneId: ZoneId): String =
        java.text.SimpleDateFormat("dd MMM", java.util.Locale("es", "ES")).apply { timeZone = java.util.TimeZone.getTimeZone(zoneId) }
            .format(java.util.Date.from(dia))

    /** Todavía no termina. Los de 7, 30 y 90 días terminan en el momento en que se piden: siempre. */
    fun vaALaMitad(ahora: Instant): Boolean = type != PeriodType.TODAY && type != PeriodType.CUSTOM || ahora <= endDate

    /**
     * El período va a la mitad y el anterior llega sólo hasta la misma hora (hz:3f3a16d1:D6). Los de 7, 30 y 90 días siempre: terminan en el
     * momento en que se piden, y el anterior, que va pegado, también.
     */
    val anteriorCortado: Boolean
        get() = previousPeriodEnd != null &&
            (type != PeriodType.TODAY && type != PeriodType.CUSTOM || previousPeriodEnd < startDate.minusMillis(1))

    /**
     * Si a las [leidoA], la hora en que se leyeron las cifras de este período, todavía no terminaba, el anterior llega hasta esa misma hora de
     * su último día: a mediodía, «Hoy» contra todo ayer siempre sale perdiendo (hz:3f3a16d1:D6). Se cuenta en días del negocio y no en bloques
     * de 24 horas, por el cambio de horario de la frontera. Ya terminado, completo contra completo.
     */
    fun comparadoHasta(leidoA: Instant, zoneId: ZoneId): ReportPeriod {
        if (previousPeriodStart == null || leidoA > endDate) return this
        val dias = ChronoUnit.DAYS.between(previousPeriodStart.atZone(zoneId).toLocalDate(), startDate.atZone(zoneId).toLocalDate())
        val corte = leidoA.atZone(zoneId).minusDays(dias).toInstant()
        return copy(previousPeriodEnd = corte.coerceIn(previousPeriodStart, startDate.minusMillis(1)))
    }

    /** Contra qué se compara, igual en la pantalla y en el papel: «vs. ayer hasta las 12:00 p. m.»; `null` = no se compara. */
    fun contraQue(zoneId: ZoneId): String? {
        if (previousPeriodStart == null || previousPeriodEnd == null) return null
        val desde = fecha(previousPeriodStart, zoneId)
        val hasta = fecha(previousPeriodEnd, zoneId)
        val dias = if (type == PeriodType.TODAY) "ayer" else if (desde == hasta) desde else "$desde - $hasta"
        if (!anteriorCortado) return "vs. $dias"
        // A mano: el «p. m.» de Android cambia de una versión a otra.
        val corte = previousPeriodEnd.atZone(zoneId)
        val hora = (corte.hour + 11) % 12 + 1
        val minuto = corte.minute.toString().padStart(2, '0')
        return "vs. $dias hasta ${if (hora == 1) "la" else "las"} $hora:$minuto ${if (corte.hour < 12) "a. m." else "p. m."}"
    }

    companion object {
        /**
         * Create a period for today (current day from 00:00 to 23:59)
         *
         * **Default period** - Most managers check "today's sales" first thing
         */
        fun today(zoneId: ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO): ReportPeriod {
            val today = LocalDate.now(zoneId)

            val startOfDay = today.atStartOfDay(zoneId).toInstant()
            val endOfDay = today.atTime(23, 59, 59).atZone(zoneId).toInstant()

            return ReportPeriod(
                startDate = startOfDay,
                endDate = endOfDay,
                type = PeriodType.TODAY
            )
        }

        /**
         * Create a period for the last N days, up to now
         */
        fun last7Days(zoneId: ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO, ahora: Instant = Instant.now()): ReportPeriod =
            ultimosDias(7, PeriodType.LAST_7_DAYS, zoneId, ahora)

        fun last30Days(zoneId: ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO, ahora: Instant = Instant.now()): ReportPeriod =
            ultimosDias(30, PeriodType.LAST_30_DAYS, zoneId, ahora)

        fun last90Days(zoneId: ZoneId = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO, ahora: Instant = Instant.now()): ReportPeriod =
            ultimosDias(90, PeriodType.LAST_90_DAYS, zoneId, ahora)

        /** En días del negocio y no de 24 horas: con un cambio de horario en medio empezaba una hora corrido (hz:3f3a16d1:D6). */
        private fun ultimosDias(dias: Long, type: PeriodType, zoneId: ZoneId, ahora: Instant) =
            ReportPeriod(startDate = ahora.atZone(zoneId).minusDays(dias).toInstant(), endDate = ahora, type = type)

        /**
         * Create a custom period with specified dates
         */
        fun custom(startDate: Instant, endDate: Instant): ReportPeriod {
            return ReportPeriod(
                startDate = startDate,
                endDate = endDate,
                type = PeriodType.CUSTOM
            )
        }

        /**
         * Create a comparison period (current vs previous)
         * Example: Last 7 days vs previous 7 days
         *
         * El anterior son los mismos días, completos y pegados al actual, contados en la hora del negocio (hz:3f3a16d1:D6); si el actual va a
         * la mitad, [comparadoHasta] lo corta. Los días se redondean porque «Hoy» termina a las 23:59:59 y en la frontera hay días de 23 y de
         * 25 horas.
         *
         * @param currentStart Start of current period
         * @param currentEnd End of current period
         * @param periodType Type of the base period (to preserve in result)
         * @param zoneId Venue time zone
         */
        fun comparison(
            currentStart: Instant,
            currentEnd: Instant,
            periodType: PeriodType,
            zoneId: ZoneId
        ): ReportPeriod {
            val periodDays = Math.round(ChronoUnit.MINUTES.between(currentStart, currentEnd) / 1440.0)
            val previousEnd = currentStart.minusMillis(1)
            val previousStart = currentStart.atZone(zoneId).minusDays(periodDays).toInstant()

            return ReportPeriod(
                startDate = currentStart,
                endDate = currentEnd,
                type = periodType,  // Preserve the original period type
                previousPeriodStart = previousStart,
                previousPeriodEnd = previousEnd
            )
        }
    }
}

/**
 * Types of report periods
 *
 * Note: Comparison is not a period type - it's a separate toggle that applies
 * to any of these period types (handled in ReportsViewModel.isComparisonEnabled)
 */
enum class PeriodType {
    TODAY,           // Default: Current day (00:00 to 23:59)
    LAST_7_DAYS,
    LAST_30_DAYS,
    LAST_90_DAYS,
    CUSTOM
}
