package com.jaac.avoqado_tpv.features.payments.presentation

import android.app.Application
import androidx.compose.material3.Text
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.presentation.navigation.salirDeLaDevolucion
import com.jaac.avoqado_tpv.features.payments.domain.models.PaginatedPayments
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.presentation.TAMANO_DE_LA_TERMINAL
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * hz:736a17d8:D3. «Ver en Pagos» (Nexgo) y la devolución que la caja le pide a la terminal (PAX y Nexgo) abren solos la hoja del pago. Al volver de
 * devolverlo se abría OTRA vez con lo de antes —«Completado» y «Reembolsar»— aunque el dinero ya se había devuelto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class HojaDelPagoTrasDevolverTest {

    private val ahora = Instant.parse("2026-12-26T16:00:00Z")
    private val pago = Payment(
        id = "p1", orderId = "o1", orderNumber = "120", venueId = "v1", amount = BigDecimal("10.00"), tipAmount = BigDecimal.ZERO,
        totalAmount = BigDecimal("10.00"), method = PaymentMethod.CARD, processedBy = null, createdAt = ahora, status = PaymentStatus.COMPLETED,
        tableName = null, merchantAccountId = "m1", blumonOperationNumber = 7,
        processor = if (BuildConfig.ENABLE_PAX_SDK) "blumon" else "angelpay",
    )
    private var enElServidor = pago
    private lateinit var pagos: PaymentsViewModel
    private lateinit var nav: NavHostController
    private lateinit var devolucion: NavBackStackEntry

    @After
    fun cerrar() = cerrarPantallas()

    /** La ruta de Pagos y la de la devolución, cableadas como en `AppNavigation`. */
    private fun abrirDesdeVerEnPagos() {
        val repositorio = mockk<PaymentRepository>()
        coEvery { repositorio.getPaymentHistory(any(), any(), any(), any(), any(), any()) } answers {
            Result.Success(PaginatedPayments(listOf(enElServidor), 1, 1, 20))
        }
        val datos = mockk<SecureStorage>(relaxed = true) { every { getVenueId() } returns "v1"; every { getSerialNumber() } returns "" }
        val permisos = mockk<PermissionsRepository> { coEvery { hasPermission(any()) } returns true }
        pagos = PaymentsViewModel(repositorio, datos, permisos, mockk(relaxed = true), Clock.fixed(ahora, ZoneOffset.UTC))
        nodos {
            nav = rememberNavController()
            NavHost(nav, startDestination = "pagos") {
                composable("pagos") { entrada ->
                    PaymentsScreen(
                        viewModel = pagos,
                        refreshAfterRefund = entrada.savedStateHandle.get<Boolean>("refreshAfterRefund") == true,
                        onRefundRefreshConsumed = { entrada.savedStateHandle.remove<Boolean>("refreshAfterRefund") },
                        autoOpenPaymentId = "p1",
                        onNavigateToRefund = { nav.navigate("devolucion") },
                    )
                }
                composable("devolucion") { devolucion = it; Text("Confirmar reembolso") }
            }
        }
        esperar()
    }

    private fun laHoja(): Payment? = pagos.selectedPaymentForDetail.value.takeIf { pagos.showPaymentDetailSheet.value }

    @Test
    fun `tras devolver, la hoja no se vuelve a abrir con el pago de antes`() {
        abrirDesdeVerEnPagos()
        assertThat(laHoja()).isEqualTo(pago)

        pagos.initiateRefund(pago)
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo("devolucion")
        enElServidor = pago.copy(refundedAmount = BigDecimal("10.00"), isFullyRefunded = true)
        nav.salirDeLaDevolucion(devolucion, refrescarPagos = true)
        esperar()

        assertThat(nav.currentDestination?.route).isEqualTo("pagos")
        assertThat((pagos.state.value as PaymentsState.Success).payments.single().isFullyRefunded).isTrue()
        assertThat(laHoja()).isNull()
    }
}
