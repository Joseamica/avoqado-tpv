package com.jaac.avoqado_tpv.features.payments.data.dto

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * El «Origen» de un cobro en Pagos sale de la mesa de su orden. El SERVIDOR manda la mesa entera
 * (order.table: true en getPayments) y su campo es «number»; no existe «name».
 */
class PaymentDtoMesaTest {

    private fun pagoConMesa(mesa: String?): String = """
        {"id":"p1","orderId":"o1","venueId":"v1","amount":"50","tipAmount":"0","method":"CASH",
         "status":"COMPLETED","createdAt":"2026-11-29T22:34:31.766Z","processedBy":null,
         "order":{"id":"o1","orderNumber":"ORD-0000000000031","status":"COMPLETED","total":"50","table":$mesa}}
    """.trimIndent()

    private fun origen(json: String) = Gson().fromJson(json, PaymentDto::class.java).toDomain().getSourceLabel()

    @Test
    fun `un cobro de mesa con nombre propio dice su mesa`() {
        val mesa = """{"id":"t1","venueId":"v1","number":"Bar 1","capacity":4,"areaId":"a1","status":"AVAILABLE"}"""
        assertEquals("Bar 1", origen(pagoConMesa(mesa)))
    }

    @Test
    fun `un cobro de mesa con numero dice Mesa y el numero`() {
        val mesa = """{"id":"t2","venueId":"v1","number":"5","capacity":4,"areaId":"a1","status":"AVAILABLE"}"""
        assertEquals("Mesa 5", origen(pagoConMesa(mesa)))
    }

    @Test
    fun `un cobro sin mesa sigue diciendo Pago rapido`() {
        assertEquals("Pago rápido", origen(pagoConMesa("null")))
    }
}
