package com.jaac.avoqado_tpv.features.checkout.presentation.components.shortcuts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.systemui.TecladoSinEmpujarEffect
import com.jaac.avoqado_tpv.core.presentation.systemui.arribaDelTeclado
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.porcentajeEnCentavos
import com.jaac.avoqado_tpv.features.plan.domain.model.PlanTier
import com.jaac.avoqado_tpv.features.plan.presentation.PlanGate
import com.jaac.avoqado_tpv.features.tables.domain.enCentavos
import java.math.BigDecimal

/**
 * Manual order-level discount. Two modes:
 *  - **Porcentaje**: 0-100 of the gross subtotal
 *  - **Monto fijo**: any value up to the subtotal
 *
 * Reason is optional but recommended for audit. El carrito guarda lo que se
 * escribió (el % o el monto) y lo que rebaja en ese momento,
 * `manualDiscountCents`, travels to the backend in the `discount` field (no
 * Discount entity backing it).
 *
 * If a predefined discount is currently applied, this view replaces it on
 * apply (UI shows a banner explaining the swap).
 *
 * @param planLocked plan-tier gate (PROMOTIONS requires Plan Pro). When true
 *   the MANUAL ad-hoc discount creation form renders as a dimmed,
 *   non-interactive blur-preview behind the upsell card (PlanGate).
 *   Predefined discounts / coupons APPLICATION (CouponSubView, order discount
 *   pickers) is NEVER gated. Default false → fail open, behaves as today.
 */
