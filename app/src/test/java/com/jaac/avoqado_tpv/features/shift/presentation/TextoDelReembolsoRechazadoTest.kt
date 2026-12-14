package com.jaac.avoqado_tpv.features.shift.presentation

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** hz:876d904b:D1 · Lo que lee el cajero cuando no se pudo registrar un reembolso que la terminal ya hizo. */
class TextoDelReembolsoRechazadoTest {

    private val delServidor = "HTTP 400: No se pudo anotar el reembolso de \$10.00: de este cobro sólo quedan \$9.00 por reembolsar, " +
        "porque otro reembolso se registró antes. Avoqado ya abrió un caso para revisarlo con tu gerente"

    @Test
    fun `con caso abierto dice el motivo sin el codigo y no le pide al gerente conciliarlo a mano`() {
        assertThat(textoDelReembolsoRechazado(delServidor)).isEqualTo(
            "No se pudo registrar. Motivo: No se pudo anotar el reembolso de \$10.00: de este cobro sólo quedan \$9.00 por reembolsar, " +
                "porque otro reembolso se registró antes. Avoqado ya abrió un caso para revisarlo con tu gerente. " +
                "El reembolso SÍ se hizo — NO lo repitas.",
        )
    }

    @Test
    fun `nunca dice quien lo rechazo, porque puede ser un proxy o la propia terminal`() {
        // Proxy: 400 con HTML, RefundRecorder no adivina motivo. Terminal: sin cuenta de comerciante, sin llamar al servidor.
        for (motivo in listOf(delServidor, "HTTP 400: La respuesta no dijo por qué", "Sin cuenta de comerciante: hay que registrarlo a mano", null)) {
            val texto = textoDelReembolsoRechazado(motivo)
            assertThat(texto).startsWith("No se pudo registrar. Motivo: ")
            assertThat(texto).doesNotContain("servidor")
            assertThat(texto).doesNotContain("HTTP")
            assertThat(texto).contains("El reembolso SÍ se hizo — NO lo repitas.")
        }
    }

    @Test
    fun `sin caso el gerente lo concilia a mano, y el punto final no se repite`() {
        assertThat(textoDelReembolsoRechazado("HTTP 400: La respuesta no dijo por qué."))
            .isEqualTo(
                "No se pudo registrar. Motivo: La respuesta no dijo por qué. El reembolso SÍ se hizo — NO lo repitas. " +
                    "Un gerente debe conciliarlo a mano con esta referencia.",
            )
    }

    @Test
    fun `sin motivo lo dice`() {
        assertThat(textoDelReembolsoRechazado(null)).startsWith("No se pudo registrar. Motivo: no llegó. El reembolso SÍ se hizo")
        assertThat(textoDelReembolsoRechazado("  ")).startsWith("No se pudo registrar. Motivo: no llegó. El reembolso SÍ se hizo")
        assertThat(textoDelReembolsoRechazado("HTTP 422: ")).startsWith("No se pudo registrar. Motivo: no llegó.")
    }

    @Test
    fun `sin respuesta del servidor no hay caso aunque el texto lo diga`() {
        assertThat(textoDelReembolsoRechazado("abrió un caso")).endsWith("Un gerente debe conciliarlo a mano con esta referencia.")
    }
}
