package com.jaac.avoqado_tpv.features.payments.data.dto

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    // Sin mesa, el origen sale de `type` del cobro (PaymentType) y de `source` + `type` de su orden.
    private fun pagoSinMesa(tipo: String?, origenOrden: String? = null, tipoOrden: String? = null): String {
        fun campo(nombre: String, valor: String?) = if (valor == null) "" else ",\"$nombre\":\"$valor\""
        return """
            {"id":"p1","orderId":"o1","venueId":"v1","amount":"50","tipAmount":"0","method":"CASH",
             "status":"COMPLETED","createdAt":"2026-11-29T22:34:31.766Z","processedBy":null${campo("type", tipo)},
             "order":{"id":"o1","orderNumber":"ORD-0000000000031","status":"COMPLETED","total":"50","table":null${campo("source", origenOrden)}${campo("type", tipoOrden)}}}
        """.trimIndent()
    }

    @Test
    fun `una venta de Cobrar dice Cobrar`() {
        assertEquals("Cobrar", origen(pagoSinMesa("REGULAR", "TPV", "TAKEOUT")))
    }

    @Test
    fun `un pago rapido dice Pago rapido, con servidor nuevo o viejo`() {
        assertEquals("Pago rápido", origen(pagoSinMesa("FAST", "TPV", "TAKEOUT")))
        assertEquals("Pago rápido", origen(pagoSinMesa("FAST")))
    }

    @Test
    fun `lo que no es de Cobrar ni rapido no muestra origen`() {
        assertNull(origen(pagoSinMesa("REGULAR", "AVOQADO_ANDROID", "TAKEOUT"))) // cuenta de la caja cobrada en la terminal
        assertNull(origen(pagoSinMesa("REGULAR", "WEB", "PICKUP"))) // pedido en linea
        assertNull(origen(pagoSinMesa("REGULAR", "TPV", "DINE_IN"))) // venta serializada u orden sin mesa
        assertNull(origen(pagoSinMesa("REFUND", "TPV", "TAKEOUT"))) // una devolucion no dice de donde fue su venta
    }

    @Test
    fun `con un servidor viejo una venta con orden no inventa su origen`() {
        assertNull(origen(pagoSinMesa("REGULAR")))
        assertNull(origen(pagoSinMesa(null)))
    }
}
