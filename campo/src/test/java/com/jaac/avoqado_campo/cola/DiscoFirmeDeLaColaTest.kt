package com.jaac.avoqado_campo.cola

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowSystemProperties

/**
 * hz:f04f51bf:D4 — lo que la app dice que guardó tiene que estar en el disco. En WAL, Android 9 en adelante abre con
 * `synchronous=NORMAL`: un commit confirmado se puede perder si el celular se apaga de golpe. Abre la base con [ColaModule], como la app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 28, 34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DiscoFirmeDeLaColaTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), BaseDeCampo::class.java)
    private val context = ApplicationProvider.getApplicationContext<Application>()

    /** Robolectric la abre sin sincronizar («OFF») para ir más rápido. Se quita: aquí cuenta el valor de fábrica de cada Android. */
    @Before fun comoEnElCelular() = ShadowSystemProperties.override("debug.sqlite.wal.syncmode", null)

    @After fun limpiar() {
        context.deleteDatabase(NOMBRE)
    }

    @Test fun `la cola escribe firme, tambien al volver a abrirla`() = repeat(2) {
        conLaBase { db ->
            db.openHelper.writableDatabase.query("PRAGMA journal_mode").use {
                it.moveToFirst()
                assertEquals("wal", it.getString(0).lowercase())
            }
            assertEquals(FULL, synchronous(db))
        }
    }

    /** Al migrar, Room cierra y vuelve a abrir la base. */
    @Test fun `escribe firme desde el arranque en que migra de la version 1`() {
        helper.createDatabase(NOMBRE, 1).close()
        conLaBase {
            assertEquals(FULL, synchronous(it))
            assertEquals(2, it.openHelper.writableDatabase.version)
        }
    }

    /** Dentro de una transacción: en WAL, una lectura suelta puede ir a otra conexión, con su propio valor. */
    private fun synchronous(db: BaseDeCampo): Int = with(db.openHelper.writableDatabase) {
        beginTransaction()
        try {
            query("PRAGMA synchronous").use { it.moveToFirst(); it.getInt(0) }
        } finally {
            endTransaction()
        }
    }

    private fun conLaBase(bloque: (BaseDeCampo) -> Unit) {
        val db = ColaModule.proveerBase(context)
        try {
            bloque(db)
        } finally {
            db.close()
        }
    }

    private companion object {
        const val NOMBRE = "campo.db"
        const val FULL = 2
    }
}
