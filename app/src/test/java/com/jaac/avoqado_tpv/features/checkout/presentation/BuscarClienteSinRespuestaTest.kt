package com.jaac.avoqado_tpv.features.checkout.presentation

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.checkout.presentation.components.cart.CustomerSelectorSheet
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerSearchState
import com.jaac.avoqado_tpv.features.payment.presentation.EmailReceiptDialog
import com.jaac.avoqado_tpv.features.payment.presentation.components.NO_SE_PUDO_BUSCAR_CLIENTE
import com.jaac.avoqado_tpv.features.payment.presentation.components.WhatsAppReceiptDialog
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.laVentanaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:2d85d6fc:D13: si la búsqueda falla, la pantalla dice que no se pudo buscar; «Sin resultados» es sólo cuando el servidor contestó. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class BuscarClienteSinRespuestaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private fun hoja(escrito: String, fallo: String?): Pair<CheckoutViewModel, List<androidx.compose.ui.semantics.SemanticsNode>> {
        val vm = mockk<CheckoutViewModel>(relaxed = true) {
            every { customerSearchQuery } returns MutableStateFlow(escrito)
            every { customerResults } returns MutableStateFlow(emptyList<Customer>())
            every { isSearchingCustomers } returns MutableStateFlow(false)
            every { falloBusquedaDeClientes } returns MutableStateFlow(fallo)
        }
        return vm to nodos { CustomerSelectorSheet(vm, onPick = {}, onClear = {}, onDismiss = {}, hasSelectedCustomer = false) }
    }

    @Test fun `Cobrar - una busqueda que fallo no dice Sin resultados y se puede reintentar`() {
        val (vm, vista) = hoja("Lupita", fallo = NO_SE_PUDO_BUSCAR_CLIENTE)
        assertThat(vista.textos()).contains(NO_SE_PUDO_BUSCAR_CLIENTE)
        assertThat(vista.textos()).doesNotContain("Sin resultados para “Lupita”")
        vista.queSeTocan().single { it.dice("Reintentar") }.tocar()
        verify(exactly = 1) { vm.reintentarBusquedaDeClientes() }
    }

    @Test fun `Cobrar - los recientes que fallaron no dicen que no hay`() {
        val vista = hoja("", fallo = NO_SE_PUDO_BUSCAR_CLIENTE).second.textos()
        assertThat(vista).contains(NO_SE_PUDO_BUSCAR_CLIENTE)
        assertThat(vista).doesNotContain("Sin clientes recientes. Empieza a escribir para buscar.")
    }

    @Test fun `Cobrar - si el servidor contesto que no hay nadie, se dice igual que antes`() {
        val vista = hoja("Lupita", fallo = null).second.textos()
        assertThat(vista).contains("Sin resultados para “Lupita”")
        assertThat(vista).doesNotContain(NO_SE_PUDO_BUSCAR_CLIENTE)
    }

    @Test fun `Cobrar - mientras busca, la lista anterior lleva su barra de espera`() {
        val vm = mockk<CheckoutViewModel>(relaxed = true) {
            every { customerSearchQuery } returns MutableStateFlow("Lupita")
            every { customerResults } returns MutableStateFlow(listOf(Customer("c-1", "Nadia", null, null, null, 0, 0, java.math.BigDecimal.ZERO, null)))
            every { isSearchingCustomers } returns MutableStateFlow(true)
            every { falloBusquedaDeClientes } returns MutableStateFlow(null)
        }
        val vista = nodos { CustomerSelectorSheet(vm, onPick = {}, onClear = {}, onDismiss = {}, hasSelectedCustomer = false) }
        assertThat(vista.any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null }).isTrue()
    }

    private fun enElTicket(ventana: @Composable (buscar: (String) -> Unit) -> Unit) {
        val buscadas = mutableListOf<String>()
        nodos(enVentana = true) { ventana { buscadas += it } }
        laVentanaAhora().first { it.config.getOrNull(SemanticsProperties.EditableText) != null }
            .config[SemanticsActions.SetText].action!!(AnnotatedString("Lupita"))
        assertThat(laVentanaAhora().textos()).contains(NO_SE_PUDO_BUSCAR_CLIENTE)
        buscadas.clear()
        laVentanaAhora().queSeTocan().single { it.dice("Reintentar") }.tocar()
        assertThat(buscadas).isEqualTo(listOf("Lupita"))
    }

    @Test fun `ticket por correo - la busqueda que fallo se dice`() = enElTicket { buscar ->
        EmailReceiptDialog(onDismiss = {}, onSend = { _, _ -> }, customerSearchState = CustomerSearchState.Error(NO_SE_PUDO_BUSCAR_CLIENTE), onSearchCustomer = buscar)
    }

    @Test fun `ticket por WhatsApp - la busqueda que fallo se dice`() = enElTicket { buscar ->
        WhatsAppReceiptDialog(onDismiss = {}, onSend = { _, _ -> }, customerSearchState = CustomerSearchState.Error(NO_SE_PUDO_BUSCAR_CLIENTE), onSearchCustomer = buscar)
    }
}
