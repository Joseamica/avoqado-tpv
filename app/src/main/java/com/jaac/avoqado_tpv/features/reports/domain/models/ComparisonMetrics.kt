package com.jaac.avoqado_tpv.features.reports.domain.models

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Comparison Metrics
 *
 * Period-over-period comparison data.
 * Example: This week vs last week, this month vs last month.
 *
 * Used to show growth trends with percentage changes.
 *
 * @property currentPeriod Summary for current period
 * @property previousPeriod Summary for previous period
 * Cada cambio es `null` si el período anterior no dejó con qué comparar (cero o negativo): contra eso no hay porcentaje que decir, igual que
 * en Historial (hz:3f3a16d1:D6).
 *
 * @property salesChange Percentage change in sales
 * @property ordersChange Percentage change in orders
 * @property avgOrderValueChange Percentage change in average order value
 */
data class ComparisonMetrics(
    val currentPeriod: SalesSummary,
    val previousPeriod: SalesSummary,
    val salesChange: BigDecimal?,
    val ordersChange: BigDecimal?,
    val avgOrderValueChange: BigDecimal?
) {
    /**
     * Comparison entry for a specific metric
     */
    data class ComparisonEntry(
        val currentValue: BigDecimal,
        val previousValue: BigDecimal,
        val changePercentage: BigDecimal,
        val trend: Trend
    ) {
        fun formatChange(): String {
            val sign = if (changePercentage >= BigDecimal.ZERO) "+" else ""
            return "$sign${changePercentage.setScale(1, RoundingMode.HALF_UP)}%"
        }
    }

    enum class Trend {
        UP,      // Positive growth
        DOWN,    // Decline
        FLAT     // No change (within ±0.1%)
    }

    companion object {
        /**
         * Calculate comparison metrics from current and previous summaries
         */
        fun from(current: SalesSummary, previous: SalesSummary): ComparisonMetrics {
            return ComparisonMetrics(
                currentPeriod = current,
                previousPeriod = previous,
                salesChange = calculatePercentageChange(previous.totalSales, current.totalSales),
                ordersChange = calculatePercentageChange(
                    BigDecimal(previous.totalOrders),
                    BigDecimal(current.totalOrders)
                ),
                avgOrderValueChange = calculatePercentageChange(
                    previous.averageOrderValue,
                    current.averageOrderValue
                )
            )
        }

        /**
         * Calculate percentage change between two values
         * Formula: ((current - previous) / previous) * 100
         */
        private fun calculatePercentageChange(previous: BigDecimal, current: BigDecimal): BigDecimal? {
            // A centavos: si todo se devolvió, el SERVIDOR suma con decimales de JavaScript y manda 7.1e-15 en vez de 0.
            if (previous.setScale(2, RoundingMode.HALF_UP).signum() <= 0) return null

            val difference = current - previous
            return (difference.divide(previous, 4, RoundingMode.HALF_UP) * BigDecimal(100))
                .setScale(2, RoundingMode.HALF_UP)
        }
    }

    /**
     * Get trend for a given percentage change
     */
    private fun getTrend(change: BigDecimal): Trend {
        return when {
            change > BigDecimal(0.1) -> Trend.UP
            change < BigDecimal(-0.1) -> Trend.DOWN
            else -> Trend.FLAT
        }
    }

    private fun entry(current: BigDecimal, previous: BigDecimal, change: BigDecimal?): ComparisonEntry? =
        change?.let { ComparisonEntry(current, previous, it, getTrend(it)) }

    fun getSalesComparison(): ComparisonEntry? =
        entry(currentPeriod.totalSales, previousPeriod.totalSales, salesChange)

    fun getOrdersComparison(): ComparisonEntry? =
        entry(BigDecimal(currentPeriod.totalOrders), BigDecimal(previousPeriod.totalOrders), ordersChange)

    fun getAvgOrderValueComparison(): ComparisonEntry? =
        entry(currentPeriod.averageOrderValue, previousPeriod.averageOrderValue, avgOrderValueChange)
}
