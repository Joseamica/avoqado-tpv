package com.jaac.avoqado_tpv.features.tables.domain.model

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import org.junit.Test
import java.math.BigDecimal

/**
 * P0 — el dinero real, no `Table.status` (columna denormalizada que se puede
 * desincronizar), es lo único que decide si una mesa está ocupada. Mismo bug
 * y mismo fix que `avoqado-android`/`avoqado-ios` (2026-07-28): mesa M2 traía
 * una orden PENDING de $603.50 con `status = AVAILABLE`, el plano la pintaba
 * LIBRE, un mesero sentaba gente nueva ahí y la cuenta anterior quedaba
 * huérfana — nadie la cobraba. Este archivo es el test que habría atrapado
 * ese bug ANTES de que llegara a un dispositivo real.
 */
class DiningTableTest {

    @Test
    fun D4_Abrir_cuenta_toma_el_primer_lugar_de_barra_libre_que_no_se_haya_intentado() {
        fun barra(n: Int, vararg cuentas: OpenCheckSummary) =
            DiningTable(id = "b$n", number = "Barra $n", isTabSlot = true, openOrders = cuentas.toList())
        val plano = listOf(DiningTable(id = "m1", number = "M1"), barra(10), barra(1, OpenCheckSummary(id = "c", total = BigDecimal("50.00"))), barra(3), barra(2))

        assertThat(plano.lugarLibre()?.id).isEqualTo("b2")
        assertThat(plano.lugarLibre(excepto = setOf("b2"))?.id).isEqualTo("b3")
        assertThat(plano.lugarLibre(excepto = setOf("b2", "b3", "b10"))).isNull()
    }

    // region — hz:9a3fa1e1:D4 (22-dic): cómo se leen los importes y las cuentas

    @Test
    fun D4_los_importes_llevan_coma_y_dos_decimales() {
        assertThat(pesos(BigDecimal("12540"))).isEqualTo("$12,540.00")
        assertThat(pesos(BigDecimal("71.5"))).isEqualTo("$71.50")
        assertThat(pesos(BigDecimal.ZERO)).isEqualTo("$0.00")
    }

    @Test
    fun D5_cada_cuenta_se_llama_por_su_nombre_o_por_su_lugar_en_la_mesa_como_en_el_POS() {
        fun nombres(vararg cuentas: OpenCheckSummary) = DiningTable(id = "m4", number = "4", openOrders = cuentas.toList()).let { mesa -> cuentas.map(mesa::nombreDe) }

        assertThat(nombres(check(id = "a"))).containsExactly("Mesa 4")
        assertThat(nombres(check(id = "a"), check(id = "b"))).containsExactly("Mesa 4", "Mesa 4 - 2").inOrder()
        assertThat(nombres(check(id = "a").copy(name = "  "), check(id = "b").copy(name = " Cumpleaños de Ana "), check(id = "c")))
            .containsExactly("Mesa 4", "Cumpleaños de Ana", "Mesa 4 - 3").inOrder()
    }

    /** La que se ve primero (la de la mesa) no cambia cómo se llaman: el lugar es el de la lista del SERVIDOR, el mismo en todos los aparatos. */
    @Test
    fun D5_el_lugar_no_depende_de_cual_cuenta_se_ve_primero() {
        val mesa = DiningTable(id = "m4", number = "4", currentOrder = order(id = "b"), openOrders = listOf(check(id = "a"), check(id = "b")))

        assertThat(mesa.openChecks.map(mesa::nombreDe)).containsExactly("Mesa 4 - 2", "Mesa 4").inOrder()
    }

    /** 12.5 % se leía «13%», y se cobraba 12.5. */
    @Test
    fun D4_el_porcentaje_no_se_redondea() {
        fun descuento(valor: String) = AvailableDiscount("d", "Promo", "PERCENTAGE", BigDecimal(valor), requiresApproval = false, estimatedSavings = BigDecimal.ZERO)
        fun cargo(valor: String) = AvailableServiceCharge("c", "Servicio", "PERCENTAGE", BigDecimal(valor), taxable = true, autoApplyMinCovers = null)

        assertThat(listOf("12.5", "10.00", "100").map { descuento(it).valueDisplay }).containsExactly("12.5%", "10%", "100%").inOrder()
        assertThat(listOf("12.5", "10.00", "100").map { cargo(it).valueDisplay }).containsExactly("12.5%", "10%", "100%").inOrder()
    }

    // endregion

    private fun order(
        id: String = "order-1",
        orderNumber: String = "A-100",
        total: BigDecimal = BigDecimal("603.50"),
        version: Int = 3,
    ) = TableOrder(id = id, orderNumber = orderNumber, total = total, version = version)

