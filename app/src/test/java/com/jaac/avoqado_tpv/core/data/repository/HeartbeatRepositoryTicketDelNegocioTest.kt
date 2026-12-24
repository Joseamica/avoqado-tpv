package com.jaac.avoqado_tpv.core.data.repository

import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.HeartbeatRequestDto
import com.jaac.avoqado_tpv.core.data.network.dto.HeartbeatResponseDto
import com.jaac.avoqado_tpv.core.data.network.dto.toDto
import com.jaac.avoqado_tpv.core.domain.models.Heartbeat
import com.jaac.avoqado_tpv.core.domain.models.TerminalStatus
import com.jaac.avoqado_tpv.core.util.MemoryInfo
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.SystemHealth
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.cobropropio.LectorDelProceso
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response

/**
 * hz:41d22374:D2 · A (founder, 9-dic): el DUEÑO cambia el texto del pie en el panel y la terminal lo imprime en unos 3 min.
 * Cada vuelta del latido (el bucle de 30 s, la sonda de 8 s y el de WorkManager), salga bien o mal, le avisa a la sesión, que
 * vuelve a bajar el ticket a lo más cada 2 min 30 s. Nunca hace esperar al latido ni lo tumba: la sonda marcaría «sin servidor»
 * con un ticket lento.
 */
class HeartbeatRepositoryTicketDelNegocioTest {
    private val api = mockk<ApiService>()
    private val auth = mockk<AuthRepository>(relaxed = true)
    private val lector = mockk<LectorDelProceso> { every { dueno } returns DuenoDelLector.SDK }
    private val repo = HeartbeatRepository(api, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), { auth }, lector, { mockk(relaxed = true) })
    private val latido = Heartbeat(
        terminalId = "N860W000001", timestamp = "2026-12-09T06:00:00Z", status = TerminalStatus.values().first(),
        version = "2.24.0", versionCode = 22400,
        systemInfo = SystemHealth("Android", "Android 11", "N86", "Nexgo", 80, true, 4f, MemoryInfo(512, 256, 256), 1_000L),
        networkInfo = NetworkInfo(NetworkType.WIFI, isMetered = false, isConnected = true, signalStrength = 4),
    )

    private val respuesta = Response.success(
        HeartbeatResponseDto(success = true, message = "OK", serverStatus = null, timestamp = "2026-12-09T06:00:00Z",
            pendingCommands = null, forceUpdate = null),
    )

    @Test
    fun `D2 C cada latido bueno le avisa a la sesion`() = runBlocking<Unit> {
        coEvery { api.sendHeartbeat(any()) } returns respuesta
        assertTrue(repo.sendHeartbeat(latido) is Result.Success)
        coVerify(timeout = 2_000) { auth.alLatido(any()) }
    }

    /** Hito 3, entrega 4: el SUPERADMIN enseña quién usa el lector de verdad, no lo que dice el interruptor. Los dos latidos pasan por aquí. */
    @Test
    fun `el latido dice quien usa el lector de tarjetas, solo en la PAX`() = runBlocking<Unit> {
        val mandados = mutableListOf<HeartbeatRequestDto>()
        coEvery { api.sendHeartbeat(capture(mandados)) } returns respuesta
        for (dueno in DuenoDelLector.entries) {
            every { lector.dueno } returns dueno
            repo.sendHeartbeat(latido)
            assertEquals(dueno.name.takeIf { BuildConfig.ENABLE_PAX_SDK }, mandados.last().systemInfo?.lectorDeTarjetas)
        }
        assertEquals("lo demás del latido sigue igual", latido.toDto().systemInfo, mandados.last().systemInfo?.copy(lectorDeTarjetas = null))
    }

    @Test
    fun `P1 D2 C el latido no espera a que baje el ticket`() = runBlocking<Unit> {
        val nunca = CompletableDeferred<Unit>()
        coEvery { auth.alLatido(any()) } coAnswers { nunca.await() } // un ticket que no termina de bajar
        coEvery { api.sendHeartbeat(any()) } returns respuesta
        val r = withTimeout(1_000) { repo.sendHeartbeat(latido) }
        assertTrue(r is Result.Success)
        nunca.complete(Unit)
    }

    @Test
    fun `P1 D2 C si bajar el ticket truena, el latido sigue bien`() = runBlocking<Unit> {
        coEvery { auth.alLatido(any()) } throws IllegalStateException("base de la terminal")
        coEvery { api.sendHeartbeat(any()) } returns respuesta
        assertTrue(repo.sendHeartbeat(latido) is Result.Success)
        coVerify(timeout = 2_000) { auth.alLatido(any()) }
    }

    @Test
    fun `P1 D2 Codex r14 1 con el latido rechazado tambien se pide el ticket`() = runBlocking<Unit> {
        // El SERVIDOR rechaza el latido pero el resto contesta: el ticket no se queda viejo todo el turno.
        coEvery { api.sendHeartbeat(any()) } returns Response.error(500, "".toResponseBody(null))
        assertTrue(repo.sendHeartbeat(latido) is Result.Error)
        coVerify(timeout = 2_000) { auth.alLatido(any()) }
    }

    @Test
    fun `P1 D2 Codex r15 2 el ticket se pide despues del latido, nunca a la vez`() = runBlocking<Unit> {
        val elPost = CompletableDeferred<Response<HeartbeatResponseDto>>()
        coEvery { api.sendHeartbeat(any()) } coAnswers { elPost.await() } // el SERVIDOR tarda en contestar el latido
        val latiendo = async(Dispatchers.IO) { repo.sendHeartbeat(latido) }
        Thread.sleep(300)
        coVerify(exactly = 0) { auth.alLatido(any()) } // mientras el POST sigue, el ticket no ocupa otro lugar de la red
        elPost.complete(respuesta)
        assertTrue(latiendo.await() is Result.Success)
        coVerify(timeout = 2_000) { auth.alLatido(any()) }
    }

    @Test
    fun `P1 D2 Codex r14 1 sin red el latido tambien le avisa a la sesion`() = runBlocking<Unit> {
        coEvery { api.sendHeartbeat(any()) } throws java.net.UnknownHostException("sin red")
        assertTrue(repo.sendHeartbeat(latido) is Result.Error)
        coVerify(timeout = 2_000) { auth.alLatido(any()) } // la sesión decide si toca (cada 2 min 30 s); sin red, se queda lo guardado
    }
}
