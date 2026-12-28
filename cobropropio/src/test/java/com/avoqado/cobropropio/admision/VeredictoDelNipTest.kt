package com.avoqado.cobropropio.admision

import org.junit.Assert.assertEquals
import org.junit.Test

/** El veredicto del NIP con 9F34 (resultado del CVM) y 95 (TVR) inventados: ningún dato de una tarjeta. */
class VeredictoDelNipTest {

    private fun bytes(hex: String?): ByteArray? = hex?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()

    @Test fun `la tabla del veredicto`() {
        val casos = listOf(
            Triple("410302", "0000000000", VeredictoDelNip.VERIFICADO),
            Triple("010002", "0000000000", VeredictoDelNip.VERIFICADO),
            Triple("440302", "0080000000", VeredictoDelNip.VERIFICADO), // el byte 2 del 95 no es del NIP
            Triple("410301", "0000800000", VeredictoDelNip.FALLIDO),
            Triple("410302", "0000800000", VeredictoDelNip.FALLIDO), // el resultado dice bien, el 95 dice falló: manda la falla
            Triple("410300", "0000000000", VeredictoDelNip.DESCONOCIDO),
            Triple("410300", "0000080000", VeredictoDelNip.NO_TECLEADO),
            Triple("010001", "0000200000", VeredictoDelNip.FALLIDO),
            Triple("420300", "0000040000", VeredictoDelNip.EN_LINEA),
            Triple("1E0300", "0000000000", VeredictoDelNip.SIN_NIP),
            Triple("1F0302", "0000000000", VeredictoDelNip.SIN_NIP),
            Triple("3F0000", "0000000000", VeredictoDelNip.SIN_NIP),
            Triple("4103", "0000000000", VeredictoDelNip.DESCONOCIDO),
            Triple(null, "0000000000", VeredictoDelNip.DESCONOCIDO),
            Triple("410302", null, VeredictoDelNip.DESCONOCIDO),
            // El 9F34 guarda el último CVM: la tarjeta pidió el NIP y el kernel pasó a firma o a «sin CVM»; lo dice el 95.
            Triple("1E0300", "0000080000", VeredictoDelNip.NO_TECLEADO),
            Triple("3F0001", "0000A00000", VeredictoDelNip.FALLIDO),
            Triple("1F0302", "0000200000", VeredictoDelNip.FALLIDO),
            Triple("410302", "0000100000", VeredictoDelNip.FALLIDO), // requerido y sin teclado: no queda verificado
            Triple("1E0300", "0080208000", VeredictoDelNip.FALLIDO), // medido el 23-dic: NIP bloqueado, el kernel pasó a firma
            Triple("1E0300", "0000100000", VeredictoDelNip.DESCONOCIDO), // exige el NIP en línea, que no se ofrece: nadie lo falló
            // La comprobación falló y no fue por un NIP: ni sin NIP ni NIP incorrecto.
            Triple("1E0300", "0000800000", VeredictoDelNip.DESCONOCIDO),
            Triple("3F0000", "0000800000", VeredictoDelNip.DESCONOCIDO),
        )
        // Toda la tabla de una vez: si falla, el diff dice qué renglones.
        assertEquals(
            casos.map { (cvm, tvr, esperado) -> "$cvm / $tvr → $esperado" },
            casos.map { (cvm, tvr, _) -> "$cvm / $tvr → ${veredictoDelNip(bytes(cvm), bytes(tvr))}" },
        )
    }

    /** Si el oyente anotó un NIP fuera de línea en esta medición, «sin NIP» sería mentira: sale DESCONOCIDO. Lo demás no cambia. */
    @Test fun `con el NIP pedido el veredicto no dice SIN_NIP`() {
        val casos = listOf(
            Triple("1E0300", true, VeredictoDelNip.DESCONOCIDO),
            Triple("1E0300", false, VeredictoDelNip.SIN_NIP),
            Triple("410302", true, VeredictoDelNip.VERIFICADO),
        )
        assertEquals(
            casos.map { (cvm, pedido, esperado) -> "$cvm / 0000000000 / pedido $pedido → $esperado" },
            casos.map { (cvm, pedido, _) -> "$cvm / 0000000000 / pedido $pedido → ${veredictoDelNip(bytes(cvm), bytes("0000000000"), pedido)}" },
        )
    }
}
