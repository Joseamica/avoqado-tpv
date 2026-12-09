package com.avoqado.motorlab

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Entero o nada: escribe `<destino>.nuevo`, lo baja al disco y lo renombra encima de [destino]. Un proceso que muere a medias
 * deja el anterior (o ninguno), nunca uno cortado. Si no se puede, lanza.
 *
 * ponytail: no sincroniza la carpeta tras renombrar; un apagón justo después puede devolver el anterior. Basta para el
 * laboratorio; si algún día importa, sincronizar también la carpeta.
 */
internal fun escribirEntero(destino: File, bytes: ByteArray) {
    val nuevo = File(destino.path + ".nuevo")
    FileOutputStream(nuevo).use { s ->
        s.write(bytes)
        s.fd.sync()
    }
    if (!nuevo.renameTo(destino)) throw IOException("no se pudo renombrar")
}

/**
 * La llave de las huellas del motor: 32 bytes al azar que nacen UNA vez en la carpeta privada y se releen igual. Una llave que
 * no mide 32 bytes nunca se reemplaza: lanza (otra llave cambiaría las huellas de lo que ya está en la libreta).
 *
 * ponytail: revisa y luego crea; con un solo llamador por proceso (la fábrica del único motor) basta.
 */
internal fun llaveDeHuellas(dir: File): SecretKey {
    val archivo = File(dir, "llave-de-huellas")
    if (!archivo.exists()) escribirEntero(archivo, ByteArray(32).also { SecureRandom().nextBytes(it) })
    val bytes = archivo.readBytes()
    if (bytes.size != 32) throw IOException("la llave de huellas no mide 32 bytes")
    return SecretKeySpec(bytes, "HmacSHA256")
}
