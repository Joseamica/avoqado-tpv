package com.jaac.avoqado_tpv.features.remote_command.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.entity.LocalCryptoOperationEntity
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.features.remote_command.domain.hayAlgoQueBajarDeVersionBorraria
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadaPendienteEntity
import com.jaac.avoqado_tpv.features.timeclock.data.local.ENTRADA
import com.jaac.avoqado_tpv.features.verification.data.local.PROOF_ROW_NUMBER_ONLY
import com.jaac.avoqado_tpv.features.verification.data.local.ProofOfSaleQueueEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * D4 (encargo dd4185): bajar de versión borra la base entera (`fallbackToDestructiveMigrationOnDowngrade`). Antes de un
 * retroceso se preguntan estas dos cuentas; aquí se prueba contra Room de verdad QUÉ filas cuentan: todo lo que el
 * servidor no tiene, de todas las sucursales (lo que espera subir y lo que espera a una persona), y nada de lo resuelto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class BajarDeVersionBorrariaRoomTest {
    private lateinit var db: AvoqadoDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private fun intent(id: String, venue: String, seq: Long, status: String) =
        SyncIntentEntity(id = id, venueId = venue, seq = seq, type = "PAY_CASH", payloadJson = "{}", status = status)

    private fun caja(id: String, venue: String, opening: String, close: String = "NONE", local: String = "CLOSED",
        closeOperation: String? = if (close == "NONE") null else "op-$id") =
        LocalShiftSessionEntity(localSessionId = id, venueId = venue, openingKind = "LOCAL", openingOperationId = id,
            openingStatus = opening, originalOpenedAt = "2026-11-16T10:00:00Z", startingCash = "50.00",
            openedByStaffId = "staff", localStatus = local, openSlot = if (local == "OPEN") 1 else null,
            closeStatus = close, closeOperationId = closeOperation, createdAt = 1, updatedAt = 1)

    @Test fun `ventas de mesas por subir o rechazadas cuentan en todas las sucursales y las resueltas no`() = runTest {
        val dao = db.syncIntentDao()
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        dao.insert(intent("a", "v1", 1, SyncIntentEntity.STATUS_ACKED))
        dao.insert(intent("b", "v1", 2, SyncIntentEntity.STATUS_DISMISSED))
        dao.insert(intent("c", "v1", 3, SyncIntentEntity.STATUS_DISCARDED))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        dao.insert(intent("d", "v1", 4, SyncIntentEntity.STATUS_PENDING))
        dao.insert(intent("e", "v1", 5, SyncIntentEntity.STATUS_REJECTED))
        dao.insert(intent("f", "v2", 1, SyncIntentEntity.STATUS_PENDING))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(3)
    }

    @Test fun `cajas que el servidor no tiene cuentan y las confirmadas o el cierre solo observado no`() = runTest {
        val dao = db.localShiftSessionDao()
        dao.insertar(caja("c1", "v1", opening = "CONFIRMED", close = "CONFIRMED"))
        dao.insertar(caja("c2", "v1", opening = "CONFIRMED", local = "OPEN"))
        // D65: el servidor cerró la caja y este aparato sólo lo observó (sin gesto propio).
        dao.insertar(caja("c3", "v2", opening = "CONFIRMED", close = "REVIEW", closeOperation = null))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(0)
        dao.insertar(caja("c4", "v3", opening = "PENDING"))
        dao.insertar(caja("c5", "v4", opening = "SYNCING", local = "OPEN"))
        dao.insertar(caja("c6", "v5", opening = "REVIEW"))
        dao.insertar(caja("c7", "v6", opening = "REVIEW", close = "PENDING"))
        dao.insertar(caja("c8", "v7", opening = "CONFIRMED", close = "SYNCING"))
        dao.insertar(caja("c9", "v8", opening = "CONFIRMED", close = "REVIEW"))
        assertThat(dao.contarQueBajarDeVersionBorraria()).isEqualTo(6)
    }

    private fun prueba(key: String, venue: String, status: String) = ProofOfSaleQueueEntity(
        idempotencyKey = key, kind = PROOF_ROW_NUMBER_ONLY, venueId = venue, staffId = "promotor", paymentId = "pago-$key",
        verificationId = null, slot = "VINCULACION", localPath = null, linkingNumber = "5512345678", portedNumber = null,
        capturedAt = 1, captureSeq = 1, captureDeviceId = "AVQD-1", syncStatus = status, createdAt = 1)

    private fun cripto(key: String, venue: String, financial: String?, recorded: Boolean?) = LocalCryptoOperationEntity(
        idempotencyKey = key, venueId = venue, staffId = "staff", requestJson = "{}", financialStatus = financial,
        financialRecorded = recorded, createdAt = 1, updatedAt = 1)

    /**
     * hz:nube0000:naaa0db5: el candado sólo contaba Mesas y Caja. Un retroceso también borraba, sin aviso, las fotos y los números
     * de vinculación de PlayTelecom por subir o por corregir, y los cobros cripto que Caja todavía tiene pendientes.
     */
    @Test fun `fotos y numeros de vinculacion por subir y cobros cripto pendientes tambien frenan el retroceso`() = runTest {
        val fotos = db.proofOfSaleQueueDao()
        val criptos = db.localCryptoOperationDao()
        fotos.insertRow(prueba("subida", "v1", "SUCCESS"))
        criptos.insertar(cripto("acreditado", "v1", financial = "COMPLETED", recorded = true))
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isFalse()

        for (status in listOf("PENDING", "SYNCING", "FAILED", "NEEDS_ATTENTION")) {
            fotos.insertRow(prueba("p-$status", "v2", status))
            assertWithMessage(status).that(db.hayAlgoQueBajarDeVersionBorraria()).isTrue()
            fotos.delete("p-$status")
        }
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isFalse()

        // Codex r1 #6: un QR vencido (FAILED) ya tiene su desenlace en el SERVIDOR: no frena para siempre.
        criptos.insertar(cripto("vencido", "v3", financial = "FAILED", recorded = false))
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isFalse()
        // Sin desenlace del SERVIDOR todavía.
        criptos.insertar(cripto("sin-respuesta", "v3", financial = null, recorded = null))
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isTrue()
    }

    private fun folio(n: Int, venue: String) = IntentoEntity(
        attemptId = n.toString().padStart(32, '0'), operacion = Operacion.VENTA, venueId = venue, importeCentavos = 10_000,
        vinculado = false, posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
        origen = Origen.LOCAL_SIN_SOLICITUD,
    )

    /** Revisión final A1: un aprobado del motor sin registrar, o un aviso del reverso sin entregar, también frena el retroceso. */
    @Test fun `un cobro del motor por registrar o con su aviso pendiente frena el retroceso y uno terminado no`() = runTest {
        val dao = db.libretaDao()
        dao.insertar(folio(1, "v1").copy(estado = EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.REGISTRADO))
        dao.insertar(folio(2, "v1").copy(estado = EstadoDelIntento.NO_SE, reporte = EstadoDelReporte.ENTREGADO))
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isFalse()

        dao.insertar(folio(3, "v2").copy(estado = EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE))
        assertWithMessage("aprobado sin registrar, de otra sucursal").that(db.hayAlgoQueBajarDeVersionBorraria()).isTrue()
        assertThat(dao.contarSinTerminar()).isEqualTo(1)

        assertThat(dao.contarSinRegistrador()).isEqualTo(1)
        dao.insertar(folio(4, "v3").copy(estado = EstadoDelIntento.NO_SE, reporte = EstadoDelReporte.CONCILIAR))
        dao.insertar(folio(5, "v3").copy(estado = EstadoDelIntento.NO_SE, reporte = EstadoDelReporte.PENDIENTE))
        assertThat(dao.contarSinTerminar()).isEqualTo(3)
        assertWithMessage("CONCILIAR no frena reasignar ni borrar (I-2)").that(dao.contarSinRegistrador()).isEqualTo(2)
    }

    /**
     * Arreglo r2 (B.2): el reverso ya salió (`reversoSalio = 1`) y la app murió antes de encolar su aviso. La venta sigue `ENVIADO`:
     * las dos cuentas administrativas la ven (reasignar o borrar dejaría su aviso sin identidad). El cierre de caja no cambia.
     */
    @Test fun `una venta ENVIADO con el reverso ya salido y sin aviso todavia cuenta en las dos`() = runTest {
        val dao = db.libretaDao()
        dao.insertar(folio(1, "v1").copy(estado = EstadoDelIntento.ENVIADO, reversoSalio = true))
        assertThat(dao.contarSinTerminar()).isEqualTo(1)
        assertThat(dao.contarSinRegistrador()).isEqualTo(1)
        dao.insertar(folio(2, "v2").copy(estado = EstadoDelIntento.ENVIADO, reversoSalio = false))
        assertThat(dao.contarSinTerminar()).isEqualTo(2)
        assertThat(dao.contarSinRegistrador()).isEqualTo(2)
    }

    /** Segunda revisión I-2: un aviso sólo en `CONCILIAR` sigue frenando bajar de versión (a propósito), no los comandos de I-2. */
    @Test fun `un aviso por conciliar frena el retroceso y no cuenta sin registrador`() = runTest {
        val dao = db.libretaDao()
        dao.insertar(folio(1, "v1").copy(estado = EstadoDelIntento.NO_SE, reporte = EstadoDelReporte.CONCILIAR))
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isTrue()
        assertThat(dao.contarSinRegistrador()).isEqualTo(0)
    }

    /** hz:47a60776:D2: una entrada hecha sin internet sólo existe en esta terminal, también la que el SERVIDOR no aceptó y su persona no ha leído. */
    @Test fun `una checada por subir o rechazada frena bajar de version`() = runTest {
        val dao = db.checadasPendientesDao()
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isFalse()
        dao.guardar(ChecadaPendienteEntity("k1", "v2", null, "s1", ENTRADA, firma = "f", ocurrioAt = 1))
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isTrue()
        dao.aRevision("k1", "YA_TIENE_SALIDA", "no")
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isTrue()
        dao.borrar("k1")
        assertThat(db.hayAlgoQueBajarDeVersionBorraria()).isFalse()
    }
}
