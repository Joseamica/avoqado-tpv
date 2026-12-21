package com.jaac.avoqado_tpv.core.util

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.mockk
import io.mockk.verify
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

    // hz:1c2e2347:D6: la subida que falló sin respuesta pide UNA pasada en la siguiente respuesta del SERVIDOR al aviso de conexión,
    // detrás de la que esté corriendo (APPEND, como la reconexión; el KEEP de runNow la perdería). Sin anotación, nada.
    @Test
    fun `subida sin respuesta - la siguiente respuesta del servidor pide una sola pasada detras de la que corra`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager
        PaymentSyncScheduler.tomarSubidaSinRespuesta()

        PaymentSyncScheduler.alResponderElServidor(context)
        verify(exactly = 0) { workManager.enqueueUniqueWork(any<String>(), any(), any<OneTimeWorkRequest>()) }

        PaymentSyncScheduler.anotarSubidaSinRespuesta()
        PaymentSyncScheduler.anotarSubidaSinRespuesta()
        PaymentSyncScheduler.alResponderElServidor(context)
        PaymentSyncScheduler.alResponderElServidor(context)
        verify(exactly = 1) {
            workManager.enqueueUniqueWork(
                PaymentSyncScheduler.IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                any<OneTimeWorkRequest>(),
            )
        }
    }

    @Test
    fun `la pasada de reconexion ya cubre la subida sin respuesta - no pide otra`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager
        PaymentSyncScheduler.anotarSubidaSinRespuesta()

        PaymentSyncScheduler.alVolverElServidor(context)
        PaymentSyncScheduler.alResponderElServidor(context)

        verify(exactly = 1) { workManager.enqueueUniqueWork(any<String>(), any(), any<OneTimeWorkRequest>()) }
    }
}
