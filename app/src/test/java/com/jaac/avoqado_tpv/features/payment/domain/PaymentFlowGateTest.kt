package com.jaac.avoqado_tpv.features.payment.domain

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import org.junit.Test

class PaymentFlowGateTest {

    @Test
    fun `la calificacion no es un paso antes de cobrar aunque este prendida (se pide ya pagado)`() {
        val conPropina = TpvSettings(showReviewScreen = true, showTipScreen = true)
        assertThat(PaymentFlowGate.nextAfterAmount(conPropina)).isEqualTo(PrePaymentNextStep.COLLECT_TIP)
        val sinPropina = TpvSettings(showReviewScreen = true, showTipScreen = false, showVerificationScreen = false)
        assertThat(PaymentFlowGate.nextAfterAmount(sinPropina)).isEqualTo(PrePaymentNextStep.SELECT_MERCHANT)
    }

    @Test
    fun `nextAfterAmount goes to tip when review disabled`() {
        val settings = TpvSettings(showReviewScreen = false, showTipScreen = true)
        val step = PaymentFlowGate.nextAfterAmount(settings)
        assertThat(step).isEqualTo(PrePaymentNextStep.COLLECT_TIP)
    }

    @Test
    fun `nextAfterAmount goes to verification when review and tip disabled`() {
        val settings = TpvSettings(
            showReviewScreen = false,
            showTipScreen = false,
            showVerificationScreen = true
        )
        val step = PaymentFlowGate.nextAfterAmount(settings)
        assertThat(step).isEqualTo(PrePaymentNextStep.VERIFY_PRE_PAYMENT)
    }

    @Test
    fun `nextAfterAmount goes to merchant when all optional screens disabled`() {
        val settings = TpvSettings(
            showReviewScreen = false,
            showTipScreen = false,
            showVerificationScreen = false
        )
        val step = PaymentFlowGate.nextAfterAmount(settings)
        assertThat(step).isEqualTo(PrePaymentNextStep.SELECT_MERCHANT)
    }

    @Test
    fun `nextAfterTip goes to verification when enabled`() {
        val settings = TpvSettings(showVerificationScreen = true)
        val step = PaymentFlowGate.nextAfterTip(settings)
        assertThat(step).isEqualTo(PrePaymentNextStep.VERIFY_PRE_PAYMENT)
    }

    @Test
    fun `nextAfterTip goes to merchant when verification disabled`() {
        val settings = TpvSettings(showVerificationScreen = false)
        val step = PaymentFlowGate.nextAfterTip(settings)
        assertThat(step).isEqualTo(PrePaymentNextStep.SELECT_MERCHANT)
    }
}
