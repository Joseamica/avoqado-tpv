package com.jaac.avoqado_tpv.features.payment.presentation.angelpay

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hz:5dfef1d7:D1: el fondo gris bajaba 80 dp para que sobresaliera el QR aunque no hubiera QR (venta en efectivo sin internet), y
 * «Total pagado» quedaba montado en su borde. Prueba ESTÁTICA, como `TarjetaDeTotalesTest`; cómo se ve se acredita en el aparato.
 */
class TarjetaDelReciboNexgoTest {

    private val nota = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPaySuccessContent.kt").readText()
        .substringAfter("🧾 La nota.").substringBefore("── Cash indicator")

    @Test
    fun `el fondo solo baja para el QR si de verdad se pinta un QR`() {
        assertTrue(nota, nota.contains("topOverlap = if (isSerializedFlow || pregunta != null || qrUrl == null) 16.dp else 80.dp"))
        assertTrue(nota, nota.contains("} else if (qrUrl != null) {"))
    }

    @Test
    fun `sin QR el primer renglon no se pega al borde de arriba`() {
        assertTrue(nota, Regex("""\} else \{\s+Spacer\(modifier = Modifier\.height\(36\.dp\)\)\s+\}\s+\} else if \(canTakeProofOfSalePhoto\)""").containsMatchIn(nota))
    }
}
