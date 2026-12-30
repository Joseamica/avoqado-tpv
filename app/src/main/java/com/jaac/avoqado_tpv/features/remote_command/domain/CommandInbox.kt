package com.jaac.avoqado_tpv.features.remote_command.domain

import com.google.gson.*
import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.remote_command.data.model.CommandResult
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommand
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandType
import timber.log.Timber
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Bounded, encrypted receipts; commit before an effect, preserve through staff logout/wipe. */
@Singleton
class CommandInbox @Inject constructor(private val storage: SecureStorage) {
    /**
     * Lo guardado lo lee la siguiente versión de la app, así que sus nombres no pueden cambiar. Son a, b, c, d porque así los dejó
     * R8 en todas las terminales; las copias sin compactar guardaban el nombre largo (hz:c833ea6b:D1).
     */
    private data class Receipt(
        @SerializedName(value = "a", alternate = ["command"]) val command: TpvCommand,
        @SerializedName(value = "b", alternate = ["started"]) var started: Boolean = false,
        @SerializedName(value = "c", alternate = ["result"]) var result: CommandResult? = null,
        @SerializedName(value = "d", alternate = ["acknowledged"]) var acknowledged: Boolean = false,
    )
    private val gson = GsonBuilder()
        .registerTypeAdapter(Instant::class.java, JsonSerializer<Instant> { value, _, _ -> JsonPrimitive(value.toString()) })
        .registerTypeAdapter(Instant::class.java, JsonDeserializer<Instant> { value, _, _ -> Instant.parse(value.asString) })
        .create()

    /**
     * Un renglón que no se entiende se quita y se reporta: tronando, la terminal dejaba de cumplir TODAS las órdenes. Sólo se atrapan
     * errores de lo guardado, no los de la máquina (`Error`): una falta de memoria de ese momento no puede vaciar la bandeja.
     * ponytail: la orden quitada no se contesta; si el SERVIDOR ya la había autorizado se queda «ejecutando» y su número sale en el
     * reporte. Ninguna versión publicada guarda algo que no se lea; si un día pasa, contestarla desde aquí.
     */
    private fun read(): MutableList<Receipt> {
        val guardado = storage.getString(KEY) ?: return mutableListOf()
        val filas = try { gson.fromJson(guardado, JsonArray::class.java) } catch (e: JsonParseException) { null }
        val (buenas, quitadas) = (filas ?: JsonArray()).map { it to entender(it) }.partition { it.second != null }
        val recibos = buenas.mapNotNull { it.second }.toMutableList()
        if (filas == null || quitadas.isNotEmpty()) {
            Timber.e(IllegalStateException("Bandeja de comandos ilegible"), "Órdenes guardadas que no se entendieron y se quitaron: ${quitadas.map { numero(it.first) }}")
            save(recibos)
        }
        return recibos
    }

    /** Gson deja en null lo que no reconoce, aunque Kotlin diga que no puede serlo: por eso se revisa a mano. */
    @Suppress("SENSELESS_COMPARISON")
    private fun entender(fila: JsonElement): Receipt? = try {
        gson.fromJson(fila, Receipt::class.java)?.takeIf {
            it.command != null && it.command.commandId != null && it.command.type != null && it.command.expiresAt != null &&
                (it.result == null || it.result?.status != null)
        }
    } catch (e: RuntimeException) { null }

    /** Sólo el número de la orden, nunca lo que traía: esto sale en el reporte. */
    private fun numero(fila: JsonElement): String = try {
        fila.asJsonObject.let { it["a"] ?: it["command"] }.asJsonObject["commandId"].asString
    } catch (e: RuntimeException) { "sin número" }

    private fun save(rows: List<Receipt>) = storage.putStringDurably(KEY, gson.toJson(rows))
    @Synchronized fun remember(command: TpvCommand): Boolean {
        val rows = read()
        val existing = rows.find { it.command.commandId == command.commandId }
        if (existing != null) {
            // D665 r2: releído del almacén un número vuelve como Double y el que llega del servidor es LazilyParsedNumber; como
            // JSON (JsonPrimitive compara números por valor) el mismo comando sigue siendo el mismo.
            check(existing.command.type == command.type &&
                gson.toJsonTree(existing.command.payload) == gson.toJsonTree(command.payload)) { "Command identity changed" }
            return true
        }
        // ponytail: retain 100 receipts; only server-confirmed ones may be pruned.
        // Unacknowledged results are never discarded to make room for another command.
        if (rows.size >= 100) {
            val removable = rows.indexOfFirst { it.acknowledged }
            if (removable < 0) return false
            rows.removeAt(removable)
        }
        rows.add(Receipt(command)); save(rows); return true
    }
    @Synchronized fun pending(): List<TpvCommand> = read().filter { !it.acknowledged }.map { it.command }
    @Synchronized fun previousResult(id: String): CommandResult? = read().find { it.command.commandId == id }?.let {
        it.result ?: if (it.started) CommandResult.failed("La app se cerró durante el comando; no se repitió. Verifica la terminal.") else null
    }
    @Synchronized fun begin(id: String) { val rows = read(); rows.first { it.command.commandId == id }.started = true; save(rows) }
    @Synchronized fun complete(id: String, result: CommandResult) {
        val rows = read(); rows.first { it.command.commandId == id }.result = result; save(rows)
    }
    @Synchronized fun acknowledge(id: String) {
        val rows = read(); rows.find { it.command.commandId == id }?.acknowledged = true; save(rows)
    }
    /**
     * hz:f41aa8e2:D2: la terminal se está pasando sola a [venueId] ([com.jaac.avoqado_tpv.core.util.RetiroDeTerminal]). El traslado que pedía eso ya
     * lo autorizó el SERVIDOR y su respuesta se perdió: nadie lo volvería a autorizar, así que queda cumplido y su recibo sale al volver a abrir.
     * Sólo en este momento: que el destino sea la sucursal que recuerda no prueba que se haya movido (Codex r3 #1).
     */
    @Synchronized fun cumplirTraslado(venueId: String) {
        val rows = read()
        val cumplidos = rows.filter { it.result == null && it.command.type == TpvCommandType.FACTORY_RESET && destino(it.command) == venueId }
        if (cumplidos.isEmpty()) return
        cumplidos.forEach { it.result = CommandResult.success("La terminal se pasó sola a la sucursal nueva") }
        save(rows)
    }

    /** `toTpvCommand` guarda como texto lo que viene anidado. */
    private fun destino(command: TpvCommand): String? = (command.payload?.get("_migrationIntent") as? String)
        ?.let { runCatching { JsonParser.parseString(it).asJsonObject["toVenueId"].asString }.getOrNull() }

    companion object {
        private const val KEY = "tpv_command_inbox"
    }
}
