package com.jaac.avoqado_tpv.features.permissions.presentation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D8 (hz:1d10e3f9:D8): sin «Cobrar» el cobro se apaga antes de pedir la tarjeta; sin lista conocida no se apaga nada. */
class PermisoDeCobrarTest {

    @Test fun `con Cobrar en la lista no hay motivo`() =
        assertNull(PermisoDeCobrar.motivo(setOf("menu:read", "payments:create")))

    @Test fun `la lista dice que no - el motivo con lo que hay que hacer`() =
        assertEquals(
            "Tu puesto no puede cobrar. Pide a alguien con el permiso «Cobrar» que cobre.",
            PermisoDeCobrar.motivo(setOf("menu:read", "orders:read")),
        )

    @Test fun `lista vacia (dado de baja) tambien es no`() =
        assertEquals(PermisoDeCobrar.MOTIVO, PermisoDeCobrar.motivo(emptySet()))

    @Test fun `sin lista conocida no se apaga nada`() = assertNull(PermisoDeCobrar.motivo(null))

    /** Prueba ESTÁTICA, como `AngelPayPaymentScreenSalidaTest`: las pruebas de JVM del repo no montan Compose. */
    @Test fun `las dos pantallas de cobro apagan tarjeta y efectivo con el motivo, menos en un reembolso`() {
        for (ruta in listOf(
            "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt",
            "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPayPaymentScreen.kt",
        )) {
            val pantalla = File(ruta).readText()
            assertTrue("$ruta: lee el permiso (en PAX, fuera del reembolso)",
                pantalla.contains("rememberMotivoSinPermisoDeCobrar()" + if ("angelpay" in ruta) "\n" else ".takeUnless { isRefundMode }"))
            assertTrue("$ruta: el motivo del permiso va primero",
                pantalla.contains("motivoSinTarjeta = motivoSinPermiso ?: currentState.motivoSinTarjeta"))
            assertTrue("$ruta: sin permiso no se ofrece efectivo",
                pantalla.contains("CobroRemotoDelPos.permiteEfectivoYCripto(paymentSource) && motivoSinPermiso == null"))
        }
    }
}
