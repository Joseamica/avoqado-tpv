package com.jaac.avoqado_tpv.features.tables.data.sync

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.features.tables.data.EnvioDeRondas
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/**
 * `TableSyncCoordinator` (Plan C, Task 5) — reconcilia `TableSession` con los
 * acks que `SyncOutbox.replayNow` aplica. `SyncOutbox` es un mock ESTRICTO
 * (la vacuous-test trap de este repo: un mock relajado satisfecho por una
 * llamada de construcción, verde durante meses sin proteger nada — ver
 * `TablesRepositoryOfflineTest.kt`), `TableSession` es la clase REAL (sin
 * dependencias, no necesita mock).
 *
 * Dos grupos de tests:
 * 1. `onAck` — la reconciliación pública, literal del plan (Task 5, Step 1),
 *    sin levantar `replayNow`/Room/Retrofit.
 * 2. `replay` — que el wiring hacia `SyncOutbox.replayNow` es correcto y que
 *    el coordinador NUNCA rompe las garantías que `SyncOutbox` (Task 3,
 *    `SyncOutboxReplayTest`, 6/6 verificado en hardware) ya prueba: FIFO,
 *    `RETRY` corta el batch y no muta la sesión, `REJECTED` no muta la
 *    sesión ni descarta la cuarentena.
 */
class TableSyncCoordinatorTest {

    @get:org.junit.Rule val mainDispatcherRule = MainDispatcherRule()

    private val outbox = mockk<SyncOutbox>()
    private lateinit var session: TableSession
    private lateinit var cart: PendingRoundCart
    private lateinit var coordinator: TableSyncCoordinator

    @Before
    fun setUp() {
        clearMocks(outbox)
        session = TableSession()
        cart = PendingRoundCart()
        coordinator = TableSyncCoordinator(outbox, session, cart)
    }

