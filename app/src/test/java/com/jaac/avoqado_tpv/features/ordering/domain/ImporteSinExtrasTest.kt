package com.jaac.avoqado_tpv.features.ordering.domain

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.checkout.domain.model.ExtraDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.renglonesParaImprimir
import com.jaac.avoqado_tpv.features.ordering.data.dto.OrderItemDetailDto
import com.jaac.avoqado_tpv.features.ordering.data.mappers.toOrderItem
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:16b4e757:D2: «Ver detalles de la venta» le restaba los extras a un `unitPrice` que del SERVIDOR ya viene SIN extras
 * (hamburguesa de $100 con tocino de $20 salía en $80). El producto más sus extras tiene que sumar el importe del renglón.
 */
class ImporteSinExtrasTest {
    private fun delServidor(cantidad: Int, unitPrice: String, total: String, extras: String = "", mas: String = "") = Gson().fromJson(
        """{"id":"r1","orderId":"o1","productId":"p1","productName":"Hamburguesa","quantity":$cantidad,"unitPrice":$unitPrice,
            "total":$total,"modifiers":[$extras],"notes":null,"createdAt":"2026-12-21T10:00:00Z","sentToKitchenAt":null$mas}""",
        OrderItemDetailDto::class.java,
    ).toOrderItem()

    private val tocino = """{"id":"m1","name":"Tocino","price":20.0}"""

    private fun guardada(cantidad: Int, totalCents: Int, brutoCents: Int) = renglonesParaImprimir(
        VentaLocal(
            llave = "k", venueId = "v", staffId = "s", shiftId = null, createdAtLocal = 0L, totalCents = totalCents, pedidoJson = "{}",
            renglones = listOf(
                RenglonDeTicket("k:0", "Hamburguesa", cantidad, totalCents, brutoCents, listOf(ExtraDeTicket("m1", "Tocino", 2000, "MULTIPLE_CHOICE")), null),
            ),
        ),
    ).single()

    private fun OrderItem.daSinExtras(pesos: String) = assertThat(importeSinExtras).isEqualToIgnoringScale(BigDecimal(pesos))

    @Test
    fun `la cuenta del SERVIDOR no pierde los extras`() {
        delServidor(1, "100.0", "120.0", tocino).daSinExtras("100")
        delServidor(3, "100.0", "360.0", tocino).daSinExtras("300")
        delServidor(1, "0.0", "20.0", tocino).daSinExtras("0")
    }

    @Test
    fun `el mismo extra dos veces se quita dos veces`() = delServidor(1, "100.0", "140.0", "$tocino,$tocino").daSinExtras("100")

    @Test
    fun `por peso sale lo que costó la pesada, no el precio del kilo`() = delServidor(1, "300.0", "150.0").daSinExtras("150")

    @Test
    fun `la venta guardada en la terminal sigue bien`() {
        guardada(1, 12000, 12000).daSinExtras("100")
        guardada(3, 36000, 36000).daSinExtras("300")
    }

    @Test
    fun `una cortesía va en cero, venga de donde venga`() {
        delServidor(1, "100.0", "0.0", tocino, ""","isCortesia":true""").daSinExtras("0")
        delServidor(1, "100.0", "120.0", tocino, ""","isCortesia":true""").daSinExtras("0")
        val guardada = guardada(1, 0, 12000)
        assertThat(guardada.isCortesia).isTrue()
        guardada.daSinExtras("0")
    }
}
