package com.jaac.avoqado_tpv.core.data.repository

import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.HeartbeatResponseDto
import com.jaac.avoqado_tpv.core.domain.models.Heartbeat
import com.jaac.avoqado_tpv.core.domain.models.TerminalStatus
import com.jaac.avoqado_tpv.core.util.MemoryInfo
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.SystemHealth
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * hz:41d22374:D2 · B (founder, 9-dic): el DUEÑO cambia el texto del pie en el panel y la terminal lo imprime en unos 30 s. Toda
 * respuesta del latido (el bucle de 30 s, la sonda de 8 s y el de WorkManager) pasa su huella a la sesión, que baja el ticket si
 * cambió. Nunca hace esperar al latido ni lo tumba: la sonda marcaría «sin servidor» con un ticket lento.
 */
class HeartbeatRepositoryHuellaDelTicketTest {
    private val api = mockk<ApiService>()
    private val auth = mockk<AuthRepository>(relaxed = true)
    private val repo = HeartbeatRepository(api, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), { auth })
    private val latido = Heartbeat(
        terminalId = "N860W000001", timestamp = "2026-12-09T06:00:00Z", status = TerminalStatus.values().first(),
        version = "2.24.0", versionCode = 22400,
        systemInfo = SystemHealth("Android", "Android 11", "N86", "Nexgo", 80, true, 4f, MemoryInfo(512, 256, 256), 1_000L),
        networkInfo = NetworkInfo(NetworkType.WIFI, isMetered = false, isConnected = true, signalStrength = 4),
    )

    private fun respuesta(huella: String?) = Response.success(
        HeartbeatResponseDto(success = true, message = "OK", serverStatus = null, timestamp = "2026-12-09T06:00:00Z",
            pendingCommands = null, forceUpdate = null, receiptVersion = huella),
    )


    @Test
    fun `D2 B la huella del latido llega a la sesion`() = runBlocking<Unit> {
        coEvery { api.sendHeartbeat(any()) } returns respuesta("h1")
        assertTrue(repo.sendHeartbeat(latido) is Result.Success)
        coVerify(timeout = 2_000) { auth.alLatido("h1", any()) }
    }

    @Test
    fun `P1 D2 B el latido no espera a que baje el ticket`() = runBlocking<Unit> {
        val nunca = CompletableDeferred<Unit>()
        coEvery { auth.alLatido(any(), any()) } coAnswers { nunca.await() } // un ticket que no termina de bajar
        coEvery { api.sendHeartbeat(any()) } returns respuesta("h1")
        val r = withTimeout(1_000) { repo.sendHeartbeat(latido) }
        assertTrue(r is Result.Success)
        nunca.complete(Unit)
    }

    @Test
    fun `P1 D2 B si bajar el ticket truena, el latido sigue bien`() = runBlocking<Unit> {
        coEvery { auth.alLatido(any(), any()) } throws IllegalStateException("base de la terminal")
        coEvery { api.sendHeartbeat(any()) } returns respuesta("h1")
        assertTrue(repo.sendHeartbeat(latido) is Result.Success)
        coVerify(timeout = 2_000) { auth.alLatido("h1", any()) }
    }

    @Test
    fun `D2 B sin huella (SERVIDOR viejo) no se pide nada`() = runBlocking<Unit> {
        coEvery { api.sendHeartbeat(any()) } returns respuesta(null)
        assertTrue(repo.sendHeartbeat(latido) is Result.Success)
        Thread.sleep(200)
        coVerify(exactly = 0) { auth.alLatido(any(), any()) }
    }
}
