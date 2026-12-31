package com.jaac.avoqado_tpv.features.timeclock.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

const val ENTRADA = "ENTRADA"
const val SALIDA = "SALIDA"

/**
 * Una checada hecha en esta terminal que el SERVIDOR todavía no confirma (v53, hz:47a60776:D2). Se guarda ANTES de tocar la red y se borra al
 * confirmarla. Lleva la firma de su persona, así que sube aunque ya haya otra adentro o nadie.
 */
@Entity(tableName = "checadas_pendientes", indices = [Index("venue_id", "staff_id")])
data class ChecadaPendienteEntity(
    /** UUID del toque: el SERVIDOR registra una sola vez cada llave. */
    @PrimaryKey val llave: String,
    @ColumnInfo(name = "venue_id") val venueId: String,
    @ColumnInfo(name = "venue_slug") val venueSlug: String?,
    @ColumnInfo(name = "staff_id") val staffId: String,
    val tipo: String, // ENTRADA | SALIDA
    val firma: String,
    @ColumnInfo(name = "ocurrio_at") val ocurrioAt: Long = 0,
    /** `elapsedRealtime` y `BOOT_COUNT` del toque: mientras no se reinicie, dicen hace cuánto fue aunque alguien mueva la hora. */
    @ColumnInfo(name = "reloj_monotono") val relojMonotono: Long? = null,
    val arranque: Int? = null,
    /**
     * De qué turno puede ser una SALIDA, desde que se toca y sin cambiarlo: el que enseñaba la pantalla ([timeEntryId]) y la ENTRADA que esa persona
     * tocó aquí justo antes ([llaveEntrada]). Si esa entrada valió o era repetida lo sabe el SERVIDOR, y él elige.
     */
    @ColumnInfo(name = "time_entry_id") val timeEntryId: String? = null,
    @ColumnInfo(name = "llave_entrada") val llaveEntrada: String? = null,
    /** El turno que abrió [llaveEntrada], en cuanto el SERVIDOR lo dice. */
    @ColumnInfo(name = "entrada_id") val entradaId: String? = null,
    /** La selfie de la entrada o de la salida. */
    @ColumnInfo(name = "foto_persona") val fotoPersona: String? = null,
    @ColumnInfo(name = "foto_persona_url") val fotoPersonaUrl: String? = null,
    /** La fachada (ENTRADA) o el comprobante del depósito (SALIDA). */
    @ColumnInfo(name = "foto_lugar") val fotoLugar: String? = null,
    @ColumnInfo(name = "foto_lugar_url") val fotoLugarUrl: String? = null,
    @ColumnInfo(name = "motivo_sin_foto") val motivoSinFoto: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracy: Float? = null,
    @ColumnInfo(defaultValue = "0") val intentos: Int = 0,
    @ColumnInfo(name = "proximo_intento_en", defaultValue = "0") val proximoIntentoEn: Long = 0,
    /** Desde cuándo la rechaza con algo que se puede arreglar solo (su entrada viene en camino). */
    @ColumnInfo(name = "primer_choque_en") val primerChoqueEn: Long? = null,
    /** Hay algo que decirle a su persona ([codigo], [mensaje]): no se reintenta y se queda aquí hasta que lo lea. */
    @ColumnInfo(name = "por_revisar", defaultValue = "0") val porRevisar: Boolean = false,
    val codigo: String? = null,
    val mensaje: String? = null,
)

/** `rowid` = el orden en que se tocaron, aunque alguien mueva la hora. */
@Dao
interface ChecadasPendientesDao {
    @Insert
    suspend fun guardar(checada: ChecadaPendienteEntity)

    @Query("SELECT * FROM checadas_pendientes WHERE llave = :llave")
    suspend fun porLlave(llave: String): ChecadaPendienteEntity?

    @Query("SELECT DISTINCT staff_id FROM checadas_pendientes WHERE por_revisar = 0")
    suspend fun personasConPendientes(): List<String>

    @Query("SELECT * FROM checadas_pendientes WHERE staff_id = :staffId AND por_revisar = 0 ORDER BY rowid")
    suspend fun pendientesDe(staffId: String): List<ChecadaPendienteEntity>

    @Query("SELECT * FROM checadas_pendientes WHERE venue_id = :venueId AND staff_id = :staffId AND por_revisar = 1 ORDER BY rowid LIMIT 1")
    suspend fun avisoDe(venueId: String, staffId: String): ChecadaPendienteEntity?

    @Query("DELETE FROM checadas_pendientes WHERE llave = :llave")
    suspend fun borrar(llave: String)

    /** Sin [choqueEn] no se sabe qué pasó con ella, y la que ya había chocado sigue así. */
    @Query(
        "UPDATE checadas_pendientes SET intentos = intentos + 1, proximo_intento_en = :proximo, " +
            "primer_choque_en = COALESCE(:choqueEn, primer_choque_en), codigo = :codigo, mensaje = :mensaje WHERE llave = :llave",
    )
    suspend fun aplazar(llave: String, proximo: Long, choqueEn: Long?, codigo: String, mensaje: String?)

