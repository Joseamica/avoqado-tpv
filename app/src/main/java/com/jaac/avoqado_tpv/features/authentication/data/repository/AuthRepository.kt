package com.jaac.avoqado_tpv.features.authentication.data.repository

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.datosFiscalesDeLaRespuesta
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.printer.LogoDelTicket
import com.jaac.avoqado_tpv.core.printer.TextosDelPie
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.features.authentication.data.dto.AuthResponseDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.MasterLoginRequestDto
import com.jaac.avoqado_tpv.features.authentication.data.dto.toDomain
import com.jaac.avoqado_tpv.features.authentication.data.dto.toDto
import com.jaac.avoqado_tpv.features.authentication.data.local.PersonaRecordada
import com.jaac.avoqado_tpv.features.authentication.data.local.PersonasRecordadas
import com.jaac.avoqado_tpv.features.authentication.domain.models.AuthResponse
import com.jaac.avoqado_tpv.features.authentication.domain.models.PinLoginRequest
import com.jaac.avoqado_tpv.features.authentication.domain.models.RefreshTokenResponse
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.modules.domain.repository.ModulesRepository
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import retrofit2.Response
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Authentication Repository
 *
 * Handles PIN login, token management, and session persistence.
 * Follows offline-first pattern with secure token storage.
 *
 * **Responsibilities:**
 * - Send PIN to backend for authentication
 * - Save JWT tokens and auth context to SecureStorage
 * - Handle network errors gracefully
 * - Provide session state (authenticated/not authenticated)
 *
 * **Security Features:**
 * - Tokens encrypted in SecureStorage (AES256-GCM)
 * - The PIN goes to the backend; to enter without internet only a slow hash of it is kept ([PersonasRecordadas])
 * - Rate limiting on backend (10 attempts per 15 min)
 *
 * **Usage:**
 * ```kotlin
 * val result = authRepository.loginWithPin("1234", "venue-id")
 * when (result) {
 *     is Result.Success -> {
 *         // Tokens saved, navigate to home
 *         navigateToHome()
 *     }
 *     is Result.Error -> {
 *         // Show error message
 *         showError(result.exception.message)
 *     }
 * }
 * ```
 */
/** D50: cómo terminó un refresco de los datos del negocio. Inicio sólo vuelve a intentar con [REINTENTAR]. */
enum class RefrescoDelNegocio { LISTO, REINTENTAR, NO_REINTENTAR }

