package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EvidenciaDelServidor
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.TextoDeLaCajera
import com.avoqado.cobropropio.libreta.textoDeLaCajera
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.di.DatabaseModule
import com.jaac.avoqado_tpv.core.di.SocketModule
import com.jaac.avoqado_tpv.core.domain.models.Result as AppResult
import com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio
import com.jaac.avoqado_tpv.features.cobropropio.MarcaDelFinal
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptResultDto
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptStatusResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.shift.data.task5RoomShiftRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.socket.client.IO
import io.socket.client.Socket
import io.socket.emitter.Emitter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.math.BigDecimal
import java.net.URI

/**
 * Task 16 (C9, C15): la evidencia de dinero del SERVIDOR va a la tabla donde vive el folio, por sus DOS escritores (el aviso S5 del
 * socket y la consulta S6 de `LedgerServerRecovery`), sobre la base de la app en disco (`DatabaseModule`) para leerla tras reabrir.
 * Sin PAN, BIN, últimos 4 ni tags EMV: los folios llevan la tarjeta vacía.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class EvidenciaEnElFolioTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = mockk<SecureStorage>(relaxed = true)
    private var db: AvoqadoDatabase = abrir()

    @After fun cerrar() {
        runCatching { db.close() }
        unmockkAll()
        context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME)
    }

    private fun abrir(): AvoqadoDatabase = DatabaseModule.provideDatabase(context)
    private fun reabrir() { db.close(); db = abrir() }

    private fun libreta() = Libreta.sobre(db, db.libretaDao(), MarcaDelFinal(db.paymentAttemptDao()))
    private fun ledger() = PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))
    private fun evidencia(ledger: PaymentAttemptLedger) = EvidenciaEnElFolio(ledger, { libreta() }, { db.libretaDao() })

    /** El aviso S5 por el socket REAL (su listener capturado), con la evidencia cableada a esta base. */
    private fun avisoDelSocket(
        attemptId: String,
        pagoId: String,
        armar: (PaymentAttemptLedger) -> SocketManager = { ledger ->
            SocketManager(storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), ledger, evidencia(ledger))
        },
    ) {
        val socket = mockk<Socket>(relaxed = true)
        val escuchas = mutableMapOf<String, Emitter.Listener>()
        every { socket.on(any(), any()) } answers { escuchas[firstArg()] = secondArg(); socket }
        every { socket.connected() } returns false
        mockkStatic(IO::class)
        every { IO.socket(any<URI>(), any<IO.Options>()) } returns socket
        every { storage.getVenueId() } returns VENUE
        armar(ledger()).connect("https://socket.prueba.test", "token")
        checkNotNull(escuchas["terminal:payment_confirmed"]).call(
            JSONObject().put("requestId", "req-1").put("attemptId", attemptId).put("paymentId", pagoId)
                .put("amountCents", IMPORTE).put("tipCents", 0).put("via", "webhook"),
        )
    }

    /** La consulta S6 de `LedgerServerRecovery` que trae dinero del banco sin Payment (`processorEvidence = APPROVED`). */
    private fun consultaS6(attemptId: String) = runBlocking {
        val api = mockk<TerminalAttemptApiService>()
        coEvery { api.getAttemptStatus(VENUE, attemptId) } returns Response.success(
            TerminalAttemptStatusResponse(
                success = true, attemptId = attemptId, requestId = null,
                attempt = TerminalAttemptResultDto(attemptId = attemptId, outcome = "NOT_RECORDED", processorEvidence = "APPROVED"),
            ),
        )
        val ledger = ledger()
        LedgerServerRecovery(db.paymentAttemptDao(), ledger, api, evidencia(ledger)).recoverOne(VENUE, attemptId, 5_000L)
    }

    private fun esperar(que: String, cumple: () -> Boolean) {
        val limite = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < limite) { if (cumple()) return; Thread.sleep(20) }
        throw AssertionError("No se cumplió: $que")
    }

    private fun filaDelMotor(id: String) = runBlocking { withContext(Dispatchers.IO) { db.libretaDao().buscar(id) } }
    private fun filaDeLaApp(id: String) = runBlocking { db.paymentAttemptDao().getById(id) }

    // ── C15: con pago y sin pago ──────────────────────────────────────────────────────────────────────────────────────

    @Test fun `evidencia con pago acreditado sobre una incierta`() {
        val f = sembrar(folio(EstadoDelIntento.NO_SE))
        avisoDelSocket(f.attemptId, PAGO)
        esperar("la evidencia del socket quedó en intentos") { filaDelMotor(f.attemptId)?.servidorEvidencia != null }

        reabrir()
        val leida = checkNotNull(filaDelMotor(f.attemptId))
        assertThat(textoDeLaCajera(leida, trabajoVivo = false).texto).isEqualTo(TextoDeLaCajera.COBRADO)
        assertThat(leida.estado).isEqualTo(EstadoDelIntento.NO_SE)
        assertThat(leida.registro).isEqualTo(EstadoDelRegistro.REGISTRADO)
        assertThat(leida.servidorPagoId).isEqualTo(PAGO)
        assertThat(filaDeLaApp(f.attemptId)).isNull()
        assertThat(runBlocking { caja().guardarCierreLocal(VENUE, SESION) }).isInstanceOf(AppResult.Success::class.java)
        assertThat(db.localShiftSessionDao().let { runBlocking { it.leer(VENUE, SESION) } }!!.localStatus).isEqualTo("CLOSED")
    }

    /**
     * Sin pago la fila queda PENDIENTE y obliga, ya como aprobado que «se está registrando» (rutas A1): el registrador la toma con
     * el mismo POST por folio y la caja cierra (`CierreConElMotorTest` d2, `RegistroPorFolioTest`).
     */
    /** Fix 1: en producción el `SocketManager` lo arma `SocketModule`; la evidencia del aviso de un folio del motor llega a `intentos`. */
    @Test fun `el socket armado por SocketModule manda la evidencia del motor a intentos`() {
        val f = sembrar(folio(EstadoDelIntento.NO_SE))
        avisoDelSocket(f.attemptId, PAGO) { ledger ->
            SocketModule.provideSocketManager(storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), ledger, evidencia(ledger))
        }
        esperar("la evidencia del socket quedó en intentos") { filaDelMotor(f.attemptId)?.servidorEvidencia != null }

        reabrir()
        val leida = checkNotNull(filaDelMotor(f.attemptId))
        assertThat(leida.registro).isEqualTo(EstadoDelRegistro.REGISTRADO)
        assertThat(leida.servidorPagoId).isEqualTo(PAGO)
        assertThat(filaDeLaApp(f.attemptId)).isNull()
    }

    @Test fun `evidencia sin pago acreditado`() {
        val f = sembrar(folio(EstadoDelIntento.NO_SE))
        val destino = runBlocking { evidencia(ledger()).marcar(VENUE, f.attemptId, null, 5_000L) }
        assertThat(destino).isInstanceOf(EvidenciaEnElFolio.Destino.Motor::class.java)
        assertThat(destino.marca.getOrNull()).isTrue()

        reabrir()
        val leida = checkNotNull(filaDelMotor(f.attemptId))
        assertThat(textoDeLaCajera(leida, trabajoVivo = false).texto).isEqualTo(TextoDeLaCajera.COBRADO)
        assertThat(leida.registro).isEqualTo(EstadoDelRegistro.PENDIENTE)
        assertThat(leida.servidorPagoId).isNull()
        val cierre = runBlocking { caja().guardarCierreLocal(VENUE, SESION) }
        assertThat((cierre as AppResult.Error).exception.userMessage).contains("se está registrando en Avoqado")
        assertThat(runBlocking { db.localShiftSessionDao().leer(VENUE, SESION) }!!.localStatus).isEqualTo("OPEN")
    }

    // ── C9: el folio heredado de la migración y las otras sucursales ───────────────────────────────────────────────────

    @Test fun `el folio heredado de la migracion va a payment_attempts por el socket`() {
        val folio = AttemptId.nuevo().valor // 32 hex, como `MigracionAlMotorTest`
        heredado(folio)
        avisoDelSocket(folio, PAGO)
        esperar("la evidencia quedó en payment_attempts") { filaDeLaApp(folio)?.serverProcessorEvidence != null }

        reabrir()
        assertThat(filaDeLaApp(folio)!!.serverProcessorEvidence).isEqualTo(PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED)
        assertThat(filaDelMotor(folio)).isNull()
    }

    @Test fun `el folio heredado de la migracion va a payment_attempts por LedgerServerRecovery`() {
        val folio = AttemptId.nuevo().valor
        heredado(folio)
        consultaS6(folio)

        reabrir()
        assertThat(filaDeLaApp(folio)!!.serverProcessorEvidence).isEqualTo(PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED)
        assertThat(filaDelMotor(folio)).isNull()
    }

    /**
     * `recoverOne` sólo llega a un folio con fila en `payment_attempts`; uno del motor la tiene sólo si nació antes de la Task 16
     * (las dos filas). Con fila en `intentos` de ESTA sucursal, la evidencia va a `intentos` y no a la de la app.
     */
    @Test fun `un folio nuevo por LedgerServerRecovery tambien va a intentos`() {
        val f = sembrar(folio(EstadoDelIntento.NO_SE))
        heredado(f.attemptId)
        consultaS6(f.attemptId)

        reabrir()
        assertThat(filaDelMotor(f.attemptId)!!.servidorEvidencia).isEqualTo(EvidenciaDelServidor.APROBADO)
        assertThat(filaDeLaApp(f.attemptId)!!.serverProcessorEvidence).isNull()
    }

    @Test fun `otra sucursal con el mismo folio no se toca`() {
        val f = sembrar(folio(EstadoDelIntento.NO_SE).copy(venueId = "venue-2", shiftMembership = "NO_SHIFT_SYSTEM"))
        val destino = runBlocking { evidencia(ledger()).marcar(VENUE, f.attemptId, PAGO, 5_000L) }
        assertThat(destino).isInstanceOf(EvidenciaEnElFolio.Destino.App::class.java)

        reabrir()
        val leida = checkNotNull(filaDelMotor(f.attemptId))
        assertThat(leida.servidorEvidencia).isNull()
        assertThat(leida.registro).isNull()
        assertThat(leida.servidorPagoId).isNull()
    }

    @Test fun `la evidencia no degrada un NO_SE_COBRO a otro estado`() {
        val f = sembrar(folio(EstadoDelIntento.NO_SE_COBRO))
        runBlocking { evidencia(ledger()).marcar(VENUE, f.attemptId, null, 5_000L) }

        reabrir()
        val leida = checkNotNull(filaDelMotor(f.attemptId))
        assertThat(leida.estado).isEqualTo(EstadoDelIntento.NO_SE_COBRO)
        assertThat(leida.servidorEvidencia).isEqualTo(EvidenciaDelServidor.APROBADO)
        assertThat(textoDeLaCajera(leida, trabajoVivo = false).texto).isEqualTo(TextoDeLaCajera.COBRADO)
    }

    // ── La base, la caja y las filas ────────────────────────────────────────────────────────────────────────────────────

    private fun caja() = task5RoomShiftRepository(db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true)

    /** Un folio del motor de la caja abierta, con su contexto completo y la tarjeta vacía; siembra también la sesión OPEN. */
    private fun folio(estado: EstadoDelIntento, id: String = AttemptId.nuevo().valor) = IntentoEntity(
        attemptId = id, operacion = Operacion.VENTA, venueId = VENUE, importeCentavos = IMPORTE, vinculado = false,
        posId = "pos-prueba", serieBlumon = "serie-prueba", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba",
        origen = Origen.LOCAL_SIN_SOLICITUD, estado = estado, procesoId = "p0", creadoEnMs = 1, actualizadoEnMs = 1,
        shiftMembership = "MANAGED", localShiftSessionId = SESION, cashDrawerSessionId = CAJON, serverShiftId = TURNO,
        contextoJson = Gson().toJson(PaymentContext.FastPayment(
            venueId = VENUE, staffId = STAFF, shiftId = TURNO, amount = BigDecimal(IMPORTE).movePointLeft(2),
            merchantAccountId = "cuenta-prueba", deviceSerialNumber = "serie-prueba", idempotencyKey = id,
            shiftMembership = "MANAGED", localShiftSessionId = SESION, cashDrawerSessionId = CAJON,
        )),
        creadoEnParedMs = 2_001L,
    )

    private fun sembrar(f: IntentoEntity): IntentoEntity = runBlocking {
        withContext(Dispatchers.IO) {
            if (db.localShiftSessionDao().leer(VENUE, SESION) == null) {
                db.localShiftSessionDao().insertar(
                    LocalShiftSessionEntity(
                        localSessionId = SESION, venueId = VENUE, openingKind = "LOCAL", serverShiftId = TURNO, cashDrawerSessionId = CAJON,
                        openingOperationId = SESION, openingStatus = "CONFIRMED", originalOpenedAt = "2026-12-01T15:00:00Z",
                        startingCash = "100.00", openedByStaffId = STAFF, localStatus = "OPEN", createdAt = 1_000, updatedAt = 1_000,
                    ),
                )
            }
            assertThat(db.libretaDao().insertar(f)).isNotEqualTo(-1L)
        }
        f
    }

    /** La fila heredada en `payment_attempts` (antes de la Task 16), de esta sucursal y sin evidencia. */
    private fun heredado(id: String) = db.openHelper.writableDatabase.execSQL(
        "INSERT INTO payment_attempts (attempt_id, venue_id, processor, kind, state, amount_cents, tip_cents, recording_route, " +
            "payment_context_json, created_at, updated_at) VALUES (?, '$VENUE', 'BLUMON', 'SALE', 'KERNEL_ACTIVO', $IMPORTE, 0, 'FAST', " +
            "'{\"cobradoPor\":\"MOTOR\"}', 2000, 2000)",
        arrayOf(id),
    )

    private companion object {
        const val VENUE = "venue-1"
        const val STAFF = "staff-a"
        const val SESION = "s-1"
        const val TURNO = "srv-1"
        const val CAJON = "cd-1"
        const val PAGO = "cpagodelaprueba0000000001"
        const val IMPORTE = 10_000L
    }
}
