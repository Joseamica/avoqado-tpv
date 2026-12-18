package com.jaac.avoqado_tpv.features.payment.presentation

import com.jaac.avoqado_tpv.core.presentation.components.cabeOtroDigito
import com.jaac.avoqado_tpv.features.payment.domain.avisoAlConfirmarEfectivo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Método de pago» pintaba «$45.0» y la confirmación del efectivo prometía registrar «inmediatamente» sin conexión. */
class TextosDeMetodoDePagoTest {

    private val base = "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/"

    @Test
    fun `P2 ningun importe de Metodo de pago ni de la lectura de tarjeta se pinta como llega`() {
        val metodo = File(base + "MerchantSelectionContent.kt").readText()
        assertFalse(Regex("""\$\$(totalAmount|subtotalAmount|tipAmount)\b""").containsMatchIn(metodo))
        assertFalse(File(base + "PaymentScreen.kt").readText().contains("else \"\$\$amount\""))
    }

    @Test
    fun `P2 la confirmacion del efectivo no promete registrar inmediatamente y sin conexion lo dice`() {
        assertNull(avisoAlConfirmarEfectivo(conectado = true))
        assertEquals("Sin conexión: se guarda en la terminal.", avisoAlConfirmarEfectivo(conectado = false))

        val pregunta = File(base + "PuertaDelLector.kt").readText().substringAfter("fun ConfirmarEfectivo(")
        assertTrue(pregunta.contains("avisoAlConfirmarEfectivo("))
        assertFalse(pregunta.contains("inmediatamente"))
    }

    @Test
    fun `P1 la propina a mano no admite un tercer decimal`() {
        assertTrue(cabeOtroDigito("100"))
        assertTrue(cabeOtroDigito("1."))
        assertTrue(cabeOtroDigito("1.0"))
        assertFalse(cabeOtroDigito("1.00"))

        val hoja = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/components/TipInputBottomSheet.kt").readText()
        assertTrue(hoja.contains("if (cabeOtroDigito(input))"))
        assertFalse(hoja.contains("Subtotal: \$\$subtotal"))
    }
}
