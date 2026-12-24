package com.jaac.avoqado_tpv.features.cobropropio

import android.os.SystemClock
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Solicitud
import com.avoqado.cobropropio.dominio.SolicitudDeCancelacion
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.TextoDeLaCajera
import com.avoqado.cobropropio.libreta.textoDeLaCajera
import com.avoqado.cobropropio.motor.LimiteDelFolio
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.LectorPax
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/** Lo que la pantalla pinta mientras el motor cobra. «Terminando el cobro anterior…» lo pinta el VM leyendo `motor.ocupacion` (C14). */
sealed interface PasoDelMotor {
    data object PideTarjeta : PasoDelMotor
    data object Autorizando : PasoDelMotor
}

/** Lo único que la pantalla dice al final de una venta del motor (V20). */
sealed interface FinalDelMotor {
    data class Cobrado(val datos: AprobadoDelMotor) : FinalDelMotor
    /** [codigo], el de su fila: dice si el «no» fue por los meses ([noDeMesesDe]). */
    data class Rechazado(val leyenda: String, val codigo: String? = null) : FinalDelMotor
    data object NoSeCobro : FinalDelMotor

    /** Bloque 2: «No se cobró» y por qué, cuando la fila dice que lo decidió la tarjeta o el lector. */
    data class NoSeCobroPor(val causa: CausaDelNoSeCobro) : FinalDelMotor

    /** `antesDelBanco`: «No se pudo preparar el cobro.»; si no, «No se pudo terminar el cobro.», sin «Reintentar» de ese cobro. */
    data class NoSePudo(val antesDelBanco: Boolean) : FinalDelMotor
}

/** Lo que la cajera puede hacer distinto en el siguiente cobro; su texto, en [textoDeLaCausa]. */
enum class CausaDelNoSeCobro { NIP_NO_TECLEADO, NIP_INCORRECTO, TARJETA_RETIRADA, ACERCA_LA_TARJETA, REINICIAR }

/** `null`: el motivo no es de la tarjeta ni del lector (sin red, un corte…) y se queda «No se cobró», el texto de hoy. */
internal fun causaDelNoSeCobro(m: MotivoNoSalio?): CausaDelNoSeCobro? = when (m) {
    MotivoNoSalio.NIP_NO_TECLEADO -> CausaDelNoSeCobro.NIP_NO_TECLEADO
    MotivoNoSalio.NIP_INCORRECTO -> CausaDelNoSeCobro.NIP_INCORRECTO
    MotivoNoSalio.TARJETA_RETIRADA -> CausaDelNoSeCobro.TARJETA_RETIRADA
    MotivoNoSalio.CHIP_NO_ADMITIDO -> CausaDelNoSeCobro.ACERCA_LA_TARJETA
    MotivoNoSalio.LECTOR_COLGADO -> CausaDelNoSeCobro.REINICIAR
    else -> null
}

/** El aprobado que se pinta y se registra. `operacion` sólo si cabe en `Int` (D5); `referencia` es el folio. */
data class AprobadoDelMotor(val tarjeta: CardDetails, val autorizacion: String, val referencia: String, val operacion: Int?) {
    /** Revisión final E1: sin la tarjeta enmascarada (lleva BIN y últimos 4); sólo marca y modo de entrada. */
    override fun toString(): String =
        "AprobadoDelMotor(tarjeta=${tarjeta.cardBrand}/${tarjeta.entryMode}, autorizacion=$autorizacion, referencia=$referencia, operacion=$operacion)"
}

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

    /**
     * Bloque 2: el motor contestó alguna vez un límite que no es el del toque: en este folio entró el chip (o se colgó el lector). El
     * motor lo olvida al soltar el folio; aquí se queda. Se pregunta cada segundo; hueco aceptado: si el chip entró y el folio terminó en el
     * último segundo antes de los 60, nadie preguntó con él adentro y se lee el texto de hoy.
     */
    @Volatile var conChip = false
        private set

    /**
     * Hasta cuándo se prepara el folio antes de cortarlo, en el reloj del motor. `null` = la tarjeta manda: se vuelve a preguntar. No es
     * sólo una pregunta: un límite que no es el del toque enciende [conChip], y sin esa marca un corte nunca dice «No se cobró» a secas.
     */
    fun plazoDePreparacion(limite: LimiteDelFolio): Long? {
        if (limite != LimiteDelFolio.DelToque) conChip = true
        return when (limite) {
            LimiteDelFolio.DelToque -> tLlamada + PLAZO_MS
            LimiteDelFolio.MientrasLeeElChip -> null
            is LimiteDelFolio.Hasta -> limite.ms
        }
    }

    /** El límite de dinero: el más temprano de los conocidos. Todos son ≥ `t0 + 60 s` del motor. `null` = todavía en preparación. */
    fun limite(enviadoEnMs: Long?): Long? = listOfNotNull(enviadoEnMs, tAutorizando, tCorte).minOrNull()?.plus(PLAZO_MS)
}

