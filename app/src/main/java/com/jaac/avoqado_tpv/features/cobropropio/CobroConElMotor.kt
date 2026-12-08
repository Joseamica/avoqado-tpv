package com.jaac.avoqado_tpv.features.cobropropio

import android.os.SystemClock
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.Cierre
import com.avoqado.motorlab.CierrePendiente
import com.avoqado.motorlab.Informe
import com.avoqado.motorlab.LectorPax
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.atomic.AtomicReference

/** Lo que la pantalla pinta mientras el motor cobra. */
sealed interface PasoDelMotor {
    /** T8: el motor espera el turno del banco mientras termina el reverso de una venta anterior; todavía no pide la tarjeta. */
    data object TerminandoReversoAnterior : PasoDelMotor

    /** T8: el motor espera el turno del banco por otra cosa (otra venta o preparar la sesión); todavía no pide la tarjeta. */
    data object EsperandoElTurno : PasoDelMotor
    data object PideTarjeta : PasoDelMotor
    data object Autorizando : PasoDelMotor
}

/** Lo único que la pantalla dice al final de una venta del motor (V20). */
sealed interface FinalDelMotor {
    data class Cobrado(val datos: AprobadoDelMotor) : FinalDelMotor
    data class Rechazado(val leyenda: String) : FinalDelMotor
    data object NoSeCobro : FinalDelMotor

    /** `antesDelBanco`: «No se pudo preparar el cobro.»; si no, «No se pudo terminar el cobro.», sin «Reintentar» de ese cobro. */
    data class NoSePudo(val antesDelBanco: Boolean) : FinalDelMotor
}

/** El aprobado que se pinta y se registra. `operacion` sólo si cabe en `Int` (D5); `referencia` es el folio. */
data class AprobadoDelMotor(val tarjeta: CardDetails, val autorizacion: String, val referencia: String, val operacion: Int?)

/** 32 hex = folio del motor; el del SDK es un UUID con guiones (`ensurePaymentAttemptId`). Decide el carril SIN leer la base (r1 #1). */
internal fun esFolioDelMotor(id: String?): Boolean = id != null && id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }

/**
 * El reloj de la pantalla de UN folio (r2 #1), en el `elapsedRealtime` del motor. Lo guarda el VM con el [toque] de «Cobrar»
 * (`tLlamada` = [Toque.t], T4/H4: el mismo instante del vigía de 60 s); toda reentrada usa el mismo y nunca lo reinicia. La espera
 * del turno del banco cuenta dentro de esos 60 s: no los alarga.
 */
internal class RelojDelCobro(val toque: Toque) {
    val folio: AttemptId get() = toque.folio
    val tLlamada: Long get() = toque.t

    /** El primer `Autorizando` (sale después del commit de `ENVIADO`, así que es ≥ `t0` del motor). */
    @Volatile var tAutorizando: Long? = null

    /** Cuando la pantalla cortó por el plazo de preparación y el motor NO contestó `CORTADO`. */
    @Volatile var tCorte: Long? = null

    /** El límite de dinero: el más temprano de los conocidos. Todos son ≥ `t0 + 60 s` del motor. `null` = todavía en preparación. */
    fun limite(enviadoEnMs: Long?): Long? = listOfNotNull(enviadoEnMs, tAutorizando, tCorte).minOrNull()?.plus(PLAZO_MS)
}

/** Para preparar y para el dinero: 60 s cada uno (esperaSesion 15 + esperaLectura 30 + 15 de margen; V20). */
private const val PLAZO_MS = 60_000L

/** Una lectura (la libreta o el ledger): la pantalla la espera a lo más esto, y la de la libreta se repite una vez por segundo. */
private const val LECTURA_MS = 1_000L

/** El corte del motor: la pantalla espera su veto durable a lo más esto (el motor ya no trae tope propio, Task 15). */
private const val CORTE_MS = 6_000L

/** E4: hasta aquí espera el informe del lector y reintenta su cierre pendiente, cada [REINTENTO_DEL_CIERRE_MS]. */
private const val TOPE_E4_MS = 150_000L
private const val REINTENTO_DEL_CIERRE_MS = 5_000L

