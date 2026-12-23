package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import org.junit.Test
import java.math.BigDecimal

/** hz:9a3fa1e1:D4 (22-dic): lo que enseñan «Mover a otra mesa», «Juntar cuentas», «Separar cuenta» y «Cortesía». */
class HojasDeMesasTest {

    private fun mesa(numero: String, area: String? = null, vararg cuentas: OpenCheckSummary) =
        DiningTable(id = "t-$numero", number = numero, areaName = area, openOrders = cuentas.toList())

    private fun cuenta(
        id: String,
        productos: Int = 2,
        pagado: String = "0.00",
        nombre: String? = null,
        mesero: String? = null,
    ) = OpenCheckSummary(
        id = id, orderNumber = "ORD-1700000000$id", total = BigDecimal("100.00"), itemCount = productos, name = nombre, waiterName = mesero,
        saldo = SaldoDeLaCuenta(total = BigDecimal("100.00"), pagado = BigDecimal(pagado), restante = BigDecimal("100.00") - BigDecimal(pagado)),
    )

    @Test
    fun D4_el_mesero_sale_con_su_nombre_y_la_inicial_de_su_apellido() {
        assertThat(listOf("María González", " José  Luis Ruiz ", "Ana").map(::nombreCorto)).containsExactly("María\u00A0G.", "José\u00A0L.", "Ana").inOrder()
    }

    @Test
    fun D4_las_mesas_libres_salen_por_area_y_en_el_orden_en_que_se_cuentan() {
        val mesas = listOf(mesa("M10", "Salón"), mesa("7"), mesa("M2", "Salón"), mesa("T1", "Terraza"), mesa("M1", " "))

        val porArea = mesasPorArea(mesas).map { (area, suyas) -> area to suyas.map { it.number } }

        assertThat(porArea).containsExactly("Salón" to listOf("M2", "M10"), "Terraza" to listOf("T1"), null to listOf("7", "M1")).inOrder()
    }

    @Test
    fun D4_de_una_mesa_con_dos_cuentas_salen_las_dos_y_nunca_la_que_se_esta_viendo() {
        val mesas = listOf(mesa("M10", null, cuenta("101")), mesa("M6", null, cuenta("601"), cuenta("602")), mesa("M2", null, cuenta("201")))

        assertThat(cuentasParaJuntar(mesas, laDeAqui = "101", sinEnviar = { false }).map { it.cuenta.id }).containsExactly("201", "601", "602").inOrder()
    }

    @Test
    fun D4_la_cuenta_que_el_SERVIDOR_no_juntaria_dice_por_que() {
        val sola = mesa("M2")
        assertThat(CuentaParaJuntar(sola, cuenta("1")).motivo).isNull()
        assertThat(CuentaParaJuntar(sola, cuenta("1", pagado = "40.00")).motivo).isEqualTo("Ya tiene un pago")
        assertThat(CuentaParaJuntar(sola, cuenta("1", productos = 0)).motivo).isEqualTo("No tiene productos")
    }

    /** H9: al juntarla se cierra, y lo que esta terminal le capturó sin enviar se quedaba sin cuenta. */
    @Test
    fun hz14c40593_D5_la_cuenta_con_productos_sin_enviar_no_se_junta_y_dice_que_hacer() {
        val mesas = listOf(mesa("M6", null, cuenta("601"), cuenta("602", productos = 0)))

        val (conCafe, vacia) = cuentasParaJuntar(mesas, laDeAqui = "101", sinEnviar = { it == "601" })
        assertThat(conCafe.motivo).isEqualTo("Envía o quita los productos pendientes antes de juntar")
        assertThat(conCafe.detalle).isEqualTo(conCafe.motivo)
        assertThat(vacia.motivo).isEqualTo("No tiene productos")
        // Recién abierta, con su primer producto todavía sin enviar.
        assertThat(cuentasParaJuntar(mesas, laDeAqui = "601", sinEnviar = { true }).single().motivo).isEqualTo(conCafe.motivo)
    }

    @Test
    fun D4_el_nombre_de_la_cuenta_solo_sale_si_hace_falta_para_distinguirla() {
        val una = cuenta("000193", mesero = "María González")
        assertThat(CuentaParaJuntar(mesa("M2", null, una), una).detalle).isEqualTo("2 productos · María\u00A0G.")
        val otra = cuenta("000194")
        assertThat(listOf(una, otra).map { CuentaParaJuntar(mesa("M6", null, una, otra), it).mesaYLugar }).containsExactly("Mesa M6", "Mesa M6 - 2").inOrder()
        val conNombre = cuenta("000195", productos = 1, nombre = "Cumpleaños de Ana")
        assertThat(CuentaParaJuntar(mesa("M2", null, conNombre), conNombre).detalle).isEqualTo("Cumpleaños de Ana · 1 producto")
    }

    @Test
    fun D4_se_cuentan_piezas_y_lo_regalado_no_suma() {
        val cafes = OrderDetailItem(id = "i1", productName = "Café", quantity = 2, total = BigDecimal("90.00"))
        val pan = OrderDetailItem(id = "i2", productName = "Pan", total = BigDecimal("30.00"), isCortesia = true)

        assertThat(contarProductos(listOf(cafes, pan))).isEqualTo("3 productos")
        assertThat(contarProductos(listOf(pan))).isEqualTo("1 producto")
        assertThat(sumaDe(listOf(cafes, pan))).isEqualToIgnoringScale(BigDecimal("90.00"))
    }
}
