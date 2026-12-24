package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing

/**
 * «Nombre y personas» (`UPDATE_DETAILS`). `notes`, `customerId` y `orderType` existen en el reducer pero quedan fuera (ver
 * [com.jaac.avoqado_tpv.features.tables.data.TablesRepository.updateOrderDetails]).
 *
 * Viene con lo que se sabe de la cuenta y «Guardar» manda sólo lo que se cambió (null = no tocar): sin internet puede ser lo de antes, y
 * escribirlo otra vez regresaba el nombre viejo o dejaba la cuenta con 1 persona (hz:d5513640:D2).
 */
@Composable
fun EditDetailsSheet(
    initialName: String?,
    initialCovers: Int?,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String?, covers: Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val nombreDeAntes = initialName.orEmpty().trim()
    val personasDeAntes = initialCovers?.coerceIn(1, 200) ?: 1
    var name by remember(initialName) { mutableStateOf(nombreDeAntes) }
    var covers by remember(initialCovers) { mutableIntStateOf(personasDeAntes) }
    val guardar = {
        val nombreNuevo = name.trim().takeIf { it != nombreDeAntes }
        val personasNuevas = covers.takeIf { it != personasDeAntes }
        if (nombreNuevo == null && personasNuevas == null) onDismiss() else onConfirm(nombreNuevo, personasNuevas)
    }

    HojaDeMesas(
        titulo = "Nombre y personas",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isSaving,
        boton = {
            AvoqadoButton(text = "Guardar", onClick = guardar, loading = isSaving, fullWidth = true)
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Nombre de la cuenta") },
            placeholder = { Text("Cumpleaños de Ana") },
            singleLine = true,
            enabled = !isSaving,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(Spacing.Space4))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Personas", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            MasMenos(
                cantidad = covers,
                onCantidad = { covers = it },
                menos = "Una persona menos",
                mas = "Una persona más",
                puedeMenos = !isSaving && covers > 1,
                puedeMas = !isSaving && covers < 200,
            )
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun EditDetailsSheetPreview() {
    AvoqadoTheme {
        EditDetailsSheet(initialName = "Cumpleaños de Ana", initialCovers = 4, isSaving = false, onDismiss = {}, onConfirm = { _, _ -> })
    }
}
