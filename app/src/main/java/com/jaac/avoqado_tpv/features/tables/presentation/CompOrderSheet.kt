package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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

/**
 * «Cortesía» (`COMP_ORDER`), en dos modos que el SERVIDOR trata distinto (ver
 * [TablesRepository.compOrder][com.jaac.avoqado_tpv.features.tables.data.TablesRepository.compOrder]):
 *
 * - **Elegir productos:** siempre con red, nunca se encola (`offline-first-y-hub-lan.md` §5); sin red se dice en vez de fallar al tocar.
 * - **Toda la cuenta:** también sin red.
 *
 * El motivo es obligatorio y nadie lo trae puesto, como en el POS de ANDROID (hz:9a3fa1e1:D4): con «Error de entrada» ya elegido, todas las
 * cortesías le salían al dueño con ese motivo. Los motivos son los de `COMP_REASONS` del SERVIDOR (`comp-item.mobile.service.ts`) + «Otro».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompOrderSheet(
    check: OrderDetail?,
    isComping: Boolean,
    isOnline: Boolean,
    onDismiss: () -> Unit,
    onConfirmWhole: (reason: String) -> Unit,
    onConfirmItems: (itemIds: Set<String>, reason: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val seCobran = check?.items.orEmpty().filter { !it.isCortesia }
    // Con varios se empieza por elegir: con «Toda la cuenta» ya puesta, dos toques regalaban la cuenta entera (hz:9a3fa1e1:D4).
    var todaLaCuenta by remember(check?.id) { mutableStateOf(!isOnline || seCobran.size == 1) }
    var elegidos by remember(check?.id) { mutableStateOf(emptySet<String>()) }
    var motivo by remember { mutableStateOf<String?>(null) }
    var otroMotivo by remember { mutableStateOf("") }

    val porQue = if (motivo == OTRO_MOTIVO) otroMotivo.trim() else motivo.orEmpty()
    val seRegalan = if (todaLaCuenta) seCobran else seCobran.filter { it.id in elegidos }
    val faltaInternet = !todaLaCuenta && !isOnline

    HojaDeMesas(
        titulo = "Cortesía",
        explicacion = when {
            isComping -> "Aplicando la cortesía…"
            todaLaCuenta -> "Todo lo de esta cuenta (${contarProductos(seCobran)}) queda en $0.00."
            else -> "Lo que elijas se queda en la cuenta, en $0.00."
        },
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isComping,
        boton = {
            AvoqadoButton(
                text = when {
                    seRegalan.isEmpty() -> "Elige qué productos"
                    porQue.isEmpty() -> "Elige el motivo"
                    todaLaCuenta -> "Aplicar cortesía a toda la cuenta"
                    else -> "Aplicar cortesía · ${pesos(sumaDe(seRegalan))}"
                },
                // Otro aparato pudo quitar uno ya elegido: sólo va lo que dice el botón.
                onClick = { if (todaLaCuenta) onConfirmWhole(porQue) else onConfirmItems(seRegalan.mapTo(mutableSetOf()) { it.id }, porQue) },
                enabled = seRegalan.isNotEmpty() && porQue.isNotEmpty() && !faltaInternet,
                loading = isComping,
                fullWidth = true,
            )
        },
    ) {
        if (seCobran.size > 1) {
            Row(modifier = Modifier.padding(bottom = Spacing.Space3), horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                listOf(false to "Elegir productos", true to "Toda la cuenta").forEach { (toda, texto) ->
                    OpcionDeTexto(texto, elegida = todaLaCuenta == toda, onClick = { todaLaCuenta = toda }, modifier = Modifier.weight(1f), enabled = !isComping)
                }
            }
        }
        LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
            if (faltaInternet) {
                item {
                    Text(
                        text = "Sin internet sólo se puede regalar toda la cuenta.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (!todaLaCuenta) {
                items(seCobran, key = { it.id }) { item ->
                    SelectableItemRow(
                        item = item,
                        precio = item.total,
                        selected = item.id in elegidos,
                        onToggle = { if (!isComping) elegidos = if (item.id in elegidos) elegidos - item.id else elegidos + item.id },
                    )
                }
            }
            item {
                Text("Motivo", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Spacing.Space2))
            }
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
                ) {
                    (MOTIVOS_DE_CORTESIA + OTRO_MOTIVO).forEach { opcion ->
                        OpcionDeTexto(opcion, elegida = motivo == opcion, onClick = { motivo = opcion }, enabled = !isComping)
                    }
                }
            }
            if (motivo == OTRO_MOTIVO) {
                item {
                    OutlinedTextField(
                        value = otroMotivo,
                        onValueChange = { otroMotivo = it },
                        label = { Text("¿Cuál?") },
                        singleLine = true,
                        enabled = !isComping,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Espejo de `COMP_REASONS` — `avoqado-server/src/services/mobile/comp-item.mobile.service.ts`. */
private val MOTIVOS_DE_CORTESIA = listOf(
    "Error de entrada",
    "El cliente cambió de parecer",
    "Reclamo del cliente",
    "Amigos y familia",
    "Descuento de empleado",
    "Especial del administrador",
)
private const val OTRO_MOTIVO = "Otro"

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Composable
private fun CortesiaDeMuestra(isOnline: Boolean) {
    AvoqadoTheme {
        CompOrderSheet(
            check = OrderDetail(
                id = "order-1",
                items = listOf(
                    OrderDetailItem(id = "i1", productName = "Café americano", quantity = 2, total = BigDecimal("90.00")),
                    OrderDetailItem(id = "i2", productName = "Croissant", quantity = 1, total = BigDecimal("55.00")),
                ),
            ),
            isComping = false,
            isOnline = isOnline,
            onDismiss = {},
            onConfirmWhole = {},
            onConfirmItems = { _, _ -> },
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun CompOrderSheetPreview() = CortesiaDeMuestra(isOnline = true)

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — sin internet")
@Composable
private fun CompOrderSheetOfflinePreview() = CortesiaDeMuestra(isOnline = false)