    private fun check(
        id: String,
        orderNumber: String = "",
        total: BigDecimal = BigDecimal.ZERO,
        version: Int = 1,
        waiterName: String? = null,
        createdAt: String? = null,
    ) = OpenCheckSummary(id = id, orderNumber = orderNumber, total = total, version = version, waiterName = waiterName, createdAt = createdAt)

    // region — hasOpenCheck: el dinero manda, en las DOS direcciones

    @Test
    fun mesa_M2_status_AVAILABLE_pero_con_una_orden_PENDING_debe_reportarse_OCUPADA() {
        // El bug real, medido en dispositivo: status miente "libre", el
        // dinero dice lo contrario.
        val m2 = DiningTable(
            id = "m2",
            number = "M2",
            status = "AVAILABLE",
            currentOrder = order(total = BigDecimal("603.50")),
        )

        assertThat(m2.hasOpenCheck).isTrue()
        assertThat(m2.isOccupied).isTrue()
        assertThat(m2.isAvailable).isFalse()
    }

    @Test
    fun status_AVAILABLE_con_openOrders_pero_sin_currentOrder_tambien_es_OCUPADA() {
        // M9-style: dos cuentas abiertas, currentOrderId nunca se llenó.
        val table = DiningTable(
            id = "m9",
            number = "M9",
            status = "AVAILABLE",
            currentOrder = null,
            openOrders = listOf(check(id = "c1"), check(id = "c2")),
        )

        assertThat(table.hasOpenCheck).isTrue()
        assertThat(table.isOccupied).isTrue()
    }

    @Test
    fun drift_inverso_status_OCCUPIED_sin_ninguna_cuenta_abierta_debe_verse_LIBRE() {
        // La otra dirección del mismo bug: el status quedó pegado en OCCUPIED
        // (p.ej. liberar la mesa falló) pero ya no hay dinero vivo. Sin este
        // fix la mesa queda huérfana para siempre — nadie puede sentar gente
        // ahí ni tocar nada.
        val table = DiningTable(
            id = "ghost",
            number = "7",
            status = "OCCUPIED",
            currentOrder = null,
            openOrders = emptyList(),
        )

        assertThat(table.hasOpenCheck).isFalse()
        assertThat(table.isAvailable).isTrue()
        assertThat(table.isOccupied).isFalse()
    }

    // endregion

    // region — RESERVED: la única ocupación legítima sin cuenta

    @Test
    fun reserved_sin_cuenta_gana_como_reservada_y_no_disponible() {
        val table = DiningTable(id = "r1", number = "9", status = "RESERVED")

        assertThat(table.isReserved).isTrue()
        assertThat(table.isAvailable).isFalse()
        assertThat(table.hasOpenCheck).isFalse()
    }

    @Test
    fun reserved_CON_cuenta_abierta_sigue_reportando_ocupada_por_hasOpenCheck() {
        // isOccupied es puro hasOpenCheck — no se apaga por RESERVED.
        val table = DiningTable(
            id = "r2",
            number = "10",
            status = "RESERVED",
            currentOrder = order(),
        )

        assertThat(table.isOccupied).isTrue()
        assertThat(table.isReserved).isTrue()
        assertThat(table.isAvailable).isFalse()
    }

    // endregion

    // region — primaryCheck: el complemento obligatorio de hasOpenCheck

    @Test
    fun primaryCheck_prefiere_la_orden_que_coincide_con_currentOrder_en_openOrders() {
        val matching = check(id = "order-1", orderNumber = "A-100", total = BigDecimal("200.00"), version = 7)
        val table = DiningTable(
            id = "t1",
            number = "1",
            currentOrder = order(id = "order-1", version = 3),
            openOrders = listOf(check(id = "otra"), matching),
        )

        // La versión/total de openOrders manda (fuente de verdad única), no
        // la del puntero currentOrder desactualizado.
        assertThat(table.primaryCheck?.id).isEqualTo("order-1")
        assertThat(table.primaryCheck?.version).isEqualTo(7)
        assertThat(table.primaryCheck?.total).isEqualTo(BigDecimal("200.00"))
    }

    @Test
    fun primaryCheck_cae_a_la_cuenta_mas_antigua_cuando_currentOrder_apunta_a_una_orden_ya_cobrada() {
        // El caso real: se cobró la mitad de un cheque dividido. El server
        // deja `currentOrderId` apuntando a la orden que YA se pagó (no
        // filtra por estado) — sin este fallback, "Pagar" mostraría algo ya
        // cobrado y el mesero no podría llegar al resto.
        val segunda = check(id = "segunda", total = BigDecimal("144.00"))
        val table = DiningTable(
            id = "t2",
            number = "2",
            currentOrder = order(id = "ya-pagada"),
            openOrders = listOf(segunda),
        )

        assertThat(table.primaryCheck?.id).isEqualTo("segunda")
    }

