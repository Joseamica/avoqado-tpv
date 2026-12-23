package com.avoqado.motorlab

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.SaludDeLaLibreta
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.cobropropio.motor.crearMotorDeCobro
import com.avoqado.cobropropio.servidor.CredencialDelServidor
import com.example.clean_lib_services.shared_tools.constants.ApiConstants
import com.pax.dal.entity.ETermInfoKey
import com.pax.neptunelite.api.NeptuneLiteUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executor
import kotlin.concurrent.thread
import kotlin.time.Duration

/**
 * El dueño de todo en el proceso de la app de laboratorio (bloque 4-L · L-d1): el lector, el respondedor local y el laboratorio,
 * cuyo carril es el hilo de la pantalla. Nunca habla con un SERVIDOR de Avoqado: el motor le pregunta al respondedor de 127.0.0.1.
 */
class AppDelLaboratorio : Application() {
    internal lateinit var laboratorio: Laboratorio
        private set

    /** La medición de chip (26-nov): comparte la PAX y el folio del lector con el laboratorio. */
    internal lateinit var medidor: MedidorDeChip
        private set
    internal lateinit var lector: LectorPax
        private set
    private var vigiaCorto = false
    private lateinit var respondedor: RespondedorLocal
    private lateinit var red: RedDelLaboratorio

    /** La serie medida al arrancar (bloque P0): «midiendo…» hasta que su hilo termina. */
    @Volatile private var serie: String = "Serie del aparato: midiendo…"
    private lateinit var redDeLaCabeza: RedParaLaCabeza
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val archivo = ArchivoDeIdentidad(noBackupFilesDir)
        // Bloque P0: la serie desde el arranque en frío, sin esperar al lector ni a su `AppManager.init` (que carga los parámetros
        // EMV; el DAL no los necesita). En su propio hilo y cada vía con plazo: un DAL colgado no detiene la pantalla ni la vía
        // `Build`. El DAL directo, no `Sdk.getDal()`, que imprime la traza al fallar (`Sdk.java:40-47`): aquí sólo sale la clase.
        // Sin `READ_PHONE_STATE`: si `Build` no puede, eso es el dato.
        thread(isDaemon = true, name = "motorlab-serie") {
            serie = lineaDeLaSerie(
                listOf(
                    "DAL" to conPlazo(PLAZO_DE_SERIE_MS) {
                        NeptuneLiteUser.getInstance().getDal(this)?.sys?.termInfo?.get(ETermInfoKey.SN)
                    },
                    "Build" to conPlazo(PLAZO_DE_SERIE_MS) { Build.getSerial() },
                ),
                archivo.leer().getOrNull()?.serieFisica,
            )
        }
        respondedor = RespondedorLocal(ahora = SystemClock::elapsedRealtime) // el reloj de las notas de los folios
        red = RedDelLaboratorio(this)
        redDeLaCabeza = RedParaLaCabeza(red, SystemClock::elapsedRealtime)
        alcance.launch { while (true) { redDeLaCabeza.preguntar(); delay(1_000) } }
        val pax = PaxDeLaTerminal(this)
        val relojes = relojesDelLaboratorio(noBackupFilesDir)
        vigiaCorto = relojes != RelojesDelLector()
        lector = LectorPax(pax, red, relojes)
        medidor = MedidorDeChip(ChipDeLaTerminal(pax), lector, SystemClock::elapsedRealtime)
        val respuestaPerdida = RespuestaPerdida(
            archivo = File(noBackupFilesDir, "respuesta-perdida"),
            escribir = { Log.i("motorlab", it) },
        )
        val principal = Handler(Looper.getMainLooper())
        laboratorio = Laboratorio(
            historial = HistorialLocal(File(noBackupFilesDir, "historial")),
            lector = lector,
            archivo = archivo,
            fabrica = fabricaDelLaboratorio(
                this, lector, red, "http://127.0.0.1:${respondedor.puerto}/",
                compuertaDelLaboratorio(
                    bandera = {
                        detieneEn(
                            File(noBackupFilesDir, "compuertas"), it,
                            escribir = { Log.i("motorlab", it) },
                        )
                    },
                    escribir = { Log.i("motorlab", it) },
                    dormir = Thread::sleep,
                ),
                // `laboratorio` nace después de esta fábrica: sólo se usa al llegar una respuesta.
                formaDelSobre = { folio, forma -> laboratorio.nota(folio, "Sobre: $forma") },
                perderLaRespuesta = respuestaPerdida::consumir,
            ),
            lecturaSeca = { leerEnSeco(lector) },
            alcance = alcance,
            carril = Executor { principal.post(it) },
            ahora = SystemClock::elapsedRealtime,
        )
        laboratorio.arrancar()
    }

    /** Si el respondedor está mudo: el botón «Servidor mudo» lo lee al crearse la pantalla. */
    internal val mudo: Boolean get() = respondedor.mudo

    /** El botón «Servidor mudo» (bloque P0): lo prende o lo apaga y da el estado nuevo. */
    internal fun alternarMudo(): Boolean = (!respondedor.mudo).also { respondedor.mudo = it }

    /**
     * Lo del proceso para la cabeza de la pantalla: con el mudo, «(mudo)» y la retención en ms del mismo reloj de los folios; y
     * debajo, la serie medida al arrancar y lo del lector ([textoDelLector]).
     */
    internal fun cabecera(): String =
        "Proceso ${Process.myPid()} · red: ${redDeLaCabeza.texto()} · Respondedor 127.0.0.1: ${respondedor.resumen()}" +
            (if (respondedor.mudo) " (mudo)" else "") + (respondedor.retencion()?.let { " · $it" } ?: "") + "\n" + serie + "\n" +
            textoDelLector(lector.aviso.value, lector.soloAntena.value != null, lector.colgado(), vigiaCorto)
}

