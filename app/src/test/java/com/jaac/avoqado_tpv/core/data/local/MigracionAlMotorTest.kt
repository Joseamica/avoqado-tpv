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
 * v48 y v50 a v52 (motor propio; la v49 es la cita de cada venta, `MigracionV49RoomTest`): las tablas de la libreta del motor
 * (`intentos`, `contadores`) viven en la base de la app. Sólo agrega: ninguna fila ni tabla de hoy cambia. Como las demás
 * migraciones del repo, se prueba en Robolectric abriendo una base creada con el esquema exportado (de `47.json` a `51.json`)
 * por `DatabaseModule`, que corre la cadena y valida el esquema de Room.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MigracionAlMotorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After fun close() { context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME) }

    @Test fun `a la 47 sube a la 52 sin tocar payment_attempts y las tablas del motor nacen vacias`() {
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
            assertThat(sql.version).isEqualTo(52) // la cadena sigue hasta la v52 (v49 la cita de cada venta, v50 a v52 motor propio)
            assertThat(sql.query(FILA, arrayOf(folio)).use(::columnas)).isEqualTo(antes)
            for (tabla in listOf("intentos", "contadores")) {
                assertThat(sql.query("SELECT COUNT(*) FROM $tabla").use { it.moveToFirst(); it.getInt(0) }).isEqualTo(0)
            }
            val identidad = sql.query("SELECT identity_hash FROM room_master_table").use { it.moveToFirst(); it.getString(0) }
            assertThat(identidad).isEqualTo(esquema("52.json").getString("identityHash"))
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

    /** Una terminal que ya cobró con el motor en la 48: su fila sube intacta y las columnas nuevas nacen en NULL. */
    @Test fun `f un intento de la 48 sube a la 52 intacto con las columnas nuevas en NULL`() {
        val folio = AttemptId.nuevo().valor
        val antes = crearBase("48.json") { old ->
            sembrarIntento(old, folio)
            old.rawQuery(INTENTO, arrayOf(folio)).use(::columnas)
        }

        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.readableDatabase
            assertThat(sql.version).isEqualTo(52)
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas))
                .isEqualTo(antes + mapOf("entrada" to null, "cierreDelChip" to null, "meses" to null, "tipoDeTarjeta" to null))
            val fila = sql.query("SELECT COUNT(*) FROM intentos").use { it.moveToFirst(); it.getInt(0) }
            assertThat(fila).isEqualTo(1)
        } finally { db.close() }
    }

    /** Correrla otra vez no truena, no repite columnas y no borra lo que ya se escribió en ellas. */
    @Test fun `g la migracion 49 a 50 es idempotente`() {
        val folio = AttemptId.nuevo().valor
        crearBase("49.json") { old -> sembrarIntento(old, folio) }
        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("UPDATE intentos SET entrada = 'CHIP', cierreDelChip = 'COMPLETA|OK:TC'")
            val antes = sql.query(INTENTO, arrayOf(folio)).use(::columnas)
            AvoqadoDatabase.MIGRATION_49_50.migrate(sql)
            AvoqadoDatabase.MIGRATION_49_50.migrate(sql)
            val nombres = sql.query("PRAGMA table_info(intentos)").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
            }
            assertThat(nombres.filter { it == "entrada" || it == "cierreDelChip" }).containsExactly("entrada", "cierreDelChip")
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes)
        } finally { db.close() }
    }

    /** Ninguna tabla se agrega, se quita ni cambia (columnas, llaves, índices); `intentos` sólo gana las dos columnas, al final. */
    @Test fun `h la 50 solo agrega dos columnas a intentos`() {
        val nueva = porTabla("50.json")
        val vieja = porTabla("49.json")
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

    /** Una terminal que ya estaba en la 49 (la cita de cada venta), con ventas por subir y cobros del motor: nada se pierde ni cambia. */
    @Test fun `i la 49 con ventas en la cola e intentos sube a la 52 sin perder nada`() {
        val (ventas, intentos) = crearBase("49.json") { old ->
            sembrarVentas(old)
            repeat(2) { sembrarIntento(old, AttemptId.nuevo().valor) }
            old.rawQuery(COLA, null).use(::filas) to old.rawQuery(INTENTOS, null).use(::filas)
        }
        assertThat(ventas.map { it["proximo_intento_en"] }).containsExactly(5000L, 0L, 9000L).inOrder()
        assertThat(intentos).hasSize(2)

        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.readableDatabase
            assertThat(sql.version).isEqualTo(52)
            assertThat(sql.query(COLA).use(::filas)).isEqualTo(ventas)
            assertThat(sql.query(INTENTOS).use(::filas))
                .isEqualTo(intentos.map { it + mapOf("entrada" to null, "cierreDelChip" to null, "meses" to null, "tipoDeTarjeta" to null) })
        } finally { db.close() }
    }

    /** Una terminal que ya cobró por chip en la 50: su venta sube intacta y de contado. Repetir la migración no borra un plazo. */
    @Test fun `j la 50 con una venta por chip sube a la 52 con meses en NULL y repetirla no cambia nada`() {
        val folio = AttemptId.nuevo().valor
        val antes = crearBase("50.json") { old ->
            sembrarIntento(old, folio)
            old.execSQL("UPDATE intentos SET entrada = 'CHIP', cierreDelChip = 'COMPLETA|OK:TC'")
            old.rawQuery(INTENTO, arrayOf(folio)).use(::columnas)
        }

        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.writableDatabase
            assertThat(sql.version).isEqualTo(52)
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes + mapOf("meses" to null, "tipoDeTarjeta" to null))

            sql.execSQL("UPDATE intentos SET meses = 3")
            AvoqadoDatabase.MIGRATION_50_51.migrate(sql)
            AvoqadoDatabase.MIGRATION_50_51.migrate(sql)
            val nombres = sql.query("PRAGMA table_info(intentos)").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
            }
            assertThat(nombres.filter { it == "meses" }).containsExactly("meses")
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes + mapOf("meses" to 3L, "tipoDeTarjeta" to null))
        } finally { db.close() }
    }

    /** Ninguna tabla se agrega, se quita ni cambia (columnas, llaves, índices); `intentos` sólo gana `meses`, al final. */
    @Test fun `k la 51 solo agrega meses a intentos`() {
        val nueva = porTabla("51.json")
        val vieja = porTabla("50.json")
        assertThat(nueva.keys).isEqualTo(vieja.keys)
        for ((tabla, entidad) in vieja - "intentos") {
            assertWithMessage(tabla).that(nueva.getValue(tabla).toString()).isEqualTo(entidad.toString())
        }
        val agregada = ", `meses` INTEGER, PRIMARY KEY"
        val ddl = nueva.getValue("intentos").getString("createSql")
        assertThat(ddl).contains(agregada)
        assertThat(ddl.replace(agregada, ", PRIMARY KEY")).isEqualTo(vieja.getValue("intentos").getString("createSql"))
        assertThat(indices(nueva.getValue("intentos"))).isEqualTo(indices(vieja.getValue("intentos")))
    }

    /** Hito 3: una terminal que cobró a meses en la 51 sube sin saber si fue débito. Repetir la migración no borra lo que ya se escribió. */
    @Test fun `l la 51 con una venta a meses sube a la 52 sin tipo de tarjeta y repetirla no cambia nada`() {
        val folio = AttemptId.nuevo().valor
        val antes = crearBase("51.json") { old ->
            sembrarIntento(old, folio)
            old.execSQL("UPDATE intentos SET entrada = 'CHIP', cierreDelChip = 'COMPLETA|OK:TC', meses = 3")
            old.rawQuery(INTENTO, arrayOf(folio)).use(::columnas)
        }

        val db = DatabaseModule.provideDatabase(context)
        try {
            val sql = db.openHelper.writableDatabase
            assertThat(sql.version).isEqualTo(52)
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes + mapOf("tipoDeTarjeta" to null))

            sql.execSQL("UPDATE intentos SET tipoDeTarjeta = 'DEBITO'")
            AvoqadoDatabase.MIGRATION_51_52.migrate(sql)
            AvoqadoDatabase.MIGRATION_51_52.migrate(sql)
            assertThat(sql.query(INTENTO, arrayOf(folio)).use(::columnas)).isEqualTo(antes + mapOf("tipoDeTarjeta" to "DEBITO"))
        } finally { db.close() }
    }

    /** Ninguna tabla se agrega, se quita ni cambia (columnas, llaves, índices); `intentos` sólo gana `tipoDeTarjeta`, al final. */
    @Test fun `m la 52 solo agrega tipoDeTarjeta a intentos`() {
        val nueva = porTabla("52.json")
        val vieja = porTabla("51.json")
        assertThat(nueva.keys).isEqualTo(vieja.keys)
        for ((tabla, entidad) in vieja - "intentos") {
            assertWithMessage(tabla).that(nueva.getValue(tabla).toString()).isEqualTo(entidad.toString())
        }
        val agregada = ", `tipoDeTarjeta` TEXT, PRIMARY KEY"
        val ddl = nueva.getValue("intentos").getString("createSql")
        assertThat(ddl).contains(agregada)
        assertThat(ddl.replace(agregada, ", PRIMARY KEY")).isEqualTo(vieja.getValue("intentos").getString("createSql"))
        assertThat(indices(nueva.getValue("intentos"))).isEqualTo(indices(vieja.getValue("intentos")))
    }

    /** Tres ventas de la cola como las deja la 49, cada una con su cita (datos sintéticos). */
    private fun sembrarVentas(old: SQLiteDatabase) = old.execSQL(
        "INSERT INTO pending_payments (reference_number, venue_id, staff_id, amount, tip, merchant_account_id, blumon_serial_number, " +
            "entry_mode, is_international, created_at, retry_count, sync_status, idempotency_key, payment_processor, claim_token, " +
            "claimed_at, acknowledged, proximo_intento_en) VALUES " +
            "('ref-1', 'venue-1', 'staff-1', '100.00', '0.00', 'cuenta-1', '', 'OTHER', 0, 1, 7, 'PENDING', 'k-1', 'BLUMON', NULL, NULL, 0, 5000), " +
            "('ref-2', 'venue-1', 'staff-1', '200.00', '20.00', 'cuenta-1', '', 'OTHER', 0, 2, 1, 'SYNCING', 'k-2', 'BLUMON', 'worker', 3000, 0, 0), " +
            "('ref-3', 'venue-1', 'staff-1', '300.00', '0.00', 'cuenta-1', '', 'OTHER', 0, 3, 10, 'FAILED', 'k-3', 'BLUMON', NULL, NULL, 1, 9000)",
    )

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

    private fun columnas(c: Cursor): Map<String, Any?> = filas(c).single()

    /** Cada fila columna por columna, con su tipo de SQLite (sin BLOB en estas tablas). */
    private fun filas(c: Cursor): List<Map<String, Any?>> = buildList {
        while (c.moveToNext()) add((0 until c.columnCount).associate { i ->
            c.getColumnName(i) to when (c.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                else -> c.getString(i)
            }
        })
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
        const val COLA = "SELECT * FROM pending_payments ORDER BY id"
        const val INTENTOS = "SELECT * FROM intentos ORDER BY attemptId"
    }
}
