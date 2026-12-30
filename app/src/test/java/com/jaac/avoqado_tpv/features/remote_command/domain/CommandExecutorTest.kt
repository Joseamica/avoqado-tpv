package com.jaac.avoqado_tpv.features.remote_command.domain

import android.content.Context
import android.content.pm.PackageManager
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.manager.LockScreenManager
import com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
import com.jaac.avoqado_tpv.core.data.network.dto.toTpvCommand
import com.jaac.avoqado_tpv.core.data.repository.HeartbeatRepository
import com.jaac.avoqado_tpv.features.cobropropio.MotorDelProceso
import com.jaac.avoqado_tpv.features.cobropropio.SiguienteArranque
import com.jaac.avoqado_tpv.features.remote_command.data.model.CommandResult
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommand
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandPriority
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandResultStatus
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandType
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthRepository
import com.jaac.avoqado_tpv.features.self_update.data.AvoqadoUpdateRepository
import com.jaac.avoqado_tpv.features.self_update.domain.UpdateRequestManager
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import javax.inject.Provider
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * CommandExecutorTest
 *
 * Unit tests for remote command execution logic.
 *
 * Tests:
 * - Lock/Unlock commands
 * - Maintenance mode commands
 * - Command expiration
 * - ACK emission
 * - Error handling
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommandExecutorTest {

    // Mocks
    private lateinit var mockContext: Context
    private lateinit var mockLockScreenManager: LockScreenManager
    private lateinit var mockMaintenanceManager: MaintenanceManager
    private lateinit var mockSecureStorage: SecureStorage
    private lateinit var mockPackageManager: PackageManager
    private lateinit var mockUpdateRequestManager: UpdateRequestManager
    private lateinit var mockAvoqadoUpdateRepository: AvoqadoUpdateRepository
    private lateinit var mockAngelPayAuthRepository: AngelPayAuthRepository
    private lateinit var mockHeartbeatRepository: HeartbeatRepository
    private val motorDelProceso = mockk<MotorDelProceso>(relaxed = true)
    private val cobro = com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder()

    // System under test
    private val mockDatabase = mockk<com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase>(relaxed = true)
    private val retiroDeTerminal = mockk<com.jaac.avoqado_tpv.core.util.RetiroDeTerminal>()
    private lateinit var commandExecutor: CommandExecutor

    // Test terminal ID
    private val testTerminalId = "TEST-TERMINAL-001"

    @Before
    fun setup() {
        // Create mocks
        mockContext = mockk(relaxed = true)
        mockLockScreenManager = mockk(relaxed = true)
        mockMaintenanceManager = mockk(relaxed = true)
        mockSecureStorage = mockk(relaxed = true)
        mockPackageManager = mockk(relaxed = true)
        mockUpdateRequestManager = mockk(relaxed = true)
        mockAvoqadoUpdateRepository = mockk(relaxed = true)
        mockAngelPayAuthRepository = mockk(relaxed = true)
        mockHeartbeatRepository = mockk(relaxed = true)

        coEvery { retiroDeTerminal.yaSubio() } returns true
        coEvery { mockHeartbeatRepository.permitCommand(any(), any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Success(true)
        // Setup secure storage to return test terminal ID
        every { mockSecureStorage.getSerialNumber() } returns testTerminalId

        // Setup context mocks
        every { mockContext.packageName } returns "com.jaac.avoqado_tpv"
        every { mockContext.packageManager } returns mockPackageManager
        every { mockPackageManager.getLaunchIntentForPackage(any()) } returns mockk(relaxed = true)
        every { mockContext.cacheDir } returns File("/tmp/cache")
        every { mockContext.externalCacheDir } returns null

        // Setup package info - throw exception so getAppVersion() returns "unknown"
        // This avoids issues with mocking Android PackageInfo fields
        every { mockPackageManager.getPackageInfo(any<String>(), any<Int>()) } throws
            android.content.pm.PackageManager.NameNotFoundException("Mocked for testing")

        coEvery { mockDatabase.pendingPaymentDao().getPendingCount() } returns 0
        coEvery { mockDatabase.pendingPaymentDao().getFailedCount() } returns 0
        coEvery { mockDatabase.pendingRefundDao().getPendingCount() } returns 0
        coEvery { mockDatabase.pendingRefundDao().getFailedCount() } returns 0
        coEvery { mockDatabase.paymentAttemptDao().countUnresolvedCharges() } returns 0
        coEvery { mockDatabase.syncIntentDao().contarQueBajarDeVersionBorraria() } returns 0
        coEvery { mockDatabase.localShiftSessionDao().contarQueBajarDeVersionBorraria() } returns 0
        CommandExecutionWindow.setForeground(true)
        CommandExecutionWindow.setRoute("home")
        val persisted = mutableMapOf<String, String>()
        every { mockSecureStorage.getString(any(), any()) } answers { persisted[firstArg()] }
        every { mockSecureStorage.putStringDurably(any(), any()) } answers { persisted[firstArg()] = secondArg(); Unit }

        // Create CommandExecutor (updateRequestManager is Provider<> in production code)
        commandExecutor = CommandExecutor(
            context = mockContext,
            commandInbox = CommandInbox(mockSecureStorage),
            databaseProvider = Provider { mockDatabase },
            paymentStateProvider = cobro,
            lockScreenManager = mockLockScreenManager,
            maintenanceManager = mockMaintenanceManager,
            secureStorage = mockSecureStorage,
            updateRequestManager = Provider { mockUpdateRequestManager },
            avoqadoUpdateRepository = mockAvoqadoUpdateRepository,
            angelPayAuthRepositoryProvider = Provider { mockAngelPayAuthRepository },
            heartbeatRepositoryProvider = Provider { mockHeartbeatRepository },
            motorDelProceso = Provider { motorDelProceso },
            retiroDeTerminal = retiroDeTerminal,
        )
    }

    /** hz:44e1b3e6:D1: lo que espera una terminal retirada antes de cerrarse o borrarse, en los dos motores y en cualquier pantalla. */
    @Test fun `cobroEnCurso cuenta la tarjeta de los dos motores, la devolucion y el motor propio, no la pantalla`() {
        CommandExecutionWindow.setRoute("tables")
        CommandExecutionWindow.setForeground(false)
        assertThat(commandExecutor.cobroEnCurso()).isFalse()
        cobro.setChargeAttemptActive(true) // PAX y Nexgo: desde el importe hasta el resultado
        assertThat(commandExecutor.cobroEnCurso()).isTrue()
        assertThat(commandExecutor.dineroEnCurso()).isFalse()
        cobro.setChargeAttemptActive(false)
        cobro.setCharging(true) // la tarjeta en el banco, o su registro con la pantalla ya cerrada
        assertThat(commandExecutor.cobroEnCurso()).isTrue()
        assertThat(commandExecutor.dineroEnCurso()).isTrue()
        cobro.setCharging(false)
        cobro.marcarDevolucionEnCurso()
        assertThat(commandExecutor.cobroEnCurso()).isTrue()
        cobro.terminarDevolucionEnCurso()
        every { motorDelProceso.estaOcupado() } returns true
        assertThat(commandExecutor.cobroEnCurso()).isTrue()
        every { motorDelProceso.estaOcupado() } returns false
        assertThat(commandExecutor.cobroEnCurso()).isFalse()
    }

    @After
    fun tearDown() {
        CommandExecutionWindow.setForeground(false)
        CommandExecutionWindow.setRoute(null)
        unmockkAll()
    }

    @Test fun `recovery drains a full page only after confirmed progress without a timer`() = runTest {
        val page = (1..10).map { id -> com.jaac.avoqado_tpv.core.data.network.dto.PendingCommandDto(
            commandId = "page-$id", correlationId = "corr-$id", type = "LOCK", payload = null,
            priority = "NORMAL", requiresPin = false, expiresAt = null, requestedBy = "sa",
            requestedByName = null, createdAt = java.time.Instant.now().toString()
        ) }
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returnsMany listOf(
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(page),
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(emptyList())
        )
        coEvery { mockHeartbeatRepository.sendCommandAck(any(), any(), any()) } answers {
            CommandInbox(mockSecureStorage).acknowledge(firstArg())
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(Unit)
        }
        commandExecutor.recoverPending()
        coVerify(exactly = 2) { mockHeartbeatRepository.commandsReady(any()) }
        assertThat(CommandInbox(mockSecureStorage).pending()).isEmpty()
    }

    @Test fun `P1 duplicate command replays its receipt instead of executing twice`() = runTest {
        val command = createCommand(TpvCommandType.LOCK)
        val first = commandExecutor.execute(command)
        assertThat(commandExecutor.execute(command)).isEqualTo(first)
        verify(exactly = 1) { mockLockScreenManager.lock(any(), any(), any()) }
    }
    @Test fun `P1 command received on a payment screen waits in durable storage`() = runTest {
        val command = createCommand(TpvCommandType.LOCK)
        CommandExecutionWindow.setRoute("payment")
        assertThat(commandExecutor.execute(command).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        verify(exactly = 0) { mockLockScreenManager.lock(any(), any(), any()) }
        CommandExecutionWindow.setRoute("home")
        assertThat(commandExecutor.execute(command).status).isEqualTo(TpvCommandResultStatus.SUCCESS)
    }
    /**
     * hz:f41aa8e2:D1: Android enlista también los archivos auxiliares, y lo último que se guardó vive en `-wal`. Borrarlo regresaba la base minutos atrás:
     * se perdía el cobro sin subir (visto en la PAX) y las ventas siguientes repetían números que el SERVIDOR ya tenía.
     */
    @Test fun `P1 factory reset preserves the financial database`() = runTest {
        val cobros = com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase.DATABASE_NAME
        every { mockContext.databaseList() } returns arrayOf(cobros, "$cobros-wal", "$cobros-shm", "$cobros-journal", "avoqado_auth_attempts_database")
        commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET))
        verify(exactly = 0) { mockContext.deleteDatabase(match { it.startsWith(cobros) }) }
        verify(exactly = 1) { mockContext.deleteDatabase("avoqado_auth_attempts_database") }
    }

    /** hz:f41aa8e2:D1: con la terminal quieta en Inicio nada más la despierta. */
    @Test fun `el latido retoma el borrado aplazado cuando ya subio lo que esperaba`() = runTest {
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Success(emptyList())
        coEvery { mockHeartbeatRepository.sendCommandAck(any(), any(), any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Success(Unit)
        coEvery { retiroDeTerminal.yaSubio() } returns false
        commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET))
        repeat(4) { commandExecutor.recoverPendingOnHeartbeat() }
        verify(exactly = 0) { mockSecureStorage.clearAll() }

        coEvery { retiroDeTerminal.yaSubio() } returns true
        repeat(4) { commandExecutor.recoverPendingOnHeartbeat() }
        verify(exactly = 1) { mockSecureStorage.clearAll() }
    }

    @Test fun `factory reset defers while a financial record is unresolved`() = runTest {
        coEvery { mockDatabase.pendingPaymentDao().getPendingCount() } returns 1
        assertThat(commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET)).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        verify(exactly = 0) { mockSecureStorage.clearAll() }
    }

    /**
     * hz:f41aa8e2:D1: pasar la terminal a otra sucursal desde el panel le manda un borrado de fábrica. El efectivo de Mesas y la caja hechos sin internet
     * suben con la sesión que ese borrado quita: primero suben. Ni siquiera pide el permiso, porque al darlo el SERVIDOR ya la cambia de sucursal.
     */
    @Test fun `el borrado y la activacion esperan a que suba lo de Mesas y la caja, reiniciar no`() = runTest {
        coEvery { retiroDeTerminal.yaSubio() } returns false
        for (tipo in listOf(TpvCommandType.FACTORY_RESET, TpvCommandType.REMOTE_ACTIVATE)) {
            val espera = commandExecutor.execute(createCommand(tipo).copy(commandId = "d1-$tipo"))
            assertThat(espera.status).isEqualTo(TpvCommandResultStatus.DEFERRED)
            assertThat(espera.message).isEqualTo(MOTIVO_PENDIENTES)
        }
        coVerify(exactly = 0) { mockHeartbeatRepository.permitCommand(any(), any()) }
        verify(exactly = 0) { mockSecureStorage.clearAll() }
        assertThat(commandExecutor.execute(createCommand(TpvCommandType.RESTART).copy(commandId = "d1-restart")).message).isNotEqualTo(MOTIVO_PENDIENTES)

        coEvery { retiroDeTerminal.yaSubio() } returns true
        commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET).copy(commandId = "d1-FACTORY_RESET"))
        verify(exactly = 1) { mockSecureStorage.clearAll() }
    }

    /**
     * Segunda revisión I-2: un cobro del motor sin registrar frena SÓLO lo que lo borra o lo deja sin registrador (reasignar y
     * borrar de fábrica). Reiniciar o subir de versión no lo borran: no se frenan por él.
     */
    @Test fun `un cobro del motor sin registrar frena reasignar y borrar, no reiniciar ni subir`() = runTest {
        every { mockDatabase.libretaDao().contarSinRegistrador() } returns 1
        every { mockDatabase.libretaDao().contarSinTerminar() } returns 1
        for (tipo in listOf(TpvCommandType.REMOTE_ACTIVATE, TpvCommandType.FACTORY_RESET)) {
            assertThat(commandExecutor.execute(createCommand(tipo).copy(commandId = "i2-$tipo")).status)
                .isEqualTo(TpvCommandResultStatus.DEFERRED)
        }
        verify(exactly = 0) { mockSecureStorage.clearAll() }
        for (c in listOf(createCommand(TpvCommandType.RESTART).copy(commandId = "i2-restart"), instalar(BuildConfig.VERSION_CODE + 1, "i2-sube"))) {
            assertThat(commandExecutor.execute(c).message).isNotEqualTo(MOTIVO_PENDIENTES)
        }
    }

    /** hz:ec8ddb18:D3: un «Pagar después» que sólo vive en la terminal, aunque no se pueda leer. Actualizar o reiniciar no lo borra. */
    @Test fun `D3 una cuenta de Pagar despues sin registrar frena reasignar y borrar, no reiniciar ni subir`() = runTest {
        every { mockDatabase.libretaDao().contarSinRegistrador() } returns 0
        every { mockDatabase.libretaDao().contarSinTerminar() } returns 0
        every { mockContext.getSharedPreferences(com.jaac.avoqado_tpv.features.checkout.data.CarritoEnCurso.PREFS_NAME, any()).all } returns mapOf("cuenta_k1" to "{")
        for (tipo in listOf(TpvCommandType.REMOTE_ACTIVATE, TpvCommandType.FACTORY_RESET)) {
            assertThat(commandExecutor.execute(createCommand(tipo).copy(commandId = "d3-$tipo")).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        }
        verify(exactly = 0) { mockSecureStorage.clearAll() }
        for (c in listOf(createCommand(TpvCommandType.RESTART).copy(commandId = "d3-restart"), instalar(BuildConfig.VERSION_CODE + 1, "d3-sube"))) {
            assertThat(commandExecutor.execute(c).message).isNotEqualTo(MOTIVO_PENDIENTES)
        }
    }

    /** hz:f41aa8e2:D1 (Codex r3 #1 y la PAX): si se perdió el aviso o la respuesta que traía la orden, la bandeja está vacía y sólo el latido la pide.
     *  Uno de cada 4 (~2 min), no en todos: el SERVIDOR la vuelve a ofrecer a los 60 s. Con el candado puesto, en todos (D665). */
    @Test fun `quieta en Inicio el latido pregunta uno de cada cuatro, y con candado en todos`() = runTest {
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Error(
            com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("respuesta perdida")))
        repeat(3) { commandExecutor.recoverPendingOnHeartbeat() }
        coVerify(exactly = 0) { mockHeartbeatRepository.commandsReady(any()) }
        repeat(5) { commandExecutor.recoverPendingOnHeartbeat() }
        coVerify(exactly = 2) { mockHeartbeatRepository.commandsReady(any()) }

        every { mockLockScreenManager.isCurrentlyLocked() } returns true
        repeat(3) { commandExecutor.recoverPendingOnHeartbeat() }
        coVerify(exactly = 5) { mockHeartbeatRepository.commandsReady(any()) }
    }

    /** I-2 (b): un aviso en `CONCILIAR` no tiene salida en el aparato: no frena ninguno de los siete por el motor. */
    @Test fun `un aviso por conciliar no frena ningun comando por el motor`() = runTest {
        every { mockDatabase.libretaDao().contarSinRegistrador() } returns 0
        every { mockDatabase.libretaDao().contarSinTerminar() } returns 1
        val tipos = listOf(
            TpvCommandType.FACTORY_RESET, TpvCommandType.REMOTE_ACTIVATE, TpvCommandType.RESTART, TpvCommandType.SHUTDOWN,
            TpvCommandType.REQUEST_UPDATE, TpvCommandType.FORCE_UPDATE,
        )
        for (tipo in tipos) {
            assertThat(commandExecutor.execute(createCommand(tipo).copy(commandId = "i2b-$tipo")).message).isNotEqualTo(MOTIVO_PENDIENTES)
        }
        assertThat(commandExecutor.execute(instalar(BuildConfig.VERSION_CODE + 1, "i2b-sube")).message).isNotEqualTo(MOTIVO_PENDIENTES)
    }

    // D4 (encargo dd4185): bajar de versión borra la base entera; es lo único que la borra.
    private fun sinVersionEnElServidor() = coEvery { mockAvoqadoUpdateRepository.getSpecificVersion(any()) } returns
        com.jaac.avoqado_tpv.features.self_update.data.UpdateCheckResult.Error("sin red en la prueba")

    private fun instalar(versionCode: Int, id: String) =
        createCommand(TpvCommandType.INSTALL_VERSION, payload = mapOf("versionCode" to versionCode)).copy(commandId = id)

    @Test fun `P1 bajar de version se rechaza si borraria ventas de mesas sin subir`() = runTest {
        coEvery { mockDatabase.syncIntentDao().contarQueBajarDeVersionBorraria() } returns 1
        val result = commandExecutor.execute(instalar(BuildConfig.VERSION_CODE - 1, "d4-baja"))
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).isEqualTo(MENSAJE_BAJAR_DE_VERSION_BORRARIA)
        coVerify(exactly = 0) { mockAvoqadoUpdateRepository.getSpecificVersion(any()) }
        // El rechazo queda como recibo: la reentrega del mismo comando no lo vuelve a intentar.
        assertThat(CommandInbox(mockSecureStorage).previousResult("d4-baja")).isEqualTo(result)
    }

    @Test fun `P1 bajar de version se rechaza si borraria una caja sin subir o en revision`() = runTest {
        coEvery { mockDatabase.localShiftSessionDao().contarQueBajarDeVersionBorraria() } returns 1
        assertThat(commandExecutor.execute(instalar(BuildConfig.VERSION_CODE - 1, "d4-caja")).status)
            .isEqualTo(TpvCommandResultStatus.REJECTED)
        coVerify(exactly = 0) { mockAvoqadoUpdateRepository.getSpecificVersion(any()) }
    }

    @Test fun `P1 si no se puede leer la base no se baja de version`() = runTest {
        coEvery { mockDatabase.syncIntentDao().contarQueBajarDeVersionBorraria() } throws IllegalStateException("disco")
        assertThat(commandExecutor.execute(instalar(BuildConfig.VERSION_CODE - 1, "d4-disco")).status)
            .isEqualTo(TpvCommandResultStatus.REJECTED)
        coVerify(exactly = 0) { mockAvoqadoUpdateRepository.getSpecificVersion(any()) }
    }

    @Test fun `P1 si la base no abre bajar de version se rechaza y no se queda esperando`() = runTest {
        // La base no abre: falla cualquier acceso, también el del candado de pagos (que la dejaría esperando).
        every { mockDatabase.syncIntentDao() } throws IllegalStateException("no abre")
        every { mockDatabase.pendingPaymentDao() } throws IllegalStateException("no abre")
        val result = commandExecutor.execute(instalar(BuildConfig.VERSION_CODE - 1, "d4-no-abre"))
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).isEqualTo(MENSAJE_BAJAR_DE_VERSION_BORRARIA)
    }

    @Test fun `P1 pedir actualizar a una version anterior con mesas sin subir se rechaza al llegar`() = runTest {
        coEvery { mockDatabase.syncIntentDao().contarQueBajarDeVersionBorraria() } returns 1
        val command = createCommand(TpvCommandType.REQUEST_UPDATE, payload = mapOf("versionCode" to BuildConfig.VERSION_CODE - 1))
        val result = commandExecutor.execute(command)
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).isEqualTo(MENSAJE_BAJAR_DE_VERSION_BORRARIA)
        coVerify(exactly = 0) { mockUpdateRequestManager.handleUpdateRequest(any(), any()) }
    }

    @Test fun `bajar de version con la base al dia sigue como antes`() = runTest {
        assumeTrue("Sólo la PAX instala versiones de Avoqado (D7)", BuildConfig.ENABLE_PAX_SDK)
        sinVersionEnElServidor()
        commandExecutor.execute(instalar(BuildConfig.VERSION_CODE - 1, "d4-limpia"))
        coVerify(exactly = 1) { mockAvoqadoUpdateRepository.getSpecificVersion(BuildConfig.VERSION_CODE - 1) }
    }

    @Test fun `subir de version no se frena por ventas de mesas sin subir`() = runTest {
        assumeTrue("Sólo la PAX instala versiones de Avoqado (D7)", BuildConfig.ENABLE_PAX_SDK)
        sinVersionEnElServidor()
        coEvery { mockDatabase.syncIntentDao().contarQueBajarDeVersionBorraria() } returns 3
        coEvery { mockDatabase.localShiftSessionDao().contarQueBajarDeVersionBorraria() } returns 3
        commandExecutor.execute(instalar(BuildConfig.VERSION_CODE + 1, "d4-sube"))
        coVerify(exactly = 1) { mockAvoqadoUpdateRepository.getSpecificVersion(BuildConfig.VERSION_CODE + 1) }
    }

    // hz:b50625ca:D7: la Nexgo de producción tiene el MISMO package y firma que la PAX. «Instalar versión» le
    // metería encima el APK de la PAX (sin SDK de AngelPay: no cobra). La Nexgo la actualiza AngelPay.
    @Test fun `P1 D7 una Nexgo rechaza Instalar version sin bajar nada`() = runTest {
        assumeFalse("Comprobación de la Nexgo (sin el SDK de la PAX)", BuildConfig.ENABLE_PAX_SDK)
        sinVersionEnElServidor()
        val result = commandExecutor.execute(instalar(BuildConfig.VERSION_CODE + 1, "d7-nexgo"))
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).isEqualTo(MENSAJE_SIN_ACTUALIZACIONES_DE_AVOQADO)
        coVerify(exactly = 0) { mockAvoqadoUpdateRepository.getSpecificVersion(any()) }
        assertThat(CommandInbox(mockSecureStorage).previousResult("d7-nexgo")).isEqualTo(result)
    }

    @Test fun `reiniciar o borrar de fabrica no se frenan por ventas de mesas sin subir`() = runTest {
        commandExecutor.stopProcess = {}
        coEvery { mockDatabase.syncIntentDao().contarQueBajarDeVersionBorraria() } returns 3
        assertThat(commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET).copy(commandId = "d4-fabrica")).status)
            .isNotEqualTo(TpvCommandResultStatus.REJECTED)
        verify(exactly = 1) { mockSecureStorage.clearAll() }
    }

    // ========================================
    // HELPER FUNCTIONS
    // ========================================

    private fun createCommand(
        type: TpvCommandType,
        payload: Map<String, Any>? = null,
        expiresAt: Instant = Instant.now().plusSeconds(3600)
    ): TpvCommand {
        return TpvCommand(
            commandId = "cmd_${System.currentTimeMillis()}",
            correlationId = "corr_${System.currentTimeMillis()}",
            type = type,
            payload = payload,
            requiresPin = false,
            priority = TpvCommandPriority.NORMAL,
            expiresAt = expiresAt,
            requestedBy = "test@example.com",
            requestedByName = "Test Admin"
        )
    }

    @Test fun `restart stores a receipt and reports only on the next app boot`() = runTest {
        commandExecutor.stopProcess = { throw kotlinx.coroutines.CancellationException("process stopped") }
        val command = createCommand(TpvCommandType.RESTART)
        try { commandExecutor.execute(command) } catch (_: kotlinx.coroutines.CancellationException) {}
        assertThat(CommandInbox(mockSecureStorage).previousResult(command.commandId)?.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        coVerify(exactly = 0) { mockHeartbeatRepository.sendCommandAck(any(), any(), any()) }
    }

    // ========================================
    // HITO 3, ENTREGA 4: PRENDER O APAGAR EL MOTOR PROPIO (RESTART con motivo)
    // ========================================

    private fun delApagador(id: String = "motor-1") =
        createCommand(TpvCommandType.RESTART, payload = mapOf("motivo" to "MOTOR_DE_COBRO")).copy(commandId = id)

    /** Cuántas veces se cerró la app para reiniciar. */
    private var reinicios = 0

    private fun siguienteArranque(s: SiguienteArranque) {
        coEvery { motorDelProceso.prepararElSiguienteArranque(any()) } returns s
        commandExecutor.stopProcess = { reinicios++ }
    }

    /** Al mudar la terminal de negocio, quién usa su lector lo decide la configuración del nuevo, no la marca que dejó el anterior. */
    @Test fun `borrar de fabrica deja el lector al SDK para el siguiente arranque, y es lo ultimo que hace antes de cerrarse`() = runTest {
        var anotadaEn = -1L
        var cerradaEn = -2L
        val escritura = mockk<android.content.SharedPreferences.Editor>()
        every { escritura.putString("dueno", "SDK") } returns escritura
        every { escritura.commit() } answers { anotadaEn = testScheduler.currentTime; true }
        // Anotada antes, el propio motor podría volver a anotarse mientras la app espera para cerrarse.
        commandExecutor.stopProcess = { cerradaEn = testScheduler.currentTime; verify { escritura.commit() } }
        every { mockContext.getSharedPreferences("lector_del_proceso", any()) } returns mockk {
            every { getString("dueno", any()) } returns "MOTOR"
            every { edit() } returns escritura
        }

        commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET).copy(commandId = "motor-fabrica"))

        assertThat(anotadaEn).isEqualTo(cerradaEn)
    }

    /** Un pago viejo por registrar puede tardar días en resolverse. Reiniciar no lo borra: el apagador no lo espera; el panel sí, como hoy. */
    @Test fun `P1 el apagador reinicia con un pago viejo sin registrar y el RESTART del panel lo sigue esperando`() = runTest {
        siguienteArranque(SiguienteArranque.REINICIAR)
        coEvery { mockDatabase.pendingPaymentDao().getFailedCount() } returns 1

        val delPanel = commandExecutor.execute(createCommand(TpvCommandType.RESTART).copy(commandId = "panel-1"))
        assertThat(delPanel.status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        assertThat(delPanel.message).isEqualTo(MOTIVO_PENDIENTES)
        assertThat(reinicios).isEqualTo(0)
        coVerify(exactly = 0) { motorDelProceso.prepararElSiguienteArranque(any()) }

        assertThat(commandExecutor.execute(delApagador()).status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(reinicios).isEqualTo(1)
    }

    @Test fun `si el lector ya es de quien debe contesta sin reiniciar y no se repite`() = runTest {
        siguienteArranque(SiguienteArranque.YA_ESTA)
        val r = commandExecutor.execute(delApagador())
        assertThat(r.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(commandExecutor.execute(delApagador())).isEqualTo(r)
        assertThat(reinicios).isEqualTo(0)
        coVerify(exactly = 1) { motorDelProceso.prepararElSiguienteArranque(any()) }
    }

    @Test fun `si el motor no se pudo armar el comando falla y dice por que`() = runTest {
        siguienteArranque(SiguienteArranque.NO_SE_ARMO)
        val r = commandExecutor.execute(delApagador())
        assertThat(r.status).isEqualTo(TpvCommandResultStatus.FAILED)
        assertThat(r.message).isEqualTo("El motor propio no se pudo preparar en esta terminal: sigue con el SDK de Blumon")
        assertThat(reinicios).isEqualTo(0)
    }

    @Test fun `sin configuracion queda pendiente, no reinicia y se vuelve a intentar`() = runTest {
        siguienteArranque(SiguienteArranque.TODAVIA_NO)
        assertThat(commandExecutor.execute(delApagador()).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        assertThat(reinicios).isEqualTo(0)
        assertThat(CommandInbox(mockSecureStorage).previousResult("motor-1")).isNull()

        siguienteArranque(SiguienteArranque.REINICIAR)
        assertThat(commandExecutor.execute(delApagador()).status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(reinicios).isEqualTo(1)
    }

    /** Vale para todo comando que cierra la app, venga o no del apagador. La marca del siguiente arranque ya quedó anotada. */
    @Test fun `P1 con el motor hablando con el banco ningun comando cierra la app`() = runTest {
        siguienteArranque(SiguienteArranque.REINICIAR)
        every { motorDelProceso.estaOcupado() } returns true
        for (c in listOf(delApagador(), createCommand(TpvCommandType.RESTART).copy(commandId = "panel-2"), instalar(BuildConfig.VERSION_CODE + 1, "i-1"))) {
            assertThat(commandExecutor.execute(c).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        }
        assertThat(reinicios).isEqualTo(0)
        coVerify(exactly = 1) { motorDelProceso.prepararElSiguienteArranque(any()) }

        every { motorDelProceso.estaOcupado() } returns false
        assertThat(commandExecutor.execute(delApagador()).status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(reinicios).isEqualTo(1)
    }

    /** Se ocupó mientras se pedía el permiso (red): tampoco. */
    @Test fun `P1 si el motor empieza a cobrar mientras se pide el permiso no reinicia`() = runTest {
        siguienteArranque(SiguienteArranque.REINICIAR)
        coEvery { mockHeartbeatRepository.permitCommand(any(), any()) } coAnswers {
            every { motorDelProceso.estaOcupado() } returns true
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(true)
        }
        assertThat(commandExecutor.execute(delApagador()).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        assertThat(reinicios).isEqualTo(0)
    }

    // ========================================
    // COMMAND EXPIRATION TESTS
    // ========================================

    @Test
    fun `execute() should reject expired command`() = runTest {
        // Given - Command that expired 1 hour ago
        val expiredCommand = createCommand(
            type = TpvCommandType.LOCK,
            expiresAt = Instant.now().minusSeconds(3600)
        )

        // When
        val result = commandExecutor.execute(expiredCommand)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).contains("expired")
    }

    @Test
    fun `execute() should not call lock manager for expired command`() = runTest {
        // Given - Expired command
        val expiredCommand = createCommand(
            type = TpvCommandType.LOCK,
            expiresAt = Instant.now().minusSeconds(3600)
        )

        // When
        commandExecutor.execute(expiredCommand)

        // Then - Lock manager should NOT be called
        verify(exactly = 0) { mockLockScreenManager.lock(any(), any(), any()) }
    }

    // ========================================
    // LOCK COMMAND TESTS
    // ========================================

    @Test
    fun `LOCK command should call lockScreenManager lock()`() = runTest {
        // Given
        val command = createCommand(
            type = TpvCommandType.LOCK,
            payload = mapOf(
                "reason" to "Security breach",
                "message" to "Contact support",
                "lockedBy" to "Admin"
            )
        )

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        verify { mockLockScreenManager.lock("Security breach", "Contact support", "Admin") }
    }

    @Test
    fun `LOCK command with no payload should still lock`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.LOCK)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        verify { mockLockScreenManager.lock(null, null, null) }
    }

    @Test
    fun `LOCK command result should contain lockedAt timestamp`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.LOCK)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.data).containsKey("lockedAt")
    }

    // ========================================
    // UNLOCK COMMAND TESTS
    // ========================================

    @Test
    fun `UNLOCK command should call lockScreenManager unlock() when locked`() = runTest {
        // Given
        every { mockLockScreenManager.isCurrentlyLocked() } returns true
        val command = createCommand(TpvCommandType.UNLOCK)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        verify { mockLockScreenManager.unlock() }
    }

    // ========================================
    // D665: EL CANDADO PUESTO FUERA DE INICIO
    // ========================================
    // El velo del bloqueo ya detiene el dedo: una terminal bloqueada que quedó fuera de Inicio (sesión vencida ⇒ Login, un
    // cobro que mandó el POS, una pantalla de actualización) ya no puede volver a Inicio tocando. Estas pruebas entran por
    // `recoverPending()`, que es por donde llegan los comandos en producción (latido, socket, eventos de pantalla).

    /** El candado de verdad: `unlock()` lo quita y `lock()` lo pone (el mock relajado no recuerda nada). */
    private fun candadoPuesto() {
        var puesto = true
        every { mockLockScreenManager.isCurrentlyLocked() } answers { puesto }
        every { mockLockScreenManager.unlock() } answers { puesto = false }
        every { mockLockScreenManager.lock(any(), any(), any()) } answers { puesto = true }
    }

    private fun listos(vararg comandos: Pair<String, String>) =
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Success(
            comandos.map { (id, tipo) -> dto(id, tipo, null) })

    /** Como llega del servidor: el payload es JSON de verdad, así que sus números son `LazilyParsedNumber`. */
    private fun dto(id: String, tipo: String, payloadJson: String?) = com.jaac.avoqado_tpv.core.data.network.dto.PendingCommandDto(
        commandId = id, correlationId = "corr-$id", type = tipo,
        payload = payloadJson?.let { com.google.gson.JsonParser.parseString(it).asJsonObject }, priority = "NORMAL",
        requiresPin = false, expiresAt = null, requestedBy = "sa", requestedByName = null,
        createdAt = Instant.now().toString(),
    )

    /**
     * D665 r2: el comando que manda el admin para rescatarla (aquí MAINTENANCE_MODE) espera a Inicio y el SERVIDOR lo vuelve a
     * entregar cada 60 s. Releído del almacén, `_deliveryProtocol: 2` vuelve como `Double` y el que llega es
     * `LazilyParsedNumber`: comparar el payload por tipo de Java lanzaba «Command identity changed» y la app se cerraba en
     * cada latido, antes de llegar al UNLOCK de la misma respuesta.
     */
    @Test
    fun `P1 D665 bloqueada en el Login un comando que espera con números vuelve a llegar sin cerrar la app y el UNLOCK corre`() = runTest {
        candadoPuesto(); acusesComoElRepositorio()
        CommandExecutionWindow.setRoute("login")
        val mant = dto("mant-9", "MAINTENANCE_MODE", """{"_deliveryProtocol":2,"reason":"rescate","intentos":3}""")
        val unlock = dto("unlock-9", "UNLOCK", """{"_deliveryProtocol":2}""")
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returnsMany listOf(
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(listOf(mant)),
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(listOf(mant, unlock)),
        )
        commandExecutor.recoverPending()   // 1ª entrega: espera a Inicio
        commandExecutor.recoverPending()   // 60 s después: la misma otra vez, y ahora con el UNLOCK
        verify(exactly = 1) { mockLockScreenManager.unlock() }
        acusoFinal("unlock-9"); sinAcuseFinal("mant-9")
        verify(exactly = 0) { mockMaintenanceManager.enterMaintenance(any(), any()) }
    }

    /** La llaman `launch` sin captura (latido, eventos de pantalla): una bandeja ilegible no puede cerrar la app. */
    @Test
    fun `P1 D665 una bandeja ilegible no hace que la recuperación lance`() = runTest {
        candadoPuesto(); listos("unlock-7" to "UNLOCK")
        every { mockSecureStorage.getString(any(), any()) } returns "esto no es json"
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()   // no debe lanzar
    }

    /** La revisión de identidad se queda: un mismo id con OTRO contenido se rechaza, pero sin cerrar la app ni frenar al UNLOCK. */
    @Test
    fun `P1 D665 un comando que de verdad cambió de contenido se salta sin cerrar la app y el UNLOCK corre`() = runTest {
        candadoPuesto(); acusesComoElRepositorio()
        CommandExecutionWindow.setRoute("login")
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returnsMany listOf(
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(listOf(dto("mant-8", "MAINTENANCE_MODE", """{"reason":"uno"}"""))),
            com.jaac.avoqado_tpv.core.domain.models.Result.Success(listOf(
                dto("mant-8", "MAINTENANCE_MODE", """{"reason":"otro"}"""), dto("unlock-8", "UNLOCK", null))),
        )
        commandExecutor.recoverPending()
        commandExecutor.recoverPending()
        verify(exactly = 1) { mockLockScreenManager.unlock() }
        acusoFinal("unlock-8"); sinAcuseFinal("mant-8")
    }

    /** hz:c833ea6b:D1: antes, una sola orden mal guardada dejaba a la terminal sin cumplir ninguna. */
    @Test
    fun `D1 con una orden guardada que no se entiende, cumple la siguiente`() = runTest {
        acusesComoElRepositorio()
        mockSecureStorage.putStringDurably("tpv_command_inbox",
            """[{"a":{"commandId":"rara","type":"ORDEN_QUE_NO_EXISTE"},"b":true,"d":false}]""")
        listos("lock-9" to "LOCK")
        commandExecutor.recoverPending()
        coVerify(exactly = 0) { mockHeartbeatRepository.permitCommand("rara", any()) }
        coVerify(exactly = 0) { mockHeartbeatRepository.sendCommandAck("rara", any(), any()) }
        verify(exactly = 1) { mockLockScreenManager.lock(any(), any(), any()) }
        acusoFinal("lock-9")
        assertThat(CommandInbox(mockSecureStorage).pending()).isEmpty()
    }

    /** Como el repositorio real: un DEFERRED no sale a la red ni se confirma; lo demás sí. */
    private fun acusesComoElRepositorio() =
        coEvery { mockHeartbeatRepository.sendCommandAck(any(), any(), any()) } answers {
            if (thirdArg<CommandResult>().status == TpvCommandResultStatus.DEFERRED)
                com.jaac.avoqado_tpv.core.domain.models.Result.Error(
                    com.jaac.avoqado_tpv.core.domain.models.ApiException.HttpError(425, "Comando pendiente"))
            else {
                CommandInbox(mockSecureStorage).acknowledge(firstArg())
                com.jaac.avoqado_tpv.core.domain.models.Result.Success(Unit)
            }
        }

    private fun acusoFinal(id: String) =
        coVerify { mockHeartbeatRepository.sendCommandAck(id, any(), match { it.status != TpvCommandResultStatus.DEFERRED }) }

    private fun sinAcuseFinal(id: String) =
        coVerify(exactly = 0) { mockHeartbeatRepository.sendCommandAck(id, any(), match { it.status != TpvCommandResultStatus.DEFERRED }) }

    @Test
    fun `P1 D665 bloqueada en el Login la recuperacion aplica el UNLOCK y manda su acuse`() = runTest {
        candadoPuesto(); listos("unlock-1" to "UNLOCK"); acusesComoElRepositorio()
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        verify(exactly = 1) { mockLockScreenManager.unlock() }
        acusoFinal("unlock-1")
    }

    @Test
    fun `P1 D665 bloqueada en el Login sólo el UNLOCK corre - los demás esperan a Inicio sin acuse final`() = runTest {
        candadoPuesto(); listos("unlock-1" to "UNLOCK", "mant-1" to "MAINTENANCE_MODE", "lock-1" to "LOCK"); acusesComoElRepositorio()
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        verify(exactly = 1) { mockLockScreenManager.unlock() }
        acusoFinal("unlock-1")
        verify(exactly = 0) { mockLockScreenManager.lock(any(), any(), any()) }
        verify(exactly = 0) { mockMaintenanceManager.enterMaintenance(any(), any()) }
        sinAcuseFinal("lock-1"); sinAcuseFinal("mant-1")
        // Siguen guardados: al volver a Inicio se ejecutan como siempre.
        assertThat(CommandInbox(mockSecureStorage).pending().map { it.commandId }).containsExactly("mant-1", "lock-1")
        listos(); CommandExecutionWindow.setRoute("home")
        commandExecutor.recoverPending()
        verify(exactly = 1) { mockLockScreenManager.lock(any(), any(), any()) }
        acusoFinal("lock-1"); acusoFinal("mant-1")
    }

    @Test
    fun `P1 D665 bloqueada en el Login se reenvía el recibo guardado de un LOCK cuyo acuse se perdió`() = runTest {
        candadoPuesto(); listos()
        val lock = createCommand(TpvCommandType.LOCK).copy(commandId = "lock-perdido")
        val bandeja = CommandInbox(mockSecureStorage)
        bandeja.remember(lock); bandeja.begin(lock.commandId); bandeja.complete(lock.commandId, CommandResult.success("Terminal locked successfully"))
        acusesComoElRepositorio()
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        acusoFinal("lock-perdido")
        verify(exactly = 0) { mockLockScreenManager.lock(any(), any(), any()) }
    }

    /** «Activación incompleta» pone el candado sólo en la terminal (el SERVIDOR cree que no está bloqueada y rechaza UNLOCK):
     *  la salida es LOCK + UNLOCK desde el panel, y ese LOCK tiene que poder aplicarse aunque la terminal no esté en Inicio. */
    @Test
    fun `P1 D665 un LOCK sobre un candado ya puesto se aplica en el Login - salida de Activación incompleta`() = runTest {
        candadoPuesto(); listos("lock-2" to "LOCK"); acusesComoElRepositorio()
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        verify(exactly = 1) { mockLockScreenManager.lock(any(), any(), any()) }
        acusoFinal("lock-2")
    }

    /** Lo que deja un borrado de fábrica en el proceso anterior: el recibo guardado y sin mandar. */
    private fun reciboDeBorrado() = CommandInbox(mockSecureStorage).run {
        val borrado = createCommand(TpvCommandType.FACTORY_RESET).copy(commandId = "migra-1")
        remember(borrado); begin(borrado.commandId); complete(borrado.commandId, CommandResult.success("Borrado completado"))
    }

    /**
     * hz:f41aa8e2:D2: la terminal ya se pasó de sucursal y está en «Ingresa tu PIN». Si no avisa desde ahí, el panel sigue en «Migrando…» hasta que
     * alguien entre. Primero se presenta (el SERVIDOR sólo apunta la sesión nueva en `commandsReady`) y luego entrega el recibo.
     */
    @Test
    fun `P1 D2 en el PIN la terminal recien pasada se presenta y luego entrega su recibo`() = runTest {
        listos("lock-5" to "LOCK"); acusesComoElRepositorio(); reciboDeBorrado()
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        coVerifyOrder {
            mockHeartbeatRepository.commandsReady(testTerminalId)
            mockHeartbeatRepository.sendCommandAck("migra-1", testTerminalId, match { it.status == TpvCommandResultStatus.SUCCESS })
        }
        // Una orden nueva que llegue ahí espera a Inicio, como siempre; y sin recibos por entregar ya no vuelve a preguntar.
        verify(exactly = 0) { mockLockScreenManager.lock(any(), any(), any()) }
        sinAcuseFinal("lock-5")
        commandExecutor.recoverPending()
        coVerify(exactly = 1) { mockHeartbeatRepository.commandsReady(any()) }
    }

    /** Codex r1 #2: las dos que corren en cualquier pantalla. En el PIN sólo se entregan recibos: ni se leen ni se contestan hasta Inicio. */
    @Test
    fun `P1 D2 en el PIN no se procesa ninguna orden nueva, tampoco UNLOCK ni el cambio de motor`() = runTest {
        acusesComoElRepositorio(); reciboDeBorrado()
        CommandInbox(mockSecureStorage).apply {
            remember(createCommand(TpvCommandType.UNLOCK).copy(commandId = "unlock-pin"))
            remember(createCommand(TpvCommandType.RESTART, payload = mapOf("motivo" to "MOTOR_DE_COBRO")).copy(commandId = "motor-pin"))
        }
        listos()
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        acusoFinal("migra-1")
        coVerify(exactly = 0) { motorDelProceso.prepararElSiguienteArranque(any()) }
        coVerify(exactly = 0) { mockHeartbeatRepository.permitCommand(any(), any()) }
        verify(exactly = 0) { mockLockScreenManager.unlock() }
    }

    /**
     * Codex r1 #1: la orden que llega en vivo corre en el alcance de Inicio, y al borrarse la activación la app cierra Inicio antes de que pase el
     * segundo de espera. Si eso cancela el reinicio, el mismo proceso sigue vivo con el recibo de un borrado que no terminó.
     */
    @Test
    fun `P1 D2 el borrado reinicia la app aunque se cierre la pantalla que lo pidio`() = runTest {
        var cerrada = false
        commandExecutor.stopProcess = { cerrada = true }
        val inicio = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            commandExecutor.execute(createCommand(TpvCommandType.FACTORY_RESET).copy(commandId = "en-vivo"))
        }
        every { mockSecureStorage.clearAll() } answers { inicio.cancel() }
        inicio.join()
        verify(exactly = 1) { mockSecureStorage.clearAll() }
        assertThat(CommandInbox(mockSecureStorage).previousResult("en-vivo")?.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(cerrada).isTrue()
    }

    /**
     * Codex r2 #1: el SERVIDOR autorizó el traslado y se perdió su respuesta; la terminal se reinició y se pasó sola al ver que ya es de la otra
     * (hz:4c6cc82a:D18). Nadie le va a volver a dar permiso, y la orden se quedaba «ejecutando» para siempre: sin finalizar y sin aceptar otra.
     */
    @Test
    fun `P1 D2 si ya esta en la sucursal que pide el traslado, lo da por hecho sin borrar otra vez`() = runTest {
        listos(); acusesComoElRepositorio()
        val traslado = dto("migra-2", "FACTORY_RESET", """{"_deliveryProtocol":2,"_migrationIntent":{"toVenueId":"venue-nueva","assignedMerchantIds":[]}}""")
        CommandInbox(mockSecureStorage).remember(requireNotNull(traslado.toTpvCommand()))
        CommandExecutionWindow.setRoute("login")

        every { mockSecureStorage.getVenueId() } returns "venue-anterior"
        commandExecutor.recoverPending()
        coVerify(exactly = 0) { mockHeartbeatRepository.commandsReady(any()) } // en el PIN de la anterior espera a Inicio, como siempre

        every { mockSecureStorage.getVenueId() } returns "venue-nueva"
        commandExecutor.recoverPending()
        coVerifyOrder {
            mockHeartbeatRepository.commandsReady(testTerminalId)
            mockHeartbeatRepository.sendCommandAck("migra-2", testTerminalId, match { it.status == TpvCommandResultStatus.SUCCESS })
        }
        coVerify(exactly = 0) { mockHeartbeatRepository.permitCommand(any(), any()) }
        verify(exactly = 0) { mockSecureStorage.clearAll() }
    }

    /** Un recibo entregado sin haberse presentado deja la orden terminada con la sesión vieja: el panel ya no saldría de «Migrando…». */
    @Test
    fun `P1 D2 si no se pudo presentar, guarda el recibo para la siguiente vuelta`() = runTest {
        acusesComoElRepositorio(); reciboDeBorrado()
        coEvery { mockHeartbeatRepository.commandsReady(any()) } returns com.jaac.avoqado_tpv.core.domain.models.Result.Error(
            com.jaac.avoqado_tpv.core.domain.models.ApiException.NetworkError(java.io.IOException("sin red")))
        CommandExecutionWindow.setRoute("login")
        commandExecutor.recoverPending()
        sinAcuseFinal("migra-1")
        listos()
        commandExecutor.recoverPending()
        acusoFinal("migra-1")
    }

    @Test
    fun `P1 D665 sin candado fuera de Inicio la recuperación ni siquiera pregunta al servidor - como hoy`() = runTest {
        listos("lock-3" to "LOCK")
        CommandExecutionWindow.setRoute("payment")
        commandExecutor.recoverPending()
        coVerify(exactly = 0) { mockHeartbeatRepository.commandsReady(any()) }
    }

    @Test
    fun `unidad D665 execute deja pasar UNLOCK fuera de Inicio`() = runTest {
        every { mockLockScreenManager.isCurrentlyLocked() } returns true
        listOf("login", "payment", "self_update").forEachIndexed { i, ruta ->
            CommandExecutionWindow.setRoute(ruta)
            val result = commandExecutor.execute(createCommand(TpvCommandType.UNLOCK).copy(commandId = "unlock-$i"))
            assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        }
        verify(exactly = 3) { mockLockScreenManager.unlock() }
    }

    @Test
    fun `P1 D665 sin candado LOCK sigue esperando a Inicio`() = runTest {
        CommandExecutionWindow.setRoute("login")
        assertThat(commandExecutor.execute(createCommand(TpvCommandType.LOCK)).status).isEqualTo(TpvCommandResultStatus.DEFERRED)
        verify(exactly = 0) { mockLockScreenManager.lock(any(), any(), any()) }
    }

    @Test
    fun `UNLOCK command should be rejected when not locked`() = runTest {
        // Given
        every { mockLockScreenManager.isCurrentlyLocked() } returns false
        val command = createCommand(TpvCommandType.UNLOCK)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).contains("not locked")
    }

    // ========================================
    // MAINTENANCE MODE TESTS
    // ========================================

    @Test
    fun `MAINTENANCE_MODE command should call maintenanceManager enterMaintenance()`() = runTest {
        // Given
        every { mockMaintenanceManager.isCurrentlyInMaintenance() } returns false
        val command = createCommand(
            type = TpvCommandType.MAINTENANCE_MODE,
            payload = mapOf("reason" to "Software update")
        )

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        verify { mockMaintenanceManager.enterMaintenance("Software update", "Test Admin") }
    }

    @Test
    fun `MAINTENANCE_MODE command is idempotent when already in maintenance`() = runTest {
        // Given - Already in maintenance
        every { mockMaintenanceManager.isCurrentlyInMaintenance() } returns true
        val command = createCommand(TpvCommandType.MAINTENANCE_MODE)

        // When
        val result = commandExecutor.execute(command)

        // Then - Idempotent: always succeeds (2025-12-01 change)
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(result.data?.get("wasAlreadyInMaintenance")).isEqualTo(true)
    }

    // ========================================
    // EXIT MAINTENANCE TESTS
    // ========================================

    @Test
    fun `EXIT_MAINTENANCE command should call maintenanceManager exitMaintenance() when in maintenance`() = runTest {
        // Given
        every { mockMaintenanceManager.isCurrentlyInMaintenance() } returns true
        val command = createCommand(TpvCommandType.EXIT_MAINTENANCE)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        verify { mockMaintenanceManager.exitMaintenance() }
    }

    @Test
    fun `EXIT_MAINTENANCE command is idempotent when not in maintenance`() = runTest {
        // Given - Not in maintenance
        every { mockMaintenanceManager.isCurrentlyInMaintenance() } returns false
        val command = createCommand(TpvCommandType.EXIT_MAINTENANCE)

        // When
        val result = commandExecutor.execute(command)

        // Then - Idempotent: always succeeds (2025-12-01 change)
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(result.data?.get("wasInMaintenance")).isEqualTo(false)
    }

    // ========================================
    // CLEAR CACHE TESTS
    // ========================================

    @Test
    fun `CLEAR_CACHE command should return success`() = runTest {
        // Given
        val cacheDir = mockk<File>(relaxed = true)
        every { mockContext.cacheDir } returns cacheDir
        every { cacheDir.deleteRecursively() } returns true
        every { cacheDir.mkdir() } returns true

        val command = createCommand(TpvCommandType.CLEAR_CACHE)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(result.message).contains("Cache cleared")
    }

    // ========================================
    // SYNC DATA TESTS
    // ========================================

    @Test
    fun `SYNC_DATA command should reject an unsupported action`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.SYNC_DATA)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    // ========================================
    // EXPORT LOGS TESTS
    // ========================================

    @Test
    fun `EXPORT_LOGS command should reject an unsupported action with terminal info`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.EXPORT_LOGS)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    // ========================================
    // UPDATE CONFIG TESTS
    // ========================================

    @Test
    fun `UPDATE_CONFIG command should be rejected with no payload`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.UPDATE_CONFIG, payload = null)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).contains("No configuration provided")
    }

    @Test
    fun `UPDATE_CONFIG command should be rejected with empty payload`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.UPDATE_CONFIG, payload = emptyMap())

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    @Test
    fun `UPDATE_CONFIG command should reject an unsupported action with valid payload`() = runTest {
        // Given
        val command = createCommand(
            TpvCommandType.UPDATE_CONFIG,
            payload = mapOf("setting1" to "value1", "setting2" to "value2")
        )

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    // ========================================
    // REFRESH MENU TESTS
    // ========================================

    @Test
    fun `REFRESH_MENU command should reject an unsupported action`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.REFRESH_MENU)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    // ========================================
    // UPDATE MERCHANT TESTS
    // ========================================

    @Test
    fun `UPDATE_MERCHANT command should be rejected with no payload`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.UPDATE_MERCHANT, payload = null)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).contains("No merchant data provided")
    }

    @Test
    fun `UPDATE_MERCHANT command should reject an unsupported action with valid payload`() = runTest {
        // Given
        val command = createCommand(
            TpvCommandType.UPDATE_MERCHANT,
            payload = mapOf("merchantId" to "merchant_123")
        )

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    // ========================================
    // REACTIVATE TESTS
    // ========================================

    @Test
    fun `REACTIVATE command should return success`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.REACTIVATE)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
    }

    // ========================================
    // FORCE UPDATE TESTS
    // ========================================

    @Test
    fun `FORCE_UPDATE command handles missing Firebase gracefully`() = runTest {
        // Given - Firebase App Distribution is not available in unit tests
        val command = createCommand(TpvCommandType.FORCE_UPDATE)

        // When
        val result = commandExecutor.execute(command)

        // Then - Returns FAILED because FirebaseAppDistribution.getInstance() throws in unit tests
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.FAILED)
        assertThat(result.message).isNotNull()
    }

    // ========================================
    // AUTOMATION COMMANDS TESTS
    // ========================================

    @Test
    fun `SCHEDULE command should be rejected as server-side only`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.SCHEDULE)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(result.message).contains("server-side")
    }

    @Test
    fun `GEOFENCE_TRIGGER command should be rejected as server-side only`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.GEOFENCE_TRIGGER)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    @Test
    fun `TIME_RULE command should be rejected as server-side only`() = runTest {
        // Given
        val command = createCommand(TpvCommandType.TIME_RULE)

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
    }

    // ========================================
    // REMOTE_ACTIVATE — P0 fix 2026-07-11: re-parenting must re-initialize
    // the processor (restart → config refetch → NEW venue's merchants).
    // ========================================

    private fun remoteActivatePayload() = mapOf<String, Any>(
        "venueId" to "venue-NEW",
        "venueName" to "Venue Nuevo",
        "venueSlug" to "venue-nuevo",
        "venueTimezone" to "America/Mexico_City",
        "terminalId" to "term-1",
        "terminalName" to "TPV 1",
        "serialNumber" to "AVQD-TEST-001",
    )

    @Test
    fun `REMOTE_ACTIVATE restarts while holding the safe window and preserves its receipt`() = runTest {
        var stopped = false
        commandExecutor.stopProcess = {
            assertThat(CommandExecutionWindow.executing.value).isTrue()
            stopped = true
        }
        val command = createCommand(TpvCommandType.REMOTE_ACTIVATE, remoteActivatePayload())
        val result = commandExecutor.execute(command)
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(stopped).isTrue()
        assertThat(CommandInbox(mockSecureStorage).previousResult(command.commandId)?.data?.get("venueId")).isEqualTo("venue-NEW")
        verify { mockSecureStorage.saveVenueId("venue-NEW") }
        verify { mockSecureStorage.saveVenueSlug("venue-nuevo") }
        verify(exactly = if (BuildConfig.SUPPORTED_PROCESSOR == "ANGELPAY") 1 else 0) { mockAngelPayAuthRepository.logout() }
    }

    @Test
    fun `REMOTE_ACTIVATE with missing venue info is rejected and does NOT restart`() = runTest {
        // Given
        var restartScheduled = false
        commandExecutor.stopProcess = { restartScheduled = true }
        val command = createCommand(
            TpvCommandType.REMOTE_ACTIVATE,
            payload = mapOf("venueName" to "Sin venueId ni slug"),
        )

        // When
        val result = commandExecutor.execute(command)

        // Then
        assertThat(result.status).isEqualTo(TpvCommandResultStatus.REJECTED)
        assertThat(restartScheduled).isFalse()
        verify(exactly = 0) { mockSecureStorage.saveVenueId(any()) }
    }


    private companion object {
        const val MOTIVO_PENDIENTES = "Hay pagos o reembolsos pendientes de resolver"
    }
}