@Composable
fun ManualDiscountSubView(
    cartState: CartState,
    onApply: (amountCents: Int, reason: String?) -> Unit,
    onApplyPercent: (percent: Int, reason: String?) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    planLocked: Boolean = false,
    /** 4d: la sesión no tiene «Aplicar descuentos»: se pone igual y, al cobrar, un gerente lo autoriza con su PIN. */
    loAutorizaUnGerente: Boolean = false,
    /** Sin red no hay PIN que lo autorice: sólo se puede quitar el que ya está. */
    soloQuitar: Boolean = false,
) {
    TecladoSinEmpujarEffect()
    Column(modifier = modifier.fillMaxSize().arribaDelTeclado()) {
        SubViewHeader(title = "Descuento", onBack = onBack)
        if (loAutorizaUnGerente) {
            Text(
                text = if (soloQuitar) "Sin internet sólo puedes quitarlo" else "Al cobrar, un gerente lo autoriza con su PIN",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        // Plan gate — blur-preview paywall: when locked, the real form renders
        // dimmed + non-interactive behind the upsell card. Back stays usable
        // (header is outside the gate). Entitlement decision unchanged.
        PlanGate(
            locked = planLocked && !soloQuitar,
            featureTitle = "Descuento manual",
            tier = PlanTier.PRO,
            modifier = Modifier.fillMaxSize(),
        ) {
            ManualDiscountFormBody(
                cartState = cartState,
                onApply = onApply,
                onApplyPercent = onApplyPercent,
                onClear = onClear,
                onBack = onBack,
                soloQuitar = soloQuitar,
            )
        }
    }
}

/**
 * Form body (empty state or the percent/amount form). Extracted so [PlanGate]
 * can render it untouched when unlocked and as a dimmed preview when locked.
 */
@Composable
private fun ManualDiscountFormBody(
    cartState: CartState,
    onApply: (amountCents: Int, reason: String?) -> Unit,
    onApplyPercent: (percent: Int, reason: String?) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    soloQuitar: Boolean,
) {
    var mode by remember { mutableStateOf(DiscountMode.PERCENT) }
    var input by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (cartState.items.isEmpty()) {
            EmptyState(
                title = "El carrito está vacío",
                subtitle = "Agrega productos antes de aplicar un descuento.",
            )
            return@Column
        }

        val computedCents = computeManualDiscountCents(mode, input, cartState.subtotalCents)

        // 4d (QA en la N86): con un descuento puesto, la línea del PIN y el «Descuento: −…» empujaban «Reemplazar descuento» debajo de
        // la barra de «Cobrar» en una pantalla de 1280. Los campos se desplazan y el botón queda fijo abajo.
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 16.dp, end = 16.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Current state banner. Sigue puesto aunque ahora rebaje $0.00 (todo en cortesía): vuelve con el siguiente producto.
            if (cartState.hayDescuentoAMano) {
                CurrentDiscountBanner(
                    amountText = "−$${String.format(java.util.Locale.US, "%,.2f", cartState.manualDiscountCents / 100.0)}",
                    reason = cartState.manualDiscountLabel,
                    onClear = onClear,
                )
            }
            if (cartState.orderDiscount != null) {
                Text(
                    text = "Descuento actual: ${cartState.orderDiscount.name} (${cartState.orderDiscount.formattedValue})." +
                        if (soloQuitar) "" else " Si aplicas uno manual, este será reemplazado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (soloQuitar) return@Column

            // Mode selector
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeChip(label = "Porcentaje", selected = mode == DiscountMode.PERCENT, modifier = Modifier.weight(1f)) {
                    mode = DiscountMode.PERCENT
                    input = ""
                }
                ModeChip(label = "Monto fijo", selected = mode == DiscountMode.AMOUNT, modifier = Modifier.weight(1f)) {
                    mode = DiscountMode.AMOUNT
                    input = ""
                }
            }

            // Input
            OutlinedTextField(
                value = input,
                onValueChange = { raw ->
                    // Filter to digits + at most one decimal for AMOUNT, integer-only for PERCENT
                    input = when (mode) {
                        DiscountMode.PERCENT -> raw.filter { it.isDigit() }.take(3)
                        DiscountMode.AMOUNT -> raw.filter { it.isDigit() || it == '.' }
                            .let { value ->
                                // Allow only one dot
                                if (value.count { it == '.' } > 1) value.dropLast(1) else value
                            }
                    }
                },
                label = {
                    Text(if (mode == DiscountMode.PERCENT) "Porcentaje (0-100)" else "Monto en pesos")
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (mode == DiscountMode.PERCENT) KeyboardType.Number else KeyboardType.Decimal,
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            // Reason
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it.take(120) },
                label = { Text("Motivo (opcional)") },
                placeholder = { Text("Ej. Cliente frecuente, gerente autorizó…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            // Computed preview
            if (computedCents > 0) {
                Text(
                    text = "Descuento: −$${String.format(java.util.Locale.US, "%,.2f", computedCents / 100.0)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFE61F6B),
                )
            }
        }
        // Fuera de lo que se desplaza: con el teclado puesto también se ve. «Quitar descuento» espera a que se guarde: con letra grande, los dos no
        // dejaban ver la casilla.
        val escribiendo = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!soloQuitar) {
                Button(
                    onClick = {
                        if (computedCents > 0) {
                            val motivo = reason.trim().takeIf { it.isNotEmpty() }
                            if (mode == DiscountMode.PERCENT) onApplyPercent(porcentajeEscrito(input), motivo) else onApply(computedCents, motivo)
                            onBack()
                        }
                    },
                    enabled = computedCents > 0,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (cartState.hayDescuentoAMano) "Reemplazar descuento" else "Aplicar")
                }
            }

            if (soloQuitar || (cartState.hayDescuentoDeCuenta && !escribiendo)) BotonQuitarDescuento(onClear, onBack)
        }
    }
}

@Composable
private fun BotonQuitarDescuento(onClear: () -> Unit, onBack: () -> Unit) {
    OutlinedButton(
        onClick = {
            onClear()
            onBack()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Quitar descuento")
    }
}

private enum class DiscountMode { PERCENT, AMOUNT }

private fun porcentajeEscrito(input: String): Int = (input.toIntOrNull() ?: 0).coerceIn(0, 100)

private fun computeManualDiscountCents(mode: DiscountMode, input: String, subtotalCents: Int): Int {
    if (subtotalCents <= 0 || input.isBlank()) return 0
    return when (mode) {
        DiscountMode.PERCENT -> porcentajeEnCentavos(subtotalCents, porcentajeEscrito(input))
        DiscountMode.AMOUNT -> {
            montoFijoEnCentavos(input, subtotalCents)
        }
    }
}

/** Con decimales exactos: con `Double`, 19.99 × 100 da 1998.99… y se descontaba un centavo de menos. */
internal fun montoFijoEnCentavos(input: String, subtotalCents: Int): Int {
    val pesos = input.toBigDecimalOrNull() ?: return 0
    return minOf(pesos, BigDecimal.valueOf(subtotalCents.toLong(), 2)).enCentavos()
}

@Composable
private fun ModeChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = fg)
    }
}

@Composable
private fun CurrentDiscountBanner(amountText: String, reason: String?, onClear: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFFE61F6B).copy(alpha = 0.1f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Descuento manual aplicado",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFE61F6B),
            )
            Text(
                text = amountText + (reason?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(onClick = onClear) { Text("Quitar") }
    }
}
