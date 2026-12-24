package com.jaac.avoqado_tpv.features.payment.data.ledger

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.OrderPaymentRequest
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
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

    @Test
    fun `P1 sin poder leer la libreta el cobro se registra igual, sin ella`() = runBlocking<Unit> {
        val dao = mockk<PaymentAttemptDao>()
        coEvery { dao.getById(any()) } throws IllegalStateException("disco lleno")
        registrar(PaymentAttemptLedger(dao, mockk(relaxed = true)), "a1")
        registrar(null, "a1")

        assertThat(registrados.map { it.versionVista }).containsExactly(null, null)
    }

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

    private suspend fun registrar(con: PaymentAttemptLedger?, intento: String) {
        OrderPaymentRecorder(api, libreta = con).recordPayment(
            context = contexto(intento, "cuenta-1"),
            cardDetails = CardDetails(maskedPan = "411111******1111", cardBrand = CardBrand.VISA, entryMode = CardEntryMode.CHIP, isInternational = false),
            authorizationNumber = "123456",
            referenceNumber = "000000188231",
        )
    }
}
