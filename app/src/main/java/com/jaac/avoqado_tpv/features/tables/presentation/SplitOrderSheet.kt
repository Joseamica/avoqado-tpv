package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import java.math.BigDecimal

/** «3 productos»: las piezas, no los renglones («2× Café» son dos). */
internal fun contarProductos(items: List<OrderDetailItem>): String =
    items.sumOf { it.quantity }.let { if (it == 1) "1 producto" else "$it productos" }

/** Lo que pagan en total los [items]; lo regalado, nada. */
internal fun sumaDe(items: List<OrderDetailItem>): BigDecimal =
    items.fold(BigDecimal.ZERO) { suma, item -> if (item.isCortesia) suma else suma + item.total }

/**
 * «Separar cuenta» (`SPLIT_ORDER`): los productos ya enviados que se van a una cuenta nueva. Sin lo que ya se cobró: no se puede separar.
 * Todo-o-nada es garantía del SERVIDOR (ver
 * [TablesRepository.splitOrder][com.jaac.avoqado_tpv.features.tables.data.TablesRepository.splitOrder]): aquí sólo se manda la selección.
 */
@Composable
fun SplitOrderSheet(
    check: OrderDetail?,
    isSplitting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var elegidos by remember(check?.id) { mutableStateOf(emptySet<String>()) }
    val productos = check?.items.orEmpty().filter { it.id !in check?.paidItemIds.orEmpty() }
    val seVan = productos.filter { it.id in elegidos }
    HojaDeMesas(
        titulo = "Separar cuenta",
        explicacion = if (isSplitting) "Separando la cuenta…" else "Elige qué productos se van a una cuenta nueva, en esta misma mesa.",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isSplitting,
        boton = {
            AvoqadoButton(
                text = when {
                    seVan.isEmpty() -> "Elige qué productos"
                    seVan.size == productos.size -> "Deja al menos uno en esta cuenta"
                    else -> "Separar ${contarProductos(seVan)} · ${pesos(sumaDe(seVan))}"
                },
                // Otro aparato pudo quitar uno ya elegido: sólo va lo que dice el botón.
                onClick = { onConfirm(seVan.mapTo(mutableSetOf()) { it.id }) },
                enabled = seVan.isNotEmpty() && seVan.size < productos.size,
                loading = isSplitting,
                fullWidth = true,
            )
        },
    ) {
        LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
            items(productos, key = { it.id }) { item ->
                SelectableItemRow(
                    item = item,
                    precio = item.total,
                    selected = item.id in elegidos,
                    cortesiaSeElige = true,
                    onToggle = { if (!isSplitting) elegidos = if (item.id in elegidos) elegidos - item.id else elegidos + item.id },
                )
            }
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun SplitOrderSheetPreview() {
    AvoqadoTheme {
        SplitOrderSheet(
            check = OrderDetail(
                id = "order-1",
                items = listOf(
                    OrderDetailItem(id = "i1", productName = "Café americano", quantity = 2, total = BigDecimal("90.00")),
                    OrderDetailItem(id = "i2", productName = "Croissant", quantity = 1, total = BigDecimal("55.00")),
                    OrderDetailItem(id = "i3", productName = "Agua mineral", quantity = 2, total = BigDecimal.ZERO, isCortesia = true),
                ),
            ),
            isSplitting = false,
            onDismiss = {},
            onConfirm = {},
        )
    }
}
