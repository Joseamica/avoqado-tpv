package com.jaac.avoqado_tpv.features.payment.presentation

import com.jaac.avoqado_tpv.soltarMain
import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.domain.TerminalConfig
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.checkout.data.VentaLocalRepository
import com.jaac.avoqado_tpv.features.checkout.domain.model.ExtraDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.ordering.domain.OrderRepository
import com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi
import com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptResponse
import com.jaac.avoqado_tpv.features.payment.data.ledger.CercaDeSolicitud
import com.jaac.avoqado_tpv.features.payment.data.repository.PaymentQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.payment.domain.referenciaDeEfectivo
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/** La frontera que puede perder dinero: UI real -> único escritor Room -> mobile (nunca /fast). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CobroDeVentaLocalTest {
    private lateinit var context: Context
    private lateinit var db: AvoqadoDatabase
    private lateinit var dao: PendingPaymentDao
    private lateinit var escritor: VentaLocalRepository
    private lateinit var api: VentaGuardadaApi
    private lateinit var registrar: RecordPaymentUseCase
    private lateinit var ordenes: OrderRepository
    private lateinit var obtenerCuentas: com.jaac.avoqado_tpv.features.payment.domain.use_case.GetMerchantsUseCase
    private lateinit var vm: PaymentViewModel
    private lateinit var impresor: com.jaac.avoqado_tpv.core.printer.PrinterManager
    private val impresiones = mutableListOf<List<Any?>>()
    /** Quien manda el ticket por Email y WhatsApp. */
    private val envios = mockk<com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService>(relaxed = true)
    /** La MISMA cola para la pantalla y para quien sube (en la app es un singleton). */
    private lateinit var cola: PaymentQueueRepositoryImpl
    /** Sin internet (como siempre en este arnés): ahí la subida se intenta y falla al instante. La franja se prueba aparte (97042c). */
    private val conexion = ConnectionStateManager().apply { setInternetConnected(false); setServerConnected(false) }
    private val llave = "c000000000000000000000001"
    private val venta = VentaLocal(
        llave, "venue-1", "staff-1", "shift-1", 1_760_000_000_000L, 10000,
        """{ "externalId":"$llave", "total":10000, "items":[] }""",
        listOf(RenglonDeTicket("$llave:0", "Blusa", 1, 10000, 10000,
            listOf(ExtraDeTicket("extra-1", "Bolsa", 500, "MULTIPLE_CHOICE")), "Para regalo")),
    )

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        dao = spyk(db.pendingPaymentDao())
        cola = PaymentQueueRepositoryImpl(dao)
        escritor = VentaLocalRepository(dao, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())
        api = mockk()
        coEvery { api.crearOrden(any(), any()) } throws IOException("sin conexión")
        registrar = mockk()
        coEvery { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
            Result.success(PaymentReceipt("payment-1", "https://example.invalid/receipt", "access", BigDecimal("100.00"), BigDecimal.ZERO))
        ordenes = mockk(relaxed = true)
        obtenerCuentas = mockk(relaxed = true)
        every { obtenerCuentas.invoke() } returns MutableStateFlow(emptyList())
        mockkObject(TerminalConfig)
        every { TerminalConfig.serialNumber } returns "AVQD-1"
        every { TerminalConfig.brand } returns "PAX"
        every { TerminalConfig.model } returns "A80"
        mockkObject(PaymentSyncScheduler)
        every { PaymentSyncScheduler.runNow(any()) } just runs
        impresor = mockk(relaxed = true)
        impresiones.clear()
        every { impresor.checkPrinterStatus() } returns com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(0, true, true, message = "Lista")
        every { impresor.printReceipt(
            receiptUrl = any(), amount = any(), authCode = any(), tipAmount = any(), cardDetails = any(), referenceNumber = any(),
            venueName = any(), venueLogoUrl = any(), venueLegalName = any(), venueRfc = any(), venueRegimenFiscal = any(), venueAddress = any(), venueCity = any(),
            venueState = any(), venueZipCode = any(), staffName = any(), orderNumber = any(), orderItems = any(), discountAmount = any(),
            isRefund = any(), isPortabilidad = any(), serialNumber = any(), categoryName = any(), autofacturaAvailable = any(),
            serviceChargeAmount = any(), ventaGuardadaSinConexion = any(), textosDelPie = any(),
        ) } answers { impresiones += args.toList(); Result.success(Unit) }
        vm = crearViewModel()
        seleccionar(venta)
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        db.close()
        unmockkAll()
        soltarMain()
    }

    private fun seleccionar(v: VentaLocal, propina: String = "0.00") {
        assertThat(vm.setVentaLocalJson(Gson().toJson(v))).isTrue()
        val stateField = PaymentViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = stateField.get(vm) as MutableStateFlow<PaymentState>
        state.value = PaymentState.SelectingMerchant(
            subtotal = "100.00", tipAmount = propina,
            totalAmount = BigDecimal("100.00").add(propina.toBigDecimal()).toPlainString(), rating = null,
        )
    }

    private fun esperar(descripcion: String, condicion: () -> Boolean) {
        val limite = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < limite) {
            if (condicion()) return
            Thread.sleep(10)
        }
        throw AssertionError("$descripcion; estado=${vm.state.value}")
    }

    private suspend fun fila(): PendingPaymentEntity? = dao.findByReference(referenciaDeEfectivo(llave), "venue-1")
    private fun esperarFinal() = esperar("Faltó el desenlace local") { vm.state.value is PaymentState.Success || vm.state.value is PaymentState.Error }

    @Test fun `sin red la fila ya existe antes de la primera llamada a mobile`() = runTest {
        coEvery { api.crearOrden("venue-1", any()) } coAnswers {
            val persistida = fila()!!
            assertThat(persistida.amount).isEqualTo("100.00")
            assertThat(persistida.orderRequestJson).isEqualTo(venta.pedidoJson)
            assertThat(persistida.syncStatus).isEqualTo("SYNCING")
            assertThat(persistida.claimToken).isNotEmpty()
            assertThat(persistida.exitoMostrado).isFalse()
            throw IOException("sin conexión")
        }

        vm.processCashPayment("100.00")
        esperarFinal()

        assertThat(vm.state.value).isInstanceOf(PaymentState.Success::class.java)
        assertThat(fila()).isNotNull()
        assertThat(fila()!!.syncStatus).isEqualTo("PENDING")
        assertThat(fila()!!.claimToken).isNull()
        coVerifyOrder { dao.insert(any()); api.crearOrden("venue-1", any()) }
        coVerify(exactly = 0) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
        verify(exactly = 1) { PaymentSyncScheduler.runNow(context) }
    }

    @Test fun `P1 con la franja de sin servidor la venta local se guarda y no espera al servidor`() = runTest {
        conexion.setInternetConnected(true); conexion.setServerConnected(false) // hay internet, el servidor no contesta

        vm.processCashPayment("100.00")
        esperarFinal()

        val exito = vm.state.value as PaymentState.Success
        assertThat(exito.pendingSyncMessage).isEqualTo("Venta guardada sin conexión: se manda sola al volver el internet")
        assertThat(fila()!!.syncStatus).isEqualTo("PENDING")
        assertThat(fila()!!.claimToken).isNull()
        assertThat(fila()!!.retryCount).isEqualTo(0) // sin intento no se suma intento
        assertThat(fila()!!.idempotencyKey).isEqualTo(llave)
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
        coVerify(exactly = 0) { api.pagar(any(), any(), any()) }
        coVerify(exactly = 0) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
        verify(exactly = 1) { PaymentSyncScheduler.runNow(context) } // la cola la manda al volver
    }

    @Test fun `morir despues del insert no pierde la venta aunque no se llegue a pintar el exito`() = runTest {
        val llegoARed = CompletableDeferred<Unit>()
        coEvery { api.crearOrden(any(), any()) } coAnswers {
            llegoARed.complete(Unit)
            throw CancellationException("muerte tras guardar")
        }
        vm.processCashPayment("100.00")
        esperar("No llegó al punto de interrupción") { llegoARed.isCompleted }
        vm.viewModelScope.cancel()

        val persistida = fila()!!
        assertThat(persistida.idempotencyKey).isEqualTo(llave)
        assertThat(persistida.orderRequestJson).isEqualTo(venta.pedidoJson)
        assertThat(persistida.exitoMostrado).isFalse()
        assertThat(dao.ultimaVentaSinMostrar("venue-1")!!.id).isEqualTo(persistida.id)
        assertThat(dao.ultimaVentaSinMostrar("otro-venue")).isNull()
    }

    @Test fun `exito local muestra la nota y los renglones del ticket sin consultar la orden`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()

        val exito = vm.state.value as PaymentState.Success
        assertThat(exito.pendingSyncMessage).isEqualTo("Venta guardada sin conexión: se manda sola al volver el internet")
        assertThat(exito.amount).isEqualTo("100.00")
        assertThat(exito.referenceNumber).isEqualTo("CASH-0000000000000001")
        assertThat(exito.orderItems!!.single().productName).isEqualTo("Blusa")
        assertThat(exito.orderItems!!.single().modifiers.single().name).isEqualTo("Bolsa")
        assertThat(exito.orderItems!!.single().totalPrice).isEqualTo(BigDecimal("100.00"))
        assertThat(exito.orderId).isNull()
        coVerify(exactly = 0) { ordenes.getOrder(any(), any()) }
        assertThat(fila()!!.exitoMostrado).isFalse()

        vm.marcarExitoDeVentaLocalMostrado()
        esperar("La pantalla de éxito no marcó su venta") { kotlinx.coroutines.runBlocking { fila()!!.exitoMostrado } }
        assertThat(fila()!!.exitoMostrado).isTrue()
    }

    /** hz:2eb4740a:D13 (Codex código r1 #1): «Ver detalles de la venta» decía $125.00 de una venta cobrada en $100.00. */
    @Test fun `sin red el exito trae el nombre del descuento que se puso solo, como el papel`() = runTest {
        val conAutomatico = venta.copy(renglones = venta.renglones.map { it.copy(brutoCents = 12500, descuentoAutomatico = "Hora feliz", descuentoAutomaticoCents = 2500) })
        seleccionar(conAutomatico)
        vm.processCashPayment("100.00")
        esperarFinal()

        val exito = vm.state.value as PaymentState.Success
        assertThat(exito.receipt).isNull()
        assertThat(exito.orderItems!!.single().totalPrice).isEqualTo(BigDecimal("125.00"))
        assertThat(com.jaac.avoqado_tpv.core.printer.TotalesDelCobro.debajoDelDetalle(exito)).containsExactly("Hora feliz" to BigDecimal("-25.00"))
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/PaymentScreen.kt").readText()
        assertThat(pantalla).contains("debajoDelDetalle = TotalesDelCobro.debajoDelDetalle(currentState)")
    }

    @Test fun `fallar al agendar no borra la fila ni cambia su exito local por error`() = runTest {
        every { PaymentSyncScheduler.runNow(any()) } throws IllegalStateException("WorkManager no disponible")
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Success::class.java)
        assertThat(fila()).isNotNull()
        assertThat(fila()!!.syncStatus).isEqualTo("PENDING")
    }

    @Test fun `rechazo permanente conserva el dinero como FAILED y pide revision sin prometer envio automatico`() = runTest {
        coEvery { api.crearOrden(any(), any()) } returns Response.error(
            422, """{"message":"Producto archivado"}""".toResponseBody("application/json".toMediaType()),
        )
        vm.processCashPayment("100.00")
        esperarFinal()

        val exito = vm.state.value as PaymentState.Success
        assertThat(fila()).isNotNull()
        assertThat(fila()!!.syncStatus).isEqualTo("FAILED")
        assertThat(fila()!!.permanent).isTrue()
        assertThat(fila()!!.amount).isEqualTo("100.00")
        assertThat(exito.pendingSyncMessage).contains("revisión")
        assertThat(exito.pendingSyncMessage).doesNotContain("se manda sola")
        coVerify(exactly = 0) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
        verify(exactly = 0) { PaymentSyncScheduler.runNow(any()) }
    }

    @Test fun `si Room no pudo guardar no se toca la red ni se afirma exito`() = runTest {
        coEvery { dao.insert(any()) } throws IllegalStateException("disco lleno")
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Error::class.java)
        assertThat(fila()).isNull()
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
        coVerify(exactly = 0) { api.pagar(any(), any(), any()) }
    }

    @Test fun `la misma venta ya reclamada conserva identidad y no arranca otra subida`() = runTest {
        escritor.guardar(venta, PendingPaymentEntity.PROCESSOR_BLUMON, "", "AVQD-1", reclamada = true).getOrThrow()
        val anterior = fila()!!

        vm.processCashPayment("100.00")
        esperarFinal()

        assertThat(vm.state.value).isInstanceOf(PaymentState.Success::class.java)
        assertThat(fila()!!.id).isEqualTo(anterior.id)
        assertThat(fila()!!.claimToken).isEqualTo(anterior.claimToken)
        assertThat(dao.getPendingCount()).isEqualTo(1)
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
        coVerify(exactly = 0) { api.pagar(any(), any(), any()) }
        coVerify(exactly = 0) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
    }

    @Test fun `misma llave con cuerpo distinto es error visible y no se pisa lo guardado`() = runTest {
        escritor.guardar(venta, PendingPaymentEntity.PROCESSOR_BLUMON, "", "AVQD-1").getOrThrow()
        seleccionar(venta.copy(pedidoJson = venta.pedidoJson + " "))
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Error::class.java)
        assertThat(fila()!!.orderRequestJson).isEqualTo(venta.pedidoJson)
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
        coVerify(exactly = 0) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
    }

    @Test fun `reabrir la misma venta usa el ticket durable y conserva su identidad`() = runTest {
        escritor.guardar(venta, PendingPaymentEntity.PROCESSOR_BLUMON, "", "AVQD-1", reclamada = true).getOrThrow()
        seleccionar(venta.copy(renglones = listOf(venta.renglones.single().copy(nombre = "Otra prenda"))))
        vm.processCashPayment("100.00")
        esperarFinal()
        val exito = vm.state.value as PaymentState.Success
        assertThat(exito.orderItems).isNotNull()
        assertThat(exito.orderItems!!.single().productName).isEqualTo("Blusa")
        assertThat(fila()!!.staffId).isEqualTo("staff-1")
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
    }

    @Test fun `misma llave y pedido pero otra propina no toma el exito de la primera venta`() = runTest {
        escritor.guardar(venta, PendingPaymentEntity.PROCESSOR_BLUMON, "", "AVQD-1", propinaCents = 575).getOrThrow()
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Error::class.java)
        assertThat(fila()!!.tip).isEqualTo("5.75")
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
    }

    @Test fun `misma llave y pedido pero otro importe no toma el exito de la primera venta`() = runTest {
        escritor.guardar(venta.copy(totalCents = 9000), PendingPaymentEntity.PROCESSOR_BLUMON, "", "AVQD-1").getOrThrow()
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Error::class.java)
        assertThat(fila()!!.amount).isEqualTo("90.00")
    }

    @Test fun `la llave de otro venue no acredita una venta para la sesion actual`() = runTest {
        escritor.guardar(venta.copy(venueId = "otro-venue"), PendingPaymentEntity.PROCESSOR_BLUMON, "", "AVQD-1").getOrThrow()
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Error::class.java)
        assertThat(dao.findByReference(referenciaDeEfectivo(llave), "otro-venue")!!.venueId).isEqualTo("otro-venue")
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
    }

    @Test fun `venta local malformada bloquea el cobro y no cae a venta rapida`() = runTest {
        assertThat(vm.setVentaLocalJson("{no es una venta}")).isFalse()
        assertThat(vm.state.value).isInstanceOf(PaymentState.Error::class.java)
        coVerify(exactly = 0) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
    }

    @Test fun `reset limpia el argumento local para el siguiente pago rapido`() = runTest {
        vm.resetPayment()
        val stateField = PaymentViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = stateField.get(vm) as MutableStateFlow<PaymentState>
        state.value = PaymentState.SelectingMerchant("100.00", "0.00", "100.00", null)

        vm.processCashPayment("100.00")
        esperarFinal()

        assertThat(vm.state.value).isInstanceOf(PaymentState.Success::class.java)
        assertThat(fila()).isNull()
        coVerify(exactly = 1) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
    }

    @Test fun `reset durante la subida conserva la fila sin publicar exito sobre el siguiente cobro`() = runTest {
        val respuesta = CompletableDeferred<Response<JsonObject>>()
        val llegoARed = CompletableDeferred<Unit>()
        coEvery { api.crearOrden(any(), any()) } coAnswers { llegoARed.complete(Unit); respuesta.await() }
        vm.processCashPayment("100.00")
        esperar("No llegó a la red") { llegoARed.isCompleted }

        vm.resetPayment()
        respuesta.completeExceptionally(IOException("se cayó la red"))
        esperar("La venta no regresó a pendientes") { kotlinx.coroutines.runBlocking { fila()?.syncStatus == "PENDING" } }

        assertThat(vm.state.value).isEqualTo(PaymentState.Idle)
        assertThat(fila()!!.exitoMostrado).isFalse()
        assertThat(fila()!!.amount).isEqualTo("100.00")
    }

    @Test fun `cancelar antes de cobrar limpia la venta local para otro flujo`() = runTest {
        vm.cancelPayment()
        esperar("No terminó la cancelación") { vm.state.value is PaymentState.Cancelled }
        val stateField = PaymentViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = stateField.get(vm) as MutableStateFlow<PaymentState>
        state.value = PaymentState.SelectingMerchant("100.00", "0.00", "100.00", null)
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(fila()).isNull()
        coVerify(exactly = 1) { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
        coVerify(exactly = 0) { api.crearOrden(any(), any()) }
    }

    private fun crearViewModel() = PaymentViewModel(
        preTransUseCase = mockk(relaxed = true), startDetectCardUseCase = mockk(relaxed = true), stopDetectCardUseCase = mockk(relaxed = true),
        startEmvTransUseCase = mockk(relaxed = true), startCtlssTransUseCase = mockk(relaxed = true), getEmvTagUseCase = mockk(relaxed = true),
        completeEmvTransUseCase = mockk(relaxed = true), continueConfirmCardUseCase = mockk(relaxed = true), setSelectAppCodeUseCase = mockk(relaxed = true),
        saleIccUseCase = mockk(relaxed = true), saleCtlsUseCase = mockk(relaxed = true), cancelIccUseCase = mockk(relaxed = true), validateCancelUseCase = mockk(relaxed = true),
        transProcessRepository = mockk(relaxed = true) {
            every { getEventPinDialogStateFlow() } returns MutableStateFlow(mockk(relaxed = true) { every { show } returns false; every { dismiss } returns false })
            every { getKeyboardPinStateFlow() } returns MutableStateFlow("")
            every { getPinResultFlow() } returns MutableStateFlow(null)
            every { getSelectAppStateFlow() } returns MutableStateFlow(null)
            every { confirmCardReadingFlow() } returns MutableStateFlow(false)
        },
        initializerUseCase = mockk(relaxed = true), getInitDataUseCase = mockk(relaxed = true), insertInitUseCase = mockk(relaxed = true),
        initializationManager = mockk(relaxed = true) { every { isInitialized } returns MutableStateFlow(false) },
        getMerchantsUseCase = obtenerCuentas,
        multiMerchantSDKManager = mockk(relaxed = true), recordPaymentUseCase = registrar, recordRefundUseCase = mockk(relaxed = true),
        authRepository = mockk(relaxed = true) { every { getVenueId() } returns "venue-1"; every { getStaffId() } returns "staff-1" },
        paymentQueueRepository = cola, refundQueueRepository = mockk(relaxed = true), printerManager = impresor,
        socketManager = mockk(relaxed = true) { every { events } returns MutableSharedFlow() },
        shiftRepository = mockk(relaxed = true) { every { isShiftSystemEnabled() } returns false },
        orderRepository = ordenes, orderSyncCoordinator = mockk(relaxed = true),
        tpvSettingsRepository = mockk(relaxed = true) { every { getCurrentSettings() } returns TpvSettings.DEFAULT },
        verificationUploadManager = mockk(relaxed = true), paymentApiService = envios, apiService = mockk(relaxed = true),
        customerRepository = mockk(relaxed = true), secureStorage = mockk(relaxed = true) { every { getSerialNumber() } returns "AVQD-1" },
        modulesRepository = mockk(relaxed = true) { every { modules } returns MutableStateFlow(emptyList()) },
        connectionStateManager = conexion,
        merchantRepository = mockk(relaxed = true), merchantEligibilityRepository = mockk(relaxed = true),
        criticalNetworkOperationManager = mockk(relaxed = true),
        paymentStateHolder = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder(),
        connectionEventManager = mockk(relaxed = true) { every { connectionRestoredEvents } returns MutableSharedFlow() },
        paymentAttemptLedger = mockk(relaxed = true) {
            coEvery { cercaDeSolicitud(any()) } returns CercaDeSolicitud.LIBRE
            coEvery { iniciarEjecucionNoTarjeta(any()) } returns CercaDeSolicitud.LIBRE
        },
        blumonAttemptResolver = mockk(relaxed = true), observability = mockk(relaxed = true), authAttemptTelemetryStore = mockk(relaxed = true),
        appContext = context, ventaLocalRepository = escritor, pendingPaymentDao = dao,
        subirVentaGuardadaUseCase = SubirVentaGuardadaUseCase(api, dao, context),
    )
    @Test fun `PAX imprime venta local con receipt nulo usando el ticket guardado sin cargar orden`() = runTest {
        seleccionar(venta, propina = "5.00")
        vm.processCashPayment("105.00")
        esperarFinal()
        assertThat((vm.state.value as PaymentState.Success).receipt).isNull()
        vm.printReceipt()
        esperar("No imprimió el ticket") { impresiones.isNotEmpty() }
        val args = impresiones.single()
        assertThat(args[0]).isNull() // QR
        assertThat(args[1]).isEqualTo("105.00")
        assertThat(args[3]).isEqualTo("5.00")
        assertThat(args[16]).isNull() // Folio (el régimen de D3 va en la 10)
        @Suppress("UNCHECKED_CAST")
        val items = args[17] as List<com.jaac.avoqado_tpv.features.ordering.domain.OrderItem>
        assertThat(items.single().productName).isEqualTo("Blusa")
        assertThat(items.single().modifiers.single().name).isEqualTo("Bolsa")
        assertThat(items.single().modifiers.single().type).isEqualTo(com.jaac.avoqado_tpv.features.ordering.domain.ModifierType.MULTIPLE_CHOICE)
        assertThat(args[args.size - 3]).isEqualTo(true) // Leyenda (siguen el texto al pie y los nombres de los descuentos)
        coVerify(exactly = 0) { ordenes.getOrder(any(), any()) }
    }

    @Test fun `el ticket local sigue sin folio ni QR aunque el servidor ya haya dado numero a la orden`() = runTest {
        coEvery { api.crearOrden(any(), any()) } returns Response.success(JsonParser.parseString(
            """{"success":true,"order":{"id":"orden-1","orderNumber":"T-123","total":100.0}}""").asJsonObject)
        vm.processCashPayment("100.00")
        esperarFinal()
        val exito = vm.state.value as PaymentState.Success
        assertThat(exito.orderId).isEqualTo("orden-1")
        vm.printReceipt()
        esperar("No imprimió el ticket subido") { impresiones.isNotEmpty() }
        assertThat(impresiones.single()[0]).isNull()
        assertThat(impresiones.single()[16]).isNull()
        assertThat(impresiones.single().let { it[it.size - 3] }).isEqualTo(true)
        coVerify(exactly = 0) { ordenes.getOrder(any(), any()) }
    }

    // ─── hz:6e9bf65f:D12 · el éxito a la vista se entera cuando la cola registra ESA venta ───

    private val liga = "https://example.invalid/r/abc"

    private fun json(texto: String): Response<JsonObject> = Response.success(JsonParser.parseString(texto).asJsonObject)

    /** Volvió el internet: el SERVIDOR acepta la venta; `recibo` es el `digitalReceipt` que ya manda en la respuesta del pago. */
    private fun vuelveElServidor(recibo: String = """{"accessKey":"abc","receiptUrl":"$liga","autofacturaAvailable":true}""") {
        coEvery { api.crearOrden(any(), any()) } returns json("""{"success":true,"order":{"id":"orden-1","orderNumber":"T-123",
            "paymentStatus":"PENDING","total":100,"items":[{"externalId":"$llave:0","total":100}],"priceChanges":[]}}""")
        coEvery { api.pagar(any(), any(), any()) } returns json("""{"success":true,"payment":{"paymentId":"pago-1","orderId":"orden-1",
            "status":"COMPLETED","orderTotalCents":10000,"digitalReceipt":$recibo}}""")
    }

    /** Una pasada REAL del worker sobre la misma cola que ve la pantalla. */
    private suspend fun subeLaCola() {
        cola.ahora = { System.currentTimeMillis() + PendingPaymentEntity.PAUSA_MAX_MS } // ya se cumplió la cita del reintento
        val devoluciones = mockk<com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository>(relaxed = true)
        coEvery { devoluciones.claimBatch(any()) } returns emptyList()
        val libreta = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true)
        coEvery { libreta.aplicarVeredictoDelServidor(any()) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.SIN_FILA, false, null, false),
        )
        androidx.work.testing.TestListenableWorkerBuilder<com.jaac.avoqado_tpv.core.data.workers.PaymentSyncWorker>(context)
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: androidx.work.WorkerParameters) =
                    com.jaac.avoqado_tpv.core.data.workers.PaymentSyncWorker(
                        appContext, workerParameters, cola, registrar, com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager(), devoluciones,
                        libreta, SubirVentaGuardadaUseCase(api, dao, context),
                        tableSyncCoordinator = com.jaac.avoqado_tpv.features.shift.data.emptyTableReplayFixture(),
                    )
            }).build().doWork()
    }

    private fun ponerEstado(nuevo: PaymentState) {
        val campo = PaymentViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (campo.get(vm) as MutableStateFlow<PaymentState>).value = nuevo
    }

    /** Deja la fila como la dejaría otro desenlace, por el DAO (así Room despierta a quien la observa). */
    private suspend fun dejarFila(nueva: PendingPaymentEntity) { dao.delete(nueva); dao.insertRow(nueva) }

    private fun sigueSinRegistrar(caso: String) {
        Thread.sleep(500)
        val exito = vm.state.value as PaymentState.Success
        com.google.common.truth.Truth.assertWithMessage(caso).that(exito.receipt).isNull()
        com.google.common.truth.Truth.assertWithMessage(caso).that(exito.pendingSyncMessage).isNotNull()
    }

    @Test fun `D12 al registrarse la venta el exito a la vista deja de estar pendiente y trae su recibo`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        val antes = vm.state.value as PaymentState.Success
        assertThat(antes.pendingSyncMessage).isNotNull()

        vuelveElServidor()
        subeLaCola()
        assertThat(fila()!!.syncStatus).isEqualTo("SUCCESS")
        esperar("La pantalla no se enteró de que la venta ya quedó registrada") { (vm.state.value as PaymentState.Success).receipt != null }

        val ya = vm.state.value as PaymentState.Success
        assertThat(ya.pendingSyncMessage).isNull()
        assertThat(ya.receipt!!.receiptUrl).isEqualTo(liga)
        assertThat(ya.receipt!!.accessKey).isEqualTo("abc")
        assertThat(ya.receipt!!.paymentId).isEqualTo("pago-1") // con éste salen «Email» y «WhatsApp»
        assertThat(ya.receipt!!.autofacturaAvailable).isTrue()
        assertThat(ya.receipt!!.totalAmount).isEqualTo(BigDecimal("100.00"))
        assertThat(ya).isEqualTo(antes.copy(receipt = ya.receipt, pendingSyncMessage = null)) // lo demás del éxito no se mueve
        coVerify(exactly = 0) { ordenes.getOrder(any(), any()) } // sin peticiones nuevas
    }

    @Test fun `D12 Email y WhatsApp mandan ese ticket con el negocio de la venta guardada`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vuelveElServidor()
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).receipt != null }

        vm.sendReceiptByEmail("ana@example.com")
        vm.sendReceiptByWhatsApp("5215512345678")

        // Con el negocio vacío la dirección no existe en el SERVIDOR: contestaba 404 en cada intento.
        coVerify(exactly = 1) { envios.sendReceipt("venue-1", "pago-1", any()) }
        coVerify(exactly = 1) { envios.sendReceiptWhatsApp("venue-1", "pago-1", any()) }
    }

    @Test fun `sin ver el contacto el ticket se manda a la ficha, y uno escrito manda sobre ella`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vuelveElServidor()
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).receipt != null }
        coEvery { envios.sendReceipt(any(), any(), any()) } returns retrofit2.Response.success(SendReceiptResponse(success = true))
        val vern = com.jaac.avoqado_tpv.features.ordering.domain.Customer("c-1", "Vern", null, null, null, 0, 0, BigDecimal.ZERO, null)

        listOf(null to "✓ Ticket enviado al correo de Vern", "ana@example.com" to "✓ Ticket enviado a ana@example.com").forEach { (correo, aviso) ->
            vm.clearSendReceiptMessage()
            vm.sendReceiptByEmail(correo, vern)
            esperar("No terminó el envío") { !vm.isSendingReceipt.value && vm.sendReceiptMessage.value != null }
            assertThat(vm.sendReceiptMessage.value).isEqualTo(aviso)
        }
        val pedidos = mutableListOf<com.jaac.avoqado_tpv.features.payment.data.dto.SendReceiptRequest>()
        coVerify { envios.sendReceipt("venue-1", "pago-1", capture(pedidos)) }
        assertThat(pedidos.map { it.recipientEmail to it.recipientCustomerId }).isEqualTo(listOf(null to "c-1", "ana@example.com" to null))
    }

    // hz:828283a6:D10 y D12: el aviso dice qué hacer (antes: «Error: Error al enviar ticket», «Error de conexión: timeout»), y dos toques
    // seguidos mandan un solo ticket.
    private fun mandar(respuesta: () -> retrofit2.Response<SendReceiptResponse>): List<String?> {
        coEvery { envios.sendReceipt(any(), any(), any()) } answers { respuesta() }
        coEvery { envios.sendReceiptWhatsApp(any(), any(), any()) } answers { respuesta() }
        return listOf<() -> Unit>({ vm.sendReceiptByEmail("ana@example.com") }, { vm.sendReceiptByWhatsApp("5215512345678") }).map { envio ->
            vm.clearSendReceiptMessage()
            envio()
            esperar("No terminó el envío") { !vm.isSendingReceipt.value && vm.sendReceiptMessage.value != null }
            vm.sendReceiptMessage.value
        }
    }

    private fun comprobarElEnvioDelTicket() {
        val noSalio = listOf("No se pudo enviar el ticket. Revisa el correo o intenta más tarde.", "No se pudo enviar el ticket. Revisa el número o intenta más tarde.")
        val sinRespuesta = "No pudimos confirmar el envío. Revisa el internet y, si no llegó, mándalo otra vez."
        assertThat(mandar { retrofit2.Response.error(500, okhttp3.ResponseBody.create(null, """{"message":"Failed to send receipt email"}""")) }).isEqualTo(noSalio)
        assertThat(mandar { retrofit2.Response.success(SendReceiptResponse(success = false)) }).isEqualTo(noSalio)
        assertThat(mandar { throw java.net.SocketTimeoutException("timeout") }).isEqualTo(listOf(sinRespuesta, sinRespuesta))
        assertThat(mandar { retrofit2.Response.success(SendReceiptResponse(success = true)) })
            .isEqualTo(listOf("✓ Ticket enviado a ana@example.com", "✓ Ticket enviado por WhatsApp"))

        val salio = CompletableDeferred<retrofit2.Response<SendReceiptResponse>>()
        coEvery { envios.sendReceipt(any(), any(), any()) } coAnswers { salio.await() }
        io.mockk.clearMocks(envios, answers = false)
        vm.sendReceiptByEmail("ana@example.com")
        vm.sendReceiptByEmail("ana@example.com")
        vm.sendReceiptByWhatsApp("5215512345678")
        assertThat(vm.isSendingReceipt.value).isTrue()
        salio.complete(retrofit2.Response.success(SendReceiptResponse(success = true)))
        esperar("No terminó el envío") { !vm.isSendingReceipt.value }
        coVerify(exactly = 1) { envios.sendReceipt(any(), any(), any()) }
        coVerify(exactly = 0) { envios.sendReceiptWhatsApp(any(), any(), any()) }
    }

    @Test fun `el aviso del envio dice que hacer y dos toques mandan un solo ticket`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vuelveElServidor()
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).receipt != null }
        comprobarElEnvioDelTicket()
    }

    @Test fun `D12 con propina el recibo separa la venta de la propina`() = runTest {
        seleccionar(venta, propina = "5.00")
        vm.processCashPayment("105.00")
        esperarFinal()
        vuelveElServidor()
        coEvery { api.pagar(any(), any(), any()) } returns json("""{"success":true,"payment":{"paymentId":"pago-1","orderId":"orden-1",
            "status":"COMPLETED","orderTotalCents":10500,"digitalReceipt":{"accessKey":"abc","receiptUrl":"$liga","autofacturaAvailable":false}}}""")
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).receipt != null }
        val recibo = (vm.state.value as PaymentState.Success).receipt!!
        assertThat(recibo.tipAmount).isEqualTo(BigDecimal("5.00"))
        assertThat(recibo.totalAmount).isEqualTo(BigDecimal("105.00"))
    }

    @Test fun `D12 si el servidor registra sin ticket la pantalla queda registrada y no inventa un QR`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vuelveElServidor(recibo = "null")
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).pendingSyncMessage == null }
        val ya = vm.state.value as PaymentState.Success
        assertThat(ya.receipt!!.receiptUrl).isEmpty()
        assertThat(ya.receipt!!.paymentId).isEqualTo("pago-1")
    }

    @Test fun `D12 si ya quedo registrada pero esta terminal no tiene el ticket no se queda cargando`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        dejarFila(fila()!!.copy(syncStatus = "SUCCESS", claimToken = null)) // p. ej. el servidor contestó «ya la tenía»
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).pendingSyncMessage == null }
        val ya = vm.state.value as PaymentState.Success
        assertThat(ya.receipt!!.receiptUrl).isEmpty()
        assertThat(ya.receipt!!.paymentId).isEmpty()
    }

    @Test fun `D12 no dice registrada si la fila es de otra venta o no subio limpia`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        val subida = fila()!!.copy(syncStatus = "SUCCESS", claimToken = null)
        listOf(
            "otra llave" to subida.copy(idempotencyKey = "c000000000000000000000099"),
            "sin llave" to subida.copy(idempotencyKey = null),
            "otro monto" to subida.copy(amount = "99.00"),
            "otra propina" to subida.copy(tip = "5.00"),
            "otra referencia" to subida.copy(referenceNumber = "CASH-0000000000000099"),
            "en revisión" to subida.copy(requiereRevision = true),
            "fallida" to subida.copy(syncStatus = "FAILED"),
            "subiendo" to subida.copy(syncStatus = "SYNCING"),
        ).forEach { (caso, fila) ->
            dejarFila(fila)
            sigueSinRegistrar(caso)
        }
        dejarFila(subida) // control: la misma fila, limpia, sí la registra
        esperar("El control no se registró") { (vm.state.value as PaymentState.Success).pendingSyncMessage == null }
    }

    @Test fun `D12 si la cajera ya salio el registro no revive el exito`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vm.resetPayment()
        vuelveElServidor()
        subeLaCola()
        assertThat(fila()!!.syncStatus).isEqualTo("SUCCESS")
        Thread.sleep(500)
        assertThat(vm.state.value).isEqualTo(PaymentState.Idle)
    }

    @Test fun `D12 el registro de la venta anterior no se pega al exito del siguiente cobro`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vm.resetPayment()
        val otraLlave = "c000000000000000000000777"
        seleccionar(venta.copy(llave = otraLlave, pedidoJson = venta.pedidoJson.replace(llave, otraLlave),
            renglones = listOf(venta.renglones.single().copy(externalId = "$otraLlave:0"))))
        vm.processCashPayment("100.00")
        esperarFinal()
        val segundo = vm.state.value as PaymentState.Success
        assertThat(segundo.referenceNumber).isEqualTo(referenciaDeEfectivo(otraLlave))

        dejarFila(fila()!!.copy(syncStatus = "SUCCESS", claimToken = null)) // sube la PRIMERA
        Thread.sleep(500)
        assertThat(vm.state.value).isEqualTo(segundo)
    }

    @Test fun `D12 con No se pudo imprimir encima el registro llega al exito que guarda`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        every { impresor.checkPrinterStatus() } returns com.jaac.avoqado_tpv.core.printer.PrinterStatusResult(2, false, false, message = "Sin papel")
        vm.printReceipt()
        esperar("No salió el aviso de la impresora") { vm.state.value is PaymentState.PrintError }

        vuelveElServidor()
        subeLaCola()
        esperar("El registro se perdió detrás del aviso") { (vm.state.value as PaymentState.PrintError).previousState.receipt != null }
        vm.dismissPrintError()
        val ya = vm.state.value as PaymentState.Success
        assertThat(ya.pendingSyncMessage).isNull()
        assertThat(ya.receipt!!.receiptUrl).isEqualTo(liga)
    }

    @Test fun `D12 el registro se pinta en el hilo de la pantalla para que un toque no lo pise`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vuelveElServidor()
        val ocupada = kotlinx.coroutines.test.StandardTestDispatcher(kotlinx.coroutines.test.TestCoroutineScheduler()) // reloj propio: runTest no lo adelanta
        Dispatchers.setMain(ocupada) // la pantalla está atendiendo un toque («Cerrar» de «No se pudo imprimir» lee el éxito y luego lo escribe)
        subeLaCola()
        Thread.sleep(500)
        assertThat((vm.state.value as PaymentState.Success).receipt).isNull()

        esperar("El registro no llegó a la pantalla") { ocupada.scheduler.runCurrent(); (vm.state.value as PaymentState.Success).receipt != null }
        assertThat((vm.state.value as PaymentState.Success).receipt!!.receiptUrl).isEqualTo(liga)
    }

    @Test fun `D12 si la venta se registra antes de pintar el exito nace con su recibo`() = runTest {
        vuelveElServidor()
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(fila()!!.syncStatus).isEqualTo("SUCCESS")
        esperar("El éxito se quedó cargando el QR") { (vm.state.value as PaymentState.Success).receipt != null }
        val ya = vm.state.value as PaymentState.Success
        assertThat(ya.pendingSyncMessage).isNull()
        assertThat(ya.receipt!!.receiptUrl).isEqualTo(liga)
    }

    // ─── hz:6e9bf65f:D17 · el papel de esa venta: con su QR en cuanto quedó registrada ───

    /** `printReceipt` va por posición: 0 la liga del QR, 23 si se puede facturar, 25 el aviso «Venta guardada sin conexión». */
    private fun imprimeCon(liga: String?, factura: Boolean, avisoDeGuardada: Boolean) {
        impresiones.clear()
        vm.printReceipt()
        esperar("No imprimió") { impresiones.isNotEmpty() }
        val papel = impresiones.single()
        assertThat(papel[0]).isEqualTo(liga)
        assertThat(papel[23]).isEqualTo(factura)
        assertThat(papel[25]).isEqualTo(avisoDeGuardada)
        esperar("Se quedó imprimiendo") { !vm.isPrinting.value }
    }

    @Test fun `D17 el papel sale sin QR mientras esta en la cola y con el de esa venta al registrarse`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        imprimeCon(liga = null, factura = false, avisoDeGuardada = true)

        vuelveElServidor()
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).receipt != null }
        imprimeCon(liga = liga, factura = true, avisoDeGuardada = false)
        coVerify(exactly = 0) { ordenes.getOrder(any(), any()) } // imprimir sigue sin preguntar nada a la red
    }

    @Test fun `D17 si toca Imprimir antes de que la pantalla se entere el papel ya lleva su QR`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        val sinEnterarse = vm.state.value as PaymentState.Success
        vuelveElServidor()
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).receipt != null }
        ponerEstado(sinEnterarse) // la copia que toma el toque en ese instante
        imprimeCon(liga = liga, factura = true, avisoDeGuardada = false)
    }

    /** El cobro ya comprobó que subió limpia: ni la pantalla ni el papel dependen de volver a leer la cola. */
    private suspend fun subeEnElMismoCobroSinPoderVigilar() {
        every { dao.observarEstadoDeVenta(any()) } returns kotlinx.coroutines.flow.flow { throw IllegalStateException("disco lleno") }
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat(fila()!!.syncStatus).isEqualTo("SUCCESS")
    }

    @Test fun `D17 si sube en el mismo cobro el papel lleva su QR aunque no se pueda leer la cola`() = runTest {
        vuelveElServidor()
        subeEnElMismoCobroSinPoderVigilar()
        imprimeCon(liga = liga, factura = true, avisoDeGuardada = false)
    }

    @Test fun `D17 si sube en el mismo cobro sin ticket el papel no dice guardada aunque no se pueda leer la cola`() = runTest {
        vuelveElServidor(recibo = "null")
        subeEnElMismoCobroSinPoderVigilar()
        imprimeCon(liga = "", factura = false, avisoDeGuardada = false)
    }

    @Test fun `D17 si el servidor registro sin ticket el papel ya no dice guardada y no inventa un QR`() = runTest {
        vm.processCashPayment("100.00")
        esperarFinal()
        vuelveElServidor(recibo = "null")
        subeLaCola()
        esperar("No se registró en pantalla") { (vm.state.value as PaymentState.Success).pendingSyncMessage == null }
        imprimeCon(liga = "", factura = false, avisoDeGuardada = false) // el impresor no pinta QR con la liga vacía
    }

    /** Pago rápido o una cuenta en efectivo: su registro falla, queda en la cola y lo sube el worker por el camino de siempre. */
    private fun pagoRapidoEnCola() {
        vm.resetPayment()
        coEvery { registrar(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) } returns
            Result.failure(IOException("sin conexión"))
        ponerEstado(PaymentState.SelectingMerchant("100.00", "0.00", "100.00", null))
        vm.processCashPayment("100.00")
        esperarFinal()
        assertThat((vm.state.value as PaymentState.Success).receipt).isNull()
    }

    @Test fun `D12 el efectivo de Pago rapido en cola tambien recibe su recibo`() = runTest {
        pagoRapidoEnCola()
        coEvery { registrar(any(), any(), any(), any(), alreadyQueued = true) } returns
            Result.success(PaymentReceipt("pago-2", liga, "abc", BigDecimal("100.00"), BigDecimal.ZERO, serverStatus = "COMPLETED"))
        subeLaCola()
        esperar("El Pago rápido se quedó cargando el QR") { (vm.state.value as PaymentState.Success).receipt != null }
        assertThat((vm.state.value as PaymentState.Success).receipt!!.paymentId).isEqualTo("pago-2")
    }

    // hz:nube0000:nac9e359: sin aviso, la pantalla pedía escanear un QR vacío y no decía que el efectivo quedó guardado.
    @Test fun `el efectivo de Pago rapido o Mesas en cola dice que quedo guardado hasta que se registra`() = runTest {
        pagoRapidoEnCola()
        assertThat((vm.state.value as PaymentState.Success).pendingSyncMessage)
            .isEqualTo("El cobro se guardó en la terminal y se sube solo: no lo cobres otra vez.")

        coEvery { registrar(any(), any(), any(), any(), alreadyQueued = true) } returns
            Result.success(PaymentReceipt("pago-2", liga, "abc", BigDecimal("100.00"), BigDecimal.ZERO, serverStatus = "COMPLETED"))
        subeLaCola()
        esperar("El aviso se quedó puesto") { (vm.state.value as PaymentState.Success).pendingSyncMessage == null }
        assertThat((vm.state.value as PaymentState.Success).receipt!!.receiptUrl).isEqualTo(liga)
    }

    @Test fun `si el servidor rechaza el efectivo en cola el aviso deja de prometer que se sube solo`() = runTest {
        val porRevisar = "Venta guardada: necesita revisión. Pide apoyo al gerente."
        pagoRapidoEnCola()
        val exito = vm.state.value as PaymentState.Success
        val fila = dao.findByReference(exito.referenceNumber!!, "venue-1")!!

        dejarFila(fila.copy(idempotencyKey = "c000000000000000000000099", syncStatus = "FAILED", claimToken = null)) // la de otro cobro no
        sigueSinRegistrar("otra llave")
        assertThat(vm.state.value).isEqualTo(exito)

        dejarFila(fila.copy(syncStatus = "FAILED", claimToken = null))
        esperar("Siguió prometiendo que se sube solo") { (vm.state.value as PaymentState.Success).pendingSyncMessage == porRevisar }
        assertThat(vm.state.value).isEqualTo(exito.copy(pendingSyncMessage = porRevisar))
    }

    @Test fun `D12 un pago que el servidor guardo con duda no se pinta como registrado`() = runTest {
        pagoRapidoEnCola()
        coEvery { registrar(any(), any(), any(), any(), alreadyQueued = true) } returns
            Result.success(PaymentReceipt("pago-2", liga, "abc", BigDecimal("100.00"), BigDecimal.ZERO, serverStatus = "PENDING"))
        subeLaCola()
        Thread.sleep(500)
        assertThat((vm.state.value as PaymentState.Success).receipt).isNull()
    }
}
