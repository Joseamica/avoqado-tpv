package com.jaac.avoqado_tpv.features.refund.presentation

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsNode
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.presentation.navigation.NavRoute
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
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
    fun `dice cuanto es de propina, y sin propina o sin reparto no habla de ella`() {
        assertThat(abrir(ImportePedido(BigDecimal("60.00"), tipRefundCents = 1_000)).textos())
            .contains("Es el importe que se eligió en la caja, con $10.00 de propina.")
        assertThat(abrir(ImportePedido(BigDecimal("60.00"), tipRefundCents = null)).textos()).contains("Es el importe que se eligió en la caja.")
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

    // ---- De «Pagos» a la confirmación, cableado como en `AppNavigation`.

    private lateinit var nav: NavHostController
    private lateinit var pagos: NavBackStackEntry

    private fun abrirPagos(solicitud: String, importe: Long?, propina: Int?) {
        nav.navigate(NavRoute.Payments.createRoute("p1", solicitud, importe, propina)) { launchSingleTop = true }
        esperar()
    }

    private fun alReembolsar(id: String = "p1", reembolsado: String? = null): ImportePedido? {
        val pago = Payment(
            id = id, orderId = "o1", orderNumber = "120", venueId = "v1", amount = BigDecimal("100.00"), tipAmount = BigDecimal("20.00"),
            totalAmount = BigDecimal("120.00"), method = PaymentMethod.CARD, processedBy = null, createdAt = Instant.EPOCH,
            status = PaymentStatus.COMPLETED, tableName = null, refundedAmount = reembolsado?.let(::BigDecimal),
        )
        ImportePedido.pasarALaConfirmacion(pagos, pago, pagos.savedStateHandle)
        return ImportePedido.de(pagos.savedStateHandle)
    }

    @Test
    fun `P1 el importe vale para ese pago y hasta que se le reembolse algo, y otra solicitud trae el suyo`() {
        nodos {
            nav = rememberNavController()
            NavHost(nav, startDestination = "inicio") {
                composable("inicio") { Text("Inicio") }
                composable(NavRoute.Payments.route, NavRoute.Payments.argumentos) { pagos = it; Text("Pagos") }
            }
        }
        abrirPagos("s1", importe = 5_000, propina = 0)
        val cincuenta = ImportePedido(BigDecimal("50.00"), 0)

        assertThat(alReembolsar()).isEqualTo(cincuenta)
        assertThat(alReembolsar(id = "otro")).isNull()
        // No leyó la tarjeta o salió con «Atrás»: el importe sigue siendo el de la caja.
        assertThat(alReembolsar()).isEqualTo(cincuenta)
        assertThat(alReembolsar(reembolsado = "50.00")).isNull()

        abrirPagos("s2", importe = 1_250, propina = null)
        assertThat(alReembolsar(reembolsado = "50.0")).isEqualTo(ImportePedido(BigDecimal("12.50"), null))

        abrirPagos("s3", importe = null, propina = null)
        assertThat(alReembolsar(reembolsado = "50.00")).isNull()
    }
}
