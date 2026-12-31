package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.ponDeLaTabla
import com.jaac.avoqado_tpv.features.tables.data.api.dto.AutoDiscountRequest
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/**
 * `PendingRoundCart` (Plan C, Task 7) — el carrito de la ronda en construcción.
 * Dinero SIEMPRE en `BigDecimal` — NUNCA `Double` (P1 del 2026-07-29, ver
 * `avoqado-server/.claude/rules/critical-warnings.md`, "Money = Decimal, Never
 * Float"). Los tests de suma/multiplicación de abajo usan valores que
 * DIVERGEN visiblemente en punto flotante — no son arbitrarios.
 */
class PendingRoundCartTest {

    private lateinit var cart: PendingRoundCart

    @Before
    fun setUp() {
        cart = PendingRoundCart()
    }

    // region — alta simple: agrupa por producto sin modificadores

    @Test
    fun addSimple_agrupa_el_mismo_producto_sumando_cantidad() {
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        assertThat(cart.lines.value).hasSize(1)
        assertThat(cart.lines.value.first().quantity).isEqualTo(2)
        assertThat(cart.itemCount).isEqualTo(2)
    }

    @Test
    fun addSimple_de_productos_distintos_crea_lineas_distintas() {
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.addSimple(productId = "p2", name = "Té", unitPrice = BigDecimal("40.00"))

        assertThat(cart.lines.value).hasSize(2)
    }

    // endregion

    // region — dinero: BigDecimal exacto donde Double diverge (P1 del 2026-07-29)

    @Test
    fun el_total_del_carrito_con_montos_que_divergen_en_double_es_exacto_en_bigdecimal() {
        // Mismo trío que OrderDetailMoneyTest (0.10 + 0.20 + 0.05): en Double
        // da 0.35000000000000003, NO 0.35 exacto.
        cart.addSimple(productId = "p1", name = "A", unitPrice = BigDecimal("0.10"))
        cart.addSimple(productId = "p2", name = "B", unitPrice = BigDecimal("0.20"))
        cart.addSimple(productId = "p3", name = "C", unitPrice = BigDecimal("0.05"))

        assertThat(cart.total).isEqualTo(BigDecimal("0.35"))
        assertThat(cart.total.toPlainString()).isEqualTo("0.35")
    }

    @Test
    fun el_mismo_calculo_en_double_diverge_del_resultado_exacto() {
        // Documenta el bug que este carrito NO tiene: la misma suma en punto
        // flotante no da 0.35 exacto — por eso el carrito nunca usa Double.
        val doubleSum = 0.10 + 0.20 + 0.05
        assertThat(doubleSum).isNotEqualTo(0.35)
    }

    @Test
    fun lineTotal_con_modificador_y_cantidad_es_exacto_donde_double_divergiria() {
        // unitPrice 0.10 + modificador 0.20 = 0.30 por unidad; × 3 = 0.90.
        // En Double: (0.1 + 0.2) * 3 = 0.9000000000000001, NO 0.9 exacto.
        cart.addWithModifiers(
            productId = "p1",
            name = "Agua",
            unitPrice = BigDecimal("0.10"),
            quantity = 3,
            modifiers = listOf(PendingRoundCart.Modifier(id = "m1", name = "Grande", price = BigDecimal("0.20"))),
        )

        val line = cart.lines.value.single()
        assertThat(line.effectiveUnitPrice).isEqualTo(BigDecimal("0.30"))
        assertThat(line.lineTotal).isEqualTo(BigDecimal("0.90"))
        assertThat(line.lineTotal.toPlainString()).isEqualTo("0.90")

        val doubleEquivalent = (0.10 + 0.20) * 3
        assertThat(doubleEquivalent).isNotEqualTo(0.9)
    }

    @Test
    fun addWithModifiers_siempre_crea_su_propia_linea_nunca_se_agrupa() {
        cart.addWithModifiers(
            productId = "p1",
            name = "Agua",
            unitPrice = BigDecimal("30.00"),
            quantity = 1,
            modifiers = listOf(PendingRoundCart.Modifier(id = "m1", name = "Grande", price = BigDecimal("15.00"))),
        )
        cart.addWithModifiers(
            productId = "p1",
            name = "Agua",
            unitPrice = BigDecimal("30.00"),
            quantity = 1,
            modifiers = listOf(PendingRoundCart.Modifier(id = "m1", name = "Grande", price = BigDecimal("15.00"))),
        )

        // A diferencia de addSimple, dos altas idénticas CON modificadores
        // quedan como 2 líneas — el mesero puede querer notas/asientos
        // distintos por unidad más adelante (Task 8/checkout).
        assertThat(cart.lines.value).hasSize(2)
    }

