package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.libreta.AlTerminarUnaVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.crearMotorDeCobro
import com.avoqado.cobropropio.servidor.CredencialDelServidor
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration

/**
 * La unión REAL de `:app`: la base de la app en memoria, `MarcaDelFinal`, `Libreta.sobre` y el motor armado por la fábrica
 * pública. `recuperar()` cierra lo que dejó otro proceso y la marca entra en la MISMA transacción. Con filas `ANOTADO` y
 * `ENVIADO` sin reverso no llama a Blumon ni al SERVIDOR (no hay reportes pendientes).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MotorRecuperaSobreLaBaseTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AvoqadoDatabase

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun cerrar() = db.close()

    private fun motor(gancho: AlTerminarUnaVenta): MotorDeCobro = crearMotorDeCobro(
        context, IDENTIDAD, LECTOR, RED, CredencialDelCliente("usuario-de-prueba", "clave-de-prueba"), "https://api.ejemplo.invalid/",
        SIN_SESION, null, SecretKeySpec(ByteArray(32) { 5 }, "HmacSHA256"), Libreta.sobre(db, db.libretaDao(), gancho),
    )

    /** La fila de la app como la deja el ledger al entrar al lector, y la del motor de OTRO proceso, que murió. */
    private suspend fun ventaDeOtroProceso(estado: EstadoDelIntento): String {
        val folio = AttemptId.nuevo().valor
        val ledger = PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))
        assertTrue(ledger.openAttempt(folio, "venue-1", "BLUMON", 12_300, 0, "FAST", """{"cobradoPor":"MOTOR"}"""))
        assertTrue(ledger.markKernelEntered(folio))
        val intento = IntentoEntity(
            attemptId = folio, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300, vinculado = true,
            posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
            origen = Origen.VINCULADO_AL_POS, estado = estado, procesoId = "otro-proceso",
            enviadoEnMs = if (estado == EstadoDelIntento.ENVIADO) 1L else null,
        )
        check(db.libretaDao().insertar(intento) > 0)
        return folio
    }

    @Test fun `a recuperar cierra un ANOTADO viejo y su marca en la misma transaccion`() = runBlocking<Unit> {
        val folio = ventaDeOtroProceso(EstadoDelIntento.ANOTADO)

        assertEquals(listOf(AttemptId(folio)), motor(MarcaDelFinal(db.paymentAttemptDao())).recuperar())

        val intento = db.libretaDao().buscar(folio)!!
        assertEquals(EstadoDelIntento.NO_SALIO, intento.estado)
        assertEquals(MotivoNoSalio.INTERRUMPIDO, intento.motivoNoSalio)
        val fila = db.paymentAttemptDao().getById(folio)!!
        assertEquals(STATE_DESCARTADA, fila.state)
        assertEquals("motor_no_salio:INTERRUMPIDO", fila.lastError)
    }

    @Test fun `b si la marca lanza, ninguna de las dos cambia`() = runBlocking<Unit> {
        val folio = ventaDeOtroProceso(EstadoDelIntento.ANOTADO)
        val marca = MarcaDelFinal(db.paymentAttemptDao())
        val rota = AlTerminarUnaVenta { previa, nueva ->
            marca.alTerminar(previa, nueva)
            throw IllegalStateException("falla despues de la marca")
        }

        assertTrue(runCatching { motor(rota).recuperar() }.isFailure)

        assertEquals(EstadoDelIntento.ANOTADO, db.libretaDao().buscar(folio)!!.estado)
        val fila = db.paymentAttemptDao().getById(folio)!!
        assertEquals(STATE_KERNEL_ACTIVO, fila.state)
        assertEquals(null, fila.lastError)
    }

    @Test fun `c recuperar cierra un ENVIADO viejo como NO_SE y la fila de la app queda DESCARTADA con motor_no_se`() = runBlocking<Unit> {
        val folio = ventaDeOtroProceso(EstadoDelIntento.ENVIADO)

        assertEquals(listOf(AttemptId(folio)), motor(MarcaDelFinal(db.paymentAttemptDao())).recuperar())

        assertEquals(EstadoDelIntento.NO_SE, db.libretaDao().buscar(folio)!!.estado)
        val fila = db.paymentAttemptDao().getById(folio)!!
        assertEquals(STATE_DESCARTADA, fila.state)
        assertEquals("motor_no_se", fila.lastError)
    }

    private companion object {
        val IDENTIDAD = Identidad(null, "4321", "1234567890", "SERIE00099", "A910S", "tpv-prueba", Ambiente.SANDBOX)

        /** `recuperar()` nunca lee una tarjeta. */
        val LECTOR = object : LectorDeTarjeta {
            override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long) = ResultadoDeLectura.Vencida(CierreDelLector.NO_SE_ABRIO)
            override fun soltar(folio: AttemptId) = CierreDelLector.NO_SE_ABRIO
        }

        val RED = object : Red {
            override fun hayRed() = true
        }

        /** Sin sesión: nada aquí llega al SERVIDOR. */
        val SIN_SESION = object : CredencialDelServidor {
            override fun vigente(): String? = null
            override suspend fun renovar(rechazado: String, espera: Duration): String? = null
        }
    }
}
