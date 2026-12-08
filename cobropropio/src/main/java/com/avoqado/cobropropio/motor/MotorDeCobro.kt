package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.admision.Admision
import com.avoqado.cobropropio.admision.MotivoNoAdmitida
import com.avoqado.cobropropio.admision.TablaDeAdmision
import com.avoqado.cobropropio.blumon.ArmadoDelMensaje
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.Clasificador
import com.avoqado.cobropropio.blumon.CuerpoCongelado
import com.avoqado.cobropropio.blumon.CuerpoDeBlumon
import com.avoqado.cobropropio.blumon.DesenlaceDeCancelacion
import com.avoqado.cobropropio.blumon.DesenlaceDeVenta
import com.avoqado.cobropropio.blumon.MaterialDukpt
import com.avoqado.cobropropio.blumon.PuertoBlumon
import com.avoqado.cobropropio.blumon.SesionBlumon
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.PorConfirmar
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.Solicitud
import com.avoqado.cobropropio.dominio.SolicitudDeCancelacion
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.DatosDelEnvio
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.ResultadoDeAnotarCancelacion
import com.avoqado.cobropropio.libreta.ResultadoDeEnviarCancelacion
import com.avoqado.cobropropio.privacidad.HuellaHmac
import com.avoqado.cobropropio.red.LimitesDelEnvio
import com.avoqado.cobropropio.red.Respuesta
import com.avoqado.cobropropio.servidor.ColaDeResultados
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Lo que contesta [MotorDeCobro.cortar] (regla C). Sólo `CORTADO` promete: el veto ya está en la libreta y ese folio NUNCA
 * sale, ni tras reiniciar ni si se vuelve a pedir.
 * - `YA_SALIO`: el intento ya pasó su punto de no retorno; su desenlace va a la fila y a `resolucionesTardias`.
 * - `SIN_CONFIRMAR`: el veto no se guardó a tiempo (un intento en curso quedó frenado en RAM); la app sigue consultando.
 * - `SIN_INTENTO_VIVO`: aquí no hay nada que cortar (fila en otro estado, o ya terminó); la app consulta el folio.
 */
public enum class ResultadoDelCorte { CORTADO, YA_SALIO, SIN_CONFIRMAR, SIN_INTENTO_VIVO }

/**
 * §4: lo que hace el motor. `LIBRE` = un cobro entra; si no, [MotorDeCobro.cobrar] contesta `TerminalOcupada` en el acto.
 * `PREPARANDO_TERMINAL`: la recuperación al armarse o la sesión de Blumon; `COBRANDO`: un folio; `TERMINANDO_ANTERIOR`: su reverso.
 */
public enum class Ocupacion { LIBRE, PREPARANDO_TERMINAL, COBRANDO, TERMINANDO_ANTERIOR }

/**
 * El motor de la venta: cobra, espera y reversa, EXACTAMENTE según la tabla de decisiones (secciones
 * A-H, rediseño v3 y parada 2). A los 30 s de t0 termina la transmisión en vivo del intento (`PorConfirmar` si el motor todavía
 * no decidió un final); lo que ve la pantalla lo decide quien usa el motor. La cancelación con la tarjeta (T9) entra por la
 * MISMA puerta, el mismo `Registro`, el mismo corte y las mismas salidas; sólo cambia lo de en medio, y nunca se reversa. Sólo
 * AFIRMA con evidencia concluyente; ante cualquier duda después de salir al banco, `PorConfirmar`: el motor no tiene veredicto,
 * que no es un «no se cobró».
 *
 * Ningún evento es prueba del estado guardado de la fila: quien lo necesita lee `Libreta.buscar`. Un final que decide una
 * escritura se publica después del commit de esa escritura; el `PorConfirmar` de los 30 s ([soltarALaCajera]) y el de la
 * salida de emergencia ([Registro.soltarDesdeMemoria]) se publican desde la memoria. El `NoSalioAlBanco(INTERRUMPIDO)` de la
 * salida de emergencia también sale de la memoria, y sólo antes del punto de no retorno: ese folio no salió ni saldrá. Así, un
 * `PorConfirmar`, o un `NoSalioAlBanco` contestado sin una escritura propia, puede salir con la fila todavía abierta
 * (`ANOTADO`; un `PorConfirmar`, también `ENVIADO`), cerrándose, o con un final ya guardado que todavía no se publica. Una fila
 * abierta la puede cerrar el propio intento o un [recuperar] posterior, que la app debe volver a llamar (no sólo al arrancar);
 * [recuperar] nunca reversa. Un definitivo que llega después reemplaza al `PorConfirmar` y sale también por
 * [resolucionesTardias].
 *
 * Bloque R: en el instante en que una venta se queda sin un desenlace definitivo del importe completo y el motor va a intentar
 * deshacerla (los tres caminos al reverso: sin respuesta, una respuesta que no sirve, un parcial), avisa `RevisandoConElBanco`,
 * antes de tocar la libreta. Es neutral: la venta pudo no haber salido.
 *
 * La ejecución de cada intento vive en [fondo] desde que su id se registra; el colector sólo observa. Las llamadas de la
 * libreta bloquean: corren siempre en [io]. El camino del reverso está en `CaminoDelReverso.kt`.
 *
 * r2 familia A: el motor vive TODO el proceso y es el único dueño de su libreta. No hay «retirar el motor».
 * - [fondo] tiene que vivir todo el proceso. Si igual se cancela, ningún intento se queda sin final: su `Registro` emite lo
 *   que diga la fila antes de quedar como lápida, y la fila la cierra [recuperar], que nunca salta una viva.
 * - La IPEK de la sesión vive en RAM mientras la sesión sirve, porque cada venta la necesita; se borra al renovar las llaves
 *   y cuando [fondo] termina (R2-5): entonces ya no entra ningún cobro nuevo.
 */
