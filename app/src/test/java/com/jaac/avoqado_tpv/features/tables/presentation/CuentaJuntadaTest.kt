package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.PAY_CASH
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.cuentaSeparada
import io.mockk.coEvery
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:14c40593:D5 (T6, H15 y H41): el MESERO tiene «Mesa 4 - 2» en «Cobrar» y otra terminal la regresa a la «Mesa 4». */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CuentaJuntadaTest {

    private val mesa = MesaDePrueba()
    private val servidor = mesa.servidor
    private val original = servidor.cuentas.getValue(ORIGINAL)

    @After
    fun cerrar() = mesa.cerrar()

    @Test
    fun `P1 sin cobrar nada, dice que se juntó y dónde seguir, y no cobra`() {
        val cobrar = laDos()
        val falta = cobrar.state.value.remaining
        servidor.seJuntan(LA_DOS, ORIGINAL)
        cobrar.payCash(falta, restanteDeLaPantalla = falta)
        mesa.hasta("dice por qué no") { cobrar.state.value.avisoDelCobro != null }

        assertThat(cobrar.state.value.avisoDelCobro).isEqualTo(SE_JUNTO)
        assertThat(cobrar.state.value.yaNoSeCobra).isEqualTo(SE_JUNTO)
        assertThat(cobrar.state.value.remaining.signum()).isEqualTo(0) // con esto se apagan los dos botones
        assertThat(mesa.cola()).isEmpty()
        assertThat(original.pagos).isEmpty()
    }

    /** La lectura de antes de cobrar todavía la vio abierta; se juntó mientras el efectivo viajaba. */
    @Test
    fun `P1 el abono que entró a la otra cuenta dice que sí quedó y en cuál`() {
        val cobrar = laDos()
        seJuntanAlLlegarElCobro()
        val recibo = mesa.pagarEnEfectivo(cobrar, centavos = 5_000)

        assertThat(recibo.orderNumber).isEqualTo("A-101")
        mesa.hasta("dice dónde quedó") { cobrar.state.value.yaNoSeCobra == QUEDO_EN_LA_ORIGINAL }
        assertThat(cobrar.state.value.avisoDelCobro).isNull()
        assertThat(original.pagos).containsExactly(5_000L)
        assertThat(avisosDelPie(cobrar.state.value, cardSupportsThisSplit = true).aviso).isEqualTo(QUEDO_EN_LA_ORIGINAL)

        // Y al volver a entrar, aunque la app se haya reiniciado: sale de la cola en disco.
        val otraVez = mesa.entrarACobrar()
        mesa.hasta("lo sigue diciendo") { otraVez.state.value.yaNoSeCobra == QUEDO_EN_LA_ORIGINAL }
    }

    @Test
    fun `P1 el abono guardado sin internet que al subir entró a la otra cuenta también lo dice`() {
        val cobrar = laDos()
        mesa.ponerInternet(false)
        assertThat(mesa.pagarEnEfectivo(cobrar, centavos = 5_000).queued).isTrue()
        servidor.seJuntan(LA_DOS, ORIGINAL)
        assertThat(cobrar.state.value.yaNoSeCobra).isNull()
        mesa.ponerInternet(true)

        mesa.hasta("dice dónde quedó") { cobrar.state.value.yaNoSeCobra == QUEDO_EN_LA_ORIGINAL }
        assertThat(original.pagos).containsExactly(5_000L)
        assertThat(mesa.rechazadas()).isEmpty()
    }

    @Test
    fun `P1 la tarjeta que se registró en la otra cuenta también lo dice`() {
        laDos()
        coEvery { mesa.dineroDeTarjeta.yaSeRegistro(LA_DOS) } returns true
        servidor.seJuntan(LA_DOS, ORIGINAL)
        original.pagos += 5_000L

        val deVuelta = mesa.entrarACobrar()
        mesa.hasta("dice dónde quedó") { deVuelta.state.value.yaNoSeCobra == QUEDO_EN_LA_ORIGINAL }
    }

    /** Ya no debe nada aquí: la terminal se quedaba en «Tu mesa» con una cuenta que ya no existe. */
    @Test
    fun `P1 cobrada completa mientras se juntaba, la terminal suelta la cuenta que ya no existe`() {
        val cobrar = laDos()
        seJuntanAlLlegarElCobro()
        val recibo = mesa.pagarEnEfectivo(cobrar)

        assertThat(recibo.orderNumber).isEqualTo("A-101")
        mesa.hasta("suelta la cuenta") { mesa.session.current() == null }
        assertThat(original.pagos).containsExactly(8_910L)
        assertThat(original.debe).isEqualTo(24_750L - 8_910L)
    }

    /** La «Mesa 4 - 2» que otra terminal separó, ya leída en «Cobrar». */
    private fun laDos(): TableCheckoutViewModel {
        original.renglones -= POZOLE
        servidor.cuentas[LA_DOS] = cuentaSeparada(POZOLE)
        mesa.tocarEnElPlano(LA_DOS, lugar = 2, cuentas = 2)
        val cobrar = mesa.entrarACobrar()
        mesa.hasta("la lee") { cobrar.state.value.cardPaymentEnabled && cobrar.state.value.remaining.toPlainString() == "89.10" }
        return cobrar
    }

    private fun seJuntanAlLlegarElCobro() {
        servidor.alRecibir = { pedido ->
            if (pedido.intents.any { it.type == PAY_CASH } && servidor.cuentas.getValue(LA_DOS).juntadaCon == null) servidor.seJuntan(LA_DOS, ORIGINAL)
        }
    }

    private companion object {
        const val LA_DOS = "cuenta-nueva-1"
        const val SE_JUNTO = "Esta cuenta ya se juntó con otra. Búscala en el plano de mesas y sigue ahí."
        const val QUEDO_EN_LA_ORIGINAL = "El cobro quedó en la cuenta #A-101. Ábrela desde el plano."
    }
}
