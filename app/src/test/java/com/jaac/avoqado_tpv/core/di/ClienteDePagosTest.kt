package com.jaac.avoqado_tpv.core.di

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.interceptors.AuthInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.SlowNetworkInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.TenantInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.VersionGateInterceptor
import io.mockk.mockk
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * hz:41d22374:D2 · Codex r15 #2 y r16 #1: el registro de un cobro nunca espera en la fila de las consultas de segundo plano
 * (latido, sonda, ticket del negocio, pedidos…). OkHttp deja 5 a la vez por servidor en cada fila: el cliente de pagos tiene
 * la suya, como el del arranque.
 */
class ClienteDePagosTest {
    private lateinit var servidor: MockWebServer
    private val general = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()

    @Before fun setUp() { servidor = MockWebServer(); servidor.start() }

    @After fun tearDown() { general.dispatcher.cancelAll(); servidor.shutdown() }

    @Test
    fun `P1 D2 el registro del cobro no hace fila detras de 5 consultas de segundo plano colgadas`() {
        repeat(5) { servidor.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        servidor.enqueue(MockResponse().setBody("{}"))
        repeat(5) {
            general.newCall(Request.Builder().url(servidor.url("/api/v1/tpv/venues/v1")).build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { response.close() }
            })
        }
        while (general.dispatcher.runningCallsCount() < 5) Thread.sleep(10)
        while (servidor.requestCount < 5) Thread.sleep(10)

        val pagos = NetworkModule.providePaymentOkHttpClient(general)
        val listo = java.util.concurrent.CountDownLatch(1)
        var codigo = 0
        pagos.newCall(Request.Builder().url(servidor.url("/api/v1/tpv/venues/v1/fast")).build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { listo.countDown() }
            override fun onResponse(call: Call, response: Response) { codigo = response.code; response.close(); listo.countDown() }
        })

        // Con la fila compartida esperaría a que una de las 5 se soltara (25 s); con la suya sale al momento.
        assertThat(listo.await(3, TimeUnit.SECONDS)).isTrue()
        assertThat(codigo).isEqualTo(200)
    }

    @Test
    fun `P1 D2 Codex r17 el ticket de fondo colgado no le quita lugar a nada de la fila general`() {
        repeat(5) { servidor.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        servidor.enqueue(MockResponse().setBody("{}"))
        val deFondo = CarrilDeFondo.cliente(general)
        repeat(5) {
            deFondo.newCall(Request.Builder().url(servidor.url("/api/v1/tpv/venues/v1")).build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { response.close() }
            })
        }
        while (servidor.requestCount < 5) Thread.sleep(10)

        // Un cobro de saldo, la renovación de sesión o la subida del efectivo guardado (fila general) salen al momento.
        val listo = java.util.concurrent.CountDownLatch(1)
        var codigo = 0
        general.newCall(Request.Builder().url(servidor.url("/api/v1/tpv/auth/refresh")).build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { listo.countDown() }
            override fun onResponse(call: Call, response: Response) { codigo = response.code; response.close(); listo.countDown() }
        })
        assertThat(listo.await(3, TimeUnit.SECONDS)).isTrue()
        assertThat(codigo).isEqualTo(200)
        deFondo.dispatcher.cancelAll()
    }

    @Test
    fun `P1 D1 con las cinco de la entrada en camino la fila general conserva sus cinco lugares de siempre`() {
        val almacen = mockk<SecureStorage>(relaxed = true)
        val deVerdad = NetworkModule.provideOkHttpClient(
            AuthInterceptor(almacen), TenantInterceptor(almacen), mockk(),
            VersionGateInterceptor(dagger.Lazy { mockk(relaxed = true) }), null, SlowNetworkInterceptor(),
        )
        // Las cinco de la entrada con PIN y, al mismo tiempo, el arranque, el latido, la sonda, una venta guardada y la renovación.
        repeat(10) { servidor.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        repeat(10) {
            deVerdad.newCall(Request.Builder().url(servidor.url("/api/v1/tpv/$it")).build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {}
                override fun onResponse(call: Call, response: Response) { response.close() }
            })
        }

        val tope = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (servidor.requestCount < 10 && System.nanoTime() < tope) Thread.sleep(10)
        val salieron = servidor.requestCount
        deVerdad.dispatcher.cancelAll()
        assertThat(salieron).isEqualTo(10)
    }
}
