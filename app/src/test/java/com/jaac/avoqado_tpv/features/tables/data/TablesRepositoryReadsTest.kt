package com.jaac.avoqado_tpv.features.tables.data

import android.os.SystemClock
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.FloorElementsResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.TableOwnershipSettingsDto
import com.jaac.avoqado_tpv.features.tables.data.api.dto.TablesResponse
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.TableTimeColors
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * `TablesRepository.getTables`/`getFloorElements` (Plan C, Task 6) — las
 * lecturas puras que alimentan `TablesViewModel`. A diferencia de [addItems]
 * (Task 4), estas NUNCA se encolan — no reciben `SyncOutbox` en su camino, y
 * este test lo prueba con un mock ESTRICTO de [SyncOutbox] que nunca se
 * invoca (`TablesRepositoryOfflineTest` ya prueba la clasificación
 * retry/propagate para operaciones que SÍ se encolan).
 */
class TablesRepositoryReadsTest {

    private val api = mockk<TablesApiService>()
    private val outbox = mockk<SyncOutbox>() // nunca se toca en lecturas
    /** `tables:pay-any` — irrelevante para estos tests; el default niega el override. */
    private val permissions = mockk<PermissionsRepository>(relaxed = true)  // relaxed → hasPermission = false
    private val reglas = mockk<ReglasDeCaja>(relaxed = true)
    private val repo = TablesRepository(api, outbox, permissions, mockk(relaxed = true), reglas)

    private val venueId = "venue-1"

    /** hz:9a3fa1e1:D4: con el plano guardado manda quien usa la terminal ahora, con su última lista de permisos. */
    @Test
    fun D4_sin_servidor_la_mesa_es_de_quien_usa_la_terminal_ahora_y_conserva_sus_colores() {
        val rapidos = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60)
        val guardado = PlanoGuardado.Plano(venueId, emptyList(), emptyList(), mesasPorMesero = true, colores = rapidos)
        every { permissions.ultimaListaGuardada() } returns setOf("tables:pay-any")

        repo.usarElGuardado(guardado, staffId = "mesero-2")

        assertThat(repo.tiempoEnMesa.value.ajuste).isEqualTo(rapidos)
        val propiedad = repo.ownership.value
        assertThat(propiedad.isLockedForMe("mesero-1")).isTrue()
        assertThat(propiedad.isLockedForMe("mesero-2")).isFalse()
        assertThat(propiedad.isLockedForPayment("mesero-1")).isFalse()

