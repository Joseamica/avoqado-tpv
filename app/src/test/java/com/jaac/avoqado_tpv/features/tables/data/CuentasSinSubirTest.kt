package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import org.junit.Test
import java.math.BigDecimal

/** hz:403fe421:D5: la mesa que se abrió sin red se ve ocupada en el plano de esa terminal. */
class CuentasSinSubirTest {

    private var seq = 0L
    private fun fila(tipo: String, json: String) =
        SyncIntentEntity(id = "i${++seq}", venueId = "v", seq = seq, type = tipo, payloadJson = json, createdAt = 1_000L)

    private val abrir = fila(SyncIntentTypes.OPEN_TABLE, """{"tableId":"m1","covers":4,"localOrderId":"local-1"}""")
    private fun ronda() = fila(SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"local-1","items":[{"productId":"a","quantity":2},{"productId":"b","quantity":1}]}""")

    private fun leer(filas: List<SyncIntentEntity>, rondas: Map<String, BigDecimal> = emptyMap()) =
        cuentasSinSubir(filas, rondasDe = { if (it == "local-1") rondas else emptyMap() }, haceMs = { 120_000L }, horaMs = 600_000L)

    @Test
    fun la_mesa_abierta_sin_red_lleva_sus_productos_su_importe_y_su_tiempo() {
        val ronda = ronda()
        val cuenta = leer(listOf(abrir, ronda), mapOf(ronda.id to BigDecimal("85.00"))).single()

        assertThat(cuenta.tableId).isEqualTo("m1")
        assertThat(cuenta.cuenta.id).isEqualTo("local-1")
        assertThat(cuenta.cuenta.itemCount).isEqualTo(3)
        assertThat(cuenta.cuenta.covers).isEqualTo(4)
        assertThat(cuenta.cuenta.porCobrarDisplay).isEqualTo("$85.00")
        assertThat(cuenta.cuenta.createdAt).isEqualTo("1970-01-01T00:08:00Z") // 2 min antes de la hora del plano
    }

    @Test
    fun si_la_app_se_reinicio_no_inventa_un_importe() {
        val cuenta = leer(listOf(abrir, ronda())).single().cuenta

        assertThat(cuenta.porCobrarDisplay).isEqualTo("Sin subir")
        assertThat(DiningTable(id = "m1", number = "1", openOrders = listOf(cuenta)).openChecksTotalDisplay).isEqualTo("Sin subir")
    }

    @Test
    fun movida_de_mesa_sale_en_la_nueva() {
        val mover = fila(SyncIntentTypes.MOVE_ORDER, """{"localOrderId":"local-1","targetTableId":"m2"}""")
        assertThat(leer(listOf(abrir, mover)).single().tableId).isEqualTo("m2")
    }

    @Test
    fun cancelada_soltada_o_cobrada_completa_ya_no_ocupa_la_mesa() {
        val ronda = ronda()
        val pago = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":8500}""")
        val parcial = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":5000}""")
        val valor = mapOf(ronda.id to BigDecimal("85.00"))

        assertThat(leer(listOf(abrir, fila(SyncIntentTypes.CANCEL_ORDER, """{"localOrderId":"local-1"}""")))).isEmpty()
        val cancelar = fila(SyncIntentTypes.CANCEL_ORDER, """{"localOrderId":"local-1"}""")
        assertThat(leer(listOf(abrir, ronda, parcial, cancelar), valor)).hasSize(1) // con un abono no se puede cancelar
        assertThat(leer(listOf(abrir, fila(SyncIntentTypes.CLEAR_TABLE, """{"tableId":"m1","localOrderId":"local-1"}""")))).isEmpty()
        assertThat(leer(listOf(abrir, ronda, pago), valor)).isEmpty()
        assertThat(leer(listOf(abrir, ronda, parcial), valor).single().cuenta.porCobrarDisplay).isEqualTo("$35.00")
    }

    @Test
    fun al_confirmarse_se_queda_con_su_id_real_y_al_rechazarse_se_quita() {
        val provisional = CuentaSinSubir("m1", OpenCheckSummary(id = "local-1", sinSubir = true))
        val ajena = OpenCheckSummary(id = "orden-9")
        val plano = listOf(DiningTable(id = "m1", number = "1", openOrders = listOf(ajena))).conCuentasSinSubir(listOf(provisional))
        assertThat(plano.single().openOrders.map { it.id }).containsExactly("orden-9", "local-1").inOrder()

        val confirmada = plano.conCuentasSinSubir(emptyList(), mapOf("local-1" to AperturaConfirmada("orden-1", "ORD-1", 3))).single().openOrders
        assertThat(confirmada.map { it.id }).containsExactly("orden-9", "orden-1").inOrder()
        assertThat(confirmada.last().sinSubir).isFalse()
        assertThat(confirmada.last().porCobrarDisplay).isEqualTo("Actualizando…") // pudo caer en una cuenta con más consumo
        assertThat(plano.conCuentasSinSubir(emptyList()).single().openOrders).containsExactly(ajena)

        // Codex r9 #3: el plano ya la trae en la mesa a donde la movieron.
        val movida = plano + DiningTable(id = "m2", number = "2", openOrders = listOf(OpenCheckSummary(id = "orden-1")))
        assertThat(movida.conCuentasSinSubir(emptyList(), mapOf("local-1" to AperturaConfirmada("orden-1", "ORD-1", 3))).map { m -> m.openOrders.map { it.id } })
            .containsExactly(listOf("orden-9"), listOf("orden-1")).inOrder()
    }
}
