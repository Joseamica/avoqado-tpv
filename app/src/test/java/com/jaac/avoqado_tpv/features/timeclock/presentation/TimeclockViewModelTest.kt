package com.jaac.avoqado_tpv.features.timeclock.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.location.LocationResult
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import com.jaac.avoqado_tpv.features.authentication.domain.models.StaffRole
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.timeclock.data.AvisoDeChecada
import com.jaac.avoqado_tpv.features.timeclock.data.Checada
import com.jaac.avoqado_tpv.features.timeclock.data.ColaDeChecadas
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import com.jaac.avoqado_tpv.features.timeclock.data.local.SALIDA
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** hz:47a60776:D2 — el toque en Inicio ya es la checada: se guarda en la terminal sin preguntarle nada antes al SERVIDOR. */
@OptIn(ExperimentalCoroutinesApi::class)
class TimeclockViewModelTest {

    @get:Rule val main = MainDispatcherRule()
    @get:Rule val carpeta = TemporaryFolder()

    private val auth = mockk<AuthRepository>(relaxed = true)
    private val cola = mockk<ColaDeChecadas>(relaxed = true)
    private var ajustes = TpvSettings.DEFAULT.copy(
        requireClockInPhoto = false, requireFacadePhoto = false, requireDepositPhoto = false, requireClockOutPhoto = false,
    )
    private var firma: String? = "firma-ana"

    /** Lo que se guardó, y si llevaba buscar la ubicación. */
    private val guardadas = mutableListOf<Pair<ChecadaPendienteEntity, Boolean>>()
    private var como: suspend () -> Checada = { Checada.Registrada(null) }

    // ───────────── Sin fotos: un toque y ya ─────────────

    @Test
    fun `P1 la entrada se guarda al abrir, sin preguntarle antes al SERVIDOR, y regresa a Inicio`() = prueba {
        val vm = abrir(ENTRADA)
        val fila = guardadas.single().first
        assertThat(listOf(fila.tipo, fila.venueId, fila.staffId, fila.firma)).isEqualTo(listOf(ENTRADA, "v1", "ana", "firma-ana"))
        assertThat(guardadas.single().second).isFalse() // sin foto pedida no se busca la ubicación
        assertThat(vm.state.value).isEqualTo(TimeclockState.Terminado)
        coVerify(exactly = 0) { auth.comprobarMiPin() }
    }

    @Test
    fun `P1 la salida cierra el turno que la persona vio en Inicio`() = prueba {
        abrir(SALIDA, "t0")
        assertThat(guardadas.single().first.run { listOf(tipo, timeEntryId, llaveEntrada) }).isEqualTo(listOf(SALIDA, "t0", null))
    }

    @Test
    fun `P1 la salida de una entrada que sigue por subir la nombra por su llave`() = prueba {
        abrir(SALIDA, "local:k1")
        assertThat(guardadas.single().first.run { listOf(timeEntryId, llaveEntrada) }).isEqualTo(listOf(null, "k1"))
    }

    @Test
    fun `P1 «¿No es así» manda la salida sin turno, y el SERVIDOR busca el abierto`() = prueba {
        abrir(SALIDA, "")
        assertThat(guardadas.single().first.run { listOf(timeEntryId, llaveEntrada) }).isEqualTo(listOf(null, null))
    }

    // ───────────── Qué le dice ─────────────

    @Test
    fun `sin internet dice que se guardo y que se manda sola`() = prueba {
        como = { Checada.Guardada(sinRed = true) }
        val vm = abrir(ENTRADA)
        val r = vm.state.value as TimeclockState.Resultado
        assertThat(r.titulo).startsWith("Entrada guardada a la")
        assertThat(r.detalle).isEqualTo("Sin conexión: se manda sola.")
        vm.listo()
        assertThat(vm.state.value).isEqualTo(TimeclockState.Terminado)
        verify(exactly = 0) { cola.quitar(any()) } // sigue por subir: no se toca
    }

    @Test
    fun `con internet y sin respuesta no dice «sin conexion»`() = prueba {
        como = { Checada.Guardada(sinRed = false) }
        val r = abrir(SALIDA, "t0").state.value as TimeclockState.Resultado
        assertThat(r.titulo).startsWith("Salida guardada a la")
        assertThat(r.detalle).isEqualTo("Falta que Avoqado la reciba: se manda sola.")
    }

    @Test
    fun `P1 lo que el SERVIDOR no acepto se lee ahi mismo, y «Listo» lo quita`() = prueba {
        como = { Checada.ConAviso(AvisoDeChecada("k1", "Tu salida no se registró.")) }
        val vm = abrir(SALIDA, "t0")
        assertThat((vm.state.value as TimeclockState.Resultado).titulo).isEqualTo("Tu salida no se registró.")
        verify(exactly = 0) { cola.quitar(any()) }
        vm.listo()
        verify(exactly = 1) { cola.quitar("k1") }
    }

