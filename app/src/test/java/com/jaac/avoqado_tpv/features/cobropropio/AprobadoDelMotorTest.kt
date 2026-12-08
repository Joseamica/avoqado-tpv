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
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.FINALES_DE_VENTA
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import io.mockk.coEvery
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
 * Punto 8 (Task 7) y Task 16 (DP7): el aprobado del motor se registra en vivo con el MISMO POST `/fast` por folio que la
 * recuperación de los aprobados del motor (`registrarYa` → `registrarFolio`), con el contexto que el VM congeló en la solicitud (a),
 * sin país del emisor (b) y sin ninguna fila en `payment_attempts` (c). La venta corre en el VM real con la libreta en la base en
 * memoria; el cobro es un doble que escribe la fila del motor como el motor (la caja de la solicitud, la venta y `APROBADO`) y sale por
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

    private fun recuperacion(en: AvoqadoDatabase, libretaDelMotor: Libreta, registros: MutableList<Registro>) = LedgerApprovalRecovery(
        en.paymentAttemptDao(), registrador(registros), mockk(relaxed = true),
        libretaDelMotor = { libretaDelMotor }, daoDelMotor = { en.libretaDao() },
    )

    @After fun cerrar() = db.close()

    /** Como la libreta: la fila y el gancho de la app en UNA transacción, con el gancho en un final nuevo o al comprometerse. */
    private fun escribir(folio: String, alta: () -> IntentoEntity, cambio: (IntentoEntity) -> IntentoEntity) = db.runInTransaction(Runnable {
        val base = db.libretaDao()
        val previa = base.buscar(folio)
        val nueva = cambio(previa ?: alta())
        if (previa == null) check(base.insertar(nueva) != -1L) else check(base.actualizar(nueva) == 1)
        val final = nueva.estado in FINALES_DE_VENTA && previa?.estado != nueva.estado
        // Task 6: la misma regla que la libreta y MarcaDelFinal: pasar a PENDIENTE (o salir de él sin reverso) no es compromiso.
        val sinReverso = setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE)
        val compromiso = previa != null && previa.reverso in sinReverso && nueva.reverso !in sinReverso
        if (final || compromiso) marca.alTerminar(previa, nueva)
    })

    /** Lo que anota el motor: la venta con la caja y el contexto que el VM puso en la solicitud (DP3). */
    private fun venta(s: SolicitudDeVenta) = IntentoEntity(
        attemptId = s.id.valor, operacion = Operacion.VENTA, venueId = s.venueId, importeCentavos = s.importeCentavos, vinculado = false,
        posId = ArmadoDelMotor.POS_ID, serieBlumon = ArmadoDelMotor.SERIE, ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
        origen = Origen.LOCAL_SIN_SOLICITUD, creadoEnMs = 0,
        shiftMembership = s.caja?.shiftMembership, localShiftSessionId = s.caja?.localShiftSessionId,
        cashDrawerSessionId = s.caja?.cashDrawerSessionId, serverShiftId = s.caja?.serverShiftId, contextoJson = s.caja?.contextoJson,
        creadoEnParedMs = System.currentTimeMillis(),
    )

    /** La venta en vivo: devuelve lo que registró, la fila del motor al aprobarse y el folio. */
    private fun ventaEnVivo(): Triple<Registro, IntentoEntity, String> {
        val registros = mutableListOf<Registro>()
        val armado = ArmadoDelMotor()
        var aprobada: IntentoEntity? = null
        try {
            armado.vm.registroDelMotor = { RegistradorDelMotor(libreta, recuperacion(db, libreta, registros)).registrarYa(it) }
            coEvery { armado.cobro.cobrar(any(), any(), any()) } coAnswers {
                val solicitud = firstArg<SolicitudDeVenta>()
                val folio = solicitud.id.valor
                val alPaso = thirdArg<(PasoDelMotor) -> Unit>()
                alPaso(PasoDelMotor.PideTarjeta)
                escribir(folio, { venta(solicitud) }) { it }
                alPaso(PasoDelMotor.Autorizando)
                escribir(folio, { venta(solicitud) }) {
                    it.copy(
                        estado = EstadoDelIntento.APROBADO, operationNumber = 4_321_000L, autorizacion = "AUT123", marca = Marca.VISA,
                        bin = "400000", ultimos4 = "0010", registro = EstadoDelRegistro.PENDIENTE,
                    )
                }
                aprobada = db.libretaDao().buscar(folio)
                salidaPorLaFilaDelMotor(
                    libreta, RelojDelCobro(Toque(solicitud.id, 0)), true, MutableSharedFlow(), CoroutineScope(Dispatchers.IO), {}, { 0L }, { false }, null,
                )
            }
            armado.metodoDePago()
            armado.vm.startPayment("100.00")
            armado.esperar("se registró el aprobado") { registros.isNotEmpty() }
            armado.esperar("el recibo llegó a la pantalla") { (armado.vm.state.value as? PaymentState.Success)?.receipt != null }
        } finally {
            armado.cerrar()
        }
        val fila = checkNotNull(aprobada)
        return Triple(registros.single(), fila, fila.attemptId)
    }

    @Test fun `a el registro en vivo manda lo mismo que la recuperacion de esa fila`() {
        val (enVivo, fila, _) = ventaEnVivo()

        // La recuperación de los aprobados del motor sobre la MISMA fila, en otra base (la de esta prueba ya la registró en vivo).
        val otra = base()
        try {
            val recuperados = mutableListOf<Registro>()
            val otraLibreta = Libreta.sobre(otra, otra.libretaDao(), MarcaDelFinal(otra.paymentAttemptDao()))
            runBlocking {
                otra.libretaDao().insertar(fila)
                recuperacion(otra, otraLibreta, recuperados).recoverDelMotor(ArmadoDelMotor.VENUE, System.currentTimeMillis())
            }
            val recuperado = recuperados.single()
            assertEquals(recuperado, enVivo)
        } finally {
            otra.close()
        }
    }

    @Test fun `b el registro en vivo no lleva pais del emisor`() {
        val (enVivo, _, _) = ventaEnVivo()
        assertNull(enVivo.tarjeta.issuerCountryCode)
        assertNull(enVivo.tarjeta.issuerCountrySource)
    }

    @Test fun `c el aprobado del motor no deja fila en payment_attempts y queda REGISTRADO`() {
        val (_, _, folio) = ventaEnVivo()
        assertNull(runBlocking { db.paymentAttemptDao().getById(folio) })
        assertEquals(EstadoDelRegistro.REGISTRADO, db.libretaDao().buscar(folio)!!.registro)
    }
}
