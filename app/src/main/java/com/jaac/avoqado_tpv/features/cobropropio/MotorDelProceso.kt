package com.jaac.avoqado_tpv.features.cobropropio

import android.content.Context
import android.os.SystemClock
import androidx.room.RoomDatabase
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.crearMotorDeCobro
import com.avoqado.cobropropio.motor.entregarReportesSinMotor
import com.avoqado.motorlab.LectorPax
import com.avoqado.motorlab.PaxDeLaTerminal
import com.avoqado.motorlab.RedDelLaboratorio
import com.avoqado.motorlab.llaveDeHuellas
import com.example.clean_lib_services.shared_tools.constants.ApiConstants
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.payment.data.ledger.FilaSinPareja
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_AUTORIZANDO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_INDETERMINADO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_PREPARANDO
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.ContinuationInterceptor

/**
 * El motor propio del PROCESO (v4, Task 5). Una sola [Libreta] sobre la base de la app y un solo motor, que se arma la primera
 * vez que la bandera del SERVIDOR trae una afiliación. Su vuelta, con o sin motor, cierra lo que quedó abierto y entrega los
 * reportes, barre las ventas que el motor nunca anotó, pide la pasada de los aprobados sin registrar y anota quién usará el
 * lector en el siguiente arranque. Nunca vende: armar sólo construye el lector; qué venta va por el motor lo decide quien cobra.
 */
