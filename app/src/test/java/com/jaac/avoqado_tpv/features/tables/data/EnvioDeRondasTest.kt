package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AddOrderItemRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AutoDiscountRequest
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/** hz:2eb4740a:D13: la ronda con un descuento que se puso solo, por la cola (mesa abierta sin red) y en línea. */
@OptIn(ExperimentalCoroutinesApi::class)
class EnvioDeRondasTest {

    private val repository = mockk<TablesRepository>()
    private val outbox = mockk<SyncOutbox>()
    private val carrito = PendingRoundCart()
    private val sesion = TableSession()
    private val envio by lazy { EnvioDeRondas(carrito, sesion, repository, outbox) }
    private val regla = AutomaticoDelRenglon("r1", "Hora feliz", 12.5, "firma-1", "2026-12-29T18:59:00Z")

    @Before
    fun preparar() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun soltar() = soltarMain()

    @Test
    fun D13_la_mesa_abierta_sin_red_vale_lo_rebajado_renglon_por_renglon() {
        sesion.open(tableId = "mesa-1", localOrderId = "local-1")
        carrito.ensureOrder("local-1")
        // Cada uno: 12.5 % de $33.33 = $4.17 ⇒ $29.16. Sobre la suma ($66.66) serían $8.33 y un centavo más.
        listOf("cafe", "te").forEach { carrito.addSimple(it, it, BigDecimal("33.33"), automatico = regla) }
        carrito.addSimple("pan", "Pan", BigDecimal("20.00"))
        val payload = slot<JsonObject>()
        coEvery { outbox.enqueue(VENUE, SyncIntentTypes.ADD_ITEMS, capture(payload), any()) } returns "ronda-1"

        assertThat(envio.enviar(VENUE, sesion.current()!!)).isTrue()

        assertThat(payload.captured[SyncOutbox.VALOR_LOCAL].asBigDecimal).isEqualTo(BigDecimal("78.32"))
        val renglones = payload.captured["items"].asJsonArray.map { it.asJsonObject }
        assertThat(renglones.map { it["autoDiscount"]?.toString() }).containsExactly(
            """{"firma":"firma-1","addedAt":"2026-12-29T18:59:00Z"}""", """{"firma":"firma-1","addedAt":"2026-12-29T18:59:00Z"}""", null,
        ).inOrder()
        assertThat(renglones.first()["displayedUnitPrice"].asInt).isEqualTo(3333) // el precio sigue completo
    }

    @Test
    fun D13_una_ronda_que_el_SERVIDOR_rechaza_vuelve_con_su_quitar_y_sin_el_ya_entra() {
        sesion.start(TableSession.Active(tableId = "mesa-1", orderId = "orden-1"))
        carrito.ensureOrder("orden-1")
        carrito.addSimple("cafe", "Café", BigDecimal("50.00"), automatico = regla)
        envio.cuentaALaVista = { "orden-1" }
        val mandados = mutableListOf<List<AddOrderItemRequest>>()
        coEvery { repository.addItems(VENUE, "orden-1", capture(mandados), any(), any(), any()) } returnsMany listOf(
            Result.failure(BackendHttpException(400, "Un descuento de esta ronda no se pudo comprobar. Quítalo y vuelve a enviarla.", errorCode = "AUTO_DISCOUNT_INVALIDO")),
            Result.success(OrderDetail(id = "orden-1", version = 2)),
        )
        coEvery { outbox.dismissRejected(any(), any()) } returns true

        envio.enviar(VENUE, sesion.current()!!)

        val devuelto = carrito.lines.value.single()
        assertThat(devuelto.automatico).isEqualTo(regla)
        carrito.quitarAutomatico(devuelto.lineId, quitar = true)
        envio.enviar(VENUE, sesion.current()!!)

        assertThat(mandados.map { it.single().autoDiscount }).containsExactly(AutoDiscountRequest("firma-1", "2026-12-29T18:59:00Z"), null).inOrder()
        assertThat(carrito.lines.value).isEmpty()
        coVerify(exactly = 1) { outbox.dismissRejected(any(), any()) }
    }

    private companion object {
        const val VENUE = "venue-1"
    }
}
