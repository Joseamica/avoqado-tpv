package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.BuildConfig
import java.io.File

/**
 * Bloque 2 · T22: dos fallas a propósito, para probar en la terminal un APK [depurable]. Cada una se pide con un archivo en `no_backup`,
 * como las del laboratorio. En el APK de los negocios las dos contestan que no, sin mirar el disco.
 */
internal class CompuertasDeQa(private val noBackup: File, val depurable: Boolean = BuildConfig.DEBUG) {
    /**
     * `qa-vigia-corto`: a los 300 ms el lector da por colgada una llamada a la PAX, o la consulta de la red. Se mira al armarlo: cambiarlo
     * pide reiniciar la app.
     */
    val vigiaCorto: Boolean = depurable && File(noBackup, "qa-vigia-corto").exists()

    /** `qa-respuesta-perdida`: el siguiente cobro sale completo y su respuesta se tira. Se borra aquí mismo: vale para un solo cobro. */
    fun perderLaRespuesta(): Boolean = depurable && File(noBackup, "qa-respuesta-perdida").delete()
}
