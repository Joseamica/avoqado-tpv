package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.jaac.avoqado_tpv.core.util.UpdateCheckManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * hz:41d22374:D2 (Codex r4 #3): el latido baja el diseño del ticket en cualquier pantalla. Si esa consulta recibe un 426 (una
 * versión obligatoria que se acaba de activar), no abre «Actualización requerida» encima del cobro: sólo falla. Una
 * petición de primer plano la sigue abriendo como siempre.
 */
class VersionGateDeSegundoPlanoTest {

    private val cuerpo426 = """
        {"success":false,"error":"UPGRADE_REQUIRED","message":"x","minVersionCode":300,"currentVersionCode":200,
         "update":{"versionName":"3.0.0","versionCode":300,"downloadUrl":"https://ejemplo/apk","releaseNotes":null}}
    """.trimIndent()

    private fun pedir(segundoPlano: Boolean): Pair<Response, UpdateCheckManager> {
        val manager = mockk<UpdateCheckManager>(relaxed = true)
        val request = Request.Builder().url("https://api.ejemplo/api/v1/tpv/venues/v1")
            .apply { if (segundoPlano) header(TokenAuthenticator.SEGUNDO_PLANO, "1") }.build()
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(any()) } returns Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(426).message("Upgrade Required").body(cuerpo426.toResponseBody("application/json".toMediaType())).build()
        return VersionGateInterceptor(dagger.Lazy { manager }).intercept(chain) to manager
    }

    @Test
    fun `P1 un 426 de la consulta de segundo plano no abre la ventana encima del cobro`() {
        val (respuesta, manager) = pedir(segundoPlano = true)
        assertEquals(426, respuesta.code)
        verify(exactly = 0) { manager.setForceUpdate(any()) }
    }

    @Test
    fun `un 426 de una peticion de primer plano sigue abriendo Actualizacion requerida`() {
        val (_, manager) = pedir(segundoPlano = false)
        verify(exactly = 1) { manager.setForceUpdate(any()) }
    }
}
