package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.motor.Ocupacion
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.VENTA
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.domain.models.Result as AppResult
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import io.mockk.spyk
import java.math.BigDecimal
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.printer.QrDelRecibo
import com.jaac.avoqado_tpv.features.cobropropio.ArmadoDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotor
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.cobropropio.RegistradorDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.RegistroDelFolio
import com.jaac.avoqado_tpv.features.cobropropio.assumeElMotorSeOfrece
import com.jaac.avoqado_tpv.features.cobropropio.devolucionDelMotorQueEstorba
import com.jaac.avoqado_tpv.features.cobropropio.TextosDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.sesionDeCajaAbierta
import com.jaac.avoqado_tpv.features.cobropropio.ventaParaDevolver
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.presentation.angelpay.TextosNoSeCobro
import com.jaac.avoqado_tpv.features.payments.domain.models.ResultadoLigaRecibo
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.shift.data.task5RoomShiftRepository
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Task 16 (DP7, DP3, C14): el cobro con el motor entra por `PaymentViewModel.startPayment` (el VM de sandbox armado como en
 * `SinSdkConMotorTest`) sobre el banco de la Task 0: el motor REAL, la base REAL de la app, Blumon y el SERVIDOR simulados. Ningún
 * folio del motor escribe `payment_attempts` ni `pending_payments`; lo que ve la cajera sale de la fila `intentos`, y el aprobado se
 * registra con el mismo POST `/fast` por folio. Sin PAN, BIN, últimos 4 ni tags EMV (las lecturas son las sintéticas del banco).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
