package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.DialogProperties
import com.jaac.avoqado_tpv.core.presentation.systemui.ImmersiveSystemUiEffect
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme

/**
 * «Separar por asiento» (`SPLIT_BY_SEAT`). No hay nada que elegir: el SERVIDOR agrupa lo ya enviado por `seat` (sin body, ver
 * [com.jaac.avoqado_tpv.features.tables.data.TablesRepository.splitOrderBySeat]). Por eso es una pregunta y no una hoja.
 */
@Composable
fun SplitBySeatDialog(
    isSplitting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = { if (!isSplitting) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = false), // el segundo toque sobre lo que la abre la cerraba
        modifier = modifier.sinDobleToque(),
        icon = { Icon(imageVector = Icons.AutoMirrored.Filled.CallSplit, contentDescription = null) },
        title = {
            ImmersiveSystemUiEffect()
            Text("Separar por asiento")
        },
        text = {
            Text(
                text = "Se abre una cuenta nueva por cada asiento. En ésta se queda lo del primer asiento y lo que no tiene asiento.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !isSplitting) {
                Text(if (isSplitting) "Separando…" else "Separar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSplitting) {
                Text("Volver")
            }
        },
    )
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun SplitBySeatDialogPreview() {
    AvoqadoTheme {
        SplitBySeatDialog(isSplitting = false, onDismiss = {}, onConfirm = {})
    }
}
