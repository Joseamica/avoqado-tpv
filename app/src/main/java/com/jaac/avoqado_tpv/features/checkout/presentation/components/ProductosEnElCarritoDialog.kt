package com.jaac.avoqado_tpv.features.checkout.presentation.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.DialogProperties
import com.jaac.avoqado_tpv.core.presentation.systemui.ImmersiveSystemUiEffect
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme

/** Salir de «Cobrar» con productos en el carrito (hz:2218efb2:D2): la misma pregunta que Mesas al salir con productos sin enviar. */
@Composable
internal fun ProductosEnElCarritoDialog(cantidad: Int, onVolver: () -> Unit, onDescartar: () -> Unit) {
    AlertDialog(
        onDismissRequest = onVolver,
        // Se tira una venta: sólo se sale con el botón, nunca por un toque afuera.
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Productos en el carrito") },
        text = {
            ImmersiveSystemUiEffect()
            Text(
                if (cantidad == 1) "Tienes 1 producto en el carrito. Si sales ahora se descarta."
                else "Tienes $cantidad productos en el carrito. Si sales ahora se descartan.",
            )
        },
        confirmButton = { TextButton(onClick = onVolver) { Text("Volver al carrito") } },
        dismissButton = {
            TextButton(
                onClick = onDescartar,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Descartar y salir") }
        },
    )
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun ProductosEnElCarritoDialogPreview() {
    AvoqadoTheme { ProductosEnElCarritoDialog(cantidad = 3, onVolver = {}, onDescartar = {}) }
}
