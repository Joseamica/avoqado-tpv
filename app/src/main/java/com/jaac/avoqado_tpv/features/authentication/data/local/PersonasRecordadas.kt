package com.jaac.avoqado_tpv.features.authentication.data.local

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.authentication.data.dto.AuthResponseDto
import timber.log.Timber
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/** Alguien que entró aquí con internet: lo que el SERVIDOR contestó ese día y su última lista de permisos. [pin] es la comprobación, nunca el PIN. */
data class PersonaRecordada(
    @SerializedName("pin") val pin: String,
    @SerializedName("vence") val vence: Long,
    @SerializedName("entrada") val entrada: AuthResponseDto,
    @SerializedName("permisos") val permisos: List<String>?,
)

/**
 * hz:5930cb52:D1 (founder, 29-dic, «A»: igual que en el POS): a quién deja entrar esta terminal cuando no hay internet. Sólo a quien ya entró aquí
 * con su PIN y con internet en los últimos 30 días; vuelve con SU sesión, no con una provisional.
 *
 * Vive en el almacén cifrado, que se vacía al retirar la terminal o cambiarla de sucursal. Nunca lanza: lo que no se puede leer es «no la conozco».
 */
@Singleton
class PersonasRecordadas @Inject constructor(private val secureStorage: SecureStorage) {
    internal var ahora: () -> Long = System::currentTimeMillis
    private val candado = Any() // leer-cambiar-escribir, de uno en uno

    // Inicio y el latido preguntan lo mismo, cada uno por su lado: vale la consulta que EMPEZÓ después, llegue cuando llegue. En memoria: ninguna sobrevive a la app.
    private val turnos = AtomicLong()
    private val ultimoTurno = HashMap<String, Long>()

    /** Se pide justo antes de preguntar los permisos de alguien, y se entrega con la respuesta. */
    fun turno(): Long = turnos.incrementAndGet()

    private fun PersonaRecordada.esLoUltimo(turno: Long): Boolean {
        val quien = "${entrada.venueId}|${entrada.staffId}"
        return (turno > (ultimoTurno[quien] ?: 0L)).also { if (it) ultimoTurno[quien] = turno }
    }

    private data class Guardadas(@SerializedName("sal") val sal: String, @SerializedName("personas") val personas: List<PersonaRecordada>)

