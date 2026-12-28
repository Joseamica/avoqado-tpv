package com.jaac.avoqado_tpv.features.checkout.domain

import com.jaac.avoqado_tpv.features.ordering.domain.OrderType

/** hz:0dc01bdd:D3 · Cómo se entrega la venta, con las palabras del POS de Android (`OrderType.displayName` dice «Mesa» y «Domicilio»). */
val OrderType.etiqueta: String
    get() = when (this) {
        OrderType.DINE_IN -> "En el local" // le queda a todos los giros (hz:7192648a:D3)
        OrderType.TAKEOUT -> "Para llevar"
        OrderType.DELIVERY -> "Entrega"
        OrderType.PICKUP -> "Recoger"
    }

/** Los giros de `Venue.type` que con seguridad no venden comida preparada. Los mismos que el POS de Android (`TipoDeOrden.kt`). */
private val GIROS_SIN_COMIDA = setOf(
    "SALON", "SPA", "FITNESS", "FITNESS_STUDIO", "CLINIC", "VETERINARY", "PHARMACY", "AUTO_SERVICE", "LAUNDRY", "REPAIR_SHOP",
    "RETAIL_STORE", "JEWELRY", "CLOTHING", "ELECTRONICS", "FURNITURE", "HARDWARE", "BOOKSTORE", "PET_STORE", "TELECOMUNICACIONES",
)

/** Sólo quita ruido en Cobrar. Con la duda («OTHER», sin giro guardado, uno que esta versión no conoce) el tipo se ofrece. */
fun giroSinComida(giro: String?): Boolean = giro?.trim()?.uppercase() in GIROS_SIN_COMIDA
