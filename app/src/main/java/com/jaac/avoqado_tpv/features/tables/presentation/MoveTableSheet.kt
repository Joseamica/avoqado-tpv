package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.ordenDeMesas

/** Las mesas libres por área, en el orden de las pestañas de Mesas, y cada una en su orden natural; las que no tienen área van al final. */
internal fun mesasPorArea(mesas: List<DiningTable>): List<Pair<String?, List<DiningTable>>> =
    mesas.sortedWith(ORDEN_DE_AREAS).groupBy { it.areaName?.trim()?.ifBlank { null } }
        .map { (area, suyas) -> area to suyas.sortedWith(compareBy(ordenDeMesas) { it.number }) }
        .sortedBy { it.first == null }

/**
 * «Mover a otra mesa» (`MOVE_ORDER`). La mesa se elige y luego se confirma, como en el POS de ANDROID: con las mesas pegadas en una pantalla
 * de 360 dp, un toque de más se llevaba la cuenta a otra mesa (hz:9a3fa1e1:D4).
 *
 * 🔴 [unavailable] es DISTINTO de `tables.isEmpty()`: si no se pudo preguntar qué mesas están libres, nunca se dice «no hay mesas libres»
 * (el mesero lo lee como «el salón está lleno»), ni se sirve una lista vieja: «libre» caduca en minutos.
 */
@Composable
fun MoveTableSheet(
    tables: List<DiningTable>,
    isLoading: Boolean,
    isMoving: Boolean,
    unavailable: Boolean,
    onDismiss: () -> Unit,
    onSelect: (DiningTable) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var elegida by remember { mutableStateOf<String?>(null) }
    val destino = tables.firstOrNull { it.id == elegida }
    HojaDeMesas(
        titulo = "Mover a otra mesa",
        // hz:cf2c4372:D6: mientras espera al SERVIDOR (hasta 10 s) la lista sale en gris; que diga por qué.
        explicacion = if (isMoving) "Moviendo la cuenta…" else "Elige a qué mesa libre se va esta cuenta.",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isMoving,
        boton = if (tables.isEmpty()) null else {
            {
                AvoqadoButton(
                    text = destino?.let { "Mover a ${etiquetaDeMesa(it.number)}" } ?: "Elige una mesa",
                    onClick = { destino?.let(onSelect) },
                    enabled = destino != null,
                    loading = isMoving,
                    fullWidth = true,
                )
            }
        },
    ) {
        ListaDeLaHoja(
            cargando = isLoading,
            fallo = "No se pudo ver qué mesas están libres. Revisa la conexión.".takeIf { unavailable },
            vacio = "No hay mesas libres en este momento.".takeIf { tables.isEmpty() },
            onRetry = onRetry,
        ) {
            val areas = mesasPorArea(tables)
            val estado = rememberLazyGridState()
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = estado,
                modifier = Modifier.weight(1f, fill = false).desvanecidaSiSigue(estado),
                horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
                verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
            ) {
                areas.forEach { (area, mesas) ->
                    if (area != null || areas.size > 1) {
                        item(key = "area-$area", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = area ?: "Sin área",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.Space1),
                            )
                        }
                    }
                    items(mesas, key = { it.id }) { mesa ->
                        OpcionElegible(elegida = mesa.id == elegida, onClick = { elegida = mesa.id }, enabled = !isMoving) {
                            Column(
                                modifier = Modifier.heightIn(min = 60.dp).padding(Spacing.Space2),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = mesa.number,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (mesa.capacity == 1) "1 lugar" else "${mesa.capacity} lugares",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LocalContentColor.current.copy(alpha = 0.7f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun MoveTableSheetPreview() {
    AvoqadoTheme {
        MoveTableSheet(
            tables = listOf(
                DiningTable(id = "2", number = "M10", capacity = 4, areaName = "Terraza", status = "AVAILABLE"),
                DiningTable(id = "3", number = "M2", capacity = 6, areaName = "Terraza", status = "AVAILABLE"),
                DiningTable(id = "4", number = "7", capacity = 2, status = "AVAILABLE"),
            ),
            isLoading = false,
            isMoving = false,
            unavailable = false,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — no se pudo leer")
@Composable
private fun MoveTableSheetUnavailablePreview() {
    AvoqadoTheme {
        MoveTableSheet(
            tables = emptyList(),
            isLoading = false,
            isMoving = false,
            unavailable = true,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}
