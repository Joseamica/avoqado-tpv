package com.jaac.avoqado_tpv.features.ordering.data.dto

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toOrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.paraCocina
import org.junit.Test

/** hz:3a184f5b:D7: «Imprimir Comanda» de un cobro que manda el POS no lleva el paquete de clases. */
class RenglonDePaqueteTest {
    private fun renglon(nombre: String, extra: String = "") = Gson().fromJson(
        """{"id":"$nombre","orderId":"o1","productId":null,"productName":"$nombre","quantity":1,"unitPrice":85.0,"total":85.0,
            "createdAt":"2026-12-16T10:00:00Z"$extra}""",
        OrderItemDetailDto::class.java,
    ).toOrderItem()

    @Test
    fun `el paquete no va a la cocina y un renglon sin producto si`() {
        val renglones = listOf(renglon("5 clases", ""","creditPackId":"cp1""""), renglon("Shake"), renglon("Latte", ""","creditPackId":null"""))

        assertThat(renglones.paraCocina().map { it.productName }).containsExactly("Shake", "Latte").inOrder()
    }
}
