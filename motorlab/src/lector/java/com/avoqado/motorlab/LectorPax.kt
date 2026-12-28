package com.avoqado.motorlab

import com.avoqado.cobropropio.admision.VeredictoDelNip
import com.avoqado.cobropropio.admision.marcaPorAid
import com.avoqado.cobropropio.admision.metodoDelNip
import com.avoqado.cobropropio.admision.veredictoDelNip
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.EvidenciaCapturada
import com.avoqado.cobropropio.dominio.EvidenciaDelChip
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.RegresoDelChip
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.ResultadoKernel
import com.avoqado.cobropropio.dominio.entrega
import com.pax.jemv.clcommon.KernType
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.CandidateAID
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/**
 * Lo que el adaptador le pide a la PAX (bloque 4-L · L-c). La de verdad es [PaxDeLaTerminal]; las pruebas JVM usan una de
 * mentira, porque `AppManager`, `ClssProcess` y `DeviceManager` cargan librerías nativas. Todo corre en el hilo del lector,
 * salvo [pararSondeo] y [cancelarNip].
 *
 * El contacto (chip con NIP, bloque 2) trae cuerpo por omisión y ninguno arma el chip: [prepararContacto] falla, y lo que sólo
 * corre con el chip armado truena con «sin chip». [PaxDeLaTerminal] los sobreescribe todos.
 */
internal interface Pax {
    /** `AppManager.init` (la primera vez), `EmvTransParam` de [operacion] con este importe y `ClssProcess.preTransProcess`. 0 = bien. */
    fun preparar(importeCentavos: Long, operacion: Operacion = Operacion.VENTA): Int

    /** `polling(PICC, esperaMs)`: bloquea hasta que llega una tarjeta, vence o alguien llama [pararSondeo]. */
    fun sondear(esperaMs: Long): Sondeo

    /** `stopPolling`: despierta a [sondear] desde otro hilo; también es el primer paso del cierre. */
    fun pararSondeo()

    /** `setIDevice(DeviceImplNeptune)`, el oyente sin contacto y `startTransProcess`. */
    fun leerConElKernel(): Kernel

    /** `getTlv` del kernel: sus bytes, o null si no lo devolvió. */
    fun tag(tag: Int): ByteArray?

    /** El último paso del cierre: el lector sin contacto interno. */
    fun cerrarPicc()

    /** `AppManager.init`, la primera vez. */
    fun iniciar() {}

    /** `icc.detect(0)`. Si lanza, NO es «vacía»: quien llama lo trata como sin acreditar. */
    fun ranuraOcupada(): Boolean = false

    /** `EmvProcess.preTransProcess` de VENTA con este importe y la lista de AID de contacto. 0 = bien. */
    fun prepararContacto(importeCentavos: Long): Int = -1

    /** `icc.close(0)`. */
    fun cerrarIcc() {}

    /** `getPed(EPedType.INTERNAL).cancelInput()`: despierta al teclado del NIP desde otro hilo. */
    fun cancelarNip() {}

    /** `polling(ICC_PICC, esperaMs)`: un solo sondeo de la ranura y la antena. */
    fun sondearAmbos(esperaMs: Long): Gano = error("sin chip")

    /** `polling(ICC, esperaMs)`: un solo sondeo, sólo de la ranura; la antena ni se prende. */
    fun sondearRanura(esperaMs: Long): Gano = error("sin chip")

    /** `setIDevice`, el oyente y `startTransProcess(false)`: hasta la primera generación (pedir en línea). */
    fun leerChip(oyente: IEmvTransProcessListener): Kernel = error("sin chip")

    /** `EmvProcess.getTlv`: sus bytes, o null si no lo devolvió. */
    fun tagDelChip(tag: Int): ByteArray? = error("sin chip")

    /** Carga 8A, 89 y 91 (éste según [ReglaDel91]) en el kernel. NO llama `EMVCompleteTrans`. */
    fun cargarRespuesta(rsp: IssuerRspData): Cargas = error("sin chip")

    /**
     * `EMVCompleteTrans` con la MISMA [rsp] que se cargó. [antesDeLlamar] corre JUSTO antes: si da false, no se llama y regresa
     * null. El [Completado] va sin lo de las cargas (`entrego91` null, sin fallidas): eso lo dijo [cargarRespuesta].
     */
    fun segundaGeneracion(rsp: IssuerRspData, antesDeLlamar: () -> Boolean): Completado? = error("sin chip")
}

internal enum class Sondeo { TARJETA, VENCIO, PARADO, OTRO }

/** Lo que dijo el kernel, sin traducir. [tipo] es `KernType.kernType` (null si no eligió kernel). */
internal class Kernel(val tipo: Int?, val codigo: Int, val resultado: TransResultEnum?, val cvm: CvmResultEnum?)

/**
 * Por qué terminó una lectura. `DETENIDA` = `detener` de ese folio o el motor dejó de esperar; `KERNEL` = el kernel regresó un
 * código ≠ 0, o el chip no llegó a pedir al banco; `SONDEO` = el sondeo terminó sin tarjeta y sin que este folio lo parara;
 * `CIERRE_PENDIENTE` = el cierre que falló en el intento anterior volvió a fallar, y este intento no preparó ni sondeó.
 */
internal enum class Causa { LEIDA, SIN_BANDA, KERNEL, VENCIDA, DETENIDA, SIN_RED, SIN_FOLIO, PREPARACION, SONDEO, CIERRE_PENDIENTE, ERROR }

/**
 * Cómo quedó el lector tras un intento (tres desenlaces, no dos): `NO_SE_ABRIO` = este intento no abrió el lector;
 * `ACREDITADO` = se cerró y cada paso salió bien («lector cerrado»); `SIN_ACREDITAR` = algún paso falló, y el siguiente
 * intento lo reintenta antes de preparar. DP5 (Task 13): es el `CierreDelLector` del motor; el nombre corto queda para el
 * informe.
 */
internal typealias Cierre = CierreDelLector

/**
 * Lo único que el laboratorio puede enseñar de una lectura: nunca la banda, el PAN, el criptograma ni el valor de un tag. La excepción es
 * el importe (`9F02`), que lo puso la terminal.
 */
internal data class Informe(
    val folio: AttemptId?,
    val causa: Causa,
    /** El de la preparación que falló o el del kernel. */
    val codigo: Int?,
    val marca: Marca?,
    /** Por dónde entró la tarjeta: null si el kernel no leyó una. */
    val entrada: Entrada?,
    val resultado: ResultadoKernel?,
    val cvm: Cvm?,
    /** El 9F02 que puso el kernel, en centavos: así se ve que es el importe real. */
    val importeDelKernel: Long?,
    /** Qué tags devolvió el kernel: sólo los números. */
    val tagsPresentes: Set<Int>,
    val cierre: Cierre,
    /** Los pasos del cierre que fallaron (vacío salvo con `SIN_ACREDITAR`). */
    val fallasDelCierre: List<String>,
    /** Sólo la clase de un error de la PAX: su mensaje puede traer datos de la tarjeta. La del arranque ([LectorPax]) lo dice. */
    val error: String?,
    /** Null si la reserva no pidió chip. */
    val tiempos: TiemposDelChip? = null,
    /** La de [EvidenciaDelChip.aTexto]: null si ningún chip llegó a pedir el banco. */
    val evidencia: String? = null,
)

/** Cuánto tardó cada paso de una reserva con chip, también si la venta entró por la antena. Sólo milisegundos y cuentas; null = no se hizo. */
internal data class TiemposDelChip(
    /** `reservar` entero, con la espera de que el lector quedara libre. */
    val reservaMs: Long,
    val consultaInicialMs: Long? = null,
    val preparacionMs: Long? = null,
    /** Las de la ranura desde `LEIDA`, con la pegada a la segunda generación. */
    val consultas: Int = 0,
    /** Lo más que pasó entre dos regresos seguidos de esas consultas (el primero cuenta desde que regresó `leerChip`). */
    val huecoMaximoMs: Long? = null,
    val cargasMs: Long? = null,
    /** Del penúltimo regreso con tarjeta al de la consulta pegada, que es cuando empieza `EMVCompleteTrans`: abarca las cargas. */
    val hastaLaSegundaMs: Long? = null,
    /** El paso que se hace una vez por proceso; null = esta reserva no lo hizo. */
    val arranqueMs: Long? = null,
)

/** Los plazos del lector con chip (bloque 2), en milisegundos. */
internal data class RelojesDelLector(
    /** Lo que se le da de más a un sondeo, después de su espera, antes de darlo por colgado. */
    val vigiaDelSondeoExtraMs: Long = 5_000,
    /** Lo más que puede tardar cualquier otra llamada a la PAX, o la consulta de la red. */
    val tramoDelKernelMs: Long = 20_000,
    /**
     * Lo más que un teclado de NIP puede detener a la PAX: a `leerChip`, desde su ÚLTIMO aviso; y al arranque, que puede encontrarse abierto el
     * del proceso anterior (es de la PAX y vence solo al minuto).
     */
    val nipMs: Long = 90_000,
    /** Cuántas veces puede la tarjeta pedir el NIP en una venta; la siguiente la cancela. */
    val avisosDeNip: Int = 3,

    /** Lo más que la ranura espera al banco después de entregar la `Leida` de un chip. */
    val buzonMs: Long = 120_000,
    /** La pausa entre dos consultas de la ranura. */
    val consultaDeRanuraMs: Long = 100,
    /** Lo más que puede tardar la consulta de la reserva para que abra el chip. */
    val consultaInicialTopeMs: Long = 500,
    /** Lo más que puede pasar, de regreso a regreso, entre dos veces que se vio la tarjeta adentro para darla por la misma sesión. */
    val ventanaDeContinuidadMs: Long = 500,
    /** Lo más que el guion espera a CADA parada del ayudante. */
    val paradaMs: Long = 5_000,
)

/** Lo que el lector le pide al cliente, con el folio de esa venta. No es la historia del dinero: ésa la cuenta el motor. */
internal sealed interface AvisoDelLector {
    data object Nada : AvisoDelLector

    /** [ultimo] = con otro NIP malo la tarjeta bloquea su NIP. */
    data class PideNip(val folio: AttemptId, val n: Int, val ultimo: Boolean = false) : AvisoDelLector

