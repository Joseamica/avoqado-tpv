package com.avoqado.cobropropio.libreta

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.NUEVAS_EN_V2
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.baseV1
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.columnas
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.esquema
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.identidad
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.insertar
import com.avoqado.cobropropio.libreta.LibretaV1aV2Test.Companion.venta
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * La base v1 de un aparato del laboratorio sube hasta la v4 por el constructor REAL ([LibretaDatabase.constructor], el que usan
 * `Libreta.abrir` y la PAX): `a` y `b` nunca le pasan migraciones. Room valida el esquema al abrir. Y el tramo v3 → v4 (bloque 3, meses
 * sin intereses) solo, con la base que hoy tiene la PAX.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
// Sin Conscrypt: Robolectric lo registra como proveedor GLOBAL de la JVM y cambia el TLS de EnvioUnicoTest, que corre después.
@ConscryptMode(ConscryptMode.Mode.OFF)
class LibretaV1aV3Test {

    @get:Rule val carpeta = TemporaryFolder()
    @get:Rule val ayudante = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibretaDatabase::class.java)

    private val folio = AttemptId.nuevo().valor
    private lateinit var db: LibretaDatabase
    private lateinit var antes: Map<String, Any?>

    @Before fun sembrar() {
        val archivo = File(carpeta.root, "libreta.db")
        baseV1(archivo) { v1 ->
            insertar(v1, venta(folio) + mapOf(
                "estado" to "APROBADO", "operationNumber" to 12345L, "autorizacion" to "A1B2C3", "codigo" to "00",
                "origenDeLaAprobacion" to "BANCO", "marca" to "VISA", "medio" to "PLASTICO",
            ))
            antes = v1.rawQuery(FILA, arrayOf(folio)).use(::columnas)
        }
        db = LibretaDatabase.constructor(ApplicationProvider.getApplicationContext<Context>(), archivo).allowMainThreadQueries().build()
    }

    @After fun cerrar() = db.close()

    private fun abierta(): SupportSQLiteDatabase = db.openHelper.readableDatabase

    @Test fun `a una base v1 con una fila APROBADO sube a v4 con el constructor real y la fila intacta con las columnas nuevas en NULL`() {
        val f = db.dao().buscar(folio)!!
        assertEquals(EstadoDelIntento.APROBADO, f.estado)
        assertEquals(12345L, f.operationNumber)
        assertNull(f.entrada)
        assertNull(f.cierreDelChip)
        assertNull(f.meses)
        val despues = abierta().query(FILA, arrayOf(folio)).use(::columnas)
        assertEquals(antes, despues.filterKeys { it in antes })
    }

    @Test fun `b las columnas nuevas son exactamente NUEVAS_EN_V4 y la identidad es la de 4 json`() {
        val sql = abierta()
        assertEquals(NUEVAS_EN_V4, sql.query(FILA, arrayOf(folio)).use(::columnas) - antes.keys)
        assertEquals(4, sql.version)
        assertEquals(esquema(4).getString("identityHash"), identidad(sql))
    }

    @Test fun `msi4 una libreta v3 con una venta por chip sube a la v4 intacta`() {
        val fila = venta(folio) + mapOf(
            "estado" to "APROBADO", "operationNumber" to 12345L, "autorizacion" to "A1B2C3", "codigo" to "00",
            "origenDeLaAprobacion" to "BANCO", "marca" to "MASTERCARD", "medio" to "PLASTICO", "lectorCierre" to "ACREDITADO",
            "entrada" to "CHIP", "cierreDelChip" to "COMPLETA|OK:TC",
        )
        val enV3 = ayudante.createDatabase(BASE, 3).use { v3 ->
            v3.execSQL("INSERT INTO intentos (${fila.keys.joinToString()}) VALUES (${fila.keys.joinToString { "?" }})", fila.values.toTypedArray())
            v3.query(FILA, arrayOf(folio)).use(::columnas)
        }

        val sql = ayudante.runMigrationsAndValidate(BASE, 4, true, LibretaDatabase.MIGRATION_3_4)

        assertEquals(enV3 + mapOf("meses" to null), sql.query(FILA, arrayOf(folio)).use(::columnas))
    }

    private companion object {
        const val BASE = "libreta-v3-a-v4.db"
        const val FILA = "SELECT * FROM intentos WHERE attemptId = ?"
        val NUEVAS_EN_V4: Map<String, Any?> = NUEVAS_EN_V2 + mapOf("entrada" to null, "cierreDelChip" to null, "meses" to null)
    }
}
