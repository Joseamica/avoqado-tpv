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
            CausaDelNoSeCobro.NIP_INCORRECTO to "No se cobró: NIP incorrecto o bloqueado",
            CausaDelNoSeCobro.TARJETA_RETIRADA to "No se cobró: se retiró la tarjeta",
            CausaDelNoSeCobro.ACERCA_LA_TARJETA to "No se cobró: toca «Reintentar» y acerca la tarjeta",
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
            Franja("Si hay una tarjeta en la ranura, sácala", "Para insertar, vuelve a cobrar"),
            textoDeLaFranja(AvisoDelLector.RetiraLaAnterior(folio)),
        )
        assertEquals(Franja("Saca la tarjeta y métela otra vez", "No se leyó el chip"), textoDeLaFranja(AvisoDelLector.MeteOtraVez(folio)))
        assertNull(textoDeLaFranja(AvisoDelLector.Nada))
    }

    /** El kernel vuelve a pedir el NIP con uno equivocado y también con «Enter» vacío: mientras se teclea, la pantalla no sabe cuál fue. */
    @Test fun `p11f el segundo aviso de NIP dice Vuelve a teclear tu NIP y ningun aviso dice NIP incorrecto`() {
        for (n in 2..3) {
            assertEquals(Franja("No retires la tarjeta", "Vuelve a teclear tu NIP"), textoDeLaFranja(AvisoDelLector.PideNip(folio, n)))
        }
        val avisos = (1..3).map { AvisoDelLector.PideNip(folio, it) } +
            listOf(
                AvisoDelLector.NoRetiresLaTarjeta(folio), AvisoDelLector.MeteOtraVez(folio), AvisoDelLector.RetiraLaTarjeta(folio),
                AvisoDelLector.RetiraLaAnterior(folio),
            )
        val dicho = avisos.flatMap { a -> checkNotNull(textoDeLaFranja(a)).let { listOfNotNull(it.grande, it.chica) } }
        assertEquals(emptyList<String>(), dicho.filter { "incorrecto" in it })
        assertEquals(listOf(CausaDelNoSeCobro.NIP_INCORRECTO), CausaDelNoSeCobro.entries.filter { "NIP incorrecto" in textoDeLaCausa(it) })
    }

    /** Con `MeteOtraVez` la antena está apagada hasta que saquen la tarjeta: el centro pide lo mismo que la franja. */
    @Test fun `p11h la espera con soloAntena dice Acerca la tarjeta, con MeteOtraVez lo de la franja, y el reembolso su texto`() {
        val otraVez = AvisoDelLector.MeteOtraVez(folio)
        val losDemas = listOf(
            AvisoDelLector.Nada, AvisoDelLector.PideNip(folio, 1), AvisoDelLector.NoRetiresLaTarjeta(folio),
            AvisoDelLector.RetiraLaTarjeta(folio), AvisoDelLector.RetiraLaAnterior(folio),
        )
        for (aviso in losDemas) {
            assertEquals("$aviso", "Acerca la tarjeta", textoDeEspera(soloAntena = true, isRefund = false, aviso = aviso))
            assertEquals("$aviso", "Acerca o inserta la tarjeta", textoDeEspera(soloAntena = false, isRefund = false, aviso = aviso))
        }
        for (soloAntena in listOf(true, false)) {
            assertEquals("Saca la tarjeta y métela otra vez", textoDeEspera(soloAntena, isRefund = false, aviso = otraVez))
            // El del motor sólo se lee acercándola; el del SDK, como hoy.
            val reembolso = if (soloAntena) "Acerca la misma tarjeta con la que se pagó" else "Acerca o inserta la tarjeta para reembolso"
            for (aviso in losDemas + otraVez) {
                assertEquals("$aviso", reembolso, textoDeEspera(soloAntena, isRefund = true, aviso = aviso))
            }
        }
    }

    /** A meses la antena nunca se abre: la espera no puede pedir que acerquen la tarjeta, y la franja sigue mandando. */
    @Test fun `a meses la espera solo pide insertar la tarjeta`() {
        for (soloAntena in listOf(true, false)) {
            assertEquals("Inserta la tarjeta", textoDeEspera(soloAntena, isRefund = false, aviso = AvisoDelLector.Nada, soloChip = true))
            assertEquals(
                "Saca la tarjeta y métela otra vez",
                textoDeEspera(soloAntena, isRefund = false, aviso = AvisoDelLector.MeteOtraVez(folio), soloChip = true),
            )
        }
    }

    /** Visto en la PAX el 24-dic: a meses el texto pedía insertarla y el dibujo grande era el de acercarla. Los dos dicen siempre lo mismo. */
    @Test fun `el dibujo de acercar sale solo cuando el texto pide acercarla`() {
        val avisos = listOf(
            AvisoDelLector.Nada, AvisoDelLector.PideNip(folio, 1), AvisoDelLector.NoRetiresLaTarjeta(folio),
            AvisoDelLector.RetiraLaTarjeta(folio), AvisoDelLector.RetiraLaAnterior(folio), AvisoDelLector.MeteOtraVez(folio),
        )
        val siNo = listOf(true, false)
        for (aviso in avisos) for (soloAntena in siNo) for (isRefund in siNo) for (soloChip in siNo) {
            val texto = textoDeEspera(soloAntena, isRefund, aviso, soloChip)
            assertEquals("«$texto» con $aviso", "Acerca" !in texto, soloSeInserta(isRefund, aviso, soloChip))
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

    /** Un NIP malo más y la tarjeta bloquea el suyo: se dice aunque sea la primera vez que lo pide. */
    @Test fun `p11m con un solo intento la franja dice Ultimo intento de NIP en cualquier aviso`() {
        val deHoy = listOf("Teclea tu NIP en la terminal", "Vuelve a teclear tu NIP", "Vuelve a teclear tu NIP")
        for (n in 1..3) {
            assertEquals(Franja("No retires la tarjeta", "Último intento de NIP"), textoDeLaFranja(AvisoDelLector.PideNip(folio, n, ultimo = true)))
            assertEquals(Franja("No retires la tarjeta", deHoy[n - 1]), textoDeLaFranja(AvisoDelLector.PideNip(folio, n, ultimo = false)))
        }
    }

    /** Ya leída, el aviso se quita si la sacan antes de salir al banco, y también justo antes del error: el centro no la vuelve a pedir. */
    @Test fun `p11n leido el chip el centro ya no pide la tarjeta salvo que el lector pida meterla otra vez`() {
        val adentro = AvisoDelLector.NoRetiresLaTarjeta(folio)
        val sigue = mapOf(
            listOf(adentro, AvisoDelLector.Nada) to true,
            listOf(AvisoDelLector.PideNip(folio, 1), adentro, AvisoDelLector.RetiraLaTarjeta(folio)) to true,
            listOf(adentro, AvisoDelLector.MeteOtraVez(folio), AvisoDelLector.Nada) to false,
            listOf(AvisoDelLector.Nada) to false,
            listOf(AvisoDelLector.RetiraLaAnterior(folio)) to false,
        )
        assertEquals(sigue, sigue.mapValues { (avisos) -> avisos.fold(false, ::sigueConElChip) })
    }

    @Test fun `z10 los textos de por que no se cobro se titulan como No se cobro`() {
        for (causa in CausaDelNoSeCobro.entries) {
            val texto = textoDeLaCausa(causa)
            assertTrue("$causa: $texto", texto.startsWith("No se cobró: "))
            assertNull("$causa", tituloDelError(texto))
        }
    }
}
