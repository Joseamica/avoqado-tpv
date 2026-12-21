package com.jaac.avoqado_tpv.core.util

import android.content.Context
import com.jaac.avoqado_tpv.features.payment.domain.repository.PaymentQueueRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

/** hz:ee73fffa:D1 · Cada respuesta del SERVIDOR al aviso de conexión pide la pasada de ventas sólo si hay una que ya puede subir. */
class ConnectionEventManagerTest {
    private val context = mockk<Context>(relaxed = true)
    private val cola = mockk<PaymentQueueRepository>()
    private val aviso = ConnectionEventManager(context, cola)

    @Before fun setUp() {
        mockkObject(PaymentSyncScheduler)
        every { PaymentSyncScheduler.pedirPasadaDeVentas(any()) } just runs
        every { PaymentSyncScheduler.alResponderElServidor(any()) } just runs
    }

    @After fun tearDown() = unmockkObject(PaymentSyncScheduler)

    @Test fun `con una venta que ya puede subir pide su pasada`() = runTest {
        coEvery { cola.hayVentasPorSubir() } returns true
        aviso.alResponderElServidor()
        verify(exactly = 1) { PaymentSyncScheduler.pedirPasadaDeVentas(context) }
    }

    @Test fun `sin ninguna que ya pueda no pide nada, y la caja de D6 sigue igual`() = runTest {
        coEvery { cola.hayVentasPorSubir() } returns false
        aviso.alResponderElServidor()
        verify(exactly = 0) { PaymentSyncScheduler.pedirPasadaDeVentas(any()) }
        verify(exactly = 1) { PaymentSyncScheduler.alResponderElServidor(context) }
    }

    @Test fun `si WorkManager falla el aviso de conexion no se cae`() = runTest {
        coEvery { cola.hayVentasPorSubir() } returns true
        every { PaymentSyncScheduler.pedirPasadaDeVentas(any()) } throws IllegalStateException("disco lleno")
        aviso.alResponderElServidor()
    }
}
