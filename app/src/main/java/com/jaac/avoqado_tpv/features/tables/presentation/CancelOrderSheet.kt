package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme

/**
 * «Cancelar cuenta» (`CANCEL_ORDER`): la única acción de la cuenta que no se puede deshacer. Tocarla en ⋮ sólo abre esta hoja; cancela el
 * botón rojo. Es una hoja y no un cuadro al centro (hz:9a3fa1e1:D4): al escribir el motivo, el teclado le tapaba los dos botones.
 *
 * El motivo es opcional, como en el SERVIDOR (ver
 * [TablesRepository.cancelOrder][com.jaac.avoqado_tpv.features.tables.data.TablesRepository.cancelOrder]).
 */
@Composable
fun CancelOrderSheet(
    isCancelling: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (reason: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var motivo by remember { mutableStateOf<String?>(null) }
    var otroMotivo by remember { mutableStateOf("") }
    HojaDeMesas(
        titulo = "Cancelar cuenta",
        explicacion = if (isCancelling) "Cancelando la cuenta…" else "Se cancelan todos los productos y la cuenta se cierra sin cobrar. No se puede deshacer.",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isCancelling,
        boton = {
            AvoqadoButton(
                text = "Sí, cancelar cuenta",
                onClick = { onConfirm((if (motivo == OTRO_MOTIVO) otroMotivo.trim() else MOTIVOS_DE_CANCELAR[motivo])?.ifBlank { null }) },
                loading = isCancelling,
                fullWidth = true,
                destructive = true,
                modifier = Modifier.sinToquesDeAntes(!isCancelling),
            )
        },
    ) {
        ListaQueSeDesliza {
            item {
                Motivos(
                    titulo = "Motivo (opcional)",
                    motivos = MOTIVOS_DE_CANCELAR.keys.toList(),
                    elegido = motivo,
                    // Es opcional: el elegido se quita tocándolo otra vez.
                    onElegir = { tocado -> motivo = tocado.takeIf { it != motivo } },
                    otro = otroMotivo,
                    onOtro = { otroMotivo = it },
                    enabled = !isCancelling,
                )
            }
        }
    }
}

/** Los del POS de ANDROID (`AnularCuentaDialog`): lo que se lee y lo que se guarda, para que en los reportes sea el mismo motivo. */
private val MOTIVOS_DE_CANCELAR = mapOf(
    "Error de entrada" to "Error de entrada",
    "El producto ya no está disponible" to "El artículo ya no está disponible",
    "El cliente cambió de parecer" to "El cliente cambió de parecer",
)

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun CancelOrderSheetPreview() {
    AvoqadoTheme { CancelOrderSheet(isCancelling = false, onDismiss = {}, onConfirm = {}) }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — cancelando")
@Composable
private fun CancelOrderSheetLoadingPreview() {
    AvoqadoTheme { CancelOrderSheet(isCancelling = true, onDismiss = {}, onConfirm = {}) }
}
