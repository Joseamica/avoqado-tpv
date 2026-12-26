package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.features.shift.domain.ShiftBelonging
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.Ocupacion
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.start_detect_card.StartDetectCardUseCase
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardParams
import com.blumonpay.pax.shared.neptune_polling.domain.use_case.stop_detect_card.StopDetectCardUseCase
import com.blumonpay.pax.shared.trans_process.domain.use_case.pre_trans.PreTransUseCase
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.cancel_icc.CancelIccUseCase
import com.example.clean_lib_services.shared.core.domain.use_case.cancel_package.validate_cancel.ValidateCancelUseCase
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_ctls.SaleCtlsUseCase
import com.example.clean_lib_services.shared.core.domain.use_case.sale_package.sale_icc.SaleIccUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.get_init_data.GetInitDataUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.initializer.InitializerUseCase
import com.example.clean_lib_services.shared.initializer.domain.use_case.insert_init.InsertInitUseCase
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.dto.MerchantAccountDto
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalDto
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.CriticalNetworkOperationManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.ordering.domain.OrderSyncCoordinator
import com.jaac.avoqado_tpv.features.payment.data.InitializationManager
import com.jaac.avoqado_tpv.features.payment.data.MultiMerchantSDKManager
import com.jaac.avoqado_tpv.features.payment.data.SdkTokenRefreshScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalRequestStatusResponse
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.payment.domain.AuthWatchdogLevel
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantEligibility
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentSession
import com.jaac.avoqado_tpv.features.payment.domain.model.RefundReason
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.rutaDePagoEsperaAlLector
import com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.presentation.CobroRemotoDelPos
import com.jaac.avoqado_tpv.features.payment.presentation.PaymentViewModel
import com.jaac.avoqado_tpv.features.payment.presentation.angelpay.TextosNoSeCobro
import com.jaac.avoqado_tpv.features.shift.data.bridgeLegacyLedgerFixture
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    // ───────────── la venta con el armado de `PaymentViewModelTest` (punto 6) ─────────────

    private fun conArmado(armado: ArmadoDelMotor = ArmadoDelMotor(), prueba: ArmadoDelMotor.() -> Unit) {
        try {
            armado.prueba()
        } finally {
            armado.cerrar()
        }
    }

    /**
     * El cobro con el motor que pide tarjeta y se queda leyendo hasta que alguien lo corta: entonces [final] (de entrada, «No se
     * cobró»), y el corte contesta [corte]. Como el `cobrar` de verdad, la venta sigue aunque la pantalla muera (`NonCancellable`).
     */
    private fun ArmadoDelMotor.cobroQueEsperaElCorte(
        final: FinalDelMotor = FinalDelMotor.NoSeCobro,
        corte: ResultadoDelCorte = ResultadoDelCorte.CORTADO,
    ): CompletableDeferred<FinalDelMotor> {
        val fin = CompletableDeferred<FinalDelMotor>()
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.PideTarjeta)
            withContext(NonCancellable) { fin.await() }
        }
        coEvery { cobro.cortar() } coAnswers { fin.complete(final); corte }
        return fin
    }

    private fun ArmadoDelMotor.sinFila() =
        coVerify(exactly = 0) { ledger.openAttemptForShift(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

    @Test fun `f cada entrada del SDK da su texto`() {
        assumeElMotorSeOfrece()
        val textos = mapOf("msi" to TextosDelMotor.SIN_MESES, "msi de la tablet" to TextosDelMotor.SIN_MESES)
        val entradas: List<Pair<String, ArmadoDelMotor.() -> Unit>> = listOf(
            "msi" to { metodoDePago(); vm.startPayment("100.00", 3) },
            "msi de la tablet" to { vm.setSocketPaymentSource("SOCKET", "req-1"); metodoDePago(); vm.startPayment("100.00", 3) },
        )
        for ((nombre, entrada) in entradas) conArmado {
            entrada()
            val error = esperarError()
            assertEquals(nombre, textos.getValue(nombre), error.message)
            assertFalse(nombre, error.canRetry)
            assertTrue(nombre, error.showCashFallback)
            assertEquals(nombre, "100.00", error.context?.amount)
            assertFalse(nombre, vm.isPaymentInProgress.value)
            sinFila()
            coVerify(exactly = 0) { lector.awaitInitialization(any()) }
            if (nombre == "msi de la tablet") {
                verify(exactly = 1) { socket.emitTerminalPaymentResult("req-1", "failed", any(), any(), any(), any(), any(), any(), any(), any()) }
            } else {
                // Fuera del POS, «Cobrar en Efectivo» registra el mismo importe sin tocar el SDK.
                val contexto = slot<PaymentContext>()
                vm.processCashPaymentFromError(error.context)
                coVerify(timeout = 5_000) {
                    registrarPago(context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
                }
                assertEquals(nombre, 0, BigDecimal("100.00").compareTo(contexto.captured.amount))
            }
            verify { delSdk wasNot Called }
        }
        // Con el lector del motor tampoco devuelve el SDK: una venta que no es del motor se dice y no se intenta.
        conArmado {
            vm.startRefund(
                PaymentContext.RefundPayment(
                    venueId = ArmadoDelMotor.VENUE, staffId = "staff-1", amount = BigDecimal("50.00"), tip = BigDecimal.ZERO,
                    originalPaymentId = "pay-001", originalOrderId = null, originalTotalAmount = BigDecimal("50.00"),
                    refundReason = RefundReason.CUSTOMER_REQUEST, merchantAccountId = ArmadoDelMotor.CUENTA,
                    blumonSerialNumber = ArmadoDelMotor.SERIE, originalOperationNumber = 75_656,
                ),
            )
            val error = esperarError()
            assertEquals(TextosDeLaDevolucion.NO_DESDE_AQUI, error.message)
            assertFalse(error.canRetry)
            coVerify(exactly = 0) { refundQueue.enqueueClaimed(any(), any()) }
            verify { delSdk wasNot Called }
        }
    }

    @Test fun `g sin afiliacion o sin cache no se pudo preparar`() {
        val configs = listOf(
            ArmadoDelMotor.configConElMotor(cuentas = emptyList()),
            null,
        )
        for (config in configs) conArmado {
            this.config = config
            metodoDePago()
            vm.startPayment("100.00")
            val error = esperarError()
            assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
            assertFalse(error.canRetry)
            assertTrue(error.showCashFallback)
            sinFila()
            verify { delSdk wasNot Called }
        }
    }

    @Test fun `h pago rapido elegible cobra con el motor sin esperar al SDK`() = cobraConElMotor(bandera = true)

    /** Hito 3, entrega 4: apagarlo no deja a la terminal sin cobrar; este proceso sigue con el motor hasta reiniciar. */
    @Test fun `h2 apagado con el lector del motor sigue cobrando con el motor`() = cobraConElMotor(bandera = false)

    private fun cobraConElMotor(bandera: Boolean) = conArmado {
        assumeElMotorSeOfrece()
        config = ArmadoDelMotor.configConElMotor(bandera)
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.PideTarjeta)
            FinalDelMotor.NoSeCobro
        }
        metodoDePago()
        vm.startPayment("100.00")

        val error = esperarError()
        assertEquals(TextosNoSeCobro.TITULO, error.message)
        val solicitud = slot<SolicitudDeVenta>()
        coVerify(exactly = 1) { cobro.cobrar(capture(solicitud), any(), any()) }
        assertEquals(1, fabricados)
        assertTrue(esFolioDelMotor(folio()))
        assertEquals(folio(), solicitud.captured.id.valor)
        assertEquals(10_000L, solicitud.captured.importeCentavos)
        assertEquals(Origen.LOCAL_SIN_SOLICITUD, solicitud.captured.origen)
        coVerify(exactly = 0) { lector.awaitInitialization(any()) }
        coVerify(exactly = 0) { multiMerchant.ensureEffectivelyActive(any(), any()) }
        verify { delSdk wasNot Called } // incluye StopDetectCard: `stopCardPollingBeforeEmv` no corrió
    }

    /** Ronda 1 (I1): el motor contestó sin tomar el toque (TerminalOcupada): a los 60 s el vigía no pinta encima del «No se cobró». */
    @Test fun `el vigia no pisa un no se cobro que el motor contesto sin tomar el toque`() = conArmado {
        assumeElMotorSeOfrece()
        coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.NoSeCobro // el doble nunca toca el toque: sigue PREPARANDO
        metodoDePago()
        vm.startPayment("100.00")
        assertEquals(TextosNoSeCobro.TITULO, esperarError().message)

        principal.scheduler.advanceTimeBy(61_000)
        Thread.sleep(100)
        assertEquals(TextosNoSeCobro.TITULO, (vm.state.value as? PaymentState.Error)?.message)
    }

    @Test fun `i cancelar, atras y el cancel del POS no detienen el SDK`() {
        assumeElMotorSeOfrece()
        // Ronda 1 (D): con el corte limpio, cada salida va a donde va hoy desde «Acerque la tarjeta»: «Cancelar» a cancelado y la
        // flecha a «Método de pago». Sin pantalla de error y sin un segundo toque.
        val salidas: List<Triple<String, PaymentViewModel.() -> Unit, (PaymentState) -> Boolean>> = listOf(
            Triple("cancelar", { cancelPayment() }, { it is PaymentState.Cancelled }),
            Triple("atras", { assertTrue(goBackOneStep()) }, { it is PaymentState.SelectingMerchant }),
        )
        for ((nombre, salida, destino) in salidas) conArmado {
            cobroQueEsperaElCorte()
            metodoDePago()
            vm.startPayment("100.00")
            esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }
            vm.salida()

            esperar("$nombre va a donde va hoy") { destino(vm.state.value) }
            assertNull(nombre, folio())
            assertFalse(nombre, vm.isPaymentInProgress.value)
            coVerify(exactly = 1) { cobro.cortar() }
            verify { delSdk wasNot Called }
        }
        // Ronda 1 (E), la mitad «no viva» de K13: el final del motor ya se pintó y su flujo terminó; «Cancelar» hace el descarte de
        // hoy, sin cortar y sin el SDK.
        conArmado {
            coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.Rechazado("NO AUTORIZADO")
            metodoDePago()
            vm.startPayment("100.00")
            esperarError()
            esperar("el flujo terminó") { flujo()?.isCompleted == true }
            val folio = checkNotNull(folio())

            vm.cancelPayment()

            esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
            // Task 16: el folio del motor no tiene fila de la app que descartar; su rechazo ya es la evidencia.
            coVerify(exactly = 0) { ledger.markDiscardedBeforeCharge(folio, any()) }
            coVerify(exactly = 0) { cobro.cortar() }
            verify { delSdk wasNot Called }
        }
        // El cancel del POS aceptado: con el lector del motor no se detiene nada; el testigo del SDK sí lo detiene (lo de hoy).
        for (dueno in listOf(DuenoDelLector.MOTOR, DuenoDelLector.SDK)) conArmado(ArmadoDelMotor(dueno)) {
            vm.setSocketPaymentSource("SOCKET", "req-1")
            vm.manejarCancelacionRemota(SocketEvent.TerminalPaymentCancel("req-1", "pos", "2026-12-02T00:00:00Z", "ACCEPTED"))
            assertEquals(CobroRemotoDelPos.CANCELADO_POR_EL_POS, (vm.state.value as PaymentState.Error).message)
            if (dueno == DuenoDelLector.MOTOR) {
                verify { delSdk wasNot Called }
            } else {
                coVerify(timeout = 2_000, exactly = 1) { stopDetect.runInfallible(any<StopDetectCardParams>()) }
            }
        }
    }

    @Test fun `j con el lector del SDK la afiliacion en cache no cambia nada`() = conArmado(ArmadoDelMotor(DuenoDelLector.SDK)) {
        // El camino de hoy se detiene en su propia alineación de la cuenta: aquí sólo importa quién se llamó antes.
        coEvery { multiMerchant.ensureEffectivelyActive(any(), any()) } returns Result.failure(IllegalStateException("prueba"))
        metodoDePago()
        vm.startPayment("100.00")

        esperarError()
        coVerify(exactly = 1) { lector.awaitInitialization(antesDeUsarElLector = true) }
        coVerify(exactly = 0) { motorDelProceso.motor(any()) }
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        assertEquals(0, fabricados)
        assertFalse(esFolioDelMotor(folio()))
    }

    @Test fun `k sin red no se elige y el folio es el de hoy`() {
        mockkStatic("com.jaac.avoqado_tpv.features.cobropropio.EleccionDelMotorKt")
        try {
            val entradas: List<PaymentViewModel.() -> Unit> = listOf(
                { submitAmountConPropinaYaElegida("100.00", 1_000) },
                { submitAmount("100.00") },
                { submitAmount("100.00", orderId = "cm1orden0001") },
            )
            for (entrada in entradas) conArmado {
                metodoDePago(entrada)
                conRed = false
                vm.startPayment("100.00")

                val error = esperarError()
                assertEquals(CobroRemotoDelPos.textoSinRedAntesDeCobrar(null), error.message)
                assertTrue(error.canRetry)
                assertTrue(error.showCashFallback)
                val folio = checkNotNull(folio())
                assertFalse(esFolioDelMotor(folio))
                UUID.fromString(folio) // el folio del SDK: un UUID
                sinFila()
                verify { delSdk wasNot Called }
            }
            verify(exactly = 0) { eleccionDelMotor(any(), any(), any(), any(), any(), any()) }
        } finally {
            unmockkStatic("com.jaac.avoqado_tpv.features.cobropropio.EleccionDelMotorKt")
        }
    }

    /** hz:6e9bf65f:D1: el SERVIDOR callado con el folio del motor ya puesto: el efectivo estrena el suyo (un UUID), nunca el del motor. */
    @Test fun `el servidor callado ofrece efectivo y ese efectivo no lleva el folio del motor`() {
        assumeElMotorSeOfrece()
        val callado = legacyShiftBoundaryFixture().also { repo ->
            every { repo.isShiftSystemEnabled() } returns true
            coEvery { repo.getCurrentShift(any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Error(
                com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.net.SocketTimeoutException("timeout")),
            )
            coEvery { repo.getCachedOpenShift(any()) } returns mockk(relaxed = true) {
                every { id } returns "caja-1"
                every { status } returns com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN
            }
        }
        conArmado(ArmadoDelMotor(turnos = callado)) {
            metodoDePago()
            vm.startPayment("100.00")

            val error = esperarError()
            assertTrue(error.message, error.message.contains("Sin conexión con el servidor"))
            assertFalse(error.showOpenShiftButton)
            assertTrue(esFolioDelMotor(folio()))
            coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }

            val contexto = slot<PaymentContext>()
            vm.processCashPaymentFromError(error.context)
            coVerify(timeout = 5_000) {
                registrarPago(context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
            }
            UUID.fromString(contexto.captured.idempotencyKey)
            assertEquals(0, BigDecimal("100.00").compareTo(contexto.captured.amount))
            verify { delSdk wasNot Called }
        }
    }

    @Test fun `l una excepcion antes de cobrar no se pudo preparar`() = conArmado {
        vm.fabricaDelCobro = { _, _ -> throw IllegalStateException("prueba") }
        metodoDePago()
        vm.startPayment("100.00")

        val error = esperarError()
        assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
        assertFalse(error.canRetry)
        assertFalse(error.message.contains("inesperado"))
        verify { delSdk wasNot Called }
    }

    /**
     * Revisión final A2 (la raíz): con una caja que el registrador nunca aceptaría (`MANAGED` sin su sesión), la venta no entra al
     * motor: «No se pudo preparar el cobro.» y nada sale al banco. Así ningún aprobado nace sin quien lo registre.
     */
    @Test fun `una venta cuyo contexto no se podria registrar no entra al motor`() = conArmado(ArmadoDelMotor(turnos = cajaSinSesion())) {
        coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.NoSeCobro
        metodoDePago()
        vm.startPayment("100.00")

        val error = esperarError()
        assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        verify { delSdk wasNot Called }
    }

    private fun cajaSinSesion(): ShiftRepository = mockk<ShiftRepository>(relaxed = true).also { repo ->
        coEvery { repo.guardarNuevaObligacionDeCaja<Any?>(any(), any(), any(), any()) } coAnswers {
            arg<suspend (ShiftBelonging) -> Any?>(3).invoke(ShiftBelonging("MANAGED"))
        }
        coEvery { repo.restaurarContextoDelIntento(any()) } answers { firstArg() }
    }

    @Test fun `l una excepcion tras Autorizando sale por la fila con el mismo reloj`() {
        assumeElMotorSeOfrece()
        mockkStatic("com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotorKt")
        try {
            conArmado {
                val relojDelCobro = slot<RelojDelCobro>()
                coEvery { cobro.cobrar(any(), capture(relojDelCobro), any()) } coAnswers {
                    thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.PideTarjeta)
                    thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.Autorizando)
                    throw IllegalStateException("prueba")
                }
                var relojDeLaSalida: RelojDelCobro? = null
                var flujoTerminado: Boolean? = null
                coEvery { salidaPorLaFilaDelMotor(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    relojDeLaSalida = secondArg()
                    flujoTerminado = thirdArg()
                    FinalDelMotor.NoSePudo(antesDelBanco = false)
                }
                metodoDePago()
                vm.startPayment("100.00")

                val error = esperarError()
                assertEquals(TextosDelMotor.NO_SE_PUDO_TERMINAR, error.message)
                assertFalse(error.message.contains("inesperado"))
                assertSame(relojDelCobro.captured, relojDeLaSalida)
                assertEquals(false, flujoTerminado)
                verify { delSdk wasNot Called }
            }
        } finally {
            unmockkStatic("com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotorKt")
        }
    }

    /**
     * Task 16 (rutas A7): `cobrar` lanza sin que el motor haya tomado el toque: el toque no se queda pendiente, así que a los 60 s
     * el vigía no pinta «No se pudo preparar» encima del final que ya salió por la fila.
     */
    @Test fun `a7 una excepcion de cobrar no deja el toque pendiente`() {
        assumeElMotorSeOfrece()
        mockkStatic("com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotorKt")
        try {
            conArmado {
                coEvery { cobro.cobrar(any(), any(), any()) } throws IllegalStateException("prueba")
                coEvery { salidaPorLaFilaDelMotor(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
                    FinalDelMotor.NoSePudo(antesDelBanco = false)
                metodoDePago()
                vm.startPayment("100.00")
                val pintado = esperarError()
                assertEquals(TextosDelMotor.NO_SE_PUDO_TERMINAR, pintado.message)

                principal.scheduler.advanceTimeBy(61_000)
                Thread.sleep(100)
                assertSame("el vigía no pintó encima", pintado, vm.state.value)
            }
        } finally {
            unmockkStatic("com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotorKt")
        }
    }

    @Test fun `m al morir la pantalla la venta viva del motor se corta una vez`() = conArmado {
        assumeElMotorSeOfrece()
        cobroQueEsperaElCorte()
        metodoDePago()
        vm.startPayment("100.00")
        esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }

        morir()

        coVerify(timeout = 2_000, exactly = 1) { cobro.cortar() }
        verify { delSdk wasNot Called }
    }

    @Test fun `n tras morir la pantalla un Autorizando tardio no prende el cobro en curso`() = conArmado {
        assumeElMotorSeOfrece()
        val tardio = CompletableDeferred<Unit>()
        val fin = CompletableDeferred<FinalDelMotor>()
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            val alPaso = thirdArg<(PasoDelMotor) -> Unit>()
            alPaso(PasoDelMotor.PideTarjeta)
            withContext(NonCancellable) { // como el `cobrar` de verdad: la venta sigue aunque la pantalla muera
                tardio.await()
                alPaso(PasoDelMotor.Autorizando)
                fin.await()
            }
        }
        coEvery { cobro.cortar() } returns ResultadoDelCorte.YA_SALIO
        metodoDePago()
        vm.startPayment("100.00")
        esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }

        morir()
        coVerify(timeout = 2_000, exactly = 1) { cobro.cortar() }
        tardio.complete(Unit)

        esperar("el Autorizando tardío llegó") { vm.state.value is PaymentState.Processing }
        assertFalse(estadoDelCobro.isCharging())
        fin.complete(FinalDelMotor.Rechazado("NO AUTORIZADO"))
        esperar("el flujo terminó") { flujo()?.isCompleted == true }
        assertFalse(estadoDelCobro.isCharging())
        assertTrue("con la pantalla muerta el final no se pinta", vm.state.value is PaymentState.Processing)
    }

    @Test fun `o el corte limpio con no se pudo preparar tambien cancela, y si ya salio al banco se ve el final del motor`() {
        assumeElMotorSeOfrece()
        // El motor también cierra un corte limpio con «No se pudo preparar el cobro.»: nada llegó al banco.
        conArmado {
            cobroQueEsperaElCorte(final = FinalDelMotor.NoSePudo(antesDelBanco = true))
            metodoDePago()
            vm.startPayment("100.00")
            esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }

            vm.cancelPayment()

            esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
            assertNull(folio())
            verify { delSdk wasNot Called }
        }
        // La venta ya había salido al banco (YA_SALIO): el final real del motor, aunque diga lo mismo que un corte limpio.
        conArmado {
            cobroQueEsperaElCorte(corte = ResultadoDelCorte.YA_SALIO)
            metodoDePago()
            vm.startPayment("100.00")
            esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }

            vm.cancelPayment()

            assertEquals(TextosNoSeCobro.TITULO, esperarError().message)
            coVerify(exactly = 1) { cobro.cortar() }
            verify { delSdk wasNot Called }
        }
    }

    /** Bloque 2 · T20: `NoSeCobroPor` sale por donde sale `NoSeCobro`: con su texto y, si la cajera lo cortó limpio, a donde va hoy. */
    @Test fun `p un no se cobro con su causa pinta su texto, y con el corte limpio cancela como hoy`() {
        assumeElMotorSeOfrece()
        val final = FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.NIP_NO_TECLEADO)
        conArmado {
            coEvery { cobro.cobrar(any(), any(), any()) } returns final
            metodoDePago()
            vm.startPayment("100.00")

            val error = esperarError()
            assertEquals("No se cobró: no se tecleó el NIP", error.message)
            assertTrue(error.canRetry)
            verify { delSdk wasNot Called }
        }
        conArmado {
            cobroQueEsperaElCorte(final = final)
            metodoDePago()
            vm.startPayment("100.00")
            esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }

            vm.cancelPayment()

            esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
            assertNull(folio())
            verify { delSdk wasNot Called }
        }
    }

    /**
     * Bloque 2 · T21: al lector colgado sólo lo suelta un proceso nuevo: con él, «Reiniciar» en vez de «Reintentar»; con lo demás, no. Y
     * sólo con ese botón en pantalla la terminal sigue apartada: un cobro de la tablet se la llevaría. El dinero se suelta con todas.
     */
    @Test fun `k el estado que pinta un lector colgado trae el boton Reiniciar y ningun cobro del POS se lo lleva`() {
        assumeElMotorSeOfrece()
        for (causa in CausaDelNoSeCobro.entries) conArmado {
            coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
                estadoDelCobro.setCharging(true) // la ventana del dinero, abierta: la cierra el final
                FinalDelMotor.NoSeCobroPor(causa)
            }
            metodoDePago()
            vm.startPayment("100.00")

            val error = esperarError()
            assertEquals(textoDeLaCausa(causa), error.message)
            assertEquals("$causa", causa == CausaDelNoSeCobro.REINICIAR, error.showRestartButton)
            assertEquals("$causa", causa != CausaDelNoSeCobro.REINICIAR, error.canRetry)
            esperar("el flujo terminó") { flujo()?.isCompleted == true }
            assertEquals("$causa", causa == CausaDelNoSeCobro.REINICIAR, estadoDelCobro.isChargeAttemptActive())
            assertFalse("$causa", estadoDelCobro.isCharging())
        }
    }

    /** Si la marca se quedara arriba sin esa pantalla, la terminal rechazaría los cobros de la tablet hasta reiniciar la app. */
    @Test fun `k2 al salir de la pantalla con Reiniciar la terminal deja de estar apartada`() {
        assumeElMotorSeOfrece()
        val salidas: List<Pair<String, ArmadoDelMotor.() -> Unit>> = listOf(
            "la flecha" to { vm.resetPayment() },
            "la pantalla se va" to { morir() },
        )
        for ((nombre, salir) in salidas) conArmado {
            coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.REINICIAR)
            metodoDePago()
            vm.startPayment("100.00")
            assertTrue(nombre, esperarError().showRestartButton)
            esperar("el flujo terminó") { flujo()?.isCompleted == true }
            assertTrue(nombre, estadoDelCobro.isChargeAttemptActive())

            salir()

            assertFalse(nombre, estadoDelCobro.isChargeAttemptActive())
        }
    }

    // ───────────── C14 (Task 16): la venta espera a que el motor quede libre ─────────────

    /** El cobro con el motor que pide la tarjeta y se queda ahí hasta que alguien lo corta. */
    private fun ArmadoDelMotor.cobroQuePideTarjeta(flujoAntesQueElCorte: Boolean = false) {
        val fin = CompletableDeferred<FinalDelMotor>()
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.PideTarjeta)
            withContext(NonCancellable) { fin.await() }
        }
        coEvery { cobro.cortar() } coAnswers {
            fin.complete(FinalDelMotor.NoSeCobro)
            // El flujo de la venta sigue en su hilo (IO) en cuanto `cobrar` regresa: aquí se le da tiempo de terminar ANTES de
            // que este corte conteste, que es el peor orden posible para quien pidió el corte.
            if (flujoAntesQueElCorte) {
                val limite = System.currentTimeMillis() + 500
                while (vm.state.value is PaymentState.DetectingCard && System.currentTimeMillis() < limite) Thread.sleep(10)
            }
            ResultadoDelCorte.CORTADO
        }
    }

    private fun ArmadoDelMotor.esperarAlAnterior(): PaymentState.Processing {
        esperar("la espera de la venta anterior") {
            (vm.state.value as? PaymentState.Processing)?.message == TextosDelMotor.TERMINANDO_EL_ANTERIOR
        }
        return vm.state.value as PaymentState.Processing
    }

    @Test fun `la segunda venta espera a que el motor quede libre`() = conArmado {
        assumeElMotorSeOfrece()
        coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.NoSeCobro
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        metodoDePago()
        vm.startPayment("100.00")

        val estado = esperarAlAnterior()
        assertEquals("Terminando el cobro anterior\u2026", estado.message)
        assertTrue("«Cancelar» desde el inicio", estado.cancelable)
        assertEquals(AuthWatchdogLevel.NONE, estado.watchdogLevel) // sin colores de error
        assertFalse(estadoDelCobro.isCharging())
        Thread.sleep(200)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }

        ocupacionDelMotor.value = Ocupacion.LIBRE
        coVerify(timeout = 5_000, exactly = 1) { cobro.cobrar(any(), any(), any()) }
        assertEquals(TextosNoSeCobro.TITULO, esperarError().message) // el final del motor, nunca `TerminalOcupada`
        verify { delSdk wasNot Called }
    }

    @Test fun `cancelar mientras espera al anterior regresa sin mandar nada`() = conArmado {
        assumeElMotorSeOfrece()
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        metodoDePago()
        vm.startPayment("100.00")
        esperarAlAnterior()

        vm.cancelPayment()

        esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
        ocupacionDelMotor.value = Ocupacion.LIBRE
        Thread.sleep(200)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        sinFila()
        verify { delSdk wasNot Called }
    }

    /** C14: al vencer la espera (el plazo del toque) nunca entra al motor: «No se pudo preparar el cobro.». */
    @Test fun `la espera del anterior vence con el plazo del toque`() = conArmado {
        assumeElMotorSeOfrece()
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        metodoDePago()
        vm.startPayment("100.00")
        esperarAlAnterior()
        principal.scheduler.advanceTimeBy(61_000)
        val error = esperarError()
        assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        sinFila()
    }

    /**
     * El corte que contesta antes de que «Cancelar» termine de anotarlo (aquí, todo en el mismo hilo) también es un corte limpio:
     * la venta regresa al monto y nunca pinta «No se cobró». Antes era una carrera que dependía de en qué hilo seguía el flujo.
     */
    @Test fun `un corte que contesta al instante sigue siendo un corte limpio`() =
        // El alcance corre el corte en el hilo que lo pide: contesta antes de que `cancelPayment` regrese.
        conArmado(ArmadoDelMotor(despachoDelAlcance = Executor { it.run() }.asCoroutineDispatcher())) {
            assumeElMotorSeOfrece()
            cobroQuePideTarjeta(flujoAntesQueElCorte = true)
            metodoDePago()
            vm.startPayment("100.00")
            esperar("pide tarjeta") { vm.state.value is PaymentState.DetectingCard }
            vm.cancelPayment()
            esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
            coVerify(exactly = 1) { cobro.cortar() }
        }

    @Test fun `el efectivo no espera a que el motor quede libre`() = conArmado {
        assumeElMotorSeOfrece()
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        metodoDePago()
        vm.startPayment("100.00")
        esperarAlAnterior()
        vm.cancelPayment()
        esperar("cancelado") { vm.state.value is PaymentState.Cancelled }

        metodoDePago()
        vm.processCashPayment("100.00")

        coVerify(timeout = 5_000) {
            registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        }
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) } // el efectivo no pasa por el motor
        verify { delSdk wasNot Called }
    }

    /**
     * Revisión de la Task 16 (P2): «Terminando el cobro anterior…» sólo cuando el motor termina una venta anterior. Calentándose al
     * abrir la app o cobrando, la venta espera igual (con «Cancelar») pero con el texto de la preparación.
     */
    @Test fun `el texto del cobro anterior solo cuando lo hay`() = conArmado {
        assumeElMotorSeOfrece()
        coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.NoSeCobro
        ocupacionDelMotor.value = Ocupacion.PREPARANDO_TERMINAL
        metodoDePago()
        vm.startPayment("100.00")

        esperar("espera al motor") { (vm.state.value as? PaymentState.Processing)?.cancelable == true }
        assertEquals("Iniciando pago...", (vm.state.value as PaymentState.Processing).message)
        ocupacionDelMotor.value = Ocupacion.COBRANDO
        Thread.sleep(200)
        assertEquals("Iniciando pago...", (vm.state.value as PaymentState.Processing).message)
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        assertTrue(esperarAlAnterior().cancelable)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }

        ocupacionDelMotor.value = Ocupacion.LIBRE
        coVerify(timeout = 5_000, exactly = 1) { cobro.cobrar(any(), any(), any()) }
    }

    /** Revisión de la Task 19: cancelar durante la espera y luego otro estado del motor no repinta la espera sobre «Cancelado». */
    @Test fun `la espera no repinta una venta cancelada`() = conArmado {
        assumeElMotorSeOfrece()
        ocupacionDelMotor.value = Ocupacion.PREPARANDO_TERMINAL
        metodoDePago()
        vm.startPayment("100.00")
        esperar("espera al motor") { (vm.state.value as? PaymentState.Processing)?.cancelable == true }

        vm.cancelPayment()
        esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
        ocupacionDelMotor.value = Ocupacion.COBRANDO
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        Thread.sleep(300)

        assertTrue("sigue cancelada: ${vm.state.value}", vm.state.value is PaymentState.Cancelled)
        ocupacionDelMotor.value = Ocupacion.LIBRE
        Thread.sleep(200)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
    }

    /** Revisión de la Task 16 (P1): un folio del motor sin su toque no tiene evidencia de que nada salió al banco: no lo afirma. */
    @Test fun `un folio del motor sin su toque no afirma que nada salio al banco`() = conArmado {
        assumeElMotorSeOfrece()
        ocupacionDelMotor.value = Ocupacion.TERMINANDO_ANTERIOR
        metodoDePago()
        vm.startPayment("100.00")
        esperarAlAnterior()
        val campo = { nombre: String -> PaymentViewModel::class.java.getDeclaredField(nombre).apply { isAccessible = true } }
        campo("toqueDelMotor").set(vm, null)

        vm.cancelPayment()

        // Sin evidencia no regresa al monto como «nada salió»: sale por la fila del motor, sin «Cobrar en Efectivo».
        val error = esperarError()
        assertFalse(error.showCashFallback)
        assertNull(campo("negativeOutcomeEvidence").get(vm))
        ocupacionDelMotor.value = Ocupacion.LIBRE
        Thread.sleep(200)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
    }

    // ───────────── los Rulings ─────────────

    private fun ledgerEnMemoria(): Pair<AvoqadoDatabase, PaymentAttemptLedger> {
        val db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries()
            .setQueryExecutor(Executor { it.run() }).setTransactionExecutor(Executor { it.run() }).build()
        return db to PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))
    }

    /** Task 16: la venta del motor ya no abre fila en payment_attempts; la del SDK la abre como hoy, sin la marca del motor. */
    @Test fun `la venta del motor no abre fila en payment_attempts, y la de hoy si`() {
        for (dueno in listOf(DuenoDelLector.MOTOR, DuenoDelLector.SDK)) {
            val (db, ledger) = ledgerEnMemoria()
            try {
                conArmado(ArmadoDelMotor(dueno, ledgerReal = ledger)) {
                    coEvery { cobro.cobrar(any(), any(), any()) } returns FinalDelMotor.NoSeCobro
                    coEvery { multiMerchant.ensureEffectivelyActive(any(), any()) } returns Result.failure(IllegalStateException("prueba"))
                    metodoDePago()
                    vm.startPayment("100.00")
                    esperarError()

                    val fila = runBlocking { db.paymentAttemptDao().getById(checkNotNull(folio())) }
                    if (dueno == DuenoDelLector.MOTOR) {
                        assertNull(dueno.name, fila)
                    } else {
                        assertNotNull(dueno.name, fila)
                        assertFalse(dueno.name, fila!!.esDelMotor())
                    }
                }
            } finally {
                db.close()
            }
        }
    }

    @Test fun `cancelar mientras se arma el motor no lee tarjeta ni reserva`() = conArmado {
        assumeElMotorSeOfrece()
        val armado = CompletableDeferred<MotorDeCobro?>()
        coEvery { motorDelProceso.motor(any()) } coAnswers { armado.await() }
        metodoDePago()
        vm.startPayment("100.00")
        coVerify(timeout = 5_000) { motorDelProceso.motor(any()) }
        val folio = checkNotNull(folio())

        vm.cancelPayment()
        armado.complete(motor)

        // Task 16: «Cancelar» vence el toque del folio antes de que el motor lo tome (el motor contestaría `Cortado`): eso prueba
        // que nada salió, y la venta regresa al monto como hoy; nunca una pantalla trabada ni un plazo corriendo.
        esperar("cancelado") { vm.state.value is PaymentState.Cancelled }
        Thread.sleep(200) // la corrutina de la reserva ya despertó y salió
        assertFalse(vm.isPaymentInProgress.value)
        sinFila()
        assertEquals(0, fabricados)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        assertNull(ventaDelMotor())
        verify { delSdk wasNot Called }
    }

    /** H4: el vigía de 60 s arranca en el toque; si la preparación no llega al motor, a los 60 s «No se pudo preparar el cobro.». */
    @Test fun `la preparacion que no llega al motor vence a los 60 s del toque`() = conArmado {
        assumeElMotorSeOfrece()
        coEvery { motorDelProceso.motor(any()) } coAnswers { awaitCancellation() }
        metodoDePago()
        vm.startPayment("100.00")
        coVerify(timeout = 5_000) { motorDelProceso.motor(any()) }
        principal.scheduler.advanceTimeBy(59_000)
        Thread.sleep(100)
        assertFalse(vm.state.value is PaymentState.Error)
        principal.scheduler.advanceTimeBy(2_000)
        val error = esperarError()
        assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
        assertFalse(error.canRetry)
        assertTrue(error.showCashFallback)
        esperar("sin cobro en curso") { !vm.isPaymentInProgress.value }
        sinFila()
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        verify { delSdk wasNot Called }
    }

    /**
     * Revisión final C1 (a): si la preparación no suelta al cancelarla (una escritura que no se puede interrumpir), el vigía la
     * espera a lo más 5 s y pinta igual: la cajera no se queda en «Procesando…».
     */
    @Test fun `el vigia pinta aunque la preparacion no suelte al cancelarla`() = conArmado {
        assumeElMotorSeOfrece()
        val suelta = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { motorDelProceso.motor(any()) } coAnswers {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { suelta.await() }
            awaitCancellation()
        }
        try {
            metodoDePago()
            vm.startPayment("100.00")
            coVerify(timeout = 5_000) { motorDelProceso.motor(any()) }
            principal.scheduler.advanceTimeBy(61_000)
            Thread.sleep(100)
            assertFalse("todavía espera a la preparación", vm.state.value is PaymentState.Error)
            principal.scheduler.advanceTimeBy(5_000)
            val error = esperarError()
            assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
            esperar("sin cobro en curso") { !vm.isPaymentInProgress.value }
            coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        } finally {
            suelta.complete(Unit)
        }
    }

    @Test fun `con el motor sin armar se ve no se pudo preparar y el efectivo cobra con su propio folio`() = conArmado {
        coEvery { motorDelProceso.motor(any()) } returns null
        metodoDePago()
        vm.startPayment("100.00")

        val error = esperarError()
        assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error.message)
        assertFalse(error.canRetry)
        assertTrue(error.showCashFallback)
        assertFalse(vm.isPaymentInProgress.value)
        sinFila()

        val contexto = slot<PaymentContext>()
        vm.processCashPaymentFromError(error.context)
        coVerify(timeout = 5_000) {
            registrarPago(context = capture(contexto), cardDetails = any(), authorizationNumber = any(), referenceNumber = any())
        }
        assertFalse(esFolioDelMotor(contexto.captured.idempotencyKey))
        verify { delSdk wasNot Called }
    }
}

