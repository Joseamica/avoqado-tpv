package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.SPLIT_ORDER
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.REFRESCO
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * hz:14c40593:D5 (H5, H14): el efectivo dice qué cuenta vio quien cobró. La versión es siempre la de la lectura de la que parte el importe: con una
 * más nueva el SERVIDOR creería que ya sabía de la separación que hizo otra tablet, y con una más vieja, que no.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class VersionVistaTest {

    private val mesa = MesaDePrueba()
    private val servidor get() = mesa.servidor

    @After
    fun cerrar() = mesa.cerrar()

    @Test
    fun `P1 lleva la versión y el importe de la cuenta que se acaba de leer`() {
        val cobrar = leida()
        servidor.cuentas.getValue(ORIGINAL).version = 9 // otra tablet quitó un café y puso otro igual

        mesa.pagarEnEfectivo(cobrar, 10_000)
        assertThat(loQueVio()).containsExactly(9 to 24_750L)

        mesa.pagarEnEfectivo(leida(), 5_000)
        assertThat(loQueVio()).containsExactly(9 to 24_750L, 10 to 14_750L).inOrder()
    }

    @Test
    fun `P1 si no se puede releer va la de la cuenta que se ve, no una más nueva`() {
        val cobrar = leida()
        servidor.cuentas.getValue(ORIGINAL).version = 9
        servidor.alLeer = { throw IOException("sin respuesta") }

        mesa.pagarEnEfectivo(cobrar, 10_000)
        assertThat(loQueVio()).containsExactly(7 to 24_750L)
    }

    /** La nueva todavía no existe en el SERVIDOR; la original se cobra con lo que quedó de la lectura con que se separó. */
    @Test
    fun `P1 separada sin internet, la original lleva la de antes de separarla y la nueva ninguna`() {
        val cobrar = leida()
        mesa.ponerInternet(false)
        val nueva = mesa.separar(cobrar, POZOLE)
        mesa.pagarEnEfectivo(nueva)
        mesa.tocarEnElPlano(ORIGINAL)
        val original = mesa.entrarACobrar()
        val otra = mesa.separar(original, REFRESCO)
        mesa.pagarEnEfectivo(otra)
        mesa.tocarEnElPlano(ORIGINAL)
        mesa.pagarEnEfectivo(mesa.entrarACobrar(), 5_000)

        assertThat(loQueVio()).containsExactly(null to 8_910L, null to 3_960L, 7 to 11_880L).inOrder()
    }

    @Test
    fun `P1 en cuanto sube, la nueva lleva la suya, y la separación no le manda al SERVIDOR lo que es de la terminal`() {
        var separacion = emptySet<String>()
        servidor.alRecibir = { pedido -> pedido.intents.firstOrNull { it.type == SPLIT_ORDER }?.let { separacion = it.payload.keySet().toSet() } }
        mesa.pagarEnEfectivo(mesa.separar(leida(), POZOLE))

        assertThat(loQueVio()).containsExactly(3 to 8_910L)
        assertThat(separacion).contains("itemRefs")
        assertThat(separacion).doesNotContain("versionLeida")
    }

    /** De cada cobro en efectivo de la cola: la versión y el saldo que dice que vio. */
    private fun loQueVio(): List<Pair<Int?, Long>> =
        mesa.cobrosEnLaCola().map { it.get("versionVista")?.asInt to it.get("expectedBalanceBeforeCents").asLong }

    private fun leida(): TableCheckoutViewModel {
        mesa.tocarEnElPlano()
        val cobrar = mesa.entrarACobrar()
        mesa.hasta("lee la cuenta") { cobrar.state.value.check != null }
        return cobrar
    }
}
