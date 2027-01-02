package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoInlineLoading
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableDiscount
import java.math.BigDecimal

/**
 * "Aplicar descuento" (Fase 1, `APPLY_DISCOUNT`) — todo negocio corre promos y
 * descuentos de personal. Cada fila muestra el nombre y el valor del
 * descuento («80%», «$50.00», «Cortesía»), como Square y Toast; cuántos pesos
 * bajó se ve en la cuenta al aplicarlo (D3, hz:2a215c44: antes de tocar no se
 * anuncia un monto que podía no cumplirse). Descuentos que `requiresApproval` se ven
 * PERO deshabilitados con candado — sin flujo de autorización de gerente en
 * esta versión (gap documentado, no un olvido). D51: una cortesía (`COMP`)
 * que el SERVIDOR marca porque quien pregunta no tiene `orders:comp` también
 * sale apagada con su razón ([AvailableDiscount.razonApagado]).
 */
@Composable
fun DiscountPickerSheet(
    discounts: List<AvailableDiscount>,
    isLoading: Boolean,
    /** D2: por qué no se pudo cargar la lista (sin red, rechazo). Con la lista vacía se dice esto, no que no hay. */
    loadError: String? = null,
    isApplying: Boolean,
    onDismiss: () -> Unit,
    onSelect: (discountId: String) -> Unit,
    onRetry: () -> Unit,
    /** hz:3f9045b4:D3: el código que el MESERO teclea. */
    onApplyCoupon: (codigo: String) -> Unit,
    modifier: Modifier = Modifier,
    /** Por qué quien tiene la sesión no puede poner un cupón; con texto, «Cupón» sale en gris. */
    motivoSinCupon: String? = null,
) {
    var tocado by remember { mutableStateOf<String?>(null) }
    var conCupon by rememberSaveable { mutableStateOf(false) }
    var codigo by rememberSaveable { mutableStateOf("") }
    HojaDeMesas(
        titulo = if (conCupon) "Cupón" else "Aplicar descuento",
        onDismiss = onDismiss,
        modifier = modifier,
        loQueSeVe = Triple(isLoading, discounts, conCupon),
        // Fuera de la lista: un negocio que sólo da cupones la tiene vacía.
        boton = {
            if (conCupon) {
                Button(
                    onClick = { onApplyCoupon(codigo) },
                    enabled = codigo.length >= CUPON_MINIMO && !isApplying,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    if (isApplying) AvoqadoInlineLoading() else Text("Aplicar cupón")
                }
            } else {
                Column {
                    OutlinedButton(
                        onClick = { conCupon = true },
                        enabled = motivoSinCupon == null && !isApplying,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("Cupón") }
                    motivoSinCupon?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
    ) {
        if (conCupon) {
            // Lo único que sigue es escribirlo: se abre ya con el teclado.
            val foco = remember { FocusRequester() }
            LaunchedEffect(Unit) { foco.requestFocus() }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = codigo,
                    // Lo que el panel deja crear (letras, números, - y _), hasta el máximo del SERVIDOR. Las mayúsculas las pone el
                    // ViewModel: convertir mientras se escribe puede comerse letras con algunos teclados.
                    onValueChange = { crudo -> codigo = crudo.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(CUPON_MAXIMO) },
                    label = { Text("Código del cupón") },
                    singleLine = true,
                    enabled = !isApplying,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { if (codigo.length >= CUPON_MINIMO && !isApplying) onApplyCoupon(codigo) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(foco),
                )
            }
        } else {
            ListaDeLaHoja(
                cargando = isLoading,
                fallo = loadError.takeIf { discounts.isEmpty() },
                vacio = "No hay descuentos disponibles para esta cuenta.".takeIf { discounts.isEmpty() },
                onRetry = onRetry,
            ) {
                ListaQueSeDesliza {
                    items(discounts, key = { it.id }) { discount ->
                        DiscountRow(
                            discount = discount,
                            enabled = discount.razonApagado == null && !isApplying,
                            enCamino = isApplying && discount.id == tocado,
                            onClick = {
                                tocado = discount.id
                                onSelect(discount.id)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Los límites del código en el SERVIDOR (`applyCouponCodeSchema`). */
private const val CUPON_MINIMO = 3
private const val CUPON_MAXIMO = 30

@Composable
private fun DiscountRow(discount: AvailableDiscount, enabled: Boolean, enCamino: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        // Apagado del mismo color que los demás: el de Material es más claro y el renglón con candado parecía el elegido.
        colors = MaterialTheme.colorScheme.surfaceContainer.let { CardDefaults.cardColors(containerColor = it, disabledContainerColor = it) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.Space4, vertical = Spacing.Space3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = discount.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val razonApagado = discount.razonApagado
                if (razonApagado != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.avoqadoColors.statusWarning,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.padding(start = 4.dp))
                        Text(
                            text = razonApagado,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // hz:9a3fa1e1:D4 (N86, 23-dic): con internet lento toda la lista se apagaba ~3 s sin decir cuál se estaba poniendo.
            if (enCamino) AvoqadoInlineLoading() else DiscountValueBadge(text = discount.valueDisplay)
        }
    }
}

@Composable
private fun DiscountValueBadge(text: String) {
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
private fun DiscountPickerSheetPreview() {
    AvoqadoTheme {
        DiscountPickerSheet(
            discounts = listOf(
                AvailableDiscount(id = "d1", name = "Cliente frecuente", type = "PERCENTAGE", value = BigDecimal("10"), requiresApproval = false, estimatedSavings = BigDecimal("45.00")),
                AvailableDiscount(id = "d2", name = "Descuento gerencial", type = "FIXED_AMOUNT", value = BigDecimal("100"), requiresApproval = true, estimatedSavings = BigDecimal("100.00")),
                AvailableDiscount(id = "d3", name = "Cortesía de la casa", type = "COMP", value = BigDecimal.ZERO, requiresApproval = false, estimatedSavings = BigDecimal("450.00"), bloqueadaPor = "Esta cortesía la da un gerente con su sesión"),
            ),
            isLoading = false,
            isApplying = false,
            onDismiss = {},
            onSelect = {},
            onRetry = {},
            onApplyCoupon = {},
        )
    }
}
