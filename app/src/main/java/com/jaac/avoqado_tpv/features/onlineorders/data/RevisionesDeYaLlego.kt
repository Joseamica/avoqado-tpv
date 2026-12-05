package com.jaac.avoqado_tpv.features.onlineorders.data

import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import javax.inject.Inject
import javax.inject.Singleton

/**
 * «Ya llegó» que no se pudo confirmar: el guardado que «Revisar» vuelve a mandar, y el último total que la caja confirmó para cada
 * guardado (el cuerpo que mandan su «Ya llegó» y su «Revisar»). Vive con la app, no con «Pedidos por pagar»: salir de la pantalla o
 * tocar «Entendido» no lo pierde. El pendiente se borra cuando el SERVIDOR contesta algo definitivo; el cuerpo, cuando la cuenta ya
 * existe y se sabe dónde quedó. ponytail: en memoria; si la app muere se pierde, y la lista (el guardado o su folio) dice dónde quedó.
 */
@Singleton
class RevisionesDeYaLlego @Inject constructor() {
    data class Pendiente(val venueId: String, val guardado: Guardado)

    /** «Cobrar $90.00» del diálogo «Cambió desde la noche»: el total tal cual lo mandó el SERVIDOR y lo que se quita. */
    data class Cuerpo(val totalAceptado: String, val quitar: List<String>)

    private val porGuardado = LinkedHashMap<String, Pendiente>()
    private val cuerpos = HashMap<String, Cuerpo>()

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

    @Synchronized fun confirmar(guardadoId: String, cuerpo: Cuerpo) {
        cuerpos[guardadoId] = cuerpo
    }

    @Synchronized fun cuerpo(guardadoId: String): Cuerpo? = cuerpos[guardadoId]

    /** La cuenta ya existe y se sabe dónde quedó: ni «Revisar» ni el cuerpo confirmado hacen falta. */
    @Synchronized fun olvidar(guardadoId: String) {
        porGuardado.remove(guardadoId)
        cuerpos.remove(guardadoId)
    }
}