    // endregion

    // region — cantidad / remove / clear

    @Test
    fun updateQuantity_a_cero_o_menos_elimina_la_linea() {
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        val lineId = cart.lines.value.first().lineId

        cart.updateQuantity(lineId, 0)

        assertThat(cart.lines.value).isEmpty()
    }

    @Test
    fun remove_quita_solo_la_linea_indicada() {
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.addSimple(productId = "p2", name = "Té", unitPrice = BigDecimal("40.00"))
        val toRemove = cart.lines.value.first { it.productId == "p1" }.lineId

        cart.remove(toRemove)

        assertThat(cart.lines.value).hasSize(1)
        assertThat(cart.lines.value.first().productId).isEqualTo("p2")
    }

    @Test
    fun clear_vacia_el_carrito() {
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        cart.clear()

        assertThat(cart.lines.value).isEmpty()
        assertThat(cart.total).isEqualTo(BigDecimal.ZERO)
    }

    // endregion

    // region — ensureOrder: aislamiento entre mesas

    @Test
    fun ensureOrder_con_la_misma_orden_no_toca_el_carrito() {
        // Orden real de uso (TableOrderViewModel/TableMenuViewModel.init):
        // ensureOrder SIEMPRE se llama antes de que el mesero pueda tocar el
        // grid — un segundo ensureOrder con la MISMA orden (p.ej. reentrar a
        // la pantalla) no debe pisar lo que ya está en el carrito.
        cart.ensureOrder("order-1")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        cart.ensureOrder("order-1")

        assertThat(cart.lines.value).hasSize(1)
    }

