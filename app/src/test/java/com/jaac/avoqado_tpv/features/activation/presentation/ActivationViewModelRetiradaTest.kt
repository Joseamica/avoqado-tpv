package com.jaac.avoqado_tpv.features.activation.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.domain.models.ActivationResult
import com.jaac.avoqado_tpv.core.domain.usecase.ActivateTerminalUseCase
import com.jaac.avoqado_tpv.core.data.network.dto.ActivationStatusResponse
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.core.util.RetiroDeTerminal
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** hz:44e1b3e6:D1: qué hace «Activar Terminal» con una terminal que Avoqado retiró y luego vuelve a activar. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivationViewModelRetiradaTest {
    private val aparato = mockk<DeviceInfoManager> {
        every { getSerialNumber() } returns "AVQD-1"
        every { activadaEnOtraSucursal(any()) } returns false
        every { ultimoEstado } returns null
        every { getVenueId() } returns "negocio-0"
    }
    private val retiro = mockk<RetiroDeTerminal> {
        coEvery { aviso() } returns "Esta terminal fue retirada."
        coEvery { avisoSiGuarda() } returns null
    }
    private val conexion = ConnectionStateManager()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun pantalla(retirada: Boolean): ActivationViewModel {
        every { retiro.estaRetirada() } returns retirada
        coEvery { retiro.avisoAlAbrir() } returns null
        return ActivationViewModel(mockk(), aparato, mockk(), mockk(), retiro, conexion)
    }

    private fun contesta(status: String, activada: Boolean, venueId: String = "negocio-1") {
        coEvery { aparato.checkActivationStatusWithBackend() } returns
            Result.Success(ActivationStatusResponse(activada, status, venueId, "Fonda", "fonda", null, null))
    }

    /** Codex r1 #4: el lector y las cuentas de cobro siguen siendo los del negocio anterior hasta que el proceso muere. */
    @Test fun `al reactivar una retirada hay que volver a abrir la app`() = runBlocking {
        contesta("ACTIVE", activada = true)
        val yaEstaba = pantalla(retirada = true)
        assertThat(yaEstaba.checkAlreadyActivatedOnBackend()).isTrue()
        assertThat(yaEstaba.hayQueReabrir).isTrue()

        val seEntera = pantalla(retirada = false)
        contesta("RETIRED", activada = false)
        assertThat(seEntera.checkAlreadyActivatedOnBackend()).isFalse()
        contesta("ACTIVE", activada = true)
        assertThat(seEntera.checkAlreadyActivatedOnBackend()).isTrue()
        assertThat(seEntera.hayQueReabrir).isTrue()
    }

    @Test fun `una terminal nueva sigue al PIN sin volver a abrirse`() = runBlocking {
        contesta("ACTIVE", activada = true)
        val nueva = pantalla(retirada = false)
        assertThat(nueva.checkAlreadyActivatedOnBackend()).isTrue()
        assertThat(nueva.hayQueReabrir).isFalse()
    }

    /** hz:4c6cc82a:D18: recordaba otra sucursal y el PIN contestaba «Terminal no encontrado para esta sucursal» para siempre. */
    @Test fun `activada en otra sucursal se pasa a ella y vuelve a abrir la app`() = runBlocking {
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        coEvery { retiro.pasarA("negocio-1", "Fonda") } returns null
        contesta("ACTIVE", activada = true)
        val pantalla = pantalla(retirada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isTrue()
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.AlreadyActivated::class.java)
        assertThat(pantalla.hayQueReabrir).isTrue()
    }

    @Test fun `activada en otra sucursal con algo por subir se queda en la pantalla y lo dice`() = runBlocking {
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        coEvery { retiro.pasarA(any(), any()) } returnsMany listOf("Tiene 1 cobro de la sucursal anterior", null)
        contesta("ACTIVE", activada = true)
        val pantalla = pantalla(retirada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Idle)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Tiene 1 cobro de la sucursal anterior")

        every { aparato.ultimoEstado } returns ActivationStatusResponse(true, "ACTIVE", "negocio-1", "Fonda", "fonda", null, null) // lo que acaba de contestar
        coEvery { retiro.avisoDeLaAnterior("Fonda") } returns "Tiene 1 cobro de la sucursal anterior"
        coEvery { aparato.checkActivationStatusWithBackend() } returns Result.Error(ApiException.NetworkError(java.io.IOException("sin red")))
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Tiene 1 cobro de la sucursal anterior") // se fue el internet: no se borra

        contesta("ACTIVE", activada = true)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isTrue() // ya no queda nada
        assertThat(pantalla.avisoDeRetirada.value).isNull()
        assertThat(pantalla.hayQueReabrir).isTrue()
    }

    /** Codex r1 #7 de D18: la portada ya sabía que es de otra; si aquí la red falla, sólo decía «Ingresa el código de activación». */
    @Test fun `si la portada ya lo supo y aqui no hay red, dice lo que guarda y no se pasa`() = runBlocking {
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        every { aparato.ultimoEstado } returns ActivationStatusResponse(true, "ACTIVE", "negocio-1", "Fonda", "fonda", null, null)
        coEvery { aparato.checkActivationStatusWithBackend() } returns Result.Error(ApiException.NetworkError(java.io.IOException("sin red")))
        coEvery { retiro.avisoDeLaAnterior("Fonda") } returns "Tiene 1 cobro de la sucursal anterior"
        val pantalla = pantalla(retirada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Tiene 1 cobro de la sucursal anterior")
        coVerify(exactly = 0) { retiro.pasarA(any(), any()) } // sin el SERVIDOR no cambia de sucursal
    }

    /** Codex r2 #3 de D18: si el disco falla a media mudanza, este proceso sigue con las cuentas de cobro de la anterior. */
    @Test fun `si la mudanza falla a la mitad, el siguiente intento tambien vuelve a abrir la app`() = runBlocking {
        every { aparato.activadaEnOtraSucursal(any()) } returnsMany listOf(true, false) // el borrado ya vació la memoria: parece recién instalada
        coEvery { retiro.pasarA(any(), any()) } throws IllegalStateException("Could not clear terminal data")
        contesta("ACTIVE", activada = true)
        val pantalla = pantalla(retirada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isTrue()
        assertThat(pantalla.hayQueReabrir).isTrue()
    }

    /** Codex r2 #6: el diálogo «Configuración Pendiente» no se puede cerrar y tapaba para siempre el aviso de retirada. */
    @Test fun `con la configuracion pendiente sigue ahi, salvo que la retiren`() = runBlocking {
        every { retiro.estaRetirada() } returns false
        coEvery { retiro.avisoAlAbrir() } returns null
        val activar = mockk<ActivateTerminalUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns Result.Success(ActivationResult("negocio-1", "terminal-1", "Fonda", "fonda", "2026-12-28"))
        }
        val configuracion = mockk<TerminalConfigRepository> { coEvery { fetchConfig(any()) } returns kotlin.Result.failure(java.io.IOException("sin red")) }
        val pantalla = ActivationViewModel(activar, aparato, configuracion, mockk(), retiro, conexion)
        pantalla.activate("QA7391")
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.ConfigError::class.java)

        contesta("ACTIVE", activada = true)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.ConfigError::class.java)

        contesta("RETIRED", activada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Idle)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Esta terminal fue retirada.")
    }

    /** Codex r3 #4 de D18: la consulta que ya iba en camino cerraba «Configuración Pendiente» y mandaba al PIN sin cuentas de cobro. */
    @Test fun `la consulta que contesta despues de meter el codigo no decide`() = runBlocking {
        val activar = mockk<ActivateTerminalUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns Result.Success(ActivationResult("negocio-1", "terminal-1", "Fonda", "fonda", "2026-12-28"))
        }
        val configuracion = mockk<TerminalConfigRepository> { coEvery { fetchConfig(any()) } returns kotlin.Result.failure(java.io.IOException("sin red")) }
        every { retiro.estaRetirada() } returns false
        coEvery { retiro.avisoAlAbrir() } returns null
        val pantalla = ActivationViewModel(activar, aparato, configuracion, mockk(), retiro, conexion)
        coEvery { aparato.checkActivationStatusWithBackend() } coAnswers {
            pantalla.activate("QA7391")
            Result.Success(ActivationStatusResponse(true, "ACTIVE", "negocio-1", "Fonda", "fonda", null, null))
        }
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.ConfigError::class.java)
    }

    /** Codex r2 #4 de D18: la mudan con «Configuración Pendiente» a la vista; «Reintentar» pedía la configuración de otra sucursal, para siempre. */
    @Test fun `con la configuracion pendiente, si la activan en otra sucursal se pasa, o dice que guarda`() = runBlocking {
        every { retiro.estaRetirada() } returns false
        coEvery { retiro.avisoAlAbrir() } returns null
        val activar = mockk<ActivateTerminalUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns Result.Success(ActivationResult("negocio-0", "terminal-1", "Otra", "otra", "2026-12-28"))
        }
        val configuracion = mockk<TerminalConfigRepository> { coEvery { fetchConfig(any()) } returns kotlin.Result.failure(java.io.IOException("sin red")) }
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        contesta("ACTIVE", activada = true)

        coEvery { retiro.pasarA("negocio-1", "Fonda") } returns null
        val sePasa = ActivationViewModel(activar, aparato, configuracion, mockk(), retiro, conexion)
        sePasa.activate("QA7391")
        assertThat(sePasa.state.value).isInstanceOf(ActivationState.ConfigError::class.java)
        assertThat(sePasa.checkAlreadyActivatedOnBackend()).isTrue()
        assertThat(sePasa.state.value).isInstanceOf(ActivationState.AlreadyActivated::class.java)
        assertThat(sePasa.hayQueReabrir).isTrue()

        coEvery { retiro.pasarA("negocio-1", "Fonda") } returns "Tiene 1 cobro de la sucursal anterior"
        val guardaAlgo = ActivationViewModel(activar, aparato, configuracion, mockk(), retiro, conexion)
        guardaAlgo.activate("QA7391")
        assertThat(guardaAlgo.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(guardaAlgo.state.value).isEqualTo(ActivationState.Idle) // el diálogo tapaba el aviso
        assertThat(guardaAlgo.avisoDeRetirada.value).isEqualTo("Tiene 1 cobro de la sucursal anterior")
    }

    private fun conCodigoDeOtra(): ActivationViewModel {
        every { retiro.estaRetirada() } returns false
        coEvery { retiro.avisoAlAbrir() } returns null
        val activar = mockk<ActivateTerminalUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns
                Result.Success(ActivationResult("negocio-2", "terminal-1", "Fonda Norte", "norte", "2026-12-29", esOtraSucursal = true))
        }
        // Sin configuración ni cuentas simuladas: con la app por reabrirse no se piden.
        return ActivationViewModel(activar, aparato, mockk(), mockk(), retiro, conexion)
    }

    /** hz:ece191fe:D2: con código se iba a la otra sucursal sin decir que guardaba cobros de la anterior. */
    @Test fun `el codigo de otra sucursal con algo guardado pregunta antes de pasarse`() = runBlocking {
        coEvery { retiro.pasarConCodigo("negocio-2", "Fonda Norte", false) } returns "Tiene 1 cobro de la sucursal anterior"
        coEvery { retiro.pasarConCodigo("negocio-2", "Fonda Norte", true) } returns null

        val ahoraNo = conCodigoDeOtra()
        ahoraNo.activate("QA7391")
        assertThat(ahoraNo.state.value).isEqualTo(ActivationState.OtraSucursal("negocio-2", "Fonda Norte"))
        ahoraNo.resetState()
        assertThat(ahoraNo.state.value).isEqualTo(ActivationState.Idle)
        assertThat(ahoraNo.avisoDeRetirada.value).isEqualTo("Tiene 1 cobro de la sucursal anterior") // se queda dicho en la pantalla
        coVerify(exactly = 0) { retiro.pasarConCodigo(any(), any(), true) }

        val deTodasFormas = conCodigoDeOtra()
        deTodasFormas.activate("QA7391")
        deTodasFormas.activarDeTodasFormas()
        deTodasFormas.activarDeTodasFormas() // segundo toque
        assertThat(deTodasFormas.state.value).isEqualTo(ActivationState.Success("negocio-2", "Fonda Norte"))
        assertThat(deTodasFormas.hayQueReabrir).isTrue()
        coVerify(exactly = 1) { retiro.pasarConCodigo(any(), any(), true) }
    }

    @Test fun `el codigo de otra sucursal sin nada guardado se pasa y vuelve a abrir la app`() = runBlocking {
        coEvery { retiro.pasarConCodigo("negocio-2", "Fonda Norte", false) } returns null
        val pantalla = conCodigoDeOtra()
        pantalla.activate("QA7391")
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Success("negocio-2", "Fonda Norte"))
        assertThat(pantalla.hayQueReabrir).isTrue()
    }

    /** Codex r9 #1: la ventana tenía su propia copia del aviso, la de cuando metieron el código, y se decidía con una cuenta vieja. */
    @Test fun `la ventana dice lo que guarda ahora, y se quita si ya no guarda nada`() = runBlocking {
        val siempre = "Tiene 1 cobro y 1 devolución de la sucursal anterior"
        coEvery { retiro.pasarConCodigo(any(), any(), false) } returns siempre
        val pantalla = conCodigoDeOtra()
        pantalla.activate("QA7391")
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.OtraSucursal::class.java)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo(siempre)

        // Con internet: terminó de subir el cobro y queda la devolución.
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        coEvery { retiro.pasarA(any(), any()) } returns "Tiene 1 devolución de la sucursal anterior"
        contesta("ACTIVE", activada = true, venueId = "negocio-2")
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.OtraSucursal::class.java)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Tiene 1 devolución de la sucursal anterior")

        // Sin internet, aunque el SERVIDOR no alcanzara a decir que ya es de la otra: lo dijo al aceptar el código.
        every { aparato.activadaEnOtraSucursal(any()) } returns false
        every { aparato.ultimoEstado } returns ActivationStatusResponse(false, "INACTIVE", "negocio-2", "Fonda Norte", "norte", null, null)
        coEvery { aparato.checkActivationStatusWithBackend() } returns Result.Error(ApiException.NetworkError(java.io.IOException("sin red")))
        coEvery { retiro.avisoDeLaAnterior("Fonda Norte") } returnsMany listOf("Esta terminal ahora es de «Fonda Norte»", null)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.OtraSucursal::class.java)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Esta terminal ahora es de «Fonda Norte»")
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Idle)
        assertThat(pantalla.avisoDeRetirada.value).isNull()
        coVerify(exactly = 0) { retiro.pasarConCodigo(any(), any(), true) }
    }

    /** Codex r7 #2: la ventana seguía diciendo que ya es de la otra, y dejaba pasarse, cuando el SERVIDOR ya la había desactivado ahí. */
    @Test fun `si la desactivan con la ventana abierta, la ventana se va y queda el aviso`() = runBlocking {
        coEvery { retiro.pasarConCodigo(any(), any(), false) } returns "Tiene 1 cobro de la sucursal anterior"
        coEvery { retiro.avisoSiGuarda() } returns "Esta terminal tiene 1 cobro"
        val pantalla = conCodigoDeOtra()
        pantalla.activate("QA7391")
        contesta("INACTIVE", activada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Idle)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Esta terminal tiene 1 cobro")
    }

    /** Codex r10: la pasan a una tercera con la ventana abierta: el aviso ya decía la nueva y el botón todavía la llevaba a la del código. */
    @Test fun `si la activan en una tercera con la ventana abierta, la ventana se va y queda el aviso`() = runBlocking {
        coEvery { retiro.pasarConCodigo(any(), any(), false) } returns "Tiene 1 cobro de la sucursal anterior"
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        coEvery { retiro.pasarA("negocio-3", any()) } returns "Esta terminal ahora es de la tercera"
        val pantalla = conCodigoDeOtra()
        pantalla.activate("QA7391")
        contesta("ACTIVE", activada = true, venueId = "negocio-3")
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Idle)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Esta terminal ahora es de la tercera")
    }

    /** Codex r1 #8: con la ventana abierta la retiran: su botón seguía llevándola a una sucursal que ya no la tiene. */
    @Test fun `si la retiran con la ventana abierta, la ventana se va y queda el aviso`() = runBlocking {
        coEvery { retiro.pasarConCodigo(any(), any(), false) } returns "Tiene 1 cobro de la sucursal anterior"
        val pantalla = conCodigoDeOtra()
        pantalla.activate("QA7391")
        contesta("RETIRED", activada = false)
        assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
        assertThat(pantalla.state.value).isEqualTo(ActivationState.Idle)
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Esta terminal fue retirada.")
    }

    @Test fun `si no se pudo pasar con codigo lo dice y se puede volver a intentar`() = runBlocking {
        coEvery { retiro.pasarConCodigo(any(), any(), any()) } throws IllegalStateException("disco")
        val pantalla = conCodigoDeOtra()
        pantalla.activate("QA7391")
        assertThat(pantalla.state.value).isInstanceOf(ActivationState.Error::class.java)
    }

    /** La retirada que reactivan en otra: sin red manda lo último que dijo el SERVIDOR, no «fue retirada». */
    @Test fun `la retirada que ya es de otra sucursal dice eso aunque se vaya la red`() = runBlocking {
        every { aparato.activadaEnOtraSucursal(any()) } returns true
        every { aparato.ultimoEstado } returns ActivationStatusResponse(true, "ACTIVE", "negocio-1", "Fonda", "fonda", null, null)
        coEvery { aparato.checkActivationStatusWithBackend() } returns Result.Error(ApiException.NetworkError(java.io.IOException("sin red")))
        coEvery { retiro.avisoDeLaAnterior("Fonda") } returns "Tiene 1 cobro de la sucursal anterior"
        val pantalla = pantalla(retirada = true)
        coEvery { retiro.avisoAlAbrir() } returns "Esta terminal fue retirada."
        pantalla.checkAlreadyActivatedOnBackend()
        assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Tiene 1 cobro de la sucursal anterior")
    }

    /** Codex r6 #1: dada de alta en otra sucursal y sin su código todavía, el aviso se quitaba: justo cuando alguien puede borrarla. */
    @Test fun `mientras espera su codigo sigue diciendo lo que guarda`() = runBlocking {
        val pantalla = pantalla(retirada = true)
        contesta("RETIRED", activada = false)
        pantalla.checkAlreadyActivatedOnBackend()
        coEvery { retiro.avisoSiGuarda() } returns "Esta terminal tiene 1 cobro"
        contesta("INACTIVE", activada = false)
        repeat(2) {
            assertThat(pantalla.checkAlreadyActivatedOnBackend()).isFalse()
            assertThat(pantalla.avisoDeRetirada.value).isEqualTo("Esta terminal tiene 1 cobro")
        }
        coEvery { retiro.avisoSiGuarda() } returns null // ya no guarda nada
        pantalla.checkAlreadyActivatedOnBackend()
        assertThat(pantalla.avisoDeRetirada.value).isNull()
    }

    /** Codex r4 #5: la que borraron de Avoqado contesta 404, nunca «RETIRED», y el aviso se quedaba en el del principio. */
    @Test fun `el aviso se pone al dia aunque el SERVIDOR conteste un error`() = runBlocking<Unit> {
        val borrada = pantalla(retirada = true)
        coEvery { retiro.avisoAlAbrir() } returnsMany listOf("Está subiendo 1 cobro", "Esta terminal fue retirada.")
        coEvery { aparato.checkActivationStatusWithBackend() } returns Result.Error(ApiException.HttpError(404, "no existe"))
        borrada.checkAlreadyActivatedOnBackend()
        assertThat(borrada.avisoDeRetirada.value).isEqualTo("Está subiendo 1 cobro")
        borrada.checkAlreadyActivatedOnBackend()
        assertThat(borrada.avisoDeRetirada.value).isEqualTo("Esta terminal fue retirada.")
    }

    /** N86, 28-dic: la retiraron sin red; al volver, «Activar Terminal» seguía con la banda «Sin internet» encima. */
    @Test fun `la banda Sin internet se quita cuando el SERVIDOR contesta, y no antes`() = runBlocking {
        conexion.updateState(hasInternet = false, hasServer = false)
        val retirada = pantalla(retirada = true)
        coEvery { aparato.checkActivationStatusWithBackend() } returns Result.Error(ApiException.NetworkError(java.io.IOException("colgado")))
        retirada.checkAlreadyActivatedOnBackend()
        assertThat(conexion.isFullyConnected()).isFalse()

        contesta("RETIRED", activada = false)
        retirada.checkAlreadyActivatedOnBackend()
        assertThat(conexion.isFullyConnected()).isTrue()
    }
}
