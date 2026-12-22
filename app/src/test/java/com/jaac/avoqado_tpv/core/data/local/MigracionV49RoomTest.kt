package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.di.DatabaseModule
import com.jaac.avoqado_tpv.features.payment.data.repository.PaymentQueueRepositoryImpl
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * v48 → v49 (hz:ee73fffa:D1): `pending_payments.proximo_intento_en`, la cita de cada venta. Las ventas que ya estaban en la cola al
 * actualizar la app conservan estado, intentos, llave, reclamo y revisión, y quedan sin cita: se intentan al arrancar, como antes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MigracionV49RoomTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After fun close() { context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME) }

    @Test fun `la cola de la v48 conserva todo y lo pendiente puede subir ya`() = runTest {
        crearBase("48.json") { old ->
            old.execSQL(filaVieja("PENDIENTE", "PENDING", intentos = 7))
            old.execSQL(filaVieja("SUBIENDO", "SYNCING", intentos = 1, reclamo = "'worker'", reclamadaEn = Long.MAX_VALUE / 4))
            old.execSQL(filaVieja("REVISADA", "FAILED", intentos = 10, revisada = 1))
        }

        val db = DatabaseModule.provideDatabase(context)
        try {
            assertThat(db.openHelper.readableDatabase.version).isEqualTo(51)
            val dao = db.pendingPaymentDao()
            val filas = listOf("PENDIENTE", "SUBIENDO", "REVISADA").map { checkNotNull(dao.findByReference(it, "v1")) }
            assertThat(filas.map { listOf(it.syncStatus, it.retryCount, it.claimToken, it.acknowledged, it.idempotencyKey) }).isEqualTo(listOf(
                listOf("PENDING", 7, null, false, "k-PENDIENTE"),
                listOf("SYNCING", 1, "worker", false, "k-SUBIENDO"),
                listOf("FAILED", 10, null, true, "k-REVISADA"),
            ))
            assertThat(filas.map { it.proximoIntentoEn }).isEqualTo(listOf(0L, 0L, 0L))
            assertThat(PaymentQueueRepositoryImpl(dao).claimBatch(10).map { it.referenceNumber }).containsExactly("PENDIENTE")
        } finally { db.close() }
    }

    @Test fun `la migracion 48 a 49 es idempotente`() {
        crearBase("48.json") {}
        val db = DatabaseModule.provideDatabase(context)
        try {
            AvoqadoDatabase.MIGRATION_48_49.migrate(db.openHelper.writableDatabase)
            db.openHelper.readableDatabase.query("SELECT proximo_intento_en FROM pending_payments").close()
        } finally { db.close() }
    }

    private fun filaVieja(ref: String, estado: String, intentos: Int, reclamo: String = "NULL", reclamadaEn: Long? = null, revisada: Int = 0) =
        "INSERT INTO pending_payments (reference_number, venue_id, staff_id, amount, tip, merchant_account_id, blumon_serial_number, entry_mode, " +
            "is_international, created_at, retry_count, sync_status, idempotency_key, payment_processor, claim_token, claimed_at, acknowledged) " +
            "VALUES ('$ref','v1','s1','100.00','0.00','cma-1','','OTHER',0,1,$intentos,'$estado','k-$ref','BLUMON',$reclamo,$reclamadaEn,$revisada)"

    /** Crea en disco la base con el esquema exportado (app/schemas/…/<archivo>) y siembra filas. */
    private fun crearBase(archivo: String, sembrar: (SQLiteDatabase) -> Unit) {
        val schema = File("schemas/com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase/$archivo").let {
            if (it.exists()) it else File("app", it.path)
        }
        val definition = JSONObject(schema.readText()).getJSONObject("database")
        val file = context.getDatabasePath(AvoqadoDatabase.DATABASE_NAME)
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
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
}
