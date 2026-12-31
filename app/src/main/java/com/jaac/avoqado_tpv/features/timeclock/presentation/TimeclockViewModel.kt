package com.jaac.avoqado_tpv.features.timeclock.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.location.LocationService
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.timeclock.data.Checada
import com.jaac.avoqado_tpv.features.timeclock.data.ColaDeChecadas
import com.jaac.avoqado_tpv.features.timeclock.data.laHora
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import com.jaac.avoqado_tpv.features.timeclock.data.local.SALIDA
import com.jaac.avoqado_tpv.features.timeclock.data.queCierra
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject

/** Con fotos se comprueba el puesto antes de empezar; si el SERVIDOR no contesta en este rato, se sigue con el que sabe la terminal. */
private const val TOPE_DEL_PUESTO_MS = 5_000L

/** Sin señal tarda hasta esto. Se busca con la checada ya guardada, así que no detiene a nadie. */
private const val TOPE_UBICACION_MS = 45_000L

/**
 * La entrada o la salida que la persona pidió en Inicio (hz:47a60776:D2). Sin fotos, ese toque ya es la confirmación: se guarda en la terminal al
 * nacer, sin preguntarle nada al SERVIDOR antes, y [ColaDeChecadas] la manda. Con fotos, la confirmación es la última; antes se puede cancelar.
 */
