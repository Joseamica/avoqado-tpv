package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.domain.NoDeMeses
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.UUID

/** El carril del motor en la pantalla (r1 #1), puro: la forma del folio y la salida de la barrera de `startPayment`. */
class CarrilDelMotorTest {

    @Test fun `a esFolioDelMotor`() {
        assertThat(esFolioDelMotor(AttemptId.nuevo().valor)).isTrue()
        assertThat(esFolioDelMotor("0123456789abcdef0123456789abcdef")).isTrue()
        assertThat(esFolioDelMotor(UUID.randomUUID().toString())).isFalse()
        assertThat(esFolioDelMotor("cm1caja0001xxxxxxxxxxxxxx")).isFalse()
        assertThat(esFolioDelMotor("")).isFalse()
        assertThat(esFolioDelMotor(null)).isFalse()
    }

    private val ledger = PaymentAttemptLedger(mockk(relaxed = true), mockk(relaxed = true))

    private fun retenida(contexto: String) = PaymentAttemptEntity(
        attemptId = AttemptId.nuevo().valor,
        venueId = "venue-1",
        processor = PaymentAttemptEntity.PROCESSOR_BLUMON,
        state = PaymentAttemptEntity.STATE_INDETERMINADO,
        amountCents = 100,
        tipCents = 0,
        recordingRoute = "FAST",
        paymentContextJson = contexto,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test fun `b la barrera nunca abre la recuperacion para el motor`() = runTest {
        val delMotor = retenida("""{"venueId":"venue-1",$MARCA_DEL_MOTOR}""")
        assertThat(ledger.puedeConciliarBlumon(delMotor, "venue-1")).isTrue()

        assertThat(salidaDeLaBarrera(delMotor, { ledger.puedeConciliarBlumon(it, "venue-1") }) { "motivo de hoy" })
            .isEqualTo(SalidaDeLaBarrera(TextosDelMotor.SE_ESTA_TERMINANDO, canRetry = true, unresolvedAttemptId = null))

        // La misma fila sin la marca: lo de hoy, con su recuperación.
        val deHoy = delMotor.copy(paymentContextJson = """{"venueId":"venue-1"}""")
        assertThat(salidaDeLaBarrera(deHoy, { ledger.puedeConciliarBlumon(it, "venue-1") }) { "motivo de hoy" })
            .isEqualTo(SalidaDeLaBarrera("motivo de hoy", canRetry = false, unresolvedAttemptId = deHoy.attemptId))
        assertThat(salidaDeLaBarrera(deHoy, { false }) { "motivo de hoy" })
            .isEqualTo(SalidaDeLaBarrera("motivo de hoy", canRetry = false, unresolvedAttemptId = null))
        assertThat(salidaDeLaBarrera(null, { true }) { "motivo de hoy" })
            .isEqualTo(SalidaDeLaBarrera("motivo de hoy", canRetry = false, unresolvedAttemptId = null))
    }

    @Test fun `los textos nuevos son los de la lista cerrada`() {
        assertThat(TextosDelMotor.NO_SE_PUDO_PREPARAR).isEqualTo("No se pudo preparar el cobro.")
        assertThat(TextosDelMotor.SE_ESTA_TERMINANDO)
            .isEqualTo("No se pudo preparar el cobro. Se está terminando el cobro anterior; intenta en un minuto.")
        assertThat(TextosDelMotor.NO_SE_PUDO_TERMINAR).isEqualTo("No se pudo terminar el cobro.")
    }

    @Test fun `la solicitud lleva el plazo del toque, sola y de la tablet, y de contado ninguno`() {
        val folio = AttemptId.nuevo().valor
        for (meses in SolicitudDeVenta.PLAZOS + null) for (deLaTablet in listOf(true, false)) {
            val s = solicitudDelMotor(folio, "venue-1", "115.50", 7, caja = null, meses = meses, deLaTablet = deLaTablet)
            assertThat(s.meses).isEqualTo(meses)
            assertThat(s.importeCentavos).isEqualTo(11_550)
            assertThat(s.origen).isEqualTo(if (deLaTablet) Origen.VINCULADO_AL_POS else Origen.LOCAL_SIN_SOLICITUD)
        }
    }

    /** Sólo lo que la fila afirma: lo demás (fondos, el NIP, una duda) no se le achaca a los meses. */
    @Test fun `por que no paso una venta a meses`() {
        fun rechazado(codigo: String?) = FinalDelMotor.Rechazado("lo que diga el banco", codigo)
        val tabla = listOf(
            rechazado("TX_012") to NoDeMeses.LA_TARJETA,
            FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.ACERCA_LA_TARJETA) to NoDeMeses.LA_TARJETA,
            rechazado("TX_005") to NoDeMeses.EL_PLAZO,
            rechazado("TX_006") to NoDeMeses.EL_PLAZO,
            rechazado("89") to NoDeMeses.EL_PLAZO,
            rechazado("51") to null,
            rechazado(null) to null,
            FinalDelMotor.NoSeCobro to null,
            FinalDelMotor.NoSePudo(antesDelBanco = false) to null,
        ) + (CausaDelNoSeCobro.entries - CausaDelNoSeCobro.ACERCA_LA_TARJETA).map { FinalDelMotor.NoSeCobroPor(it) to null }
        for ((final, esperado) in tabla) {
            assertThat(noDeMesesDe(final, meses = 3)).isEqualTo(esperado)
            assertThat(noDeMesesDe(final, meses = null)).isNull()
        }
    }

    @Test
    fun `solo el cobro que pudo entrar deja de titularse Error en el Pago`() {
        assertThat(tituloDelError(TextosDelMotor.NO_SE_PUDO_TERMINAR)).isEqualTo("Cobro sin terminar")
        assertThat(tituloDelError(TextosDeLaDevolucion.VERIFICANDO)).isEqualTo("Reembolso en verificación")
        assertThat(tituloDelError(TextosDeLaDevolucion.EL_BANCO_YA_CERRO)).isNull()
        assertThat(tituloDelError(TextosDelMotor.NO_SE_PUDO_PREPARAR)).isNull()
        assertThat(tituloDelError(mensajeDelFinal(FinalDelMotor.NoSeCobro)!!)).isNull()
    }
}
