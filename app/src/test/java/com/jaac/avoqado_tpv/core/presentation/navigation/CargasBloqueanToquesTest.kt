package com.jaac.avoqado_tpv.core.presentation.navigation

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * hz:121812d1:D1. Las pantallas de carga con algo tocable debajo (y una salida que no es un toque) consumen los toques: antes la
 * CAJERA podía tocar los mosaicos del Inicio, el teclado o la cuenta de abajo a ciegas. «Cambiando cuenta...» de
 * `MerchantSelectionContent` NO bloquea a propósito: en la Nexgo sale mientras AngelPay se recupera (o falla) y «Efectivo» sigue
 * disponible debajo (`AngelPayMetodosDePago.kt`, T26).
 *
 * `createComposeRule` sólo está en `androidTest`: se lee la fuente, como en `LetreroDeSesionBloqueaToquesTest`.
 */
class CargasBloqueanToquesTest {
    private val base = "src/main/java/com/jaac/avoqado_tpv/"
    private fun fuente(ruta: String) = File(base + ruta).readText()

    /** El texto de la llamada a `AvoqadoLoadingOverlay` que contiene [mensaje], hasta su `)` de cierre. */
    private fun llamadas(ruta: String, mensaje: String): List<String> {
        val texto = fuente(ruta)
        val res = mutableListOf<String>()
        var desde = 0
        while (true) {
            val i = texto.indexOf(mensaje, desde).takeIf { it >= 0 } ?: break
            val inicio = texto.lastIndexOf("AvoqadoLoadingOverlay(", i)
            var nivel = 0
            var fin = inicio
            for (j in inicio until texto.length) {
                if (texto[j] == '(') nivel++
                if (texto[j] == ')') { nivel--; if (nivel == 0) { fin = j; break } }
            }
            res += texto.substring(inicio, fin + 1)
            desde = i + mensaje.length
        }
        require(res.isNotEmpty()) { "No encontré «$mensaje» en $ruta" }
        return res
    }

    @Test
    fun `las cargas con algo tocable debajo consumen los toques`() {
        val casos = listOf(
            "core/presentation/navigation/AppNavigation.kt" to "\"Preparando sistema de pagos...\"",
            "core/presentation/navigation/AppNavigation.kt" to "\"Inicializando Blumon...\"",
            "core/presentation/screens/WelcomeScreen.kt" to "\"Sincronizando terminal...\"",
            "features/authentication/presentation/LoginScreen.kt" to "\"Autenticando...\"",
            "features/payment/presentation/PaymentScreen.kt" to "\"Preparando pago...\"",
            "features/payment/presentation/PaymentScreen.kt" to "\"Cambiando cuenta...\"",
            "features/payment/presentation/PaymentScreen.kt" to "\"Guardando foto…\"",
        )
        for ((ruta, mensaje) in casos) for (llamada in llamadas(ruta, mensaje)) {
            assertWithMessage("$ruta $mensaje").that(llamada).contains("Modifier.consumirToques()")
        }
    }

    @Test
    fun `Cambiando cuenta de la selección de cuenta deja tocar Efectivo debajo`() {
        val llamada = llamadas("features/payment/presentation/MerchantSelectionContent.kt", "\"Cambiando cuenta...\"").single()
        assertThat(llamada).doesNotContain("consumirToques")
    }
}
