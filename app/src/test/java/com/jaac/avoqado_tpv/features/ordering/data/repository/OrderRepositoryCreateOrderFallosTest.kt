package com.jaac.avoqado_tpv.features.ordering.data.repository

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.core.data.network.interceptors.PruebaDeOrigenInterceptor
import com.jaac.avoqado_tpv.core.di.NetworkModule
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.features.ordering.data.api.OrderApiService
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsItem
import com.jaac.avoqado_tpv.features.ordering.domain.TpvCreateOrderWithItemsRequest
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.math.BigDecimal

/**
 * «Cobrar» sin red, C2a (Codex plan-r1 #2): los fallos de `createOrderWithItems` salen TIPADOS, por el repositorio real y un servidor
 * de mentiras (no inyectando el error): 503 ⇒ `HttpError(503)` que cuenta como «el servidor no contestó»; socket cortado ⇒
 * `NetworkError`. El TEXTO que ve el cajero no cambia: viaja en `customUserMessage` (`userMessage`).
 */
class OrderRepositoryCreateOrderFallosTest {

    private lateinit var servidor: MockWebServer
    private lateinit var repo: OrderRepositoryImpl

    @Before fun preparar() {
        servidor = MockWebServer().also { it.start() }
        val api = Retrofit.Builder().baseUrl(servidor.url("/"))
            .addConverterFactory(GsonConverterFactory.create()).build().create(OrderApiService::class.java)
        repo = OrderRepositoryImpl(api, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
    }

    @After fun apagar() { servidor.shutdown() }

    private val pedido = TpvCreateOrderWithItemsRequest(
        items = listOf(TpvCreateOrderWithItemsItem(productId = "p-1", quantity = 1)),
        staffId = "staff-1", subtotal = BigDecimal("50.00"), total = BigDecimal("50.00"), externalId = "llave-1",
    )

    private fun falla(): Throwable? = runBlocking { repo.createOrderWithItems("venue-1", pedido) }.exceptionOrNull()

    @Test fun `un 503 es HttpError 503 y servidorNoContesto, con el texto de hoy`() {
        servidor.enqueue(MockResponse().setResponseCode(503))

        val e = falla() as ApiException.HttpError

        assertThat(e.code).isEqualTo(503)
        assertThat(e.servidorNoContesto).isTrue()
        assertThat(e.userMessage).isEqualTo("Error al crear la cuenta: 503")
    }

    @Test fun `un socket cortado tras la peticion es NetworkError y servidorNoContesto`() {
        servidor.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

        val e = falla()

        assertThat(e).isInstanceOf(ApiException.NetworkError::class.java)
        assertThat((e as ApiException).servidorNoContesto).isTrue()
    }

    @Test fun `el servidor apagado es NetworkError`() {
        servidor.shutdown()

        assertThat(falla()).isInstanceOf(ApiException.NetworkError::class.java)
    }

    /** hz:ec8ddb18:D3 (Codex código r1 #2): el borde de Render da un 404 sin SERVIDOR detrás; de la venta no se sabe nada. */
    @Test fun `P1 un rechazo que no dio Avoqado cuenta como servidor que no contesto, y el suyo sigue siendo un no`() {
        val api = Retrofit.Builder().baseUrl(servidor.url("/")).addConverterFactory(GsonConverterFactory.create())
            .client(OkHttpClient.Builder().addInterceptor(PruebaDeOrigenInterceptor).build()).build().create(OrderApiService::class.java)
        repo = OrderRepositoryImpl(api, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        servidor.dispatcher = object : Dispatcher() {
            var deAvoqado = false
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(404).apply {
                if (deAvoqado) setHeader("X-Correlation-ID", request.getHeader("X-Correlation-ID")!!).setBody("""{"message":"Products not found"}""")
                else setBody("Not Found")
                deAvoqado = true
            }
        }

        assertThat((falla() as ApiException).servidorNoContesto).isTrue()
        assertThat((falla() as ApiException.HttpError).code).isEqualTo(404)
    }

    /**
     * hz:ec8ddb18:D3 (Codex código r2 #1 y #4): con la conexión dormida, OkHttp repite solo el envío cuya respuesta se perdió. Si el segundo
     * trae un «no», la cuenta que el primero sí creó volvería al carrito. «Pagar después» sale una vez; «Cobrar» sigue igual.
     */
    @Test fun `P1 Pagar despues sale una sola vez, un no nunca es de un segundo envio que nadie pidio`() {
        val base = OkHttpClient.Builder().addInterceptor(PruebaDeOrigenInterceptor).build()
        fun api(cliente: OkHttpClient) = Retrofit.Builder().baseUrl(servidor.url("/")).client(cliente)
            .addConverterFactory(GsonConverterFactory.create()).build().create(OrderApiService::class.java)
        repo = OrderRepositoryImpl(
            api(base), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), api(NetworkModule.clienteDeCobroConSaldo(base)),
        )
        for ((fiado, esperado) in listOf(true to ApiException.NetworkError::class.java, false to PermisoRequeridoException::class.java)) {
            val antes = servidor.requestCount
            servidor.enqueue(MockResponse().setResponseCode(500)) // deja la conexión abierta para la que sigue
            servidor.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            if (!fiado) servidor.enqueue(MockResponse().setResponseCode(403))
            runBlocking { repo.createOrderWithItems("venue-1", pedido.copy(payLater = fiado)) }

            val e = runBlocking { repo.createOrderWithItems("venue-1", pedido.copy(payLater = fiado)) }.exceptionOrNull()

            assertThat(e).isInstanceOf(esperado)
            assertThat(servidor.requestCount - antes).isEqualTo(if (fiado) 2 else 3)
        }
    }

    @Test fun `los 4xx conservan el texto de hoy y no cuentan como servidor que no contesto`() {
        val esperados = mapOf(
            400 to "No se pudo crear la cuenta. Verifica descuentos, cortesías o totales.",
            401 to "No autorizado. Por favor inicia sesión nuevamente.",
            404 to "Producto, descuento o staff no encontrado.",
            422 to "Error al crear la cuenta: 422",
            500 to "Error al crear la cuenta: 500",
        )
        for ((codigo, texto) in esperados) {
            servidor.enqueue(MockResponse().setResponseCode(codigo))
            val e = falla() as ApiException.HttpError
            assertThat(e.code).isEqualTo(codigo)
            assertThat(e.userMessage).isEqualTo(texto)
            assertThat(e.servidorNoContesto).isFalse()
        }
    }

    @Test fun `un 403 sale como PermisoRequeridoException con el texto de hoy y el permiso`() {
        servidor.enqueue(MockResponse().setResponseCode(403).setBody("""{"required":"orders:comp","overridable":true}"""))
        val e = falla() as com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
        assertThat(e.required).isEqualTo("orders:comp")
        assertThat(e.overridable).isTrue()
        servidor.enqueue(MockResponse().setResponseCode(403))
        assertThat(falla()!!.message).isEqualTo("No tienes permiso para crear órdenes.")
    }

    @Test fun `4d el PIN del gerente rechazado sale con el motivo del servidor, no sin permiso para crear`() {
        val motivo = "El gerente que autorizó este descuento ya no está activo en el negocio. Quita el descuento y vuelve a ponerlo."
        servidor.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"message":"$motivo","code":"DESCUENTO_DE_CUENTA_SIN_AUTORIZACION"}"""),
        )
        val e = falla() as com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
        assertThat(e.required).isNull()
        assertThat(e.message).isEqualTo(motivo)
    }

    @Test fun `D1 la autorizacion del descuento viaja en el cuerpo y la cortesia en el encabezado`() {
        servidor.enqueue(MockResponse().setResponseCode(503))
        val conDescuento = pedido.copy(
            discount = BigDecimal("5.00"), orderDiscountId = "d-10", total = BigDecimal("45.00"), autorizacionDelDescuento = "tok-d",
        )
        runBlocking { repo.createOrderWithItems("venue-1", conDescuento, overrideToken = "tok-c") }

        val llegada = servidor.takeRequest()
        val cuerpo = com.google.gson.JsonParser.parseString(llegada.body.readUtf8()).asJsonObject
        assertThat(cuerpo["autorizacionDelDescuento"].asString).isEqualTo("tok-d")
        assertThat(cuerpo["orderDiscountId"].asString).isEqualTo("d-10")
        assertThat(cuerpo["discount"].asDouble).isEqualTo(5.0)
        assertThat(llegada.getHeader("X-Permission-Override")).isEqualTo("tok-c")

        // Sin autorización, el cuerpo es el de siempre: la clave ni aparece.
        servidor.enqueue(MockResponse().setResponseCode(503))
        falla()
        assertThat(servidor.takeRequest().body.readUtf8()).doesNotContain("autorizacionDelDescuento")
    }

    @Test fun `D17 el codigo del referido viaja en el cuerpo, y sin referido la clave ni aparece`() {
        servidor.enqueue(MockResponse().setResponseCode(503))
        runBlocking { repo.createOrderWithItems("venue-1", pedido.copy(customerId = "c-1", referralCode = "ANA-2026")) }
        val cuerpo = com.google.gson.JsonParser.parseString(servidor.takeRequest().body.readUtf8()).asJsonObject
        assertThat(cuerpo["referralCode"].asString).isEqualTo("ANA-2026")

        servidor.enqueue(MockResponse().setResponseCode(503))
        falla()
        assertThat(servidor.takeRequest().body.readUtf8()).doesNotContain("referralCode")
    }

    @Test fun `el precio que vio el cliente viaja en el renglon, y sin la hora del menu el renglon es el de siempre`() {
        val visto = TpvCreateOrderWithItemsItem(
            productId = "p-1", quantity = 1, modifierIds = listOf("m-1"), displayedUnitPrice = 6900,
            displayedModifierPrices = mapOf("m-1" to 1000), catalogAt = "2026-12-29T10:00:00.000Z",
        )
        servidor.enqueue(MockResponse().setResponseCode(503))
        runBlocking { repo.createOrderWithItems("venue-1", pedido.copy(items = listOf(visto) + pedido.items)) }
        val renglones = com.google.gson.JsonParser.parseString(servidor.takeRequest().body.readUtf8()).asJsonObject["items"].asJsonArray
        val conPrecio = renglones[0].asJsonObject
        assertThat(conPrecio["displayedUnitPrice"].asInt).isEqualTo(6900)
        assertThat(conPrecio["displayedModifierPrices"].asJsonObject["m-1"].asInt).isEqualTo(1000)
        assertThat(conPrecio["catalogAt"].asString).isEqualTo("2026-12-29T10:00:00.000Z")
        assertThat(renglones[1].asJsonObject.keySet()).containsNoneOf("displayedUnitPrice", "displayedModifierPrices", "catalogAt")
    }

    @Test fun `un 409 de precio cambiado sale con los precios de hoy, y otro 409 como siempre`() {
        fun rechaza(cuerpo: String) = servidor.enqueue(MockResponse().setResponseCode(409).setBody(cuerpo))

        rechaza(
            """{"message":"x","code":"ORDER_PRICE_CHANGED","details":{"priceChanges":[{"externalId":null,"productId":"p-1",
                "productName":"Café","catalogAt":"2026-12-29T10:00:00.000Z","displayedUnitPriceCents":6900,"unitPriceCents":5000}]}}""",
        )
        val cambio = (falla() as com.jaac.avoqado_tpv.features.tables.domain.PreciosCambiaronException).cambios.single()
        assertThat(listOf(cambio.productId, cambio.displayedUnitPriceCents, cambio.unitPriceCents)).isEqualTo(listOf("p-1", 6900L, 5000L))

        val otros = listOf(
            """{"message":"x","code":"OTRO"}""", "",
            // Sin saber qué cambió no se dice que cambió algo.
            """{"code":"ORDER_PRICE_CHANGED"}""", """{"code":"ORDER_PRICE_CHANGED","details":{"priceChanges":[]}}""",
            """{"code":"ORDER_PRICE_CHANGED","details":{"priceChanges":"nada"}}""", """{"code":"ORDER_PRICE_CHANGED","details":{"priceChanges":[null]}}""",
        )
        for (cuerpo in otros) {
            rechaza(cuerpo)
            val e = falla() as ApiException.HttpError
            assertThat(e.userMessage).isEqualTo("Error al crear la cuenta: 409")
            assertThat(e.servidorNoContesto).isFalse()
        }
    }

    private val conDescuentoDeCatalogo = pedido.copy(discount = BigDecimal("5.00"), orderDiscountId = "d-10", total = BigDecimal("45.00"))
    private val GENERICO_400 = "No se pudo crear la cuenta. Verifica descuentos, cortesías o totales."

    private fun fallaCon(peticion: TpvCreateOrderWithItemsRequest, mensaje: String): ApiException.HttpError {
        servidor.enqueue(MockResponse().setResponseCode(400).setBody(com.google.gson.JsonObject().apply { addProperty("message", mensaje) }.toString()))
        return runBlocking { repo.createOrderWithItems("venue-1", peticion) }.exceptionOrNull() as ApiException.HttpError
    }

    @Test fun `D1 un 400 porque el descuento del cliente cambio deja el aviso del servidor tal cual`() {
        val aviso = "El descuento «Cliente 10 %» cambió desde que se puso en la cuenta. Vuelve a elegir al cliente para actualizarlo."
        assertThat(fallaCon(conDescuentoDeCatalogo, aviso).userMessage).isEqualTo(aviso)
    }

    @Test fun `D1 cualquier otro 400 con descuento de catalogo sigue con el texto de siempre`() {
        assertThat(fallaCon(conDescuentoDeCatalogo, "Discount \"X\" requires a minimum purchase amount").userMessage).isEqualTo(GENERICO_400)
        assertThat(fallaCon(conDescuentoDeCatalogo, "Order total cannot be negative").userMessage).isEqualTo(GENERICO_400)
        // Sin descuento de catálogo, ni el texto del descuento pasa: el 400 es de otra cosa.
        assertThat(fallaCon(pedido, "El descuento «X» cambió desde que se puso en la cuenta.").userMessage).isEqualTo(GENERICO_400)
    }

    @Test fun `un 400 con cupon conserva la razon del servidor`() {
        servidor.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"Este cupón ya venció."}"""))
        val e = runBlocking { repo.createOrderWithItems("venue-1", pedido.copy(couponCode = "VERANO")) }.exceptionOrNull() as ApiException.HttpError
        assertThat(e.userMessage).isEqualTo("Este cupón ya venció.")
    }

    // hz:a66e7173:D8: el cuerpo REAL del SERVIDOR (`BadRequestError` de `order.tpv.service.ts`, serializado en `app.ts`).
    private val textoExtras = "Los extras de la venta no cumplen las reglas del menú: «Tacos»: «Salsas» permite elegir máximo 1 y la venta " +
        "trae 2. Corrige el producto y vuelve a cobrar; si la caja no muestra la regla nueva, actualiza el menú."

    private fun fallaPorExtras(peticion: TpvCreateOrderWithItemsRequest, cuerpo: String): ApiException.HttpError {
        servidor.enqueue(MockResponse().setResponseCode(400).setBody(cuerpo))
        return runBlocking { repo.createOrderWithItems("venue-1", peticion) }.exceptionOrNull() as ApiException.HttpError
    }

    @Test fun `D8 un 400 EXTRAS_FUERA_DE_REGLA le dice a la cajera que extra corregir`() {
        val cuerpo = com.google.gson.JsonObject().apply {
            addProperty("message", textoExtras)
            addProperty("code", "EXTRAS_FUERA_DE_REGLA")
            add("details", com.google.gson.JsonParser.parseString("""{"faltas":["«Tacos»: «Salsas» permite elegir máximo 1"]}"""))
        }.toString()
        val e = fallaPorExtras(pedido, cuerpo)
        assertThat(e.userMessage).isEqualTo(textoExtras)
        assertThat(e.code).isEqualTo(400)
        assertThat(e.servidorNoContesto).isFalse()
        // Con cupón o descuento del catálogo, el código manda igual: el 400 es por los extras.
        assertThat(fallaPorExtras(pedido.copy(couponCode = "VERANO"), cuerpo).userMessage).isEqualTo(textoExtras)
        assertThat(fallaPorExtras(conDescuentoDeCatalogo, cuerpo).userMessage).isEqualTo(textoExtras)
    }

    @Test fun `D8 sin el codigo, o con el codigo y sin texto, sigue el texto de siempre`() {
        assertThat(fallaPorExtras(pedido, """{"message":"$textoExtras"}""").userMessage).isEqualTo(GENERICO_400)
        assertThat(fallaPorExtras(pedido, """{"message":"","code":"EXTRAS_FUERA_DE_REGLA"}""").userMessage).isEqualTo(GENERICO_400)
        assertThat(fallaPorExtras(pedido, "<html>portal</html>").userMessage).isEqualTo(GENERICO_400)
        // Codex r1 #1: campos que no son texto nunca llegan a la pantalla.
        assertThat(fallaPorExtras(pedido, """{"message":false,"code":"EXTRAS_FUERA_DE_REGLA"}""").userMessage).isEqualTo(GENERICO_400)
        assertThat(fallaPorExtras(pedido, """{"message":"$textoExtras","code":["EXTRAS_FUERA_DE_REGLA"]}""").userMessage).isEqualTo(GENERICO_400)
        // r2: un JSON que sólo un lector tolerante acepta tampoco.
        assertThat(fallaPorExtras(pedido, """{"message":NaN,"code":"EXTRAS_FUERA_DE_REGLA"}""").userMessage).isEqualTo(GENERICO_400)
        assertThat(fallaPorExtras(pedido, """{"message":"$textoExtras","code":EXTRAS_FUERA_DE_REGLA}""").userMessage).isEqualTo(GENERICO_400)
    }

    @Test fun `una respuesta 200 sin cuerpo valido sigue siendo el error de hoy`() {
        servidor.enqueue(MockResponse().setResponseCode(200).setBody("""{"success":false,"data":null}"""))

        val e = falla()

        assertThat(e).isNotNull()
        assertThat(e).isNotInstanceOf(ApiException::class.java)
        assertThat(e!!.message).isEqualTo("Invalid response from server")
    }

    /** hz:2eb4740a:D13 · También con cupón o descuento de la cuenta: el que falló es el del producto. */
    @Test fun `un descuento automatico que no se pudo comprobar sale con el texto del SERVIDOR`() {
        val texto = "Un descuento de esta venta no se pudo comprobar. Quítalo y vuelve a cobrar."
        for (venta in listOf(pedido, pedido.copy(orderDiscountId = "d-10"))) {
            servidor.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"$texto","code":"AUTO_DISCOUNT_INVALIDO"}"""))
            val e = runBlocking { repo.createOrderWithItems("venue-1", venta) }.exceptionOrNull() as ApiException.HttpError
            assertThat(e.userMessage).isEqualTo(texto)
        }
    }
}
