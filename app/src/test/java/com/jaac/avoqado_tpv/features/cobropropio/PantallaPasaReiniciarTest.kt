package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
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

    @Test fun `la espera pasa soloAntena y el aviso del viewModel y su texto sale de textoDeEspera`() {
        val llamada = trozo("is PaymentState.DetectingCard ->", "is PaymentState.Processing ->").substringAfter("PaymentDetectingCard(")
        // El reembolso del motor lo dice desde el primer cuadro y aunque el lector ya haya soltado `soloAntena` (hz:c833ea6b:D3); un cobro, no.
        assertTrue(llamada, "soloAntena = soloAntena || reembolsaElMotor," in llamada)
        assertTrue(llamada, "aviso = aviso," in llamada)
        val espera = trozo("private fun PaymentDetectingCard(", "\n}\n")
        assertTrue(espera, "text = textoDeEspera(soloAntena, isRefund, aviso)," in espera)
        assertFalse("la función no trae su propio texto", "inserta la tarjeta" in espera)
        // Con letra grande y dos avisos arriba no cabe todo: se encoge el símbolo, nunca se corta «No la insertes».
        assertTrue(espera, "Box(modifier = Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {" in espera)
    }

    /** hz:c833ea6b:D3: con el motor la espera se acaba a los 30 s, y «Verifica tu conexión a internet» culparía a la red de que nadie la acercó. */
    @Test fun `el reembolso del motor recuerda acercarla y no culpa a la red`() {
        val rama = trozo("is PaymentState.DetectingCard ->", "is PaymentState.Processing ->")
        assertTrue(rama, "val nadieLaAcerco by viewModel.nadieLaAcerco.collectAsStateWithLifecycle()" in rama)
        assertTrue(rama, "nadieLaAcerco = nadieLaAcerco," in rama)
        assertTrue(rama, "val reembolsaElMotor = isRefundMode && viewModel.reembolsaElMotor" in rama)
        assertTrue(rama, "showTimeoutWarning = elapsedSeconds >= 30 && !reembolsaElMotor," in rama)
    }

    /** Con el cliente tecleando su NIP, «Verifica tu conexión a internet» sería falso: con la tarjeta adentro ese aviso ni se pasa. */
    @Test fun `con la tarjeta adentro DetectingCard dice Procesando chip sin el aviso rojo, y si no es la espera de siempre`() {
        val rama = trozo("is PaymentState.DetectingCard ->", "is PaymentState.Processing ->")
        val elAviso = "val aviso by viewModel.avisoDelLector.collectAsStateWithLifecycle()"
        val laMarca = "val soloAntena by viewModel.soloAntena.collectAsStateWithLifecycle()"
        val leido = "val conElChip by remember(viewModel) { viewModel.avisoDelLector.runningFold(false, ::sigueConElChip) }.collectAsState(false)"
        val siAdentro = "if (conElChip && !soloAntena) PaymentLoadingContent("
        val siNo = ") else PaymentDetectingCard("
        for (pieza in listOf(elAviso, laMarca, leido, siAdentro, siNo)) assertEquals("«$pieza» sale una vez en $rama", 2, rama.split(pieza).size)
        val adentro = rama.substringAfter(siAdentro).substringBefore(siNo)
        assertTrue(adentro, "message = \"Procesando chip...\"," in adentro)
        assertFalse(adentro, "showTimeoutWarning" in adentro)
        for (llamada in listOf(adentro, rama.substringAfter(siNo))) {
            assertTrue(llamada, "onCancel = if (elapsedSeconds >= 30) {{ viewModel.cancelPayment() }} else null" in llamada)
        }
        assertTrue("la de siempre lo conserva", "showTimeoutWarning = elapsedSeconds >= 30" in rama.substringAfter(siNo))
    }

    /** Hito 3, entrega 4: un motor que no se pudo preparar en este proceso sólo se arregla con otro; una declinación o la red, no. */
    @Test fun `ofreceReiniciar con el lector colgado o cuando el motor no se pudo preparar`() {
        fun error(mensaje: String, colgado: Boolean = false) = PaymentState.Error(mensaje, canRetry = false, showRestartButton = colgado)
        assertTrue(ofreceReiniciar(error("lo que sea", colgado = true)))
        assertTrue(ofreceReiniciar(error("No se pudo preparar el cobro.")))
        assertTrue(ofreceReiniciar(error("No se pudo preparar el reembolso. No se devolvió nada.")))
        for (otro in listOf("Tarjeta declinada", "No se cobró", "Sin conexión a internet")) assertFalse(otro, ofreceReiniciar(error(otro)))
    }

    @Test fun `la llamada a PaymentErrorContent del error del cobro pasa ofreceReiniciar del estado y onRestart`() {
        val llamada = trozo("} else PaymentErrorContent(", "is PaymentState.Printing ->")
        assertTrue(llamada, "message = currentState.message," in llamada)
        assertTrue(llamada, "showRestartButton = ofreceReiniciar(currentState)," in llamada)
        assertTrue(llamada, "onRestart = { reiniciarLaApp(context) }," in llamada)
    }

    @Test fun `PaymentErrorContent llama BotonReiniciar con showRestartButton`() {
        val error = trozo("private fun PaymentErrorContent(", "\n}\n")
        val boton = error.indexOf("BotonReiniciar(visible = showRestartButton, onRestart = onRestart)")
        assertTrue("está", boton >= 0)
        assertTrue("es el primero de los botones", boton < error.indexOf("AvoqadoButton("))
    }

    /** Las pruebas de production no se compilan: lo que `SinSdkConMotorTest` prueba en sandbox, aquí se le exige a los dos. */
    @Test fun `los dos sabores ofrecen Reiniciar en vez de Reintentar, apartan la terminal con el y miran la antena del proceso`() {
        for (sabor in listOf("sandbox", "production")) {
            val vm = File("src/$sabor/java/com/jaac/avoqado_tpv/$cobro/PaymentViewModel.kt").readText()
            for (linea in listOf(
                "val reiniciar = (final as? FinalDelMotor.NoSeCobroPor)?.causa == CausaDelNoSeCobro.REINICIAR",
                "canRetry = !reiniciar && !enDuda,",
                "showRestartButton = reiniciar,",
                "showRestartButton = final.texto == TextosDeLaDevolucion.NECESITA_REINICIARSE,",
                "paymentStateHolder.setChargeAttemptActive((s as? PaymentState.Error)?.showRestartButton == true)",
                "val soloAntena: StateFlow<Boolean> = motorDelProceso?.soloAntena ?: MutableStateFlow(false)",
                "val reembolsaElMotor: Boolean get() = initializationManager.lectorDelMotor()",
                "val nadieLaAcerco: StateFlow<Boolean> = motorDelProceso?.nadieLaAcerco ?: MutableStateFlow(false)",
                "val avisoDelLector: StateFlow<AvisoDelLector> = motorDelProceso?.avisoDelLector ?: MutableStateFlow(AvisoDelLector.Nada)",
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
            "LaunchedEffect(Unit) { pitarSiNadieLaAcerca(motorDelProceso.nadieLaAcerco, timbre::sonar) }",
            "MaintenanceOverlay(",
            "LockScreenOverlay(",
        )
        for (pieza in enOrden) assertEquals("«$pieza» sale una vez", 2, fuente.split(pieza).size)
        assertEquals(enOrden, enOrden.sortedBy { fuente.indexOf(it) })
    }
}
