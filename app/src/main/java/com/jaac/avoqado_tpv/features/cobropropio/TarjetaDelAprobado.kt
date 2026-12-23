package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Marca
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.CardNature

/**
 * V27: la tarjeta de una venta que aprobó el motor. Una sola fórmula para el registro de `intentos` y para la pantalla, así el
 * registro en vivo y la recuperación mandan lo mismo. El PAN enmascarado lleva el BIN sólo si viene de seis; la marca es la
 * del kernel (los nombres coinciden, sin marca es `UNKNOWN`); con chip si [entrada] lo dice y si no sin contacto (`null` = una fila
 * de antes del chip); de naturaleza desconocida (se registra como crédito, como la Nexgo hoy: límite escrito) y sin país emisor.
 */
internal fun tarjetaDelAprobado(marca: Marca?, bin: String?, ultimos4: String?, entrada: Entrada? = null): CardDetails = CardDetails(
    maskedPan = (if (bin != null && bin.length >= 6) bin.take(6) + "******" else "****") + ultimos4.orEmpty(),
    cardBrand = when (marca) {
        Marca.VISA -> CardBrand.VISA
        Marca.MASTERCARD -> CardBrand.MASTERCARD
        Marca.AMEX -> CardBrand.AMEX
        null -> CardBrand.UNKNOWN
    },
    entryMode = if (entrada == Entrada.CHIP) CardEntryMode.CHIP else CardEntryMode.CONTACTLESS,
    cardNature = CardNature.UNKNOWN,
)