    @Test
    fun primaryCheck_null_cuando_no_hay_ninguna_cuenta_abierta() {
        val table = DiningTable(id = "libre", number = "3", status = "AVAILABLE")

        assertThat(table.primaryCheck).isNull()
    }

    @Test
    fun primaryCheck_construye_desde_currentOrder_si_openOrders_llega_vacio_server_viejo() {
        val table = DiningTable(
            id = "t3",
            number = "4",
            currentOrder = order(id = "solo", orderNumber = "ORD-SOLO", version = 3, total = BigDecimal("89.50")),
            openOrders = emptyList(),
        )

        assertThat(table.primaryCheck?.id).isEqualTo("solo")
        assertThat(table.primaryCheck?.orderNumber).isEqualTo("ORD-SOLO")
        assertThat(table.primaryCheck?.version).isEqualTo(3)
        assertThat(table.primaryCheck?.total).isEqualTo(BigDecimal("89.50"))
    }

    @Test
    fun primaryCheck_cae_a_openOrders_cuando_currentOrder_es_null() {
        val unica = check(id = "viva", total = BigDecimal("144.00"))
        val table = DiningTable(id = "t4", number = "5", currentOrder = null, openOrders = listOf(unica))

        assertThat(table.primaryCheck?.id).isEqualTo("viva")
    }

    // endregion

    // region — totalDisplay de OpenCheckSummary

    @Test
    fun totalDisplay_formatea_a_dos_decimales_con_signo_de_pesos() {
        val c = check(id = "x", total = BigDecimal("144"))
        assertThat(c.totalDisplay).isEqualTo("$144.00")
    }

    // endregion

    // region — hz:d9cc7052:D2: con un abono, el plano, la lista y la ventana dicen lo que FALTA

    private fun conSaldo(id: String, total: String, pagado: String, restante: String) = check(id = id, total = BigDecimal(total))
        .copy(saldo = SaldoDeLaCuenta(total = BigDecimal(total), pagado = BigDecimal(pagado), restante = BigDecimal(restante)))

    @Test
    fun D2_con_un_abono_la_cuenta_dice_lo_que_falta() {
        val c = conSaldo("x", total = "199.00", pagado = "160.00", restante = "39.00")

        assertThat(c.diceRestante).isTrue()
        assertThat(c.porCobrarDisplay).isEqualTo("$39.00")
        assertThat(c.porCobrar).isEqualTo(BigDecimal("39.00"))
    }

    @Test
    fun D2_sin_abono_o_con_un_servidor_viejo_dice_el_total_de_siempre() {
        val sinAbono = conSaldo("x", total = "199.00", pagado = "0", restante = "199")
        val servidorViejo = check(id = "y", total = BigDecimal("199"))

        listOf(sinAbono, servidorViejo).forEach { c ->
            assertThat(c.diceRestante).isFalse()
            assertThat(c.porCobrarDisplay).isEqualTo("$199.00")
            assertThat(c.porCobrar.compareTo(BigDecimal("199"))).isEqualTo(0)
        }
    }

    @Test
    fun D2_manda_el_saldo_de_ver_cuenta_aunque_el_total_guardado_diga_otra_cosa() {
        // Visto con datos de prueba: total guardado $120.00 y «Ver cuenta» en $136.55. Sin esto la ventana diría «$120.00» junto a «Cobrar $136.55».
        val c = conSaldo("x", total = "136.55", pagado = "0", restante = "136.55").copy(total = BigDecimal("120.00"))

        assertThat(c.porCobrarDisplay).isEqualTo("$136.55")
        assertThat(c.textoDeCobrar(importeAlDia = true)).isEqualTo("Cobrar $136.55")
        assertThat(c.diceRestante).isFalse()
    }

    @Test
    fun D2_varias_cuentas_suman_lo_que_falta_de_cada_una() {
        val mesa = DiningTable(
            id = "m8",
            number = "M8",
            openOrders = listOf(conSaldo("a", "199.00", "160.00", "39.00"), check(id = "b", total = BigDecimal("20.00"))),
        )

        assertThat(mesa.openChecksTotalDisplay).isEqualTo("$59.00")
        assertThat(mesa.diceRestante).isTrue()
    }

