package com.jaac.avoqado_tpv.features.shift.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.shift.data.dto.*
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.AutorizacionDeCierre
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationAction
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/**
 * Permisos 4d-3 (hz:a3cf9914:D28, «como Square», plan v4.1): la CAJERA sin «Cerrar caja» toca el botón, un gerente pone su PIN y ella
 * hace el cierre normal. El token del PIN viaja DENTRO del cierre guardado (no hay otro almacén que se pueda perder) y el cierre usa el
 * `operationId` con que se pidió el PIN. Lo sube quien esté dentro después, siempre con ese token.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class CierreConPinRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = mockk<SecureStorage>(relaxed = true)
    private val api = mockk<ApiService>()
    private lateinit var db: AvoqadoDatabase
    private lateinit var repo: ShiftRepository
    private var actor = "cajera"
    private var permisos = "payments:create"
    private val venue = "v1"
    private val caja = "c000000000000000000000001"
    private val drawer = "c000000000000000000000002"
    private val op = "c000000000000000000000009"

    @Before fun setup() {
        every { storage.getVenueId() } returns venue
        every { storage.getStaffId() } answers { actor }
        every { storage.getToken() } returns "token"
        every { storage.getKioskVenueId() } returns null
        every { storage.contains("enable_shifts") } returns true
        every { storage.getBoolean("enable_shifts", true) } returns true
        every { storage.getString("permissions_cache", null) } answers { "$venue|$actor\n$permisos" }
        db = Room.databaseBuilder(context, AvoqadoDatabase::class.java, "cierre-con-pin").allowMainThreadQueries().build()
        repo = ShiftRepository(api, db, storage, db.cachedShiftDao(), mockk<RefundQueueRepository>(relaxed = true), appContext = context)
        coEvery { api.getKnownShiftState(any(), any()) } returns Response.error(404, "missing".toResponseBody())
    }
    @After fun cleanup() { db.close(); context.deleteDatabase("cierre-con-pin") }

    private fun remota(): ShiftDto = Gson().fromJson("""{
        "id":"$caja","venueId":"v1","staffId":"cajera","startTime":"2026-12-20T10:00:00Z","status":"OPEN",
        "startingCash":"50.00","totalSales":"0","totalTips":"0","totalOrders":0,"totalCashPayments":"0",
        "totalCardPayments":"0","totalVoucherPayments":"0","totalOtherPayments":"0","totalProductsSold":0,
        "cashDrawerSessionId":"$drawer","openingDisposition":"OWN","fondoAplicado":"50.00"} """, ShiftDto::class.java)
    private suspend fun abierta() = repo.registrarCajaRemotaConocida(venue, remota()).getOrThrow()
    private fun conPin(shiftId: String = caja, staffId: String = "cajera") = AutorizacionDeCierre("tk-1", op, shiftId, staffId)
    private fun cerradaEnElServidor(row: com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity) = ShiftOperationDto(
        operationId = row.closeOperationId, kind = "CLOSE", state = "APPLIED", closedAtLocal = row.closedAtLocal,
        cashDrawerSessionId = row.cashDrawerSessionId, submittedCountedCash = row.countedCash, countApplied = true, pairStatus = "COMPLETE",
        autorizadoPor = "Luis Prueba", contadoPor = "Ana Prueba")

    @Test fun `la cajera sin la casilla guarda su cierre con el token y la operacion del PIN`() = runTest {
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin()).getOrThrow()
        val row = db.localShiftSessionDao().leer(venue, a.localSessionId)!!
        assertThat(row.localStatus).isEqualTo("CLOSED")
        assertThat(row.closeOperationId).isEqualTo(op)
        val pedido = Gson().fromJson(row.closeRequestJson, LocalCloseShiftRequest::class.java)
        assertThat(pedido.autorizacionDelCierre?.token).isEqualTo("tk-1")
        assertThat(pedido.staffId).isEqualTo("cajera")
    }

    @Test fun `sin PIN la cajera sin la casilla no puede cerrar (regresion)`() = runTest {
        val a = abierta()
        val r = repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"))
        assertThat(r.isError).isTrue()
        assertThat(db.localShiftSessionDao().leer(venue, a.localSessionId)!!.localStatus).isEqualTo("OPEN")
    }

    @Test fun `si la caja cambio mientras contaba no se guarda nada`() = runTest {
        val a = abierta()
        val r = repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"),
            autorizacion = conPin(shiftId = "c000000000000000000000077"))
        assertThat(r.isError).isTrue()
        assertThat((r as com.jaac.avoqado_tpv.core.domain.models.Result.Error).exception.message).contains("La caja cambió. Vuelve a abrir Caja.")
        assertThat(db.localShiftSessionDao().leer(venue, a.localSessionId)!!.localStatus).isEqualTo("OPEN")
    }

    @Test fun `si entro otra persona despues del PIN no se guarda a nombre de nadie`() = runTest {
        val a = abierta()
        actor = "otra"
        val r = repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin())
        assertThat(r.isError).isTrue()
        assertThat(db.localShiftSessionDao().leer(venue, a.localSessionId)!!.localStatus).isEqualTo("OPEN")
    }

    @Test fun `el relevo sin la casilla sube el cierre de la cajera con su token`() = runTest {
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin()).getOrThrow()
        actor = "relevo"
        permisos = "orders:read"
        val enviados = mutableListOf<CloseShiftRequest>()
        coEvery { api.closeShift(venue, caja, any()) } coAnswers {
            enviados += thirdArg<CloseShiftRequest>()
            val row = db.localShiftSessionDao().porReproducir(venue).first { it.closeOperationId == op }
            Response.success(ShiftResponse(true, remota().copy(status = "CLOSED"), operation = cerradaEnElServidor(row)))
        }
        assertThat(repo.sincronizarCierresLocales(venue)).isEqualTo(1)
        assertThat(enviados.single().autorizacionDelCierre?.token).isEqualTo("tk-1")
        assertThat(enviados.single().operationId).isEqualTo(op)
        assertThat(db.localShiftSessionDao().leer(venue, a.localSessionId)!!.closeStatus).isEqualTo("CONFIRMED")
    }

    @Test fun `respuesta perdida - la consulta por llave lleva el token y acredita sin reenviar`() = runTest {
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin()).getOrThrow()
        coEvery { api.closeShift(venue, caja, any()) } throws IOException("respuesta perdida")
        assertThat(repo.sincronizarCierresLocales(venue)).isEqualTo(0)
        val row = db.localShiftSessionDao().leer(venue, a.localSessionId)!!
        coEvery { api.getShiftOperation(venue, op, "tk-1") } returns Response.success(ShiftOperationResponse(true, cerradaEnElServidor(row),
            ShiftOperationShiftDto(id = caja, status = "CLOSED")))
        assertThat(repo.sincronizarCierresLocales(venue)).isEqualTo(1)
        coVerify(exactly = 1) { api.closeShift(any(), any(), any()) }
        coVerify(exactly = 1) { api.getShiftOperation(venue, op, "tk-1") }
        assertThat(db.localShiftSessionDao().leer(venue, a.localSessionId)!!.closeStatus).isEqualTo("CONFIRMED")
    }

    @Test fun `un cierre normal no manda autorizacion ni encabezado (regresion)`() = runTest {
        permisos = "payments:create,tpv-shifts:close"
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25")).getOrThrow()
        val enviados = mutableListOf<CloseShiftRequest>()
        coEvery { api.closeShift(venue, caja, any()) } coAnswers {
            enviados += thirdArg<CloseShiftRequest>()
            val row = db.localShiftSessionDao().porReproducir(venue).first()
            Response.success(ShiftResponse(true, remota().copy(status = "CLOSED"), operation = cerradaEnElServidor(row)))
        }
        assertThat(repo.sincronizarCierresLocales(venue)).isEqualTo(1)
        assertThat(enviados.single().autorizacionDelCierre).isNull()
    }

    @Test fun `Codex r1 #3 quien no ve la caja no ve el fondo que guardo otra persona`() = runTest {
        abierta()
        assertThat(repo.leerCajaLocal(venue)!!.summary.startingCash).isEquivalentAccordingToCompareTo(BigDecimal("50.00"))
        actor = "cocina"; permisos = "orders:read"
        assertThat(repo.leerCajaLocal(venue)!!.summary.startingCash).isNull()
    }

    @Test fun `Codex r1 #3 la caja que entro sin fondo se rellena al leerla quien si lo ve`() = runTest {
        actor = "cocina"; permisos = "orders:read"
        val sinFondo = Gson().fromJson(Gson().toJson(remota()).replace("\"startingCash\":\"50.00\"", "\"startingCash\":null"), ShiftDto::class.java)
        repo.registrarCajaRemotaConocida(venue, sinFondo).getOrThrow()
        actor = "cajera"; permisos = "payments:create"
        assertThat(repo.leerCajaLocal(venue)!!.summary.startingCash).isNull()
        repo.registrarCajaRemotaConocida(venue, remota()).getOrThrow()
        assertThat(repo.leerCajaLocal(venue)!!.summary.startingCash).isEquivalentAccordingToCompareTo(BigDecimal("50.00"))
    }

    @Test fun `Codex r2 #2 si el SERVIDOR rechaza el PIN el cierre pasa a revision y no se reintenta`() = runTest {
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin()).getOrThrow()
        coEvery { api.closeShift(venue, caja, any()) } returns Response.error(403,
            "{\"message\":\"Ese PIN no autoriza este cierre\",\"code\":\"AUTORIZACION_NO_SIRVE\"}".toResponseBody())
        assertThat(repo.sincronizarCierresLocales(venue)).isEqualTo(0)
        val row = db.localShiftSessionDao().leer(venue, a.localSessionId)!!
        assertThat(row.closeStatus).isEqualTo("REVIEW")
        assertThat(row.lastError).contains("PIN")
        repo.sincronizarCierresLocales(venue)
        coVerify(exactly = 1) { api.closeShift(any(), any(), any()) }
    }

    @Test fun `Codex r2 #2 otro 403 sin ese codigo deja el cierre pendiente (regresion)`() = runTest {
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin()).getOrThrow()
        coEvery { api.closeShift(venue, caja, any()) } returns Response.error(403, "{\"message\":\"otro\"}".toResponseBody())
        repo.sincronizarCierresLocales(venue)
        assertThat(db.localShiftSessionDao().leer(venue, a.localSessionId)!!.closeStatus).isEqualTo("PENDING")
    }

    @Test fun `Codex r3 #4 el comprobante real del SERVIDOR conserva quien conto`() = runTest {
        val a = abierta()
        repo.guardarCierreLocal(venue, a.localSessionId, CashReconciliationAction.COUNTED, BigDecimal("61.25"), autorizacion = conPin()).getOrThrow()
        coEvery { api.closeShift(venue, caja, any()) } coAnswers {
            val row = db.localShiftSessionDao().porReproducir(venue).first { it.closeOperationId == op }
            Response.success(ShiftResponse(true, remota().copy(status = "CLOSED"), operation = cerradaEnElServidor(row)))
        }
        repo.sincronizarCierresLocales(venue)
        val row = db.localShiftSessionDao().leer(venue, a.localSessionId)!!
        val ui = com.jaac.avoqado_tpv.features.shift.presentation.CajaLocalPresentation(row, repo.leerCajaLocal(venue)!!.summary)
        assertThat(ui.knownLines).containsAtLeast("Contó: Ana Prueba", "Autorizó: Luis Prueba")
    }

    @Test fun `Codex r3 #3 quien no ve la caja no ve el fondo en la caja, el turno ni el historial`() = runTest {
        abierta()
        actor = "cocina"; permisos = "orders:read"
        val foto = repo.leerCajaLocal(venue)!!
        assertThat(foto.row.startingCash).isNull()
        assertThat(foto.row.remoteStartingCash).isNull()
        assertThat(foto.shift.startingCash.signum()).isEqualTo(0)
        assertThat(repo.sesionesLocales(venue, 0).sessions.single().startingCash).isNull()
    }

    @Test fun `Codex r3 #3 la lectura normal de Caja sin ver turnos rellena el fondo que faltaba`() = runTest {
        actor = "cocina"; permisos = "orders:read"
        val sinFondo = Gson().fromJson(Gson().toJson(remota()).replace("\"startingCash\":\"50.00\"", "\"startingCash\":null"), ShiftDto::class.java)
        repo.registrarCajaRemotaConocida(venue, sinFondo).getOrThrow()
        actor = "cajera"; permisos = "payments:create"
        coEvery { api.getCurrentShift(venue) } returns Response.error(403, "{}".toResponseBody())
        coEvery { api.getShiftIdentity(venue, caja) } returns Response.success(ShiftIdentityResponse(
            ShiftIdentityDto(caja, venue, "OPEN", "2026-12-20T10:00:00Z", "cajera", "50.00", drawer), KnownShiftState(caja, venue, "OPEN")))
        repo.getCurrentShift(venue)
        assertThat(repo.leerCajaLocal(venue)!!.summary.startingCash).isEquivalentAccordingToCompareTo(BigDecimal("50.00"))
    }
}