    /** La sesión de chip, fuera del teclado. Ya leída, se quita al ver la ranura vacía. */
    data class NoRetiresLaTarjeta(val folio: AttemptId) : AvisoDelLector

    /**
     * El chip no contestó antes del NIP: hay que sacar la tarjeta y meterla otra vez, en la misma venta. Dura hasta que gane el chip, acabe la
     * venta o ya no se pueda preparar el contacto.
     */
    data class MeteOtraVez(val folio: AttemptId) : AvisoDelLector
    data class RetiraLaTarjeta(val folio: AttemptId) : AvisoDelLector

    /** La tarjeta que ya estaba en la ranura al reservar no es de esta venta, que va sólo por antena; a meses, ni empieza. */
    data class RetiraLaAnterior(val folio: AttemptId) : AvisoDelLector
}

/** Los dos que dicen que la ranura está ocupada: los pone [LectorPax] en un solo lugar y los quita al verla vacía. */
private fun AvisoDelLector.esDeRanura() = this is AvisoDelLector.RetiraLaTarjeta || this is AvisoDelLector.RetiraLaAnterior

/** Los de la sesión de chip de [folio]: los pone su guion y los quita [LectorPax], a más tardar al cerrarlo. */
private fun AvisoDelLector.esDeLaSesionDe(folio: AttemptId) =
    this == AvisoDelLector.NoRetiresLaTarjeta(folio) || this == AvisoDelLector.MeteOtraVez(folio) ||
        (this is AvisoDelLector.PideNip && this.folio == folio)

/**
 * El lector de la PAX para el motor (bloque 4-L · L-c). Prepara con el importe REAL y sondea SÓLO el lector sin contacto, salvo que
 * la reserva haya armado el chip. El kernel lee, y el adaptador entrega los tags CRUDOS: la admisión es del motor. Un solo hilo es
 * dueño de la PAX.
 *
 * `leer` no recibe el folio (`LectorDeTarjeta`): el motor lo reserva con [reservar] ya con el turno del banco tomado (H7; la
 * lectura seca del laboratorio, con [siguienteFolio]), y ese folio es el ÚNICO dueño del lector hasta que su `leer` cierra (o
 * [soltar], si el motor no llegó a leer). Fases bajo [candado], sólo con [pasar]:
 * `APUNTADO → PREPARANDO → SONDEANDO → CERRANDO → CERRADO`, y `DETENIDA` desde cualquiera de las tres primeras. El informe sale
 * DESPUÉS de cerrar el lector y de soltar al dueño.
 *
 * Con chip (bloque 2), la reserva además consulta la ranura y prepara el contacto, en el mismo hilo ([prepararElChip]): esa tarea es
 * dueña de cerrar lo que preparó si la venta ya no sigue. Entonces un solo sondeo mira la ranura y la antena. Si gana la antena, todo
 * sigue como sin chip. Si gana el chip ([leerElChip]): `SONDEANDO → LEYENDO ⇄ PIDE_NIP → LEIDA → CERRANDO`, y su `Leida` se entrega
 * en `LEIDA`, SIN cerrar, porque la tarjeta sigue adentro esperando al banco ([dejar]). Desde `LEIDA` ya nadie la detiene: con la
 * respuesta corre la segunda generación, si la tarjeta nunca dejó de estar ([terminarElChip]). Lo que pasó queda en memoria como
 * [EvidenciaCapturada], también para un chip que terminó antes de `LEIDA`, hasta que el motor avisa que ya la guardó. Un chip que no
 * contesta antes del NIP (`ICC_RESET_ERR` al arrancar, `ICC_CMD_ERR` a media lectura) no cuenta como sesión de chip: el turno regresa a
 * `SONDEANDO` y la misma venta, en su misma espera, pide sacar la tarjeta y, con la ranura vacía, prepara y sondea otra vez.
 *
 * La tarjeta que ya está en la ranura al reservar es de esta venta sólo si la ranura se vio vacía después de la última que empezó a leer
 * ([vistaVacia]). Si no, es una olvidada: se pide retirarla, y esta venta va sólo por antena.
 *
 * A meses ([Turno.soloChip]) la antena no se prende en ninguna vuelta del folio: sin la ranura armada no hay reserva, el sondeo mira sólo la
 * ranura, y si el contacto ya no se puede preparar otra vez, la venta termina.
 *
 * [detener] y la cancelación de `leer` (el motor dejó de esperar) marcan al dueño. El adaptador no INICIA el sondeo de un folio
 * marcado; si ya decidió iniciarlo, ORDENA pararlo. Qué se para lo decide la fase en que cae la PRIMERA orden, y las demás la repiten
 * aunque la fase ya sea `DETENIDA`: en `SONDEANDO` (que abarca el sondeo, y en la antena también el kernel y los tags), `stopPolling`;
 * en `PIDE_NIP`, `cancelInput`; en `LEYENDO` no hay nada nativo que parar, y la marca hace que el siguiente NIP se conteste cancelado.
 * La parada se decide bajo el candado y la corre un ayudante ([paradas]), fuera de él; cada orden manda la suya, por si la anterior
 * se perdió, y el guion las espera todas antes de cerrar y de soltar al dueño, para que ninguna le caiga al sondeo de otro folio. Al
 * volver del sondeo, si ya está marcado no se llama al kernel; una marca que cae después de esa revisión deja correr el kernel. La
 * decisión final va después del cierre y la marca manda sobre toda salida anterior al sondeo: un folio detenido nunca entrega una
 * `Lectura`. Sale `Cancelada`, salvo que el intento ya haya sondeado en esa vuelta y termine sin lectura (kernel ≠ 0, sin banda, NIP
 * agotado, error o sondeo vencido): ése sale `Cortada` o `Vencida`. Una antena que pasó su tope sí sale `Cancelada` si la detuvieron. Que
 * la PAX obedezca una parada que cae justo cuando empieza a sondear se mide en el aparato.
 *
 * Ninguna llamada a la PAX se espera para siempre: cada una lleva su vigía ([nativa]) y cada parada, su plazo. Si vence, el lector queda
 * COLGADO ([colgar]): la venta en curso sale `Colgada`, su fase pasa a `CIERRE_PENDIENTE`, el dueño ya no se suelta y toda reserva
 * contesta `false`. Cuando la llamada por fin regresa, el guion sólo cierra. Únicamente un proceso nuevo lo destraba.
 */
