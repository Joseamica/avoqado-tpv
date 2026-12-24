package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeCancelacion
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.fixtures.arrancarEnIpv4
import com.avoqado.cobropropio.fixtures.baseLiteral
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.motor.BlumonDePrueba
import com.avoqado.cobropropio.motor.EjecutorQueMuere
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.crearMotorDeCobroParaPruebas
import com.avoqado.cobropropio.motor.sobreParaPruebas
import com.avoqado.cobropropio.red.EnvioObservado
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.cobropropio.guardarLaDevolucion
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertTrue
import java.io.Closeable
import java.io.File
import java.lang.reflect.Modifier
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor

/**
 * Task 0: el banco de pruebas del motor sobre la base REAL de la app (`AvoqadoDatabase` en un archivo, con WAL), con todo lo
 * que decide inyectado:
 * - el reloj ([reloj]): virtual, monotónico y de pared; sólo avanza cuando la prueba lo dice;
 * - el transporte: el Blumon simulado ([blumon], HTTPS en 127.0.0.1) y el SERVIDOR simulado ([servidor]); el DNS del motor
 *   sólo resuelve `localhost` ([hosts]);
 * - el ejecutor ([fondo]): nada del motor corre si la prueba no bombea ([bombearHasta]) o avanza ([fondo] `.advanceUntilIdle()`);
 *   Room y la red sí corren en hilos de verdad;
 * - la falla o la pausa dentro de cada transacción de la libreta ([antesDelCommit], con el nombre de la operación);
 * - el proceso ([procesoId]): [reabrir] mata éste y abre otro sobre el mismo archivo, con los mismos simuladores y reloj;
 * - la muerte en una [Compuerta] de la libreta ([copiarEn], Task 4): una copia consistente de la base, que se reabre con [reabrir];
 * - Task 6: la pausa en cada compuerta ([enCompuerta]) y en el emisor de cada envío a Blumon ([antesDeEscribir], [alVaciar]), y
 *   la muerte de verdad: al morir, NADA de este proceso vuelve a correr ([EjecutorQueMuere]), también lo que corre en
 *   `NonCancellable`.
 * - Task 8: la copia en la N-ésima pasada por una compuerta ([copiarEn] con `pasada`), y la invariante 3 en cada venta que
 *   llega al Blumon simulado ([alRecibirVenta]): su fila ya debe estar `ENVIADO` + `PENDIENTE` en el disco; [close] lo revisa.
 * - Task 9 (C11): la lectura de una fila que falla ([alBuscar], en el `buscar` del DAO de la libreta).
 *
 * [fila] lee por OTRA conexión de SQLite al mismo archivo (no por Room): lo que ve es lo que ya quedó en el disco.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BancoSobreLaBase private constructor(
    val archivo: File,
    val procesoId: String,
    private val c: Compartido,
    private val dueno: Boolean,
) : Closeable {

    /** Bloque 2: [lector] y [abrirChip] son del aparato, no del proceso: [reabrir] los conserva. */
    constructor(dir: File, procesoId: String = "p1", lector: LectorDeTarjeta = LectorDePrueba(), abrirChip: Boolean = false) :
        this(File(dir, "app.db"), procesoId, Compartido(lector, abrirChip), dueno = true)

    val reloj: RelojVirtual get() = c.reloj
    val blumon: BlumonDePrueba get() = c.blumon
    val servidor: ServidorSimuladoDispatcher get() = c.servidor

    /** El ejecutor del motor: corre sólo cuando la prueba bombea o avanza su planificador (el del [reloj]). */
    val fondo: TestScope = TestScope(StandardTestDispatcher(c.reloj.planificador))

    /** Corre DENTRO de cada transacción de escritura de la libreta, antes del commit; lanzar la revierte. */
    @Volatile var antesDelCommit: (operacion: String) -> Unit = {}

    /** Task 9 (C11): corre en cada `buscar` del DAO de la libreta, con el folio, ANTES de leer; lanzar es una lectura que falla. */
    @Volatile var alBuscar: (folio: String) -> Unit = {}

    /** Task 6: corre en cada compuerta de la libreta (FUERA de la transacción: antes de abrirla y después del commit). */
    @Volatile var enCompuerta: (cuando: Compuerta, operacion: String) -> Unit = { _, _ -> }

    /** Task 6: el gancho del emisor antes de cada `write` de una petición a Blumon, con los bytes ya escritos (hilo de OkHttp). */
    @Volatile var antesDeEscribir: (bytesEscritos: Long) -> Unit = {}

    /** Task 6: el gancho del emisor antes (`regreso = false`) y después de cada `flush` de una petición a Blumon (hilo de OkHttp). */
    @Volatile var alVaciar: (cuerpoTerminado: Boolean, regreso: Boolean) -> Unit = { _, _ -> }

    val db: AvoqadoDatabase = Room.databaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java, archivo.path)
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .allowMainThreadQueries()
        .build()

    private val excepciones = CopyOnWriteArrayList<Throwable>()

    /** Task 4: las copias pedidas con [copiarEn] que todavía no se hacen, por (operación, compuerta, pasada). */
    private val porCopiar = ConcurrentHashMap<Triple<String, Compuerta, Int>, File>()
    private val copias = AtomicInteger()

    /** Task 8: cuántas veces pasó la libreta de este proceso por cada (operación, compuerta). */
    private val pasadas = ConcurrentHashMap<Pair<String, Compuerta>, Int>()

    /** Task 4: cada compuerta que corrió DENTRO de una transacción (debe quedar vacía: [close] lo revisa). */
    private val dentroDeUnaTransaccion = CopyOnWriteArrayList<String>()

    /** Task 6: el ejecutor de este proceso; al morir deja de correr cualquier cosa suya. */
    private val ejecutor = EjecutorQueMuere(fondo.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)

    /** Supervisado, como el `fondo` de producción: un intento que truena no tumba a los demás. */
    private val alcance = CoroutineScope(
        fondo.coroutineContext + ejecutor + SupervisorJob(fondo.coroutineContext.job) +
            CoroutineExceptionHandler { _, e -> excepciones += e },
    )

    /** El DAO de la base con el gancho [alBuscar]; lo demás pasa tal cual. */
    private val dao: LibretaDao = db.libretaDao().let { base ->
        object : LibretaDao by base {
            override fun buscar(id: String): IntentoEntity? {
                alBuscar(id)
                return base.buscar(id)
            }
        }
    }

    /** Task 16 (DP3): el gancho de `anotar` de la libreta (en producción, la caja de la venta sigue `OPEN`). */
    @Volatile var alAnotar: (IntentoEntity) -> Boolean = { true }

    /** Hito 3 (D-8): el gancho de una cancelación hecha, el MISMO de producción. */
    @Volatile var alCancelar: (IntentoEntity) -> Unit = { guardarLaDevolucion(db, it) }

    val libreta: Libreta = Libreta.sobreParaPruebas(
        db, dao, reloj::ahora, reloj::pared, procesoId, ::alPasar,
        antesDelCommit = { antesDelCommit(it) }, alAnotar = { alAnotar(it) }, alCancelar = { alCancelar(it) },
    )

    val motor: MotorDeCobro = crearMotorDeCobroParaPruebas(
        c.lector, CON_RED, libreta, blumon.url, c.servidorHttp.baseLiteral(), reloj::ahora, reloj::pared, alcance,
        alTerminarReverso = { c.reversos += it },
        antesDeEscribir = { antesDeEscribir(it) },
        alVaciar = { terminado, regreso -> alVaciar(terminado, regreso) },
        abrirChip = c.abrirChip,
    ) { c.hosts += it }

    /** Las ventas que llegaron al Blumon simulado (de todos los procesos del banco). */
    val ventas: Int get() = blumon.simulador.pedidas(VENTA).size

    /** Los `POST …/fast` que llegaron al SERVIDOR simulado. */
    val postsFast: List<RecordedRequest>
        get() = c.alServidor.filter { it.method == "POST" && it.path.orEmpty().substringBefore('?').endsWith("/fast") }

    /** Hito 3: los `POST …/orders/{orderId}` que llegaron al SERVIDOR simulado. */
    val postsOrden: List<RecordedRequest> get() = c.alServidor.filter { it.method == "POST" && "/orders/" in it.path.orEmpty() }

    /** Task 7: la base del SERVIDOR simulado (con barra final), para armar el `FastPaymentRecorder` real de la prueba. */
    val urlDelServidor: String get() = c.servidorHttp.baseLiteral()

    /**
     * Task 8 (invariante 3): cada venta que llegó al Blumon simulado (de todos los procesos), con la fila de su folio tal como
     * estaba en el disco del proceso vivo en ese instante (por [fila]; `null` si no estaba o no se pudo leer).
     */
    val alRecibirVenta: List<Pair<String, IntentoEntity?>> get() = c.alRecibir.map { (folio, f, _) -> folio to f }

    /** Cada nombre que el motor pidió resolver. */
    val hosts: List<String> get() = c.hosts.toList()

    /** Task 3 (C5): cada vuelta del reverso como la midió el emisor (de todos los procesos), también la de cero bytes. */
    val reversos: List<EnvioObservado> get() = c.reversos.toList()

    private var vivo = true

    /** Task 5: el motor nace RECUPERANDO; el del primer proceso se arma aquí. El de [reabrir] lo arma la prueba con [recuperar]. */
    init {
        c.actual = this
        if (dueno) recuperar()
    }

    fun venta(centavos: Int): SolicitudDeVenta =
        SolicitudDeVenta(AttemptId.nuevo(), VENUE, 10_000L + centavos, Origen.VINCULADO_AL_POS, tocadoEn = reloj.ahora())

    fun cobrar(s: SolicitudDeVenta): Deferred<List<EventoDeCobro>> = alcance.async { motor.cobrar(s, Toque(s.id, s.tocadoEn)).toList() }

    /** Hito 3: la devolución de [venta], por el mismo motor. */
    fun cancelar(venta: AttemptId, caja: CajaDelFolio?): Pair<AttemptId, Deferred<List<EventoDeCobro>>> = AttemptId.nuevo().let { folio ->
        folio to alcance.async { motor.cancelar(SolicitudDeCancelacion(folio, VENUE, venta, caja)).toList() }
    }

    fun recuperar(): List<AttemptId> = esperar(alcance.async { motor.recuperar() })

    /** Bombea el ejecutor (sin mover el reloj) hasta que [d] termina. */
    fun <T> esperar(d: Deferred<T>): T {
        bombearHasta("terminó la llamada") { d.isCompleted }
        return d.getCompleted()
    }

    /** Corre lo que toca AHORA en el reloj virtual, una y otra vez, hasta [cond]; con tope de pared para fallar con su nombre. */
    fun bombearHasta(nombre: String, cond: () -> Boolean) {
        val limite = System.nanoTime() + BARRERA * 1_000_000
        while (true) {
            reloj.planificador.runCurrent()
            if (cond()) return
            if (System.nanoTime() > limite) throw AssertionError("la barrera «$nombre» no se liberó en $BARRERA ms")
            Thread.sleep(PASO)
        }
    }

    /** Bombea [ms] de pared sin mover el reloj virtual. */
    fun bombearDurante(ms: Long) {
        val fin = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < fin) {
            reloj.planificador.runCurrent()
            Thread.sleep(PASO)
        }
    }

    /** La fila del folio como está en el DISCO, por otra conexión de SQLite. */
    fun fila(id: AttemptId): IntentoEntity? = SQLiteDatabase.openDatabase(archivo.path, null, SQLiteDatabase.OPEN_READONLY).use { otra ->
        otra.rawQuery("SELECT * FROM intentos WHERE attemptId = ?", arrayOf(id.valor)).use { c -> if (c.moveToFirst()) comoIntento(c) else null }
    }

    /**
     * Task 4 (§8, #12): la muerte en la compuerta [cuando] de [op]. La vez número [pasada] (Task 8; la primera por omisión) que la
     * libreta de este proceso pasa por ahí, copia la base con `VACUUM INTO` por OTRA conexión (no la del motor), y la escritura
     * sigue. Regresa el archivo de la copia, junto a [archivo] (en la carpeta temporal de la prueba); se reabre con [reabrir]. Si
     * esa pasada nunca llega, [close] truena: reabrir una copia que no existe daría una base vacía (un «sin fila» falso).
     */
    fun copiarEn(op: String, cuando: Compuerta, pasada: Int = 1): File =
        File(archivo.parentFile, "copia-${copias.incrementAndGet()}-$op-$cuando-$pasada.db").also {
            check(porCopiar.putIfAbsent(Triple(op, cuando, pasada), it) == null) { "ya hay una copia pedida en $op/$cuando/$pasada" }
        }

    /** La compuerta de la libreta: anota si corrió dentro de una transacción y hace la copia pedida en ella, si la hay. */
    private fun alPasar(cuando: Compuerta, op: String) {
        if (db.inTransaction()) dentroDeUnaTransaccion += "$op/$cuando"
        enCompuerta(cuando, op)
        val pasada = pasadas.merge(op to cuando, 1, Int::plus)!!
        val copia = porCopiar.remove(Triple(op, cuando, pasada)) ?: return
        SQLiteDatabase.openDatabase(archivo.path, null, SQLiteDatabase.OPEN_READONLY).use { it.execSQL("VACUUM INTO ?", arrayOf(copia.path)) }
    }

    /** Este proceso muere (su ejecutor deja de correr y su base se cierra) y otro abre [archivo] con [procesoId]. */
    fun reabrir(archivo: File = this.archivo, procesoId: String = "p2"): BancoSobreLaBase {
        morir()
        return BancoSobreLaBase(archivo, procesoId, c, dueno = false)
    }

    override fun close() {
        morir()
        if (dueno) c.close()
        assertTrue("excepciones que escaparon del ejecutor: $excepciones", excepciones.isEmpty())
        assertTrue("compuertas que corrieron dentro de una transacción: $dentroDeUnaTransaccion", dentroDeUnaTransaccion.isEmpty())
        assertTrue("copias pedidas cuya compuerta nunca pasó: ${porCopiar.keys}", porCopiar.isEmpty())
        if (dueno) {
            // Task 9 (M5): una venta en vuelo de un proceso que ya murió llega cuando lee la base el que vive; si su fila la escribió
            // otro proceso, esa venta no salió del vivo y no se juzga aquí. Una fila ausente sí cuenta (ningún proceso la anotó).
            val sinPendiente = c.alRecibir.filterNot { (_, f, vivo) ->
                (f != null && f.procesoId != vivo) || (f?.estado == EstadoDelIntento.ENVIADO && f.reverso == EstadoDelReverso.PENDIENTE)
            }
            assertTrue("ventas que llegaron a Blumon sin ENVIADO + PENDIENTE en el disco: ${sinPendiente.map { it.first }}", sinPendiente.isEmpty())
        }
    }

    /**
     * Task 6: como un proceso que muere, no como una cancelación. Desde aquí ninguna continuación de este proceso corre (ni sus
     * `finally`, ni lo que va en `NonCancellable`, ni lo que regresa de Room o de OkHttp), y su base se cierra.
     */
    private fun morir() {
        if (!vivo) return
        vivo = false
        ejecutor.muerto = true
        alcance.coroutineContext.job.cancel()
        db.close()
    }

    /** El reloj del banco: monotónico ([ahora]) y de pared ([pared]); [avanzar] mueve los dos y vence lo que tocaba. */
    class RelojVirtual internal constructor(internal val planificador: TestCoroutineScheduler) {
        fun ahora(): Long = planificador.currentTime

        fun pared(): Instant = PARED.plusMillis(planificador.currentTime)

        fun avanzar(ms: Long) {
            planificador.advanceTimeBy(ms)
            planificador.runCurrent()
        }
    }

    /**
     * Lo que sobrevive a un proceso: el reloj, los simuladores y los toques de la tarjeta. Lo cierra el banco original. Task 8: el
     * gancho [alRecibir] lee la fila de cada venta que llega a Blumon en la base del proceso vivo ([actual]); Task 9 (M5): con el
     * `procesoId` de ese proceso.
     */
    private class Compartido(val lector: LectorDeTarjeta, val abrirChip: Boolean) : Closeable {
        val reloj = RelojVirtual(TestCoroutineScheduler().apply { advanceTimeBy(INICIO) })
        @Volatile var actual: BancoSobreLaBase? = null
        val alRecibir = CopyOnWriteArrayList<Triple<String, IntentoEntity?, String?>>()
        val blumon = BlumonDePrueba().apply {
            simulador.alRecibirVenta = { folio ->
                val vivo = actual
                alRecibir += Triple(folio, vivo?.let { runCatching { it.fila(AttemptId(folio)) }.getOrNull() }, vivo?.procesoId)
            }
        }
        val servidor = ServidorSimuladoDispatcher()
        val alServidor = CopyOnWriteArrayList<RecordedRequest>()
        val servidorHttp = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    alServidor += request
                    val ruta = request.path.orEmpty().substringBefore('?')
                    return if ("/reverso/" in ruta || "/orders/" in ruta || ruta.endsWith("/fast")) servidor.dispatch(request) else MockResponse().setResponseCode(404)
                }
            }
            arrancarEnIpv4()
        }
        val hosts = CopyOnWriteArrayList<String>()
        val reversos = CopyOnWriteArrayList<EnvioObservado>()

        override fun close() {
            blumon.close()
            servidorHttp.shutdown()
        }
    }

    /** Una Visa de plástico de prueba (al devolver, como la leyó la PAX al devolver); cada toque trae otro criptograma, también tras reabrir (si no, «lectura repetida»). */
    private class LectorDePrueba : LectorDeTarjeta {
        private val toques = AtomicInteger()

        override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura =
            ResultadoDeLectura.Leida(
                (if (operacion == Operacion.VENTA) LecturasDePrueba.visaPlasticoVenta(importeCentavos) else LecturasDePrueba.visaPlasticoCancelacion(importeCentavos))
                    .toque(toques.incrementAndGet()),
                CierreDelLector.ACREDITADO,
            )

        override fun soltar(folio: AttemptId) = CierreDelLector.NO_SE_ABRIO
    }

    private companion object {
        const val INICIO = 1_000_000L
        const val BARRERA = 10_000L
        const val PASO = 3L
        const val VENUE = "venue-1"
        val PARED: Instant = Instant.parse("2026-12-04T18:00:00Z")
        val CON_RED = object : Red {
            override fun hayRed() = true
        }

        /** Las columnas de `intentos` son los campos de [IntentoEntity], en el orden de su constructor. */
        val CAMPOS = IntentoEntity::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        val CONSTRUCTOR = IntentoEntity::class.java.declaredConstructors.single { it.parameterTypes.toList() == CAMPOS.map { f -> f.type } }

        fun comoIntento(c: Cursor): IntentoEntity = CONSTRUCTOR.newInstance(
            *CAMPOS.map { f ->
                val i = c.getColumnIndexOrThrow(f.name)
                when {
                    c.isNull(i) -> null
                    f.type == String::class.java -> c.getString(i)
                    f.type == java.lang.Long.TYPE || f.type == java.lang.Long::class.java -> c.getLong(i)
                    f.type == java.lang.Integer.TYPE || f.type == java.lang.Integer::class.java -> c.getInt(i)
                    f.type == java.lang.Boolean.TYPE || f.type == java.lang.Boolean::class.java -> c.getInt(i) != 0
                    f.type.isEnum -> c.getString(i).let { n -> f.type.enumConstants.single { (it as Enum<*>).name == n } }
                    else -> throw AssertionError("columna sin leer: ${f.name} (${f.type})")
                }
            }.toTypedArray(),
        ) as IntentoEntity
    }
}

/**
 * Bloque 2: una Mastercard por chip con su NIP bien; el chip gana el sondeo de todo folio que se reservó con chip. No guarda evidencias
 * (contesta lo de omisión del puerto: `null` y lista vacía), como una PAX de verdad después de reiniciar.
 */
internal class LectorDeChipDePrueba : LectorDeTarjeta {
    private val toques = AtomicInteger()
    private val conChip = ConcurrentHashMap.newKeySet<AttemptId>()

    override suspend fun reservar(folio: AttemptId, operacion: Operacion, importeCentavos: Long, chip: Boolean, soloChip: Boolean): Boolean {
        if (chip) conChip += folio
        return true
    }

    override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura =
        ResultadoDeLectura.Leida(LecturasDePrueba.mastercardChipVenta(importeCentavos).toque(toques.incrementAndGet()), CierreDelLector.SIN_ACREDITAR)

    override fun soltar(folio: AttemptId) = CierreDelLector.NO_SE_ABRIO

    override fun sesionDeChip(folio: AttemptId): Boolean = folio in conChip
}
