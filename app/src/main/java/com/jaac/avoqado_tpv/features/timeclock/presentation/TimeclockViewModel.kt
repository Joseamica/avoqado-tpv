package com.jaac.avoqado_tpv.features.timeclock.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.dao.recordar
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.location.LocationResult
import com.jaac.avoqado_tpv.core.location.LocationService
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@HiltViewModel
class TimeclockViewModel @Inject constructor(
    private val timeEntryRepository: TimeEntryRepository,
    private val cachedTimeEntryDao: CachedTimeEntryDao,
    private val authRepository: AuthRepository,
    private val secureStorage: SecureStorage,
    private val verificationUploadManager: VerificationUploadManager,
    private val locationService: LocationService,
    private val tpvSettingsRepository: TpvSettingsRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val venueId: String = savedStateHandle.get<String>("venueId") ?: ""
    private val pin: String = savedStateHandle.get<String>("pin") ?: ""
    private val autoAction: String = savedStateHandle.get<String>("autoAction") ?: ""

    private val _state = MutableStateFlow<TimeclockState>(TimeclockState.Loading)
    val state: StateFlow<TimeclockState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<TimeclockEvent>()
    val events: SharedFlow<TimeclockEvent> = _events.asSharedFlow()

    /** True while auto-action hasn't fired yet (screen shows overlay instead of PulseContent) */
    private var autoActionTriggered = false
    val hasAutoAction: Boolean get() = autoAction.isNotEmpty()
    val isAutoActionPending: Boolean get() = hasAutoAction && !autoActionTriggered

    // Store staff info after verification
    private var currentStaffId: String? = null
    private var currentStaffName: String? = null

    /** Lo último que contestó el SERVIDOR: lo que se ve detrás de «Registrando…», y tras un registro bueno si falla la lectura que sigue. */
    var ultimaLectura: TimeclockState.Ready? = null
        private set

    /** Se mandó y no se pudo preguntar cómo quedó: «Reintentar» hace esa misma pregunta, por ese mismo turno. */
    private var preguntaPendiente: (suspend () -> Unit)? = null

    // Photo queue state — supports multi-step photo capture
    private var photoQueue: MutableList<PhotoType> = mutableListOf()
    private var currentPhotoType: PhotoType? = null
    private var isClockOutFlow: Boolean = false

    // Pending photo URLs collected during the queue
    private var pendingClockInPhotoUrl: String? = null
    private var pendingFacadePhotoUrl: String? = null
    private var pendingDepositPhotoUrl: String? = null
    private var pendingClockOutSelfieUrl: String? = null
    private var pendingSkipReason: String? = null

    init {
        if (venueId.isNotEmpty() && pin.isNotEmpty()) {
            verifyPinAndLoadStatus()
        } else {
            _state.value = TimeclockState.Error("Datos de sesión inválidos")
        }
    }

    /**
     * Verify PIN by attempting login (without saving tokens)
     * Then load the current timeclock status for this staff member
     */
    private fun verifyPinAndLoadStatus() {
        viewModelScope.launch {
            _state.value = TimeclockState.Loading

            try {
                // Step 1: Verify PIN using auth endpoint
                val authResult = authRepository.verifyPinOnly(venueId, pin)

                authResult.fold(
                    onSuccess = { staffInfo ->
                        currentStaffId = staffInfo.id
                        currentStaffName = staffInfo.name
                        Timber.i("✅ PIN verified for staff: ${staffInfo.name}")

                        // Step 2: Load current timeclock status
                        loadTimeclockStatus(staffInfo.id, staffInfo.name)
                    },
                    onFailure = { error ->
                        Timber.e(error, "❌ PIN verification failed")
                        // Sin red o con el SERVIDOR caído no se sabe si el PIN es bueno: se ofrece reintentar.
                        _state.value = if (error is ApiException) TimeclockState.Error(noSePudoLeer(error))
                        else TimeclockState.InvalidPin(error.message ?: "PIN incorrecto")
                    }
                )
            } catch (e: Exception) {
                Timber.e(e, "❌ Error verifying PIN")
                _state.value = TimeclockState.Error(noSePudoLeer(e))
            }
        }
    }

    /**
     * Load current timeclock status for the verified staff member
     * @param siFalla lo que el SERVIDOR acaba de confirmar, tras un registro bueno. Sin eso no se enseña ningún estado: el último puede ser viejo.
     */
    private suspend fun loadTimeclockStatus(staffId: String, staffName: String, siFalla: TimeclockState.Ready? = null) {
        val lectura = leer(staffId, staffName)
        val ready = lectura.getOrNull()?.also { cachedTimeEntryDao.recordar(venueId, staffId, it.currentEntry) } ?: siFalla
        if (ready == null) {
            _state.value = TimeclockState.Error(noSePudoLeer(lectura.exceptionOrNull()))
            return
        }
        _state.value = ready
        maybeAutoTrigger(ready.currentEntry)
    }

    /**
     * Las checadas de hoy. Una falla quiere decir «no se sabe», nunca «no tiene entrada».
     * @param turno el que se quiso cerrar. Ya cerrado sólo sale si la ventana lo cubre, y «hoy» no cubre el que empezó ayer (un bar) ni el
     *   que empezó después de las 6 p. m. (el SERVIDOR lee estas fechas en UTC): se pide desde su día y sin final.
     */
    private suspend fun leer(staffId: String, staffName: String, turno: TimeEntry? = null): Result<TimeclockState.Ready> {
        return try {
            // Get TpvSettings to check if clock-in is required for login
            val settings = tpvSettingsRepository.getCurrentSettings()
            val requireClockInToLogin = settings.requireClockInToLogin
            Timber.d("⏱️ [TIMECLOCK] requireClockInToLogin: $requireClockInToLogin")

            // Get today's date range for filtering (venue timezone)
            val today = LocalDate.now(VenueTimeZone.get(secureStorage))
            val desde = turno?.clockInTime?.toLocalDate()?.minusDays(1) ?: today // un día de margen por la zona horaria
            val startDate = desde.atStartOfDay().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            val endDate = today.plusDays(1).atStartOfDay().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)

            // Fetch time entries for this staff member today
            timeEntryRepository.getTimeEntries(
                venueId = venueId,
                staffId = staffId,
                startDate = startDate,
                endDate = endDate.takeIf { turno == null },
                limit = 10
            ).map { entries ->
                // Calculate total hours worked today
                val totalHours = entries
                    .filter { it.status == TimeEntryStatus.CLOCKED_OUT && (turno == null || it.clockInTime.toLocalDate() == today) }
                    .mapNotNull { it.totalHours }
                    .fold(BigDecimal.ZERO) { acc, hours -> acc + hours }

                TimeclockState.Ready(
                    staffId = staffId,
                    staffName = staffName,
                    currentEntry = entries.firstOrNull { it.isClockedIn },
                    recentEntries = entries,
                    totalHoursToday = totalHours,
                    requireClockInToLogin = requireClockInToLogin
                ).also { ultimaLectura = it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ Error loading timeclock status")
            Result.failure(e)
        }
    }

    /** El SERVIDOR ya contestó que sí: es lo que se enseña, aquí y en Inicio, si falla la lectura que sigue. */
    private suspend fun recordar(entry: TimeEntry) {
        val abierta = entry.takeIf { it.isClockedIn }
        ultimaLectura = ultimaLectura?.copy(currentEntry = abierta)
        cachedTimeEntryDao.recordar(venueId, entry.staffId, abierta)
    }

    /**
     * No quedó, o no se sabe. Se le pregunta otra vez al SERVIDOR, que es quien sabe:
     * - ya está como lo pidió (se perdió la respuesta, o lo hizo en otro aparato): sigue como un registro normal;
     * - no se pudo preguntar: no se enseña ningún estado, porque el último puede ser viejo; «Reintentar» vuelve a preguntar;
     * - sigue como antes: lo lee en la pantalla. «No se registró» sólo si el SERVIDOR dijo que no: sin respuesta, la primera puede estar
     *   guardándose todavía aunque aquí no se vea.
     */
    private suspend fun trasUnFallo(
        staffId: String,
        staffName: String,
        que: String,
        error: Throwable,
        siQuedo: (TimeclockState.Ready) -> TimeclockEvent?
    ) {
        val turno = ultimaLectura?.currentEntry
        val ahora = withTimeoutOrNull(TOPE_RELECTURA_MS) { leer(staffId, staffName, turno).getOrNull() }
        if (ahora == null) {
            preguntaPendiente = { trasUnFallo(staffId, staffName, que, error, siQuedo) }
            _state.value = TimeclockState.Error(
                "No se pudo confirmar $que. ${motivo(error)}\n\nToca «Reintentar» para ver si quedó. Si te tienes que ir, avísale a tu gerente."
            )
            return
        }
        cachedTimeEntryDao.recordar(venueId, staffId, ahora.currentEntry) // fuera del tope: guardar lento no tira la respuesta
        val evento = siQuedo(ahora)
        _state.value = ahora.copy(
            aviso = when {
                evento != null -> null
                rechazo(error) != null -> AvisoDelChecador("No se registró $que", motivo(error))
                else -> AvisoDelChecador(
                    "No se pudo confirmar $que",
                    if (turno != null && ahora.currentEntry == null) "${motivo(error)} Tu turno ya está cerrado: avísale a tu gerente para que revise tu hora de salida."
                    else "${motivo(error)} Inténtalo otra vez. Si ya quedó, no se repite. Si te tienes que ir, avísale a tu gerente."
                )
            }
        )
        evento?.let { _events.emit(it) }
    }

    /** Un 4xx es un «no» del SERVIDOR, con su porqué. Sin respuesta o con un 5xx no se sabe si quedó. */
    private fun rechazo(error: Throwable?) = (error as? ApiException.HttpError)?.takeIf { it.code in 400..499 }?.userMessage

    private fun motivo(error: Throwable?): String = rechazo(error)
        ?: if (error is ApiException.NetworkError) "No hubo conexión." else "Avoqado no contestó."

    /** Todavía no se manda nada: ni la entrada ni la salida que se pidió desde Inicio, si sigue pendiente. */
    private fun noSePudoLeer(error: Throwable?): String = when (autoAction.takeUnless { autoActionTriggered }) {
        "clockIn" -> "No se registró tu entrada."
        "clockOut" -> "No se registró tu salida."
        else -> "No se pudo leer tu asistencia."
    } + " " + motivo(error)

    /**
     * Auto-trigger clock-in or clock-out if autoAction is set.
     * Only fires once — after error recovery the user sees PulseContent for manual retry.
     */
    private suspend fun maybeAutoTrigger(activeEntry: TimeEntry?) {
        if (autoAction.isEmpty() || autoActionTriggered) return
        autoActionTriggered = true

        val status = activeEntry?.status

        when (autoAction) {
            "clockIn" -> {
                if (status == null || status == TimeEntryStatus.CLOCKED_OUT) {
                    Timber.d("⏱️ [AUTO] Auto-triggering clockIn")
                    clockIn()
                } else {
                    Timber.d("⏱️ [AUTO] Already clocked in — skipping auto clockIn")
                    _events.emit(TimeclockEvent.AutoActionSkipped)
                }
            }
            "clockOut" -> {
                // También en descanso, como el botón «SALIDA»: el SERVIDOR termina el descanso y registra la salida.
                if (activeEntry != null) {
                    Timber.d("⏱️ [AUTO] Auto-triggering clockOut")
                    clockOut()
                } else {
                    Timber.d("⏱️ [AUTO] Not clocked in — nothing to clock out")
                    _state.value = ultimaLectura?.copy(
                        aviso = AvisoDelChecador(
                            "No tienes una entrada abierta",
                            "No se registró ninguna salida. Si no la marcaste tú, avísale a tu gerente."
                        )
                    ) ?: return
                }
            }
            else -> {
                Timber.w("⏱️ [AUTO] Unknown autoAction: $autoAction")
                _events.emit(TimeclockEvent.AutoActionSkipped)
            }
        }
    }

    /**
     * Clock in the current staff member.
     *
     * **Multi-Step Photo Queue Flow:**
     * 1. Build queue of required photos based on TpvSettings
     * 2. If requireClockInPhoto → add CLOCK_IN_SELFIE
     * 3. If requireFacadePhoto → add FACADE
     * 4. Process queue one photo at a time, then perform clock-in with all URLs
     */
    fun clockIn() {
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return
        if (_state.value !is TimeclockState.Ready) return // segundo toque: ya va una
        _state.value = TimeclockState.Processing("Registrando entrada...")

        viewModelScope.launch {
            val settings = tpvSettingsRepository.getCurrentSettings()

            Timber.d("⏱️ [CLOCK-IN] TpvSettings check:")
            Timber.d("   - requireClockInPhoto: ${settings.requireClockInPhoto}")
            Timber.d("   - requireFacadePhoto: ${settings.requireFacadePhoto}")

            // Build photo queue
            isClockOutFlow = false
            photoQueue.clear()
            pendingClockInPhotoUrl = null
            pendingFacadePhotoUrl = null

            if (settings.requireClockInPhoto) {
                photoQueue.add(PhotoType.CLOCK_IN_SELFIE)
            }
            if (settings.requireFacadePhoto) {
                photoQueue.add(PhotoType.FACADE)
            }

            Timber.d("⏱️ [CLOCK-IN] Photo queue: $photoQueue")
            processNextPhotoOrProceed()
        }
    }

    /**
     * Clock out the current staff member.
     *
     * **Photo Queue Flow for Clock-Out:**
     * 1. If requireDepositPhoto → add DEPOSIT_VOUCHER (no selfie at clock-out)
     * 2. Process queue, then perform clock-out with deposit photo URL
     */
    fun clockOut() {
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return
        if (_state.value !is TimeclockState.Ready) return // segundo toque: ya va una
        _state.value = TimeclockState.Processing("Registrando salida...") // antes de consultar la configuración, que puede tardar

        viewModelScope.launch {
            // Field report 2026-05-05: stale cache caused promoters to skip the
            // photo flow on shifts that ran longer than the app's foreground
            // session. Refresh from backend before reading so a freshly-toggled
            // requireClockOutPhoto/requireDepositPhoto in the dashboard gets
            // honored on the very next clock-out (not after the next login).
            // Falls back to cached value on network error (offline-first).
            val serial = secureStorage.getSerialNumber()
            if (!serial.isNullOrBlank()) {
                tpvSettingsRepository.refreshFromTerminalConfig(serial)
            }
            val settings = tpvSettingsRepository.getCurrentSettings()

            Timber.d("⏱️ [CLOCK-OUT] TpvSettings check:")
            Timber.d("   - requireDepositPhoto: ${settings.requireDepositPhoto}")
            Timber.d("   - requireClockOutPhoto: ${settings.requireClockOutPhoto}")

            // Build photo queue for clock-out — both flags are independent
            // (field report 2026-05-05: previously only requireDepositPhoto
            // triggered the queue, so requireClockOutPhoto was silently
            // ignored even when the venue config had it enabled):
            //   1. Deposit voucher    — when requireDepositPhoto = true
            //   2. Clock-out selfie   — when requireClockOutPhoto = true
            isClockOutFlow = true
            photoQueue.clear()
            pendingDepositPhotoUrl = null
            pendingClockOutSelfieUrl = null

            if (settings.requireDepositPhoto) {
                photoQueue.add(PhotoType.DEPOSIT_VOUCHER)
            }
            if (settings.requireClockOutPhoto) {
                photoQueue.add(PhotoType.CLOCK_OUT_SELFIE)
            }

            Timber.d("⏱️ [CLOCK-OUT] Photo queue: $photoQueue")
            processNextPhotoOrProceed()
        }
    }

    /**
     * Process the next photo in the queue, or proceed with clock-in/out if queue is empty.
     */
    private suspend fun processNextPhotoOrProceed() {
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return

        if (photoQueue.isEmpty()) {
            // All photos captured (or none required) — proceed
            if (isClockOutFlow) {
                performClockOut(staffId, staffName, pendingDepositPhotoUrl, pendingSkipReason)
            } else {
                performClockIn(staffId, staffName, pendingClockInPhotoUrl, pendingFacadePhotoUrl)
            }
            return
        }

        // Pop next photo type from queue
        val nextPhotoType = photoQueue.removeAt(0)
        currentPhotoType = nextPhotoType

        // Check if current user can skip
        val currentRole = authRepository.getRole()
        val canSkip = currentRole in listOf(
            StaffRole.ADMIN,
            StaffRole.OWNER,
            StaffRole.SUPERADMIN
        )

        Timber.d("⏱️ Next photo: $nextPhotoType | canSkip=$canSkip | role=$currentRole")
        _state.value = TimeclockState.RequiresPhoto(
            staffId = staffId,
            staffName = staffName,
            canSkip = canSkip,
            isClockOut = isClockOutFlow,
            photoType = nextPhotoType
        )
    }

    /**
     * Start camera capture for the current photo in the queue.
     * Called when user clicks "Take Photo" button.
     */
    fun startPhotoCapture() {
        if (_state.value !is TimeclockState.RequiresPhoto) return // ya la canceló u omitió: esa foto no sería de nada
        val staffId = currentStaffId ?: return
        Timber.d("📸 Starting photo capture for staff: $staffId | type: $currentPhotoType")
        _state.value = TimeclockState.CapturingPhoto(staffId)
    }

    /**
     * Handle captured photo from camera.
     * Shows preview for confirmation before uploading.
     *
     * @param localPath Local file path of the captured photo
     */
    fun onPhotoCaptured(localPath: String) {
        if (_state.value !is TimeclockState.CapturingPhoto) return // cerró la cámara mientras se guardaba: esa foto ya no cuenta
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return
        val photoType = currentPhotoType ?: PhotoType.CLOCK_IN_SELFIE

        Timber.d("📸 Photo captured for $photoType, showing preview: $localPath")

        // Show photo preview for confirmation
        _state.value = TimeclockState.PhotoPreview(
            staffId = staffId,
            staffName = staffName,
            localPath = localPath,
            isClockOut = isClockOutFlow,
            photoType = photoType
        )
    }

    /**
     * Confirm the captured photo and proceed with upload.
     * After successful upload, saves URL to the correct pending field based on currentPhotoType,
     * then continues processing the queue.
     */
    fun confirmPhoto() {
        val previewState = _state.value as? TimeclockState.PhotoPreview ?: return
        val localPath = previewState.localPath
        val staffId = previewState.staffId
        val staffName = previewState.staffName
        val photoType = previewState.photoType

        viewModelScope.launch {
            Timber.d("📸 Photo confirmed for $photoType, starting upload: $localPath")
            _state.value = TimeclockState.UploadingPhoto(localPath, 0f)

            // Get venue slug for Firebase Storage path
            val venueSlug = authRepository.getVenueSlug()
            if (venueSlug == null) {
                Timber.w("⚠️ Venue slug not available, using venueId as fallback for storage path")
            }
            val storagePath = venueSlug ?: authRepository.getVenueId() ?: "unknown-venue"
            val timestamp = System.currentTimeMillis()

            // Ya con el aviso en pantalla, un avance tardío no lo tapa.
            val avance: (Float) -> Unit = { p ->
                _state.update { if (it is TimeclockState.UploadingPhoto) TimeclockState.UploadingPhoto(localPath, p) else it }
            }

            // Use appropriate upload method based on photo type
            // Sin internet Firebase reintenta hasta 10 minutos: con este tope la persona se entera.
            val uploadResult = withTimeoutOrNull(TOPE_FOTO_MS) { when (photoType) {
                PhotoType.CLOCK_IN_SELFIE -> verificationUploadManager.uploadClockInPhoto(
                    localPath = localPath,
                    venueSlug = storagePath,
                    staffId = staffId,
                    timestamp = timestamp,
                    onProgress = avance
                )
                PhotoType.FACADE -> verificationUploadManager.uploadFacadePhoto(
                    localPath = localPath,
                    venueSlug = storagePath,
                    staffId = staffId,
                    timestamp = timestamp,
                    onProgress = avance
                )
                PhotoType.DEPOSIT_VOUCHER -> verificationUploadManager.uploadDepositPhoto(
                    localPath = localPath,
                    venueSlug = storagePath,
                    staffId = staffId,
                    timestamp = timestamp,
                    onProgress = avance
                )
                PhotoType.CLOCK_OUT_SELFIE -> verificationUploadManager.uploadClockInPhoto(
                    localPath = localPath,
                    venueSlug = storagePath,
                    staffId = staffId,
                    timestamp = timestamp,
                    onProgress = avance
                )
            } } ?: Result.failure(IOException("La foto no subió en ${TOPE_FOTO_MS / 1000} s"))

            uploadResult.fold(
                onSuccess = { downloadUrl ->
                    Timber.i("📸 $photoType photo uploaded: $downloadUrl")

                    // Clean up local file after successful upload (storage optimization for PAX devices)
                    try {
                        java.io.File(localPath).delete()
                        Timber.d("📸 Cleaned up local photo file")
                    } catch (e: Exception) {
                        Timber.w(e, "📸 Failed to clean up local photo file")
                    }

                    // Save URL to the correct pending field
                    when (photoType) {
                        PhotoType.CLOCK_IN_SELFIE -> pendingClockInPhotoUrl = downloadUrl
                        PhotoType.FACADE -> pendingFacadePhotoUrl = downloadUrl
                        PhotoType.DEPOSIT_VOUCHER -> pendingDepositPhotoUrl = downloadUrl
                        PhotoType.CLOCK_OUT_SELFIE -> pendingClockOutSelfieUrl = downloadUrl
                    }

                    // Continue processing the queue
                    processNextPhotoOrProceed()
                },
                onFailure = { error ->
                    Timber.e(error, "📸 Failed to upload $photoType photo")
                    // Go back to RequiresPhoto state so user can retry
                    val canSkip = authRepository.getRole() in listOf(
                        StaffRole.ADMIN,
                        StaffRole.OWNER,
                        StaffRole.SUPERADMIN
                    )
                    _state.value = TimeclockState.RequiresPhoto(
                        staffId, staffName, canSkip, isClockOutFlow, photoType,
                        AvisoDelChecador(
                            "No se pudo subir la foto",
                            "Tu ${if (isClockOutFlow) "salida" else "entrada"} todavía no se registra. Revisa el internet y toma la foto otra vez."
                        )
                    )
                }
            )
        }
    }

    /**
     * Retake the photo - go back to camera preview.
     * Called when user clicks "Volver a tomar" on the preview screen.
     */
    fun retakePhoto() {
        val previewState = _state.value as? TimeclockState.PhotoPreview ?: return

        // Clean up the current photo file
        try {
            java.io.File(previewState.localPath).delete()
            Timber.d("📸 Cleaned up rejected photo file")
        } catch (e: Exception) {
            Timber.w(e, "📸 Failed to clean up photo file")
        }

        // Go back to camera
        Timber.d("📸 Retaking photo for staff: ${previewState.staffId}")
        _state.value = TimeclockState.CapturingPhoto(previewState.staffId)
    }

    /**
     * Skip photo verification (only for ADMIN/OWNER/SUPERADMIN).
     * Skips the current photo in the queue and continues processing.
     */
    fun skipPhoto() {
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return

        if (_state.value !is TimeclockState.RequiresPhoto) return // segundo toque: se saltaría también la siguiente foto
        _state.value = TimeclockState.Loading

        Timber.d("⏱️ Skipping $currentPhotoType photo verification (admin override)")

        viewModelScope.launch {
            // Don't save URL for skipped photo — proceed to next in queue
            processNextPhotoOrProceed()
        }
    }

    /**
     * Skip the current photo (voucher) with a reason, then continue to next in queue.
     * Only the voucher is skippable — checkout selfie remains mandatory.
     */
    fun skipCheckoutWithReason(reason: CheckoutSkipReason) {
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return

        if ((_state.value as? TimeclockState.RequiresPhoto)?.photoType != PhotoType.DEPOSIT_VOUCHER) return // segundo toque: la selfie no se omite
        _state.value = TimeclockState.Loading

        Timber.d("⏱️ Skipping $currentPhotoType with reason: ${reason.name} | remaining queue=${photoQueue.size}")

        // Store the skip reason for the clock-out call
        pendingSkipReason = reason.displayName
        pendingDepositPhotoUrl = null

        viewModelScope.launch {
            // Continue to next photo in queue (checkout selfie) instead of skipping everything
            processNextPhotoOrProceed()
        }
    }

    /**
     * Cancel photo capture and go back to Ready state.
     * Clears the entire photo queue and all pending URLs.
     */
    fun cancelPhotoCapture() {
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return

        // Ya confirmada, la foto se está subiendo: cancelar entonces volvía ENTRADA esa salida al terminar.
        when (_state.value) {
            is TimeclockState.RequiresPhoto, is TimeclockState.CapturingPhoto, is TimeclockState.PhotoPreview -> {}
            else -> return
        }

        Timber.d("⏱️ Photo capture cancelled | type=$currentPhotoType | isClockOut=$isClockOutFlow")

        // Clear all photo state
        photoQueue.clear()
        currentPhotoType = null
        pendingClockInPhotoUrl = null
        pendingFacadePhotoUrl = null
        pendingDepositPhotoUrl = null
        pendingClockOutSelfieUrl = null
        pendingSkipReason = null
        isClockOutFlow = false
        _state.value = TimeclockState.Loading // mientras se relee, la foto cancelada ya no se puede confirmar

        viewModelScope.launch {
            loadTimeclockStatus(staffId, staffName)
        }
    }

    /**
     * Perform the actual clock-in API call.
     *
     * **GPS Logic:** GPS is automatically captured when photo is required.
     * No separate GPS toggle - if photo enabled, GPS is captured with it.
     *
     * @param staffId Staff member ID
     * @param staffName Staff member name (for reloading status)
     * @param photoUrl Optional Firebase Storage URL of clock-in selfie
     * @param facadePhotoUrl Optional Firebase Storage URL of facade photo
     */
    private suspend fun performClockIn(
        staffId: String,
        staffName: String,
        photoUrl: String?,
        facadePhotoUrl: String?
    ) {
        _state.value = TimeclockState.Processing("Registrando entrada...")

        // GPS is automatically captured when photo is required (no separate toggle)
        val settings = tpvSettingsRepository.getCurrentSettings()
        val captureGps = settings.requireClockInPhoto

        // Capture GPS if photo verification is enabled
        var location: LocationResult? = null
        if (captureGps) {
            Timber.d("📍 GPS auto-capture for clock-in (photo enabled)...")

            // GPS COLD START STRATEGY
            // PAX devices need 30-60 seconds for first GPS fix (no Google Play Services)
            // Cold start = no recent fix = must download satellite almanac data
            try {
                kotlinx.coroutines.withTimeout(45000) {
                    location = locationService.getCurrentLocation(timeoutMs = 45000)
                }
            } catch (e: Exception) {
                Timber.w("📍 GPS capture timed out (45s), proceeding without location")
            }

            if (location != null) {
                Timber.d("📍 GPS captured: ${location?.latitude}, ${location?.longitude}")
            }
        }

        val result = timeEntryRepository.clockIn(
            venueId = venueId,
            staffId = staffId,
            pin = pin,
            checkInPhotoUrl = photoUrl,
            clockInLatitude = location?.latitude,
            clockInLongitude = location?.longitude,
            clockInAccuracy = location?.accuracy,
            facadePhotoUrl = facadePhotoUrl
        )

        result.fold(
            onSuccess = { entry ->
                Timber.i("✅ Clock in successful | hasPhoto=${photoUrl != null} | hasFacade=${facadePhotoUrl != null} | hasGps=${location != null}")
                clearPhotoState()
                recordar(entry)
                _events.emit(TimeclockEvent.ClockInSuccess(entry))
                loadTimeclockStatus(staffId, staffName, siFalla = ultimaLectura)
            },
            onFailure = { error ->
                Timber.e(error, "❌ Clock in failed")
                clearPhotoState()
                trasUnFallo(staffId, staffName, "tu entrada", error) { it.currentEntry?.let(TimeclockEvent::ClockInSuccess) }
            }
        )
    }

    /**
     * Perform the actual clock-out API call.
     *
     * @param staffId Staff member ID
     * @param staffName Staff member name (for reloading status)
     * @param depositPhotoUrl Optional Firebase Storage URL of deposit voucher photo
     */
    private suspend fun performClockOut(
        staffId: String,
        staffName: String,
        depositPhotoUrl: String?,
        skipReason: String? = null
    ) {
        _state.value = TimeclockState.Processing("Registrando salida...")

        // GPS is automatically captured when deposit photo is required
        val settings = tpvSettingsRepository.getCurrentSettings()
        val captureGps = settings.requireDepositPhoto

        // Capture GPS if any photo verification is enabled
        var location: LocationResult? = null
        if (captureGps) {
            Timber.d("📍 GPS auto-capture for clock-out (photo enabled)...")

            // GPS COLD START STRATEGY
            // PAX devices need 30-60 seconds for first GPS fix (no Google Play Services)
            // Cold start = no recent fix = must download satellite almanac data
            try {
                kotlinx.coroutines.withTimeout(45000) {
                    location = locationService.getCurrentLocation(timeoutMs = 45000)
                }
            } catch (e: Exception) {
                Timber.w("📍 GPS capture timed out (45s), proceeding without location")
            }

            if (location != null) {
                Timber.d("📍 GPS captured: ${location?.latitude}, ${location?.longitude}")
            }
        }

        val turno = ultimaLectura?.currentEntry?.id
        val result = timeEntryRepository.clockOut(
            venueId = venueId,
            staffId = staffId,
            pin = pin,
            checkOutPhotoUrl = pendingClockOutSelfieUrl,
            clockOutLatitude = location?.latitude,
            clockOutLongitude = location?.longitude,
            clockOutAccuracy = location?.accuracy,
            depositPhotoUrl = depositPhotoUrl,
            skipReason = skipReason
        )

        result.fold(
            onSuccess = { entry ->
                Timber.i("✅ Clock out successful, hours: ${entry.totalHours} | hasDeposit=${depositPhotoUrl != null} | hasGps=${location != null}")
                clearPhotoState()
                recordar(entry)
                _events.emit(TimeclockEvent.ClockOutSuccess(entry, entry.totalHours))
                loadTimeclockStatus(staffId, staffName, siFalla = ultimaLectura)
            },
            onFailure = { error ->
                Timber.e(error, "❌ Clock out failed")
                clearPhotoState()
                // A una salida, el SERVIDOR sólo contesta 400 si ya no hay entrada abierta: que Inicio no la reviva si no puede preguntar.
                if ((error as? ApiException.HttpError)?.code == 400) cachedTimeEntryDao.recordar(venueId, staffId, null)
                // La que cerró el sistema («salida olvidada») no es esta salida: el SERVIDOR explica qué pasó.
                trasUnFallo(staffId, staffName, "tu salida", error) { ahora ->
                    ahora.recentEntries.firstOrNull { it.id == turno && it.status == TimeEntryStatus.CLOCKED_OUT && !it.autoClockOut }
                        ?.let { TimeclockEvent.ClockOutSuccess(it, it.totalHours) }
                }
            }
        )
    }

    /** Clear all photo queue state after clock-in/out completes or fails */
    private fun clearPhotoState() {
        photoQueue.clear()
        currentPhotoType = null
        pendingClockInPhotoUrl = null
        pendingFacadePhotoUrl = null
        pendingDepositPhotoUrl = null
        pendingClockOutSelfieUrl = null
        pendingSkipReason = null
        isClockOutFlow = false
    }

    /**
     * Start a break
     */
    fun startBreak() {
        val currentState = _state.value as? TimeclockState.Ready ?: return
        val timeEntryId = currentState.currentEntry?.id ?: return
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return

        viewModelScope.launch {
            _state.value = TimeclockState.Processing("Iniciando descanso...")

            val result = timeEntryRepository.startBreak(timeEntryId)

            result.fold(
                onSuccess = { entry ->
                    Timber.i("✅ Break started")
                    recordar(entry)
                    _events.emit(TimeclockEvent.BreakStarted(entry))
                    loadTimeclockStatus(staffId, staffName, siFalla = ultimaLectura)
                },
                onFailure = { error ->
                    Timber.e(error, "❌ Start break failed")
                    trasUnFallo(staffId, staffName, "tu descanso", error) { null }
                }
            )
        }
    }

    /**
     * End a break
     */
    fun endBreak() {
        val currentState = _state.value as? TimeclockState.Ready ?: return
        val timeEntryId = currentState.currentEntry?.id ?: return
        val staffId = currentStaffId ?: return
        val staffName = currentStaffName ?: return

        viewModelScope.launch {
            _state.value = TimeclockState.Processing("Finalizando descanso...")

            val result = timeEntryRepository.endBreak(timeEntryId)

            result.fold(
                onSuccess = { entry ->
                    Timber.i("✅ Break ended")
                    recordar(entry)
                    _events.emit(TimeclockEvent.BreakEnded(entry))
                    loadTimeclockStatus(staffId, staffName, siFalla = ultimaLectura)
                },
                onFailure = { error ->
                    Timber.e(error, "❌ End break failed")
                    trasUnFallo(staffId, staffName, "el fin de tu descanso", error) { null }
                }
            )
        }
    }

    /**
     * Navigate to login (Done button)
     */
    fun navigateToLogin() {
        viewModelScope.launch {
            _events.emit(TimeclockEvent.NavigateToLogin)
        }
    }

    /**
     * Retry loading after error
     */
    fun retry() {
        if (_state.value !is TimeclockState.Error) return // segundo toque: ya va una
        _state.value = TimeclockState.Loading
        val pregunta = preguntaPendiente ?: return verifyPinAndLoadStatus()
        preguntaPendiente = null
        viewModelScope.launch { pregunta() }
    }

    private companion object {
        /** Tras un fallo sólo se confirma: con el SERVIDOR colgado no se suman otros 25 s de espera. */
        const val TOPE_RELECTURA_MS = 5_000L
        const val TOPE_FOTO_MS = 60_000L
    }
}

/**
 * Staff info returned from PIN verification
 */
data class StaffInfo(
    val id: String,
    val name: String
)
