package com.avoqado.cobropropio.red

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Se lanza ANTES de escribir: ni un byte de esa escritura sale al cable. */
internal class PlazoVencido : IOException("plazo vencido")

/**
 * El plazo de UNA llamada y lo que ya salió. `bytesEscritos` sube ANTES de entregar los bytes al socket TLS: si vale 0,
 * ningún `write` de la petición llegó a intentarse (evidencia de cero bytes).
 *
 * Task 3: dos plazos ABSOLUTOS en el reloj `ahora`. [primerByteAntesDe] sólo cuenta con cero bytes escritos: pasado él, no sale
 * ninguno ([vencido], para `NoEnviada`). [cuerpoCompletoAntesDe] manda en CADA escritura y en cada `flush` con bytes sin vaciar:
 * lo que empezó a tiempo termina antes de él, y nada sale después (OkHttp avisa `requestBodyEnd` con la petición todavía en su
 * búfer y la vacía después, y ese vaciado llega aquí como `write`: 9e r3).
 *
 * H6, la frontera del envío, en UN solo [estado]: ARMADO → ENVIANDO (el primer `write` gana el CAS y LUEGO vuelve a leer el reloj:
 * pasado el plazo no escribe) → LEYENDO (el `flush` con el cuerpo completo regresó; desde ahí ya no se corta y la lectura sigue
 * hasta su plazo). El vigía corta ARMADO (no sale nada) y ENVIANDO (un `write` o `flush` trabado: duda, y la vuelta siguiente
 * todavía sale). [vaciado] (Task 3) es la evidencia de la llamada: se pone en cuanto regresa el `flush` final, ANTES del gancho y
 * del paso a LEYENDO, así que un corte en ese hueco ya dice «el cuerpo salió». Límite aceptado: si el hilo se pausa entre que
 * regresa el `flush` y `vaciado = true` y el vigía gana en ese hueco, un envío completo queda sin esa evidencia («pudo entrar»).
 * Extremadamente raro (estimado); no se cierra sin el sistema operativo.
 */
internal class Medidor(
    private val primerByteAntesDe: Long,
    private val cuerpoCompletoAntesDe: Long,
    private val ahora: () -> Long,
    private val ganchoDePrueba: (bytesEscritos: Long) -> Unit,
    private val ganchoDelVaciado: (cuerpoTerminado: Boolean, regreso: Boolean) -> Unit = { _, _ -> },
) {
    val bytesEscritos = AtomicLong(0)
    private val bytesVaciados = AtomicLong(0)

    /** OkHttp ya entregó todo el cuerpo ([EnvioUnico]). */
    @Volatile var cuerpoTerminado = false

    /** Task 3: el `flush` final del cuerpo regresó; es el `cuerpoVaciado` de la respuesta de esta llamada. */
    @Volatile var vaciado = false
        private set
    private val estado = AtomicInteger(ARMADO)

    /** Pasado el plazo del primer byte, con cero bytes ya no sale ninguno: un corte así es `NoEnviada`. */
    fun vencido(): Boolean = ahora() >= primerByteAntesDe

    private fun escrituraVencida(): Boolean {
        val t = ahora()
        return t >= cuerpoCompletoAntesDe || (bytesEscritos.get() == 0L && t >= primerByteAntesDe)
    }

    /** Lo que queda hasta el plazo del cuerpo completo. */
    fun restante(): Long = cuerpoCompletoAntesDe - ahora()

    fun antesDeEscribir(len: Int) {
        estado.compareAndSet(ARMADO, ENVIANDO) // el primer `write` gana la frontera…
        ganchoDePrueba(bytesEscritos.get()) // sólo pruebas: en producción no hace nada
        // …y vuelve a leer el reloj: un CAS ganado tarde no escribe.
        if (estado.get() != ENVIANDO || escrituraVencida()) throw PlazoVencido()
        bytesEscritos.addAndGet(len.toLong())
    }

    fun antesDeVaciar() {
        if (estado.get() == CORTADO) throw PlazoVencido()
        if (bytesEscritos.get() > bytesVaciados.get() && ahora() >= cuerpoCompletoAntesDe) throw PlazoVencido()
        ganchoDelVaciado(cuerpoTerminado, false) // sólo pruebas: en producción no hace nada
    }

    fun despuesDeVaciar() {
        val terminado = cuerpoTerminado
        if (terminado) vaciado = true // la evidencia, en cuanto regresa el flush final
        ganchoDelVaciado(terminado, true) // sólo pruebas: ENTRE el flush y LEYENDO, para cortar justo ahí
        if (terminado) estado.compareAndSet(ENVIANDO, LEYENDO)
        bytesVaciados.set(bytesEscritos.get())
    }

    /** El vigía de `cuerpoCompletoAntesDe`: `true` si cortó antes de pasar a LEYENDO, y debe entregar el corte. */
    fun cortar(): Boolean = estado.compareAndSet(ARMADO, CORTADO) || estado.compareAndSet(ENVIANDO, CORTADO)

    private companion object {
        const val ARMADO = 0
        const val ENVIANDO = 1
        const val LEYENDO = 2
        const val CORTADO = 3
    }
}