/**
 * El vigía corto: con el archivo `no_backup/vigia-corto` al arrancar, TODA llamada del lector que pase de 300 ms (a la PAX, o la consulta
 * de la red) lo deja colgado.
 * Para ver en el aparato un lector colgado sin esperar 20 s. Como `compuertas`, sólo vive en `:motorlab`.
 */
internal fun relojesDelLaboratorio(carpeta: File): RelojesDelLector =
    if (File(carpeta, "vigia-corto").exists()) RelojesDelLector(tramoDelKernelMs = 300, nipMs = 300) else RelojesDelLector()

private const val IMPORTE = 2_550L // $25.50: distinto de $1 y dentro del tope de la tarjeta del laboratorio ($100)
private const val ESPERA = 30_000L // la misma espera de lectura que el motor
internal const val PLAZO_DE_SERIE_MS = 3_000L // por vía de la serie y para la red: lo que pase de esto sale «ilegible (SinRespuesta)»

/** La lectura seca de L-c, tal cual: no cobra; sólo lo permitido del informe. */
private suspend fun leerEnSeco(lector: LectorPax): String {
    val folio = AttemptId.nuevo()
    if (!lector.siguienteFolio(folio)) return "El lector tiene otro dueño: espera a que termine."
    val resultado = lector.leer(Operacion.VENTA, IMPORTE, ESPERA)
    return describir(resultado, lector.informes.value?.takeIf { it.folio == folio })
}

/**
 * La lectura seca con chip (bloque 2, 2a): el camino entero del lector, de la reserva a la segunda generación, sin el motor y sin
 * mandarle nada a Blumon. [folio] ya es nuevo. Con un chip leído, tras [esperaDelBancoMs] le deja al lector la respuesta inventada de
 * [cierre], espera su evidencia, la enseña y avisa que ya la guardó. Si el lector se cuelga no hay informe: lo dice el texto.
 */
