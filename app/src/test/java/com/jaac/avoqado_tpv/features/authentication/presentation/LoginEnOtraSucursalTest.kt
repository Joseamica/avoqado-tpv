package com.jaac.avoqado_tpv.features.authentication.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** hz:4c6cc82a:D18: parada en el PIN cuando Avoqado la pasó a otra sucursal. El texto es el del SERVIDOR (`terminalQuePuedeEntrar`). */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginEnOtraSucursalTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun alTeclearElPin(contesta: String): LoginState {
        val auth = mockk<AuthRepository> {
            coEvery { loginWithPin(any(), any(), conMemoria = true) } returns Result.Error(ApiException.HttpError(404, "Login failed: HTTP 404", contesta))
        }
        return LoginViewModel(auth, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)).run { loginWithPin("1234", "negocio-1"); state.value }
    }

    @Test fun `la terminal que ya es de otra sucursal va a Activar Terminal, que la pasa a ella`() {
        assertThat(alTeclearElPin("Terminal no encontrado para esta sucursal")).isEqualTo(LoginState.TerminalNotActivated)
    }

    /** Codex r7 #1 de D18: abrió sin internet y sin su serie guardada; sólo «Activar Terminal» la recupera. El aviso es el de verdad, no uno copiado. */
    @Test fun `la que se quedo sin su serie va a Activar Terminal, que la recupera`() {
        val sinSerie = mockk<SecureStorage>(relaxed = true) { every { getSerialNumber() } returns null }
        val auth = AuthRepository(mockk(relaxed = true), sinSerie, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val login = LoginViewModel(auth, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        login.loginWithPin("1234", "negocio-1")
        assertThat(login.state.value).isEqualTo(LoginState.TerminalNotActivated)
    }

    @Test fun `la que borraron de Avoqado sigue diciendo su error`() {
        assertThat(alTeclearElPin("Terminal no encontrado")).isEqualTo(LoginState.Error("Terminal no encontrado"))
    }
}
