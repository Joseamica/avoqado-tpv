package com.jaac.avoqado_tpv.features.timeclock.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.firebase.UnreadablePhotoException
import com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.dao.dejaSinSaberLaAsistencia
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.location.LocationResult
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.ConnectivityObserver
import com.jaac.avoqado_tpv.core.util.NetworkStatus
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadasPendientesDao
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import com.jaac.avoqado_tpv.features.timeclock.data.local.SALIDA
import com.jaac.avoqado_tpv.features.timeclock.data.remote.ChecadaDto
import com.jaac.avoqado_tpv.features.timeclock.data.remote.ChecadorApi
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Qué significa lo que contestó el SERVIDOR a una checada. */
internal sealed interface RespuestaDeChecada {
    /**
     * [hora]: la que quedó en Avoqado; la del toque pudo salir de un reloj corrido. [yaTerminada]: ya tenía esa entrada y su turno ya acabó.
     * [salidaNoUsada]: la salida llegó a un turno que ya estaba cerrado a esa [hora] y no lo cambió; quedó anotada para el gerente.
     */
    data class Subio(val timeEntryId: String, val hora: Instant? = null, val yaTerminada: Boolean = false, val salidaNoUsada: Boolean = false) : RespuestaDeChecada

    /**
     * La rechazó. [definitivo]: no se arregla sola. Si no, otra checada puede venir en camino y se reintenta [PLAZO_DE_UN_CHOQUE_MS]. [timeEntryId]: el
     * turno del que habla, si lo dice.
     */
    data class Rechazada(val codigo: String, val mensaje: String, val definitivo: Boolean, val timeEntryId: String? = null) : RespuestaDeChecada

    /** Nadie contestó, o contestó algo que no dice qué pasó con ella (un 5xx, un portal). Se reintenta sin límite. */
    data class SinSaber(val codigo: String) : RespuestaDeChecada
}

/** Cómo quedó lo que alguien acaba de checar. */
sealed interface Checada {
    data object Registrada : Checada

    /** Está en la terminal y sube sola: el SERVIDOR todavía no la confirma. */
    data class Guardada(val sinRed: Boolean) : Checada

    /** El SERVIDOR no la aceptó, o llegó a un turno ya cerrado. Sigue en la fila hasta que su persona lo lea ([ColaDeChecadas.quitar]). */
    data class ConAviso(val aviso: AvisoDeChecada) : Checada
}

data class AvisoDeChecada(val llave: String, val texto: String)

/** Lo que la terminal sabe del turno de una persona. */
data class Asistencia(
    val turno: TimeEntry?,
    /** El SERVIDOR no contestó: [turno] es lo último que supo esta terminal. */
    val sinConexion: Boolean = false,
    /** Sin conexión, el que se dio por acabado sin que nadie marcara su salida ([turnoAcabado]): ya no cuenta como abierto, pero es el que cierra «Marcar salida». */
    val sinSalida: TimeEntry? = null,
    /** Algo suyo sigue guardado aquí y sube solo. Con [sinSalida] no se dice: lo que le falta es marcar su salida. */
    val porEnviar: Boolean = false,
    val aviso: AvisoDeChecada? = null,
    val error: Throwable? = null,
) {
    /** Hay algo de esa persona que enseñar aunque el negocio no pida la entrada. */
    val tieneTurno get() = turno != null || sinSalida != null
}

/** Un turno que nadie cerró tarda hasta 36 h en cerrarse solo: pasado esto, lo que sigue chocando lo ve su persona. */
internal const val PLAZO_DE_UN_CHOQUE_MS = 48 * 3_600_000L

/** Lo más que la persona espera antes de leer que se guardó en la terminal. */
internal const val PLAZO_ENFRENTE_MS = 12_000L

/** Una foto que no sube en todo este rato no detiene más a su checada. */
internal const val PLAZO_DE_LAS_FOTOS_MS = 24 * 3_600_000L

private const val ESPERA_MAXIMA_MS = 15 * 60_000L
private const val PULSO_MS = 60_000L
private const val TOPE_FOTO_MS = 90_000L
private const val TOPE_UBICACION_MS = 45_000L
private const val LOCAL = "local:"
private const val SALIDA_NO_USADA = "SALIDA_NO_USADA"
private val MEXICANO = Locale("es", "MX")

val HORA_DE_LA_CHECADA: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", MEXICANO)
private val DIA: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", MEXICANO)

/** «las 6:05 p. m.», «la 1:05 p. m.»: ya trae su punto, así que al final de una frase no lleva otro. */
fun LocalDateTime.laHora(): String = (if (hour % 12 == 1) "la " else "las ") + format(HORA_DE_LA_CHECADA)

