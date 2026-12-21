package com.jaac.avoqado_tpv.core.data.workers

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.features.payment.data.repository.PaymentQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import kotlin.system.measureTimeMillis

/**
 * F-9: `PaymentSyncWorker.syncPayment()` debe hacer UN intento por pago por corrida,
 * nunca un loop con `delay()` interno — el retry lo posee WorkManager (periódico de
 * 15 min + constraint NetworkType.CONNECTED). Antes: 10 pagos x hasta 10 intentos x
 * hasta 30s de backoff ≈ 40 min contra el límite de ejecución de WorkManager (~10 min);
 * el worker moría a media tanda con `retry_count` ya inflado y pagos buenos acababan
 * en FAILED. Ver spec §4.2 F-9, PaymentSyncWorker.kt KDoc.
 *
 * El worker se construye DIRECTO (bypass de Hilt) vía [TestListenableWorkerBuilder] +
 * un [WorkerFactory] a medida que le pasa los dobles de prueba — no hay entry point
 * de Hilt en unit tests locales de este módulo.
 */
@OptIn(ExperimentalCoroutinesApi::class) // TestScope.currentTime (reloj virtual)
class PaymentSyncWorkerTest {

    // ------------------------------------------------------------------
    // Fallos que antes recorrían el loop (Result.failure Y excepción lanzada)
    // ------------------------------------------------------------------

