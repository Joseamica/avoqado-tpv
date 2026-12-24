package com.avoqado.cobropropio.libreta

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.avoqado.cobropropio.dominio.AttemptId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * Task 1: la libreta del laboratorio (la PAX, `cobro_propio.db`) es una base v1 que ya existe en un aparato. Aquí, el tramo v1 → v2
 * solo: el constructor REAL ya abre la v5, así que su cadena completa la prueba [LibretaV1aV5Test].
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
// Sin Conscrypt: Robolectric lo registra como proveedor GLOBAL de la JVM y cambia el TLS de EnvioUnicoTest, que corre después.
@ConscryptMode(ConscryptMode.Mode.OFF)
class LibretaV1aV2Test {

    @get:Rule val ayudante = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibretaDatabase::class.java)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val archivo = context.getDatabasePath(BASE)

    @Test fun `a una base v1 con una fila RECLAMADO sube a v2 sin perderla`() {
        val folio = AttemptId.nuevo().valor
        baseV1(archivo) { db ->
            insertar(db, venta(folio) + mapOf(
                "estado" to "ENVIADO", "reverso" to "RECLAMADO", "pudoEntrar" to 1, "reclamadoEnIso" to "2026-11-18T18:00:05Z",
                "reporte" to "PENDIENTE", "resultadoParaReportar" to "PUDO_ENTRAR",
            ))
        }

        // Por SQL: el DAO de hoy es el de la v5.
        val f = subirAV2().query("SELECT * FROM intentos WHERE attemptId = ?", arrayOf(folio)).use(::columnas)

        assertEquals(EstadoDelIntento.ENVIADO.name, f["estado"])
        assertEquals(EstadoDelReverso.RECLAMADO.name, f["reverso"])
        assertEquals(1L, f["pudoEntrar"])
        assertEquals("2026-11-18T18:00:05Z", f["reclamadoEnIso"])
        assertEquals(EstadoDelReporte.PENDIENTE.name, f["reporte"])
        assertEquals(ResultadoParaReportar.PUDO_ENTRAR.name, f["resultadoParaReportar"])
        assertEquals(0L, f.getValue("reversoSalio"))
        assertEquals(0L, f.getValue("registroIntentos"))
    }

    @Test fun `b el esquema v2 exportado coincide con lo que deja la migracion`() {
        ayudante.createDatabase(BASE, 1).close()
        val sql = subirAV2()
        assertEquals(2, sql.version)
        assertEquals(esquema(2).getString("identityHash"), identidad(sql))
    }

    /** C17 (antes Task 12 c): una base v1 con un reporte entregado, una cancelación (T9) y un contador conserva todo. */
    @Test fun `c la v1 con un reporte entregado, una cancelacion T9 y un contador conserva todo`() {
        val entregado = AttemptId.nuevo().valor
        val aprobada = AttemptId.nuevo().valor
        val cancelacion = AttemptId.nuevo().valor
        val filas = listOf(entregado, aprobada, cancelacion)
        val antes = mutableMapOf<String, Map<String, Any?>>()
        var contadorAntes: Map<String, Any?> = emptyMap()
        baseV1(archivo) { db ->
            insertar(db, venta(entregado) + mapOf(
                "estado" to "NO_SE_COBRO", "reverso" to "CONFIRMADO", "pudoEntrar" to 1, "ultimoCodigoReverso" to "00",
                "reporte" to "ENTREGADO", "resultadoParaReportar" to "CONFIRMADO", "codigoParaReportar" to "00",
                "horaObservadaIso" to "2026-11-18T18:00:07Z", "estadoEnServidor" to "REVERSED", "ksnBase" to KSN,
                "contadorUsado" to 7L, "enviadoEnMs" to 1_500L,
            ))
            insertar(db, venta(aprobada) + mapOf(
                "estado" to "APROBADO", "operationNumber" to 12345L, "autorizacion" to "A1B2C3", "codigo" to "00",
                "origenDeLaAprobacion" to "BANCO", "marca" to "VISA", "medio" to "PLASTICO",
            ))
            insertar(db, venta(cancelacion) + mapOf(
                "operacion" to "CANCELACION", "operacionOriginal" to aprobada, "estado" to "CANCELADA", "operationNumber" to 22222L,
                "codigo" to "00",
            ))
            db.insertOrThrow("contadores", null, ContentValues().apply { put("ksnBaseHex", KSN); put("siguiente", 8L) })
            for (id in filas) antes[id] = db.rawQuery("SELECT * FROM intentos WHERE attemptId = ?", arrayOf(id)).use(::columnas)
            contadorAntes = db.rawQuery("SELECT * FROM contadores", null).use(::columnas)
        }

        val sql = subirAV2()

        for (id in filas) {
            val despues = sql.query("SELECT * FROM intentos WHERE attemptId = ?", arrayOf(id)).use(::columnas)
            assertEquals(id, antes.getValue(id), despues.filterKeys { it in antes.getValue(id) })
            assertEquals(id, NUEVAS_EN_V2, despues - antes.getValue(id).keys)
        }
        assertEquals(contadorAntes, sql.query("SELECT * FROM contadores").use(::columnas))
    }

    /** La base v1 de [BASE] subida a v2 SÓLO por `MIGRATION_1_2` y validada contra `2.json` (columnas, índices y que no sobre ninguna tabla). */
    private fun subirAV2(): SupportSQLiteDatabase = ayudante.runMigrationsAndValidate(BASE, 2, true, LibretaDatabase.MIGRATION_1_2)

    internal companion object {
        private const val BASE = "libreta-v1-a-v2.db"
        /** Un número de serie de llaves (no es dato de tarjeta), con la forma que pide la libreta. */
        private const val KSN = "FFFF9876543210E00000"

        /** Lo que una fila v1 trae en las 13 columnas de v2: nada, salvo las dos NOT NULL con su valor por omisión. */
        val NUEVAS_EN_V2: Map<String, Any?> = mapOf(
            "shiftMembership" to null, "localShiftSessionId" to null, "cashDrawerSessionId" to null, "serverShiftId" to null,
            "contextoJson" to null, "creadoEnParedMs" to null, "registro" to null, "registroIntentos" to 0L,
            "registroArriendoHastaMs" to null, "reversoSalio" to 0L, "lectorCierre" to null, "servidorEvidencia" to null,
            "servidorPagoId" to null, "registroRecibo" to null,
        )

        fun venta(id: String): Map<String, Any?> = mapOf(
            "attemptId" to id, "operacion" to "VENTA", "venueId" to "venue-1", "importeCentavos" to 12_300L, "vinculado" to 1,
            "posId" to "pos-1", "serieBlumon" to "serie-1", "ambiente" to "SANDBOX", "versionSdk" to "1.0", "origen" to "VINCULADO_AL_POS",
            "estado" to "ANOTADO", "reverso" to "NINGUNO", "pudoEntrar" to 0, "reporte" to "NO_APLICA", "vinculoAcreditadoPorPermiso" to 0,
            "cortarAntesDeSalir" to 0, "procesoId" to "p1", "creadoEnMs" to 1_000L, "actualizadoEnMs" to 1_000L,
        )

        fun insertar(db: SQLiteDatabase, fila: Map<String, Any?>) {
            val valores = ContentValues()
            for ((k, v) in fila) when (v) {
                null -> valores.putNull(k)
                is String -> valores.put(k, v)
                is Int -> valores.put(k, v)
                is Long -> valores.put(k, v)
                else -> error("tipo de $k")
            }
            db.insertOrThrow("intentos", null, valores)
        }

        /** Crea en [archivo] una base v1 con el DDL de `1.json` (tablas, índices y la huella de Room) y siembra filas. */
        fun baseV1(archivo: File, sembrar: (SQLiteDatabase) -> Unit) {
            val v1 = esquema(1)
            archivo.parentFile!!.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(archivo, null).use { db ->
                val entidades = v1.getJSONArray("entities")
                for (i in 0 until entidades.length()) {
                    val e = entidades.getJSONObject(i)
                    val tabla = e.getString("tableName")
                    db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", tabla))
                    val indices = e.optJSONArray("indices") ?: JSONArray()
                    for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tabla))
                }
                db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                db.execSQL("INSERT INTO room_master_table VALUES (42, ?)", arrayOf(v1.getString("identityHash")))
                db.version = 1
                sembrar(db)
            }
        }

        fun esquema(version: Int): JSONObject =
            JSONObject(File("schemas/com.avoqado.cobropropio.libreta.LibretaDatabase/$version.json").readText()).getJSONObject("database")

        fun identidad(sql: SupportSQLiteDatabase): String =
            sql.query("SELECT identity_hash FROM room_master_table").use { it.moveToFirst(); it.getString(0) }

        /** La fila columna por columna, con su tipo de SQLite. */
        fun columnas(c: Cursor): Map<String, Any?> {
            check(c.moveToFirst() && c.count == 1)
            return (0 until c.columnCount).associate { i ->
                c.getColumnName(i) to when (c.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    else -> c.getString(i)
                }
            }
        }
    }
}
