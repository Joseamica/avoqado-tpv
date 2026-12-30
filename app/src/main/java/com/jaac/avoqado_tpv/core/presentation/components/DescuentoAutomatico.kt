package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import java.math.BigDecimal

/**
 * hz:2eb4740a:D13: «Hora feliz (20 %) −$10.00», bajo su producto (ya enviado, sin el %). Si no caben juntos, el importe baja completo al
 * siguiente renglón.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LineaDeRebaja(etiqueta: String, rebajaCents: Long, modifier: Modifier = Modifier) {
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.Space1)) {
        Text(etiqueta, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            text = "−${CurrencyFormatter.format(BigDecimal.valueOf(rebajaCents, 2))}",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * El descuento que se puso solo a [producto], con «Quitar»; quitado, en gris con «Volver a poner». Sin [onCambiar] (ya va en camino) sólo se
 * lee, y uno quitado ya no se nombra.
 */
@Composable
fun DescuentoDelRenglon(
    automatico: AutomaticoDelRenglon,
    rebajaCents: Long,
    quitado: Boolean,
    producto: String,
    onCambiar: ((quitar: Boolean) -> Unit)?,
) {
    if (quitado && onCambiar == null) return
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (quitado) {
            Text(
                text = automatico.etiqueta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            LineaDeRebaja(automatico.etiqueta, rebajaCents, Modifier.weight(1f))
        }
        if (onCambiar != null) {
            val boton = if (quitado) "Volver a poner" else "Quitar"
            TextButton(
                onClick = { onCambiar(!quitado) },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$boton ${automatico.nombre} de $producto" },
            ) { Text(boton) }
        }
    }
}
