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
import com.jaac.avoqado_tpv.core.presentation.navigation.abrirReembolsoDeLaCaja
import com.jaac.avoqado_tpv.core.presentation.navigation.anotarQueYaSeDevolvio
import com.jaac.avoqado_tpv.core.presentation.navigation.cerrarSiYaSeDevolvio
import com.jaac.avoqado_tpv.core.presentation.navigation.safePopBackStack
import com.jaac.avoqado_tpv.core.presentation.navigation.salirDeLaDevolucion
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundRecorder
import com.jaac.avoqado_tpv.features.payments.domain.models.PaginatedPayments
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod
import com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.refund.presentation.ImportePedido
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
    /** Con cuánto se le dijo a la caja que abrió cada solicitud. */
    private val abrioCon = mutableMapOf<String, Long?>()
    private var paraDevolver: ImportePedido? = null
    private var conElMotor = false
    private val permisos = mockk<PermissionsRepository> { coEvery { hasPermission(any()) } returns true }
    private lateinit var pagos: PaymentsViewModel
    private lateinit var nav: NavHostController
    private lateinit var devolucion: NavBackStackEntry

    @After
    fun cerrar() = cerrarPantallas()

    /** La ruta de «Pagos» y la de la devolución, cableadas como en `AppNavigation`; se abre como «Ver en Pagos». */
    private fun abrirDesdeVerEnPagos(seVe: Boolean = true) {
        val repositorio = mockk<PaymentRepository>()
        coEvery { repositorio.getPaymentHistory(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<String?>(6)?.let { porId(it) } ?: contesta()
        }
        val datos = mockk<SecureStorage>(relaxed = true) { every { getVenueId() } returns "v1"; every { getSerialNumber() } returns "" }
        val lector = mockk<InitializationManager> { every { lectorDelMotor() } answers { conElMotor } }
        pagos = PaymentsViewModel(
            repositorio, datos, permisos, mockk(relaxed = true), Clock.fixed(ahora, ZoneOffset.UTC), initializationManager = lector,
        )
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
                        autoOpenImporte = ImportePedido.deLaRuta(entrada.arguments),
                        sigueAlFrente = { nav.currentBackStackEntry?.id == entrada.id },
                        onRespuestaALaCaja = { solicitud, motivo, centavos ->
                            aLaCaja += solicitud to motivo
                            if (motivo == null) abrioCon[solicitud] = centavos
                        },
                        onNavigateToRefund = { cual, pedido -> paraDevolver = pedido; nav.navigate(NavRoute.RefundConfirmation.createRoute(cual.id)) },
                    )
                }
                composable(NavRoute.RefundConfirmation.route) {
                    devolucion = it
                    if (nav.cerrarSiYaSeDevolvio(it)) return@composable
                    Text("Confirmar reembolso")
                }
                composable("tarjeta") { Text("Acerca o inserta la tarjeta") }
            }
        }
        nav.navigate(NavRoute.Payments.createRoute(autoOpenPaymentId = "p1"))
        esperar()
        assertThat(laHoja()).isEqualTo(pago.takeIf { seVe })
    }

    private fun entrarADevolver(cual: Payment = pago) {
        pagos.initiateRefund(cual)
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.RefundConfirmation.route)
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

    /** La tablet manda un cobro encima de la confirmación y la cajera lo cancela con «Atrás», que deja corriendo el freno de 300 ms. */
    private fun unCobroDeLaTabletLaTapaYSeCancela(mientras: () -> Unit = {}) {
        nav.navigate("tarjeta")
        esperar()
        mientras()
        assertThat(nav.currentDestination?.route).isEqualTo("tarjeta") // Ruling 116: el cobro nuevo se queda
        SafeNavigationHelper.resetForTesting()
        nav.safePopBackStack()
        esperar()
    }

    /** hz:736a17d8:D5 · AngelPay ya devolvió y, mientras Avoqado lo registra, entra un cobro: al cancelarlo reaparecía «Confirmar reembolso». */
    @Test
    fun `tapada por un cobro, la devolucion que se registro mientras tanto regresa a Pagos ya reembolsada`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        devolucion.anotarQueYaSeDevolvio()
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.RefundConfirmation.route) // sigue ahí mientras se registra

        unCobroDeLaTabletLaTapaYSeCancela { seRegistraLaDevolucion() }

        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.Payments.route)
        assertThat(laLista().isFullyRefunded).isTrue()
        assertThat(laHoja()).isNull()
    }

    @Test
    fun `tapada por un cobro, la devolucion hecha que se sigue registrando tambien regresa a Pagos`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        devolucion.anotarQueYaSeDevolvio()
        unCobroDeLaTabletLaTapaYSeCancela()
        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.Payments.route)
    }

    @Test
    fun `tapada por un cobro, una devolucion que no se hizo se puede confirmar al volver`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        unCobroDeLaTabletLaTapaYSeCancela()
        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.RefundConfirmation.route)
    }

    @Test
    fun `un «Atras» impaciente justo al cerrarse sola no saca tambien Pagos`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        SafeNavigationHelper.resetForTesting()
        nav.salirDeLaDevolucion(devolucion, refrescarPagos = true)
        assertThat(nav.safePopBackStack()).isFalse()
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.Payments.route)
    }

    /** Se anota antes de registrar: el registro tarda hasta 25 s, y ahí es cuando entra el cobro. La ruta real no se puede montar aquí: se lee. */
    @Test
    fun `la confirmacion de la Nexgo anota la devolucion antes de registrarla y se cierra antes de pintarse`() {
        val ruta = java.io.File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
            .substringAfter("route = NavRoute.RefundConfirmation.route,")
        assertThat(ruta.substringBefore("RefundConfirmationScreen(")).contains("if (navController.cerrarSiYaSeDevolvio(backStackEntry)) return@composable")
        val aprobada = ruta.substringAfter("onSuccess = { approval ->").substringBefore("recordAngelPayRefundUseCase.recordInBackend(")
        assertThat(aprobada).contains("backStackEntry.anotarQueYaSeDevolvio()")
    }

    @Test
    fun `si la caja vuelve a pedir el mismo pago, la hoja se abre otra vez`() {
        abrirDesdeVerEnPagos()
        entrarADevolver()
        nav.popBackStack()
        esperar()
        assertThat(laHoja()).isNull()

        porId = { hay(pago) }
        nav.navigate(NavRoute.Payments.createRoute(autoOpenPaymentId = "p1", solicitud = "caja 2/&")) { launchSingleTop = true }
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
        assertThat(aLaCaja).containsExactly("caja 2/&" to null)
    }

    // ---- hz:15ec4b14:D7: «Abierta en la terminal» se contestaba antes de saber si el pago estaba enfrente.

    private fun laCajaPide(id: String, importe: Long? = 500, solicitud: String = "s-$id") {
        nav.abrirReembolsoDeLaCaja(NavRoute.Payments.createRoute(autoOpenPaymentId = id, solicitud = solicitud, importe = importe))
        esperar()
    }

    private fun hay(vararg cuales: Payment) = Result.Success(PaginatedPayments(cuales.toList(), cuales.size, 1, 1))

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

    /** Codex r1 #3: le quitaron el permiso de ver los cobros de los demás y la lista de hace rato todavía lo traía. */
    @Test
    fun `P1 si el SERVIDOR contesta que no hay ese pago, no se abre la copia de la lista`() {
        abrirDesdeVerEnPagos()
        pagos.dismissPaymentDetail()
        laCajaPide("p1")
        assertThat(laHoja()).isNull()
        assertThat(aLaCaja.single().second).startsWith("La terminal no encontró ese pago.")
    }

    // ---- Codex r1 #2: la búsqueda terminaba cuando ya había otra cosa enfrente, y la caja leía «Abierta».

    @Test
    fun `P1 si mientras lo busca abren otro pago, ese se queda y la caja lo sabe`() {
        abrirDesdeVerEnPagos()
        val busqueda = CompletableDeferred<Result<PaginatedPayments>>()
        porId = { busqueda.await() }
        laCajaPide("ayer")
        pagos.showPaymentDetail(pago)

        busqueda.complete(hay(pago.copy(id = "ayer")))
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
        assertThat(aLaCaja.single().second).startsWith("En la terminal abrieron otra cosa")
        entrarADevolver()
        assertThat(paraDevolver).isNull()
    }

    @Test
    fun `P1 si mientras lo busca pasan a otra pantalla, no se dice que se abrio`() {
        abrirDesdeVerEnPagos()
        pagos.dismissPaymentDetail()
        val busqueda = CompletableDeferred<Result<PaginatedPayments>>()
        porId = { busqueda.await() }
        laCajaPide("ayer")
        nav.navigate("tarjeta")
        esperar()

        busqueda.complete(hay(pago.copy(id = "ayer")))
        esperar()
        assertThat(laHoja()).isNull()
        assertThat(aLaCaja.single().second).startsWith("En la terminal abrieron otra cosa")
    }

    @Test
    fun `P1 dos solicitudes seguidas - la primera que llega tarde no reemplaza a la segunda ni contesta con su importe`() {
        abrirDesdeVerEnPagos()
        val busquedas = listOf("a", "b").associateWith { CompletableDeferred<Result<PaginatedPayments>>() }
        porId = { busquedas.getValue(it).await() }
        laCajaPide("a", importe = 100)
        laCajaPide("b", importe = 200)

        busquedas.getValue("b").complete(hay(pago.copy(id = "b")))
        busquedas.getValue("a").complete(hay(pago.copy(id = "a")))
        esperar()
        assertThat(laHoja()?.id).isEqualTo("b")
        assertThat(aLaCaja.first { it.first == "s-a" }.second).startsWith("En la terminal abrieron otra cosa")
        assertThat(abrioCon).containsExactly("s-b", 200L)
    }

    // ---- Codex r1 #1: un importe que la terminal no abrió reaparecía después, con la propina que ya no cabía.

    @Test
    fun `P1 el importe de la caja solo vale para el pago que se abrio con el, y hasta que se le reembolse algo mas`() {
        abrirDesdeVerEnPagos()
        val conCuatro = pago.copy(refundedAmount = BigDecimal("4.00"))
        porId = { hay(conCuatro) }
        laCajaPide("p1")
        val cinco = ImportePedido(BigDecimal("5.00"), null)

        assertThat(pagos.importeDeLaCaja(conCuatro)).isEqualTo(cinco)
        assertThat(pagos.importeDeLaCaja(conCuatro.copy(id = "otro"))).isNull()
        // La tarjeta no se leyó y salió con «Atrás»: sigue siendo el de la caja.
        entrarADevolver(conCuatro)
        assertThat(paraDevolver).isEqualTo(cinco)
        nav.popBackStack()
        esperar()
        assertThat(pagos.importeDeLaCaja(conCuatro)).isEqualTo(cinco)
        assertThat(pagos.importeDeLaCaja(conCuatro.copy(refundedAmount = BigDecimal("6.00")))).isNull()

        // La siguiente solicitud trae lo suyo, aunque sea «todo lo que queda».
        laCajaPide("p1", importe = null, solicitud = "todo")
        assertThat(pagos.importeDeLaCaja(conCuatro)).isNull()
        // Con cuánto abrió se contesta siempre: «todo» son los $6.00 que quedaban.
        assertThat(abrioCon).containsExactly("s-p1", 500L, "todo", 600L)
    }

    // ---- Codex r2: lo que ya estaba abierto en la terminal sobrevivía a la solicitud siguiente, o perdía su importe antes de tiempo.

    @Test
    fun `P1 mientras busca la segunda solicitud, el detalle que sigue a la vista conserva su importe`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        laCajaPide("p1")
        val busqueda = CompletableDeferred<Result<PaginatedPayments>>()
        porId = { busqueda.await() }
        laCajaPide("p1", solicitud = "otra vez")

        entrarADevolver()
        assertThat(paraDevolver).isEqualTo(ImportePedido(BigDecimal("5.00"), null))
        busqueda.complete(hay(pago))
        esperar()
        assertThat(aLaCaja.last().second).startsWith("En la terminal abrieron otra cosa")
    }

    @Test
    fun `P1 si la segunda solicitud no se pudo abrir, la primera sigue con su importe`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        laCajaPide("p1")
        porId = { Result.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red"))) }
        laCajaPide("p1", importe = 700, solicitud = "otra vez")

        assertThat(laHoja()).isEqualTo(pago)
        assertThat(pagos.importeDeLaCaja(pago)?.centavos).isEqualTo(500)
    }

    @Test
    fun `P1 la solicitud nueva quita la confirmacion anterior, y Atras no regresa a su importe`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        laCajaPide("p1")
        entrarADevolver()
        laCajaPide("p1", importe = 700, solicitud = "la buena")

        assertThat(aLaCaja).containsExactly("s-p1" to null, "la buena" to null).inOrder()
        assertThat(pagos.importeDeLaCaja(pago)?.centavos).isEqualTo(700)
        nav.popBackStack()
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo("inicio")
    }

    /** Codex r3 #1: con la tarjeta que no se leyó encima, «Atrás» regresaba a su «Reintentar», con los $50 de antes. */
    @Test
    fun `P1 tambien si encima quedo la tarjeta que no se leyo, o el resultado de una venta`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        laCajaPide("p1")
        entrarADevolver()
        nav.navigate("tarjeta")
        esperar()
        nav.navigate("tarjeta")
        esperar()
        laCajaPide("p1", solicitud = "otra vez")

        assertThat(aLaCaja.last()).isEqualTo("otra vez" to null)
        assertThat(nav.previousBackStackEntry?.destination?.route).isEqualTo("inicio")
    }

    @Test
    fun `sin una confirmacion abierta, Atras regresa a lo que habia`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        nav.navigate("tarjeta") // una venta de la terminal, ya con su resultado
        esperar()
        laCajaPide("p1")
        assertThat(nav.previousBackStackEntry?.destination?.route).isEqualTo("tarjeta")
    }

    /** Codex r3 #2: la cola confirmó tarde un reembolso que ya estaba descontado, y los $50 de la caja se volvían todo lo que quedaba. */
    @Test
    fun `P1 que se confirme tarde un reembolso ya descontado no borra lo que pidio la caja`() {
        abrirDesdeVerEnPagos()
        val conCuatro = pago.copy(refundedAmount = BigDecimal("4.00"))
        enElServidor = conCuatro
        porId = { hay(conCuatro) }
        laCajaPide("p1")
        RefundRecorder.avisarRegistrado()
        esperar()
        assertThat(pagos.importeDeLaCaja(laLista())?.centavos).isEqualTo(500)
    }

    /** Codex r4 #2: con la hoja de la caja a la vista entró otro reembolso, y «Reembolsar» abría con todo lo que quedaba en vez de los $5. */
    @Test
    fun `P1 si se registra otro reembolso con la hoja de la caja abierta, no ofrece todo lo que queda`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        laCajaPide("p1")
        enElServidor = pago.copy(refundedAmount = BigDecimal("4.00"))
        RefundRecorder.avisarRegistrado()
        esperar()
        assertThat(pagos.getRefundAvailability(laHoja()!!).reason).startsWith("A este cobro ya se le hizo otro reembolso.")
        pagos.initiateRefund(laHoja()!!)
        esperar()
        assertThat(nav.currentDestination?.route).isEqualTo(NavRoute.Payments.route)

        // Cerrarla y abrirlo a mano ya es otra cosa: ahí elige quien usa la terminal.
        pagos.dismissPaymentDetail()
        pagos.showPaymentDetail(laLista())
        entrarADevolver(laLista())
        assertThat(paraDevolver).isNull()
    }

    @Test
    fun `P1 lo que la terminal rechazo no reaparece al abrir ese pago a mano`() {
        abrirDesdeVerEnPagos()
        porId = { Result.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red"))) }
        laCajaPide("p1")
        assertThat(aLaCaja.single().second).startsWith("La terminal no pudo cargar ese pago.")

        pagos.showPaymentDetail(pago)
        entrarADevolver()
        assertThat(paraDevolver).isNull()
    }

    /** Codex r1 #6: el motor propio sólo devuelve ventas completas y lo decía hasta confirmar. */
    @Test
    fun `P1 con el motor propio, un cobro con una parte devuelta no se abre y dice por que`() {
        org.junit.Assume.assumeTrue(BuildConfig.ENABLE_PAX_SDK)
        conElMotor = true
        abrirDesdeVerEnPagos()
        porId = { hay(pago.copy(refundedAmount = BigDecimal("4.00"))) }
        laCajaPide("p1", importe = null)
        assertThat(aLaCaja.single().second).isEqualTo("Esta venta ya tiene un reembolso. Con tarjeta sólo se puede reembolsar completa.")

        porId = { hay(pago) }
        laCajaPide("p1", importe = null, solicitud = "completa")
        assertThat(aLaCaja.last()).isEqualTo("completa" to null)
    }

    @Test
    fun `P1 si quien usa la terminal no puede reembolsar, la caja lo sabe`() {
        abrirDesdeVerEnPagos()
        porId = { hay(pago) }
        coEvery { permisos.hasPermission("payments:refund") } returns false
        laCajaPide("p1")
        assertThat(aLaCaja.single().second).startsWith("Quien está usando la terminal no tiene permiso para reembolsar.")
        assertThat(pagos.importeDeLaCaja(pago)).isNull()
    }

    @Test
    fun `Ver en Pagos que no lo encuentra lo abre en cuanto aparece en la lista`() {
        enElServidor = pago.copy(id = "otro")
        abrirDesdeVerEnPagos(seVe = false)

        enElServidor = pago
        pagos.refresh()
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
    }

    @Test
    fun `Ver en Pagos lo abre aunque haya llegado con la lista mientras lo buscaba y la busqueda falle`() {
        enElServidor = pago.copy(id = "otro")
        val busqueda = CompletableDeferred<Result<PaginatedPayments>>()
        porId = { busqueda.await() }
        abrirDesdeVerEnPagos(seVe = false)
        enElServidor = pago
        pagos.refresh()
        esperar()
        assertThat(laHoja()).isNull()

        busqueda.complete(Result.Error(com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red"))))
        esperar()
        assertThat(laHoja()).isEqualTo(pago)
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