internal class LectorPax(
    private val pax: Pax,
    private val red: Red,
    private val relojes: RelojesDelLector = RelojesDelLector(),
    private val ahoraMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val paradas: Executor = Executors.newSingleThreadExecutor { Thread(it, "motorlab-paradas").apply { isDaemon = true } },
    /**
     * Este proceso ya inició la PAX y cerró la ranura que otro pudo dejar abierta ([arrancar]). Sólo en el hilo del lector. Las pruebas
     * que no miran el arranque lo dan por hecho.
     */
    private var ranuraCerradaAlArrancar: Boolean = false,
) : LectorDeTarjeta {

    private enum class Fase { APUNTADO, PREPARANDO, SONDEANDO, LEYENDO, PIDE_NIP, LEIDA, CERRANDO, CERRADO, DETENIDA, CIERRE_PENDIENTE }

    /** Todo se escribe bajo [candado]; [chipArmado], además, sólo en el hilo del lector. */
    private class Turno(val folio: AttemptId) {
        var fase = Fase.APUNTADO
        var detenido = false

        /** Su dueño usa la PAX en un hilo que no es el del lector (la medición del laboratorio). */
        var enOtroHilo = false

        /** `leer` ya tomó este turno: sólo su guion lo suelta. */
        var leyo = false

        /** La tarea de [prepararElChip] va en camino o corriendo: ella cierra lo que prepare. */
        var preparando = false

        /** El contacto quedó preparado y esta venta sigue: alguien debe cerrar la ranura. */
        var chipArmado = false

        /** A meses: sólo por la ranura, nunca por la antena. */
        var soloChip = false

        /** Puede haber una tarjeta adentro aunque no se armó el chip (estaba al reservar, o se pidió meterla otra vez): la busca [alCerrar]. */
        var ranuraConTarjeta = false

        /** Lo que para la fase en que cayó la primera orden de detener (null = nada nativo que parar): las siguientes lo repiten. */
        var parada: (() -> Unit)? = null

        /** Una por orden de detener con [parada]: el guion las espera TODAS antes de su cierre. */
        val encargadas = mutableListOf<FutureTask<*>>()

        /** Cuándo llamó el motor a [leer], con el reloj del lector: de aquí corre toda su espera, también la preparación. */
        var pedidaEn = 0L

        /** El chip ganó el sondeo; regresa a `false` si no contestó y la venta sigue sin él. */
        var chip = false

        /** Los avisos de NIP que se le pidieron al cliente. */
        var avisos = 0

        /** Pegajoso: ya se le contestó `EMV_USER_CANCEL` al kernel, así que esta venta no entrega lectura. */
        var cancelado = false

        /** La tarjeta pidió el NIP una vez más de las permitidas. */
        var nipAgotado = false

        /** La respuesta del banco para la segunda generación: la primera que llega gana. */
        val buzon = AtomicReference<RespuestaDelBanco?>(null)
        val llegoBuzon = CountDownLatch(1)

        /** Quien espera en `leer`: se reanuda una vez y se olvida ([entregar]). La pone `leer` antes de pasarle el turno al hilo del lector. */
        var continuacion: Continuation<ResultadoDeLectura>? = null
        val entregado = AtomicBoolean()

        /** Null sin chip. Lo pone `reservar` antes de pasarle el turno al hilo del lector; después sólo lo cambia ese hilo. */
        var tiempos: TiemposDelChip? = null

        /** La clase de lo que lanzó [arrancar]. */
        var errorDelArranque: String? = null

        /** Quien espera en `reservar` con chip a que [prepararElChip] termine. */
        var lista: CompletableDeferred<Boolean>? = null

        /** El de la última llamada de este turno (desarmado si ya regresó): el aviso de NIP le da más plazo al que siga armado. */
        var vigia: Vigia? = null
    }

    /** El plazo de UNA llamada del hilo del lector (a la PAX, o la consulta de la red), bajo [candado]. */
    private class Vigia {
        var tarea: ScheduledFuture<*>? = null

        /** La vez que está armado; null = desarmado. Una tarea sólo vence si sigue siendo la suya. */
        var vez: Any? = null
    }

    /** Una llamada del lector regresó con él ya colgado: el guion no sigue, sólo cierra. */
    private class RegresoTarde : RuntimeException()

    private val candado = Any()

    /** El dueño del lector, bajo [candado]: desde [siguienteFolio] hasta que su `leer` cerró, o hasta [soltarFolio]. */
    private var turno: Turno? = null

    /** Sube cada vez que el lector queda sin dueño: [reservar] espera con él. */
    private val libre = MutableStateFlow(0L)

    /**
     * H7, bajo [candado]: los folios detenidos o soltados (su reserva ya no se confirma: CORTADA). ponytail: los últimos 16; un folio más
     * viejo ya terminó hace mucho.
     */
    private val cortados = ultimos<AttemptId, Unit>()

    /** DP5, bajo [candado]: el cierre de cada folio que ya leyó (los últimos 16, como arriba). */
    private val cierres = ultimos<AttemptId, Cierre>()

    /** Bajo [candado]: los folios con [Turno.chip] (los últimos 16, como arriba). */
    private val chipDe = ultimos<AttemptId, Unit>()

    /** Bajo [candado]: lo que pasó con cada chip y que el motor todavía no guarda (los últimos 16, como arriba). */
    private val evidencias = ultimos<AttemptId, EvidenciaCapturada>()

    /** Sube con cada evidencia capturada: [evidencia] espera con él. Sólo lo sube el hilo del lector. */
    private val capturas = MutableStateFlow(0L)

    /**
     * Un cierre que falló y que el siguiente intento reintenta antes de preparar. Sólo lo toca el hilo del lector, mientras hay un
     * dueño.
     */
    private var cierrePendiente = false

    /**
     * El contacto que no se pudo cerrar: lo reintenta la siguiente preparación con chip. Aparte de [cierrePendiente] para que una
     * ranura descompuesta nunca frene un cobro sin contacto. Sólo en el hilo del lector.
     */
    private var contactoPendiente = false

    /**
     * La ranura se vio vacía después de la última venta que empezó a leer, o del último préstamo de la PAX a otro hilo: la tarjeta que esté
     * adentro es de la que sigue. `false` = no se ha visto, tampoco desde que arrancó el proceso: es la olvidada. Soltar o cortar una reserva
     * sin leer no lo cambia, porque a esa tarjeta no la leyó nadie. Sólo en el hilo del lector.
     */
    private var vistaVacia = false

    private val hilo = Executors.newSingleThreadScheduledExecutor { Thread(it, "motorlab-lector").apply { isDaemon = true } }

    /** Un vigía desarmado sale de la cola en ese momento: casi todos se desarman enseguida. */
    private val vigias = ScheduledThreadPoolExecutor(1) { Thread(it, "motorlab-vigia").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }

    /** Se escribe bajo [candado]. Nunca vuelve a `false`: sólo un proceso nuevo. `Volatile`: la pantalla lo lee sin esperar al candado. */
    @Volatile private var seColgo = false
    private val ultimo = MutableStateFlow<Informe?>(null)
    private val avisoVigente = MutableStateFlow<AvisoDelLector>(AvisoDelLector.Nada)
    private val folioSinChip = MutableStateFlow<AttemptId?>(null)
    private val esperandoReembolso = MutableStateFlow(false)

    /** La vuelta periódica de [vigilarLaRanura]; null = apagada. Sólo en el hilo del lector. */
    private var vigilante: ScheduledFuture<*>? = null

    /** La vuelta anterior del vigilante la vio vacía, y desde ahí toda consulta la vio igual y nadie leyó. Sólo en el hilo del lector. */
    private var vaciaUnaVez = false

    /** El informe de la última lectura (o del último intento sin folio). Se compara su `folio`. */
    val informes: StateFlow<Informe?> = ultimo.asStateFlow()

    val aviso: StateFlow<AvisoDelLector> = avisoVigente.asStateFlow()

    /**
     * El folio vivo que pidió chip y quedó sólo por antena, o el de una devolución, que sólo se lee así; null en cualquier otro caso.
     * Aparte de [aviso], que se limpia a media venta al sacar la tarjeta anterior: esa venta sigue sin chip.
     */
    val soloAntena: StateFlow<AttemptId?> = folioSinChip.asStateFlow()

    /** La antena espera AHORA la tarjeta de una devolución: `false` en cuanto la siente, vence o se ordena parar, antes del kernel y del cierre. */
    val esperaReembolso: StateFlow<Boolean> = esperandoReembolso.asStateFlow()

    /**
     * Apunta el folio de la siguiente `leer` y lo hace DUEÑO del lector. Si otro folio sigue siendo dueño (esperando su `leer`
     * o leyendo), se rechaza (`false`) y nada cambia: el laboratorio cobra uno a la vez (pre-plan §5). Quien cobra lo llama DENTRO
     * de la corrutina dueña del intento, justo antes de `cobrar`. [enOtroHilo] = quien lo pide usará la PAX en su propio hilo: mientras sea
     * dueño, [vigilarLaRanura] no consulta, y lo que se había visto de la ranura se olvida (puede dejar una tarjeta adentro).
     */
    fun siguienteFolio(folio: AttemptId, enOtroHilo: Boolean = false): Boolean = synchronized(candado) {
        if (seColgo || turno != null) return false
        turno = Turno(folio).also { it.enOtroHilo = enOtroHilo }
        if (enOtroHilo) hilo.execute { vistaVacia = false; vaciaUnaVez = false }
        true
    }

    /**
     * Para quien tomó el folio con `enOtroHilo` (la medición del laboratorio), antes de tocar la PAX: espera a que el hilo del lector
     * termine lo que ya tenía formado, que puede ser una consulta de la ranura de la venta anterior. Con el folio tomado ya no empieza
     * otra ([vigilarLaRanura]). `false` = no terminó en el plazo de una llamada, o el lector se colgó. Bloquea: nunca en la pantalla.
     */
    fun sinVueltasPendientes(): Boolean =
        runCatching { hilo.submit {}.get(relojes.tramoDelKernelMs, TimeUnit.MILLISECONDS) }.isSuccess && !colgado()

    /**
     * El motor terminó ese folio sin llamar a `leer` (no salió antes de pedir la tarjeta), o el intento abortó antes de
     * arrancar el motor: se suelta su reserva, y lo que preparó del contacto se cierra en el hilo del lector, antes de la reserva
     * siguiente. Sólo un dueño que todavía no empieza a leer, detenido o no; uno que lee se suelta solo al cerrar. Si su `reservar`
     * todavía espera la preparación, contesta `false` aquí: puede estar formada detrás de una llamada ajena que no regresa.
     * `false` = no había nada que soltar. Que una vista deje de escuchar el `Flow` NO es razón para llamarlo: el motor puede
     * seguir vivo y llamar a `leer` después.
     */
    fun soltarFolio(folio: AttemptId): Boolean {
        val t = synchronized(candado) {
            val t = turno
            if (t == null || t.folio != folio || !t.sinLeer()) return false
            if (t.chipArmado && !t.preparando) hilo.execute { cerrarElContacto(t) }
            sinDueno()
            t
        }
        t.lista?.complete(false) // fuera del candado, como [entregar]: quien espera puede reanudarse aquí mismo
        return true
    }

    /**
     * [b] bajo el candado del lector y sólo si [folio] sigue siendo el dueño: el `stopPolling` de «Cancelar medición» nunca cae
     * en el sondeo de otro folio (el folio no puede cambiar de manos mientras corre). `false` = ya no era el dueño.
     */
    // ponytail: [b] corre con el candado tomado; si esa llamada se colgara, ningún vigía podría actuar. Sólo la usa el laboratorio.
    fun siEsDueno(folio: AttemptId, b: () -> Unit): Boolean = synchronized(candado) {
        (turno?.folio == folio).also { if (it) b() }
    }

    /**
     * T7/H7: la reserva que pide el motor con el turno del banco ya tomado. Espera a que el lector quede sin dueño (el cierre de la
     * lectura anterior); un folio ya detenido o soltado no se confirma (`false`), y con el lector colgado, ninguno. Si el motor deja de
     * esperar, nada queda tomado.
     */
    override suspend fun reservar(folio: AttemptId): Boolean {
        while (true) {
            val visto = libre.value
            synchronized(candado) {
                if (seColgo || folio in cortados) return false
                if (turno?.folio == folio) return true
                if (siguienteFolio(folio)) return true
            }
            libre.first { it != visto }
        }
    }

    /**
     * Bloque 2: la reserva de una venta que puede entrar por chip. Toma el turno como [reservar] y espera a [prepararElChip]. Sin
     * chip, o si no es venta, es la de siempre: ni una llamada más. `false` = esa venta ya no sigue, y no queda nada tomado; o el lector
     * se colgó. Con [soloChip] también es `false` si la ranura no quedó armada, y sin chip, o si no es venta, ni se toma el turno.
     */
    override suspend fun reservar(folio: AttemptId, operacion: Operacion, importeCentavos: Long, chip: Boolean, soloChip: Boolean): Boolean {
        if (soloChip && (!chip || operacion != Operacion.VENTA)) return false
        val desde = ahoraMs()
        if (!reservar(folio)) return false
        if (operacion == Operacion.CANCELACION) synchronized(candado) { if (turno?.folio == folio && !seColgo) folioSinChip.value = folio }
        if (!chip || operacion != Operacion.VENTA) return true
        val lista = CompletableDeferred<Boolean>()
        val t = synchronized(candado) {
            turno?.takeIf { it.folio == folio && !seColgo }?.also {
                it.preparando = true
                it.soloChip = soloChip
                it.lista = lista
                it.tiempos = TiemposDelChip(reservaMs = 0)
            }
        } ?: return false
        hilo.execute {
            try {
                val sigue = prepararElChip(t, importeCentavos)
                t.tiempos = t.tiempos?.copy(reservaMs = ahoraMs() - desde)
                lista.complete(sigue)
            } catch (e: Throwable) {
                colgar(t) // lo que nadie previó: contesta `false` y cerca el lector a la vista; ni ésta ni la siguiente se quedan esperando
            }
        }
        return try {
            lista.await()
        } catch (e: CancellationException) {
            soltar(folio) // dejó de esperar: nada queda tomado
            throw e
        }
    }

    /**
     * Al abrir la app: lo de [arrancar] y una mirada a la ranura, para que la tarjeta que entre antes de la primera venta ya sea de ella. Con
     * una adentro no avisa: lo dirá esa reserva. No espera ni lanza; con un dueño, o con el lector colgado, no hace nada. Esa mirada tiene el
     * plazo del arranque: no se sabe cuál de las llamadas es la que detiene un teclado ajeno.
     */
    fun alistar() = hilo.execute {
        val libre = synchronized(candado) { turno == null && !seColgo }
        if (libre && arrancar(null) && runCatching { consultarLaRanura(null, relojes.nipMs) }.getOrNull() == false) vistaVacia = true
    }

    /**
     * En el hilo del lector, en una sola tarea: [arrancar] la primera vez, reintenta el cierre del contacto que quedó pendiente (si uno de
     * los dos falla, la ranura ni se consulta), consulta la ranura, prepara el contacto y, si la venta ya no sigue, cierra lo que preparó y
     * suelta el turno. No sigue la que detuvieron o soltaron mientras tanto, ni la de [Turno.soloChip] sin el contacto armado; de contado, sin
     * él va sólo por antena. La reserva siguiente va en este mismo hilo, así que no empieza hasta que ésta cerró. Ninguna falla de la PAX sale
     * de aquí. `false` = la venta ya no sigue.
     */
    private fun prepararElChip(t: Turno, importeCentavos: Long): Boolean {
        fun sigue() = synchronized(candado) { !seColgo && turno === t && !t.detenido && t.folio !in cortados }
        val sePuede = sigue() && arrancar(t) && (!contactoPendiente || cerrarElContacto(t)) && ranuraParaEstaVenta(t)
        val t0 = ahoraMs()
        val contacto =
            if (sePuede) runCatching { nativa(t, relojes.tramoDelKernelMs) { pax.prepararContacto(importeCentavos) } } else null
        if (contacto != null) t.tiempos = t.tiempos?.copy(preparacionMs = ahoraMs() - t0)
        val armado = contacto?.getOrNull() == RetCode.EMV_OK
        val sigue = synchronized(candado) {
            (sigue() && (armado || !t.soloChip)).also {
                if (it) {
                    t.chipArmado = armado
                    if (!armado) folioSinChip.value = t.folio
                    t.preparando = false // en el mismo paso: desde aquí, lo armado lo cierra [soltarFolio] o el guion
                }
            }
        }
        if (sigue) return true
        if (contacto != null) cerrarElContacto(t)
        synchronized(candado) {
            t.preparando = false
            if (turno === t && t.sinLeer()) sinDueno()
        }
        return false
    }

    /**
     * El proceso anterior pudo morir con la ranura abierta: [alistar] o la primera reserva con chip la cierra antes de consultarla. `false` =
     * falló: esa venta va sólo por antena y su informe trae la clase del error (a meses no sigue, y no hay informe); la siguiente con chip lo
     * reintenta. N82: también pudo morir con el teclado del NIP abierto; por eso espera [RelojesDelLector.nipMs] antes de darse por colgado.
     */
    private fun arrancar(t: Turno?): Boolean {
        if (!ranuraCerradaAlArrancar) {
            val t0 = ahoraMs()
            val arranque = runCatching { nativa(t, relojes.nipMs) { pax.iniciar(); pax.cerrarIcc() } }
            t?.tiempos = t?.tiempos?.copy(arranqueMs = ahoraMs() - t0)
            t?.errorDelArranque = arranque.exceptionOrNull()?.let { "${it.javaClass.simpleName} (arranque)" }
            ranuraCerradaAlArrancar = arranque.isSuccess
        }
        return ranuraCerradaAlArrancar
    }

    /**
     * La única consulta de la reserva. `true` = abre el chip: está vacía, o la tarjeta es de esta venta ([vistaVacia]). La olvidada se avisa,
     * y también cualquiera si la consulta tardó de más. Si lanza, o si dice «vacía» y tardó de más, no se sabe: no abre el chip, y tampoco
     * se avisa nada.
     */
    private fun ranuraParaEstaVenta(t: Turno): Boolean {
        val t0 = ahoraMs()
        val ocupada = runCatching { consultarLaRanura(t) }.getOrNull()
        val ms = ahoraMs() - t0
        t.tiempos = t.tiempos?.copy(consultaInicialMs = ms)
        val aTiempo = ms <= relojes.consultaInicialTopeMs
        if (ocupada == true) {
            synchronized(candado) { t.ranuraConTarjeta = true }
            if (!vistaVacia || !aTiempo) {
                avisarRanuraOcupada(AvisoDelLector.RetiraLaAnterior(t.folio))
                return false
            }
        }
        if (ocupada == null || !aTiempo) return false
        vistaVacia = true
        quitarElAvisoDeRanura(avisoVigente.value)
        return true
    }

    /** Todas las consultas de la ranura pasan por aquí: la que la ve ocupada, o lanza, reinicia [vaciaUnaVez]. */
    private fun consultarLaRanura(t: Turno?, plazoMs: Long = relojes.tramoDelKernelMs): Boolean =
        runCatching { nativa(t, plazoMs) { pax.ranuraOcupada() } }
            .also { if (it.getOrDefault(true)) vaciaUnaVez = false }.getOrThrow()

    /** `icc.close`, en el hilo del lector. `false` = falló, y queda en [contactoPendiente]. */
    private fun cerrarElContacto(t: Turno): Boolean =
        runCatching { nativa(t, relojes.tramoDelKernelMs) { pax.cerrarIcc() } }.isSuccess.also { contactoPendiente = !it }

    /** El único que pone un aviso de ranura ocupada, siempre en el hilo del lector, y siempre con el vigilante que lo quita. */
    private fun avisarRanuraOcupada(nuevo: AvisoDelLector) {
        avisoVigente.value = nuevo
        if (vigilante != null) return
        val pausa = relojes.consultaDeRanuraMs
        vigilante = hilo.scheduleWithFixedDelay(::vigilarLaRanura, pausa, pausa, TimeUnit.MILLISECONDS)
    }

    /**
     * Una vuelta: al ver la ranura vacía en dos seguidas, quita el aviso y se apaga; si lanza, sigue. Una sola no basta: pregunta diez veces
     * por segundo con la tarjeta adentro, y si la PAX se equivocara en una, la venta siguiente cobraría esa tarjeta. Con una lectura ya
     * pedida no consulta (comparte hilo con la antena, y la antena nunca espera a la ranura), ni con un dueño que usa la PAX en otro hilo.
     * Retoma cuando ese dueño cierra o suelta. Uno que sólo reservó no la detiene. Con el lector colgado se apaga sin consultar.
     */
    private fun vigilarLaRanura() {
        val visto = avisoVigente.value
        if (visto.esDeRanura() && !colgado()) {
            val antes = vaciaUnaVez
            vaciaUnaVez = false // si no la ve vacía, la cuenta empieza de nuevo
            if (synchronized(candado) { turno?.let { it.leyo || it.enOtroHilo } == true }) return
            if (runCatching { consultarLaRanura(null) }.getOrDefault(true)) return
            vaciaUnaVez = true
            if (!antes) return
            vistaVacia = true
            quitarElAvisoDeRanura(visto)
        }
        vigilante?.cancel(false)
        vigilante = null
    }

    /** Sólo si el aviso sigue siendo [visto] y es de ranura: uno que cambió mientras se consultaba no se toca. */
    private fun quitarElAvisoDeRanura(visto: AvisoDelLector) {
        if (visto.esDeRanura()) avisoVigente.compareAndSet(visto, AvisoDelLector.Nada)
    }

    /**
     * DP5: el cierre de ESE folio. Apuntado sin leer: se suelta como [soltarFolio] y `NO_SE_ABRIO`. Todavía leyendo o cerrando
     * (el motor dejó de esperar su `leer`): `SIN_ACREDITAR`, y el siguiente espera a que se suelte. Ya leyó: el cierre que trajo
     * su `leer`. Todavía sin turno: `NO_SE_ABRIO`, y su reserva ya no se confirma. Idempotente.
     */
    override fun soltar(folio: AttemptId): CierreDelLector {
        synchronized(candado) { cortados[folio] = Unit } // antes de soltarlo: si le tocara el turno justo aquí, su reserva ya no se confirma
        if (soltarFolio(folio)) return Cierre.NO_SE_ABRIO
        return synchronized(candado) { if (turno?.folio == folio) Cierre.SIN_ACREDITAR else cierres[folio] ?: Cierre.NO_SE_ABRIO }
    }

    /**
     * Sin esperar: marca al dueño (ya no sondeará y, si ya leyó, no entrega la lectura, también durante el cierre) y, si la primera
     * orden cayó sondeando o con el teclado del NIP abierto, encarga su parada, una por cada orden. Una `Leida` de chip ya entregada
     * no cambia. Si ese folio todavía no es dueño, su reserva ya no se confirmará (H7). A otro folio no le hace nada.
     */
    override fun detener(folio: AttemptId) {
        val t = synchronized(candado) {
            cortados[folio] = Unit
            turno?.takeIf { it.folio == folio }
        }
        t?.let(::parar)
    }

    /** Sin esperar ni lanzar: sólo al dueño, y sólo la primera respuesta. A un folio que ya terminó no le hace nada. */
    override fun dejar(folio: AttemptId, respuesta: RespuestaDelBanco) {
        synchronized(candado) {
            val t = turno?.takeIf { it.folio == folio && it.fase != Fase.CERRADO } ?: return
            if (t.llegoBuzon.count > 0 && t.buzon.compareAndSet(null, respuesta)) t.llegoBuzon.countDown()
        }
    }

    override fun colgado(): Boolean = seColgo

    override fun sesionDeChip(folio: AttemptId): Boolean = synchronized(candado) { folio in chipDe }

    override suspend fun evidencia(folio: AttemptId, esperaMs: Long): EvidenciaCapturada? {
        fun capturada() = synchronized(candado) { evidencias[folio] }
        return capturada() ?: withTimeoutOrNull(esperaMs) { capturas.mapNotNull { capturada() }.first() }
    }

    override fun evidenciasSinTomar(): List<EvidenciaCapturada> = synchronized(candado) { evidencias.values.toList() }

    override fun evidenciaGuardada(folio: AttemptId) {
        synchronized(candado) { evidencias.remove(folio) }
    }

    /**
     * TODA llamada a la PAX del hilo del lector pasa por aquí, con un plazo: si vence antes de que regrese, [colgar]. Nunca bajo
     * [candado]; vencer y desarmar sí van bajo él, así que la que regresó a tiempo ya no puede vencer. Con el lector colgado lanza al
     * regresar. También la consulta de la red ([intentar]): no es de la PAX, pero corre en este hilo y tampoco se espera para siempre.
     */
    private fun <T> nativa(t: Turno?, plazoMs: Long, llamada: () -> T): T {
        val v = Vigia()
        synchronized(candado) {
            armar(v, t, plazoMs)
            t?.vigia = v
        }
        val r = runCatching(llamada)
        synchronized(candado) {
            v.vez = null
            v.tarea?.cancel(false)
            if (seColgo) throw RegresoTarde()
        }
        return r.getOrThrow()
    }

    /** Bajo [candado]: desde ahora, [plazoMs]. Si ya estaba armado, el plazo anterior deja de contar. */
    private fun armar(v: Vigia, t: Turno?, plazoMs: Long) {
        val vez = Any()
        v.tarea?.cancel(false)
        v.vez = vez
        v.tarea = vigias.schedule({ colgar(t) { v.vez === vez } }, plazoMs, TimeUnit.MILLISECONDS)
    }

    /**
     * Una llamada (a la PAX, o la consulta de la red) no regresó en su plazo, o el hilo del lector lanzó algo que nadie previó.
     * Sella al turno de esa llamada y al dueño, que puede ser otro (el folio se soltó, o ya cerró y se consultaba su ranura):
     * quien espera en su `reservar` recibe `false`, y en su `leer`, `Colgada`, salvo que ya se haya entregado. La evidencia queda
     * sin capturar. No llama a la PAX.
     */
    private fun colgar(t: Turno?, vencido: () -> Boolean = { true }) {
        val sellados = synchronized(candado) {
            if (!vencido()) return
            seColgo = true
            setOfNotNull(t, turno).onEach {
                it.fase = Fase.CIERRE_PENDIENTE
                val visto = avisoVigente.value
                if (visto.esDeLaSesionDe(it.folio)) avisoVigente.compareAndSet(visto, AvisoDelLector.Nada)
                folioSinChip.compareAndSet(it.folio, null)
                esperandoReembolso.value = false // ese sondeo pudo ser el que no regresó
            }.also { libre.value++ }
        }
        sellados.forEach {
            it.lista?.complete(false)
            entregar(it, ResultadoDeLectura.Colgada(Cierre.SIN_ACREDITAR))
        }
    }

    /** Bajo [candado]. Con el lector colgado no hace nada: la reserva queda cercada, para que nadie más use esta PAX. */
    private fun sinDueno() {
        if (seColgo) return
        turno?.let { folioSinChip.compareAndSet(it.folio, null) }
        turno = null
        libre.value++
    }

    /** Bajo [candado]: `leer` todavía no toma este turno. */
    private fun Turno.sinLeer() = !leyo && (fase == Fase.APUNTADO || fase == Fase.DETENIDA)

    /** Toda transición: sólo si la fase es una de [de]. */
    private fun pasar(t: Turno, de: Set<Fase>, a: Fase): Boolean = synchronized(candado) {
        (t.fase in de).also { if (it) t.fase = a }
    }

    /**
     * Marca a [t] y encarga OTRA vez lo que paraba la fase de la primera orden: la anterior pudo caer antes de que el sondeo (o el
     * teclado) arrancara y perderse. Se registra bajo el candado (el guion la ve y la espera) y corre fuera de él. Uno detenido antes
     * de sondear no encarga ninguna. Desde `LEIDA` no hace nada, tampoco durante su cierre. Cerrando un intento que no llegó ahí sólo
     * marca, y la decisión final de [correr] la respeta.
     */
    private fun parar(t: Turno) {
        val parada = synchronized(candado) {
            when (t.fase) {
                Fase.SONDEANDO -> t.parada = pax::pararSondeo
                Fase.PIDE_NIP -> t.parada = pax::cancelarNip
                else -> Unit
            }
            if (!pasar(t, ANTES_DE_LEIDA + Fase.DETENIDA, Fase.DETENIDA)) {
                if (t.fase == Fase.CERRANDO && !t.entregado.get()) t.detenido = true
                return
            }
            t.detenido = true
            if (turno === t) esperandoReembolso.value = false // ya, sin esperar a que el sondeo regrese: su parada se pudo perder
            t.parada?.let { para -> FutureTask { para() }.also { t.encargadas += it } }
        }
        parada?.let(paradas::execute)
    }

    override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
        val t = synchronized(candado) {
            if (seColgo) return ResultadoDeLectura.Colgada(Cierre.SIN_ACREDITAR)
            turno?.takeIf { it.sinLeer() }?.also {
                it.leyo = true
                it.pedidaEn = ahoraMs()
                pasar(it, setOf(Fase.APUNTADO), Fase.PREPARANDO) // uno ya detenido sigue `DETENIDA`: prepara, no sondea y se suelta
            }
        }
        if (t == null) {
            ultimo.value = Hoja().apply { causa = Causa.SIN_FOLIO }.informe(null)
            return ResultadoDeLectura.Cancelada(Cierre.NO_SE_ABRIO)
        }
        return suspendCancellableCoroutine { c ->
            val sigue = synchronized(candado) {
                if (!seColgo) t.continuacion = c
                !seColgo
            }
            if (sigue) {
                // El motor deja de esperar (un corte o el fin de su `fondo`): igual que detener ese folio.
                c.invokeOnCancellation { detener(t.folio) }
                hilo.execute {
                    try {
                        correr(t, operacion, importeCentavos, espera)
                    } catch (e: Throwable) {
                        colgar(t) // la última guarda, para lo que nadie previó: `leer` sale `Colgada` en vez de esperar para siempre
                    } finally {
                        vaciarElBuzon(t)
                    }
                }
            } else { // se colgó entre tomar el turno y aquí: [colgar] no vio a quién contestarle
                c.resume(ResultadoDeLectura.Colgada(Cierre.SIN_ACREDITAR))
            }
        }
    }

    /**
     * Reanuda a quien espera en `leer`, una sola vez, y lo olvida. Nunca bajo [candado]: con un despachador directo, aquí mismo corre el
     * motor.
     */
    private fun entregar(t: Turno, r: ResultadoDeLectura) {
        if (t.entregado.compareAndSet(false, true)) t.continuacion.also { t.continuacion = null }?.resume(r)
    }

    /** El kernel se queda con el último oyente, que trae a [t]: la respuesta del banco no vive más que su guion, y [dejar] ya no guarda. */
    private fun vaciarElBuzon(t: Turno) = synchronized(candado) {
        t.llegoBuzon.countDown()
        t.buzon.set(null)
    }

    /** Lo que se va sabiendo de un intento; sólo en el hilo del lector. Nunca guarda valores de tags. */
    private class Hoja {
        var causa = Causa.ERROR
        var codigo: Int? = null
        var marca: Marca? = null
        var entrada: Entrada? = null
        var resultado: ResultadoKernel? = null
        var cvm: Cvm? = null
        var importeDelKernel: Long? = null
        var tagsPresentes: Set<Int> = emptySet()
        var sondeo = false

        /** Como [sondeo], pero de la vuelta en curso ([intentar]). */
        var sondeoEstaVuelta = false
        var cierre = Cierre.NO_SE_ABRIO
        var fallasDelCierre: List<String> = emptyList()
        var error: String? = null

        /** Ganó la antena: desde ahí le toca su tope (N1). */
        var antena = false

        /** La antena pasó su tope: con `detener`, sale `Cancelada`. */
        var tarde = false

        /** Null si el chip terminó antes de `LEIDA`. */
        var evidencia: EvidenciaDelChip? = null

        fun informe(t: Turno?) = Informe(
            t?.folio, causa, codigo, marca, entrada, resultado, cvm, importeDelKernel, tagsPresentes, cierre, fallasDelCierre,
            error ?: t?.errorDelArranque, t?.tiempos, evidencia?.aTexto(),
        )
    }

    /**
     * En el hilo del lector. Ninguna falla de la PAX sale de aquí: pase lo que pase, el lector se cierra, el dueño se suelta, el informe
     * sale y `leer` regresa (la `Leida` de un chip ya se entregó en [leerElChip]; aquí sólo se cierra). Con el lector colgado sólo cierra
     * lo que pueda: ni entrega, ni captura, ni informa, ni suelta al dueño.
     */
    private fun correr(t: Turno, operacion: Operacion, importeCentavos: Long, espera: Long) {
        val h = Hoja()
        vistaVacia = false // hasta que [alCerrar], o alguien después, la vea vacía
        vaciaUnaVez = false
        var leida = try {
            if (colgado()) throw RegresoTarde() // esperaba su turno detrás de la llamada que no regresó
            intentar(t, operacion, importeCentavos, espera, h)
        } catch (e: Throwable) {
            // También un `UnsatisfiedLinkError` de las librerías de PAX. Sólo la clase: el mensaje puede traer la tarjeta.
            h.error = e.javaClass.simpleName
            h.causa = if (pasoSuTope(t, espera, h)) Causa.VENCIDA else Causa.ERROR
            fun sale(c: Cierre) = if (h.tarde) ResultadoDeLectura.Vencida(c) else ResultadoDeLectura.Cortada(SIN_CODIGO, c)
            ::sale
        }
        // Desde aquí ya no se registra otra parada. Las que haya terminan ANTES de cerrar y de soltar al dueño: en vuelo, una le
        // caería al sondeo del folio siguiente. Todas y no sólo la última: dos `detener` a la vez pueden registrarlas en un orden y
        // encargarlas en el otro. Si una falló, el cierre vuelve a parar. Si una no regresa en su plazo, el lector se colgó, y las demás,
        // formadas detrás de ella, ya no se esperan.
        val encargadas = synchronized(candado) {
            pasar(t, ANTES_DE_LEIDA + Fase.DETENIDA + Fase.LEIDA, Fase.CERRANDO)
            t.encargadas.toList()
        }
        for (parada in encargadas) {
            val falla = runCatching { parada.get(relojes.paradaMs, TimeUnit.MILLISECONDS) }.exceptionOrNull()
            if (falla is TimeoutException) {
                colgar(t)
                break
            }
        }
        if (h.sondeo) {
            cerrar(t, h, conContacto = t.chipArmado)
        } else if (t.chipArmado && !cerrarElContacto(t)) {
            h.fallasDelCierre += ICC
            h.cierre = Cierre.SIN_ACREDITAR
        }
        if (pasoSuTope(t, espera, h)) { // otra vez: el cierre también cuenta
            h.causa = Causa.VENCIDA
            leida = ResultadoDeLectura::Vencida
        }
        val resultado = synchronized(candado) {
            if (seColgo) return
            pasar(t, setOf(Fase.CERRANDO), Fase.CERRADO)
            // La decisión final va DESPUÉS del cierre y bajo el candado que suelta al dueño: un folio detenido nunca entrega una
            // lectura, aunque el kernel haya alcanzado a leer o el detener haya llegado mientras se cerraba. Y la marca manda sobre
            // toda salida anterior al sondeo (sin red, `preparar` fallida, cierre pendiente): `Cancelada`, no `Cortada`; el
            // informe conserva su código y su cierre.
            val r = if (t.detenido && (h.causa == Causa.LEIDA || h.tarde || !h.sondeoEstaVuelta)) {
                h.causa = Causa.DETENIDA
                ResultadoDeLectura.Cancelada(h.cierre)
            } else {
                leida(h.cierre)
            }
            cierres[t.folio] = h.cierre // DP5: lo que `soltar` de ESTE folio contestará después
            if (t.chip) evidencias[t.folio] = EvidenciaCapturada(t.folio, h.evidencia, h.cierre)
            // Se suelta ANTES de publicar: quien escucha `informes` puede correr aquí mismo, en este hilo y bajo este candado
            // (reentrante), y debe encontrar libre el lector, no a un dueño que ya terminó y cuyo resultado ya se decidió.
            if (turno === t) sinDueno() // el dueño se suelta con su cierre ya resuelto
            ultimo.value = h.informe(t)
            r
        }
        if (t.chip) capturas.value++ // fuera del candado: quien la espera puede correr aquí mismo
        entregar(t, resultado)
        alCerrar(t)
    }

    /**
     * Lo último de un guion cuya ranura pudo quedar ocupada, ya entregado su resultado (la venta no espera a la ranura): con tarjeta,
     * pide que la retiren; vacía, o si no se sabe, no queda aviso suyo ni de ranura. Con la lectura siguiente ya pedida no se consulta,
     * como en [vigilarLaRanura]: lo de la sesión pasa a «retira», y el vigilante lo resuelve cuando esa lectura se cierre.
     */
    private fun alCerrar(t: Turno) {
        val visto = avisoVigente.value
        val deLaSesion = visto.esDeLaSesionDe(t.folio)
        if (!deLaSesion && !t.chip && !t.chipArmado && !t.ranuraConTarjeta) return
        // ponytail: si ganó la antena y ya lee una venta sin chip, la tarjeta olvidada se avisa hasta la próxima reserva con chip.
        val otraLectura = synchronized(candado) { turno?.leyo == true }
        val ocupada =
            if (otraLectura) deLaSesion else runCatching { consultarLaRanura(t) }.onSuccess { vistaVacia = !it }.getOrDefault(false)
        when {
            ocupada -> avisarRanuraOcupada(AvisoDelLector.RetiraLaTarjeta(t.folio))
            !otraLectura && (deLaSesion || visto.esDeRanura()) -> avisoVigente.compareAndSet(visto, AvisoDelLector.Nada)
        }
    }

    /** El tope de la antena (N1): lo que termina después de su espera, bien, mal o lanzando, sale `Vencida`. Al chip no le toca. */
    private fun pasoSuTope(t: Turno, espera: Long, h: Hoja): Boolean =
        (h.antena && ahoraMs() - t.pedidaEn > espera).also { h.tarde = it }

    /** Lo que sale del intento, todavía sin el cierre de su folio: se le pone en [correr], ya cerrado el lector. */
    private fun intentar(t: Turno, operacion: Operacion, importeCentavos: Long, espera: Long, h: Hoja): (Cierre) -> ResultadoDeLectura {
        fun sale(causa: Causa, r: (Cierre) -> ResultadoDeLectura) = r.also { h.causa = causa }
        // Una espera ya agotada no llega a la PAX (tampoco al reintento del cierre pendiente): con 0 su sondeo no tiene plazo,
        // y el folio se quedaría sondeando y rechazaría a todos los siguientes. Sale `Vencida` sin abrir el lector.
        if (espera <= 0L) return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida)
        // El cierre que falló en el intento anterior se reintenta antes de preparar; si vuelve a fallar, no se prepara ni se sondea.
        if (cierrePendiente) {
            cerrar(t, h, conContacto = false) // lo que ESTA reserva armó sigue armado
            if (h.cierre == Cierre.SIN_ACREDITAR) return sale(Causa.CIERRE_PENDIENTE) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
        }
        var conChip = t.chipArmado
        while (true) { // más de una vuelta sólo si el chip no contestó: la misma venta, con lo que queda de su espera
            h.sondeoEstaVuelta = false
            val preparado = nativa(t, relojes.tramoDelKernelMs) { pax.preparar(importeCentavos, operacion) }
            if (preparado != RetCode.EMV_OK) {
                h.codigo = preparado
                return sale(Causa.PREPARACION) { ResultadoDeLectura.Cortada(preparado, it) }
            }
            // Otra vez justo antes de sondear: el motor la miró antes de la sesión, que puede tardar.
            if (!nativa(t, relojes.tramoDelKernelMs) { red.hayRed() }) return sale(Causa.SIN_RED) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
            val queda = loQueQueda(t, espera)
            if (queda <= 0L) return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida) // con 0 no tendría plazo, como arriba
            if (!h.sondeo) {
                if (!pasar(t, setOf(Fase.PREPARANDO), Fase.SONDEANDO)) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
                h.sondeo = true
            } else {
                // Una orden que cayó mientras esperaba o preparaba ya gastó su parada: este sondeo nacería sin quien lo pare.
                if (synchronized(candado) { t.detenido }) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
            }
            h.sondeoEstaVuelta = true
            val plazo = queda + relojes.vigiaDelSondeoExtraMs
            val gano = if (conChip) {
                nativa(t, plazo) { if (t.soloChip) pax.sondearRanura(queda) else pax.sondearAmbos(queda) }
            } else {
                synchronized(candado) { esperandoReembolso.value = operacion == Operacion.CANCELACION && !t.detenido }
                val sondeo = try {
                    nativa(t, plazo) { pax.sondear(queda) }
                } finally {
                    esperandoReembolso.value = false
                }
                when (sondeo) {
                    Sondeo.TARJETA -> Gano.ANTENA
                    Sondeo.VENCIO -> Gano.VENCIO
                    Sondeo.PARADO -> Gano.PARADO
                    Sondeo.OTRO -> Gano.OTRO
                }
            }
            // Un detener que llegó mientras sondeaba (aunque su stopPolling se haya perdido en la frontera) manda: no se llama al
            // kernel. Uno que llegue después de esta revisión lo deja correr, y lo frena la decisión final de `correr`.
            if (synchronized(candado) { t.detenido }) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
            when (gano) {
                Gano.ANTENA -> break
                Gano.CHIP -> leerElChip(t, h)?.let { return it }
                Gano.VENCIO -> return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida)
                Gano.PARADO, Gano.OTRO -> return sale(Causa.SONDEO) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
            }
            val vacia = esperarQueLaSaquen(t, espera)
            conChip = vacia && prepararOtraVez(t, importeCentavos)
            if (!vacia || (t.soloChip && !conChip)) {
                if (synchronized(candado) { t.detenido }) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
                return sale(Causa.KERNEL) { ResultadoDeLectura.Cortada(h.codigo ?: SIN_CODIGO, it) }
            }
        }
        h.antena = true
        val k = nativa(t, relojes.tramoDelKernelMs) { pax.leerConElKernel() }
        h.codigo = k.codigo
        // Con código ≠ 0, `ClssProcess` regresa antes de crear el kernel de ESTA tarjeta y `getTlv` le preguntaría al de la
        // anterior (`ClssProcess.java:115-119`, `:206-211`): no se leen tags. Toda venta medida trae 0 (`Perfiles.kt`). La única salvedad es
        // devolver a una Visa de celular: su kernel ya corrió y contesta CLSS_DECLINE con todos los datos (medido el 10-nov).
        val visaQueDevuelve = operacion == Operacion.CANCELACION && k.codigo == RetCode.CLSS_DECLINE && k.tipo == KernType.KERNTYPE_VIS
        val otroToque = pideOtroToque(k)
        if (otroToque || (k.codigo != RetCode.EMV_OK && !visaQueDevuelve)) {
            if (pasoSuTope(t, espera, h)) return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida)
            val causa = CausaDelChip.SIN_CONTACTO_NEGADO.takeUnless { otroToque }
            return sale(Causa.KERNEL) { ResultadoDeLectura.Cortada(k.codigo, it, causa) }
        }
        h.marca = marcaDe(k.tipo)
        h.entrada = Entrada.SIN_CONTACTO // ganó la antena
        h.resultado = resultadoDe(k.resultado)
        h.cvm = cvmDe(k.cvm, h.marca)
        val tags = leerTags { tag -> nativa(t, relojes.tramoDelKernelMs) { pax.tag(tag) } }
        // Una copia: `tags.keys` es una vista que retiene el mapa con los valores (la banda y el criptograma) en el informe.
        h.tagsPresentes = tags.keys.toSet()
        h.importeDelKernel = tags[0x9F02]?.toLongOrNull()
        if (pasoSuTope(t, espera, h)) return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida)
        if (0x57 !in tags) return sale(Causa.SIN_BANDA) { ResultadoDeLectura.Cortada(k.codigo, it, CausaDelChip.SIN_CONTACTO_NEGADO) }
        val lectura = Lectura(h.marca, h.entrada!!, h.resultado!!, k.codigo, h.cvm!!, tags)
        return sale(Causa.LEIDA) { ResultadoDeLectura.Leida(lectura, it) }
    }

    /**
     * Cada paso con su resultado; se acredita sólo si todos salieron bien (no se copia el `cerrarLectores()` del laboratorio
     * viejo, que se tragaba los errores). La banda nunca se abre, y la ranura sólo se cierra [conContacto]. Uno que falla queda
     * pendiente para el siguiente intento; el de la ranura, aparte ([contactoPendiente]).
     */
    private fun cerrar(t: Turno, h: Hoja, conContacto: Boolean) {
        h.fallasDelCierre = listOfNotNull(
            "stopPolling".takeIf { runCatching { nativa(t, relojes.tramoDelKernelMs) { pax.pararSondeo() } }.isFailure },
            ICC.takeIf { conContacto && !cerrarElContacto(t) },
            "picc.close".takeIf { runCatching { nativa(t, relojes.tramoDelKernelMs) { pax.cerrarPicc() } }.isFailure },
        )
        h.cierre = if (h.fallasDelCierre.isEmpty()) Cierre.ACREDITADO else Cierre.SIN_ACREDITAR
        cierrePendiente = (h.fallasDelCierre - ICC).isNotEmpty()
    }

    /**
     * El chip ganó el sondeo. El kernel lee y pide el NIP en el teclado seguro ([OyenteDelGuion]); si la tarjeta pide al banco, la
     * `Leida` se entrega AQUÍ, sin cerrar la ranura, y sigue [terminarElChip]. Toda otra salida cierra antes de entregar. `null` = el chip no
     * contestó antes del NIP y nadie detuvo la venta: sigue en `SONDEANDO`, como si el chip no hubiera ganado.
     */
    private fun leerElChip(t: Turno, h: Hoja): ((Cierre) -> ResultadoDeLectura)? {
        fun sale(causa: Causa, r: (Cierre) -> ResultadoDeLectura) = r.also { h.causa = causa }
        val gano = synchronized(candado) {
            pasar(t, setOf(Fase.SONDEANDO), Fase.LEYENDO).also {
                if (it) {
                    t.chip = true
                    chipDe[t.folio] = Unit
                }
            }
        }
        if (!gano) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
        // No pisa a nadie: la reserva quitó lo de ranura y cada guion quita lo suyo al cerrar.
        avisoVigente.value = AvisoDelLector.NoRetiresLaTarjeta(t.folio)
        val (k, leido) = try {
            nativa(t, relojes.tramoDelKernelMs) { pax.leerChip(OyenteDelGuion(t)) to ahoraMs() } // la hora, antes de avisar nada
        } finally { // también si lanza: el teclado ya no está
            if (avisoVigente.value.esDeLaSesionDe(t.folio)) avisoVigente.value = AvisoDelLector.NoRetiresLaTarjeta(t.folio)
        }
        h.codigo = k.codigo
        val (detenida, cancelado, nipAgotado) = synchronized(candado) { Triple(t.fase == Fase.DETENIDA, t.cancelado, t.nipAgotado) }
        if (nipAgotado) return sale(Causa.KERNEL) { ResultadoDeLectura.Cortada(k.codigo, it, CausaDelChip.NIP_INCORRECTO) }
        if (detenida) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
        if (cancelado || k.codigo == RetCode.EMV_USER_CANCEL) return sale(Causa.KERNEL, ResultadoDeLectura::Cancelada)
        // -2 es lo mismo para el kernel si la sacaron que si el chip dejó de contestar. Antes del NIP da igual: se vuelve a pedir.
        if ((k.codigo == RetCode.ICC_RESET_ERR || k.codigo == RetCode.ICC_CMD_ERR) && t.avisos == 0) {
            // En un solo paso: o la orden de detener gana y este folio se queda como de chip, o ya nadie espera la evidencia de un chip.
            val sigue = synchronized(candado) {
                pasar(t, setOf(Fase.LEYENDO), Fase.SONDEANDO).also {
                    if (it) {
                        t.chip = false
                        chipDe.remove(t.folio)
                    }
                }
            }
            return if (sigue) null else sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
        }
        if (k.codigo != RetCode.EMV_OK || k.resultado != TransResultEnum.RESULT_REQ_ONLINE) {
            val causa = when (k.codigo) {
                RetCode.EMV_TIME_OUT -> CausaDelChip.NIP_NO_TECLEADO
                RetCode.ICC_CMD_ERR -> // «se retiró» sólo si la ranura se ve vacía; si sigue adentro o no se sabe, no se afirma
                    CausaDelChip.TARJETA_RETIRADA.takeIf { runCatching { !consultarLaRanura(t) }.getOrDefault(false) }
                else -> causaPorElNip(t)
            }
            return sale(Causa.KERNEL) { ResultadoDeLectura.Cortada(k.codigo, it, causa) }
        }
        val crudos = TAGS_DEL_CHIP.associateWith { tag -> tagDelChip(t, tag) }
        val tags = enHex(crudos)
        h.marca = marcaPorAid(crudos[0x84])
        h.entrada = Entrada.CHIP
        h.resultado = resultadoDe(k.resultado)
        // Si el NIP se pidió, sólo vale él: acabar en firma o sin CVM se entrega como OTRO, que ningún perfil admite (hz:c833ea6b:D2).
        h.cvm = cvmDelChip(crudos[0x9F34]).takeIf { it == Cvm.PIN || t.avisos == 0 } ?: Cvm.OTRO
        h.tagsPresentes = tags.keys.toSet() // una copia, como en la antena
        h.importeDelKernel = tags[0x9F02]?.toLongOrNull()
        val lectura = Lectura(h.marca, h.entrada!!, h.resultado!!, k.codigo, h.cvm!!, tags)
        if (!pasar(t, setOf(Fase.LEYENDO, Fase.PIDE_NIP), Fase.LEIDA)) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
        entregar(t, ResultadoDeLectura.Leida(lectura, Cierre.SIN_ACREDITAR))
        h.evidencia = terminarElChip(t, h, leido)
        return sale(Causa.LEIDA) { ResultadoDeLectura.Leida(lectura, it) } // ya se entregó: ésta no sale
    }

    /**
     * El chip no contestó: pide sacar la tarjeta, cierra el contacto y mira la ranura hasta verla vacía; si una consulta lanza no se sabe, y
     * cuenta como ocupada. `false` = se acabó la espera de la venta (una vacía que regresa después ya no cuenta), o la detuvieron.
     */
    private fun esperarQueLaSaquen(t: Turno, espera: Long): Boolean {
        avisoVigente.value = AvisoDelLector.MeteOtraVez(t.folio)
        val cerro = cerrarElContacto(t)
        synchronized(candado) { t.chipArmado = !cerro } // el que no cerró todavía le toca a esta venta
        while (!synchronized(candado) { t.detenido } && loQueQueda(t, espera) > 0L) {
            if (colgado()) throw RegresoTarde()
            if (!runCatching { consultarLaRanura(t) }.getOrDefault(true)) return loQueQueda(t, espera) > 0L
            Thread.sleep(relojes.consultaDeRanuraMs)
        }
        return false
    }

    /**
     * El contacto, otra vez como en la reserva. `false` = no se pudo cerrar o preparar: la venta sigue sólo por la antena (a meses, termina),
     * ya sin pedir que metan la tarjeta, y [alCerrar] la busca por si la metieron.
     */
    private fun prepararOtraVez(t: Turno, importeCentavos: Long): Boolean {
        val cerrado = !t.chipArmado || cerrarElContacto(t)
        val contacto = if (cerrado) runCatching { nativa(t, relojes.tramoDelKernelMs) { pax.prepararContacto(importeCentavos) } } else null
        if (colgado()) throw RegresoTarde()
        val listo = contacto?.getOrNull() == RetCode.EMV_OK
        synchronized(candado) {
            t.chipArmado = listo || !cerrado
            if (!listo) {
                if (!t.soloChip) folioSinChip.value = t.folio
                avisoVigente.value = AvisoDelLector.Nada
                t.ranuraConTarjeta = true
            }
        }
        return listo
    }

    /** De la espera de esta venta, desde que el motor la pidió. */
    private fun loQueQueda(t: Turno, espera: Long): Long = espera - (ahoraMs() - t.pedidaEn)

    /**
     * Desde `LEIDA`: espera el buzón sin dejar de mirar la ranura y, con la respuesta del banco, corre la segunda generación. Sólo si la
     * tarjeta nunca dejó de estar: cada consulta cuenta cuando REGRESA, y entre dos que la vieron adentro no pasan más de
     * [RelojesDelLector.ventanaDeContinuidadMs], desde que regresó `leerChip` ([leido]) hasta que empieza `EMVCompleteTrans`. En cuanto
     * una falla, ya no hay segunda generación aunque la tarjeta vuelva; tampoco si el lector se colgó. Nunca lanza, y nada de esto
     * cambia la `Leida` ya entregada.
     */
    private fun terminarElChip(t: Turno, h: Hoja, leido: Long): EvidenciaDelChip {
        var ultimoPositivo = leido
        var falta: RegresoDelChip? = null // por qué ya no puede correr; una vez puesta no se vuelve a consultar
        fun sigueAdentro(): Boolean {
            val ocupada = runCatching { consultarLaRanura(t) }.getOrNull()
            val ahora = ahoraMs()
            val hueco = ahora - ultimoPositivo
            t.tiempos = t.tiempos?.let { it.copy(consultas = it.consultas + 1, huecoMaximoMs = maxOf(it.huecoMaximoMs ?: 0, hueco)) }
            falta = when {
                ocupada == false -> RegresoDelChip.Retirada
                ocupada == null || hueco > relojes.ventanaDeContinuidadMs -> RegresoDelChip.SinAcreditar
                else -> null
            }
            // Ya la sacaron: no se puede pedir que no la retiren. Con `SinAcreditar` no se sabe, y el aviso se queda.
            if (falta == RegresoDelChip.Retirada) avisoVigente.compareAndSet(AvisoDelLector.NoRetiresLaTarjeta(t.folio), AvisoDelLector.Nada)
            ultimoPositivo = ahora
            return falta == null
        }

        // El plazo del buzón va con el reloj de `await`; la continuidad, con el del lector.
        val limite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(relojes.buzonMs)
        fun queda() = limite - System.nanoTime()
        while (t.llegoBuzon.count > 0 && queda() > 0) {
            val pausa = when {
                falta == null && sigueAdentro() -> TimeUnit.MILLISECONDS.toNanos(relojes.consultaDeRanuraMs)
                colgado() -> break // esa consulta regresó tarde: el banco ya no se espera
                else -> Long.MAX_VALUE
            }
            t.llegoBuzon.await(minOf(pausa, queda()), TimeUnit.NANOSECONDS)
        }
        val respuesta = t.buzon.get() ?: return EvidenciaDelChip(EntregaAlChip.SIN_RESPUESTA, RegresoDelChip.OmitidoPorPlazo)
        val forma = respuesta.entrega()
        falta?.let { return EvidenciaDelChip(forma, it) } // sin ninguna carga: lo entregado es la forma del sobre

        var cargas: Cargas? = null
        var llamada = false
        val regreso = try {
            val rsp = issuerRspDe(respuesta, forma)
            val t0 = ahoraMs()
            cargas = nativa(t, relojes.tramoDelKernelMs) { pax.cargarRespuesta(rsp) }
            t.tiempos = t.tiempos?.copy(cargasMs = ahoraMs() - t0)
            val c = nativa(t, relojes.tramoDelKernelMs) {
                pax.segundaGeneracion(rsp) {
                    val antes = ultimoPositivo
                    llamada = sigueAdentro()
                    if (llamada) t.tiempos = t.tiempos?.copy(hastaLaSegundaMs = ultimoPositivo - antes)
                    llamada
                }
            }
            if (c == null) falta ?: RegresoDelChip.NoSeLlamo else regresoDe(c)
        } catch (e: Throwable) {
            h.error = e.javaClass.simpleName // sólo la clase, como en [correr]
            // Si lanzó ya dentro de la llamada no se sabe si corrió: no se dice que no.
            if (llamada) RegresoDelChip.SinAcreditar else RegresoDelChip.NoSeLlamo
        }
        return EvidenciaDelChip(entregaEfectiva(respuesta, forma, cargas), regreso)
    }

    private fun tagDelChip(t: Turno, tag: Int): ByteArray? = nativa(t, relojes.tramoDelKernelMs) { pax.tagDelChip(tag) }

    /** Lo que dice la tarjeta del NIP cuando el kernel regresó un código que no lo dice; si no se puede leer, null. */
    private fun causaPorElNip(t: Turno): CausaDelChip? =
        when (runCatching { veredictoDelNip(tagDelChip(t, 0x9F34), tagDelChip(t, 0x95)) }.getOrNull()) {
            VeredictoDelNip.NO_TECLEADO -> CausaDelChip.NIP_NO_TECLEADO
            VeredictoDelNip.FALLIDO -> CausaDelChip.NIP_INCORRECTO
            else -> null
        }

    /**
     * Lo que el kernel de contacto pregunta a media lectura. Nunca salta el NIP ni mira `pinData`: fuera de línea contesta `EMV_OK` para
     * que se teclee en el teclado seguro de la terminal, a lo más [RelojesDelLector.avisosDeNip] veces. En línea no se puede, y en una
     * venta detenida ya no se pide: `EMV_USER_CANCEL`, igual que si algo falla aquí, porque el kernel espera este regreso para seguir. Cada
     * aviso le da al kernel [RelojesDelLector.nipMs] desde ahí: un NIP que se vuelve a teclear nunca se corta.
     */
    private inner class OyenteDelGuion(private val t: Turno) : IEmvTransProcessListener {
        override fun onWaitAppSelect(isFirstSelect: Boolean, candList: MutableList<CandidateAID>?): Int = 0 // la primera

        override fun showConfirmCard(): Int = RetCode.EMV_OK

        override fun onCardHolderPwd(bOnlinePin: Boolean, leftTimes: Int, pinData: ByteArray?): Int =
            runCatching { synchronized(candado) { contestar(bOnlinePin, leftTimes) } }.getOrElse {
                synchronized(candado) { t.cancelado = true } // aunque el kernel ignore esta respuesta, no sale ninguna `Leida`
                RetCode.EMV_USER_CANCEL
            }

        /**
         * Bajo [candado]: o el NIP se pide primero, y un `detener` cierra su teclado, o el `detener` gana y ya no se pide. [leftTimes] = los
         * intentos que quedan ANTES de este tecleo: el primero lo dice la tarjeta; de ahí el puente de PAX resta uno por aviso, se gaste o no.
         */
        private fun contestar(enLinea: Boolean, leftTimes: Int): Int {
            val sePuede = !enLinea && (t.fase == Fase.LEYENDO || t.fase == Fase.PIDE_NIP)
            if (!sePuede || t.avisos >= relojes.avisosDeNip) {
                t.cancelado = true
                if (sePuede) t.nipAgotado = true
                return RetCode.EMV_USER_CANCEL
            }
            t.avisos++
            t.fase = Fase.PIDE_NIP
            t.vigia?.takeIf { it.vez != null }?.let { armar(it, t, relojes.nipMs) } // uno desarmado ya no tiene quien lo desarme
            avisoVigente.value = AvisoDelLector.PideNip(t.folio, t.avisos, ultimo = leftTimes == 1)
            return RetCode.EMV_OK
        }
    }

    private companion object {
        const val ICC = "icc.close"

        /** Las fases en las que [detener] todavía gana. */
        val ANTES_DE_LEIDA = setOf(Fase.APUNTADO, Fase.PREPARANDO, Fase.SONDEANDO, Fase.LEYENDO, Fase.PIDE_NIP)
    }
}

