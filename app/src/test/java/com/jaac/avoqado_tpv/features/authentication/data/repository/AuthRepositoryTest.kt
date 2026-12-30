package com.jaac.avoqado_tpv.features.authentication.data.repository

import com.jaac.avoqado_tpv.core.data.local.DatosFiscalesDelTicket
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.ReceiptInfoDto
import com.jaac.avoqado_tpv.core.data.network.dto.VenueDetailsDto
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.domain.repository.TerminalInfo
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.authentication.data.dto.AuthResponseDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.RefreshTokenResponseDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.StaffMemberDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.VenueInfoDto
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
import com.jaac.avoqado_tpv.features.payment.data.MerchantRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/**
 * Unit tests for AuthRepository
 *
 * Tests PIN login, token refresh, and session management.
 *
 * **Test Scenarios:**
 * 1. ✅ Login with valid PIN → Success, saves session
 * 2. ❌ Login with invalid PIN → Error 401
 * 3. ❌ Login with rate limit → Error 429
 * 4. ❌ Login without device activation → Validation error
 * 5. 🔐 Master TOTP login (8-digit code) → Uses master endpoint
 * 6. 🔄 Token refresh success → Saves new token
 * 7. ❌ Token refresh failure → Clears session ONLY on 401/403 (503/red: la conserva)
 * 8. 🚪 Logout → Clears all session data
 * 9. ✅ isAuthenticated → Returns true when token exists
 */
class AuthRepositoryTest {

    // Mocks
    private lateinit var apiService: ApiService
    private lateinit var secureStorage: SecureStorage
    private lateinit var tpvSettingsRepository: TpvSettingsRepository
    private lateinit var permissionsRepository: PermissionsRepository
    private lateinit var modulesRepository: ModulesRepository
    private lateinit var terminalConfigRepository: TerminalConfigRepository
    private lateinit var merchantRepository: MerchantRepository // el de verdad: es quien guarda las cuentas
    private val logoDelTicket = mockk<com.jaac.avoqado_tpv.core.printer.LogoDelTicket>(relaxed = true)
    private lateinit var authRepository: AuthRepository

    // Test data
    private val testVenueId = "venue-123"
    private val testPin = "1234"
    private val testSerialNumber = "PAX-A910-001"
    private val testAccessToken = "access_token_abc"
    private val testRefreshToken = "refresh_token_xyz"
    private val testStaffId = "staff-456"
    private val testStaffName = "Juan Pérez"

