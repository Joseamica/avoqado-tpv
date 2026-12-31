package com.jaac.avoqado_tpv.features.authentication.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.authentication.domain.models.AuthResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** hz:5930cb52:D1, visto en la PAX el 30-dic: el segundo toque en «Ir» llega antes de que la pantalla lo apague, y ya sin el PIN. */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginDosToquesTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `dos toques en Ir preguntan una sola vez y no sale un error`() {
        val pregunta = CompletableDeferred<Result<AuthResponse>>()
        val error = Result.Error(ApiException.HttpError(400, "HTTP 400", "Escribe tu PIN"))
        val auth = mockk<AuthRepository> {
            coEvery { loginWithPin("1234", any(), conMemoria = true) } coAnswers { pregunta.await() }
            coEvery { loginWithPin("", any(), conMemoria = true) } returns error
        }
        val login = LoginViewModel(auth, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        login.loginWithPin("1234", "negocio-1")
        login.loginWithPin("", "negocio-1")
        assertThat(login.state.value).isEqualTo(LoginState.Loading)
        coVerify(exactly = 1) { auth.loginWithPin(any(), any(), any()) }
        // Al acabar se puede volver a intentar.
        pregunta.complete(error)
        login.loginWithPin("1234", "negocio-1")
        coVerify(exactly = 2) { auth.loginWithPin(any(), any(), any()) }
    }
}
