package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D19 (hz:e3330e43:D19): cada petición con sesión sale marcada con ESA sesión, para que el 401 no se renueve con la de otra cajera. */
class AuthInterceptorSesionTest {

    private fun salida(token: String?, refreshToken: String?): Request {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getToken() } returns token
        every { storage.getRefreshToken() } returns refreshToken
        val enviada = slot<Request>()
        val request = Request.Builder().url("https://api.ejemplo/api/v1/otra/ruta").build()
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(capture(enviada)) } answers {
            Response.Builder().request(enviada.captured).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
        }
        AuthInterceptor(storage).intercept(chain)
        return enviada.captured
    }

    @Test
    fun `D19 la peticion con sesion lleva la marca de su sesion`() {
        val enviada = salida(token = "token-A", refreshToken = "refresh-A")
        assertEquals("Bearer token-A", enviada.header("Authorization"))
        assertEquals("refresh-A", enviada.tag(SesionDeLaPeticion::class.java)?.refreshToken)
    }

    @Test
    fun `D19 sin sesion no lleva marca`() {
        assertNull(salida(token = null, refreshToken = null).tag(SesionDeLaPeticion::class.java))
    }
}
