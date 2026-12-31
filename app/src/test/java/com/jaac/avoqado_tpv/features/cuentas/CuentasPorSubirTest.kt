package com.jaac.avoqado_tpv.features.cuentas

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.MalformedJsonException
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.interceptors.RespuestaAjenaException
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.checkout.data.CarritoEnCurso
import com.jaac.avoqado_tpv.features.checkout.data.DiscoLleno
import com.jaac.avoqado_tpv.features.checkout.diezMenos
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir.Estado
import com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorSubir
import com.jaac.avoqado_tpv.features.cuentas.data.Regreso
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.payment.data.api.CerrarLlaveRequest
import com.jaac.avoqado_tpv.features.payment.data.api.PagoDeVentaGuardadaRequest
import com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.RequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.EOFException
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:ec8ddb18:D3 (DINERO). «Pagar después» sin respuesta: la venta vive en UN solo lugar del aparato y sube con la misma llave. El disco es el
 * real de Android (Robolectric); una instancia nueva es la app que murió y se volvió a abrir.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CuentasPorSubirTest {

    private val contexto = ApplicationProvider.getApplicationContext<Application>()
    private var venue: String? = "v1"
    private var token: String? = "t"
    private val sesion = mockk<SecureStorage> {
        every { getVenueId() } answers { venue }
        every { getToken() } answers { token }
    }
    private val servidor = Servidor()

    /** Lo que contesta el SERVIDOR y todo lo que le llegó. */
    private class Servidor : VentaGuardadaApi {
        var crear: suspend (JsonObject) -> Response<JsonObject> = { error("no se esperaba una subida") }
        var cerrar: suspend (String, CerrarLlaveRequest) -> Response<JsonObject> = { _, _ -> error("no se esperaba cerrar la llave") }
        val subidas = mutableListOf<JsonObject>()
        val cerradas = mutableListOf<Pair<String, CerrarLlaveRequest>>()

        override suspend fun crearOrden(venueId: String, cuerpo: RequestBody): Response<JsonObject> {
            val json = JsonParser.parseString(Buffer().also(cuerpo::writeTo).readUtf8()).asJsonObject
            subidas += json
            return crear(json)
        }

        override suspend fun cerrarLlave(venueId: String, llave: String, cuerpo: CerrarLlaveRequest): Response<JsonObject> {
            cerradas += llave to cuerpo
            return cerrar(llave, cuerpo)
        }

        override suspend fun pagar(venueId: String, orderId: String, cuerpo: PagoDeVentaGuardadaRequest): Response<JsonObject> = error("un fiado no se paga aquí")
    }

    private val cart = CartState(
        items = listOf(
            CartItem(id = "i-0", type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 5000, quantity = 2, catalogAt = "2026-12-28T10:00:00.000Z"),
        ),
        manualDiscountFixedCents = 1000, manualDiscountReason = "Cliente frecuente", selectedStaffId = "beto", selectedStaffName = "Beto",
    )
    private val ana = Customer("c-1", "Ana", "López", null, "5550000000", 0, 0, BigDecimal.ZERO, null)

    @Before fun antes() {
        limpiar()
        PaymentSyncScheduler.tomarSubidaSinRespuesta()
    }

    @After fun limpiar() {
        disco(contexto).edit().clear().commit()
    }

    private fun disco(c: Context) = c.getSharedPreferences(CarritoEnCurso.PREFS_NAME, Context.MODE_PRIVATE)
    private fun abrir(c: Context = contexto) = CuentasPorSubir(c, servidor, sesion)
    private suspend fun aMedias(venueId: String = "v1") = CarritoEnCurso(contexto).leerGuardado(venueId)
    private suspend fun CuentasPorSubir.fiar(llave: String = "k1", subeSola: Boolean = true, venueId: String = "v1") =
        guardarCuenta(venueId, llave, cart, ana, subeSola)

    private fun CuentasPorSubir.una(): CuentaPorSubir = cuentasPorSubir.value.single()

    private fun si(json: String) = Response.success(JsonParser.parseString(json).asJsonObject)
    private fun no(codigo: Int, json: String = "{}") = Response.error<JsonObject>(codigo, json.toResponseBody())
    private fun orden(total: String = "90", extra: String = "") =
        si("""{"success":true,"order":{"id":"o1","total":$total,"status":"CONFIRMED","paymentStatus":"PENDING"$extra}}""")

    // ── Un solo lugar ───────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `P1 al confirmar, la venta pasa del carrito a la cuenta en una sola escritura`() = runTest {
        CarritoEnCurso(contexto).guardar("v1", "k1", cart, ana)

        assertThat(abrir().fiar()).isTrue()

        assertThat(aMedias()).isNull()
        val cuenta = abrir().una() // la app murió y volvió
        assertThat(cuenta.llave).isEqualTo("k1")
        assertThat(cuenta.nombre).isEqualTo("Ana López")
        assertThat(cuenta.totalCents).isEqualTo(9000)
        assertThat(cuenta.estado).isEqualTo(Estado.POR_SUBIR)
        assertThat(cuenta.carrito.aCarrito()).isEqualTo(cart)
    }

    @Test fun `P1 si el disco no acepta la escritura, la venta sigue en el carrito y no hay cuenta que subir`() = runTest {
        CarritoEnCurso(contexto).guardar("v1", "k1", cart, ana)
        val lleno = DiscoLleno(contexto)
        val cuentas = abrir(lleno)

        assertThat(cuentas.fiar()).isFalse()

        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
        assertThat(aMedias()?.llave).isEqualTo("k1")
    }

    @Test fun `P1 el SERVIDOR dijo que no, vuelve a ser el carrito con SU llave, y nunca encima de otra venta`() = runTest {
        val cuentas = abrir()
        cuentas.fiar()
        assertThat(cuentas.cuentaAlCarrito("k1")).isTrue()
        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
        assertThat(aMedias()?.llave).isEqualTo("k1")
        assertThat(aMedias()?.cliente?.id).isEqualTo("c-1")

        // Con otro precio vuelve ya corregida, sin una segunda escritura que pueda faltar (Codex código r2 #3).
        CarritoEnCurso(contexto).borrar("v1", "k1")
        cuentas.fiar("k3")
        val corregida = cart.copy(items = cart.items.map { it.copy(unitPriceCents = 4000) })
        assertThat(cuentas.cuentaAlCarrito("k3", corregida)).isTrue()
        assertThat(aMedias()?.cart).isEqualTo(corregida)
        assertThat(aMedias()?.cliente?.id).isEqualTo("c-1")

        cuentas.fiar("k2")
        CarritoEnCurso(contexto).guardar("v1", "otra", cart, null)
        assertThat(cuentas.cuentaAlCarrito("k2")).isFalse()
        assertThat(cuentas.una().llave).isEqualTo("k2")
        assertThat(aMedias()?.llave).isEqualTo("otra")
    }

    // ── La subida ───────────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `P1 sube con la misma llave, a nombre de quien vendió y con lo que vio la clienta, y sale del aparato`() = runTest {
        servidor.crear = { orden() }
        val cuentas = abrir()
        cuentas.fiar()

        cuentas.subir()

        val pedido = servidor.subidas.single()
        assertThat(pedido["externalId"].asString).isEqualTo("k1")
        assertThat(pedido["paymentMethod"].asString).isEqualTo("PAY_LATER")
        assertThat(pedido["isOfflineReplay"].asBoolean).isTrue()
        assertThat(pedido["staffId"].asString).isEqualTo("beto")
        assertThat(pedido["customerId"].asString).isEqualTo("c-1")
        assertThat(pedido["discount"].asInt).isEqualTo(1000)
        assertThat(pedido.has("shiftIdDeLaVenta")).isFalse()
        assertThat(pedido["items"].asJsonArray.single().asJsonObject["displayedUnitPrice"].asInt).isEqualTo(5000)
        assertThat(abrir().cuentasPorSubir.value).isEmpty()
    }

    @Test fun `P1 con cupón o PIN no se manda otra vez, se pregunta por su llave`() = runTest {
        val cuentas = abrir()
        cuentas.fiar(subeSola = false)
        servidor.cerrar = { _, _ -> si("""{"success":true,"released":false,"order":{"id":"o1","total":90,"status":"PENDING","paymentStatus":"PENDING"}}""") }
        cuentas.subir()
        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
        assertThat(servidor.cerradas).containsExactly("k1" to CerrarLlaveRequest("c-1", payLater = true))

        cuentas.fiar("k2", subeSola = false)
        servidor.cerrar = { _, _ -> si("""{"success":true,"released":true}""") }
        cuentas.subir()
        assertThat(cuentas.una().estado).isEqualTo(Estado.CERRADA)
        assertThat(cuentas.una().motivo).isEqualTo("No se alcanzó a guardar.")
        assertThat(servidor.subidas).isEmpty()
    }

    @Test fun `P1 la cuenta que ya existía se revisa - importe, clienta y si la cancelaron`() = runTest {
        val casos = listOf(
            orden(total = "90.01") to null,
            orden(extra = ""","paymentStatus":"PAID"""") to null, // ya la cobraron en otro aparato: no hay nada que avisar
            orden(total = "80") to (Estado.REVISAR to "Se guardó por $80.00, no por $90.00. Revísala en el panel."),
            orden(extra = ""","otherCustomer":{"name":"Eva Ruiz","orderNumber":"7"}""") to
                (Estado.REVISAR to "Se guardó, pero en el panel está a nombre de Eva Ruiz. Revísala ahí."),
            si("""{"order":{"id":"o1","total":90,"status":"CANCELLED","paymentStatus":"PENDING"}}""") to
                (Estado.CERRADA to "Aparece cancelada en el panel. Si todavía te la deben, regrésala a «Cobrar»."),
            // Codex código r1 #7: otra caja ya la cobró con $10 de propina.
            orden(total = "100", extra = ""","saleTotal":90,"payLater":true""") to null,
            // #1: el SERVIDOR cancela la que se junta, pero su deuda vive en la otra. Nunca vuelve a «Cobrar».
            si("""{"order":{"id":"o1","total":0,"saleTotal":0,"status":"CANCELLED","paymentStatus":"PENDING","juntadaCon":{"orderId":"o2","orderNumber":"ORD-000012"}}}""") to
                (Estado.REVISAR to "Se juntó con la cuenta 000012: su importe ya va ahí."),
            // #5: nació «para cobrar» y ya tenía un abono: no quedó como fiado. Si ya está pagada, no hay nada que avisar.
            si("""{"order":{"id":"o1","total":90,"saleTotal":90,"payLater":false,"status":"CONFIRMED","paymentStatus":"PARTIAL"}}""") to
                (Estado.REVISAR to "Ya tiene un cobro en otro aparato y no quedó en esta lista. Revísala en el panel."),
            si("""{"order":{"id":"o1","total":90,"saleTotal":90,"payLater":false,"status":"COMPLETED","paymentStatus":"PAID"}}""") to null,
        )
        for ((respuesta, esperado) in casos) {
            limpiar()
            val cuentas = abrir()
            cuentas.fiar()
            servidor.crear = { respuesta }
            cuentas.subir()
            assertThat(cuentas.cuentasPorSubir.value.singleOrNull()?.let { it.estado to it.motivo }).isEqualTo(esperado)
        }
    }

    /** Codex código r3 #4: al contestar en Cobrar también se compara, con el mismo centavo de tolerancia. */
    @Test fun `P1 confirmada por el mismo importe sale del aparato y por otro se queda para revisarse`() = runTest {
        val cuentas = abrir()
        for (total in listOf("90", "90.01", "89.99")) {
            cuentas.fiar()
            assertThat(cuentas.confirmarCuenta("k1", BigDecimal(total))).isNull()
            assertThat(cuentas.cuentasPorSubir.value).isEmpty()
        }
        cuentas.fiar()
        val motivo = "Se guardó por $100.00, no por $90.00. Revísala en el panel."
        assertThat(cuentas.confirmarCuenta("k1", BigDecimal("100.00"))).isEqualTo(motivo)
        assertThat(abrir().una().let { it.estado to it.motivo }).isEqualTo(Estado.REVISAR to motivo)
        cuentas.subir() // la deuda ya está en el SERVIDOR: no se vuelve a mandar
        assertThat(servidor.subidas).isEmpty()
        assertThat(cuentas.confirmarCuenta("no está", BigDecimal.TEN)).isNull()
    }

    @Test fun `P1 sin respuesta se queda, corta la pasada y pide otra cuando el SERVIDOR conteste`() = runTest {
        servidor.crear = { throw IOException("timeout") }
        val cuentas = abrir()
        cuentas.fiar("k1")
        cuentas.fiar("k2")

        cuentas.subir()

        assertThat(servidor.subidas).hasSize(1)
        assertThat(cuentas.cuentasPorSubir.value.map { it.estado }).containsExactly(Estado.POR_SUBIR, Estado.POR_SUBIR)
        assertThat(PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()
    }

    @Test fun `P1 la más vieja que siempre da 504 no atora a las demás`() = runTest {
        for (codigo in listOf<() -> Response<JsonObject>>({ no(504) }, { no(522) }, { throw RespuestaAjenaException(404) },
            // Codex código r2 #5: un 200 con el JSON roto o a medias.
            { throw MalformedJsonException("x") }, { throw EOFException("End of input") })) {
            limpiar()
            servidor.crear = { if (it["externalId"].asString == "k1") codigo() else orden() }
            val cuentas = abrir()
            cuentas.fiar("k1")
            cuentas.fiar("k2")
            cuentas.fiar("k3")

            cuentas.subir()

            assertThat(cuentas.una().llave).isEqualTo("k1")
            assertThat(cuentas.una().estado).isEqualTo(Estado.POR_SUBIR)
            assertThat(PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()
        }
    }

    @Test fun `P1 cada respuesta deja la cuenta donde le toca`() = runTest {
        val sinCambio = Estado.POR_SUBIR to null
        val casos = listOf(
            no(500) to sinCambio, no(408) to sinCambio, no(426) to sinCambio, no(429) to sinCambio, si("{}") to sinCambio,
            no(409, """{"code":"CONFLICT"}""") to sinCambio,
            no(409, """{"code":"IDEMPOTENCY_KEY_REUSED","message":"Key reused"}""") to (Estado.RECHAZADA to "El sistema no la aceptó."),
            no(409, """{"code":"ORDER_KEY_RELEASED"}""") to (Estado.CERRADA to "No se alcanzó a guardar."),
            no(403) to (Estado.POR_SUBIR to "El puesto de quien usa la terminal no puede guardarla. Se sube sola cuando entre alguien con permiso."),
            no(400, """{"code":"PRODUCT_NOT_FOUND","message":"Products not found: p-1"}""") to
                (Estado.RECHAZADA to "Un producto de esta venta ya no existe."),
            no(404, """{"message":"Customer not found"}""") to (Estado.RECHAZADA to "El cliente ya no está en el sistema."),
            no(400, """{"message":"El peso está fuera de rango"}""") to (Estado.RECHAZADA to "El peso está fuera de rango"),
            no(422, "<html>") to (Estado.RECHAZADA to "El sistema no la aceptó."),
        )
        for ((respuesta, esperado) in casos) {
            limpiar()
            val cuentas = abrir()
            cuentas.fiar()
            servidor.crear = { respuesta }
            cuentas.subir()
            assertThat(cuentas.una().let { it.estado to it.motivo }).isEqualTo(esperado)
        }
    }

    @Test fun `P1 sólo sube las de la sucursal de la sesión, con sesión, y ninguna que alguien esté mandando o que espere a una persona`() = runTest {
        servidor.crear = { orden() }
        val cuentas = abrir()
        cuentas.fiar("ajena", venueId = "v2")
        cuentas.fiar("en-curso")
        cuentas.reservarCuenta("en-curso")

        token = null
        cuentas.subir()
        token = "t"
        cuentas.subir()
        assertThat(servidor.subidas).isEmpty()

        cuentas.soltarCuenta("en-curso")
        cuentas.subir()
        assertThat(servidor.subidas.map { it["externalId"].asString }).containsExactly("en-curso")

        servidor.crear = { no(400) }
        cuentas.fiar("rechazada")
        repeat(2) { cuentas.subir() }
        assertThat(servidor.subidas.map { it["externalId"].asString }).containsExactly("en-curso", "rechazada")
    }

    @Test fun `P1 dos pasadas a la vez mandan la cuenta una sola vez`() = runTest {
        val contesta = CompletableDeferred<Unit>()
        servidor.crear = { contesta.await(); orden() }
        val cuentas = abrir()
        cuentas.fiar()
        val una = launch { cuentas.subir() }
        val otra = launch { cuentas.subir() }
        testScheduler.runCurrent()
        contesta.complete(Unit)
        una.join()
        otra.join()
        assertThat(servidor.subidas).hasSize(1)
        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
    }

    @Test fun `con la sesión vencida corta sin tocar la cuenta`() = runTest {
        servidor.crear = { no(401) }
        val cuentas = abrir()
        cuentas.fiar("k1")
        cuentas.fiar("k2")
        cuentas.subir()
        assertThat(servidor.subidas).hasSize(1)
        assertThat(cuentas.cuentasPorSubir.value.map { it.estado to it.motivo }.distinct()).containsExactly(Estado.POR_SUBIR to null)
    }

    // ── «Regresar a Cobrar» ─────────────────────────────────────────────────────────────────────────────────────────────────────

    private suspend fun rechazada(): CuentasPorSubir = abrir().also {
        it.fiar()
        servidor.crear = { no(400) }
        it.subir()
    }

    @Test fun `P1 regresa a Cobrar con otra llave sólo después de cerrar la suya`() = runTest {
        val cuentas = rechazada()
        servidor.cerrar = { _, _ -> si("""{"released":true}""") }

        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.LISTO)

        assertThat(servidor.cerradas.map { it.first }).containsExactly("k1")
        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
        val carrito = aMedias()!!
        assertThat(carrito.llave).isNotEqualTo("k1")
        assertThat(carrito.cart).isEqualTo(cart)
        assertThat(carrito.cliente?.id).isEqualTo("c-1")
        assertThat(System.currentTimeMillis() - carrito.guardadoEn!!).isLessThan(60_000L)
    }

    @Test fun `P1 la que regresó no caduca, aunque se vuelva a intentar, hasta que se cobre o se vacíe`() = runTest {
        val cuentas = rechazada()
        servidor.cerrar = { _, _ -> si("""{"released":true}""") }
        cuentas.regresarACobrar("k1")
        assertThat(aMedias()!!.vieneDeCuenta).isTrue()

        val carritos = CarritoEnCurso(contexto)
        // Le cambió la cantidad y tocó «Cobrar», y no contestó nadie.
        carritos.guardar("v1", "k9", cart, ana, anterior = aMedias()!!.llave)
        assertThat(aMedias()!!.vieneDeCuenta).isTrue()

        // Otra venta no lo hereda, ni aunque el disco no haya aceptado quitar la de antes (Codex código r2 #2).
        carritos.guardar("v1", "k10", cart, ana)
        assertThat(aMedias()!!.vieneDeCuenta).isFalse()
    }

    @Test fun `guarda de quién es, sin su teléfono ni su correo ni el PIN del gerente`() = runTest {
        val cuentas = abrir()
        cuentas.guardarCuenta("v1", "k1", cart.copy(autorizacionDelDescuento = "tok-secreto"), ana.copy(email = "ana@x.mx"), subeSola = false)
        val crudo = disco(contexto).getString("cuenta_k1", null)!!
        for (dato in listOf("tok-secreto", "ana@x.mx", "5550000000")) assertThat(crudo).doesNotContain(dato)
        assertThat(cuentas.una().nombre).isEqualTo("Ana López")

        cuentas.guardarCuenta("v1", "k2", cart, ana.copy(firstName = null, lastName = null), subeSola = true)
        assertThat(cuentas.cuentasPorSubir.value.first { it.llave == "k2" }.nombre).isEqualTo("5550000000")
    }

    @Test fun `P1 si la cuenta sí existía no regresa, sin internet no regresa, y nunca pisa otra venta a medias`() = runTest {
        val cuentas = rechazada()
        servidor.cerrar = { _, _ -> throw IOException("sin red") }
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.SIN_RED)
        servidor.cerrar = { _, _ -> no(500) }
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.NO_SE_PUDO)
        servidor.cerrar = { _, _ -> no(403) }
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.SIN_PERMISO)
        assertThat(cuentas.una().estado).isEqualTo(Estado.RECHAZADA)
        assertThat(aMedias()).isNull()

        CarritoEnCurso(contexto).guardar("v1", "otra", cart, null)
        servidor.cerradas.clear()
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.HAY_VENTA_A_MEDIAS)
        assertThat(servidor.cerradas).isEmpty()
        CarritoEnCurso(contexto).borrar("v1", "otra")

        servidor.cerrar = { _, _ -> si("""{"released":false,"order":{"id":"o1","total":90,"status":"PENDING"}}""") }
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.YA_ESTABA)
        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
        assertThat(aMedias()).isNull()
    }

    @Test fun `con la llave ya cerrada regresa sin internet`() = runTest {
        val cuentas = abrir()
        cuentas.fiar(subeSola = false)
        servidor.cerrar = { _, _ -> si("""{"released":true}""") }
        cuentas.subir()
        servidor.cerrar = { _, _ -> error("ya no se pregunta") }
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.LISTO)
    }

    @Test fun `P1 mientras alguien la está mandando no regresa`() = runTest {
        val contesta = CompletableDeferred<Unit>()
        servidor.crear = { contesta.await(); orden() }
        val cuentas = abrir()
        cuentas.fiar()
        val subida = launch(start = CoroutineStart.UNDISPATCHED) { cuentas.subir() }
        testScheduler.runCurrent()
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.NO_SE_PUDO)
        contesta.complete(Unit)
        subida.join()
        assertThat(servidor.cerradas).isEmpty()
    }

    // ── Lo que pregunta quien borra la terminal ─────────────────────────────────────────────────────────────────────────────────

    @Test fun `P1 cuenta lo que sólo vive aquí, también lo ilegible, y no lo que ya está en el SERVIDOR`() = runTest {
        assertThat(CuentasPorSubir.sinRegistrar(contexto)).isEqualTo(0)
        val cuentas = abrir()
        cuentas.fiar("k1")
        cuentas.fiar("k2", venueId = "v2")
        disco(contexto).edit().putString("cuenta_rota", "{").commit()
        CarritoEnCurso(contexto).guardar("v1", "a-medias", cart, null) // una venta a medias normal no detiene nada
        assertThat(CuentasPorSubir.sinRegistrar(contexto)).isEqualTo(3)
        assertThat(CuentasPorSubir.sinRegistrar(contexto, "v1")).isEqualTo(1) // la ilegible no se sabe de quién es
        assertThat(CuentasPorSubir.sinRegistrar(contexto, "v3")).isEqualTo(0)
        assertThat(CuentasPorSubir.porSubir(contexto, null)).isEqualTo(2)
        assertThat(abrir().cuentasPorSubir.value).hasSize(2)

        servidor.crear = { orden(total = "80") }
        cuentas.subir()
        assertThat(cuentas.cuentasPorSubir.value.first { it.llave == "k1" }.estado).isEqualTo(Estado.REVISAR)
        assertThat(CuentasPorSubir.sinRegistrar(contexto)).isEqualTo(2)
    }

    // ── El descuento que se puso solo (hz:2eb4740a:D13) ─────────────────────────────────────────────────────────────────────────

    @Test fun `P1 la cuenta con un descuento automatico sube con su firma y su total rebajado, aunque la app haya muerto`() = runTest {
        servidor.crear = { orden(total = "80") }
        val rebajada = CartState(items = cart.items.map { it.copy(automatico = horaFeliz) })
        abrir().guardarCuenta("v1", "k1", rebajada, ana, subeSola = true)

        val cuentas = abrir() // la app murió y volvió
        cuentas.subir()

        val pedido = servidor.subidas.single()
        assertThat(pedido.getAsJsonArray("items").single().asJsonObject["autoDiscount"].toString())
            .isEqualTo("""{"firma":"v1.firma","addedAt":"2026-12-29T18:00:00.000Z"}""")
        assertThat(pedido["subtotal"].asInt to pedido["total"].asInt).isEqualTo(10000 to 8000)
        assertThat(cuentas.cuentasPorSubir.value).isEmpty() // el SERVIDOR la guardó por lo mismo: no hay nada que revisar
    }

    /** hz:2eb4740a:D14 */
    @Test fun `P1 la cuenta con un descuento en pesos sube con su total rebajado, aunque la app haya muerto`() = runTest {
        servidor.crear = { orden(total = "80") }
        val rebajada = CartState(items = cart.items.map { it.copy(automatico = diezMenos) })
        abrir().guardarCuenta("v1", "k1", rebajada, ana, subeSola = true)

        val cuentas = abrir() // la app murió y volvió
        cuentas.subir()

        val pedido = servidor.subidas.single()
        assertThat(pedido.getAsJsonArray("items").single().asJsonObject["autoDiscount"].toString())
            .isEqualTo("""{"firma":"v1.firma","addedAt":"2026-12-29T18:00:00.000Z"}""")
        assertThat(pedido["subtotal"].asInt to pedido["total"].asInt).isEqualTo(10000 to 8000)
        assertThat(cuentas.cuentasPorSubir.value).isEmpty()
    }

    /** hz:2eb4740a:D14 · Lo guardado al tocar es lo que sube: con eso el SERVIDOR decide si después cambia el cliente. */
    @Test fun `P1 la cuenta sube con la hora de cada producto y lo que se le quito, aunque la app haya muerto`() = runTest {
        servidor.crear = { orden(total = "100") }
        val quitado = CartState(
            items = cart.items.map {
                it.copy(automatico = horaFeliz, automaticoQuitado = true, agregadoEn = "2026-12-29T18:00:00Z", automaticosQuitados = setOf("r-9"))
            },
        )
        abrir().guardarCuenta("v1", "k1", quitado, ana, subeSola = true)

        abrir().subir() // la app murió y volvió

        val renglon = servidor.subidas.single().getAsJsonArray("items").single().asJsonObject
        assertThat(renglon["addedAt"]?.asString).isEqualTo("2026-12-29T18:00:00Z")
        assertThat(renglon["removedAutoDiscounts"]?.toString()).isEqualTo("[\"r-9\",\"r-1\"]")
        assertThat(renglon.has("autoDiscount")).isFalse()
    }

    /** Codex código r2 #6: al volver a «Cobrar» seguía viviendo sólo aquí, pero ya nadie la contaba. */
    @Test fun `P1 la que regresó a Cobrar sigue contando hasta que se cobre o se vacíe`() = runTest {
        val cuentas = rechazada()
        servidor.cerrar = { _, _ -> si("""{"released":true}""") }
        assertThat(cuentas.regresarACobrar("k1")).isEqualTo(Regreso.LISTO)
        assertThat(CuentasPorSubir.sinRegistrar(contexto)).isEqualTo(1)
        assertThat(CuentasPorSubir.sinRegistrar(contexto, "v1")).isEqualTo(1)
        assertThat(CuentasPorSubir.sinRegistrar(contexto, "v2")).isEqualTo(0)
        assertThat(CuentasPorSubir.porSubir(contexto, "v1")).isEqualTo(0) // la retirada no la espera: no sube sola

        CarritoEnCurso(contexto).borrar("v1", aMedias()!!.llave)
        assertThat(CuentasPorSubir.sinRegistrar(contexto)).isEqualTo(0)
    }
}
