package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderServiceChargeLine
import org.junit.Test
import java.math.BigDecimal

/** hz:2eb4740a:D13: con descuentos de UN producto, a una cuenta separada sin internet se le puede agregar otra ronda. */
class SeparacionDeCuentaTest {

    private val delCafe = OrderDiscountLine("d1", "Hora feliz", BigDecimal("10.00"), itemId = "cafe")
    private val delPan = OrderDiscountLine("d2", "Hora feliz", BigDecimal("6.5"), itemId = "pan")
    private val cuenta = OrderDetail(
        id = "orden-1", subtotal = BigDecimal("82.50"), discountAmount = BigDecimal("16.50"), total = BigDecimal("66"), orderDiscounts = listOf(delCafe, delPan),
    )

    private fun OrderDetail.sinAjustes() = paraSeparar(cobrable = true).sinAjustes

    @Test
    fun D13_solo_con_descuentos_de_un_producto_que_cuadran_no_hay_ajustes_de_la_cuenta() {
        assertThat(cuenta.sinAjustes()).isTrue()
    }

    @Test
    fun D13_cualquier_otra_cuenta_queda_como_antes() {
        val casos = mapOf(
            "uno es de toda la cuenta" to cuenta.copy(orderDiscounts = listOf(delCafe, delPan.copy(itemId = null))),
            "no suman lo que se rebajó" to cuenta.copy(orderDiscounts = listOf(delCafe)),
            "se rebajó sin decir por qué" to cuenta.copy(orderDiscounts = emptyList()),
            "hay algo más en el total" to cuenta.copy(total = BigDecimal("66.01")),
            "trae un cargo" to cuenta.copy(serviceCharges = listOf(OrderServiceChargeLine(id = "s1"))),
            "suma un cargo" to cuenta.copy(serviceChargeAmount = BigDecimal("5.00")),
        )
        for ((caso, otra) in casos) assertWithMessage(caso).that(otra.sinAjustes()).isFalse()
    }
}
