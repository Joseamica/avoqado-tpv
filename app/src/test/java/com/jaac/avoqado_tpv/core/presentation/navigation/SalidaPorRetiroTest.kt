package com.jaac.avoqado_tpv.core.presentation.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** hz:44e1b3e6:D1: cuándo se cierra la app de una terminal que Avoqado retiró con la app abierta. */
class SalidaPorRetiroTest {
    /** [cobro]: una pantalla de cobro abierta, eligiendo propina o leyendo la tarjeta. [dinero]: con el banco. */
    private fun toca(ruta: String?, cobro: Boolean = false, dinero: Boolean = false, kiosco: Boolean = false, suPantalla: Boolean = true, llevaMs: Long = 0) =
        SalidaPorRetiro.toca(ruta, kiosco, suPantalla, cobroEnCurso = cobro || dinero, dineroEnCurso = dinero, sinCobroMs = llevaMs)

    @Test fun `sin cobro se cierra desde cualquier pantalla`() {
        for (ruta in listOf(NavRoute.Home.route, NavRoute.Login.route, NavRoute.Tables.route, NavRoute.Payments.route)) {
            assertTrue(ruta, toca(ruta))
        }
    }

    @Test fun `en el arranque y en Activar Terminal no hace nada, y sin pantalla todavia tampoco`() {
        assertFalse(toca(NavRoute.Splash.route))
        assertFalse(toca(NavRoute.Activation.route, llevaMs = SalidaAlPin.TOPE_MS))
        assertFalse(toca(null))
    }

    @Test fun `el dinero en curso nunca se corta, ni pasado el tope ni fuera de su pantalla`() {
        for (ruta in NavRoute.RUTAS_DEL_COBRO_CON_TARJETA + NavRoute.Home.route + null) for (suya in listOf(true, false)) {
            assertFalse("$ruta", toca(ruta, dinero = true, suPantalla = suya, llevaMs = SalidaAlPin.TOPE_MS * 2))
        }
    }

    @Test fun `el cobro que tenia en pantalla se termina, aunque todavia no llegue al banco`() {
        for (ruta in SalidaPorRetiro.RUTAS_DEL_COBRO) assertFalse(ruta, toca(ruta, cobro = true, llevaMs = SalidaAlPin.TOPE_MS * 2))
    }

    // Codex r5 #1 a #3: deshacer una separación, «Nuevo Pago» y volver de un cobro de la tablet caían en otra pantalla DE COBRO y se quedaba abierta.
    @Test fun `al pasar a otra pantalla se cierra, aunque tambien sea de cobro`() {
        for (ruta in SalidaPorRetiro.RUTAS_DEL_COBRO) {
            assertTrue(ruta, toca(ruta, suPantalla = false))
            assertTrue("$ruta con otro cobro ya abierto", toca(ruta, suPantalla = false, cobro = true))
        }
    }

    // Codex r5 #4: «Historial de Pagos» abierto encima de un cobro que esperaba la propina.
    @Test fun `un cobro a medias debajo de otra pantalla no la deja abierta`() {
        assertTrue(toca(NavRoute.Payments.route, cobro = true))
    }

    // N86, 28-dic: en Mesas le quitaba «Cobro registrado», con su QR e «Imprimir ticket», a los 26 s. Codex r1 #6: y «Pagado con saldo», al instante.
    @Test fun `ve su resultado y sale ella, en la PAX, en la NEXGO, en la devolucion, en el efectivo de Mesas y con saldo, con tope`() {
        assertEquals(
            NavRoute.RUTAS_DEL_COBRO_CON_TARJETA + NavRoute.TableCheckout.route + NavRoute.SaldoDeRegalo.route,
            SalidaPorRetiro.RUTAS_DEL_COBRO,
        )
        for (ruta in SalidaPorRetiro.RUTAS_DEL_COBRO) {
            assertFalse(ruta, toca(ruta, llevaMs = SalidaAlPin.TOPE_MS - 1))
            assertTrue("$ruta: a los 10 min la clienta ya se fue", toca(ruta, llevaMs = SalidaAlPin.TOPE_MS))
        }
    }

    @Test fun `el kiosco tambien se cierra, al terminar el cobro`() {
        assertTrue(toca(null, kiosco = true))
        assertTrue(toca(NavRoute.Splash.route, kiosco = true))
        assertFalse(toca(NavRoute.Home.route, kiosco = true, cobro = true))
    }

    // De fuente, como SalidaAlPinFuenteTest: el composable de la raíz no se alcanza con una prueba de comportamiento.
    private val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()

    @Test fun `la raiz revisa sola la activacion y avisa con el evento que ya sabe cerrar`() {
        val revision = navegacion.substringAfter("SalidaPorRetiro.REVISION_MS").substringBefore("LaunchedEffect(")
        assertTrue(revision.contains("deviceInfoManager.isDeviceActivated()"))
        assertTrue("los dos motores y el propio", revision.contains("commandExecutor.dineroEnCurso()") && revision.contains("commandExecutor.cobroEnCurso()"))
        assertTrue("la pantalla que tenía, o la que movió dinero", revision.contains("if (suPantalla == null || dineroEnCurso) suPantalla = pantalla?.id"))
        assertTrue("el cobro con saldo", revision.contains("cobroConSaldo.motivoParaNoCobrarRemoto(null) != null"))
        assertTrue("el efectivo de Mesas que se está guardando", revision.contains("tableSession().efectivoSinGuardar.get() > 0"))
        assertTrue(revision.contains("sessionManager.notifyTerminalDeactivated()"))
        assertFalse("quedó una revisión suelta", navegacion.contains("deviceInfoManager.getVenueId() == null"))
    }

    @Test fun `un cobro que manda la tablet no se abre en una terminal retirada, ni antes ni despues de esperar al lector`() {
        val antes = navegacion.substringAfter("motivoDelCandado = {").substringBefore("CobroRemotoDelPos.motivoDelCandado(")
        val despues = navegacion.substringAfter("RemotePaymentAdmission.READY -> Unit").substringBefore("val onBlumonPayment")
        assertTrue(antes.contains("motivoDeSalida()"))
        assertTrue(despues.contains("motivoDeSalida()") && despues.contains("rejectRemotePaymentBeforeAuthorization("))
        val motivo = navegacion.substringAfter("val motivoDeSalida").substringBefore("LaunchedEffect(")
        assertTrue(motivo.contains("secureStorage.estaRetirada()") && motivo.contains("salidaAlPinPendiente != null"))
    }

    @Test fun `al reactivarla la app se vuelve a abrir, y al abrir pide PIN`() {
        val activada = navegacion.substringAfter("is ActivationState.AlreadyActivated ->").substringBefore("else -> {")
        assertTrue(activada.contains("if (viewModel.hayQueReabrir)") && activada.contains("reiniciarLaApp(context)"))
        assertEquals("con el SERVIDOR y sin él", 2, Regex("hasValidSession = secureStorage\\.abreEnInicio\\(\\)").findAll(navegacion).count())
    }
}
