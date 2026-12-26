package com.jaac.avoqado_tpv.features.calificacion

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conElPulgarApoyado
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.esperarMs
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.seLlama
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.textosCortados
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import com.jaac.avoqado_tpv.features.tables.presentation.tocarConElDedo
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lo que ve y toca el CLIENTE en «Pago aprobado», igual en la PAX y en la Nexgo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class CalificacionYaPagadaEnPantallaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private val nueva = Calificacion("t1", sePregunta = true, motivos = listOf("Tiempo de espera", "Atención", "Producto", "Otro"), enElTicket = true)
    private var estrellas = 0
    private var motivo = ""
    private fun pinta(c: Calificacion, ticket: String? = "https://x/receipt/t1") = nodos {
        CalificacionYaPagadaContent(c, ticket, onEstrellas = { estrellas = it }, onMotivo = { motivo = it })
    }

    @Test
    fun `pregunta, cinco estrellas con nombre y su ticket`() {
        val p = pinta(nueva)
        assertThat(p.textos()).containsAtLeast("¿Cómo te atendimos?", "O escanea tu ticket y califica desde tu celular")
        assertThat(p.any { it.seLlama("Código QR del ticket") }).isTrue()
        p.queSeTocan().single { it.seLlama("4 estrellas") }.tocar()
        assertThat(estrellas).isEqualTo(4)
    }

    @Test
    fun `si el ticket no trae estrellas no promete calificar desde el celular, y sin recibo no hay QR`() {
        assertThat(pinta(nueva.copy(enElTicket = false)).textos()).contains("Escanea para ver tu ticket")
        assertThat(pinta(nueva, ticket = null).any { it.seLlama("Código QR del ticket") }).isFalse()
    }

    @Test
    fun `con 5 y liga del negocio el QR es de Google, tambien sin recibo`() {
        val p = pinta(nueva.copy(estrellas = 5, enviada = true, ligaDeGoogle = "https://search.google.com/x"), ticket = null)
        assertThat(p.textos()).containsAtLeast("¡Gracias! ¿Nos ayudas en Google?", "Escanea con tu celular")
        assertThat(p.any { it.seLlama("Código QR para calificar en Google") }).isTrue()
        assertThat(p.queSeTocan()).isEmpty()
    }

    @Test
    fun `con 5 sin liga, y con 4, solo da las gracias`() {
        assertThat(pinta(nueva.copy(estrellas = 5, enviada = true)).textos()).contains("¡Gracias!")
        assertThat(pinta(nueva.copy(estrellas = 4, enviada = true, ligaDeGoogle = "https://g")).any { it.seLlama("Código QR del ticket") }).isTrue()
    }

    @Test
    fun `con 2 pide el motivo con un toque, y con letra grande se lee completo`() {
        conLetraGrande()
        val p = pinta(nueva.copy(estrellas = 2))
        assertThat(p.textos()).contains("¿Qué podemos mejorar?")
        p.queSeTocan().single { it.dice("Tiempo de espera") }.tocar()
        assertThat(motivo).isEqualTo("Tiempo de espera")
        assertThat(textosCortados()).isEmpty()
    }

    private var c by mutableStateOf(nueva)
    private var franja by mutableStateOf(0.dp)

    /** La pregunta que responde a los toques. Devuelve el centro de cada estrella. */
    private fun viva(ticket: String?, donde: Alignment = Alignment.Center): List<Offset> {
        val nodos = nodos {
            Box(Modifier.fillMaxSize().padding(top = franja), contentAlignment = donde) {
                CalificacionYaPagadaContent(c, ticket, onEstrellas = { c = c.copy(estrellas = it, enviada = it > 3) }, onMotivo = { motivo = it })
            }
        }
        return (1..5).map { n -> nodos.single { it.seLlama(if (n == 1) "1 estrella" else "$n estrellas") }.boundsInRoot.center }
    }

    /**
     * Auditoría del código r1 y r2 #1: en la Nexgo el ticket va centrado. Sin QR, al salir los motivos crecía, las estrellas subían y el
     * siguiente toque en el mismo lugar mandaba un motivo que el cliente no eligió.
     */
    private fun tocarSiempreEnElMismoLugar(ticket: String?) {
        val estrella = viva(ticket)
        repeat(4) { tocarConElDedo(estrella[1]); esperarMs(310) }
        assertThat(laPantallaAhora().textos()).contains("¿Qué podemos mejorar?")
        assertThat(motivo).isEmpty()
        if (ticket == null) {
            tocarConElDedo(estrella[3])
            assertThat(c.estrellas).isEqualTo(4)
        }
        assertThat(motivo).isEmpty()
    }

    /** Lo rechazado no deja muerto el botón: con una pausa, el motivo sí entra. */
    private fun unMotivoAProposito() {
        esperarMs(800)
        tocarConElDedo(laPantallaAhora().queSeTocan().single { it.dice("Atención") }.boundsInRoot.center)
        assertThat(motivo).isEqualTo("Atención")
    }

    /** Auditoría del código r3 #1a: «Conectado» se quita entre dos toques, todo sube 44 dp y el motivo queda donde estaba la estrella. */
    @Test
    fun `si la franja de arriba se quita entre dos toques, el segundo no elige motivo`() {
        franja = 44.dp
        val dos = viva("https://x/receipt/t1", Alignment.TopCenter)[1]
        tocarConElDedo(dos)
        franja = 0.dp
        esperarMs(200)
        tocarConElDedo(dos)
        assertThat(motivo).isEmpty()
        unMotivoAProposito()
    }

    /** r3 #1b: el segundo toque de un doble toque cae un milímetro abajo de la estrella. */
    @Test
    fun `el segundo toque un poco mas abajo tampoco`() {
        val dos = viva("https://x/receipt/t1", Alignment.TopCenter)[1]
        tocarConElDedo(dos)
        tocarConElDedo(dos + Offset(0f, 64f)) // 32 dp: 8 abajo de la estrella
        assertThat(motivo).isEmpty()
        unMotivoAProposito()
    }

    /** r3 #1c: el pulgar que sostiene la terminal ya estaba apoyado donde va a salir el motivo. */
    @Test
    fun `soltar un dedo que ya estaba apoyado en el hueco tampoco`() {
        val dos = viva(ticket = null)[1]
        conElPulgarApoyado(dos + Offset(0f, 112f)) { toca -> toca(dos) }
        assertThat(laPantallaAhora().textos()).contains("¿Qué podemos mejorar?")
        assertThat(motivo).isEmpty()
        unMotivoAProposito()
    }

    @Test
    fun `sin QR las estrellas no se mueven y tocar otra vez ahi corrige, no elige motivo`() = tocarSiempreEnElMismoLugar(ticket = null)

    @Test
    fun `sin QR y con letra grande, igual`() {
        conLetraGrande()
        tocarSiempreEnElMismoLugar(ticket = null)
    }

    @Test
    fun `con QR, tocar otra vez en el mismo lugar tampoco elige motivo`() = tocarSiempreEnElMismoLugar("https://x/receipt/t1")

    @Test
    fun `los motivos no se anuncian antes de calificar`() {
        val p = pinta(nueva, ticket = null)
        assertThat(p.textos()).doesNotContain("Atención")
        assertThat(p.queSeTocan()).hasSize(5)
    }
}
