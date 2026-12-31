package com.jaac.avoqado_tpv.features.shift.presentation

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.CachedShiftDao
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.util.ConnectionEventManager
import com.jaac.avoqado_tpv.core.util.ConnectivityObserver
import com.jaac.avoqado_tpv.core.util.NetworkStatus
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.shift.data.repository.PaginaPagosDelCierre
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.*
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class Task7LocalShiftViewModelTest {
    @get:Rule val main = MainDispatcherRule()
    private val repo = mockk<ShiftRepository>(relaxed = true)
    private val storage = mockk<SecureStorage>(relaxed = true)
    private val events = mockk<ConnectionEventManager>(relaxed = true)
    private val cache = mockk<CachedShiftDao>(relaxed = true)
    private val connectivity = mockk<ConnectivityObserver>(relaxed = true)
    private val permissions = mockk<PermissionsRepository>(relaxed = true)
    private val refunds = mockk<RefundQueueRepository>(relaxed = true)
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 10)
    private val network = MutableSharedFlow<NetworkStatus>(extraBufferCapacity = 10)
    private val vms = mutableListOf<ShiftViewModel>()
    private val row = LocalShiftSessionEntity("clocal00000000000000000001", "venue", "LOCAL", openingStatus = "PENDING",
        originalOpenedAt = "2026-10-28T10:00:00Z", startingCash = "50.00", openedByStaffId = "staff",
        localStatus = "OPEN", createdAt = 1, updatedAt = 1)
    private val shift = Shift(row.localSessionId, "venue", "staff", "", row.originalOpenedAt, null, ShiftStatus.OPEN,
        BigDecimal("50.00"), null, BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO,
        BigDecimal.ZERO, BigDecimal.ZERO, 0, null, localShiftSessionId = row.localSessionId, financialTotalsKnown = false)

    @Before fun setup() {
        every { storage.getVenueId() } returns "venue"
        every { storage.getStaffId() } returns "staff"
        every { storage.getToken() } returns "token"
        every { storage.isShiftSystemEnabled() } returns true
        every { repo.shiftChanges } returns changes
        every { repo.cobrosSubidos } returns MutableSharedFlow()
        every { events.connectionRestoredEvents } returns MutableSharedFlow()
        every { connectivity.observe() } returns network
        every { connectivity.getCurrentNetworkStatus() } returns com.jaac.avoqado_tpv.core.util.NetworkStatus.Available
        coEvery { permissions.hasPermission(any()) } returns true
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            shift, row, LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "PENDING", "NONE", null))
        coEvery { repo.proyeccionLocalDeCaja("venue") } returns row
        coEvery { repo.resumenLocalDeCaja("venue", row.localSessionId) } returns
            LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "PENDING", "NONE", null)
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(shift)
        coEvery { repo.getShiftHistory("venue", any()) } returns Result.Success(emptyList())
        coEvery { refunds.blockingForVenue("venue") } returns emptyList()
        coEvery { repo.pagosQueBloqueanCierre("venue", any()) } returns PaginaPagosDelCierre(0, emptyList(), 0)
    }
    @After fun cleanup() { vms.forEach { it.viewModelScope.cancel() }; unmockkAll() }
    /** D24: sin permiso de abrir se pide el PIN; sin red, quien estaba ahí lo cancela (el PIN necesita internet). */
    private val autorizacion = mockk<com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente>().also {
        coEvery { it.paraPermiso(any(), any(), any(), any(), any(), any()) } returns
            com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion.Cancelada
    }
    private val latido = com.jaac.avoqado_tpv.core.util.ConnectionStateManager()
    private fun vm() = ShiftViewModel(repo, storage, events, cache, connectivity, permissions, refunds, latido, autorizacion).also(vms::add)

    @Test fun `empty local storage and network failure allow a local opening without claiming remote absence`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } returns null
        coEvery { repo.getCachedOpenShift("venue") } returns null
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Error(ApiException.NetworkError(java.io.IOException("offline")))
        val vm = vm(); runCurrent()
        assertThat((vm.state.value as ShiftState.Error).canOpenLocally).isTrue()
        assertThat(vm.isOffline.value).isTrue()
        assertThat(vm.localCaja.value).isNull()
        coEvery { repo.openShift("venue", "staff", 750.0, null) } returns Result.Success(shift)
        vm.openShift(750.0); runCurrent()
        coVerify(exactly = 1) { repo.openShift("venue", "staff", 750.0, null) }
    }

    private fun sinNadaGuardado() {
        coEvery { repo.leerCajaLocal("venue") } returns null
        coEvery { repo.getCachedOpenShift("venue") } returns null
    }

    private fun ShiftViewModel.dejaAbrir() = (state.value as ShiftState.Error).sePuedeAbrirAqui(isOffline.value)

    /** hz:ce2d6088:D1 (Codex r1): el Inicio decía «Sin conexión · toca para abrir la caja» y Caja sólo ofrecía «Reintentar». */
    @Test fun `un error 500 deja abrir la caja en cuanto cae el latido, sin volver a preguntar`() = runTest {
        sinNadaGuardado()
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Error(ApiException.HttpError(500, "Internal Server Error"))
        val vm = vm(); runCurrent()
        assertThat(vm.dejaAbrir()).isFalse() // el latido contesta: se reintenta
        latido.updateState(hasInternet = true, hasServer = false); runCurrent()
        assertThat(vm.dejaAbrir()).isTrue()
        coVerify(exactly = 1) { repo.getCurrentShift("venue", any()) }
    }

    /** Codex r3 B1: al caer el latido se volvía a preguntar, y el error de red tapaba la negativa. */
    @Test fun `una negativa del servidor se queda aunque despues caiga el latido`() = runTest {
        sinNadaGuardado()
        coEvery { repo.getCurrentShift("venue", any()) } returnsMany listOf(
            Result.Error(ApiException.HttpError(403, "Forbidden")), Result.Error(ApiException.NetworkError(java.io.IOException("offline"))))
        val vm = vm(); runCurrent()
        assertThat(vm.dejaAbrir()).isFalse()
        latido.updateState(hasInternet = false, hasServer = false); runCurrent()
        assertThat(vm.isOffline.value).isTrue()
        assertThat(vm.dejaAbrir()).isFalse()
    }

    /** hz:ce2d6088:D1 (PAX, 30-dic): 31 s en «Cargando» con el servidor colgado. El tope lo cumple `ShiftRepository` (`CajaTrabadaSinPermisoRoomTest`). */
    @Test fun `espera 5 s al servidor si el latido ya cayo, y 10 s si todavia contesta`() = runTest {
        sinNadaGuardado()
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Error(ApiException.NetworkError(java.io.IOException("Sin respuesta")))
        latido.updateState(hasInternet = true, hasServer = false)
        val vm = vm(); runCurrent()
        coVerify(exactly = 1) { repo.getCurrentShift("venue", 5_000L) }
        assertThat(vm.dejaAbrir()).isTrue()
        latido.updateState(hasInternet = true, hasServer = true); vm(); runCurrent()
        coVerify { repo.getCurrentShift("venue", 10_000L) }
    }

    /** Si la caída del latido volviera a preguntar por la caja, «Abrir caja» saldría otra vez con el PIN de la apertura a medias. */
    @Test fun `si el latido cae mientras se abre la caja, no se vuelve a preguntar por ella`() = runTest {
        sinNadaGuardado()
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(null)
        coEvery { repo.openShift(any(), any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val vm = vm(); runCurrent()
        vm.openShift(100.0); runCurrent()
        assertThat(vm.state.value).isEqualTo(ShiftState.Loading)
        latido.updateState(hasInternet = true, hasServer = false); runCurrent()
        testScheduler.advanceTimeBy(11_000); runCurrent()
        assertThat(vm.state.value).isEqualTo(ShiftState.Loading)
        coVerify(exactly = 1) { repo.getCurrentShift("venue", any()) }
    }

    /** Codex r2 #2: releerlo en cada carga borraba el importe a medio escribir en el cierre. */
    @Test fun `el ajuste del conteo se relee al entrar a Caja, no en cada carga`() = runTest {
        every { storage.isCashReconciliationEnabled() } returns true
        val vm = vm(); runCurrent()
        every { storage.isCashReconciliationEnabled() } returns false
        vm.loadCurrentShift(); runCurrent()
        assertThat(vm.isCashReconciliationEnabled.value).isTrue()
        vm.onShiftScreenEntered(); runCurrent()
        assertThat(vm.isCashReconciliationEnabled.value).isFalse()
    }

    @Test fun `empty local storage does not bypass an explicit server denial`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } returns null
        coEvery { repo.getCachedOpenShift("venue") } returns null
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Error(ApiException.HttpError(403, "Forbidden"))
        val vm = vm(); runCurrent()
        assertThat((vm.state.value as ShiftState.Error).canOpenLocally).isFalse()
    }

    @Test fun `failed local read does not expose the offline opening path`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } throws IllegalStateException("Room unavailable")
        val vm = vm(); runCurrent()
        assertThat((vm.state.value as ShiftState.Error).canOpenLocally).isFalse()
        coVerify(exactly = 0) { repo.getCurrentShift(any(), any()) }
    }

    @Test fun `failed legacy cache read is not an empty local store`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } returns null
        coEvery { repo.getCachedOpenShift("venue") } throws IllegalStateException("Cache unavailable")
        val vm = vm(); runCurrent()
        assertThat((vm.state.value as ShiftState.Error).canOpenLocally).isFalse()
        coVerify(exactly = 0) { repo.getCurrentShift(any(), any()) }
    }

    @Test fun `offline opening alternative still denies a caller without create permission`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } returns null
        coEvery { repo.getCachedOpenShift("venue") } returns null
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Error(ApiException.NetworkError(java.io.IOException("offline")))
        coEvery { permissions.hasPermission("tpv-shifts:create") } returns false
        val vm = vm(); runCurrent()
        assertThat(vm.canOpenShift.value).isFalse()
        vm.openShift(750.0); runCurrent()
        coVerify(exactly = 0) { repo.openShift(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repo.abrirCajaConPin(any(), any(), any(), any()) }
    }

    /** D24 (Codex r1 #5): «Usar la caja vinculada» sin permiso ya no queda en gris: dice a quién pedírselo, sin PIN y sin escribir. */
    @Test fun `usar la caja vinculada sin permiso dice a quien pedirselo y no escribe nada`() = runTest {
        val vinculada = row.copy(openingStatus = "CONFIRMED", openingDisposition = "ADOPTED", serverShiftId = "cshift00000000000000000001",
            cashDrawerSessionId = "cdrawer0000000000000000001", remoteStartingCash = "100.00")
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            shift, vinculada, LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        coEvery { permissions.hasPermission("tpv-shifts:create") } returns false
        val vm = vm(); runCurrent()
        assertThat(vm.localCaja.value!!.canAdopt).isTrue()

        vm.adoptRemoteCaja(); runCurrent()

        assertThat((vm.state.value as ShiftState.Error).message).isEqualTo(
            "Tu puesto no puede cambiar de caja. Pide a un cajero, gerente o al dueño que entre y la use.")
        coVerify(exactly = 0) { repo.adoptarCajaRemotaParaNuevosGestos(any(), any()) }
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `late offline error after actor change cannot publish the opening alternative`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } returns null
        coEvery { repo.getCachedOpenShift("venue") } returns null
        val response = CompletableDeferred<Result<Shift?>>()
        coEvery { repo.getCurrentShift("venue", any()) } coAnswers { response.await() }
        val vm = vm(); runCurrent()
        every { storage.getStaffId() } returns "other-staff"
        response.complete(Result.Error(ApiException.NetworkError(java.io.IOException("offline")))); runCurrent()
        assertThat(vm.state.value).isEqualTo(ShiftState.Loading)
    }

    @Test fun `local caja is visible before history completes`() = runTest {
        val history = CompletableDeferred<Result<List<Shift>>>()
        coEvery { repo.getShiftHistory("venue", any()) } coAnswers { history.await() }
        val vm = vm(); runCurrent()
        assertThat((vm.state.value as? ShiftState.ShiftActive)?.shift?.localShiftSessionId).isEqualTo(row.localSessionId)
        assertThat(vm.isInitialLoading.value).isFalse()
    }

    @Test fun `local Success cannot clear server offline evidence`() = runTest {
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Error(ApiException.NetworkError(java.io.IOException("offline")))
        val vm = vm(); runCurrent()
        assertThat(vm.isOffline.value).isTrue()
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(shift)
        vm.loadCurrentShift(); runCurrent()
        assertThat(vm.isOffline.value).isTrue()
    }

    @Test fun `durable pending payment before close does not prevent local counted close`() = runTest {
        val vm = vm(); runCurrent()
        coEvery { repo.pagosQueBloqueanCierre("venue", any()) } returns PaginaPagosDelCierre(1, emptyList(), 0)
        val closed = shift.copy(status = ShiftStatus.CLOSED, endTime = "2026-10-28T11:00:00Z")
        coEvery { repo.closeShift("venue", shift.id, CashReconciliationAction.COUNTED, BigDecimal("72.00")) } returns Result.Success(closed)
        vm.closeShift(CashReconciliationAction.COUNTED, BigDecimal("72.00")); runCurrent()
        assertThat((vm.state.value as? ShiftState.ShiftClosed)?.shift?.status).isEqualTo(ShiftStatus.CLOSED)
        coVerify(exactly = 1) { repo.closeShift("venue", shift.id, CashReconciliationAction.COUNTED, BigDecimal("72.00")) }
    }

    @Test fun `local close summary does not wait for remote history`() = runTest {
        val vm = vm(); runCurrent()
        val history = CompletableDeferred<Result<List<Shift>>>()
        coEvery { repo.getShiftHistory("venue", any()) } coAnswers { history.await() }
        coEvery { repo.closeShift("venue", shift.id, CashReconciliationAction.SKIPPED, null) } returns
            Result.Success(shift.copy(status = ShiftStatus.CLOSED))
        vm.closeShift(CashReconciliationAction.SKIPPED); runCurrent()
        assertThat((vm.state.value as? ShiftState.ShiftClosed)?.reconciliationAction).isEqualTo(CashReconciliationAction.SKIPPED)
    }

    @Test fun `history A cannot overwrite a newer local B`() = runTest {
        val oldHistory = CompletableDeferred<Result<List<Shift>>>()
        coEvery { repo.getShiftHistory("venue", any()) } coAnswers { oldHistory.await() }
        val vm = vm(); runCurrent()
        val b = shift.copy(id = "remoteB", localShiftSessionId = "clocal00000000000000000002")
        val bRow = row.copy(localSessionId = b.localShiftSessionId!!, serverShiftId = "remoteB")
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            b, bRow, LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "PENDING", "NONE", null))
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(b)
        coEvery { repo.getShiftHistory("venue", any()) } returns Result.Success(emptyList())
        vm.loadCurrentShift(); runCurrent()
        oldHistory.complete(Result.Success(listOf(shift.copy(status = ShiftStatus.CLOSED))))
        runCurrent()
        assertThat((vm.state.value as ShiftState.ShiftActive).shift.localShiftSessionId).isEqualTo(b.localShiftSessionId)
        assertThat((vm.state.value as ShiftState.ShiftActive).shiftHistory).isEmpty()
    }

    @Test fun `local read failure cannot claim a successful caja or clear offline`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } throws IllegalStateException("SQL read failed")
        val vm = vm(); runCurrent()
        assertThat(vm.state.value).isInstanceOf(ShiftState.Error::class.java)
        coVerify(exactly = 0) { repo.getCurrentShift(any(), any()) }
    }

    @Test fun `counted close result A cannot replace explicitly adopted B on same remote pair`() = runTest {
        val closing = CompletableDeferred<Result<Shift>>()
        coEvery { repo.closeShift("venue", shift.id, CashReconciliationAction.COUNTED, BigDecimal("72.00")) } coAnswers { closing.await() }
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            shift, row.copy(openingDisposition = "ADOPTED", remoteStartingCash = "100.00"),
            LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        val vm = vm(); runCurrent()
        vm.closeShift(CashReconciliationAction.COUNTED, BigDecimal("72.00")); runCurrent()
        val b = shift.copy(id = shift.id, localShiftSessionId = "clocal00000000000000000002")
        val bRow = row.copy(localSessionId = b.localShiftSessionId!!)
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            b, bRow, LocalShiftSummary(BigDecimal("100.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(b)
        coEvery { repo.adoptarCajaRemotaParaNuevosGestos("venue", row.localSessionId) } returns Result.Success(bRow)
        vm.adoptRemoteCaja(); runCurrent()
        closing.complete(Result.Success(shift.copy(status = ShiftStatus.CLOSED)))
        runCurrent()
        assertThat((vm.state.value as ShiftState.ShiftActive).shift.localShiftSessionId).isEqualTo(b.localShiftSessionId)
    }

    @Test fun `actor changes while history awaits cannot publish old actor history`() = runTest {
        val history = CompletableDeferred<Result<List<Shift>>>()
        coEvery { repo.getShiftHistory("venue", any()) } coAnswers { history.await() }
        val vm = vm(); runCurrent()
        every { storage.getStaffId() } returns "newStaff"
        every { storage.getToken() } returns "newToken"
        history.complete(Result.Success(listOf(shift.copy(status = ShiftStatus.CLOSED))))
        runCurrent()
        assertThat((vm.state.value as ShiftState.ShiftActive).shiftHistory).isEmpty()
    }

    @Test fun `closed durable shift always defeats an open legacy cache for selling`() {
        assertThat(turnoPermiteVender(shift.copy(status = ShiftStatus.CLOSED), true, CachedShiftInfo(true, "old", 1))).isFalse()
        assertThat(turnoPermiteVender(shift.copy(status = ShiftStatus.CLOSING), true, CachedShiftInfo(true, "old", 1))).isFalse()
    }

    private fun obligation(owner: String, id: String) = LocalShiftObligation(owner, id, 1, "MANAGED", row.localSessionId)

    @Test fun `accredited current financial totals are not replaced by the local compatibility zero`() = runTest {
        val remote = "c000000000000000000000021"
        val projected = shift.copy(id = remote)
        val confirmed = row.copy(serverShiftId = remote, openingStatus = "CONFIRMED")
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            projected, confirmed, LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        val known = projected.copy(financialTotalsKnown = null, totalSales = BigDecimal("1500.00"), totalOrders = 25)
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(known)
        val vm = vm(); runCurrent()
        val visible = (vm.state.value as ShiftState.ShiftActive).shift
        assertThat(visible.totalSales).isEqualTo(BigDecimal("1500.00"))
        assertThat(visible.hasKnownFinancialTotals()).isTrue()
    }

    @Test fun `accredited exact zero stays known through the connected text adapter`() = runTest {
        val remote = "c000000000000000000000021"
        val projected = shift.copy(id = remote)
        val confirmed = row.copy(serverShiftId = remote, openingStatus = "CONFIRMED")
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            projected, confirmed, LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(projected.copy(financialTotalsKnown = null))
        val vm = vm(); runCurrent()
        assertThat((vm.state.value as ShiftState.ShiftActive).shift.financialDisplayLines()).contains("Ventas" to "$0.00")
    }

    @Test fun `fresh close review or adopted B wins over accredited DTO A before publication`() = runTest {
        val remote = "c000000000000000000000021"
        val projected = shift.copy(id = remote)
        val confirmed = row.copy(serverShiftId = remote, openingStatus = "CONFIRMED")
        val initial = com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(projected, confirmed,
            LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        for (kind in listOf("CLOSED", "REVIEW", "B")) {
            val freshRow = if (kind == "B") confirmed.copy(localSessionId = "clocal00000000000000000002", openingKind = "REMOTE", startingCash = "100.00")
                else confirmed.copy(localStatus = "CLOSED", closeStatus = kind.takeIf { it == "REVIEW" } ?: "PENDING",
                    closeOperationId = "c000000000000000000000022", countedCash = "72.00", cashReconciliationAction = "COUNTED")
            val freshShift = projected.copy(localShiftSessionId = freshRow.localSessionId,
                status = if (kind == "B") ShiftStatus.OPEN else ShiftStatus.CLOSED)
            val fresh = com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(freshShift, freshRow,
                LocalShiftSummary(freshRow.startingCash?.toBigDecimal(), freshRow.countedCash?.toBigDecimal(), freshRow.localStatus, "CONFIRMED", freshRow.closeStatus, null))
            val held = CompletableDeferred<com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot?>()
            var reads = 0
            coEvery { repo.leerCajaLocal("venue") } coAnswers { if (++reads == 1) initial else held.await() }
            coEvery { repo.getCurrentShift("venue", any()) } returns Result.Success(projected.copy(financialTotalsKnown = null, totalSales = BigDecimal("1500.00")))
            val vm = vm(); runCurrent()
            // A's financial DTO cannot appear while the current local row is still being revalidated.
            assertThat((vm.state.value as ShiftState.ShiftActive).shift.hasKnownFinancialTotals()).isFalse()
            held.complete(fresh); runCurrent()
            val visible = when (val state = vm.state.value) {
                is ShiftState.ShiftActive -> state.shift
                is ShiftState.ShiftClosed -> state.shift
                else -> error("Expected the fresh local projection")
            }
            assertThat(visible.localShiftSessionId).isEqualTo(freshRow.localSessionId)
            assertThat(visible.status).isEqualTo(freshShift.status)
            assertThat(visible.hasKnownFinancialTotals()).isFalse()
            assertThat(vm.localCaja.value?.session?.closeStatus).isEqualTo(freshRow.closeStatus)
            assertThat(vm.localCaja.value?.summary?.startingCash).isEqualTo(freshRow.startingCash?.toBigDecimal())
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `new Room B beats legacy cache A read during bootstrap`() = runTest {
        coEvery { repo.leerCajaLocal("venue") } returns null
        val cacheRead = CompletableDeferred<Shift?>()
        coEvery { repo.getCachedOpenShift("venue") } coAnswers { cacheRead.await() }
        val currentHttp = CompletableDeferred<Result<Shift?>>()
        coEvery { repo.getCurrentShift("venue", any()) } coAnswers { currentHttp.await() }
        val vm = vm(); runCurrent()
        val bRow = row.copy(localSessionId = "clocal00000000000000000002")
        val b = shift.copy(id = bRow.localSessionId, localShiftSessionId = bRow.localSessionId)
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            b, bRow, LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "PENDING", "NONE", null))
        cacheRead.complete(shift.copy(id = "old-cache-A", localShiftSessionId = null)); runCurrent()
        assertThat((vm.state.value as ShiftState.ShiftActive).shift.localShiftSessionId).isEqualTo(bRow.localSessionId)
        assertThat(vm.localCaja.value?.session?.localSessionId).isEqualTo(bRow.localSessionId)
    }

    @Test fun `local review cannot acknowledge card refund remote table or crypto generically`() = runTest {
        val page = LocalShiftObligationPage(6, listOf(obligation("PAYMENT", "5"), obligation("PAYMENT", "6"),
            obligation("ATTEMPT", "attemptA"), obligation("REFUND", "refundA"), obligation("REMOTE", "remoteA"),
            obligation("CRYPTO", "cryptoA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", page) } returns setOf(5L)
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        vm.acknowledgeLocalCash(6); vm.acknowledgeLocalCash(999); runCurrent()
        coVerify(exactly = 0) { repo.reconocerPagoEnCierreLocal(any(), any(), any(), any(), any(), any()) }
        assertThat(vm.localReview.value?.page?.total).isEqualTo(6)
        assertThat(vm.localReview.value?.cashEligible).containsExactly(5L)
    }

    /** hz:ce2d6088:D4 · El historial abierto era una foto; y al refrescarse solo no regresa a la página que ya dejaron. */
    @Test fun `el historial abierto se pone al dia cuando cambia una caja y respeta la pagina`() = runTest {
        fun pagina(offset: Int, estado: String) = com.jaac.avoqado_tpv.features.shift.data.repository.LocalShiftPage(40, listOf(row.copy(closeStatus = estado)), offset)
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nshifts:read"
        val vm = vm(); runCurrent()
        changes.emit(Unit); runCurrent()
        coVerify(exactly = 0) { repo.sesionesLocales(any(), any()) } // cerrado: no lee de más
        coEvery { repo.sesionesLocales("venue", 0) } returns pagina(0, "PENDING")
        vm.loadLocalHistory(0); runCurrent()
        coEvery { permissions.hasPermission("shifts:read") } coAnswers { awaitCancellation() } // permisos vencidos y SERVIDOR colgado
        coEvery { repo.sesionesLocales("venue", 0) } returns pagina(0, "CONFIRMED")
        changes.emit(Unit); runCurrent()
        assertThat(vm.localHistory.value!!.sessions.single().closeStatus).isEqualTo("CONFIRMED")
        val lenta = CompletableDeferred<Unit>()
        coEvery { repo.sesionesLocales("venue", 0) } coAnswers { lenta.await(); pagina(0, "REVIEW") }
        coEvery { repo.sesionesLocales("venue", 20) } returns pagina(20, "NONE")
        changes.emit(Unit); runCurrent()
        coEvery { permissions.hasPermission("shifts:read") } returns true
        vm.loadLocalHistory(20); runCurrent()
        lenta.complete(Unit); runCurrent()
        assertThat(vm.localHistory.value!!.offset).isEqualTo(20)
    }

    /** Opus código r3 #2: la caja que abrió otro aparato no avisa; se nota al actualizar Caja. */
    @Test fun `el historial abierto trae la caja nueva que abrio otro aparato`() = runTest {
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nshifts:read"
        fun pagina(vararg ids: String) = com.jaac.avoqado_tpv.features.shift.data.repository.LocalShiftPage(ids.size, ids.map { row.copy(localSessionId = it) }, 0)
        coEvery { repo.sesionesLocales("venue", 0) } returns pagina(row.localSessionId)
        val vm = vm(); runCurrent(); vm.loadLocalHistory(0); runCurrent()
        vm.refresh(); runCurrent()
        coVerify(exactly = 1) { repo.sesionesLocales(any(), any()) } // la misma caja: no lee de más
        coEvery { repo.sesionesLocales("venue", 0) } returns pagina("otra", row.localSessionId)
        coEvery { repo.leerCajaLocal("venue") } returns com.jaac.avoqado_tpv.features.shift.data.repository.CajaLocalSnapshot(
            shift, row.copy(localSessionId = "otra"), LocalShiftSummary(BigDecimal("50.00"), null, "OPEN", "CONFIRMED", "NONE", null))
        vm.refresh(); runCurrent()
        assertThat(vm.localHistory.value!!.sessions.map { it.localSessionId }).containsExactly("otra", row.localSessionId).inOrder()
    }

    private fun ventanaConRegistros() {
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns LocalShiftObligationPage(0, emptyList(), 0)
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { repo.reenviarCajaRechazada("venue", row.localSessionId) } returns true
    }

    /** hz:ce2d6088:D3 · Abrir la ventana sólo enseña; «Actualizar / enviar» vuelve a mandar la caja rechazada. */
    @Test fun `actualizar enviar vuelve a mandar la caja rechazada y abrir la ventana no`() = runTest {
        ventanaConRegistros()
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        coVerify(exactly = 0) { repo.reenviarCajaRechazada(any(), any()) }
        vm.reviewLocalCaja(row.localSessionId, enviar = true); runCurrent()
        coVerify(exactly = 1) { repo.reenviarCajaRechazada("venue", row.localSessionId) }
        assertThat(vm.localReview.value?.busy).isFalse()
        // Con la lista de permisos ya guardada tampoco la manda dos veces.
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nshifts:read"
        vm.reviewLocalCaja(row.localSessionId, enviar = true); runCurrent()
        coVerify(exactly = 2) { repo.reenviarCajaRechazada(any(), any()) }
        // Quien no puede ver la caja no la manda.
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nhome:read"
        coEvery { permissions.hasPermission("shifts:read") } returns false
        vm.reviewLocalCaja(row.localSessionId, enviar = true); runCurrent()
        coVerify(exactly = 2) { repo.reenviarCajaRechazada(any(), any()) }
    }

    /** Codex código r1 #1: con los permisos vencidos el toque esperaba al SERVIDOR, y cerrar la ventana en ese rato lo perdía. */
    @Test fun `cerrar la ventana mientras el servidor no contesta no pierde el toque`() = runTest {
        ventanaConRegistros()
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nshifts:read"
        val servidor = CompletableDeferred<Boolean>()
        val vm = vm(); runCurrent()
        coEvery { permissions.hasPermission("shifts:read") } coAnswers { servidor.await() }
        vm.reviewLocalCaja(row.localSessionId, enviar = true); runCurrent()
        vm.dismissLocalReview(); runCurrent()
        coVerify(exactly = 1) { repo.reenviarCajaRechazada("venue", row.localSessionId) }
        servidor.complete(true); runCurrent()
        coVerify(exactly = 1) { repo.reenviarCajaRechazada(any(), any()) }
        assertThat(vm.localReview.value).isNull()
    }

    /** Codex código r1 #2: con la ventana abierta el SERVIDOR la vuelve a rechazar (o la acepta) y el aviso lo dice, también en «Consultando…». */
    @Test fun `el aviso de la apertura sigue a la caja mientras la ventana esta abierta`() = runTest {
        ventanaConRegistros()
        var estado = "rechazada"
        coEvery { repo.avisoDeLaApertura("venue", row.localSessionId, any()) } answers { "$estado ${thirdArg<Boolean>()}" }
        val vm = vm(); runCurrent()
        val oye = launch { vm.avisoDeLaApertura.collect {} }; runCurrent()
        assertThat(vm.avisoDeLaApertura.value).isNull()
        vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.avisoDeLaApertura.value).isEqualTo("rechazada false")
        estado = "por enviar"; vm.reviewLocalCaja(row.localSessionId, enviar = true); runCurrent()
        assertThat(vm.avisoDeLaApertura.value).isEqualTo("por enviar true")
        val servidor = CompletableDeferred<Boolean>()
        coEvery { permissions.hasPermission("shifts:read") } coAnswers { servidor.await() }
        vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.busy).isTrue()
        estado = "rechazada"; changes.emit(Unit); runCurrent()
        assertThat(vm.avisoDeLaApertura.value).isEqualTo("rechazada true")
        servidor.complete(true); runCurrent()
        assertThat(vm.localReview.value?.busy).isFalse()
        vm.dismissLocalReview(); runCurrent()
        assertThat(vm.avisoDeLaApertura.value).isNull()
        oye.cancel()
    }

    private fun reembolso(key: String, permanent: Boolean, lastError: String?) =
        mockk<com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund> {
            every { idempotencyKey } returns key
            every { this@mockk.permanent } returns permanent
            every { this@mockk.lastError } returns lastError
            every { amount } returns BigDecimal("10.00")
        }

    /** hz:876d904b:D1 · En la caja nueva el cierre se revisa en «Registros de esta caja»: ahí la cajera lee por qué se rechazó. */
    @Test fun `el renglon de un reembolso rechazado dice la razon del servidor y uno en camino el texto de siempre`() = runTest {
        val page = LocalShiftObligationPage(2, listOf(obligation("REFUND", "refundA"), obligation("REFUND", "refundB")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", page) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(
            reembolso("refundA", permanent = true, lastError = "HTTP 400: No se pudo anotar el reembolso de \$10.00: de este cobro sólo " +
                "quedan \$9.00 por reembolsar, porque otro reembolso se registró antes. Avoqado ya abrió un caso para revisarlo con tu gerente"),
            reembolso("refundB", permanent = false, lastError = "timeout"),
            reembolso("deOtraPagina", permanent = true, lastError = "x"))
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        val textos = vm.localReview.value?.refundRejections.orEmpty()
        assertThat(textos.keys).containsExactly("refundA")
        assertThat(textos.getValue("refundA")).startsWith("Reembolso de \$10.00. No se pudo registrar. Motivo: No se pudo anotar")
        assertThat(textos.getValue("refundA")).contains("NO lo repitas")
        assertThat(textos.getValue("refundA")).doesNotContain("conciliarlo a mano")
        assertThat(textos.getValue("refundA")).doesNotContain("HTTP 400")
        // Sólo se leen las llaves de esta página, nunca toda la cola de la sucursal.
        coVerify { refunds.rejectedByKeys("venue", match { it.toSet() == setOf("refundA", "refundB") }) }
        coVerify(exactly = 0) { refunds.blockingForVenue(any()) }
    }

    @Test fun `si no se pueden leer los reembolsos la lista sale igual con el texto de siempre`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", page) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } throws IllegalStateException("room")
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.page?.total).isEqualTo(1)
        assertThat(vm.localReview.value?.refundRejections).isEmpty()
        // hz:876d904b:D2 (Codex r1 #6): sin el motivo tampoco sale «Ya lo vi»; la ventana lo dice y cómo recuperarlo.
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isFalse()
        assertThat(vm.localReview.value?.error).contains("Actualizar / enviar")
    }

    /** hz:876d904b:D2 · En la caja nueva un reembolso rechazado para siempre se libera con «Ya lo vi», igual que en la vieja. */
    @Test fun `ya lo vi libera solo el reembolso rechazado para siempre de la pagina y recarga la lista`() = runTest {
        val page = LocalShiftObligationPage(2, listOf(obligation("REFUND", "refundA"), obligation("REFUND", "refundB")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(
            reembolso("refundA", permanent = true, lastError = "HTTP 400: no"), reembolso("refundB", permanent = false, lastError = "timeout"))
        coEvery { repo.reconocerReembolsoEnCierreLocal(row.localSessionId, "refundA", "venue", "staff", "token", any()) } returns 1
        every { storage.getString("permissions_cache", null) } returns "venue|staff\ntpv-shifts:close,shifts:read"
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        // Uno en camino (puede subir solo) y uno de otra página no se pueden marcar.
        vm.acknowledgeLocalRefund("refundB"); vm.acknowledgeLocalRefund("deOtraPagina"); runCurrent()
        coVerify(exactly = 0) { repo.reconocerReembolsoEnCierreLocal(any(), any(), any(), any(), any(), any()) }
        vm.acknowledgeLocalRefund("refundA"); runCurrent()
        coVerify(exactly = 1) { repo.reconocerReembolsoEnCierreLocal(row.localSessionId, "refundA", "venue", "staff", "token", any()) }
        coVerify(exactly = 2) { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) }
        assertThat(vm.localReview.value?.error).isNull()
        assertThat(vm.localReview.value?.busy).isFalse()
    }

    @Test fun `ya lo vi sin permiso de cerrar la caja no libera el reembolso`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(reembolso("refundA", permanent = true, lastError = "HTTP 400: no"))
        every { storage.getString("permissions_cache", null) } returns "venue|staff\ntpv-shifts:close,shifts:read"
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isTrue()
        coEvery { permissions.hasPermission("tpv-shifts:close") } returns false
        vm.acknowledgeLocalRefund("refundA"); runCurrent()
        assertThat(vm.localReview.value?.error).contains("permiso")
        // Codex r2 #4: tras el «sin permiso», el botón ya no sale.
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isFalse()
        assertThat(vm.localReview.value?.busy).isFalse()
        coVerify(exactly = 0) { repo.reconocerReembolsoEnCierreLocal(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `quien no puede cerrar la caja ve el motivo pero no el boton de ya lo vi`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(reembolso("refundA", permanent = true, lastError = "HTTP 400: no"))
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nshifts:read"
        val vm = vm(); runCurrent()
        clearMocks(permissions, answers = false, recordedCalls = true)  // el arranque de Caja ya preguntó (Codex r3 #1)
        vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.refundRejections?.keys).containsExactly("refundA")
        // Codex r2 #2 y r4 #1: decidirlo no pregunta a la red (la lista ya se leyó con shifts:read).
        coVerify(exactly = 0) { permissions.hasPermission("tpv-shifts:close") }
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isFalse()
        vm.acknowledgeLocalRefund("refundA"); runCurrent()
        coVerify(exactly = 0) { repo.reconocerReembolsoEnCierreLocal(any(), any(), any(), any(), any(), any()) }
    }

    /** Codex r3 #2: el permiso recién dado llega con «Actualizar / enviar», que vuelve a leer la lista de permisos guardada. */
    @Test fun `el permiso recien dado aparece al tocar actualizar enviar`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(reembolso("refundA", permanent = true, lastError = "HTTP 400: no"))
        every { storage.getString("permissions_cache", null) } returns "venue|staff\nshifts:read"
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isFalse()
        every { storage.getString("permissions_cache", null) } returns "venue|staff\ntpv-shifts:close,shifts:read"
        vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isTrue()
    }

    /** Codex r4 #2: la credencial se renueva mientras se lee la lista (también la recarga tras «Ya lo vi»): no se queda en «Consultando…». */
    @Test fun `la sesion renovada a media lectura no deja la lista en consultando`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } answers {
            every { storage.getToken() } returns "token-renovado"
            page
        }
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns emptyList()
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        assertThat(vm.localReview.value?.busy).isFalse()
        assertThat(vm.localReview.value?.error).isEqualTo(TEXTO_SESION_CAMBIO_EN_LA_LISTA)
    }

    /** Codex r3 #3: la sesión se renueva a media escritura (la transacción la rechaza): la ventana no se queda en «Consultando…». */
    @Test fun `ya lo vi con la sesion renovada a media escritura vuelve con un aviso y no se queda ocupado`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(reembolso("refundA", permanent = true, lastError = "HTTP 400: no"))
        every { storage.getString("permissions_cache", null) } returns "venue|staff\ntpv-shifts:close,shifts:read"
        coEvery { repo.reconocerReembolsoEnCierreLocal(any(), any(), any(), any(), any(), any()) } answers {
            every { storage.getToken() } returns "token-renovado"
            throw IllegalStateException("La sesión cambió. Vuelve a abrir Caja para revisar el reembolso.")
        }
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        vm.acknowledgeLocalRefund("refundA"); runCurrent()
        assertThat(vm.localReview.value?.busy).isFalse()
        assertThat(vm.localReview.value?.error).contains("Vuelve a intentar")
        assertThat(vm.localReview.value?.puedeLiberarReembolsos).isTrue()
    }

    @Test fun `ya lo vi que no cambia ninguna fila lo dice y conserva el renglon`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("REFUND", "refundA")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        coEvery { refunds.rejectedByKeys("venue", any()) } returns listOf(reembolso("refundA", permanent = true, lastError = "HTTP 400: no"))
        coEvery { repo.reconocerReembolsoEnCierreLocal(any(), any(), any(), any(), any(), any()) } returns 0
        every { storage.getString("permissions_cache", null) } returns "venue|staff\ntpv-shifts:close,shifts:read"
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        vm.acknowledgeLocalRefund("refundA"); runCurrent()
        assertThat(vm.localReview.value?.error).contains("No se pudo marcar el reembolso")
        assertThat(vm.localReview.value?.page?.total).isEqualTo(1)
    }

    @Test fun `local cash review checks current permission and preserves pending on denial`() = runTest {
        val page = LocalShiftObligationPage(1, listOf(obligation("PAYMENT", "5")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", page) } returns setOf(5L)
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        coEvery { permissions.hasPermission("tpv-shifts:close") } returns false
        vm.acknowledgeLocalCash(5); runCurrent()
        assertThat(vm.localReview.value?.busy).isFalse()
        assertThat(vm.localReview.value?.error).contains("permiso")
        coVerify(exactly = 0) { repo.reconocerPagoEnCierreLocal(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `local review page A cannot overwrite selected page B`() = runTest {
        val held = CompletableDeferred<LocalShiftObligationPage>()
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } coAnswers { held.await() }
        val b = "clocal00000000000000000002"
        val pageB = LocalShiftObligationPage(1, listOf(obligation("CRYPTO", "keyB")), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", b, 0) } returns pageB
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        vm.reviewLocalCaja(b); runCurrent()
        held.complete(LocalShiftObligationPage(100, emptyList(), 0)); runCurrent()
        assertThat(vm.localReview.value?.sessionId).isEqualTo(b)
        assertThat(vm.localReview.value?.page?.total).isEqualTo(1)
    }

    @Test fun `cold UI recovers crypto by the selected Room owner K without issuing a QR`() = runTest {
        val key = "c000000000000000000000001"
        val page = LocalShiftObligationPage(1, listOf(obligation("CRYPTO", key)), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", page) } returns emptySet()
        coEvery { repo.consultarCriptoDurable("venue", key) } returns com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto(
            paymentId = key, operation = com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationDto(key, "UNCERTAIN", "PENDING", false))
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        vm.queryLocalCrypto("not-the-owner"); vm.queryLocalCrypto(key); runCurrent()
        coVerify(exactly = 1) { repo.consultarCriptoDurable("venue", key) }
        coVerify(exactly = 0) { repo.consultarCriptoDurable("venue", "not-the-owner") }
        coVerify(exactly = 0) { repo.iniciarCriptoDurable(any(), any(), any()) }
        assertThat(vm.localReview.value?.error).contains("no está confirmado")
    }

    @Test fun `crypto query A cannot replace review B when its reply arrives late`() = runTest {
        val key = "c000000000000000000000001"
        val page = LocalShiftObligationPage(1, listOf(obligation("CRYPTO", key)), 0)
        coEvery { repo.obligacionesDelCierreLocal("venue", row.localSessionId, 0) } returns page
        coEvery { repo.efectivoRevisableDelCierre("venue", any()) } returns emptySet()
        val held = CompletableDeferred<com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto>()
        coEvery { repo.consultarCriptoDurable("venue", key) } coAnswers { held.await() }
        val vm = vm(); runCurrent(); vm.reviewLocalCaja(row.localSessionId); runCurrent()
        vm.queryLocalCrypto(key); runCurrent()
        val b = "clocal00000000000000000002"
        coEvery { repo.obligacionesDelCierreLocal("venue", b, 0) } returns LocalShiftObligationPage(0, emptyList(), 0)
        vm.reviewLocalCaja(b); runCurrent()
        held.complete(com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto(paymentId = key)); runCurrent()
        assertThat(vm.localReview.value?.sessionId).isEqualTo(b)
        assertThat(vm.localReview.value?.error).isNull()
    }
}
