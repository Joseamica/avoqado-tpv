package com.jaac.avoqado_tpv.core.remotepayment

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ANOTADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.APROBADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ENVIADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SALIO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE_COBRO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.RECHAZADO
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EvidenciaDelServidor
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.realtime.events.SocketEvent
import com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio
import com.jaac.avoqado_tpv.features.cobropropio.MotorDelProceso
import com.jaac.avoqado_tpv.features.cobropropio.laSolicitudSigueViva
import com.jaac.avoqado_tpv.features.payment.data.ledger.MarcaDelBuild
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.ledger.PilaDePantallas
import com.jaac.avoqado_tpv.features.payment.data.ledger.TareaDeLaApp
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalRequestStatusResponse
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hito 3, POS → TPV (Tasks 1 a 3 y 5): la venta del motor vive sólo en `intentos`, así que cada pregunta que la terminal contesta de un cobro de la
 * tablet (¿sigue viva?, ¿se puede cancelar?, ¿se puede decir «no se cobró»?, ¿detiene la Caja?) también la mira ahí. Sin eso, un aprobado del
 * motor salía «no se cobró». Room real y la bandeja cableada como en Hilt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class BandejaConElMotorRoomTest {
    private lateinit var db: AvoqadoDatabase
    private lateinit var bandeja: RemotePaymentInbox
    private lateinit var coordinador: RemotePaymentCoordinator
    private val dao get() = db.remotePaymentRequestDao()

    /** La solicitud que el motor cobra ahora en este proceso (`MotorDelProceso.trabajaEnLaSolicitud`). */
    private var trabajaEn: String? = null

    /** Lo que contesta el motor cuando se le pide el corte de esa solicitud; el corte de verdad deja la fila en `NO_SALIO`. */
    private var alCortar: () -> ResultadoDelCorte = { error("nadie debía cortar") }

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        nuevoProceso()
    }

    @After fun cerrar() = db.close()

    /** Otra vez la app: nada en memoria, la misma base. */
    private fun nuevoProceso() {
        trabajaEn = null
        val libreta = PaymentAttemptLedger(
            db.paymentAttemptDao(), mockk(relaxed = true), PilaDePantallas { listOf(TareaDeLaApp(pantallas = 1, arribaLaPrincipal = true)) },
        ).apply { marcaDelBuild = MarcaDelBuild(procesador = "BLUMON", sdkAngelPayCompilado = false, respaldoAppAAppCompilado = false) }
        val motor = mockk<MotorDelProceso> {
            every { trabajaEnLaSolicitud(any()) } answers { firstArg<String>() == trabajaEn }
            coEvery { cortarLaSolicitud(any()) } answers { if (firstArg<String>() == trabajaEn) alCortar() else null }
        }
        bandeja = RemotePaymentInbox(dao, legacyShiftBoundaryFixture(), libreta, PaymentStateHolder()).apply { motorDelProceso = dagger.Lazy { motor } }
        coordinador = RemotePaymentCoordinator(bandeja)
    }

    private class Caso(
        val estado: EstadoDelIntento, val registro: EstadoDelRegistro? = null, val evidencia: EvidenciaDelServidor? = null,
        val bloquea: Boolean, val vivo: Boolean = false, val impideConciliar: Boolean = false,
        /** Con la solicitud abierta y sin otro dueño del dinero, la propia solicitud es lo que la Caja espera. */
        val laCajaEsperaLaSolicitud: Boolean = false,
    ) {
        override fun toString() = "$estado/$registro/$evidencia"
    }

    private val casos = listOf(
        Caso(ANOTADO, bloquea = true, vivo = true, impideConciliar = true),
        Caso(ENVIADO, bloquea = true, vivo = true, impideConciliar = true),
        Caso(APROBADO, EstadoDelRegistro.PENDIENTE, bloquea = true, impideConciliar = true),
        Caso(APROBADO, EstadoDelRegistro.REGISTRADO, bloquea = true, impideConciliar = true),
        Caso(NO_SE, bloquea = true),
        Caso(NO_SE, EstadoDelRegistro.PENDIENTE, EvidenciaDelServidor.APROBADO, bloquea = true, impideConciliar = true),
        Caso(NO_SE, EstadoDelRegistro.REGISTRADO, EvidenciaDelServidor.APROBADO, bloquea = true, impideConciliar = true),
        Caso(RECHAZADO, bloquea = false, laCajaEsperaLaSolicitud = true),
        Caso(NO_SALIO, bloquea = false, laCajaEsperaLaSolicitud = true),
        Caso(NO_SE_COBRO, bloquea = false, laCajaEsperaLaSolicitud = true),
    )

    @Test fun `la tabla de lo que impide cada estado del motor`() = runTest {
        casos.forEachIndexed { n, caso ->
            val req = "req-$n"
            llegaYSeReclama(req)
            folio(req, caso.estado, caso.registro, caso.evidencia)

            assertWithMessage("$caso: cuenta como intento de la solicitud").that(dao.contarIntentosDeSolicitud(req)).isEqualTo(1)
            assertWithMessage("$caso: impide decir «no se cobró»").that(dao.contarIntentosBloqueadores(req) > 0).isEqualTo(caso.bloquea)
            assertWithMessage("$caso: puede seguir vivo").that(db.paymentAttemptDao().intentosQuePuedenSeguirVivos(req, "p") > 0).isEqualTo(caso.vivo)
            // Lo ya registrado también se pregunta: su solicitud sólo falta de cerrarse con su cobro. Un «no» del servidor nunca la cierra.
            assertWithMessage("$caso: se le pregunta al servidor").that(dao.candidatasHuerfanas(VENUE).any { it.requestId == req })
                .isEqualTo(!caso.impideConciliar || caso.registro == EstadoDelRegistro.REGISTRADO)
            assertWithMessage("$caso: el servidor cierra la solicitud")
                .that(dao.conciliarHuerfanaConElServidorConResultado(req, VENUE, """{"requestId":"$req","status":"failed"}""", 9L))
                .isEqualTo(if (caso.impideConciliar) 0 else 1)
        }
    }

    /**
     * Igual que con el SDK: el aviso «Quedó un cobro sin confirmar» y el botón «No se cobró» (el del aviso y el de Pagos › «Por revisar») son de
     * solicitudes sin NINGÚN intento. Un rechazo del banco no es una duda, y de un aprobado sin registrar nadie puede afirmar que no se cobró.
     */
    @Test fun `una solicitud con folio del motor no sale en el aviso de pendientes ni se ofrece decir que no se cobro`() = runTest {
        llegaYSeReclama("req-sola")
        casos.forEachIndexed { n, caso ->
            llegaYSeReclama("req-$n")
            folio("req-$n", caso.estado, caso.registro, caso.evidencia)
        }

        assertThat(dao.observePendingObligationsCount(VENUE)).isEqualTo(1)
        assertThat(dao.observePendingObligations(VENUE).first()).hasSize(1)
        assertThat(db.paymentAttemptDao().observarCobrosDeclarables(VENUE, "p", 50).first().map { it.requestId }).containsExactly("req-sola")
    }

    @Test fun `la caja espera el folio del motor o la solicitud, nunca los dos`() = runTest {
        casos.forEachIndexed { n, caso ->
            val req = "req-$n"
            llegaYSeReclama(req)
            folio(req, caso.estado, caso.registro, caso.evidencia)
            assertWithMessage("$caso").that(obligaciones().filter { it == "REMOTE" to req }.size).isEqualTo(if (caso.laCajaEsperaLaSolicitud) 1 else 0)
        }
    }

    @Test fun `cerrar Caja con un cobro de la tablet aprobado sin registrar cuenta 1 obligacion`() = runTest {
        llegaYSeReclama("req-1")
        val folio = folio("req-1", APROBADO, EstadoDelRegistro.PENDIENTE)

        assertThat(obligaciones()).containsExactly("MOTOR" to folio)
    }

    // ───────────── «¿sigue viva?» ─────────────

    @Test fun `la sonda a los 60 s con la tarjeta en el lector o en el banco contesta viva`() = runTest {
        for (estado in listOf(ANOTADO, ENVIADO)) {
            val req = "req-$estado"
            llegaYSeReclama(req)
            trabajaEn = req
            folio(req, estado)

            val sonda = coordinador.probeSocketPaymentRequest(req, VENUE)
            assertWithMessage("$estado").that(sonda.disposition).isEqualTo(RemotePaymentProbeDisposition.ACTIVE)
            assertWithMessage("$estado").that(sonda.executionAlive).isTrue()
            assertWithMessage("$estado").that(sonda.closedForExecution).isFalse()
        }
    }

    /** Entre el toque de «Tarjeta» y anotar, o con la pantalla ya fuera: lo que dice «viva» es el motor, no la pantalla. */
    @Test fun `mientras el motor trabaja en ella sigue viva aunque nadie tenga la pantalla`() = runTest {
        llegaYSeReclama("req-1")
        folio("req-1", RECHAZADO)
        coordinador.soltarPropiedad("req-1")
        trabajaEn = "req-1"

        val sonda = coordinador.probeSocketPaymentRequest("req-1", VENUE)
        assertThat(sonda.disposition).isEqualTo(RemotePaymentProbeDisposition.ACTIVE)
        assertThat(sonda.executionAlive).isTrue()
    }

    @Test fun `con el rechazo y Reintentar en pantalla sigue siendo de la terminal`() = runTest {
        llegaYSeReclama("req-1")
        folio("req-1", RECHAZADO)

        val sonda = coordinador.probeSocketPaymentRequest("req-1", VENUE)
        assertThat(sonda.disposition).isEqualTo(RemotePaymentProbeDisposition.ACTIVE)
        assertThat(sonda.executionAlive).isTrue()
    }

    // ───────────── «no se cobró» ─────────────

    /** La app murió con el cobro en el banco; al volver, y hasta que el motor cierre su folio, ni la sonda ni el cancel inventan un «no». */
    @Test fun `con la app muerta y el folio en el banco no se escribe que no se cobro`() = runTest {
        for (estado in listOf(ENVIADO, NO_SE, APROBADO)) {
            val req = "req-$estado"
            llegaYSeReclama(req)
            folio(req, estado, EstadoDelRegistro.PENDIENTE.takeIf { estado == APROBADO })
            nuevoProceso()

            assertWithMessage("$estado").that(coordinador.probeSocketPaymentRequest(req, VENUE).disposition).isEqualTo(RemotePaymentProbeDisposition.ACTIVE)
            assertWithMessage("$estado").that(coordinador.cancelSocketPaymentRequest(req).disposition).isEqualTo(RemotePaymentCancelDisposition.ACTIVE)
            assertWithMessage("$estado").that(bandeja.persistResult(req, negativo(req))).isNull()
            assertWithMessage("$estado").that(dao.getById(req)!!.status).isEqualTo(RemotePaymentRequestEntity.STATUS_PROCESSING)
        }
    }

    @Test fun `un aprobado del motor no se cancela desde la tablet aunque la pantalla siga abierta`() = runTest {
        llegaYSeReclama("req-1")
        folio("req-1", RECHAZADO)
        folio("req-1", APROBADO, EstadoDelRegistro.PENDIENTE)

        assertThat(coordinador.cancelSocketPaymentRequest("req-1").disposition).isEqualTo(RemotePaymentCancelDisposition.ACTIVE)
        assertThat(bandeja.persistResult("req-1", negativo("req-1"))).isNull()
    }

    @Test fun `un rechazo del motor sale con PROCESSOR_DECLINED y un no salio con PRE_AUTHORIZATION`() = runTest {
        for ((estado, evidencia, status) in listOf(
            Triple(RECHAZADO, "PROCESSOR_DECLINED", "failed"), Triple(NO_SALIO, "PRE_AUTHORIZATION", "cancelled"),
            Triple(NO_SE_COBRO, "PRE_AUTHORIZATION", "cancelled"),
        )) {
            val req = "req-$estado"
            llegaYSeReclama(req)
            folio(req, estado)

            val escrito = JSONObject(bandeja.persistResult(req, negativo(req))!!)
            assertWithMessage("$estado").that(escrito.getString("outcomeEvidence")).isEqualTo(evidencia)
            assertWithMessage("$estado").that(escrito.getString("status")).isEqualTo(status)
        }
    }

    /** La evidencia es la del ÚLTIMO folio: un «no salió» después de un rechazo ya no es un rechazo del banco. */
    @Test fun `manda el ultimo folio de la solicitud`() = runTest {
        llegaYSeReclama("req-1")
        folio("req-1", RECHAZADO)
        folio("req-1", NO_SALIO)

        assertThat(JSONObject(bandeja.persistResult("req-1", negativo("req-1"))!!).getString("outcomeEvidence")).isEqualTo("PRE_AUTHORIZATION")
    }

    /** Un folio de otra solicitud, o una cancelación del motor, no dicen nada de ésta. */
    @Test fun `el folio de otra solicitud no cuenta`() = runTest {
        llegaYSeReclama("req-1")
        folio("req-10", APROBADO, EstadoDelRegistro.PENDIENTE)
        folio(null, ENVIADO)
        db.libretaDao().insertar(intento("req-1", ENVIADO).copy(operacion = Operacion.CANCELACION))

        assertThat(dao.contarIntentosDeSolicitud("req-1")).isEqualTo(0)
        assertThat(coordinador.cancelSocketPaymentRequest("req-1").disposition).isEqualTo(RemotePaymentCancelDisposition.ACCEPTED)
    }

    // ───────────── cancelar desde la tablet (Task 2) ─────────────

    @Test fun `cancelar con el lector abierto corta el motor y acepta`() = runTest {
        llegaYSeReclama("req-1")
        trabajaEn = "req-1"
        val folio = folio("req-1", ANOTADO)
        alCortar = {
            db.openHelper.writableDatabase.execSQL("UPDATE intentos SET estado = 'NO_SALIO' WHERE attemptId = '$folio'")
            ResultadoDelCorte.CORTADO
        }

        val cancel = coordinador.cancelSocketPaymentRequest("req-1")
        assertThat(cancel.disposition).isEqualTo(RemotePaymentCancelDisposition.ACCEPTED)
        assertThat(JSONObject(cancel.finalResultJson!!).getString("outcomeEvidence")).isEqualTo("PRE_AUTHORIZATION")
        assertThat(dao.getById("req-1")!!.cancelAcceptedAt).isNotNull()
    }

    @Test fun `cancelar con la tarjeta en el banco o sin respuesta del corte sigue activo y no escribe nada`() = runTest {
        for (corte in listOf(ResultadoDelCorte.YA_SALIO, ResultadoDelCorte.SIN_CONFIRMAR)) {
            val req = "req-$corte"
            llegaYSeReclama(req)
            trabajaEn = req
            alCortar = { corte }
            val antes = dao.getById(req)

            val cancel = coordinador.cancelSocketPaymentRequest(req)
            assertWithMessage("$corte").that(cancel.disposition).isEqualTo(RemotePaymentCancelDisposition.ACTIVE)
            assertWithMessage("$corte").that(cancel.executionAlive).isTrue()
            assertWithMessage("$corte").that(dao.getById(req)).isEqualTo(antes)
        }
    }

    /** Esperando «Tarjeta», la propina o «Reintentar» el motor no tiene nada que cortar: se acepta al momento, como con el SDK. */
    @Test fun `cancelar sin venta viva en el motor se acepta al momento`() = runTest {
        llegaYSeReclama("req-1")
        assertThat(coordinador.cancelSocketPaymentRequest("req-1").disposition).isEqualTo(RemotePaymentCancelDisposition.ACCEPTED)

        llegaYSeReclama("req-2")
        folio("req-2", RECHAZADO)
        assertThat(coordinador.cancelSocketPaymentRequest("req-2").disposition).isEqualTo(RemotePaymentCancelDisposition.ACCEPTED)
    }

    // ───────────── la cerca al anotar (Task 3) ─────────────

    @Test fun `una solicitud cerrada por cualquiera de sus columnas no anota otra venta`() = runTest {
        for (columna in listOf("cancel_accepted_at", "final_emitted_at", "execution_closed_at", "execution_started_at")) {
            val req = "req-$columna"
            llegaYSeReclama(req)
            assertWithMessage("$columna: abierta").that(laSolicitudSigueViva(db, intento(req, ANOTADO))).isTrue()
            db.openHelper.writableDatabase.execSQL("UPDATE remote_payment_requests SET $columna = 5 WHERE request_id = '$req'")
            assertWithMessage(columna).that(laSolicitudSigueViva(db, intento(req, ANOTADO))).isFalse()
        }
        llegaYSeReclama("req-resuelta")
        assertThat(bandeja.persistResult("req-resuelta", negativo("req-resuelta"))).isNotNull()
        assertThat(laSolicitudSigueViva(db, intento("req-resuelta", ANOTADO))).isFalse()
        assertWithMessage("una que la bandeja no tiene").that(laSolicitudSigueViva(db, intento("req-nadie", ANOTADO))).isFalse()
        assertWithMessage("una venta de la terminal").that(laSolicitudSigueViva(db, intento(null, ANOTADO))).isTrue()
    }

    @Test fun `el segundo intento tras un rechazo se anota y con otro folio vivo, cobrado o en duda no`() = runTest {
        casos.forEachIndexed { n, caso ->
            val req = "req-$n"
            llegaYSeReclama(req)
            folio(req, caso.estado, caso.registro, caso.evidencia)
            assertWithMessage("$caso").that(laSolicitudSigueViva(db, intento(req, ANOTADO))).isEqualTo(!caso.bloquea)
        }
        llegaYSeReclama("req-propia")
        val propia = intento("req-propia", ANOTADO).also { db.libretaDao().insertar(it) }
        assertWithMessage("no se estorba a sí misma").that(laSolicitudSigueViva(db, propia)).isTrue()
    }

    // ───────────── el cobro cierra la solicitud (Task 5) ─────────────

    /** Lo registró la pasada tras reiniciar, o lo avisó el SERVIDOR: la solicitud queda cobrada, con su tarjeta, sin pasar por la pantalla. */
    @Test fun `el cobro registrado cierra la solicitud con la marca y los ultimos 4`() = runTest {
        llegaYSeReclama("req-1")
        val folio = folio("req-1", APROBADO, EstadoDelRegistro.REGISTRADO)

        val escrito = JSONObject(bandeja.cerrarConCobro("req-1", folio, "pay-1", "https://r/1", "k-1")!!)
        assertThat(escrito.getString("status")).isEqualTo("success")
        assertThat(escrito.getString("paymentId")).isEqualTo("pay-1")
        assertThat(escrito.getJSONObject("cardDetails").getString("brand")).isEqualTo("VISA")
        assertThat(escrito.getJSONObject("cardDetails").getString("lastFour")).isEqualTo("4242")
        assertThat(escrito.getJSONObject("receipt").getString("receiptUrl")).isEqualTo("https://r/1")
        assertThat(dao.getById("req-1")!!.status).isEqualTo(RemotePaymentRequestEntity.STATUS_RESOLVED)

        // La pantalla llega después con el suyo: sale el que ya quedó.
        assertThat(bandeja.persistResult("req-1", """{"requestId":"req-1","status":"success","paymentId":"pay-1"}""")).isEqualTo(escrito.toString())
        assertWithMessage("el folio de otra solicitud no la cierra").that(bandeja.cerrarConCobro("req-1", AttemptId.nuevo().valor, "pay-2")).isNull()
    }

    @Test fun `el success gana a una cancelacion guardada`() = runTest {
        llegaYSeReclama("req-1")
        assertThat(coordinador.cancelSocketPaymentRequest("req-1").disposition).isEqualTo(RemotePaymentCancelDisposition.ACCEPTED)
        val folio = folio("req-1", APROBADO, EstadoDelRegistro.REGISTRADO)

        assertThat(JSONObject(bandeja.cerrarConCobro("req-1", folio, "pay-1")!!).getString("status")).isEqualTo("success")
        assertThat(JSONObject(dao.getById("req-1")!!.finalResultJson!!).getString("status")).isEqualTo("success")
    }

    /** La terminal vuelve y pregunta por lo que dejó en duda. Como contesta el SERVIDOR: con un cobro registrado `resuelta` es `false`, porque consta dinero. */
    private suspend fun preguntarAlServidor(
        req: String, status: String, paymentId: String?, seGuarda: Boolean = true, enLaPasada: Boolean = false,
    ): BandejaServerRecovery.Resultado {
        val api = mockk<TerminalAttemptApiService>()
        coEvery { api.getRequestStatus(VENUE, req) } returns retrofit2.Response.success(TerminalRequestStatusResponse(
            success = true, requestId = req, resuelta = status != "COMPLETED",
            request = com.google.gson.JsonObject().apply { addProperty("status", status); addProperty("paymentId", paymentId) },
        ))
        val libreta = Libreta.sobre(db, db.libretaDao())
        return BandejaServerRecovery(dao, api).apply {
            this.bandeja = dagger.Lazy { this@BandejaConElMotorRoomTest.bandeja }
            evidenciaEnElFolio = dagger.Lazy { EvidenciaEnElFolio(mockk(relaxed = true), { libreta }, { if (seGuarda) db.libretaDao() else error("sin espacio") }) }
        }.conciliar(VENUE, 9L, soloLaSolicitud = req.takeUnless { enLaPasada })
    }

    /** La app murió (o la base falló) entre guardar el registro y cerrar su solicitud: la pasada de siempre la cierra con su cobro. */
    @Test fun `un cobro ya registrado con su solicitud abierta se cierra en la siguiente pasada`() = runTest {
        for ((estado, evidencia) in listOf(APROBADO to null, NO_SE to EvidenciaDelServidor.APROBADO)) {
            val req = "req-$estado"
            llegaYSeReclama(req)
            folio(req, estado, EstadoDelRegistro.REGISTRADO, evidencia)

            assertWithMessage("$estado").that(preguntarAlServidor(req, "COMPLETED", "cm1pago0001", enLaPasada = true).conciliadas).isEqualTo(1)
            assertWithMessage("$estado").that(JSONObject(dao.getById(req)!!.finalResultJson!!).getString("status")).isEqualTo("success")
        }
    }

    @Test fun `la terminal vuelve y el SERVIDOR ya registro, se cierran la solicitud y el folio`() = runTest {
        llegaYSeReclama("req-1")
        val folio = folio("req-1", NO_SE)

        assertThat(preguntarAlServidor("req-1", "COMPLETED", "cm1pago0001").conciliadas).isEqualTo(1)
        assertThat(JSONObject(dao.getById("req-1")!!.finalResultJson!!).getString("paymentId")).isEqualTo("cm1pago0001")
        val fila = db.libretaDao().buscar(folio)!!
        assertThat(fila.servidorEvidencia).isEqualTo(EvidenciaDelServidor.APROBADO)
        assertThat(fila.registro).isEqualTo(EstadoDelRegistro.REGISTRADO)
        assertThat(fila.servidorPagoId).isEqualTo("cm1pago0001")
        assertWithMessage("nada estorba en Caja").that(obligaciones()).isEmpty()
    }

    /** Cerrarla sin haber guardado su pago dejaría el folio en duda y sin nadie que vuelva a preguntar por él. */
    @Test fun `si el pago no se pudo guardar en el folio la solicitud no se cierra y se vuelve a preguntar`() = runTest {
        llegaYSeReclama("req-1")
        val folio = folio("req-1", NO_SE)

        assertThat(preguntarAlServidor("req-1", "COMPLETED", "cm1pago0001", seGuarda = false).conciliadas).isEqualTo(0)
        assertThat(dao.getById("req-1")!!.status).isEqualTo(RemotePaymentRequestEntity.STATUS_PROCESSING)

        assertThat(preguntarAlServidor("req-1", "COMPLETED", "cm1pago0001").conciliadas).isEqualTo(1)
        assertThat(db.libretaDao().buscar(folio)!!.servidorPagoId).isEqualTo("cm1pago0001")
    }

    @Test fun `la terminal vuelve y el SERVIDOR dijo que no se cobro, se cierra y la duda no estorba en Caja`() = runTest {
        llegaYSeReclama("req-1")
        val folio = folio("req-1", NO_SE)

        assertThat(preguntarAlServidor("req-1", "FAILED", null).conciliadas).isEqualTo(1)
        assertThat(JSONObject(dao.getById("req-1")!!.finalResultJson!!).getString("status")).isEqualTo("failed")
        assertThat(db.libretaDao().buscar(folio)!!.servidorEvidencia).isNull()
        assertThat(obligaciones()).isEmpty()
    }

    @Test fun `un no cobrado del SERVIDOR no cierra un aprobado sin registrar`() = runTest {
        llegaYSeReclama("req-1")
        folio("req-1", APROBADO, EstadoDelRegistro.PENDIENTE)

        assertThat(preguntarAlServidor("req-1", "FAILED", null).conciliadas).isEqualTo(0)
        assertThat(dao.getById("req-1")!!.status).isEqualTo(RemotePaymentRequestEntity.STATUS_PROCESSING)
    }

    /** El reverso se confirmó aquí y el SERVIDOR registró el cobro: manda el SERVIDOR en la solicitud, y al folio cerrado no se le cuelga un pago. */
    @Test fun `con todos los folios en negativo la solicitud se cierra con el cobro y el folio no cambia`() = runTest {
        llegaYSeReclama("req-1")
        val folio = folio("req-1", NO_SE_COBRO)

        assertThat(preguntarAlServidor("req-1", "COMPLETED", "cm1pago0001").conciliadas).isEqualTo(1)
        assertThat(db.libretaDao().buscar(folio)!!.servidorPagoId).isNull()
    }

    @Test fun `sin venta del motor un COMPLETED se queda como hoy`() = runTest {
        llegaYSeReclama("req-1")

        assertThat(preguntarAlServidor("req-1", "COMPLETED", "cm1pago0001").conciliadas).isEqualTo(0)
        assertThat(dao.getById("req-1")!!.status).isEqualTo(RemotePaymentRequestEntity.STATUS_PROCESSING)
    }

    // ───────────── apoyo ─────────────

    private suspend fun llegaYSeReclama(req: String) {
        bandeja.receive(SocketEvent.TerminalPaymentRequest(
            requestId = req, amountCents = 21500, tipCents = 0, rating = 5, skipReview = true, orderId = null,
            processedByStaffId = "staff-1", senderDeviceName = "POS", venueId = VENUE, timestamp = "2026-12-23T15:25:11Z",
        ))
        assertThat(coordinador.prepareSocketPaymentRequest(req, { true }, { VENUE })).isEqualTo(RemotePaymentAdmission.READY)
    }

    private suspend fun obligaciones() = db.localShiftSessionDao().paginaObligaciones(VENUE, "s1", 0).map { it.owner to it.ownerId }

    private fun negativo(req: String) = """{"requestId":"$req","status":"cancelled"}"""

    private fun folio(req: String?, estado: EstadoDelIntento, registro: EstadoDelRegistro? = null, evidencia: EvidenciaDelServidor? = null): String =
        intento(req, estado).copy(
            registro = registro, servidorEvidencia = evidencia,
            // Un aprobado siempre trae su operación del banco: sin ella la libreta no lee la fila.
            operationNumber = 1_234L.takeIf { estado == APROBADO },
        ).also { db.libretaDao().insertar(it) }.attemptId

    private fun intento(req: String?, estado: EstadoDelIntento) = IntentoEntity(
        attemptId = AttemptId.nuevo().valor, operacion = Operacion.VENTA, venueId = VENUE, importeCentavos = 21_500L, vinculado = req != null,
        posId = "376", serieBlumon = "serie-prueba", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba", origen = Origen.VINCULADO_AL_POS,
        estado = estado, shiftMembership = "NO_SHIFT_SYSTEM", creadoEnParedMs = 1L, marca = Marca.VISA, ultimos4 = "4242",
        contextoJson = """{"venueId":"$VENUE",${if (req == null) "" else "\"terminalPaymentRequestId\":\"$req\","}"amount":215.00}""",
    )

    private companion object {
        const val VENUE = "venue-1"
    }
}
