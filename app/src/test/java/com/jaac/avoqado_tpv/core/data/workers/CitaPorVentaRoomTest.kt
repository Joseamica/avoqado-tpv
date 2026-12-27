package com.jaac.avoqado_tpv.core.data.workers

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto
import com.jaac.avoqado_tpv.features.payment.data.repository.PaymentQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.data.repository.RefundQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal
import java.net.SocketTimeoutException

/**
 * hz:ee73fffa:D1 · Cada venta guarda en Room cuándo vuelve a subir. La regla (nació de Astra r6 de hz:1c2e2347:D6): ninguna pasada que pidió
 * otra venta la manda antes de su cita, así que no le gasta intentos ni adelanta su llegada a revisión. Cola, DAO y worker REALES, con el
 * reloj de la prueba; sólo el SERVIDOR es de mentiras.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CitaPorVentaRoomTest {
    private lateinit var context: Context
    private lateinit var db: AvoqadoDatabase
    private lateinit var cola: PaymentQueueRepositoryImpl
    private val inicio = System.currentTimeMillis()
    private var reloj = inicio

    /** Qué contesta el SERVIDOR a cada venta (por su referencia) y a qué hora le llegó cada una. */
    private val servidor = mockk<RecordPaymentUseCase>()
    private val contesta = mutableMapOf<String, Result<PaymentReceipt>>()
    private val envios = mutableListOf<Pair<String, Long>>()

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        abrirBase()
        coEvery { servidor(any(), any(), any(), any(), true) } coAnswers {
            val referencia = arg<String>(3)
            envios += referencia to reloj
            contesta[referencia] ?: Result.success(recibo())
        }
    }

    @After fun tearDown() { db.close(); context.deleteDatabase(BASE) }

    private fun abrirBase() {
        db = Room.databaseBuilder(context, AvoqadoDatabase::class.java, BASE).allowMainThreadQueries().build()
        cola = PaymentQueueRepositoryImpl(db.pendingPaymentDao()).also { it.ahora = { reloj } }
    }

    @Test
    fun `P1 diez pasadas de otras ventas no gastan los intentos de una venta con 503`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = OCUPADO

        repeat(10) { pasada() }

        assertThat(fila("A").let { it.syncStatus to it.retryCount }).isEqualTo("PENDING" to 1)
        assertThat(envios).hasSize(1)
    }

    @Test
    fun `P1 con 0, 9 o 100 pasadas de mas por minuto nadie la manda antes de su cita ni llega a revision antes de tiempo`() = runBlocking<Unit> {
        for (deMas in listOf(0, 9, 100)) {
            db.clearAllTables(); envios.clear(); reloj = inicio
            guardar("A"); contesta["A"] = OCUPADO
            // El aviso de conexión pregunta cada 30 s; las demás ventas piden sus pasadas repartidas en el minuto.
            for (segundo in 0..(40 * 60)) {
                reloj = inicio + segundo * 1000L
                if (segundo % 30 == 29 && cola.hayVentasPorSubir()) pasada()
                if (deMas > 0 && segundo % 60 < deMas) repeat(if (deMas > 60 && segundo % 60 < deMas - 60) 2 else 1) { pasada() }
                if (fila("A").syncStatus == "FAILED") break
            }

            val horas = envios.map { it.second }
            assertWithMessage("$deMas pasadas de más").that(fila("A").syncStatus to horas.size).isEqualTo("FAILED" to 10)
            horas.zipWithNext().forEachIndexed { i, (antes, despues) ->
                assertWithMessage("$deMas pasadas de más, envío ${i + 2}").that(despues - antes).isAtLeast(PendingPaymentEntity.pausaMs(i + 1))
            }
            assertWithMessage("$deMas pasadas de más").that(horas.last() - horas.first()).isAtLeast((32.5 * 60_000).toLong())
            assertWithMessage("$deMas pasadas de más").that(horas.last() - horas.first()).isAtMost(37 * 60_000L)
        }
    }

    @Test
    fun `P1 diez ventas que esperan su cita no le quitan el lugar a una nueva`() = runBlocking<Unit> {
        val viejas = (1..10).map { "V$it" }
        viejas.forEach { guardar(it); contesta[it] = OCUPADO }
        pasada()
        guardar("NUEVA")

        assertThat(cola.hayVentasPorSubir()).isTrue()
        pasada()

        assertThat(fila("NUEVA").syncStatus).isEqualTo("SUCCESS")
        assertThat(viejas.map { fila(it).retryCount }.distinct()).containsExactly(1)
    }

    @Test
    fun `P1 un corte sin respuesta vuelve a subir a los 30 s sin gastar intento, aunque antes la hayan rechazado`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = OCUPADO
        repeat(5) { pasada(); reloj += PendingPaymentEntity.PAUSA_MAX_MS } // cinco 503: su pausa ya va en 5 min
        contesta["A"] = Result.failure(SocketTimeoutException("timeout"))
        pasada()
        assertThat(fila("A").retryCount).isEqualTo(5)

        reloj += 29_000; assertThat(cola.hayVentasPorSubir()).isFalse()
        reloj += 1_000; assertThat(cola.hayVentasPorSubir()).isTrue()
        contesta.remove("A"); pasada()
        assertThat(fila("A").syncStatus).isEqualTo("SUCCESS")
    }

    /** El corte que se vio en la PAX (D6): pudo llegar después de una respuesta, así que cuenta (29ef3d), pero la recupera igual de rápido. */
    @Test
    fun `P1 un corte a media respuesta cuenta y vuelve a subir a los 30 s`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = Result.failure(IOException("unexpected end of stream"))
        pasada()

        assertThat(fila("A").let { it.retryCount to it.proximoIntentoEn }).isEqualTo(1 to reloj + 30_000)
        reloj += 30_000
        assertThat(cola.hayVentasPorSubir()).isTrue()
    }

    @Test
    fun `P1 las ventas de una caja sin confirmar no despiertan al aviso ni tapan a otras, y al confirmarse ya pueden subir`() = runBlocking<Unit> {
        db.localShiftSessionDao().insertar(caja("caja-1", "PENDING"))
        repeat(10) { guardar("C$it", caja = "caja-1") }
        assertThat(cola.hayVentasPorSubir()).isFalse()

        guardar("SIN-CAJA")
        pasada()
        assertThat(envios.map { it.first }).containsExactly("SIN-CAJA")
        assertThat(cola.hayVentasPorSubir()).isFalse()

        // Codex del plan r2 #2: ni la que quedó a medias al morir la app se reclama antes de tiempo.
        db.openHelper.writableDatabase.execSQL("UPDATE pending_payments SET sync_status = 'SYNCING', claim_token = 'muerto', claimed_at = 1 WHERE reference_number = 'C1'")
        assertThat(cola.hayVentasPorSubir()).isFalse()

        db.openHelper.writableDatabase.execSQL("UPDATE local_shift_sessions SET opening_status = 'CONFIRMED'")
        assertThat(cola.hayVentasPorSubir()).isTrue()
        assertThat(cola.claimBatch(10)).hasSize(10)
    }

    @Test
    fun `P1 al volver el servidor o tocar Reintentar nadie espera su cita, y una pasada cualquiera si la respeta`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = OCUPADO
        pasada(); assertThat(envios).hasSize(1)
        pasada(); assertThat(envios).hasSize(1)

        cola.adelantarCitas(); pasada(); assertThat(envios).hasSize(2) // «Reintentar» se guarda en la base antes de pedir la pasada
        pasada(PaymentSyncScheduler.datosDeReconexion()); assertThat(envios).hasSize(3)
        assertThat(fila("A").retryCount).isEqualTo(3)
    }

    /** Codex del plan r2 #3: el cierre espera también las ventas de otra sesión local de la MISMA caja del servidor (caja adoptada). */
    @Test
    fun `cerrar una caja adelanta exactamente las ventas que ese cierre espera`() = runBlocking<Unit> {
        val cita = reloj + 60_000
        val dao = db.localShiftSessionDao()
        dao.insertar(caja("caja-1", "CONFIRMED").copy(serverShiftId = "turno-1"))
        dao.insertar(caja("caja-1-antes", "CONFIRMED").copy(serverShiftId = "turno-1", openSlot = null, localStatus = "CLOSED"))
        dao.insertar(caja("caja-2", "CONFIRMED").copy(serverShiftId = "turno-2", openSlot = null, localStatus = "CLOSED"))
        guardar("SUYA", caja = "caja-1", cita = cita); guardar("DE-OTRA-CAJA", caja = "caja-2", cita = cita)
        guardar("ADOPTADA", caja = "caja-1-antes", cita = cita)
        guardar("SIN-CAJA", cita = cita); guardar("OTRA-SUCURSAL", cita = cita, sucursal = "venue-2")
        assertThat(dao.contarObligaciones(VENUE, "caja-1")).isEqualTo(3)

        assertThat(dao.adelantarCitasDelCierre(VENUE, "caja-1")).isEqualTo(3)

        assertThat(listOf("SUYA", "ADOPTADA", "SIN-CAJA", "DE-OTRA-CAJA").map { fila(it).proximoIntentoEn }).isEqualTo(listOf(0L, 0L, 0L, cita))
        assertThat(fila("OTRA-SUCURSAL", "venue-2").proximoIntentoEn).isEqualTo(cita)
    }

    /** Codex r1: la normal y la del aviso de conexión corren a la par (van con nombres distintos). */
    @Test
    fun `P1 dos pasadas a la vez mandan cada venta una sola vez y le cuentan un solo intento`() = runBlocking<Unit> {
        val ventas = (1..12).map { "V$it" }
        ventas.forEach { guardar(it) }
        val laNormalYaMando = CompletableDeferred<Unit>(); val laDeVentasTermino = CompletableDeferred<Unit>()
        coEvery { servidor(any(), any(), any(), any(), true) } coAnswers {
            synchronized(envios) { envios += arg<String>(3) to reloj }
            // La primera venta de la normal se queda en vuelo hasta que la otra pasada termine: las dos trabajan a la vez, seguro.
            if (laNormalYaMando.complete(Unit)) laDeVentasTermino.await()
            OCUPADO
        }

        val normal = launch(Dispatchers.Default) { pasada() }
        laNormalYaMando.await()
        pasada(SOLO_VENTAS); pasada(SOLO_VENTAS)
        laDeVentasTermino.complete(Unit); normal.join()

        assertThat(envios.map { it.first }).containsExactlyElementsIn(ventas)
        assertThat(ventas.map { fila(it).retryCount }.distinct()).containsExactly(1)
    }

    /** Codex r1 #5: diez subieron y quedan más; la del aviso no pide una completa (devoluciones, fotos). La normal sí sigue. */
    @Test
    fun `la pasada solo de ventas con la tanda llena no pide una pasada completa`() = runBlocking<Unit> {
        mockkObject(PaymentSyncScheduler)
        try {
            every { PaymentSyncScheduler.continuarDespuesDeEstaPasada(any()) } returns Unit
            (1..30).forEach { guardar("V$it") }
            pasada(SOLO_VENTAS)
            verify(exactly = 0) { PaymentSyncScheduler.continuarDespuesDeEstaPasada(any()) }
            assertThat(cola.hayVentasPorSubir()).isTrue()
            pasada()
            verify(exactly = 1) { PaymentSyncScheduler.continuarDespuesDeEstaPasada(any()) }
        } finally { unmockkObject(PaymentSyncScheduler) }
    }

    /** Codex r3 #3: entra primero la que lleva más tiempo pudiendo subir, no la recién hecha. */
    @Test
    fun `P1 diez ventas nuevas no adelantan a una cuya hora ya se cumplio`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = OCUPADO
        pasada(); contesta.remove("A"); reloj += 30_000
        (1..10).forEach { guardar("NUEVA$it", creada = reloj + it) }
        reloj += 60_000

        assertThat(cola.claimBatch(10).map { it.referenceNumber }).contains("A")
    }

    /** Codex r2 #4: la terminal se movió de sucursal con diez ventas de caja sin subir; aquí no se pueden mandar, pero tampoco estorban. */
    @Test
    fun `P1 diez ventas que este aparato no puede mandar no ocupan la tanda una y otra vez`() = runBlocking<Unit> {
        repeat(10) { guardar("AJENA$it") }
        coEvery { servidor(any(), any(), any(), match { it.startsWith("AJENA") }, true) } returns
            Result.failure(com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException())
        pasada()
        guardar("MIA"); contesta["MIA"] = OCUPADO
        pasada(); assertThat(envios.map { it.first }).containsExactly("MIA")

        // Las once ya pueden otra vez, siempre a la vez: la mía entra aunque sea la más nueva.
        contesta.remove("MIA")
        repeat(2) { reloj += 60_000; pasada() }
        assertThat(fila("MIA").syncStatus).isEqualTo("SUCCESS")
        // Codex r2 #1: y no mandarla no cuenta como intento.
        assertThat((0..9).map { fila("AJENA$it").retryCount }.distinct()).containsExactly(0)
    }

    @Test
    fun `la pasada normal tras actualizar rescata solo el efectivo agotado por la app anterior`() = runBlocking<Unit> {
        guardar("B"); contesta["B"] = Result.failure(BackendHttpException(422, "rechazado"))
        guardar("C", cita = reloj + 120_000)
        pasada()
        val rechazo = fila("B")
        val pendiente = fila("C")
        assertThat(rechazo.permanent).isTrue()
        assertThat(pendiente.proximoIntentoEn).isGreaterThan(reloj)
        guardar("A"); guardar("CASH-2"); guardar("T")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("UPDATE pending_payments SET authorization_number = 'otra' WHERE reference_number IN ('CASH-2', 'T')")
        sql.execSQL("""UPDATE pending_payments SET sync_status = 'FAILED', retry_count = 10, last_error = 'error'
            WHERE reference_number IN ('A', 'CASH-2', 'T')""")
        val tarjeta = fila("T")
        val original = fila("A")
        db.close(); abrirBase()
        envios.clear()
        contesta["A"] = OCUPADO
        pasada()

        assertThat(envios.map { it.first }).containsExactly("A", "CASH-2")
        assertThat(fila("CASH-2").syncStatus).isEqualTo("SUCCESS")
        assertThat(fila("A").idempotencyKey).isEqualTo(original.idempotencyKey)
        assertThat(fila("A").retryCount).isEqualTo(1)
        assertThat(fila("B")).isEqualTo(rechazo)
        assertThat(fila("C")).isEqualTo(pendiente)
        assertThat(fila("T")).isEqualTo(tarjeta)

        // Si la nueva versión agota los intentos por otra causa, ni reiniciar ni el periódico los renuevan.
        reloj += 30_000
        val venta = cola.claimBatch(1).single()
        cola.release(venta.queueId, checkNotNull(venta.claimToken), PendingPaymentEntity.MAX_RETRY_ATTEMPTS, "error")
        db.close(); abrirBase()
        pasada()
        assertThat(fila("A").syncStatus).isEqualTo("FAILED")
        assertThat(envios.count { it.first == "A" }).isEqualTo(1)
    }

    @Test
    fun `si se interrumpe el reclamo se revierte el rescate y la siguiente pasada lo recupera`() = runBlocking<Unit> {
        guardar("A")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("UPDATE pending_payments SET sync_status = 'FAILED', retry_count = 10, proximo_intento_en = 1")
        val original = fila("A")
        sql.execSQL("""CREATE TRIGGER interrumpir BEFORE UPDATE OF sync_status ON pending_payments
            WHEN NEW.sync_status = 'SYNCING' BEGIN SELECT RAISE(ABORT, 'interrumpido'); END""")
        assertThat(runCatching { cola.claimBatch(1) }.isFailure).isTrue()
        assertThat(fila("A")).isEqualTo(original)
        sql.execSQL("DROP TRIGGER interrumpir")
        db.close(); abrirBase()
        pasada(); pasada()
        assertThat(envios.map { it.first }).containsExactly("A")
        assertThat(fila("A").syncStatus).isEqualTo("SUCCESS")
    }

    @Test
    fun `P1 reiniciar la app conserva la cita y los intentos`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = OCUPADO
        pasada()
        val antes = fila("A")
        db.close(); abrirBase()

        assertThat(fila("A")).isEqualTo(antes)
        pasada(); assertThat(envios).hasSize(1)
        reloj += 30_000; pasada(); assertThat(envios).hasSize(2)
    }

    @Test
    fun `P1 si corrigen la hora del aparato hacia atras la venta no se queda esperando`() = runBlocking<Unit> {
        guardar("A"); contesta["A"] = OCUPADO
        pasada()
        reloj -= 60 * 60_000

        assertThat(cola.hayVentasPorSubir()).isTrue()
    }

    @Test
    fun `una venta que nadie termino de subir despierta al aviso cuando vence su reclamo`() = runBlocking<Unit> {
        guardar("A"); cola.claimBatch(10)
        assertThat(cola.hayVentasPorSubir()).isFalse()
        reloj += 15 * 60_000 + 1
        assertThat(cola.hayVentasPorSubir()).isTrue()
    }

    /**
     * hz:1122f93f:D4 · Se venció la sesión con una venta por subir y nadie pone su PIN en toda la noche. Antes cada intento era un 401 y a los
     * ~32 min quedaba FAILED: entrar ya no la movía. Ahora espera, y sube en cuanto alguien entra.
     */
    @Test
    fun `P1 sin sesion la venta no gasta sus intentos y sube al entrar`() = runBlocking<Unit> {
        guardar("A"); sesion = null
        repeat(8 * 60) { reloj += 60_000; pasada() }

        assertThat(envios).isEmpty()
        assertThat(fila("A").let { it.syncStatus to it.retryCount }).isEqualTo("PENDING" to 0)

        sesion = "la-de-hoy"; pasada()
        assertThat(fila("A").syncStatus).isEqualTo("SUCCESS")
    }

    // ─── Ayudantes ──────────────────────────────────────────────────────────────

    private suspend fun fila(referencia: String, sucursal: String = VENUE) = checkNotNull(db.pendingPaymentDao().findByReference(referencia, sucursal))

    private var sesion: String? = "la-de-ayer"

    private suspend fun pasada(datos: Data = Data.EMPTY) = TestListenableWorkerBuilder<PaymentSyncWorker>(context)
        .setInputData(datos)
        .setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                PaymentSyncWorker(
                    appContext, workerParameters, cola, servidor, PaymentQueueStateManager(),
                    RefundQueueRepositoryImpl(db.pendingRefundDao(), mockk(), PaymentQueueStateManager()), libretaSinFila, mockk(),
                    tableSyncCoordinator = com.jaac.avoqado_tpv.features.shift.data.emptyTableReplayFixture(),
                    secureStorage = mockk { every { getToken() } answers { sesion } },
                )
        })
        .build().doWork()

    private val libretaSinFila = mockk<PaymentAttemptLedger>(relaxed = true).also {
        coEvery { it.aplicarVeredictoDelServidor(any()) } returns Result.success(
            ResultadoDelVeredicto(ResultadoDelVeredicto.Decision.SIN_FILA, false, null, false),
        )
    }

    private fun recibo() = PaymentReceipt(
        paymentId = "pmt", receiptUrl = "", accessKey = "", amount = BigDecimal("10.00"), tipAmount = BigDecimal.ZERO, serverStatus = "COMPLETED",
    )

    private suspend fun guardar(referencia: String, caja: String? = null, cita: Long = 0, sucursal: String = VENUE, creada: Long = inicio) = db.pendingPaymentDao().insertRow(
        PendingPaymentEntity(
            referenceNumber = referencia, venueId = sucursal, staffId = "staff-1", amount = "10.00", tip = "0.00", rating = null,
            merchantAccountId = "merchant-1", blumonSerialNumber = "SER1", maskedPan = null, cardBrand = null, entryMode = "OTHER",
            isInternational = false, authorizationNumber = "EFECTIVO", idempotencyKey = "llave-$referencia",
            paymentProcessor = ProcessorType.BLUMON.name, createdAt = creada, proximoIntentoEn = cita,
            shiftMembership = if (caja != null) "MANAGED" else "NO_SHIFT_SYSTEM", localShiftSessionId = caja,
        ),
    )

    private fun caja(id: String, apertura: String) = LocalShiftSessionEntity(
        localSessionId = id, venueId = VENUE, openingKind = "LOCAL", openingStatus = apertura, originalOpenedAt = "2026-12-21T10:00:00Z",
        startingCash = "0.00", openedByStaffId = "staff-1", localStatus = "OPEN", createdAt = 1, updatedAt = 1,
    )

    private companion object {
        const val VENUE = "venue-1"
        const val BASE = "cita-por-venta"
        val SOLO_VENTAS: Data = Data.Builder().putBoolean(PaymentSyncScheduler.SOLO_VENTAS, true).build()
        val OCUPADO = Result.failure<PaymentReceipt>(BackendHttpException(503, "ocupado"))
    }
}
