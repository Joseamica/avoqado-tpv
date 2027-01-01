package com.jaac.avoqado_tpv.core.domain.automaticos

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** La fecha ISO del SERVIDOR, o `null` si no se puede leer. */
internal fun instanteIso(iso: String): Instant? = runCatching { Instant.parse(iso) }.getOrNull()

/** Qué descuento automático toca (hz:2eb4740a:D13). Pura: la hora y la zona del negocio llegan de fuera. */
object AutomaticosDeCaja {

    /**
     * La única regla que entra en ese producto, o `null`: mayor `priority`, luego la que más le rebaja a UNA pieza de [precioCents] (su
     * precio sin extras), luego `id` menor. Las de un grupo compiten sólo si [grupoId], el del cliente de la venta, es el suyo.
     */
    fun elegir(
        reglas: List<ReglaAutomatica>, productId: String, categoryId: String?, precioCents: Long, instante: Instant, zona: ZoneId, grupoId: String?,
    ): ReglaAutomatica? = reglas
        .filter { (it.customerGroupId == null || it.customerGroupId == grupoId) && cubre(it, productId, categoryId) && vigente(it, instante, zona) }
        .minWithOrNull(compareByDescending<ReglaAutomatica> { it.priority }.thenByDescending { it.fuerza(precioCents) }.thenBy { it.id })

    /** La rebaja a una pieza en diezmilésimas de centavo: así un % y un monto se comparan enteros. Un precio de $0 cuenta como 1 centavo. */
    private fun ReglaAutomatica.fuerza(precioCents: Long): Long {
        val precio = precioCents.coerceAtLeast(1)
        return if (montoCents != null) minOf(montoCents.toLong(), precio) * 10_000 else precio * Math.round((porCiento ?: 0.0) * 100)
    }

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
