package com.jaac.avoqado_tpv.features.calificacion

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class CalificacionApiTest {
    /** hz:736a17d8:D1: el SERVIDOR decide si esta venta se califica en la terminal; para eso tiene que saber quién pregunta. */
    @Test
    fun `la terminal dice que es la terminal`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":{"canSubmit":false,"reason":"Not asked on this screen"}}"""))
            server.start()
            val api = Retrofit.Builder().baseUrl(server.url("/api/v1/")).addConverterFactory(GsonConverterFactory.create()).build()
                .create(CalificacionApi::class.java)
            assertEquals(false, api.estado("t1").body()?.data?.canSubmit)
            assertEquals("/api/v1/public/receipt/t1/review/status?pantalla=terminal", server.takeRequest().path)
        }
    }
}
