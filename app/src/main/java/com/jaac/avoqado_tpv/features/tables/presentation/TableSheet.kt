package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.EsperaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.CuentaSaliendo
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos

/**
 * Mesa sheet (Plan C, Task 6/7, design spec §6.2 step 4) — comensales →
 * "Abrir mesa y ordenar". Muestra info EN VIVO de la mesa; el CTA de
 * abrir/ver cuenta (`TableOrderScreen`) quedó `disabled-with-explanation` en
 * Task 6 porque Task 7 no existía todavía — ahora sí, y este archivo es lo
 * único que se toca para encenderlo: [onOpenTable]/[onViewCheck] vienen de
 * `TablesViewModel` (Task 7 los agrega, sin nuevo constructor param — reusa
 * lo ya inyectado).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableSheet(
    table: DiningTable,
    isMySession: Boolean,
    onDismiss: () -> Unit,
    /** hz:d9cc7052:D2: lo que lleva abierta y su color; `null` = sin cuenta. */
    espera: EsperaDeMesa? = null,
    onOpenTable: (covers: Int) -> Unit = {},
    onViewCheck: (OpenCheckSummary?) -> Unit = {},
    /** hz:ad478f92:D3: «Ver cuenta en Mesa 2» de una cuenta que salió de esta mesa sin confirmar. */
    onVerCuentaTrasladada: (CuentaSaliendo) -> Unit = {},
    /** hz:d9cc7052:D2: «Cobrar $39.00» o «Cobrar»; `null` = no se ofrece (no falta nada, mesa ajena, ronda sin enviar, varias cuentas). */
    textoDeCobrar: String? = null,
    onCobrar: () -> Unit = {},
    isOpening: Boolean = false,
    openError: String? = null,
    modifier: Modifier = Modifier,
    // Entera desde que abre: a media altura, en la PAX «Ver cuenta» quedaba escondido debajo de «Cobrar».
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
) {
    val status = table.displayStatus()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Space4)
                .padding(bottom = Spacing.Space6),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = etiquetaDeMesa(table.number),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.padding(start = Spacing.Space2))
                StatusDot(status, espera?.nivel)
                Spacer(Modifier.padding(start = Spacing.Space1))
                Text(
                    text = listOfNotNull(status.label(), espera?.texto).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isMySession) {
                    Spacer(Modifier.padding(start = Spacing.Space2))
                    MyTableBadge()
                }
            }

            table.areaName?.takeIf { it.isNotBlank() }?.let { area ->
                Text(
                    text = area,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(Spacing.Space4))
            HorizontalDivider()
            Spacer(Modifier.height(Spacing.Space4))

            if (table.isAvailable) {
                AvailableTableContent(table = table, onOpenTable = onOpenTable, isOpening = isOpening, openError = openError)
            } else {
                // hz:ad478f92:D3: la cuenta que salió sin confirmar: no se abre otra aquí, se llega a la misma en su mesa nueva.
                table.saliendo.orEmpty().forEach { CuentaTrasladada(it, onVer = { onVerCuentaTrasladada(it) }) }
                if (table.openChecks.isNotEmpty() || !table.enTraslado) {
                    OccupiedTableContent(table = table, onViewCheck = onViewCheck, textoDeCobrar = textoDeCobrar, onCobrar = onCobrar)
                }
            }

            Spacer(Modifier.height(Spacing.Space4))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Cerrar")
            }
        }
    }
}

@Composable
private fun MyTableBadge() {
    Box(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(50)),
    ) {
        Text(
            text = "Tu mesa",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = Spacing.Space2, vertical = 2.dp),
        )
    }
}