internal suspend fun leerEnSecoConChip(
    lector: LectorPax,
    folio: AttemptId,
    cierre: ModoDeCierre,
    esperaDelBancoMs: Long,
    plazoDeLaEvidenciaMs: Long = 20_000,
): String {
    if (!lector.siguienteFolio(folio)) return "El lector está ocupado o colgado"
    try {
        if (!lector.reservar(folio, Operacion.VENTA, IMPORTE, chip = true)) {
            return if (lector.colgado()) "Colgado al reservar: $NO_REGRESO" else "Cancelada antes de leer"
        }
        val r = lector.leer(Operacion.VENTA, IMPORTE, ESPERA)
        val conChip = r !is ResultadoDeLectura.Colgada && lector.sesionDeChip(folio)
        if (conChip && r is ResultadoDeLectura.Leida) {
            delay(esperaDelBancoMs)
            lector.dejar(folio, respuestaDeLaSeca(cierre))
        }
        // También un chip que no llegó a pedir el banco deja la suya (sin nada adentro): si no se toma, se queda en memoria.
        // ponytail: una evidencia que llega después del plazo sin colgarse se queda en memoria sin confirmar; sólo pasa en el laboratorio.
        val capturada = if (conChip) lector.evidencia(folio, plazoDeLaEvidenciaMs) else null
        if (capturada != null) lector.evidenciaGuardada(folio)
        return "Con chip · cierre: ${cierre.texto} · espera del banco: $esperaDelBancoMs ms\n" +
            describir(r, lector.informes.value?.takeIf { it.folio == folio }) +
            if (conChip && capturada == null) {
                "\nSin evidencia en $plazoDeLaEvidenciaMs ms" + if (lector.colgado()) ": se colgó después de leer; $NO_REGRESO" else ""
            } else {
                ""
            }
    } finally {
        lector.soltar(folio) // si ya leyó, no hace nada
    }
}

private const val NO_REGRESO = "una llamada del lector no regresó; cierra y abre la app"

private fun respuestaDeLaSeca(cierre: ModoDeCierre): RespuestaDelBanco = when (cierre) {
    ModoDeCierre.BANCO_NO_CONTESTO -> RespuestaDelBanco.SinRespuesta
    ModoDeCierre.APROBADO_DE_MENTIRA -> RespuestaDelBanco.Aprobada(Presente("00"), Presente("000000"), Presente(ARPC_DE_MENTIRA))
    ModoDeCierre.RECHAZO_DE_MENTIRA -> RespuestaDelBanco.Rechazada(Presente("05"))
}

/** Sólo lo permitido: el resultado, la causa, lo que dijo el kernel, el 9F02, QUÉ tags vinieron, cómo quedó el lector y, con chip, sus tiempos y su evidencia. */
internal fun describir(r: ResultadoDeLectura, i: Informe?): String = buildString {
    appendLine("Lectura seca de \$25.50 (no cobra)")
    appendLine(
        "Resultado: " + when (r) {
            is ResultadoDeLectura.Leida -> "Leída"
            is ResultadoDeLectura.Cortada -> "Cortada (código ${r.codigoKernel}" + (r.causa?.let { " · $it" } ?: "") + ")"
            is ResultadoDeLectura.Vencida -> "Vencida"
            is ResultadoDeLectura.Cancelada -> "Cancelada"
            is ResultadoDeLectura.Colgada -> "Colgada: $NO_REGRESO"
        },
    )
    if (i == null) {
        append("Sin informe del lector")
        return@buildString
    }
    appendLine("Causa: ${i.causa} · código: ${i.codigo ?: "—"}")
    // Sin entrada (nadie acercó la tarjeta) no se menciona, como en los folios (`textoDelInforme`).
    appendLine(
        "Marca: ${i.marca ?: "—"}" + (i.entrada?.let { " · Entrada: $it" } ?: "") +
            " · kernel: ${i.resultado ?: "—"} · CVM: ${i.cvm ?: "—"}",
    )
    appendLine("9F02: ${i.importeDelKernel ?: "—"} (pedido $IMPORTE): " + if (i.importeDelKernel == IMPORTE) "coincide" else "NO coincide")
    appendLine("Tags que vinieron: " + i.tagsPresentes.sorted().joinToString(" ") { "%X".format(it) })
    appendLine(
        when (i.cierre) {
            Cierre.NO_SE_ABRIO -> "Este intento no abrió el lector"
            Cierre.ACREDITADO -> "Lector cerrado"
            Cierre.SIN_ACREDITAR -> "Cierre del lector sin acreditar: " + i.fallasDelCierre.joinToString()
        },
    )
    i.error?.let { appendLine("Error: $it") }
    i.evidencia?.let { appendLine("Evidencia: $it") }
    i.tiempos?.let { appendLine(textoDeLosTiempos(it)) }
}

