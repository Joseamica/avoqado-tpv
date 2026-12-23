package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.systemui.ImmersiveSystemUiEffect
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import java.math.BigDecimal
import java.math.RoundingMode

private val BILLETES = listOf(20, 50, 100, 200, 500, 1000)

/** Lo que entrega el cliente: importe y propina, cada uno ya en centavos, como los cobra `payCash` (Codex plan r1 #6). */
internal fun totalEnEfectivo(importe: BigDecimal, propina: BigDecimal): BigDecimal =
    importe.setScale(2, RoundingMode.HALF_UP) + propina.setScale(2, RoundingMode.HALF_UP)

/** Los tres billetes que siguen a [total]; arriba de $1,000, de $500 en $500 (la misma regla que el POS de Android). */
internal fun billetesParaElCambio(total: BigDecimal): List<Int> {
    val siguiente = (maxOf(1000, total.toInt()) / 500 + 1) * 500
    return (BILLETES.filter { it.toBigDecimal() > total } + List(3) { siguiente + it * 500 }).take(3)
}

/** `null` = todavía no se sabe con cuánto paga. */
internal fun textoDelCambio(total: BigDecimal, recibido: BigDecimal?): String? = when {
    recibido == null -> null
    recibido < total -> "Falta recibir ${pesos(total - recibido)}"
    else -> "Cambio ${pesos(recibido - total)}"
}

/** Lo escrito en la hoja, en pesos; `null` si está vacío o mal escrito. */
private fun recibidoEscrito(texto: String): BigDecimal? = texto.trim().takeIf(::montoConCentavos)?.toBigDecimalOrNull()

/** Con esto se cobra; `null` = el botón sigue apagado. */
internal fun recibidoQueAlcanza(total: BigDecimal, texto: String): BigDecimal? = recibidoEscrito(texto)?.takeIf { it >= total }

/**
 * hz:d9cc7052:D2 (3b): «¿Le dieron más? Calcular el cambio». Es opcional: el efectivo exacto sigue en un toque. Sólo hace la cuenta:
 * [onCobrar] trae lo recibido para enseñarlo en el recibo, y quien la abre cobra con el mismo `payCash` de «Efectivo».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalcularElCambioSheet(
    importe: BigDecimal,
    propina: BigDecimal,
    onDismiss: () -> Unit,
    onCobrar: (recibido: BigDecimal) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ImmersiveSystemUiEffect()
        ContenidoDeCalcularElCambio(importe, propina, onCobrar)
    }
}

@Composable
private fun ContenidoDeCalcularElCambio(importe: BigDecimal, propina: BigDecimal, onCobrar: (recibido: BigDecimal) -> Unit) {
    val total = totalEnEfectivo(importe, propina)
    var texto by rememberSaveable(total) { mutableStateOf("") }
    val bienEscrito = montoConCentavos(texto)
    val recibido = recibidoEscrito(texto)
    val alcanza = recibidoQueAlcanza(total, texto)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.Space4)
            .padding(bottom = Spacing.Space6),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space3),
    ) {
        Text("¿Con cuánto paga?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
            billetesParaElCambio(total).forEach { billete ->
                OutlinedButton(onClick = { texto = billete.toString() }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                    Text(pesos(billete.toBigDecimal()).removeSuffix(".00"), maxLines = 1)
                }
            }
        }
        OutlinedTextField(
            value = texto,
            onValueChange = { texto = it },
            label = { Text("Otro monto") },
            prefix = { Text("$") },
            singleLine = true,
            isError = !bienEscrito,
            supportingText = if (bienEscrito) null else {
                { Text(ESCRIBE_PESOS) }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = textoDelCambio(total, recibido) ?: "Toca el billete o escribe cuánto te dieron",
            style = if (recibido == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.headlineSmall,
            fontWeight = if (recibido == null) null else FontWeight.Bold,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Button(
            onClick = { alcanza?.let(onCobrar) },
            enabled = alcanza != null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text("Cobrar ${pesos(total)}")
        }
    }
}

@Preview(name = "Calcular el cambio — PAX", device = "spec:width=720px,height=1280px,dpi=320", showBackground = true)
@Composable
private fun CalcularElCambioPreview() {
    AvoqadoTheme { ContenidoDeCalcularElCambio(BigDecimal("71.50"), BigDecimal("10.00"), onCobrar = {}) }
}
