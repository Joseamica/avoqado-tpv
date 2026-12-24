package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.Order
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.ordering.domain.OrderStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.PaymentStatus
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.CardBrand
import com.jaac.avoqado_tpv.features.payment.domain.model.CardDetails
import com.jaac.avoqado_tpv.features.payment.domain.model.CardEntryMode
import com.jaac.avoqado_tpv.features.payment.presentation.PaymentViewModel
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.verify
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hito 3, entrega 1: una cuenta (Cobrar, Mesas, folio, venta serializada) y la propina entran al motor, y el éxito es el de SU cuenta. La pantalla
 * de verdad (`ArmadoDelMotor`) con el motor guionizado; el registro en la base y en el SERVIDOR lo prueba `RegistroDeCuentaTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CuentaConElMotorTest {

    private fun conArmado(armado: ArmadoDelMotor = ArmadoDelMotor(), prueba: ArmadoDelMotor.() -> Unit) = try {
        armado.prueba()
    } finally {
        armado.cerrar()
    }

    private val solicitudes = CopyOnWriteArrayList<SolicitudDeVenta>()

    /** El motor cobra al primer toque y el SERVIDOR registra (o se queda en [registro] hasta que la prueba lo suelte). */
    private fun ArmadoDelMotor.elMotorCobra(registro: CompletableDeferred<Unit> = CompletableDeferred(Unit)) {
        coEvery { cuentasDelServidor.getOrder(any(), any()) } answers { Result.success(cuentaConSaldo(secondArg(), "172.00")) }
        coEvery { cobro.cobrar(any(), any(), any()) } coAnswers {
            solicitudes += firstArg<SolicitudDeVenta>()
            thirdArg<(PasoDelMotor) -> Unit>()(PasoDelMotor.Autorizando) // como el de verdad: sube la duda hasta que se registra
            FinalDelMotor.Cobrado(AprobadoDelMotor(CardDetails("****", CardBrand.VISA, CardEntryMode.CONTACTLESS), "AUT123", "ref-1", 4_321))
        }
        vm.registroDelMotor = { registro.await(); RegistroDelFolio("pay-1", ArmadoDelMotor.recibo()) }
    }

    private fun ArmadoDelMotor.cobrar(entrada: PaymentViewModel.() -> Unit) {
        metodoDePago(entrada)
        vm.startPayment("100.00")
    }

    private fun ArmadoDelMotor.exito() = vm.state.value as? PaymentState.Success

    private fun ArmadoDelMotor.exitoConRecibo(): PaymentState.Success {
        esperar("el éxito con su recibo") { exito()?.receipt != null }
        return exito()!!
    }

    private fun contexto(): JsonObject = JsonParser.parseString(solicitudes.single().caja!!.contextoJson).asJsonObject

    private fun ArmadoDelMotor.nadaSalioAlBanco(mensaje: String) {
        assertEquals(mensaje, esperarError().message)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
        assertEquals(false, vm.isPaymentInProgress.value)
    }

    // ── La venta entra al motor ─────────────────────────────────────────────────────────────────────────────────────────

    @Test fun `una cuenta con propina entra al motor por el total y congela su contexto de cuenta`() = conArmado {
        assumeElMotorSeOfrece()
        elMotorCobra()
        cobrar { submitAmountConPropinaYaElegida("100.00", 1_500, orderId = ORDEN, orderNumber = "ORD-1") }
        exitoConRecibo()

        assertEquals(11_500L, solicitudes.single().importeCentavos)
        val c = contexto()
        assertEquals(ORDEN, c["orderId"].asString)
        assertEquals(0, BigDecimal("100").compareTo(c["amount"].asBigDecimal))
        assertEquals(0, BigDecimal("15").compareTo(c["tip"].asBigDecimal))
        assertEquals("FULLPAYMENT", c["splitType"].asString)
        assertEquals(solicitudes.single().id.valor, c["idempotencyKey"].asString)
    }

    @Test fun `una parte de la cuenta dividida congela sus renglones`() = conArmado {
        assumeElMotorSeOfrece()
        elMotorCobra()
        cobrar { submitAmount("100.00", orderId = ORDEN, splitType = "PERPRODUCT", paidProductIds = listOf("cm1renglon01", "cm1renglon02")) }
        exitoConRecibo()

        val c = contexto()
        assertEquals("PERPRODUCT", c["splitType"].asString)
        assertEquals(listOf("cm1renglon01", "cm1renglon02"), c["paidProductIds"].asJsonArray.map { it.asString })
    }

    @Test fun `una cuenta con dinero de tarjeta sin registrar no pide tarjeta, con el motor y con el SDK`() {
        assumeElMotorSeOfrece()
        for (dueno in DuenoDelLector.entries) conArmado(ArmadoDelMotor(dueno)) {
            coEvery { ledger.hayDineroEnJuegoDeLaVenta(ORDEN) } returns true
            coEvery { ledger.elMotorApartaLaVenta(ORDEN) } returns true
            cobrar { submitAmount("100.00", orderId = ORDEN) }
            nadaSalioAlBanco(TARJETA_REGISTRANDOSE)
            assertFalse("«Reintentar» no relee la cuenta", esperarError().canRetry)
            verify { preTrans wasNot Called }
        }
    }

    @Test fun `si no se puede leer si la cuenta tiene dinero, no se pide tarjeta`() = conArmado {
        assumeElMotorSeOfrece()
        coEvery { ledger.hayDineroEnJuegoDeLaVenta(any()) } throws IllegalStateException("base")
        cobrar { submitAmount("100.00", orderId = ORDEN) }
        nadaSalioAlBanco(TextosDelMotor.NO_SE_PUDO_PREPARAR)
        assertTrue("no saber no es apartada: se puede reintentar", esperarError().canRetry)
    }

    @Test fun `una cuenta con id local no pide tarjeta`() = conArmado {
        assumeElMotorSeOfrece()
        cobrar { submitAmount("100.00", orderId = "local_4f1c") }
        // Un final del motor: el cobro en curso lo sueltan «Reintentar» y «Cancelar», como los demás.
        assertEquals(TextosDelMotor.NO_SE_PUDO_PREPARAR, esperarError().message)
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
    }

    /** `syncOrderImmediately` se traga la falta de red y regresa el id: esto cubre sólo lo que sí lanza. Sin red, lo frena la puerta del lector. */
    @Test fun `si subir la cuenta truena no se pide tarjeta`() = conArmado {
        assumeElMotorSeOfrece()
        coEvery { copiaDeCuentas.syncOrderImmediately(any()) } throws java.io.IOException("sin conexión")
        cobrar { submitAmount("100.00", orderId = ORDEN) }
        assertTrue(esperarError().message.startsWith("Error sincronizando la cuenta"))
        coVerify(exactly = 0) { cobro.cobrar(any(), any(), any()) }
    }

    // ── El éxito es el de su cuenta ─────────────────────────────────────────────────────────────────────────────────────

    @Test fun `100 mas 15 de propina, el banco cobro 115 y la pantalla dice 115 con 15 de propina`() = conArmado {
        assumeElMotorSeOfrece()
        elMotorCobra()
        cobrar { submitAmountConPropinaYaElegida("100.00", 1_500) }
        val e = exitoConRecibo()

        assertEquals("115.00", e.amount)
        assertEquals("15.00", e.tipAmount)
        assertEquals(11_500L, solicitudes.single().importeCentavos)
    }

    @Test fun `el exito trae la cuenta, sus productos y lo que falta, y la cuenta guarda con que comercio se pago`() = conArmado {
        assumeElMotorSeOfrece()
        elMotorCobra()
        cobrar { submitAmount("100.00", orderId = ORDEN, orderNumber = "ORD-1") }
        val e = exitoConRecibo()

        assertEquals(ORDEN, e.orderId)
        assertEquals("ORD-1", e.orderNumber)
        assertEquals(listOf("Corte de cabello"), e.orderItems?.map { it.productName })
        assertEquals(BigDecimal("172.00"), e.remainingBalance)
        coVerify(exactly = 1) { copiaDeCuentas.updateOrderMerchant(ORDEN, ArmadoDelMotor.CUENTA, any()) }
    }

    @Test fun `salir mientras se registra no pierde el recibo, y ya registrado si se puede salir`() = conArmado {
        assumeElMotorSeOfrece()
        val registro = CompletableDeferred<Unit>()
        elMotorCobra(registro)
        cobrar { submitAmount("100.00", orderId = ORDEN) }
        esperar("aprobado") { exito() != null }
        vm.resetPayment()
        assertNull("sigue el éxito, sin recibo todavía", checkNotNull(exito()).receipt)
        registro.complete(Unit)

        assertEquals(ORDEN, exitoConRecibo().orderId)
        coVerify(exactly = 1) { copiaDeCuentas.updateOrderMerchant(ORDEN, ArmadoDelMotor.CUENTA, any()) }
        vm.resetPayment()
        assertEquals("ya registrado, la salida no vuelve a pintar el éxito", PaymentState.Idle, vm.state.value)
    }

    @Test fun `sin cuenta el exito no trae cuenta y no toca el comercio`() = conArmado {
        assumeElMotorSeOfrece()
        elMotorCobra()
        cobrar { submitAmount("100.00") }
        val e = exitoConRecibo()

        assertNull(e.orderId)
        assertNull(e.orderItems)
        assertEquals("100.00", e.amount)
        assertTrue(!contexto().has("orderId"))
        coVerify(exactly = 0) { copiaDeCuentas.updateOrderMerchant(any(), any(), any()) }
        coVerify(exactly = 0) { ledger.hayDineroEnJuegoDeLaVenta(any()) }
    }

    private fun cuentaConSaldo(id: String, falta: String) = Order(
        id = id, orderNumber = "ORD-1", venueId = ArmadoDelMotor.VENUE, tableId = null, tableName = null, covers = 1, waiterId = null,
        waiterName = null, status = OrderStatus.OPEN, kitchenStatus = KitchenStatus.PENDING, paymentStatus = PaymentStatus.PARTIAL,
        orderType = OrderType.DINE_IN,
        items = listOf(
            OrderItem(
                id = "cm1renglon01", orderId = id, productId = "p1", productName = "Corte de cabello", productSku = null, quantity = 1,
                unitPrice = BigDecimal("272.00"), totalPrice = BigDecimal("272.00"), notes = null, kitchenStatus = KitchenStatus.PENDING,
                createdAt = Instant.EPOCH, sentToKitchenAt = null,
            ),
        ),
        subtotal = BigDecimal("272.00"), tax = BigDecimal.ZERO, total = BigDecimal("272.00"), remainingBalance = BigDecimal(falta),
        notes = null, createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH, version = 4,
    )

    private companion object {
        const val ORDEN = "cm1orden0001"
    }
}
