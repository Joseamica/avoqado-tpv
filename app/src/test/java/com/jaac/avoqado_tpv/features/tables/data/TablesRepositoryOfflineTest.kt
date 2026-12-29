package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddItemsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/**
 * `TablesRepository.addItems` — el outbox write-ahead (Plan C, Task 4;
 * endurecido por un fix P1: "el outbox de Mesas no era write-ahead de
 * verdad").
 *
 * Contrato bajo prueba, POST-fix: el intent SIEMPRE se escribe ([SyncOutbox.enqueue])
 * ANTES del intento online — nunca después de que falle. Lo que varía por
 * resultado es si ese intent write-ahead se DESCARTA después:
 * - Éxito online, o rechazo/fallo NO transitorio (Propagate): se descarta
 *   ([SyncOutbox.discardPending]) — no hay nada que reproducir.
 * - Infraestructura transitoria (Retryable): se deja PENDING — el próximo
 *   replay lo reproduce solo.
 *
 * A propósito NO reusa la clasificación de Pagos (`SyncOutcome.kt` / Plan
 * A): ese clasificador es permisivo ante la duda (la tarjeta ya se cobró) y
 * trataba 401/403/405/5xx/desconocido como `Retryable` — un hallazgo de
 * auditoría independiente. Reusarlo aquí convertía un 401 de sesión, un 500
 * real del server, o hasta un bug de programación propio (NPE) en un
 * "guardado offline" silencioso: el mesero ve la ronda como enviada y nunca
 * existió. Mesas usa su PROPIO clasificador (`TablesSyncOutcome.kt`) con el
 * sesgo opuesto: ante la duda, PROPAGA.
 *
 * `api`/`outbox` son mocks ESTRICTOS (no `relaxed`), y cada test hace
 * `coVerify(exactly = ...)` explícito — la vacuous-test trap de este repo
 * (un mock relajado satisfecho por una llamada de construcción bajo
 * `UnconfinedTestDispatcher`, verde durante meses sin proteger nada) se
 * evita exigiendo el conteo exacto, no solo "fue llamado alguna vez".
 */
class TablesRepositoryOfflineTest {

    private val api = mockk<TablesApiService>()
    private val outbox = mockk<SyncOutbox>()
    /** `tables:pay-any` — irrelevante para estos tests; el default niega el override. */
    private val permissions = mockk<PermissionsRepository>(relaxed = true)  // relaxed → hasPermission = false
    private lateinit var repo: TablesRepository

    private val venueId = "venue-1"
    private val orderId = "order-1"
    private val items = listOf(AddOrderItemRequest(productId = "prod-1", quantity = 2))

    @Test
    fun D6_si_la_terminal_no_pudo_guardar_la_ronda_no_la_manda_y_lo_dice() = runTest {
        coEvery { outbox.enqueue(any(), any(), any(), any()) } throws IllegalStateException("disco lleno")

        val error = repo.addItems(venueId, orderId, items, version = 1).exceptionOrNull()

        assertThat(error).isInstanceOf(RondaNoGuardadaException::class.java)
        coVerify(exactly = 0) { api.addItems(any(), any(), any()) }
    }

    @Test
    fun D6_si_la_cola_la_entrego_mientras_el_camino_directo_la_rechazaba_es_un_envio_bueno() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns errorResponse(400)
        coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_ACKED

        val detalle = repo.addItems(venueId, orderId, items, version = 1).getOrThrow()

