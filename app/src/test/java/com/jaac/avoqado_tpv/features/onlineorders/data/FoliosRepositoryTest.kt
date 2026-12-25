package com.jaac.avoqado_tpv.features.onlineorders.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.DesenlaceDeGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.MarcaDeCierre
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoCancelarGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.hayAlLlegar
import com.jaac.avoqado_tpv.features.onlineorders.presentation.TextosPorPagar
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.math.BigDecimal
import java.time.Instant

/** El repositorio REAL (Retrofit + Gson) contra un servidor de mentiras: lo que se prueba es el JSON de verdad. */
class FoliosRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repo: FoliosRepository
    private val device = mockk<DeviceInfoManager>()

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
        every { device.getSerialNumber() } returns "AVQD-N86-001"
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OnlineOrdersApiService::class.java)
        repo = FoliosRepository(api, device)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private val respuesta = """
        {"success":true,"data":{
          "serverTime":"2026-11-06T18:30:00.000Z","enabled":true,"requiresAcceptance":false,"showTile":true,"pollSeconds":30,
          "campoNuevoQueNoConocemos":{"x":1},
          "counts":{"toPay":2,"toDeliver":1},
          "toPay":[
            {"orderId":"cord1","onlineOrderId":"coo1","orderNumber":"W7KQ2","status":"PENDING_ACCEPTANCE","paymentMode":"PAY_AT_PICKUP",
             "customerName":"María","customerPhone":null,"note":"sin azúcar","createdAt":"2026-11-06T18:00:00.000Z",
             "acceptDeadlineAt":"2026-11-06T18:30:00.000Z","estimatedReadyAt":null,"total":186.1,"remaining":66.10,"paymentStatus":"PARTIAL",
             "cardStatus":null,"card":null,"rejectReason":null,"requiresAcceptance":false,"channel":"QR","needsPrint":false,
             "otroCampo":"ignorado",
             "items":[{"productId":"p1","categoryId":"c1","name":"Flautas","quantity":2,"note":null,
                       "modifiers":[{"name":"Salsa verde","quantity":1}]}]},
            {"orderId":"cord2","orderNumber":"W9D5F","status":"PENDING_ACCEPTANCE","customerName":"Pau","createdAt":"2026-11-06T18:05:00.000Z",
             "acceptDeadlineAt":"2026-11-06T18:35:00.000Z","total":0.1,"remaining":0.1,"paymentStatus":"PENDING","items":[]}
          ],
          "toDeliver":[
            {"orderId":"cord3","onlineOrderId":"coo3","orderNumber":"W8M2C","status":"ACCEPTED","customerName":"Leo",
             "createdAt":"2026-11-06T18:01:00.000Z","acceptDeadlineAt":"2026-11-06T18:31:00.000Z","total":69,"remaining":0,"paidAt":"2026-11-06T18:05:00.000Z",
             "paymentStatus":"PAID","needsPrint":true,"items":[]}
          ],
          "nextCursors":{"toPay":null,"toDeliver":"2026-11-06T18:00:05.000Z_coo100"},
          "store":{"status":"OPEN","reason":null,"pausedUntil":null,"manualPause":false}
        }}
    """.trimIndent()

    @Test
    fun `parsea toPay y toDeliver con saldo en centavos exactos`() = runTest {
        server.enqueue(json(respuesta))

        val pagina = repo.listar("v1", puedeCobrar = true).getOrThrow()

        assertThat(pagina.showTile).isTrue()
        assertThat(pagina.pollSeconds).isEqualTo(30)
        assertThat(pagina.conteo.porPagar).isEqualTo(2)
        assertThat(pagina.conteo.porEntregar).isEqualTo(1)
        val maria = pagina.porPagar[0]
        assertThat(maria.orderId).isEqualTo("cord1")
        assertThat(maria.folio).isEqualTo("W7KQ2")
        assertThat(maria.nombre).isEqualTo("María")
        assertThat(maria.total).isEqualTo(BigDecimal("186.10"))
        assertThat(maria.falta).isEqualTo(BigDecimal("66.10"))
        assertThat(maria.faltaCentavos).isEqualTo(6610L)
        assertThat(maria.totalCentavos).isEqualTo(18610L)
        assertThat(maria.abono).isEqualTo(BigDecimal("120.00"))
        assertThat(maria.tieneAbono).isTrue()
        assertThat(maria.productos.single().extras.single().nombre).isEqualTo("Salsa verde")
        // 0.1 pesos son 10 centavos, no 9 ni 11 (nada pasa por Double)
        assertThat(pagina.porPagar[1].faltaCentavos).isEqualTo(10L)
        assertThat(pagina.porPagar[1].tieneAbono).isFalse()
        val leo = pagina.porEntregar.single()
        assertThat(leo.faltaCentavos).isEqualTo(0L)
        assertThat(leo.necesitaImprimir).isTrue()
        // paidAt opcional: presente en Leo, ausente (null) en los que no lo traen
        assertThat(leo.pagadoEn?.toString()).isEqualTo("2026-11-06T18:05:00Z")
        assertThat(maria.pagadoEn).isNull()
        assertThat(pagina.siguientes).containsExactly(SeccionDeFolios.POR_ENTREGAR, "2026-11-06T18:00:05.000Z_coo100")
        assertThat(pagina.horaDelServidor?.toString()).isEqualTo("2026-11-06T18:30:00Z")
    }

    @Test
    fun `P2 trae la clienta y los beneficios de la cuenta cuando vienen, en pesos exactos`() = runTest {
        server.enqueue(
            json(
                """{"success":true,"data":{"serverTime":"2026-11-06T18:30:00.000Z","showTile":true,"counts":{"toPay":2,"toDeliver":0},
                  "toPay":[
                    {"orderId":"cord1","orderNumber":"W7K3P","status":"PENDING_ACCEPTANCE","total":69,"remaining":69,
                     "cliente":{"id":"ccu1","nombre":"Ana L."},
                     "beneficios":[{"nombre":"Café gratis (premio de Ana)","monto":65},{"nombre":"Cupón","monto":"4.1"}],
                     "beneficiosTotal":12,"items":[]},
                    {"orderId":"cord2","orderNumber":"W9D5F","status":"PENDING_ACCEPTANCE","total":95,"remaining":95,
                     "cliente":null,"items":[]}
                  ],"toDeliver":[]}}""",
            ),
        )

        val pagina = repo.listar("v1", puedeCobrar = false).getOrThrow()

        val ana = pagina.porPagar[0]
        assertThat(ana.cliente).isEqualTo("Ana L.")
        assertThat(ana.beneficios.map { it.nombre to it.monto })
            .containsExactly("Café gratis (premio de Ana)" to BigDecimal("65.00"), "Cupón" to BigDecimal("4.10")).inOrder()
        assertThat(ana.beneficiosTotal).isEqualTo(12)
        // Un SERVIDOR viejo o un folio sin cuenta: nada.
        val pau = pagina.porPagar[1]
        assertThat(pau.cliente).isNull()
        assertThat(pau.beneficios).isEmpty()
        assertThat(pau.beneficiosTotal).isEqualTo(0)
    }

    @Test
    fun `un campo desconocido se ignora`() = runTest {
        server.enqueue(json(respuesta))
        // si Gson fallara con campos nuevos, listar() sería failure; llegar aquí ya lo prueba
        val pagina = repo.listar("v1", puedeCobrar = false).getOrThrow()
        assertThat(pagina.porPagar).hasSize(2)
    }

    @Test
    fun `cargarMas pide la sección y el cursor`() = runTest {
        server.enqueue(json(respuesta))

        repo.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "2026-11-06T18:00:05.000Z_coo100").getOrThrow()

        val pedida = server.takeRequest()
        assertThat(pedida.requestUrl!!.encodedPath).isEqualTo("/api/v1/tpv/venues/v1/online-orders/to-pay")
        assertThat(pedida.requestUrl!!.queryParameter("section")).isEqualTo("toDeliver")
        assertThat(pedida.requestUrl!!.queryParameter("cursor")).isEqualTo("2026-11-06T18:00:05.000Z_coo100")
        // paginar nunca late
        assertThat(pedida.getHeader("x-online-orders-to-pay")).isNull()
    }

    @Test
    fun `la cabecera de latido va solo cuando la terminal puede cobrar`() = runTest {
        server.enqueue(json(respuesta))
        server.enqueue(json(respuesta))

        repo.listar("v1", puedeCobrar = true).getOrThrow()
        repo.listar("v1", puedeCobrar = false).getOrThrow()

        assertThat(server.takeRequest().getHeader("x-online-orders-to-pay")).isEqualTo("1")
        assertThat(server.takeRequest().getHeader("x-online-orders-to-pay")).isNull()
    }

    @Test
    fun `las llamadas de impresion mandan x-device-id con la serie`() = runTest {
        server.enqueue(json("""{"success":true,"data":{"claimed":true}}"""))
        server.enqueue(json("""{"success":true,"data":{"ok":false}}"""))

        assertThat(repo.reclamarImpresion("v1", "cord3").getOrThrow().reclamado).isTrue()
        assertThat(repo.confirmarImpresion("v1", "cord3").getOrThrow()).isFalse()

        val claim = server.takeRequest()
        assertThat(claim.path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/cord3/print/claim")
        assertThat(claim.getHeader("x-device-id")).isEqualTo("AVQD-N86-001")
        assertThat(server.takeRequest().getHeader("x-device-id")).isEqualTo("AVQD-N86-001")
    }

    @Test
    fun `un error del servidor conserva el codigo`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("""{"success":false,"code":"PAYMENT_REQUIRED","error":"Cobra el pedido antes de entregarlo."}"""),
        )

        val error = repo.entregado("v1", "cord3").exceptionOrNull() as BackendHttpException

        assertThat(error.statusCode).isEqualTo(409)
        assertThat(error.errorCode).isEqualTo("PAYMENT_REQUIRED")
        assertThat(server.takeRequest().path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/cord3/delivered")
    }

    /** R76: precio por renglón opcional, en pesos. Si falta queda null; un valor raro no tumba la lista. */
    @Test
    fun `precio por renglon opcional y leido sin tumbar la lista`() = runTest {
        server.enqueue(
            json(
                """
                {"success":true,"data":{"showTile":true,"counts":{"toPay":1,"toDeliver":0},"toDeliver":[],
                  "toPay":[{"orderId":"cord1","orderNumber":"W7K3P","customerName":"Ana","total":134,"remaining":134,"items":[
                    {"name":"Latte","quantity":1,"unitPrice":65,"total":65.00,"modifiers":[{"name":"Leche de almendra","quantity":1}]},
                    {"name":"Shake de proteína","quantity":2,"unitPrice":"34.50"},
                    {"name":"Galleta","quantity":1},
                    {"name":"Raro","quantity":1,"unitPrice":"abc","total":{"x":1}},
                    {"name":"Nulo","quantity":1,"unitPrice":null,"total":null}
                  ]}]}}
                """.trimIndent(),
            ),
        )

        val renglones = repo.listar("v1", puedeCobrar = false).getOrThrow().porPagar.single().productos

        assertThat(renglones[0].precioUnitario).isEqualTo(BigDecimal("65.00"))
        assertThat(renglones[0].total).isEqualTo(BigDecimal("65.00"))
        assertThat(renglones[0].precioDelRenglon).isEqualTo(BigDecimal("65.00"))
        // Sin total: la pieza por la cantidad.
        assertThat(renglones[1].total).isNull()
        assertThat(renglones[1].precioDelRenglon).isEqualTo(BigDecimal("69.00"))
        // Un SERVIDOR sin R76, un valor raro o null: sin precio, y la lista sigue.
        listOf(renglones[2], renglones[3], renglones[4]).forEach {
            assertThat(it.precioUnitario).isNull()
            assertThat(it.total).isNull()
            assertThat(it.precioDelRenglon).isNull()
        }
    }

    /** hz:3a184f5b:D7: el renglón de un paquete de clases se reconoce por `creditPackId`; sin él (o null), es un producto. */
    @Test
    fun `el paquete de clases se reconoce por su creditPackId`() = runTest {
        server.enqueue(
            json(
                """
                {"success":true,"data":{"showTile":true,"counts":{"toPay":1,"toDeliver":0},"toDeliver":[],
                  "toPay":[{"orderId":"cord1","orderNumber":"W7K3P","total":134,"remaining":134,"items":[
                    {"name":"5 clases","quantity":1,"creditPackId":"pack-1"},
                    {"name":"Latte","quantity":1,"creditPackId":null},
                    {"name":"Galleta","quantity":1}
                  ]}]}}
                """.trimIndent(),
            ),
        )

        val renglones = repo.listar("v1", puedeCobrar = false).getOrThrow().porPagar.single().productos

        assertThat(renglones.map { it.esPaquete }).containsExactly(true, false, false).inOrder()
    }

    @Test
    fun `aceptar manda un cuerpo vacio y cancelar usa la cuenta`() = runTest {
        server.enqueue(json("""{"success":true,"data":{}}"""))
        server.enqueue(json("""{"success":true,"data":{}}"""))

        repo.aceptar("v1", "cord1").getOrThrow()
        repo.cancelar("v1", "cord1").getOrThrow()

        val aceptar = server.takeRequest()
        assertThat(aceptar.path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/cord1/accept")
        assertThat(aceptar.body.readUtf8()).isEqualTo("{}")
        assertThat(server.takeRequest().path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/cord1/cancel")
    }

    // region — D661 (Task 12): pagados con tarjeta en línea en «No, entran solos»

    @Test
    fun `FolioDto sin campos nuevos se lee como hoy`() = runTest {
        // Un SERVIDOR sin D661: ni tarjetasPorAbrir, ni comandasPorImprimir, ni marcas en las filas.
        server.enqueue(json(respuesta))

        val pagina = repo.listar("v1", puedeCobrar = false).getOrThrow()

        assertThat(pagina.tarjetasPorAbrir).isEmpty()
        assertThat(pagina.comandasPorImprimir).isEmpty()
        assertThat((pagina.porPagar + pagina.porEntregar).map { it.marca }).containsExactly(null, null, null)
        // Lo de siempre, igual.
        assertThat(pagina.porPagar.map { it.folio }).containsExactly("W7KQ2", "W9D5F").inOrder()
        assertThat(pagina.porEntregar.single().necesitaImprimir).isTrue()
        assertThat(pagina.pollSeconds).isEqualTo(30)
    }

    @Test
    fun `lee los pagados en linea por abrir, las comandas por imprimir y las marcas de cierre`() = runTest {
        server.enqueue(
            json(
                """{"success":true,"data":{"showTile":true,"pollSeconds":30,"counts":{"toPay":0,"toDeliver":4},"toPay":[],
                  "toDeliver":[
                    {"orderId":"c1","orderNumber":"W1","status":"ACCEPTED","total":10,"remaining":0,"refundRequestedAt":"2026-11-21T10:00:00.000Z","notPickedUpAt":null,"refundedAt":null,"items":[]},
                    {"orderId":"c2","orderNumber":"W2","status":"COMPLETED","total":10,"remaining":0,"refundRequestedAt":"2026-11-21T10:00:00.000Z","refundedAt":"2026-11-21T10:05:00.000Z","notPickedUpAt":"2026-11-21T10:00:05.000Z","items":[]},
                    {"orderId":"c3","orderNumber":"W3","status":"COMPLETED","total":10,"remaining":0,"notPickedUpAt":"2026-11-21T10:00:05.000Z","items":[]},
                    {"orderId":"c4","orderNumber":"W4","status":"ACCEPTED","total":10,"remaining":0,"refundRequestedAt":"no-es-fecha","items":[]}
                  ],
                  "tarjetasPorAbrir":[
                    {"orderId":"co1","orderNumber":"W5GZD","customerName":"Ana N.","total":250.5,"createdAt":"2026-11-20T18:00:00.000Z","cobrando":false},
                    {"orderId":"co2","orderNumber":"W6","customerName":"","total":0.1,"createdAt":null,"cobrando":true},
                    {"orderId":null,"orderNumber":"W7","total":1}
                  ],
                  "comandasPorImprimir":[{"orderId":"co9","orderNumber":"W9"},{"orderId":"","orderNumber":"W8"}]
                }}""",
            ),
        )

        val pagina = repo.listar("v1", puedeCobrar = false).getOrThrow()

        val ana = pagina.tarjetasPorAbrir[0]
        assertThat(ana.orderId).isEqualTo("co1")
        assertThat(ana.folio).isEqualTo("W5GZD")
        assertThat(ana.nombre).isEqualTo("Ana N.")
        assertThat(ana.total).isEqualTo(BigDecimal("250.50"))
        assertThat(ana.creadoEn?.toString()).isEqualTo("2026-11-20T18:00:00Z")
        assertThat(ana.cobrando).isFalse()
        val otra = pagina.tarjetasPorAbrir[1]
        assertThat(otra.nombre).isNull()
        assertThat(otra.total).isEqualTo(BigDecimal("0.10"))
        assertThat(otra.cobrando).isTrue()
        assertThat(pagina.tarjetasPorAbrir).hasSize(2) // sin cuenta no se puede abrir: se descarta, la lista sigue
        assertThat(pagina.comandasPorImprimir.map { it.orderId to it.folio }).containsExactly("co9" to "W9")
        assertThat(pagina.porEntregar.map { it.marca }).containsExactly(
            MarcaDeCierre.DEVOLVIENDO, MarcaDeCierre.DEVUELTO, MarcaDeCierre.NO_LO_RECOGIO, null,
        ).inOrder()
    }

    @Test
    fun `Ruling 45 la cabecera de aviso de tarjetas va solo si el vigia la pide - paginar nunca`() = runTest {
        server.enqueue(json(respuesta))
        server.enqueue(json(respuesta))
        server.enqueue(json(respuesta))

        repo.listar("v1", puedeCobrar = true, avisaTarjetas = true).getOrThrow()
        repo.listar("v1", puedeCobrar = true).getOrThrow()
        repo.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1").getOrThrow()

        assertThat(server.takeRequest().getHeader("x-online-orders-card-alert")).isEqualTo("1")
        assertThat(server.takeRequest().getHeader("x-online-orders-card-alert")).isNull()
        assertThat(server.takeRequest().getHeader("x-online-orders-card-alert")).isNull()
    }

    @Test
    fun `abrir un pagado en linea manda abrirPagadoEnLinea true y aceptar sigue con el cuerpo vacio`() = runTest {
        server.enqueue(json("""{"success":true,"data":{"status":"ACCEPTED"}}"""))
        server.enqueue(json("""{"success":true,"data":{}}"""))

        repo.aceptar("v1", "co1", abrirPagadoEnLinea = true).getOrThrow()
        repo.aceptar("v1", "cord1").getOrThrow()

        val abrir = server.takeRequest()
        assertThat(abrir.path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/co1/accept")
        assertThat(abrir.body.readUtf8()).isEqualTo("""{"abrirPagadoEnLinea":true}""")
        assertThat(server.takeRequest().body.readUtf8()).isEqualTo("{}")
    }

    @Test
    fun `Ruling 37 el reclamo de la comanda dice que esta caja imprime POSIBLE REPETIDA y lee posibleRepetida`() = runTest {
        server.enqueue(json("""{"success":true,"data":{"claimed":true,"posibleRepetida":true}}"""))
        server.enqueue(json("""{"success":true,"data":{"claimed":true}}"""))
        server.enqueue(json("""{"success":true,"data":{"claimed":false}}"""))

        assertThat(repo.reclamarImpresion("v1", "co9").getOrThrow()).isEqualTo(ReclamoDeComanda(reclamado = true, posibleRepetida = true))
        assertThat(repo.reclamarImpresion("v1", "co9").getOrThrow()).isEqualTo(ReclamoDeComanda(reclamado = true, posibleRepetida = false))
        assertThat(repo.reclamarImpresion("v1", "co9").getOrThrow()).isEqualTo(ReclamoDeComanda(reclamado = false, posibleRepetida = false))

        repeat(3) {
            val claim = server.takeRequest()
            assertThat(claim.getHeader("x-online-orders-card-alert")).isEqualTo("1")
            assertThat(claim.getHeader("x-device-id")).isEqualTo("AVQD-N86-001")
        }
    }

    @Test
    fun `lee un pedido por su propio camino`() = runTest {
        server.enqueue(
            json(
                """{"success":true,"data":{"orderId":"co9","orderNumber":"W9","status":"COMPLETED","customerName":"Ana","total":69,"remaining":0,
                  "needsPrint":true,"notPickedUpAt":"2026-11-21T10:00:05.000Z","items":[{"name":"Latte","quantity":2,"modifiers":[{"name":"Avena","quantity":1}]}]}}""",
            ),
        )
        server.enqueue(json("""{"success":true,"data":null}"""))

        val pedido = repo.leerPedido("v1", "co9").getOrThrow()

        assertThat(server.takeRequest().path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/co9")
        assertThat(pedido.folio).isEqualTo("W9")
        assertThat(pedido.necesitaImprimir).isTrue()
        assertThat(pedido.productos.single().cantidad).isEqualTo(2)
        assertThat(pedido.productos.single().extras.single().nombre).isEqualTo("Avena")
        assertThat(pedido.marca).isEqualTo(MarcaDeCierre.NO_LO_RECOGIO)
        // Sin pedido en la respuesta: falla (nunca un pedido vacío que se imprima).
        assertThat(repo.leerPedido("v1", "co9").isFailure).isTrue()
    }

    @Test
    fun `Ruling 36 un 409 ORDER_STATE_CHANGED trae el estado real y su marca de cierre`() = runTest {
        val noLoRecogio = "Este pedido se cerró como «No lo recogió» al terminar el día: no se marca entregado. No se aplicó nada."
        server.enqueue(
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
                """{"success":false,"code":"ORDER_STATE_CHANGED","status":"COMPLETED","notPickedUpAt":"2026-11-21T10:00:05.000Z","error":"$noLoRecogio"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
                """{"success":false,"code":"ORDER_STATE_CHANGED","status":"READY","error":"El pedido ya cambió de estado."}""",
            ),
        )

        val marcado = repo.entregado("v1", "co9").exceptionOrNull() as PedidoYaCambio
        val sinMarca = repo.aceptar("v1", "co9", abrirPagadoEnLinea = true).exceptionOrNull() as PedidoYaCambio

        assertThat(marcado.estado).isEqualTo("COMPLETED")
        assertThat(marcado.marca).isEqualTo(MarcaDeCierre.NO_LO_RECOGIO)
        assertThat(marcado.message).isEqualTo(noLoRecogio)
        assertThat(sinMarca.estado).isEqualTo("READY")
        assertThat(sinMarca.marca).isNull()
        assertThat(sinMarca.cerradoSinEntregar).isFalse()
    }

    @Test
    fun `Ruling 71 ORDER_CLOSED_NOT_DELIVERED se lee como un cierre marcado, con o sin marcas en el cuerpo`() = runTest {
        val devuelto = "Este pedido se devolvió: no se marca entregado. No se aplicó nada."
        server.enqueue(
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
                """{"success":false,"code":"ORDER_CLOSED_NOT_DELIVERED","status":"COMPLETED","refundRequestedAt":"2026-11-21T10:00:00.000Z","refundedAt":"2026-11-21T10:00:05.000Z","error":"$devuelto"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
                """{"success":false,"code":"ORDER_CLOSED_NOT_DELIVERED","status":"COMPLETED","error":"$devuelto"}""",
            ),
        )

        val conMarca = repo.entregado("v1", "co9").exceptionOrNull() as PedidoYaCambio
        val sinMarca = repo.listo("v1", "co9").exceptionOrNull() as PedidoYaCambio

        assertThat(conMarca.estado).isEqualTo("COMPLETED")
        assertThat(conMarca.marca).isEqualTo(MarcaDeCierre.DEVUELTO)
        assertThat(conMarca.message).isEqualTo(devuelto)
        assertThat(conMarca.cerradoSinEntregar).isTrue()
        // Aun sin marcas en el cuerpo, ese código nunca es «hecho».
        assertThat(sinMarca.marca).isNull()
        assertThat(sinMarca.cerradoSinEntregar).isTrue()
        assertThat(sinMarca.message).isEqualTo(devuelto)
    }

    // endregion

    // region Se prepara al llegar (guardados)

    private fun cuerpoConGuardados(guardados: String, counts: String = """"counts":{"toPay":0,"toDeliver":0,"alLlegar":1}""", extra: String = "") =
        """{"success":true,"data":{"serverTime":"2026-12-04T18:30:00.000Z","showTile":false,"pollSeconds":30,$counts,"toPay":[],"toDeliver":[],
          "alLlegar":$guardados$extra}}"""

    private val guardadoBueno = """{"guardadoId":"g1","folio":"W4K7","customerName":"Ana","total":84.5,
        "lines":[{"name":"Café americano","quantity":2,"note":null,"modifiers":[{"name":"Leche","quantity":1}]}],
        "valeHasta":"2026-12-05T18:00:00.000Z","abrimos":null,"createdAt":"2026-12-04T03:00:00.000Z","desenlace":null}"""

    @Test
    fun `cabeceraAlLlegarEnCadaLectura`() = runTest {
        repeat(5) { server.enqueue(json(respuesta)) }

        repo.listar("v1", puedeCobrar = true).getOrThrow()
        repo.listar("v1", puedeCobrar = false).getOrThrow()
        repo.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1").getOrThrow()
        repo.cargarMasAlLlegar("v1", "c2").getOrThrow()
        repo.cargarMasAlLlegar("v1", "c2", q = "ana").getOrThrow()

        repeat(5) { assertThat(server.takeRequest().getHeader("x-online-orders-al-llegar")).isEqualTo("1") }
    }

    @Test
    fun `cargarMasAlLlegar pide la seccion alLlegar con cursor y busqueda`() = runTest {
        server.enqueue(json(respuesta))
        server.enqueue(json(respuesta))

        repo.cargarMasAlLlegar("v1", cursor = "c2", q = "ana").getOrThrow()
        repo.cargarMasAlLlegar("v1", cursor = null).getOrThrow()

        val con = server.takeRequest().requestUrl!!
        assertThat(con.queryParameter("section")).isEqualTo("alLlegar")
        assertThat(con.queryParameter("cursor")).isEqualTo("c2")
        assertThat(con.queryParameter("q")).isEqualTo("ana")
        val sin = server.takeRequest().requestUrl!!
        assertThat(sin.queryParameter("section")).isEqualTo("alLlegar")
        assertThat(sin.queryParameter("cursor")).isNull()
        assertThat(sin.queryParameter("q")).isNull()
    }

    @Test
    fun `leeLaSeccionAlLlegar`() = runTest {
        server.enqueue(
            json(
                cuerpoConGuardados(
                    "[$guardadoBueno]",
                    counts = """"counts":{"toPay":0,"toDeliver":0,"alLlegar":3,"alLlegarCoincidencias":1}""",
                    extra = ""","nextCursors":{"toPay":null,"toDeliver":null,"alLlegar":"cur9"}""",
                ),
            ),
        )

        val pagina = repo.listar("v1", puedeCobrar = true).getOrThrow()

        val g = pagina.alLlegar.single()
        assertThat(g.guardadoId).isEqualTo("g1")
        assertThat(g.folio).isEqualTo("W4K7")
        assertThat(g.nombre).isEqualTo("Ana")
        assertThat(g.total).isEqualTo(BigDecimal("84.50"))
        assertThat(g.productos.single().nombre).isEqualTo("Café americano")
        assertThat(g.productos.single().cantidad).isEqualTo(2)
        assertThat(g.productos.single().extras.single().nombre).isEqualTo("Leche")
        assertThat(g.valeHasta?.toString()).isEqualTo("2026-12-05T18:00:00Z")
        assertThat(g.abrimos).isNull()
        assertThat(g.creadoEn?.toString()).isEqualTo("2026-12-04T03:00:00Z")
        assertThat(g.desenlace).isNull()
        assertThat(pagina.conteo.alLlegar).isEqualTo(3)
        assertThat(pagina.conteo.alLlegarCoincidencias).isEqualTo(1)
        assertThat(pagina.siguienteAlLlegar).isEqualTo("cur9")
    }

    @Test
    fun `listaSinAlLlegarEsSeccionVacia`() = runTest {
        server.enqueue(json(respuesta))
        server.enqueue(json("""{"success":true,"data":{"showTile":true,"counts":{"toPay":0,"toDeliver":0},"toPay":[],"toDeliver":[],"alLlegar":null}}"""))

        val viejo = repo.listar("v1", puedeCobrar = true).getOrThrow()
        val nulo = repo.listar("v1", puedeCobrar = true).getOrThrow()

        for (p in listOf(viejo, nulo)) {
            assertThat(p.alLlegar).isEmpty()
            assertThat(p.conteo.alLlegar).isEqualTo(0)
            assertThat(p.conteo.alLlegarCoincidencias).isNull()
            assertThat(p.siguienteAlLlegar).isNull()
        }
    }

    @Test
    fun `guardadoRaroSeDescartaSinTumbarLaLista`() = runTest {
        val sinId = """{"guardadoId":null,"folio":"X1","total":10,"lines":[]}"""
        val sinFolio = """{"guardadoId":"g2","folio":null,"total":10,"lines":[]}"""
        val desenlaceNuevo = """{"guardadoId":"g3","folio":"X3","total":10,"lines":[],"desenlace":"OTRO"}"""
        val totalRaro = """{"guardadoId":"g4","folio":"X4","total":"mucho","lines":[]}"""
        val vencido = """{"guardadoId":"g5","folio":"X5","total":10,"lines":[],"desenlace":"VENCIDO"}"""
        val cancelado = """{"guardadoId":"g6","folio":"X6","total":10,"lines":[],"desenlace":"CANCELADO"}"""
        server.enqueue(json(cuerpoConGuardados("[null,$sinId,$sinFolio,$desenlaceNuevo,$totalRaro,$guardadoBueno,$vencido,$cancelado]")))

        val pagina = repo.listar("v1", puedeCobrar = true).getOrThrow()

        assertThat(pagina.alLlegar.map { it.guardadoId }).containsExactly("g1", "g5", "g6").inOrder()
        assertThat(pagina.alLlegar.map { it.desenlace })
            .containsExactly(null, DesenlaceDeGuardado.VENCIDO, DesenlaceDeGuardado.CANCELADO).inOrder()
    }

    @Test
    fun `nombresNulosNoTumbanLaTarjeta`() = runTest {
        val g = """{"guardadoId":"g1","folio":"W4K7","customerName":null,"total":20,
            "lines":[{"name":null,"quantity":1,"modifiers":[]},
                     {"name":"Pan","quantity":1,"modifiers":[{"name":null,"quantity":1},{"name":"Miel","quantity":1}]}]}"""
        server.enqueue(json(cuerpoConGuardados("[$g]")))

        val tarjeta = repo.listar("v1", puedeCobrar = false).getOrThrow().alLlegar.single()

        assertThat(tarjeta.nombre).isNull()
        assertThat(tarjeta.productos[0].nombre).isEqualTo(TextosPorPagar.PRODUCTO_NO_DISPONIBLE)
        assertThat(tarjeta.productos[1].extras.map { it.nombre }).containsExactly("Miel")
    }

    private fun yaLlegoJson(data: String) = json("""{"success":true,"data":$data}""")

    @Test
    fun `yaLlegoOkAbreCobro`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1","folio":"W4K7"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1","folio":"W4K7","pagado":true}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"OK","folio":"W4K7"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1"}"""))

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7"))
        val pedida = server.takeRequest()
        assertThat(pedida.method).isEqualTo("POST")
        assertThat(pedida.requestUrl!!.encodedPath).isEqualTo("/api/v1/tpv/venues/v1/online-orders/guardados/g1/ya-llego")
        assertThat(pedida.body.readUtf8()).isEqualTo("{}")
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Entregar("o1", "W4K7", enCero = true))
        // Un OK sin cuenta o sin folio nunca invita a cobrar como venta nueva.
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
    }

    @Test
    fun `yaLlegoRepetido`() = runTest {
        fun ya(estado: String?, orderId: String? = "o1") = yaLlegoJson(
            """{"outcome":"YA_LLEGO",${orderId?.let { """"orderId":"$it",""" } ?: ""}"folio":"W4K7"${estado?.let { ""","estadoFolio":"$it"""" } ?: ""}}""",
        )
        listOf(ya("POR_PAGAR"), ya("POR_ENTREGAR"), ya("ENTREGADO"), ya("CANCELADO"), ya("POR_PAGAR", orderId = null), ya(null), ya("NUEVO"))
            .forEach { server.enqueue(it) }

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7"))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Entregar("o1", "W4K7", enCero = false))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.YaEntregado)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SeCancelo)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
    }

    @Test
    fun `desenlacesSinOrden`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"CANCELADO"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"VENCIDO"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"PRODUCTO_NO_DISPONIBLE"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"PRODUCTO_NO_DISPONIBLE","productos":[]}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"PRODUCTO_NO_DISPONIBLE","productos":["Café americano","Pan"]}"""))

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SeCancelo)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Vencido)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.NoDisponible(emptyList()))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.NoDisponible(emptyList()))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.NoDisponible(listOf("Café americano", "Pan")))
    }

    @Test
    fun `cambioDeTotalLeeAntesAhoraYQuitar`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"CAMBIO_DE_TOTAL","antes":"84.00","ahora":"90.00","quitar":["PUNTOS"]}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"CAMBIO_DE_TOTAL","antes":"84.00","ahora":"90.00","quitar":[],"motivo":"FICHA_INACTIVA"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"CAMBIO_DE_TOTAL","antes":"84.00"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"CAMBIO_DE_TOTAL","ahora":"90.00"}"""))

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.CambioDeTotal("84.00", "90.00", listOf("PUNTOS"), false))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.CambioDeTotal("84.00", "90.00", emptyList(), true))
        // Sin antes o ahora no hay qué aceptar: nunca se inventa un total.
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
    }

    @Test
    fun `reenvioConTotalAceptado`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1","folio":"W4K7"}"""))

        repo.yaLlego("v1", "g1", totalAceptado = "90.00", quitar = listOf("PUNTOS"))

        assertThat(server.takeRequest().body.readUtf8()).isEqualTo("""{"totalAceptado":"90.00","quitarBeneficios":["PUNTOS"]}""")
    }

    @Test
    fun `outcomeDesconocido`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"OTRO"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"NO_SE_PUEDE_CONVERTIR","motivo":"PLAN_NUEVO"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"NO_SE_PUEDE_CONVERTIR"}"""))
        server.enqueue(yaLlegoJson("""{"outcome":null}"""))

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.NoSePuede)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.NoSePuede)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
    }

    @Test
    fun `guardadoNoEncontrado`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"success":false,"code":"GUARDADO_NOT_FOUND"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"success":false,"code":"GUARDADO_NOT_FOUND"}"""))

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.YaNoEsta)
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.YA_NO_ESTA)
    }

    @Test
    fun `yaLlegoConTiempoAgotadoEsSinRespuesta`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setResponseCode(503).setBody("bad gateway"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("no es json"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""{"success":true}"""))

        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinRespuesta)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinRespuesta)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinRespuesta)
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinRespuesta)
    }

    @Test
    fun `cuatrocientosTresRealEsSinPermiso`() = runTest {
        fun prohibido(extra: String) = MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
            .setBody("""{"error":"Forbidden","message":"Permission 'orders:update' required","required":"orders:update","userRole":"CASHIER"$extra}""")
        server.enqueue(prohibido(""))
        server.enqueue(prohibido(",\"overridable\":false"))
        server.enqueue(
            MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"error":"Forbidden","message":"Permission 'payments:create' required","required":"payments:create","overridable":true}"""),
        )
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json").setBody("""{"success":false,"message":"Cuerpo inválido","error":"Bad Request"}"""))

        // Sólo `overridable: true` dice que el negocio tiene prendido el PIN de gerente.
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinPermiso(conPin = false))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinPermiso(conPin = false))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinPermiso(conPin = true))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.SinPermiso(conPin = false))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Rechazo("Cuerpo inválido"))
    }

    @Test
    fun `cancelarGuardadoTabla`() = runTest {
        listOf("CANCELADO", "CANCELADO_POR_CLIENTA", "YA_LLEGO", "VENCIDO", "OTRO").forEach { server.enqueue(yaLlegoJson("""{"outcome":"$it"}""")) }
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(
            MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"error":"Forbidden","message":"Permission 'orders:cancel-unpaid' required","required":"orders:cancel-unpaid"}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"error":"Forbidden","required":"orders:cancel-unpaid","overridable":true}"""),
        )
        server.enqueue(MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json").setBody("""{"message":"no"}"""))

        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.CANCELADO)
        val pedida = server.takeRequest()
        assertThat(pedida.method).isEqualTo("POST")
        assertThat(pedida.requestUrl!!.encodedPath).isEqualTo("/api/v1/tpv/venues/v1/online-orders/guardados/g1/cancel")
        assertThat(pedida.body.readUtf8()).isEqualTo("{}")
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.CANCELADO_POR_CLIENTA)
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.YA_LLEGO)
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.VENCIDO)
        // Un desenlace que esta versión no conoce no se da por cancelado: se pide revisar.
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.SIN_RESPUESTA)
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.SIN_RESPUESTA)
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.SIN_PERMISO(conPin = false))
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.SIN_PERMISO(conPin = true))
        assertThat(repo.cancelarGuardado("v1", "g1")).isEqualTo(ResultadoCancelarGuardado.RECHAZO)
    }

    @Test
    fun `hayAlLlegarMiraLaListaYElConteo`() {
        assertThat(hayAlLlegar(EstadoDeFolios())).isFalse()
        assertThat(hayAlLlegar(EstadoDeFolios(counts = ConteoDeFolios(alLlegar = 2)))).isTrue()
        val g = Guardado("g1", "W4K7", null, BigDecimal("10.00"), emptyList(), null, null, null, DesenlaceDeGuardado.VENCIDO)
        assertThat(hayAlLlegar(EstadoDeFolios(alLlegar = listOf(g)))).isTrue()
    }

    // endregion

    // region hz:be9ff982:D1: en «Se prepara al llegar», los que la clienta ya pagó con tarjeta en línea

    private fun pagadoJson(orderId: String, pagado: String, folio: String = "W4K7", desenlace: String = "null") =
        """{"clave":"p:$orderId","guardadoId":null,"orderId":"$orderId","pagado":$pagado,"vencido":${desenlace != "null"},"folio":"$folio",
           "customerName":"Ana","total":84,"lines":[{"name":"Latte","quantity":1}],"valeHasta":"2026-12-24T20:00:00.000Z","abrimos":null,
           "createdAt":"2026-12-24T10:00:00.000Z","desenlace":$desenlace}"""

    @Test
    fun `un pagado trae su cuenta y uno que el banco no confirma nunca dice pagado`() = runTest {
        val guardadoDeHoy = guardadoBueno.dropLast(1) + ""","clave":"g:g1","orderId":null,"pagado":false,"vencido":false}"""
        server.enqueue(
            json(
                cuerpoConGuardados(
                    listOf(
                        guardadoDeHoy, pagadoJson("o1", "true"), pagadoJson("o2", "false"), pagadoJson("o3", "null"), pagadoJson("o4", """{"raro":1}"""),
                        pagadoJson("o5", "true", desenlace = "\"VENCIDO\""),
                    ).joinToString(",", "[", "]"),
                ),
            ),
        )

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow().alLlegar

        // El mismo folio en varios renglones: cada uno sigue siendo el suyo por su clave.
        assertThat(lista.map { it.clave }).containsExactly("g:g1", "p:o1", "p:o2", "p:o3", "p:o4", "p:o5").inOrder()
        assertThat(lista.map { it.orderId }).containsExactly(null, "o1", "o2", "o3", "o4", "o5").inOrder()
        assertThat(lista.map { it.guardadoId }).containsExactly("g1", null, null, null, null, null).inOrder()
        assertThat(lista.map { it.pagado }).containsExactly(false, true, false, false, false, true).inOrder()
        assertThat(lista.map { it.desenlace }).containsExactly(null, null, null, null, null, DesenlaceDeGuardado.VENCIDO).inOrder()
        assertThat(lista[1].total).isEqualTo(BigDecimal("84.00"))
        assertThat(lista[1].productos.map { it.nombre }).containsExactly("Latte")
    }

    @Test
    fun `con un SERVIDOR viejo los guardados llegan como siempre`() = runTest {
        server.enqueue(json(cuerpoConGuardados("[$guardadoBueno]")))
        val g = repo.listar("v1", puedeCobrar = true).getOrThrow().alLlegar.single()
        assertThat(listOf(g.clave, g.guardadoId, g.orderId, g.pagado)).containsExactly("g:g1", "g1", null, false).inOrder()
    }

    /** La fila de la tabla: lo que contesta el SERVIDOR y lo que hace la terminal. Ninguna deja cobrar. */
    @Test
    fun `Ya llego de un pagado nunca abre el cobro, conteste lo que conteste`() = runTest {
        fun r(outcome: String, extra: String = "") = """{"outcome":"$outcome","orderId":"o1","folio":"W4K7"$extra}"""
        fun ya(estado: String, pagado: Boolean = true) = r("YA_LLEGO", ""","pagado":$pagado,"estadoFolio":"$estado"""")
        val entregar = ResultadoYaLlego.Entregar("o1", "W4K7", enCero = false)
        val tabla = listOf(
            r("OK", ""","pagado":true,"estadoFolio":"POR_ENTREGAR"""") to entregar,
            r("OK", ""","pagado":true,"estadoFolio":"POR_ENTREGAR","aplicadoAqui":true""") to entregar,
            ya("POR_ENTREGAR") to entregar,
            ya("ENTREGADO") to ResultadoYaLlego.YaEntregado,
            ya("CANCELADO") to ResultadoYaLlego.SeCancelo,
            r("VENCIDO_PAGADO", ""","pagado":true""") to ResultadoYaLlego.VencidoPagado,
            r("CONFIRMANDO_PAGO", ""","pagado":false""") to ResultadoYaLlego.ConfirmandoPago,
            r("CANCELADO") to ResultadoYaLlego.SeCancelo,
            // Lo que en un guardado abriría el cobro, aquí es «no sé cómo quedó».
            ya("POR_PAGAR", pagado = false) to ResultadoYaLlego.Desconocido,
            r("YA_LLEGO", ""","pagado":true,"estadoFolio":"POR_PAGAR","aplicadoAqui":true""") to ResultadoYaLlego.Desconocido,
            r("OK") to ResultadoYaLlego.Desconocido,
            r("OK", ""","pagado":false""") to ResultadoYaLlego.Desconocido,
            // Sin el cargo confirmado no se manda a entregar.
            ya("POR_ENTREGAR", pagado = false) to ResultadoYaLlego.Desconocido,
            r("CAMBIO_DE_TOTAL", ""","antes":"84.00","ahora":"90.00"""") to ResultadoYaLlego.Desconocido,
            r("OTRO") to ResultadoYaLlego.Desconocido,
        )
        for ((data, esperado) in tabla) {
            server.enqueue(yaLlegoJson(data))
            assertWithMessage(data).that(repo.yaLlegoPagado("v1", "o1")).isEqualTo(esperado)
        }
    }

    @Test
    fun `Ya llego de un pagado va por su cuenta y con el PIN si lo hay`() = runTest {
        repeat(2) { server.enqueue(yaLlegoJson("""{"outcome":"CANCELADO"}""")) }

        repo.yaLlegoPagado("v1", "o1")
        repo.yaLlegoPagado("v1", "o1", autorizacion = "tok")

        val (sinPin, conPin) = List(2) { server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS) }
        assertThat(sinPin?.method).isEqualTo("POST")
        assertThat(sinPin?.path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/o1/ya-llego")
        assertThat(sinPin?.body?.readUtf8()).isEqualTo("{}")
        assertThat(conPin?.body?.readUtf8()).isEqualTo("""{"autorizacion":"tok"}""")
    }

    @Test
    fun `Ya llego de un pagado que el SERVIDOR rechaza dice por que y sin respuesta no inventa nada`() = runTest {
        fun error(codigo: Int, cuerpo: String) = MockResponse().setResponseCode(codigo).setHeader("Content-Type", "application/json").setBody(cuerpo)
        val cambio = "La cuenta de este pedido cambió y le falta un pago. Pídele al gerente que la revise en el panel."
        val tabla = listOf(
            error(409, """{"success":false,"message":"$cambio","code":"PAYMENT_REQUIRED"}""") to ResultadoYaLlego.FaltaUnPago(cambio),
            error(404, """{"success":false,"message":"No encontramos ese pedido.","code":"ORDER_NOT_FOUND"}""") to ResultadoYaLlego.YaNoEsta,
            error(403, """{"error":"Forbidden","message":"Permission 'orders:update' required"}""") to ResultadoYaLlego.SinPermiso(conPin = false),
            error(403, """{"error":"Forbidden","required":"orders:update","overridable":true}""") to ResultadoYaLlego.SinPermiso(conPin = true),
            noSirve("La autorización ya no sirve para este pedido. Pide el PIN otra vez.") to
                ResultadoYaLlego.NoSirveElPin("La autorización ya no sirve para este pedido. Pide el PIN otra vez."),
            error(400, """{"success":false,"message":"Cuerpo inválido"}""") to ResultadoYaLlego.Rechazo("Cuerpo inválido"),
            error(503, "bad gateway") to ResultadoYaLlego.SinRespuesta,
            json("""{"success":true}""") to ResultadoYaLlego.SinRespuesta,
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START) to ResultadoYaLlego.SinRespuesta,
        )
        for ((respuesta, esperado) in tabla) {
            server.enqueue(respuesta)
            assertWithMessage(esperado.toString()).that(repo.yaLlegoPagado("v1", "o1")).isEqualTo(esperado)
        }
    }

    // endregion

    // region Permisos 4d-2 (hz:a3cf9914:D28): el PIN del gerente atado al folio y la acción

    private fun noSirve(texto: String) = MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
        .setBody("""{"success":false,"message":"$texto","code":"AUTORIZACION_NO_SIRVE"}""")

    @Test
    fun `listoEntregadoYCancelarMandanLaAutorizacionSoloSiHay`() = runTest {
        // Lo que contesta el SERVIDOR (siempre JSON): sin `aplicadoAqui`, cualquier estado es la respuesta de hoy.
        repeat(4) { server.enqueue(json("""{"success":true,"data":{"status":"READY"}}""")) }
        repo.listo("v1", "co1").getOrThrow()
        assertThat(server.takeRequest().body.readUtf8()).isEqualTo("{}")
        repo.listo("v1", "co1", autorizacion = "tok-1").getOrThrow()
        assertThat(server.takeRequest().body.readUtf8()).isEqualTo("""{"autorizacion":"tok-1"}""")
        repo.entregado("v1", "co1", autorizacion = "tok-2").getOrThrow()
        assertThat(server.takeRequest().body.readUtf8()).isEqualTo("""{"autorizacion":"tok-2"}""")
        repo.cancelar("v1", "co1", autorizacion = "tok-3").getOrThrow()
        val cancelar = server.takeRequest()
        assertThat(cancelar.path).isEqualTo("/api/v1/tpv/venues/v1/online-orders/co1/cancel")
        assertThat(cancelar.body.readUtf8()).isEqualTo("""{"autorizacion":"tok-3"}""")
    }

    @Test
    fun `autorizacionQueNoSirveTraeElTextoDelServidor`() = runTest {
        server.enqueue(noSirve("La autorización ya no sirve para este pedido. Pide el PIN otra vez."))
        val e = repo.listo("v1", "co1", autorizacion = "tok").exceptionOrNull() as BackendHttpException
        assertThat(e.statusCode).isEqualTo(403)
        assertThat(e.errorCode).isEqualTo("AUTORIZACION_NO_SIRVE")
        assertThat(e.message).isEqualTo("La autorización ya no sirve para este pedido. Pide el PIN otra vez.")
    }

    @Test
    fun `yaLlegoYCancelarPedidoConPin`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1","folio":"W4K7"}"""))
        server.enqueue(noSirve("El gerente que autorizó ya no puede autorizar esto. Pide el PIN a otro."))
        server.enqueue(yaLlegoJson("""{"outcome":"CANCELADO"}"""))
        server.enqueue(noSirve("La autorización ya no sirve para este pedido. Pide el PIN otra vez."))

        assertThat(repo.yaLlego("v1", "g1", "90.00", listOf("PUNTOS"), autorizacion = "tok-y")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7"))
        assertThat(server.takeRequest().body.readUtf8())
            .isEqualTo("""{"totalAceptado":"90.00","quitarBeneficios":["PUNTOS"],"autorizacion":"tok-y"}""")
        assertThat(repo.yaLlego("v1", "g1", autorizacion = "tok-y"))
            .isEqualTo(ResultadoYaLlego.NoSirveElPin("El gerente que autorizó ya no puede autorizar esto. Pide el PIN a otro."))
        server.takeRequest()
        assertThat(repo.cancelarGuardado("v1", "g1", autorizacion = "tok-c")).isEqualTo(ResultadoCancelarGuardado.CANCELADO)
        assertThat(server.takeRequest().body.readUtf8()).isEqualTo("""{"autorizacion":"tok-c"}""")
        // Codex código r1 #5: el texto del SERVIDOR llega a la cajera (p. ej. «Pide el PIN a otro»), no uno genérico.
        assertThat(repo.cancelarGuardado("v1", "g1", autorizacion = "tok-c"))
            .isEqualTo(ResultadoCancelarGuardado.NoSirveElPin("La autorización ya no sirve para este pedido. Pide el PIN otra vez."))
    }

    /** Codex código r1 #1: con el PIN de un gerente, el SERVIDOR dice si ESTA sesión puede cobrar; sin el campo, no se sabe (null). */
    @Test
    fun `yaLlegoLeePuedeCobrar`() = runTest {
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1","folio":"W4K7","pagado":false,"puedeCobrar":false}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"YA_LLEGO","orderId":"o1","folio":"W4K7","estadoFolio":"POR_PAGAR","puedeCobrar":true}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"OK","orderId":"o1","folio":"W4K7"}"""))

        assertThat(repo.yaLlego("v1", "g1", autorizacion = "t")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = false))
        assertThat(repo.yaLlego("v1", "g1", autorizacion = "t")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = true))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = null))
    }

    /**
     * Codex código r1 #2: el reenvío con el MISMO PIN que ya se había aplicado (`aplicadoAqui`) con el folio en OTRO estado (otra caja
     * lo entregó o lo canceló después) no es «hecho»: es que ya cambió. Con el estado de la acción, sí.
     */
    @Test
    fun `reenvioAplicadoConElFolioEnOtroEstadoEsYaCambio`() = runTest {
        server.enqueue(json("""{"success":true,"data":{"status":"COMPLETED","aplicadoAqui":true}}"""))
        server.enqueue(json("""{"success":true,"data":{"status":"READY","aplicadoAqui":true}}"""))
        server.enqueue(json("""{"success":true,"data":{"status":"READY"}}"""))
        server.enqueue(json("""{"success":true,"data":{"status":"COMPLETED","aplicadoAqui":true}}"""))

        val cambio = repo.listo("v1", "co1", autorizacion = "tok").exceptionOrNull() as PedidoYaCambio
        assertThat(cambio.estado).isEqualTo("COMPLETED")
        assertThat(repo.listo("v1", "co1", autorizacion = "tok").isSuccess).isTrue()
        assertThat(repo.listo("v1", "co1").isSuccess).isTrue()
        assertThat(repo.cancelar("v1", "co1", autorizacion = "tok").exceptionOrNull()).isInstanceOf(PedidoYaCambio::class.java)
    }

    /** Codex plan r3 (contrato): el reenvío con el mismo PIN contesta OK + aplicadoAqui con el estado de HOY del folio; manda estadoFolio. */
    @Test
    fun `yaLlegoReenviadoConElMismoPinDecidePorEstadoFolio`() = runTest {
        fun reenvio(estado: String, pagado: Boolean) = yaLlegoJson(
            """{"outcome":"OK","orderId":"o1","folio":"W4K7","pagado":$pagado,"estadoFolio":"$estado","aplicadoAqui":true}""",
        )
        server.enqueue(reenvio("POR_PAGAR", false))
        server.enqueue(reenvio("POR_ENTREGAR", true))
        server.enqueue(reenvio("ENTREGADO", true))
        server.enqueue(reenvio("CANCELADO", false))

        assertThat(repo.yaLlego("v1", "g1", autorizacion = "tok")).isEqualTo(ResultadoYaLlego.Cobrar("o1", "W4K7"))
        // Nunca «no hay nada por cobrar» (enCero): otra caja lo cobró.
        assertThat(repo.yaLlego("v1", "g1", autorizacion = "tok")).isEqualTo(ResultadoYaLlego.Entregar("o1", "W4K7", enCero = false))
        assertThat(repo.yaLlego("v1", "g1", autorizacion = "tok")).isEqualTo(ResultadoYaLlego.YaEntregado)
        assertThat(repo.yaLlego("v1", "g1", autorizacion = "tok")).isEqualTo(ResultadoYaLlego.SeCancelo)
    }

    // endregion

    // region hz:a5bfc2b4:D1 — un pedido para cuando termine la clase (se paga al llegar y el SERVIDOR lo suelta a su hora)

    private val hora = Instant.parse("2026-12-24T15:00:00Z")
    private val sale = Instant.parse("2026-12-24T14:45:00Z")

    private fun folioJson(extra: String) = """{"orderId":"cord1","orderNumber":"W7K3P","status":"ACCEPTED","total":84,"remaining":0,"items":[]$extra}"""

    private fun listaJson(porPagar: String = "", porEntregar: String = "", extra: String = "") = json(
        """{"success":true,"data":{"showTile":true,"counts":{"toPay":1,"toDeliver":1},"toPay":[$porPagar],"toDeliver":[$porEntregar]$extra}}""",
    )

    @Test
    fun `la salida se lee en Por pagar, en Por entregar, en un guardado y por su propio camino`() = runTest {
        val deSalida = ""","esDeSalida":true,"salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga"}"""
        val espera = ""","esDeSalida":true,"salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga","sale":"2026-12-24T14:45:00.000Z"}"""
        val guardado = guardadoBueno.dropLast(1) + ""","salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga"}}"""
        server.enqueue(listaJson(porPagar = folioJson(deSalida), porEntregar = folioJson(deSalida)))
        server.enqueue(json(cuerpoConGuardados("[$guardado]")))
        server.enqueue(json("""{"success":true,"data":${folioJson(espera)}}"""))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()
        for (f in lista.porPagar + lista.porEntregar) {
            assertThat(f.esDeSalida).isTrue()
            assertThat(f.salida).isEqualTo(Salida(hora, "Yoga"))
        }
        assertThat(repo.listar("v1", puedeCobrar = true).getOrThrow().alLlegar.single().salida).isEqualTo(Salida(hora, "Yoga"))
        // Sólo el que espera, ya pagado, trae a qué hora se prepara solo.
        assertThat(repo.leerPedido("v1", "cord1").getOrThrow().salida).isEqualTo(Salida(hora, "Yoga", sale))
    }

    @Test
    fun `uno por pagar dice a que hora se prepararia y eso no es que espere`() = runTest {
        fun salida(prepararA: String) =
            ""","esDeSalida":true,"salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga","prepararA":"$prepararA"}"""
        server.enqueue(listaJson(porPagar = folioJson(salida("2026-12-24T14:45:00.000Z")), porEntregar = folioJson(salida("al rato"))))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

        assertThat(lista.porPagar.single().salida).isEqualTo(Salida(hora, "Yoga", sale = null, prepararA = sale))
        assertThat(lista.porEntregar.single().salida).isEqualTo(Salida(hora, "Yoga"))
    }

    @Test
    fun `con la clase cancelada llega esDeSalida sin salida y sigue siendo de salida`() = runTest {
        server.enqueue(listaJson(porPagar = folioJson(""","esDeSalida":true""")))

        val f = repo.listar("v1", puedeCobrar = true).getOrThrow().porPagar.single()

        assertThat(f.esDeSalida).isTrue()
        assertThat(f.salida).isNull()
    }

    @Test
    fun `un folio y un guardado sin salida quedan como hoy`() = runTest {
        server.enqueue(json(respuesta))
        server.enqueue(json(cuerpoConGuardados("[$guardadoBueno]")))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

        assertThat((lista.porPagar + lista.porEntregar).map { it.esDeSalida }.distinct()).containsExactly(false)
        assertThat((lista.porPagar + lista.porEntregar).mapNotNull { it.salida }).isEmpty()
        assertThat(repo.listar("v1", puedeCobrar = true).getOrThrow().alLlegar.single().salida).isNull()
    }

    /** Regla 4: una hora ilegible, o una salida con otra forma, se queda como sin salida; el renglón no se esconde ni truena la lista. */
    @Test
    fun `una salida que no se entiende se queda como sin salida y el renglon sigue`() = runTest {
        val raras = listOf(
            """{"hora":"mañana a las 9","clase":"Yoga"}""", """{"clase":"Yoga"}""", """{"hora":null}""", """{"hora":{"x":1}}""",
            """{"hora":["2026-12-24T15:00:00.000Z"]}""", """"2026-12-24T15:00:00.000Z"""", "[]", "7", "true", "null",
        )
        val folios = raras.mapIndexed { i, s -> """{"orderId":"c$i","orderNumber":"W$i","total":1,"remaining":1,"items":[],"esDeSalida":true,"salida":$s}""" }
        val guardados = raras.mapIndexed { i, s -> """{"guardadoId":"g$i","folio":"G$i","total":1,"lines":[],"salida":$s}""" }
        server.enqueue(listaJson(porPagar = folios.joinToString()))
        server.enqueue(json(cuerpoConGuardados(guardados.toString())))

        val porPagar = repo.listar("v1", puedeCobrar = true).getOrThrow().porPagar
        val alLlegar = repo.listar("v1", puedeCobrar = true).getOrThrow().alLlegar

        assertThat(porPagar).hasSize(raras.size)
        assertThat(alLlegar).hasSize(raras.size)
        assertThat(porPagar.mapNotNull { it.salida }).isEmpty()
        assertThat(alLlegar.mapNotNull { it.salida }).isEmpty()
    }

    @Test
    fun `un esDeSalida que no se entiende se queda como sin el y no tumba la lista`() = runTest {
        val raros = listOf("1", "\"si\"", "{}", "[true]", "null")
        val folios = (raros + "true").mapIndexed { i, v -> """{"orderId":"c$i","orderNumber":"W$i","total":1,"remaining":1,"items":[],"esDeSalida":$v}""" }
        server.enqueue(listaJson(porPagar = folios.joinToString(), porEntregar = folios.joinToString()))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

        val esperado = raros.map { false } + true
        assertThat(lista.porPagar.map { it.esDeSalida }).isEqualTo(esperado)
        assertThat(lista.porEntregar.map { it.esDeSalida }).isEqualTo(esperado)
    }

    @Test
    fun `una clase en blanco o un sale ilegible no tiran la hora de la salida`() = runTest {
        server.enqueue(json("""{"success":true,"data":${folioJson(""","esDeSalida":true,"salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"  ","sale":"luego"}""")}}"""))
        server.enqueue(json("""{"success":true,"data":${folioJson(""","esDeSalida":true,"salida":{"hora":"2026-12-24T15:00:00.000Z","clase":null,"sale":5}""")}}"""))

        repeat(2) { assertThat(repo.leerPedido("v1", "cord1").getOrThrow().salida).isEqualTo(Salida(hora, null, null)) }
    }

    @Test
    fun `Ya llego que queda esperando su salida no manda a cobrar ni a entregar`() = runTest {
        val salida = """"salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga","sale":"2026-12-24T14:45:00.000Z"}"""
        val cuenta = """"orderId":"o1","folio":"W4K7","pagado":true,"estadoFolio":"EN_ESPERA""""
        server.enqueue(yaLlegoJson("""{"outcome":"YA_LLEGO",$cuenta,$salida}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"OK",$cuenta,$salida,"aplicadoAqui":true}"""))
        // Un OK sin `aplicadoAqui` tampoco es «no hay nada por cobrar: entrégalo» si el SERVIDOR dice que espera.
        server.enqueue(yaLlegoJson("""{"outcome":"OK",$cuenta,$salida}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"YA_LLEGO",$cuenta,"salida":{"hora":"pronto"}}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"YA_LLEGO","estadoFolio":"EN_ESPERA",$salida}"""))

        repeat(3) {
            assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.EnEspera("o1", "W4K7", Salida(hora, "Yoga", sale)))
        }
        // Con la hora ilegible sigue siendo «en espera», sin decir cuándo.
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.EnEspera("o1", "W4K7", null))
        assertThat(repo.yaLlego("v1", "g1")).isEqualTo(ResultadoYaLlego.Desconocido)
    }

    /** Con ella esta terminal despierta a su hora: ausente o ilegible es «nada espera», y la lista se lee igual. */
    @Test
    fun `lee a que hora sale lo mas proximo que espera y una que no se entiende no tumba la lista`() = runTest {
        val raras = listOf("null", "\"\"", "\"pronto\"", "1766587500000", "true", "{}", "[\"2026-12-24T14:45:00.000Z\"]")
        val casos = listOf(""","proximaSalida":"2026-12-24T14:45:00.000Z"""" to sale, "" to null) + raras.map { ""","proximaSalida":$it""" to null }
        for ((campo, esperada) in casos) {
            server.enqueue(listaJson(porPagar = folioJson(""), extra = campo))

            val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

            assertWithMessage(campo).that(lista.proximaSalida).isEqualTo(esperada)
            assertThat(lista.porPagar).hasSize(1)
        }
    }

    /**
     * Con ellas la tienda empieza a ofrecer pedidos para la salida y, con la caja apagada, pagar con tarjeta (hz:be9ff982:D1): van en TODA
     * lectura de la lista y en nada más.
     */
    @Test
    fun `toda lectura de la lista dice que esta caja entiende los pedidos de salida y los pagados al llegar`() = runTest {
        repeat(4) { server.enqueue(json(respuesta)) }
        server.enqueue(json("""{"success":true,"data":${folioJson("")}}"""))
        server.enqueue(yaLlegoJson("""{"outcome":"VENCIDO"}"""))
        repeat(2) { server.enqueue(json("""{"success":true,"data":{"status":"ACCEPTED"}}""")) }

        repo.listar("v1", puedeCobrar = true, avisaTarjetas = true)
        repo.listar("v1", puedeCobrar = false)
        repo.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1")
        repo.cargarMasAlLlegar("v1", "c2")
        repo.leerPedido("v1", "cord1")
        repo.yaLlego("v1", "g1")
        repo.aceptar("v1", "cord1")
        repo.prepararYa("v1", "cord1")

        val peticiones = List(8) { server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS) }
        for (cabecera in listOf("x-online-orders-salida", "x-online-orders-pagados-al-llegar")) {
            assertWithMessage(cabecera).that(peticiones.map { it?.getHeader(cabecera) })
                .containsExactly("1", "1", "1", "1", null, null, null, null).inOrder()
        }
    }

    private val espera =
        ""","esDeSalida":true,"note":"Clase cancelada · sin azúcar","salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga","sale":"2026-12-24T14:45:00.000Z"}"""

    private fun conConteo(conteo: String, vararg porEntregar: String) = json(
        """{"success":true,"data":{"showTile":true,"counts":{"toPay":0$conteo},"toPay":[],"toDeliver":[${porEntregar.joinToString()}]}}""",
    )

    @Test
    fun `los que esperan su hora vienen en Por entregar con su nota y su conteo`() = runTest {
        server.enqueue(conConteo(""","toDeliver":120,"enEspera":100""", folioJson(""), folioJson(espera)))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

        assertThat(lista.porEntregar.map { it.esperaSuHora }).containsExactly(false, true).inOrder()
        assertThat(lista.porEntregar.last().salida).isEqualTo(Salida(hora, "Yoga", sale))
        assertThat(lista.porEntregar.last().nota).isEqualTo("Clase cancelada · sin azúcar")
        assertThat(lista.conteo.porEntregar).isEqualTo(120)
        assertThat(lista.conteo.enEspera).isEqualTo(100)
        assertThat(lista.conteo.yaTocaEntregar).isEqualTo(20)
    }

    @Test
    fun `sin el conteo de los que esperan o ilegible se cuentan los de la pagina`() = runTest {
        val casos = listOf(
            ""","toDeliver":5""" to 1, ""","toDeliver":5,"enEspera":null""" to 1, ""","toDeliver":5,"enEspera":"dos"""" to 1,
            ""","toDeliver":5,"enEspera":{}""" to 1, ""","toDeliver":5,"enEspera":[2]""" to 1, ""","toDeliver":5,"enEspera":true""" to 1,
            ""","toDeliver":5,"enEspera":2""" to 2, ""","toDeliver":5,"enEspera":"2"""" to 2, ""","toDeliver":5,"enEspera":0""" to 0,
            // Nunca más de los que hay, ni menos que cero.
            ""","toDeliver":3,"enEspera":99""" to 3, ""","toDeliver":5,"enEspera":-4""" to 0, ""","toDeliver":-1""" to 0, "" to 1,
        )
        val leidos = casos.map { (conteo, _) ->
            server.enqueue(conConteo(conteo, folioJson(""), folioJson(espera)))
            conteo to repo.listar("v1", puedeCobrar = true).getOrThrow().conteo.enEspera
        }
        assertThat(leidos).isEqualTo(casos)
    }

    /** Sigue entre las que esperan los segundos que tarda el SERVIDOR en cerrarla, ya sin hora de salir. */
    @Test
    fun `la que se devolvio mientras esperaba llega sin hora de salir y sigue contando`() = runTest {
        val devuelta = ""","esDeSalida":true,"refundedAt":"2026-12-24T13:00:00.000Z","salida":{"hora":"2026-12-24T15:00:00.000Z","clase":"Yoga"}"""
        server.enqueue(conConteo(""","toDeliver":2""", folioJson(""), folioJson(devuelta)))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

        val f = lista.porEntregar.last()
        assertThat(f.esperaSuHora).isTrue()
        assertThat(f.salida).isEqualTo(Salida(hora, "Yoga", null))
        assertThat(f.marca).isEqualTo(MarcaDeCierre.DEVUELTO)
        assertThat(lista.conteo.enEspera).isEqualTo(1)
        assertThat(lista.conteo.yaTocaEntregar).isEqualTo(1)
    }

    @Test
    fun `con un SERVIDOR viejo nadie espera y los numeros son los de hoy`() = runTest {
        server.enqueue(json(respuesta))

        val lista = repo.listar("v1", puedeCobrar = true).getOrThrow()

        assertThat(lista.porEntregar.filter { it.esperaSuHora }).isEmpty()
        assertThat(lista.conteo.enEspera).isEqualTo(0)
        assertThat(lista.conteo.yaTocaEntregar).isEqualTo(1)
    }

    @Test
    fun `Preparar ya manda su ruta y el PIN solo si lo hay`() = runTest {
        repeat(2) { server.enqueue(json("""{"success":true,"data":{"status":"ACCEPTED"}}""")) }

        assertThat(repo.prepararYa("v1", "cord1").isSuccess).isTrue()
        assertThat(repo.prepararYa("v1", "cord1", "tok").isSuccess).isTrue()

        val (sinPin, conPin) = List(2) { server.takeRequest() }
        assertThat("${sinPin.method} ${sinPin.path}").isEqualTo("POST /api/v1/tpv/venues/v1/online-orders/cord1/preparar-ya")
        assertThat(sinPin.body.readUtf8()).isEqualTo("{}")
        assertThat(conPin.body.readUtf8()).isEqualTo("""{"autorizacion":"tok"}""")
    }

    private fun conflicto(extra: String, codigo: String = "ORDER_STATE_CHANGED") = MockResponse().setResponseCode(409)
        .setHeader("Content-Type", "application/json").setBody("""{"success":false,"code":"$codigo","error":"El pedido ya cambió."$extra}""")

    /** Otra caja, o su propia hora, ya lo mandó: lo que la cajera quería ya pasó. */
    @Test
    fun `Preparar ya de uno que ya se habia mandado es hecho`() = runTest {
        val respuestas = listOf(
            conflicto(""","status":"ACCEPTED""""), conflicto(""),
            json("""{"success":true,"data":{"status":"ACCEPTED","aplicadoAqui":true}}"""), json("""{"success":true,"data":{}}"""),
        )
        val hecho = respuestas.map { server.enqueue(it); repo.prepararYa("v1", "cord1").isSuccess }
        assertThat(hecho).containsExactly(true, true, true, true)
    }

    @Test
    fun `Preparar ya de uno que siguio a otro estado no es hecho`() = runTest {
        for (estado in listOf("READY", "COMPLETED", "CANCELLED_BY_STAFF")) {
            for (r in listOf(conflicto(""","status":"$estado""""), json("""{"success":true,"data":{"status":"$estado","aplicadoAqui":true}}"""))) {
                server.enqueue(r)
                val e = repo.prepararYa("v1", "cord1").exceptionOrNull() as PedidoYaCambio
                assertThat(e.estado to e.cerradoSinEntregar).isEqualTo(estado to false)
            }
        }
    }

    @Test
    fun `Preparar ya de una devuelta no es hecho y dice su marca`() = runTest {
        val casos = listOf(
            json("""{"success":true,"data":{"status":"COMPLETED","refundedAt":"2026-12-24T13:00:00.000Z"}}""") to MarcaDeCierre.DEVUELTO,
            conflicto(""","status":"ACCEPTED","refundRequestedAt":"2026-12-24T13:00:00.000Z"""") to MarcaDeCierre.DEVOLVIENDO,
            conflicto(""","status":"COMPLETED","notPickedUpAt":"2026-12-24T13:00:00.000Z"""", "ORDER_CLOSED_NOT_DELIVERED") to MarcaDeCierre.NO_LO_RECOGIO,
        )
        val textos = casos.map { (r, marca) ->
            server.enqueue(r)
            val e = repo.prepararYa("v1", "cord1").exceptionOrNull() as PedidoYaCambio
            assertThat(e.marca to e.cerradoSinEntregar).isEqualTo(marca to true)
            e.message
        }
        // Un 2xx no trae qué decir: el texto es de la caja. Con error, el del SERVIDOR.
        assertThat(textos)
            .containsExactly("Reembolsado: este pedido ya no se prepara.", "El pedido ya cambió.", "El pedido ya cambió.").inOrder()
    }

    // endregion
}
