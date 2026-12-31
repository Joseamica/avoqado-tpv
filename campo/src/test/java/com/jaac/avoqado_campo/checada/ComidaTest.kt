package com.jaac.avoqado_campo.checada

import com.jaac.avoqado_campo.cola.TurnoLocal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComidaTest {
    private val i = 1_800_000_000_000L
    private val min = 60_000L
    private fun turno(inicio: Long? = null, fin: Long? = null, llaveEntrada: String? = "e1") =
        TurnoLocal(1, "s1", llaveEntrada, null, "v1", i - 60 * min, inicio?.let { "c1" }, inicio, fin)

    @Test fun `sin marcar esta pendiente`() = assertEquals(Comida.Pendiente, comidaDe(turno(), i))

    @Test fun `dura hasta el minuto 45 y ahi se cierra sola`() {
        assertEquals(Comida.EnCurso(i), comidaDe(turno(i), i + 45 * min - 1))
        assertEquals(Comida.Registrada(i, i + 45 * min), comidaDe(turno(i), i + 45 * min))
        assertEquals(i + 45 * min, Comida.EnCurso(i).cierraAt)
    }

    @Test fun `el fin que marco vale, y nunca pasa de 45 minutos`() {
        assertEquals(Comida.Registrada(i, i + 42 * min), comidaDe(turno(i, i + 42 * min), i + 43 * min))
        assertEquals(Comida.Registrada(i, i + 45 * min), comidaDe(turno(i, i + 70 * min), i + 71 * min))
    }

    @Test fun `con el reloj atrasado Vender no se queda en gris`() {
        assertFalse(enComida(turno(i), i - 1))
        assertEquals(Comida.Registrada(i, i + 45 * min), comidaDe(turno(i), i - 1))
    }

    @Test fun `solo esta en comida con el turno abierto y la comida en curso`() {
        assertTrue(enComida(turno(i), i))
        assertFalse(enComida(turno(i, i + min), i + 2 * min))
        assertFalse(enComida(turno(i, llaveEntrada = null), i + min))
        assertFalse(enComida(null, i))
    }
}
