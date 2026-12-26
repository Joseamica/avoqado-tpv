package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.ResultadoParaReportar
import com.avoqado.cobropropio.motor.Ocupacion
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.avoqado.motorlab.LectorPax
import com.avoqado.motorlab.Pax
import com.avoqado.motorlab.RelojesDelLector
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.data.network.dto.MerchantAccountDto
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalDto
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.domain.repository.TerminalInfo
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_HOST_RESPONDIO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import io.mockk.Called
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifySequence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * El motor del PROCESO (v4, Task 5): se arma una sola vez, sobre la base de la app y con el disco firme; su vuelta recupera con
 * o sin motor, entrega los reportes, registra los aprobados del motor que `intentos` tiene sin registrar (Task 17) y anota el
 * dueño del lector del siguiente arranque. La vuelta corre en el reloj virtual (`alcance` = `backgroundScope`); la base
 * es la de la app, en memoria. La fábrica es un doble: ningún motor real ni la PAX.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MotorDelProcesoTest {
    @get:Rule val carpeta = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AvoqadoDatabase

    private val tardias = MutableSharedFlow<Pair<AttemptId, EventoDeCobro>>(extraBufferCapacity = 64)
    private val motorDoble = mockk<MotorDeCobro>(relaxed = true)
    private val config = mockk<TerminalConfigRepository>()
    private val aparato = mockk<DeviceInfoManager>()
    private val lector = mockk<LectorDelProceso>()
    /** Task 17: el registro de los aprobados del motor (`recoverDelMotor`); un doble que cuenta. */
    private val aprobados = mockk<LedgerApprovalRecovery>()

    /** Lo que trae la caché del `/config` en cada lectura. */
    private var cache: TerminalConfigData? = null
    private var creaciones = 0
    private var libretaRecibida: Libreta? = null
    private var urlRecibida: String? = null

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        every { motorDoble.resolucionesTardias } returns tardias
        coEvery { motorDoble.recuperar() } returns emptyList()
        every { config.getCachedConfig() } answers { cache }
        every { aparato.getSerialNumber() } returns "AVQD-1234567890"
        every { lector.anotarParaElSiguiente(any()) } returns true
        every { lector.dueno } returns DuenoDelLector.SDK
        mockkObject(LedgerSweepScheduler)
        every { LedgerSweepScheduler.runApprovalFollowUp(any(), any()) } just Runs
        coEvery { aprobados.recoverDelMotor(any(), any(), any()) } returns 0
    }

    @After fun cerrar() {
        unmockkAll()
        db.close()
    }

    /** El motor del proceso de cada prueba: la vuelta en el reloj virtual, la fábrica que cuenta y la entrega sin motor en cero. */
    private fun TestScope.motorDelProceso(url: String = "https://qa.ejemplo.test/api/v1/") = MotorDelProceso(
        context, aparato, config, db, { aprobados }, TokenDeLaTerminal(mockk(relaxed = true)), lector, url,
    ).apply {
        alcance = backgroundScope
        fabrica = { _, libreta, origen ->
            creaciones++
            libretaRecibida = libreta
            urlRecibida = origen
            motorDoble
        }
        entregarSinMotor = { 0 }
    }

    /** `Libreta.sobre` real, envuelta en un espía: la vuelta usa la del proceso, así se cuentan sus llamadas. */
    private fun espiarLaLibreta() {
        mockkObject(Libreta.Companion)
        every { Libreta.sobre(any(), any(), any(), any(), any()) } answers { spyk(callOriginal()) }
    }

    // ---------------------------------------------------------------- v1 (a y d reescritas por K12), g de la v1

    @Test fun `a se arma una sola vez y el armado del cobro recupera una sola vez`() = runTest {
        val m = motorDelProceso()

        val primero = m.motor(AF)
        assertSame(motorDoble, primero)
        assertSame(primero, m.motor(AF))
        runCurrent()

        assertEquals(1, creaciones)
        coVerify(exactly = 1) { motorDoble.recuperar() } // ronda 1 (I2): nace RECUPERANDO; lo suelta esta, no la vuelta
    }

    /**
     * Ronda 1 (I2): el motor que arma un cobro se recupera en el acto (suelta RECUPERANDO) sin esperar a la vuelta. La vuelta que
     * llega con esa recuperación colgada en la entrega la espera: nunca dos entregas a la vez, y ningún reporte sale dos veces.
     */
    @Test fun `a2 el motor que arma el cobro se recupera sin esperar a la vuelta y ningun reporte sale dos veces`() = runTest {
        cache = cfg(true)
        val pendientes = mutableSetOf("r1")
        val entregados = mutableListOf<String>()
        coEvery { motorDoble.recuperar() } coAnswers {
            val foto = pendientes.toList()
            delay(10_000) // la entrega HTTP colgada
            entregados += foto
            pendientes -= foto.toSet()
            emptyList()
        }
        val m = motorDelProceso()

        assertSame(motorDoble, m.motor(AF)) // lo arma el cobro: no hay vuelta todavía
        runCurrent()
        coVerify(exactly = 1) { motorDoble.recuperar() }

        m.arrancar() // la vuelta llega con la recuperación del armado colgada
        runCurrent()
        coVerify(exactly = 1) { motorDoble.recuperar() }
        advanceTimeBy(10_001)
        runCurrent()
        coVerify(exactly = 2) { motorDoble.recuperar() }
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(listOf("r1"), entregados)
    }

    @Test fun `b otra afiliacion despues de armar no da motor`() = runTest {
        val m = motorDelProceso()

        assertSame(motorDoble, m.motor(AF))
        assertNull(m.motor(AF.copy(posId = "9999")))

        assertEquals(1, creaciones)
    }

    @Test fun `c si la fabrica truena no se vuelve a intentar`() = runTest {
        val m = motorDelProceso().apply {
            fabrica = { _, _, _ ->
                creaciones++
                throw IllegalArgumentException("prueba")
            }
        }

        assertNull(m.motor(AF))
        assertNull(m.motor(AF))

        assertEquals(1, creaciones)
    }

    @Test fun `c2 si la fabrica lanza un Error tampoco se vuelve a intentar`() = runTest {
        val m = motorDelProceso().apply {
            fabrica = { _, _, _ ->
                creaciones++
                throw UnsatisfiedLinkError("x")
            }
        }

        assertNull(m.motor(AF))
        assertNull(m.motor(AF))

        assertEquals(1, creaciones)
    }

    @Test fun `d si recuperar truena en la vuelta el motor sigue servible`() = runTest {
        assumeElMotorSeOfrece()
        cache = cfg(true)
        coEvery { motorDoble.recuperar() } throws IllegalStateException("prueba")
        val m = motorDelProceso()

        m.arrancar()
        runCurrent()

        coVerify(exactly = 1) { motorDoble.recuperar() }
        assertSame(motorDoble, m.motor(AF))
        assertEquals(1, creaciones)
    }

    @Test fun `e sin identidad no se llama a la fabrica`() = runTest {
        every { aparato.getSerialNumber() } returns "AVQD-3F2A9C01B7E4D5A6"
        val m = motorDelProceso()

        assertNull(m.motor(AF))
        assertNull(m.motor(AF))

        assertEquals(0, creaciones)
    }

    @Test fun `g una afiliacion que fast rechazaria no arma el motor`() = runTest {
        val m = motorDelProceso()

        assertNull(m.motor(AF.copy(serieBlumon = "SERIE0099")))

        assertEquals(0, creaciones)
    }

    // ---------------------------------------------------------------- v3

    @Test fun `h sin disco firme no se arma`() = runTest {
        var lecturas = 0
        val m = motorDelProceso().apply {
            synchronous = {
                lecturas++
                1
            }
        }

        assertNull(m.motor(AF))
        assertNull(m.motor(AF))

        assertEquals(0, creaciones)
        assertEquals(1, lecturas)
    }

    @Test fun `i discoFirme en una base WAL de archivo deja FULL`() {
        val base = Room.databaseBuilder(context, AvoqadoDatabase::class.java, File(carpeta.newFolder(), "motor.db").absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
        try {
            base.openHelper.writableDatabase.query("PRAGMA journal_mode").use {
                assertTrue(it.moveToFirst())
                assertEquals("wal", it.getString(0).lowercase())
            }

            assertTrue(discoFirme(base))
        } finally {
            base.close()
        }
    }

    @Test fun `j la libreta del motor es la de la base de la app`() = runTest {
        mockkObject(Libreta.Companion)
        var creada: Libreta? = null
        every { Libreta.sobre(any(), any(), any(), any(), any()) } answers { callOriginal().also { creada = it } }
        val m = motorDelProceso()

        assertSame(motorDoble, m.motor(AF))
        val delProceso = m.libreta()

        verify(exactly = 1) { Libreta.sobre(db, any(), any(), any(), any()) }
        assertSame(creada, libretaRecibida)
        assertSame(creada, delProceso)
    }

    // ---------------------------------------------------------------- v4

    @Test fun `k la vuelta espera a la cache para vender, no para cerrar, y su espera es 5 s sin cache y 60 s con ella`() = runTest {
        assumeElMotorSeOfrece()
        espiarLaLibreta()
        val m = motorDelProceso()
        val libreta = m.libreta()

        // Sin caché: cierra sin vender, cada 5 s.
        m.arrancar()
        runCurrent()
        verify(exactly = 1) { libreta.recuperarSinMotor() }
        advanceTimeBy(4_999)
        runCurrent()
        verify(exactly = 1) { libreta.recuperarSinMotor() }
        advanceTimeBy(1)
        runCurrent()
        verify(exactly = 2) { libreta.recuperarSinMotor() }
        assertEquals(0, creaciones)

        // Con caché y sin afiliación: cada 60 s.
        cache = cfg(false)
        advanceTimeBy(5_000)
        runCurrent()
        verify(exactly = 3) { libreta.recuperarSinMotor() }
        advanceTimeBy(59_999)
        runCurrent()
        verify(exactly = 3) { libreta.recuperarSinMotor() }
        advanceTimeBy(1)
        runCurrent()
        verify(exactly = 4) { libreta.recuperarSinMotor() }
        assertEquals(0, creaciones)

        // Con caché y con afiliación: arma y recupera con el motor, también cada 60 s.
        cache = cfg(true)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, creaciones)
        coVerify(exactly = 1) { motorDoble.recuperar() }
        advanceTimeBy(59_999)
        runCurrent()
        coVerify(exactly = 1) { motorDoble.recuperar() }
        advanceTimeBy(1)
        runCurrent()
        coVerify(exactly = 2) { motorDoble.recuperar() }
        verify(exactly = 4) { libreta.recuperarSinMotor() }
    }

    @Test fun `l un recuperar que lanza se reintenta`() = runTest {
        assumeElMotorSeOfrece()
        cache = cfg(true)
        var llamadas = 0
        coEvery { motorDoble.recuperar() } answers {
            if (++llamadas == 1) throw IllegalStateException("prueba")
            emptyList()
        }
        val m = motorDelProceso()

        m.arrancar()
        runCurrent()
        assertEquals(1, llamadas)

        advanceTimeBy(59_999)
        runCurrent()
        assertEquals(1, llamadas)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, llamadas)
    }

    /** Revisión final A5: un «Cobrado» tardío del motor pide la pasada que registra desde `intentos`, de la sucursal del folio. */
    @Test fun `n un aprobado tardio pide la pasada de los aprobados del motor`() = runTest {
        assumeElMotorSeOfrece()
        cache = cfg(true)
        val m = motorDelProceso()
        m.arrancar()
        runCurrent()
        assertEquals(1, tardias.subscriptionCount.value)
        coVerify(exactly = 0) { aprobados.recoverDelMotor(any(), any(), any()) }

        val tarde = folio()
        check(db.libretaDao().insertar(aprobadoSinRegistrar(tarde)) > 0)
        tardias.emit(AttemptId(folio()) to EventoDeCobro.Rechazado("05", "NEGADA"))
        runCurrent()
        coVerify(exactly = 0) { aprobados.recoverDelMotor(any(), any(), any()) }

        tardias.emit(AttemptId(tarde) to APROBADO)
        runCurrent()
        // Arreglo r2 (B.1): al momento (la pantalla, si registra el mismo folio, espera ese mismo registro).
        coVerify(exactly = 1) { aprobados.recoverDelMotor("venue-1", any(), any()) }
        verify(exactly = 0) { LedgerSweepScheduler.runApprovalFollowUp(any(), any()) }

        // Si la pasada lanza, el colector y la vuelta siguen.
        coEvery { aprobados.recoverDelMotor(any(), any(), any()) } throws IllegalStateException("prueba")
        tardias.emit(AttemptId(tarde) to APROBADO)
        runCurrent()
        coVerify(exactly = 2) { aprobados.recoverDelMotor("venue-1", any(), any()) } // la del segundo aprobado tardío, que lanza
        assertEquals(1, tardias.subscriptionCount.value)

        advanceTimeBy(60_000)
        runCurrent()
        coVerify(exactly = 2) { motorDoble.recuperar() } // vueltas a los 0 y 60 s
        // La vuelta de los 60 s también pide la pasada (el folio sigue sin registrar: la pasada es un doble), y también lanza.
        coVerify(exactly = 3) { aprobados.recoverDelMotor("venue-1", any(), any()) }
    }

    @Test fun `o la credencial nunca refresca`() = runTest {
        val almacen = mockk<SecureStorage>()
        every { almacen.getToken() } returns "token-1"
        val credencial = TokenDeLaTerminal(almacen)

        assertEquals("token-1", credencial.vigente())
        assertNull(credencial.renovar("token-1", 5.seconds))
        every { almacen.getToken() } returns "token-2"
        assertEquals("token-2", credencial.renovar("token-1", 5.seconds))
        every { almacen.getToken() } returns null
        assertNull(credencial.renovar("token-1", 5.seconds))

        verify(exactly = 4) { almacen.getToken() }
        confirmVerified(almacen)
    }

    @Test fun `la vuelta pide la pasada cuando hay un aprobado del motor sin registro en intentos`() = runTest {
        cache = cfg(false)
        check(db.libretaDao().insertar(aprobadoSinRegistrar(folio())) > 0)
        val colgada = CompletableDeferred<Unit>()
        coEvery { aprobados.recoverDelMotor(any(), any(), any()) } coAnswers { colgada.await(); 0 }
        val m = motorDelProceso()

        m.arrancar()
        runCurrent()
        coVerify(exactly = 1) { aprobados.recoverDelMotor("venue-1", any(), any()) }

        // Con la pasada colgada (sus POST), la vuelta sigue y no lanza otra encima.
        advanceTimeBy(60_000)
        runCurrent()
        coVerify(exactly = 1) { aprobados.recoverDelMotor(any(), any(), any()) }

        // Ya suelta, el aprobado sigue sin registrar: la vuelta siguiente la vuelve a pedir.
        colgada.complete(Unit)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        coVerify(exactly = 2) { aprobados.recoverDelMotor("venue-1", any(), any()) }
    }

    @Test fun `sin aprobados no la pide`() = runTest {
        cache = cfg(false)
        // Lo que ya no cuenta: un aprobado del motor en `payment_attempts` (la fuente de antes), uno ya registrado y uno de otra sucursal.
        insertar(delMotor(folio(), System.currentTimeMillis(), STATE_HOST_RESPONDIO).copy(hostApproved = true))
        check(db.libretaDao().insertar(aprobadoSinRegistrar(folio()).copy(registro = EstadoDelRegistro.REGISTRADO)) > 0)
        check(db.libretaDao().insertar(aprobadoSinRegistrar(folio()).copy(venueId = "venue-2")) > 0)
        val m = motorDelProceso()

        m.arrancar()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        coVerify(exactly = 0) { aprobados.recoverDelMotor(any(), any(), any()) }
    }

    @Test fun `r el origen es el de la URL que usa la app`() = runTest {
        assertSame(motorDoble, motorDelProceso("https://qa.ejemplo.test/api/v1/").motor(AF))
        assertEquals("https://qa.ejemplo.test/", urlRecibida)

        assertSame(motorDoble, motorDelProceso("https://api.avoqado.io/api/v1/").motor(AF))
        assertEquals("https://api.avoqado.io/", urlRecibida)
    }

    @Test fun `s sin motor no se cruza con una venta`() = runTest {
        espiarLaLibreta()
        val entregaEnCurso = CompletableDeferred<Unit>()
        var entregas = 0
        val m = motorDelProceso().apply {
            entregarSinMotor = {
                entregas++
                entregaEnCurso.await()
                0
            }
        }
        val libreta = m.libreta()

        m.arrancar()
        runCurrent()
        verify(exactly = 1) { libreta.recuperarSinMotor() }
        assertEquals(1, entregas)

        // H3: la venta llega con la bandera mientras la vuelta entrega sin motor: el armado NO espera el reporte HTTP.
        cache = cfg(true)
        val venta = async { m.motor(AF) }
        runCurrent()
        assertSame(motorDoble, venta.await())
        assertEquals(1, creaciones)
        assertFalse(entregaEnCurso.isCompleted) // el primer reporte sigue pendiente
        coVerify(exactly = 0) { motorDoble.recuperar() } // ronda 1 (I2): la recuperación del armado espera esa entrega

        entregaEnCurso.complete(Unit)
        runCurrent()
        coVerify(exactly = 1) { motorDoble.recuperar() }

        // La venta del motor ya anotó su intento: la vuelta siguiente recupera con el motor y no lo toca.
        val enVenta = folio()
        check(db.libretaDao().insertar(intento(enVenta)) > 0)
        advanceTimeBy(5_000)
        runCurrent()

        coVerify(exactly = 2) { motorDoble.recuperar() } // la del armado y la de la vuelta, una tras otra
        verify(exactly = 1) { libreta.recuperarSinMotor() }
        assertEquals(1, entregas)
        assertEquals(EstadoDelIntento.ANOTADO, db.libretaDao().buscar(enVenta)!!.estado)
    }

    @Test fun `t la marca del lector`() = runTest {
        assumeElMotorSeOfrece()
        val anotadas = mutableListOf<DuenoDelLector>()
        var respuesta = true
        every { lector.anotarParaElSiguiente(any()) } answers {
            anotadas += firstArg<DuenoDelLector>()
            respuesta
        }
        val m = motorDelProceso()

        // Caché vacía: ninguna escritura.
        m.arrancar()
        runCurrent()
        assertEquals(emptyList<DuenoDelLector>(), anotadas)

        // Con la afiliación: SDK mientras arma y MOTOR al armar; la vuelta siguiente, igual, no escribe.
        cache = cfg(true)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(DuenoDelLector.SDK, DuenoDelLector.MOTOR), anotadas)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(DuenoDelLector.SDK, DuenoDelLector.MOTOR), anotadas)

        // Sin la afiliación: SDK.
        cache = cfg(false)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(DuenoDelLector.SDK, DuenoDelLector.MOTOR, DuenoDelLector.SDK), anotadas)

        // Un commit que no entra se reintenta en cada vuelta hasta que entra.
        respuesta = false
        cache = cfg(true)
        advanceTimeBy(60_000)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf(DuenoDelLector.MOTOR, DuenoDelLector.MOTOR), anotadas.drop(3))
        respuesta = true
        advanceTimeBy(60_000)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(6, anotadas.size)
        assertEquals(DuenoDelLector.MOTOR, anotadas.last())
    }

    /**
     * Hito 3, entrega 4: apagado, el proceso del motor sigue cobrando hasta reiniciar (el SDK de Blumon no arrancó en él) y el siguiente ya es del
     * SDK. Aunque la bandera ya venga abajo desde que abrió la app.
     */
    @Test fun `t2 apagado con el lector del motor se arma igual y la marca queda SDK`() = runTest {
        assumeElMotorSeOfrece()
        val anotadas = anotarLasMarcas()
        var alArmar: List<DuenoDelLector>? = null
        val m = conElLectorDeVerdad(DuenoDelLector.MOTOR).apply {
            fabrica = { _, _, _ ->
                creaciones++
                alArmar = anotadas.toList()
                motorDoble
            }
        }

        // Sin configuración no se sabe: ni arma ni toca la marca.
        m.arrancar()
        runCurrent()
        assertEquals(0, creaciones)
        assertEquals(emptyList<DuenoDelLector>(), anotadas)

        cache = cfg(false)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, creaciones)
        coVerify(exactly = 1) { motorDoble.recuperar() }
        coVerify(exactly = 1) { motorDoble.calentar() }
        assertEquals(listOf(DuenoDelLector.SDK), anotadas)
        assertEquals("antes de armar: si armar tumba el proceso, el siguiente ya cobra con el SDK", anotadas, alArmar)
    }

    /** La marca decía MOTOR con sólo la bandera: si el motor no se arma, el siguiente proceso arrancaba sin SDK y sin motor, y no cobraba. */
    @Test fun `t3 si el motor no se arma la marca queda SDK`() = runTest {
        assumeElMotorSeOfrece()
        for (dueno in DuenoDelLector.entries) {
            val anotadas = anotarLasMarcas()
            cache = cfg(true)
            val m = conElLectorDeVerdad(dueno).apply { fabrica = { _, _, _ -> throw UnsatisfiedLinkError("x") } }

            m.arrancar()
            runCurrent()
            assertEquals(listOf(DuenoDelLector.SDK), anotadas)
        }
    }

    /** El motor de este proceso es de la cuenta de antes: el siguiente arranca con el SDK, que cobra con la que haya. */
    @Test fun `t4 si cambio la cuenta la marca queda SDK`() = runTest {
        assumeElMotorSeOfrece()
        val anotadas = anotarLasMarcas()
        cache = cfg(true)
        val m = conElLectorDeVerdad(DuenoDelLector.MOTOR)
        m.arrancar()
        runCurrent()
        assertEquals(DuenoDelLector.MOTOR, anotadas.last())

        cache = cfg(true, cuenta(posId = "9999"))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(DuenoDelLector.SDK, anotadas.last())
        assertEquals(1, creaciones)
    }

    // ---------------------------------------------------------------- hito 3, entrega 4: el comando de prender o apagar

    private fun conLaConfiguracion(delServidor: TerminalConfigData) =
        coEvery { config.fetchConfig("AVQD-1234567890") } answers { cache = delServidor; Result.success(mockk<TerminalInfo>() to emptyList()) }

    /** Relee la configuración (la de la caché es la de antes del apagador) y deja la marca antes de contestar. */
    @Test fun `x prender o apagar anota el siguiente lector y pide un solo reinicio`() = runTest {
        assumeElMotorSeOfrece()
        for ((dueno, bandera, siguiente) in listOf(
            Triple(DuenoDelLector.SDK, true, DuenoDelLector.MOTOR), Triple(DuenoDelLector.MOTOR, false, DuenoDelLector.SDK),
        )) {
            val anotadas = anotarLasMarcas()
            cache = cfg(!bandera)
            conLaConfiguracion(cfg(bandera))

            assertEquals("$dueno", SiguienteArranque.REINICIAR, conElLectorDeVerdad(dueno).prepararElSiguienteArranque())
            assertEquals("$dueno", siguiente, anotadas.last())
        }
    }

    @Test fun `x2 si el lector ya es de quien debe no pide reiniciar`() = runTest {
        assumeElMotorSeOfrece()
        for ((dueno, bandera) in listOf(DuenoDelLector.SDK to false, DuenoDelLector.MOTOR to true)) {
            val anotadas = anotarLasMarcas()
            conLaConfiguracion(cfg(bandera))

            assertEquals("$dueno", SiguienteArranque.YA_ESTA, conElLectorDeVerdad(dueno).prepararElSiguienteArranque())
            assertEquals("$dueno", dueno, anotadas.last())
        }
    }

    /** Prendido, pero el motor no se arma: una terminal del SDK se queda igual y lo dice; una del motor sí reinicia, para volver a cobrar. */
    @Test fun `x3 si el motor no se arma lo dice y nunca reinicia a una terminal que ya cobra con el SDK`() = runTest {
        assumeElMotorSeOfrece()
        for ((dueno, dice) in listOf(DuenoDelLector.SDK to SiguienteArranque.NO_SE_ARMO, DuenoDelLector.MOTOR to SiguienteArranque.REINICIAR)) {
            val anotadas = anotarLasMarcas()
            conLaConfiguracion(cfg(true))
            val m = conElLectorDeVerdad(dueno).apply { fabrica = { _, _, _ -> throw UnsatisfiedLinkError("x") } }

            assertEquals("$dueno", dice, m.prepararElSiguienteArranque())
            assertEquals("$dueno", listOf(DuenoDelLector.SDK), anotadas)
        }
    }

    @Test fun `x4 sin configuracion nueva o sin guardar la marca contesta que todavia no`() = runTest {
        assumeElMotorSeOfrece()
        val anotadas = anotarLasMarcas()
        cache = cfg(true) // la de antes: no sirve para decidir
        coEvery { config.fetchConfig(any()) } returns Result.failure(java.io.IOException("sin red"))
        assertEquals(SiguienteArranque.TODAVIA_NO, conElLectorDeVerdad(DuenoDelLector.SDK).prepararElSiguienteArranque())
        assertEquals(emptyList<DuenoDelLector>(), anotadas)

        conLaConfiguracion(cfg(true))
        every { lector.anotarParaElSiguiente(DuenoDelLector.MOTOR) } returns false // el disco no guardó
        assertEquals(SiguienteArranque.TODAVIA_NO, conElLectorDeVerdad(DuenoDelLector.SDK).prepararElSiguienteArranque())
    }

    /** Con hilos de verdad: la fábrica se queda colgada. El comando contesta y la terminal sigue atendiendo a los demás. */
    @Test fun `x5 con el armado colgado contesta dentro del tope`() = runTest {
        assumeElMotorSeOfrece()
        val anotadas = anotarLasMarcas()
        conLaConfiguracion(cfg(true))
        val colgado = java.util.concurrent.CountDownLatch(1)
        val suelta = java.util.concurrent.CountDownLatch(1)
        val m = conElLectorDeVerdad(DuenoDelLector.SDK).apply {
            alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            fabrica = { _, _, _ -> colgado.countDown(); suelta.await(); motorDoble }
        }
        try {
            val empezo = System.nanoTime()
            assertEquals(SiguienteArranque.TODAVIA_NO, withContext(Dispatchers.IO) { m.prepararElSiguienteArranque(tope = 200) })
            assertTrue("contestó tarde", System.nanoTime() - empezo < 5_000_000_000)
            // Con la máquina cargada el tope puede vencer antes de llegar al armado: la marca se mira cuando ya está colgado.
            assertTrue("el armado nunca empezó", colgado.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("colgado, el siguiente ya cobra con el SDK", listOf(DuenoDelLector.SDK), anotadas.toList())
        } finally {
            suelta.countDown()
            m.alcance.cancel()
        }
    }

    /** Lo que espera un comando que cierra la app: un folio con el banco. Preparar la terminal no cuenta, y nunca se mira la base. */
    @Test fun `estaOcupado solo con un folio en el banco`() = runTest {
        val m = motorDelProceso()
        val ocupacion = MutableStateFlow(Ocupacion.COBRANDO)
        every { motorDoble.ocupacion } returns ocupacion
        assertFalse("sin motor armado", m.estaOcupado())

        m.motor(AF)
        val ocupan = Ocupacion.entries.filter { ocupacion.value = it; m.estaOcupado() }
        assertEquals(listOf(Ocupacion.COBRANDO, Ocupacion.TERMINANDO_ANTERIOR), ocupan)
    }

    private fun anotarLasMarcas() = mutableListOf<DuenoDelLector>().also { anotadas ->
        every { lector.anotarParaElSiguiente(any()) } answers { anotadas.add(firstArg()) }
    }

    @Test fun `u los reportes salen sin motor`() = runTest {
        assumeElMotorSeOfrece()
        espiarLaLibreta()
        val reporte = intento(folio()).copy(
            estado = EstadoDelIntento.NO_SE_COBRO, reverso = EstadoDelReverso.CONFIRMADO, reporte = EstadoDelReporte.PENDIENTE,
            resultadoParaReportar = ResultadoParaReportar.CONFIRMADO,
        )
        check(db.libretaDao().insertar(reporte) > 0)
        cache = cfg(false)
        val pasos = mutableListOf<String>()
        val m = motorDelProceso()
        val libreta = m.libreta()
        assertEquals(1, libreta.pendientesDeReporte().size)
        every { libreta.recuperarSinMotor() } answers {
            pasos += "recuperar ${testScheduler.currentTime}"
            callOriginal()
        }
        m.entregarSinMotor = { l ->
            assertSame(libreta, l)
            pasos += "entregar ${testScheduler.currentTime}"
            0
        }

        m.arrancar()
        runCurrent()
        advanceTimeBy(120_000)
        runCurrent()
        val sinMotor = listOf("recuperar 0", "entregar 0", "recuperar 60000", "entregar 60000", "recuperar 120000", "entregar 120000")
        assertEquals(sinMotor, pasos)
        assertEquals(0, creaciones)

        // Con el motor armado recupera el motor, y la entrega sin motor ya no corre.
        cache = cfg(true)
        advanceTimeBy(60_000)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, creaciones)
        coVerify(exactly = 2) { motorDoble.recuperar() }
        assertEquals(sinMotor, pasos)
    }

    @Test fun `v sin reportes pendientes la entrega por defecto no arma nada ni pide nada`() = runTest {
        // Sin `motorDelProceso()`: ése cambia la entrega por un doble y aquí se prueba la de verdad.
        val conLaEntregaDeVerdad = { url: String ->
            MotorDelProceso(context, aparato, config, db, { aprobados }, TokenDeLaTerminal(mockk(relaxed = true)), lector, url)
        }
        val servidor = MockWebServer()
        servidor.start()
        try {
            val m = conLaEntregaDeVerdad(servidor.url("/api/v1/").toString())
            assertEquals(0, m.entregarSinMotor(m.libreta()))
            assertEquals(0, servidor.requestCount)
        } finally {
            servidor.shutdown()
        }

        // Con una URL sin esquema, armar el cliente HTTP truena: regresar 0 prueba que no se armó nada.
        val sinEsquema = conLaEntregaDeVerdad("sin-esquema")
        assertEquals(0, sinEsquema.entregarSinMotor(sinEsquema.libreta()))
    }

    // ---------------------------------------------------------------- 9e #2

    /**
     * La vuelta calienta la sesión del motor armado sin esperarla (la recuperación y lo demás siguen en la misma vuelta) y nunca
     * encima dos: con una calentada colgada, la vuelta siguiente no lanza otra; ya suelta, la siguiente vuelve a calentar.
     */
    @Test fun `w la vuelta calienta el motor armado y no encima dos calentadas`() = runTest {
        assumeElMotorSeOfrece()
        cache = cfg(true)
        val suelta = CompletableDeferred<Unit>()
        var calentadas = 0
        coEvery { motorDoble.calentar() } coAnswers {
            calentadas++
            suelta.await()
        }
        val m = conElLectorDeVerdad(DuenoDelLector.MOTOR)

        m.arrancar()
        runCurrent()
        assertEquals(1, calentadas)
        coVerify(exactly = 1) { motorDoble.recuperar() }

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("la primera sigue colgada: no se encima otra", 1, calentadas)
        coVerify(exactly = 2) { motorDoble.recuperar() }

        suelta.complete(Unit)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, calentadas)
    }

    /** Prendido y sin reiniciar todavía: el SDK sigue cobrando con sus llaves; el motor sólo recupera y no pide las suyas. */
    @Test fun `w3 un proceso del SDK con la bandera arma y no pide llaves`() = runTest {
        assumeElMotorSeOfrece()
        cache = cfg(true)
        val m = motorDelProceso()

        m.arrancar()
        runCurrent()

        assertEquals(1, creaciones)
        coVerify(exactly = 1) { motorDoble.recuperar() }
        coVerify(exactly = 0) { motorDoble.calentar() }
    }

    @Test fun `w2 sin motor armado no calienta nada`() = runTest {
        cache = cfg(false)
        val m = motorDelProceso()

        m.arrancar()
        runCurrent()

        coVerify(exactly = 0) { motorDoble.calentar() }
    }

    // ---------------------------------------------------------------- bloque 2 · T22

    /** Si se cruzaran, cada venta se daría por colgada a los 300 ms. Construir el lector de verdad no toca la PAX. */
    @Test fun `q4 el lector lleva los relojes de siempre y el vigia corto solo con la compuerta de QA puesta`() = runTest {
        fun relojes() = LectorPax::class.java.getDeclaredField("relojes").apply { isAccessible = true }.get(motorDelProceso().lector)

        assertEquals(RelojesDelLector(), relojes())
        File(context.noBackupFilesDir, "qa-vigia-corto").writeText("")
        assertEquals(RelojesDelLector(tramoDelKernelMs = 300, nipMs = 300), relojes())
    }

    // ---------------------------------------------------------------- bloque 2 · T23

    private val pax = mockk<Pax>(relaxed = true)

    /** El lector de verdad sobre una PAX de mentira con la ranura vacía. `sinVueltasPendientes` espera a que su hilo termine lo pedido. */
    private fun TestScope.conElLectorDeVerdad(dueno: DuenoDelLector): MotorDelProceso {
        every { lector.dueno } returns dueno
        return motorDelProceso().apply { crearLector = { LectorPax(pax, mockk()) } }
    }

    /** Sin esa mirada, la primera venta tomaría por olvidada a la tarjeta que entra antes de «Cobrar» o mientras se conecta. */
    @Test fun `p13b al armar el motor el lector mira la ranura una vez`() = runTest {
        assumeElMotorSeOfrece()
        cache = cfg(true)
        val m = conElLectorDeVerdad(DuenoDelLector.MOTOR)

        m.arrancar()
        runCurrent()
        assertTrue(m.lector.sinVueltasPendientes())
        verifySequence { pax.iniciar(); pax.cerrarIcc(); pax.ranuraOcupada() }

        // La segunda vuelta ya encuentra el motor armado.
        advanceTimeBy(60_000)
        runCurrent()
        coVerify(exactly = 2) { motorDoble.recuperar() }
        assertTrue(m.lector.sinVueltasPendientes())
        verifySequence { pax.iniciar(); pax.cerrarIcc(); pax.ranuraOcupada() }
    }

    /** Al prender la bandera, el motor se arma en un arranque donde el lector todavía es del SDK de Blumon: tocar la PAX chocaría con él. */
    @Test fun `p13c si el lector de este arranque es del SDK armar no lo toca`() = runTest {
        val m = conElLectorDeVerdad(DuenoDelLector.SDK)

        assertSame(motorDoble, m.motor(AF))
        assertTrue(m.lector.sinVueltasPendientes())
        verify { pax wasNot Called }
    }

    // ---------------------------------------------------------------- fixtures

    private fun cuenta(posId: String = "4321") = MerchantAccountDto(
        id = "cm1caja0001", displayName = "Caja", providerCode = "BLUMON", serialNumber = "SERIE00099", posId = posId,
        environment = "SANDBOX", merchantId = null, credentials = null, providerConfig = null, isActive = true,
    )

    private fun cfg(bandera: Boolean?, cuenta: MerchantAccountDto = cuenta()) = TerminalConfigData(
        terminal = TerminalDto(
            id = "term-1", serialNumber = "SN-001", name = "Terminal 1", type = "TPV_ANDROID", status = "ACTIVE", venueId = "venue-1",
            venue = null,
        ),
        merchantAccounts = listOf(cuenta),
        tpvSettings = null,
        inHouseSdkEnabled = bandera,
    )

    private fun folio() = AttemptId.nuevo().valor

    private fun delMotor(folio: String, creada: Long, estado: String = STATE_KERNEL_ACTIVO, contexto: String = CON_MARCA) =
        PaymentAttemptEntity(
            attemptId = folio, venueId = "venue-1", processor = "BLUMON", state = estado, amountCents = 12_300, tipCents = 0,
            recordingRoute = "FAST", paymentContextJson = contexto, createdAt = creada, updatedAt = creada,
        )

    private fun intento(folio: String) = IntentoEntity(
        attemptId = folio, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300, vinculado = true, posId = "4321",
        serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba", origen = Origen.VINCULADO_AL_POS,
        procesoId = "otro-proceso",
    )

    /** Task 17: un aprobado del motor en `intentos` con el registro `/fast` pendiente (el candidato de `candidatosAlRegistro`). */
    private fun aprobadoSinRegistrar(folio: String) =
        intento(folio).copy(estado = EstadoDelIntento.APROBADO, operationNumber = 4_321_000L, registro = EstadoDelRegistro.PENDIENTE)

    private fun insertar(vararg filas: PaymentAttemptEntity) = runBlocking {
        filas.forEach { check(db.paymentAttemptDao().insert(it) > 0) }
    }

    /** Hito 3 (POS → TPV): lo que contesta «sigo cobrando» a la sonda y al cancel de la tablet. */
    @Test fun `trabajaEnLaSolicitud solo mientras el motor tiene el folio de esa solicitud`() = runTest {
        val m = motorDelProceso()
        val folio = AttemptId.nuevo()
        every { motorDoble.trabajaEn(folio) } returns true
        m.solicitudViva = MotorDelProceso.SolicitudViva("req-1", folio) { ResultadoDelCorte.CORTADO }
        assertFalse("sin motor armado", m.trabajaEnLaSolicitud("req-1"))

        m.motor(AF)
        assertTrue(m.trabajaEnLaSolicitud("req-1"))
        assertFalse("otra solicitud", m.trabajaEnLaSolicitud("req-2"))
        every { motorDoble.trabajaEn(folio) } returns false
        assertFalse("el motor ya la soltó", m.trabajaEnLaSolicitud("req-1"))
        m.solicitudViva = null
        assertFalse("sin solicitud viva", m.trabajaEnLaSolicitud("req-1"))
    }

    @Test fun `el papel que sale solo espera mientras el motor cobra, y solo entonces`() = runTest {
        val m = motorDelProceso()
        val ocupacion = MutableStateFlow(Ocupacion.COBRANDO)
        every { motorDoble.ocupacion } returns ocupacion
        assertFalse("sin motor armado", m.hayVentaConElLector())

        m.motor(AF)
        assertTrue(m.hayVentaConElLector())
        for (otra in Ocupacion.entries - Ocupacion.COBRANDO) {
            ocupacion.value = otra
            assertFalse("$otra", m.hayVentaConElLector())
        }
    }

    @Test fun `cortarLaSolicitud pide el corte de esa venta y a los 6 s sin respuesta contesta SIN_CONFIRMAR`() = runTest {
        val m = motorDelProceso()
        assertNull("nadie la cobra", m.cortarLaSolicitud("req-1"))

        m.solicitudViva = MotorDelProceso.SolicitudViva("req-1", AttemptId.nuevo()) { ResultadoDelCorte.CORTADO }
        assertNull("otra solicitud", m.cortarLaSolicitud("req-2"))
        assertEquals(ResultadoDelCorte.CORTADO, m.cortarLaSolicitud("req-1"))

        var termino = false
        m.solicitudViva = MotorDelProceso.SolicitudViva("req-1", AttemptId.nuevo()) { delay(10_000); termino = true; ResultadoDelCorte.CORTADO }
        val desde = testScheduler.currentTime
        assertEquals(ResultadoDelCorte.SIN_CONFIRMAR, m.cortarLaSolicitud("req-1"))
        assertEquals(6_000L, testScheduler.currentTime - desde)
        advanceTimeBy(4_001)
        assertTrue("el corte no se abandona a medias", termino)
    }

    /** Hito 3: por el mismo `alAnotar` de producción. Una solicitud que la tablet ya canceló no anota la venta. */
    @Test fun `una solicitud cancelada no anota la venta del motor`() = runTest {
        val p = motorDelProceso()
        val dao = db.remotePaymentRequestDao()
        val venta = ventaDeCaja("NO_SHIFT_SYSTEM", null).copy(contextoJson = """{"venueId":"venue-1","terminalPaymentRequestId":"req-1"}""")
        runBlocking {
            dao.insert(com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentRequestEntity(
                requestId = "req-1", venueId = "venue-1", amountCents = 10_000, tipCents = 0, rating = null, skipReview = true, orderId = null,
                processedByStaffId = null, senderDeviceName = "POS", sourceTimestamp = "2026-12-23T12:00:00.000Z", status = "PROCESSING",
                createdAt = 1, updatedAt = 1,
            ))
        }
        assertTrue(p.sesionSigueAbierta(venta))
        runBlocking { assertEquals(1, dao.aceptarCancelTrasReclamar("req-1", "{}", 5)) }
        assertFalse(p.sesionSigueAbierta(venta))
    }

    // ───────────── Task 16 (DP3, C16): `alAnotar` = la sesión de Caja sigue OPEN ─────────────

    private fun sesionDeCaja(id: String, status: String) = LocalShiftSessionEntity(
        localSessionId = id, venueId = "venue-1", openingKind = "LOCAL", openingOperationId = id, openingStatus = "CONFIRMED",
        originalOpenedAt = "2026-12-01T10:00:00Z", startingCash = "50.00", openedByStaffId = "staff-1", localStatus = status,
        openSlot = if (status == "OPEN") 1 else null, createdAt = 1, updatedAt = 1,
    )

    private fun ventaDeCaja(membresia: String?, sesion: String?) = IntentoEntity(
        attemptId = "c" + "0".repeat(31), operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 10_000, vinculado = false,
        posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba", origen = Origen.LOCAL_SIN_SOLICITUD,
        creadoEnMs = 0, shiftMembership = membresia, localShiftSessionId = sesion,
    )

    @Test fun `sesionSigueAbierta es true con la caja OPEN, false cerrada y true sin sistema de turnos`() = runTest {
        runBlocking {
            db.localShiftSessionDao().insertar(sesionDeCaja("cabierta000000000000000001", "OPEN"))
            db.localShiftSessionDao().insertar(sesionDeCaja("ccerrada000000000000000001", "CLOSED"))
        }
        val p = motorDelProceso()
        assertTrue(p.sesionSigueAbierta(ventaDeCaja("MANAGED", "cabierta000000000000000001")))
        assertFalse(p.sesionSigueAbierta(ventaDeCaja("MANAGED", "ccerrada000000000000000001")))
        assertFalse("MANAGED sin sesión", p.sesionSigueAbierta(ventaDeCaja("MANAGED", null)))
        assertFalse("la sesión de otra sucursal no cuenta",
            p.sesionSigueAbierta(ventaDeCaja("MANAGED", "cabierta000000000000000001").copy(venueId = "venue-2")))
        assertTrue(p.sesionSigueAbierta(ventaDeCaja("NO_SHIFT_SYSTEM", null)))
    }

    /** Hito 3 (D-2): por el mismo `alAnotar` de producción. Dos ventas de una cuenta no se anotan a la vez; una parte tras otra registrada, sí. */
    @Test fun `una cuenta con una venta del motor sin registrar no anota otra`() = runTest {
        val p = motorDelProceso()
        val cuenta = """{"venueId":"venue-1","orderId":"cm1orden0001"}"""
        val otra = ventaDeCaja("NO_SHIFT_SYSTEM", null).copy(contextoJson = cuenta)
        val primera = aprobadoSinRegistrar(folio()).copy(contextoJson = cuenta)
        runBlocking { db.libretaDao().insertar(primera) }

        assertFalse(p.sesionSigueAbierta(otra))
        assertTrue("otra cuenta no espera", p.sesionSigueAbierta(otra.copy(contextoJson = cuenta.replace("0001", "0002"))))
        db.openHelper.writableDatabase.execSQL("UPDATE intentos SET registro = 'REGISTRADO' WHERE attemptId = ?", arrayOf(primera.attemptId))
        assertTrue(p.sesionSigueAbierta(otra))
    }

    private companion object {
        val AF = AfiliacionDelMotor("cm1caja0001", "SERIE00099", "4321")
        const val CON_MARCA = """{"cobradoPor":"MOTOR"}"""

        /** Sin datos de tarjeta: el colector sólo mira que sea un `Aprobado`. */
        val APROBADO = EventoDeCobro.Aprobado(
            operationNumber = 1, autorizacion = null, paymentId = null, marca = null, medio = null, bin = null, ultimos4 = null,
            paisEmisor = null,
        )
    }
}
