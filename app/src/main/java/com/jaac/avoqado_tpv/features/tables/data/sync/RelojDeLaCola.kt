package com.jaac.avoqado_tpv.features.tables.data.sync

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:80ad6cb1:D2 (paso C): el reloj de las dos colas de cobros de esta terminal: la de Mesas ([SyncOutbox]) y la de pagos de la
 * pantalla de tarjeta (`PaymentQueueRepositoryImpl`, con ids [idDePago]). Cada lectura de una cuenta toma un [sello] justo antes de
 * pedirla; cada cola marca con [alEntrar] lo que entra (después de escribirlo) y con [alSalir] lo que sale (ANTES de escribir su
 * acuse). Con eso, para la foto que salió con el sello `s`, un efectivo confirmado con marca `≥ s` pudo no estar en ella; uno con
 * marca `< s` (o sin marca: se confirmó en otro proceso, antes de cualquier lectura de éste) ya estaba en el SERVIDOR cuando se pidió.
 * La marca la pone quien saca el efectivo de la cola, no quien alcanza a verlo pendiente: lo que sube entre dos miradas también
 * queda marcado (Codex b-r7 #1). Cada marca recuerda las cuentas que nombra su intención (`null`: no se sabe, toca a todas), para que
 * lo de otra mesa no frene la tarjeta de ésta (Codex c-r2 #2).
 */
@Singleton
class RelojDeLaCola @Inject constructor() {
    private val reloj = AtomicLong()

    // ponytail: las dos marcas viven en memoria (se vacían al reiniciar la app, y eso es correcto: ver arriba) y crecen con cada
    // intención que entra o sale de la cola en el día; podar las menores que el sello de la cuenta más vieja en pantalla si algún día pesa.
    private val salidas = ConcurrentHashMap<String, Long>()

    private class Cambio(val marca: Long, val cuentas: Set<String>?)

    /** La marca del último cambio (entró o salió) de cada intención, con las cuentas que nombra. */
    private val cambios = ConcurrentHashMap<String, Cambio>()

    /** El sello de una lectura que está por salir. */
    fun sello(): Long = reloj.incrementAndGet()

    /** La intención [intentId] sale de la cola (acuse o rechazo). La marca sólo avanza. */
    fun alSalir(intentId: String, cuentas: Set<String>? = null) {
        val ahora = reloj.get()
        salidas.merge(intentId, ahora, ::maxOf)
        anotar(intentId, ahora, cuentas)
    }

    /**
     * La intención [intentId] entra a la cola. Se marca DESPUÉS de escribirla (Codex c-r2 #1): una lectura sellada antes de esa marca
     * pudo no verla, y la marca se lo dice a la tarjeta; una sellada después ya la ve escrita.
     */
    fun alEntrar(intentId: String, cuentas: Set<String>? = null) = anotar(intentId, reloj.get(), cuentas)

    private fun anotar(id: String, marca: Long, cuentas: Set<String>?) {
        cambios.merge(id, Cambio(marca, cuentas)) { antes, nuevo ->
            Cambio(maxOf(antes.marca, nuevo.marca), if (antes.cuentas == null || nuevo.cuentas == null) null else antes.cuentas + nuevo.cuentas)
        }
    }

    /**
     * ¿La cola cambió (entró o salió algo de [cuentas]) desde que salió la lectura con el sello [desde]? Codex c-r1 #1. [salvo]: las
     * intenciones que quien pregunta ya cuenta en su pantalla (su propio cobro en efectivo). [cuentas] vacío: cualquier cuenta.
     */
    fun cambioDesde(desde: Long, salvo: Set<String> = emptySet(), cuentas: Set<String> = emptySet()): Boolean =
        cambios.any { (id, c) ->
            c.marca >= desde && id !in salvo && (cuentas.isEmpty() || c.cuentas == null || c.cuentas.any { it in cuentas })
        }

    /** Las intenciones que salieron de la cola cuando ya había salido la lectura con el sello [desde]. */
    fun salidasDesde(desde: Long): Set<String> = salidas.filterValues { it >= desde }.keys

    companion object {
        /** El id en este reloj de la fila [queueId] de la cola de pagos de la pantalla de tarjeta (`pending_payments`). */
        fun idDePago(queueId: Long): String = "pago:$queueId"

        /**
         * Todos los textos de [jsons] (a cualquier profundidad): las cuentas que nombra una intención, como las busca la cola. `null` si
         * alguno no se puede leer (no se sabe qué nombra: toca a todas).
         */
        fun textosDe(vararg jsons: String?): Set<String>? {
            val textos = mutableSetOf<String>()
            fun juntar(e: JsonElement) {
                when {
                    e.isJsonPrimitive -> if (e.asJsonPrimitive.isString) textos.add(e.asString)
                    e.isJsonObject -> e.asJsonObject.entrySet().forEach { juntar(it.value) }
                    e.isJsonArray -> e.asJsonArray.forEach(::juntar)
                }
            }
            for (json in jsons.filterNotNull()) juntar(runCatching { JsonParser.parseString(json) }.getOrNull() ?: return null)
            return textos
        }
    }
}
