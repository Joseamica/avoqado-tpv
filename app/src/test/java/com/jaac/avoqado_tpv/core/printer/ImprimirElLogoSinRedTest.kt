package com.jaac.avoqado_tpv.core.printer

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

/** hz:23711749:D1: el papel nunca espera a internet por el logo. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImprimirElLogoSinRedTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = SecureStorage(context).also {
        val prefs = context.getSharedPreferences("logo-en-papel", Context.MODE_PRIVATE)
        SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }.set(it, lazyOf(prefs))
    }
    private val sitio = MockWebServer()
    private var logos = LogoDelTicket(context)
    private val papel = mutableListOf<Bitmap>()

    @Before fun setUp() {
        sitio.start()
        storage.saveVenueId("negocio-a")
        // Sin los recursos de la app en estas pruebas, el logo de Avoqado se representa con un cuadro negro.
        mockkStatic(BitmapFactory::class)
        every { BitmapFactory.decodeResource(any(), any()) } answers { cuadro(Color.BLACK) }
    }

    @After fun tearDown() {
        unmockkStatic(BitmapFactory::class)
        sitio.shutdown()
    }

    private fun cuadro(color: Int) = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun impresora(): PrinterManager {
        val device = mockk<com.pax.dal.IPrinter>(relaxed = true)
        every { device.printBitmap(capture(papel)) } answers { Unit }
        every { device.start() } returns 0
        return PrinterManager(context, storage, mockk(relaxed = true), logos).also { manager ->
            PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }
                .set(manager, lazyOf(ImpresoraPax(device)))
            PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, true)
        }
    }

    private fun colorDelLogo(): Int = papel.first().let { it.getPixel(it.width / 2, it.height / 2) }

    private fun png(color: Int, lado: Int = 300): Buffer = Buffer().also {
        Bitmap.createBitmap(lado, lado, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it.outputStream())
    }

    private fun url(ruta: String) = sitio.url(ruta).toString()
    private fun carpeta() = java.io.File(context.filesDir, "logo-del-ticket")

    private fun imprime(logo: String?): Int {
        papel.clear()
        assertThat(impresora().printReceipt(receiptUrl = null, amount = "10.00", authCode = "1", venueLogoUrl = logo).isSuccess).isTrue()
        return colorDelLogo()
    }

    /** Sólo mira la carpeta: preguntar por el logo ya lo mandaría bajar. */
    private fun hastaQueSalga(color: Int, logo: String, guardados: Int = 1) {
        val tope = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while ((carpeta().list { _, n -> n.endsWith(".png") }?.size ?: 0) < guardados && System.nanoTime() < tope) Thread.sleep(20)
        assertThat(imprime(logo)).isEqualTo(color)
    }

    @Test fun `el sitio del logo no contesta - el papel no espera, ni con esa descarga en camino, y sale con el de Avoqado`() {
        sitio.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val logo = url("/logo.png")
        logos.bajarAparte(logo)
        assertThat(sitio.takeRequest(5, TimeUnit.SECONDS)).isNotNull() // la descarga ya está colgada

        val inicio = System.nanoTime()
        assertThat(impresora().printReceipt(receiptUrl = null, amount = "10.00", authCode = "1", venueLogoUrl = logo).isSuccess).isTrue()
        assertThat(impresora().printKioskReceipt(orderNumber = "1", receiptUrl = null, amount = "10.00", venueLogoUrl = logo).isSuccess).isTrue()
        val ms = (System.nanoTime() - inicio) / 1_000_000

        assertWithMessage("lo que esperó el papel (ms)").that(ms).isLessThan(3_000)
        assertThat(papel.map { it.getPixel(it.width / 2, it.height / 2) }.first()).isEqualTo(Color.BLACK)
        assertWithMessage("imprimir no forma otra descarga").that(sitio.requestCount).isEqualTo(1)
    }

    @Test fun `sale el guardado, sin red y tambien tras reiniciar la app`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        val logo = url("/a.png")
        logos.bajarSiFalta(logo)
        sitio.shutdown()
        assertThat(imprime(logo)).isEqualTo(Color.RED)

        logos = LogoDelTicket(context) // la app se reinició: sólo queda el disco
        assertThat(imprime(logo)).isEqualTo(Color.RED)
        assertThat(sitio.requestCount).isEqualTo(1)
    }

    @Test fun `si al imprimir falta, ese papel no espera y el siguiente ya lo trae`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)).setBodyDelay(300, TimeUnit.MILLISECONDS))
        assertThat(imprime(url("/a.png"))).isEqualTo(Color.BLACK)
        hastaQueSalga(Color.RED, url("/a.png"))
        assertThat(sitio.requestCount).isEqualTo(1)
    }

    @Test fun `la misma direccion no se baja dos veces, ni con refrescos a la vez`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)).setBodyDelay(200, TimeUnit.MILLISECONDS))
        repeat(5) { logos.bajarAparte(url("/a.png")) }
        hastaQueSalga(Color.RED, url("/a.png"))
        repeat(5) { logos.bajarSiFalta(url("/a.png")) }
        assertThat(sitio.requestCount).isEqualTo(1)
    }

    /** Codex r1 #3 y #4: la imagen nunca se separa de su dirección, pase lo que pase con las demás descargas. */
    @Test fun `cada direccion saca su propio logo, aunque otra termine tarde o el nuevo falle`() {
        sitio.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/a.png" -> MockResponse().setBody(png(Color.RED))
                "/b.png" -> MockResponse().setBody(png(Color.BLUE)).setBodyDelay(500, TimeUnit.MILLISECONDS)
                else -> MockResponse().setResponseCode(500)
            }
        }
        logos.bajarSiFalta(url("/a.png"))
        logos.bajarAparte(url("/b.png"))
        assertThat(imprime(url("/c.png"))).isEqualTo(Color.BLACK) // C falla: ni A ni B
        hastaQueSalga(Color.BLUE, url("/b.png"), guardados = 2)
        assertThat(imprime(url("/c.png"))).isEqualTo(Color.BLACK)
        assertThat(imprime(url("/a.png"))).isEqualTo(Color.RED) // el dueño regresó al primero
        assertThat(imprime(null)).isEqualTo(Color.BLACK) // lo quitó
    }

    @Test fun `el logo guardado es de su negocio aunque la terminal cambie antes o despues de guardarlo`() {
        storage.saveVenueId("negocio-a")
        storage.saveVenueLogo("negocio-a", "https://sitio/a.png")
        assertThat(storage.getVenueLogo()).isEqualTo("https://sitio/a.png")
        storage.saveVenueId("negocio-b")
        assertThat(storage.getVenueLogo()).isNull()
        storage.saveVenueLogo("negocio-a", "https://sitio/a.png") // la respuesta atrasada de A
        assertThat(storage.getVenueLogo()).isNull()
        storage.saveVenueLogo("negocio-b", "https://sitio/b.png")
        assertThat(storage.getVenueLogo()).isEqualTo("https://sitio/b.png")
        storage.saveVenueLogo("negocio-b", null) // el dueño lo quitó
        assertThat(storage.getVenueLogo()).isNull()
    }

    @Test fun `sin red no deja archivo y se vuelve a intentar con los siguientes datos`() {
        repeat(4) { sitio.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) } // OkHttp reintenta por su cuenta
        logos.bajarSiFalta(url("/a.png"))
        assertThat(carpeta().list()!!.toList()).isEmpty()
        sitio.dispatcher = okhttp3.mockwebserver.QueueDispatcher()
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        logos.bajarSiFalta(url("/a.png"))
        assertThat(imprime(url("/a.png"))).isEqualTo(Color.RED)
    }

    /** Codex r1 #5: se espera un rato para no gastar datos, pero la misma dirección se recupera sola. */
    @Test fun `si el sitio contesta otra cosa no se insiste en cada papel, y pasado el rato se recupera`() {
        listOf(
            "/a-medias.png" to MockResponse().setBody(png(Color.RED)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            "/404.png" to MockResponse().setResponseCode(404),
            "/texto.png" to MockResponse().setBody("<html>entra al WiFi</html>"),
            "/pesado.png" to MockResponse().setBody(Buffer().write(ByteArray(6 * 1024 * 1024))),
        ).forEachIndexed { i, (ruta, mala) ->
            val antes = sitio.requestCount
            sitio.enqueue(mala)
            repeat(3) { logos.bajarSiFalta(url(ruta)) }
            assertWithMessage(ruta).that(sitio.requestCount - antes).isEqualTo(1)
            assertWithMessage(ruta).that(imprime(url(ruta))).isEqualTo(Color.BLACK)

            @Suppress("UNCHECKED_CAST")
            val espera = LogoDelTicket::class.java.getDeclaredField("noAntesDe").apply { isAccessible = true }.get(logos) as MutableMap<String, Long>
            assertWithMessage(ruta).that(TimeUnit.NANOSECONDS.toMinutes(espera.getValue(url(ruta)) - System.nanoTime())).isIn(8L..10L)
            espera[url(ruta)] = System.nanoTime() - 1 // pasaron los 10 min
            sitio.enqueue(MockResponse().setBody(png(Color.RED)))
            logos.bajarSiFalta(url(ruta))
            hastaQueSalga(Color.RED, url(ruta), guardados = i + 1) // la puede estar bajando el papel de arriba, en segundo plano
        }
    }

    @Test fun `si no se puede escribir en el disco tampoco se insiste en cada papel`() {
        carpeta().deleteRecursively()
        carpeta().writeText("no es una carpeta") // como el disco lleno: crear el archivo truena
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        repeat(3) { logos.bajarSiFalta(url("/a.png")) }
        assertThat(sitio.requestCount).isEqualTo(1)
    }

    @Test fun `un archivo danado no sale en el papel y se vuelve a bajar`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        logos.bajarSiFalta(url("/a.png"))
        carpeta().listFiles()!!.single().writeText("")
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        assertThat(imprime(url("/a.png"))).isEqualTo(Color.BLACK)
        hastaQueSalga(Color.RED, url("/a.png"))
    }

    @Test fun `un logo enorme se guarda chico, y se van los viejos que ya nadie pide`() {
        for (ruta in listOf("/viejo.png", "/en-uso.png")) {
            sitio.enqueue(MockResponse().setBody(png(Color.RED)))
            logos.bajarSiFalta(url(ruta))
        }
        carpeta().listFiles()!!.forEach { it.setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)) }
        logos.bajarSiFalta(url("/en-uso.png")) // llegaron otra vez los datos del negocio
        sitio.enqueue(MockResponse().setBody(png(Color.BLUE, lado = 4000)))
        logos.bajarSiFalta(url("/grande.png"))
        assertThat(logos.guardado(url("/grande.png"))!!.width).isAtMost(1000)
        assertThat(carpeta().list()).hasLength(2)
        assertThat(logos.guardado(url("/en-uso.png"))).isNotNull()
    }
}
