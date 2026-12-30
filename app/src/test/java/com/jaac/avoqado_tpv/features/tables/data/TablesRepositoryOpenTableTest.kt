package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenTableResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OpenedOrder
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/**
 * `TablesRepository.openTable` (Plan C, Task 7). A diferencia de [TablesRepository.addItems],
 * NO necesita write-ahead: `assignTable` (el servicio detrás de esta ruta,
 * verificado contra `table.tpv.service.ts` 2026-07-29) es idempotente POR
 * MESA — reusa la orden activa en vez de crear una segunda — así que un
 * DROP_RESPONSE reintentado offline sobre la MISMA mesa nunca duplica la
 * orden. Ver KDoc del método para el razonamiento completo. Un lugar de barra no: va por la cola.
 */
class TablesRepositoryOpenTableTest {

    private val api = mockk<TablesApiService>()
    private val outbox = mockk<SyncOutbox>()
    /** `tables:pay-any` — irrelevante para estos tests; el default niega el override. */
    private val permissions = mockk<PermissionsRepository>(relaxed = true)  // relaxed → hasPermission = false
    private lateinit var repo: TablesRepository

    private val venueId = "venue-1"
    private val tableId = "table-1"

    @Before
    fun setUp() {
        clearMocks(api, outbox)
        coEvery { outbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
        repo = TablesRepository(api, outbox, permissions, mockk(relaxed = true), mockk(relaxed = true))
    }

    @Test
    fun exito_online_regresa_el_id_real_no_provisional() = runTest {
        coEvery { api.openTable(venueId, tableId, any()) } returns Response.success(
            OpenTableResponse(data = OpenTableResult(order = OpenedOrder(id = "order-real-1", orderNumber = "A-100", version = 2))),
        )

        val result = repo.openTable(venueId, tableId, covers = 4)

        assertThat(result.isSuccess).isTrue()
        val outcome = result.getOrNull()!!
        assertThat(outcome.orderId).isEqualTo("order-real-1")
        assertThat(outcome.orderNumber).isEqualTo("A-100")
        assertThat(outcome.version).isEqualTo(2)
        assertThat(outcome.isProvisional).isFalse()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun sin_red_abre_PROVISIONAL_y_encola_OPEN_TABLE() = runTest {
        coEvery { api.openTable(venueId, tableId, any()) } throws IOException("sin red")

        val result = repo.openTable(venueId, tableId, covers = 2)

        assertThat(result.isSuccess).isTrue() // el mesero sigue trabajando
        val outcome = result.getOrNull()!!
        assertThat(outcome.isProvisional).isTrue()
        assertThat(outcome.orderId).isNotEmpty() // UUID local generado
        assertThat(outcome.version).isEqualTo(1)
        // 🔴 `id` tiene un default (`UUID.randomUUID()`) — omitirlo en el verify
        // hace que Kotlin calcule SU PROPIO default (un UUID nuevo, distinto al
        // de la llamada real) y el matcher nunca calza. Siempre `any()` explícito
        // para params con default (mismo patrón que TablesRepositoryOfflineTest).
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.OPEN_TABLE, any(), any()) }
    }

