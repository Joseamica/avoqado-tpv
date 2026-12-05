package com.jaac.avoqado_tpv.features.payment.data.processor.angelpay

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Singleton

/**
 * Singleton holder for in-flight payment state. `AngelPayPaymentViewModel`
 * writes (`setCharging(true)` around its Charging state, `setCharging(false)`
 * on completion/error). [AngelPayMerchantRepository] reads via the
 * [PaymentStateProvider] interface.
 *
 * AtomicBoolean is sufficient — no need for a coroutine-aware StateFlow
 * because the reader (Mutex-guarded switch path) only needs a current snapshot.
 */
@Singleton
class PaymentStateHolder @Inject constructor() : PaymentStateProvider {
    private val charging = AtomicBoolean(false)
    /**
     * 🔴 29-sep-2026: también una DEVOLUCIÓN hablando con AngelPay cuenta como «cobrando» para quien lo lee (no cambiar de
     * sesión ni de comercio a media llamada, el heartbeat, un segundo pedido de devolución). La devolución NO escribe
     * [charging]: si lo soltara al terminar, podía dejar sin protección a una venta que arrancó después (auditoría del 29-sep).
     */
    override fun isCharging(): Boolean = charging.get() || isRefundInFlight() || cobroSinPantallaEnCurso(System.nanoTime())
    // D20: la ventana del dinero de la PAX (abre al ir al banco) retiene la salida al PIN; la de la NEXGO abre ANTES de lanzar el
    // SDK, sin tarjeta todavía, así que la NEXGO la abre con `retieneLaSalida = false` y retiene por sus estados.
    private val chargingRetiene = AtomicBoolean(false)
    fun setCharging(value: Boolean, retieneLaSalida: Boolean = true) {
        charging.set(value)
        chargingRetiene.set(value && retieneLaSalida)
        recalcularRetencion()
    }

    // Non-resolved (working) AngelPay screen state — see [PaymentStateProvider.isChargeAttemptActive].
    // Published by AngelPayPaymentViewModel from its own state stream (single funnel).
    private val chargeAttemptActive = AtomicBoolean(false)
    override fun isChargeAttemptActive(): Boolean = chargeAttemptActive.get()
    fun setChargeAttemptActive(value: Boolean) { chargeAttemptActive.set(value) }

    // 🔴 D666 (21-nov): al MORIR, una pantalla de cobro (PAX) sólo apaga estas banderas si no hay otra VIVA que naciera después.
    // Una pantalla muere (`onCleared`) ~700 ms después de salir, cuando termina la animación de la navegación; en ese rato otra
    // pantalla de cobro ya pudo encender las suyas, y apagarlas le quitaba la protección a esa venta. «Viva», no «la última que
    // nació»: si la nueva ya murió, la vieja que muere después sí apaga (si no, una bandera encendida quedaría pegada).
    private var ultimaPantallaDeCobro = 0L
    private val pantallasDeCobroVivas = HashSet<Long>()

    /** La pantalla de cobro que nace se anota; devuelve su número. */
    @Synchronized
    fun entraPantallaDeCobro(): Long = (++ultimaPantallaDeCobro).also { pantallasDeCobroVivas.add(it) }

    /** Al morir la pantalla [pantalla]: apaga las banderas sólo si no queda viva otra que naciera después. `true` si las apagó. */
    @Synchronized
    fun salePantallaDeCobro(pantalla: Long, soltarVentanaDelDinero: Boolean): Boolean {
        pantallasDeCobroVivas.remove(pantalla)
        resultadoALaVista.remove(pantalla)
        return soltarBanderasDe(pantalla, soltarVentanaDelDinero).also { recalcularRetencion() }
    }

    /**
     * La pantalla [pantalla] suelta las banderas sin morir, o después de muerta (el `finally` del registro de una tarjeta, R86, que
     * sigue tras salir del éxito): sólo si no hay viva otra que naciera después (Codex D666 r2 #2). `true` si las apagó.
     */
    @Synchronized
    fun soltarBanderasDe(pantalla: Long, soltarVentanaDelDinero: Boolean): Boolean {
        if (pantallasDeCobroVivas.any { it > pantalla }) return false
        if (soltarVentanaDelDinero) { charging.set(false); chargingRetiene.set(false) }
        chargeAttemptActive.set(false)
        recalcularRetencion()
        return true
    }

    // 6a2254 (founder, 24-nov: el freno mínimo, «que no sea overengineer»): la cuenta cuya pantalla muestra «Error registrando
    // pago en efectivo», con el número de esa pantalla. Sólo la pantalla que la puso la quita (D666: la vieja que muere ~700 ms
    // después no le quita la marca a una más nueva). Una marca POR pantalla (Codex r2): con el error de X tapado por otra pantalla
    // de cobro que llega a su propio error de Y, las dos cuentas siguen frenadas. En memoria a propósito: no cubre un proceso
    // muerto ni lee las colas.
    private val efectivoSinRegistro = HashMap<Long, String>()

    /** La pantalla [pantalla] tiene abierto el error de registro del efectivo de [orderId]. */
    @Synchronized
    fun marcarEfectivoSinRegistro(pantalla: Long, orderId: String) { efectivoSinRegistro[pantalla] = orderId }

    /** La pantalla [pantalla] ya no está en ese error (Reintentar, Cancelar, otro estado o al morir). Sólo quita la suya. */
    @Synchronized
    fun quitarEfectivoSinRegistro(pantalla: Long) { efectivoSinRegistro.remove(pantalla) }

    @Synchronized
    override fun hayEfectivoSinRegistro(orderId: String): Boolean = efectivoSinRegistro.containsValue(orderId)