/** «28 dic a las 6:05 p. m.» */
fun LocalDateTime.elDiaYLaHora(): String = "${format(DIA)} a ${laHora()}"

/** Los rechazos que no se arreglan solos, los mismos que el POS. Los demás con código se reintentan: otra checada puede venir en camino. */
private val DEFINITIVOS = setOf(
    "HORA_FUERA_DE_RANGO", "PERSONA_DADA_DE_BAJA", "FIRMA_INVALIDA", "ATTENDANCE_DISABLED", "SALIDA_ANTES_DE_ENTRADA", "LLAVE_REUSADA",
    "YA_TIENE_SALIDA", "SALIDA_SE_ENCIMA", "ENTRADA_REPETIDA",
)

/** Contestaron, pero no sobre la checada: hay que actualizar la app, o van muchas peticiones. */
private val NO_HABLAN_DE_ELLA = setOf(426, 429)

private fun JsonObject.dato(llave: String) = get(llave)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
private fun JsonObject.texto(llave: String): String? = dato(llave)?.asString?.takeIf { it.isNotBlank() }

internal fun leerRespuestaDeChecada(status: Int, cuerpo: String): RespuestaDeChecada {
    val json = runCatching { JsonParser.parseString(cuerpo) as? JsonObject }.getOrNull()
    if (status in 200..299) {
        // Un 2xx sin la checada no confirma nada: es el portal del WiFi o un proxy.
        val turno = json?.texto("timeEntryId") ?: return RespuestaDeChecada.SinSaber("SIN_CONFIRMACION")
        val hora = json.texto("hora")?.let { runCatching { Instant.parse(it) }.getOrNull() }
        return RespuestaDeChecada.Subio(
            turno,
            hora = hora,
            yaTerminada = json.dato("yaTerminada")?.asBoolean == true,
            salidaNoUsada = hora != null && json.dato("salidaNoUsada")?.asBoolean == true,
        )
    }
    val codigo = json?.texto("code")
    val mensaje = json?.texto("message")
    val esDeForma = codigo == null && status == 400 && mensaje != null
    if (status !in 400..499 || status in NO_HABLAN_DE_ELLA || codigo == "CHECADA_EN_PROCESO" || (codigo == null && !esDeForma)) {
        return RespuestaDeChecada.SinSaber(codigo ?: "HTTP_$status")
    }
    return RespuestaDeChecada.Rechazada(
        codigo = codigo ?: "HTTP_$status",
        mensaje = mensaje ?: "Avoqado no la aceptó.",
        definitivo = esDeForma || codigo in DEFINITIVOS,
        timeEntryId = (json?.get("details") as? JsonObject)?.texto("timeEntryId"),
    )
}

/** 30 s, 1 min, 2 min… hasta 15 min. */
private fun esperaAntesDeReintentar(intentos: Int): Long = minOf(30_000L shl (intentos - 1).coerceIn(0, 10), ESPERA_MAXIMA_MS)

/** Las que el SERVIDOR ya rechazó y las que hablan de una de ésas: no detienen a las demás. */
private fun atoradas(filas: List<ChecadaPendienteEntity>): Set<String> = buildSet {
    for (f in filas) if (f.primerChoqueEn != null || f.soloNombraA(this)) add(f.llave)
}

private val ChecadaPendienteEntity.deQuien get() = "$venueId|$staffId"

/** No sabe de otro turno que del de una de esas entradas: sin ella no hay a quién cerrar. */
private fun ChecadaPendienteEntity.soloNombraA(entradas: Set<String>) = timeEntryId == null && llaveEntrada in entradas

/**
 * Qué fila sigue de UNA persona, en el orden en que tocó: null si hay que esperar. Una sin respuesta detiene a las suyas (el orden es la
 * historia de su turno); una que ya chocó, sólo a las que no nombran otro turno. [ubicando]: todavía se busca dónde está la terminal.
 */
internal fun siguienteEnSubir(filas: List<ChecadaPendienteEntity>, ahora: Long, ubicando: Set<String> = emptySet()): ChecadaPendienteEntity? {
    val atoradas = atoradas(filas)
    for (f in filas) {
        if (f.soloNombraA(atoradas)) continue
        // Una espera que apunta más lejos que la máxima se anotó con el reloj adelantado, y ya lo corrigieron.
        if (f.llave !in ubicando && f.proximoIntentoEn !in ahora + 1..ahora + ESPERA_MAXIMA_MS) return f
        if (f.llave !in atoradas) return null
    }
    return null
}

/**
 * Sin internet nadie avisa que un turno se cerró: pasadas las 4:00 a. m. siguientes, y nunca antes de 12 h, se da por acabado y la persona puede
 * marcar su entrada. Igual que el POS.
 */
