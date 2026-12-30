package com.jaac.avoqado_tpv.core.data.local

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticosGuardados
import com.jaac.avoqado_tpv.core.domain.automaticos.instanteIso
import com.jaac.avoqado_tpv.core.domain.automaticos.leerReglas
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread

/**
 * Los descuentos que se ponen solos (hz:2eb4740a:D13), como bajaron con cada menú. Guarda las TRES últimas bajadas del negocio porque cada
 * producto usa las reglas de la suya (mismo `catalogAt`): Mesas baja el menú dos veces y el guardado puede ser de otra hora.
 *
 * En disco, una llave por bajada (su `catalogAt`) con el JSON armado a mano: el APK de producción renombra los campos de las clases. Sin
 * cifrar, porque las firmas no son secretas. Al retirar la terminal se quedan, igual que el menú guardado: quien las usa compara el negocio.
 */
@Singleton
class ReglasDeCaja @Inject constructor(@ApplicationContext private val context: Context) {

    /** Un instante del aparato: su arranque con el reloj monótono, y el reloj de pared. */
    data class Marca(val arranque: String, val transcurrido: Long, val reloj: Long) {
        /** Corrida a cuando salió la petición que contestó: un reintento o renovar la sesión la mandan segundos después de pedir el menú. */
        fun alSalir(envio: Long): Marca = (envio - reloj).coerceIn(0, (SystemClock.elapsedRealtime() - transcurrido).coerceAtLeast(0))
            .let { copy(transcurrido = transcurrido + it, reloj = reloj + it) }
    }

    private val prefs get() = context.getSharedPreferences("reglas_de_caja", Context.MODE_PRIVATE)
    private val candado = Any()

    /** Sin `BOOT_COUNT`, la hora de arranque al minuto: una sola vez por proceso, para que mover el reloj no parezca otro arranque. */
    private val arranqueDeRespaldo by lazy { "t${(System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000}" }

    @Volatile private var enMemoria: List<AutomaticosGuardados>? = null

    /** La más nueva primero. Sale del disco la primera vez que alguien la pide. */
    val bajadas: List<AutomaticosGuardados>
        get() = enMemoria ?: synchronized(candado) { enMemoria ?: leerDelDisco().also { enMemoria = it } }

    init {
        thread(name = "reglas-de-caja") { bajadas } // para que el primer toque ya las tenga
    }

    /** Se toma ANTES de pedir el menú: con la hora de llegada, una respuesta lenta atrasaría la hora del SERVIDOR. */
    fun marcaDeSalida() = Marca(
        arranque = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).toString() }
            .getOrElse { arranqueDeRespaldo },
        transcurrido = SystemClock.elapsedRealtime(),
        reloj = System.currentTimeMillis(),
    )

    /**
     * Va ANTES de devolver los productos de esa bajada. Sin la llave [automaticos] (un SERVIDOR que no los conoce) o con la lista vacía, la
     * bajada queda sin reglas; sin su hora no se guarda. Nunca lanza: si el disco falla, esta sesión trabaja con la memoria.
     */
    suspend fun guardar(venueId: String, automaticos: JsonElement?, catalogAt: String?, marca: Marca): Unit = withContext(Dispatchers.IO) {
        if (catalogAt == null || instanteIso(catalogAt) == null) return@withContext
        val nueva = AutomaticosGuardados(
            venueId, leerReglas(automaticos).orEmpty(), catalogAt, marca.arranque, marca.transcurrido, marca.reloj,
        )
        synchronized(candado) {
            val quedan = (bajadas.filter { it.venueId == venueId && it.catalogAt != catalogAt } + nueva).laMasNuevaPrimero().take(3)
            enMemoria = quedan
            runCatching {
                val llaves = quedan.map { it.catalogAt }
                val editor = prefs.edit()
                (prefs.all.keys - llaves.toSet()).forEach { editor.remove(it) }
                if (catalogAt in llaves) editor.putString(catalogAt, nueva.aTexto(automaticos))
                check(editor.commit()) { "commit() = false" }
            }.onFailure { Timber.w(it, "No se pudieron guardar los descuentos automáticos en el disco") }
        }
    }

    private fun leerDelDisco(): List<AutomaticosGuardados> = runCatching { prefs.all }.getOrNull().orEmpty().mapNotNull { (catalogAt, texto) ->
        runCatching {
            val json = JsonParser.parseString(texto as String).asJsonObject
            AutomaticosGuardados(
                venueId = json["venueId"].asString,
                reglas = leerReglas(json["automaticos"]).orEmpty(),
                catalogAt = catalogAt,
                arranque = json["arranque"].asString,
                transcurridoAlBajar = json["transcurridoAlBajar"].asLong,
                relojDelAparatoAlBajar = json["relojDelAparatoAlBajar"].asLong,
            )
        }.onFailure { Timber.w("Descuentos automáticos guardados ilegibles, se saltan: %s", it.message) }.getOrNull()
    }.laMasNuevaPrimero()

    /** Las reglas, tal como las mandó el SERVIDOR: las vuelve a leer [leerReglas]. */
    private fun AutomaticosGuardados.aTexto(automaticos: JsonElement?) = JsonObject().apply {
        addProperty("venueId", venueId)
        addProperty("arranque", arranque)
        addProperty("transcurridoAlBajar", transcurridoAlBajar)
        addProperty("relojDelAparatoAlBajar", relojDelAparatoAlBajar)
        add("automaticos", automaticos)
    }.toString()

    private fun List<AutomaticosGuardados>.laMasNuevaPrimero() = sortedByDescending { instanteIso(it.catalogAt) }
}
