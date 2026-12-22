package com.jaac.avoqado_tpv.features.cobropropio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Bloque 2: el CABLEADO de la pantalla de cobro con el lector del motor. Sus piezas son privadas y aquí no hay Compose: se lee la
 * fuente, como `CancelarDesdeElErrorTest`. Que el botón se pinte y avise lo dice `BotonReiniciarTest`, en el aparato.
 */
class PantallaPasaReiniciarTest {
    private val cobro = "features/payment/presentation"
    private val pantalla = File("src/main/java/com/jaac/avoqado_tpv/$cobro/PaymentScreen.kt").readText()

    /** Lo que va entre [desde], que sale una sola vez, y el primer [hasta]. */
    private fun trozo(desde: String, hasta: String): String {
        val partes = pantalla.split(desde)
        assertEquals("«$desde» sale una vez", 2, partes.size)
        assertTrue("después de «$desde» va «$hasta»", hasta in partes[1])
        return partes[1].substringBefore(hasta)
    }

    @Test fun `la espera pasa soloAntena del viewModel y su texto sale de textoDeEspera`() {
        val llamada = trozo("is PaymentState.DetectingCard ->", "is PaymentState.Processing ->").substringAfter("PaymentDetectingCard(")
        assertTrue(llamada, "soloAntena = viewModel.soloAntena.collectAsStateWithLifecycle().value," in llamada)
        val espera = trozo("private fun PaymentDetectingCard(", "\n}\n")
        assertTrue("text = textoDeEspera(soloAntena, isRefund)," in espera)
        assertFalse("la función no trae su propio texto", "inserta la tarjeta" in espera)
    }

    @Test fun `la llamada a PaymentErrorContent del error del cobro pasa showRestartButton del estado y onRestart`() {
        val llamada = trozo("} else PaymentErrorContent(", "is PaymentState.Printing ->")
        assertTrue(llamada, "message = currentState.message," in llamada)
        assertTrue(llamada, "showRestartButton = currentState.showRestartButton," in llamada)
        assertTrue(llamada, "onRestart = { reiniciarLaApp(context) }," in llamada)
    }

    @Test fun `PaymentErrorContent llama BotonReiniciar con showRestartButton`() {
        val error = trozo("private fun PaymentErrorContent(", "\n}\n")
        val boton = error.indexOf("BotonReiniciar(visible = showRestartButton, onRestart = onRestart)")
        assertTrue("está", boton >= 0)
        assertTrue("es el primero de los botones", boton < error.indexOf("AvoqadoButton("))
    }

    /** Las pruebas de production no se compilan: lo que `SinSdkConMotorTest` prueba en sandbox, aquí se le exige a los dos. */
    @Test fun `los dos sabores ofrecen Reiniciar en vez de Reintentar y miran la antena del proceso`() {
        for (sabor in listOf("sandbox", "production")) {
            val vm = File("src/$sabor/java/com/jaac/avoqado_tpv/$cobro/PaymentViewModel.kt").readText()
            for (linea in listOf(
                "val reiniciar = (final as? FinalDelMotor.NoSeCobroPor)?.causa == CausaDelNoSeCobro.REINICIAR",
                "canRetry = !reiniciar,",
                "showRestartButton = reiniciar,",
                "val soloAntena: StateFlow<Boolean> = motorDelProceso?.soloAntena ?: MutableStateFlow(false)",
            )) assertEquals("$sabor: $linea", 2, vm.split(linea).size)
        }
    }

    /** `MainActivity` no se arma aquí (Hilt): se lee, como en `EstadoDelProcesoTest`. En su `Box`, lo de después tapa a lo de antes. */
    @Test fun `MainActivity pone la franja y el pitido encima de la app y debajo del mantenimiento y del bloqueo`() {
        val fuente = File("src/main/java/com/jaac/avoqado_tpv/MainActivity.kt").readText()
        val enOrden = listOf(
            "AppNavigation(",
            "val avisoDelLector by motorDelProceso.avisoDelLector.collectAsStateWithLifecycle()",
            "FranjaDelLector(avisoDelLector)",
            "LaunchedEffect(Unit) { pitarMientrasPidaRetirar(motorDelProceso.avisoDelLector, timbre::sonar) }",
            "MaintenanceOverlay(",
            "LockScreenOverlay(",
        )
        for (pieza in enOrden) assertEquals("«$pieza» sale una vez", 2, fuente.split(pieza).size)
        assertEquals(enOrden, enOrden.sortedBy { fuente.indexOf(it) })
    }
}
