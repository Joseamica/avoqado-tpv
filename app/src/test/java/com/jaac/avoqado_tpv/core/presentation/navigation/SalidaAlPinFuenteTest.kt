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
}
