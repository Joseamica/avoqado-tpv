package com.jaac.avoqado_tpv.features.payment.data.ledger

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.di.PaymentModule
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.OrderPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.data.repository.PaymentQueueRepositoryImpl
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:14c40593:D5 (H5): la versión de la cuenta que se releyó antes de pasar la tarjeta se guarda con el intento, y la lleva su registro: el
 * primero y el que se reintenta desde la cola, aunque la app se haya cerrado en medio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class VersionVistaRoomTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val libreta = libreta()
    private val registrados = mutableListOf<OrderPaymentRequest>()
    private val api = mockk<PaymentApiService>().also {
        coEvery { it.recordOrderPayment(any(), any(), capture(registrados)) } throws IOException("sin red")
    }

    /** Como la que nace al abrir otra vez la app: lo que no está en Room ya no lo sabe. */
    private fun libreta() = PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))

    @After
    fun cerrar() = db.close()

    @Test
    fun `P1 el registro lleva la versión que se vio, también al reintentarlo con la app recién abierta`() = runBlocking<Unit> {
        libreta.anotarCuentaVista("cuenta-1", 8)
        assertThat(abrir("a1", "cuenta-1")).isTrue()

        registrar(libreta, "a1")
        registrar(libreta(), "a1")

        assertThat(registrados.map { it.versionVista }).containsExactly(8, 8)
        // Lo demás del intento queda como estaba: con eso la libreta aparta la cuenta y recupera el cobro.
        val guardado = db.paymentAttemptDao().getById("a1")!!.paymentContextJson
        assertThat(guardado).contains("\"orderId\":\"cuenta-1\"")
        assertThat(Gson().fromJson(guardado, PaymentContext.OrderPayment::class.java)).isEqualTo(contexto("a1", "cuenta-1"))
    }

    @Test
    fun `P1 sólo la lleva el intento de esa cuenta, y una sola vez`() = runBlocking<Unit> {
        libreta.anotarCuentaVista("cuenta-1", 8)
        assertThat(abrir("de-otra", "cuenta-2")).isTrue()
        soltar("de-otra")
        assertThat(abrir("a1", "cuenta-1")).isTrue()
        soltar("a1")
        assertThat(abrir("a2", "cuenta-1")).isTrue()

        listOf("de-otra", "a1", "a2").forEach { registrar(libreta, it) }
        assertThat(registrados.map { it.versionVista }).containsExactly(null, 8, null).inOrder()
    }

    /** Lo que la tablet le manda cobrar a la terminal no pasó por «Cobrar» de Mesas. */
    @Test
    fun `P1 un cobro que manda la tablet no la lleva`() = runBlocking<Unit> {
        libreta.anotarCuentaVista("cuenta-1", 8)
        assertThat(abrir("a1", "cuenta-1", solicitud = "solicitud-1")).isTrue()

        registrar(libreta, "a1")
        assertThat(registrados.single().versionVista).isNull()
    }

    /** El efectivo de «Método de Pago» no abre intento: subía sin ella, y con el importe de antes el SERVIDOR no sabía que otro aparato separó. */
    @Test
    fun `P1 el efectivo de una mesa lleva la versión que se vio, en cada intento y cuando lo sube la cola`() = runTest {
        libreta.anotarCuentaVista("cuenta-1", 8)
        cobrarEnEfectivo("e1", "cuenta-1")
        libreta.anotarCuentaVista("cuenta-2", 3) // la CAJERA ya va en otra mesa
        val enVivo = registrados.size
        cobrarEnEfectivo("e1", "cuenta-1", desdeLaCola = true)

        assertThat(enVivo).isGreaterThan(1)
        assertThat(registrados.size).isGreaterThan(enVivo)
        assertThat(versiones()).containsExactly("e1", setOf(8))
    }

    @Test
    fun `P1 no la lleva el efectivo de otra cuenta, el que manda la tablet ni el siguiente`() = runTest {
        libreta.anotarCuentaVista("cuenta-1", 8)
        cobrarEnEfectivo("de-otra", "cuenta-2")
        cobrarEnEfectivo("de-la-tablet", "cuenta-1", solicitud = "solicitud-1")
        cobrarEnEfectivo("e1", "cuenta-1")
        cobrarEnEfectivo("e2", "cuenta-1")

        assertThat(versiones()).containsExactly("de-otra", setOf(null), "de-la-tablet", setOf(null), "e1", setOf(8), "e2", setOf(null))
    }

    /** «Cobrar en Efectivo» tras una tarjeta que no pasó puede ir con la misma llave: la cuenta se revisó otra vez antes de cobrarlo. */
    @Test
    fun `P1 la tarjeta lleva la de su intento, y el efectivo que le sigue la de su revisión`() = runTest {
        libreta.anotarCuentaVista("cuenta-1", 8)
        assertThat(abrir("a1", "cuenta-1")).isTrue()
        libreta.anotarCuentaVista("cuenta-1", 9)
        registrar(libreta, "a1")
        assertThat(versiones()).containsExactly("a1", setOf(8))

        registrados.clear()
        cobrarEnEfectivo("a1", "cuenta-1")
        assertThat(versiones()).containsExactly("a1", setOf(9))
    }

    /** No se sabe cuál vio: mejor ninguna que la de una revisión de antes. */
    @Test
    fun `P1 una revisión sin versión borra la que había`() = runTest {
        libreta.anotarCuentaVista("cuenta-1", 8)
        libreta.anotarCuentaVista("cuenta-1", null)
        cobrarEnEfectivo("e1", "cuenta-1")
        assertThat(versiones()).containsExactly("e1", setOf(null))
    }

    @Test
    fun `P1 sin poder leer la libreta el cobro se registra igual, sin ella`() = runBlocking<Unit> {
        val dao = mockk<PaymentAttemptDao>()
        coEvery { dao.getById(any()) } throws IllegalStateException("disco lleno")
        registrar(PaymentAttemptLedger(dao, mockk(relaxed = true)), "a1")
        registrar(null, "a1")

        assertThat(registrados.map { it.versionVista }).containsExactly(null, null)
    }

    /** El motor propio guarda su venta en `intentos`, no en la libreta: subía sin ella y el SERVIDOR no sabía que otro aparato separó en medio. */
    @Test
    fun `P1 la tarjeta que cobra el motor propio lleva la de la última revisión de su cuenta`() = runBlocking<Unit> {
        ventaDelMotor("m1")
        libreta.anotarCuentaVista("cuenta-1", 8)
        registrar(libreta, "m1")
        registrar(libreta, "m1", solicitud = "solicitud-1") // lo que manda la tablet no lo revisó esta terminal
        registrar(libreta, "sin-rastro") // no es del motor: no se le inventa
        libreta.anotarCuentaVista("cuenta-2", 3)
        registrar(libreta, "m1")

        assertThat(registrados.map { it.versionVista }).containsExactly(8, null, null, null).inOrder()
    }

    private fun ventaDelMotor(folio: String) = check(
        db.libretaDao().insertar(
            IntentoEntity(
                attemptId = folio, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 9_410, vinculado = false, posId = "376",
                serieBlumon = "serie-1", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba", origen = Origen.VINCULADO_AL_POS,
                contextoJson = Gson().toJson(contexto(folio, "cuenta-1")),
            ),
        ) > 0,
    )

    private fun contexto(intento: String, cuenta: String, solicitud: String? = null) = PaymentContext.OrderPayment(
        venueId = "venue-1", staffId = "staff-1", orderId = cuenta, amount = BigDecimal("89.10"), tip = BigDecimal("5.00"),
        merchantAccountId = "comercio-1", blumonSerialNumber = "serie-1", splitType = SplitType.FULLPAYMENT, idempotencyKey = intento,
        terminalPaymentRequestId = solicitud,
    )

    private suspend fun abrir(intento: String, cuenta: String, solicitud: String? = null) = libreta.openAttempt(
        intento, "venue-1", PaymentAttemptEntity.PROCESSOR_BLUMON, 8_910, 500, PaymentAttemptEntity.ROUTE_ORDER,
        Gson().toJson(contexto(intento, cuenta, solicitud)),
    )

    private suspend fun soltar(intento: String) = assertThat(libreta.markDiscardedBeforeCharge(intento, "prueba")).isTrue()

    /** Como sale de «Método de Pago»: guardado en su cola antes del primer intento. [desdeLaCola], como lo sube después el worker. */
    private suspend fun cobrarEnEfectivo(llave: String, cuenta: String, solicitud: String? = null, desdeLaCola: Boolean = false) {
        // Por el mismo proveedor que usa la app: así también se prueba que se la pasa.
        val registro = PaymentModule.provideRecordPaymentUseCase(
            fastPaymentRecorder = mockk(relaxed = true), orderPaymentRecorder = OrderPaymentRecorder(api, libreta = libreta),
            paymentQueueRepository = PaymentQueueRepositoryImpl(db.pendingPaymentDao()), shiftRepository = legacyShiftBoundaryFixture(),
            actionableSales = mockk(relaxed = true), conexion = ConnectionStateManager(), reloj = RelojDeLaCola(), libreta = libreta,
        )
        assertThat(registro(contexto(llave, cuenta, solicitud), CardDetails.CASH, "EFECTIVO", "CASH-$llave", desdeLaCola).isFailure).isTrue()
    }

    private fun versiones() = registrados.groupBy({ it.idempotencyKey!! }, { it.versionVista }).mapValues { it.value.toSet() }

    private suspend fun registrar(con: PaymentAttemptLedger?, intento: String, solicitud: String? = null) {
        OrderPaymentRecorder(api, libreta = con).recordPayment(
            context = contexto(intento, "cuenta-1", solicitud),
            cardDetails = CardDetails(maskedPan = "411111******1111", cardBrand = CardBrand.VISA, entryMode = CardEntryMode.CHIP, isInternational = false),
            authorizationNumber = "123456",
            referenceNumber = "000000188231",
        )
    }
}