/**
 * Una venta de la pantalla con el motor propio: la barrera de la libreta (E1), el flujo del motor y la regla de los 30 s (V20).
 * Sólo dice «Cobrado», «Rechazado» o «No se cobró» con respaldo: la fila del motor, el evento que el motor publica después de su
 * commit, o la fila de la app que el final ya soltó (E2). Ninguna espera es sin tope desde que el motor arranca, y la pantalla
 * no escribe ningún final: sólo E1, E3 (`motor_contrato_distinto`) y E4 (el regreso del lector).
 */
internal class CobroConElMotor(
    private val ledger: PaymentAttemptLedger,
    private val motor: MotorDeCobro,
    private val libreta: Libreta, // sólo buscar()
    private val lector: LectorPax,
    private val alcanceDeLaApp: CoroutineScope,
    private val agendarPasada: () -> Unit, // runApprovalFollowUp; lo da PVM
    private val relojMonotonico: () -> Long = SystemClock::elapsedRealtime,
    private val io: CoroutineDispatcher = Dispatchers.IO, // sólo las pruebas lo cambian
) {
    /** La venta que corta [cortar]. */
    private val enCurso = AtomicReference<SolicitudDeVenta?>(null)

    /** K1: [reloj] es el del folio, que guarda el VM; aquí sólo se le escriben `tAutorizando` y `tCorte`. */
    suspend fun cobrar(solicitud: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit): FinalDelMotor {
        require(reloj.folio == solicitud.id) { "el reloj es de otro folio" }
        enCurso.set(solicitud)
        try {
            return withContext(NonCancellable) { conLaBarrera(solicitud, reloj, alPaso) }
        } finally {
            enCurso.compareAndSet(solicitud, null)
        }
    }

    /**
     * Atrás o cancelar: detiene la lectura de ESTE folio y le pide el corte al motor (su respuesta; si lanza, `SIN_CONFIRMAR`).
     * Sin venta en curso, `null`. El final lo sigue pintando [cobrar].
     */
    suspend fun cortar(): ResultadoDelCorte? {
        val s = enCurso.get() ?: return null
        withContext(io) { lector.detener(s.id) }
        return try {
            motor.cortar(s)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("🧾 [Motor] el corte no contestó | folio=…%s", s.id.valor.takeLast(4))
            ResultadoDelCorte.SIN_CONFIRMAR
        }
    }

    private suspend fun conLaBarrera(s: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit): FinalDelMotor {
        val folio = s.id.valor
        // E1: primero la libreta y después el lector; sin las dos, el motor ni se llama.
        if (!ledger.markKernelEntered(folio)) {
            ledger.markDiscardedBeforeCharge(folio, "motor_barrera")
            return negativo(folio, FinalDelMotor.NoSeCobro, antesDelBanco = true)
        }
        // T7/H7: el lector lo reserva el motor, ya con el turno del banco; la app no lo aparta antes.
        Timber.w("🧾 [Motor] cobro iniciado | folio=…%s", folio.takeLast(4))
        // E4 necesita el informe de ESTE folio: se guarda desde aquí, antes de que el de otra venta lo reemplace (r1 #5).
        val informe = CompletableDeferred<Informe>()
        val colector = alcanceDeLaApp.launch(start = CoroutineStart.UNDISPATCHED) {
            informe.complete(lector.informes.filterNotNull().first { it.folio == s.id })
        }
        try {
            return conElMotor(s, reloj, alPaso)
        } finally {
            soltarElLector(s.id, informe, colector)
        }
    }

    /** El `Flow` se escucha en el alcance de la app y al salir sólo se cancela: el final nunca espera a que termine de cancelarse. */
    private suspend fun conElMotor(s: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit): FinalDelMotor {
        val eventos = Channel<EventoDeCobro>(Channel.UNLIMITED)
        val flujo = alcanceDeLaApp.launch {
            val error = runCatching { motor.cobrar(s, reloj.toque).collect { eventos.send(it) } }.exceptionOrNull()
            eventos.close(error)
        }
        try {
            return esperarElFinal(s, reloj, alPaso, eventos)
        } finally {
            flujo.cancel()
        }
    }

    private suspend fun esperarElFinal(
        s: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit, eventos: ReceiveChannel<EventoDeCobro>,
    ): FinalDelMotor {
        val folio = s.id.valor
        while (true) {
            // Sin `Autorizando`, el plazo de preparación (2b); con él, el del dinero. Lo que ya llegó se atiende antes del plazo.
            val plazo = (reloj.tAutorizando ?: reloj.tLlamada) + PLAZO_MS
            val llegada = eventos.tryReceive().takeIf { it.isSuccess || it.isClosed }
                ?: withTimeoutOrNull(plazo - relojMonotonico()) { eventos.receiveCatching() }
            if (llegada == null) {
                if (reloj.tAutorizando != null) return salida(s, reloj, flujoTerminado = false)
                // 2b: no salió en 60 s. Con `CORTADO` el veto ya está escrito y el motor nunca la manda.
                if (cortarConTope(alcanceDeLaApp, io) { motor.cortar(s) } == ResultadoDelCorte.CORTADO) {
                    return FinalDelMotor.NoSePudo(antesDelBanco = true)
                }
                if (reloj.tCorte == null) reloj.tCorte = relojMonotonico()
                return salida(s, reloj, flujoTerminado = false)
            }
            val e = llegada.getOrNull() ?: return salida(s, reloj, flujoTerminado = llegada.exceptionOrNull() == null)
            when (e) {
                is EventoDeCobro.Iniciado -> Unit
                EventoDeCobro.EsperandoReversoAnterior -> paso(alPaso, folio, PasoDelMotor.TerminandoReversoAnterior)
                EventoDeCobro.EsperandoElTurno -> paso(alPaso, folio, PasoDelMotor.EsperandoElTurno)
                EventoDeCobro.PideTarjeta -> paso(alPaso, folio, PasoDelMotor.PideTarjeta)
                EventoDeCobro.Autorizando, EventoDeCobro.RevisandoConElBanco -> {
                    if (reloj.tAutorizando == null) {
                        reloj.tAutorizando = relojMonotonico()
                        Timber.w("🧾 [Motor] venta lista para el banco | folio=…%s", folio.takeLast(4))
                    }
                    paso(alPaso, folio, PasoDelMotor.Autorizando)
                }
                // El motor publica después del commit: el final ya está guardado.
                is EventoDeCobro.Aprobado -> return cobrado(aprobadoDelEvento(e, s.id), agendarPasada)
                is EventoDeCobro.Rechazado -> return negativo(folio, FinalDelMotor.Rechazado(e.leyenda), antesDelBanco = false)
                EventoDeCobro.NoSeCobro -> return negativo(folio, FinalDelMotor.NoSeCobro, antesDelBanco = false)
                is EventoDeCobro.NoSalioAlBanco -> return negativo(folio, FinalDelMotor.NoSeCobro, antesDelBanco = true)
                EventoDeCobro.ContratoDistinto -> {
                    // r1 #2: ese folio es de otra venta y su fila no se lee; E3 sólo suelta la de la app.
                    enLaApp(folio, "E3 no soltó la fila de la app") { ledger.markKernelRefused(folio, "motor_contrato_distinto") }
                    return FinalDelMotor.NoSePudo(antesDelBanco = true)
                }
                // §4: el motor no anotó este folio y nada salió. Como la terminal ocupada de hoy (`NoSalioAlBanco(TERMINAL_OCUPADA)`,
                // cuyo final soltaba la fila de la app): aquí no hay final del motor, así que la suelta la app (como E3).
                EventoDeCobro.TerminalOcupada -> {
                    soltarLaDeLaApp(folio, "motor_terminal_ocupada")
                    return negativo(folio, FinalDelMotor.NoSeCobro, antesDelBanco = true)
                }
                // §4: el vigía venció el toque antes de entrar (ninguna fila): como el corte limpio.
                EventoDeCobro.Cortado -> {
                    enLaApp(folio, "el corte no soltó la fila de la app") { ledger.markKernelRefused(folio, "motor_cortado") }
                    return FinalDelMotor.NoSePudo(antesDelBanco = true)
                }
                is EventoDeCobro.PorConfirmar, is EventoDeCobro.Cancelada -> return salida(s, reloj, flujoTerminado = true)
            }
        }
    }

    private suspend fun salida(s: SolicitudDeVenta, reloj: RelojDelCobro, flujoTerminado: Boolean) = salidaPorLaFilaDelMotor(
        libreta, reloj, flujoTerminado, motor.resolucionesTardias, alcanceDeLaApp, agendarPasada, relojMonotonico,
        cortar = { motor.cortar(s) }, io = io,
    )

    /**
     * Paso 4: un negativo se pinta sólo si la fila de la app ya quedó `DESCARTADA` (su final la soltó en la transacción del motor,
     * o E1 la descartó). Viva o sin respuesta en 1 s ⇒ «No se pudo …», sin escribir nada.
     */
    private suspend fun negativo(folio: String, final: FinalDelMotor, antesDelBanco: Boolean): FinalDelMotor {
        val lectura = alcanceDeLaApp.async(io) { runCatching { ledger.leerIntento(folio) }.getOrNull() }
        val fila = withTimeoutOrNull(LECTURA_MS) { lectura.await() }
        return if (fila?.state == PaymentAttemptEntity.STATE_DESCARTADA) final else FinalDelMotor.NoSePudo(antesDelBanco)
    }

    /**
     * E4, al salir: el regreso del lector se escribe sólo con evidencia (el folio nunca abrió la PAX, o el informe de ESTE folio
     * dice que el lector cerró). Sin ella, la marca vence sola al tope del ledger. Nunca toca `isCharging`.
     */
    private fun soltarElLector(folio: AttemptId, informe: Deferred<Informe>, colector: Job) {
        enLaApp(folio.valor, "E4 no escribió el regreso del lector") {
            val cerro = try {
                cerroElLector(folio, informe)
            } finally {
                colector.cancel()
            }
            if (cerro) ledger.marcarSdkRegreso(folio.valor)
        }
    }

    private suspend fun cerroElLector(folio: AttemptId, informe: Deferred<Informe>): Boolean {
        // H7: un folio que nunca empezó a leer no abrió la PAX (el motor ya soltó su reserva, o nunca la tuvo).
        if (lector.soltarFolio(folio) || !lector.leyo(folio)) return true
        val fin = relojMonotonico() + TOPE_E4_MS
        val i = withTimeoutOrNull(TOPE_E4_MS) { informe.await() } ?: return false
        return i.cierre != Cierre.SIN_ACREDITAR || cierreAcreditado(fin)
    }

    /**
     * `SIN_ACREDITAR`: `cerrarPendiente()` (la PAX, en el hilo de quien llama: aquí `io`) cada 5 s hasta [fin]. `NO_SE_ABRIO` = ya no
     * queda nada pendiente ni dueño, así que el lector quedó cerrado. `OCUPADO` = otro turno vivo: su `leer` cierra lo pendiente
     * antes de preparar, y aquí se deja de intentar.
     */
    private suspend fun cierreAcreditado(fin: Long): Boolean {
        while (relojMonotonico() + REINTENTO_DEL_CIERRE_MS <= fin) {
            delay(REINTENTO_DEL_CIERRE_MS)
            when (lector.cerrarPendiente()) {
                CierrePendiente.ACREDITADO, CierrePendiente.NO_SE_ABRIO -> return true
                CierrePendiente.OCUPADO -> return false
                CierrePendiente.SIN_ACREDITAR -> Unit
            }
        }
        return false
    }

    /** La fila de la app de un folio que el motor nunca anotó, soltada antes del negativo (que la lee), con el tope de una lectura. */
    private suspend fun soltarLaDeLaApp(folio: String, motivo: String) {
        val soltada = alcanceDeLaApp.async(io) { runCatching { ledger.markKernelRefused(folio, motivo) } } // nunca lanza al alcance
        withTimeoutOrNull(LECTURA_MS) { soltada.await() }
    }

    /**
     * E3 y E4: en el alcance de la app (hijas suyas), fuera del hilo de la pantalla, sin cancelarse y sin lanzar nunca. Si lanza,
     * queda [que] con la clase de la excepción y nunca su mensaje: el de la PAX o del ledger podría traer datos de la tarjeta.
     */
    private fun enLaApp(folio: String, que: String, bloque: suspend () -> Unit) {
        alcanceDeLaApp.launch(io) {
            withContext(NonCancellable) {
                runCatching { bloque() }
                    .onFailure { Timber.w("🧾 [Motor] %s | folio=…%s | %s", que, folio.takeLast(4), it.javaClass.simpleName) }
            }
        }
    }
}

