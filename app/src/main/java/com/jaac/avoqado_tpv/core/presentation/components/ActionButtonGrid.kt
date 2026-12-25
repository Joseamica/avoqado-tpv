package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors

/**
 * Reusable action button grid component
 *
 * Displays a 3-column grid of square action buttons with icon + text layout.
 * Supports disabled states for future features with optional badge overlay.
 *
 * Usage:
 * ```
 * ActionButtonGrid(
 *     buttons = listOf(
 *         ActionButton(
 *             icon = Icons.Default.CreditCard,
 *             label = "Pago rápido",
 *             onClick = { navController.navigate(NavRoute.Payment) }
 *         ),
 *         ActionButton(
 *             icon = Icons.Default.Assessment,
 *             label = "Resumen",
 *             enabled = false,
 *             badge = "Próximamente"
 *         )
 *     )
 * )
 * ```
 *
 * @param buttons List of ActionButton configurations
 * @param modifier Modifier for the grid container
 */
@Composable
fun ActionButtonGrid(
    buttons: List<ActionButton>,
    columns: Int = 2,
    modifier: Modifier = Modifier
) {
    val sizes = LocalResponsiveSizes.current

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(buttons) { button ->
            ActionButtonItem(
                icon = button.icon,
                label = button.label,
                enabled = button.enabled,
                badge = button.badge,
                subtitle = button.subtitle,
                subtitleIsWarning = button.subtitleIsWarning,
                subtitleMaxLines = button.subtitleMaxLines,
                onClick = button.onClick,
                iconSize = 32.dp, // ⭐ Crisp, standard size
                spacing = sizes.spacingSmall
            )
        }
    }
}

/**
 * Static (non-lazy) Action Button Grid
 *
 * Identical visual output to [ActionButtonGrid] but uses Column+Row
 * instead of LazyVerticalGrid. This allows embedding inside a scrollable
 * parent (e.g., Column with verticalScroll) where LazyVerticalGrid can't
 * be nested due to infinite height constraints.
 *
 * Use this for screens that need pull-to-refresh over the entire content
 * area (e.g., WelcomeScreen). For 6-8 buttons, there's zero performance
 * difference vs lazy rendering.
 *
 * @param buttons List of ActionButton configurations
 * @param columns Number of columns (default 2)
 * @param modifier Modifier for the grid container
 */