    @Test
    fun `un fallo transitorio (Result-failure) hace UN intento, no diez`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-1")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        // 500: el SERVIDOR contestó, así que el intento se cuenta (encargo 29ef3d: «nadie contestó» ya no se cuenta;
        // eso lo cubren las pruebas de abajo).
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(500, "Internal Server Error"))

        val worker = buildWorker(repo, useCase)
        val virtualBefore = currentTime
        val wallClockMs = measureTimeMillis { worker.doWork() }

        // Un solo intento: el reintento lo hace WorkManager al volver la red.
        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        // 🔴 Fix round 1 (test gap 1): las DOS señales son complementarias, no sustitutas.
        // Reloj VIRTUAL — cubre un delay() programado en el TestScope (runTest lo salta en
        // tiempo real, así que measureTimeMillis solo NO lo detecta — verificado
        // empíricamente: un delay(3000) sin llamada extra pasaba con measureTimeMillis solo).
        assertThat(currentTime - virtualBefore).isEqualTo(0L)
        // Reloj de PARED — cubre el caso inverso: un delay() en un dispatcher real (p.ej.
        // withContext(Dispatchers.IO) { delay(30_000) }) escapa al scheduler virtual, deja
        // currentTime en 0, pero sí quema tiempo real. currentTime solo NO lo detecta.
        assertThat(wallClockMs).isLessThan(2_000)
        coVerify(exactly = 1) {
            repo.release(queueId = payment.queueId, token = any(), retryCount = 1, error = any())
        }
    }

    @Test
    fun `una excepcion inesperada (no Result-failure) TAMBIEN hace UN intento, nunca un loop`() = runTest {
        // El camino que el brief original dejaba fuera: recordPaymentUseCase() puede
        // LANZAR en vez de devolver Result.failure. Antes ese catch (e: Exception)
        // incrementaba currentAttempt y volvía a la cima del while — el mismo loop
        // que el otro camino, solo que entrando por otra puerta.
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-2")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } throws IllegalStateException("boom inesperado")

        val worker = buildWorker(repo, useCase)
        val virtualBefore = currentTime
        val wallClockMs = measureTimeMillis { worker.doWork() }

        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        // Ver nota sobre currentTime + measureTimeMillis (complementarios) en el test anterior.
        assertThat(currentTime - virtualBefore).isEqualTo(0L)
        assertThat(wallClockMs).isLessThan(2_000)
        // classifySyncFailure(IllegalStateException) → Retryable (ante la duda, reintenta).
        coVerify(exactly = 1) {
            repo.release(queueId = payment.queueId, token = any(), retryCount = 1, error = any())
        }
    }

    @Test
    fun `el worker siempre devuelve success para no romper el periodico`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-1"))
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(IOException("red caida"))

        val result = buildWorker(repo, useCase).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
    }

    // ------------------------------------------------------------------
    // Encargo 29ef3d: en un corte largo del SERVIDOR (internet bien, servidor mudo), cada venta encolada despierta
    // una pasada. Antes cada pasada sin respuesta sumaba un intento y a los 10 la venta en efectivo quedaba FAILED,
    // fuera de la fila. Ahora una pasada en la que NADIE contestó no gasta intento; una respuesta real (500) sí.
    // ------------------------------------------------------------------

    @Test
    fun `P1 una pasada sin respuesta del servidor (plazo) no gasta intento`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-mudo", retryCount = 9)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(java.net.SocketTimeoutException("timeout"))

        buildWorker(repo, useCase).doWork()

        // Con 9 intentos, contar éste la mandaba a FAILED (MAX_RETRY_ATTEMPTS = 10).
        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 9, error = any()) }
        coVerify(exactly = 0) { repo.release(any(), any(), retryCount = 10, error = any()) }
    }

    @Test
    fun `P1 un 503 del servidor si gasta intento (los registradores tiran su code, Codex r1)`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-503", retryCount = 4)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(503, "Service Unavailable"))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 5, error = any()) }
    }

    // hz:1c2e2347:D6 (founder 20-dic: «que los huecos sean extremadamente raros»): una venta que falla SIN respuesta en un corte que
    // el aviso de conexión no alcanza a declarar se lo anota, y la siguiente respuesta del SERVIDOR a ese aviso pide otra pasada. Con
    // un 503 (el SERVIDOR sí contestó) no: esa venta gasta intento con cada pasada y no debe ir más seguido a revisión.
    @Test
    fun `D6 una venta sin respuesta lo anota para el aviso de conexion y un 503 no`() = runTest {
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-corte"))
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(java.net.SocketTimeoutException("timeout"))
        buildWorker(repo, useCase).doWork()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()

        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(BackendHttpException(503, "Service Unavailable"))
        buildWorker(repo, useCase).doWork()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isFalse()
    }

    @Test
    fun `D6 la venta guardada sin respuesta tambien lo anota y con respuesta no`() = runTest {
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-guardada").copy(orderRequestJson = "{}"))
        val sinRespuesta = mockk<com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase>().also {
            coEvery { it.subir(any()) } returns com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase.Subida(
                com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Retryable, sinRespuesta = true, rechazoDeSesion = false,
                error = java.net.SocketTimeoutException("timeout"),
            )
        }
        buildWorker(repo, mockk(), ventaGuardada = sinRespuesta).doWork()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()

        buildWorker(repo, mockk(), ventaGuardada = ventaGuardadaQueFalla(false)).doWork()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isFalse()
    }

    @Test
    fun `D6 r4 una venta cortada a media respuesta tambien lo anota y despues de soltarla`() = runTest {
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-cortada"))
        var soltada = false
        coEvery { repo.release(any(), any(), any(), any()) } answers { soltada = true; 1 }
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(IOException("unexpected end of stream"))
        var soltadaAlAnotar: Boolean? = null
        io.mockk.mockkObject(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler)
        try {
            io.mockk.every { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.anotarSubidaSinRespuesta() } answers { soltadaAlAnotar = soltada; callOriginal() }
            buildWorker(repo, useCase).doWork()
        } finally {
            io.mockk.unmockkObject(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler)
        }
        // Codex r4 #1 (el error que se vio en la PAX) y #4 (si el aviso la toma antes de soltarla, la pasada no la ve).
        assertThat(soltadaAlAnotar).isTrue()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()

        // La venta que espera la apertura de su caja no es un corte de red.
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException())
        buildWorker(repo, useCase).doWork()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isFalse()
    }

    @Test
    fun `D6 r6 un corte despues de un 503 tambien pide la pasada de recuperacion`() = runTest {
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        // Ya gastó un intento con un 503 y ahora es su PRIMER corte: lo cuenta (pudo llegar) y pide la recuperación (Codex r6 #2).
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-tras-503", retryCount = 1))
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(IOException("unexpected end of stream"))
        buildWorker(repo, useCase).doWork()
        coVerify { repo.release(queueId = any(), token = any(), retryCount = 2, error = any()) }
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()
    }

    @Test
    fun `D6 r6 la pasada de recuperacion no le cuenta intentos a nadie ni pide otra`() = runTest {
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val recuperacion = androidx.work.Data.Builder().putBoolean(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.PASADA_DE_RECUPERACION, true).build()
        // Una venta a un intento de revisión que el SERVIDOR contesta con error: la pasada que nadie causó no la manda a revisión.
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-nueve", retryCount = 9))
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(IOException("unexpected end of stream"))
        buildWorker(repo, useCase, inputData = recuperacion).doWork()
        coVerify { repo.release(queueId = any(), token = any(), retryCount = 9, error = any()) }
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isFalse()

        // Control: la misma venta en una pasada normal sí cuenta (y llega a revisión como antes).
        buildWorker(repo, useCase).doWork()
        coVerify { repo.release(queueId = any(), token = any(), retryCount = 10, error = any()) }
    }

    @Test
    fun `D6 r6 una pasada pedida por una venta sale sin tocar la cola si otra ya la tomo`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        coEvery { repo.claimBatch(any()) } returns emptyList()
        val porVenta = androidx.work.Data.Builder().putBoolean(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.SOLO_SI_HAY_VENTA_NUEVA, true).build()
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarVentaNueva()

        // Nueve ventas sin red encadenan nueve pasadas: la primera toma el aviso y trabaja, las demás salen sin reclamar.
        io.mockk.mockkStatic(androidx.work.WorkManager::class)
        try {
            io.mockk.every { androidx.work.WorkManager.getInstance(any()) } returns mockk(relaxed = true)
            repeat(9) { com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.pedirPasadaPorVentaNueva(mockk(relaxed = true)) }
        } finally {
            io.mockk.unmockkStatic(androidx.work.WorkManager::class)
        }
        repeat(9) { buildWorker(repo, mockk(), inputData = porVenta).doWork() }
        coVerify(exactly = 1) { repo.claimBatch(any()) }

        // La pasada normal (periódica, reconexión) trabaja siempre.
        buildWorker(repo, mockk()).doWork()
        coVerify(exactly = 2) { repo.claimBatch(any()) }
    }

    @Test
    fun `D6 r4 la venta guardada cortada a media respuesta tambien lo anota`() = runTest {
        com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        coEvery { repo.claimBatch(any()) } returns listOf(queuedPayment(reference = "ref-guardada-cortada").copy(orderRequestJson = "{}"))
        val cortada = mockk<com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase>().also {
            coEvery { it.subir(any()) } returns com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase.Subida(
                com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Retryable, sinRespuesta = false, rechazoDeSesion = false,
                error = IOException("unexpected end of stream"),
            )
        }
        buildWorker(repo, mockk(), ventaGuardada = cortada).doWork()
        assertThat(com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()
    }

    // ------------------------------------------------------------------
    // D2 (hz:0bf412ef:D2): el 401 que dejó D19 cuando la sesión cambió durante el intento
    // ------------------------------------------------------------------

    /** Una sesión guardada que devuelve [tokens] en orden: el de antes del intento y el de después. */
    private fun sesiones(vararg tokens: String?) = mockk<com.jaac.avoqado_tpv.core.data.local.SecureStorage>().also {
        io.mockk.every { it.getRefreshToken() } returnsMany tokens.toList()
    }

    private fun ventaGuardadaQueFalla(rechazoDeSesion: Boolean) =
        mockk<com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase>().also {
            coEvery { it.subir(any()) } returns com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase.Subida(
                com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Retryable, sinRespuesta = false, rechazoDeSesion = rechazoDeSesion,
            )
        }

    @Test
    fun `P1 D2 la venta guardada con 401 y la sesion borrada si gasta intento (Codex r1 1)`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val payment = queuedPayment(reference = "ref-borrada", retryCount = 4).copy(orderRequestJson = "{}")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)

        buildWorker(repo, mockk(), ventaGuardada = ventaGuardadaQueFalla(true), secureStorage = sesiones("refresh-A", null)).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 5, error = any()) }
    }

    @Test
    fun `P1 D2 la venta guardada con 500 y la sesion cambiada si gasta intento`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val payment = queuedPayment(reference = "ref-500", retryCount = 4).copy(orderRequestJson = "{}")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)

        buildWorker(repo, mockk(), ventaGuardada = ventaGuardadaQueFalla(false), secureStorage = sesiones("refresh-A", "refresh-B")).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 5, error = any()) }
    }

    @Test
    fun `P1 D2 la venta guardada de mas de 24 h con el 401 de sesion cambiada vuelve a contar`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val payment = queuedPayment(reference = "ref-vieja", retryCount = 4).copy(
            orderRequestJson = "{}", createdAt = System.currentTimeMillis() - PaymentSyncWorker.VENTANA_SIN_CONTAR_MS - 60_000,
        )
        coEvery { repo.claimBatch(any()) } returns listOf(payment)

        buildWorker(repo, mockk(), ventaGuardada = ventaGuardadaQueFalla(true), secureStorage = sesiones("refresh-A", "refresh-B")).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 5, error = any()) }
    }

    @Test
    fun `P1 D2 la venta rapida no cambia - el 401 cuenta (su caso de uso ya reintenta con la sesion nueva)`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-rapida", retryCount = 4)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(BackendHttpException(401, "Unauthorized"))

        buildWorker(repo, useCase, secureStorage = sesiones("refresh-A", "refresh-B")).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 5, error = any()) }
    }

    @Test
    fun `P1 D2 la venta guardada con pedido tampoco gasta intento por el 401 de sesion cambiada`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val ventaGuardada = mockk<com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase>()
        val payment = queuedPayment(reference = "ref-guardada", retryCount = 9).copy(orderRequestJson = "{}")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { ventaGuardada.subir(any()) } returns com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase.Subida(
            com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Retryable, sinRespuesta = false, rechazoDeSesion = true,
        )

        buildWorker(repo, mockk(), ventaGuardada = ventaGuardada, secureStorage = sesiones("refresh-A", "refresh-B")).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 9, error = any()) }
    }

    @Test
    fun `P1 D2 la venta guardada con 401 y la misma sesion si gasta intento`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val ventaGuardada = mockk<com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase>()
        val payment = queuedPayment(reference = "ref-guardada-401", retryCount = 4).copy(orderRequestJson = "{}")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { ventaGuardada.subir(any()) } returns com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase.Subida(
            com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Retryable, sinRespuesta = false, rechazoDeSesion = true,
        )

        buildWorker(repo, mockk(), ventaGuardada = ventaGuardada, secureStorage = sesiones("refresh-A", "refresh-A")).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 5, error = any()) }
    }

    @Test
    fun `P1 un plazo final con un 500 anterior pegado si gasta intento`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-mixto", retryCount = 2)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        val plazo = java.net.SocketTimeoutException("timeout").apply { addSuppressed(BackendHttpException(500, "boom")) }
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(plazo)

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 3, error = any()) }
    }

    @Test
    fun `P1 un 404 de la orden y el respaldo sin respuesta si gasta intento (Codex r2)`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-404-plazo", orderId = "order-borrada", idempotencyKey = "k-1", retryCount = 3)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returnsMany listOf(
            Result.failure(BackendHttpException(404, "Order not found", errorCode = "ORDER_NOT_FOUND")),
            Result.failure(java.net.SocketTimeoutException("timeout")),
        )

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 2) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 4, error = any()) }
    }

    @Test
    fun `P1 una venta con mas de 24 h sin respuesta vuelve a contar para llegar a revision`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val vieja = queuedPayment(reference = "ref-vieja", retryCount = 9).copy(
            createdAt = System.currentTimeMillis() - PaymentSyncWorker.VENTANA_SIN_CONTAR_MS - 60_000,
        )
        coEvery { repo.claimBatch(any()) } returns listOf(vieja)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(java.net.SocketTimeoutException("timeout"))

        buildWorker(repo, useCase).doWork()

        // Sin esto una venta sin respuesta giraría para siempre y el gerente perdería «Efectivo: ya lo revisé».
        coVerify(exactly = 1) { repo.release(queueId = vieja.queueId, token = any(), retryCount = 10, error = any()) }
    }

    @Test
    fun `una respuesta real del servidor (500) si gasta intento y a los 10 la fila pasa a revision`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-500", retryCount = 9)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(500, "Internal Server Error"))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { repo.release(queueId = payment.queueId, token = any(), retryCount = 10, error = any()) }
    }

    @Test
    fun `P1 la pasada de reconexion revive las ventas FAILED ANTES de reclamar la tanda`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-revivida")
        coEvery { repo.resetAllFailed() } returns 1
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(mockk(relaxed = true))

        buildWorker(repo, useCase, inputData = com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.datosDeReconexion()).doWork()

        io.mockk.coVerifyOrder {
            repo.resetAllFailed()
            repo.claimBatch(any())
        }
        coVerify(exactly = 0) { repo.resetAllFailedIncludingPermanent() }
        coVerify(exactly = 1) { repo.markSynced(payment.queueId, payment.claimToken.orEmpty()) }
    }

    @Test
    fun `una pasada normal no revive las FAILED`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        coEvery { repo.claimBatch(any()) } returns emptyList()

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 0) { repo.resetAllFailed() }
        coVerify(exactly = 0) { repo.resetAllFailedIncludingPermanent() }
    }

    @Test
    fun `si revivir falla la pasada sigue y sube lo pendiente`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-sigue")
        coEvery { repo.resetAllFailed() } throws IllegalStateException("disco lleno")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(mockk(relaxed = true))

        val result = buildWorker(repo, useCase, inputData = com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.datosDeReconexion()).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 1) { repo.markSynced(payment.queueId, payment.claimToken.orEmpty()) }
    }

    // ------------------------------------------------------------------
    // Regresión: los otros desenlaces de syncPayment() (Task 1/3) siguen intactos
    // ------------------------------------------------------------------

    @Test
    fun `un pago exitoso marca sincronizado, sin tocar release`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-3")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.success(mockk(relaxed = true))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { repo.markSynced(payment.queueId, payment.claimToken.orEmpty()) }
        coVerify(exactly = 0) { repo.release(any(), any(), any(), any()) }
    }

    // ── Checkpoint 2 (E5, Codex v3 cambio 4): el 2xx del replay es un VEREDICTO para la libreta ──

    @Test
    fun `E5 con llave el veredicto del 2xx se aplica en la libreta ANTES de marcar sincronizado`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-e5", idempotencyKey = "k-e5",
            processor = com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.ANGELPAY)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        val receipt = com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
            paymentId = "pmt-e5", receiptUrl = "", accessKey = "", amount = java.math.BigDecimal("100.00"), tipAmount = java.math.BigDecimal("5.00"),
            serverStatus = "PENDING", reconciliationKind = "POSSIBLE_SECOND_CAPTURE", winnerPaymentId = "pmt-ganador",
        )
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(receipt)
        val orden = mutableListOf<String>()
        val ledger = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true)
        val veredictos = mutableListOf<com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento>()
        coEvery { ledger.aplicarVeredictoDelServidor(capture(veredictos)) } answers {
            orden += "veredicto"
            Result.success(com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.APLICADO, true, null, true))
        }
        coEvery { repo.markSynced(any(), any()) } answers { orden += "markSynced"; 1 }

        buildWorker(repo, useCase, ledger = ledger).doWork()

        assertThat(orden).containsExactly("veredicto", "markSynced").inOrder()
        val v = veredictos.single()
        assertThat(v.attemptId).isEqualTo("k-e5")
        assertThat(v.venueId).isEqualTo("venue-1")
        assertThat(v.fuente).isEqualTo(com.jaac.avoqado_tpv.features.payment.data.ledger.VeredictoDeIntento.Fuente.REST)
        assertThat(v.outcome).isEqualTo(com.jaac.avoqado_tpv.features.payment.domain.model.VeredictoDelServidor.SECOND_CAPTURE_EVIDENCE)
        assertThat(v.ganadorAcreditado).isEqualTo("pmt-ganador")
        assertThat(v.amountCents).isEqualTo(10000L)
        assertThat(v.tipCents).isEqualTo(500L)
        coVerify(exactly = 0) { repo.release(any(), any(), any(), any()) }
    }

    @Test
    fun `E5 si el veredicto NO queda durable la fila se conserva reintentable con la misma llave y no se marca sincronizada`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-e5b", idempotencyKey = "k-e5b",
            processor = com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.ANGELPAY)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
                paymentId = "pmt-e5b", receiptUrl = "", accessKey = "", amount = java.math.BigDecimal("100.00"), tipAmount = java.math.BigDecimal.ZERO,
                serverStatus = "PENDING", reconciliationKind = "POSSIBLE_REFERENCE_COLLISION",
            ),
        )
        val ledger = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true)
        coEvery { ledger.aplicarVeredictoDelServidor(any()) } returns Result.failure(IllegalStateException("Room cerrado"))

        buildWorker(repo, useCase, ledger = ledger).doWork()

        coVerify(exactly = 0) { repo.markSynced(any(), any()) }
        coVerify(exactly = 1) { repo.release(payment.queueId, payment.claimToken.orEmpty(), payment.retryCount + 1, any()) }
        // El replay siguiente vuelve a registrar por REST (idempotente) — nunca vuelve al SDK: sólo UNA llamada aquí.
        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
    }

    @Test
    fun `E5 un RECHAZO del DAO (datos distintos) no se consume — la fila se conserva reintentable con la misma llave`() = runTest {
        // Codex (código, P1-2): `Result.success(RECHAZADO_*)` no es «veredicto durable» — el DAO no guardó nada.
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-e5c", idempotencyKey = "k-e5c",
            processor = com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.ANGELPAY)
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
                paymentId = "pmt-e5c", receiptUrl = "", accessKey = "", amount = java.math.BigDecimal("100.00"), tipAmount = java.math.BigDecimal.ZERO,
            ),
        )
        for (decision in listOf(
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_DATOS_DISTINTOS,
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_OTRO_PAYMENT,
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.RECHAZADO_PERTENENCIA,
        )) {
            io.mockk.clearMocks(repo, answers = false, recordedCalls = true, verificationMarks = true)
            val ledger = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true)
            coEvery { ledger.aplicarVeredictoDelServidor(any()) } returns Result.success(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(decision, false, null, false),
            )
            buildWorker(repo, useCase, ledger = ledger).doWork()
            coVerify(exactly = 0) { repo.markSynced(any(), any()) }
            coVerify(exactly = 1) { repo.release(payment.queueId, payment.claimToken.orEmpty(), payment.retryCount + 1, any()) }
        }
    }

    @Test
    fun `E5 una fila FUERA del checkpoint (Blumon, devolucion, heredada) sigue marcando sincronizado como antes`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-e5d", idempotencyKey = "k-e5d")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
                paymentId = "pmt-e5d", receiptUrl = "", accessKey = "", amount = java.math.BigDecimal("100.00"), tipAmount = java.math.BigDecimal.ZERO,
            ),
        )
        val ledger = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true)
        coEvery { ledger.aplicarVeredictoDelServidor(any()) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.FUERA_DE_ALCANCE, false, null, false,
            ),
        )
        buildWorker(repo, useCase, ledger = ledger).doWork()
        coVerify(exactly = 1) { repo.markSynced(payment.queueId, any()) }
        coVerify(exactly = 0) { repo.release(any(), any(), any(), any()) }
    }

    @Test
    fun `E5 una cola anterior a la libreta (sin fila para la llave) sigue marcando sincronizado`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-e5c", idempotencyKey = "k-e5c")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
                paymentId = "pmt-e5c", receiptUrl = "", accessKey = "", amount = java.math.BigDecimal("50.00"), tipAmount = java.math.BigDecimal.ZERO,
            ),
        )
        buildWorker(repo, useCase).doWork() // libreta por defecto: SIN_FILA
        coVerify(exactly = 1) { repo.markSynced(payment.queueId, payment.claimToken.orEmpty()) }
        coVerify(exactly = 0) { repo.release(any(), any(), any(), any()) }
    }

    @Test
    fun `409 del backend se REINTENTA — jamas se marca sincronizado`() = runTest {
        // Semántica nueva (mismo fix que android 73b7f40 / ios d336599): un 409 NO
        // afirma que el cobro quedó registrado — el reintento idempotente real responde
        // 200 con el pago existente, nunca 409. Cerrarlo como SUCCESS dejaba de
        // reintentar una venta quizá no registrada (la fila se borraba a los 7 días).
        // Ahora: release() de vuelta a PENDING, jamás markSynced(). NO revertir.
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-4")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(409, "Duplicate payment"))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 0) { repo.markSynced(any(), any()) }
        coVerify(exactly = 1) { repo.release(payment.queueId, payment.claimToken.orEmpty(), any(), any()) }
    }

    @Test
    fun `un 4xx permanente marca FAILED permanente de una, no se reintenta`() = runTest {
        // F-10: el branch SyncOutcome.Permanent ya NO pasa por release() (que dejaba la
        // fila resucitable por resetAllFailed en cada reconexión) — va directo a
        // markPermanentlyFailed(), que la deja FAILED con permanent=true para siempre.
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-5")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(404, "Order not found"))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) {
            // Minor (fix round 1): pin the token like the success sibling above pins it
            // for markSynced() — `token = any()` would stay green even if a future edit
            // passed the WRONG token. Production's CAS would then silently miss (0 rows
            // affected, just a Timber.w), the row would stay SYNCING, get stale-reclaimed,
            // hit the same 4xx again, and repeat every 15 minutes — the exact loop F-9
            // removed, now silent instead of loud.
            repo.markPermanentlyFailed(
                queueId = payment.queueId,
                token = payment.claimToken.orEmpty(),
                error = any(),
            )
        }
        coVerify(exactly = 0) { repo.release(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repo.markSynced(any(), any()) }
    }

    // ------------------------------------------------------------------
    // D7 (12-nov, N86): al volver el WiFi, WorkManager arrancó el worker, éste reclamó las
    // ventas guardadas y la red «validada» parpadeó: WorkManager lo detuvo a media tanda. La
    // cancelación dejaba las filas en SYNCING con su candado, y nadie las tocaba hasta que
    // vencía STALE_CLAIM_MS (15 min): «1/2 pagos pendientes» y «Reintentar» sin efecto.
    // ------------------------------------------------------------------

    @Test
    fun `P1 un worker detenido a media tanda suelta lo que no termino, sin contar intento (D7)`() = runTest {
        // Repositorio REAL: su release() corre en withContext(Dispatchers.IO), que en una
        // corrutina ya cancelada se niega a correr. Sólo así la prueba exige NonCancellable.
        val dao = mockk<PendingPaymentDao>(relaxed = true)
        val repo = PaymentQueueRepositoryImpl(dao)
        val useCase = mockk<RecordPaymentUseCase>()
        val hecha = pendingEntity(reference = "ref-a", id = 101L)
        val enVuelo = pendingEntity(reference = "ref-b", id = 102L).copy(retryCount = 3)
        val sinEmpezar = pendingEntity(reference = "ref-c", id = 103L)
        coEvery { dao.claimBatch(any(), any(), any(), any()) } returns listOf(hecha, enVuelo, sinEmpezar)
        coEvery { dao.markSynced(hecha.id, any()) } returns 1
        val envioColgado = CompletableDeferred<Unit>()
        var envios = 0
        coEvery { useCase(any(), any(), any(), any(), true) } coAnswers {
            if (++envios == 1) {
                Result.success(mockk(relaxed = true))
            } else {
                envioColgado.complete(Unit)
                awaitCancellation()
            }
        }

        val worker = buildWorker(repo, useCase)
        val corrida = launch { worker.doWork() }
        envioColgado.await()
        corrida.cancel(CancellationException("WorkManager detuvo el worker: la red dejó de estar validada"))
        corrida.join()

        assertThat(corrida.isCancelled).isTrue()
        coVerify(exactly = 2) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 0) { dao.release(hecha.id, any(), any(), any()) }
        coVerify(exactly = 1) { dao.release(enVuelo.id, "claim-token-batch", 3, any()) }
        coVerify(exactly = 1) { dao.release(sinEmpezar.id, "claim-token-batch", 0, any()) }
    }

    @Test
    fun `P1 una cancelacion justo al reclamar no pierde la lista y suelta toda la tanda (D7, Codex r1)`() = runTest {
        // Room ya confirmó el reclamo y la cancelación llega antes de que claimBatch() regrese:
        // un withContext cancelable tiraría la lista y las filas quedarían SYNCING 15 min.
        val dao = mockk<PendingPaymentDao>(relaxed = true)
        val repo = PaymentQueueRepositoryImpl(dao)
        val useCase = mockk<RecordPaymentUseCase>()
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(mockk(relaxed = true))
        val a = pendingEntity(reference = "ref-a", id = 201L)
        val b = pendingEntity(reference = "ref-b", id = 202L).copy(retryCount = 1)
        var corrida: kotlinx.coroutines.Job? = null
        coEvery { dao.claimBatch(any(), any(), any(), any()) } coAnswers {
            corrida!!.cancel(CancellationException("WorkManager detuvo el worker al reclamar"))
            listOf(a, b)
        }

        val worker = buildWorker(repo, useCase)
        val job = launch { worker.doWork() } // el TestDispatcher no lo corre antes de la asignación
        corrida = job
        job.join()

        assertThat(job.isCancelled).isTrue()
        coVerify(exactly = 0) { dao.markSynced(any(), any()) }
        coVerify(exactly = 1) { dao.release(a.id, "claim-token-batch", 0, any()) }
        coVerify(exactly = 1) { dao.release(b.id, "claim-token-batch", 1, any()) }
    }

    @Test
    fun `una excepcion que tumba el worker suelta la tanda y cuenta el intento solo de la fila en curso (D7)`() = runTest {
        // Un error que escapa de syncPayment (aquí, la libreta revienta en vez de devolver
        // Result.failure) cae al catch genérico de doWork(): antes dejaba la tanda reclamada.
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val enCurso = queuedPayment(reference = "ref-1", queueId = 1L, retryCount = 2, idempotencyKey = "k-1")
        val siguiente = queuedPayment(reference = "ref-2", queueId = 2L, retryCount = 5, idempotencyKey = "k-2")
        coEvery { repo.claimBatch(any()) } returns listOf(enCurso, siguiente)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(mockk(relaxed = true))
        val ledger = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true)
        coEvery { ledger.aplicarVeredictoDelServidor(any()) } throws IllegalStateException("libreta rota")

        val result = buildWorker(repo, useCase, ledger = ledger).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.retry())
        coVerify(exactly = 1) { repo.release(1L, "claim-token-1", 3, any()) }
        coVerify(exactly = 1) { repo.release(2L, "claim-token-1", 5, any()) }
        coVerify(exactly = 0) { repo.markSynced(any(), any()) }
    }

    @Test
    fun `un release() que lanza en el pago del medio NO aborta el resto de la tanda ya reclamada`() = runTest {
        // Regresión para Important 1 (fix round 1): antes de este fix, release() era el
        // único write de PaymentQueueRepositoryImpl sin try/catch. Un throw ahí (disco
        // lleno, DB cerrada durante teardown) escapaba de releaseClaim -> syncPayment ->
        // el for (payment in batch) de doWork() -> el catch genérico -> Result.retry(),
        // abandonando el resto de una tanda YA reclamada (pagos ya cobrados) en SYNCING
        // hasta que venciera STALE_CLAIM_MS (15 min).
        //
        // 🔴 Usa el PaymentQueueRepositoryImpl REAL (no un mock de la interfaz) porque el
        // fix vive AHÍ, no en el worker: PaymentSyncWorker.releaseClaim() sigue sin try/catch
        // propio — confía en que la implementación jamás lanza (devuelve 0). Mockear
        // PaymentQueueRepository directamente para que lance saltaría el propio fix y
        // probaría una capa distinta (el worker nunca se blindó contra ESO, y no es lo que
        // cambió esta ronda). El DAO sí se mockea — es la frontera real donde un
        // SQLiteFullException ocurriría.
        val dao = mockk<PendingPaymentDao>(relaxed = true)
        val repo = PaymentQueueRepositoryImpl(dao)
        val useCase = mockk<RecordPaymentUseCase>()

        val entity1 = pendingEntity(reference = "ref-a", id = 101L)
        val entity2 = pendingEntity(reference = "ref-b", id = 102L)
        val entity3 = pendingEntity(reference = "ref-c", id = 103L)
        coEvery { dao.claimBatch(any(), any(), any(), any()) } returns listOf(entity1, entity2, entity3)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(IOException("red caida"))
        // Solo el release() del pago DEL MEDIO revienta a nivel DAO — entity1/entity3 usan
        // el comportamiento relajado normal (devuelven 0, no lanzan).
        coEvery {
            dao.release(entity2.id, token = any(), retryCount = any(), error = any())
        } throws RuntimeException("disco lleno")

        val worker = buildWorker(repo, useCase)
        val result = worker.doWork()

        // Los TRES pagos se intentaron: el throw de uno (atrapado dentro de
        // PaymentQueueRepositoryImpl.release(), ahora con try/catch) no detuvo el loop.
        coVerify(exactly = 3) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { dao.release(entity1.id, token = any(), retryCount = any(), error = any()) }
        coVerify(exactly = 1) { dao.release(entity2.id, token = any(), retryCount = any(), error = any()) }
        coVerify(exactly = 1) { dao.release(entity3.id, token = any(), retryCount = any(), error = any()) }
        // El worker sigue sin explotar hacia afuera pese al throw interno.
        assertThat(result).isEqualTo(ListenableWorker.Result.success())
    }

    @Test
    fun `un release() que lanza CancellationException se repropaga y NO sigue con el resto de la tanda`() = runTest {
        // Regresión para Fix round 2: el catch (e: Exception) que Fix round 1 agregó a
        // release() TAMBIÉN atrapaba CancellationException — en Kotlin es un
        // RuntimeException/Exception — devolviendo 0 en vez de repropagar. Antes de round 1,
        // release() no tenía catch alguno, así que la cancelación llegaba intacta al
        // catch (e: CancellationException) { throw e } de doWork(). El invariante: un worker
        // cancelado DEBE dejar la fila reclamada para el barrido de stale-claim y NUNCA seguir
        // escribiendo/iterando sobre el resto de la tanda.
        //
        // Igual que el test anterior: PaymentQueueRepositoryImpl REAL sobre un DAO mockeado,
        // para ejercer el catch real (no el del worker, que no tiene uno propio aquí).
        val dao = mockk<PendingPaymentDao>(relaxed = true)
        val repo = PaymentQueueRepositoryImpl(dao)
        val useCase = mockk<RecordPaymentUseCase>()

        val entity1 = pendingEntity(reference = "ref-x", id = 201L)
        val entity2 = pendingEntity(reference = "ref-y", id = 202L)
        coEvery { dao.claimBatch(any(), any(), any(), any()) } returns listOf(entity1, entity2)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.failure(IOException("red caida"))
        // El release() del PRIMER pago se cancela — nunca debería llegar al segundo.
        coEvery {
            dao.release(entity1.id, token = any(), retryCount = any(), error = any())
        } throws CancellationException("worker cancelado")

        val worker = buildWorker(repo, useCase)

        var propagated = false
        try {
            worker.doWork()
        } catch (e: CancellationException) {
            propagated = true
        }

        // No un Result.success()/retry() silencioso: la cancelación se repropagó de verdad.
        assertThat(propagated).isTrue()
        // NO siguió con el segundo pago de la tanda — el throw cortó el for loop de doWork()
        // en seco, antes de llegar a entity2.
        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 0) {
            dao.release(entity2.id, token = any(), retryCount = any(), error = any())
        }
    }

    // ------------------------------------------------------------------
    // El banner debe enterarse cuando el worker termina (bug real 2026-08-07)
    // ------------------------------------------------------------------

    /**
     * Bug real: los 2 pagos atorados sincronizaron (success=2) pero el banner
     * siguio diciendo "2 pagos pendientes" hasta reiniciar la app. El contador
     * (PaymentQueueStateManager) es un StateFlow de push manual: el boton de
     * reintentar lo refresca al RESETEAR, pero nadie lo refrescaba cuando el
     * worker TERMINABA. El worker debe empujar los conteos reales al acabar.
     */
    @Test
    fun `al terminar la tanda el worker refresca los conteos del banner`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val stateManager = PaymentQueueStateManager()
        // Estado viejo sembrado: el banner cree que hay 2 pendientes.
        stateManager.refreshPaymentCounts(pendingCount = 2, failedCount = 0)

        val payment = queuedPayment(reference = "ref-sync-ok")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(mockk(relaxed = true))
        // Tras sincronizar, la verdad en Room es 0 pendientes / 0 fallidos.
        coEvery { repo.getPendingCount() } returns 0
        coEvery { repo.getFailedCount() } returns 0

        buildWorker(repo, useCase, stateManager).doWork()

        // Sin el fix, el estado se queda en el 2 sembrado y el banner miente.
        assertThat(stateManager.queueState.value.pendingCount).isEqualTo(0)
        assertThat(stateManager.queueState.value.failedCount).isEqualTo(0)
        assertThat(stateManager.queueState.value.hasAnyPayments).isFalse()
    }

    /** Un fallo al CONTAR jamas debe tirar el worker: los pagos ya se procesaron. */
    @Test
    fun `si contar falla el worker igual termina en success`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-count-boom")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns Result.success(mockk(relaxed = true))
        coEvery { repo.getPendingCount() } throws IllegalStateException("db cerrada")

        val result = buildWorker(repo, useCase).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Construye el worker directo (bypass de Hilt) con los dobles de prueba dados. */
    /** La libreta por defecto NO tiene fila para la llave (cola anterior a la libreta): el veredicto es no-op. */
    private fun libretaSinFila() = mockk<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger>(relaxed = true).also {
        coEvery { it.aplicarVeredictoDelServidor(any()) } returns Result.success(
            com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto(
                com.jaac.avoqado_tpv.features.payment.data.ledger.ResultadoDelVeredicto.Decision.SIN_FILA, false, null, false,
            ),
        )
    }

    private fun buildWorker(
        repo: PaymentQueueRepository,
        useCase: RecordPaymentUseCase,
        stateManager: PaymentQueueStateManager = PaymentQueueStateManager(),
        refundRepo: com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository =
            mockk<com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository>(relaxed = true).also {
                coEvery { it.claimBatch(any()) } returns emptyList()
            },
        ledger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger = libretaSinFila(),
        ventaGuardada: com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase = mockk(),
        inputData: androidx.work.Data = androidx.work.Data.EMPTY,
        secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage? = null,
    ): PaymentSyncWorker {
        val context = mockk<Context>(relaxed = true)
        return TestListenableWorkerBuilder<PaymentSyncWorker>(context)
            .setInputData(inputData)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = PaymentSyncWorker(appContext, workerParameters, repo, useCase, stateManager, refundRepo, ledger, ventaGuardada, tableSyncCoordinator = com.jaac.avoqado_tpv.features.shift.data.emptyTableReplayFixture(), secureStorage = secureStorage)
            })
            .build()
    }

    // No hay helper de prueba compartido para QueuedPayment en el módulo (Task 2 lo
    // define private dentro de PendingPaymentEnqueueTest) — se redefine aquí con el
    // mismo patrón de valores mínimos válidos.
    private fun queuedPayment(
        reference: String,
        retryCount: Int = 0,
        queueId: Long = 1L,
        orderId: String? = null,
        processor: com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType =
            com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.BLUMON,
        idempotencyKey: String? = null,
        serialNumbers: List<String> = emptyList(),
        isPortabilidad: Boolean = false,
        shiftId: String? = null,
    ): QueuedPayment = QueuedPayment(
        queueId = queueId,
        orderId = orderId,
        processor = processor,
        idempotencyKey = idempotencyKey,
        serialNumbers = serialNumbers,
        isPortabilidad = isPortabilidad,
        shiftId = shiftId,
        referenceNumber = reference,
        venueId = "venue-1",
        staffId = "staff-1",
        amount = BigDecimal("100.00"),
        tip = BigDecimal("10.00"),
        rating = null,
        merchantAccountId = "merchant-1",
        blumonSerialNumber = "2841548417",
        maskedPan = "411111******1111",
        cardBrand = "VISA",
        entryMode = "CHIP",
        isInternational = false,
        authorizationNumber = "502511",
        createdAt = System.currentTimeMillis(),
        retryCount = retryCount,
        claimToken = "claim-token-1", // filas de claimBatch() siempre traen token
    )

    // Entity-level gemelo de queuedPayment(), para el test que pasa por el
    // PaymentQueueRepositoryImpl REAL (mismo patrón de valores mínimos que
    // PendingPaymentEnqueueTest.kt's entity()). syncStatus=SYNCING + claimToken puesto
    // porque así se ve una fila recién reclamada por claimBatch() en producción.
    private fun pendingEntity(
        reference: String,
        id: Long,
    ): PendingPaymentEntity = PendingPaymentEntity(
        id = id,
        referenceNumber = reference,
        venueId = "venue-1",
        staffId = "staff-1",
        amount = "100.00",
        tip = "10.00",
        rating = null,
        merchantAccountId = "merchant-1",
        blumonSerialNumber = "2841548417",
        maskedPan = "411111******1111",
        cardBrand = "VISA",
        entryMode = "CHIP",
        isInternational = false,
        authorizationNumber = "502511",
        createdAt = System.currentTimeMillis(),
        syncStatus = PendingPaymentEntity.SYNC_STATUS_SYNCING,
        claimToken = "claim-token-batch",
    )

    // ------------------------------------------------------------------
    // Una orden que ya no existe NO mata el cobro (auditoría Codex P2, 2026-09-07).
    //
    // Desde que una fila Blumon con `orderId` se reproduce como OrderPayment, un 404 de la
    // orden (borrada, migrada, de otro venue) la marcaba PERMANENTE: el cobro —incluso uno
    // de TARJETA ya capturada— se quedaba sin `Payment`. Antes ese dinero se registraba
    // como venta rápida, y eso es lo que hay que conservar.
    // ------------------------------------------------------------------

    @Test
    fun `un 404 de la orden al reproducir cae a venta rapida con la misma llave y referencia`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-404", orderId = "order-borrada", idempotencyKey = "k-404")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)

        val contextos = mutableListOf<com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext>()
        val referencias = mutableListOf<String>()
        coEvery { useCase(capture(contextos), any(), any(), capture(referencias), true) } returnsMany listOf(
            Result.failure(BackendHttpException(404, "Order not found", errorCode = "ORDER_NOT_FOUND")),
            Result.success(
                com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
                    paymentId = "pay-1", receiptUrl = "https://r/pay-1", accessKey = "k",
                    amount = BigDecimal("100.00"), tipAmount = BigDecimal("10.00"),
                ),
            ),
        )

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 2) { useCase(any(), any(), any(), any(), true) }
        assertThat(contextos[0]).isInstanceOf(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.OrderPayment::class.java
        )
        assertThat(contextos[1]).isInstanceOf(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.FastPayment::class.java
        )
        // La MISMA llave y la MISMA referencia: sin eso, el segundo intento sería un cobro nuevo.
        assertThat(contextos[1].idempotencyKey).isEqualTo("k-404")
        assertThat(referencias[0]).isEqualTo("ref-404")
        assertThat(referencias[1]).isEqualTo("ref-404")
        // La fila se cierra bien, no como fallo permanente.
        coVerify(exactly = 1) { repo.markSynced(queueId = payment.queueId, token = any()) }
        coVerify(exactly = 0) { repo.markPermanentlyFailed(any(), any(), any()) }
    }

    @Test
    fun `si la venta rapida tambien falla con 404, la fila SI queda permanente (un solo reintento)`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-404b", orderId = "order-borrada")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(404, "Order not found", errorCode = "ORDER_NOT_FOUND"))

        buildWorker(repo, useCase).doWork()

        // Exactamente DOS: el de orden y UN reintento como venta rápida. Nunca un bucle.
        coVerify(exactly = 2) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { repo.markPermanentlyFailed(queueId = payment.queueId, token = any(), error = any()) }
    }

    // 🔴 P1 nuevo de la 2ª auditoría de Codex (2026-09-07): el respaldo a venta rápida sólo
    // procede cuando el SERVIDOR dijo que la orden no existe. El mismo endpoint contesta 404
    // con «Venue or Order not found» a un venue equivocado o a una ruta caída — reproducir ESO
    // como venta suelta deja la orden VIVA sin cobro y otra terminal la vuelve a cobrar.
    @Test
    fun `P1 un 404 SIN codigo no cae a venta rapida - la fila queda permanente en un solo intento`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-404-venue", orderId = "order-viva")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(404, "Venue or Order not found"))

        buildWorker(repo, useCase).doWork()

        // UN solo intento: nunca se reintentó como venta rápida sobre una orden que quizá sigue viva.
        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { repo.markPermanentlyFailed(queueId = payment.queueId, token = any(), error = any()) }
    }

    // 🔴 El código es el REAL del servidor, no uno inventado: ante una orden que SÍ existe pero
    // pertenece a otra sucursal, `recordOrderPayment` contesta 404 con `ORDER_NOT_IN_VENUE`
    // (`ORDER_NOT_FOUND` queda para la orden que no existe en ninguna parte). Probar con un
    // `VENUE_NOT_FOUND` que este endpoint nunca manda dejaba la prueba en verde por un caso
    // imposible — y el caso real, el único que deja una orden VIVA sin cobro, sin guardia.
    @Test
    fun `P1 un 404 con ORDER_NOT_IN_VENUE (orden viva en otra sucursal) tampoco cae a venta rapida`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-404-otro", orderId = "order-viva")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(
                BackendHttpException(404, "La orden pertenece a otra sucursal", errorCode = "ORDER_NOT_IN_VENUE"),
            )

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { repo.markPermanentlyFailed(queueId = payment.queueId, token = any(), error = any()) }
    }

    // 🔴 El respaldo a venta rápida NO puede perder la prueba de venta. En el módulo genérico
    // de inventario serializado (PlayTelecom es hoy quien lo usa), la `SaleVerification` nace
    // en el servidor porque el cuerpo del cobro trae `serialNumbers` — casi siempre sobre una
    // venta de $0. Si el respaldo viaja sin ellos, el dinero se registra y la venta queda «sin
    // SIM»: la que Walmart no paga. Nada de esto mira nombres de cliente: son datos del contexto.
    @Test
    fun `P1 el respaldo a venta rapida conserva los seriales y la portabilidad`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(
            reference = "ref-404-sim",
            orderId = "order-borrada",
            idempotencyKey = "k-sim",
            serialNumbers = listOf("8952140064479453293F"),
            isPortabilidad = true,
            shiftId = "shift-1",
        )
        coEvery { repo.claimBatch(any()) } returns listOf(payment)

        val contextos = mutableListOf<com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext>()
        coEvery { useCase(capture(contextos), any(), any(), any(), true) } returnsMany listOf(
            Result.failure(BackendHttpException(404, "Order not found", errorCode = "ORDER_NOT_FOUND")),
            Result.success(
                com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt(
                    paymentId = "pay-sim", receiptUrl = "https://r/pay-sim", accessKey = "k",
                    amount = BigDecimal("100.00"), tipAmount = BigDecimal("10.00"),
                ),
            ),
        )

        buildWorker(repo, useCase).doWork()

        val respaldo = contextos[1] as com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.FastPayment
        assertThat(respaldo.serialNumbers).containsExactly("8952140064479453293F")
        assertThat(respaldo.isPortabilidad).isTrue()
        assertThat(respaldo.shiftId).isEqualTo("shift-1")
    }

    @Test
    fun `un 400 de una fila de ORDEN sigue siendo permanente - no se reintenta como venta rapida`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(reference = "ref-400", orderId = "order-9")
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(400, "payload mal formado"))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { repo.markPermanentlyFailed(queueId = payment.queueId, token = any(), error = any()) }
    }

    @Test
    fun `una fila ANGELPAY con 404 NUNCA cae a venta rapida - su replay de orden no cambia`() = runTest {
        val repo = mockk<PaymentQueueRepository>(relaxed = true)
        val useCase = mockk<RecordPaymentUseCase>()
        val payment = queuedPayment(
            reference = "ref-ap-404",
            orderId = "order-9",
            processor = com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType.ANGELPAY,
        )
        coEvery { repo.claimBatch(any()) } returns listOf(payment)
        // Con el código puesto: lo que la frena es el PROCESADOR, no que falte el código.
        coEvery { useCase(any(), any(), any(), any(), true) } returns
            Result.failure(BackendHttpException(404, "Order not found", errorCode = "ORDER_NOT_FOUND"))

        buildWorker(repo, useCase).doWork()

        coVerify(exactly = 1) { useCase(any(), any(), any(), any(), true) }
        coVerify(exactly = 1) { repo.markPermanentlyFailed(queueId = payment.queueId, token = any(), error = any()) }
    }
}
