package com.jaac.avoqado_tpv.core.data.workers

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
import com.jaac.avoqado_tpv.core.data.repository.HeartbeatRepository
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.util.HeartbeatScheduler
import com.jaac.avoqado_tpv.core.util.MemoryInfo
import com.jaac.avoqado_tpv.core.util.NetworkInfo
import com.jaac.avoqado_tpv.core.util.NetworkType
import com.jaac.avoqado_tpv.core.util.RetiroDeTerminal
import com.jaac.avoqado_tpv.core.util.SystemHealth
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandExecutor
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandInbox
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:44e1b3e6:D1: el latido de fondo corre también con la app abierta: sólo cierra la terminal, nunca borra su memoria. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class HeartbeatWorkerRetiradaTest {
    private val latidos = mockk<HeartbeatRepository>()
    private val comandos = mockk<CommandExecutor>(relaxed = true)
    private val retiro = mockk<RetiroDeTerminal> { coEvery { cerrar() } returns true }

    @Before fun setUp() {
        mockkObject(HeartbeatScheduler)
        every { HeartbeatScheduler.stop(any()) } returns Unit
    }

    @After fun tearDown() = unmockkObject(HeartbeatScheduler)

    private fun contesta(codigo: Int, cuerpo: String) {
        coEvery { latidos.sendHeartbeat(any()) } returns Result.Error(ApiException.HttpError(codigo, cuerpo))
    }

    private fun late(retiro: RetiroDeTerminal = this.retiro): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<HeartbeatWorker>(ApplicationProvider.getApplicationContext<Application>())
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    HeartbeatWorker(
                        appContext, workerParameters,
                        deviceInfoManager = mockk { every { getSerialNumber() } returns "AVQD-1" },
                        deviceHealthMonitor = mockk {
                            every { getSystemHealth() } returns
                                SystemHealth("Android", "Android 11", "N86", "Nexgo", 80, true, 4f, MemoryInfo(512, 256, 256), 1_000L)
                        },
                        networkMonitor = mockk {
                            every { getCurrentNetworkInfo() } returns
                                NetworkInfo(NetworkType.WIFI, isMetered = false, isConnected = true, signalStrength = 4)
                        },
                        heartbeatRepository = latidos,
                        secureStorage = mockk { every { isTerminalActivated() } returns true },
                        maintenanceManager = mockk<MaintenanceManager> { every { isInMaintenance } returns MutableStateFlow(false) },
                        commandExecutor = comandos,
                        updateCheckManager = mockk(relaxed = true),
                        retiroDeTerminal = retiro,
                    )
            }).build().doWork()
    }

    @Test fun `retirada la cierra y deja de latir`() {
        contesta(401, RETIRADA)
        assertThat(late()).isEqualTo(ListenableWorker.Result.failure())
        coVerify(exactly = 1) { retiro.cerrar() }
    }

    /**
     * Codex r2 #1: Android recrea la pantalla y por un instante nadie sabe cuál hay; la mesera sigue guardando su efectivo, que todavía no está
     * en ninguna cola y necesita la sesión. La memoria se borra al abrir la app o en «Activar Terminal», nunca desde aquí.
     */
    @Test fun `nunca borra la sesion, tampoco con las colas vacias`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = SecureStorage(context).also {
            SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }
                .set(it, lazyOf(context.getSharedPreferences("latido", Context.MODE_PRIVATE)))
        }
        storage.saveVenueId("negocio-1")
        storage.saveSessionTokens("token", "refresh", null)
        storage.saveStaffId("mesera")
        val db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        contesta(401, RETIRADA)

        assertThat(late(RetiroDeTerminal(context, storage, CommandInbox(storage)) { db })).isEqualTo(ListenableWorker.Result.failure())
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(storage.getVenueId()).isEqualTo("negocio-1")
        assertThat(storage.estaRetirada()).isTrue()
        db.close()
    }

    @Test fun `con cobros por subir lo vuelve a intentar`() {
        contesta(401, RETIRADA)
        coEvery { retiro.cerrar() } returns false
        assertThat(late()).isEqualTo(ListenableWorker.Result.retry())
    }

    @Test fun `diez 404 seguidos tambien la cierran`() {
        contesta(404, "Terminal not found")
        repeat(9) { assertThat(late()).isEqualTo(ListenableWorker.Result.retry()) }
        coVerify(exactly = 0) { retiro.cerrar() }
        assertThat(late()).isEqualTo(ListenableWorker.Result.failure())
        coVerify(exactly = 1) { retiro.cerrar() }
    }

    @Test fun `una sesion de una version anterior no es una terminal retirada`() {
        contesta(401, """{"message":"Tu sesión es de una versión anterior.","code":"LEGACY_TOKEN_RETIRED"}""")
        assertThat(late()).isEqualTo(ListenableWorker.Result.retry())
        coVerify(exactly = 0) { retiro.cerrar() }
    }

    private companion object { const val RETIRADA = """{"message":"Terminal has been retired and cannot be used"}""" }
}