/**
 * La regla de los 30 s (V20), sola: la usan [CobroConElMotor.cobrar] y la guarda de `showUnresolvedAuthorization()` (Task 7), con el
 * MISMO [reloj] del folio. Lee la fila del motor una vez por segundo; cada lectura corre aparte y se espera a lo más 1 s (si no
 * contestó, la siguiente vuelta espera a ESA misma: a lo más una en vuelo). Decide con la tabla; al límite de dinero sin decisión,
 * «No se pudo terminar el cobro.», pero nunca sin haber intentado una lectura: si se entra con el límite ya pasado (una reentrada
 * tardía, o el flujo vivo y callado tras `Autorizando`), lee una vez, a lo más 1 s. Mientras el límite sea `null` manda el plazo
 * de preparación: a `tLlamada + 60 s` (el toque) corta con
 * [cortar] (con `cortar = null`, sólo fija `tCorte`; sin default a propósito: cada llamada decide, y la guarda de Task 7 pasa
 * el suyo). `flujoTerminado`: el `Flow` de `motor.cobrar` ya terminó y el motor no puede
 * arrancar este folio. Con «Cobrado», `agendarPasada`; con «No se cobró» no escribe nada (el final o el compromiso ya soltaron la
 * fila de la app en la transacción del motor, E2).
 */