        assertThat(TablesRepository.wasQueuedOffline(detalle)).isFalse()
    }

    @Test
    fun D6_si_no_se_pudo_guardar_el_rechazo_la_vuelve_a_preguntar_la_cola() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns errorResponse(400)
        coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_PENDING

        assertThat(TablesRepository.wasQueuedOffline(repo.addItems(venueId, orderId, items, version = 1).getOrThrow())).isTrue()
    }

    @Test
    fun D6_con_la_sesion_caducada_la_ronda_se_queda_en_la_cola() = runTest {
        // Codex r6 #3: el 401 manda al PIN; la ronda no se rechazó, sube sola después.
        coEvery { api.addItems(any(), any(), any()) } returns errorResponse(401)

        assertThat(TablesRepository.wasQueuedOffline(repo.addItems(venueId, orderId, items, version = 1).getOrThrow())).isTrue()
        coVerify(exactly = 0) { outbox.rechazar(any(), any(), any(), any()) }
    }

    @Test
    fun D6_si_la_cola_ya_la_entrego_cuando_la_peticion_directa_pierde_la_red_no_dice_por_sincronizar() = runTest {
        // Codex r6 #6
        coEvery { api.addItems(any(), any(), any()) } throws java.io.IOException("sin red")
        coEvery { outbox.leer(venueId, any()) } returns SyncIntentEntity(
            id = "i", venueId = venueId, seq = 1, type = SyncIntentTypes.ADD_ITEMS, payloadJson = "{}", status = SyncIntentEntity.STATUS_ACKED,
        )

        assertThat(TablesRepository.wasQueuedOffline(repo.addItems(venueId, orderId, items, version = 1).getOrThrow())).isFalse()
    }

    @Test
    fun D6_si_llego_pero_no_se_pudo_sacar_de_la_cola_sigue_siendo_un_envio_bueno() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns successResponse()
        coEvery { outbox.discardPending(any()) } throws IllegalStateException("disco lleno")

        assertThat(repo.addItems(venueId, orderId, items, version = 1).isSuccess).isTrue()
    }

    @Before
    fun setUp() {
        clearMocks(api, outbox)
        coEvery { outbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
        coEvery { outbox.vivasQueMencionan(any(), any()) } returns emptyList()
        coEvery { outbox.leer(any(), any()) } returns null
        coEvery { outbox.discardPending(any()) } returns Unit
        coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_REJECTED
        repo = TablesRepository(api, outbox, permissions, mockk(relaxed = true), mockk(relaxed = true))
    }

    // region — write-ahead: el intent SIEMPRE se escribe ANTES del intento online

    @Test
    fun el_intent_se_escribe_write_ahead_ANTES_del_intento_online() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns successResponse()

        repo.addItems(venueId, orderId, items, version = 1)

        coVerifyOrder {
            outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any())
            api.addItems(any(), any(), any())
        }
    }

    @Test
    fun el_intent_write_ahead_se_escribe_incluso_si_el_intento_online_falla() = runTest {
        // 🔴 El bug real: antes, el intent SOLO se creaba después de que el
        // intento online fallara. Aquí probamos que ahora se escribe SIEMPRE,
        // sea cual sea el resultado.
        coEvery { api.addItems(any(), any(), any()) } throws IOException("sin red")

        repo.addItems(venueId, orderId, items, version = 1)

        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) }
    }

    // endregion

    // region — DROP_RESPONSE: la misma llave de idempotencia viaja en ambos caminos

    @Test
    fun DROP_RESPONSE_el_mismo_externalId_por_linea_viaja_en_el_intento_online_y_en_lo_encolado() = runTest {
        // El escenario que rompía el módulo: el server SÍ aplica la ronda,
        // pero la respuesta se pierde (aquí simulado con IOException) — el
        // cliente lo trata como "sin red" y el intent queda para reproducir
        // después. Si el intent reproducido no llevara la MISMA llave de
        // idempotencia que el intento online perdido, el server no tendría
        // forma de reconocer que ya se aplicó y la ronda se duplicaría.
        val queuedPayload = slot<JsonObject>()
        val onlineRequest = slot<AddItemsRequest>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, capture(queuedPayload), any()) } returns "intent-id"
        coEvery { api.addItems(venueId, orderId, capture(onlineRequest)) } throws IOException("respuesta perdida")

        repo.addItems(venueId, orderId, items, version = 1)

        val onlineExternalIds = onlineRequest.captured.items.map { it.externalId }
        val queuedItems = queuedPayload.captured.getAsJsonArray("items")
        val queuedExternalIds = queuedItems.map { it.asJsonObject.get("externalId")?.takeUnless { el -> el.isJsonNull }?.asString }

        assertThat(onlineExternalIds).isEqualTo(queuedExternalIds)
        assertThat(onlineExternalIds).doesNotContain(null) // de verdad se generó una llave, no quedó vacía
    }

    // endregion

    // region — infraestructura transitoria: el intent se DEJA pendiente, NO se descarta

    @Test
    fun sin_red_el_intent_write_ahead_queda_PENDING_y_NO_es_error() = runTest {
        coEvery { api.addItems(any(), any(), any()) } throws IOException("sin red")

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(result.isSuccess).isTrue() // el mesero sigue trabajando
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) }
        coVerify(exactly = 0) { outbox.discardPending(any()) } // nada que descartar — sigue PENDING
    }

    @Test
    fun codigos_de_infraestructura_transitoria_dejan_el_intent_write_ahead_PENDING() = runTest {
        // 502/503/504 = gateway/servicio caído; 408/429 = timeout o rate-limit
        // (nuestra propia ráfaga de intents al reconectar puede provocar el 429).
        // Ninguno de estos es "el server dijo que no".
        for (code in listOf(502, 503, 504, 408, 429)) {
            clearMocks(api, outbox)
            coEvery { outbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
            coEvery { outbox.vivasQueMencionan(any(), any()) } returns emptyList()
            coEvery { outbox.discardPending(any()) } returns Unit
            coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_REJECTED
            coEvery { api.addItems(any(), any(), any()) } returns errorResponse(code)

            val result = repo.addItems(venueId, orderId, items, version = 1)

            assertThat(result.isSuccess).isTrue()
            coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) }
            coVerify(exactly = 0) { outbox.discardPending(any()) }
        }
    }

    // endregion

    // region — RECHAZO del server: el intent write-ahead se DESCARTA, error normal

    @Test
    fun un_500_del_server_deja_el_intent_write_ahead_RECHAZADO_y_se_propaga() = runTest {
        // 🔴 El defecto real: reusar el clasificador de Pagos trataba 500 como
        // Retryable → se encolaba como "éxito offline" silencioso. Un 500 puede ser
        // un bug real del server; el mesero viendo el error y reintentando a mano es
        // más seguro que un encolado silencioso.
        coEvery { api.addItems(any(), any(), any()) } returns errorResponse(500)

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) } // write-ahead
        coVerify(exactly = 1) { outbox.rechazar(venueId, any(), any(), any()) }
    }

    @Test
    fun un_403_deja_el_intent_write_ahead_RECHAZADO_y_se_propaga() = runTest {
        // 🔴 El defecto real: el clasificador de Pagos trata 403 como Retryable A PROPÓSITO. En Mesas NO hay nada irreversible que
        // proteger: el usuario debe ver el rechazo de permiso, no que se disfrace de "guardado offline".
        for (code in listOf(403)) {
            clearMocks(api, outbox)
            coEvery { outbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
            coEvery { outbox.vivasQueMencionan(any(), any()) } returns emptyList()
            coEvery { outbox.discardPending(any()) } returns Unit
            coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_REJECTED
            coEvery { api.addItems(any(), any(), any()) } returns errorResponse(code)

            val result = repo.addItems(venueId, orderId, items, version = 1)

            assertThat(result.isFailure).isTrue()
            coVerify(exactly = 1) { outbox.rechazar(venueId, any(), any(), any()) }
        }
    }

    @Test
    fun si_el_server_RECHAZA_deja_el_intent_write_ahead_RECHAZADO_y_es_un_error_normal() = runTest {
        // "El server dijo que no" != "no hay red". Dejar encolado un rechazo de
        // negocio lo haría reintentarse para siempre contra una regla que no va a cambiar.
        coEvery { api.addItems(any(), any(), any()) } returns errorResponse(400)

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 1) { outbox.rechazar(venueId, any(), any(), any()) }
    }

    @Test
    fun otros_4xx_de_negocio_dejan_el_intent_write_ahead_RECHAZADO() = runTest {
        // 404/405/422: rechazo de negocio, ninguno "no hay red".
        for (code in listOf(404, 405, 422)) {
            clearMocks(api, outbox)
            coEvery { outbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
            coEvery { outbox.vivasQueMencionan(any(), any()) } returns emptyList()
            coEvery { outbox.discardPending(any()) } returns Unit
            coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_REJECTED
            coEvery { api.addItems(any(), any(), any()) } returns errorResponse(code)

            val result = repo.addItems(venueId, orderId, items, version = 1)

            assertThat(result.isFailure).isTrue()
            coVerify(exactly = 1) { outbox.rechazar(venueId, any(), any(), any()) }
        }
    }

    @Test
    fun un_409_sin_codigo_de_version_deja_el_intent_write_ahead_RECHAZADO() = runTest {
        // Un 409 que NO es choque de versión (o de un servidor viejo, sin `code`) es un rechazo de negocio: se propaga, no se
        // deja encolado. El de versión se le pregunta a la cola (hz:ad478f92:D1, abajo).
        coEvery { api.addItems(any(), any(), any()) } returns errorResponse(409)

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 1) { outbox.rechazar(venueId, any(), any(), any()) }
    }

    // region — hz:ad478f92:D1: un choque de versión se resuelve preguntándole a la cola, con las mismas llaves

    private fun choqueDeVersion() = Response.error<OrderDetailResponse>(
        409,
        """{"message":"Order was modified by another request","code":"VERSION_CONFLICT"}""".toResponseBody("application/json".toMediaTypeOrNull()),
    )

    @Test
    fun D1_si_la_ronda_ya_habia_llegado_por_la_cola_es_un_envio_bueno_y_no_se_descarta() = runTest {
        val intent = slot<String>()
        coEvery { outbox.enqueue(any(), any(), any(), capture(intent)) } answers { intent.captured }
        coEvery { api.addItems(any(), any(), any()) } returns choqueDeVersion()
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns SyncOutbox.DesenlaceDelIntent.Aceptado(null)
        coEvery { api.getOrder(venueId, orderId) } returns successResponse()

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(result.isSuccess).isTrue()
        assertThat(TablesRepository.wasQueuedOffline(result.getOrThrow())).isFalse()
        coVerify(exactly = 1) { outbox.resolverSinEsperarDeMas(venueId, intent.captured) } // la MISMA ronda, no otra
        coVerify(exactly = 1) { outbox.enqueue(any(), any(), any(), any()) }
        coVerify(exactly = 0) { outbox.discardPending(any()) }
    }

    @Test
    fun D1_si_la_cola_no_alcanza_a_contestar_la_ronda_se_queda_guardada() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns choqueDeVersion()
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns SyncOutbox.DesenlaceDelIntent.EnEspera

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(TablesRepository.wasQueuedOffline(result.getOrThrow())).isTrue()
        coVerify(exactly = 0) { outbox.discardPending(any()) }
    }

    @Test
    fun D1_si_el_servidor_la_rechaza_se_dice_por_que_y_se_queda_en_acciones_rechazadas() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns choqueDeVersion()
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns
            SyncOutbox.DesenlaceDelIntent.Rechazado("BUSINESS_RULE", "\"Cerveza\" está agotado")
        coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_REJECTED

        val error = repo.addItems(venueId, orderId, items, version = 1).exceptionOrNull()

        assertThat((error as BackendHttpException).message).isEqualTo("\"Cerveza\" está agotado")
        assertThat(error.statusCode).isNotEqualTo(409) // no dice «la cuenta cambió»
        coVerify(exactly = 0) { outbox.dismissRejected(any(), any()) } // lo saca de ahí quien lo enseña (EnvioDeRondas)
    }

    @Test
    fun D1_si_no_se_sabe_la_manda_la_cola_y_no_se_ofrece_enviarla_otra_vez() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns choqueDeVersion()
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns SyncOutbox.DesenlaceDelIntent.NoSeSabe("base")

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(TablesRepository.wasQueuedOffline(result.getOrThrow())).isTrue()
        coVerify(exactly = 0) { outbox.discardPending(any()) }
    }

    @Test
    fun D1_si_llego_pero_la_cuenta_no_se_puede_leer_se_queda_con_la_version_del_acuse() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns choqueDeVersion()
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns SyncOutbox.DesenlaceDelIntent.Aceptado(
            com.google.gson.JsonObject().apply { addProperty("version", 9) },
        )
        coEvery { api.getOrder(venueId, orderId) } throws java.io.IOException("sin red")

        val detalle = repo.addItems(venueId, orderId, items, version = 1).getOrThrow()

        assertThat(detalle.version).isEqualTo(9)
        assertThat(TablesRepository.wasQueuedOffline(detalle)).isFalse()
    }

    // endregion

    @Test
    fun D4_un_error_que_no_es_del_servidor_ni_de_la_red_no_prueba_que_no_llego_y_lo_decide_la_misma_ronda() = runTest {
        // Antes se daba por rechazada. PAX, 23-dic: la terminal no supo leer el «sí» del SERVIDOR, la ronda volvió a «Por enviar» con la
        // cuenta ya cobrándola, y otro toque la mandaba doble. Tampoco se disfraza de guardada: la cola pregunta con sus mismas llaves.
        val intent = slot<String>()
        coEvery { outbox.enqueue(any(), any(), any(), capture(intent)) } answers { intent.captured }
        coEvery { api.addItems(any(), any(), any()) } throws NullPointerException("bug propio")
        coEvery { api.getOrder(venueId, orderId) } returns successResponse()
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns SyncOutbox.DesenlaceDelIntent.Aceptado(null)

        val entro = repo.addItems(venueId, orderId, items, version = 1).getOrThrow()

        assertThat(TablesRepository.wasQueuedOffline(entro)).isFalse()
        coVerify(exactly = 1) { outbox.resolverSinEsperarDeMas(venueId, intent.captured) }

        // Un «sí» sin la cuenta adentro es lo mismo.
        coEvery { api.addItems(any(), any(), any()) } returns Response.success(OrderDetailResponse(success = true, data = null))
        assertThat(repo.addItems(venueId, orderId, items, version = 1).isSuccess).isTrue()
        coVerify(exactly = 0) { outbox.rechazar(any(), any(), any(), any()) }

        // Si el SERVIDOR sí la rechaza, se dice.
        coEvery { outbox.resolverSinEsperarDeMas(any(), any()) } returns SyncOutbox.DesenlaceDelIntent.Rechazado("BUSINESS_RULE", "agotado")
        coEvery { outbox.rechazar(any(), any(), any(), any()) } returns SyncIntentEntity.STATUS_REJECTED
        assertThat(repo.addItems(venueId, orderId, items, version = 1).exceptionOrNull()).hasMessageThat().isEqualTo("agotado")
    }

    // endregion

    // region — camino feliz: el intent write-ahead se descarta, nunca se reproduce

    @Test
    fun un_exito_online_descarta_el_intent_write_ahead() = runTest {
        coEvery { api.addItems(any(), any(), any()) } returns successResponse()

        val result = repo.addItems(venueId, orderId, items, version = 1)

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()?.id).isEqualTo(orderId)
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) } // write-ahead
        coVerify(exactly = 1) { outbox.discardPending(any()) } // ya no hace falta reproducirlo
    }

    @Test
    fun la_cancelacion_se_repropaga_y_NO_se_traga() = runTest {
        // CancellationException ES una RuntimeException — un catch(Exception) desnudo
        // se la traga. Debe repropagarse intacta. El intent write-ahead ya se
        // escribió antes del intento online — se queda PENDING (no sabemos si el
        // intento hubiera tenido éxito), nunca se descarta a ciegas.
        coEvery { api.addItems(any(), any(), any()) } throws CancellationException("cancelado")

        var propagated = false
        try {
            repo.addItems(venueId, orderId, items, version = 1)
        } catch (e: CancellationException) {
            propagated = true
        }

        assertThat(propagated).isTrue()
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.ADD_ITEMS, any(), any()) }
        coVerify(exactly = 0) { outbox.discardPending(any()) }
    }

    // endregion

    private fun successResponse(): Response<OrderDetailResponse> = Response.success(
        OrderDetailResponse(success = true, data = OrderDetail(id = orderId, version = 2)),
    )

    private fun errorResponse(code: Int): Response<OrderDetailResponse> =
        Response.error(code, "{}".toResponseBody("application/json".toMediaTypeOrNull()))

    // region — «se cobra el precio que vio el cliente» (hz:nube0000:na9926fa)

    @Test
    fun el_precio_que_vio_el_cliente_viaja_igual_por_la_red_y_por_la_cola() = runTest {
        val visto = items.single().copy(modifierIds = listOf("m", "m"), displayedUnitPrice = 1000, displayedModifierPrices = mapOf("m" to 1000), catalogAt = "2026-12-25T18:00:00.000Z")
        val enCola = slot<com.google.gson.JsonObject>()
        val enLinea = slot<com.jaac.avoqado_tpv.features.tables.data.api.dto.AddItemsRequest>()
        coEvery { outbox.enqueue(any(), any(), capture(enCola), any()) } returns "intent-id"
        coEvery { api.addItems(any(), any(), capture(enLinea)) } throws java.io.IOException("sin red")

        repo.addItems(venueId, orderId, listOf(visto), version = 1, intentId = "i-1")

        val fila = enCola.captured.getAsJsonArray("items").single().asJsonObject
        assertThat(fila).isEqualTo(com.google.gson.Gson().toJsonTree(enLinea.captured.items.single()))
        assertThat(fila.get("displayedUnitPrice").asInt).isEqualTo(1000)
        assertThat(fila.getAsJsonObject("displayedModifierPrices").get("m").asInt).isEqualTo(1000)
        assertThat(fila.get("catalogAt").asString).isEqualTo("2026-12-25T18:00:00.000Z")
    }

    @Test
    fun si_el_servidor_cobro_otro_precio_con_red_se_avisa_y_si_no_no() = runTest {
        val cambios = listOf(com.jaac.avoqado_tpv.features.tables.domain.model.CambioDePrecio("prod-1", "Café", null, 2000, 1500))
        every { outbox.avisarPreciosCobrados(any(), any()) } returns Unit
        coEvery { api.addItems(any(), any(), any()) } returns successResponse()
        repo.addItems(venueId, orderId, items, version = 1)
        verify(exactly = 0) { outbox.avisarPreciosCobrados(any(), any()) }

        coEvery { api.addItems(any(), any(), any()) } returns
            Response.success(OrderDetailResponse(data = OrderDetail(id = orderId, version = 2, priceChanges = cambios)))
        repo.addItems(venueId, orderId, items, version = 1)
        verify(exactly = 1) { outbox.avisarPreciosCobrados(orderId, cambios) }
    }

    // endregion
}