        // Lo ya dicho se queda; al entrar un gerente, de quién es cada mesa se calcula otra vez.
        every { permissions.ultimaListaGuardada() } returns setOf("tables:manage-all")
        repo.usarElGuardado(guardado.copy(mesasPorMesero = false, colores = null), staffId = "mesero-2")
        assertThat(repo.ownership.value).isEqualTo(propiedad)
        assertThat(repo.tiempoEnMesa.value.ajuste).isEqualTo(rapidos)
        repo.usarElGuardado(guardado, staffId = "gerente")
        assertThat(repo.ownership.value.isLockedForMe("mesero-1")).isFalse()
    }

    /** hz:5930cb52:D1 (Codex r1, B2): el dueño le dio el permiso después de que abrió Mesas; sale y vuelve a entrar sin internet. */
    @Test
    fun D1_si_la_misma_persona_vuelve_a_entrar_Mesas_usa_su_lista_de_hoy() {
        val guardado = PlanoGuardado.Plano(venueId, emptyList(), emptyList(), mesasPorMesero = true, colores = null)
        every { permissions.ultimaListaGuardada() } returns setOf("orders:read")
        repo.usarElGuardado(guardado, staffId = "ana")
        assertThat(repo.ownership.value.isLockedForPayment("beto")).isTrue()

        every { permissions.ultimaListaGuardada() } returns setOf("orders:read", "tables:pay-any")
        every { permissions.vecesRepuesta } returns 1
        repo.usarElGuardado(guardado, staffId = "ana")

        assertThat(repo.ownership.value.isLockedForPayment("beto")).isFalse()
        assertThat(repo.ownership.value.isLockedForMe("beto")).isTrue()
    }

    /** PAX, 23-dic: el SERVIDOR manda los productos del más nuevo al más viejo; la ronda enviada salía al revés de como se tecleó. */
    @Test
    fun D4_los_productos_de_la_cuenta_salen_como_se_teclearon() = runTest {
        val ronda = "2026-12-23T07:30:46.612Z"
        val cuenta = OrderDetail(
            id = "o1",
            items = listOf(
                OrderDetailItem(id = "tercero", createdAt = "2026-12-23T07:41:02.100Z", sentToKitchenAt = "2026-12-23T07:41:02.110Z"),
                OrderDetailItem(id = "segundo", createdAt = "2026-12-23T07:30:46.604Z", sentToKitchenAt = ronda),
                OrderDetailItem(id = "primero", createdAt = "2026-12-23T07:30:46.598Z", sentToKitchenAt = ronda),
            ),
        )
        coEvery { api.getOrder(venueId, "o1") } returns Response.success(OrderDetailResponse(success = true, data = cuenta))

        val leida = repo.getOrder(venueId, "o1").getOrThrow()

        assertThat(leida.items.map { it.id }).containsExactly("primero", "segundo", "tercero").inOrder()
    }

    /**
     * PAX, 23-dic: la respuesta de «Enviar ronda» no trae `paidItemIds` ni otros campos, y Gson los deja en null. Acomodar sus productos
     * tronaba con la ronda ya en cocina: decía «No se pudo enviar la ronda» y la dejaba lista para mandarse otra vez.
     */
    @Test
    fun D4_una_respuesta_sin_todos_los_campos_se_lee_igual() = runTest {
        val respuesta = """{"success":true,"data":{"id":"o1","version":5,"items":[{"id":"b","createdAt":"2026-12-23T09:20:07.417Z"},{"id":"a","createdAt":"2026-12-23T09:20:07.406Z"}]}}"""
        coEvery { api.getOrder(venueId, "o1") } returns
            Response.success(com.google.gson.Gson().fromJson(respuesta, OrderDetailResponse::class.java))

        val leida = repo.getOrder(venueId, "o1").getOrThrow()

        assertThat(leida.items.map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(leida.version).isEqualTo(5)
    }

    // region — getTables

    @Test
    fun getTables_exito_regresa_la_lista_del_body() = runTest {
        val tables = listOf(DiningTable(id = "1", number = "5"))
        coEvery { api.getTables(venueId) } returns Response.success(TablesResponse(success = true, data = tables))

        val result = repo.getTables(venueId)

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo(tables)
    }

    @Test
    fun getTables_http_error_regresa_failure_con_el_codigo() = runTest {
        coEvery { api.getTables(venueId) } returns errorTablesResponse(403)

        val result = repo.getTables(venueId)

        assertThat(result.isFailure).isTrue()
        val error = result.exceptionOrNull()
        assertThat(error).isInstanceOf(BackendHttpException::class.java)
        assertThat((error as BackendHttpException).statusCode).isEqualTo(403)
    }

    @Test
    fun getTables_sin_red_regresa_failure_no_lanza() = runTest {
        coEvery { api.getTables(venueId) } throws IOException("sin red")

        val result = repo.getTables(venueId)

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(IOException::class.java)
    }

    @Test
    fun getTables_cancelacion_se_repropaga_no_se_traga() = runTest {
        coEvery { api.getTables(venueId) } throws CancellationException("cancelado")

        var propagated = false
        try {
            repo.getTables(venueId)
        } catch (e: CancellationException) {
            propagated = true
        }

        assertThat(propagated).isTrue()
    }

    // endregion

    // region — hz:d9cc7052:D2 (bloque 4): colores por tiempo

    private fun conColores(colores: TableTimeColors?, fecha: String? = null): Response<TablesResponse> {
        val cuerpo = TablesResponse(success = true, settings = TableOwnershipSettingsDto(tableTimeColors = colores))
        return if (fecha == null) Response.success(cuerpo) else Response.success(cuerpo, Headers.headersOf("Date", fecha))
    }

    @Test
    fun D2_guarda_los_minutos_que_puso_el_dueno() = runTest {
        val colores = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60)
        coEvery { api.getTables(venueId) } returns conColores(colores)

        repo.getTables(venueId)

        assertThat(repo.tiempoEnMesa.value.ajuste).isEqualTo(colores)
    }

    @Test
    fun D2_si_una_respuesta_no_trae_los_minutos_o_no_hay_red_se_quedan_los_ultimos() = runTest {
        val colores = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60)
        coEvery { api.getTables(venueId) } returns conColores(colores) andThen conColores(null) andThenThrows IOException("sin red")

        repeat(3) { repo.getTables(venueId) }

        assertThat(repo.tiempoEnMesa.value.ajuste).isEqualTo(colores)
    }

    @Test
    fun D2_un_servidor_viejo_no_pinta_por_tiempo() = runTest {
        coEvery { api.getTables(venueId) } returns conColores(null)

        repo.getTables(venueId)

        assertThat(repo.tiempoEnMesa.value.ajuste).isNull()
    }

    /** Una terminal con la hora corregida a mano (el horario de verano viejo de la PAX y la N86) no adelanta ni atrasa los colores. */
    @Test
    fun D2_la_hora_la_pone_el_servidor_y_no_el_reloj_de_la_terminal() = runTest {
        val horaDelServidor = Instant.now().plus(1, ChronoUnit.HOURS)
        val fecha = DateTimeFormatter.RFC_1123_DATE_TIME.format(horaDelServidor.atOffset(ZoneOffset.UTC))
        coEvery { api.getTables(venueId) } returns conColores(null, fecha)

        repo.getTables(venueId)

        assertThat(repo.tiempoEnMesa.value.horaMs().toDouble()).isWithin(5_000.0).of(horaDelServidor.toEpochMilli().toDouble())
    }

    /** Codex b4 r1 #1: con el plano abierto, el tiempo avanza con lo que lleva encendida la terminal; corregirle la hora no mueve las mesas. */
    @Test
    fun D2_cambiar_la_hora_de_la_terminal_con_el_plano_abierto_no_cambia_el_tiempo() = runTest {
        mockkStatic(SystemClock::class)
        try {
            val fecha = "Wed, 16 Dec 2026 19:00:00 GMT"
            every { SystemClock.elapsedRealtime() } returns 500_000L
            coEvery { api.getTables(venueId) } returns conColores(null, fecha)
            repo.getTables(venueId)

            every { SystemClock.elapsedRealtime() } returns 560_000L

            assertThat(repo.tiempoEnMesa.value.horaMs()).isEqualTo(Instant.parse("2026-12-16T19:01:00Z").toEpochMilli())
        } finally {
            unmockkStatic(SystemClock::class)
        }
    }

    /** Codex b4 r1 #2: el DUEÑO apaga los colores y una respuesta pedida ANTES llega al final: no los vuelve a prender. */
    @Test
    fun D2_una_respuesta_pedida_antes_que_llega_al_final_no_regresa_los_colores_viejos() = runTest {
        val viejos = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60)
        val apagados = TableTimeColors(enabled = false, orangeMinutes = 30, redMinutes = 60)
        val laPrimera = CompletableDeferred<Response<TablesResponse>>()
        coEvery { api.getTables(venueId) } coAnswers { laPrimera.await() } coAndThen { conColores(apagados) }

        val lenta = launch { repo.getTables(venueId) }
        runCurrent()
        repo.getTables(venueId)
        laPrimera.complete(conColores(viejos))
        lenta.join()

        assertThat(repo.tiempoEnMesa.value.ajuste).isEqualTo(apagados)
    }

    /** Codex b4 r2 #1: una respuesta más nueva que NO trae los minutos no descarta a la que sí los trae y viene en camino. */
    @Test
    fun D2_una_respuesta_sin_los_minutos_no_descarta_a_la_que_si_los_trae() = runTest {
        val viejos = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60)
        val apagados = TableTimeColors(enabled = false, orangeMinutes = 30, redMinutes = 60)
        val laSegunda = CompletableDeferred<Response<TablesResponse>>()
        coEvery { api.getTables(venueId) } returns conColores(viejos) coAndThen { laSegunda.await() } andThen conColores(null)
        repo.getTables(venueId)

        val lenta = launch { repo.getTables(venueId) }
        runCurrent()
        repo.getTables(venueId)
        laSegunda.complete(conColores(apagados))
        lenta.join()

        assertThat(repo.tiempoEnMesa.value.ajuste).isEqualTo(apagados)
    }

    /** Codex b4 r2 #3: la espera de la red sólo atrasa la hora de una respuesta; una que tardó 10 s no regresa una mesa de 45 a 44 minutos. */
    @Test
    fun D2_una_respuesta_lenta_no_regresa_el_tiempo() = runTest {
        mockkStatic(SystemClock::class)
        try {
            coEvery { api.getTables(venueId) } returns conColores(null, "Wed, 16 Dec 2026 19:00:00 GMT") andThen
                conColores(null, "Wed, 16 Dec 2026 19:00:05 GMT")
            every { SystemClock.elapsedRealtime() } returns 500_000L
            repo.getTables(venueId)

            every { SystemClock.elapsedRealtime() } returns 515_000L
            repo.getTables(venueId)

            assertThat(repo.tiempoEnMesa.value.horaMs()).isEqualTo(Instant.parse("2026-12-16T19:00:15Z").toEpochMilli())
        } finally {
            unmockkStatic(SystemClock::class)
        }
    }

    // endregion

    // region — getProducts

    /** hz:d5513640:D1: el DUEÑO apaga «Desayunos» y sus productos no salen en «Todos» ni en el buscador, igual que sin internet. */
    @Test
    fun D1_lo_de_una_categoria_apagada_no_sale_en_el_menu_y_sin_el_dato_se_queda() = runTest {
        val json = """{"data":[
            {"id":"p-cafe","name":"Café","price":45,"categoryId":"c-1","active":true,"category":{"id":"c-1","name":"Bebidas","active":true}},
            {"id":"p-chilaquiles","name":"Chilaquiles","price":120,"categoryId":"c-2","active":true,"category":{"id":"c-2","name":"Desayunos","active":false}},
            {"id":"p-sin-dato","name":"Pan","price":10,"categoryId":"c-3","active":true}]}"""
        coEvery { api.getProducts(venueId) } returns
            Response.success(com.google.gson.Gson().fromJson(json, com.jaac.avoqado_tpv.features.tables.data.api.dto.ProductsCatalogResponse::class.java))

        assertThat(repo.getProducts(venueId).getOrThrow().map { it.id }).containsExactly("p-cafe", "p-sin-dato").inOrder()
    }

    /** hz:nube0000:na9926fa: la hora de los precios viene en la raíz de la respuesta; cada producto la lleva para decirla con su ronda. */
    @Test
    fun cada_producto_lleva_la_hora_del_menu_y_sin_ella_queda_vacia() = runTest {
        fun menu(raiz: String) = Response.success(
            com.google.gson.Gson().fromJson(
                """{$raiz"data":[{"id":"p-cafe","name":"Café","price":45,"categoryId":"c-1","active":true}]}""",
                com.jaac.avoqado_tpv.features.tables.data.api.dto.ProductsCatalogResponse::class.java,
            ),
        )
        coEvery { api.getProducts(venueId) } returnsMany listOf(menu(""""catalogAt":"2026-12-25T18:00:00.000Z","""), menu(""))

        assertThat(repo.getProducts(venueId).getOrThrow().single().catalogAt).isEqualTo("2026-12-25T18:00:00.000Z")
        assertThat(repo.getProducts(venueId).getOrThrow().single().catalogAt).isNull()
    }

    /** hz:2eb4740a:D13: la bajada propia de Mesas trae sus reglas; sin ellas el primer café entraba a precio lleno. */
    @Test
    fun el_menu_guarda_sus_reglas_con_la_marca_tomada_antes_de_pedirlo() = runTest {
        val marca = ReglasDeCaja.Marca("3", 1, 2)
        every { reglas.marcaDeSalida() } returns marca
        coEvery { api.getProducts(venueId) } returns Response.success(
            com.google.gson.Gson().fromJson(
                """{"catalogAt":"2026-12-29T18:00:00.000Z","automaticos":[{"id":"r1"}],"data":[]}""",
                com.jaac.avoqado_tpv.features.tables.data.api.dto.ProductsCatalogResponse::class.java,
            ),
        )

        assertThat(repo.getProducts(venueId).isSuccess).isTrue()

        coVerifyOrder {
            reglas.marcaDeSalida()
            api.getProducts(venueId)
            reglas.guardar(venueId, match { it.toString() == """[{"id":"r1"}]""" }, "2026-12-29T18:00:00.000Z", marca)
        }
    }

    @Test
    fun un_menu_que_no_bajo_deja_las_reglas_como_estaban() = runTest {
        coEvery { api.getProducts(venueId) } returns
            Response.error(500, "{}".toResponseBody("application/json".toMediaTypeOrNull())) andThenThrows IOException("sin red")

        repeat(2) { assertThat(repo.getProducts(venueId).isFailure).isTrue() }

        coVerify(exactly = 0) { reglas.guardar(any(), any(), any(), any()) }
    }

    // endregion

    // region — getFloorElements

    @Test
    fun getFloorElements_exito_regresa_la_lista_del_body() = runTest {
        val elements = listOf(FloorElement(id = "e1", type = "WALL", positionX = 0.1f, positionY = 0.2f))
        coEvery { api.getFloorElements(venueId) } returns Response.success(FloorElementsResponse(success = true, data = elements))

        val result = repo.getFloorElements(venueId)

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo(elements)
    }

    @Test
    fun getFloorElements_http_error_regresa_failure() = runTest {
        coEvery { api.getFloorElements(venueId) } returns errorFloorResponse(500)

        val result = repo.getFloorElements(venueId)

        assertThat(result.isFailure).isTrue()
    }

    // endregion

    private fun errorTablesResponse(code: Int): Response<TablesResponse> =
        Response.error(code, "{}".toResponseBody("application/json".toMediaTypeOrNull()))

    private fun errorFloorResponse(code: Int): Response<FloorElementsResponse> =
        Response.error(code, "{}".toResponseBody("application/json".toMediaTypeOrNull()))
}
