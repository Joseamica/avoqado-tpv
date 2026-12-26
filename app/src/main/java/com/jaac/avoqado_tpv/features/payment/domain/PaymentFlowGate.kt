package com.jaac.avoqado_tpv.features.payment.domain

import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentFeature
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings

/**
 * Centralized decision-maker for pre-payment flow steps.
 *
 * Keeps tip/verification gating consistent across entry points.
 * La calificación NO es un paso de aquí: se pide ya pagado (founder, 25-dic-2026: docs/audit/2026-12-25-preguntas-de-calificacion).
 */
enum class PrePaymentNextStep {
    COLLECT_TIP,
    VERIFY_PRE_PAYMENT,
    SELECT_MERCHANT
}

object PaymentFlowGate {
    fun nextAfterAmount(settings: TpvSettings): PrePaymentNextStep {
        return when {
            settings.showTipScreen -> PrePaymentNextStep.COLLECT_TIP
            settings.showVerificationScreen -> PrePaymentNextStep.VERIFY_PRE_PAYMENT
            else -> PrePaymentNextStep.SELECT_MERCHANT
        }
    }

    fun nextAfterAmount(features: Set<PaymentFeature>): PrePaymentNextStep {
        return when {
            PaymentFeature.TIP_COLLECTION in features -> PrePaymentNextStep.COLLECT_TIP
            PaymentFeature.PRE_VERIFICATION in features -> PrePaymentNextStep.VERIFY_PRE_PAYMENT
            else -> PrePaymentNextStep.SELECT_MERCHANT
        }
    }

    fun nextAfterTip(settings: TpvSettings): PrePaymentNextStep {
        return if (settings.showVerificationScreen) {
            PrePaymentNextStep.VERIFY_PRE_PAYMENT
        } else {
            PrePaymentNextStep.SELECT_MERCHANT
        }
    }

    fun nextAfterTip(features: Set<PaymentFeature>): PrePaymentNextStep {
        return if (PaymentFeature.PRE_VERIFICATION in features) {
            PrePaymentNextStep.VERIFY_PRE_PAYMENT
        } else {
            PrePaymentNextStep.SELECT_MERCHANT
        }
    }
}