@Singleton
class AuthRepository @Inject constructor(
    private val apiService: ApiService,
    private val secureStorage: SecureStorage,
    private val tpvSettingsRepository: TpvSettingsRepository,
    private val permissionsRepository: com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository,
    private val modulesRepository: ModulesRepository,
    private val terminalConfigRepository: TerminalConfigRepository,
    private val merchantRepository: MerchantRepository,
    private val logoDelTicket: LogoDelTicket,
    // hz:41d22374:D2 · Codex r17: el ticket pedido en segundo plano va por su propio carril (CarrilDeFondo).
    @com.jaac.avoqado_tpv.core.di.TicketDeFondo private val apiDeFondo: ApiService = apiService,
    private val personas: PersonasRecordadas = PersonasRecordadas(secureStorage),
) {
    companion object {
        private const val ESPERA_ANTES_DE_LA_MEMORIA_MS = 8_000L
        private const val SOLO_QUIEN_YA_ENTRO = "Sin internet sólo entra quien ya entró antes en esta terminal con su PIN."
        private const val ESPERA_TRAS_FALLOS = "Espera 30 segundos y vuelve a intentar."
    }

    /**
     * D19 (hz:e3330e43:D19): una sola llave para entrar, salir y lo que trae una renovación. Si la cajera A toca «Cambiar
     * usuario» mientras su renovación viaja, la respuesta tardía no pisa ni borra la sesión de B (ver [siSigueLaSesion]).
     */
    private val sesionLock = Any()

    /**
     * Guarda o borra lo de una renovación sólo si la terminal sigue con la sesión que la pidió. La sesión es su refresh
     * token: cada entrada con PIN trae uno nuevo y renovar no lo cambia. Si algún día el servidor rota el refresh token al
     * renovar, el nuevo se guarda aquí, dentro de la misma llave, y [com.jaac.avoqado_tpv.core.data.network.interceptors.SesionDeLaPeticion]
     * deja de servir como marca.
     */
    private inline fun siSigueLaSesion(refreshToken: String?, accion: () -> Unit): Boolean = synchronized(sesionLock) {
        (secureStorage.getRefreshToken() == refreshToken).also { if (it) accion() }
    }

    /** La renovación era de una sesión que ya no está: no es «sesión muerta» (nadie va al PIN) y no se tocó lo guardado. */
    private fun deOtraSesion(): Result.Error {
        Timber.w("🔐 La sesión cambió mientras se renovaba (Cambiar usuario): no se guarda ni se borra nada")
        return Result.Error(ApiException.Unknown(IllegalStateException("La sesión cambió mientras se renovaba")))
    }

    /**
     * Login with PIN
     *
     * Flow:
     * 1. Send PIN to backend (bcrypt verification)
     * 2. Receive JWT tokens + staff data
     * 3. Save to SecureStorage:
     *    - Access token (for API auth)
     *    - Refresh token (for silent renewal)
     *    - Venue ID (for tenant isolation)
     *    - Staff ID (for user context)
     *    - Staff name (for UI display)
     *    - Permissions (for feature access)
     *
     * **Network Failure Handling:**
     * - Returns Result.Error on network failures
     * - User sees error message, can retry
     * - No local state changed on failure
     *
     * **Success Response:**
     * - Backend confirms authentication
     * - Returns tokens with 24-hour expiration
     * - Includes staff role and permissions
     *
     * @param pin 4-6 digit numeric PIN
     * @param venueId Venue identifier from activation
     * @param conMemoria hz:5930cb52:D1: la pantalla del PIN; sin internet deja entrar a quien ya entró en esta terminal
     * @return Result with auth data or error
     */
    suspend fun loginWithPin(pin: String, venueId: String, conMemoria: Boolean = false): Result<AuthResponse> {
        return try {
            Timber.d("📡 Logging in with PIN for venue $venueId")

            // Get serial number from secure storage (set during activation)
            val serialNumber = secureStorage.getSerialNumber()
                ?: return Result.Error(ApiException.ValidationError("El dispositivo debe activarse primero. Por favor, activa la terminal con un código de activación."))

            // 🔐 Detect 8-digit TOTP code → Master SUPERADMIN login
            // Regular staff PINs are 4-6 digits, master TOTP codes are 8 digits
            val isMasterLogin = pin.length == 8 && pin.all { it.isDigit() }

            if (isMasterLogin) {
                Timber.d("🔐 Detected 8-digit code → Master TOTP login")
                atender(apiService.masterLogin(venueId, MasterLoginRequestDto(totpCode = pin, serialNumber = serialNumber)), serialNumber)
            } else if (conMemoria && !secureStorage.estaRetirada() && !secureStorage.sucursalSuspendida()) {
                entrarConMemoria(pin, venueId, serialNumber)
            } else {
                // Suspendida hasta donde sabe la terminal, nadie entra de memoria; pero si el SERVIDOR la acepta, ya opera y se le recuerda.
                atender(preguntarElPin(pin, venueId, serialNumber), serialNumber) {
                    if (conMemoria) recordar(venueId, withContext(Dispatchers.Default) { personas.comprobacion(pin) }, it)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Network errors, JSON parsing errors, etc.
            Timber.w(e, "❌ Login failed")
            Result.Error(ApiException.NetworkError(e))
        }
    }

    private suspend fun preguntarElPin(pin: String, venueId: String, serialNumber: String) =
        apiService.loginWithPin(venueId, PinLoginRequest(pin = pin, serialNumber = serialNumber).toDto())

    /**
     * hz:5930cb52:D1 (founder, 29-dic, «A»: igual que en el POS): manda el SERVIDOR; si no contesta en [ESPERA_ANTES_DE_LA_MEMORIA_MS], entra quien ya
     * entró en esta terminal con ese PIN ([PersonasRecordadas]). A quien no conoce lo sigue esperando. La petición sólo pregunta: si contesta tarde, no cambia nada.
     */
    private suspend fun entrarConMemoria(pin: String, venueId: String, serialNumber: String): Result<AuthResponse> = coroutineScope {
        val peticion = async {
            try {
                kotlin.Result.success(preguntarElPin(pin, venueId, serialNumber))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ El SERVIDOR no contestó el PIN")
                kotlin.Result.failure(e)
            }
        }
        val comprobacion = async(Dispatchers.Default) { personas.comprobacion(pin) }

        val pronto = withTimeoutOrNull(ESPERA_ANTES_DE_LA_MEMORIA_MS) { peticion.await() }
        if ((pronto?.getOrNull()?.code() ?: 500) >= 500 && !personas.debeEsperar()) {
            personas.de(venueId, comprobacion.await())?.let { persona ->
                peticion.cancel()
                personas.acierto()
                return@coroutineScope Result.Success(reponer(pin, persona))
            }
        }

        val respuesta = peticion.await().getOrNull()
        if (respuesta == null || respuesta.code() >= 500) {
            val espera = personas.debeEsperar()
            if (!espera) personas.fallo()
            // Con el SERVIDOR caído se dice su error: internet sí hay.
            return@coroutineScope if (respuesta != null) atender(respuesta, serialNumber)
            else Result.Error(ApiException.ValidationError(if (espera) ESPERA_TRAS_FALLOS else SOLO_QUIEN_YA_ENTRO))
        }
        when (respuesta.code()) {
            404 -> personas.olvidarPin(comprobacion.await()) // ese PIN ya no es de nadie
            401, 409 -> personas.olvidarTodas() // a quien rechaza es a la terminal o a la sucursal
        }
        atender(respuesta, serialNumber) { recordar(venueId, comprobacion.await(), it) }
    }

    /** El SERVIDOR la aceptó. Va antes de bajar sus permisos: si ahí se sabe que la dieron de baja, se le olvida. */
    private fun recordar(venueId: String, comprobacion: String, entrada: AuthResponseDto) {
        if (!secureStorage.estaRetirada()) personas.recordar(comprobacion, entrada)
        // Y si la red se cae antes de bajarlos, vale su última lista.
        personas.de(venueId, comprobacion)?.permisos?.let { permissionsRepository.reponer(venueId, entrada.staffId, it) }
        personas.acierto()
    }

    /** Vuelve con SU sesión; lo demás de Inicio (cuentas de cobro, ticket) lo baja él solo al volver la red; los permisos, como siempre, al volver a esa pantalla. El PIN y los permisos van antes que ella: si se apaga a la mitad, la app abre en el PIN o abre completa. */
    private fun reponer(pin: String, persona: PersonaRecordada): AuthResponse {
        val entrada = persona.entrada.toDomain()
        secureStorage.saveStaffPin(pin)
        persona.permisos?.let { permissionsRepository.reponer(entrada.venueId, entrada.staffId, it) }
        saveSession(entrada, deMemoria = true)
        etiquetarErrores(entrada)
        Timber.i("🔐 Entró sin el SERVIDOR: ${entrada.staffId}")
        // El estado del negocio, el que la terminal sabe hoy: el de aquel día puede ser viejo y LoginViewModel lo vuelve a escribir.
        return entrada.copy(venue = entrada.venue.copy(status = secureStorage.getVenueStatus()))
    }

    // 🛡️ Tag every Crashlytics report (fatal + non-fatal) with the active session context so Operations can filter "all errors at
    // venue X" or "errors when user Y was using the TPV" directly from the dashboard.
    private fun etiquetarErrores(entrada: AuthResponse) = com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.setSessionContext(
        venueId = entrada.venueId,
        staffId = entrada.staffId,
        staffRole = entrada.role.name,
    )

    /** Lo que contestó el SERVIDOR al PIN: guarda la sesión y carga Inicio, o dice su error. [alEntrar] corre con la sesión ya guardada. */
    private suspend fun atender(
        response: Response<AuthResponseDto>, serialNumber: String, alEntrar: suspend (AuthResponseDto) -> Unit = {},
    ): Result<AuthResponse> {
        val authDto = response.body()
        if (response.isSuccessful && authDto != null) {
            val authResponse = authDto.toDomain()

            // Save session to SecureStorage
            saveSession(authResponse)
            alEntrar(authDto)
            cargarAntesDeInicio(authResponse.venueId, serialNumber)
            etiquetarErrores(authResponse)

            Timber.d("✅ Login successful: ${authResponse.staff.displayName}")
            return Result.Success(authResponse)
        }
        Timber.w("⚠️ Login failed: HTTP ${response.code()}")

        // ✅ Read backend error message from errorBody
        val backendMessage = try {
            val errorBody = response.errorBody()?.string()
            if (errorBody != null) {
                val json = JSONObject(errorBody)
                // Try different common fields for error messages
                json.optString("message")
                    .ifEmpty { json.optString("error") }
                    .ifEmpty { json.optString("detail") }
                    .ifEmpty { null }
            } else {
                null
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse error body")
            null
        }

        // Fallback messages if backend doesn't provide one
        val fallbackMessage = when (response.code()) {
            401 -> "PIN incorrecto. Intenta de nuevo."
            404 -> "Usuario no encontrado en esta sucursal."
            429 -> {
                Timber.w("⚠️ Rate limit exceeded (429) - Backend should have higher limits in DEV")
                "Demasiados intentos. Por favor espera un momento e intenta nuevamente.\n\n" +
                    "ℹ️ Si estás en desarrollo, el backend debe configurar rate limits más altos para DEV."
            }
            else -> "Error al iniciar sesión. Código: ${response.code()}"
        }

        // Use backend message if available, otherwise use fallback
        val userMessage = backendMessage ?: fallbackMessage
        Timber.w("Error message: $userMessage")

        return Result.Error(ApiException.HttpError(
            code = response.code(),
            errorMessage = "Login failed: HTTP ${response.code()}",
            customUserMessage = userMessage
        ))
    }

    /**
     * hz:d4e88578:D1: lo que necesita Inicio, pedido a la vez y ya con la sesión nueva guardada; regresa cuando terminó la última. En
     * fila eran cinco esperas (~20 s con 3 s por respuesta). Cada una atrapa su falla: ni tumba la entrada ni corta a las otras cuatro.
     */
    private suspend fun cargarAntesDeInicio(venueId: String, serialNumber: String): Unit = coroutineScope {
        fun cargar(que: String, pedir: suspend () -> Unit) = launch {
            try {
                pedir()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.w(e, "⚠️ Entrada: no se pudo traer $que; se entra sin eso")
            }
        }
        cargar("los ajustes") { tpvSettingsRepository.refreshSettings(venueId) } // propina, reseña y recibo del cobro
        cargar("los datos del ticket") { refrescarDatosDelNegocio(venueId) }
        cargar("los permisos") { permissionsRepository.getPermissions(forceRefresh = true) } // los botones que ve esta persona
        // Sin ellas la bienvenida sale con otros botones.
        cargar("las funciones") { modulesRepository.fetchAndCache() }
        // Trae la cuenta de AngelPay y guarda las cuentas de cobro (hz:4c6cc82a:D13), que sólo viven en memoria: sin la primera, el
        // primer cobro falla con «AngelPay requiere autenticación»; sin las otras, «Tarjeta» sale apagada hasta abrir otra vez la app.
        // Con la serie que el SERVIDOR acaba de aceptar, no con una lectura nueva del aparato.
        cargar("la configuración") {
            terminalConfigRepository.fetchConfig(serialNumber).onSuccess { (_, cuentas) -> merchantRepository.updateMerchants(cuentas) }
        }
    }

    /**
     * Save session to SecureStorage
     *
     * Persists all auth context for offline use:
     * - JWT tokens (access + refresh)
     * - Venue ID (for tenant isolation)
     * - Staff info (ID + name for UI)
     * - Permissions (for feature access control)
     *
     * @param authResponse Auth response from backend
     * @param deMemoria hz:5930cb52:D1: sin internet, la entrada es la de otro día: los datos del negocio que ya tiene la terminal son más nuevos
     */
    private fun saveSession(authResponse: AuthResponse, deMemoria: Boolean = false) {
        Timber.d("💾 Saving session to SecureStorage")

        // Save auth context
        // hz:44e1b3e6:D1: si la retiraron mientras el SERVIDOR contestaba este PIN, sigue retirada; la sesión sólo sirve para subir lo guardado.
        if (!secureStorage.estaRetirada()) secureStorage.saveVenueId(authResponse.venueId)
        secureStorage.saveStaffId(authResponse.staffId)
        secureStorage.saveStaffName(authResponse.staff.displayName)
        secureStorage.saveRole(authResponse.role) // 🔐 Save role for refund authorization
        secureStorage.savePermissions(authResponse.permissions)

        if (!deMemoria) {
            // Save venue info for UI (name, slug). El logo no: lo guarda sólo `refrescarDatosDelNegocio`, que corre justo después de cada PIN;
            // con dos escritores, una respuesta atrasada de uno regresaba el logo que el otro ya había quitado (hz:23711749:D1, Codex r4 #1).
            secureStorage.saveVenueName(authResponse.venue.name)

            // 📸 Save venue slug for Firebase Storage path (venues/{slug}/verifications/)
            authResponse.venue.slug?.let { slug ->
                secureStorage.saveVenueSlug(slug)
                Timber.d("📸 Venue slug saved: $slug")
            }

            // 🎁 Save loyalty program status (Toast/Square pattern)
            secureStorage.saveLoyaltyActive(authResponse.loyaltyActive)
        }

        // 🔐 Save master login flag (bypasses venue rules)
        secureStorage.saveMasterLogin(authResponse.isMasterLogin)

        // Los tokens al final (hz:5930cb52:D1): si la terminal se apaga a la mitad, abre en el PIN y no con la persona a medias.
        // Save tokens (D19: con la misma llave que una renovación en vuelo, y los dos en una sola escritura)
        synchronized(sesionLock) {
            secureStorage.saveSessionTokens(
                authResponse.accessToken, authResponse.refreshToken,
                firmaDeAutor = authResponse.firmaDeAutor?.let { authResponse.staffId to it },
                firmaChecador = authResponse.firmaChecador?.let { authResponse.staffId to it },
            )
        }

        Timber.d("✅ Session saved: venueId=${authResponse.venueId}, staffId=${authResponse.staffId}, role=${authResponse.role}, venueSlug=${authResponse.venue.slug}, loyaltyActive=${authResponse.loyaltyActive}, isMasterLogin=${authResponse.isMasterLogin}")
    }

    /**
     * hz:41d22374:D2 · C (founder, 9-dic, tras la parada de Codex r9): el latido de 30 s (en CUALQUIER pantalla, también
     * encadenando «Nuevo Pago») vuelve a bajar el ticket (texto del pie, régimen, razón social) cada 2 min 30 s, por el refresco
     * de siempre. Sin reintentos ni contadores (founder, 9-dic, «A» tras la parada de Codex r13: el reintento al minuto daba una
     * familia de cruces que no se acababa): lo que el DUEÑO cambia en el panel sale en ≤ 3 min, y si una bajada falla (sin red,
     * 500, ticket incompleto, sin permiso) la vuelta siguiente lo trae: ≤ 5 min 30 s. Nunca queda viejo para siempre. Sin sesión
     * (el latido corre también sin nadie adentro), nada: queda lo guardado. Uno a la vez, y la hora se revisa ya con el candado
     * tomado (Codex r12 #2). De segundo plano: un 401 no renueva la sesión ni tapa un cobro. Inicio, el PIN y la red que vuelve
     * lo bajan una vez, aparte.
     *
     * hz:5930cb52:D1: y cada 15 min, haya o no alguien adentro, pregunta por las personas que esta terminal recuerda.
     */
    suspend fun alLatido(ahora: Long = System.nanoTime() / 1_000_000L) {
        val venueId = secureStorage.getVenueId() ?: return
        if (!bajandoPorElLatido.compareAndSet(false, true)) return
        try {
            if (secureStorage.getToken() != null && ahora >= proximaVueltaDelTicket) {
                proximaVueltaDelTicket = ahora + 150_000L // se aparta ANTES de bajar: un latido no pide otra encima
                refrescarDatosDelNegocio(venueId, enSegundoPlano = true)
            }
            if (ahora >= proximaVueltaDePersonas && preguntarPorLasGuardadas(venueId)) {
                proximaVueltaDePersonas = ahora + 15 * 60_000L
            }
        } finally {
            bajandoPorElLatido.set(false)
        }
    }

    /**
     * hz:5930cb52:D1: con la sesión de cada persona guardada, ¿sigue trabajando aquí, con ese PIN y con qué permisos? Lo que cambie vale para la siguiente
     * vez que no haya internet; a quien está adentro no se le toca (a quien dan de baja le rechaza el SERVIDOR, como siempre: sacarla a media venta
     * dejaba su efectivo sin subir).
     *
     * @return si quedó lo de todas; si no, se vuelve a preguntar en el siguiente latido. Lo que llegó por la sesión de antes (acaba de checar) no quedó.
     */
    private suspend fun preguntarPorLasGuardadas(venueId: String): Boolean {
        var quedaronTodas = true
        for (persona in personas.todas(venueId)) {
            val sesion = persona.entrada.accessToken
            val turno = personas.turno()
            val rechazos = permissionsRepository.rechazosDe(venueId, persona.entrada.staffId)
            val respuesta = try {
                apiDeFondo.getStaffPermissions("Bearer $sesion", "1")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return false
            }
            val deHoy = respuesta.body()?.takeIf { it.success }?.data
            when {
                deHoy != null -> if (personas.confirmar(sesion, deHoy.pinVersion, deHoy.permissions, deHoy.role, turno)) {
                    permissionsRepository.bajoOtraLista(venueId, persona.entrada.staffId, rechazos)
                } else {
                    quedaronTodas = false
                }
                respuesta.code() == 401 || respuesta.code() == 403 -> personas.olvidar(sesion)
                else -> return false
            }
        }
        return quedaronTodas
    }

    @Volatile private var proximaVueltaDelTicket = Long.MIN_VALUE
    @Volatile private var proximaVueltaDePersonas = Long.MIN_VALUE
    private val bajandoPorElLatido = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Fetch venue details and cache for receipt/header printing.
     * Does not block login on failure. Lo llaman el PIN (normal, maestro y checador) e Inicio al abrir y al volver la red (D50).
     *
     * D50: sólo escribe si la respuesta es del negocio pedido y la terminal SIGUE en él: un GET en vuelo puede llegar después de
     * que el latido borró la activación o de que se activó otro negocio (Codex mac r4 #1 del encargo 1df453). Si la terminal
     * cambiara entre esta comprobación y la escritura, los datos fiscales llevan su negocio adentro y ningún ticket de otro
     * negocio los acepta (`SecureStorage.leerDatosFiscales`).
     *
     * Codex r1 #3 y r2 #5 (D50): Inicio, la red que vuelve y el PIN pueden pedirlo a la vez. Un refresco que, al llegar, ve que
     * ya empezó otro más nuevo no escribe, y la comprobación y la escritura van juntas bajo el candado: queda el estado del refresco
     * más nuevo, nunca uno atrasado encima de él (si el más nuevo falla, queda lo de antes y la vuelta siguiente del latido lo trae).
     *
     * @return si quedaron guardados (o conservados) los datos de [venueId], o si quedó viejo o incompleto (lo trae la vuelta siguiente del latido, `alLatido`).
     */
    suspend fun refrescarDatosDelNegocio(venueId: String, enSegundoPlano: Boolean = false): RefrescoDelNegocio {
        val turno = turnoDelRefresco.incrementAndGet()
        try {
            val response = if (enSegundoPlano) apiDeFondo.getVenueDetails(venueId, "1") else apiService.getVenueDetails(venueId, null)
            val venue = response.body()
            if (!response.isSuccessful || venue == null) {
                Timber.w("⚠️ Failed to fetch venue details (HTTP ${response.code()})")
                // Codex r2 #7: sin permiso (403), o sin sesión (401 con la sesión ya borrada por el autenticador), volver a
                // intentar no lo arregla. Codex r3: un 401 con la sesión viva es una renovación del token que falló de paso
                // (500 o sin red): ése sí se reintenta.
                val sinRemedio = response.code() == 403 || (response.code() == 401 && secureStorage.getToken() == null)
                return if (sinRemedio) RefrescoDelNegocio.NO_REINTENTAR else RefrescoDelNegocio.REINTENTAR
            }
            val atrasada = synchronized(turnoDelRefresco) {
                val negocioDeLaTerminal = secureStorage.getVenueId()
                if (venue.id != venueId || negocioDeLaTerminal != venueId) {
                    Timber.w("⚠️ Datos del negocio $venueId descartados: respuesta de ${venue.id}, terminal en $negocioDeLaTerminal")
                    return RefrescoDelNegocio.REINTENTAR
                }
                // hz:41d22374:D2 (Codex r4 #2 y r8 #5): cada parte del ticket tiene su turno: la escribe sólo una respuesta que
                // EMPEZÓ después de la que la escribió. Así una respuesta atrasada nunca pisa un dato más nuevo, aunque el más nuevo
                // haya llegado sin la otra parte; y si uno más nuevo falló o llegó sin un bloque (Codex r5 #4 y r6 #1), la respuesta
                // buena del PIN o del Inicio sí guarda lo que trae.
                val masNuevaQueLoGuardado = turno > turnoNegocio
                if (masNuevaQueLoGuardado) {
                    turnoNegocio = turno
                    secureStorage.saveVenueName(venue.name)
                    secureStorage.saveVenueLogo(venueId, venue.logo)
                    logoDelTicket.bajarAparte(venue.logo) // hz:23711749:D1: no espera a la red
                    secureStorage.saveVenueAddress(venue.address)
                    secureStorage.saveVenueCity(venue.city)
                    secureStorage.saveVenueState(venue.state)
                    secureStorage.saveVenueZipCode(venue.zipCode)
                }
                val delServidor = venue.receiptInfo != null
                val fiscal = datosFiscalesDeLaRespuesta(venue, secureStorage.datosFiscalesDelTicket(venueId).delEmisor)
                val textosDelPie = TextosDelPie.deLaRespuesta(venue.receiptLayout)
                // El respaldo de D50 (las columnas del negocio, sólo sin emisor guardado) no gana el turno del SERVIDOR: el emisor
                // que llegue después, aunque haya empezado antes, lo pisa (Codex r6 #1). Pero un respaldo atrasado nunca pisa lo
                // guardado por una respuesta más nueva, sea emisor o respaldo (Codex r9 #4 y r10 #3: borraba un RFC recién puesto).
                val fiscalNuevo = fiscal != null && turno > turnoFiscal && (delServidor || turno > turnoRespaldo)
                if (fiscalNuevo) {
                    secureStorage.guardarDatosFiscales(venueId, fiscal!!)
                    if (delServidor) turnoFiscal = turno else turnoRespaldo = turno
                } else if (fiscal == null) {
                    Timber.w("⚠️ El servidor no mandó el encabezado del ticket: se conserva el emisor guardado de $venueId")
                }
                // hz:41d22374:D2: los textos del pie (política de cambios…). Sin diseño en la respuesta se conservan los de antes.
                val pieNuevo = textosDelPie != null && turno > turnoPie
                if (pieNuevo) {
                    secureStorage.guardarTextosDelPie(venueId, textosDelPie!!)
                    turnoPie = turno
                } else if (textosDelPie == null) {
                    Timber.w("⚠️ El servidor no mandó el diseño del ticket: se conservan los textos del pie guardados de $venueId")
                }
                !masNuevaQueLoGuardado && !fiscalNuevo && !pieNuevo
            }
            if (atrasada) {
                Timber.d("Datos del negocio $venueId: ya se guardó un refresco más nuevo, éste no escribe")
                return RefrescoDelNegocio.REINTENTAR
            }
            Timber.d("✅ Venue details cached for receipts: ${venue.id}")
            // Codex r2 #4: sin `receiptInfo` lo guardado puede ser viejo o las columnas de siempre: la vuelta siguiente del latido lo vuelve a pedir.
            // D2: lo mismo sin `receiptLayout` (producción lo manda desde el diseñador de tickets; si falta, falló al armarlo).
            val completo = venue.receiptInfo != null && TextosDelPie.deLaRespuesta(venue.receiptLayout) != null
            return if (completo) RefrescoDelNegocio.LISTO else RefrescoDelNegocio.REINTENTAR
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.w(e, "⚠️ Failed to fetch venue details")
            return RefrescoDelNegocio.REINTENTAR
        }
    }

    /** D50 (Codex r1 #3): el turno del último refresco que empezó. */
    private val turnoDelRefresco = java.util.concurrent.atomic.AtomicLong()

    /** hz:41d22374:D2 (Codex r4 #2 y r8 #5): el turno del último refresco que guardó cada parte; sólo bajo `turnoDelRefresco`. */
    private var turnoNegocio = 0L
    private var turnoFiscal = 0L
    private var turnoRespaldo = 0L
    private var turnoPie = 0L

    /**
     * hz:47a60776:D2: vuelve a pedir la sesión de quien ya está adentro, con el PIN que tecleó al entrar. Trae su firma del checador (la que falta en
     * una sesión de antes de actualizar la app) y su puesto de hoy. Nunca cambia de persona ni de sucursal: si ese PIN ya es de alguien más, no guarda nada.
     *
     * @return falla con [ApiException] si no se supo (sin red, el SERVIDOR no contestó); con otra excepción, si el SERVIDOR dijo que no.
     */
    suspend fun comprobarMiPin(): kotlin.Result<Unit> {
        val sesion = secureStorage.getRefreshToken()
        val venueId = secureStorage.getVenueId()
        val staffId = secureStorage.getStaffId()
        val pin = secureStorage.getStaffPin()
        val serialNumber = secureStorage.getSerialNumber()
        if (venueId == null || pin == null || serialNumber == null) return kotlin.Result.failure(Exception("Sal y vuelve a entrar con tu PIN."))
        val yaNoEsSuyo = kotlin.Result.failure<Unit>(Exception("Tu PIN ya cambió. Sal y vuelve a entrar con el nuevo."))
        return try {
            val response = apiService.loginWithPin(venueId, PinLoginRequest(pin = pin, serialNumber = serialNumber).toDto())
            val nueva = response.body()?.toDomain()
            // Lo que contesta aquí vale también para la próxima vez que no haya internet (hz:5930cb52:D1).
            if (staffId != null && (response.code() == 404 || (nueva != null && nueva.staffId != staffId))) personas.olvidarA(venueId, staffId)
            when {
                response.isSuccessful && nueva != null -> {
                    if (nueva.staffId != staffId || nueva.venueId != venueId) return yaNoEsSuyo
                    // Si salió mientras tanto, esta respuesta no la vuelve a meter.
                    if (!siSigueLaSesion(sesion) { saveSession(nueva) }) return kotlin.Result.failure(deOtraSesion().exception)
                    response.body()?.let(personas::renovar)
                    kotlin.Result.success(Unit)
                }
                response.code() == 404 -> yaNoEsSuyo
                response.code() in 400..499 && response.code() != 429 -> {
                    val motivo = runCatching { JSONObject(response.errorBody()?.string().orEmpty()).optString("message") }.getOrNull()
                    kotlin.Result.failure(Exception(motivo?.takeIf { it.isNotBlank() } ?: "Sal y vuelve a entrar con tu PIN."))
                }
                else -> kotlin.Result.failure(ApiException.HttpError(response.code(), "comprobarMiPin"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "❌ PIN verification failed")
            kotlin.Result.failure(if (e is java.io.IOException) ApiException.NetworkError(e) else ApiException.Unknown(e))
        }
    }

    /**
     * Logout
     *
     * Clears all session data from SecureStorage.
     * Does NOT call backend (backend invalidates token automatically).
     *
     * Flow:
     * 1. Clear SecureStorage
     * 2. Clear permissions cache
     * 3. Navigate to login screen
     * 4. Stop heartbeat worker
     */
    fun logout() {
        Timber.d("🚪 Logging out")
        synchronized(sesionLock) { secureStorage.clearSession() }

        // 🔐 Clear permissions cache
        permissionsRepository.clearCache()

        // Las funciones no se borran (hz:5930cb52:D1): son del negocio, cada entrada con internet las baja, y sin ellas quien entre sin internet
        // vería otra bienvenida. Al cambiar de sucursal las quita `saveVenueId`.

        // 🛡️ Drop the venue/staff/role custom keys so post-logout errors aren't
        // misattributed to the previous user.
        com.jaac.avoqado_tpv.core.observability.CrashlyticsContext.clearSessionContext()

        Timber.d("✅ Session cleared")
    }

    /**
     * Check if user is authenticated
     *
     * Validates session by checking if access token exists.
     * Does NOT validate token expiration (backend handles this).
     *
     * @return true if session token exists
     */
    fun isAuthenticated(): Boolean {
        return secureStorage.isAuthenticated()
    }

    /**
     * Get current venue ID
     *
     * Returns the venue ID from secure storage.
     * Used for tenant isolation in all API calls.
     *
     * @return Venue ID or null if not authenticated
     */
    fun getVenueId(): String? {
        return secureStorage.getVenueId()
    }

    /**
     * Get current venue slug
     *
     * 📸 Used for Firebase Storage path organization:
     * Path: venues/{venueSlug}/verifications/{date}/{filename}.jpg
     *
     * @return Venue slug or null if not set (e.g., "avoqado-full")
     */
    fun getVenueSlug(): String? {
        return secureStorage.getVenueSlug()
    }

    /**
     * Get current staff ID
     *
     * @return Staff ID or null if not authenticated
     */
    fun getStaffId(): String? {
        return secureStorage.getStaffId()
    }

    /**
     * Get current staff name
     *
     * Used for UI display (e.g., "Hola, Juan Pérez")
     *
     * @return Staff display name or null if not authenticated
     */
    fun getStaffName(): String? {
        return secureStorage.getStaffName()
    }

    /**
     * Get current staff role
     *
     * 🔐 Used for refund authorization checks:
     * - Only SUPERADMIN, OWNER, ADMIN can process refunds
     *
     * @return StaffRole enum or null if not authenticated
     */
    fun getRole(): StaffRole? {
        return secureStorage.getRole()
    }

    /**
     * Check if staff has specific permission
     *
     * @param permission Permission code (e.g., "orders:create", "payments:record")
     * @return true if permission exists
     */
    fun hasPermission(permission: String): Boolean {
        return secureStorage.hasPermission(permission)
    }

    /**
     * Check if loyalty program is active for current venue
     *
     * Toast/Square pattern: If false, hide loyalty-related UI elements
     * (loyalty points in customer chips, customer search results, etc.)
     *
     * @return true if loyalty program is enabled for venue
     */
    fun isLoyaltyActive(): Boolean {
        return secureStorage.isLoyaltyActive()
    }

    /**
     * Check if current session is a Master TOTP login
     *
     * 🔐 Master sessions bypass venue-specific rules:
     * - Clock-in/out requirements (not an actual shift)
     * - Checkout/session timeouts
     * - Other venue-specific restrictions
     *
     * Used for emergency support access where SUPERADMIN needs
     * unrestricted access to diagnose issues.
     *
     * @return true if this is a master TOTP login session
     */
    fun isMasterSession(): Boolean {
        return secureStorage.isMasterLogin()
    }

    /**
     * Refresh access token using refresh token
     *
     * Extends session duration without requiring PIN re-entry.
     * Follows Square POS pattern for silent token renewal.
     *
     * Flow:
     * 1. Get refresh token from SecureStorage
     * 2. Call refresh endpoint with refresh token
     * 3. Receive new access token (and optionally new refresh token)
     * 4. Save new tokens to SecureStorage
     * 5. Return success
     *
     * **When to Call:**
     * - When access token expires (AuthInterceptor detects 401)
     * - Proactively before token expires (background refresh)
     *
     * **Error Handling:**
     * - Dead session (`ApiException.sesionMuertaAlRenovar`) → clears the session: force re-login with PIN.
     *   That is HTTP 401/403 from the server, or no refresh token / venue ID on the device (a LOCAL
     *   ValidationError: it can never refresh, and no network is involved).
     * - Anything else (network error, timeout, 5xx) → KEEPS the session. The PIN login needs the
     *   network, so clearing it here would leave an offline cashier unable to sell.
     *
     * @return Result with new auth data or error
     */
    suspend fun refreshAccessToken(): Result<RefreshTokenResponse> =
        try {
            refreshAccessToken(secureStorage.getRefreshToken())
        } catch (e: Exception) {
            Timber.w(e, "❌ Token refresh failed")
            Result.Error(ApiException.NetworkError(e))
        }

    /**
     * D19: renueva ESA sesión (la que el autenticador comprobó en la petición que regresó con 401), no la que haya en la
     * terminal cuando llega aquí: si en medio tocaron «Cambiar usuario», la de quien entró no se renueva por una petición ajena.
     */
    suspend fun refreshAccessToken(refreshToken: String?): Result<RefreshTokenResponse> {
        return try {
            Timber.d("🔄 Refreshing access token")

            // Sin refresh token o sin venue no hay nada que renovar: sesión muerta (error local, sin red).
            refreshToken
                ?: return sessionDead(null, ApiException.ValidationError("No refresh token available. Please login again."))

            val venueId = secureStorage.getVenueId()
                ?: return sessionDead(refreshToken, ApiException.ValidationError("No venue ID found. Please login again."))

            // Call refresh endpoint
            val request = com.jaac.avoqado_tpv.features.authentication.domain.models.RefreshTokenRequest(refreshToken).toDto()
            val response = apiService.refreshToken(venueId, request)

            if (response.isSuccessful && response.body() != null) {
                val refreshDto = response.body()!!
                val refreshResponse = refreshDto.toDomain()

                // Save new access token (D19: sólo si sigue la sesión que pidió renovar)
                if (!siSigueLaSesion(refreshToken) { secureStorage.saveToken(refreshResponse.accessToken) }) return deOtraSesion()
                // Note: Backend may optionally return new refresh token
                // If backend returns new refresh token, it would be in AuthResponseDto (not RefreshTokenResponseDto)

                Timber.d("✅ Access token refreshed successfully")
                Result.Success(refreshResponse)
            } else {
                Timber.w("⚠️ Token refresh failed: HTTP ${response.code()}")
                val errorMessage = when (response.code()) {
                    401 -> "Refresh token expired. Please login again."
                    403 -> "Refresh token invalid. Please login again."
                    else -> "Failed to refresh token."
                }

                // Sólo un 401/403 explícito es "sesión muerta" (force re-login). Un 5xx u otro código
                // conserva la sesión: sin red el cajero no puede volver a entrar con PIN.
                val error = ApiException.HttpError(response.code(), errorMessage)
                // D19: se borra sólo la sesión que pidió renovar; si ya entró otra, no se toca y no se avisa expiración.
                if (error.sesionMuertaAlRenovar && !siSigueLaSesion(refreshToken) { secureStorage.clearSession() }) return deOtraSesion()

                Result.Error(error)
            }
        } catch (e: Exception) {
            Timber.w(e, "❌ Token refresh failed")
            Result.Error(ApiException.NetworkError(e))
        }
    }

    /**
     * Error local que deja la sesión sin remedio (sin refresh token / venue): se borra y se devuelve el error. D19 (Codex r1
     * #4): sólo si sigue esa sesión; si en medio entró otra cajera, no se toca la suya ni se la manda al PIN.
     */
    private fun sessionDead(refreshToken: String?, error: ApiException): Result.Error {
        if (!siSigueLaSesion(refreshToken) { secureStorage.clearSession() }) return deOtraSesion()
        return Result.Error(error)
    }
}
