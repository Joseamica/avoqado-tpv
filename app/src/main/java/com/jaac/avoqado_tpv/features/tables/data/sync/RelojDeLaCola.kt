package com.jaac.avoqado_tpv.features.tables.data.sync

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * hz:80ad6cb1:D2 (paso C): el reloj de la cola de Mesas. Cada lectura de una cuenta toma un [sello] justo antes de pedirla, y el
 * único escritor de acuses ([SyncOutbox]) marca con [alSalir] cada intención que sale de la cola, ANTES de escribir su acuse. Con
 * eso, para la foto que salió con el sello `s`, un efectivo confirmado con marca `≥ s` pudo no estar en ella; uno con marca `< s`
 * (o sin marca: se confirmó en otro proceso, antes de cualquier lectura de éste) ya estaba en el SERVIDOR cuando se pidió.
 * La marca la pone quien saca el efectivo de la cola, no quien alcanza a verlo pendiente: lo que sube entre dos miradas también
 * queda marcado (Codex b-r7 #1).
 */
class RelojDeLaCola {
    private val reloj = AtomicLong()

    // ponytail: las dos marcas viven en memoria (se vacían al reiniciar la app, y eso es correcto: ver arriba) y crecen con cada
    // intención que entra o sale de la cola en el día; podar las menores que el sello de la cuenta más vieja en pantalla si algún día pesa.
    private val salidas = ConcurrentHashMap<String, Long>()

    /** La marca del último cambio (entró o salió) de cada intención. */
    private val cambios = ConcurrentHashMap<String, Long>()

    /** El sello de una lectura que está por salir. */
    fun sello(): Long = reloj.incrementAndGet()

    /** La intención [intentId] sale de la cola (acuse o rechazo). La marca sólo avanza. */
    fun alSalir(intentId: String) {
        val ahora = reloj.get()
        salidas.merge(intentId, ahora, ::maxOf)
        cambios.merge(intentId, ahora, ::maxOf)
    }

    /** La intención [intentId] entra a la cola ([SyncOutbox.enqueue], antes de escribirla). */
    fun alEntrar(intentId: String) {
        cambios.merge(intentId, reloj.get(), ::maxOf)
    }

    /**
     * ¿La cola cambió (entró o salió algo) desde que salió la lectura con el sello [desde]? Codex c-r1 #1. [salvo]: las intenciones que
     * quien pregunta ya cuenta en su pantalla (su propio cobro en efectivo).
     */
    fun cambioDesde(desde: Long, salvo: Set<String> = emptySet()): Boolean = cambios.any { (id, marca) -> marca >= desde && id !in salvo }

    /** Las intenciones que salieron de la cola cuando ya había salido la lectura con el sello [desde]. */
    fun salidasDesde(desde: Long): Set<String> = salidas.filterValues { it >= desde }.keys
}
