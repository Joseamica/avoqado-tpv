package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.AttemptId
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.di.DatabaseModule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * v47 → v48 (motor propio, hito 1): las tablas de la libreta del motor (`intentos`, `contadores`) viven en la base de la app.
 * Sólo agrega: ninguna fila ni tabla de hoy cambia. Como las demás migraciones del repo, se prueba en Robolectric abriendo una
 * base creada con el esquema exportado (`47.json`) por `DatabaseModule`, que corre la cadena y valida el esquema de Room.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MigracionAlMotorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After fun close() { context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME) }

    @Test fun `a la 47 sube a la 48 sin tocar payment_attempts y las tablas del motor nacen vacias`() {
        val folio = AttemptId.nuevo().valor
        val antes = crearBase("47.json") { old ->
            old.execSQL(
                "INSERT INTO payment_attempts (attempt_id, venue_id, processor, state, amount_cents, tip_cents, recording_route, " +
                    "payment_context_json, created_at, updated_at, last_error, process_token) VALUES (?, 'venue-1', 'BLUMON', " +
                    "'KERNEL_ACTIVO', 12300, 0, 'FAST', '{\"cobradoPor\":\"MOTOR\"}', 1000, 1000, 'TIMEOUT', 'proceso-viejo')",
                arrayOf(folio),
            )
            old.rawQuery(FILA, arrayOf(folio)).use(::columnas)
        }

        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.readableDatabase
            assertThat(sql.version).isEqualTo(48)
            assertThat(sql.query(FILA, arrayOf(folio)).use(::columnas)).isEqualTo(antes)
            for (tabla in listOf("intentos", "contadores")) {
                assertThat(sql.query("SELECT COUNT(*) FROM $tabla").use { it.moveToFirst(); it.getInt(0) }).isEqualTo(0)
            }
            val identidad = sql.query("SELECT identity_hash FROM room_master_table").use { it.moveToFirst(); it.getString(0) }
            assertThat(identidad).isEqualTo(esquema("48.json").getString("identityHash"))
        } finally { db.close() }
    }

    @Test fun `b la migracion 47 a 48 es idempotente`() {
        crearBase("47.json") {}
        val db = DatabaseModule.provideDatabase(context)
        try {
            AvoqadoDatabase.MIGRATION_47_48.migrate(db.openHelper.writableDatabase)
            AvoqadoDatabase.MIGRATION_47_48.migrate(db.openHelper.writableDatabase)
            db.openHelper.readableDatabase.query("SELECT attemptId FROM intentos").close()
            db.openHelper.readableDatabase.query("SELECT ksnBaseHex FROM contadores").close()
        } finally { db.close() }
    }

    /** DP1: las 13 columnas del folio, con su tipo y si aceptan NULL (las dos NOT NULL llevan su valor por omisión). */
    @Test fun `c la 48 trae las columnas del folio`() {
        crearBase("47.json") {}
        val db = DatabaseModule.provideDatabase(context)
        try {
            val columnas = mutableMapOf<String, Triple<String, Int, String?>>()
            db.openHelper.readableDatabase.query("PRAGMA table_info(intentos)").use { c ->
                while (c.moveToNext()) {
                    columnas[c.getString(c.getColumnIndexOrThrow("name"))] = Triple(
                        c.getString(c.getColumnIndexOrThrow("type")),
                        c.getInt(c.getColumnIndexOrThrow("notnull")),
                        c.getString(c.getColumnIndexOrThrow("dflt_value")),
                    )
                }
            }
            val esperadas = mapOf(
                "shiftMembership" to Triple("TEXT", 0, null),
                "localShiftSessionId" to Triple("TEXT", 0, null),
                "cashDrawerSessionId" to Triple("TEXT", 0, null),
                "serverShiftId" to Triple("TEXT", 0, null),
                "contextoJson" to Triple("TEXT", 0, null),
                "creadoEnParedMs" to Triple("INTEGER", 0, null),
                "registro" to Triple("TEXT", 0, null),
                "registroIntentos" to Triple("INTEGER", 1, "0"),
                "registroArriendoHastaMs" to Triple("INTEGER", 0, null),
                "reversoSalio" to Triple("INTEGER", 1, "0"),
                "lectorCierre" to Triple("TEXT", 0, null),
                "servidorEvidencia" to Triple("TEXT", 0, null),
                "servidorPagoId" to Triple("TEXT", 0, null),
                "registroRecibo" to Triple("TEXT", 0, null),
                "registroUltimoFallo" to Triple("TEXT", 0, null),
            )
            assertThat(columnas.filterKeys { it in esperadas }).isEqualTo(esperadas)
        } finally { db.close() }
    }

    /** Nada de lo de la 47 cambia: la 48 sólo agrega tablas. */
    @Test fun `d la 48 no toca ninguna tabla de la 47`() {
        val nueva = porTabla("48.json")
        for ((tabla, entidad) in porTabla("47.json")) {
            assertWithMessage(tabla).that(nueva[tabla]?.getString("createSql")).isEqualTo(entidad.getString("createSql"))
        }
    }

    /** C17 (antes Task 12 e): ningún índice de una tabla de la 47 cambia, se agrega ni se quita en la 48. */
    @Test fun `e la 48 no cambia ningun indice de la 47`() {
        val nueva = porTabla("48.json")
        for ((tabla, entidad) in porTabla("47.json")) {
            assertWithMessage(tabla).that(indices(nueva.getValue(tabla))).isEqualTo(indices(entidad))
        }
    }

    private fun porTabla(archivo: String): Map<String, JSONObject> {
        val entidades = esquema(archivo).getJSONArray("entities")
        return (0 until entidades.length()).map { entidades.getJSONObject(it) }.associateBy { it.getString("tableName") }
    }

    private fun indices(entidad: JSONObject): Map<String, String> {
        val lista = entidad.optJSONArray("indices") ?: JSONArray()
        return (0 until lista.length()).map { lista.getJSONObject(it) }.associate { it.getString("name") to it.getString("createSql") }
    }

    /** La fila columna por columna, con su tipo de SQLite (sin BLOB en `payment_attempts`). */
    private fun columnas(c: Cursor): Map<String, Any?> {
        check(c.moveToFirst() && c.count == 1)
        return (0 until c.columnCount).associate { i ->
            c.getColumnName(i) to when (c.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                else -> c.getString(i)
            }
        }
    }

    private fun esquema(archivo: String): JSONObject {
        val schema = File("schemas/com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase/$archivo").let {
            if (it.exists()) it else File("app", it.path)
        }
        return JSONObject(schema.readText()).getJSONObject("database")
    }

    /** Crea en disco la base con el esquema exportado (app/schemas/…/<archivo>) y siembra filas (como `MigracionV47RoomTest`). */
    private fun <T> crearBase(archivo: String, sembrar: (SQLiteDatabase) -> T): T {
        val definition = esquema(archivo)
        val file = context.getDatabasePath(AvoqadoDatabase.DATABASE_NAME)
        file.parentFile!!.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val entities = definition.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
            }
            old.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            old.execSQL("INSERT INTO room_master_table VALUES (42, ?)", arrayOf(definition.getString("identityHash")))
            old.version = definition.getInt("version")
            sembrar(old)
        }
    }

    private companion object {
        const val FILA = "SELECT * FROM payment_attempts WHERE attempt_id = ?"
    }
}
