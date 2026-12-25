package com.jaac.avoqado_campo.cola

import com.jaac.avoqado_campo.identidad.AlmacenSeguro
import java.io.IOException

/**
 * `captureSeq` de las evidencias: crece de uno en uno, empieza en 1 y sobrevive a matar la app (`commit`). Si no cupo en el disco lanza: quien
 * lo pidió deshace su transacción y nadie usa ese número.
 */
class SecuenciaDeCaptura(private val almacen: AlmacenSeguro) {
    @Synchronized
    fun siguiente(): Long {
        val n = (almacen.leer(CLAVE)?.toLongOrNull() ?: 0L) + 1
        if (!almacen.escribirSiCabe(mapOf(CLAVE to n.toString()))) {
            throw IOException("Revisa que el celular tenga espacio y vuelve a intentar.")
        }
        return n
    }

    private companion object { const val CLAVE = "captura.seq" }
}
