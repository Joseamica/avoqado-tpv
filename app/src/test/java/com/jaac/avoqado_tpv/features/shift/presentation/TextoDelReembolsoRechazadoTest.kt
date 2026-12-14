package com.jaac.avoqado_tpv.features.shift.presentation

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** hz:876d904b:D1 · Lo que lee el cajero en la tarjeta roja cuando el servidor rechazó el registro de un reembolso ya hecho. */
class TextoDelReembolsoRechazadoTest {

    @Test
    fun `con caso abierto no le pide al gerente conciliarlo a mano`() {
        val texto = textoDelReembolsoRechazado(
            "No se pudo anotar el reembolso de \$10.00: de este cobro sólo quedan \$9.00 por reembolsar, porque otro reembolso " +
                "se registró antes. Avoqado ya abrió un caso para revisarlo con tu gerente",
        )
        assertThat(texto).isEqualTo(
            "El servidor rechazó el registro: No se pudo anotar el reembolso de \$10.00: de este cobro sólo quedan \$9.00 por " +
                "reembolsar, porque otro reembolso se registró antes. Avoqado ya abrió un caso para revisarlo con tu gerente. " +
                "El reembolso SÍ se hizo — NO lo repitas.",
        )
    }

    @Test
    fun `sin caso el gerente lo concilia a mano, y el punto final no se repite`() {
        assertThat(textoDelReembolsoRechazado("Datos de reembolso inválidos. Verifica el monto y la información del pago original."))
            .isEqualTo(
                "El servidor rechazó el registro: Datos de reembolso inválidos. Verifica el monto y la información del pago original. " +
                    "El reembolso SÍ se hizo — NO lo repitas. Un gerente debe conciliarlo a mano con esta referencia.",
            )
    }

    @Test
    fun `sin motivo lo dice`() {
        assertThat(textoDelReembolsoRechazado(null)).startsWith("El servidor rechazó el registro: sin motivo. El reembolso SÍ se hizo")
        assertThat(textoDelReembolsoRechazado("  ")).startsWith("El servidor rechazó el registro: sin motivo. El reembolso SÍ se hizo")
    }
}
