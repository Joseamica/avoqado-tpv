package com.avoqado.cobropropio.red

import com.avoqado.cobropropio.blumon.CuerpoDeBlumon
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class EnvioUnicoTest {

    private val localhost = InetAddress.getByName("localhost")
    private val certificado = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val delServidor = HandshakeCertificates.Builder().heldCertificate(certificado).build()
    private val delCliente = HandshakeCertificates.Builder().addTrustedCertificate(certificado.certificate).build()
    private val server = MockWebServer().apply {
        useHttps(delServidor.sslSocketFactory(), false)
        start(localhost, 0)
    }
    private val ahora = { System.nanoTime() / 1_000_000 }
    private val dnsFijo = dns { listOf(localhost) }

    @After fun cerrar() = server.shutdown()

    /**
     * Task 15: sin programador (producción), los vigías de los plazos corren en el hilo `envio-unico-vigia` con reloj de pared:
     * con `ahora` congelado en 0, el vigía igual dispara al pasar su plazo real.
     */
    @Test fun `los vigias de produccion van en su hilo con reloj de pared`() {
        val hilo = CompletableFuture<String>()
        val inicio = System.nanoTime()
        EnvioUnico(endpoints(server.port)) { 0L }.programar(50) { hilo.complete(Thread.currentThread().name) }
        assertEquals("envio-unico-vigia", hilo.get(5, TimeUnit.SECONDS))
        assertTrue("esperó su plazo de pared", System.nanoTime() - inicio >= 50_000_000L)
    }

    private fun endpoints(puerto: Int) = Endpoints("https://localhost:$puerto/oauth/token", "https://localhost:$puerto/")
    private fun envio(puerto: Int = server.port, dns: Dns = dnsFijo, reloj: () -> Long = ahora) =
        EnvioUnico(endpoints(puerto), reloj, delCliente.trustManager, dns)

    /**
     * Ola final, 5ª parte (R24-5, r26): un reloj de PRUEBA para las pruebas del plazo. No avanza solo: la prueba lo mueve en el
     * punto exacto que quiere (el DNS o el gancho antes de escribir), así que ninguna pausa del runner cambia el veredicto. El
     * plazo queda 60 s adelante en ese reloj, lejos de cualquier temporizador real.
     */
    private class RelojDePrueba {
        val ms = AtomicLong(1_000_000)
        val plazo = ms.get() + 60_000
        fun vencer() = ms.set(plazo + 1)
    }
    private fun url(puerto: Int = server.port, ruta: String = "retail/present/charge") = "https://localhost:$puerto/$ruta"
    private fun cuerpo(relleno: Int = 0) = CuerpoDeBlumon.desde(
        JsonObject().apply {
            addProperty("reference", "0f8fad5bd9cb469fa165b0867728950e")
            if (relleno > 0) addProperty("relleno", "a".repeat(relleno))
        },
    )

    private fun dns(resolver: () -> List<InetAddress>) = object : Dns {
        override fun lookup(hostname: String) = resolver()
    }

    /** Task 3: la forma de hoy de la sesión y T9 (sin plazo del primer byte; toda la llamada a su espera). */
    private suspend fun EnvioUnico.postSinPlazo(url: String, autorizacion: String?, cuerpo: CuerpoDeBlumon, espera: Duration) =
        post(url, autorizacion, cuerpo, espera, {}, hastaSuEspera(espera))

    /** Task 3: los tres plazos, absolutos, a [primer], [cuerpo] y [lectura] ms de [desde]. */
    private fun limites(desde: Long, primer: Long, cuerpo: Long, lectura: Long) =
        LimitesDelEnvio(desde + primer, desde + cuerpo, desde + lectura)

    @Test fun `un 503 con Retry-After 0 no se reenvia`() {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setBody("{}"))
        val r = runBlocking { envio().postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds) }
        assertEquals(503, (r as Respuesta.Http).codigo)
        assertEquals(1, server.requestCount)
    }

    /** R1-3 / v5 §2.2: el cliente que copia cada llamada no trae nada ajeno (sólo el pinning y los plazos cambian). */
    @Test fun `el cliente base no trae nada ajeno`() {
        val c = envio().base
        assertTrue(c.interceptors.isEmpty() && c.networkInterceptors.isEmpty())
        assertSame(okhttp3.Authenticator.NONE, c.authenticator)
        assertSame(okhttp3.Authenticator.NONE, c.proxyAuthenticator)
        assertSame(okhttp3.CookieJar.NO_COOKIES, c.cookieJar)
        assertEquals(null, c.cache)
        assertFalse(c.followRedirects || c.followSslRedirects || c.retryOnConnectionFailure)
        assertTrue(c.dispatcher.maxRequestsPerHost >= 64)
        assertSame(okhttp3.EventListener.NONE, c.eventListenerFactory.create(c.newCall(okhttp3.Request.Builder().url(url()).build())))
        assertEquals(listOf(Protocol.HTTP_1_1), c.protocols)
    }

    @Test fun `no sigue redirecciones`() {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "/device/init"))
        server.enqueue(MockResponse().setBody("{}"))
        val r = runBlocking { envio().postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds) }
        assertEquals(307, (r as Respuesta.Http).codigo)
        assertEquals(1, server.requestCount)
    }

    @Test fun `mas de 64 KB es SinRespuesta`() {
        server.enqueue(MockResponse().setBody("{\"x\":\"" + "a".repeat(70_000) + "\"}"))
        val r = runBlocking { envio().postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds) }
        assertTrue(r is Respuesta.SinRespuesta)
        assertEquals(1, server.requestCount)
    }

    @Test fun `origen fuera de la lista no sale`() {
        val otro = MockWebServer().apply { useHttps(delServidor.sslSocketFactory(), false); start(localhost, 0) }
        try {
            val e = envio()
            for (destino in listOf(
                url(puerto = otro.port),
                "https://example.com/retail/present/charge",
                url(ruta = "device/otra"),
                url(ruta = "retail/present/reverse"),
                url(ruta = "device/init?x=1"),
                "https://usuario:clave@localhost:${server.port}/retail/present/charge",
                "no es url",
            )) {
                assertSame(destino, Respuesta.NoEnviada, runBlocking { e.postSinPlazo(destino, null, cuerpo(), 5.seconds) })
            }
            assertEquals(0, server.requestCount)
            assertEquals(0, otro.requestCount)
        } finally { otro.shutdown() }
    }

    @Test fun `http sin s no sale`() {
        val r = runBlocking { envio().postSinPlazo("http://localhost:${server.port}/retail/present/charge", null, cuerpo(), 5.seconds) }
        assertSame(Respuesta.NoEnviada, r)
        assertEquals(0, server.requestCount)
        assertThrows(IllegalArgumentException::class.java) { Endpoints("http://localhost/oauth/token", "https://localhost/") }
        assertThrows(IllegalArgumentException::class.java) { Endpoints("https://localhost/oauth/token", "http://localhost/") }
    }

    @Test fun `cancelar la corrutina cancela la llamada`() {
        ServidorCrudo(delServidor).use { crudo ->
            runBlocking {
                val llamada = async { envio(puerto = crudo.puerto).postSinPlazo(url(crudo.puerto), "Bearer prueba", cuerpo(), 30.seconds) }
                // 5ª parte: estas dos miden tiempo real por naturaleza (que la petición llegue y que cancelar sea pronto); sólo se
                // hicieron holgadas. Sin cancelar de verdad, la llamada esperaría sus 30 s.
                val limite = ahora() + 20_000
                while (crudo.leidos.get() <= 0 && ahora() < limite) delay(10)
                assertTrue("la peticion llego", crudo.leidos.get() > 0)
                val antes = ahora()
                llamada.cancel()
                val cancelada = try { llamada.await(); false } catch (_: CancellationException) { true }
                assertTrue(cancelada)
                assertTrue("cancela pronto", ahora() - antes < 10_000)
            }
            // El servidor ve el socket cerrado: la llamada de OkHttp se canceló, no sólo la corrutina.
            assertTrue(crudo.terminado.get(3, TimeUnit.SECONDS) > 0)
        }
    }

    @Test fun `primer byte vencido da NoEnviada sin peticion`() {
        val r = runBlocking { envio().post(url(), "Bearer prueba", cuerpo(), 5.seconds, {}, limites(ahora(), -1, 5_000, 5_000)) }
        assertSame(Respuesta.NoEnviada, r)
        assertEquals(0, server.requestCount)
    }

    @Test fun `techo en el transporte cancela antes de los headers`() {
        // Ola final, 5ª parte (r26): el plazo vence EN el DNS, con el transporte ya adentro (el medidor ya existe), en el reloj de
        // prueba. El techo real de la llamada (1 s: `espera`) la corta mientras el DNS sigue colgado. El veredicto no depende de
        // cuánto tarde ese techo: si llegara tarde y el DNS volviera, el primer write encuentra el plazo vencido y tampoco sale
        // un byte. La pausa del DNS sólo deja que el techo actúe primero.
        val reloj = RelojDePrueba()
        val lento = dns { reloj.vencer(); Thread.sleep(2_000); listOf(localhost) }
        val e = envio(dns = lento, reloj = reloj.ms::get)
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 1.seconds, {}, LimitesDelEnvio(reloj.plazo, reloj.plazo, reloj.ms.get() + 1_000)) }
        assertSame(Respuesta.NoEnviada, r)
        assertEquals(0L, e.bytesDelUltimoEnvio)
        Thread.sleep(200)
        assertEquals(0, server.requestCount)
    }

    /** H6: el escritor gana `ARMADO→ENVIANDO` y vuelve a leer el reloj: un CAS ganado después del plazo no escribe (`NoEnviada`). */
    @Test fun `el CAS ganado despues del plazo no escribe`() {
        ServidorCrudo(delServidor).use { crudo ->
            val reloj = RelojDePrueba()
            val e = envio(puerto = crudo.puerto, reloj = reloj.ms::get)
            // Ya pasó la revisión previa al envío y el saludo TLS: justo antes del primer write, el plazo vence (5ª parte: en el
            // reloj de prueba, sin esperar tiempo real).
            e.ganchoAntesDeEscribir = { escritos -> if (escritos == 0L) reloj.vencer() }
            val r = runBlocking {
                e.post(url(crudo.puerto), "Bearer prueba", cuerpo(), 10.seconds, {}, LimitesDelEnvio(reloj.plazo, reloj.plazo, reloj.ms.get() + 10_000))
            }
            assertSame(Respuesta.NoEnviada, r)
            assertEquals(0L, e.bytesDelUltimoEnvio)
            assertEquals("ni un byte de aplicacion", 0L, crudo.terminado.get(5, TimeUnit.SECONDS))
        }
    }

    /**
     * 9e #1: el plazo del primer byte y el del cuerpo sólo frenan el ENVÍO. Una petición que salió antes se lee hasta `lecturaHasta`: un
     * `REVERSADA` que llega 2 s después del techo no se pierde como «sin respuesta». Tiempo real por naturaleza (el plazo de
     * la llamada es de OkHttp): una llamada de calentamiento antes, para que el saludo TLS de la buena quepa holgado en 3 s.
     */
    @Test fun `la lectura sigue despues del plazo del envio`() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}").setHeadersDelay(5, TimeUnit.SECONDS))
        val e = envio()
        val r = runBlocking {
            e.postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds)
            e.post(url(), "Bearer prueba", cuerpo(), 15.seconds, {}, limites(ahora(), 3_000, 3_000, 15_000))
        }
        assertEquals(r.toString(), 200, (r as? Respuesta.Http)?.codigo)
        assertEquals(2, server.requestCount)
    }

    /**
     * 9e r1 (Codex #1): un servidor que acepta la conexión y nunca contesta el saludo TLS (la conexión que se cuelga sin
     * entregar). Con su tope de envío, la llamada se corta a ese tope y nunca después del primer byte; sin él, se comía
     * toda su `espera`. Tiempo real por naturaleza (el saludo lo cuelga el socket).
     */
    @Test fun `una conexion que se cuelga sin entregar se corta a su tope de envio`() {
        java.net.ServerSocket(0, 50, localhost).use { mudo ->
            val aceptadas = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
            thread(isDaemon = true) { runCatching { while (true) aceptadas += mudo.accept() } }
            val e = envio(puerto = mudo.localPort)
            for ((tope, esperado) in listOf(30_000L to 2_000L, 1_500L to 1_500L)) {
                val inicio = ahora()
                val r = runBlocking { e.post(url(mudo.localPort), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(inicio, tope, minOf(2_000L, tope), 10_000)) }
                val tardo = ahora() - inicio
                assertTrue("$r tardó $tardo ms; se esperaba ~$esperado", tardo in (esperado - 500)..(esperado + 2_500))
                assertTrue(r.toString(), r is Respuesta.SinRespuesta || r === Respuesta.NoEnviada)
                assertEquals(0L, e.bytesDelUltimoEnvio)
            }
            aceptadas.forEach { runCatching { it.close() } }
        }
    }

    /**
     * 9e r2 (Codex #1): el DNS va dentro del MISMO tope de envío. Un DNS colgado más que el tope corta la vuelta a su tope, sin
     * bytes y como duda (el plazo de la vuelta no venció), y la petición ya no sale cuando el DNS por fin contesta.
     */
    @Test fun `un DNS colgado se corta al tope de envio y la peticion ya no sale`() {
        server.enqueue(MockResponse().setBody("{}"))
        val e = envio(dns = dns { Thread.sleep(3_000); listOf(localhost) })
        val inicio = ahora()
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(inicio, 30_000, 1_000, 10_000)) }
        val tardo = ahora() - inicio
        assertTrue("$r tardó $tardo ms; el tope de envío es 1 s", tardo in 800L..2_000L)
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        Thread.sleep(3_000) // el DNS ya contestó: la llamada cortada no sale
        assertEquals(0, server.requestCount)
    }

    /**
     * 9e r3 (Codex #1): OkHttp avisa `requestBodyEnd` con la petición todavía en su búfer y la vacía después. Si el hilo se traba
     * justo ahí más allá del tope de envío, la vuelta se corta a su tope y nada se escribe después: el plazo manda en el socket.
     */
    @Test fun `el vaciado despues de requestBodyEnd respeta el tope de envio`() {
        server.enqueue(MockResponse().setBody("{}"))
        val e = envio()
        e.ganchoAntesDeEscribir = { escritos -> if (escritos == 0L) Thread.sleep(2_500) } // la primera escritura ES el vaciado
        val inicio = ahora()
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(inicio, 30_000, 1_000, 10_000)) }
        val tardo = ahora() - inicio
        assertTrue("$r tardó $tardo ms; el tope de envío es 1 s", tardo in 800L..2_000L)
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        Thread.sleep(2_500) // el hilo ya se destrabó: no escribió nada
        assertEquals(0, server.requestCount)
    }

    /**
     * H6: el `flush` del cuerpo completo regresa antes del tope y pasa a LEYENDO. El vigía ya no corta y la respuesta que llega
     * después del tope (un REVERSADA en +46) se lee. Task 3: el gancho del vaciado ahora corre ENTRE el flush y LEYENDO, así que
     * una pausa ahí es otro caso (`cortado entre el flush y LEYENDO`); aquí el hilo no se pausa y la espera la pone el servidor.
     */
    @Test fun `un envio completo se lee aunque la respuesta llegue despues del tope`() {
        server.enqueue(MockResponse().setBody("{\"reversada\":true}").setHeadersDelay(2_000, TimeUnit.MILLISECONDS))
        val e = envio()
        val vaciadoEn = AtomicLong(-1)
        e.ganchoDelVaciado = { cuerpoTerminado, regreso -> if (regreso && cuerpoTerminado) vaciadoEn.compareAndSet(-1, ahora()) }
        val inicio = ahora()
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(inicio, 30_000, 1_000, 10_000)) }
        assertTrue("el flush final regresó antes del tope: ${vaciadoEn.get() - inicio} ms", vaciadoEn.get() in inicio until inicio + 1_000)
        assertEquals(200, (r as? Respuesta.Http)?.codigo)
        assertTrue(r.cuerpoVaciado)
        assertEquals(1, server.requestCount)
    }

    /**
     * 9e r5a (Codex r5 #2): el `flush` real del final empieza antes del tope y se traba. El vigía todavía corta en ENVIANDO (H6): la
     * vuelta queda en duda (`SinRespuesta`, nunca `NoEnviada`) a su tope, y la siguiente vuelta sale.
     */
    @Test fun `un vaciado trabado se corta a su tope y deja salir otra vuelta`() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        val e = envio()
        val trabado = AtomicBoolean(false)
        e.ganchoDelVaciado = { cuerpoTerminado, regreso -> if (!regreso && cuerpoTerminado && trabado.compareAndSet(false, true)) Thread.sleep(3_000) }
        val inicio = ahora()
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(inicio, 30_000, 1_000, 10_000)) }
        val tardo = ahora() - inicio
        assertTrue(trabado.get())
        assertTrue("$r tardó $tardo ms; el tope de envío es 1 s", tardo in 800L..2_000L)
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        val otra = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(ahora(), 30_000, 1_000, 10_000)) }
        assertEquals(200, (otra as? Respuesta.Http)?.codigo)
    }

    /** 9e r2 (Codex #1): DNS, conexión, saludo y escritura comparten UN plazo: un DNS lento más un saludo mudo no lo suman. */
    @Test fun `el DNS y el saludo comparten un solo tope de envio`() {
        java.net.ServerSocket(0, 50, localhost).use { mudo ->
            val aceptadas = java.util.Collections.synchronizedList(mutableListOf<java.net.Socket>())
            thread(isDaemon = true) { runCatching { while (true) aceptadas += mudo.accept() } }
            val e = envio(puerto = mudo.localPort, dns = dns { Thread.sleep(1_500); listOf(localhost) })
            val inicio = ahora()
            val r = runBlocking { e.post(url(mudo.localPort), "Bearer prueba", cuerpo(), 10.seconds, {}, limites(inicio, 30_000, 2_000, 10_000)) }
            val tardo = ahora() - inicio
            assertTrue("$r tardó $tardo ms; el tope de envío es 2 s", tardo in 1_800L..3_000L)
            assertTrue(r.toString(), r is Respuesta.SinRespuesta)
            assertEquals(0L, e.bytesDelUltimoEnvio)
            aceptadas.forEach { runCatching { it.close() } }
        }
    }

    @Test fun `el cliente de Blumon solo habla HTTP 1 1 y no reusa conexiones`() {
        server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        val e = envio()
        runBlocking {
            e.postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds)
            e.postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds)
        }
        repeat(2) {
            val pedida = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertTrue(pedida.requestLine, pedida.requestLine.endsWith("HTTP/1.1"))
            assertEquals("cada llamada abre su propio socket", 0, pedida.sequenceNumber)
        }
    }

    @Test fun `plazo vencido despues de empezar a escribir es SinRespuesta y no NoEnviada`() {
        server.enqueue(MockResponse().setBody("{}"))
        val reloj = RelojDePrueba()
        val e = envio(reloj = reloj.ms::get)
        val pausado = AtomicBoolean(false)
        // 5ª parte: el plazo vence en el reloj de prueba después de los primeros bytes, sin esperar tiempo real.
        e.ganchoAntesDeEscribir = { escritos -> if (escritos > 0 && pausado.compareAndSet(false, true)) reloj.vencer() }
        val r = runBlocking {
            e.post(url(), "Bearer prueba", cuerpo(relleno = 200_000), 10.seconds, {}, LimitesDelEnvio(reloj.plazo, reloj.plazo, reloj.ms.get() + 10_000))
        }
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        assertTrue(e.bytesDelUltimoEnvio > 0)
    }

    @Test fun `cero bytes sin plazo vencido es SinRespuesta y no NoEnviada`() {
        val cerrado = java.net.ServerSocket(0, 1, localhost).use { it.localPort }
        val e = envio(puerto = cerrado)
        val r = runBlocking { e.post(url(cerrado), "Bearer prueba", cuerpo(), 5.seconds, {}, limites(ahora(), 60_000, 60_000, 5_000)) }
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        assertEquals(0L, e.bytesDelUltimoEnvio)
    }

    @Test fun `SinRespuesta no trae cuerpo ni url`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val r = runBlocking { envio().postSinPlazo(url(), "Bearer secreto", cuerpo(), 5.seconds) }
        assertTrue(r is Respuesta.SinRespuesta)
        val texto = r.toString()
        for (prohibido in listOf("localhost", "${server.port}", "retail", "secreto", "reference", "0f8fad5b")) {
            assertFalse(texto, texto.contains(prohibido))
        }
        assertEquals(1, server.requestCount)
    }

    // ───────────── Task 3: plazos ABSOLUTOS hasta el socket y la evidencia del cuerpo vaciado ─────────────
    // En el reloj de prueba, t0 = 1_000_000 (el arranque de `RelojDePrueba`, distinto de cero). La venta: (t0+5, t0+10, t0+15).

    private val t0 = 1_000_000L
    private val deVenta = LimitesDelEnvio(t0 + 5_000, t0 + 10_000, t0 + 15_000)

    private fun bytesDe(c: CuerpoDeBlumon) = Buffer().also { c.comoRequestBody().writeTo(it) }.size

    @Test fun `primer byte tarde no sale nada`() {
        ServidorCrudo(delServidor).use { crudo ->
            val reloj = RelojDePrueba()
            assertEquals(t0, reloj.ms.get())
            val e = envio(puerto = crudo.puerto, reloj = reloj.ms::get)
            // Ya pasó el chequeo con que arranca la llamada; justo antes del primer write, el reloj llega a t0 + 5.
            e.ganchoAntesDeEscribir = { escritos -> if (escritos == 0L) reloj.ms.set(t0 + 5_000) }
            val vistos = CopyOnWriteArrayList<EnvioObservado>()
            val r = runBlocking { e.post(url(crudo.puerto), "Bearer prueba", cuerpo(), 15.seconds, {}, deVenta) { vistos += it } }
            assertSame(Respuesta.NoEnviada, r)
            assertFalse(r.cuerpoVaciado)
            assertEquals(0L, e.bytesDelUltimoEnvio)
            assertEquals(listOf(EnvioObservado(bytes = 0, cuerpoVaciado = false)), vistos)
            assertEquals("ni un byte de aplicacion", 0L, crudo.terminado.get(5, TimeUnit.SECONDS))
        }
    }

    /** Prueba de conservación: en BASE el `min` con el plazo del primer byte y el recorte del vigía cortaban esta venta a +5. */
    @Test fun `un cuerpo empezado a tiempo termina aunque pase t0+5`() {
        server.enqueue(MockResponse().setBody("{}"))
        val reloj = RelojDePrueba()
        val e = envio(reloj = reloj.ms::get)
        val escrituras = AtomicInteger()
        // La primera escritura a t0 + 4.9; la segunda (y las demás) a t0 + 5.1, antes de t0 + 10.
        e.ganchoAntesDeEscribir = { escritos ->
            escrituras.incrementAndGet()
            reloj.ms.set(if (escritos == 0L) t0 + 4_900 else t0 + 5_100)
        }
        val c = cuerpo(relleno = 200_000)
        val r = runBlocking { e.post(url(), "Bearer prueba", c, 15.seconds, {}, deVenta) }
        assertTrue("hubo más de una escritura: ${escrituras.get()}", escrituras.get() >= 2)
        assertEquals(r.toString(), 200, (r as? Respuesta.Http)?.codigo)
        assertTrue("el flush final regresó", r.cuerpoVaciado)
        assertEquals("el cuerpo completo llegó", bytesDe(c), server.takeRequest(1, TimeUnit.SECONDS)!!.body.size)
    }

    /**
     * Ronda 1 (I1, M4): la de arriba sólo fija el `min` del `Medidor`, porque en tiempo real termina en milisegundos. Aquí corre
     * tiempo REAL entre escrituras: el primer byte vence a +300 ms y el cuerpo a +3 s, y la segunda escritura espera 1 s real. Un
     * temporizador (vigía o `writeTimeout`) recortado al primer byte corta a ~300 ms; el bueno deja terminar el cuerpo.
     */
    @Test fun `el temporizador de la venta no se recorta al primer byte en tiempo real`() {
        server.enqueue(MockResponse().setBody("{}"))
        val reloj = RelojDePrueba()
        val e = envio(reloj = reloj.ms::get)
        val pausado = AtomicBoolean(false)
        // La primera escritura a t0 + 100; antes de la segunda, 1 s real y el reloj del motor a t0 + 1.1 (pasó el primer byte).
        e.ganchoAntesDeEscribir = { escritos ->
            if (escritos == 0L) reloj.ms.set(t0 + 100)
            else if (pausado.compareAndSet(false, true)) { Thread.sleep(1_000); reloj.ms.set(t0 + 1_100) }
        }
        val c = cuerpo(relleno = 200_000)
        val r = runBlocking { e.post(url(), "Bearer prueba", c, 15.seconds, {}, LimitesDelEnvio(t0 + 300, t0 + 3_000, t0 + 15_000)) }
        assertTrue("hubo pausa real entre escrituras", pausado.get())
        assertEquals(r.toString(), 200, (r as? Respuesta.Http)?.codigo)
        assertTrue("el flush final regresó", r.cuerpoVaciado)
        assertEquals("el cuerpo completo llegó", bytesDe(c), server.takeRequest(1, TimeUnit.SECONDS)!!.body.size)
    }

    @Test fun `pasar t0+10 a media escritura corta`() {
        ServidorCrudo(delServidor).use { crudo ->
            val reloj = RelojDePrueba()
            val e = envio(puerto = crudo.puerto, reloj = reloj.ms::get)
            e.ganchoAntesDeEscribir = { escritos -> reloj.ms.set(if (escritos == 0L) t0 + 4_900 else t0 + 10_000) }
            val c = cuerpo(relleno = 200_000)
            val r = runBlocking { e.post(url(crudo.puerto), "Bearer prueba", c, 15.seconds, {}, deVenta) }
            assertTrue(r.toString(), r is Respuesta.SinRespuesta)
            assertFalse(r.cuerpoVaciado)
            assertTrue(e.bytesDelUltimoEnvio > 0)
            val recibidos = crudo.terminado.get(5, TimeUnit.SECONDS)
            assertTrue("cuerpo incompleto: $recibidos de ${bytesDe(c)}", recibidos in 1 until bytesDe(c))
        }
    }

    /**
     * El vigía corta con el hilo detenido ENTRE el `flush` final que ya regresó y el paso a LEYENDO: el cuerpo sí salió. El gancho
     * espera a que el corte se entregue (sin depender de cuánto duerma). Una llamada antes calienta el saludo TLS, para que el
     * flush final llegue holgado antes del plazo del cuerpo (2 s reales: el reloj de prueba no se mueve).
     */
    @Test fun `cortado entre el flush y LEYENDO`() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        val reloj = RelojDePrueba()
        val e = envio(reloj = reloj.ms::get)
        runBlocking { e.postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds) }
        val enElHueco = AtomicBoolean(false)
        val entregado = CountDownLatch(1)
        e.ganchoDelVaciado = { terminado, regreso ->
            if (terminado && regreso && enElHueco.compareAndSet(false, true)) entregado.await(10, TimeUnit.SECONDS)
        }
        val vistos = CopyOnWriteArrayList<EnvioObservado>()
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 15.seconds, {}, LimitesDelEnvio(t0 + 1_000, t0 + 2_000, t0 + 15_000)) { vistos += it } }
        entregado.countDown()
        assertTrue("se detuvo en el hueco", enElHueco.get())
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        assertTrue("el cuerpo sí salió", r.cuerpoVaciado)
        assertEquals(listOf(true), vistos.map { it.cuerpoVaciado })
    }

    @Test fun `corte antes del flush final`() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        val reloj = RelojDePrueba()
        val e = envio(reloj = reloj.ms::get)
        runBlocking { e.postSinPlazo(url(), "Bearer prueba", cuerpo(), 5.seconds) }
        val antesDelFlush = AtomicBoolean(false)
        val entregado = CountDownLatch(1)
        e.ganchoDelVaciado = { terminado, regreso ->
            if (terminado && !regreso && antesDelFlush.compareAndSet(false, true)) entregado.await(10, TimeUnit.SECONDS)
        }
        val vistos = CopyOnWriteArrayList<EnvioObservado>()
        val r = runBlocking { e.post(url(), "Bearer prueba", cuerpo(), 15.seconds, {}, LimitesDelEnvio(t0 + 1_000, t0 + 2_000, t0 + 15_000)) { vistos += it } }
        entregado.countDown()
        assertTrue("se detuvo antes del flush final", antesDelFlush.get())
        assertTrue(r.toString(), r is Respuesta.SinRespuesta)
        assertFalse(r.cuerpoVaciado)
        assertEquals(listOf(false), vistos.map { it.cuerpoVaciado })
        assertTrue("sí escribió antes del flush", vistos.single().bytes > 0)
    }

    @Test fun `cero bytes se ven del lado emisor`() {
        val reloj = RelojDePrueba().apply { ms.set(t0 + 5_000) } // el primer byte ya venció al llamar
        val vistos = CopyOnWriteArrayList<EnvioObservado>()
        val r = runBlocking { envio(reloj = reloj.ms::get).post(url(), "Bearer prueba", cuerpo(), 15.seconds, {}, deVenta) { vistos += it } }
        assertSame(Respuesta.NoEnviada, r)
        assertEquals(listOf(EnvioObservado(bytes = 0, cuerpoVaciado = false)), vistos)
        assertEquals("el servidor simulado no recibió nada", 0, server.requestCount)
    }

    @Test fun `Http toString oculto`() {
        val texto = Respuesta.Http(200, "{\"data\":\"4111111111111111\",\"access_token\":\"tok\"}", true).toString()
        assertFalse(texto, texto.contains("4111"))
        assertFalse(texto, texto.contains("tok"))
        assertTrue(texto, texto.contains("200"))
    }

    /** Un servidor TLS crudo que sólo cuenta los bytes de aplicación que recibe (después del saludo TLS). */
    private class ServidorCrudo(certificados: HandshakeCertificates) : AutoCloseable {
        private val socket = certificados.sslContext().serverSocketFactory
            .createServerSocket(0, 1, InetAddress.getByName("localhost")) as SSLServerSocket
        val puerto: Int get() = socket.localPort
        val leidos = AtomicLong(0)
        val terminado = CompletableFuture<Long>()

        init {
            thread(isDaemon = true) {
                try {
                    (socket.accept() as SSLSocket).use { s ->
                        s.startHandshake()
                        val buf = ByteArray(4096)
                        try {
                            while (true) {
                                val k = s.inputStream.read(buf)
                                if (k < 0) break
                                leidos.addAndGet(k.toLong())
                            }
                        } catch (_: IOException) {
                        }
                        terminado.complete(leidos.get())
                    }
                } catch (_: IOException) {
                    terminado.complete(-1)
                }
            }
        }

        override fun close() = socket.close()
    }
}
