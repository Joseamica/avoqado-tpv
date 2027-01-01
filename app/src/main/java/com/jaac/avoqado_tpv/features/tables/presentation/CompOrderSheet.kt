package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.loQueSeCobra
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import kotlinx.coroutines.launch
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
@Composable
fun CompOrderSheet(
    check: OrderDetail?,
    isComping: Boolean,
    isOnline: Boolean,
    onDismiss: () -> Unit,
    onConfirmWhole: (reason: String) -> Unit,
    onConfirmItems: (itemIds: Set<String>, reason: String) -> Unit,
    modifier: Modifier = Modifier,
    /** Lo ya mandado que la cuenta todavía no trae («Por sincronizar»): sin internet también se regala (hz:nube0000:na12cf2a). Con internet
     * la cortesía sale sin esperar a la cola y puede entrar antes que ella: no se promete. */
    porLlegar: List<PendingRoundCart.Line> = emptyList(),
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
    val lista = rememberLazyListState()
    val alcance = rememberCoroutineScope()

    HojaDeMesas(
        titulo = "Cortesía",
        explicacion = when {
            isComping -> "Aplicando la cortesía…"
            todaLaCuenta -> "Todo lo de esta cuenta (${contarProductos(seCobran, if (isOnline) 0 else porLlegar.sumOf { it.quantity })}) queda en $0.00."
            else -> "Lo que elijas se queda en la cuenta, en $0.00."
        },
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isComping,
        boton = {
            if (seRegalan.isNotEmpty() && motivo == null && !faltaInternet && lista.canScrollForward) {
                // Con muchos productos los motivos quedan abajo, fuera de la vista: el botón que lo pide lleva ahí, como en los extras de un producto.
                AvoqadoSecondaryButton(
                    text = "Elige el motivo",
                    onClick = { alcance.launch { lista.animateScrollToItem(lista.layoutInfo.totalItemsCount - 1) } },
                    fullWidth = true,
                )
            } else {
                AvoqadoButton(
                    text = when {
                        seRegalan.isEmpty() -> "Elige qué productos"
                        porQue.isEmpty() -> if (motivo == null) "Elige el motivo" else "Escribe el motivo"
                        todaLaCuenta -> "Aplicar cortesía a toda la cuenta"
                        // Lo de toda la cuenta (descuento o servicio) se calcula otra vez con lo que queda: no baja sólo lo que cada uno pagaba.
                        check?.orderDiscounts.orEmpty().any { it.itemId == null } || check?.serviceChargeAmount?.signum() == 1 -> "Aplicar cortesía"
                        else -> "Aplicar cortesía · ${pesos(sumaDe(seRegalan))}"
                    },
                    // Otro aparato pudo quitar uno ya elegido: sólo va lo que dice el botón.
                    onClick = { if (todaLaCuenta) onConfirmWhole(porQue) else onConfirmItems(seRegalan.mapTo(mutableSetOf()) { it.id }, porQue) },
                    enabled = seRegalan.isNotEmpty() && porQue.isNotEmpty() && !faltaInternet,
                    loading = isComping,
                    fullWidth = true,
                )
            }
        },
    ) {
        if (seCobran.size > 1) {
            Row(modifier = Modifier.padding(bottom = Spacing.Space3), horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                listOf(false to "Elegir productos", true to "Toda la cuenta").forEach { (toda, texto) ->
                    OpcionDeTexto(texto, elegida = todaLaCuenta == toda, onClick = { todaLaCuenta = toda }, modifier = Modifier.weight(1f), enabled = !isComping)
                }
            }
        }
        ListaQueSeDesliza(lista) {
            if (faltaInternet) {
                item {
                    Text(
                        text = "Sin internet sólo se puede regalar toda la cuenta.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!todaLaCuenta) {
                items(seCobran, key = { it.id }) { item ->
                    SelectableItemRow(
                        item = item,
                        precio = item.loQueSeCobra,
                        selected = item.id in elegidos,
                        onToggle = { if (!isComping) elegidos = if (item.id in elegidos) elegidos - item.id else elegidos + item.id },
                    )
                }
            }
            item {
                Motivos("Motivo", MOTIVOS_DE_CORTESIA, motivo, { motivo = it }, otroMotivo, { otroMotivo = it }, enabled = !isComping)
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