internal suspend fun salidaPorLaFilaDelMotor(
    libreta: Libreta,
    reloj: RelojDelCobro,
    flujoTerminado: Boolean,
    tardias: Flow<Pair<AttemptId, EventoDeCobro>>,
    alcanceDeLaApp: CoroutineScope,
    agendarPasada: () -> Unit,
    relojMonotonico: () -> Long,
    cortar: (suspend () -> ResultadoDelCorte?)?,
    io: CoroutineDispatcher = Dispatchers.IO,
): FinalDelMotor = coroutineScope {
    // Un `Aprobado` tardío del mismo folio dentro de la espera también es «Cobrado».
    val tardio = CompletableDeferred<EventoDeCobro.Aprobado>()
    val oyente = launch(start = CoroutineStart.UNDISPATCHED) {
        val (_, e) = tardias.first { (id, e) -> id == reloj.folio && e is EventoDeCobro.Aprobado }
        tardio.complete(e as EventoDeCobro.Aprobado)
    }
    try {
        porLaFila(libreta, reloj, flujoTerminado, tardio, alcanceDeLaApp, agendarPasada, relojMonotonico, cortar, io)
    } finally {
        oyente.cancel()
    }
}

private suspend fun porLaFila(
    libreta: Libreta, reloj: RelojDelCobro, flujoTerminado: Boolean, tardio: Deferred<EventoDeCobro.Aprobado>,
    alcanceDeLaApp: CoroutineScope, agendarPasada: () -> Unit, relojMonotonico: () -> Long,
    cortar: (suspend () -> ResultadoDelCorte?)?, io: CoroutineDispatcher,
): FinalDelMotor {
    val folio = reloj.folio
    var enviadoEnMs: Long? = null // de la última lectura que contestó: el mismo reloj del motor y de la pantalla
    var lectura: Deferred<Result<IntentoEntity?>>? = null
    var leyo = false // la primera vuelta lee aunque el límite ya haya pasado: una reentrada tardía ve lo que ya se guardó
    while (true) {
        if (tardio.isCompleted) return cobrado(aprobadoDelEvento(tardio.await(), folio), agendarPasada)
        var ahora = relojMonotonico()
        if (reloj.limite(enviadoEnMs) == null && ahora >= reloj.tLlamada + PLAZO_MS) {
            if (cortar != null && cortarConTope(alcanceDeLaApp, io, cortar) == ResultadoDelCorte.CORTADO) {
                return FinalDelMotor.NoSePudo(antesDelBanco = true)
            }
            ahora = relojMonotonico()
            if (reloj.tCorte == null) reloj.tCorte = ahora
        }
        // Sin límite de dinero manda el plazo de preparación, que aquí siempre está en el futuro.
        val tope = reloj.limite(enviadoEnMs) ?: (reloj.tLlamada + PLAZO_MS)
        if (leyo && ahora >= tope) return FinalDelMotor.NoSePudo(antesDelBanco = false)
        leyo = true
        val fin = if (tope > ahora) minOf(ahora + LECTURA_MS, tope) else ahora + LECTURA_MS
        val enVuelo = lectura ?: alcanceDeLaApp.async(io) { runCatching { libreta.buscar(folio) } }
        lectura = enVuelo
        val contesto = withTimeoutOrNull(fin - ahora) { enVuelo.await() }
        if (contesto != null) {
            lectura = null
            // `FilaIlegible` o cualquier error cuentan como «sigue».
            contesto.onSuccess { fila ->
                when (val final = decidir(fila, flujoTerminado, folio)) {
                    null -> fila?.enviadoEnMs?.let { enviadoEnMs = it }
                    is FinalDelMotor.Cobrado -> return cobrado(final.datos, agendarPasada)
                    else -> return final
                }
            }
        }
        val resto = minOf(fin, reloj.limite(enviadoEnMs) ?: fin) - relojMonotonico()
        if (resto > 0) withTimeoutOrNull(resto) { tardio.await() }
    }
}

