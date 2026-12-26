package com.jaac.avoqado_tpv.features.payment.presentation

import android.app.Application
import androidx.compose.material3.Text
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.conLetraGrande
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.textosPintados
import java.io.File
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:828283a6:D13: «Imprimir · Email · WhatsApp» caben justos en 360 dp; con la letra de la terminal al 1.3, «WhatsApp» se partía en dos. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class BotonesDelTicketConLetraGrandeTest {

    @After
    fun cerrar() = cerrarPantallas()

    @Test
    fun `su letra no crece con la de la terminal`() {
        conLetraGrande()
        nodos { Text("WhatsApp", style = letraDeLosBotonesDelTicket()) }
        val pintado = textosPintados().single().second.layoutInput
        assertThat(pintado.density.fontScale).isEqualTo(1.3f)
        assertThat(with(pintado.density) { pintado.style.fontSize.toDp().value }).isWithin(0.01f).of(12f) // con letra normal también mide 12 dp
    }

    @Test
    fun `la usan los cuatro textos de la barra, en la PAX y en la Nexgo`() {
        val base = "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation"
        listOf("$base/PaymentScreen.kt" to "if (showReceiptOptions) {", "$base/angelpay/AngelPaySuccessContent.kt" to "── Receipt actions").forEach { (archivo, inicio) ->
            val barra = File(archivo).readText().substringAfter(inicio).substringBefore("if (showEmailDialog)")
            assertWithMessage(archivo).that(Regex("style = letraDeLosBotonesDelTicket\\(\\)").findAll(barra).count()).isEqualTo(4)
            assertWithMessage(archivo).that(barra).doesNotContain("style = MaterialTheme.typography.labelMedium")
        }
    }
}
