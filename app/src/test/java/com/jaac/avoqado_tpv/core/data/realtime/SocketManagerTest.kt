package com.jaac.avoqado_tpv.core.data.realtime

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import io.mockk.*
import io.socket.client.IO
import io.socket.client.Socket
import io.socket.client.Ack
import io.socket.emitter.Emitter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.URI

/**
 * SocketManagerTest
 *
 * Unit tests for SocketManager core functionality.
 *
 * Tests:
 * - Connection lifecycle (connect, disconnect, reconnect)
 * - Event parsing (JSON → SocketEvent)
 * - Room management (join, leave)
 * - Error handling
 * - StateFlow emissions
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SocketManagerTest {

    // Mock Socket.IO objects
    private lateinit var mockSocket: Socket
    private lateinit var mockSecureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage
    private lateinit var mockAuthRepositoryLazy: dagger.Lazy<com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository>
    private lateinit var mockSessionManager: com.jaac.avoqado_tpv.core.session.SessionManager
    private lateinit var mockRemotePaymentInbox: com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentInbox
    private lateinit var mockRemotePaymentCoordinator: com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCoordinator
    private lateinit var mockPaymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
    private lateinit var socketManager: SocketManager

    // Captured listeners for simulating server events
    private val capturedListeners = mutableMapOf<String, Emitter.Listener>()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setup() {
        // Clear all mocks
        clearAllMocks()

        // Mock Socket.IO Socket
        mockSocket = mockk(relaxed = true)
        mockSecureStorage = mockk(relaxed = true)
        mockAuthRepositoryLazy = mockk(relaxed = true)
        mockSessionManager = mockk(relaxed = true)
        mockRemotePaymentInbox = mockk(relaxed = true)
        mockRemotePaymentCoordinator = mockk(relaxed = true)

        // Capture all event listeners when socket.on() is called
        every { mockSocket.on(any(), any()) } answers {
            val eventName = firstArg<String>()
            val listener = secondArg<Emitter.Listener>()
            capturedListeners[eventName] = listener
            mockSocket // Return socket for chaining
        }

        // Mock socket.connected() to return false initially
        every { mockSocket.connected() } returns false

        // Mock socket.emit() for room operations
        every { mockSocket.emit(any(), any<JSONObject>()) } returns mockSocket

        // Mock IO.socket() static to return our mock socket
        mockkStatic(IO::class)
        every { IO.socket(any<URI>(), any<IO.Options>()) } returns mockSocket

        // Create SocketManager and call connect() to register all event listeners
        mockPaymentAttemptLedger = mockk(relaxed = true)
        socketManager = SocketManager(
            secureStorage = mockSecureStorage,
            authRepositoryLazy = mockAuthRepositoryLazy,
            sessionManager = mockSessionManager,
            remotePaymentInbox = mockRemotePaymentInbox,
            remotePaymentCoordinator = mockRemotePaymentCoordinator,
            paymentAttemptLedger = mockPaymentAttemptLedger,
            evidenciaEnElFolio = com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio(mockPaymentAttemptLedger, { libretaDelMotor }, { daoDelMotor }),
        )
        socketManager.connect("https://test.socket.io", "test-token")
    }

    /** Hito 3: con ellas, el folio del aviso es del motor (vive en `intentos`); en `null`, lo de siempre. */
    private var libretaDelMotor: com.avoqado.cobropropio.libreta.Libreta? = null
    private var daoDelMotor: com.avoqado.cobropropio.libreta.LibretaDao? = null

    @After
    fun tearDown() {
        capturedListeners.clear()
        unmockkAll()
    }

    // ========================================
    // CONNECTION TESTS
    // ========================================

    @Test
    fun `connect() should setup socket with correct URL and token`() = runTest(testDispatcher) {
        // Given
        val url = "https://test.socket.io"
        val token = "test-jwt-token"
        val capturedOptions = slot<IO.Options>()

        // Re-mock IO.socket with capture to inspect options
        every { IO.socket(any<URI>(), capture(capturedOptions)) } returns mockSocket

        // When
        socketManager.connect(url, token)

        // Then - Verify socket was created with correct options
        verify { IO.socket(any<URI>(), any<IO.Options>()) }

        // Verify auth token was set correctly
        val authMap = capturedOptions.captured.auth as? Map<*, *>
        assertThat(authMap).isNotNull()
        assertThat(authMap?.get("token")).isEqualTo(token)
    }

    @Test
    fun `connect() should emit Connected event on successful connection`() = runTest(testDispatcher) {
        // Given
        every { mockSocket.connected() } returns true

        // When - Simulate server connection
        capturedListeners[Socket.EVENT_CONNECT]?.call()

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.Connected::class.java)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `disconnect() should emit Disconnected event`() = runTest(testDispatcher) {
        // Given
        every { mockSocket.connected() } returns false

        // When - Simulate server disconnection
        capturedListeners[Socket.EVENT_DISCONNECT]?.call("io client disconnect")

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.Disconnected::class.java)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `connect() should emit ConnectionError on failure`() = runTest(testDispatcher) {
        // Given
        val errorMessage = "Connection timeout"

        // When - Simulate connection error
        capturedListeners[Socket.EVENT_CONNECT_ERROR]?.call(errorMessage)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.ConnectionError::class.java)
            assertThat((event as SocketEvent.ConnectionError).message).contains(errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `isConnected() should return socket connection state`() {
        // Given
        every { mockSocket.connected() } returns true

        // When
        val result = socketManager.isCurrentlyConnected()

        // Then
        assertThat(result).isTrue()
    }

    // ========================================
    // EVENT PARSING TESTS
    // ========================================

    @Test
    fun `terminal payment persists and queues before durable ACK`() = runTest(testDispatcher) {
        val markers = java.util.Collections.synchronizedList(mutableListOf<String>())
        val request = com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentRequest(
            amountCents = 10_000,
            tipCents = 1_000,
            rating = 5,
            skipReview = true,
            processedByStaffId = "staff-pos",
            socketRequestId = "req-durable",
        )
        coEvery { mockRemotePaymentInbox.receive(any()) } answers {
            markers += "persist"
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentReceiveDecision.Deliver(request)
        }
        every { mockRemotePaymentCoordinator.submitSocketPaymentRequest(request) } answers {
            markers += "queue"
            true
        }
        val ack = mockk<Ack>()
        every { ack.call(any()) } answers { markers += "ack" }

        capturedListeners["terminal:payment_request"]?.call(
            JSONObject().apply {
                put("requestId", "req-durable")
                put("amountCents", 10_000)
                put("tipCents", 1_000)
                put("rating", 5)
                put("skipReview", true)
                put("processedByStaffId", "staff-pos")
                put("venueId", "venue-1")
                put("timestamp", "2026-09-03T14:00:00Z")
            },
            ack,
        )

        verify(timeout = 2_000) { ack.call(any()) }
        // MockK anota la llamada antes de correr su respuesta: «ack» puede entrar a la lista un instante DESPUÉS del verify.
        assertThat(esperarEn(markers) { "ack" in it }).containsExactly("persist", "queue", "ack").inOrder()
    }

    @Test
    fun `N0 el parseo conserva attemptLinkVersion del payload y lo deja en cero cuando no viene`() = runTest(testDispatcher) {
        val recibidos = java.util.Collections.synchronizedList(mutableListOf<SocketEvent.TerminalPaymentRequest>())
        coEvery { mockRemotePaymentInbox.receive(any()) } answers {
            recibidos += firstArg<SocketEvent.TerminalPaymentRequest>()
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentReceiveDecision.AckOnly
        }
        val ack = mockk<Ack>(relaxed = true)
        capturedListeners["terminal:payment_request"]?.call(
            JSONObject().put("requestId", "req-con-bandera").put("venueId", "venue-1").put("amountCents", 10000)
                .put("attemptLinkVersion", 1),
            ack,
        )
        capturedListeners["terminal:payment_request"]?.call(
            JSONObject().put("requestId", "req-sin-bandera").put("venueId", "venue-1").put("amountCents", 10000),
            ack,
        )
        // Un servidor hostil o roto no puede mandar una versión negativa que la bandeja lea como «capacidad».
        capturedListeners["terminal:payment_request"]?.call(
            JSONObject().put("requestId", "req-negativa").put("venueId", "venue-1").put("amountCents", 10000)
                .put("attemptLinkVersion", -3),
            ack,
        )
        verify(timeout = 2000, exactly = 3) { ack.call(any()) }
        assertThat(copia(recibidos).map { it.requestId to it.attemptLinkVersion })
            .containsExactly("req-con-bandera" to 1, "req-sin-bandera" to 0, "req-negativa" to 0)
    }

    @Test
    fun `S5 payment_confirmed aplica el veredicto en la libreta ANTES de emitir y de avisar a la pantalla`() = runTest(testDispatcher) {
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        val orden = java.util.Collections.synchronizedList(mutableListOf<String>())
        val veredictos = java.util.Collections.synchronizedList(mutableListOf<com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento>())
        val resuelto = JSONObject().put("requestId", "req-s5").put("status", "success").put("paymentId", "pay-s5").toString()
        coEvery { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) } answers {
            veredictos += firstArg<com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento>()
            orden += "libreta"
            Result.success(com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO, true, resuelto, false))
        }
        every { mockSocket.emit("terminal:payment_result", any<JSONObject>()) } answers { orden += "emit"; mockSocket }
        val eventos = java.util.Collections.synchronizedList(mutableListOf<SocketEvent>())
        val recoleccion = launch { socketManager.events.collect { eventos += it } }

        capturedListeners["terminal:payment_confirmed"]?.call(
            JSONObject().put("requestId", "req-s5").put("attemptId", "att-s5").put("paymentId", "pay-s5")
                .put("amountCents", 10000).put("tipCents", 500).put("via", "webhook"),
        )
        verify(timeout = 2000) { mockSocket.emit("terminal:payment_result", match<JSONObject> { it.optString("paymentId") == "pay-s5" }) }
        assertThat(esperarEn(orden) { "emit" in it }).containsExactly("libreta", "emit").inOrder()
        val v = copia(veredictos).single()
        assertThat(v.attemptId).isEqualTo("att-s5")
        assertThat(v.requestId).isEqualTo("req-s5")
        assertThat(v.ganadorAcreditado).isEqualTo("pay-s5")
        assertThat(v.recordedVia).isEqualTo("webhook")
        assertThat(v.fuente).isEqualTo(com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento.Fuente.SOCKET_S5)
        // El aviso a la pantalla sale DESPUÉS del emit, en el hilo de IO: un `delay` del reloj virtual no lo espera.
        val confirmado = esperarEn(eventos) { vistos -> vistos.any { it is SocketEvent.TerminalPaymentConfirmed } }
            .filterIsInstance<SocketEvent.TerminalPaymentConfirmed>().singleOrNull()
        assertThat(confirmado).isNotNull()
        assertThat(confirmado!!.registrado).isTrue()
        recoleccion.cancel()
    }

    @Test
    fun `S5 de un folio del motor guarda la evidencia y cierra la solicitud con su cobro, sin repetirselo al SERVIDOR`() = runTest(testDispatcher) {
        val folio = "0123456789abcdef0123456789abcdef"
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        daoDelMotor = mockk { every { buscar(folio) } returns mockk { every { venueId } returns "venue-1" } }
        for (seGuardo in listOf(true, false)) {
            val solicitud = "req-motor-$seGuardo"
            libretaDelMotor = mockk {
                every { guardarEvidenciaDelServidor(com.avoqado.cobropropio.dominio.AttemptId(folio), "pay-m") } answers {
                    if (seGuardo) true else throw IllegalStateException("disco lleno")
                }
            }
            val eventos = java.util.Collections.synchronizedList(mutableListOf<SocketEvent>())
            val recoleccion = launch { socketManager.events.collect { eventos += it } }
            capturedListeners["terminal:payment_confirmed"]?.call(
                JSONObject().put("requestId", solicitud).put("attemptId", folio).put("paymentId", "pay-m").put("amountCents", 10000).put("tipCents", 0)
                    .put("via", "webhook").put("receipt", JSONObject().put("receiptUrl", "https://r/1").put("receiptAccessKey", "k-1")),
            )
            esperarEn(eventos) { v -> v.any { it is SocketEvent.TerminalPaymentConfirmed } }
            coVerify(exactly = if (seGuardo) 1 else 0) { mockRemotePaymentInbox.cerrarConCobro(solicitud, folio, "pay-m", "https://r/1", "k-1") }
            recoleccion.cancel()
        }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) }
        verify(exactly = 0) { mockSocket.emit("terminal:payment_result", any<JSONObject>()) }
    }

    /** El cobro ya consta (el SERVIDOR avisó y el folio lo guardó): que no se pueda cerrar la solicitud no tumba la app; la cierra la siguiente pasada. */
    @Test
    fun `S5 de un folio del motor con la base caida al cerrar la solicitud no tumba la app y el aviso se emite igual`() = runTest(testDispatcher) {
        val folio = "0123456789abcdef0123456789abcdef"
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        daoDelMotor = mockk { every { buscar(folio) } returns mockk { every { venueId } returns "venue-1" } }
        libretaDelMotor = mockk { every { guardarEvidenciaDelServidor(com.avoqado.cobropropio.dominio.AttemptId(folio), "pay-m") } returns true }
        coEvery { mockRemotePaymentInbox.cerrarConCobro(any(), any(), any(), any(), any()) } throws IllegalStateException("disco lleno")
        val eventos = java.util.Collections.synchronizedList(mutableListOf<SocketEvent>())
        val recoleccion = launch { socketManager.events.collect { eventos += it } }

        capturedListeners["terminal:payment_confirmed"]?.call(
            JSONObject().put("requestId", "req-1").put("attemptId", folio).put("paymentId", "pay-m").put("amountCents", 10000).put("tipCents", 0),
        )

        val vistos = esperarEn(eventos) { v -> v.any { it is SocketEvent.TerminalPaymentConfirmed } }
        assertThat(vistos.filterIsInstance<SocketEvent.TerminalPaymentConfirmed>().single().paymentId).isEqualTo("pay-m")
        recoleccion.cancel()
    }

    @Test
    fun `r13 P2-3 S5 - si el veredicto no quedo en la fila (falla o pertenencia), el listener deja la marca de dinero sin pantalla`() = runTest(testDispatcher) {
        // Codex r13: sin la pantalla de ese intento no hay otro consumidor que persista la evidencia; el `SharedFlow` puede perder
        // el aviso y la fila conservaría su liberación vieja hasta la siguiente recuperación.
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        coEvery { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) } answers {
            val v = firstArg<com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento>()
            if (v.attemptId == "att-falla") Result.failure(IllegalStateException("room caída"))
            else Result.success(com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_PERTENENCIA, false, null, false))
        }

        for (intento in listOf("att-falla", "att-ajeno")) {
            capturedListeners["terminal:payment_confirmed"]?.call(
                JSONObject().put("requestId", "req-$intento").put("attemptId", intento).put("paymentId", "pay-$intento")
                    .put("amountCents", 10000).put("tipCents", 0).put("via", "webhook"),
            )
        }
        // El listener despacha en `Dispatchers.IO` (tiempo real): se espera con `timeout`, no con el reloj virtual.
        coVerify(timeout = 3000) { mockPaymentAttemptLedger.marcarEvidenciaPositivaDelServidor("venue-1", "att-falla", any()) }
        coVerify(timeout = 3000) { mockPaymentAttemptLedger.marcarEvidenciaPositivaDelServidor("venue-1", "att-ajeno", any()) }
    }

    @Test
    fun `r15 P1 S5 - si la marca que aparta el aparato falla, el veredicto NO se aplica (queda para la consulta siguiente)`() = runTest(testDispatcher) {
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        coEvery { mockPaymentAttemptLedger.marcarEvidenciaPositivaDelServidor(any(), any(), any()) } returns Result.failure(java.io.IOException("disco lleno"))
        // «aplicar» funcionaría: lo que se prueba es que NI SE INTENTA sin la marca.
        coEvery { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO, true, null, false))
        val eventos = java.util.Collections.synchronizedList(mutableListOf<SocketEvent>())
        val recoleccion = launch { socketManager.events.collect { eventos += it } }

        capturedListeners["terminal:payment_confirmed"]?.call(
            JSONObject().put("requestId", "req-mf").put("attemptId", "att-mf").put("paymentId", "pay-mf")
                .put("amountCents", 10000).put("tipCents", 0).put("via", "webhook"),
        )
        val vistos = esperarEn(eventos) { v -> v.any { it is SocketEvent.TerminalPaymentConfirmed } }
        coVerify(exactly = 0) { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) }
        assertThat(vistos.filterIsInstance<SocketEvent.TerminalPaymentConfirmed>().single().registrado).isFalse()
        recoleccion.cancel()
    }

    @Test
    fun `r14 P1-2 S5 - la marca que aparta el aparato se escribe ANTES de aplicar el veredicto, aunque quede APLICADO`() = runTest(testDispatcher) {
        // Codex r14: con la marca primero no hay instante en que la fila tenga el veredicto sin la protección del aparato, y un
        // `GUARDADO_SIN_LIBERAR` (que «quedó en la fila» pero no promueve) tampoco se queda sin ella. 🔴 Codex r14 (P3): se espera
        // el EVENTO final del intento —el listener ya decidió— en vez de un reloj.
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        coEvery { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO, true, null, false))
        val eventos = java.util.Collections.synchronizedList(mutableListOf<SocketEvent>())
        val recoleccion = launch { socketManager.events.collect { eventos += it } }

        capturedListeners["terminal:payment_confirmed"]?.call(
            JSONObject().put("requestId", "req-ok").put("attemptId", "att-ok").put("paymentId", "pay-ok")
                .put("amountCents", 10000).put("tipCents", 0).put("via", "webhook"),
        )
        esperarEn(eventos) { v -> v.any { it is SocketEvent.TerminalPaymentConfirmed } }
        coVerifyOrder {
            mockPaymentAttemptLedger.marcarEvidenciaPositivaDelServidor("venue-1", "att-ok", any())
            mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any())
        }
        recoleccion.cancel()
    }

    @Test
    fun `S5 payment_confirmed trae la liga del recibo a la pantalla, y sin receipt en el payload llega nula`() =
        s5LigaDelRecibo(lecturaLenta = false)

    /**
     * La misma, con la ventana del cruce ABIERTA a propósito: la lista se recorre despacio y el segundo aviso llega a media
     * lectura (CI del PR #75, corrida 44160547325: `ConcurrentModificationException at ArrayList.java:1013`). Leer la lista
     * viva sin su candado truena siempre; leer una copia tomada bajo el candado, nunca.
     */
    @Test
    fun `S5 la liga del recibo llega aunque el segundo aviso caiga a media lectura de la lista`() =
        s5LigaDelRecibo(lecturaLenta = true)

    private fun s5LigaDelRecibo(lecturaLenta: Boolean) = runTest(testDispatcher) {
        // Testarudo 21-sep: cuando el webhook gana la carrera la pantalla verde nacía con `receiptUrl = ""` y el ticket de la
        // terminal salía sin QR hasta que el REST propio rellenaba la liga (2-3 s). El servidor ya manda `receipt` en el aviso.
        every { mockSecureStorage.getVenueId() } returns "venue-1"
        coEvery { mockPaymentAttemptLedger.aplicarVeredictoDelServidor(any()) } answers {
            if (lecturaLenta && firstArg<com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento>().requestId == "req-s5s") {
                Thread.sleep(300)   // el segundo aviso llega después, mientras la prueba ya está leyendo
            }
            Result.success(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                    com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO, true, null, false))
        }
        val eventos = java.util.Collections.synchronizedList(if (lecturaLenta) LentaAlRecorrer() else mutableListOf<SocketEvent>())
        val recoleccion = launch { socketManager.events.collect { eventos += it } }

        capturedListeners["terminal:payment_confirmed"]?.call(
            JSONObject().put("requestId", "req-s5r").put("attemptId", "att-s5r").put("paymentId", "pay-s5r")
                .put("amountCents", 10000).put("tipCents", 0).put("via", "webhook")
                .put("receipt", JSONObject().put("receiptUrl", "https://dashboard.avoqado.io/receipts/public/key-s5r").put("receiptAccessKey", "key-s5r")),
        )
        capturedListeners["terminal:payment_confirmed"]?.call(
            JSONObject().put("requestId", "req-s5s").put("attemptId", "att-s5s").put("paymentId", "pay-s5s")
                .put("amountCents", 10000).put("tipCents", 0).put("via", "webhook"),
        )
        // El listener despacha en `Dispatchers.IO` (tiempo real): un `delay` del reloj virtual de runTest no espera nada.
        val confirmados = esperarEn(eventos) { v -> v.filterIsInstance<SocketEvent.TerminalPaymentConfirmed>().size >= 2 }
            .filterIsInstance<SocketEvent.TerminalPaymentConfirmed>().associateBy { it.requestId }
        assertThat(confirmados.keys).containsExactly("req-s5r", "req-s5s")
        assertThat(confirmados.getValue("req-s5r").receiptUrl).isEqualTo("https://dashboard.avoqado.io/receipts/public/key-s5r")
        assertThat(confirmados.getValue("req-s5r").receiptAccessKey).isEqualTo("key-s5r")
        assertThat(confirmados.getValue("req-s5s").receiptUrl).isNull()   // servidor viejo: sin liga, sin reventar
        assertThat(confirmados.getValue("req-s5s").receiptAccessKey).isNull()
        recoleccion.cancel()
    }

    @Test
    fun `durable ACK remains accepted when in process navigation queue is full`() = runTest(testDispatcher) {
        val request = com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentRequest(
            amountCents = 10000, socketRequestId = "req-queued",
        )
        coEvery { mockRemotePaymentInbox.receive(any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentReceiveDecision.Deliver(request)
        every { mockRemotePaymentCoordinator.submitSocketPaymentRequest(request) } returns false
        val ack = mockk<Ack>(relaxed = true)
        capturedListeners["terminal:payment_request"]?.call(
            JSONObject().put("requestId", "req-queued").put("venueId", "venue-1").put("amountCents", 10000),
            ack,
        )
        verify(timeout = 2000) { ack.call(match<JSONObject> { it.optBoolean("accepted") }) }
    }

    @Test
    fun `active cancellation reports disposition without fabricating payment result`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-active") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACTIVE,
            )
        capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-active"))
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_cancel_disposition", match<JSONObject> {
                it.optString("requestId") == "req-active" && it.optString("disposition") == "ACTIVE"
            })
        }
        verify(exactly = 0) { mockSocket.emit("terminal:payment_result", any<JSONObject>()) }
    }

    @Test
    fun `accepted cancellation sends actual durable result and explicit disposition`() = runTest(testDispatcher) {
        val persisted = """{"requestId":"req-cancel","status":"cancelled"}"""
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-cancel") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACCEPTED, persisted,
            )
        capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-cancel"))
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_cancel_disposition", match<JSONObject> {
                it.optString("disposition") == "ACCEPTED"
            })
        }
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_result", match<JSONObject> { it.optString("status") == "cancelled" })
        }
    }

    // ═══ C.5 (11-sep): el cancel además AVISA a la pantalla, con su disposición y DESPUÉS de lo durable ═══

    @Test
    fun `connect() anuncia la version 2 del cancel - acepta cancelar tras reclamar`() = runTest(testDispatcher) {
        val capturedOptions = slot<IO.Options>()
        every { IO.socket(any<URI>(), capture(capturedOptions)) } returns mockSocket
        socketManager.connect("https://test.socket.io", "test-token")
        val authMap = capturedOptions.captured.auth as? Map<*, *>
        assertThat(authMap?.get("terminalPaymentCancelDispositionVersion")).isEqualTo("2")
    }

    @Test
    fun `la cancelacion aceptada publica el aviso local con su disposicion`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-aviso") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACCEPTED,
                """{"requestId":"req-aviso","status":"cancelled"}""",
            )
        socketManager.events.test {
            capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-aviso"))
            val evento = awaitItem() as com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalPaymentCancel
            assertThat(evento.requestId).isEqualTo("req-aviso")
            assertThat(evento.disposition).isEqualTo("ACCEPTED")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `una cancelacion ACTIVA tambien se avisa, para que la pantalla lo diga sin mentir`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-activo") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACTIVE,
            )
        socketManager.events.test {
            capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-activo"))
            val evento = awaitItem() as com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent.TerminalPaymentCancel
            assertThat(evento.disposition).isEqualTo("ACTIVE")
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ═══ SONDA de conciliación: contesta desde la bandeja durable y NUNCA entrega ═══

    @Test
    fun `connect() announces the probe capability in the handshake`() = runTest(testDispatcher) {
        val capturedOptions = slot<IO.Options>()
        every { IO.socket(any<URI>(), capture(capturedOptions)) } returns mockSocket
        socketManager.connect("https://test.socket.io", "test-token")
        val authMap = capturedOptions.captured.auth as? Map<*, *>
        assertThat(authMap?.get("terminalPaymentProbeVersion")).isEqualTo("1")
    }

    @Test
    fun `probe on a received request answers RECEIVED_CANCELLED with the durable result and never delivers`() = runTest(testDispatcher) {
        val persisted = """{"requestId":"req-probe","status":"cancelled","outcomeEvidence":"PRE_AUTHORIZATION"}"""
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-probe", any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.RECEIVED_CANCELLED, persisted,
            )
        capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-probe"))
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_probe_result", match<JSONObject> {
                it.optString("requestId") == "req-probe" &&
                    it.optString("disposition") == "RECEIVED_CANCELLED" &&
                    it.optJSONObject("finalResult")?.optString("outcomeEvidence") == "PRE_AUTHORIZATION"
            })
        }
        verify(timeout = 2000) { mockSocket.emit("terminal:payment_result", match<JSONObject> { it.optString("status") == "cancelled" }) }
        verify(exactly = 0) { mockRemotePaymentCoordinator.submitSocketPaymentRequest(any()) }
    }

    @Test
    fun `probe on an active attempt answers ACTIVE with no payment result`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-live", any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE,
            )
        capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-live"))
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_probe_result", match<JSONObject> { it.optString("disposition") == "ACTIVE" && !it.has("finalResult") })
        }
        verify(exactly = 0) { mockSocket.emit("terminal:payment_result", any<JSONObject>()) }
        verify(exactly = 0) { mockRemotePaymentCoordinator.submitSocketPaymentRequest(any()) }
    }

    // ═══ D26: al morir la pantalla dueña, se suelta la propiedad y se avisa lo que diría la sonda (si ya no es «viva») ═══

    @Test
    fun `D26 la pantalla que se fue cierra sus filas, suelta la propiedad y avisa el cese sin esperar la sonda`() = runTest(testDispatcher) {
        val orden = mutableListOf<String>()
        every { mockRemotePaymentCoordinator.soltarPropiedad("req-ida") } answers { orden += "soltar" }
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-ida", "venue-1") } answers {
            orden += "sonda"
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE, executionAlive = false, closedForExecution = true,
            )
        }
        socketManager.alMorirUnaPantallaDeCobro("req-ida", "venue-1") { orden += "filas" }
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_probe_result", match<JSONObject> {
                it.optString("requestId") == "req-ida" && it.optString("disposition") == "ACTIVE" &&
                    !it.optBoolean("executionAlive", true) && it.optBoolean("closedForExecution", false)
            })
        }
        assertThat(orden).containsExactly("filas", "soltar", "sonda").inOrder()
    }

    @Test
    fun `D26 si la bandeja todavia dice viva no se manda nada`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-viva", "venue-1") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE,
            )
        socketManager.alMorirUnaPantallaDeCobro("req-viva", "venue-1")
        coVerify(timeout = 2000) { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-viva", "venue-1") }
        Thread.sleep(300)
        verify(exactly = 1) { mockRemotePaymentCoordinator.soltarPropiedad("req-viva") }
        verify(exactly = 0) { mockSocket.emit("terminal:payment_probe_result", any<JSONObject>()) }
    }

    @Test
    fun `probe forwards the venue of the payload so a NOT_FOUND tombstone lands in the right tenant`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-none", "venue-7") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.NOT_FOUND,
            )
        capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-none").put("venueId", "venue-7"))
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_probe_result", match<JSONObject> { it.optString("requestId") == "req-none" && it.optString("disposition") == "NOT_FOUND" })
        }
        coVerify(exactly = 1) { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-none", "venue-7") }
        verify(exactly = 0) { mockRemotePaymentCoordinator.submitSocketPaymentRequest(any()) }
    }

    // ═══ B3 (22-oct, «ninguna duda de cobro sin salida»): la capacidad en el handshake y el estado de la ejecución en el payload ═══
    //
    // El SERVIDOR suelta SÓLO la ranura de la terminal con `disposition = ACTIVE` + `executionAlive = false` +
    // `closedForExecution = true`, y sólo de un socket que anunció `terminalPaymentExecutionVersion >= 1`. Compara con `===`:
    // los dos campos viajan como booleanos de JSON, nunca como texto.

    @Test
    fun `P1 el socket declara terminalPaymentExecutionVersion 1`() = runTest(testDispatcher) {
        val capturedOptions = slot<IO.Options>()
        every { IO.socket(any<URI>(), capture(capturedOptions)) } returns mockSocket
        socketManager.connect("https://test.socket.io", "test-token", terminalId = "AVQD-123")
        val authMap = capturedOptions.captured.auth as? Map<*, *>
        assertThat(authMap?.get("terminalPaymentExecutionVersion")).isEqualTo("1")
        // Las capacidades de antes siguen igual: anunciar una más no le quita nada a un servidor viejo.
        assertThat(authMap?.get("terminalPaymentAckVersion")).isEqualTo("1")
        assertThat(authMap?.get("terminalPaymentCancelDispositionVersion")).isEqualTo("2")
        assertThat(authMap?.get("terminalPaymentProbeVersion")).isEqualTo("1")
        assertThat(authMap?.get("terminalId")).isEqualTo("AVQD-123")
    }

    @Test
    fun `P1 la respuesta de la sonda lleva executionAlive y closedForExecution`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-cerrada", any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE,
                executionAlive = false, closedForExecution = true,
            )
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-viva", any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE,
            )
        capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-cerrada").put("venueId", "venue-1"))
        capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-viva").put("venueId", "venue-1"))

        // La evidencia completa: sin ejecución viva Y cerrada para ejecución.
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_probe_result", match<JSONObject> {
                it.optString("requestId") == "req-cerrada" && it.optString("disposition") == "ACTIVE" &&
                    it.opt("executionAlive") == false && it.opt("closedForExecution") == true && !it.has("finalResult")
            })
        }
        // Con la ejecución viva (lo de siempre) también viaja, explícito; para el servidor no es evidencia.
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_probe_result", match<JSONObject> {
                it.optString("requestId") == "req-viva" && it.optString("disposition") == "ACTIVE" &&
                    it.opt("executionAlive") == true && it.opt("closedForExecution") == false
            })
        }
        verify(exactly = 0) { mockSocket.emit("terminal:payment_result", any<JSONObject>()) }
        verify(exactly = 0) { mockRemotePaymentCoordinator.submitSocketPaymentRequest(any()) }
    }

    @Test
    fun `P1 la disposicion del cancel lleva executionAlive y closedForExecution`() = runTest(testDispatcher) {
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-cerrada") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACTIVE,
                executionAlive = false, closedForExecution = true,
            )
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-viva") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACTIVE,
            )
        capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-cerrada"))
        capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-viva"))

        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_cancel_disposition", match<JSONObject> {
                it.optString("requestId") == "req-cerrada" && it.optString("disposition") == "ACTIVE" &&
                    it.opt("executionAlive") == false && it.opt("closedForExecution") == true
            })
        }
        verify(timeout = 2000) {
            mockSocket.emit("terminal:payment_cancel_disposition", match<JSONObject> {
                it.optString("requestId") == "req-viva" && it.optString("disposition") == "ACTIVE" &&
                    it.opt("executionAlive") == true && it.opt("closedForExecution") == false
            })
        }
        verify(exactly = 0) { mockSocket.emit("terminal:payment_result", any<JSONObject>()) }
    }

    @Test
    fun `P2 sin cierre para ejecucion nunca sale executionAlive false`() = runTest(testDispatcher) {
        // La bandeja no arma esta combinación. Si algún día la armara, el socket no la deja salir a medias: «sin ejecución viva»
        // sin el cierre que lo respalda sería una afirmación sin evidencia; sale «puede seguir viva», el lado seguro.
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-a-medias", any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE,
                executionAlive = false, closedForExecution = false,
            )
        coEvery { mockRemotePaymentCoordinator.cancelSocketPaymentRequest("req-a-medias") } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDecision(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCancelDisposition.ACTIVE,
                executionAlive = false, closedForExecution = false,
            )
        // Revisión B3 (m1): la corrección no es silenciosa — deja un aviso con la solicitud, para poder diagnosticarla.
        val avisos = java.util.Collections.synchronizedList(mutableListOf<String>())
        val arbol = object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (priority == android.util.Log.WARN) avisos += message
            }
        }
        timber.log.Timber.plant(arbol)
        try {
            capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-a-medias").put("venueId", "venue-1"))
            capturedListeners["terminal:payment_cancel"]?.call(JSONObject().put("requestId", "req-a-medias"))

            verify(timeout = 2000) {
                mockSocket.emit("terminal:payment_probe_result", match<JSONObject> {
                    it.optString("requestId") == "req-a-medias" && it.opt("executionAlive") == true && it.opt("closedForExecution") == false
                })
            }
            verify(timeout = 2000) {
                mockSocket.emit("terminal:payment_cancel_disposition", match<JSONObject> {
                    it.optString("requestId") == "req-a-medias" && it.opt("executionAlive") == true && it.opt("closedForExecution") == false
                })
            }
            assertThat(copia(avisos).count { "req-a-medias" in it && "executionAlive" in it }).isEqualTo(2)
        } finally {
            timber.log.Timber.uproot(arbol)
        }
    }

    @Test
    fun `P2 la evidencia completa no deja aviso de correccion`() = runTest(testDispatcher) {
        // Control de m1: el caso normal (sin ejecución viva Y cerrada) sale tal cual y sin aviso.
        coEvery { mockRemotePaymentCoordinator.probeSocketPaymentRequest("req-completa", any()) } returns
            com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeAnswer(
                com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentProbeDisposition.ACTIVE,
                executionAlive = false, closedForExecution = true,
            )
        val avisos = java.util.Collections.synchronizedList(mutableListOf<String>())
        val arbol = object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (priority == android.util.Log.WARN) avisos += message
            }
        }
        timber.log.Timber.plant(arbol)
        try {
            capturedListeners["terminal:payment_probe"]?.call(JSONObject().put("requestId", "req-completa").put("venueId", "venue-1"))
            verify(timeout = 2000) {
                mockSocket.emit("terminal:payment_probe_result", match<JSONObject> {
                    it.optString("requestId") == "req-completa" && it.opt("executionAlive") == false && it.opt("closedForExecution") == true
                })
            }
            assertThat(copia(avisos).filter { "req-completa" in it }).isEmpty()
        } finally {
            timber.log.Timber.uproot(arbol)
        }
    }

    @Test
    fun `should parse payment_completed event correctly`() = runTest(testDispatcher) {
        // Given
        val paymentJson = JSONObject().apply {
            put("paymentId", "pay_123")
            put("amount", 5000) // $50.00 in cents
            put("currency", "USD")
            put("tableId", "table_1")
            put("orderId", "order_456")
            put("venueId", "venue_789")
            put("timestamp", "2025-01-15T10:30:00Z")
        }

        // When - Simulate server sending payment_completed event
        capturedListeners["payment_completed"]?.call(paymentJson)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.PaymentCompleted::class.java)

            val paymentEvent = event as SocketEvent.PaymentCompleted
            assertThat(paymentEvent.paymentId).isEqualTo("pay_123")
            assertThat(paymentEvent.amount).isEqualTo(5000)
            assertThat(paymentEvent.currency).isEqualTo("USD")
            assertThat(paymentEvent.tableId).isEqualTo("table_1")
            assertThat(paymentEvent.orderId).isEqualTo("order_456")

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `should parse system_alert event correctly`() = runTest(testDispatcher) {
        // Given
        val alertJson = JSONObject().apply {
            put("level", "critical")
            put("title", "Server Maintenance")
            put("message", "Server will restart in 5 minutes")
            put("targetRoles", org.json.JSONArray(listOf("ADMIN", "MANAGER")))
            put("venueId", "venue_123")
            put("timestamp", "2025-01-15T10:30:00Z")
        }

        // When
        capturedListeners["system_alert"]?.call(alertJson)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.SystemAlert::class.java)

            val alertEvent = event as SocketEvent.SystemAlert
            assertThat(alertEvent.level).isEqualTo("critical")
            assertThat(alertEvent.title).isEqualTo("Server Maintenance")
            assertThat(alertEvent.message).isEqualTo("Server will restart in 5 minutes")

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `should parse tpv_command event correctly`() = runTest(testDispatcher) {
        // Given
        val commandJson = JSONObject().apply {
            put("terminalId", "terminal_123")
            put("type", "MAINTENANCE_MODE")
            put("payload", JSONObject().apply {
                put("enabled", true)
            })
            put("requestedBy", "admin@example.com")
            put("venueId", "venue_123")
            put("timestamp", "2025-01-15T10:30:00Z")
        }

        // When
        capturedListeners["tpv_command"]?.call(commandJson)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.TPVCommand::class.java)

            val commandEvent = event as SocketEvent.TPVCommand
            assertThat(commandEvent.terminalId).isEqualTo("terminal_123")
            assertThat(commandEvent.commandType).isEqualTo("MAINTENANCE_MODE")
            assertThat(commandEvent.requestedBy).isEqualTo("admin@example.com")

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `should parse inventory_low_stock event correctly`() = runTest(testDispatcher) {
        // Given
        val inventoryJson = JSONObject().apply {
            put("rawMaterialId", "rm_123")
            put("rawMaterialName", "Tomatoes")
            put("currentStock", 5.0)
            put("unit", "kg")
            put("threshold", 10.0)
            put("venueId", "venue_123")
            put("timestamp", "2025-01-15T10:30:00Z")
        }

        // When
        capturedListeners["inventory_low_stock"]?.call(inventoryJson)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.InventoryLowStock::class.java)

            val inventoryEvent = event as SocketEvent.InventoryLowStock
            assertThat(inventoryEvent.rawMaterialName).isEqualTo("Tomatoes")
            assertThat(inventoryEvent.currentStock).isEqualTo(5.0)
            assertThat(inventoryEvent.threshold).isEqualTo(10.0)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `should parse printer_status event correctly`() = runTest(testDispatcher) {
        // Given
        val printerJson = JSONObject().apply {
            put("terminalId", "terminal_123")
            put("printerType", "THERMAL")
            put("status", "PAPER_LOW")
            put("errorMessage", "Paper running low")
            put("venueId", "venue_123")
            put("timestamp", "2025-01-15T10:30:00Z")
        }

        // When
        capturedListeners["printer_status"]?.call(printerJson)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.PrinterStatus::class.java)

            val printerEvent = event as SocketEvent.PrinterStatus
            assertThat(printerEvent.printerType).isEqualTo("THERMAL")
            assertThat(printerEvent.status).isEqualTo("PAPER_LOW")
            assertThat(printerEvent.errorMessage).isEqualTo("Paper running low")

            cancelAndIgnoreRemainingEvents()
        }
    }

    // ========================================
    // ROOM MANAGEMENT TESTS
    // ========================================

    @Test
    fun `joinVenueRoom() should emit correct room_join event`() {
        // Given
        val venueId = "venue_123"
        val capturedData = slot<JSONObject>()

        every { mockSocket.emit("join_room", capture(capturedData)) } returns mockSocket

        // When
        socketManager.joinVenueRoom(venueId)

        // Then
        verify { mockSocket.emit("join_room", any<JSONObject>()) }
        assertThat(capturedData.captured.getString("roomType")).isEqualTo("venue")
        assertThat(capturedData.captured.getString("venueId")).isEqualTo(venueId)
    }

    @Test
    fun `joinTableRoom() should emit correct room_join event with tableId`() {
        // Given
        val venueId = "venue_123"
        val tableId = "table_5"
        val capturedData = slot<JSONObject>()

        every { mockSocket.emit("join_room", capture(capturedData)) } returns mockSocket

        // When
        socketManager.joinTableRoom(venueId, tableId)

        // Then
        verify { mockSocket.emit("join_room", any<JSONObject>()) }
        assertThat(capturedData.captured.getString("roomType")).isEqualTo("table")
        assertThat(capturedData.captured.getString("venueId")).isEqualTo(venueId)
        assertThat(capturedData.captured.getString("tableId")).isEqualTo(tableId)
    }

    @Test
    fun `joinOrderRoom() should emit correct room_join event with orderId`() {
        // Given
        val venueId = "venue_123"
        val orderId = "order_456"
        val capturedData = slot<JSONObject>()

        every { mockSocket.emit("join_room", capture(capturedData)) } returns mockSocket

        // When
        socketManager.joinOrderRoom(venueId, orderId)

        // Then
        verify { mockSocket.emit("join_room", any<JSONObject>()) }
        assertThat(capturedData.captured.getString("roomType")).isEqualTo("order")
        assertThat(capturedData.captured.getString("venueId")).isEqualTo(venueId)
        assertThat(capturedData.captured.getString("orderId")).isEqualTo(orderId)
    }

    @Test
    fun `leaveRoom() should emit correct leave_room event`() {
        // Given
        val roomType = "venue"
        val venueId = "venue_123"
        val capturedData = slot<JSONObject>()

        every { mockSocket.emit("leave_room", capture(capturedData)) } returns mockSocket

        // When
        socketManager.leaveRoom(roomType, venueId)

        // Then
        verify { mockSocket.emit("leave_room", any<JSONObject>()) }
        assertThat(capturedData.captured.getString("roomType")).isEqualTo(roomType)
        assertThat(capturedData.captured.getString("venueId")).isEqualTo(venueId)
    }

    // ========================================
    // ERROR HANDLING TESTS
    // ========================================

    @Test
    fun `should handle malformed JSON gracefully without crashing`() = runTest(testDispatcher) {
        // Given - Invalid JSON (missing required fields)
        val malformedJson = JSONObject().apply {
            put("random_field", "invalid")
            // Missing paymentId, amount, etc.
        }

        // When - Try to parse as payment_completed
        capturedListeners["payment_completed"]?.call(malformedJson)

        // Then - Should not crash. Event is emitted with default/empty values
        // (parsePaymentEvent uses optString/optInt which return defaults for missing fields)
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.PaymentCompleted::class.java)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `should handle authentication_error event`() = runTest(testDispatcher) {
        // Given
        val authErrorJson = JSONObject().apply {
            put("error", "INVALID_TOKEN")
            put("message", "JWT token is invalid or expired")
        }

        // When
        capturedListeners["authentication_error"]?.call(authErrorJson)

        // Then
        socketManager.events.test {
            val event = awaitItem()
            assertThat(event).isInstanceOf(SocketEvent.AuthError::class.java)

            val authError = event as SocketEvent.AuthError
            assertThat(authError.error).isEqualTo("INVALID_TOKEN")
            assertThat(authError.message).isEqualTo("JWT token is invalid or expired")

            cancelAndIgnoreRemainingEvents()
        }
    }

    // ========================================
    // RENOVACIÓN DE LA SESIÓN DEL SOCKET (misma regla que TokenAuthenticator)
    // ========================================

    /**
     * Las listas de estas pruebas las llena OTRO hilo: el listener despacha en `Dispatchers.IO` y, con `UnconfinedTestDispatcher`,
     * la recolección de `events` corre en ese mismo hilo. Recorrer una `synchronizedList` (`none`, `filterIsInstance`, `map`,
     * Truth) sin su candado mientras ese hilo agrega da `ConcurrentModificationException` (S5 en el CI del PR #75, corrida
     * 44160547325, 17-nov-2026). Siempre se lee una copia tomada BAJO el candado.
     */
    private fun <T> copia(lista: MutableList<T>): List<T> = synchronized(lista) { lista.toList() }

    /**
     * Espera en tiempo REAL (el reloj virtual de `runTest` no espera al hilo de IO), hasta 3 s, a que la copia de [lista] cumpla
     * [condicion], y la devuelve: lo que se comprueba después es esa misma copia, nunca la lista viva.
     */
    private suspend fun <T> esperarEn(lista: MutableList<T>, condicion: (List<T>) -> Boolean): List<T> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(3000) {
                var vista = copia(lista)
                while (!condicion(vista)) {
                    kotlinx.coroutines.delay(20)
                    vista = copia(lista)
                }
                vista
            }
        }

    /** Una lista que tarda 100 ms en dar cada elemento al RECORRERLA (no al copiarla con `toArray`): abre la ventana del cruce. */
    private class LentaAlRecorrer : ArrayList<SocketEvent>() {
        override fun iterator(): MutableIterator<SocketEvent> {
            val real = super.iterator()
            return object : MutableIterator<SocketEvent> by real {
                override fun next(): SocketEvent {
                    Thread.sleep(100)
                    return real.next()
                }
            }
        }
    }

    private fun dispararErrorDeAuthDelSocket(errorDelRefresh: ApiException) {
        val authRepository = mockk<AuthRepository>()
        every { mockAuthRepositoryLazy.get() } returns authRepository
        coEvery { authRepository.refreshAccessToken() } returns com.jaac.avoqado_tpv.core.domain.models.Result.Error(errorDelRefresh)
        // El middleware del servidor rechaza el JWT → el socket intenta renovar por HTTP
        capturedListeners[Socket.EVENT_CONNECT_ERROR]?.call("Token has expired")
    }

    @Test
    fun `socket - un 401 del refresh avisa sesion expirada y deja de reintentar`() {
        dispararErrorDeAuthDelSocket(ApiException.HttpError(401, "Refresh token expired"))

        // La renovación corre en Dispatchers.IO: se espera a que avise
        verify(timeout = 3_000, exactly = 1) { mockSessionManager.notifySessionExpired() }
    }

    @Test
    fun `socket - un ValidationError local del refresh tambien avisa sesion expirada`() {
        // Sin refresh token / sin venue: no hay red de por medio y nunca podrá renovarse.
        // Antes el socket reintentaba para siempre (con espera) y nunca mandaba al PIN.
        dispararErrorDeAuthDelSocket(ApiException.ValidationError("No refresh token available. Please login again."))

        verify(timeout = 3_000, exactly = 1) { mockSessionManager.notifySessionExpired() }
    }

    // ========================================
    // STATE FLOW TESTS
    // ========================================

    @Test
    fun `isConnected StateFlow should update on connection changes`() = runTest(testDispatcher) {
        // Given - setup's connect() called disconnect() which emitted false
        every { mockSocket.connected() } returns false

        socketManager.isConnected.test {
            // Initial state (replayed from setup)
            assertThat(awaitItem()).isFalse()

            // When - Connect
            every { mockSocket.connected() } returns true
            capturedListeners[Socket.EVENT_CONNECT]?.call()

            // Then - Should emit true
            assertThat(awaitItem()).isTrue()

            // When - Disconnect
            every { mockSocket.connected() } returns false
            capturedListeners[Socket.EVENT_DISCONNECT]?.call("test disconnect")

            // Then - Should emit false
            assertThat(awaitItem()).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `events SharedFlow should emit multiple events in order`() = runTest(testDispatcher) {
        // Given
        val payment1 = JSONObject().apply {
            put("paymentId", "pay_1")
            put("amount", 1000)
            put("currency", "USD")
            put("venueId", "venue_1")
            put("timestamp", "2025-01-15T10:30:00Z")
        }

        val payment2 = JSONObject().apply {
            put("paymentId", "pay_2")
            put("amount", 2000)
            put("currency", "USD")
            put("venueId", "venue_1")
            put("timestamp", "2025-01-15T10:31:00Z")
        }

        socketManager.events.test {
            // When - Emit multiple events
            capturedListeners["payment_completed"]?.call(payment1)
            capturedListeners["payment_completed"]?.call(payment2)

            // Then - Should receive both in order
            val event1 = awaitItem()
            assertThat(event1).isInstanceOf(SocketEvent.PaymentCompleted::class.java)
            assertThat((event1 as SocketEvent.PaymentCompleted).paymentId).isEqualTo("pay_1")

            val event2 = awaitItem()
            assertThat(event2).isInstanceOf(SocketEvent.PaymentCompleted::class.java)
            assertThat((event2 as SocketEvent.PaymentCompleted).paymentId).isEqualTo("pay_2")

            cancelAndIgnoreRemainingEvents()
        }
    }

    // hz:15ec4b14:D7: el importe que se eligió en la caja.
    @Test
    fun `D7 la devolucion trae el importe y la propina de la caja, y sin ellos llega nula`() = runTest(testDispatcher) {
        fun pedido(id: String) = JSONObject().put("requestId", id).put("paymentId", "pay-1").put("maxRefundableCents", 12_000).put("venueId", "v1")

        socketManager.events.test {
            capturedListeners["terminal:refund_request"]?.call(pedido("con").put("amountCents", 5_000).put("tipRefundCents", 0))
            capturedListeners["terminal:refund_request"]?.call(pedido("sin"))
            capturedListeners["terminal:refund_request"]?.call(pedido("nulos").put("amountCents", JSONObject.NULL).put("tipRefundCents", JSONObject.NULL))

            val llegaron = List(3) { awaitItem() as SocketEvent.TerminalRefundRequest }
            assertThat(llegaron.map { it.amountCents }).containsExactly(5_000L, null, null).inOrder()
            assertThat(llegaron.map { it.tipRefundCents }).containsExactly(0, null, null).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `D7 la terminal repite el importe con el que abrio, y sin importe no manda la clave`() {
        val mandados = mutableListOf<JSONObject>()
        every { mockSocket.connected() } returns true
        every { mockSocket.emit("terminal:refund_result", capture(mandados)) } returns mockSocket

        socketManager.emitTerminalRefundResult("con", "opened", amountCents = 5_000)
        socketManager.emitTerminalRefundResult("sin", "opened")

        assertThat(mandados[0].getLong("amountCents")).isEqualTo(5_000)
        assertThat(mandados[1].has("amountCents")).isFalse()
    }
}