/** La tabla de V20. `null` = otra vuelta (`ANOTADO`, `ENVIADO` sin compromiso, sin fila con el flujo vivo, …). */
private fun decidir(fila: IntentoEntity?, flujoTerminado: Boolean, folio: AttemptId): FinalDelMotor? = when {
    // Con el flujo vivo el motor todavía puede anotar el folio (Codex r2).
    fila == null -> if (flujoTerminado) FinalDelMotor.NoSeCobro else null
    fila.estado == EstadoDelIntento.APROBADO ->
        FinalDelMotor.Cobrado(aprobado(fila.marca, fila.bin, fila.ultimos4, fila.autorizacion, fila.operationNumber, folio))
    fila.estado == EstadoDelIntento.RECHAZADO -> FinalDelMotor.Rechazado(fila.leyenda.orEmpty())
    fila.estado == EstadoDelIntento.NO_SALIO || fila.estado == EstadoDelIntento.NO_SE_COBRO -> FinalDelMotor.NoSeCobro
    // Task 6: `PENDIENTE` (la venta salió y todavía no hay reverso empezado) no es reverso.
    (fila.estado == EstadoDelIntento.ENVIADO || fila.estado == EstadoDelIntento.NO_SE) &&
        fila.reverso !in setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE) ->
        FinalDelMotor.NoSeCobro
    // El motor no alcanzó a guardar su compromiso (r1 #2): nunca «No se cobró».
    fila.estado == EstadoDelIntento.NO_SE -> FinalDelMotor.NoSePudo(antesDelBanco = false)
    else -> null
}

