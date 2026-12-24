package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.data.ledger.IntentoDeLaVenta
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * D9: qué le dice la «Cobrar mesa» al cajero según lo que la libreta y la cola tienen de ESA cuenta (la consulta única se
 * prueba con la base real en `DineroDeTarjetaDeLaCuentaRoomTest`).
 */
class DineroDeTarjetaDeLaCuentaTest {

    private val libreta = mockk<PaymentAttemptLedger>()
    private val dinero = DineroDeTarjetaDeLaCuenta(libreta)

    private fun responde(codigo: String?) {
        coEvery { libreta.dineroDeTarjetaSinConfirmarDeLaCuenta("venue-1", "orden-1") } returns codigo
    }

    @Test
    fun sin_nada_de_tarjeta_pendiente_no_hay_motivo() = runTest {
        responde(null)
        assertThat(dinero.motivo("venue-1", "orden-1")).isNull()
    }

    @Test
    fun cada_fuente_dice_su_motivo() = runTest {
        responde("SIN_REGISTRAR")
        assertThat(dinero.motivo("venue-1", "orden-1")).isEqualTo(TARJETA_SIN_REGISTRAR)
        responde("SUBIENDO")
        assertThat(dinero.motivo("venue-1", "orden-1")).isEqualTo(TARJETA_SUBIENDOSE)
        responde("LIBRETA")
        assertThat(dinero.motivo("venue-1", "orden-1")).isEqualTo(TARJETA_REGISTRANDOSE)
    }

    @Test
    fun una_respuesta_que_no_se_conoce_tambien_frena() = runTest {
        responde("ALGO_NUEVO")
        assertThat(dinero.motivo("venue-1", "orden-1")).isEqualTo(TARJETA_REGISTRANDOSE)
    }

    @Test
    fun si_no_se_puede_leer_lanza_para_que_quien_pregunta_falle_cerrado() {
        coEvery { libreta.dineroDeTarjetaSinConfirmarDeLaCuenta(any(), any()) } throws IllegalStateException("libreta ilegible")
        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { dinero.motivo("venue-1", "orden-1") } }
    }

    /**
     * hz:80ad6cb1:D2 (Codex c-r6 #2): un intento en duda que el SERVIDOR libera como «no se cobró» (INDETERMINADO → DESCARTADA) no
     * mueve dinero: la foto de la libreta sale igual y «Tarjeta» no se apaga. Lo registrado, cerrado o entregado a la cola es lo mismo.
     */
    @Test
    fun la_foto_de_la_libreta_no_cambia_si_un_intento_sin_dinero_se_descarta() = runTest {
        coEvery { libreta.intentosDeLaVenta("orden-1") } returnsMany listOf(
            listOf(
                IntentoDeLaVenta("a1", PaymentAttemptEntity.STATE_INDETERMINADO, cerca = false),
                IntentoDeLaVenta("a2", PaymentAttemptEntity.STATE_REGISTRADO, cerca = false),
            ),
            listOf(
                IntentoDeLaVenta("a1", PaymentAttemptEntity.STATE_DESCARTADA, cerca = false),
                IntentoDeLaVenta("a2", PaymentAttemptEntity.STATE_CERRADA, cerca = false),
            ),
        )
        val antes = dinero.fotoDeLaLibreta("orden-1")
        assertThat(dinero.fotoDeLaLibreta("orden-1")).isEqualTo(antes)
        assertThat(antes.getValue("libreta:a1").quieta).isTrue()
    }

    @Test
    fun hz14c40593_D5_solo_la_tarjeta_ya_registrada_cuenta_como_cobrada_en_esta_cuenta() = runTest {
        suspend fun con(estado: String): Boolean {
            coEvery { libreta.intentosDeLaVenta("orden-1") } returns listOf(IntentoDeLaVenta("a1", estado, cerca = false))
            return dinero.yaSeRegistro("orden-1")
        }
        assertThat(con(PaymentAttemptEntity.STATE_REGISTRADO)).isTrue()
        assertThat(con(PaymentAttemptEntity.STATE_DESCARTADA)).isFalse()
        assertThat(con(PaymentAttemptEntity.STATE_INDETERMINADO)).isFalse()
    }

    @Test
    fun la_foto_de_la_libreta_si_cambia_si_un_intento_aparta_dinero() = runTest {
        coEvery { libreta.intentosDeLaVenta("orden-1") } returnsMany listOf(
            listOf(IntentoDeLaVenta("a1", PaymentAttemptEntity.STATE_INDETERMINADO, cerca = false)),
            listOf(IntentoDeLaVenta("a1", PaymentAttemptEntity.STATE_AUTORIZADO, cerca = true)),
        )
        val antes = dinero.fotoDeLaLibreta("orden-1")
        val despues = dinero.fotoDeLaLibreta("orden-1")
        assertThat(despues).isNotEqualTo(antes)
        assertThat(despues.getValue("libreta:a1").quieta).isFalse()
    }
}