    @Test
    fun ensureOrder_con_OTRA_orden_arranca_vacio_y_al_volver_recupera_lo_suyo() {
        // El mesero salió de la mesa 3 sin enviar y abrió la mesa 7 — sin
        // esto, los productos de la 3 aparecerían en la cuenta de la 7.
        cart.ensureOrder("order-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        cart.ensureOrder("order-7")

        assertThat(cart.lines.value).isEmpty()

        // hz:403fe421:D6: lo de la 3 no se tira en silencio; la 3 sigue diciendo que tiene algo sin enviar y lo recupera al abrirla.
        cart.addSimple(productId = "p2", name = "Té", unitPrice = BigDecimal("30.00"))
        assertThat(cart.tieneSinEnviar("order-3")).isTrue()
        cart.ensureOrder("order-3")
        assertThat(cart.lines.value.map { it.productId }).containsExactly("p1")
        assertThat(cart.tieneSinEnviar("order-7")).isTrue()
    }

    @Test
    fun D6_descartar_una_cuenta_no_toca_lo_de_las_otras() {
        cart.ensureOrder("order-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.ensureOrder("order-7")
        cart.addSimple(productId = "p2", name = "Té", unitPrice = BigDecimal("30.00"))

        cart.clear()

        assertThat(cart.tieneSinEnviar("order-7")).isFalse()
        assertThat(cart.tieneSinEnviar("order-3")).isTrue()
    }

    @Test
    fun D6_si_la_cuenta_real_ya_estaba_abierta_al_confirmarse_lo_guardado_aparece_ahi() {
        cart.ensureOrder("local-3", mesaSinRed = "mesa-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.ensureOrder("real-3") // «Ver cuenta» desde el plano, antes del ack de la apertura
        assertThat(cart.guardadasSinRed()).containsExactly("local-3")
        cart.addSimple(productId = "p2", name = "Té", unitPrice = BigDecimal("30.00"))

        cart.promote("local-3", "real-3")

        assertThat(cart.lines.value.map { it.productId }).containsExactly("p1", "p2").inOrder()
        assertThat(cart.guardadasSinRed()).isEmpty()
    }

    @Test
    fun D6_lo_que_viajo_se_quita_de_SU_cuenta_aunque_ya_se_vea_otra_o_ya_tenga_su_id_real() {
        // Codex r3 #4: el envío de la 3 termina con la 7 en pantalla. Si volviera a salir «Por enviar», se mandaría dos veces.
        cart.ensureOrder("local-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        val ronda = checkNotNull(cart.apartar("local-3"))
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00")) // uno más, ya con el envío en camino
        cart.ensureOrder("order-7")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.promote("local-3", "real-3")

        assertThat(cart.enCamino.value).isEmpty() // es de la 3, no de la 7
        cart.terminar(ronda)

        assertThat(cart.lines.value.single().quantity).isEqualTo(1) // lo de la 7, intacto
        cart.ensureOrder("real-3")
        assertThat(cart.lines.value.single().quantity).isEqualTo(1)
    }

    @Test
    fun D6_con_una_ronda_en_camino_no_se_aparta_otra_de_la_misma_cuenta() {
        cart.ensureOrder("order-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        val ronda = checkNotNull(cart.apartar("order-3"))
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        assertThat(cart.apartar("order-3")).isNull()
        assertThat(cart.porEnviar.value.map { it.quantity }).containsExactly(1, 1)
        assertThat(cart.porEnviar.value.map { it.lineId }.distinct()).hasSize(2) // la lista truena con llaves repetidas
        cart.clear() // salir tira lo capturado, no lo que ya va en camino
        assertThat(cart.porEnviar.value).isEqualTo(ronda.lineas)
    }

    @Test
    fun D6_devuelta_regresa_a_SU_cuenta_aunque_haya_estrenado_su_id_real_y_se_vea_otra() {
        cart.ensureOrder("local-3", mesaSinRed = "mesa-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        val ronda = checkNotNull(cart.apartar("local-3"))
        cart.ensureOrder("order-7")
        assertThat(cart.tieneSinEnviarSinRed("mesa-3")).isTrue()
        cart.promote("local-3", "real-3")

        cart.devolver(ronda)

        assertThat(cart.lines.value).isEmpty()
        cart.ensureOrder("real-3")
        assertThat(cart.lines.value.map { it.productId }).containsExactly("p1")
        assertThat(cart.enCamino.value).isEmpty()
    }

    @Test
    fun D6_una_mesa_abierta_sin_red_se_reconoce_por_su_mesa_hasta_que_tiene_su_id_real() {
        cart.ensureOrder("local-3", mesaSinRed = "mesa-3")
        assertThat(cart.tieneSinEnviarSinRed("mesa-3")).isFalse()
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.ensureOrder("order-7")
        assertThat(cart.tieneSinEnviarSinRed("mesa-3")).isTrue()
        assertThat(cart.tieneSinEnviarSinRed("mesa-7")).isFalse()

        cart.promote("local-3", "real-3")

        assertThat(cart.tieneSinEnviarSinRed("mesa-3")).isFalse()
        assertThat(cart.tieneSinEnviar("real-3")).isTrue()
    }

    @Test
    fun D6_lo_guardado_de_una_mesa_abierta_sin_red_pasa_a_su_cuenta_real() {
        cart.ensureOrder("local-3")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))
        cart.ensureOrder("order-7")

        cart.promote("local-3", "real-3")

        assertThat(cart.tieneSinEnviar("local-3")).isFalse()
        cart.ensureOrder("real-3")
        assertThat(cart.lines.value.map { it.productId }).containsExactly("p1")
    }

    // endregion

    // region — RondaEnCamino.items: shape que espera TablesRepository.addItems

    @Test
    fun ronda_mapea_productId_cantidad_y_modificadores() {
        cart.ensureOrder("order-1")
        cart.addWithModifiers(
            productId = "p1",
            name = "Agua",
            unitPrice = BigDecimal("30.00"),
            quantity = 2,
            modifiers = listOf(PendingRoundCart.Modifier(id = "m1", name = "Grande", price = BigDecimal("15.00"))),
            notes = "sin hielo",
        )

        val requests = cart.apartar("order-1")!!.items

        assertThat(requests).hasSize(1)
        val request = requests.single()
        assertThat(request.productId).isEqualTo("p1")
        assertThat(request.quantity).isEqualTo(2)
        assertThat(request.modifierIds).containsExactly("m1")
        assertThat(request.notes).isEqualTo("sin hielo")
    }

    @Test
    fun ronda_sin_modificadores_manda_modifierIds_null() {
        cart.ensureOrder("order-1")
        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        val request = cart.apartar("order-1")!!.items.single()

        assertThat(request.modifierIds).isNull()
    }

    // endregion

    // region — hz:d9cc7052:D2: «Cobrar» desde la ventana no salta una ronda sin enviar

    @Test
    fun D2_solo_dice_que_hay_algo_sin_enviar_en_la_cuenta_duena_del_carrito() {
        cart.ensureOrder("cuenta-A")
        assertThat(cart.tieneSinEnviar("cuenta-A")).isFalse()

        cart.addSimple(productId = "p1", name = "Café", unitPrice = BigDecimal("45.00"))

        assertThat(cart.tieneSinEnviar("cuenta-A")).isTrue()
        assertThat(cart.tieneSinEnviar("cuenta-B")).isFalse()
    }

    // endregion

    @Test
    fun cada_ronda_por_sincronizar_se_quita_sola_y_solo_de_su_cuenta() {
        // Codex r6 #6 y #7
        fun mandaSinRed(cuenta: String, producto: String, id: String) {
            cart.ensureOrder(cuenta)
            cart.addSimple(productId = producto, name = producto, unitPrice = BigDecimal.TEN)
            cart.terminar(cart.apartar(cuenta)!!, enLaColaComo = id)
        }
        mandaSinRed("A", "café", "r1")
        mandaSinRed("A", "té", "r2")
        mandaSinRed("B", "pan", "r3")

        cart.yaSubieron("A", setOf("r1")) // se está viendo B

        assertThat(cart.porSincronizar.value.map { it.name }).containsExactly("pan")
        cart.ensureOrder("A")
        assertThat(cart.porSincronizar.value.map { it.name }).containsExactly("té")
    }

    @Test
    fun D4_la_ronda_que_ya_entro_no_dice_por_sincronizar_y_sigue_a_la_vista_hasta_leer_la_cuenta() {
        cart.ensureOrder("A")
        cart.addSimple(productId = "café", name = "café", unitPrice = BigDecimal.TEN)
        cart.terminar(cart.apartar("A")!!, enLaColaComo = "r1", yaEntro = true)

        assertThat(cart.porSincronizar.value).isEmpty()
        assertThat(cart.recienEnviadas.value.map { it.name }).containsExactly("café")

        cart.yaSubieron("A", cart.idsPorSincronizar("A"))
        assertThat(cart.recienEnviadas.value).isEmpty()
    }

    /** Auditoría r4 #2: con red lenta la cuenta se relee antes de que conteste el envío, y ya trae la ronda. */
    @Test
    fun D4_la_ronda_que_la_cuenta_ya_trae_no_se_ve_otra_vez_ni_en_camino_ni_al_terminar() {
        cart.ensureOrder("A")
        cart.addSimple(productId = "café", name = "café", unitPrice = BigDecimal.TEN)
        val ronda = cart.apartar("A")!!
        cart.addSimple(productId = "té", name = "té", unitPrice = BigDecimal.TEN)

        cart.yaVienen("A", setOf(ronda.intentId))
        assertThat(cart.porEnviar.value.map { it.name }).containsExactly("té")
        // El envío sigue sin contestar: la siguiente ronda espera.
        assertThat(cart.enCamino.value.map { it.name }).containsExactly("café")
        assertThat(cart.apartar("A")).isNull()

        cart.terminar(ronda, enLaColaComo = ronda.intentId, yaEntro = true)
        assertThat(cart.recienEnviadas.value).isEmpty()
        assertThat(cart.porSincronizar.value).isEmpty()
        assertThat(cart.porEnviar.value.map { it.name }).containsExactly("té")
    }

    /** Auditoría r4 #3: el DUEÑO apagó el aguachile y le subió al taco; el menú guardado todavía no lo sabía. */
    @Test
    fun D4_con_el_menu_nuevo_lo_que_se_agrego_del_guardado_toma_su_precio_o_sale_de_la_ronda() {
        cart.ensureOrder("A")
        cart.addSimple(productId = "agua", name = "Agua", unitPrice = BigDecimal("20.00"))
        cart.addSimple(productId = "taco", name = "Taco", unitPrice = BigDecimal("30.00"))
        repeat(2) { cart.addSimple(productId = "aguachile", name = "Aguachile", unitPrice = BigDecimal("180.00")) }

        val salieron = cart.ponerAlDia(setOf("taco", "aguachile"), listOf(menu("taco", "35.00"))).salieron

        assertThat(salieron).containsExactly("Aguachile")
        // El agua se capturó antes, con un menú del SERVIDOR: se queda como estaba aunque tampoco venga.
        assertThat(cart.lines.value.map { it.name to it.unitPrice }).containsExactly("Agua" to BigDecimal("20.00"), "Taco" to BigDecimal("35.00"))
    }

    // region — «se cobra el precio que vio el cliente» (hz:nube0000:na9926fa)

    @Test
    fun la_ronda_dice_el_precio_que_mostro_en_centavos_y_el_extra_repetido_una_sola_vez_por_unidad() {
        cart.ensureOrder("A")
        val verde = PendingRoundCart.Modifier("verde", "Verde", BigDecimal("10.00"))
        cart.addWithModifiers("taco", "Taco", BigDecimal("35.55"), 3, listOf(verde, verde, PendingRoundCart.Modifier("limon", "Limón")), catalogAt = AYER)

        val item = cart.apartar("A")!!.items.single()

        assertThat(item.modifierIds).containsExactly("verde", "verde", "limon").inOrder()
        assertThat(item.displayedUnitPrice).isEqualTo(3555)
        assertThat(item.displayedModifierPrices).containsExactly("verde", 1000, "limon", 0)
        assertThat(item.catalogAt).isEqualTo(AYER)
    }

    @Test
    fun sin_la_hora_del_menu_la_ronda_solo_dice_el_precio_del_producto() {
        cart.ensureOrder("A")
        cart.addWithModifiers("taco", "Taco", BigDecimal("35.00"), 1, listOf(PendingRoundCart.Modifier("verde", "Verde", BigDecimal("10.00"))))

        val item = cart.apartar("A")!!.items.single()

        assertThat(item.displayedUnitPrice).isEqualTo(3500)
        assertThat(item.displayedModifierPrices).isNull()
        assertThat(item.catalogAt).isNull()
    }

    @Test
    fun el_mismo_producto_se_suma_solo_al_mismo_precio_y_se_queda_con_la_hora_mas_nueva() {
        cart.addSimple("cafe", "Café", BigDecimal("30.00"), AYER)
        cart.addSimple("cafe", "Café", BigDecimal("30"), HOY)
        cart.addSimple("cafe", "Café", BigDecimal("30.00"), AYER)
        cart.addSimple("cafe", "Café", BigDecimal("40.00"), HOY)

        assertThat(cart.lines.value.map { Triple(it.unitPrice.toInt(), it.quantity, it.catalogAt) }).containsExactly(Triple(30, 3, HOY), Triple(40, 1, HOY)).inOrder()
    }

    @Test
    fun lo_que_se_edita_o_regresa_de_un_rechazo_conserva_el_precio_y_su_hora() {
        cart.ensureOrder("A")
        cart.addSimple("cafe", "Café", BigDecimal("30.00"), AYER)
        cart.updateQuantity(cart.lines.value.single().lineId, 2)
        cart.devolver(cart.apartar("A")!!)

        val item = cart.apartar("A")!!.items.single()
        assertThat(listOf(item.quantity, item.displayedUnitPrice, item.catalogAt)).containsExactly(2, 3000, AYER).inOrder()
    }

    /** Codex r1 #1: sin red se cobra en efectivo lo que dice la terminal; si el menú nuevo ya dijo que bajó, cobrar lo de antes es cobrar de más. */
    @Test
    fun al_llegar_un_menu_nuevo_cada_precio_queda_al_mas_bajo_y_lo_que_vio_hace_mas_de_72_horas_ya_no_cuenta() {
        fun renglon(visto: String, extraVisto: String, desde: String?, hoy: String, extraHoy: String): List<Any?> {
            cart.clear()
            val extra = PendingRoundCart.Modifier("m", "Avena", BigDecimal(extraVisto))
            cart.addWithModifiers("cafe", "Café", BigDecimal(visto), 1, listOf(extra, extra), catalogAt = desde)
            cart.ponerAlDia(emptySet(), listOf(menu("cafe", hoy, HOY, extraHoy)))
            return cart.lines.value.single().let { listOf(it.unitPrice.toInt()) + it.modifiers.map { m -> m.price.toInt() } + it.catalogAt }
        }

        assertThat(renglon("50", "10", AYER, hoy = "40", extraHoy = "8")).containsExactly(40, 8, 8, HOY).inOrder()
        assertThat(renglon("50", "10", AYER, hoy = "60", extraHoy = "12")).containsExactly(50, 10, 10, AYER).inOrder()
        // Uno bajó y el otro subió: la hora de antes es la que prueba el extra; el café ya va al de hoy.
        assertThat(renglon("50", "10", AYER, hoy = "40", extraHoy = "12")).containsExactly(40, 10, 10, AYER).inOrder()
        assertThat(renglon("50", "10", "2026-12-22T18:00:00.000Z", hoy = "60", extraHoy = "12")).containsExactly(50, 10, 10, "2026-12-22T18:00:00.000Z").inOrder()
        assertThat(renglon("50", "10", "2026-12-22T17:59:59.000Z", hoy = "60", extraHoy = "12")).containsExactly(60, 12, 12, HOY).inOrder()
        assertThat(renglon("50", "10", null, hoy = "60", extraHoy = "12")).containsExactly(60, 12, 12, HOY).inOrder()
    }

    @Test
    fun un_menu_nuevo_dice_que_precios_ya_no_son_los_que_se_mostraron() {
        val extra = PendingRoundCart.Modifier("m", "Avena", BigDecimal("10"))
        cart.addWithModifiers("cafe", "Café", BigDecimal("50"), 1, listOf(extra, extra), catalogAt = AYER)

        assertThat(cart.ponerAlDia(emptySet(), listOf(menu("cafe", "60", AYER, "12"))).cambios).isEmpty() // subió: sigue el que vio
        val cambios = cart.ponerAlDia(emptySet(), listOf(menu("cafe", "40", HOY, "8"))).cambios
        assertThat(cambios.distinct().map { listOf(it.modifierId, it.displayedUnitPriceCents, it.unitPriceCents) })
            .containsExactly(listOf(null, 5000L, 4000L), listOf("m", 1000L, 800L)).inOrder()
        assertThat(cart.ponerAlDia(emptySet(), listOf(menu("cafe", "40.00", HOY, "8.00"))).cambios).isEmpty() // y no lo repite
    }

    @Test
    fun un_extra_que_el_menu_nuevo_ya_no_trae_se_queda_como_se_pidio() {
        cart.addWithModifiers("cafe", "Café", BigDecimal("50"), 1, listOf(PendingRoundCart.Modifier("otro", "Canela", BigDecimal("5"))), catalogAt = AYER)
        cart.ponerAlDia(emptySet(), listOf(menu("cafe", "50", HOY)))
        val linea = cart.lines.value.single()
        assertThat(linea.modifiers.single().price).isEqualTo(BigDecimal("5"))
        assertThat(linea.catalogAt).isEqualTo(AYER)
    }

    // endregion

    // region — el descuento que se pone solo (hz:2eb4740a:D13)

    private val feliz = AutomaticoDelRenglon("r1", "Hora feliz", 20.0, "firma-1", "2026-12-25T18:59:00Z")

    private fun cafe(automatico: AutomaticoDelRenglon? = feliz) = cart.addSimple("cafe", "Café", BigDecimal("50.00"), HOY, automatico)
    private fun linea() = cart.lines.value.single()

    @Test
    fun D13_el_importe_ya_va_rebajado_y_se_redondea_una_vez_por_renglon() {
        cart.addSimple("te", "Té", BigDecimal("33.33"), automatico = feliz.copy(porcentaje = 12.5))
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("29.16"))

        cart.updateQuantity(linea().lineId, 3)

        // 12.5 % de $99.99 = $12.50. Pieza por pieza serían $12.51.
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("87.49"))
        assertThat(linea().importeCompleto).isEqualTo(BigDecimal("99.99"))
        assertThat(cart.total).isEqualTo(BigDecimal("87.49"))
    }

    @Test
    fun D13_los_extras_tambien_se_rebajan() {
        cart.addWithModifiers("cafe", "Café", BigDecimal("50.00"), 2, listOf(PendingRoundCart.Modifier("m", "Avena", BigDecimal("10.00"))), automatico = feliz)

        assertThat(linea().lineTotal).isEqualTo(BigDecimal("96.00"))
        assertThat(linea().rebajaDelAutomatico).isEqualTo(2400)
    }

    /** Codex código r1 #5: los centavos daban la vuelta en un Int y la ronda valía $40,261.63. */
    @Test
    fun D13_un_importe_enorme_no_da_la_vuelta() {
        cart.addSimple("caro", "Caro", BigDecimal("86000.00"), automatico = feliz)
        cart.updateQuantity(linea().lineId, 500)

        assertThat(linea().lineTotal).isEqualTo(BigDecimal("34400000.00"))
    }

    @Test
    fun D13_dos_toques_con_la_misma_regla_son_un_renglon_y_conserva_la_hora_del_primero() {
        cafe()
        cafe(feliz.copy(agregadoEn = "2026-12-25T18:59:30Z"))

        assertThat(linea().quantity).isEqualTo(2)
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("80.00"))
        assertThat(linea().automatico).isEqualTo(feliz)
    }

    @Test
    fun D13_despues_de_su_hora_o_con_otra_regla_es_otro_renglon() {
        cafe()
        cafe(automatico = null) // ya son las 19:01
        cafe(feliz.copy(porcentaje = 30.0))
        cafe(automatico = null)

        assertThat(cart.lines.value.map { it.quantity to it.lineTotal }).containsExactly(
            1 to BigDecimal("40.00"), 2 to BigDecimal("100.00"), 1 to BigDecimal("35.00"),
        ).inOrder()
    }

    @Test
    fun D13_quitado_la_otra_pieza_se_junta_sin_el_y_volver_a_poner_se_lo_regresa_a_las_dos() {
        cafe()
        cart.quitarAutomatico(linea().lineId, quitar = true)
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("50.00"))

        cafe()
        assertThat(linea().quantity).isEqualTo(2)
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("100.00"))

