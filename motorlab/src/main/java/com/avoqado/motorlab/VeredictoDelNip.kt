package com.avoqado.motorlab

/** Qué dice la tarjeta del NIP al terminar la primera generación, según su 9F34 y su 95. */
internal enum class VeredictoDelNip { VERIFICADO, FALLIDO, NO_TECLEADO, EN_LINEA, SIN_NIP, DESCONOCIDO }

/**
 * [cvm] = tag 9F34 (3 bytes), [tvr] = tag 95 (5 bytes); null o de otro largo ⇒ DESCONOCIDO (EMV Book 3 anexo C3 y Book 4 anexo A).
 * El método es `cvm[0] and 0x3F`: 01, 03, 04 y 05 son NIP fuera de línea, 02 es en línea (EN_LINEA) y lo demás (firma, sin CVM…)
 * no es NIP. Las marcas del NIP son el byte 3 del 95: 0x80 = falló; 0x20 = intentos agotados; 0x10 = requerido y sin teclado o
 * sin funcionar; 0x08 = requerido y no tecleado.
 * - Con NIP fuera de línea: 0x08 ⇒ NO_TECLEADO; resultado (cvm[2]) 02 sin 0x80, 0x20 ni 0x10 ⇒ VERIFICADO; resultado 01 o
 *   alguna de esas marcas ⇒ FALLIDO (si el resultado dice «bien» pero el 95 trae una falla, gana la falla); si no, DESCONOCIDO.
 * - Con otro método: el 9F34 guarda el ÚLTIMO CVM que se intentó, así que si la tarjeta pidió el NIP y el kernel pasó a firma o a
 *   «sin CVM», sólo lo dice el 95: 0x08 ⇒ NO_TECLEADO; 0x20 o 0x10 ⇒ FALLIDO; si no, SIN_NIP.
 * - [nipPedido] = la tarjeta pidió un NIP fuera de línea en esta medición (aunque la medición no lo haya pedido en el teclado): lo
 *   que sería SIN_NIP sale DESCONOCIDO.
 */
internal fun veredictoDelNip(cvm: ByteArray?, tvr: ByteArray?, nipPedido: Boolean = false): VeredictoDelNip {
    if (cvm == null || tvr == null || cvm.size != 3 || tvr.size != 5) return VeredictoDelNip.DESCONOCIDO
    val metodo = cvm[0].toInt() and 0x3F
    if (metodo == 0x02) return VeredictoDelNip.EN_LINEA
    val marcas = tvr[2].toInt() and 0xFF
    if (metodo !in NIP_FUERA_DE_LINEA) {
        return when {
            (marcas and NO_TECLEADO) != 0 -> VeredictoDelNip.NO_TECLEADO
            (marcas and (INTENTOS_AGOTADOS or SIN_TECLADO)) != 0 -> VeredictoDelNip.FALLIDO
            else -> if (nipPedido) VeredictoDelNip.DESCONOCIDO else VeredictoDelNip.SIN_NIP
        }
    }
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
private const val INTENTOS_AGOTADOS = 0x20
private const val SIN_TECLADO = 0x10
private const val MARCAS_DE_FALLA = 0x80 or INTENTOS_AGOTADOS or SIN_TECLADO // falló · intentos agotados · sin teclado
