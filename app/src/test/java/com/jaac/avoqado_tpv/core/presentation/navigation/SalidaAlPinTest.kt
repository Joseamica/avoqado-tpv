package com.jaac.avoqado_tpv.core.presentation.navigation

import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder.Retencion
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SalidaAlPinTest {
    private val pax = NavRoute.Payment.route
    private val nexgo = NavRoute.AngelPayPayment.route
    private val activa = Retencion(activa = true, vecesSoltada = 3)

    @Test fun `D20 aplaza solo en la pantalla de cobro con la tarjeta en el banco o el resultado a la vista`() {
        assertTrue(SalidaAlPin.aplazar(pax, kiosco = false, retencion = activa, esPax = true))
        assertFalse("A1: la NEXGO como hoy", SalidaAlPin.aplazar(nexgo, kiosco = false, retencion = activa, esPax = true))
        assertFalse("A1: la app de la NEXGO como hoy", SalidaAlPin.aplazar(pax, kiosco = false, retencion = activa, esPax = false))
        assertFalse("esperando tarjeta: no se cobró, al PIN como hoy", SalidaAlPin.aplazar(pax, false, Retencion(false, 3), esPax = true))
        assertFalse("otra pantalla", SalidaAlPin.aplazar(NavRoute.Home.route, false, activa, esPax = true))
        assertFalse("kiosco legacy: como hoy", SalidaAlPin.aplazar(pax, kiosco = true, retencion = activa, esPax = true))
    }

    @Test fun `D20 salta al PIN al salir del resultado retenido`() {
        assertFalse("sigue viendo el Aprobado", SalidaAlPin.yaSalio(pax, activa, marca = 3))
        assertTrue("Listo o atrás", SalidaAlPin.yaSalio(NavRoute.Home.route, activa, marca = 3))
        assertTrue("Nuevo cobro", SalidaAlPin.yaSalio(pax, Retencion(false, 4), marca = 3))
        assertTrue("Reintentar y otra tarjeta ya en el banco", SalidaAlPin.yaSalio(pax, Retencion(true, 4), marca = 3))
    }

    // hz:4c6cc82a:D18, visto en la PAX: el 401 de la sesión ya muerta llegaba con la mudanza apuntada, la regresaba al PIN y nunca se volvía a abrir.
    @Test fun `una sesion que muere no saca a nadie de Activar Terminal ni del PIN`() {
        assertFalse(SalidaAlPin.saltaAhora(NavRoute.Activation.route))
        assertFalse(SalidaAlPin.saltaAhora(NavRoute.Login.route))
        assertTrue(SalidaAlPin.saltaAhora(NavRoute.Home.route))
        assertTrue(SalidaAlPin.saltaAhora(null))
    }
}
