package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.admision.Admision
import com.avoqado.cobropropio.admision.MotivoNoAdmitida
import com.avoqado.cobropropio.admision.PerfilMedido
import com.avoqado.cobropropio.admision.Perfiles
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
import com.avoqado.cobropropio.blumon.RespuestaParaElChip
import com.avoqado.cobropropio.blumon.SesionBlumon
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.PorConfirmar
import com.avoqado.cobropropio.dominio.EvidenciaCapturada
import com.avoqado.cobropropio.dominio.Entrada as EntradaDeLaTarjeta
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.Solicitud
import com.avoqado.cobropropio.dominio.SolicitudDeCancelacion
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.Arbitraje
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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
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
 * - `SIN_CONFIRMAR`: el veto no se pudo guardar (la libreta falló; un intento en curso quedó frenado en RAM); la app sigue consultando.
 * - `SIN_INTENTO_VIVO`: aquí no hay nada que cortar (fila en otro estado, o ya terminó); la app consulta el folio.
 */
public enum class ResultadoDelCorte { CORTADO, YA_SALIO, SIN_CONFIRMAR, SIN_INTENTO_VIVO }

/**
 * §4: lo que hace el motor. `LIBRE` = un cobro entra; si no, [MotorDeCobro.cobrar] contesta `TerminalOcupada` en el acto.
 * `PREPARANDO_TERMINAL`: la recuperación al armarse o la sesión de Blumon; `COBRANDO`: un folio; `TERMINANDO_ANTERIOR`: su reverso.
 */
public enum class Ocupacion { LIBRE, PREPARANDO_TERMINAL, COBRANDO, TERMINANDO_ANTERIOR }

/** Bloque 2: hasta cuándo puede esperar la pantalla a un folio antes de cortarlo ([MotorDeCobro.limiteDelFolio]). */
public sealed interface LimiteDelFolio {
    /** Sin contacto, o sin folio vivo: la pantalla usa su reloj de hoy, el del toque de «Cobrar». */
    public data object DelToque : LimiteDelFolio

    /** El chip ganó (o el lector se colgó) y el motor todavía no publica: nadie corta por tiempo. */
    public data object MientrasLeeElChip : LimiteDelFolio