    @Before
    fun setup() {
        // Create mocks
        apiService = mockk(relaxed = true)
        secureStorage = mockk(relaxed = true)
        tpvSettingsRepository = mockk(relaxed = true)
        permissionsRepository = mockk(relaxed = true)
        modulesRepository = mockk(relaxed = true)
        terminalConfigRepository = mockk(relaxed = true)
        merchantRepository = MerchantRepositoryImpl(
            terminalConfigRepository,
            // Otra serie a propósito: al entrar se usa la guardada, la que el SERVIDOR aceptó, no una lectura nueva del aparato.
            mockk<DeviceInfoManager> { every { getSerialNumber() } returns "AVQD-OTRA-LECTURA" },
        )

        // Default: Device is activated (has serial number)
        every { secureStorage.getSerialNumber() } returns testSerialNumber

        // Create repository
        authRepository = AuthRepository(
            apiService = apiService,
            secureStorage = secureStorage,
            tpvSettingsRepository = tpvSettingsRepository,
            permissionsRepository = permissionsRepository,
            modulesRepository = modulesRepository,
            terminalConfigRepository = terminalConfigRepository,
            merchantRepository = merchantRepository,
            logoDelTicket = logoDelTicket,
        )
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    // ═════════════════════════════════════════════════════════════════════════
    // LOGIN TESTS
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Test 1: Login with valid PIN succeeds
     *
     * **Given:** Valid PIN and activated device
     * **When:** loginWithPin is called
     * **Then:** Returns success and saves session to SecureStorage
     */
    @Test
    fun `loginWithPin returns success when credentials are valid`() = runTest {
        // Given: Valid auth response from backend
        val authResponse = createAuthResponseDto()
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.success(authResponse)
        coEvery { apiService.getVenueDetails(any()) } returns Response.success(mockk(relaxed = true))

        // When: Login is called
        val result = authRepository.loginWithPin(testPin, testVenueId)

        // Then: Result is success
        assertTrue("Expected success result", result is Result.Success)
        val successResult = result as Result.Success
        assertEquals(testStaffId, successResult.data.staffId)
        assertEquals(testStaffName, successResult.data.staff.displayName)

        // Then: Session was saved to SecureStorage
        // D19 (Codex r2 #1): token y refresh en UNA escritura, para que nadie lea el refresh nuevo con el token viejo
        verify { secureStorage.saveSessionTokens(testAccessToken, testRefreshToken) }
        verify { secureStorage.saveVenueId(testVenueId) }
        verify { secureStorage.saveStaffId(testStaffId) }
        verify { secureStorage.saveStaffName(testStaffName) }

        // Then: TPV settings were refreshed
        coVerify { tpvSettingsRepository.refreshSettings(testVenueId) }
    }

    /**
     * Test 2: Login with invalid PIN fails with 401
     *
     * **Given:** Invalid PIN
     * **When:** loginWithPin is called
     * **Then:** Returns error with "PIN incorrecto" message
     */
    @Test
    fun `loginWithPin returns error when PIN is invalid`() = runTest {
        // Given: 401 response from backend
        val errorBody = """{"message": "PIN incorrecto"}""".toResponseBody("application/json".toMediaTypeOrNull())
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.error(401, errorBody)

        // When: Login is called
        val result = authRepository.loginWithPin("9999", testVenueId)

        // Then: Result is error
        assertTrue("Expected error result", result is Result.Error)

        // Then: Session was NOT saved
        verify(exactly = 0) { secureStorage.saveSessionTokens(any(), any()) }
    }

    /**
     * Test 3: Login fails with rate limit (429)
     *
     * **Given:** Too many login attempts
     * **When:** loginWithPin is called
     * **Then:** Returns error with rate limit message
     */
    @Test
    fun `loginWithPin returns error when rate limited`() = runTest {
        // Given: 429 response from backend
        val errorBody = """{"message": "Too many requests"}""".toResponseBody("application/json".toMediaTypeOrNull())
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.error(429, errorBody)

        // When: Login is called
        val result = authRepository.loginWithPin(testPin, testVenueId)

        // Then: Result is error with rate limit message
        assertTrue("Expected error result", result is Result.Error)
        val errorResult = result as Result.Error
        // Backend message "Too many requests" is in customUserMessage, HTTP code in message
        val apiEx = errorResult.exception as? com.jaac.avoqado_tpv.core.domain.models.ApiException
        assertTrue(
            "Expected rate limit: got message='${errorResult.exception.message}' userMessage='${apiEx?.userMessage}'",
            errorResult.exception.message?.contains("429") == true ||
            apiEx?.userMessage?.contains("Too many") == true ||
            apiEx?.userMessage?.contains("Demasiados") == true
        )
    }

    /**
     * Test 4: Login fails when device not activated
     *
     * **Given:** Device has no serial number (not activated)
     * **When:** loginWithPin is called
     * **Then:** Returns validation error
     */
    @Test
    fun `loginWithPin returns error when device not activated`() = runTest {
        // Given: No serial number (device not activated)
        every { secureStorage.getSerialNumber() } returns null

        // When: Login is called
        val result = authRepository.loginWithPin(testPin, testVenueId)

        // Then: Result is error
        assertTrue("Expected error result", result is Result.Error)
        val errorResult = result as Result.Error
        assertTrue(
            "Expected activation error message",
            errorResult.exception.message?.contains("activarse") == true
        )

        // Then: API was NOT called
        coVerify(exactly = 0) { apiService.loginWithPin(any(), any()) }
    }

    /**
     * Test 5: Master TOTP login with 8-digit code
     *
     * **Given:** 8-digit TOTP code (master login)
     * **When:** loginWithPin is called
     * **Then:** Uses master login endpoint instead of regular PIN endpoint
     */
    @Test
    fun `loginWithPin uses master endpoint for 8-digit code`() = runTest {
        // Given: 8-digit TOTP code
        val masterCode = "12345678"
        val authResponse = createAuthResponseDto(isMasterLogin = true)
        coEvery { apiService.masterLogin(testVenueId, any()) } returns Response.success(authResponse)
        coEvery { apiService.getVenueDetails(any()) } returns Response.success(mockk(relaxed = true))

        // When: Login is called with 8-digit code
        val result = authRepository.loginWithPin(masterCode, testVenueId)

        // Then: Master endpoint was called
        coVerify(exactly = 1) { apiService.masterLogin(testVenueId, any()) }
        coVerify(exactly = 0) { apiService.loginWithPin(any(), any()) }

        // Then: Result is success
        assertTrue("Expected success result", result is Result.Success)
    }

    /**
     * Test 6: Network error during login
     *
     * **Given:** Network failure
     * **When:** loginWithPin is called
     * **Then:** Returns network error
     */
    @Test
    fun `loginWithPin returns network error on connection failure`() = runTest {
        // Given: Network error
        coEvery { apiService.loginWithPin(testVenueId, any()) } throws java.net.UnknownHostException("No internet")

        // When: Login is called
        val result = authRepository.loginWithPin(testPin, testVenueId)

        // Then: Result is network error
        assertTrue("Expected error result", result is Result.Error)

        // Then: Session was NOT saved
        verify(exactly = 0) { secureStorage.saveSessionTokens(any(), any()) }
    }

    /** hz:44e1b3e6:D1 (Codex r2 #5): guardar la sucursal quita la marca de retirada; la sesión sí se guarda, que con ella sube lo pendiente. */
    @Test
    fun `si la retiraron mientras se contestaba el PIN, sigue retirada`() = runTest {
        every { secureStorage.estaRetirada() } returns true
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.success(createAuthResponseDto())
        coEvery { apiService.getVenueDetails(any()) } returns Response.success(mockk(relaxed = true))

        authRepository.loginWithPin(testPin, testVenueId)

        verify { secureStorage.saveSessionTokens(testAccessToken, testRefreshToken) }
        verify(exactly = 0) { secureStorage.saveVenueId(any()) }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // hz:d4e88578:D1: al aceptar el PIN, lo que necesita Inicio se pide a la vez y no en fila
    // ═════════════════════════════════════════════════════════════════════════

    private val lasCinco = setOf("ajustes", "negocio", "permisos", "funciones", "configuración")
    private val pedidas = mutableListOf<String>() // en orden, con «sesión» cuando se guarda
    private val terminadas = mutableSetOf<String>()
    private val canceladas = mutableSetOf<String>()

    /** Red lenta: cada respuesta tarda 3 s, también la del PIN. [rota] falla antes que las demás: con una excepción o con un HTTP 500. */
    private fun conRedLenta(rota: String? = null, con500: Boolean = false) {
        suspend fun <T> contestar(cual: String, bien: T, mal: T): T {
            pedidas += cual
            try {
                delay(if (cual == rota) 1_000 else 3_000)
            } catch (e: CancellationException) {
                canceladas += cual
                throw e
            }
            if (cual == rota) return if (con500) mal else throw IllegalStateException("falló $cual")
            terminadas += cual
            return bien
        }
        val http500 = java.io.IOException("HTTP 500")
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.saveSessionTokens(any(), any()) } answers { pedidas += "sesión" }
        coEvery { apiService.loginWithPin(testVenueId, any()) } coAnswers { delay(3_000); Response.success(createAuthResponseDto()) }
        coEvery { apiService.masterLogin(testVenueId, any()) } coAnswers { delay(3_000); Response.success(createAuthResponseDto(isMasterLogin = true)) }
        coEvery { tpvSettingsRepository.refreshSettings(testVenueId) } coAnswers {
            contestar("ajustes", kotlin.Result.success(mockk()), kotlin.Result.failure(http500))
        }
        coEvery { apiService.getVenueDetails(testVenueId, null) } coAnswers {
            contestar("negocio", Response.success(negocio()), Response.error(500, "".toResponseBody(null)))
        }
        coEvery { permissionsRepository.getPermissions(forceRefresh = true) } coAnswers {
            contestar("permisos", kotlin.Result.success(emptySet()), kotlin.Result.failure(http500))
        }
        coEvery { modulesRepository.fetchAndCache() } coAnswers {
            contestar("funciones", kotlin.Result.success(emptyList()), kotlin.Result.failure(http500))
        }
        coEvery { terminalConfigRepository.fetchConfig(testSerialNumber) } coAnswers {
            contestar("configuración", kotlin.Result.success(mockk<TerminalInfo>() to emptyList()), kotlin.Result.failure(http500))
        }
    }

    private suspend fun TestScope.entraConLasCincoALaVez(codigo: String) {
        conRedLenta()
        val entrada = async { authRepository.loginWithPin(codigo, testVenueId) }

        advanceTimeBy(3_000) // el servidor todavía revisa el PIN
        assertEquals("nada sale antes de que acepten el PIN", emptyList<String>(), pedidas)
        runCurrent() // lo aceptó
        assertEquals("primero se guarda la sesión nueva", "sesión", pedidas.first())
        assertEquals("las cinco salen antes de que conteste la primera, y ninguna dos veces", lasCinco.sorted(), pedidas.drop(1).sorted())
        assertEquals(emptySet<String>(), terminadas)

        assertTrue(entrada.await() is Result.Success)
        assertEquals("se entra cuando ya contestaron todas", lasCinco, terminadas)
        assertEquals("dos esperas (el PIN y las cinco juntas), no seis", 6_000L, currentTime)
    }

    @Test
    fun `P1 D1 al aceptar el PIN las cinco salen a la vez y la entrada tarda dos esperas, no seis`() = runTest {
        entraConLasCincoALaVez(testPin)
    }

    @Test
    fun `P1 D1 con el codigo maestro de 8 digitos tambien salen a la vez`() = runTest {
        entraConLasCincoALaVez("12345678")
    }

    @Test
    fun `P1 D1 no se entra mientras falte la lista de permisos aunque las otras cuatro ya contestaran`() = runTest {
        conRedLenta()
        val lista = CompletableDeferred<Unit>()
        coEvery { permissionsRepository.getPermissions(forceRefresh = true) } coAnswers { lista.await(); kotlin.Result.success(emptySet()) }
        val entrada = async { authRepository.loginWithPin(testPin, testVenueId) }

        advanceTimeBy(60_000)
        assertEquals("las otras cuatro ya contestaron", lasCinco - "permisos", terminadas)
        assertFalse("sin la lista de esa persona no se entra", entrada.isCompleted)

        lista.complete(Unit)
        assertTrue(entrada.await() is Result.Success)
    }

    @Test
    fun `P1 D1 si una falla se entra igual y las otras cuatro terminan`() = runTest {
        for (rota in lasCinco) for (con500 in listOf(false, true)) {
            val caso = "falla $rota con ${if (con500) "HTTP 500" else "una excepción"}"
            pedidas.clear(); terminadas.clear()
            conRedLenta(rota, con500)

            assertTrue("$caso: se entra igual", authRepository.loginWithPin(testPin, testVenueId) is Result.Success)
            assertEquals("$caso: las otras cuatro terminan", lasCinco - rota, terminadas)
        }
        assertEquals("ninguna falla cancela a otra", emptySet<String>(), canceladas)
    }

    @Test
    fun `P1 D1 con el PIN equivocado no se pide ninguna de las cinco`() = runTest {
        conRedLenta()
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.error(401, "{}".toResponseBody(null))

        assertTrue(authRepository.loginWithPin("9999", testVenueId) is Result.Error)
        advanceUntilIdle()
        assertEquals("ni sesión ni peticiones", emptyList<String>(), pedidas)
    }

    @Test
    fun `P1 D1 cancelar la entrada cancela las que van en camino`() = runTest {
        conRedLenta()
        val entrada = launch { authRepository.loginWithPin(testPin, testVenueId) }
        advanceTimeBy(4_000) // aceptó el PIN y las cinco van en camino

        entrada.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(lasCinco, canceladas)
        assertEquals("ninguna siguió sola", emptySet<String>(), terminadas)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // hz:4c6cc82a:D13: al entrar con PIN quedan guardadas las cuentas de cobro de la terminal
    // ═════════════════════════════════════════════════════════════════════════

    private fun cuenta(id: String) =
        MerchantAccount(id = id, serialNumber = "", displayName = id, processorType = ProcessorType.ANGELPAY)

    private suspend fun entraCon(config: kotlin.Result<Pair<TerminalInfo, List<MerchantAccount>>>) {
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.success(createAuthResponseDto())
        coEvery { terminalConfigRepository.fetchConfig(testSerialNumber) } returns config
        assertTrue("se entra", authRepository.loginWithPin(testPin, testVenueId) is Result.Success)
    }

    @Test
    fun `P1 D13 al entrar con PIN quedan guardadas las cuentas de la terminal sin reiniciar la app`() = runTest {
        assertTrue("recién activada sin código sólo tiene las de respaldo", merchantRepository.isUsingFallback())

        entraCon(kotlin.Result.success(mockk<TerminalInfo>() to listOf(cuenta("A"))))
        assertEquals(listOf(cuenta("A")), merchantRepository.getMerchants().first())
        assertFalse(merchantRepository.isUsingFallback())
        coVerify(exactly = 1) { terminalConfigRepository.fetchConfig(any()) } // la misma petición de siempre, no otra
        coVerify { terminalConfigRepository.fetchConfig(testSerialNumber) }

        entraCon(kotlin.Result.success(mockk<TerminalInfo>() to listOf(cuenta("B"))))
        assertEquals("lo que cambió en el panel llega con el siguiente PIN", listOf(cuenta("B")), merchantRepository.getMerchants().first())
    }

    @Test
    fun `P1 D13 si la configuracion no llega se entra igual y se conservan las cuentas que habia`() = runTest {
        val deRespaldo = merchantRepository.getMerchants().first()
        entraCon(kotlin.Result.failure(java.io.IOException("sin red")))
        assertEquals(deRespaldo, merchantRepository.getMerchants().first())
        assertTrue("siguen siendo las de respaldo: la primera venta vuelve a pedirlas", merchantRepository.isUsingFallback())

        merchantRepository.updateMerchants(listOf(cuenta("A")))
        entraCon(kotlin.Result.failure(java.io.IOException("HTTP 500")))
        assertEquals("una falla no cambia una lista buena", listOf(cuenta("A")), merchantRepository.getMerchants().first())
        assertFalse(merchantRepository.isUsingFallback())
    }

    // ═════════════════════════════════════════════════════════════════════════
    // TOKEN REFRESH TESTS
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Test 7: Token refresh succeeds
     *
     * **Given:** Valid refresh token in storage
     * **When:** refreshAccessToken is called
     * **Then:** Returns success and saves new access token
     */
    @Test
    fun `refreshAccessToken returns success when refresh token is valid`() = runTest {
        // Given: Refresh token in storage
        every { secureStorage.getRefreshToken() } returns testRefreshToken
        every { secureStorage.getVenueId() } returns testVenueId

        // Given: Refresh succeeds
        val newAccessToken = "new_access_token_123"
        val refreshResponse = RefreshTokenResponseDto(
            accessToken = newAccessToken,
            expiresIn = 3600,
            tokenType = "Bearer"
        )
        coEvery { apiService.refreshToken(testVenueId, any()) } returns Response.success(refreshResponse)

        // When: Refresh is called
        val result = authRepository.refreshAccessToken()

        // Then: Result is success
        assertTrue("Expected success result", result is Result.Success)
        val successResult = result as Result.Success
        assertEquals(newAccessToken, successResult.data.accessToken)

        // Then: New token was saved
        verify { secureStorage.saveToken(newAccessToken) }
    }

    /**
     * Test 8: Token refresh fails with 401 (refresh token expired)
     *
     * **Given:** Expired refresh token
     * **When:** refreshAccessToken is called
     * **Then:** Returns error and clears session
     */
    @Test
    fun `refreshAccessToken clears session when refresh token expired`() = runTest {
        // Given: Refresh token in storage
        every { secureStorage.getRefreshToken() } returns testRefreshToken
        every { secureStorage.getVenueId() } returns testVenueId

        // Given: Refresh fails with 401
        val errorBody = "Unauthorized".toResponseBody("text/plain".toMediaTypeOrNull())
        coEvery { apiService.refreshToken(testVenueId, any()) } returns Response.error(401, errorBody)

        // When: Refresh is called
        val result = authRepository.refreshAccessToken()

        // Then: Result is error
        assertTrue("Expected error result", result is Result.Error)

        // Then: Session was cleared
        verify { secureStorage.clearSession() }
        val error = (result as Result.Error).exception
        assertTrue("Expected HttpError 401", error is ApiException.HttpError && error.code == 401)
    }

    /** Un 403 del refresh también es "sesión muerta": se borra. */
    @Test
    fun `refreshAccessToken con 403 sí borra la sesion`() = runTest {
        every { secureStorage.getRefreshToken() } returns testRefreshToken
        every { secureStorage.getVenueId() } returns testVenueId
        val errorBody = "Forbidden".toResponseBody("text/plain".toMediaTypeOrNull())
        coEvery { apiService.refreshToken(testVenueId, any()) } returns Response.error(403, errorBody)

        val result = authRepository.refreshAccessToken()

        assertTrue("Expected error result", result is Result.Error)
        verify(exactly = 1) { secureStorage.clearSession() }
    }

    /**
     * Un 5xx del servidor (caído, desplegándose) NO es "sesión muerta": sin red el cajero no
     * puede volver a entrar con PIN, así que la sesión se conserva y el error sube tal cual.
     */
    @Test
    fun `refreshAccessToken con 503 no borra la sesion`() = runTest {
        every { secureStorage.getRefreshToken() } returns testRefreshToken
        every { secureStorage.getVenueId() } returns testVenueId
        val errorBody = "Service Unavailable".toResponseBody("text/plain".toMediaTypeOrNull())
        coEvery { apiService.refreshToken(testVenueId, any()) } returns Response.error(503, errorBody)

        val result = authRepository.refreshAccessToken()

        assertTrue("Expected error result", result is Result.Error)
        val error = (result as Result.Error).exception
        assertTrue("Expected HttpError 503", error is ApiException.HttpError && error.code == 503)
        verify(exactly = 0) { secureStorage.clearSession() }
    }

    /** Una caída de red (excepción de E/S) tampoco borra la sesión. */
    @Test
    fun `refreshAccessToken sin red no borra la sesion`() = runTest {
        every { secureStorage.getRefreshToken() } returns testRefreshToken
        every { secureStorage.getVenueId() } returns testVenueId
        coEvery { apiService.refreshToken(testVenueId, any()) } throws java.io.IOException("sin red")

        val result = authRepository.refreshAccessToken()

        assertTrue("Expected error result", result is Result.Error)
        assertTrue((result as Result.Error).exception is ApiException.NetworkError)
        verify(exactly = 0) { secureStorage.clearSession() }
    }

    /**
     * Test 9: Token refresh fails when no refresh token available
     *
     * **Given:** No refresh token in storage
     * **When:** refreshAccessToken is called
     * **Then:** Returns validation error
     */
    @Test
    fun `refreshAccessToken returns error when no refresh token available`() = runTest {
        // Given: No refresh token
        every { secureStorage.getRefreshToken() } returns null

        // When: Refresh is called
        val result = authRepository.refreshAccessToken()

        // Then: Result is error
        assertTrue("Expected error result", result is Result.Error)
        val errorResult = result as Result.Error
        assertTrue(
            "Expected 'no refresh token' message",
            errorResult.exception.message?.contains("refresh token") == true
        )

        // Then: API was NOT called
        coVerify(exactly = 0) { apiService.refreshToken(any(), any()) }

        // Then: Sin refresh token la sesión nunca podrá renovarse → se borra (va al PIN)
        assertTrue(errorResult.exception is ApiException.ValidationError)
        verify(exactly = 1) { secureStorage.clearSession() }
    }

    /** Sin venue ID guardado el refresh tampoco puede resolverse: error local y sesión borrada. */
    @Test
    fun `refreshAccessToken sin venue ID borra la sesion`() = runTest {
        every { secureStorage.getRefreshToken() } returns testRefreshToken
        every { secureStorage.getVenueId() } returns null

        val result = authRepository.refreshAccessToken()

        assertTrue("Expected error result", result is Result.Error)
        assertTrue((result as Result.Error).exception is ApiException.ValidationError)
        coVerify(exactly = 0) { apiService.refreshToken(any(), any()) }
        verify(exactly = 1) { secureStorage.clearSession() }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // D19 (hz:e3330e43:D19): «Cambiar usuario» mientras se renueva la sesión de la cajera anterior
    // ═════════════════════════════════════════════════════════════════════════

    /** La terminal con la sesión de la cajera A guardada, en memoria como SecureStorage. */
    private fun conSesionDeA(): MutableMap<String, String> {
        val guardado = mutableMapOf("token" to "token-A", "refresh" to "refresh-A")
        every { secureStorage.getToken() } answers { guardado["token"] }
        every { secureStorage.getRefreshToken() } answers { guardado["refresh"] }
        every { secureStorage.saveToken(any()) } answers { guardado["token"] = firstArg() }
        every { secureStorage.saveSessionTokens(any(), any()) } answers { guardado["token"] = firstArg(); guardado["refresh"] = secondArg() }
        every { secureStorage.clearSession() } answers { guardado.remove("token"); guardado.remove("refresh") }
        every { secureStorage.getVenueId() } returns testVenueId
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.success(createAuthResponseDto())
        coEvery { apiService.getVenueDetails(any()) } returns Response.success(mockk(relaxed = true))
        return guardado
    }

    @Test
    fun `D19 la renovacion tardia de A no pisa el token de B que entro mientras`() = runTest {
        val guardado = conSesionDeA()
        coEvery { apiService.refreshToken(testVenueId, any()) } coAnswers {
            authRepository.logout()                          // A toca «Cambiar usuario»
            authRepository.loginWithPin(testPin, testVenueId) // entra B
            Response.success(RefreshTokenResponseDto(accessToken = "token-A-nuevo", expiresIn = 3600, tokenType = "Bearer"))
        }

        val result = authRepository.refreshAccessToken()

        assertEquals("B conserva su token", testAccessToken, guardado["token"])
        assertEquals(testRefreshToken, guardado["refresh"])
        assertTrue(result is Result.Error)
        assertFalse("no es sesión muerta: nadie va al PIN", (result as Result.Error).exception.sesionMuertaAlRenovar)
    }

    @Test
    fun `D19 el rechazo tardio de la renovacion de A no borra la sesion de B`() = runTest {
        val guardado = conSesionDeA()
        coEvery { apiService.refreshToken(testVenueId, any()) } coAnswers {
            authRepository.logout()
            authRepository.loginWithPin(testPin, testVenueId)
            Response.error(401, "Unauthorized".toResponseBody("text/plain".toMediaTypeOrNull()))
        }

        val result = authRepository.refreshAccessToken()

        assertEquals("B conserva su sesión", testAccessToken, guardado["token"])
        assertEquals(testRefreshToken, guardado["refresh"])
        assertFalse((result as Result.Error).exception.sesionMuertaAlRenovar)
    }

    @Test
    fun `D19 la renovacion tardia de A ya salida no deja su token en la terminal sin nadie`() = runTest {
        val guardado = conSesionDeA()
        coEvery { apiService.refreshToken(testVenueId, any()) } coAnswers {
            authRepository.logout()
            Response.success(RefreshTokenResponseDto(accessToken = "token-A-nuevo", expiresIn = 3600, tokenType = "Bearer"))
        }

        authRepository.refreshAccessToken()

        assertNull(guardado["token"])
    }

    @Test
    fun `D19 sin cambio de usuario la renovacion guarda y el rechazo borra como siempre`() = runTest {
        val guardado = conSesionDeA()
        coEvery { apiService.refreshToken(testVenueId, any()) } returns
            Response.success(RefreshTokenResponseDto(accessToken = "token-A-nuevo", expiresIn = 3600, tokenType = "Bearer"))
        assertTrue(authRepository.refreshAccessToken() is Result.Success)
        assertEquals("token-A-nuevo", guardado["token"])

        coEvery { apiService.refreshToken(testVenueId, any()) } returns
            Response.error(401, "Unauthorized".toResponseBody("text/plain".toMediaTypeOrNull()))
        val rechazo = authRepository.refreshAccessToken()
        assertTrue((rechazo as Result.Error).exception.sesionMuertaAlRenovar)
        assertNull(guardado["token"])
    }

    // Codex r1 #2: el autenticador le dice qué sesión renovar; aunque B ya esté en la terminal, se manda el refresh de A.
    @Test
    fun `D19 renueva la sesion que le piden aunque en la terminal ya este otra`() = runTest {
        val guardado = conSesionDeA()
        guardado["token"] = "token-B"; guardado["refresh"] = "refresh-B"
        coEvery { apiService.refreshToken(testVenueId, any()) } returns
            Response.success(RefreshTokenResponseDto(accessToken = "token-A-nuevo", expiresIn = 3600, tokenType = "Bearer"))

        val result = authRepository.refreshAccessToken("refresh-A")

        coVerify { apiService.refreshToken(testVenueId, match { it.refreshToken == "refresh-A" }) }
        assertEquals("token-B", guardado["token"])
        assertFalse((result as Result.Error).exception.sesionMuertaAlRenovar)
    }

    // Codex r1 #4: «no hay refresh token» o «no hay venue» tampoco borra la sesión de quien entró en medio.
    @Test
    fun `D19 sin refresh token o sin venue no se borra la sesion de quien entro en medio`() = runTest {
        val guardado = conSesionDeA()
        guardado["token"] = "token-B"; guardado["refresh"] = "refresh-B"

        val sinRefresh = authRepository.refreshAccessToken(null)
        every { secureStorage.getVenueId() } returns null
        val sinVenue = authRepository.refreshAccessToken("refresh-A")

        assertEquals("B conserva su sesión", "token-B", guardado["token"])
        assertEquals("refresh-B", guardado["refresh"])
        assertFalse((sinRefresh as Result.Error).exception.sesionMuertaAlRenovar)
        assertFalse((sinVenue as Result.Error).exception.sesionMuertaAlRenovar)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // hz:47a60776:D2 — la firma del checador se pide otra vez con el PIN de quien está adentro
    // ═════════════════════════════════════════════════════════════════════════

    private fun conSesionYPin(staffId: String = testStaffId) = conSesionDeA().also {
        every { secureStorage.getStaffPin() } returns testPin
        every { secureStorage.getStaffId() } returns staffId
    }

    @Test
    fun `comprobarMiPin guarda la sesion y la firma de quien ya esta adentro`() = runTest {
        conSesionYPin()
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.success(createAuthResponseDto().copy(firmaChecador = "firma-1"))

        assertTrue(authRepository.comprobarMiPin().isSuccess)

        coVerify { apiService.loginWithPin(testVenueId, match { it.pin == testPin }) }
        verify { secureStorage.saveSessionTokens(testAccessToken, testRefreshToken, null, testStaffId to "firma-1") }
    }

    @Test
    fun `P1 comprobarMiPin nunca cambia de persona aunque ese PIN ya sea de alguien mas`() = runTest {
        val guardado = conSesionYPin(staffId = "staff-de-antes")

        val falla = authRepository.comprobarMiPin().exceptionOrNull()

        assertEquals("Tu PIN ya cambió. Sal y vuelve a entrar con el nuevo.", falla?.message)
        assertEquals("sigue quien estaba", "token-A", guardado["token"])
        verify(exactly = 0) { secureStorage.saveStaffId(any()) }
    }

    @Test
    fun `P1 si sale mientras se comprueba su PIN, la respuesta no la vuelve a meter`() = runTest {
        val guardado = conSesionYPin()
        coEvery { apiService.loginWithPin(testVenueId, any()) } coAnswers { authRepository.logout(); Response.success(createAuthResponseDto()) }

        assertTrue(authRepository.comprobarMiPin().isFailure)
        assertNull(guardado["token"])
    }

    /** «No se supo» (se queda por enviar) no es lo mismo que «el SERVIDOR dijo que no» (se le dice a la persona). */
    @Test
    fun `P1 comprobarMiPin distingue no se supo de el SERVIDOR dijo que no`() = runTest {
        conSesionYPin()
        fun contesta(codigo: Int, cuerpo: String = "") =
            coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.error(codigo, cuerpo.toResponseBody("application/json".toMediaTypeOrNull()))

        for (codigo in listOf(429, 500, 502, 503)) {
            contesta(codigo)
            assertTrue("$codigo", authRepository.comprobarMiPin().exceptionOrNull() is ApiException.HttpError)
        }
        coEvery { apiService.loginWithPin(testVenueId, any()) } throws IOException("sin red")
        assertTrue(authRepository.comprobarMiPin().exceptionOrNull() is ApiException.NetworkError)

        contesta(404, """{"message":"Pin Incorrecto"}""")
        assertEquals("Tu PIN ya cambió. Sal y vuelve a entrar con el nuevo.", authRepository.comprobarMiPin().exceptionOrNull()?.message)
        contesta(403, """{"message":"Tu acceso a esta sucursal está suspendido."}""")
        assertEquals("Tu acceso a esta sucursal está suspendido.", authRepository.comprobarMiPin().exceptionOrNull()?.message)
        verify(exactly = 0) { secureStorage.clearSession() }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // LOGOUT TESTS
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Test 10: Logout clears all session data
     *
     * **Given:** User is logged in
     * **When:** logout is called
     * **Then:** Clears session and caches
     */
    @Test
    fun `logout clears session and caches`() {
        // When: Logout is called
        authRepository.logout()

        // Then: Session was cleared
        verify(exactly = 1) { secureStorage.clearSession() }

        // Then: Permissions cache was cleared
        verify(exactly = 1) { permissionsRepository.clearCache() }

        // hz:5930cb52:D1: las funciones son del negocio, no de la persona: quien entre sin internet las necesita
        verify(exactly = 0) { modulesRepository.clearCache() }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // AUTHENTICATION STATE TESTS
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Test 11: isAuthenticated returns true when token exists
     */
    @Test
    fun `isAuthenticated returns true when token exists`() {
        // Given: Token exists in storage
        every { secureStorage.isAuthenticated() } returns true

        // When: isAuthenticated is called
        val result = authRepository.isAuthenticated()

        // Then: Returns true
        assertTrue("Expected authenticated", result)
    }

    /**
     * Test 12: isAuthenticated returns false when no token
     */
    @Test
    fun `isAuthenticated returns false when no token`() {
        // Given: No token in storage
        every { secureStorage.isAuthenticated() } returns false

        // When: isAuthenticated is called
        val result = authRepository.isAuthenticated()

        // Then: Returns false
        assertFalse("Expected not authenticated", result)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // GETTER TESTS
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Test 13: getVenueId returns value from storage
     */
    @Test
    fun `getVenueId returns value from storage`() {
        // Given: Venue ID in storage
        every { secureStorage.getVenueId() } returns testVenueId

        // When: getVenueId is called
        val result = authRepository.getVenueId()

        // Then: Returns stored value
        assertEquals(testVenueId, result)
    }

    /**
     * Test 14: getRole returns value from storage
     */
    @Test
    fun `getRole returns value from storage`() {
        // Given: Role in storage
        every { secureStorage.getRole() } returns StaffRole.ADMIN

        // When: getRole is called
        val result = authRepository.getRole()

        // Then: Returns stored value
        assertEquals(StaffRole.ADMIN, result)
    }

    /**
     * Test 15: hasPermission delegates to storage
     */
    @Test
    fun `hasPermission returns value from storage`() {
        // Given: Permission exists
        every { secureStorage.hasPermission("payments:create") } returns true

        // When: hasPermission is called
        val result = authRepository.hasPermission("payments:create")

        // Then: Returns true
        assertTrue(result)
    }

    /**
     * Test 16: isMasterSession returns value from storage
     */
    @Test
    fun `isMasterSession returns value from storage`() {
        // Given: Master login flag is true
        every { secureStorage.isMasterLogin() } returns true

        // When: isMasterSession is called
        val result = authRepository.isMasterSession()

        // Then: Returns true
        assertTrue(result)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // D50 · los datos fiscales del ticket (GET /tpv/venues/:venueId)
    // ═════════════════════════════════════════════════════════════════════════

    private fun negocio(
        id: String = testVenueId,
        receiptInfo: ReceiptInfoDto? = ReceiptInfoDto("Emisor SA de CV", "EMI010101AA1"),
        receiptLayout: com.google.gson.JsonElement? = DISENO,
    ) = VenueDetailsDto(
        id = id, name = "Mi Negocio", legalName = "Columna Vieja SA", rfc = "COL010101AA1", receiptInfo = receiptInfo,
        receiptLayout = receiptLayout,
    )

    /** hz:41d22374:D2: un diseño con un bloque «Texto» (la política de cambios) entre bloques que la terminal no imprime. */
    private val DISENO = com.google.gson.JsonParser.parseString(
        """{"schemaVersion":1,"revision":2,"blocks":[{"type":"qr"},{"type":"text","lines":["Cambios en 15 dias"],"align":"center"}]}""",
    )
    private val TEXTOS = listOf(
        com.jaac.avoqado_tpv.core.printer.TextoDelPie(listOf("Cambios en 15 dias"), com.jaac.avoqado_tpv.core.printer.Alineacion.CENTRO),
    )

    @Test
    fun `hz23711749 D1 los datos del negocio mandan bajar su logo para el ticket, y los de otro negocio no`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio().copy(logo = "https://sitio/logo.png"))
        authRepository.refrescarDatosDelNegocio(testVenueId)
        verify(exactly = 1) { logoDelTicket.bajarAparte("https://sitio/logo.png") }

        respuesta(negocio()) // el dueño lo quitó
        authRepository.refrescarDatosDelNegocio(testVenueId)
        verify(exactly = 1) { logoDelTicket.bajarAparte(null) }

        every { secureStorage.getVenueId() } returns "otro-negocio" // la terminal cambió mientras viajaba la respuesta
        authRepository.refrescarDatosDelNegocio(testVenueId)
        verify(exactly = 2) { logoDelTicket.bajarAparte(any()) }
    }

    @Test
    fun `hz23711749 D1 la respuesta del PIN no toca el logo, lo pone el refresco que le sigue`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        val entrada = createAuthResponseDto().let { it.copy(venue = it.venue.copy(logo = "https://sitio/viejo.png")) }
        coEvery { apiService.loginWithPin(testVenueId, any()) } returns Response.success(entrada)
        respuesta(negocio()) // el dueño ya lo quitó

        authRepository.loginWithPin(testPin, testVenueId)

        verify(exactly = 0) { secureStorage.saveVenueLogo(any(), "https://sitio/viejo.png") }
        verify(exactly = 1) { secureStorage.saveVenueLogo(testVenueId, null) }
    }

    @Test
    fun `D2 los textos del pie se guardan con su negocio y un diseno sin textos tambien se guarda, vacio`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio())
        assertEquals(RefrescoDelNegocio.LISTO, authRepository.refrescarDatosDelNegocio(testVenueId))
        verify(exactly = 1) { secureStorage.guardarTextosDelPie(testVenueId, TEXTOS) }

        // El dueño borró su texto en el panel: la terminal deja de imprimirlo (no conserva el de antes).
        respuesta(negocio(receiptLayout = com.google.gson.JsonParser.parseString("""{"blocks":[{"type":"qr"}]}""")))
        assertEquals(RefrescoDelNegocio.LISTO, authRepository.refrescarDatosDelNegocio(testVenueId))
        verify(exactly = 1) { secureStorage.guardarTextosDelPie(testVenueId, emptyList()) }
    }

    @Test
    fun `P1 D2 Codex r7 1 sin diseno en la respuesta se guarda el encabezado valido, se conservan los textos y se vuelve a intentar`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio(receiptLayout = null))

        assertEquals(RefrescoDelNegocio.REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        verify(exactly = 0) { secureStorage.guardarTextosDelPie(any(), any()) }
        verify(exactly = 1) { secureStorage.guardarDatosFiscales(testVenueId, EMISOR) }
    }

    @Test
    fun `P1 D2 Codex r6 1 un 200 sin encabezado del latido no le gana el turno al PIN aunque traiga las columnas`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.datosFiscalesDelTicket(testVenueId) } returns DatosFiscalesDelTicket.NINGUNO // terminal nueva
        val respuestaDelPin = CompletableDeferred<Response<VenueDetailsDto>>()
        coEvery { apiService.getVenueDetails(testVenueId, null) } coAnswers { respuestaDelPin.await() }
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(negocio(receiptInfo = null))

        val elDelPin = async { authRepository.refrescarDatosDelNegocio(testVenueId) }
        runCurrent()
        authRepository.refrescarDatosDelNegocio(testVenueId, enSegundoPlano = true) // columnas de respaldo, sin régimen
        respuestaDelPin.complete(Response.success(negocio())); runCurrent()

        assertEquals(RefrescoDelNegocio.LISTO, elDelPin.await())
        val guardados = mutableListOf<DatosFiscalesDelTicket>()
        verify { secureStorage.guardarDatosFiscales(testVenueId, capture(guardados)) }
        assertEquals(EMISOR, guardados.last()) // el emisor del PIN, el de Facturación
    }

