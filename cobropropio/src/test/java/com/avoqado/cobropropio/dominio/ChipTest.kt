package com.avoqado.cobropropio.dominio

import com.avoqado.cobropropio.dominio.CampoDelBanco.Falta
import com.avoqado.cobropropio.dominio.CampoDelBanco.Invalido
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.EntregaAlChip.COMPLETA
import com.avoqado.cobropropio.dominio.EntregaAlChip.DATO_INVALIDO
import com.avoqado.cobropropio.dominio.EntregaAlChip.SIN_ARPC
import com.avoqado.cobropropio.dominio.EntregaAlChip.SIN_RESPUESTA
import com.avoqado.cobropropio.dominio.RespuestaDelBanco.Aprobada
import com.avoqado.cobropropio.dominio.RespuestaDelBanco.Rechazada
import com.avoqado.cobropropio.dominio.RespuestaDelBanco.SinRespuesta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bloque 2 · T1: los tipos del chip en el dominio (la evidencia en texto, lo que se le entrega a la tarjeta, la privacidad). */
class ChipTest {

    private val regresos = mapOf(
        RegresoDelChip.Ok(TipoDeCriptograma.TC) to "OK:TC", RegresoDelChip.Ok(TipoDeCriptograma.AAC) to "OK:AAC",
        RegresoDelChip.Codigo(-11) to "CODIGO:-11", RegresoDelChip.Codigo(0) to "CODIGO:0", RegresoDelChip.Codigo(12345) to "CODIGO:12345",
        RegresoDelChip.Retirada to "RETIRADA", RegresoDelChip.SinAcreditar to "SIN_ACREDITAR",
        RegresoDelChip.OmitidoPorPlazo to "OMITIDO_POR_PLAZO", RegresoDelChip.NoSeLlamo to "NO_SE_LLAMO",
    )

    @Test fun `p8a cada combinacion de la evidencia da su texto exacto y tiene la FORMA`() {
        for (entrega in EntregaAlChip.entries) for ((regreso, dice) in regresos) {
            val texto = EvidenciaDelChip(entrega, regreso).aTexto()
            assertEquals("${entrega.name}|$dice", texto)
            assertTrue(texto, EvidenciaDelChip.FORMA.matches(texto))
        }
        assertEquals("SIN_RESPUESTA|CODIGO:-11", EvidenciaDelChip(SIN_RESPUESTA, RegresoDelChip.Codigo(-11)).aTexto())
        assertEquals("COMPLETA|RETIRADA", EvidenciaDelChip(COMPLETA, RegresoDelChip.Retirada).aTexto())
        assertEquals("SIN_ARPC|OK:TC", EvidenciaDelChip(SIN_ARPC, RegresoDelChip.Ok(TipoDeCriptograma.TC)).aTexto())
        assertEquals(
            "CARGA_RECHAZADA|OMITIDO_POR_PLAZO",
            EvidenciaDelChip(EntregaAlChip.CARGA_RECHAZADA, RegresoDelChip.OmitidoPorPlazo).aTexto(),
        )
    }

    @Test fun `p8b la FORMA rechaza lo que no es una evidencia`() {
        for (malo in listOf(
            "", "COMPLETA", "COMPLETA|OK:ARQC", "X|RETIRADA", "COMPLETA|0A1B2C3D4E5F6A7B", "0A1B2C3D4E5F6A7B",
            "COMPLETA|CODIGO:123456", "COMPLETA|CODIGO:", "completa|RETIRADA", "COMPLETA|RETIRADA|", " COMPLETA|RETIRADA",
        )) assertFalse(malo, EvidenciaDelChip.FORMA.matches(malo))
    }

