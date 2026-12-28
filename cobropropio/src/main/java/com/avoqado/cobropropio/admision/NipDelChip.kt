package com.avoqado.cobropropio.admision

import com.avoqado.cobropropio.dominio.Marca

/** Qué dice la tarjeta del NIP al terminar la primera generación, según su 9F34 y su 95. */
public enum class VeredictoDelNip { VERIFICADO, FALLIDO, NO_TECLEADO, EN_LINEA, SIN_NIP, DESCONOCIDO }

/**
 * [cvm] = tag 9F34 (3 bytes), [tvr] = tag 95 (5 bytes); null o de otro largo ⇒ DESCONOCIDO (EMV Book 3 anexo C3 y Book 4 anexo A).
 * El método es `cvm[0] and 0x3F`: 01, 03, 04 y 05 son NIP fuera de línea, 02 es en línea (EN_LINEA) y lo demás (firma, sin CVM…)
 * no es NIP. Las marcas del NIP son el byte 3 del 95: 0x80 = falló; 0x20 = intentos agotados; 0x10 = requerido y sin teclado o
 * sin funcionar; 0x08 = requerido y no tecleado.
 * - Con NIP fuera de línea: 0x08 ⇒ NO_TECLEADO; resultado (cvm[2]) 02 sin 0x80, 0x20 ni 0x10 ⇒ VERIFICADO; resultado 01 o
 *   alguna de esas marcas ⇒ FALLIDO (si el resultado dice «bien» pero el 95 trae una falla, gana la falla); si no, DESCONOCIDO.
 * - Con otro método: el 9F34 guarda el ÚLTIMO CVM que se intentó, así que si la tarjeta pidió el NIP y el kernel pasó a firma o a
 *   «sin CVM», sólo lo dice el 95: 0x08 ⇒ NO_TECLEADO; 0x20 ⇒ FALLIDO; 0x10 ⇒ DESCONOCIDO (la tarjeta exige un NIP que esta terminal
 *   no ofrece, el de en línea, o el teclado falló: el 95 no dice cuál); 0x80 ⇒ DESCONOCIDO (la comprobación falló y no fue por un
 *   NIP); si no, SIN_NIP.
 * - [nipPedido] = la tarjeta pidió un NIP fuera de línea en esta medición (aunque la medición no lo haya pedido en el teclado): lo
 *   que sería SIN_NIP sale DESCONOCIDO.
 */
public fun veredictoDelNip(cvm: ByteArray?, tvr: ByteArray?, nipPedido: Boolean = false): VeredictoDelNip {
    if (cvm == null || tvr == null || cvm.size != 3 || tvr.size != 5) return VeredictoDelNip.DESCONOCIDO
    val metodo = cvm[0].toInt() and 0x3F
    if (metodo == 0x02) return VeredictoDelNip.EN_LINEA
    val marcas = tvr[2].toInt() and 0xFF
    if (metodo !in NIP_FUERA_DE_LINEA) {
        return when {
            (marcas and NO_TECLEADO) != 0 -> VeredictoDelNip.NO_TECLEADO
            (marcas and INTENTOS_AGOTADOS) != 0 -> VeredictoDelNip.FALLIDO
            else -> if (nipPedido || (marcas and MARCAS_DE_FALLA) != 0) VeredictoDelNip.DESCONOCIDO else VeredictoDelNip.SIN_NIP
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

/** El método del CVM que dejó el kernel: `cvm[0] and 0x3F` del 9F34; null si [cvm] no trae sus 3 bytes. */
public fun metodoDelNip(cvm: ByteArray?): Int? = if (cvm == null || cvm.size != 3) null else cvm[0].toInt() and 0x3F

/**
 * La marca por el AID (tag 84): por prefijo, A000000004 = Mastercard, A000000003 = Visa y A00000002501 = Amex; cualquier otro
 * AID, o ninguno, es null.
 */
public fun marcaPorAid(aid: ByteArray?): Marca? = when {
    aid == null -> null
    aid.empiezaCon(AID_MASTERCARD) -> Marca.MASTERCARD
    aid.empiezaCon(AID_VISA) -> Marca.VISA
    aid.empiezaCon(AID_AMEX) -> Marca.AMEX
    else -> null
}

private fun ByteArray.empiezaCon(prefijo: ByteArray) = size >= prefijo.size && prefijo.indices.all { this[it] == prefijo[it] }

private val AID_MASTERCARD = byteArrayOf(0xA0.toByte(), 0x00, 0x00, 0x00, 0x04)
private val AID_VISA = byteArrayOf(0xA0.toByte(), 0x00, 0x00, 0x00, 0x03)
private val AID_AMEX = byteArrayOf(0xA0.toByte(), 0x00, 0x00, 0x00, 0x25, 0x01)

private val NIP_FUERA_DE_LINEA = setOf(0x01, 0x03, 0x04, 0x05)
private const val NO_TECLEADO = 0x08
private const val INTENTOS_AGOTADOS = 0x20
private const val SIN_TECLADO = 0x10
private const val MARCAS_DE_FALLA = 0x80 or INTENTOS_AGOTADOS or SIN_TECLADO // falló · intentos agotados · sin teclado
