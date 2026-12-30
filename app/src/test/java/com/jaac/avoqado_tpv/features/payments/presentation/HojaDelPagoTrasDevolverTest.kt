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
import com.jaac.avoqado_tpv.core.presentation.navigation.NavRoute
import com.jaac.avoqado_tpv.core.presentation.navigation.SafeNavigationHelper
import com.jaac.avoqado_tpv.core.presentation.navigation.salirDeLaDevolucion
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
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
import kotlinx.coroutines.CompletableDeferred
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
    private val devuelto = pago.copy(refundedAmount = BigDecimal("10.00"), isFullyRefunded = true)
    private var enElServidor = pago
    private var contesta: suspend () -> Result<PaginatedPayments> = { Result.Success(PaginatedPayments(listOf(enElServidor), 1, 1, 20)) }
    /** Lo que contesta el SERVIDOR al buscar un pago por su id. */
    private var porId: suspend (String) -> Result<PaginatedPayments> = { Result.Success(PaginatedPayments(emptyList(), 0, 1, 1)) }
    private val aLaCaja = mutableListOf<Pair<String, String?>>()
    private lateinit var pagos: PaymentsViewModel
    private lateinit var nav: NavHostController
    private lateinit var devolucion: NavBackStackEntry

    @After
    fun cerrar() = cerrarPantallas()

    /** La ruta de «Pagos» y la de la devolución, cableadas como en `AppNavigation`; se abre como «Ver en Pagos». */
    private fun abrirDesdeVerEnPagos() {
        val repositorio = mockk<PaymentRepository>()
        coEvery { repositorio.getPaymentHistory(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<String?>(6)?.let { porId(it) } ?: contesta()
        }
        val datos = mockk<SecureStorage>(relaxed = true) { every { getVenueId() } returns "v1"; every { getSerialNumber() } returns "" }
        val permisos = mockk<PermissionsRepository> { coEvery { hasPermission(any()) } returns true }
        pagos = PaymentsViewModel(repositorio, datos, permisos, mockk(relaxed = true), Clock.fixed(ahora, ZoneOffset.UTC))
        nodos {
            nav = rememberNavController()
            NavHost(nav, startDestination = "inicio") {
                composable("inicio") { Text("Inicio") }
                composable(NavRoute.Payments.route, NavRoute.Payments.argumentos) { entrada ->
                    PaymentsScreen(
                        viewModel = pagos,
                        refreshAfterRefund = entrada.savedStateHandle.get<Boolean>("refreshAfterRefund") == true,
                        onRefundRefreshConsumed = { entrada.savedStateHandle.remove<Boolean>("refreshAfterRefund") },
                        autoOpenPaymentId = entrada.arguments?.getString("autoOpenPaymentId"),
                        autoOpenSolicitud = entrada.arguments?.getString("solicitud"),
                        onRespuestaALaCaja = { solicitud, motivo -> aLaCaja += solicitud to motivo },
                        onNavigateToRefund = { nav.navigate("devolucion") },
                    )
                }
                composable("devolucion") { devolucion = it; Text("Confirmar reembolso") }
            }
        }
        nav.navigate(NavRoute.Payments.createRoute(autoOpenPaymentId = "p1"))
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
    }

    private fun entrarADevolver() {
        pagos.initiateRefund(pago)
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo("devolucion")
    }

    /** El SERVIDOR confirma, y la pantalla de la devolución sale si sigue arriba. */
    private fun seRegistraLaDevolucion() {
        enElServidor = devuelto
        RefundRecorder.avisarRegistrado()
        SafeNavigationHelper.resetForTesting()
        nav.salirDeLaDevolucion(devolucion, refrescarPagos = true)
        esperar()
    }

    private fun laHoja(): Payment? = pagos.selectedPaymentForDetail.value.takeIf { pagos.showPaymentDetailSheet.value }

    private fun laLista(): Payment = (pagos.state.value as PaymentsState.Success).payments.single()

    @Test
    fun `tras devolver, la hoja no se vuelve a abrir con el pago de antes`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        seRegistraLaDevolucion()

        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.Payments.route)
        assertThat(laLista().isFullyRefunded).isTrue()
        assertThat(laHoja()).isNull()
    }

    @Test
    fun `si la caja vuelve a pedir el mismo pago, la hoja se abre otra vez`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        nav.popBackStack()
        esperar()
        assertThat(laHoja()).isNull()

        nav.navigate(NavRoute.Payments.createRoute(autoOpenPaymentId = "p1", solicitud = "caja 2/&")) { launchSingleTop = true }
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
        assertThat(aLaCaja).containsExactly("caja 2/&" to null)
    }

    // ---- hz:15ec4b14:D7: «Abierta en la terminal» se contestaba antes de saber si el pago estaba enfrente.

    private fun laCajaPide(id: String) {
        nav.navigate(NavRoute.Payments.createRoute(autoOpenPaymentId = id, solicitud = "s-$id", importe = 500)) { launchSingleTop = true }
        esperar()
    }

    @Test
    fun `P1 un pago que no esta entre los ultimos se busca, y hasta tenerlo enfrente se le contesta a la caja`() {
        abrirDesdeVerEnPagos()
        val deAyer = pago.copy(id = "ayer")
        val busqueda = CompletableDeferred<Result<PaginatedPayments>>()
        porId = { id -> assertThat(id).isEqualTo("ayer"); busqueda.await() }

        laCajaPide("ayer")
        assertThat(aLaCaja).isEmpty()

        busqueda.complete(Result.Success(PaginatedPayments(listOf(deAyer), 1, 1, 1)))
        esperar()
        assertThat(laHoja()).isEqualTo(deAyer)
        assertThat(aLaCaja).containsExactly("s-ayer" to null)
    }

    @Test
    fun `P1 si no lo encuentra, no hay red o aqui no se puede, la caja lee por que y no Abierta`() {
        abrirDesdeVerEnPagos()
        laCajaPide("ajeno")
        // Un SERVIDOR anterior ignora el filtro y contesta el último pago: tampoco es ése.
        porId = { Result.Success(PaginatedPayments(listOf(pago), 1, 1, 1)) }
        laCajaPide("viejo")
        porId = { Result.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red"))) }
        laCajaPide("sin-red")
        porId = { id -> Result.Success(PaginatedPayments(listOf(pago.copy(id = id, isFullyRefunded = true)), 1, 1, 1)) }
        laCajaPide("ya-reembolsado")

        assertThat(aLaCaja.map { it.first }).containsExactly("s-ajeno", "s-viejo", "s-sin-red", "s-ya-reembolsado").inOrder()
        assertThat(aLaCaja[0].second).startsWith("La terminal no encontró ese pago.")
        assertThat(aLaCaja[1].second).isEqualTo(aLaCaja[0].second)
        assertThat(aLaCaja[2].second).startsWith("La terminal no pudo cargar ese pago.")
        assertThat(aLaCaja[3].second).isEqualTo("Este pago ya fue reembolsado")
    }

    /** Visto en la PAX (30-dic): con «Pagos» abierto de antes, la caja abría la copia vieja del cobro. */
    @Test
    fun `P1 lo que pide la caja se abre con lo de ahora aunque la lista traiga el pago de hace rato`() {
        abrirDesdeVerEnPagos()
        val conUnaParteDevuelta = pago.copy(refundedAmount = BigDecimal("4.00"))
        porId = { Result.Success(PaginatedPayments(listOf(conUnaParteDevuelta), 1, 1, 1)) }
        laCajaPide("p1")
        assertThat(laHoja()).isEqualTo(conUnaParteDevuelta)

        // Con un SERVIDOR anterior, que ignora el filtro, vale la de la lista: como antes.
        porId = { Result.Success(PaginatedPayments(listOf(pago.copy(id = "otro")), 1, 1, 1)) }
        nav.navigate(NavRoute.Payments.createRoute(autoOpenPaymentId = "p1", solicitud = "otra vez")) { launchSingleTop = true }
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
        assertThat(aLaCaja).containsExactly("s-p1" to null, "otra vez" to null)
    }

    @Test
    fun `si la lista no cargo, la caja lo lee en ese momento y no espera callada`() {
        abrirDesdeVerEnPagos()
        val sinRed = Result.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red")))
        contesta = { sinRed }
        porId = { sinRed }
        pagos.loadPayments()
        esperar()
        assertThat(pagos.state.value).isInstanceOf(PaymentsState.Error::class.java)
        laCajaPide("otro")
        assertThat(aLaCaja.single().second).startsWith("La terminal no pudo cargar ese pago.")
    }

    @Test
    fun `si salio con Atras mientras se registraba, la lista tambien se recarga`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        nav.popBackStack()
        esperar()
        seRegistraLaDevolucion()

        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.Payments.route)
        assertThat(laLista().isFullyRefunded).isTrue()
    }

    @Test
    fun `una devolucion registrada tarde recarga la lista y la hoja abierta`() {
        abrirDesdeVerEnPagos()
        enElServidor = devuelto
        RefundRecorder.avisarRegistrado()
        esperar()
        assertThat(laLista().isFullyRefunded).isTrue()
        assertThat(laHoja()?.isFullyRefunded).isTrue()
    }

    @Test
    fun `si se registra con la lista cargando y la consulta falla, lo dice y no se queda cargando`() {
        abrirDesdeVerEnPagos()
        val primera = CompletableDeferred<Result<PaginatedPayments>>()
        contesta = { primera.await() }
        pagos.loadPayments()
        esperar()
        assertThat(pagos.state.value).isEqualTo(PaymentsState.Loading)

        contesta = { throw java.io.IOException("500") }
        RefundRecorder.avisarRegistrado()
        esperar()
        primera.complete(Result.Success(PaginatedPayments(listOf(pago), 1, 1, 20)))
        esperar()
        assertThat(pagos.state.value).isInstanceOf(PaymentsState.Error::class.java)
    }

    @Test
    fun `eligiendo tickets no se recarga, y al terminar si`() {
        abrirDesdeVerEnPagos()
        pagos.togglePrintMode(true)
        enElServidor = devuelto
        RefundRecorder.avisarRegistrado()
        esperar()
        assertThat(laLista().isFullyRefunded).isFalse()

        pagos.togglePrintMode(false)
        esperar()
        assertThat(laLista().isFullyRefunded).isTrue()
    }
}