    @Test fun `p10a entrega de una aprobada completa, sin arpc y con dato invalido`() {
        val arpc = Presente("0A1B2C3D4E5F6A7B")
        assertEquals(COMPLETA, Aprobada(Presente("00"), Presente("ABC123"), arpc).entrega())
        assertEquals(COMPLETA, Aprobada(Presente("00"), Presente("A"), Presente("0A1B2C3D")).entrega())
        assertEquals(COMPLETA, Aprobada(Presente("Z9"), Presente("ABC123"), Presente("0A".repeat(16))).entrega())
        assertEquals(SIN_ARPC, Aprobada(Presente("00"), Presente("ABC123"), Falta).entrega())
        // El 8A: dos de 0-9 o A-Z; si no, no se carga nada.
        for (codigo in listOf(Falta, Invalido, Presente("0"), Presente("000"), Presente("a0"), Presente("0-"))) {
            assertEquals("$codigo", DATO_INVALIDO, Aprobada(codigo, Presente("ABC123"), arpc).entrega())
            assertEquals("$codigo sin arpc", DATO_INVALIDO, Aprobada(codigo, Presente("ABC123"), Falta).entrega())
        }
        // La autorización: de 1 a 6 de 0-9 o A-Z.
        for (autorizacion in listOf(Invalido, Presente(""), Presente("ABC1234"), Presente("abc123"), Presente("AB 12"))) {
            assertEquals("$autorizacion", DATO_INVALIDO, Aprobada(Presente("00"), autorizacion, arpc).entrega())
        }
        // El ARPC: de 8 a 32 hexadecimales en mayúscula y de largo par.
        for (malo in listOf("0A1B2C", "0A1B2C3D4", "0A".repeat(17), "0a1b2c3d", "0A1B2C3G", "")) {
            assertEquals(malo, DATO_INVALIDO, Aprobada(Presente("00"), Presente("ABC123"), Presente(malo)).entrega())
        }
    }

    @Test fun `p10b entrega de una rechazada y de sin respuesta`() {
        assertEquals(COMPLETA, Rechazada(Presente("05")).entrega())
        assertEquals(COMPLETA, Rechazada(Presente("Z3")).entrega())
        for (codigo in listOf(Falta, Invalido, Presente("5"), Presente("055"), Presente("o5"))) {
            assertEquals("$codigo", DATO_INVALIDO, Rechazada(codigo).entrega())
        }
        assertEquals(SIN_RESPUESTA, SinRespuesta.entrega())
    }

    @Test fun `p10f falta, invalido y presente mal formado no son lo mismo`() {
        val arpc = Presente("0A1B2C3D4E5F6A7B")
        assertEquals(SIN_ARPC, Aprobada(Presente("00"), Presente("ABC123"), Falta).entrega())
        assertEquals(DATO_INVALIDO, Aprobada(Presente("00"), Presente("ABC123"), Invalido).entrega())
        assertEquals(DATO_INVALIDO, Aprobada(Presente("00"), Presente("ABC123"), Presente("XYZ")).entrega())
        assertEquals(DATO_INVALIDO, Aprobada(Presente("00"), Invalido, arpc).entrega())
        assertEquals("el 89 que falta no se carga", COMPLETA, Aprobada(Presente("00"), Falta, arpc).entrega())
        assertEquals(Presente("00"), Presente("00"))
        assertEquals(Presente("00").hashCode(), Presente("00").hashCode())
        assertNotEquals(Presente("00"), Presente("05"))
        assertEquals(3, listOf<CampoDelBanco>(Falta, Invalido, Presente("")).toSet().size)
    }

    @Test fun `privacidad el toString de la respuesta no trae ningun valor`() {
        val valores = listOf("Q7", "QX7W2K", "0A1B2C3D4E5F6A7B")
        val textos = listOf(
            Aprobada(Presente(valores[0]), Presente(valores[1]), Presente(valores[2])).toString(),
            Aprobada(Presente(valores[0]), Falta, Invalido).toString(),
            Rechazada(Presente(valores[0])).toString(),
            Presente(valores[2]).toString(),
        )
        for (t in textos) for (v in valores) assertFalse("$t trae $v", v in t)
        assertEquals("Presente(<oculto>)", Presente(valores[2]).toString())
        assertTrue(textos[1], "Presente" in textos[1] && "Falta" in textos[1] && "Invalido" in textos[1])
    }
}
