package com.jaac.avoqado_tpv.features.cobropropio

import android.content.Context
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
import com.avoqado.cobropropio.motor.Ocupacion
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.cobropropio.motor.crearMotorDeCobro
import com.avoqado.cobropropio.motor.entregarReportesSinMotor
import com.avoqado.motorlab.AvisoDelLector
import com.avoqado.motorlab.LectorPax
import com.avoqado.motorlab.PaxDeLaTerminal
import com.avoqado.motorlab.RedDelLaboratorio
import com.avoqado.motorlab.RelojesDelLector
import com.avoqado.motorlab.llaveDeHuellas
import com.example.clean_lib_services.shared_tools.constants.ApiConstants
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.ContinuationInterceptor

/** Hito 3, entrega 4: qué hace falta para que el lector sea de quien dice el apagador ([MotorDelProceso.prepararElSiguienteArranque]). */
enum class SiguienteArranque {
    /** El lector de este proceso ya es de quien debe: no hay nada que reiniciar. */
    YA_ESTA,

    /** La marca del siguiente arranque quedó en disco y es de otro: falta reiniciar. */
    REINICIAR,

    /** Se pidió el motor y esta terminal no lo pudo armar: sigue el SDK. */
    NO_SE_ARMO,

    /** No se pudo leer la configuración o guardar la marca, o no contestó a tiempo: se vuelve a pedir. */
    TODAVIA_NO,
}

/**
 * El motor propio del PROCESO (v4, Task 5). Una sola [Libreta] sobre la base de la app y un solo motor, que se arma la primera
 * vez que la bandera del SERVIDOR trae una afiliación. Su vuelta, con o sin motor, cierra lo que quedó abierto y entrega los
 * reportes, registra en `/fast` los aprobados del motor que `intentos` tiene sin registrar y anota quién usará el lector en el
 * siguiente arranque. Nunca vende: armar construye el lector y, si en este arranque ya es del motor, mira la ranura; qué venta va
 * por el motor lo decide quien cobra.
 */
