package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.di.DatabaseModule
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowSystemProperties
import java.io.File
import java.util.Locale

/**
 * hz:f04f51bf:D1 — «Cobro guardado» tiene que estar en el disco cuando la pantalla lo dice. En WAL, Android 9 en adelante abre con
 * `synchronous=NORMAL`: un commit confirmado se puede perder si la terminal se apaga a la fuerza. Abre la base con [DatabaseModule],
 * como la app; una copia de su configuración no probaría nada.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [27, 28, 34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DiscoFirmeDeLaBaseTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val archivo get() = context.getDatabasePath(AvoqadoDatabase.DATABASE_NAME)

    /** Robolectric la abre sin sincronizar («OFF») para ir más rápido. Se quita: aquí cuenta el valor de fábrica de cada Android. */
    @Before fun comoEnLaTerminal() = ShadowSystemProperties.override("debug.sqlite.wal.syncmode", null)

    @After fun limpiar() {
        context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME)
    }

    @Test fun `la base de la app escribe firme`() = conLaBase { db ->
        db.openHelper.writableDatabase.query("PRAGMA journal_mode").use {
            it.moveToFirst()
            assertThat(it.getString(0).lowercase()).isEqualTo("wal")
        }
        assertThat(synchronous(db)).isEqualTo(FULL)
    }

    @Test fun `sigue firme al cerrarla y volver a abrirla`() {
        conLaBase { it.openHelper.writableDatabase }
        conLaBase { assertThat(synchronous(it)).isEqualTo(FULL) }
    }

    /** Al migrar, Room cierra y vuelve a abrir la base: así llega este cambio a las terminales que ya están en la calle. */
    @Test fun `escribe firme desde el arranque en que se actualiza`() {
        crearEnLaVersion(50)
        conLaBase { assertThat(synchronous(it)).isEqualTo(FULL) }
    }

    @Test fun `reconfigurar la conexion no la regresa`() = conLaBase { db ->
        with(db.openHelper.writableDatabase) {
            setForeignKeyConstraintsEnabled(false)
            setForeignKeyConstraintsEnabled(true)
            setLocale(Locale("es", "MX"))
            setMaxSqlCacheSize(50)
        }
        assertThat(synchronous(db)).isEqualTo(FULL)
    }

    /** Dentro de una transacción: en WAL, una lectura suelta puede ir a otra conexión, con su propio valor. */
    private fun synchronous(db: AvoqadoDatabase): Int = with(db.openHelper.writableDatabase) {
        beginTransaction()
        try {
            query("PRAGMA synchronous").use { it.moveToFirst(); it.getInt(0) }
        } finally {
            endTransaction()
        }
    }

    private fun conLaBase(bloque: (AvoqadoDatabase) -> Unit) {
        val db = DatabaseModule.provideDatabase(context)
        try {
            bloque(db)
        } finally {
            db.close()
        }
    }

    private fun crearEnLaVersion(version: Int) {
        val ruta = "schemas/${AvoqadoDatabase::class.java.name}/$version.json"
        val base = JSONObject(listOf(File(ruta), File("app/$ruta")).first { it.exists() }.readText()).getJSONObject("database")
        archivo.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(archivo, null).use { db ->
            val tablas = base.getJSONArray("entities")
            for (i in 0 until tablas.length()) {
                val tabla = tablas.getJSONObject(i)
                val nombre = tabla.getString("tableName")
                db.execSQL(tabla.getString("createSql").replace("\${TABLE_NAME}", nombre))
                val indices = tabla.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", nombre))
                }
            }
            val identidad = base.getJSONArray("setupQueries")
            for (i in 0 until identidad.length()) db.execSQL(identidad.getString(i))
            db.version = version
        }
    }

    private companion object {
        const val FULL = 2
    }
}