private fun <K, V> ultimos() = object : LinkedHashMap<K, V>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > 16
}

/** El código de `Cortada` cuando la PAX no dio uno (sin red, sin venta, sondeo raro, cierre pendiente, error). Ningún `RetCode` lo usa. */
internal const val SIN_CODIGO = Int.MIN_VALUE

/**
 * Los tags que se le piden al kernel: los de los dos armados del motor (`ArmadoDelMensaje.TAGS_VISA_MC` y `TAGS_AMEX`, sin el
 * 9F1E, que sale de la identidad) más la banda 57 y el país 5F28, que mira la admisión.
 */
internal val TAGS: List<Int> = listOf(
    0x57, 0x5F28, 0x9F27, 0x9F26, 0x9F37, 0x9F36, 0x9C, 0x82, 0x9F33, 0x9F34, 0x9A, 0x5F2A, 0x9F02,
    0x9F03, 0x9F35, 0x5F34, 0x9F10, 0x84, 0x9F09, 0x9F1A, 0x95, 0x9F6E, 0x50, 0x9F71, 0x9F67,
)

/**
 * Los de un chip: los 21 del mensaje sin el 9F1E (sale de la identidad), más la banda 57, el país 5F28 y el AID 4F. La marca sale sólo
 * del 84.
 */
