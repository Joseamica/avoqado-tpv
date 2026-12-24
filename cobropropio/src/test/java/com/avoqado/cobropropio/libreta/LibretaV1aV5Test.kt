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
 * La base v1 de un aparato del laboratorio sube hasta la v5 por el constructor REAL ([LibretaDatabase.constructor], el que usan
 * `Libreta.abrir` y la PAX): `a` y `b` nunca le pasan migraciones. Room valida el esquema al abrir. Y el tramo v3 → v4 (bloque 3, meses
 * sin intereses) y v4 → v5 (hito 3, débito o crédito) solos, con la base que tenía la PAX en cada uno.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
// Sin Conscrypt: Robolectric lo registra como proveedor GLOBAL de la JVM y cambia el TLS de EnvioUnicoTest, que corre después.
@ConscryptMode(ConscryptMode.Mode.OFF)
class LibretaV1aV5Test {

    @get:Rule val carpeta = TemporaryFolder()
    @get:Rule val ayudante = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LibretaDatabase::class.java)

    private val context = ApplicationProvider.getApplicationContext<Context>()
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
        db = LibretaDatabase.constructor(context, archivo).allowMainThreadQueries().build()
    }

    @After fun cerrar() = db.close()

    private fun abierta(): SupportSQLiteDatabase = db.openHelper.readableDatabase

    @Test fun `a una base v1 con una fila APROBADO sube a v5 con el constructor real y la fila intacta con las columnas nuevas en NULL`() {
        val f = db.dao().buscar(folio)!!
        assertEquals(EstadoDelIntento.APROBADO, f.estado)
        assertEquals(12345L, f.operationNumber)
        assertNull(f.entrada)
        assertNull(f.cierreDelChip)
        assertNull(f.meses)
        assertNull(f.tipoDeTarjeta)
        val despues = abierta().query(FILA, arrayOf(folio)).use(::columnas)
        assertEquals(antes, despues.filterKeys { it in antes })
    }

    @Test fun `b las columnas nuevas son exactamente NUEVAS_EN_V5 y la identidad es la de 5 json`() {
        val sql = abierta()
        assertEquals(NUEVAS_EN_V5, sql.query(FILA, arrayOf(folio)).use(::columnas) - antes.keys)
        assertEquals(5, sql.version)
        assertEquals(esquema(5).getString("identityHash"), identidad(sql))
    }

    @Test fun `msi4 una libreta v3 con una venta por chip y un reverso a medias sube a la v4 intacta, y al arrancar se recupera igual`() {
        val porChip = venta(folio) + mapOf(
            "estado" to "APROBADO", "operationNumber" to 12345L, "autorizacion" to "A1B2C3", "codigo" to "00",
            "origenDeLaAprobacion" to "BANCO", "marca" to "MASTERCARD", "medio" to "PLASTICO", "lectorCierre" to "ACREDITADO",
            "entrada" to "CHIP", "cierreDelChip" to "COMPLETA|OK:TC",
        )
        // La terminal se actualizó con el primer reverso en camino: reclamado, sin respuesta y sin aviso al SERVIDOR todavía.
        val aMedias = AttemptId.nuevo()
        val reclamada = venta(aMedias.valor) + mapOf("estado" to "ENVIADO", "reverso" to "RECLAMADO", "reclamadoEnIso" to "2026-11-18T18:00:05Z")
        fun SupportSQLiteDatabase.poner(fila: Map<String, Any?>): Map<String, Any?> {
            execSQL("INSERT INTO intentos (${fila.keys.joinToString()}) VALUES (${fila.keys.joinToString { "?" }})", fila.values.toTypedArray())
            return query(FILA, arrayOf(fila["attemptId"])).use(::columnas)
        }
        val enV3 = ayudante.createDatabase(BASE, 3).use { v3 -> listOf(porChip, reclamada).map { v3.poner(it) } }

        ayudante.runMigrationsAndValidate(BASE, 4, true, LibretaDatabase.MIGRATION_3_4).use { v4 ->
            for (f in enV3) assertEquals(f + mapOf("meses" to null), v4.query(FILA, arrayOf(f["attemptId"])).use(::columnas))
        }

        // La misma fila en una libreta que nació en la v4: el arranque deja las dos iguales, con el aviso «pudo entrar» en cola.
        ayudante.createDatabase(SIN_SALTO, 4).use { it.poner(reclamada) }
        val (conSalto, sinSalto) = listOf(BASE, SIN_SALTO).map { nombre ->
            val libreta = Libreta(LibretaDatabase.constructor(context, context.getDatabasePath(nombre)).allowMainThreadQueries().build(), { 2_000L })
            assertEquals(nombre, listOf(aMedias), libreta.recuperarAlArrancar { emptyList() })
            libreta.buscar(aMedias)!!.also { libreta.cerrar() }
        }
        assertEquals(sinSalto, conSalto)
        assertEquals(EstadoDelReporte.PENDIENTE to ResultadoParaReportar.PUDO_ENTRAR, conSalto.reporte to conSalto.resultadoParaReportar)
        assertNull(conSalto.meses)
    }

    @Test fun `una libreta v4 con una venta a meses sube a la v5 intacta y sin tipo`() {
        val fila = venta(folio) + mapOf(
            "estado" to "APROBADO", "operationNumber" to 12345L, "autorizacion" to "A1B2C3", "codigo" to "00", "origenDeLaAprobacion" to "BANCO",
            "marca" to "MASTERCARD", "medio" to "PLASTICO", "lectorCierre" to "ACREDITADO", "entrada" to "CHIP", "cierreDelChip" to "COMPLETA|OK:TC",
            "meses" to 3L,
        )
        val enV4 = ayudante.createDatabase(EN_V4, 4).use { v4 ->
            v4.execSQL("INSERT INTO intentos (${fila.keys.joinToString()}) VALUES (${fila.keys.joinToString { "?" }})", fila.values.toTypedArray())
            v4.query(FILA, arrayOf(folio)).use(::columnas)
        }

        ayudante.runMigrationsAndValidate(EN_V4, 5, true, LibretaDatabase.MIGRATION_4_5).use { v5 ->
            assertEquals(enV4 + mapOf("tipoDeTarjeta" to null), v5.query(FILA, arrayOf(folio)).use(::columnas))
        }
    }

    private companion object {
        const val EN_V4 = "libreta-v4-a-v5.db"
        const val BASE = "libreta-v3-a-v4.db"
        const val SIN_SALTO = "libreta-v4.db"
        const val FILA = "SELECT * FROM intentos WHERE attemptId = ?"
        val NUEVAS_EN_V5: Map<String, Any?> =
            NUEVAS_EN_V2 + mapOf("entrada" to null, "cierreDelChip" to null, "meses" to null, "tipoDeTarjeta" to null)
    }
}
