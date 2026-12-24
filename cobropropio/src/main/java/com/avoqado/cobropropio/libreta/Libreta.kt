package com.avoqado.cobropropio.libreta

import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.room.RoomDatabase
import com.avoqado.cobropropio.blumon.ClaseDelReverso
import com.avoqado.cobropropio.blumon.TIPO_DE_TARJETA
import com.avoqado.cobropropio.cripto.Dukpt
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EvidenciaDelChip
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Task 4 (§8, #12): dónde para una escritura de la libreta, FUERA de su transacción, para que una prueba copie la base
 * (`VACUUM INTO`) como si el proceso muriera ahí. [ANTES_DE_ABRIR] equivale a morir antes del commit (SQLite descarta lo no
 * confirmado); [DESPUES_DEL_COMMIT], a morir justo después de que el commit regresó. Sólo pruebas: producción no pasa ninguna.
 */
@VisibleForTesting
public enum class Compuerta { ANTES_DE_ABRIR, DESPUES_DEL_COMMIT }

internal sealed interface Arbitraje {
    data object Vigente : Arbitraje
    data object Tardia : Arbitraje
    data class YaResuelta(val fila: IntentoEntity) : Arbitraje
    data object Comprometido : Arbitraje
}

/**
 * Task 6, paso 11 de §4: la venta sin respuesta. [RECLAMADO] = compromiso y vuelta 1 en la misma escritura; [INCIERTA] = ya no hay
 * tiempo (o el token de la venta ya contestó 401/403): `NO_SE` sin reverso; [YA_RESUELTA] = la fila ya no es una venta enviada de
 * este proceso sin respuesta (ganó la respuesta tardía, o no es suya).
 */
internal enum class Compromiso { RECLAMADO, INCIERTA, YA_RESUELTA }

/** DP2: `PENDIENTE` es «salió y todavía no se sabe»; para «¿empezó un reverso?» vale lo mismo que `NINGUNO`. */
internal val SIN_REVERSO: Set<EstadoDelReverso> = setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE)

/** El reverso no entró y Blumon lo dice con un código que se reporta `RECHAZADO` al cerrar (`alPlazo` y la huérfana, Task 9). */
internal const val TX_008: String = "TX_008"

/**
 * I3: la fila de la libreta no se puede leer (Room no la convierte, o no pasa la validación de hoy). Mensaje FIJO y sin la
 * excepción original como causa: Room pone el valor crudo en su mensaje (Codex r4 #3). Quien la recibe nunca da un desenlace.
 *
 * Pública porque [Libreta.buscar] la lanza (fase 3, bloque 1). Quien la atrape trata ese folio como «por confirmar», nunca
 * como un desenlace (ni aprobado, ni rechazado, ni «no se cobró», ni «no salió»), y no muestra ni registra la fila. Sólo el
 * módulo la construye.
 */
public class FilaIlegible internal constructor() : IllegalStateException("fila ilegible")

/**
 * Task 9 (corrección #16): SQLite no contestó al leer una fila (base ocupada, E/S, disco): no dice nada de la fila, que puede
 * estar sana. [clase] es el nombre de la excepción de SQLite; el mensaje es FIJO y sin la causa, como [FilaIlegible], para que no
 * viaje texto de SQLite. Pública porque [Libreta.buscar] la lanza: quien la atrape trata el folio como «por confirmar» y puede
 * volver a leerlo. El motor reintenta el guardado (`guardarLeido`). Sólo el módulo la construye.
 */
public class FallaPasajera internal constructor(public val clase: String) : IllegalStateException("falla pasajera de la base")

/** `FolioUsado`: ese id ya tenía fila (venta o cancelación) y no se tocó; se contesta desde ella (regla N). */
internal enum class ResultadoDeAnotarCancelacion { Anotada, YaExiste, SinVentaAprobada, OtroAmbito, FolioUsado }

/**
 * `YaNoAplica`: la PROPIA fila ya no puede salir (no está, no es cancelación, no está `ANOTADO` o la cortaron). `SinVentaAprobada`:
 * la original no existe o ya no es una venta aprobada. `YaExiste`: otra cancelación viva de la misma original (r1 C).
 */
internal enum class ResultadoDeEnviarCancelacion { Enviada, OtraTarjeta, LecturaRepetida, OtroAmbito, YaNoAplica, SinVentaAprobada, YaExiste }

/** Lo único de la lectura que se guarda al salir al banco: formas verificadas y huellas. Amex no gasta contador. */
internal data class DatosDelEnvio(
    val ksnBase: String?,
    val contadorUsado: Long?,
    val marca: Marca?,
    val medio: Medio?,
    val bin: String?,
    val ultimos4: String?,
    val paisEmisor: String?,
    val huellaTarjeta: String?,
    val huellaLectura: String?,
    val entrada: Entrada? = null,
)

/**
 * Lo que la app manda alarmar (otro bloque). `reportePendienteMasViejo` es la hora observada del banco (pared), no la de la cola.
 * Un aviso sin hora nunca se entrega (`ResultadoDelReverso.deLaFila` da null): va aparte en `reportesSinHora`.
 * `filasIlegibles` cuenta las que tienen trabajo abierto (en negativo, Codex r1 #6) y que Room no lee o no pasan la validación.
 */
public data class SaludDeLaLibreta(
    val reportesPendientes: Int,
    val reportePendienteMasViejo: Instant?,
    val reportesSinHora: Int,
    val filasIlegibles: Int,
)

/**
 * La libreta durable del cobro propio. Cada método de escritura es UNA transacción: o queda todo o no queda nada, también
 * si el proceso muere a la mitad. Las transiciones son CAS sobre la fila (el estado esperado se vuelve a leer DENTRO de la
 * transacción). Nunca guarda PAN, banda, tags EMV ni llaves: cada escritura revisa la forma de los campos permitidos y
 * truena sin el valor en el mensaje.
 *
 * Una libreta tiene un solo motor dueño ([tomarDueno]), que vive todo el proceso. `procesoId` es uno por proceso de Android:
 * las filas de un proceso muerto ya no pueden reversar (los datos de la tarjeta vivían en su RAM) y [recuperarAlArrancar]
 * les cierra el envío.
 *
 * r2 familia A: las entradas públicas son [abrir] (una por archivo en el proceso) y, desde la v4, [sobre] (la libreta sobre la
 * base de la app; `MotorDelProceso` guarda una por proceso). Por fuera del módulo sólo se lee ([buscar], [pendientesDeReporte],
 * [salud]), salvo [recuperarSinMotor], que sólo llama `MotorDelProceso` sin motor armado, y las tres del registro `/fast` de un
 * aprobado ([tomarRegistro], [marcarRegistrado] y [soltarRegistro], Task 7), que sólo tocan las columnas del registro. Toda otra
 * escritura, los constructores y [cerrar] son `internal`: ningún estado del cobro cambia sin pasar por el motor, y nadie cierra
 * ni reabre la libreta debajo de un motor vivo.
 */