    /** El SERVIDOR ya tiene esa ENTRADA: la SALIDA que la nombra ya puede cerrarla, y sale ya. */
    @Query(
        "UPDATE checadas_pendientes SET entrada_id = :timeEntryId, proximo_intento_en = 0, primer_choque_en = NULL " +
            "WHERE llave_entrada = :llaveEntrada AND por_revisar = 0",
    )
    suspend fun ponerTurno(llaveEntrada: String, timeEntryId: String)

    /**
     * Las ENTRADAS que tocó antes que [llave], que el SERVIDOR acaba de anotar: ya no hay un turno suyo que cerrar, y ninguna salida las nombra.
     * Salen ya: si eran repetidas, él lo dice.
     */
    @Query(
        "UPDATE checadas_pendientes SET entrada_id = :timeEntryId, proximo_intento_en = 0 WHERE venue_id = :venueId AND staff_id = :staffId AND tipo = 'ENTRADA' " +
            "AND rowid < (SELECT rowid FROM checadas_pendientes WHERE llave = :llave)",
    )
    suspend fun lasDeAntesYaAcabaron(llave: String, venueId: String, staffId: String, timeEntryId: String)

    /**
     * Las ENTRADAS que tocó antes que la SALIDA [llave] y que el SERVIDOR no ha dado por buenas. De las que ya tienen su aviso, sólo la que chocó con un
     * turno abierto, y una sola vez: después, [lasDeAntesYaAcabaron] ya le puso el suyo.
     */
    @Query(
        "SELECT llave FROM checadas_pendientes WHERE venue_id = :venueId AND staff_id = :staffId AND tipo = 'ENTRADA' " +
            "AND rowid < (SELECT rowid FROM checadas_pendientes WHERE llave = :llave) " +
            "AND (por_revisar = 0 OR (codigo = 'YA_TIENE_ENTRADA' AND entrada_id IS NULL)) ORDER BY rowid DESC LIMIT 50",
    )
    suspend fun entradasSinConfirmar(llave: String, venueId: String, staffId: String): List<String>

    @Query("UPDATE checadas_pendientes SET por_revisar = 1, codigo = :codigo, mensaje = :mensaje WHERE llave = :llave")
    suspend fun marcarEnRevision(llave: String, codigo: String, mensaje: String)

    @Query("UPDATE checadas_pendientes SET llave_entrada = NULL WHERE llave_entrada = :llave")
    suspend fun soltarEntrada(llave: String)

    /** La SALIDA que nombraba a esa ENTRADA sube sin nombrarla, y el SERVIDOR busca la del turno: si no, buscaría una que nunca existió. Como en el POS. */
    @Transaction
    suspend fun aRevision(llave: String, codigo: String, mensaje: String) {
        marcarEnRevision(llave, codigo, mensaje)
        soltarEntrada(llave)
    }

    @Query("UPDATE checadas_pendientes SET proximo_intento_en = 0 WHERE por_revisar = 0")
    suspend fun soltarEsperas()

    @Query("UPDATE checadas_pendientes SET proximo_intento_en = 0 WHERE por_revisar = 0 AND staff_id = :staffId")
    suspend fun soltarEsperasDe(staffId: String)

    @Query("UPDATE checadas_pendientes SET latitude = :latitude, longitude = :longitude, accuracy = :accuracy WHERE llave = :llave")
    suspend fun ubicar(llave: String, latitude: Double, longitude: Double, accuracy: Float)

    @Query("UPDATE checadas_pendientes SET foto_persona_url = :url WHERE llave = :llave")
    suspend fun fotoPersonaSubida(llave: String, url: String)

    @Query("UPDATE checadas_pendientes SET foto_lugar_url = :url WHERE llave = :llave")
    suspend fun fotoLugarSubida(llave: String, url: String)

    @Query(
        "SELECT foto_persona FROM checadas_pendientes WHERE foto_persona IS NOT NULL " +
            "UNION SELECT foto_lugar FROM checadas_pendientes WHERE foto_lugar IS NOT NULL",
    )
    suspend fun fotos(): List<String>

    /** Lo que sólo existe en esta terminal. Lo lee [com.jaac.avoqado_tpv.features.remote_command.domain.hayAlgoQueBajarDeVersionBorraria]. */
    @Query("SELECT COUNT(*) FROM checadas_pendientes")
    suspend fun contarQueBajarDeVersionBorraria(): Int

    /** hz:ece191fe:D2, al retirar la terminal o pasarla a otra sucursal (`RetiroDeTerminal`). `null` = todas las sucursales. */
    @Query("SELECT COUNT(*) FROM checadas_pendientes WHERE por_revisar = :porRevisar AND (:venueId IS NULL OR venue_id = :venueId)")
    suspend fun contar(venueId: String?, porRevisar: Boolean): Int
}
