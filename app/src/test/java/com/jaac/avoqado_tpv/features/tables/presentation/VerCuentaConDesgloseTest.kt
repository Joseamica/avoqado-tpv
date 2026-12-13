package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderServiceChargeLine
import org.junit.Test
import java.io.File
import java.math.BigDecimal

/**
 * hz:80ad6cb1:D2: «Ver cuenta» de Mesas enseña el desglose (Subtotal, cada descuento, Total) antes de «Pagar», y «Quitar» en
 * «Cobrar» es una palabra con confirmación, no un «−» de 20 dp. Caso real: productos por $85.00, dos descuentos ($5.00 y $8.50),
 * «Pagar · $71.50» sin que la pantalla dijera por qué.
 */
class VerCuentaConDesgloseTest {

    private fun cuenta(pagado: String = "0", falta: String? = null, items: Int = 2) = OrderDetail(
        id = "orden-1",
        subtotal = BigDecimal("85.00"),
        discountAmount = BigDecimal("13.50"),
        total = BigDecimal("71.50"),
        paidAmount = BigDecimal(pagado),
        amountLeft = falta?.let(::BigDecimal),
        items = List(items) { OrderDetailItem(id = "item-$it", productName = "Taco", total = BigDecimal("42.50")) },
        orderDiscounts = listOf(
            OrderDiscountLine(id = "d1", name = "Mesero PIN", amount = BigDecimal("5.00")),
            OrderDiscountLine(id = "d2", name = "Prueba", amount = BigDecimal("8.50")),
        ),
    )

    @Test
    fun la_cuenta_del_servidor_con_productos_enseña_su_desglose() {
        val c = cuenta()
        assertThat(resumenDeVerCuenta(c, isProvisional = false)).isSameInstanceAs(c)
    }

    @Test
    fun una_mesa_abierta_sin_red_aqui_no_enseña_desglose_que_no_tiene() {
        assertThat(resumenDeVerCuenta(cuenta(), isProvisional = true)).isNull()
    }

    @Test
    fun una_cuenta_vacia_o_sin_leer_no_enseña_desglose() {
        assertThat(resumenDeVerCuenta(cuenta(items = 0), isProvisional = false)).isNull()
        assertThat(resumenDeVerCuenta(null, isProvisional = false)).isNull()
    }

    @Test
    fun sin_abono_el_total_sale_una_sola_vez() {
        val c = cuenta(falta = "71.50")
        assertThat(restanteDistintoDelTotal(c, montoDePagar(false, c, null)!!)).isFalse()
        // Un SERVIDOR viejo sin amountLeft: lo que falta es el total, tampoco se repite.
        val vieja = cuenta()
        assertThat(restanteDistintoDelTotal(vieja, montoDePagar(false, vieja, null)!!)).isFalse()
    }

    @Test
    fun con_abono_sale_ya_pagado_y_restante() {
        val c = cuenta(pagado = "40.00", falta = "31.50")
        assertThat(restanteDistintoDelTotal(c, montoDePagar(false, c, null)!!)).isTrue()
    }

    @Test
    fun si_el_servidor_dice_que_falta_otra_cosa_se_enseña_aunque_no_haya_abono() {
        val c = cuenta(falta = "60.00")
        assertThat(restanteDistintoDelTotal(c, montoDePagar(false, c, null)!!)).isTrue()
    }

    @Test
    fun una_cuenta_anulada_o_cobrada_en_otro_aparato_no_enseña_desglose_ni_cobra_su_total_viejo() {
        val anulada = cuenta().copy(status = "CANCELLED")
        assertThat(resumenDeVerCuenta(anulada, isProvisional = false)).isNull()
        assertThat(montoDePagar(false, anulada, null)).isEqualToIgnoringScale("0")
        val cobrada = cuenta().copy(paymentStatus = "PAID")
        assertThat(resumenDeVerCuenta(cobrada, isProvisional = false)).isNull()
        assertThat(montoDePagar(false, cobrada, null)).isEqualToIgnoringScale("0")
    }

    @Test
    fun una_cuenta_anulada_o_cobrada_no_ofrece_Pagar() {
        assertThat(checkoutButtonVisible(readOnlyForPayment = false, isProvisional = false, checkTotal = BigDecimal("100.00"), cerrada = true)).isFalse()
        assertThat(checkoutButtonVisible(readOnlyForPayment = false, isProvisional = false, checkTotal = BigDecimal("100.00"))).isTrue()
    }

    private fun conPropina(subtotal: String, total: String, pagado: String, falta: String) = OrderDetail(
        id = "orden-2",
        subtotal = BigDecimal(subtotal),
        total = BigDecimal(total),
        tipAmount = BigDecimal("10.00"),
        paidAmount = BigDecimal(pagado),
        amountLeft = BigDecimal(falta),
        items = listOf(OrderDetailItem(id = "i1", productName = "Refresco", total = BigDecimal(subtotal))),
    )

    @Test
    fun abono_con_propina_el_total_la_trae_y_la_tarjeta_suma() {
        // Medido en la PAX (14-nov): $50, abono $25 + $10 de propina → Total $60, Ya pagado $35, Restante $25.
        val c = conPropina(subtotal = "50.00", total = "60.00", pagado = "35.00", falta = "25.00")
        val pago = desgloseDelPago(c, BigDecimal("25.00"))
        assertThat(pago.propina).isEqualToIgnoringScale("10")
        assertThat(pago.yaPagado).isEqualToIgnoringScale("35")
    }

