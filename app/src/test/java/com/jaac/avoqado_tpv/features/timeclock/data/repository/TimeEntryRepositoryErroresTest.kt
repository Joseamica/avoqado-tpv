package com.jaac.avoqado_tpv.features.timeclock.data.repository

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.net.UnknownHostException

/** hz:4c6cc82a:D17 — lo que lee la persona cuando su entrada o salida no queda. */
class TimeEntryRepositoryErroresTest {

    private val api: ApiService = mockk()
    private val repo = TimeEntryRepositoryImpl(api)

    @Test
    fun `sin red es NetworkError en entrada, salida y lectura, no el texto en inglés de Android`() = runBlocking {
        val e = UnknownHostException("Unable to resolve host \"api.avoqado.io\"")
        coEvery { api.timeEntryClockIn(any(), any()) } throws e
        coEvery { api.timeEntryClockOut(any(), any()) } throws e
        coEvery { api.getMyTimeEntries(any(), any(), any(), any(), any()) } throws e

        for (r in listOf(repo.clockIn("v", "s", "1"), repo.clockOut("v", "s", "1"), repo.getTimeEntries("v", "s"))) {
            assertThat(r.exceptionOrNull()).isInstanceOf(ApiException.NetworkError::class.java)
        }
    }

    @Test
    fun `un rechazo dice lo que contestó el SERVIDOR, también en 403 y 429`() = runBlocking {
        for (codigo in listOf(400, 403, 429)) {
            assertThat(alSalir(codigo, """{"success":false,"message":"El control de asistencia está apagado."}"""))
                .isEqualTo("El control de asistencia está apagado.")
        }
    }

    @Test
    fun `una página de error que no es del SERVIDOR nunca se enseña cruda`() = runBlocking {
        for (codigo in listOf(400, 403, 409, 429, 502)) {
            assertThat(alSalir(codigo, "<html><body>Bad gateway</body></html>")).doesNotContain("<")
        }
    }

    @Test
    fun `el código se conserva para saber si el SERVIDOR contestó`() = runBlocking {
        coEvery { api.timeEntryClockOut(any(), any()) } returns Response.error(502, "".toResponseBody())
        val falla = repo.clockOut("v", "s", "1").exceptionOrNull() as ApiException
        assertThat(falla.servidorNoContesto).isTrue()
    }

    private suspend fun alSalir(codigo: Int, cuerpo: String): String {
        coEvery { api.timeEntryClockOut(any(), any()) } returns Response.error(codigo, cuerpo.toResponseBody())
        return (repo.clockOut("v", "s", "1").exceptionOrNull() as ApiException).userMessage
    }
}
