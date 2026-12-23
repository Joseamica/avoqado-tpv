package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.di.CarrilDeFondo
import com.jaac.avoqado_tpv.core.di.ConsultasDelArranque
import com.jaac.avoqado_tpv.core.di.NetworkModule
import io.mockk.mockk
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Test

/**
 * `x-device-time` (hz:nube0000:na45839e): el SERVIDOR le resta la hora de lo que se guardó sin internet (`createdAtLocal`, del mismo
 * reloj) y sabe cuánto esperó. Si la cabecera trajera la hora en que se armó la petición, y no la del envío, contaría de menos.
 */
class InterceptorDeHoraDelAparatoTest {

    @Volatile private var ahora = 1_000L

    /** Entre un envío y el siguiente pasa un segundo en el reloj de la terminal. */
    private val servidor = MockWebServer().apply {
        dispatcher = object : QueueDispatcher() {
            override fun dispatch(request: RecordedRequest) = super.dispatch(request).also { ahora += 1_000 }
        }
    }
    private val cliente = OkHttpClient.Builder()
        .addNetworkInterceptor(InterceptorDeHoraDelAparato { ahora })
        .authenticator { _, respuesta -> respuesta.request.newBuilder().header("Authorization", "Bearer nuevo").build() }
        .build()

    @After fun apagar() = servidor.shutdown()

    private fun peticion() = Request.Builder().url(servidor.url("/"))

    @Test fun `P1 dice la hora del envio, no la de cuando se armo, y reemplaza la que ya viniera`() {
        servidor.enqueue(MockResponse())
        val enLaFila = cliente.newCall(peticion().header("x-device-time", "7").build())
        ahora = 9_000

        enLaFila.execute().close()

        assertThat(servidor.takeRequest().headers.values("x-device-time")).containsExactly("9000")
    }

    @Test fun `P1 cada reenvio lleva su propia hora - conexion caida, sesion renovada y redireccion`() {
        servidor.enqueue(MockResponse()) // deja una conexión abierta…
        servidor.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) // …que se cae al usarla otra vez
        servidor.enqueue(MockResponse().setResponseCode(401))
        servidor.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/otra"))
        servidor.enqueue(MockResponse())

        repeat(2) { cliente.newCall(peticion().build()).execute().close() }

        assertThat(List(5) { servidor.takeRequest().getHeader("x-device-time") })
            .containsExactly("1000", "2000", "3000", "4000", "5000").inOrder()
    }

    /** Los de verdad, con su reloj: si se quita de `NetworkModule`, tampoco la mandan los de cobro, arranque y fondo. */
    @Test fun `P1 el cliente general y los que nacen de el mandan la hora de la terminal`() {
        val general = NetworkModule.provideOkHttpClient(
            AuthInterceptor(mockk(relaxed = true)), TenantInterceptor(mockk(relaxed = true)), mockk(relaxed = true),
            VersionGateInterceptor(dagger.Lazy { mockk(relaxed = true) }), null, SlowNetworkInterceptor(),
        )
        val clientes = mapOf(
            "general" to general,
            "cobro" to NetworkModule.providePaymentOkHttpClient(general),
            "cobro con saldo" to NetworkModule.clienteDeCobroConSaldo(general),
            "arranque" to ConsultasDelArranque.cliente(general),
            "fondo" to CarrilDeFondo.cliente(general),
        )

        for ((nombre, cliente) in clientes) {
            servidor.enqueue(MockResponse())
            val antes = System.currentTimeMillis()
            cliente.newCall(peticion().build()).execute().close()
            val despues = System.currentTimeMillis()

            val hora = servidor.takeRequest().getHeader("x-device-time")?.toLongOrNull()
            assertWithMessage("$nombre mandó $hora").that(hora != null && hora in antes..despues).isTrue()
        }
    }
}
