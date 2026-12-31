package com.jaac.avoqado_tpv.core.domain.automaticos

import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import java.time.Instant
import javax.inject.Inject

/**
 * Un producto ya agregado, para volver a decidir su descuento (hz:2eb4740a:D14). [precioCents] es el de una pieza sin extras y [baseCents], el
 * del renglón completo con ellos. [agregadoEn] = [PonAutomaticos.horaDeAgregar] de entonces.
 */
data class Agregado(
    val productId: String,
    val categoryId: String?,
    val precioCents: Long,
    val catalogAt: String?,
    val agregadoEn: String?,
    val baseCents: Long,
    val piezas: Int,
)

/** El descuento de un renglón, si se le dio «Quitar» y los [quitadas] que ya no trae y no le vuelven solos. */
data class Decidido(val automatico: AutomaticoDelRenglon?, val quitado: Boolean, val quitadas: Set<String>)

/**
 * Qué descuento se le pone solo a un producto (hz:2eb4740a:D13), con la hora del SERVIDOR y la zona del negocio: al agregarlo y, si cambia el
 * cliente, otra vez (D14). Lo usan igual Cobrar y Mesas. `null` = precio completo: sin reglas, ninguna en su horario, o las de otro negocio.
 */
class PonAutomaticos @Inject constructor(
    private val reglasDeCaja: ReglasDeCaja,
    private val secureStorage: SecureStorage,
) {
    /**
     * [precioCents] es el de una pieza sin extras. [catalogAt] es el de la bajada de ese producto: usa las reglas de esa misma o, sin
     * pareja (el escáner), las de la más nueva. [grupoId] es el grupo del cliente de la venta; `null` = sin cliente, o sin grupo.
     */
    fun para(productId: String, categoryId: String?, precioCents: Long, catalogAt: String?, grupoId: String?): AutomaticoDelRenglon? =
        laQueToca(productId, categoryId, precioCents, catalogAt, hora = null, grupoId, quitadas = emptySet())

    /** La hora del SERVIDOR ahora: se guarda en todo renglón que se agrega, lleve o no descuento. Sin ninguna bajada, la del aparato. */
    fun horaDeAgregar(): String = ahora().toString()

    /** hz:2eb4740a:D14: ¿el negocio tiene alguno para un grupo? Casi ninguno: sin él, Mesas no pregunta de quién es la cuenta al abrir el menú. */
    fun hayDeGrupo(): Boolean = reglasDeCaja.bajadas.any { bajada -> bajada.reglas.any { it.customerGroupId != null } }

    /**
     * hz:2eb4740a:D14: lo que le queda a un renglón cuando el cliente pasa a ser de [grupoId] (`null` = sin cliente, o sin grupo). El de OTRO
     * grupo se va con su cliente y entra el que le toca; el de este grupo entra sólo si rebaja MÁS que el que trae; lo demás no se mueve.
     */
    fun alCambiarDeCliente(que: Agregado, hoy: Decidido, grupoId: String?): Decidido {
        val trae = hoy.automatico
        if (trae?.grupoId == grupoId) return hoy
        val quitadas = hoy.quitadas + listOfNotNull(trae?.id?.takeIf { hoy.quitado })
        val hora = listOfNotNull(que.agregadoEn, trae?.agregadoEn).firstNotNullOfOrNull(::instanteIso)
        val gana = laQueToca(que.productId, que.categoryId, que.precioCents, que.catalogAt, hora, grupoId, quitadas)
        val rebajaHoy = trae?.takeUnless { hoy.quitado }?.rebajaCents(que.baseCents, que.piezas) ?: 0L
        val deOtroGrupo = trae?.grupoId != null
        return when {
            deOtroGrupo && !hoy.quitado -> Decidido(gana, false, quitadas)
            gana?.grupoId != null && gana.rebajaCents(que.baseCents, que.piezas) > rebajaHoy -> Decidido(gana, false, quitadas)
            deOtroGrupo -> Decidido(null, false, quitadas) // sin «Volver a poner» el de alguien que ya no está
            else -> hoy
        }
    }

    /** [hora] = a qué hora decidir; `null` = ahora. Es también la que lleva el que entra: con ella lo comprueba el SERVIDOR. */
    private fun laQueToca(
        productId: String, categoryId: String?, precioCents: Long, catalogAt: String?, hora: Instant?, grupoId: String?, quitadas: Set<String>,
    ): AutomaticoDelRenglon? {
        val bajadas = reglasDeCaja.bajadas
        val suya = bajadas.find { it.catalogAt == catalogAt } ?: bajadas.firstOrNull() ?: return null
        // Lo primero, si hay reglas: casi ningún negocio tiene, y leer lo cifrado cuesta en cada toque.
        if (suya.reglas.isEmpty() || suya.venueId != secureStorage.getVenueId()) return null
        val cuando = hora ?: ahora()
        val reglas = suya.reglas.filter { it.id !in quitadas }
        return AutomaticosDeCaja.elegir(reglas, productId, categoryId, precioCents, cuando, VenueTimeZone.get(secureStorage), grupoId)
            ?.let { AutomaticoDelRenglon(it.id, it.name, it.porCiento ?: 0.0, it.firma, cuando.toString(), it.montoCents, it.customerGroupId) }
    }

    private fun ahora(): Instant {
        val marca = reglasDeCaja.marcaDeSalida()
        val nueva = reglasDeCaja.bajadas.firstOrNull() ?: return Instant.ofEpochMilli(marca.reloj)
        return horaDelServidor(nueva, marca.arranque, marca.transcurrido, marca.reloj)
    }
}
