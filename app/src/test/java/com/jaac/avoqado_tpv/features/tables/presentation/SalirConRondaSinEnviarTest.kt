package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/**
 * hz:403fe421:D6: la flecha y el botón físico de «atrás» borraban lo capturado sin preguntar. Cableado ESTÁTICO, como
 * [TableCheckoutScreenSalidaTest] (estas pruebas no montan la pantalla completa); el recorrido real se hace en la terminal.
 */
class SalirConRondaSinEnviarTest {

    private val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/TableOrderScreen.kt").readText()

    @Test
    fun la_flecha_y_el_boton_fisico_preguntan_por_el_mismo_camino() {
        assertThat(pantalla).contains("BackHandler(enabled = true) { intentarSalir() }")
        assertThat(pantalla).contains("onNavigateBack = intentarSalir,")
        assertThat(pantalla).contains("if (viewModel.productosSinEnviar.value > 0) preguntaAlSalir = true else salirAlPlano()")
        // Nadie más tira la ronda desde la pantalla.
        assertThat(Regex("""viewModel\.exitToFloor\(\)""").findAll(pantalla).count()).isEqualTo(1)
    }

    @Test
    fun la_pregunta_dice_cuantos_se_pierden() {
        assertThat(textoDeProductosSinEnviar(1)).isEqualTo("Tienes 1 producto sin enviar a cocina. Si sales ahora se descarta.")
        assertThat(textoDeProductosSinEnviar(3)).isEqualTo("Tienes 3 productos sin enviar a cocina. Si sales ahora se descartan.")
        assertThat(textoDeProductosSinEnviar(1, seQuedan = true)).isEqualTo("Tienes 1 producto sin enviar a cocina. Si sales ahora se queda guardado en esta mesa.")
        assertThat(textoDeProductosSinEnviar(3, seQuedan = true)).isEqualTo("Tienes 3 productos sin enviar a cocina. Si sales ahora se quedan guardados en esta mesa.")
    }
}