@Singleton
class MotorDelProceso @Inject constructor(
    @ApplicationContext private val contexto: Context,
    private val deviceInfoManager: DeviceInfoManager,
    private val config: TerminalConfigRepository,
    private val db: AvoqadoDatabase,
    private val marcaDelFinal: MarcaDelFinal,
    private val tokenDeLaTerminal: TokenDeLaTerminal,
    private val lectorDelProceso: LectorDelProceso,
    /** La URL de la API que usa la app de verdad (`NetworkModule.provideBaseUrl()`): el motor sólo toma su origen. */
    private val urlBase: String,
) {
    /** Los folios de las ventas del motor que corren en este proceso; el alta y la baja son de quien cobra. */
    val enCurso: MutableSet<String> = ConcurrentHashMap.newKeySet()

    internal val red: Red by lazy { RedDelLaboratorio(contexto) }
    internal val lector: LectorPax by lazy { LectorPax(PaxDeLaTerminal(contexto), red) }

    internal var alcance: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var fabrica: (Identidad, Libreta, String) -> MotorDeCobro = { identidad, libreta, url ->
        crearMotorDeCobro(
            contexto, identidad, lector, red, CredencialDelCliente(ApiConstants.USER_NAME_CORE, ApiConstants.USER_PASSWORD_CORE), url,
            tokenDeLaTerminal, null, llaveDeHuellas(contexto.noBackupFilesDir), libreta,
        )
    }
    /** Sin reportes pendientes no arma nada (ni la cola ni su cliente HTTP): la vuelta pasa por aquí en toda la flota. */
    internal var entregarSinMotor: suspend (Libreta) -> Int = { libreta ->
        if (libreta.pendientesDeReporte().isEmpty()) 0 else entregarReportesSinMotor(libreta, ambiente, origen, tokenDeLaTerminal, null)
    }
    internal var synchronous: () -> Int = { synchronousDelDisco(db) }

    /** Monotónico: sólo mide cuándo se pidió la última pasada de cada aprobado. */
    internal var reloj: () -> Long = SystemClock::elapsedRealtime

    private val produccion = BuildConfig.BLUMON_ENV == "PROD"
    private val ambiente = if (produccion) Ambiente.PRODUCCION else Ambiente.SANDBOX
    private val origen by lazy { origenDelServidor(urlBase) }
    private val libretaDelProceso by lazy { Libreta.sobre(db, db.libretaDao(), marcaDelFinal, alAnotar = ::sesionSigueAbierta) }

    /**
     * Task 16 (DP3, C16): dentro de la transacción de `anotar` de cada venta. Una venta de Caja (`MANAGED`) sólo se anota con SU
     * sesión todavía `OPEN`: si la cerraron entre «Cobrar» y anotar, ninguna fila y el motor contesta `NoSalioAlBanco`. Las demás
     * (`NO_SHIFT_SYSTEM`) no dependen de una sesión.
     */
    internal fun sesionSigueAbierta(fila: IntentoEntity): Boolean = sesionDeCajaAbierta(db, fila)

    /** Pone en fila armar el motor y `recuperarSinMotor` (`exigirSinMotor` no es atómico con el armado). */
    private val candado = Mutex()
    /**
     * Ronda 1 (I2): una entrega de reportes a la vez en el proceso (la de la vuelta, con o sin motor, y la recuperación del
     * armado). Nunca se toma dentro de [candado]: armar no espera una entrega HTTP.
     */
    private val unaEntrega = Mutex()
    private val calentando = AtomicBoolean(false)
    private var armado: Pair<AfiliacionDelMotor, MotorDeCobro>? = null
    private var fallo = false

    private val arrancada = AtomicBoolean(false)

    /** De la vuelta: lo último que `commit()` confirmó en ESTE proceso. */
    private var confirmado: DuenoDelLector? = null

    /** De la vuelta: cuándo encoló su última pasada de aprobados, de cualquier folio (por [reloj]); `null` = nunca. */
    private var ultimaPasada: Long? = null

    /** La del proceso: la que recibe el motor y la que recupera sin él. */
    fun libreta(): Libreta = libretaDelProceso

    /**
     * El motor de este proceso: lo arma la primera vez (bajo [candado]) y después lo regresa sólo para la MISMA afiliación;
     * cambiar de caja pide reiniciar la app. `null` si la afiliación no pasaría `POST /fast` o si ya falló una vez en el
     * proceso (sin identidad, sin disco firme o una fábrica que lanzó). Ronda 1 (I2): el motor nace RECUPERANDO; si lo arma quien
     * cobra, aquí mismo se lanza su primera recuperación, que lo suelta sin esperar a la vuelta.
     */
    suspend fun motor(af: AfiliacionDelMotor): MotorDeCobro? = motor(af, recuperaAlArmar = true)

    /** La vuelta arma sin recuperar aquí: su paso «recuperar» va justo después. */
    private suspend fun motor(af: AfiliacionDelMotor, recuperaAlArmar: Boolean): MotorDeCobro? = withContext(despachador()) {
        candado.withLock {
            armado?.let { (conQue, m) -> return@withLock m.takeIf { conQue == af } }
            if (fallo) return@withLock null
            if (!seRegistraEnFast(af)) {
                Timber.i("🧾 [Motor] no se arma: la afiliación no pasaría POST /fast")
                return@withLock null
            }
            armar(af, recuperaAlArmar).also { if (it == null) fallo = true }
        }
    }

    /** Bajo [candado]. `null` = no se pudo: no se vuelve a intentar en este proceso. */
    private fun armar(af: AfiliacionDelMotor, recuperaAlArmar: Boolean): MotorDeCobro? {
        val m = try {
            val identidad = identidadDelMotor(
                af, deviceInfoManager.getSerialNumber(), config.getCachedConfig()?.terminal?.model, BuildConfig.VERSION_NAME, produccion,
            )
            if (identidad == null) {
                Timber.w("🧾 [Motor] no se arma: la serie del aparato o el posId no tienen forma")
                return null
            }
            val firmeza = synchronous()
            if (firmeza < FULL) {
                Timber.w("🧾 [Motor] no se arma: el disco no es firme | synchronous=%d", firmeza)
                return null
            }
            fabrica(identidad, libretaDelProceso, origen).also { Timber.w("🧾 [Motor] armado | synchronous=%d", firmeza) }
        } catch (e: Throwable) {
            // También un `Error` (`UnsatisfiedLinkError`, `ExceptionInInitializerError`): falla para siempre y no llega a la venta.
            Timber.w("🧾 [Motor] no se arma: %s", e.javaClass.simpleName)
            return null
        }
        armado = af to m
        // Suscrito antes de regresar el motor. El colector no bloquea: sólo agenda.
        alcance.launch(start = CoroutineStart.UNDISPATCHED) {
            m.resolucionesTardias.collect { (_, evento) -> if (evento is EventoDeCobro.Aprobado) pedirLaPasada() }
        }
        // Fuera de [candado] (se despacha aparte); si falla, la siguiente vuelta recupera.
        if (recuperaAlArmar) alcance.launch { paso("recuperar al armar") { unaEntrega.withLock { m.recuperar() } } }
        return m
    }

    /** El de [alcance] (IO; en las pruebas, el del reloj virtual): armar nunca corre en el hilo principal. */
    private fun despachador() = alcance.coroutineContext[ContinuationInterceptor] ?: Dispatchers.IO

    /**
     * La vuelta, UNA vez por proceso (`AvoqadoTPVApplication.onCreate`). La primera corre al momento; después espera 5 s mientras
     * la caché del `/config` esté vacía y 60 s en cuanto llega, con o sin afiliación.
     */
    fun arrancar() {
        if (!arrancada.compareAndSet(false, true)) return
        alcance.launch {
            while (true) {
                val conCache = vuelta()
                delay(if (conCache) ESPERA_CON_CACHE else ESPERA_SIN_CACHE)
            }
        }
    }

    /**
     * Regresa si ya había caché del `/config`, para su espera. Nunca lanza (una excepción en [alcance] tumbaría la app): un paso
     * que lanza no detiene a los demás y se reintenta en la siguiente.
     */
    private suspend fun vuelta(): Boolean {
        val cfg = runCatching { config.getCachedConfig() }.getOrNull()
        val af = runCatching { afiliacionDelMotor(cfg) }.getOrNull()
        paso("la marca del lector") { if (cfg != null) anotarElLector(if (af != null) DuenoDelLector.MOTOR else DuenoDelLector.SDK) }
        paso("armar") { if (af != null) motor(af, recuperaAlArmar = false) }
        paso("recuperar") {
            // Sin motor no hay intentos vivos: `recuperarSinMotor` cierra TODO lo abierto. Por eso nunca con el motor armado ni
            // mientras se arma, y la pregunta va dentro del candado. H3: la espera HTTP del reporte va FUERA del candado, así que
            // nunca detiene el armado de una venta; si el motor se arma antes de que salga, `exigirSinMotor` la detiene (este paso
            // lanza y se reintenta en la siguiente vuelta, ya con el motor).
            val m = candado.withLock { armado?.second ?: null.also { libretaDelProceso.recuperarSinMotor() } }
            unaEntrega.withLock { if (m != null) m.recuperar() else entregarSinMotor(libretaDelProceso) }
        }
        paso("calentar") { calentar() }
        paso("barrer") { barrerSinFila() }
        paso("aprobados") { pedirPasadaDeAprobados() }
        return cfg != null
    }

    /**
     * 9e #2: con el motor armado, pide su sesión antes de la primera venta (la guarda va dentro del motor). No se espera: la
     * vuelta sigue; y nunca dos a la vez, aunque la anterior siga colgada con la red lenta.
     */
    private suspend fun calentar() {
        val m = candado.withLock { armado?.second } ?: return
        if (!calentando.compareAndSet(false, true)) return
        alcance.launch(start = CoroutineStart.UNDISPATCHED) { // M-7: el `finally` corre aunque `alcance` ya esté cancelado
            try {
                m.calentar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w("🧾 [Motor] calentar falló (%s)", e.javaClass.simpleName)
            } finally {
                calentando.set(false)
            }
        }
    }

    private inline fun paso(nombre: String, bloque: () -> Unit) {
        runCatching(bloque).onFailure {
            if (it is CancellationException) throw it
            Timber.w("🧾 [Motor] vuelta: %s falló (%s)", nombre, it.javaClass.simpleName)
        }
    }

    /** Paso 0 (dirección B): la marca del lector para el SIGUIENTE arranque; el dueño de este proceso no cambia. */
    private fun anotarElLector(deseado: DuenoDelLector) {
        if (deseado == confirmado) return
        if (lectorDelProceso.anotarParaElSiguiente(deseado)) {
            confirmado = deseado
            Timber.i("🔐 [Lector] el siguiente arranque será del %s", deseado)
        } else {
            Timber.w("🔐 [Lector] la marca del siguiente arranque no se guardó (%s): se reintenta en la siguiente vuelta", deseado)
        }
    }

    /**
     * V22: las ventas del motor abiertas en la app que el motor nunca anotó (sin fila en `intentos`) quedan `DESCARTADA` con
     * `motor_sin_fila`. Las que corren en este proceso ([enCurso]) se respetan sólo si tienen menos de 10 min. Cada una se
     * relee en su propia transacción: si la libreta ya tiene su fila, o es ilegible, no se toca.
     */
    internal suspend fun barrerSinFila() {
        val dao = db.paymentAttemptDao()
        for (f in dao.filasDelMotorSinFila(MARCA_DEL_MOTOR)) {
            if (corriendo(f)) continue
            runCatching {
                db.runInTransaction(Callable {
                    libretaDelProceso.buscar(AttemptId(f.attempt_id)) == null && !corriendo(f) &&
                        dao.casWithErrorAhora(f.attempt_id, VIVOS, STATE_DESCARTADA, System.currentTimeMillis(), "motor_sin_fila") == 1
                })
            }
                .onSuccess { if (it) Timber.w("🧾 [Motor] cerrada: el motor nunca la anotó | folio=…%s", f.attempt_id.takeLast(4)) }
                .onFailure { Timber.w("🧾 [Motor] barrido: no se tocó (%s) | folio=…%s", it.javaClass.simpleName, f.attempt_id.takeLast(4)) }
        }
    }

    /** Corre en este proceso y todavía no lleva 10 min: un alta perdida nunca la aparta más que el barrido viejo. */
    private fun corriendo(f: FilaSinPareja) = f.attempt_id in enCurso && System.currentTimeMillis() - f.created_at < DIEZ_MINUTOS

    /**
     * El respaldo del aviso de `resolucionesTardias`: mientras haya ventas del motor aprobadas y sin registrar, pide UNA pasada de
     * la recuperación de aprobados si la última que encoló la vuelta, de cualquier folio, fue hace [ESPERA_ENTRE_PASADAS] o más
     * (o nunca). `runApprovalFollowUp` no acusa el encolado: uno perdido se vuelve a pedir a los 3 min; uno que lanzó no se
     * anota, y la vuelta siguiente lo vuelve a pedir.
     */
    internal suspend fun pedirPasadaDeAprobados() {
        val ahora = reloj()
        val ultima = ultimaPasada
        if (ultima != null && ahora - ultima < ESPERA_ENTRE_PASADAS) return
        if (db.paymentAttemptDao().filasDelMotorAprobadasSinRegistrar(MARCA_DEL_MOTOR).isEmpty()) return
        if (pedirLaPasada()) ultimaPasada = ahora
    }

    /** `true` si `runApprovalFollowUp` no lanzó. */
    private fun pedirLaPasada(): Boolean =
        runCatching { LedgerSweepScheduler.runApprovalFollowUp(contexto, LedgerApprovalRecovery.ESPERA_MS + LedgerApprovalRecovery.MARGEN_MS) }
            .onFailure { Timber.w("🧾 [Motor] no se pudo pedir la pasada de aprobados (%s)", it.javaClass.simpleName) }
            .isSuccess
}

