package com.jaac.avoqado_tpv.features.reports.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachMoney
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme

/**
 * Metric Card Component
 *
 * Displays a single metric with:
 * - Large number value
 * - Icon (optional)
 * - Label
 * - Comparison badge (optional) showing % change
 *
 * Used in ReportsScreen to show key performance indicators.
 *
 * **Design Pattern:**
 * - Large emphasized value (48sp)
 * - Icon for quick visual identification
 * - Comparison badge shows trend (green = up, red = down)
 *
 * @param value Main metric value (e.g., "$1,250.50" or "145")
 * @param label Metric label (e.g., "Ventas", "Órdenes")
 * @param icon Optional icon for visual identification
 * @param comparisonText Optional comparison text (e.g., "+12.5%", "-3.2%")
 * @param comparisonTrend Trend indicator for comparison color
 * @param modifier Modifier for customization
 */
@Composable
fun MetricCard(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    comparisonText: String? = null,
    comparisonTrend: ComparisonTrend = ComparisonTrend.NEUTRAL
) {
    Card(
        modifier = modifier.height(100.dp),  // Fixed height for consistency
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Icon + Label row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }

                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }

            // Main value. Un importe nunca se corta: si no cabe, la letra se achica hasta caber.
            val estiloDelValor = MaterialTheme.typography.headlineSmall
            var tamano by remember(value) { mutableStateOf(estiloDelValor.fontSize) }
            Text(
                text = value,
                style = estiloDelValor,
                fontSize = tamano,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
                onTextLayout = { if (it.didOverflowWidth && tamano > 10.sp) tamano *= 0.9f }
            )

            // Comparison badge (if provided)
            if (comparisonText != null) {
                ComparisonBadge(
                    text = comparisonText,
                    trend = comparisonTrend,
                    modifier = Modifier.align(Alignment.Start)
                )
            } else {
                Spacer(modifier = Modifier.height(18.dp))  // Maintain height consistency
            }
        }
    }
}


// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 200, heightDp = 200)
@Composable
private fun MetricCardPreview() {
    AvoqadoTheme {
        MetricCard(
            value = "$12,450",
            label = "Ventas",
            icon = Icons.Default.AttachMoney,
            comparisonText = "+12.5%",
            comparisonTrend = ComparisonTrend.UP
        )
    }
}

@Preview(showBackground = true, widthDp = 200, heightDp = 200)
@Composable
private fun MetricCardDeclinePreview() {
    AvoqadoTheme {
        MetricCard(
            value = "85",
            label = "Órdenes",
            comparisonText = "-5.2%",
            comparisonTrend = ComparisonTrend.DOWN
        )
    }
}

@Preview(showBackground = true, widthDp = 200, heightDp = 200)
@Composable
private fun MetricCardNoComparisonPreview() {
    AvoqadoTheme {
        MetricCard(
            value = "348",
            label = "Productos",
            icon = Icons.Default.AttachMoney
        )
    }
}
