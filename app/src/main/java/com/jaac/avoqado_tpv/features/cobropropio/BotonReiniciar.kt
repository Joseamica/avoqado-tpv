package com.jaac.avoqado_tpv.features.cobropropio

import androidx.compose.runtime.Composable
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState

/**
 * Lo que sólo arregla un proceso nuevo: el lector colgado, y (hito 3, entrega 4) un motor que en este proceso no se pudo preparar, porque el
 * siguiente ya arranca con quien sí puede. En ese caso el lector no está colgado: la terminal no se aparta para la tablet.
 */
internal fun ofreceReiniciar(error: PaymentState.Error): Boolean = error.showRestartButton ||
    error.message == TextosDelMotor.NO_SE_PUDO_PREPARAR || error.message == TextosDeLaDevolucion.NO_SE_PUDO_PREPARAR

/** Bloque 2: sale en vez de «Reintentar» cuando el lector se colgó: hasta reiniciar la app, cualquier otro cobro terminaría igual. */
@Composable
internal fun BotonReiniciar(visible: Boolean, onRestart: () -> Unit) {
    if (visible) AvoqadoButton(text = TextosDelChip.REINICIAR, onClick = onRestart, fullWidth = true)
}
