package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.di.NetworkModule
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:5cb412ad:D1: un cobro guardado sólo queda rechazado para siempre si lo rechaza Avoqado. Corre con los clientes de
 * [NetworkModule] y un servidor HTTP de verdad, para que también falle si alguien quita el interceptor o la marca de una ruta.
 */
class PruebaDeOrigenInterceptorTest {

    private val servidor = MockWebServer()
    private var contesta: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(500) }
    private lateinit var cobros: PaymentApiService
    private lateinit var ventas: VentaGuardadaApi
    private lateinit var sesion: ApiService
    private lateinit var deFondo: ApiService
    private val autenticador = mockk<TokenAuthenticator> { every { authenticate(any(), any()) } returns null }

    @Before fun setUp() {
        servidor.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = contesta(request)
        }
        servidor.start()
        val almacen = mockk<com.jaac.avoqado_tpv.core.data.local.SecureStorage>(relaxed = true)
        every { almacen.getToken() } returns "token"
        every { almacen.getVenueId() } returns "v1"
        val general = NetworkModule.provideOkHttpClient(
            AuthInterceptor(almacen), TenantInterceptor(almacen), autenticador,
            VersionGateInterceptor(dagger.Lazy { mockk(relaxed = true) }), null, SlowNetworkInterceptor(),
        )
        val base = servidor.url("/api/v1/").toString()
        cobros = NetworkModule.providePaymentRetrofit(NetworkModule.providePaymentOkHttpClient(general), base)
            .create(PaymentApiService::class.java)
        ventas = NetworkModule.provideVentaGuardadaApi(NetworkModule.provideRetrofit(general, base))
        sesion = NetworkModule.provideApiService(NetworkModule.provideRetrofit(general, base))
        deFondo = NetworkModule.provideApiDeFondo(general, base)
    }

    @After fun tearDown() { servidor.shutdown() }

    private fun MockResponse.conEco(request: RecordedRequest) =
        apply { request.getHeader("X-Correlation-ID")?.let { setHeader("X-Correlation-ID", it) } }

    private fun json(code: Int, cuerpo: String) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(cuerpo)

    private suspend fun rapido() = FastPaymentRecorder(cobros).recordPayment(
        PaymentContext.FastPayment(
            venueId = "v1", staffId = "s1", amount = BigDecimal("100.00"), tip = BigDecimal.ZERO,
            merchantAccountId = null, blumonSerialNumber = "",
        ),
        CardDetails.CASH, "EFECTIVO", "CASH-1",
    )

    private suspend fun deCuenta() = OrderPaymentRecorder(cobros).recordPayment(
        PaymentContext.OrderPayment(
            venueId = "v1", staffId = "s1", orderId = "o1", amount = BigDecimal("100.00"), tip = BigDecimal.ZERO,
            merchantAccountId = null, blumonSerialNumber = "", splitType = SplitType.FULLPAYMENT,
        ),
        CardDetails.CASH, "EFECTIVO", "CASH-1",
    )

    private suspend fun crearOrden() = ventas.crearOrden("v1", "{}".toRequestBody("application/json".toMediaType()))

    private suspend fun pagar() = ventas.pagar(
        "v1", "o1",
        com.jaac.avoqado_tpv.features.payment.data.api.PagoDeVentaGuardadaRequest("v1", 10000, 0, "s1", "k1", null, 1L, null),
    )

    /** Las cuatro peticiones que registran un cobro: el fallo que le llega a la cola. */
    private fun fallos(): List<Throwable?> = runBlocking {
        listOf(
            rapido().exceptionOrNull(),
            deCuenta().exceptionOrNull(),
            runCatching { crearOrden() }.exceptionOrNull(),
            runCatching { pagar() }.exceptionOrNull(),
        )
    }

    private fun seReintentanLasCuatro() = fallos().forEach { fallo ->
        assertThat(fallo).isInstanceOf(IOException::class.java)
        assertThat(classifySyncFailure(fallo)).isEqualTo(SyncOutcome.Retryable)
        assertThat(fallo).hasMessageThat().contains("no es de Avoqado")
    }

    @Test fun `el 404 del borde de Render no rechaza ningun cobro`() {
        contesta = { MockResponse().setResponseCode(404).setHeader("x-render-routing", "no-server").setBody("Not Found\n") }
        seReintentanLasCuatro()
    }

    @Test fun `un 400 o un 422 sin la marca tampoco, aunque traiga message`() {
        for (code in listOf(400, 422)) {
            contesta = { json(code, """{"message":"Bad gateway policy"}""") }
            seReintentanLasCuatro()
        }
    }

    @Test fun `la marca de otro no vale`() {
        contesta = { json(404, """{"message":"No encontrado"}""").setHeader("X-Correlation-ID", "marca-de-otro") }
        seReintentanLasCuatro()
    }

    @Test fun `con la marca pero sin un message de texto tampoco es un rechazo del cobro`() {
        for (cuerpo in listOf("", "<html>Cannot POST</html>", """{"error":"x"}""", """{"message":{"a":1}}""", "[]")) {
            contesta = { json(404, cuerpo).conEco(it) }
            seReintentanLasCuatro()
        }
    }

    @Test fun `el rechazo de Avoqado sigue siendo definitivo y conserva su motivo`() = runBlocking {
        val motivo = "Order has splitType PERPRODUCT. Cannot use EQUALPARTS"
        contesta = { json(400, """{"message":"$motivo"}""").conEco(it) }

        for (fallo in listOf(rapido().exceptionOrNull(), deCuenta().exceptionOrNull())) {
            assertThat(classifySyncFailure(fallo)).isInstanceOf(SyncOutcome.Permanent::class.java)
            assertThat(fallo).hasMessageThat().contains(motivo)
        }
        for (respuesta in listOf(crearOrden(), pagar())) {
            assertThat(respuesta.code()).isEqualTo(400)
            assertThat(respuesta.errorBody()!!.string()).contains(motivo) // el cuerpo llega sin leer
        }
    }

    @Test fun `la orden que ya no existe conserva su codigo`() = runBlocking {
        contesta = { json(404, """{"message":"Order o1 not found in venue v1","code":"ORDER_NOT_FOUND"}""").conEco(it) }
        val fallo = deCuenta().exceptionOrNull() as BackendHttpException
        assertThat(fallo.statusCode).isEqualTo(404)
        assertThat(fallo.errorCode).isEqualTo("ORDER_NOT_FOUND")
    }

    @Test fun `cada envio lleva su numero y la senal interna no sale del aparato`() {
        contesta = { MockResponse().setResponseCode(404) }
        fallos()
        val numeros = List(4) {
            val enviada = servidor.takeRequest()
            assertThat(enviada.getHeader(PruebaDeOrigenInterceptor.REGISTRA_UN_COBRO)).isNull()
            enviada.getHeader("X-Correlation-ID")
        }
        assertThat(numeros).doesNotContain(null)
        assertThat(numeros.toSet()).hasSize(4)
        // El SERVIDOR sólo respeta esta forma (observability/correlationId.ts); otra la cambia por una suya y nada coincidiría.
        numeros.forEach { assertThat(it).matches("[A-Za-z0-9_-]{8,64}") }
    }

    @Test fun `tras renovar la sesion el reenvio lleva la misma marca y el rechazo de Avoqado se respeta`() = runBlocking {
        every { autenticador.authenticate(any(), any()) } answers { secondArg<okhttp3.Response>().request.newBuilder().build() }
        var envios = 0
        contesta = {
            if (++envios == 1) MockResponse().setResponseCode(401) else json(422, """{"message":"Producto archivado"}""").conEco(it)
        }
        assertThat(crearOrden().code()).isEqualTo(422)
        assertThat(servidor.takeRequest().getHeader("X-Correlation-ID")).isEqualTo(servidor.takeRequest().getHeader("X-Correlation-ID"))
    }

    // ── hz:5930cb52:D1: entrar con PIN, renovar la sesión y leer los permisos ──

    private fun deLaSesion(): List<suspend () -> retrofit2.Response<*>> = listOf(
        { sesion.loginWithPin("v1", com.jaac.avoqado_tpv.features.authentication.data.dto.PinLoginRequestDto(pin = "1234", serialNumber = "S1")) },
        { sesion.refreshToken("v1", com.jaac.avoqado_tpv.features.authentication.data.dto.RefreshTokenRequestDto("r1")) },
        { sesion.getStaffPermissions() },
        { deFondo.getStaffPermissions("Bearer de-ana", "1") },
    )

    @Test fun `P1 un no que no dio Avoqado no saca a nadie ni olvida su PIN`() = runBlocking {
        for (pedir in deLaSesion()) for (code in listOf(400, 401, 403, 404, 409, 429)) {
            contesta = { json(code, """{"message":"Bloqueado por la red"}""") }
            assertThat(runCatching { pedir() }.exceptionOrNull()).isInstanceOf(RespuestaAjenaException::class.java)
        }
    }

    @Test fun `el no de Avoqado pasa, tambien sin message, y el error del SERVIDOR tambien`() = runBlocking {
        for (pedir in deLaSesion()) {
            for (code in listOf(401, 403, 404)) {
                contesta = { json(code, """{"error":"Forbidden"}""").conEco(it) }
                assertThat(pedir().code()).isEqualTo(code)
            }
            contesta = { json(503, "") }
            assertThat(pedir().code()).isEqualTo(503)
        }
        repeat(4 * 4) { assertThat(servidor.takeRequest().getHeader(PruebaDeOrigenInterceptor.SOLO_RECHAZA_AVOQADO)).isNull() }
    }

    @Test fun `P1 preguntar por otra persona va con la sesion de ella, no con la de quien esta adentro`() = runBlocking<Unit> {
        contesta = { json(403, "{}").conEco(it) }
        deFondo.getStaffPermissions("Bearer de-ana", "1")
        assertThat(servidor.takeRequest().headers.values("Authorization")).containsExactly("Bearer de-ana")
        sesion.getStaffPermissions()
        assertThat(servidor.takeRequest().headers.values("Authorization")).containsExactly("Bearer token")
    }

    @Test fun `los demas codigos pasan como siempre`() = runBlocking<Unit> {
        for (code in listOf(401, 403, 409, 429, 500, 503)) {
            contesta = { MockResponse().setResponseCode(code).setBody("x") }
            assertThat(crearOrden().code()).isEqualTo(code)
        }
        contesta = { json(201, """{"success":true}""") }
        assertThat(crearOrden().body()).isEqualTo(JsonObject().apply { addProperty("success", true) })
    }
}
