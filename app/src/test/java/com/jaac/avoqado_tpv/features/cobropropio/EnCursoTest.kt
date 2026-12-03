package com.jaac.avoqado_tpv.features.cobropropio

import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import io.mockk.coEvery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r1 #7 y r2 #4 (Task 7): el folio del motor entra a `enCurso` ANTES de su fila y sale con la misma ejecución, la lance o no:
 * con la barrera, con el VM destruido entre la reserva y el flujo, y al final de una venta normal. Sin `enCurso` limpio, el barrido
 * del motor tomaría por viva una venta que ya no corre.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EnCursoTest {

    private fun conArmado(prueba: ArmadoDelMotor.() -> Unit) {
        val armado = ArmadoDelMotor()
        try {
            armado.prueba()
        } finally {
            armado.cerrar()
        }
    }

    @Test fun `el folio entra antes de su fila y sale al final de la venta`() = conArmado {
        var antesDeLaFila: Boolean? = null
        coEvery { ledger.openAttemptForShift(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            antesDeLaFila = arg<String>(1) in folios
            true
        }
        val fin = CompletableDeferred<FinalDelMotor>()
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.PideTarjeta)
            fin.await()
        }
        metodoDePago()
        vm.startPayment("100.00")
        esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }
        val folio = checkNotNull(folio())

        assertEquals(true, antesDeLaFila)
        assertTrue(folio in folios)

        fin.complete(FinalDelMotor.NoSeCobro)
        esperar("la venta terminó") { vm.state.value is PaymentState.Error }
        esperar("el folio salió de enCurso") { folio !in folios }
    }

    @Test fun `con la barrera el folio sale`() = conArmado {
        coEvery { ledger.openAttemptForShift(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns false
        metodoDePago()
        vm.startPayment("100.00")

        esperarError()
        esperar("el folio salió de enCurso") { folios.isEmpty() }
        assertEquals(0, fabricados)
    }

    @Test fun `con el VM destruido entre la fila y el flujo el folio sale`() {
        // Sin suspender después de destruirlo (el flujo se lanza en un alcance ya cancelado) y suspendiendo (la cancelación llega
        // antes de lanzarlo): las dos ejecuciones dejan `enCurso` limpio.
        for (suspende in listOf(false, true)) conArmado {
            var entro = false
            coEvery { ledger.openAttemptForShift(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                entro = arg<String>(1) in folios
                vm.viewModelScope.cancel()
                if (suspende) yield()
                true
            }
            metodoDePago()
            vm.startPayment("100.00")

            assertTrue("entró antes de la fila (suspende=$suspende)", entro)
            esperar("el folio salió de enCurso (suspende=$suspende)") { folios.isEmpty() }
            assertEquals(0, fabricados)
            assertFalse(vm.state.value is PaymentState.DetectingCard)
        }
    }
}
