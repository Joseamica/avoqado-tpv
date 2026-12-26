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
import kotlinx.coroutines.runBlocking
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
    private var logos = LogoDelTicket(context, storage)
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

    @Test fun `el sitio del logo no contesta - el papel no abre conexion ni espera y sale con el de Avoqado`() {
        sitio.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val url = sitio.url("/logo.png").toString()

        val inicio = System.nanoTime()
        assertThat(impresora().printReceipt(receiptUrl = null, amount = "10.00", authCode = "1", venueLogoUrl = url).isSuccess).isTrue()
        assertThat(impresora().printKioskReceipt(orderNumber = "1", receiptUrl = null, amount = "10.00", venueLogoUrl = url).isSuccess).isTrue()
        val ms = (System.nanoTime() - inicio) / 1_000_000

        assertWithMessage("conexiones al sitio del logo").that(sitio.requestCount).isEqualTo(0)
        assertWithMessage("lo que esperó el papel (ms)").that(ms).isLessThan(3_000)
        assertThat(colorDelLogo()).isEqualTo(Color.BLACK)
    }

    // ── Lo guardado ──

    private fun png(color: Int, lado: Int = 300): Buffer = Buffer().also {
        Bitmap.createBitmap(lado, lado, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it.outputStream())
    }

    private fun url(ruta: String) = sitio.url(ruta).toString()

    /** Lo que hace `AuthRepository` al traer los datos del negocio, esperando a que acabe la descarga. */
    private fun llegan(negocio: String, url: String?) = runBlocking {
        logos.apuntar(negocio, url)
        logos.bajarSiFalta()
    }

    private fun imprime(logo: String? = "https://el-que-sea"): Int {
        papel.clear()
        assertThat(impresora().printReceipt(receiptUrl = null, amount = "10.00", authCode = "1", venueLogoUrl = logo).isSuccess).isTrue()
        return colorDelLogo()
    }

    @Test fun `sale el guardado, sin red y tambien tras reiniciar la app`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        llegan("negocio-a", url("/a.png"))
        sitio.shutdown()
        assertThat(imprime()).isEqualTo(Color.RED)

        logos = LogoDelTicket(context, storage) // la app se reinició
        assertThat(imprime()).isEqualTo(Color.RED)
        assertThat(sitio.requestCount).isEqualTo(1)
    }

    @Test fun `la misma direccion no se baja dos veces, ni con refrescos a la vez`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)).setBodyDelay(200, TimeUnit.MILLISECONDS))
        repeat(5) { logos.apuntar("negocio-a", url("/a.png")) }
        llegan("negocio-a", url("/a.png"))

        assertThat(sitio.requestCount).isEqualTo(1)
        assertThat(imprime()).isEqualTo(Color.RED)
    }

    @Test fun `nunca sale el logo de otro negocio, ni con la descarga que termina despues del cambio`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)).setBodyDelay(600, TimeUnit.MILLISECONDS))
        logos.apuntar("negocio-a", url("/a.png"))
        assertThat(sitio.takeRequest(5, TimeUnit.SECONDS)).isNotNull() // la de A ya va en camino
        storage.saveVenueId("negocio-b")
        assertThat(imprime()).isEqualTo(Color.BLACK) // B todavía no trae sus datos

        sitio.enqueue(MockResponse().setBody(png(Color.BLUE)))
        llegan("negocio-b", url("/b.png"))
        assertThat(imprime()).isEqualTo(Color.BLUE)
    }

    @Test fun `la terminal cambia de negocio y el logo guardado del anterior ya no sale`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        llegan("negocio-a", url("/a.png"))
        storage.saveVenueId("negocio-b")
        assertThat(imprime()).isEqualTo(Color.BLACK)
    }

    @Test fun `el logo nuevo que falla, llega a medias o no es imagen conserva el anterior del mismo negocio`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        llegan("negocio-a", url("/a.png"))

        sitio.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/500.png" -> MockResponse().setResponseCode(500)
                "/a-medias.png" -> MockResponse().setBody(png(Color.BLUE)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                "/texto.png" -> MockResponse().setBody("<html>no es una imagen</html>")
                else -> MockResponse().setBody(png(Color.GREEN))
            }
        }
        for (mala in listOf("/500.png", "/a-medias.png", "/texto.png")) {
            llegan("negocio-a", url(mala))
            assertWithMessage(mala).that(imprime()).isEqualTo(Color.RED)
        }
        llegan("negocio-a", url("/bueno.png"))
        assertThat(imprime()).isEqualTo(Color.GREEN)
    }

    @Test fun `el negocio quito su logo - sale el de Avoqado, y el quitado no regresa si el siguiente falla`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        llegan("negocio-a", url("/a.png"))
        llegan("negocio-a", null)
        assertThat(imprime()).isEqualTo(Color.BLACK)

        sitio.enqueue(MockResponse().setResponseCode(500))
        sitio.enqueue(MockResponse().setResponseCode(500))
        sitio.enqueue(MockResponse().setResponseCode(500))
        llegan("negocio-a", url("/otro.png"))
        assertThat(imprime()).isEqualTo(Color.BLACK)
    }

    @Test fun `si al imprimir falta el archivo, ese papel no espera y el siguiente ya lo trae`() {
        storage.putString("logo_del_ticket", "negocio-a ${url("/a.png")}") // se apuntó, y la app murió antes de bajarlo
        sitio.enqueue(MockResponse().setBody(png(Color.RED)).setBodyDelay(300, TimeUnit.MILLISECONDS))
        assertThat(imprime()).isEqualTo(Color.BLACK)

        val tope = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (storage.getString("logo_del_ticket_guardado") == null && System.nanoTime() < tope) Thread.sleep(20)
        assertThat(imprime()).isEqualTo(Color.RED)
        assertThat(sitio.requestCount).isEqualTo(1)
    }

    @Test fun `un archivo danado no sale en el papel y se vuelve a bajar`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        llegan("negocio-a", url("/a.png"))
        java.io.File(context.filesDir, "logo-del-ticket/negocio-a.png").writeText("")
        sitio.enqueue(MockResponse().setBody(png(Color.RED)))
        assertThat(imprime()).isEqualTo(Color.BLACK)
        llegan("negocio-a", url("/a.png"))
        assertThat(imprime()).isEqualTo(Color.RED)
    }

    @Test fun `un logo enorme se guarda chico, y el que pesa de mas no se baja ni se reintenta`() {
        sitio.enqueue(MockResponse().setBody(png(Color.RED, lado = 4000)))
        llegan("negocio-a", url("/grande.png"))
        assertThat(logos.guardado()!!.width).isAtMost(1000)

        sitio.enqueue(MockResponse().setBody(Buffer().write(ByteArray(6 * 1024 * 1024))))
        repeat(3) { llegan("negocio-a", url("/pesado.png")) }
        assertThat(sitio.requestCount).isEqualTo(2)
        assertThat(imprime()).isEqualTo(Color.RED)
    }
}
