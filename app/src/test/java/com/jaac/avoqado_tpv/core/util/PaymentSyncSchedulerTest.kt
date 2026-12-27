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

    // hz:ee73fffa:D1 (Codex del plan r2 #4): con su propio nombre, una pasada normal ocupada con fotos no la retrasa.
    @Test
    fun `la pasada de ventas va con su propio nombre, KEEP y sin devoluciones ni fotos`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager
        val pedida = io.mockk.slot<OneTimeWorkRequest>()

        PaymentSyncScheduler.pedirPasadaDeVentas(context)

        verify(exactly = 1) { workManager.enqueueUniqueWork(PaymentSyncScheduler.VENTAS_WORK_NAME, ExistingWorkPolicy.KEEP, capture(pedida)) }
        assertThat(pedida.captured.workSpec.input.getBoolean(PaymentSyncScheduler.SOLO_VENTAS, false)).isTrue()
        assertThat(setOf(PaymentSyncScheduler.VENTAS_WORK_NAME, PaymentSyncScheduler.IMMEDIATE_WORK_NAME, PaymentSyncScheduler.CAJA_WORK_NAME)).hasSize(3)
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
        val pedida = io.mockk.slot<OneTimeWorkRequest>()
        verify(exactly = 1) {
            workManager.enqueueUniqueWork(
                PaymentSyncScheduler.CAJA_WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                capture(pedida),
            )
        }
        // Codex r8 #1: con su propio nombre, nunca ocupa el de la pasada inmediata (ahí el KEEP de runNow se tragaba una devolución).
        verify(exactly = 0) { workManager.enqueueUniqueWork(PaymentSyncScheduler.IMMEDIATE_WORK_NAME, any(), any<OneTimeWorkRequest>()) }
        com.google.common.truth.Truth.assertThat(PaymentSyncScheduler.CAJA_WORK_NAME).isNotEqualTo(PaymentSyncScheduler.IMMEDIATE_WORK_NAME)
        // hz:1c2e2347:D6 (Codex r3–r7 y Astra r6): es la pasada SÓLO de caja, que no toca la cola de ventas.
        com.google.common.truth.Truth.assertThat(pedida.captured.workSpec.input.getBoolean(PaymentSyncScheduler.SOLO_CAJA, false)).isTrue()
    }

    @Test
    fun `D6 r4 si WorkManager no guarda la pasada la marca no se pierde`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager
        every { workManager.enqueueUniqueWork(any<String>(), any(), any<OneTimeWorkRequest>()) } throws IllegalStateException("disco lleno")
        PaymentSyncScheduler.anotarSubidaSinRespuesta()

        runCatching { PaymentSyncScheduler.alResponderElServidor(context) }

        assertThat(PaymentSyncScheduler.tomarSubidaSinRespuesta()).isTrue()
    }

    @Test
    fun `D6 r4 un corte es cualquier IOException menos la espera de la caja y nunca una respuesta del servidor`() {
        assertThat(PaymentSyncScheduler.seCorto(java.io.IOException("unexpected end of stream"))).isTrue()
        assertThat(PaymentSyncScheduler.seCorto(java.net.SocketTimeoutException("timeout"))).isTrue()
        assertThat(PaymentSyncScheduler.seCorto(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(503, "ocupado"))).isFalse()
        assertThat(PaymentSyncScheduler.seCorto(com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException())).isFalse()
        assertThat(PaymentSyncScheduler.seCorto(null)).isFalse()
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

    // hz:1122f93f:D4: sin sesión, cada intento es un 401 y en ~33 min la venta queda FAILED. Quien entra con su PIN la vuelve a subir.
    @Test
    fun `al entrar con PIN la pasada revive las ventas detenidas`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)
        mockkStatic(WorkManager::class)
        every { WorkManager.getInstance(context) } returns workManager
        val pedida = io.mockk.slot<OneTimeWorkRequest>()

        PaymentSyncScheduler.start(context)

        // APPEND: la que corra sin sesión no se traga ésta (con KEEP se perdía).
        verify(exactly = 1) {
            workManager.enqueueUniqueWork(PaymentSyncScheduler.IMMEDIATE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, capture(pedida))
        }
        assertThat(pedida.captured.workSpec.input.getBoolean(PaymentSyncScheduler.REVIVIR_FALLIDAS, false)).isTrue()
    }
}
