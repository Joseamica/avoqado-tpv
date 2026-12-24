package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.CuentaSaliendo
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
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
    private fun ronda(valor: String = "85.00") = fila(
        SyncIntentTypes.ADD_ITEMS,
        """{"localOrderId":"local-1","items":[{"productId":"a","quantity":2},{"productId":"b","quantity":1}],"valorLocal":$valor}""",
    )

    private fun leer(filas: List<SyncIntentEntity>) =
        cuentasSinSubir(filas, haceMs = { 120_000L }, horaMs = 600_000L)

    @Test
    fun la_mesa_abierta_sin_red_lleva_sus_productos_su_importe_y_su_tiempo() {
        val cuenta = leer(listOf(abrir, ronda())).single()

        assertThat(cuenta.tableId).isEqualTo("m1")
        assertThat(cuenta.cuenta.id).isEqualTo("local-1")
        assertThat(cuenta.cuenta.itemCount).isEqualTo(3)
        assertThat(cuenta.cuenta.covers).isEqualTo(4)
        assertThat(cuenta.cuenta.porCobrarDisplay).isEqualTo("$85.00")
        assertThat(cuenta.cuenta.createdAt).isEqualTo("1970-01-01T00:08:00Z") // 2 min antes de la hora del plano
    }

    /** hz:d5513640:D2: «Juan» se lee en el plano desde que se abre sin internet, y no se pierde mientras llega el plano nuevo. */
    @Test
    fun D2_la_cuenta_con_nombre_lo_conserva_antes_y_despues_de_subir() {
        val juan = leer(listOf(fila(SyncIntentTypes.OPEN_TABLE, """{"tableId":"m1","covers":2,"localOrderId":"local-1","customerName":"Juan"}""")))
        val sinNombre = leer(listOf(abrir))
        assertThat(juan.single().cuenta.name).isEqualTo("Juan")
        assertThat(sinNombre.single().cuenta.name).isEqualTo("Abierta sin internet")

        fun yaSubio(cuentas: List<CuentaSinSubir>) = listOf(DiningTable(id = "m1", number = "1")).conCuentasSinSubir(cuentas)
            .conCuentasSinSubir(emptyList(), mapOf("local-1" to AperturaConfirmada("orden-1", "ORD-1", 1))).single().openOrders.single().name
        assertThat(yaSubio(juan)).isEqualTo("Juan")
        assertThat(yaSubio(sinNombre)).isNull()
    }

    /** El plano decía «Juan» después de cambiarlo a «Pedro» en «Nombre y personas», y al volver a entrar se guardaba otra vez «Juan». */
    @Test
    fun D2_manda_el_ultimo_nombre_que_le_pusieron_sin_internet() {
        val abrirJuan = fila(SyncIntentTypes.OPEN_TABLE, """{"tableId":"m1","covers":2,"localOrderId":"local-1","customerName":"Juan"}""")
        fun cambia(nombre: String) = fila(SyncIntentTypes.UPDATE_DETAILS, """{"localOrderId":"local-1","name":"$nombre","covers":2}""")

        assertThat(leer(listOf(abrirJuan, ronda(), cambia("Pedro"), ronda())).single().cuenta.name).isEqualTo("Pedro")
        assertThat(leer(listOf(abrirJuan, cambia(""))).single().cuenta.name).isEqualTo("Abierta sin internet")
        val yaSonCinco = fila(SyncIntentTypes.UPDATE_DETAILS, """{"localOrderId":"local-1","covers":5}""")
        assertThat(leer(listOf(abrirJuan, ronda(), yaSonCinco, ronda())).single().cuenta.covers).isEqualTo(5)
    }

    /** Decía «Total $382.00» en una cuenta de $582.00 con $200.00 cobrados (PAX, 23-dic). */
    @Test
    fun D9_con_un_abono_dice_total_pagado_y_restante_y_al_subir_no_arrastra_ese_saldo() {
        val conAbono = leer(listOf(abrir, ronda(), fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":2500}""")))
        val cuenta = conAbono.single().cuenta

        assertThat(cuenta.diceRestante).isTrue()
        assertThat(cuenta.saldo).isEqualTo(SaldoDeLaCuenta(total = BigDecimal("85.00"), pagado = BigDecimal("25.00"), restante = BigDecimal("60.00")))
        assertThat(cuenta.porCobrarDisplay).isEqualTo("$60.00")
        assertThat(leer(listOf(abrir, ronda())).single().cuenta.diceRestante).isFalse()

        val yaSubio = listOf(DiningTable(id = "m1", number = "1")).conCuentasSinSubir(conAbono)
            .conCuentasSinSubir(emptyList(), mapOf("local-1" to AperturaConfirmada("orden-1", "ORD-1", 1))).single().openOrders.single()
        assertThat(yaSubio.diceRestante).isFalse()
        assertThat(yaSubio.porCobrarDisplay).isEqualTo("Actualizando…")
    }

    @Test
    fun una_ronda_sin_su_valor_no_inventa_un_importe() {
        val cuenta = leer(listOf(abrir, ronda("null"))).single().cuenta

        assertThat(cuenta.porCobrarDisplay).isEqualTo("Sin subir")
        assertThat(DiningTable(id = "m1", number = "1", openOrders = listOf(cuenta)).openChecksTotalDisplay).isEqualTo("Sin subir")
    }

    @Test
    fun movida_de_mesa_sale_en_la_nueva_y_la_vieja_espera_hz_ad478f92_D3() {
        val mover = fila(SyncIntentTypes.MOVE_ORDER, """{"localOrderId":"local-1","targetTableId":"m2"}""")
        val filas = listOf(abrir, mover)
        // La cuenta se lee en la mesa donde se abrió; el traslado la pinta en la nueva.
        assertThat(leer(filas).single().tableId).isEqualTo("m1")
        val plano = listOf(DiningTable(id = "m1", number = "1"), DiningTable(id = "m2", number = "2"))
            .conCuentasSinSubir(leer(filas)).conTraslados(trasladosSinSubir(filas))
        assertThat(plano[1].primaryCheck!!.id).isEqualTo("local-1")
        assertThat(plano[0].isAvailable).isFalse()
        assertThat(plano[0].saliendo!!.single().destinoNumero).isEqualTo("2")
    }

    @Test
    fun cancelada_soltada_o_cobrada_completa_ya_no_ocupa_la_mesa() {
        val ronda = ronda()
        val pago = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":8500}""")
        val parcial = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"local-1","amountCents":5000}""")

        assertThat(leer(listOf(abrir, fila(SyncIntentTypes.CANCEL_ORDER, """{"localOrderId":"local-1"}""")))).isEmpty()
        val cancelar = fila(SyncIntentTypes.CANCEL_ORDER, """{"localOrderId":"local-1"}""")
        assertThat(leer(listOf(abrir, ronda, parcial, cancelar))).hasSize(1) // con un abono no se puede cancelar
        assertThat(leer(listOf(abrir, fila(SyncIntentTypes.CLEAR_TABLE, """{"tableId":"m1","localOrderId":"local-1"}""")))).isEmpty()
        assertThat(leer(listOf(abrir, ronda, pago))).isEmpty()
        assertThat(leer(listOf(abrir, ronda, parcial)).single().cuenta.porCobrarDisplay).isEqualTo("$35.00")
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
    fun traslados_sin_subir_en_orden_por_cuenta() {
        val filas = listOf(
            mover("""{"orderId":"orden-1","targetTableId":"m2"}"""),
            mover("""{"orderId":"orden-2","targetTableId":"m4"}"""),
            mover("""{"orderId":"orden-1","targetTableId":"m3"}"""),
            mover("""{"localOrderId":"local-1","targetTableId":"m5"}"""),
            mover("no es json"),
        )
        assertThat(trasladosSinSubir(filas)).containsExactly(
            Traslado("orden-1", listOf("m2", "m3")),
            Traslado("orden-2", listOf("m4")),
            Traslado("local-1", listOf("m5")),
        ).inOrder()
        // La que se abrió sin red y ya subió: su id real viene de la apertura confirmada.
        assertThat(trasladosSinSubir(filas, idReal = mapOf("local-1" to "orden-9")).last()).isEqualTo(Traslado("orden-9", listOf("m5"), local = "local-1"))
    }

    private val cuenta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1")
    private val plano = listOf(
        DiningTable(id = "m1", number = "1", status = "OCCUPIED", currentOrder = TableOrder(id = "orden-1", orderNumber = "ORD-1"), openOrders = listOf(cuenta)),
        DiningTable(id = "m2", number = "2"),
        DiningTable(id = "m3", number = "3", openOrders = listOf(OpenCheckSummary(id = "orden-7"))),
        DiningTable(id = "m4", number = "4"),
    )

    @Test
    fun movida_sin_red_se_ve_en_la_nueva_y_la_vieja_sigue_ocupada_hasta_confirmar() {
        val (m1, m2, m3) = plano.conTraslados(listOf(Traslado("orden-1", listOf("m2"))))

        assertThat(m2.primaryCheck?.id).isEqualTo("orden-1")
        // La 1 no se ofrece para abrir otra cuenta, ni cobra ni enseña la cuenta: dice a dónde se fue.
        assertThat(m1.isAvailable).isFalse()
        assertThat(m1.displayStatus()).isEqualTo(TableDisplayStatus.OCCUPIED)
        assertThat(m1.openChecks).isEmpty()
        assertThat(m1.saliendo).containsExactly(CuentaSaliendo(cuenta, destinoId = "m2", destinoNumero = "2"))
        assertThat(m3).isEqualTo(plano[2])
    }

    @Test
    fun dos_movimientos_seguidos_la_intermedia_tambien_espera() {
        // Si el segundo se rechaza, la cuenta se queda en la 2: tampoco se libera hasta confirmar.
        val movido = plano.conTraslados(listOf(Traslado("orden-1", listOf("m2", "m4"))))
        assertThat(movido[3].primaryCheck?.id).isEqualTo("orden-1")
        assertThat(movido[0].saliendo!!.single().destinoId).isEqualTo("m4")
        assertThat(movido[1].saliendo!!.single().destinoId).isEqualTo("m4")
        assertThat(movido[1].isAvailable).isFalse()

        // Y si regresó a la 1, ahí se ve, y la 2 espera.
        val regreso = plano.conTraslados(listOf(Traslado("orden-1", listOf("m2", "m1"))))
        assertThat(regreso[0].primaryCheck?.id).isEqualTo("orden-1")
        assertThat(regreso[0].enTraslado).isFalse()
        assertThat(regreso[1].saliendo!!.single().destinoId).isEqualTo("m1")
    }

    @Test
    fun la_apertura_sube_entre_dos_lecturas_y_el_traslado_ya_trae_el_id_real_se_pinta_igual_codex_b_r1_H2() {
        // La cuenta abierta sin red se leyó con su id local; su traslado, un instante después, ya con el real: es la misma cuenta.
        val abierta = OpenCheckSummary(id = "local-1", sinSubir = true)
        val plano = listOf(DiningTable(id = "m1", number = "1", openOrders = listOf(abierta)), DiningTable(id = "m2", number = "2"))
        val filas = listOf(mover("""{"localOrderId":"local-1","targetTableId":"m2"}"""))

        val (m1, m2) = plano.conTraslados(trasladosSinSubir(filas, idReal = mapOf("local-1" to "orden-9")))

        assertThat(m2.primaryCheck?.id).isEqualTo("local-1")
        assertThat(m1.isAvailable).isFalse()
        assertThat(m1.saliendo!!.single().destinoId).isEqualTo("m2")
    }

    @Test
    fun lo_que_espera_plano_y_lo_que_sigue_en_la_cola_de_la_misma_cuenta_se_juntan_codex_b_r1_H1() {
        // De la 1 a la 2 (ya subió: espera plano) y de ahí a la 4 (en la cola): la 1 y la 2 esperan, la cuenta se ve UNA vez, en la 4.
        val movido = plano.conTraslados(listOf(Traslado("orden-1", listOf("m2"), actualizando = true), Traslado("orden-1", listOf("m4"))))

        assertThat(movido.flatMap { it.openOrders }.count { it.id == "orden-1" }).isEqualTo(1)
        assertThat(movido[3].primaryCheck?.id).isEqualTo("orden-1")
        assertThat(movido[0].saliendo!!.single()).isEqualTo(CuentaSaliendo(cuenta, destinoId = "m4", destinoNumero = "4"))
        assertThat(movido[1].saliendo!!.single()).isEqualTo(CuentaSaliendo(cuenta, destinoId = "m4", destinoNumero = "4"))
        assertThat(movido[1].isAvailable).isFalse()
    }

    @Test
    fun la_misma_cuenta_con_un_traslado_por_su_id_local_y_otro_por_el_real_se_ve_una_vez_codex_b_r2_1() {
        // Subieron la apertura y el primer movimiento (espera plano, todavía con su id local); el segundo ya va con el id real.
        val movido = plano.conTraslados(
            listOf(Traslado("orden-1", listOf("m2"), actualizando = true, local = "local-1"), Traslado("orden-1", listOf("m4"))),
        )

        assertThat(movido.flatMap { it.openOrders }.count { it.id == "orden-1" }).isEqualTo(1)
        assertThat(movido[3].primaryCheck?.id).isEqualTo("orden-1")
        assertThat(movido[1].saliendo!!.single().destinoId).isEqualTo("m4")
        assertThat(movido[1].isAvailable).isFalse()
    }

    @Test
    fun subieron_la_apertura_y_el_primer_movimiento_y_el_segundo_sigue_la_intermedia_espera_codex_b_r3_1() {
        // Abierta sin red en la 1, movida a la 2 y a la 4. Subieron la apertura y el primer movimiento: el plano ya la trae con su id
        // real, lo que espera plano quedó con el id local y lo que sigue en la cola va con el real y el local. En el SERVIDOR está en la 2.
        val movido = plano.conTraslados(
            listOf(Traslado("local-1", listOf("m2", "m4"), actualizando = true), Traslado("orden-1", listOf("m4"), local = "local-1")),
        )

        assertThat(movido[1].isAvailable).isFalse()
        assertThat(movido[1].saliendo!!.single().destinoId).isEqualTo("m4")
        assertThat(movido.flatMap { it.openOrders }.count { it.id == "orden-1" }).isEqualTo(1)
        assertThat(movido[3].primaryCheck?.id).isEqualTo("orden-1")
    }

    @Test
    fun ya_subio_o_se_rechazo_dice_actualizando() {
        val movido = plano.conTraslados(listOf(Traslado("orden-1", listOf("m2"), actualizando = true)))
        assertThat(movido[0].saliendo!!.single().actualizando).isTrue()
        assertThat(movido[1].primaryCheck?.id).isEqualTo("orden-1")
    }

    @Test
    fun abierta_con_red_sale_en_un_plano_guardado_de_antes_y_moverla_sin_red_protege_su_mesa_hz_ad478f92_D3() {
        // El plano se guardó con la 1 libre; después esta terminal la abrió CON red y, ya sin red, movió la cuenta a la 2.
        val plano = listOf(DiningTable(id = "m1", number = "1"), DiningTable(id = "m2", number = "2"))
        val abierta = OpenCheckSummary(id = "orden-1", orderNumber = "ORD-1", importeDesconocido = true)

        val (m1, m2) = plano.conAbiertasConRed(listOf("m1" to abierta)).conTraslados(listOf(Traslado("orden-1", listOf("m2"))))

        assertThat(m2.primaryCheck?.id).isEqualTo("orden-1")
        assertThat(m1.isAvailable).isFalse()
        assertThat(m1.saliendo).containsExactly(CuentaSaliendo(abierta, destinoId = "m2", destinoNumero = "2"))
    }

    @Test
    fun abierta_con_red_que_el_plano_ya_trae_se_queda_donde_dice_el_plano_y_no_inventa_mesas() {
        val cuenta = OpenCheckSummary(id = "orden-1", total = BigDecimal("30.00"))
        // Otro aparato ya la movió a la 3 y este plano lo dice: manda el plano.
        val plano = listOf(DiningTable(id = "m1", number = "1"), DiningTable(id = "m3", number = "3", openOrders = listOf(cuenta)))

        assertThat(plano.conAbiertasConRed(listOf("m1" to OpenCheckSummary(id = "orden-1")))).isEqualTo(plano)
        assertThat(plano.conAbiertasConRed(listOf("m9" to OpenCheckSummary(id = "orden-2")))).isEqualTo(plano)
    }

    @Test
    fun a_una_mesa_que_no_esta_o_de_una_cuenta_que_ya_no_esta_no_inventa_nada() {
        // La mesa destino no está en este plano: la cuenta se queda donde el SERVIDOR la tiene.
        assertThat(plano.conTraslados(listOf(Traslado("orden-1", listOf("m9"))))).isEqualTo(plano)
        // La cuenta ya no está abierta (otra caja la cobró): no aparece en ningún lado.
        assertThat(plano.conTraslados(listOf(Traslado("orden-5", listOf("m2"))))).isEqualTo(plano)
        // El plano ya la trae en la destino (el SERVIDOR ya lo hizo): no hay nada que esperar.
        val yaMovida = listOf(DiningTable(id = "m1", number = "1"), DiningTable(id = "m2", number = "2", openOrders = listOf(cuenta)))
        assertThat(yaMovida.conTraslados(listOf(Traslado("orden-1", listOf("m2"))))).isEqualTo(yaMovida)
    }
}
