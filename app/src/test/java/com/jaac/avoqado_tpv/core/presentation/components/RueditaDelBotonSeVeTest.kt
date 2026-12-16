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