public class Libreta private constructor(
    /** A3: con la base, cualquiera escribe una fila sin el motor; `@JvmSynthetic` la esconde también de Java. */
    @get:JvmSynthetic internal val db: RoomDatabase,
    /** El DAO de la libreta en esa base (el de su [LibretaDatabase], o el de la base de la app con [sobre]); escondido igual que [db]. */
    @get:JvmSynthetic internal val dao: LibretaDao,
    private val ahora: () -> Long,
    private val relojDePared: () -> Instant,
    /** Sólo las pruebas lo cambian, para simular otro proceso. */
    internal val procesoId: String,
    /** Sólo las pruebas lo usan: corre DENTRO de cada transacción de escritura, antes del commit. */
    private val antesDelCommit: (operacion: String) -> Unit,
    /** Sólo la libreta que abrió su propia base la cierra; la de [sobre] vive en la base de la app. */
    private val cierraLaBase: Boolean,
    /** Task 4: sólo las pruebas la usan; corre FUERA de cada transacción de escritura, antes de abrirla y después del commit. */
    private val compuerta: (Compuerta, String) -> Unit,
    /** DP3: corre DENTRO de la transacción de `anotar` de una VENTA, antes del INSERT; `false` = no se anota (ninguna fila). */
    private val alAnotar: (IntentoEntity) -> Boolean,
    /** Hito 3 (D-8): corre DENTRO de la transacción que deja una cancelación en `CANCELADA`, después del UPDATE; si lanza, no queda hecha. */
    private val alCancelar: (IntentoEntity) -> Unit,
) {
    /** La de hoy, sobre su propia base ([abrir] y las pruebas): mismo orden y mismos valores por defecto. */
    internal constructor(
        db: LibretaDatabase,
        ahora: () -> Long,
        relojDePared: () -> Instant = Instant::now,
        procesoId: String = PROCESO_ID,
        /** Antes de [antesDelCommit]: las pruebas que lo pasan como lambda final siguen igual. */
        compuerta: (Compuerta, String) -> Unit = SIN_COMPUERTA,
        antesDelCommit: (operacion: String) -> Unit = {},
    ) : this(
        db, db.dao(), ahora, relojDePared, procesoId, antesDelCommit, cierraLaBase = true, compuerta, SIEMPRE_ANOTA, NADA_AL_CANCELAR,
    )

    /** Sobre una base ajena (las pruebas nuevas, con argumentos con nombre). La base no se cierra con [cerrar]. */
    internal constructor(
        db: RoomDatabase,
        dao: LibretaDao,
        ahora: () -> Long,
        antesDelCommit: (operacion: String) -> Unit = {},
        procesoId: String = PROCESO_ID,
        /** Task 0: el banco de pruebas de la app (testFixtures) pone aquí su reloj de pared virtual. */
        relojDePared: () -> Instant = Instant::now,
        compuerta: (Compuerta, String) -> Unit = SIN_COMPUERTA,
        alAnotar: (IntentoEntity) -> Boolean = SIEMPRE_ANOTA,
        alCancelar: (IntentoEntity) -> Unit = NADA_AL_CANCELAR,
    ) : this(db, dao, ahora, relojDePared, procesoId, antesDelCommit, cierraLaBase = false, compuerta, alAnotar, alCancelar)

    private val dueno = AtomicBoolean(false)

    /** El motor lo llama en su constructor: un segundo motor sobre la misma libreta truena. */
    internal fun tomarDueno() {
        check(dueno.compareAndSet(false, true)) { "la libreta ya tiene un motor dueño" }
    }

    /**
     * v4 (revisión M2): lo que sólo corre SIN motor ([recuperarSinMotor] y `entregarReportesSinMotor`) truena con un motor
     * armado en esta libreta, antes de escribir o de abrir la red. No es atómico con [tomarDueno]: el `Mutex` de
     * `MotorDelProceso` pone en fila el armado del motor y estas llamadas.
     */
    internal fun exigirSinMotor() {
        check(!dueno.get()) { "la libreta ya tiene un motor dueño: esto sólo corre sin motor" }
    }

    /** Sólo una VENTA: una cancelación entra por [anotarCancelacion], que veta una segunda cancelación viva. */
    internal fun anotar(i: IntentoEntity): Boolean {
        require(i.operacion == Operacion.VENTA) { "una cancelación se anota con anotarCancelacion" }
        return escribir("anotar") { anotarDentro(i) }
    }

    /**
     * La original: `VENTA` + `APROBADO` + `operationNumber`, mismo ámbito y mismo venue; una sola cancelación viva a la vez. Hito 3: también la
     * que la terminal dejó en `NO_SE` y el SERVIDOR ya registró con su pago; su `operationNumber` es [operacionEnAvoqado], y se le escribe a la
     * original en ESTA transacción sólo si la cancelación se admite.
     * El importe, el origen y `vinculado` de la fila salen de la original (quien llama no los sabe).
     *
     * T9, regla N: el folio es de un solo uso. Si ya tiene fila, `FolioUsado` sin tocarla. Si no se admite, su fila queda
     * `NO_SALIO` con su motivo en ESTA transacción, y nunca puede salir después. Esa fila conserva `operacionOriginal` y toma
     * el importe de la original si la original existe y es del mismo venue y ámbito (aunque no sea una venta aprobada); si no,
     * queda en 0 (R14-5).
     */
    internal fun anotarCancelacion(
        i: IntentoEntity, ambito: String, operacionEnAvoqado: Long? = null,
    ): ResultadoDeAnotarCancelacion = escribir("anotarCancelacion") {
        require(i.operacion == Operacion.CANCELACION && i.operacionOriginal != null) { "no es una cancelación" }
        if (fila(i.attemptId) != null) return@escribir ResultadoDeAnotarCancelacion.FolioUsado
        val leida = fila(i.operacionOriginal)
        val o = leida?.let { if (it.operationNumber == null && registradaPorElServidor(it)) it.copy(operationNumber = operacionEnAvoqado) else it }
        val r = when {
            o == null || !esVentaAprobada(o) -> ResultadoDeAnotarCancelacion.SinVentaAprobada
            o.ambito() != ambito || i.ambito() != ambito || o.venueId != i.venueId -> ResultadoDeAnotarCancelacion.OtroAmbito
            cancelacionesDe(o.attemptId).any { it.estado in VETAN_OTRA_CANCELACION } -> ResultadoDeAnotarCancelacion.YaExiste
            else -> ResultadoDeAnotarCancelacion.Anotada
        }
        // R14-5: el importe y el origen de la original sólo si es del MISMO venue y ámbito: nunca se le enseñan a otra sucursal.
        val mismaCasa = o != null && o.ambito() == ambito && i.ambito() == ambito && o.venueId == i.venueId
        val n = if (mismaCasa) i.copy(importeCentavos = o!!.importeCentavos, vinculado = o.vinculado, origen = o.origen) else i
        val motivo = when (r) {
            ResultadoDeAnotarCancelacion.Anotada -> return@escribir r.also {
                if (o != leida) guardar(leida!!, o!!)
                check(anotarDentro(n))
            }
            ResultadoDeAnotarCancelacion.SinVentaAprobada -> MotivoNoSalio.SIN_VENTA_APROBADA
            ResultadoDeAnotarCancelacion.OtroAmbito -> MotivoNoSalio.OTRO_AMBITO
            else -> MotivoNoSalio.CANCELACION_YA_EXISTE
        }
        val t = ahora()
        val cerrada = n.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = motivo, procesoId = procesoId, creadoEnMs = t, actualizadoEnMs = t)
        check(dao.insertar(cerrada.also(::validar)) != -1L)
        r
    }

    /** El mismo CAS `ANOTADO → ENVIADO` que [marcarEnviado], que además vuelve a revisar la original y las huellas (r3 R3-07). */
    internal fun marcarCancelacionEnviada(id: AttemptId, t0: Long, datos: DatosDelEnvio): ResultadoDeEnviarCancelacion =
        escribir("marcarCancelacionEnviada") {
            val c = fila(id)
            val o = c?.operacionOriginal?.let { fila(it) }
            when {
                c == null || c.operacion != Operacion.CANCELACION || c.estado != EstadoDelIntento.ANOTADO ||
                    c.cortarAntesDeSalir -> ResultadoDeEnviarCancelacion.YaNoAplica
                o == null || !esVentaAprobada(o) -> ResultadoDeEnviarCancelacion.SinVentaAprobada
                // Segundo candado: otra cancelación viva de la misma original (aunque haya entrado sin anotarCancelacion).
                cancelacionesDe(o.attemptId).any { it.attemptId != c.attemptId && it.estado in VETAN_OTRA_CANCELACION } ->
                    ResultadoDeEnviarCancelacion.YaExiste
                o.ambito() != c.ambito() || o.venueId != c.venueId -> ResultadoDeEnviarCancelacion.OtroAmbito
                datos.huellaTarjeta == null || datos.huellaTarjeta != o.huellaTarjeta -> ResultadoDeEnviarCancelacion.OtraTarjeta
                // Ronda 2 · S (R15-2): una lectura ya enviada no vuelve a salir en NINGUNA cancelación (otra fila cualquiera).
                datos.huellaLectura == null || dao.existeLectura(datos.huellaLectura, c.attemptId) ->
                    ResultadoDeEnviarCancelacion.LecturaRepetida
                else -> {
                    guardar(c, enviar(c, t0, datos))
                    ResultadoDeEnviarCancelacion.Enviada
                }
            }
        }

    /**
     * El contador DUKPT por base canónica, guardado ANTES de cifrar: `max(siguiente, ultimoDeBlumon + 1)` con histórico, y
     * `ultimoDeBlumon + SALTO_SIN_HISTORIAL` sin él. `null` = agotado (`CONTADOR_AGOTADO`), y no se guarda nada.
     */
    internal fun reservarContador(ksnBase: ByteArray, ultimoDeBlumon: Long): Long? = escribir("reservarContador") {
        val base = Dukpt.baseCanonica(ksnBase)
        val previo = dao.contador(base)
        val c = when {
            ultimoDeBlumon !in 0L..CONTADOR_MAXIMO -> null
            previo == null -> ultimoDeBlumon + SALTO_SIN_HISTORIAL
            else -> maxOf(previo.siguiente, ultimoDeBlumon + 1)
        }
        c?.takeIf { it <= CONTADOR_MAXIMO }?.also { dao.guardarContador(ContadorEntity(base, it + 1)) }
    }

    /**
     * El veto durable de un corte (regla C), en UNA transacción que compite por CAS con `ANOTADO → ENVIADO`. Sin fila, inserta
     * `i` ya como `NO_SALIO(INTERRUMPIDO)`; con fila `ANOTADO`, la pasa a eso; con fila `NO_SALIO`, ya está. `true` = ese folio
     * nunca sale. Cualquier otro estado ⇒ `false`, sin tocar nada. Un `anotar` que llega después pierde contra la fila.
     */
    internal fun vetarPorCorte(i: IntentoEntity): Boolean = escribir("vetarPorCorte") {
        val f = fila(i.attemptId)
        when {
            f == null -> {
                // T9: también una cancelación sin fila (sin original leída, con importe 0: nunca sale).
                val t = ahora()
                val n = vetada(i).copy(procesoId = procesoId, creadoEnMs = t, actualizadoEnMs = t).also(::validar)
                dao.insertar(n) != -1L
            }
            f.estado == EstadoDelIntento.ANOTADO -> guardar(f, vetada(f)).let { true }
            else -> f.estado == EstadoDelIntento.NO_SALIO
        }
    }

    private fun vetada(f: IntentoEntity) =
        f.copy(cortarAntesDeSalir = true, estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO)

    /**
     * t0: el CAS `ANOTADO → ENVIADO` de una VENTA, con el reverso `PENDIENTE` (Task 6, invariante 3: ningún POST de venta sin
     * `ENVIADO` + `PENDIENTE` confirmados). Falla si se pidió cortar. Bloque 1b · fila 11 (R15-2): una lectura que ya
     * está en OTRA fila (venta o cancelación, de cualquier estado), o una sin huella, no sale: la fila queda
     * `NO_SALIO(LECTURA_REPETIDA)` en ESTA transacción (regla N) y regresa `false`. Una cancelación va por [marcarCancelacionEnviada].
     */
    internal fun marcarEnviado(id: AttemptId, t0: Long, datos: DatosDelEnvio): Boolean = escribir("marcarEnviado") {
        val f = fila(id)
        when {
            f == null || f.operacion != Operacion.VENTA || f.estado != EstadoDelIntento.ANOTADO || f.cortarAntesDeSalir -> false
            datos.huellaLectura == null || dao.existeLectura(datos.huellaLectura, f.attemptId) -> {
                guardar(f, f.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.LECTURA_REPETIDA))
                false
            }
            else -> {
                guardar(f, enviar(f, t0, datos).copy(reverso = EstadoDelReverso.PENDIENTE))
                true
            }
        }
    }

    /**
     * DP5 (Task 13): cómo dejó el lector a ESTE folio, en su fila, en el estado que tenga (un corte pudo haberla cerrado mientras
     * leía). Se escribe una vez: si ya tiene uno, no se toca. No cambia estado ni reverso.
     */
    internal fun guardarCierreDelLector(id: AttemptId, cierre: CierreDelLector): Unit = escribir("guardarCierreDelLector") {
        fila(id)?.takeIf { it.lectorCierre == null }?.let { guardar(it, it.copy(lectorCierre = cierre)) }
    }

    /**
     * Bloque 2: lo que el chip de ESTE folio dejó, en el estado y el reverso que tenga la fila, sin tocar nada más (R6). Lo ya escrito
     * no se pisa. `evidencia = null`: sólo el cierre del lector. Una evidencia que no cabe en su `FORMA` (un código del kernel de más de
     * 5 dígitos) se omite y NO lanza: con [validar] lanzaría en cada reintento, para siempre.
     */
    internal fun guardarCierreDelChip(id: AttemptId, evidencia: EvidenciaDelChip?, cierre: CierreDelLector): Unit =
        escribir("guardarCierreDelChip") {
            val texto = evidencia?.aTexto()?.takeIf(EvidenciaDelChip.FORMA::matches)
            fila(id)?.let {
                val n = it.copy(cierreDelChip = it.cierreDelChip ?: texto, lectorCierre = it.lectorCierre ?: cierre)
                if (n != it) guardar(it, n)
            }
        }

    /** CAS genérico: aplica `cambio` sólo si la fila sigue en `desde`. Regresa la fila nueva, o null si no aplicó. */
    internal fun transicionar(id: AttemptId, desde: EstadoDelIntento, cambio: (IntentoEntity) -> IntentoEntity): IntentoEntity? =
        escribir("transicionar") {
            fila(id)?.takeIf { it.estado == desde }?.let { f ->
                val n = cambio(f)
                require(n.attemptId == f.attemptId) { "transicionar no cambia el id" }
                guardar(f, n)
            }
        }

    /**
     * Antes del compromiso (reverso `NINGUNO` o `PENDIENTE`), la aprobación cuenta (`Vigente`): cierra el pendiente y deja el
     * registro `/fast` `PENDIENTE` (Task 6). Después sólo se guarda como evidencia (`Tardia`).
     */
    internal fun guardarAprobacion(
        id: AttemptId, operationNumber: Long, autorizacion: String?, tipoDeTarjeta: String? = null,
    ): Arbitraje = escribir("guardarAprobacion") {
        val f = filaQueExiste(id)
        require(f.operacion == Operacion.VENTA) { "sólo una venta se aprueba" }
        when {
            f.estado in RESUELTOS -> Arbitraje.YaResuelta(f)
            f.estado == EstadoDelIntento.ENVIADO && f.reverso in SIN_REVERSO -> {
                guardar(
                    f,
                    f.copy(
                        estado = EstadoDelIntento.APROBADO, operationNumber = operationNumber, autorizacion = autorizacion,
                        origenDeLaAprobacion = OrigenDeLaAprobacion.BANCO, reverso = EstadoDelReverso.NINGUNO,
                        registro = EstadoDelRegistro.PENDIENTE, tipoDeTarjeta = tipoDeTarjeta,
                    ),
                )
                Arbitraje.Vigente
            }
            else -> {
                if (f.evidenciaTardiaOperacion == null) {
                    guardar(f, f.copy(evidenciaTardiaOperacion = operationNumber, evidenciaTardiaAutorizacion = autorizacion))
                }
                Arbitraje.Tardia
            }
        }
    }

    /** Igual que [guardarAprobacion]: un rechazo después del compromiso no cambia nada y da `Tardia`. */
    internal fun guardarRechazo(id: AttemptId, codigo: String, leyenda: String): Arbitraje = escribir("guardarRechazo") {
        val f = filaQueExiste(id)
        when {
            f.estado in RESUELTOS -> Arbitraje.YaResuelta(f)
            f.estado == EstadoDelIntento.ENVIADO && f.reverso in SIN_REVERSO -> {
                guardar(f, f.copy(estado = EstadoDelIntento.RECHAZADO, codigo = codigo, leyenda = leyenda, reverso = EstadoDelReverso.NINGUNO))
                Arbitraje.Vigente
            }
            else -> Arbitraje.Tardia
        }
    }

    /**
     * El arbitraje de antes (r4 R4-13), sin llamador en el motor desde la Task 6 (lo reemplaza [comprometerYReclamar]); se conserva
     * para las pruebas de la libreta y de la app que arman una fila comprometida. `Comprometido` sólo para quien compromete una
     * venta `ENVIADO` de este proceso sin respuesta guardada; si no, `YaResuelta` con la fila tal como está.
     */
    internal fun comprometerAReversar(id: AttemptId): Arbitraje = escribir("comprometerAReversar") {
        val f = filaQueExiste(id)
        if (f.operacion == Operacion.VENTA && f.estado == EstadoDelIntento.ENVIADO && f.reverso in SIN_REVERSO &&
            f.procesoId == procesoId
        ) {
            guardar(f, f.copy(reverso = EstadoDelReverso.COMPROMETIDO))
            Arbitraje.Comprometido
        } else {
            Arbitraje.YaResuelta(f)
        }
    }

    /**
     * Paso 11 de §4, en UNA transacción que lee [ahora] dentro: una venta `ENVIADO` de este proceso sin respuesta guardada
     * (reverso `PENDIENTE`, `NINGUNO` de una fila vieja, o `COMPROMETIDO` de antes de la Task 6). Con [tokenRechazado] o con
     * `ahora() ≥ t0 + limite` ⇒ `NO_SE` sin reverso ([Compromiso.INCIERTA]; un `COMPROMETIDO` viejo queda `NO_CONCLUYENTE`: no
     * salió ningún POST). Si no ⇒ `RECLAMADO` con la hora del reclamo: el compromiso y la vuelta 1 a la vez. Lo demás no se toca
     * ([Compromiso.YA_RESUELTA]).
     */
    internal fun comprometerYReclamar(
        id: AttemptId,
        t0: Long,
        tokenRechazado: Boolean,
        limite: Long = LIMITE_DEL_COMPROMISO,
    ): Compromiso = escribir("comprometerYReclamar") {
        val f = filaQueExiste(id)
        val suya = f.operacion == Operacion.VENTA && f.estado == EstadoDelIntento.ENVIADO && f.procesoId == procesoId &&
            (f.reverso in SIN_REVERSO || f.reverso == EstadoDelReverso.COMPROMETIDO)
        when {
            !suya -> Compromiso.YA_RESUELTA
            tokenRechazado || ahora() >= t0 + limite -> {
                val sinVuelta = if (f.reverso == EstadoDelReverso.COMPROMETIDO) EstadoDelReverso.NO_CONCLUYENTE else EstadoDelReverso.NINGUNO
                guardar(f, f.copy(estado = EstadoDelIntento.NO_SE, reverso = sinVuelta))
                Compromiso.INCIERTA
            }
            else -> {
                guardar(f, f.copy(reverso = EstadoDelReverso.RECLAMADO, reclamadoEnIso = relojDePared().toString()))
                Compromiso.RECLAMADO
            }
        }
    }

    /** Justo antes de cada POST de reverso de la vuelta 2 en adelante: `NO_CONCLUYENTE` (o un `COMPROMETIDO` viejo) → `RECLAMADO`. */
    internal fun reclamarReverso(id: AttemptId): Boolean = escribir("reclamarReverso") {
        val f = fila(id)
        if (f == null || f.procesoId != procesoId || f.reverso !in RECLAMABLES) false
        else {
            guardar(f, f.copy(reverso = EstadoDelReverso.RECLAMADO, reclamadoEnIso = relojDePared().toString()))
            true
        }
    }

    /**
     * Cierra una vuelta del reverso (desde `RECLAMADO`, o desde `NO_CONCLUYENTE` al techo) en UNA transacción: el reverso,
     * `pudoEntrar` (sólo sube), el último código con su hora observada, el reporte y el estado (r2 R2-11, r3 R3-10). Un
     * `RECHAZADO` con `pudoEntrar` se reporta como `PUDO_ENTRAR`: el SERVIDOR siempre se entera de que un reverso pudo entrar.
     * Task 6: [salio] = el cuerpo de esta vuelta salió completo (`Respuesta.cuerpoVaciado`); `reversoSalio` sólo sube.
     */
    internal fun cerrarVuelta(
        id: AttemptId,
        clase: ClaseDelReverso,
        reportar: ResultadoParaReportar?,
        estado: EstadoDelIntento?,
        salio: Boolean,
    ): Boolean =
        escribir("cerrarVuelta") {
            val f = fila(id)
            if (f == null || (f.reverso != EstadoDelReverso.RECLAMADO && f.reverso != EstadoDelReverso.NO_CONCLUYENTE)) false
            else {
                var n = when (clase) {
                    is ClaseDelReverso.Confirmado -> f.copy(reverso = EstadoDelReverso.CONFIRMADO, horaObservadaIso = clase.hora.toString())
                    is ClaseDelReverso.Rechazado -> f.copy(
                        reverso = EstadoDelReverso.RECHAZADO, ultimoCodigoReverso = clase.codigo, horaObservadaIso = clase.hora.toString(),
                    )
                    is ClaseDelReverso.Reintentar -> f.copy(
                        reverso = EstadoDelReverso.NO_CONCLUYENTE, pudoEntrar = f.pudoEntrar || !clase.pruebaQueNoEntro,
                        ultimoCodigoReverso = clase.codigo, horaObservadaIso = clase.hora.toString(),
                    )
                    ClaseDelReverso.NoEnviado -> f.copy(reverso = EstadoDelReverso.NO_CONCLUYENTE)
                }
                if (reportar != null) {
                    val r = if (reportar == ResultadoParaReportar.RECHAZADO && n.pudoEntrar) ResultadoParaReportar.PUDO_ENTRAR else reportar
                    n = n.copy(
                        reporte = EstadoDelReporte.PENDIENTE, resultadoParaReportar = r,
                        codigoParaReportar = n.ultimoCodigoReverso.takeIf { r == ResultadoParaReportar.RECHAZADO },
                    )
                }
                n = n.copy(reversoSalio = f.reversoSalio || salio)
                guardar(f, if (estado != null) n.copy(estado = estado) else n)
                true
            }
        }

    /** El plazo venció antes del primer reclamo: no salió ningún POST, así que no hay resultado bancario ni reporte (r3 R3-10). */
    internal fun cerrarSinVuelta(id: AttemptId): Boolean = escribir("cerrarSinVuelta") {
        val f = fila(id)
        if (f?.reverso != EstadoDelReverso.COMPROMETIDO) false
        else {
            guardar(f, conReporteSiSalio(f.copy(reverso = EstadoDelReverso.NO_CONCLUYENTE, estado = EstadoDelIntento.NO_SE)))
            true
        }
    }

    /**
     * El acuse del SERVIDOR, en UNA transacción por id (r3 R3-09): cierra el reporte y guarda lo que dijo el SERVIDOR; nunca
     * cambia el estado del intento (bloque S, D-4). Es un CAS: sólo escribe si la fila sigue `PENDIENTE` con el MISMO resultado
     * que se acusa (`acusado`). Un acuse tardío de un reporte viejo nunca marca una obligación más nueva como entregada:
     * regresa null y la fila queda igual. Los valores los decide [ColaDeResultados].
     */
    internal fun aplicarAcuse(
        id: AttemptId,
        acusado: ResultadoParaReportar,
        estadoEnServidor: EstadoDelReversoEnServidor?,
        reporte: EstadoDelReporte,
    ): IntentoEntity? = escribir("aplicarAcuse") {
        require(reporte != EstadoDelReporte.PENDIENTE && reporte != EstadoDelReporte.NO_APLICA) { "un acuse cierra el reporte" }
        fila(id)?.takeIf { it.reporte == EstadoDelReporte.PENDIENTE && it.resultadoParaReportar == acusado }?.let { f ->
            guardar(f, f.copy(estadoEnServidor = estadoEnServidor ?: f.estadoEnServidor, reporte = reporte))
        }
    }

    /**
     * Task 7 (§8.2): el registrador `/fast` toma el folio: CAS sobre un aprobado del motor (`VENTA` + `APROBADO` + registro
     * `PENDIENTE`) cuyo arriendo ya venció en el reloj de PARED ([ahoraParedMs]); lo arrienda hasta [hastaMs] y suma
     * `registroIntentos`. `false` = no es candidato o alguien más lo tiene: no se manda nada. Escribe la base: fuera del hilo
     * principal. Lanza [FilaIlegible] si la fila no se puede leer. hz:6e9bf65f:D8: también toma el que [faltaSuRegistro].
     */
    public fun tomarRegistro(id: AttemptId, ahoraParedMs: Long, hastaMs: Long): Boolean = escribir("tomarRegistro") {
        val f = fila(id)
        val vigente = f?.registroArriendoHastaMs != null && f.registroArriendoHastaMs >= ahoraParedMs
        if (f == null || !(porRegistrar(f) || faltaSuRegistro(f)) || vigente) false
        else {
            guardar(f, f.copy(registroArriendoHastaMs = hastaMs, registroIntentos = f.registroIntentos + 1))
            true
        }
    }

    /**
     * Task 7: el SERVIDOR contestó 2xx: `registro = REGISTRADO` con su pago. Un [pagoId] sin la forma de un id no se guarda (el
     * registro sí: el cobro ya quedó en el SERVIDOR). Arreglo r4: en la MISMA escritura, su [recibo] (texto opaco; nunca se
     * loguea). `false` = ya no estaba por registrar (otro lo registró antes). Arreglo r5 (cambio C): si ese otro fue la evidencia
     * del SERVIDOR con el MISMO pago y la fila no trae recibo, se guarda [recibo] en ella (sólo esa columna) y sigue siendo `false`.
     */
    public fun marcarRegistrado(id: AttemptId, pagoId: String?, recibo: String?): Boolean = escribir("marcarRegistrado") {
        val f = fila(id)
        when {
            f == null -> false
            porRegistrar(f) -> {
                guardar(f, f.copy(
                    registro = EstadoDelRegistro.REGISTRADO, servidorPagoId = pagoId?.takeIf { PAYMENT_ID.matches(it) }, registroRecibo = recibo,
                ))
                true
            }
            else -> {
                if (f.registro == EstadoDelRegistro.REGISTRADO && f.servidorPagoId != null && f.servidorPagoId == pagoId &&
                    f.registroRecibo == null && recibo != null
                ) guardar(f, f.copy(registroRecibo = recibo))
                false
            }
        }
    }

    /**
     * Task 7: el intento no registró (sin respuesta, error del SERVIDOR o contexto incompleto). El arriendo NO se acorta: vence
     * solo, y esa es la pausa antes del siguiente intento; sólo queda la hora en `actualizadoEnMs`. `true` = el folio sigue por
     * registrar.
     */
    public fun soltarRegistro(id: AttemptId): Boolean = escribir("soltarRegistro") {
        val f = fila(id)
        if (f == null || !porRegistrar(f)) false else guardar(f, f).let { true }
    }

    /**
     * Task 16 (C9, C15): el SERVIDOR dice que hay un pago de este folio (aviso del socket o su consulta). Sólo agrega columnas, nunca
     * cambia el estado: `servidorEvidencia = APROBADO` siempre (nunca regresa a `null`); con [pagoId], en la MISMA escritura,
     * `servidorPagoId` y `registro = REGISTRADO` (un [pagoId] sin la forma de un id no se guarda, como en [marcarRegistrado]); sin
     * él, `registro` queda `PENDIENTE` si estaba vacío. `false` = el folio no está en `intentos`. Escribe la base: fuera del hilo
     * principal. Lanza [FilaIlegible] si la fila no se puede leer. hz:6e9bf65f:D8: al pasar a `REGISTRADO`, la pausa y los intentos vuelven a
     * cero: el SERVIDOR ya contesta, y el registro de la terminal sale enseguida ([faltaSuRegistro]).
     */
    public fun guardarEvidenciaDelServidor(id: AttemptId, pagoId: String?): Boolean = escribir("guardarEvidenciaDelServidor") {
        val f = fila(id) ?: return@escribir false
        // Un pago con forma inválida cuenta como sin pago: la fila queda PENDIENTE y la registra el registrador.
        val pago = pagoId?.takeIf { PAYMENT_ID.matches(it) && f.registro != EstadoDelRegistro.REGISTRADO }
        guardar(
            f,
            f.copy(
                servidorEvidencia = EvidenciaDelServidor.APROBADO,
                registro = if (pago != null) EstadoDelRegistro.REGISTRADO else f.registro ?: EstadoDelRegistro.PENDIENTE,
                servidorPagoId = pago ?: f.servidorPagoId,
                registroArriendoHastaMs = f.registroArriendoHastaMs.takeIf { pago == null },
                registroIntentos = if (pago == null) f.registroIntentos else 0,
            ),
        )
        true
    }

    /**
     * Un aprobado del motor por registrar en `/fast`. Task 16 (rutas A1): también la venta que el motor no cerró como `APROBADO`
     * pero de la que el SERVIDOR ya dijo que hay pago (`servidorEvidencia = APROBADO`, sin su id): se registra con el mismo POST
     * idempotente por folio, y así la caja no queda bloqueada para siempre.
     */
    private fun porRegistrar(f: IntentoEntity) = f.operacion == Operacion.VENTA && f.registro == EstadoDelRegistro.PENDIENTE &&
        (f.estado == EstadoDelIntento.APROBADO || f.servidorEvidencia == EvidenciaDelServidor.APROBADO)

    /**
     * hz:6e9bf65f:D8: el aprobado que el SERVIDOR registró por su cuenta (el aviso de Blumon). Ya no obliga a la Caja, pero el registro de la
     * terminal se manda igual, con el mismo folio (no crea otro pago): sólo ella sabe la tarjeta, de donde salen la comisión y la fecha de
     * depósito, y sólo él trae el recibo. Con el recibo guardado se acaba. Una venta que la terminal no oyó aprobar no entra: no sabe si fue
     * débito o crédito. La misma regla está en [LibretaDao.candidatosAlRegistro].
     */
    private fun faltaSuRegistro(f: IntentoEntity) = f.operacion == Operacion.VENTA && f.registro == EstadoDelRegistro.REGISTRADO &&
        f.estado == EstadoDelIntento.APROBADO && f.servidorEvidencia == EvidenciaDelServidor.APROBADO && f.registroRecibo == null

    /**
     * Los avisos `PENDIENTE` al SERVIDOR, en orden; cada fila se lee aparte, con [legible]. Una fila ilegible (Room no la lee,
     * no pasa la validación de hoy o trae un valor desconocido que la deja abierta) nunca se entrega: [buscar] y las escrituras
     * lanzan; los barridos la saltan sin tocarla; `salud()` la cuenta (I3). m1: el listado es sólo de ids; cada fila se vuelve a
     * revisar al leerla, y la que ya no está `PENDIENTE` no se entrega. Lee la base: llámala fuera del hilo principal.
     */
    public fun pendientesDeReporte(): List<IntentoEntity> =
        dao.rowidsPendientesDeReporte().mapNotNull { legible(it)?.takeIf { f -> f.reporte == EstadoDelReporte.PENDIENTE } }

    /**
     * La fila de ese folio, validada, o null si no existe. Una fila ilegible (Room no la lee, no pasa la validación de hoy o
     * trae un valor desconocido que la deja abierta) nunca se entrega: [buscar] y las escrituras lanzan; los barridos la saltan
     * sin tocarla; `salud()` la cuenta (I3).
     *
     * Lee la base: llámala fuera del hilo principal.
     *
     * @throws FilaIlegible si la fila de ese folio existe pero no se puede leer o no pasa la validación: quien llama trata el
     *   intento como «por confirmar», nunca como un desenlace.
     */
    public fun buscar(id: AttemptId): IntentoEntity? = fila(id)

    /**
     * Los números para alarmar ([SaludDeLaLibreta]). Síncrona y de sólo lectura: no cambia ninguna fila. Lee la base: llámala
     * fuera del hilo principal. Cuenta como ilegible todo lo que [legible] salta, sea cual sea la causa.
     */
    public fun salud(): SaludDeLaLibreta {
        // Codex r2: un solo recorrido, leyendo cada fila una vez (`rowidsConTrabajoAbierto` ya incluye los `PENDIENTE`).
        var pendientes = 0
        var sinHora = 0
        var ilegibles = 0
        var masViejo: Instant? = null
        for (rowid in dao.rowidsConTrabajoAbierto()) {
            val f = legible(rowid)
            if (f == null) { ilegibles++; continue }
            if (f.reporte != EstadoDelReporte.PENDIENTE) continue
            pendientes++
            val hora = f.horaObservadaIso?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (hora == null) sinHora++ else if (masViejo == null || hora < masViejo) masViejo = hora
        }
        return SaludDeLaLibreta(pendientes, masViejo, sinHora, ilegibles)
    }

    /**
     * En UNA transacción, para las filas de OTROS procesos (ya muertos) y las de ESTE proceso sin intento vivo en [vivos]
     * (una falla o un `fondo` cancelado las dejó sin camino, r1 R1-5): `ANOTADO` ⇒ `NO_SALIO(INTERRUMPIDO)`, `ENVIADO` ⇒
     * `NO_SE`, reverso `COMPROMETIDO` ⇒ `NO_CONCLUYENTE` sin reporte (no salió ningún POST). Un reverso `RECLAMADO`, o
     * `NO_CONCLUYENTE` con `pudoEntrar`, sin reporte todavía ⇒ `pudoEntrar` y el aviso `PUDO_ENTRAR` con la hora del último
     * reclamo (r4 R4-08). No inventa una respuesta de Blumon. Regresa los ids que cambió. Sin valor por defecto (r2 R2-1): el
     * motor siempre pasa sus vivos; al arrancar, esa lista va vacía. La foto de [vivos] se toma DENTRO de la transacción
     * (r7 C4): un intento que se registra después todavía no puede haber anotado su fila. Una fila ilegible (Room no la lee,
     * no pasa la validación de hoy o trae un valor desconocido que la deja abierta) nunca se entrega: [buscar] y las escrituras
     * lanzan; los barridos la saltan sin tocarla; `salud()` la cuenta (I3).
     */
    internal fun recuperarAlArrancar(vivos: () -> Collection<AttemptId>): List<AttemptId> = escribir("recuperarAlArrancar") {
        dao.rowidsPorRecuperar(procesoId, vivos().map { it.valor })
            .mapNotNull { r -> legible(r)?.let { f -> comoHuerfana(f)?.let { AttemptId(guardar(f, it).attemptId) } } }
    }

    /**
     * v4 (r1 #7): la misma recuperación local que [recuperarAlArrancar], sin motor y sin entregar reportes. Sólo la llama
     * `MotorDelProceso`, mientras el motor no se haya armado en este proceso: sin motor no hay intentos vivos. Con uno armado
     * cerraría los suyos, así que truena sin escribir ([exigirSinMotor]). Escribe la base: llámala fuera del hilo principal.
     */
    public fun recuperarSinMotor(): List<AttemptId> {
        exigirSinMotor()
        return recuperarAlArrancar { emptyList() }
    }

    /**
     * R1-5 (a): un intento de ESTE proceso que una falla dejó a medio camino después de salir se cierra como el de un proceso
     * muerto (ver [recuperarAlArrancar]), en UNA transacción. Regresa la fila como quedó.
     */
    internal fun cerrarHuerfana(id: AttemptId): IntentoEntity? = escribir("cerrarHuerfana") {
        fila(id)?.let { f -> comoHuerfana(f)?.let { guardar(f, it) } ?: f }
    }

    /** El cierre de una fila sin camino; `null` si no hay nada que cerrar. */
    private fun comoHuerfana(f: IntentoEntity): IntentoEntity? {
        var n = f
        if (n.estado == EstadoDelIntento.ANOTADO) n = n.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO)
        if (n.estado == EstadoDelIntento.ENVIADO) n = n.copy(estado = EstadoDelIntento.NO_SE)
        // C1 (Task 6, §5): `ENVIADO + PENDIENTE` es una incierta sin reverso: `NO_SE` + `NINGUNO`, sin reporte.
        if (n.reverso == EstadoDelReverso.PENDIENTE) n = n.copy(reverso = EstadoDelReverso.NINGUNO)
        if (n.reverso == EstadoDelReverso.COMPROMETIDO) {
            n = n.copy(reverso = EstadoDelReverso.NO_CONCLUYENTE)
        } else if (n.reverso == EstadoDelReverso.RECLAMADO || (n.reverso == EstadoDelReverso.NO_CONCLUYENTE && n.pudoEntrar)) {
            n = n.copy(reverso = EstadoDelReverso.NO_CONCLUYENTE, pudoEntrar = true)
            if (n.reporte == EstadoDelReporte.NO_APLICA) {
                n = n.copy(
                    reporte = EstadoDelReporte.PENDIENTE, resultadoParaReportar = ResultadoParaReportar.PUDO_ENTRAR,
                    codigoParaReportar = null, horaObservadaIso = n.reclamadoEnIso,
                )
            }
        } else if (n.reverso == EstadoDelReverso.NO_CONCLUYENTE && n.ultimoCodigoReverso == TX_008 && n.reporte == EstadoDelReporte.NO_APLICA) {
            // Task 9: lo mismo que `alPlazo` con un TX_008 temprano (sin `pudoEntrar`): `RECHAZADO` con su código (la hora ya la guardó la vuelta).
            n = n.copy(reporte = EstadoDelReporte.PENDIENTE, resultadoParaReportar = ResultadoParaReportar.RECHAZADO, codigoParaReportar = TX_008)
        }
        n = conReporteSiSalio(n)
        return if (n == f) null else n
    }

    /**
     * Revisión final B1 (§3, fila «`NO_SE`, `reverso_salio = true` | + reporte»): una `NO_SE` + `NO_CONCLUYENTE` cuyo reverso salió
     * completo y que no tiene reporte lleva el de «sin confirmar» (`PUDO_ENTRAR` ⇒ `SIN_RESPUESTA` ⇒ `reverse_unconfirmed`), el
     * mismo valor que ya entiende el SERVIDOR. No cambia `pudoEntrar` ni lo que ve la cajera («No se cobró», L5).
     */
    private fun conReporteSiSalio(n: IntentoEntity): IntentoEntity =
        if (n.estado != EstadoDelIntento.NO_SE || n.reverso != EstadoDelReverso.NO_CONCLUYENTE || !n.reversoSalio ||
            n.reporte != EstadoDelReporte.NO_APLICA) n
        else n.copy(
            reporte = EstadoDelReporte.PENDIENTE, resultadoParaReportar = ResultadoParaReportar.PUDO_ENTRAR, codigoParaReportar = null,
            horaObservadaIso = n.horaObservadaIso ?: n.reclamadoEnIso,
        )

    /** La saca de las abiertas del proceso (un [abrir] después abre otra) y cierra la base si es suya; la de [sobre] es de la app. */
    internal fun cerrar() {
        synchronized(ABIERTAS) { ABIERTAS.values.remove(this) }
        if (cierraLaBase) db.close()
    }

    /**
     * Una transacción de escritura. Task 4: las [Compuerta] corren FUERA de ella; si la de antes lanza, la transacción no se
     * abre, y si la de después lanza, ya quedó hecha. Ninguna se atrapa.
     */
    private fun <T> escribir(operacion: String, bloque: () -> T): T {
        compuerta(Compuerta.ANTES_DE_ABRIR, operacion)
        return db.runInTransaction(Callable { bloque().also { antesDelCommit(operacion) } })
            .also { compuerta(Compuerta.DESPUES_DEL_COMMIT, operacion) }
    }

    /**
     * El único punto de lectura por folio; si la fila es ilegible (Room no la lee o no pasa [validar]) lanza [FilaIlegible], de
     * mensaje fijo y sin la causa original, que puede traer el valor dañado. Una fila ilegible (Room no la lee, no pasa la
     * validación de hoy o trae un valor desconocido que la deja abierta) nunca se entrega: [buscar] y las escrituras lanzan;
     * los barridos la saltan sin tocarla; `salud()` la cuenta (I3). Task 9: si SQLite no contesta, [FallaPasajera] ([leida]).
     */
    private fun fila(id: String): IntentoEntity? = leida { dao.buscar(id)?.also(::validar) }

    private fun fila(id: AttemptId): IntentoEntity? = fila(id.valor)

    /** Las cancelaciones de [original], cada una validada como en [fila]: si una es ilegible, lanza [FilaIlegible]. */
    private fun cancelacionesDe(original: String): List<IntentoEntity> = leida { dao.cancelacionesDe(original).onEach(::validar) }

    /**
     * Task 9 (corrección #16): una lectura por folio. Si SQLite no contesta (base ocupada, E/S, disco), [FallaPasajera]: no dice
     * nada de la fila y se puede volver a leer. Lo que sí se leyó y Room no convierte o no pasa [validar], [FilaIlegible].
     */
    private inline fun <T> leida(lectura: () -> T): T = try {
        lectura()
    } catch (e: SQLiteException) {
        throw FallaPasajera(e.javaClass.simpleName)
    } catch (e: Exception) {
        throw FilaIlegible()
    }

    /**
     * La lectura por lote (los barridos y la salud): la fila de ese `rowid`, validada, o `null` si no existe o es ilegible. El
     * folio se lee AQUÍ, dentro del aislamiento (Codex r1 #4). Una fila ilegible (Room no la lee, no pasa la validación de hoy
     * o trae un valor desconocido que la deja abierta) nunca se entrega: [buscar] y las escrituras lanzan; los barridos la
     * saltan sin tocarla; `salud()` la cuenta (I3).
     */
    private fun legible(rowid: Long): IntentoEntity? = try {
        dao.porRowid(rowid)?.also(::validar)
    } catch (e: Exception) {
        null
    }

    private fun filaQueExiste(id: AttemptId): IntentoEntity = requireNotNull(fila(id)) { "intento desconocido" }

    private fun anotarDentro(i: IntentoEntity): Boolean {
        require(
            i.estado == EstadoDelIntento.ANOTADO && i.reverso == EstadoDelReverso.NINGUNO &&
                i.reporte == EstadoDelReporte.NO_APLICA && !i.cortarAntesDeSalir && i.enviadoEnMs == null,
        ) { "un intento se anota en ANOTADO" }
        val t = ahora()
        // DP3: con Caja, la hora de PARED al anotar (su `createdAt` es de pared; `creadoEnMs` es monotónico).
        val pared = if (i.shiftMembership != null) relojDePared().toEpochMilli() else null
        val n = i.copy(procesoId = procesoId, creadoEnMs = t, actualizadoEnMs = t, creadoEnParedMs = pared)
        validar(n)
        // Sólo la venta: la Caja de una devolución la revisa la app antes de pedirla, y `anotarCancelacion` exige su INSERT.
        if (n.operacion == Operacion.VENTA && !alAnotar(n)) return false
        return dao.insertar(n) != -1L
    }

    private fun enviar(f: IntentoEntity, t0: Long, d: DatosDelEnvio) = f.copy(
        estado = EstadoDelIntento.ENVIADO, enviadoEnMs = t0, procesoId = procesoId,
        ksnBase = d.ksnBase, contadorUsado = d.contadorUsado, marca = d.marca, medio = d.medio, bin = d.bin,
        ultimos4 = d.ultimos4, paisEmisor = d.paisEmisor, huellaTarjeta = d.huellaTarjeta, huellaLectura = d.huellaLectura,
        entrada = d.entrada,
    )

    /**
     * El único UPDATE. Bloque 1b · fila 14: lo que el KDoc promete, cumplido para TODO escritor. [previa] es la fila que el
     * llamador ya leyó y validó en ESTA transacción (Codex r1: sin releer). Mensajes fijos, sin valores.
     */
    private fun guardar(previa: IntentoEntity, f: IntentoEntity): IntentoEntity {
        require(f.attemptId == previa.attemptId) { "guardar no cambia el id" }
        val n = conAvisoDeLaDuda(previa, f).copy(actualizadoEnMs = ahora())
        validar(n)
        check(!previa.pudoEntrar || n.pudoEntrar) { "pudoEntrar sólo sube" }
        // Task 10 (m1): «No se cobró» sólo con el reverso salido. Aquí y no en `validar`: una fila de antes de la columna (DEFAULT 0)
        // que ya era NO_SE_COBRO sigue recibiendo su acuse. Las altas nunca escriben NO_SE_COBRO: esto cubre a todos los escritores.
        check(n.estado != EstadoDelIntento.NO_SE_COBRO || previa.estado == EstadoDelIntento.NO_SE_COBRO || n.reversoSalio) {
            "NO_SE_COBRO sin reverso salido"
        }
        check(previa.ksnBase == null || previa.ksnBase == n.ksnBase) { "ksnBase se fija una vez" }
        check(previa.contadorUsado == null || previa.contadorUsado == n.contadorUsado) { "contadorUsado se fija una vez" }
        check(previa.huellaLectura == null || previa.huellaLectura == n.huellaLectura) { "huellaLectura se fija una vez" }
        check(previa.entrada == null || previa.entrada == n.entrada) { "entrada se fija una vez" }
        // Igualdad a secas: el plazo ya se sabe al anotar, así que tampoco pasa de vacío (de contado) a uno.
        check(previa.meses == n.meses) { "meses se fija al anotar" }
        check(dao.actualizar(n) == 1) { "la fila no existe" }
        if (n.estado == EstadoDelIntento.CANCELADA && previa.estado != EstadoDelIntento.CANCELADA) alCancelar(n)
        return n
    }

    /**
     * Hito 3 (D-8): una devolución que salió y no se sabe cómo terminó le avisa al SERVIDOR (`PUDO_ENTRAR` ⇒ `SIN_RESPUESTA`), que abre su caso si
     * nadie la registra. Aquí y no en cada escritor: así la dejan la respuesta perdida, una falla y [comoHuerfana].
     */
    private fun conAvisoDeLaDuda(previa: IntentoEntity, f: IntentoEntity): IntentoEntity =
        if (f.operacion != Operacion.CANCELACION || f.estado != EstadoDelIntento.NO_SE || previa.estado == EstadoDelIntento.NO_SE) f
        else f.copy(
            reporte = EstadoDelReporte.PENDIENTE, resultadoParaReportar = ResultadoParaReportar.PUDO_ENTRAR, horaObservadaIso = relojDePared().toString(),
        )

    /** La aprobó el banco (o, si la terminal no lo oyó, la registró el SERVIDOR) y se sabe su número de operación, que es lo que se cancela. */
    private fun esVentaAprobada(o: IntentoEntity) = o.operationNumber != null &&
        ((o.operacion == Operacion.VENTA && o.estado == EstadoDelIntento.APROBADO) || registradaPorElServidor(o))

    /** Hito 3: la terminal no oyó al banco y el SERVIDOR registró la venta por el aviso de Blumon. Con un reverso confirmado ya no es `NO_SE`. */
    private fun registradaPorElServidor(o: IntentoEntity) = o.operacion == Operacion.VENTA && o.estado == EstadoDelIntento.NO_SE &&
        o.servidorEvidencia == EvidenciaDelServidor.APROBADO && o.servidorPagoId != null

    /** La última barrera de privacidad: sólo campos con su forma verificada. El mensaje nunca lleva el valor. */
    private fun validar(i: IntentoEntity) {
        AttemptId(i.attemptId)
        i.operacionOriginal?.let(::AttemptId)
        // T9: sólo una cancelación que no salió puede quedar sin importe (sin original, o de otro venue/ámbito, R14-5): 0.
        require(i.importeCentavos > 0 || (i.operacion == Operacion.CANCELACION && i.estado == EstadoDelIntento.NO_SALIO)) { "importe inválido" }
        require(i.vinculado == (i.origen == Origen.VINCULADO_AL_POS)) { "vinculado no cuadra con el origen" }
        forma(i.bin, BIN, "bin")
        forma(i.ultimos4, ULTIMOS_4, "ultimos4")
        forma(i.paisEmisor, PAIS, "paisEmisor")
        forma(i.autorizacion, AUTORIZACION, "autorizacion")
        forma(i.tipoDeTarjeta, TIPO_DE_TARJETA, "tipoDeTarjeta")
        forma(i.evidenciaTardiaAutorizacion, AUTORIZACION, "evidenciaTardiaAutorizacion")
        forma(i.codigo, CODIGO, "codigo")
        forma(i.ultimoCodigoReverso, CODIGO, "ultimoCodigoReverso")
        forma(i.codigoParaReportar, CODIGO, "codigoParaReportar")
        forma(i.paymentId, PAYMENT_ID, "paymentId")
        forma(i.servidorPagoId, PAYMENT_ID, "servidorPagoId")
        forma(i.ksnBase, KSN, "ksnBase")
        forma(i.cierreDelChip, EvidenciaDelChip.FORMA, "cierreDelChip")
        for (op in listOf(i.operationNumber, i.evidenciaTardiaOperacion, i.parcialOperacion)) {
            require(op == null || op in 1..OPERACION_MAXIMA) { "operación fuera de forma" }
        }
        require(i.contadorUsado == null || i.contadorUsado in 1L..CONTADOR_MAXIMO) { "contador fuera de rango" }
        require(i.meses == null || (i.operacion == Operacion.VENTA && i.meses in SolicitudDeVenta.PLAZOS)) { "meses fuera de la lista" }
        // r2 familia C: un importe parcial es menor que el pedido y mayor que cero; nunca se guarda un número sin cotejar.
        require(i.parcialImporteCentavos == null || i.parcialImporteCentavos in 1 until i.importeCentavos) { "parcialImporteCentavos fuera de rango" }
        // Codex r4 #2, las dos reglas de dinero: el aviso «REVERSADA» al SERVIDOR exige el reverso confirmado, y «Aprobado» exige
        // el folio bancario o un `paymentId`; desde el bloque S `paymentId` ya no tiene escritor, así que hoy sólo el folio.
        require(i.resultadoParaReportar != ResultadoParaReportar.CONFIRMADO || i.reverso == EstadoDelReverso.CONFIRMADO) {
            "aviso confirmado sin reverso confirmado"
        }
        require(i.estado != EstadoDelIntento.APROBADO || i.operationNumber != null || i.paymentId != null) { "aprobado sin folio ni pago" }
    }

    private fun forma(valor: String?, r: Regex, campo: String) = require(valor == null || r.matches(valor)) { "$campo sin forma" }

    public companion object {
        /** Uno por PROCESO de Android, no por motor: los tiempos monotónicos sólo se comparan dentro del mismo proceso. */
        internal val PROCESO_ID: String = UUID.randomUUID().toString()

        /** Sin fila de contador para esa base (nueva o libreta perdida), se salta hacia adelante (ANSI X9.24 lo permite). */
        internal const val SALTO_SIN_HISTORIAL = 256L

        private val RESUELTOS = setOf(EstadoDelIntento.APROBADO, EstadoDelIntento.RECHAZADO, EstadoDelIntento.CANCELADA)
        private val RECLAMABLES = setOf(EstadoDelReverso.COMPROMETIDO, EstadoDelReverso.NO_CONCLUYENTE)
        /** §4, paso 11: a `t0 +` esto, una venta sin respuesta ya no se compromete (es la de `Relojes.limiteCompromiso`). */
        internal const val LIMITE_DEL_COMPROMISO = 40_000L
        private val VETAN_OTRA_CANCELACION =
            setOf(EstadoDelIntento.ANOTADO, EstadoDelIntento.ENVIADO, EstadoDelIntento.CANCELADA, EstadoDelIntento.NO_SE)
        private const val CONTADOR_MAXIMO = Dukpt.CONTADOR_MAXIMO.toLong()
        private const val OPERACION_MAXIMA = 9_999_999_999L
        private val BIN = Regex("^[0-9]{6}$")
        private val ULTIMOS_4 = Regex("^[0-9]{4}$")
        private val PAIS = Regex("^[0-9]{3,4}$")
        private val AUTORIZACION = Regex("^[A-Za-z0-9]{1,12}$")
        private val CODIGO = Regex("^[A-Z0-9_]{1,16}$")
        private val PAYMENT_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val KSN = Regex("^[0-9A-F]{20}$")

        /** Task 4: la de producción; una sola instancia, para que quien espía [sobre] (mockk) la compare igual. */
        private val SIN_COMPUERTA: (Compuerta, String) -> Unit = { _, _ -> }

        /** DP3: la de [abrir] y la de omisión de [sobre]; una sola instancia, por la misma razón que [SIN_COMPUERTA]. */
        private val SIEMPRE_ANOTA: (IntentoEntity) -> Boolean = { true }
        private val NADA_AL_CANCELAR: (IntentoEntity) -> Unit = {}

        /** Las libretas abiertas del proceso, por ruta canónica del archivo: una por archivo, con un solo dueño (r1 R1-4). */
        private val ABIERTAS = HashMap<String, Libreta>()

        /** La libreta de producción: el archivo fijo `cobro_propio.db` en `noBackupFilesDir` de la aplicación. */
        public fun abrir(context: Context): Libreta = abrir(context, "cobro_propio.db")

        /**
         * v4: la libreta del motor sobre la base de la APP ([db], con las tablas de [IntentoEntity] y [ContadorEntity], y su [dao]).
         * Cada escritura es una transacción de esa base. El reloj es el de [abrir] (`SystemClock.elapsedRealtime`). La base es
         * de la app: [cerrar] no la cierra. Una por proceso, como la de [abrir]: no hay
         * registro por base, así que la guarda quien la construye (`MotorDelProceso`). Task 4: [compuerta] es sólo para pruebas
         * (ver [Compuerta]); producción no la pasa. DP3: [alAnotar] corre dentro de la transacción de `anotar` de cada venta, antes
         * del INSERT: con `false` no se anota (ninguna fila) y el motor contesta `NoSalioAlBanco`. Hito 3 (D-8): [alCancelar] corre dentro
         * de la que deja una cancelación en `CANCELADA`; si lanza, esa devolución se queda en duda y no se puede repetir.
         */
        public fun sobre(
            db: RoomDatabase,
            dao: LibretaDao,
            compuerta: (Compuerta, String) -> Unit = SIN_COMPUERTA,
            alAnotar: (IntentoEntity) -> Boolean = SIEMPRE_ANOTA,
            alCancelar: (IntentoEntity) -> Unit = NADA_AL_CANCELAR,
        ): Libreta = Libreta(
            db, dao, SystemClock::elapsedRealtime, Instant::now, PROCESO_ID, {}, cierraLaBase = false, compuerta, alAnotar, alCancelar,
        )

        /**
         * Una por archivo en todo el proceso: un segundo `abrir` del mismo archivo regresa LA MISMA (y su `ahora`). El directorio
         * sale de `applicationContext` (Codex r1 #7): otro `Context` (p. ej. de almacenamiento protegido) no abre otra libreta.
         */
        internal fun abrir(context: Context, nombre: String, ahora: () -> Long = SystemClock::elapsedRealtime): Libreta =
            abrirUna(context, nombre, ahora, SIN_COMPUERTA)

        /**
         * Task 10 (C4, §8.4): SÓLO el laboratorio (`:motorlab`), para parar la PAX en cada compuerta (ver [Compuerta]). Es el [abrir]
         * de arriba con su [compuerta]; producción no lo llama, y sin él la compuerta es la que no hace nada. Si ese archivo ya
         * estaba abierto con otra compuerta, truena: regresar la de antes daría una libreta que no para.
         */
        public fun abrir(context: Context, nombre: String, compuerta: (Compuerta, String) -> Unit): Libreta =
            abrirUna(context, nombre, SystemClock::elapsedRealtime, compuerta).also {
                check(it.compuerta === compuerta) { "la libreta ya estaba abierta con otra compuerta" }
            }

        private fun abrirUna(context: Context, nombre: String, ahora: () -> Long, compuerta: (Compuerta, String) -> Unit): Libreta {
            val archivo = File(context.applicationContext.noBackupFilesDir, nombre)
            return synchronized(ABIERTAS) {
                ABIERTAS.getOrPut(archivo.canonicalPath) {
                    Libreta(LibretaDatabase.constructor(context, archivo).build(), ahora, compuerta = compuerta)
                }
            }
        }
    }
}