/**
 * Envuelve el socket TLS que arma OkHttp. Sólo los bytes de la PETICIÓN (headers y cuerpo) pasan por su `OutputStream`;
 * el saludo TLS va por dentro del socket envuelto. Cada `write` revisa el plazo antes de escribir.
 */
internal class FabricaConPlazo(
    private val delegada: SSLSocketFactory,
    private val medidor: Medidor,
    /** 9e r1: el tope del saludo TLS; Task 3: lo que queda hasta `cuerpoCompletoAntesDe` al arrancar la llamada. */
    private val saludoMs: Long,
) : SSLSocketFactory() {

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
        val tls = delegada.createSocket(s, host, port, autoClose) as SSLSocket
        // El saludo lee con el `soTimeout` del socket; OkHttp lo vuelve a poner en su `readTimeout` al armar el códec, así que la
        // lectura de la respuesta no cambia. Nunca 0 (sería sin límite).
        tls.soTimeout = minOf(saludoMs, medidor.restante()).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        // Sin el adaptador de plataforma de OkHttp (no reconoce el envoltorio), el SNI se pone aquí.
        runCatching { tls.sslParameters = tls.sslParameters.apply { serverNames = listOf(SNIHostName(host)) } }
        return SocketConPlazo(tls, medidor)
    }

    override fun getDefaultCipherSuites(): Array<String> = delegada.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegada.supportedCipherSuites

    // OkHttp sólo arma TLS encima de su propio socket; las otras formas no se usan.
    override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        throw UnsupportedOperationException()
}

internal class SocketConPlazo(private val d: SSLSocket, private val medidor: Medidor) : SSLSocket() {

    private val salida: OutputStream by lazy {
        val real = d.outputStream
        object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (len == 0) return
                medidor.antesDeEscribir(len)
                real.write(b, off, len)
            }
            override fun flush() {
                medidor.antesDeVaciar()
                real.flush()
                medidor.despuesDeVaciar()
            }
            override fun close() = real.close()
        }
    }

    override fun getOutputStream(): OutputStream = salida
    override fun getInputStream(): InputStream = d.inputStream

    override fun startHandshake() = d.startHandshake()
    override fun getSession(): SSLSession = d.session
    override fun getHandshakeSession(): SSLSession? = d.handshakeSession
    // Sin `getApplicationProtocol`: sólo HTTP/1.1, sin ALPN (OkHttp atrapa el UnsupportedOperationException por defecto).
    override fun getSSLParameters(): SSLParameters = d.sslParameters
    override fun setSSLParameters(params: SSLParameters?) { d.sslParameters = params }
    override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
    override fun getEnabledCipherSuites(): Array<String> = d.enabledCipherSuites
    override fun setEnabledCipherSuites(suites: Array<String>?) { d.enabledCipherSuites = suites }
    override fun getSupportedProtocols(): Array<String> = d.supportedProtocols
    override fun getEnabledProtocols(): Array<String> = d.enabledProtocols
    override fun setEnabledProtocols(protocols: Array<String>?) { d.enabledProtocols = protocols }
    override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener?) = d.addHandshakeCompletedListener(listener)
    override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener?) =
        d.removeHandshakeCompletedListener(listener)
    override fun setUseClientMode(mode: Boolean) { d.useClientMode = mode }
    override fun getUseClientMode(): Boolean = d.useClientMode
    override fun setNeedClientAuth(need: Boolean) { d.needClientAuth = need }
    override fun getNeedClientAuth(): Boolean = d.needClientAuth
    override fun setWantClientAuth(want: Boolean) { d.wantClientAuth = want }
    override fun getWantClientAuth(): Boolean = d.wantClientAuth
    override fun setEnableSessionCreation(flag: Boolean) { d.enableSessionCreation = flag }
    override fun getEnableSessionCreation(): Boolean = d.enableSessionCreation

    override fun close() { d.close(); super.close() }
    override fun isClosed(): Boolean = d.isClosed
    override fun isConnected(): Boolean = d.isConnected
    override fun isBound(): Boolean = d.isBound
    override fun shutdownInput() = d.shutdownInput()
    override fun shutdownOutput() = d.shutdownOutput()
    override fun isInputShutdown(): Boolean = d.isInputShutdown
    override fun isOutputShutdown(): Boolean = d.isOutputShutdown
    override fun getInetAddress(): InetAddress? = d.inetAddress
    override fun getLocalAddress(): InetAddress = d.localAddress
    override fun getPort(): Int = d.port
    override fun getLocalPort(): Int = d.localPort
    override fun getRemoteSocketAddress(): SocketAddress? = d.remoteSocketAddress
    override fun getLocalSocketAddress(): SocketAddress? = d.localSocketAddress
    override fun setSoTimeout(timeout: Int) { d.soTimeout = timeout }
    override fun getSoTimeout(): Int = d.soTimeout
    override fun setTcpNoDelay(on: Boolean) { d.tcpNoDelay = on }
    override fun getTcpNoDelay(): Boolean = d.tcpNoDelay
    override fun setKeepAlive(on: Boolean) { d.keepAlive = on }
    override fun getKeepAlive(): Boolean = d.keepAlive

    override fun toString() = "SocketConPlazo"
}
