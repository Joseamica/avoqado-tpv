package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoInlineLoading
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableServiceCharge
import java.math.BigDecimal

/**
 * "Aplicar cargo por servicio" (Fase 3, `APPLY_SERVICE_CHARGE`) — la mayoría de
 * los cargos ya se auto-aplican por comensales (`ServiceCharge.autoApplyMinCovers`,
 * ver [AvailableServiceCharge.autoApplyDisplay]); esto es el override manual
 * (descorche, un grupo justo bajo el umbral que igual acepta el cargo…). A
 * diferencia de [DiscountPickerSheet] no hay `requiresApproval` que deshabilite
 * filas — el server rechaza duplicados con un mensaje claro (propagado por el
 * snackbar compartido), así que toda fila queda tocable mientras no haya una
 * aplicación en vuelo.
 */
@Composable
fun ServiceChargePickerSheet(
    charges: List<AvailableServiceCharge>,
    isLoading: Boolean,
    /** D2: por qué no se pudo cargar la lista (sin red, rechazo). Con la lista vacía se dice esto, no que no hay. */
    loadError: String? = null,
    isApplying: Boolean,
    onDismiss: () -> Unit,
    onSelect: (serviceChargeId: String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tocado by remember { mutableStateOf<String?>(null) }
    HojaDeMesas(titulo = "Aplicar cargo", onDismiss = onDismiss, modifier = modifier, loQueSeVe = isLoading to charges) {
        ListaDeLaHoja(
            cargando = isLoading,
            fallo = loadError.takeIf { charges.isEmpty() },
            vacio = "Esta sucursal no tiene cargos por servicio configurados.".takeIf { charges.isEmpty() },
            onRetry = onRetry,
        ) {
            ListaQueSeDesliza {
                items(charges, key = { it.id }) { charge ->
                    ServiceChargeRow(
                        charge = charge,
                        enabled = !isApplying,
                        enCamino = isApplying && charge.id == tocado,
                        onClick = {
                            tocado = charge.id
                            onSelect(charge.id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServiceChargeRow(charge: AvailableServiceCharge, enabled: Boolean, enCamino: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = MaterialTheme.colorScheme.surfaceContainer.let { CardDefaults.cardColors(containerColor = it, disabledContainerColor = it) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = charge.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                charge.autoApplyDisplay?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (enCamino) AvoqadoInlineLoading() else ServiceChargeValueBadge(text = charge.valueDisplay)
        }
    }
}

@Composable
private fun ServiceChargeValueBadge(text: String) {
    Box(
        modifier = Modifier.background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(50)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = Spacing.Space2, vertical = 2.dp),
        )
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun ServiceChargePickerSheetPreview() {
    AvoqadoTheme {
        ServiceChargePickerSheet(
            charges = listOf(
                AvailableServiceCharge(id = "sc1", name = "Propina automática", type = "PERCENTAGE", value = BigDecimal("15"), taxable = true, autoApplyMinCovers = 6),
                AvailableServiceCharge(id = "sc2", name = "Descorche", type = "FIXED_AMOUNT", value = BigDecimal("150.00"), taxable = true, autoApplyMinCovers = null),
            ),
            isLoading = false,
            isApplying = false,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — sin catálogo")
@Composable
private fun ServiceChargePickerSheetEmptyPreview() {
    AvoqadoTheme {
        ServiceChargePickerSheet(
            charges = emptyList(),
            isLoading = false,
            isApplying = false,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}