    /** hz:d5513640:D2: «Abrir cuenta» con nombre, con red y sin ella. */
    @Test
    fun D2_el_nombre_viaja_al_abrir_y_sin_nombre_no_va_el_campo() = runTest {
        val pedidos = mutableListOf<OpenTableRequest>()
        val encolados = mutableListOf<JsonObject>()
        coEvery { api.openTable(venueId, tableId, capture(pedidos)) } throws IOException("sin red")
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.OPEN_TABLE, capture(encolados), any()) } returns "intent-id"

        repo.openTable(venueId, tableId, covers = 2, nombre = "Juan")
        repo.openTable(venueId, tableId, covers = 2)

        assertThat(pedidos.map { it.customerName }).containsExactly("Juan", null).inOrder()
        assertThat(encolados[0]["customerName"].asString).isEqualTo("Juan")
        assertThat(encolados[1].has("customerName")).isFalse()
    }

    /**
     * hz:9a3fa1e1:D4 (N86, 23-dic): se perdió la respuesta al abrir «Rosa» en la barra y quedaron dos cuentas, una vacía: la ruta en línea ya la había
     * abierto y la cola abrió otra. En un lugar de barra se manda una sola cosa, con la llave que la cola repite.
     */
    @Test
    fun D4_un_lugar_de_barra_se_abre_por_la_cola_y_con_la_respuesta_perdida_no_se_abre_dos_veces() = runTest {
        val llave = slot<String>()
        val payload = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.OPEN_TABLE, capture(payload), capture(llave)) } answers { llave.captured }
        fun fila(estado: String) =
            SyncIntentEntity(id = llave.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = "{}", status = estado)
        fun acuse(json: String) = SyncIntentAck(id = llave.captured, status = "ACKED", result = JsonParser.parseString(json).asJsonObject)

        // Contestó: la cuenta con su folio.
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()(
                fila("ACKED"), acuse("""{"orderId":"o-1","orderNumber":"B-1","version":3,"isNewOrder":true}"""),
            )
        }
        assertThat(repo.openTable(venueId, tableId, covers = 3, nombre = "Rosa", lugarDeBarra = true).getOrThrow())
            .isEqualTo(TablesRepository.TableOpenOutcome("o-1", "B-1", 3, isProvisional = false, isNewOrder = true))
        assertThat(payload.captured["customerName"].asString).isEqualTo("Rosa")
        assertThat(payload.captured["covers"].asInt).isEqualTo(3)

        // Se perdió la respuesta: sigue con su id local, y la fila que la cola va a repetir es la única.
        coEvery { outbox.replayNow(venueId, any()) } returns Unit
        coEvery { outbox.leer(venueId, any()) } answers { fila("PENDING") }
        val sinRespuesta = repo.openTable(venueId, tableId, covers = 3, nombre = "Rosa", lugarDeBarra = true).getOrThrow()
        assertThat(sinRespuesta.isProvisional).isTrue()
        assertThat(sinRespuesta.orderId).isEqualTo(payload.captured["localOrderId"].asString)

        coVerify(exactly = 2) { outbox.enqueue(any(), any(), any(), any()) }
        coVerify(exactly = 0) { api.openTable(any(), any(), any()) }
    }

    @Test
    fun D4_un_lugar_de_barra_que_no_se_pudo_abrir_dice_por_que_y_no_queda_en_Acciones_rechazadas() = runTest {
        val llave = slot<String>()
        var codigo: String? = null
        coEvery { outbox.enqueue(venueId, any(), any(), capture(llave)) } answers { llave.captured }
        coEvery { outbox.dismissRejected(venueId, any()) } returns true
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()(
                SyncIntentEntity(id = llave.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.OPEN_TABLE, payloadJson = "{}"),
                SyncIntentAck(id = llave.captured, status = "REJECTED", errorCode = codigo, message = "Mesa reservada"),
            )
        }
        assertThat(repo.openTable(venueId, tableId, covers = 1, lugarDeBarra = true).exceptionOrNull()?.message).isEqualTo("Mesa reservada")
        coVerify(exactly = 1) { outbox.dismissRejected(venueId, llave.captured) }

        // El SERVIDOR dice «No tienes permiso para reproducir OPEN_TABLE.»: eso no se le enseña al mesero.
        codigo = "PERMISSION_DENIED"
        assertThat(repo.openTable(venueId, tableId, covers = 1, lugarDeBarra = true).exceptionOrNull()?.message)
            .isEqualTo("No tienes permiso para abrir cuentas. Pide a un gerente que la abra.")

        // Sin espacio en el aparato no se abre nada: tampoco se cierra la app.
        coEvery { outbox.enqueue(venueId, any(), any(), any()) } throws IllegalStateException("disco lleno")
        assertThat(repo.openTable(venueId, tableId, covers = 1, lugarDeBarra = true).isFailure).isTrue()
    }

    @Test
    fun el_payload_encolado_trae_tableId_covers_y_el_localOrderId_generado() = runTest {
        coEvery { api.openTable(venueId, tableId, any()) } throws IOException("sin red")
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.OPEN_TABLE, capture(payloadSlot), any()) } returns "intent-id"

        val result = repo.openTable(venueId, tableId, covers = 5)

        val outcome = result.getOrNull()!!
        assertThat(payloadSlot.captured["tableId"].asString).isEqualTo(tableId)
        assertThat(payloadSlot.captured["covers"].asInt).isEqualTo(5)
        assertThat(payloadSlot.captured["localOrderId"].asString).isEqualTo(outcome.orderId)
    }

    @Test
    fun un_rechazo_de_negocio_TABLE_OWNED_BY_OTHER_se_propaga_sin_abrir_offline() = runTest {
        // 403 — mesa de otro mesero con propiedad forzada. Abrirla offline
        // sería una regla propia inventada por el cliente: el server ya dijo
        // que no, y eso se propaga tal cual (regla dura de Mesas).
        coEvery { api.openTable(venueId, tableId, any()) } returns errorResponse(403)

        val result = repo.openTable(venueId, tableId, covers = 2)

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun un_throwable_desconocido_se_propaga_nunca_se_abre_offline() = runTest {
        coEvery { api.openTable(venueId, tableId, any()) } throws NullPointerException("bug propio")

        val result = repo.openTable(venueId, tableId, covers = 2)

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    /** hz:9a3fa1e1:D4: si otro la abrió antes, el SERVIDOR regresa SU cuenta, también en versión 1 si nadie ha mandado nada. */
    @Test
    fun D4_dice_si_la_cuenta_ya_existia() = runTest {
        listOf(true, false).forEach { nueva ->
            coEvery { api.openTable(venueId, tableId, any()) } returns Response.success(
                OpenTableResponse(data = OpenTableResult(order = OpenedOrder(id = "order-1", version = 1), isNewOrder = nueva)),
            )

            assertThat(repo.openTable(venueId, tableId, covers = 2).getOrThrow().isNewOrder).isEqualTo(nueva)
        }
    }

    @Test
    fun D4_un_lugar_de_barra_ocupado_llega_como_403_con_su_mensaje() = runTest {
        // Así contesta el SERVIDOR publicado: sin `code`.
        coEvery { api.openTable(venueId, tableId, any()) } returns
            errorResponse(403, """{"success":false,"message":"Ese lugar ya lo ocupa otra cuenta"}""")

        val error = repo.openTable(venueId, tableId, covers = 2).exceptionOrNull() as BackendHttpException

        assertThat(error.statusCode).isEqualTo(403)
        assertThat(error.message).isEqualTo("Ese lugar ya lo ocupa otra cuenta")
    }

    private fun errorResponse(code: Int, cuerpo: String = "{}"): Response<OpenTableResponse> =
        Response.error(code, cuerpo.toResponseBody("application/json".toMediaTypeOrNull()))
}
