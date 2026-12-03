package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.FINALES_DE_VENTA
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.CierrePendiente
import com.avoqado.motorlab.Informe
import com.avoqado.motorlab.LectorPax
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/**
 * Ronda 1 · continuación (D en producción): «Cancelar» y la flecha con el corte limpio, sobre la libreta REAL. El VM real (sabor
 * sandbox, K14) con el ledger, la libreta y `MarcaDelFinal` en una base en memoria, y el `CobroConElMotor` de verdad (E1, el corte y
 * la lectura del final). El doble es sólo el motor: escribe su fila de `intentos` como la libreta (ANOTADO al pedir tarjeta y el veto
 * `NO_SALIO(INTERRUMPIDO)` al cortar, con la marca de la app en la misma transacción), contesta `CORTADO` y cierra con
 * `NoSalioAlBanco`. Así la fila de la app ya salió de PREPARANDO (E1) y el descarte de la cajera ya no aplica: es el caso que la
 * prueba i, con el ledger doble, no ve.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CorteLimpioSobreLaBaseTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
        .allowMainThreadQueries().setQueryExecutor(Executor { it.run() }).setTransactionExecutor(Executor { it.run() }).build()
    private val marca = MarcaDelFinal(db.paymentAttemptDao())
    private val libreta = Libreta.sobre(db, db.libretaDao(), marca)
    private val ledger = PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))
    private val lector = mockk<LectorPax>()
    private val cortes = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    @After fun cerrar() = db.close()

    private fun corte(s: SolicitudDeVenta) = cortes.computeIfAbsent(s.id.valor) { CompletableDeferred() }

    /** Como la libreta: la fila y el gancho de la app en UNA transacción, con el gancho sólo en un final nuevo. */
    private fun escribir(s: SolicitudDeVenta, cambio: (IntentoEntity) -> IntentoEntity) = db.runInTransaction(Runnable {
        val base = db.libretaDao()
        val previa = base.buscar(s.id.valor)
        val nueva = cambio(previa ?: anotada(s))
        if (previa == null) check(base.insertar(nueva) != -1L) else check(base.actualizar(nueva) == 1)
        if (nueva.estado in FINALES_DE_VENTA && previa?.estado != nueva.estado) marca.alTerminar(previa, nueva)
    })

    private fun anotada(s: SolicitudDeVenta) = IntentoEntity(
        attemptId = s.id.valor, operacion = Operacion.VENTA, venueId = s.venueId, importeCentavos = s.importeCentavos,
        vinculado = s.origen == Origen.VINCULADO_AL_POS, posId = ArmadoDelMotor.POS_ID, serieBlumon = ArmadoDelMotor.SERIE,
        ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba", origen = s.origen, creadoEnMs = 0,
    )

    /** El armado con todo lo real de arriba; sólo el motor es doble, y el lector de la PAX (sin hardware). */
    private fun conLaBase(prueba: ArmadoDelMotor.() -> Unit) {
        val armado = ArmadoDelMotor(ledgerReal = ledger)
        try {
            every { armado.motorDelProceso.libreta() } returns libreta
            every { lector.informes } returns MutableStateFlow<Informe?>(null)
            every { lector.cerrarPendiente() } returns CierrePendiente.NO_SE_ABRIO
            every { armado.motor.cobrar(any()) } answers {
                val s = firstArg<SolicitudDeVenta>()
                flow<EventoDeCobro> {
                    escribir(s) { it } // el motor admite la venta: ANOTADO
                    emit(EventoDeCobro.PideTarjeta)
                    corte(s).await()
                    emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null))
                }
            }
            coEvery { armado.motor.cortar(any()) } coAnswers {
                val s = firstArg<SolicitudDeVenta>()
                // El veto, como `Libreta.vetarPorCorte`: con él escrito el motor contesta CORTADO y la venta nunca sale.
                escribir(s) { it.copy(cortarAntesDeSalir = true, estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO) }
                corte(s).complete(Unit)
                ResultadoDelCorte.CORTADO
            }
            // La fábrica de producción, con el lector doble: `any()` no sabe fabricar un `AttemptId` válido, así que va por folio.
            armado.vm.fabricaDelCobro = { motor ->
                val folio = AttemptId(checkNotNull(armado.folio()))
                every { lector.siguienteFolio(folio) } returns true
                every { lector.soltarFolio(folio) } returns true
                every { lector.detener(folio) } just Runs
                CobroConElMotor(ledger, motor, libreta, lector, armado.alcance, {})
            }
            armado.prueba()
        } finally {
            armado.cerrar()
        }
    }

    private fun fila(folio: String): PaymentAttemptEntity = checkNotNull(runBlocking { db.paymentAttemptDao().getById(folio) })

    /** Todo lo que pintó la pantalla; la duda también es un `Error`. */
    private fun ArmadoDelMotor.vigilar(): List<PaymentState> =
        CopyOnWriteArrayList<PaymentState>().also { historia -> alcance.launch(Dispatchers.Unconfined) { vm.state.collect { historia += it } } }

    /** «Cobrar» hasta «Acerque la tarjeta»: la fila de la app ya salió de PREPARANDO, como queda en E1. */
    private fun ArmadoDelMotor.hastaLaTarjeta(): String {
        vm.startPayment("100.00")
        esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }
        val folio = checkNotNull(folio())
        assertEquals(STATE_KERNEL_ACTIVO, fila(folio).state)
        return folio
    }

    /** La fila de la app la soltó el final del motor (`MarcaDelFinal`), no la cajera: su descarte sólo sale de PREPARANDO. */
    private fun soltadaPorElMotor(folio: String) {
        val f = fila(folio)
        assertEquals(STATE_DESCARTADA, f.state)
        assertEquals("motor_no_salio:INTERRUMPIDO", f.lastError)
    }

    private fun ArmadoDelMotor.libre(nombre: String) {
        assertNull(nombre, folio())
        assertFalse(nombre, vm.isPaymentInProgress.value)
    }

    private fun sinErrorNiDuda(historia: List<PaymentState>) =
        assertTrue("la pantalla pasó por un Error: ${historia.filterIsInstance<PaymentState.Error>()}", historia.none { it is PaymentState.Error })

    @Test fun `cancelar con el corte limpio cancela como hoy y la venta siguiente reserva`() = conLaBase {
        val historia = vigilar()
        metodoDePago()
        val primera = hastaLaTarjeta()

        vm.cancelPayment()

        esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
        soltadaPorElMotor(primera)
        libre("cancelar")

        // La venta siguiente: reserva, entra al lector (E1) y pide tarjeta, sin «No se pudo cerrar…» ni la duda.
        metodoDePago()
        val segunda = hastaLaTarjeta()
        assertNotEquals(primera, segunda)
        sinErrorNiDuda(historia)
        vm.cancelPayment()
        esperar("la segunda también se cancela") { vm.state.value is PaymentState.Cancelled }
    }

    @Test fun `la flecha con el corte limpio regresa a metodo de pago y la venta siguiente reserva`() = conLaBase {
        val historia = vigilar()
        metodoDePago()
        val primera = hastaLaTarjeta()

        assertTrue(vm.goBackOneStep())

        esperar("la flecha va a «Método de pago»") {
            vm.state.value is PaymentState.SelectingMerchant && !vm.isPreparingMerchantSelection.value && vm.currentMerchant.value != null
        }
        soltadaPorElMotor(primera)
        libre("atras")

        // La cajera vuelve a tocar «Tarjeta»: reserva, entra al lector (E1) y pide tarjeta, sin «No se pudo cerrar…» ni la duda.
        val segunda = hastaLaTarjeta()
        assertNotEquals(primera, segunda)
        sinErrorNiDuda(historia)
        vm.cancelPayment()
        esperar("la segunda se cancela") { vm.state.value is PaymentState.Cancelled }
    }
}