internal val TAGS_DEL_CHIP: List<Int> = listOf(
    0x9F27, 0x9F26, 0x9F37, 0x9F36, 0x9C, 0x82, 0x9F33, 0x9F34, 0x9A, 0x5F2A, 0x9F02, 0x9F03, 0x9F35, 0x5F34, 0x9F10, 0x84, 0x9F09,
    0x9F1A, 0x95, 0x50, 0x57, 0x5F28, 0x4F,
)

/** Crudos: sólo los que el kernel devolvió con algo, en hex mayúsculas (el formato de la admisión y del armado). */
internal fun leerTags(leer: (Int) -> ByteArray?): Map<Int, String> = enHex(TAGS.associateWith(leer))

private fun enHex(crudos: Map<Int, ByteArray?>): Map<Int, String> = crudos.mapNotNull { (tag, bytes) ->
    bytes?.takeIf { it.isNotEmpty() }?.let { valor -> tag to valor.joinToString("") { "%02X".format(it) } }
}.toMap()

internal fun marcaDe(tipo: Int?): Marca? = when (tipo) {
    KernType.KERNTYPE_VIS -> Marca.VISA
    KernType.KERNTYPE_MC -> Marca.MASTERCARD
    KernType.KERNTYPE_AE -> Marca.AMEX
    else -> null
}