/**
 * V14: pide `synchronous=FULL` en la conexión que escribe y regresa el valor que quedó, leído DENTRO de una transacción (en WAL,
 * una lectura suelta puede ir a otra conexión del pool, con su propio valor). 2 = FULL, 3 = EXTRA.
 */
internal fun synchronousDelDisco(db: RoomDatabase): Int {
    db.openHelper.writableDatabase.query("PRAGMA synchronous=FULL").use { it.moveToFirst() }
    return db.runInTransaction(Callable {
        db.openHelper.writableDatabase.query("PRAGMA synchronous").use { if (it.moveToFirst()) it.getInt(0) else -1 }
    })
}

/** El disco del motor es firme: `synchronous` FULL o más en la conexión que escribe. */
internal fun discoFirme(db: RoomDatabase): Boolean = synchronousDelDisco(db) >= FULL

private const val FULL = 2
private const val ESPERA_SIN_CACHE = 5_000L
private const val ESPERA_CON_CACHE = 60_000L
private const val DIEZ_MINUTOS = 10 * 60_000L

/** Mayor que `LedgerApprovalRecovery.ESPERA_MS + MARGEN_MS` (135 s): así la cadena `APPEND_OR_REPLACE` de las pasadas no crece. */
internal const val ESPERA_ENTRE_PASADAS = 3 * 60_000L

/** Los estados de la app que el barrido puede cerrar: los mismos de `filasDelMotorSinFila`. */
private val VIVOS = listOf(STATE_PREPARANDO, STATE_KERNEL_ACTIVO, STATE_AUTORIZANDO, STATE_INDETERMINADO)

/** Task 16 (DP3, C16): la regla de [MotorDelProceso.sesionSigueAbierta], sobre la base de la app (también la usa el banco de pruebas). */
internal fun sesionDeCajaAbierta(db: AvoqadoDatabase, fila: IntentoEntity): Boolean {
    if (fila.shiftMembership != "MANAGED") return true
    val sesion = fila.localShiftSessionId ?: return false
    return db.localShiftSessionDao().sesionAbierta(fila.venueId, sesion) > 0
}
