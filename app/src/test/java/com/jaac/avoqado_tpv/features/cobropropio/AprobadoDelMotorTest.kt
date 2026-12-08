package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.FINALES_DE_VENTA
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * Punto 8 (Task 7): el aprobado del motor se registra en vivo con los MISMOS datos que registraría la recuperación de aprobados
 * desde la fila que deja `MarcaDelFinal` (a), y sin país del emisor (b). La venta corre en el VM real con el ledger y la libreta en
 * la misma base en memoria; el cobro es un doble que escribe la fila del motor como el motor (venta y `APROBADO`) y sale por
 * `salidaPorLaFilaDelMotor`, la misma lectura de la fila que usa la pantalla.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class AprobadoDelMotorTest {

    private val contexto = ApplicationProvider.getApplicationContext<Application>()
    private fun base() = Room.inMemoryDatabaseBuilder(contexto, AvoqadoDatabase::class.java).allowMainThreadQueries()
        .setQueryExecutor(Executor { it.run() }).setTransactionExecutor(Executor { it.run() }).build()

    private val db = base()
    private val marca = MarcaDelFinal(db.paymentAttemptDao())
    private val libreta = Libreta.sobre(db, db.libretaDao(), marca)

    /** Lo que recibió el registrador de Pago rápido: la tarjeta, la autorización y la referencia. */
    private data class Registro(val tarjeta: CardDetails, val autorizacion: String, val referencia: String)

    private fun registrador(registros: MutableList<Registro>): FastPaymentRecorder = mockk<FastPaymentRecorder>().also { fast ->
        coEvery { fast.recordPayment(any(), any(), any(), any()) } coAnswers {
            registros += Registro(secondArg(), thirdArg(), arg(3))
            Result.success(ArmadoDelMotor.recibo())
        }
    }

    @After fun cerrar() = db.close()

    /** Como la libreta: la fila y el gancho de la app en UNA transacción, con el gancho en un final nuevo o al comprometerse. */
    private fun escribir(folio: String, cambio: (IntentoEntity) -> IntentoEntity) = db.runInTransaction(Runnable {
        val base = db.libretaDao()
        val previa = base.buscar(folio)
        val nueva = cambio(previa ?: venta(folio))
        if (previa == null) check(base.insertar(nueva) != -1L) else check(base.actualizar(nueva) == 1)
        val final = nueva.estado in FINALES_DE_VENTA && previa?.estado != nueva.estado
        // Task 6: la misma regla que la libreta y MarcaDelFinal: pasar a PENDIENTE (o salir de él sin reverso) no es compromiso.
        val sinReverso = setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE)
        val compromiso = previa != null && previa.reverso in sinReverso && nueva.reverso !in sinReverso
        if (final || compromiso) marca.alTerminar(previa, nueva)
    })

    private fun venta(folio: String) = IntentoEntity(
        attemptId = folio, operacion = Operacion.VENTA, venueId = ArmadoDelMotor.VENUE, importeCentavos = 10_000, vinculado = false,
        posId = ArmadoDelMotor.POS_ID, serieBlumon = ArmadoDelMotor.SERIE, ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
        origen = Origen.LOCAL_SIN_SOLICITUD, creadoEnMs = 0,
    )

    /** La venta en vivo: devuelve lo que registró y la fila de la app tal como la dejó `MarcaDelFinal` (HOST_RESPONDIO). */
    private fun ventaEnVivo(): Pair<Registro, PaymentAttemptEntity> {
        val registros = mutableListOf<Registro>()
        val registro = RecordPaymentUseCase(registrador(registros), mockk(relaxed = true), mockk(relaxed = true), legacyShiftBoundaryFixture())
        val ledger = PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))
        val armado = ArmadoDelMotor(ledgerReal = ledger, registro = registro)
        var filaDeLaApp: PaymentAttemptEntity? = null
        try {
            coEvery { armado.cobro.cobrar(any(), any(), any()) } coAnswers {
                val solicitud = firstArg<SolicitudDeVenta>()
                val folio = solicitud.id.valor
                val alPaso = thirdArg<(PasoDelMotor) -> Unit>()
                alPaso(PasoDelMotor.PideTarjeta)
                escribir(folio) { it }
                alPaso(PasoDelMotor.Autorizando)
                escribir(folio) {
                    it.copy(
                        estado = EstadoDelIntento.APROBADO, operationNumber = 4_321_000L, autorizacion = "AUT123", marca = Marca.VISA,
                        bin = "400000", ultimos4 = "0010",
                    )
                }
                filaDeLaApp = db.paymentAttemptDao().getById(folio)
                salidaPorLaFilaDelMotor(
                    libreta, RelojDelCobro(Toque(solicitud.id, 0)), true, MutableSharedFlow(), CoroutineScope(Dispatchers.IO), {}, { 0L }, null,
                )
            }
            armado.metodoDePago()
            armado.vm.startPayment("100.00")
            armado.esperar("se registró el aprobado") { registros.isNotEmpty() }
        } finally {
            armado.cerrar()
        }
        val fila = checkNotNull(filaDeLaApp)
        assertEquals(PaymentAttemptEntity.STATE_HOST_RESPONDIO, fila.state)
        return registros.single() to fila
    }

    @Test fun `a el registro en vivo manda lo mismo que la recuperacion de esa fila`() {
        val (enVivo, fila) = ventaEnVivo()

        // La recuperación sobre la MISMA fila, en otra base (la de esta prueba ya la registró en vivo).
        val otra = base()
        try {
            val recuperados = mutableListOf<Registro>()
            runBlocking {
                otra.paymentAttemptDao().insert(fila)
                LedgerApprovalRecovery(otra.paymentAttemptDao(), registrador(recuperados), mockk(relaxed = true))
                    .recover(ArmadoDelMotor.VENUE, fila.createdAt + LedgerApprovalRecovery.ESPERA_MS + 1_000)
            }
            val recuperado = recuperados.single()
            assertEquals(recuperado.tarjeta.maskedPan, enVivo.tarjeta.maskedPan)
            assertEquals(recuperado.tarjeta.cardBrand, enVivo.tarjeta.cardBrand)
            assertEquals(recuperado.tarjeta.entryMode, enVivo.tarjeta.entryMode)
            assertEquals(recuperado.autorizacion, enVivo.autorizacion)
            assertEquals(recuperado.referencia, enVivo.referencia)
        } finally {
            otra.close()
        }
    }

    @Test fun `b el registro en vivo no lleva pais del emisor`() {
        val (enVivo, _) = ventaEnVivo()
        assertNull(enVivo.tarjeta.issuerCountryCode)
        assertNull(enVivo.tarjeta.issuerCountrySource)
    }
}