/** r1 #6: con «Cobrado», la pasada de registro; si lanza, el cobro sigue siendo «Cobrado» y queda su clase (nunca el mensaje). */
private fun cobrado(datos: AprobadoDelMotor, agendarPasada: () -> Unit): FinalDelMotor {
    runCatching { agendarPasada() }.onFailure {
        Timber.w("🧾 [Motor] la pasada de registro no se agendó | folio=…%s | %s", datos.referencia.takeLast(4), it.javaClass.simpleName)
    }
    return FinalDelMotor.Cobrado(datos)
}

/** V27: la tarjeta sale de [tarjetaDelAprobado], la misma fórmula que deja `MarcaDelFinal` en la fila de la app. */
private fun aprobado(marca: Marca?, bin: String?, ultimos4: String?, autorizacion: String?, operacion: Long?, folio: AttemptId) =
    AprobadoDelMotor(
        tarjeta = tarjetaDelAprobado(marca, bin, ultimos4),
        autorizacion = autorizacion.orEmpty(),
        referencia = folio.valor,
        // D5: el registro en vivo y la recuperación comparan la operación como el `Long` en texto; si no cabe en `Int`, ninguna.
        operacion = operacion?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt(),
    )

private fun aprobadoDelEvento(e: EventoDeCobro.Aprobado, folio: AttemptId) =
    aprobado(e.marca, e.bin, e.ultimos4, e.autorizacion, e.operationNumber, folio)

/** El corte del motor en el alcance de la app, esperado a lo más [CORTE_MS]: `null` = no contestó (o lanzó). */
private suspend fun cortarConTope(
    alcanceDeLaApp: CoroutineScope, io: CoroutineDispatcher, cortar: suspend () -> ResultadoDelCorte?,
): ResultadoDelCorte? {
    val corte = alcanceDeLaApp.async(io) { runCatching { cortar() }.getOrNull() }
    return withTimeoutOrNull(CORTE_MS) { corte.await() }
}

/** La pantalla nunca se detiene por quien la escucha; si lanza, queda su clase (nunca el mensaje). */
private fun paso(alPaso: (PasoDelMotor) -> Unit, folio: String, p: PasoDelMotor) {
    runCatching { alPaso(p) }.onFailure {
        Timber.w("🧾 [Motor] quien escucha %s lanzó | folio=…%s | %s", p, folio.takeLast(4), it.javaClass.simpleName)
    }
}