@OptIn(ExperimentalCoroutinesApi::class)
class SinFilaDeLaAppTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val storage = mockk<SecureStorage>(relaxed = true)

    private fun escena(
        turnos: (BancoSobreLaBase) -> ShiftRepository = { legacyShiftBoundaryFixture() },
        topeDelRegistro: Long = RegistradorDelMotor.TOPE_MS,
        prueba: Escena.() -> Unit,
    ) = BancoSobreLaBase(carpeta.newFolder()).use { b ->
        val e = Escena(b, turnos(b), topeDelRegistro)
        try {
            e.prueba()
        } finally {
            e.cerrar()
        }
    }

    // ── El recorrido completo ───────────────────────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `un recorrido completo del motor no deja filas en payment_attempts`() {
        assumeElMotorSeOfrece()
        escena {
            val folio = cobrar("100.00") // centavos 00: Blumon aprueba
            hasta("aprobado y registrado") { exito()?.receipt != null }
            sinFilaDeLaApp(folio, posts = 1)
            nuncaDijoNoSeCobro()
        }
        escena {
            val folio = cobrar("100.05") // 05: rechazo
            hasta("rechazado") { error() != null }
            assertFalse(error()!!.message in setOf(TextosNoSeCobro.TITULO, TextosDelMotor.NO_SE_PUDO_TERMINAR, TextosDelMotor.NO_SE_PUDO_PREPARAR))
            assertEquals(EstadoDelIntento.RECHAZADO, b.fila(AttemptId(folio))!!.estado)
            sinFilaDeLaApp(folio, posts = 0)
        }
        escena {
            val folio = cobrar("100.20") // 20: silencio y el reverso REVERSADA
            hasta("la venta llegó a Blumon") { b.blumon.simulador.pedidas(VENTA).isNotEmpty() }
            avanzarHasta("reverso confirmado en pantalla") { error() != null }
            assertEquals(TextosNoSeCobro.TITULO, error()!!.message)
            assertTrue(b.fila(AttemptId(folio))!!.reversoSalio)
            sinFilaDeLaApp(folio, posts = 0)
        }
    }

    /** El caso de la Task 6 desde `startPayment` (la incierta): «No se pudo terminar el cobro.», sin efectivo y nunca «No se cobró». */
    @Test(timeout = T) fun `el caso de Codex en pantalla`() = escena {
        assumeElMotorSeOfrece()
        val folio = cobrar("100.20")
        hasta("la venta llegó a Blumon") { b.blumon.simulador.pedidas(VENTA).isNotEmpty() }
        val antesDeAbrir = Pausa()
        val antesDelCommit = Pausa()
        val primerByte = Pausa()
        b.enCompuerta = { cuando, op -> if (op == COMPROMISO && cuando == Compuerta.ANTES_DE_ABRIR) antesDeAbrir.detener() }
        b.antesDelCommit = { if (it == COMPROMISO) antesDelCommit.detener() }
        b.reloj.avanzar(15_000)
        hasta("el compromiso llegó a su compuerta") { antesDeAbrir.llego }
        b.reloj.avanzar(15_000)
        b.bombearDurante(1_500) // t0+30: la pantalla relee la fila viva; nunca «No se cobró»
        nuncaDijoNoSeCobro()
        b.reloj.avanzar(9_000)
        antesDeAbrir.abrir()
        hasta("el compromiso llegó a su commit") { antesDelCommit.llego }
        b.antesDeEscribir = { if (it == 0L) primerByte.detener() }
        b.reloj.avanzar(3_000)
        antesDelCommit.abrir()
        hasta("la vuelta 1 va a escribir su primer byte") { primerByte.llego }
        b.reloj.avanzar(3_200)
        primerByte.abrir()
        avanzarHasta("la pantalla decidió") { error() != null }

        val e = error()!!
        assertEquals(TextosDelMotor.NO_SE_PUDO_TERMINAR, e.message)
        assertFalse("sin «Cobrar en efectivo»", e.showCashFallback)
        val f = b.fila(AttemptId(folio))!!
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertFalse(f.reversoSalio)
        nuncaDijoNoSeCobro()
        sinFilaDeLaApp(folio, posts = 0)
    }

    // ── DP3: la caja cerrada entre «Cobrar» y anotar ────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `la caja cerrada entre Cobrar y anotar es NoSalioAlBanco y ninguna fila`() =
        escena(turnos = { b -> conCajaAbierta(b) }) {
            assumeElMotorSeOfrece()
            b.alAnotar = { sesionDeCajaAbierta(b.db, it) }
            val folio = cobrar("100.00")
            armado.esperar("el VM entró al motor") { armado.ventaDelMotor() != null }
            assertEquals(0, b.ventas)
            // La caja se cierra (otra pantalla) ANTES de que el motor anote: el motor todavía no corrió nada (no se ha bombeado).
            b.db.openHelper.writableDatabase.execSQL(
                "UPDATE local_shift_sessions SET local_status = 'CLOSED', open_slot = NULL WHERE venue_id = ?", arrayOf(VENUE),
            )
            hasta("la pantalla decidió") { error() != null }
            assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, error()!!.message)
            assertEquals("nada salió al banco", 0, b.ventas)
            sinFilaDeLaApp(folio, posts = 0, conFilaDelMotor = false)
            nuncaDijoNoSeCobro()

            // Task 16 (rutas A7): la caja se vuelve a abrir y la cajera reintenta: es OTRO folio, y el viejo nunca llega al banco.
            b.db.openHelper.writableDatabase.execSQL(
                "UPDATE local_shift_sessions SET local_status = 'OPEN', open_slot = 1 WHERE venue_id = ?", arrayOf(VENUE),
            )
            vm.resetPayment()
            val otro = cobrar("100.00")
            assertNotEquals("el reintento es otro folio", folio, otro)
            hasta("el reintento cobra") { exito() != null }
            assertEquals(EstadoDelIntento.APROBADO, b.fila(AttemptId(otro))!!.estado)
            assertEquals("una sola venta al banco", 1, b.blumon.simulador.pedidas(VENTA).size)
            assertEquals("y es la del reintento", 1, b.blumon.simulador.pedidas(VENTA, AttemptId(otro)).size)
            assertTrue("el folio viejo nunca llegó al banco", b.blumon.simulador.pedidas(VENTA, AttemptId(folio)).isEmpty())
            assertNull("ni tiene fila", b.fila(AttemptId(folio)))
        }

    // ── Corrección #10: negocio sin turnos ──────────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `negocio sin turnos cobra igual`() {
        assumeElMotorSeOfrece()
        val sinTurnos = { b: BancoSobreLaBase -> task5RoomShiftRepository(b.db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = false) }
        repeat(2) { n ->
            escena(turnos = sinTurnos) {
                val folio = cobrar("100.00")
                hasta("aprobado #$n") { exito()?.receipt != null }
                assertEquals("NO_SHIFT_SYSTEM", b.fila(AttemptId(folio))!!.shiftMembership)
                sinFilaDeLaApp(folio, posts = 1)
            }
        }
    }

    // ── Corrección #11: el QR del recibo ────────────────────────────────────────────────────────────────────────────────

    @Test(timeout = T) fun `el QR del recibo sigue`() {
        assumeElMotorSeOfrece()
        escena {
            val folio = cobrar("100.00")
            hasta("con recibo") { exito()?.receipt != null }
            val recibo = exito()!!.receipt!!
            assertEquals(b.fila(AttemptId(folio))!!.servidorPagoId.let { "https://recibos.ejemplo/r/sim/$it?k=llave-$it" }, recibo.receiptUrl)
            assertTrue(QrDelRecibo.debeIntentarse(recibo.receiptUrl))
        }
        escena {
            b.servidor.reciboDelFast = null
            cobrar("100.00")
            hasta("sin recibo, pero ya no espera") { exito()?.receipt != null }
            assertFalse("sin QR", QrDelRecibo.debeIntentarse(exito()!!.receipt!!.receiptUrl))
        }
        // `/fast` más lento que su tope (aquí, tope 0) con la sesión abierta: «quedó en cola», nunca el texto del PIN.
        escena(topeDelRegistro = 0) {
            val folio = cobrar("100.00")
            hasta("quedó en cola") { exito()?.pendingSyncMessage != null }
            assertFalse(exito()!!.sesionCerradaSinRegistrar)
            assertNull(exito()!!.receipt)
            sinFilaDeLaApp(folio, posts = 0)
        }
        // …y con la sesión cerrada, el aviso del PIN.
        escena(topeDelRegistro = 0) {
            armado.autenticado = false
            cobrar("100.00")
            hasta("aviso del PIN") { exito()?.pendingSyncMessage != null }
            assertTrue(exito()!!.sesionCerradaSinRegistrar)
        }
    }

    // ── Arreglo r2 (B.1): la pasada que pide el «Cobrado» corre al momento y la pantalla espera el MISMO registro ─────────

    /**
     * El «Cobrado» pide la pasada de aprobados con el `agendarPasadaDeAprobados` del VM, y la pasada es la de producción
     * (`recoverDelMotor` contra el mismo SERVIDOR simulado, la MISMA recuperación que la pantalla, como el `@Singleton`). Aquí toma el
     * folio de la venta y deja su POST en vuelo ANTES de que la pantalla pida el suyo: la pantalla se une a ese registro y trae su
     * recibo, con un solo POST.
     */
    @Test(timeout = T) fun `la pasada del cobrado no le quita el recibo al registro en vivo`() = escena {
        assumeElMotorSeOfrece()
        // El VM agenda en el acto (Unconfined): el «Cobrado» no sigue hasta que la pasada, en IO, tiene su POST en el SERVIDOR.
        val enElActo = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pase = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val enVuelo = CountDownLatch(1)
            val soltar = CountDownLatch(1)
            b.servidor.alRecibirFast = { enVuelo.countDown(); soltar.await(T, MILLISECONDS) }
            every { armado.motorDelProceso.alcance } returns enElActo
            every { armado.motorDelProceso.pedirPasadaDeAprobados(any()) } answers {
                pase.launch { recuperacion.recoverDelMotor(VENUE, System.currentTimeMillis()) }
                check(enVuelo.await(T, MILLISECONDS)) { "la pasada no llegó al SERVIDOR" }
            }
            vm.fabricaDelCobro = { m, _ -> CobroConElMotor(m, b.libreta, mockk(relaxed = true), armado.alcance, vm::agendarPasadaDeAprobados, b.reloj::ahora) }
            // Arreglo r3 (B7): se suelta el POST de la pasada cuando la pantalla YA se unió a su registro: sin suspender (UNDISPATCHED),
            // `registrarYa` corre hasta esperar el registro en vuelo, que sigue detenido en el SERVIDOR. Sin reloj de pared.
            vm.registroDelMotor = { f ->
                coroutineScope {
                    val pantalla = async(start = CoroutineStart.UNDISPATCHED) { RegistradorDelMotor(b.libreta, recuperacion).registrarYa(f) }
                    soltar.countDown()
                    pantalla.await()
                }
            }
            val folio = cobrar("100.00")
            hasta("aprobado y con su registro") { exito()?.receipt != null || exito()?.pendingSyncMessage != null }
            assertNull("quedó en cola", exito()!!.pendingSyncMessage)
            assertEquals(
                "el recibo del registro en vivo",
                b.fila(AttemptId(folio))!!.servidorPagoId.let { "https://recibos.ejemplo/r/sim/$it?k=llave-$it" }, exito()!!.receipt!!.receiptUrl,
            )
            assertEquals("y es el pago de ESTA venta", b.fila(AttemptId(folio))!!.servidorPagoId, exito()!!.receipt!!.paymentId)
            sinFilaDeLaApp(folio, posts = 1)
        } finally {
            enElActo.cancel()
            pase.cancel()
        }
    }

    // ── Condición 13 (hz:4583764e:D3): un cobro que la CAJERA ya vio aprobado no es una tarjeta tardía ──────────────────────

    /**
     * El SERVIDOR abre el caso «Tarjeta aprobada tarde» con la edad del intento. Con el SERVIDOR caído al aprobar, la CAJERA ve «Cobrado» y el
     * registro sale minutos después: va sin edad. Si la pantalla se cerró antes del aprobado nadie lo vio, y va con ella.
     */
    @Test(timeout = T) fun `lo que la cajera ya vio cobrado se registra sin la edad de su intento, y lo que nadie vio, con ella`() {
        assumeElMotorSeOfrece()
        for (viva in listOf(true, false)) escena {
            vm.fabricaDelCobro = { m, _ -> CobroConElMotor(m, b.libreta, mockk(relaxed = true), armado.alcance, vm::agendarPasadaDeAprobados, b.reloj::ahora) }
            b.servidor.codigoDelFast = 503 // el SERVIDOR, caído al aprobar
            val enElBanco = Pausa()
            if (!viva) b.blumon.simulador.alRecibirVenta.let { deAntes -> b.blumon.simulador.alRecibirVenta = { deAntes(it); enElBanco.detener() } }
            val folio = AttemptId(cobrar("100.00"))
            if (!viva) { // la pantalla se cierra con la venta en el banco
                hasta("la venta llegó al banco") { enElBanco.llego }
                armado.morir()
                enElBanco.abrir()
            }
            hasta("aprobada") { b.fila(folio)?.estado == EstadoDelIntento.APROBADO }
            if (viva) hasta("la CAJERA ve «Cobrado»") { exito() != null }

            b.servidor.codigoDelFast = null
            hasta("se registró") {
                runBlocking { recuperacion.recoverDelMotor(VENUE, System.currentTimeMillis() + LedgerApprovalRecovery.pausaBlumon(9)) }
                b.fila(folio)?.registro == EstadoDelRegistro.REGISTRADO
            }
            val conEdad = b.postsFast.map { "edadDelIntentoMs" in it.body.clone().readUtf8() }
            assertEquals("con la pantalla ${if (viva) "viva" else "cerrada"}", List(conEdad.size) { !viva }, conEdad)
        }
    }

    // ── hz:6e9bf65f:D8: «Ticket pendiente» se completa solo ─────────────────────────────────────────────────────────────

    /**
     * El SERVIDOR no contesta al aprobar y la CAJERA se queda con el aviso (el ámbar o, con la sesión cerrada, el del PIN). Minutos después la
     * pasada registra el cobro: la pantalla lo nota sola, pone el recibo de ESE pago y salir ya no vuelve a pintar el cobro.
     */
    @Test(timeout = T) fun `el ticket pendiente se completa solo cuando la pasada registra el cobro`() {
        assumeElMotorSeOfrece()
        for (conSesion in listOf(true, false)) escena {
            armado.autenticado = conSesion
            val espera = Espera(this)
            val folio = ticketPendiente()
            assertEquals("el aviso del PIN sólo sin sesión", !conSesion, exito()!!.sesionCerradaSinRegistrar)

            b.servidor.codigoDelFast = null
            hasta("la pasada lo registró") {
                runBlocking { recuperacion.recoverDelMotor(VENUE, System.currentTimeMillis() + LedgerApprovalRecovery.pausaBlumon(9)) }
                b.fila(folio)?.registro == EstadoDelRegistro.REGISTRADO
            }
            espera.unaVuelta()
            hasta("la pantalla trae el recibo") { exito()?.receipt != null }
            val pago = b.fila(folio)!!.servidorPagoId
            assertEquals("el recibo es de ESTE pago", pago, exito()!!.receipt!!.paymentId)
            assertEquals("https://recibos.ejemplo/r/sim/$pago?k=llave-$pago", exito()!!.receipt!!.receiptUrl)
            assertNull("sin el aviso", exito()!!.pendingSyncMessage)
            assertFalse(exito()!!.sesionCerradaSinRegistrar)

            val preguntas = espera.empezadas.get()
            vm.resetPayment()
            assertEquals("salir ya no vuelve a pintar el cobro", PaymentState.Idle, vm.state.value)
            repeat(3) { armado.principal.scheduler.advanceTimeBy(5_001); b.bombearDurante(50) }
            assertEquals(PaymentState.Idle, vm.state.value)
            assertEquals("la espera terminó", preguntas, espera.empezadas.get())
            sinFilaDeLaApp(folio.valor, posts = RecordPaymentUseCase.MAX_RETRIES + 1)
        }
    }

    @Test(timeout = T) fun `mientras el SERVIDOR sigue caido la espera del recibo no manda nada de mas`() = escena {
        assumeElMotorSeOfrece()
        val espera = Espera(this)
        val folio = ticketPendiente()
        repeat(3) {
            espera.unaVuelta()
            assertNotNull("el aviso sigue", exito()!!.pendingSyncMessage)
            assertNull(exito()!!.receipt)
        }
        sinFilaDeLaApp(folio.valor, posts = RecordPaymentUseCase.MAX_RETRIES) // sólo los de la primera toma: manda la pausa
    }

    /**
     * Auditoría r1: el SERVIDOR registra el cobro por su cuenta (el aviso de Blumon) y la evidencia no trae el recibo. La pantalla decía «Total
     * pagado $0.00», sin QR y sin el aviso: ahora le pide el ticket de ese pago, y mientras no llegue sigue «Ticket pendiente».
     */
    @Test(timeout = T) fun `el cobro que registro el SERVIDOR trae su ticket con su importe y nunca en ceros`() {
        assumeElMotorSeOfrece()
        fun Escena.traeSuTicket() {
            hasta("la pantalla trae el recibo") { exito()?.receipt != null }
            val recibo = exito()!!.receipt!!
            assertEquals("el total que ve la cajera", 0, BigDecimal("100.00").compareTo(recibo.totalAmount))
            assertEquals(0, BigDecimal("100.00").compareTo(recibo.baseAmount))
            assertEquals("el QR es de ESE pago", PAGO to ligaDe(PAGO).receiptUrl, recibo.paymentId to recibo.receiptUrl)
            assertNull("sin el aviso", exito()!!.pendingSyncMessage)
            assertTrue("ningún otro recibo antes: $historia", historia.filterIsInstance<PaymentState.Success>().all { it.receipt == null || it.receipt == recibo })
            vm.resetPayment()
            assertEquals("salir ya no vuelve a pintar el cobro", PaymentState.Idle, vm.state.value)
        }
        // En vivo: la evidencia llega mientras los envíos de la terminal fallan.
        escena {
            liga = { _, pago -> ligaDe(pago) }
            b.servidor.codigoDelFast = 503
            val folio = AttemptId(cobrar("100.00"))
            hasta("el envío 1") { b.postsFast.isNotEmpty() }
            assertTrue(b.libreta.guardarEvidenciaDelServidor(folio, PAGO))
            for (n in 2..RecordPaymentUseCase.MAX_RETRIES) hasta("el envío $n") { b.postsFast.size >= n }
            traeSuTicket()
        }
        // Minutos después, con «Ticket pendiente» a la vista.
        escena {
            val espera = Espera(this)
            val comanda = ComandaDeFolio("cordendelaprueba000000001", "W-1", nombre = null, nota = null, renglones = emptyList())
            val folio = ticketPendiente { vm.setFolio(comanda) }
            assertTrue(b.libreta.guardarEvidenciaDelServidor(folio, PAGO))
            espera.unaVuelta()
            assertNull("sin su ticket no se da por completo", exito()!!.receipt)
            assertNotNull("el aviso sigue", exito()!!.pendingSyncMessage)
            verify(exactly = 0) { armado.despuesDeCobrarFolio.alConfirmarse(any()) }

            liga = { _, pago -> ligaDe(pago) }
            espera.unaVuelta()
            traeSuTicket()
            verify(exactly = 1) { armado.despuesDeCobrarFolio.alConfirmarse(comanda) }
            sinFilaDeLaApp(folio.valor, posts = RecordPaymentUseCase.MAX_RETRIES) // pedir el ticket no manda el cobro otra vez
        }
    }

    /** Salir con el cobro pendiente vuelve a pintar el éxito y a registrar: con las dos esperas, la de antes le quitaría el aviso a la mitad. */
    @Test(timeout = T) fun `al volver a pintarse el exito queda una sola espera del recibo`() = escena {
        assumeElMotorSeOfrece()
        vm.registroDelMotor = { null }
        quedaPendiente()
        val laDeAntes = armado.esperaDelRecibo()!!
        assertTrue(laDeAntes.isActive)
        vm.resetPayment()
        hasta("la espera nueva") { armado.esperaDelRecibo() !== laDeAntes }
        assertFalse("la de antes se cortó", laDeAntes.isActive)
        assertTrue(armado.esperaDelRecibo()!!.isActive)
    }

    /** La pregunta seguía en vuelo cuando la pantalla pasó a otro cobro: su respuesta no lo toca, y ya nadie vuelve a preguntar. */
    @Test(timeout = T) fun `la respuesta tardia no toca el cobro que ya esta en pantalla`() {
        assumeElMotorSeOfrece()
        for (tardia in listOf(RegistroDelFolio("pay-1", ArmadoDelMotor.recibo()), null)) escena {
            val puerta = CompletableDeferred<RegistroDelFolio?>()
            val preguntas = AtomicInteger()
            vm.registroDelMotor = { if (preguntas.incrementAndGet() == 1) null else puerta.await() }
            quedaPendiente()
            armado.principal.scheduler.advanceTimeBy(5_001)
            assertEquals("la pregunta va en vuelo", 2, preguntas.get())
            armado.otroCobroEnPantalla()
            puerta.complete(tardia)
            hasta("la espera terminó") { armado.esperaDelRecibo()!!.isCompleted }
            assertTrue("el que está en pantalla sigue sin resolver", armado.sinResolver())
            assertNull(exito()!!.receipt)
        }
    }

    /** El recibo puede llegar con esta pantalla tapada (una devolución que pidió el POS): las banderas ya son de la de encima. */
    @Test(timeout = T) fun `el recibo que llega con la pantalla tapada no suelta la terminal de la de encima`() = escena {
        assumeElMotorSeOfrece()
        var registro: RegistroDelFolio? = null
        vm.registroDelMotor = { registro }
        quedaPendiente()
        with(armado.estadoDelCobro) { entraPantallaDeCobro(); setChargeAttemptActive(true); setCharging(true) }
        registro = RegistroDelFolio("pay-1", ArmadoDelMotor.recibo())
        armado.principal.scheduler.advanceTimeBy(5_001)
        hasta("el recibo") { exito()?.receipt != null }
        assertTrue(armado.estadoDelCobro.isCharging())
        assertTrue(armado.estadoDelCobro.isChargeAttemptActive())
    }

    /** «Ticket pendiente» con lo que la prueba puso en `registroDelMotor` (sin red ni envíos): la venta terminó y la espera corre. */
    private fun Escena.quedaPendiente() {
        cobrar("100.00")
        hasta("la espera") { armado.esperaDelRecibo() != null && armado.flujo()?.isActive != true && !armado.estadoDelCobro.isCharging() }
    }

    /** Aprobado con el SERVIDOR caído: la primera toma gasta sus envíos (~7.5 s de pared), queda el aviso y la terminal, libre. */
    private fun Escena.ticketPendiente(alCobrar: () -> Unit = {}): AttemptId {
        b.servidor.codigoDelFast = 503
        val folio = AttemptId(cobrar("100.00"))
        alCobrar()
        for (n in 1..RecordPaymentUseCase.MAX_RETRIES) hasta("el envío $n") { b.postsFast.size >= n }
        hasta("el aviso") { exito()?.pendingSyncMessage != null }
        assertNull(exito()!!.receipt)
        hasta("la terminal no se queda cobrando") { !armado.estadoDelCobro.isCharging() }
        return folio
    }

    /** Las preguntas de la pantalla por su registro. Sus 5 s son del `Main` (virtuales) y la pregunta corre en hilos de verdad. */
    private class Espera(private val e: Escena) {
        val empezadas = AtomicInteger()
        private val terminadas = AtomicInteger()

        init {
            val deAntes = e.vm.registroDelMotor
            e.vm.registroDelMotor = { folio -> empezadas.incrementAndGet(); try { deAntes(folio) } finally { terminadas.incrementAndGet() } }
        }

        /** Pasan los 5 s y la pregunta termina. El reloj no se mueve con una pregunta en curso: sus topes también son virtuales. */
        fun unaVuelta() {
            val van = terminadas.get()
            e.hasta("la espera volvió a preguntar") {
                if (empezadas.get() == van) e.armado.principal.scheduler.advanceTimeBy(5_001)
                terminadas.get() > van
            }
        }
    }

    // ── C14: la segunda venta espera a que el motor quede libre ─────────────────────────────────────────────────────────

    @Test(timeout = T) fun `la segunda venta espera a que el motor quede libre`() = escena {
        assumeElMotorSeOfrece()
        // La venta anterior (silencio y un reverso que no contesta) todavía ocupa el motor con su reverso.
        val anterior = b.venta(70)
        b.cobrar(anterior)
        hasta("la anterior llegó a Blumon") { b.blumon.simulador.pedidas(VENTA).isNotEmpty() }
        avanzarHasta("el motor termina la anterior") { b.motor.ocupacion.value == Ocupacion.TERMINANDO_ANTERIOR }

        cobrar("100.00")
        armado.esperar("espera a la anterior") { (vm.state.value as? PaymentState.Processing)?.message == TextosDelMotor.TERMINANDO_EL_ANTERIOR }
        assertEquals("Terminando el cobro anterior…", (vm.state.value as PaymentState.Processing).message)
        assertEquals("todavía no cobra", 1, b.ventas)

        avanzarHasta("el motor quedó libre") { b.motor.ocupacion.value == Ocupacion.LIBRE }
        hasta("la segunda cobra") { exito()?.receipt != null }
        assertEquals(2, b.ventas)
        assertTrue("nunca «terminal ocupada»: $historia", historia.none { it is PaymentState.Error })
    }

    // ── Task 16 (rutas A9): tras un aprobado o un rechazo el motor queda libre en el acto ────────────────────────────────

    @Test(timeout = T) fun `dos ventas seguidas sin «Terminando el cobro anterior»`() = escena {
        assumeElMotorSeOfrece()
        // Un rechazo y un aprobado que terminan limpios: en cuanto el motor contesta su final, queda LIBRE (sin mover el reloj).
        for (centavos in listOf(5, 0)) {
            val anterior = b.venta(centavos)
            val final = b.esperar(b.cobrar(anterior)).last()
            assertTrue("$final", if (centavos == 5) final is EventoDeCobro.Rechazado else final is EventoDeCobro.Aprobado)
            assertEquals("libre en el acto tras $final", Ocupacion.LIBRE, b.motor.ocupacion.value)
        }
        cobrar("100.00")
        hasta("la siguiente cobra") { exito() != null }
        assertEquals(3, b.ventas)
        assertTrue(
            "nunca «Terminando el cobro anterior…»: $historia",
            historia.none { it is PaymentState.Processing && it.message == TextosDelMotor.TERMINANDO_EL_ANTERIOR },
        )
    }

    // ── La base ────────────────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * La Caja de verdad sobre la base del banco, abierta en este aparato (`MANAGED`). Sólo el turno del SERVIDOR (la consulta en vivo
     * antes de cobrar) es de prueba: dice que hay turno abierto.
     */
    private fun conCajaAbierta(b: BancoSobreLaBase): ShiftRepository {
        val real = task5RoomShiftRepository(b.db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true)
        runBlocking { withContext(Dispatchers.IO) { real.guardarAperturaLocal(VENUE, STAFF, BigDecimal.ZERO) } }
        return spyk(real).also { caja ->
            coEvery { caja.getCurrentShift(any()) } returns AppResult.Success(
                Shift(
                    id = "cturnodelaprueba000000001", venueId = VENUE, staffId = STAFF, staffName = "Prueba", startTime = "2026-12-04T17:00:00Z",
                    endTime = null, status = ShiftStatus.OPEN, startingCash = BigDecimal.ZERO, endingCash = null, totalSales = BigDecimal.ZERO,
                    totalTips = BigDecimal.ZERO, totalOrders = 0, totalCashPayments = BigDecimal.ZERO, totalCardPayments = BigDecimal.ZERO,
                    totalVoucherPayments = BigDecimal.ZERO, totalOtherPayments = BigDecimal.ZERO, totalProductsSold = 0, durationMinutes = null,
                ),
            )
        }
    }

    /** Una pausa en un hilo del motor, sólo la primera vez (como en `CasoDeCodexTest`). */
    private class Pausa {
        private val llegada = CountDownLatch(1)
        private val salida = CountDownLatch(1)
        private val usada = AtomicBoolean(false)

        fun detener() {
            if (!usada.compareAndSet(false, true)) return
            llegada.countDown()
            salida.await(T, MILLISECONDS)
        }

        val llego: Boolean get() = llegada.count == 0L

        fun abrir() = salida.countDown()
    }

    private companion object {
        const val T = 120_000L
        const val VENUE = "venue-1"
        const val STAFF = "staff-1"
        const val COMPROMISO = "comprometerYReclamar"

        /** El pago que el SERVIDOR registró por su cuenta y lo que contesta al pedirle su ticket. */
        const val PAGO = "pago-del-servidor"
        fun ligaDe(pago: String) = ResultadoLigaRecibo.Obtenida("https://recibos.ejemplo/r/sim/$pago?k=llave-$pago", true, "llave-$pago")
    }
}

