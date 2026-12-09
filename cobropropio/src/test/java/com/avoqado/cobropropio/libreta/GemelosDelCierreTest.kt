package com.avoqado.cobropropio.libreta

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import com.avoqado.cobropropio.libreta.EstadoDelIntento as E
import com.avoqado.cobropropio.libreta.EstadoDelRegistro as Reg
import com.avoqado.cobropropio.libreta.EstadoDelReverso as R

/**
 * Task 11 (§8.5): [SQL_MOTOR_OBLIGA] es el gemelo exacto de [obligaAlCierre]. La Caja de la app lo lee en SQL y la cajera lo
 * lee en Kotlin: si se separan, el cierre bloquea por un folio que la pantalla da por terminado (o al revés).
 * Cada renglón de la tabla de la Task 2, y luego todas las combinaciones de las columnas que la regla lee.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class GemelosDelCierreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val base = Room.inMemoryDatabaseBuilder(context, LibretaDatabase::class.java).allowMainThreadQueries().build()
    private val sql = base.openHelper.writableDatabase

    @After fun cerrar() = base.close()

    private fun fila(
        estado: E, reverso: R = R.NINGUNO, reversoSalio: Boolean = false, registro: Reg? = null,
        evidencia: EvidenciaDelServidor? = null, id: String = "a",
    ) = IntentoEntity(
        attemptId = id, operacion = Operacion.VENTA, venueId = "v", importeCentavos = 100, vinculado = true, posId = "p",
        serieBlumon = "s", ambiente = Ambiente.SANDBOX, versionSdk = "1", origen = Origen.VINCULADO_AL_POS,
        estado = estado, reverso = reverso, reversoSalio = reversoSalio, registro = registro, servidorEvidencia = evidencia,
    )

    /** La fila sola en la tabla: ¿la cuenta el SQL? */
    private fun cuentaElSql(f: IntentoEntity): Boolean {
        sql.execSQL("DELETE FROM intentos")
        base.dao().insertar(f)
        return sql.query("SELECT COUNT(*) FROM intentos WHERE $SQL_MOTOR_OBLIGA").use { it.moveToFirst(); it.getInt(0) } == 1
    }

    private fun gemelos(f: IntentoEntity, esperado: Boolean) {
        assertEquals("obligaAlCierre($f)", esperado, obligaAlCierre(f))
        assertEquals("SQL_MOTOR_OBLIGA($f)", esperado, cuentaElSql(f))
    }

    // ── La tabla de la Task 2, renglón por renglón ──────────────────────────────────────────────────────────────────────

    @Test fun anotado() = gemelos(fila(E.ANOTADO), true)
    @Test fun noSalio() = gemelos(fila(E.NO_SALIO), false)
    @Test fun rechazado() = gemelos(fila(E.RECHAZADO), false)
    @Test fun enviadoPendiente() = gemelos(fila(E.ENVIADO, R.PENDIENTE), true)
    @Test fun aprobadoRegistroPendiente() = gemelos(fila(E.APROBADO, registro = Reg.PENDIENTE), true)
    @Test fun aprobadoRegistrado() = gemelos(fila(E.APROBADO, registro = Reg.REGISTRADO), false)
    @Test fun aprobadoHeredadaRegistroNull() = gemelos(fila(E.APROBADO), false)
    @Test fun enviadoNingunoFilaVieja() = gemelos(fila(E.ENVIADO, R.NINGUNO), true)
    @Test fun enviadoReclamadoSinSalir() = gemelos(fila(E.ENVIADO, R.RECLAMADO), true)
    @Test fun enviadoComprometidoONoConcluyenteComoReclamado() {
        for (r in listOf(R.COMPROMETIDO, R.NO_CONCLUYENTE)) for (salio in listOf(false, true)) gemelos(fila(E.ENVIADO, r, salio), !salio)
    }
    @Test fun enviadoReclamadoYSalido() = gemelos(fila(E.ENVIADO, R.RECLAMADO, true), false)
    @Test fun noSeCobro() = gemelos(fila(E.NO_SE_COBRO), false)
    @Test fun noSeConReversoSalido() = gemelos(fila(E.NO_SE, reversoSalio = true), false)
    @Test fun noSeSinReverso() = gemelos(fila(E.NO_SE), false)
    @Test fun evidenciaDelServidorManda() {
        for (e in E.values()) for (reg in listOf(null, Reg.PENDIENTE, Reg.REGISTRADO)) {
            gemelos(fila(e, registro = reg, evidencia = EvidenciaDelServidor.APROBADO), reg != Reg.REGISTRADO)
        }
    }
    @Test fun enviadoHuerfanaSegunElReverso() {
        for (salio in listOf(false, true)) gemelos(fila(E.ENVIADO, R.RECLAMADO, salio), !salio)
    }

    // ── Todas las combinaciones de lo que la regla lee, en una sola tabla ───────────────────────────────────────────────

    @Test fun `todas las combinaciones dan lo mismo en SQL y en Kotlin`() {
        val filas = buildList {
            var n = 0
            for (e in E.values()) for (r in R.values()) for (salio in listOf(false, true))
                for (reg in listOf(null) + Reg.values()) for (ev in listOf(null) + EvidenciaDelServidor.values())
                    add(fila(e, r, salio, reg, ev, id = "f${n++}"))
        }
        filas.forEach { base.dao().insertar(it) }
        val delSql = sql.query("SELECT attemptId FROM intentos WHERE $SQL_MOTOR_OBLIGA").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
        assertEquals(filas.size, sql.query("SELECT COUNT(*) FROM intentos").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(filas.filter(::obligaAlCierre).map { it.attemptId }.toSet(), delSql)
    }
}
