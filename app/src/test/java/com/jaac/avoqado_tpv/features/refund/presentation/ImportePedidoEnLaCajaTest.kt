package com.jaac.avoqado_tpv.features.refund.presentation

import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.apagado
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import java.math.BigDecimal
import java.time.Instant
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:15ec4b14:D7. La cajera escribía $50 en la caja y la terminal abría con los $120 del cobro. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class ImportePedidoEnLaCajaTest {

    private val confirmados = mutableListOf<Pair<BigDecimal, Int?>>()

    @After
    fun cerrar() = cerrarPantallas()

    /** Un cobro de $100 + $20 de propina. */
    private fun abrir(pedido: ImportePedido?, reembolsado: String = "0.00", propina: String = "20.00") = nodos {
        RefundConfirmationScreen(
            paymentId = "p1", orderNumber = "120", originalAmount = BigDecimal("120.00"), originalTipAmount = BigDecimal(propina),
            paymentMethod = "Tarjeta", createdAt = Instant.parse("2026-12-30T16:00:00Z"), merchantAccountId = "m1", blumonSerialNumber = "",
            refundedAmount = BigDecimal(reembolsado), pedidoDeLaCaja = pedido, onNavigateBack = {},
            onConfirmRefund = { importe, _, propinaCents -> confirmados += importe to propinaCents },
        )
    }

    private fun boton(texto: String): SemanticsNode = laPantallaAhora().queSeTocan().single { it.dice(texto) }

    @Test
    fun `P1 abre con el importe de la caja, sin nada que lo cambie, y eso es lo que se reembolsa`() {
        val textos = abrir(ImportePedido(BigDecimal("50.00"), tipRefundCents = 0)).textos()

        assertThat(textos).contains("Es el importe que se eligió en la caja. La propina no se reembolsa.")
        assertThat(textos).containsNoneOf("Reembolso parcial", "Incluir propina en el reembolso")
        boton("Reembolsar $50.00").tocar()
        assertThat(confirmados).containsExactly(BigDecimal("50.00") to 0)
    }

    @Test
    fun `P1 cada reparto de la propina dice su frase, porque la caja pide compararla, y sin propina no habla de ella`() {
        assertThat(abrir(ImportePedido(BigDecimal("60.00"), tipRefundCents = 1_000)).textos())
            .contains("Es el importe que se eligió en la caja, con $10.00 de propina.")
        assertThat(abrir(ImportePedido(BigDecimal("60.00"), tipRefundCents = null)).textos())
            .contains("Es el importe que se eligió en la caja. Incluye la propina.")
        assertThat(abrir(ImportePedido(BigDecimal("60.00"), tipRefundCents = 0), propina = "0.00").textos())
            .contains("Es el importe que se eligió en la caja.")
    }

    @Test
    fun `P1 si ya no cabe, no reembolsa otra cosa y dice que hacer`() {
        val textos = abrir(ImportePedido(BigDecimal("50.00"), tipRefundCents = null), reembolsado = "90.00").textos()

        assertThat(textos).contains("A este cobro le quedan $30.00 por reembolsar.")
        assertThat(boton("Reembolsar $50.00").apagado()).isTrue()
        boton("Elegir otro importe").tocar()
        esperar()
        boton("Reembolsar $30.00").tocar()
        assertThat(confirmados).containsExactly(BigDecimal("30.00") to null)
    }

    @Test
    fun `P1 lo que se eligio en la caja se puede soltar, y entonces se elige aqui como siempre`() {
        abrir(ImportePedido(BigDecimal("50.00"), tipRefundCents = 0))
        boton("Elegir otro importe").tocar()
        esperar()

        val textos = laPantallaAhora().textos()
        assertThat(textos).containsAtLeast("Reembolso parcial", "Incluir propina en el reembolso")
        assertThat(textos).containsNoneOf("Elegir otro importe", "Es el importe que se eligió en la caja. La propina no se reembolsa.")
        boton("Reembolsar $120.00").tocar()
        assertThat(confirmados).containsExactly(BigDecimal("120.00") to null)
    }

    /** Codex r2 #2: «Atrás» regresaba a una confirmación de antes del reembolso, con una propina que ya se había devuelto. */
    @Test
    fun `P1 si el cobro ya se reembolso desde otra pantalla, al volver a esta ya no reembolsa y dice que hacer`() {
        var taparla by mutableStateOf(false)
        nodos {
            val guardado = rememberSaveableStateHolder()
            if (!taparla) guardado.SaveableStateProvider("confirmacion") {
                RefundConfirmationScreen(
                    paymentId = "p-otra-vez", orderNumber = "120", originalAmount = BigDecimal("120.00"), originalTipAmount = BigDecimal("20.00"),
                    paymentMethod = "Tarjeta", createdAt = Instant.parse("2026-12-30T16:00:00Z"), merchantAccountId = "m1", blumonSerialNumber = "",
                    pedidoDeLaCaja = ImportePedido(BigDecimal("60.00"), 2_000), onNavigateBack = {}, onConfirmRefund = { _, _, _ -> },
                )
            }
        }
        fun taparYVolver() { taparla = true; esperar(); taparla = false; esperar() }

        RefundRecorder.avisarRegistrado("otro cobro")
        taparYVolver()
        assertThat(boton("Reembolsar $60.00").apagado()).isFalse()

        RefundRecorder.avisarRegistrado("p-otra-vez")
        taparYVolver()
        assertThat(boton("Reembolsar $60.00").apagado()).isTrue()
        assertThat(laPantallaAhora().textos()).contains("Este cobro ya se reembolsó desde otra pantalla. Regresa y ábrelo otra vez en «Pagos».")
    }

    @Test
    fun `P1 sin la propina, apagar Reembolso parcial deja la venta y no el total`() {
        abrir(pedido = null)
        interruptor("Incluir propina en el reembolso").tocar()
        esperar()
        interruptor("Reembolso parcial").tocar()
        esperar()

        boton("Reembolsar $100.00").tocar()
        assertThat(confirmados).containsExactly(BigDecimal("100.00") to 0)

        interruptor("Incluir propina en el reembolso").tocar()
        esperar()
        boton("Reembolsar $120.00")
    }

    /** El control que comparte renglón con ese texto: el que se prende o se apaga a su misma altura. */
    private fun interruptor(texto: String): SemanticsNode {
        // Sin recortar (`boundsInRoot` recorta): la propina queda más abajo de lo que cabe en la pantalla.
        fun SemanticsNode.alto() = positionInRoot.y..(positionInRoot.y + size.height)
        val renglon = laPantallaAhora().single { it.dice(texto) }.alto()
        return laPantallaAhora().single { nodo ->
            nodo.config.any { it.key.name == "ToggleableState" } && nodo.alto().let { it.start < renglon.endInclusive && it.endInclusive > renglon.start }
        }
    }

    /** Cuándo vale el importe se prueba en `HojaDelPagoTrasDevolverTest`; aquí, que llega igual de la ruta a la confirmación. */
    @Test
    fun `el importe llega entero de la ruta a la confirmacion, y sin importe se borra el anterior`() {
        val confirmacion = SavedStateHandle()
        val ruta = Bundle().apply { putString("importe", "1250"); putString("propina", "0") }

        ImportePedido.pasar(ImportePedido.deLaRuta(ruta), confirmacion)
        assertThat(ImportePedido.de(confirmacion)).isEqualTo(ImportePedido(BigDecimal("12.50"), 0))

        ImportePedido.pasar(ImportePedido.deLaRuta(Bundle()), confirmacion)
        assertThat(ImportePedido.de(confirmacion)).isNull()
    }
}
