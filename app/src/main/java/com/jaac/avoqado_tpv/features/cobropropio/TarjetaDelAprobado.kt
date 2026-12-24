package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Marca
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.CardNature
import com.jaac.avoqado_tpv.features.payment.domain.model.IssuerCountrySource

/**
 * V27: la tarjeta de una venta que aprobó el motor. Una sola fórmula para el registro de `intentos` y para la pantalla, así el
 * registro en vivo y la recuperación mandan lo mismo. El PAN enmascarado lleva el BIN sólo si viene de seis; la marca es la
 * del kernel (los nombres coinciden, sin marca es `UNKNOWN`); con chip si [entrada] lo dice y si no sin contacto (`null` = una fila
 * de antes del chip). Hito 3: débito o crédito como lo dijo Blumon ([tipoDeTarjeta]; sin él, desconocida, que se registra como crédito)
 * y el país como lo dijo la tarjeta ([paisEmisor], 5F28), que también dice si es extranjera, como el cobro con el SDK. Sin país es
 * nacional: no se adivina por el BIN. [meses], el plazo de la fila: así lo dicen «Cobrado», el ticket y el registro. Una devolución no lo pasa.
 */
internal fun tarjetaDelAprobado(
    marca: Marca?, bin: String?, ultimos4: String?, entrada: Entrada? = null, tipoDeTarjeta: String? = null, paisEmisor: String? = null,
    meses: Int? = null,
): CardDetails = CardDetails(
    maskedPan = (if (bin != null && bin.length >= 6) bin.take(6) + "******" else "****") + ultimos4.orEmpty(),
    cardBrand = when (marca) {
        Marca.VISA -> CardBrand.VISA
        Marca.MASTERCARD -> CardBrand.MASTERCARD
        Marca.AMEX -> CardBrand.AMEX
        null -> CardBrand.UNKNOWN
    },
    entryMode = if (entrada == Entrada.CHIP) CardEntryMode.CHIP else CardEntryMode.CONTACTLESS,
    isInternational = paisEmisor != null && paisEmisor.trimStart('0') != MEXICO,
    cardNature = CardNature.fromBlumonType(tipoDeTarjeta),
    issuerCountryCode = paisEmisor,
    issuerCountrySource = paisEmisor?.let { IssuerCountrySource.EMV_5F28 },
    meses = meses,
)

/** México en ISO 3166 numérico; el kernel lo entrega con tres o cuatro dígitos (`484`, `0484`). */
private const val MEXICO = "484"