/**
 * El kernel pide acercarla otra vez, o confirmar en el teléfono y volver a acercarlo: no es una tarjeta que no pase por la antena, y quien
 * paga con el celular no trae qué insertar. Mastercard lo dice en el resultado, también con código 0 (`ClssPayPassProcess.java:162-175`).
 */
private fun pideOtroToque(k: Kernel): Boolean =
    k.resultado == TransResultEnum.RESULT_TRY_AGAIN || k.resultado == TransResultEnum.RESULT_CLSS_SEE_PHONE || k.codigo in OTRO_TOQUE

private val OTRO_TOQUE = setOf(
    RetCode.ICC_RESET_ERR, RetCode.ICC_CMD_ERR, RetCode.CLSS_TRY_AGAIN, RetCode.CLSS_REFER_CONSUMER_DEVICE, RetCode.CLSS_AUTH_CONSUMER_DEVICE,
)

internal fun resultadoDe(r: TransResultEnum?): ResultadoKernel = when (r) {
    TransResultEnum.RESULT_REQ_ONLINE -> ResultadoKernel.PIDE_BANCO
    TransResultEnum.RESULT_OFFLINE_APPROVED -> ResultadoKernel.APROBADA_SIN_BANCO
    TransResultEnum.RESULT_OFFLINE_DENIED -> ResultadoKernel.NEGADA_SIN_BANCO
    else -> ResultadoKernel.OTRO
}

