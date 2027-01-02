package com.jaac.avoqado_tpv.features.checkout

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticosGuardados
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.domain.automaticos.ReglaAutomatica
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.checkout.data.ActiveCartState
import com.jaac.avoqado_tpv.features.checkout.presentation.CheckoutViewModel
import com.jaac.avoqado_tpv.features.ordering.data.api.OrderApiService
import com.jaac.avoqado_tpv.features.ordering.data.dto.ApiResponse
import com.jaac.avoqado_tpv.features.ordering.data.dto.OrderDto
import com.jaac.avoqado_tpv.features.ordering.data.dto.TpvCreateOrderWithItemsRequest
import com.jaac.avoqado_tpv.features.ordering.data.repository.OrderRepositoryImpl
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import java.math.BigDecimal

/** Un negocio sin descuentos que se ponen solos. Un mock relajado devolvería uno falso en cada producto. */
internal fun sinAutomaticos(): PonAutomaticos = mockk {
    every { para(any(), any(), any(), any(), any()) } returns null
    every { horaDeAgregar() } returns HORA_DE_AGREGAR
    every { hayDeGrupo() } returns false
}

internal const val HORA_DE_AGREGAR = "2026-12-29T19:05:00Z"

/** Codex código r1 #1 (hz:2eb4740a:D14): recortados a 32 bits, el primero se comparaba como $7.04 y el segundo como negativo, y ganaban los $10. */
internal val preciosQueNoCabenEnUnInt = listOf(BigDecimal("42949680.00"), BigDecimal("21474836.48"))

/** El que elige de verdad, entre «$10 menos» y 20 % con la misma prioridad. */
internal fun diezPesosOVeintePorCiento() = PonAutomaticos(
    mockk {
        val reglas = listOf(
            ReglaAutomatica(id = "diez-pesos", name = "Diez pesos menos", value = null, montoCents = 1000, scope = "ITEM", firma = "f1"),
            ReglaAutomatica(id = "veinte", name = "Veinte por ciento", value = 20.0, scope = "ITEM", firma = "f2"),
        )
        every { bajadas } returns listOf(AutomaticosGuardados("v", reglas, "2026-12-29T18:00:00.000Z", "1", 0, 0))
        every { marcaDeSalida() } returns ReglasDeCaja.Marca("1", 0, 0)
    },
    mockk { every { getVenueId() } returns "v"; every { getVenueTimezone() } returns "America/Mexico_City" },
)

/** hz:2eb4740a:D13 · El descuento que se pone solo en estas pruebas. */
internal val horaFeliz = AutomaticoDelRenglon("r-1", "Hora feliz", 20.0, "v1.firma", "2026-12-29T18:00:00.000Z")

/** hz:2eb4740a:D14 · El que rebaja pesos por pieza: $10 en cada una. */
internal val diezMenos = horaFeliz.copy(nombre = "Cafés", porcentaje = 0.0, montoCents = 1000)

internal fun cafe(centavos: Int = 5000, catalogAt: String? = "2026-12-29T17:00:00.000Z") = Product(
    id = "p-1", name = "Café", sku = "CF", price = BigDecimal(centavos).movePointLeft(2), categoryId = "cat-1", categoryName = "Bebidas",
    description = null, emoji = "☕", imageUrl = null, available = true, catalogAt = catalogAt,
)

/** El repositorio de verdad: anota en [mandados] el cuerpo tal como sale de la terminal. */
internal fun ordenesQueAnotan(mandados: MutableList<JsonObject>, contesta: () -> Response<ApiResponse<OrderDto>>) = OrderRepositoryImpl(
    mockk<OrderApiService> {
        coEvery { createOrderWithItems(any(), any(), any()) } coAnswers {
            mandados += Gson().toJsonTree(secondArg<TpvCreateOrderWithItemsRequest>()).asJsonObject
            contesta()
        }
    },
    mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
)

internal fun rechazo(codigo: Int, json: String) = Response.error<ApiResponse<OrderDto>>(codigo, json.toResponseBody())

/** La orden como la contesta el SERVIDOR al crearla. */
internal fun ordenCreada(importe: String): Order = mockk(relaxed = true) {
    every { id } returns "ord-1"
    every { orderNumber } returns "T-1"
    every { total } returns BigDecimal(importe)
    every { remainingBalance } returns BigDecimal(importe)
    every { paidAmount } returns BigDecimal.ZERO
}

/** El Cobrar de verdad con lo de alrededor de mentiras. Otro con el mismo [aparato] es la app que murió y se reabrió. */
internal fun cobrarDePrueba(
    ponAutomaticos: PonAutomaticos,
    ordenes: OrderRepository = mockk(relaxed = true),
    aparato: VentaSinRedEnMemoria = VentaSinRedEnMemoria(),
    conexion: ConnectionStateManager = ConnectionStateManager(),
    cupones: DiscountRepository = mockk(relaxed = true),
) = CheckoutViewModel(
    productRepository = mockk(relaxed = true) { coEvery { getCategories(any()) } returns Result.success(emptyList()) },
    customerRepository = mockk(relaxed = true),
    orderRepository = ordenes,
    discountRepository = cupones,
    savedCartsRepository = mockk(relaxed = true) { coEvery { observeAll() } returns MutableStateFlow(emptyList()) },
    mosaicRepository = mockk(relaxed = true) { coEvery { observe(any()) } returns MutableStateFlow(emptyList()) },
    activeCartState = ActiveCartState(),
    secureStorage = mockk(relaxed = true) {
        coEvery { getVenueId() } returns "venue-1"
        coEvery { getStaffId() } returns "staff-1"
        coEvery { getStaffName() } returns "María"
    },
    validateReferralUseCase = mockk(relaxed = true),
    productDao = mockk(relaxed = true) { coEvery { getAllProducts(any()) } returns emptyList() },
    productCategoryDao = mockk(relaxed = true) { coEvery { getAllCategories(any()) } returns emptyList() },
    catalogoGuardado = mockk { coEvery { refrescar(any()) } returns Result.success(emptyList()) },
    connectionStateManager = conexion,
    ventaSinRed = aparato,
    impresoraDeVentaGuardada = mockk(relaxed = true),
    pendingPaymentDao = mockk(relaxed = true) {
        every { contarVentasGuardadas(any()) } returns MutableStateFlow(0)
        every { contarConProblema(any()) } returns MutableStateFlow(0)
    },
    permissionsRepository = mockk(relaxed = true) { coEvery { hasPermission(any()) } returns true },
    autorizacionDeGerente = mockk { coEvery { paraCortesia(any(), any(), any()) } returns Autorizacion.NoHaceFalta },
    ponAutomaticos = ponAutomaticos,
)
