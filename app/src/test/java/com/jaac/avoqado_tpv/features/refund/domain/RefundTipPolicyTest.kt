package com.jaac.avoqado_tpv.features.refund.domain

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedRefund
import com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository
import com.jaac.avoqado_tpv.features.payments.domain.models.PaginatedPayments
import com.jaac.avoqado_tpv.features.payments.domain.models.Payment
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Test

class RefundTipPolicyTest {

    @Test
    fun `PAX caps a first full refund at the sale amount when staff tip is kept`() {
        val result = resolveRefundTipSelection(
            requestedAmount = BigDecimal("120.00"),
            originalTotalAmount = BigDecimal("120.00"),
            originalTipAmount = BigDecimal("20.00"),
            alreadyRefundedAmount = BigDecimal.ZERO,
            includeTip = false,
            supportsSaleOnlyRefund = true,
        )

        assertThat(result.amount).isEqualTo(BigDecimal("100.00"))
        assertThat(result.tipRefundCents).isEqualTo(0)
    }

    @Test
    fun `PAX keeps a smaller partial amount unchanged when staff tip is kept`() {
        val result = resolveRefundTipSelection(
            requestedAmount = BigDecimal("60.00"),
            originalTotalAmount = BigDecimal("120.00"),
            originalTipAmount = BigDecimal("20.00"),
            alreadyRefundedAmount = BigDecimal.ZERO,
            includeTip = false,
            supportsSaleOnlyRefund = true,
        )

        assertThat(result.amount).isEqualTo(BigDecimal("60.00"))
        assertThat(result.tipRefundCents).isEqualTo(0)
    }

    @Test
    fun `sin la propina, lo mas que se reembolsa es la venta`() {
        fun tope(reembolsado: String, conPropina: Boolean, puedeDejarla: Boolean) = topeDelReembolso(
            originalTotalAmount = BigDecimal("120.00"),
            originalTipAmount = BigDecimal("20.00"),
            alreadyRefundedAmount = BigDecimal(reembolsado),
            includeTip = conPropina,
            canKeepTip = puedeDejarla,
        )

        assertThat(tope("0.00", conPropina = false, puedeDejarla = true)).isEqualTo(BigDecimal("100.00"))
        assertThat(tope("0.00", conPropina = true, puedeDejarla = true)).isEqualTo(BigDecimal("120.00"))
        assertThat(tope("30.00", conPropina = false, puedeDejarla = false)).isEqualTo(BigDecimal("90.00"))
        assertThat(tope("130.00", conPropina = true, puedeDejarla = false)).isEqualTo(BigDecimal.ZERO)
    }

    @Test
    fun `Nexgo always includes tip because AngelPay only supports the full refund`() {
        val result = resolveRefundTipSelection(
            requestedAmount = BigDecimal("120.00"),
            originalTotalAmount = BigDecimal("120.00"),
            originalTipAmount = BigDecimal("20.00"),
            alreadyRefundedAmount = BigDecimal.ZERO,
            includeTip = false,
            supportsSaleOnlyRefund = false,
        )

        assertThat(result.amount).isEqualTo(BigDecimal("120.00"))
        assertThat(result.tipRefundCents).isNull()
    }

    @Test
    fun `sale-only option is unavailable after a prior refund with unknown split`() {
        assertThat(
            canKeepStaffTip(
                originalTotalAmount = BigDecimal("120.00"),
                originalTipAmount = BigDecimal("20.00"),
                alreadyRefundedAmount = BigDecimal("10.00"),
                supportsSaleOnlyRefund = true,
            ),
        ).isFalse()
    }

    @Test
    fun `sale-only option is unavailable when the payment has no sale component`() {
        assertThat(
            canKeepStaffTip(
                originalTotalAmount = BigDecimal("20.00"),
                originalTipAmount = BigDecimal("20.00"),
                alreadyRefundedAmount = BigDecimal.ZERO,
                supportsSaleOnlyRefund = true,
            ),
        ).isFalse()
    }

    @Test
    fun `including tip keeps the requested amount and proportional backend default`() {
        val result = resolveRefundTipSelection(
            requestedAmount = BigDecimal("75.00"),
            originalTotalAmount = BigDecimal("120.00"),
            originalTipAmount = BigDecimal("20.00"),
            alreadyRefundedAmount = BigDecimal.ZERO,
            includeTip = true,
            supportsSaleOnlyRefund = true,
        )

        assertThat(result.amount).isEqualTo(BigDecimal("75.00"))
        assertThat(result.tipRefundCents).isNull()
    }

    // ---- hz:15ec4b14:D7: la confirmación se quedó abierta y el cobro ya no está como dice.

    private val cola = mockk<RefundQueueRepository> { coEvery { unresolvedForPayment("p1") } returns emptyList() }
    private val pagos = mockk<PaymentRepository>()

    private fun elServidorDice(reembolsado: String?, cual: String = "p1") {
        val cobro = mockk<Payment> { every { id } returns cual; every { refundedAmount } returns reembolsado?.let { BigDecimal(it) } }
        coEvery { pagos.getPaymentHistory("v1", any(), any(), any(), any(), any(), "p1") } returns Result.Success(PaginatedPayments(listOf(cobro), 1, 1, 1))
    }

    private suspend fun motivo(yaReembolsado: String = "0") = otroReembolsoDelCobro("p1", "v1", BigDecimal(yaReembolsado), cola, pagos)

    @Test
    fun `P1 si mientras tanto se registro otro reembolso de ese cobro, no se hace este`() = runTest {
        elServidorDice(reembolsado = "20")
        assertThat(motivo()).startsWith("A este cobro ya se le hizo otro reembolso. No se hizo éste")
        // El mismo que la confirmación ya había descontado, con otros decimales: adelante.
        assertThat(motivo(yaReembolsado = "20.00")).isNull()
    }

    @Test
    fun `P1 con un reembolso de esta terminal sin registrar no se hace otro, y ni se le pregunta al SERVIDOR`() = runTest {
        coEvery { cola.unresolvedForPayment("p1") } returns listOf(mockk<QueuedRefund>(relaxed = true) { every { amount } returns BigDecimal("20.00") })
        assertThat(motivo()).startsWith("Este pago ya tiene un reembolso de $20.00 hecho en la terminal")
        coVerify(exactly = 0) { pagos.getPaymentHistory(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `si el SERVIDOR no contesta, falla o es anterior, se sigue como siempre`() = runTest {
        elServidorDice(reembolsado = null)
        assertThat(motivo()).isNull()
        elServidorDice(reembolsado = "20", cual = "el ultimo")
        assertThat(motivo()).isNull()
        coEvery { pagos.getPaymentHistory(any(), any(), any(), any(), any(), any(), any()) } returns
            Result.Error(ApiException.NetworkError(IOException("sin red")))
        assertThat(motivo()).isNull()
        coEvery { pagos.getPaymentHistory(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        assertThat(motivo()).isNull()
    }
}
