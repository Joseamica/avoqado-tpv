package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.Marca
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.CardNature
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * V27 (K2): la tarjeta de una venta aprobada por el motor. Fija los mismos valores que `MarcaDelFinalTest` a y h escriben en la
 * fila de la app (`masked_pan` y marca), para que la pantalla y la recuperación manden lo mismo.
 */
class TarjetaDelAprobadoTest {

    @Test fun `con BIN de seis el PAN enmascarado lleva el BIN y los ultimos cuatro`() {
        assertEquals(
            CardDetails("400000******0010", CardBrand.VISA, CardEntryMode.CONTACTLESS, cardNature = CardNature.UNKNOWN),
            tarjetaDelAprobado(Marca.VISA, "400000", "0010"),
        )
    }

    @Test fun `sin BIN de seis solo los ultimos cuatro`() {
        assertEquals("****0010", tarjetaDelAprobado(Marca.VISA, null, "0010").maskedPan)
        assertEquals("****0010", tarjetaDelAprobado(Marca.VISA, "40000", "0010").maskedPan)
    }

    @Test fun `cada marca del motor es la misma de la app, sin marca es UNKNOWN y nunca lleva pais`() {
        for ((marca, esperada) in listOf(Marca.VISA to CardBrand.VISA, Marca.MASTERCARD to CardBrand.MASTERCARD,
            Marca.AMEX to CardBrand.AMEX, null to CardBrand.UNKNOWN)) {
            val tarjeta = tarjetaDelAprobado(marca, "400000", "0010")
            assertEquals(esperada, tarjeta.cardBrand)
            assertEquals(CardEntryMode.CONTACTLESS, tarjeta.entryMode)
            assertEquals(CardNature.UNKNOWN, tarjeta.cardNature)
            assertEquals(null, tarjeta.issuerCountryCode)
        }
    }
}