@HiltViewModel
class TimeclockViewModel @Inject constructor(
    private val cola: ColaDeChecadas,
    private val authRepository: AuthRepository,
    private val secureStorage: SecureStorage,
    private val locationService: LocationService,
    private val tpvSettingsRepository: TpvSettingsRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val esSalida = savedStateHandle.get<String>("accion") == SALIDA

    /** El turno que cierra la salida: el que la persona vio en Inicio, nunca otro que se lea después. */
    private val turno = savedStateHandle.get<String>("turno").orEmpty()
    private val suChecada = if (esSalida) "tu salida" else "tu entrada"

    /** Una por pantalla: reintentar no hace otra. */
    private val llave = UUID.randomUUID().toString()

    private val _state = MutableStateFlow<TimeclockState>(TimeclockState.Processing(REGISTRANDO))
    val state: StateFlow<TimeclockState> = _state.asStateFlow()

    private val porTomar = ArrayDeque<PhotoType>()
    private val tomadas = mutableMapOf<PhotoType, String>()
    private var motivoSinFoto: String? = null

    init {
        empezar()
    }

    fun retry() {
        if ((_state.value as? TimeclockState.Error)?.sePuedeReintentar == true) empezar()
    }

    private fun empezar() {
        _state.value = TimeclockState.Processing(REGISTRANDO)
        soltarFotos()
        val ajustes = tpvSettingsRepository.getCurrentSettings()
        porTomar.clear()
        if (esSalida) {
            if (ajustes.requireDepositPhoto) porTomar += PhotoType.DEPOSIT_VOUCHER
            if (ajustes.requireClockOutPhoto) porTomar += PhotoType.CLOCK_OUT_SELFIE
        } else {
            if (ajustes.requireClockInPhoto) porTomar += PhotoType.CLOCK_IN_SELFIE
            if (ajustes.requireFacadePhoto) porTomar += PhotoType.FACADE
        }
        viewModelScope.launch { if (puedeChecar()) siguiente() }
    }

    /**
     * Sin su firma nada de lo que se guarde aquí se podría mandar, así que hay que pedirla. Y con fotos, el puesto decide quién las omite: se pone al
     * día, pero si nadie contesta no detiene a la persona.
     */
    private suspend fun puedeChecar(): Boolean {
        val conFirma = secureStorage.getFirmaChecador() != null
        if (conFirma && porTomar.isEmpty()) return true
        val respuesta =
            if (conFirma) withTimeoutOrNull(TOPE_DEL_PUESTO_MS) { authRepository.comprobarMiPin() } ?: return true
            else authRepository.comprobarMiPin()
        val error = respuesta.exceptionOrNull() ?: return true
        if (error !is ApiException) { // el SERVIDOR dijo que no
            _state.value = TimeclockState.Error("No se registró $suChecada. ${error.message}", sePuedeReintentar = false)
            return false
        }
        if (conFirma) return true
        val motivo = if (error is ApiException.NetworkError) "No hubo conexión" else "Avoqado no contestó"
        _state.value = TimeclockState.Error("No se registró $suChecada. $motivo, y esta terminal necesita internet la primera vez que checas en ella.")
        return false
    }

    private fun siguiente() {
        val foto = porTomar.removeFirstOrNull() ?: return guardar()
        val puedeOmitir = authRepository.getRole() in listOf(StaffRole.ADMIN, StaffRole.OWNER, StaffRole.SUPERADMIN)
        _state.value = TimeclockState.RequiresPhoto(nombre(), puedeOmitir, foto)
    }

    private fun guardar() {
        val firma = secureStorage.getFirmaChecador()
        val venueId = secureStorage.getVenueId()
        val staffId = secureStorage.getStaffId()
        if (firma == null || venueId == null || staffId == null) {
            _state.value = TimeclockState.Error("No se registró $suChecada. Sal y vuelve a entrar con tu PIN.", sePuedeReintentar = false)
            return
        }
        val fila = ChecadaPendienteEntity(
            llave = llave, venueId = venueId, venueSlug = secureStorage.getVenueSlug(), staffId = staffId,
            tipo = if (esSalida) SALIDA else ENTRADA, firma = firma,
            fotoPersona = tomadas[PhotoType.CLOCK_IN_SELFIE] ?: tomadas[PhotoType.CLOCK_OUT_SELFIE],
            fotoLugar = tomadas[PhotoType.FACADE] ?: tomadas[PhotoType.DEPOSIT_VOUCHER],
            motivoSinFoto = motivoSinFoto,
        ).let { if (esSalida) it.queCierra(turno) else it }
        val ajustes = tpvSettingsRepository.getCurrentSettings()
        val conUbicacion = if (esSalida) ajustes.requireDepositPhoto else ajustes.requireClockInPhoto
        val ahora = LocalDateTime.now(VenueTimeZone.get(secureStorage))
        _state.value = TimeclockState.Processing(REGISTRANDO)
        viewModelScope.launch {
            _state.value = try {
                val buscar = suspend { locationService.getCurrentLocation(timeoutMs = TOPE_UBICACION_MS) }
                when (val como = cola.checar(fila, buscar.takeIf { conUbicacion })) {
                    is Checada.Registrada -> TimeclockState.Terminado
                    is Checada.Guardada -> TimeclockState.Resultado(
                        "${if (esSalida) "Salida" else "Entrada"} guardada a ${ahora.laHora()}",
                        if (como.sinRed) "Sin conexión: se manda sola." else "Falta que Avoqado la reciba: se manda sola.",
                    )
                    is Checada.ConAviso -> TimeclockState.Resultado(como.aviso.texto, aviso = como.aviso.llave)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "❌ [TIMECLOCK] La checada no se pudo guardar en la terminal")
                TimeclockState.Error("No se pudo guardar $suChecada en esta terminal. Inténtalo otra vez o avísale a tu gerente.")
            }
        }
    }

    fun startPhotoCapture() {
        val pedida = _state.value as? TimeclockState.RequiresPhoto ?: return // ya la canceló u omitió: esa foto no sería de nada
        _state.value = TimeclockState.CapturingPhoto(pedida.photoType)
    }

    fun onPhotoCaptured(localPath: String) {
        val camara = _state.value as? TimeclockState.CapturingPhoto // cerró la cámara mientras se guardaba: esa foto ya no cuenta
        if (camara == null) borrar(localPath) else _state.value = TimeclockState.PhotoPreview(nombre(), localPath, camara.photoType)
    }

    fun confirmPhoto() {
        val foto = _state.value as? TimeclockState.PhotoPreview ?: return
        tomadas[foto.photoType] = foto.localPath
        siguiente()
    }

    fun retakePhoto() {
        val foto = _state.value as? TimeclockState.PhotoPreview ?: return
        borrar(foto.localPath)
        _state.value = TimeclockState.CapturingPhoto(foto.photoType)
    }

    /** Sólo ADMIN, OWNER o SUPERADMIN. */
    fun skipPhoto() {
        if ((_state.value as? TimeclockState.RequiresPhoto)?.canSkip == true) siguiente()
    }

    /** Only the voucher is skippable — checkout selfie remains mandatory. */
    fun skipCheckoutWithReason(reason: CheckoutSkipReason) {
        if ((_state.value as? TimeclockState.RequiresPhoto)?.photoType != PhotoType.DEPOSIT_VOUCHER) return
        motivoSinFoto = reason.displayName
        siguiente()
    }

    /** Todavía no se guarda nada: no quedó ninguna checada. */
    fun cancelPhotoCapture() {
        when (_state.value) {
            is TimeclockState.RequiresPhoto, is TimeclockState.CapturingPhoto, is TimeclockState.PhotoPreview -> _state.value = TimeclockState.Terminado
            else -> {}
        }
    }

    /** «Listo»: ya leyó cómo quedó. */
    fun listo() {
        val leido = _state.value as? TimeclockState.Resultado ?: return
        leido.aviso?.let(cola::quitar)
        _state.value = TimeclockState.Terminado
    }

    override fun onCleared() = soltarFotos()

    /** Las que sí se usaron ya las movió la fila a su carpeta: aquí sólo quedan las de una checada que no se hizo. */
    private fun soltarFotos() {
        (_state.value as? TimeclockState.PhotoPreview)?.let { borrar(it.localPath) }
        tomadas.values.forEach(::borrar)
        tomadas.clear()
        motivoSinFoto = null
    }

    private fun borrar(ruta: String) {
        File(ruta).delete()
    }

    private fun nombre() = secureStorage.getStaffName() ?: "Empleado"

    private companion object {
        const val REGISTRANDO = "Registrando…"
    }
}
