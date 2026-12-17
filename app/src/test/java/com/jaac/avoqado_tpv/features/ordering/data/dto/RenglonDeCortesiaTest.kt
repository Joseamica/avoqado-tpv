package com.jaac.avoqado_tpv.features.ordering.data.dto

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toOrderItem
import org.junit.Test

/** hz:ee23ca90:D2: «Ver detalles de la venta» lee la cuenta del SERVIDOR; sin la marca, la cortesía salía a su precio. */
class RenglonDeCortesiaTest {
    private fun renglon(extra: String = "") = Gson().fromJson(
        """{"id":"r1","orderId":"o1","productId":"p1","productName":"Pan","quantity":1,"unitPrice":10.0,"total":10.0,
            "notes":null,"createdAt":"2026-12-16T10:00:00Z","sentToKitchenAt":null$extra}""",
        OrderItemDetailDto::class.java,
    ).toOrderItem()

    @Test
    fun `la cortesia del SERVIDOR llega marcada`() {
        assertThat(renglon(""","isCortesia":true""").isCortesia).isTrue()
    }

    @Test
    fun `un renglon sin la marca, o de un SERVIDOR viejo, no es cortesia`() {
        assertThat(renglon(""","isCortesia":false""").isCortesia).isFalse()
        assertThat(renglon().isCortesia).isFalse()
    }
}
