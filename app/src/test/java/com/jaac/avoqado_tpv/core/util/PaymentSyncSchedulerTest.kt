package com.jaac.avoqado_tpv.core.util

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.mockk
import io.mockk.verify
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PaymentSyncSchedulerTest {

    @Test
    fun `runNow encola trabajo UNICO con politica KEEP`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager

        PaymentSyncScheduler.runNow(context)

        // KEEP y no REPLACE: si ya hay uno corriendo queremos que TERMINE,
        // no reiniciarlo a media tanda.
        verify {
            workManager.enqueueUniqueWork(
                PaymentSyncScheduler.IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                any<OneTimeWorkRequest>(),
            )
        }
    }

    // hz:1c2e2347:D6 (Codex r2): la caja que queda pendiente tras un corte corto se reintenta sola, sin esperar el periódico.
    @Test
    fun `reintento de la caja - el primero no pisa uno en curso, los siguientes van detras y paran al tercero`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager
        val pedidas = mutableListOf<OneTimeWorkRequest>()

        PaymentSyncScheduler.reintentarLaCajaMasTarde(context, 0)
        PaymentSyncScheduler.reintentarLaCajaMasTarde(context, 1)
        PaymentSyncScheduler.reintentarLaCajaMasTarde(context, 2)
        PaymentSyncScheduler.reintentarLaCajaMasTarde(context, 3)

        verify(exactly = 1) { workManager.enqueueUniqueWork(PaymentSyncScheduler.REINTENTO_DE_CAJA, ExistingWorkPolicy.KEEP, capture(pedidas)) }
        verify(exactly = 2) { workManager.enqueueUniqueWork(PaymentSyncScheduler.REINTENTO_DE_CAJA, ExistingWorkPolicy.APPEND_OR_REPLACE, capture(pedidas)) }
        // 30 s, 1 min y 2 min; cada uno lleva el número del siguiente intento.
        assertThat(pedidas.map { it.workSpec.initialDelay }).containsExactly(30_000L, 60_000L, 120_000L).inOrder()
        assertThat(pedidas.map { it.workSpec.input.getInt(PaymentSyncScheduler.INTENTO_DE_CAJA, -1) }).containsExactly(1, 2, 3).inOrder()
        assertThat(pedidas.all { it.workSpec.constraints.requiredNetworkType == androidx.work.NetworkType.CONNECTED }).isTrue()
    }
}
