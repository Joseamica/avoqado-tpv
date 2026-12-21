package com.avoqado.motorlab

import com.avoqado.cobropropio.libreta.Compuerta
import java.io.File

/**
 * Task 10 (§8.4): la compuerta de la libreta del laboratorio. Con la [bandera] prendida (el archivo `no_backup/compuertas`),
 * cada escritura de la libreta escribe `COMPUERTA <op>-<ANTES_DE_ABRIR|DESPUES_DEL_COMMIT>` y se detiene 10 s: el script de la
 * PAX ve la línea en logcat y hace `am force-stop` mientras duerme. La bandera se lee en cada escritura. Sólo vive en
 * `:motorlab`: la app de los negocios nunca la pasa.
 */
internal fun compuertaDelLaboratorio(
    bandera: () -> Boolean,
    escribir: (String) -> Unit,
    dormir: (Long) -> Unit,
): (Compuerta, String) -> Unit = { cuando, op ->
    if (bandera()) {
        escribir("COMPUERTA $op-${cuando.name}") // antes de dormir: la línea ya está cuando llega el force-stop
        dormir(ESPERA_EN_LA_COMPUERTA_MS)
    }
}

private const val ESPERA_EN_LA_COMPUERTA_MS = 10_000L

/**
 * Bloque 2 (2b): la respuesta del banco que se pierde a propósito. Con el archivo `no_backup/respuesta-perdida`, el siguiente cobro sale
 * completo y su respuesta se tira. [consumir] borra el archivo, así que cada archivo vale para UN cobro; si no lo pudo borrar, no se
 * pierde nada. El archivo se gasta aunque ese cobro no llegue a salir (`NoEnviada`). Como la compuerta, sólo vive en `:motorlab`.
 */
internal class RespuestaPerdida(private val archivo: File, private val escribir: (String) -> Unit) {
    fun consumir(): Boolean {
        if (!archivo.delete()) return false // no estaba, o no se pudo borrar
        escribir("COMPUERTA respuesta-perdida-ARMADA")
        return true
    }
}
