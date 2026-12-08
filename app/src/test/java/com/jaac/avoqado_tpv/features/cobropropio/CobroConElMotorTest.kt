package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.FINALES_DE_VENTA
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.Causa
import com.avoqado.motorlab.Cierre
import com.avoqado.motorlab.CierrePendiente
import com.avoqado.motorlab.Informe
import com.avoqado.motorlab.LectorPax
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_HOST_RESPONDIO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_PREPARANDO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Task 6 (v4): la pantalla del motor sólo dice «Cobrado», «Rechazado» o «No se cobró» con respaldo, y lo lee de la fila del motor
 * con UN reloj por folio (V20). Base de la app en memoria con la libreta real (`Libreta.sobre` + `MarcaDelFinal`), el ledger real
 * (espiado: k), un motor falso que escribe la fila de `intentos` de su guion con el reloj virtual, y un lector doble.
 *
 * El reloj virtual también es el monotónico. Ojo: el ledger salta a `Dispatchers.IO` de verdad; con un plazo virtual pendiente, el
 * planificador adelanta el tiempo mientras espera ese hilo. Por eso cada prueba espera `arranco` (la barrera ya pasó) antes de
 * mover el reloj, y las escrituras de E3 y E4 se esperan con [alTerminarElAlcance].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CobroConElMotorTest {

    private lateinit var db: AvoqadoDatabase
    private lateinit var dao: PaymentAttemptDao
    private lateinit var marca: MarcaDelFinal
    private lateinit var libreta: Libreta

    /** El real prepara las filas; el cobro usa [espia] (los mismos mapas en memoria) para que k vea sólo lo suyo. */
    private lateinit var ledger: PaymentAttemptLedger
    private lateinit var espia: PaymentAttemptLedger

    private val planificador = TestCoroutineScheduler()
    private val prueba = StandardTestDispatcher(planificador)
    private val alcance = CoroutineScope(SupervisorJob() + prueba)
    private val tardias = MutableSharedFlow<Pair<AttemptId, EventoDeCobro>>(extraBufferCapacity = 64)
    private val informes = MutableStateFlow<Informe?>(null)
    private val motor = mockk<MotorDeCobro>()
    private val lector = mockk<LectorPax>()
    private val solicitud = SolicitudDeVenta(AttemptId.nuevo(), "venue-1", 12_300, Origen.VINCULADO_AL_POS, tocadoEn = 0)
    private val folio = solicitud.id.valor
    private val arranco = CompletableDeferred<Unit>()
    private val pintados = mutableListOf<PasoDelMotor>()
    private val pasadas = mutableListOf<Long>()

    /** Cada `Libreta.buscar` que llegó a la base; con [bloqueo], cada una espera (prueba t). */
    private val lecturas = AtomicInteger()
    @Volatile private var bloqueo: CountDownLatch? = null

    /** Se abre con la primera `Libreta.buscar` ya contada: en t la lectura corre en un hilo real y se cuenta cuando ya entró. */
    private val entro = CountDownLatch(1)

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().setQueryExecutor(Executor { it.run() }).setTransactionExecutor(Executor { it.run() }).build()
        dao = db.paymentAttemptDao()
        marca = MarcaDelFinal(dao)
        val base = db.libretaDao()
        val contada = object : LibretaDao by base {
            override fun buscar(id: String): IntentoEntity? {
                lecturas.incrementAndGet()
                entro.countDown()
                bloqueo?.await(30, TimeUnit.SECONDS)
                return base.buscar(id)
            }
        }
        libreta = Libreta.sobre(db, contada, marca)
        ledger = PaymentAttemptLedger(dao, mockk(relaxed = true))
        espia = spyk(ledger)
        // Sólo con el folio de la prueba: el cobro nunca toca otro (y `any()` no sabe fabricar un `AttemptId` válido).
        every { lector.soltarFolio(solicitud.id) } returns true
        every { lector.leyo(solicitud.id) } returns true
        every { lector.detener(solicitud.id) } just Runs
        every { lector.cerrarPendiente() } returns CierrePendiente.NO_SE_ABRIO
        every { lector.informes } returns informes
        every { motor.resolucionesTardias } returns tardias
        coEvery { motor.cortar(solicitud) } returns ResultadoDelCorte.CORTADO
        runBlocking { assertTrue(ledger.openAttempt(folio, "venue-1", "BLUMON", 12_300, 0, "FAST", CONTEXTO)) }
    }

    @After fun cerrar() {
        bloqueo?.countDown()
        try {
            soloEscribeLoPermitido()
        } finally {
            alcance.cancel()
            db.close()
        }
    }

    // ───────────── el motor falso, el lector y el reloj ─────────────

    private fun ahora(): Long = planificador.currentTime

    private fun venta() = IntentoEntity(
        attemptId = folio, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300, vinculado = true,
        posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
        origen = Origen.VINCULADO_AL_POS, creadoEnMs = ahora(),
    )

    /** Como la libreta: la fila y el gancho de la app en UNA transacción, con el gancho sólo en un final nuevo o al comprometerse. */
    private fun escribir(cambio: (IntentoEntity) -> IntentoEntity) = db.runInTransaction(Runnable {
        val base = db.libretaDao()
        val previa = base.buscar(folio)
        val nueva = cambio(previa ?: venta())
        if (previa == null) check(base.insertar(nueva) != -1L) else check(base.actualizar(nueva) == 1)
        val final = nueva.estado in FINALES_DE_VENTA && previa?.estado != nueva.estado
        // Task 6: pasar a `PENDIENTE` (la venta sale) no es compromiso.
        val compromiso = previa != null && previa.reverso in SIN_REVERSO && nueva.reverso !in SIN_REVERSO
        if (final || compromiso) marca.alTerminar(previa, nueva)
    })

    private fun anotar() = escribir { it }
    private fun enviar(enviadoEn: Long = ahora()) = escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = enviadoEn) }
    private fun aprobar(operacion: Long = 4_321_000L) = escribir {
        it.copy(
            estado = EstadoDelIntento.APROBADO, operationNumber = operacion, autorizacion = "AUT123", marca = Marca.VISA,
            bin = "400000", ultimos4 = "0010",
        )
    }
    private fun rechazar() = escribir { it.copy(estado = EstadoDelIntento.RECHAZADO, codigo = "51", leyenda = "FONDOS INSUFICIENTES") }
    private fun comprometer() = escribir { it.copy(reverso = EstadoDelReverso.COMPROMETIDO) }
    private fun noSalio(motivo: MotivoNoSalio) = escribir { it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = motivo) }

    private fun aprobado(operacion: Long = 4_321_000L) =
        EventoDeCobro.Aprobado(operacion, "AUT123", null, Marca.VISA, Medio.PLASTICO, "400000", "0010", null)

    private val rechazado = EventoDeCobro.Rechazado("51", "FONDOS INSUFICIENTES")

    private val tarjeta = tarjetaDelAprobado(Marca.VISA, "400000", "0010")

    private fun informe(de: AttemptId, cierre: Cierre) =
        Informe(de, Causa.LEIDA, null, null, null, null, null, null, emptySet(), cierre, emptyList(), null)

    /** El motor falso: su `cobrar` avisa que la barrera ya pasó y corre [pasos] (escribe la fila de `intentos` y emite). */
    private fun guion(pasos: suspend FlowCollector<EventoDeCobro>.() -> Unit) {
        every { motor.cobrar(solicitud, any()) } returns flow { arranco.complete(Unit); pasos() }
    }

    /** `PideTarjeta`, `ENVIADO` a los 2 s con `Autorizando`, y `PorConfirmar`: la fila queda `ENVIADO` + `NINGUNO`. */
    private fun guionPorConfirmar() = guion {
        anotar(); emit(EventoDeCobro.PideTarjeta); delay(2_000)
        enviar(); emit(EventoDeCobro.Autorizando); emit(EventoDeCobro.PorConfirmar(12_300))
    }

    private fun cobro(io: CoroutineDispatcher = prueba, agendar: () -> Unit = { pasadas += ahora() }) =
        CobroConElMotor(espia, motor, libreta, lector, alcance, agendar, ::ahora, io)

    private fun TestScope.enMarcha(c: CobroConElMotor = cobro(), reloj: RelojDelCobro = RelojDelCobro(Toque(solicitud.id, ahora()))) =
        async { c.cobrar(solicitud, reloj) { pintados += it } }

    private suspend fun salida(reloj: RelojDelCobro, flujoTerminado: Boolean) =
        salidaPorLaFilaDelMotor(libreta, reloj, flujoTerminado, tardias, alcance, { pasadas += ahora() }, ::ahora, cortar = null, io = prueba)

    /** E3 y E4 corren en el alcance de la app: se espera a que terminen, con su tiempo virtual. */
    private suspend fun alTerminarElAlcance() = alcance.coroutineContext.job.children.toList().joinAll()

    private suspend fun app() = dao.getById(folio)!!

    /** Sin suspender: lo que lee `agendarPasada` en el instante en que la llaman. */
    private fun estadoDeLaApp(): String = db.openHelper.readableDatabase
        .query("SELECT state FROM payment_attempts WHERE attempt_id = ?", arrayOf<Any?>(folio))
        .use { it.moveToFirst(); it.getString(0) }

    /** k: en TODAS las pruebas el cobro sólo escribe lo de E1, E3 y E4, cada una con su razón (ya no `motor_reversando`). */
    private fun soloEscribeLoPermitido() {
        // `match`, no `not(…)`/`or(…)` con valores sueltos: esos casaban también la razón permitida (medido en la primera corrida).
        coVerify(exactly = 0) { espia.markDiscardedBeforeCharge(any(), match { it != "motor_barrera" }) }
        coVerify(exactly = 0) {
            espia.markKernelRefused(any(), match { it != "motor_lector_ocupado" && it != "motor_contrato_distinto" })
        }
        coVerify(exactly = 0) { espia.markAuthorizing(any()) }
        coVerify(exactly = 0) { espia.markHostResponded(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { espia.markAuthorized(any(), any(), any(), any()) }
        coVerify(exactly = 0) { espia.markRecorded(any()) }
        coVerify(exactly = 0) { espia.markRecordFailed(any(), any()) }
        coVerify(exactly = 0) { espia.markIndeterminate(any(), any()) }
        coVerify(exactly = 0) { espia.markChipRechazoTrasAprobacion(any()) }
        coVerify(exactly = 0) { espia.markSinAutorizacion(any(), any(), any()) }
        coVerify(exactly = 0) { espia.reabrirSinAutorizacion(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { espia.reconocerCobroRegistrado(any(), any(), any(), any()) }
        coVerify(exactly = 0) { espia.declararSinCobroLocal(any(), any(), any(), any()) }
        coVerify(exactly = 0) { espia.marcarVetoDelServidor(any(), any(), any(), any()) }
        coVerify(exactly = 0) { espia.marcarEvidenciaPositivaDelServidor(any(), any(), any()) }
        coVerify(exactly = 0) { espia.markDeliveredToQueue(any()) }
        coVerify(exactly = 0) { espia.cerrarSolicitudSiCeso(any()) }
        coVerify(exactly = 0) { espia.sueltaElLectorAlTerminarElFlujo(any()) }
        coVerify(exactly = 0) { espia.cuarentenaDeHuerfanos(any()) }
        verify(exactly = 0) { espia.anotarEnDuda(any()) }
        coVerify(exactly = 0) { espia.openAttempt(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    // ───────────── E1: la barrera y el lector ─────────────

    @Test fun `a barrera en false no llama al motor`() = runTest(prueba) {
        coEvery { espia.markKernelEntered(folio) } returns false
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
        app().let { assertEquals(STATE_DESCARTADA, it.state); assertEquals("motor_barrera", it.lastError) }
        verify(exactly = 0) { motor.cobrar(solicitud, any()) }
        assertTrue(pintados.isEmpty())
    }

    /** T7/H7: la app ya no aparta el lector antes del motor (lo reserva el motor con el turno); al salir lo suelta. */
    @Test fun `l la app no aparta el lector y lo suelta al salir`() = runTest(prueba) {
        guion { anotar(); rechazar(); emit(rechazado) }
        enMarcha().await()
        alTerminarElAlcance()
        verify(exactly = 0) { lector.siguienteFolio(solicitud.id) }
        verifyOrder { motor.cobrar(solicitud, any()); lector.soltarFolio(solicitud.id) }
    }

    @Test fun `l2 el motor que lanza tambien suelta el lector y corta a los 60 s`() = runTest(prueba) {
        every { motor.cobrar(solicitud, any()) } returns flow { throw IllegalStateException("prueba") }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        assertEquals(60_000L, ahora())
        coVerify(exactly = 1) { motor.cortar(solicitud) }
        alTerminarElAlcance()
        verify(exactly = 1) { lector.soltarFolio(solicitud.id) }
    }

    @Test fun `o negativo cuya marca no entro no dice no se cobro`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); emit(EventoDeCobro.NoSeCobro) } // la marca de la app no entró
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals(STATE_KERNEL_ACTIVO, app().state)
    }

    @Test fun `o2 con la barrera y el descarte en falso no dice no se cobro`() = runTest(prueba) {
        coEvery { espia.markKernelEntered(folio) } returns false
        coEvery { espia.markDiscardedBeforeCharge(folio, any()) } returns false
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        assertEquals(STATE_PREPARANDO, app().state)
        verify(exactly = 0) { motor.cobrar(solicitud, any()) }
    }

    // ───────────── los finales del motor ─────────────

    @Test fun `c aprobado`() = runTest(prueba) {
        val alAgendar = mutableListOf<String>()
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(500)
            enviar(); emit(EventoDeCobro.Autorizando); delay(1_000)
            aprobar(); emit(aprobado())
        }
        val final = enMarcha(cobro(agendar = { alAgendar += estadoDeLaApp() })).await() as FinalDelMotor.Cobrado
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), pintados)
        assertEquals(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000), final.datos)
        // V27: la tarjeta que se pinta es la que MarcaDelFinal dejó en la fila de la app, columna por columna.
        val fila = app()
        assertEquals(final.datos.tarjeta.maskedPan, fila.maskedPan)
        assertEquals(final.datos.tarjeta.cardBrand.name, fila.cardBrand)
        assertEquals(final.datos.tarjeta.entryMode.name, fila.entryMode)
        assertEquals(final.datos.autorizacion, fila.authCode)
        assertEquals(final.datos.operacion.toString(), fila.operationId)
        assertEquals(final.datos.referencia, fila.referenceNumber)
        assertEquals(listOf(STATE_HOST_RESPONDIO), alAgendar) // una vez, después del commit
    }

    /** T4: la espera del turno se pinta con su texto, y cuenta DENTRO de los 60 s de preparación, desde el toque. */
    @Test fun `la espera del turno se pinta y cuenta dentro del plazo de preparacion`() = runTest(prueba) {
        guion {
            emit(EventoDeCobro.EsperandoElTurno); delay(10_000)
            emit(EventoDeCobro.EsperandoReversoAnterior); delay(30_000)
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(15_000)
            enviar(); emit(EventoDeCobro.Autorizando); delay(1_000)
            aprobar(); emit(aprobado())
        }
        assertTrue(enMarcha().await() is FinalDelMotor.Cobrado)
        assertEquals(
            listOf(PasoDelMotor.EsperandoElTurno, PasoDelMotor.TerminandoReversoAnterior, PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando),
            pintados,
        )
        assertEquals(56_000L, ahora())
        coVerify(exactly = 0) { motor.cortar(solicitud) }
    }

    /** T4: con el motor callado esperando el turno, la pantalla corta a los 60 s del toque, no después. */
    @Test fun `la espera del turno no alarga el plazo de preparacion`() = runTest(prueba) {
        guion { emit(EventoDeCobro.EsperandoReversoAnterior); delay(600_000) }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        assertEquals(60_000L, ahora())
        coVerify(exactly = 1) { motor.cortar(solicitud) }
    }

    @Test fun `c2 la pasada que lanza no cambia el cobrado`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); aprobar(); emit(aprobado()) }
        assertTrue(enMarcha(cobro(agendar = { throw IllegalStateException("prueba") })).await() is FinalDelMotor.Cobrado)
    }

    @Test fun `c3 una operacion que no cabe en Int va sin operacion, del evento y de la fila`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); aprobar(3_000_000_000L); emit(aprobado(3_000_000_000L)) }
        val delEvento = enMarcha().await() as FinalDelMotor.Cobrado
        assertNull(delEvento.datos.operacion)
        val deLaFila = salida(RelojDelCobro(Toque(solicitud.id, ahora())), flujoTerminado = true) as FinalDelMotor.Cobrado
        assertEquals(delEvento.datos, deLaFila.datos)
    }

    @Test fun `n lo que se traga una excepcion deja rastro con su clase y sin su mensaje`() = runTest(prueba) {
        val rastro = CopyOnWriteArrayList<String>()
        val arbol = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { rastro += message }
        }
        every { lector.soltarFolio(solicitud.id) } throws IllegalStateException("secreto") // E4
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando); aprobar(); emit(aprobado()) }
        val c = cobro(agendar = { throw IllegalArgumentException("secreto") }) // la pasada de registro
        Timber.plant(arbol)
        try {
            val final = async { c.cobrar(solicitud, RelojDelCobro(Toque(solicitud.id, ahora()))) { throw UnsupportedOperationException("secreto") } }
            assertTrue(final.await() is FinalDelMotor.Cobrado) // el final no cambia: sólo queda el rastro
            alTerminarElAlcance()
        } finally {
            Timber.uproot(arbol)
        }
        val delMotor = rastro.filter { "[Motor]" in it }
        for (clase in listOf("UnsupportedOperationException", "IllegalArgumentException", "IllegalStateException")) {
            assertTrue("falta $clase en $delMotor", delMotor.any { clase in it && "folio=…${folio.takeLast(4)}" in it })
        }
        // Ni el mensaje ni la excepción (Timber pegaría su traza, que lo trae), y del folio sólo los últimos 4.
        assertTrue(rastro.none { "secreto" in it })
        assertTrue(delMotor.none { folio in it })
    }

    @Test fun `d rechazado da la leyenda del banco`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); rechazar(); emit(rechazado) }
        assertEquals(FinalDelMotor.Rechazado("FONDOS INSUFICIENTES"), enMarcha().await())
        assertEquals(STATE_DESCARTADA, app().state)
    }

    @Test fun `e no salio al banco es no se cobro`() = runTest(prueba) {
        guion { noSalio(MotivoNoSalio.SIN_RED); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null)) }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
        assertEquals("motor_no_salio:SIN_RED", app().lastError)
    }

    @Test fun `g por confirmar con el reverso comprometido`() = runTest(prueba) {
        every { lector.soltarFolio(solicitud.id) } returns false // leyó: su marca del lector sigue mientras E4 espera el informe
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando)
            comprometer(); emit(EventoDeCobro.RevisandoConElBanco); emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
        // Al pintarse, el gancho ya la soltó en la transacción del compromiso.
        app().let { assertEquals(STATE_DESCARTADA, it.state); assertEquals("motor_reversando", it.lastError) }
        // Un cobro inmediato: con la marca del lector puesta la reserva lee las filas, y ésta ya no aparta el aparato.
        val otro = AttemptId.nuevo().valor
        assertTrue(ledger.hayLectorEnUso(excepto = otro))
        assertTrue(ledger.openAttempt(otro, "venue-1", "BLUMON", 5_000, 0, "FAST", CONTEXTO))
        // El final posterior del motor ya no entra (0 filas): la marca sigue siendo la del compromiso.
        escribir { it.copy(estado = EstadoDelIntento.NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO) }
        assertEquals("motor_reversando", app().lastError)
    }

    @Test fun `i el flujo termina sin final y la fila dice APROBADO`() = runTest(prueba) {
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando); aprobar() } // sin emitir el final
        val final = enMarcha().await() as FinalDelMotor.Cobrado
        assertEquals(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000), final.datos)
        assertEquals(1, pasadas.size)
    }

    @Test fun `j no se cobro reversada`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando); comprometer(); emit(EventoDeCobro.RevisandoConElBanco)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO) }
            emit(EventoDeCobro.NoSeCobro)
        }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
    }

    @Test fun `s contrato distinto no lee la fila del motor y suelta la de la app`() = runTest(prueba) {
        guion {
            db.libretaDao().insertar( // el mismo folio, de OTRA venta (otro importe) y aprobado
                venta().copy(importeCentavos = 99_900, estado = EstadoDelIntento.APROBADO, operationNumber = 4_321_000L, autorizacion = "AUT123"),
            )
            emit(EventoDeCobro.ContratoDistinto)
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        alTerminarElAlcance()
        assertEquals(0, lecturas.get())
        app().let { assertEquals(STATE_DESCARTADA, it.state); assertEquals("motor_contrato_distinto", it.lastError) }
    }

    @Test fun `k solo escribe lo de E1, E3 y E4`() = runTest(prueba) {
        guion { emit(EventoDeCobro.ContratoDistinto) }
        enMarcha().await()
        alTerminarElAlcance()
        coVerify(exactly = 1) { espia.markKernelEntered(folio) }
        coVerify(exactly = 1) { espia.markKernelRefused(folio, "motor_contrato_distinto") }
        coVerify(exactly = 1) { espia.marcarSdkRegreso(folio) }
        coVerify(exactly = 0) { espia.markDiscardedBeforeCharge(any(), any()) }
        // y lo prohibido, en esta y en todas: soloEscribeLoPermitido() en @After
    }

    // ───────────── cortar ─────────────

    @Test fun `b cortar antes de pedir tarjeta da el final del motor`() = runTest(prueba) {
        val cortado = CompletableDeferred<Unit>()
        coEvery { motor.cortar(solicitud) } coAnswers {
            noSalio(MotivoNoSalio.LECTURA_CORTADA) // el veto del corte
            cortado.complete(Unit)
            ResultadoDelCorte.CORTADO
        }
        guion { cortado.await(); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.LECTURA_CORTADA, null)) }
        val c = cobro()
        val r = enMarcha(c)
        arranco.await()
        assertEquals(ResultadoDelCorte.CORTADO, c.cortar())
        assertEquals(FinalDelMotor.NoSeCobro, r.await())
        coVerifyOrder { lector.detener(solicitud.id); motor.cortar(solicitud) }
        assertNull(c.cortar()) // sin venta en curso no hay nada que cortar
    }

    @Test fun `f cortar ya en autorizando no corta`() = runTest(prueba) {
        coEvery { motor.cortar(solicitud) } returns ResultadoDelCorte.YA_SALIO
        val sigue = CompletableDeferred<Unit>()
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); sigue.await(); aprobar(); emit(aprobado()) }
        val c = cobro()
        val r = enMarcha(c)
        arranco.await()
        runCurrent()
        assertEquals(ResultadoDelCorte.YA_SALIO, c.cortar())
        sigue.complete(Unit)
        assertTrue(r.await() is FinalDelMotor.Cobrado)
    }

    // ───────────── E4: el lector al salir ─────────────

    @Test fun `m informe ACREDITADO del mismo folio escribe el regreso`() = runTest(prueba) {
        every { lector.soltarFolio(solicitud.id) } returns false
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            informes.value = informe(solicitud.id, Cierre.ACREDITADO); rechazar(); emit(rechazado)
        }
        enMarcha().await()
        alTerminarElAlcance()
        coVerify(exactly = 1) { espia.marcarSdkRegreso(folio) }
        assertNotNull(app().sdkReturnedAt)
        assertFalse(ledger.hayLectorEnUso())
    }

    @Test fun `m2 solto antes de leer escribe el regreso`() = runTest(prueba) {
        guion { noSalio(MotivoNoSalio.SIN_RED); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null)) }
        enMarcha().await()
        alTerminarElAlcance()
        verify(exactly = 1) { lector.soltarFolio(solicitud.id) }
        coVerify(exactly = 1) { espia.marcarSdkRegreso(folio) }
    }

    @Test fun `m3 SIN_ACREDITAR reintenta el cierre cada 5 s y escribe solo cuando acredita`() = runTest(prueba) {
        every { lector.soltarFolio(solicitud.id) } returns false
        val llamadas = mutableListOf<Long>()
        val respuestas = ArrayDeque(listOf(CierrePendiente.SIN_ACREDITAR, CierrePendiente.SIN_ACREDITAR, CierrePendiente.ACREDITADO))
        every { lector.cerrarPendiente() } answers { llamadas += ahora(); respuestas.removeFirst() }
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            informes.value = informe(solicitud.id, Cierre.SIN_ACREDITAR); rechazar(); emit(rechazado)
        }
        enMarcha().await()
        val salio = ahora()
        alTerminarElAlcance()
        assertEquals(listOf(salio + 5_000, salio + 10_000, salio + 15_000), llamadas)
        coVerify(exactly = 1) { espia.marcarSdkRegreso(folio) }
    }

    @Test fun `m4 SIN_ACREDITAR que nunca acredita deja de intentar a los 150 s sin escribir`() = runTest(prueba) {
        every { lector.soltarFolio(solicitud.id) } returns false
        val llamadas = mutableListOf<Long>()
        every { lector.cerrarPendiente() } answers { llamadas += ahora(); CierrePendiente.SIN_ACREDITAR }
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            informes.value = informe(solicitud.id, Cierre.SIN_ACREDITAR); rechazar(); emit(rechazado)
        }
        enMarcha().await()
        val salio = ahora()
        alTerminarElAlcance()
        assertEquals((1..30).map { salio + it * 5_000L }, llamadas)
        coVerify(exactly = 0) { espia.marcarSdkRegreso(any()) }
    }

    @Test fun `m5 SIN_ACREDITAR y luego NO_SE_ABRIO (otro turno ya lo cerro) escribe el regreso`() = runTest(prueba) {
        every { lector.soltarFolio(solicitud.id) } returns false
        val respuestas = ArrayDeque(listOf(CierrePendiente.SIN_ACREDITAR, CierrePendiente.NO_SE_ABRIO))
        every { lector.cerrarPendiente() } answers { respuestas.removeFirst() }
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            informes.value = informe(solicitud.id, Cierre.SIN_ACREDITAR); rechazar(); emit(rechazado)
        }
        enMarcha().await()
        alTerminarElAlcance()
        verify(exactly = 2) { lector.cerrarPendiente() }
        coVerify(exactly = 1) { espia.marcarSdkRegreso(folio) }
    }

    @Test fun `v el informe de otra venta no tapa el de esta`() = runTest(prueba) {
        every { lector.soltarFolio(solicitud.id) } returns false
        every { lector.cerrarPendiente() } returns CierrePendiente.OCUPADO
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            delay(2_000); informes.value = informe(solicitud.id, Cierre.SIN_ACREDITAR)
            delay(1_000); informes.value = informe(AttemptId.nuevo(), Cierre.ACREDITADO) // la de otra venta lo reemplaza
            delay(1_000); rechazar(); emit(rechazado)
        }
        enMarcha().await()
        alTerminarElAlcance()
        verify(exactly = 1) { lector.cerrarPendiente() } // usó el SUYO (SIN_ACREDITAR), y OCUPADO lo detuvo
        coVerify(exactly = 0) { espia.marcarSdkRegreso(any()) }
    }

    // ───────────── la regla de los 30 s (V20) ─────────────

    @Test fun `p a los 59 s de enviadoEnMs sigue y al 60 dice no se pudo terminar sin escribir`() = runTest(prueba) {
        guionPorConfirmar()
        val r = enMarcha()
        arranco.await()
        advanceTimeBy(61_000 - ahora()) // enviadoEnMs = 2 s
        runCurrent()
        assertFalse(r.isCompleted)
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), pintados)
        assertEquals(STATE_KERNEL_ACTIVO, app().state)
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), r.await())
        assertEquals(62_000L, ahora())
        assertEquals(STATE_KERNEL_ACTIVO, app().state) // la fila de la app, intacta
    }

    @Test fun `la pantalla de hoy no confunde PENDIENTE con reverso`() = runTest(prueba) {
        // Task 6: la venta sale con `ENVIADO` + `PENDIENTE` (todavía no hay reverso empezado): sigue en «Autorizando…».
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(2_000)
            escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = ahora(), reverso = EstadoDelReverso.PENDIENTE) }
            emit(EventoDeCobro.Autorizando); emit(EventoDeCobro.PorConfirmar(12_300))
        }
        val r = enMarcha()
        arranco.await()
        advanceTimeBy(61_000 - ahora()) // enviadoEnMs = 2 s
        runCurrent()
        assertFalse("con PENDIENTE no dice «No se cobró»", r.isCompleted)
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), pintados)
        assertEquals(STATE_KERNEL_ACTIVO, app().state)
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), r.await())
        assertEquals(62_000L, ahora())
        assertEquals("el pendiente no soltó la fila de la app", STATE_KERNEL_ACTIVO, app().state)
    }

    @Test fun `p2 si a los 40 s la fila se compromete a reversar dice no se cobro`() = runTest(prueba) {
        guionPorConfirmar()
        val r = enMarcha()
        arranco.await()
        launch { delay(42_000 - ahora()); comprometer() }
        assertEquals(FinalDelMotor.NoSeCobro, r.await())
        assertTrue(ahora() in 42_000L..43_000L)
    }

    @Test fun `p3 si a los 40 s la fila se aprueba dice cobrado`() = runTest(prueba) {
        guionPorConfirmar()
        val r = enMarcha()
        arranco.await()
        launch { delay(42_000 - ahora()); aprobar() }
        assertEquals(FinalDelMotor.Cobrado(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000)), r.await())
        assertTrue(ahora() in 42_000L..43_000L)
        assertEquals(1, pasadas.size)
    }

    @Test fun `q fila ilegible es como ENVIADO sin compromiso`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            // Dañada: legible diría «No se cobró»; ilegible (BIN sin forma) no decide nada.
            db.libretaDao().actualizar(
                db.libretaDao().buscar(folio)!!.copy(estado = EstadoDelIntento.NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO, bin = "12AB"),
            )
            emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals(60_000L, ahora()) // tAutorizando + 60 s: ninguna lectura contestó
    }

    @Test fun `r NO_SE sin compromiso es no se pudo terminar y nunca no se cobro`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE) }; emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals("motor_no_se", app().lastError)
    }

    @Test fun `r2 NO_SE con el reverso que pudo entrar es no se cobro`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE, reverso = EstadoDelReverso.NO_CONCLUYENTE, pudoEntrar = true) }
            emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
    }

    @Test fun `t una lectura trabada no detiene el reloj`() = runTest(prueba) {
        bloqueo = CountDownLatch(1)
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(2_000)
            enviar(); emit(EventoDeCobro.Autorizando); delay(1_000); emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha(cobro(io = Dispatchers.IO)).await())
        assertTrue(ahora() in 61_000L..63_000L) // tAutorizando (2 s) + 60 s, ± 1 s
        assertTrue(entro.await(5, TimeUnit.SECONDS)) // la lectura corre en un hilo real: se cuenta cuando ya entró
        assertEquals(1, lecturas.get()) // una sola lectura en vuelo
    }

    @Test fun `u un solo reloj manda el mas temprano`() = runTest(prueba) {
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(2_000); enviar() // enviadoEnMs = 2 s
            delay(8_000); emit(EventoDeCobro.Autorizando); delay(1_000); emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals(62_000L, ahora()) // enviadoEnMs + 60 s, no tAutorizando (10 s) + 60 s
    }

    /** w: el motor falso nunca emite tras `PideTarjeta` (su `marcarEnviado` cuelga). Regresa el final y cuándo llegó. */
    private suspend fun TestScope.discoTrabado(corte: suspend () -> ResultadoDelCorte, antesDe: Long, cambio: (() -> Unit)? = null): Pair<FinalDelMotor, Long> {
        coEvery { motor.cortar(solicitud) } coAnswers { corte() }
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); awaitCancellation() }
        val r = enMarcha()
        arranco.await()
        if (cambio != null) launch { delay(70_000 - ahora()); cambio() }
        advanceTimeBy(antesDe - 1 - ahora())
        runCurrent()
        assertFalse("terminó antes de ${antesDe} ms", r.isCompleted)
        return r.await() to ahora()
    }

    @Test fun `w con CORTADO a los 60 s no se pudo preparar`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true) to 60_000L, discoTrabado({ ResultadoDelCorte.CORTADO }, antesDe = 60_000))
        coVerify(exactly = 1) { motor.cortar(solicitud) }
    }

    @Test fun `w2 con YA_SALIO sigue y a los 60 s del corte no se pudo terminar`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false) to 120_000L, discoTrabado({ ResultadoDelCorte.YA_SALIO }, antesDe = 120_000))
    }

    @Test fun `w3 con SIN_CONFIRMAR sigue y a los 60 s del corte no se pudo terminar`() = runTest(prueba) {
        assertEquals(
            FinalDelMotor.NoSePudo(antesDelBanco = false) to 120_000L, discoTrabado({ ResultadoDelCorte.SIN_CONFIRMAR }, antesDe = 120_000),
        )
    }

    @Test fun `w4 sin respuesta del corte en 6 s sigue y no se pudo terminar a los 60 s del corte`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false) to 126_000L, discoTrabado({ awaitCancellation() }, antesDe = 126_000))
    }

    @Test fun `w5 si la fila trae enviadoEnMs manda el mas temprano`() = runTest(prueba) {
        // El t0 del motor es anterior a marcarEnviado: enviadoEnMs (50 s) puede quedar antes del corte (60 s).
        val (final, cuando) = discoTrabado({ ResultadoDelCorte.YA_SALIO }, antesDe = 110_000) {
            escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = 50_000) }
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), final)
        assertEquals(110_000L, cuando)
    }

    @Test fun `x una reentrada no mueve el reloj`() = runTest(prueba) {
        escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = 5_000) }
        val reloj = RelojDelCobro(Toque(solicitud.id, 0)).apply { tAutorizando = 6_000 }
        val fines = mutableListOf<Pair<FinalDelMotor, Long>>()
        val primera = launch { delay(20_000); fines += salida(reloj, flujoTerminado = false) to ahora() }
        val segunda = launch { delay(40_000); fines += salida(reloj, flujoTerminado = true) to ahora() }
        joinAll(primera, segunda)
        val noSePudo = FinalDelMotor.NoSePudo(antesDelBanco = false)
        assertEquals(listOf(noSePudo to 65_000L, noSePudo to 65_000L), fines) // las dos a enviadoEnMs + 60 s
    }

    @Test fun `y lectura nula con el flujo vivo sigue y con el flujo terminado no se cobro`() = runTest(prueba) {
        val reloj = RelojDelCobro(Toque(solicitud.id, 0)).apply { tAutorizando = 1_000 }
        val vivo = async { salida(reloj, flujoTerminado = false) }
        advanceTimeBy(30_000)
        runCurrent()
        assertFalse(vivo.isCompleted)
        assertEquals(FinalDelMotor.NoSeCobro, salida(reloj, flujoTerminado = true))
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), vivo.await())
        assertEquals(61_000L, ahora())
    }

    @Test fun `x2 una reentrada despues del limite lee la fila una vez antes de rendirse`() = runTest(prueba) {
        val reloj = RelojDelCobro(Toque(solicitud.id, 0)).apply { tAutorizando = 0 } // límite: 60 s
        escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = 0) }
        delay(70_000)
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), salida(reloj, flujoTerminado = false))
        assertEquals(70_000L, ahora()) // sin esperar otro segundo
        assertEquals(1, lecturas.get())
        aprobar() // lo que ya se guardó manda aunque el límite haya pasado
        assertEquals(FinalDelMotor.Cobrado(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000)), salida(reloj, flujoTerminado = false))
        assertEquals(70_000L, ahora())
    }

    @Test fun `z el flujo callado tras Autorizando lee la fila al limite y APROBADO es cobrado`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); aprobar(); awaitCancellation() } // el aviso nunca sale
        assertEquals(FinalDelMotor.Cobrado(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000)), enMarcha().await())
        assertEquals(60_000L, ahora())
        assertEquals(1, pasadas.size)
    }

    @Test fun `z2 el flujo callado tras Autorizando con la fila ENVIADO no se pudo terminar al limite`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); awaitCancellation() }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals(60_000L, ahora())
        assertEquals(1, lecturas.get())
        assertEquals(STATE_KERNEL_ACTIVO, app().state)
    }

    @Test fun `un Aprobado tardio del mismo folio dentro de la espera es cobrado`() = runTest(prueba) {
        escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = 0) }
        val reloj = RelojDelCobro(Toque(solicitud.id, 0)).apply { tAutorizando = 0 }
        val r = async { salida(reloj, flujoTerminado = true) }
        advanceTimeBy(10_000)
        runCurrent()
        tardias.emit(AttemptId.nuevo() to aprobado()) // de otra venta: no cuenta
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(r.isCompleted)
        tardias.emit(solicitud.id to aprobado())
        assertEquals(FinalDelMotor.Cobrado(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000)), r.await())
        assertTrue(ahora() < 17_000)
        assertEquals(1, pasadas.size)
    }

    @Test fun `el folio del motor se distingue del UUID del SDK sin leer la base`() {
        assertTrue(esFolioDelMotor(solicitud.id.valor))
        assertFalse(esFolioDelMotor(UUID.randomUUID().toString()))
        assertFalse(esFolioDelMotor("A".repeat(32)))
        assertFalse(esFolioDelMotor(null))
    }

    private companion object {
        const val CONTEXTO = """{"cobradoPor":"MOTOR"}"""
        /** La regla de la libreta (Task 6): `PENDIENTE` no es un reverso empezado. */
        val SIN_REVERSO = setOf(EstadoDelReverso.NINGUNO, EstadoDelReverso.PENDIENTE)
    }
}
