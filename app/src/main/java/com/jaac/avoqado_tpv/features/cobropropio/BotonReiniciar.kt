package com.jaac.avoqado_tpv.features.cobropropio

import androidx.compose.runtime.Composable
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton

/** Bloque 2: sale en vez de «Reintentar» cuando el lector se colgó: hasta reiniciar la app, cualquier otro cobro terminaría igual. */
@Composable
internal fun BotonReiniciar(visible: Boolean, onRestart: () -> Unit) {
    if (visible) AvoqadoButton(text = TextosDelChip.REINICIAR, onClick = onRestart, fullWidth = true)
}
