package com.jaac.avoqado_tpv.features.tables.domain

import com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant

/*
 * «Se cobra el precio que vio el cliente» en Mesas (founder, 17-oct; hz:nube0000:na9926fa): la ronda dice qué precio mostró la terminal y
 * de qué hora era su menú; el SERVIDOR cobra el más bajo entre ése, si fue real en las últimas 72 h, y el de hoy. Nunca rechaza la ronda.
 */

/** El aviso al mesero, con las palabras de la tableta: un renglón por producto (o extra suyo) y precio. `null` = nada que decir. */
fun avisoDeCambioDePrecio(cambios: List<CambioDePrecio>): String? =
    cambios.distinctBy { Triple(it.productId, it.modifierId, it.unitPriceCents) }.mapNotNull { c ->
        val cobrado = c.unitPriceCents ?: return@mapNotNull null
        val nombre = c.productName?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val verbo = if (cobrado < (c.displayedUnitPriceCents ?: cobrado)) "bajó" else "cambió"
        // El SERVIDOR no manda el nombre del extra: se nombra por su producto.
        val quien = if (c.modifierId != null) "Un extra de $nombre" else nombre
        "$quien $verbo de precio: ahora cuesta ${pesos(BigDecimal.valueOf(cobrado, 2))}."
    }.joinToString("\n").ifEmpty { null }

/** «Cobrar» con internet (hz:2790c379:D3): el SERVIDOR no creó la venta porque estos precios ya no son los que mostró la terminal. */
class PreciosCambiaronException(val cambios: List<CambioDePrecio>) : Exception("El precio de algunos productos cambió.")

internal fun BigDecimal.enCentavos(): Int = movePointRight(2).setScale(0, RoundingMode.HALF_UP).toInt()

/** El precio que elige el descuento automático: el catálogo admite hasta $99,999,999.99 y en 32 bits caben $21,474,836.47. */
internal fun BigDecimal.enCentavosLong(): Long = movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()

/** ¿Un precio del menú de [antes] todavía vale para el SERVIDOR al llegar el de [ahora]? Las dos horas las puso él: no cuenta el reloj de la terminal. */
internal fun sigueContando(antes: String?, ahora: String?): Boolean = runCatching {
    Duration.between(Instant.parse(antes!!), Instant.parse(ahora!!)) <= VENTANA_DEL_MENU
}.getOrDefault(false)

/** La misma ventana del SERVIDOR (`VENTANA_DEL_CATALOGO_MS`). */
private val VENTANA_DEL_MENU = Duration.ofHours(72)