    @Test
    fun D2_el_json_del_servidor_con_saldo_null_y_sin_saldo_se_lee() {
        fun leer(saldo: String) = Gson().fromJson(
            "{\"id\":\"m1\",\"number\":\"1\",\"openOrders\":[{\"id\":\"o1\",\"total\":199$saldo}]}",
            DiningTable::class.java,
        ).openOrders.single()

        assertThat(leer(",\"saldo\":{\"total\":199,\"pagado\":160,\"restante\":39}").porCobrarDisplay).isEqualTo("$39.00")
        assertThat(leer(",\"saldo\":null").porCobrarDisplay).isEqualTo("$199.00")
        assertThat(leer("").porCobrarDisplay).isEqualTo("$199.00")
    }

    @Test
    fun D2_el_texto_de_cobrar_lleva_importe_solo_si_se_puede_prometer() {
        val conAbono = conSaldo("x", "199.00", "160.00", "39.00")
        val servidorViejo = check(id = "y", total = BigDecimal("199.00"))

        assertThat(conAbono.textoDeCobrar(importeAlDia = true)).isEqualTo("Cobrar $39.00")
        assertThat(conAbono.textoDeCobrar(importeAlDia = false)).isEqualTo("Cobrar")
        assertThat(servidorViejo.textoDeCobrar(importeAlDia = true)).isEqualTo("Cobrar")
    }

    // endregion

    // region — openChecks: TODAS las cuentas de la mesa (D85, 15-nov)
    // La cuenta que la terminal abrió sin red queda APARTE en la misma mesa (SERVIDOR D51/D71) mientras otro
    // mesero ya tenía otra. El plano, la lista y la hoja sólo leían primaryCheck: la de la terminal, con
    // consumo y sin pagar, no se veía ni se podía cobrar desde la TPV.

    @Test
    fun D85_openChecks_trae_las_dos_cuentas_con_la_principal_primero() {
        val deMaria = check(id = "de-maria", orderNumber = "ORD-1", total = BigDecimal("30.00"), waiterName = "María")
        val deLaTerminal = check(id = "de-la-terminal", orderNumber = "ORD-2", total = BigDecimal("20.00"), waiterName = "Cajero")
        // El SERVIDOR las ordena por antigüedad: la de la terminal nació antes (sin red), pero el puntero es la de María.
        val mesa = DiningTable(
            id = "m8",
            number = "M8",
            status = "OCCUPIED",
            currentOrder = order(id = "de-maria", orderNumber = "ORD-1", total = BigDecimal("30.00")),
            openOrders = listOf(deLaTerminal, deMaria),
        )

        assertThat(mesa.openChecks.map { it.id }).containsExactly("de-maria", "de-la-terminal").inOrder()
        assertThat(mesa.openChecksTotal).isEqualTo(BigDecimal("50.00"))
        assertThat(mesa.openChecksTotalDisplay).isEqualTo("$50.00")
    }

    @Test
    fun D85_openChecks_con_una_sola_cuenta_es_la_misma_que_primaryCheck() {
        val unica = check(id = "c1", total = BigDecimal("45.00"))
        val mesa = DiningTable(id = "m5", number = "M5", openOrders = listOf(unica))

        assertThat(mesa.openChecks).containsExactly(unica)
        assertThat(mesa.openChecksTotal).isEqualTo(BigDecimal("45.00"))
    }

    @Test
    fun D85_openChecks_con_un_servidor_viejo_sin_openOrders_cae_al_puntero() {
        val mesa = DiningTable(id = "m1", number = "M1", currentOrder = order(id = "o1", total = BigDecimal("603.50")))

        assertThat(mesa.openChecks.map { it.id }).containsExactly("o1")
        assertThat(mesa.openChecksTotal).isEqualTo(BigDecimal("603.50"))
    }

    @Test
    fun D85_openChecks_vacio_en_una_mesa_libre() {
        val mesa = DiningTable(id = "m2", number = "M2", status = "AVAILABLE")

        assertThat(mesa.openChecks).isEmpty()
        assertThat(mesa.openChecksTotal).isEqualTo(BigDecimal.ZERO)
    }

    @Test
    fun D85_openChecks_con_el_puntero_en_una_cuenta_ya_cobrada_no_la_repite_ni_la_inventa() {
        // El puntero quedó en la cuenta pagada (cheque dividido): sólo cuentan las vivas, sin duplicar la que primaryCheck elige.
        val viva1 = check(id = "v1", total = BigDecimal("10.00"))
        val viva2 = check(id = "v2", total = BigDecimal("15.00"))
        val mesa = DiningTable(
            id = "m3",
            number = "M3",
            currentOrder = order(id = "ya-pagada", total = BigDecimal("99.00")),
            openOrders = listOf(viva1, viva2),
        )

        assertThat(mesa.openChecks.map { it.id }).containsExactly("v1", "v2").inOrder()
        assertThat(mesa.openChecksTotal).isEqualTo(BigDecimal("25.00"))
    }

    // endregion
}