@Singleton
class MotorDelProceso @Inject constructor(
    @ApplicationContext private val contexto: Context,
    private val deviceInfoManager: DeviceInfoManager,
    private val config: TerminalConfigRepository,
    private val db: AvoqadoDatabase,
    /** Task 17: el registro de los aprobados del motor. `Lazy` porque [LedgerApprovalRecovery] también pide este motor. */
    private val aprobados: dagger.Lazy<LedgerApprovalRecovery>,
    private val tokenDeLaTerminal: TokenDeLaTerminal,
    private val lectorDelProceso: LectorDelProceso,
    /** La URL de la API que usa la app de verdad (`NetworkModule.provideBaseUrl()`): el motor sólo toma su origen. */
    private val urlBase: String,
) {
    internal val red: Red by lazy { RedDelLaboratorio(contexto) }
    /** Fallas a propósito, sólo en un APK depurable. Perezosa: la app no lee el disco al arrancar. */
    private val qa by lazy { CompuertasDeQa(contexto.noBackupFilesDir) }
    internal var crearLector: () -> LectorPax = {
        LectorPax(
            PaxDeLaTerminal(contexto), red,
            relojes = if (qa.vigiaCorto) RelojesDelLector(tramoDelKernelMs = 300, nipMs = 300) else RelojesDelLector(),
        )
    }
    internal val lector: LectorPax by lazy {
        crearLector().also { nuevo ->
            alcance.launch { nuevo.aviso.collect { aviso.value = it } }
            alcance.launch { nuevo.soloAntena.collect { sinChip.value = it != null } }
            alcance.launch { recordarQueSeAcerca(nuevo.esperaReembolso) { sinAcercar.value = it } }
        }
    }

    private val aviso = MutableStateFlow<AvisoDelLector>(AvisoDelLector.Nada)
    private val sinChip = MutableStateFlow(false)
    /** Bloque 2 (P11): lo que pide [lector]. Copia del proceso, como [soloAntena]: mirarla no lo crea. */
    internal val avisoDelLector: StateFlow<AvisoDelLector> = aviso.asStateFlow()
    /** La venta viva quedó sin chip: sólo se puede acercar la tarjeta. */
    internal val soloAntena: StateFlow<Boolean> = sinChip.asStateFlow()
    private val sinAcercar = MutableStateFlow(false)
    /** hz:c833ea6b:D3: ver [recordarQueSeAcerca]. En el proceso y no en la pantalla: salir y volver no reinicia la cuenta ni repite el pitido. */
    internal val nadieLaAcerco: StateFlow<Boolean> = sinAcercar.asStateFlow()

    internal var alcance: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var fabrica: (Identidad, Libreta, String) -> MotorDeCobro = { identidad, libreta, url ->
        crearMotorDeCobro(
            contexto, identidad, lector, red, CredencialDelCliente(ApiConstants.USER_NAME_CORE, ApiConstants.USER_PASSWORD_CORE), url,
            tokenDeLaTerminal, null, llaveDeHuellas(contexto.noBackupFilesDir), libreta,
            abrirChip = true,
            perderLaRespuesta = qa::perderLaRespuesta.takeIf { qa.depurable },
        )
    }
    /** Sin reportes pendientes no arma nada (ni la cola ni su cliente HTTP): la vuelta pasa por aquí en toda la flota. */
    internal var entregarSinMotor: suspend (Libreta) -> Int = { libreta ->
        if (libreta.pendientesDeReporte().isEmpty()) 0 else entregarReportesSinMotor(libreta, ambiente, origen, tokenDeLaTerminal, null)
    }
    internal var synchronous: () -> Int = { synchronousDelDisco(db) }

    private val produccion = BuildConfig.BLUMON_ENV == "PROD"
    private val ambiente = if (produccion) Ambiente.PRODUCCION else Ambiente.SANDBOX
    private val origen by lazy { origenDelServidor(urlBase) }
    private val libretaDelProceso by lazy { Libreta.sobre(db, db.libretaDao(), alAnotar = ::sesionSigueAbierta, alCancelar = { guardarLaDevolucion(db, it) }) }

    /**
     * Task 16 (DP3, C16): dentro de la transacción de `anotar` de cada venta. Una venta de Caja (`MANAGED`) sólo se anota con SU
     * sesión todavía `OPEN`: si la cerraron entre «Cobrar» y anotar, ninguna fila y el motor contesta `NoSalioAlBanco`. Las demás
     * (`NO_SHIFT_SYSTEM`) no dependen de una sesión. Hito 3: y sólo si ninguna otra venta del motor aparta su cuenta ([laCuentaSigueLibre]) y, si
     * la mandó la tablet, su solicitud sigue abierta ([laSolicitudSigueViva]).
     */
    internal fun sesionSigueAbierta(fila: IntentoEntity): Boolean =
        sesionDeCajaAbierta(db, fila) && laCuentaSigueLibre(db, fila) && laSolicitudSigueViva(db, fila)

    /** Pone en fila armar el motor y `recuperarSinMotor` (`exigirSinMotor` no es atómico con el armado). */
    private val candado = Mutex()
    /**
     * Ronda 1 (I2): una entrega de reportes a la vez en el proceso (la de la vuelta, con o sin motor, y la recuperación del
     * armado). Nunca se toma dentro de [candado]: armar no espera una entrega HTTP.
     */
    private val unaEntrega = Mutex()
    private val calentando = AtomicBoolean(false)
    private val registrando = AtomicBoolean(false)
    @Volatile private var armado: Pair<AfiliacionDelMotor, MotorDeCobro>? = null
    private var fallo = false

    private val arrancada = AtomicBoolean(false)

    /** Bajo [candado]: lo último que `commit()` confirmó en ESTE proceso. */
    private var confirmado: DuenoDelLector? = null

    /**
     * Hito 3 (POS → TPV): el cobro de la tablet que está en el motor. La escribe la pantalla justo antes de `cobrar` y la quita al terminar, si
     * sigue siendo la suya. En memoria a propósito: en un proceso nuevo nadie la está cobrando.
     */
    class SolicitudViva(val requestId: String, val folio: AttemptId, val cortar: suspend () -> ResultadoDelCorte)
    @Volatile var solicitudViva: SolicitudViva? = null

    /** ¿El motor cobra AHORA esa solicitud? Un hecho del proceso, como `PaymentAttemptLedger.hayLectorEnUsoDeLaSolicitud`. */
    fun trabajaEnLaSolicitud(requestId: String): Boolean {
        val viva = solicitudViva?.takeIf { it.requestId == requestId } ?: return false
        return armado?.second?.trabajaEn(viva.folio) == true
    }

    /** ¿El motor está cobrando ahora? El papel que sale solo lo espera, como a una venta del SDK (`PaymentAttemptLedger.hayVentaConElLector`). */
    fun hayVentaConElLector(): Boolean = armado?.second?.ocupacion?.value == Ocupacion.COBRANDO

    /** ¿Tiene un folio con el banco, el que cobra o el anterior con su reverso? Lo esperan los comandos que cierran la app. */
    fun estaOcupado(): Boolean = armado?.second?.ocupacion?.value.let { it == Ocupacion.COBRANDO || it == Ocupacion.TERMINANDO_ANTERIOR }

    /**
     * El corte de esa solicitud, si el motor la está cobrando; `null` = no. Corre en [alcance]: al vencer el tope sigue su camino, y mientras no se
     * sepa se contesta `SIN_CONFIRMAR`.
     */
    suspend fun cortarLaSolicitud(requestId: String): ResultadoDelCorte? {
        val viva = solicitudViva?.takeIf { it.requestId == requestId } ?: return null
        return cortarConTope(alcance, despachador(), viva.cortar) ?: ResultadoDelCorte.SIN_CONFIRMAR
    }

    /** La del proceso: la que recibe el motor y la que recupera sin él. */
    fun libreta(): Libreta = libretaDelProceso

    /**
     * El motor de este proceso: lo arma la primera vez (bajo [candado]) y después lo regresa sólo para la MISMA afiliación;
     * cambiar de caja pide reiniciar la app. `null` si la afiliación no pasaría `POST /fast` o si ya falló una vez en el
     * proceso (sin identidad, sin disco firme o una fábrica que lanzó). Ronda 1 (I2): el motor nace RECUPERANDO; si lo arma quien
     * cobra, aquí mismo se lanza su primera recuperación, que lo suelta sin esperar a la vuelta.
     */
    suspend fun motor(af: AfiliacionDelMotor): MotorDeCobro? =
        withContext(despachador()) { candado.withLock { elMotor(af, recuperaAlArmar = true) } }

    /** Bajo [candado]. */
    private fun elMotor(af: AfiliacionDelMotor, recuperaAlArmar: Boolean): MotorDeCobro? {
        armado?.let { (conQue, m) -> return m.takeIf { conQue == af } }
        if (fallo) return null
        if (!seRegistraEnFast(af)) {
            Timber.i("🧾 [Motor] no se arma: la afiliación no pasaría POST /fast")
            return null
        }
        return armar(af, recuperaAlArmar).also { if (it == null) fallo = true }
    }

    /**
     * Arma el motor si toca y anota quién usará el lector en el SIGUIENTE arranque (el dueño de este proceso no cambia). Todo bajo [candado],
     * con la configuración de ese momento. Se arma con la bandera, y sin ella si el lector de este proceso ya es del motor: apagarlo no deja a
     * la terminal sin cobrar hasta que reinicie (hito 3, entrega 4). `null` = todavía no se sabe (sin configuración) o la marca no se guardó.
     */
    private suspend fun armarYAnotar(recuperaAlArmar: Boolean): DuenoDelLector? = candado.withLock {
        val cfg = config.getCachedConfig() ?: return@withLock null
        // Primero SDK y MOTOR sólo al final: si armar tumba o cuelga este proceso, el siguiente cobra con el SDK.
        if (armado == null) anotarElLector(DuenoDelLector.SDK)
        val af = afiliacionDelMotor(cfg, conBandera = lectorDelProceso.dueno != DuenoDelLector.MOTOR)
        val armo = af != null && elMotor(af, recuperaAlArmar) != null
        val siguiente = if (armo && cfg.inHouseSdkEnabled == true) DuenoDelLector.MOTOR else DuenoDelLector.SDK
        siguiente.takeIf { anotarElLector(it) }
    }

    /**
     * Hito 3, entrega 4: lo que hace el comando de prender o apagar. Relee el `/config` y arma y anota como la vuelta. Con tope: un armado
     * colgado no se corta, pero tampoco se espera.
     */
    suspend fun prepararElSiguienteArranque(tope: Long = TOPE_DEL_ARRANQUE_MS): SiguienteArranque {
        val trabajo = alcance.async(despachador()) {
            runCatching {
                if (config.fetchConfig(deviceInfoManager.getSerialNumber()).isFailure) return@runCatching null
                val siguiente = armarYAnotar(recuperaAlArmar = true)
                when {
                    siguiente == null -> null
                    siguiente != lectorDelProceso.dueno -> SiguienteArranque.REINICIAR
                    siguiente == DuenoDelLector.SDK && config.getCachedConfig()?.inHouseSdkEnabled == true -> SiguienteArranque.NO_SE_ARMO
                    else -> SiguienteArranque.YA_ESTA
                }
            }.getOrNull()
        }
        return withTimeoutOrNull(tope) { trabajo.await() } ?: SiguienteArranque.TODAVIA_NO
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
        // P7 bis: así la tarjeta que entre antes de la primera venta ya es de ella. En el arranque en que se prende la bandera, el lector
        // todavía es del SDK de Blumon: tocar la PAX chocaría con él.
        if (lectorDelProceso.dueno == DuenoDelLector.MOTOR) lector.alistar()
        // Suscrito antes de regresar el motor. El colector no bloquea: sólo agenda.
        alcance.launch(start = CoroutineStart.UNDISPATCHED) {
            // Revisión final A5: el «Cobrado» tardío pide la pasada que registra desde `intentos`, de la sucursal de SU folio.
            // Arreglo r2 (B.1): al momento; si la pantalla también registra ese folio, las dos esperan el MISMO registro.
            m.resolucionesTardias.collect { (id, evento) ->
                if (evento is EventoDeCobro.Aprobado) paso("aprobado tardío") { pedirPasadaDeAprobados(sucursalDe(id)) }
                // Hito 3 (D-8): el banco devolvió cuando la pantalla ya había dicho su final: el renglón ya está escrito y lo sube la cola.
                if (evento is EventoDeCobro.Cancelada) paso("reembolso tardío") { PaymentSyncScheduler.runNow(contexto) }
            }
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
        paso("armar y anotar el lector") { armarYAnotar(recuperaAlArmar = false) } // su paso «recuperar» va justo después
        paso("recuperar") {
            // Sin motor no hay intentos vivos: `recuperarSinMotor` cierra TODO lo abierto. Por eso nunca con el motor armado ni
            // mientras se arma, y la pregunta va dentro del candado. H3: la espera HTTP del reporte va FUERA del candado, así que
            // nunca detiene el armado de una venta; si el motor se arma antes de que salga, `exigirSinMotor` la detiene (este paso
            // lanza y se reintenta en la siguiente vuelta, ya con el motor).
            val m = candado.withLock { armado?.second ?: null.also { libretaDelProceso.recuperarSinMotor() } }
            unaEntrega.withLock { if (m != null) m.recuperar() else entregarSinMotor(libretaDelProceso) }
        }
        paso("calentar") { calentar() }
        paso("aprobados") { pedirPasadaDeAprobados(cfg?.terminal?.venueId) }
        return cfg != null
    }

    /**
     * 9e #2: con el motor armado, pide su sesión antes de la primera venta (la guarda va dentro del motor). No se espera: la
     * vuelta sigue; y nunca dos a la vez, aunque la anterior siga colgada con la red lenta. Con el lector del SDK no hay venta que
     * adelantar, y pedir llaves del motor no debe estorbarle a las del SDK, que es el que cobra.
     */
    private suspend fun calentar() {
        if (lectorDelProceso.dueno != DuenoDelLector.MOTOR) return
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

    /** Bajo [candado]: la marca del lector para el SIGUIENTE arranque. ¿Quedó en disco? */
    private fun anotarElLector(deseado: DuenoDelLector): Boolean {
        if (deseado == confirmado) return true
        if (lectorDelProceso.anotarParaElSiguiente(deseado)) {
            confirmado = deseado
            Timber.i("🔐 [Lector] el siguiente arranque será del %s", deseado)
            return true
        }
        confirmado = null // un `false` ya cambió la memoria de las preferencias: la siguiente se escribe, sea cual sea
        Timber.w("🔐 [Lector] la marca del siguiente arranque no se guardó (%s): se reintenta en la siguiente vuelta", deseado)
        return false
    }

    /**
     * Task 17: la vuelta registra desde `intentos`. Si [venueId] (la sucursal del `/config`) tiene aprobados del motor con el
     * registro pendiente y sin arriendo vigente (`LibretaDao.candidatosAlRegistro`), lanza UNA pasada de
     * [LedgerApprovalRecovery.recoverDelMotor] fuera de la vuelta (sus POST no la detienen) y nunca dos a la vez. Cada folio
     * respeta su arriendo (`pausaBlumon`): pedirla en cada vuelta no repite un POST.
     */
    internal fun pedirPasadaDeAprobados(venueId: String?) {
        if (venueId == null || db.libretaDao().candidatosAlRegistro(venueId, System.currentTimeMillis()).isEmpty()) return
        if (!registrando.compareAndSet(false, true)) return
        alcance.launch(start = CoroutineStart.UNDISPATCHED) { // como `calentar`: el `finally` corre aunque `alcance` ya esté cancelado
            try {
                aprobados.get().recoverDelMotor(venueId, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w("🧾 [Motor] la pasada de aprobados falló (%s)", e.javaClass.simpleName)
            } finally {
                registrando.set(false)
            }
        }
    }

    /** Hito 3 (D-8): ¿esa venta se puede devolver con el motor de esta terminal? */
    internal suspend fun ventaParaDevolver(pedido: PaymentContext.RefundPayment): VentaParaDevolver =
        withContext(Dispatchers.IO) { ventaParaDevolver(db.libretaDao(), pedido) }

    /** Con el lector del SDK: por qué no se devuelve esa venta (el motor ya la devolvió o no sabe), o `null`. */
    internal suspend fun devolucionQueEstorba(pedido: PaymentContext.RefundPayment): String? =
        withContext(Dispatchers.IO) { devolucionDelMotorQueEstorba(db.libretaDao(), pedido) }

    /** La sucursal del folio en `intentos`; si no se puede leer, la del `/config`. Lee la base: fuera del hilo principal. */
    private fun sucursalDe(id: AttemptId): String? =
        runCatching { db.libretaDao().buscar(id.valor)?.venueId }.getOrNull() ?: runCatching { config.getCachedConfig()?.terminal?.venueId }.getOrNull()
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
private const val TOPE_DEL_ARRANQUE_MS = 15_000L

/** Task 16 (DP3, C16): la regla de [MotorDelProceso.sesionSigueAbierta], sobre la base de la app (también la usa el banco de pruebas). */
internal fun sesionDeCajaAbierta(db: AvoqadoDatabase, fila: IntentoEntity): Boolean {
    if (fila.shiftMembership != "MANAGED") return true
    val sesion = fila.localShiftSessionId ?: return false
    return db.localShiftSessionDao().sesionAbierta(fila.venueId, sesion) > 0
}

/**
 * Hito 3 (D-2): ¿ninguna OTRA venta del motor aparta la cuenta de [fila]? Corre dentro de la transacción de `anotar`: la pantalla ya lo preguntó
 * al tocar «Tarjeta», pero la venta pudo esperar a que el motor terminara la anterior, y la anterior pudo ser de esta misma cuenta.
 */
internal fun laCuentaSigueLibre(db: AvoqadoDatabase, fila: IntentoEntity): Boolean {
    val orden = delContexto(fila, "orderId") ?: return true
    return !db.paymentAttemptDao().otraVentaDelMotorCercaLaCuenta("\"orderId\":" + Gson().toJson(orden), fila.attemptId)
}

/**
 * Hito 3 (POS → TPV): ¿la solicitud de la tablet que lleva [fila] sigue abierta? También dentro de la transacción de `anotar`: o la tablet la
 * canceló antes, y esta venta no se anota, o la fila ya está y el cancel la encuentra. Sin solicitud, `true`.
 */
internal fun laSolicitudSigueViva(db: AvoqadoDatabase, fila: IntentoEntity): Boolean {
    val solicitud = delContexto(fila, "terminalPaymentRequestId") ?: return true
    return db.remotePaymentRequestDao().admiteLaVentaDelMotor(solicitud, fila.attemptId)
}

private fun delContexto(fila: IntentoEntity, campo: String): String? =
    fila.contextoJson?.let { JsonParser.parseString(it).asJsonObject[campo] }?.takeIf { it.isJsonPrimitive }?.asString
