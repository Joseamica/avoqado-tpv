package com.jaac.avoqado_tpv.core.printer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:23711749:D1: los logos de los negocios para el papel, guardados en la terminal. **Imprimir nunca toca la red**: usa el guardado o, si no
 * hay, el logo de Avoqado. Se bajan aparte cuando llegan los datos del negocio (al entrar, al abrir Inicio y con el latido) y, si al imprimir
 * faltaba, para el siguiente papel.
 *
 * El archivo se llama como su dirección (el panel estrena una con cada logo): imagen y dirección no se pueden separar, así que nunca sale un
 * logo distinto del que se pidió. De qué negocio es, lo decide quien imprime.
 */
@Singleton
class LogoDelTicket @Inject constructor(@ApplicationContext private val context: Context) {
    private companion object {
        const val TOPE_BYTES = 5L * 1024 * 1024
        /** El papel lo imprime a 220 puntos: con el doble sobra, y un logo enorme no llena la memoria en cada ticket. */
        const val ANCHO_DE_SOBRA = 440
        /** El sitio contestó y no quedó un logo guardado: se espera antes de volver a pedirlo (la terminal puede ir con datos de SIM). */
        val ESPERA_SI_NO_SIRVE = TimeUnit.MINUTES.toNanos(10)
        val UN_DIA = TimeUnit.DAYS.toMillis(1)
    }

    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bajando: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val noAntesDe = ConcurrentHashMap<String, Long>()

    // Cliente propio y sin interceptores: el logo vive en otro sitio y no debe llevar la sesión ni ocupar la fila de los cobros.
    private val cliente by lazy { OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build() }

    private fun archivoDe(url: String) = File(
        File(context.filesDir, "logo-del-ticket"),
        MessageDigest.getInstance("SHA-256").digest(url.trim().toByteArray()).joinToString("") { "%02x".format(it) } + ".png",
    )

    /** El logo de esa dirección, o `null` (= el de Avoqado). Sólo lee el disco; si falta, lo baja aparte para el siguiente papel. */
    fun guardado(url: String): Bitmap? {
        val archivo = archivoDe(url)
        if (archivo.exists()) BitmapFactory.decodeFile(archivo.path)?.let { return it } ?: archivo.delete() // dañado: que se vuelva a bajar
        bajarAparte(url)
        return null
    }

    /** No espera a la red. Sin dirección (el negocio no tiene logo), o si ya está guardado, no hace nada. */
    fun bajarAparte(url: String?) {
        if (!url.isNullOrBlank()) alcance.launch { bajarSiFalta(url) }
    }

    internal fun bajarSiFalta(url: String) {
        val archivo = archivoDe(url)
        if (archivo.exists()) archivo.setLastModified(System.currentTimeMillis()) // sigue en uso: no es de los viejos que se borran
        if (archivo.exists() || noAntesDe[url]?.let { System.nanoTime() - it < 0 } == true || !bajando.add(url)) return
        val crudo = File(archivo.path + ".bajando")
        val listo = File(archivo.path + ".listo")
        var contesto = false
        try {
            if (archivo.exists()) return // la que iba en camino acaba de terminar
            archivo.parentFile?.mkdirs()
            descargar(url, crudo) { contesto = true }
            val logo = reducido(crudo)
            FileOutputStream(listo).use {
                check(logo.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.fd.sync() // sin esto, un apagón tras el cambio de nombre puede dejar un archivo vacío
            }
            check(listo.renameTo(archivo))
            Timber.i("🖼️ [LogoDelTicket] Logo del negocio bajado y guardado (${logo.width}x${logo.height})")
            archivo.parentFile?.listFiles()?.forEach { if (it != archivo && System.currentTimeMillis() - it.lastModified() > UN_DIA) it.delete() }
        } catch (t: Throwable) { // también OutOfMemoryError: un logo nunca tumba la terminal
            if (contesto || t !is IOException) noAntesDe[url] = System.nanoTime() + ESPERA_SI_NO_SIRVE // sin red se reintenta con los siguientes datos
            Timber.w("🖼️ [LogoDelTicket] No se pudo bajar el logo (${t.javaClass.simpleName}: ${t.message})")
        } finally {
            crudo.delete()
            listo.delete()
            bajando.remove(url)
        }
    }

    private fun descargar(url: String, destino: File, alContestar: () -> Unit) {
        cliente.newCall(Request.Builder().url(url.trim()).build()).execute().use { respuesta ->
            alContestar()
            check(respuesta.isSuccessful) { "HTTP ${respuesta.code}" }
            val cuerpo = checkNotNull(respuesta.body)
            check(cuerpo.contentLength() <= TOPE_BYTES) { "pesa de más" }
            val entrada = cuerpo.byteStream()
            val pedazo = ByteArray(8 * 1024)
            var total = 0L
            destino.outputStream().use { salida ->
                while (true) {
                    val leidos = entrada.read(pedazo)
                    if (leidos < 0) break
                    total += leidos
                    check(total <= TOPE_BYTES) { "pesa de más" }
                    salida.write(pedazo, 0, leidos)
                }
            }
        }
    }

    /** La imagen ya achicada. Falla si los bytes no son una imagen, o si es una tira absurda de alta (metros de papel). */
    private fun reducido(crudo: File): Bitmap {
        val opciones = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(crudo.path, opciones)
        check(opciones.outWidth > 0 && opciones.outHeight <= opciones.outWidth * 10L) { "no es una imagen que sirva" }
        opciones.inJustDecodeBounds = false
        opciones.inSampleSize = Integer.highestOneBit((opciones.outWidth / ANCHO_DE_SOBRA).coerceAtLeast(1))
        return checkNotNull(BitmapFactory.decodeFile(crudo.path, opciones)) { "no es una imagen que sirva" }
    }
}
