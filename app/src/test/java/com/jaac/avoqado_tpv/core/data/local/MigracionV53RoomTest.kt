package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.di.DatabaseModule
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** v52 → v53 (hz:47a60776:D2): `checadas_pendientes`, las entradas y salidas por subir. Es una tabla nueva: lo demás queda igual. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MigracionV53RoomTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After fun close() { context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME) }

    @Test fun `una terminal de la v52 conserva lo suyo y ya puede guardar una checada`() = runTest {
        crearBase("52.json") { old ->
            old.execSQL("INSERT INTO cached_time_entry (venue_id, staff_id, entry_id, status, clock_in_time, cached_at) VALUES ('v1','s1','t1','CLOCKED_IN','2026-12-28T09:00',1)")
        }
        val db = DatabaseModule.provideDatabase(context)
        try {
            assertThat(db.openHelper.readableDatabase.version).isEqualTo(53)
            assertThat(db.cachedTimeEntryDao().leer("v1", "s1")?.entryId).isEqualTo("t1")
            val checada = ChecadaPendienteEntity("k1", "v1", "slug", "s1", ENTRADA, firma = "f", ocurrioAt = 5, latitude = 19.4, accuracy = 12.5f)
            db.checadasPendientesDao().guardar(checada)
            assertThat(db.checadasPendientesDao().porLlave("k1")).isEqualTo(checada)
            AvoqadoDatabase.MIGRATION_52_53.migrate(db.openHelper.writableDatabase) // repetirla no borra nada
            assertThat(db.checadasPendientesDao().porLlave("k1")).isEqualTo(checada)
        } finally { db.close() }
    }

    @Test fun `la 53 solo agrega su tabla`() {
        val nueva = porTabla("53.json")
        val vieja = porTabla("52.json")
        assertThat(nueva.keys - vieja.keys).containsExactly("checadas_pendientes")
        for ((tabla, entidad) in vieja) assertWithMessage(tabla).that(nueva.getValue(tabla).toString()).isEqualTo(entidad.toString())
    }

    private fun esquema(archivo: String): JSONObject {
        val ruta = File("schemas/com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase/$archivo")
        return JSONObject((if (ruta.exists()) ruta else File("app", ruta.path)).readText()).getJSONObject("database")
    }

    private fun porTabla(archivo: String) = esquema(archivo).getJSONArray("entities").objetos().associateBy { it.getString("tableName") }

    private fun JSONArray.objetos() = (0 until length()).map(::getJSONObject)

    /** Crea en disco la base con el esquema exportado y siembra filas. */
    private fun crearBase(archivo: String, sembrar: (SQLiteDatabase) -> Unit) {
        val db = context.openOrCreateDatabase(AvoqadoDatabase.DATABASE_NAME, Application.MODE_PRIVATE, null)
        esquema(archivo).getJSONArray("entities").objetos().forEach { e ->
            val tabla = e.getString("tableName")
            db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", tabla))
            e.optJSONArray("indices")?.objetos()?.forEach { db.execSQL(it.getString("createSql").replace("\${TABLE_NAME}", tabla)) }
        }
        esquema(archivo).getJSONArray("setupQueries").let { q -> for (i in 0 until q.length()) db.execSQL(q.getString(i)) }
        sembrar(db)
        db.version = 52
        db.close()
    }
}
