package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyDiscountResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.ApplyTableCouponRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableDiscountDto
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AvailableDiscountsResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.CompOrderResult
import com.jaac.avoqado_tpv.features.tables.data.api.dto.DiscountApplyResult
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
 * Fase 1 (2026-08-03) — las acciones que la auditoría de completitud
 * encontró sin UI: `applyDiscount`+`getAvailableDiscounts` /
 * `compOrder` / `moveOrder`. Mismo patrón que `TablesRepositoryPayCashTest`/
 * `TablesRepositoryOpenTableTest`: mocks ESTRICTOS de `api`/`outbox` con
 * `coVerify(exactly = ...)` explícito — nunca un mock relajado que pase en
 * falso.
 */
class TablesRepositoryPhase1ActionsTest {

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
        coEvery { outbox.vivasQueMencionan(any(), any()) } returns emptyList()
        every { outbox.identidadUuid } returns null
        repo = TablesRepository(api, outbox, permissions, mockk(relaxed = true), mockk(relaxed = true))
    }

    // ══════════════════════════════════════════════════════════════════
    // applyDiscount / getAvailableDiscounts
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun applyDiscount_online_exitoso_no_encola_nada() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } returns Response.success(
            ApplyDiscountResponse(data = DiscountApplyResult(amount = BigDecimal("50.00"), newOrderTotal = BigDecimal("450.00"))),
        )

        val result = repo.applyDiscount(venueId, orderId, "d1")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().amount).isEqualTo(BigDecimal("50.00"))
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun applyDiscount_sin_red_encola_APPLY_DISCOUNT_con_discountId() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } throws IOException("sin red")
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.APPLY_DISCOUNT, capture(payloadSlot), any()) } returns "intent-id"

        val result = repo.applyDiscount(venueId, orderId, "d1")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isTrue()
        assertThat(payloadSlot.captured["discountId"].asString).isEqualTo("d1")
    }

    @Test
    fun applyDiscount_rechazo_de_negocio_NUNCA_se_encola() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } returns errorResponse<ApplyDiscountResponse>(400)

        val result = repo.applyDiscount(venueId, orderId, "d1")

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    // hz:nube0000:na12cf2a: la llave del toque, igual que el cargo por servicio (hz:6d7988af:D4).
    @Test
    fun applyDiscount_el_POST_lleva_la_llave_del_toque_y_la_cola_usa_ESE_id() = runTest {
        val identidad = "0a1b2c3d-4e5f-3a6b-8c7d-9e0f1a2b3c4d"
        every { outbox.identidadUuid } returns identidad
        val cuerpo = slot<ApplyDiscountRequest>()
        coEvery { api.applyDiscount(venueId, orderId, capture(cuerpo)) } throws IOException("sin respuesta")
        val id = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.APPLY_DISCOUNT, any(), capture(id)) } returns "intent-id"

        assertThat(repo.applyDiscount(venueId, orderId, "d1").getOrThrow().queued).isTrue()

        val llave = cuerpo.captured.httpOperation!!
        assertThat(llave.deviceId).isEqualTo(identidad)
        assertThat(id.captured).isEqualTo(llave.id)
    }

    @Test
    fun applyDiscount_sin_identidad_el_cuerpo_queda_como_antes() {
        assertThat(com.google.gson.Gson().toJson(ApplyDiscountRequest(discountId = "d1"))).isEqualTo("{\"discountId\":\"d1\"}")
    }

    // hz:552def0b:D1: igual la cortesía de toda la cuenta. Con otro id en la cola, el SERVIDOR volvía a dar la que un gerente ya había quitado.
    @Test
    fun compOrder_de_toda_la_cuenta_lleva_la_llave_del_toque_y_la_cola_usa_ESE_id() = runTest {
        val identidad = "0a1b2c3d-4e5f-3a6b-8c7d-9e0f1a2b3c4d"
        every { outbox.identidadUuid } returns identidad
        val cuerpos = mutableListOf<CompOrderRequest>()
        coEvery { api.compOrder(venueId, orderId, capture(cuerpos), any()) } throws IOException("sin respuesta")
        val ids = mutableListOf<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.COMP_ORDER, any(), capture(ids)) } returns "intent-id"

        repeat(2) { assertThat(repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1").getOrThrow().queued).isTrue() }

        assertThat(cuerpos.map { it.httpOperation!!.deviceId }).containsExactly(identidad, identidad)
        assertThat(ids).isEqualTo(cuerpos.map { it.httpOperation!!.id })
        assertThat(ids.toSet()).hasSize(2) // otro toque, otra llave
    }

    /** Un producto suelto o el PIN del gerente nunca van a la cola: su cuerpo queda como antes. */
    @Test
    fun compOrder_de_un_producto_o_con_PIN_no_lleva_llave() = runTest {
        every { outbox.identidadUuid } returns "0a1b2c3d-4e5f-3a6b-8c7d-9e0f1a2b3c4d"
        val cuerpos = mutableListOf<CompOrderRequest>()
        coEvery { api.compOrder(venueId, orderId, capture(cuerpos), any()) } throws IOException("sin respuesta")

        repo.compOrder(venueId, orderId, listOf("i1"), "Reclamo", "staff-1")
        repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", "tok")

        assertThat(cuerpos.map { it.httpOperation }).containsExactly(null, null)
        assertThat(com.google.gson.Gson().toJson(cuerpos[1])).isEqualTo("{\"itemIds\":[],\"reason\":\"Reclamo\",\"staffId\":\"staff-1\"}")
    }

    /** Sin poder leer la cola no se sabe si ya espera uno: no se manda el segundo. */
    @Test
    fun applyDiscount_con_la_cola_ilegible_no_manda_ni_encola() = runTest {
        coEvery { outbox.vivasQueMencionan(any(), any()) } throws IllegalStateException("cola ilegible")

        assertThat(repo.applyDiscount(venueId, orderId, "d1").isFailure).isTrue()

        coVerify(exactly = 0) { api.applyDiscount(any(), any(), any()) }
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun con_mas_de_500_renglones_la_lista_no_viaja_y_vacia_si() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), null) } throws IOException("sin red")
        val datos = mutableListOf<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.COMP_ORDER, capture(datos), any()) } returns "intent-id"

        repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", vistos = List(501) { "i$it" })
        repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", vistos = emptyList())

        assertThat(datos[0].has("baseItemIds")).isFalse()
        assertThat(datos[1].getAsJsonArray("baseItemIds")).isEmpty()
    }

    // D2 (hz:2a215c44:D2): el reenvío del SERVIDOR sólo sabe APLICAR descuentos de TODA la cuenta; de uno de producto, categoría,
    // grupo o 2x1 sólo contesta «ya está» si al reenviarlo la cuenta ya lo trae (hz:6d7988af:D3). Encolado sin red decía «guardado» y al volver la red
    // salía en «Acciones rechazadas». Ahora se sigue encolando (su fila frena el cobro hasta que se resuelve, Codex r2 #1) y la
    // pantalla dice que no se pudo confirmar y que revise la cuenta (Codex r8: pudo haber llegado), no «guardado».
    @Test
    fun d2_sin_red_un_descuento_que_no_es_de_cuenta_se_encola_y_avisa_que_no_se_pudo_confirmar() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } throws IOException("sin red")
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.APPLY_DISCOUNT, capture(payloadSlot), any()) } returns "intent-id"

        val result = repo.applyDiscount(venueId, orderId, "d2", deCuenta = false)

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.ScopedDiscountRequiresConnectionException::class.java)
        assertThat(result.exceptionOrNull()?.message)
            .isEqualTo("Sin conexión: no pudimos confirmar el descuento. Cuando la cuenta se sincronice, revisa el total: si el descuento falta y todavía corresponde, dalo otra vez.")
        assertThat(payloadSlot.captured["discountId"].asString).isEqualTo("d2")
    }

    @Test
    fun d2_sin_red_un_descuento_de_toda_la_cuenta_se_sigue_dando_por_guardado() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } throws IOException("sin red")
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.APPLY_DISCOUNT, capture(payloadSlot), any()) } returns "intent-id"

        val result = repo.applyDiscount(venueId, orderId, "d1", deCuenta = true)

        assertThat(result.getOrThrow().queued).isTrue()
        assertThat(payloadSlot.captured["discountId"].asString).isEqualTo("d1")
    }

    @Test
    fun d2_un_rechazo_del_servidor_de_un_descuento_que_no_es_de_cuenta_sigue_siendo_el_rechazo() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } returns errorResponse<ApplyDiscountResponse>(400)

        val result = repo.applyDiscount(venueId, orderId, "d2", deCuenta = false)

        assertThat(result.exceptionOrNull()).isInstanceOf(BackendHttpException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun d2_la_lista_dice_cuales_son_de_toda_la_cuenta_y_sin_ambito_cuenta_como_de_cuenta() = runTest {
        coEvery { api.getAvailableDiscounts(venueId, orderId) } returns disponibles(
            """{"success":true,"count":5,"data":[
              {"id":"d1","name":"10 % la cuenta","type":"PERCENTAGE","value":10,"scope":"ORDER","requiresApproval":false,"estimatedSavings":45},
              {"id":"d2","name":"Bebidas 20 %","type":"PERCENTAGE","value":20,"scope":"CATEGORY","requiresApproval":false,"estimatedSavings":9},
              {"id":"d3","name":"Pastel","type":"FIXED_AMOUNT","value":30,"scope":"ITEM","requiresApproval":false,"estimatedSavings":30},
              {"id":"d4","name":"Socios","type":"PERCENTAGE","value":5,"scope":"CUSTOMER_GROUP","requiresApproval":false,"estimatedSavings":22.5},
              {"id":"d5","name":"Servidor viejo","type":"PERCENTAGE","value":5,"requiresApproval":false,"estimatedSavings":22.5}
            ]}""",
        )

        val lista = repo.getAvailableDiscounts(venueId, orderId).getOrThrow()

        assertThat(lista.map { it.deCuenta }).containsExactly(true, false, false, false, true).inOrder()
    }

    @Test
    fun getAvailableDiscounts_mapea_el_dto_completo_a_dominio() = runTest {
        coEvery { api.getAvailableDiscounts(venueId, orderId) } returns Response.success(
            AvailableDiscountsResponse(
                data = listOf(
                    AvailableDiscountDto(
                        id = "d1",
                        name = "Cliente frecuente",
                        type = "PERCENTAGE",
                        value = BigDecimal("10"),
                        requiresApproval = false,
                        estimatedSavings = BigDecimal("45.00"),
                    ),
                ),
                count = 1,
            ),
        )

        val result = repo.getAvailableDiscounts(venueId, orderId)

        assertThat(result.isSuccess).isTrue()
        val discount = result.getOrThrow().single()
        assertThat(discount.id).isEqualTo("d1")
        assertThat(discount.requiresApproval).isFalse()
        assertThat(discount.estimatedSavings).isEqualTo(BigDecimal("45.00"))
    }

    // D51 (hz:b37dd7ea:D51): el SERVIDOR marca con `missingPermission` la cortesía que quien llama no puede dar (la misma regla
    // de su candado `orders:comp`); la terminal la pinta en gris con el texto de ese rechazo. El JSON es el que manda el SERVIDOR.
    private fun disponibles(json: String) =
        Response.success(com.google.gson.Gson().fromJson(json, AvailableDiscountsResponse::class.java))

    @Test
    fun d51_la_cortesia_que_el_servidor_marca_sin_permiso_llega_apagada_con_su_razon() = runTest {
        coEvery { api.getAvailableDiscounts(venueId, orderId) } returns disponibles(
            """{"success":true,"count":2,"data":[
              {"id":"d1","name":"Cliente frecuente","type":"PERCENTAGE","value":10,"scope":"ORDER","description":null,"isAutomatic":false,"requiresApproval":false,"estimatedSavings":45},
              {"id":"d2","name":"Cortesía de la casa","type":"COMP","value":100,"scope":"ORDER","description":null,"isAutomatic":false,"requiresApproval":false,"estimatedSavings":450,"missingPermission":"orders:comp"}
            ]}""",
        )

        val lista = repo.getAvailableDiscounts(venueId, orderId).getOrThrow()

        assertThat(lista.map { it.id }).containsExactly("d1", "d2").inOrder()
        assertThat(lista[0].razonApagado).isNull()
        assertThat(lista[1].razonApagado).isEqualTo("Esta cortesía la da un gerente con su sesión")
    }

    @Test
    fun d51_sin_la_marca_un_servidor_viejo_deja_la_cortesia_como_hoy() = runTest {
        coEvery { api.getAvailableDiscounts(venueId, orderId) } returns disponibles(
            """{"success":true,"count":1,"data":[
              {"id":"d2","name":"Cortesía de la casa","type":"COMP","value":100,"scope":"ORDER","description":null,"isAutomatic":false,"requiresApproval":false,"estimatedSavings":450}
            ]}""",
        )

        val cortesia = repo.getAvailableDiscounts(venueId, orderId).getOrThrow().single()

        assertThat(cortesia.razonApagado).isNull()
    }

    @Test
    fun d51_requiere_aprobacion_sigue_diciendo_lo_de_siempre() = runTest {
        coEvery { api.getAvailableDiscounts(venueId, orderId) } returns disponibles(
            """{"success":true,"count":1,"data":[
              {"id":"d3","name":"Gerencial","type":"COMP","value":100,"scope":"ORDER","requiresApproval":true,"estimatedSavings":450,"missingPermission":"orders:comp"}
            ]}""",
        )

        val gerencial = repo.getAvailableDiscounts(venueId, orderId).getOrThrow().single()

        assertThat(gerencial.razonApagado).isEqualTo("Requiere autorización de gerente")
    }

    // ══════════════════════════════════════════════════════════════════
    // removeDiscount — paridad Android 2026-08-06 (paridad-android-tpv.md,
    // Hallazgo #4): SIEMPRE online, un fallo de red NUNCA se encola — misma
    // asimetría que compOrder(itemIds no vacío) de abajo, no la de
    // applyDiscount de arriba.
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun removeDiscount_online_exitoso_no_encola_nada() = runTest {
        coEvery { api.removeDiscount(venueId, orderId, "d1") } returns Response.success(
            ApplyDiscountResponse(data = DiscountApplyResult(amount = BigDecimal("50.00"), newOrderTotal = BigDecimal("400.00"))),
        )

        val result = repo.removeDiscount(venueId, orderId, "d1")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isFalse()
        assertThat(result.getOrThrow().newOrderTotal).isEqualTo(BigDecimal("400.00"))
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun removeDiscount_sin_red_NUNCA_se_encola_se_propaga_como_necesita_conexion() = runTest {
        // A diferencia de applyDiscount (SÍ tiene intent APPLY_DISCOUNT),
        // "quitar" no tiene equivalente offline en el contrato de 14 tipos —
        // encolarlo silenciosamente sería un intent que el reducer nunca
        // sabría aplicar.
        coEvery { api.removeDiscount(venueId, orderId, "d1") } throws IOException("sin red")

        val result = repo.removeDiscount(venueId, orderId, "d1")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.RemoveDiscountRequiresConnectionException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("conexión")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun removeDiscount_rechazo_de_negocio_se_propaga_tal_cual_nunca_como_necesita_conexion() = runTest {
        // Ej. orden ya pagada, o el descuento ya lo quitó otro dispositivo —
        // esto NO es "necesita internet", es un rechazo real del server.
        coEvery { api.removeDiscount(venueId, orderId, "d1") } returns errorResponse<ApplyDiscountResponse>(400)

        val result = repo.removeDiscount(venueId, orderId, "d1")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(BackendHttpException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    // ── hz:3f9045b4:D3 · cupón tecleado en la mesa: SÓLO en línea, nunca se encola ──

    private suspend fun cupon() = api.applyCoupon(venueId, orderId, ApplyTableCouponRequest("VERANO20"))

    @Test
    fun applyCoupon_online_exitoso_no_encola_nada() = runTest {
        coEvery { cupon() } returns Response.success(
            ApplyDiscountResponse(data = DiscountApplyResult(amount = BigDecimal("20.00"), newOrderTotal = BigDecimal("80.00"))),
        )

        val result = repo.applyCoupon(venueId, orderId, "VERANO20")

        assertThat(result.getOrThrow().queued).isFalse()
        assertThat(result.getOrThrow().newOrderTotal).isEqualTo(BigDecimal("80.00"))
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun applyCoupon_sin_respuesta_NUNCA_se_encola_y_pide_revisar_la_cuenta() = runTest {
        coEvery { cupon() } throws IOException("se perdió la respuesta")

        val result = repo.applyCoupon(venueId, orderId, "VERANO20")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.CuponSinConfirmarException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("Revisa la cuenta")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun applyCoupon_rechazado_dice_el_motivo_del_servidor() = runTest {
        coEvery { cupon() } returns errorResponse<ApplyDiscountResponse>(400, "{\"success\":false,\"error\":\"El cupón ya venció\"}")

        val result = repo.applyCoupon(venueId, orderId, "VERANO20")

        assertThat(result.exceptionOrNull()?.message).isEqualTo("El cupón ya venció")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun applyCoupon_403_usa_el_texto_de_permiso_de_cupones() = runTest {
        coEvery { cupon() } returns
            errorResponse<ApplyDiscountResponse>(403, "{\"message\":\"no\",\"required\":\"coupons:redeem\"}")

        val result = repo.applyCoupon(venueId, orderId, "VERANO20")

        assertThat(result.exceptionOrNull()?.message).isEqualTo("Este cupón lo canjea alguien con permiso de cupones")
    }

    // ══════════════════════════════════════════════════════════════════
    // compOrder — la asimetría: "toda la cuenta" SÍ encola, "artículo
    // puntual" NUNCA (el reducer de replay no acepta itemIds)
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun compOrder_toda_la_cuenta_online_exitoso_no_encola_nada() = runTest {
        coEvery { api.compOrder(venueId, orderId, any()) } returns Response.success(
            CompOrderResponse(data = CompOrderResult(id = orderId, total = BigDecimal.ZERO, version = 2)),
        )

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo del cliente", "staff-1")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isFalse()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun compOrder_toda_la_cuenta_sin_red_encola_COMP_ORDER() = runTest {
        coEvery { api.compOrder(venueId, orderId, any()) } throws IOException("sin red")
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.COMP_ORDER, capture(payloadSlot), any()) } returns "intent-id"

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo del cliente", "staff-1")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isTrue()
        assertThat(payloadSlot.captured["reason"].asString).isEqualTo("Reclamo del cliente")
    }

    /**
     * 🔴 La garantía crítica de dinero de esta acción: el reducer de replay
     * (`COMP_ORDER`) NUNCA lee `itemIds` — encolar una cortesía de artículo
     * puntual aplicaría cortesía a la cuenta ENTERA cuando por fin reproduzca.
     * `compOrder` con `itemIds` no vacío jamás debe llamar `outbox.enqueue`,
     * sin importar la clasificación del fallo.
     */
    @Test
    fun compOrder_articulo_puntual_sin_red_NUNCA_se_encola_se_propaga_con_razon_clara() = runTest {
        coEvery { api.compOrder(venueId, orderId, any()) } throws IOException("sin red")

        val result = repo.compOrder(venueId, orderId, listOf("i1"), "Error de entrada", "staff-1")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.ItemCompRequiresConnectionException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("conexión")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun con_token_y_falla_de_red_no_encola_y_da_NoConfirmada() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), "tok") } throws IOException("sin red")

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", "tok")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.NoConfirmadaException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun con_token_y_429_no_encola_y_da_NoConfirmada() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), "tok") } returns errorResponse<CompOrderResponse>(429, "{\"message\":\"muchas\"}")

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", "tok")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.NoConfirmadaException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun sin_token_y_sin_red_encola_como_hoy() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), null) } throws IOException("sin red")

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1")

        assertThat(result.getOrThrow().queued).isTrue()
        coVerify(exactly = 1) { outbox.enqueue(any(), SyncIntentTypes.COMP_ORDER, any(), any()) }
    }

    @Test
    fun con_token_articulo_y_falla_de_red_da_NoConfirmada_no_ItemCompRequiresConnection() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), "tok") } throws IOException("sin red")

        val result = repo.compOrder(venueId, orderId, listOf("i1"), "Reclamo", "staff-1", "tok")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.NoConfirmadaException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun con_token_y_400_es_no_confirmada_y_no_encola() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), "tok") } returns errorResponse<CompOrderResponse>(400, "{\"message\":\"ya es cortesia\"}")

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", "tok")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.NoConfirmadaException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun con_token_y_500_es_no_confirmada_y_no_encola() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), "tok") } returns errorResponse<CompOrderResponse>(500, "{\"message\":\"boom\"}")

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1", "tok")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.NoConfirmadaException::class.java)
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun applyDiscount_403_usa_el_texto_de_permiso() = runTest {
        coEvery { api.applyDiscount(venueId, orderId, any()) } returns
            errorResponse<ApplyDiscountResponse>(403, "{\"message\":\"no\",\"required\":\"discounts:apply\"}")

        val result = repo.applyDiscount(venueId, orderId, "d1")

        assertThat(result.exceptionOrNull()?.message).isEqualTo("Este descuento lo da alguien con permiso de descuentos")
    }

    @Test
    fun un_403_sale_como_PermisoRequerido_con_su_required() = runTest {
        coEvery { api.compOrder(venueId, orderId, any(), null) } returns
            errorResponse<CompOrderResponse>(403, "{\"message\":\"no\",\"required\":\"orders:comp\",\"overridable\":true}")

        val result = repo.compOrder(venueId, orderId, emptyList(), "Reclamo", "staff-1")

        val e = result.exceptionOrNull() as PermisoRequeridoException
        assertThat(e.required).isEqualTo("orders:comp")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun compOrder_articulo_puntual_rechazo_de_negocio_propaga_el_mensaje_original() = runTest {
        coEvery { api.compOrder(venueId, orderId, any()) } returns errorResponse<CompOrderResponse>(400, "{\"message\":\"El artículo ya está dado de cortesía\"}")

        val result = repo.compOrder(venueId, orderId, listOf("i1"), "Error de entrada", "staff-1")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(BackendHttpException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("ya está dado de cortesía")
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    // ══════════════════════════════════════════════════════════════════
    // moveOrder — SIEMPRE vía intent (sin ruta online), mismo patrón que payCash
    // ══════════════════════════════════════════════════════════════════

    @Test
    fun moveOrder_se_escribe_write_ahead_ANTES_de_intentar_el_replay() = runTest {
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        coVerifyOrder {
            outbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, any(), any())
            outbox.replayNow(venueId, any())
        }
    }

    @Test
    fun moveOrder_ack_ACKED_regresa_queued_false_con_version() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(
                SyncIntentEntity(id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER, payloadJson = "{}"),
                SyncIntentAck(id = idSlot.captured, status = "ACKED", result = jsonOf("orderId" to orderId, "version" to 4)),
            )
        }

        val result = repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        assertThat(result.isSuccess).isTrue()
        val outcome = result.getOrThrow()
        assertThat(outcome.queued).isFalse()
        assertThat(outcome.targetTableId).isEqualTo("mesa-9")
        assertThat(outcome.version).isEqualTo(4)
    }

    @Test
    fun moveOrder_sin_ack_se_ve_como_encolado_NUNCA_error() = runTest {
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        val result = repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().queued).isTrue()
    }

    /** hz:cf2c4372:D6: con el SERVIDOR colgado la hoja se quedaba en gris ~26 s, esperando todo el envío de la cola. */
    @Test
    fun moveOrder_con_el_servidor_colgado_suelta_al_mesero_en_10_s_y_queda_en_la_cola() = runTest {
        coEvery { outbox.replayNow(venueId, any()) } coAnswers { kotlinx.coroutines.delay(60_000) }

        val inicio = testScheduler.currentTime
        val result = repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        assertThat(testScheduler.currentTime - inicio).isEqualTo(SyncOutbox.ESPERA_DE_LA_COLA_MS)
        assertThat(result.getOrThrow().queued).isTrue()
    }

    /** hz:cf2c4372:D6 (Codex r1 #1): el SERVIDOR no contesta en 10 s y otro envío ya guardó el desenlace; se dice ése, no «en la cola». */
    @Test
    fun moveOrder_con_el_servidor_colgado_y_la_fila_ya_aplicada_dice_movida() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers { kotlinx.coroutines.delay(60_000) }
        coEvery { outbox.leer(venueId, any()) } answers {
            SyncIntentEntity(
                id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER, payloadJson = "{}",
                status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"orderId":"o","version":8}""",
            )
        }

        val result = repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        assertThat(result.getOrThrow().queued).isFalse()
        assertThat(result.getOrThrow().version).isEqualTo(8)
    }

    @Test
    fun moveOrder_ack_REJECTED_propaga_MoveOrderRejectedException() = runTest {
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(
                SyncIntentEntity(id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER, payloadJson = "{}"),
                SyncIntentAck(id = idSlot.captured, status = "REJECTED", errorCode = "BUSINESS_RULE", message = "La mesa 9 ya tiene una cuenta abierta"),
            )
        }

        val result = repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.MoveOrderRejectedException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("ya tiene una cuenta")
    }

    @Test
    fun moveOrder_sesion_provisional_manda_localOrderId_en_vez_de_orderId() = runTest {
        val payloadSlot = slot<JsonObject>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, capture(payloadSlot), any()) } returns "intent-id"
        coEvery { outbox.replayNow(venueId, any()) } returns Unit

        repo.moveOrder(venueId, "local-uuid-123", isProvisional = true, targetTableId = "mesa-9")

        assertThat(payloadSlot.captured.has("localOrderId")).isTrue()
        assertThat(payloadSlot.captured["localOrderId"].asString).isEqualTo("local-uuid-123")
        assertThat(payloadSlot.captured.has("orderId")).isFalse()
    }

    @Test
    fun moveOrder_sin_ack_propio_pero_otro_reenvio_ya_lo_rechazo_no_dice_se_sincronizara_solo_hz_ad478f92_D3() = runTest {
        // Codex r1 #4: el trabajador (u otra recarga) procesó la fila antes que este reenvío y guardó el rechazo.
        val idSlot = slot<String>()
        coEvery { outbox.enqueue(venueId, SyncIntentTypes.MOVE_ORDER, any(), capture(idSlot)) } answers { idSlot.captured }
        coEvery { outbox.replayNow(venueId, any()) } returns Unit
        coEvery { outbox.leer(venueId, any()) } answers {
            SyncIntentEntity(
                id = idSlot.captured, venueId = venueId, seq = 1, type = SyncIntentTypes.MOVE_ORDER, payloadJson = "{}",
                status = SyncIntentEntity.STATUS_REJECTED, errorCode = "BUSINESS_RULE", message = "La mesa 9 ya tiene una cuenta abierta",
            )
        }

        val result = repo.moveOrder(venueId, orderId, isProvisional = false, targetTableId = "mesa-9")

        assertThat(result.exceptionOrNull()).isInstanceOf(TablesRepository.MoveOrderRejectedException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("ya tiene una cuenta")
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
