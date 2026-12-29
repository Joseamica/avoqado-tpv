package com.jaac.avoqado_tpv.features.timeclock.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.firebase.VerificationUploadManager
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDateTime

/** hz:4c6cc82a:D17 — si la entrada o la salida no quedó, la terminal lo dice y no cambia el estado de la persona. */
@OptIn(ExperimentalCoroutinesApi::class)
class TimeclockViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val sinRed = ApiException.NetworkError(IOException("Unable to resolve host"))
    private val dentro = checada(TimeEntryStatus.CLOCKED_IN)
    private val fuera = checada(TimeEntryStatus.CLOCKED_OUT)

    private val eventos = mutableListOf<TimeclockEvent>()
    private val auth = mockk<AuthRepository>(relaxed = true)
    private val fotos = mockk<VerificationUploadManager>(relaxed = true)
    private var ajustes = TpvSettings.DEFAULT.copy(
        requireClockInPhoto = false, requireFacadePhoto = false, requireDepositPhoto = false, requireClockOutPhoto = false,
    )
    private val reloj = RelojDeMentira()

    // ───────────── La salida no quedó ─────────────

    @Test
    fun `salida rechazada — dice por qué con las palabras del SERVIDOR y sigue trabajando`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok(dentro)))
        reloj.salida = { Result.failure(ApiException.HttpError(429, "x", "Demasiados PIN equivocados. Vuelve en 3 horas.")) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        val listo = vm.state.value as TimeclockState.Ready
        assertThat(listo.currentEntry).isEqualTo(dentro)
        assertThat(listo.aviso?.titulo).isEqualTo("No se registró tu salida")
        assertThat(listo.aviso?.detalle).isEqualTo("Demasiados PIN equivocados. Vuelve en 3 horas.")
        assertThat(eventos).isEmpty()
    }

    @Test
    fun `P1 salida sin internet y sin poder releer — no enseña ningún estado, y Reintentar vuelve a preguntar`() = prueba {
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed), Result.failure(sinRed), ok(dentro)))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir(autoAction = "clockOut")
        // El último estado puede ser viejo: no se enseña ninguno.
        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se pudo confirmar tu salida. No hubo conexión.")

        vm.retry() // sigue sin poder preguntar: la petición sí se mandó, no se afirma que no quedó
        advanceUntilIdle()
        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se pudo confirmar tu salida.")

        vm.retry()
        advanceUntilIdle()
        assertThat((vm.state.value as TimeclockState.Ready).currentEntry).isEqualTo(dentro)
        assertThat(reloj.salidas).isEqualTo(1) // Reintentar pregunta; no manda otra salida sola
    }

    @Test
    fun `P1 sin respuesta y la relectura la ve abierta — puede estar guardándose todavía, no se afirma que no quedó`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok(dentro)))
        reloj.salida = { Result.failure(ApiException.HttpError(503, "x")) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        val aviso = (vm.state.value as TimeclockState.Ready).aviso
        assertThat(aviso?.titulo).isEqualTo("No se pudo confirmar tu salida")
        assertThat(aviso?.detalle).startsWith("Avoqado no contestó.")
    }

    @Test
    fun `P1 contestaron 400 y no se puede releer — dice lo que contestó el SERVIDOR sin enseñar un estado que lo contradiga`() = prueba {
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed)))
        reloj.salida = { Result.failure(ApiException.HttpError(400, "x", "Tu entrada del lunes se cerró como salida olvidada")) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        // El último estado puede ser viejo: no se enseña ninguno.
        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se pudo confirmar tu salida. Tu entrada del lunes se cerró como salida olvidada")
        assertThat(guardada).isNull() // 400 al salir = ya no hay entrada abierta: Inicio no la revive
    }

    @Test
    fun `P1 Reintentar pregunta por el MISMO turno — ve que esa salida sí quedó y sigue como un registro normal`() = prueba {
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed), ok(fuera)))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir(autoAction = "clockOut")
        vm.retry()
        advanceUntilIdle()

        assertThat(eventos).containsExactly(TimeclockEvent.ClockOutSuccess(fuera, fuera.totalHours))
        assertThat(reloj.ventanas.last()).isEqualTo("2026-12-27T00:00:00" to null) // desde el día de ese turno, no sólo hoy
    }

    @Test
    fun `P1 Reintentar y el sistema ya había cerrado ese turno — lo dice, no sólo «FUERA DE TURNO»`() = prueba {
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed), ok(fuera.copy(autoClockOut = true))))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir(autoAction = "clockOut")
        vm.retry()
        advanceUntilIdle()

        val aviso = (vm.state.value as TimeclockState.Ready).aviso
        assertThat(aviso?.titulo).isEqualTo("No se pudo confirmar tu salida")
        assertThat(aviso?.detalle).contains("Tu turno ya está cerrado")
        assertThat(eventos).isEmpty()
    }

    @Test
    fun `P1 repite la salida con otra foto y ya había quedado — ya está fuera, no se le dice que no se registró`() = prueba {
        ajustes = ajustes.copy(requireDepositPhoto = true)
        coEvery { fotos.uploadDepositPhoto(any(), any(), any(), any(), any()) } returns Result.success("https://foto/segunda")
        val conLaPrimera = fuera.copy(depositPhotoUrl = "https://foto/primera")
        reloj.lecturas(listOf(ok(dentro), ok(conLaPrimera)))
        reloj.salida = { Result.failure(ApiException.HttpError(400, "x", "El empleado no tiene entrada registrada")) }
        val vm = conFotoDeSalida()
        vm.confirmPhoto()
        advanceUntilIdle()

        assertThat(eventos).containsExactly(TimeclockEvent.ClockOutSuccess(conLaPrimera, conLaPrimera.totalHours))
    }

    @Test
    fun `P1 guardar para Inicio tarda más de 5 segundos — no tira lo que contestó el SERVIDOR`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok(fuera)))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir()
        demoraAlGuardar = 6_000
        vm.clockOut()
        advanceUntilIdle()

        assertThat((vm.state.value as TimeclockState.Ready).currentEntry).isNull()
        assertThat(eventos).containsExactly(TimeclockEvent.ClockOutSuccess(fuera, fuera.totalHours))
    }

    @Test
    fun `respuesta perdida — la salida sí quedó y se trata como registrada`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok(fuera)))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        val listo = vm.state.value as TimeclockState.Ready
        assertThat(listo.aviso).isNull()
        assertThat(listo.currentEntry).isNull()
        assertThat(eventos).containsExactly(TimeclockEvent.ClockOutSuccess(fuera, fuera.totalHours))
    }

    @Test
    fun `P1 turno de anoche o de la tarde — al releer pide desde el día de ese turno y sin hora final`() = prueba {
        val respuestaPerdida = Result.failure<TimeEntry>(sinRed)
        reloj.lecturas(listOf(ok(dentro), ok(fuera)))
        reloj.salida = { respuestaPerdida }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        assertThat(reloj.ventanas.last()).isEqualTo("2026-12-27T00:00:00" to null)
        assertThat(reloj.ventanas.first().second).isNotNull() // la lectura de siempre no cambia
    }

    @Test
    fun `ya no está abierta pero no se ve quién la cerró — no se afirma que no se registró`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok()))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        val listo = vm.state.value as TimeclockState.Ready
        assertThat(listo.currentEntry).isNull()
        assertThat(listo.aviso?.titulo).isEqualTo("No se pudo confirmar tu salida")
    }

    @Test
    fun `salida olvidada — la cerró el sistema, no esta salida, y se dice`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok(fuera.copy(autoClockOut = true))))
        reloj.salida = { Result.failure(ApiException.HttpError(400, "x", "Tu entrada del lunes se cerró como salida olvidada")) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()

        val aviso = (vm.state.value as TimeclockState.Ready).aviso
        assertThat(aviso?.detalle).isEqualTo("Tu entrada del lunes se cerró como salida olvidada")
        assertThat(eventos).isEmpty()
    }

    @Test
    fun `el SERVIDOR colgado al releer no deja esperando más de 5 segundos`() = prueba {
        reloj.lecturas(listOf(ok(dentro)))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir()
        reloj.leer = { awaitCancellation() }
        val antes = currentTime
        vm.clockOut()
        advanceUntilIdle()

        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se pudo confirmar tu salida.")
        assertThat(currentTime - antes).isAtMost(5_000)
    }

    @Test
    fun `P1 dos toques en Reintentar hacen una sola pregunta — el segundo no convierte la duda en «no se registró»`() = prueba {
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed)))
        reloj.salida = { Result.failure(sinRed) }
        val vm = abrir(autoAction = "clockOut")
        reloj.leer = { delay(100); Result.failure(sinRed) }
        vm.retry()
        vm.retry()
        advanceUntilIdle()

        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se pudo confirmar tu salida.")
        coVerify(exactly = 1) { auth.verifyPinOnly(any(), any()) }
    }

    // ───────────── La entrada ─────────────

    @Test
    fun `entrada con la respuesta perdida — ya está dentro y se trata como registrada`() = prueba {
        reloj.lecturas(listOf(ok(), ok(dentro)))
        reloj.entrada = { Result.failure(ApiException.HttpError(400, "x", "El empleado ya tiene entrada registrada.")) }
        val vm = abrir()
        vm.clockIn()
        advanceUntilIdle()

        assertThat((vm.state.value as TimeclockState.Ready).aviso).isNull()
        assertThat(eventos).containsExactly(TimeclockEvent.ClockInSuccess(dentro))
    }

    @Test
    fun `P1 entrada buena y falla la lectura que sigue — enseña la checada que contestó el SERVIDOR`() = prueba {
        reloj.lecturas(listOf(ok(), Result.failure(sinRed)))
        reloj.entrada = { Result.success(dentro) }
        val vm = abrir()
        vm.clockIn()
        advanceUntilIdle()

        val listo = vm.state.value as TimeclockState.Ready
        assertThat(listo.currentEntry).isEqualTo(dentro)
        assertThat(listo.aviso).isNull()
        assertThat(guardada?.entryId).isEqualTo("t1") // Inicio, si tampoco puede leer, enseña ésta y no «Sin registro de entrada»
    }

    @Test
    fun `P1 salida buena y falla la lectura que sigue — queda fuera, sin aviso, y Inicio no encuentra el turno viejo`() = prueba {
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed)))
        reloj.salida = { Result.success(fuera) }
        val vm = abrir()
        assertThat(guardada?.status).isEqualTo("CLOCKED_IN")
        vm.clockOut()
        advanceUntilIdle()

        assertThat(reloj.ventanas).hasSize(2) // sí volvió a leer, y falló
        val listo = vm.state.value as TimeclockState.Ready
        assertThat(listo.currentEntry).isNull()
        assertThat(listo.aviso).isNull()
        assertThat(eventos).containsExactly(TimeclockEvent.ClockOutSuccess(fuera, fuera.totalHours))
        assertThat(guardada).isNull()
    }

    @Test
    fun `dos toques en SALIDA mandan una sola petición`() = prueba {
        reloj.lecturas(listOf(ok(dentro), ok(fuera)))
        reloj.salida = { delay(100); Result.success(fuera) }
        val vm = abrir()
        vm.clockOut()
        vm.clockOut()
        advanceUntilIdle()

        assertThat(reloj.salidas).isEqualTo(1)
    }

    // ───────────── Desde Inicio («Registrar Entrada» / «Registrar Salida») ─────────────

    @Test
    fun `P1 desde Inicio sin poder leer el estado — no regresa callada, lo dice, y Reintentar registra la salida`() = prueba {
        reloj.lecturas(listOf(Result.failure(sinRed), ok(dentro), ok(fuera)))
        reloj.salida = { Result.success(fuera) }
        val vm = abrir(autoAction = "clockOut")

        val error = vm.state.value as TimeclockState.Error
        assertThat(error.message).startsWith("No se registró tu salida.")
        assertThat(error.message).contains("No hubo conexión.")
        assertThat(eventos).isEmpty()
        assertThat(reloj.salidas).isEqualTo(0)

        vm.retry()
        advanceUntilIdle()
        assertThat(reloj.salidas).isEqualTo(1)
        assertThat(eventos).containsExactly(TimeclockEvent.ClockOutSuccess(fuera, fuera.totalHours))
    }

    @Test
    fun `sin internet al comprobar el PIN — ofrece Reintentar y no lo llama PIN incorrecto`() = prueba {
        coEvery { auth.verifyPinOnly(any(), any()) } returns Result.failure(sinRed)
        val vm = abrir(autoAction = "clockIn", pinListo = false)

        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se registró tu entrada.")
    }

    @Test
    fun `un PIN equivocado sigue siendo PIN incorrecto`() = prueba {
        coEvery { auth.verifyPinOnly(any(), any()) } returns Result.failure(Exception("PIN incorrecto"))
        val vm = abrir(pinListo = false)

        assertThat(vm.state.value).isEqualTo(TimeclockState.InvalidPin("PIN incorrecto"))
    }

    @Test
    fun `Registrar Salida en descanso — se registra, no regresa callada`() = prueba {
        reloj.lecturas(listOf(ok(checada(TimeEntryStatus.ON_BREAK)), ok(fuera)))
        reloj.salida = { Result.success(fuera) }
        abrir(autoAction = "clockOut")

        assertThat(reloj.salidas).isEqualTo(1)
        assertThat(eventos).doesNotContain(TimeclockEvent.AutoActionSkipped)
    }

    @Test
    fun `Registrar Salida ya sin entrada abierta — se queda y lo dice`() = prueba {
        reloj.lecturas(listOf(ok(fuera)))
        val vm = abrir(autoAction = "clockOut")

        assertThat((vm.state.value as TimeclockState.Ready).aviso?.titulo).isEqualTo("No tienes una entrada abierta")
        assertThat(reloj.salidas).isEqualTo(0)
        assertThat(eventos).isEmpty()
    }

    @Test
    fun `Registrar Entrada cuando ya está dentro — regresa a Inicio como siempre`() = prueba {
        reloj.lecturas(listOf(ok(dentro)))
        abrir(autoAction = "clockIn")

        assertThat(eventos).containsExactly(TimeclockEvent.AutoActionSkipped)
    }

    // ───────────── La foto ─────────────

    @Test
    fun `la foto no sube — lo dice en español en la pantalla de la foto`() = prueba {
        val vm = conFotoTomada()
        coEvery { fotos.uploadClockInPhoto(any(), any(), any(), any(), any()) } returns Result.failure(IOException("The operation retry limit has been exceeded."))
        vm.confirmPhoto()
        advanceUntilIdle()

        val pide = vm.state.value as TimeclockState.RequiresPhoto
        assertThat(pide.aviso?.titulo).isEqualTo("No se pudo subir la foto")
        assertThat(pide.aviso?.detalle).startsWith("Tu entrada todavía no se registra.")
        assertThat(reloj.entradas).isEqualTo(0)
    }

    @Test
    fun `P1 la foto se queda colgada — a los 60 segundos lo dice, y un avance tardío no la tapa`() = prueba {
        val vm = conFotoTomada()
        lateinit var avance: (Float) -> Unit
        coEvery { fotos.uploadClockInPhoto(any(), any(), any(), any(), any()) } coAnswers {
            avance = arg(4)
            awaitCancellation()
        }
        vm.confirmPhoto()
        advanceTimeBy(59_000)
        assertThat(vm.state.value).isInstanceOf(TimeclockState.UploadingPhoto::class.java)
        advanceTimeBy(2_000)
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).aviso).isNotNull()

        avance(0.5f)
        assertThat(vm.state.value).isInstanceOf(TimeclockState.RequiresPhoto::class.java)
    }

    @Test
    fun `P1 dos toques en el motivo para omitir el comprobante — sigue pidiendo la foto de salida`() = prueba {
        ajustes = ajustes.copy(requireDepositPhoto = true, requireClockOutPhoto = true)
        reloj.lecturas(listOf(ok(dentro)))
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()
        vm.skipCheckoutWithReason(CheckoutSkipReason.entries.first())
        vm.skipCheckoutWithReason(CheckoutSkipReason.entries.first()) // antes de que avance
        advanceUntilIdle()
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).photoType).isEqualTo(PhotoType.CLOCK_OUT_SELFIE)

        vm.skipCheckoutWithReason(CheckoutSkipReason.entries.first()) // cuando ya pedía la selfie, que no se omite
        advanceUntilIdle()
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).photoType).isEqualTo(PhotoType.CLOCK_OUT_SELFIE)
        assertThat(reloj.salidas).isEqualTo(0)
    }

    @Test
    fun `P1 Cancelar con la foto en pantalla — ya no se puede confirmar esa foto mientras se relee`() = prueba {
        ajustes = ajustes.copy(requireFacadePhoto = true)
        coEvery { fotos.uploadClockInPhoto(any(), any(), any(), any(), any()) } returns Result.success("https://foto/selfie")
        val vm = conFotoTomada()
        reloj.leer = { delay(3_000); ok() }
        vm.cancelPhotoCapture()
        vm.confirmPhoto()
        advanceUntilIdle()

        assertThat(reloj.entradas).isEqualTo(0)
        assertThat(vm.state.value).isInstanceOf(TimeclockState.Ready::class.java)
    }

    @Test
    fun `P1 Cancelar la foto y no poder releer — no enseña TRABAJANDO, que ya puede ser viejo`() = prueba {
        ajustes = ajustes.copy(requireClockOutPhoto = true)
        reloj.lecturas(listOf(ok(dentro), Result.failure(sinRed)))
        val vm = abrir(autoAction = "clockOut") // como desde Inicio
        advanceUntilIdle()
        vm.cancelPhotoCapture()
        advanceUntilIdle()

        // Ni «No se registró tu salida»: la canceló, y lo que se cancela puede ser una entrada.
        assertThat((vm.state.value as TimeclockState.Error).message).isEqualTo("No se pudo leer tu asistencia. No hubo conexión.")
    }

    @Test
    fun `P1 Cancelar y enseguida Tomar Foto — ya no abre la cámara de una salida cancelada`() = prueba {
        ajustes = ajustes.copy(requireClockOutPhoto = true)
        reloj.leer = { ok(dentro) }
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()
        vm.cancelPhotoCapture()
        vm.startPhotoCapture()
        advanceUntilIdle()

        assertThat(vm.state.value).isInstanceOf(TimeclockState.Ready::class.java)
    }

    @Test
    fun `P1 Cancelar cuando la foto ya se está subiendo — esa salida sigue siendo una salida`() = prueba {
        coEvery { fotos.uploadClockInPhoto(any(), any(), any(), any(), any()) } coAnswers { delay(3_000); Result.success("https://foto/selfie") }
        reloj.salida = { Result.failure(ApiException.HttpError(400, "no se pudo")) }
        reloj.entrada = { Result.failure(ApiException.HttpError(400, "ya tiene entrada")) }
        ajustes = ajustes.copy(requireClockOutPhoto = true)
        reloj.leer = { ok(dentro) }
        val vm = conFotoDeSalida()
        vm.confirmPhoto()
        advanceTimeBy(1_000)
        vm.cancelPhotoCapture()
        assertThat(vm.state.value).isInstanceOf(TimeclockState.UploadingPhoto::class.java)
        advanceUntilIdle()

        assertThat(reloj.entradas).isEqualTo(0)
        assertThat(reloj.salidas).isEqualTo(1)
        assertThat(reloj.fotoDeSalida).isEqualTo("https://foto/selfie")
    }

    @Test
    fun `P1 cierra la cámara mientras se guardaba la foto — esa foto tardía ya no regresa a pedir confirmación`() = prueba {
        val vm = conFotoTomada()
        vm.retakePhoto()
        assertThat(vm.state.value).isInstanceOf(TimeclockState.CapturingPhoto::class.java)
        reloj.leer = { delay(3_000); ok() }
        vm.cancelPhotoCapture()
        vm.onPhotoCaptured("/no/existe-tardia.jpg")

        assertThat(vm.state.value).isEqualTo(TimeclockState.Loading) // antes: PhotoPreview, y se podía confirmar
        advanceUntilIdle()
        assertThat(vm.state.value).isInstanceOf(TimeclockState.Ready::class.java)
    }

    // ───────────── ayudas ─────────────

    private fun TestScope.conFotoDeSalida(): TimeclockViewModel {
        val vm = abrir()
        vm.clockOut()
        advanceUntilIdle()
        vm.startPhotoCapture()
        vm.onPhotoCaptured("/no/existe.jpg")
        return vm
    }

    private fun TestScope.conFotoTomada(): TimeclockViewModel {
        ajustes = ajustes.copy(requireClockInPhoto = true)
        reloj.lecturas(listOf(ok()))
        val vm = abrir()
        vm.clockIn()
        advanceUntilIdle()
        vm.startPhotoCapture()
        vm.onPhotoCaptured("/no/existe.jpg")
        return vm
    }

    private fun prueba(cuerpo: suspend TestScope.() -> Unit) = runTest(main.testDispatcher) {
        try { cuerpo() } finally { creado?.viewModelScope?.cancel() }
    }

    private var creado: TimeclockViewModel? = null

    /** La checada que lee Inicio cuando no hay internet. */
    private var guardada: CachedTimeEntryEntity? = null
    private var demoraAlGuardar = 0L
    private val libreta = object : CachedTimeEntryDao {
        override suspend fun guardar(e: CachedTimeEntryEntity) { delay(demoraAlGuardar); guardada = e }
        override suspend fun leer(venueId: String, staffId: String) = guardada
        override suspend fun borrar(venueId: String, staffId: String) { delay(demoraAlGuardar); guardada = null }
    }

    /** El PIN tarda 1 ms (virtual) para que la prueba ya esté escuchando los eventos cuando arranque lo automático. */
    private fun TestScope.abrir(autoAction: String = "", pinListo: Boolean = true): TimeclockViewModel {
        if (pinListo) coEvery { auth.verifyPinOnly(any(), any()) } coAnswers { delay(1); Result.success(StaffInfo("s1", "Ana")) }
        val guardado = mockk<SecureStorage>(relaxed = true)
        every { guardado.getVenueTimezone() } returns "America/Mexico_City"
        every { guardado.getSerialNumber() } returns null
        val config = mockk<TpvSettingsRepository>(relaxed = true)
        every { config.getCurrentSettings() } answers { ajustes }
        val vm = TimeclockViewModel(
            timeEntryRepository = reloj, cachedTimeEntryDao = libreta, authRepository = auth, secureStorage = guardado, verificationUploadManager = fotos,
            locationService = mockk(relaxed = true), tpvSettingsRepository = config,
            savedStateHandle = SavedStateHandle(mapOf("venueId" to "v1", "pin" to "1234", "autoAction" to autoAction)),
        )
        creado = vm
        backgroundScope.launch { vm.events.collect { eventos += it } }
        advanceUntilIdle()
        return vm
    }

    private fun ok(vararg e: TimeEntry) = Result.success(e.toList())

    private fun checada(estado: TimeEntryStatus) = TimeEntry(
        id = "t1", staffId = "s1", staffName = "Ana", venueId = "v1",
        clockInTime = LocalDateTime.of(2026, 12, 28, 9, 0),
        clockOutTime = if (estado == TimeEntryStatus.CLOCKED_OUT) LocalDateTime.of(2026, 12, 28, 17, 0) else null,
        jobRole = null, totalHours = if (estado == TimeEntryStatus.CLOCKED_OUT) BigDecimal("8.00") else null,
        breakMinutes = 0, status = estado, checkInPhotoUrl = null, breaks = emptyList(),
    )

    private class RelojDeMentira : TimeEntryRepository {
        var entradas = 0
        var salidas = 0
        var fotoDeSalida: String? = null
        val ventanas = mutableListOf<Pair<String?, String?>>()
        var entrada: suspend () -> Result<TimeEntry> = { error("nadie pidió la entrada") }
        var salida: suspend () -> Result<TimeEntry> = { error("nadie pidió la salida") }
        var leer: suspend () -> Result<List<TimeEntry>> = { error("lectura de más") }

        fun lecturas(r: List<Result<List<TimeEntry>>>) {
            val cola = ArrayDeque(r)
            leer = { cola.removeFirst() }
        }

        override suspend fun clockIn(
            venueId: String, staffId: String, pin: String, jobRole: String?, checkInPhotoUrl: String?, clockInLatitude: Double?,
            clockInLongitude: Double?, clockInAccuracy: Float?, facadePhotoUrl: String?,
        ): Result<TimeEntry> { entradas++; return entrada() }

        override suspend fun clockOut(
            venueId: String, staffId: String, pin: String, checkOutPhotoUrl: String?, clockOutLatitude: Double?,
            clockOutLongitude: Double?, clockOutAccuracy: Float?, depositPhotoUrl: String?, skipReason: String?,
        ): Result<TimeEntry> { salidas++; fotoDeSalida = checkOutPhotoUrl; return salida() }

        override suspend fun getTimeEntries(
            venueId: String, staffId: String?, startDate: String?, endDate: String?, limit: Int, offset: Int,
        ): Result<List<TimeEntry>> { ventanas += startDate to endDate; return leer() }

        override suspend fun startBreak(timeEntryId: String): Result<TimeEntry> = error("no se usa")
        override suspend fun endBreak(timeEntryId: String): Result<TimeEntry> = error("no se usa")
        override suspend fun getActiveTimeEntries(venueId: String): Result<List<TimeEntry>> = error("no se usa")
        override suspend fun findActiveEntryForStaff(venueId: String, staffId: String, deFondo: Boolean): Result<TimeEntry?> = error("no se usa")
    }
}
