package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Identidad
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/**
 * Bloque 4-L · L-d1: quién cobra en el laboratorio, tecleado: la serie de Blumon, el `posId` y la serie física (va al 9F1E).
 * Sin forma no nace (`IllegalArgumentException`, sin el valor). Nunca se enseña: su `toString` la oculta.
 */
internal data class IdentidadTecleada(val serieBlumon: String, val posId: String, val serieFisica: String) {
    init {
        require(SERIE.matches(serieBlumon) && SERIE.matches(serieFisica) && POS_ID.matches(posId))
    }

    override fun toString() = "IdentidadTecleada(oculta)"

    /** La del motor: sin comercio (el motor no lo compara si no viene), en el sandbox. */
    fun identidad() = Identidad(
        comercio = null,
        posId = posId,
        serieFisica = serieFisica,
        serieBlumon = serieBlumon,
        modelo = "A910S",
        versionSdk = "motorlab-0.1.0",
        ambiente = Ambiente.SANDBOX,
    )

    companion object {
        private val SERIE = Regex("^[0-9A-Za-z]{4,32}$")

        /** La forma que exige el motor al armarse (`ArmadoDelMensaje.kt:149`). */
        private val POS_ID = Regex("^[0-9]{1,9}$")

        /** Lo tecleado, sin los espacios de los lados; la física vacía es la de Blumon (`RecorridoSandboxTest:238`). */
        fun de(serie: String, posId: String, fisica: String): IdentidadTecleada {
            val s = serie.trim()
            return IdentidadTecleada(s, posId.trim(), fisica.trim().ifEmpty { s })
        }
    }
}

/** La identidad guardada en la carpeta privada de la app, tres líneas: la serie de Blumon, el `posId` y la serie física. */
internal class ArchivoDeIdentidad(dir: File) {
    private val archivo = File(dir, "identidad-del-laboratorio.txt")

    /** UNA lectura que nunca lanza: la identidad; `null` sólo si no hay archivo (`NoSuchFileException`); fallo = ilegible, por lo que sea. */
    fun leer(): Result<IdentidadTecleada?> = runCatching {
        val l = String(Files.readAllBytes(archivo.toPath()), Charsets.US_ASCII).split('\n')
        require(l.size == 4 && l[3].isEmpty())
        IdentidadTecleada(l[0], l[1], l[2])
    }.recoverCatching { if (it is NoSuchFileException) null else throw it }

    fun guardar(t: IdentidadTecleada) =
        escribirEntero(archivo, "${t.serieBlumon}\n${t.posId}\n${t.serieFisica}\n".toByteArray(Charsets.US_ASCII))
}
