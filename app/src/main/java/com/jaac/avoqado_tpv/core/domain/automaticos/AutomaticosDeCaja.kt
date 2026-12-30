package com.jaac.avoqado_tpv.core.domain.automaticos

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** La fecha ISO del SERVIDOR, o `null` si no se puede leer. */
internal fun instanteIso(iso: String): Instant? = runCatching { Instant.parse(iso) }.getOrNull()

/** Qué descuento automático toca (hz:2eb4740a:D13). Pura: la hora y la zona del negocio llegan de fuera. */
object AutomaticosDeCaja {

    private val elMejorPrimero = compareByDescending<ReglaAutomatica> { it.priority }.thenByDescending { it.value }.thenBy { it.id }

    /** La única regla que entra en ese producto, o `null`: mayor `priority`, luego mayor %, luego `id` menor. */
    fun elegir(reglas: List<ReglaAutomatica>, productId: String, categoryId: String?, instante: Instant, zona: ZoneId): ReglaAutomatica? =
        reglas.filter { cubre(it, productId, categoryId) && vigente(it, instante, zona) }.minWithOrNull(elMejorPrimero)

    /** Lista vacía = todos. Un alcance que esta versión no conoce no se pone solo: precio completo. */
    private fun cubre(regla: ReglaAutomatica, productId: String, categoryId: String?): Boolean = when (regla.scope) {
        "ITEM" -> regla.productIds.isEmpty() || productId in regla.productIds
        "CATEGORY" -> regla.categoryIds.isEmpty() || categoryId in regla.categoryIds
        else -> false
    }

    /** `validFrom ≤ instante ≤ validUntil` (una fecha ilegible = no aplica) y su ventana de días y horas. */
    internal fun vigente(regla: ReglaAutomatica, instante: Instant, zona: ZoneId): Boolean {
        if (regla.validFrom != null && instanteIso(regla.validFrom)?.let { it <= instante } != true) return false
        if (regla.validUntil != null && instanteIso(regla.validUntil)?.let { instante <= it } != true) return false
        return enSuVentana(regla.daysOfWeek, regla.timeFrom, regla.timeUntil, instante.atZone(zona))
    }

    /**
     * Igual que `isWithinVenueSchedule` del SERVIDOR (tabla `ventanaDeDescuento.json`): días 0 = domingo, el minuto final cuenta completo,
     * la que cruza la medianoche es del día que la abrió y con una sola hora manda sólo el día.
     */
    internal fun enSuVentana(dias: List<Int>, desde: String?, hasta: String?, local: ZonedDateTime): Boolean {
        val hoy = local.dayOfWeek.value % 7
        fun marcado(dia: Int) = dias.isEmpty() || dia in dias
        if (desde.isNullOrEmpty() || hasta.isNullOrEmpty()) return marcado(hoy)
        val hora = "${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
        return when {
            desde <= hasta -> marcado(hoy) && hora >= desde && hora <= hasta
            hora >= desde -> marcado(hoy)
            hora <= hasta -> marcado((hoy + 6) % 7)
            else -> false
        }
    }
}
