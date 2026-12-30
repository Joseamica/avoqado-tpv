package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.core.data.network.SIN_ESTE_PERMISO
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ActiveStaffEntryDto
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ActiveStaffPersonDto
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ActiveStaffResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CancelOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CancelOrderResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CancelOrderResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergeOrdersResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.MergedOrderSummary
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderMoneySummary
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/**
 * Fase 2 (2026-08-03) — las 3 acciones que quedaban de la auditoría de
 * completitud original: `mergeOrders` / `cancelOrder` / `assignOrder`. Mismo
 * patrón que `TablesRepositoryPhase1ActionsTest`: mocks ESTRICTOS de
 * `api`/`outbox` con `coVerify(exactly = ...)` explícito.
 */
class TablesRepositoryPhase2ActionsTest {

    private val api = mockk<TablesApiService>()
    private val outbox = mockk<SyncOutbox>()
    /** `tables:pay-any` — irrelevante para estos tests; el default niega el override. */
    private val permissions = mockk<PermissionsRepository>(relaxed = true)  // relaxed → hasPermission = false
    private lateinit var repo: TablesRepository

    private val venueId = "venue-1"
    private val orderId = "order-1"

    @Before
    fun setUp() {
        clearMocks(api, outbox)
        coEvery { outbox.enqueue(any(), any(), any(), any()) } returns "intent-id"
        coEvery { outbox.discardPending(any()) } returns Unit
        every { outbox.identidadUuid } returns null
        repo = TablesRepository(api, outbox, permissions, mockk(relaxed = true), mockk(relaxed = true))
    }

    // ══════════════════════════════════════════════════════════════════
    // mergeOrders — online-first, ruta dedicada `orders/{orderId}/merge`
    // ══════════════════════════════════════════════════════════════════

