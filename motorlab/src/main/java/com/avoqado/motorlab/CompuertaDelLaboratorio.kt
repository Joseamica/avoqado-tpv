package com.avoqado.motorlab

import com.avoqado.cobropropio.libreta.Compuerta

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