/** Sin contacto. Ahí no hay NIP fuera de línea: en Mastercard, `CVM_OFFLINE_PIN` es que el celular ya comprobó a su dueño (D15). */
internal fun cvmDe(c: CvmResultEnum?, marca: Marca?): Cvm = when (c) {
    CvmResultEnum.CVM_NO_CVM -> Cvm.SIN_CVM
    CvmResultEnum.CVM_CONSUMER_DEVICE -> Cvm.DISPOSITIVO
    CvmResultEnum.CVM_OFFLINE_PIN -> if (marca == Marca.MASTERCARD) Cvm.DISPOSITIVO else Cvm.PIN
    CvmResultEnum.CVM_SIG -> Cvm.FIRMA
    CvmResultEnum.CVM_ONLINE_PIN, CvmResultEnum.CVM_ONLINE_PIN_SIG -> Cvm.PIN
    null -> Cvm.OTRO
}

/** El CVM de un chip, por el método que dejó en su 9F34 (EMV Book 3, anexo C3). */
private fun cvmDelChip(cvm: ByteArray?): Cvm = when (metodoDelNip(cvm)) {
    in 0x01..0x05 -> Cvm.PIN
    0x1E -> Cvm.FIRMA
    0x1F, 0x3F -> Cvm.SIN_CVM // 3F = no se hizo; si la tarjeta de verdad no comprueba, lo mira la admisión
    else -> Cvm.OTRO
}
