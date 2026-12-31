package com.jaac.avoqado_tpv.features.payment.presentation

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.ordering.data.dto.CustomerDto
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toCustomer
import com.jaac.avoqado_tpv.features.ordering.domain.AVISO_NOMBRE_REPETIDO
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptRequest
import com.jaac.avoqado_tpv.features.payment.data.dto.SendWhatsAppReceiptRequest
import com.jaac.avoqado_tpv.features.payment.presentation.components.WhatsAppReceiptDialog
import com.jaac.avoqado_tpv.features.payment.presentation.components.ladaYDigitos
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.apagado
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.laListaDesplegada
import com.jaac.avoqado_tpv.features.tables.presentation.laVentanaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import java.io.File
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:e255fb63:D1: el ticket a alguien cuyo teléfono o correo no se ve, y a la persona elegida, nunca a la de antes. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class ContactoOcultoEnElTicketTest {

    @After
    fun cerrar() = cerrarPantallas()

    private fun cliente(id: String, nombre: String, extra: String) = Gson().fromJson(
        """{"id":"$id","firstName":"$nombre","lastName":null,"loyaltyPoints":0,"totalVisits":0,"totalSpent":0,"customerGroup":null,$extra}""",
        CustomerDto::class.java,
    ).toCustomer()

    private val ana = cliente("c-ana", "Ana", """"email":"ana@ejemplo.mx","phone":"5500001111"""")
    private val beto = cliente("c-beto", "Beto", """"email":null,"phone":null""")
    private val vern = cliente("c-vern", "Vern", """"email":null,"phone":null,"contactoOculto":{"telefono":true,"correo":true},"nombreRepetido":true""")

    private val enviados = mutableListOf<Pair<String?, String?>>()
    private val alEnviar = { dato: String?, c: Customer? -> enviados += dato to c?.id; Unit }

    private fun correo() = nodos(enVentana = true) { EmailReceiptDialog(onDismiss = {}, onSend = alEnviar, recentCustomers = listOf(ana, beto, vern)) }
    private fun whatsApp() = nodos(enVentana = true) { WhatsAppReceiptDialog(onDismiss = {}, onSend = alEnviar, recentCustomers = listOf(ana, beto, vern)) }

    private fun elegir(nombre: String) { laVentanaAhora().queSeTocan().first { it.dice(nombre) }.tocar() }
    private fun boton(texto: String) = laVentanaAhora().queSeTocan().first { it.dice(texto) }
    private fun escrito(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.EditableText)?.text
    private fun campo() = laVentanaAhora().last { escrito(it) != null }
    private fun escribir(texto: String) { campo().config[SemanticsActions.SetText].action!!(AnnotatedString(texto)) }

    @Test fun `un servidor anterior no manda nada y se ve como hoy`() {
        assertThat(ana.contactoOculto).isNull()
        assertThat(ana.nombreRepetido).isFalse()
        assertThat(ana.telefonoVisible).isEqualTo("5500001111")
        assertThat(beto.telefonoVisible).isNull()
        assertThat(vern.telefonoVisible).isEqualTo("Teléfono oculto")
        assertThat(vern.correoVisible).isEqualTo("Correo oculto")
    }

    @Test fun `correo - la fila dice que esta oculto y que el nombre se repite`() {
        val vista = correo().textos()
        assertThat(vista).contains("Correo oculto")
        assertThat(vista).contains(AVISO_NOMBRE_REPETIDO)
    }

    @Test fun `correo - sin verlo se manda a la ficha elegida, y si escriben otro, a ese`() {
        correo()
        assertThat(boton("Enviar").apagado()).isTrue()
        elegir("Vern")
        assertThat(laVentanaAhora().textos()).contains("Se manda al correo de Vern. Si escribes otro, se manda a ese.")
        boton("Enviar").tocar()
        escribir("otro@ejemplo.mx")
        boton("Enviar").tocar()
        assertThat(enviados).isEqualTo(listOf(null to "c-vern", "otro@ejemplo.mx" to "c-vern"))
    }

    @Test fun `correo - elegir a otra persona no deja el correo de la anterior`() {
        correo()
        elegir("Ana")
        assertThat(escrito(campo())).isEqualTo("ana@ejemplo.mx")
        elegir("Beto")
        assertThat(escrito(campo())).isEmpty()
        assertThat(laVentanaAhora().textos()).contains("Beto no tiene correo guardado. Escríbelo aquí.")
        assertThat(boton("Enviar").apagado()).isTrue()
    }

    @Test fun `WhatsApp - sin verlo se manda a la ficha elegida, y a otra persona nunca al numero de la anterior`() {
        whatsApp()
        elegir("Ana")
        assertThat(escrito(campo())).isEqualTo("5500001111")
        elegir("Beto")
        assertThat(escrito(campo())).isEmpty()
        assertThat(boton("Enviar ticket").apagado()).isTrue()
        elegir("Vern")
        assertThat(laVentanaAhora().textos()).contains("Se manda al teléfono de Vern. Si escribes otro, se manda a ese.")
        boton("Enviar ticket").tocar()
        escribir("5500002222")
        boton("Enviar ticket").tocar()
        assertThat(enviados).isEqualTo(listOf(null to "c-vern", "525500002222" to "c-vern"))
    }

    @Test fun `D3 un telefono de CDMX que empieza en 56 no es de Chile`() {
        mapOf(
            "5600001111" to ("+52" to "5600001111"),
            "55 0000 1111" to ("+52" to "5500001111"),
            "+52 56 0000 1111" to ("+52" to "5600001111"),
            "5215600001111" to ("+52" to "5600001111"),
            "+56 9 0000 1111" to ("+56" to "900001111"),
            "+1 305 000 1111" to ("+1" to "3050001111"),
            "0445500001111" to ("+52" to "5500001111"),
            "+34 600 00 01 11" to ("+52" to "34600000111"), // de otro país: entero, y «Enviar» apagado
            null to ("+52" to ""),
        ).forEach { (guardado, esperado) ->
            val (pais, digitos) = ladaYDigitos(guardado)
            assertWithMessage("$guardado").that(pais.code to digitos).isEqualTo(esperado)
        }
    }

    @Test fun `D4 la Nexgo no ofrece un buscador que no encuentra a nadie`() {
        val ventana = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/angelpay/AngelPaySuccessContent.kt")
            .readText().substringAfter("WhatsAppReceiptDialog(").substringBefore("// 📸")
        assertThat(ventana).contains("showCustomerSearch = false")
        assertThat(nodos(enVentana = true) { WhatsAppReceiptDialog(onDismiss = {}, onSend = alEnviar, showCustomerSearch = false) }.textos())
            .doesNotContain("Buscar cliente")
    }

    private fun correoDe(c: Customer?) = nodos(enVentana = true) {
        EmailReceiptDialog(onDismiss = {}, onSend = alEnviar, showCustomerSearch = false, clienteDeLaVenta = c)
    }
    private fun whatsAppDe(c: Customer?) = nodos(enVentana = true) {
        WhatsAppReceiptDialog(onDismiss = {}, onSend = alEnviar, showCustomerSearch = false, clienteDeLaVenta = c)
    }

    @Test fun `D8 la Nexgo trae puesto el correo de quien compro y dice de quien es`() {
        assertThat(correoDe(ana).textos()).contains("Cliente de la venta: Ana")
        assertThat(escrito(campo())).isEqualTo("ana@ejemplo.mx")
        boton("Enviar").tocar()
        assertThat(enviados).isEqualTo(listOf("ana@ejemplo.mx" to "c-ana"))
    }

    @Test fun `D8 la Nexgo trae puesto el telefono de quien compro`() {
        assertThat(whatsAppDe(ana).textos()).contains("Cliente de la venta: Ana")
        assertThat(escrito(campo())).isEqualTo("5500001111")
        boton("Enviar ticket").tocar()
        assertThat(enviados).isEqualTo(listOf("525500001111" to "c-ana"))
    }

    @Test fun `D8 sin verlo se manda a su ficha sin escribir nada`() {
        assertThat(correoDe(vern).textos()).contains("Se manda al correo de Vern. Si escribes otro, se manda a ese.")
        boton("Enviar").tocar()
        cerrarPantallas()
        assertThat(whatsAppDe(vern).textos()).contains("Se manda al teléfono de Vern. Si escribes otro, se manda a ese.")
        boton("Enviar ticket").tocar()
        assertThat(enviados).isEqualTo(listOf(null to "c-vern", null to "c-vern"))
    }

    @Test fun `D8 una venta sin cliente se escribe a mano como antes`() {
        assertThat(correoDe(null).textos()).contains("Escribe el correo")
        assertThat(boton("Enviar").apagado()).isTrue()
        escribir("otro@ejemplo.mx")
        boton("Enviar").tocar()
        assertThat(enviados).isEqualTo(listOf("otro@ejemplo.mx" to null))
    }

    @Test fun `D8 si el cliente llega tarde no pisa lo que ya escribieron`() {
        val llega = androidx.compose.runtime.mutableStateOf<Customer?>(null)
        nodos(enVentana = true) { EmailReceiptDialog(onDismiss = {}, onSend = alEnviar, showCustomerSearch = false, clienteDeLaVenta = llega.value) }
        escribir("otro@ejemplo.mx")
        llega.value = ana
        assertThat(laVentanaAhora().textos()).doesNotContain("Cliente de la venta: Ana")
        assertThat(escrito(campo())).isEqualTo("otro@ejemplo.mx")
        boton("Enviar").tocar()
        assertThat(enviados).isEqualTo(listOf("otro@ejemplo.mx" to null))
    }

    @Test fun `D8 si el cliente llega tarde no cambia el pais que ya eligieron`() {
        val llega = androidx.compose.runtime.mutableStateOf<Customer?>(null)
        nodos(enVentana = true) { WhatsAppReceiptDialog(onDismiss = {}, onSend = alEnviar, showCustomerSearch = false, clienteDeLaVenta = llega.value) }
        boton("+52").tocar()
        laListaDesplegada().queSeTocan().first { it.dice("\uD83C\uDDFA\uD83C\uDDF8  EE.UU. (+1)") }.tocar()
        llega.value = beto // sin teléfono: ponía México otra vez
        escribir("3050001111")
        boton("Enviar ticket").tocar()
        assertThat(enviados).isEqualTo(listOf("13050001111" to null))
    }

    @Test fun `al SERVIDOR le llega uno de los dos, nunca un vacio`() {
        assertThat(Gson().toJson(SendReceiptRequest("a@b.mx"))).isEqualTo("""{"recipientEmail":"a@b.mx"}""")
        assertThat(Gson().toJson(SendReceiptRequest(recipientCustomerId = "c"))).isEqualTo("""{"recipientCustomerId":"c"}""")
        assertThat(Gson().toJson(SendWhatsAppReceiptRequest(recipientCustomerId = "c"))).isEqualTo("""{"recipientCustomerId":"c"}""")
    }
}