    @Test
    fun `P1 si la terminal no la pudo guardar lo dice, y reintentar no hace otra checada`() = prueba {
        como = { throw IOException("disco lleno") }
        val vm = abrir(ENTRADA)
        assertThat((vm.state.value as TimeclockState.Error).message).startsWith("No se pudo guardar tu entrada en esta terminal.")
        como = { Checada.Registrada(null) }
        vm.retry()
        advanceUntilIdle()
        assertThat(vm.state.value).isEqualTo(TimeclockState.Terminado)
        assertThat(guardadas.map { it.first.llave }.distinct()).hasSize(1)
    }

    // ───────────── La primera vez en esta terminal ─────────────

    @Test
    fun `sin firma y sin internet lo explica, no guarda nada, y Reintentar la vuelve a pedir`() = prueba {
        firma = null
        coEvery { auth.comprobarMiPin() } returns Result.failure(SIN_RED)
        val vm = abrir(ENTRADA)
        assertThat((vm.state.value as TimeclockState.Error).message)
            .isEqualTo("No se registró tu entrada. No hubo conexión, y esta terminal necesita internet la primera vez que checas en ella.")
        assertThat(guardadas).isEmpty()

        coEvery { auth.comprobarMiPin() } answers { firma = "firma-nueva"; Result.success(Unit) }
        vm.retry()
        advanceUntilIdle()
        assertThat(guardadas.single().first.firma).isEqualTo("firma-nueva")
    }

    @Test
    fun `P1 el PIN ya cambio — lo dice y no ofrece Reintentar`() = prueba {
        firma = null
        coEvery { auth.comprobarMiPin() } returns Result.failure(Exception("Tu PIN ya cambió. Sal y vuelve a entrar con el nuevo."))
        val vm = abrir(SALIDA, "t0")
        assertThat(vm.state.value).isEqualTo(
            TimeclockState.Error("No se registró tu salida. Tu PIN ya cambió. Sal y vuelve a entrar con el nuevo.", sePuedeReintentar = false),
        )
        vm.retry()
        advanceUntilIdle()
        coVerify(exactly = 1) { auth.comprobarMiPin() }
        assertThat(guardadas).isEmpty()
    }

    // ───────────── Con fotos ─────────────