/**
 * El armado de `PaymentViewModelTest` para la rama del motor (Task 7, punto 6): el VM real (sabor sandbox, K14) con su
 * `MotorDelProceso` y la caché del /config. Con el dueño MOTOR los diez casos de uso del SDK son dobles ESTRICTOS (cualquier llamada
 * lanza) y [delSdk] los junta para `verify { delSdk wasNot Called }`; con el dueño SDK son relajados (lo de hoy).
 * Datos de prueba del repo público: serie física `1234567890`, serie Blumon `SERIE00099`, posId `4321`, cuenta `cm1caja0001`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ArmadoDelMotor(
    val dueno: DuenoDelLector = DuenoDelLector.MOTOR,
    ledgerReal: PaymentAttemptLedger? = null,
    registro: RecordPaymentUseCase? = null,
    despachoDelAlcance: CoroutineDispatcher = Dispatchers.IO,
    /** Task 16: la Caja del VM (la de verdad sobre una base, en `SinFilaDeLaAppTest`). */
    val turnos: ShiftRepository = legacyShiftBoundaryFixture(),
    /** Hito 3: la cola de devoluciones (la de verdad sobre una base, en `DevolverConElMotorTest`). */
    val refundQueue: RefundQueueRepository = mockk(relaxed = true),
    /** Quien registra los aprobados del motor; `null` = la prueba no lo mira. */
    val recuperacion: LedgerApprovalRecovery? = null,
) {
    /** Task 16: `isAuthenticated()` del VM; `false` = la sesión se cerró antes de registrar. */
    @Volatile var autenticado = true

    @Volatile var config: TerminalConfigData? = configConElMotor()

    /** La de verdad (arranca conectada), como en `SoloEfectivoSinRedTest`: apagarla es apagar internet y el SERVIDOR. */
    val conexion = ConnectionStateManager()
    var conRed: Boolean = true
        set(valor) {
            field = valor
            conexion.setInternetConnected(valor)
            conexion.setServerConnected(valor)
        }

    private val delMotor = dueno == DuenoDelLector.MOTOR
    private inline fun <reified T : Any> sdk(): T = mockkClass(T::class, relaxed = !delMotor)

    val initializer: InitializerUseCase = sdk()
    val insertInit: InsertInitUseCase = sdk()
    val getInitData: GetInitDataUseCase = sdk()
    val preTrans: PreTransUseCase = sdk()
    val startDetect: StartDetectCardUseCase = sdk()
    val stopDetect: StopDetectCardUseCase = sdk()
    val saleCtls: SaleCtlsUseCase = sdk()
    val saleIcc: SaleIccUseCase = sdk()
    val cancelIcc: CancelIccUseCase = sdk()
    val validateCancel: ValidateCancelUseCase = sdk()

    /** Los diez del SDK (punto 6). */
    val delSdk: List<Any> = listOf(initializer, insertInit, getInitData, preTrans, startDetect, stopDetect, saleCtls, saleIcc, cancelIcc, validateCancel)

    val lector: InitializationManager = mockk(relaxed = true) {
        every { lectorDelMotor() } returns delMotor
        every { isInitialized } returns MutableStateFlow(true)
        coEvery { awaitInitialization(any()) } returns Result.success(Unit)
        coEvery { ensureInitialized(any()) } returns Result.success(Unit)
    }

    /** Las filas que abrió el doble del ledger: descartar una que no existe da `false`, como el ledger real. */
    val filas: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val ledger: PaymentAttemptLedger = ledgerReal ?: mockk<PaymentAttemptLedger>(relaxed = true).also { l ->
        coEvery { l.openAttempt(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers { filas.add(firstArg()); true }
        coEvery { l.markKernelEntered(any()) } returns true
        coEvery { l.markDiscardedBeforeCharge(any(), any()) } coAnswers { firstArg<String>() in filas }
        // Como el ledger real: sin fila abierta, `null` (el relajado daría una fila de mentira).
        coEvery { l.leerIntento(any()) } coAnswers { if (firstArg<String>() in filas) mockk(relaxed = true) else null }
        coEvery { l.cercaDeSolicitud(any()) } returns CercaDeSolicitud.LIBRE
        coEvery { l.iniciarEjecucionNoTarjeta(any()) } returns CercaDeSolicitud.LIBRE
        coEvery { l.retencionDelAparato() } returns null
        coEvery { l.retencionDeLaVenta(any()) } returns null
        coEvery { l.hayDineroEnJuegoDeLaVenta(any()) } returns false
        coEvery { l.elMotorApartaLaVenta(any()) } returns false
        bridgeLegacyLedgerFixture(l)
    }

    val registrarPago: RecordPaymentUseCase = registro ?: mockk<RecordPaymentUseCase>(relaxed = true).also { r ->
        coEvery { r(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
            Result.success(recibo())
    }

    val cuenta = MerchantAccount(id = CUENTA, merchantAccountId = CUENTA, serialNumber = SERIE, posId = POS_ID, displayName = "Caja")
    val obtenerCuentas: GetMerchantsUseCase = mockk<GetMerchantsUseCase>(relaxed = true).also {
        every { it.invoke() } returns flowOf(listOf(cuenta))
    }
    val multiMerchant: MultiMerchantSDKManager = mockk(relaxed = true) {
        every { getCurrentMerchant() } returns null
        coEvery { switchMerchant(any()) } returns Result.success(Unit)
        coEvery { ensureEffectivelyActive(any(), any()) } returns Result.success(Unit)
    }
    val socket: SocketManager = mockk(relaxed = true) { every { events } returns MutableSharedFlow() }

    /** Hito 3: la cuenta que se cobra, como la da el SERVIDOR, y su copia en la terminal. */
    val cuentasDelServidor: OrderRepository = mockk(relaxed = true)
    val copiaDeCuentas: OrderSyncCoordinator = mockk(relaxed = true)

    // El motor del proceso: el alcance de la app y un motor que no hace nada por sí solo.
    val alcance = CoroutineScope(SupervisorJob() + despachoDelAlcance)
    // Como el de producción, sus avisos tardíos son un `SharedFlow` que nunca termina: el relajado de MockK terminaría y
    // `salidaPorLaFilaDelMotor` (que espera ahí un `Aprobado` tardío) fallaría con `NoSuchElementException`.
    /** C14: la ocupación del motor que mira el VM antes de `cobrar`. */
    val ocupacionDelMotor = MutableStateFlow(Ocupacion.LIBRE)
    val motor: MotorDeCobro = mockk(relaxed = true) {
        every { resolucionesTardias } returns MutableSharedFlow()
        every { ocupacion } returns ocupacionDelMotor
    }
    val libreta: Libreta = mockk(relaxed = true)
    val motorDelProceso: MotorDelProceso = mockk(relaxed = true) {
        every { alcance } returns this@ArmadoDelMotor.alcance
        every { libreta() } returns this@ArmadoDelMotor.libreta
        coEvery { motor(any()) } returns this@ArmadoDelMotor.motor
        // Hito 3: la libreta de este armado no tiene ventas del motor.
        coEvery { ventaParaDevolver(any()) } returns VentaParaDevolver.No(TextosDeLaDevolucion.NO_DESDE_AQUI)
        coEvery { devolucionQueEstorba(any()) } returns null
    }

    /** Las banderas del cobro en curso de la terminal (la de verdad): las pruebas leen `isCharging()`. */
    val estadoDelCobro = PaymentStateHolder()

    /** Tienda híbrida (P4): lo que sigue a cobrar un folio de «Pedidos por pagar». */
    val despuesDeCobrarFolio: DespuesDeCobrarFolio = mockk(relaxed = true)

    /** El cobro con el motor: un doble que cada prueba guioniza; [fabricados] cuenta las veces que el VM lo armó. */
    val cobro: CobroConElMotor = mockk()
    @Volatile var fabricados = 0

    /** Hito 3: la última pregunta de la pantalla antes de ir al banco (`MotorDeCobro.cobrar`), como se la dio a [cobro]. */
    @Volatile var antesDeEnviar: (suspend () -> Boolean)? = null

    /** El SERVIDOR deja cobrar cualquier solicitud de la tablet, salvo que la prueba diga otra cosa. */
    val attemptApi: TerminalAttemptApiService = mockk {
        coEvery { getRequestStatus(any(), any()) } returns retrofit2.Response.success(TerminalRequestStatusResponse(ejecutable = true))
    }

    private val terminalConfig: TerminalConfigRepository = mockk(relaxed = true) { every { getCachedConfig() } answers { config } }

    /** El `Main` del VM: sus `delay` son virtuales y sólo avanzan si una prueba mueve [principal]`.scheduler` (H4). */
    val principal = UnconfinedTestDispatcher()

    init {
        Dispatchers.setMain(principal)
        mockkObject(TerminalConfig)
        every { TerminalConfig.serialNumber } returns SERIE_FISICA
        every { TerminalConfig.brand } returns "PAX"
        every { TerminalConfig.model } returns "A910S"
        mockkObject(PaymentSyncScheduler)
        every { PaymentSyncScheduler.runNow(any()) } just runs
    }

    val vm: PaymentViewModel by lazy {
        PaymentViewModel(
            preTransUseCase = preTrans,
            startDetectCardUseCase = startDetect,
            stopDetectCardUseCase = stopDetect,
            startEmvTransUseCase = mockk(relaxed = true),
            startCtlssTransUseCase = mockk(relaxed = true),
            getEmvTagUseCase = mockk(relaxed = true),
            completeEmvTransUseCase = mockk(relaxed = true),
            continueConfirmCardUseCase = mockk(relaxed = true),
            setSelectAppCodeUseCase = mockk(relaxed = true),
            saleIccUseCase = saleIcc,
            saleCtlsUseCase = saleCtls,
            cancelIccUseCase = cancelIcc,
            validateCancelUseCase = validateCancel,
            transProcessRepository = mockk(relaxed = true) {
                every { getEventPinDialogStateFlow() } returns MutableStateFlow(mockk(relaxed = true) {
                    every { show } returns false
                    every { dismiss } returns false
                })
                every { getKeyboardPinStateFlow() } returns MutableStateFlow("")
                every { getPinResultFlow() } returns MutableStateFlow(null)
                every { getSelectAppStateFlow() } returns MutableStateFlow(null)
                every { confirmCardReadingFlow() } returns MutableStateFlow(false)
            },
            initializerUseCase = initializer,
            getInitDataUseCase = getInitData,
            insertInitUseCase = insertInit,
            initializationManager = lector,
            getMerchantsUseCase = obtenerCuentas,
            multiMerchantSDKManager = multiMerchant,
            recordPaymentUseCase = registrarPago,
            recordRefundUseCase = mockk(relaxed = true),
            authRepository = mockk(relaxed = true) {
                every { getVenueId() } returns VENUE
                every { getStaffId() } returns "staff-1"
                every { isAuthenticated() } answers { autenticado }
            },
            paymentQueueRepository = mockk(relaxed = true),
            refundQueueRepository = refundQueue,
            printerManager = mockk(relaxed = true),
            socketManager = socket,
            shiftRepository = turnos,
            orderRepository = cuentasDelServidor,
            orderSyncCoordinator = copiaDeCuentas,
            tpvSettingsRepository = mockk(relaxed = true) {
                every { getCurrentSettings() } returns TpvSettings.DEFAULT.copy(showReviewScreen = false, showTipScreen = false)
            },
            verificationUploadManager = mockk(relaxed = true),
            paymentApiService = mockk(relaxed = true),
            apiService = mockk(relaxed = true),
            customerRepository = mockk(relaxed = true),
            secureStorage = mockk(relaxed = true) { every { getSerialNumber() } returns SERIE_FISICA },
            modulesRepository = mockk(relaxed = true) { every { modules } returns MutableStateFlow(emptyList()) },
            connectionStateManager = conexion,
            merchantRepository = mockk(relaxed = true) { every { isUsingFallback() } returns false },
            merchantEligibilityRepository = mockk(relaxed = true) {
                coEvery { evaluate(any(), any(), any()) } returns MerchantEligibility.disabled()
            },
            criticalNetworkOperationManager = mockk(relaxed = true),
            paymentStateHolder = estadoDelCobro,
            connectionEventManager = mockk(relaxed = true) { every { connectionRestoredEvents } returns MutableSharedFlow() },
            paymentAttemptLedger = ledger,
            blumonAttemptResolver = mockk(relaxed = true),
            observability = mockk(relaxed = true),
            authAttemptTelemetryStore = mockk(relaxed = true),
            appContext = mockk(relaxed = true),
            ventaLocalRepository = mockk(relaxed = true),
            pendingPaymentDao = mockk(relaxed = true),
            subirVentaGuardadaUseCase = mockk(relaxed = true),
            despuesDeCobrarFolio = despuesDeCobrarFolio,
            motorDelProceso = motorDelProceso,
            terminalConfigRepository = terminalConfig,
            recuperacionDeAprobados = recuperacion?.let { dagger.Lazy { it } },
            attemptApi = attemptApi,
        ).also { it.fabricaDelCobro = { _, antes -> fabricados++; antesDeEnviar = antes; cobro } }
    }

    /** «Método de pago» listo (la cuenta única ya quedó elegida), por la entrada que diga la prueba. */
    fun metodoDePago(entrada: PaymentViewModel.() -> Unit = { submitAmount("100.00") }) {
        vm.entrada()
        esperar("«Método de pago» listo") {
            vm.state.value is PaymentState.SelectingMerchant && !vm.isPreparingMerchantSelection.value && vm.currentMerchant.value != null
        }
    }

    /** Sale en cuanto se cumple; el tope es sólo para no colgarse: con la Mac cargada, 5 s no alcanzaban (hz:6e9bf65f:D14). */
    fun esperar(que: String, ms: Long = 20_000, cumple: () -> Boolean) {
        val limite = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < limite) {
            if (cumple()) return
            Thread.sleep(20)
        }
        throw AssertionError("No se cumplió: $que. Estado=${vm.state.value}")
    }

    fun esperarError(): PaymentState.Error {
        esperar("un Error") { vm.state.value is PaymentState.Error }
        return vm.state.value as PaymentState.Error
    }

    private fun reflejo(nombre: String) = PaymentViewModel::class.java.getDeclaredField(nombre).apply { isAccessible = true }
    private fun campo(nombre: String): Any? = reflejo(nombre).get(vm)

    fun folio(): String? = (campo("sessionSnapshot") as PaymentSession).paymentAttemptId
    fun folioDeDevolucion(): String? = (campo("sessionSnapshot") as PaymentSession).refundAttemptId
    fun ventaDelMotor(): Any? = campo("ventaDelMotor")
    fun flujo(): Job? = campo("flujoDelCobro") as Job?

    /** hz:6e9bf65f:D8: la espera del recibo de un cobro con «Ticket pendiente», y si el cobro en pantalla sigue sin resolver. */
    fun esperaDelRecibo(): Job? = campo("esperaDelReciboDelMotor") as Job?
    fun sinResolver(): Boolean = campo("authorizationUnresolved") as Boolean

    /** Otro cobro en la misma pantalla: sólo cambia su folio. */
    fun otroCobroEnPantalla() =
        reflejo("sessionSnapshot").set(vm, (campo("sessionSnapshot") as PaymentSession).copy(paymentAttemptId = AttemptId.nuevo().valor))

    /** La pantalla se va de verdad: su `ViewModelStore` la limpia (cancela su alcance y luego llama a `onCleared`). */
    fun morir() {
        val tienda = ViewModelStore()
        ViewModelProvider(tienda, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
        })[PaymentViewModel::class.java]
        tienda.clear()
    }

    fun cerrar() {
        runCatching { vm.viewModelScope.cancel() }
        alcance.cancel()
        unmockkObject(TerminalConfig, PaymentSyncScheduler)
        Dispatchers.resetMain()
    }

    companion object {
        const val CUENTA = "cm1caja0001"
        const val SERIE = "SERIE00099"
        const val POS_ID = "4321"
        const val VENUE = "venue-1"
        const val SERIE_FISICA = "1234567890"

        fun recibo() = PaymentReceipt("pay-1", "https://receipt.example/pay-1", "k", BigDecimal("100.00"), BigDecimal.ZERO)

        fun cuentaDto(id: String = CUENTA) = MerchantAccountDto(
            id = id, displayName = "Caja", providerCode = "BLUMON", serialNumber = SERIE, posId = POS_ID, environment = "SANDBOX",
            merchantId = null, credentials = null, providerConfig = null, isActive = true,
        )

        fun configConElMotor(bandera: Boolean? = true, cuentas: List<MerchantAccountDto> = listOf(cuentaDto())) = TerminalConfigData(
            terminal = TerminalDto(
                id = "term-1", serialNumber = SERIE_FISICA, name = "Terminal 1", type = "TPV_ANDROID",
                status = "ACTIVE", venueId = VENUE, venue = null,
            ),
            merchantAccounts = cuentas,
            tpvSettings = null,
            inHouseSdkEnabled = bandera,
        )
    }
}
