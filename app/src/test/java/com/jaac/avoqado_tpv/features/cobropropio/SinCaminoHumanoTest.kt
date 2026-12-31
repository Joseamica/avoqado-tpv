package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.remotepayment.ObligacionPendiente
import com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver
import com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver.State.PENDING
import com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver.State.RELEASED
import com.jaac.avoqado_tpv.features.payment.data.ledger.BlumonAttemptResolver.State.UNAVAILABLE
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerServerRecovery
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptStatusResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * V19: una venta del motor (su cobro lleva [MARCA_DEL_MOTOR]) no tiene camino de una persona. El resolvedor real de la PAX no la toca
 * ni le pregunta al SERVIDOR; el «No se cobró» del aviso verde, «Por revisar», «Entendido» y el aviso general no la nombran; la caja
 * la sigue contando. La MISMA fila sin la marca (una venta del SDK) sigue exactamente como hoy.
 *
 * Room real en memoria; sólo el transporte es de mentira y contesta `NOT_RECORDED` a todo (sin cobro, sin evidencia, sin veto y sin
 * declaración). `runBlocking` y no `runTest`: la consulta al SERVIDOR lleva tope de reloj y Room corre en sus propios hilos.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SinCaminoHumanoTest {

    private lateinit var db: AvoqadoDatabase
    private lateinit var dao: PaymentAttemptDao
    private lateinit var ledger: PaymentAttemptLedger
    private lateinit var resolver: BlumonAttemptResolver
    private val api = mockk<TerminalAttemptApiService>()
    private val storage = mockk<SecureStorage>(relaxed = true)

    @Before fun abrir() {
        db = base()
        dao = db.paymentAttemptDao()
        every { storage.getVenueId() } returns VENUE
        every { storage.getStaffId() } returns "cajera"
        // Las dos afirmaciones de una persona: «no presentó tarjeta» y «revisé y no se cobró».
        every { storage.getString("permissions_cache", null) } returns
            "$VENUE|cajera\npayments:resolve-no-instrument,payments:reconcile-uncharged"
        coEvery { api.getAttemptStatus(VENUE, any()) } answers { notRecorded(secondArg()) }
        coEvery { api.resolveNoInstrument(VENUE, any(), any()) } answers { notRecorded(secondArg()) }
        ledger = PaymentAttemptLedger(dao, mockk(relaxed = true))
        resolver = BlumonAttemptResolver(ledger, LedgerServerRecovery(dao, ledger, api), api, storage)
    }

    @After fun cerrar() = db.close()

    private fun base(): AvoqadoDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()

    /** S6 sin cobro, sin evidencia, sin veto, sin vínculo y sin declaración de nadie. */
    private fun notRecorded(id: String): Response<TerminalAttemptStatusResponse> = Response.success(
        Gson().fromJson(
            """{"success":true,"attemptId":"$id","requestId":null,"attempt":{"attemptId":"$id","outcome":"NOT_RECORDED","paymentId":null,""" +
                """"processorEvidence":"NONE","paymentContradiction":false,"evidenceContradiction":false,"unattributedEvidence":false,""" +
                """"resolution":null},"request":null}""",
            TerminalAttemptStatusResponse::class.java,
        ),
    )

    /** Como lo escribirá el motor: con Gson, que no deja espacios. La venta del SDK no lleva la marca. */
    private fun contexto(motor: Boolean): String =
        Gson().toJson(if (motor) mapOf("amount" to 123.0, "cobradoPor" to "MOTOR") else mapOf("amount" to 123.0))

    /** Un Pago rápido de la PAX en duda, creado hace [hace] ms, por el que el SERVIDOR ya contestó. */
    private fun enDuda(id: String, hace: Long, motor: Boolean): PaymentAttemptEntity {
        val creada = System.currentTimeMillis() - hace
        return PaymentAttemptEntity(
            attemptId = id, venueId = VENUE, processor = PaymentAttemptEntity.PROCESSOR_BLUMON, state = PaymentAttemptEntity.STATE_INDETERMINADO,
            amountCents = 12_300, tipCents = 0, recordingRoute = "FAST", paymentContextJson = contexto(motor), lastError = "TIMEOUT",
            serverAnsweredAt = creada + 30_000, createdAt = creada, updatedAt = creada,
        )
    }

    @Test fun `a el resolver no toca una venta del motor`() = runBlocking<Unit> {
        for ((id, hace) in listOf("motor-1min" to UN_MINUTO, "motor-1dia" to UN_DIA)) {
            dao.insert(enDuda(id, hace, motor = true))
            val antes = dao.getById(id)

            assertEquals(id, UNAVAILABLE, resolver.observe(VENUE, id).first().state)
            assertEquals(id, UNAVAILABLE, resolver.current(VENUE, id).state)
            assertEquals(id, UNAVAILABLE, resolver.consult(VENUE, id).state)
            assertEquals(id, UNAVAILABLE, resolver.prepareChecked(VENUE, id).state)
            assertEquals(id, UNAVAILABLE, resolver.declare(VENUE, id).state)
            assertEquals(id, UNAVAILABLE, resolver.declareChecked(VENUE, id).state)

            assertEquals("la fila no cambia: $id", antes, dao.getById(id))
        }
        // Ni siquiera se le pregunta al SERVIDOR: lo que diga de una venta del motor lo atiende el motor, no la pantalla.
        coVerify(exactly = 0) { api.getAttemptStatus(any(), any()) }
        coVerify(exactly = 0) { api.resolveNoInstrument(any(), any(), any()) }
    }

    @Test fun `b una venta del SDK sigue como hoy`() = runBlocking<Unit> {
        for ((id, hace) in listOf("sdk-1min" to UN_MINUTO, "sdk-1dia" to UN_DIA)) {
            dao.insert(enDuda(id, hace, motor = false))
            assertEquals(id, PENDING, resolver.observe(VENUE, id).first().state)
            assertEquals(id, PENDING, resolver.current(VENUE, id).state)
            assertEquals(id, PENDING, resolver.consult(VENUE, id).state)
            assertEquals(id, PENDING, resolver.prepareChecked(VENUE, id).state)
            // «Revisé y no se cobró»: Avoqado no guardó la declaración (no la publica), así que queda sólo en la terminal.
            assertEquals(id, RELEASED, resolver.declareChecked(VENUE, id).state)
            assertEquals(id, "declarado_sin_cobro:cajera", dao.getById(id)!!.lastError)

            // «No presentó tarjeta», sobre otra igual: el SERVIDOR la acepta sin dinero ni veto y la libreta la libera.
            val otra = "$id-b"
            dao.insert(enDuda(otra, hace, motor = false))
            assertEquals(otra, RELEASED, resolver.declare(VENUE, otra).state)
            assertEquals(otra, PaymentAttemptEntity.SERVER_OPERATOR_NO_INSTRUMENT, dao.getById(otra)!!.serverOutcome)
        }
    }

    @Test fun `c el banner y Por revisar no la ofrecen`() = runBlocking<Unit> {
        for ((id, hace) in listOf("1min" to UN_MINUTO, "1dia" to UN_DIA)) {
            dao.insert(enDuda("motor-$id", hace, motor = true))
            dao.insert(enDuda("sdk-$id", hace, motor = false))
        }
        assertEquals(setOf("sdk-1min", "sdk-1dia"), ledger.observarCobrosDeclarables(VENUE).first().map { it.attemptId }.toSet())
    }

    /**
     * Las cuatro de e y g: la que un proceso muerto dejó a media venta (la cuarentena real la pone en duda), un aprobado del banco sin
     * registrar, un registro que falló y una contradicción del SERVIDOR.
     */
    private suspend fun sembrar(base: AvoqadoDatabase, motor: Boolean) {
        val filas = base.paymentAttemptDao()
        val creada = System.currentTimeMillis() - UN_MINUTO
        fun fila(id: String, estado: String) = PaymentAttemptEntity(
            attemptId = id, venueId = VENUE, processor = PaymentAttemptEntity.PROCESSOR_BLUMON, state = estado,
            amountCents = 12_300, tipCents = 0, recordingRoute = "FAST", paymentContextJson = contexto(motor),
            processToken = "proceso-muerto", createdAt = creada, updatedAt = creada,
        )
        filas.insert(fila("huerfana", PaymentAttemptEntity.STATE_AUTORIZANDO))
        filas.insert(fila("aprobada", PaymentAttemptEntity.STATE_HOST_RESPONDIO).copy(hostApproved = true))
        filas.insert(fila("sin-registro", PaymentAttemptEntity.STATE_REGISTRO_FALLIDO).copy(hostApproved = true))
        filas.insert(fila("contradicha", PaymentAttemptEntity.STATE_DESCARTADA).copy(serverVeto = PaymentAttemptEntity.VETO_PAYMENT_CONTRADICTION))
        // Un proceso nuevo: lo que dejó el muerto pasa al instante a «en duda».
        assertEquals(1, PaymentAttemptLedger(filas, mockk(relaxed = true)).cuarentenaDeHuerfanos())
        assertEquals(PaymentAttemptEntity.STATE_INDETERMINADO, filas.getById("huerfana")!!.state)
    }

    private suspend fun avisos(base: AvoqadoDatabase) = base.remotePaymentRequestDao().observePendingObligations(VENUE).first()

    @Test fun `e el aviso general no la nombra`() = runBlocking<Unit> {
        sembrar(db, motor = true)
        assertEquals(emptyList<ObligacionPendiente>(), avisos(db))

        val hoy = base()
        try {
            sembrar(hoy, motor = false)
            // Lo de hoy: las dos sin confirmar y la contradicción. La que el banco aprobó y no se registró ya no es una duda: la nombra
            // la franja «Cobro aprobado de $X por subir» (hz:15ec4b14:D11).
            assertEquals(listOf(0, 0, 1), avisos(hoy).map { it.contradiccion }.sorted())
            assertEquals(List(3) { 12_300L }, avisos(hoy).map { it.totalCentavos })
        } finally {
            hoy.close()
        }
    }

    @Test fun `f Entendido no la ofrece`() = runBlocking<Unit> {
        fun cobroQueSiPaso(id: String, motor: Boolean) = enDuda(id, UN_MINUTO, motor).copy(
            state = PaymentAttemptEntity.STATE_DESCARTADA, serverOutcome = PaymentAttemptEntity.SERVER_RECORDED,
            serverPaymentId = "pago-$id", serverAmountCents = 12_300, serverTipCents = 0,
        )
        dao.insert(cobroQueSiPaso("motor", motor = true))
        dao.insert(cobroQueSiPaso("sdk", motor = false))
        assertEquals("la del motor cumple la regla de «Entendido»", true, dao.esCobroPorReconocer("motor"))

        assertEquals(listOf("sdk"), dao.observarCobrosPorReconocer(VENUE).first().map { it.attemptId })
    }

    private suspend fun enLaCaja(base: AvoqadoDatabase) =
        base.localShiftSessionDao().ejecucionesPorResolver(VENUE, SESION).filter { it.owner == "ATTEMPT" }.map { it.ownerId }.sorted()

    @Test fun `g la Caja si la ve`() = runBlocking<Unit> {
        sembrar(db, motor = true)
        val hoy = base()
        try {
            sembrar(hoy, motor = false)
            assertEquals(listOf("aprobada", "contradicha", "huerfana", "sin-registro"), enLaCaja(hoy))
            assertEquals("la caja cuenta las del motor igual que hoy", enLaCaja(hoy), enLaCaja(db))
            assertEquals(4, db.localShiftSessionDao().intentosSinRepresentar(VENUE, SESION))
        } finally {
            hoy.close()
        }
    }

    private companion object {
        const val VENUE = "venue-1"
        const val SESION = "sesion-1"
        const val UN_MINUTO = 60_000L
        const val UN_DIA = 24 * 60 * 60_000L
    }
}