internal fun turnoAcabado(entrada: LocalDateTime, ahora: LocalDateTime): Boolean {
    val corte = entrada.toLocalDate().atTime(4, 0).let { if (it.isAfter(entrada)) it else it.plusDays(1) }
    return !ahora.isBefore(maxOf(corte, entrada.plusHours(12)))
}

/**
 * La fila de checadas de la terminal (hz:47a60776:D2), copiada de la del POS (`ColaDeChecadas` de avoqado-android): guarda cada una ANTES de
 * tocar la red y la sube, en orden por persona.
 *
 * - Vive con el PROCESO, no con la sesión: la firma de cada fila dice de quién es, así que sube con cualquiera adentro o con nadie.
 * - Una persona no espera a otra.
 * - Lo que el SERVIDOR no acepta se le dice a su persona en Inicio.
 * - Es la única que sabe qué turno hay ([asistencia]) y la única que escribe lo que la terminal recuerda.
 */
@Singleton
class ColaDeChecadas @Inject constructor(
    private val dao: ChecadasPendientesDao,
    private val api: ChecadorApi,
    private val subidor: VerificationUploadManager,
    private val recuerdo: CachedTimeEntryDao,
    private val red: ConnectivityObserver,
    private val conexion: ConnectionStateManager,
    private val secureStorage: SecureStorage,
    @ApplicationContext private val context: Context,
) {
    internal var reloj: () -> Long = System::currentTimeMillis
    internal var monotono: () -> Long = SystemClock::elapsedRealtime

    /** `BOOT_COUNT`: si cambia antes de subir, el reloj monótono ya no mide cuánto esperó. */
    internal var arranque: () -> Int? = {
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrNull()?.takeIf { it >= 0 }
    }

    /** Más largo que la pantalla del checador: salirse no detiene lo que va en camino. */
    internal var alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val arrancada = AtomicBoolean()
    private val candados = ConcurrentHashMap<String, Mutex>()

    /** Quien está enfrente de cada checada. El que la saca de aquí le contesta, siempre: `null` = todavía no se sabe, sube sola. */
    private val esperando = ConcurrentHashMap<String, CompletableDeferred<Checada?>>()

    /** Lo último que tocó cada quien, si fue una entrada y ya subió: su llave y su turno. Mientras siga por subir, lo dice su fila. */
    private val ultimaSubida = HashMap<String, Pair<String, String>>()

    /** Leer y escribir lo que la terminal recuerda, junto con su fila: de uno en uno. */
    private val memoria = Mutex()
    @Volatile private var confirmadas = 0

    /** Inicio y el vigía preguntan cada quien por su lado: la respuesta de quien preguntó antes no tapa la de quien preguntó después. */
    private val lecturas = AtomicLong()
    private val ultimaRecordada = ConcurrentHashMap<String, Long>()

    /** Sólo en memoria: si la app muere buscando la ubicación, la checada sale sin ella. */
    private val ubicando: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _cambios = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Una subió, la rechazaron o la quitaron: Inicio vuelve a leer. */
    val cambios = _cambios.asSharedFlow()

    private val carpeta get() = File(context.filesDir, "checadas")

    /** Desde el arranque del proceso: sube al volver la red, cuando Avoqado vuelve a contestar (la red puede volver antes que él) y cada minuto. */
    fun start() {
        if (!arrancada.compareAndSet(false, true)) return
        alcance.launch { seguro { barrerFotosSinDueno() } }
        alcance.launch {
            val contesta = conexion.connectionState.map { it.isFullyConnected }.distinctUntilChanged().drop(1)
            seguro { merge(red.observe().map { it == NetworkStatus.Available }, contesta).collect { if (it) seguro { dao.soltarEsperas(); subirTodo() } } }
        }
        alcance.launch {
            while (isActive) {
                delay(PULSO_MS)
                seguro { subirTodo() }
            }
        }
    }

    /**
     * Lo que alguien acaba de tocar. Primero al disco, con sus fotos (si no se puede, lanza y no manda nada), y luego a la red, con la persona
     * esperando a lo más [PLAZO_ENFRENTE_MS]. [ubicacion]: dónde está la terminal; sin señal tarda hasta 45 s, así que se busca con la checada ya
     * a salvo, y sin internet no se le espera.
     */
    suspend fun checar(nueva: ChecadaPendienteEntity, ubicacion: (suspend () -> LocationResult?)? = null): Checada {
        val espera = CompletableDeferred<Checada?>()
        withContext(NonCancellable) { // salirse a medio guardar no la deja sin quien la mande
            val fila = nueva.copy(
                ocurrioAt = reloj(), relojMonotono = monotono(), arranque = arranque(),
                fotoPersona = nueva.fotoPersona?.let { guardarFoto(it, "${nueva.llave}_persona.jpg") },
                fotoLugar = nueva.fotoLugar?.let { guardarFoto(it, "${nueva.llave}_lugar.jpg") },
            )
            if (ubicacion != null) ubicando += fila.llave
            esperando[fila.llave] = espera // antes que la fila: en cuanto se guarda, el pulso la puede mandar
            try {
                memoria.withLock {
                    val suya = if (fila.tipo == SALIDA) entradaDeAntes(fila) else null
                    // Si esa entrada subió con «¿Registrar tu salida?» abierta, se guarda ya con su turno, como las salidas que esperaban por ella.
                    dao.guardar(fila.copy(llaveEntrada = suya, entradaId = ultimaSubida[fila.deQuien]?.takeIf { it.first == suya }?.second))
                    ultimaSubida -= fila.deQuien
                }
            } catch (e: Exception) {
                esperando -= fila.llave
                ubicando -= fila.llave
                borrarFotos(fila)
                throw e
            }
            alcance.launch {
                try {
                    if (ubicacion != null) seguro { ubicar(fila.llave, ubicacion) }
                    ubicando -= fila.llave
                    seguro { subirYa(fila.staffId) }
                } finally {
                    esperando.remove(fila.llave)?.complete(null) // no le tocó: espera detrás de otra suya
                }
            }
        }
        val sinRed = red.getCurrentNetworkStatus() == NetworkStatus.Unavailable
        val tardaria = ubicacion != null || nueva.fotoPersona != null || nueva.fotoLugar != null
        var yaLeContestan = false
        val quedo = try {
            withTimeoutOrNull(if (sinRed && tardaria) 0 else PLAZO_ENFRENTE_MS) { espera.await() }
        } finally {
            yaLeContestan = esperando.remove(nueva.llave) == null // si no, ya no hay nadie enfrente
        }
        return quedo ?: (if (yaLeContestan) espera.await() else null)
            ?: if (runCatching { dao.porLlave(nueva.llave) == null }.getOrDefault(false)) Checada.Registrada // la encontró la lista ([yaLasTiene])
            else Checada.Guardada(sinRed)
    }

    /** Lo último que tocó aquí la persona de [f] y sigue por subir. Lo que le rechazaron no cuenta: es como si no lo hubiera tocado. */
    private suspend fun ultimaPorSubir(f: ChecadaPendienteEntity) = dao.pendientesDe(f.staffId).lastOrNull { it.venueId == f.venueId }

    /** La entrada que tocó aquí justo antes de esa salida. Si ya subió y la pantalla no enseñaba ningún turno, el suyo ya terminó. */
    private suspend fun entradaDeAntes(salida: ChecadaPendienteEntity): String? {
        ultimaSubida[salida.deQuien]?.let { (llave) -> return llave.takeIf { salida.timeEntryId != null || salida.llaveEntrada != null } }
        return ultimaPorSubir(salida)?.takeIf { it.tipo == ENTRADA && it.entradaId == null }?.llave
            ?: salida.llaveEntrada?.takeIf { dao.porLlave(it)?.porRevisar != true }
    }

    /** El SERVIDOR ya tiene esa entrada: su turno es [timeEntryId]. */
    private suspend fun yaSubio(entrada: ChecadaPendienteEntity, timeEntryId: String) {
        if (ultimaPorSubir(entrada)?.llave == entrada.llave) ultimaSubida[entrada.deQuien] = entrada.llave to timeEntryId
        dao.ponerTurno(entrada.llave, timeEntryId)
        dao.lasDeAntesYaAcabaron(entrada.llave, entrada.venueId, entrada.staffId, timeEntryId)
    }

    /**
     * El turno de [staffId]: lo que contesta el SERVIDOR ([leer]) o, si no contestó, lo último que supo esta terminal, más lo que esa persona
     * checó aquí y sigue por subir. Una lectura que se cruzó con una checada recién confirmada es de antes de ella: se repite.
     */
    suspend fun asistencia(venueId: String, staffId: String, leer: suspend () -> Result<List<TimeEntry>>): Asistencia {
        while (true) {
            val antes = confirmadas
            val esta = lecturas.incrementAndGet()
            val leido = leer()
            memoria.withLock {
                if (leido.isFailure || antes == confirmadas) {
                    val error = leido.exceptionOrNull()
                    val sinConexion = error.dejaSinSaberLaAsistencia
                    val base = when {
                        error == null && esta > (ultimaRecordada["$venueId|$staffId"] ?: 0) -> {
                            val turnos = leido.getOrThrow()
                            ultimaRecordada["$venueId|$staffId"] = esta
                            turnos.firstOrNull { it.isClockedIn }.also {
                                seguro {
                                    // El turno que recordaba ya acabó (su salida subió desde otro aparato): la entrada que chocaba con él ya cabe,
                                    // y no espera su reintento con las ventas apagadas. Una sola vez: después de esto ya no recuerda ninguno.
                                    val acabo = it == null && loRecordado(venueId, staffId) != null
                                    recordar(venueId, staffId, it)
                                    yaLasTiene(staffId, turnos)
                                    if (acabo) alcance.launch { seguro { subirYa(staffId) } }
                                }
                            }
                        }
                        error == null -> loRecordado(venueId, staffId)
                        sinConexion -> loRecordado(venueId, staffId)
                        else -> null
                    }
                    return conLoGuardado(venueId, staffId, base, sinConexion).copy(error = error)
                }
            }
        }
    }

    /** Lo que esta terminal sabe del turno de [staffId], sin preguntarle a nadie. [sinConexion]: lo que decía la tarjeta. */
    suspend fun loQueSabe(venueId: String, staffId: String, sinConexion: Boolean): Asistencia =
        memoria.withLock { conLoGuardado(venueId, staffId, loRecordado(venueId, staffId), sinConexion) }

    /** Las entradas que se quedaron sin respuesta pero ya abrieron uno de esos [turnos]: ya subieron, y manda lo que diga el SERVIDOR de ellos. */
    private suspend fun yaLasTiene(staffId: String, turnos: List<TimeEntry>) {
        for (f in dao.pendientesDe(staffId)) {
            val suyo = turnos.firstOrNull { it.llaveEntrada == f.llave } ?: continue
            yaSubio(f, suyo.id)
            confirmadas++
            soltar(f)
        }
    }

    /** [base] más lo que esa persona checó aquí y sigue por subir. */
    private suspend fun conLoGuardado(venueId: String, staffId: String, base: TimeEntry?, sinConexion: Boolean): Asistencia {
        val filas = dao.pendientesDe(staffId)
        val atoradas = atoradas(filas)
        // Una entrada que chocó puede no existir. Una salida sí cuenta siempre: quien ya la marcó no la marca otra vez, más tarde.
        val suyas = filas.filter { it.venueId == venueId && (it.tipo == SALIDA || it.llave !in atoradas) }
        // Manda lo último que tocó: una entrada anterior a su salida ya no se arma.
        val turno = suyas.filterIndexed { i, f -> f.tipo == SALIDA || i == suyas.lastIndex }.fold(base, ::trasChecar)
        val acabado = turno != null && sinConexion && turnoAcabado(turno.clockInTime, ahoraLocal())
        return Asistencia(
            turno = turno.takeUnless { acabado },
            sinConexion = sinConexion,
            sinSalida = turno.takeIf { acabado },
            porEnviar = suyas.isNotEmpty() && !acabado,
            aviso = dao.avisoDe(venueId, staffId)?.let(::aviso),
        )
    }

    /** Fuera de la terminal: su persona ya leyó qué pasó con ella. */
    fun quitar(llave: String) {
        alcance.launch {
            seguro { dao.porLlave(llave)?.let { soltar(it) } }
            _cambios.tryEmit(Unit)
        }
    }

    // -- Subir --

    private fun candado(staffId: String) = candados.getOrPut(staffId) { Mutex() }

    private suspend fun subirTodo() {
        for (staffId in dao.personasConPendientes()) seguro { subirLoDe(staffId) }
    }

    /** Sin esperar su reintento. Si una va en camino, cuando ya se sepa cómo le fue: su rechazo volvía a poner la espera que se soltaba aquí. */
    private suspend fun subirYa(staffId: String) {
        candado(staffId).withLock { dao.soltarEsperasDe(staffId) }
        subirLoDe(staffId)
    }

    private suspend fun subirLoDe(staffId: String) = candado(staffId).withLock {
        while (true) {
            val fila = siguienteEnSubir(dao.pendientesDe(staffId), reloj(), ubicando) ?: break
            val antes = confirmadas
            val r = enviar(fila)
            val enfrente = esperando.remove(fila.llave) // desde aquí la persona aguarda a que esto quede escrito, aunque venzan sus 12 s
            var quedo: Checada? = null
            try {
                quedo = anotar(fila, r, conPersona = enfrente != null, antes)
            } finally {
                enfrente?.complete(quedo)
            }
        }
    }

    private suspend fun enviar(f: ChecadaPendienteEntity): RespuestaDeChecada {
        val esEntrada = f.tipo == ENTRADA
        val persona: String?
        val lugar: String?
        try {
            persona = f.fotoPersonaUrl ?: subirFoto(f, f.fotoPersona, "clockin")?.also { dao.fotoPersonaSubida(f.llave, it) }
            lugar = f.fotoLugarUrl ?: subirFoto(f, f.fotoLugar, if (esEntrada) "facade" else "deposit")?.also { dao.fotoLugarSubida(f.llave, it) }
        } catch (e: IOException) {
            return RespuestaDeChecada.SinSaber("FOTO_SIN_SUBIR")
        }
        val dto = ChecadaDto(
            tipo = f.tipo, llave = f.llave, firma = f.firma, ocurrioAt = Instant.ofEpochMilli(f.ocurrioAt).toString(), edadMs = edad(f),
            timeEntryId = f.timeEntryId, llaveEntrada = f.llaveEntrada.takeIf { f.timeEntryId == null },
            entradaDeAntes = f.llaveEntrada.takeIf { f.timeEntryId != null },
            entradasSinConfirmar = if (esEntrada) null else dao.entradasSinConfirmar(f.llave, f.venueId, f.staffId).ifEmpty { null },
            latitude = f.latitude, longitude = f.longitude, accuracy = f.accuracy,
            checkInPhotoUrl = persona.takeIf { esEntrada }, facadePhotoUrl = lugar.takeIf { esEntrada },
            checkOutPhotoUrl = persona.takeUnless { esEntrada }, depositPhotoUrl = lugar.takeUnless { esEntrada },
            skipReason = f.motivoSinFoto,
        )
        return try {
            val r = api.registrar(f.venueId, dto)
            leerRespuestaDeChecada(r.code(), (r.body() ?: r.errorBody())?.use { it.string() }.orEmpty())
        } catch (e: IOException) {
            Timber.w("⏰ Checada sin respuesta: ${e.javaClass.simpleName}")
            RespuestaDeChecada.SinSaber("HTTP_0")
        }
    }

    /** `null` = sale sin ella: no hay, no se puede leer o lleva un día sin subir. Lanza [IOException] si hay que intentarlo después. */
    private suspend fun subirFoto(f: ChecadaPendienteEntity, ruta: String?, clase: String): String? {
        if (ruta == null || (edad(f) ?: (reloj() - f.ocurrioAt)) >= PLAZO_DE_LAS_FOTOS_MS) return null
        val fecha = local(f.ocurrioAt).toLocalDate()
        val destino = "venues/${f.venueSlug ?: f.venueId}/$clase/$fecha/${f.staffId}_${f.llave}.jpg"
        val subida = withTimeoutOrNull(TOPE_FOTO_MS) { subidor.uploadToPath(ruta, destino) } ?: throw IOException("Firebase no respondió a tiempo")
        return subida.getOrElse { if (it is UnreadablePhotoException) null else throw IOException(it) }
    }

    /** Cómo quedó, para quien esté enfrente. `null`: sigue por subir. [antes]: las [confirmadas] que había al mandarla. */
    private suspend fun anotar(f: ChecadaPendienteEntity, r: RespuestaDeChecada, conPersona: Boolean, antes: Int): Checada? {
        val ahora = reloj()
        val reintento = ahora + esperaAntesDeReintentar(f.intentos + 1)
        val quedo: Checada? = when (r) {
            is RespuestaDeChecada.Subio -> memoria.withLock {
                // Mientras se mandaba, la lista ya la trajo ([yaLasTiene]). Un turno que alguna de las dos vio terminado, ya no se abre.
                if (!r.yaTerminada && dao.porLlave(f.llave) == null) return@withLock Checada.Registrada
                // En este orden, por si la app muere a la mitad: primero el turno que se recuerda (una salida que ya lo nombra no cierra otro) y al final
                // se suelta la fila, que si no vuelve a subir con su llave.
                if (f.tipo == ENTRADA) {
                    apuntar(f.copy(timeEntryId = r.timeEntryId, ocurrioAt = r.hora?.toEpochMilli() ?: f.ocurrioAt), yaTerminada = r.yaTerminada)
                    yaSubio(f, r.timeEntryId)
                } else {
                    apuntar(f.copy(entradaId = r.timeEntryId)) // el que cerró; y el que nombraba, si no era ése, ya había terminado
                    dao.lasDeAntesYaAcabaron(f.llave, f.venueId, f.staffId, r.timeEntryId)
                }
                confirmadas++
                if (r.salidaNoUsada) aRevision(f, SALIDA_NO_USADA, r.hora.toString()) else Checada.Registrada.also { soltar(f) }
            }
            is RespuestaDeChecada.Rechazada -> memoria.withLock {
                // Mientras viajaba esa respuesta, otra subió: pudo ser su entrada. Sale otra vez, y las que siguen la esperan.
                if (r.codigo == "ENTRADA_NO_ENCONTRADA" && antes != confirmadas) return@withLock null.also { dao.aplazar(f.llave, ahora, null, r.codigo, null) }
                // Ese turno ya acabó: no se sigue recordando abierto. Sin saber cuál es, no se quita ninguno.
                val cerrado = f.copy(entradaId = r.timeEntryId ?: f.entradaId)
                if (r.codigo == "YA_TIENE_SALIDA" && (cerrado.timeEntryId ?: cerrado.entradaId) != null) { apuntar(cerrado); confirmadas++ }
                val desde = f.primerChoqueEn?.takeIf { it <= ahora } ?: ahora // en el futuro: la anotó un reloj adelantado
                // Con la persona enfrente se le dice ahí mismo, y lo que ya se le dijo no se vuelve a mandar. Salvo que su entrada venga en camino
                // (de aquí o, si no nombra ninguna, de otro aparato): no es un error suyo, y mientras siga por subir aquí no se le acaba el plazo.
                val faltaSuEntrada = r.codigo == "ENTRADA_NO_ENCONTRADA" && (f.timeEntryId == null || f.llaveEntrada != null)
                val seLeDice = r.definitivo || conPersona && !faltaSuEntrada
                val seAcabo = ahora - desde >= PLAZO_DE_UN_CHOQUE_MS && (!faltaSuEntrada || f.llaveEntrada?.let { dao.porLlave(it) }?.porRevisar != false)
                if (seLeDice || seAcabo) aRevision(f, r.codigo, r.mensaje)
                else null.also { dao.aplazar(f.llave, reintento, desde, r.codigo, r.mensaje) }
            }
            is RespuestaDeChecada.SinSaber -> {
                dao.aplazar(f.llave, reintento, null, r.codigo, null)
                return null
            }
        }
        _cambios.tryEmit(Unit)
        return quedo
    }

    private suspend fun aRevision(f: ChecadaPendienteEntity, codigo: String, mensaje: String): Checada {
        dao.aRevision(f.llave, codigo, mensaje)
        return Checada.ConAviso(aviso(f.copy(codigo = codigo, mensaje = mensaje)))
    }

    /** Lo que la terminal recuerda, después de esa checada. [yaTerminada]: una entrada cuyo turno ya acabó; deja atrás al anterior y no queda abierta. */
    private suspend fun apuntar(f: ChecadaPendienteEntity, yaTerminada: Boolean = false) {
        val antes = loRecordado(f.venueId, f.staffId)
        val despues = trasChecar(antes, f)?.takeUnless { yaTerminada && it.id == f.timeEntryId }
        if (despues !== antes) recordar(f.venueId, f.staffId, despues)
    }

    // -- Lo que guarda la terminal --

    private suspend fun ubicar(llave: String, buscar: suspend () -> LocationResult?) {
        val donde = withTimeoutOrNull(TOPE_UBICACION_MS) { buscar() } ?: return
        dao.ubicar(llave, donde.latitude, donde.longitude, donde.accuracy)
    }

    /** De la caché de la cámara, que Android puede vaciar, a la carpeta de la app. */
    private fun guardarFoto(ruta: String, nombre: String): String {
        val destino = File(carpeta.apply { mkdirs() }, nombre)
        val origen = File(ruta)
        if (!origen.renameTo(destino)) {
            origen.copyTo(destino, overwrite = true)
            origen.delete()
        }
        return destino.absolutePath
    }

    private suspend fun soltar(f: ChecadaPendienteEntity) {
        dao.borrar(f.llave)
        borrarFotos(f)
    }

    private fun borrarFotos(f: ChecadaPendienteEntity) = listOfNotNull(f.fotoPersona, f.fotoLugar).forEach { File(it).delete() }

    /** Lo que quedó si la app murió entre mover la foto y guardar su fila, o entre borrar la fila y su foto. */
    private suspend fun barrerFotosSinDueno() {
        val conDueno = dao.fotos().toSet()
        carpeta.listFiles()?.filter { it.absolutePath !in conDueno && reloj() - it.lastModified() > 3_600_000L }?.forEach { it.delete() }
    }

    private fun edad(f: ChecadaPendienteEntity): Long? {
        val tocada = f.relojMonotono?.takeIf { f.arranque != null && f.arranque == arranque() } ?: return null
        return (monotono() - tocada).takeIf { it >= 0 }
    }

    private fun local(ms: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), VenueTimeZone.get(secureStorage))
    private fun ahoraLocal() = local(reloj())

    /**
     * El turno que queda después de esa checada. Una entrada no tapa otra que empezó después, ni lo que ya se sabe de ese mismo turno (pudo salir a
     * descanso en otro aparato); una salida sólo tapa los turnos que nombra.
     */
    private fun trasChecar(turno: TimeEntry?, f: ChecadaPendienteEntity): TimeEntry? {
        val cuando = local(f.ocurrioAt)
        return when {
            f.tipo == ENTRADA && turno != null && (turno.id == f.timeEntryId || turno.clockInTime.isAfter(cuando)) -> turno
            f.tipo == ENTRADA -> entrada(f.venueId, f.staffId, f.timeEntryId ?: (LOCAL + f.llave), cuando, TimeEntryStatus.CLOCKED_IN)
            turno == null -> null
            f.timeEntryId != null || f.entradaId != null -> turno.takeUnless { it.id == f.timeEntryId || it.id == f.entradaId }
            // No nombra ninguno del SERVIDOR: el que ya había empezado.
            else -> turno.takeIf { it.clockInTime.isAfter(cuando) }
        }
    }

    private suspend fun loRecordado(venueId: String, staffId: String): TimeEntry? = runCatching {
        recuerdo.leer(venueId, staffId)?.let { c ->
            entrada(venueId, staffId, c.entryId, c.clockInTime?.let(::horaGuardada) ?: local(c.cachedAt), TimeEntryStatus.valueOf(c.status))
        }
    }.onFailure { Timber.w(it, "⚠️ [Attendance] La entrada guardada no se pudo leer") }.getOrNull()

    private suspend fun recordar(venueId: String, staffId: String, turno: TimeEntry?) {
        if (turno == null) return recuerdo.borrar(venueId, staffId)
        val entro = turno.clockInTime.atZone(VenueTimeZone.get(secureStorage)).toOffsetDateTime().toString()
        recuerdo.guardar(CachedTimeEntryEntity(venueId, staffId, turno.id, turno.status.name, entro, reloj()))
    }

    /** Con su desfase. Hasta la 2.25 se guardaba sin él y siempre en hora del centro. */
    private fun horaGuardada(iso: String): LocalDateTime {
        val cuando = runCatching { OffsetDateTime.parse(iso).toInstant() }.getOrElse { LocalDateTime.parse(iso).atZone(VenueTimeZone.MEXICO).toInstant() }
        return local(cuando.toEpochMilli())
    }

    /** Lo que lee su persona, hoy o días después. */
    private fun aviso(f: ChecadaPendienteEntity): AvisoDeChecada {
        val hoy = ahoraLocal().toLocalDate()
        fun momento(t: LocalDateTime, hoyDice: String, antesDice: String) =
            if (t.toLocalDate() == hoy) "$hoyDice ${t.laHora()}" else "$antesDice ${t.elDiaYLaHora()}"
        val suya = (if (f.tipo == ENTRADA) "Tu entrada " else "Tu salida ") + momento(local(f.ocurrioAt), "de", "del")
        val texto = if (f.codigo == SALIDA_NO_USADA) {
            val cierre = local(Instant.parse(f.mensaje).toEpochMilli())
            "Ese turno ya se cerró ${momento(cierre, "a", "el")} $suya quedó anotada para tu gerente."
        } else "$suya no se registró. ${f.mensaje.orEmpty()}".trim()
        return AvisoDeChecada(f.llave, texto)
    }

    private fun entrada(venueId: String, staffId: String, id: String, desde: LocalDateTime, status: TimeEntryStatus) = TimeEntry(
        id = id, staffId = staffId, staffName = "Empleado", venueId = venueId, clockInTime = desde, clockOutTime = null, jobRole = null,
        totalHours = null, breakMinutes = 0, status = status, checkInPhotoUrl = null, breaks = emptyList(),
    )

    /** Un disco que falla a media subida no tira la app: la fila sigue ahí y se intenta en el siguiente pulso. */
    private suspend fun seguro(bloque: suspend () -> Unit) {
        try {
            bloque()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "⏰ La fila de checadas falló")
        }
    }
}

/** De qué turno habla una salida: su id, o la llave con que se guardó aquí si el SERVIDOR todavía no la confirma. Vacío = del que tenga abierto. */
fun ChecadaPendienteEntity.queCierra(turno: String): ChecadaPendienteEntity = when {
    turno.isEmpty() -> this
    turno.startsWith(LOCAL) -> copy(llaveEntrada = turno.removePrefix(LOCAL))
    else -> copy(timeEntryId = turno)
}