public class MotorDeCobro internal constructor(
    private val identidad: Identidad,
    private val lector: LectorDeTarjeta,
    private val red: Red,
    internal val blumon: PuertoBlumon,
    internal val libreta: Libreta,
    internal val cola: ColaDeResultados,
    private val huella: HuellaHmac,
    internal val catalogo: CatalogoDeRechazos,
    internal val relojes: Relojes,
    internal val fondo: CoroutineScope,
    internal val ahora: () -> Long,
    internal val relojDePared: () -> Instant,
    /** Sólo las pruebas lo cambian, para que el tiempo virtual espere a la libreta. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Sólo las pruebas lo usan: corre en `recuperar` justo antes de esperar a Room (R7-3). */
    internal var antesDeRecuperar: suspend () -> Unit = {}

    /** Sólo las pruebas lo usan: corre justo antes del punto de no retorno del envío (R4-2). */
    internal var antesDelPuntoSinRetorno: suspend () -> Unit = {}

    /** Sólo las pruebas lo usan: corren alrededor de cada lectura de la fila en H (la de la admisión, con su tope). */
    internal var antesDeBuscar: suspend (AttemptId) -> Unit = {}
    internal var despuesDeBuscar: suspend (AttemptId) -> Unit = {}

    /** Sólo las pruebas lo usan: corre en [cortar], dentro de la escritura con tope, antes del veto. */
    internal var antesDeVetar: suspend (AttemptId) -> Unit = {}

    /** Sólo las pruebas lo usan (Task 14, C7): `SESION` (cada pedido de sesión o token a Blumon), `CAS_PASO` y `MARCAR_ENVIADO`, en orden. */
    internal var bitacora: (String) -> Unit = {}

    private val armado = ArmadoDelMensaje(identidad)

    init {
        // Lo ÚLTIMO que puede tronar al construir (revisión de la tarea 6): va después de lo que valida (el `require` de
        // [armado]) y antes del aviso de [fondo]; un constructor que truena deja el dueño de la libreta como estaba.
        libreta.tomarDueno()
    }

    /** Regla M: cada intento que este proceso corrió, vivo o lápida ([Registro.retirado]). `internal` sólo para las pruebas. */
    internal val intentos = ConcurrentHashMap<AttemptId, Registro>()

    /** §4: quién tiene el motor. Uno a la vez (invariante 1): un folio (su `trabajo`, con su reverso), la sesión o la recuperación. */
    private sealed interface Dueno {
        data object Recuperando : Dueno
        data object Calentando : Dueno
        class Folio(val s: Solicitud) : Dueno {
            /** Su admisión terminó: ya dio de alta su `Registro` o va a soltar el motor. Lo espera otra llamada del MISMO folio. */
            val admitido = CompletableDeferred<Unit>()
        }
    }

    /** El candado del [dueno]: corto, nunca suspende ni toca Room. Hoja: no se toma con [monitorDeAdmision] ni al revés. */
    private val candadoDelDueno = Any()

    /** C3: nace `RECUPERANDO`; lo suelta [recuperar] cuando Room cerró las filas sin final (invariante 13). */
    private var dueno: Dueno? = Dueno.Recuperando

    private val _ocupacion = MutableStateFlow(Ocupacion.PREPARANDO_TERMINAL)

    /** Lo que hace el motor ahora (§4). Mismo contrato de quien escucha que [cobrar]. */
    public val ocupacion: StateFlow<Ocupacion> = _ocupacion.asStateFlow()

    /** `true` si [d] tomó el motor libre. */
    private fun tomar(d: Dueno, o: Ocupacion): Boolean {
        synchronized(candadoDelDueno) {
            if (dueno != null) return false
            dueno = d
            _ocupacion.value = o
            return true
        }
    }

    /** §4, paso 13: `dueno = null` y `LIBRE`, sólo si [d] sigue siendo el dueño. */
    private fun soltar(d: Dueno) {
        synchronized(candadoDelDueno) {
            if (dueno !== d) return
            dueno = null
            _ocupacion.value = Ocupacion.LIBRE
        }
    }

    /** El folio dueño entra a su reverso. */
    internal fun terminandoAnterior(r: Registro) {
        synchronized(candadoDelDueno) {
            if ((dueno as? Dueno.Folio)?.s?.id == r.id) _ocupacion.value = Ocupacion.TERMINANDO_ANTERIOR
        }
    }

    /** El monitor de admisión: hoja del grafo de candados (sólo memoria: sin Room, sin `launch`, sin publicar). */
    private val monitorDeAdmision = Any()

    /** v3.1: ninguna lápida se borra mientras una admisión mira; sube ANTES de la primera mirada de [cobrar]. */
    private val admisionesEnVuelo = AtomicInteger(0)

    /** Las lápidas en orden de retiro, bajo [monitorDeAdmision]. */
    private val lapidas = ArrayDeque<Registro>()

    /**
     * ponytail: tope blando de lápidas (unos KB cada una); la más vieja se contesta desde su fila, que para entonces ya no
     * cambia. Si un día hacen falta más, que venzan por tiempo. Sólo las pruebas lo bajan.
     */
    internal var topeDeLapidas = 512

    /**
     * 9e, el turno del banco (rumbo A del founder, 3-dic): UNA sola cosa a la vez con Blumon, con UN dueño. Lo toma el trabajo
     * financiero de cada intento ([correr]) antes de la sesión y del lector, y lo suelta cuando ese trabajo termina: su final
     * (aprobada, rechazada, no salió, REVERSADA o NO_SE con los envíos agotados), una excepción o el cierre del motor. Los relojes
     * de +30 y +55 sólo avisan: nunca lo sueltan. [calentar] (la vuelta del proceso) sólo con `tryLock`. Toda lectura y escritura
     * de la sesión ([sesion], [venceEn], [renovarLlaves], [tokensMalos]) pasa con el turno tomado: hay un solo escritor.
     */
    internal val turnoDelBanco = Mutex()

    /** T8: qué hace la dueña del turno; la venta que espera sólo dice «Terminando de devolver…» si la dueña reversa. */
    internal enum class QueHace { VENTA, REVERSANDO, PREPARANDO }

    @Volatile internal var queHaceElTurno: QueHace? = null

    /** H2: los cortes de folios que todavía no tienen `Registro`, bajo [monitorDeAdmision]: su alta nace cortada. */
    private val cortesSinRegistro = HashSet<AttemptId>()

    // La sesión de Blumon: una por motor. Sólo con el turno tomado.
    @Volatile private var sesion: SesionBlumon? = null
    @Volatile private var renovarLlaves = false

    /**
     * T5: los tokens con que salió una petición que contestó 401/403. Sólo crece, así que el orden en que llegan las respuestas da
     * igual; ninguna respuesta lo saca. Sólo con el turno tomado.
     * ponytail: guarda los últimos 16 (A2): uno más viejo ya no puede volver a instalarse, porque cada renovación trae uno nuevo.
     */
    private val tokensMalos = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 16
    }

    /** [fondo] terminó: ninguna sesión nueva se instala (R2-5). */
    @Volatile private var cerrado = false
    /** 9e r1 (Codex #4): cuándo vence el token de [sesion] (reloj `ahora`); sin `expires_in`, 23 h después de pedirlo (Task 14). */
    @Volatile private var venceEn: Long? = null

    init {
        // R2-5: con `fondo` terminado (cancelado y sus hijos ya cerrados) ya nadie usa la sesión: se borra su material y no se
        // instala otra. Corre después del último hijo, así que ninguna venta está copiando la IPEK. Va DESPUÉS de declarar
        // `sesion` y `cerrado`: con `fondo` ya terminado, el aviso corre aquí mismo.
        fondo.coroutineContext[Job]?.invokeOnCompletion {
            cerrado = true
            sesion?.material?.close()
            sesion = null
        }
    }

    private val tardias = MutableSharedFlow<Pair<AttemptId, EventoDeCobro>>(
        extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Todos los finales de cada intento, haya o no alguien escuchando; la fila es la verdad; quien consume deduplica por id, y
     * un `PorConfirmar` nunca reemplaza a un definitivo. Un `PorConfirmar` aquí (también el de los 30 s, cuando termina la
     * transmisión en vivo) sólo dice que el motor no tiene veredicto: un definitivo puede llegar después, y la pantalla la
     * decide quien usa el motor. `RevisandoConElBanco` no sale por aquí: no es un final.
     */
    public val resolucionesTardias: SharedFlow<Pair<AttemptId, EventoDeCobro>> = tardias.asSharedFlow()

    /**
     * Lo que vive de un intento en este proceso. `historia` termina en un solo evento terminal: `actual`, el último según su
     * precedencia (R1-7): un definitivo reemplaza a `PorConfirmar`, y `PorConfirmar` nunca reemplaza a un definitivo. Sólo
     * existe para un intento que de verdad corre; al terminar no se borra: queda como lápida (regla M).
     *
     * r7 (familia de los candados):
     * - C1: el corte y el punto de no retorno son UNA máquina CAS sin candado ([paso]: `LIBRE`, `ENVIANDO`, `CORTADO`).
     * - C3: bajo [candado] sólo se DECIDE (la historia nueva y si se publica tarde) y se encola; la publicación (el
     *   `StateFlow`, que con `Main.immediate` reanuda a quien escucha en la misma pila, y [resolucionesTardias]) sale DESPUÉS de
     *   soltarlo, por un drenador serial del propio Registro, en el MISMO orden en que se decidió (R1-7 se conserva).
     */
    internal inner class Registro(val solicitud: Solicitud) {
        val id get() = solicitud.id

        /** El de la venta; el de una cancelación sale de la fila de su original al anotarla (0 mientras no se sabe). */
        @Volatile var importeCentavos: Long = (solicitud as? SolicitudDeVenta)?.importeCentavos ?: 0
        val historia = MutableStateFlow<List<EventoDeCobro>>(emptyList())
        @Volatile var enviado = false

        /** H2: lo que este intento espera y [cortar] despierta (el turno o la reserva del lector); `null` = no espera nada. */
        @Volatile var espera: Job? = null

        /** Regla N (v3.1): `true` SÓLO cuando su PROPIO `INSERT` de `anotar` quedó confirmado. */
        @Volatile var anotado = false

        /** v3.1: perdió el `INSERT` contra una fila que ya existía: contesta desde esa fila, no publica nada y no deja lápida. */
        @Volatile var ajeno = false

        /** Regla M: terminó y quedó como lápida (después de su última escritura). */
        @Volatile var retirado = false

        /** R10-1: hay un refresco de la lápida en duda en vuelo. */
        val refrescando = AtomicBoolean(false)

        /** C1: `LIBRE` → `ENVIANDO` (el motor pasa el punto) o `LIBRE` → `CORTADO` (el corte). Nunca vuelve. */
        private val paso = AtomicInteger(LIBRE)

        private val candado = Any()
        /** La historia DECIDIDA (bajo [candado]); [historia] es lo ya publicado, en el mismo orden. */
        private var decidida: List<EventoDeCobro> = emptyList()
        private val porPublicar = ArrayDeque<Pair<List<EventoDeCobro>, EventoDeCobro?>>()
        private val drenando = AtomicBoolean(false)
        /** El intento terminó sin final por una cancelación (R6-1): ya se soltó a la cajera desde la memoria. */
        private var soltadoEnEmergencia = false

        val terminado: Boolean get() = synchronized(candado) { decidida.lastOrNull()?.esTerminal == true }

        /** El final vigente, o `null` si todavía no hay. */
        val actual: EventoDeCobro? get() = synchronized(candado) { decidida.lastOrNull()?.takeIf { it.esTerminal } }

        /** ¿Se pidió el corte? */
        fun cortado(): Boolean = paso.get() == CORTADO

        /** ¿Ya pasó el punto de no retorno? */
        fun pasoElPunto(): Boolean = paso.get() == ENVIANDO

        /** El motor, justo antes de `marcarEnviado`: `false` si ya se pidió el corte. Que una escucha se vaya no cuenta (S1). */
        fun pasarElPuntoSinRetorno(): Boolean = paso.compareAndSet(LIBRE, ENVIANDO)

        /** El corte: `true` si queda puesto (ahora o antes); `false` si la venta ya pasó su punto (llegó tarde). Sin candado. */
        fun pedirCortar(): Boolean = paso.compareAndSet(LIBRE, CORTADO) || paso.get() == CORTADO

        /**
         * El ÚNICO embudo de un folio de este proceso (r2 familia D). Un `PorConfirmar` después de un terminal es una lectura
         * vieja y nunca se publica. El mismo terminal que ya salió no se repite.
         */
        fun emitir(e: EventoDeCobro) {
            synchronized(candado) { decidir(e) }
            publicar()
        }

        /**
         * R6-1 y regla N: sin tocar Room, el final que es verdad desde la memoria. Pasado el punto, `PorConfirmar`. Si no, se
         * cierra el punto (nunca más saldrá) y: con su fila anotada, `NoSalioAlBanco(INTERRUMPIDO)`; sin fila, `PorConfirmar`,
         * porque sin fila no se afirma nada del folio. `true` si terminó así (ahora o antes); `false` si ya tenía su final.
         */
        fun soltarDesdeMemoria(): Boolean {
            val solto = synchronized(candado) {
                if (soltadoEnEmergencia) return true
                if (decidida.lastOrNull()?.esTerminal == true) return false
                soltadoEnEmergencia = true
                val noSale = pedirCortar()
                decidir(if (noSale && anotado) NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null) else PorConfirmar(importeCentavos))
                true
            }
            publicar()
            return solto
        }

        /** Sólo bajo [candado]: decide y encola; nunca publica. */
        private fun decidir(e: EventoDeCobro) {
            val h = decidida
            val tarde = h.lastOrNull()?.esTerminal == true
            val nueva = when {
                !tarde -> h + e
                // Quien pregunte tarde (adjuntar, observar) ve el final vigente, no el primer «por confirmar».
                e.esTerminal && e !is PorConfirmar && h.last() is PorConfirmar -> h.dropLast(1) + e
                else -> h
            }
            // S3: todo final aceptado se publica, haya o no quien escuche; nunca el de un `Registro` ajeno, y nunca
            // `CONTRATO_DISTINTO`, que contesta a quien preguntó y no es un desenlace del folio (R10-2).
            val tardia = e.takeIf {
                !ajeno && it.esTerminal && it != CONTRATO_DISTINTO && (!tarde || (it !is PorConfirmar && it != h.last()))
            }
            if (nueva !== h || tardia != null) {
                decidida = nueva
                porPublicar.addLast(nueva to tardia)
            }
        }

        /**
         * Sin candado: publica lo encolado en orden. Un solo hilo drena a la vez; quien encola mientras otro drena se lo deja
         * (y si la publicación reanuda a alguien que vuelve a emitir en la misma pila, también: no hay reentrada). Es síncrona:
         * un colector sin despachar corre aquí mismo y puede retrasar al intento (contrato de quien escucha en [cobrar]).
         */
        private fun publicar() {
            while (drenando.compareAndSet(false, true)) {
                while (true) {
                    val (h, tardia) = synchronized(candado) { porPublicar.removeFirstOrNull() } ?: break
                    historia.value = h
                    tardia?.let { publicarTardia(id, it) }
                }
                drenando.set(false)
                if (synchronized(candado) { porPublicar.isEmpty() }) break
            }
        }
    }

    /** Lo armado antes de salir, sólo en RAM: la sesión, el cuerpo exacto (para su reverso) y lo que se coteja. */
    internal class Salida(
        val sesion: SesionBlumon,
        val cuerpo: CuerpoDeBlumon,
        val esperado: Clasificador.Esperado,
        val datos: DatosDelEnvio,
        /** Sólo la cancelación: el folio de Blumon de la venta que se cancela. */
        val folioOriginal: Long? = null,
    ) {
        val congelado = CuerpoCongelado(cuerpo, sesion.token)
        override fun toString() = "Salida(oculta)"
    }

    // ───────────── H. La entrada única: la memoria primero (regla M) ─────────────

    private sealed interface Entrada
    private class Adjuntar(val r: Registro) : Entrada
    private class Arrancar(val r: Registro, val dueno: Dueno.Folio) : Entrada
    private class Contestar(val e: EventoDeCobro) : Entrada

    /**
     * H, regla M. Un folio que este proceso corrió (vivo o lápida) se contesta desde su `Registro`, sin tocar Room. Uno que
     * no conoce se lee con tope ([conTope], sin candado) y se decide bajo [monitorDeAdmision] SÓLO con memoria: si mientras
     * tanto apareció en [intentos], se adjunta (también si la lectura venció); si la lectura venció o tronó, `PorConfirmar` y
     * nada se registra; con fila, se contesta desde la fila y nada se registra; sin fila, nace su `Registro`.
     *
     * Ninguna lectura vieja se usa: las filas de un folio sólo las escribe su intento, que entra a [intentos] antes de anotar
     * y no sale de ahí mientras alguien admite (v3.1). Un «sin fila» viejo contra el veto de [cortar] lo arbitra `anotar`.
     *
     * Contrato de quien escucha (el de hoy: el motor NO aísla la publicación de quien escucha). Los eventos se publican de forma
     * síncrona desde el hilo que publica (normalmente el del motor; [Registro.emitir]). Quien recolecta este `Flow` (o
     * [resolucionesTardias]) no debe bloquear dentro del colector ni recolectar en un despachador que no despacha
     * (`Dispatchers.Unconfined`, o `Dispatchers.Main.immediate` si se publica desde el hilo principal): ahí el colector corre
     * DENTRO de la publicación, en ese hilo, y lo que tarde puede retrasar al intento (el reverso y, con él, la hora de su
     * final). Que quien escucha se vaya no cambia nada del intento.
     *
     * §4, un solo dueño, bajo un candado corto: el folio que este proceso conoce se contesta de memoria (el dueño se adjunta; con
     * otro contrato, `CONTRATO_DISTINTO`); con otro dueño, una búsqueda por llave y su final, o `TerminalOcupada` sin anotar nada;
     * con el motor libre, [Toque.entregar]: si el vigía ya lo venció, `Cortado` (ninguna fila); si no, el folio toma el dueño.
     */
    public fun cobrar(s: SolicitudDeVenta, toque: Toque): Flow<EventoDeCobro> {
        // M3 (Task 6): el toque es el de ESTE folio; uno de otro folio entraría sin su CAS (y otro folio lo vencería por él).
        require(toque.folio == s.id) { "el toque es de otro folio" }
        return entrar(s, toque)
    }

    /**
     * T9: la cancelación con la tarjeta de una venta aprobada. Las mismas reglas que [cobrar] (N, C, M y la cajera), con su
     * orden: la fila primero ([Libreta.anotarCancelacion]), una lectura nueva y su admisión, las huellas, el preflight de
     * Blumon, el contador, el punto de no retorno con [Libreta.marcarCancelacionEnviada] (original, venue, ámbito y huellas en
     * el mismo CAS) y la cancelación. Nunca se reversa: sin respuesta, `NO_SE` + `PorConfirmar`. Mismo contrato de quien
     * escucha que [cobrar]. §4: toma el dueño igual; con el motor ocupado contesta en el acto `TerminalOcupada` («No se canceló:
     * la terminal está ocupada») y no ejecuta nada.
     */
    public fun cancelar(s: SolicitudDeCancelacion): Flow<EventoDeCobro> = entrar(s, null)

    private fun entrar(s: Solicitud, toque: Toque?): Flow<EventoDeCobro> = flow {
        admisionesEnVuelo.incrementAndGet()
        val entrada = try { admitir(s, toque) } finally { admisionesEnVuelo.decrementAndGet() }
        when (entrada) {
            is Adjuntar -> emitAll(adjuntar(entrada.r, s))
            is Contestar -> emit(entrada.e)
            is Arrancar -> emitAll(arrancar(entrada.r, entrada.dueno)) // sin ningún punto de suspensión desde el monitor
        }
    }

    /**
     * §4: la puerta del dueño. Sólo un folio que tomó el dueño llega a la admisión de H; si no la arranca, lo suelta ahí mismo.
     * Si el dueño es este MISMO folio y todavía no da de alta su `Registro`, se espera su admisión (con tope: `esperaLibreta`) y
     * se vuelve a mirar: manda lo que deje (su `Registro` o la fila), nunca la solicitud de quien llegó primero (R8-1).
     */
    private suspend fun admitir(s: Solicitud, toque: Toque?): Entrada {
        while (true) {
            var entrando: Dueno.Folio? = null
            val mio = synchronized(candadoDelDueno) {
                intentos[s.id]?.let { return Adjuntar(it) } // regla M: el dueño vivo o una lápida
                when (val d = dueno) {
                    null -> {
                        // Sólo el vigía vence un toque; uno ya entregado (otra llamada del mismo folio) entra.
                        if (toque != null && !toque.entregar() && toque.vencido) return Contestar(EventoDeCobro.Cortado)
                        Dueno.Folio(s).also {
                            dueno = it
                            _ocupacion.value = Ocupacion.COBRANDO
                        }
                    }
                    is Dueno.Folio -> { if (d.s.id == s.id) entrando = d; null }
                    else -> null
                }
            }
            if (mio == null) {
                val e = entrando
                if (e != null) e.admitido.await() else conOtroDueno(s)?.let { return it }
                continue
            }
            var arranca = false
            try {
                return admitirConElDueno(s, mio).also { arranca = it is Arrancar }
            } finally {
                if (!arranca) soltar(mio)
                mio.admitido.complete(Unit)
            }
        }
    }

    /**
     * §4, paso 2: el dueño es otro. UNA búsqueda por llave, fuera del candado: con fila, su final; sin fila, `TerminalOcupada` (el
     * motor nunca anotó ese folio y nada salió). Una lectura que vence o truena: `PorConfirmar`. `null` = mientras tanto este
     * mismo folio tomó el motor: [admitir] vuelve a mirar.
     */
    private suspend fun conOtroDueno(s: Solicitud): Entrada? {
        val leida = conTope { antesDeBuscar(s.id); enLibreta { libreta.buscar(s.id) }.also { despuesDeBuscar(s.id) } }
        intentos[s.id]?.let { return Adjuntar(it) }
        if (leida == null || leida.isFailure) return Contestar(PorConfirmar(importeDe(s)))
        leida.getOrNull()?.let { return Contestar(contestarDesdeLaFila(it, s)) }
        if (synchronized(candadoDelDueno) { (dueno as? Dueno.Folio)?.s?.id == s.id }) return null
        return Contestar(EventoDeCobro.TerminalOcupada)
    }

    /** H con el dueño tomado: la fila de un folio que este proceso no conoce se lee con tope y se decide bajo [monitorDeAdmision]. */
    private suspend fun admitirConElDueno(s: Solicitud, mio: Dueno.Folio): Entrada {
        val leida = conTope { antesDeBuscar(s.id); enLibreta { libreta.buscar(s.id) }.also { despuesDeBuscar(s.id) } }
        synchronized(monitorDeAdmision) {
            intentos[s.id]?.let { return Adjuntar(it) }
            if (leida == null || leida.isFailure) return Contestar(PorConfirmar(importeDe(s)))
            leida.getOrNull()?.let { return Contestar(contestarDesdeLaFila(it, s)) }
            // H2: un corte que llegó antes que su `Registro` lo deja nacer cortado: no espera el turno ni pide la tarjeta.
            return Arrancar(Registro(s).also { if (cortesSinRegistro.remove(s.id)) it.pedirCortar(); intentos[s.id] = it }, mio)
        }
    }

    /** El contrato de una solicitud: el momento del toque y la Caja no cuentan (la fila los congela al anotar). */
    private fun mismaSolicitud(a: Solicitud, b: Solicitud): Boolean =
        if (a is SolicitudDeVenta && b is SolicitudDeVenta) a.copy(tocadoEn = 0, caja = null) == b.copy(tocadoEn = 0, caja = null) else a == b

    private fun arrancar(r: Registro, mio: Dueno.Folio): Flow<EventoDeCobro> {
        // ATOMIC: aunque `fondo` ya esté cancelado, el cuerpo arranca y su `finally` deja el final (r2 R2-2).
        @OptIn(DelicateCoroutinesApi::class)
        val trabajo = fondo.launch(start = CoroutineStart.ATOMIC) {
            try {
                correr(r)
            } finally {
                try {
                    withContext(NonCancellable) { cerrarSinFinal(r) }
                    retirar(r)
                } finally {
                    soltar(mio) // §4, paso 13: lo que sigue (el reporte, el aviso de +30) ya corre aparte en `fondo`
                }
            }
        }
        // R6-1: si se cancela `fondo`, la cajera sale en el acto, desde la memoria y sin esperar a Room (ni a una
        // transacción que tenga ocupado al motor); la fila se lee después, en el `finally`.
        @OptIn(InternalCoroutinesApi::class)
        trabajo.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { causa ->
            if (causa != null) r.soltarDesdeMemoria()
        }
        return observar(r)
    }

    /**
     * Regla M: un intento que terminó queda como lápida, con su historia y su final vigente; uno [Registro.ajeno] se borra
     * sin lápida. Al pasar [topeDeLapidas] se borra la más vieja, nunca con una admisión en vuelo (v3.1: el tope es blando).
     */
    private fun retirar(r: Registro) {
        if (r.ajeno) {
            intentos.remove(r.id, r)
            return
        }
        synchronized(monitorDeAdmision) {
            r.retirado = true
            lapidas.addLast(r)
            while (lapidas.size > topeDeLapidas && admisionesEnVuelo.get() == 0) {
                val vieja = lapidas.removeFirst()
                intentos.remove(vieja.id, vieja)
            }
        }
    }

    /**
     * Al arrancar y cada vez que la app la llame: cierra lo que dejó un proceso muerto y las filas de ESTE proceso sin intento
     * vivo (sin inventar respuestas de Blumon) y entrega los reportes pendientes. Un acuse sólo cierra su reporte: no cambia el
     * estado del intento ni publica nada (bloque S, D-4). Regresa los ids que cambiaron o se entregaron.
     *
     * Puede lanzar (la libreta o la entrega al SERVIDOR fallan): la app la llama dentro de un `try` y la reintenta; lo que no
     * se cerró sigue en la libreta para la siguiente vuelta.
     */
    public suspend fun recuperar(): List<AttemptId> {
        // También las filas de ESTE proceso sin `Registro` vivo (r1 R1-5 c). Sin `puerta` (r7 C4, R7-3): la foto de los vivos
        // se toma DENTRO de la transacción (R2-1). Quien se registra antes de esa foto sale en ella; quien se registra después
        // todavía no anotó su fila (anotar es una escritura, que espera a que esta transacción termine).
        antesDeRecuperar()
        val cerrados = enLibreta { libreta.recuperarAlArrancar(::idsVivos) }
        soltar(Dueno.Recuperando) // C3: Room ya cerró las filas sin final; las ventas entran aunque la entrega siga colgada
        // Con `fondo` ya terminado (el motor murió) no hay venta que esperar: se entrega aquí mismo, como antes de C3.
        val entregados = (if (fondo.isActive) enFondo { cola.entregarPendientes() } else cola.entregarPendientes()).keys
        return (cerrados + entregados).distinct()
    }

    /** C3: corre [bloque] en [fondo], fuera del dueño; quien llama espera su resultado (o su excepción) sin retenerlo. */
    private suspend fun <T> enFondo(bloque: suspend () -> T): T {
        val listo = CompletableDeferred<Result<T>>()
        fondo.launch {
            // La cancelación de `fondo` llega a quien llama como una falla, no como SU cancelación.
            listo.complete(try { Result.success(bloque()) } catch (e: Throwable) { Result.failure(if (e is CancellationException) IllegalStateException(e) else e) })
        }.invokeOnCompletion { c -> listo.complete(Result.failure(IllegalStateException("fondo terminó", c))) } // si nunca corrió
        return listo.await().getOrThrow()
    }

    /**
     * La foto de los intentos VIVOS: sin lápidas, para que `recuperar()` cierre la huérfana de una que ya terminó (R1-5 c).
     * `ArrayList` copia con `toArray`, que aguanta un borrado a la mitad; `toList()` no (r2 R2-6).
     */
    internal fun idsVivos(): List<AttemptId> = ArrayList(intentos.values).filterNot { it.retirado }.map { it.id }

    /**
     * Un `Registro` nunca queda como lápida sin evento terminal (r2 R2-2). Si terminó sin final (`fondo` cancelado), quien
     * mira ya recibió lo de la memoria ([Registro.soltarDesdeMemoria], R6-1); aquí, después y en `NonCancellable`, si no salió
     * se escribe el veto (regla N: con fila o sin ella) y lo que diga la fila sale por el embudo (sólo un definitivo
     * reemplaza). Si el veto no entra porque la fila ya era de otro, el `Registro` es [Registro.ajeno] (v3.1).
     * D4: una cancelación frenada por una hermana ilegible también deja su veto: el folio nuevo no salió ni saldrá.
     */
    private suspend fun cerrarSinFinal(r: Registro) {
        if (!r.soltarDesdeMemoria()) return
        val f = intentar {
            enLibreta {
                if (!r.pasoElPunto() && !libreta.vetarPorCorte(nuevaFila(r.solicitud)) && !r.anotado) r.ajeno = true
                libreta.buscar(r.id)
            }
        } ?: return
        r.emitir(contestarDesdeLaFila(f, r.solicitud))
    }

    /**
     * Regla M: un folio de este proceso se contesta desde su `Registro`; con otro contrato, `CONTRATO_DISTINTO` sólo a quien
     * preguntó. Un vivo entrega su historia (pinta el paso actual); una lápida, SÓLO su final vigente y al instante (r10: nadie
     * espera a Room por un final que ya está en memoria). Si ese final es `PorConfirmar`, se refresca de la fila en `fondo`.
     */
    private fun adjuntar(r: Registro, s: Solicitud): Flow<EventoDeCobro> = flow {
        if (!mismaSolicitud(r.solicitud, s)) return@flow emit(CONTRATO_DISTINTO)
        val final = r.actual?.takeIf { r.retirado } ?: return@flow emitAll(observar(r))
        if (final is PorConfirmar) refrescarDesdeLaFila(r)
        emit(final)
    }

    /**
     * R10-1: una lápida en duda lee su fila en `fondo`, sin que nadie la espere, por si un definitivo se guardó en la libreta y
     * su publicación falló (también en la devolución, Codex r1); el definitivo sale por el `Registro` (a `resolucionesTardias` y
     * como `actual` para quien reabra). Uno en vuelo por lápida.
     */
    private fun refrescarDesdeLaFila(r: Registro) {
        if (!r.refrescando.compareAndSet(false, true)) return
        fondo.launch {
            try {
                intentar { antesDeBuscar(r.id); enLibreta { libreta.buscar(r.id) } }
                    ?.let { contestarDesdeLaFila(it, r.solicitud) }?.takeIf { it !is PorConfirmar }?.let(r::emitir)
            } finally {
                r.refrescando.set(false)
            }
        }
    }

    /** Sólo lectura: la historia del `Registro` hasta su terminal. Que quien escucha se vaya no cambia NADA del intento (S1). */
    private fun observar(r: Registro): Flow<EventoDeCobro> = flow {
        var vistos = 0
        emitAll(
            r.historia.transformWhile { h ->
                for (i in vistos until h.size) emit(h[i])
                vistos = h.size
                h.lastOrNull()?.esTerminal != true
            },
        )
    }

    /**
     * Regla C: el corte es explícito y durable. `CORTADO` sólo con el veto ya escrito en la libreta ([ResultadoDelCorte]).
     * Recibe la solicitud para poder escribir el veto aunque el folio no tenga `Registro`: un corte que llega mientras el
     * folio se admite lo arbitra `anotar` (insertar-si-no-existe), y el intento termina con `NoSalioAlBanco`.
     */
    public suspend fun cortar(s: Solicitud): ResultadoDelCorte {
        // H2, en este orden: el veto en memoria (aunque el folio todavía no tenga `Registro`; su alta nace cortada), despertar lo
        // que espera (el turno o la reserva del lector) y el veto durable. Si el envío ya ganó, el trabajo sigue siendo suyo.
        val r = synchronized(monitorDeAdmision) { intentos[s.id] ?: null.also { cortesSinRegistro += s.id } }
        if (r != null) {
            if (r.retirado) return ResultadoDelCorte.SIN_INTENTO_VIVO // una lápida: ese folio ya terminó
            if (!r.pedirCortar()) return ResultadoDelCorte.YA_SALIO
            r.espera?.cancel()
        }
        val escrito = conTope { antesDeVetar(s.id); enLibreta { libreta.vetarPorCorte(nuevaFila(r?.solicitud ?: s)) } }
        // Con la fila escrita (o en otro estado), la libreta ya arbitra el alta: la memoria se suelta. Sin confirmar, se queda.
        if (escrito?.isSuccess == true) synchronized(monitorDeAdmision) { cortesSinRegistro -= s.id }
        val vetado = escrito?.getOrNull() ?: return ResultadoDelCorte.SIN_CONFIRMAR
        if (vetado) return ResultadoDelCorte.CORTADO
        // v3.1: la fila ya estaba en otro estado; si mientras tanto un intento de este folio pasó su punto, ya salió.
        return if (intentos[s.id]?.pasoElPunto() == true) ResultadoDelCorte.YA_SALIO else ResultadoDelCorte.SIN_INTENTO_VIVO
    }

    /**
     * Una lectura o escritura de la libreta con tope [Relojes.esperaLibreta] que la espera de quien llama no retiene: corre en
     * [fondo] y deja su resultado en un `Deferred`, con el fallo encapsulado (nunca llega al `Job` de [fondo], v2-3). `null` =
     * no contestó a tiempo, o [fondo] ya no corre; lo que llega después no admite ni contesta nada. La cancelación de quien
     * espera se propaga.
     */
    private suspend fun <T> conTope(bloque: suspend () -> T): Result<T>? {
        if (!fondo.isActive) return null
        val listo = CompletableDeferred<Result<T>>()
        fondo.launch { listo.complete(runCatching { bloque() }) }
        return withTimeoutOrNull(relojes.esperaLibreta) { listo.await() }
    }

    /** Una venta: su importe y su origen. Una cancelación: su original (el importe lo pone la original, no quien pide). */
    private fun mismoContrato(f: IntentoEntity, s: Solicitud) =
        f.venueId == s.venueId && f.ambito() == identidad.ambito() && when (s) {
            is SolicitudDeVenta -> f.operacion == Operacion.VENTA && f.importeCentavos == s.importeCentavos &&
                f.vinculado == (s.origen == Origen.VINCULADO_AL_POS)
            is SolicitudDeCancelacion -> f.operacion == Operacion.CANCELACION && f.operacionOriginal == s.original.valor
        }

    /** H desde la fila (R8-1): otro contrato ⇒ `CONTRATO_DISTINTO`; un `ANOTADO` de ESTE proceso sin `Registro` ⇒ duda (v3.1). */
    private fun contestarDesdeLaFila(f: IntentoEntity, s: Solicitud): EventoDeCobro = when {
        !mismoContrato(f, s) -> CONTRATO_DISTINTO
        f.estado == EstadoDelIntento.ANOTADO && f.procesoId == libreta.procesoId -> PorConfirmar(f.importeCentavos)
        else -> desdeLaFila(f)
    }

    private fun importeDe(s: Solicitud) = (s as? SolicitudDeVenta)?.importeCentavos ?: 0

    // ───────────── Antes de salir ─────────────

    private suspend fun correr(r: Registro) {
        try {
            val anotada = anotarLaFila(r) ?: return
            if (!red.hayRed()) return noSalio(r, MotivoNoSalio.SIN_RED).let {}
            if (r.cortado() || !tomarElTurno(r)) return noSalio(r, MotivoNoSalio.INTERRUMPIDO).let {}
            // T1/H1: el trabajo financiero es un `coroutineScope` con el turno tomado: la lectura de la venta, su respuesta tardía y
            // el reverso son hijos suyos, y el turno se suelta cuando terminan todos (también por excepción). Lo que sigue al final
            // durable fuera de la fila (el reporte a Avoqado, el aviso de +30) corre en `fondo`.
            try {
                queHaceElTurno = QueHace.VENTA
                coroutineScope { trabajoFinanciero(r, anotada.folioOriginal) }
            } finally {
                queHaceElTurno = null
                turnoDelBanco.unlock()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nunca escapa de fondo. R6-1: la cajera sale PRIMERO desde la memoria, sin esperar a Room. Después, lo de antes de
            // salir se cierra como NO_SALIO; lo de después, como una huérfana (NO_SE, el reverso abierto NO_CONCLUYENTE y
            // PUDO_ENTRAR si una vuelta pudo salir), en una transacción (r1 R1-5 a), y lo de la fila sale tarde. Si eso
            // también falla, la fila queda para `recuperar()`.
            r.soltarDesdeMemoria()
            val f = intentar {
                enLibreta {
                    if (r.enviado) {
                        libreta.cerrarHuerfana(r.id)
                    } else {
                        libreta.transicionar(r.id, EstadoDelIntento.ANOTADO) {
                            it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO)
                        } ?: libreta.buscar(r.id)
                    }
                }
            }
            f?.let { r.emitir(contestarDesdeLaFila(it, r.solicitud)) }
        }
    }

    /**
     * Con el turno tomado: de la sesión al final del intento. Task 6 (§4, paso 8): desde el punto sin retorno la VENTA corre en
     * `NonCancellable` hasta su final (la respuesta, el compromiso, cada vuelta y `alPlazo`): una cancelación de [fondo] ya no
     * deja una venta salida a medias. La cajera no espera: `onCancelling` le publica `PorConfirmar` desde la memoria ([arrancar]).
     * La cancelación (T9) se queda como estaba.
     */
    private suspend fun trabajoFinanciero(r: Registro, folioOriginal: Long?) {
        val salida = antesDeSalir(r, folioOriginal) ?: return
        antesDelPuntoSinRetorno()
        if (r.solicitud is SolicitudDeVenta) withContext(NonCancellable) { sinRetorno(r, salida) } else sinRetorno(r, salida)
    }

    /** Pasos 8 en adelante: el CAS `paso` y, sin nada entre los dos, la escritura de `ENVIADO` (+ `PENDIENTE` en la venta). */
    private suspend fun sinRetorno(r: Registro, salida: Salida) {
        // R4-2: el punto de no retorno vive en memoria (un CAS). Un corte que ganó antes gana siempre, con su veto durable.
        if (!r.pasarElPuntoSinRetorno()) {
            enLibreta { libreta.vetarPorCorte(nuevaFila(r.solicitud)) }
            return emitirFila(r)
        }
        val t0 = ahora()
        bitacora("CAS_PASO")
        if (r.solicitud is SolicitudDeVenta) {
            if (!enLibreta { libreta.marcarEnviado(r.id, t0, salida.datos) }) return emitirFila(r) // no salió: corte, fila en otro estado o lectura repetida
            bitacora("MARCAR_ENVIADO")
        } else {
            // T9: preflight válido no es cancelación autorizada: este CAS vuelve a revisar original, venue, ámbito y huellas.
            val enviada = enLibreta { libreta.marcarCancelacionEnviada(r.id, t0, salida.datos) }
            if (enviada != ResultadoDeEnviarCancelacion.Enviada) {
                // r1 C: con su motivo verdadero; si la propia fila ya no aplica (corte, otro estado), manda la fila (H).
                val motivo = motivoDe(enviada) ?: return run {
                    val f = enLibreta { libreta.buscar(r.id) }
                    r.emitir(f?.let { contestarDesdeLaFila(it, r.solicitud) } ?: PorConfirmar(r.importeCentavos))
                }
                noSalio(r, motivo)
                return
            }
        }
        r.enviado = true
        if (r.solicitud is SolicitudDeVenta) despuesDeSalir(r, salida, t0) else despuesDeCancelar(r, salida, t0)
    }

    /** La fila de este folio y su folio original (sólo la cancelación). */
    private class Anotada(val folioOriginal: Long?)

    /**
     * Regla N: la fila va PRIMERO, antes del turno; todo «no salió» de este folio, también sin red, sale de ella. Si la fila ya
     * existía (v3.1), este `Registro` no es su dueño: contesta desde la fila, con el contrato de la fila, y no deja lápida.
     * `null` = terminó aquí, con su terminal ya emitido.
     */
    private suspend fun anotarLaFila(r: Registro): Anotada? {
        val s = r.solicitud
        if (s is SolicitudDeCancelacion) return Anotada(anotarLaCancelacion(r, s) ?: return null)
        s as SolicitudDeVenta
        r.emitir(EventoDeCobro.Iniciado(s.id, identidad, Operacion.VENTA, s.importeCentavos))
        if (!enLibreta { libreta.anotar(nuevaFila(s)) }) {
            r.ajeno = true
            antesDeBuscar(s.id)
            val f = enLibreta { libreta.buscar(s.id) }
            if (f == null) {
                // DP3: sin fila, `anotar` no insertó porque la app no lo dejó (`alAnotar`: la Caja ya no está abierta). Nada se anotó
                // ni salió; este folio queda como lápida con su «no salió».
                r.ajeno = false
                r.emitir(NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null))
                return null
            }
            r.emitir(contestarDesdeLaFila(f, s))
            return null
        }
        r.anotado = true
        return Anotada(null)
    }

    /**
     * El mapa (v3): UN `tryLock`; si gana, sigue con el turno. Si pierde, avisa según lo que hace la dueña (T8) y espera con
     * `lock()`, cuya cancelación es atómica: [cortar] cancela esa espera y el turno nunca queda tomado por quien ya se fue.
     * `false` = la cortaron mientras esperaba (no tiene el turno). La espera no tiene reloj propio: la corta el vigía de V20.
     */
    private suspend fun tomarElTurno(r: Registro): Boolean {
        if (turnoDelBanco.tryLock()) return true
        r.emitir(if (queHaceElTurno == QueHace.REVERSANDO) EventoDeCobro.EsperandoReversoAnterior else EventoDeCobro.EsperandoElTurno)
        if (esperarCortable(r) { turnoDelBanco.lock() } == null) return false
        if (!r.cortado()) return true
        turnoDelBanco.unlock() // lo tomó justo cuando la cortaron
        return false
    }

    /**
     * H2: una espera que [cortar] despierta (cancela ESA espera, no el intento). `null` = la cortaron; su cancelación deshizo lo
     * que tomaba. La cancelación del intento mismo sigue su camino.
     */
    private suspend fun <T> esperarCortable(r: Registro, bloque: suspend () -> T): T? = coroutineScope {
        val espera = async { bloque() }
        r.espera = espera
        if (r.cortado()) espera.cancel() // el corte llegó antes de que hubiera qué despertar
        try {
            espera.await()
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            r.espera = null
        }
    }

    /**
     * Pasos 5 a 10 (r4 R4-03), de la venta y de la cancelación, con el turno tomado. `null` = terminó sin salir, con su terminal
     * ya emitido. La cancelación agrega el preflight de Blumon después de la admisión y antes de gastar contador (T9, paso 4).
     */
    private suspend fun antesDeSalir(r: Registro, folioOriginal: Long?): Salida? {
        val s = r.solicitud
        val operacion = if (s is SolicitudDeCancelacion) Operacion.CANCELACION else Operacion.VENTA
        if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO)
        val sesion = sesionConTurno(ahora() + relojes.esperaSesion) ?: return noSalio(r, MotivoNoSalio.SIN_LLAVES) // DP5: NO_SE_ABRIO
        // T7/H7: la reserva FÍSICA del lector se pide ya con el turno; cortada mientras se confirma, se suelta y no se lee.
        val reservado = esperarCortable(r) { lector.reservar(r.id) }
        if (reservado != true || r.cortado()) {
            val cierre = if (reservado == true) lector.soltar(r.id) else CierreDelLector.NO_SE_ABRIO
            return noSalio(r, if (r.cortado()) MotivoNoSalio.INTERRUMPIDO else MotivoNoSalio.TERMINAL_OCUPADA, cierre = cierre)
        }
        try {
            // T9, paso 4 (r1 A): ¿Blumon deja cancelar esa venta? ANTES de pedir la tarjeta (no usa nada de ella) y de gastar
            // contador. Un «sí» no autoriza: lo decide el CAS de envío. Sin respuesta (r1 B) es «sin conexión», no un «no».
            if (folioOriginal != null) {
                val pre = conBuzon(relojes.esperaRespuesta) { espera, alLeer -> blumon.validarCancelacion(sesion, folioOriginal, espera, alLeer) }
                when (Clasificador.preflightDeCancelacion(pre, identidad.ambiente)) {
                    true -> if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO)
                    false -> return noSalio(r, MotivoNoSalio.CANCELACION_NO_PERMITIDA)
                    // Ronda 2 · Q: no salió ⇒ INTERRUMPIDO (como la venta y la cancelación); sin respuesta o transporte dudoso ⇒ SIN_RED.
                    null -> return noSalio(r, if (pre == Respuesta.NoEnviada) MotivoNoSalio.INTERRUMPIDO else MotivoNoSalio.SIN_RED)
                }
            }
            r.emitir(EventoDeCobro.PideTarjeta)
            val leida = try {
                withTimeoutOrNull(relojes.esperaLectura) {
                    lector.leer(operacion, r.importeCentavos, relojes.esperaLectura)
                }
            } catch (e: Exception) {
                // DP5: `leer` lanzó: el cierre de este folio lo dice `soltar`; si ni eso se guarda, manda la falla de `leer`.
                if (e !is CancellationException) intentar { enLibreta { libreta.guardarCierreDelLector(r.id, lector.soltar(r.id)) } }
                throw e
            }
            // DP5 (invariante 11): el cierre de ESTE folio, el de su `leer`; si no regresó (venció o la cortaron), el de `soltar`.
            enLibreta { libreta.guardarCierreDelLector(r.id, leida?.cierre ?: lector.soltar(r.id)) }
            val lectura = when (leida) {
                null -> return noSalio(r, MotivoNoSalio.LECTURA_VENCIDA)
                is ResultadoDeLectura.Leida -> leida.lectura
                is ResultadoDeLectura.Cortada -> return noSalio(r, MotivoNoSalio.LECTURA_CORTADA)
                is ResultadoDeLectura.Cancelada -> return noSalio(r, MotivoNoSalio.CANCELADA_EN_LECTOR)
                is ResultadoDeLectura.Vencida -> return noSalio(r, MotivoNoSalio.LECTURA_VENCIDA)
            }
            if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO)
            val combinacion = when (val a = TablaDeAdmision.evaluar(lectura, operacion, r.importeCentavos)) {
                is Admision.Admitida -> a.combinacion
                is Admision.NoAdmitida -> return noSalio(r, MotivoNoSalio.NO_ADMITIDA, a.motivo)
            }
            // Amex no gasta contador; las demás lo reservan durable ANTES de cifrar.
            var contador: Long? = null
            val material = if (armado.necesitaDukpt(lectura)) {
                contador = enLibreta { libreta.reservarContador(sesion.ksnBaseCanonica.hexABytes(), sesion.ultimoContadorDeBlumon.toLong()) }
                    ?: return noSalio(r, MotivoNoSalio.CONTADOR_AGOTADO).also { pedirLlavesNuevas() }
                val n = contador.toInt()
                // Un préstamo: la copia es sólo para armar ESTE cuerpo. Si el material ya se cerró, no sale.
                sesion.material.usar { ipek, ksn -> MaterialDukpt(ipek.copyOf(), ksn.copyOf(), n) }
                    ?: return noSalio(r, MotivoNoSalio.SIN_LLAVES)
            } else {
                null
            }
            val cuerpo = try {
                if (folioOriginal != null) armado.cancelacion(s.id, r.importeCentavos, lectura, material)
                else armado.venta(s.id, r.importeCentavos, lectura, material)
            } finally {
                material?.ipek?.fill(0)
                material?.ksnBase?.fill(0)
            }
            val pan = lectura.pan()
            val datos = DatosDelEnvio(
                ksnBase = material?.let { sesion.ksnBaseCanonica }, contadorUsado = contador,
                marca = combinacion.marca, medio = combinacion.medio, bin = lectura.bin(), ultimos4 = lectura.ultimos4(),
                paisEmisor = lectura.paisEmisor(), huellaTarjeta = pan?.let(huella::de),
                huellaLectura = lectura.huellaDeLectura()?.let(huella::de),
            )
            // Paso 7 (§4, #4), todavía cortable: si el token vale menos de `ahora() + 60 s`, se renueva con las reglas del paso 2
            // (sólo el token, las mismas llaves; el nuevo vale ≥ 120 s y no está en `tokensMalos`). Después del CAS ya no se renueva.
            if (!tokenSirve(MARGEN_ANTES_DEL_CAS)) {
                renovarTokenConTurno(this.sesion?.token, esperaDelToken(relojes.esperaRespuesta))
                if (!tokenSirve(MARGEN_DEL_TOKEN)) return noSalio(r, MotivoNoSalio.SIN_LLAVES)
            }
            val vigente = this.sesion?.takeIf { it.material === sesion.material } ?: return noSalio(r, MotivoNoSalio.SIN_LLAVES)
            // Luego, 60 s desde el toque de «Cobrar»: la venta ya no sale.
            if (s is SolicitudDeVenta && ahora() >= s.tocadoEn + relojes.plazoToque) return noSalio(r, MotivoNoSalio.PLAZO)
            return Salida(vigente, cuerpo, Clasificador.Esperado(s.id, r.importeCentavos, pan, identidad.ambiente), datos, folioOriginal)
        } finally {
            lector.soltar(r.id) // paso 10: idempotente; sólo suelta una reserva que no llegó a leer
        }
    }

    /**
     * DP5, en la misma escritura: si la lectura ya guardó su cierre, ése manda; si este folio sale antes de leer, [cierre]
     * (nunca abrió la antena, o lo que dijo `soltar` de su reserva).
     */
    private suspend fun noSalio(
        r: Registro, motivo: MotivoNoSalio, admision: MotivoNoAdmitida? = null, cierre: CierreDelLector = CierreDelLector.NO_SE_ABRIO,
    ): Salida? {
        val f = enLibreta {
            libreta.transicionar(r.id, EstadoDelIntento.ANOTADO) {
                it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = motivo, lectorCierre = it.lectorCierre ?: cierre)
            } ?: libreta.buscar(r.id)
        }
        // Regla N: el «no salió» sólo con su fila; si la fila dice otra cosa, manda la fila.
        val propio = f != null && f.estado == EstadoDelIntento.NO_SALIO && f.motivoNoSalio == motivo
        r.emitir(if (propio) NoSalioAlBanco(motivo, admision) else f?.let(::desdeLaFila) ?: PorConfirmar(r.importeCentavos))
        return null
    }

    /**
     * T9, regla N: la fila de ESTA cancelación, en la misma transacción que la decide. Si no se admite, queda `NO_SALIO` con
     * su motivo y así se contesta; si el folio ya tenía fila, se contesta desde ella y este `Registro` es ajeno. Regresa el
     * folio de Blumon de la venta que se cancela, o `null` con el terminal ya emitido.
     */
    private suspend fun anotarLaCancelacion(r: Registro, s: SolicitudDeCancelacion): Long? {
        val anotada = enLibreta { libreta.anotarCancelacion(nuevaFila(s), identidad.ambito()) }
        val (f, o) = enLibreta { libreta.buscar(s.id) to libreta.buscar(s.original) }
        // Ola final, 4ª parte · 1b (r25 A1): el importe sólo sale de la fila si es de ESTE contrato; la de otro (`FolioUsado`) no
        // se le enseña a quien preguntó: 0 = «todavía no se sabe».
        r.importeCentavos = f?.takeIf { mismoContrato(it, s) }?.importeCentavos ?: 0
        r.emitir(EventoDeCobro.Iniciado(s.id, identidad, Operacion.CANCELACION, r.importeCentavos))
        if (anotada == ResultadoDeAnotarCancelacion.Anotada) {
            r.anotado = true
            return o?.operationNumber ?: null.also { noSalio(r, MotivoNoSalio.SIN_VENTA_APROBADA) } // la libreta ya lo revisó
        }
        if (anotada == ResultadoDeAnotarCancelacion.FolioUsado) r.ajeno = true else r.anotado = true
        r.emitir(f?.let { contestarDesdeLaFila(it, s) } ?: PorConfirmar(r.importeCentavos))
        return null
    }

    /** `null`: la propia fila ya no aplica (no está, no es cancelación, ya no está `ANOTADO` o la cortaron): contesta la fila. */
    private fun motivoDe(e: ResultadoDeEnviarCancelacion): MotivoNoSalio? = when (e) {
        ResultadoDeEnviarCancelacion.OtraTarjeta -> MotivoNoSalio.OTRA_TARJETA
        ResultadoDeEnviarCancelacion.LecturaRepetida -> MotivoNoSalio.LECTURA_REPETIDA
        ResultadoDeEnviarCancelacion.OtroAmbito -> MotivoNoSalio.OTRO_AMBITO
        ResultadoDeEnviarCancelacion.SinVentaAprobada -> MotivoNoSalio.SIN_VENTA_APROBADA
        ResultadoDeEnviarCancelacion.YaExiste -> MotivoNoSalio.CANCELACION_YA_EXISTE
        ResultadoDeEnviarCancelacion.YaNoAplica, ResultadoDeEnviarCancelacion.Enviada -> null
    }

    /** De una cancelación, el importe, el origen y `vinculado` los pone la libreta desde la original ([Libreta.anotarCancelacion]). */
    private fun nuevaFila(s: Solicitud): IntentoEntity {
        val origen = (s as? SolicitudDeVenta)?.origen ?: Origen.VINCULADO_AL_POS
        return IntentoEntity(
            attemptId = s.id.valor, operacion = if (s is SolicitudDeVenta) Operacion.VENTA else Operacion.CANCELACION,
            venueId = s.venueId, importeCentavos = importeDe(s), vinculado = origen == Origen.VINCULADO_AL_POS,
            posId = identidad.posId, serieBlumon = identidad.serieBlumon, ambiente = identidad.ambiente,
            versionSdk = identidad.versionSdk, origen = origen, operacionOriginal = (s as? SolicitudDeCancelacion)?.original?.valor,
        ).let { f ->
            // DP3: la Caja del folio, congelada en su fila (la hora de pared la pone la libreta al anotar).
            val caja = (s as? SolicitudDeVenta)?.caja ?: return@let f
            f.copy(
                shiftMembership = caja.shiftMembership, localShiftSessionId = caja.localShiftSessionId,
                cashDrawerSessionId = caja.cashDrawerSessionId, serverShiftId = caja.serverShiftId, contextoJson = caja.contextoJson,
            )
        }
    }

    // ───────────── La sesión (Global Constraints, r4 R4-05): sólo con el turno tomado ─────────────

    /** 9e r1 (Codex #4): el token vence en menos de [MARGEN_DEL_TOKEN]. */
    private fun porVencer(): Boolean = venceEn?.let { ahora() >= it - MARGEN_DEL_TOKEN } == true

    /** Pasos 2 y 7: el token instalado no contestó 401/403 y vale al menos hasta `ahora() + margen` (sin `expires_in`: 23 h). */
    private fun tokenSirve(margen: Long): Boolean =
        sesion?.let { !tokenRechazado(it.token) && ahora() + margen < (venceEn ?: Long.MAX_VALUE) } == true

    /**
     * Paso 5: la usable, o una nueva. Con el turno ningún reverso convive con quien lo tiene, así que las LLAVES se renuevan aquí
     * si se pidieron ([pedirLlavesNuevas]) sin más revisión. Un token vencido, rechazado (401/403) o por vencer sólo renueva el
     * token; si ni eso se puede, `null` ⇒ `SIN_LLAVES` (iría con un token que ya no sirve). Sin `withTimeout` alrededor de la
     * sesión (R3-4): el plazo es el del transporte.
     */
    private suspend fun sesionConTurno(limite: Long): SesionBlumon? {
        if (cerrado) return null
        if (sesion == null || renovarLlaves) {
            val espera = minOf(relojes.esperaSesion, limite - ahora()).takeIf { it > 0 } ?: return null
            if (!iniciarSesion(espera)) return null
        }
        if (!tokenSirve(MARGEN_DEL_TOKEN)) renovarTokenConTurno(sesion?.token, esperaDelToken(limite - ahora()))
        // Paso 2: el token (renovado o no) se acepta sólo si no está en `tokensMalos` y vale ≥ 120 s; si no, `SIN_LLAVES`.
        return sesion?.takeIf { tokenSirve(MARGEN_DEL_TOKEN) }
    }

    /** Con el turno: pide e instala una sesión nueva (llaves nuevas). `false` = no se pudo o [fondo] ya terminó (R2-5). */
    private suspend fun iniciarSesion(espera: Long): Boolean {
        val pedida = ahora()
        bitacora("SESION")
        val nueva = intentar { blumon.iniciarSesion(espera.milliseconds) } ?: return false
        if (cerrado) {
            nueva.material.close()
            return false
        }
        val vieja = sesion
        sesion = nueva
        venceEn = pedida + (nueva.vigenciaMs ?: VIGENCIA_SIN_EXPIRES_IN)
        vieja?.material?.takeIf { it !== nueva.material }?.close()
        renovarLlaves = false
        return true
    }

    /**
     * 9e #2: pide la sesión antes de la primera venta, para que una red lenta no se coma los `esperaSesion` de la venta (token,
     * `init` y llaves son 4 POST, cada uno con su TLS); 9e r1 (Codex #4): y renueva el token que está por vencer. Lo lanza la
     * vuelta del proceso sin esperarlo. H8: toma el turno con `tryLock` y lo conserva hasta terminar; si está ocupado, no hace
     * nada (es sólo una optimización: la venta pide lo que le falte). Corre dentro de [fondo] (R2-5), con el mismo plazo que la
     * sesión de una venta (`esperaSesion`).
     */
    public suspend fun calentar() {
        fondo.launch {
            // §4: sólo toma el dueño si de verdad hay que ir a la red; con el dueño ocupado, nada.
            if (cerrado || (sesion != null && !porVencer()) || !tomar(Dueno.Calentando, Ocupacion.PREPARANDO_TERMINAL)) return@launch
            try {
                if (!turnoDelBanco.tryLock()) return@launch
                try {
                    queHaceElTurno = QueHace.PREPARANDO
                    calentarConTurno()
                } finally {
                    queHaceElTurno = null
                    turnoDelBanco.unlock()
                }
            } finally {
                soltar(Dueno.Calentando)
            }
        }.join()
    }

    private suspend fun calentarConTurno() {
        if (cerrado) return
        val actual = sesion
        if (actual != null && !porVencer()) return
        if (actual != null) {
            renovarTokenConTurno(actual.token, esperaDelToken(relojes.esperaSesion)) // sólo el token: las mismas llaves
            return
        }
        iniciarSesion(relojes.esperaSesion)
    }

    /** Una renovación del token nunca dura más que una espera de sesión ni más que una vuelta del reverso. */
    internal fun esperaDelToken(presupuesto: Long) = minOf(relojes.esperaSesion, relojes.esperaReverso, presupuesto)

    /** T5: un 401/403 a una petición que salió con [token]. Con el turno tomado (lo llama su dueña). */
    @JvmSynthetic internal fun tokenVencido(token: String) {
        tokensMalos[token] = Unit
    }

    /** T5: [token] ya contestó 401/403. */
    @JvmSynthetic internal fun tokenRechazado(token: String): Boolean = token in tokensMalos

    /**
     * El contador agotado (o, en las pruebas, otra causa): la siguiente venta pide llaves nuevas. Sólo una bandera: nunca corre
     * durante un reverso (T5).
     */
    internal fun pedirLlavesNuevas() {
        renovarLlaves = true
    }

    /**
     * Sólo con el turno tomado. Cambia el token de la sesión sin tocar sus llaves (los mismos arreglos de IPEK y base). Si el
     * instalado ya no es [viejo], sirve y no vence pronto, se usa sin pedir otro. `null` si no se pudo dentro de [espera].
     */
    @JvmSynthetic internal suspend fun renovarTokenConTurno(viejo: String?, espera: Long): String? {
        val actual = sesion
        if (actual != null && actual.token != viejo && !tokenRechazado(actual.token) && !porVencer()) return actual.token
        val pedida = ahora()
        bitacora("SESION")
        val nuevo = withTimeoutOrNull(espera) { intentar { blumon.renovarToken(espera.milliseconds) } } ?: return null
        if (actual != null) {
            sesion = actual.conToken(nuevo) // el MISMO material: ni se copia ni se cierra (v4-8)
            venceEn = pedida + (nuevo.vigenciaMs ?: VIGENCIA_SIN_EXPIRES_IN)
        }
        return nuevo.valor
    }

    // ───────────── A y G. Después de salir ─────────────

    /**
     * H1: la lectura de la venta, su respuesta tardía y el reverso son HIJOS de este alcance, que vive dentro del turno: el turno
     * se suelta cuando todos terminan. El aviso de +30 (la cajera) sí va en [fondo]: sólo avisa, nunca suelta el turno.
     */
    private suspend fun despuesDeSalir(r: Registro, salida: Salida, t0: Long) = coroutineScope {
        r.emitir(EventoDeCobro.Autorizando)
        val cajera = fondo.launch { delay(t0 + relojes.peorCasoCajera - ahora()); soltarALaCajera(r) }
        try {
            val venta = async {
                intentar {
                    blumon.cobrar(
                        salida.sesion, salida.cuerpo, relojes.esperaRespuesta.milliseconds,
                        LimitesDelEnvio(t0 + relojes.primerByteVenta, t0 + relojes.envioVenta, t0 + relojes.esperaRespuesta),
                    )
                } ?: Respuesta.SinRespuesta("EXCEPCION", false)
            }
            val respuesta = withTimeoutOrNull(t0 + relojes.esperaRespuesta - ahora()) { venta.await() }
            if (respuesta == null) { // A: sin respuesta a los 15 s
                r.emitir(EventoDeCobro.RevisandoConElBanco)
                // ponytail: la lectura tardía se espera hasta el fin del veto (+55); el transporte real corta a los 15 s, así que
                // el tope sólo frena a un puerto que nunca contesta y no retiene el turno más allá de lo que ya lo retiene el reverso.
                launch {
                    val tarde = withTimeoutOrNull(t0 + relojes.finDelVeto - ahora()) { venta.await() }
                    if (tarde != null) guardarRespuestaTardia(r.id, tarde, salida) else venta.cancel()
                }
                return@coroutineScope caminoDelReverso(r, salida, t0)
            }
            if (Clasificador.pideLlavesNuevas(respuesta)) pedirLlavesNuevas() // T8 arreglos 1 (D)
            if (respuesta is Respuesta.Http && respuesta.codigo in TOKEN_VENCIDO) tokenVencido(salida.sesion.token)
            // Task 9 (§4, paso 10): lo leído ya está en `d`; si su guardado falla, sólo se repite el guardado ([guardarLeido]).
            when (val d = Clasificador.venta(respuesta, salida.esperado, catalogo)) {
                is DesenlaceDeVenta.Aprobada -> {
                    guardarLeido(t0) { libreta.guardarAprobacion(r.id, d.operationNumber, d.autorizacion) }
                    emitirFila(r)
                }
                is DesenlaceDeVenta.Rechazada -> {
                    guardarLeido(t0) { libreta.guardarRechazo(r.id, d.codigo, d.leyenda) }
                    emitirFila(r)
                }
                DesenlaceDeVenta.NoEnviada -> {
                    // Cero bytes: el pendiente se cierra sin reverso.
                    guardarLeido(t0) {
                        libreta.transicionar(r.id, EstadoDelIntento.ENVIADO) {
                            it.copy(
                                estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO, reverso = EstadoDelReverso.NINGUNO,
                            )
                        }
                    }
                    emitirFila(r)
                }
                DesenlaceDeVenta.NoSe -> {
                    r.emitir(EventoDeCobro.RevisandoConElBanco)
                    caminoDelReverso(r, salida, t0)
                }
                is DesenlaceDeVenta.DebeReversar -> {
                    // El aviso sale en el instante, antes de tocar la libreta. La evidencia del parcial se guarda ANTES de
                    // reversar, y nunca promueve el estado.
                    r.emitir(EventoDeCobro.RevisandoConElBanco)
                    guardarLeido(t0) {
                        libreta.transicionar(r.id, EstadoDelIntento.ENVIADO) {
                            it.copy(parcialOperacion = d.operationNumber, parcialImporteCentavos = d.importeAutorizadoCentavos)
                        }
                    }
                    caminoDelReverso(r, salida, t0)
                }
            }
        } finally {
            cajera.cancel()
        }
    }

    /**
     * Después del arbitraje una respuesta de la venta sólo se guarda como evidencia (la libreta lo decide por CAS): el
     * aprobado, el rechazo y el parcial, éste con su folio e importe ya cotejados (r2 R2-3, familia C). `NoSe` no trae nada.
     */
    private suspend fun guardarRespuestaTardia(id: AttemptId, r: Respuesta, salida: Salida) {
        if (Clasificador.pideLlavesNuevas(r)) pedirLlavesNuevas()
        // T1: llega con el turno de su venta tomado; su 401 marca el token con el que salió.
        if (r is Respuesta.Http && r.codigo in TOKEN_VENCIDO) tokenVencido(salida.sesion.token)
        when (val d = Clasificador.venta(r, salida.esperado, catalogo)) {
            is DesenlaceDeVenta.Aprobada -> intentar { enLibreta { libreta.guardarAprobacion(id, d.operationNumber, d.autorizacion) } }
            is DesenlaceDeVenta.Rechazada -> intentar { enLibreta { libreta.guardarRechazo(id, d.codigo, d.leyenda) } }
            is DesenlaceDeVenta.DebeReversar ->
                intentar { enLibreta { libreta.guardarParcialTardio(id, d.operationNumber, d.importeAutorizadoCentavos) } }
            DesenlaceDeVenta.NoSe, DesenlaceDeVenta.NoEnviada -> Unit
        }
    }

    /**
     * T9: la cancelación ya salió. Un solo reloj (`peorCasoCajera`) y nada se tira ([conBuzon]); a los `peorCasoCajera` termina
     * la transmisión en vivo, con `PorConfirmar` desde la memoria si el motor todavía no decidió un final ([soltarALaCajera],
     * que sin reverso no toca la fila); la pantalla la decide quien usa el motor. El desenlace va a la fila por CAS desde
     * `ENVIADO`. Nunca se reversa: `NoSe` ⇒ `NO_SE` + `PorConfirmar`.
     */
    private suspend fun despuesDeCancelar(r: Registro, salida: Salida, t0: Long) {
        r.emitir(EventoDeCobro.Autorizando)
        val cajera = fondo.launch { delay(t0 + relojes.peorCasoCajera - ahora()); soltarALaCajera(r) }
        try {
            val folio = requireNotNull(salida.folioOriginal)
            val respuesta = conBuzon(relojes.peorCasoCajera) { espera, alLeer -> blumon.cancelar(salida.sesion, folio, salida.cuerpo, espera, alLeer) }
            if (Clasificador.pideLlavesNuevas(respuesta)) pedirLlavesNuevas()
            if (respuesta is Respuesta.Http && respuesta.codigo in TOKEN_VENCIDO) tokenVencido(salida.sesion.token)
            val cambio: (IntentoEntity) -> IntentoEntity = when (val d = Clasificador.cancelacion(respuesta, salida.esperado, catalogo)) {
                is DesenlaceDeCancelacion.Cancelada -> { f -> f.copy(estado = EstadoDelIntento.CANCELADA, operationNumber = d.operationNumber) }
                is DesenlaceDeCancelacion.Rechazada -> { f -> f.copy(estado = EstadoDelIntento.RECHAZADO, codigo = d.codigo, leyenda = d.leyenda) }
                DesenlaceDeCancelacion.NoEnviada -> { f -> f.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO) }
                DesenlaceDeCancelacion.NoSe -> { f -> f.copy(estado = EstadoDelIntento.NO_SE) }
            }
            enLibreta { libreta.transicionar(r.id, EstadoDelIntento.ENVIADO, cambio) }
            emitirFila(r)
        } finally {
            cajera.cancel()
        }
    }

    /**
     * T9, regla 5 (la de `unaVuelta`): la llamada recibe [espera] entera y deja en un buzón lo que el transporte lee ANTES de
     * reanudar; si el reloj de afuera (el mismo, nunca más corto) vence después, se usa lo del buzón.
     */
    private suspend fun conBuzon(espera: Long, llamada: suspend (Duration, (Respuesta) -> Unit) -> Respuesta): Respuesta {
        val buzon = AtomicReference<Respuesta?>(null)
        val r = withTimeoutOrNull(espera) { intentar { llamada(espera.milliseconds) { buzon.compareAndSet(null, it) } } ?: Respuesta.SinRespuesta("EXCEPCION", false) }
        return buzon.get() ?: r ?: Respuesta.SinRespuesta("TIEMPO", false)
    }

    /**
     * G con la vara A (R4-1): a los `peorCasoCajera` desde t0 termina la transmisión en vivo. Si el motor todavía no decidió un
     * final, quien escucha recibe `PorConfirmar`, publicado desde la memoria. Task 6 (§4): el reloj de pantalla SÓLO LEE: no
     * escribe la fila (antes la pasaba a `NO_SE`); la cierra el propio intento (su final o `alPlazo`) o un `recuperar`. Qué ve la
     * cajera lo decide quien usa el motor con la fila (`textoDeLaCajera`).
     */
    private fun soltarALaCajera(r: Registro) {
        if (r.terminado) return
        r.emitir(PorConfirmar(r.importeCentavos))
    }

    // ───────────── Ayudas ─────────────

    /** ENVIADO ⇒ NO_SE por CAS (un `PENDIENTE` queda `NINGUNO`: ningún reverso salió); si la fila ya cambió, se queda como esté. */
    internal fun ponerNoSe(id: AttemptId) {
        libreta.transicionar(id, EstadoDelIntento.ENVIADO) {
            it.copy(estado = EstadoDelIntento.NO_SE, reverso = if (it.reverso == EstadoDelReverso.PENDIENTE) EstadoDelReverso.NINGUNO else it.reverso)
        }
    }

    internal suspend fun emitirFila(r: Registro) {
        val f = enLibreta { libreta.buscar(r.id) }
        r.emitir(f?.let(::desdeLaFila) ?: PorConfirmar(r.importeCentavos))
    }

    internal fun publicarTardia(id: AttemptId, e: EventoDeCobro) {
        tardias.tryEmit(id to e)
    }

    internal suspend fun <T> enLibreta(bloque: () -> T): T = withContext(io) { bloque() }

    /** Lo que falla se vuelve `null`; la cancelación siempre sigue su camino. */
    internal suspend fun <T> intentar(bloque: suspend () -> T): T? = try {
        bloque()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    internal companion object {
        private const val LIBRE = 0
        private const val ENVIANDO = 1
        private const val CORTADO = 2
        /** R24-2: un evento propio, nunca un «no salió»: el folio pudo salir y hasta aprobarse. */
        val CONTRATO_DISTINTO: EventoDeCobro = EventoDeCobro.ContratoDistinto
        internal val TOKEN_VENCIDO = setOf(401, 403)
        /** 9e r1 (Codex #4): el token se renueva cuando le quedan menos de 2 min (paso 2). */
        private const val MARGEN_DEL_TOKEN = 120_000L
        /** Paso 7: antes del CAS el token vale al menos 60 s más; si no, se renueva con las reglas del paso 2. */
        private const val MARGEN_ANTES_DEL_CAS = 60_000L
        /** Paso 2: un token sin `expires_in` vale 23 h. */
        private const val VIGENCIA_SIN_EXPIRES_IN = 23 * 3_600_000L
        private const val LEYENDA_GENERICA = "RECHAZADA"

        /** H: la fila manda. ENVIADO y NO_SE ⇒ PorConfirmar; ANOTADO ⇒ NO_SALIO(INTERRUMPIDO). */
        fun desdeLaFila(f: IntentoEntity): EventoDeCobro = when (f.estado) {
            EstadoDelIntento.APROBADO -> EventoDeCobro.Aprobado(
                f.operationNumber, f.autorizacion, f.paymentId, f.marca, f.medio, f.bin, f.ultimos4, f.paisEmisor,
            )
            EstadoDelIntento.RECHAZADO -> EventoDeCobro.Rechazado(f.codigo ?: Clasificador.DESCONOCIDO, f.leyenda ?: LEYENDA_GENERICA)
            EstadoDelIntento.NO_SALIO -> NoSalioAlBanco(f.motivoNoSalio ?: MotivoNoSalio.INTERRUMPIDO, null)
            EstadoDelIntento.ANOTADO -> NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null)
            EstadoDelIntento.NO_SE_COBRO -> EventoDeCobro.NoSeCobro
            EstadoDelIntento.CANCELADA -> f.operationNumber?.let(EventoDeCobro::Cancelada) ?: PorConfirmar(f.importeCentavos)
            EstadoDelIntento.NO_SE, EstadoDelIntento.ENVIADO -> PorConfirmar(f.importeCentavos)
        }
    }
}
