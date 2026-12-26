package com.jaac.avoqado_tpv.features.payment.presentation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hz:828283a6:D11: en la PAX, con las estrellas y el QR arriba, la tarjeta de «Total pagado» conservaba el alto fijo de la venta de SIM (que
 * mete ahí su foto) y salía con la mitad de arriba vacía. Prueba ESTÁTICA, como [AtrasTrasUnCobroTest]; cómo se ve se acredita en el aparato.
 */
class TarjetaDeTotalesTest {

    private val exito = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        .substringAfter("private fun PaymentSuccessContent(").substringBefore("\n@Composable")
    private val fondo = exito.substringAfter("painterResource(R.drawable.ilu_ticket_background)").substringBefore("contentDescription")

    @Test
    fun `con las estrellas arriba, el fondo mide lo que mide su texto`() {
        assertTrue(exito.contains("val aLaMedida = pregunta != null && !isSerializedFlow"))
        assertTrue(fondo, Regex("""modifier = if \(aLaMedida\) \{[^}]*Modifier\.matchParentSize\(\)[^}]*} else""").containsMatchIn(fondo))
    }

    @Test
    fun `el alto fijo es solo de la venta de SIM, y la tarjeta con el QR adentro sigue igual`() {
        val fijo = fondo.substringAfter("} else")
        assertTrue(fijo, fijo.contains(".padding(top = if (isSerializedFlow) if (showProofOfSaleButton) 40.dp else 16.dp else 70.dp)"))
        assertTrue(fijo, fijo.contains(".then(if (isSerializedFlow) Modifier.height(if (showProofOfSaleButton) 200.dp else 180.dp) else Modifier)"))
        assertEquals("Un solo alto fijo en el fondo", 1, Regex("""\.height\(""").findAll(fondo).count())
    }
}
