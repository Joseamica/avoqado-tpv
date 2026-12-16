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
 * v47 → v48 → v49 (motor propio): las tablas de la libreta del motor (`intentos`, `contadores`) viven en la base de la app.
 * Sólo agrega: ninguna fila ni tabla de hoy cambia. Como las demás migraciones del repo, se prueba en Robolectric abriendo una
 * base creada con el esquema exportado (`47.json` o `48.json`) por `DatabaseModule`, que corre la cadena y valida el esquema de Room.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MigracionAlMotorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After fun close() { context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME) }

    @Test fun `a la 47 sube a la 49 sin tocar payment_attempts y las tablas del motor nacen vacias`() {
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
            assertThat(sql.version).isEqualTo(49)
            assertThat(sql.query(FILA, arrayOf(folio)).use(::columnas)).isEqualTo(antes)
            for (tabla in listOf("intentos", "contadores")) {
                assertThat(sql.query("SELECT COUNT(*) FROM $tabla").use { it.moveToFirst(); it.getInt(0) }).isEqualTo(0)
            }
            val identidad = sql.query("SELECT identity_hash FROM room_master_table").use { it.moveToFirst(); it.getString(0) }
            assertThat(identidad).isEqualTo(esquema("49.json").getString("identityHash"))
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

    /** Una terminal que ya cobró con el motor en la 48: su fila sube intacta y las dos columnas nuevas nacen en NULL. */
    @Test fun `f un intento de la 48 sube a la 49 intacto con las dos columnas en NULL`() {
        val folio = AttemptId.nuevo().valor
        val antes = crearBase("48.json") { old ->
            sembrarIntento(old, folio)
            old.rawQuery(INTENTO, arrayOf(folio)).use(::columnas)
        }

        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.readableDatabase
            assertThat(sql.version).isEqualTo(49)
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes + mapOf("entrada" to null, "cierreDelChip" to null))
            val fila = sql.query("SELECT COUNT(*) FROM intentos").use { it.moveToFirst(); it.getInt(0) }
            assertThat(fila).isEqualTo(1)
        } finally { db.close() }
    }

    /** Correrla otra vez no truena, no repite columnas y no borra lo que ya se escribió en ellas. */
    @Test fun `g la migracion 48 a 49 es idempotente`() {
        val folio = AttemptId.nuevo().valor
        crearBase("48.json") { old -> sembrarIntento(old, folio) }
        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("UPDATE intentos SET entrada = 'CHIP', cierreDelChip = 'COMPLETA|OK:TC'")
            val antes = sql.query(INTENTO, arrayOf(folio)).use(::columnas)
            AvoqadoDatabase.MIGRATION_48_49.migrate(sql)
            AvoqadoDatabase.MIGRATION_48_49.migrate(sql)
            val nombres = sql.query("PRAGMA table_info(intentos)").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
            }
            assertThat(nombres.filter { it == "entrada" || it == "cierreDelChip" }).containsExactly("entrada", "cierreDelChip")
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes)
        } finally { db.close() }
    }

    /** Ninguna tabla se agrega, se quita ni cambia (columnas, llaves, índices); `intentos` sólo gana las dos columnas, al final. */
    @Test fun `h la 49 solo agrega dos columnas a intentos`() {
        val nueva = porTabla("49.json")
        val vieja = porTabla("48.json")
        assertThat(nueva.keys).isEqualTo(vieja.keys)
        for ((tabla, entidad) in vieja - "intentos") {
            assertWithMessage(tabla).that(nueva.getValue(tabla).toString()).isEqualTo(entidad.toString())
        }
        val agregadas = ", `entrada` TEXT, `cierreDelChip` TEXT, PRIMARY KEY"
        val ddl = nueva.getValue("intentos").getString("createSql")
        assertThat(ddl).contains(agregadas)
        assertThat(ddl.replace(agregadas, ", PRIMARY KEY")).isEqualTo(vieja.getValue("intentos").getString("createSql"))
        assertThat(indices(nueva.getValue("intentos"))).isEqualTo(indices(vieja.getValue("intentos")))
    }

    /** Una venta aprobada del motor como la deja la 48 (datos sintéticos, sin nada de la tarjeta). */
    private fun sembrarIntento(old: SQLiteDatabase, folio: String) = old.execSQL(
        "INSERT INTO intentos (attemptId, operacion, venueId, importeCentavos, vinculado, posId, serieBlumon, ambiente, versionSdk, " +
            "origen, estado, reverso, pudoEntrar, reporte, operationNumber, autorizacion, codigo, origenDeLaAprobacion, " +
            "vinculoAcreditadoPorPermiso, cortarAntesDeSalir, procesoId, creadoEnMs, actualizadoEnMs, registro, registroIntentos, " +
            "reversoSalio, lectorCierre) VALUES (?, 'VENTA', 'venue-1', 12300, 1, 'pos-prueba', 'serie-prueba', 'SANDBOX', 'v-prueba', " +
            "'VINCULADO_AL_POS', 'APROBADO', 'NINGUNO', 0, 'NO_APLICA', 12345, 'A1B2C3', '00', 'BANCO', 0, 0, 'p1', 1000, 2000, " +
            "'PENDIENTE', 2, 0, 'ACREDITADO')",
        arrayOf(folio),
    )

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
        const val INTENTO = "SELECT * FROM intentos WHERE attemptId = ?"
    }
}
