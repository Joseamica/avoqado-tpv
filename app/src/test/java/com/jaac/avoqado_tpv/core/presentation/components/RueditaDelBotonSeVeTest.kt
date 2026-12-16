package com.jaac.avoqado_tpv.core.presentation.components

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * hz:403fe421:D4. Un botón que está trabajando se apaga, y su fondo pasa a ser el de apagado (`surfaceVariant`). La ruedita iba del
 * color del texto ENCENDIDO (`onPrimary`), casi igual a ese fondo: el MESERO veía el botón gris y vacío. Va del color del
 * contenido que el propio botón reparte (`LocalContentColor`), que apagado sí contrasta.
 *
 * `createComposeRule` sólo está en `androidTest`: se lee la fuente, como en `CargasBloqueanToquesTest`.
 */
class RueditaDelBotonSeVeTest {
    private val base = "src/main/java/com/jaac/avoqado_tpv/"

    /** hz:7bbb5c5d:D1. La misma falla en botones que no son de cobrar. Se busca desde el `if` de «trabajando» de cada botón. */
    @Test
    fun `la ruedita de activar, validar, enviar, retirar y aceptar usa el color del contenido apagado`() {
        val casos = listOf(
            "features/activation/presentation/ActivationScreen.kt" to "onActivate(activationCode)",
            "features/referrals/presentation/ReferralCaptureSection.kt" to "if (isValidating) {",
            "features/support/presentation/SupportScreen.kt" to "enabled = message.isNotBlank() && !isLoading",
            "features/cash_out/presentation/MyCommissionsScreen.kt" to "if (uiState.isWithdrawing) {",
            "features/sim_custody/presentation/MisSimsScreen.kt" to "if (isAccepting) {",
        )
        for ((ruta, marca) in casos) {
            val ruedita = File(base + ruta).readText().substringAfter(marca, missingDelimiterValue = "")
                .substringAfter("CircularProgressIndicator(", missingDelimiterValue = "").substringBefore("} else {")
            assertWithMessage(ruta).that(ruedita).contains("color = LocalContentColor.current")
        }
    }

    @Test
    fun `la ruedita de los botones de cobrar usa el color del contenido apagado`() {
        val casos = listOf(
            "core/presentation/components/AvoqadoButton.kt" to "fun AvoqadoButton(",
            "features/tables/presentation/TableCheckoutScreen.kt" to "private fun CheckoutChargeButton(",
        )
        for ((ruta, funcion) in casos) {
            val cuerpo = File(base + ruta).readText().substringAfter(funcion, missingDelimiterValue = "").substringBefore("\n}\n")
            val ruedita = cuerpo.substringAfter("CircularProgressIndicator(", missingDelimiterValue = "").substringBefore("strokeWidth")
            assertWithMessage("$ruta $funcion").that(ruedita).contains("color = LocalContentColor.current")
        }
    }
}