@Composable
private fun AvailableTableContent(
    table: DiningTable,
    onOpenTable: (covers: Int) -> Unit,
    isOpening: Boolean,
    openError: String?,
) {
    var covers by rememberSaveable(table.id) {
        mutableIntStateOf(table.capacity.coerceIn(MIN_COVERS, MAX_COVERS))
    }

    Text(
        text = "Comensales",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(Spacing.Space2))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledIconButton(
            onClick = { covers = (covers - 1).coerceAtLeast(MIN_COVERS) },
            enabled = covers > MIN_COVERS,
            modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Menos comensales")
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Groups,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.padding(start = Spacing.Space2))
            Text(
                text = "$covers",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }

        FilledIconButton(
            onClick = { covers = (covers + 1).coerceAtMost(MAX_COVERS) },
            enabled = covers < MAX_COVERS,
            modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Más comensales")
        }
    }

    Spacer(Modifier.height(Spacing.Space4))
    Button(
        onClick = { onOpenTable(covers) },
        enabled = !isOpening,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (isOpening) {
            Text("Abriendo…")
        } else {
            Text("Abrir mesa y ordenar")
        }
    }
    openError?.let {
        Spacer(Modifier.height(Spacing.Space1))
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun OccupiedTableContent(
    table: DiningTable,
    onViewCheck: (OpenCheckSummary?) -> Unit,
    textoDeCobrar: String?,
    onCobrar: () -> Unit,
) {
    // Varias cuentas (D85): la que la terminal abrió sin red queda APARTE junto a la de otro mesero (SERVIDOR
    // D51/D71). Antes la hoja sólo enseñaba la principal y la otra, con consumo y sin pagar, no se podía cobrar desde
    // la TPV. Ahora cada una tiene su renglón y su «Ver cuenta», como el selector de cuentas de ANDROID.
    val cuentas = table.openChecks
    if (cuentas.size > 1) {
        MultipleChecksContent(table = table, cuentas = cuentas, onViewCheck = onViewCheck)
        return
    }
    // primaryCheck, NO currentOrder directo: con el puntero desincronizado
    // (p.ej. tras cobrar una parte de un cheque dividido) la mesa se ve
    // ocupada igual y "Ver cuenta" tiene que poder llegar a lo que falta por
    // cobrar — ver KDoc de DiningTable.primaryCheck.
    val order = table.primaryCheck
    if (order != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // hz:403fe421:D7: el folio cede el espacio; sin esto, $1,234.00 salía «$1234.0» y abajo «0» en la N86.
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (order.sinSubir) order.name.orEmpty() else "Cuenta ${order.orderNumber}".trim(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = order.productosDisplay,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                order.waiterName?.let {
                    Text(
                        text = "Atiende: $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!order.diceRestante) {
                Spacer(Modifier.width(Spacing.Space2))
                Text(
                    text = order.porCobrarDisplay,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    softWrap = false,
                )
            }
        }
        // hz:d9cc7052:D2: con un abono, los mismos tres renglones de «Ver cuenta» (el Total es la cuenta completa; founder, 19-oct).
        order.saldo?.takeIf { order.diceRestante }?.let { saldo ->
            Spacer(Modifier.height(Spacing.Space2))
            RenglonDelSaldo("Total", pesos(saldo.total))
            if (saldo.pagado.signum() > 0) RenglonDelSaldo("Ya pagado", "-${pesos(saldo.pagado)}")
            RenglonDelSaldo("Restante", pesos(saldo.restante), destacado = true)
        }
    } else {
        Text(
            text = "Sin información de cuenta todavía.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Spacer(Modifier.height(Spacing.Space4))
    if (order != null && textoDeCobrar != null) {
        Button(onClick = onCobrar, modifier = Modifier.fillMaxWidth()) {
            Text(textoDeCobrar)
        }
        Spacer(Modifier.height(Spacing.Space2))
        OutlinedButton(onClick = { onViewCheck(order) }, modifier = Modifier.fillMaxWidth()) {
            Text("Ver cuenta")
        }
    } else {
        Button(
            onClick = { onViewCheck(order) },
            enabled = order != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Ver cuenta")
        }
    }
}

@Composable
private fun CuentaTrasladada(saliendo: CuentaSaliendo, onVer: () -> Unit) {
    val destino = etiquetaDeMesa(saliendo.destinoNumero)
    Text(
        text = saliendo.cuenta.name?.takeIf { it.isNotBlank() } ?: "Cuenta ${saliendo.cuenta.orderNumber}".trim(),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = if (saliendo.actualizando) "Actualizando mesas…" else "Se movió a $destino sin internet. Se confirma al volver la conexión.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(Spacing.Space3))
    // Ya subió o se rechazó: hasta que llegue el plano no se sabe en cuál de las dos está (Codex B r1 H5).
    if (!saliendo.actualizando) {
        Button(onClick = onVer, modifier = Modifier.fillMaxWidth()) {
            Text("Ver cuenta en $destino")
        }
    }
    Spacer(Modifier.height(Spacing.Space4))
}

@Composable
private fun RenglonDelSaldo(etiqueta: String, monto: String, destacado: Boolean = false) {
    val estilo = if (destacado) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium
    val color = if (destacado) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val peso = if (destacado) FontWeight.Bold else FontWeight.Normal
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text = etiqueta, style = estilo, fontWeight = peso, color = color)
        Text(text = monto, style = estilo, fontWeight = peso, color = color)
    }
}

/** La mesa con más de una cuenta abierta: un aviso con lo que debe la mesa entera y un renglón tocable por cuenta. */
@Composable
private fun MultipleChecksContent(
    table: DiningTable,
    cuentas: List<OpenCheckSummary>,
    onViewCheck: (OpenCheckSummary?) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${cuentas.size} cuentas abiertas",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = if (table.diceRestante) "Restante ${table.openChecksTotalDisplay}" else table.openChecksTotalDisplay,
            style = if (table.diceRestante) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
    }
    Text(
        text = "Elige cuál quieres ver o cobrar.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(Spacing.Space3))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 360.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        cuentas.forEach { cuenta ->
            CheckRow(cuenta = cuenta, onClick = { onViewCheck(cuenta) })
        }
    }
}

@Composable
private fun CheckRow(cuenta: OpenCheckSummary, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.Space3, vertical = Spacing.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cuenta.name?.takeIf { it.isNotBlank() } ?: "Cuenta ${cuenta.orderNumber}".trim(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = cuenta.productosDisplay +
                        (cuenta.waiterName?.takeIf { it.isNotBlank() }?.let { " · Atiende: $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(Spacing.Space2))
            Column(horizontalAlignment = Alignment.End) {
                // hz:d9cc7052:D2: en su propio renglón; junto al importe recortaba el nombre de quien atiende.
                if (cuenta.diceRestante) {
                    Text(
                        text = "Restante",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = cuenta.porCobrarDisplay,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Ver cuenta",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * Indicador de color — SIEMPRE redundante a un texto (nunca la única forma de
 * comunicar el estado, WCAG 1.4.1). Libre va hueco, como en el plano.
 */
@Composable
internal fun StatusDot(status: TableDisplayStatus, nivel: NivelDeEspera?) {
    val color = coloresDeMesa(status, nivel).borde
    Box(
        modifier = Modifier
            .size(12.dp)
            .background(if (status == TableDisplayStatus.FREE) Color.Transparent else color, CircleShape)
            .border(1.5.dp, color, CircleShape),
    )
}

fun TableDisplayStatus.label(): String = when (this) {
    TableDisplayStatus.FREE -> "Libre"
    TableDisplayStatus.OCCUPIED -> "Ocupada"
    TableDisplayStatus.RESERVED -> "Reservada"
    TableDisplayStatus.NEEDS_ATTENTION -> "Atención"
}

private const val MIN_COVERS = 1
private const val MAX_COVERS = 20

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true, widthDp = 480, heightDp = 640, name = "Mesa libre — NEXGO")
@Composable
private fun TableSheetAvailablePreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(id = "1", number = "5", capacity = 4, areaName = "Terraza", status = "AVAILABLE"),
            isMySession = false,
            onDismiss = {},
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Cuenta movida sin internet — PAX A910S")
@Composable
private fun TableSheetTrasladoPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "1",
                number = "1",
                status = "OCCUPIED",
                saliendo = listOf(CuentaSaliendo(OpenCheckSummary(id = "o1", orderNumber = "A-104"), destinoId = "2", destinoNumero = "2")),
            ),
            isMySession = false,
            onDismiss = {},
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true, widthDp = 720, heightDp = 1280, name = "Mesa ocupada — PAX A920")
@Composable
private fun TableSheetOccupiedPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "2",
                number = "12",
                capacity = 6,
                areaName = "Salón principal",
                status = "OCCUPIED",
                currentOrder = com.jaac.avoqado_tpv.features.tables.domain.model.TableOrder(
                    id = "order-1",
                    orderNumber = "A-104",
                    total = java.math.BigDecimal("845.50"),
                    itemCount = 7,
                    waiter = com.jaac.avoqado_tpv.features.tables.domain.model.TableWaiter(id = "w1", name = "Fátima Flores"),
                ),
            ),
            isMySession = true,
            onDismiss = {},
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Cobrar con un abono (hz:d9cc7052:D2)")
@Composable
private fun TableSheetConAbonoPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "m12",
                number = "12",
                areaName = "Terraza",
                status = "OCCUPIED",
                openOrders = listOf(
                    OpenCheckSummary(
                        id = "o12",
                        orderNumber = "000123",
                        total = java.math.BigDecimal("199.00"),
                        itemCount = 3,
                        waiterName = "Luis Pérez",
                        saldo = SaldoDeLaCuenta(
                            total = java.math.BigDecimal("199.00"),
                            pagado = java.math.BigDecimal("160.00"),
                            restante = java.math.BigDecimal("39.00"),
                        ),
                    ),
                ),
            ),
            isMySession = false,
            onDismiss = {},
            textoDeCobrar = "Cobrar $39.00",
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Mesa con dos cuentas (D85) — PAX A910S")
@Composable
private fun TableSheetDosCuentasPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "m8",
                number = "M8",
                capacity = 6,
                areaName = "Barra",
                status = "OCCUPIED",
                currentOrder = com.jaac.avoqado_tpv.features.tables.domain.model.TableOrder(
                    id = "de-maria",
                    orderNumber = "ORD-1794768167459",
                    total = java.math.BigDecimal("30.00"),
                    itemCount = 1,
                ),
                openOrders = listOf(
                    OpenCheckSummary(
                        id = "de-la-terminal",
                        orderNumber = "ORD-1794768183221",
                        total = java.math.BigDecimal("20.00"),
                        itemCount = 1,
                        waiterName = "Carlos Cajero",
                    ),
                    OpenCheckSummary(
                        id = "de-maria",
                        orderNumber = "ORD-1794768167459",
                        total = java.math.BigDecimal("30.00"),
                        itemCount = 1,
                        waiterName = "María González",
                    ),
                ),
            ),
            isMySession = false,
            onDismiss = {},
        )
    }
}