        cart.quitarAutomatico(linea().lineId, quitar = false)
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("80.00"))
        assertThat(linea().automatico).isEqualTo(feliz)
    }

    @Test
    fun D13_una_pieza_sin_regla_no_se_junta_con_una_a_la_que_se_le_quito() {
        cafe()
        cart.quitarAutomatico(linea().lineId, quitar = true)
        cafe(automatico = null)

        assertThat(cart.lines.value.map { it.quantity }).containsExactly(1, 1)
    }

    @Test
    fun D13_quitar_es_solo_de_ese_renglon_y_la_cantidad_conserva_la_regla() {
        cafe()
        cart.addSimple("te", "Té", BigDecimal("30.00"), HOY, feliz)
        val (cafe, te) = cart.lines.value.map { it.lineId }

        cart.quitarAutomatico(cafe, quitar = true)
        cart.updateQuantity(te, 5)
        cart.updateQuantity(cafe, 2)

        assertThat(cart.lines.value.map { Triple(it.automatico, it.automaticoQuitado, it.lineTotal) }).containsExactly(
            Triple(feliz, true, BigDecimal("100.00")), Triple(feliz, false, BigDecimal("120.00")),
        ).inOrder()
    }

    @Test
    fun D13_si_el_menu_nuevo_baja_el_precio_la_rebaja_sale_del_nuevo() {
        cafe()
        cart.ponerAlDia(emptySet(), listOf(menu("cafe", "40.00", HOY)))

        assertThat(linea().lineTotal).isEqualTo(BigDecimal("32.00"))
        assertThat(linea().automatico).isEqualTo(feliz)
    }

    // hz:2eb4740a:D14: el cliente de la cuenta

    private val pon = ponDeLaTabla()
    private fun cafeDe(grupoId: String?, agregadoEn: String = HOY) = cart.addSimple(
        "cafe", "Café", BigDecimal("50.00"), HOY, pon.para("cafe", "bebidas", 5000, HOY, grupoId), categoryId = "bebidas", agregadoEn = agregadoEn,
    )

    /** Mientras iba en camino la tablet quitó al cliente: al regresar a «Por enviar» ya no es de él. */
    @Test
    fun D14_una_ronda_que_regresa_se_decide_con_el_cliente_de_la_siguiente_lectura() {
        cart.ensureOrder("A")
        cart.cambiarDeCliente("A", "A", pon)
        cafeDe("A")
        val ronda = cart.apartar("A")!!
        cart.cambiarDeCliente("A", null, pon)
        assertThat(ronda.lineas.single().automatico?.id).isEqualTo("A30")

        cart.devolver(ronda)
        cart.cambiarDeCliente("A", null, pon)

        assertThat(linea().automatico?.id).isEqualTo("G10")
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("45.00"))
    }

    @Test
    fun D14_dos_piezas_iguales_se_juntan_con_la_hora_mas_vieja() {
        cafeDe("A", agregadoEn = AYER)
        cafeDe("A", agregadoEn = HOY)

        assertThat(linea().quantity).isEqualTo(2)
        assertThat(linea().agregadoEn).isEqualTo(AYER)
    }

    /** Al renglón de antes se le había quitado el de otro cliente; la pieza nueva no recuerda nada y sí lo puede traer. */
    @Test
    fun D14_una_pieza_nueva_no_se_junta_con_un_renglon_que_recuerda_haber_quitado_otro() {
        cart.cambiarDeCliente("", "B", pon)
        cafeDe("B")
        cart.quitarAutomatico(linea().lineId, quitar = true)
        cart.cambiarDeCliente("", null, pon)
        assertThat(linea().automatico).isNull()

        cart.addSimple("cafe", "Café", BigDecimal("50.00"), HOY, automatico = null, categoryId = "bebidas", agregadoEn = HOY)
        assertThat(cart.lines.value.map { it.quantity to it.automaticosQuitados }).containsExactly(1 to setOf("B15"), 1 to emptySet<String>()).inOrder()

        cart.cambiarDeCliente("", "B", pon)
        assertThat(cart.lines.value.map { it.automatico?.id }).containsExactly(null, "B15").inOrder()
    }

    @Test
    fun D14_uno_quitado_que_todavia_trae_tambien_viaja_como_quitado() {
        cart.ensureOrder("A")
        cafeDe("A")
        cart.quitarAutomatico(linea().lineId, quitar = true)

        val item = cart.apartar("A")!!.items.single()

        assertThat(item.removedAutoDiscounts).containsExactly("A30")
        assertThat(item.addedAt).isEqualTo(HOY)
        assertThat(item.autoDiscount).isNull()
    }

    /** hz:2eb4740a:D14: pesos por pieza. */
    private val diezMenos = feliz.copy(nombre = "Cafés", porcentaje = 0.0, montoCents = 1000)

    @Test
    fun D14_los_pesos_por_pieza_siguen_a_las_piezas_con_mas_y_con_menos() {
        cafe(diezMenos)
        val importes = listOf(3, 4, 1).map { piezas -> cart.updateQuantity(linea().lineId, piezas); linea().lineTotal }

        assertThat(importes).containsExactly(BigDecimal("120.00"), BigDecimal("160.00"), BigDecimal("40.00")).inOrder()
    }

    @Test
    fun D14_un_producto_que_cuesta_menos_queda_en_cero_y_sus_extras_si_se_cobran() {
        cart.addSimple("crema", "Crema", BigDecimal("8.00"), automatico = diezMenos)
        assertThat(linea().lineTotal).isEqualTo(BigDecimal("0.00"))
        assertThat(linea().autoDiscount).isNotNull()

        cart.addWithModifiers("crema", "Crema", BigDecimal("8.00"), 1, listOf(PendingRoundCart.Modifier("m", "Aroma", BigDecimal("5.00"))), automatico = diezMenos)
        assertThat(cart.lines.value.last().lineTotal).isEqualTo(BigDecimal("3.00"))
    }

    @Test
    fun D14_dos_montos_distintos_son_dos_renglones_y_el_mismo_se_junta() {
        cafe(diezMenos)
        cafe(diezMenos.copy(montoCents = 1500))
        cafe(diezMenos)

        assertThat(cart.lines.value.map { it.quantity to it.lineTotal })
            .containsExactly(2 to BigDecimal("80.00"), 1 to BigDecimal("35.00")).inOrder()
    }

    @Test
    fun D13_la_ronda_dice_su_firma_y_su_hora_solo_si_de_verdad_rebaja() {
        cart.ensureOrder("A")
        cafe()
        cart.addSimple("te", "Té", BigDecimal("30.00"), automatico = feliz)
        cart.quitarAutomatico(cart.lines.value.last().lineId, quitar = true)
        cart.addSimple("dulce", "Dulce", BigDecimal("1.00"), automatico = feliz.copy(porcentaje = 0.01))
        cart.addSimple("pan", "Pan", BigDecimal("20.00"))

        val items = cart.apartar("A")!!.items

        assertThat(items.map { it.autoDiscount })
            .containsExactly(AutoDiscountRequest("firma-1", "2026-12-25T18:59:00Z"), null, null, null).inOrder()
        assertThat(items.map { it.displayedUnitPrice }).containsExactly(5000, 3000, 100, 2000).inOrder()
        // Sin descuento, el renglón viaja como lo mandaba la versión anterior.
        assertThat(Gson().toJson(items.last())).isEqualTo("""{"productId":"pan","quantity":1,"displayedUnitPrice":2000}""")
    }

    // endregion

    private fun menu(id: String, precio: String, hora: String? = null, extra: String? = null) = MenuProduct(
        id = id, name = id, price = BigDecimal(precio), catalogAt = hora,
        modifierGroups = listOfNotNull(extra?.let { MenuModifierGroup("g", "Leche", modifiers = listOf(MenuModifier("m", "Avena", BigDecimal(it)))) }),
    )

    private companion object {
        const val AYER = "2026-12-24T18:00:00.000Z"
        const val HOY = "2026-12-25T18:00:00.000Z"
    }
}
