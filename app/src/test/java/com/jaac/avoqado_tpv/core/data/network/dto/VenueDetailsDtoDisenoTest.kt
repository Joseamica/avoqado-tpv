package com.jaac.avoqado_tpv.core.data.network.dto

import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.printer.Alineacion
import com.jaac.avoqado_tpv.core.printer.TextoDelPie
import com.jaac.avoqado_tpv.core.printer.TextosDelPie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hz:41d22374:D2 (Codex r1 #5): un `receiptLayout` que esta versión no entiende nunca tumba la respuesta del negocio, porque
 * con ella se va la razón social y el RFC del ticket. Mismo Gson que Retrofit (`GsonConverterFactory.create()` sin ajustes).
 */
class VenueDetailsDtoDisenoTest {

    private fun leer(layout: String?): VenueDetailsDto {
        val campo = layout?.let { ""","receiptLayout":$it""" } ?: ""
        return Gson().fromJson(
            """{"id":"venue-A","name":"Mi Tienda","receiptInfo":{"legalName":"Emisor SA","rfc":"EMI010101AA1"}$campo}""",
            VenueDetailsDto::class.java,
        )
    }

    @Test
    fun `P1 cualquier forma del diseno deja intactos la razon social y el RFC`() {
        for (layout in listOf(null, "null", "\"texto\"", "42", "[1,2]", """{"blocks":{"x":1}}""", """{"blocks":[{"type":"zzz","lines":7}]}""")) {
            val venue = leer(layout)
            assertEquals(layout, ReceiptInfoDto("Emisor SA", "EMI010101AA1"), venue.receiptInfo)
            assertEquals(layout, "venue-A", venue.id)
        }
    }

    @Test
    fun `la respuesta real del SERVIDOR, con bloques de varios tipos, da sus textos en orden`() {
        val venue = leer(
            """{"schemaVersion":1,"revision":4,"blocks":[
                {"type":"logo"},{"type":"businessName","align":"center"},{"type":"fiscalHeader"},
                {"type":"separator","style":"double"},{"type":"items"},{"type":"totals"},{"type":"qr","caption":"Factura"},
                {"type":"text","lines":["Cambios por talla o gusto","dentro de 15 días"],"align":"center","emphasis":"bold"},
                {"type":"separator","style":"single"},
                {"type":"text","lines":["Gracias por tu compra"],"align":"center","emphasis":"normal"}
            ]}""",
        )

        assertEquals(
            listOf(
                TextoDelPie(listOf("Cambios por talla o gusto", "dentro de 15 días"), Alineacion.CENTRO),
                TextoDelPie(listOf("Gracias por tu compra"), Alineacion.CENTRO),
            ),
            TextosDelPie.deLaRespuesta(venue.receiptLayout),
        )
    }

    @Test
    fun `un SERVIDOR que no manda el diseno no dice nada de los textos`() {
        assertNull(TextosDelPie.deLaRespuesta(leer(null).receiptLayout))
        assertNull(TextosDelPie.deLaRespuesta(leer("null").receiptLayout))
    }
}
