package com.jaac.avoqado_tpv.core.printer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:23711749:D1: el logo del negocio para el papel, guardado en la terminal. **Imprimir nunca toca la red**: usa lo guardado o,
 * si no hay, el logo de Avoqado. Se baja aparte cuando llegan los datos del negocio (`AuthRepository.refrescarDatosDelNegocio`:
 * al entrar, al abrir Inicio y con el latido) y, si al imprimir faltaba, para el siguiente papel.
 *
 * - El archivo lleva el negocio en su nombre y la dirección se guarda junto con su negocio: nunca sale el logo de otro.
 * - Si el negocio cambió su logo y el nuevo no baja, sigue saliendo SU logo anterior; si lo quitó, sale el de Avoqado.
 * - Una descarga fallida o a medias nunca toca el bueno: se comprueba que sea una imagen y se reemplaza de un solo paso.
 */
@Singleton
class LogoDelTicket @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage,
) {
    private companion object {
        /** «negocio dirección» que mandó el SERVIDOR, y la que ya está en el archivo. Juntos en un valor, como los datos fiscales (D50). */
        const val VIGENTE = "logo_del_ticket"
        const val GUARDADO = "logo_del_ticket_guardado"
        const val TOPE_BYTES = 5L * 1024 * 1024
        /** El papel lo imprime a 220 puntos: con el doble sobra, y un logo enorme no llena la memoria en cada ticket. */
        const val ANCHO_DE_SOBRA = 440
    }

    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Una a la vez y en orden: si el logo cambia (o se quita) con una descarga en camino, la siguiente en la fila lo corrige. */
    private val fila = Mutex()

    // Cliente propio y sin interceptores: el logo vive en otro sitio y no debe llevar la sesión ni ocupar la fila de los cobros.
    private val cliente by lazy { OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build() }

    /** Lo que no es una imagen que sirva no se vuelve a bajar cada 2 min 30 s (la terminal puede ir con datos de SIM). */
    @Volatile private var noSirve: String? = null

    private fun leer(llave: String): String? = runCatching { secureStorage.getString(llave) }.getOrNull()

    private fun archivoDe(vigente: String) =
        File(File(context.filesDir, "logo-del-ticket").apply { mkdirs() }, "${vigente.substringBefore(' ')}.png")

    /** Apunta el logo que [venueId] tiene hoy según el SERVIDOR. No espera a la red: la descarga va aparte. */
    fun apuntar(venueId: String, url: String?) {
        secureStorage.putString(VIGENTE, "$venueId ${url.orEmpty().trim()}")
        bajarAparte()
    }

    /** El logo guardado del negocio de la terminal, o `null` (= el de Avoqado). Sólo lee el disco. */
    fun guardado(): Bitmap? {
        val vigente = leer(VIGENTE) ?: return null
        if (vigente.substringBefore(' ') != secureStorage.getVenueId() || vigente.endsWith(' ')) return null
        val archivo = archivoDe(vigente)
        val logo = BitmapFactory.decodeFile(archivo.path)
        if (logo == null) archivo.delete() // dañado: que se vuelva a bajar
        if (!fila.isLocked) bajarAparte() // con el sitio lento, diez papeles seguidos no forman diez descargas
        return logo
    }

    private fun bajarAparte() {
        alcance.launch { bajarSiFalta() }
    }

    internal suspend fun bajarSiFalta() = fila.withLock {
        val vigente = leer(VIGENTE) ?: return@withLock
        val archivo = archivoDe(vigente)
        if (vigente.endsWith(' ')) {
            archivo.delete() // el negocio quitó su logo
            return@withLock
        }
        if (vigente == noSirve || (vigente == leer(GUARDADO) && archivo.exists())) return@withLock
        val crudo = File(archivo.path + ".bajando")
        val listo = File(archivo.path + ".listo")
        try {
            val logo = if (descargar(vigente.substringAfter(' '), crudo)) reducido(crudo) else null
            if (logo == null) {
                noSirve = vigente
                Timber.w("🖼️ [LogoDelTicket] El logo del negocio no es una imagen que sirva o pesa de más; se conserva el anterior")
                return@withLock
            }
            FileOutputStream(listo).use {
                check(logo.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.fd.sync() // sin esto, un apagón tras el cambio de nombre puede dejar vacío el bueno
            }
            check(listo.renameTo(archivo))
            secureStorage.putString(GUARDADO, vigente)
            Timber.i("🖼️ [LogoDelTicket] Logo del negocio bajado y guardado (${logo.width}x${logo.height})")
        } catch (t: Throwable) { // también OutOfMemoryError: un logo nunca tumba la terminal
            Timber.w("🖼️ [LogoDelTicket] No se pudo bajar el logo (${t.javaClass.simpleName}: ${t.message}); se conserva el anterior")
        } finally {
            crudo.delete()
            listo.delete()
        }
    }

    /** `false` = pesa más de [TOPE_BYTES]. Un error del sitio o de la red lanza, y se vuelve a intentar después. */
    private fun descargar(url: String, destino: File): Boolean {
        cliente.newCall(Request.Builder().url(url).build()).execute().use { respuesta ->
            check(respuesta.isSuccessful) { "HTTP ${respuesta.code}" }
            val cuerpo = checkNotNull(respuesta.body)
            if (cuerpo.contentLength() > TOPE_BYTES) return false
            val entrada = cuerpo.byteStream()
            val pedazo = ByteArray(8 * 1024)
            var total = 0L
            destino.outputStream().use { salida ->
                var leidos = entrada.read(pedazo)
                while (leidos >= 0) {
                    total += leidos
                    if (total > TOPE_BYTES) return false
                    salida.write(pedazo, 0, leidos)
                    leidos = entrada.read(pedazo)
                }
            }
        }
        return true
    }

    /** La imagen ya achicada, o `null` si los bytes no son una imagen (o es una tira absurda de alta: metros de papel). */
    private fun reducido(crudo: File): Bitmap? {
        val opciones = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(crudo.path, opciones)
        if (opciones.outWidth <= 0 || opciones.outHeight > opciones.outWidth * 10L) return null
        opciones.inJustDecodeBounds = false
        opciones.inSampleSize = Integer.highestOneBit((opciones.outWidth / ANCHO_DE_SOBRA).coerceAtLeast(1))
        return BitmapFactory.decodeFile(crudo.path, opciones)
    }
}
