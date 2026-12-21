package com.jaac.avoqado_tpv.core.data.workers

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.util.PaymentQueueStateManager
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payment.domain.usecase.SubirVentaGuardadaUseCase
import com.jaac.avoqado_tpv.features.verification.data.ProofOfSaleQueueRepository
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** La misma corrida drena pagos → reembolsos → fotos de comprobante, y la cola de fotos nunca tumba al worker. */
class PaymentSyncWorkerProofOfSaleTest {
    private val payments = mockk<PaymentQueueRepository>(relaxed = true).also { coEvery { it.claimBatch(any()) } returns emptyList() }
    private val soloVentas = androidx.work.Data.Builder().putBoolean(PaymentSyncScheduler.SOLO_VENTAS, true).build()
    private val refunds = mockk<RefundQueueRepository>(relaxed = true).also { coEvery { it.claimBatch(any()) } returns emptyList() }
    private val proofs = mockk<ProofOfSaleQueueRepository>(relaxed = true)
    private val subir = mockk<SubirVentaGuardadaUseCase>()
    // Real con colaboradores falsos y sin tienda (no hace nada, devuelve 0): un mock relaxed truena en los argumentos por defecto.
    private val shifts = io.mockk.spyk(
        com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository(
            mockk(relaxed = true), mockk(relaxed = true), mockk { every { getVenueId() } returns null }, mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
        ),
    )

    @Test fun `el worker drena pagos, luego reembolsos y al final las fotos`() = runTest {
        buildWorker().doWork()

        coVerifyOrder {
            payments.claimBatch(any())
            refunds.claimBatch(any())
            proofs.drain(any())
        }
    }

    @Test fun `las fotos van despues de los cierres de caja locales`() = runTest {
        buildWorker().doWork()

        coVerifyOrder {
            shifts.sincronizarCierresLocales(any())
            proofs.drain(any())
        }
    }

    // hz:1c2e2347:D6 (Codex r3–r7 y Astra r6): la pasada que pide el aviso de conexión tras un corte de caja manda aperturas, el
    // efectivo de Mesas y cierres, y nunca reclama ventas ni devoluciones: no le cuenta un intento a ninguna.
    @Test fun `D6 la pasada solo de caja manda aperturas y cierres y nunca reclama ventas ni devoluciones`() = runTest {
        val soloCaja = androidx.work.Data.Builder().putBoolean(PaymentSyncScheduler.SOLO_CAJA, true).build()

        assertThat(buildWorker(soloCaja).doWork()).isEqualTo(ListenableWorker.Result.success())

        coVerifyOrder {
            shifts.sincronizarAperturasLocales(any())
            shifts.sincronizarCierresLocales(any())
        }
        io.mockk.coVerify(exactly = 0) { payments.claimBatch(any()) }
        io.mockk.coVerify(exactly = 0) { refunds.claimBatch(any()) }
        io.mockk.coVerify(exactly = 0) { proofs.drain(any()) }
    }

    // Codex r8 #2: si la pasada de caja avanzó y quedan cajas (la apertura B esperaba el cierre A), pide otra de caja; si no, no.
    @Test fun `D6 la pasada solo de caja sigue con otra si avanzo y quedan cajas`() = runTest {
        val soloCaja = androidx.work.Data.Builder().putBoolean(PaymentSyncScheduler.SOLO_CAJA, true).build()
        mockkObject(PaymentSyncScheduler)
        try {
            every { PaymentSyncScheduler.encolarPasadaDeCaja(any()) } returns Unit
            coEvery { shifts.sincronizarCierresLocales(any()) } returns 1
            coEvery { shifts.haySesionesPorReproducir() } returns true
            buildWorker(soloCaja).doWork()
            verify(exactly = 1) { PaymentSyncScheduler.encolarPasadaDeCaja(any()) }

            coEvery { shifts.haySesionesPorReproducir() } returns false
            buildWorker(soloCaja).doWork()
            verify(exactly = 1) { PaymentSyncScheduler.encolarPasadaDeCaja(any()) }
        } finally {
            unmockkObject(PaymentSyncScheduler)
        }
    }

