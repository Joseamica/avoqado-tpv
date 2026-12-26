package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.database.sqlite.SQLiteFullException
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_POR_REVISAR
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity.Companion.STATUS_ACKED
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity.Companion.STATUS_PENDING
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.CLEAR_TABLE
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.PAY_CASH
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import io.mockk.coEvery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** H48 (PAX, 23-dic): con el SERVIDOR colgado, «Efectivo» tardaba ~30 s en decir «Cobro guardado». A lo más diez, y sin cobrar dos veces. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class EfectivoConTopeTest {

    private val mesa = MesaDePrueba()
    private val servidor = mesa.servidor
    private val original = servidor.cuentas.getValue(ORIGINAL)

    @After
    fun cerrar() = mesa.cerrar()

    @Test
    fun `P1 con el SERVIDOR mudo, a los diez segundos dice guardado y queda una sola fila`() {
        PaymentSyncScheduler.tomarSubidaSinRespuesta()
        servidor.alRecibir = { awaitCancellation() }
        val cobrar = tocarEfectivo(ABONO)
        mesa.pasan(9)
        assertThat(cobrar.state.value.isProcessingCash).isTrue()
        assertThat(cobrar.state.value.cashReceipt).isNull()
        mesa.pasan(1)

        mesa.hasta("dice guardado") { cobrar.state.value.cashReceipt?.queued == true }
        assertThat(filas()).containsExactly(PAY_CASH to STATUS_PENDING)
        // Sin esto esperaba a la siguiente venta o a los 15 min, aunque el SERVIDOR ya contestara.
        assertThat(PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()
    }

    @Test
    fun `P1 si el SERVIDOR sí lo cobró y su respuesta llega tarde, al repetirlo queda un solo pago`() {
        contestaDeMasTarde()
        val cobrar = tocarEfectivo(ABONO)
        mesa.pasan(10)
        mesa.hasta("dice guardado") { cobrar.state.value.cashReceipt?.queued == true }
        assertThat(original.pagos).containsExactly(5_000L)

        mesa.subirLaCola()

        mesa.hasta("dice lo que falta") { cobrar.state.value.let { it.remaining.toPlainString() == "197.50" && it.efectivoBloqueadoPor == null } }
        assertThat(original.pagos).containsExactly(5_000L)
        assertThat(filas()).containsExactly(PAY_CASH to STATUS_ACKED)
    }

    @Test
    fun `P1 el rechazo que llega a los nueve segundos sale con su motivo, nunca como guardado`() {
        servidor.rechaza = { fila -> if (fila.type == PAY_CASH) NO else null }
        servidor.alRecibir = { delay(9_000) }
        val cobrar = tocarEfectivo(ABONO)
        mesa.pasan(9)

        mesa.hasta("dice por qué no") { cobrar.state.value.avisoDelCobro == NO }
        assertThat(cobrar.state.value.cashReceipt).isNull()
        assertThat(mesa.rechazadas()).containsExactly(PAY_CASH)
    }

    /** D19: el SERVIDOR ya dijo que no y el tope corta justo antes de guardarlo. */
    @Test
    fun `P1 el rechazo que ya llegó cuenta aunque el tope corte antes de guardarlo`() {
        servidor.rechaza = { fila -> if (fila.type == PAY_CASH) NO else null }
        coEvery { mesa.dao.resolve(any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        val cobrar = tocarEfectivo(ABONO)
        mesa.pasan(10)

        mesa.hasta("dice por qué no") { cobrar.state.value.avisoDelCobro == NO }
        assertThat(cobrar.state.value.cashReceipt).isNull()
    }

    @Test
    fun `P1 el rechazo que llega después del tope queda en Acciones rechazadas y la cuenta lo dice`() {
        servidor.rechaza = { fila -> if (fila.type == PAY_CASH) NO else null }
        contestaDeMasTarde()
        val cobrar = tocarEfectivo(ABONO)
        mesa.pasan(10)
        mesa.hasta("dice guardado") { cobrar.state.value.cashReceipt?.queued == true }

        mesa.subirLaCola()

        assertThat(mesa.rechazadas()).containsExactly(PAY_CASH)
        mesa.hasta("la cuenta lo dice") { cobrar.state.value.efectivoBloqueadoPor == MESA_COBRO_POR_REVISAR }
        assertThat(original.pagos).isEmpty()
    }

    @Test
    fun `P1 si tras el tope no se puede leer la cola, dice que no se pudo confirmar y no guardado`() {
        servidor.alRecibir = { awaitCancellation() }
        val cobrar = tocarEfectivo(ABONO)
        coEvery { mesa.dao.leer(any(), any()) } throws SQLiteFullException("base dañada")
        mesa.pasan(10)

        mesa.hasta("dice que no se sabe") { cobrar.state.value.avisoDelCobro.orEmpty().startsWith("No se pudo confirmar este cobro.") }
        assertThat(cobrar.state.value.cashReceipt).isNull()
        assertThat(filas()).containsExactly(PAY_CASH to STATUS_PENDING)
    }

    /** En línea, «Liberar» le ganaba al cobro: el SERVIDOR decía que la mesa debe y «Tu mesa» se quedaba con una cuenta ya cobrada. */
    @Test
    fun `P1 la que se cobró completa y quedó guardada se libera detrás de su cobro`() {
        // Mudo hasta que vuelve, no para siempre: al vencer el tope la cuenta se relee y puede empujar la cola otra vez. Colgada sin fin, esa
        // segunda subida se quedaba con el turno y la de abajo fallaba a veces en el CI (hz:6e9bf65f:D16). La app corta a los 25 s.
        val vuelveElServidor = CompletableDeferred<Unit>()
        servidor.alRecibir = { vuelveElServidor.await() }
        val cobrar = tocarEfectivo(centavos = 24_750)
        mesa.pasan(10)
        mesa.hasta("suelta la mesa") { mesa.session.current() == null }
        assertThat(cobrar.state.value.cashReceipt?.queued).isTrue()
        assertThat(filas()).containsExactly(PAY_CASH to STATUS_PENDING, CLEAR_TABLE to STATUS_PENDING).inOrder()
        assertThat(servidor.vecesQueSeLibero).isEqualTo(0)

        vuelveElServidor.complete(Unit)
        mesa.subirLaCola()

        assertThat(filas()).containsExactly(PAY_CASH to STATUS_ACKED, CLEAR_TABLE to STATUS_ACKED).inOrder()
        assertThat(original.pagos).containsExactly(24_750L)
    }

    /** El SERVIDOR hace lo que se le pidió, pero su primera respuesta no llega nunca. */
    private fun contestaDeMasTarde() {
        servidor.alRecibir = { pedido ->
            servidor.alRecibir = {}
            servidor.recibir(pedido)
            awaitCancellation()
        }
    }

    /** «Efectivo» en la «Mesa 4», y ya le llegó al SERVIDOR. */
    private fun tocarEfectivo(centavos: Long): TableCheckoutViewModel {
        mesa.tocarEnElPlano()
        val cobrar = mesa.entrarACobrar()
        mesa.hasta("se puede cobrar") { cobrar.state.value.let { it.remaining.toPlainString() == "247.50" && it.efectivoBloqueadoPor == null } }
        val importe = BigDecimal.valueOf(centavos, 2)
        cobrar.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
        cobrar.setCustomAmountInput(importe.toPlainString())
        cobrar.payCash(importe, restanteDeLaPantalla = cobrar.state.value.remaining)
        mesa.hasta("le llega al SERVIDOR") { servidor.peticiones > 0 }
        return cobrar
    }

    private fun filas() = mesa.cola().map { it.type to it.status }

    private companion object {
        const val ABONO = 5_000L
        const val NO = "La cuenta ya se cobró en otra caja."
    }
}
