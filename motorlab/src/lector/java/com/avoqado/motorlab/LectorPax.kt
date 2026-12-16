package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.ResultadoKernel
import com.pax.jemv.clcommon.KernType
import com.pax.jemv.clcommon.RetCode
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
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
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
    /** `AppManager.init` (la primera vez), `EmvTransParam` de VENTA con este importe y `ClssProcess.preTransProcess`. 0 = bien. */
    fun preparar(importeCentavos: Long): Int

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
 * código ≠ 0; `SONDEO` = el sondeo terminó sin tarjeta y sin que este folio lo parara; `CIERRE_PENDIENTE` = el cierre que
 * falló en el intento anterior volvió a fallar, y este intento no preparó ni sondeó.
 */
internal enum class Causa { LEIDA, SIN_BANDA, KERNEL, VENCIDA, DETENIDA, SIN_RED, SIN_FOLIO, NO_ES_VENTA, PREPARACION, SONDEO, CIERRE_PENDIENTE, ERROR }

/**
 * Cómo quedó el lector tras un intento (tres desenlaces, no dos): `NO_SE_ABRIO` = este intento no abrió el lector;
 * `ACREDITADO` = se cerró y cada paso salió bien («lector cerrado»); `SIN_ACREDITAR` = algún paso falló, y el siguiente
 * intento lo reintenta antes de preparar. DP5 (Task 13): es el `CierreDelLector` del motor; el nombre corto queda para el
 * informe y E4, que se van en la Task 16.
 */
internal typealias Cierre = CierreDelLector

/** Lo único que el laboratorio puede enseñar de una lectura: nunca la banda, el PAN, el criptograma ni el valor de un tag. */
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
    /** Sólo la clase de un error de la PAX: su mensaje puede traer datos de la tarjeta. */
    val error: String?,
)

/** Los plazos del lector con chip (bloque 2), en milisegundos. */
internal data class RelojesDelLector(
    val vigiaDelSondeoExtraMs: Long = 5_000,
    val tramoDelKernelMs: Long = 20_000,
    val nipMs: Long = 90_000,
    val avisosDeNip: Int = 3,
    val buzonMs: Long = 120_000,
    /** La pausa entre dos consultas de la ranura. */
    val consultaDeRanuraMs: Long = 100,
    /** Lo más que puede tardar la consulta de la reserva para que valga. */
    val consultaInicialTopeMs: Long = 500,
    val ventanaDeContinuidadMs: Long = 500,
    val paradaMs: Long = 5_000,
)

/** Lo que el lector le pide al cliente, con el folio de esa venta. No es la historia del dinero: ésa la cuenta el motor. */
internal sealed interface AvisoDelLector {
    data object Nada : AvisoDelLector
    data class PideNip(val folio: AttemptId, val n: Int) : AvisoDelLector

    /** La sesión de chip, fuera del teclado. */
    data class NoRetiresLaTarjeta(val folio: AttemptId) : AvisoDelLector
    data class RetiraLaTarjeta(val folio: AttemptId) : AvisoDelLector

    /** La ranura ya estaba ocupada al reservar: esa venta va sólo por antena. */
    data class RetiraLaAnterior(val folio: AttemptId) : AvisoDelLector
}

/** Los dos que dicen que la ranura está ocupada: los pone [LectorPax] en un solo lugar y los quita al verla vacía. */
private fun AvisoDelLector.esDeRanura() = this is AvisoDelLector.RetiraLaTarjeta || this is AvisoDelLector.RetiraLaAnterior

