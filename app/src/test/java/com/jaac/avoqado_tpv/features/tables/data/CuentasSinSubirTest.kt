package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.TableOrder
import com.jaac.avoqado_tpv.features.tables.presentation.TableDisplayStatus
import com.jaac.avoqado_tpv.features.tables.presentation.displayStatus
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

    // ─── hz:ad478f92:D3: mover sin red una cuenta que YA tiene folio del SERVIDOR ───

    private fun mover(json: String) = fila(SyncIntentTypes.MOVE_ORDER, json)

    @Test
    fun movida_sin_red_con_folio_el_ultimo_movimiento_manda() {
        val filas = listOf(
            mover("""{"orderId":"orden-1","targetTableId":"m2"}"""),
            mover("""{"orderId":"orden-1","targetTableId":"m3"}"""),
            mover("""{"orderId":"orden-2","targetTableId":"m4"}"""),
            mover("""{"localOrderId":"local-1","targetTableId":"m5"}"""), // ésa la pinta [cuentasSinSubir]
        )
        assertThat(movimientosSinSubir(filas)).containsExactly("orden-1", "m3", "orden-2", "m4")
        // La que se abrió sin red y ya subió: su id real viene de la apertura confirmada.
        assertThat(movimientosSinSubir(filas, idReal = mapOf("local-1" to "orden-9"))).containsEntry("orden-9", "m5")
    }

    @Test
    fun movida_sin_red_con_folio_se_ve_en_la_mesa_nueva_y_la_vieja_libre() {
        val cuenta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1")
        val otra = OpenCheckSummary(id = "orden-7")
        val plano = listOf(
            DiningTable(id = "m1", number = "1", status = "OCCUPIED", currentOrder = TableOrder(id = "orden-1", orderNumber = "ORD-1"), openOrders = listOf(cuenta)),
            DiningTable(id = "m2", number = "2"),
            DiningTable(id = "m3", number = "3", openOrders = listOf(otra)),
        )

        val movido = plano.conCuentasSinSubir(emptyList(), movidas = mapOf("orden-1" to "m2"))
        val (m1, m2, m3) = movido
        assertThat(m1.hasOpenCheck).isFalse()
        assertThat(m1.displayStatus()).isEqualTo(TableDisplayStatus.FREE)
        assertThat(m2.openOrders).containsExactly(cuenta)
        assertThat(m2.primaryCheck?.id).isEqualTo("orden-1")
        assertThat(m3).isEqualTo(plano[2])
        // Repetirlo sobre lo ya pintado no cambia nada.
        assertThat(movido.conCuentasSinSubir(emptyList(), movidas = mapOf("orden-1" to "m2"))).isEqualTo(movido)
    }

    @Test
    fun movida_sin_red_a_una_mesa_que_no_esta_o_de_una_cuenta_que_ya_no_esta_no_inventa_nada() {
        val plano = listOf(DiningTable(id = "m1", number = "1", openOrders = listOf(OpenCheckSummary(id = "orden-1"))))
        // La mesa destino no está en este plano: la cuenta se queda donde el SERVIDOR la tiene.
        assertThat(plano.conCuentasSinSubir(emptyList(), movidas = mapOf("orden-1" to "m9"))).isEqualTo(plano)
        // La cuenta ya no está abierta (otra caja la cobró): no aparece en ningún lado.
        assertThat(plano.conCuentasSinSubir(emptyList(), movidas = mapOf("orden-5" to "m1"))).isEqualTo(plano)
    }

    @Test
    fun salio_de_la_mesa_sin_subir_sólo_por_un_MOVE_ORDER_pendiente_que_sale_de_ESA_mesa_hz_ad478f92_D3() {
        fun fila(tipo: String, json: String) = SyncIntentEntity(id = json.hashCode().toString(), venueId = "v", seq = 1, type = tipo, payloadJson = json)
        val sale = fila(SyncIntentTypes.MOVE_ORDER, """{"orderId":"A","targetTableId":"m2","fromTableId":"m1"}""")
        val vieja = fila(SyncIntentTypes.MOVE_ORDER, """{"orderId":"A","targetTableId":"m2"}""") // de una versión sin fromTableId
        val otra = fila(SyncIntentTypes.OPEN_TABLE, """{"tableId":"m1","localOrderId":"L"}""")

        assertThat(salioDeLaMesaSinSubir(listOf(sale), "m1")).isTrue()
        assertThat(salioDeLaMesaSinSubir(listOf(sale), "m2")).isFalse()
        assertThat(salioDeLaMesaSinSubir(listOf(vieja, otra), "m1")).isFalse()
        assertThat(salioDeLaMesaSinSubir(listOf(fila(SyncIntentTypes.MOVE_ORDER, "no es json")), "m1")).isFalse()
    }
}
