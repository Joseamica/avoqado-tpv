package com.jaac.avoqado_tpv.features.activation.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.domain.usecase.ActivateTerminalUseCase
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.RetiroDeTerminal
import com.jaac.avoqado_tpv.features.payment.domain.repository.MerchantRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Activation ViewModel
 *
 * Manages terminal activation state and business logic.
 * Follows Clean Architecture + MVVM pattern.
 *
 * **Responsibilities:**
 * - Execute activation use case
 * - Manage UI state (Idle, Loading, Error, Success)
 * - Provide device serial number to UI
 * - Handle navigation after successful activation
 *
 * **State Management:**
 * - Uses StateFlow for reactive UI updates
 * - Immutable state classes
 * - Single source of truth
 *
 * **Usage:**
 * ```kotlin
 * @Composable
 * fun ActivationScreenContainer(viewModel: ActivationViewModel = hiltViewModel()) {
 *     val state by viewModel.state.collectAsStateWithLifecycle()
 *
 *     LaunchedEffect(state) {
 *         if (state is ActivationState.Success) {
 *             navController.navigate(NavRoute.Login.route)
 *         }
 *     }
 *
 *     ActivationScreen(
 *         serialNumber = viewModel.serialNumber,
 *         onActivate = viewModel::activate,
 *         isLoading = state is ActivationState.Loading,
 *         errorMessage = (state as? ActivationState.Error)?.message
 *     )
 * }
 * ```
 */
