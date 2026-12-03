package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardParams
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.get_init_data.GetInitDataUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.initializer.InitializerUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.insert_init.InsertInitUseCase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.CriticalNetworkOperationManager
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.data.SdkTokenRefreshScheduler
import com.jaac.avoqado_tpv.features.payment.domain.rutaDePagoEsperaAlLector
import io.mockk.Called
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Dirección B (Task 7, punto 6): el dueño del lector de la PAX sale de una marca guardada, una vez por proceso. Aquí, los casos
 * a y b (la marca); la Task 7 agrega los de la venta con el armado de `PaymentViewModelTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SinSdkConMotorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun marca() = context.getSharedPreferences("lector_del_proceso", Context.MODE_PRIVATE)

    @Test fun `a el dueno sale de la marca, una vez por proceso`() {
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)

        assertTrue(marca().edit().putString("dueno", "").commit())
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)

        assertTrue(marca().edit().putInt("dueno", 7).commit())
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)

        assertTrue(marca().edit().putString("dueno", "MOTOR").commit())
        val esteProceso = LectorDelProceso(context)
        // La escritura va antes de cualquier lectura: aun así no cambia el dueño de ESTE proceso.
        assertTrue(esteProceso.anotarParaElSiguiente(DuenoDelLector.SDK))
        assertEquals(DuenoDelLector.MOTOR, esteProceso.dueno)
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)
    }

    @Test fun `b la marca se escribe con commit`() {
        for (resultado in listOf(true, false)) {
            val editor = mockk<SharedPreferences.Editor>()
            every { editor.putString(any(), any()) } returns editor
            every { editor.commit() } returns resultado
            val preferencias = mockk<SharedPreferences>()
            every { preferencias.getString("dueno", null) } returns null
            every { preferencias.edit() } returns editor
            val contexto = mockk<Context>()
            every { contexto.getSharedPreferences("lector_del_proceso", Context.MODE_PRIVATE) } returns preferencias

            assertEquals(resultado, LectorDelProceso(contexto).anotarParaElSiguiente(DuenoDelLector.MOTOR))

            verify(exactly = 1) { editor.putString("dueno", "MOTOR") }
            verify(exactly = 1) { editor.commit() }
            verify(exactly = 0) { editor.apply() }
        }
    }

    // Los casos de uso del SDK, dobles ESTRICTOS: cualquier llamada lanza.
    private val initializer = mockk<InitializerUseCase>()
    private val insertInit = mockk<InsertInitUseCase>()
    private val getInitData = mockk<GetInitDataUseCase>()
    private val stopDetectCard = mockk<StopDetectCardUseCase>()

    private fun lector(d: DuenoDelLector) = mockk<LectorDelProceso> { every { dueno } returns d }

    /** El `InitializationManager` del sabor que corre (K14: sandbox), con el sello y la red crítica también estrictos. */
    private fun init(d: DuenoDelLector, sello: SecureStorage = mockk(), red: CriticalNetworkOperationManager = mockk()) =
        InitializationManager(context, sello, initializer, insertInit, getInitData, red, lector(d))

    @Test fun `c la compuerta no arranca el SDK`() = runTest {
        val sello = mockk<SecureStorage>()
        val red = mockk<CriticalNetworkOperationManager>()
        val im = init(DuenoDelLector.MOTOR, sello, red)

        assertTrue(im.lectorDelMotor())
        assertTrue(im.ensureInitialized("4321").isSuccess)
        assertTrue(im.forceReinitialize("4321").isSuccess)
        assertTrue(im.awaitInitialization().isSuccess)
        assertTrue(im.awaitInitialization(antesDeUsarElLector = true).isSuccess)
        assertTrue(im.isInitialized.value)

        verify { listOf(initializer, insertInit, getInitData, sello, red) wasNot Called }
        assertFalse(init(DuenoDelLector.SDK).lectorDelMotor())
    }

    @Test fun `d NAV da listo sin que nadie haya llamado antes`() = runTest {
        val im = init(DuenoDelLector.MOTOR)
        assertFalse(im.isInitialized.value)

        assertTrue(im.awaitInitialization().isSuccess)
        assertTrue(im.isInitialized.value)
        assertFalse(rutaDePagoEsperaAlLector(true, lectorListo = im.isInitialized.value, false, false))
    }

    @Test fun `e la renovacion no arranca con el lector del motor`() = runTest {
        val haceTreintaHoras = System.currentTimeMillis() - 30 * 60 * 60 * 1000L
        for (delMotor in listOf(true, false)) {
            val im = mockk<InitializationManager>(relaxed = true) {
                every { lectorDelMotor() } returns delMotor
                every { isInitialized } returns MutableStateFlow(true)
            }
            val sello = mockk<SecureStorage>(relaxed = true) { every { getLastBlumonInitTimestamp() } returns haceTreintaHoras }
            val red = mockk<CriticalNetworkOperationManager> { every { isAnyCriticalOperationInProgress() } returns false }
            val stop = mockk<StopDetectCardUseCase>(relaxed = true)
            val programador = SdkTokenRefreshScheduler(im, stop, sello, red)

            programador.start(backgroundScope)
            advanceTimeBy(2 * 60 * 60 * 1000L)

            if (delMotor) {
                assertNull(programador.lastRefreshOutcome.value) // runCheck nunca corrió
                coVerify(exactly = 0) { stop.runInfallible(any<StopDetectCardParams>()) }
                verify(exactly = 0) { im.invalidateForRefresh() }
                verify(exactly = 0) { sello.getLastBlumonInitTimestamp() }
            } else {
                // El testigo: con el lector del SDK, el mismo armado sí renueva (lo de hoy).
                verify(atLeast = 1) { im.invalidateForRefresh() }
            }
        }
    }
}