    @Test
    fun `la salida pide el comprobante y luego la selfie, y la ultima confirmacion la guarda`() = prueba {
        ajustes = ajustes.copy(requireDepositPhoto = true, requireClockOutPhoto = true)
        val vm = abrir(SALIDA, "t0")
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).photoType).isEqualTo(PhotoType.DEPOSIT_VOUCHER)
        val comprobante = vm.tomar()
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).photoType).isEqualTo(PhotoType.CLOCK_OUT_SELFIE)
        assertThat(guardadas).isEmpty()
        val selfie = vm.tomar()
        advanceUntilIdle()
        val (fila, conUbicacion) = guardadas.single()
        assertThat(listOf(fila.fotoLugar, fila.fotoPersona)).isEqualTo(listOf(comprobante, selfie))
        assertThat(conUbicacion).isTrue()
    }

    @Test
    fun `la entrada pide su selfie y luego la fachada`() = prueba {
        ajustes = ajustes.copy(requireClockInPhoto = true, requireFacadePhoto = true)
        val vm = abrir(ENTRADA)
        val selfie = vm.tomar()
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).photoType).isEqualTo(PhotoType.FACADE)
        val fachada = vm.tomar()
        advanceUntilIdle()
        assertThat(guardadas.single().first.run { listOf(fotoPersona, fotoLugar) }).isEqualTo(listOf(selfie, fachada))
    }

    @Test
    fun `P1 con fotos y el SERVIDOR colgado al comprobar el puesto, a los 5 s sigue con el que sabe la terminal`() = prueba {
        ajustes = ajustes.copy(requireClockInPhoto = true)
        coEvery { auth.comprobarMiPin() } coAnswers { awaitCancellation() }
        val vm = abrir(ENTRADA)
        assertThat(vm.state.value).isInstanceOf(TimeclockState.RequiresPhoto::class.java)
        assertThat(currentTime).isEqualTo(5_000)
    }

    @Test
    fun `P1 sin permiso no se omite la foto, y un ADMIN si puede`() = prueba {
        ajustes = ajustes.copy(requireClockInPhoto = true)
        val mesero = abrir(ENTRADA)
        assertThat((mesero.state.value as TimeclockState.RequiresPhoto).canSkip).isFalse()
        mesero.skipPhoto()
        advanceUntilIdle()
        assertThat(guardadas).isEmpty()

        every { auth.getRole() } returns StaffRole.ADMIN
        abrir(ENTRADA).skipPhoto()
        advanceUntilIdle()
        assertThat(guardadas.single().first.fotoPersona).isNull()
    }

    @Test
    fun `P1 dos toques en el motivo para omitir el comprobante — sigue pidiendo la foto de salida`() = prueba {
        ajustes = ajustes.copy(requireDepositPhoto = true, requireClockOutPhoto = true)
        val vm = abrir(SALIDA, "t0")
        vm.skipCheckoutWithReason(CheckoutSkipReason.NO_SALES)
        vm.skipCheckoutWithReason(CheckoutSkipReason.NO_SALES)
        assertThat((vm.state.value as TimeclockState.RequiresPhoto).photoType).isEqualTo(PhotoType.CLOCK_OUT_SELFIE)
        vm.tomar()
        advanceUntilIdle()
        assertThat(guardadas.single().first.run { listOf(motivoSinFoto, fotoLugar) }).isEqualTo(listOf("No hubo ventas", null))
    }

    @Test
    fun `P1 Cancelar antes de la ultima confirmacion no registra nada y borra las fotos`() = prueba {
        ajustes = ajustes.copy(requireDepositPhoto = true, requireClockOutPhoto = true)
        val vm = abrir(SALIDA, "t0")
        val comprobante = vm.tomar()
        vm.cancelPhotoCapture()
        assertThat(vm.state.value).isEqualTo(TimeclockState.Terminado)
        vm.startPhotoCapture() // un toque que ya venía en camino
        assertThat(vm.state.value).isEqualTo(TimeclockState.Terminado)
        vm.alIrse()
        assertThat(java.io.File(comprobante).exists()).isFalse()
        assertThat(guardadas).isEmpty()
    }

    @Test
    fun `P1 cierra la camara mientras se guardaba la foto — esa foto tardia ya no regresa a pedir confirmacion`() = prueba {
        ajustes = ajustes.copy(requireClockInPhoto = true)
        val vm = abrir(ENTRADA)
        vm.startPhotoCapture()
        vm.cancelPhotoCapture()
        val tardia = foto()
        vm.onPhotoCaptured(tardia)
        assertThat(vm.state.value).isEqualTo(TimeclockState.Terminado)
        assertThat(java.io.File(tardia).exists()).isFalse()
    }

    @Test
    fun `P1 dos toques en confirmar la foto guardan una sola checada`() = prueba {
        ajustes = ajustes.copy(requireClockInPhoto = true)
        val vm = abrir(ENTRADA)
        vm.startPhotoCapture()
        vm.onPhotoCaptured(foto())
        vm.confirmPhoto()
        vm.confirmPhoto()
        advanceUntilIdle()
        assertThat(guardadas).hasSize(1)
    }

    // ───────────── Aparato ─────────────

    private fun foto() = carpeta.newFile().absolutePath

    private fun TimeclockViewModel.tomar(): String = foto().also { startPhotoCapture(); onPhotoCaptured(it); confirmPhoto() }

    /** `onCleared` es protegido: lo que hace Android al salir de la pantalla. */
    private fun ViewModel.alIrse() = androidx.lifecycle.ViewModelStore().let { it.put("vm", this); it.clear() }

    private fun prueba(cuerpo: suspend TestScope.() -> Unit) = runTest(main.testDispatcher) {
        try { cuerpo() } finally { creados.forEach { it.viewModelScope.cancel() } }
    }

    private val creados = mutableListOf<TimeclockViewModel>()

    private fun TestScope.abrir(accion: String, turno: String = ""): TimeclockViewModel {
        coEvery { cola.checar(any(), any()) } coAnswers {
            guardadas += firstArg<ChecadaPendienteEntity>() to (secondArg<(suspend () -> LocationResult?)?>() != null)
            como()
        }
        val guardado = mockk<SecureStorage>(relaxed = true)
        every { guardado.getFirmaChecador() } answers { firma }
        every { guardado.getVenueId() } returns "v1"
        every { guardado.getStaffId() } returns "ana"
        every { guardado.getStaffName() } returns "Ana"
        val config = mockk<TpvSettingsRepository>(relaxed = true)
        every { config.getCurrentSettings() } answers { ajustes }
        return TimeclockViewModel(cola, auth, guardado, mockk(relaxed = true), config, SavedStateHandle(mapOf("accion" to accion, "turno" to turno)))
            .also { creados += it; advanceUntilIdle() }
    }

    private companion object {
        val SIN_RED = ApiException.NetworkError(IOException("Unable to resolve host"))
    }
}
