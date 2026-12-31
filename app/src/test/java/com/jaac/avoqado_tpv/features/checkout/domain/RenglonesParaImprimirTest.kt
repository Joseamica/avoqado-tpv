package com.jaac.avoqado_tpv.features.checkout.domain

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.checkout.domain.model.ExtraDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import org.junit.Test
import java.math.BigDecimal

/**
 * «Cobrar» sin red, C2b: el ticket de una venta guardada sale de SUS renglones (los de `ticket_json`), nunca del catálogo ni de la red.
 */
class RenglonesParaImprimirTest {

    private val llave = "ckx0000000000000000000001"

    private fun venta(totalCents: Int, vararg renglones: RenglonDeTicket) = VentaLocal(
        llave = llave, venueId = "venue-1", staffId = "staff-1", shiftId = null, createdAtLocal = 0L,
        totalCents = totalCents, pedidoJson = "{}", renglones = renglones.toList(),
    )

    @Test fun `cada renglón con su cantidad, su importe, sus extras y su nota`() {
        val v = venta(
            11000,
            RenglonDeTicket("$llave:0", "Café", 2, 11000, 11000, listOf(ExtraDeTicket("m-1", "Leche de avena", 500, "MULTIPLE_CHOICE")), "sin azúcar"),
        )

        val item = renglonesParaImprimir(v).single()

        assertThat(item.id).isEqualTo("$llave:0")
        assertThat(item.orderId).isEqualTo(llave)
        assertThat(item.productName).isEqualTo("Café")
        assertThat(item.quantity).isEqualTo(2)
        assertThat(item.totalPrice).isEqualTo(BigDecimal("110.00"))
        assertThat(item.unitPrice).isEqualTo(BigDecimal("55.00"))
        assertThat(item.notes).isEqualTo("sin azúcar")
        val extra = item.modifiers.single()
        assertThat(extra.id).isEqualTo("m-1")
        assertThat(extra.name).isEqualTo("Leche de avena")
        assertThat(extra.priceAdjustment).isEqualTo(BigDecimal("5.00"))
        assertThat(extra.type).isEqualTo(ModifierType.MULTIPLE_CHOICE)
    }

    @Test fun `una cortesía sale en $0 y un tipo de extra desconocido no truena`() {
        val v = venta(0, RenglonDeTicket("$llave:0", "Galleta", 1, 0, 3000, listOf(ExtraDeTicket("m-9", "Chispas", 0, "NO_EXISTE")), null))

        val item = renglonesParaImprimir(v).single()

        assertThat(item.totalPrice).isEqualTo(BigDecimal("0.00"))
        assertThat(item.modifiers.single().type).isEqualTo(ModifierType.MULTIPLE_CHOICE)
        assertThat(descuentoParaImprimir(v)).isEqualTo(BigDecimal("0.00"))
    }

    @Test fun `el descuento de la cuenta es lo que los renglones suman de más sobre el total`() {
        // 100 % de descuento manual: los renglones valen $50 y se cobra $0.
        val v = venta(0, RenglonDeTicket("$llave:0", "Café", 1, 5000, 5000, emptyList(), null))

        assertThat(descuentoParaImprimir(v)).isEqualTo(BigDecimal("50.00"))
    }

    /** hz:2eb4740a:D13 */
    private fun rebajado(i: Int, brutoCents: Int, rebajaCents: Int, nombre: String = "Hora feliz") = RenglonDeTicket(
        "$llave:$i", "Café", 1, brutoCents - rebajaCents, brutoCents, emptyList(), null,
        descuentoAutomatico = nombre, descuentoAutomaticoCents = rebajaCents,
    )

    @Test fun `el que se rebajo solo va a precio completo y su descuento aparte, junto con los del mismo nombre`() {
        // $50 + $50 + $30 + $20 de otra cosa, menos $10, $10 y $3, y $5 más de toda la cuenta.
        val v = venta(
            12200, rebajado(0, 5000, 1000), rebajado(1, 5000, 1000), rebajado(2, 3000, 300, "Martes"),
            RenglonDeTicket("$llave:3", "Pan", 1, 2000, 2000, emptyList(), null),
        )

        assertThat(renglonesParaImprimir(v).map { it.totalPrice.toPlainString() }).containsExactly("50.00", "50.00", "30.00", "20.00").inOrder()
        assertThat(renglonesParaImprimir(v).first().unitPrice).isEqualTo(BigDecimal("50.00"))
        assertThat(descuentoParaImprimir(v)).isEqualTo(BigDecimal("28.00"))
        assertThat(descuentosParaImprimir(v)!!.map { it.nombre to it.monto.toPlainString() })
            .containsExactly("Hora feliz" to "20.00", "Martes" to "3.00", "Descuento" to "5.00").inOrder()
    }

    @Test fun `el que el automatico dejo en cero no es cortesia`() {
        val item = renglonesParaImprimir(venta(0, rebajado(0, 5000, 5000))).single()

        assertThat(item.isCortesia).isFalse()
        assertThat(item.totalPrice).isEqualTo(BigDecimal("50.00"))
    }

    /** Escrito como lo dejó la 2.25.1: sin los campos nuevos. */
    @Test fun `una venta guardada por la version anterior se imprime como hoy`() {
        val viejo = """{"externalId":"$llave:0","nombre":"Galleta","cantidad":1,"totalCents":0,"brutoCents":3000,"extras":[]}"""
        val v = venta(0, Gson().fromJson(viejo, RenglonDeTicket::class.java))

        assertThat(renglonesParaImprimir(v).single().isCortesia).isTrue()
        assertThat(renglonesParaImprimir(v).single().totalPrice).isEqualTo(BigDecimal("0.00"))
        assertThat(descuentosParaImprimir(v)).isNull()
    }
}