@Composable
fun StaticActionButtonGrid(
    buttons: List<ActionButton>,
    columns: Int = 2,
    modifier: Modifier = Modifier
) {
    val sizes = LocalResponsiveSizes.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        buttons.chunked(columns).forEach { rowButtons ->
            // hz:16b4e757:D5: el renglón de abajo no siempre cabe en el 1.5:1 (PAX y N86, 360 dp). Sólo esa fila puede crecer, y sus
            // tarjetas crecen juntas; las demás filas quedan como siempre.
            // hz:0e9fdf20:D11: ni un nombre de dos renglones con su motivo («Cuentas por cobrar» + «Abre la caja primero»).
            val puedeCrecer = rowButtons.any { it.subtitle != null || (!it.enabled && it.badge != null) }
            Row(
                modifier = Modifier.fillMaxWidth().then(if (puedeCrecer) Modifier.height(IntrinsicSize.Max) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                rowButtons.forEach { button ->
                    Box(modifier = Modifier.weight(1f).then(if (puedeCrecer) Modifier.fillMaxHeight() else Modifier)) {
                        // Invisible: deja el 1.5:1 como alto MÍNIMO de la fila que puede crecer.
                        if (puedeCrecer) Spacer(Modifier.fillMaxWidth().aspectRatio(1.5f))
                        ActionButtonItem(
                            icon = button.icon,
                            label = button.label,
                            enabled = button.enabled,
                            badge = button.badge,
                            subtitle = button.subtitle,
                            subtitleIsWarning = button.subtitleIsWarning,
                            subtitleMaxLines = button.subtitleMaxLines,
                            onClick = button.onClick,
                            iconSize = 32.dp,
                            spacing = sizes.spacingSmall,
                            modifier = if (puedeCrecer) Modifier.fillMaxSize() else Modifier.aspectRatio(1.5f)
                        )
                    }
                }
                repeat(columns - rowButtons.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Individual action button item
 *
 * Square/Professional POS Style:
 * - Left-aligned content
 * - Minimalist (White background, subtle border)
 * - Moderate rounding (12dp)
 * - No clutter (removed icon circle backgrounds)
 */
@Composable
private fun ActionButtonItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    badge: String?,
    subtitle: String? = null,
    subtitleIsWarning: Boolean = false,
    subtitleMaxLines: Int = 1,
    onClick: () -> Unit,
    iconSize: androidx.compose.ui.unit.Dp,
    spacing: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier.aspectRatio(1.5f) // ⭐ Wider aspect ratio (Square style tiles)
) {
    Card(
        onClick = if (enabled) onClick else { {} },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), // ⭐ Professional radius (Square is ~8-12dp)
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface, // Pure white/surface
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        ),
        border = androidx.compose.foundation.BorderStroke(
            width = 1.dp,
            color = if (enabled) MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp) // ⭐ Flat design
    ) {
        // En una tarjeta apagada la insignia es el MOTIVO («Abre la caja primero», «Plan Pro»): va abajo, bajo el nombre, porque en la
        // PAX (tarjeta de ~126 dp útiles) arriba a la derecha tapaba el ícono. Encendida, la insignia es un número y se queda arriba.
        val reason = badge.takeIf { !enabled }
        val countBadge = badge.takeIf { enabled }
        val extraLines = listOfNotNull(subtitle, reason).size
        // Column y no Box: el ícono y los textos se apilan, así nunca se enciman aunque el texto sea largo.
        Column(
            modifier = Modifier
                .fillMaxSize()
                // Con renglón de abajo el relleno es 10/14 y el ícono 28: así un renglón cabe en el 1.5:1; si no cabe, su fila crece.
                .then(
                    if (extraLines > 0) Modifier.padding(horizontal = 14.dp, vertical = if (subtitle != null) 10.dp else 12.dp)
                    else Modifier.padding(16.dp)
                ),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(if (subtitle != null) 28.dp else iconSize),
                    tint = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    }
                )
                Spacer(modifier = Modifier.weight(1f))
                if (countBadge != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = countBadge,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            val textColor = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            }
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        fontSize = 15.sp,
                        lineHeight = if (extraLines > 0) 17.25.sp else androidx.compose.ui.unit.TextUnit.Unspecified
                    ),
                    color = textColor,
                    textAlign = TextAlign.Start,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                            fontSize = 12.5.sp,
                            lineHeight = 14.4.sp
                        ),
                        color = if (subtitleIsWarning) MaterialTheme.avoqadoColors.offlineOrange else textColor.copy(alpha = if (enabled) 0.7f else 0.38f),
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                if (reason != null) {
                    // El motivo se lee completo (no al 38 % como lo apagado): es lo que dice qué hacer. Sin ícono para que
                    // «Abre la caja primero» quepa en un renglón de la PAX; si no cabe, baja a un segundo en vez de cortarse.
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                            fontSize = 12.sp,
                            lineHeight = 14.4.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }
}

// ============================================================
// PREVIEW
// ============================================================

@Preview(showBackground = true, widthDp = 1024, heightDp = 600)
@Composable
private fun ActionButtonGridPreview() {
    AvoqadoTheme {
        ActionButtonGrid(
            buttons = listOf(
                ActionButton(
                    icon = Icons.Default.CreditCard,
                    label = "Pago rápido",
                    enabled = true,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Assessment,
                    label = "Resumen",
                    enabled = false,
                    badge = "Próximamente",
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Schedule,
                    label = "Caja",
                    enabled = false,
                    badge = "Próximamente",
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Receipt,
                    label = "Pagos",
                    enabled = true,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Restaurant,
                    label = "Órdenes",
                    enabled = false,
                    badge = "Próximamente",
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.History,
                    label = "Historial",
                    enabled = false,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.BarChart,
                    label = "Reportes",
                    enabled = false,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.AutoMirrored.Filled.Help,
                    label = "Soporte",
                    enabled = true,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Settings,
                    label = "Configuración",
                    enabled = true,
                    onClick = {}
                )
            )
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Small Device")
@Composable
private fun ActionButtonGridPreviewSmall() {
    AvoqadoTheme {
        ActionButtonGrid(
            buttons = listOf(
                ActionButton(
                    icon = Icons.Default.CreditCard,
                    label = "Pago rápido",
                    enabled = true,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Assessment,
                    label = "Resumen",
                    enabled = true,
                    onClick = {}
                ),
                ActionButton(
                    icon = Icons.Default.Schedule,
                    label = "Caja",
                    enabled = false,
                    badge = "Próximamente",
                    onClick = {}
                )
            )
        )
    }
}
