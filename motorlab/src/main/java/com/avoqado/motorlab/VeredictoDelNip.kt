package com.avoqado.motorlab

/** Qué dice la tarjeta del NIP al terminar la primera generación, según su 9F34 y su 95. */
internal enum class VeredictoDelNip { VERIFICADO, FALLIDO, NO_TECLEADO, EN_LINEA, SIN_NIP, DESCONOCIDO }

/**
 * [cvm] = tag 9F34 (3 bytes), [tvr] = tag 95 (5 bytes); null o de otro largo ⇒ DESCONOCIDO (EMV Book 3 anexo C3 y Book 4 anexo A).
 * El método es `cvm[0] and 0x3F`: 01, 03, 04 y 05 son NIP fuera de línea, 02 es en línea y lo demás (firma, sin CVM…) no es NIP.
 * Con NIP fuera de línea manda el 95, byte 3: 0x08 = requerido y no tecleado; 0x80 = falló; 0x20 = intentos agotados. Si el
 * resultado (cvm[2]) dice «bien» pero el 95 trae una falla, gana la falla.
 */
internal fun veredictoDelNip(cvm: ByteArray?, tvr: ByteArray?): VeredictoDelNip {
    if (cvm == null || tvr == null || cvm.size != 3 || tvr.size != 5) return VeredictoDelNip.DESCONOCIDO
    val metodo = cvm[0].toInt() and 0x3F
    if (metodo == 0x02) return VeredictoDelNip.EN_LINEA
    if (metodo !in NIP_FUERA_DE_LINEA) return VeredictoDelNip.SIN_NIP
    val marcas = tvr[2].toInt() and 0xFF
    val resultado = cvm[2].toInt()
    return when {
        (marcas and NO_TECLEADO) != 0 -> VeredictoDelNip.NO_TECLEADO
        resultado == 0x02 && (marcas and MARCAS_DE_FALLA) == 0 -> VeredictoDelNip.VERIFICADO
        resultado == 0x01 || (marcas and MARCAS_DE_FALLA) != 0 -> VeredictoDelNip.FALLIDO
        else -> VeredictoDelNip.DESCONOCIDO
    }
}

private val NIP_FUERA_DE_LINEA = setOf(0x01, 0x03, 0x04, 0x05)
private const val NO_TECLEADO = 0x08
private const val MARCAS_DE_FALLA = 0x80 or 0x20 // verificación fallida · intentos agotados