/** El VM sobre el banco (también lo usan `LogSinTarjetaTest` y `DevolverConElMotorTest`): el motor, la libreta y el reloj del banco; el registro en vivo, el de producción contra el SERVIDOR simulado. */
internal class Escena(
    val b: BancoSobreLaBase, turnos: ShiftRepository, topeDelRegistro: Long,
    dueno: DuenoDelLector = DuenoDelLector.MOTOR, colaDeReembolsos: RefundQueueRepository = mockk(relaxed = true),
) {
    /** Lo que contesta el SERVIDOR al pedirle el ticket de un pago; sin red, mientras la prueba no diga otra cosa. */
    @Volatile var liga: (venueId: String, pagoId: String) -> ResultadoLigaRecibo = { _, _ -> ResultadoLigaRecibo.SinRed }

    /** Una sola recuperación para la escena, como el `@Singleton` de producción: el registro en vuelo de un folio es uno por proceso. */
    val recuperacion = recuperacion(b) { venueId, pagoId -> liga(venueId, pagoId) }
    val armado = ArmadoDelMotor(
        dueno, ledgerReal = PaymentAttemptLedger(b.db.paymentAttemptDao(), mockk(relaxed = true)), turnos = turnos, refundQueue = colaDeReembolsos,
        recuperacion = recuperacion,
    )
    val vm get() = armado.vm

    /** Todo lo que pintó la pantalla, en orden. */
    val historia = CopyOnWriteArrayList<PaymentState>()

    init {
        every { armado.motorDelProceso.libreta() } returns b.libreta
        coEvery { armado.motorDelProceso.motor(any()) } returns b.motor
        // Hito 3: la venta por reembolsar se busca en la libreta del banco, como en producción.
        coEvery { armado.motorDelProceso.ventaParaDevolver(any()) } answers { ventaParaDevolver(b.db.libretaDao(), firstArg()) }
        coEvery { armado.motorDelProceso.devolucionQueEstorba(any()) } answers { devolucionDelMotorQueEstorba(b.db.libretaDao(), firstArg()) }
        vm.monotonicClockMs = b.reloj::ahora
        vm.fabricaDelCobro = { m, _ -> CobroConElMotor(m, b.libreta, mockk(relaxed = true), armado.alcance, {}, b.reloj::ahora) }
        vm.registroDelMotor = { RegistradorDelMotor(b.libreta, recuperacion, topeDelRegistro).registrarYa(it) }
        armado.alcance.launch(Dispatchers.Unconfined) { vm.state.collect { historia += it } }
    }

    /** «Cobrar» con [monto]: devuelve el folio en cuanto el VM lo reservó. */
    fun cobrar(monto: String): String {
        armado.metodoDePago { submitAmount(monto) }
        vm.startPayment(monto)
        armado.esperar("el VM reservó el folio") { armado.folio() != null }
        return checkNotNull(armado.folio())
    }

    /** Bombea el motor (sin mover su reloj) hasta [cumple]. */
    fun hasta(que: String, cumple: () -> Boolean) = b.bombearHasta(que, cumple)

    /** Mueve el reloj del banco de 250 en 250 ms, dejando correr Room y la red entre pasos, hasta [cumple] (a lo más 120 s). */
    fun avanzarHasta(que: String, cumple: () -> Boolean) {
        val tope = b.reloj.ahora() + 120_000
        while (!cumple()) {
            if (b.reloj.ahora() >= tope) throw AssertionError("No se cumplió: $que. Estado=${vm.state.value}")
            b.bombearDurante(50)
            b.reloj.avanzar(250)
        }
    }

    fun error(): PaymentState.Error? = vm.state.value as? PaymentState.Error
    fun exito(): PaymentState.Success? = vm.state.value as? PaymentState.Success

    fun nuncaDijoNoSeCobro() = assertTrue(
        "la pantalla dijo «No se cobró»: $historia",
        historia.none { it is PaymentState.Error && it.message == TextosNoSeCobro.TITULO },
    )

    /** Por folio: ni `payment_attempts` ni `pending_payments`, su fila `intentos` existe y [posts] POST `/fast`. */
    fun sinFilaDeLaApp(folio: String, posts: Int, conFilaDelMotor: Boolean = true) {
        val (enLaApp, enCola) = runBlocking {
            withContext(Dispatchers.IO) {
                val base = b.db.openHelper.readableDatabase
                fun contar(sql: String) = base.query(sql, arrayOf(folio)).use { it.moveToFirst(); it.getInt(0) }
                contar("SELECT COUNT(*) FROM payment_attempts WHERE attempt_id = ?") to
                    contar("SELECT COUNT(*) FROM pending_payments WHERE idempotency_key = ?")
            }
        }
        assertEquals("payment_attempts de $folio", 0, enLaApp)
        assertEquals("pending_payments de $folio", 0, enCola)
        assertEquals("fila intentos de $folio", conFilaDelMotor, b.fila(AttemptId(folio)) != null)
        assertEquals("POST /fast de $folio", posts, b.servidor.postsFast.count { it.llave == folio })
        coVerify(exactly = 0) { armado.registrarPago(context = any(), cardDetails = any(), authorizationNumber = any(), referenceNumber = any()) }
    }

    fun cerrar() = armado.cerrar()
}

private fun recuperacion(b: BancoSobreLaBase, liga: suspend (String, String) -> ResultadoLigaRecibo) = LedgerApprovalRecovery(
    b.db.paymentAttemptDao(), FastPaymentRecorder(api(b)), mockk(), libretaDelMotor = { b.libreta }, daoDelMotor = { b.db.libretaDao() },
    liga = liga,
)

private fun api(b: BancoSobreLaBase): PaymentApiService = Retrofit.Builder().baseUrl(b.urlDelServidor + "api/v1/")
    .addConverterFactory(GsonConverterFactory.create()).build().create(PaymentApiService::class.java)