    // hz:ee73fffa:D1: la pasada que pide el aviso de conexión por una venta que ya puede subir no reenvía devoluciones, fotos ni aperturas,
    // tampoco al terminar (Codex r1 #5), y sólo mira los cierres si tomó una venta.
    @Test fun `la pasada solo de ventas sin ninguna que tomar no toca nada mas`() = runTest {
        assertThat(buildWorker(soloVentas).doWork()).isEqualTo(ListenableWorker.Result.success())

        io.mockk.coVerify(exactly = 1) { payments.claimBatch(any()) }
        io.mockk.coVerify(exactly = 0) { shifts.sincronizarAperturasLocales(any()) }
        io.mockk.coVerify(exactly = 0) { shifts.sincronizarCierresLocales(any()) }
        io.mockk.coVerify(exactly = 0) { refunds.claimBatch(any()) }
        io.mockk.coVerify(exactly = 0) { proofs.drain(any()) }
    }

    // Codex r2 #2: la venta que el gerente ya revisó y vuelve a fallar deja de detener el cierre; esta pasada es la que lo manda.
    @Test fun `la pasada solo de ventas mira los cierres aunque ninguna venta suba`() = runTest {
        val venta = mockk<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment>(relaxed = true)
        coEvery { payments.claimBatch(any()) } returns listOf(venta)

        buildWorker(soloVentas).doWork()

        io.mockk.coVerify(exactly = 1) { shifts.sincronizarCierresLocales(any()) }
        io.mockk.coVerify(exactly = 0) { refunds.claimBatch(any()) }
    }

    // Codex r3 #1: subieron las ventas de la caja A pero su cierre recibió un 503; la caja B la espera. Se pide otra, sólo de caja.
    @Test fun `la pasada solo de ventas pide la de caja si subio una venta y quedan cajas`() = runTest {
        mockkObject(PaymentSyncScheduler)
        try {
            every { PaymentSyncScheduler.encolarPasadaDeCaja(any()) } returns Unit
            coEvery { payments.claimBatch(any()) } returns listOf(mockk(relaxed = true) { every { orderRequestJson } returns "{}" })
            coEvery { payments.markSynced(any(), any()) } returns 1
            coEvery { subir.subir(any()) } returns SubirVentaGuardadaUseCase.Subida(
                com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome.Synced, sinRespuesta = false,
            )
            coEvery { shifts.haySesionesPorReproducir() } returns true
            buildWorker(soloVentas).doWork()
            verify(exactly = 1) { PaymentSyncScheduler.encolarPasadaDeCaja(any()) }
        } finally {
            unmockkObject(PaymentSyncScheduler)
        }
    }

    @Test fun `si la cola de fotos revienta el worker no se cae`() = runTest {
        coEvery { proofs.drain(any()) } throws IllegalStateException("db cerrada")

        assertThat(buildWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
    }

    @Test fun `si quedan fotos por subir el worker encadena otra pasada, y si no, no`() = runTest {
        mockkObject(PaymentSyncScheduler)
        try {
            every { PaymentSyncScheduler.continuarDespuesDeEstaPasada(any()) } returns Unit
            coEvery { proofs.drain(any()) } returns true
            buildWorker().doWork()
            verify(exactly = 1) { PaymentSyncScheduler.continuarDespuesDeEstaPasada(any()) }

            coEvery { proofs.drain(any()) } returns false
            buildWorker().doWork()
            verify(exactly = 1) { PaymentSyncScheduler.continuarDespuesDeEstaPasada(any()) }
        } finally {
            unmockkObject(PaymentSyncScheduler)
        }
    }

    private fun buildWorker(inputData: androidx.work.Data = androidx.work.Data.EMPTY): PaymentSyncWorker =
        TestListenableWorkerBuilder<PaymentSyncWorker>(mockk<Context>(relaxed = true))
            .setInputData(inputData)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    PaymentSyncWorker(
                        appContext, workerParameters, payments, mockk(), PaymentQueueStateManager(), refunds,
                        mockk<PaymentAttemptLedger>(relaxed = true), subir,
                        tableSyncCoordinator = com.jaac.avoqado_tpv.features.shift.data.emptyTableReplayFixture(),
                        proofOfSaleQueueRepository = proofs,
                        shiftRepository = shifts,
                    )
            })
            .build()
}
