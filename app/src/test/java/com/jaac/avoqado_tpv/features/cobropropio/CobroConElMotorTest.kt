package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Entrada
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
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.motor.LimiteDelFolio
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.LectorPax
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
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
 * Task 6 (v4) y Task 16: la pantalla del motor sólo dice «Cobrado», «Rechazado» o «No se cobró» con respaldo, y lo lee de la fila
 * del motor por `textoDeLaCajera` con UN reloj por folio (V20). Base de la app en memoria con la libreta real (`Libreta.sobre`),
 * un motor falso que escribe la fila de `intentos` de su guion con el reloj virtual (y dice si sigue siendo el dueño
 * del folio: [vivo]), y un lector doble. Task 16: el cobro no escribe NINGUNA fila de `payment_attempts` (se revisa en `@After`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CobroConElMotorTest {

    private lateinit var db: AvoqadoDatabase
    private lateinit var dao: PaymentAttemptDao
    private lateinit var libreta: Libreta

    private val planificador = TestCoroutineScheduler()
    private val prueba = StandardTestDispatcher(planificador)
    private val alcance = CoroutineScope(SupervisorJob() + prueba)
    private val tardias = MutableSharedFlow<Pair<AttemptId, EventoDeCobro>>(extraBufferCapacity = 64)
    private val motor = mockk<MotorDeCobro>()
    private val lector = mockk<LectorPax>()
    private val solicitud = SolicitudDeVenta(AttemptId.nuevo(), "venue-1", 12_300, Origen.VINCULADO_AL_POS, tocadoEn = 0)
    private val folio = solicitud.id.valor
    private val arranco = CompletableDeferred<Unit>()
    private val pintados = mutableListOf<PasoDelMotor>()
    private val pasadas = mutableListOf<Long>()
    /** `MotorDeCobro.trabajaEn(folio)`: el motor falso sigue siendo el dueño del folio (su venta o su reverso). */
    @Volatile private var vivo = true
    /** `MotorDeCobro.limiteDelFolio(folio)`: sin chip, el de siempre (el toque + 60 s). */
    @Volatile private var limite: () -> LimiteDelFolio = { LimiteDelFolio.DelToque }

    /** Cada `Libreta.buscar` que llegó a la base; con [bloqueo], cada una espera (prueba t). */
    private val lecturas = AtomicInteger()
    @Volatile private var bloqueo: CountDownLatch? = null

    /** Se abre con la primera `Libreta.buscar` ya contada: en t la lectura corre en un hilo real y se cuenta cuando ya entró. */
    private val entro = CountDownLatch(1)

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().setQueryExecutor(Executor { it.run() }).setTransactionExecutor(Executor { it.run() }).build()
        dao = db.paymentAttemptDao()
        val base = db.libretaDao()
        val contada = object : LibretaDao by base {
            override fun buscar(id: String): IntentoEntity? {
                lecturas.incrementAndGet()
                entro.countDown()
                bloqueo?.await(30, TimeUnit.SECONDS)
                return base.buscar(id)
            }
        }
        libreta = Libreta.sobre(db, contada)
        // Sólo con el folio de la prueba: el cobro nunca toca otro (y `any()` no sabe fabricar un `AttemptId` válido).
        every { lector.detener(solicitud.id) } just Runs
        every { motor.resolucionesTardias } returns tardias
        every { motor.trabajaEn(solicitud.id) } answers { vivo }
        every { motor.limiteDelFolio(solicitud.id) } answers { limite() }
        coEvery { motor.cortar(solicitud) } returns ResultadoDelCorte.CORTADO
    }

    @After fun cerrar() {
        bloqueo?.countDown()
        try {
            // Task 16: el cobro con el motor nunca crea ni toca una fila de la app.
            assertEquals(0, runBlocking { dao.getById(folio) }?.let { 1 } ?: 0)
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

    /** Como la libreta: la fila en UNA transacción. */
    private fun escribir(cambio: (IntentoEntity) -> IntentoEntity) = db.runInTransaction(Runnable {
        val base = db.libretaDao()
        val previa = base.buscar(folio)
        val nueva = cambio(previa ?: venta())
        if (previa == null) check(base.insertar(nueva) != -1L) else check(base.actualizar(nueva) == 1)
    })

    private fun anotar() = escribir { it }
    private fun enviar(enviadoEn: Long = ahora()) = escribir { it.copy(estado = EstadoDelIntento.ENVIADO, enviadoEnMs = enviadoEn) }
    private fun aprobar(operacion: Long = 4_321_000L, entrada: Entrada? = null, meses: Int? = null) = escribir {
        it.copy(
            estado = EstadoDelIntento.APROBADO, operationNumber = operacion, autorizacion = "AUT123", marca = Marca.VISA,
            bin = "400000", ultimos4 = "0010", entrada = entrada, meses = meses,
        )
    }
    private fun rechazar() = escribir { it.copy(estado = EstadoDelIntento.RECHAZADO, codigo = "51", leyenda = "FONDOS INSUFICIENTES") }
    private fun comprometer() = escribir { it.copy(reverso = EstadoDelReverso.COMPROMETIDO) }
    /** El cuerpo del reverso ya salió (la libreta lo sube con `reversoSalio`): sólo esto deja decir «No se cobró». */
    private fun salioElReverso() = escribir { it.copy(reverso = EstadoDelReverso.COMPROMETIDO, reversoSalio = true) }
    private fun noSalio(motivo: MotivoNoSalio) = escribir { it.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = motivo) }

    private fun aprobado(operacion: Long = 4_321_000L, entrada: Entrada? = null, meses: Int? = null) =
        EventoDeCobro.Aprobado(operacion, "AUT123", null, Marca.VISA, Medio.PLASTICO, "400000", "0010", null, entrada, meses = meses)

    private val rechazado = EventoDeCobro.Rechazado("51", "FONDOS INSUFICIENTES")

    private val tarjeta = tarjetaDelAprobado(Marca.VISA, "400000", "0010")

    /** El motor falso: su `cobrar` avisa que la barrera ya pasó y corre [pasos] (escribe la fila de `intentos` y emite). */
    private fun guion(pasos: suspend FlowCollector<EventoDeCobro>.() -> Unit) {
        every { motor.cobrar(solicitud, any(), any()) } returns flow { arranco.complete(Unit); pasos() }
    }

    /** `PideTarjeta`, `ENVIADO` a los 2 s con `Autorizando`, y `PorConfirmar`: la fila queda `ENVIADO` + `NINGUNO`. */
    private fun guionPorConfirmar() = guion {
        anotar(); emit(EventoDeCobro.PideTarjeta); delay(2_000)
        enviar(); emit(EventoDeCobro.Autorizando); emit(EventoDeCobro.PorConfirmar(12_300))
    }

    private fun cobro(io: CoroutineDispatcher = prueba, agendar: (AttemptId) -> Unit = { pasadas += ahora() }) =
        CobroConElMotor(motor, libreta, lector, alcance, agendar, ::ahora, io)

    private fun TestScope.enMarcha(c: CobroConElMotor = cobro(), reloj: RelojDelCobro = RelojDelCobro(Toque(solicitud.id, ahora()))) =
        async { c.cobrar(solicitud, reloj) { pintados += it } }

    private suspend fun salida(reloj: RelojDelCobro, flujoTerminado: Boolean, cortar: (suspend () -> ResultadoDelCorte)? = null) =
        salidaPorLaFilaDelMotor(
            libreta, reloj, flujoTerminado, tardias, alcance, { pasadas += ahora() }, ::ahora, trabajoVivo = { vivo }, cortar = cortar,
            limite = { motor.limiteDelFolio(solicitud.id) }, io = prueba,
        )

    /** Lo que el cobro deja corriendo en el alcance de la app (el flujo del motor), con su tiempo virtual. */
    private suspend fun alTerminarElAlcance() = alcance.coroutineContext.job.children.toList().joinAll()

    private fun filaDelMotor() = db.libretaDao().buscar(folio)!!

    // ───────────── sin fila de la app (Task 16) ─────────────

    @Test fun `l2 el motor que lanza corta a los 60 s`() = runTest(prueba) {
        every { motor.cobrar(solicitud, any(), any()) } returns flow { throw IllegalStateException("prueba") }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        assertEquals(60_000L, ahora())
        coVerify(exactly = 1) { motor.cortar(solicitud) }
    }

    /** Task 16: el evento solo no decide; la fila `ENVIADO` sin el reverso salido nunca es «No se cobró». */
    @Test fun `o un NoSeCobro que la fila no respalda no dice no se cobro`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); emit(EventoDeCobro.NoSeCobro) }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals(EstadoDelIntento.ENVIADO, filaDelMotor().estado)
    }

    // ───────────── los finales del motor ─────────────

    @Test fun `c aprobado`() = runTest(prueba) {
        val alAgendar = mutableListOf<String>()
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(500)
            enviar(); emit(EventoDeCobro.Autorizando); delay(1_000)
            aprobar(); emit(aprobado())
        }
        val final = enMarcha(cobro(agendar = { alAgendar += filaDelMotor().estado.name })).await() as FinalDelMotor.Cobrado
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), pintados)
        assertEquals(AprobadoDelMotor(tarjeta, "AUT123", folio, 4_321_000), final.datos)
        // V27 (Task 16): lo que se pinta es lo mismo que la fila del motor diría, columna por columna.
        assertEquals(final.datos, (salida(RelojDelCobro(Toque(solicitud.id, ahora())), flujoTerminado = true) as FinalDelMotor.Cobrado).datos)
        assertEquals(listOf("APROBADO"), alAgendar) // una vez, después del commit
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

    @Test fun `c4 el aprobado a meses los dice igual del evento que de la fila`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); aprobar(entrada = Entrada.CHIP, meses = 6); emit(aprobado(entrada = Entrada.CHIP, meses = 6)) }
        val delEvento = enMarcha().await() as FinalDelMotor.Cobrado
        assertEquals(6, delEvento.datos.tarjeta.meses)
        val deLaFila = salida(RelojDelCobro(Toque(solicitud.id, ahora())), flujoTerminado = true) as FinalDelMotor.Cobrado
        assertEquals(delEvento.datos, deLaFila.datos)
    }

    @Test fun `n lo que se traga una excepcion deja rastro con su clase y sin su mensaje`() = runTest(prueba) {
        val rastro = CopyOnWriteArrayList<String>()
        val arbol = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { rastro += message }
        }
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
        for (clase in listOf("UnsupportedOperationException", "IllegalArgumentException")) {
            assertTrue("falta $clase en $delMotor", delMotor.any { clase in it && "folio=…${folio.takeLast(4)}" in it })
        }
        // Ni el mensaje ni la excepción (Timber pegaría su traza, que lo trae), y del folio sólo los últimos 4.
        assertTrue(rastro.none { "secreto" in it })
        assertTrue(delMotor.none { folio in it })
    }

    @Test fun `d rechazado da la leyenda y el codigo del banco`() = runTest(prueba) {
        guion { anotar(); enviar(); emit(EventoDeCobro.Autorizando); rechazar(); emit(rechazado) }
        assertEquals(FinalDelMotor.Rechazado("FONDOS INSUFICIENTES", "51"), enMarcha().await())
    }

    @Test fun `e no salio al banco es no se cobro`() = runTest(prueba) {
        guion { noSalio(MotivoNoSalio.SIN_RED); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null)) }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
    }

    @Test fun `g por confirmar con el reverso ya salido es no se cobro`() = runTest(prueba) {
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando)
            salioElReverso(); emit(EventoDeCobro.RevisandoConElBanco); emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
    }

    /** Task 16: comprometido no es «salió»; sin el reverso salido la pantalla espera el límite y dice «No se pudo terminar». */
    @Test fun `g2 por confirmar con el reverso comprometido sin salir no dice no se cobro`() = runTest(prueba) {
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando)
            comprometer(); emit(EventoDeCobro.RevisandoConElBanco); emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals(60_000L, ahora())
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
            escribir { it.copy(estado = EstadoDelIntento.NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO, reversoSalio = true) }
            emit(EventoDeCobro.NoSeCobro)
        }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
    }

    @Test fun `s contrato distinto no lee la fila del motor`() = runTest(prueba) {
        guion {
            db.libretaDao().insertar( // el mismo folio, de OTRA venta (otro importe) y aprobado
                venta().copy(importeCentavos = 99_900, estado = EstadoDelIntento.APROBADO, operationNumber = 4_321_000L, autorizacion = "AUT123"),
            )
            emit(EventoDeCobro.ContratoDistinto)
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        alTerminarElAlcance()
        assertEquals(0, lecturas.get())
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

    // ───────────── la regla de los 30 s (V20) ─────────────

    @Test fun `p a los 59 s de enviadoEnMs sigue y al 60 dice no se pudo terminar sin escribir`() = runTest(prueba) {
        guionPorConfirmar()
        val r = enMarcha()
        arranco.await()
        advanceTimeBy(61_000 - ahora()) // enviadoEnMs = 2 s
        runCurrent()
        assertFalse(r.isCompleted)
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), pintados)
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), r.await())
        assertEquals(62_000L, ahora())
        assertEquals(EstadoDelIntento.ENVIADO, filaDelMotor().estado) // la pantalla no escribe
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
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), r.await())
        assertEquals(62_000L, ahora())
    }

    @Test fun `p2 si a los 40 s sale el reverso dice no se cobro`() = runTest(prueba) {
        guionPorConfirmar()
        val r = enMarcha()
        arranco.await()
        launch { delay(42_000 - ahora()); salioElReverso() }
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
        assertEquals(60_000L, ahora()) // el motor sigue siendo el dueño: espera al límite, nunca «No se cobró»
    }

    /** Task 16: con el motor ya suelto, `NO_SE` sin el reverso salido es «No se pudo terminar» en la primera lectura. */
    @Test fun `r3 NO_SE con el motor ya suelto no se pudo terminar sin esperar`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE) }; vivo = false; emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertTrue(ahora() < 2_000)
    }

    @Test fun `r2 NO_SE con el reverso ya salido es no se cobro`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE, reverso = EstadoDelReverso.NO_CONCLUYENTE, pudoEntrar = true, reversoSalio = true) }
            emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
    }

    // ───────────── Task 16 (rutas A2 y B3): «No se cobró» sólo con la fila que lo dice ─────────────

    /** A2: la fila se reclama a los 42 s, sin que el reverso salga: nunca «No se cobró»; al límite, «No se pudo terminar». */
    @Test fun `a2 ENVIADO y RECLAMADO a los 42 s nunca dice no se cobro`() = runTest(prueba) {
        guionPorConfirmar()
        val r = enMarcha()
        arranco.await()
        launch { delay(42_000 - ahora()); escribir { it.copy(reverso = EstadoDelReverso.RECLAMADO) } }
        val final = r.await()
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), final)
        assertEquals(62_000L, ahora())
        assertEquals("No se pudo terminar el cobro.", mensajeDelFinal(final)) // revisión final D3 (Task 16 m6): el final devuelto
    }

    /** A2: `NO_SE` con `NO_CONCLUYENTE` y el reverso sin salir: ni con el motor vivo ni suelto es «No se cobró». */
    @Test fun `a2 NO_SE NO_CONCLUYENTE sin el reverso salido nunca dice no se cobro`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE, reverso = EstadoDelReverso.NO_CONCLUYENTE, pudoEntrar = true, reversoSalio = false) }
            emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
        assertEquals("con el motor vivo espera al límite", 60_000L, ahora())
    }

    @Test fun `a2 NO_SE NO_CONCLUYENTE con el motor suelto tampoco dice no se cobro`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE, reverso = EstadoDelReverso.NO_CONCLUYENTE, pudoEntrar = true, reversoSalio = false) }
            vivo = false
            emit(EventoDeCobro.PorConfirmar(12_300))
        }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enMarcha().await())
    }

    /** A2: tras `PorConfirmar`, un `NoSalioAlBanco` con la fila `ENVIADO` no pinta «No se cobró» (la pantalla pinta UN final). */
    @Test fun `a2 PorConfirmar y luego NoSalio con la fila ENVIADO no dice no se cobro`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando); emit(EventoDeCobro.PorConfirmar(12_300))
            emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.SIN_RED, null))
        }
        val final = enMarcha().await()
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), final)
        assertEquals("No se pudo terminar el cobro.", mensajeDelFinal(final))
        assertEquals(EstadoDelIntento.ENVIADO, filaDelMotor().estado)
    }

    /**
     * A2 (Task 15 M2): `NO_SE` a media vuelta del reverso: la pantalla no decide con esa lectura vieja; vuelve a leer y, cuando el
     * motor termina con `NO_SE_COBRO` y el reverso salido, dice «No se cobró» en esa lectura (a los ~5 s, no al límite).
     */
    @Test fun `a2 NO_SE a media vuelta relee y toma el final del reverso`() = runTest(prueba) {
        guion {
            anotar(); enviar(); emit(EventoDeCobro.Autorizando)
            escribir { it.copy(estado = EstadoDelIntento.NO_SE, reverso = EstadoDelReverso.COMPROMETIDO) }
            emit(EventoDeCobro.PorConfirmar(12_300))
        }
        val r = enMarcha()
        arranco.await()
        launch {
            delay(5_000 - ahora())
            escribir { it.copy(estado = EstadoDelIntento.NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO, reversoSalio = true) }
            vivo = false
        }
        assertEquals(FinalDelMotor.NoSeCobro, r.await())
        assertTrue(ahora() in 5_000L..6_000L)
    }

    /** B3: el motor no anotó este folio (la terminal ocupada o el toque vencido): nada salió y no se lee la fila. */
    @Test fun `b3 TerminalOcupada es no se pudo preparar sin leer la fila`() = runTest(prueba) {
        guion { emit(EventoDeCobro.TerminalOcupada) }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        alTerminarElAlcance()
        assertEquals(0, lecturas.get())
    }

    @Test fun `b3 Cortado es no se pudo preparar sin leer la fila`() = runTest(prueba) {
        guion { emit(EventoDeCobro.Cortado) }
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), enMarcha().await())
        alTerminarElAlcance()
        assertEquals(0, lecturas.get())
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

    /** Reloj falso, como `w2`: tras el corte ya nadie lee los avisos del motor. Se mira a los 70 s, a media espera del final. */
    @Test fun `w6 con YA_SALIO la pantalla dice que autoriza mientras espera el final, a la hora de hoy`() = runTest(prueba) {
        var aMediaEspera = emptyList<PasoDelMotor>()
        assertEquals(
            FinalDelMotor.NoSePudo(antesDelBanco = false) to 120_000L,
            discoTrabado({ ResultadoDelCorte.YA_SALIO }, antesDe = 120_000) { aMediaEspera = pintados.toList() },
        )
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), aMediaEspera)
        assertEquals("una sola vez", aMediaEspera, pintados)
    }

    /** Reloj falso, como `w3`: el veto no se pudo guardar y no se sabe si salió. */
    @Test fun `w7 con SIN_CONFIRMAR la pantalla no dice que autoriza`() = runTest(prueba) {
        discoTrabado({ ResultadoDelCorte.SIN_CONFIRMAR }, antesDe = 120_000)
        assertEquals(listOf(PasoDelMotor.PideTarjeta), pintados)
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

    /** Task 16: sin fila nada se anotó, pero nunca «No se cobró»: con el flujo y el motor terminados, «No se pudo preparar». */
    @Test fun `y lectura nula con el flujo vivo sigue y con el flujo terminado no se pudo preparar`() = runTest(prueba) {
        val reloj = RelojDelCobro(Toque(solicitud.id, 0)).apply { tAutorizando = 1_000 }
        val enCurso = async { salida(reloj, flujoTerminado = false) }
        advanceTimeBy(30_000)
        runCurrent()
        assertFalse(enCurso.isCompleted)
        vivo = false
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true), salida(reloj, flujoTerminado = true))
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = false), enCurso.await())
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

    // ───────────── Bloque 2 · T20: el límite del folio, un solo corte y por qué no se cobró ─────────────

    @Test fun `z1 cancelar pasa por detener y luego cortar`() = runTest(prueba) {
        val cortado = CompletableDeferred<Unit>()
        coEvery { motor.cortar(solicitud) } coAnswers {
            noSalio(MotivoNoSalio.INTERRUMPIDO)
            cortado.complete(Unit)
            ResultadoDelCorte.CORTADO
        }
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); cortado.await(); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.INTERRUMPIDO, null)) }
        val c = cobro()
        val r = enMarcha(c)
        arranco.await()
        runCurrent()
        assertEquals(ResultadoDelCorte.CORTADO, c.cortar()) // «Cancelar» o la flecha
        assertEquals(FinalDelMotor.NoSeCobro, r.await())
        assertEquals(ResultadoDelCorte.CORTADO, c.cortarFolio(solicitud)) // una reentrada: ya sin venta en curso, con su folio
        coVerifyOrder { lector.detener(solicitud.id); motor.cortar(solicitud); lector.detener(solicitud.id); motor.cortar(solicitud) }
    }

    /** Reloj falso: el NIP tarda; el final llega a los 75 s del toque. */
    @Test fun `z2 con chip leyendo no corta a los 60 s`() = runTest(prueba) {
        limite = { LimiteDelFolio.MientrasLeeElChip }
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(75_000)
            noSalio(MotivoNoSalio.NIP_NO_TECLEADO); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.NIP_NO_TECLEADO, null))
        }
        assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.NIP_NO_TECLEADO), enMarcha().await())
        assertEquals(75_000L, ahora())
        coVerify(exactly = 0) { motor.cortar(solicitud) }
    }

    /** Reloj falso: la espera arranca con `DelToque` y el chip gana a los 59 s; sin volver a preguntar, a los 60 cortaría con el límite viejo. */
    @Test fun `z2b el chip gana durante la espera y la pantalla no corta con el limite viejo`() = runTest(prueba) {
        limite = { if (ahora() < 59_000) LimiteDelFolio.DelToque else LimiteDelFolio.MientrasLeeElChip }
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(70_000)
            noSalio(MotivoNoSalio.TARJETA_RETIRADA); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.TARJETA_RETIRADA, null))
        }
        assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.TARJETA_RETIRADA), enMarcha().await())
        assertEquals(70_000L, ahora())
        coVerify(exactly = 0) { motor.cortar(solicitud) }
    }

    /** Reloj falso: el lector se cuelga a los 58 s y el motor publica su final hasta los 70 s. */
    @Test fun `z2c con un Colgada aun sin publicar el limite es MientrasLeeElChip y la pantalla espera el final`() = runTest(prueba) {
        limite = { if (ahora() < 58_000) LimiteDelFolio.DelToque else LimiteDelFolio.MientrasLeeElChip }
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(70_000)
            noSalio(MotivoNoSalio.LECTOR_COLGADO); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.LECTOR_COLGADO, null))
        }
        val final = enMarcha().await()
        assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.REINICIAR), final)
        assertEquals("No se cobró: la terminal necesita reiniciarse", mensajeDelFinal(final))
        assertEquals(70_000L, ahora())
        coVerify(exactly = 0) { motor.cortar(solicitud) }
    }

    /**
     * Reloj falso, como el motor de verdad: a los 74.5 s cierra la fila y suelta el folio (su límite vuelve a ser `DelToque`, ya vencido), y
     * su aviso llega hasta los 75.4 s. La pregunta de los 75 s corta, y a una fila que ya era `NO_SALIO` el motor le contesta `CORTADO`.
     */
    @Test fun `z2d el folio que termina antes que su aviso dice su causa y no un corte`() = runTest(prueba) {
        limite = { if (ahora() < 74_500) LimiteDelFolio.MientrasLeeElChip else LimiteDelFolio.DelToque }
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(74_500)
            noSalio(MotivoNoSalio.NIP_NO_TECLEADO); delay(900); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.NIP_NO_TECLEADO, null))
        }
        assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.NIP_NO_TECLEADO), enMarcha().await())
        assertEquals(75_000L, ahora())
    }

    /** Reloj falso: `Autorizando` llega en el mismo instante en que vence la espera de 1 s; un `receive` que su tope cancela lo perdería. */
    @Test fun `z2e un aviso que llega justo al volver a preguntar el limite no se pierde`() = runTest(prueba) {
        limite = { LimiteDelFolio.MientrasLeeElChip }
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(5_000)
            enviar(); emit(EventoDeCobro.Autorizando); delay(1_500); aprobar(); emit(aprobado())
        }
        assertTrue(enMarcha().await() is FinalDelMotor.Cobrado)
        assertEquals(listOf(PasoDelMotor.PideTarjeta, PasoDelMotor.Autorizando), pintados)
    }

    /** Reloj falso, como `z2b`, pero el chip gana a los 59.5 s: con una pregunta por segundo, sólo lo ve la de justo antes de cortar. */
    @Test fun `z2f el chip que gana en el ultimo segundo tampoco se corta con el limite viejo`() = runTest(prueba) {
        limite = { if (ahora() < 59_500) LimiteDelFolio.DelToque else LimiteDelFolio.MientrasLeeElChip }
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); delay(70_000)
            noSalio(MotivoNoSalio.TARJETA_RETIRADA); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.TARJETA_RETIRADA, null))
        }
        assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.TARJETA_RETIRADA), enMarcha().await())
        assertEquals(70_000L, ahora())
        coVerify(exactly = 0) { motor.cortar(solicitud) }
    }

    /** El corte como lo hace el motor de verdad: sólo contesta `CORTADO` con la fila ya vetada, y ese veto no dice por qué. */
    private fun elCorteVeta() {
        coEvery { motor.cortar(solicitud) } coAnswers { noSalio(MotivoNoSalio.INTERRUMPIDO); ResultadoDelCorte.CORTADO }
    }

    /** Reloj falso: el chip gana a los 50 s y se lee a los 80 s; el motor nunca contesta y la pantalla corta a los 95. */
    @Test fun `z3 con chip leido corta a Leida mas 15 s por cortarFolio`() = runTest(prueba) {
        elCorteVeta()
        limite = {
            when {
                ahora() < 50_000 -> LimiteDelFolio.DelToque
                ahora() < 80_000 -> LimiteDelFolio.MientrasLeeElChip
                else -> LimiteDelFolio.Hasta(95_000)
            }
        }
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); awaitCancellation() }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
        assertEquals(95_000L, ahora())
        coVerifyOrder { lector.detener(solicitud.id); motor.cortar(solicitud) }
        coVerify(exactly = 1) { motor.cortar(solicitud) }
    }

    /** Reloj falso: el chip gana a los 5 s y se lee a los 8; quien se durmiera hasta los 60 del toque no se enteraría de que vence a los 23. */
    @Test fun `z3b el chip que se lee a media espera corta a su Leida mas 15 s y no a los 60 s del toque`() = runTest(prueba) {
        elCorteVeta()
        limite = {
            when {
                ahora() < 5_000 -> LimiteDelFolio.DelToque
                ahora() < 8_000 -> LimiteDelFolio.MientrasLeeElChip
                else -> LimiteDelFolio.Hasta(23_000)
            }
        }
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); awaitCancellation() }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
        assertEquals(23_000L, ahora())
        coVerify(exactly = 1) { motor.cortar(solicitud) }
    }

    /** Una reentrada de la pantalla (la guarda o el `catch` del VM), con el límite y el corte de ese folio. */
    private fun TestScope.reentrada(c: CobroConElMotor = cobro()) =
        async { salida(RelojDelCobro(Toque(solicitud.id, 0)), flujoTerminado = false, cortar = { c.cortarFolio(solicitud) }) }

    /** Reloj falso: el NIP sigue abierto y la fila sigue `ANOTADO` a los 61, 75 y 90 s; el lector se cuelga y a los 90 el motor lo guarda. */
    @Test fun `z4 por la fila con MientrasLeeElChip no hay NoSePudo ni corte aunque Room siga ANOTADO despues de 60 s, y el final real se pinta`() =
        runTest(prueba) {
            limite = { LimiteDelFolio.MientrasLeeElChip }
            anotar()
            val r = reentrada()
            for (t in listOf(61_000L, 75_000L, 90_000L)) {
                advanceTimeBy(t - ahora())
                runCurrent()
                assertEquals(EstadoDelIntento.ANOTADO, filaDelMotor().estado)
                assertFalse("terminó a los $t ms", r.isCompleted)
            }
            noSalio(MotivoNoSalio.LECTOR_COLGADO)
            assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.REINICIAR), r.await())
            assertTrue(ahora() <= 91_000)
            coVerify(exactly = 0) { motor.cortar(solicitud) }
        }

    /** Reloj falso: el flujo del motor se cae y manda la fila; el chip se leyó a los 70 s, así que corta a los 85. */
    @Test fun `z4b por la fila con Hasta corta a Leida mas 15 s por cortarFolio y no a los 60 s`() = runTest(prueba) {
        elCorteVeta()
        limite = { LimiteDelFolio.Hasta(85_000) }
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); throw IllegalStateException("prueba") }
        assertEquals(FinalDelMotor.NoSeCobro, enMarcha().await())
        assertEquals(85_000L, ahora())
        coVerifyOrder { lector.detener(solicitud.id); motor.cortar(solicitud) }
        coVerify(exactly = 1) { motor.cortar(solicitud) }
    }

    /** Reloj falso: lo de `z2d` por la fila. El folio termina a los 75.5 s, entre dos lecturas, y la de los 76 s ya trae el límite vencido. */
    @Test fun `z4c por la fila el folio que termina entre dos lecturas dice su causa y no un corte`() = runTest(prueba) {
        limite = { if (ahora() < 75_500) LimiteDelFolio.MientrasLeeElChip else LimiteDelFolio.DelToque }
        anotar()
        val r = reentrada()
        launch { delay(75_500); noSalio(MotivoNoSalio.LECTOR_COLGADO) }
        assertEquals(FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.REINICIAR), r.await())
        assertEquals(76_000L, ahora())
    }

    /**
     * Reloj falso, como `z2d` y `z4c`: el lector termina `CANCELADA_EN_LECTOR` medio segundo antes de la pregunta que ya trae vencido el
     * límite del toque, y a esa fila el motor le contesta `CORTADO`. Con chip es la tecla roja, a los 74.5 s; sin él, a los 59.5.
     */
    private suspend fun TestScope.cortaUnaCancelada(conChip: Boolean, enVivo: Boolean): Pair<FinalDelMotor, Long> {
        val termina = if (conChip) 74_500L else 59_500L
        limite = { if (conChip && ahora() < termina) LimiteDelFolio.MientrasLeeElChip else LimiteDelFolio.DelToque }
        val r = if (enVivo) {
            guion {
                anotar(); emit(EventoDeCobro.PideTarjeta); delay(termina); noSalio(MotivoNoSalio.CANCELADA_EN_LECTOR)
                delay(900); emit(EventoDeCobro.NoSalioAlBanco(MotivoNoSalio.CANCELADA_EN_LECTOR, null))
            }
            enMarcha()
        } else {
            anotar()
            launch { delay(termina); noSalio(MotivoNoSalio.CANCELADA_EN_LECTOR) }
            reentrada()
        }
        val final = r.await() to ahora()
        coVerify(exactly = 1) { motor.cortar(solicitud) }
        return final
    }

    @Test fun `z11a en vivo la tecla roja pasados los 60 s dice No se cobro y no un corte`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSeCobro to 75_000L, cortaUnaCancelada(conChip = true, enVivo = true))
    }

    @Test fun `z11b por la fila la tecla roja pasados los 60 s dice No se cobro y no un corte`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSeCobro to 75_000L, cortaUnaCancelada(conChip = true, enVivo = false))
    }

    @Test fun `z11c en vivo sin chip el corte sobre una lectura cancelada dice lo de hoy`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true) to 60_000L, cortaUnaCancelada(conChip = false, enVivo = true))
    }

    @Test fun `z11d por la fila sin chip el corte sobre una lectura cancelada dice lo de hoy`() = runTest(prueba) {
        assertEquals(FinalDelMotor.NoSePudo(antesDelBanco = true) to 60_000L, cortaUnaCancelada(conChip = false, enVivo = false))
    }

    /** Los dos finales de una fila `NO_SALIO` con [motivo]: en vivo, con el aviso del motor, y por la fila, sin él. */
    private suspend fun TestScope.finalesDe(motivo: MotivoNoSalio): List<FinalDelMotor> {
        guion { anotar(); emit(EventoDeCobro.PideTarjeta); noSalio(motivo); emit(EventoDeCobro.NoSalioAlBanco(motivo, null)) }
        return listOf(enMarcha().await(), salida(RelojDelCobro(Toque(solicitud.id, ahora())), flujoTerminado = true))
    }

    private fun porque(causa: CausaDelNoSeCobro) = List(2) { FinalDelMotor.NoSeCobroPor(causa) }

    @Test fun `z5 NO_SALIO NIP_NO_TECLEADO es NoSeCobroPor NIP_NO_TECLEADO`() = runTest(prueba) {
        assertEquals(porque(CausaDelNoSeCobro.NIP_NO_TECLEADO), finalesDe(MotivoNoSalio.NIP_NO_TECLEADO))
    }

    @Test fun `z5 NO_SALIO NIP_INCORRECTO es NoSeCobroPor NIP_INCORRECTO`() = runTest(prueba) {
        assertEquals(porque(CausaDelNoSeCobro.NIP_INCORRECTO), finalesDe(MotivoNoSalio.NIP_INCORRECTO))
    }

    @Test fun `z5 NO_SALIO TARJETA_RETIRADA es NoSeCobroPor TARJETA_RETIRADA`() = runTest(prueba) {
        assertEquals(porque(CausaDelNoSeCobro.TARJETA_RETIRADA), finalesDe(MotivoNoSalio.TARJETA_RETIRADA))
    }

    @Test fun `z5 NO_SALIO CHIP_NO_ADMITIDO es NoSeCobroPor ACERCA_LA_TARJETA`() = runTest(prueba) {
        assertEquals(porque(CausaDelNoSeCobro.ACERCA_LA_TARJETA), finalesDe(MotivoNoSalio.CHIP_NO_ADMITIDO))
    }

    @Test fun `z5 NO_SALIO LECTOR_COLGADO es NoSeCobroPor REINICIAR`() = runTest(prueba) {
        assertEquals(porque(CausaDelNoSeCobro.REINICIAR), finalesDe(MotivoNoSalio.LECTOR_COLGADO))
    }

    @Test fun `z6 NO_SALIO con un motivo de hoy sigue siendo NoSeCobro`() = runTest(prueba) {
        val delChip = setOf(
            MotivoNoSalio.NIP_NO_TECLEADO, MotivoNoSalio.NIP_INCORRECTO, MotivoNoSalio.TARJETA_RETIRADA, MotivoNoSalio.CHIP_NO_ADMITIDO,
            MotivoNoSalio.LECTOR_COLGADO,
        )
        for (motivo in MotivoNoSalio.entries - delChip) assertEquals("$motivo", List(2) { FinalDelMotor.NoSeCobro }, finalesDe(motivo))
    }

    @Test fun `z7 el aprobado de chip trae CardEntryMode CHIP en vivo y por la fila`() = runTest(prueba) {
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando)
            aprobar(entrada = Entrada.CHIP); emit(aprobado(entrada = Entrada.CHIP))
        }
        val enVivo = enMarcha().await() as FinalDelMotor.Cobrado
        assertEquals(CardEntryMode.CHIP, enVivo.datos.tarjeta.entryMode)
        assertEquals(enVivo, salida(RelojDelCobro(Toque(solicitud.id, ahora())), flujoTerminado = true))
    }

    /** Hito 3: el cobro que se queda en pantalla y el que se recupera de la fila dicen lo mismo de la tarjeta. */
    @Test fun `z9 el debito y el pais salen iguales en vivo y por la fila`() = runTest(prueba) {
        guion {
            anotar(); emit(EventoDeCobro.PideTarjeta); enviar(); emit(EventoDeCobro.Autorizando)
            aprobar(); escribir { it.copy(tipoDeTarjeta = "DEBITO", paisEmisor = "0840") }
            emit(aprobado().copy(tipoDeTarjeta = "DEBITO", paisEmisor = "0840"))
        }
        val enVivo = enMarcha().await() as FinalDelMotor.Cobrado
        assertEquals("DEBIT_CARD" to true, enVivo.datos.tarjeta.toPaymentMethod() to enVivo.datos.tarjeta.isInternational)
        assertEquals(enVivo, salida(RelojDelCobro(Toque(solicitud.id, ahora())), flujoTerminado = true))
    }

    @Test fun `z8 NO_SALIO SIN_RED pinta No se cobro, el texto de hoy`() = runTest(prueba) {
        assertEquals(List(2) { "No se cobró" }, finalesDe(MotivoNoSalio.SIN_RED).map(::mensajeDelFinal))
    }

    @Test fun `el folio del motor se distingue del UUID del SDK sin leer la base`() {
        assertTrue(esFolioDelMotor(solicitud.id.valor))
        assertFalse(esFolioDelMotor(UUID.randomUUID().toString()))
        assertFalse(esFolioDelMotor("A".repeat(32)))
        assertFalse(esFolioDelMotor(null))
    }
}