/** Para preparar y para el dinero: 60 s cada uno (esperaSesion 15 + esperaLectura 30 + 15 de margen; V20). */
private const val PLAZO_MS = 60_000L

/** Una lectura (la libreta o el ledger): la pantalla la espera a lo más esto, y la de la libreta se repite una vez por segundo. */
private const val LECTURA_MS = 1_000L

/** Hito 3: lo más que se espera una devolución. Cada paso ya trae su tope en el motor (sesión, permiso, lectura con NIP, banco): éste sólo cuida que nada lo cuelgue. */
private const val TOPE_DE_LA_DEVOLUCION_MS = 240_000L

/** El corte del motor: la pantalla espera su veto durable a lo más esto (el motor ya no trae tope propio, Task 15). */
private const val CORTE_MS = 6_000L

/**
 * Una venta de la pantalla con el motor propio: el flujo del motor y la regla de los 30 s (V20). Task 16: sin fila de la app; lo
 * que dice la pantalla sale de la fila del motor por `textoDeLaCajera` (o del `Aprobado`, que el motor publica después de su commit).
 * Ninguna espera es sin tope desde que el motor arranca (con el chip leyendo, el tope lo pone el motor: [LimiteDelFolio]), y la
 * pantalla no escribe nada.
 */
internal class CobroConElMotor(
    private val motor: MotorDeCobro,
    private val libreta: Libreta, // sólo buscar()
    private val lector: LectorPax, // sólo detener() al cortar
    private val alcanceDeLaApp: CoroutineScope,
    private val agendarPasada: (AttemptId) -> Unit, // MotorDelProceso.pedirPasadaDeAprobados (revisión final A5); lo da PVM
    private val relojMonotonico: () -> Long = SystemClock::elapsedRealtime,
    private val io: CoroutineDispatcher = Dispatchers.IO, // sólo las pruebas lo cambian
    private val antesDeEnviar: suspend () -> Boolean = { true }, // hito 3: ¿la solicitud de la tablet sigue abierta? (`MotorDeCobro.cobrar`)
) {
    /** La venta que corta [cortar]. */
    private val enCurso = AtomicReference<SolicitudDeVenta?>(null)

    /** K1: [reloj] es el del folio, que guarda el VM; aquí sólo se le escriben `tAutorizando` y `tCorte`. */
    suspend fun cobrar(solicitud: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit): FinalDelMotor {
        require(reloj.folio == solicitud.id) { "el reloj es de otro folio" }
        enCurso.set(solicitud)
        try {
            Timber.w("🧾 [Motor] cobro iniciado | folio=…%s", solicitud.id.valor.takeLast(4))
            return withContext(NonCancellable) { conElMotor(solicitud, reloj, alPaso) }
        } finally {
            enCurso.compareAndSet(solicitud, null)
        }
    }

    /**
     * Atrás o cancelar: detiene la lectura de ESTE folio y le pide el corte al motor (su respuesta; si lanza, `SIN_CONFIRMAR`).
     * Sin venta en curso, `null`. El final lo sigue pintando [cobrar].
     */
    suspend fun cortar(): ResultadoDelCorte? = enCurso.get()?.let { cortarFolio(it) }

    /** El ÚNICO corte de la pantalla (cancelar, los plazos y las reentradas): sin detener al lector, el NIP se quedaría abierto. */
    suspend fun cortarFolio(s: Solicitud): ResultadoDelCorte {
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

    /**
     * Hito 3 (D-8): la devolución [s] y su final; no lanza. Quien la llama corre en el alcance de la app. Sin un final del motor se corta: con el
     * corte limpio nada salió; si no, es duda. El renglón por registrar ya lo escribió la libreta junto con la `CANCELADA`.
     */
    suspend fun devolver(s: SolicitudDeCancelacion, alPaso: (PasoDelMotor) -> Unit): FinalDeLaDevolucion {
        val folio = s.id.valor
        var final: EventoDeCobro? = null
        withTimeoutOrNull(TOPE_DE_LA_DEVOLUCION_MS) {
            try {
                motor.cancelar(s).collect { e ->
                    when {
                        e.esTerminal -> final = e
                        e == EventoDeCobro.PideTarjeta -> paso(alPaso, folio, PasoDelMotor.PideTarjeta)
                        e == EventoDeCobro.Autorizando -> paso(alPaso, folio, PasoDelMotor.Autorizando)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w("🧾 [Motor] la devolución se interrumpió | folio=…%s | %s", folio.takeLast(4), e.javaClass.simpleName)
            }
        }
        if (final == null && cortarConTope(alcanceDeLaApp, io) { cortarFolio(s) } == ResultadoDelCorte.CORTADO) final = EventoDeCobro.Cortado
        val lectura = alcanceDeLaApp.async(io) { runCatching { libreta.buscar(s.id) }.getOrNull() }
        return finalDeLaDevolucion(final, withTimeoutOrNull(LECTURA_MS) { lectura.await() })
    }

    /** El `Flow` se escucha en el alcance de la app y al salir sólo se cancela: el final nunca espera a que termine de cancelarse. */
    private suspend fun conElMotor(s: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit): FinalDelMotor {
        val eventos = Channel<EventoDeCobro>(Channel.UNLIMITED)
        val flujo = alcanceDeLaApp.launch {
            val error = runCatching { motor.cobrar(s, reloj.toque, antesDeEnviar).collect { eventos.send(it) } }.exceptionOrNull()
            eventos.close(error)
        }
        try {
            return esperarElFinal(s, reloj, alPaso, eventos)
        } finally {
            flujo.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class) // onTimeout
    private suspend fun esperarElFinal(
        s: SolicitudDeVenta, reloj: RelojDelCobro, alPaso: (PasoDelMotor) -> Unit, eventos: ReceiveChannel<EventoDeCobro>,
    ): FinalDelMotor {
        val folio = s.id.valor
        while (true) {
            // Con `Autorizando`, el plazo del dinero, completo; sin él, el de preparación (2b), que pone el motor y cambia cuando el chip
            // entra y cuando ya se leyó: se vuelve a preguntar cada segundo. `select`: lo que ya llegó va antes que el plazo, y lo que
            // llega justo al vencer no se pierde (un `receive` cancelado por su tope sí lo perdería).
            val plazo = reloj.tAutorizando?.plus(PLAZO_MS) ?: reloj.plazoDePreparacion(motor.limiteDelFolio(s.id))
            val resta = plazo?.minus(relojMonotonico()) ?: LECTURA_MS
            val espera = if (reloj.tAutorizando == null) minOf(resta, LECTURA_MS) else resta
            val llegada = select<ChannelResult<EventoDeCobro>?> {
                eventos.onReceiveCatching { it }
                onTimeout(espera) { null }
            }
            if (llegada == null) {
                if (reloj.tAutorizando != null) return salida(s, reloj, flujoTerminado = false)
                // El chip pudo ganar durante la espera: sólo se corta con el límite de este momento.
                val vigente = reloj.plazoDePreparacion(motor.limiteDelFolio(s.id))
                if (vigente == null || relojMonotonico() < vigente) continue
                // 2b: no salió a tiempo. Con `CORTADO` el veto ya está escrito y el motor nunca la manda.
                val corte = cortarConTope(alcanceDeLaApp, io) { cortarFolio(s) }
                if (corte == ResultadoDelCorte.CORTADO) return finalDelCorte(libreta, reloj, alcanceDeLaApp, io)
                if (reloj.tCorte == null) reloj.tCorte = relojMonotonico()
                // Ya va al banco, y desde aquí manda la fila: nadie más va a leer el `Autorizando` del motor.
                if (corte == ResultadoDelCorte.YA_SALIO) paso(alPaso, folio, PasoDelMotor.Autorizando)
                return salida(s, reloj, flujoTerminado = false)
            }
            val e = llegada.getOrNull() ?: return salida(s, reloj, flujoTerminado = llegada.exceptionOrNull() == null)
            when (e) {
                is EventoDeCobro.Iniciado -> Unit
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
                // Task 16: un final que no es «Cobrado» lo dice la FILA (`textoDeLaCajera`), nunca el evento solo.
                is EventoDeCobro.Rechazado, EventoDeCobro.NoSeCobro, is EventoDeCobro.NoSalioAlBanco, is EventoDeCobro.PorConfirmar,
                is EventoDeCobro.Cancelada -> return salida(s, reloj, flujoTerminado = true)
                // §4: el motor no anotó este folio (otro contrato, la terminal ocupada o el vigía venció el toque) y nada salió.
                // Sin fila no hay «No se cobró» (Task 16): «No se pudo preparar el cobro.».
                EventoDeCobro.ContratoDistinto, EventoDeCobro.TerminalOcupada, EventoDeCobro.Cortado ->
                    return FinalDelMotor.NoSePudo(antesDelBanco = true)
            }
        }
    }

    private suspend fun salida(s: SolicitudDeVenta, reloj: RelojDelCobro, flujoTerminado: Boolean) = salidaPorLaFilaDelMotor(
        libreta, reloj, flujoTerminado, motor.resolucionesTardias, alcanceDeLaApp, agendarPasada, relojMonotonico,
        trabajoVivo = { motor.trabajaEn(s.id) }, cortar = { cortarFolio(s) }, limite = { motor.limiteDelFolio(s.id) }, io = io,
    )
}

/**
 * La regla de los 30 s (V20), sola: la usan [CobroConElMotor.cobrar] y la guarda de `showUnresolvedAuthorization()` (Task 7), con el
 * MISMO [reloj] del folio. Lee la fila del motor una vez por segundo; cada lectura corre aparte y se espera a lo más 1 s (si no
 * contestó, la siguiente vuelta espera a ESA misma: a lo más una en vuelo). Decide con la tabla; al límite de dinero sin decisión,
 * «No se pudo terminar el cobro.», pero nunca sin haber intentado una lectura: si se entra con el límite ya pasado (una reentrada
 * tardía, o el flujo vivo y callado tras `Autorizando`), lee una vez, a lo más 1 s. Mientras el límite de dinero sea `null` manda
 * el plazo de preparación, que se le pregunta a [limite] en cada vuelta (`MotorDeCobro.limiteDelFolio`): sin contacto, `tLlamada +
 * 60 s` (el toque); con el chip leyendo no hay, y la fila se lee hasta su final; con el chip leído, su `Leida` + 15 s. Al vencer corta
 * con [cortar] (con `cortar = null`, sólo fija `tCorte`). Ninguno de los dos trae default, a propósito: cada llamada decide, y la guarda
 * de Task 7 pasa los suyos. `flujoTerminado`: el `Flow` de `motor.cobrar` ya terminó y el motor no puede
 * arrancar este folio. Con «Cobrado», `agendarPasada`; nunca escribe nada. Task 16: decide `textoDeLaCajera` con [trabajoVivo]
 * (el motor sigue siendo dueño del folio: `MotorDeCobro.trabajaEn`), leído ANTES que la fila en cada vuelta.
 */
internal suspend fun salidaPorLaFilaDelMotor(
    libreta: Libreta,
    reloj: RelojDelCobro,
    flujoTerminado: Boolean,
    tardias: Flow<Pair<AttemptId, EventoDeCobro>>,
    alcanceDeLaApp: CoroutineScope,
    agendarPasada: (AttemptId) -> Unit,
    relojMonotonico: () -> Long,
    trabajoVivo: () -> Boolean,
    cortar: (suspend () -> ResultadoDelCorte)?,
    limite: () -> LimiteDelFolio,
    io: CoroutineDispatcher = Dispatchers.IO,
): FinalDelMotor = coroutineScope {
    // Un `Aprobado` tardío del mismo folio dentro de la espera también es «Cobrado».
    val tardio = CompletableDeferred<EventoDeCobro.Aprobado>()
    val oyente = launch(start = CoroutineStart.UNDISPATCHED) {
        val (_, e) = tardias.first { (id, e) -> id == reloj.folio && e is EventoDeCobro.Aprobado }
        tardio.complete(e as EventoDeCobro.Aprobado)
    }
    try {
        porLaFila(libreta, reloj, flujoTerminado, tardio, alcanceDeLaApp, agendarPasada, relojMonotonico, trabajoVivo, cortar, limite, io)
    } finally {
        oyente.cancel()
    }
}

private suspend fun porLaFila(
    libreta: Libreta, reloj: RelojDelCobro, flujoTerminado: Boolean, tardio: Deferred<EventoDeCobro.Aprobado>,
    alcanceDeLaApp: CoroutineScope, agendarPasada: (AttemptId) -> Unit, relojMonotonico: () -> Long, trabajoVivo: () -> Boolean,
    cortar: (suspend () -> ResultadoDelCorte)?, limite: () -> LimiteDelFolio, io: CoroutineDispatcher,
): FinalDelMotor {
    val folio = reloj.folio
    var enviadoEnMs: Long? = null // de la última lectura que contestó: el mismo reloj del motor y de la pantalla
    var lectura: Deferred<Result<Pair<Boolean, IntentoEntity?>>>? = null
    var leyo = false // la primera vuelta lee aunque el límite ya haya pasado: una reentrada tardía ve lo que ya se guardó
    while (true) {
        if (tardio.isCompleted) return cobrado(aprobadoDelEvento(tardio.await(), folio), agendarPasada)
        var ahora = relojMonotonico()
        val deDinero = reloj.limite(enviadoEnMs)
        // Sin límite de dinero manda el plazo de preparación, preguntado en esta misma vuelta: `null` = el chip leyendo, sin tope.
        var tope = deDinero ?: reloj.plazoDePreparacion(limite())
        if (deDinero == null && tope != null && ahora >= tope) {
            if (cortar != null && cortarConTope(alcanceDeLaApp, io, cortar) == ResultadoDelCorte.CORTADO) {
                return finalDelCorte(libreta, reloj, alcanceDeLaApp, io)
            }
            ahora = relojMonotonico()
            if (reloj.tCorte == null) reloj.tCorte = ahora
            tope = reloj.limite(enviadoEnMs)
        }
        if (leyo && tope != null && ahora >= tope) return FinalDelMotor.NoSePudo(antesDelBanco = false)
        leyo = true
        val fin = if (tope != null && tope > ahora) minOf(ahora + LECTURA_MS, tope) else ahora + LECTURA_MS
        // El dueño ANTES que la fila: el motor lo suelta después del commit del final, así que nunca se ve vivo un final viejo.
        val enVuelo = lectura ?: alcanceDeLaApp.async(io) { runCatching { trabajoVivo() to libreta.buscar(folio) } }
        lectura = enVuelo
        val contesto = withTimeoutOrNull(fin - ahora) { enVuelo.await() }
        if (contesto != null) {
            lectura = null
            // `FilaIlegible` o cualquier error cuentan como «sigue».
            contesto.onSuccess { (vivo, fila) ->
                when (val final = porElTexto(fila, vivo, flujoTerminado, folio)) {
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

/**
 * Task 16: la tabla de la cajera (`textoDeLaCajera`, §3). `null` = otra vuelta: todavía leyendo o autorizando, o sin fila con el
 * flujo vivo (el motor todavía puede anotar el folio, Codex r2). Sin fila y con el flujo terminado nada se anotó: «No se pudo
 * preparar el cobro.» (nunca «No se cobró» sin fila). Task 15 (M2): «No se pudo terminar» con el motor todavía dueño es una vuelta
 * del reverso a medias: se vuelve a leer hasta que termine o venza el límite.
 */
private fun porElTexto(fila: IntentoEntity?, vivo: Boolean, flujoTerminado: Boolean, folio: AttemptId): FinalDelMotor? {
    if (fila == null) return if (flujoTerminado && !vivo) FinalDelMotor.NoSePudo(antesDelBanco = true) else null
    return when (textoDeLaCajera(fila, vivo).texto) {
        TextoDeLaCajera.COBRADO ->
            FinalDelMotor.Cobrado(aprobado(
                tarjetaDelAprobado(fila.marca, fila.bin, fila.ultimos4, fila.entrada, fila.tipoDeTarjeta, fila.paisEmisor, fila.meses),
                fila.autorizacion, fila.operationNumber, folio))
        TextoDeLaCajera.RECHAZADO -> FinalDelMotor.Rechazado(fila.leyenda.orEmpty(), fila.codigo)
        TextoDeLaCajera.NO_SE_COBRO -> causaDelNoSeCobro(fila.motivoNoSalio)?.let { FinalDelMotor.NoSeCobroPor(it) } ?: FinalDelMotor.NoSeCobro
        TextoDeLaCajera.LEYENDO, TextoDeLaCajera.AUTORIZANDO -> null
        TextoDeLaCajera.NO_SE_PUDO_TERMINAR -> if (vivo) null else FinalDelMotor.NoSePudo(antesDelBanco = false)
    }
}

/** r1 #6: con «Cobrado», la pasada de registro; si lanza, el cobro sigue siendo «Cobrado» y queda su clase (nunca el mensaje). */
private fun cobrado(datos: AprobadoDelMotor, agendarPasada: (AttemptId) -> Unit): FinalDelMotor {
    runCatching { agendarPasada(AttemptId(datos.referencia)) }.onFailure {
        Timber.w("🧾 [Motor] la pasada de registro no se agendó | folio=…%s | %s", datos.referencia.takeLast(4), it.javaClass.simpleName)
    }
    return FinalDelMotor.Cobrado(datos)
}

/** V27: la tarjeta sale de [tarjetaDelAprobado], la misma fórmula que usa el registro de `intentos`. */
private fun aprobado(tarjeta: CardDetails, autorizacion: String?, operacion: Long?, folio: AttemptId) =
    AprobadoDelMotor(
        tarjeta = tarjeta,
        autorizacion = autorizacion.orEmpty(),
        referencia = folio.valor,
        // D5: el registro en vivo y la recuperación comparan la operación como el `Long` en texto; si no cabe en `Int`, ninguna.
        operacion = operacion?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt(),
    )

private fun aprobadoDelEvento(e: EventoDeCobro.Aprobado, folio: AttemptId) =
    aprobado(
        tarjetaDelAprobado(e.marca, e.bin, e.ultimos4, e.entrada, e.tipoDeTarjeta, e.paisEmisor, e.meses), e.autorizacion, e.operationNumber, folio,
    )

/**
 * Hito 3 (POS → TPV): ¿todavía no se le puede decir a la tablet que esta venta no se cobró? Lo dice la FILA, no la pantalla, que ya dice «No se
 * cobró» con el reverso mandado y sin confirmar. Sin fila nada salió; una que no se pudo leer cuenta como duda.
 */
internal suspend fun quedoEnDuda(
    libreta: Libreta, folio: AttemptId, alcanceDeLaApp: CoroutineScope, io: CoroutineDispatcher = Dispatchers.IO,
): Boolean {
    val lectura = alcanceDeLaApp.async(io) { runCatching { libreta.buscar(folio) } }
    val fila = (withTimeoutOrNull(LECTURA_MS) { lectura.await() } ?: return true).getOrElse { return true } ?: return false
    return fila.servidorEvidencia != null ||
        fila.estado !in setOf(EstadoDelIntento.RECHAZADO, EstadoDelIntento.NO_SALIO, EstadoDelIntento.NO_SE_COBRO)
}

/** El corte del motor en el alcance de la app, esperado a lo más [CORTE_MS]: `null` = no contestó (o lanzó). */
internal suspend fun cortarConTope(
    alcanceDeLaApp: CoroutineScope, io: CoroutineContext, cortar: suspend () -> ResultadoDelCorte,
): ResultadoDelCorte? {
    val corte = alcanceDeLaApp.async(io) { runCatching { cortar() }.getOrNull() }
    return withTimeoutOrNull(CORTE_MS) { corte.await() }
}

/**
 * El final de un `CORTADO`: «No se pudo preparar el cobro.». Pero a un folio que ya había terminado sin salir el motor también le
 * contesta `CORTADO`, y ya sin límite propio (vuelve el del toque, vencido si tecleó el NIP): si su fila dice por qué, ése es el final. Sin
 * porqué (la tecla roja), «No se cobró» sólo si entró el chip ([RelojDelCobro.conChip]): sin contacto se queda el texto de hoy.
 * Cuando la propia pantalla corta un chip ya leído (su `Leida` + 15 s) también es «No se cobró»: ese veto deja la fila en
 * `NO_SALIO(INTERRUMPIDO)`, sin porqué, y ya no puede salir.
 */
private suspend fun finalDelCorte(
    libreta: Libreta, reloj: RelojDelCobro, alcanceDeLaApp: CoroutineScope, io: CoroutineDispatcher,
): FinalDelMotor {
    val lectura = alcanceDeLaApp.async(io) { runCatching { libreta.buscar(reloj.folio) }.getOrNull() }
    val fila = withTimeoutOrNull(LECTURA_MS) { lectura.await() }
    return porElTexto(fila, vivo = false, flujoTerminado = true, reloj.folio)
        ?.takeIf { it is FinalDelMotor.NoSeCobroPor || (it == FinalDelMotor.NoSeCobro && reloj.conChip) }
        ?: FinalDelMotor.NoSePudo(antesDelBanco = true)
}

/** La pantalla nunca se detiene por quien la escucha; si lanza, queda su clase (nunca el mensaje). */
private fun paso(alPaso: (PasoDelMotor) -> Unit, folio: String, p: PasoDelMotor) {
    runCatching { alPaso(p) }.onFailure {
        Timber.w("🧾 [Motor] quien escucha %s lanzó | folio=…%s | %s", p, folio.takeLast(4), it.javaClass.simpleName)
    }
}
