package com.jaac.avoqado_tpv.core.presentation.navigation

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * hz:0bf412ef:D1. Con un 401 la TPV renueva la sesión y pinta «Verificando sesión...» encima de la pantalla. Ese letrero era un `Box`
 * sin `pointerInput`: en Compose los toques pasan a lo de abajo, así que la CAJERA podía tocar «Cobrar» o «Cambiar usuario» a ciegas.
 * Ahora el letrero de sesión consume los toques. Las demás pantallas de carga no cambian (algunas dependen de lo que hay debajo).
 *
 * `createComposeRule` sólo está en `androidTest`: se lee la fuente, como en `NuevaOrdenNoReabreElCobroTest`.
 */
class LetreroDeSesionBloqueaToquesTest {
    private val base = "src/main/java/com/jaac/avoqado_tpv/core/presentation/"
    private val navegacion = File(base + "navigation/AppNavigation.kt").readText()
    private val indicador = File(base + "components/AvoqadoLoadingIndicator.kt").readText()

    @Test
    fun `el letrero de sesión pasa el modificador que consume los toques`() {
        val inicio = navegacion.indexOf("private fun SessionExpiringOverlay()")
        require(inicio >= 0) { "No encontré SessionExpiringOverlay" }
        val cuerpo = navegacion.substring(inicio, navegacion.indexOf("\n}", inicio))
        assertThat(cuerpo).contains("AvoqadoLoadingOverlay(")
        assertThat(cuerpo).contains("Modifier.consumirToques()")
    }

    @Test
    fun `consumirToques se traga los toques de verdad`() {
        val inicio = indicador.indexOf("fun Modifier.consumirToques()")
        require(inicio >= 0) { "No encontré Modifier.consumirToques" }
        val cuerpo = indicador.substring(inicio, inicio + 400)
        assertThat(cuerpo).contains("pointerInput")
        assertThat(cuerpo).contains("awaitPointerEvent()")
        assertThat(cuerpo).contains("it.consume()")
    }
}
