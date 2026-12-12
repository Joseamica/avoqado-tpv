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
        return enviar(storage)
    }

    private fun enviar(storage: SecureStorage): Request {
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

    // Codex r1 #1: si cambian de cajera entre las dos lecturas, la marca nunca es de una sesión más nueva que el token
    // (si no, un 401 de A con la marca de B se reenviaría con el token de B).
    @Test
    fun `D19 si cambian de cajera entre las dos lecturas la marca no es mas nueva que el token`() {
        var lecturas = 0
        fun sesion() = if (lecturas++ == 0) "A" else "B"
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getToken() } answers { "token-${sesion()}" }
        every { storage.getRefreshToken() } answers { "refresh-${sesion()}" }

        assertEquals("refresh-A", enviar(storage).tag(SesionDeLaPeticion::class.java)?.refreshToken)
    }

    // Codex r1 #7: un refresh token que no se puede leer no frena las peticiones (antes no se leía aquí).
    @Test
    fun `D19 si no se puede leer el refresh token la peticion sale igual`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.getToken() } returns "token-A"
        every { storage.getRefreshToken() } throws SecurityException("no se pudo descifrar")

        assertEquals("Bearer token-A", enviar(storage).header("Authorization"))
    }
}