@HiltViewModel
class ActivationViewModel @Inject constructor(
    private val activateTerminalUseCase: ActivateTerminalUseCase,
    private val deviceInfoManager: DeviceInfoManager,
    private val terminalConfigRepository: TerminalConfigRepository,
    private val merchantRepository: MerchantRepository,
    private val retiroDeTerminal: RetiroDeTerminal,
    private val connectionStateManager: ConnectionStateManager,
) : ViewModel() {

    // ========== State ==========

    private val _state = MutableStateFlow<ActivationState>(ActivationState.Idle)
    val state: StateFlow<ActivationState> = _state.asStateFlow()

    /** hz:4c6cc82a:D12 y D18: qué pasa con esta terminal si Avoqado la retiró, o la activó en otra sucursal y no se puede pasar; null si no. */
    private val _avisoDeRetirada = MutableStateFlow<String?>(null)
    val avisoDeRetirada: StateFlow<String?> = _avisoDeRetirada.asStateFlow()

    /**
     * hz:44e1b3e6:D1: el lector y las cuentas de cobro que este proceso cargó son los del negocio que la retiró. Al reactivarla, la app se
     * vuelve a abrir y carga los del nuevo, como en la activación a distancia (`CommandExecutor`).
     */
    var hayQueReabrir = retiroDeTerminal.estaRetirada()
        private set

    init {
        viewModelScope.launch { _avisoDeRetirada.compareAndSet(null, retiroDeTerminal.avisoAlAbrir()) }
    }

    /**
     * Device serial number (format: AVQD-{androidId})
     * Read-only property for UI
     */
    val serialNumber: String = deviceInfoManager.getSerialNumber()

    // ========== Actions ==========

    /**
     * Activate terminal with activation code
     *
     * Flow:
     * 1. Validate code length (6 characters)
     * 2. Set Loading state
     * 3. Execute use case
     * 4. Handle result:
     *    - Success → Navigate to Login
     *    - Error → Show error message + retry
     *
     * @param activationCode 6-character alphanumeric code
     */
    fun activate(activationCode: String) {
        // Validate input
        if (activationCode.length != 6) {
            _state.value = ActivationState.Error(
                message = "El código debe tener exactamente 6 caracteres"
            )
            return
        }

        if (!activationCode.matches(Regex("^[A-Z0-9]{6}$"))) {
            _state.value = ActivationState.Error(
                message = "El código solo debe contener letras y números"
            )
            return
        }

        // Execute activation
        viewModelScope.launch {
            _state.value = ActivationState.Loading
            Timber.d("Activating terminal with code: $activationCode")

            when (val result = activateTerminalUseCase(serialNumber, activationCode)) {
                is Result.Success -> {
                    Timber.i("✅ Terminal activated successfully: venueId=${result.data.venueId}")

                    if (result.data.esOtraSucursal) {
                        pasarse(result.data.venueId, result.data.venueName, aunqueGuardeAlgo = false)
                        return@launch
                    }

                    // CRITICAL: Fetch terminal config BEFORE allowing navigation to login
                    // This loads merchant accounts with proper CUIDs for payment recording
                    // Without this, payments will fail with 400 error (missing merchantAccountId)
                    // Note: State is already Loading from line 109, no need to set again
                    Timber.d("🔧 [Activation] Fetching terminal config...")

                    val configResult = fetchTerminalConfigAfterActivation()

                    if (configResult.isSuccess) {
                        _state.value = ActivationState.Success(
                            venueId = result.data.venueId,
                            venueName = result.data.venueName
                        )
                    } else {
                        // Config fetch failed - show error with retry option
                        // User cannot proceed until config is loaded (payments would fail)
                        Timber.e("❌ [Activation] Config fetch failed - blocking navigation")
                        _state.value = ActivationState.ConfigError(
                            venueId = result.data.venueId,
                            venueName = result.data.venueName,
                            message = "Terminal activada, pero no se pudo cargar la configuración.\n\n" +
                                    "Los pagos con tarjeta no funcionarán sin esta configuración.\n\n" +
                                    "Verifica tu conexión a internet e intenta nuevamente."
                        )
                    }
                }

                is Result.Error -> {
                    Timber.w("❌ Activation failed: ${result.exception.message}")
                    val errorMessage = mapErrorToUserMessage(result.exception)
                    _state.value = ActivationState.Error(message = errorMessage)
                }
            }
        }
    }

    /**
     * Reset state to Idle
     * Used when navigating back to activation screen after error
     */
    fun resetState() {
        _state.value = ActivationState.Idle
    }

    /** «Activar de todas formas», en el aviso de lo que guarda de la sucursal anterior. */
    fun activarDeTodasFormas() {
        val otra = _state.value as? ActivationState.OtraSucursal ?: return
        _state.value = ActivationState.Loading
        viewModelScope.launch { pasarse(otra.venueId, otra.venueName, aunqueGuardeAlgo = true) }
    }

    /** hz:ece191fe:D2: el código es de otra sucursal: se pasa y la app se vuelve a abrir, o antes dice qué guarda de la que recuerda. */
    private suspend fun pasarse(venueId: String, venueName: String, aunqueGuardeAlgo: Boolean) {
        hayQueReabrir = true
        _state.value = try {
            val aviso = retiroDeTerminal.pasarConCodigo(venueId, venueName, aunqueGuardeAlgo)
            _avisoDeRetirada.value = aviso // lo dice la ventana, y con «Ahora no», la pantalla
            if (aviso == null) ActivationState.Success(venueId, venueName) else ActivationState.OtraSucursal(venueId, venueName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ [Activation] No se pudo pasar a la otra sucursal")
            ActivationState.Error("No se pudo cambiar de sucursal. Intenta otra vez.")
        }
    }

    /**
     * Process QR code scanned from dashboard activation dialog
     *
     * Supports TWO QR data formats:
     *
     * **Simplified format (recommended - smaller QR, easier to scan):**
     * {
     *   "t": "a",           // type: "a" = avoqado_activation (shortened)
     *   "c": "A3F9K2"       // code: activation code
     * }
     *
     * **Legacy format (backward compatible):**
     * {
     *   "type": "avoqado_activation",
     *   "code": "A3F9K2",
     *   "venueId": "uuid",
     *   "venueName": "Venue Name",
     *   "serialNumber": "AVQD-...",
     *   "expiresAt": "2025-01-20T..."
     * }
     *
     * @param qrData Raw QR code data string
     */
    fun processQrActivation(qrData: String) {
        Timber.d("📱 [Activation] Processing QR data: $qrData")

        try {
            // Parse JSON
            val jsonObject = com.google.gson.JsonParser.parseString(qrData).asJsonObject

            // Validate type - support both "t":"a" (simplified) and "type":"avoqado_activation" (legacy)
            val typeShort = jsonObject.get("t")?.asString
            val typeLong = jsonObject.get("type")?.asString

            val isValidType = typeShort == "a" || typeLong == "avoqado_activation"
            if (!isValidType) {
                Timber.w("📱 [Activation] Invalid QR type: t=$typeShort, type=$typeLong")
                _state.value = ActivationState.Error(
                    message = "Código QR inválido. Escanea un código de activación de Avoqado."
                )
                return
            }

            // Extract activation code - support both "c" (simplified) and "code" (legacy)
            val activationCode = jsonObject.get("c")?.asString
                ?: jsonObject.get("code")?.asString
            if (activationCode.isNullOrBlank()) {
                Timber.w("📱 [Activation] QR missing activation code")
                _state.value = ActivationState.Error(
                    message = "El código QR no contiene un código de activación válido."
                )
                return
            }

            // Optional: Validate serial number matches (if present in QR - only in legacy format)
            val qrSerialNumber = jsonObject.get("serialNumber")?.asString
            if (!qrSerialNumber.isNullOrBlank() && qrSerialNumber != serialNumber) {
                Timber.w("📱 [Activation] Serial number mismatch: QR=$qrSerialNumber, Device=$serialNumber")
                _state.value = ActivationState.Error(
                    message = "Este código QR es para otro terminal.\n\n" +
                            "QR: $qrSerialNumber\n" +
                            "Este dispositivo: $serialNumber"
                )
                return
            }

            Timber.i("📱 [Activation] QR validated - activating with code: $activationCode")

            // Proceed with activation using extracted code
            activate(activationCode)

        } catch (e: com.google.gson.JsonSyntaxException) {
            Timber.e(e, "📱 [Activation] Failed to parse QR JSON")
            _state.value = ActivationState.Error(
                message = "El código QR no tiene el formato esperado. Intenta con la entrada manual."
            )
        } catch (e: Exception) {
            Timber.e(e, "📱 [Activation] Error processing QR")
            _state.value = ActivationState.Error(
                message = "Error al procesar el código QR: ${e.message}"
            )
        }
    }

    /**
     * Check if terminal is already activated on backend
     *
     * **Auto-Retry Pattern:**
     * This is called periodically (every 10 seconds) from the ActivationScreen
     * to detect when the server comes back online and the terminal is already activated.
     *
     * **Why needed:**
     * User may arrive at ActivationScreen because:
     * 1. Server was down when app checked activation status → Error fallback sent them here
     * 2. Terminal IS activated on backend, just couldn't reach it
     *
     * This auto-retry allows the user to automatically navigate to Login
     * when the server comes back and confirms activation, without needing to:
     * - Close and reopen the app
     * - Enter an activation code they don't have
     *
     * **Flow:**
     * 1. Check backend activation status
     * 2. If activated → Update state to AlreadyActivated (triggers navigation)
     * 3. If not activated or error → Do nothing (stay on screen)
     *
     * @return true if terminal is activated on backend, false otherwise
     */
    suspend fun checkAlreadyActivatedOnBackend(): Boolean {
        // Don't check if we're already in Loading or Success state
        val currentState = _state.value
        if (currentState is ActivationState.Loading || currentState is ActivationState.Success) return false
        // Falta su configuración: sólo sale de aquí con «Reintentar», si la retiraron (hz:44e1b3e6:D1) o si ya es de otra sucursal (hz:4c6cc82a:D18).
        val sinConfiguracion = currentState is ActivationState.ConfigError

        return try {
            val result = deviceInfoManager.checkActivationStatusWithBackend()
            if (_state.value != currentState) return false // metieron el código mientras contestaba: lo decide eso, o el siguiente intento
            when (result) {
                is Result.Success -> {
                    val status = result.data
                    // Aquí no hay latido: esta respuesta es la que quita la banda «Sin internet».
                    connectionStateManager.updateState(hasInternet = true, hasServer = true)
                    // hz:4c6cc82a:D18: recuerda otra sucursal y ningún PIN entraría; se pasa a ésta, o dice qué guarda todavía de la anterior.
                    val seMudo = deviceInfoManager.activadaEnOtraSucursal(status)
                    if (status.status == "RETIRED" || seMudo) {
                        hayQueReabrir = true // antes de borrar: si el disco falla a la mitad, el siguiente intento también la vuelve a abrir
                        if (sinConfiguracion) _state.compareAndSet(currentState, ActivationState.Idle) // quita el diálogo que tapa el aviso
                    }
                    // Y la ventana de la otra sucursal, si ya tampoco es de ésa: su botón la pasaría a la que no es.
                    if (currentState is ActivationState.OtraSucursal && (!status.isActivated || status.venueId != currentState.venueId)) {
                        _state.compareAndSet(currentState, ActivationState.Idle)
                    }
                    val aviso = when {
                        status.status == "RETIRED" -> retiroDeTerminal.aviso()
                        seMudo -> retiroDeTerminal.pasarA(requireNotNull(status.venueId), status.venueName)
                        else -> retiroDeTerminal.avisoSiGuarda()
                    }
                    _avisoDeRetirada.value = aviso
                    if (seMudo && aviso != null) return false
                    if (status.isActivated && (seMudo || !sinConfiguracion)) {
                        Timber.i("🔄 [Activation] Auto-retry detected terminal is already activated!")
                        Timber.d("   → venueId: ${status.venueId}")
                        Timber.d("   → venueName: ${status.venueName}")

                        // Update state to trigger navigation
                        _state.value = ActivationState.AlreadyActivated(
                            venueId = status.venueId ?: "",
                            venueName = status.venueName ?: ""
                        )
                        true
                    } else {
                        Timber.d("🔄 [Activation] Auto-retry: terminal not activated yet")
                        false
                    }
                }
                is Result.Error -> {
                    // Server still unreachable - silently ignore (we're already on this screen)
                    Timber.d("🔄 [Activation] Auto-retry: server unreachable (${result.exception?.message})")
                    // La que borraron de Avoqado contesta 404: ya subió sus cobros y seguiría diciendo «Está subiendo 1 cobro».
                    // Se cuenta otra vez también sin internet: lo último que guardaba pudo terminar de subir (hz:ece191fe:D2).
                    // Lo que ya se supo antes de perder la red (la portada, por ejemplo) también se dice.
                    val enOtra = deviceInfoManager.ultimoEstado?.takeIf { deviceInfoManager.activadaEnOtraSucursal(it) }
                    // Primero la otra sucursal (hz:ece191fe:D2): la retirada que ya reactivaron allá sigue marcada como retirada hasta que se pasa.
                    val ventana = currentState as? ActivationState.OtraSucursal // aceptó su código: ya es de ésa aunque no alcanzara a decirlo aquí
                    val deLaAnterior = if (ventana == null && enOtra == null) null else retiroDeTerminal.avisoDeLaAnterior(ventana?.venueName ?: enOtra?.venueName)
                    if (ventana != null && deLaAnterior == null) _state.compareAndSet(ventana, ActivationState.Idle) // ya no hay qué preguntar
                    _avisoDeRetirada.value = deLaAnterior ?: retiroDeTerminal.avisoAlAbrir()
                    false
                }
            }
        } catch (e: Exception) {
            Timber.d("🔄 [Activation] Auto-retry error: ${e.message}")
            false
        }
    }

    // ========== Private Methods ==========

    /**
     * Fetch terminal configuration immediately after successful activation
     *
     * **Why this is critical:**
     * - At app startup, terminal was NOT activated → config fetch was skipped
     * - MerchantRepository still has hardcoded fallback accounts
     * - Fallback accounts lack `merchantAccountId` (backend CUID)
     * - Without CUID, backend rejects payment recording with 400 error
     *
     * **What this does:**
     * 1. Fetch terminal config from backend (includes merchant accounts)
     * 2. Replace MerchantRepository fallback accounts with backend data
     * 3. Now merchant accounts have proper CUIDs for payment recording
     *
     * **Error handling:**
     * Returns Result to allow caller to handle success/failure appropriately.
     * Navigation to login is BLOCKED until config is loaded successfully.
     *
     * @return Result.success if config loaded, Result.failure otherwise
     */
    private suspend fun fetchTerminalConfigAfterActivation(): kotlin.Result<Unit> {
        Timber.d("🔧 [Activation] Fetching terminal config after successful activation...")

        // Note: terminalConfigRepository returns kotlin.Result, not our custom Result
        val configResult = terminalConfigRepository.fetchConfig(serialNumber)

        return configResult.fold(
            onSuccess = { (terminalInfo, merchantAccounts) ->
                Timber.i("✅ [Activation] Terminal config loaded successfully")
                Timber.d("   📋 Terminal: ${terminalInfo.brand} ${terminalInfo.model}")
                Timber.d("   🏢 Venue: ${terminalInfo.venueName}")
                Timber.i("   🏪 Merchant accounts: ${merchantAccounts.size}")
                merchantAccounts.forEach { merchant ->
                    Timber.d("      ✅ ${merchant.displayName} (id=${merchant.merchantAccountId}, serial=${merchant.serialNumber})")
                }

                // Replace fallback accounts with backend data (includes merchantAccountId CUIDs)
                merchantRepository.updateMerchants(merchantAccounts)

                kotlin.Result.success(Unit)
            },
            onFailure = { error ->
                Timber.e(error, "❌ [Activation] Failed to load terminal config")
                Timber.d("   ⚠️ User will see error with retry option")
                kotlin.Result.failure(error)
            }
        )
    }

    /**
     * Retry fetching terminal config after a failure
     *
     * Called when user taps "Reintentar" on ConfigError state.
     * Preserves venueId/venueName from previous successful activation.
     */
    fun retryConfigFetch() {
        val currentState = _state.value
        if (currentState !is ActivationState.ConfigError) {
            Timber.w("⚠️ [Activation] retryConfigFetch called in wrong state: $currentState")
            return
        }

        viewModelScope.launch {
            _state.value = ActivationState.Loading
            Timber.d("🔄 [Activation] Retrying config fetch...")

            val configResult = fetchTerminalConfigAfterActivation()

            if (configResult.isSuccess) {
                _state.value = ActivationState.Success(
                    venueId = currentState.venueId,
                    venueName = currentState.venueName
                )
            } else {
                // Still failed - show error again
                _state.value = currentState // Restore ConfigError state
            }
        }
    }

    /**
     * Map API exceptions to user-friendly error messages
     *
     * Backend error responses:
     * - 400: "Activation code expired" or "Terminal already activated"
     * - 401: "Invalid activation code. X attempts remaining" or "Terminal locked"
     * - 404: "Terminal not registered"
     */
    private fun mapErrorToUserMessage(exception: ApiException): String {
        return when (exception) {
            is ApiException.HttpError -> {
                when (exception.code) {
                    400 -> {
                        when {
                            exception.errorMessage.contains("expired", ignoreCase = true) ->
                                "Código de activación expirado. Solicita uno nuevo desde el dashboard."

                            exception.errorMessage.contains("already activated", ignoreCase = true) ->
                                "Este terminal ya está activado."

                            else -> exception.errorMessage
                        }
                    }

                    401 -> {
                        when {
                            exception.errorMessage.contains("locked", ignoreCase = true) ->
                                "Terminal bloqueada por demasiados intentos fallidos. Contacta soporte."

                            exception.errorMessage.contains("intento", ignoreCase = true) ->
                                exception.errorMessage // Already has "X intento(s) restantes"

                            else -> "Código de activación incorrecto. Verifica e intenta nuevamente."
                        }
                    }

                    404 -> "Terminal no registrada. Contacta al administrador."

                    else -> exception.userMessage
                }
            }

            is ApiException.NetworkError ->
                "Error de conexión. Verifica tu internet e intenta nuevamente."

            is ApiException.SessionExpired ->
                "Sesión expirada. Por favor inicia sesión nuevamente."

            is ApiException.PermissionDenied ->
                "No tienes permisos para realizar esta acción."

            is ApiException.ParseError ->
                "Error al procesar respuesta del servidor."

            is ApiException.Unknown ->
                "Error desconocido. Por favor intenta nuevamente."

            is ApiException.ValidationError ->
                exception.userMessage
        }
    }
}

/**
 * Activation UI State
 *
 * Sealed class representing all possible states of activation screen
 */
sealed class ActivationState {
    /**
     * Idle state - Waiting for user input
     */
    data object Idle : ActivationState()

    /**
     * Loading state - Activation in progress
     */
    data object Loading : ActivationState()

    /**
     * Error state - Activation failed
     * @param message User-friendly error message
     */
    data class Error(val message: String) : ActivationState()

    /**
     * Success state - Terminal activated successfully
     * @param venueId Venue UUID (stored in SecureStorage)
     * @param venueName Human-readable venue name
     */
    data class Success(
        val venueId: String,
        val venueName: String
    ) : ActivationState()

    /**
     * hz:ece191fe:D2: el código es de otra sucursal y la terminal guarda algo de la que recuerda sin registrar o sin revisar. Todavía no se pasa.
     * Qué guarda lo dice `avisoDeRetirada`, que se cuenta otra vez en cada consulta: una copia aquí se quedaba vieja.
     */
    data class OtraSucursal(val venueId: String, val venueName: String) : ActivationState()

    /**
     * Config error state - Terminal activated but config fetch failed
     *
     * Terminal IS activated (stored in SecureStorage), but merchant accounts
     * with backend CUIDs couldn't be loaded. Payments will fail without this.
     *
     * User must retry config fetch before proceeding to login.
     *
     * @param venueId Venue UUID (from successful activation)
     * @param venueName Human-readable venue name
     * @param message User-friendly error message with retry instructions
     */
    data class ConfigError(
        val venueId: String,
        val venueName: String,
        val message: String
    ) : ActivationState()

    /**
     * Already activated state - Backend confirmed terminal is already activated
     *
     * This state is triggered by the auto-retry mechanism when the backend
     * becomes reachable and confirms the terminal is already activated.
     *
     * This handles the case where:
     * 1. Server was down when app started
     * 2. App sent user to Activation screen as fallback
     * 3. Server came back online
     * 4. Auto-retry detected terminal is already activated
     * 5. Navigate to Login without requiring activation code
     *
     * @param venueId Venue UUID (from backend status response)
     * @param venueName Human-readable venue name
     */
    data class AlreadyActivated(
        val venueId: String,
        val venueName: String
    ) : ActivationState()
}