/**
 * Task 10 (C4, §8.4): abre UNA libreta, con la [compuerta], ANTES de armar el motor, y la MISMA va al motor y al visor: lo que la
 * PAX corta en una compuerta es la escritura del motor. Bloque 2 (2b): abre el chip, así que también alista el lector
 * ([LectorPax.alistar]), y [formaDelSobre] y [perderLaRespuesta] van tal cual al motor. [abrir] sólo lo cambia la prueba.
 */
internal fun fabricaDelLaboratorio(
    context: Context,
    lector: LectorPax,
    red: Red,
    urlDelServidor: String,
    compuerta: (Compuerta, String) -> Unit,
    formaDelSobre: ((AttemptId, String) -> Unit)? = null,
    perderLaRespuesta: (() -> Boolean)? = null,
    abrir: (Context, String, (Compuerta, String) -> Unit) -> Libreta = { c, nombre, k -> Libreta.abrir(c, nombre, k) },
): (Identidad) -> Pair<Motor, Filas> = { identidad ->
    val libreta = abrir(context, "cobro_propio.db", compuerta)
    val motor = crearMotorDeCobro(
        context = context, identidad = identidad, lector = lector, red = red,
        credencialBlumon = CredencialDelCliente(ApiConstants.USER_NAME_CORE, ApiConstants.USER_PASSWORD_CORE),
        urlDelServidor = urlDelServidor, credencialDelServidor = SinServidorDeAvoqado,
        pinDelServidor = null, llaveDeHuellas = llaveDeHuellas(context.noBackupFilesDir), libreta = libreta,
        abrirChipMastercard = true,
        formaDelSobre = formaDelSobre,
        perderLaRespuesta = perderLaRespuesta,
    )
    lector.alistar()
    MotorDelProceso(motor) to FilasDeLaLibreta(libreta)
}

private class MotorDelProceso(private val m: MotorDeCobro) : Motor {
    // El laboratorio decide «Cancelar antes del motor» en su carril (nunca vence el toque): el CAS del motor siempre entra.
    override fun cobrar(s: SolicitudDeVenta): Flow<EventoDeCobro> = m.cobrar(s, Toque(s.id, s.tocadoEn))
    override suspend fun cortar(s: SolicitudDeVenta): ResultadoDelCorte = m.cortar(s)
    override suspend fun recuperar(): List<AttemptId> = m.recuperar()
    override val resolucionesTardias: SharedFlow<Pair<AttemptId, EventoDeCobro>> get() = m.resolucionesTardias
}

/** La libreta del motor, sólo para leer: el mismo objeto que recibió el motor ([fabricaDelLaboratorio]). */
private class FilasDeLaLibreta(private val l: Libreta) : Filas {
    override fun buscar(folio: AttemptId): IntentoEntity? = l.buscar(folio)
    override fun salud(): SaludDeLaLibreta = l.salud()
}

/** El laboratorio no tiene SERVIDOR (Ruling 4). */
private object SinServidorDeAvoqado : CredencialDelServidor {
    override fun vigente(): String = "laboratorio"
    override suspend fun renovar(rechazado: String, espera: Duration): String? = null
}