    /** Para las pruebas: ¿hay alguna marca? */
    @Synchronized
    internal fun hayAlgunEfectivoSinRegistro(): Boolean = efectivoSinRegistro.isNotEmpty()

    // 🔴 Founder, 29-sep-2026: «nada puede detener las ventas». Una devolución de AngelPay marca aquí el rato en que habla con
    // el procesador (segundos) para que un cobro del POS no le arranque la pantalla. Reloj MONOTÓNICO y tope de 2 min: aunque
    // algo no la soltara, la marca se apaga sola y nunca traba las ventas. 0 = sin devolución en curso.
    private val devolucionDesde = AtomicLong(0L)
    override fun isRefundInFlight(): Boolean = devolucionEnCurso(System.nanoTime())
    fun marcarDevolucionEnCurso(ahoraNanos: Long = System.nanoTime()) { devolucionDesde.set(if (ahoraNanos == 0L) 1L else ahoraNanos) }
    fun terminarDevolucionEnCurso() { devolucionDesde.set(0L) }
    internal fun devolucionEnCurso(ahoraNanos: Long): Boolean {
        val desde = devolucionDesde.get()
        return desde != 0L && ahoraNanos - desde < java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(TOPE_DEVOLUCION_EN_CURSO_MS)
    }

    // 🔓 D26 (Codex r1 #6 y r2 #5): la pantalla de AngelPay murió con el SDK ya lanzado. La ventana del dinero no se queda arriba para
    // siempre (frenaba el cambio de comercio hasta reiniciar): dura lo que el lector de la libreta puede seguir contando, y se apaga sola.
    private val cobroSinPantallaDesde = AtomicLong(0L)
    fun marcarCobroSinPantalla(ahoraNanos: Long = System.nanoTime()) { cobroSinPantallaDesde.set(if (ahoraNanos == 0L) 1L else ahoraNanos) }
    internal fun cobroSinPantallaEnCurso(ahoraNanos: Long): Boolean {
        val desde = cobroSinPantallaDesde.get()
        return desde != 0L && ahoraNanos - desde < java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
            com.jaac.avoqado_tpv.features.payment.data.ledger.TOPE_LECTOR_EN_USO_MS)
    }

    companion object {
        /** Lo más que puede durar la marca de «devolución en curso» aunque nadie la suelte. */
        const val TOPE_DEVOLUCION_EN_CURSO_MS = 120_000L
    }

    // hz:b0c28cec:D20 (founder, 4-dic: «A»): si la sesión muere con la tarjeta ya en el banco, registrándose o con su resultado a
    // la vista, la terminal NO salta al PIN hasta que la cajera sale de ese resultado (AppNavigation). `activa` = ventana del
    // dinero de una pantalla de cobro o un resultado a la vista; `vecesSoltada` sube cada vez que deja de estarlo, para que un
    // «Reintentar» que suelta y vuelve a agarrar en el mismo instante (el StateFlow se salta el false) no herede la salida pendiente.
    data class Retencion(val activa: Boolean = false, val vecesSoltada: Long = 0)

    private val resultadoALaVista = HashSet<Long>()
    private val _retencion = MutableStateFlow(Retencion())
    override val retencion: StateFlow<Retencion> = _retencion.asStateFlow()

    /** Lo publica cada pantalla de cobro en CADA escritura de su estado ([EstadoQueAvisa]): ¿retiene la salida al PIN? */
    @Synchronized
    fun marcarResultadoALaVista(pantalla: Long, aLaVista: Boolean) {
        // Codex r4 #3: el aviso tardío de una pantalla que ya murió no vuelve a retener.
        if (aLaVista && pantalla in pantallasDeCobroVivas) resultadoALaVista.add(pantalla) else resultadoALaVista.remove(pantalla)
        recalcularRetencion()
    }

    @Synchronized
    private fun recalcularRetencion() {
        val antes = _retencion.value
        val activa = chargingRetiene.get() || resultadoALaVista.isNotEmpty()
        if (activa != antes.activa) _retencion.value = Retencion(activa, antes.vecesSoltada + if (antes.activa) 1 else 0)
    }
}

/**
 * hz:b0c28cec:D20: el estado de una pantalla de cobro que avisa EN CADA escritura (en el hilo de quien escribe). Un colector del
 * StateFlow se salta estados intermedios («Reintentar» → «Iniciando pago...» → error, en microsegundos) y la salida al PIN
 * pendiente no se enteraría de que la cajera ya pidió trabajo nuevo.
 * ponytail: dos hilos escribiendo a la vez pueden avisar en otro orden que el valor final; las pantallas escriben su estado de
 * a uno por intento.
 */
@OptIn(kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi::class)
class EstadoQueAvisa<T> private constructor(
    private val estado: MutableStateFlow<T>,
    private val alEscribir: (T) -> Unit,
) : MutableStateFlow<T> by estado {
    constructor(inicial: T, alEscribir: (T) -> Unit) : this(MutableStateFlow(inicial), alEscribir)

    override var value: T
        get() = estado.value
        // Codex r4 #3: se avisa ANTES de publicar: quien vea el valor nuevo (el colector que suelta `charging` en Main) ya ve
        // la retención al día; avisar después dejaba un instante «sin retener» que contaba como salida.
        set(nuevo) { alEscribir(nuevo); estado.value = nuevo }

    override fun compareAndSet(expect: T, update: T): Boolean = estado.compareAndSet(expect, update).also { if (it) alEscribir(update) }
    override fun tryEmit(value: T): Boolean { this.value = value; return true }
    override suspend fun emit(value: T) { this.value = value }
}
