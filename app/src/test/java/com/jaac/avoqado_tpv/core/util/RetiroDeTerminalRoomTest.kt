package com.jaac.avoqado_tpv.core.util

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.ActivationStatusResponse
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * hz:4c6cc82a:D12: la terminal retirada sube lo guardado antes de borrar su memoria. El almacén es el real (sin su cifrado, que no existe en
 * la JVM), la base es Room en memoria y la pregunta al SERVIDOR pasa por [DeviceInfoManager], como al abrir la app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class RetiroDeTerminalRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = SecureStorage(context).also {
        SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }
            .set(it, lazyOf(context.getSharedPreferences("retiro", Context.MODE_PRIVATE)))
    }
    private lateinit var db: AvoqadoDatabase
    private lateinit var retiro: RetiroDeTerminal
    private lateinit var aparato: DeviceInfoManager
    private var respuesta = estado("RETIRED", activada = false)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        mockkObject(PaymentSyncScheduler)
        every { PaymentSyncScheduler.runNow(any()) } returns Unit
        mockkObject(LedgerSweepScheduler)
        every { LedgerSweepScheduler.runOnceNow(any()) } returns Unit
        val api = mockk<ApiService> { coEvery { checkActivationStatus(any(), any()) } answers { Response.success(respuesta) } }
        retiro = RetiroDeTerminal(context, storage) { db }
        aparato = DeviceInfoManager(context, storage, api, retiro)
        storage.saveSerialNumber("AVQD-1")
        storage.saveVenueId(NEGOCIO)
        storage.saveSessionTokens("token", "refresh", null)
        storage.saveStaffId("mesera")
    }

    @After fun tearDown() {
        unmockkObject(PaymentSyncScheduler, LedgerSweepScheduler)
        db.close()
    }

    private fun estado(status: String, activada: Boolean, venueId: String? = NEGOCIO) =
        ActivationStatusResponse(activada, status, venueId, "Fonda", "fonda", null, null)

    private suspend fun cobroDeMesa(id: String = "cobro-1", estado: String = SyncIntentEntity.STATUS_PENDING, seq: Long = 1) =
        db.syncIntentDao().insert(SyncIntentEntity(id = id, venueId = NEGOCIO, seq = seq, type = "PAY_CASH", payloadJson = "{}", status = estado))

    private suspend fun venta(estado: String, permanente: Boolean = false) = db.pendingPaymentDao().insertRow(
        PendingPaymentEntity(
            referenceNumber = "ref-1", venueId = NEGOCIO, staffId = "mesera", amount = "10.00", tip = "0.00", rating = null,
            merchantAccountId = "m-1", blumonSerialNumber = "N1", maskedPan = "", cardBrand = "", entryMode = "CASH", isInternational = false,
            authorizationNumber = "", idempotencyKey = "llave-1", paymentProcessor = ProcessorType.BLUMON.name,
            createdAt = System.currentTimeMillis(), syncStatus = estado, permanent = permanente,
        ),
    )

    private fun quedoBorrada() {
        assertThat(storage.getVenueId()).isNull()
        assertThat(storage.getToken()).isNull()
        assertThat(storage.estaRetirada()).isFalse()
    }

    @Test fun `sin nada guardado se borra al momento, como siempre`() = runBlocking {
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
        verify(exactly = 0) { PaymentSyncScheduler.runNow(any()) }
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Para volver a usarla, pide a Avoqado que la active.")
    }

    @Test fun `con un cobro de Mesas sin subir conserva la sesion, pide la subida y se borra al quedar arriba`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()

        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(storage.getToken()).isEqualTo("token")
        verify(exactly = 1) { PaymentSyncScheduler.runNow(any()) }
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Está subiendo 1 cobro: déjala prendida y con internet.")
        // Nadie trabaja en ella mientras sube, tampoco si la abren sin internet.
        assertThat(aparato.isDeviceActivated()).isFalse()

        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    @Test fun `espera tambien una venta guardada y la que agoto sus intentos por la red`() = runBlocking {
        venta("FAILED")
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(db.pendingPaymentDao().getPendingCount()).isEqualTo(1) // vuelve a la fila
    }

    @Test fun `espera la tarjeta aprobada que falta registrar y la que esta en duda, y pide su registro`() = runBlocking {
        for (estado in listOf("AUTORIZADO", "REGISTRO_FALLIDO", "INDETERMINADO")) {
            db.paymentAttemptDao().insert(
                PaymentAttemptEntity(
                    attemptId = estado, venueId = NEGOCIO, processor = "ANGELPAY", state = estado, amountCents = 1_000, tipCents = 0,
                    recordingRoute = "FAST", paymentContextJson = "{}", createdAt = 1, updatedAt = 1,
                ),
            )
        }
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token")
        verify(exactly = 1) { LedgerSweepScheduler.runOnceNow(any()) }
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Está subiendo 3 cobros: déjala prendida y con internet.")

        db.openHelper.writableDatabase.execSQL("UPDATE payment_attempts SET state = 'REGISTRADO'")
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    @Test fun `al abrirla otra vez sin internet dice que fue retirada`() = runBlocking {
        assertThat(retiro.avisoAlAbrir()).isNull()
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Está subiendo 1 cobro: déjala prendida y con internet.")
    }

    @Test fun `lo que el SERVIDOR ya rechazo no la detiene`() = runBlocking {
        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        venta("FAILED", permanente = true)
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    @Test fun `sin sesion no hay con que subir, se borra y avisa cuantos cobros tiene`() = runBlocking {
        cobroDeMesa("cobro-1", seq = 1)
        cobroDeMesa("cobro-2", seq = 2)
        storage.clearSession()
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene 2 cobros por subir: no la borres y avisa a Avoqado.")
    }

    @Test fun `si la reactivan en el mismo negocio sigue con su memoria`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(storage.getToken()).isEqualTo("token")
    }

    @Test fun `si la reactivan en otro negocio no se queda con la sesion del anterior`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        respuesta = estado("ACTIVE", activada = true, venueId = "otro-negocio")
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getVenueId()).isEqualTo("otro-negocio")
        assertThat(storage.getToken()).isNull()
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(db.syncIntentDao().hasPendingForVenue(NEGOCIO)).isTrue() // el cobro sigue guardado, a nombre de su negocio
    }

    private companion object { const val NEGOCIO = "negocio-1" }
}