/**
 * El lector sin contacto de la PAX para el motor (bloque 4-L · L-c). Prepara con el importe REAL y sondea SÓLO el lector sin
 * contacto. El kernel lee, y el adaptador entrega los tags CRUDOS: la admisión es del motor. Un solo hilo es dueño de la PAX.
 *
 * `leer` no recibe el folio (`LectorDeTarjeta`): el motor lo reserva con [reservar] ya con el turno del banco tomado (H7; la
 * lectura seca del laboratorio, con [siguienteFolio]), y ese folio es el ÚNICO dueño del lector hasta que su `leer` cierra (o
 * [soltar], si el motor no llegó a leer). Fases bajo [candado], sólo con [pasar]:
 * `APUNTADO → PREPARANDO → SONDEANDO → CERRANDO → CERRADO`, y `DETENIDA` desde cualquiera de las tres primeras. El informe sale
 * DESPUÉS de cerrar el lector y de soltar al dueño.
 *
 * Con chip (bloque 2), la reserva además consulta la ranura y prepara el contacto, en el mismo hilo ([prepararElChip]): esa tarea es
 * dueña de cerrar lo que preparó si la venta ya no sigue. El chip todavía no se sondea.
 *
 * [detener] y la cancelación de `leer` (el motor dejó de esperar) marcan al dueño. El adaptador no INICIA el sondeo de un folio
 * marcado; si ya decidió iniciarlo, ORDENA pararlo (`stopPolling` sólo en la fase `SONDEANDO`, que abarca el sondeo, el kernel y
 * la lectura de los tags). La parada se decide bajo el candado y la corre un ayudante ([paradas]), fuera de él; cada
 * orden manda la suya, por si la anterior se perdió, y el guion las espera todas antes de cerrar y de soltar al dueño, para que
 * ninguna le caiga al sondeo de otro folio. Al volver del sondeo, si ya
 * está marcado no se llama al kernel; una marca que cae después de esa revisión deja correr el kernel. La decisión final va
 * después del cierre y la marca manda sobre toda salida anterior al sondeo: un folio detenido nunca entrega una `Lectura`. Sale
 * `Cancelada`, salvo que el intento ya haya sondeado y termine sin lectura (kernel ≠ 0, sin banda,
 * error o vencido): ése sale `Cortada` o `Vencida`. Que la PAX obedezca una parada que cae justo cuando empieza a sondear se mide
 * en el aparato.
 */
