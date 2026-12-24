package com.jaac.avoqado_tpv.features.shift

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.fixtures.arrancarEnIpv4
import com.avoqado.cobropropio.fixtures.baseLiteral
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.EvidenciaDelServidor
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.obligaAlCierre
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.di.DatabaseModule
import com.jaac.avoqado_tpv.core.domain.models.Result as AppResult
import com.jaac.avoqado_tpv.core.remotepayment.BandejaServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery.LecturaDelIntento
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.shift.data.repository.ConsultaDelCierreDeCaja
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftReplayGate
import com.jaac.avoqado_tpv.features.shift.data.task5RoomShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File
import java.math.BigDecimal

/**
 * Task 11 (§8.5): el cierre de Caja sobre la base migrada por la ruta REAL (`DatabaseModule.provideDatabase` sobre un archivo
 * sembrado con el esquema exportado), con una sesión `MANAGED` abierta.
 *
 * `runBlocking` y no `runTest`: la consulta lleva un tope de reloj y Room corre en sus propios hilos (como
 * `LiberacionPorSolicitudRoomTest`). Los folios del motor se siembran con su Caja y su `contextoJson` válidos (hasta la Task 16 el
 * motor los anota con la caja vacía). Sin PAN, BIN, últimos 4 ni tags EMV: la tarjeta de los folios va vacía.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CierreConElMotorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = mockk<SecureStorage>(relaxed = true)
    private val socket = mockk<SocketManager>(relaxed = true)
    private val servidores = mutableListOf<MockWebServer>()

    @After fun close() {
        servidores.forEach { it.shutdown() }
        context.deleteDatabase(AvoqadoDatabase.DATABASE_NAME)
    }

    /** a · 45 → 48: tres heredados (uno de la cola), y luego un folio del motor por cada estado de §3 que obliga. */
    @Test fun `a 45 a 48 con heredados`() = runBlocking<Unit> { conHeredados("45.json") }

    /** b · 47 → 48, las mismas afirmaciones. */
    @Test fun `b 47 a 48 igual`() = runBlocking<Unit> { conHeredados("47.json") }

    /** c · un folio del motor de antes de la 48 vive sólo en `payment_attempts`: sigue en su rama ATTEMPT, nunca «no se cobró». */
    @Test fun `c un folio viejo sin fila en intentos sigue en su rama ATTEMPT`() = runBlocking<Unit> {
        val db = migrada("47.json") { intento(it, "pa-viejo", "BLUMON", "KERNEL_ACTIVO", contexto = "{\"cobradoPor\":\"MOTOR\"}") }
        try {
            val turno = db.localShiftSessionDao()
            assertThat(turno.ejecucionesPorResolver(VENUE, SESION).map { it.owner to it.ownerId }).containsExactly("ATTEMPT" to "pa-viejo")
            assertThat(turno.intentosSinRepresentar(VENUE, SESION)).isEqualTo(1)
            val texto = ((caja(db).guardarCierreLocal(VENUE, SESION)) as AppResult.Error).exception.userMessage
            assertThat(texto).contains("1 operación con tarjeta sin confirmar")
            assertThat(texto.lowercase()).doesNotContain("no se cobró")
            assertThat(turno.leer(VENUE, SESION)!!.localStatus).isEqualTo("OPEN")
        } finally { db.close() }
    }

    /** d · el cierre REAL no cierra con un aprobado del motor sin registrar; registrado por `recoverDelMotor`, el MISMO cierre pasa. */
    @Test fun `d el cierre REAL no cierra con un aprobado sin registrar`() = runBlocking<Unit> {
        // El registro de una venta MANAGED pasa por `ShiftReplayGate`, que exige un turno del SERVIDOR con forma de cuid.
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val aprobado = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
            meter(db, aprobado)

            val bloqueado = caja(db).guardarCierreLocal(VENUE, SESION)
            assertThat((bloqueado as AppResult.Error).exception.userMessage)
                .isEqualTo("No se puede cerrar la caja: hay 1 cobro aprobado que todavía se está registrando en Avoqado. Se registra solo; vuelve a cerrar en unos minutos.")
            assertThat(db.localShiftSessionDao().leer(VENUE, SESION)!!.localStatus).isEqualTo("OPEN")

            val servidor = ServidorSimuladoDispatcher()
            assertThat(registrador(db, servidorCon(servidor)).recoverDelMotor(VENUE, System.currentTimeMillis())).isEqualTo(1)
            assertThat(withContext(Dispatchers.IO) { db.libretaDao().buscar(aprobado.attemptId) }!!.registro).isEqualTo(EstadoDelRegistro.REGISTRADO)
            assertThat(servidor.postsFast.map { it.llave }).containsExactly(aprobado.attemptId)

            assertThat(caja(db).guardarCierreLocal(VENUE, SESION)).isInstanceOf(AppResult.Success::class.java)
            assertThat(db.localShiftSessionDao().leer(VENUE, SESION)!!.localStatus).isEqualTo("CLOSED")
        } finally { db.close() }
    }

    /**
     * d2 · Task 16 (rutas A1): una venta que el motor dejó `NO_SE` y de la que el SERVIDOR dijo que hay pago (sin su id) bloquea con
     * «se está registrando»; el registrador la toma con el mismo POST por folio y el MISMO cierre pasa.
     */
    @Test fun `d2 la evidencia del SERVIDOR sin pago se registra y la caja cierra`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val f = folio(EstadoDelIntento.NO_SE, registro = EstadoDelRegistro.PENDIENTE, evidencia = EvidenciaDelServidor.APROBADO, turno = TURNO_CUID)
            meter(db, f)

            val bloqueado = caja(db).guardarCierreLocal(VENUE, SESION)
            assertThat((bloqueado as AppResult.Error).exception.userMessage)
                .isEqualTo("No se puede cerrar la caja: hay 1 cobro aprobado que todavía se está registrando en Avoqado. Se registra solo; vuelve a cerrar en unos minutos.")

            val servidor = ServidorSimuladoDispatcher()
            assertThat(registrador(db, servidorCon(servidor)).recoverDelMotor(VENUE, System.currentTimeMillis())).isEqualTo(1)
            assertThat(servidor.postsFast.map { it.llave }).containsExactly(f.attemptId)
            assertThat(caja(db).guardarCierreLocal(VENUE, SESION)).isInstanceOf(AppResult.Success::class.java)
        } finally { db.close() }
    }

    /**
     * d3 · Task 16 (rutas A4/A5): un aprobado que el registrador nunca acepta (contexto de otra sucursal) o que ya atoró (5 rechazos)
     * no dice «Se registra solo»: manda al gerente o a soporte.
     */
    @Test fun `d3 el aprobado que no se registra solo manda a soporte`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val malo = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID).let {
                it.copy(contextoJson = it.contextoJson!!.replace("\"$VENUE\"", "\"otra-sucursal\""))
            }
            meter(db, malo)
            assertThat((caja(db).guardarCierreLocal(VENUE, SESION) as AppResult.Error).exception.userMessage).isEqualTo(
                "No se puede cerrar la caja: hay 1 cobro aprobado que no se pudo registrar en Avoqado. Avisa a tu gerente o a soporte; no lo vuelvas a cobrar.",
            )

            val atorado = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
                .copy(registroIntentos = 5) // revisión final A2: ya no hay arriendo eterno; cuentan sus intentos
            meter(db, atorado)
            val bueno = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
            meter(db, bueno)
            assertThat((caja(db).guardarCierreLocal(VENUE, SESION) as AppResult.Error).exception.userMessage).isEqualTo(
                "No se puede cerrar la caja: hay 1 cobro aprobado que todavía se está registrando en Avoqado. Se registra solo; vuelve a " +
                    "cerrar en unos minutos.\n\nAdemás hay 2 cobros aprobados que no se pudieron registrar en Avoqado. Avisa a tu gerente o " +
                    "a soporte; no los vuelvas a cobrar.",
            )
            assertThat(db.localShiftSessionDao().leer(VENUE, SESION)!!.localStatus).isEqualTo("OPEN")
        } finally { db.close() }
    }

    /** e · un folio con fila en las dos tablas cuenta UNA vez, en su rama ATTEMPT (el `NOT EXISTS`). */
    @Test fun `e un folio con fila en las dos tablas cuenta una vez`() = runBlocking<Unit> {
        val id = AttemptId.nuevo().valor
        val db = migrada("47.json") { intento(it, id, "BLUMON", "AUTORIZADO") }
        try {
            meter(db, folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, id = id))
            val turno = db.localShiftSessionDao()
            assertThat(turno.contarObligaciones(VENUE, SESION)).isEqualTo(1)
            assertThat(turno.intentosSinRepresentar(VENUE, SESION)).isEqualTo(1)
            assertThat(turno.paginaObligaciones(VENUE, SESION, 0).map { it.owner to it.ownerId }).containsExactly("ATTEMPT" to id)
        } finally { db.close() }
    }

    /** f · ATTEMPT + REMOTE + MOTOR: cada uno va a su consulta, una vez, y el folio del motor nunca a `recoverOne`. */
    @Test fun `f los tres tipos juntos al preguntar`() = runBlocking<Unit> {
        val db = migrada("47.json") { intento(it, "pa-f", "ANGELPAY", "INDETERMINADO") }
        try {
            remota(db, "req-f")
            val motor = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE)
            meter(db, motor)
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)
            assertThat(pendientes.map { it.owner to it.ownerId })
                .containsExactly("ATTEMPT" to "pa-f", "REMOTE" to "req-f", "MOTOR" to motor.attemptId)

            val recuperacion = mockk<LedgerServerRecovery>()
            coEvery { recuperacion.recoverOne(VENUE, "pa-f", any(), false) } returns LecturaDelIntento(null, servidorContesto = true)
            coEvery { recuperacion.liberarDudasLocales(VENUE, any()) } returns LedgerServerRecovery.Solas()
            val bandeja = mockk<BandejaServerRecovery>()
            coEvery { bandeja.conciliar(VENUE, any()) } returns BandejaServerRecovery.Resultado(consultadas = 1, conciliadas = 0, sinRespuesta = 0)
            val aprobados = mockk<LedgerApprovalRecovery>()
            // Arreglo r5: la pasada espera SUS folios y no avisa «sin respuesta» (no llama al aviso).
            coEvery { aprobados.recoverDelMotor(VENUE, any(), listOf(motor.attemptId), any()) } returns 1
            val consulta = ConsultaDelCierreDeCaja(recuperacion, bandeja, dagger.Lazy { socket }, dagger.Lazy { aprobados })

            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()

            coVerify(exactly = 1) { recuperacion.recoverOne(VENUE, "pa-f", any(), false) }
            coVerify(exactly = 0) { recuperacion.recoverOne(any(), motor.attemptId, any(), any()) }
            coVerify(exactly = 1) { bandeja.conciliar(VENUE, any()) }
            coVerify(exactly = 1) { aprobados.recoverDelMotor(VENUE, any(), listOf(motor.attemptId), any()) }
        } finally { db.close() }
    }

    /**
     * g · no regresión del **POS → TPV**: sin folios del motor, un `REMOTE` `PROCESSING` sin intento vivo cuenta igual y `preguntar`
     * hace las mismas llamadas que en `67b2df20` (sólo la bandeja). Se escribió primero y pasó sobre la BASE 7f8731ea.
     */
    @Test fun `g no regresion REMOTE`() = runBlocking<Unit> {
        val db = migrada("47.json")
        try {
            remota(db, "req-g")
            val turno = db.localShiftSessionDao()

            assertThat(turno.contarObligaciones(VENUE, SESION)).isEqualTo(1)
            assertThat(turno.ejecucionesRemotas(VENUE, SESION)).isEqualTo(1)
            assertThat(turno.intentosSinRepresentar(VENUE, SESION)).isEqualTo(0)
            val pendientes = turno.ejecucionesPorResolver(VENUE, SESION)
            assertThat(pendientes).containsExactly(LocalShiftObligation("REMOTE", "req-g", CREADO, "MANAGED", SESION))

            val recuperacion = mockk<LedgerServerRecovery>()
            val bandeja = mockk<BandejaServerRecovery>()
            coEvery { bandeja.conciliar(VENUE, any()) } returns BandejaServerRecovery.Resultado(consultadas = 1, conciliadas = 0, sinRespuesta = 0)
            val consulta = ConsultaDelCierreDeCaja(recuperacion, bandeja, dagger.Lazy { socket })

            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()

            coVerify(exactly = 1) { bandeja.conciliar(VENUE, any()) }
            coVerify(exactly = 0) { recuperacion.recoverOne(any(), any(), any(), any()) }
            coVerify(exactly = 0) { recuperacion.liberarDudasLocales(any(), any()) }

            val cierre = caja(db).guardarCierreLocal(VENUE, SESION)
            assertThat((cierre as AppResult.Error).exception.userMessage).contains("1 operación del POS sin terminar")
            assertThat(turno.leer(VENUE, SESION)!!.localStatus).isEqualTo("OPEN")
        } finally { db.close() }
    }

    /** g2 · con el registrador cableado (la ruta de Hilt), sin folios del motor no se llama: la llamada sigue siendo sólo la bandeja. */
    @Test fun `g2 sin folios del motor no se registra nada`() = runBlocking<Unit> {
        val db = migrada("47.json")
        try {
            remota(db, "req-g2")
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)
            val bandeja = mockk<BandejaServerRecovery>()
            coEvery { bandeja.conciliar(VENUE, any()) } returns BandejaServerRecovery.Resultado(consultadas = 1, conciliadas = 0, sinRespuesta = 0)
            val aprobados = mockk<LedgerApprovalRecovery>()
            val consulta = ConsultaDelCierreDeCaja(mockk(), bandeja, dagger.Lazy { socket }, dagger.Lazy { aprobados })

            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()

            coVerify(exactly = 1) { bandeja.conciliar(VENUE, any()) }
            coVerify(exactly = 0) { aprobados.recoverDelMotor(any(), any(), any(), any()) }
        } finally { db.close() }
    }

    /** h · sin red, o con Avoqado sin contestar el `/fast`: la consulta lo dice («sin respuesta») y el folio sigue por registrar. */
    @Test fun `h el motor sin respuesta de Avoqado es sin respuesta`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            caja(db) // la sesión de la sucursal (la pide `ShiftReplayGate`)
            val motor = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
            meter(db, motor)
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)
            assertThat(pendientes.map { it.owner }).containsExactly("MOTOR")

            val sinRed = registrador(db, servidorCon(ServidorSimuladoDispatcher()), sesion = { false })
            assertThat(ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { socket }, dagger.Lazy { sinRed }).preguntar(VENUE, pendientes)).isTrue()

            val servidorMudo = servidorCon(object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
            })
            val mudo = registrador(db, servidorMudo)
            assertThat(ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { socket }, dagger.Lazy { mudo }).preguntar(VENUE, pendientes)).isTrue()
            assertThat(servidorMudo.requestCount).isAtLeast(1) // el /fast sí salió y Avoqado contestó 503 (la primera toma lo repite)

            assertThat(withContext(Dispatchers.IO) { db.libretaDao().buscar(motor.attemptId) }!!.registro).isEqualTo(EstadoDelRegistro.PENDIENTE)
            val texto = (caja(db).guardarCierreLocal(VENUE, SESION, sinRespuesta = true) as AppResult.Error).exception.userMessage
            assertThat(texto).contains("Sin conexión con Avoqado")
        } finally { db.close() }
    }

    /**
     * i · arreglo r5 (R5.6, R5.7): el intento anterior de un folio (de la pasada periódica) no tuvo respuesta y el folio está en su
     * pausa; ahora el SERVIDOR contesta bien. Este cierre no esperó nada que fallara: no dice «sin respuesta». Por el cierre REAL
     * (`closeShift` → la consulta → `guardarCierreLocal`): «Se registra solo», y con 5 intentos, el de soporte.
     */
    @Test fun `i un folio en su pausa tras un fallo sin respuesta dice se registra solo y con 5 intentos manda a soporte`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val mudo = registrador(db, servidorCon(object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
            }))
            val sano = ServidorSimuladoDispatcher()
            val consulta = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { socket }, dagger.Lazy { registrador(db, servidorCon(sano)) })
            val cajaReal = task5RoomShiftRepository(db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true) { v, p -> consulta.preguntar(v, p) }
            val enPausa = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
            meter(db, enPausa)
            suspend fun fila() = withContext(Dispatchers.IO) { db.libretaDao().buscar(enPausa.attemptId) }!!

            assertThat(mudo.recoverDelMotor(VENUE, System.currentTimeMillis())).isEqualTo(0) // la pasada periódica: 503
            assertThat(fila().registroIntentos).isEqualTo(1)
            assertThat(fila().registroArriendoHastaMs!!).isGreaterThan(System.currentTimeMillis()) // en su pausa
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)
            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()
            assertThat((cajaReal.closeShift(VENUE, SESION) as AppResult.Error).exception.userMessage).isEqualTo(
                "No se puede cerrar la caja: hay 1 cobro aprobado que todavía se está registrando en Avoqado. Se registra solo; vuelve a cerrar en unos minutos.",
            )

            // El quinto intento, también sin respuesta: la Caja manda a soporte (no «Sin conexión»).
            db.openHelper.writableDatabase.execSQL(
                "UPDATE intentos SET registroIntentos = 4, registroArriendoHastaMs = NULL WHERE attemptId = ?", arrayOf(enPausa.attemptId),
            )
            assertThat(mudo.recoverDelMotor(VENUE, System.currentTimeMillis())).isEqualTo(0)
            assertThat(fila().registroIntentos).isEqualTo(5)
            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()
            assertThat((cajaReal.closeShift(VENUE, SESION) as AppResult.Error).exception.userMessage).isEqualTo(
                "No se puede cerrar la caja: hay 1 cobro aprobado que no se pudo registrar en Avoqado. Avisa a tu gerente o a soporte; no lo vuelvas a cobrar.",
            )
            assertThat(sano.postsFast).isEmpty() // el cierre no mandó nada: el folio sigue en su pausa
            assertThat(db.localShiftSessionDao().leer(VENUE, SESION)!!.localStatus).isEqualTo("OPEN")
        } finally { db.close() }
    }

    /**
     * j · arreglo r6 (R6.2): la apertura LOCAL de la caja de la venta sigue sin confirmar, con sesión y red. `ShiftReplayGate` lo
     * detiene ANTES del POST: no es «sin respuesta». El intento cuenta, el folio queda en su pausa y el cierre REAL dice «Se registra
     * solo». Al confirmarse la apertura, la siguiente pasada que le toca lo registra.
     */
    @Test fun `j la apertura de la caja sin confirmar no es sin respuesta`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val sano = ServidorSimuladoDispatcher()
            val reg = registrador(db, servidorCon(sano))
            val consulta = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { socket }, dagger.Lazy { reg })
            val cajaReal = task5RoomShiftRepository(db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true) { v, p -> consulta.preguntar(v, p) }
            db.openHelper.writableDatabase.execSQL("UPDATE local_shift_sessions SET opening_status = 'PENDING' WHERE local_session_id = ?", arrayOf(SESION))
            // Ya le toca reintentar: un intento anterior y su pausa vencida.
            val motor = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID).copy(registroIntentos = 1)
            meter(db, motor)
            suspend fun fila() = withContext(Dispatchers.IO) { db.libretaDao().buscar(motor.attemptId) }!!
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)

            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()
            assertThat(sano.postsFast).isEmpty() // se detuvo antes del POST
            assertThat(fila().registro).isEqualTo(EstadoDelRegistro.PENDIENTE)
            assertThat(fila().registroIntentos).isEqualTo(2) // el intento cuenta
            assertThat(fila().registroArriendoHastaMs!!).isGreaterThan(System.currentTimeMillis()) // y queda en su pausa
            assertThat((cajaReal.closeShift(VENUE, SESION) as AppResult.Error).exception.userMessage).isEqualTo(
                "No se puede cerrar la caja: hay 1 cobro aprobado que todavía se está registrando en Avoqado. Se registra solo; vuelve a cerrar en unos minutos.",
            )

            // Se confirma la apertura y vence la pausa: la siguiente pasada lo registra.
            db.openHelper.writableDatabase.execSQL("UPDATE local_shift_sessions SET opening_status = 'CONFIRMED' WHERE local_session_id = ?", arrayOf(SESION))
            db.openHelper.writableDatabase.execSQL("UPDATE intentos SET registroArriendoHastaMs = NULL WHERE attemptId = ?", arrayOf(motor.attemptId))
            assertThat(reg.recoverDelMotor(VENUE, System.currentTimeMillis())).isEqualTo(1)
            assertThat(fila().registro).isEqualTo(EstadoDelRegistro.REGISTRADO)
            assertThat(sano.postsFast).hasSize(1)
        } finally { db.close() }
    }

    /**
     * l · arreglo r7: la apertura de esta caja quedó en `REVIEW` (el SERVIDOR la rechazó) y la pasada ya no la reintenta; la compuerta
     * exige `CONFIRMED`. El folio del motor no se registrará solo: el PRIMER cierre ya manda al gerente o a soporte, no dice «Se registra solo».
     */
    @Test fun `l la apertura en REVIEW no promete que se registra solo`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val sano = ServidorSimuladoDispatcher()
            val reg = registrador(db, servidorCon(sano))
            val consulta = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { socket }, dagger.Lazy { reg })
            val cajaReal = task5RoomShiftRepository(db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true) { v, p -> consulta.preguntar(v, p) }
            db.openHelper.writableDatabase.execSQL("UPDATE local_shift_sessions SET opening_status = 'REVIEW' WHERE local_session_id = ?", arrayOf(SESION))
            val motor = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
            meter(db, motor)
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)

            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()
            val mensaje = (cajaReal.closeShift(VENUE, SESION) as AppResult.Error).exception.userMessage
            assertThat(mensaje).contains("no se pudo registrar en Avoqado. Avisa a tu gerente o a soporte")
            assertThat(mensaje).doesNotContain("Se registra solo")
            assertThat(db.localShiftSessionDao().leer(VENUE, SESION)!!.localStatus).isEqualTo("OPEN") // la caja sigue retenida
            assertThat(withContext(Dispatchers.IO) { db.libretaDao().buscar(motor.attemptId) }!!.registro).isEqualTo(EstadoDelRegistro.PENDIENTE)
        } finally { db.close() }
    }

    /**
     * k · arreglo r6 (R6.3): una candidata ilegible de OTRA caja de la misma sucursal no es «sin respuesta». El folio de este cierre
     * está en su pausa con 5 intentos: el cierre REAL manda a soporte, no dice «Sin conexión».
     */
    @Test fun `k una fila ilegible de otra caja no es sin respuesta`() = runBlocking<Unit> {
        val db = migrada("47.json", turno = TURNO_CUID)
        try {
            val sano = ServidorSimuladoDispatcher()
            val reg = registrador(db, servidorCon(sano))
            val consulta = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { socket }, dagger.Lazy { reg })
            val cajaReal = task5RoomShiftRepository(db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true) { v, p -> consulta.preguntar(v, p) }
            // Otra caja de la sucursal, ya cerrada, con su propio turno: su folio no es obligación de este cierre.
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO local_shift_sessions (local_session_id, venue_id, opening_kind, server_shift_id, cash_drawer_session_id, " +
                    "opening_operation_id, opening_status, original_opened_at, starting_cash, opened_by_staff_id, local_status, open_slot, " +
                    "close_status, created_at, updated_at) VALUES ('s-otra', '$VENUE', 'LOCAL', '$OTRO_TURNO', 'cd-otra', 's-otra', 'CONFIRMED', " +
                    "'2026-11-30T15:00:00Z', '100.00', '$STAFF', 'CLOSED', NULL, 'NONE', 500, 500)",
            )
            val ilegible = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = OTRO_TURNO)
                .copy(localShiftSessionId = "s-otra", cashDrawerSessionId = "cd-otra")
            meter(db, ilegible)
            db.openHelper.writableDatabase.execSQL("UPDATE intentos SET marca = 'MARCA_DESCONOCIDA' WHERE attemptId = ?", arrayOf(ilegible.attemptId))
            val enPausa = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE, turno = TURNO_CUID)
                .copy(registroIntentos = 5, registroArriendoHastaMs = System.currentTimeMillis() + 60 * 60_000L)
            meter(db, enPausa)
            val pendientes = db.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION)
            assertThat(pendientes.map { it.ownerId }).containsExactly(enPausa.attemptId)

            assertThat(consulta.preguntar(VENUE, pendientes)).isFalse()
            assertThat((cajaReal.closeShift(VENUE, SESION) as AppResult.Error).exception.userMessage).isEqualTo(
                "No se puede cerrar la caja: hay 1 cobro aprobado que no se pudo registrar en Avoqado. Avisa a tu gerente o a soporte; no lo vuelvas a cobrar.",
            )
            assertThat(sano.postsFast).isEmpty()
        } finally { db.close() }
    }

    // ── a y b ───────────────────────────────────────────────────────────────────────────────────────────────────────────

    private suspend fun conHeredados(archivo: String) {
        val db = migrada(archivo) { old ->
            intento(old, "pa-blumon", "BLUMON", "AUTORIZADO")
            intento(old, "pa-nexgo", "ANGELPAY", "INDETERMINADO")
            old.execSQL(
                "INSERT INTO pending_payments (reference_number, venue_id, staff_id, amount, tip, merchant_account_id, blumon_serial_number, " +
                    "entry_mode, is_international, created_at, retry_count, sync_status, idempotency_key, shift_id, shift_membership, " +
                    "local_shift_session_id, cash_drawer_session_id) VALUES ('REF-1', '$VENUE', '$STAFF', '100.00', '0.00', 'cma-1', '', " +
                    "'OTHER', 0, $CREADO, 0, 'PENDING', 'k-1', '$TURNO', 'MANAGED', '$SESION', '$CAJON')",
            )
        }
        try {
            val turno = db.localShiftSessionDao()
            assertThat(turno.contarObligaciones(VENUE, SESION)).isEqualTo(3)
            assertThat(turno.intentosSinRepresentar(VENUE, SESION)).isEqualTo(2)

            val queObligan = listOf(
                folio(EstadoDelIntento.ANOTADO),
                folio(EstadoDelIntento.ENVIADO, reverso = EstadoDelReverso.PENDIENTE),
                folio(EstadoDelIntento.ENVIADO, reverso = EstadoDelReverso.RECLAMADO),
                folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.PENDIENTE),
                folio(EstadoDelIntento.NO_SE, evidencia = EvidenciaDelServidor.APROBADO),
            )
            queObligan.forEach { assertThat(obligaAlCierre(it)).isTrue(); meter(db, it) }
            // Y uno que ya no obliga, para ver que la rama no cuenta de más.
            val registrado = folio(EstadoDelIntento.APROBADO, registro = EstadoDelRegistro.REGISTRADO)
            assertThat(obligaAlCierre(registrado)).isFalse()
            meter(db, registrado)

            val n = queObligan.size
            assertThat(turno.contarObligaciones(VENUE, SESION)).isEqualTo(3 + n)
            assertThat(turno.intentosSinRepresentar(VENUE, SESION)).isEqualTo(2 + n)
            val pagina = turno.paginaObligaciones(VENUE, SESION, 0).map { it.ownerId }
            assertThat(pagina).containsNoDuplicates()
            assertThat(pagina).containsExactlyElementsIn(listOf("pa-blumon", "pa-nexgo") + queObligan.map { it.attemptId } +
                turno.paginaObligaciones(VENUE, SESION, 0).filter { it.owner == "PAYMENT" }.map { it.ownerId })
            assertThat(pagina).hasSize(3 + n)
        } finally { db.close() }
    }

    // ── La base, la caja y las filas ────────────────────────────────────────────────────────────────────────────────────

    private fun caja(db: AvoqadoDatabase) = task5RoomShiftRepository(db, storage, mockk<ApiService>(), VENUE, STAFF, enabled = true)

    /** La base del [archivo] (`45.json` o `47.json`) con la sesión abierta y lo que siembre [sembrar], migrada por `DatabaseModule`. */
    private fun migrada(archivo: String, turno: String = TURNO, sembrar: (SQLiteDatabase) -> Unit = {}): AvoqadoDatabase {
        crearBase(archivo) { old ->
            old.execSQL(
                "INSERT INTO local_shift_sessions (local_session_id, venue_id, opening_kind, server_shift_id, cash_drawer_session_id, " +
                    "opening_operation_id, opening_status, original_opened_at, starting_cash, opened_by_staff_id, local_status, open_slot, " +
                    "close_status, created_at, updated_at) VALUES ('$SESION', '$VENUE', 'LOCAL', '$turno', '$CAJON', '$SESION', 'CONFIRMED', " +
                    "'2026-12-01T15:00:00Z', '100.00', '$STAFF', 'OPEN', 1, 'NONE', 1000, 1000)",
            )
            sembrar(old)
        }
        val db = DatabaseModule.provideDatabase(context)
        assertThat(db.openHelper.readableDatabase.version).isEqualTo(51)
        return db
    }

    /** Una solicitud del **POS → TPV** `PROCESSING`, sin intento, de la caja abierta. */
    private fun remota(db: AvoqadoDatabase, id: String) = db.openHelper.writableDatabase.execSQL(
        "INSERT INTO remote_payment_requests (request_id, venue_id, amount_cents, tip_cents, skip_review, source_timestamp, status, " +
            "created_at, updated_at, shift_membership, local_shift_session_id, cash_drawer_session_id) VALUES ('$id', '$VENUE', 10000, 0, " +
            "0, '2026-12-01T16:00:00Z', 'PROCESSING', $CREADO, $CREADO, 'MANAGED', '$SESION', '$CAJON')",
    )

    /** Un intento heredado en `payment_attempts`, de la caja abierta. */
    private fun intento(old: SQLiteDatabase, id: String, procesador: String, estado: String, contexto: String = "{}") = old.execSQL(
        "INSERT INTO payment_attempts (attempt_id, venue_id, processor, kind, state, amount_cents, tip_cents, recording_route, " +
            "payment_context_json, created_at, updated_at, shift_membership, local_shift_session_id, cash_drawer_session_id) VALUES " +
            "('$id', '$VENUE', '$procesador', 'SALE', '$estado', 10000, 0, 'FAST', ?, $CREADO, $CREADO, 'MANAGED', '$SESION', '$CAJON')",
        arrayOf(contexto),
    )

    /** Un folio del motor de la caja abierta, con su contexto de registro completo y la tarjeta vacía. */
    private fun folio(
        estado: EstadoDelIntento, reverso: EstadoDelReverso = EstadoDelReverso.NINGUNO, registro: EstadoDelRegistro? = null,
        evidencia: EvidenciaDelServidor? = null, id: String = AttemptId.nuevo().valor, turno: String = TURNO,
    ) = IntentoEntity(
        attemptId = id, operacion = Operacion.VENTA, venueId = VENUE, importeCentavos = IMPORTE, vinculado = true,
        posId = "pos-prueba", serieBlumon = "serie-prueba", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba",
        origen = Origen.VINCULADO_AL_POS, estado = estado, reverso = reverso,
        operationNumber = if (estado == EstadoDelIntento.APROBADO) 4242L else null,
        autorizacion = if (estado == EstadoDelIntento.APROBADO) "AUT42" else null, procesoId = "p0", creadoEnMs = 1, actualizadoEnMs = 1,
        shiftMembership = "MANAGED", localShiftSessionId = SESION, cashDrawerSessionId = CAJON, serverShiftId = turno,
        contextoJson = Gson().toJson(PaymentContext.FastPayment(
            venueId = VENUE, staffId = STAFF, shiftId = turno, amount = BigDecimal(IMPORTE).movePointLeft(2),
            merchantAccountId = "cuenta-prueba", deviceSerialNumber = "serie-prueba", idempotencyKey = id,
            shiftMembership = "MANAGED", localShiftSessionId = SESION, cashDrawerSessionId = CAJON,
        )),
        creadoEnParedMs = CREADO + 1, registro = registro, servidorEvidencia = evidencia,
    )

    private suspend fun meter(db: AvoqadoDatabase, f: IntentoEntity) =
        assertThat(withContext(Dispatchers.IO) { db.libretaDao().insertar(f) }).isNotEqualTo(-1L)

    private fun servidorCon(dispatcher: Dispatcher) = MockWebServer().also {
        it.dispatcher = dispatcher
        it.arrancarEnIpv4()
        servidores += it
    }

    /** La recuperación de aprobados de producción, con el `FastPaymentRecorder` REAL contra el [servidor] simulado. */
    private fun registrador(db: AvoqadoDatabase, servidor: MockWebServer, sesion: () -> Boolean = { true }): LedgerApprovalRecovery {
        val api = Retrofit.Builder().baseUrl(servidor.baseLiteral() + "api/v1/").addConverterFactory(GsonConverterFactory.create())
            .build().create(PaymentApiService::class.java)
        val libreta = Libreta.sobre(db, db.libretaDao())
        return LedgerApprovalRecovery(db.paymentAttemptDao(), FastPaymentRecorder(api, ShiftReplayGate(db, storage)), mockk(), puedeRegistrar = sesion,
            libretaDelMotor = { libreta }, daoDelMotor = { db.libretaDao() })
    }

    /** Crea en disco la base con el esquema exportado (app/schemas/…/<archivo>) y siembra filas (como `MigracionAlMotorTest`). */
    private fun crearBase(archivo: String, sembrar: (SQLiteDatabase) -> Unit) {
        val schema = File("schemas/com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase/$archivo").let {
            if (it.exists()) it else File("app", it.path)
        }
        val definition = JSONObject(schema.readText()).getJSONObject("database")
        val file = context.getDatabasePath(AvoqadoDatabase.DATABASE_NAME)
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val entities = definition.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
            }
            old.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            old.execSQL("INSERT INTO room_master_table VALUES (42, ?)", arrayOf(definition.getString("identityHash")))
            old.version = definition.getInt("version")
            sembrar(old)
        }
    }

    private companion object {
        const val VENUE = "venue-1"
        const val STAFF = "staff-a"
        const val SESION = "s-1"
        const val TURNO = "srv-1"
        const val CAJON = "cd-1"
        const val CREADO = 2_000L
        const val TURNO_CUID = "cturnodelaprueba000000001"
        const val OTRO_TURNO = "cotroturnodelaprueba00001"

        /** $100.00: el SERVIDOR simulado lo registra. */
        const val IMPORTE = 10_000L
    }
}