    @Test
    fun `P1 D2 C una respuesta incompleta se completa sola en la vuelta siguiente`() = runTest {
        every { secureStorage.getToken() } returns testAccessToken
        every { secureStorage.getVenueId() } returns testVenueId
        // El DUEÑO guarda su política; la bajada llega sin encabezado: se guarda lo que trae y nada se queda «al día» para siempre.
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(negocio(receiptInfo = null))
        authRepository.alLatido(ahora = 0L)
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(negocio())
        authRepository.alLatido(ahora = 150_000L - 1L)
        authRepository.alLatido(ahora = 150_000L) // founder, «A» (9-dic): la vuelta siguiente lo trae, sin reintento aparte
        coVerify(exactly = 2) { apiService.getVenueDetails(testVenueId, "1") }
        verify(exactly = 1) { secureStorage.guardarDatosFiscales(testVenueId, EMISOR) }
    }

    @Test
    fun `P1 D2 la respuesta de otro negocio o con la terminal ya en otro no guarda sus textos`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio(id = "venue-otro"))
        authRepository.refrescarDatosDelNegocio(testVenueId)

        respuesta(negocio())
        every { secureStorage.getVenueId() } returns "venue-B"
        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 0) { secureStorage.guardarTextosDelPie(any(), any()) }
    }

    @Test
    fun `P1 D2 Codex r17 el ticket de fondo va por su propio carril, el del PIN por el de siempre`() = runTest {
        val apiDeFondo = mockk<ApiService>()
        val repo = AuthRepository(
            apiService = apiService,
            secureStorage = secureStorage,
            tpvSettingsRepository = tpvSettingsRepository,
            permissionsRepository = permissionsRepository,
            modulesRepository = modulesRepository,
            terminalConfigRepository = terminalConfigRepository,
            merchantRepository = merchantRepository,
            logoDelTicket = logoDelTicket,
            apiDeFondo = apiDeFondo,
        )
        every { secureStorage.getToken() } returns testAccessToken
        every { secureStorage.getVenueId() } returns testVenueId
        coEvery { apiDeFondo.getVenueDetails(testVenueId, "1") } returns Response.success(negocio())
        coEvery { apiService.getVenueDetails(testVenueId, null) } returns Response.success(negocio())

        repo.alLatido(ahora = 0L)
        repo.refrescarDatosDelNegocio(testVenueId)
        coVerify(exactly = 1) { apiDeFondo.getVenueDetails(testVenueId, "1") }
        coVerify(exactly = 0) { apiService.getVenueDetails(testVenueId, "1") } // nunca ocupa la fila de los cobros ni de la cajera
        coVerify(exactly = 1) { apiService.getVenueDetails(testVenueId, null) }
    }

    @Test
    fun `D2 A el latido baja el ticket al momento y despues cada 2 min 30 s`() = runTest {
        every { secureStorage.getToken() } returns testAccessToken
        every { secureStorage.getVenueId() } returns testVenueId
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(negocio())

        authRepository.alLatido(ahora = 0L)
        authRepository.alLatido(ahora = 30_000L) // el siguiente latido
        authRepository.alLatido(ahora = 150_000L - 1L)
        coVerify(exactly = 1) { apiService.getVenueDetails(testVenueId, "1") }
        authRepository.alLatido(ahora = 150_000L) // el DUEÑO cambió el texto del pie: con el latido que sigue, ≤ 3 min
        coVerify(exactly = 2) { apiService.getVenueDetails(testVenueId, "1") }
        coVerify(exactly = 0) { apiService.getVenueDetails(testVenueId, null) } // nunca como si lo pidiera la cajera
    }

    @Test
    fun `P1 D2 A si falla la bajada se conserva lo guardado y la vuelta siguiente lo trae, nunca mas seguido`() = runTest {
        every { secureStorage.getToken() } returns testAccessToken
        every { secureStorage.getVenueId() } returns testVenueId
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.error(500, "".toResponseBody(null)) andThen
            Response.error(403, "".toResponseBody(null)) andThen Response.success(negocio())

        authRepository.alLatido(ahora = 0L) // sin servidor: se conserva lo guardado
        authRepository.alLatido(ahora = 60_000L) // founder, «A» (9-dic): sin reintento al minuto
        authRepository.alLatido(ahora = 150_000L - 1L)
        coVerify(exactly = 1) { apiService.getVenueDetails(testVenueId, "1") }
        authRepository.alLatido(ahora = 150_000L) // la vuelta siguiente: sale sin permiso
        authRepository.alLatido(ahora = 300_000L - 1L) // tampoco más seguido
        verify(exactly = 0) { secureStorage.guardarTextosDelPie(any(), any()) }
        coVerify(exactly = 2) { apiService.getVenueDetails(testVenueId, "1") }
        authRepository.alLatido(ahora = 300_000L) // el DUEÑO ya le devolvió el permiso
        coVerify(exactly = 3) { apiService.getVenueDetails(testVenueId, "1") }
        verify(exactly = 1) { secureStorage.guardarTextosDelPie(testVenueId, TEXTOS) }
    }

    @Test
    fun `P1 D2 Codex r10 3 un respaldo atrasado no borra el RFC que guardo una respuesta mas nueva`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.datosFiscalesDelTicket(testVenueId) } returns DatosFiscalesDelTicket.NINGUNO // sucursal sin emisor
        val vieja = CompletableDeferred<Response<VenueDetailsDto>>()
        coEvery { apiService.getVenueDetails(testVenueId, null) } coAnswers { vieja.await() }
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(negocio(receiptInfo = null))

        val laVieja = async { authRepository.refrescarDatosDelNegocio(testVenueId) } // leyó la ficha antes del RFC
        runCurrent()
        authRepository.refrescarDatosDelNegocio(testVenueId, enSegundoPlano = true) // el DUEÑO ya puso el RFC
        vieja.complete(Response.success(negocio(receiptInfo = null).copy(rfc = null))); runCurrent()
        laVieja.await()

        val guardados = mutableListOf<DatosFiscalesDelTicket>()
        verify { secureStorage.guardarDatosFiscales(testVenueId, capture(guardados)) }
        assertEquals("COL010101AA1", guardados.last().rfc)
    }

    @Test
    fun `P1 D2 C uno a la vez - un latido no pide otro ticket mientras baja el anterior`() = runTest {
        every { secureStorage.getToken() } returns testAccessToken
        every { secureStorage.getVenueId() } returns testVenueId
        val lenta = CompletableDeferred<Response<VenueDetailsDto>>()
        coEvery { apiService.getVenueDetails(testVenueId, "1") } coAnswers { lenta.await() }

        val primera = async { authRepository.alLatido(ahora = 0L) }
        runCurrent()
        authRepository.alLatido(ahora = 10 * 60_000L) // la red lenta: la primera sigue bajando
        lenta.complete(Response.success(negocio())); primera.await()
        coVerify(exactly = 1) { apiService.getVenueDetails(testVenueId, "1") }
    }

    @Test
    fun `P1 D2 C sin nadie adentro no consulta nada`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.getToken() } returns null
        authRepository.alLatido(ahora = 0L)
        coVerify(exactly = 0) { apiService.getVenueDetails(any(), any()) }
    }

    @Test
    fun `P1 D2 Codex r8 5 una respuesta atrasada no pisa el encabezado mas nuevo aunque el nuevo llego sin diseno`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        val atrasada = CompletableDeferred<Response<VenueDetailsDto>>()
        coEvery { apiService.getVenueDetails(testVenueId, null) } coAnswers { atrasada.await() }
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(
            negocio(receiptInfo = ReceiptInfoDto("Emisor SA de CV", "EMI020202BB2"), receiptLayout = null),
        )

        val vieja = async { authRepository.refrescarDatosDelNegocio(testVenueId) } // empezó primero, con el RFC de antes
        runCurrent()
        authRepository.refrescarDatosDelNegocio(testVenueId, enSegundoPlano = true) // el DUEÑO ya lo corrigió; llega sin diseño
        atrasada.complete(Response.success(negocio())); runCurrent()
        vieja.await()

        val guardados = mutableListOf<DatosFiscalesDelTicket>()
        verify { secureStorage.guardarDatosFiscales(testVenueId, capture(guardados)) }
        assertEquals("EMI020202BB2", guardados.last().rfc) // el corregido sigue: la atrasada no lo pisa
        verify(exactly = 1) { secureStorage.guardarTextosDelPie(testVenueId, TEXTOS) } // su pie sí: no había otro más nuevo
    }

    @Test
    fun `P1 D2 Codex r5 4 una respuesta del latido sin diseno no le gana el turno a la completa del PIN`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        val respuestaDelPin = CompletableDeferred<Response<VenueDetailsDto>>()
        coEvery { apiService.getVenueDetails(testVenueId, null) } coAnswers { respuestaDelPin.await() }
        coEvery { apiService.getVenueDetails(testVenueId, "1") } returns Response.success(negocio(receiptLayout = null))

        val elDelPin = async { authRepository.refrescarDatosDelNegocio(testVenueId) } // la CAJERA entra con su PIN
        runCurrent()
        authRepository.refrescarDatosDelNegocio(testVenueId, enSegundoPlano = true) // el latido: 200 pero sin diseño
        respuestaDelPin.complete(Response.success(negocio())); runCurrent()

        assertEquals(RefrescoDelNegocio.LISTO, elDelPin.await())
        verify(exactly = 1) { secureStorage.guardarTextosDelPie(testVenueId, TEXTOS) }
        verify { secureStorage.guardarDatosFiscales(testVenueId, EMISOR) }
    }

    private val EMISOR = DatosFiscalesDelTicket("Emisor SA de CV", "EMI010101AA1", delEmisor = true)
    private val COLUMNAS = DatosFiscalesDelTicket("Columna Vieja SA", "COL010101AA1", delEmisor = false)

    private fun respuesta(venue: VenueDetailsDto) {
        coEvery { apiService.getVenueDetails(testVenueId) } returns Response.success(venue)
    }

    @Test
    fun `D50 con emisor de Facturacion se guarda el emisor con su negocio, una sola vez`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio())

        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 1) { secureStorage.guardarDatosFiscales(any(), any()) }
        verify { secureStorage.guardarDatosFiscales(testVenueId, EMISOR) }
    }

    @Test
    fun `D50 sin emisor van las columnas de siempre del mismo negocio`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio(receiptInfo = ReceiptInfoDto(null, null)))

        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 1) { secureStorage.guardarDatosFiscales(testVenueId, COLUMNAS) }
    }

    @Test
    fun `P1 D50 r4 fila 1 el GET que llega cuando la terminal ya no esta en ese negocio no escribe nada`() = runTest {
        respuesta(negocio())
        // El latido borró la activación mientras el GET del checador estaba en vuelo; o ya se activó otro negocio.
        for (ahora in listOf(null, "venue-B")) {
            every { secureStorage.getVenueId() } returns ahora
            authRepository.refrescarDatosDelNegocio(testVenueId)
        }

        verify(exactly = 0) { secureStorage.guardarDatosFiscales(any(), any()) }
        verify(exactly = 0) { secureStorage.saveVenueName(any()) }
    }

    @Test
    fun `P1 D50 una respuesta con el id de otro negocio no se guarda`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        respuesta(negocio(id = "venue-otro"))

        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 0) { secureStorage.guardarDatosFiscales(any(), any()) }
    }

    @Test
    fun `D50 una respuesta sin receiptInfo no pisa el emisor ya guardado de este negocio`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.datosFiscalesDelTicket(testVenueId) } returns EMISOR
        respuesta(negocio(receiptInfo = null))

        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 0) { secureStorage.guardarDatosFiscales(any(), any()) }
    }

    @Test
    fun `D50 sin receiptInfo y sin nada de este negocio van las columnas de siempre`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.datosFiscalesDelTicket(testVenueId) } returns DatosFiscalesDelTicket.NINGUNO
        respuesta(negocio(receiptInfo = null))

        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 1) { secureStorage.guardarDatosFiscales(testVenueId, COLUMNAS) }
    }

    @Test
    fun `D50 Codex r1 6 sin receiptInfo dos veces, las columnas guardadas se renuevan con las de la respuesta`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        // Lo guardado son las columnas de siempre (no un emisor): una respuesta sin receiptInfo trae las corregidas.
        every { secureStorage.datosFiscalesDelTicket(testVenueId) } returns DatosFiscalesDelTicket("Columna Vieja SA", null)
        respuesta(negocio(receiptInfo = null).copy(rfc = "COR010101AA1"))

        authRepository.refrescarDatosDelNegocio(testVenueId)

        verify(exactly = 1) {
            secureStorage.guardarDatosFiscales(testVenueId, DatosFiscalesDelTicket("Columna Vieja SA", "COR010101AA1", delEmisor = false))
        }
    }

    @Test
    fun `P1 D50 Codex r1 3 un refresco atrasado no pisa al que llego antes con datos mas nuevos, en los dos ordenes`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        val viejo = negocio(receiptInfo = ReceiptInfoDto("Emisor Viejo SA", "VIE010101AA1"))
        val nuevo = negocio()
        for (primeroElViejo in listOf(false, true)) {
            clearMocks(secureStorage, answers = false, recordedCalls = true)
            val respuestaVieja = CompletableDeferred<Response<VenueDetailsDto>>()
            val respuestaNueva = CompletableDeferred<Response<VenueDetailsDto>>()
            var llamadas = 0
            coEvery { apiService.getVenueDetails(testVenueId) } coAnswers { if (llamadas++ == 0) respuestaVieja.await() else respuestaNueva.await() }

            val elViejo = async { authRepository.refrescarDatosDelNegocio(testVenueId) } // empieza primero: Inicio
            runCurrent()
            val elNuevo = async { authRepository.refrescarDatosDelNegocio(testVenueId) } // después: la red que volvió o el PIN
            runCurrent()
            if (primeroElViejo) {
                respuestaVieja.complete(Response.success(viejo)); runCurrent()
                respuestaNueva.complete(Response.success(nuevo)); runCurrent()
            } else {
                respuestaNueva.complete(Response.success(nuevo)); runCurrent()
                respuestaVieja.complete(Response.success(viejo)); runCurrent()
            }

            assertEquals(RefrescoDelNegocio.LISTO, elNuevo.await())
            // Lo que queda guardado es SIEMPRE lo del más nuevo. hz:41d22374:D2 (Codex r4 #2): si el viejo llega primero sí
            // guarda (nadie más nuevo había guardado), y el nuevo lo reemplaza al llegar; si llega después, ya no escribe.
            val guardados = mutableListOf<DatosFiscalesDelTicket>()
            verify { secureStorage.guardarDatosFiscales(testVenueId, capture(guardados)) }
            assertEquals(EMISOR, guardados.last())
            if (!primeroElViejo) {
                assertEquals(RefrescoDelNegocio.REINTENTAR, elViejo.await())
                assertEquals(listOf(EMISOR), guardados)
            }
        }
    }

    @Test
    fun `P1 D2 Codex r4 2 si el refresco mas nuevo (el latido) falla, la respuesta buena del PIN si se guarda`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        val respuestaDelPin = CompletableDeferred<Response<VenueDetailsDto>>()
        val respuestaDelLatido = CompletableDeferred<Response<VenueDetailsDto>>()
        var llamadas = 0
        coEvery { apiService.getVenueDetails(testVenueId, any()) } coAnswers {
            if (llamadas++ == 0) respuestaDelPin.await() else respuestaDelLatido.await()
        }

        val elDelPin = async { authRepository.refrescarDatosDelNegocio(testVenueId) } // la CAJERA entra con su PIN
        runCurrent()
        val elDelLatido = async { authRepository.refrescarDatosDelNegocio(testVenueId, enSegundoPlano = true) } // empieza después
        runCurrent()
        respuestaDelLatido.complete(Response.error(500, "{}".toResponseBody("application/json".toMediaTypeOrNull()))); runCurrent()
        respuestaDelPin.complete(Response.success(negocio())); runCurrent()

        assertEquals(RefrescoDelNegocio.REINTENTAR, elDelLatido.await())
        assertEquals(RefrescoDelNegocio.LISTO, elDelPin.await())
        verify(exactly = 1) { secureStorage.guardarTextosDelPie(testVenueId, TEXTOS) }
        verify(exactly = 1) { secureStorage.guardarDatosFiscales(testVenueId, EMISOR) }
    }

    @Test
    fun `D50 Codex r2 4 un 200 sin receiptInfo guarda lo que trae pero no cuenta como refresco bueno`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        every { secureStorage.datosFiscalesDelTicket(testVenueId) } returns DatosFiscalesDelTicket.NINGUNO
        respuesta(negocio(receiptInfo = null))

        assertEquals(RefrescoDelNegocio.REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        verify(exactly = 1) { secureStorage.guardarDatosFiscales(testVenueId, COLUMNAS) }

        respuesta(negocio())
        assertEquals(RefrescoDelNegocio.LISTO, authRepository.refrescarDatosDelNegocio(testVenueId))
    }

    @Test
    fun `D50 Codex r2 7 y r3 un 403 o un 401 sin sesion no se reintentan y un 401 con sesion viva, un 500 o sin red si`() = runTest {
        every { secureStorage.getVenueId() } returns testVenueId
        val cuerpo = "{}".toResponseBody("application/json".toMediaTypeOrNull())
        coEvery { apiService.getVenueDetails(testVenueId) } returns Response.error(403, cuerpo)
        assertEquals(RefrescoDelNegocio.NO_REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        // 401 con la sesión borrada (el autenticador la dio por muerta): no hay a quién reintentarle.
        every { secureStorage.getToken() } returns null
        coEvery { apiService.getVenueDetails(testVenueId) } returns Response.error(401, cuerpo)
        assertEquals(RefrescoDelNegocio.NO_REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        // Codex r3: 401 con la sesión viva = la renovación del token falló de paso (500 o sin red): se reintenta.
        every { secureStorage.getToken() } returns testAccessToken
        assertEquals(RefrescoDelNegocio.REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        coEvery { apiService.getVenueDetails(testVenueId) } returns Response.error(500, cuerpo)
        assertEquals(RefrescoDelNegocio.REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        coEvery { apiService.getVenueDetails(testVenueId) } throws java.io.IOException("sin red")
        assertEquals(RefrescoDelNegocio.REINTENTAR, authRepository.refrescarDatosDelNegocio(testVenueId))
        verify(exactly = 0) { secureStorage.guardarDatosFiscales(any(), any()) }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // HELPER FUNCTIONS
    // ═════════════════════════════════════════════════════════════════════════

    /**
     * Create a mock AuthResponseDto for successful login
     */
    private fun createAuthResponseDto(isMasterLogin: Boolean = false): AuthResponseDto {
        return AuthResponseDto(
            accessToken = testAccessToken,
            refreshToken = testRefreshToken,
            expiresIn = 86400,  // 24 hours
            tokenType = "Bearer",
            staffId = testStaffId,
            venueId = testVenueId,
            role = "ADMIN",
            permissions = listOf("payments:create", "orders:read"),
            staff = StaffMemberDto(
                id = testStaffId,
                firstName = "Juan",
                lastName = "Pérez",
                email = "juan@test.com",
                phone = null,
                employeeCode = null,
                photoUrl = null,
                active = true
            ),
            venue = VenueInfoDto(
                id = testVenueId,
                name = "Test Venue",
                slug = "test-venue",
                posType = "avoqado",
                posStatus = "active",
                logo = "https://example.com/logo.png",
                status = "active"
            ),
            correlationId = "corr-123",
            issuedAt = "2024-01-01T00:00:00Z",
            loyaltyActive = false,
            isMasterLogin = isMasterLogin
        )
    }
}
