package com.jaac.avoqado_tpv.features.ordering.domain

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import io.mockk.confirmVerified
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.system.measureTimeMillis

/**
 * hz:d9cc7052:D2 (PAX, 15-dic): antes de cobrar con tarjeta, la PAX «sincroniza la cuenta» de la libreta vieja de «Órdenes». La de una mesa
 * nunca está ahí: fallaba y reintentaba a los 2, 4 y 8 s. Eran 14 s de «Sincronizando cuenta…» en cada tarjeta, con el CLIENTE esperando.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CuentaFueraDeLaLibretaTest {
    private lateinit var db: AvoqadoDatabase
    private val servidor = mockk<OrderRepository>()
    private lateinit var libreta: OrderSyncCoordinator

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
        libreta = OrderSyncCoordinator(db.draftOrderDao(), db.draftOrderItemDao(), servidor)
    }

    @After fun tearDown() { libreta.cleanup(); db.close() }

    @Test fun `la cuenta de una mesa no espera los reintentos de una libreta donde no esta`() = runBlocking {
        var id = ""
        val espera = measureTimeMillis { id = libreta.syncOrderImmediately("cuenta-de-la-mesa") }

        assertThat(id).isEqualTo("cuenta-de-la-mesa")
        assertThat(espera).isLessThan(1_500L)
        confirmVerified(servidor) // y no le pide nada al SERVIDOR
    }
}
