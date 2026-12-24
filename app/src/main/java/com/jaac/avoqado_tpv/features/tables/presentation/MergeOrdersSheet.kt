package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.ordenDeMesas
import java.math.BigDecimal

/**
 * Una cuenta abierta que se puede juntar con la de esta pantalla. Una mesa con dos cuentas son DOS renglones, como en el POS de ANDROID:
 * antes salía un renglón por mesa, se juntaba sólo la primera y nada decía que había otra (hz:9a3fa1e1:D4).
 */
data class CuentaParaJuntar(val mesa: DiningTable, val cuenta: OpenCheckSummary, val sinEnviar: Boolean = false, val conTarjeta: Boolean = false) {
    /**
     * Por qué el SERVIDOR no la juntaría, o qué se perdería; `null` = se puede. [sinEnviar] = esta terminal le capturó algo que no ha enviado.
     * [conTarjeta] = le cobró con tarjeta y el SERVIDOR todavía no lo sabe (hz:14c40593:D5).
     */
    val motivo: String?
        get() = when {
            conTarjeta || (cuenta.saldo?.pagado ?: BigDecimal.ZERO).signum() > 0 -> "Ya tiene un pago"
            sinEnviar -> "Envía o quita los productos pendientes antes de juntar"
            cuenta.itemCount == 0 -> "No tiene productos"
            else -> null
        }

    /** «Mesa 6 - 2»: cuál de las cuentas de la mesa es. */
    val mesaYLugar: String get() = etiquetaDeCuenta(mesa.number, mesa.lugarDe(cuenta.id))

    /** «Cumpleaños de Ana · 3 productos · María G.». */
    val detalle: String
        get() = listOfNotNull(
            cuenta.name?.trim()?.ifBlank { null },
            motivo ?: cuenta.productosDisplay,
            cuenta.waiterName?.trim()?.ifBlank { null }?.let(::nombreCorto),
        ).joinToString(" · ")
}

/** Todas las cuentas abiertas menos [laDeAqui], también la otra cuenta de esta misma mesa. */
internal fun cuentasParaJuntar(mesas: List<DiningTable>, laDeAqui: String?, sinEnviar: (String) -> Boolean): List<CuentaParaJuntar> =
    mesas.sortedWith(compareBy(ordenDeMesas) { it.number })
        .flatMap { mesa -> mesa.openChecks.map { CuentaParaJuntar(mesa, it, sinEnviar(it.id)) } }
        .filter { it.cuenta.id != laDeAqui }

/**
 * «Juntar cuentas» (`MERGE_ORDERS`): la cuenta elegida se pasa a ésta y se cierra. Se elige y luego se confirma, y el botón dice de qué mesa
 * y por cuánto: es dinero que cambia de cuenta.
 *
 * 🔴 [unavailable] es DISTINTO de `cuentas.isEmpty()`, y nunca se sirve una lista vieja: un renglón viejo puede ser una cuenta que ya se
 * cobró hace un minuto.
 */
@Composable
fun MergeOrdersSheet(
    cuentas: List<CuentaParaJuntar>,
    isLoading: Boolean,
    isMerging: Boolean,
    unavailable: Boolean,
    onDismiss: () -> Unit,
    onSelect: (CuentaParaJuntar) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var elegida by remember { mutableStateOf<String?>(null) }
    val origen = cuentas.firstOrNull { it.cuenta.id == elegida && it.motivo == null }
    HojaDeMesas(
        titulo = "Juntar cuentas",
        explicacion = if (isMerging) "Juntando las cuentas…" else "Los productos de la cuenta que elijas se pasan a ésta, y aquélla se cierra.",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = isMerging,
        boton = if (cuentas.isEmpty()) null else {
            {
                AvoqadoButton(
                    text = origen?.let { "Juntar con ${it.mesaYLugar} · ${it.cuenta.porCobrarDisplay}" } ?: "Elige una cuenta",
                    onClick = { origen?.let(onSelect) },
                    enabled = origen != null,
                    loading = isMerging,
                    fullWidth = true,
                )
            }
        },
    ) {
        ListaDeLaHoja(
            cargando = isLoading,
            fallo = "No se pudo ver qué otras cuentas están abiertas. Revisa la conexión.".takeIf { unavailable },
            vacio = "No hay otra cuenta abierta en este momento.".takeIf { cuentas.isEmpty() },
            onRetry = onRetry,
        ) {
            ListaQueSeDesliza {
                items(cuentas, key = { it.cuenta.id }) { opcion ->
                    RenglonParaJuntar(
                        opcion = opcion,
                        elegida = opcion.cuenta.id == elegida,
                        enabled = !isMerging && opcion.motivo == null,
                        onClick = { elegida = opcion.cuenta.id },
                    )
                }
            }
        }
    }
}

@Composable
private fun RenglonParaJuntar(opcion: CuentaParaJuntar, elegida: Boolean, enabled: Boolean, onClick: () -> Unit) {
    OpcionElegible(elegida = elegida, onClick = onClick, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color = LocalContentColor.current.copy(alpha = if (opcion.motivo == null) 1f else 0.6f)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = opcion.mesaYLugar,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = opcion.detalle,
                    style = MaterialTheme.typography.bodySmall,
                    color = color.copy(alpha = 0.7f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(opcion.cuenta.porCobrarDisplay, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = color)
        }
    }
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun MergeOrdersSheetPreview() {
    val conDos = DiningTable(
        id = "3", number = "M6", capacity = 6, areaName = "Salón", status = "OCCUPIED",
        openOrders = listOf(
            OpenCheckSummary(id = "o2", orderNumber = "ORD-202", itemCount = 2, waiterName = "Diego Ruiz", total = BigDecimal("120.50")),
            OpenCheckSummary(id = "o3", orderNumber = "ORD-203", name = "Cumpleaños de Ana", itemCount = 1, total = BigDecimal("50.00")),
        ),
    )
    AvoqadoTheme {
        MergeOrdersSheet(
            cuentas = conDos.openChecks.map { CuentaParaJuntar(conDos, it) },
            isLoading = false,
            isMerging = false,
            unavailable = false,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640 — sin otra cuenta abierta")
@Composable
private fun MergeOrdersSheetEmptyPreview() {
    AvoqadoTheme {
        MergeOrdersSheet(
            cuentas = emptyList(),
            isLoading = false,
            isMerging = false,
            unavailable = false,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
        )
    }
}
