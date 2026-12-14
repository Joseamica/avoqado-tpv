package com.jaac.avoqado_tpv.features.shift.presentation

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** hz:876d904b:D1 · Lo que lee el cajero en la tarjeta roja cuando el servidor rechazó el registro de un reembolso ya hecho. */
class TextoDelReembolsoRechazadoTest {

    @Test
    fun `con caso abierto no le pide al gerente conciliarlo a mano`() {
        val texto = textoDelReembolsoRechazado(
            "HTTP 400: No se pudo anotar el reembolso de \$10.00: de este cobro sólo quedan \$9.00 por reembolsar, porque otro reembolso " +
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
        assertThat(textoDelReembolsoRechazado("HTTP 400: Datos de reembolso inválidos. Verifica el monto y la información del pago original."))
            .isEqualTo(
                "El servidor rechazó el registro: Datos de reembolso inválidos. Verifica el monto y la información del pago original. " +
                    "El reembolso SÍ se hizo — NO lo repitas. Un gerente debe conciliarlo a mano con esta referencia.",
            )
    }

    @Test
    fun `la cajera no lee el codigo HTTP que la cola guarda delante del motivo`() {
        // La cola guarda «HTTP 400: <motivo>» (SyncOutcome.Permanent); visto así en la N86 el 14-dic.
        assertThat(textoDelReembolsoRechazado("HTTP 400: No se pudo anotar el reembolso de \$10.00. Avoqado ya abrió un caso para revisarlo con tu gerente"))
            .isEqualTo(
                "El servidor rechazó el registro: No se pudo anotar el reembolso de \$10.00. Avoqado ya abrió un caso para revisarlo con tu gerente. " +
                    "El reembolso SÍ se hizo — NO lo repitas.",
            )
        assertThat(textoDelReembolsoRechazado("HTTP 422: ")).startsWith("El servidor rechazó el registro: sin motivo.")
    }

    @Test
    fun `sin motivo lo dice y no culpa al servidor`() {
        assertThat(textoDelReembolsoRechazado(null)).startsWith("No se pudo registrar: sin motivo. El reembolso SÍ se hizo")
        assertThat(textoDelReembolsoRechazado("  ")).startsWith("No se pudo registrar: sin motivo. El reembolso SÍ se hizo")
    }

    @Test
    fun `un rechazo que nacio en la terminal no se le atribuye al servidor`() {
        // RefundQueueRepositoryImpl.replay: sin cuenta de comerciante se marca definitivo sin llamar al servidor.
        val texto = textoDelReembolsoRechazado("Sin cuenta de comerciante: el reembolso SÍ se hizo en la terminal y hay que registrarlo a mano")
        assertThat(texto).startsWith("No se pudo registrar: Sin cuenta de comerciante")
        assertThat(texto).doesNotContain("servidor rechazó")
        assertThat(texto).endsWith("Un gerente debe conciliarlo a mano con esta referencia.")
        // Aunque el texto local dijera «abrió un caso», sin respuesta del servidor no hay caso: el gerente lo concilia.
        assertThat(textoDelReembolsoRechazado("abrió un caso")).endsWith("Un gerente debe conciliarlo a mano con esta referencia.")
    }
}
