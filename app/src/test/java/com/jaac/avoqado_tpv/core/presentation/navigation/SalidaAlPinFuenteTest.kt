package com.jaac.avoqado_tpv.core.presentation.navigation

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * hz:b0c28cec:D20 (A1, sólo la PAX): los casos chicos que no se alcanzan con una prueba de comportamiento (composables y la
 * variante de PRODUCCIÓN). Es de FUENTE, como `AprobacionSinGuardarFuenteTest`.
 */
class SalidaAlPinFuenteTest {

    private val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
    private val variantes = listOf("sandbox", "production").map {
        it to File("src/$it/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentViewModel.kt").readText()
    }

    private fun entre(fuente: String, desde: String, hasta: String): String {
        val inicio = fuente.indexOf(desde)
        assertTrue("no se encontró «$desde»", inicio >= 0)
        val fin = fuente.indexOf(hasta, inicio + desde.length)
        assertTrue("no se encontró «$hasta» después de «$desde»", fin > inicio)
        return fuente.substring(inicio, fin)
    }

    @Test fun `la pantalla del cobro recreada no salta al PIN por su cuenta con la salida aplazada`() {
        val montaje = entre(navegacion, "composable(NavRoute.Payment.route)", "congelarArgumentosDeCobro")
        assertTrue(montaje.contains("!secureStorage.isAuthenticated() && salidaAlPinPendiente == null"))
    }

    @Test fun `Nueva Orden de Mesas sin sesion no pide liberar la mesa ni abre el plano`() {
        val salida = entre(navegacion, "salirDeMesaTrasCobrar(\n                            alcance = pagoVm.viewModelScope", "Mesas: cobro con tarjeta completo")
        val guardia = salida.indexOf("if (salidaAlPinPendiente != null)")
        assertTrue("libera sin preguntar por la sesión", guardia in 0 until salida.indexOf("tablesRepository.clearTable("))
        val alPlano = entre(salida, "alPlano = {", "NavRoute.Tables.route")
        assertTrue("el plano se abre sin sesión", alPlano.contains("salidaAlPinPendiente != null") && alPlano.contains("NavRoute.Login.route"))
    }

    @Test fun `un cobro del POS no se abre encima del PIN en la PAX`() {
        val admision = entre(navegacion, "RemotePaymentAdmission.READY -> Unit", "val onBlumonPayment")
        assertTrue(admision.contains("ENABLE_PAX_SDK && !secureStorage.isAuthenticated()"))
        assertTrue(admision.contains("rejectRemotePaymentBeforeAuthorization("))
    }

    @Test fun `la falla al guardar el intento deja su error a la vista antes de soltar la ventana del dinero`() {
        for ((nombre, vm) in variantes) {
            val barrera = entre(vm, "!paymentAttemptLedger.markAuthorizing(durableAttemptId)) {", "authorizationUnresolved = true")
            val marca = barrera.indexOf("marcarResultadoALaVista(pantallaDeCobro, true)")
            assertTrue("[$nombre] suelta la ventana antes de marcar el error", marca in 0 until barrera.indexOf("setCharging(false)"))
            assertTrue("[$nombre] la cancelación del POS no sigue a su pantalla",
                barrera.contains("marcarResultadoALaVista(pantallaDeCobro, esResultadoALaVista(_state.value))"))
            val sinPos = entre(vm, "if (posIdToUse == null) {", "return AuthorizationResult(")
            assertTrue("[$nombre] sin comercio", sinPos.indexOf("marcarResultadoALaVista(pantallaDeCobro, true)") in 0 until sinPos.indexOf("setCharging(!discarded)"))
        }
    }

    @Test fun `la NEXGO sigue como hoy - su pantalla no retiene`() {
        val angelPay = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPayPaymentViewModel.kt").readText()
        assertTrue(!angelPay.contains("marcarResultadoALaVista") && !angelPay.contains("EstadoQueAvisa"))
    }

    @Test fun `recrear la actividad no reinicia el tope de 10 minutos`() {
        assertTrue(navegacion.contains("salidaAlPinVence = android.os.SystemClock.elapsedRealtime() + SalidaAlPin.TOPE_MS"))
        // Codex r7 #3: no una sola espera (se pausa si la PAX duerme), sino revisar el reloj desde el arranque cada 30 s.
        assertTrue(navegacion.contains("emit(android.os.SystemClock.elapsedRealtime() >= salidaAlPinVence); kotlinx.coroutines.delay(SalidaAlPin.REVISION_MS)"))
        assertTrue(navegacion.contains("vencio || SalidaAlPin.yaSalio("))
        assertTrue(!navegacion.contains("withTimeoutOrNull((salidaAlPinVence"))
    }

    @Test fun `una devolucion del POS no se abre encima del resultado con la sesion cerrada`() {
        val devolucion = entre(navegacion, "remotePaymentCoordinator.refundRequests.collect", "esDevolucion = true")
        assertTrue(devolucion.contains("if (salidaAlPinPendiente != null)"))
    }

    @Test fun `Correo y WhatsApp se apagan con su razon si la sesion se cerro`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        assertTrue(pantalla.contains("val receiptActionsAwaitingSync = pendingSyncMessage != null || sesionCerrada"))
        assertTrue(pantalla.contains("Para enviarlo por correo o WhatsApp, entra con tu PIN"))
        assertTrue(navegacion.contains("sesionCerrada = salidaAlPinPendiente != null"))
    }

    @Test fun `atras del recibo de un cobro del POS sale como el boton con la sesion cerrada`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        assertTrue(pantalla.contains("atrasEsperaAlRecibo && !sesionCerrada -> Timber.d("))
    }

    @Test fun `la foto de vinculacion se apaga con su razon si la sesion se cerro`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        assertTrue(pantalla.contains("proofOfSalePaymentId(currentState.receipt) != null && !sesionCerrada,"))
        assertTrue(pantalla.contains("PROOF_SALE_SESSION_CLOSED_MESSAGE"))
        assertTrue("cámara abierta al cerrarse la sesión", pantalla.contains("if (sesionCerrada) { showProofOfSaleCamera = false; viewingPhotoLabel = null }"))
    }

    @Test fun `la sesion vencida pregunta desde que pantalla salta`() {
        assertTrue(entre(navegacion, "is SessionEvent.Expired ->", "Session expired - navigating to Login").contains("else if (SalidaAlPin.saltaAhora(currentRoute))"))
    }
}