    @Test
    fun otra_ronda_despues_del_abono_el_total_ya_no_trae_la_propina_y_la_tarjeta_sigue_sumando() {
        // Codex r2 #2: la ronda de $25 recalcula el Total sin la propina: $75, y lo que falta son $50.
        val c = conPropina(subtotal = "75.00", total = "75.00", pagado = "35.00", falta = "50.00")
        val pago = desgloseDelPago(c, BigDecimal("50.00"))
        assertThat(pago.propina).isNull()
        assertThat(pago.yaPagado).isEqualToIgnoringScale("25") // 75 − 25 = 50: la propina no es parte de la cuenta.
    }

    @Test
    fun sin_abono_no_hay_ya_pagado_ni_propina() {
        val pago = desgloseDelPago(cuenta(), BigDecimal("71.50"))
        assertThat(pago.propina).isNull()
        assertThat(pago.yaPagado).isNull()
    }

    @Test
    fun la_pregunta_de_quitar_enseña_el_importe_vigente_y_se_cierra_si_ya_no_esta() {
        val pendiente = PorQuitar("d2", esCargo = false)
        assertThat(preguntaDeQuitar(pendiente, cuenta())).isEqualTo(PreguntaDeQuitar("¿Quitar el descuento?", "Prueba · -$8.50"))
        // Se releyó la cuenta con la pregunta abierta: el 10 % ahora rebaja $9.00.
        val releida = cuenta().copy(orderDiscounts = listOf(OrderDiscountLine(id = "d2", name = "Prueba", amount = BigDecimal("9.00"))))
        assertThat(preguntaDeQuitar(pendiente, releida)!!.renglon).isEqualTo("Prueba · -$9.00")
        // Lo quitó otro aparato: la pregunta se cierra sin quitar nada.
        assertThat(preguntaDeQuitar(pendiente, cuenta().copy(orderDiscounts = emptyList()))).isNull()
        assertThat(preguntaDeQuitar(pendiente, null)).isNull()
        // La rebaja fija del cobro de vales no se quita desde aquí (D15).
        val fija = cuenta().copy(orderDiscounts = listOf(OrderDiscountLine(id = "d2", name = "Vales", amount = BigDecimal("8.50"), congeladoPorVales = true)))
        assertThat(preguntaDeQuitar(pendiente, fija)).isNull()
    }

    @Test
    fun la_pregunta_de_quitar_un_cargo_no_sirve_para_uno_automatico() {
        val cargo = OrderServiceChargeLine(id = "c1", name = "Servicio", amount = BigDecimal("10.00"))
        val conCargo = cuenta().copy(serviceCharges = listOf(cargo))
        assertThat(preguntaDeQuitar(PorQuitar("c1", esCargo = true), conCargo)).isEqualTo(PreguntaDeQuitar("¿Quitar el cargo?", "Servicio · $10.00"))
        val automatico = cuenta().copy(serviceCharges = listOf(cargo.copy(isAutomatic = true)))
        assertThat(preguntaDeQuitar(PorQuitar("c1", esCargo = true), automatico)).isNull()
    }

    // Cableado: se lee la fuente, como en `TableCheckoutRebajaFijaCableadoTest` (`createComposeRule` sólo está en androidTest).
    private val verCuenta = File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/TableOrderScreen.kt").readText()
    private val cobrar = File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/TableCheckoutScreen.kt").readText()

    @Test
    fun ver_cuenta_pinta_el_desglose_sin_quitar() {
        val bloque = verCuenta.substring(verCuenta.indexOf("resumenDeVerCuenta(check, session.isProvisional)"))
        val llamada = bloque.substring(0, bloque.indexOf("conQuitar = false") + "conQuitar = false".length)
        assertThat(llamada).contains("CheckSummaryCard(")
        assertThat(llamada).contains("remaining = montoDePagar(")
    }

    @Test
    fun quitar_es_una_palabra_con_confirmacion() {
        val renglon = cobrar.substring(cobrar.indexOf("private fun SummaryRow("), cobrar.indexOf("private fun SplitTypeChips("))
        assertThat(renglon).contains("Text(\"Quitar\"")
        assertThat(renglon).doesNotContain("Icons.Default.Remove")

        val tarjeta = cobrar.substring(cobrar.indexOf("internal fun CheckSummaryCard("), cobrar.indexOf("private fun SummaryRow("))
        // El toque del renglón sólo abre la pregunta; quitar de verdad es el botón de la confirmación, con el renglón vigente.
        assertThat(tarjeta).contains("{ porQuitar = PorQuitar(discount.id, esCargo = false) }")
        assertThat(tarjeta).contains("{ porQuitar = PorQuitar(charge.id, esCargo = true) }")
        assertThat(tarjeta).contains("val pregunta = preguntaDeQuitar(pendiente, check)")
        assertThat(tarjeta).contains("TextButton(enabled = !ocupado, onClick = {")
        assertThat(tarjeta).doesNotContain("onRemoveDiscount(discount.id)")
        assertThat(tarjeta).contains("conQuitar && charge.id.isNotBlank()")
        // Codex r1 #3 y r2 #2: «Propina» y «Ya pagado» salen de desgloseDelPago, para que la tarjeta sume.
        assertThat(tarjeta).contains("val pago = desgloseDelPago(check, remaining)")
        assertThat(tarjeta).contains("pago.propina?.let { SummaryRow(label = \"Propina\", amount = it) }")
        assertThat(tarjeta).contains("pago.yaPagado?.let {")
        assertThat(tarjeta).doesNotContain("amount = -check.paidAmount")
    }
}
