package com.avoqado.cobropropio.libreta

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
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
 * Bloque 2 (chip con NIP): la base v1 de un aparato del laboratorio sube hasta la v3 por el constructor REAL
 * ([LibretaDatabase.constructor], el que usan `Libreta.abrir` y la PAX): la prueba nunca le pasa migraciones. Room valida el
 * esquema al abrir.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
// Sin Conscrypt: Robolectric lo registra como proveedor GLOBAL de la JVM y cambia el TLS de EnvioUnicoTest, que corre después.
@ConscryptMode(ConscryptMode.Mode.OFF)
class LibretaV1aV3Test {

    @get:Rule val carpeta = TemporaryFolder()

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

    @Test fun `a una base v1 con una fila APROBADO sube a v3 con el constructor real y la fila intacta con las dos columnas en NULL`() {
        val f = db.dao().buscar(folio)!!
        assertEquals(EstadoDelIntento.APROBADO, f.estado)
        assertEquals(12345L, f.operationNumber)
        assertNull(f.entrada)
        assertNull(f.cierreDelChip)
        val despues = abierta().query(FILA, arrayOf(folio)).use(::columnas)
        assertEquals(antes, despues.filterKeys { it in antes })
    }

    @Test fun `b las columnas nuevas son exactamente NUEVAS_EN_V3 y la identidad es la de 3 json`() {
        val sql = abierta()
        assertEquals(NUEVAS_EN_V3, sql.query(FILA, arrayOf(folio)).use(::columnas) - antes.keys)
        assertEquals(3, sql.version)
        assertEquals(esquema(3).getString("identityHash"), identidad(sql))
    }

    private companion object {
        const val FILA = "SELECT * FROM intentos WHERE attemptId = ?"
        val NUEVAS_EN_V3: Map<String, Any?> = NUEVAS_EN_V2 + mapOf("entrada" to null, "cierreDelChip" to null)
    }
}