internal class LectorPax(
    private val pax: Pax,
    private val red: Red,
    private val relojes: RelojesDelLector = RelojesDelLector(),
    private val ahoraMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val paradas: Executor = Executors.newSingleThreadExecutor { Thread(it, "motorlab-paradas").apply { isDaemon = true } },
) : LectorDeTarjeta {

    private enum class Fase { APUNTADO, PREPARANDO, SONDEANDO, LEYENDO, PIDE_NIP, LEIDA, CERRANDO, CERRADO, DETENIDA, CIERRE_PENDIENTE }

    /** Todo se escribe bajo [candado]; [chipArmado], además, sólo en el hilo del lector. */
    private class Turno(val folio: AttemptId) {
        var fase = Fase.APUNTADO
        var detenido = false

        /** `leer` ya tomó este turno: sólo su guion lo suelta. */
        var leyo = false

        /** La tarea de [prepararElChip] va en camino o corriendo: ella cierra lo que prepare. */
        var preparando = false

        /** El contacto quedó preparado y esta venta sigue: alguien debe cerrar la ranura. */
        var chipArmado = false

        /** La ranura estaba ocupada al reservar. */
        var ranuraConTarjeta = false

        /** Una por orden de detener mientras sondeaba: el guion las espera TODAS antes de su cierre. */
        val encargadas = mutableListOf<FutureTask<*>>()
    }

    private val candado = Any()

    /** El dueño del lector, bajo [candado]: desde [siguienteFolio] hasta que su `leer` cerró, o hasta [soltarFolio]. */
    private var turno: Turno? = null

    /** Sube cada vez que el lector queda sin dueño: [reservar] espera con él. */
    private val libre = MutableStateFlow(0L)

    /**
     * H7, bajo [candado]: los folios detenidos (su reserva ya no se confirma: CORTADA). ponytail: los últimos 16; un folio más
     * viejo ya terminó hace mucho.
     */
    private val cortados = ultimos<AttemptId, Unit>()

    /** DP5, bajo [candado]: el cierre de cada folio que ya leyó (los últimos 16, como arriba). */
    private val cierres = ultimos<AttemptId, Cierre>()

    /**
     * Un cierre que falló y que el siguiente intento reintenta antes de preparar. Sólo lo toca el hilo del lector, mientras hay un
     * dueño.
     */
    private var cierrePendiente = false

    private val hilo = Executors.newSingleThreadScheduledExecutor { Thread(it, "motorlab-lector").apply { isDaemon = true } }
    private val ultimo = MutableStateFlow<Informe?>(null)
    private val avisoVigente = MutableStateFlow<AvisoDelLector>(AvisoDelLector.Nada)
    private val folioSinChip = MutableStateFlow<AttemptId?>(null)

    /** La vuelta periódica de [vigilarLaRanura]; null = apagada. Sólo en el hilo del lector. */
    private var vigilante: ScheduledFuture<*>? = null

    /** El informe de la última lectura (o del último intento sin folio). Se compara su `folio`. */
    val informes: StateFlow<Informe?> = ultimo.asStateFlow()

    val aviso: StateFlow<AvisoDelLector> = avisoVigente.asStateFlow()

    /**
     * El folio vivo que pidió chip y quedó sólo por antena; null en cualquier otro caso. Aparte de [aviso], que se limpia a media
     * venta al sacar la tarjeta anterior: esa venta sigue sin chip.
     */
    val soloAntena: StateFlow<AttemptId?> = folioSinChip.asStateFlow()

    /**
     * Apunta el folio de la siguiente `leer` y lo hace DUEÑO del lector. Si otro folio sigue siendo dueño (esperando su `leer`
     * o leyendo), se rechaza (`false`) y nada cambia: el laboratorio cobra uno a la vez (pre-plan §5). Quien cobra lo llama DENTRO
     * de la corrutina dueña del intento, justo antes de `cobrar`.
     */
    fun siguienteFolio(folio: AttemptId): Boolean = synchronized(candado) {
        if (turno != null) return false
        turno = Turno(folio)
        true
    }

    /**
     * El motor terminó ese folio sin llamar a `leer` (no salió antes de pedir la tarjeta), o el intento abortó antes de
     * arrancar el motor: se suelta su reserva, y lo que preparó del contacto se cierra en el hilo del lector, antes de la reserva
     * siguiente. Sólo un dueño que todavía no empieza a leer, detenido o no; uno que lee se suelta solo al cerrar.
     * `false` = no había nada que soltar. Que una vista deje de escuchar el `Flow` NO es razón para llamarlo: el motor puede
     * seguir vivo y llamar a `leer` después.
     */
    fun soltarFolio(folio: AttemptId): Boolean = synchronized(candado) {
        val t = turno
        if (t == null || t.folio != folio || !t.sinLeer()) return false
        if (t.chipArmado && !t.preparando) hilo.execute { cerrarElContacto() }
        sinDueno()
        true
    }

    /**
     * [b] bajo el candado del lector y sólo si [folio] sigue siendo el dueño: el `stopPolling` de «Cancelar medición» nunca cae
     * en el sondeo de otro folio (el folio no puede cambiar de manos mientras corre). `false` = ya no era el dueño.
     */
    fun siEsDueno(folio: AttemptId, b: () -> Unit): Boolean = synchronized(candado) {
        (turno?.folio == folio).also { if (it) b() }
    }

    /**
     * T7/H7: la reserva que pide el motor con el turno del banco ya tomado. Espera a que el lector quede sin dueño (el cierre de la
     * lectura anterior); un folio ya detenido no se confirma (`false`). Si el motor deja de esperar, nada queda tomado.
     */
    override suspend fun reservar(folio: AttemptId): Boolean {
        while (true) {
            val visto = libre.value
            synchronized(candado) {
                if (folio in cortados) return false
                if (turno?.folio == folio) return true
                if (siguienteFolio(folio)) return true
            }
            libre.first { it != visto }
        }
    }

    /**
     * Bloque 2: la reserva de una venta que puede entrar por chip. Toma el turno como [reservar] y espera a [prepararElChip]. Sin
     * chip, o si no es venta, es la de siempre: ni una llamada más. `false` = esa venta ya no sigue, y no queda nada tomado.
     */
    override suspend fun reservar(folio: AttemptId, operacion: Operacion, importeCentavos: Long, chip: Boolean): Boolean {
        if (!reservar(folio)) return false
        if (!chip || operacion != Operacion.VENTA) return true
        val t = synchronized(candado) { turno?.takeIf { it.folio == folio }?.also { it.preparando = true } } ?: return false
        val lista = CompletableDeferred<Boolean>()
        hilo.execute { lista.complete(prepararElChip(t, importeCentavos)) }
        return try {
            lista.await()
        } catch (e: CancellationException) {
            soltar(folio) // dejó de esperar: nada queda tomado
            throw e
        }
    }

    /**
     * En el hilo del lector, en una sola tarea: consulta la ranura, prepara el contacto y, si la venta ya no sigue (la detuvieron o la
     * soltaron mientras tanto), cierra lo que preparó y suelta el turno. La reserva siguiente va en este mismo hilo, así que no
     * empieza hasta que ésta cerró. Nunca lanza. `false` = la venta ya no sigue.
     */
    private fun prepararElChip(t: Turno, importeCentavos: Long): Boolean {
        fun sigue() = synchronized(candado) { turno === t && !t.detenido && t.folio !in cortados }
        val contacto = if (sigue() && ranuraVacia(t)) runCatching { pax.prepararContacto(importeCentavos) } else null
        val sigue = synchronized(candado) {
            sigue().also {
                if (it) {
                    t.chipArmado = contacto?.getOrNull() == RetCode.EMV_OK
                    if (!t.chipArmado) folioSinChip.value = t.folio
                    t.preparando = false // en el mismo paso: desde aquí, lo armado lo cierra [soltarFolio] o el guion
                }
            }
        }
        if (sigue) return true
        if (contacto != null) cerrarElContacto()
        synchronized(candado) {
            t.preparando = false
            if (turno === t && t.sinLeer()) sinDueno()
        }
        return false
    }

    /** La única consulta de la reserva. Si lanza o tarda de más no se sabe: no está vacía, y tampoco se avisa nada. */
    private fun ranuraVacia(t: Turno): Boolean {
        val t0 = ahoraMs()
        val ocupada = runCatching { pax.ranuraOcupada() }.getOrNull()
        if (ocupada == null || ahoraMs() - t0 > relojes.consultaInicialTopeMs) return false
        if (ocupada) {
            synchronized(candado) { t.ranuraConTarjeta = true }
            avisarRanuraOcupada(AvisoDelLector.RetiraLaAnterior(t.folio))
        } else {
            quitarElAvisoDeRanura(avisoVigente.value)
        }
        return !ocupada
    }

    /** `icc.close`, en el hilo del lector. Si falla, la venta no cambia. */
    private fun cerrarElContacto() {
        runCatching { pax.cerrarIcc() }
    }

    /** El único que pone un aviso de ranura ocupada, siempre en el hilo del lector, y siempre con el vigilante que lo quita. */
    private fun avisarRanuraOcupada(nuevo: AvisoDelLector) {
        avisoVigente.value = nuevo
        if (vigilante != null) return
        val pausa = relojes.consultaDeRanuraMs
        vigilante = hilo.scheduleWithFixedDelay(::vigilarLaRanura, pausa, pausa, TimeUnit.MILLISECONDS)
    }

    /**
     * Una vuelta: quita el aviso al ver la ranura vacía y se apaga; si lanza, sigue. Con una lectura ya pedida no consulta (comparte
     * hilo con la antena, y la antena nunca espera a la ranura): retoma al cerrarse.
     */
    private fun vigilarLaRanura() {
        val visto = avisoVigente.value
        if (visto.esDeRanura()) {
            if (synchronized(candado) { turno?.leyo == true }) return
            if (runCatching { pax.ranuraOcupada() }.getOrDefault(true)) return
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
     * su `leer`. Idempotente.
     */
    override fun soltar(folio: AttemptId): CierreDelLector = synchronized(candado) {
        when {
            soltarFolio(folio) -> Cierre.NO_SE_ABRIO
            turno?.folio == folio -> Cierre.SIN_ACREDITAR
            else -> cierres[folio] ?: Cierre.NO_SE_ABRIO
        }
    }

    /**
     * Sin esperar: marca al dueño (ya no sondeará y, si ya leyó, no entrega la lectura, también durante el cierre); en
     * `SONDEANDO` (sondeo, kernel o tags) además encarga `stopPolling`. Si ese folio todavía no es dueño, su reserva ya no se
     * confirmará (H7). A otro folio no le hace nada.
     */
    override fun detener(folio: AttemptId) {
        val t = synchronized(candado) {
            cortados[folio] = Unit
            turno?.takeIf { it.folio == folio }
        }
        t?.let(::parar)
    }

    /** Bajo [candado]. */
    private fun sinDueno() {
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
     * Marca a [t] y, si ya sondeaba, encarga OTRA parada: la anterior pudo caer antes de que el sondeo arrancara y perderse. Se
     * registra bajo el candado (el guion la ve y la espera) y corre fuera de él. Uno detenido antes de sondear no encarga ninguna.
     * Desde `LEIDA` no hace nada. Cerrando un intento que no llegó ahí sólo marca, y la decisión final de [correr] la respeta.
     */
    private fun parar(t: Turno) {
        val parada = synchronized(candado) {
            val sondeaba = t.fase == Fase.SONDEANDO || t.encargadas.isNotEmpty()
            if (!pasar(t, ANTES_DE_LEIDA + Fase.DETENIDA, Fase.DETENIDA)) {
                if (t.fase == Fase.CERRANDO) t.detenido = true
                return
            }
            t.detenido = true
            if (sondeaba) FutureTask { pax.pararSondeo() }.also { t.encargadas += it } else null
        }
        parada?.let(paradas::execute)
    }

    override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
        val t = synchronized(candado) {
            turno?.takeIf { it.sinLeer() }?.also {
                it.leyo = true
                pasar(it, setOf(Fase.APUNTADO), Fase.PREPARANDO) // uno ya detenido sigue `DETENIDA`: prepara, no sondea y se suelta
            }
        }
        if (t == null) {
            ultimo.value = Hoja().apply { causa = Causa.SIN_FOLIO }.informe(null)
            return ResultadoDeLectura.Cancelada(Cierre.NO_SE_ABRIO)
        }
        return suspendCancellableCoroutine { c ->
            // El motor deja de esperar (su reloj de lectura o el fin de su `fondo`): igual que detener ese folio.
            c.invokeOnCancellation { parar(t) }
            hilo.execute { c.resume(correr(t, operacion, importeCentavos, espera)) }
        }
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
        var cierre = Cierre.NO_SE_ABRIO
        var fallasDelCierre: List<String> = emptyList()
        var error: String? = null

        fun informe(folio: AttemptId?) =
            Informe(folio, causa, codigo, marca, entrada, resultado, cvm, importeDelKernel, tagsPresentes, cierre, fallasDelCierre, error)
    }

    /** En el hilo del lector. Nunca lanza: pase lo que pase, el lector se cierra, el informe sale y el dueño se suelta. */
    private fun correr(t: Turno, operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
        val h = Hoja()
        val leida = try {
            intentar(t, operacion, importeCentavos, espera, h)
        } catch (e: Throwable) {
            // También un `UnsatisfiedLinkError` de las librerías de PAX. Sólo la clase: el mensaje puede traer la tarjeta.
            { c: Cierre -> ResultadoDeLectura.Cortada(SIN_CODIGO, c) }.also { h.causa = Causa.ERROR; h.error = e.javaClass.simpleName }
        }
        // Desde aquí ya no se registra otra parada. Las que haya terminan ANTES de cerrar y de soltar al dueño: en vuelo, una le
        // caería al sondeo del folio siguiente. Todas y no sólo la última: dos `detener` a la vez pueden registrarlas en un orden y
        // encargarlas en el otro. Si una falló, el cierre vuelve a parar.
        val encargadas = synchronized(candado) {
            pasar(t, ANTES_DE_LEIDA + Fase.DETENIDA, Fase.CERRANDO)
            t.encargadas.toList()
        }
        encargadas.forEach { runCatching { it.get() } }
        if (h.sondeo) cerrar(h)
        if (t.chipArmado) cerrarElContacto()
        return synchronized(candado) {
            pasar(t, setOf(Fase.CERRANDO), Fase.CERRADO)
            // La decisión final va DESPUÉS del cierre y bajo el candado que suelta al dueño: un folio detenido nunca entrega una
            // lectura, aunque el kernel haya alcanzado a leer o el detener haya llegado mientras se cerraba. Y la marca manda sobre
            // toda salida anterior al sondeo (sin red, `preparar` fallida, cierre pendiente): `Cancelada`, no `Cortada`; el
            // informe conserva su código y su cierre.
            val resultado = if (t.detenido && (h.causa == Causa.LEIDA || !h.sondeo)) {
                h.causa = Causa.DETENIDA
                ResultadoDeLectura.Cancelada(h.cierre)
            } else {
                leida(h.cierre)
            }
            cierres[t.folio] = h.cierre // DP5: lo que `soltar` de ESTE folio contestará después
            // Se suelta ANTES de publicar: quien escucha `informes` puede correr aquí mismo, en este hilo y bajo este candado
            // (reentrante), y debe encontrar libre el lector, no a un dueño que ya terminó y cuyo resultado ya se decidió.
            if (turno === t) sinDueno() // el dueño se suelta con su cierre ya resuelto
            ultimo.value = h.informe(t.folio)
            resultado
        }
    }

    /** Lo que sale del intento, todavía sin el cierre de su folio: se le pone en [correr], ya cerrado el lector. */
    private fun intentar(t: Turno, operacion: Operacion, importeCentavos: Long, espera: Long, h: Hoja): (Cierre) -> ResultadoDeLectura {
        fun sale(causa: Causa, r: (Cierre) -> ResultadoDeLectura) = r.also { h.causa = causa }
        // El laboratorio no cancela con tarjeta (pre-plan §10): una cancelación no toca la PAX.
        if (operacion != Operacion.VENTA) return sale(Causa.NO_ES_VENTA) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
        // Una espera ya agotada no llega a la PAX (tampoco al reintento del cierre pendiente): con 0 su sondeo no tiene plazo,
        // y el folio se quedaría sondeando y rechazaría a todos los siguientes. Sale `Vencida` sin abrir el lector.
        if (espera <= 0L) return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida)
        // El cierre que falló en el intento anterior se reintenta antes de preparar; si vuelve a fallar, no se prepara ni se sondea.
        if (cierrePendiente) {
            cerrar(h)
            if (h.cierre == Cierre.SIN_ACREDITAR) return sale(Causa.CIERRE_PENDIENTE) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
        }
        val preparado = pax.preparar(importeCentavos)
        if (preparado != RetCode.EMV_OK) {
            h.codigo = preparado
            return sale(Causa.PREPARACION) { ResultadoDeLectura.Cortada(preparado, it) }
        }
        // Otra vez justo antes de sondear: el motor la miró antes de la sesión, que puede tardar.
        if (!red.hayRed()) return sale(Causa.SIN_RED) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
        if (!pasar(t, setOf(Fase.PREPARANDO), Fase.SONDEANDO)) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
        h.sondeo = true
        val sondeo = pax.sondear(espera)
        // Un detener que llegó mientras sondeaba (aunque su stopPolling se haya perdido en la frontera) manda: no se llama al
        // kernel. Uno que llegue después de esta revisión lo deja correr, y lo frena la decisión final de `correr`.
        if (synchronized(candado) { t.detenido }) return sale(Causa.DETENIDA, ResultadoDeLectura::Cancelada)
        when (sondeo) {
            Sondeo.TARJETA -> Unit
            Sondeo.VENCIO -> return sale(Causa.VENCIDA, ResultadoDeLectura::Vencida)
            Sondeo.PARADO, Sondeo.OTRO -> return sale(Causa.SONDEO) { ResultadoDeLectura.Cortada(SIN_CODIGO, it) }
        }
        val k = pax.leerConElKernel()
        h.codigo = k.codigo
        // Con código ≠ 0, `ClssProcess` regresa antes de crear el kernel de ESTA tarjeta y `getTlv` le preguntaría al de la
        // anterior (`ClssProcess.java:115-119`, `:206-211`): no se leen tags. Toda venta medida trae 0 (`Perfiles.kt`).
        if (k.codigo != RetCode.EMV_OK) return sale(Causa.KERNEL) { ResultadoDeLectura.Cortada(k.codigo, it) }
        h.marca = marcaDe(k.tipo)
        h.entrada = Entrada.SIN_CONTACTO // sólo se sondea el lector sin contacto
        h.resultado = resultadoDe(k.resultado)
        h.cvm = cvmDe(k.cvm)
        val tags = leerTags(pax)
        // Una copia: `tags.keys` es una vista que retiene el mapa con los valores (la banda y el criptograma) en el informe.
        h.tagsPresentes = tags.keys.toSet()
        h.importeDelKernel = tags[0x9F02]?.toLongOrNull()
        if (0x57 !in tags) return sale(Causa.SIN_BANDA) { ResultadoDeLectura.Cortada(k.codigo, it) }
        val lectura = Lectura(h.marca, h.entrada!!, h.resultado!!, k.codigo, h.cvm!!, tags)
        return sale(Causa.LEIDA) { ResultadoDeLectura.Leida(lectura, it) }
    }

    /**
     * Cada paso con su resultado; se acredita sólo si todos salieron bien (no se copia el `cerrarLectores()` del laboratorio
     * viejo, que se tragaba los errores). Sólo se sondea el lector sin contacto: chip y banda nunca se abren. Uno que falla
     * queda pendiente para el siguiente intento.
     */
    private fun cerrar(h: Hoja) {
        h.fallasDelCierre = listOfNotNull(
            "stopPolling".takeIf { runCatching { pax.pararSondeo() }.isFailure },
            "picc.close".takeIf { runCatching { pax.cerrarPicc() }.isFailure },
        )
        h.cierre = if (h.fallasDelCierre.isEmpty()) Cierre.ACREDITADO else Cierre.SIN_ACREDITAR
        cierrePendiente = h.fallasDelCierre.isNotEmpty()
    }

    private companion object {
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

/** Crudos: sólo los que el kernel devolvió con algo, en hex mayúsculas (el formato de la admisión y del armado). */
internal fun leerTags(pax: Pax): Map<Int, String> = TAGS.mapNotNull { tag ->
    pax.tag(tag)?.takeIf { it.isNotEmpty() }?.let { valor -> tag to valor.joinToString("") { "%02X".format(it) } }
}.toMap()

internal fun marcaDe(tipo: Int?): Marca? = when (tipo) {
    KernType.KERNTYPE_VIS -> Marca.VISA
    KernType.KERNTYPE_MC -> Marca.MASTERCARD
    KernType.KERNTYPE_AE -> Marca.AMEX
    else -> null
}

internal fun resultadoDe(r: TransResultEnum?): ResultadoKernel = when (r) {
    TransResultEnum.RESULT_REQ_ONLINE -> ResultadoKernel.PIDE_BANCO
    TransResultEnum.RESULT_OFFLINE_APPROVED -> ResultadoKernel.APROBADA_SIN_BANCO
    TransResultEnum.RESULT_OFFLINE_DENIED -> ResultadoKernel.NEGADA_SIN_BANCO
    else -> ResultadoKernel.OTRO
}

internal fun cvmDe(c: CvmResultEnum?): Cvm = when (c) {
    CvmResultEnum.CVM_NO_CVM -> Cvm.SIN_CVM
    CvmResultEnum.CVM_CONSUMER_DEVICE -> Cvm.DISPOSITIVO
    CvmResultEnum.CVM_SIG -> Cvm.FIRMA
    CvmResultEnum.CVM_OFFLINE_PIN, CvmResultEnum.CVM_ONLINE_PIN, CvmResultEnum.CVM_ONLINE_PIN_SIG -> Cvm.PIN
    null -> Cvm.OTRO
}
