package com.jaac.avoqado_tpv.features.tables.domain

import android.os.SystemClock
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.TableTimeColors
import java.time.Instant

/** hz:d9cc7052:D2: cómo se pinta una mesa ocupada según lo que lleva abierta. Misma regla que avoqado-android (`ColoresPorTiempo.kt`). */
enum class NivelDeEspera { NORMAL, NARANJA, ROJO }

/** Lo que lleva abierta la mesa y su color: el texto y el color salen del mismo número. */
data class EsperaDeMesa(val minutos: Int, val nivel: NivelDeEspera) {
    /** «52 min», «1 h 35» y, pasado un día, «4 d 20 h»: una mesa que nadie cerró en días se nota. */
    val texto: String
        get() = when {
            minutos < 60 -> "$minutos min"
            minutos < 24 * 60 -> "${minutos / 60} h ${(minutos % 60).toString().padStart(2, '0')}"
            else -> "${minutos / (24 * 60)} d ${minutos / 60 % 24} h"
        }
}

/** Con qué minutos y con qué hora se pinta el plano. [ajuste] `null` = SERVIDOR viejo: se ve el tiempo, sin naranja ni rojo. */
data class TiempoEnMesa(
    val ajuste: TableTimeColors? = null,
    /** El turno de la petición que trajo [ajuste]: una respuesta pedida antes y que llega después no lo reemplaza. */
    val turno: Long = 0L,
    /** Qué hora tenía el SERVIDOR cuando se encendió esta terminal: así avanza sola y cambiarle la hora al aparato no mueve los colores. */
    val encendidaEnMs: Long? = null,
) {
    /** La hora del SERVIDOR; la de la terminal sólo si ninguna respuesta la ha traído. */
    fun horaMs(): Long = encendidaEnMs?.let { it + SystemClock.elapsedRealtime() } ?: System.currentTimeMillis()
}

/** Lo que lleva la cuenta abierta MÁS VIEJA de la mesa a las [horaMs]. `null` = sin cuenta o sin una hora legible. */
fun DiningTable.espera(ajuste: TableTimeColors?, horaMs: Long): EsperaDeMesa? =
    openChecks.mapNotNull { it.espera(ajuste, horaMs) }.maxByOrNull { it.minutos }

/** Lo que lleva abierta UNA cuenta a las [horaMs]. `null` = sin una hora legible. Límites inclusivos. */
fun OpenCheckSummary.espera(ajuste: TableTimeColors?, horaMs: Long): EsperaDeMesa? {
    val desde = runCatching { Instant.parse(createdAt).toEpochMilli() }.getOrNull() ?: return null
    val minutos = ((horaMs - desde).coerceAtLeast(0L) / 60_000L).toInt()
    val nivel = when {
        ajuste == null || !ajuste.enabled -> NivelDeEspera.NORMAL
        minutos >= ajuste.redMinutes -> NivelDeEspera.ROJO
        minutos >= ajuste.orangeMinutes -> NivelDeEspera.NARANJA
        else -> NivelDeEspera.NORMAL
    }
    return EsperaDeMesa(minutos, nivel)
}