    /** hz:403fe421:D6 (Codex r7 #6): con una ronda de esa cuenta sin subir, la ruta directa le ganaría y la ronda se quedaría fuera. */
    @Test
    fun D6_cancelar_o_fusionar_detras_de_la_cola_nunca_va_por_la_ruta_directa() = runTest {
        val cancelada = repo.cancelOrder(venueId, orderId, isProvisional = false, reason = null, detrasDeLaCola = true).getOrThrow()
        val fusionada = repo.mergeOrders(venueId, orderId, "order-2", detrasDeLaCola = true).getOrThrow()

        assertThat(cancelada.queued).isTrue()
        assertThat(fusionada.queued).isTrue()
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), any()) }
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.MERGE_ORDERS, any(), any()) }
        coVerify(exactly = 0) { outbox.discardPending(any()) }
        coVerify(exactly = 0) { api.cancelOrder(any(), any(), any()) }
        coVerify(exactly = 0) { api.mergeOrders(any(), any(), any()) }
    }

    @Test
    fun mergeOrders_online_exitoso_no_encola_nada() = runTest {
        coEvery { api.mergeOrders(venueId, orderId, MergeOrdersRequest("order-2")) } returns Response.success(
            MergeOrdersResponse(
                data = MergeOrdersResult(
                    target = OrderMoneySummary(id = orderId, total = BigDecimal("560.00"), version = 5),
                    merged = MergedOrderSummary(id = "order-2", orderNumber = "A-202", items = 3),
                    tableFreed = true,
                ),
            ),
        )

        val result = repo.mergeOrders(venueId, orderId, "order-2")

        assertThat(result.isSuccess).isTrue()
        val outcome = result.getOrThrow()
        assertThat(outcome.queued).isFalse()
        assertThat(outcome.targetTotal).isEqualTo(BigDecimal("560.00"))
        assertThat(outcome.mergedOrderNumber).isEqualTo("A-202")
        assertThat(outcome.tableFreed).isTrue()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun mergeOrders_sourceOrderId_vacio_falla_sin_llamar_a_la_api() = runTest {
        val result = repo.mergeOrders(venueId, orderId, "")

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { api.mergeOrders(any(), any(), any()) }
    }

    @Test
    fun mergeOrders_sin_red_encola_MERGE_ORDERS_con_target_y_source() = runTest {
        coEvery { api.mergeOrders(venueId, orderId, any()) } throws IOException("sin red")
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MERGE_ORDERS, capture(payloadSlot), any()) } returns "intent-id"

        val result = repo.mergeOrders(venueId, orderId, "order-2")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isTrue()
        assertThat(payloadSlot.captured["orderId"].asString).isEqualTo(orderId)
        assertThat(payloadSlot.captured["sourceOrderId"].asString).isEqualTo("order-2")
        // hz:9a3fa1e1:D4: sin esto el SERVIDOR rechaza juntar una cuenta sin mesa (409 TAB_SLOT_MERGE_NEEDS_UPDATE).
        assertThat(payloadSlot.captured["porCuenta"].asBoolean).isTrue()
        // hz:14c40593:D5: juntar no es deshacer una separación.
        assertThat(payloadSlot.captured.has("deshacerSeparacion")).isFalse()
        assertThat(payloadSlot.captured.has("descripcionLocal")).isFalse()
    }

    /** 🔴 hz:b7db38c8:D1: si se pierde la respuesta, la cola repite la unión con la llave del POST y el SERVIDOR contesta lo mismo. */
    @Test
    fun mergeOrders_con_la_respuesta_perdida_la_cola_usa_la_llave_del_POST() = runTest {
        every { outbox.identidadUuid } returns "7d444840-9dc0-11d1-b245-5ffdce74fad2"
        val cuerpos = mutableListOf<MergeOrdersRequest>()
        val ids = mutableListOf<String>()
        coEvery { api.mergeOrders(venueId, orderId, capture(cuerpos)) } throws IOException("se perdió la respuesta")
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MERGE_ORDERS, any(), capture(ids)) } returns "intent-id"

        repeat(2) { assertThat(repo.mergeOrders(venueId, orderId, "order-2").getOrThrow().queued).isTrue() }

        assertThat(cuerpos.map { it.httpOperation!!.id }).isEqualTo(ids)
        assertThat(ids.toSet()).hasSize(2) // una llave por toque
        assertThat(cuerpos[0].httpOperation!!.deviceId).isEqualTo("7d444840-9dc0-11d1-b245-5ffdce74fad2")
        assertThat(cuerpos.map { it.porCuenta }).containsExactly(true, true)
    }

    @Test
    fun mergeOrders_rechazo_de_negocio_NUNCA_se_encola() = runTest {
        coEvery { api.mergeOrders(venueId, orderId, any()) } returns
            errorResponse<MergeOrdersResponse>(400, "{\"message\":\"La cuenta origen ya está cerrada\"}")

        val result = repo.mergeOrders(venueId, orderId, "order-2")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(BackendHttpException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("ya está cerrada")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun D4_juntar_sin_permiso_sale_como_PermisoRequerido_y_en_espanol() = runTest {
        coEvery { api.mergeOrders(venueId, orderId, any()) } returns errorResponse<MergeOrdersResponse>(
            403, """{"error":"Forbidden","message":"Permission 'orders:merge' required","required":"orders:merge","overridable":true}""",
        )

        val e = repo.mergeOrders(venueId, orderId, "order-2").exceptionOrNull() as PermisoRequeridoException

        assertThat(e.required).isEqualTo("orders:merge")
        assertThat(e).hasMessageThat().isEqualTo(SIN_ESTE_PERMISO)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    /** El PIN del gerente vale UNA vez y no viaja en la cola: encolada, la unión se rechazaría sola más tarde. */
    @Test
    fun D4_juntar_con_el_PIN_de_un_gerente_nunca_se_encola() = runTest {
        coEvery { api.mergeOrders(venueId, orderId, any(), "tok-1") } throws IOException("se perdió la respuesta")
        coEvery { api.mergeOrders(venueId, orderId, any(), "tok-3") } returns
            errorResponse<MergeOrdersResponse>(400, "{\"message\":\"La cuenta origen ya está cerrada\"}")

        val perdida = repo.mergeOrders(venueId, orderId, "order-2", overrideToken = "tok-1").exceptionOrNull()
        val detras = repo.mergeOrders(venueId, orderId, "order-2", detrasDeLaCola = true, overrideToken = "tok-2").exceptionOrNull()
        val rechazada = repo.mergeOrders(venueId, orderId, "order-2", overrideToken = "tok-3").exceptionOrNull()

        assertThat(perdida).isInstanceOf(TablesRepository.NoConfirmadaException::class.java)
        assertThat(perdida).hasMessageThat().isEqualTo(TablesRepository.JUNTAR_SIN_CONFIRMAR)
        assertThat(detras).hasMessageThat().isEqualTo(TablesRepository.JUNTAR_FALTA_SUBIR)
        assertThat(rechazada).hasMessageThat().isEqualTo("La cuenta origen ya está cerrada")
        coVerify(exactly = 0) { api.mergeOrders(any(), any(), any(), "tok-2") }
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    // ══════════════════════════════════════════════════════════════════
    // cancelOrder — online-primero con write-ahead (2026-08-07, ver KDoc del
    // repositorio), MISMO patrón que addItems. Sesión provisional sigue
    // yendo SIEMPRE vía intent (la ruta online exige un id real en la URL).
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun cancelOrder_se_escribe_write_ahead_ANTES_de_intentar_la_ruta_online() = runTest {
        coEvery { api.cancelOrder(venueId, orderId, any()) } returns Response.success(
            CancelOrderResponse(data = CancelOrderResult(tableFreed = false)),
        )

        repo.cancelOrder(venueId, orderId, isProvisional = false, reason = "Cliente se fue")

        coVerifyOrder {
            outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), any())
            api.cancelOrder(venueId, orderId, any())
        }
    }

    @Test
    fun cancelOrder_el_intent_write_ahead_se_escribe_incluso_si_el_intento_online_falla() = runTest {
        coEvery { api.cancelOrder(any(), any(), any()) } throws IOException("sin red")

        repo.cancelOrder(venueId, orderId, isProvisional = false, reason = null)

        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), any()) }
    }

    @Test
    fun cancelOrder_incluye_la_razon_cuando_se_da_TANTO_en_el_intent_como_en_el_body_online() = runTest {
        val payloadSlot = slot<JsonObject>()
        val bodySlot = slot<CancelOrderRequest>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, capture(payloadSlot), any()) } returns "intent-id"
        coEvery { api.cancelOrder(venueId, orderId, capture(bodySlot)) } returns Response.success(
            CancelOrderResponse(data = CancelOrderResult()),
        )

        repo.cancelOrder(venueId, orderId, isProvisional = false, reason = "Cliente se fue")

        assertThat(payloadSlot.captured["orderId"].asString).isEqualTo(orderId)
        assertThat(payloadSlot.captured["reason"].asString).isEqualTo("Cliente se fue")
        assertThat(bodySlot.captured.reason).isEqualTo("Cliente se fue")
    }

    @Test
    fun cancelOrder_sin_razon_NO_manda_el_campo_reason_en_el_intent() = runTest {
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, capture(payloadSlot), any()) } returns "intent-id"
        coEvery { api.cancelOrder(venueId, orderId, any()) } returns Response.success(CancelOrderResponse(data = CancelOrderResult()))

        repo.cancelOrder(venueId, orderId, isProvisional = false, reason = null)

        assertThat(payloadSlot.captured.has("reason")).isFalse()
    }

    @Test
    fun cancelOrder_online_exitoso_descarta_el_intent_write_ahead_y_regresa_queued_false() = runTest {
        coEvery { api.cancelOrder(venueId, orderId, any()) } returns Response.success(
            CancelOrderResponse(data = CancelOrderResult(tableFreed = true)),
        )

        val result = repo.cancelOrder(venueId, orderId, isProvisional = false, reason = null)

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isFalse()
        coVerify(exactly = 1) { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), any()) } // write-ahead
        coVerify(exactly = 1) { outbox.discardPending(any()) } // ya no hace falta reproducirlo
    }

    @Test
    fun cancelOrder_sin_red_el_intent_write_ahead_queda_PENDING_y_regresa_queued_true() = runTest {
        coEvery { api.cancelOrder(any(), any(), any()) } throws IOException("sin red")

        val result = repo.cancelOrder(venueId, orderId, isProvisional = false, reason = null)

        assertThat(result.isSuccess).isTrue() // el mesero sigue trabajando
        assertThat(result.getOrThrow().queued).isTrue()
        coVerify(exactly = 0) { outbox.discardPending(any()) } // nada que descartar — sigue PENDING
    }

    @Test
    fun cancelOrder_rechazo_de_negocio_p_ej_cuenta_ya_pagada_descarta_el_intent_write_ahead_y_propaga_BackendHttpException() = runTest {
        coEvery { api.cancelOrder(venueId, orderId, any()) } returns
            errorResponse<CancelOrderResponse>(400, "{\"message\":\"Cannot cancel a paid order\"}")

        val result = repo.cancelOrder(venueId, orderId, isProvisional = false, reason = null)

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(BackendHttpException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("paid order")
        coVerify(exactly = 1) { outbox.discardPending(any()) } // rechazo permanente: nunca se deja pendiente
    }

    @Test
    fun cancelOrder_sesion_provisional_se_salta_la_ruta_online_y_manda_localOrderId_por_intent() = runTest {
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, capture(payloadSlot), any()) } returns "intent-id"
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        repo.cancelOrder(venueId, "local-uuid-123", isProvisional = true, reason = null)

        assertThat(payloadSlot.captured.has("localOrderId")).isTrue()
        assertThat(payloadSlot.captured["localOrderId"].asString).isEqualTo("local-uuid-123")
        assertThat(payloadSlot.captured.has("orderId")).isFalse()
        coVerify(exactly = 0) { api.cancelOrder(any(), any(), any()) } // sin id real, la ruta online nunca aplica
    }

    @Test
    fun cancelOrder_sesion_provisional_ack_REJECTED_propaga_CancelOrderRejectedException() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(
                SyncIntentEntity(id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.CANCEL_ORDER, payloadJson = "{}"),
                SyncIntentAck(id = idSlot.captured, status = "REJECTED", errorCode = "BUSINESS_RULE", message = "Cannot cancel a paid order"),
            )
        }

        val result = repo.cancelOrder(venueId, "local-uuid-123", isProvisional = true, reason = null)

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.CancelOrderRejectedException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("paid order")
    }

    /** hz:cf2c4372:D6 (Codex r2): faltaba el ACKED explícito de la cancelación provisional. */
    @Test
    fun cancelOrder_sesion_provisional_ack_ACKED_regresa_queued_false() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(
                SyncIntentEntity(id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.CANCEL_ORDER, payloadJson = "{}"),
                SyncIntentAck(id = idSlot.captured, status = "ACKED"),
            )
        }

        val result = repo.cancelOrder(venueId, "local-uuid-123", isProvisional = true, reason = null)

        assertThat(result.getOrThrow().queued).isFalse()
    }

    @Test
    fun cancelOrder_sesion_provisional_sin_ack_se_ve_como_encolado_NUNCA_error() = runTest {
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        val result = repo.cancelOrder(venueId, "local-uuid-123", isProvisional = true, reason = null)

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isTrue()
    }

    /** hz:cf2c4372:D6 (Codex r1 #1): el SERVIDOR no contesta en 10 s y otro envío ya guardó el desenlace; se dice ése, no «en la cola». */
    @Test
    fun cancelOrder_provisional_con_el_servidor_colgado_y_la_fila_ya_rechazada_dice_el_rechazo() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.CANCEL_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers { kotlinx.coroutines.delay(60_000) }
        coEvery { outbox.leer(venueId, any()) } answers {
            SyncIntentEntity(
                id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.CANCEL_ORDER, payloadJson = "{}",
                status = SyncIntentEntity.STATUS_REJECTED, errorCode = "BUSINESS_RULE", message = "Rechazado por el servidor",
            )
        }

        val result = repo.cancelOrder(venueId, "local-uuid-123", isProvisional = true, reason = null)

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.CancelOrderRejectedException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("Rechazado")
    }

    // ══════════════════════════════════════════════════════════════════
    // assignOrder — SIEMPRE vía intent; el staffId manda la atribución de
    // propina/comisión, así que va sin transformar.
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun assignOrder_staffId_vacio_falla_sin_encolar_nada() = runTest {
        val result = repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "")

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun assignOrder_se_escribe_write_ahead_ANTES_de_intentar_el_replay() = runTest {
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "staff-9")

        coVerifyOrder {
            outbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, any(), any())
            outbox.replayNow(venueId, any())
        }
    }

    @Test
    fun assignOrder_manda_el_staffId_EXACTO_recibido_sin_transformarlo() = runTest {
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, capture(payloadSlot), any()) } returns "intent-id"
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "staff-9")

        assertThat(payloadSlot.captured["orderId"].asString).isEqualTo(orderId)
        assertThat(payloadSlot.captured["staffId"].asString).isEqualTo("staff-9")
    }

    @Test
    fun assignOrder_ack_ACKED_regresa_queued_false_con_version() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(
                SyncIntentEntity(id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.ASSIGN_ORDER, payloadJson = "{}"),
                SyncIntentAck(id = idSlot.captured, status = "ACKED", result = jsonOf("orderId" to orderId, "version" to 7)),
            )
        }

        val result = repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "staff-9")

        assertThat(result.isSuccess).isTrue()
        val outcome = result.getOrThrow()
        assertThat(outcome.queued).isFalse()
        assertThat(outcome.version).isEqualTo(7)
    }

    @Test
    fun assignOrder_sin_ack_se_ve_como_encolado_NUNCA_error() = runTest {
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        val result = repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "staff-9")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isTrue()
    }

    @Test
    fun assignOrder_ack_REJECTED_por_permiso_propaga_AssignOrderRejectedException() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(
                SyncIntentEntity(id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.ASSIGN_ORDER, payloadJson = "{}"),
                SyncIntentAck(id = idSlot.captured, status = "REJECTED", errorCode = "PERMISSION_DENIED", message = "No tienes permiso para reproducir ASSIGN_ORDER."),
            )
        }

        val result = repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "staff-9")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.AssignOrderRejectedException::class.java)
        assertThat((result.exceptionOrNull() as TablesRepository.AssignOrderRejectedException).errorCode).isEqualTo("PERMISSION_DENIED")
    }

    /** hz:cf2c4372:D6 (Codex r1 #1): el SERVIDOR no contesta en 10 s y otro envío ya guardó el desenlace; se dice ése, no «en la cola». */
    @Test
    fun assignOrder_con_el_servidor_colgado_y_la_fila_ya_rechazada_dice_el_rechazo() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers { kotlinx.coroutines.delay(60_000) }
        coEvery { outbox.leer(venueId, any()) } answers {
            SyncIntentEntity(
                id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.ASSIGN_ORDER, payloadJson = "{}",
                status = SyncIntentEntity.STATUS_DISMISSED, errorCode = "BUSINESS_RULE", message = "Rechazado por el servidor",
            )
        }

        val result = repo.assignOrder(venueId, orderId, isProvisional = false, staffId = "staff-2")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.AssignOrderRejectedException::class.java)
    }

    @Test
    fun assignOrder_sesion_provisional_manda_localOrderId_en_vez_de_orderId() = runTest {
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.ASSIGN_ORDER, capture(payloadSlot), any()) } returns "intent-id"
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        repo.assignOrder(venueId, "local-uuid-123", isProvisional = true, staffId = "staff-9")

        assertThat(payloadSlot.captured.has("localOrderId")).isTrue()
        assertThat(payloadSlot.captured["localOrderId"].asString).isEqualTo("local-uuid-123")
        assertThat(payloadSlot.captured.has("orderId")).isFalse()
    }

    // ══════════════════════════════════════════════════════════════════
    // getActiveStaff — lectura pura para el picker de ASSIGN_ORDER
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun getActiveStaff_mapea_nombre_y_ON_BREAK_a_dominio() = runTest {
        coEvery { api.getActiveStaff(venueId) } returns Response.success(
            ActiveStaffResponse(
                data = listOf(
                    ActiveStaffEntryDto(staffId = "staff-1", status = "CLOCKED_IN", staff = ActiveStaffPersonDto(firstName = "Fátima", lastName = "Flores", employeeCode = "EMP-001")),
                    ActiveStaffEntryDto(staffId = "staff-2", status = "ON_BREAK", staff = ActiveStaffPersonDto(firstName = "Diego", lastName = "Ruiz")),
                ),
            ),
        )

        val result = repo.getActiveStaff(venueId)

        assertThat(result.isSuccess).isTrue()
        val staff = result.getOrThrow()
        assertThat(staff).hasSize(2)
        assertThat(staff[0].staffId).isEqualTo("staff-1")
        assertThat(staff[0].name).isEqualTo("Fátima Flores")
        assertThat(staff[0].onBreak).isFalse()
        assertThat(staff[1].onBreak).isTrue()
    }

    @Test
    fun getActiveStaff_403_por_falta_de_permiso_se_propaga_como_fallo() = runTest {
        coEvery { api.getActiveStaff(venueId) } returns errorResponse<ActiveStaffResponse>(403, "{\"message\":\"Forbidden\"}")

        val result = repo.getActiveStaff(venueId)

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(BackendHttpException::class.java)
    }

    private fun jsonOf(vararg pairs: Pair<String, Any>): JsonObject =
        JsonObject().apply {
            pairs.forEach { (k, v) ->
                when (v) {
                    is Int -> addProperty(k, v)
                    else -> addProperty(k, v.toString())
                }
            }
        }

    private inline fun <reified T> errorResponse(code: Int, body: String = "{}"): Response<T> =
        Response.error(code, body.toResponseBody("application/json".toMediaTypeOrNull()))
}
