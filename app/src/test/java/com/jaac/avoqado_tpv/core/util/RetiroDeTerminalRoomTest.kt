package com.jaac.avoqado_tpv.core.util

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.ResultadoParaReportar
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.local.entity.PendingRefundEntity
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.ActivationResponse
import com.jaac.avoqado_tpv.core.data.network.dto.ActivationStatusResponse
import com.jaac.avoqado_tpv.core.data.network.dto.PendingCommandDto
import com.jaac.avoqado_tpv.core.data.network.dto.toTpvCommand
import com.jaac.avoqado_tpv.core.data.repository.ActivationRepositoryImpl
import com.jaac.avoqado_tpv.core.domain.models.ActivationResult
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.activation.presentation.ActivationViewModel
import com.jaac.avoqado_tpv.features.checkout.data.CarritoDto
import com.jaac.avoqado_tpv.features.checkout.data.CarritoEnCurso
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorSubir
import com.jaac.avoqado_tpv.features.cobropropio.DuenoDelLector
import com.jaac.avoqado_tpv.features.cobropropio.LectorDelProceso
import com.jaac.avoqado_tpv.features.giftcards.data.cobrosConSaldoSinConfirmar
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerShadowSweepWorker
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerSweepScheduler
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerUnknownRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.remote_command.data.model.TpvCommandResultStatus
import com.jaac.avoqado_tpv.features.remote_command.domain.CommandInbox
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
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
    private var laBorraron = false
    private var sinInternet = false

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        mockkObject(PaymentSyncScheduler)
        every { PaymentSyncScheduler.runNow(any()) } returns Unit
        mockkObject(LedgerSweepScheduler)
        every { LedgerSweepScheduler.runOnceNow(any()) } returns Unit
        val api = mockk<ApiService> { coEvery { checkActivationStatus(any(), any()) } answers {
            if (sinInternet) throw java.io.IOException("sin red")
            if (laBorraron) Response.error(404, "{}".toResponseBody()) else Response.success(respuesta)
        } }
        retiro = RetiroDeTerminal(context, storage, CommandInbox(storage)) { db }
        aparato = DeviceInfoManager(context, storage, api, retiro)
        storage.saveSerialNumber(aparato.getSerialNumber())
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

    /** Una venta en efectivo de «Cobrar» en la fila; `intentos` = cuántas veces falló por la red (al décimo queda FAILED). */
    private suspend fun venta(estado: String, permanente: Boolean = false, intentos: Int = 0) = db.pendingPaymentDao().insertRow(
        PendingPaymentEntity(
            referenceNumber = "CASH-1", venueId = NEGOCIO, staffId = "mesera", amount = "10.00", tip = "0.00", rating = null,
            merchantAccountId = "m-1", blumonSerialNumber = "N1", maskedPan = "", cardBrand = "", entryMode = "CASH", isInternational = false,
            authorizationNumber = "EFECTIVO-1", idempotencyKey = "llave-1", paymentProcessor = ProcessorType.BLUMON.name,
            createdAt = System.currentTimeMillis(), syncStatus = estado, permanent = permanente, retryCount = intentos,
        ),
    )

    private val aprobadoDelMotor = IntentoEntity(
        attemptId = "1".padStart(32, '0'), operacion = Operacion.VENTA, venueId = NEGOCIO, importeCentavos = 10_000, vinculado = false,
        posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
        origen = Origen.LOCAL_SIN_SOLICITUD, estado = EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE,
    )

    private fun quedoBorrada() {
        assertThat(storage.getVenueId()).isNull()
        assertThat(storage.getToken()).isNull()
        assertThat(storage.estaRetirada()).isTrue() // para decirlo al volver a abrirla sin internet
        assertThat(aparato.isDeviceActivated()).isFalse()
    }

    /** hz:ece191fe:D2: todavía guarda algo que ya no sube solo. Nadie adentro y nadie entra, pero sigue siendo de su sucursal: es la única que lo resuelve. */
    private fun quedoCerrada(deQuien: String = NEGOCIO) {
        assertThat(storage.getVenueId()).isEqualTo(deQuien)
        assertThat(storage.getToken()).isNull()
        assertThat(storage.getStaffId()).isNull()
        assertThat(storage.estaRetirada()).isTrue()
        assertThat(aparato.isDeviceActivated()).isFalse()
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
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado si en una hora dice lo mismo.")
        // Nadie trabaja en ella mientras sube, tampoco si la abren sin internet.
        assertThat(aparato.isDeviceActivated()).isFalse()

        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    /** hz:44e1b3e6:D1: el latido de fondo sólo la cierra; con las colas vacías puede haber un cobro que todavía no llega a ninguna. */
    @Test fun `cerrarla no borra nada, eso lo hace Activar Terminal`() = runBlocking {
        assertThat(retiro.cerrar()).isTrue()
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(aparato.isDeviceActivated()).isFalse() // `SalidaPorRetiro` la saca de donde esté
        assertThat(retiro.borrarSiYaSubio()).isTrue()
        quedoBorrada()
    }

    /** Codex r1 #5: Android cerró la app a media subida y la reactivaron; abría directo en el Inicio de quien estaba antes. */
    @Test fun `al reactivarla nadie entra sin su PIN, aunque conserve la sesion para subir`() = runBlocking {
        assertThat(storage.abreEnInicio()).isTrue()
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(storage.abreEnInicio()).isFalse()

        storage.saveToken("renovado") // renovar la sesión no es entrar
        assertThat(storage.abreEnInicio()).isFalse()
        storage.saveSessionTokens("nuevo", "refresh", null) // el PIN
        assertThat(storage.abreEnInicio()).isTrue()
    }

    /** Codex r3 #2: el PIN que el SERVIDOR aceptó justo antes de retirarla y que contestó después. */
    @Test fun `un PIN que contesta despues del retiro no cuenta como entrada al reactivarla`() = runBlocking<Unit> {
        storage.marcarRetirada()
        storage.saveSessionTokens("tardio", "refresh", null)
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(storage.abreEnInicio()).isFalse()
    }

    /** Codex r3 #3: borrada de Avoqado contesta 404 para siempre, nunca «RETIRED». */
    @Test fun `borrada de Avoqado tambien borra su memoria, cuando ya subio lo guardado`() = runBlocking<Unit> {
        laBorraron = true
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.isDeviceActivated()).isTrue() // un 404 suelto no la cierra: eso lo decide el latido, al décimo

        cobroDeMesa()
        retiro.cerrar()
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token")

        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    /** hz:44e1b3e6:D1: con la app abierta el aviso llega en el latido. Cierra la terminal sin tirar la sesión ni el cobro que falta subir. */
    @Test fun `el latido que dice retirada la cierra y conserva la sesion y el cobro sin subir`() = runBlocking {
        cobroDeMesa()
        val autenticador = com.jaac.avoqado_tpv.core.data.network.interceptors.TokenAuthenticator(
            storage, { error("no se renueva la sesión de una retirada") }, com.jaac.avoqado_tpv.core.session.SessionManager(),
        )
        val latido = okhttp3.Response.Builder()
            .request(okhttp3.Request.Builder().url("https://api.avoqado.io/api/v1/tpv/heartbeat").header("Authorization", "Bearer token").build())
            .protocol(okhttp3.Protocol.HTTP_1_1).code(401).message("Unauthorized")
            .body("""{"message":"Terminal has been retired and cannot be used"}""".toResponseBody(null)).build()

        assertThat(autenticador.authenticate(null, latido)).isNull()

        assertThat(aparato.isDeviceActivated()).isFalse()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(db.syncIntentDao().hasPendingForVenue(NEGOCIO)).isTrue()
    }

    @Test fun `espera tambien una venta guardada y la que agoto sus intentos por la red`() = runBlocking {
        venta("FAILED", intentos = 10)
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(db.pendingPaymentDao().getPendingCount()).isEqualTo(1) // vuelve a la fila
    }

    /** Entre dos vueltas el trabajador puede gastar su décimo intento: la venta sigue contando aunque nadie la haya regresado a la fila. */
    @Test fun `la venta que agota sus intentos mientras se pregunta sigue contando en el aviso`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        venta("FAILED", intentos = 10)
        assertThat(retiro.aviso()).startsWith("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida")
    }

    @Test fun `si no puede leer lo guardado no borra nada`() = runBlocking {
        venta("PENDING")
        val conFalla = RetiroDeTerminal(context, storage, CommandInbox(storage)) { throw android.database.sqlite.SQLiteDiskIOException("disco") }
        assertThat(conFalla.borrarSiYaSubio()).isFalse()
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(aparato.isDeviceActivated()).isFalse()
        // Codex r6 #3: si no se pudo leer, no se sabe si sube: que avise ya, no en una hora.
        assertThat(conFalla.aviso()).isEqualTo(
            "Esta terminal fue retirada. Tiene movimientos sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.",
        )
        assertThat(db.pendingPaymentDao().getPendingCount()).isEqualTo(1)
    }

    /** El motor propio de la PAX: el aprobado sin registrar, y el que el SERVIDOR registró por su cuenta y todavía no trae su recibo. */
    @Test fun `espera el registro que le falta al motor propio`() = runBlocking {
        db.libretaDao().insertar(aprobadoDelMotor)
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.aviso()).startsWith("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida")

        db.openHelper.writableDatabase.execSQL("UPDATE intentos SET registro = 'REGISTRADO', servidorEvidencia = 'APROBADO'")
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token")
        assertThat(retiro.aviso()).startsWith("Esta terminal fue retirada. Tiene movimientos sin registrar o sin revisar: déjala prendida")

        db.openHelper.writableDatabase.execSQL("UPDATE intentos SET registroRecibo = 'recibo-1'")
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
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
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene 3 cobros sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado si en una hora dice lo mismo.")

        db.openHelper.writableDatabase.execSQL("UPDATE payment_attempts SET state = 'REGISTRADO'")
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    @Test fun `al abrirla otra vez sin internet dice que fue retirada`() = runBlocking {
        assertThat(retiro.avisoAlAbrir()).isNull()
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado si en una hora dice lo mismo.")
    }

    @Test fun `con algo que el SERVIDOR ya rechazo se cierra la sesion, y se borra sola cuando alguien lo resuelve`() = runBlocking {
        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        verify(exactly = 0) { PaymentSyncScheduler.runNow(any()) } // no hay nada que subir

        db.syncIntentDao().dismiss("cobro-1", NEGOCIO)
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    /** hz:ece191fe:D2, visto en la PAX: decía «pide a Avoqado que la active» con un cobro que sólo existe aquí. */
    @Test fun `la retirada tambien dice los cobros rechazados y las devoluciones que nadie ha revisado`() = runBlocking {
        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        venta("FAILED", permanente = true)
        cobroConSaldo()
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 3 cobros sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")

        db.syncIntentDao().dismiss("cobro-1", NEGOCIO)
        db.openHelper.writableDatabase.execSQL("UPDATE pending_payments SET acknowledged = 1")
        storage.putStringDurably("tienda_hibrida_cobros_con_saldo", "[]")
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Para volver a usarla, pide a Avoqado que la active.")

        db.pendingRefundDao().insertIgnore(devolucion("dev-1", PendingRefundEntity.SYNC_STATUS_FAILED))
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 1 devolución sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    @Test fun `sin sesion no hay con que subir, sigue siendo de su sucursal y avisa cuantos cobros tiene`() = runBlocking {
        cobroDeMesa("cobro-1", seq = 1)
        cobroDeMesa("cobro-2", seq = 2)
        venta("FAILED", intentos = 10)
        storage.clearSession()
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        // La cajera llega a «Activar Terminal» y se va el internet: el aviso sale igual, sin esperar otra respuesta del SERVIDOR.
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 3 cobros sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    @Test fun `ya borrada, volver a activarla la deja como nueva`() = runBlocking {
        aparato.checkActivationStatusWithBackend()
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(storage.getSerialNumber()).isEqualTo(aparato.getSerialNumber())
        assertThat(retiro.avisoAlAbrir()).isNull()
    }

    /** Sin la serie guardada, el PIN contesta «El dispositivo debe activarse primero» y el latido de fondo no arranca. */
    /** hz:ece191fe:D2, visto en la PAX: se borraba, no recordaba de cuál era, y entraba derecho a la otra con un cobro que sólo existe aquí. */
    @Test fun `la que guarda algo, si la reactivan en otra sucursal primero lo dice`() = runBlocking {
        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()

        respuesta = enElNorte
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.activadaEnOtraSucursal(enElNorte)).isTrue()
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro de la sucursal anterior")

        db.syncIntentDao().dismiss("cobro-1", NEGOCIO)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(aparato.isDeviceActivated()).isTrue()
    }

    @Test fun `recien reinstalada y reactivada desde Avoqado guarda tambien su serie`() = runBlocking {
        context.getSharedPreferences("retiro", Context.MODE_PRIVATE).edit().clear().commit()
        aparato.checkActivationStatusWithBackend()
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(storage.getSerialNumber()).isEqualTo(aparato.getSerialNumber())
    }

    // ── hz:4c6cc82a:D18: nadie la retiró, pero el SERVIDOR la tiene activada en una sucursal que no es la que recuerda ──

    private val enElNorte = estado("ACTIVE", activada = true, venueId = "negocio-2").copy(venueName = "Fonda Norte")

    @Test fun `sólo cuenta como otra sucursal si está activada y la que recuerda es distinta`() = runBlocking<Unit> {
        assertThat(aparato.activadaEnOtraSucursal(enElNorte)).isTrue()
        assertThat(aparato.activadaEnOtraSucursal(enElNorte.copy(venueId = NEGOCIO))).isFalse()
        assertThat(aparato.activadaEnOtraSucursal(enElNorte.copy(isActivated = false))).isFalse()
        assertThat(aparato.activadaEnOtraSucursal(enElNorte.copy(venueId = null))).isFalse()

        // Recién instalada: la pregunta misma guarda la del SERVIDOR.
        context.getSharedPreferences("retiro", Context.MODE_PRIVATE).edit().clear().commit()
        assertThat(aparato.activadaEnOtraSucursal(enElNorte)).isFalse()
    }

    @Test fun `sin nada por subir se pasa a la otra sucursal sin la sesion de la anterior`() = runBlocking {
        respuesta = enElNorte
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO) // preguntar no la cambia: la portada puede tener una sesión viva

        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        // Codex r3 #2, r4 #2 y r5 #2: lo que este proceso pidió con la anterior y contesta ya tarde.
        storage.saveVenueCity("la ciudad de la anterior")
        storage.setShiftSystemEnabled(false)
        reabre()
        assertThat(storage.getVenueCity()).isNull()
        assertThat(storage.isShiftSystemEnabled()).isTrue()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(storage.getToken()).isNull()
        assertThat(storage.getStaffId()).isNull()
        assertThat(storage.abreEnInicio()).isFalse()
        assertThat(storage.getSerialNumber()).isEqualTo(aparato.getSerialNumber()) // sin su serie, el PIN no deja entrar
        assertThat(aparato.isDeviceActivated()).isTrue()

        storage.saveSessionTokens("de-la-nueva", "refresh", null)
        reabre() // las siguientes veces que abre no borra nada
        assertThat(storage.getToken()).isEqualTo("de-la-nueva")
    }

    /** Lo que hace el almacén al abrirse en un proceso nuevo. */
    private fun reabre() = storage.terminarLaMudanza(context.getSharedPreferences("retiro", Context.MODE_PRIVATE))

    /**
     * hz:f41aa8e2:D2 (Codex r2 #1 y r3 #1): el SERVIDOR autorizó el traslado y se perdió su respuesta. Al pasarse sola, esa orden queda cumplida; si no,
     * se quedaba «ejecutando» para siempre. La que pide volver a la sucursal que todavía recuerda no: que el destino coincida no prueba que se movió.
     */
    @Test fun `P1 D2 al pasarse sola queda cumplido el traslado que pedia justo eso, y ningun otro`() = runBlocking {
        val bandeja = CommandInbox(storage)
        fun traslado(id: String, a: String) = bandeja.remember(requireNotNull(PendingCommandDto(
            commandId = id, correlationId = id, type = "FACTORY_RESET", priority = "HIGH", requiresPin = false, expiresAt = null, requestedBy = "sa",
            requestedByName = null, createdAt = "2026-12-30T00:00:00Z",
            payload = com.google.gson.JsonParser.parseString("""{"_deliveryProtocol":2,"_migrationIntent":{"toVenueId":"$a","assignedMerchantIds":[]}}""").asJsonObject,
        ).toTpvCommand()))
        traslado("se-paso", "negocio-2"); traslado("regresa", NEGOCIO); traslado("a-otra", "negocio-3")

        cobroDeMesa()
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isEqualTo(SUBE_SOLO)
        assertThat(bandeja.previousResult("se-paso")).isNull() // todavía no se pasa

        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(bandeja.previousResult("se-paso")?.status).isEqualTo(TpvCommandResultStatus.SUCCESS)
        assertThat(bandeja.previousResult("regresa")).isNull()
        assertThat(bandeja.previousResult("a-otra")).isNull()
        assertThat(bandeja.pending()).hasSize(3)
    }

    @Test fun `con un cobro de la anterior por subir pide la subida, lo dice y se pasa sola al quedar arriba`() = runBlocking {
        cobroDeMesa()
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isEqualTo(SUBE_SOLO)
        reabre()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(storage.getToken()).isEqualTo("token") // con ella sube, y el SERVIDOR sabe de qué sucursal es
        verify(exactly = 1) { PaymentSyncScheduler.runNow(any()) }
        verify(exactly = 1) { LedgerSweepScheduler.runOnceNow(any()) }

        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        verify(exactly = 1) { PaymentSyncScheduler.runNow(any()) }
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
    }

    @Test fun `la venta que agoto sus intentos por la red tambien sube antes de pasarse`() = runBlocking {
        venta("FAILED", intentos = 10)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isEqualTo(SUBE_SOLO)
        assertThat(db.pendingPaymentDao().getAllPending()).hasSize(1)
    }

    @Test fun `lo que el SERVIDOR rechazo, o sin sesion, no espera una hora`() = runBlocking {
        cobroDeMesa("rechazado", SyncIntentEntity.STATUS_REJECTED)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isEqualTo(AVISA_YA)
        verify(exactly = 0) { PaymentSyncScheduler.runNow(any()) }

        cobroDeMesa("por-subir", seq = 2) // éste sí sube, y se pide; el otro sigue necesitando a alguien
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isEqualTo(AVISA_YA.replace("1 cobro", "2 cobros"))
        verify(exactly = 1) { PaymentSyncScheduler.runNow(any()) }

        db.syncIntentDao().dismiss("rechazado", NEGOCIO)
        storage.clearSession()
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isEqualTo(AVISA_YA)
        verify(exactly = 1) { PaymentSyncScheduler.runNow(any()) }
    }

    @Test fun `sin internet dice lo mismo que con el`() = runBlocking {
        cobroDeMesa()
        assertThat(retiro.avisoDeLaAnterior("Fonda Norte")).isEqualTo(SUBE_SOLO)
    }

    /** La ronda que el SERVIDOR rechazó trae productos que nadie más tiene: la quita un gerente en «Acciones rechazadas» (Codex r5 #3). */
    @Test fun `lo que no es un cobro tambien la detiene, tambien rechazado, hasta que alguien lo revisa`() = runBlocking {
        db.syncIntentDao().insert(SyncIntentEntity(id = "mesa-1", venueId = NEGOCIO, seq = 1, type = "OPEN_TABLE", payloadJson = "{}", status = SyncIntentEntity.STATUS_PENDING))
        assertThat(retiro.pasarA("negocio-2", null)).isEqualTo(
            "Esta terminal ahora es de otra sucursal. Tiene movimientos $PENDIENTE si en una hora dice lo mismo.",
        )
        db.syncIntentDao().resolve("mesa-1", SyncIntentEntity.STATUS_REJECTED, null, null, null)
        assertThat(retiro.pasarA("negocio-2", null)).contains("Tiene movimientos de la sucursal anterior")
        assertThat(retiro.aviso()).contains("Tiene movimientos sin registrar o sin revisar")
        db.syncIntentDao().dismiss("mesa-1", NEGOCIO)
        assertThat(retiro.pasarA("negocio-2", null)).isNull()
    }

    /** Al abrir la app, la cola de Mesas sale sola y el SERVIDOR rechaza ese efectivo: ya no «está por subir», pero sólo existe aquí. */
    @Test fun `un cobro que el SERVIDOR rechazo y nadie ha resuelto tambien la detiene`() = runBlocking {
        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro de la sucursal anterior sin registrar")
        venta("FAILED", permanente = true)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 2 cobros de la sucursal anterior sin registrar")
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)

        db.syncIntentDao().dismiss("cobro-1", NEGOCIO)
        db.openHelper.writableDatabase.execSQL("UPDATE pending_payments SET acknowledged = 1")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
    }

    /** Codex r5 #1 de D18: el SERVIDOR sí la registró, pero por otro importe: la gerente la marca «Revisado» en la terminal, y sólo ahí la ve. */
    @Test fun `la venta que quedo por otro importe y nadie ha revisado tambien la detiene`() = runBlocking {
        venta("SUCCESS")
        assertThat(retiro.avisoDeLaAnterior(null)).isNull()
        db.openHelper.writableDatabase.execSQL("UPDATE pending_payments SET requiere_revision = 1")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro de la sucursal anterior sin registrar o sin revisar")
        db.openHelper.writableDatabase.execSQL("UPDATE pending_payments SET sync_status = 'PENDING'")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro") // por subir y con diferencia: es el mismo, no dos
        db.openHelper.writableDatabase.execSQL("UPDATE pending_payments SET sync_status = 'SUCCESS', acknowledged = 1")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
    }

    /** Codex r6 #1 de D18: vive en el almacén que se borra, no en las colas; es la única que sabe con qué llave preguntar si se cobró. */
    @Test fun `el cobro con saldo sin confirmar tambien la detiene`() = runBlocking {
        storage.putStringDurably("tienda_hibrida_cobros_con_saldo", """[{"llave":"k","venueId":"$NEGOCIO","orderId":"o","cuerpo":"{}","creada":1}]""")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro de la sucursal anterior sin registrar o sin revisar")
        storage.putStringDurably("tienda_hibrida_cobros_con_saldo", "no se entiende")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("no la borres y avisa a Avoqado")
        storage.putStringDurably("tienda_hibrida_cobros_con_saldo", "[]") // así queda al resolverse
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
    }

    /** Codex r6 #2 de D18: con un dato que no se deja leer el borrado falla siempre, y la app se volvía a abrir una y otra vez. */
    @Test fun `si al abrir no pudo borrar lo de la anterior, no se vuelve a reiniciar`() {
        storage.terminarLaMudanza(mockk { every { getString(any(), any()) } returns "negocio-2"; every { edit() } throws SecurityException("ilegible") })
        val seReinicia = runCatching { runBlocking { retiro.pasarA("negocio-2", "Fonda Norte") } }.isSuccess
        assertThat(seReinicia).isFalse()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        storage.saveVenueId("negocio-2") // con código sí
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
    }

    /** Antes un solo dato que no se dejaba leer detenía el borrado, y la terminal no se pasaba nunca (Codex r6 #2 y r7 #2 de D18). */
    @Test fun `un dato danado no detiene la mudanza, solo ese dato se pierde`() = runBlocking {
        cobroConSaldo("negocio-3")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        context.getSharedPreferences("retiro", Context.MODE_PRIVATE).edit().putInt("tpv_command_inbox", 1).commit() // no se deja leer como texto
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(storage.getSerialNumber()).isEqualTo(aparato.getSerialNumber())
        assertThat(storage.getString("tienda_hibrida_cobros_con_saldo")).contains("k-negocio-3")
    }

    /** Codex r6 #3 de D18: se apagó al activarla, con la sucursal guardada y la serie no; sin ella ningún PIN entra, ni aquí ni en la nueva. */
    @Test fun `la que se quedo sin su serie la recupera al preguntar`() = runBlocking {
        context.getSharedPreferences("retiro", Context.MODE_PRIVATE).edit().remove("serial_number").commit()
        respuesta = enElNorte
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getSerialNumber()).isEqualTo(aparato.getSerialNumber())
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
    }

    /** Codex r2 #1 de D18: la que salió al procesador y no se supo si se aplicó («NO lo repitas») sólo se resuelve desde el pago original. */
    @Test fun `la devolucion que no se sabe si se hizo tambien la detiene`() = runBlocking {
        for (estado in listOf(PaymentAttemptEntity.STATE_KERNEL_ACTIVO, PaymentAttemptEntity.STATE_AUTORIZANDO, PaymentAttemptEntity.STATE_INDETERMINADO)) {
            db.paymentAttemptDao().insert(
                PaymentAttemptEntity(
                    attemptId = "dev-$estado", venueId = NEGOCIO, processor = "ANGELPAY", kind = PaymentAttemptEntity.KIND_REFUND, amountCents = 1_000,
                    tipCents = 0, state = estado, recordingRoute = "REFUND", paymentContextJson = "{}", createdAt = 1, updatedAt = 1,
                ),
            )
            assertWithMessage(estado).that(retiro.pasarA("negocio-2", null)).contains("de la sucursal anterior sin registrar")
            db.openHelper.writableDatabase.execSQL("DELETE FROM payment_attempts")
        }
        assertThat(retiro.pasarA("negocio-2", null)).isNull()
    }

    /** Codex r1 #2 y #3: con la terminal ya en otra sucursal, la caja de allá no la puede revisar y el pago original no se encuentra. */
    @Test fun `la devolucion rechazada sin revisar, o aprobada que no entro a la cola, tambien la detiene`() = runBlocking {
        db.pendingRefundDao().insertIgnore(devolucion("dev-1", PendingRefundEntity.SYNC_STATUS_FAILED))
        val aviso = "Tiene 1 devolución $PENDIENTE."
        assertThat(retiro.pasarA("negocio-2", null)).endsWith(aviso)
        db.openHelper.writableDatabase.execSQL("UPDATE pending_refunds SET acknowledged = 1")

        db.paymentAttemptDao().insert(
            PaymentAttemptEntity(
                attemptId = "dev-2", venueId = NEGOCIO, processor = "ANGELPAY", kind = PaymentAttemptEntity.KIND_REFUND, amountCents = 1_000, tipCents = 0,
                state = PaymentAttemptEntity.STATE_HOST_RESPONDIO, recordingRoute = "REFUND", paymentContextJson = "{}", createdAt = 1, updatedAt = 1,
            ),
        )
        assertThat(retiro.pasarA("negocio-2", null)).endsWith(aviso)
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)

        db.pendingRefundDao().insertIgnore(devolucion("dev-2", PendingRefundEntity.SYNC_STATUS_SUCCESS)) // ya entró, y se registró
        assertThat(retiro.pasarA("negocio-2", null)).isNull()
    }

    private fun devolucion(llave: String, estado: String) = PendingRefundEntity(
        idempotencyKey = llave, venueId = NEGOCIO, staffId = "mesera", processor = "ANGELPAY", originalPaymentId = "pago-1", amount = "10.00",
        originalTotalAmount = "10.00", isPartialRefund = false, refundReason = "OTHER", merchantAccountId = "m-1", blumonSerialNumber = "",
        originalOperationNumber = 0, authorizationNumber = "ANGELPAY_SDK", referenceNumber = "ref-1", entryMode = "OTHER", createdAt = 1, syncStatus = estado,
    )

    /** Codex r1 #6: la marca del lector vive fuera de [SecureStorage]; la sucursal nueva puede no usar el motor propio. */
    @Test fun `al pasarse, quien usa el lector lo decide la configuracion de la nueva`() = runBlocking {
        LectorDelProceso(context).anotarParaElSiguiente(DuenoDelLector.MOTOR)
        assertThat(retiro.pasarA("negocio-2", null)).isNull()
        assertThat(LectorDelProceso(context).dueno).isEqualTo(DuenoDelLector.SDK)
    }

    @Test fun `si no puede leer lo guardado no se pasa`() = runBlocking {
        val conFalla = RetiroDeTerminal(context, storage, CommandInbox(storage)) { throw android.database.sqlite.SQLiteDiskIOException("disco") }
        assertThat(conFalla.pasarA("negocio-2", "Fonda Norte")).endsWith("no la borres y avisa a Avoqado.")
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
    }

    /** Codex r2 #4: al reactivarla la app se vuelve a abrir enseguida. Sólo lo que bajó con `commit` sigue ahí; con `apply` puede perderse. */
    @Test fun `activarla con codigo deja la serie en disco antes de volver a abrir la app`() = runBlocking<Unit> {
        val (memoria, disco) = mutableMapOf<String, String?>() to mutableMapOf<String, String?>()
        val editor = mockk<SharedPreferences.Editor> { every { apply() } returns Unit }
        every { editor.putString(any(), any()) } answers { memoria[firstArg()] = secondArg(); editor }
        every { editor.remove(any()) } returns editor
        every { editor.putBoolean(any(), any()) } returns editor
        every { editor.commit() } answers { disco.putAll(memoria); true }
        val prefs = mockk<SharedPreferences> {
            every { edit() } returns editor
            every { getBoolean(any(), any()) } returns false
            every { getString(any(), any()) } returns null
        }
        val nuevo = SecureStorage(context).also {
            SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }.set(it, lazyOf(prefs))
        }
        val api = mockk<ApiService> {
            coEvery { activateTerminal(any()) } returns Response.success(ActivationResponse(NEGOCIO, "terminal-1", "Fonda", "fonda", "2026-12-28"))
        }
        ActivationRepositoryImpl(api, nuevo).activateTerminal("AVQD-1", "QA7391")
        assertThat(disco.values).containsAtLeast(NEGOCIO, "fonda", "AVQD-1", "terminal-1")
    }

    /** La vuelta del motor propio toma la sucursal del `/config`, que una retirada ya no pide: sin esto, esperaría para siempre. */
    @Test fun `la pasada que pide la retirada registra tambien los aprobados del motor propio`() = runBlocking {
        every { LedgerSweepScheduler.runServerRecoveryNow(any()) } returns Unit
        val aprobados = mockk<LedgerApprovalRecovery>(relaxed = true)
        val pasada = TestListenableWorkerBuilder<LedgerShadowSweepWorker>(context).setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) = LedgerShadowSweepWorker(
                appContext, workerParameters, db.paymentAttemptDao(), mockk(relaxed = true), storage, mockk(relaxed = true), aprobados, mockk(relaxed = true),
            )
        }).build()
        pasada.doWork()
        coVerify(exactly = 1) { aprobados.recoverDelMotor(NEGOCIO, any(), any(), any()) }
    }

    @Test fun `si la reactivan en el mismo negocio sigue con su memoria`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(storage.getToken()).isEqualTo("token")
    }

    /** Hasta hz:ece191fe:D2 se quedaba con el otro negocio al momento, sin decir que guardaba un cobro del anterior. */
    @Test fun `si la reactivan en otro negocio, primero dice lo que guarda, y al pasarse no se queda con la sesion del anterior`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        respuesta = enElNorte
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(aparato.activadaEnOtraSucursal(enElNorte)).isTrue()
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro de la sucursal anterior")

        db.syncIntentDao().resolve("cobro-1", SyncIntentEntity.STATUS_ACKED, null, null, null)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(storage.getToken()).isNull()
        assertThat(aparato.isDeviceActivated()).isTrue()
    }

    // ── hz:ece191fe:D2: moverla con código, o borrarla, tampoco olvida un cobro sin decirlo ──

    private suspend fun metenElCodigo(venueId: String): ActivationResult {
        val api = mockk<ApiService> {
            coEvery { activateTerminal(any()) } returns Response.success(ActivationResponse(venueId, "terminal-2", "Fonda Norte", "norte", "2026-12-29"))
        }
        return (ActivationRepositoryImpl(api, storage).activateTerminal("AVQD-1", "QA7391") as Result.Success).data
    }

    private fun cobroConSaldo(venueId: String = NEGOCIO) = storage.putStringDurably(
        "tienda_hibrida_cobros_con_saldo", """[{"llave":"k-$venueId","venueId":"$venueId","orderId":"o","cuerpo":"{}","creadaEn":1}]""",
    )

    @Test fun `el codigo de otra sucursal no la cambia antes de decir que guarda, y de todas formas si`() = runBlocking {
        cobroDeMesa()
        val activada = metenElCodigo("negocio-2")
        assertThat(activada.esOtraSucursal).isTrue()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = false)).isEqualTo(SUBE_SOLO)
        verify(exactly = 1) { PaymentSyncScheduler.runNow(any()) } // si espera, sube sola y ya no hay nada que decidir
        reabre()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)

        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true)).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(storage.getToken()).isNull()
        assertThat(db.syncIntentDao().hasPendingForVenue(NEGOCIO)).isTrue() // sigue guardado, a nombre de su sucursal
    }

    @Test fun `el codigo de otra sucursal, sin nada guardado, empieza sin los ajustes de la anterior`() = runBlocking {
        storage.setRestaurantModePendingSync(true)
        storage.saveVenueCity("la ciudad de la anterior")
        metenElCodigo("negocio-2")
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = false)).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(storage.getRestaurantModePendingSync()).isFalse()
        assertThat(storage.getVenueCity()).isNull()
    }

    @Test fun `el codigo de la misma sucursal, o en una recien instalada, la guarda al momento`() = runBlocking {
        cobroDeMesa()
        assertThat(metenElCodigo(NEGOCIO).esOtraSucursal).isFalse()
        assertThat(storage.getToken()).isEqualTo("token")
        context.getSharedPreferences("retiro", Context.MODE_PRIVATE).edit().clear().commit()
        assertThat(metenElCodigo("negocio-2").esOtraSucursal).isFalse()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
    }

    /** El disco falló al abrir: sola no se vuelve a reiniciar (D18), pero quien mete el código sí lo intenta otra vez. */
    @Test fun `si al abrir no pudo borrar lo de la anterior, el codigo lo intenta otra vez`() = runBlocking {
        storage.terminarLaMudanza(mockk { every { getString(any(), any()) } returns "negocio-2"; every { edit() } throws SecurityException("disco") })
        storage.setShiftSystemEnabled(false)
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = false)).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(storage.isShiftSystemEnabled()).isTrue()
    }

    /**
     * El almacén cifrado como es: cada escritura cambia el texto guardado aunque el dato sea el mismo, y para borrarlo todo primero lo lee. [quedo]
     * es cómo estaba el archivo después de cada escritura: ahí se puede apagar la terminal.
     */
    private inner class Cifrado {
        val archivo: SharedPreferences = context.getSharedPreferences("cifrado", Context.MODE_PRIVATE)
        val quedo = mutableListOf<Map<String, *>>()
        var fallaPorDebajo = false // como Android: cambia la memoria y contesta que no llegó al disco (Codex r6 #2)
        private var vez = 0

        val debajo = object : SharedPreferences by archivo {
            override fun edit(): SharedPreferences.Editor {
                val e = archivo.edit()
                return object : SharedPreferences.Editor by e {
                    override fun commit() = e.commit().also { quedo += archivo.all.toMap() } && !fallaPorDebajo
                    override fun apply() { commit() }
                }
            }
        }
        val cifrado = object : SharedPreferences by archivo {
            override fun getString(key: String?, defValue: String?) = archivo.getString(key, null)?.substringAfter('|') ?: defValue
            override fun edit(): SharedPreferences.Editor {
                val e = archivo.edit()
                var todo = false
                return object : SharedPreferences.Editor by e {
                    override fun clear() = apply { todo = true }
                    override fun remove(key: String?) = apply { e.remove(key) }
                    override fun putBoolean(key: String?, value: Boolean) = apply { e.putBoolean(key, value) }
                    override fun putString(key: String?, value: String?) = apply { e.putString(key, value?.let { "${vez++}|$it" }) }
                    override fun commit() = if (todo) throw SecurityException("ilegible") else e.commit().also { quedo += archivo.all.toMap() }
                }
            }
        }

        fun abre() = SecureStorage(context).also {
            fun pon(campo: String, prefs: SharedPreferences) =
                SecureStorage::class.java.getDeclaredField("$campo\$delegate").apply { isAccessible = true }.set(it, lazyOf(prefs))
            pon("encryptedPrefs", cifrado)
            pon("sinDescifrar", debajo)
        }
    }

    /**
     * Codex r3 #2 y r4 #3: con un dato dañado no se borraba ninguno: la sucursal nueva se guardaba encima y heredaba los ajustes, los módulos o la
     * dirección de la anterior. Por debajo se borra sin leer. Codex r5 #1: y nunca hay un momento en que falte lo que se conserva.
     */
    @Test fun `con un dato ilegible se borra todo lo de la anterior, menos lo que siempre se conserva`() = runBlocking {
        val disco = Cifrado()
        val danado = disco.abre()
        danado.saveSerialNumber("AVQD-1")
        danado.saveVenueId(NEGOCIO)
        danado.saveSessionTokens("token", "refresh", null)
        danado.setShiftSystemEnabled(false)
        danado.saveVenueCity("la ciudad de la anterior")
        danado.putStringDurably("tienda_hibrida_cobros_con_saldo", """[{"llave":"k","venueId":"$NEGOCIO"}]""")
        val llave = "__androidx_security_crypto_encrypted_prefs_value_keyset__"
        disco.archivo.edit().putString(llave, "con esto se descifra").commit()

        danado.mudarAlReabrir("negocio-2")
        disco.quedo.clear()
        danado.terminarLaMudanza(disco.cifrado)
        assertThat(danado.getVenueId()).isEqualTo("negocio-2")
        assertThat(danado.getToken()).isNull()
        assertThat(danado.isShiftSystemEnabled()).isTrue()
        assertThat(danado.getVenueCity()).isNull()
        assertThat(danado.getSerialNumber()).isEqualTo("AVQD-1")
        assertThat(disco.quedo).isNotEmpty()
        disco.quedo.forEach {
            assertThat(it["tienda_hibrida_cobros_con_saldo"].toString()).contains("\"llave\":\"k\"")
            assertThat(it["serial_number"].toString()).endsWith("AVQD-1")
            assertThat(it[llave]).isEqualTo("con esto se descifra")
            // Ni se apaga siendo de la nueva con algo de la anterior.
            if (it["venue_id"].toString().endsWith("negocio-2")) assertThat(it.keys).containsNoneOf("session_token", "venue_city")
        }

        danado.marcarRetirada()
        danado.saveVenueId(NEGOCIO) // la retirada que reactivan en otra: tampoco se atora
        assertThat(danado.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(danado.estaRetirada()).isFalse()
    }

    @Test fun `con un dato ilegible y el disco lleno no se pasa ni pierde lo que siempre se conserva`() = runBlocking {
        val disco = Cifrado()
        val danado = disco.abre()
        danado.saveVenueId(NEGOCIO)
        danado.saveSerialNumber("AVQD-1")
        danado.putStringDurably("tienda_hibrida_cobros_con_saldo", """[{"llave":"k","venueId":"$NEGOCIO"}]""")
        danado.mudarAlReabrir("negocio-2")
        disco.fallaPorDebajo = true
        danado.terminarLaMudanza(disco.cifrado)
        assertThat(danado.mudanzaFallida).isTrue()
        assertThat(danado.getVenueId()).isNotEqualTo("negocio-2")
        assertThat(danado.getSerialNumber()).isEqualTo("AVQD-1")
        assertThat(cobrosConSaldoSinConfirmar(danado, NEGOCIO)).isEqualTo(1)
    }

    @Test fun `retirarla no borra el cobro con saldo sin confirmar, y lo dice`() = runBlocking {
        cobroConSaldo()
        storage.saveVenueCity("la ciudad de su sucursal")
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")

        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(storage.getString("tienda_hibrida_cobros_con_saldo")).contains("k-$NEGOCIO") // la cajera lo comprueba en su folio
        // Codex r3 #1: volver a la suya no borra nada antes de guardarla; un apagón entre las dos cosas la dejaba sin sucursal y con el cobro.
        assertThat(storage.getVenueCity()).isEqualTo("la ciudad de su sucursal")
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(storage.abreEnInicio()).isFalse()
    }

    /** Al moverla ya no se pierde: contar el de otra sucursal la dejaría sin poder volver a ella para comprobarlo. */
    @Test fun `el cobro con saldo de otra sucursal se conserva y no la detiene`() = runBlocking {
        cobroConSaldo("negocio-2")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(retiro.pasarA(NEGOCIO, "Fonda")).contains("Tiene 1 cobro de la sucursal anterior")
        assertThat(retiro.pasarConCodigo(NEGOCIO, "Fonda", aunqueGuardeAlgo = true)).isNull()
        reabre()
        assertThat(storage.getString("tienda_hibrida_cobros_con_saldo")).contains("k-negocio-2")
    }

    // ── hz:ec8ddb18:D3: el «Pagar después» que sólo vive en la terminal, fuera de la base ──

    private fun cuentaPorSubir(estado: CuentaPorSubir.Estado = CuentaPorSubir.Estado.POR_SUBIR, venueId: String = NEGOCIO) =
        context.getSharedPreferences(CarritoEnCurso.PREFS_NAME, Context.MODE_PRIVATE).edit().putString(
            "cuenta_k-$venueId", Gson().toJson(CuentaPorSubir(venueId, CarritoDto.desde("k-$venueId", CartState()), 5000, subeSola = true, estado = estado)),
        ).commit()

    @Test fun `D3 la cuenta de Pagar despues por subir se espera, y la que ya no sube sola se dice`() = runBlocking {
        cuentaPorSubir()
        assertThat(retiro.pasarA("negocio-2", null)).isEqualTo(
            "Esta terminal ahora es de otra sucursal. Tiene 1 cuenta de «Pagar después» $PENDIENTE si en una hora dice lo mismo.",
        )
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token") // con esa sesión sube
        verify(exactly = 2) { PaymentSyncScheduler.runNow(any()) } // la pide al pasarla y al retirarla
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 1 cuenta de «Pagar después» sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado si en una hora dice lo mismo.")

        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        cuentaPorSubir(CuentaPorSubir.Estado.RECHAZADA)
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro y 1 cuenta de «Pagar después» sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")

        db.syncIntentDao().dismiss("cobro-1", NEGOCIO)
        cuentaPorSubir(CuentaPorSubir.Estado.REVISAR) // ya está en el SERVIDOR
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
    }

    /** Codex código r1 #4: la retiran sin sesión y la reactivan en otra: ahí nadie vería la cuenta de la anterior. */
    @Test fun `D3 P1 retirada y reactivada en otra sucursal no pierde de vista la cuenta de la anterior`() = runBlocking {
        cuentaPorSubir()
        storage.clearSession()
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()

        respuesta = enElNorte
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.activadaEnOtraSucursal(enElNorte)).isTrue()
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cuenta de «Pagar después» de la sucursal anterior")
        assertThat(metenElCodigo("negocio-2").esOtraSucursal).isTrue()
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = false)).contains("1 cuenta de «Pagar después»")
        assertThat(storage.getVenueId()).isEqualTo(NEGOCIO)

        // En la suya, sí: ahí está su cuenta y sube.
        respuesta = estado("ACTIVE", activada = true)
        aparato.checkActivationStatusWithBackend()
        assertThat(aparato.isDeviceActivated()).isTrue()
        assertThat(CuentasPorSubir.porSubir(context, NEGOCIO)).isEqualTo(1)
    }

    @Test fun `D3 activada de todas formas en otra sucursal, la cuenta sigue guardada, no estorba ahi y se dice al retirarla`() = runBlocking {
        cuentaPorSubir()
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true)).isNull()
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-2")
        assertThat(CuentasPorSubir.sinRegistrar(context, NEGOCIO)).isEqualTo(1)
        assertThat(retiro.avisoDeLaAnterior("Fonda")).isNull() // vuelve justo a resolverla

        respuesta = estado("RETIRED", activada = false, venueId = "negocio-2")
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.avisoAlAbrir()).contains("Tiene 1 cuenta de «Pagar después» sin registrar o sin revisar")
        assertThat(CuentasPorSubir.sinRegistrar(context, NEGOCIO)).isEqualTo(1)
    }

    private suspend fun corte(id: String, operacion: String? = "op-$id", respuesta: String? = null, estado: String = "REVIEW") = db.localShiftSessionDao().insertar(
        LocalShiftSessionEntity(
            localSessionId = id, venueId = NEGOCIO, openingKind = "LOCAL", openingStatus = "CONFIRMED", originalOpenedAt = "2026-12-29T10:00:00Z", startingCash = "0",
            openedByStaffId = "mesera", closeOperationId = operacion, countedCash = "180", localStatus = "CLOSED", openSlot = null, closeStatus = estado,
            closeEvidenceJson = respuesta, createdAt = 1, updatedAt = 1,
        ),
    )

    /** Codex r1 #2: el corte que el SERVIDOR rechazó ya no está «por subir», y lo que contó la cajera sólo existe aquí. */
    @Test fun `el corte que el SERVIDOR rechazo tambien la detiene, y la retirada lo dice`() = runBlocking {
        corte("conflicto", respuesta = "{}") // el SERVIDOR ya tiene ese conteo: otra caja cerró antes
        corte("visto", operacion = null) // lo cerraron en otro aparato: aquí nadie contó
        assertThat(retiro.avisoDeLaAnterior("Fonda Norte")).isNull()

        corte("rechazado")
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene aperturas o cierres de caja de la sucursal anterior sin registrar o sin revisar")
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene aperturas o cierres de caja sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    /** Codex r3 #3, visto en la PAX: la cajera cerró su caja sin internet, salió, y la pantalla sólo decía «pide a Avoqado que la active». */
    @Test fun `el corte que falta subir, sin nadie adentro, tampoco se calla, ni al retirarla en otra sucursal`() = runBlocking {
        corte("por-subir", estado = "PENDING")
        storage.clearSession()
        aparato.checkActivationStatusWithBackend()
        quedoCerrada()
        val loDice = "Esta terminal fue retirada. Tiene aperturas o cierres de caja sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado."
        assertThat(retiro.avisoAlAbrir()).isEqualTo(loDice)

        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true)).isNull()
        reabre()
        aparato.checkActivationStatusWithBackend()
        quedoBorrada() // en ésta no guarda nada
        assertThat(retiro.avisoAlAbrir()).isEqualTo(loDice) // ronda de dirección: lo de la primera se callaba
    }

    @Test fun `la ronda sin mandar de la primera sucursal tambien se dice al retirarla en la segunda`() = runBlocking {
        db.syncIntentDao().insert(SyncIntentEntity(id = "ronda", venueId = NEGOCIO, seq = 1, type = "ADD_ITEMS", payloadJson = "{}", status = SyncIntentEntity.STATUS_PENDING))
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true)).isNull()
        reabre()
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene movimientos sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    /** Codex r3 #4: la tarjeta en duda de A no la puede subir la sesión de B: decía «Está subiendo», y conservaba esa sesión para siempre. */
    @Test fun `la tarjeta de la primera sucursal no dice que esta subiendo con la sesion de la segunda`() = runBlocking {
        db.paymentAttemptDao().insert(
            PaymentAttemptEntity(
                attemptId = "en-duda", venueId = NEGOCIO, processor = "ANGELPAY", state = "INDETERMINADO", amountCents = 1_000, tipCents = 0,
                recordingRoute = "FAST", paymentContextJson = "{}", createdAt = 1, updatedAt = 1,
            ),
        )
        storage.saveVenueId("negocio-2")
        storage.saveSessionTokens("de-la-nueva", "refresh", null)
        storage.saveStaffId("cajera")
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isNull()
        verify(exactly = 0) { LedgerSweepScheduler.runOnceNow(any()) }
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    @Test fun `sin sesion y sin poder leer la base no dice que esta subiendo, ni borra`() = runBlocking {
        storage.clearSession()
        val conFalla = RetiroDeTerminal(context, storage, CommandInbox(storage)) { throw android.database.sqlite.SQLiteDiskIOException("disco") }
        conFalla.borrarSiYaSubio()
        quedoCerrada()
        assertThat(conFalla.aviso()).isEqualTo("Esta terminal fue retirada. Tiene movimientos sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    /** Preguntar por una tarjeta de AngelPay gasta uno de sus cinco intentos: retirada y sin nadie adentro, se guardan para cuando vuelva. */
    @Test fun `retirada y sin sesion no gasta los intentos de la tarjeta en duda`() = runBlocking {
        every { LedgerSweepScheduler.runServerRecoveryNow(any()) } returns Unit
        val dudas = mockk<LedgerUnknownRecovery>(relaxed = true)
        suspend fun pasada() = TestListenableWorkerBuilder<LedgerShadowSweepWorker>(context).setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) = LedgerShadowSweepWorker(
                appContext, workerParameters, db.paymentAttemptDao(), mockk(relaxed = true), storage, mockk(relaxed = true), mockk(relaxed = true), dudas,
            )
        }).build().doWork()
        storage.marcarRetirada()
        pasada() // todavía con sesión: es la que pide `cerrar`
        coVerify(exactly = 1) { dudas.recover(NEGOCIO, any()) }
        storage.clearSession()
        pasada()
        coVerify(exactly = 1) { dudas.recover(any(), any()) }
    }

    /** Codex r4 #4: un cobro tapaba el corte que tampoco ha subido. Lo que guarda se dice completo, con y sin alguien adentro. */
    @Test fun `el cobro no tapa lo demas que guarda`() = runBlocking {
        cobroDeMesa()
        corte("por-subir", estado = "PENDING")
        db.pendingRefundDao().insertIgnore(devolucion("dev-1", PendingRefundEntity.SYNC_STATUS_PENDING))
        db.pendingRefundDao().insertIgnore(devolucion("dev-2", PendingRefundEntity.SYNC_STATUS_FAILED))
        db.syncIntentDao().insert(SyncIntentEntity(id = "ronda", venueId = NEGOCIO, seq = 2, type = "ADD_ITEMS", payloadJson = "{}", status = SyncIntentEntity.STATUS_PENDING))
        val todo = "1 cobro, 2 devoluciones, aperturas o cierres de caja y otros movimientos"
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.aviso()).startsWith("Esta terminal fue retirada. Tiene $todo sin registrar o sin revisar: déjala prendida")
        storage.clearSession()
        assertThat(retiro.aviso()).startsWith("Esta terminal fue retirada. Tiene $todo sin registrar o sin revisar:")
        assertThat(retiro.avisoDeLaAnterior("Fonda Norte")).contains("Tiene $todo de la sucursal anterior")
    }

    /** Codex r5 #4: el corte espera a un efectivo que el SERVIDOR ya rechazó: ninguno sube solo, y mandaba esperar una hora. */
    @Test fun `con algo que nadie va a subir solo pide avisar ya, no en una hora`() = runBlocking {
        corte("por-subir", estado = "PENDING")
        assertThat(retiro.aviso()).endsWith("avisa a Avoqado si en una hora dice lo mismo.")
        cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
        assertThat(retiro.aviso()).endsWith("déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    /**
     * Codex r6 #1 y r7 #1: el aviso se decidía según lo que contestaba el SERVIDOR, y siempre faltaba un caso: la que espera su código, o la que se
     * quedó sin internet después de saber que la desactivaron. Mientras se ve «Activar Terminal», alguien puede borrarla: lo dice siempre.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `conteste lo que conteste el SERVIDOR, Activar Terminal dice lo que guarda`() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        suspend fun enCadaCaso(revisa: (String, String?) -> Unit) {
            val casos = linkedMapOf<String, () -> Unit>(
                "sin internet desde el principio" to { sinInternet = true },
                "borrada de Avoqado" to { laBorraron = true },
                "espera su código en la otra" to { respuesta = estado("INACTIVE", activada = false, venueId = "negocio-2") },
                "la portada supo que la desactivaron y se fue la red" to { sinInternet = true },
                "retirada" to { respuesta = estado("RETIRED", activada = false) },
                "retirada y sin red" to { sinInternet = true },
                "retirada, y espera su código en la otra" to { respuesta = estado("INACTIVE", activada = false, venueId = "negocio-2") },
            )
            casos.forEach { (caso, contesta) ->
                sinInternet = false
                laBorraron = false
                contesta()
                val pantalla = ActivationViewModel(mockk(), aparato, mockk(), mockk(), retiro, ConnectionStateManager())
                repeat(2) {
                    pantalla.checkAlreadyActivatedOnBackend()
                    revisa(caso, pantalla.avisoDeRetirada.value)
                }
            }
        }
        try {
            cobroDeMesa(estado = SyncIntentEntity.STATUS_REJECTED)
            enCadaCaso { caso, aviso -> assertWithMessage(caso).that(aviso.orEmpty()).containsMatch("(Esta terminal t|T)iene 1 cobro sin registrar o sin revisar: .*no la borres") }

            db.syncIntentDao().dismiss("cobro-1", NEGOCIO)
            enCadaCaso { caso, aviso -> assertWithMessage("$caso, sin nada").that(aviso.orEmpty()).doesNotContain("iene ") }
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** Codex r8 #1: la misma pantalla abierta. Lo último que guardaba terminó de subir y se fue la red: ya no dice que lo guarda. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `con la pantalla abierta, el aviso sigue a lo que guarda aunque no haya internet`() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val casos = mapOf(
                "desactivada" to estado("INACTIVE", activada = false),
                "espera su código en la otra" to estado("INACTIVE", activada = false, venueId = "negocio-2"),
                "activada en la otra" to estado("ACTIVE", activada = true, venueId = "negocio-2"),
                "retirada" to estado("RETIRED", activada = false),
            )
            casos.entries.forEachIndexed { i, (caso, contesta) ->
                sinInternet = false
                respuesta = contesta
                cobroDeMesa("cobro-$i", SyncIntentEntity.STATUS_REJECTED, seq = i + 1L)
                val pantalla = ActivationViewModel(mockk(), aparato, mockk(), mockk(), retiro, ConnectionStateManager())
                pantalla.checkAlreadyActivatedOnBackend()
                assertWithMessage(caso).that(pantalla.avisoDeRetirada.value).contains("iene 1 cobro")

                sinInternet = true
                db.syncIntentDao().dismiss("cobro-$i", NEGOCIO)
                repeat(2) { pantalla.checkAlreadyActivatedOnBackend() }
                assertWithMessage("$caso, ya sin nada").that(pantalla.avisoDeRetirada.value.orEmpty()).doesNotContain("iene ")

                cobroDeMesa("otro-$i", SyncIntentEntity.STATUS_REJECTED, seq = i + 10L)
                pantalla.checkAlreadyActivatedOnBackend()
                assertWithMessage("$caso, otra vez con algo").that(pantalla.avisoDeRetirada.value).contains("iene 1 cobro")
                db.syncIntentDao().dismiss("otro-$i", NEGOCIO)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** Codex r8 #2: la devolución del motor propio que se quedó sin respuesta salía como «1 cobro», y quien avisa buscaba una venta. */
    @Test fun `lo del motor propio se dice por su nombre, venta o devolucion`() = runBlocking {
        val cobrada = aprobadoDelMotor.copy(registro = EstadoDelRegistro.REGISTRADO, registroRecibo = "recibo-1")
        val enDuda = cobrada.copy(
            attemptId = "2".padStart(32, '0'), operacion = Operacion.CANCELACION, operacionOriginal = cobrada.attemptId, estado = EstadoDelIntento.NO_SE,
            registro = null, registroRecibo = null, reporte = EstadoDelReporte.PENDIENTE, resultadoParaReportar = ResultadoParaReportar.PUDO_ENTRAR,
        )
        db.libretaDao().insertar(cobrada)
        db.libretaDao().insertar(enDuda)
        assertThat(retiro.aviso()).startsWith("Esta terminal fue retirada. Tiene 1 devolución sin registrar o sin revisar:")
        assertThat(retiro.avisoDeLaAnterior("Norte")).startsWith("Esta terminal ahora es de «Norte». Tiene 1 devolución de la sucursal anterior")

        for (viva in listOf(EstadoDelIntento.ANOTADO, EstadoDelIntento.ENVIADO)) {
            db.openHelper.writableDatabase.execSQL("UPDATE intentos SET estado = '$viva', reporte = 'NO_APLICA' WHERE operacion = 'CANCELACION'")
            assertWithMessage("$viva").that(retiro.aviso()).contains("Tiene 1 devolución sin registrar")
        }

        db.libretaDao().insertar(aprobadoDelMotor.copy(attemptId = "3".padStart(32, '0')))
        assertThat(retiro.aviso()).contains("Tiene 1 cobro y 1 devolución sin registrar")
        aparato.checkActivationStatusWithBackend()
        assertThat(storage.getToken()).isEqualTo("token") // y se sigue cuidando
    }

    /** Codex r5 #5: abrir y cerrar sin internet son dos movimientos en una fila: la lista no da un número que puede ser falso. */
    @Test fun `la caja se dice sin numero`() = runBlocking {
        corte("por-subir", estado = "PENDING")
        db.openHelper.writableDatabase.execSQL("UPDATE local_shift_sessions SET opening_status = 'PENDING'")
        assertThat(retiro.aviso()).contains("Tiene aperturas o cierres de caja sin registrar o sin revisar")
        db.openHelper.writableDatabase.execSQL("UPDATE local_shift_sessions SET opening_status = 'REVIEW'")
        assertThat(retiro.aviso()).contains("Tiene aperturas o cierres de caja sin registrar o sin revisar")
    }

    /** Codex r4 #1: la venta de un turno de A no sale con la sesión de B (`ShiftReplayGate`): decía «Está subiendo», para siempre. */
    @Test fun `la venta de la primera sucursal no espera a la sesion de la segunda`() = runBlocking {
        venta("PENDING")
        storage.saveVenueId("negocio-2")
        storage.saveSessionTokens("de-la-nueva", "refresh", null)
        storage.saveStaffId("cajera")
        aparato.checkActivationStatusWithBackend()
        quedoBorrada()
        assertThat(retiro.avisoAlAbrir()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    /** Codex r4 #2: el cobro ya está registrado, pero los datos de su recibo sólo los tiene la PAX. */
    @Test fun `el recibo que le falta a la primera sucursal tambien se dice al retirarla en la segunda`() = runBlocking {
        db.libretaDao().insertar(aprobadoDelMotor)
        db.openHelper.writableDatabase.execSQL("UPDATE intentos SET registro = 'REGISTRADO', servidorEvidencia = 'APROBADO'")
        storage.saveVenueId("negocio-2")
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene movimientos sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")
    }

    /** Codex r1 #5: «Está subiendo 1 cobro» tapaba lo que nunca va a subir solo. */
    @Test fun `mientras sube lo demas tambien dice lo que hay que revisar`() = runBlocking {
        cobroDeMesa()
        cobroConSaldo()
        db.pendingRefundDao().insertIgnore(devolucion("dev-1", PendingRefundEntity.SYNC_STATUS_FAILED))
        aparato.checkActivationStatusWithBackend()
        assertThat(retiro.aviso()).isEqualTo(
            "Esta terminal fue retirada. Tiene 2 cobros y 1 devolución sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.",
        )
    }

    /** Codex r1 #6: de regreso de B decía «2 cobros de la sucursal anterior» con uno de B y otro de A, y el de A no la dejaba volver a A. */
    @Test fun `lo que guarda de una tercera sucursal, o de aquella a la que vuelve, no cuenta ni la detiene`() = runBlocking {
        cobroDeMesa()
        venta("PENDING")
        db.pendingRefundDao().insertIgnore(devolucion("dev-1", PendingRefundEntity.SYNC_STATUS_PENDING))
        db.paymentAttemptDao().insert(
            PaymentAttemptEntity(
                attemptId = "en-duda", venueId = NEGOCIO, processor = "ANGELPAY", state = "INDETERMINADO", amountCents = 1_000, tipCents = 0,
                recordingRoute = "FAST", paymentContextJson = "{}", createdAt = 1, updatedAt = 1,
            ),
        )
        db.libretaDao().insertar(aprobadoDelMotor)
        assertThat(retiro.avisoDeLaAnterior("Fonda Norte")).contains("Tiene 4 cobros y 1 devolución de la sucursal anterior")
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true)).isNull()
        reabre()

        db.syncIntentDao().insert(SyncIntentEntity(id = "de-b", venueId = "negocio-2", seq = 1, type = "PAY_CASH", payloadJson = "{}", status = SyncIntentEntity.STATUS_REJECTED))
        assertThat(retiro.pasarA(NEGOCIO, "Fonda")).contains("Tiene 1 cobro de la sucursal anterior")
        db.syncIntentDao().dismiss("de-b", "negocio-2")
        assertThat(retiro.pasarA(NEGOCIO, "Fonda")).isNull()
    }

    /** Codex r1 #3: si el disco no guarda, el proceso nuevo vuelve a leer la anterior: no se dice que ya se pasó. */
    @Test fun `si tampoco puede guardar la nueva no dice que ya se paso`() = runBlocking {
        val real = context.getSharedPreferences("lleno", Context.MODE_PRIVATE)
        real.edit().putString("venue_id", NEGOCIO).commit()
        var falla = true // así falla de verdad: cambia la memoria del proceso y contesta false
        val lleno = object : SharedPreferences by real {
            override fun edit(): SharedPreferences.Editor {
                val e = real.edit()
                return object : SharedPreferences.Editor by e {
                    override fun putString(key: String?, value: String?) = apply { e.putString(key, value) }
                    override fun putBoolean(key: String?, value: Boolean) = apply { e.putBoolean(key, value) }
                    override fun remove(key: String?) = apply { e.remove(key) }
                    override fun commit() = e.commit() && !falla
                }
            }
        }
        val sinDisco = SecureStorage(context).also {
            SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }.set(it, lazyOf<SharedPreferences>(lleno))
        }
        assertThat(sinDisco.getVenueId()).isEqualTo(NEGOCIO)
        sinDisco.saveSessionTokens("token", "refresh", null)
        sinDisco.setShiftSystemEnabled(false)
        val seReinicia = runCatching { RetiroDeTerminal(context, sinDisco, CommandInbox(sinDisco)) { db }.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true) }.isSuccess
        assertThat(seReinicia).isFalse()
        assertThat(sinDisco.getVenueId()).isEqualTo(NEGOCIO) // Codex r2 #4: con la nueva en memoria, la siguiente pregunta la daba por pasada y reiniciaba
        // Codex r4 #5: y nada de la anterior cambió por intentarlo.
        assertThat(sinDisco.getToken()).isEqualTo("token")
        assertThat(sinDisco.isShiftSystemEnabled()).isFalse()

        // Codex r5 #2: y la mudanza que falló no se hace sola después, cuando otra escritura sí llega al disco.
        falla = false
        sinDisco.marcarRetirada()
        sinDisco.terminarLaMudanza(lleno)
        assertThat(sinDisco.getVenueId()).isEqualTo(NEGOCIO)
        assertThat(sinDisco.estaRetirada()).isTrue()
    }

    /** Codex r2 #1: contaba los cobros de todas y preguntaba «¿queda algo?» sólo de la suya: decía «pide a Avoqado que la active». */
    @Test fun `la retirada de la segunda sucursal tambien dice lo que quedo de la primera`() = runBlocking {
        cobroDeMesa()
        assertThat(retiro.pasarConCodigo("negocio-2", "Fonda Norte", aunqueGuardeAlgo = true)).isNull()
        reabre()
        assertThat(retiro.aviso()).isEqualTo("Esta terminal fue retirada. Tiene 1 cobro sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.")

        storage.saveSessionTokens("de-la-nueva", "refresh", null)
        storage.saveStaffId("cajera")
        db.syncIntentDao().insert(SyncIntentEntity(id = "de-b", venueId = "negocio-2", seq = 1, type = "PAY_CASH", payloadJson = "{}", status = SyncIntentEntity.STATUS_PENDING))
        assertThat(retiro.aviso()).isEqualTo( // dice todo lo que guarda; con la sesión de B sube el de B
            "Esta terminal fue retirada. Tiene 2 cobros sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado.",
        )
    }

    /** Codex r2 #2: la terminal dijo «no se cobró», el SERVIDOR sí lo registró y nadie ha tocado «Entendido»: al mudarse ese aviso ya no sale. */
    @Test fun `el cobro que si paso y nadie ha dicho Entendido tambien la detiene`() = runBlocking {
        db.paymentAttemptDao().insert(
            PaymentAttemptEntity(
                attemptId = "si-paso", venueId = NEGOCIO, processor = "ANGELPAY", state = "DESCARTADA", amountCents = 1_000, tipCents = 0, recordingRoute = "FAST",
                paymentContextJson = "{}", createdAt = 1, updatedAt = 1, serverOutcome = "RECORDED", serverPaymentId = "pago-1", serverAmountCents = 1_000, serverTipCents = 0,
            ),
        )
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).contains("Tiene 1 cobro de la sucursal anterior sin registrar o sin revisar")
        assertThat(retiro.aviso()).contains("Tiene 1 cobro sin registrar o sin revisar")
        assertThat(db.paymentAttemptDao().reconocerCobroRegistrado("si-paso", NEGOCIO, "mesera", 2)).isEqualTo(1)
        assertThat(retiro.pasarA("negocio-2", "Fonda Norte")).isNull()
    }

    /** El código, el QR y la activación a distancia guardan la sucursal directo, sin pasar por la pregunta al SERVIDOR. */
    @Test fun `activarla con codigo en otro negocio tampoco se queda con la sesion del anterior`() = runBlocking {
        cobroDeMesa()
        aparato.checkActivationStatusWithBackend()
        storage.saveVenueId("otro-negocio")
        assertThat(storage.getVenueId()).isEqualTo("otro-negocio")
        assertThat(storage.getToken()).isNull()
        assertThat(aparato.isDeviceActivated()).isTrue()
    }

    /** Codex r4 #1 de D18: con algo sin registrar de la anterior no se pasa sola; la activan con código y abría en Inicio con la persona de la otra. */
    @Test fun `activarla con codigo en otra sucursal pide el PIN aunque no estuviera retirada`() {
        assertThat(storage.abreEnInicio()).isTrue()
        storage.saveVenueId(NEGOCIO)
        assertThat(storage.abreEnInicio()).isTrue() // la misma sucursal: cada PIN la vuelve a guardar
        storage.saveVenueId("otro-negocio")
        assertThat(storage.abreEnInicio()).isFalse()
        storage.saveSessionTokens("de-la-nueva", "refresh", null)
        assertThat(storage.abreEnInicio()).isTrue()

        storage.mudarAlReabrir("negocio-2")
        storage.saveVenueId("negocio-3") // metieron un código antes de que se volviera a abrir: manda el código
        reabre()
        assertThat(storage.getVenueId()).isEqualTo("negocio-3")
    }

    private companion object {
        const val NEGOCIO = "negocio-1"
        const val PENDIENTE = "de la sucursal anterior sin registrar o sin revisar: déjala prendida y con internet, no la borres y avisa a Avoqado"
        const val AVISA_YA = "Esta terminal ahora es de «Fonda Norte». Tiene 1 cobro $PENDIENTE."
        const val SUBE_SOLO = "Esta terminal ahora es de «Fonda Norte». Tiene 1 cobro $PENDIENTE si en una hora dice lo mismo."
    }
}
