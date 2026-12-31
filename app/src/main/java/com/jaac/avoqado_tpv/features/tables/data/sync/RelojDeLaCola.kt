package com.jaac.avoqado_tpv.features.tables.data.sync

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * hz:80ad6cb1:D2 (paso C): lo que las dos colas de cobros de esta terminal (la de Mesas, [SyncOutbox], y la de la pantalla de tarjeta,
 * `PaymentQueueRepositoryImpl`, con ids [idDePago]) le cuentan a quien cobra o enseña una cuenta:
 * - [escribiendo]: las escrituras que están ocurriendo AHORA, con las cuentas que tocan. Quien va a cobrar una cuenta espera a que
 *   terminen las de ESA cuenta ([esperarEscrituras]) antes de revisar la cola: una fila a medio escribir todavía no se ve, y su cobro
 *   tampoco está en el SERVIDOR (Codex c-r3 #1). Lo de otra mesa no lo hace esperar (Codex c-plan-b #6).
 * - [sello]/[alSalir]/[salidasDesde]: para el renglón «Efectivo por confirmar». Una lectura de la cuenta toma un sello justo antes de
 *   pedirla; un efectivo que salió de la cola (acuse) con marca `≥` ese sello pudo no estar en ella. Sólo enseña: la tarjeta pregunta al
 *   tocarla (dirección B, founder 13-dic).
 * - [nacioCon]/[llaveDe]: con qué llave nació una cuenta separada, para encontrar aquí lo suyo mientras su acuse no llega.
 */
@Singleton
class RelojDeLaCola @Inject constructor() {
    private val reloj = AtomicLong()

    /** La hora de este aparato (epoch ms) con la que [SyncOutbox.enqueue] fecha y numera cada intención. Las pruebas la cambian. */
    var ahora: () -> Long = System::currentTimeMillis

    // ponytail: vive en memoria (se vacía al reiniciar la app, y eso es correcto: el sello también) y crece con cada intención que sale
    // de la cola en el día; podar las menores que el sello de la cuenta más vieja en pantalla si algún día pesa.
    private val salidas = ConcurrentHashMap<String, Long>()

    private val llaves = ConcurrentHashMap<String, String>()

    /** Cada escritura en curso con las cuentas que toca; `null` = no se sabe cuáles (espera quien sea). */
    private val enCurso = MutableStateFlow<Map<Any, Set<String>?>>(emptyMap())

    /** El sello de una lectura que está por salir. */
    fun sello(): Long = reloj.incrementAndGet()

    /** La intención [intentId] sale de la cola (acuse o rechazo), ANTES de escribirlo. La marca sólo avanza. */
    fun alSalir(intentId: String) {
        salidas.merge(intentId, reloj.get(), ::maxOf)
    }

    /** Las intenciones que salieron de la cola cuando ya había salido la lectura con el sello [desde]. */
    fun salidasDesde(desde: Long): Set<String> = salidas.filterValues { it >= desde }.keys

    /**
     * hz:14c40593:D5: el SERVIDOR dice, al leer la cuenta [orderId], que se separó con esa [llave]. Si la separó esta terminal y se perdió la
     * respuesta, lo que ya se cobró en ella sigue en la cola a nombre de la llave. Sólo sirve para preguntarle a la cola: confirmarla es cosa
     * del acuse. En memoria basta: nadie cobra una cuenta sin leerla antes.
     */
    fun nacioCon(orderId: String, llave: String) {
        llaves[orderId] = llave
    }

    fun llaveDe(orderId: String): String? = llaves[orderId]

    /**
     * Corre [escritura] (el alta de un cobro o de un cambio en una cola, con su transacción completa) contada como escritura en curso de
     * [cuentas] (los ids de cuenta que nombra; `null` si no se saben).
     */
    suspend fun <T> escribiendo(cuentas: Set<String>?, escritura: suspend () -> T): T {
        val esta = Any()
        enCurso.update { it + (esta to cuentas) }
        try {
            return escritura()
        } finally {
            enCurso.update { it - esta }
        }
    }

    /** `true` cuando ya no hay escrituras en curso de [cuentas] (ni de cuentas sin saber); `false` si en [topeMs] no terminaron. */
    suspend fun esperarEscrituras(cuentas: Collection<String>, topeMs: Long = ESPERA_DE_ESCRITURAS_MS): Boolean {
        fun libre(vivas: Map<Any, Set<String>?>) = vivas.values.none { it == null || it.any(cuentas::contains) }
        // Sin escrituras de esa cuenta no se espera nada (y `withTimeoutOrNull` con tope ≤ 0 ni siquiera revisaría).
        return libre(enCurso.value) || withTimeoutOrNull(topeMs) { enCurso.first(::libre) } != null
    }

    companion object {
        /** Una escritura dura milisegundos; ésta sólo se pasa si Room o el candado de la caja se atoran. */
        const val ESPERA_DE_ESCRITURAS_MS = 5_000L

        /** El id en este reloj de la fila [queueId] de la cola de pagos de la pantalla de tarjeta (`pending_payments`). */
        fun idDePago(queueId: Long): String = "pago:$queueId"

        /** `true` si [id] es de la cola de pagos ([idDePago]), no de la de Mesas. */
        fun esDePago(id: String): Boolean = id.startsWith("pago:")
    }
}
