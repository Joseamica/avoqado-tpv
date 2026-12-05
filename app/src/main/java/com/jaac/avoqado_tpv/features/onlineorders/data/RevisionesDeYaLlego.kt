package com.jaac.avoqado_tpv.features.onlineorders.data

import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import javax.inject.Inject
import javax.inject.Singleton

/**
 * «Ya llegó» que no se pudo confirmar: lo que «Revisar» vuelve a mandar (el MISMO guardado con el MISMO cuerpo). Vive con la app, no con
 * «Pedidos por pagar»: salir de la pantalla o tocar «Entendido» no lo pierde. Se borra cuando el SERVIDOR contesta algo definitivo o el
 * cobro de la cuenta sí se abrió. ponytail: en memoria; si la app muere se pierde, y la lista (el guardado o su folio) dice dónde quedó.
 */
@Singleton
class RevisionesDeYaLlego @Inject constructor() {
    data class Pendiente(val venueId: String, val guardado: Guardado, val totalAceptado: String?, val quitar: List<String>?)

    private val porGuardado = LinkedHashMap<String, Pendiente>()

    @Synchronized fun guardar(p: Pendiente) {
        porGuardado.remove(p.guardado.guardadoId)
        porGuardado[p.guardado.guardadoId] = p
    }

    @Synchronized fun quitar(guardadoId: String) {
        porGuardado.remove(guardadoId)
    }

    @Synchronized fun de(guardadoId: String): Pendiente? = porGuardado[guardadoId]

    /** La más reciente de este negocio (la que se vuelve a enseñar al regresar a la pantalla). */
    @Synchronized fun ultima(venueId: String): Pendiente? = porGuardado.values.lastOrNull { it.venueId == venueId }
}