    /** La venta por chip ya se leyó y sale al banco antes de [ms] (el reloj `ahora` del motor), o ya no sale. */
    public data class Hasta(val ms: Long) : LimiteDelFolio
}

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
 *   que diga la fila antes de salir de [intentos], y la fila la cierra [recuperar], que nunca salta una viva.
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
    /** Bloque 2: la venta por chip, con NIP o de una tarjeta que no lo pide ([Perfiles.CHIP]). La abren el laboratorio y la app, ésta en un solo lugar (`QuienAbreElChipTest`). */
    private val chip: Boolean = false,
    /** Sólo el laboratorio: la forma (nunca un valor) de lo que contestó el banco a una venta por chip. */
    private val formaDelSobre: ((AttemptId, String) -> Unit)? = null,
) {
    /** Las combinaciones que pueden ir al banco: las medidas y, con el chip abierto, las suyas. */
    internal val perfiles: List<PerfilMedido> = if (chip) Perfiles.MEDIDOS + Perfiles.CHIP else Perfiles.MEDIDOS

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

    /** Sólo las pruebas lo usan: corre en [enLibreta], antes de tocar Room; `true` si se llegó por [sinCobro]. */
    internal var antesDeRoom: (porSinCobro: Boolean) -> Unit = {}

    private val armado = ArmadoDelMensaje(identidad)

    init {
        // Lo ÚLTIMO que puede tronar al construir (revisión de la tarea 6): va después de lo que valida (el `require` de
        // [armado]) y antes del aviso de [fondo]; un constructor que truena deja el dueño de la libreta como estaba.
        libreta.tomarDueno()
    }

    /**
     * El intento vivo de este proceso (§4: a lo más uno, el del [dueno]). Al terminar sale de aquí ([retirar]): un folio terminado
     * se contesta desde su fila (una autoridad, §2). `internal` sólo para las pruebas.
     */
    internal val intentos = ConcurrentHashMap<AttemptId, Registro>()

    /** §4: quién tiene el motor. Uno a la vez (invariante 1): un folio (su `trabajo`, con su reverso), la sesión o la recuperación. */
    private sealed interface Dueno {
        data object Recuperando : Dueno
        data object Calentando : Dueno
        class Folio(val s: Solicitud) : Dueno {
            /** Su admisión terminó: ya dio de alta su `Registro` o va a soltar el motor. Lo espera otra llamada del MISMO folio. */
            val admitido = CompletableDeferred<Unit>()

            /** H2: [cortar] llegó antes que su `Registro` (bajo [candadoDelDueno]): su alta nace cortada. */
            var cortado = false
        }
    }

    /** El candado del [dueno]: corto, nunca suspende ni toca Room ni publica. Hoja del grafo de candados. */
    private val candadoDelDueno = Any()

    /** C3: nace `RECUPERANDO`; lo suelta [recuperar] cuando Room cerró las filas sin final (invariante 13). */
    private var dueno: Dueno? = Dueno.Recuperando

    private val _ocupacion = MutableStateFlow(Ocupacion.PREPARANDO_TERMINAL)

    /** Lo que hace el motor ahora (§4). Mismo contrato de quien escucha que [cobrar]. */
    public val ocupacion: StateFlow<Ocupacion> = _ocupacion.asStateFlow()

    /**
     * Task 16 (A7): `true` mientras [id] es el dueño del motor (su venta o su reverso). Es el `trabajoVivo` de `textoDeLaCajera`; el
     * dueño se suelta después del commit del final, así que quien lo lee ANTES que la fila nunca ve un final sin fila.
     */
    public fun trabajaEn(id: AttemptId): Boolean = synchronized(candadoDelDueno) { (dueno as? Dueno.Folio)?.s?.id == id }

    /**
     * Bloque 2: hasta cuándo puede esperar la pantalla a [folio] antes de cortarlo. El NIP puede tardar más que los 60 s del toque, así
     * que una venta por chip cuenta desde su `Leida`. Sólo lee memoria; un folio que no está vivo da `DelToque`.
     */
    public fun limiteDelFolio(folio: AttemptId): LimiteDelFolio {
        val r = intentos[folio]?.takeIf { !it.retirado } ?: return LimiteDelFolio.DelToque
        r.leidaDeChipEn?.let { return LimiteDelFolio.Hasta(it + relojes.margenDelChip) }
        return if (lector.sesionDeChip(folio) || lector.colgado()) LimiteDelFolio.MientrasLeeElChip else LimiteDelFolio.DelToque
    }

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

    // La sesión de Blumon: una por motor. Sólo la toca quien tiene el [dueno] (un folio o [calentar]).
    @Volatile private var sesion: SesionBlumon? = null
    @Volatile private var renovarLlaves = false

    /**
     * T5: los tokens con que salió una petición que contestó 401/403. Sólo crece, así que el orden en que llegan las respuestas da
     * igual; ninguna respuesta lo saca. Sólo quien tiene el [dueno].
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
     * existe para un intento que de verdad corre; al terminar sale de [intentos] ([retirar]).
     *
     * r7 (familia de los candados):
     * - C1: el corte y el punto de no retorno son UNA máquina CAS sin candado ([paso]: `LIBRE`, `ENVIANDO`, `CORTADO`).
     * - C3: bajo [candado] sólo se DECIDE (la historia nueva y si se publica tarde) y se encola; la publicación (el
     *   `StateFlow`, que con `Main.immediate` reanuda a quien escucha en la misma pila, y [resolucionesTardias]) sale DESPUÉS de
     *   soltarlo, por un drenador serial del propio Registro, en el MISMO orden en que se decidió (R1-7 se conserva).
     */
    internal inner class Registro(val solicitud: Solicitud, val antesDeEnviar: suspend () -> Boolean = { true }) {
        val id get() = solicitud.id

        /** El de la venta; el de una cancelación sale de la fila de su original al anotarla (0 mientras no se sabe). */
        @Volatile var importeCentavos: Long = (solicitud as? SolicitudDeVenta)?.importeCentavos ?: 0
        val historia = MutableStateFlow<List<EventoDeCobro>>(emptyList())
        @Volatile var enviado = false

        /** Bloque 2: cuándo (reloj `ahora`) entregó el lector la `Leida` de un chip; `null` = sin contacto, o todavía no lee. */
        @Volatile var leidaDeChipEn: Long? = null

        /** Su `trabajo` en [fondo]; [cortar] lo cancela (§4, «Cancelar»). Lo pone el propio trabajo antes de anotar. */
        @Volatile var trabajo: Job? = null

        /** Regla N (v3.1): `true` SÓLO cuando su PROPIO `INSERT` de `anotar` quedó confirmado. */
        @Volatile var anotado = false

        /** v3.1: perdió el `INSERT` contra una fila que ya existía: contesta desde esa fila y no publica nada. */
        @Volatile var ajeno = false

        /** Terminó y ya salió de [intentos] (después de su última escritura): quien lo tenga en la mano sólo ve su final. */
        @Volatile var retirado = false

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
     * H. El folio vivo de este proceso se contesta desde su `Registro`, sin tocar Room. Uno que no está vivo se lee una vez por
     * llave (sin candado) y se decide bajo [candadoDelDueno] SÓLO con memoria: si la lectura tronó, `PorConfirmar` y nada se
     * registra; con fila, se contesta desde la fila y nada se registra; sin fila, nace su `Registro`.
     *
     * Ninguna lectura vieja se usa: con el motor libre, la lectura la hace quien ya tomó el [dueno] para ese folio, así que nadie
     * más lo corre mientras tanto. Un «sin fila» contra el veto de [cortar] lo arbitra `anotar`.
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
     *
     * Hito 3: [antesDeEnviar] es la última palabra de la app con la tarjeta ya leída (la solicitud de la tablet pudo cerrarse mientras tanto).
     * `false` ⇒ nada sale y la fila queda `NO_SALIO(INTERRUMPIDO)`. Puede tardar: el plazo de envío se revisa después, y un corte la suelta.
     */
    public fun cobrar(s: SolicitudDeVenta, toque: Toque, antesDeEnviar: suspend () -> Boolean = { true }): Flow<EventoDeCobro> {
        // M3 (Task 6): el toque es el de ESTE folio; uno de otro folio entraría sin su CAS (y otro folio lo vencería por él).
        require(toque.folio == s.id) { "el toque es de otro folio" }
        return entrar(s, toque, antesDeEnviar)
    }

    /**
     * T9: la cancelación con la tarjeta de una venta aprobada. Las mismas reglas que [cobrar] (N, C, M y la cajera), con su
     * orden: la fila primero ([Libreta.anotarCancelacion]), una lectura nueva y su admisión, las huellas, el preflight de
     * Blumon, el contador, el punto de no retorno con [Libreta.marcarCancelacionEnviada] (original, venue, ámbito y huellas en
     * el mismo CAS) y la cancelación. Nunca se reversa: sin respuesta, `NO_SE` + `PorConfirmar`. Mismo contrato de quien
     * escucha que [cobrar]. §4: toma el dueño igual; con el motor ocupado contesta en el acto `TerminalOcupada` («No se canceló:
     * la terminal está ocupada») y no ejecuta nada.
     */
    public fun cancelar(s: SolicitudDeCancelacion): Flow<EventoDeCobro> = entrar(s, null) { true }

    private fun entrar(s: Solicitud, toque: Toque?, antesDeEnviar: suspend () -> Boolean): Flow<EventoDeCobro> = flow {
        when (val entrada = admitir(s, toque, antesDeEnviar)) {
            is Adjuntar -> emitAll(adjuntar(entrada.r, s))
            is Contestar -> emit(entrada.e)
            is Arrancar -> emitAll(arrancar(entrada.r, entrada.dueno)) // sin ningún punto de suspensión desde el candado
        }
    }

    /**
     * §4: la puerta del dueño. Sólo un folio que tomó el dueño llega a la admisión de H; si no la arranca, lo suelta ahí mismo.
     * Si el dueño es este MISMO folio y todavía no da de alta su `Registro`, se espera su admisión y
     * se vuelve a mirar: manda lo que deje (su `Registro` o la fila), nunca la solicitud de quien llegó primero (R8-1).
     */
    private suspend fun admitir(s: Solicitud, toque: Toque?, antesDeEnviar: suspend () -> Boolean): Entrada {
        while (true) {
            var entrando: Dueno.Folio? = null
            val mio = synchronized(candadoDelDueno) {
                intentos[s.id]?.let { return Adjuntar(it) } // el intento vivo de este folio
                when (val d = dueno) {
                    null -> {
                        // Task 16 (rutas A7): el toque que entra mide el mismo plazo que el motor (`tocadoEn + 60 s`, paso del PLAZO):
                        // con otro instante, el vigía de la pantalla y el motor contarían relojes distintos. Se revisa antes de
                        // entregarlo: rechazado, el toque sigue sin gastar y nada se anota. La app arma solicitud y toque del mismo
                        // instante; un folio vivo o con otro dueño se contesta arriba sin mirar el toque.
                        require(toque == null || toque.t == (s as? SolicitudDeVenta)?.tocadoEn) { "el toque es de otro instante" }
                        // Sólo el vigía vence un toque; uno ya entregado (otra llamada del mismo folio) entra.
                        val entro = toque?.entregar() == true
                        if (toque != null && !entro && toque.vencido) return Contestar(EventoDeCobro.Cortado)
                        // Revisión final C3: vencido por reloj aunque el vigía no haya corrido (hilo principal ocupado) no entra. El
                        // toque queda tomado, sin fila: la app pinta «No se pudo preparar el cobro.» y el vigía tardío ya no pinta.
                        if (entro && ahora() >= toque!!.vence) return Contestar(EventoDeCobro.Cortado)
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
                return admitirConElDueno(s, mio, antesDeEnviar).also { arranca = it is Arrancar }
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
        var leida = buscarPorLlave(s)
        intentos[s.id]?.let { return Adjuntar(it) }
        // Una lectura vieja nunca se usa: mientras se leía, este folio pudo correr y terminar con el motor de otro. Su fila final
        // se escribe antes de salir de [intentos] ([retirar]); visto que ya no está vivo, otra lectura trae lo último.
        if (leida.isSuccess && leida.getOrNull().let { it == null || it.estado in EN_VUELO }) {
            leida = buscarPorLlave(s)
            intentos[s.id]?.let { return Adjuntar(it) }
        }
        if (leida.isFailure) return Contestar(PorConfirmar(importeDe(s)))
        leida.getOrNull()?.let { return Contestar(contestarDesdeLaFila(it, s)) }
        if (synchronized(candadoDelDueno) { (dueno as? Dueno.Folio)?.s?.id == s.id }) return null
        return Contestar(EventoDeCobro.TerminalOcupada)
    }

    /** H con el dueño tomado: la fila de un folio que no está vivo se lee por llave y se decide bajo [candadoDelDueno]. */
    private suspend fun admitirConElDueno(s: Solicitud, mio: Dueno.Folio, antesDeEnviar: suspend () -> Boolean): Entrada {
        val conFondo = fondo.isActive // antes de leer: si `fondo` termina mientras lee, el `Registro` nace y lo cierra su veto
        val leida = buscarPorLlave(s)
        synchronized(candadoDelDueno) {
            intentos[s.id]?.let { return Adjuntar(it) }
            if (leida.isFailure) return Contestar(PorConfirmar(importeDe(s)))
            leida.getOrNull()?.let { return Contestar(contestarDesdeLaFila(it, s)) }
            // R2-2: sin `fondo` nada arranca ni se registra: `PorConfirmar` en el acto.
            if (!conFondo) return Contestar(PorConfirmar(importeDe(s)))
            // H2: un corte que llegó antes que su `Registro` lo deja nacer cortado: no pide la sesión ni la tarjeta.
            return Arrancar(Registro(s, antesDeEnviar).also { if (mio.cortado) it.pedirCortar(); intentos[s.id] = it }, mio)
        }
    }

    /** La búsqueda por llave de H, sin reloj (§4, paso 2): lo que truena es una falla, nunca un «sin fila». */
    private suspend fun buscarPorLlave(s: Solicitud): Result<IntentoEntity?> = try {
        antesDeBuscar(s.id)
        Result.success(enLibreta { libreta.buscar(s.id) }.also { despuesDeBuscar(s.id) })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** El contrato de una solicitud: el momento del toque y la Caja no cuentan (la fila los congela al anotar). */
    private fun mismaSolicitud(a: Solicitud, b: Solicitud): Boolean =
        if (a is SolicitudDeVenta && b is SolicitudDeVenta) a.copy(tocadoEn = 0, caja = null) == b.copy(tocadoEn = 0, caja = null) else a == b

    private fun arrancar(r: Registro, mio: Dueno.Folio): Flow<EventoDeCobro> {
        // ATOMIC: aunque `fondo` ya esté cancelado, el cuerpo arranca y su `finally` deja el final (r2 R2-2).
        @OptIn(DelicateCoroutinesApi::class)
        val trabajo = fondo.launch(start = CoroutineStart.ATOMIC) {
            try {
                r.trabajo = coroutineContext[Job] // antes de anotar: un corte de un folio anotado siempre lo encuentra
                correr(r)
            } finally {
                try {
                    withContext(NonCancellable) {
                        // La red de seguridad del chip: la tarjeta SIEMPRE recibe una respuesta. Va aquí porque [cerrarSinFinal] no
                        // hace nada si ya hubo final (sin respuesta, un parcial, un guardado que falló). La primera que se dejó manda.
                        runCatching { lector.dejar(r.id, RespuestaDelBanco.SinRespuesta) }
                        cerrarSinFinal(r)
                        // Punto seguro (a): la fila ya está cerrada, pero el folio sigue vivo hasta 2 s más. Con `NO_SE` sin reverso la app sigue
                        // diciendo «Autorizando» ese rato. Lo que no llegue a tiempo se queda en el lector para (b), en [correr].
                        runCatching {
                            if (lector.sesionDeChip(r.id)) lector.evidencia(r.id, ESPERA_DE_LA_EVIDENCIA)?.let { escribirEvidencia(it) }
                        }
                    }
                } finally {
                    retirar(r)
                    soltar(mio) // §4, paso 13: lo que sigue (el reporte, el aviso de +30) ya corre aparte en `fondo`
                }
            }
        }
        // R6-1: si se cancela `fondo` (o lo cancela un corte), la cajera sale en el acto, desde la memoria y sin esperar a Room
        // (ni a una transacción que tenga ocupado al motor); la fila se lee después, en el `finally`.
        @OptIn(InternalCoroutinesApi::class)
        trabajo.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { causa ->
            if (causa != null) r.soltarDesdeMemoria()
        }
        return observar(r)
    }

    /**
     * §2 y §4: un intento que terminó (después de su última escritura) sale de [intentos]; desde aquí su folio se contesta desde
     * la fila. Va antes de soltar el [dueno], así que otra llamada del mismo folio lo ve vivo o lee su fila ya final.
     */
    private fun retirar(r: Registro) {
        r.retirado = true
        intentos.remove(r.id, r)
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
        // Sólo la primera vuelta es dueña: las demás corren con ventas vivas y no tocan la evidencia de nadie.
        if (synchronized(candadoDelDueno) { dueno == Dueno.Recuperando }) escribirEvidenciasSinTomar()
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
     * La foto de los intentos VIVOS, para que `recuperar()` cierre la huérfana de uno que ya terminó (R1-5 c).
     * `ArrayList` copia con `toArray`, que aguanta un borrado a la mitad; `toList()` no (r2 R2-6).
     */
    internal fun idsVivos(): List<AttemptId> = ArrayList(intentos.values).filterNot { it.retirado }.map { it.id }

    /**
     * Un `Registro` nunca sale de [intentos] sin evento terminal (r2 R2-2). Si terminó sin final (`fondo` cancelado), quien
     * mira ya recibió lo de la memoria ([Registro.soltarDesdeMemoria], R6-1); aquí, después y en `NonCancellable`, si no salió
     * se escribe el veto (regla N: con fila o sin ella) y lo que diga la fila sale por el embudo (sólo un definitivo
     * reemplaza). Si el veto no entra porque la fila ya era de otro, el `Registro` es [Registro.ajeno] (v3.1). Un corte que
     * canceló el trabajo de un folio anotado ([cortar]) termina por aquí igual.
     * D4: una cancelación frenada por una hermana ilegible también deja su veto: el folio nuevo no salió ni saldrá.
     */
    private suspend fun cerrarSinFinal(r: Registro) {
        if (!r.soltarDesdeMemoria()) return
        val f = intentar {
            sinCobro(r) {
                if (!r.pasoElPunto() && !libreta.vetarPorCorte(nuevaFila(r.solicitud)) && !r.anotado) r.ajeno = true
                libreta.buscar(r.id)
            }
        } ?: return
        r.emitir(contestarDesdeLaFila(f, r.solicitud))
    }

    /**
     * El folio vivo de este proceso se contesta desde su `Registro`; con otro contrato, `CONTRATO_DISTINTO` sólo a quien
     * preguntó. Entrega su historia (pinta el paso actual); si justo terminó, SÓLO su final vigente.
     */
    private fun adjuntar(r: Registro, s: Solicitud): Flow<EventoDeCobro> = flow {
        if (!mismaSolicitud(r.solicitud, s)) return@flow emit(CONTRATO_DISTINTO)
        val final = r.actual?.takeIf { r.retirado } ?: return@flow emitAll(observar(r))
        emit(final)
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
     * Regla C y §4 («Cancelar»): el corte es explícito y durable. `CORTADO` sólo con el veto ya escrito en la libreta
     * ([ResultadoDelCorte]). Recibe la solicitud para poder escribir el veto aunque el folio no tenga `Registro`: un corte que
     * llega mientras el folio se admite lo arbitra `anotar` (insertar-si-no-existe), y el intento termina con `NoSalioAlBanco`.
     */
    public suspend fun cortar(s: Solicitud): ResultadoDelCorte {
        // H2, en este orden y bajo el candado del dueño: el veto en memoria (si el folio es el dueño y todavía no tiene `Registro`,
        // su alta nace cortada), cancelar su trabajo si ya anotó (lo que espere, la sesión o el lector, se suelta) y, FUERA del
        // candado, el veto durable. Si el envío ya ganó, el trabajo sigue siendo suyo.
        val r = synchronized(candadoDelDueno) {
            intentos[s.id] ?: null.also { (dueno as? Dueno.Folio)?.takeIf { it.s.id == s.id }?.cortado = true }
        }
        if (r != null) {
            if (r.retirado) return ResultadoDelCorte.SIN_INTENTO_VIVO // ya terminó
            if (!r.pedirCortar()) return ResultadoDelCorte.YA_SALIO
            // Sin anotar todavía, el propio trabajo ve el corte justo después de `anotar` (`correr`): cancelarlo a media escritura
            // le daría a la cajera un `PorConfirmar` en vez del «no salió».
            if (r.anotado) r.trabajo?.cancel()
        }
        val vetado = intentar { antesDeVetar(s.id); enLibreta { libreta.vetarPorCorte(nuevaFila(r?.solicitud ?: s)) } }
            ?: return ResultadoDelCorte.SIN_CONFIRMAR
        if (vetado) {
            // Task 16 (rutas A8, M1): un `Registro` que nació entre la lectura de arriba y el veto no vio el corte: se corta aquí, como
            // arriba (su `anotar` ya escribió la fila que el veto acaba de cerrar, así que nunca sale; esto sólo le ahorra la lectura).
            intentos[s.id]?.let { v -> if (v.pedirCortar() && v.anotado) v.trabajo?.cancel() }
            return ResultadoDelCorte.CORTADO
        }
        // v3.1: la fila ya estaba en otro estado; si mientras tanto un intento de este folio pasó su punto, ya salió.
        return if (intentos[s.id]?.pasoElPunto() == true) ResultadoDelCorte.YA_SALIO else ResultadoDelCorte.SIN_INTENTO_VIVO
    }

    /** Una venta: su importe, su origen y su plazo. Una cancelación: su original (el importe lo pone la original, no quien pide). */
    private fun mismoContrato(f: IntentoEntity, s: Solicitud) =
        f.venueId == s.venueId && f.ambito() == identidad.ambito() && when (s) {
            is SolicitudDeVenta -> f.operacion == Operacion.VENTA && f.importeCentavos == s.importeCentavos &&
                f.vinculado == (s.origen == Origen.VINCULADO_AL_POS) && f.meses == s.meses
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
            escribirEvidenciasSinTomar() // punto seguro (b): con el dueño y antes de que ESTE folio tenga fila
            val anotada = anotarLaFila(r) ?: return
            // Antes que la red y la sesión (hz:9fdee65f:D1): si no, sin internet ofrecería «Reintentar», que con el lector colgado nunca sirve.
            if (lector.colgado()) return noSalio(r, MotivoNoSalio.LECTOR_COLGADO).let {}
            if (!red.hayRed()) return noSalio(r, MotivoNoSalio.SIN_RED).let {}
            // §4: el folio ya tiene el dueño; un corte que llegó antes de anotar se ve aquí (ver [cortar]). Lo que sigue al final
            // durable fuera de la fila (el reporte a Avoqado, el aviso de +30) corre en `fondo`.
            if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO).let {}
            trabajoFinanciero(r, anotada.folioOriginal)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nunca escapa de fondo. R6-1: la cajera sale PRIMERO desde la memoria, sin esperar a Room. Después, lo de antes de
            // salir se cierra como NO_SALIO; lo de después, como una huérfana (NO_SE, el reverso abierto NO_CONCLUYENTE y
            // PUDO_ENTRAR si una vuelta pudo salir), en una transacción (r1 R1-5 a), y lo de la fila sale tarde. Si eso
            // también falla, la fila queda para `recuperar()`.
            r.soltarDesdeMemoria()
            val f = intentar {
                sinCobro(r) {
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
     * Con el dueño: de la sesión al final del intento. Task 6 (§4, paso 8): desde el punto sin retorno la VENTA corre en
     * `NonCancellable` hasta su final (la respuesta, el compromiso, cada vuelta y `alPlazo`): una cancelación de [fondo] ya no
     * deja una venta salida a medias. La cajera no espera: `onCancelling` le publica `PorConfirmar` desde la memoria ([arrancar]).
     * La cancelación (T9) se queda como estaba.
     */
    private suspend fun trabajoFinanciero(r: Registro, folioOriginal: Long?) {
        val salida = antesDeSalir(r, folioOriginal) ?: return
        if (!r.antesDeEnviar()) { noSalio(r, MotivoNoSalio.INTERRUMPIDO); return }
        antesDelPuntoSinRetorno()
        if (r.solicitud is SolicitudDeVenta) withContext(NonCancellable) { sinRetorno(r, salida) } else sinRetorno(r, salida)
    }

    /** Pasos 8 en adelante: el CAS `paso` y, sin nada entre los dos, la escritura de `ENVIADO` (+ `PENDIENTE` en la venta). */
    private suspend fun sinRetorno(r: Registro, salida: Salida) {
        // Revisión final C3: el plazo ([limiteDeEnvio]) otra vez, pegado al CAS y con el lector ya suelto (lo que corra entre el paso 7 y
        // aquí no lo estira). Antes del CAS, así que nada sale.
        if (ahora() >= limiteDeEnvio(r)) { noSalio(r, MotivoNoSalio.PLAZO); return }
        // R4-2: el punto de no retorno vive en memoria (un CAS). Un corte que ganó antes gana siempre, con su veto durable.
        if (!r.pasarElPuntoSinRetorno()) {
            sinCobro(r) { libreta.vetarPorCorte(nuevaFila(r.solicitud)) }
            return emitirFila(r, porSinCobro = true)
        }
        val t0 = ahora()
        bitacora("CAS_PASO")
        if (r.solicitud is SolicitudDeVenta) {
            if (!enLibreta { libreta.marcarEnviado(r.id, t0, salida.datos) }) return emitirFila(r, porSinCobro = true) // no salió: corte, fila en otro estado o lectura repetida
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

    /**
     * Hasta cuándo (reloj `ahora`) puede salir al banco una venta: 60 s desde el toque de «Cobrar», o, por chip, `margenDelChip` desde
     * su `Leida` (el NIP se toma su tiempo, y la tarjeta está adentro esperando). Una cancelación no tiene plazo.
     */
    private fun limiteDeEnvio(r: Registro): Long =
        r.leidaDeChipEn?.plus(relojes.margenDelChip) ?: (r.solicitud as? SolicitudDeVenta)?.let { it.tocadoEn + relojes.plazoToque } ?: Long.MAX_VALUE

    /** La fila de este folio y su folio original (sólo la cancelación). */
    private class Anotada(val folioOriginal: Long?)

    /**
     * Regla N: la fila va PRIMERO, antes de la sesión; todo «no salió» de este folio, también sin red, sale de ella. Si la fila ya
     * existía (v3.1), este `Registro` no es su dueño: contesta desde la fila, con el contrato de la fila.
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
                // ni salió; este folio termina con su «no salió».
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
     * Pasos 2 a 7 (r4 R4-03), de la venta y de la cancelación, con el dueño. `null` = terminó sin salir, con su terminal
     * ya emitido. La cancelación agrega el preflight de Blumon después de la admisión y antes de gastar contador (T9, paso 4).
     */
    private suspend fun antesDeSalir(r: Registro, folioOriginal: Long?): Salida? {
        val s = r.solicitud
        val operacion = if (s is SolicitudDeCancelacion) Operacion.CANCELACION else Operacion.VENTA
        val meses = (s as? SolicitudDeVenta)?.meses
        if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO)
        val sesion = sesionLista(ahora() + relojes.esperaSesion) ?: return noSalio(r, MotivoNoSalio.SIN_LLAVES) // DP5: NO_SE_ABRIO
        // T7/H7: la reserva FÍSICA del lector, ya con la sesión; un corte cancela su espera ([cortar]) y no queda tomada (aunque la
        // confirmación haya llegado justo al cancelar: `soltar` es idempotente).
        val reservado = try {
            lector.reservar(r.id, operacion, r.importeCentavos, chip = chip, soloChip = meses != null)
        } catch (e: CancellationException) {
            lector.soltar(r.id)
            throw e
        }
        if (!reservado || r.cortado()) {
            val cierre = if (reservado) lector.soltar(r.id) else CierreDelLector.NO_SE_ABRIO
            val motivo = when {
                r.cortado() -> MotivoNoSalio.INTERRUMPIDO
                lector.colgado() -> MotivoNoSalio.LECTOR_COLGADO
                else -> MotivoNoSalio.TERMINAL_OCUPADA
            }
            return noSalio(r, motivo, cierre = cierre)
        }
        try {
            // T9, paso 4 (r1 A): ¿Blumon deja cancelar esa venta? ANTES de pedir la tarjeta (no usa nada de ella) y de gastar
            // contador. Un «sí» no autoriza: lo decide el CAS de envío. Sin respuesta (r1 B) es «sin conexión», no un «no».
            if (folioOriginal != null) {
                val pre = conBuzon(relojes.esperaRespuesta) { espera, alLeer -> blumon.validarCancelacion(sesion, folioOriginal, espera, alLeer) }
                when (Clasificador.preflightDeCancelacion(pre, identidad.ambiente)) {
                    true -> if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO)
                    false -> return noSalio(r, MotivoNoSalio.CANCELACION_NO_PERMITIDA, codigo = Clasificador.codigoDelNo(pre))
                    // Ronda 2 · Q: no salió ⇒ INTERRUMPIDO (como la venta y la cancelación); sin respuesta o transporte dudoso ⇒ SIN_RED.
                    null -> return noSalio(r, if (pre == Respuesta.NoEnviada) MotivoNoSalio.INTERRUMPIDO else MotivoNoSalio.SIN_RED)
                }
            }
            r.emitir(EventoDeCobro.PideTarjeta)
            // Bloque 2 (P3): la espera la cuida el lector, no un reloj de aquí: con chip, el NIP puede pasar de los 30 s, y los de la antena
            // los hace cumplir él (`Vencida`).
            val leida = try {
                lector.leer(operacion, r.importeCentavos, relojes.esperaLectura)
            } catch (e: Exception) {
                // DP5: `leer` lanzó o la cortaron ([cortar] cancela el trabajo): el cierre de este folio lo dice `soltar`; si ni eso
                // se guarda, manda la falla de `leer` (o el corte). Primero `detener`: después de él ya no puede ganar el chip, así que lo
                // que conteste `sesionDeChip` es definitivo.
                withContext(NonCancellable) {
                    intentar {
                        lector.detener(r.id)
                        if (!lector.sesionDeChip(r.id)) sinCobro(r) { libreta.guardarCierreDelLector(r.id, lector.soltar(r.id)) }
                    }
                }
                throw e
            }
            if (leida is ResultadoDeLectura.Leida && leida.lectura.entrada == EntradaDeLaTarjeta.CHIP) r.leidaDeChipEn = ahora()
            // DP5 (invariante 11): el cierre de ESTE folio, el de su `leer`. Por chip no: la ranura sigue abierta ([noSalio]).
            // Task 16 (rutas A8, M3): un corte que llega justo al regresar `leer` no tira el cierre que ya se tiene.
            if (!lector.sesionDeChip(r.id)) withContext(NonCancellable) { enLibreta { libreta.guardarCierreDelLector(r.id, leida.cierre) } }
            val lectura = when (leida) {
                is ResultadoDeLectura.Leida -> leida.lectura
                is ResultadoDeLectura.Cortada -> return noSalio(r, motivoDe(leida.causa))
                is ResultadoDeLectura.Cancelada -> return noSalio(r, MotivoNoSalio.CANCELADA_EN_LECTOR)
                is ResultadoDeLectura.Vencida -> return noSalio(r, MotivoNoSalio.LECTURA_VENCIDA)
                is ResultadoDeLectura.Colgada -> return noSalio(r, MotivoNoSalio.LECTOR_COLGADO)
            }
            if (r.cortado()) return noSalio(r, MotivoNoSalio.INTERRUMPIDO)
            // Bloque 3: a meses, sólo por chip. Aquí, aunque el lector entregue un toque, y antes de gastar contador.
            if (meses != null && lectura.entrada != EntradaDeLaTarjeta.CHIP) return noSalio(r, MotivoNoSalio.NO_ADMITIDA)
            val combinacion = when (val a = TablaDeAdmision.evaluar(lectura, operacion, r.importeCentavos, perfiles)) {
                is Admision.Admitida -> a.combinacion
                is Admision.NoAdmitida -> return when {
                    lectura.entrada != EntradaDeLaTarjeta.CHIP -> noSalio(r, MotivoNoSalio.NO_ADMITIDA, a.motivo)
                    // El NIP que falló y aun así llegó como `Leida`: el mismo motivo que si el lector la hubiera cortado.
                    a.motivo == MotivoNoAdmitida.NIP_NO_TECLEADO -> noSalio(r, MotivoNoSalio.NIP_NO_TECLEADO)
                    a.motivo == MotivoNoAdmitida.NIP_FALLIDO -> noSalio(r, MotivoNoSalio.NIP_INCORRECTO)
                    else -> noSalio(r, MotivoNoSalio.CHIP_NO_ADMITIDO, a.motivo)
                }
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
                else armado.venta(s.id, r.importeCentavos, lectura, material, meses)
            } finally {
                material?.ipek?.fill(0)
                material?.ksnBase?.fill(0)
            }
            val pan = lectura.pan()
            val datos = DatosDelEnvio(
                ksnBase = material?.let { sesion.ksnBaseCanonica }, contadorUsado = contador,
                marca = combinacion.marca, medio = combinacion.medio, bin = lectura.bin(), ultimos4 = lectura.ultimos4(),
                paisEmisor = lectura.paisEmisor(), huellaTarjeta = pan?.let(huella::de),
                huellaLectura = lectura.huellaDeLectura()?.let(huella::de), entrada = lectura.entrada,
            )
            // Paso 7 (§4, #4), todavía cortable: si el token vale menos de `ahora() + 60 s`, se renueva con las reglas del paso 2
            // (sólo el token, las mismas llaves; el nuevo vale ≥ 120 s y no está en `tokensMalos`). Después del CAS ya no se renueva.
            if (!tokenSirve(MARGEN_ANTES_DEL_CAS)) {
                renovarElToken(this.sesion?.token, esperaDelToken(relojes.esperaRespuesta))
                if (!tokenSirve(MARGEN_DEL_TOKEN)) return noSalio(r, MotivoNoSalio.SIN_LLAVES)
            }
            val vigente = this.sesion?.takeIf { it.material === sesion.material } ?: return noSalio(r, MotivoNoSalio.SIN_LLAVES)
            // Luego, el plazo de la venta ([limiteDeEnvio]): vencido, ya no sale.
            if (ahora() >= limiteDeEnvio(r)) return noSalio(r, MotivoNoSalio.PLAZO)
            return Salida(vigente, cuerpo, Clasificador.Esperado(s.id, r.importeCentavos, pan, identidad.ambiente), datos, folioOriginal)
        } finally {
            lector.soltar(r.id) // paso 10: idempotente; sólo suelta una reserva que no llegó a leer
        }
    }

    /**
     * DP5, en la misma escritura: si la lectura ya guardó su cierre, ése manda; si este folio sale antes de leer, [cierre]
     * (nunca abrió la antena, o lo que dijo `soltar` de su reserva). Si ganó el chip, el cierre queda `null`: la ranura sigue abierta
     * hasta que la tarjeta reciba su respuesta, y lo escribe su evidencia ([escribirEvidencia]).
     */
    private suspend fun noSalio(
        r: Registro, motivo: MotivoNoSalio, admision: MotivoNoAdmitida? = null, cierre: CierreDelLector = CierreDelLector.NO_SE_ABRIO,
        codigo: String? = null,
    ): Salida? {
        val delLector = cierre.takeUnless { lector.sesionDeChip(r.id) }
        val f = sinCobro(r) {
            libreta.transicionar(r.id, EstadoDelIntento.ANOTADO) {
                it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = motivo, lectorCierre = it.lectorCierre ?: delLector, codigo = codigo ?: it.codigo)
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
        val anotada = enLibreta { libreta.anotarCancelacion(nuevaFila(s), identidad.ambito(), s.operacionEnAvoqado) }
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

    /** Por qué el lector cortó la lectura; sin causa, el motivo de siempre. */
    private fun motivoDe(causa: CausaDelChip?): MotivoNoSalio = when (causa) {
        null -> MotivoNoSalio.LECTURA_CORTADA
        CausaDelChip.SIN_CONTACTO_NEGADO -> MotivoNoSalio.NO_ADMITIDA
        CausaDelChip.NIP_NO_TECLEADO -> MotivoNoSalio.NIP_NO_TECLEADO
        CausaDelChip.NIP_INCORRECTO -> MotivoNoSalio.NIP_INCORRECTO
        CausaDelChip.TARJETA_RETIRADA -> MotivoNoSalio.TARJETA_RETIRADA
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
            meses = (s as? SolicitudDeVenta)?.meses,
        ).let { f ->
            // DP3: la Caja del folio, congelada en su fila (la hora de pared la pone la libreta al anotar).
            val caja = (if (s is SolicitudDeCancelacion) s.caja else (s as SolicitudDeVenta).caja) ?: return@let f
            f.copy(
                shiftMembership = caja.shiftMembership, localShiftSessionId = caja.localShiftSessionId,
                cashDrawerSessionId = caja.cashDrawerSessionId, serverShiftId = caja.serverShiftId, contextoJson = caja.contextoJson,
            )
        }
    }

    // ───────────── La sesión (Global Constraints, r4 R4-05): sólo con el dueño ─────────────

    /** 9e r1 (Codex #4): el token vence en menos de [MARGEN_DEL_TOKEN]. */
    private fun porVencer(): Boolean = venceEn?.let { ahora() >= it - MARGEN_DEL_TOKEN } == true

    /** Pasos 2 y 7: el token instalado no contestó 401/403 y vale al menos hasta `ahora() + margen` (sin `expires_in`: 23 h). */
    private fun tokenSirve(margen: Long): Boolean =
        sesion?.let { !tokenRechazado(it.token) && ahora() + margen < (venceEn ?: Long.MAX_VALUE) } == true

    /**
     * Paso 2: la usable, o una nueva. Con el dueño ningún reverso convive con quien lo tiene, así que las LLAVES se renuevan aquí
     * si se pidieron ([pedirLlavesNuevas]) sin más revisión. Un token vencido, rechazado (401/403) o por vencer sólo renueva el
     * token; si ni eso se puede, `null` ⇒ `SIN_LLAVES` (iría con un token que ya no sirve). Sin `withTimeout` alrededor de la
     * sesión (R3-4): el plazo es el del transporte.
     */
    private suspend fun sesionLista(limite: Long): SesionBlumon? {
        if (cerrado) return null
        if (sesion == null || renovarLlaves) {
            val espera = minOf(relojes.esperaSesion, limite - ahora()).takeIf { it > 0 } ?: return null
            if (!iniciarSesion(espera)) return null
        }
        if (!tokenSirve(MARGEN_DEL_TOKEN)) renovarElToken(sesion?.token, esperaDelToken(limite - ahora()))
        // Paso 2: el token (renovado o no) se acepta sólo si no está en `tokensMalos` y vale ≥ 120 s; si no, `SIN_LLAVES`.
        return sesion?.takeIf { tokenSirve(MARGEN_DEL_TOKEN) }
    }

    /** Con el dueño: pide e instala una sesión nueva (llaves nuevas). `false` = no se pudo o [fondo] ya terminó (R2-5). */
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
     * vuelta del proceso sin esperarlo. §4: toma el dueño sólo si de verdad hay que ir a la red y lo conserva hasta terminar; si
     * está ocupado, no hace nada (es sólo una optimización: la venta pide lo que le falte). Corre dentro de [fondo] (R2-5), con el mismo plazo que la
     * sesión de una venta (`esperaSesion`).
     */
    public suspend fun calentar() {
        fondo.launch {
            // §4: sólo toma el dueño si de verdad hay que ir a la red; con el dueño ocupado, nada.
            if (cerrado || (sesion != null && !porVencer()) || !tomar(Dueno.Calentando, Ocupacion.PREPARANDO_TERMINAL)) return@launch
            try {
                calentarSesion()
            } finally {
                soltar(Dueno.Calentando)
            }
        }.join()
    }

    private suspend fun calentarSesion() {
        if (cerrado) return
        val actual = sesion
        if (actual != null && !porVencer()) return
        if (actual != null) {
            renovarElToken(actual.token, esperaDelToken(relojes.esperaSesion)) // sólo el token: las mismas llaves
            return
        }
        iniciarSesion(relojes.esperaSesion)
    }

    /** Una renovación del token nunca dura más que una espera de sesión ni más que una vuelta del reverso. */
    internal fun esperaDelToken(presupuesto: Long) = minOf(relojes.esperaSesion, relojes.esperaReverso, presupuesto)

    /** T5: un 401/403 a una petición que salió con [token]. Lo llama quien tiene el dueño. */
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
     * Pasos 2 y 7, y [calentar]: sólo con el dueño, antes del punto sin retorno. Cambia el token de la sesión sin tocar sus
     * llaves (los mismos arreglos de IPEK y base). Si el instalado ya no es [viejo], sirve y no vence pronto, se usa sin pedir
     * otro. `null` si no se pudo: el plazo [espera] lo lleva el transporte (sin reloj de afuera, como la sesión, R3-4).
     */
    @JvmSynthetic internal suspend fun renovarElToken(viejo: String?, espera: Long): String? {
        val actual = sesion
        if (actual != null && actual.token != viejo && !tokenRechazado(actual.token) && !porVencer()) return actual.token
        val pedida = ahora()
        bitacora("SESION")
        val nuevo = intentar { blumon.renovarToken(espera.milliseconds) } ?: return null
        if (actual != null) {
            sesion = actual.conToken(nuevo) // el MISMO material: ni se copia ni se cierra (v4-8)
            venceEn = pedida + (nuevo.vigenciaMs ?: VIGENCIA_SIN_EXPIRES_IN)
        }
        return nuevo.valor
    }

    // ───────────── A y G. Después de salir ─────────────

    /**
     * Pasos 9 a 12, en orden y sin hijos: el POST de la venta con sus plazos absolutos dentro de la llamada (el transporte corta
     * a `t0 + esperaRespuesta`; no hay reloj de afuera ni lectura tardía), lo leído se guarda con [guardarLeido] y, sin respuesta,
     * el reverso. El aviso de +30 (la cajera) va en [fondo]: sólo lee.
     */
    private suspend fun despuesDeSalir(r: Registro, salida: Salida, t0: Long) {
        r.emitir(EventoDeCobro.Autorizando)
        val cajera = fondo.launch { delay(t0 + relojes.peorCasoCajera - ahora()); soltarALaCajera(r) }
        try {
            val respuesta = intentar {
                blumon.cobrar(
                    salida.sesion, salida.cuerpo, relojes.esperaRespuesta.milliseconds,
                    LimitesDelEnvio(t0 + relojes.primerByteVenta, t0 + relojes.envioVenta, t0 + relojes.esperaRespuesta),
                )
            } ?: Respuesta.SinRespuesta("EXCEPCION", false)
            if (Clasificador.pideLlavesNuevas(respuesta)) pedirLlavesNuevas() // T8 arreglos 1 (D)
            if (respuesta is Respuesta.Http && respuesta.codigo in TOKEN_VENCIDO) tokenVencido(salida.sesion.token)
            // Task 9 (§4, paso 10): lo leído ya está en `d`; si su guardado falla, sólo se repite el guardado ([guardarLeido]).
            when (val d = Clasificador.venta(respuesta, salida.esperado, catalogo)) {
                is DesenlaceDeVenta.Aprobada -> {
                    val quedo = guardarLeido(t0) {
                        libreta.guardarAprobacion(r.id, d.operationNumber, d.autorizacion, Clasificador.tipoDeTarjeta(respuesta))
                    }
                    if (quedo.quedoEn(EstadoDelIntento.APROBADO)) contestarleAlChip(r) { RespuestaParaElChip.aprobada(respuesta, d.autorizacion) }
                    emitirFila(r)
                }
                is DesenlaceDeVenta.Rechazada -> {
                    val quedo = guardarLeido(t0) { libreta.guardarRechazo(r.id, d.codigo, d.leyenda) }
                    if (quedo.quedoEn(EstadoDelIntento.RECHAZADO)) contestarleAlChip(r) { RespuestaParaElChip.rechazada(d.codigo) }
                    emitirFila(r)
                }
                DesenlaceDeVenta.NoEnviada -> {
                    // Cero bytes: el pendiente se cierra sin reverso.
                    guardarLeido(t0, r) {
                        libreta.transicionar(r.id, EstadoDelIntento.ENVIADO) {
                            it.copy(
                                estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO, reverso = EstadoDelReverso.NINGUNO,
                            )
                        }
                    }
                    emitirFila(r, porSinCobro = true)
                }
                DesenlaceDeVenta.NoSe -> {
                    // A: sin respuesta (o una que no sirve) a los 15 s. El reverso nunca espera a la tarjeta (R1): el chip recibe su
                    // `SinRespuesta` con lo que pase primero, los 30 s ([soltarALaCajera]) o el final de la corrida ([arrancar]).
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
            // Al final: lo que enseña el laboratorio nunca retrasa el guardado, la tarjeta ni el reverso, y si lanza no cambia nada.
            if (r.leidaDeChipEn != null) formaDelSobre?.let { avisar ->
                runCatching { RespuestaParaElChip.forma(respuesta)?.let { avisar(r.id, it) } }
            }
        } finally {
            cajera.cancel()
        }
    }

    /**
     * Bloque 2: lo que contestó el banco, para la segunda generación del chip. Sólo DESPUÉS de guardarlo: la tarjeta nunca sabe algo que la
     * fila no diga. Lo que pase con la tarjeta no cambia el intento (R6). Sin chip no se llama.
     */
    private fun contestarleAlChip(r: Registro, respuesta: () -> RespuestaDelBanco) {
        if (r.leidaDeChipEn != null) runCatching { lector.dejar(r.id, respuesta()) }
    }

    /** La fila dice [estado]: lo acaba de escribir este guardado, o ya estaba así. Si no, al chip le contesta el `finally` de [arrancar]. */
    private fun Arbitraje.quedoEn(estado: EstadoDelIntento): Boolean =
        this == Arbitraje.Vigente || (this as? Arbitraje.YaResuelta)?.fila?.estado == estado

    /**
     * Bloque 2: lo que dejó el chip, a la fila de SU folio y sin cambiarle el estado (R6). El lector la olvida sólo después del commit: si el
     * guardado falla, la conserva para el siguiente punto seguro, y repetirlo no pisa nada. Nunca lanza.
     */
    private suspend fun escribirEvidencia(e: EvidenciaCapturada) = withContext(NonCancellable) {
        intentar {
            enLibreta { libreta.guardarCierreDelChip(e.folio, e.evidencia, e.cierre) }
            lector.evidenciaGuardada(e.folio)
        }
    }

    /** Las que llegaron después de los 2 s de su corrida, o que no se pudieron guardar. Sólo con el dueño y sin una venta a medias. */
    private suspend fun escribirEvidenciasSinTomar() {
        intentar { for (e in lector.evidenciasSinTomar()) escribirEvidencia(e) }
    }

    /**
     * T9: la cancelación ya salió. Un solo reloj (`peorCasoCajera`) y nada se tira ([conBuzon]); a los `peorCasoCajera` termina
     * la transmisión en vivo, con `PorConfirmar` desde la memoria si el motor todavía no decidió un final ([soltarALaCajera],
     * que sin reverso no toca la fila); la pantalla la decide quien usa el motor. El desenlace va a la fila por CAS desde
     * `ENVIADO`. Nunca se reversa: `NoSe` ⇒ `NO_SE` + `PorConfirmar`, y la libreta deja su aviso al SERVIDOR (`conAvisoDeLaDuda`).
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
     * Si la venta leyó un chip, antes le contesta `SinRespuesta`: con el final en la pantalla, la tarjeta ya puede salir. Si la corrida
     * acaba primero, le contesta ella ([arrancar]); la primera respuesta manda, así que un aprobado que se guarde después no la cambia.
     */
    private fun soltarALaCajera(r: Registro) {
        if (r.terminado) return
        if (r.leidaDeChipEn != null) runCatching { lector.dejar(r.id, RespuestaDelBanco.SinRespuesta) }
        r.emitir(PorConfirmar(r.importeCentavos))
    }

    // ───────────── Ayudas ─────────────

    /** ENVIADO ⇒ NO_SE por CAS (un `PENDIENTE` queda `NINGUNO`: ningún reverso salió); si la fila ya cambió, se queda como esté. */
    internal fun ponerNoSe(id: AttemptId) {
        libreta.transicionar(id, EstadoDelIntento.ENVIADO) {
            it.copy(estado = EstadoDelIntento.NO_SE, reverso = if (it.reverso == EstadoDelReverso.PENDIENTE) EstadoDelReverso.NINGUNO else it.reverso)
        }
    }

    internal suspend fun emitirFila(r: Registro, porSinCobro: Boolean = false) {
        val f = if (porSinCobro) sinCobro(r) { libreta.buscar(r.id) } else enLibreta { libreta.buscar(r.id) }
        r.emitir(f?.let(::desdeLaFila) ?: PorConfirmar(r.importeCentavos))
    }

    internal fun publicarTardia(id: AttemptId, e: EventoDeCobro) {
        tardias.tryEmit(id to e)
    }

    internal suspend fun <T> enLibreta(porSinCobro: Boolean = false, bloque: () -> T): T {
        antesDeRoom(porSinCobro)
        return withContext(io) { bloque() }
    }

    /**
     * Bloque 2: la puerta de toda venta que termina sin una respuesta del banco para la tarjeta (no salió, salió con cero bytes o quedó
     * huérfana): le contesta `SinRespuesta` ANTES de tocar Room, que puede tardar; si nadie le contesta, la ranura se queda tomada hasta
     * 120 s. Repetirla no hace nada, y sin chip tampoco.
     */
    internal suspend fun <T> sinCobro(r: Registro, bloque: () -> T): T {
        runCatching { lector.dejar(r.id, RespuestaDelBanco.SinRespuesta) }
        return enLibreta(porSinCobro = true, bloque)
    }

    /** Lo que falla se vuelve `null`; la cancelación siempre sigue su camino. */
    internal suspend fun <T> intentar(bloque: suspend () -> T): T? = try {
        bloque()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    internal companion object {
        /** Los estados de una fila que todavía puede cambiar su dueño vivo. */
        private val EN_VUELO = setOf(EstadoDelIntento.ANOTADO, EstadoDelIntento.ENVIADO)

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
        /** Cuánto espera una corrida la evidencia de su chip, con el resultado ya publicado, antes de soltar el turno. */
        private const val ESPERA_DE_LA_EVIDENCIA = 2_000L

        /** H: la fila manda. ENVIADO y NO_SE ⇒ PorConfirmar; ANOTADO ⇒ NO_SALIO(INTERRUMPIDO). */
        fun desdeLaFila(f: IntentoEntity): EventoDeCobro = when (f.estado) {
            EstadoDelIntento.APROBADO -> EventoDeCobro.Aprobado(
                f.operationNumber, f.autorizacion, f.paymentId, f.marca, f.medio, f.bin, f.ultimos4, f.paisEmisor, f.entrada, f.tipoDeTarjeta,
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