    /** Lenta a propósito, y una sola vez por entrada: la sal es de la terminal, no de cada persona. */
    fun comprobacion(pin: String): String {
        val sal = synchronized(candado) { leer().also { if (it.personas.isEmpty()) escribir(it) }.sal } // que la sal nueva ya sea la que quede
        val clave = PBEKeySpec(pin.toCharArray(), sal.toByteArray(), VUELTAS, BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(clave).encoded.enHexadecimal()
    }

    fun de(venueId: String, comprobacion: String): PersonaRecordada? = todas(venueId).find { it.pin == comprobacion }

    fun todas(venueId: String): List<PersonaRecordada> =
        synchronized(candado) { leer().personas }.filter { it.entrada.venueId == venueId && it.vence > ahora() }

    /** Conserva la última lista que se supo de ella: la de hoy la pone [permisosDeHoy], cuando baja. A un SUPERADMIN no se le recuerda: abre todo. */
    fun recordar(comprobacion: String, entrada: AuthResponseDto) = cambiar { antes ->
        val vence = ahora() + entrada.expiresIn.coerceAtMost(TREINTA_DIAS_S) * 1000L
        val sinDatosDeContacto = entrada.copy(staff = entrada.staff.copy(email = null, phone = null, photoUrl = null))
        val permisos = antes.find { it.es(entrada.venueId, entrada.staffId) }?.permisos
        val lasDemas = antes.filterNot { it.pin == comprobacion || it.entrada.staffId == entrada.staffId || it.vence <= ahora() }
        if (entrada.role == SUPERADMIN || entrada.isMasterLogin == true) lasDemas
        else lasDemas + PersonaRecordada(comprobacion, vence, sinDatosDeContacto, permisos)
    }

    /** El SERVIDOR volvió a aceptar el PIN de quien ya está adentro (al checar): su sesión, su puesto y sus 30 días son los de hoy. */
    fun renovar(entrada: AuthResponseDto) = synchronized(candado) {
        todas(entrada.venueId).find { it.es(entrada.venueId, entrada.staffId) }?.let { recordar(it.pin, entrada) }
    }

    /** La lista que acaba de bajar quien está adentro. Vacía = la dieron de baja. No alarga sus 30 días. */
    fun permisosDeHoy(venueId: String, staffId: String, permisos: Collection<String>, puesto: String, turno: Long) =
        cambiar { antes -> antes.mapNotNull { if (it.es(venueId, staffId) && it.esLoUltimo(turno)) it.conLoDeHoy(permisos, puesto) else it } }

    /**
     * Lo que el SERVIDOR contestó por la sesión [accessToken], que puede llegar tarde: si esa persona ya volvió a entrar con internet, no toca nada.
     * Con otra [pinVersion] le cambiaron el PIN: el que se recuerda ya no es el suyo. Guardada sin versión (SERVIDOR anterior), se queda con ésta.
     *
     * @return si esa lista es la que quedó.
     */
    fun confirmar(accessToken: String, pinVersion: String?, permisos: Collection<String>, puesto: String, turno: Long): Boolean {
        var quedo = false
        cambiar { antes ->
            antes.mapNotNull {
                when {
                    it.entrada.accessToken != accessToken -> it
                    it.entrada.pinVersion != null && it.entrada.pinVersion != pinVersion -> null
                    !it.esLoUltimo(turno) -> it
                    else -> it.conLoDeHoy(permisos, puesto)?.let { hoy -> hoy.copy(entrada = hoy.entrada.copy(pinVersion = pinVersion)) }.also { quedo = true }
                }
            }
        }
        return quedo
    }

    private fun PersonaRecordada.conLoDeHoy(permisos: Collection<String>, puesto: String): PersonaRecordada? =
        if (permisos.isEmpty() || puesto == SUPERADMIN) null else copy(permisos = permisos.toList(), entrada = entrada.copy(role = puesto))

    fun olvidar(accessToken: String) = cambiar { antes -> antes.filterNot { it.entrada.accessToken == accessToken } }
    fun olvidarA(venueId: String, staffId: String) = cambiar { antes -> antes.filterNot { it.es(venueId, staffId) } }
    fun olvidarPin(comprobacion: String) = cambiar { antes -> antes.filterNot { it.pin == comprobacion } }
    fun olvidarTodas() = cambiar { emptyList() }

    /** Tras [FALLOS_SEGUIDOS] PIN que nadie conoce no se revisa ninguno por [ESPERA_MS], tampoco el bueno: si no, la espera diría cuál es. */
    fun debeEsperar(): Boolean = fallos().second - ahora() in 1..ESPERA_MS // con el reloj atrasado, la resta sale mayor y no espera

    fun fallo() = synchronized(candado) {
        val van = fallos().first.let { if (it >= FALLOS_SEGUIDOS) 0 else it } + 1
        guardar(LLAVE_FALLOS, "$van|${if (van >= FALLOS_SEGUIDOS) ahora() + ESPERA_MS else 0}")
    }

    fun acierto() = synchronized(candado) { if (fallos().first > 0) guardar(LLAVE_FALLOS, "0|0") }

    private fun fallos(): Pair<Int, Long> = runCatching {
        secureStorage.getString(LLAVE_FALLOS, null)!!.split('|').let { (van, hasta) -> van.toInt() to hasta.toLong() }
    }.getOrDefault(0 to 0L)

    private fun PersonaRecordada.es(venueId: String, staffId: String) = entrada.venueId == venueId && entrada.staffId == staffId

    private inline fun cambiar(como: (List<PersonaRecordada>) -> List<PersonaRecordada>) = synchronized(candado) {
        val antes = leer()
        val nuevas = como(antes.personas)
        if (nuevas != antes.personas) escribir(antes.copy(personas = nuevas))
    }

    /**
     * Gson deja nulos sin avisar: a quien le falte algo no se le conoce, y las demás siguen. Se mira dato por dato porque la versión de clientes quita las
     * comprobaciones de nulos de Kotlin (`proguard-rules.pro`, 17).
     */
    private fun PersonaRecordada.completa(): Boolean {
        fun estan(vararg datos: Any?) = datos.none { it == null }
        return estan(pin, entrada) && with(entrada) { estan(accessToken, refreshToken, staffId, venueId, role, staff, venue) } &&
            estan(entrada.staff.id, entrada.staff.firstName, entrada.staff.lastName, entrada.venue.id, entrada.venue.name)
    }

    private fun leer(): Guardadas = runCatching {
        gson.fromJson(secureStorage.getString(LLAVE, null), Guardadas::class.java)!!.let { g ->
            Guardadas(g.sal.trim(), g.personas.filter { it.completa() })
        }
    }.getOrNull() ?: Guardadas(ByteArray(16).also(SecureRandom()::nextBytes).enHexadecimal(), emptyList())

    private fun escribir(que: Guardadas) = guardar(LLAVE, gson.toJson(que))

    private fun guardar(llave: String, valor: String) {
        runCatching { secureStorage.putStringDurably(llave, valor) }
            .onFailure { Timber.w(it, "⚠️ [PersonasRecordadas] No se pudo guardar: sin internet no la va a conocer") }
    }

    private fun ByteArray.enHexadecimal() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val LLAVE = "personas_recordadas"
        const val LLAVE_FALLOS = "personas_fallos"
        const val SUPERADMIN = "SUPERADMIN"
        const val VUELTAS = 15_000
        const val BITS = 256
        const val TREINTA_DIAS_S = 30 * 24 * 60 * 60
        const val FALLOS_SEGUIDOS = 3
        const val ESPERA_MS = 30_000L
        val gson = Gson()
    }
}