    @Test
    fun el_ack_de_OPEN_TABLE_le_pasa_el_carrito_sin_enviar_a_la_cuenta_real() {
        // Mesa abierta sin red con productos SIN enviar: al volver la red la cuenta recibe su id real y la siguiente
        // carga (`loadCheck` → `ensureOrder(real)`) creía que era OTRA cuenta y vaciaba el carrito (Codex r1, 20-oct).
        session.open(tableId = "mesa-1", localOrderId = "local-1")
        cart.ensureOrder("local-1")
        cart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))

        coordinator.onAck(intentType = SyncIntentTypes.OPEN_TABLE, localOrderId = "local-1", serverOrderId = "real-1")
        cart.ensureOrder(session.current()!!.orderId)

        assertThat(cart.lines.value.map { it.productId }).containsExactly("prod-1")
        // Y OTRA cuenta no ve esos productos.
        cart.ensureOrder("otra-cuenta")
        assertThat(cart.lines.value).isEmpty()
    }

    // region — onAck(): literal del plan (Task 5, Step 1)

    @Test
    fun el_ack_de_OPEN_TABLE_promueve_el_uuid_local_al_orderId_real() {
        val localId = "local-uuid-123"
        session.open(tableId = "mesa-1", localOrderId = localId)

        coordinator.onAck(
            intentType = SyncIntentTypes.OPEN_TABLE,
            localOrderId = localId,
            serverOrderId = "orden-real-456",
            orderNumber = "A-100",
            version = 3,
        )

        val active = session.current()!!
        assertThat(active.orderId).isEqualTo("orden-real-456")
        assertThat(active.isProvisional).isFalse()
        assertThat(active.version).isEqualTo(3)
    }

    @Test
    fun los_intents_posteriores_usan_el_orderId_ya_promovido() {
        val localId = "local-uuid-123"
        session.open(tableId = "mesa-1", localOrderId = localId)
        coordinator.onAck(SyncIntentTypes.OPEN_TABLE, localId, "orden-real-456", version = 1)

        val payload = session.buildAddItemsPayload(emptyList())

        assertThat(payload["orderId"].asString).isEqualTo("orden-real-456")
    }

    @Test
    fun un_ack_OPEN_TABLE_cuyo_localOrderId_no_coincide_con_la_sesion_activa_es_no_op() {
        session.open(tableId = "mesa-1", localOrderId = "local-A")

        coordinator.onAck(SyncIntentTypes.OPEN_TABLE, localOrderId = "local-B", serverOrderId = "orden-otra", version = 1)

        val active = session.current()!!
        assertThat(active.orderId).isEqualTo("local-A")
        assertThat(active.isProvisional).isTrue()
    }

    @Test
    fun un_ack_de_ADD_ITEMS_de_la_sesion_activa_refresca_solo_la_version() {
        session.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-real-456", version = 1, total = BigDecimal("300.0")))

        coordinator.onAck(SyncIntentTypes.ADD_ITEMS, localOrderId = null, serverOrderId = "orden-real-456", version = 5)

        val active = session.current()!!
        assertThat(active.version).isEqualTo(5)
        assertThat(active.total).isEqualTo(BigDecimal("300.0")) // ADD_ITEMS ack no trae total — no debe tocarlo
    }

    @Test
    fun un_ack_de_una_orden_distinta_no_toca_la_sesion_activa() {
        // Otra mesa, u otro dispositivo del mismo venue — nunca debe pisar la sesión local.
        session.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-real-456", version = 1))

        coordinator.onAck(SyncIntentTypes.ADD_ITEMS, localOrderId = null, serverOrderId = "orden-DE-OTRA-MESA", version = 99)

        assertThat(session.current()!!.version).isEqualTo(1)
    }

    @Test
    fun un_ack_con_ambos_campos_pero_intentType_distinto_de_OPEN_TABLE_NO_promueve() {
        // Defensa: solo OPEN_TABLE promueve, aunque por accidente algún otro
        // tipo trajera localOrderId+orderId en su result.
        session.open(tableId = "mesa-1", localOrderId = "local-A")

        coordinator.onAck(SyncIntentTypes.ADD_ITEMS, localOrderId = "local-A", serverOrderId = "orden-real", version = 1)

        assertThat(session.current()!!.orderId).isEqualTo("local-A")
        assertThat(session.current()!!.isProvisional).isTrue()
    }

    // endregion

    // region — replay(): wiring + garantías heredadas de SyncOutbox (FIFO, RETRY, REJECTED)

    @Test
    fun replay_delega_en_SyncOutbox_replayNow_para_el_venue_correcto() = runTest {
        coEvery { outbox.replayNow(any(), any()) } returns Unit

        coordinator.replay("venue-1")

        coVerify(exactly = 1) { outbox.replayNow("venue-1", any()) }
    }

    @Test
    fun los_acks_de_un_batch_se_reconcilian_en_el_MISMO_orden_FIFO_que_entrega_replayNow() = runTest {
        // FIFO: el OPEN_TABLE se procesa ANTES que el ADD_ITEMS que depende de
        // su orderId promovido — si se procesaran fuera de orden, la `version`
        // del ADD_ITEMS (2) nunca aplicaría sobre la orden ya promovida.
        session.open(tableId = "mesa-1", localOrderId = "local-A")
        val openIntent = intentEntity(id = "id-1", type = SyncIntentTypes.OPEN_TABLE)
        val addIntent = intentEntity(id = "id-2", type = SyncIntentTypes.ADD_ITEMS)

        coEvery { outbox.replayNow("venue-1", any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(openIntent, ackAcked(id = "id-1", result = jsonOf("localOrderId" to "local-A", "orderId" to "real-1", "version" to 1)))
            onAck(addIntent, ackAcked(id = "id-2", result = jsonOf("orderId" to "real-1", "version" to 2)))
        }

        coordinator.replay("venue-1")

        val active = session.current()!!
        assertThat(active.orderId).isEqualTo("real-1")
        assertThat(active.isProvisional).isFalse()
        assertThat(active.version).isEqualTo(2)
    }

    @Test
    fun localOrderId_resuelve_para_el_ADD_ITEMS_que_sigue_a_OPEN_TABLE_en_el_mismo_batch() = runTest {
        // Mismo escenario que arriba, visto desde el payload que Task 7
        // construiría para la SIGUIENTE ronda tras este replay: debe usar el
        // orderId real, no el uuid local — prueba end-to-end de la promoción
        // dentro de un solo batch.
        session.open(tableId = "mesa-1", localOrderId = "local-A")
        val openIntent = intentEntity(id = "id-1", type = SyncIntentTypes.OPEN_TABLE)
        val addIntent = intentEntity(id = "id-2", type = SyncIntentTypes.ADD_ITEMS)

        coEvery { outbox.replayNow("venue-1", any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(openIntent, ackAcked(id = "id-1", result = jsonOf("localOrderId" to "local-A", "orderId" to "real-1", "version" to 1)))
            onAck(addIntent, ackAcked(id = "id-2", result = jsonOf("orderId" to "real-1", "version" to 2)))
        }

        coordinator.replay("venue-1")

        val payload = session.buildAddItemsPayload(emptyList())
        assertThat(payload["orderId"].asString).isEqualTo("real-1")
        assertThat(payload.has("localOrderId")).isFalse()
    }

    @Test
    fun un_RETRY_no_muta_la_sesion() = runTest {
        // Refleja lo que SyncOutbox.replayNow YA garantiza (Task 3): el server
        // nunca manda acks después de un RETRY en la misma respuesta — el fake
        // de abajo solo entrega ESE ack, igual que el server real cortaría ahí.
        session.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-real-456", version = 1))
        val addIntent = intentEntity(id = "id-1", type = SyncIntentTypes.ADD_ITEMS)

        coEvery { outbox.replayNow("venue-1", any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(addIntent, SyncIntentAck(id = "id-1", status = "RETRY", errorCode = "VERSION_CONFLICT"))
        }

        coordinator.replay("venue-1")

        assertThat(session.current()!!.version).isEqualTo(1)
    }

    @Test
    fun un_REJECTED_no_muta_la_sesion_activa_ni_descarta_la_cuarentena() = runTest {
        session.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-real-456", version = 1))
        val payIntent = intentEntity(id = "id-1", type = SyncIntentTypes.PAY_CASH)

        coEvery { outbox.replayNow("venue-1", any()) } coAnswers {
            val onAck = secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()
            onAck(payIntent, SyncIntentAck(id = "id-1", status = "REJECTED", errorCode = "TABLE_OWNED_BY_OTHER", message = "otro mesero"))
        }

        coordinator.replay("venue-1")

        val active = session.current()!!
        assertThat(active.orderId).isEqualTo("orden-real-456")
        assertThat(active.version).isEqualTo(1)
        // El coordinador jamás debe descartar una cuarentena por su cuenta — eso es del mesero/gerente (Task 9).
        coVerify(exactly = 0) { outbox.dismissRejected(any(), any()) }
    }

    // endregion

    // region — hz:14c40593:D5 (T2): una cuenta también nace de separar otra. O = la original; K = la llave de la nueva.

    @Test
    fun el_ack_de_separar_le_da_su_id_real_a_la_cuenta_nueva_abierta_y_a_su_carrito() = runTest {
        capturaEnLaCuentaNueva()
        llegaElAckDeSeparar()

        coordinator.replay("venue-1")

        val activa = session.current()!!
        assertThat(listOf(activa.orderId, activa.orderNumber, activa.version, activa.isProvisional, activa.localOrderId))
            .containsExactly("nueva", "A-102", 3, false, "K").inOrder()
        cart.ensureOrder("nueva")
        assertThat(cart.lines.value.map { it.productId }).containsExactly("prod-1")
    }

    @Test
    fun con_la_original_abierta_el_ack_de_separar_no_la_cambia_de_cuenta_y_le_deja_su_version() = runTest {
        val original = TableSession.Active(tableId = "mesa-4", orderId = "O", version = 7)
        session.start(original)
        llegaElAckDeSeparar()

        coordinator.replay("venue-1")

        assertThat(session.current()).isEqualTo(original.copy(version = 8))
    }

    @Test
    fun rechazada_aunque_ya_este_resuelta_lo_capturado_y_la_sesion_regresan_a_la_original() = runTest {
        for (estado in listOf(SyncIntentEntity.STATUS_REJECTED, SyncIntentEntity.STATUS_DISMISSED)) {
            capturaEnLaCuentaNueva()
            laSeparacionQuedo(estado)

            repeat(2) { assertThat(coordinator.regresarSiNoSeSeparo("venue-1", "K")!!.original).isEqualTo("O") } // repetirla no hace nada

            assertThat(session.current()!!.orderId).isEqualTo("O")
            assertThat(session.current()!!.isProvisional).isFalse()
            assertThat(cart.porEnviar.value.map { it.productId to it.quantity }).containsExactly("prod-1" to 1) // sin volver a entrar
        }
    }

    @Test
    fun rechazada_Enviar_ronda_manda_a_la_original_lo_capturado_en_la_nueva() = runTest {
        capturaEnLaCuentaNueva()
        laSeparacionQuedo(SyncIntentEntity.STATUS_REJECTED)
        val repository = mockk<TablesRepository>()
        coEvery { repository.addItems("venue-1", "O", any(), any(), any(), any()) } coAnswers { Result.success(OrderDetail(id = "O", version = 9)) }

        coordinator.regresarSiNoSeSeparo("venue-1", "K")
        val salio = EnvioDeRondas(cart, session, repository, outbox, SaldoDeMesaSinRed(outbox)).enviar("venue-1", session.current()!!)

        assertThat(salio).isTrue()
        coVerify(exactly = 1) { repository.addItems("venue-1", "O", match { ronda -> ronda.single().productId == "prod-1" }, any(), any(), any()) }
        assertThat(cart.porEnviar.value).isEmpty()
    }

    @Test
    fun en_la_cola_o_ya_aceptada_la_cuenta_nueva_se_queda_como_esta() = runTest {
        for (estado in listOf(SyncIntentEntity.STATUS_PENDING, SyncIntentEntity.STATUS_ACKED)) {
            capturaEnLaCuentaNueva()
            laSeparacionQuedo(estado)

            assertThat(coordinator.regresarSiNoSeSeparo("venue-1", "K")).isNull()

            assertThat(session.current()!!.orderId).isEqualTo("K")
            assertThat(cart.porEnviar.value).hasSize(1)
        }
    }

    @Test
    fun rechazada_con_otra_mesa_a_la_vista_pasa_lo_capturado_y_la_sesion_no_se_mueve() = runTest {
        capturaEnLaCuentaNueva()
        laSeparacionQuedo(SyncIntentEntity.STATUS_REJECTED)
        val otra = TableSession.Active(tableId = "mesa-7", orderId = "otra")
        session.start(otra)
        cart.ensureOrder("otra")

        coordinator.regresarSiNoSeSeparo("venue-1", "K")

        assertThat(session.current()).isEqualTo(otra)
        assertThat(cart.porEnviar.value).isEmpty()
        assertThat(cart.tieneSinEnviar("O")).isTrue()
    }

    /** El MESERO separó, entró a la cuenta nueva y capturó algo sin enviarlo. Cada vez, con todo nuevo. */
    private fun capturaEnLaCuentaNueva() {
        setUp()
        session.open(tableId = "mesa-4", localOrderId = "K")
        cart.ensureOrder("K")
        cart.addSimple(productId = "prod-1", name = "Café", unitPrice = BigDecimal("45.00"))
    }

    private fun separacion(estado: String) =
        intentEntity("separar", SyncIntentTypes.SPLIT_ORDER).copy(status = estado, payloadJson = """{"orderId":"O","itemRefs":["i1"],"newLocalOrderId":"K"}""")

    private fun laSeparacionQuedo(estado: String) {
        coEvery { outbox.separacionesQueMencionan("venue-1", "K") } returns listOf(separacion(estado))
    }

    private fun llegaElAckDeSeparar() {
        coEvery { outbox.replayNow("venue-1", any()) } coAnswers {
            secondArg<suspend (SyncIntentEntity, SyncIntentAck) -> Unit>()(
                separacion(SyncIntentEntity.STATUS_PENDING),
                ackAcked("separar", jsonOf("orderId" to "O", "sourceVersion" to 8, "createdOrderId" to "nueva", "createdOrderNumber" to "A-102", "createdVersion" to 3)),
            )
        }
    }

    // endregion

    private fun intentEntity(id: String, type: String) =
        SyncIntentEntity(id = id, venueId = "venue-1", seq = 1, type = type, payloadJson = "{}")

    private fun ackAcked(id: String, result: JsonObject) = SyncIntentAck(id = id, status = "ACKED", result = result)

    private fun jsonOf(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
        pairs.forEach { (key, value) ->
            when (value) {
                is Int -> addProperty(key, value)
                is String -> addProperty(key, value)
                else -> error("tipo no soportado en jsonOf: $value")
            }
        }
    }
}
