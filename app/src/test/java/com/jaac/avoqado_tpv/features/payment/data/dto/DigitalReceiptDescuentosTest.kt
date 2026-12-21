package com.jaac.avoqado_tpv.features.payment.data.dto

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.printer.TotalesDelCobro
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import java.math.BigDecimal
import org.junit.Test

/** hz:eee2741e:D3: los nombres del descuento que manda el SERVIDOR en el recibo del cobro. */
class DigitalReceiptDescuentosTest {
    private fun recibo(extra: String) =
        Gson().fromJson("""{"id":"r","accessKey":"k","receiptUrl":"u"$extra}""", DigitalReceiptData::class.java)
    private fun leer(extra: String) = recibo(extra).descuentosConNombre()

    @Test
    fun `con el cargo por servicio el papel cuadra y dice el descuento`() {
        val r = recibo(""","serviceCharge":15,"discounts":[{"name":"Martes 2x1","amount":10}]""")
        val papel = TotalesDelCobro.desdeLoCobrado(BigDecimal("105"), BigDecimal.ZERO, BigDecimal.TEN, listOf(BigDecimal("100")), r.serviceCharge!!)
        val renglones = TotalesDelCobro.renglonesPax(papel, emptyList(), r.descuentosConNombre()).map { it.replace(Regex(" +"), " ") }
        assertThat(renglones).containsExactly("Subtotal: $100.00 MXN", "Martes 2x1: -$10.00 MXN", "Cargo: $15.00 MXN").inOrder()
        assertThat(recibo("").serviceCharge).isNull()
    }

    @Test
    fun `lee nombre e importe en pesos`() {
        assertThat(leer(""","discounts":[{"name":"Martes 2x1","amount":15.5}]"""))
            .containsExactly(DescuentoConNombre("Martes 2x1", BigDecimal("15.5")))
    }

    @Test
    fun `sin la llave queda nulo y uno incompleto no truena`() {
        assertThat(leer("")).isNull()
        assertThat(leer(""","discounts":[{}]""")).containsExactly(DescuentoConNombre("", BigDecimal.ZERO))
    }
}
