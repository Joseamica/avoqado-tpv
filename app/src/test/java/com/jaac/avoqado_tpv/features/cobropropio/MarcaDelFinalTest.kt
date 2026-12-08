package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.AlTerminarUnaVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelIntento.APROBADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SALIO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE_COBRO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.RECHAZADO
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.FINALES_DE_VENTA
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_HOST_RESPONDIO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_INDETERMINADO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * V12 v4: cada final de una venta del motor (y el compromiso de reversarla) deja su marca en la fila de la app, DENTRO de la
 * transacción de la libreta. Base de la app en memoria; las filas las prepara el ledger real (cada instancia es un proceso, así
 * que una fila no aparta el lector de la siguiente).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MarcaDelFinalTest {

    private lateinit var db: AvoqadoDatabase
    private lateinit var dao: PaymentAttemptDao
    private lateinit var marca: MarcaDelFinal

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.paymentAttemptDao()
        marca = MarcaDelFinal(dao)
    }

    @After fun cerrar() = db.close()

    private fun nuevoLedger() = PaymentAttemptLedger(dao, mockk(relaxed = true))

    /** Una venta del motor en `KERNEL_ACTIVO`, como la deja el ledger al entrar al lector. */
    private suspend fun filaDelMotor(ledger: PaymentAttemptLedger = nuevoLedger()): String {
        val folio = AttemptId.nuevo().valor
        assertTrue(ledger.openAttempt(folio, "venue-1", "BLUMON", 12_300, 0, "FAST", CONTEXTO))
        assertTrue(ledger.markKernelEntered(folio))
        return folio
    }

    /** Una venta en duda; con [cuarentena], la que el barrido puso en cuarentena por reloj. */
    private suspend fun enDuda(cuarentena: Boolean): String {
        val ledger = nuevoLedger()
        val folio = filaDelMotor(ledger)
        ledger.markIndeterminate(folio, "TIMEOUT")
        if (cuarentena) sql("UPDATE payment_attempts SET last_error = 'cuarentena_por_antiguedad' WHERE attempt_id = ?", folio)
        assertEquals(STATE_INDETERMINADO, dao.getById(folio)!!.state)
        return folio
    }

    private fun sql(consulta: String, vararg argumentos: Any?) = db.openHelper.writableDatabase.execSQL(consulta, argumentos)

    private fun venta(folio: String) = IntentoEntity(
        attemptId = folio, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300, vinculado = true,
        posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
        origen = Origen.VINCULADO_AL_POS,
    )

    private fun enviada(folio: String) = venta(folio).copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = 1)

    /** La fila de la libreta antes y en cada final de venta, como la escribe el motor. */
    private fun finalDe(folio: String, estado: EstadoDelIntento, bin: String? = "400000"): Pair<IntentoEntity, IntentoEntity> =
        when (estado) {
            NO_SALIO -> venta(folio) to venta(folio).copy(estado = NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO)
            APROBADO -> enviada(folio) to enviada(folio).copy(
                estado = APROBADO, operationNumber = 4_321_000L, autorizacion = "AUT123", marca = Marca.VISA, bin = bin, ultimos4 = "0010",
            )
            RECHAZADO -> enviada(folio) to enviada(folio).copy(estado = RECHAZADO, codigo = "51", leyenda = "FONDOS INSUFICIENTES")
            NO_SE_COBRO -> enviada(folio).copy(reverso = EstadoDelReverso.RECLAMADO).let {
                it to it.copy(estado = NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO)
            }
            else -> enviada(folio) to enviada(folio).copy(estado = estado)
        }

    /** Como la libreta: el gancho corre dentro de la transacción de la escritura. */
    private fun alTerminar(par: Pair<IntentoEntity, IntentoEntity>) =
        db.runInTransaction(Runnable { marca.alTerminar(par.first, par.second) })

    /** Lo que `Libreta.guardar` hace en cada escritura: la fila del motor y el gancho, en UNA transacción. */
    private fun escribirEnLaLibreta(previa: IntentoEntity, nueva: IntentoEntity, gancho: AlTerminarUnaVenta = marca) =
        db.runInTransaction(Runnable {
            check(db.libretaDao().actualizar(nueva) == 1)
            gancho.alTerminar(previa, nueva)
        })

    /** Las columnas que fija V12 v4; `regreso` = `sdk_returned_at` puesto. */
    private data class Renglon(
        val state: String, val lastError: String?, val hostApproved: Boolean?, val operationId: String?,
        val referenceNumber: String?, val authCode: String?, val maskedPan: String?, val cardBrand: String?,
        val entryMode: String?, val regreso: Boolean,
    )

    private fun PaymentAttemptEntity.renglon() =
        Renglon(state, lastError, hostApproved, operationId, referenceNumber, authCode, maskedPan, cardBrand, entryMode, sdkReturnedAt != null)

    private fun esperado(estado: EstadoDelIntento, folio: String, antes: PaymentAttemptEntity): Renglon {
        val descartada = Renglon(STATE_DESCARTADA, null, null, null, null, null, null, null, null, false)
        return when (estado) {
            APROBADO -> Renglon(
                STATE_HOST_RESPONDIO, antes.lastError, true, "4321000", folio, "AUT123", "400000******0010", "VISA", "CONTACTLESS", true,
            )
            RECHAZADO -> descartada.copy(lastError = antes.lastError, hostApproved = false)
            NO_SALIO -> descartada.copy(lastError = "motor_no_salio:INTERRUMPIDO")
            NO_SE_COBRO -> descartada.copy(lastError = "motor_reverso_confirmado")
            NO_SE -> descartada.copy(lastError = "motor_no_se")
            else -> error("$estado no es un final de venta")
        }
    }

    @Test fun `a cada final desde KERNEL_ACTIVO deja su renglon de V12`() = runBlocking<Unit> {
        for (estado in FINALES_DE_VENTA) {
            val folio = filaDelMotor()
            val antes = dao.getById(folio)!!
            val t0 = System.currentTimeMillis()
            alTerminar(finalDe(folio, estado))
            val fila = dao.getById(folio)!!
            assertEquals(estado.name, esperado(estado, folio, antes), fila.renglon())
            if (estado == APROBADO) assertTrue(fila.sdkReturnedAt!! in t0..System.currentTimeMillis())
        }
    }

    @Test fun `b desde INDETERMINADO, tambien en cuarentena, el aprobado sube y los negativos descartan con su motivo`() = runBlocking<Unit> {
        for (cuarentena in listOf(false, true)) for (estado in FINALES_DE_VENTA) {
            val folio = enDuda(cuarentena)
            val antes = dao.getById(folio)!!
            alTerminar(finalDe(folio, estado))
            assertEquals("$estado cuarentena=$cuarentena", esperado(estado, folio, antes), dao.getById(folio)!!.renglon())
        }
    }

    @Test fun `c con evidencia del SERVIDOR el no se y el no se cobro dan cero filas, sin lanzar`() = runBlocking<Unit> {
        val evidencias = listOf("server_processor_evidence = 'APPROVED'", "server_veto = 'VETO_DE_PRUEBA'", "server_payment_id = 'pago-1'")
        for (evidencia in evidencias) for (estado in listOf(NO_SE, NO_SE_COBRO)) {
            val folio = filaDelMotor()
            sql("UPDATE payment_attempts SET $evidencia WHERE attempt_id = ?", folio)
            val antes = dao.getById(folio)
            alTerminar(finalDe(folio, estado))
            assertEquals("$estado con $evidencia", antes, dao.getById(folio))
        }
    }

    @Test fun `d el aprobado con veto entra`() = runBlocking<Unit> {
        val folio = filaDelMotor()
        sql("UPDATE payment_attempts SET server_veto = 'VETO_DE_PRUEBA' WHERE attempt_id = ?", folio)
        alTerminar(finalDe(folio, APROBADO))
        val fila = dao.getById(folio)!!
        assertEquals(STATE_HOST_RESPONDIO, fila.state)
        assertEquals(true, fila.hostApproved)
        assertEquals("400000******0010", fila.maskedPan)
    }

    @Test fun `e sin fila no lanza ni la crea`() = runBlocking<Unit> {
        val folio = AttemptId.nuevo().valor
        for (estado in FINALES_DE_VENTA) alTerminar(finalDe(folio, estado))
        alTerminar(enviada(folio) to enviada(folio).copy(reverso = EstadoDelReverso.COMPROMETIDO))
        assertNull(dao.getById(folio))
    }

    @Test fun `f la marca y la transaccion se revierten juntas`() = runBlocking<Unit> {
        for (estado in FINALES_DE_VENTA) {
            val folio = filaDelMotor()
            val antes = dao.getById(folio)
            val (previa, nueva) = finalDe(folio, estado)
            val revertida = runCatching {
                db.runInTransaction(Runnable {
                    marca.alTerminar(previa, nueva)
                    throw IllegalStateException("la libreta revierte su escritura")
                })
            }
            assertTrue(revertida.isFailure)
            assertEquals(estado.name, antes, dao.getById(folio))
        }
    }

    @Test fun `g el mismo folio contra el ledger en dos hilos termina HOST_RESPONDIO y nunca se traba`() = runBlocking<Unit> {
        repeat(50) { vuelta ->
            val ledger = nuevoLedger()
            val folio = filaDelMotor(ledger)
            val (previa, nueva) = finalDe(folio, APROBADO)
            val salida = CyclicBarrier(2)
            val falla = AtomicReference<Throwable?>()
            val hilos = listOf(
                thread { runCatching { salida.await(); alTerminar(previa to nueva) }.onFailure { falla.set(it) } },
                thread { runCatching { salida.await(); runBlocking { ledger.markIndeterminate(folio, "TIMEOUT") } }.onFailure { falla.set(it) } },
            )
            hilos.forEach { it.join(10_000) }
            assertFalse("vuelta $vuelta trabada", hilos.any { it.isAlive })
            assertNull("vuelta $vuelta", falla.get())
            assertEquals("vuelta $vuelta", STATE_HOST_RESPONDIO, dao.getById(folio)!!.state)
        }
    }

    @Test fun `h sin BIN de seis el aprobado deja solo los ultimos cuatro`() = runBlocking<Unit> {
        val folio = filaDelMotor()
        alTerminar(finalDe(folio, APROBADO, bin = null))
        assertEquals("****0010", dao.getById(folio)!!.maskedPan)
    }

    @Test fun `i el aprobado deja tarjeta y regreso en la misma escritura y no agenda nada, y con cero filas ninguna`() = runBlocking<Unit> {
        val folio = filaDelMotor()
        val registrada = filaDelMotor()
        sql("UPDATE payment_attempts SET state = 'REGISTRADO' WHERE attempt_id = ?", registrada)
        val t0 = System.currentTimeMillis()
        mockkStatic(WorkManager::class)
        try {
            alTerminar(finalDe(folio, APROBADO))
            alTerminar(finalDe(registrada, APROBADO))
            verify(exactly = 0) { WorkManager.getInstance(any()) }
            @Suppress("DEPRECATION") verify(exactly = 0) { WorkManager.getInstance() }
        } finally {
            unmockkStatic(WorkManager::class)
        }
        val fila = dao.getById(folio)!!
        assertEquals(STATE_HOST_RESPONDIO, fila.state)
        assertEquals("400000******0010", fila.maskedPan)
        assertTrue(fila.sdkReturnedAt!! >= t0)
        assertEquals("la tarjeta y el regreso llevan la misma hora", fila.updatedAt, fila.sdkReturnedAt)
        val sinCambio = dao.getById(registrada)!!
        assertEquals("REGISTRADO", sinCambio.state)
        assertNull(sinCambio.maskedPan)
        assertNull(sinCambio.sdkReturnedAt)
    }

    @Test fun `j el compromiso suelta la venta en la misma transaccion y el no se cobro posterior da cero filas`() = runBlocking<Unit> {
        val libreta = db.libretaDao()
        val folio = filaDelMotor()
        val previa = enviada(folio)
        assertNotEquals(-1L, libreta.insertar(previa))
        val comprometida = previa.copy(reverso = EstadoDelReverso.COMPROMETIDO)

        // Si la escritura de la libreta se revierte, el compromiso y la marca se revierten juntos.
        val antes = dao.getById(folio)
        assertTrue(runCatching {
            db.runInTransaction(Runnable {
                escribirEnLaLibreta(previa, comprometida)
                throw IllegalStateException("se revierte")
            })
        }.isFailure)
        assertEquals(EstadoDelReverso.NINGUNO, libreta.buscar(folio)!!.reverso)
        assertEquals(antes, dao.getById(folio))

        escribirEnLaLibreta(previa, comprometida)
        assertEquals(EstadoDelReverso.COMPROMETIDO, libreta.buscar(folio)!!.reverso)
        val suelta = dao.getById(folio)!!
        assertEquals(STATE_DESCARTADA, suelta.state)
        assertEquals("motor_reversando", suelta.lastError)

        val noSeCobro = comprometida.copy(estado = NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO)
        escribirEnLaLibreta(comprometida, noSeCobro)
        assertEquals(NO_SE_COBRO, libreta.buscar(folio)!!.estado)
        assertEquals(suelta, dao.getById(folio))
    }

    @Test fun `k la contabilidad no frena el compromiso, y un final que falla revierte las dos filas`() = runBlocking<Unit> {
        val rota = MarcaDelFinal(object : PaymentAttemptDao by dao {
            override fun casWithErrorAhora(attemptId: String, expectedStates: List<String>, newState: String, now: Long, error: String?): Int =
                throw IllegalStateException("la base de la app no se deja escribir")
        })
        val libreta = db.libretaDao()

        val folio = filaDelMotor()
        val previa = enviada(folio).also { libreta.insertar(it) }
        val antes = dao.getById(folio)
        escribirEnLaLibreta(previa, previa.copy(reverso = EstadoDelReverso.COMPROMETIDO), rota)
        assertEquals(EstadoDelReverso.COMPROMETIDO, libreta.buscar(folio)!!.reverso)
        assertEquals(antes, dao.getById(folio))

        val otro = filaDelMotor()
        val previaDelOtro = enviada(otro).also { libreta.insertar(it) }
        val antesDelOtro = dao.getById(otro)
        assertTrue(runCatching { escribirEnLaLibreta(previaDelOtro, previaDelOtro.copy(estado = NO_SE), rota) }.isFailure)
        assertEquals(previaDelOtro, libreta.buscar(otro))
        assertEquals(antesDelOtro, dao.getById(otro))
    }

    @Test fun `l el pendiente no es compromiso, y comprometerse desde el pendiente suelta la venta`() = runBlocking<Unit> {
        val libreta = db.libretaDao()
        val folio = filaDelMotor()
        val anotada = venta(folio).also { assertNotEquals(-1L, libreta.insertar(it)) }
        val antes = dao.getById(folio)

        // Task 6: la venta sale con `PENDIENTE`; eso no suelta la venta de la app.
        val pendiente = enviada(folio).copy(reverso = EstadoDelReverso.PENDIENTE)
        escribirEnLaLibreta(anotada, pendiente)
        assertEquals(antes, dao.getById(folio))

        // El compromiso de verdad (el reclamo de la vuelta 1) sí la suelta, en la misma transacción.
        escribirEnLaLibreta(pendiente, pendiente.copy(reverso = EstadoDelReverso.RECLAMADO))
        val suelta = dao.getById(folio)!!
        assertEquals(STATE_DESCARTADA, suelta.state)
        assertEquals("motor_reversando", suelta.lastError)
    }

    private companion object {
        const val CONTEXTO = """{"cobradoPor":"MOTOR"}"""
    }
}
