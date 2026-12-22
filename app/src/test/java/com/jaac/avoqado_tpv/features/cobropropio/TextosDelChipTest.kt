package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.motorlab.AvisoDelLector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bloque 2 · T20: los textos del chip en la pantalla de cobro, letra por letra. */
class TextosDelChipTest {

    private val folio = AttemptId.nuevo()

    @Test fun `p11a cada causa tiene su texto literal`() {
        val textos = mapOf(
            CausaDelNoSeCobro.NIP_NO_TECLEADO to "No se cobró: no se tecleó el NIP",
            CausaDelNoSeCobro.NIP_INCORRECTO to "No se cobró: NIP incorrecto",
            CausaDelNoSeCobro.TARJETA_RETIRADA to "No se cobró: se retiró la tarjeta",
            CausaDelNoSeCobro.ACERCA_LA_TARJETA to "No se cobró: acerca la tarjeta",
            CausaDelNoSeCobro.REINICIAR to "No se cobró: la terminal necesita reiniciarse",
        )
        assertEquals(textos, CausaDelNoSeCobro.entries.associateWith(::textoDeLaCausa))
        assertEquals("y es lo que pinta la pantalla", textos, CausaDelNoSeCobro.entries.associateWith { mensajeDelFinal(FinalDelMotor.NoSeCobroPor(it)) })
    }

    @Test fun `p11b la franja dice el texto de cada aviso y nada con Nada`() {
        assertEquals(Franja("No retires la tarjeta", "Teclea tu NIP en la terminal"), textoDeLaFranja(AvisoDelLector.PideNip(folio, 1)))
        assertEquals(Franja("No retires la tarjeta"), textoDeLaFranja(AvisoDelLector.NoRetiresLaTarjeta(folio)))
        assertEquals(Franja("Retira la tarjeta"), textoDeLaFranja(AvisoDelLector.RetiraLaTarjeta(folio)))
        assertEquals(
            Franja("Retira la tarjeta anterior. Para insertar, vuelve a cobrar"), textoDeLaFranja(AvisoDelLector.RetiraLaAnterior(folio)),
        )
        assertEquals(Franja("Saca la tarjeta y métela otra vez", "No se leyó el chip"), textoDeLaFranja(AvisoDelLector.MeteOtraVez(folio)))
        assertNull(textoDeLaFranja(AvisoDelLector.Nada))
    }

    /** El kernel vuelve a pedir el NIP con uno equivocado y también con «Enter» vacío: mientras se teclea, la pantalla no sabe cuál fue. */
    @Test fun `p11f el segundo aviso de NIP dice Vuelve a teclear tu NIP y ningun aviso dice NIP incorrecto`() {
        for (n in 2..3) assertEquals("Vuelve a teclear tu NIP", textoDeLaFranja(AvisoDelLector.PideNip(folio, n))?.chica)
        val avisos = (1..3).map { AvisoDelLector.PideNip(folio, it) } +
            listOf(
                AvisoDelLector.NoRetiresLaTarjeta(folio), AvisoDelLector.MeteOtraVez(folio), AvisoDelLector.RetiraLaTarjeta(folio),
                AvisoDelLector.RetiraLaAnterior(folio),
            )
        val dicho = avisos.flatMap { a -> checkNotNull(textoDeLaFranja(a)).let { listOfNotNull(it.grande, it.chica) } }
        assertEquals(emptyList<String>(), dicho.filter { "incorrecto" in it })
        assertEquals(listOf(CausaDelNoSeCobro.NIP_INCORRECTO), CausaDelNoSeCobro.entries.filter { "NIP incorrecto" in textoDeLaCausa(it) })
    }

    @Test fun `p11g PideNip y NoRetiresLaTarjeta llevan No retires la tarjeta en grande`() {
        for (aviso in (1..3).map { AvisoDelLector.PideNip(folio, it) } + AvisoDelLector.NoRetiresLaTarjeta(folio)) {
            assertEquals("$aviso", "No retires la tarjeta", textoDeLaFranja(aviso)?.grande)
        }
    }

    @Test fun `p11h la espera con soloAntena dice Acerca la tarjeta, sin el y el reembolso como hoy`() {
        assertEquals("Acerca la tarjeta", textoDeEspera(soloAntena = true, isRefund = false))
        assertEquals("Acerca o inserta la tarjeta", textoDeEspera(soloAntena = false, isRefund = false))
        for (soloAntena in listOf(true, false)) {
            assertEquals("Acerca o inserta la tarjeta para reembolso", textoDeEspera(soloAntena, isRefund = true))
        }
    }

    @Test fun `p11l la tarjeta esta adentro con PideNip y NoRetiresLaTarjeta y con ningun otro aviso`() {
        for (aviso in (1..3).map { AvisoDelLector.PideNip(folio, it) } + AvisoDelLector.NoRetiresLaTarjeta(folio)) {
            assertTrue("$aviso", tarjetaAdentro(aviso))
        }
        for (aviso in listOf(
            AvisoDelLector.Nada, AvisoDelLector.RetiraLaTarjeta(folio), AvisoDelLector.RetiraLaAnterior(folio), AvisoDelLector.MeteOtraVez(folio),
        )) assertFalse("$aviso", tarjetaAdentro(aviso))
    }

    @Test fun `z10 los textos de por que no se cobro se titulan como No se cobro`() {
        for (causa in CausaDelNoSeCobro.entries) {
            val texto = textoDeLaCausa(causa)
            assertTrue("$causa: $texto", texto.startsWith("No se cobró: "))
            assertNull("$causa", tituloDelError(texto))
        }
    }
}
