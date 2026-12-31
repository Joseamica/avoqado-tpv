package com.jaac.avoqado_tpv.core.domain.automaticos

import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import javax.inject.Inject

/**
 * Qué descuento se le pone solo AHORA a un producto (hz:2eb4740a:D13), con la hora del SERVIDOR y la zona del negocio. Lo usan igual Cobrar
 * y Mesas. `null` = precio completo: sin reglas, ninguna en su horario, o las de otro negocio.
 */
class PonAutomaticos @Inject constructor(
    private val reglasDeCaja: ReglasDeCaja,
    private val secureStorage: SecureStorage,
) {
    /**
     * [precioCents] es el de una pieza sin extras. [catalogAt] es el de la bajada de ese producto: usa las reglas de esa misma o, sin
     * pareja (el escáner), las de la más nueva.
     */
    fun para(productId: String, categoryId: String?, precioCents: Long, catalogAt: String?): AutomaticoDelRenglon? {
        val bajadas = reglasDeCaja.bajadas
        val nueva = bajadas.firstOrNull() ?: return null
        val suya = bajadas.find { it.catalogAt == catalogAt } ?: nueva
        // Lo primero, si hay reglas: casi ningún negocio tiene, y leer lo cifrado cuesta en cada toque.
        if (suya.reglas.isEmpty() || suya.venueId != secureStorage.getVenueId()) return null
        val ahora = reglasDeCaja.marcaDeSalida()
        val hora = horaDelServidor(nueva, ahora.arranque, ahora.transcurrido, ahora.reloj)
        return AutomaticosDeCaja.elegir(suya.reglas, productId, categoryId, precioCents, hora, VenueTimeZone.get(secureStorage))
            ?.let { AutomaticoDelRenglon(it.id, it.name, it.value ?: 0.0, it.firma, hora.toString(), it.montoCents) }
    }
}
