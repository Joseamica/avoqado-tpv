package com.jaac.avoqado_tpv.core.session

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** D19 (hz:e3330e43:D19, Codex r2 #2): el aviso de «sesión vencida» de A no saca a B si B ya entró cuando se atiende. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {

    private fun recibidos(refreshGuardado: () -> String?): List<SessionEvent> = mutableListOf<SessionEvent>().also { lista ->
        runTest {
            val storage = mockk<SecureStorage>()
            every { storage.getRefreshToken() } answers { refreshGuardado() }
            val sessionManager = SessionManager(storage)
            val job = launch(UnconfinedTestDispatcher(testScheduler)) { sessionManager.sessionEvents.toList(lista) }
            sessionManager.notifySessionExpired()
            sessionManager.notifyTokenRefreshed()
            job.cancel()
        }
    }

    @Test
    fun `D19 sin sesion guardada el aviso de sesion vencida llega`() {
        assertEquals(listOf(SessionEvent.Expired, SessionEvent.TokenRefreshed), recibidos { null })
    }

    @Test
    fun `D19 si al atender el aviso ya entro otra cajera, no se la saca`() {
        assertEquals(listOf<SessionEvent>(SessionEvent.TokenRefreshed), recibidos { "refresh-B" })
    }

    @Test
    fun `D19 si no se puede leer la sesion, el aviso llega como antes`() {
        assertEquals(listOf(SessionEvent.Expired, SessionEvent.TokenRefreshed), recibidos { throw SecurityException("no se pudo descifrar") })
    }
}
